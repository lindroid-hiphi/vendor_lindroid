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

static void drain_inotify(int ifd, int *readers) {
    char ibuf[4096];
    for (;;) {
        ssize_t ilen = read(ifd, ibuf, sizeof(ibuf));
        if (ilen <= 0) break;
        for (ssize_t off = 0; off < ilen; ) {
            struct inotify_event *ev = (struct inotify_event *)(ibuf + off);
            if (ev->mask & IN_OPEN) (*readers)++;
            if (ev->mask & (IN_CLOSE_WRITE | IN_CLOSE_NOWRITE)) {
                if (*readers > 0) (*readers)--;
            }
            off += sizeof(struct inotify_event) + ev->len;
        }
    }
}

int main(int argc, char **argv) {
    if (argc < 3) {
        fprintf(stderr, "Usage: %s <socket_path> <video_dev>\n", argv[0]);
        return 1;
    }
    const char *sock_path = argv[1];
    const char *dev_path = argv[2];

    for (;;) {
        int vfd = open(dev_path, O_RDWR);
        if (vfd < 0) {
            usleep(500000);
            continue;
        }
        if (configure_v4l2(vfd, DEF_W, DEF_H) == 0) {
            size_t y_sz = DEF_W * DEF_H;
            size_t tot = y_sz * 3 / 2;
            uint8_t *blank = (uint8_t *)malloc(tot);
            if (blank) {
                memset(blank, 16, y_sz);
                memset(blank + y_sz, 128, tot - y_sz);
                ssize_t unused = write(vfd, blank, tot);
                (void)unused;
                free(blank);
            }
        }

        int ifd = inotify_init1(IN_NONBLOCK);
        int wd = (ifd >= 0) ? inotify_add_watch(ifd, dev_path, IN_OPEN | IN_CLOSE_WRITE | IN_CLOSE_NOWRITE) : -1;
        int readers = 0;

        while (wd >= 0) {
            if (readers <= 0) {
                struct pollfd pfd = { .fd = ifd, .events = POLLIN };
                if (poll(&pfd, 1, -1) <= 0) continue;
                drain_inotify(ifd, &readers);
                if (readers <= 0) continue;

                usleep(350000);
                drain_inotify(ifd, &readers);
                if (readers <= 0) continue;
            }

            int sfd = socket(AF_UNIX, SOCK_SEQPACKET, 0);
            if (sfd < 0) {
                usleep(200000);
                continue;
            }
            int rcvbuf = 4 * 1024 * 1024;
            setsockopt(sfd, SOL_SOCKET, SO_RCVBUF, &rcvbuf, sizeof(rcvbuf));

            struct sockaddr_un addr;
            memset(&addr, 0, sizeof(addr));
            addr.sun_family = AF_UNIX;
            strncpy(addr.sun_path, sock_path, sizeof(addr.sun_path) - 1);

            if (connect(sfd, (struct sockaddr *)&addr, sizeof(addr)) < 0) {
                close(sfd);
                usleep(200000);
                continue;
            }

            fprintf(stderr, "Active reader (%d): MMAP streaming %s -> %s\n", readers, sock_path, dev_path);
            uint32_t cur_w = 0, cur_h = 0;
            struct MmapBuf bufs[NUM_BUFS];
            memset(bufs, 0, sizeof(bufs));
            uint32_t n_bufs = 0;
            int streaming = 0;

            while (readers > 0) {
                struct pollfd pfds[2] = {
                    { .fd = sfd, .events = POLLIN },
                    { .fd = ifd, .events = POLLIN }
                };
                if (poll(pfds, 2, 1000) < 0) break;

                if (pfds[1].revents & POLLIN) {
                    drain_inotify(ifd, &readers);
                    if (readers <= 0) break;
                }

                if (pfds[0].revents & (POLLERR | POLLHUP)) break;
                if (!(pfds[0].revents & POLLIN)) continue;

                struct FrameHeader hdr;
                if (read_exact(sfd, &hdr, sizeof(hdr)) < 0) break;
                if (hdr.magic != MAGIC_LIMG || hdr.payload_len == 0 || hdr.payload_len > 32 * 1024 * 1024) break;

                if (hdr.width != cur_w || hdr.height != cur_h || !streaming) {
                    if (streaming) {
                        enum v4l2_buf_type type = V4L2_BUF_TYPE_VIDEO_OUTPUT;
                        ioctl(vfd, VIDIOC_STREAMOFF, &type);
                        for (uint32_t i = 0; i < n_bufs; i++) {
                            if (bufs[i].start && bufs[i].start != MAP_FAILED)
                                munmap(bufs[i].start, bufs[i].length);
                        }
                        struct v4l2_requestbuffers req0 = { .count = 0, .type = V4L2_BUF_TYPE_VIDEO_OUTPUT, .memory = V4L2_MEMORY_MMAP };
                        ioctl(vfd, VIDIOC_REQBUFS, &req0);
                        streaming = 0;
                    }

                    if (configure_v4l2(vfd, hdr.width, hdr.height) < 0) break;
                    cur_w = hdr.width;
                    cur_h = hdr.height;

                    struct v4l2_requestbuffers req;
                    memset(&req, 0, sizeof(req));
                    req.count = NUM_BUFS;
                    req.type = V4L2_BUF_TYPE_VIDEO_OUTPUT;
                    req.memory = V4L2_MEMORY_MMAP;
                    if (ioctl(vfd, VIDIOC_REQBUFS, &req) < 0 || req.count == 0) break;
                    n_bufs = req.count;

                    for (uint32_t i = 0; i < n_bufs; i++) {
                        struct v4l2_buffer b;
                        memset(&b, 0, sizeof(b));
                        b.type = V4L2_BUF_TYPE_VIDEO_OUTPUT;
                        b.memory = V4L2_MEMORY_MMAP;
                        b.index = i;
                        if (ioctl(vfd, VIDIOC_QUERYBUF, &b) < 0) break;
                        bufs[i].length = b.length;
                        bufs[i].start = mmap(NULL, b.length, PROT_READ | PROT_WRITE, MAP_SHARED, vfd, b.m.offset);
                    }

                    for (uint32_t i = 0; i < n_bufs; i++) {
                        struct v4l2_buffer b;
                        memset(&b, 0, sizeof(b));
                        b.type = V4L2_BUF_TYPE_VIDEO_OUTPUT;
                        b.memory = V4L2_MEMORY_MMAP;
                        b.index = i;
                        b.bytesused = hdr.payload_len;
                        memset(bufs[i].start, 16, hdr.width * hdr.height);
                        memset((uint8_t *)bufs[i].start + hdr.width * hdr.height, 128, hdr.payload_len - hdr.width * hdr.height);
                        ioctl(vfd, VIDIOC_QBUF, &b);
                    }

                    enum v4l2_buf_type type = V4L2_BUF_TYPE_VIDEO_OUTPUT;
                    if (ioctl(vfd, VIDIOC_STREAMON, &type) < 0) break;
                    streaming = 1;
                }

                struct v4l2_buffer dq;
                memset(&dq, 0, sizeof(dq));
                dq.type = V4L2_BUF_TYPE_VIDEO_OUTPUT;
                dq.memory = V4L2_MEMORY_MMAP;
                if (ioctl(vfd, VIDIOC_DQBUF, &dq) < 0) break;

                size_t copy_len = hdr.payload_len < bufs[dq.index].length ? hdr.payload_len : bufs[dq.index].length;
                if (read_exact(sfd, bufs[dq.index].start, copy_len) < 0) break;
                if (hdr.payload_len > copy_len) {
                    // Drain any remainder
                    uint8_t sink[4096];
                    size_t rem = hdr.payload_len - copy_len;
                    while (rem > 0) {
                        size_t chunk = rem < sizeof(sink) ? rem : sizeof(sink);
                        if (read_exact(sfd, sink, chunk) < 0) break;
                        rem -= chunk;
                    }
                }

                dq.bytesused = (uint32_t)copy_len;
                if (ioctl(vfd, VIDIOC_QBUF, &dq) < 0) break;
            }

            if (streaming) {
                enum v4l2_buf_type type = V4L2_BUF_TYPE_VIDEO_OUTPUT;
                ioctl(vfd, VIDIOC_STREAMOFF, &type);
                for (uint32_t i = 0; i < n_bufs; i++) {
                    if (bufs[i].start && bufs[i].start != MAP_FAILED)
                        munmap(bufs[i].start, bufs[i].length);
                }
            }

            close(sfd);
            fprintf(stderr, "Readers closed: stopped streaming %s\n", sock_path);
        }

        if (ifd >= 0) close(ifd);
        close(vfd);
        usleep(250000);
    }
    return 0;
}
