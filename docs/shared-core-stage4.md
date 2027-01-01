# Shared-core Stage 4

Map coverage gate, cell index, pixels per foot, heading sector, view-depth clamp, and legend cell scale are in Rust behind `CoreFlags.mapCoverage`, default off.

Android and iPad already share the gate, equirectangular cell math, and legend scale. Flag-on replay of those decisions matches both platforms.

## Mac

```
core/scripts/generate-bindings.sh
core/scripts/build-apple.sh
swift test --package-path apple
```
