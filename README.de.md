# Assassin's Creed: Revelations (PC) – Android-Port

Die PC-Version von **Assassin's Creed: Revelations** (Steam, AppID 201870) als native Android-App
(arm64), offline spielbar mit lokalen Spielständen.

- **Clean-Room Lazy-JIT-Edition (Direkte APK, kein PC-Build nötig):** Die Clean-Room-APK enthält
  **keinen** urheberrechtlich geschützten Spielcode und keine Assets (`0` geliftete Symbole) und
  bringt MIT-lizenzierten Mesa Turnip für Adreno-6xx-GPUs mit. Importiere deinen legal erworbenen
  **PC-Steam-Ordner von Assassin's Creed: Revelations** (oder als ZIP) im Launcher; der integrierte
  Rust-`iced-x86` + Cranelift-ARM64-JIT (`acjit-v5`) kompiliert benötigte x86-Funktionen aus
  `ACRSP.exe` und `binkw32.dll` direkt auf dem Gerät in einen persistenten, ASLR-sicheren Cache.

Eine eigene Win32-Laufzeit ersetzt kernel32/user32/advapi32/shell32/Winsock/DirectInput/XInput/DirectSound,
Clean-Room-Offline-Clients ersetzen Ubisoft Uplay (`upc_r1_loader.dll`) und Orbit
(`ubiorbitapi_r2_loader.dll`, lokale Spielstände unter `<user_dir>/Saves/`), Direct3D 9 läuft über
DXVK-Native 1.9.2b auf Vulkan (inkl. `SCALED`-Vertex-Emulation für Qualcomm-Adreno-7xx+-Treiber)
und Audio über AAudio. Kein Emulator, kein Wine, kein Box64.
*Assassin's Creed* ist eine Marke von Ubisoft; dieses Projekt steht in keiner Verbindung zu Ubisoft
oder Valve.

*English version: [README.md](README.md)*

## Status (v0.1.1-lazy)

- **Geräte-verifiziert auf echter Android-Hardware — Alldocube iPlay 60 mini Turbo (Snapdragon 6 Gen 1, Adreno 710, Android 14, Qualcomm-System-Vulkan-Treiber):**
  - **Kompletter spielbarer End-to-End-Start verifiziert:** lokalisierter Launcher (`ACR RECOMP`), Bink-Intros (`ubi_logo.bik`, `warning_disclaimer.bik`, `enddemo.bik`, `Previously_On.bik` mit **`41,5–43,5 fps`** inkl. DirectSound-8 → AAudio-Audio), Animus-Titelbildschirm (`PRESS ENTER`, **`33,5–37,5 fps`**), Hauptmenü (`STORY MODE`), Animus White Room (`DataPC_WhiteRoom.forge`) und spielbare 3D-**Animus-Insel** (`DataPC_ACFE_PenroseIsland.forge`) mit Desmond Miles, Schatten, Wasserreflexionen und Nebel.
  - **Gemessene Performance auf iPlay 60 mini Turbo (`1152×720`, Adreno 710 System-Vulkan-Treiber):**
    - `720p Hoch`: **`19,0–27,6 fps`** auf der Animus-Insel (bis `31,0 fps` beim Laden), **`33,5–37,5 fps`** Titel/Menüs, **`41,5–43,5 fps`** Bink-Videos.
    - `720p Niedrig`: **`25,7–30,9 fps`** stabil auf der Animus-Insel, **`35,5–37,1 fps`** Titelbildschirm.
  - **Offline-Orbit-Spielstände live verifiziert:** `SavegameWriter::Write` speichert `1.sav` (`1.285 B`) und `2.sav` (`20.789 B`) unter `<user_dir>/Saves/40/`; nach App-Kaltstart lädt `SavegameReader::Read` `Desmond · ANIMUS ISLAND` direkt wieder ein.
  - **Touch-Steuerung & Pausenmenü live verifiziert:** virtueller linker Stick (`W/A/S/D`), analoge Kamera rechts (`nativeMouseRel`), `CONFIRM` (`ENTER`) und `PAUSE` (`ESC`, Pausenmenü).
  - **Vulkan-Treiber auf Adreno 710:** Qualcomm-Systemtreiber (`auto`) läuft stabil; erzwungener Mesa Turnip (`AC_VK_DRIVER=turnip`) lief mit halber Framerate und hing im Intro-Video — bestätigt `auto` (Turnip nur auf Adreno 6xx, Systemtreiber auf Adreno 7xx/8xx und Mali).
  - **Bekanntes kleines Grafikproblem (Adreno 710 Systemtreiber):** Hinter halbtransparenten Scaleform-/Animus-UI-Flächen in Titel/Menü/HUD-Benachrichtigungen können kleine gekachelte Streifen auftreten; 3D-Gameplay und Pausenmenü sind artefaktfrei.
- **Host- & ARM64-Cross-Codegen-Verifikation:**
  - `ACRSP.exe` (`322/322` Importe) + `binkw32.dll` (`77/77` Exporte), **`171.754 / 171.754`** Funktionen fehlerfrei auf `aarch64-linux-android` kompiliert (**`0` Fehler**, `75,84 MiB` ARM64-Code).
  - Clean-Room-APK verifiziert: `0` geliftete Symbole (`llvm-nm`), 16-KiB-ELF-Alignment (`0x4000`), APK-v2-Signatur (`apksigner`).

| Launcher (`iPlay 60 mini Turbo`) | Animus-Insel 3D (`720p Hoch`) | Animus-Insel 3D (`720p Niedrig`) | Pausenmenü |
| --- | --- | --- | --- |
| ![Launcher](docs/images/launcher-iplay60.jpg) | ![Animus-Insel 720p Hoch](docs/images/animus-island-iplay60.jpg) | ![Animus-Insel 720p Niedrig](docs/images/animus-island-low-iplay60.jpg) | ![Pausenmenü](docs/images/pause-menu-iplay60.jpg) |

## Schnellstart (Lazy-JIT-APK)

1. `AssassinsCreedRevelations-Android-0.1.1-lazy.apk` auf einem ARM64-Android-Gerät installieren
   (Android 10+, Vulkan 1.1+).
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

## Selbst bauen

```sh
./build.sh --lazy
```

Erzeugt `out/AssassinsCreedRevelations-Android-0.1.1-lazy.apk` und `out/SHA256SUMS.txt` komplett
ohne Spieldateien auf dem Build-Rechner.
