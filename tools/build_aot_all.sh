#!/bin/sh
# Self-Build ARM64 AOT + Lazy-JIT-Fallback Android APK for Assassin's Creed: Revelations (PC Steam).
#   tools/build_aot_all.sh <game folder | ZIP | ACRSP.exe> [--limit N]
# Normally run through `./build.sh --aot "/path/to/Assassin's Creed Revelations"` (Docker).
# Compiles ACRSP.exe + binkw32.dll into an ASLR-safe relocatable ARM64 AOT code bundle
# (`assets/aot/acjit-v5-aarch64-aot-<sha16>.bin`) embedded inside your personal APK, with
# automatic on-device Cranelift Lazy-JIT fallback for any unharvested functions or `.CT` mods.
# Never redistribute AOT APKs built from your own game copy; temporary assets/aot/ is cleaned on exit.
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd); cd "$ROOT"
SRC=${1:?usage: tools/build_aot_all.sh <game folder | ZIP | ACRSP.exe> [--limit N]}
shift
EXTRA_AOT_ARGS="$*"

PY=${PY:-python3}
SDK=${ANDROID_SDK:-/sdk}
NDK=${ANDROID_NDK:-$SDK/ndk/27.3.13750724}
CMAKE=${CMAKE:-$SDK/cmake/3.31.6/bin/cmake}
NINJA=${NINJA:-$SDK/cmake/3.31.6/bin/ninja}
JOBS=${JOBS:-$(nproc)}
step() { echo; echo "=== $(date +%H:%M:%S) $*"; }

AOT_ASSETS="$ROOT/android/app/src/main/assets/aot"
STAGE="$ROOT/work/aot-stage"
cleanup() { rm -rf "$AOT_ASSETS" "$STAGE"; }
trap cleanup EXIT
rm -rf "$AOT_ASSETS" "$STAGE"
mkdir -p work out "$STAGE" "$AOT_ASSETS"

step "1/6 clean-tree audit, game binary verification & third-party sources"
$PY tools/audit_clean_tree.py
$PY - "$SRC" "$STAGE" <<'PYEOF'
import hashlib, os, shutil, sys, zipfile
src, stage = sys.argv[1], sys.argv[2]
need = {"acrsp.exe": "ACRSP.exe", "binkw32.dll": "binkw32.dll"}
want = {}
for line in open("port/ref-hashes.sha256"):
    parts = line.split()
    if len(parts) >= 2:
        want[os.path.basename(parts[1])] = parts[0]

found = {}
if os.path.isdir(src):
    for root, _, files in os.walk(src):
        if os.path.relpath(root, src).count(os.sep) > 2:
            continue
        for f in files:
            low = f.lower()
            if low in need and need[low] not in found:
                found[need[low]] = os.path.join(root, f)
    for name, p in found.items():
        shutil.copyfile(p, os.path.join(stage, name))
elif os.path.isfile(src) and zipfile.is_zipfile(src):
    with zipfile.ZipFile(src) as z:
        for m in z.infolist():
            b = os.path.basename(m.filename.replace("\\", "/")).lower()
            if b in need and need[b] not in found:
                found[need[b]] = m.filename
                with z.open(m) as i, open(os.path.join(stage, need[b]), "wb") as o:
                    shutil.copyfileobj(i, o)
elif os.path.isfile(src) and os.path.basename(src).lower() == "acrsp.exe":
    found["ACRSP.exe"] = src
    shutil.copyfile(src, os.path.join(stage, "ACRSP.exe"))
    sib = os.path.join(os.path.dirname(src), "binkw32.dll")
    if os.path.isfile(sib):
        found["binkw32.dll"] = sib
        shutil.copyfile(sib, os.path.join(stage, "binkw32.dll"))
else:
    sys.exit(f"{src}: expected a game folder, ZIP archive, or ACRSP.exe")

if "ACRSP.exe" not in found:
    sys.exit("ACRSP.exe not found in " + src)

force = os.environ.get("FORCE", "") != ""
for name in ("ACRSP.exe", "binkw32.dll"):
    p = os.path.join(stage, name)
    if not os.path.isfile(p):
        continue
    h = hashlib.sha256(open(p, "rb").read()).hexdigest()
    exp = want.get(name)
    if exp and h != exp:
        print(f"WARNING: {name} SHA-256={h} (expected PC Steam {exp})")
        if not force:
            sys.exit("Set FORCE=1 to compile an unrecognized build anyway.")
    else:
        print(f"  {name}: ok ({h[:16]}...)")
PYEOF
sh tools/fetch_deps.sh

step "2/6 DXVK (Direct3D 9 -> Vulkan) for Android"
git config --global --add safe.directory '*' 2>/dev/null || true
$PY gfx/dxvk9/prepare.py third_party/dxvk-native work/dxvk9-source
$PY gfx/dxvk9/shaders.py work/dxvk9-source

step "3/6 Rust Cranelift ARM64 JIT library (libacjit.a) & host AOT cross-compiler"
export CARGO_HOME="${CARGO_HOME:-$ROOT/work/cargo}"
export CARGO_TARGET_DIR="$ROOT/work/jit-target"
export CC_aarch64_linux_android="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android29-clang"
export AR_aarch64_linux_android="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CC_aarch64_linux_android"
(cd "$ROOT/jit" && cargo build --release --target aarch64-linux-android --lib)
(cd "$ROOT/jit" && cargo build --release --bin aot_compile)
JIT_LIB="$CARGO_TARGET_DIR/aarch64-linux-android/release/libacjit.a"
AOT_BIN="$CARGO_TARGET_DIR/release/aot_compile"

step "4/6 Precompiling ACRSP.exe + binkw32.dll -> aarch64-linux-android AOT bundle ($JOBS threads)"
# shellcheck disable=SC2086
"$AOT_BIN" "$STAGE" "$AOT_ASSETS" --eh-file "$ROOT/config/eh_wrap.txt" --jobs "$JOBS" $EXTRA_AOT_ARGS
ls -lh "$AOT_ASSETS"

step "5/6 compiling libacrrecomp.so (arm64-v8a, Lazy-JIT fallback enabled)"
BD="$ROOT/work/build-android-lazy"
$CMAKE -S "$ROOT/android/native" -B "$BD" -G Ninja \
  -DCMAKE_MAKE_PROGRAM="$NINJA" \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-29 \
  -DANDROID_STL=c++_static \
  -DCMAKE_BUILD_TYPE=Release \
  -DAC_LAZY_JIT=ON \
  -DAC_JIT_LIB="$JIT_LIB"
"$NINJA" -C "$BD" -j"$JOBS" acrrecomp
mkdir -p "$ROOT/android/app/src/main/jniLibs/arm64-v8a"
"$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded \
  -o "$ROOT/android/app/src/main/jniLibs/arm64-v8a/libacrrecomp.so" "$BD/libacrrecomp.so"
if [ -d "$BD/adrenotools" ]; then
  "$NINJA" -C "$BD" -j"$JOBS" main_hook file_redirect_hook gsl_alloc_hook hook_impl
  for h in libmain_hook.so libfile_redirect_hook.so libgsl_alloc_hook.so libhook_impl.so; do
    SRC_H=$(find "$BD/adrenotools" -name "$h" | head -n1)
    [ -n "$SRC_H" ] && "$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded \
      -o "$ROOT/android/app/src/main/jniLibs/arm64-v8a/$h" "$SRC_H"
  done
fi
if [ -f "$ROOT/third_party/turnip/libvulkan_turnip.so" ]; then
  cp "$ROOT/third_party/turnip/libvulkan_turnip.so" \
    "$ROOT/android/app/src/main/jniLibs/arm64-v8a/libvulkan_turnip.so"
fi

step "6/6 packaging 16-KiB aligned, v2+v3 signed ARM64 AOT APK"
echo "sdk.dir=$SDK" > android/local.properties
export GRADLE_USER_HOME="$ROOT/work/gradle" ANDROID_USER_HOME="$ROOT/work/android-user"
mkdir -p "$GRADLE_USER_HOME" "$ANDROID_USER_HOME"
rm -rf android/app/build/outputs/apk android/app/build/intermediates/apk android/app/build/intermediates/incremental/packageDebug
(cd android && sh ./gradlew --no-daemon -q assembleDebug)
VER=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' android/app/build.gradle.kts)
APK="out/AssassinsCreedRevelations-Android-$VER-aot.apk"
BUILD_TOOLS="$SDK/build-tools/35.0.0"
RAW_APK="android/app/build/outputs/apk/debug/app-debug.apk"
ALIGNED_APK="work/aligned-$VER-aot.apk"
"$BUILD_TOOLS/zipalign" -f -P 16 4 "$RAW_APK" "$ALIGNED_APK"
"$BUILD_TOOLS/apksigner" sign \
  --ks "$ANDROID_USER_HOME/debug.keystore" \
  --ks-pass pass:android \
  --ks-key-alias androiddebugkey \
  --key-pass pass:android \
  --v2-signing-enabled true \
  --v3-signing-enabled true \
  --v4-signing-enabled false \
  --out "$APK" "$ALIGNED_APK"
rm -f "$ALIGNED_APK" "$APK.idsig"
"$BUILD_TOOLS/zipalign" -c -P 16 4 "$APK"
"$BUILD_TOOLS/apksigner" verify --verbose "$APK" | grep -E "Verifies|Verified using"
(cd out && sha256sum "$(basename "$APK")" > SHA256SUMS.txt)
step "done: $APK (personal ARM64 AOT + Lazy-JIT fallback; do not redistribute)"
ls -lh "$APK" out/SHA256SUMS.txt
cat out/SHA256SUMS.txt
