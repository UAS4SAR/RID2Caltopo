# Shared-core Stage 2

Searcher folder rules, rotation carry, and fused fixes are in Rust behind `CoreFlags.btrxSearcher`, default off.

- Gap 4: confirmed rotation links carry the previous tier. The iPad passes those links when the flag is on.
- Gap 5: exclude the tablet's drone-track folder by ID and any title starting with `Drone Tracks`.
- Fused multi-drone fixes use the Stage 1 winner fit.

## Mac

```
core/scripts/generate-bindings.sh
core/scripts/build-apple.sh
swift test --package-path apple
```
