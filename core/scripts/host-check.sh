#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT/core"
cargo test --workspace
cargo build -p r2c-replay --release
REPLAY="$ROOT/core/target/release/r2c-replay"
"$REPLAY" ping stage0 | grep -qx 'r2c-core:stage0'
"$REPLAY" vectors "$ROOT/test-fixtures/core/display-gate/vectors.tsv"
"$REPLAY" diff-gate "$ROOT/test-fixtures/core/display-gate/vectors.tsv"
"$REPLAY" protocol "$ROOT/test-fixtures/core/btrx-protocol/vectors.tsv"
"$REPLAY" stage3b "$ROOT/test-fixtures/core/btrx-stage3b/vectors.tsv"
"$REPLAY" stage45 "$ROOT/test-fixtures/core/stage45/vectors.tsv"
"$REPLAY" stage6 "$ROOT/test-fixtures/core/stage6/vectors.tsv"
"$REPLAY" clues "$ROOT/test-fixtures/core/clues/vectors.tsv"
"$REPLAY" caltopo "$ROOT/test-fixtures/core/caltopo/vectors.tsv"
"$REPLAY" notam "$ROOT/test-fixtures/core/notam/vectors.tsv"
"$REPLAY" config "$ROOT/test-fixtures/core/config/vectors.tsv"
"$REPLAY" alerts "$ROOT/test-fixtures/core/alerts/vectors.tsv"
"$REPLAY" rid "$ROOT/test-fixtures/core/rid/vectors.tsv"
"$REPLAY" mediamtx "$ROOT/test-fixtures/core/mediamtx/vectors.tsv"
"$REPLAY" bbv1 "$ROOT/test-fixtures/btrx/nov20-backdeck.bbv1" --json /tmp/r2c-bbv1.json
python3 - <<'PY'
import json
p=json.load(open("/tmp/r2c-bbv1.json"))
assert p["bad"]==0, p
assert p["lines"]>0, p
print("bbv1 replay", p)
PY
echo "host-check passed"
