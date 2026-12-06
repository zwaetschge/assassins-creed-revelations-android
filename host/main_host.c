/* Desktop debug host: runs the lifted game on Linux x86-64 (Xvfb + lavapipe in the container).
 * usage: achost <game folder>/AssassinsCreed_Dx9.exe [user_dir] */
#ifndef _GNU_SOURCE
#define _GNU_SOURCE /* REG_RIP in the fault reporter below */
#endif
#include "tmrt.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <signal.h>
#include <unistd.h>
#include <ucontext.h>
#include <execinfo.h>
#include <dlfcn.h>

static void on_sig(int sig, siginfo_t *si, void *uc) {
    uintptr_t a = (uintptr_t)si->si_addr, b = (uintptr_t)g_mem_base;
    char m[160];
    /* RIP of the faulting host instruction: the guest register copies in
     * tm_dump_state only move on a call, so this is what says WHICH lifted
     * instruction faulted (addr2line resolves it when the file was built with
     * -DAC_GUEST_DEBUG=ON, see AC_GUEST_DEBUG_FILES in host/CMakeLists.txt). */
    uintptr_t rip = uc ? (uintptr_t)((ucontext_t *)uc)->uc_mcontext.gregs[REG_RIP] : 0;
    if (a >= b && a < b + 0x100000000ull) snprintf(m, sizeof m, "signal %d at guest %08X in func %08X (host pc %p)", sig, (unsigned)(a - b), g_cur_func, (void *)rip);
    else snprintf(m, sizeof m, "signal %d at host %p in func %08X (host pc %p)", sig, si->si_addr, g_cur_func, (void *)rip);
    tm_dump_state(m);
    if (rip) {
        Dl_info di; memset(&di, 0, sizeof di);
        if (dladdr((void *)rip, &di) && di.dli_fbase) {
            unsigned long off = (unsigned long)(rip - (uintptr_t)di.dli_fbase);
            TM_ERR("host pc offset 0x%lx in %s - addr2line -f -e %s 0x%lx", off,
                   di.dli_fname ? di.dli_fname : "?", di.dli_fname ? di.dli_fname : "achost", off);
        }
        void *bt[16]; int n = backtrace(bt, 16); backtrace_symbols_fd(bt, n, 2);
    }
    fflush(stderr); _exit(139);
}
void *dxvkCreateTestWindow(void);
void ac_d3d9_set_window(void *window, int available);
void tm_user32_set_screen(int w, int h);
int main(int argc, char **argv) {
    struct sigaction sa; memset(&sa, 0, sizeof sa); sa.sa_sigaction = on_sig; sa.sa_flags = SA_SIGINFO;
    sigaction(SIGSEGV, &sa, 0); sigaction(SIGBUS, &sa, 0); sigaction(SIGFPE, &sa, 0); sigaction(SIGILL, &sa, 0);
    if (argc < 2) { fprintf(stderr, "usage: %s <game>/AssassinsCreed_Dx9.exe [user_dir]\n", argv[0]); return 2; }
    if (getenv("TM_TRACE")) tm_log_level = TM_LOG_TRACE;
    char game[1024]; snprintf(game, sizeof game, "%s", argv[1]);
    char *s = strrchr(game, '/'); if (s) *s = 0; else strcpy(game, ".");
    const char *user = argc > 2 ? argv[2] : "/tmp/ac-user";
    char temp[1100]; snprintf(temp, sizeof temp, "%s/Temp", user);
    tm_path_set_roots(game, user, temp);
    tm_user32_set_screen(1280, 720);
    if (getenv("DISPLAY")) {
        void *w = dxvkCreateTestWindow();
        if (w) ac_d3d9_set_window(w, 1); else fprintf(stderr, "no X display: rendering unavailable\n");
    }
    int r = tm_run(argv[1]);
    fprintf(stderr, "tm_run returned %d\n", r);
    return r;
}
