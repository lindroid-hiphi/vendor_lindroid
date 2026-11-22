#include <errno.h>
#include <fcntl.h>
#include <linux/videodev2.h>
#include <poll.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/inotify.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>
#include <jpeglib.h>

#define MAGIC_LIMG 0x474D494C
#define DEF_W 1920
#define DEF_H 1080
#define NUM_BUFS 4

struct __attribute__((packed)) FrameHeader {
    uint32_t magic;
    uint32_t width;
    uint32_t height;
    uint32_t payload_len;
};

struct MmapBuf { void *start; size_t length; };

static uint64_t now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000ULL + (uint64_t)ts.tv_nsec / 1000000ULL;
}

static int read_exact(int fd, void *buf, size_t len) {
    uint8_t *p = (uint8_t *)buf;
    size_t got = 0;
    while (got < len) {
        ssize_t n = recv(fd, p + got, len - got, 0);
        if (n <= 0) return -1;
        got += (size_t)n;
    }
    return 0;
}

static size_t encode_i420_mjpeg(const uint8_t *i420, uint8_t *dst, size_t max_dst, uint32_t w, uint32_t h) {
    struct jpeg_compress_struct cinfo;
    struct jpeg_error_mgr jerr;
    cinfo.err = jpeg_std_error(&jerr);
    jpeg_create_compress(&cinfo);

    unsigned char *out_buf = NULL;
    unsigned long out_size = 0;
    jpeg_mem_dest(&cinfo, &out_buf, &out_size);

    cinfo.image_width = w;
    cinfo.image_height = h;
    cinfo.input_components = 3;
    cinfo.in_color_space = JCS_YCbCr;
    jpeg_set_defaults(&cinfo);
    jpeg_set_quality(&cinfo, 85, TRUE);
    cinfo.raw_data_in = TRUE;
    cinfo.write_JFIF_header = TRUE;

    jpeg_component_info *comp0 = cinfo.comp_info + 0;
    jpeg_component_info *comp1 = cinfo.comp_info + 1;
    jpeg_component_info *comp2 = cinfo.comp_info + 2;
    comp0->h_samp_factor = 2; comp0->v_samp_factor = 2;
    comp1->h_samp_factor = 1; comp1->v_samp_factor = 1;
    comp2->h_samp_factor = 1; comp2->v_samp_factor = 1;

    jpeg_start_compress(&cinfo, TRUE);

    const uint8_t *yp = i420;
    const uint8_t *up = i420 + (size_t)w * h;
    const uint8_t *vp = up + ((size_t)w * h) / 4;
    uint32_t hw = w / 2;

    JSAMPROW *y_rows = (JSAMPROW *)calloc(16, sizeof(JSAMPROW));
    JSAMPROW *u_rows = (JSAMPROW *)calloc(8, sizeof(JSAMPROW));
    JSAMPROW *v_rows = (JSAMPROW *)calloc(8, sizeof(JSAMPROW));
    JSAMPARRAY *planes = (JSAMPARRAY *)calloc(3, sizeof(JSAMPARRAY));
    *(planes + 0) = y_rows;
    *(planes + 1) = u_rows;
    *(planes + 2) = v_rows;

    for (uint32_t row = 0; row < h; row += 16) {
        for (int i = 0; i < 16; i++) *(y_rows + i) = (JSAMPROW)(yp + (size_t)(row + i) * w);
        for (int i = 0; i < 8; i++) {
            *(u_rows + i) = (JSAMPROW)(up + (size_t)(row / 2 + i) * hw);
            *(v_rows + i) = (JSAMPROW)(vp + (size_t)(row / 2 + i) * hw);
        }
        jpeg_write_raw_data(&cinfo, planes, 16);
    }

    free(planes); free(v_rows); free(u_rows); free(y_rows);
    jpeg_finish_compress(&cinfo);
    jpeg_destroy_compress(&cinfo);

    size_t copied = 0;
    if (out_buf && out_size <= max_dst) {
        memcpy(dst, out_buf, out_size);
        copied = (size_t)out_size;
    }
    if (out_buf) free(out_buf);
    return copied;
}

static int configure_v4l2(int vfd, uint32_t w, uint32_t h, int is_mjpg) {
    struct v4l2_format fmt;
    memset(&fmt, 0, sizeof(fmt));
    fmt.type = V4L2_BUF_TYPE_VIDEO_OUTPUT;
    fmt.fmt.pix.width = w;
    fmt.fmt.pix.height = h;
    fmt.fmt.pix.pixelformat = is_mjpg ? V4L2_PIX_FMT_MJPEG : V4L2_PIX_FMT_YUV420;
    fmt.fmt.pix.field = V4L2_FIELD_NONE;
    fmt.fmt.pix.bytesperline = is_mjpg ? 0 : w;
    fmt.fmt.pix.sizeimage = is_mjpg ? (w * h * 2) : (w * h * 3 / 2);
    return ioctl(vfd, VIDIOC_S_FMT, &fmt);
}

static void drain_inotify(int ifd, int *readers, uint64_t *zero_since_ms) {
    char *ibuf = (char *)malloc(4096);
    if (!ibuf) return;
    for (;;) {
        ssize_t ilen = read(ifd, ibuf, 4096);
        if (ilen <= 0) break;
        for (ssize_t off = 0; off < ilen; ) {
            struct inotify_event *ev = (struct inotify_event *)(ibuf + off);
            if (ev->mask & IN_OPEN) { (*readers)++; *zero_since_ms = 0; }
            if (ev->mask & (IN_CLOSE_WRITE | IN_CLOSE_NOWRITE)) {
                if (*readers > 0) (*readers)--;
                if (*readers == 0 && *zero_since_ms == 0) *zero_since_ms = now_ms();
            }
            off += sizeof(struct inotify_event) + ev->len;
        }
    }
    free(ibuf);
}

static int connect_camera_socket(const char *sock_path) {
    int sfd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (sfd < 0) return -1;
    int rcvbuf = 4 * 1024 * 1024;
    setsockopt(sfd, SOL_SOCKET, SO_RCVBUF, &rcvbuf, sizeof(rcvbuf));
    struct timeval tv = { .tv_sec = 3, .tv_usec = 0 };
    setsockopt(sfd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
    struct sockaddr_un addr;
    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;
    strncpy(addr.sun_path, sock_path, sizeof(addr.sun_path) - 1);
    if (connect(sfd, (struct sockaddr *)&addr, sizeof(addr)) < 0) { close(sfd); return -1; }
    return sfd;
}

int main(int argc, char **argv) {
    if (argc < 3) return 1;
    const char *sock_path = *(argv + 1), *dev_path = *(argv + 2);
    int is_mjpg = (argc >= 4 && strcmp(*(argv + 3), "mjpg") == 0) ? 1 : 0;
    size_t i420_bytes = (size_t)DEF_W * DEF_H * 3 / 2;
    uint8_t *i420_buf = (uint8_t *)malloc(i420_bytes);
    if (!i420_buf) return 1;

    for (;;) {
        int vfd = open(dev_path, O_RDWR);
        if (vfd < 0) { usleep(500000); continue; }
        if (configure_v4l2(vfd, DEF_W, DEF_H, is_mjpg) < 0) { close(vfd); usleep(500000); continue; }

        struct v4l2_requestbuffers req;
        memset(&req, 0, sizeof(req));
        req.count = NUM_BUFS; req.type = V4L2_BUF_TYPE_VIDEO_OUTPUT; req.memory = V4L2_MEMORY_MMAP;
        if (ioctl(vfd, VIDIOC_REQBUFS, &req) < 0 || req.count == 0) { close(vfd); usleep(500000); continue; }

        uint32_t n_bufs = req.count;
        struct MmapBuf *bufs = (struct MmapBuf *)calloc(n_bufs, sizeof(struct MmapBuf));
        memset(i420_buf, 16, DEF_W * DEF_H);
        memset(i420_buf + DEF_W * DEF_H, 128, i420_bytes - DEF_W * DEF_H);
        size_t init_bytes = i420_bytes;

        for (uint32_t i = 0; i < n_bufs; i++) {
            struct v4l2_buffer b; memset(&b, 0, sizeof(b));
            b.type = V4L2_BUF_TYPE_VIDEO_OUTPUT; b.memory = V4L2_MEMORY_MMAP; b.index = i;
            if (ioctl(vfd, VIDIOC_QUERYBUF, &b) < 0) break;
            (bufs + i)->length = b.length;
            (bufs + i)->start = mmap(NULL, b.length, PROT_READ | PROT_WRITE, MAP_SHARED, vfd, b.m.offset);
            if ((bufs + i)->start && (bufs + i)->start != MAP_FAILED) {
                if (is_mjpg) init_bytes = encode_i420_mjpeg(i420_buf, (uint8_t *)(bufs + i)->start, b.length, DEF_W, DEF_H);
                else if (b.length >= i420_bytes) memcpy((bufs + i)->start, i420_buf, i420_bytes);
            }
        }

        struct v4l2_buffer q0; memset(&q0, 0, sizeof(q0));
        q0.type = V4L2_BUF_TYPE_VIDEO_OUTPUT; q0.memory = V4L2_MEMORY_MMAP; q0.index = 0; q0.bytesused = (uint32_t)init_bytes;
        ioctl(vfd, VIDIOC_QBUF, &q0);
        enum v4l2_buf_type type = V4L2_BUF_TYPE_VIDEO_OUTPUT;
        if (ioctl(vfd, VIDIOC_STREAMON, &type) < 0) { free(bufs); close(vfd); usleep(500000); continue; }

        uint32_t next_free_idx = 1;
        int ifd = inotify_init1(IN_NONBLOCK);
        int wd = (ifd >= 0) ? inotify_add_watch(ifd, dev_path, IN_OPEN | IN_CLOSE_WRITE | IN_CLOSE_NOWRITE) : -1;
        if (ifd >= 0 && is_mjpg) {
            char *pid_str = (char *)calloc(32, 1);
            char *wpath = (char *)calloc(128, 1);
            FILE *fp = popen("lxc-info -P /var/lib/waydroid/lxc -n waydroid -pH 2>/dev/null", "r");
            if (fp && pid_str && wpath) {
                if (fgets(pid_str, 32, fp)) {
                    long wpid = strtol(pid_str, NULL, 10);
                    if (wpid > 1) {
                        snprintf(wpath, 128, "/proc/%ld/root%s", wpid, dev_path);
                        inotify_add_watch(ifd, wpath, IN_OPEN | IN_CLOSE_WRITE | IN_CLOSE_NOWRITE);
                    }
                }
            }
            if (fp) pclose(fp);
            free(wpath);
            free(pid_str);
        }
        int readers = 0; uint64_t zero_since_ms = 0;

        while (wd >= 0) {
            if (readers <= 0) {
                struct pollfd pfd = { .fd = ifd, .events = POLLIN, .revents = 0 };
                if (poll(&pfd, 1, -1) <= 0) continue;
                drain_inotify(ifd, &readers, &zero_since_ms);
                if (readers <= 0) continue;
            }
            int sfd = connect_camera_socket(sock_path);
            if (sfd < 0) { usleep(100000); drain_inotify(ifd, &readers, &zero_since_ms); continue; }

            for (;;) {
                struct pollfd *pfds = (struct pollfd *)calloc(2, sizeof(struct pollfd));
                (pfds + 0)->fd = sfd; (pfds + 0)->events = POLLIN;
                (pfds + 1)->fd = ifd; (pfds + 1)->events = POLLIN;
                int pr = poll(pfds, 2, 100);
                short rev0 = (pfds + 0)->revents, rev1 = (pfds + 1)->revents;
                free(pfds);
                if (pr < 0) break;
                if (rev1 & POLLIN) drain_inotify(ifd, &readers, &zero_since_ms);
                if (readers <= 0 && zero_since_ms > 0 && (now_ms() - zero_since_ms >= 400ULL)) break;
                if (rev0 & (POLLERR | POLLHUP)) break;
                if (!(rev0 & POLLIN)) continue;

                struct FrameHeader hdr;
                if (read_exact(sfd, &hdr, sizeof(hdr)) < 0 || hdr.magic != MAGIC_LIMG || hdr.payload_len == 0 || hdr.payload_len > 32 * 1024 * 1024) break;
                size_t to_read = hdr.payload_len <= i420_bytes ? hdr.payload_len : i420_bytes;
                if (read_exact(sfd, i420_buf, to_read) < 0) break;
                if (hdr.payload_len > to_read) {
                    uint8_t *sink = (uint8_t *)malloc(65536);
                    size_t rem = hdr.payload_len - to_read;
                    while (rem > 0 && sink) { size_t chunk = rem < 65536 ? rem : 65536; if (read_exact(sfd, sink, chunk) < 0) break; rem -= chunk; }
                    free(sink);
                }

                uint32_t target_idx = 0;
                if (next_free_idx < n_bufs) target_idx = next_free_idx++;
                else {
                    struct v4l2_buffer dq; memset(&dq, 0, sizeof(dq));
                    dq.type = V4L2_BUF_TYPE_VIDEO_OUTPUT; dq.memory = V4L2_MEMORY_MMAP;
                    if (ioctl(vfd, VIDIOC_DQBUF, &dq) < 0) break;
                    target_idx = dq.index;
                }

                size_t out_len = 0;
                if (to_read == i420_bytes) {
                    if (is_mjpg) out_len = encode_i420_mjpeg(i420_buf, (uint8_t *)(bufs + target_idx)->start, (bufs + target_idx)->length, DEF_W, DEF_H);
                    else if ((bufs + target_idx)->length >= i420_bytes) { memcpy((bufs + target_idx)->start, i420_buf, i420_bytes); out_len = i420_bytes; }
                }

                if (out_len > 0) {
                    struct v4l2_buffer qb; memset(&qb, 0, sizeof(qb));
                    qb.type = V4L2_BUF_TYPE_VIDEO_OUTPUT; qb.memory = V4L2_MEMORY_MMAP;
                    qb.index = target_idx; qb.bytesused = (uint32_t)out_len;
                    if (ioctl(vfd, VIDIOC_QBUF, &qb) < 0) break;
                }
            }
            close(sfd);
        }
        if (ifd >= 0) close(ifd);
        ioctl(vfd, VIDIOC_STREAMOFF, &type);
        for (uint32_t i = 0; i < n_bufs; i++)
            if ((bufs + i)->start && (bufs + i)->start != MAP_FAILED) munmap((bufs + i)->start, (bufs + i)->length);
        free(bufs); close(vfd); usleep(250000);
    }
}
