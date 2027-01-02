# Internal platform parity ledger

Project-only engineering record; do not package in the app, copy into store metadata, or publish with release notes.

## Working policy

- Android and Apple are peer platforms. Keep public release notes focused on operator-visible improvements without platform comparisons.
- Append new differences here for each release. Record the affected workflow, impact, evidence, and the next step to close the gap.
- Keep resolved entries and add the resolution version plus Android and Apple verification evidence. A historical release-note claim alone is not current parity proof.
- Distinguish actionable gaps from operating-system constraints and harmless native presentation differences.
- Use [the UI parity contract](../apple/ANDROID_UI_PARITY.md) for the detailed workflow backlog; verify older claims before treating them as current.

## Cumulative release history

### Unreleased — shared Rust core flags-on (private test builds stay 2.7.0 / 502)

Flag-on behavior follows Android where Ken has not chosen otherwise. Flags-off shipping stays on the existing platform path.

- Tracker hello/heartbeat: Android omits missing or non-finite coordinates. iPad flags-off still writes JSON `null` so a tracker clears the last fix. Flag-on iPad omits the keys.
- Tracker first_sighting: Android sends no telemetry object. Flag-on iPad matches that. Later sightings still carry heading, ground speed, and vertical rate when those values are finite.
- Remote ID decode: Android always converts raw direction and speed. Flag-on iPad keeps 361° and the 0xFF / 63 m/s sentinels as numbers. Flags-off iPad still reports those as missing.
- Photo-clue payloads: flag-on uses the Android `PublishStoredPhoto` field set. iPad flags-off still sends `updated`, `marker-size`, `marker-visibility`, `heading`, and link style fields.
- MediaMTX logs: flag-on parse uses the Android handoff and suppress-stop rules, unwraps JSONL `message` envelopes, and keeps the publisher connection id on start/stop events so the iPad event type still matches.

### 2.7.0 — build 504 (December 31, 2026): Android `versionCode` 504; Apple `CURRENT_PROJECT_VERSION` 504 (Debug and Release). An engine estimate and its search ellipse draw only after the 2-sigma semi-major is 100 m or less, including the focused source, and hide again only above 110 m. Provisional fits use the same 100 m display cap. The engine cap stays 160 m. While Submit Clue or other text entry is open, video thumbnail refresh pauses and map overlay redraws slow to once a second.

### 2.7.0 — build 503 (December 31, 2026): Android `versionCode` 503; Apple `CURRENT_PROJECT_VERSION` 503 (Debug and Release). Provisional BTRX ellipses draw only after the ray-fit gates and only while the 2-sigma semi-major is at most 160 m. A source with no engine estimate and no gated fit shows a direction cue and no circle.

### 2.7.0 — build 502 (December 28, 2026): Android `versionCode` 502; Apple `CURRENT_PROJECT_VERSION` 502 (Debug and Release). Incident-map BTRX searcher filtering classifies sources into three tiers, can hide likely team signals, and can push a 15-minute session ignore to Drone Pod firmware 0x0120. Multi-drone LOB relay uses r2c-tracker only when an incident map is loaded and more than one BTRX peer is active. Standalone / no incident map keeps single-drone BTRX and does not send BTRX tracker traffic.

### Unreleased — build 484 (December 14, 2026): Android and Apple. The BTRX readiness strip and map status chip stay hidden until a Desk Pod is set up, detected, and accepted this session (Yes, or a USB debug link) or the link is READY (USB pause still counts as up). After that link has been READY and then drops, the desk_link fail reads "Desk Pod link lost. Reconnecting...". A Drone Pod HEALTH in the connect backlog still supplies the paired pod's build number. When that build is older than the bundled firmware, the Desk Pod screen, status sheet, and (when the strip is not already a fail) the map strip show "Drone Pod firmware 0xNNNN – update to 0xNNNN available". Nothing is downloaded or flashed.

### Unreleased — build 482 (December 14, 2026): Android `versionCode` 482; Apple `CURRENT_PROJECT_VERSION` 482 (Debug and Release). The BTRX readiness strip stays hidden until a Desk Pod is set up and has been found or a connection has started this session. While that link is ready and the Desk Pod's firmware build is older than the bundled build, the Desk Pod screen and status sheet show a non-pink update-available notice. Nothing is downloaded or flashed.

### Unreleased — build 480 (December 13, 2026): Android `versionCode` 480; Apple `CURRENT_PROJECT_VERSION` 480 (Debug and Release). The camera footprint uses DEM AGL (the same height the altitude panel shows) and falls back to height above takeoff only when that AGL is missing; it stays hidden only when neither height is positive. Footprint and accuracy-ring skips are logged without coordinates. A target record older than the gap between reports no longer clears Drone Pod mutes as a restart.

### Unreleased — build 479 (December 13, 2026): Android `versionCode` 479; Apple `CURRENT_PROJECT_VERSION` 479 (Debug and Release). A BTRX accuracy ring is titled `BTRX range:` plus the map label and the radius in the current length units, its description names the clue, and the Shape is posted into the same CalTopo folder as that clue. BTRX clue accuracy lines use that same length preference. The radius stays stored in metres.

### Unreleased — build 478 (December 13, 2026): Android `versionCode` 478; Apple `CURRENT_PROJECT_VERSION` 478 (Debug and Release). A published BTRX clue also posts one CalTopo accuracy ring, a closed Shape at the raw ±2σ titled in feet, on the same map and through the same signed request as a clue marker. Unknown accuracy and a local-only clue skip the ring. The iPad recording warning restarts its 10 s grace when recorder preparation finishes, and a stream that is recording drops only its own "Video is not being recorded" prompt.

### Unreleased — build 477 (December 13, 2026): Android `versionCode` 477; Apple `CURRENT_PROJECT_VERSION` 477 (Debug and Release). The top focus panel is gone; Focus and Clear focus stay on the label dialog and each signals-list row. Map labels are one line — category icon, name, dBm and trend — spread onto outer rings when a cluster is tight, with a leader when the fix is within 50 ft. The name is the advertised name, else maker and category, else the @/# id; the model suffix stays on the list and the dialog. A known category orders list rows and map labels. HEALTH link age 0xFFFF reads "no cable frame in 3 s". A label with a drawn estimate can submit a clue through the existing clue store (generated card, current flight, in-session accuracy ring); no flight means nothing is saved.

### Unreleased — build 476 (December 12, 2026): Android `versionCode` 476; Apple `CURRENT_PROJECT_VERSION` 476 (Debug and Release). A quiet source continues on one clear new address of the same class, keeping its label and track. The pod-boards warning clears when the port board reports. Bundled Bluetooth SIG tables and a device category sit beside the maker.

### Unreleased — build 475 (December 12, 2026): Android `versionCode` 475; Apple `CURRENT_PROJECT_VERSION` 475 (Debug and Release). A source that goes quiet lists up to two likely replacement addresses, ranked by time, signal strength, and report rate. Focus moves only when that row is tapped. Pinpoint keeps those rows audible until one is chosen.

### Unreleased — build 474 (December 12, 2026): Android `versionCode` 474; Apple `CURRENT_PROJECT_VERSION` 474 (Debug and Release). The IMU readiness check follows Drone Pod HEALTH. A stale attitude sample no longer shows "IMU not answering".

### Unreleased — build 473 (December 11, 2026): Android `versionCode` 473; Apple `CURRENT_PROJECT_VERSION` 473 (Debug and Release). While Pinpoint is open, other fresh sources are temporarily muted in the Drone Pod's spare slots and restored when Pinpoint ends.

### Unreleased — build 472 (December 11, 2026): Android `versionCode` 472; Apple `CURRENT_PROJECT_VERSION` 472 (Debug and Release). Sources older than 60 s leave every list; a Desk Pod backlog does not refresh last-heard; list order stays until Refresh.

### Unreleased — build 471 (December 11, 2026): Android `versionCode` 471; Apple `CURRENT_PROJECT_VERSION` 471 (Debug and Release). BTRX logs omit coordinates.

### Unreleased — build 470 (December 11, 2026): Android `versionCode` 470; Apple `CURRENT_PROJECT_VERSION` 470 (Debug and Release). Pod clock uses aircraft SYNC_PPS when TIME_PONG reports pps_ok.

### Unreleased — build 469 (December 10, 2026): Android `versionCode` 469; Apple `CURRENT_PROJECT_VERSION` 469 (Debug and Release). Nearby Signals and Pinpoint render from seen signals when there is no bearing snapshot.

### Unreleased — build 468 (December 10, 2026): Android `versionCode` 468; Apple `CURRENT_PROJECT_VERSION` 468 (Debug and Release).

### Unreleased — build 467 Pinpoint and bulk mutes (December 10, 2026)

- **A.** Android Nearby Signals: a Pinpoint button beside Mute… opens a strongest-first picker (muted, focused, own, and new tags, port/stbd RSSI, heard-ago); a row's ⋯ menu has Pinpoint this. The panel shows the left/ahead/right arrow, a 10-bar graph, port/stbd/Δ, the turn tag, and Close. Selecting a muted source unmutes it first. When a category rule is on, the inspection line is `Bulk mutes: … (N sources)` and `· M app-only` only for mutes not yet MUTE_ACK'd; tapping it opens Mute…. User-visible labels are Mute…, Mute Apple, Mute Samsung, Mute chargers, cameras and appliances, and Mute the others. Apple UI and the 467 version counters are unchanged in this pass.

### Unreleased — build 466 Mute and Focus (December 10, 2026)

- **A/D.** Android (`versionCode` 466) and Apple (`CURRENT_PROJECT_VERSION` 466): Nearby rows, the map ellipse sheet, and the new-signal card use Mute and Focus; "Mute all except this" is a session mute; Restore ignored is gone; the summary is `Signals: active N, muted N`. Capacity text is 32 at HEALTH build_hash >= 0x0110, 8 when the build is known and older, and no number when the build is unknown.

### Unreleased — RC-40 signals list, ignores, and label taps (December 7, 2026)

- **A.** Android (`versionCode` 460, `versionName` 2.6.1) and Apple (`CURRENT_PROJECT_VERSION` 460): the signals list sorts with the existing rank (heard in the last 5 s by RSSI, then older by most recent) and stays in that order until **Refresh**. New sources append. Sources that age out stay in place, greyed, until Refresh. Closing the list and opening it again sorts from scratch. Row actions are **Dismiss** (session hide of that source key only), **Focus**, and overflow **Ignore (save)**. Android keeps **Ignore all except this** in that overflow.
- **B.** Both: the collapsed summary is `Signals: active N, ignored M`. Ignored counts only sources that are not superseded and were heard within 120 s. When saved ignore rows exist, a separate `· K saved` control asks `Restore saved ignores?` and **Restore** clears the saved rows. Tapping the summary text still opens the list.
- **C.** Both: a saved ignore row matches only when its src id is non-zero and equal, and when it also stores a logical id that logical id must match. Logical-only rows stay stored and never match. An iOS row with an address still matches that source key. Hiding a source logs `BBIGN hidden src=<srcId> logical=<logicalId> by=row:<token>` or `by=rule:<id>` once per key and reason.
- **D.** Both: a tap on a map label (offset make/model label or the centered search-ellipse label) opens the source actions sheet for that bearing-layer key. The sheet lines are the ellipse name, trend and RSSI, and report count. **Dismiss**, **Focus**, and **Ignore (save)** match the list. A missing or superseded source shows `Source no longer heard`.

### Unreleased — RC-39 map declutter (December 7, 2026)

- **A.** Android (`versionCode` 459, `versionName` 2.6.1) and Apple (`CURRENT_PROJECT_VERSION` 459): when the Desk Pod and Drone Pod are connected and reports are ignored, the map chip is `BTRX: Ignoring reports`. Tapping it offers `Enable reports` (the Scan/Ignore control) or `Not now`, which hides the dialog only. The "No reports from the Drone Pod…" sentences and the "no Drone Pod reports" banner are not shown in that state. Other readiness text stays.
- **B.** Both: bearing rays, the "strongest here" marker, the right-side BTRX alert stack, and NOTAM panels while BTRX is running start off (`BtrxRc39Display` flags). Source ellipses and make/model labels stay. Tapping a label or ellipse offers `Ignore / Mute` and `Focus`. `Cancel` hides only.
- **C.** Both: the signals list starts hidden behind `Signals: active N, ignored M`. While the list is open, row order is frozen: vanished rows drop, new rows append, and a reopen sorts again.

### Unreleased — RC-38 stale firmware and Scan/Ignore reach (December 7, 2026)

- **A.** Android (`versionCode` 458, `versionName` 2.6.1): paired Drone Pod build evidence is `BtrxPodBuild` (`UNKNOWN`, `OLD`, `OK`). It goes stale after 150 s and clears when the Desk Pod link leaves READY, on unpair, repair, or a different pod. A stale or missing build does not fail readiness `firmware` and does not keep the "too old" latches. SRC_REPORT and NEW_SIGNAL are processed even after an older HEALTH. Apple `CURRENT_PROJECT_VERSION` is unchanged in this pass.
- **B.** `BtrxScanGate` explains an empty Scan list (`DESK_NOT_CONNECTED`, `NO_POD`, `POD_TOO_OLD`, `WAITING`, `READY`) and never disables the Scan/Ignore control. The status sheet row is `New signals: Ignore / Scan`. The hint log is `BBUI scan_gate state=<STATE> build=<0x%04x|none> reason=<hint|->`.

### Unreleased — RC-37c counts and protect_id (December 7, 2026)

- **A.** Android (`versionCode` 457, `versionName` 2.6.1): SRC_REPORT records are 6 bytes, `14 + 6n` with n = 0..33. A count of 0 with a real RSSI is stored as no reading and logged once per src id per side per link. GATTQ_CFG is always 6 bytes; `protect_id` is the steering target or 0xFFFF, resent on change at most once per 2 s, and at once on reconnect or pod restart. `allow_target` stays unset. A 5-byte GATTQ ack is still accepted; 7 or more bytes carry `protect_id`; 6 bytes are rejected. SIGNAL_ACK stays 51 pairs. Apple `CURRENT_PROJECT_VERSION` is unchanged in this pass.
- **B.** Shared C engine ABI 8 (`apple/Sources/CBtrxBearing`): `parse_src_report` uses the same 6-byte records and sanitizes a 0-count side. `hits_port` / `hits_stbd` are the nibble counts. A count of 1 on one side only stays gated. `parse_steer` remains for replay.



- **A.** Android and iOS (`versionCode` / `CURRENT_PROJECT_VERSION` 456, `versionName` 2.6.1): the live path is SRC_REPORT 0x7D, NEW_SIGNAL 0x7E, SIGNAL_ACK 0x79, MUTE_ACK 0x7F, and GATTQ_CFG 0x7A. DETECT 0x70, STEER 0x73, DETECT2 0x78, GATTQ_GET 0x7B, and GATTQ_RES 0x7C are retired. A paired pod older than 0x0111 is "Pod firmware too old" and its reports are not used.
- **B.** Shared C engine ABI 7 (`apple/Sources/CBtrxBearing`): `btrx_bearing_push_src_report`, a 128-entry signal map, `no_bearing` on age 255, and pitch weight (full to 35°, 0.5 at 55°, gated above). Inbox and pending rings are 512. `parse_steer` remains for offline replay.
- **C.** The app picks the steering target. STEER_MUTE ops 0–2 wait for MUTE_ACK. Device-info strings stay in memory and are not logged. "Read device info" defaults on; "Include private addresses" defaults off. GATTQ_CFG never sets ALLOW_TARGET.
- **D.** Android RC-37b (versionCode stays 456): MUTE_ACK parses the first 7 bytes of a longer payload. 0x0111 gattq and cable require 70 bytes; a zero cal tail is not a BNO055. SIGNAL_ACK live split is 51 pairs. Link health before a report is `Pod attitude: no report yet.` Android and iOS match.

### Unreleased — RC-36c DETECT2 time, TIME_PONG debug, extras by src_id (December 6, 2026)

- **A.** Android (`versionCode` 455, `versionName` 2.6.1): mute cap stays 32 at HEALTH `build_hash` >= 0x0110 and 8 when the build is older or unknown. The saved ignore list stays 32 (`BTRX_FILTER_MAX`), separate from the RAM mute table. STEER is not given a mute count. Android and iOS match.
- **B.** Android: DETECT2 sample time is `window_end + pod offset − age` when `offset_source` is TIME_PONG (uncertainty `max(err, 400)` ms) or the arrival minimum (`max(err, 2000)` ms). With no offset it is arrival − 1250 ms − age (uncertainty 4500 ms). The pose gate is `max(2 s, uncertainty)`. Yaw over that uncertainty interval adds sigma and drops the ray above 45°. The 15° span gate remains. `BBELL` may append ` unc_ms=<n>` after `d2=<n>`. Android and iOS match.
- **C.** Android: a STEER extra (src_id, no MAC) and a DETECT2 record with the same hashed src_id share one ellipse book. `TIME_PING` and `TIME_PONG` are always logged at debug. An accepted pong logs `BBCLOCK src=pong t1=<us> t2=<pod_ms> t3=<pod_ms> t4=<us> rtt_ms=<n> offset_ms=<n>`. An ignored pong logs `BBCLOCK src=pong ignored reason=unknown_seq|stale|rtt src_id=- ping_seq=<n>`. `BBv1 S` stays behind lag trace. Android and iOS match.

### Unreleased — RC-36b mute cap, saved own-aircraft, DETECT2 rays, backlog POD_KEYS (December 6, 2026)

- **A.** Both (`versionCode` / `CURRENT_PROJECT_VERSION` 454, `versionName` 2.6.1): pod mute cap is 8 through build 0x010F and 32 from build 0x0110. A refused add teaches a lower cap for that pod until the pod or build changes.
- **B.** Both: HEALTH `exclude_flags` bit 0x10 is `dji-own` in the log and "an own aircraft" in the Desk Pod sentence. A DJI own-aircraft match is saved with STEER_MUTE op 3 after three reports over at least 3 s. FILTER_ACK ok=0 falls back to op 1 and retries op 3 every 30 s. Bit 0x10 or "Not mine" sends nothing. Undo sends op 4 with that src id.
- **C.** Both: DETECT2 port/stbd RSSI becomes an ellipse ray with the engine's RSSI-to-ray constants. A roll past 45° is unknown (correction 0), the same as a saturated roll. DETECT2 rays use a wider sigma and count as half a ray. `BBELL` appends `d2=<n>`.
- **D.** Both: when the connect backlog drains, one more POD_KEYS request goes out unless a live table, empty or not, was already applied (`pairing: POD_KEYS re-request after connect backlog`). An empty table still does not block adoption from confirmed HEALTH.

### Unreleased — RC-36 listen chip, ellipses, own-aircraft mute, pod adoption (December 6, 2026)

- **A.** Android (`versionCode` 453, `versionName` 2.6.1): every launch starts in Ignore. One Scan/Ignore chip replaces the banner and the segmented control. Reports during Ignore never reach the bearing engine. Scan resets engine sources, the panel queue, and provisional ellipses. User ignores, own aircraft, and pod mutes stay.
- **B.** Android: the new-signal panel is hidden while a signal is focused (`SCAN · +K new` on the chip). Phone width is under 600 dp (bottom card); tablet is the right-hand card. The close control is ×. Unfocused search ellipses are app-side least squares, stay past 8 s, dim at 60 s, and drop at 10 min.
- **C.** Android: a pod-accepted mute is not removed for silence. A loud `DJI …` source with DJI telemetry is `prio=own`. A full mute table is debug only (`BBMUTE full`). An empty POD_KEYS table does not block adoption from confirmed HEALTH, and a matching saved hint adopts on the first live frame. Pairing lines are debug. The map heading caption is gone. Android and iOS match.

### Unreleased — RC-35 Scan/Ignore, new-signal panel, trend, DJI heading, search ellipses (December 6, 2026)

- **A.** Android (`versionCode` 452, `versionName` 2.6.1): session Scan/Ignore. Ignore suppresses cues and keeps logging. It does not pod-mute and does not remember a source that arrived during Ignore. Scan shows that source on the next report. Row Ignore, rules, and launch/own mutes are unchanged. Banner: `BTRX IGNORING · N broadcasts from M sources`.
- **B.** Android: the 4 s new-signal toast is a panel that stays until Focus, Ignore, or Dismiss. Dismiss hides the card only. Trend arrows (±3 dB over 3–8 s) are on the list, the panel, and the focus chip. Untrusted IMU uses DJI SEI camera yaw and a trend-first where-next line (`heading_src=dji_sei_cam`, `BBHEAD` about 1 Hz).
- **C.** Android: filled search ellipses in `BtrxBearingMapOverlay`, including estimates wider than the ±50 m slider and a large provisional ellipse before a fix. Android and iOS match.

### Unreleased — RC-34 live cues, mute-table overflow, Samsung quiet line (December 5, 2026)

- **A.** Both (Android wired; iOS twin still to land): a source is hidden as muted only when the app asked (own, user, row ignore, category rule, or launch). STEER bit 5 and a full 8-slot mute table do not hide a new detection. Overflow of a requested mute stays "muted in the app only" with the existing full-list warning. Debug: `BBMUTE keep src=<id> bit5=1 asked=0`.
- **B.** Both: live rays, the "strongest here" marker, and the signals-list "strongest" tag use the last 5 s. A ray is grey from 5 s to 8 s and dropped after 8 s. A focused source that is quieter than 8 s keeps its name and Clear focus, and the where-next line is the short went-quiet sentence. The 8-report ellipse gate is unchanged and is not required for a rough direction.
- **C.** Both: app-side Samsung 0x42 linking refuses two public addresses and overlapping hears. A confirmed link logs `BBLINK app L=<id> Samsung/0x42 old=<short> new=<short> conf=<n> reason=short_burst`. Device labels stay inside what the radio fields support (`Samsung device` for an unnamed public 0x42).

### Unreleased — RC-33 flight screen, recording start, IMU dropout hold (December 5, 2026)

- **A.** Android: recorder preparation runs on `mediamtx-recorder-prep`, not behind leftover recovery on `mediamtx-recording-sync`. Quit waits for both. `recordingStagingDirOrTemporary` does not take the remux monitor.
- **B.** Both: after the 10 s recorder grace, `recorderPreparing` is `RECORDER_STARTING` ("Recording is starting: the app is still preparing recording storage. This video is not saved yet; it will record automatically when ready.") with no spoken prompt. When preparation has finished and the root is still missing, `RECORDER_NOT_READY` is "Recording storage could not be prepared, so this video is not being saved. Check Manage Storage."
- **C.** Both: a known-good IMU and known-true mount hold `imu_ok`, mount, and the uncalibrated roll sentence for 10 s. Recovery inside the hold logs `BBREADY hold imu_ok dropout <n> ms`. An explicit not-calibrated result is never held.
- **D.** Both: one BTRX chip opens a "BTRX status" sheet. The flight screen has no advisory banner. A one-line fail strip can be dismissed per id for 5 minutes. The grey "Bearing layer:" line stays only when that cause is not already a fail. New signals are a 4 s toast at most every 20 s. The signals list is the left-edge panel from the focus-chip slot (320 dp, half height), hideable for the session. Row ignores and the five hide rules persist under `btrx.ignore.` Pod mute slots: own, then row ignores, then rule-hidden, then user, then launch, still at most 8. Google service UUIDs 0xFE2C, 0xFEF3, and 0xFCF1 are not checked against a SIG table in this repo.

### Unreleased — RC-32 BTRX in-flight roll, compass trust, calibration card (December 5, 2026)

- **A.** Both: `imu_roll` is an advisory `pod roll ignored` when the mount is calibrated and the aircraft is airborne (AGL at least 3.0 m, landing hold 10 s below 1.0 m, stale after 60 s). On the ground with a calibrated mount it fails with the ground sentence. The "IMU not calibrated?" sentence remains only when the mount is not known calibrated. The map chip is `BTRX: pod roll ignored` or `BTRX: compass disturbed` while airborne and otherwise ready; on the ground a compass advisory leaves `BTRX ready`. Advisories with no fails use the title `BTRX advisory`.
- **B.** Both: `BBATT` at about 1 Hz (`air_att=none`; gimbal pitch and gimbal roll from DJI SEI tag 4; no airframe roll or pitch). Link health: `Pod attitude: roll <r>° pitch <p>° (age <n> s). The DJI stream carries no aircraft roll or pitch to compare.`
- **C.** Both: `imu_compass` fails only when the compass is not saved. Live trust is ORIENT only (40% field test, 10 s / 5 s hysteresis, unknown after 30 s) and is the advisory `imu_compass_live`. HEALTH `hdg_q` does not feed it.
- **D.** Both: mount calibrated follows the freshest ACK, HEALTH, or STEER bit 6 by arrival time. The card button is `Calibrate IMU` or `Start compass session` by the RC-32 rules. The Before-flight rows, compass progress text, `Stop without saving`, and the stop confirm are the same strings. `BBUI tap` / `BBUI disabled` / `BBUI enabled` are debug. `BBREADY`, `BBMUTE`, and `BBDRAW` are debug; `BBDRAW` no longer drops lines because of a `Long.MIN_VALUE` age overflow.

### Unreleased — RC-31 BTRX pre-flight readiness (December 5, 2026)

- **F.** Both: `BtrxReadiness` warns before flight when the Desk Pod link, Drone Pod pairing, firmware, IMU, roll, aircraft heading, active scan, pod mutes, STEER reports, LoRa, the board cable, the pod clock, or a BNO055 compass is not ready. Same check ids (`desk_link`, `pod_pair`, `firmware`, `firmware_old`, `desk_firmware`, `imu_ok`, `imu_mount`, `imu_remount`, `imu_roll`, `heading`, `scan`, `mutes`, `link`, `link_weak`, `cable`, `clock`, `imu_compass`), strings, `BBREADY` lines, badge (`BTRX ready` or `BTRX: <first fail short>`), and session dismiss of the map banner. The Desk Pod card is not dismissible and is where the pilot fixes it. Unknown checks in the 3 s grace after pair are not fails; advisories do not block ready. Nothing blocks takeoff, arming, recording, or the link. The RC-30 status-line roll sentence is replaced by the `imu_roll` text. Firmware gaps (no STEER_MUTE ack, Drone Pod HEALTH often missing, STEER bit 6 is mount-only, no pod-ready bit) are in `docs/btrx/BEARING-LAYER-spec.md` (RC-31).

### Unreleased — RC-30 pod mutes, roll trust, labels, recent sources, direction cue (December 5, 2026)

- **A.** Both: app mutes (own aircraft, user, launch) are sent to the paired Drone Pod as STEER_MUTE op 1/2, at most 8, op 0 on reconnect or pod restart. Same planner rules, warning strings and `BBMUTE` lines. Firmware still has no ack or list readback and only 8 slots.
- **B.** Both: when the engine reports `roll_distrusted`, the BTRX status line uses the RC-32 roll sentence (flight advisory, ground fail, or the uncalibrated "IMU not calibrated?" sentence). Heading value is unchanged (camera yaw minus 90). `BBHDG` at 1 Hz and `BBDRAW` at each snapshot (≤ 1 Hz per source, skipped when unchanged). The RC-30 sentence `Drone Pod roll looks wrong (IMU not calibrated?): roll ignored for bearings.` is replaced.
- **C.** Both: clear own-aircraft matches auto-resolve for the session (no saved-list op 3) with a 10 s Undo note; banner × dismisses for the session. One label helper (advertised name, 20 characters, `#2` by first heard). Sources-dialog tags stay one line and scroll. Show leaves own and own-suspect muted and does not move focus onto a source it just revealed.
- **D.** Both: a Recent list (last heard 120 s, or first heard within 3 min) at the top of the Focus picker and the sources dialog, and one sticky `New:` chip for 60 s after the newest eligible source was last heard.
- **E.** Both: the focus chip's second line is a direction cue from the latest ray and the current heading when there is no valid estimate (`Direction: …`, ambiguous front/back, or `No direction yet: …`), including `need ~k more reports`. The same text is the BBDRAW `cue=` field. Ellipse and ray drawing are unchanged.

### Unreleased — Stream double-tap opens the BTRX panel (November 25, 2026)

- Both: a double tap on the primary or full-size stream opens the Desk Pod
  panel when the Desk Pod is connected (same panel as a double tap on the map).
  It does nothing when BTRX is not connected, and it never fires on the compact
  PiP. Clue capture is only the camera icon; the old double-tap clue snapshot
  is gone (`streamDoubleTapOpensDeskPod`, StreamTileChrome). Single tap, long
  press, pinch and pan are unchanged.

### Unreleased — BTRX telemetry follows the primary window (November 23, 2026)

- Both, same rule (`BtrxTelemetryRoute`, test-fixtures/btrx/telemetry-route.tsv): BTRX
  telemetry is always shown while BTRX is enabled, on the primary window only: the bearing
  layer when the map is primary, the steering card when the stream is. Full-screen map or
  stream (PiP inset or not) is primary; in a split the larger pane is, and the other has to
  reach 55 % to take over (holds between 45 and 55 %; an exact tie with nothing to hold is
  the map). The compact stream PiP and an inset map never show it.
- Removed: *Show steering overlay on the stream*, the card's **Hide** and the *BTRX hidden*
  chip, and *Show bearing layer on map*. The saved overlay choice (Android `steer_overlay_shown`,
  iPad `btrx.steer_overlay_shown`) is deleted at launch. A failed layer start offers only
  **Try again**. The Desk Pod screen's Steering section shows the read-only line
  *Telemetry shown on: Map (primary view)* / *Stream (primary view)*.

### Unreleased — BTRX STEER gyro yaw, format 2 (November 19, 2026)

- Both (nothing goes to CalTopo; not in release notes): parse STEER extension
  format 2 (firmware 0x010C, btrx 0b604f8) in `bb_steer.c`, `BtrxProtocol.kt`
  and `BtrxProtocol.swift`. Format 1 (28+6n bytes) is unchanged; the pod falls
  back to it when the yaw is more than 1 s old. Shared vectors in
  `test-fixtures/btrx/steer-format2.tsv` (16 cases: 0/1/2 extras, t_off_ms
  unknown, wrong lengths, format 1).
- Session / BTRX logs: every STEER that carries yaw appends machine-readable
  `ext_format=2 yaw_x10=… yaw_fixed_x10=… turns=… bias_z_mdps=… t_off_ms=…
  sample_ms=… yflags=0x…` fields, plus a `Btrx gyro_yaw …` line (arrival,
  window_end, sample time, bias, turns, flags, and the latest SEI sample if
  one has been seen). `Btrx sei_yaw t_ms=… yaw_true_deg=… stream=…` lines are
  written at up to 10 Hz from DJI SEI true-north yaw.
- Analysis: `tools/btrx_yaw_drift.py` interpolates SEI yaw to each pod sample
  time, unwraps both, subtracts the first offset, and writes CSV + PNG (drift
  slope in deg/min on the longest still/hover stretch; per-turn jumps for gyro
  scale error). `convert_yawtest.py` and the BBv1 R-line replay pass
  `ext_format` through and do not assume it is 1.
- Evidence: host C tests 436 checks, 0 failures (Release and ASan/UBSan);
  Android unit tests 2,747 (1 skipped, 0 failed); Swift 566 XCTest + 884
  swift-testing, 0 failed; iOS Simulator Debug build succeeded (not
  installed). Version not bumped. Local only, not pushed.

### Unreleased — BTRX bearing map layer (November 13, 2026)

- Both, Developer Tools > BTRX > "Bearing map layer" only (nothing goes to
  CalTopo): shared C11 library `CBtrxBearing` (`e23986fd`; Android CMake
  `libbtrx_bearing.so`, iPad SwiftPM target), Android boundary and osmdroid
  overlay (`9970eebe`), iPad boundary and MapKit overlay (`53593f83`). Same
  inputs (paired Drone Pod STEER incl. backlog and 0x0103 extras, TIME_PONG,
  Desk/Drone Pod HEALTH incl. 0x0104 `phone_lost`; DJI aircraft yaw and RID
  position + AGL of the "Drone Pod is on this drone" stream), same 200 ms tick
  and TIME_PING schedule, same controls, labels and order, same tap rules
  (markers win; shading wins over assignments; double tap zooms; inset maps no
  taps) and the same "BTRX sources here" panel (show/hide rows, Mute all,
  Unmute all, Done).
- Harmless native differences: position source (Android local track listener
  with fix time; iPad RID track view model with receive time) and the double-tap
  mechanism; see `docs/btrx/BEARING-LAYER-spec.md` section 12.
- Evidence: host C tests 217/217 (Release, ASan/UBSan, TSan); Android unit
  tests 2,576 (1 skipped, 0 failed; was 2,563); Swift 473 XCTest + 860
  swift-testing, 0 failed (was 465 + 860); iPad Debug device build succeeded
  (not installed). Bench with firmware 0x0103/0x0104 still to do.

### 2.6.0 (445) — DJI camera yaw documented as aircraft nose yaw (November 12, 2026)

- Both (shared `native/R2CDJICameraTelemetry.h`): `azimuthDegrees` is documented as the
  camera yaw, tag 4 bytes 3–6, signed degrees × 1e7; on the Matrice 4TD it equals the
  aircraft nose yaw (the camera's yaw only changes by yawing the aircraft; 2026-11-12
  20:18 PT indoor yaw test: +358.7° clockwise and back, the only SEI field that follows
  yaw). The misleading "nine attitude angles" comment is corrected: [0] yaw (scaled wrong
  there; use `azimuthDegrees`), [1] likely gimbal roll (scale unconfirmed), [2] gimbal
  pitch, [3..5] split N/E/Down words, [6..8] home point.
- New read-only aliases, same rule as the existing helpers (raw − 90, normalized, true
  north): C `R2CDJIAircraftYawTrueNorthDegrees`, Android
  `DjiCameraOrientation.aircraftYawTrueNorthDeg`, iPad
  `OperationalClueGeometry.djiAircraftYawTrueNorthDegrees`. No existing field name, value
  or caller changed. Tests use the yaw test's raw words (38.79 → 308.79 true; the ±180
  crossing 178.22/−179.47 → 88.22/90.53): native `R2CDJICameraTelemetryTests.c`, Android
  `DjiAircraftYawTest` (3), iPad `DjiAircraftYawTests` (3). Indoors the "about north"
  start read 308.8° true (Ken: indoor metal); an outdoor landmark check is pending.

### 2.6.0 (445) — BTRX moved to Developer Tools (November 12, 2026)

- Both: BTRX is no longer in the main menu; it opens from **Settings > Developer
  Tools > BTRX** until the pod is at least tentatively working (Android: a BTRX button
  under Proximity Pairs in the Developer Tools dialog, 59cd7f8a; iPad: a BTRX section at
  the top of `AppleDeveloperToolsView`, which presents `DeskPodView` as a sheet using the
  `\.btrxDeskPod` environment center). The BTRX pane itself is unchanged: the Learn more
  link, the Desk Pod link and the steering overlay keep working. Tests: Android
  `BtrxDeskPodModelTest.btrxOpensFromDeveloperToolsNotTheMainMenu`, iPad
  `BtrxDeskPodModelTests.testBtrxOpensFromDeveloperToolsNotTheMainMenu` and
  `MainMenuUITests` (BTRX must not be in the main menu). Bench docs now say
  Settings > Developer Tools > BTRX. Built, not installed.

### 2.6.0 (445) — Android: clean shutdown on a Recents swipe (November 12, 2026)

- Android: swiping the app away from Recents now runs the full clean shutdown
  (CalTopo markers and map close, tracks archived, state saved, session log closed
  with its final card copy, MediaMTX stopped) before the process ends (00125ce0).
  `ScanningService` is `stopWithTask="false"`; its `onTaskRemoved` (or the activity's
  `onDestroy`, whichever comes first) starts `TaskRemovalShutdown`, which runs the
  steps on worker threads and releases the foreground service when done or after
  5 s. Before this, Android stopped the services and killed the process about 0.5 s
  after the swipe, so no shutdown step ran (seen on the A5 at 19:11:37 PT). Quit is
  unchanged. Also: `screenLayout` added to R2CActivity `configChanges`, so freeform
  window changes no longer rebuild the screen. Tests: `TaskRemovalShutdownTest` (6).
  iPad: not changed here; its app-switcher termination path was not reviewed in this
  change. Built, not installed; needs a swipe test with a CalTopo map connected.

### 2.6.0 (445) — "Learn more about BTRX" link (November 12, 2026)

- Both: the first line of Menu > BTRX is a **Learn more about BTRX** link that opens
  https://rid2caltopo.com/btrx in the system browser (Android `ACTION_VIEW` from
  `DeskPodScreen`, 3b66cee0; iPad SwiftUI `Link` in `DeskPodView`, 5d22735e). Wording and
  URL live in `BtrxDeskPodText` on both (`LEARN_MORE`/`LEARN_MORE_URL`,
  `learnMore`/`learnMoreURL`). Tests: Android `BtrxDeskPodModelTest`, iPad
  `BtrxDeskPodModelTests.testLearnMoreLinkMatchesAndroid`. Built, not installed.

### 2.6.0 (445) — Session log no longer held open on the SD card (November 12, 2026)

- Android: the Log_ session log is written to app-private storage
  (`noBackupFilesDir/session-log-staging`) and copied to the Archive Dir file in
  batches (every 3 s, app stop, session end): open, append, flush, close, so no card
  handle stays open. A missing card keeps the bytes privately and catches up later;
  leftovers from a killed run are copied 15 s after the next start in the background.
  Card file contents are unchanged (83fa2fb0). Cause: on Nov 12 at 17:57 PST the A5
  Pro's MediaProvider crashed (OOM), the SD card unmounted and vold sent SIGINT to R2C
  for its open Log_ file.
- iPad: no change needed. `AppleDiagnosticLogStore` writes inside the app sandbox
  (`Documents/RID2Caltopo/FlightStorage/<day>/`); iPadOS has no removable Archive Dir,
  so there is no unmount that can end the app. OS difference, not a gap.
- Evidence: `docs/validation/2026-11-12-session-log-card-staging.md`.

### 2.6.0 (445) — iPad leftover recording recovery (November 12, 2026)

- Both now recover recordings an earlier run never finished. Android: snapshot staged
  fragments, start MediaMTX, normalize them on `recordingSyncExecutor` (1c366086).
  iPad: once per process after MediaMTX starts, raw UTC-named segments untouched since
  this recorder started (including UTC-date folders) go through the normal local-time
  rename, conversion and `recordFileCompleted` delivery on a background chain; no
  moov/media or conversion failure leaves the raw file in place, remembered so it is
  not retried; recorded time restored (96594dae, ebf79b6f).
- Evidence: `docs/validation/2026-11-12-ipad-leftover-recording-recovery.md` (four
  leftovers recovered on the iPad at 17:56 PST, including the 17:40:13 segment cut by
  the 17:42:50 install).

### 2.6.0 (445) — Stream startup: listener before housekeeping (November 12, 2026)

- Both, same rules: MediaMTX starts on a non-scanning storage estimate (live, last or
  persisted usage plus free space; 90% allowance; 1 GB reserve) with record settings
  written but held off; the retention sweep runs afterwards. Storage and capture switch
  recording via `PATCH /v3/config/pathdefaults/patch` (Android
  `MediaMTXRecordingReconciler`, iPad `MediaMTXRecordingReconciler` actor), not by
  restarting; a restart is only the fallback when `record=no` is refused after retries.
  Android 2458e465, iPad 74513db6.
- Android only: recorder prep is off the start path (2458e465); clue saves and the
  storage snapshot never wait on cleanup (0b761264); the FFmpeg bridge loads on a
  background thread at process start (7354bb68). iPad: no equivalent lock or
  main-thread native load.
- iPad: recording finalization runs on a serial background chain so stream lifecycle
  events are not queued behind normalize (97c9e380). Android already finalizes on
  `recordingSyncExecutor`.
- Evidence and estimates: `docs/validation/2026-11-12-stream-startup-housekeeping.md`.
  Not yet installed on either device.

### 2.6.0 (445) — BTRX steering: NO PORT, clue line, hide/show (November 12, 2026)

- Both, same logic and words: a STEER with port -128 and IMU-ok clear
  (`Steer.portBoardSilent`: pod B off the board link) holds the hint and arrow
  length and shows hint NO PORT with a gray vector; it used to count as heard on
  starboard only and gave a hard RIGHT (A5 bench, 10:45-10:47).
- Clue line on the overlay card and in the Steering section from STEER company_id
  and dev_class (`BtrxMakers`, SIG company ids checked against
  company_identifiers.yaml of Nov 10 2026; unknown ids as hex; *unknown device*).
- Hide/show the overlay card: **Hide** on the card, a toggle in the Steering section,
  a *BTRX hidden* chip on the tile to show it again; persisted (Android
  SharedPreferences `steer_overlay_shown`, iPad UserDefaults
  `btrx.steer_overlay_shown`). `BtrxSteeringTarget.tileOverlay`.

### 2.6.0 (445) — BTRX: one Desk Pod and one Drone Pod per app (November 12, 2026)

- Both, same words: *Pair another* and the inline *Forget* next to the paired pod are
  gone. With a Drone Pod paired the only action is **Replace Drone Pod**: a
  confirmation (*Replace Drone Pod?*, **Unpair and pair new** / **Keep current**), then
  `BtrxDeskPodModel.replacePairedPod()` unpairs it in the app and starts pairing.
  `startPairing()` does nothing while a pod is paired. *Forget this Desk Pod* is
  **Replace Desk Pod** with its own confirmation (**Forget and scan**).
- Pod side: btrx af2549e has no unpair message. The pod clears `confirmed` only on a
  PAIR_CONFIRM with confirm=0 that it accepts inside its own nod-opened pair window
  (nonce must match), or on a factory reset. The app sends nothing to the old pod;
  it stays confirmed with its pod_id and keeps sending, and the app ignores it.

### 2.6.0 (445) — btrx Desk Pod "report for duty" timing (November 12, 2026)

- Both, same logic and words: `BtrxClient.roleCheck(retried)` drives the link's
  ROLE_REPORT wait. The 10 s answer timeout (one retry) now runs from this
  session's ROLE_GET, which goes out after the connect backlog drains, instead of
  from connect; the old timer fired mid-backlog, so the retry's answer came back
  as stale backlog. A backlog still draining 30 s after config_complete is ended
  so ROLE_GET still goes out; no config_complete 30 s after want_config_id is
  reported. "Desk Pod confirmed" now says how long after connect it took.
  Android `BtrxBleLink.checkRole`, iPad `BtrxBleCentral.checkRole`.
- Android only (no iOS equivalent): the bond receiver is exported (the
  BOND_STATE_CHANGED broadcast comes from the Bluetooth process, so a
  not-exported receiver missed it on a Galaxy A5 Pro and the link sat out the 90 s
  bonding timeout), plus a 1 s bond-state poll as a backstop; and
  `requestConnectionPriority(HIGH)` while the config dump and backlog drain (the A5
  Pro got a 90 ms interval, about 180 ms per FromRadio read), back to BALANCED once
  the role is confirmed. iOS handles bonding itself and has no priority API.
- Both, logging: PAIR_REQ, PAIR_ACK, DESK_PAIR, ROLE_REPORT and IMU_CAL_ACK rx lines
  (`BtrxClient.ALWAYS_LOGGED` / `alwaysLogged`) and the model's `pairing:` and
  `imu cal:` lines are logged at debug, which shows at every app log level (at the
  default level the decoded IMU_CAL_ACK and every pairing step were hidden). New line
  `steer flags from !node: old -> new (imu_cal=yes|no)` whenever a Drone Pod's STEER
  flags change.

### 2.6.0 (445) — Main menu "Desk Pod" renamed "BTRX" (November 12, 2026)

- Both: the main menu item and the screen's title read **BTRX** (Android
  `BtrxDeskPodText.TITLE` and the MainScreen menu item; iPad
  `BtrxDeskPodText.title`, used by the ContentView menu button and the nav title).
  Inside the screen the pods keep their names (Desk Pod, Drone Pod). Code names
  (`DeskPodScreen`, `DeskPodView`, `BtrxDeskPod*`) unchanged. Bench docs now say
  Main menu > BTRX.

### 2.6.0 (445) — btrx Drone Pod IMU calibration (November 12, 2026)

- Both platforms, same logic and words: `BtrxImuCal.kt` / `BtrxImuCal.swift`
  (flow state machine), IMU_CAL (0x75) and IMU_CAL_ACK (0x76) in `BtrxProtocol`
  and `BtrxFrameLog`, STEER flags bit 6 (`Steer.imuCal`), build 0x0102 supported.
  Spec: btrx `steering-report` af2549e, firmware/PROTOCOL.md "IMU_CAL" and design
  doc §29.3. Desk Pod panel: new **Drone Pod IMU** section between *Pair drone
  pod* and *Steering* (Calibrate / Start starboard step with a 3 s countdown /
  Retry starboard step / Cancel calibration / Close / Check / Clear saved
  calibration, and a calibrated line from STEER bit 6 or the last ACK).
- Model (`BtrxDeskPodModel`): IMU_CAL to the paired pod's node with its pod_id
  (as STEER_MUTE, through the serialized sender); IMU_CAL_ACK counts only from
  the paired pod (live, node, pod_id 0 or paired) with the request's tag and op;
  tags 1..255; one request at a time; 8 s answer timeout; link loss fails a step
  in progress; forgetting or replacing the pod resets it. Cancel sends nothing.
- STEER src_id against firmware 7f17ac5 (stable src_id across clock-sync): no
  change needed. Colors, the hint restart, the arrow length and Mute key on the
  current src_id; nothing assumed a fresh id per window.
- Tests mirrored: state machine 18 Android / 19 iPad (the iPad adds a words
  check), protocol vectors 6 each (protocol.py `IMU_CAL_FRAME`,
  `IMU_CAL_ACK_PAYLOAD`), model 5 each.
- Evidence: Android unit suite; Swift package tests and the signed iPad debug
  build. Not installed on any device (Drone Pod board was being reflashed). Bench
  check per `docs/btrx/BLE-bench-test.md` section 7.

### 2.6.0 (445) — btrx steering arrow instead of words (November 12, 2026)

- Both platforms, same logic and geometry (`BtrxSteering.arrowGeometry`,
  `lengthFor`, `smoothLength` in `BtrxSteering.kt` / `BtrxSteering.swift`; tests
  mirrored, 35 each): the overlay's meaning moves from the word to a large arrow
  in the source's color. Up = straight, 45° = left/right, flat = hard turn, a
  second chevron = CLOSER, a U-turn arrow = FARTHER (turn around). LEVEL: gray
  arrow plus a wings-level badge; LOST: no arrow, slashed circle with a dashed
  ring; muted on the pod: crossed-out speaker badge. The word stays only as a
  small label and the accessibility label. Mark 132 dp / 132 pt (was 64).
- Arrow length = relative distance, from the original combined target vector
  (btrx design doc §17.2, Ken v0.6: long while weak, shorter as the signal
  rises; §41.2's first build had a fixed length). Sum signal = the stronger patch
  mean (peak if neither mean was heard); length 0 at -50 dBm or stronger, 1 at
  -100 dBm or weaker, linear in dB (log range) rather than §17.2's metres from a
  fixed P0, which would keep the arrow near its minimum for anything this
  receiver hears. §17.2 smoothing: EMA 0.3 per report, slew 10% of full scale per
  second (30 m/s of 300 m), held while faded/gated/LOST, restarted per source.
  Thresholds are [EST], to tune in flight test 2.
- Unchanged: 2 s fade, LOST at 5 s, hidden at 12 s, the tile pick, roll
  correction off by default.
- Evidence: Android unit suite and debug build; Swift package tests and the signed
  iPad debug build; installed on the A5 Pro and the iPad Pro 11-inch. Bench role
  check per `docs/btrx/BLE-bench-test.md` section 6.

### 2.6.0 (445) — btrx steering overlay (November 11, 2026)

- Both platforms, same logic (`BtrxSteering.kt` / `BtrxSteering.swift`, tests
  mirrored): STEER (0x73) from the paired Drone Pod (firmware 0x0101, btrx PR
  #18) drives a minimal overlay on live stream tiles, one circle and arrow in
  the source's color (Okabe-Ito, 8 colors, by src_id) and one word
  (LEFT/RIGHT/STRAIGHT/CLOSER/FARTHER/LEVEL/LOST) with the design doc section 41
  hysteresis. Tapping it sends STEER_MUTE (0x74) op 1 to the paired pod;
  "Clear mutes" (op 0) and the last STEER are in the Desk Pod panel. Shown only
  while a paired pod's link is up and STEER keeps arriving. Map unchanged.
- Placement: Android `StreamTile` video box, top center (camera button is center
  end, legend bottom start); iPad `AppleStreamTile.videoContent`, top center
  (requested-by label bottom leading, alert overlay top leading). Native drawing
  (Compose Canvas / SwiftUI Canvas), same shapes and sizes.
- BT RX review of the overlay, both platforms (btrx 4a68518, section 41.2): fade
  after 2 s without STEER; CLOSER/FARTHER from the peak slope against
  window_end_ms over 10 s (6+ reports, >= 0.5 dB/s and 2 standard errors, clear
  under 0.25 dB/s, gated and empty reports left out); one-patch reports are
  strong only with 2+ hits; roll slope 0.2 dB/deg with roll correction off by
  default (debug switch on the Desk Pod screen) until the bench roll check;
  window_end_ms going back resets steering (pod restart); the overlay only on the
  pod drone's tile, automatic with one live stream, else "Drone Pod is on this
  drone" on the tile (cleared when that stream ends; "Choose another drone" on
  the Desk Pod screen). Same pure logic (`BtrxSteeringTarget`) on both.
- Evidence: Android unit suite and debug build; Swift package tests and the
  unsigned iOS build. Board test: `docs/btrx/BLE-bench-test.md` section 6 (not
  yet run; left/right still to be verified on hardware).

### 2.6.0 (445) — btrx Desk Pod over Bluetooth, link health and pairing (November 11, 2026)

- Resolves the "Android only" difference below: the btrx Desk Pod link is now on
  both platforms over Bluetooth (Meshtastic phone API service). Owner decision,
  relayed by BT RX: build Android and iPad together.
- Both: Main menu > Desk Pod with the same sections, order and wording (shared
  text in `BtrxDeskPodText.kt` / `BtrxDeskPodText.swift`): Connect over Bluetooth
  (off by default), link state, Desk Pod role and firmware, link health (Drone Pod
  HEALTH, RSSI/SNR both ways, detections per minute, live and backlog counts) and
  Pair drone pod (tap button, nod twice, confirm, PAIR_ACK). Same timeouts, GATT
  queue, FromRadio drain, reconnect backoff and pairing rules; the unit tests are
  mirrored (`BtrxDeskPodModelTest.kt` / `BtrxDeskPodModelTests.swift`, and the
  protocol, client and GATT tests).
- Remaining planned difference: USB stays an Android-only debug link (an iPad
  cannot open a generic USB serial device), now opt-in behind "Use USB link
  (debug)" (off by default; the Desk Pod has no battery and may just be powered
  from the tablet). With it on, USB attach pauses Bluetooth ("Desk Pod is
  attached by USB; Bluetooth paused"); the iPad has neither the switch nor that
  state.
- BT RX review fixes, both platforms: backlog is the first Bluetooth drain after
  config_complete (ROLE_GET waits for it); backlog frames never update live
  health, RSSI or the Desk Pod's role; once paired only the paired pod's node is
  accepted; a pod that stops repeating PAIR_REQ is marked stale; ToRadio size
  limits for the 247-byte MTU; distinct heartbeats. iPad only: 90 s for the first
  PIN entry. Android only: USB sends ToRadio{disconnect} before closing.
- BT RX second review, both platforms: heartbeat nonces start at 2 and skip 0
  and 1 (nonce 1 makes Meshtastic broadcast node info over LoRa); a stale pod is
  revived only by the same pod, a different pod needs a new Desk Pod tap; a stale
  pod ends the flow when the Desk Pod window closes or 2 min after it was found;
  stale after 7 s; paired-node frames with an unexpected pod_id are counted and
  shown ("re-pair"); "No HEALTH from the paired Drone Pod for over 2 min;
  re-pair?" hint. Serial framing (Android USB debug; the Swift core matches for
  parity) treats the burst after config_complete as backlog up to the first
  300 ms quiet gap, then sends ROLE_GET.
- Native difference: Android bonds explicitly (createBond, PIN prompt from the
  app's request); iPadOS shows its own PIN sheet when the app enables
  notifications (an encrypted write to the FromNum CCCD), not on a first
  encrypted read; the iPad allows 90 s for it.
- Evidence: Android unit suite and debug build; Swift package tests and the
  unsigned iOS build. Board test plan `docs/btrx/BLE-bench-test.md` (not yet run).

### 2.6.0 (445) — btrx receiver, milestone 1 (November 11, 2026)

- Planned difference, owner decision (btrx brief section 15, decision 1):
  version 1 of the btrx Desk Pod link is Android only. An iPad cannot open a
  generic USB serial device; Apple follows once the Desk Pod has a Bluetooth
  link (btrx firmware work, not scheduled). Superseded by the Bluetooth entry
  above.
- Android: USB CDC-ACM link to the Desk Pod (usb-serial-for-android), the
  Meshtastic serial handshake on app port 256, every btrx frame decoded into the
  app log, and ROLE_GET to the Desk Pod. No UI. Host unit tests cover the brief's
  example frames, CRC and version refusal. Board test plan:
  `docs/btrx/M1-bench-test.md` (not yet run).
- Apple: no change. No public release-note claim beyond groundwork.

### In progress — full storage consolidation after 423 (October 25, 2026)

This work is incomplete and must not be installed on the populated tablets yet.
Both devices still have the verified build 423. The owner requests retained
Android operational data under Archive Dir and all significant storage categories
reported and manageable on both platforms. Temporary working files may use any
appropriate filesystem. A follow-up location-preference question is pending;
the original Archive Dir requirement remains the working assumption.

Current uninstalled work:
- Shared StorageAllocation models and tests distinguish physical free bytes from
  unused cache/flight allowances, without subtracting existing usage twice.
  Both parent and cache panels now expose used/maximum and the allocation estimate.
- StorageCategories and metadata-only inventory models cover caches, Local Maps,
  diagnostics/tracks/clues/video/review annotations, support, indexes, recovery,
  other retained files and temporary work. Management navigation is not fully wired.
- Android storage/VerifiedArchiveTree implements verified staged writes and
  recovery journals; four host fault/cancellation/conflict/path tests pass.
  DocumentArchiveTree uses batched child-document queries and worker-confined
  directory indexes to avoid quadratic per-file directory enumeration.
- OperationalStorage is a prototype: verified migration into Archive Dir,
  invocation workspace aliases, source-preservation checks, checkpoint generation
  manifests, upload chunk retention and deletion tombstones. Several writer,
  reader and deletion integrations still need completion and testing. Application
  startup is wired to the prototype; do not ship/install until it is qualified.

Outstanding before completion: complete/validate remaining publication and deletion
hooks (including mapping deletion, cache eviction, recording/review cleanup and
journals); fix inaccessible-archive/readiness paths; inventory/control parity;
old osmdroid cache location; full migration/restart/interruption/alias tests on
isolated emulator; host regressions and UI checks; only then version/package and
perform backed-up in-place device migrations with preservation checks.

### 2.5.4 (423) — install recording-protection and archive-capacity corrections

- Installed in place and launched on iPad and A5 Pro, superseding the uninstalled
  source checkpoint below. Both report 2.5.4 (423).
- Includes the recorder-run and 60-minute staging checks, explicit Android
  finalization protections, Archive Dir free-space row and populated cache-panel
  loading behavior. No bulk-data relocation is included; the separate storage
  placement/accounting audit remains open.
- The qualified runtime/test sources are unchanged for this version rebuild:
  19 Swift, 18 Android host and 2 isolated-emulator UI tests passed. Package,
  metadata, exact release-note, identity, signature and provisioning checks pass.
- All 15,464 checked iPad and 260 Android operational paths, plus both checked
  Android external map files, remain. All eight October 9 iPad recordings have
  unchanged sizes and modification dates. Android map limits are unchanged.
- A5 Pro awaits normal biometric authentication; it was not accepted by the
  agent. See [build 423 validation](../release-notes/2.5.4/validation-423.md).

### October 25, 2026 — stale Apple recording protection (source correction)

- Owner reported October 9 protected as "recording in progress" in Delete Flight
  Storage. Read-only iPad metadata confirms two raw recorder-format MP4s last
  modified October 9 UTC, unchanged from the earlier build-421 inventory.
- Cause: starting the media server sets a global recorder flag; any raw filename
  in any historical day then satisfies the incomplete-recording check. Filename
  format does not establish that the file is currently being written.
- The source now tracks the current recorder-run boundary, captured before native
  startup, and ignores raw files last written before that run. Capture disabled
  or paused by storage pressure leaves the recorder flag off. Repeated running
  status updates do not move the boundary past a current segment. Unreadable
  metadata retains conservative protection. Existing today/review/upload and
  finalization protections remain in place.
- Follow-up: both platforms stop inferring an active recording from a staging
  file untouched for at least 60 minutes. Today and explicit review/upload/
  finalization owners retain their protections. Android recording sync now owns
  its source days explicitly during remux/copy, releasing them in finally, so
  a long-running finalizer cannot age out under the staging heuristic.
- Android's main Manage Storage capacity row now queries the selected Archive
  Dir directly. It no longer reports internal free space there or substitutes
  fallback-cache capacity. Unavailable capacity is labelled accordingly.
- The regression failed before the correction (.recording for an old raw file)
  and passed afterward. All 19 focused Swift protection, retention, capacity and
  file activity tests pass, including local midnight and the exact hour boundary.
  Eighteen focused Android host tests and both actual-dialog emulator tests pass;
  the UI tests wait for archive status and verify the old internal-capacity row
  is absent. Both apps compile; final Xcode verification reports BUILD SUCCEEDED.
  Archive listing runs on AppleTrackArchiveStore's actor; recorder state changes
  run on its storage work queue. New metadata reads stay on those workers.
- These corrections are not installed: iPad remains on 421 and A5 Pro on 422.
  No device recordings have been renamed, modified, repaired or deleted; only
  October 9 file metadata was read.
  Evidence is under apple/Build/FlightStorage-2026-10-25.

### 2.5.4 (422) — Android cache-panel loading transition

- Android keeps Manage Storage visible with a progress indicator while a worker
  reads the cache inventory. It presents Map Cache Management once the snapshot
  is ready, with populated fields; the intermediate empty/resizing form is gone.
- Repeated taps are disabled during loading. Closing Manage Storage cancels the
  request and prevents late navigation; a failed load leaves a retryable error
  in the parent. No storage placement or retention behavior changes.
- Two actual-dialog emulator regressions passed, including the pending-load
  cancellation case and worker-context assertion. Five focused host tests pass.
- A5 Pro is updated in place to 422; iPad remains on 421 with its existing correct
  loading behavior. See [build 422 validation](../release-notes/2.5.4/validation-422.md).

### October 25, 2026 — operational-storage requirement and outstanding gaps

Owner clarification after build 421: every significant app storage resource
must be reported and managed through Manage Storage. Android retained
operational data belongs under the Map Tile Cache or application-log/archive
subdirectories of Archive Dir. True scratch is invocation-scoped. Retained
originals, recovery recordings and processing checkpoints are not scratch.
Settings and credentials retain their existing protected persistence.

Source audit of the current implementation:

| Resource | Current Android location/behavior | Manage Storage status and remaining work |
| --- | --- | --- |
| Main imagery/terrain/AOL cache | `ArchiveDir/cache`; internal fallbacks remain when archive storage cannot be resolved/opened (`MapCacheRootResolver`, `BlobCacheStoreFactory`) | Cache bins and budget reported. Fallback data needs explicit accounting and a migration/unavailable-archive policy. |
| Decoded terrain | `noBackupFilesDir/dem_blocks_v2`, retained between runs (`GeoTiffDemSource`) | Included in cache usage/cleanup, but placement violates the Archive Dir requirement. |
| Local Maps originals, products and checkpoints | Internal `mapping-*` roots with bulk data on independently selected app-owned removable `local-mapping` roots (`MappingVolume`) | 421 reports projects, layers/models and processing under Map Cache Management; management remains in Local Maps. Consolidated access and Archive Dir placement remain incomplete. |
| Clues and recording copies | Internal `clues`, `mediamtx-recordings`, `mediamtx-recordings-merged`, `managed-video-session-recordings` (`SnapshotStore`, `MediaMTXRecordingSync`, recording catalog) | Included in Flight Storage auxiliary usage and retention. Some copies deliberately survive restart for recovery/playback. Placement remains outside Archive Dir. |
| Share/export/import scratch and processing scratch | Several cache/private roots; cleanup varies by operation | No complete scratch inventory or invocation-wide abandoned-work cleanup. Surface-source scratch alone is cleaned at startup; mapping processing checkpoints deliberately survive cancellation/process death. |
| Cache index and support data | Private SAF SQLite index; mapping storage statistics; other downloaded support datasets | Not all filesystem/index/support bytes are represented by the displayed cache and flight totals. Inventory must distinguish shipped assets, retained downloads and bounded private metadata. |
| Optional retained SEI originals | Internal `video-sei-originals` when research preservation is explicitly enabled (default off) | Outside the Flight Storage auxiliary roots and current map bins; must not become an unreported persistent store. |

Apple must expose the same meaningful categories and management workflows using
its app-container storage. Its new 421 map panel reports Local Maps but does not
establish a complete operational/scratch inventory. Native directory mechanics
do not justify missing categories or cleanup controls.

This audit changes no runtime storage placement or cleanup behavior. Build 421
is a UI/accounting improvement, not completion of the storage requirement.
Implementation must reconcile SAF/provider access with code requiring seekable
files, preserve resumable data and existing references, and verify migrations
before removing old copies. Apply the UI-worker and physical-data-preservation
requirements in AGENTS.md throughout.

### 2.5.4 (421) — consolidated map storage controls

- Both platforms use Main menu > Manage Storage > Map Cache Management for
  cache size and maximum tile age. Removed duplicate editors from Map Management
  and Download Map; download capacity information remains read-only.
- The panel itemizes imagery, terrain files, decoded terrain, AOL, other cache
  data, reserved downloads and Local Maps projects/layers/processing. Local Maps
  remain outside automatic cache cleanup. Alias paths are counted once.
- Android labels internal and cache-volume free space separately. Main cache
  placement still follows Archive Dir; decoded terrain and other app working
  files can remain internal, and Local Maps retain their existing placement.
- File/provider scans run on workers; cancellation and serialized scans prevent
  stale UI results and overlapping inventories. Five Android host tests, two
  Swift tests and the actual iPad Simulator panel/Cancel test passed.
- Installed 421 in place on both tablets. See
  [build 421 validation](../release-notes/2.5.4/validation-421.md) for limits and
  file-preservation checks and the A5 Pro biometric-screen limitation.

### 2.5.4 (420) — remove manual backup-file workflow

- Removed the Apple-only encrypted settings-file export/import workflow, its
  Backup & Transfer screen and navigation routes. It no longer appears under
  Manage Storage. This supersedes the temporary placement recorded for 419.
- Retained existing cloud settings backup. Its iCloud controls are now under
  Settings > iCloud Settings Backup; Android keeps its Google Drive flow.
- Map tile package imports remain under Import Config, and exports remain in the
  map tools. Shared cloud-backup encoding and credential filtering remain in use.
- Existing backup-policy tests and the common-menu/stability Simulator regression
  passed. See [build 420 validation](../release-notes/2.5.4/validation-420.md).

### 2.5.4 (419) — top-level menu alignment

- Both main menus now have the same eight entries in the same source order:
  Settings, Release Notes, Import Config, Manage Storage..., Send diagnostics to
  developer..., Terms of Use, About & Privacy, Quit.
- Apple Backup & Transfer now lives under Manage Storage. Its settings backups,
  iCloud controls and map-package tools retain their existing behavior.
- Android Archive Storage... now lives under Manage Storage. The folder-selection
  workflow is unchanged; Android needs a document-provider location while Apple
  uses its app container.
- Removed Android's duplicate conditional External: Streams View main-menu
  shortcut. Both platforms retain external-display controls in Settings.
- Source-order comparison and the Simulator menu/stability/action regression
  passed. Both review packages compile; see
  [build 419 validation](../release-notes/2.5.4/validation-419.md) for device evidence.

### 2.5.0rc2

- Both: configurable crosshair (default 5%, minimum 2%), centerpoint MSL/REF readouts, coordinates only with SEI, annotated clue photos, callsign prefill, clue sharing, bearing-line colors, compact stream status/settings row, pairing-only saved/session mapping offers, and tap-to-resume following.
- Apple: fullscreen divider restored, altitude popup moved onto video without shifting page geometry, viewport persistence guarded against inset/teardown writes, and active stream recovery guarded against stale publisher lists.
- Android: RID-arrival pairing trigger, visible telemetry pairing control, duplicate editor draft prevention, live pairing label refresh, no-map clue visibility and photo-link refresh, touch-requested login keyboard, recent OS credential acceptance, and startup AGL correction synchronized with automatic takeoff calibration.
- Android native renderer: PTS relock can trigger from queue pressure below the latency target; reset the slow render interval immediately. Apple retains its separate PTS-led adaptive queue, using shared timing primitives.
- Validation: targeted automated checks, builds and in-place device installs passed during iteration. Operator reported improved latest A5 Pro streaming. Broader streaming/controller qualification remains open; the Matrice log also contained a separate frame-delivery gap. This source candidate does not establish store readiness.

### 2.5.0rc1

- Shared workflow: unified live workspace, stable bridge RSSI, session alert counts, aircraft inspection, About & Privacy, named incidents, download summaries, storage controls, and staged Settings Save/Cancel are implemented on both platforms.
- Apple Streams Server now includes designator access and performance/headroom information. Embedded MediaMTX uses combined app process metrics; Android runs the server separately. Headroom is indicative, not anomaly-detection qualification.
- Aircraft and Reception preserves comparable empty-table headings. Native Wi-Fi/NAN reception remains unavailable through the Apple implementation.
- Android local flight-history backfill now orders by receipt time before trimming to avoid crossing lines with live video positions. This addresses the Android merge path; the fixture-based regression does not reconstruct missing SEI data.
- Automated and installation evidence is in `release-notes/2.5.0/validation.md` and `docs/validation/2026-10-07-settings-save-cancel.md`. Physical UI, radio, streaming, and field parity are separate validation requirements; no store publication is established by this source tag.

### 2.4.3

Platform-specific changes:
- Android: Ship a single stripped MediaMTX asset (`assets/mediamtx`) instead of a symlink plus versioned ELF duplicate; keep the unstripped binary under `.build/mediamtx/` for debugging.

Known platform differences:
- Apple MediaMTX packaging remains the separate XCFramework path and is unchanged by the Android asset layout.


Imported on 2026-09-23 from existing canonical release notes. Entries below preserve historical wording; their present status has not been re-audited. Prior shipped release sources are retained for provenance. From 2.3.5 onward, these sections belong only in this ledger.

### 2.0.1

Platform-specific changes:
- iOS: Added Android-aligned Main Screen, Live View, MapPane, aircraft details, stream management, offline-map, tracker, alert, and anomaly workflows.
- iOS: Added iCloud and Files integration, Keychain-protected backup passphrases, four-stream viewing, and app-managed external-display support.
- iOS: Wi-Fi Beacon and NAN aircraft use the DS110 wireless relay into the Bluetooth Remote ID receiver.
- Android: Network snapshots include available controller Wi-Fi RSSI and channel information.
- Android: The RID-2-Caltopo credentials selector is centered in the top bar to match the iPad layout.

Known platform differences:
- Apple uses iCloud Drive and Files for backup and transfer; Google Drive remains selectable through Files when installed.
- iOS does not expose handset Wi-Fi RSSI, so the Apple app records that value as unavailable.
- iOS may suspend video and anomaly processing while locked or backgrounded; Bluetooth restoration is best effort.
- Person Relevance filtering is not yet available on iOS.

### 2.0.2

Platform-specific changes:
- iOS: Added Android-aligned Main Screen, Live View, MapPane, aircraft details, stream management, offline-map, tracker, alert, and anomaly workflows.
- iOS: Added iCloud and Files integration, Keychain-protected backup passphrases, four-stream viewing, and app-managed external-display support.
- iOS: Wi-Fi Beacon and NAN aircraft use the DS110 wireless relay into the Bluetooth Remote ID receiver.
- Android: Network snapshots include available controller Wi-Fi RSSI and channel information.
- Android: The RID-2-Caltopo credentials selector is centered in the top bar to match the iPad layout.

Known platform differences:
- Apple uses iCloud Drive and Files for backup and transfer; Google Drive remains selectable through Files when installed.
- iOS does not expose handset Wi-Fi RSSI, so the Apple app records that value as unavailable.
- iOS may suspend video and anomaly processing while locked or backgrounded; Bluetooth restoration is best effort.
- Person Relevance filtering is not yet available on iOS.

### 2.0.3

Platform-specific changes:
- iOS matches Android's double-tap screen switch, blue incident-map emphasis, 44-point map target, and assignment zoom.
- iOS retries primary-window dismissal after cleanup and keeps two-way WebRTC audio active when microphone state changes.
- Android fixes Play video-export crashes.
- Android runs full cleanup when removed from Recents and exits Split view on a Stream Tile tap before changing focus.

Known platform differences:
- Apple uses iCloud Drive and Files for backup and transfer; Google Drive remains selectable through Files when installed.
- iOS does not expose handset Wi-Fi RSSI, so the Apple app records that value as unavailable.
- iOS may suspend video and anomaly processing while locked or backgrounded; Bluetooth restoration is best effort.
- Person Relevance filtering is not yet available on iOS.

### 2.1.0

Platform-specific changes:
- iPad refreshes Wi-Fi identity after permission and lifecycle changes.
- iOS matches Android's double-tap screen switch, incident-map emphasis, map target, and assignment zoom.
- iOS retries primary-window dismissal after cleanup and keeps two-way WebRTC audio active when microphone state changes.
- Android fixes Play video-export crashes and captures prior ANR evidence.
- Android runs full cleanup when removed from Recents and exits Split view on a Stream Tile tap before changing focus.

Known platform differences:
- Apple uses iCloud Drive and Files for backup and transfer; Google Drive remains selectable through Files when installed.
- iOS does not expose handset Wi-Fi RSSI, so the Apple app records that value as unavailable.
- iOS may suspend video and anomaly processing while locked or backgrounded; Bluetooth restoration is best effort.
- Person Relevance filtering is not yet available on iOS.
- Fresh Tracker enrollment downloads published CalTopo credentials and drone mappings immediately; startup retries interrupted downloads.

### 2.1.1

Platform-specific changes:
- Android and iOS provide matching Tracker sign-in and DJI SEI diagnostic controls.

Known platform differences:
- Apple uses iCloud Drive and Files for backup and transfer; Google Drive remains selectable through Files when installed.
- iOS does not expose handset Wi-Fi RSSI, so the Apple app records that value as unavailable.
- iOS may suspend video and anomaly processing while locked or backgrounded; Bluetooth restoration is best effort.
- Person Relevance filtering is not yet available on iOS.

### 2.1.2

Platform-specific changes:
- Android and iOS provide matching adjustable Live View split controls and accessibility descriptions.
- Android provides a Wi-Fi RID scanning switch for reception diagnostics; iOS monitors Bluetooth RID and does not need this control.

Known platform differences:
- Apple uses iCloud Drive and Files for backup and transfer; Google Drive remains selectable through Files when installed.
- iOS does not expose handset Wi-Fi RSSI, so the Apple app records that value as unavailable.
- iOS may suspend video and anomaly processing while locked or backgrounded; Bluetooth restoration is best effort.
- Person Relevance filtering is not yet available on iOS.

### 2.1.3

Platform-specific changes:
- Android can disable Wi-Fi Beacon and Wi-Fi NAN Remote ID discovery without disabling Bluetooth RID, DS100 bridge reception, video, or normal Wi-Fi.
- Android keeps a collapsed split handle inside system-navigation gesture edges; iOS provides the equivalent directly draggable split control.
- Android and iOS provide the same centerpoint elevation and camera-field-of-view behavior when the required RID, camera, and terrain telemetry is available.

Known platform differences:
- Apple uses iCloud Drive and Files for backup and transfer; Google Drive remains selectable through Files when installed.
- iOS does not expose handset Wi-Fi RSSI, so the Apple app records that value as unavailable.
- iOS may suspend video and anomaly processing while locked or backgrounded; Bluetooth restoration is best effort.
- Person Relevance filtering is not yet available on iOS.

### 2.1.4

Platform-specific changes:
- Android's first tap on a displayed live stream now establishes explicit focus and reveals the clue-snapshot control; only a later near-center tap toggles Centerpoint Elevation.
- Android and iOS provide the same persistent pilot-callsign prefill, MSL/reference elevation display, and team-drone mapping preservation behavior.

Known platform differences:
- Apple uses iCloud Drive and Files for backup and transfer; Google Drive remains selectable through Files when installed.
- iOS does not expose handset Wi-Fi RSSI, so the Apple app records that value as unavailable.
- iOS may suspend video and anomaly processing while locked or backgrounded; Bluetooth restoration is best effort.
- Person Relevance filtering is not yet available on iOS.

### 2.1.5

Platform-specific changes:
- Android's expired archive-folder confirmation now clearly offers either continuing with the displayed Drone Trax directory or changing the archive directory.
- Android and iOS provide the same ownership-independent peer traffic exchange, map display, adaptive reporting, and bounded diagnostics.

Known platform differences:
- Peer positions are advisory map information in this release. Existing proximity alerts continue to use locally received aircraft telemetry while peer freshness and altitude behavior receive further field validation.
- Apple uses iCloud Drive and Files for backup and transfer; Google Drive remains selectable through Files when installed.
- iOS does not expose handset Wi-Fi RSSI, so the Apple app records that value as unavailable.
- iOS may suspend video and anomaly processing while locked or backgrounded; Bluetooth restoration is best effort.
- Person Relevance filtering is not yet available on iOS.

### 2.1.6

Platform-specific changes:
- Android prevents temporary render sessions from replacing operational telemetry, improves remote-video frame pacing, and confirms operator-requested exits.
- Apple keeps clue selection and details accessible when markers overlap and retains one reusable decoder and telemetry timeline per publisher.

Known platform differences:
- Apple uses iCloud Drive and Files for backup and transfer; Google Drive remains selectable through Files when installed.
- iOS does not expose handset Wi-Fi RSSI, so the Apple app records that value as unavailable.
- iOS may suspend video and anomaly processing while locked or backgrounded; Bluetooth restoration is best effort.
- Person Relevance filtering is not yet available on iOS.

### 2.2.0

Platform-specific changes:
- Apple offers Face ID or Touch ID first with an explicit Use Device Passcode fallback.
- Android accepts biometrics, PIN, pattern, or password and links directly to system security settings when device security is not configured.

Known platform differences:
- Apple uses iCloud Drive and Files for backup and transfer; Google Drive remains selectable through Files when installed.
- iOS does not expose handset Wi-Fi RSSI, so the Apple app records that value as unavailable.
- iOS may suspend video and anomaly processing while locked or backgrounded; Bluetooth restoration is best effort.
- Person Relevance filtering is not yet available on iOS.

### 2.2.1

Platform-specific changes:
- Apple Tracker sign-in now recovers cleanly when Safari does not return an app callback, without reopening an expired one-time link, and keeps protected navigation hidden until the access check completes.
- Apple map aircraft labels now remain stable during position updates and no longer display the aircraft-reported operator point.
- Apple waits for captured video files to finish finalizing before publishing their recording links.

Known platform differences:
- Apple uses iCloud Drive and Files for backup and transfer; Google Drive remains selectable through Files when installed.
- iOS does not expose handset Wi-Fi RSSI, so the Apple app records that value as unavailable.
- iOS may suspend video and anomaly processing while locked or backgrounded; Bluetooth restoration is best effort.
- Person Relevance filtering is not yet available on iOS.

### 2.2.2

Platform-specific changes:
- Apple immediately reoffers the current confirmed drone for pairing if an imperfectly named stream starts after takeoff; long-press remains available as the manual fallback.
- Apple Tracker sign-in now recovers cleanly when Safari does not return an app callback, without reopening an expired one-time link, and keeps protected navigation hidden until the access check completes.
- Apple map aircraft labels now remain stable during position updates and no longer display the aircraft-reported operator point.
- Apple waits for captured video files to finish finalizing before publishing their recording links.
- Android Quit and automatic RID-idle closing now remove the app reliably even when initiated by a background timer or when diagnostic-file output is slow.

Known platform differences:
- Apple uses iCloud Drive and Files for backup and transfer; Google Drive remains selectable through Files when installed.
- iOS does not expose handset Wi-Fi RSSI, so the Apple app records that value as unavailable.
- iOS may suspend video and anomaly processing while locked or backgrounded; Bluetooth restoration is best effort.
- Person Relevance filtering is not yet available on iOS.

### 2.2.3

Platform-specific changes:
- Apple replaces a stalled media connection when Tracker sends a new offer for the same authorized request, while safely ignoring duplicate deliveries and callbacks from the retired connection.
- Android behavior is unchanged in this hotfix because it already replaces changed media offers correctly.

Known platform differences:
- Apple uses iCloud Drive and Files for backup and transfer; Google Drive remains selectable through Files when installed.
- iOS does not expose handset Wi-Fi RSSI, so the Apple app records that value as unavailable.
- iOS may suspend video and anomaly processing while locked or backgrounded; Bluetooth restoration is best effort.
- Person Relevance filtering is not yet available on iOS.

### 2.2.4

Platform-specific changes:
- Android asks after re-authentication whether a matching Samsung tablet is new or the same physical device. Confirming the same tablet preserves its established name and recording history; this remains Android-only because that duplicate-installation problem has only been observed there.
- Android keeps Tracker awake during remote-video and recording-transfer requests, then begins a fresh 30-second standby interval.
- Android reinstall recovery verifies a renewed archive-folder grant, suppresses repeated prompts after cancellation or failure, and offers temporary storage while protected access remains fail-closed.
- Android Quit and RID-idle closing finish reliably even from a background timer or delayed diagnostic output.
- Apple improves WebRTC offer and ICE sequencing, Safari sign-in callback recovery, stream reoffering for a confirmed drone, stable map labels, and recording publication after file finalization.

Known platform differences:
- Apple uses iCloud Drive and Files for backup and transfer; Google Drive remains selectable through Files when installed.
- iOS does not expose handset Wi-Fi RSSI, so the Apple app records it as unavailable.
- iOS may suspend video and anomaly processing while locked or backgrounded; Bluetooth restoration is best effort.
- Person Relevance filtering is not yet available on iOS and remains an outstanding parity gap.

### 2.2.5

Platform-specific changes:
- Android keeps offline-map tile workers alive across screen lock and reauthentication, protects active downloads while the display sleeps, and recovers stalled network requests.
- Android accepts the secure OS unlock that immediately follows screen-off instead of asking for the device PIN a second time.
- Android and Apple both keep an active map download protected and begin a fresh idle interval after it finishes or is cancelled.
- Android and Apple use the same pre-download storage checks and editable cache-limit controls.
- Android removes its former local defaults that hid four built-in CalTopo map groups; server visibility and operator choices are still honored.

Known platform differences:
- Apple uses iCloud Drive and Files for backup and transfer; Google Drive remains selectable through Files when installed.
- iOS does not expose handset Wi-Fi RSSI, so the Apple app records it as unavailable.
- iOS may suspend video and anomaly processing while locked or backgrounded; Bluetooth restoration is best effort.
- Person Relevance filtering is not yet available on iOS and remains an outstanding parity gap.

### 2.2.6

Platform-specific changes:
- Android same-tablet reauthentication asks using the tablet's existing Tracker name and preserves that name when confirmed, without presenting a provisional replacement name.
- Apple selects the controller-facing Wi-Fi address from the active network path, with wired Ethernet as fallback, and omits the default RTMP port from the displayed endpoint.
- Apple correctly decodes multi-byte offline GeoTIFF elevation rows used for terrain-aware clue projection.

Known platform differences:
- Apple uses iCloud Drive and Files for backup and transfer; Google Drive remains selectable through Files when installed.
- iOS does not expose handset Wi-Fi RSSI, so the Apple app records it as unavailable.
- iOS may suspend video and anomaly processing while locked or backgrounded; Bluetooth restoration is best effort.
- Person Relevance filtering is not yet available on iOS and remains an outstanding parity gap.

### 2.2.7

Platform-specific changes:
- Android avoids a cache-maintenance lock wait before the first screen, stabilizes map status-label width, and corrects render-rate rounding while retaining adaptive video pacing.
- Both platforms use designator/time/date track titles, also in standalone mode. Standalone flights stay independent, with confirmation and archive uploads.
- Apple uses compact markers in narrow map panes, bounds enrollment waits, logs import timing, and cleans the cache automatically. Map cache size and age use labeled keyboard-entry panels.

Known platform differences:
- Apple uses iCloud Drive and Files for backup/transfer; Google Drive is selectable through Files when installed.
- iOS does not expose Wi-Fi RSSI and may suspend video/anomaly processing while locked or backgrounded. Bluetooth restoration is best effort.
- Person Relevance filtering remains unavailable on iOS.

### 2.2.8

Platform-specific changes:
- Android uses legacy Bluetooth Remote ID scanning to match iOS; Wi-Fi RID scanning is disabled by default. Keep map-tile reads responsive while indexing removable storage.
- Android uses one cyan crosshair label on a fitted dark background for readable MSL/AOL text. Improve recorded-video frame-rate fallback and source metadata extraction.
- Android starts microphone capture only after permission and explicit enable, reports capture failures accurately, and clears remote-viewing and microphone indicators when a session ends.
- iPad removes the duplicate Settings Import Config link and uses a dedicated stream touch layer for taps, double taps, long presses, pinch and pan.
- iPad reads completed-video properties asynchronously and caches them. New artifacts use RID2Caltopo/FlightStorage/local-date folders. Existing CapturedStreams, Tracks, Logs and Clues folders remain in place; in-place updates preserve them. No uninstall is required.

Known platform differences:
- Android retains the selected Archive Dir and document-provider support. Apple previews stored files with Quick Look; Android uses available viewers. Some Android providers cannot report free space.
- Map/terrain storage has separate limits; AOL packages and active terrain are protected from ordinary cache trimming. Surface data must cover the flight location, and valid altitude references are still required.
- iOS may suspend video/anomaly processing while locked or backgrounded. Wi-Fi RSSI and Person Relevance filtering remain unavailable on iOS.

### 2.2.9

Platform-specific changes:
- Android fixes false low-storage warnings before archive setup. Manage Storage distinguishes device free space from app allowances and shows archive usage as unavailable until access is granted. Selecting an archive folder rechecks recording availability.
- Android fixes Play Captured Video losing the selected file. Opening or cancelling the system file picker no longer requires reauthentication. Selections survive Live View layout changes; a real device lock still requires authentication before playback.
- Android uses a directly connected Wi-Fi/Ethernet route for MA transfers when available, keeps sharing and downloading on separate workers, and limits stalled incoming connections. Preparing another package no longer overwrites the active share's temporary file.
- Apple can receive Android MA transfer QRs through Import Config and camera links. Downloads verify the sender's certificate, package size and checksum before import. MA ZIP files now reach the package importer from the main Import Config screen.
- Apple discards a previously prepared package when its map-access option changes, preventing the old package from being shared with unintended credentials.

Known platform differences:
- MA transfer QRs work over a reachable local network, not cellular internet alone. Keep the sender's QR panel open and scan the current QR. Wi-Fi client isolation or denied Local Network access can prevent transfer.
- Android hosts MA QR transfers. Apple exports MA ZIP files through the share sheet; Apple QR hosting is not included.
- MA packages contain already-cached map and terrain data. Missing data must be prepared before export.

### 2.3.0

Platform-specific changes:
- Android fixes false low-storage warnings before archive setup. Manage Storage distinguishes device free space from app allowances and shows archive usage as unavailable until access is granted. Selecting an archive folder rechecks recording availability.
- Android fixes Play Captured Video losing the selected file. Opening or cancelling the system file picker no longer requires reauthentication. Selections survive Live View layout changes; a real device lock still requires authentication before playback.
- Android uses a directly connected Wi-Fi/Ethernet route for MA transfers when available, keeps sharing and downloading on separate workers, and limits stalled incoming connections. Preparing another package no longer overwrites the active share's temporary file.
- Apple can receive Android MA transfer QRs through Import Config and camera links. Downloads verify the sender's certificate, package size and checksum before import. MA ZIP files now reach the package importer from the main Import Config screen.
- Apple discards a previously prepared package when its map-access option changes, preventing the old package from being shared with unintended credentials.

Known platform differences:
- MA transfer QRs work over a reachable local network, not cellular internet alone. Keep the sender's QR panel open and scan the current QR. Wi-Fi client isolation or denied Local Network access can prevent transfer.
- Android hosts MA QR transfers. Apple exports MA ZIP files through the share sheet; Apple QR hosting is not included.
- MA packages contain already-cached map and terrain data. Missing data must be prepared before export.

### 2.3.1

Platform-specific changes:
- Android labels an unassociated aircraft action "Add to RID Map" and uses a matching edit-panel title.
- Apple labels an unassociated aircraft action "Add to RID Map" and uses a matching edit-panel title.
- Apple positions the map scale above the legal attribution link.

Known platform differences:
- Android and Apple retain their existing flight confirmation, organization, and pilot-readiness fields after the new entry point.
- Android and Apple use their native map rendering controls for scale placement and presentation.

### 2.3.2

Platform-specific changes:
- Android renders a visible scrollbar for the registered designator list.
- Apple presents the registered designators in a scrollable list sheet.
- Both platforms retitle the list to “droneDesig's for registered drones” and provide an Add aircraft action that opens the aircraft details editor.
- iOS keeps the first tap on the designator link in the split stream view from collapsing the map pane.

Known platform differences:
- Android and Apple retain their native Status and stream setup presentation.

### 2.3.3

Platform-specific changes:
- Android and Apple persist the Minimum Location Accuracy setting independently on each tablet.
- Android and Apple preserve existing app data when updating to this version.
- Android downsamples stored clue thumbnails before decoding them to reduce bitmap memory usage.
- Android retains protected access for 15 seconds during brief app switching, while still requiring authentication after a device lock.

Known platform differences:
- Android and Apple retain their native Bluetooth scanning and Settings presentation.

### 2.3.4

Platform-specific changes:
- Android removes fixed-orientation declarations from QR and barcode scanner windows.
- Apple improves the Live View back button and cleanup of stopped or manually closed video streams.
- Apple preserves recent aircraft heading when altitude telemetry ages out and retains long local tracks without the previous 5,000-point cap.

Known platform differences:
- Android and Apple retain native Bluetooth, video, Settings, and authentication interfaces.
- Android's packaged compatibility libraries still include deprecated system-bar color APIs. Android 15/16 scanner rotation and edge-to-edge layout require physical verification.

### 2.3.5

Platform-specific changes:
- Android resumes airspace, NOTAM, and land-rule monitoring when the app reopens and aligns NOTAM expiry with Apple.
- Apple identifies local video delay and frame inactivity.

Known platform differences:
- Android and Apple use native layouts. These data displays do not provide flight authorization.

#### 2026-09-23 standalone RID-map correction

Both platforms' local editors allowed standalone access but unconditionally
required an organization during validation. Local saves now allow a blank
organization; managed entries still use the organization requirement and
existing edit-authorization checks. This closes a shared standalone defect,
not a difference between platforms. Regression tests cover blank organization,
managed validation, invalid fields, duplicate RIDs, and duplicate callsign/model.
Physical clean-state saving on each tablet still requires operator verification.

#### 2026-09-23 pilot naming and form input

Both mapping validators now accept free-form pilot callsigns/names; the same
pilot must still use distinct model descriptions for multiple aircraft.
Android preserves explicit free-form ownerCallsign values when restoring saved
mappings rather than applying the legacy callsign-pattern heuristic to them.
Apple's RID form disables the native scroll touch delay locally and enlarges
its entry fields. Header swipe recognition no longer delays/cancels control
touches. Physical field response needs operator retesting; no improvement in
end-to-end video latency is claimed from these input changes.


### 2.3.5 — Tracker recovery and update detection (unreleased)

- Android now checks Google Play on foreground entry, at most once every six hours per process, independently of Tracker authentication. Available updates feed the existing optional store prompt. This does not enable Play automatic installation or force an update during a flight. iOS has no new independent App Store availability check; this remains an open parity gap.
- Both platforms retain uploads rejected with 401/403/426 (and cancelled uploads with 499) as pending and surface organization re-enrollment guidance after upload authorization rejection. Android additionally surfaces recovery from managed-configuration download rejection; that addition has not been made on iOS.
- Android resubmission totals now count only successful uploads, excluding duplicate or permanent rejections.
- Validation: 80 focused Android tests, three Apple upload-contract tests, and an unsigned Apple Debug device build passed. Physical-device recovery and Play-delivered update detection remain unverified. No store release or Josh flight-credit recovery has been confirmed.

## 2.3.5 candidate follow-up — 2026-09-23

- Both platforms now permit local RID entries without an organization and accept free-form pilot callsigns/names, enforcing pilot/model uniqueness. Both show required-field asterisks and the Main Screen Pilot Callsign/Name label.
- Both platforms support directional title-bar navigation. Native transitions differ; navigation remains outside map, video, and form content. Apple RID form fields have 44-point minimum touch height and no scroll touch delay.
- Android adds an independent Play update check; Apple continues to use its distribution update mechanisms. Saved-flight authorization failures remain pending on both platforms.
- Candidate installation and automated checks are recorded separately from the operator morning field test. Prior iPad demo acceptance does not qualify the newly built Android artifact.

### 2.3.5 build 250 follow-up

- Closed an Apple bootstrap gap: organization configuration now refreshes independently of a selected incident map after sign-in and on foreground/startup. Android already invokes its independent bootstrap after reauthentication.
- Pending Apple sign-in no longer reports configuration import success. Automated recovery tests pass; see docs/validation/2026-09-23-ipad-enrollment-recovery.md for device evidence and physical verification status.

### 2.3.5 build 252 follow-up

- Apple sign-in callback and foreground recovery handling now survive the privacy gate hiding protected content during a browser switch. Android already handles incoming URLs at Activity level.
- Server audit confirmed the affected iPad login succeeded; the repeated prompt was stale client state. Physical recovery evidence is tracked in docs/validation/2026-09-23-ipad-enrollment-recovery.md.

### 2.3.5 build 254 follow-up

- Android "Keep current folder" now validates the retained Android folder grant and reactivates/persists the archive selection after a settings reset. Previously it only dismissed the dialog, so startup prompted again. Missing authorization routes back to explicit folder reauthorization.
- Apple uses application-owned archive storage and has no corresponding Android tree-grant selection flow. Its build 253 clean reset/enrollment was confirmed by the operator; two Face ID scans were observed during initial recovery and remain a separate UX follow-up.

## 2026-09-24 — Accuracy-aware proximity alerts (unreleased)

Android and Apple now enforce a 100-ft default/minimum base spacing and include per-aircraft position uncertainty. Proximity altitude uses separately tagged RID absolute references and declared accuracy; SEI, unknown accuracy, incompatible references, and stale altitude retain horizontal-only alerts. Both platforms display unknown vertical separation, account for sample age and forecast uncertainty, and preserve current-position conflicts when prediction points away.

See [policy and validation](validation/2026-09-24-proximity-accuracy.md). Automated verification and local app builds are separate from physical two-aircraft, different-takeoff-elevation qualification, which remains outstanding. The 50-ft unknown/SEI allowance is provisional and has not been established by measured SEI accuracy. No store release or device deployment was performed.

### 2026-09-24 — Local proximity opt-in, build 255

Both platforms now default proximity warnings off and require the same telemetry-caveat acknowledgment on every off-to-on transition. The toggle sits beside the 100-ft spacing setting; acknowledgment is local and cannot be supplied by organization imports. Both show Off/On/Suspended status, clear pending and suspended warnings on disable, and support resuming suspension after the pair clears. Apple binds persisted consent to the device; Android excludes its separate consent preferences from backup/transfer.

Validation: 87 selected Android tests, 400 Apple core tests, Android debug build, and signed Apple device build. Deployment and physical-proof limits are recorded in [the opt-in validation report](validation/2026-09-24-proximity-opt-in.md).

### 2026-09-24 — Standalone proximity correction, 2.3.6 build 256

Fresh iPad flight evidence exposed an Apple-only Tracker-lease gate suppressing every standalone proximity alert. Apple now permits locally confirmed standalone flights without a lease, while coordinated incidents retain ownership rules. Android already allowed standalone coordinator eligibility and now explicitly gates proximity on current-flight confirmation. Both permit nearby unconfirmed traffic as the other member of the alert pair. Apple also consumes the newly published track snapshot and logs eligibility-state changes.

90 selected Android tests and all 402 Apple core tests passed; both apps built, installed in place, launched, and reported 2.3.6 (256) on the A5Pro and Ken’s iPad. Physical retest remains outstanding. See [fresh evidence and validation](validation/2026-09-24-proximity-standalone.md).

### 2026-09-24 — Proximity scope, 2.3.6 build 257

Both platforms now default to Published only and offer All aircraft in Settings. Published only retains locally claimed-flight eligibility; All aircraft includes any received aircraft pair without changing confirmation, recording, publishing, or proximity consent. Scope changes immediately reevaluate and clear obsolete warnings while preserving suspension. Regression validation and device deployment are tracked in [the scope report](validation/2026-09-24-proximity-scope.md).

### 2026-09-24 — Apple Live View proximity presentation, build 258

Fresh build-257 logs confirm alerts were detected while Live View was visible, but the banner was attached behind the pushed destination. Apple now presents proximity above navigation and offers Resume in Live View. Android already hosts its proximity dialog above screen selection and remains build 257. Apple speech diagnostics now distinguish requests, start/finish/cancellation, volume, and output route; the reported silence remains unproven pending device retest. See [Live View evidence](validation/2026-09-24-proximity-live-view.md).

### 2026-09-24 — Proximity freshness and timed clearing, build 259

Both platforms separate five-second proximity position validity from longer track retention, exclude stale/future positions, show a telemetry-unavailable notice, and evaluate once per second so the three-second clear delay completes without new packets. Fresh separation to 650 ft and no-packet expiry have regression coverage. Apple adds periodic distance/age/accuracy and clear diagnostics. See [expiry investigation and validation](validation/2026-09-24-proximity-expiry.md).

### 2026-09-24 — Compact Apple proximity presentation, build 260

Apple replaces the automatic large navigation-level banner with a five-second compact notice and persistent top-right alarm bell. Details and Suspend/Resume are available on demand; notice dismissal has no effect on detection or speech. Stale telemetry status moves into the bell’s details. The detection and uncertainty policy remains unchanged; fresh logs explain the wide effective threshold. Android remains build 259. See [presentation and threshold evidence](validation/2026-09-24-proximity-compact-ui.md).

### 2026-09-24 — 50-ft configurable minimum, build 261

Both platforms retain the 100-ft default while accepting configured values down to 50 ft across settings, imports, restores, and evaluation. Accuracy decoding remains a radial bound; it is not halved. The separate sample-age/prediction policy is unchanged. See [minimum and accuracy validation](validation/2026-09-24-proximity-minimum.md).

### 2026-09-24 — Retire predictive head and proximity motion padding, build 262

Both platforms remove predictive map controls/extrapolation and ignore legacy enable flags. Proximity uses accepted reported positions and accuracy bounds without assumed-motion padding or two-point forecasts. Existing telemetry outlier rejection is unchanged. See [reported-position behavior and validation](validation/2026-09-24-reported-position-proximity.md).

## 2026-09-24 — Versioned terms acceptance

- Android and Apple now persist acceptance of the current version and exact terms text, require a checkbox only when acceptance is absent or stale, and retain the accepted text and timestamp locally.
- Both platforms log new acceptance separately from restored acceptance and provide Main menu > Terms of Use for read-only access. Existing legal wording is retained pending the content decision.
- Validation and remaining physical-device checks: [versioned terms acceptance](validation/2026-09-24-versioned-terms-acceptance.md).

### Individual User Terms selected for build 263

Both platforms now display the user-selected Individual User Terms, including the identical individual-capacity checkbox statement. Terms version 2026-09-24.2 supersedes the old content; prior acceptance cannot bypass this revision. Opening notice, numbered headings, and video warning remain conspicuous. Android screen-text inspection confirmed the new title, version, and individual-capacity paragraph after installation. Focused Android (4) and Apple (3) tests passed; signed Apple device build passed. This supersedes the earlier entry retaining old legal wording.

### General operational-risk note — terms 2026-09-24.3

Both platforms include the approved broad operational-risk note verbatim within Section 2, with a bold heading and renewed versioned acceptance. Exact text parity, 7 focused tests, Android compilation, and Apple device build passed. This revision has not been installed on devices.

### 2026-09-24 — Tracker heading and Android system-unlock handoff

Android's main status heading and both Apple main-screen status layouts now say Tracker. Android still implements MQTT coordination and Tracker hard-failure fallback; this label change does not remove that support. Apple uses Tracker coordination without an equivalent MQTT transport.

Android preserves a pending system-unlock handoff and its original lock timestamp when onStop and ACTION_SCREEN_OFF both report the lock. Previously the second report erased the handoff and caused another app credential prompt. Regression coverage includes both notification orders, repeated notifications, stale authentication, still-locked devices, and explicit invalidation. The focused OrganizationAccessPolicyTest, R2CViewCoordinatorStatusTest, and DefaultPeerCoordinatorTest suites passed, including Android compilation. Apple lock handling was audited; its protected-data notification path does not share this defect and remains unchanged. Apple label changes were source-reviewed only. Connected A5 R52Y90C9XST logs show screen-off at 17:53:48 and app authentication at 17:54:11, consistent with the symptom but insufficient to prove callback ordering. Changes are not installed; physical lock/unlock validation remains pending.

Requested installation completed as 2.3.6 (264): Android debug build and signed Apple device build succeeded; Apple strict signature verification passed with system trust-service access. In-place updates preserved app data. A5 R52Y90C9XST installation and cold launch succeeded; package query confirmed build 264 and update time 2026-09-24 18:15:04. Ken’s iPad 694108CB-8CBE-593D-ABE1-D9EDD947B901 installation and launch succeeded; device app query confirmed build 264. These builds include the current terms revision 2026-09-24.3. Build logs are `/tmp/r2c-tracker264-android-build.log` and `/tmp/r2c-tracker264-apple-build.log`. Physical lock/unlock retest remains pending; no store submission was made.

### 2026-09-24 — A5 system unlock notification delivery, build 265

The user's build-264 retest still left Protected access locked after OS authentication. Fresh A5 logs show authentication at 18:18:53.996, screen-off at 18:19:38.653, and resume waiting for system unlock at 18:19:45.690. The broadcast dump records USER_PRESENT at 18:19:45.717 from com.android.systemui UID 10058; the app's receiver was registered but absent from its delivery targets. RECEIVER_NOT_EXPORTED excludes privileged senders outside the system UID. The previous fix preserved session state but did not repair this delivery restriction.

The screen-lock receiver now uses RECEIVER_EXPORTED and remains restricted to SCREEN_OFF and USER_PRESENT, both protected OS broadcasts. Added a receipt diagnostic to distinguish delivery from session acceptance. Android documents this requirement at https://developer.android.com/develop/background-work/background-tasks/broadcasts; protected actions are declared in https://github.com/aosp-mirror/platform_frameworks_base/blob/master/core/res/AndroidManifest.xml. Apple does not use this receiver path and remains build 264.

All 20 OrganizationAccessPolicyTest cases passed; debug build succeeded. Build 2.3.6 (265) installed in place on A5 R52Y90C9XST, package update time 18:23:20. Evidence: `/tmp/r2c-a5-unlock265.log`, `/tmp/r2c-a5-broadcast265.txt`, `/tmp/r2c-a5-unlock265-build.log`. Another physical OS lock/unlock test is required to confirm delivery and disappearance of the panel.

### 2026-09-24 — Quiet Android unlock transition, build 266

The user confirmed build 265 resumes after OS authentication but briefly flashes the locked dialog. Fresh A5 logs show resume waiting at 18:30:07.400, USER_PRESENT receipt at 18:30:07.496, and accepted system unlock at 18:30:07.497. This physically confirms the receiver fix while identifying a 97 ms presentation gap.

Android now uses a distinct waiting presentation with an opaque theme surface and no dialog while the existing authenticated session awaits system unlock. Protected content remains hidden until authentication is accepted. A resume-scoped 750 ms fallback restores manual unlock controls if the notification is absent; it does not grant access or discard the handoff. Stopping the activity or accepting the unlock cancels that fallback. All 20 authentication policy tests and the Android debug build passed; log: `/tmp/r2c-a5-unlock266-build.log`. Apple has no Android broadcast handoff and remains build 264. Physical visual retest is still required.

Build 266 was installed in place on A5 R52Y90C9XST; package query confirmed 2.3.6 / 266 and update time 18:32:36. Cold launch succeeded. App data was preserved; visual lock/unlock confirmation remains with the user.

### 2026-09-24 — Retain Android page composition during system unlock, build 267

The user confirmed build 266 suppresses the locked panel, but the Main Screen still refreshes. Source inspection shows the access gate's early return disposes the entire protected page even for WAITING_FOR_SYSTEM_UNLOCK. Build 267 keeps the existing page composition mounted during that state and presents an opaque, secure, full-screen modal cover last. Back navigation and pending captured-video opening are deferred; operational dialogs are withheld until unlock acceptance. Cold launch, explicit lock, and timeout recovery still use the ordinary locked gate. Existing authentication policy is unchanged. Page mount/dispose diagnostics now allow the physical retest to distinguish recomposition from actual teardown.

Android build and 20 authentication policy tests passed. Build log: `/tmp/r2c-a5-unlock267-build.log`. These unit tests validate authentication policy, not Compose retention or visual smoothness; a physical lock/unlock retest remains required. Apple uses a separate obscuring path and remains build 264.

A5 R52Y90C9XST in-place installation and cold launch succeeded. Package query confirmed 2.3.6 / 267, updated at 19:08:23; app data was preserved. Visual continuity and mount/dispose evidence across a user-performed lock/unlock remain pending.

### 2026-09-25 — Apple adaptive live-video buffering

Apple's native live path now queues decoded frames and matching camera telemetry, using Android's shared native adaptive timing functions and buffer-target tuning. Android behavior is unchanged. Apple adds bounded retained-surface memory and uses display callbacks for presentation; local recordings and AVFoundation HLS fallback keep their existing pacing. Buffer/dequeue/display-submission diagnostics distinguish source timing from display backpressure. Portable/native/Swift tests and application builds are tracked in `docs/validation/2026-09-25-apple-buffered-live-video.md`; physical iPad smoothness and cross-platform field equivalence remain unverified.

### 2026-09-25 — Apple display callback throughput correction

Build 268 field diagnostics exposed sustained overflow despite a 700 ms adaptive target. Apple now coalesces overdue presentations against the same adaptive timeline, relocks substantial source-rate changes promptly, and reduces redundant SwiftUI publications. Presentation skips are explicitly separate from memory-overflow drops. This differs deliberately from Android's independently timed rendering worker; shared target and rate-adjustment functions remain unchanged. Callback-jitter regressions and limits are documented in `docs/validation/2026-09-25-apple-render-callback-correction.md`.

Build 269 was installed in place and launched on Ken’s iPad. The user tested it and reported “That was fantastic.” This is operator confirmation of the tested playback improvement; broader cross-platform field equivalence remains unverified.

### 2026-09-25 — Bounded video telemetry research capture

Android and Apple share first-20-per-layout SEI discovery capture with 64-layout and 2 MiB text caps, complete chunked payloads, summary counts and off/on reset. Both preserve original MediaMTX recordings when research capture has been enabled; Apple retains a sibling pre-normalization MP4 and Android retains application-private fragments. Capture covers H.264 SEI, not every RTMP control/data message, and does not decode AirSense reports. Validation and field instructions: `docs/validation/2026-09-25-sei-discovery-capture.md`.

### 2026-09-25 — Android video frame notifications

Android stops publishing every displayed frame into Compose state; only explicit pending clue captures request a frame-driven retry. Exact frame counts and native frame/camera association are retained. Apple already separates exact counts from throttled UI updates. Focused tests and build passed; physical A5 playback improvement requires retest. See `docs/validation/2026-09-25-a5-playback-ui-correction.md`.

### 2026-09-25 — Android field builds without coverage probes

A5 live profiling found extensive main-thread work in JaCoCo probes. Device coverage is now opt-in; unit-test coverage and release settings are retained. Build 273 was verified free of probe strings in all DEX files and installed in place on the A5 Pro. Apple is unaffected by this Android build setting. Playback improvement remains pending retest; see `docs/validation/2026-09-25-android-field-build-coverage.md`.

## 2026-09-25 — App acknowledgement and software license separation

Android and Apple now show a 247-word operational acknowledgement, version 2026-09-25.1, with individual acknowledgement and no bespoke software release or fee-based cap. Both expose the complete unchanged Apache license and notices offline and the existing platform-specific privacy information. The main menu's read-only terms view uses the same screen. Hosted-service contracting is separate; a review draft was prepared without changing or deploying the tracker intake flow.

## 2026-09-26 — 2.3.6 (285) release preparation

Both platforms retain complete admitted track geometry with a shared one-second recording gate and latest-only CalTopo LiveTrack updates spaced at least five seconds after completion. Routine position metadata logs and RTMP acknowledgment chatter were removed; shared relay timing now summarizes every 60 seconds, with slow reads reported at most every five seconds and a final failure summary. Android no longer logs each native relay line twice, drops per-point UI messages, and uses the same 60-second/five-second limits for its FFmpeg processing diagnostics. Apple retains its existing native diagnostics; Android-specific FFmpeg stage counters remain intentionally platform-specific. Apple build 284 field testing confirmed post-flight DCP cleanup, uninterrupted local video during WAN failure, final 104-point track, and successful delayed clue publication; the operator removed that clue after testing and subsequently reported another successful outage clue test and five-second-or-longer LiveTrack spacing. Build 285 full gates and final-candidate physical checks are tracked in outputs/release-2.3.6-285.

## 2026-09-27 — 2.3.7 (286) narrow-screen header

Android Main Screen now separates the title/Teams selector from a wrapping row of proximity, bridge, and conditional alert controls. The title and Teams label each remain one line with ellipsis; the credential menu retains full labels. Horizontal safe-area insets are preserved. Apple already presents proximity outside the navigation title and needs no matching header change. Both marketing versions, build numbers, and release-note resources are synchronized to 2.3.7 (286).

Android debug build and 25 proximity regression tests passed before the version bump. The user reviewed the installed 2.3.6 (285) change on the A5 Pro and reported that it looks fine. The original SM-S931U narrow-phone reproduction and the larger-font/device matrix remain unverified. Candidate validation and Google Play findings are tracked in release-notes/2.3.7/verification.md.

Google Play's 2.3.6 edge-to-edge feedback is traced and addressed in the 2.3.7 candidate by updating AndroidX Activity 1.8.2 to 1.12.4 and consuming all safe drawing insets at the operational page root and startup acknowledgement. This is Android window-system work; Apple continues using SwiftUI safe-area behavior without a parallel dependency change. Maintained AndroidX still contains compatibility color setters, so the deprecated-API advisory is not claimed cleared. Full details and remaining physical checks are in release-notes/2.3.7/play-feedback.md.

## 2026-09-27 — Completed-flight confirmation eligibility (2.3.7 build 287)

Android and Apple now retire automatic confirmation eligibility when a flight ends. A retained LIVE listing, repeated old aircraft snapshot, or removal/reappearance of the same publisher cannot reopen Update Saved Drone. A later aircraft receive timestamp or a different identified publisher connection permits the next flight's confirmation. Unknown publisher identity is not proof of a new session; late resolution of the retired unknown identity also does not rearm the prompt. Save remains per flight, Ignore remains in force, and the active page stays mounted.

Both platforms log retirement, the first suppression, and reactivation with aircraft receive time and publisher identity. Android additionally reports separate decoded and rendered frame ages/counts; Apple reports decoder age. Frame display activity is not used to rearm confirmation. These diagnostics identify confirmation decisions; they do not claim to resolve why a powered-off publisher remained LIVE in the original A5 capture. Validation: docs/validation/2026-09-27-completed-flight-confirmation-fix.md.

## 2026-09-29 — Standalone publication and intermittent connectivity (2.3.7 candidate)

Both platforms retain per-flight map choices and recover interrupted publication. Shared public release notes now describe standalone publication, retry after intermittent/partial connectivity, restart recovery, completed-upload handling, and network-restoration check refresh. Apple metadata is synchronized from the canonical notes.

Android build 303 separates completed archive upload from LiveTrack cleanup and accepts missing-LiveTrack 400/404 responses, matching Apple's existing deletion behavior. Android persists a cleanup-only stage across restart. Its 435 data/publication tests and APK build passed. User retest confirms a subsequent standalone flight reached the incident map, with noticeable delay; copied journals mark it published and contain no pending recovery entries. This is one successful field retest, not comprehensive outage qualification. Old unresolved records may replay once if prior completion cannot be established.

The confirmation-button and Follow-control iOS fixes are built/tested in source but remain uninstalled. Installed release-note content remains unchanged until the next device update.

## 2026-09-29 — Expired pending confirmation presentation

The iPad flight-end model guard did not retire an already pending sheet, allowing it to reappear much later. Both explicit telemetry end and reconciled video-only end now clear only the matching presentation. Android already clears its pending dialog on flight end. Three new lifecycle/presentation regressions, the full Apple core suite (468 tests), and signed device build passed. Details: docs/validation/2026-09-29-ipad-stale-confirmation.md. Source fix remains uninstalled pending device update and physical review.

### 2026-09-29 clue description parity (2.3.7)

- iOS now uses Android's clue-description field order, labels, units, heading precision, and DEM wording, and appends the captured designator and drone telemetry to published clues. RID position and complete DJI SEI position remain distinct from the projected clue location. Snapshot metadata is retained while the form is open.
- Shared capture-summary fixture is checked by both platforms; Apple tests cover the full available RID/DJI telemetry block, alternate coordinate formats, missing values, and heading wrap.
- Source availability remains a limitation: Apple's observation model does not currently carry Android's vertical-rate field or generic stream RID candidates. Those optional fields are omitted when unavailable; this is an outstanding data-model gap, not an OS restriction.
- Device installation and physical CalTopo clue verification are pending for this change.

### 2026-09-29 Live View network identity refresh (2.3.7)

Both platforms refresh SSID and controller RTMP endpoints on network events and recheck local identity every three seconds while active. Android now observes the SSID and endpoints together; Apple catches same-path Wi-Fi identity changes and refreshes before account requests on foreground return. Android endpoint/identity tests, Apple regression suite, and both builds passed. Device installation and physical network switching remain pending; see [validation](validation/2026-09-29-network-identity-refresh.md).

### 2026-09-29 shared thumbnail / LiveTrack update interval (2.3.7)

Both platforms now use the existing thumbnail preference to limit LiveTrack position-update frequency, with matching “Thumbnail & LiveTrack update interval” labels, 0.5–60-second limits and 5-second default. Pending work respects runtime changes and keeps latest-only publication. Android focused tests, Apple full suite, and both builds passed; physical timing and layout verification pending. See [validation](validation/2026-09-29-shared-update-interval.md).

### 2026-09-29 retained iPad Live View network header follow-up

Build 304 device logs show the SSID and controller RTMP address changing internally during the reported flight, despite the stale display. Removed captured network arguments from the retained Apple Live View navigation path; the header now directly observes shared network state and logs snapshot receipt. Android already uses directly observed Compose state. Apple tests passed; physical URL/SSID refresh remains unverified. See [device evidence and limits](validation/2026-09-29-ipad-retained-network-header.md).

### 2026-09-29 Bridge chip navigation and session warnings

Both platforms replace title-bar page swipes with Bridge RSSI chip navigation, including returning from full-screen Live View. Added menu separation. Settings exposes a session-only Bridge audio warnings switch, enabled at fresh app startup. Physical verification remains pending. See [validation](validation/2026-09-29-bridge-chip-navigation.md).

### 2026-09-29 Android full-screen input isolation

Moved Android video pan/zoom handling below the camera/settings/control layer, matching Apple's existing separate gesture surface. User-reported full-screen camera failure had no capture invocation while double-tap succeeded. Physical fix verification pending; see [review and evidence](validation/2026-09-29-android-fullscreen-controls.md).

### 2026-09-29 camera divider clearance and declined-drone video prompts

The Android camera gesture mitigation failed physical testing. Follow-up identifies overlap with the invisible collapsed split-divider restore target; camera trailing insets now clear that target on both platforms. Both platforms also keep declined RID-only flights quiet while allowing a new concrete local video publisher to offer confirmation once, without automatically publishing. See [camera retest evidence](validation/2026-09-29-android-fullscreen-controls.md) and [confirmation validation](validation/2026-09-29-declined-drone-video-confirmation.md). Installation/physical validation pending.


### 2.4.0 — Personal CalTopo maps and photo clues (build 315)

Both platforms support persistent personal login, explicit Org/Ma-Org/Personal
credentials, native personal map browsing, username/map labels, personal account
folder priority, and account-bound photo clue publication/retries. Personal media
is scoped to explicitly authorized clue IDs, with correct personal/workspace
ownership and reuse after lost responses. Live Android private-map photo upload,
image readback and repeated-upload behavior passed. Normal iPad snapshot publication was confirmed by the user and the 09:41:07
device log; physical WAN-loss qualification remains separate. One
synthetic backend image is retained because CalTopo rejects backend DELETE, while
all test map objects were removed. See [validation](validation/2026-09-30-personal-photo-clues-2.4.0.md).


### Apple 2.4.0 (316) — Tracker identity choice and personal map refresh

Added Apple parity with Android’s explicit existing/new tablet reconciliation after Tracker sign-in, including previously authorized installs. Corrected Apple artifact refresh to use the selected personal session. The interrupted iPad test coincides with the assistant’s installation at 09:43:20; 87 CalTopo publication points survived in its journal. 43 focused mobile checks and the signed build pass; Apple build 316 was installed with explicit approval. The server iOS enablement passed 162 checks but remains undeployed. Identity selection, CalTopo recovery, and Tracker archive verification remain pending. See [evidence and limits](validation/2026-09-30-ipad-interrupted-flight-and-device-identity.md).


### Android 2.4.0 (316) — Personal map initialization

Fixed the A5 Pro’s null track-folder error and stale shutdown flag when personal login bypasses organization initialization. Personal connections initialize shared map state without verifying Teams credentials; active shutdown remains guarded. All 40 focused tests and the debug build pass. Build 316 installed in place on A5 Pro with explicit user approval, launched, and version verified. Physical connection retest is pending. Apple uses a separate initialization path. See [device evidence](validation/2026-09-30-a5-personal-map-initialization.md).

### 2026-09-30 — Live video telemetry map focus

- Android and Apple: when a live video stream first resolves to map telemetry, select that drone even after an earlier viewport adjustment or another drone selection. Follow enabled centers it at the current scale; Follow disabled leaves the viewport alone.
- Track resolved aircraft for the map session across pane recreation, telemetry loss, and reconnect, so repeat updates do not override a subsequent manual pan. Simultaneous new matches do not choose an arbitrary drone.
- Android follow centering no longer applies a minimum zoom. Existing ordinary viewport restoration remains in place.
- Validation: 26 focused Android tests and Debug build passed; 8 focused Apple core tests and unsigned generic iOS Debug build passed. No device installation or physical RTMP/telemetry arrival test was performed.

### 2026-10-09 — Optional camera ground footprint (2.5.0rc3, build 341)

Both platforms show two short edge-directed strokes at each projected camera
corner, with a separate bounded four-ray local S1M terrain pass and dashed
coverage/range clipping. Camera footprint is saved per aircraft in the Drone
Inspector, defaults off, and disabling it stops its terrain work. The A5 Pro
recording exposed the initial terrain/corner coupling and repeated heavy jobs;
these were corrected before the release candidate. Focused geometry/pose tests,
both device builds and installs passed. The user reported improvement after the
corner-first correction. Full release gate and store evidence is tracked in the
rc3 release record; live-flight accuracy and terrain-boundary qualification are
separate evidence. See [validation](validation/2026-10-09-camera-footprint.md).

### 2026-10-13 — Local Maps testing candidate (2.5.1, build 343)

User-authorized TestFlight beta for Local Maps and on-device regional mapping.
The shared build number is 343 on both platforms. Apple host/native tests,
Android mapping host tests, two distinct regional models in an isolated iPad
simulator, and the unsigned arm64 release archive passed. No physical device
was used as a release-test dependency. This is a beta qualification, not a
claim of completed field testing or full mapping parity; remaining differences
are recorded in `apple/ANDROID_UI_PARITY.md`.

The initial signed export failed because the configured provisioning-profile
name was stale. Export succeeded using the installed active profile
`RID2Caltopo Apple TestFlight 2026-10-09`, with its certificate matching the
installed Apple Distribution identity. Signature, entitlements, version and
archive checks passed. Apple accepted the upload without errors (delivery
`2624f794-a5fe-4f98-a4cc-53dbfc32dbfc`).

- IPA SHA-256: `960c19d8d440a39add87ad9891b13de3578a46023da26528431df3ad34dd0530`.
- Source-manifest SHA-256: `4e318fff44fdbbfc01c2048f0cb51a8c68246fe0b510658da94ab59912e67212`.
- Candidate source was rechecked unchanged after upload. The working-tree
  candidate remains uncommitted; no release tag was created over unrelated
  pending work.
- No Google Play upload or physical-device installation was performed.
- App Store Connect processing completed as `VALID`; internal build state is
  `IN_BETA_TESTING`. Build 343 was verified in the existing `R2C_AppleTests`
  internal group's build list. The external state remains
  `READY_FOR_BETA_SUBMISSION`; no external review was requested in this run.
- The TestFlight “What to Test” entry describes Map pane → gear → Local maps,
  original photo intake, foreground reconstruction, regional navigation, and
  the beta's current storage/transfer limitations.

### 2026-10-13 — Mapping UI correction (2.5.1, build 344)

Corrected Apple mapping UI against Android's existing dialogs, following the
user's explicit parity requirement. Local maps is the sole mapping entry point
under Map pane Settings; the old Map Folders creation action was removed.
Library cards, ordering, assignment chooser, Define Map Mission fields and
presets, mission detail sections, completed/all-original reconstruction actions,
result inspector and foreground progress follow Android. Native file/share
pickers and the disclosed browser-transfer backend difference remain.

The full device-independent release gate passed. Mapping tests include selected
originals, preserving all source photos, exact storage accounting, −60° route
exports and blocked −45° preview exports. Headless iPad renders were inspected;
interactive UI navigation was not automated because Simulator.app is absent.
Two different regional GLBs rendered successfully in the release simulator test.
No A5 Pro or physical iPad was used or changed.

Signed export verified and upload accepted without errors, delivery
`a5340b19-f02e-4f68-9339-c12605c21f1a`.
IPA SHA-256: `f5f62800a96546c0a52cb65ed1207d38551067a6e248c09dc6712f13f7bb4215`.
Source manifest SHA-256: `061d1420b965a25c18f89cf98f20a5da9a3ef0644bba56cf0b4fd15ad7de40cd`.
All 295 source files were checked unchanged before and after upload. No release
tag was created over the mixed pending working tree. Evidence and screenshots:
[validation](validation/2026-10-13-mapping-ui-parity/README.md).

#### Local acceptance required before distribution

The user clarified the release boundary: prepare and install a local candidate,
wait for their local testing, and obtain explicit approval of that build before
any TestFlight upload. Automated release checks do not replace user acceptance.
No further TestFlight actions were performed after this clarification.

Build 344 was subsequently exported with the existing Apple Development profile
and installed directly on Ken’s paired physical iPad as an in-place update from
342. Device inventory confirmed 2.5.1 (344), and app launch succeeded. This was a
user-requested local installation, not an automated release-test dependency.
Local user testing is pending; this is not distribution approval.

#### Build 344 withdrawn from TestFlight — 2026-10-13

At the user's explicit request, expired build 344
(`a5340b19-f02e-4f68-9339-c12605c21f1a`). App Store Connect read-back confirmed
`expired: true`, `internalBuildState: EXPIRED`, and `externalBuildState: EXPIRED`.
The directly installed development build on the local iPad was not changed.
Do not upload another candidate without the user's explicit approval after
local testing.

### 2026-10-13 — Local correction candidate 2.5.2 (345)

Restored Map Folders → area assignment → Map on iOS. It opens the existing
Define Map Mission screen with the selected assignment, actual incident name
and launch location. This planning shortcut and the consolidated Local maps
mission/results list coexist; removing the shortcut was an incorrect
interpretation of the user's consolidation request.

Shared marketing version bumped from 2.5.1 to 2.5.2 and build from 344 to 345.
Development-signed arm64 build and signature validation passed. Installed as
an in-place update on the local iPad for user acceptance. No TestFlight upload
or other publication was performed. Functional user testing remains pending.

### 2026-10-13 — Restore Android assignment Map shortcut

Restored Map Folders → area assignment → Map on Android as well. Area polygons
expose the action; route assignments retain zoom but do not offer area mapping.
The callback opens the same Define Map Mission planner used by Local maps,
carrying the selected feature, incident name and fresh launch fix.

Source comparison confirms both platforms now have the assignment shortcut and
Local maps → New flight → assignment chooser; matching planner field order,
five capture presets, mission/result actions and reconstruction progress labels.
This is a source-level mapping UI audit, not a claim of complete feature parity
or completed hands-on testing. Browser-vs-Cloud transfer and external-storage
capabilities still differ as recorded in apple/ANDROID_UI_PARITY.md.

Android debug build and 186 host tests passed, including area-vs-route/marker
eligibility regression coverage. Version remains the local 2.5.2 (345) candidate.
No publishing or TestFlight changes were performed; user acceptance is pending.

### 2026-10-13 — Local iOS transfer startup fix, 2.5.2 (346)

The transfer screen called preferredIPv4Address() without any NWPath/interface
information. The selector intentionally considers only explicitly identified
Wi-Fi/Ethernet interfaces, so this call returned nil and the listener never
started. The UI nonetheless displayed blank credentials and active-session text.

The screen now observes the existing network diagnostic center, preferring the
wired address then Wi-Fi, and restarts on address changes. Credentials and active
text appear only after listener readiness. Missing addresses, waiting, failure
and expiry have explicit feedback; Retry connection is available. Stopped and
stale sessions clear credentials and cannot overwrite a newer session's state.
The monitored network does not require a successful Internet route.

Host tests verify listener URL/port, six-digit credentials, pairing, bounded
resumable upload, and wired/Wi-Fi address selection. Local iPad acceptance is
still required. No upload or publication is authorized by this correction.

Build 346 compiled and passed development signature verification. Installed
in place on the paired iPad; device inventory confirmed 2.5.2 (346) and launch
succeeded. User verification of the connection screen and controller pairing
on the field network remains pending. Nothing was uploaded.


### 2026-10-13 — Native Pilot 2 local candidate (2.5.2, build 347)

Replaced Apple's browser-only mapping connection with the Android Open Platforms
page and native workspace, mission-library, WebSocket/MQTT and signed MinIO
original-transfer services. Shared page assets prevent separate controller
workflows. Device-only Keychain setup, receipt persistence, checksum verification,
mission/camera matching, completed-selection handoff, and retained unmatched
originals are implemented. Physical DJI controller qualification is still pending;
HTTP is implemented, Apple HTTPS provisioning is not. iPad foreground operation
remains required. No beta upload or publication is authorized.

Android's disabled HTTP action was traced to 1 cm/px (about 29 m) combined with
30 m canopy/terrain and a required 15 m margin. Both platforms now explain the
required height and resolution. The Android action footer no longer contains a
large description that obscures the reason; connection settings remain reachable.

Host validation: 120 Android mapping tests, 8 Apple mapping XCTest cases,
576 Apple core tests, and the shared native-page JavaScript checks passed.
Native protocol tests exercise actual localhost HTTP/WebSocket sockets, signed
single/multipart upload, controller registration, valid original completion,
restart persistence, rejected corruption and preservation of unusable originals.
See `docs/validation/2026-10-13-native-pilot-ios.md` for qualification boundaries.


### 2026-10-13 — Automatic DJI provisioning (local iPad 348)

Corrected the missing administrator provisioning path on Apple. Device-only
Keychain enrollment and encrypted automatic import now mirror Android's
operator experience. The explicit Android deployment helper reads the saved
credentials inside the target app UID, re-encrypts them for the verified iPad
recipient, and exports no plaintext. The local deployment script checks the
recipient fingerprint and the iPad's accepted-envelope receipt. No release gate
requires a physical device, and the helper is excluded from release APKs.

Host recipient/tamper/native-protocol tests passed; development-signed iPad 348
was installed and launched. After the A5 Pro was reconnected, the explicit
deployment completed successfully. The iPad confirmed the accepted envelope hash
and configured Keychain status; no plaintext credentials were displayed or
transferred through the Mac. No distribution operation occurred. Manual entry
should not have been presented as a requirement.

### 2.5.2 local candidate 351 — reconstruction positioning resilience

- Both platforms use the same shared solver fallback when too few laser targets match image features: fixed nominal camera intrinsics, recorded camera baseline, explicit unverified-height/scale warning. Non-fixed positioning metadata now receives conservative GNSS priors and an uncertainty-aware displacement check; fixed-RTK retains its tighter limit.
- Both retain image connectivity and reprojection checks and preserve originals. Known-ground-truth native fixtures cover missing laser anchors and an inaccurate GNSS camera position. Apple end-to-end tests cover non-fixed originals without laser measurements; Android mapping unit tests remain device-independent.
- Local builds installed on the A5 Pro and iPad. Actual-flight acceptance is recorded in [the reconstruction validation record](validation/2026-10-13-nonfixed-reconstruction.md). No distribution or release approval is implied.

### 2.5.2 local candidate 352 — combined regional display

- Both native 3D screens now default to all regions together through the shared viewer, with individual-region controls retained. Shared coordinate and altitude transforms support Android and existing/new iPad exports. Combined source meshes have an explicit 32 MiB memory budget; larger collections still require individual-region viewing.
- Android selected mission details now display before storage scans; A5 Pro MapTest metadata load measured 732 ms.
- Both local builds installed. A5 Pro combined/individual viewer checks and device-free regressions passed. Remaining MapTest geometry gaps are quantified in [the audit](validation/2026-10-14-maptest-gaps/README.md); display completion is not geometry-quality acceptance.

### 2.5.2 local candidate 354 — surface refinement and projection

- Android and Apple call the same native local height refinement and adaptive triangle builder. Both keep 0.4 m regional spacing, preserve unknown heights, and invalidate obsolete product checkpoints without repeatedly filtering retained geometry.
- Shared 2D/3D texturing now prefers near-overhead visible rays and avoids interpolating across large height discontinuities. Oblique photos remain in the geometric solution. MapTest's major pool/roof/car ripples were corrected without inventing lens coefficients; nominal calibration remains explicitly unverified.
- Both local tablet builds installed; no TestFlight/App Store distribution. The A5 Pro rebuilt the existing 121-photo MapTest, and its combined/individual WebView acceptance passed. Target mesh coverage improved from 88.6% to 96.6%; remaining gaps are documented, not hidden.
- Device-free Android mapping, Apple end-to-end, shared native geometry/projection, and shared viewer tests passed. Physical-device acceptance remains opt-in. Evidence and limitations: [surface refinement validation](validation/2026-10-14-surface-refinement/README.md).

### 2.5.2 local candidate 355 — mission and result timestamps

Android and iOS mission details now label plan generation, first-photo capture (camera-local time), and each result's generation time separately. Result cards omit the legacy capture-time suffix and sort by generation time, newest first; unknown generation times sort last and remain explicitly unavailable. Generation labels include seconds and the device time zone. Android now preserves `processedAt` through layer JSON round trips. Existing manifests require no reconstruction or migration. Android reuses the library's cached original-header lookup off the UI thread; iOS uses its photo inventory metadata.

Device-free checks: Android MappingLayerTest (3 tests) and Swift MappingMissionTests (12 tests), including generation/capture separation, microsecond ISO parsing, time-zone display, and metadata round trips. MapTest's three existing manifest generation times resolve to Oct 14 09:23:11 PDT, Oct 14 08:59:36 PDT, and Oct 13 21:07:46 PDT. Local tablet installation only; no TestFlight or App Store publication.

### 2.5.2 local candidate 356 — stereo consensus and source-photo seams

Both platforms retain four competing stereo-height modes and choose the most-supported qualified mode. A shared native graph-cut seam stage places source changes where overlapping photos agree, with nearest-view constraints, preserved unknown cells, bounded memory/stack fallbacks, and cancellation/progress feedback. The same source selection colors 2D tiles and 3D surfaces. Old geometry/product checkpoints invalidate appropriately; Android restores verified sparse tracks and sample-scale intrinsics when upgrading saved camera solutions. No changes to the capture pattern or original photographs.

Android mapping suite: 126 tests, 0 failures/errors, 1 skipped; focused height-consensus and sparse-checkpoint fixtures also passed after final changes. Apple reconstruction/export/resume: 2 tests passed. Shared native source selection, nonzero lens projection, seam/unknown/cancellation/bounded-depth and height-consensus fixtures passed. Local installs only; no external distribution. Evidence and physical acceptance are in `docs/validation/2026-10-14-photo-seams/README.md`.

356 local acceptance completed: all 121 retained MapTest originals, both regions, 1,376.645 seconds with stereo recomputed; actual combined/individual Android 3D viewer passed. Final local installs confirmed on both tablets. Actual 2D coverage is 99.3417%; mesh coverage remains approximately 96.58%. Small artifacts and canopy gaps remain; see the actual-tablet comparison and metrics in the validation directory.


### 2.5.2 local candidate 357 — mission descriptions and obstacle clearance

Both planners now show the selected capture profile's own concise description and organize capture settings, obstacle clearance, route estimate and storage. Technical capture details remain collapsed. The new optional maximum obstacle-top input is feet above takeoff, converted to meters in `parameters.maximumObstacleHeightMeters`. It is independent of the canopy surface used for overlap, so an isolated tower does not densify the entire route. Blank explicitly means unassessed. Mission creation and saved-route loading reject entered obstacles leaving less than the existing 15 m planning allowance. Height is not automatically changed. This is a global height estimate, not point-obstacle routing or collision avoidance.

Device-independent verification: Android MappingMissionTest/DjiMappingRouteTest 8 tests passed; Swift MappingMissionTests/MappingFlightRouteTests 18 tests passed. New fixtures exercise 200 ft conversion, all exportable capture patterns, unchanged photo estimates, invalid values, and saved-route clearance revalidation. Both local builds target 2.5.2 (357); no store/TestFlight distribution.

Operator feedback on candidate 356: propane tank improved, but outbuilding and entryway discontinuities were worse than the first result. Those reconstruction issues remain unresolved. Candidate 357 changes only planning and does not claim to repair them. The prior changes were generic height fusion and source-photo seam algorithms, not site-specific image edits.

### 2.5.2 local candidate 358 — reconstruction seam regression

The operator reported 356's building/entryway regression. Shared native seam planning now applies the renderer's visibility rule, with height sampling at the actual ray location instead of the maximum surrounding corner. A/B seam decisions include their boundary against a third photo. Both platforms invalidate rendered products with `photo-seams-v2` / `regions-v6-visible-seams-mesh04` while retaining verified geometry and 0.4 m mesh spacing. No site-specific masks or source-photo choices; no new capture or original modification.

Android: 127 mapping tests, zero failures/errors, one skip. Apple: two device-free reconstruction/export/resume tests. Native regression fixtures cover roof-adjacent rays, real occlusion, unknown support and third-photo boundaries, alongside existing seam/cancellation/geometry checks. Build 358 installed locally on both tablets; no external publishing. Full-image host replay retains assignment coverage (99.3318%) and improves marked discontinuities; minor irregularities remain. Physical A5 acceptance details and before/after evidence are maintained in `docs/validation/2026-10-14-seam-regression/README.md`.


Candidate 358 physical acceptance: MapTest `04d2913d-93e3-441b-91ea-99aa4e109e45`, generated Oct 14 14:23:01 PDT, completed in 1,098.637 seconds with 121 originals. Actual before/after tiles inspected; both height arrays unchanged and assignment image coverage retained at 99.3318%. Combined 3D loaded all 221,260 triangles. Individual-region checks were invalid while the tablet was dozing/locked; the test now requires an interactive unlocked device. After the user unlocked the A5 Pro, final combined/individual-region selector acceptance passed (1 test, 7.691 seconds; `/tmp/r2c-358-viewer-unlocked.log`). Both native viewers additionally use explicit region resource identities with shared device-free loader tests. Final local 358 apps installed on both tablets; no publication.

### 2026-10-14 — Physical iPad MapTest acceptance, local 358

Independently reconstructed the same 121 Android originals on the iPad. Both 0.4 m regions render together in the production WKWebView; individual region views also passed. Actual saved outbuilding/entryway tiles are closely consistent with Android 358, with minor residual artifacts. Target mesh coverage: Android 96.5808%, iPad 96.6847%; 2D coverage: 99.3417% / 99.3632%. Full-image/mesh counts differ because Apple clips exports to the assignment and 5 m border. See [physical acceptance evidence](validation/2026-10-14-ipad-maptest/README.md).

Fixed an Apple-only persistence issue found during the install check: saved map references now resolve relative to the current data container, including migration of prior absolute references. Both tile and 3D access use it. Three device-free relocation/security tests pass. The opt-in device harness remains excluded from normal builds and protected by the existing authentication gate when explicitly compiled. No store publishing.

### 2.5.2 local candidates 360–361 — shared depth fusion and 3D scale

Both platforms use the same disk-backed all-vote depth fusion, retaining later
supported modes and deterministically selecting an upper supported mode on tied
separated surfaces. Physical 121-photo MapTest runs and both-region viewer checks
passed on both tablets. Coverage is about 96.6% 3D / 99.42% 2D; large height-field
gaps remain and are explicitly documented. Local 361 additionally packages the
same feet/meters 3D reference scale, with perspective-center labeling and zoom
updates. Both normal 361 apps installed locally; no publication.

Evidence, rejected intermediate result, tests, and limitations:
[all-vote fusion validation](validation/2026-10-14-all-depth-votes/README.md).
A future separate metric/imperial settings task is recorded there.

### 2026-10-15 local mapping follow-up (2.5.2 build 365)

- Both planners use one maximum obstacle-top height above takeoff for clearance
  and brush/tree photo spacing; the duplicate canopy-height input was removed.
  The input is required for brush/tree planning. Existing saved plans retain their
  original parameters. Obstacle shape/location routing is outside this change.
- iOS planned mission list timestamps now use the local-time formatter already
  used in mission details. Capture timestamps retain camera-local labeling.
- iOS deletion confirmation keeps operation state independent of alert dismissal.
  A dedicated simulator test verifies cancel, results-only deletion, and confirmed
  whole-mission deletion; it does not depend on a physical tablet.
- Shared projection now checks every camera ray for measured obstruction and
  prefers clear sightlines over unknown-only fallback sightlines. See
  `docs/validation/2026-10-15-ray-visibility/README.md` for local MapTest evidence.

### 2026-10-15 adjustable mapping clearance and bounded rasters (local 366)

- Android and iOS expose the same per-mission clearance margin beneath maximum
  obstacle top, default 15 m (about 49 ft), in the selected display units.
  Both route validators honor it; older plans default to 15 m.
- Both native packages share a 256 MiB LRU image-mapping cache rather than
  retaining every full-resolution RGBA mapping for a region. Projection rules
  are unchanged. Mapping failures now include the OS error.
- Both transfer status messages distinguish extra IR images from rejected
  visible originals. The new iPad flight retained all 330 visible originals;
  controller-side additional IR capture remains under investigation.
- Host/native parity, Android mapping tests and an iOS simulator planner UI test
  pass without connected physical devices. Local-device evidence is recorded in
  [build 366 validation](validation/2026-10-15-clearance-raster-cache/README.md).


### 2026-10-16 — Mapping candidate 2.5.2 (379), local regression pending

Both Android/A5 Pro and iOS/iPad have version 2.5.2 build 379 installed locally.
The user reports the latest reconstruction results look fine on the iPad and
plans a complete regression on both devices. This is a positive operator check,
not completed cross-platform regression or release approval. Distribution remains
unapproved; no upload, publication, or device installation was performed during
this release-note update.

Changes since the preceding ledger entries include incident-independent Local
Maps browsing and larger 3D inspection on iPad; consistent mission deletion that
closes the selected Pilot connection; VIS-only route export; shared Pilot 2
connection recovery and asynchronous automatic-original-return confirmation;
durable marker-cleanup retries; 3×/7× route and camera support with preserved
requested resolution; and separate telephoto capture/transit speeds. The actual
reported route now exports 1.0 m/s capture and 4.0 m/s transit. A fresh route is
required for these speed changes. The suggested 10 m/s transit speed is not yet
implemented. Camera Photo Resolution 4K and Image Ratio 4:3 remain a Pilot 2
check: automatic camera-resolution setting/verification is not claimed.

Shared reconstruction now accounts for focal length and position uncertainty at
initial triangulation while retaining final geometry checks. Geometry failures
can produce an explicitly approximate reference-plane image projection with zero
measured-depth support; the shared viewer retains that warning in combined
regional displays. The copied 102-photo flight completed through the Apple host
pipeline with all 102 cameras, about 29,000 stereo-supported cells and 0.38 sample
pixel reprojection RMS. These are internal quality measures, not independently
surveyed position/height accuracy. Host validation exercises the actual Android
JNI adapter and shared C API, plus Apple export/checkpoint recovery, without
requiring either physical tablet. See
[telephoto and recovery validation](validation/2026-10-15-telephoto-mapping/README.md),
[connection validation](validation/2026-10-15-pilot-connect/README.md), and
[marker cleanup](validation/2026-10-15-marker-cleanup/README.md).

Canonical 2.5.2 operator notes and the store metadata mirror are synchronized.
The Xcode resource reference was corrected from 2.5.1 to 2.5.2; Android already
resolves notes from the current marketing version. Installed build 379 packages
are unchanged, so these updated in-app notes will appear in the next build.

### 2026-10-16 — local Android build 380: deletion during library refresh

- A5 Pro crash at 12:43:10: Kotlin FileTreeWalk asserted after a map directory disappeared during `MappingLayer.allLocal`, called by the Local Maps refresh coroutine. The assertion is an Error, so the UI's Exception handler did not catch it.
- Replaced the four library product-presence scans with a deletion-tolerant scanner. Missing directories are empty branches; card aliases remain supported and alias cycles terminate. File deletion behavior and original-photo confirmation are unchanged.
- Host tests: MappingLibraryFilesTest (3), MappingFlightDeletionTest (4), MappingLibraryEntryTest (4), all passed. Tests deliberately remove files/directories during scanning and verify remaining products and card aliases.
- Apple audit: AppleLocalMappingModel queues mission refresh and removal on the same serial DispatchQueue and handles thrown errors. It does not use Kotlin FileTreeWalk; no matching implementation change is needed. iPad remains on local build 379.
- Local Android installation succeeded after the operator confirmed both devices were quiet; package-manager verification confirmed 2.5.2 (380). Physical deletion retesting remains with the operator. No store or TestFlight publication.

### 2026-10-16 — local build 381: wide-camera photo return

Both platforms accept aircraft ZoomCamera metadata for a wide mission when the recorded equivalent focal length verifies 24 mm, and recheck eligible retained mismatches on saved-connection reopening. The A5 Pro's 74-photo SwampArea flight was misclassified: all headers confirm 24 mm and 4032 × 3024. Camera policy, Pilot 2 and recovery host tests passed; both local builds passed. Both local installations succeeded after closed-session confirmation; installed version 2.5.2 (381) was verified on each tablet. Actual A5 Pro recovery verified after authentication: all 74 retained originals accepted, completed group ready=true, and the enabled “Reconstruct completed set · 74 originals” action is visible. Temporary connection closed; left mission details ready for operator testing. See docs/validation/2026-10-16-wide-camera-return/README.md. No publication.

### 2026-10-16 — local build 382: completion, overzoom, wide speed

- Android checks recovered completion after cloud startup and uses the same persisted completed-selection concept as iPad for automatic reconstruction. Prior status files no longer permanently suppress new completed selections.
- Both route generators round wide capture speed down to tenths as already done for telephoto. The actual iPad half-inch/pixel brush survey now exports 3.0 m/s instead of 3.0821566 m/s; resolution and transit speed are preserved.
- Android's osmdroid cache retains visible native parent tiles while overzooming; iPad does not use this cache. Host collection/panning regression passes.
- Cloud-route pencil remains unavailable in the observed Pilot 2 UI; no controller editing support claimed. Details: validation/2026-10-16-map-zoom-and-completion/README.md.

### 2026-10-17 — local build 383: adjustable capture speed

Both planners expose the same maximum capture-speed field in ft/s or m/s according to unit settings, defaulting to 4 m/s. Persisted capture limits are independent of transit speed, and both previews show the effective capture/transit speeds. Both route exporters cap speed by photo spacing and round down. Legacy plans remain compatible. Matching host tests exercise limits, Imperial conversion, exported WPML and invalid values. Evidence: validation/2026-10-17-capture-speed/README.md.

### 2026-10-18 — local build 384: separate transit speed

Both planners now expose independent Transit speed in the same ft/s or m/s units as capture speed. Both exporters preserve capture speed when transit changes, with legacy-plan compatibility. The same UI text limits the setting to first-waypoint/resume travel and identifies Return-to-Home as aircraft/Pilot 2 controlled. Details: validation/2026-10-18-transit-speed/README.md.

### 2026-10-19 — final local verification candidate 2.5.2 (396)

- Both export assignment-named, georeferenced lossless Deflate GeoTIFFs. Full saved
  resolution remains the default. The adjacent, unchecked `Limit to 40 MB for
  CalTopo` checkbox uses actual compressed size and only falls back to lower saved
  zooms when required. Both show the selected size/zoom and any reduced detail,
  invalidate prepared sharing when the option changes, and preserve cancellation,
  partial-file cleanup and source data.
- Reviewed recent 2.5.2 unit, library/deletion, camera, transfer/recovery,
  capture/transit, reconstruction/viewer and cleanup behavior. No new functional
  gap found in that scope. Shared packaged controller/viewer assets are identical;
  native pickers, removable-storage and background-operation differences remain.
- Moved remaining planner parsing/estimation and initial credential/storage access
  off UI execution paths on both platforms. Both release-note screens now load
  bundle files on workers. Two stale Android camera-action test expectations were
  corrected to assert the existing wide-camera selection sequence.
- Canonical notes/store mirror and both packaged notes match exactly. Full platform
  unit suites, shared native/JNI tests, JS viewer/controller checks and metadata
  validation passed. Both candidates use 2.5.2 (396); no upload/publication.
- Evidence and boundaries: [final verification record](validation/2026-10-19-final-verification/README.md).
  Final physical regression remains with the operator.

### 2.5.3 — multi-aircraft mission planning

- Both panels now enable Matrice 4T, Matrice 30 and Matrice 30T profiles, with
  matched geometry, pattern/clearance controls, conservative capture cadence,
  independent transit speed, model-specific WPML/Pilot 2 identifiers and photo
  lens matching. M30 variable zoom and thermal reconstruction remain outside
  this change; Matrice 400 remains disabled pending payload configuration.
- Apple aircraft changes now select an available camera as Android does.
- Mapping tests, model-filter/topology protocol tests, Android debug build,
  Apple Simulator app build and canonical notes checks pass. Hardware
  qualification is pending on the new aircraft; no field or interactive UI
  parity claim is made. Details: [validation](validation/2026-10-19-multi-aircraft-planning.md).

### 2.5.3 build 398 — Pilot 2 photo-return readback

- Shared controller page accepts equivalent numeric/string enum and boolean
  scalar responses, preserving strict readback and wrong-owner rejection.
  Failure messages now expose only safe response type/scalar diagnostics.
- Bridge regression reproduces the old failure with owner `"0"` and passes
  after the change. Actual M4T response type and live retest are pending.
- Both device builds package identical bridge bytes and notes. Details:
  [validation](validation/2026-10-19-pilot-media-setting-compatibility.md).

### 2.5.3 build 399 — remember mission aircraft

- Both platforms retain the Define Map Mission aircraft across panel closure and
  restart, using background preference I/O and ordered saves. Camera selection
  remains compatible with the chosen model; mission connection is disabled until
  the preference read completes.
- DataStore reopen and Apple independent-store/stale-write tests pass, along with
  aircraft-route regressions and both device builds. The M4T owner readback issue
  reported after build 398 is still under investigation; this change makes no
  new automatic-photo-return claim.
- [Validation](validation/2026-10-19-persistent-mapping-aircraft.md).

### 2.5.3 build 400 — retained Pilot connection page

- Both native servers require the shared controller-page revision for bootstrap
  and readiness reports; old retained pages receive explicit close/reopen steps.
- New HTTP and H5 regressions pass on both platforms; no download-owner check
  was relaxed. Exact old wording from the owner's controller indicates an old
  page, but actual owner readback still needs a fresh-page retest.
- [Validation](validation/2026-10-19-pilot-page-revision.md).

### 2.5.3 build 401 — narrow workspace header alignment

- Both platforms retain trailing alignment of the fullscreen/PiP/bridge/menu
  controls when the header wraps below its title. Very narrow control strips
  remain scrollable with the menu initially at the trailing edge.
- Wide layout retains leading title/trailing controls; no UI-thread I/O added.
  Both app builds pass; phone visual qualification/installation remain pending.
- [Validation](validation/2026-10-19-wrapped-header-alignment.md).

## 2026-10-19 — Pilot aircraft-presence diagnostic (2.5.3 build 402)

- Both platforms ship the same H5 diagnostic: failed download ownership checks
  distinguish no aircraft reported, aircraft reported, and unavailable query.
- Empty aircraft serial asks the operator to power on/link an aircraft; no
  serial is disclosed and automatic-photo readiness is not weakened.
- Regression and validation details: [aircraft diagnostic](validation/2026-10-19-pilot-aircraft-diagnostic.md).

## 2026-10-19 — Protected Android DJI setup recovery (development build 403)

- Prepared Debug-only iPad-to-Android protected deployment, mirroring the existing
  Android-to-iPad administrator workflow; shared application registration remains
  encrypted separately for each installation.
- iPad 403 installed; Android remains 402 pending explicit credential-transfer
  authorization required by automatic approval review. No transfer occurred.
- Details: [protected recovery](validation/2026-10-19-android-pilot-credential-restore.md).

## 2026-10-19 — DJI recovery and release guards (2.5.3 build 404)

- Owner authorized the protected iPad-to-A5 Pro credential transfer; receipt
  verification confirms the A5 Pro imported the exact recipient-bound envelope.
- Both devices updated in place. Android now prepares bundled DJI setup on a
  startup worker; setup status/certificate reads also run off Main.
- Both release paths reject missing protected input and verify packaged assets;
  all three hash-matched 2.5.2 artifacts reproduce the missing-asset failure.
- Public fresh-install provisioning policy remains an owner decision; a sealed
  bundle for one tablet is not universal store provisioning. No store upload.
- Evidence: [credential recovery](validation/2026-10-19-android-pilot-credential-restore.md).

## 2026-10-19 — App-wide DJI registration correction (build 406 candidate)

- DJI registration is app-based, as the owner clarified. Both clients now import
  one shared registration without tablet enrollment, using FAA-style transport
  obfuscation and protected local Keychain/Keystore storage.
- Both release gates now reject missing/corrupt shared registration and reject
  the earlier per-tablet envelopes; they verify exact packaged bytes.
- Supersedes the policy-choice language and per-device release model above.
- Real app-wide registration capture requires explicit authorization demanded by
  automatic approval review; only synthetic candidate packages are prepared.
- Details: [app-wide registration](validation/2026-10-19-app-wide-dji-registration.md).

## 2026-10-19 — App-wide registration bundled and installed (2.5.3 build 406)

- Owner explicitly selected bundled shared registration for this release and
  deferred tracker provisioning. Real app-registration capture is authorized
  and complete; the earlier capture-approval block above is resolved.
- Both packages contain identical real registration input, distinct from the
  synthetic fixture, and identical Pilot page bytes.
- iPad and A5 Pro independently report build 406 and matching registration
  import status/receipt in protected storage. Installed in place; data preserved.
- No tracker deployment or store publication. Pilot/controller retest is pending.

## 2026-10-24 — Apple privacy and review candidate 2.5.4 build 407

- Shared version authority and both Xcode configurations use 2.5.4 (407), with
  new canonical notes preserving the shipped 2.5.3 source. Apple packaging is
  qualified; no Android distribution build or store publication is claimed.
- Public policy covers both clients' media/catalog, voice, controller/photo,
  identity, diagnostic and deletion paths. Apple purpose strings, About & Privacy,
  settings, review notes and twelve-category manifest/catalog are aligned.
- Existing media/approval/worker behavior was preserved. Source wording
  distinguishes outgoing microphone muting from full-duplex hardware activity,
  previews from full-session media, and advance remote-control authorization.
- Full Apple native/Swift/shared gate, fresh Simulator viewer and signed export
  passed. An independent local S3 SDK test passed after its stale page-revision
  header was corrected; product behavior did not change for that test repair.
- Exact-build physical acceptance, privacy-policy publication, live store
  declarations, reviewer access and owner rights/export decisions remain pending.
- Evidence: [candidate validation](../release-notes/2.5.4/validation.md).
- Owner subsequently requested installation on both populated tablets. iPad
  received a development-signing export of the tested Release archive; A5 Pro
  received a matching development APK. Both independently report 2.5.4 (407),
  launched successfully, and retained checked durable files after private backups
  and in-place updates. No store upload or full hardware acceptance is implied.

## 2026-10-24 — Revised release notes and credential disclosure (build 408)

- Both devices now run 2.5.4 (408), with byte-matched revised release notes and
  consistent, scoped credential-report wording. Android also has the direct
  policy link and an explicit disclosure of existing Crashlytics use.
- Corrected the shared policy's blanket no-analytics claim. Android uses existing
  Firebase Analytics/Crashlytics; Apple does not bundle them. Collection settings
  and recording/sharing/approval behavior were not changed.
- Fresh backups, in-place updates, durable-file checks and normal launches passed.
  Seventeen focused diagnostic tests and fresh Apple package/signing checks passed.
  The full gate remains build-407 evidence; field qualification is still pending.
- Evidence: [build 408 validation](../release-notes/2.5.4/validation-408.md).

## 2026-10-24 — Credential transfer removal and privacy clarification (build 411)

- Both clients reject legacy credential file/QR transfers and credential-bearing
  map packages. Map-only packages and tracker enrollment remain supported.
- App settings backups contain allowlisted preferences and aircraft mappings.
  Existing local CalTopo and organization credentials persist across launches,
  updates and settings restore; a backup does not enroll a new device.
- Android system backup stages sanitized settings only. Apple private credential
  stores are excluded from container backups; Keychain items are device-bound.
  Apple system backup may recover Keychain items onto the original device. No
  new passcode requirement or erase-on-passcode-removal policy was enabled.
- About & Privacy uses map tile package terminology and a camera icon; public
  metadata no longer advertises retired credential imports. Recording, sharing
  and microphone behavior are unchanged.
- Backend validation: 1,614 Android host tests, 140 XCTest and 590 Swift Testing
  tests passed on 409; 411 adds copy-only compilation/package checks and focused
  renamed-label tests. See [final validation](../release-notes/2.5.4/validation-411.md).

## 2026-10-24 — Isolated CalTopo browser startup correction (build 412)

- Final 411 device logs exposed a provider/startup race: the isolated browser
  could initialize cookies before its directory suffix was configured.
- Configure the existing suffix in attachBaseContext before providers are
  published. Saved cookies, sign-in data and process isolation are retained.
- Twenty-five focused session/security host tests passed. Final package,
  normal-launch and crash-buffer evidence is recorded in
  [build 412 validation](../release-notes/2.5.4/validation-412.md).

## 2026-10-24 — About & Privacy content parity (build 413)

- Shared section order and 24 paragraphs/permission rows now match exactly.
  Android gains the omitted video/recording, camera/microphone, controller/photo
  and deletion explanations. The direct policy link is under Privacy on both.
- Separate camera/microphone rows use appropriate icons on both native layouts.
- Only actual service/storage/OS/control differences remain: Firebase, Keychain,
  Drive/iCloud, system permission indicators, MapKit and Apple reset controls.
- This is explanatory text and icons only. Recording, sharing, approvals, saved
  credentials and backup behavior are unchanged. See
  [build 413 validation](../release-notes/2.5.4/validation-413.md).

## 2026-10-24 — Clear controller/media/microphone disclosures (build 414)

- Both clients now use generic controller/local-browser transfer wording and
  introduce MediaMTX's existing RTMP ingest role before Capture Streams.
- Shared microphone text explains outgoing mute and continued incoming audio.
  Corrected the earlier overbroad common hardware warning: Android already calls
  setAudioRecording(false); Apple keeps its two-way system audio session active
  for incoming sound. Separate platform paragraphs disclose those real behaviors.
- Runtime audio, recording, sharing and credential behavior are unchanged.
  All 24 common rows still match; the public policy source is corrected locally.
- Evidence: [build 414 validation](../release-notes/2.5.4/validation-414.md).

## 2026-10-24 — Diagnostic-sharing context (build 415)

- Both clients introduce selected log days as part of sending diagnostics to the
  developer. Replaced vague service-exchange wording with named CalTopo, tracker
  and video features controlled by their own settings.
- All 24 shared privacy rows remain matched. This is static copy only; no runtime
  data flow, permissions, audio, credentials or backup changes.
- Reviewed the Terms ending against both local acceptance stores. Existing Terms
  text and acknowledgment version/fingerprint remain unchanged; it distinguishes
  individual operational acknowledgment from separate service agreements.
- Evidence: [build 415 validation](../release-notes/2.5.4/validation-415.md).

## 2026-10-24 — Individual operational acknowledgment (build 416)

- Removed organization-representation qualifications from the notice ending and
  checkbox. Both checkboxes now say "I have read and understand these operational
  warnings." Complete notice text remains matched across platforms.
- Notice version 2026-10-24.1 requires explicit acknowledgment once for the revised
  text. Existing records are retained; installation tools do not accept for users.
- Three Android and two Swift existing persistence/change-detection tests passed.
  Saved credentials, recording/sharing and operational files are unchanged.
- Evidence: [build 416 validation](../release-notes/2.5.4/validation-416.md).

## 2026-11-18 — Read-only archive and Capture Streams safeguards (2.6.0)

- Field 2026-11-17/18 (Galaxy Tab S11 Ultra): Capture Streams was found off and a search
  flight was not recorded; the next morning the SD card remounted read-only and the Flight
  Storage pop-up flickered.
- Shared logic, same names and strings: `ArchiveWritabilityTracker` (sticky read-only/I-O
  verdict, rechecks only on remount, folder pick or at most every 5 minutes),
  `ArchiveWritabilityText`, the "Not capturing stream" policy and Capture Streams log
  lines. Android: `storage/ArchiveWritability*.kt`, `video/NotCapturingStreams.kt`.
  Swift: `R2CCore/ArchiveWritability.swift`.
- Both platforms: every Capture Streams change is logged with old value, new value and
  source; the setting is logged at each media server start; turning it off in Settings asks
  first; turning it on (Settings or the panel) switches recording through the MediaMTX API
  without restarting live video; the compact "Not capturing stream: <drone>" panel offers
  Confirm and Turn on Stream capture.
- Android only (intentional):
  - Removable SD card archive: the read-only alert ("Use tablet storage" / "Manage
    Storage"), the red map chip and Flight Storage status line, and the automatic fallback
    that keeps recordings and session logs in app storage and copies them once the archive
    is writable. iOS flight storage is the app container (no removable volume), so the
    tracker is shared but not wired to an alert.
  - Settings backup/restore and import: a missing saved value loads ON, the backup agent
    never backs up the blank default, and a restore/import that would turn capture off keeps
    it ON with a notice. iOS keeps Capture Streams in UserDefaults (default ON) and its
    settings transfer does not carry it.

## 2026-11-18 — Nothing outlives the session (2.6.0, build 446)

- Ken, 2026-11-18: "When the user terminates the app, I don't want it continuing to use
  resources." Losing focus or locking the display mid-session stays valid on both platforms:
  locked-screen monitoring, spoken warnings and the video relay continue until Quit, a
  Recents/window swipe, back-out or the idle timeout.
- Android: `ScanningService` never asks Android to restart it (`START_NOT_STICKY`
  everywhere); a start with no intent and no app UI stops at once. Field evidence: after
  the 2026-11-18 A5 crash, a sticky restart ran a headless low-latency Bluetooth scan and
  Desk Pod reconnects. If Android kills the app mid-session, monitoring stays off until the
  operator reopens it (Ken's choice). `AppIdleAlarmReceiver` cancels itself and does no work
  without a session. The scanner holds the `location` service type only while a scan that
  needs it is on, and toggling Wi-Fi scanning re-promotes the service. Bluetooth RID still
  needs it: `BLUETOOTH_SCAN` is declared without `neverForLocation`, so BLE results need
  location access, which a background service has only with the `location` type. Dropping
  it for Bluetooth-only scanning waits on a separate `neverForLocation` decision so that
  locked-screen Bluetooth monitoring keeps working. Android 15 dataSync limit: `MediaMTXService.onTimeout` stops
  the relay (recording stops, the segment closes and staged recordings sync in `onDestroy`)
  and reopening the app restarts it; `CaltopoPersonalAuthService.onTimeout` stops.
- iOS: no Bluetooth restoration, significant-change or region monitoring, so nothing
  relaunches the app (unchanged). Prewarmed and background launches are logged
  (`launch=prewarm|background|foreground`) and do no startup storage work; cleanup of
  abandoned temporary files, legacy folders, backup flags and the mapping-storage check run
  on first activation. `CLBackgroundActivitySession` is held from session start to full
  cleanup alongside the existing background-location flags (behavior unchanged).
- Install pre-check: `tools/device_install/install_precheck.py`.

## 2026-11-18 — Storage failures never stop the app or live video (2.6.0, build 446)

- Field 2026-11-18 (Galaxy Tab A5 Pro): after an SD card swap, app-private folders still
  linked to the old card (4A21-0000). Every launch crashed: recorder preparation threw
  "Reconnect the storage holding unfinished-recordings" on the `mediamtx-recording-sync`
  worker, and the restarted process then hit a Compose snapshot read of `MediaMTXStatus`.
- Android: "Reconnect the storage holding …", "Reconnect the previous Archive Dir …" and
  "… is no longer available" are a typed `ArchiveStateUnavailableException` (a soft
  unavailable error, same messages). Storage jobs on plain executors are wrapped by
  `StorageJobGuard` (MediaMTX recording sync, flight recovery lanes, diagnostic log writer,
  recording start check); recorder preparation falls back to temporary staging.
  `MediaMTXStatus` is a `StateFlow`. Retained state on a card that is not in the tablet
  raises one alert (merged into the archive-storage alert) with a map chip and Flight
  Storage line; nothing is deleted or moved, and remounting that card clears it.
- iOS: no unguarded equivalent (start-up storage errors are caught, status objects are
  `@MainActor`), and there is no removable card. For the same rule, a recordings folder that
  cannot be created now starts the media server with recording paused on a temporary folder
  (`RecordingRootChoice`) instead of failing the start.

## 2026-11-18 — Map work pauses the idle timeout on both platforms (2.6.0, build 446)

- Ken, 2026-11-18: "I would expect that downloading map tiles or processing local map images
  would count as being busy. It would be a bad thing if either of those activities were
  interrupted due to an idle timer."
- Rule (both platforms): while any download or mapping lease is held the maximum-idle timeout
  is suspended; when the last one finishes, fails or is cancelled the full countdown restarts
  from that moment. Leases are counted, so one job ending never un-pauses another.
- iOS (new): `IdleDeferralSet` (R2CCore) backs `AppleApplicationCleanupCenter`. Offline map
  download keeps its on/off source; new leases cover original-photo import, Pilot 2 photo
  transfer (start → stop), reconstruction (start → finish on success, failure or cancel),
  GeoTIFF export, original-photo preview/share preparation and the device acceptance import.
- Android: offline download (`MapOfflinePrepRuntime`), Pilot 2 transfer (`DjiCloudManager`),
  transfer (`MappingTransferManager`), reconstruction (`MappingProcessingManager`) and the
  mapping/3D viewer screens were already covered. Gap fixed: GeoTIFF export now holds a
  `MappingWorkRuntime` lease (cancelled by an explicit Quit, like the other leases). Original
  photo share hands out existing files and does no processing.

## 2026-11-18 — A swapped SD card is not an error (2.6.0, build 446)

- Ken, 2026-11-18: the A5 kept showing "Previous SD card missing" after he moved card
  4A21-0000 to the S11U, put a smaller card (2C5D-1669) in the A5 and re-selected the archive
  folder in Manage Storage.
- Cause (A5 read-only diagnosis): the active archive folder on 2C5D-1669 was writable, but 15
  app-private links (queue-state, recordings, mapping, map archives, caches) still pointed at
  the working copy on 4A21-0000. Storage preparation stopped at the first one, so archive
  storage never became ready that session, and the notice was cleared only when the old card
  was reinserted, never on a folder pick. A leftover session log also still targeted
  4A21-0000:DroneTrax/tracks-17Nov2026.
- Android fix: with the active archive writable, a link to this app's working copy on an
  unmounted card is dropped and rebuilt on the active archive. Only the link (the pointer) is
  removed; nothing on any card is deleted. User work that stayed on the old card (recordings,
  mapping, clues, review notes, offline maps) is remembered in app-private storage and shown
  as a quiet Manage Storage note with Forget. Reinserting the card copies it into the active
  archive folder (never overwriting). Folder pick clears the notice at once and retries
  storage preparation. The map chip and pop-up are now only for the active archive folder
  (new "SD card is missing" wording when its card is removed). Leftover session logs for a
  swapped card go to the same day folder in the active archive.
- iOS: the archive is the app's Documents folder; there is no removable archive card, so the
  swap state cannot occur. The shared `ArchiveWritabilityText` gains the same `missing`
  wording so both tables match.

## 2026-11-18 — BTRX map chip only after this session's link (2.6.0, build 446)

- Ken, 2026-11-18: the A5 showed "BTRX: Inactive - BT Down" with no powered Desk Pod nearby,
  only because a Desk Pod had been paired before.
- Both platforms (shared `BtrxMapStatus.visibility`, fixture
  `test-fixtures/btrx/map-chip-visibility.tsv` read by Android and iOS tests):
  - "BTRX: Active" variants while the link is READY.
  - "BTRX: Inactive - <reason>" only after the link was READY earlier this app session.
  - "BTRX: Inactive - Connecting" for two minutes after an explicit user action (link turned
    on, pairing, confirm/re-pair/replace pod, a newly remembered Desk Pod, Android USB attach);
    Bluetooth off / No permission / Bluetooth unavailable still show inside that window.
    Then hidden if nothing is found.
  - Hidden otherwise: cold start with a saved pod that never answers, link off ("Link off" is
    gone), and any device that has never remembered a Desk Pod (the Bluetooth toggle alone no
    longer counts as set up).
  - Background reconnect is unchanged; the Desk Pod screen keeps its "Waiting for … to come
    back" / "Looking for the Desk Pod" detail.
- Android only: the Remote ID scan's periodic restart is deferred for a busy Desk Pod link
  only once that link has been READY this session (`BtrxRadioCoordinator.forgetSession` on
  link off / forget). iOS has no periodic Remote ID restart deferral.

## 2026-11-19 — Personal is the credential selection when Teams credentials cannot work (2.6.0, build 446)

- Ken, 2026-11-19: App Store 2.5.7 (436) on the Mac mini (Designed for iPad) showed
  "Credentials: Team: No Teams credentials" when connecting to a map, with no Teams
  credentials configured.
- Cause (iOS, present in 2.5.7 and HEAD before this fix): opening the map browser selected
  Personal, but with no stored personal credential `resolveRestoredProfileID` fell back to the
  default team profile even when that was empty, `restoreRememberedBrowseProfile` then cleared
  the Personal selection and the browser loaded team maps with no credentials. A fresh install
  also started with Team selected (`caltopo.usesPersonalCredentials` defaulted to false).
  Release builds ship no built-in team credentials on either platform; this is not a
  release-only difference.
- Both platforms (shared rules in `MapBrowserProfilePreference`, fixture
  `test-fixtures/caltopo/credential-selection.tsv` read by Android and iOS tests):
  - `teamUsable`: Teams credentials configured and the Tracker has not refused team access.
  - `resolveOpenProfileId`: Personal whenever team is not usable, and never an empty profile.
    A missing personal credential then opens the personal sign-in prompt (Credentials).
  - `initialUsesPersonal`: Personal is the launch selection with no Teams credentials (iOS
    `AppleCaltopoSettings`; Android already opened the personal sign-in dialog without them).
  - Team entries are disabled with "(not authorized by Tracker)" when the Tracker refused team
    access; with none configured the menu shows a disabled "Team: No Teams credentials
    configured" line. Android's map browser header shows the personal label instead of
    "Team: No Teams credentials".
  - Android: a header tap without Teams credentials already opened the personal sign-in
    dialog (StandAloneOptionsDialog); a remembered personal selection whose credential is
    missing now opens the sign-in prompt instead of falling back to an empty team when no
    team is usable.

## 2026-11-25 — Always-visible recording marker and connect warning (2.6.1, build 449)

- Field 2026-11-22 and 2026-11-24 (S11 Ultra, 2.5.8): two search flights were not recorded
  because Capture Streams had been off since 2026-11-18 and nothing on screen said so; the
  10 MB session log cap also dropped the rest of the evening's log. Ken, 2026-11-25: "Yes,
  add the safeguards and show the recording marker on the PiP too".
- Shared logic, same names, strings and timings: `RecordingMarkerPolicy` (red "● REC" only
  while MediaMTX's recorder is writing the path, grey "● REC…" for the first 10 s after a
  publish or recorder stop, amber "NOT RECORDING" with a reason: Capture Streams off,
  storage blocked, archive not writable, recording storage not ready, recorder not
  started), `RecordingConnectWarningPolicy` (once per publish), recorder start/stop events
  parsed from MediaMTX's `[recorder] recording N track(s)` / `recording stopped` /
  `no supported tracks found` log lines, and `SessionLogRollover` (10 MB). Android:
  `video/RecordingMarker.kt`, `video/RecordingStatus.kt`, `video/RecordingConnectWarning.kt`,
  `ui/RecordingMarkerUi.kt`, `data/SessionLogRollover.kt`. Swift:
  `R2CCore/RecordingMarkerPolicy.swift`, `R2CCore/SessionLogRollover.swift`,
  `App/AppleRecordingStatus.swift`.
- Both platforms: the marker sits top-right on every stream tile (full, split, inset and the
  compact PiP — `StreamTileChrome.recordingMarker` is shown at every size) and a chip leads
  the map status row while any stream is live. Tapping amber turns Capture Streams on when
  that is the reason, otherwise explains why. When a publish is not recording, the app says
  "Video not recording" and shows "Video is not being recorded" with "Turn on" as the
  default button ("Not now" also confirms that publish's Not-capturing panel), or the
  reason with OK when storage or the recorder is the problem. Session logs continue in a
  new Log_ file at 10 MB.
- Android only: a finished recording is synced whatever Capture Streams says now (the
  capture-off early return in `MediaMTXService` is gone); every settings restore, import and
  skipped backup is logged. iOS never had the early return or the 2.5.8 restore path; its
  log had no size cap and now rolls over at the same 10 MB.

## 2026-11-25 — Bearing-layer notice and status-row REC chip (2.6.1, build 450)

- Field 2026-11-25 (A5, 449): the map showed "Bearing layer: no reports from the paired
  Drone Pod" with no Desk Pod powered or connected (the layer setting auto-enables with
  BTRX, and a missing map-status chip was treated as "show the notice"). The Streams
  screen also had a redundant "● REC" in the top status row next to the marker already on
  the stream tile. Ken: the notice should not appear with no Desk Pod, and the tile
  marker is adequate.
- Shared rule, same on both platforms: `BtrxTelemetryRoute.mapShows` and `streamShows`
  now also require the Desk Pod link to be READY (`mapStatus.active`). The auto-enable of
  the bearing-layer setting is unchanged, but the layer, its status notice, popups and
  the steering overlay stay hidden until the link is up.
- The recording marker stays on every stream tile, including the compact PiP. The
  status-row REC chip is gone on both platforms (even if the map is full screen and the
  PiP is hidden: prefer no second chrome location).

## 2026-11-25 — Stream PiP waiting label and confirmation Inspect hold (2.6.1, build 451)

- Field 2026-11-25 (A5, 450, roughly 10:40–11:20 AM PT): Ken had PiP selected but saw only a
  full-screen map at first; the stream PiP appeared later. Separately, an Inspect button on
  the Drone Confirmation Panel opened the Drone Inspection panel, and cancelling inspection
  dismissed the confirmation panel before Mine / Not Mine.
- PiP delay was not caused by 450 (REC marker / BTRX route requiring READY). The compact
  stream PiP inset is shown in Map mode as soon as PiP is on, but with no live stream the
  compact tile was a black box plus the "Observation only" badge (the full "Waiting for
  controller" / RTMP setup text is hidden in compact, by design). The first LIVE publisher
  (`1sar7djmtrc4td`) arrived at 11:01:40 PT, about 84 s after the empty grid at 11:00:16 PT;
  decode still logged "render waiting for surface" until about 11:02:27 PT. Both platforms
  now show a short "Waiting for stream" label in the compact PiP immediately, still without
  the setup text or RTMP URLs.
- Inspect was added to the confirmation panel in 10d48b90 (2.5.0rc1, 8 Oct 2026) when the
  operational workspace was unified. Opening Inspect called `dismissConfirmationForInspection()`
  (Android) / set `pendingDroneConfirmation = nil` (iOS) and the remote ID was already in the
  prompted-this-flight set, so the panel did not return when inspection was cancelled. Ken
  confirmed the same Inspect dismiss on the iPad (450 session pid 2774, launched 11:20:39 AM PT).
  Both platforms now keep the pending confirmation, hide the panel only while Inspect is open,
  and restore it when inspection is cancelled until Mine or Not Mine is chosen. Pairing cancel
  and pairing-only save still dismiss as before.
- Evidence: host BTRX C tests 561 checks, 0 failures (Release and ASan/UBSan); anomaly ctest
  7/7, 0 failed; Android unit tests 2,844 (1 skipped, 0 failed; was 2,841); Swift 616 XCTest
  + 906 swift-testing, 0 failed (was 612 + 906; Mapping XCTest 74 with 1 skipped, unchanged).
  Android debug APK and iOS Debug device build (generic iPhoneOS, not installed) succeeded.
