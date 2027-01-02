#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
CORE="$ROOT/core"
cd "$CORE"
cargo build -p r2c-ffi --release
LIB=""
for candidate in \
  "$CORE/target/release/libr2c_ffi.so" \
  "$CORE/target/release/libr2c_ffi.dylib" \
  "$CORE/target/release/r2c_ffi.dll"; do
  if [[ -f "$candidate" ]]; then LIB="$candidate"; break; fi
done
if [[ -z "$LIB" ]]; then
  echo "libr2c_ffi not found after cargo build" >&2
  exit 1
fi
mkdir -p "$ROOT/app/src/main/java" "$ROOT/apple/Sources/R2CCoreFFI" "$ROOT/apple/Sources/R2CCoreFFI/include"
cargo run -p r2c-ffi --bin uniffi-bindgen -- generate --library "$LIB" --language kotlin --out-dir "$ROOT/app/src/main/java"
cargo run -p r2c-ffi --bin uniffi-bindgen -- generate --library "$LIB" --language swift --out-dir "$ROOT/apple/Sources/R2CCoreFFI"
# UniFFI writes the Swift file and a modulemap/header next to it.
if [[ -f "$ROOT/apple/Sources/R2CCoreFFI/r2c_ffiFFI.modulemap" ]]; then
  mv "$ROOT/apple/Sources/R2CCoreFFI/r2c_ffiFFI.modulemap" "$ROOT/apple/Sources/R2CCoreFFI/include/module.modulemap"
fi
if [[ -f "$ROOT/apple/Sources/R2CCoreFFI/r2c_ffiFFI.h" ]]; then
  mv "$ROOT/apple/Sources/R2CCoreFFI/r2c_ffiFFI.h" "$ROOT/apple/Sources/R2CCoreFFI/include/r2c_ffiFFI.h"
fi
echo "Generated Kotlin and Swift bindings."
