/*
 * acb_uplay.c - Offline stand-in for Ubisoft's Uplay PC client (upc_r1_loader.dll).
 *
 * Assassin's Creed Brotherhood is a Steam/Uplay build of 2010/2011: it imports eight
 * functions from the Uplay PC loader (upc_r1_loader.dll) and creates its whole online
 * layer (Scimitar's engine/onlineservices/uplaywin) on top of them. Every one of them
 * is __cdecl, and the client is started only to hand out an account name; the game's
 * own savegames and settings are written with plain Win32 file/registry calls, so an
 * offline client that reports "started, no events" is enough to play single player.
 *
 * What the game does with them (from the caller sites in ACBSP.exe):
 *   UPLAY_Start(hWnd, flags, version)      once, from the Uplay client's own thread setup
 *   UPLAY_Update()                         every frame; delivers queued events
 *   UPLAY_GetNextEvent(UplayEvent *out)    polled after every Update until it returns 0
 *   UPLAY_Quit()                           at shutdown
 *   UPLAY_PRODUCT_GetProductList(&list)    product/ownership list, a refcounted object
 *   UPLAY_PRODUCT_ReleaseProductList(list) drops that reference
 *   UPLAY_HasOverlappedOperationCompleted(op) / UPLAY_GetOverlappedOperationResult(op, &res)
 *                                          the async result of a started operation
 *
 * UplayEvent is at least { uint32 type; uint32 pad; ... } in the game's layout; with no
 * event ever queued the game never touches the payload, so nothing of it is guessed here.
 * DM_UPLAY_LOG=1 logs every call.
 */
#define _GNU_SOURCE
#include "tmrt.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static int uplay_log_on(void) {
    static int v = -1;
    if (v < 0) { const char *e = getenv("DM_UPLAY_LOG"); v = e && *e && strcmp(e, "0") ? 1 : 0; }
    return v;
}

#define ULOG(...) do { if (uplay_log_on()) TM_INFO("uplay: " __VA_ARGS__); } while (0)
/* Return address of the guest call plus the stack words it pushed, to see the call's
 * argument count next to the disassembly when a signature is in doubt. */
#define USTACK(tag) do { if (uplay_log_on()) TM_INFO("uplay: %s from %08X esp %08X args %08X %08X %08X %08X %08X", \
    tag, rd32(g_esp), g_esp, rd32(g_esp + 4), rd32(g_esp + 8), rd32(g_esp + 12), rd32(g_esp + 16), rd32(g_esp + 20)); } while (0)

/* One product list object, handed out once and reference counted by the game. It is a
 * guest block: the game walks it with its own code, so it must live in guest memory. */
#define UPLAY_LIST_BYTES 128
static uint32_t g_products;   /* guest VA of the (empty) list, 0 until first asked */

/* UPLAY_Start(hwnd, flags): the game's own call site (0x0040D2AD) pushes two arguments
 * and drops eight bytes afterwards, which is the signature this build was made against. */
static void shim_UPLAY_Start(void) {
    USTACK("Start");
    uint32_t hwnd = ARG(0), flags = ARG(1);
    /* 0 = client present; DM_UPLAY_START_FAIL=1 reports "no client" so the engine
     * skips its online layer entirely. */
    int rc = 0;
    const char *e = getenv("DM_UPLAY_START_FAIL");
    if (e && *e && strcmp(e, "0")) rc = 1;
    ULOG("Start(hwnd=%08X, flags=%08X) -> %d", hwnd, flags, rc);
    RETC((uint32_t)rc);
}

/* UPLAY_Update() returns "keep running": the frame pump at 0x004467D0 calls it, and on
 * 0 posts PostQuitMessage(1) and lets WinMain return (the whole game then shuts down
 * after the first frame). Non-zero means "client alive, no shutdown request", then the
 * game drains GetNextEvent() until that returns 0. */
static void shim_UPLAY_Update(void) {
    USTACK("Update");
    RETC(1);
}

static void shim_UPLAY_Quit(void) {
    ULOG("Quit()");
    RETC(0);
}

/* No queued event: the game keeps its own offline/single-player state then. */
static void shim_UPLAY_GetNextEvent(void) {
    USTACK("GetNextEvent"); RETC(0); }

/* UPLAY_PRODUCT_GetProductList(flags, UPLAY_PRODUCT_List **out_list, UPLAY_Overlapped *ov):
 * Writes pointer to an empty product list ({ uint32 count = 0; void *items = NULL; }) into
 * *out_list (ARG(1)) and returns 1 (success). */
static void shim_UPLAY_PRODUCT_GetProductList(void) {
    USTACK("GetProductList");
    uint32_t flags = ARG(0), out_list = ARG(1), ov = ARG(2);
    if (!g_products) {
        g_products = tm_galloc(UPLAY_LIST_BYTES);
        memset(G2H(g_products), 0, UPLAY_LIST_BYTES);
    }
    if (out_list) wr32(out_list, g_products);
    (void)ov;
    ULOG("PRODUCT_GetProductList(flags=%08X) -> 0 products, list %08X", flags, g_products);
    RETC(1);
}

static void shim_UPLAY_PRODUCT_ReleaseProductList(void) {
    USTACK("ReleaseProductList");
    ULOG("PRODUCT_ReleaseProductList(%08X)", ARG(0));
    RETC(1);
}

/* Overlapped operations complete synchronously with UPLAY_OverlappedResult_Ok (0).
 * Both HasOverlappedOperationCompleted and GetOverlappedOperationResult return 1 (TRUE). */
static void shim_UPLAY_HasOverlappedOperationCompleted(void) {
    USTACK("HasOverlappedOperationCompleted"); RETC(1); }

static void shim_UPLAY_GetOverlappedOperationResult(void) {
    USTACK("GetOverlappedOperationResult");
    uint32_t op = ARG(0), out = ARG(1);
    if (out) wr32(out, 0);   /* UPLAY_OverlappedResult_Ok */
    ULOG("GetOverlappedOperationResult(op %08X) -> 1 (ok)", op);
    RETC(1);
}

static void shim_UPLAY_GetLastError(void) {
    ULOG("GetLastError() -> 0");
    RETC(0);
}

static void shim_UPLAY_ACH_Write(void) {
    ULOG("ACH_Write(id=%u) -> 1", ARG(0));
    RETC(1);
}

/* Handles that a file API asks about: nothing of the offline client is a pipe. The
 * runtime's file layer (k32_file.c) calls these for every handle. */
int acb_uplay_is_pipe(uint32_t h) { (void)h; return 0; }
int acb_uplay_pipe_read(uint32_t h, uint32_t buf, uint32_t n, uint32_t got, uint32_t ov) {
    (void)h; (void)buf; (void)n; if (got) wr32(got, 0); (void)ov; return 0;
}
int acb_uplay_pipe_write(uint32_t h, uint32_t buf, uint32_t n, uint32_t put, uint32_t ov) {
    (void)h; (void)buf; (void)n; if (put) wr32(put, 0); (void)ov; return 0;
}
int acb_uplay_pipe_overlapped(uint32_t h, uint32_t ov, uint32_t out_n) {
    (void)h; (void)ov; if (out_n) wr32(out_n, 0); return 0;
}
int acb_uplay_pipe_peek(uint32_t h, uint32_t avail_ptr) { (void)h; if (avail_ptr) wr32(avail_ptr, 0); return 0; }

static const tm_shim_def uplay_shims[] = {
#define U(n) TM_SHIM("upc_r1_loader.dll", n)
    U(UPLAY_Start),
    U(UPLAY_Update),
    U(UPLAY_Quit),
    U(UPLAY_GetNextEvent),
    U(UPLAY_PRODUCT_GetProductList),
    U(UPLAY_PRODUCT_ReleaseProductList),
    U(UPLAY_HasOverlappedOperationCompleted),
    U(UPLAY_GetOverlappedOperationResult),
    U(UPLAY_GetLastError),
    U(UPLAY_ACH_Write),
#undef U
};

void acb_uplay_register(void) {
    tm_register_shims(uplay_shims, sizeof uplay_shims / sizeof uplay_shims[0]);
}
