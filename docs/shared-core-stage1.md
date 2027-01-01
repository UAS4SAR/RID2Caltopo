# Shared-core Stage 1

Provisional fits and the 100/110 m display gate are in Rust behind `CoreFlags.btrxFits`, default off.

Winners:
- center and axis: iPad perpendicular fit
- size: Android spread-and-baseline, clamped 30–700 m
- src_id 0: no provisional ellipse
- display gate: 100 m / 110 m

## Replay

```
cargo run -p r2c-replay --manifest-path core/Cargo.toml -- fits test-fixtures/btrx/nov20-backdeck.bbv1
```

## Mac

```
core/scripts/generate-bindings.sh
core/scripts/build-apple.sh
swift test --package-path apple
```
