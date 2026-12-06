/*
 * acb_win32.c - Additional Win32 / WinInet / Winsock2 / DbgHelp shims imported
 * by ACBSP.exe beyond the shared AC1 runtime.
 */
#define _GNU_SOURCE
#include "tmrt.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <ctype.h>
#include <wctype.h>
#include <pthread.h>
#include <time.h>
#include <unistd.h>
#include <sys/stat.h>
#include <sys/types.h>

/* ------------------------------------------------------------ kernel32 */
static void shim_DisableThreadLibraryCalls(void) { RET(1, 1); }
static void shim_LocalAlloc(void) {
    uint32_t flags = ARG(0), sz = ARG(1);
    uint32_t p = tm_galloc(sz ? sz : 1);
    if (p && (flags & 0x40)) memset(G2H(p), 0, sz); /* LMEM_ZEROINIT */
    RET(p, 2);
}
/* GetUserGeoID(GEOCLASS): 94 = Germany (0x5E), 244 = US */
static void shim_GetUserGeoID(void) { RET(94, 1); }
/* GetGeoInfoA(geo, geoType, lpGeoData, cchData, langId) */
static void shim_GetGeoInfoA(void) {
    uint32_t type = ARG(1), buf = ARG(2), cch = ARG(3);
    const char *s = (type == 4) ? "DE" : (type == 5) ? "DEU" : "Germany";
    uint32_t len = (uint32_t)strlen(s) + 1;
    if (!cch) RET(len, 5);
    if (cch < len) { tm_set_last_error(122); RET(0, 5); }
    memcpy(G2H(buf), s, len);
    RET(len, 5);
}
/* WaitForMultipleObjectsEx(nCount, lpHandles, bWaitAll, dwMilliseconds, bAlertable) */
int tm_apc_drain(void);
static void shim_WaitForMultipleObjectsEx(void) {
    uint32_t n = ARG(0), handles = ARG(1), wait_all = ARG(2), ms = ARG(3), alertable = ARG(4);
    if (alertable && tm_apc_drain()) RET(0xC0u, 5);
    uint32_t fn = tm_proc_address("kernel32.dll", "WaitForMultipleObjects");
    if (fn) {
        uint32_t r = tm_call_guest(fn, 4, n, handles, wait_all, ms);
        if (alertable && tm_apc_drain()) RET(0xC0u, 5);
        RET(r, 5);
    }
    RET(0, 5);
}
static void shim_GetEnvironmentVariableA(void) {
    const char *name = ARGS(0);
    uint32_t buf = ARG(1), cap = ARG(2);
    const char *v = (name && !strcasecmp(name, "TEMP")) ? "C:\\Temp"
                  : (name && !strcasecmp(name, "TMP")) ? "C:\\Temp"
                  : (name && !strcasecmp(name, "USERPROFILE")) ? "C:\\Users\\Player"
                  : NULL;
    if (!v) { tm_set_last_error(203); RET(0, 3); }
    uint32_t len = (uint32_t)strlen(v);
    if (cap <= len) RET(len + 1, 3);
    memcpy(G2H(buf), v, len + 1);
    RET(len, 3);
}
static void shim_CreateProcessA(void) { TM_WARN("CreateProcessA(%s) refused (offline)", ARGS(0) ? ARGS(0) : ARGS(1) ? ARGS(1) : ""); tm_set_last_error(5); RET(0, 10); }
static void shim_TerminateThread(void) { TM_WARN("TerminateThread(%08X) ignored", ARG(0)); RET(1, 2); }
static void shim_OpenProcess(void) { RET(ARG(2) == 1000 ? 0xFFFFFFFEu : 0, 3); }
static void shim_ReadProcessMemory(void) {
    uint32_t src = ARG(1), dst = ARG(2), sz = ARG(3), nread = ARG(4);
    if (src && dst && sz) memcpy(G2H(dst), G2H(src), sz);
    if (nread) wr32(nread, sz);
    RET(1, 5);
}
static void shim_GetThreadContext(void) { RET(0, 2); }
/* Named pipes (used only by Orbit/crash minidump IPC) */
static void shim_CreateNamedPipeA(void) { tm_set_last_error(5); RET(0xFFFFFFFFu, 8); }
static void shim_ConnectNamedPipe(void) { RET(0, 2); }
static void shim_DisconnectNamedPipe(void) { RET(1, 1); }
static void shim_WaitNamedPipeA(void) { tm_set_last_error(2); RET(0, 2); }
static void shim_SetNamedPipeHandleState(void) { RET(0, 4); }

/* ------------------------------------------------------------ console input
 * ACBSP.exe opens its own console (the engine's debug console) and the Havok /
 * Scimitar debug layer polls it for typed cheat codes. Nothing types into it here:
 * every poll answers "no record", which is what an idle console returns. */
static void shim_GetNumberOfConsoleInputEvents(void) { if (ARG(1)) wr32(ARG(1), 0); RET(1, 2); }
static void shim_PeekConsoleInputA(void) { if (ARG(3)) wr32(ARG(3), 0); RET(1, 4); }
static void shim_ReadConsoleInputA(void) { if (ARG(3)) wr32(ARG(3), 0); RET(1, 4); }
static void shim_FlushConsoleInputBuffer(void) { RET(1, 1); }

/* ------------------------------------------------------------ I/O completion ports
 * Real in-process completion queue so engines that bind overlapped file handles via
 * CreateIoCompletionPort and await completions in GetQueuedCompletionStatus receive
 * every ReadFile/WriteFile completion packet cleanly without holding the machine lock. */
typedef struct { uint32_t bytes, key, ov; } acb_iocp_pkt;
#define ACB_IOCP_QSIZE 512
typedef struct {
    int used;
    uint32_t key;
    pthread_mutex_t mu;
    pthread_cond_t  cv;
    acb_iocp_pkt    q[ACB_IOCP_QSIZE];
    uint32_t        head, tail;
} acb_iocp;
#define ACB_IOCP_MAX 8
static acb_iocp g_iocp[ACB_IOCP_MAX];

typedef struct { uint32_t handle, port_idx, key; } acb_iocp_bind;
#define ACB_IOCP_BINDS 256
static acb_iocp_bind g_iocp_binds[ACB_IOCP_BINDS];
static pthread_mutex_t g_iocp_bind_mu = PTHREAD_MUTEX_INITIALIZER;

static acb_iocp *iocp_of(uint32_t h) {
    uint32_t i = h - 0x4E000000u;
    return (h >= 0x4E000000u && i < ACB_IOCP_MAX && g_iocp[i].used) ? &g_iocp[i] : NULL;
}

static void iocp_bind_handle(uint32_t file, uint32_t port_idx, uint32_t key) {
    if (!file || file == 0xFFFFFFFFu) return;
    pthread_mutex_lock(&g_iocp_bind_mu);
    int free_i = -1;
    for (int i = 0; i < ACB_IOCP_BINDS; i++) {
        if (g_iocp_binds[i].handle == file) {
            g_iocp_binds[i].port_idx = port_idx;
            g_iocp_binds[i].key = key;
            pthread_mutex_unlock(&g_iocp_bind_mu);
            return;
        }
        if (free_i < 0 && g_iocp_binds[i].handle == 0) free_i = i;
    }
    if (free_i >= 0) {
        g_iocp_binds[free_i].handle = file;
        g_iocp_binds[free_i].port_idx = port_idx;
        g_iocp_binds[free_i].key = key;
    }
    pthread_mutex_unlock(&g_iocp_bind_mu);
}

void acb_iocp_unbind_handle(uint32_t file) {
    if (!file) return;
    pthread_mutex_lock(&g_iocp_bind_mu);
    for (int i = 0; i < ACB_IOCP_BINDS; i++)
        if (g_iocp_binds[i].handle == file) g_iocp_binds[i].handle = 0;
    pthread_mutex_unlock(&g_iocp_bind_mu);
}

static void iocp_push(acb_iocp *p, uint32_t bytes, uint32_t key, uint32_t ov) {
    pthread_mutex_lock(&p->mu);
    uint32_t next = (p->tail + 1u) % ACB_IOCP_QSIZE;
    if (next != p->head) {
        p->q[p->tail].bytes = bytes;
        p->q[p->tail].key = key;
        p->q[p->tail].ov = ov;
        p->tail = next;
        pthread_cond_signal(&p->cv);
    }
    pthread_mutex_unlock(&p->mu);
}

void acb_iocp_post_file(uint32_t file, uint32_t ov, uint32_t bytes) {
    if (!file || !ov) return;
    /* Low bit of OVERLAPPED.hEvent suppresses IOCP notification per Win32 spec. */
    if (rd32(ov + 16) & 1u) return;
    uint32_t port_idx = 0xFFFFFFFFu, key = 0;
    pthread_mutex_lock(&g_iocp_bind_mu);
    for (int i = 0; i < ACB_IOCP_BINDS; i++) {
        if (g_iocp_binds[i].handle == file) {
            port_idx = g_iocp_binds[i].port_idx;
            key = g_iocp_binds[i].key;
            break;
        }
    }
    pthread_mutex_unlock(&g_iocp_bind_mu);
    if (port_idx < ACB_IOCP_MAX && g_iocp[port_idx].used) {
        iocp_push(&g_iocp[port_idx], bytes, key, ov);
    }
}

/* CreateIoCompletionPort(FileHandle, ExistingCompletionPort, CompletionKey, NumberOfConcurrentThreads) */
static void shim_CreateIoCompletionPort(void) {
    uint32_t file = ARG(0), existing = ARG(1), key = ARG(2);
    if (existing) {
        acb_iocp *p = iocp_of(existing);
        if (!p) { tm_set_last_error(6); RET(0, 4); }
        uint32_t pidx = existing - 0x4E000000u;
        if (file && file != 0xFFFFFFFFu) {
            p->key = key;
            iocp_bind_handle(file, pidx, key);
        }
        RET(existing, 4);
    }
    for (int i = 0; i < ACB_IOCP_MAX; i++) if (!g_iocp[i].used) {
        g_iocp[i].used = 1;
        g_iocp[i].key = key;
        g_iocp[i].head = g_iocp[i].tail = 0;
        pthread_mutex_init(&g_iocp[i].mu, NULL);
        pthread_cond_init(&g_iocp[i].cv, NULL);
        if (file && file != 0xFFFFFFFFu) iocp_bind_handle(file, (uint32_t)i, key);
        TM_INFO("CreateIoCompletionPort -> port %d (file=%08X key=%08X)", i, file, key);
        RET(0x4E000000u + (uint32_t)i, 4);
    }
    tm_set_last_error(8); RET(0, 4);
}

static void shim_PostQueuedCompletionStatus(void) {
    acb_iocp *p = iocp_of(ARG(0));
    if (!p) { tm_set_last_error(6); RET(0, 4); }
    iocp_push(p, ARG(1), ARG(2), ARG(3));
    RET(1, 4);
}

/* GetQueuedCompletionStatus(port, &bytes, &key, &ov, ms) */
static void shim_GetQueuedCompletionStatus(void) {
    acb_iocp *p = iocp_of(ARG(0));
    if (!p) { tm_set_last_error(6); if (ARG(3)) wr32(ARG(3), 0); RET(0, 5); }
    uint32_t out_bytes = ARG(1), out_key = ARG(2), out_ov = ARG(3), ms = ARG(4);
    acb_iocp_pkt pkt = {0, 0, 0};
    int got = 0;
    pthread_mutex_lock(&p->mu);
    if (p->head != p->tail) {
        pkt = p->q[p->head];
        p->head = (p->head + 1u) % ACB_IOCP_QSIZE;
        got = 1;
    } else {
        pthread_mutex_unlock(&p->mu);
        TM_BLOCKING_BEGIN();
        pthread_mutex_lock(&p->mu);
        if (p->head == p->tail) {
            uint32_t wait_ms = (!ms || ms == 0xFFFFFFFFu || ms > 4u) ? 4u : ms;
            struct timespec ts;
            clock_gettime(CLOCK_REALTIME, &ts);
            uint64_t ns = (uint64_t)ts.tv_nsec + (uint64_t)wait_ms * 1000000ull;
            ts.tv_sec += (time_t)(ns / 1000000000ull);
            ts.tv_nsec = (long)(ns % 1000000000ull);
            while (p->head == p->tail) {
                if (pthread_cond_timedwait(&p->cv, &p->mu, &ts) != 0) break;
            }
        }
        if (p->head != p->tail) {
            pkt = p->q[p->head];
            p->head = (p->head + 1u) % ACB_IOCP_QSIZE;
            got = 1;
        }
        pthread_mutex_unlock(&p->mu);
        TM_BLOCKING_END();
    }
    if (got) {
        if (out_bytes) wr32(out_bytes, pkt.bytes);
        if (out_key)   wr32(out_key, pkt.key);
        if (out_ov)    wr32(out_ov, pkt.ov);
        RET(1, 5);
    }
    if (out_bytes) wr32(out_bytes, 0);
    if (out_key)   wr32(out_key, p->key);
    if (out_ov)    wr32(out_ov, 0);
    tm_set_last_error(258);   /* WAIT_TIMEOUT */
    RET(0, 5);
}

static void shim_GetExitCodeProcess(void) { if (ARG(1)) wr32(ARG(1), 259); RET(1, 2); }   /* STILL_ACTIVE */
static void shim_lstrcmpiA(void) {
    const char *a = ARGS(0), *b = ARGS(1);
    RET((uint32_t)(int32_t)strcasecmp(a ? a : "", b ? b : ""), 2);
}
static void shim_GlobalFree(void) { uint32_t h = ARG(0); if (h) tm_gfree(h); RET(0, 1); }

/* ------------------------------------------------------------ virtual registry
 * ACB keeps its settings and its last profile in HKCU\Software\Ubisoft\Assassin's Creed
 * Brotherhood and reads them back at every start; the writes have to survive the process,
 * so values live in a small key/value store that is flushed to <user_dir>/registry.ini
 * (a private file, in no way a Windows registry) after every write. */
#define REG_MAX_VALS 128
#define REG_MAX_KEYS 32
#define REG_PATH 224
typedef struct { int used; char path[REG_PATH]; char name[64]; uint32_t type, len; uint8_t data[512]; } reg_val;
typedef struct { int used; char path[REG_PATH]; } reg_key;
static reg_val g_regv[REG_MAX_VALS];
static reg_key g_regk[REG_MAX_KEYS];
static int g_reg_loaded;

extern char g_user_dir[];
static void reg_flush(void);
static void reg_load(void) {
    if (g_reg_loaded) return;
    g_reg_loaded = 1;
    char path[1200];
    snprintf(path, sizeof path, "%s/registry.ini", g_user_dir);
    FILE *f = fopen(path, "r");
    if (!f) return;
    char line[1200];
    while (fgets(line, sizeof line, f)) {
        char *e = line + strlen(line); while (e > line && (e[-1] == '\n' || e[-1] == '\r')) *--e = 0;
        char *eq = strchr(line, '='); if (!eq) continue;
        *eq = 0;
        char kpath[REG_PATH], vname[64]; uint32_t type = 0, len = 0; char hex[1200] = "";
        if (sscanf(line, "%223[^|]|%63[^|]|%u|%u|%1039s", kpath, vname, &type, &len, hex) < 3) continue;
        uint32_t i;
        for (i = 0; i < REG_MAX_VALS; i++) if (!g_regv[i].used) break;
        if (i == REG_MAX_VALS) break;
        reg_val *v = &g_regv[i];
        v->used = 1; snprintf(v->path, sizeof v->path, "%s", kpath);
        snprintf(v->name, sizeof v->name, "%s", vname); v->type = type; v->len = len;
        if (v->len > sizeof v->data) v->len = sizeof v->data;
        for (uint32_t b = 0; b < v->len && hex[2 * b] && hex[2 * b + 1]; b++) {
            unsigned x; sscanf(hex + 2 * b, "%2x", &x); v->data[b] = (uint8_t)x;
        }
    }
    fclose(f);
}
static void reg_flush(void) {
    char path[1200];
    snprintf(path, sizeof path, "%s/registry.ini", g_user_dir);
    FILE *f = fopen(path, "w");
    if (!f) return;
    for (int i = 0; i < REG_MAX_VALS; i++) {
        if (!g_regv[i].used) continue;
        fprintf(f, "%s|%s|%u|%u|", g_regv[i].path, g_regv[i].name, g_regv[i].type, g_regv[i].len);
        for (uint32_t b = 0; b < g_regv[i].len; b++) fprintf(f, "%02x", g_regv[i].data[b]);
        fputc('\n', f);
    }
    fclose(f);
}
static const char *reg_root_name(uint32_t h) {
    if (h == 0x80000001u) return "HKCU";
    if (h == 0x80000002u) return "HKLM";
    return NULL;
}
static reg_key *reg_key_of(uint32_t h) {
    uint32_t i = h - 0x52000000u;
    return (h >= 0x52000000u && i < REG_MAX_KEYS && g_regk[i].used) ? &g_regk[i] : NULL;
}
static uint32_t reg_new_key(const char *path) {
    for (int i = 0; i < REG_MAX_KEYS; i++) if (g_regk[i].used && !strcasecmp(g_regk[i].path, path)) return 0x52000000u + (uint32_t)i;
    for (int i = 0; i < REG_MAX_KEYS; i++) if (!g_regk[i].used) {
        g_regk[i].used = 1; snprintf(g_regk[i].path, sizeof g_regk[i].path, "%s", path);
        return 0x52000000u + (uint32_t)i;
    }
    return 0;
}
/* The values a fresh install finds: where the game is, and its language. */
static void reg_seed(const char *path) {
    extern const char *g_win_game_dir;
    static const char *keys[] = { "SOFTWARE\\Ubisoft\\Assassin's Creed Revelations",
                                  "SOFTWARE\\Ubisoft\\Assassin's Creed Revelations\\GameUpdate" };
    char full[REG_PATH];
    for (unsigned k = 0; k < sizeof keys / sizeof keys[0]; k++) {
        snprintf(full, sizeof full, "HKLM\\%s", keys[k]);
        if (strcasecmp(full, path)) continue;
        const char *names[] = { "InstallDir", "installdir" }, *vals[] = { g_win_game_dir, g_win_game_dir };
        for (unsigned i = 0; i < 2; i++) {
            for (int j = 0; j < REG_MAX_VALS; j++) if (g_regv[j].used && !strcasecmp(g_regv[j].path, full) && !strcasecmp(g_regv[j].name, names[i])) goto next;
            for (int j = 0; j < REG_MAX_VALS; j++) if (!g_regv[j].used) {
                g_regv[j].used = 1; snprintf(g_regv[j].path, sizeof g_regv[j].path, "%s", full);
                snprintf(g_regv[j].name, sizeof g_regv[j].name, "%s", names[i]);
                g_regv[j].type = 1; g_regv[j].len = (uint32_t)strlen(vals[i]) + 1;
                memcpy(g_regv[j].data, vals[i], g_regv[j].len);
                break;
            }
        next:;
        }
    }
}
/* Shared by RegOpenKeyExA(root, sub, 0, 0, &out) and RegCreateKeyA(root, sub, &out). */
static uint32_t reg_open(uint32_t root, const char *sub, uint32_t out) {
    reg_load();
    const char *rn = reg_root_name(root);
    char full[REG_PATH];
    if (rn) snprintf(full, sizeof full, "%s\\%s", rn, sub);
    else {
        reg_key *k = reg_key_of(root);
        if (!k) { if (out) wr32(out, 0); return 2; }
        snprintf(full, sizeof full, "%s\\%s", k->path, sub);
    }
    size_t l = strlen(full); while (l > 0 && full[l - 1] == '\\') full[--l] = 0;
    reg_seed(full);
    uint32_t h = reg_new_key(full);
    if (!h) { if (out) wr32(out, 0); return 8; }
    if (out) wr32(out, h);
    TM_INFO("RegOpenKey(%s) = %08X", full, h);
    return 0;
}
static void shim_RegOpenKeyExA(void) {
    RET(reg_open(ARG(0), ARGS(1) ? ARGS(1) : "", ARG(4)), 5);
}
static void shim_RegCreateKeyA(void) {
    RET(reg_open(ARG(0), ARGS(1) ? ARGS(1) : "", ARG(2)), 3);
}
static void shim_RegQueryValueExA(void) {
    reg_load();
    uint32_t h = ARG(0), type = ARG(3), data = ARG(4), cb = ARG(5);
    reg_key *k = reg_key_of(h);
    const char *n = ARGS(1) ? ARGS(1) : "";
    reg_val *v = NULL;
    if (k) for (int i = REG_MAX_VALS - 1; i >= 0; i--)
        if (g_regv[i].used && !strcasecmp(g_regv[i].path, k->path) && !strcasecmp(g_regv[i].name, n)) { v = &g_regv[i]; break; }
    if (!v) { TM_INFO("RegQueryValueExA(%s) -> (absent)", n); RET(2, 6); }
    if (type) wr32(type, v->type);
    if (!data) { if (cb) wr32(cb, v->len); RET(0, 6); }
    if (!cb || rd32(cb) < v->len) { if (cb) wr32(cb, v->len); RET(234, 6); }
    memcpy(G2H(data), v->data, v->len);
    if (cb) wr32(cb, v->len);
    RET(0, 6);
}
static void shim_RegQueryValueExW(void) {
    reg_load();
    uint32_t h = ARG(0), wn = ARG(1), type = ARG(3), data = ARG(4), cb = ARG(5);
    reg_key *k = reg_key_of(h);
    char n[256] = "";
    if (wn) tm_w2u(wn, n, sizeof n);
    reg_val *v = NULL;
    if (k) for (int i = REG_MAX_VALS - 1; i >= 0; i--)
        if (g_regv[i].used && !strcasecmp(g_regv[i].path, k->path) && !strcasecmp(g_regv[i].name, n)) { v = &g_regv[i]; break; }
    if (!v) { TM_INFO("RegQueryValueExW(%s) -> (absent)", n); RET(2, 6); }
    if (type) wr32(type, v->type);
    if (v->type == 1 || v->type == 2) {
        /* REG_SZ / REG_EXPAND_SZ: convert stored ASCII string to UTF-16LE */
        uint32_t chars = (uint32_t)strlen((const char *)v->data) + 1;
        uint32_t need = chars * 2u;
        if (!data) { if (cb) wr32(cb, need); RET(0, 6); }
        if (!cb || rd32(cb) < need) { if (cb) wr32(cb, need); RET(234, 6); }
        tm_u2w((const char *)v->data, data, chars);
        if (cb) wr32(cb, need);
        RET(0, 6);
    }
    if (!data) { if (cb) wr32(cb, v->len); RET(0, 6); }
    if (!cb || rd32(cb) < v->len) { if (cb) wr32(cb, v->len); RET(234, 6); }
    memcpy(G2H(data), v->data, v->len);
    if (cb) wr32(cb, v->len);
    RET(0, 6);
}
static void shim_RegSetValueExA(void) {
    reg_load();
    uint32_t h = ARG(0), type = ARG(3), data = ARG(4), cb = ARG(5);
    reg_key *k = reg_key_of(h);
    if (!k) { tm_set_last_error(6); RET(6, 6); }
    const char *n = ARGS(1) ? ARGS(1) : "";
    if (cb > sizeof g_regv[0].data) cb = sizeof g_regv[0].data;
    reg_val *v = NULL;
    for (int i = 0; i < REG_MAX_VALS; i++)
        if (g_regv[i].used && !strcasecmp(g_regv[i].path, k->path) && !strcasecmp(g_regv[i].name, n)) { v = &g_regv[i]; break; }
    if (!v) for (int i = REG_MAX_VALS - 1; i >= 0; i--) if (!g_regv[i].used) { v = &g_regv[i]; v->used = 1; snprintf(v->path, sizeof v->path, "%s", k->path); snprintf(v->name, sizeof v->name, "%s", n); break; }
    if (!v) { tm_set_last_error(8); RET(8, 6); }
    v->type = type; v->len = cb;
    if (data && cb) memcpy(v->data, G2H(data), cb);
    reg_flush();
    RET(0, 6);
}
static void shim_RegDeleteKeyA(void) {
    reg_load();
    uint32_t root = ARG(0);
    const char *sub = ARGS(1) ? ARGS(1) : "";
    const char *rn = reg_root_name(root);
    char full[REG_PATH];
    if (rn) snprintf(full, sizeof full, "%s\\%s", rn, sub);
    else { reg_key *k = reg_key_of(root); if (!k) { tm_set_last_error(6); RET(6, 2); } snprintf(full, sizeof full, "%s\\%s", k->path, sub); }
    size_t l = strlen(full);
    for (int i = 0; i < REG_MAX_VALS; i++)
        if (g_regv[i].used && !strncasecmp(g_regv[i].path, full, l)) g_regv[i].used = 0;
    reg_flush();
    RET(0, 2);
}
static void shim_RegCloseKey(void) { reg_key *k = reg_key_of(ARG(0)); if (k) k->used = 0; RET(0, 1); }

/* ------------------------------------------------------------ shell32 */
/* csidl -> path, as the shared runtime's ANSI/W versions map it */
static const char *acb_csidl_path(uint32_t csidl) {
    switch (csidl & 0xFF) {
    case 0x02: return "C:\\Users\\Player\\AppData\\Roaming\\Microsoft\\Windows\\Start Menu\\Programs";
    case 0x05: return "C:\\Users\\Player\\Documents";
    case 0x08: return "C:\\Users\\Player\\AppData\\Roaming\\Microsoft\\Windows\\Recent";
    case 0x09: return "C:\\Users\\Player\\AppData\\Roaming\\Microsoft\\Windows\\SendTo";
    case 0x0B: return "C:\\Users\\Player\\Start Menu";
    case 0x0E: return "C:\\Users\\Player\\Videos";
    case 0x10: return "C:\\Users\\Player\\Desktop";
    case 0x13: return "C:\\Users\\Player\\AppData\\Roaming\\Microsoft\\Windows\\Network Shortcuts";
    case 0x16: return "C:\\Users\\Player\\AppData\\Roaming\\Microsoft\\Windows\\Templates";
    case 0x1A: return "C:\\Users\\Player\\AppData\\Roaming";
    case 0x1B: return "C:\\Users\\Player\\AppData\\Roaming\\Microsoft\\Windows\\Start Menu\\Programs\\Startup";
    case 0x1C: return "C:\\Users\\Player\\AppData\\Local";
    case 0x1F: return "C:\\Users\\Player\\AppData\\Roaming\\Microsoft\\Windows\\Favorites";
    case 0x23: return "C:\\ProgramData";
    case 0x24: return "C:\\Windows";
    case 0x25: return "C:\\Windows\\System32";
    case 0x26: return "C:\\Program Files";
    case 0x27: return "C:\\Users\\Player\\Pictures";
    case 0x28: return "C:\\Users\\Player";
    case 0x2A: return "C:\\Windows\\System32";
    case 0x2B: return "C:\\Program Files\\Common Files";
    case 0x2D: return "C:\\Users\\Player\\Documents\\My Music";
    case 0x2E: return "C:\\Users\\Public\\Documents";
    case 0x2F: return "C:\\Program Files\\Common Files\\Microsoft Shared\\CD Setup";
    case 0x35: return "C:\\Users\\Player\\AppData\\Roaming\\Microsoft\\Windows\\Start Menu";
    case 0x37: return "C:\\Users\\Player\\AppData\\Roaming\\Microsoft\\Windows\\Templates";
    case 0x38: return "C:\\Users\\Public";
    case 0x39: return "C:\\ProgramData";
    default: return NULL;
    }
}
static void mkdirs_win(const char *p) {
    char host[2048]; tm_path_to_host(p, host, sizeof host);
    for (char *c = host + 1; *c; c++) if (*c == '/') { *c = 0; mkdir(host, 0755); *c = '/'; }
    mkdir(host, 0755);
}
/* SHGetSpecialFolderPathW(hwnd, path, csidl, create) */
static void shim_SHGetSpecialFolderPathW(void) {
    const char *p = acb_csidl_path(ARG(2));
    if (!p) { TM_WARN("SHGetSpecialFolderPathW csidl %X unknown", ARG(2)); RET(0, 4); }
    tm_u2w(p, ARG(1), 260);
    if (ARG(3)) mkdirs_win(p);
    TM_INFO("SHGetSpecialFolderPathW(%X) = %s", ARG(2), p);
    RET(1, 4);
}
/* SHGetFolderPathA(hwnd, csidl, token, flags, path) */
static void shim_SHGetFolderPathA(void) {
    const char *p = acb_csidl_path(ARG(1));
    if (!p) { TM_WARN("SHGetFolderPathA csidl %X unknown", ARG(1)); RET(0x80070002u, 5); }
    snprintf((char *)G2H(ARG(4)), 260, "%s", p);
    if (ARG(1) & 0x8000) mkdirs_win(p);
    RET(0, 5);
}
/* SHCreateDirectoryExW(hwnd, path, sa) */
static void shim_SHCreateDirectoryExW(void) {
    char p[1024];
    uint32_t w = ARG(1);
    if (w) { tm_w2u(w, p, sizeof p); mkdirs_win(p); }
    RET(0, 3);
}

/* ------------------------------------------------------------ version.dll (ANSI)
 * Only the game's own EXE carries a version resource here (RT_VERSION #1 of the mapped
 * image); every other file reports "no resource", as the game only logs it. */
uint32_t tm_find_resource_entry(uint32_t type, uint32_t name);
static int is_game_exe_a(uint32_t apath) {
    const char *p = ARGS(0);
    (void)apath;
    if (!p) return 0;
    const char *b = p; for (const char *q = p; *q; q++) if (*q == '\\' || *q == '/') b = q + 1;
    return !strcasecmp(b, "ACRSP.exe");
}
static void shim_GetFileVersionInfoSizeA(void) {
    uint32_t e = is_game_exe_a(0) ? tm_find_resource_entry(16, 1) : 0;
    if (ARG(1)) wr32(ARG(1), 0);
    if (!e) { tm_set_last_error(1813); RET(0, 2); }
    RET(rd32(e + 4), 2);
}
static void shim_GetFileVersionInfoA(void) {
    uint32_t e = is_game_exe_a(0) ? tm_find_resource_entry(16, 1) : 0;
    if (!e) { tm_set_last_error(1813); RET(0, 4); }
    uint32_t n = rd32(e + 4); if (n > ARG(2)) n = ARG(2);
    memcpy(G2H(ARG(3)), G2H(g_image.image_base + rd32(e)), n);
    RET(1, 4);
}
/* VerQueryValueA(pBlock, sub, &val, &len): the block is the EXE's own version resource */
static int ver_find_a(uint32_t node, const char *path, uint32_t *val, uint32_t *len);
static void shim_VerQueryValueA(void) {
    uint32_t v = 0, l = 0;
    int ok = ver_find_a(ARG(0), ARGS(1) ? ARGS(1) : "", &v, &l);
    if (ok) { if (ARG(2)) wr32(ARG(2), v); if (ARG(3)) wr32(ARG(3), l); }
    RET(ok, 4);
}
static int ver_find_a(uint32_t node, const char *path, uint32_t *val, uint32_t *len) {
    uint16_t wlen = rd16(node), vlen = rd16(node + 2), type = rd16(node + 4);
    uint32_t k = node + 6; while (rd16(k)) k += 2; k += 2;
    uint32_t v = (k + 3) & ~3u;
    uint32_t vbytes = type == 1 ? vlen * 2u : vlen;
    while (*path == '\\') path++;
    if (!*path) { *val = v; *len = vlen; return 1; }
    char comp[128]; size_t n = 0;
    while (path[n] && path[n] != '\\' && n < sizeof comp - 1) { comp[n] = path[n]; n++; }
    comp[n] = 0;
    uint32_t c = (v + vbytes + 3) & ~3u, end = node + wlen;
    while (c + 6 < end) {
        uint16_t cl = rd16(c);
        if (!cl) break;
        char key[128]; tm_w2u(c + 6, key, sizeof key);
        if (!strcasecmp(key, comp)) return ver_find_a(c, path + n, val, len);
        c = (c + cl + 3) & ~3u;
    }
    return 0;
}

/* ------------------------------------------------------------ oleaut32 by ordinal
 * ACBSP.exe imports SysAllocString/SysFreeString by ordinal (#2, #6) instead of by name. */
static void shim_ord2(void) {   /* SysAllocString(const OLECHAR *) */
    uint32_t s = ARG(0);
    if (!s) RET(0, 1);
    uint32_t n = (uint32_t)tm_wcslen(s);
    uint32_t b = tm_galloc(4 + 2 * n + 2);
    wr32(b, 2 * n); memcpy(G2H(b + 4), G2H(s), 2 * n + 2);
    RET(b + 4, 1);
}
static void shim_ord6(void) { if (ARG(0)) tm_gfree(ARG(0) - 4); RET(0, 1); }   /* SysFreeString */

static void shim_ShellExecuteA(void) { TM_WARN("ShellExecuteA(%s) ignored", ARGS(2) ? ARGS(2) : ""); RET(33, 6); }

/* ------------------------------------------------------------ user32 */
static void shim_LoadIconA(void) { RET(0x7001, 2); }
static void shim_LoadImageA(void) { RET(0x7002, 6); }
static void shim_SendMessageA(void) { RET(0, 4); }
static void shim_GetCursorInfo(void) {
    uint32_t p = ARG(0);
    if (p && rd32(p) >= 20) {
        wr32(p + 4, 0); /* flags = hidden */
        wr32(p + 8, 0); /* hCursor */
        wr32(p + 12, 0); wr32(p + 16, 0);
    }
    RET(1, 1);
}
/* EnumDisplayDevicesA(lpDevice, iDevNum, lpDisplayDevice, dwFlags) */
static void shim_EnumDisplayDevicesA(void) {
    uint32_t dev = ARG(1), out = ARG(2);
    if (dev != 0 || !out) RET(0, 4);
    uint32_t cb = rd32(out);
    if (cb < 424) RET(0, 4);
    memset(G2H(out + 4), 0, cb - 4);
    snprintf((char *)G2H(out + 4), 32, "\\\\.\\DISPLAY1");
    snprintf((char *)G2H(out + 36), 128, "Vulkan Display Adapter");
    wr32(out + 164, 5); /* DISPLAY_DEVICE_ACTIVE | DISPLAY_DEVICE_PRIMARY_DEVICE */
    RET(1, 4);
}
static void shim_SendInput(void) { RET(ARG(0), 3); }
static void shim_CharUpperBuffW(void) {
    uint32_t s = ARG(0), n = ARG(1);
    for (uint32_t i = 0; i < n; i++) {
        uint16_t c = rd16(s + 2 * i);
        if (c < 128) wr16(s + 2 * i, (uint16_t)toupper(c));
        else if (c >= 0xE0 && c <= 0xFE && c != 0xF7) wr16(s + 2 * i, (uint16_t)(c - 0x20));
    }
    RET(n, 2);
}
static void shim_CharLowerBuffW(void) {
    uint32_t s = ARG(0), n = ARG(1);
    for (uint32_t i = 0; i < n; i++) {
        uint16_t c = rd16(s + 2 * i);
        if (c < 128) wr16(s + 2 * i, (uint16_t)tolower(c));
        else if (c >= 0xC0 && c <= 0xDE && c != 0xD7) wr16(s + 2 * i, (uint16_t)(c + 0x20));
    }
    RET(n, 2);
}
/* wsprintfW(LPWSTR out, LPCWSTR fmt, ...) -- __cdecl varargs! */
static void shim_wsprintfW(void) {
    uint32_t out = ARG(0), fmt = ARG(1);
    if (!out || !fmt) RET(0, 0);
    int argi = 2;
    uint32_t pos = 0;
    for (uint32_t i = 0; pos < 1020; ) {
        uint16_t c = rd16(fmt + 2 * i++);
        if (!c) break;
        if (c != '%') { wr16(out + 2 * pos++, c); continue; }
        /* parse optional flags/width/length */
        char fbuf[32]; int fi = 0; fbuf[fi++] = '%';
        int is_l = 0, is_h = 0;
        while (fi < 28) {
            c = rd16(fmt + 2 * i++);
            if (!c) break;
            if (c == 'l') { is_l = 1; continue; }
            if (c == 'h') { is_h = 1; continue; }
            if (c == '%' || c == 'd' || c == 'i' || c == 'u' || c == 'x' || c == 'X' || c == 's' || c == 'S' || c == 'c' || c == 'p') break;
            fbuf[fi++] = (char)c;
        }
        if (!c) break;
        if (c == '%') { wr16(out + 2 * pos++, '%'); continue; }
        uint32_t val = ARG(argi++);
        if (c == 's' && !is_h) {
            if (val) for (uint32_t k = 0; pos < 1020; k++) { uint16_t ch = rd16(val + 2 * k); if (!ch) break; wr16(out + 2 * pos++, ch); }
        } else if (c == 'S' || (c == 's' && is_h)) {
            if (val) { const uint8_t *s = G2H(val); while (*s && pos < 1020) wr16(out + 2 * pos++, *s++); }
        } else if (c == 'c') {
            wr16(out + 2 * pos++, (uint16_t)val);
        } else {
            fbuf[fi++] = (c == 'p') ? 'X' : (char)c; fbuf[fi] = 0;
            char tmp[64];
            if (c == 'd' || c == 'i') snprintf(tmp, sizeof tmp, fbuf, (int32_t)val);
            else snprintf(tmp, sizeof tmp, fbuf, (uint32_t)val);
            for (const char *p = tmp; *p && pos < 1020; p++) wr16(out + 2 * pos++, (uint8_t)*p);
        }
        (void)is_l;
    }
    wr16(out + 2 * pos, 0);
    RET(pos, 0);
}

/* ------------------------------------------------------------ wininet */
static void shim_InternetGetCookieExA(void) { tm_set_last_error(259); RET(0, 6); }
static void shim_InternetSetCookieExA(void) { RET(0, 5); }

/* ------------------------------------------------------------ dbghelp */
static void shim_MiniDumpWriteDump(void) { RET(0, 7); }
static void shim_StackWalk64(void) { RET(0, 9); }
static void shim_SymGetModuleInfo64(void) { RET(0, 3); }
static void shim_SymFunctionTableAccess64(void) { RET(0, 2); }
/* The Havok stack tracer (and the engine's own crash reporter) only runs when something
 * already went wrong; with no symbol tables it gives up and the game prints its own
 * report, so every entry point reports "no symbols". */
static void shim_UnDecorateSymbolName(void) {
    const char *n = ARGS(0);
    uint32_t out = ARG(1), cap = ARG(2);
    if (!n || !out || !cap) RET(0, 4);
    snprintf((char *)G2H(out), cap, "%s", n);
    RET((uint32_t)strlen(n), 4);
}
static void shim_SymGetSymFromAddr(void) { RET(0, 4); }
static void shim_SymGetLineFromAddr(void) { RET(0, 4); }
static void shim_StackWalk(void) { RET(0, 9); }
static void shim_SymFunctionTableAccess(void) { RET(0, 2); }
static void shim_SymGetModuleBase(void) { RET(0, 2); }
static void shim_SymInitialize(void) { RET(1, 3); }
static void shim_SymGetModuleInfo(void) { RET(0, 3); }
static void shim_SymSetOptions(void) { RET(ARG(0), 1); }
static void shim_SymGetOptions(void) { RET(0, 0); }
static void shim_SymCleanup(void) { RET(1, 1); }

/* ------------------------------------------------------------ ws2_32 event / overlapped stubs */
static void shim_WSACreateEvent(void) {
    uint32_t fn = tm_proc_address("kernel32.dll", "CreateEventA");
    RET(fn ? tm_call_guest(fn, 4, 0, 1, 0, 0) : 0, 0);
}
static void shim_WSACloseEvent(void) {
    uint32_t fn = tm_proc_address("kernel32.dll", "CloseHandle");
    RET(fn ? tm_call_guest(fn, 1, ARG(0)) : 1, 1);
}
static void shim_WSAResetEvent(void) {
    uint32_t fn = tm_proc_address("kernel32.dll", "ResetEvent");
    RET(fn ? tm_call_guest(fn, 1, ARG(0)) : 1, 1);
}
static void shim_WSAEventSelect(void) { RET(0, 3); }
static void shim_WSAWaitForMultipleEvents(void) {
    uint32_t ms = ARG(3);
    if (ms && ms < 200) usleep(ms * 1000u);
    else if (ms) usleep(10000u);
    RET(258, 5); /* WSA_WAIT_TIMEOUT */
}
static void shim_WSASocketA(void) {
    uint32_t fn = tm_proc_address("ws2_32.dll", "socket");
    RET(fn ? tm_call_guest(fn, 3, ARG(0), ARG(1), ARG(2)) : 0xFFFFFFFFu, 6);
}
static void shim_WSAConnect(void) { tm_set_last_error(10065); RET(0xFFFFFFFFu, 7); }
static void shim_WSASendTo(void) { tm_set_last_error(10065); RET(0xFFFFFFFFu, 9); }
static void shim_WSARecvFrom(void) { tm_set_last_error(10035); RET(0xFFFFFFFFu, 9); }
static void shim_WSAGetOverlappedResult(void) { RET(0, 5); }

/* ------------------------------------------------------------ extra ACR kernel32 shims */
static void shim_CreateFileMappingA(void) {
    uint32_t fn = tm_proc_address("kernel32.dll", "CreateFileMappingW");
    uint32_t name_a = ARG(5), name_w = 0;
    if (name_a && *(const char *)G2H(name_a)) {
        const char *s = (const char *)G2H(name_a);
        uint32_t n = (uint32_t)strlen(s) + 1;
        name_w = tm_galloc(n * 2u);
        tm_u2w(s, name_w, n);
    }
    uint32_t r = fn ? tm_call_guest(fn, 6, ARG(0), ARG(1), ARG(2), ARG(3), ARG(4), name_w) : 0;
    if (name_w) tm_gfree(name_w);
    RET(r, 6);
}
static void shim_GetDiskFreeSpaceA(void) {
    if (ARG(1)) wr32(ARG(1), 8);          /* sectors per cluster */
    if (ARG(2)) wr32(ARG(2), 512);        /* bytes per sector */
    if (ARG(3)) wr32(ARG(3), 1048576u);   /* free clusters (~4 GB) */
    if (ARG(4)) wr32(ARG(4), 2097152u);   /* total clusters (~8 GB) */
    RET(1, 5);
}
static void shim_GetDiskFreeSpaceW(void) { shim_GetDiskFreeSpaceA(); }
static void shim_FormatMessageW(void) {
    uint32_t flags = ARG(0), buf = ARG(4), nsize = ARG(5);
    if (buf && nsize && !(flags & 0x100u)) wr16(buf, 0);
    RET(0, 7);
}
static void shim_GetTempPathW(void) {
    uint32_t cap = ARG(0), out = ARG(1);
    const char *tp = "C:\\Temp\\";
    uint32_t len = (uint32_t)strlen(tp);
    if (out && cap > len) tm_u2w(tp, out, cap);
    RET(len, 2);
}
static void shim_UnlockFileEx(void) { RET(1, 5); }
static void shim_CreateToolhelp32Snapshot(void) { tm_set_last_error(5); RET(0xFFFFFFFFu, 2); }
static void shim_Process32First(void) { RET(0, 2); }
static void shim_Process32Next(void)  { RET(0, 2); }
static void shim_Module32First(void)  { RET(0, 2); }
static void shim_Module32Next(void)   { RET(0, 2); }

static const tm_shim_def acb_win32_shims[] = {
#define K(n) TM_SHIM("kernel32.dll", n)
    K(DisableThreadLibraryCalls), K(LocalAlloc),
    K(GetUserGeoID), K(GetGeoInfoA), K(WaitForMultipleObjectsEx), K(GetEnvironmentVariableA),
    K(CreateProcessA), K(TerminateThread), K(OpenProcess), K(ReadProcessMemory), K(GetThreadContext),
    K(CreateNamedPipeA), K(ConnectNamedPipe), K(DisconnectNamedPipe), K(WaitNamedPipeA), K(SetNamedPipeHandleState),
    K(GetNumberOfConsoleInputEvents), K(PeekConsoleInputA), K(ReadConsoleInputA), K(FlushConsoleInputBuffer),
    K(CreateIoCompletionPort), K(GetQueuedCompletionStatus), K(PostQueuedCompletionStatus), K(GetExitCodeProcess), K(lstrcmpiA), K(GlobalFree),
    K(CreateFileMappingA), K(GetDiskFreeSpaceA), K(GetDiskFreeSpaceW), K(FormatMessageW),
    K(GetTempPathW), K(UnlockFileEx), K(CreateToolhelp32Snapshot),
    K(Process32First), K(Process32Next), K(Module32First), K(Module32Next),
#undef K
    TM_SHIM("shell32.dll", ShellExecuteA),
    TM_SHIM("shell32.dll", SHGetSpecialFolderPathW), TM_SHIM("shell32.dll", SHGetFolderPathA),
    TM_SHIM("shell32.dll", SHCreateDirectoryExW),
    TM_SHIM("version.dll", GetFileVersionInfoSizeA), TM_SHIM("version.dll", GetFileVersionInfoA),
    TM_SHIM("version.dll", VerQueryValueA),
#define A(n) TM_SHIM("advapi32.dll", n)
    A(RegCreateKeyA), A(RegOpenKeyExA), A(RegQueryValueExA), A(RegQueryValueExW), A(RegSetValueExA), A(RegDeleteKeyA), A(RegCloseKey),
#undef A
    { "oleaut32.dll", "#2", shim_ord2 }, { "oleaut32.dll", "#6", shim_ord6 },
    { "oleaut32.dll", "SysAllocString", shim_ord2 }, { "oleaut32.dll", "SysFreeString", shim_ord6 },
#define U(n) TM_SHIM("user32.dll", n)
    U(LoadIconA), U(LoadImageA), U(SendMessageA), U(GetCursorInfo), U(EnumDisplayDevicesA),
    U(SendInput), U(CharUpperBuffW), U(CharLowerBuffW), U(wsprintfW),
#undef U
    TM_SHIM("wininet.dll", InternetGetCookieExA), TM_SHIM("wininet.dll", InternetSetCookieExA),
#define D(n) TM_SHIM("dbghelp.dll", n)
    D(MiniDumpWriteDump), D(StackWalk64), D(SymGetModuleInfo64), D(SymFunctionTableAccess64),
    D(UnDecorateSymbolName), D(SymGetSymFromAddr), D(SymGetLineFromAddr), D(StackWalk), D(SymFunctionTableAccess),
    D(SymGetModuleBase), D(SymInitialize), D(SymGetModuleInfo), D(SymSetOptions), D(SymGetOptions), D(SymCleanup),
#undef D
#define W(n) TM_SHIM("ws2_32.dll", n)
    W(WSACreateEvent), W(WSACloseEvent), W(WSAResetEvent), W(WSAEventSelect),
    W(WSAWaitForMultipleEvents), W(WSASocketA), W(WSAConnect), W(WSASendTo), W(WSARecvFrom), W(WSAGetOverlappedResult),
#undef W
};

void acb_win32_register(void) {
    tm_register_shims(acb_win32_shims, sizeof acb_win32_shims / sizeof acb_win32_shims[0]);
}
