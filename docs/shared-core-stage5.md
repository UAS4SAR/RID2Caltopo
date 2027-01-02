# Shared-core Stage 5

Tile-cache policy is in Rust behind `CoreFlags.tileCache`, default off. The core returns budget, trim, TTL age, reservation fit, eviction order, bad-tile hash checks, overzoom parent selection, source concurrency, offline permission, and offline tile counts. Tile bytes stay on the platform.

Undecided differences use Android: trim to 90% of the budget, 30-day tile TTL constants, offline download requires an allowed source id and an https URL on a USGS/USFS host, and eviction ages out by `created_at` then removes least-recently-used entries while skipping reserved keys.

## Mac

```
core/scripts/generate-bindings.sh
core/scripts/build-apple.sh
core/target/release/r2c-replay stage45 test-fixtures/core/stage45/vectors.tsv
swift test --package-path apple
```
