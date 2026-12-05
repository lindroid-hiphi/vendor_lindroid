#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <ifdhandler.h>

#define SOCK_PATH "/lindroid/nfc_socket"

static int nfc_cmd(const char *cmd, char *out, size_t out_sz) {
    int fd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (fd < 0) return -1;
    struct sockaddr_un addr = {0};
    addr.sun_family = AF_UNIX;
    strncpy(addr.sun_path, SOCK_PATH, sizeof(addr.sun_path) - 1);
    if (connect(fd, (struct sockaddr *)&addr, sizeof(addr)) < 0) {
        close(fd);
        return -1;
    }
    write(fd, cmd, strlen(cmd));
    write(fd, "\n", 1);
    size_t pos = 0;
    while (pos + 1 < out_sz) {
        ssize_t n = read(fd, out + pos, out_sz - 1 - pos);
        if (n <= 0) break;
        pos += (size_t)n;
        if (memchr(out, '\n', pos)) break;
    }
    out[pos] = '\0';
    close(fd);
    return 0;
}

static int hex_to_bytes(const char *hex, UCHAR *buf, DWORD *len) {
    size_t n = strlen(hex);
    while (n > 0 && (hex[n-1] == '\n' || hex[n-1] == '\r' || hex[n-1] == '\"' || hex[n-1] == '}')) n--;
    if (n % 2 != 0 || n / 2 > *len) return -1;
    for (size_t i = 0; i < n / 2; i++) {
        unsigned int b = 0;
        if (sscanf(hex + 2 * i, "%02x", &b) != 1) return -1;
        buf[i] = (UCHAR)b;
    }
    *len = (DWORD)(n / 2);
    return 0;
}

RESPONSECODE IFDHCreateChannelByName(DWORD Lun, LPSTR DeviceName) {
    (void)Lun; (void)DeviceName;
    char buf[256];
    return nfc_cmd("status", buf, sizeof(buf)) == 0 ? IFD_SUCCESS : IFD_COMMUNICATION_ERROR;
}

RESPONSECODE IFDHCreateChannel(DWORD Lun, DWORD Channel) {
    (void)Channel;
    return IFDHCreateChannelByName(Lun, NULL);
}

RESPONSECODE IFDHCloseChannel(DWORD Lun) {
    (void)Lun;
    return IFD_SUCCESS;
}

RESPONSECODE IFDHGetCapabilities(DWORD Lun, DWORD Tag, PDWORD Length, PUCHAR Value) {
    (void)Lun;
    if (!Length || !Value) return IFD_ERROR_VALUE_READ_ONLY;
    if (Tag == TAG_IFD_SLOTS_NUMBER) {
        *Length = 1;
        *Value = 1;
        return IFD_SUCCESS;
    }
    if (Tag == TAG_IFD_SIMULTANEOUS_ACCESS) {
        *Length = 1;
        *Value = 1;
        return IFD_SUCCESS;
    }
    return IFD_ERROR_TAG;
}

RESPONSECODE IFDHSetCapabilities(DWORD Lun, DWORD Tag, DWORD Length, PUCHAR Value) {
    (void)Lun; (void)Tag; (void)Length; (void)Value;
    return IFD_ERROR_TAG;
}

RESPONSECODE IFDHSetProtocolParameters(DWORD Lun, DWORD Protocol, UCHAR Flags, UCHAR PTS1, UCHAR PTS2, UCHAR PTS3) {
    (void)Lun; (void)Flags; (void)PTS1; (void)PTS2; (void)PTS3;
    return (Protocol == SCARD_PROTOCOL_T0 || Protocol == SCARD_PROTOCOL_T1) ? IFD_SUCCESS : IFD_PROTOCOL_NOT_SUPPORTED;
}

RESPONSECODE IFDHPowerICC(DWORD Lun, DWORD Action, PUCHAR Atr, PDWORD AtrLength) {
    (void)Lun;
    if (Action == IFD_POWER_DOWN) {
        if (AtrLength) *AtrLength = 0;
        return IFD_SUCCESS;
    }
    char buf[512];
    if (nfc_cmd("status", buf, sizeof(buf)) < 0 || !strstr(buf, "\"tag_present\":true")) {
        return IFD_ICC_NOT_PRESENT;
    }
    /* Standard PC/SC contactless ISO-14443-4 generic ATR */
    static const UCHAR generic_atr[] = { 0x3B, 0x80, 0x80, 0x01, 0x01 };
    if (Atr && AtrLength && *AtrLength >= sizeof(generic_atr)) {
        memcpy(Atr, generic_atr, sizeof(generic_atr));
        *AtrLength = sizeof(generic_atr);
    }
    return IFD_SUCCESS;
}

RESPONSECODE IFDHTransmitToICC(DWORD Lun, SCARD_IO_HEADER SendPci, PUCHAR TxBuffer, DWORD TxLength, PUCHAR RxBuffer, PDWORD RxLength, PSCARD_IO_HEADER RecvPci) {
    (void)Lun; (void)SendPci;
    if (RecvPci) RecvPci->Protocol = SCARD_PROTOCOL_T1;
    char cmd[2048] = "transceive ";
    size_t off = strlen(cmd);
    if (off + TxLength * 2 + 2 >= sizeof(cmd)) return IFD_COMMUNICATION_ERROR;
    for (DWORD i = 0; i < TxLength; i++) {
        sprintf(cmd + off + i * 2, "%02X", TxBuffer[i]);
    }
    char resp[4096];
    if (nfc_cmd(cmd, resp, sizeof(resp)) < 0) return IFD_COMMUNICATION_ERROR;
    char *p = strstr(resp, "\"rapdu\":\"");
    if (!p) return IFD_ICC_NOT_PRESENT;
    p += 9;
    char *end = strchr(p, '\"');
    if (end) *end = '\0';
    return hex_to_bytes(p, RxBuffer, RxLength) == 0 ? IFD_SUCCESS : IFD_COMMUNICATION_ERROR;
}

RESPONSECODE IFDHControl(DWORD Lun, DWORD dwControlCode, PUCHAR TxBuffer, DWORD TxLength, PUCHAR RxBuffer, DWORD RxLength, LPDWORD pdwBytesReturned) {
    (void)Lun; (void)dwControlCode; (void)TxBuffer; (void)TxLength; (void)RxBuffer; (void)RxLength;
    if (pdwBytesReturned) *pdwBytesReturned = 0;
    return IFD_ERROR_NOT_SUPPORTED;
}

RESPONSECODE IFDHICCPresence(DWORD Lun) {
    (void)Lun;
    char buf[512];
    if (nfc_cmd("status", buf, sizeof(buf)) == 0 && strstr(buf, "\"tag_present\":true")) {
        return IFD_ICC_PRESENT;
    }
    return IFD_ICC_NOT_PRESENT;
}
