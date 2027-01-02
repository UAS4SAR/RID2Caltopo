#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
CORE="$ROOT/core"
OUT="${1:-$ROOT/app/src/main/jniLibs}"
API="${ANDROID_PLATFORM:-29}"

sdk_dir() {
  if [[ -n "${ANDROID_HOME:-}" ]]; then
    printf '%s\n' "$ANDROID_HOME"
    return
  fi
  if [[ -n "${ANDROID_SDK_ROOT:-}" ]]; then
    printf '%s\n' "$ANDROID_SDK_ROOT"
    return
  fi
  if [[ -f "$ROOT/local.properties" ]]; then
    local line
    line="$(grep -E '^sdk\.dir=' "$ROOT/local.properties" | tail -n 1 || true)"
    if [[ -n "$line" ]]; then
      printf '%s\n' "${line#sdk.dir=}"
    fi
  fi
}

newest_ndk() {
  local sdk="$1"
  local ndk_root="$sdk/ndk"
  if [[ ! -d "$ndk_root" ]]; then
    return 1
  fi
  local newest=""
  local candidate
  for candidate in "$ndk_root"/*; do
    [[ -d "$candidate" ]] || continue
    if [[ -z "$newest" || "$(basename "$candidate")" > "$(basename "$newest")" ]]; then
      newest="$candidate"
    fi
  done
  [[ -n "$newest" ]] || return 1
  printf '%s\n' "$newest"
}

# Gradle on the Mac passed ANDROID_NDK_HOME as an empty string. Treat blank as unset
# and fall back to the SDK ndk directory from the environment or local.properties.
if [[ -z "${ANDROID_NDK_HOME:-}" ]]; then
  if [[ -n "${ANDROID_NDK_ROOT:-}" ]]; then
    export ANDROID_NDK_HOME="$ANDROID_NDK_ROOT"
  else
    SDK="$(sdk_dir)"
    if [[ -n "$SDK" ]] && NDK="$(newest_ndk "$SDK")"; then
      export ANDROID_NDK_HOME="$NDK"
      echo "ANDROID_NDK_HOME unset; using $ANDROID_NDK_HOME"
    fi
  fi
fi

cd "$CORE"
if ! command -v cargo-ndk >/dev/null; then
  echo "cargo-ndk is required: cargo install cargo-ndk --locked" >&2
  exit 1
fi
mkdir -p "$OUT"
cargo ndk -t arm64-v8a -P "$API" -o "$OUT" build -p r2c-ffi --release
echo "Wrote Android libr2c_ffi.so under $OUT"
