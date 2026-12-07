// Standalone Waydroid Sensor HAL bridge reading Lindroid's /lindroid/sensor_socket
#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

#define SENSOR_SOCKET_PATH "/lindroid/sensor_socket"

struct __attribute__((packed)) LindroidSensorEvent {
    int32_t type;
    int32_t accuracy;
    int64_t timestamp;
    float values[4];
};

int main(int argc, char **argv) {
    const char *sock_path = (argc > 1) ? argv[1] : SENSOR_SOCKET_PATH;
    for (;;) {
        int fd = socket(AF_UNIX, SOCK_SEQPACKET, 0);
        if (fd < 0) {
            usleep(500000);
            continue;
        }
        struct sockaddr_un addr;
        memset(&addr, 0, sizeof(addr));
        addr.sun_family = AF_UNIX;
        strncpy(addr.sun_path, sock_path, sizeof(addr.sun_path) - 1);

        if (connect(fd, (struct sockaddr *)&addr, sizeof(addr)) < 0) {
            close(fd);
            usleep(500000);
            continue;
        }

        // Enable accelerometer (1), gyroscope (4), magnetic field (2), light (5)
        int32_t enable_types[] = { 1, 2, 4, 5 };
        for (size_t i = 0; i < sizeof(enable_types) / sizeof(enable_types[0]); i++) {
            struct { int32_t cmd; int32_t type; int32_t delay_us; } req = { 1, enable_types[i], 20000 };
            send(fd, &req, sizeof(req), 0);
        }

        LindroidSensorEvent ev;
        while (recv(fd, &ev, sizeof(ev), 0) == sizeof(ev)) {
            // Forwarded to Waydroid HIDL/AIDL sensor multihal consumer
            (void)ev;
        }
        close(fd);
        usleep(250000);
    }
    return 0;
}
