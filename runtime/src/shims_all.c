/* shims_all.c - register every shim module. */
#include "tmrt.h"
void tm_k32_core_register(void);
void tm_k32_str_register(void);
void tm_k32_file_register(void);
void tm_misc_register(void);
void tm_dinput8_register(void);
void tm_net_register(void);
void ac_win32_register(void);    /* ac_win32.c: ANSI/user32/advapi32/... entries Assassin's Creed imports */
void ac_d3d9_register(void);     /* gfx/d3d9_bridge.cpp: Direct3DCreate9 over DXVK */
void ac_d3dx9_register(void);    /* ac_d3dx9.c: the two D3DX9 helpers the game imports */
void ac_dsound_register(void);   /* audio/dsound.c: DirectSound8 + EAX over OpenAL */
void ac_bink_register(void);     /* ac_bink.c: binkw32.dll */
void acb_uplay_register(void);   /* acb_uplay.c: offline upc_r1_loader.dll */
void acr_orbit_register(void);   /* acr_orbit.c: offline ubiorbitapi_r2_loader.dll + local saves */
void acb_win32_register(void);   /* acb_win32.c: additional ACR/ACB Win32/ws2/wininet/dbghelp shims */

void tm_shims_register_all(void) {
    tm_k32_core_register();
    tm_k32_str_register();
    tm_k32_file_register();
    tm_misc_register();
    tm_dinput8_register();
    tm_net_register();
    ac_win32_register();
    ac_d3d9_register();
    ac_d3dx9_register();
    ac_dsound_register();
    ac_bink_register();
    acb_uplay_register();
    acr_orbit_register();
    acb_win32_register();
}
