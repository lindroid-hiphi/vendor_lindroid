#include <sys/stat.h>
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

#define MAGIC_LCAP 0x5041434C
#define MAGIC_LREQ 0x5145524C
#define MAGIC_LIMG 0x474D494C
#define DEF_W 1920
#define DEF_H 1080
#define DEF_FPS 30
#define NUM_BUFS 4
#define MAX_CAPS 64

struct __attribute__((packed)) CapHeader {
    uint32_t magic;
    uint32_t num_modes;
    uint32_t num_fps;
};

struct __attribute__((packed)) ModePair {
    uint32_t a;
    uint32_t b;
};

struct __attribute__((packed)) ReqPacket {
    uint32_t magic;
    uint32_t width;
    uint32_t height;
    uint32_t fps;
};

struct __attribute__((packed)) FrameHeader {
    uint32_t magic;
    uint32_t width;
    uint32_t height;
    uint32_t payload_len;
};

struct CamCaps {
    uint32_t num_modes;
    struct ModePair modes[MAX_CAPS];
    uint32_t num_fps;
    struct ModePair fps[MAX_CAPS];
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

static int write_exact(int fd, const void *buf, size_t len) {
    const uint8_t *p = (const uint8_t *)buf;
    size_t sent = 0;
    while (sent < len) {
        ssize_t n = send(fd, p + sent, len - sent, MSG_NOSIGNAL);
        if (n <= 0) return -1;
        sent += (size_t)n;
    }
    return 0;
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

static int read_lcap_packet(int sfd, struct CamCaps *caps) {
    struct CapHeader hdr;
    if (read_exact(sfd, &hdr, sizeof(hdr)) < 0) return -1;
    if (hdr.magic != MAGIC_LCAP || hdr.num_modes > 256 || hdr.num_fps > 256) return -1;

    memset(caps, 0, sizeof(*caps));
    for (uint32_t i = 0; i < hdr.num_modes; i++) {
        struct ModePair mp;
        if (read_exact(sfd, &mp, sizeof(mp)) < 0) return -1;
        if (caps->num_modes < MAX_CAPS) caps->modes[caps->num_modes++] = mp;
    }
    for (uint32_t i = 0; i < hdr.num_fps; i++) {
        struct ModePair fp;
        if (read_exact(sfd, &fp, sizeof(fp)) < 0) return -1;
        if (caps->num_fps < MAX_CAPS) caps->fps[caps->num_fps++] = fp;
    }
    return 0;
}

static void save_caps_file(const char *dev_path, const struct CamCaps *caps) {
    const char *base = strrchr(dev_path, '/');
    base = base ? base + 1 : dev_path;
    mkdir("/run/lindroid", 0755);
    char out_path[128];
    snprintf(out_path, sizeof(out_path), "/run/lindroid/%s.caps", base);
    FILE *f = fopen(out_path, "w");
    if (!f) return;
    for (uint32_t i = 0; i < caps->num_modes; i++) {
        fprintf(f, "mode=%ux%u\n", caps->modes[i].a, caps->modes[i].b);
    }
    for (uint32_t i = 0; i < caps->num_fps; i++) {
        fprintf(f, "fps=%u-%u\n", caps->fps[i].a, caps->fps[i].b);
    }
    fclose(f);
}

static int send_mode_request(int sfd, uint32_t w, uint32_t h, uint32_t fps) {
    struct ReqPacket req = {
        .magic = MAGIC_LREQ,
        .width = w,
        .height = h,
        .fps = fps
    };
    return write_exact(sfd, &req, sizeof(req));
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
    cinfo.comp_info[0].h_samp_factor = 2; cinfo.comp_info[0].v_samp_factor = 2;
    cinfo.comp_info[1].h_samp_factor = 1; cinfo.comp_info[1].v_samp_factor = 1;
    cinfo.comp_info[2].h_samp_factor = 1; cinfo.comp_info[2].v_samp_factor = 1;

    jpeg_start_compress(&cinfo, TRUE);

    const uint8_t *y_plane = i420;
    const uint8_t *u_plane = i420 + (size_t)w * h;
    const uint8_t *v_plane = u_plane + ((size_t)w * h) / 4;

    JSAMPROW *y_rows = (JSAMPROW *)malloc(16 * sizeof(JSAMPROW));
    JSAMPROW *u_rows = (JSAMPROW *)malloc(8 * sizeof(JSAMPROW));
    JSAMPROW *v_rows = (JSAMPROW *)malloc(8 * sizeof(JSAMPROW));
    JSAMPARRAY *planes = (JSAMPARRAY *)malloc(3 * sizeof(JSAMPARRAY));
    *(planes + 0) = y_rows; *(planes + 1) = u_rows; *(planes + 2) = v_rows;

    for (uint32_t y = 0; y < h; y += 16) {
        for (int i = 0; i < 16; i++) {
            uint32_t row = (y + (uint32_t)i < h) ? (y + (uint32_t)i) : (h - 1);
            *(y_rows + i) = (JSAMPROW)(y_plane + (size_t)row * w);
        }
        for (int i = 0; i < 8; i++) {
            uint32_t row = ((y / 2) + (uint32_t)i < (h / 2)) ? ((y / 2) + (uint32_t)i) : ((h / 2) - 1);
            *(u_rows + i) = (JSAMPROW)(u_plane + (size_t)row * (w / 2));
            *(v_rows + i) = (JSAMPROW)(v_plane + (size_t)row * (w / 2));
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

static void query_v4l2_requested_mode(int vfd, uint32_t *out_w, uint32_t *out_h, uint32_t *out_fps) {
    struct v4l2_format fmt;
    memset(&fmt, 0, sizeof(fmt));
    fmt.type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
    if (ioctl(vfd, VIDIOC_G_FMT, &fmt) == 0 && fmt.fmt.pix.width > 0 && fmt.fmt.pix.height > 0) {
        *out_w = fmt.fmt.pix.width;
        *out_h = fmt.fmt.pix.height;
    } else {
        *out_w = DEF_W;
        *out_h = DEF_H;
    }
    struct v4l2_streamparm parm;
    memset(&parm, 0, sizeof(parm));
    parm.type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
    if (ioctl(vfd, VIDIOC_G_PARM, &parm) == 0 &&
        parm.parm.capture.timeperframe.numerator > 0 &&
        parm.parm.capture.timeperframe.denominator > 0) {
        *out_fps = parm.parm.capture.timeperframe.denominator / parm.parm.capture.timeperframe.numerator;
    } else {
        *out_fps = DEF_FPS;
    }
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

static int setup_mmap_buffers(int vfd, struct MmapBuf **out_bufs, uint32_t *out_nbufs) {
    struct v4l2_requestbuffers req;
    memset(&req, 0, sizeof(req));
    req.count = NUM_BUFS;
    req.type = V4L2_BUF_TYPE_VIDEO_OUTPUT;
    req.memory = V4L2_MEMORY_MMAP;
    if (ioctl(vfd, VIDIOC_REQBUFS, &req) < 0 || req.count == 0) return -1;

    uint32_t n_bufs = req.count;
    struct MmapBuf *bufs = (struct MmapBuf *)calloc(n_bufs, sizeof(struct MmapBuf));
    if (!bufs) return -1;

    for (uint32_t i = 0; i < n_bufs; i++) {
        struct v4l2_buffer b;
        memset(&b, 0, sizeof(b));
        b.type = V4L2_BUF_TYPE_VIDEO_OUTPUT;
        b.memory = V4L2_MEMORY_MMAP;
        b.index = i;
        if (ioctl(vfd, VIDIOC_QUERYBUF, &b) < 0) { free(bufs); return -1; }
        bufs[i].length = b.length;
        bufs[i].start = mmap(NULL, b.length, PROT_READ | PROT_WRITE, MAP_SHARED, vfd, b.m.offset);
        if (!bufs[i].start || bufs[i].start == MAP_FAILED) { free(bufs); return -1; }
    }
    enum v4l2_buf_type type = V4L2_BUF_TYPE_VIDEO_OUTPUT;
    if (ioctl(vfd, VIDIOC_STREAMON, &type) < 0) { free(bufs); return -1; }

    *out_bufs = bufs;
    *out_nbufs = n_bufs;
    return 0;
}

static void teardown_mmap_buffers(int vfd, struct MmapBuf *bufs, uint32_t n_bufs) {
    enum v4l2_buf_type type = V4L2_BUF_TYPE_VIDEO_OUTPUT;
    ioctl(vfd, VIDIOC_STREAMOFF, &type);
    if (bufs) {
        for (uint32_t i = 0; i < n_bufs; i++) {
            if (bufs[i].start && bufs[i].start != MAP_FAILED) {
                munmap(bufs[i].start, bufs[i].length);
            }
        }
        free(bufs);
    }
    struct v4l2_requestbuffers req;
    memset(&req, 0, sizeof(req));
    req.count = 0;
    req.type = V4L2_BUF_TYPE_VIDEO_OUTPUT;
    req.memory = V4L2_MEMORY_MMAP;
    ioctl(vfd, VIDIOC_REQBUFS, &req);
}

int main(int argc, char **argv) {
    if (argc < 3) return 1;
    const char *sock_path = argv[1], *dev_path = argv[2];
    int is_mjpg = (argc >= 4 && strcmp(argv[3], "mjpg") == 0) ? 1 : 0;

    size_t i420_cap = (size_t)DEF_W * DEF_H * 3 / 2;
    uint8_t *i420_buf = (uint8_t *)malloc(i420_cap);
    if (!i420_buf) return 1;

    struct CamCaps caps;
    memset(&caps, 0, sizeof(caps));

    /* Probe initial LCAP capability broadcast from host without starting physical sensor */
    for (int attempt = 0; attempt < 15; attempt++) {
        int pfd = connect_camera_socket(sock_path);
        if (pfd >= 0) {
            if (read_lcap_packet(pfd, &caps) == 0 && caps.num_modes > 0) {
                save_caps_file(dev_path, &caps);
                fprintf(stderr, "Received LCAP on %s: %u modes (top %ux%u), %u fps ranges\n",
                        sock_path, caps.num_modes, caps.modes[0].a, caps.modes[0].b, caps.num_fps);
            }
            send_mode_request(pfd, 0, 0, 0);
            close(pfd);
            break;
        }
        usleep(200000);
    }

    for (;;) {
        int vfd = open(dev_path, O_RDWR | O_NONBLOCK);
        if (vfd < 0) { usleep(500000); continue; }

        uint32_t cur_w = (caps.num_modes > 0) ? caps.modes[0].a : DEF_W;
        uint32_t cur_h = (caps.num_modes > 0) ? caps.modes[0].b : DEF_H;
        if (cur_w > 1920 || cur_h > 1080) { cur_w = DEF_W; cur_h = DEF_H; }

        if (configure_v4l2(vfd, cur_w, cur_h, is_mjpg) < 0) { close(vfd); usleep(500000); continue; }

        struct MmapBuf *bufs = NULL;
        uint32_t n_bufs = 0;
        if (setup_mmap_buffers(vfd, &bufs, &n_bufs) < 0) { close(vfd); usleep(500000); continue; }

        uint32_t next_free_idx = 0;
        struct stat st_watched;
        ino_t watched_ino = (stat(dev_path, &st_watched) == 0) ? st_watched.st_ino : 0;
        int ifd = inotify_init1(IN_NONBLOCK);
        int wd = (ifd >= 0) ? inotify_add_watch(ifd, dev_path, IN_OPEN | IN_CLOSE_WRITE | IN_CLOSE_NOWRITE | IN_DELETE_SELF) : -1;
        int readers = 0;
        uint64_t zero_since_ms = 0;

        while (wd >= 0) {
            if (readers <= 0) {
                struct pollfd pfd = { .fd = ifd, .events = POLLIN, .revents = 0 };
                int pr = poll(&pfd, 1, 250);
                struct stat st_cur;
                if (stat(dev_path, &st_cur) != 0 || st_cur.st_ino != watched_ino) break;
                if (pr <= 0) continue;
                drain_inotify(ifd, &readers, &zero_since_ms);
                if (readers <= 0) continue;
                usleep(75000);
                drain_inotify(ifd, &readers, &zero_since_ms);
                if (readers <= 0) continue;
            }

            uint32_t req_w = cur_w, req_h = cur_h, req_fps = DEF_FPS;
            query_v4l2_requested_mode(vfd, &req_w, &req_h, &req_fps);

            int sfd = connect_camera_socket(sock_path);
            if (sfd < 0) { usleep(100000); drain_inotify(ifd, &readers, &zero_since_ms); continue; }

            if (read_lcap_packet(sfd, &caps) == 0 && caps.num_modes > 0) {
                save_caps_file(dev_path, &caps);
            }
            send_mode_request(sfd, req_w, req_h, req_fps);
            int warmup_skip = 0;

            for (;;) {
                struct pollfd pfds[2] = {
                    { .fd = sfd, .events = POLLIN },
                    { .fd = ifd, .events = POLLIN }
                };
                int pr = poll(pfds, 2, 100);
                if (pr < 0) break;
                if (pfds[1].revents & POLLIN) drain_inotify(ifd, &readers, &zero_since_ms);
                if (readers <= 0 && zero_since_ms > 0 && (now_ms() - zero_since_ms >= 1200ULL)) break;
                if (pfds[0].revents & (POLLERR | POLLHUP)) break;
                if (!(pfds[0].revents & POLLIN)) continue;

                struct FrameHeader hdr;
                if (read_exact(sfd, &hdr, sizeof(hdr)) < 0 || hdr.magic != MAGIC_LIMG || hdr.payload_len == 0 || hdr.payload_len > 32 * 1024 * 1024) break;

                if (hdr.payload_len > i420_cap) {
                    uint8_t *nb = (uint8_t *)realloc(i420_buf, hdr.payload_len);
                    if (!nb) break;
                    i420_buf = nb;
                    i420_cap = hdr.payload_len;
                }
                if (read_exact(sfd, i420_buf, hdr.payload_len) < 0) break;
                int min_warmup = strstr(sock_path, "camera0") ? 6 : 4;
                if (warmup_skip++ < min_warmup) continue;

                if (hdr.width != cur_w || hdr.height != cur_h) {
                    teardown_mmap_buffers(vfd, bufs, n_bufs);
                    bufs = NULL;
                    cur_w = hdr.width;
                    cur_h = hdr.height;
                    if (configure_v4l2(vfd, cur_w, cur_h, is_mjpg) < 0 ||
                        setup_mmap_buffers(vfd, &bufs, &n_bufs) < 0) {
                        break;
                    }
                    next_free_idx = 0;
                }

                size_t expected_i420 = (size_t)cur_w * cur_h * 3 / 2;
                if (hdr.payload_len != expected_i420) continue;

                uint32_t target_idx = 0;
                if (next_free_idx < n_bufs) target_idx = next_free_idx++;
                else {
                    struct v4l2_buffer dq;
                    memset(&dq, 0, sizeof(dq));
                    dq.type = V4L2_BUF_TYPE_VIDEO_OUTPUT;
                    dq.memory = V4L2_MEMORY_MMAP;
                    if (ioctl(vfd, VIDIOC_DQBUF, &dq) < 0) {
                        if (errno == EAGAIN || errno == EINTR) continue;
                        break;
                    }
                    target_idx = dq.index;
                }

                size_t out_len = 0;
                if (is_mjpg) {
                    out_len = encode_i420_mjpeg(i420_buf, (uint8_t *)bufs[target_idx].start, bufs[target_idx].length, cur_w, cur_h);
                } else if (bufs[target_idx].length >= expected_i420) {
                    memcpy(bufs[target_idx].start, i420_buf, expected_i420);
                    out_len = expected_i420;
                }

                if (out_len > 0) {
                    struct v4l2_buffer qb;
                    memset(&qb, 0, sizeof(qb));
                    qb.type = V4L2_BUF_TYPE_VIDEO_OUTPUT;
                    qb.memory = V4L2_MEMORY_MMAP;
                    qb.index = target_idx;
                    qb.bytesused = (uint32_t)out_len;
                    if (ioctl(vfd, VIDIOC_QBUF, &qb) < 0) break;
                }
            }
            close(sfd);
            if (!bufs) break;
        }
        if (ifd >= 0) close(ifd);
        teardown_mmap_buffers(vfd, bufs, n_bufs);
        close(vfd);
        usleep(100000);
    }
}
