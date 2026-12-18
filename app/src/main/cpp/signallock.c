/*
 * signallock — Qualcomm QMI band / cell lock helper (root)
 *
 * Talks to the modem's QMI NAS (0x03) and DMS (0x02) services over the
 * Qualcomm IPC Router (AF_QIPCRTR, QRTR).  It must run as root because only
 * the radio / root domain may create AF_QIPCRTR sockets.
 *
 * Output is one JSON object on stdout.  Exit status 0 on success, 1 when a
 * QMI / QRTR step fails (the JSON has ok=false, stage, code and error).
 *
 * Protocol references: Qualcomm network_access_service_v01 (NAS) and
 * device_management_service_v01 (DMS) IDL, QMI over QRTR framing.
 */
#define _GNU_SOURCE
#include <endian.h>
#include <errno.h>
#include <fcntl.h>
#include <inttypes.h>
#include <limits.h>
#include <linux/qrtr.h>
#include <poll.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <time.h>
#include <unistd.h>

#ifndef AF_QIPCRTR
#define AF_QIPCRTR 42
#endif
#ifndef QRTR_PORT_CTRL
#define QRTR_PORT_CTRL 0xfffffffeu
#endif

#define VERSION "2.0.0"

/* QMI services */
#define SERVICE_DMS 0x02
#define SERVICE_NAS 0x03

/* DMS messages */
#define DMS_GET_BAND_CAPABILITIES 0x0045
#define DMS_SET_OPERATING_MODE 0x002E

/* NAS messages */
#define NAS_SET_SSP 0x0033
#define NAS_GET_SSP 0x0034
#define NAS_BIND_SUBSCRIPTION 0x0045
#define NAS_LTE_LOCK_GET 0x00D7
#define NAS_LTE_LOCK_SET 0x00D8
#define NAS_NR_LOCK_SET 0x010E
#define NAS_NR_LOCK_GET 0x010F
#define NAS_LTE_LOCK_GET_FULL_EARFCN 0x015A

/* Common QMI TLV ids */
#define TLV_RESULT 0x02

/* DMS_GET_BAND_CAPABILITIES */
#define TLV_CAPS_LEGACY_BANDS 0x01
#define TLV_CAPS_LTE_BANDS 0x10
#define TLV_CAPS_LTE_EXT_BANDS 0x12
#define TLV_CAPS_NR_BANDS 0x13

/* NAS_SET_SSP / NAS_GET_SSP (ids differ between SET and GET where noted) */
#define TLV_SSP_MODE_PREFERENCE 0x11
#define TLV_SSP_LEGACY_BANDS 0x12
#define TLV_SSP_LTE_BANDS 0x15
#define TLV_SSP_CHANGE_DURATION 0x17
#define TLV_SSP_LTE_EXT_BANDS_GET 0x23
#define TLV_SSP_LTE_EXT_BANDS_SET 0x24
#define TLV_SSP_NR_BANDS_GET 0x28
#define TLV_SSP_NR_BANDS_SET 0x2B
#define TLV_SSP_NR_MODE_GET 0x2B
#define TLV_SSP_NR_SA_BANDS_GET 0x2C
#define TLV_SSP_NR_NSA_BANDS_GET 0x2D
#define TLV_SSP_NR_MODE_SET 0x2E
#define TLV_SSP_NR_SA_BANDS_SET 0x2F
#define TLV_SSP_NR_NSA_BANDS_SET 0x30

/* LTE lock get/set */
#define TLV_LTE_LOCK_CELLS 0x10
#define TLV_LTE_LOCK_SET_CELLS 0x01
#define TLV_LTE_LOCK_SET_ENFORCE 0x10

/* NR lock get/set */
#define TLV_NR_LOCK_GET_TYPE 0x10
#define TLV_NR_LOCK_GET_PCI_CELL 0x11
#define TLV_NR_LOCK_GET_ARFCNS 0x12
#define TLV_NR_LOCK_GET_MULTI_PCI 0x13
#define TLV_NR_LOCK_SET_TYPE 0x01
#define TLV_NR_LOCK_SET_PCI_CELL 0x10
#define TLV_NR_LOCK_SET_ARFCNS 0x11
#define TLV_NR_LOCK_SET_MULTI_PCI 0x12

#define NR_LOCK_TYPE_PCI 0
#define NR_LOCK_TYPE_ARFCN 1
#define NR_LOCK_TYPE_NONE 2
#define NR_LOCK_TYPE_MULTI_PCI 3

#define LTE_MASK_BYTES 8
#define LTE_EXT_MASK_BYTES 32
#define NR_MASK_BYTES 64

#define LTE_LOCK_MAX_CELLS 60
#define NR_LOCK_MAX_PCIS 8

/* ------------------------------------------------------------------ */
/* Small helpers                                                       */
/* ------------------------------------------------------------------ */

static uint16_t rd16(const uint8_t *p) {
    return (uint16_t)((uint16_t)p[0] | ((uint16_t)p[1] << 8));
}
static uint32_t rd32(const uint8_t *p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}
static uint64_t rd64(const uint8_t *p) {
    uint64_t v = 0;
    for (int i = 7; i >= 0; i--) v = (v << 8) | p[i];
    return v;
}
static void wr16(uint8_t *p, uint16_t v) {
    p[0] = (uint8_t)(v & 0xFF);
    p[1] = (uint8_t)(v >> 8);
}
static void wr32(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)(v & 0xFF);
    p[1] = (uint8_t)((v >> 8) & 0xFF);
    p[2] = (uint8_t)((v >> 16) & 0xFF);
    p[3] = (uint8_t)((v >> 24) & 0xFF);
}
static void wr64(uint8_t *p, uint64_t v) {
    for (int i = 0; i < 8; i++) p[i] = (uint8_t)((v >> (8 * i)) & 0xFF);
}

static int64_t now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

static void json_str(const char *s) {
    putchar('"');
    for (const unsigned char *p = (const unsigned char *)s; *p; p++) {
        switch (*p) {
            case '"': fputs("\\\"", stdout); break;
            case '\\': fputs("\\\\", stdout); break;
            case '\n': fputs("\\n", stdout); break;
            case '\r': fputs("\\r", stdout); break;
            case '\t': fputs("\\t", stdout); break;
            default:
                if (*p < 0x20) printf("\\u%04x", *p);
                else putchar(*p);
        }
    }
    putchar('"');
}

static void print_int_array(const int *a, int n) {
    putchar('[');
    for (int i = 0; i < n; i++) {
        if (i) putchar(',');
        printf("%d", a[i]);
    }
    putchar(']');
}

static int cmp_int(const void *a, const void *b) {
    int x = *(const int *)a, y = *(const int *)b;
    return (x > y) - (x < y);
}

static void sort_unique(int *a, int *n) {
    if (*n <= 1) return;
    qsort(a, (size_t)*n, sizeof(int), cmp_int);
    int w = 1;
    for (int i = 1; i < *n; i++)
        if (a[i] != a[w - 1]) a[w++] = a[i];
    *n = w;
}

/* ------------------------------------------------------------------ */
/* Error state                                                         */
/* ------------------------------------------------------------------ */

static char g_err[512];
static const char *g_err_stage = "";
static int g_err_code = -1;

static int fail(const char *stage, int code, const char *fmt, ...) {
    g_err_stage = stage;
    g_err_code = code;
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(g_err, sizeof g_err, fmt, ap);
    va_end(ap);
    return -1;
}

static const char *qmi_error_name(int code) {
    switch (code) {
        case 0x00: return "none";
        case 0x01: return "malformed_message";
        case 0x02: return "no_memory";
        case 0x03: return "internal";
        case 0x05: return "no_free_client";
        case 0x0E: return "call_failed";
        case 0x10: return "not_provisioned";
        case 0x11: return "missing_argument";
        case 0x13: return "arg_too_long";
        case 0x19: return "not_supported_by_modem";
        case 0x1A: return "no_effect";
        case 0x1E: return "invalid_profile_type";
        case 0x1F: return "invalid_service_type";
        case 0x29: return "invalid_qos_id";
        case 0x2F: return "unknown";
        case 0x30: return "invalid_argument";
        case 0x34: return "not_ready";
        case 0x3C: return "invalid_transition";
        case 0x4A: return "info_unavailable";
        case 0x52: return "access_denied";
        case 0x5A: return "incompatible_state";
        case 0x5E: return "not_supported";
        default: return "other";
    }
}

static void print_error_json(void) {
    fputs("{\"ok\":false,\"stage\":", stdout);
    json_str(g_err_stage);
    printf(",\"code\":%d,\"error\":", g_err_code);
    json_str(g_err);
    printf(",\"errorName\":");
    json_str(g_err_code >= 0 ? qmi_error_name(g_err_code) : "transport");
    fputs("}\n", stdout);
}

/* ------------------------------------------------------------------ */
/* QRTR transport                                                      */
/* ------------------------------------------------------------------ */

static int wait_readable(int fd, int64_t deadline) {
    for (;;) {
        int64_t left = deadline - now_ms();
        if (left <= 0) return 0;
        struct pollfd p = {.fd = fd, .events = POLLIN};
        int r = poll(&p, 1, left > INT_MAX ? INT_MAX : (int)left);
        if (r > 0) return 1;
        if (r < 0 && errno != EINTR) return -1;
    }
}

/* Returns 0 and fills server, or -errno. */
static int qrtr_lookup(uint32_t service, uint32_t instance, struct sockaddr_qrtr *server) {
    int fd = socket(AF_QIPCRTR, SOCK_DGRAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return -errno;

    struct sockaddr_qrtr self;
    socklen_t self_len = sizeof self;
    struct sockaddr_qrtr ctrl = {
        .sq_family = AF_QIPCRTR,
        .sq_node = 1,
        .sq_port = QRTR_PORT_CTRL,
    };
    if (getsockname(fd, (struct sockaddr *)&self, &self_len) == 0) ctrl.sq_node = self.sq_node;

    struct qrtr_ctrl_pkt req;
    memset(&req, 0, sizeof req);
    req.cmd = htole32(QRTR_TYPE_NEW_LOOKUP);
    req.server.service = htole32(service);
    req.server.instance = htole32(instance);

    if (sendto(fd, &req, sizeof req, 0, (struct sockaddr *)&ctrl, sizeof ctrl) < 0) {
        int e = errno;
        close(fd);
        return -e;
    }

    int rc = -ENOENT;
    int64_t deadline = now_ms() + 1500;
    for (;;) {
        int ready = wait_readable(fd, deadline);
        if (ready < 0) { rc = -errno; break; }
        if (ready == 0) break;
        struct qrtr_ctrl_pkt pkt;
        ssize_t n = recv(fd, &pkt, sizeof pkt, 0);
        if (n < 0) {
            if (errno == EINTR || errno == EAGAIN) continue;
            rc = -errno;
            break;
        }
        if ((size_t)n < sizeof pkt) continue;
        if (le32toh(pkt.cmd) != QRTR_TYPE_NEW_SERVER) continue;
        uint32_t p_service = le32toh(pkt.server.service);
        uint32_t p_instance = le32toh(pkt.server.instance);
        uint32_t p_node = le32toh(pkt.server.node);
        uint32_t p_port = le32toh(pkt.server.port);
        /* An all-zero NEW_SERVER terminates the lookup results. */
        if (!p_service && !p_instance && !p_node && !p_port) break;
        if (p_service == service && p_port) {
            server->sq_family = AF_QIPCRTR;
            server->sq_node = p_node;
            server->sq_port = p_port;
            rc = 0;
            break;
        }
    }
    close(fd);
    return rc;
}

static int qrtr_open(uint32_t service, int timeout_ms) {
    struct sockaddr_qrtr server;
    int rc = qrtr_lookup(service, 1, &server);
    if (rc != 0) rc = qrtr_lookup(service, 0, &server);
    if (rc != 0) {
        return fail("qrtr", -rc, "找不到 QMI 服务 0x%02X（%s）", service,
                    rc == -EACCES ? "没有权限，需要 root" : strerror(-rc));
    }

    int fd = socket(AF_QIPCRTR, SOCK_DGRAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return fail("qrtr", errno, "创建 QRTR socket 失败: %s", strerror(errno));

    struct timeval tv = {.tv_sec = timeout_ms / 1000, .tv_usec = (timeout_ms % 1000) * 1000L};
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof tv);

    if (connect(fd, (struct sockaddr *)&server, sizeof server) < 0) {
        int e = errno;
        close(fd);
        return fail("qrtr", e, "连接 QMI 服务 0x%02X 失败: %s", service, strerror(e));
    }
    return fd;
}

/* ------------------------------------------------------------------ */
/* QMI client                                                          */
/* ------------------------------------------------------------------ */

typedef struct {
    int fd;
    uint16_t txn;
} qmi_t;

typedef struct {
    uint8_t data[4096];
    size_t len;
    bool overflow;
} tlv_buf_t;

static void tb_init(tlv_buf_t *b) {
    b->len = 0;
    b->overflow = false;
}

static void tb_add(tlv_buf_t *b, uint8_t id, const void *v, uint16_t len) {
    if (b->overflow || b->len + 3 + len > sizeof b->data) {
        b->overflow = true;
        return;
    }
    b->data[b->len++] = id;
    wr16(b->data + b->len, len);
    b->len += 2;
    if (len) memcpy(b->data + b->len, v, len);
    b->len += len;
}

static void tb_u8(tlv_buf_t *b, uint8_t id, uint8_t v) {
    tb_add(b, id, &v, 1);
}

static void tb_u32(tlv_buf_t *b, uint8_t id, uint32_t v) {
    uint8_t t[4];
    wr32(t, v);
    tb_add(b, id, t, 4);
}

static int qmi_open(uint32_t service, int timeout_ms, qmi_t *c) {
    c->fd = -1;
    int fd = qrtr_open(service, timeout_ms);
    if (fd < 0) return -1;
    c->fd = fd;
    c->txn = (uint16_t)(now_ms() & 0x7FFF);
    return 0;
}

static void qmi_close(qmi_t *c) {
    if (c->fd >= 0) close(c->fd);
    c->fd = -1;
}

static int qmi_request(qmi_t *c, uint16_t msg_id, const uint8_t *body, size_t body_len,
                       uint8_t *resp, size_t cap, int timeout_ms) {
    if (body_len > 0xFFF0) return fail("qmi", -1, "QMI 请求过长");

    uint8_t req[65536];
    size_t total = 7 + body_len;
    c->txn = (uint16_t)((c->txn + 1) & 0xFFFF);
    if (c->txn == 0) c->txn = 1;
    req[0] = 0; /* request */
    wr16(req + 1, c->txn);
    wr16(req + 3, msg_id);
    wr16(req + 5, (uint16_t)body_len);
    if (body_len) memcpy(req + 7, body, body_len);

    ssize_t sent;
    do {
        sent = send(c->fd, req, total, 0);
    } while (sent < 0 && errno == EINTR);
    if (sent != (ssize_t)total)
        return fail("qrtr", sent < 0 ? errno : EIO, "发送 QMI 请求失败: %s",
                    strerror(sent < 0 ? errno : EIO));

    int64_t deadline = now_ms() + timeout_ms;
    for (;;) {
        int w = wait_readable(c->fd, deadline);
        if (w == 0) return fail("qrtr", ETIMEDOUT, "等待 QMI 响应超时 (msg 0x%04X)", msg_id);
        if (w < 0) return fail("qrtr", errno, "poll 失败: %s", strerror(errno));
        ssize_t n = recv(c->fd, resp, cap, 0);
        if (n < 0) {
            if (errno == EINTR || errno == EAGAIN) continue;
            return fail("qrtr", errno, "接收 QMI 响应失败: %s", strerror(errno));
        }
        if (n >= 7 && resp[0] == 2 && rd16(resp + 1) == c->txn && rd16(resp + 3) == msg_id)
            return (int)n;
    }
}

static bool tlv_find(const uint8_t *resp, size_t resp_len, uint8_t id,
                     const uint8_t **val, uint16_t *len) {
    if (resp_len < 7) return false;
    size_t end = 7 + (size_t)rd16(resp + 5);
    if (end > resp_len) end = resp_len;
    size_t pos = 7;
    while (pos + 3 <= end) {
        uint8_t tid = resp[pos];
        uint16_t l = rd16(resp + pos + 1);
        if (pos + 3 + l > end) break;
        if (tid == id) {
            *val = resp + pos + 3;
            *len = l;
            return true;
        }
        pos += 3 + l;
    }
    return false;
}

static int qmi_check(const uint8_t *resp, size_t len, const char *stage, const char *what) {
    const uint8_t *v;
    uint16_t vl;
    if (!tlv_find(resp, len, TLV_RESULT, &v, &vl) || vl < 4)
        return fail(stage, -1, "%s：响应中没有结果字段", what);
    uint16_t result = rd16(v);
    uint16_t ec = rd16(v + 2);
    if (result != 0)
        return fail(stage, (int)ec, "%s 被基带拒绝：%s (0x%04X)", what, qmi_error_name(ec), ec);
    return 0;
}

/* ------------------------------------------------------------------ */
/* Band masks                                                          */
/* ------------------------------------------------------------------ */

static int mask_to_bands(const uint8_t *mask, int bytes, int *out, int cap) {
    int n = 0;
    for (int i = 0; i < bytes; i++) {
        for (int b = 0; b < 8; b++) {
            if (mask[i] & (1u << b)) {
                int band = i * 8 + b + 1;
                if (n < cap) out[n++] = band;
            }
        }
    }
    return n;
}

static void bands_to_mask(const int *bands, int n, uint8_t *mask, int bytes) {
    memset(mask, 0, (size_t)bytes);
    for (int i = 0; i < n; i++) {
        int bit = bands[i] - 1;
        if (bit < 0 || bit / 8 >= bytes) continue;
        mask[bit / 8] |= (uint8_t)(1u << (bit % 8));
    }
}

/* Returns count, or -1 on malformed input. Accepts "3,8", "B3 n78", "n41;n78". */
static int parse_bands(const char *s, int *out, int cap) {
    int n = 0;
    const char *p = s;
    for (;;) {
        while (*p == ',' || *p == ' ' || *p == '\t' || *p == ';') p++;
        if (!*p) break;
        if (*p == 'b' || *p == 'B' || *p == 'n' || *p == 'N') p++;
        if (*p < '0' || *p > '9') return -1;
        char *end = NULL;
        long v = strtol(p, &end, 10);
        if (end == p || v < 1 || v > 512 || n >= cap) return -1;
        out[n++] = (int)v;
        p = end;
        if (*p && *p != ',' && *p != ' ' && *p != '\t' && *p != ';') return -1;
    }
    return n;
}

static int parse_pcis(const char *s, int *out, int cap) {
    int n = 0;
    const char *p = s;
    for (;;) {
        while (*p == ',' || *p == ' ' || *p == '\t') p++;
        if (!*p) break;
        if (*p < '0' || *p > '9') return -1;
        char *end = NULL;
        long v = strtol(p, &end, 10);
        if (end == p || v < 0 || v > 1007 || n >= cap) return -1;
        out[n++] = (int)v;
        p = end;
        if (*p && *p != ',' && *p != ' ' && *p != '\t') return -1;
    }
    return n;
}

/* ------------------------------------------------------------------ */
/* Hardware capability / current system selection                      */
/* ------------------------------------------------------------------ */

typedef struct {
    bool has_legacy;
    uint64_t legacy_mask;
    int lte[128];
    int lte_n;
    int nr[256];
    int nr_n;
} hw_t;

typedef struct {
    bool has_rat;
    int rat;
    bool has_lte;
    int lte[512];
    int lte_n;
    bool has_nr;
    int nr[512];
    int nr_n;
    bool has_nr_sa;
    int nr_sa[512];
    int nr_sa_n;
    bool has_nr_nsa;
    int nr_nsa[512];
    int nr_nsa_n;
    bool has_nr_mode;
    int nr_mode;
} ssp_t;

static int parse_u16_list(const uint8_t *v, uint16_t vl, int *out, int cap) {
    if (vl < 2) return 0;
    int cnt = rd16(v);
    int n = 0;
    for (int i = 0; i < cnt && 2 + (i + 1) * 2 <= vl && n < cap; i++)
        out[n++] = rd16(v + 2 + i * 2);
    return n;
}

static int get_hw_bands(hw_t *hw) {
    memset(hw, 0, sizeof *hw);
    qmi_t dms;
    if (qmi_open(SERVICE_DMS, 3000, &dms) != 0) return -1;

    uint8_t resp[8192];
    int n = qmi_request(&dms, DMS_GET_BAND_CAPABILITIES, NULL, 0, resp, sizeof resp, 4000);
    if (n < 0) {
        qmi_close(&dms);
        return -1;
    }
    int rc = qmi_check(resp, n, "dms", "读取硬件频段能力");
    if (rc == 0) {
        const uint8_t *v;
        uint16_t vl;
        if (tlv_find(resp, (size_t)n, TLV_CAPS_LEGACY_BANDS, &v, &vl) && vl >= 8) {
            hw->has_legacy = true;
            hw->legacy_mask = rd64(v);
        }
        if (tlv_find(resp, (size_t)n, TLV_CAPS_LTE_BANDS, &v, &vl) && vl >= LTE_MASK_BYTES)
            hw->lte_n = mask_to_bands(v, LTE_MASK_BYTES, hw->lte, 128);
        if (tlv_find(resp, (size_t)n, TLV_CAPS_LTE_EXT_BANDS, &v, &vl)) {
            int add = parse_u16_list(v, vl, hw->lte + hw->lte_n, 128 - hw->lte_n);
            hw->lte_n += add;
        }
        if (tlv_find(resp, (size_t)n, TLV_CAPS_NR_BANDS, &v, &vl))
            hw->nr_n = parse_u16_list(v, vl, hw->nr, 256);
        sort_unique(hw->lte, &hw->lte_n);
        sort_unique(hw->nr, &hw->nr_n);
    }
    qmi_close(&dms);
    return rc;
}

static int nas_open(int sim, qmi_t *c) {
    if (qmi_open(SERVICE_NAS, 3000, c) != 0) return -1;
    if (sim > 1) {
        tlv_buf_t tb;
        tb_init(&tb);
        tb_u8(&tb, 0x01, (uint8_t)(sim - 1));
        uint8_t resp[8192];
        int n = qmi_request(c, NAS_BIND_SUBSCRIPTION, tb.data, tb.len, resp, sizeof resp, 3000);
        if (n < 0) {
            qmi_close(c);
            return -1;
        }
        if (qmi_check(resp, (size_t)n, "bind", "绑定副卡") != 0) {
            qmi_close(c);
            return -1;
        }
    }
    return 0;
}

static int get_ssp(qmi_t *nas, ssp_t *s) {
    memset(s, 0, sizeof *s);
    uint8_t resp[16384];
    int n = qmi_request(nas, NAS_GET_SSP, NULL, 0, resp, sizeof resp, 4000);
    if (n < 0) return -1;
    int rc = qmi_check(resp, (size_t)n, "ssp", "读取当前频段设置");
    if (rc != 0) return rc;

    const uint8_t *v;
    uint16_t vl;
    if (tlv_find(resp, (size_t)n, TLV_SSP_MODE_PREFERENCE, &v, &vl) && vl >= 2) {
        s->has_rat = true;
        s->rat = rd16(v);
    }
    if (tlv_find(resp, (size_t)n, TLV_SSP_LTE_BANDS, &v, &vl) && vl >= LTE_MASK_BYTES) {
        s->has_lte = true;
        s->lte_n = mask_to_bands(v, LTE_MASK_BYTES, s->lte, 512);
    }
    if (tlv_find(resp, (size_t)n, TLV_SSP_LTE_EXT_BANDS_GET, &v, &vl) && vl >= LTE_EXT_MASK_BYTES) {
        s->has_lte = true;
        s->lte_n = mask_to_bands(v, LTE_EXT_MASK_BYTES, s->lte, 512);
    }
    if (tlv_find(resp, (size_t)n, TLV_SSP_NR_BANDS_GET, &v, &vl) && vl >= NR_MASK_BYTES) {
        s->has_nr = true;
        s->nr_n = mask_to_bands(v, NR_MASK_BYTES, s->nr, 512);
    }
    if (tlv_find(resp, (size_t)n, TLV_SSP_NR_SA_BANDS_GET, &v, &vl) && vl >= NR_MASK_BYTES) {
        s->has_nr_sa = true;
        s->nr_sa_n = mask_to_bands(v, NR_MASK_BYTES, s->nr_sa, 512);
    }
    if (tlv_find(resp, (size_t)n, TLV_SSP_NR_NSA_BANDS_GET, &v, &vl) && vl >= NR_MASK_BYTES) {
        s->has_nr_nsa = true;
        s->nr_nsa_n = mask_to_bands(v, NR_MASK_BYTES, s->nr_nsa, 512);
    }
    if (tlv_find(resp, (size_t)n, TLV_SSP_NR_MODE_GET, &v, &vl) && vl >= 4) {
        s->has_nr_mode = true;
        s->nr_mode = (int32_t)rd32(v);
    }
    return 0;
}

/* ------------------------------------------------------------------ */
/* Cell lock state                                                     */
/* ------------------------------------------------------------------ */

typedef struct {
    int pci;
    long earfcn;
} lte_cell_t;

typedef struct {
    bool active;
    bool full;
    int n;
    lte_cell_t cells[LTE_LOCK_MAX_CELLS];
} lte_lock_t;

static int get_lte_lock(qmi_t *nas, lte_lock_t *out) {
    memset(out, 0, sizeof *out);
    uint8_t resp[8192];
    const uint8_t *v;
    uint16_t vl;

    int n = qmi_request(nas, NAS_LTE_LOCK_GET_FULL_EARFCN, NULL, 0, resp, sizeof resp, 3000);
    if (n >= 0) {
        int rc = qmi_check(resp, (size_t)n, "lte-lock", "读取 LTE 频点锁定状态");
        if (rc == 0) {
            out->full = true;
            if (tlv_find(resp, (size_t)n, TLV_LTE_LOCK_CELLS, &v, &vl) && vl >= 1) {
                int cnt = v[0];
                size_t pos = 1;
                for (int i = 0; i < cnt && pos + 6 <= vl && out->n < LTE_LOCK_MAX_CELLS; i++, pos += 6) {
                    out->cells[out->n].pci = rd16(v + pos);
                    out->cells[out->n].earfcn = (long)rd32(v + pos + 2);
                    out->n++;
                }
            }
            out->active = out->n > 0;
            return 0;
        }
    }

    /* Older firmware: 16-bit EARFCN only. */
    n = qmi_request(nas, NAS_LTE_LOCK_GET, NULL, 0, resp, sizeof resp, 3000);
    if (n < 0) return -1;
    int rc = qmi_check(resp, (size_t)n, "lte-lock", "读取 LTE 频点锁定状态");
    if (rc != 0) return rc;
    out->full = false;
    if (tlv_find(resp, (size_t)n, TLV_LTE_LOCK_CELLS, &v, &vl) && vl >= 1) {
        int cnt = v[0];
        size_t pos = 1;
        for (int i = 0; i < cnt && pos + 4 <= vl && out->n < LTE_LOCK_MAX_CELLS; i++, pos += 4) {
            out->cells[out->n].pci = rd16(v + pos);
            out->cells[out->n].earfcn = (long)rd16(v + pos + 2);
            out->n++;
        }
    }
    out->active = out->n > 0;
    return 0;
}

typedef struct {
    bool active;
    int type;
    /* type 0 (PCI) / type 3 (multi PCI) */
    int pci;
    int pci_n;
    int pcis[NR_LOCK_MAX_PCIS];
    int band;
    uint32_t arfcn;
    int scs_khz;
    int arfcn_count;
    struct {
        uint32_t arfcn;
        int scs_khz;
    } arfcns[8];
} nr_lock_t;

static const int SCS_KHZ[5] = {15, 30, 60, 120, 240};

static int scs_khz_of_enum(int e) {
    return (e >= 0 && e < 5) ? SCS_KHZ[e] : 0;
}

static int scs_enum_of_khz(int khz) {
    for (int i = 0; i < 5; i++)
        if (SCS_KHZ[i] == khz) return i;
    return -1;
}

static int first_band_from_mask(const uint8_t *mask, int bytes) {
    for (int i = 0; i < bytes; i++)
        for (int b = 0; b < 8; b++)
            if (mask[i] & (1u << b)) return i * 8 + b + 1;
    return 0;
}

static int get_nr_lock(qmi_t *nas, nr_lock_t *out) {
    memset(out, 0, sizeof *out);
    out->type = NR_LOCK_TYPE_NONE;
    uint8_t resp[16384];
    int n = qmi_request(nas, NAS_NR_LOCK_GET, NULL, 0, resp, sizeof resp, 3000);
    if (n < 0) return -1;
    int rc = qmi_check(resp, (size_t)n, "nr-lock", "读取 NR 频点锁定状态");
    if (rc != 0) return rc;

    const uint8_t *v;
    uint16_t vl;
    if (tlv_find(resp, (size_t)n, TLV_NR_LOCK_GET_TYPE, &v, &vl) && vl >= 4)
        out->type = (int32_t)rd32(v);
    out->active = out->type != NR_LOCK_TYPE_NONE;

    if (out->type == NR_LOCK_TYPE_PCI &&
        tlv_find(resp, (size_t)n, TLV_NR_LOCK_GET_PCI_CELL, &v, &vl) &&
        vl >= 2 + 4 + 4 + NR_MASK_BYTES) {
        out->pci = rd16(v);
        out->scs_khz = scs_khz_of_enum((int32_t)rd32(v + 2));
        out->arfcn = rd32(v + 6);
        out->band = first_band_from_mask(v + 10, NR_MASK_BYTES);
    } else if (out->type == NR_LOCK_TYPE_ARFCN &&
               tlv_find(resp, (size_t)n, TLV_NR_LOCK_GET_ARFCNS, &v, &vl) && vl >= 1) {
        int cnt = v[0];
        size_t pos = 1;
        for (int i = 0; i < cnt && pos + 8 <= vl && out->arfcn_count < 8; i++, pos += 8) {
            out->arfcns[out->arfcn_count].arfcn = rd32(v + pos);
            out->arfcns[out->arfcn_count].scs_khz = scs_khz_of_enum((int32_t)rd32(v + pos + 4));
            out->arfcn_count++;
        }
        if (out->arfcn_count > 0) {
            out->arfcn = out->arfcns[0].arfcn;
            out->scs_khz = out->arfcns[0].scs_khz;
        }
    } else if (out->type == NR_LOCK_TYPE_MULTI_PCI &&
               tlv_find(resp, (size_t)n, TLV_NR_LOCK_GET_MULTI_PCI, &v, &vl) && vl >= 2) {
        int freq_count = v[0];
        int pci_count = v[1];
        size_t pos = 2;
        if (freq_count > 0 && pci_count > 0 && pci_count <= NR_LOCK_MAX_PCIS &&
            pos + (size_t)pci_count * 2 + 2 + 4 <= vl) {
            for (int i = 0; i < pci_count; i++, pos += 2) out->pcis[i] = rd16(v + pos);
            out->pci_n = pci_count;
            out->scs_khz = 0; /* bitmask, not reported */
            pos += 2;
            out->arfcn = rd32(v + pos);
            pos += 4;
            if (pos + NR_MASK_BYTES <= vl) out->band = first_band_from_mask(v + pos, NR_MASK_BYTES);
        }
    }
    return 0;
}

static void print_lte_lock_json(const lte_lock_t *l) {
    printf("{\"active\":%s,\"fullEarfcn\":%s,\"cells\":[", l->active ? "true" : "false",
           l->full ? "true" : "false");
    for (int i = 0; i < l->n; i++) {
        if (i) putchar(',');
        printf("{\"pci\":%d,\"earfcn\":%ld}", l->cells[i].pci, l->cells[i].earfcn);
    }
    fputs("]}", stdout);
}

static void print_nr_lock_json(const nr_lock_t *l) {
    printf("{\"active\":%s,\"type\":%d", l->active ? "true" : "false", l->type);
    if (l->type == NR_LOCK_TYPE_PCI) {
        printf(",\"pci\":%d,\"scs\":%d,\"arfcn\":%u,\"band\":%d", l->pci, l->scs_khz, l->arfcn, l->band);
    } else if (l->type == NR_LOCK_TYPE_ARFCN) {
        printf(",\"arfcn\":%u,\"scs\":%d,\"arfcnCount\":%d,\"band\":%d", l->arfcn, l->scs_khz,
               l->arfcn_count, l->band);
    } else if (l->type == NR_LOCK_TYPE_MULTI_PCI) {
        printf(",\"arfcn\":%u,\"band\":%d,\"pcis\":[", l->arfcn, l->band);
        for (int i = 0; i < l->pci_n; i++) {
            if (i) putchar(',');
            printf("%d", l->pcis[i]);
        }
        putchar(']');
    }
    putchar('}');
}

/* ------------------------------------------------------------------ */
/* NAS SET_SSP helpers                                                 */
/* ------------------------------------------------------------------ */

static int ssp_set_single(qmi_t *nas, int persist, uint8_t tlv_id, const uint8_t *mask, int mask_len,
                          const char *stage, const char *what) {
    tlv_buf_t tb;
    tb_init(&tb);
    tb_u8(&tb, TLV_SSP_CHANGE_DURATION, persist ? 1 : 0);
    tb_add(&tb, tlv_id, mask, (uint16_t)mask_len);
    if (tb.overflow) return fail("args", -1, "请求数据过长");

    uint8_t resp[8192];
    int n = qmi_request(nas, NAS_SET_SSP, tb.data, tb.len, resp, sizeof resp, 5000);
    if (n < 0) return -1;
    return qmi_check(resp, (size_t)n, stage, what);
}

static int ssp_set_lte_mask(qmi_t *nas, int persist, const int *bands, int n, const char *stage,
                            const char *what) {
    bool ext = false;
    for (int i = 0; i < n; i++)
        if (bands[i] > 64) ext = true;
    uint8_t mask[LTE_EXT_MASK_BYTES];
    if (ext) {
        for (int i = 0; i < n; i++)
            if (bands[i] > 256) return fail("args", -1, "LTE 频段号超出范围: B%d", bands[i]);
        bands_to_mask(bands, n, mask, LTE_EXT_MASK_BYTES);
        return ssp_set_single(nas, persist, TLV_SSP_LTE_EXT_BANDS_SET, mask, LTE_EXT_MASK_BYTES, stage, what);
    }
    bands_to_mask(bands, n, mask, LTE_MASK_BYTES);
    return ssp_set_single(nas, persist, TLV_SSP_LTE_BANDS, mask, LTE_MASK_BYTES, stage, what);
}

/* ------------------------------------------------------------------ */
/* Commands                                                            */
/* ------------------------------------------------------------------ */

static int cmd_state(int sim) {
    hw_t hw;
    if (get_hw_bands(&hw) != 0) return -1;

    qmi_t nas;
    if (nas_open(sim, &nas) != 0) return -1;

    ssp_t ssp;
    if (get_ssp(&nas, &ssp) != 0) {
        qmi_close(&nas);
        return -1;
    }

    lte_lock_t ll;
    int ll_ok = get_lte_lock(&nas, &ll) == 0;
    nr_lock_t nl;
    int nl_ok = get_nr_lock(&nas, &nl) == 0;
    qmi_close(&nas);

    printf("{\"ok\":true,\"version\":\"%s\",\"sim\":%d,\"hw\":{\"lte\":", VERSION, sim);
    print_int_array(hw.lte, hw.lte_n);
    fputs(",\"nr\":", stdout);
    print_int_array(hw.nr, hw.nr_n);
    fputs("},\"ssp\":{", stdout);
    bool comma = false;
#define FIELD_COMMA() do { if (comma) putchar(','); comma = true; } while (0)
    if (ssp.has_rat) {
        FIELD_COMMA();
        printf("\"rat\":%d", ssp.rat);
    }
    if (ssp.has_lte) {
        FIELD_COMMA();
        fputs("\"lte\":", stdout);
        print_int_array(ssp.lte, ssp.lte_n);
    }
    if (ssp.has_nr) {
        FIELD_COMMA();
        fputs("\"nr\":", stdout);
        print_int_array(ssp.nr, ssp.nr_n);
    }
    if (ssp.has_nr_sa) {
        FIELD_COMMA();
        fputs("\"nrSa\":", stdout);
        print_int_array(ssp.nr_sa, ssp.nr_sa_n);
    }
    if (ssp.has_nr_nsa) {
        FIELD_COMMA();
        fputs("\"nrNsa\":", stdout);
        print_int_array(ssp.nr_nsa, ssp.nr_nsa_n);
    }
    if (ssp.has_nr_mode) {
        FIELD_COMMA();
        printf("\"nrMode\":%d", ssp.nr_mode);
    }
#undef FIELD_COMMA
    fputs("},\"lteLock\":", stdout);
    if (ll_ok) print_lte_lock_json(&ll);
    else fputs("null", stdout);
    fputs(",\"nrLock\":", stdout);
    if (nl_ok) print_nr_lock_json(&nl);
    else fputs("null", stdout);
    fputs("}\n", stdout);
    return 0;
}

static int cmd_set_lte(int sim, const char *bands_s, int persist) {
    int bands[512];
    int n = parse_bands(bands_s, bands, 512);
    if (n <= 0) return fail("args", -1, "请选择至少一个有效的 LTE 频段");
    sort_unique(bands, &n);

    qmi_t nas;
    if (nas_open(sim, &nas) != 0) return -1;
    int rc = ssp_set_lte_mask(&nas, persist, bands, n, "set-lte", "锁定 LTE 频段");
    qmi_close(&nas);
    if (rc != 0) return -1;

    fputs("{\"ok\":true,\"applied\":{\"lte\":", stdout);
    print_int_array(bands, n);
    printf("},\"persist\":%s}\n", persist ? "true" : "false");
    return 0;
}

static int cmd_set_nr(int sim, const char *bands_s, const char *scope, int persist) {
    int bands[512];
    int n = parse_bands(bands_s, bands, 512);
    if (n <= 0) return fail("args", -1, "请选择至少一个有效的 NR 频段");
    sort_unique(bands, &n);
    if (strcmp(scope, "all") != 0 && strcmp(scope, "sa") != 0 && strcmp(scope, "nsa") != 0)
        return fail("args", -1, "scope 只能是 all / sa / nsa");

    uint8_t mask[NR_MASK_BYTES];
    bands_to_mask(bands, n, mask, NR_MASK_BYTES);

    qmi_t nas;
    if (nas_open(sim, &nas) != 0) return -1;

    bool combined = false, sa = false, nsa = false;
    int last_code = -1;
    char last_err[512] = "";

    if (strcmp(scope, "all") == 0 || strcmp(scope, "sa") == 0) {
        if (ssp_set_single(&nas, persist, TLV_SSP_NR_SA_BANDS_SET, mask, NR_MASK_BYTES,
                           "set-nr", "锁定 5G SA 频段") == 0) {
            sa = true;
        } else {
            last_code = g_err_code;
            snprintf(last_err, sizeof last_err, "%s", g_err);
        }
    }
    if (strcmp(scope, "all") == 0 || strcmp(scope, "nsa") == 0) {
        if (ssp_set_single(&nas, persist, TLV_SSP_NR_NSA_BANDS_SET, mask, NR_MASK_BYTES,
                           "set-nr", "锁定 5G NSA 频段") == 0) {
            nsa = true;
        } else {
            last_code = g_err_code;
            snprintf(last_err, sizeof last_err, "%s", g_err);
        }
    }
    if (strcmp(scope, "all") == 0 || (!sa && !nsa)) {
        if (ssp_set_single(&nas, persist, TLV_SSP_NR_BANDS_SET, mask, NR_MASK_BYTES,
                           "set-nr", "锁定 5G 频段") == 0) {
            combined = true;
        } else {
            last_code = g_err_code;
            snprintf(last_err, sizeof last_err, "%s", g_err);
        }
    }

    qmi_close(&nas);

    if (!combined && !sa && !nsa) {
        if (last_err[0]) {
            snprintf(g_err, sizeof g_err, "%s", last_err);
            g_err_stage = "set-nr";
            g_err_code = last_code;
            return -1;
        }
        return fail("set-nr", -1, "锁定 5G 频段失败");
    }

    fputs("{\"ok\":true,\"applied\":{\"nr\":", stdout);
    print_int_array(bands, n);
    printf("},\"scope\":\"%s\",\"accepted\":{\"combined\":%s,\"sa\":%s,\"nsa\":%s},\"persist\":%s}\n",
           scope, combined ? "true" : "false", sa ? "true" : "false", nsa ? "true" : "false",
           persist ? "true" : "false");
    return 0;
}

static int cmd_reset(int sim, int persist) {
    hw_t hw;
    if (get_hw_bands(&hw) != 0) return -1;
    if (hw.lte_n == 0 && hw.nr_n == 0)
        return fail("dms", -1, "未能从基带读到硬件支持的频段，已取消恢复默认");

    qmi_t nas;
    if (nas_open(sim, &nas) != 0) return -1;

    int rc = 0;
    if (hw.has_legacy) {
        uint8_t legacy[8];
        wr64(legacy, hw.legacy_mask);
        ssp_set_single(&nas, persist, TLV_SSP_LEGACY_BANDS, legacy, 8, "reset", "恢复 2G/3G 频段");
    }
    if (hw.lte_n > 0) {
        rc = ssp_set_lte_mask(&nas, persist, hw.lte, hw.lte_n, "reset", "恢复 LTE 默认频段");
        if (rc != 0) {
            qmi_close(&nas);
            return -1;
        }
    }
    if (hw.nr_n > 0) {
        uint8_t mask[NR_MASK_BYTES];
        bands_to_mask(hw.nr, hw.nr_n, mask, NR_MASK_BYTES);
        bool any = false;
        int last_code = -1;
        char last_err[512] = "";
        const uint8_t ids[3] = {TLV_SSP_NR_BANDS_SET, TLV_SSP_NR_SA_BANDS_SET, TLV_SSP_NR_NSA_BANDS_SET};
        for (int i = 0; i < 3; i++) {
            if (ssp_set_single(&nas, persist, ids[i], mask, NR_MASK_BYTES, "reset", "恢复 5G 默认频段") == 0) {
                any = true;
            } else {
                last_code = g_err_code;
                snprintf(last_err, sizeof last_err, "%s", g_err);
            }
        }
        if (!any) {
            qmi_close(&nas);
            snprintf(g_err, sizeof g_err, "%s", last_err);
            g_err_stage = "reset";
            g_err_code = last_code;
            return -1;
        }
        /* Allow SA + NSA again. */
        tlv_buf_t tb;
        tb_init(&tb);
        tb_u8(&tb, TLV_SSP_CHANGE_DURATION, persist ? 1 : 0);
        tb_u32(&tb, TLV_SSP_NR_MODE_SET, 0);
        uint8_t resp[8192];
        int n = qmi_request(&nas, NAS_SET_SSP, tb.data, tb.len, resp, sizeof resp, 5000);
        if (n >= 0) qmi_check(resp, (size_t)n, "reset", "恢复 5G 模式");
    }
    qmi_close(&nas);

    fputs("{\"ok\":true,\"restored\":{\"lte\":", stdout);
    print_int_array(hw.lte, hw.lte_n);
    fputs(",\"nr\":", stdout);
    print_int_array(hw.nr, hw.nr_n);
    printf("},\"persist\":%s}\n", persist ? "true" : "false");
    return 0;
}

static int cmd_lte_lock(int sim, long earfcn, const char *pcis_s) {
    int pcis[LTE_LOCK_MAX_CELLS];
    int n = parse_pcis(pcis_s, pcis, LTE_LOCK_MAX_CELLS);
    if (n <= 0) return fail("args", -1, "请输入至少一个有效的 PCI（0-1007）");
    if (earfcn < 0 || earfcn > 0xFFFFFFFFL) return fail("args", -1, "EARFCN 超出范围");

    uint8_t cells[1 + LTE_LOCK_MAX_CELLS * 6];
    size_t pos = 0;
    cells[pos++] = (uint8_t)n;
    for (int i = 0; i < n; i++) {
        wr16(cells + pos, (uint16_t)pcis[i]);
        wr32(cells + pos + 2, (uint32_t)earfcn);
        pos += 6;
    }

    tlv_buf_t tb;
    tb_init(&tb);
    tb_add(&tb, TLV_LTE_LOCK_SET_CELLS, cells, (uint16_t)pos);
    tb_u8(&tb, TLV_LTE_LOCK_SET_ENFORCE, 1);

    qmi_t nas;
    if (nas_open(sim, &nas) != 0) return -1;
    uint8_t resp[8192];
    int rn = qmi_request(&nas, NAS_LTE_LOCK_SET, tb.data, tb.len, resp, sizeof resp, 6000);
    if (rn < 0) {
        qmi_close(&nas);
        return -1;
    }
    int rc = qmi_check(resp, (size_t)rn, "lte-lock", "锁定 LTE 频点");
    if (rc != 0) {
        int code = g_err_code;
        qmi_close(&nas);
        if (code == 0x5A) {
            g_err_code = code;
            g_err_stage = "lte-lock-busy";
            snprintf(g_err, sizeof g_err,
                     "LTE 处于激活状态，基带要求先关闭 LTE（可先开飞行模式再锁定）");
        }
        return -1;
    }

    lte_lock_t ll;
    int ll_ok = get_lte_lock(&nas, &ll) == 0;
    qmi_close(&nas);

    fputs("{\"ok\":true,\"lteLock\":", stdout);
    if (ll_ok) print_lte_lock_json(&ll);
    else fputs("null", stdout);
    fputs("}\n", stdout);
    return 0;
}

static int cmd_lte_unlock(int sim) {
    uint8_t cells[1] = {0};
    tlv_buf_t tb;
    tb_init(&tb);
    tb_add(&tb, TLV_LTE_LOCK_SET_CELLS, cells, 1);
    tb_u8(&tb, TLV_LTE_LOCK_SET_ENFORCE, 1);

    qmi_t nas;
    if (nas_open(sim, &nas) != 0) return -1;
    uint8_t resp[8192];
    int rn = qmi_request(&nas, NAS_LTE_LOCK_SET, tb.data, tb.len, resp, sizeof resp, 6000);
    if (rn < 0) {
        qmi_close(&nas);
        return -1;
    }
    int rc = qmi_check(resp, (size_t)rn, "lte-unlock", "解除 LTE 频点锁定");
    if (rc != 0) {
        int code = g_err_code;
        qmi_close(&nas);
        if (code == 0x5A) {
            g_err_code = code;
            g_err_stage = "lte-lock-busy";
            snprintf(g_err, sizeof g_err, "LTE 处于激活状态，请先开飞行模式后再解除");
        }
        return -1;
    }

    lte_lock_t ll;
    int ll_ok = get_lte_lock(&nas, &ll) == 0;
    qmi_close(&nas);
    fputs("{\"ok\":true,\"lteLock\":", stdout);
    if (ll_ok) print_lte_lock_json(&ll);
    else fputs("null", stdout);
    fputs("}\n", stdout);
    return 0;
}

static int cmd_nr_lock(int sim, const char *type, long arfcn, int pci, int scs_khz, int band) {
    int scs = scs_enum_of_khz(scs_khz);
    if (scs < 0) return fail("args", -1, "不支持的 SCS: %d（可选 15/30/60/120/240）", scs_khz);

    tlv_buf_t tb;
    tb_init(&tb);

    if (strcmp(type, "pci") == 0) {
        if (arfcn <= 0) return fail("args", -1, "请输入有效的 NR ARFCN");
        if (pci < 0 || pci > 1007) return fail("args", -1, "PCI 必须在 0-1007 之间");
        if (band <= 0 || band > 512) return fail("args", -1, "请输入有效的 NR 频段号（如 78）");
        uint8_t cell[2 + 4 + 4 + NR_MASK_BYTES];
        memset(cell, 0, sizeof cell);
        wr16(cell, (uint16_t)pci);
        wr32(cell + 2, (uint32_t)scs);
        wr32(cell + 6, (uint32_t)arfcn);
        int one = band;
        bands_to_mask(&one, 1, cell + 10, NR_MASK_BYTES);
        tb_u32(&tb, TLV_NR_LOCK_SET_TYPE, NR_LOCK_TYPE_PCI);
        tb_add(&tb, TLV_NR_LOCK_SET_PCI_CELL, cell, sizeof cell);
    } else if (strcmp(type, "arfcn") == 0) {
        if (arfcn <= 0) return fail("args", -1, "请输入有效的 NR ARFCN");
        uint8_t arfcns[1 + 8];
        arfcns[0] = 1;
        wr32(arfcns + 1, (uint32_t)arfcn);
        wr32(arfcns + 5, (uint32_t)scs);
        tb_u32(&tb, TLV_NR_LOCK_SET_TYPE, NR_LOCK_TYPE_ARFCN);
        tb_add(&tb, TLV_NR_LOCK_SET_ARFCNS, arfcns, sizeof arfcns);
    } else {
        return fail("args", -1, "type 只能是 pci 或 arfcn");
    }

    qmi_t nas;
    if (nas_open(sim, &nas) != 0) return -1;
    uint8_t resp[8192];
    int rn = qmi_request(&nas, NAS_NR_LOCK_SET, tb.data, tb.len, resp, sizeof resp, 6000);
    if (rn < 0) {
        qmi_close(&nas);
        return -1;
    }
    int rc = qmi_check(resp, (size_t)rn, "nr-lock", "锁定 NR 频点");
    if (rc != 0) {
        qmi_close(&nas);
        return -1;
    }
    nr_lock_t nl;
    int nl_ok = get_nr_lock(&nas, &nl) == 0;
    qmi_close(&nas);

    fputs("{\"ok\":true,\"nrLock\":", stdout);
    if (nl_ok) print_nr_lock_json(&nl);
    else fputs("null", stdout);
    fputs("}\n", stdout);
    return 0;
}

static int cmd_nr_unlock(int sim) {
    qmi_t nas;
    if (nas_open(sim, &nas) != 0) return -1;

    nr_lock_t nl;
    if (get_nr_lock(&nas, &nl) != 0) {
        qmi_close(&nas);
        return -1;
    }
    if (!nl.active) {
        qmi_close(&nas);
        fputs("{\"ok\":true,\"nrLock\":{\"active\":false,\"type\":2}}\n", stdout);
        return 0;
    }

    tlv_buf_t tb;
    tb_init(&tb);
    tb_u32(&tb, TLV_NR_LOCK_SET_TYPE, NR_LOCK_TYPE_NONE);
    uint8_t resp[8192];
    int rn = qmi_request(&nas, NAS_NR_LOCK_SET, tb.data, tb.len, resp, sizeof resp, 6000);
    if (rn < 0) {
        qmi_close(&nas);
        return -1;
    }
    int rc = qmi_check(resp, (size_t)rn, "nr-unlock", "解除 NR 频点锁定");
    qmi_close(&nas);
    if (rc != 0) return -1;
    fputs("{\"ok\":true,\"nrLock\":{\"active\":false,\"type\":2}}\n", stdout);
    return 0;
}

static int cmd_rat(int sim, const char *mode, int persist) {
    /* mode: all | lte | nr | lte_nr */
    unsigned pref = 0;
    if (strcmp(mode, "all") == 0) pref = 0x04 | 0x08 | 0x10 | 0x40;
    else if (strcmp(mode, "lte") == 0) pref = 0x10;
    else if (strcmp(mode, "nr") == 0) pref = 0x40;
    else if (strcmp(mode, "lte_nr") == 0) pref = 0x10 | 0x40;
    else return fail("args", -1, "mode 只能是 all / lte / nr / lte_nr");

    tlv_buf_t tb;
    tb_init(&tb);
    tb_u8(&tb, TLV_SSP_CHANGE_DURATION, persist ? 1 : 0);
    uint8_t mp[2];
    wr16(mp, (uint16_t)pref);
    tb_add(&tb, TLV_SSP_MODE_PREFERENCE, mp, 2);

    qmi_t nas;
    if (nas_open(sim, &nas) != 0) return -1;
    uint8_t resp[8192];
    int rn = qmi_request(&nas, NAS_SET_SSP, tb.data, tb.len, resp, sizeof resp, 5000);
    if (rn < 0) {
        qmi_close(&nas);
        return -1;
    }
    int rc = qmi_check(resp, (size_t)rn, "rat", "设置网络制式");
    qmi_close(&nas);
    if (rc != 0) return -1;
    printf("{\"ok\":true,\"rat\":%u,\"persist\":%s}\n", pref, persist ? "true" : "false");
    return 0;
}

static int cmd_selftest(void) {
    /* band mask round-trip */
    int bands[] = {1, 3, 8, 28, 41, 78, 257};
    uint8_t mask[NR_MASK_BYTES];
    bands_to_mask(bands, 7, mask, NR_MASK_BYTES);
    int out[512];
    int n = mask_to_bands(mask, NR_MASK_BYTES, out, 512);
    if (n != 7) return fail("selftest", -1, "mask count %d != 7", n);
    for (int i = 0; i < 7; i++)
        if (out[i] != bands[i]) return fail("selftest", -1, "mask roundtrip mismatch at %d", i);

    /* TLV build + parse */
    tlv_buf_t tb;
    tb_init(&tb);
    tb_u8(&tb, 0x17, 1);
    uint8_t m8[8] = {0};
    m8[0] = 0x05; /* bands 1,3 */
    tb_add(&tb, 0x15, m8, 8);
    if (tb.len != 15) return fail("selftest", -1, "tlv len %zu", tb.len);

    uint8_t fake[64];
    memset(fake, 0, sizeof fake);
    fake[0] = 2;
    wr16(fake + 1, 7);
    wr16(fake + 3, 0x34);
    wr16(fake + 5, (uint16_t)(3 + 4 + 3 + 8));
    size_t p = 7;
    fake[p++] = TLV_RESULT;
    wr16(fake + p, 4);
    p += 2;
    wr16(fake + p, 0);
    wr16(fake + p + 2, 0);
    p += 4;
    fake[p++] = 0x15;
    wr16(fake + p, 8);
    p += 2;
    memcpy(fake + p, m8, 8);
    p += 8;
    const uint8_t *v;
    uint16_t vl;
    if (qmi_check(fake, p, "selftest", "selftest") != 0) return -1;
    if (!tlv_find(fake, p, 0x15, &v, &vl) || vl != 8) return fail("selftest", -1, "tlv_find failed");
    if (rd16(v) != 0x0005) return fail("selftest", -1, "bad band bytes");

    /* LTE lock payload layout */
    uint8_t cells[7];
    cells[0] = 1;
    wr16(cells + 1, 123);
    wr32(cells + 3, 1650);
    if (cells[0] != 1 || rd16(cells + 1) != 123 || rd32(cells + 3) != 1650)
        return fail("selftest", -1, "lte cell layout failed");

    /* SCS mapping */
    if (scs_enum_of_khz(30) != 1 || scs_khz_of_enum(3) != 120)
        return fail("selftest", -1, "scs mapping failed");

    /* parse_bands */
    int pb[8];
    int pn = parse_bands("B3, n78,41", pb, 8);
    if (pn != 3 || pb[0] != 3 || pb[1] != 78 || pb[2] != 41)
        return fail("selftest", -1, "parse_bands failed");

    fputs("{\"ok\":true,\"selftest\":\"passed\",\"version\":\"" VERSION "\"}\n", stdout);
    return 0;
}

/* ------------------------------------------------------------------ */
/* main                                                                */
/* ------------------------------------------------------------------ */

static void usage(void) {
    fputs(
        "signallock " VERSION " - Qualcomm QMI band/cell lock helper\n"
        "usage:\n"
        "  signallock state  [--sim N]\n"
        "  signallock set-lte --bands B3,B8 [--persist 0|1] [--sim N]\n"
        "  signallock set-nr  --bands N41,N78 [--scope all|sa|nsa] [--persist 0|1] [--sim N]\n"
        "  signallock reset [--persist 0|1] [--sim N]\n"
        "  signallock lte-lock --earfcn E --pcis P1,P2 [--sim N]\n"
        "  signallock lte-unlock [--sim N]\n"
        "  signallock nr-lock --type pci|arfcn --arfcn A [--pci P] [--scs 30] [--band B] [--sim N]\n"
        "  signallock nr-unlock [--sim N]\n"
        "  signallock rat --mode all|lte|nr|lte_nr [--persist 0|1] [--sim N]\n"
        "  signallock selftest\n"
        "  signallock version\n",
        stdout);
}

int main(int argc, char **argv) {
    if (argc < 2) {
        usage();
        return 2;
    }
    const char *cmd = argv[1];

    int sim = 1;
    int persist = 0;
    const char *bands_s = "";
    const char *scope = "all";
    const char *pcis_s = "";
    const char *type = "pci";
    const char *mode = "all";
    long earfcn = 0, arfcn = 0;
    int pci = -1, scs = 30, band = 0;

    for (int i = 2; i < argc; i++) {
        const char *a = argv[i];
        const char *val = (i + 1 < argc) ? argv[i + 1] : NULL;
        if (strcmp(a, "--sim") == 0 && val) { sim = atoi(val); i++; }
        else if (strcmp(a, "--persist") == 0 && val) { persist = atoi(val); i++; }
        else if (strcmp(a, "--bands") == 0 && val) { bands_s = val; i++; }
        else if (strcmp(a, "--scope") == 0 && val) { scope = val; i++; }
        else if (strcmp(a, "--pcis") == 0 && val) { pcis_s = val; i++; }
        else if (strcmp(a, "--type") == 0 && val) { type = val; i++; }
        else if (strcmp(a, "--mode") == 0 && val) { mode = val; i++; }
        else if (strcmp(a, "--earfcn") == 0 && val) { earfcn = strtol(val, NULL, 10); i++; }
        else if (strcmp(a, "--arfcn") == 0 && val) { arfcn = strtol(val, NULL, 10); i++; }
        else if (strcmp(a, "--pci") == 0 && val) { pci = atoi(val); i++; }
        else if (strcmp(a, "--scs") == 0 && val) { scs = atoi(val); i++; }
        else if (strcmp(a, "--band") == 0 && val) { band = atoi(val); i++; }
        else {
            fprintf(stderr, "unknown or incomplete option: %s\n", a);
            return 2;
        }
    }
    if (sim < 1 || sim > 4) {
        fprintf(stderr, "invalid --sim %d\n", sim);
        return 2;
    }

    int rc;
    if (strcmp(cmd, "version") == 0) {
        printf("{\"ok\":true,\"version\":\"%s\"}\n", VERSION);
        return 0;
    } else if (strcmp(cmd, "selftest") == 0) {
        rc = cmd_selftest();
    } else if (strcmp(cmd, "state") == 0) {
        rc = cmd_state(sim);
    } else if (strcmp(cmd, "set-lte") == 0) {
        rc = cmd_set_lte(sim, bands_s, persist);
    } else if (strcmp(cmd, "set-nr") == 0) {
        rc = cmd_set_nr(sim, bands_s, scope, persist);
    } else if (strcmp(cmd, "reset") == 0) {
        rc = cmd_reset(sim, persist);
    } else if (strcmp(cmd, "lte-lock") == 0) {
        rc = cmd_lte_lock(sim, earfcn, pcis_s);
    } else if (strcmp(cmd, "lte-unlock") == 0) {
        rc = cmd_lte_unlock(sim);
    } else if (strcmp(cmd, "nr-lock") == 0) {
        rc = cmd_nr_lock(sim, type, arfcn, pci, scs, band);
    } else if (strcmp(cmd, "nr-unlock") == 0) {
        rc = cmd_nr_unlock(sim);
    } else if (strcmp(cmd, "rat") == 0) {
        rc = cmd_rat(sim, mode, persist);
    } else {
        usage();
        return 2;
    }

    if (rc != 0) {
        if (!g_err[0]) snprintf(g_err, sizeof g_err, "未知错误");
        print_error_json();
        return 1;
    }
    return 0;
}