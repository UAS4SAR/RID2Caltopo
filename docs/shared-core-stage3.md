# Shared-core Stage 3

BTRX protocol, desk-pod acceptance, mute/session-ignore, pinpoint arrow/bars, steering delta and length, readiness desk/pair/firmware/IMU/link checks, IMU cal start gates, and firmware order are in Rust behind `CoreFlags.btrxProtocol`, default off.

Firmware order is Port / Pod B, then Starboard / Pod A, then Desk Pod. Starboard alone is refused unless port is already at the bundled build.

Gap 6 fade/dim stays on the display model from the first Stage 3 update.

## Mac

```
core/scripts/generate-bindings.sh
core/scripts/build-apple.sh
# Fresh checkout: generate apple/Build/Mapping/Fixture before mapping tests.
swift test --package-path apple
```
