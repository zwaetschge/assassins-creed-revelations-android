# Changelog

## 0.1.4 — 2026-12-07
- **Custom Vulkan Driver Support (`VulkanDriverManager.java`, `Launcher.java`, `MainActivity.java`, `vk_driver.cpp`)**:
  - Added Android SAF import in **Settings** (`IMPORT VULKAN DRIVER (.ZIP / .SO)`) supporting standard Adrenotools `.zip` packages (`meta.json` with `name` + `libraryName` and `.so`) as well as raw ARM64 ELF `.so` files, extracted into app-private `filesDir/drivers/<id>/`.
  - Extended Vulkan driver selector to cycle `Auto | Bundled Turnip | System | Custom (<DriverName>)`, with one-tap removal (`REMOVE CUSTOM DRIVER`) resetting cleanly to `Auto`.
  - Native loader loads custom drivers via `libadrenotools` (`ADRENOTOOLS_DRIVER_CUSTOM`, with `dlopen` secondary fallback) and falls back cleanly to System Vulkan on load/adapter failure without crashing.
- **Diagnostics, Localization & 16-KiB Packaging (`jni_main.c`, `strings.xml`, `CMakeLists.txt`, `build_lazy_all.sh`)**:
  - Upgraded **Copy Log** to prepend a 6-line diagnostic header (APK/JIT version, device/Android, resolution/graphics/FPS settings, active GPU + Vulkan driver name/path from `last_diag.txt`, GameDir) and filter repetitive teardown spam (`DeleteCriticalSection`/`VirtualFree`).
  - Localized all new driver UI & error strings across all 5 languages (`EN / DE / FR / IT / ES`).
  - Enforced 16-KiB ELF `PT_LOAD` alignment across all native libraries (including `libadrenotools` hooks) plus `zipalign -f -P 16 4` and v2+v3 signing (`--v4-signing-enabled false`).

## 0.1.3 — 2026-12-06
- **Fixed broken controls on launch (`runtime/src/dinput8.c`, `k32_file.c`, `input.c`):**
  - Root cause: `dinput8.c` enumerated a synthetic DirectInput gamepad (`"Controller (XBOX 360 For Windows)"`, VID `045E` / PID `028E`), which has no matching profile in Revelations' `DefaultBindings.map` — causing `ACRSP.exe` to auto-select it with empty button bindings and ignore Keyboard+Mouse (blocking left-stick walking, right-screen camera drag, and all action buttons).
  - Fix: disable DirectInput gamepad enumeration and the `[Input] SelectedInput` override by default (`AC_DINPUT_GAMEPAD=1` re-enables for diagnostics) so Revelations cleanly uses `[KeyboardMouse2]` (`Keyboard and Mouse`), driven by `pad_keys_bridge` + `nativeMouseRel` for both touch controls and physical gamepads. Also fixed `PK_MOVIE` (`StickLeft`) from `'9'` to `'V'` (`DIK_V`, matching Revelations' `DefaultBindings.map` `StickLeft=47`).
  - Verified live on iPlay 60 mini Turbo: left-stick walking, High-Profile (`PROFILE`) sprinting across Animus Island, smooth right-screen analog camera rotation, and Pause/Confirm buttons all work out of the box.

## 0.1.2 — 2026-12-06
- **Fixed 256-px UI/HUD tile corruption on Qualcomm Adreno 710 (`driver 512.615.84`, iPlay 60 mini Turbo):**
  - Root cause: Revelations unbound the depth-stencil surface (`SetDepthStencilSurface(NULL)`) right before compositing the scene onto the backbuffer and immediately re-bound it for the UI overlay pass, splitting the final backbuffer into two Vulkan render passes; on Adreno 710 (`512.615.84`), the second pass's GMEM `LOAD_OP_LOAD` corrupted the `256×144` tiles touched by UI geometry (cursor, `PRESS ENTER`, Story Mode menus, HUD banners).
  - Fix (`gfx/dxvk9/prepare.py`, `D3D9DeviceEx::SetDepthStencilSurface`): keep a compatible depth-stencil surface bound on the swapchain backbuffer when `SetDepthStencilSurface(NULL)` is called while depth/stencil writes are off and depth test is disabled or `D3DCMP_ALWAYS` (provable D3D9 no-op, default ON; disable via `AC_VK_KEEP_DS=0`). Eliminates 100% of the tile glitches and avoids a redundant GMEM spill/reload every frame.
  - Verified live on iPlay 60 mini Turbo across Title Screen, Main Menu, Story Mode save screen, and 3D Animus Island (100% artifact-free).

## 0.1.1 — 2026-12-06
- **Real-hardware Android verification on 2 devices (clean-room Lazy JIT APK `v0.1.1-lazy`):**
  - **Samsung Galaxy Tab S8 Ultra (`SM-X900`, Snapdragon 8 Gen 1, Adreno 730, Android 16, system Qualcomm Vulkan driver):**
    - 100% artifact-free UI and 3D rendering across Launcher, Bink intros, Animus Title Screen, Main Menu, `ENTER NAME`, White Room, and playable 3D **Animus Island** (confirming the minor Scaleform blur-panel glitch seen on iPlay 60 is specific to older Adreno 710 / Android 14 stock drivers).
    - Measured **`59.3–61.7 fps`** Title/Menus, **`46.2–49.1 fps`** White Room, and **`40.8–43.5 fps`** steady-state 3D Animus Island at `720p High` (`TM_MAX_FPS=60`), locked **`30.0–30.1 fps`** at default 30-fps cap, with cold-restart Orbit savegame reload verified.
  - **Alldocube iPlay 60 mini Turbo (Snapdragon 6 Gen 1, Adreno 710, Android 14, system Qualcomm Vulkan driver):**
    - Verified full playable end-to-end flow: localized launcher → Bink intros (`41.5–43.5 fps`, DirectSound 8 → AAudio) → Animus Title Screen (`33.5–37.5 fps`) → Main Menu → Animus White Room → playable 3D **Animus Island** (`19.0–27.6 fps` at `720p High`, `25.7–30.9 fps` steady-state at `720p Low`).
    - Verified clean-room offline Orbit savegame persistence across cold restarts (`1.sav` / `2.sav` under `user/Saves/40/`), virtual left stick + analog right-screen camera + Pause menu.
    - Confirmed Adreno 7xx Vulkan driver policy: system Qualcomm driver (`auto`) is smooth and stable; forced Turnip ran at half speed and hung during intro playback.
- **Launcher & diagnostics polish:**
  - Fixed remaining `"ACB"` branding strings in `Launcher.java` (`ACR RECOMP` header), `AcbModManagerDialog.java`, and `AcbNexusModsDialog.java`, and switched native Android logcat tag from `ACBRecomp` to `ACRRecomp` (`jni_main.c`, `vk_driver.cpp`).
  - Updated required game-data size hint from `3.8 GB` to `7.5 GB` across all 5 launcher locales (`EN / DE / FR / IT / ES`) and READMEs.
  - Added verified iPlay 60 mini Turbo device screenshots under `docs/images/`.

## 0.1.0 — 2026-12-06
- **Initial Android arm64 Clean-Room Lazy JIT port (`v0.1.0-lazy`) of Assassin's Creed: Revelations (PC Steam, AppID 201870)**:
  - **Binary & engine support (`ACRSP.exe`, unencrypted PE32 with `.reloc`, + `binkw32.dll` at `0x18000000`)**:
    - Built on the clean-room Rust `iced-x86` + Cranelift ARM64 Lazy JIT engine (`acjit-v5`) with
      persistent ASLR-safe JIT cache, Cheat Engine `.CT` table loader, and zero lifted game code or
      copyrighted assets in the APK (`0` `sub_00` symbols).
    - Full AArch64 cross-codegen sweep verified: **`171,754 / 171,754`** `ACRSP.exe` + `binkw32.dll`
      entry points lowered cleanly to ARM64 (`0` errors, `79,522,320` bytes / `75.84 MiB` ARM64 code).
    - Generated Revelations C++ EH try-block table (`runtime/src/eh_table.inc`, `config/eh_wrap.txt`,
      `47/48` functions) and `.text`/`.rdata` bounds (`0x00401000..0x0275F000`).
    - Bound all `322/322` `ACRSP.exe` imports and `77/77` `binkw32.dll` exports.
  - **Offline Ubisoft Orbit & Uplay clients (`runtime/src/acr_orbit.c`, `runtime/src/acb_uplay.c`)**:
    - Clean-room offline C++ `__thiscall` implementation of all 22 `ubiorbitapi_r2_loader.dll`
      exports (`OrbitClient`, `SavegameInfo`, `SavegameReader`, `SavegameWriter`), persisting
      savegames locally under `<user_dir>/Saves/<prod>/`.
    - Fixed `upc_r1_loader.dll` `UPLAY_PRODUCT_GetProductList` (`out_list` pointer semantics) and
      `UPLAY_GetOverlappedOperationResult` (returning `TRUE` + `UPLAY_OverlappedResult_Ok`), plus
      added `UPLAY_GetLastError` and `UPLAY_ACH_Write`.
  - **Win32, D3DX9, Bink & DXVK-Native runtime (`runtime/src/acb_win32.c`, `ac_d3dx9.c`, `ac_bink.c`, `gfx/dxvk9/`)**:
    - Added `d3dx9_43.dll!D3DXCheckTextureRequirements`, `_BinkCopyToBufferRect@44`, `_BinkGoto@12`,
      `CreateFileMappingA`, `GetDiskFreeSpaceA/W`, `FormatMessageW`, `GetTempPathW`, `UnlockFileEx`,
      `RegQueryValueExW`, Toolhelp32 snapshot/process/module stubs, `oleaut32.dll!SysAllocString/SysFreeString`,
      and IOCP queue handling.
    - Retained DXVK-Native 1.9.2b `SCALED` vertex-format emulation (Adreno 7xx+ stock drivers),
      adaptive UMA VRAM config, priority-ordered `tm_machine_lock`, and Adreno-6xx-only Turnip
      auto-selection.
  - **Localized Android Launcher (`ch.plum.acrrecomp`, EN / DE / FR / IT / ES)**:
    - Full importer for PC Steam `ACRSP.exe` (SHA-256 verified), `DataPC*.forge`, `penrose/`,
      `Videos/`, `SoundData/`, `localization.lang*`, `achievements`, `version.bin`, and
      `DefaultBindings.map`.
    - Syncs `ACRevelations.ini` resolution (`Native | 900p | 720p | 540p`), graphics preset
      (`In-game | High | Medium | Low`), frame cap (`30 | 60 fps`), and Vulkan driver selection.
