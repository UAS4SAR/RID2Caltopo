# Shared-core Stage 6

Tracker reconnect policy, ownership scoring, tablet-link codes, websocket URL construction, standby delay, startup team-access reasons, and inbound message-type parsing are in Rust behind `CoreFlags.tracker`, default off.

Websocket transport, MQTT, and coordinator session state stay on the platform. Undecided differences use Android: the websocket URL is the trimmed tracker prefix with `http(s)` swapped to `ws(s)` and `/ws/r2c` appended.

## Mac

```
core/scripts/generate-bindings.sh
core/scripts/build-apple.sh
core/target/release/r2c-replay stage6 test-fixtures/core/stage6/vectors.tsv
swift test --package-path apple
```
