#define _GNU_SOURCE
#include <errno.h>
#include <linux/bpf.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/syscall.h>
#include <unistd.h>

static int sys_bpf(int cmd, union bpf_attr *attr, unsigned int size) {
    return (int)syscall(__NR_bpf, cmd, attr, size);
}

static void dump_map(const char *path, uint32_t max_k, uint32_t val_sz) {
    union bpf_attr attr = {0};
    attr.pathname = (__u64)(unsigned long)path;
    int fd = sys_bpf(BPF_OBJ_GET, &attr, sizeof(attr));
    if (fd < 0) { printf("%s: open err %d\n", path, errno); return; }
    for (uint32_t k = 0; k < max_k; k++) {
        uint8_t val = {0};
        union bpf_attr la = {0};
        la.map_fd = fd;
        la.key = (__u64)(unsigned long)&k;
        la.value = (__u64)(unsigned long)val;
        if (sys_bpf(BPF_MAP_LOOKUP_ELEM, &la, sizeof(la)) == 0) {
            printf("%s[%u] =", path, k);
            for (uint32_t b = 0; b < val_sz; b++) printf(" %02x", val[b]);
            printf("\n");
        }
    }
    close(fd);
}

int main(void) {
    dump_map("/sys/fs/bpf/netd_shared/map_netd_configuration_map", 2, 4);
    dump_map("/sys/fs/bpf/netd_shared/map_netd_data_saver_enabled_map", 1, 1);
    dump_map("/sys/fs/bpf/netd_shared/map_netd_permission_propagation_enabled_map", 1, 1);
    dump_map("/sys/fs/bpf/netd_shared/map_netd_local_net_note_op_enabled_map", 1, 1);
    dump_map("/sys/fs/bpf/netd_shared/map_netd_local_net_cache_generation_id_map", 1, 8);
    dump_map("/sys/fs/bpf/netd_shared/map_netd_loopback_checks_enabled_map", 1, 1);
    return 0;
}
