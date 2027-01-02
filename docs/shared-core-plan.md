# RID2Caltopo shared-core plan (Rust + UniFFI)

Prepared Jan 1, 2027 (PT). Read-only investigation of `/workspace/rc11-btrx-parity/repo` at commit `ac9af63` (branch `cursor/btrx-searcher-filtering-c3c8`, the 504 build). I fetched the remote and the branch tip is still `ac9af63`. `origin/main` is `01d30fc`, which is 2.6.4 (501). Nothing was committed, built for a device, installed or changed.

Goal from Ken: identical behavior and UI on Android and iPad, with **all shared non-UI code rewritten in one common language**. The recommended language is Rust with UniFFI-generated Kotlin and Swift bindings. The existing shared C stays and is linked from Rust.

---

## 0. Summary

- **Codebase size.** Android has 661 Kotlin/Java files (174,486 lines) under `app/src/main/java`. Apple has 374 Swift files (123,538 lines) under `apple/`, not counting tests.
- **Already shared native code:**
  - BTRX bearing engine: `apple/Sources/CBtrxBearing`, 17 C files, 10,036 lines. Android builds it through `btrx_bearing_jni.c` (636 lines).
  - **Anomaly detector: already shared C.** It lives in `app/src/main/cpp/anomaly_*.c/h`: 72 files, about 43,000 lines. `apple/Native/AnomalyCore/build-xcframework.sh` compiles the same sources into an xcframework, with a 247-line Apple bridge `r2c_anomaly_apple.c`.
  - **CAOL: yes, already shared C++.** `apple/Sources/CAOL` has 59 files and 15,403 lines (aol_grid, vendored laz-perf 3.4.0 and GeographicLib 2.7) for local LAS/LAZ lidar preparation. Android builds it as `libaol_prepare.so` through `aol_jni.cpp`, and SwiftPM builds it as target `CAOL`.
  - Mapping surface/reconstruction: `native/mapping`, 15 files, 1,641 lines of C++ on OpenCV and Ceres. Both platforms build it.
  - DJI SEI camera telemetry, SEI discovery and playback cadence: `native/*.h`, 674 lines of header-only C, included by both FFmpeg bridges.
- **MediaMTX is embedded in both apps, not just reached over the network.** It is a patched MediaMTX **v1.16.2** built with Go 1.25.6 (`third_party/mediamtx/manifest.env`, 13 RID2Caltopo patches).
  - **Android** runs it as a **separate child process**. The executable is packaged from assets (gitignored, rebuilt by script), and `mediamtx_jni.c` (715 lines) manages the pid and parses its logs and events.
  - **iPad** links it **in-process** as a Go c-archive (`apple/Native/MediaMTX/mobilebridge/main.go`, 179 lines) with start/stop and a log-line callback.
  - Both apps then talk to it over local RTSP/RTMP/HTTP. **Recommendation: leave MediaMTX in Go.** It is already one shared codebase. Only the lifecycle and log/event parsing around it is duplicated, and that part can move to Rust.
- **Duplicated logic worth moving** is roughly 60–75k lines per platform. The largest pieces are BTRX (about 27k Kotlin and 25k Swift of non-UI, non-transport code), the CalTopo client, map and track logic, tracker/peer coordination, map coverage, the tile-cache policy, clues, Remote ID parsing, NOTAM/airspace, and mapping orchestration.
- **BTRX parity gaps confirmed at 504** (details in §1.1):
  1. Android provisional-fit normal.
  2. Provisional sizing and spread.
  3. src_id 0 rays.
  4. rotationLinks.
  5. Drone-track folder match.
  6. Ellipse fade/dim.

  I found no new BTRX logic gap in the spot checks. Both platforms pass `droneLat = null` into the searcher runtime, so that is not a divergence. Ken decided the winners on Jan 1 2027 (§6.1).
- **Stage plan:** 10 stages (§4). Stage 0 sets up the toolchain. Stage 1 moves the BTRX fits and display gate. BTRX finishes by Stage 3. The shared C engines (bearing, anomaly, CAOL, mapping) are **kept and wrapped, not rewritten**, unless Ken wants them ported later.
- **Standing parity rule:** undecided Android/iPad differences take Android's behavior in the Rust core.

---

## 1. Inventory

Line counts are physical lines, including comments. "Match" is a spot check. It combines reading the code with a rough overlap of numeric literals and string literals between same-named files. Treat it as an indicator, not a measurement. Kotlin/Java and Swift totals per group come from a filename heuristic, so group boundaries are approximate.

| # | Module | Kotlin/Java files / lines | Swift files / lines | Already shared native? | Pure logic vs platform-bound | How closely the two match | Performance-sensitive paths | Known divergences |
|---|---|---|---|---|---|---|---|---|
| 1 | **BTRX** (pod protocol, desk-pod model, bearing-layer wrapper, ellipses and gating, searcher classifier, LOB relay, pinpoint, steering, mute/session-ignore sync, readiness, IMU cal, OTA logic, Meshtastic codec) | `btrx/` package: 85 / 29,195. Plus 9 UI files, 3,630 (stays platform) | `R2CCore/Btrx`: 71 / 24,934. Plus `R2CAppleRadios` 3 / 3,294 (BLE/OTA transport), `DeskPodView` 2,572 and `BtrxNordicOta` 66 (UI/OTA transport) | **Yes:** bearing engine `CBtrxBearing`, 10,036 lines of C | Mostly pure logic. Platform-bound: BLE (both), USB serial (Android only), JNI/Swift bridge to the C engine, Nordic DFU transfer, file logging | Close in structure: most files have same-named twins. Logic drift exists in the ellipse fit, searcher inputs and folder matching | Low rate: pod frames at a few Hz, snapshots about 1 Hz, map redraw. Not per-frame video | **6 gaps (see §1.1).** Android-only USB debug link. Leftover "Ignore" labels in iPad code |
| 2 | **Anomaly detector** | Wrappers: 4 / 1,010 (`video/anomaly`, `LiteRtPersonInferenceEngine` 423, `PersonRelevanceCoordinator`) | Wrappers: 4 / 852 plus `r2c_anomaly_apple.c` 247 | **Yes:** `app/src/main/cpp/anomaly_*`, about 43,000 lines of C, built for both | Core is shared C. Wrappers handle frame delivery, config and scheduling | Core identical by construction. Wrappers differ: Android feeds frames inside `ffmpeg_bridge.c`, iPad converts CVPixelBuffer BGRA→RGBA on a DispatchQueue | **Per analyzed frame** (pixel conversion, registration, detection) | **Person Relevance is Android-only** (LiteRT model). The parity ledger lists this as an outstanding gap. iPad may suspend processing when locked or backgrounded |
| 3 | **Tile cache / offline maps / DEM** | about 40 / 10,300 (`video/mapcache/*`, `MapPaneTiles`, offline prep, `GeoTiffDemSource` 1,261 lines, `DemElevationService`) | about 11 / 5,000 (`AppleMapOfflineManager` 3,069, `OperationalOfflineMap`, `GeoTiffElevationSource` 1,085, `AppleTerrainElevationService` 478) | No | Policy (budget, eviction, TTL, bad-tile hashes, overzoom, source registry) is pure logic. Storage and HTTP are platform-bound | Same idea, different storage. **Android:** SQLite blob DBs (`tile_cache_v1.db`, `icon_cache_v1.db`) plus SAF. **iPad:** files under Caches in `layer/z/x/y.ext`. Both have a "unified" budget across imagery, DEM and icons | **Per tile load** during pan and zoom. Disk scans and eviction | Storage format, TTL defaults (Android 30-day tile TTL, 100 MB icon cap) and maintenance scheduling differ. `MapTileSourceRegistry` constants match exactly |
| 4 | **AOL / surface (lidar terrain)** | about 24 / 2,200 (`video/surface/*`, `mapping/MappingSurface*`) | 7 / 852 (`OperationalSurface*`, `MappingSurfaceProducts`) | **Yes:** CAOL C++ 15,403 lines | Preparation logic partly duplicated. Parsing and gridding shared | Moderate (numeric overlap about 0.3–0.7) | Offline batch job, cancellable between point batches. Not in the flight loop | Minor |
| 5 | **Mapping (photogrammetry missions, DJI/Pilot cloud, library)** | 73 / 10,858 | 37 / 8,745 (`R2CMapping` plus views) | **Yes:** `native/mapping` C++ 1,641 lines (OpenCV, Ceres) | Mission planning, library index and storage budget are logic. Transfer servers (local S3/MQTT/TLS), file access and UI are platform-bound | Moderate | Offline processing. Reconstruction is native C++ | Not spot-checked in depth |
| 6 | **Map coverage (RID2Caltopo Map Coverage)** | 11 / 5,325 | 9 / 5,607 | No | Mostly pure logic: brush, gate, SEI requirement, per-cell grid, archive, legend, publisher payload. Storage and CalTopo upload are platform-bound | **Close.** Same-named files of similar size. Legend numeric overlap 0.95 | Per SEI telemetry sample while flying. Grid rendering | Tied to DJI Pilot 2 live SEI telemetry (Ken, Dec 22) |
| 7 | **CalTopo client / maps / tracks / flights** | about 76 / 28,900 (`CaltopoClient` 5,085, `CaltopoMap` 3,250, `CaltopoLiveTrack` 2,512, `CaltopoSession` 2,345, journals, personal account) | about 46 / 14,400 (`CaltopoLiveClient` 1,873, `AppleCaltopoPublisher` 1,521, `AppleTrackerCoordinator` partly, journals) | No | Request building, response parsing, publish/journal/recovery state machines and folder rules are logic. HTTPS, cookies/WebView sign-in, keystore and files are platform-bound | Diverged in structure: Android classes are much larger and mix IO with logic | Not per frame. Bursty during uploads and map reads | Many historical ledger entries. Clue and track folder rules (dated "Drone Tracks" folders) |
| 8 | **Tracker / peer coordination / mutual aid** | about 38 / 11,300 (`TrackerPeerCoordinator` 3,208, `DefaultPeerCoordinator` 797, MQTT, mutual aid) | about 16 / 7,600 (`AppleTrackerCoordinator` 3,918, `TrackerCoordinationProtocol` 873) | No | Wire protocol, reconnect policy, ownership and enrollment logic are pure. WebSocket/HTTP transport and MQTT are platform-bound | Protocol logic similar. Coordinators structured differently | Low rate (heartbeats, sightings) | Reconnect/backoff behavior has had platform fixes |
| 9 | **Clues (photo, upload policy, durability, folders)** | about 20 / 2,050 plus `ClueSubmissionSheet` 628 (UI) | about 18 / 4,900 (`AppleClueStore` 1,891) | No | Upload policy, backoff, confirmation and durability are logic. Photo capture, EXIF and file access are platform-bound | **Close:** `CluePhotoUploadPolicy` constants identical (60/45/30/180 s) | Thumbnail and annotation work on the main thread caused the 504 slowdown (UI side) | Folder migration differs in detail |
| 10 | **Remote ID (OpenDroneID) parsing and proximity alerts** | about 19 / 4,900 (`org/opendroneid`, proximity) | about 25 / 16,800 (includes `RIDTrackMapView` 9,173, which is map UI) | No | Parsers and assemblers are pure logic. BLE/Wi-Fi scanning is platform-bound | Parsers are ports of the same OpenDroneID logic | Per advertisement | Wi-Fi RSSI unavailable on iOS (ledger) |
| 11 | **NOTAM / airspace / land restrictions** | 27 / 4,015 | 7 / 2,456 | No | Parsers, policy and altitude rules are logic. HTTP and auth are platform-bound | Parsers similar. Centers differ (UI mixed in) | None | Not spot-checked in depth |
| 12 | **MediaMTX supervision / recording** | about 26 / 4,800 (`MediaMTXService` 1,002, `MediaMTXRecordingSync` 891, dispatchers) | about 11 / 2,300 (`MediaMTXMobileController` 818, log parser, recording control) | **MediaMTX itself:** shared patched Go v1.16.2, embedded on both | Log/event parsing, recording reconcile and storage policy are logic. Process/c-archive lifecycle and files are platform-bound | Event semantics intentionally aligned ("Swift parses those lines into the same lifecycle events used by Android") | Stream lifecycle. Recording IO | Android runs a child process, iPad runs in-process |
| 13 | **Video streams / playback / camera footprint** | about 37 / 17,700 (`StreamsViewModel` 6,678, `StreamTile`, `FfmpegProbeService` 2,180, `CameraFootprint` 756) | about 17 / 6,600 (`AppleVideoFrameSource` 2,144, `AppleStreamRegistry` 1,718, `CameraFootprint` 825) | Partly: SEI/cadence headers (674 lines). FFmpeg bridges are separate (`ffmpeg_bridge.c` 7,869 vs `R2CFFmpegMobile.c` 1,415 plus headers) | Footprint geometry, lag/recovery policy and telemetry binding are logic. Decode, render surfaces and players are platform-bound | Footprint constants match (HOLD 3,000 ms, TAU 2,000 ms, MAX_RANGE 3,000 m) | **Per video frame / per SEI packet** | Captured-video playback is Android-only (parity doc) |
| 14 | **Managed video / WebRTC peer** | 10 / 596 plus peers in `data/` (`ManagedVideoMediaPeer` 871, `ManagedVideoPreflightPeer` 559) | 8 / 560 plus `AppleManagedVideoMediaPeer` 712 | WebRTC library on both | SDP and policy logic. Peer connections are platform WebRTC | Moderate | Media path | — |
| 15 | **Storage / archive / flight storage** | about 23 / 5,100 (`OperationalStorage` 2,457) plus `FlightStorage` 790 | about 6 / 700 plus `AppleFlightStorage` 562 | No | Policies and naming are logic. SAF/DocumentFile vs FileManager are platform-bound | Low to moderate | Bulk file IO | Storage consolidation still "in progress" in the ledger |
| 16 | **Config / org config / settings / backup** | about 25 / 4,000 (`AppConfigStore` 945, proto `app_config.proto`) | about 14 / 4,100 (`AppleConfigurationTransfer`, `OrgConfigInterop`) | No | Parsing, validation and interop are logic. Persistence is platform-bound | Moderate | None | — |
| 17 | **Alerts / speech** | 8 / 1,925 | 6 / 1,265 | No | Scheduling and policy are logic. TTS and notifications are platform-bound | Moderate | None | — |
| 18 | **UI shells, map rendering, lifecycle** | `ui/` 79 / 20,885, `MapPane*` about 10,800, activity/services | `apple/App` 49 / 55,469 (`RIDTrackMapView` 9,173, `ContentView` 4,453) | No | **Platform-specific by design** | — | Main-thread map annotation work | Compose/osmdroid vs SwiftUI/MapKit |

Tests: Android has 502 test files (71,647 lines), 73 of them BTRX (18,277 lines). Apple has 285 test files (46,181 lines), 72 of them BTRX (16,972 lines). Shared fixtures are in `test-fixtures/` (btrx, aol, caltopo, clue-description, map-label, video-track). The C engine has host replay (`tools/btrx_bearing_test`, `btrx_bearing_replay.c`, vectors `rc27`/`rc28`) and the **BBv1** input log written to session logs. There is **no hosted CI configuration** in the repo (no `.github/workflows`). Checks run through `apple/release-check.sh` (swift test, Gradle unit tests, native builds) on the Mac.

### 1.1 BTRX parity gaps verified at ac9af63

1. **Android provisional-fit center.** `BtrxRc35.intersectRays` (Kotlin, `BtrxRc35.kt:597`) uses the normal `(-sin θ, cos θ)`. That is not perpendicular to the bearing direction `(sin θ, cos θ)`. Swift `BtrxRayFit.fit` (`BtrxRc35.swift:1089`) uses `(cos θ, -sin θ)`, which is perpendicular. With perfect bearings, the earlier simulation put Android 19–173 m off target with one drone and about 237 m off with two. The same function feeds `BtrxLobRelay` fusion (`BtrxLobRelay.kt:227,243`), which is used for multi-drone searcher filtering.
2. **Provisional sizing and spread.** Android sizes the ellipse with a heuristic: `(480 / tightness) × sigmaInflate`, clamped to 30–700 m, with the minor axis scaled by spread. Swift sizes it from the covariance of the normal equations (σ = 250·20/spread, 2σ axes, clamped to 15–2,000 m). The spread measure also differs: Android takes the maximum pairwise angle difference, Swift takes 360° minus the largest gap. These agree only when all bearings lie within a 180° arc.
3. **src_id 0 sources.** Android stores provisional rays in `EllipseBook` keyed by `srcId` (`BtrxBearingLayer.kt:1271`), so sources without a pod ID share bucket 0. Swift keeps `rayObsAddr[s.key]` for `srcId == 0` (`BtrxBearingLayer.swift` about 1860–1890), so those sources can get a provisional fit on the iPad.
4. **rotationLinks.** Android passes `BtrxRc34.confirmedLinks(...)` into the searcher runtime (`BtrxManager.kt:225`). The iPad passes `rotation: []` and `continuity: []` (`BtrxBleCentral.swift:238`). Address-rotating devices such as the hearing aids therefore keep their searcher classification across a rotation on Android but not on the iPad.
5. **Drone-track folder match.** Android `isDroneFeature` also matches the live drone folder **by ID** (`setDroneFolderId(CaltopoMap.GetFolderId())`, `BtrxSearcherRuntime.kt:56`). The iPad matches only the title `"Drone Tracks"`. Suffixed or dated folders such as "Drone Tracks 2" or "Drone Tracks 25Dec" are therefore treated as drone tracks on Android but as searcher tracks on the iPad.
6. **Fade/dim.** Both compute `faint` (unfocused and quiet for more than 60 s). The drawing differs. Android uses fixed alphas: fill 16/40/28, stroke 48/120/80 for thin+faint / thin / faint. The iPad uses `fillAlpha` 0.28 or 0.08, times 0.55 when thin, with stroke 0.35/0.55/0.9. Android draws unfocused ellipses at full strength relative to the iPad's dimming.

Gaps 1–5 are logic and are fixed by moving that logic into the shared core. Gap 6 is drawing style. The core should emit a shared *style* (opacity, stroke, dash) and each renderer should apply it unchanged.

---

## 2. What stays platform-specific

- **UI and map rendering:** Compose and osmdroid on Android; SwiftUI and MapKit on iPad. This includes BTRX overlays, Desk Pod screens, clue sheet, settings and alerts presentation. The core supplies a display model: shapes, labels, styles, visibility.
- **BLE and USB transport:** Android `BluetoothGatt` and USB serial (`BtrxBleLink`, `BtrxUsbLink`); CoreBluetooth (`BtrxBleCentral`, `BluetoothRIDScanner`). Also the Nordic DFU byte transfer.
- **Camera and video decode:** FFmpeg bridges, MediaCodec/Surface, VideoToolbox/CVPixelBuffer, players, thumbnails, WebRTC peer connections.
- **MediaMTX runtime:** the Go binary or c-archive and its process/lifecycle handling.
- **Networking and TLS:** OkHttp/HttpURLConnection, URLSession, WebSocket, MQTT clients, cookie stores, embedded WebView sign-in, keystore/Keychain.
- **Files and storage:** SAF/DocumentFile, scoped storage, app containers, SQLite.
- **OS lifecycle and services:** foreground services, background modes, permissions, notifications, TTS, location providers, idle timers.
- **Platform-only ML:** LiteRT Person Relevance (Android).

The core gets these through callbacks or traits: `Transport` (send bytes), `Http` (request → response), `Storage` (read/write/list by logical key), `Clock` (monotonic µs and wall ms), `Log`, and `Scheduler` (ask the platform to deliver a timer tick).

---

## 3. Performance risks and how to avoid them

General rules:
- The core is **single-threaded and event-driven**. Platform threads call in, and results come back as small value lists or diffs. No core-owned threads. The C engine's optional `start_worker` is documented for host tools and replay only.
- **Bulk data never crosses UniFFI as copied `Vec<u8>`/`ByteArray`/`Data` per frame.** Use handles or pointers with explicit ownership: a borrowed buffer (pointer + length + stride) valid for the duration of the call, or a ref-counted shared buffer released by callback.
- UniFFI call overhead is well under a microsecond. The cost is serialization of records and strings, so batch events (for example all pod frames received in one BLE notification burst) and return **diffs** rather than full snapshots.

| Module | Risk | Mitigation |
|---|---|---|
| BTRX | Snapshot copies per tick. Many small strings | Low rate (about 1 Hz snapshots, a few Hz frames), so the risk is negligible. Return display-model diffs keyed by source. Keep the C engine behind Rust via direct FFI, with no extra copy of snapshots beyond what JNI/Swift already do |
| Anomaly detector | Per-frame pixels. A copy of 1080p BGRA is about 8 MB per frame | **Do not route frames through UniFFI.** Keep the shared C core called as today, or call it from Rust through a C pointer ABI on the same thread. If it is ported later, pass plane pointers and convert in place |
| Tile cache | Per-tile lookups during pan and zoom. Tile bytes of 10–100 KB each | Core decides (hit/miss, eviction list, priority). Platform does the file IO and holds the bytes. Return metadata only. Batch eviction decisions |
| Video / SEI / footprint | Per-frame or per-SEI parsing | Keep SEI parsing in the existing shared C headers, called inside the decode bridge. Footprint recomputation runs at telemetry rate, so it is fine in Rust |
| Map coverage | Per SEI sample grid updates | Telemetry rate (a few Hz). Fine. Return dirty cell ranges for rendering |
| MediaMTX supervision | Log lines | Negligible |
| CAOL / mapping native | Large point clouds and images | Keep C++. Rust orchestrates jobs only |
| CalTopo / tracker / clues | JSON parsing | Use `serde_json` inside the core. Pass JSON text once per message. Negligible |

Other risks:
- **Binary size:** about +1–3 MB per ABI for the Rust runtime and std. Acceptable.
- **Build time:** a cold Rust build takes minutes. Cache it with sccache or a checked-in prebuilt xcframework keyed by source hash, as the repo already does for native caches (`tools/apple_native/native_cache.py`).
- **Panics:** a Rust panic must not abort the app unpredictably. Use `panic = "unwind"` with UniFFI's error mapping, catch panics at the boundary, log them, and fall back to the legacy path through the feature flag.
- **Floating point:** match the C engine's rule of FP contraction off and identical libm results. Use the same `f64` formulas and test with tolerances in shared vectors.

---

## 4. Staged migration plan

Principles:
- One module per stage.
- Each stage lands behind a **per-module feature flag**, defaulting to the legacy code.
- Each stage is verified by shared test vectors and flight-log replay.
- Each stage is installed on both tablets for Ken's flight test.
- The legacy code is deleted only after the Rust path is flight-proven on both platforms.

Effort is in working days of agent work, not counting Ken's flight testing or review.

| Stage | Scope | Effort | Parity verification | Exit criteria |
|---|---|---|---|---|
| **0. Toolchain and skeleton** | `core/` Cargo workspace: `r2c-core` (logic), `r2c-ffi` (UniFFI), `r2c-replay` (host CLI). Link `CBtrxBearing` through the `cc` crate. Callback interfaces for clock, log, HTTP, storage and transport. Flags plumbing on both apps. Build scripts for Android (`cargo ndk`) and Apple (xcframework). Host tests with ASan-equivalent checks (Miri optional) | 2–3 d | A "ping" API round-trips on both platforms. Replay CLI runs on the box and the Mac | Both apps build with the core linked, flag off, no behavior change |
| **1. BTRX ellipse fits and display gate** | Provisional ray fit (perpendicular normals, covariance sizing, spread), src_id-0 keying by source key, estimate/provisional display gate (100 m show, 110 m hide, 160 m engine cap), heading-error floor, LOB-relay fusion input | 2–3 d | Port existing Kotlin and Swift fit tests into shared vectors. Replay BBv1 logs (Nov 20 back deck, Dec 30/31 flights) through old and new paths on both platforms and diff the drawn ellipses | Gaps 1–3 closed. Both platforms draw identical provisional ellipses on replay |
| **2. BTRX searcher classifier, context and relay** | Searcher classifier, `CaltopoSearcherContext` (folder rules, tracks, launch/ICP), rotation/continuity links, LOB relay digest rules (one update per about 5 s, no unchanged resend, incident-only) | 3–4 d | Shared classifier vectors. Replay incident sessions with CalTopo track updates | Gaps 4–5 closed. Same tier per source on replay |
| **3. BTRX protocol, desk-pod state, mute/ignore sync, pinpoint, steering, readiness, OTA state machine, display model and styles** | Pod frame codec, desk-pod model, session-ignore (Tier 3 auto-push, 15-min TTL), pinpoint mute planning, steering, readiness, IMU cal logic, firmware update ordering (Port/Pod B before Starboard/Pod A), and the **display model including fade/dim/thin styles** | 6–9 d | Frame-log replay. Existing 73 + 72 BTRX test files mapped to shared vectors. Side-by-side screenshots of both tablets on replay | Gap 6 closed. BTRX logic exists once |
| **4. Map coverage** | Brush, gate, SEI requirement, per-cell grids, archive format, legend, sheet publisher payloads | 3–4 d | Shared fixtures from recorded SEI flights. Compare grid outputs | Identical sheets and legends |
| **5. Tile cache / offline / DEM policy** | Budget, eviction order, TTL, reservations, bad-tile policy, overzoom, source registry, offline download planning. Storage stays platform (SQLite on Android, files on iPad) behind the `Storage` callback | 3–5 d | Policy vectors. Simulated pan/zoom traces | Same eviction and budget decisions. No per-tile byte copies through FFI |
| **6. Tracker / peer coordination and BTRX relay transport rules** | Wire protocol encode/decode, reconnect policy, ownership, enrollment, tablet link | 4–6 d | Recorded tracker sessions replayed. Protocol fixtures | Same messages and timing decisions |
| **7. Clues and CalTopo publishing** | Clue upload policy, backoff, confirmation, durability journals, track publishing, folder rules, interrupted-track recovery, awaiting-map flights | 6–9 d | Fixtures (`test-fixtures/clue-description`, caltopo). Replay upload logs | Same retry and confirmation behavior |
| **8. CalTopo client logic, Remote ID parsing, NOTAM/airspace/land, config/org interop, alerts policy, MediaMTX log/event parsing and recording reconcile** | Remaining pure logic, one sub-module at a time, each with its own flag | 10–15 d | Per sub-module vectors | Duplicated logic gone |
| **9. Optional: shared C engines** | Decide whether to port the bearing engine (10k), anomaly detector (43k), CAOL (15k C++) and mapping (1.6k C++) to Rust, or keep them as C linked from Rust | TBD | Bit-exact replay against the C engine | Only if Ken wants a single language everywhere |

Total through Stage 8: roughly **40–60 working days** of agent work, spread over Ken's flight-test availability. Ken is on vacation in January 2027, so Stages 0–1 can be prepared and verified by replay without flights, and flight proof waits for his return.

### 4.1 Build and toolchain setup

- **Rust:** stable toolchain pinned in `rust-toolchain.toml`. The box has rustc 1.85.1. Targets:
  - Android: `aarch64-linux-android` (plus `x86_64` for emulators if needed), `minSdk 29`.
  - Apple: `aarch64-apple-ios` and `aarch64-apple-ios-sim`, deployment target iOS 17.0.
- **Android:** `cargo install cargo-ndk`. Build `libr2c_core.so` per ABI into `jniLibs`, with 16 KB page alignment (`-Wl,-z,max-page-size=16384`, as already used for MediaMTX). UniFFI Kotlin bindings are generated into `app/src/main/java/...` or a generated source dir by a Gradle task that depends on the cargo build. Choose the UniFFI Kotlin binding mode (JNA-based or direct native) in Stage 0.
- **Apple:** build static libs per slice and run `xcodebuild -create-xcframework`, following the existing `apple/Native/*/build-xcframework.sh` pattern and `tools/apple_native/native_cache.py`. Generate Swift sources and a modulemap with `uniffi-bindgen`, and add them to SwiftPM or the Xcode project.
- **C engine linkage:** `r2c-core` builds `apple/Sources/CBtrxBearing/*.c` with the `cc` crate using the same flags (`-std=c11 -O2 -ffp-contract=off`). The existing `libbtrx_bearing.so` and SwiftPM target can stay until BTRX is fully moved, then the direct platform bridges are removed.
- **Checks:** `cargo test`, `cargo clippy`, and replay runs. Add a license notice step for new crates (UniFFI MPL-2.0, serde MIT/Apache) to `THIRD_PARTY_NOTICES.md` and `tools/licenses`.
- **CI:** none is hosted today. Add the Rust steps to `apple/release-check.sh` first. A hosted workflow can come later if Ken wants one.

### 4.2 Parity verification

1. **Shared test vectors:** one JSON/TSV vector set per module in `test-fixtures/core/<module>/`, run by `cargo test`, by the Android unit tests and by `swift test` through the bindings.
2. **Flight-log replay on the Mac or box:** `r2c-replay` reads session logs. BBv1 lines feed the C engine, `BtrxFrameLog` lines feed the protocol layer, and CalTopo/tracker updates feed the searcher. It writes the display model per tick. Compare legacy Kotlin, legacy Swift and Rust outputs for the same log, and require identical drawn ellipses, tiers and messages, apart from agreed fixes.
3. **Shadow mode on device (optional):** with the flag off, run the Rust path alongside the legacy path and log differences without changing the UI.
4. **Tablet install and flight test** by Ken on both platforms before a flag defaults on.

### 4.3 Rollback

- Each module has a flag (`core.btrx.fits`, `core.btrx.searcher`, …) stored in app config, with a Developer Tools override.
- The legacy Kotlin/Swift code stays in place until the Rust path has passed flight testing on both platforms for that module.
- Flipping the flag returns to the legacy path without reinstalling. If a build itself is bad, the previous build can be reinstalled in place, as with earlier rollbacks.
- Delete the legacy code one module at a time, in a separate commit, after sign-off.

---

## 5. Open questions for Ken

1. **Already-shared C:** should the bearing engine, anomaly detector, CAOL and mapping C/C++ stay as they are and be called from Rust (my recommendation), or be ported to Rust later so that everything is in one language?
2. **MediaMTX:** OK to leave it in Go, embedded as it is now (Android child process, iPad in-process), and move only the surrounding supervision and log parsing to Rust?
3. **Gap resolution direction:** when the platforms disagree, which behavior wins? My proposals:
   - Gap 1: the iPad's perpendicular fit.
   - Gap 2: the iPad's covariance sizing, unless you prefer the Android heuristic.
   - Gap 3: the iPad, where src_id 0 sources can get a fit.
   - Gap 4: Android, which passes rotation links.
   - Gap 5: Android, which matches the drone folder by ID. Or match any folder whose title starts with "Drone Tracks", on both.
   - Gap 6: the iPad's fade/dim, applied on both.
4. **Person Relevance** is Android-only today. Should it come to the iPad, and if so, should the inference runtime be part of this work?
5. **Order after BTRX:** is map coverage → tile-cache policy → tracker → clues/CalTopo the right priority, or should the tile cache come earlier?
6. **Timing:** with January vacation, should Stages 0–2 be built and replay-verified now, with tablet installs and flight tests after you return?
7. **Scope of "same UI":** should the core also own user-visible strings and styles (labels, colors, opacities), so wording can't drift? I recommend yes for BTRX.
8. **Hosted CI:** do you want a hosted CI workflow for the Rust core, or are checks on the Mac mini enough?

---

## 6. Owner decisions (Ken, Jan 1 2027)

These decisions override the open questions above for the migration work that follows this plan.

- Keep the already-shared C/C++ (`apple/Sources/CBtrxBearing` bearing engine, anomaly detector `app/src/main/cpp/anomaly_*`, CAOL, `native/mapping`) and the embedded MediaMTX (Go) as they are; call them from Rust. Do not port them.
- Build on top of the PR #19 branch `cursor/btrx-searcher-filtering-c3c8` (tip `ac9af63`, build 2.7.0 504). Do not push to that branch. Create a new branch from it and open a draft PR whose base is `cursor/btrx-searcher-filtering-c3c8`. PR #19 merges later.
- Goal is identical behavior and UI on both platforms.
- Keep every stage shippable behind its per-module flag (legacy path remains the default until a flag is turned on).
- **Flags-on tests:** set `R2C_CORE_ALL_FLAGS=1` to run the Android and Swift suites with every core flag on. Unset, the suites stay on the shipping legacy path. Report both results.
- **BTRX flight-test subset:** `R2C_CORE_FLAGS=btrxDisplayGate,btrxFits,btrxSearcher,btrxProtocol` turns on only those four modules.
- **Mac Android host build:** if Gradle leaves `ANDROID_NDK_HOME` empty, `core/scripts/build-android.sh` uses the newest `$SDK/ndk/<version>` from `ANDROID_HOME`, `ANDROID_SDK_ROOT`, or `local.properties` `sdk.dir`. A full Kotlin recompile needs `-Xmx8g` (`org.gradle.jvmargs` / `kotlin.daemon.jvmargs`).
- **Versioning (Ken, Jan 1 2027):** 2.7.0 (501) was the last public release. All private test builds stay at **2.7.0 (502)**. Android `versionName` / `versionCode` and Apple `MARKETING_VERSION` / `CFBundleVersion` (`CURRENT_PROJECT_VERSION`) stay 2.7.0 and 502. Do not bump the build number for test builds.
- Ken is available about another week from Jan 1 2027. Stages that pass replay testing may be installed on tablets for flight tests. Until a stage is ready for that, keep going through replay.
- **Standing parity rule:** whenever the Android and iPad implementations differ and Ken has not decided otherwise, port **Android's** behavior into the Rust core (Android has had the most field testing). Record each such choice in §7.
- The six BTRX parity gaps are decided. Implement the winners in Stages 1–3. Do not keep both variants.

### 6.1 BTRX parity gap winners (Ken, Jan 1 2027)

1. **Provisional ellipse center:** iPad fit. Perpendicular normal `(cos θ, −sin θ)` as in `BtrxRc35.swift` `BtrxRayFit.fit`.
2. **Provisional ellipse size:** Android's spread-and-baseline rule (`BtrxRc35.kt` about lines 553–556, clamped 30–700 m). Orient the ellipse along the fitted axis from the iPad fit, because the center now comes from that fit. Still subject to the shared 100 m display gate with 110 m hysteresis.
3. **Sources with src_id 0:** no provisional ellipse (Android; `EllipseBook` drops them).
4. **Searcher classification** carries across confirmed address-rotation links (Android; the iPad must pass `rotationLinks`).
5. **Drone-track exclusion:** exclude this tablet's own drone-track folder by folder ID **and** any folder whose title starts with `"Drone Tracks"`.
6. **Fade and dim:** fade quiet sources over 25–60 s and dim non-focused ellipses to 45% (iPad, `RIDTrackMapView.swift` about lines 8431 / 8456 / 8460). Fade/dim parameters live in the shared core's display model; drawing stays platform-side, and Android's overlay must match.

---

## 7. Parity ledger (choices made while porting)

Standing rule: undecided Android/iPad differences take Android's behavior.

| Date | Module | Difference | Winner | Notes |
|---|---|---|---|---|
| 2027-01-01 | BTRX gap 1 | Provisional-fit normal | iPad | Ken decision. `(cos θ, −sin θ)` |
| 2027-01-01 | BTRX gap 2 | Provisional size and axis | Mixed, Ken | Android size 30–700 m; axis from iPad fit; 100/110 m gate |
| 2027-01-01 | BTRX gap 3 | src_id 0 provisional ellipse | Android | No provisional ellipse |
| 2027-01-01 | BTRX gap 4 | rotationLinks into searcher | Android | Classification survives confirmed rotation |
| 2027-01-01 | BTRX gap 5 | Drone-track folder match | Ken | Folder ID of this tablet **and** titles starting with `"Drone Tracks"` |
| 2027-01-01 | BTRX gap 6 | Fade/dim drawing | iPad | 25–60 s presence fade; non-focused ellipses at 45% |
| 2027-01-01 | BTRX mute priority | Rule vs user mute rank | Android | Rules ahead of user mutes |
| 2027-01-01 | BTRX desk-pod fromDesk | Missing local node | Android | `localNode == null` counts as Desk Pod traffic |
| 2027-01-01 | BTRX session-ignore | Queue order, refuse, reconcile | Android | LinkedHashMap order; refused add stays HELD; near-expiry count slack |

| 2027-01-01 | BTRX OTA port build | Starboard-before-port block | Android | Port build comes from the remembered port HEALTH, not only the latest Desk Pod health snapshot |

| 2027-01-01 | Tile cache trim | Apple trims to the budget; Android trims to 90% | Android | Flag-on trim target is 90% of the configured budget |
| 2027-01-01 | Tile cache offline check | Apple checks the source id; Android also checks https host | Android | Flag-on offline download requires an allowed source and an https USGS/USFS host |
| 2027-01-01 | Tile cache eviction | Apple evicts oldest file date; Android ages out `created_at` then LRU `accessed_at` | Android | Flag-on victim order is Android age-out then LRU; reserved keys stay |

Stage 3 ports the protocol codec, desk-pod acceptance, mute/session-ignore sync, pinpoint, steering, readiness checks, IMU cal start gates, firmware order, and the display model behind `core.btrx.protocol`. Stage 4 ports map coverage, including archive shading and sheet publisher payloads, behind `core.mapCoverage`. | 2027-01-01 | Tracker websocket URL | Apple builds the URL with `URLComponents`; Android concatenates the trimmed prefix | Android | Flag-on URL is the Android string form |

Stage 5 ports tile-cache policy behind `core.tileCache`. Stage 6 ports tracker reconnect, ownership, tablet-link codes, websocket URL, standby delay, startup team-access reasons, hello/heartbeat/sighting JSON, enrollment and reauth URL checks, and lease/heartbeat/sighting session decisions behind `core.tracker`. Flag-on wire JSON follows Android field order and omits non-finite coordinates. Flag off keeps shipping behavior on the legacy path.

Stage 7 ports clue upload policy, backoff, confirmation, folder rules, restart and awaiting-map decisions, and Android CalTopo marker/media/link/LiveTrack/Folder/Shape payloads behind `core.clues`. Flag-on Apple clue property sets follow Android. Apple keeps its stored media and link ids so the existing upload loop still finds them. Shape archive bodies are built as fresh data.

Stage 8 starts with CalTopo Map Browser credential selection behind `core.caltopo`. Android and Apple already share that rule. Remaining Stage 8 modules are CalTopo client decisions, Remote ID parsing behind `core.remoteId`, NOTAM/airspace/land behind `core.notam`, config behind `core.config`, alerts behind `core.alerts`, and MediaMTX supervision behind `core.mediamtx`. MediaMTX itself stays Go. | 2027-01-01 | Clue publish payloads | Apple marker/link include extra style fields and sorted keys; Android uses the PublishStoredPhoto field set | Android | Flag-on payloads use the Android field set. Apple still signs the bytes it sends |
| 2027-01-01 | Folder title match | Apple ignores diacritics; Android is case-insensitive only | Android | Flag-on match is trimmed ASCII case fold |
| 2027-01-01 | Missing-photo text | Apple also treats `Missing photo` as missing; Android does not | Android | Flag-on missing-photo text is `Photo missing` or `missing-photo` |
| 2027-01-01 | NOTAM loading label | Apple uses an ellipsis; Android uses three dots | Android | Flag-on label is `NOTAMs updating...` |
| 2027-01-01 | Land chip order | Apple checks waiting-for-location before loading; Android checks loading first | Android | Flag-on land chip checks loading first |
| 2027-01-01 | Remote ID sentinels | Apple treats unavailable direction and speed as missing; Android always converts the raw fields | Android | Flag-on decode uses the Android conversions |
| 2027-01-01 | MediaMTX log parser | Apple parser is a thinner subset without Android handoff suppression | Android | Flag-on parse uses the Android MediaMtxLogParser rules |
| 2027-01-02 | Tracker missing coordinates | iPad hello/heartbeat write JSON `null` so a tracker clears the last fix; Android `putFinite` omits the keys | Android | Flag-on wire JSON omits missing or non-finite coordinates. Flags-off iPad still writes `null`. |
| 2027-01-02 | Tracker first_sighting telemetry | iPad first_sighting includes a telemetry object; Android first_sighting does not | Android | Flag-on first_sighting has no telemetry. Heading stays on later sightings. |
| 2027-01-02 | Config apply without app version | iPad `shouldApply` skips the app-version check when the caller omits the current version; Android always compares | iPad adapter | The Swift wrapper keeps that skip when `currentAppVersion` is nil. A provided version still uses the Android comparison. |
