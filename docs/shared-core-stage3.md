# Shared-core Stage 3

BTRX protocol codec, desk-pod acceptance, mute/session-ignore sync, and the display model are in Rust behind `CoreFlags.btrxProtocol`, default off.

Winners and standing-rule choices:
- Gap 6: 25–60 s presence fade and 45% dim on non-focused ellipses. Android's overlay uses those parameters when the flag is on.
- Mute priority: Android ranks category rules ahead of user mutes. iPad ranks user ahead of rules; the flag-on path uses Android.
- Desk-pod `fromDesk`: Android treats a missing local node as Desk Pod traffic. iPad requires a known local node; the flag-on path uses Android.
- Session-ignore: Android insertion order, refuse-to-HELD, and near-expiry reconcile.

Pinpoint, steering, readiness, IMU cal, and OTA ordering stay on the legacy path in this stage.

## Mac

```
core/scripts/generate-bindings.sh
core/scripts/build-apple.sh
# Fresh checkout: generate apple/Build/Mapping/Fixture before mapping tests.
# apple/Build/Mapping/macos/bin/R2CMappingPipelineTests apple/Build/Mapping/Fixture
swift test --package-path apple
```

`R2CCoreFFI` stays in Swift 5 language mode. Rebuild the xcframework after pulling so headers land in `Headers/r2c_ffiFFI/`.
