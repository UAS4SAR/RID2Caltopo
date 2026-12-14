# RID2Caltopo mobile release runbook

This runbook covers coordinated Android and Apple releases. Android and Apple
are peer products: shared operator behavior, the marketing version, build
number, and release notes must remain aligned unless a reviewed exception is
recorded.

Automated tests, successful builds, device installation, Simulator evidence,
and physical field qualification are separate evidence levels. A store release
is not ready merely because a package builds or installs.

## Release roles and access

Name one **mobile release owner** for the version. Android and Apple builders or
testers may differ, but the owner reconciles their evidence and decides whether
the shared release is ready.

Use individual accounts and least-privilege roles. Builders need repository
access and the platform toolchain. Publishers additionally need their own
Google Play Console or Apple Developer/App Store Connect access. Signing keys,
API keys, profiles, and passwords must remain outside Git and must not be pasted
into issues, logs, or chat.

## Shared release preparation

### 1. Select one version and build number

`app/build.gradle` is the cross-platform version authority. Update:

- `versionMajor`, `versionMinor`, and `versionPatch` for the marketing version;
- `versionCode` to a new, never-before-published positive integer; and
- both Xcode build configurations so `MARKETING_VERSION` equals the Android
  version and `CURRENT_PROJECT_VERSION` equals the Android `versionCode`.

The build number cannot be reused after either store accepts it. A rebuild
after upload requires another higher build number on both platforms if the
release is to remain synchronized.

### 2. Prepare unified release notes

Create `release-notes/<version>/whats_new.txt` with a single `Latest changes:`
section. Keep platform names and comparisons out of public notes. Record
platform-specific changes, open gaps, and verified resolutions in the internal,
cumulative [platform parity ledger](docs/PLATFORM_PARITY_LEDGER.md), never in
app resources or store metadata. Preserve historical shipped notes as provenance.

Keep one operator-visible change per bullet. Update the Xcode
`whats_new.txt` resource reference to that canonical versioned file, then run:

```bash
tools/sync_release_notes.sh 2.0.4
apple/AppStore/verify-metadata.sh --marketing-version 2.0.4
```

Replace the example with the selected version. Review the rendered Android
in-app notes and the App Store metadata mirror, not only the source file.

The same `whats_new.txt` ships to Google Play and the App Store, and App Review
has rejected a release whose notes said "Android". Check the notes and the App
Store metadata for platform, device, or store names (Android, Google Play,
Samsung, iPad, iPhone, iOS, and similar) before either upload:

```bash
python3 tools/store_notes/check_store_notes.py            # version from app/build.gradle
python3 tools/store_notes/check_store_notes.py --version 2.0.4
```

It prints `file:line:term` for each hit and exits nonzero. The denylist is the
`DENYLIST` table at the top of `tools/store_notes/check_store_notes.py`. The
check also runs automatically in `apple/AppStore/verify-metadata.sh` (and so in
`apple/release-check.sh`), in `apple/archive-for-testflight.sh` even with
`--skip-release-check`, and in the Gradle `storeNotesCheck` task that
`releaseVerification` (and so `releaseCheck`, `assembleRelease`, and
`bundleRelease`) depends on. Use neutral wording such as "on all devices", and
keep platform-specific detail in the parity ledger.

### DJI app registration and fresh installations

DJI Cloud API registration belongs to RID2Caltopo and ships with every instance
of both mobile apps. Operators do not enroll each tablet or supply developer
credentials. Each installation imports the shared registration into its own
Keychain/Android Keystore; device-bound storage must not be confused with the
scope of DJI registration.

The private release input is `.local-deployment/dji-app-registration.json`, or
an explicit `R2C_DJI_APP_REGISTRATION` path on CI/another build host. Both builders
use the same file. It uses the existing FAA configuration obfuscation format,
with a content-integrity hash. This is client-side transport obfuscation, not
confidentiality against extraction of a distributed app. Registration values
must never appear as plaintext source files, logs, command arguments or test
fixtures. Keep the private build input outside Git and in durable storage.

The authorized debug administrator utility `capture_dji_app_registration.py`
can capture the working app registration from a configured iPad, without a
plaintext file on the Mac. It requires a development capture build and explicit
permission to distribute those registration values to all app instances. This
is a build-maintenance operation, not an operator installation step.

Release gates reject absent/corrupt shared registration and also reject the old
per-tablet sealed bundles. Android and Apple package the shared registration at
`dji-registration/registration.json`. They validate the final APK/AAB/archive/IPA
and compare the exact packaged bytes to the chosen input. The Xcode Release
build phase and archive/export checks enforce the same requirement even when
reusing an archive. Ordinary source-only Debug builds may remain unconfigured;
private development deployments use the same app-registration input as releases.

```bash
python3 -m unittest discover -s tools/mapping/tests -p 'test_dji_provisioning_gate.py'
./gradlew :app:verifyDjiReleaseProvisioning
python3 tools/mapping/verify_dji_provisioning.py --platform android \
  --artifact app/build/outputs/bundle/release/app-release.aab
python3 tools/mapping/verify_dji_provisioning.py --platform apple \
  --artifact apple/Build/TestFlight-CANDIDATE/RID2CaltopoApple.ipa
```

Release evidence must include both an upgrade and fresh-install bootstrap on a
separate qualification installation with no existing registration or enrollment.
Never uninstall or clear a populated operator tablet. Android/Apple unit tests
use the same synthetic registration fixture, exercise two empty stores, repair
missing protected credentials, and ensure failed writes never create a receipt.
Package checks and these isolated tests do not establish actual Pilot license
acceptance; qualify that on the exact store candidate before publication.

The hash-matched published 2.5.2 APK, AAB and IPA omitted the registration. Do not
claim they contain this fix, move their tag, or replace their evidence. Ship a
forward-fix candidate with a new build number through the normal release process.

### Bundled btrx firmware

Both apps carry the btrx LoRa firmware (`app/src/main/assets/btrx-firmware/`: the
`-dfu.zip` and `manifest.json`) for a later Bluetooth update. Release builds fetch it
automatically: `tools/btrx-firmware/fetch.py` reads the latest GitHub release of the private
repo UAS4SAR/btrx (through `gh`, logged in, or `GH_TOKEN`), takes the one
`btrx-rak4631-<sha7>-0x<build>-bno055-dfu.zip` and `SHA256SUMS`, checks the zip's sha256 against
`SHA256SUMS` and that `<sha7>` is the commit the `fw-v*` tag points to, and writes the zip and
`manifest.json` (tag, build, sha7, sha256, size, fetched-at). It never bundles an untagged or
draft release and never goes back to an older build. A release build fails if the fetch cannot
run or be verified, or if the bundled manifest was not fetched from a release; a debug build
warns and keeps the bundled firmware. Every build checks the zip against the manifest
(`fetch.py --check`, offline, for CI). Commit the result. Record the bundled tag in the release
evidence.

### 3. Review and stabilize the candidate

Before either store upload:

- inspect Google Play Console's **Test and release** page and expand every
  finding for the latest release; record the affected version/build, exact
  APIs and activities, and the disposition in the candidate's verification
  notes. Check the merged release manifest and matching R8 mapping for
  dependency findings; the app's source manifest alone is not sufficient.
  Advisory severity does not establish that a finding is unfounded;
- merge only reviewed release changes;
- review `git status --short`, the complete diff, and all untracked files;
- confirm no signing material, credentials, operational logs, recordings, or
  unrelated artifacts are included;
- run focused tests while changes are being developed; and
- run both full platform gates on the exact candidate commit.

If either platform finds a shared-code defect, fix it and rerun both affected
gates. Do not qualify Android and then silently change shared source while
building Apple.

## Android release

### Prerequisites

- A supported JDK and the Android SDK/NDK/CMake versions resolved by the Gradle
  project.
- A private root `keystore.properties` referring to the authorized release
  keystore. The file and keystore must not be committed.
- Firebase/Crashlytics access if symbol and mapping upload is expected.
- Google Play Console release permission for the publisher.
- At least one representative physical Android device for release-build and
  field checks.

### Build and automated gate

From the repository root:

```bash
./gradlew :app:releaseCheck :app:bundleRelease --console=plain
```

The release gate runs the protected-land check, the store-notes platform-name
check, JVM and native verification,
anomaly qualifications, tracker coordination tests when the sibling tracker is
available, and a signed minified release APK. `bundleRelease` creates the Play
artifact and also enforces release verification. Release builds upload the R8
mapping and native symbols through the configured Crashlytics tasks.

Expected artifacts:

- `app/build/outputs/apk/release/app-release.apk`
- `app/build/outputs/bundle/release/app-release.aab`
- `app/build/outputs/mapping/release/mapping.txt`

Verify and fingerprint the exact artifacts:

```bash
jarsigner -verify -strict app/build/outputs/bundle/release/app-release.aab
shasum -a 256 app/build/outputs/apk/release/app-release.apk \
  app/build/outputs/bundle/release/app-release.aab
```

Record the hashes and gate result in the release issue. If a gate is flaky or
host-load sensitive, record the first failure and its diagnosis before a rerun.

### Physical Android qualification

Install the release APK, not a debug build:

```bash
adb devices -l
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell dumpsys package org.ncssar.rid2caltopo | \
  rg 'versionCode|versionName|firstInstallTime|lastUpdateTime'
```

On the exact release build, exercise every changed workflow plus the applicable
field paths: launch disclaimer, organization/config import, Bluetooth and
bridge Remote ID, location/map and track publication, tracker coordination,
NOTAM status, archive creation/export, and any changed video or anomaly mode.
Retain device identifiers, screenshots, diagnostic bundles, and test notes.

Installation and version output prove only the installed artifact. They do not
prove radio reception, background behavior, network interoperability, thermal
performance, or field correctness.

### Google Play staged release

1. Commit and tag the exact qualified source as described below.
2. Upload the recorded AAB to an internal test release first.
3. Confirm Play reports the intended package, version name, version code,
   signing status, and release notes.
4. Install the Play-distributed build and repeat a focused physical smoke test.
5. Promote that same artifact through the approved testing/production track.
   Use a staged production rollout when the account and operating plan support
   it, and monitor crashes, ANRs, reviews, and field reports before expanding.

Do not rebuild between internal qualification and production promotion.

### Keep installed clients informed of available updates

After verifying that the intended Android build is available to the target users
in Google Play, update production Tracker's `R2C_RECOMMENDED_APP_VERSION_CODE`
to that build number through the Tracker release process. Set `R2C_UPDATE_URL`
to the RID2Caltopo Play listing and verify both values on the revision serving
production traffic. Do not recommend an unpublished or inaccessible build.

Use an older, validly enrolled Play installation to verify that its Tracker
connection produces the update prompt and that **Check Play** opens the correct
listing with an available update. Record the installed and recommended build
numbers. TestFlight notifications do not maintain this Android server setting.
The independent Play availability check supplements this path in newer clients;
already-installed older versions still depend on the Tracker recommendation.

### Android rollback

An installed Android version cannot be replaced with a lower `versionCode`.
Pause or halt the store rollout when possible, then prepare a forward-fix build
with a higher code. Record whether already-installed users require operational
guidance; store rollback controls do not remove an installed app.

## Apple release

### Prerequisites

- A supported macOS/Xcode environment with required command-line tools.
- An individual Apple Developer/App Store Connect account for the release team.
- Signing access for the application identifier and a valid distribution
  identity/profile, or permission for Xcode-managed signing.
- App Store Connect metadata, privacy declarations, review information, and
  agreements in a releasable state.
- Representative physical iPhone/iPad hardware for the required matrix.

Complete the current [App Review preparation checklist](apple/AppStore/APP_STORE_CONNECT_CHECKLIST.md#review-preparation-for-every-submission)
before submission. Attach exact-build hardware demonstration and protected-service
review access; use the [submission audit](apple/AppStore/SUBMISSION_AUDIT_2026-10-23.md)
to resolve remaining questions. Local metadata verification is not verification
of live App Store Connect declarations or reviewer access.

Store Apple credentials in the Keychain or the supported private
`~/.appstoreconnect/private_keys` location. Never commit them.

### Preflight, build, and automated gate

Set the values selected in `app/build.gradle` explicitly:

```bash
export R2C_DEVELOPMENT_TEAM=YOUR_TEAM_ID
export R2C_MARKETING_VERSION=2.0.4
export R2C_BUILD_NUMBER=126
apple/archive-for-testflight.sh --team "${R2C_DEVELOPMENT_TEAM}" --preflight
```

Then create and verify a distribution-signed IPA without uploading it:

```bash
apple/archive-for-testflight.sh \
  --team "${R2C_DEVELOPMENT_TEAM}" \
  --marketing-version "${R2C_MARKETING_VERSION}" \
  --build-number "${R2C_BUILD_NUMBER}"
```

Unless explicitly told to reuse an unchanged gate, the script runs the full
`apple/release-check.sh`: App Store metadata/privacy checks, protected-land
catalog checks, native XCFramework rebuild and symbol verification, portable
anomaly regression, color/person qualifications, Swift tests, a clean arm64
Simulator link, and a fresh unsigned device archive. It then exports and
verifies one signed TestFlight IPA.

The output path is printed by the command. Record the IPA SHA-256, version,
build, bundle ID, signing team, and gate result:

```bash
shasum -a 256 apple/Build/TestFlight-126/*.ipa
```

Do not use `--skip-release-check` unless the full gate just passed on exactly
the same source and the unsigned archive named by the command is the verified
one.

### TestFlight upload and physical qualification

Upload only after reviewing the signed IPA evidence:

```bash
apple/archive-for-testflight.sh \
  --team "${R2C_DEVELOPMENT_TEAM}" \
  --marketing-version "${R2C_MARKETING_VERSION}" \
  --build-number "${R2C_BUILD_NUMBER}" \
  --archive-path apple/Build/RID2CaltopoApple-unsigned-126.xcarchive \
  --export-path apple/Build/TestFlight-upload-126 \
  --skip-release-check \
  --upload
```

Replace the example build in paths with the selected build. The reuse command
must point to the unsigned archive produced by the immediately preceding full
gate. The separate export path prevents overwriting the locally verified IPA.
If that archive or source changed, run the full command again instead. Confirm
the exact source commit is tagged and pushed before adding `--upload`.

After App Store Connect processing, assign that exact TestFlight build to
internal testers first. Do not pass `--internal-only` for a build that may
proceed to external TestFlight or the App Store; that option marks the uploaded
build as permanently restricted to internal testing. Install the processed
build and complete [Apple release acceptance](apple/RELEASE_ACCEPTANCE.md),
including a fresh [device qualification
report](apple/DEVICE_QUALIFICATION_REPORT.md) for each required device.
Simulator or archive success is not physical proof.

Submit for App Review only after all required evidence is green. Release the
approved build publicly only after one final smoke test and review of the
current App Store Connect checklist.

### Apple rollback

Pause a phased release or remove the version from sale when appropriate. Apple
does not provide a true binary downgrade for users who already installed the
build; prepare a corrected build with a higher build number. Preserve the
failed artifact and evidence for incident analysis.

## Commit, tag, and publish the source

After both full gates pass and before any store upload, ensure the worktree is
understood and the release commit is pushed. Use the established synchronized
tag form:

```bash
R2C_MOBILE_VERSION=2.0.4
R2C_MOBILE_BUILD=126
git status --short
git tag -a "v${R2C_MOBILE_VERSION}(${R2C_MOBILE_BUILD})" \
  -m "RID2Caltopo ${R2C_MOBILE_VERSION} (${R2C_MOBILE_BUILD})"
git push origin main
git push origin "v${R2C_MOBILE_VERSION}(${R2C_MOBILE_BUILD})"
git describe --exact-match --tags HEAD
```

Choose the actual next version/build rather than copying these examples.
Store submissions must be built from that exact tag. If source changes after
tagging, create a new commit, higher build number, and replacement tag; do not
move a published tag.

## Coordinated release checklist

- [ ] Mobile release owner and platform publishers named
- [ ] One version/build selected in Android and both Xcode configurations
- [ ] Unified notes created, synchronized, rendered, and reviewed
- [ ] Google Play Test and release findings expanded, investigated, and recorded
- [ ] Complete diff/untracked-file and secret-hygiene review finished
- [ ] DJI app-wide registration bootstrap and exact store-candidate import/Pilot connection verified on a separate qualification device
- [ ] Protected DJI input and exact packaged asset verified on both platforms
- [ ] Android full gate, AAB signature, and artifact hashes recorded
- [ ] Apple full gate, IPA signature, and artifact hash recorded
- [ ] Android release APK physically qualified
- [ ] Exact TestFlight build physically qualified on required Apple devices
- [ ] Cross-platform tracker/CalTopo interoperability checked where affected
- [ ] Exact source commit reviewed, tagged, and pushed
- [ ] Android internal release checked before production promotion
- [ ] Apple internal TestFlight checked before App Review submission
- [ ] Store rollout monitoring owner and rollback/forward-fix plan assigned
- [ ] Production Tracker Android recommendation matches the available Play build; older-client prompt and Play link verified
- [ ] Final store versions, dates, links, and known issues recorded

Release-note details are in [the unified release-note guide](release-notes/README.md).

## Hosted license and relinking materials

The Apple target uses the pinned source-built WebRTC XCFramework. Prepare it
with `bash apple/Native/WebRTC/build-xcframework.sh` before building from a clean
checkout. Its recipe records GN-derived notices for both slices and regenerates
the shared legal resources.

Apple arm64 device Release builds prepare the corresponding source/object ZIP
under `apple/Build/ComplianceMaterials/<material-id>/`. The app contains only
license texts, the LGPL 2.1 section 6(c) written offer and
`legal/relink-materials.json`. License & Notices opens the public GitHub download.
The 72 MiB ZIP is not embedded in the app.

The material identity covers the app code UUID, dependency UUID, source,
compiled objects, native libraries, notices, and build/link scripts. Existing
verified cache entries are reused without recompressing or uploading them.
Re-signing or reinstalling alone does not require a new material release. A
change to relevant source or build inputs requires matching new materials.

`apple/archive-for-testflight.sh --upload` does this automatically before the
upload: it tags the release at `--relink-target` (default `HEAD`, which must
already be on GitHub), reuses or verifies an existing release for the same
materials, and uploads only after the public download is verified. For any
other distribution, publish the prepared artifacts first:

```bash
python3 tools/licenses/publish_apple_relink.py --app /path/to/RID2CaltopoApple.app --target REMOTE_COMMIT
```

Use an existing remote repository commit for the compliance tag. The command
creates a draft, uploads the ZIP/manifest/checksum, then publishes it without
changing the latest application release. Existing published assets are never
replaced. The attached relinking ZIP is authoritative; GitHub's automatic source
archives describe the tag commit and may not contain the working-tree materials.

Archive and IPA verification require the public release and matching GitHub
asset checksums. A local successful build alone is not distribution-ready when
its corresponding material set has not yet been published. Public downloads
must work without authentication. Retain every referenced release for at least
three years after its last referring build is distributed, and fulfill requests
at kjt@uas4sar.com if GitHub is unavailable. Keep an independent retained copy.

To see which releases could eventually be removed, run the list-only helper:

```bash
python3 tools/licenses/list_relink_releases.py
```

It marks a release live while a non-expired TestFlight build or an App Store
build refers to it, otherwise shows the date three years after its last
referring build was distributed (or after publication when no build is
found). It never deletes anything; delete a release only once it is listed as
eligible and the deletion is approved.

Native dependency changes require a new license review before refreshing the
reviewed native input hashes. Repeat the recipient replacement/relink test when
the relinking inputs or procedure change. Final production signing, live store
fields and device/media qualification remain separate release work.
