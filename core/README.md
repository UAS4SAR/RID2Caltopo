# RID2Caltopo shared core (Stage 0)

Rust workspace for the shared non-UI core. Shipping apps keep the existing Kotlin/Swift path until a per-module flag is turned on.

## Crates

- `r2c-core` — logic, C bearing-engine link, replay parsers
- `r2c-ffi` — UniFFI cdylib/staticlib and `uniffi-bindgen`
- `r2c-replay` — host CLI

## Host checks (Linux or Mac)

```
core/scripts/host-check.sh
```

## Replay

```
cargo run -p r2c-replay -- bbv1 test-fixtures/btrx/nov20-backdeck.bbv1
cargo run -p r2c-replay -- framelog path/to/Log_….txt
cargo run -p r2c-replay -- vectors test-fixtures/core/display-gate/vectors.tsv
python3 tools/core_replay/run.py --bbv1 test-fixtures/btrx/nov20-backdeck.bbv1
```

`tools/core_replay/run.py` also builds the existing C `btrx_bearing_replay` and diffs its `BBREPLAY` counters against the Rust wrapper.

## Android

```
cargo install cargo-ndk --locked
core/scripts/build-android.sh
core/scripts/generate-bindings.sh
./gradlew :app:compileDebugKotlin
```

Gradle runs the cargo-ndk and bindgen tasks when `ANDROID_HOME`/`ANDROID_SDK_ROOT` and the NDK are present. If `ANDROID_NDK_HOME` is empty, `build-android.sh` uses the newest NDK under the SDK `ndk` directory from the environment or `local.properties`. A full Kotlin recompile needs `-Xmx8g`.

Flags-on suites: `R2C_CORE_ALL_FLAGS=1`. BTRX flight-test subset: `R2C_CORE_FLAGS=btrxDisplayGate,btrxFits,btrxSearcher,btrxProtocol`.

## Apple (Mac)

```
core/scripts/generate-bindings.sh
core/scripts/build-apple.sh
swift test --package-path apple
```

`R2CCore` imports `os`, so `swift test` cannot run on Linux. See `docs/shared-core-stage0.md`.

On an existing clone, `core/scripts/build-apple.sh` clears stale `apple/.build` copies of `r2c_ffiFFI.h` and any product `module.modulemap` that declares `r2c_ffiFFI`. If `swift test` still reports a duplicate `module.modulemap`, remove only those `r2c_ffiFFI` copies.
