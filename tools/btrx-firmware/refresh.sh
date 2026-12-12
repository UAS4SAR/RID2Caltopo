#!/usr/bin/env bash
# Bundled btrx LoRa firmware (one RAK4631 image serves the Drone Pod's two boards and the Desk Pod).
#
#   tools/btrx-firmware/refresh.sh            update app/src/main/assets/btrx-firmware/ to the newest fw-v* tag
#   tools/btrx-firmware/refresh.sh --check    offline: bundled zip matches manifest.json (the build steps call this)
#
# Source of truth: the newest fw-v* tag on GitHub (UAS4SAR/btrx). The tag message records the
# -dfu.zip name and sha256; the zip is taken from builds/firmware of a btrx checkout (BTRX_REPO,
# default ~/Projects/btrx) and only used if its sha256 equals the one in the tag message.
# Untagged builds are never bundled, and a tag that is not newer than the bundled one changes nothing.
# Both apps read the same folder: Android assets/btrx-firmware, iOS folder reference in the Xcode project.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
DIR="$ROOT/app/src/main/assets/btrx-firmware"
ZIP="$DIR/btrx-rak4631-dfu.zip"
MAN="$DIR/manifest.json"
die() { echo "btrx-firmware: $*" >&2; exit 1; }
sha() { shasum -a 256 "$1" | cut -d' ' -f1; }
mget() { python3 -c 'import json,sys;print(json.load(open(sys.argv[1]))[sys.argv[2]])' "$MAN" "$1"; }

if [ "${1:-}" = "--check" ]; then
    [ -f "$ZIP" ] && [ -f "$MAN" ] || die "missing $DIR/{btrx-rak4631-dfu.zip,manifest.json}; run tools/btrx-firmware/refresh.sh"
    [ "$(sha "$ZIP")" = "$(mget sha256)" ] || die "bundled zip does not match manifest.json sha256"
    echo "btrx-firmware: $(mget tag) build $(mget fwBuild) protocol $(mget protocol) sha256 $(mget sha256 | cut -c1-12)... OK"
    exit 0
fi
[ -z "${1:-}" ] || die "usage: $0 [--check]"

BTRX="${BTRX_REPO:-$HOME/Projects/btrx}"
[ -d "$BTRX/.git" ] || die "no btrx checkout at $BTRX (set BTRX_REPO)"
# Newest fw-v* tag that exists on GitHub (not just locally).
git -C "$BTRX" fetch -q --tags origin
TAG=$(git -C "$BTRX" ls-remote --tags origin 'fw-v*' | sed -n 's#.*refs/tags/\(fw-v[^^]*\)$#\1#p' | sort -V | tail -1)
[ -n "$TAG" ] || die "no fw-v* tag on origin; nothing to bundle"
if [ -f "$MAN" ]; then
    CUR=$(mget tag)
    NEWEST=$(printf '%s\n%s\n' "$CUR" "$TAG" | sort -V | tail -1)
    if [ "$NEWEST" = "$CUR" ]; then
        echo "btrx-firmware: bundled $CUR is the newest tag (origin newest: $TAG); unchanged"
        "$0" --check
        exit 0
    fi
fi
COMMIT=$(git -C "$BTRX" rev-parse "$TAG^{commit}")
MSG=$(git -C "$BTRX" tag -l "$TAG" --format='%(contents)')
LINE=$(printf '%s\n' "$MSG" | grep -E '^ *btrx-rak4631-[0-9a-f]+-0x[0-9A-Fa-f]+-bno055-dfu\.zip +sha256 +[0-9a-f]{64}' | head -1 || true)
[ -n "$LINE" ] || die "$TAG's message has no -dfu.zip name and sha256 line"
NAME=$(echo "$LINE" | awk '{print $1}'); WANT=$(echo "$LINE" | awk '{print $3}')
S7=$(echo "$NAME" | cut -d- -f3); BUILD=$(echo "$NAME" | cut -d- -f4)
case "$COMMIT" in "$S7"*) ;; *) die "$NAME does not carry $TAG's commit $COMMIT";; esac
SRC="$BTRX/builds/firmware/$NAME"
[ -f "$SRC" ] || die "$SRC missing. Rebuild it from the tag (see the tag message / tools/flash/flash-btrx.sh) and re-run"
[ "$(sha "$SRC")" = "$WANT" ] || die "$NAME sha256 differs from the one recorded in $TAG"
unzip -tq "$SRC" >/dev/null || die "$NAME is not a valid zip"
HDR=$(git -C "$BTRX" show "$COMMIT:firmware/btrxlib/src/btrx_types.h")
PROTO=$(echo "$HDR" | sed -n 's/^#define BTRX_PROTO_VERSION \([0-9]*\).*/\1/p')
HASH=$(echo "$HDR" | sed -n 's/^#define BTRX_BUILD_HASH \(0x[0-9A-Fa-f]*\)u.*/\1/p')
[ -n "$PROTO" ] && [ "$(echo "$HASH" | tr A-F a-f)" = "$(echo "$BUILD" | tr A-F a-f)" ] || die "protocol/build constants in $TAG do not match $NAME"
mkdir -p "$DIR"; cp "$SRC" "$ZIP"
python3 - "$MAN" "$BUILD" "$PROTO" "$TAG" "$COMMIT" "$WANT" <<'PY'
import json, sys
m, build, proto, tag, commit, sha = sys.argv[1:]
with open(m, "w") as f:
    json.dump({"fwBuild": build, "protocol": int(proto), "tag": tag, "commit": commit,
               "file": "btrx-rak4631-dfu.zip", "sha256": sha}, f, indent=2)
    f.write("\n")
PY
echo "btrx-firmware: bundled $TAG (build $BUILD, protocol $PROTO, commit ${COMMIT:0:7})"
"$0" --check
