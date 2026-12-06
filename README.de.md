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

## Status (v0.1.0-lazy)

- **Host-verifiziert (Linux x86-64 Lazy JIT + DXVK-Native + Vulkan/lavapipe):**
  - Lädt `ACRSP.exe` (unverschlüsselte PE32, `322/322` Importe gebunden, `0` fehlend) und
    `binkw32.dll` (`77/77` Exporte gebunden, `0` fehlend).
  - Offline-`OrbitClient` (`StartLauncher`, `GetLoginDetails`, `GetSavegameList`) + `UPLAY`
    (`UPLAY_Start`, `UPLAY_PRODUCT_GetProductList`, `UPLAY_GetOverlappedOperationResult`) verifiziert.
  - Direct3D-9-Device (`1280×720`), DirectSound-8-Mixer (48 kHz), `binkw32.dll`-Introvideos
    (`ubi_logo.bik`, `warning_disclaimer.bik`, `enddemo.bik`, bis `43,1 fps` unter Software-Lavapipe)
    und Übergang in `DataPC_TitleScreen.forge` / `DataPC_WhiteRoom.forge` verifiziert.
- **ARM64-Cross-Codegen-Sweep:** **`171.754 / 171.754`** Funktionen (`ACRSP.exe` + `binkw32.dll`)
  fehlerfrei auf `aarch64-linux-android` kompiliert (**`0` Fehler**, `75,84 MiB` ARM64-Code).
- **Android-APK (`v0.1.0-lazy`):** Gebaut, `0` geliftete Symbole (`llvm-nm`), 16-KiB-ELF-Alignment
  (`0x4000`) und APK-v2-Signatur (`apksigner`) verifiziert. **Test auf physischer Android-Hardware
  steht noch aus.**

## Schnellstart (Lazy-JIT-APK)

1. `AssassinsCreedRevelations-Android-0.1.0-lazy.apk` auf einem ARM64-Android-Gerät installieren
   (Android 10+, Vulkan 1.1+).
2. **AC Revelations → Spieldaten importieren** öffnen und den legal erworbenen PC-Steam-Ordner von
   *Assassin's Creed: Revelations* (oder eine ZIP-Datei davon, ca. 3,8 GB) auswählen.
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

Erzeugt `out/AssassinsCreedRevelations-Android-0.1.0-lazy.apk` und `out/SHA256SUMS.txt` komplett
ohne Spieldateien auf dem Build-Rechner.
