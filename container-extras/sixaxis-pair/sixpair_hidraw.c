#include <stdio.h>
#include <stdlib.h>
#include <stdint.h>
#include <string.h>
#include <fcntl.h>
#include <unistd.h>
#include <sys/ioctl.h>
#include <linux/hidraw.h>

int main(int argc, char **argv) {
    if (argc < 3) {
        fprintf(stderr, "Usage: %s /dev/hidrawX AA:BB:CC:DD:EE:FF\n", argv[0]);
        return 1;
    }
    unsigned int m[6];
    if (sscanf(argv[2], "%x:%x:%x:%x:%x:%x", &m[0], &m[1], &m[2], &m[3], &m[4], &m[5]) != 6) {
        fprintf(stderr, "Invalid MAC address: %s\n", argv[2]);
        return 1;
    }
    int fd = open(argv[1], O_RDWR);
    if (fd < 0) { perror("open hidraw"); return 1; }

    uint8_t dev_mac[18] = {0};
    dev_mac[0] = 0xf2;
    if (ioctl(fd, HIDIOCGFEATURE(sizeof(dev_mac)), dev_mac) >= 0) {
        printf("Controller BT MAC : %02X:%02X:%02X:%02X:%02X:%02X\n",
               dev_mac[4], dev_mac[5], dev_mac[6], dev_mac[7], dev_mac[8], dev_mac[9]);
    }

    uint8_t cur_master[8] = {0};
    cur_master[0] = 0xf5;
    if (ioctl(fd, HIDIOCGFEATURE(sizeof(cur_master)), cur_master) >= 0) {
        printf("Master Before     : %02X:%02X:%02X:%02X:%02X:%02X\n",
               cur_master[2], cur_master[3], cur_master[4], cur_master[5], cur_master[6], cur_master[7]);
    }

    uint8_t set_master[8] = { 0xf5, 0x01, (uint8_t)m[0], (uint8_t)m[1], (uint8_t)m[2], (uint8_t)m[3], (uint8_t)m[4], (uint8_t)m[5] };
    if (ioctl(fd, HIDIOCSFEATURE(sizeof(set_master)), set_master) < 0) {
        perror("HIDIOCSFEATURE(0xf5)");
        close(fd);
        return 1;
    }

    uint8_t op_enable[5] = { 0xf4, 0x42, 0x03, 0x00, 0x00 };
    ioctl(fd, HIDIOCSFEATURE(sizeof(op_enable)), op_enable);

    memset(cur_master, 0, sizeof(cur_master));
    cur_master[0] = 0xf5;
    if (ioctl(fd, HIDIOCGFEATURE(sizeof(cur_master)), cur_master) >= 0) {
        printf("Master Verified   : %02X:%02X:%02X:%02X:%02X:%02X\n",
               cur_master[2], cur_master[3], cur_master[4], cur_master[5], cur_master[6], cur_master[7]);
    }

    close(fd);
    return 0;
}
