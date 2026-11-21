adbd is already running as root
#define _GNU_SOURCE
#include <errno.h>
#include <linux/bpf.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/syscall.h>
#include <unistd.h>

static int sys_bpf(int cmd, union bpf_attr *attr, unsigned int size) {
    return (int)syscall(__NR_bpf, cmd, attr, size);
}

static int bpf_obj_get(const char *path) {
    union bpf_attr attr = {0};
    attr.pathname = (__u64)(unsigned long)path;
    return sys_bpf(BPF_OBJ_GET, &attr, sizeof(attr));
}

struct uid_owner_val {
    uint32_t iif;
    uint32_t rule;
};

int main(void) {
    /* 1. Grant INTERNET + ACCESS_LOCAL_NETWORK in map_netd_uid_permission_chunk_map (0x03) */
    int chunk_fd = bpf_obj_get("/sys/fs/bpf/netd_shared/map_netd_uid_permission_chunk_map");
    if (chunk_fd >= 0) {
        uint64_t *chunk = calloc(128, sizeof(uint64_t));
        for (uint32_t u = 0; u < 1152; u++) {
            uint32_t index = (u / 9) % 128;
            int shift = ((u % 9) * 7) & 63;
            *(chunk + index) |= (0x03ULL << shift);
        }
        for (uint32_t cid = 0; cid <= 110; cid++) {
            union bpf_attr attr = {0};
            attr.map_fd = chunk_fd;
            attr.key = (__u64)(unsigned long)&cid;
            attr.value = (__u64)(unsigned long)chunk;
            attr.flags = BPF_ANY;
            sys_bpf(BPF_MAP_UPDATE_ELEM, &attr, sizeof(attr));
        }
        free(chunk);
        close(chunk_fd);
    }

    /* 2. Allowlist Waydroid app UIDs in map_netd_uid_owner_map (HAPPY_BOX | DOZABLE | POWERSAVE | RESTRICTED | LOW_POWER_STANDBY | BACKGROUND = 0x1075) */
    int owner_fd = bpf_obj_get("/sys/fs/bpf/netd_shared/map_netd_uid_owner_map");
    if (owner_fd < 0) {
        perror("BPF_OBJ_GET map_netd_uid_owner_map");
        return 1;
    }

    struct uid_owner_val allow = { .iif = 0, .rule = 0x1075 };
    int ok = 0;
    for (uint32_t uid = 10000; uid <= 10500; uid++) {
        union bpf_attr attr = {0};
        attr.map_fd = owner_fd;
        attr.key = (__u64)(unsigned long)&uid;
        attr.value = (__u64)(unsigned long)&allow;
        attr.flags = BPF_ANY;
        if (sys_bpf(BPF_MAP_UPDATE_ELEM, &attr, sizeof(attr)) == 0) ok++;
    }
    for (uint32_t uid = 99000; uid <= 99100; uid++) {
        union bpf_attr attr = {0};
        attr.map_fd = owner_fd;
        attr.key = (__u64)(unsigned long)&uid;
        attr.value = (__u64)(unsigned long)&allow;
        attr.flags = BPF_ANY;
        if (sys_bpf(BPF_MAP_UPDATE_ELEM, &attr, sizeof(attr)) == 0) ok++;
    }
    printf("Allowlisted %d UIDs with rule=0x1075 in map_netd_uid_owner_map\n", ok);
    close(owner_fd);
    return 0;
}
