#!/bin/sh
# Builds the Android APK in Docker (Dual-Mode: Clean-Room Lazy JIT + Self-Build ARM64 AOT):
#   ./build.sh --lazy                                             (Clean-Room Lazy JIT APK, zero game files needed)
#   ./build.sh --aot "/path/to/Assassin's Creed Revelations"      (Self-Build ARM64 AOT APK + Lazy-JIT fallback)
#   ./build.sh "/path/to/Assassin's Creed Revelations"            (Shorthand for --aot; folder, ZIP, or ACRSP.exe)
# Result:
#   out/AssassinsCreedRevelations-Android-<version>-lazy.apk
#   out/AssassinsCreedRevelations-Android-<version>-aot.apk
set -e
cd "$(dirname "$0")"

MODE="lazy"
GAME=""
EXTRA_AOT_ARGS=""
if [ $# -eq 0 ]; then
  echo "usage: ./build.sh --lazy | [--aot] <game folder, ZIP, or ACRSP.exe> [--limit N]" >&2
  exit 2
fi
while [ $# -gt 0 ]; do
  case "$1" in
    --lazy)
      MODE="lazy"; shift ;;
    --aot)
      MODE="aot"; GAME=${2:?--aot requires a path to your game folder, ZIP, or ACRSP.exe}; shift 2 ;;
    --limit)
      EXTRA_AOT_ARGS="$EXTRA_AOT_ARGS --limit ${2:?--limit requires a number}"; shift 2 ;;
    -h|--help)
      echo "usage: ./build.sh --lazy | [--aot] <game folder, ZIP, or ACRSP.exe> [--limit N]"
      exit 0 ;;
    *)
      if [ -z "$GAME" ]; then
        MODE="aot"; GAME="$1"; shift
      else
        echo "unknown argument: $1" >&2; exit 2
      fi ;;
  esac
done

IMAGE=${ACR_BUILD_IMAGE:-acr-build}
# The Android SDK/NDK tools only exist for x86-64 Linux; on ARM hosts (Apple Silicon) Docker emulates it.
if ! docker image inspect "$IMAGE" >/dev/null 2>&1; then
  docker build --platform linux/amd64 -t "$IMAGE" build
fi
mkdir -p work/home

if [ "$MODE" = "lazy" ]; then
  docker run --rm --platform linux/amd64 -u "$(id -u):$(id -g)" -e HOME=/w/work/home \
    ${JOBS:+-e JOBS=$JOBS} \
    -v "$PWD:/w" "$IMAGE" sh /w/tools/build_lazy_all.sh
  exit 0
fi

[ -e "$GAME" ] || { echo "$GAME does not exist" >&2; exit 2; }
GAME_ABS=$(cd "$(dirname "$GAME")" && pwd)/$(basename "$GAME")
# shellcheck disable=SC2086
docker run --rm --platform linux/amd64 -u "$(id -u):$(id -g)" -e HOME=/w/work/home \
  ${JOBS:+-e JOBS=$JOBS} ${FORCE:+-e FORCE=$FORCE} \
  -v "$PWD:/w" -v "$GAME_ABS:/game:ro" "$IMAGE" sh /w/tools/build_aot_all.sh /game $EXTRA_AOT_ARGS
