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

struct MmapBuf {
    void *start;
    size_t length;
};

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

static int configure_v4l2(int vfd, uint32_t w, uint32_t h) {
    struct v4l2_format fmt;
    memset(&fmt, 0, sizeof(fmt));
    fmt.type = V4L2_BUF_TYPE_VIDEO_OUTPUT;
    fmt.fmt.pix.width = w;
    fmt.fmt.pix.height = h;
    fmt.fmt.pix.pixelformat = V4L2_PIX_FMT_YUV420;
    fmt.fmt.pix.field = V4L2_FIELD_NONE;
    fmt.fmt.pix.bytesperline = w;
    fmt.fmt.pix.sizeimage = w * h * 3 / 2;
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
            if (ev->mask & IN_OPEN) {
                (*readers)++;
                *zero_since_ms = 0;
            }
            if (ev->mask & (IN_CLOSE_WRITE | IN_CLOSE_NOWRITE)) {
                if (*readers > 0) (*readers)--;
                if (*readers == 0 && *zero_since_ms == 0) {
                    *zero_since_ms = now_ms();
                }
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

    if (connect(sfd, (struct sockaddr *)&addr, sizeof(addr)) < 0) {
        close(sfd);
        return -1;
    }
    return sfd;
}

int main(int argc, char **argv) {
    if (argc < 3) {
        fprintf(stderr, "Usage: %s <socket_path> <video_dev>\n", *(argv + 0));
        return 1;
    }
    const char *sock_path = *(argv + 1);
    const char *dev_path = *(argv + 2);

    for (;;) {
        int vfd = open(dev_path, O_RDWR);
        if (vfd < 0) {
            usleep(500000);
            continue;
        }
        if (configure_v4l2(vfd, DEF_W, DEF_H) < 0) {
            close(vfd);
            usleep(500000);
            continue;
        }

        struct v4l2_requestbuffers req;
        memset(&req, 0, sizeof(req));
        req.count = NUM_BUFS;
        req.type = V4L2_BUF_TYPE_VIDEO_OUTPUT;
        req.memory = V4L2_MEMORY_MMAP;
        if (ioctl(vfd, VIDIOC_REQBUFS, &req) < 0 || req.count == 0) {
            close(vfd);
            usleep(500000);
            continue;
        }

        uint32_t n_bufs = req.count;
        struct MmapBuf *bufs = (struct MmapBuf *)calloc(n_bufs, sizeof(struct MmapBuf));
        size_t frame_bytes = DEF_W * DEF_H * 3 / 2;

        for (uint32_t i = 0; i < n_bufs; i++) {
            struct v4l2_buffer b;
            memset(&b, 0, sizeof(b));
            b.type = V4L2_BUF_TYPE_VIDEO_OUTPUT;
            b.memory = V4L2_MEMORY_MMAP;
            b.index = i;
            if (ioctl(vfd, VIDIOC_QUERYBUF, &b) < 0) break;
            (bufs + i)->length = b.length;
            (bufs + i)->start = mmap(NULL, b.length, PROT_READ | PROT_WRITE, MAP_SHARED, vfd, b.m.offset);
            if ((bufs + i)->start && (bufs + i)->start != MAP_FAILED) {
                memset((bufs + i)->start, 16, DEF_W * DEF_H);
                memset((uint8_t *)(bufs + i)->start + DEF_W * DEF_H, 128, frame_bytes - DEF_W * DEF_H);
            }
        }

        struct v4l2_buffer q0;
        memset(&q0, 0, sizeof(q0));
        q0.type = V4L2_BUF_TYPE_VIDEO_OUTPUT;
        q0.memory = V4L2_MEMORY_MMAP;
        q0.index = 0;
        q0.bytesused = (uint32_t)frame_bytes;
        ioctl(vfd, VIDIOC_QBUF, &q0);

        enum v4l2_buf_type type = V4L2_BUF_TYPE_VIDEO_OUTPUT;
        if (ioctl(vfd, VIDIOC_STREAMON, &type) < 0) {
            free(bufs);
            close(vfd);
            usleep(500000);
            continue;
        }

        uint32_t next_free_idx = 1;
        int ifd = inotify_init1(IN_NONBLOCK);
        int wd = (ifd >= 0) ? inotify_add_watch(ifd, dev_path, IN_OPEN | IN_CLOSE_WRITE | IN_CLOSE_NOWRITE) : -1;
        int readers = 0;
        uint64_t zero_since_ms = 0;

        while (wd >= 0) {
            if (readers <= 0) {
                struct pollfd pfd = { .fd = ifd, .events = POLLIN, .revents = 0 };
                if (poll(&pfd, 1, -1) <= 0) continue;
                drain_inotify(ifd, &readers, &zero_since_ms);
                if (readers <= 0) continue;
            }

            int sfd = connect_camera_socket(sock_path);
            if (sfd < 0) {
                usleep(100000);
                drain_inotify(ifd, &readers, &zero_since_ms);
                continue;
            }

            fprintf(stderr, "Streaming %s -> %s (readers=%d)\n", sock_path, dev_path, readers);

            for (;;) {
                struct pollfd *pfds = (struct pollfd *)calloc(2, sizeof(struct pollfd));
                (pfds + 0)->fd = sfd;
                (pfds + 0)->events = POLLIN;
                (pfds + 1)->fd = ifd;
                (pfds + 1)->events = POLLIN;
                int pr = poll(pfds, 2, 100);
                short rev0 = (pfds + 0)->revents;
                short rev1 = (pfds + 1)->revents;
                free(pfds);

                if (pr < 0) break;
                if (rev1 & POLLIN) {
                    drain_inotify(ifd, &readers, &zero_since_ms);
                }
                if (readers <= 0 && zero_since_ms > 0 && (now_ms() - zero_since_ms >= 400ULL)) {
                    break;
                }
                if (rev0 & (POLLERR | POLLHUP)) break;
                if (!(rev0 & POLLIN)) continue;

                struct FrameHeader hdr;
                if (read_exact(sfd, &hdr, sizeof(hdr)) < 0 || hdr.magic != MAGIC_LIMG || hdr.payload_len == 0 || hdr.payload_len > 32 * 1024 * 1024) {
                    break;
                }

                uint32_t target_idx = 0;
                if (next_free_idx < n_bufs) {
                    target_idx = next_free_idx++;
                } else {
                    struct v4l2_buffer dq;
                    memset(&dq, 0, sizeof(dq));
                    dq.type = V4L2_BUF_TYPE_VIDEO_OUTPUT;
                    dq.memory = V4L2_MEMORY_MMAP;
                    if (ioctl(vfd, VIDIOC_DQBUF, &dq) < 0) break;
                    target_idx = dq.index;
                }

                size_t copy_len = hdr.payload_len < (bufs + target_idx)->length ? hdr.payload_len : (bufs + target_idx)->length;
                if (read_exact(sfd, (bufs + target_idx)->start, copy_len) < 0) break;
                if (hdr.payload_len > copy_len) {
                    uint8_t *sink = (uint8_t *)malloc(65536);
                    size_t rem = hdr.payload_len - copy_len;
                    while (rem > 0 && sink) {
                        size_t chunk = rem < 65536 ? rem : 65536;
                        if (read_exact(sfd, sink, chunk) < 0) break;
                        rem -= chunk;
                    }
                    free(sink);
                }

                struct v4l2_buffer qb;
                memset(&qb, 0, sizeof(qb));
                qb.type = V4L2_BUF_TYPE_VIDEO_OUTPUT;
                qb.memory = V4L2_MEMORY_MMAP;
                qb.index = target_idx;
                qb.bytesused = (uint32_t)copy_len;
                if (ioctl(vfd, VIDIOC_QBUF, &qb) < 0) break;
            }

            close(sfd);
            fprintf(stderr, "Disconnected %s after 400ms idle (readers=%d)\n", sock_path, readers);
        }

        if (ifd >= 0) close(ifd);
        ioctl(vfd, VIDIOC_STREAMOFF, &type);
        for (uint32_t i = 0; i < n_bufs; i++) {
            if ((bufs + i)->start && (bufs + i)->start != MAP_FAILED)
                munmap((bufs + i)->start, (bufs + i)->length);
        }
        free(bufs);
        close(vfd);
        usleep(250000);
    }
    return 0;
}
