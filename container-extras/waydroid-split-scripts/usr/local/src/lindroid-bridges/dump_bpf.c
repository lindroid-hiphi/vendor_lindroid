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

int main(int argc, char **argv) {
    uint32_t id = argc > 1 ? (uint32_t)atoi(argv[1]) : 18;
    union bpf_attr fd_attr = {0};
    fd_attr.prog_id = id;
    int pfd = sys_bpf(BPF_PROG_GET_FD_BY_ID, &fd_attr, sizeof(fd_attr));
    if (pfd < 0) { perror("BPF_PROG_GET_FD_BY_ID"); return 1; }

    struct bpf_prog_info info = {0};
    union bpf_attr iattr = {0};
    iattr.info.bpf_fd = pfd;
    iattr.info.info_len = sizeof(info);
    iattr.info.info = (__u64)(unsigned long)&info;
    if (sys_bpf(BPF_OBJ_GET_INFO_BY_FD, &iattr, sizeof(iattr)) < 0) {
        perror("BPF_OBJ_GET_INFO_BY_FD");
        return 1;
    }

    printf("prog id=%u name=%s type=%u xlated_len=%u nr_map_ids=%u\n",
           info.id, info.name, info.type, info.xlated_prog_len, info.nr_map_ids);

    uint32_t *map_ids = calloc(info.nr_map_ids + 1, sizeof(uint32_t));
    struct bpf_insn *insns = calloc(info.xlated_prog_len / 8 + 1, sizeof(struct bpf_insn));

    memset(&info, 0, sizeof(info));
    info.xlated_prog_len = 4096 * 8;
    info.xlated_prog_insns = (__u64)(unsigned long)insns;
    info.nr_map_ids = 32;
    info.map_ids = (__u64)(unsigned long)map_ids;
    sys_bpf(BPF_OBJ_GET_INFO_BY_FD, &iattr, sizeof(iattr));

    for (uint32_t m = 0; m < info.nr_map_ids; m++) {
        struct bpf_map_info minfo = {0};
        union bpf_attr mf = {0}, mi = {0};
        mf.map_id = map_ids[m];
        int mfd = sys_bpf(BPF_MAP_GET_FD_BY_ID, &mf, sizeof(mf));
        if (mfd >= 0) {
            mi.info.bpf_fd = mfd;
            mi.info.info_len = sizeof(minfo);
            mi.info.info = (__u64)(unsigned long)&minfo;
            sys_bpf(BPF_OBJ_GET_INFO_BY_FD, &mi, sizeof(mi));
            printf("  map[%u]: id=%u name=%s type=%u key_size=%u val_size=%u max=%u\n",
                   m, minfo.id, minfo.name, minfo.type, minfo.key_size, minfo.value_size, minfo.max_entries);
            close(mfd);
        }
    }

    uint32_t n = info.xlated_prog_len / 8;
    for (uint32_t i = 0; i < n; i++) {
        printf("%3u: code=0x%02x dst=%u src=%u off=%d imm=0x%x\n",
               i, insns[i].code, insns[i].dst_reg, insns[i].src_reg, insns[i].off, insns[i].imm);
    }
    close(pfd);
    return 0;
}
