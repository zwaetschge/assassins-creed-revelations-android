# Assassin's Creed: Revelations (PC) – Android port

The PC version of **Assassin's Creed: Revelations** (Steam, AppID 201870) as a native Android app
(arm64), playable offline with local savegames.

- **Clean-Room Lazy JIT Edition (Direct APK, no PC build required):** The clean-room APK contains
  **zero** copyrighted game code or assets (`0` lifted symbols) and includes bundled MIT Mesa Turnip
  for Adreno 6xx GPUs. Import your legally owned **PC Steam Assassin's Creed: Revelations** folder
  or ZIP in the launcher; an on-device Rust `iced-x86` + Cranelift ARM64 JIT (`acjit-v5`) compiles
  encountered x86 functions from `ACRSP.exe` and `binkw32.dll` into a persistent ASLR-safe cache.
- **Self-Build ARM64 AOT Edition (`--aot`, with automatic Lazy-JIT fallback):** Reproducible
  single-command Docker build on Linux, macOS, or Windows/WSL2 that precompiles `ACRSP.exe` and
  `binkw32.dll` from your own PC copy into an ASLR-safe relocatable ARM64 AOT bundle inside your
  personal APK for zero first-launch JIT warmup (unharvested targets and `.CT` mod caves fall back
  seamlessly to the embedded Lazy JIT). **Never redistribute AOT APKs compiled from your game copy.**

A custom Win32 runtime replaces kernel32/user32/advapi32/shell32/Winsock/DirectInput/XInput/DirectSound,
clean-room offline clients replace Ubisoft Uplay (`upc_r1_loader.dll`) and Orbit
(`ubiorbitapi_r2_loader.dll`, local savegames under `<user_dir>/Saves/`), Direct3D 9 runs on Vulkan
through DXVK-Native 1.9.2b (including `SCALED` vertex-format emulation for Qualcomm Adreno 7xx+
stock drivers), and audio goes through AAudio. No emulator, no Wine, no Box64.
*Assassin's Creed* is a trademark of Ubisoft; this project is not affiliated with or endorsed by
Ubisoft or Valve.

*Deutsche Version: [README.de.md](README.de.md)*

## Status (v0.1.3-lazy)

- **Device-verified on real Android hardware (2 devices, 100% artifact-free UI & 3D, controls verified live, clean-room Lazy JIT APK `v0.1.3-lazy`):**
  - **Samsung Galaxy Tab S8 Ultra (`SM-X900`, Snapdragon 8 Gen 1, Adreno 730, Android 16, `2960×1848`, system Qualcomm Vulkan driver):**
    - **100% artifact-free rendering** across Launcher (`ACR RECOMP`), Bink intros (`30.0 fps` at default 30-fps cap, `5` DirectSound → AAudio channels), Animus Title Screen (`PRESS ENTER`), Main Menu (`STORY MODE`), `ENTER NAME` dialog, Animus White Room, and 3D **Animus Island** (`DataPC_ACFE_PenroseIsland.forge`).
    - **Measured performance (`1154×720`, High graphics, `TM_MAX_FPS=60`):** **`59.3–61.7 fps`** Title/Menus, **`46.2–49.1 fps`** Animus White Room, **`40.8–43.5 fps`** steady-state playable 3D Animus Island (`Present 1.2–1.4 ms`), locked **`30.0–30.1 fps`** at default 30-fps cap.
    - **Offline Orbit savegame persistence verified live:** `SavegameWriter::Write` saved `1.sav` (`1,285 B`) and `2.sav` (`20,796 B`) under `<user_dir>/Saves/40/`; after cold app restart, `SavegameReader::Read` reloaded straight back onto Animus Island in ~14 s.
  - **Alldocube iPlay 60 mini Turbo (Snapdragon 6 Gen 1, Adreno 710, Android 14, `1920×1200`, system Qualcomm Vulkan driver):**
    - **100% artifact-free end-to-end boot verified** (after fixing Adreno 710 `512.615.84` GMEM `LOAD_OP_LOAD` 256-px tile corruption by keeping the compatible depth-stencil attachment bound across the backbuffer composite→UI transition): Launcher, Bink intros (`41.5–43.5 fps` with AAudio), Animus Title Screen (`33.5–37.5 fps`), Main Menu, Story Mode save screen, Animus White Room, and 3D **Animus Island** (`19.0–27.6 fps` at `720p High`, **`25.7–30.9 fps`** steady-state at `720p Low`), plus Orbit savegame reload across cold restarts, virtual left stick, right-screen analog camera, and Pause menu.
    - **Vulkan driver check on Adreno 710:** system Qualcomm driver (`auto`) is smooth and stable; forcing Mesa Turnip (`AC_VK_DRIVER=turnip`) ran at half speed and hung during intro video — confirming `auto` (Turnip on Adreno 6xx only, system driver on Adreno 7xx/8xx and Mali).
- **Host & ARM64 cross-codegen verification:**
  - `ACRSP.exe` (`322/322` imports) + `binkw32.dll` (`77/77` exports), **`171,754 / 171,754`** functions lowered to `aarch64-linux-android` with **`0` errors** (`75.84 MiB` ARM64 code).
  - Clean-room APK verified: `0` lifted symbols (`llvm-nm`), 16 KiB ELF alignment (`0x4000`), APK v2 signature (`apksigner`).

| Title Screen (`Tab S8 Ultra`, `60 fps`) | Main Menu (`Tab S8 Ultra`) | Animus Island 3D (`Tab S8 Ultra`, `720p High`, `41–44 fps`) | Animus Island 3D (`iPlay 60`, `720p Low`, `26–31 fps`) |
| --- | --- | --- | --- |
| ![Title Screen](docs/images/title-tabs8.jpg) | ![Main Menu](docs/images/menu-tabs8.jpg) | ![Animus Island Tab S8 Ultra](docs/images/animus-island-tabs8.jpg) | ![Animus Island iPlay 60](docs/images/animus-island-low-iplay60.jpg) |

## Quick Start (Lazy JIT APK — No PC Build Needed)

1. Download and install `AssassinsCreedRevelations-Android-0.1.3-lazy.apk` from
   [GitHub Releases](https://github.com/zwaetschge/assassins-creed-revelations-android/releases/latest)
   on your ARM64 Android device (Android 10+, Vulkan 1.1+).
2. Open **AC Revelations → Import Game Data** and pick your legally owned **PC Steam Assassin's
   Creed: Revelations** folder or ZIP (~7.5 GB required files).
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

## Building from source (Docker — Linux, macOS & Windows/WSL2)

### Option A: Clean-Room Lazy JIT APK (Zero PC Game Files Needed)

```sh
./build.sh --lazy
```

Produces `out/AssassinsCreedRevelations-Android-<version>-lazy.apk` (~4 MB, `0` lifted symbols,
16-KiB aligned, v2+v3 signed) and `out/SHA256SUMS.txt` without needing any game files on the build
machine.

### Option B: Self-Build ARM64 AOT APK (With Automatic Lazy-JIT Fallback)

Precompiles `ACRSP.exe` + `binkw32.dll` from your own PC Steam copy (folder, ZIP archive, or
`ACRSP.exe`) into an ASLR-safe relocatable ARM64 AOT code bundle embedded in your personal APK
(seeded automatically into `jit-cache/` on first launch; any unharvested functions or `.CT` mods
fall back seamlessly to the embedded `acjit-v5` Lazy JIT). Do **not** share or redistribute AOT APKs:

```sh
./build.sh --aot "/path/to/Assassin's Creed Revelations"
# Shorthand (folder, ZIP, or ACRSP.exe):
./build.sh "/path/to/Assassin's Creed Revelations"
```

Produces `out/AssassinsCreedRevelations-Android-<version>-aot.apk` (16-KiB aligned, v2+v3 signed)
and `out/SHA256SUMS.txt`. Temporary `assets/aot/` files are removed automatically when the build
exits so the checkout remains 100% clean-room (`python3 tools/audit_clean_tree.py`).
