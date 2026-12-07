# Assassin's Creed: Revelations (PC) – Android-Port

Die PC-Version von **Assassin's Creed: Revelations** (Steam, AppID 201870) als native Android-App
(arm64), offline spielbar mit lokalen Spielständen.

- **Clean-Room Lazy-JIT-Edition (Direkte APK, kein PC-Build nötig):** Die Clean-Room-APK enthält
  **keinen** urheberrechtlich geschützten Spielcode und keine Assets (`0` geliftete Symbole) und
  bringt MIT-lizenzierten Mesa Turnip für Adreno-6xx-GPUs mit. Importiere deinen legal erworbenen
  **PC-Steam-Ordner von Assassin's Creed: Revelations** (oder als ZIP) im Launcher; der integrierte
  Rust-`iced-x86` + Cranelift-ARM64-JIT (`acjit-v5`) kompiliert benötigte x86-Funktionen aus
  `ACRSP.exe` und `binkw32.dll` direkt auf dem Gerät in einen persistenten, ASLR-sicheren Cache.
- **Self-Build-ARM64-AOT-Edition (`--aot`, mit automatischem Lazy-JIT-Fallback):** Reproduzierbarer
  Single-Command-Docker-Build (Linux, macOS & Windows/WSL2), der `ACRSP.exe` und `binkw32.dll` aus
  deiner eigenen PC-Kopie direkt auf dem PC in ein ASLR-sicheres ARM64-AOT-Bundle vorkompiliert und
  in deine persönliche APK einbettet — kein Erststart-JIT-Warmup nötig; nicht vorerfasste Funktionen
  und `.CT`-Mod-Caves fallen automatisch auf den eingebetteten Lazy JIT zurück. **AOT-APKs niemals
  weitergeben.**

Eine eigene Win32-Laufzeit ersetzt kernel32/user32/advapi32/shell32/Winsock/DirectInput/XInput/DirectSound,
Clean-Room-Offline-Clients ersetzen Ubisoft Uplay (`upc_r1_loader.dll`) und Orbit
(`ubiorbitapi_r2_loader.dll`, lokale Spielstände unter `<user_dir>/Saves/`), Direct3D 9 läuft über
DXVK-Native 1.9.2b auf Vulkan (inkl. `SCALED`-Vertex-Emulation für Qualcomm-Adreno-7xx+-Treiber)
und Audio über AAudio. Kein Emulator, kein Wine, kein Box64.
*Assassin's Creed* ist eine Marke von Ubisoft; dieses Projekt steht in keiner Verbindung zu Ubisoft
oder Valve.

*English version: [README.md](README.md)*

## Status (v0.1.3-lazy)

- **Geräte-verifiziert auf echter Android-Hardware (2 Geräte, 100 % artefaktfrei in UI & 3D, Steuerung live verifiziert, Clean-Room Lazy-JIT-APK `v0.1.3-lazy`):**
  - **Samsung Galaxy Tab S8 Ultra (`SM-X900`, Snapdragon 8 Gen 1, Adreno 730, Android 16, `2960×1848`, Qualcomm-System-Vulkan-Treiber):**
    - **Komplett artefaktfreie Darstellung** über Launcher (`ACR RECOMP`), Bink-Intros (`30,0 fps` am 30-fps-Cap, 5 DirectSound → AAudio-Kanäle), Animus-Titelbildschirm (`PRESS ENTER`), Hauptmenü (`STORY MODE`), `ENTER NAME`-Dialog, Animus White Room und 3D-**Animus-Insel** (`DataPC_ACFE_PenroseIsland.forge`).
    - **Gemessene Performance (`1154×720`, Grafik Hoch, `TM_MAX_FPS=60`):** **`59,3–61,7 fps`** Titel/Menüs, **`46,2–49,1 fps`** Animus White Room, **`40,8–43,5 fps`** stabil auf der 3D-Animus-Insel (`Present 1,2–1,4 ms`); fest **`30,0–30,1 fps`** am Standard-30-fps-Cap.
    - **Offline-Orbit-Spielstände live verifiziert:** `SavegameWriter::Write` speichert `1.sav` (`1.285 B`) und `2.sav` (`20.796 B`) unter `<user_dir>/Saves/40/`; nach Kaltstart lädt `SavegameReader::Read` in ~14 s direkt zurück auf die Animus-Insel.
  - **Alldocube iPlay 60 mini Turbo (Snapdragon 6 Gen 1, Adreno 710, Android 14, `1920×1200`, Qualcomm-System-Vulkan-Treiber):**
    - **100 % artefaktfreier End-to-End-Start verifiziert** (Adreno-710-`512.615.84`-GMEM-`LOAD_OP_LOAD`-Kachelbug über einen zusammenhängenden Backbuffer-Renderpass ohne unnötigen Depth-Split behoben): Launcher, Bink-Intros (`41,5–43,5 fps` mit AAudio), Titelbildschirm (`33,5–37,5 fps`), Hauptmenü, Story-Mode-Auswahl, White Room und 3D-**Animus-Insel** (`19,0–27,6 fps` bei `720p Hoch`, **`25,7–30,9 fps`** stabil bei `720p Niedrig`), inkl. Orbit-Savegame-Reload über Kaltstart, virtuellem Stick, analoger Kamera und Pausenmenü.
    - **Vulkan-Treiber auf Adreno 710:** Qualcomm-Systemtreiber (`auto`) läuft stabil; erzwungener Mesa Turnip (`AC_VK_DRIVER=turnip`) lief mit halber Framerate und hing im Intro-Video — bestätigt `auto` (Turnip nur auf Adreno 6xx, Systemtreiber auf Adreno 7xx/8xx und Mali).
- **Host- & ARM64-Cross-Codegen-Verifikation:**
  - `ACRSP.exe` (`322/322` Importe) + `binkw32.dll` (`77/77` Exporte), **`171.754 / 171.754`** Funktionen fehlerfrei auf `aarch64-linux-android` kompiliert (**`0` Fehler**, `75,84 MiB` ARM64-Code).
  - Clean-Room-APK verifiziert: `0` geliftete Symbole (`llvm-nm`), 16-KiB-ELF-Alignment (`0x4000`), APK-v2-Signatur (`apksigner`).

| Titelbildschirm (`Tab S8 Ultra`, `60 fps`) | Hauptmenü (`Tab S8 Ultra`) | Animus-Insel 3D (`Tab S8 Ultra`, `720p Hoch`, `41–44 fps`) | Animus-Insel 3D (`iPlay 60`, `720p Niedrig`, `26–31 fps`) |
| --- | --- | --- | --- |
| ![Titelbildschirm](docs/images/title-tabs8.jpg) | ![Hauptmenü](docs/images/menu-tabs8.jpg) | ![Animus-Insel Tab S8 Ultra](docs/images/animus-island-tabs8.jpg) | ![Animus-Insel iPlay 60](docs/images/animus-island-low-iplay60.jpg) |

## Schnellstart (Lazy-JIT-APK)

1. `AssassinsCreedRevelations-Android-0.1.3-lazy.apk` aus den
   [GitHub Releases](https://github.com/zwaetschge/assassins-creed-revelations-android/releases/latest)
   herunterladen und auf einem ARM64-Android-Gerät installieren (Android 10+, Vulkan 1.1+).
2. **AC Revelations → Spieldaten importieren** öffnen und den legal erworbenen PC-Steam-Ordner von
   *Assassin's Creed: Revelations* (oder eine ZIP-Datei davon, ca. 7,5 GB) auswählen.
3. Empfohlen: unter **Einstellungen → Auflösung** **`720p (Ausgewogen)`** wählen.
4. **SPIELEN** tippen (beim ersten Start wird der JIT-Cache aufgebaut; ab dem zweiten Start lädt das
   Spiel direkt aus dem Cache).

## Voraussetzungen

- Eigene PC-Steam-Kopie von **Assassin's Creed: Revelations** passend zu
  [`port/ref-hashes.sha256`](port/ref-hashes.sha256):
  - `ACRSP.exe`: `b023538656cfac9add28979b3f1065f089aafc045f8ff02b999100ef1b8d93b8`
  - `binkw32.dll`: `845f1ea36a75122fb8e10e508418893c091e2a632a4063d9ad22fc4628e12bf0`

## Selbst bauen (Docker — Linux, macOS & Windows/WSL2)

### Option A: Clean-Room-Lazy-JIT-APK (ohne PC-Spieldaten)

```sh
./build.sh --lazy
```

Erzeugt `out/AssassinsCreedRevelations-Android-<version>-lazy.apk` (~4 MB, `0` geliftete Symbole,
16-KiB-ausgerichtet, v2+v3-signiert) und `out/SHA256SUMS.txt` komplett ohne Spieldateien auf dem
Build-Rechner.

### Option B: Self-Build-ARM64-AOT-APK (mit automatischem Lazy-JIT-Fallback)

Kompiliert `ACRSP.exe` + `binkw32.dll` aus deiner eigenen PC-Steam-Kopie (Ordner, ZIP-Archiv oder
`ACRSP.exe`) vorab in ein ASLR-sicheres ARM64-AOT-Bundle innerhalb deiner persönlichen APK (beim
Start automatisch nach `jit-cache/` entpackt; unentdeckte Ziele oder `.CT`-Mods nutzen nahtlos den
eingebetteten `acjit-v5`-Lazy-JIT). **AOT-APKs niemals weitergeben:**

```sh
./build.sh --aot "/pfad/zu/Assassin's Creed Revelations"
# Kurzform (Ordner, ZIP oder ACRSP.exe):
./build.sh "/pfad/zu/Assassin's Creed Revelations"
```

Erzeugt `out/AssassinsCreedRevelations-Android-<version>-aot.apk` (16-KiB-ausgerichtet,
v2+v3-signiert) und `out/SHA256SUMS.txt`. Temporäre `assets/aot/`-Dateien werden bei Build-Ende
automatisch gelöscht, sodass der Checkout 100 % Clean-Room bleibt (`python3 tools/audit_clean_tree.py`).
