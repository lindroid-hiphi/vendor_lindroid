#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <linux/bpf.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/syscall.h>
#include <unistd.h>

static int sys_bpf(int cmd, union bpf_attr *attr, unsigned int size) {
    return (int)syscall(__NR_bpf, cmd, attr, size);
}

int main(int argc, char **argv) {
    const char *cg_path = argc > 1 ? argv[1] : "/sys/fs/cgroup";
    int cg_fd = open(cg_path, O_RDONLY | O_DIRECTORY);
    if (cg_fd < 0) { perror("open cgroup"); return 1; }

    /* BPF_MOV64_IMM(BPF_REG_0, 1), BPF_EXIT_INSN() -> return SK_PASS (1) */
    struct bpf_insn prog[] = {
        { .code = BPF_ALU64 | BPF_MOV | BPF_K, .dst_reg = BPF_REG_0, .imm = 1 },
        { .code = BPF_JMP | BPF_EXIT }
    };

    int types[] = { BPF_CGROUP_INET_EGRESS, BPF_CGROUP_INET_INGRESS };
    const char *names[] = { "INET_EGRESS", "INET_INGRESS" };

    for (int i = 0; i < 2; i++) {
        char log_buf[4096] = {0};
        union bpf_attr load = {0};
        load.prog_type = BPF_PROG_TYPE_CGROUP_SKB;
        load.expected_attach_type = types[i];
        load.insns = (__u64)(unsigned long)prog;
        load.insn_cnt = 2;
        load.license = (__u64)(unsigned long)"GPL";
        load.log_buf = (__u64)(unsigned long)log_buf;
        load.log_size = sizeof(log_buf);
        load.log_level = 1;

        int pfd = sys_bpf(BPF_PROG_LOAD, &load, sizeof(load));
        if (pfd < 0) {
            printf("BPF_PROG_LOAD %s failed: %d (%s)\n%s\n", names[i], errno, strerror(errno), log_buf);
            continue;
        }

        union bpf_attr att = {0};
        att.target_fd = cg_fd;
        att.attach_bpf_fd = pfd;
        att.attach_type = types[i];
        att.attach_flags = BPF_F_ALLOW_OVERRIDE;
        int rc = sys_bpf(BPF_PROG_ATTACH, &att, sizeof(att));
        printf("BPF_PROG_ATTACH %s -> rc=%d (%s)\n", names[i], rc, rc < 0 ? strerror(errno) : "OK");
        close(pfd);
    }
    close(cg_fd);
    return 0;
}
