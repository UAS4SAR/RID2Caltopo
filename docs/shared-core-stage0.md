# Shared-core Stage 0

Stage 0 adds the Rust workspace, UniFFI bindings, per-module flags (all off), and the replay harness. Shipping UI and BTRX behavior stay on the existing Kotlin/Swift path.

## Linux / this box

```
core/scripts/host-check.sh
python3 tools/core_replay/run.py --bbv1 test-fixtures/btrx/nov20-backdeck.bbv1
./gradlew :app:compileDebugKotlin :app:testDebugUnitTest --tests 'org.ncssar.rid2caltopo.btrx.*' --tests 'org.ncssar.rid2caltopo.core.*'
```

`swift test` cannot run on Linux because `R2CCore` imports `os`.

## Mac: Apple build and tests

```
# once
rustup toolchain install stable
rustup target add aarch64-apple-ios aarch64-apple-ios-sim aarch64-apple-darwin
cargo install cargo-ndk --locked

core/scripts/generate-bindings.sh
core/scripts/build-apple.sh
core/scripts/host-check.sh
python3 tools/core_replay/run.py --bbv1 test-fixtures/btrx/nov20-backdeck.bbv1

# existing Apple checks, after the xcframework exists
swift test --package-path apple
```

`R2CCoreFFI` compiles in Swift 5 language mode because UniFFI 0.28.3 emits nonisolated global mutable state. `core/scripts/build-apple.sh` deletes `$OUT/headers` and any previous `R2CCoreNative.xcframework`, then nests the new headers under `Headers/r2c_ffiFFI/` so the module map does not collide with `MediaMTXMobile.xcframework`. The script also removes stale `apple/.build` copies of `r2c_ffiFFI.h` and any `Products/*/include/module.modulemap` whose contents declare `r2c_ffiFFI`. Other products' module maps are left in place. On an existing clone, delete those `r2c_ffiFFI` copies before `swift test` if the script has not been run yet.

A fresh checkout has no `apple/Build/Mapping/Fixture`. Generate it before mapping tests that consume the fixture:

```
apple/Build/Mapping/macos/bin/R2CMappingPipelineTests apple/Build/Mapping/Fixture
```

`apple/release-check.sh` runs that generator, then `swift test`. Build `apple/Build/R2CCore/R2CCoreNative.xcframework` first, the same way the other native xcframeworks are prepared.

## Flags

All `CoreFlags` default to false. Turning `btrxDisplayGate` on routes the already-shared 100/110 m estimate gate through Rust. The six BTRX gap winners are recorded in `docs/shared-core-plan.md` and are implemented in Stages 1–3, not in Stage 0.
