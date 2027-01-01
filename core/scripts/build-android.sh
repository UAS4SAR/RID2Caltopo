#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
CORE="$ROOT/core"
OUT="${1:-$ROOT/app/src/main/jniLibs}"
API="${ANDROID_PLATFORM:-29}"
cd "$CORE"
if ! command -v cargo-ndk >/dev/null; then
  echo "cargo-ndk is required: cargo install cargo-ndk --locked" >&2
  exit 1
fi
mkdir -p "$OUT"
cargo ndk -t arm64-v8a -P "$API" -o "$OUT" build -p r2c-ffi --release
echo "Wrote Android libr2c_ffi.so under $OUT"
