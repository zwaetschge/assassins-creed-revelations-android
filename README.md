# Assassin's Creed: Revelations (PC) – Android port

The PC version of **Assassin's Creed: Revelations** (Steam, AppID 201870) as a native Android app
(arm64), playable offline with local savegames.

- **Clean-Room Lazy JIT Edition (Direct APK, no PC build required):** The clean-room APK contains
  **zero** copyrighted game code or assets (`0` lifted symbols) and includes bundled MIT Mesa Turnip
  for Adreno 6xx GPUs. Import your legally owned **PC Steam Assassin's Creed: Revelations** folder
  or ZIP in the launcher; an on-device Rust `iced-x86` + Cranelift ARM64 JIT (`acjit-v5`) compiles
  encountered x86 functions from `ACRSP.exe` and `binkw32.dll` into a persistent ASLR-safe cache.

A custom Win32 runtime replaces kernel32/user32/advapi32/shell32/Winsock/DirectInput/XInput/DirectSound,
clean-room offline clients replace Ubisoft Uplay (`upc_r1_loader.dll`) and Orbit
(`ubiorbitapi_r2_loader.dll`, local savegames under `<user_dir>/Saves/`), Direct3D 9 runs on Vulkan
through DXVK-Native 1.9.2b (including `SCALED` vertex-format emulation for Qualcomm Adreno 7xx+
stock drivers), and audio goes through AAudio. No emulator, no Wine, no Box64.
*Assassin's Creed* is a trademark of Ubisoft; this project is not affiliated with or endorsed by
Ubisoft or Valve.

*Deutsche Version: [README.de.md](README.de.md)*

## Status (v0.1.0-lazy)

- **Host-verified (Linux x86-64 Lazy JIT + DXVK-Native + Vulkan/lavapipe):**
  - Cleanly loads `ACRSP.exe` (unencrypted PE32, `322/322` imports bound, `0` missing) and
    `binkw32.dll` (`77/77` exports bound, `0` missing).
  - Offline `OrbitClient` (`StartLauncher`, `GetLoginDetails`, `GetSavegameList`) + `UPLAY`
    (`UPLAY_Start`, `UPLAY_PRODUCT_GetProductList`, `UPLAY_GetOverlappedOperationResult`) verified.
  - Direct3D 9 device creation (`1280×720`), DirectSound 8 48 kHz mixing, `binkw32.dll` intro videos
    (`ubi_logo.bik`, `warning_disclaimer.bik`, `enddemo.bik` at up to `43.1 fps` on software
    lavapipe), and transition into `DataPC_TitleScreen.forge` / `DataPC_WhiteRoom.forge` verified.
- **ARM64 cross-codegen verification:** **`171,754 / 171,754`** functions (`ACRSP.exe` +
  `binkw32.dll`) lowered to `aarch64-linux-android` with **`0` errors** (`75.84 MiB` ARM64 code).
- **Android APK (`v0.1.0-lazy`):** Built, `0` lifted symbols verified (`llvm-nm`), 16 KiB ELF
  alignment verified (`0x4000`), APK v2 signature verified (`apksigner`). **Device testing on
  physical Android hardware is pending.**

## Quick Start (Lazy JIT APK — No PC Build Needed)

1. Install `AssassinsCreedRevelations-Android-0.1.0-lazy.apk` on your ARM64 Android device
   (Android 10+, Vulkan 1.1+).
2. Open **AC Revelations → Import Game Data** and pick your legally owned **PC Steam Assassin's
   Creed: Revelations** folder or ZIP (~3.8 GB required files).
3. Recommended: in **Settings → Resolution**, select **`720p (Balanced)`** for smooth performance on
   High graphics.
4. Tap **PLAY** (Boot #1 compiles encountered functions on-device into a persistent JIT cache; Boot
   #2+ starts directly from cache).

## Controls & Launcher Settings

`runtime/src/input.c` maps the on-screen touch pad and hardware gamepads directly to Revelations'
`DefaultBindings.map` (`[KeyboardMouse2]`) bindings:

| Touch / Pad | Binding | Action |
| --- | --- | --- |
| Left stick | `W A S D` | Move |
| Right-screen drag | Relative mouse (`nativeMouseRel`) | Smooth analog camera |
| `FEET` (A) | `SPACE` | Legs / jump / free-run |
| `PUNCH` (X) | Left mouse button | Attack |
| `PROFILE` (RT) | Right mouse button | High profile / sprint |
| `HEAD` (Y) | `E` | Head / Eagle Sense / interact |
| `GENTLE` (B) | `SHIFT` | Empty hand / gentle push |
| `INV` (RB) | `Q` | Weapon wheel |
| D-pad | `2` / `3` / `4` / `1` | Quick weapons & medicine |
| `CAM` / `CENTER` (RS) | `C` | Center camera |
| Target lock (LT) | `F` | Lock target |
| `CONFIRM` | `ENTER` | Menu confirm |
| `PAUSE` (Start) / `MAP` (Back) | `ESC` / `TAB` | Pause menu / map |

The launcher is localized in **English, German, French, Italian, and Spanish** and exposes
**Resolution** (`Native | 900p | 720p | 540p`), **Graphics quality** (`In-game | High | Medium | Low`),
**Frame limit** (`30 | 60 fps`), **Vulkan driver** (`Auto` selects Turnip on Adreno 6xx only and
keeps the system driver on Adreno 7xx/8xx and Mali), **Touch controls**, and a built-in **Mod
Manager** (`.CT` / `.forge` / Nexus Mods).

## What you need

- Your legally owned PC copy of **Assassin's Creed: Revelations (Steam)** matching
  [`port/ref-hashes.sha256`](port/ref-hashes.sha256):
  - `ACRSP.exe`: `b023538656cfac9add28979b3f1065f089aafc045f8ff02b999100ef1b8d93b8`
  - `binkw32.dll`: `845f1ea36a75122fb8e10e508418893c091e2a632a4063d9ad22fc4628e12bf0`

## Building from source

```sh
./build.sh --lazy
```

Produces `out/AssassinsCreedRevelations-Android-0.1.0-lazy.apk` and `out/SHA256SUMS.txt` without
needing any game files on the build machine.
