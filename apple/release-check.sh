#!/bin/zsh
set -euo pipefail

script_dir="${0:A:h}"
repo_root="${script_dir:h}"
if ! command -v cmake >/dev/null && [[ -x "$HOME/Library/Android/sdk/cmake/3.22.1/bin/cmake" ]]; then
    export PATH="$HOME/Library/Android/sdk/cmake/3.22.1/bin:$PATH"
fi
# CMake 4 rejects cmake_minimum_required(VERSION < 3.5) in vendored subprojects (ceres-solver asks for 2.8.0).
export CMAKE_POLICY_VERSION_MINIMUM="${CMAKE_POLICY_VERSION_MINIMUM:-3.5}"
native_mode=cache
archive_path=""
bundle_id="org.ncssar.RID2CaltopoApple"
version_major="$(sed -nE 's/^[[:space:]]*def versionMajor = ([0-9]+)$/\1/p' "$repo_root/app/build.gradle" | head -1)"
version_minor="$(sed -nE 's/^[[:space:]]*def versionMinor = ([0-9]+)$/\1/p' "$repo_root/app/build.gradle" | head -1)"
version_patch="$(sed -nE 's/^[[:space:]]*def versionPatch = ([0-9]+)$/\1/p' "$repo_root/app/build.gradle" | head -1)"
build_number="$(sed -nE 's/^[[:space:]]*versionCode = ([0-9]+)$/\1/p' "$repo_root/app/build.gradle" | head -1)"
marketing_version="${version_major}.${version_minor}.${version_patch}"
force_land_catalog_refresh=false

usage() {
    cat <<'USAGE'
usage: apple/release-check.sh [options]

Options:
  --rebuild-native        Rebuild every native library even when the shared
                          cache has a build of the current sources
  --skip-native-rebuild   Verify the XCFrameworks already in apple/Build
                          without consulting the cache or rebuilding
  --archive-path PATH     Keep the verified unsigned archive at PATH
  --bundle-id ID         Override CFBundleIdentifier for the archive
  --build-number NUMBER  Override CFBundleVersion for the archive (default: Android versionCode)
  --marketing-version V Override CFBundleShortVersionString (default: Android versionName)
  --force-land-catalog-refresh
                         Ignore the weekly protected-land catalog check cache
  --help                  Show this help

The default gate restores the reproducible native XCFrameworks from the shared
cache (tools/apple_native/native_cache.py) when their source fingerprint
matches, rebuilds them only after a real source or toolchain change, and
fails early unless each device library is the reviewed one recorded in
tools/licenses/native-runtime-inputs.json. It then runs shared/native tests
and anomaly qualifications, performs a clean Simulator link, and verifies a
fresh unsigned arm64 iPhone/iPad archive.

Set R2C_DEFER_RELINK_PUBLICATION=1 to verify the archive's relink materials
without requiring the GitHub release yet (archive-for-testflight.sh publishes
it before upload).
USAGE
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --skip-native-rebuild) native_mode=existing; shift ;;
        --rebuild-native) native_mode=rebuild; shift ;;
        --archive-path) [[ $# -ge 2 ]] || { usage >&2; exit 2; }; archive_path="$2"; shift 2 ;;
        --bundle-id) [[ $# -ge 2 ]] || { usage >&2; exit 2; }; bundle_id="$2"; shift 2 ;;
        --build-number) [[ $# -ge 2 ]] || { usage >&2; exit 2; }; build_number="$2"; shift 2 ;;
        --marketing-version) [[ $# -ge 2 ]] || { usage >&2; exit 2; }; marketing_version="$2"; shift 2 ;;
        --force-land-catalog-refresh) force_land_catalog_refresh=true; shift ;;
        --help|-h) usage; exit 0 ;;
        *) echo "Unknown option: $1" >&2; usage >&2; exit 2 ;;
    esac
done

print -r -- "$bundle_id" | grep -Eq '^[A-Za-z0-9][A-Za-z0-9.-]*[A-Za-z0-9]$' || { echo "Invalid bundle ID: $bundle_id" >&2; exit 2; }
[[ "$bundle_id" == *.* ]] || { echo "Invalid bundle ID: $bundle_id" >&2; exit 2; }
if [[ "$build_number" != <-> && "$build_number" != <->.<-> && "$build_number" != <->.<->.<-> ]]; then
    echo "Invalid CFBundleVersion: $build_number" >&2
    exit 2
fi
print -r -- "$marketing_version" | grep -Eq '^[0-9]+(\.[0-9]+){1,2}$' || { echo "Invalid CFBundleShortVersionString: $marketing_version" >&2; exit 2; }

python3 "$repo_root/tools/mapping/verify_dji_provisioning.py" --platform apple

mkdir -p "$script_dir/Build"
work_dir="$(mktemp -d "$script_dir/Build/release-check.XXXXXX")"
cleanup() { rm -rf "$work_dir"; }
trap cleanup EXIT

if [[ -z "$archive_path" ]]; then
    archive_path="$work_dir/RID2CaltopoApple-release-check.xcarchive"
else
    archive_path="${archive_path:A}"
    [[ ! -e "$archive_path" ]] || { echo "Archive already exists: $archive_path" >&2; exit 1; }
fi

echo "[1/10] App Store metadata and privacy policy"
"$script_dir/AppStore/verify-metadata.sh" --marketing-version "$marketing_version"

echo "[2/10] Protected-land source catalog"
python3 -m unittest discover -s "$repo_root/tools/protected_land_catalog" -p 'test_*.py'
land_catalog_args=()
$force_land_catalog_refresh && land_catalog_args+=(--force)
python3 "$repo_root/tools/protected_land_catalog/refresh_catalog.py" "${land_catalog_args[@]}"

echo "[2b/10] Shared Rust core"
"$repo_root/core/scripts/generate-bindings.sh"
"$repo_root/core/scripts/build-apple.sh"
"$repo_root/core/scripts/host-check.sh"

echo "[3/10] Native Apple dependencies"
python3 -m unittest discover -s "$repo_root/tools/apple_native" -p 'test_*.py'
case "$native_mode" in
    cache) python3 "$repo_root/tools/apple_native/native_cache.py" ensure --require-reviewed ;;
    rebuild) python3 "$repo_root/tools/apple_native/native_cache.py" ensure --rebuild --require-reviewed ;;
    existing) echo "Using the native libraries already in apple/Build (not rebuilt)." ;;
esac

media_root="$script_dir/Build/MediaMTX"
anomaly_root="$script_dir/Build/AnomalyCore"
ffmpeg_root="$script_dir/Build/FFmpeg"
plutil -lint \
    "$media_root/MediaMTXMobile.xcframework/Info.plist" \
    "$anomaly_root/R2CAnomalyApple.xcframework/Info.plist" \
    "$ffmpeg_root/R2CFFmpegMobile.xcframework/Info.plist" \
    "$script_dir/Build/Mapping/R2CMappingNative.xcframework/Info.plist"
for library in \
    "$media_root/device/libmediamtx_mobile.a" \
    "$media_root/simulator/libmediamtx_mobile.a" \
    "$anomaly_root/device/libR2CAnomalyApple.a" \
    "$anomaly_root/simulator/libR2CAnomalyApple.a" \
    "$ffmpeg_root/device/libR2CFFmpegMobile.a" \
    "$ffmpeg_root/simulator/libR2CFFmpegMobile.a" \
    "$script_dir/Build/Mapping/device/libr2c_mapping_runtime.a" \
    "$script_dir/Build/Mapping/simulator/libr2c_mapping_runtime.a"; do
    lipo -info "$library" | grep -q 'architecture: arm64'
done
for symbol in R2CFFmpegSetSEIDiscovery R2CFFmpegSessionCopyRenderDiagnostics R2CFFmpegSessionRenderAgeMilliseconds R2CFFmpegSessionCopyFrameWithCamera R2CFFmpegSessionCreate R2CFFmpegSessionCreatePlayback R2CFFmpegSessionDestroy R2CFFmpegSessionCopyLatestFrame R2CFFmpegSessionGetStatus R2CFFmpegSessionCopyLatestDJICameraTelemetry R2CFFmpegSessionCopyLatestDJISEIPayload; do
    nm -gU "$ffmpeg_root/device/libR2CFFmpegMobile.a" | grep "_$symbol$" >/dev/null
    nm -gU "$ffmpeg_root/simulator/libR2CFFmpegMobile.a" | grep "_$symbol$" >/dev/null
done
for symbol in R2CMediaMTXSetLogCallback R2CMediaMTXStart R2CMediaMTXStop; do
    nm -gU "$media_root/device/libmediamtx_mobile.a" | grep "_$symbol$" >/dev/null
    nm -gU "$media_root/simulator/libmediamtx_mobile.a" | grep "_$symbol$" >/dev/null
done
for symbol in R2CAnomalyCreate R2CAnomalyDestroy R2CAnomalyApplyConfiguration R2CAnomalyProcessBGRA R2CAnomalyFrameResultCopyBox; do
    nm -gU "$anomaly_root/device/libR2CAnomalyApple.a" | grep "_$symbol$" >/dev/null
    nm -gU "$anomaly_root/simulator/libR2CAnomalyApple.a" | grep "_$symbol$" >/dev/null
done
xcrun clang -std=c11 -Wall -Wextra -Werror \
    "$script_dir/Native/FFmpeg/tests/R2CH264PacketTests.c" \
    -o "$work_dir/R2CH264PacketTests"
"$work_dir/R2CH264PacketTests"
xcrun clang -std=c11 -Wall -Wextra -Werror \
    "$repo_root/native/tests/R2CDecodeRecoveryTests.c" \
    -o "$work_dir/R2CDecodeRecoveryTests"
"$work_dir/R2CDecodeRecoveryTests"
xcrun clang -std=c11 -Wall -Wextra -Werror \
    "$repo_root/native/tests/R2CDJICameraTelemetryTests.c" \
    -o "$work_dir/R2CDJICameraTelemetryTests"
"$work_dir/R2CDJICameraTelemetryTests"

xcrun clang -std=c11 -Wall -Wextra -Werror \
    "$script_dir/Native/FFmpeg/tests/R2CLiveFrameQueueTests.c" \
    "$repo_root/app/src/main/cpp/anomaly_runtime_budget.c" \
    -o "$work_dir/R2CLiveFrameQueueTests"
"$work_dir/R2CLiveFrameQueueTests"

xcrun clang -std=c11 -Wall -Wextra -Werror "$repo_root/native/tests/R2CSEIDiscoveryTests.c" -o "$work_dir/R2CSEIDiscoveryTests"
"$work_dir/R2CSEIDiscoveryTests"

python3 "$script_dir/Tests/sei-callback-thread-test.py"

echo "[4/10] Portable anomaly regression suite"
cmake -S "$repo_root/tools/anomaly_test" -B "$work_dir/anomaly-test" -DCMAKE_BUILD_TYPE=Release
cmake --build "$work_dir/anomaly-test" --target anomaly_test -j 1
"$work_dir/anomaly-test/anomaly_test" | tee "$work_dir/anomaly-test.txt"
grep -Eq 'Results: [0-9]+ passed, 0 failed' "$work_dir/anomaly-test.txt"

echo "[4b/10] BTRX bearing layer host tests (CBtrxBearing)"
cmake -S "$repo_root/tools/btrx_bearing_test" -B "$work_dir/btrx-bearing-test" -DCMAKE_BUILD_TYPE=Release
cmake --build "$work_dir/btrx-bearing-test" --target btrx_bearing_test btrx_bearing_replay -j 4
"$work_dir/btrx-bearing-test/btrx_bearing_test" --quick | tee "$work_dir/btrx-bearing-test.txt"
grep -Eq '^[0-9]+ checks, 0 failures$' "$work_dir/btrx-bearing-test.txt"
yawtest_log="$HOME/btrx-build-logs/yawtest-2021-Log_201714-card.txt"
yawtest_sei="$HOME/btrx-build-logs/yawtest-2021-sei-fields.csv"
if [[ -f "$yawtest_log" && -f "$yawtest_sei" ]]; then
    python3 "$repo_root/tools/btrx_bearing_test/convert_yawtest.py" --log "$yawtest_log" --sei "$yawtest_sei" --out "$work_dir/yawtest.bbv1"
    "$work_dir/btrx-bearing-test/btrx_bearing_replay" "$work_dir/yawtest.bbv1" | tee "$work_dir/btrx-bearing-replay.txt"
    grep -Eq 'BBREPLAY lines=[0-9]+ bad=0 reports_in=335 ' "$work_dir/btrx-bearing-replay.txt"
fi

echo "[5/10] Color and person-relevance qualifications"
(
    cd "$repo_root"
    ./gradlew :app:colorRealtimeQualification :app:personRelevanceQualification
)

echo "[6/10] Shared Swift and mapping parity tests"
# A fresh checkout has no apple/Build/Mapping/Fixture. R2CMappingPipelineTests writes
# that directory when given the path; mapping tests and test_jni_host.py then read it.
echo "Generating mapping fixture at $script_dir/Build/Mapping/Fixture (required on a fresh checkout)"
cmake_binary="${CMAKE:-$(command -v cmake || echo "$HOME/Library/Android/sdk/cmake/3.22.1/bin/cmake")}"
"$cmake_binary" --build "$script_dir/Build/Mapping/macos" --target R2CMappingNativeTests R2CMappingPipelineTests R2CSurfaceRefinementTests -j4
"$script_dir/Build/Mapping/macos/bin/R2CMappingNativeTests"
"$script_dir/Build/Mapping/macos/bin/R2CSurfaceRefinementTests"
"$script_dir/Build/Mapping/macos/bin/R2CMappingPipelineTests" "$script_dir/Build/Mapping/Fixture"
(cd "$repo_root" && ./gradlew :app:testDebugUnitTest --tests '*mapping.*')
python3 "$repo_root/tools/mapping/native/test_jni_host.py" --fixture "$script_dir/Build/Mapping/Fixture"
"${NODE:-node}" "$repo_root/tools/mapping/tests/test_surface_collection.cjs"
"${NODE:-node}" "$repo_root/tools/mapping/tests/test_surface_boundary.cjs"
"${NODE:-node}" "$repo_root/tools/mapping/tests/test_surface_scale.cjs"
swift test --package-path "$script_dir"
python3 "$repo_root/tools/qualification/check_release_versions.py"
python3 "$repo_root/tools/qualification/run_apple_startup_qualification.py" --output "$work_dir/startup-recovery"

echo "[7/10] Clean universal Simulator link"
xcodebuild -quiet \
    -project "$script_dir/RID2CaltopoApple.xcodeproj" \
    -scheme RID2CaltopoApple \
    -configuration Debug \
    -destination 'generic/platform=iOS Simulator' \
    -derivedDataPath "$work_dir/DerivedData" \
    ARCHS=arm64 \
    ONLY_ACTIVE_ARCH=YES \
    PRODUCT_BUNDLE_IDENTIFIER="$bundle_id" \
    CURRENT_PROJECT_VERSION="$build_number" \
    MARKETING_VERSION="$marketing_version" \
    CODE_SIGNING_ALLOWED=NO \
    -jobs 1 \
    build

"$script_dir/Tests/mapping-simulator-check.sh" "$work_dir/DerivedData/Build/Products/Debug-iphonesimulator/RID2CaltopoApple.app"

echo "[8/10] Clean arm64 device archive"
xcodebuild -quiet \
    -project "$script_dir/RID2CaltopoApple.xcodeproj" \
    -scheme RID2CaltopoApple \
    -configuration Release \
    -destination 'generic/platform=iOS' \
    -derivedDataPath "$work_dir/DerivedData" \
    -archivePath "$archive_path" \
    PRODUCT_BUNDLE_IDENTIFIER="$bundle_id" \
    CURRENT_PROJECT_VERSION="$build_number" \
    MARKETING_VERSION="$marketing_version" \
    CODE_SIGNING_ALLOWED=NO \
    -jobs 1 \
    archive

echo "[9/10] Archive metadata and binary verification"
"$script_dir/verify-unsigned-archive.sh" "$archive_path" "$bundle_id" "$build_number" "$marketing_version"

echo "[10/10] Release gate complete"
echo "Apple release check passed."
if [[ "$archive_path" != "$work_dir/"* ]]; then
    echo "Verified archive: $archive_path"
fi
