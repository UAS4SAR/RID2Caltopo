#!/usr/bin/env bash
# Build the shared-core xcframework. Run on a Mac with Xcode and the Rust iOS targets:
#   rustup target add aarch64-apple-ios aarch64-apple-ios-sim aarch64-apple-darwin
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
CORE="$ROOT/core"
OUT="$ROOT/apple/Build/R2CCore"
cd "$CORE"
rustup target add aarch64-apple-ios aarch64-apple-ios-sim aarch64-apple-darwin >/dev/null
export IPHONEOS_DEPLOYMENT_TARGET=17.0
cargo build -p r2c-ffi --release --target aarch64-apple-ios
cargo build -p r2c-ffi --release --target aarch64-apple-ios-sim
cargo build -p r2c-ffi --release --target aarch64-apple-darwin
# Nest the module map so it does not collide with MediaMTXMobile.xcframework,
# which also ships Headers/module.modulemap. Same layout as R2CMappingNative.
# Wipe prior staging so an incremental build cannot keep flat headers from an
# earlier layout and copy them into every xcframework slice.
rm -rf "$OUT/headers" "$OUT/R2CCoreNative.xcframework"
# Existing clones can keep stale header copies from an earlier flat layout.
# Delete only files that belong to r2c_ffiFFI. Other products also ship
# Products/*/include/module.modulemap.
if [[ -d "$ROOT/apple/.build" ]]; then
  while IFS= read -r -d '' header; do
    rm -f "$header"
  done < <(find "$ROOT/apple/.build" -path '*/Products/*/include/r2c_ffiFFI.h' -print0)
  while IFS= read -r -d '' nested; do
    rm -rf "$nested"
  done < <(find "$ROOT/apple/.build" -path '*/Products/*/include/r2c_ffiFFI' -type d -print0)
  while IFS= read -r -d '' modulemap; do
    if grep -q 'r2c_ffiFFI' "$modulemap"; then
      rm -f "$modulemap"
    fi
  done < <(find "$ROOT/apple/.build" -path '*/Products/*/include/module.modulemap' -print0)
fi
mkdir -p "$OUT/headers/r2c_ffiFFI" "$OUT/device" "$OUT/sim" "$OUT/macos"
# Headers come from the last generate-bindings run.
if [[ -f "$ROOT/apple/Sources/R2CCoreFFI/include/r2c_ffiFFI.h" ]]; then
  cp "$ROOT/apple/Sources/R2CCoreFFI/include/r2c_ffiFFI.h" "$OUT/headers/r2c_ffiFFI/"
  cp "$ROOT/apple/Sources/R2CCoreFFI/include/module.modulemap" "$OUT/headers/r2c_ffiFFI/"
fi
libtool -static -o "$OUT/device/libr2c_ffi.a" "$CORE/target/aarch64-apple-ios/release/libr2c_ffi.a"
libtool -static -o "$OUT/sim/libr2c_ffi.a" "$CORE/target/aarch64-apple-ios-sim/release/libr2c_ffi.a"
libtool -static -o "$OUT/macos/libr2c_ffi.a" "$CORE/target/aarch64-apple-darwin/release/libr2c_ffi.a"
xcodebuild -create-xcframework \
  -library "$OUT/device/libr2c_ffi.a" -headers "$OUT/headers" \
  -library "$OUT/sim/libr2c_ffi.a" -headers "$OUT/headers" \
  -library "$OUT/macos/libr2c_ffi.a" -headers "$OUT/headers" \
  -output "$OUT/R2CCoreNative.xcframework"
echo "Wrote $OUT/R2CCoreNative.xcframework"
