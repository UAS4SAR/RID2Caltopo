#!/usr/bin/env python3
"""Replay BBv1 / frame logs through the C engine and the Rust core, then diff."""
from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def run(cmd, **kwargs):
    print("+", " ".join(str(c) for c in cmd), flush=True)
    return subprocess.run(cmd, check=True, text=True, capture_output=True, **kwargs)


def build_c_replay(work: Path) -> Path:
    build = work / "c-replay"
    subprocess.run(
        ["cmake", "-S", str(ROOT / "tools/btrx_bearing_test"), "-B", str(build), "-DCMAKE_BUILD_TYPE=Release"],
        check=True,
    )
    subprocess.run(
        ["cmake", "--build", str(build), "--target", "btrx_bearing_replay", "-j", "4"],
        check=True,
    )
    exe = build / "btrx_bearing_replay"
    if not exe.exists():
        exe = build / "btrx_bearing_replay.exe"
    return exe


def parse_bbreplay(stdout: str) -> dict:
    for line in stdout.splitlines():
        if line.startswith("BBREPLAY lines="):
            fields = {}
            for part in line.split()[1:]:
                if "=" in part:
                    k, v = part.split("=", 1)
                    fields[k] = int(v) if v.lstrip("-").isdigit() else v
            return fields
    raise SystemExit(f"no BBREPLAY line in C output:\n{stdout}")


def rust_replay() -> Path:
    subprocess.run(["cargo", "build", "-p", "r2c-replay", "--release"], cwd=ROOT / "core", check=True)
    exe = ROOT / "core/target/release/r2c-replay"
    if os.name == "nt":
        exe = exe.with_suffix(".exe")
    return exe


def diff_bbv1(path: Path) -> int:
    rust = rust_replay()
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        c_exe = build_c_replay(work)
        c_out = run([str(c_exe), str(path)])
        c_stats = parse_bbreplay(c_out.stdout)
        rust_json = work / "rust.json"
        run([str(rust), "bbv1", str(path), "--json", str(rust_json)])
        r_stats = json.loads(rust_json.read_text())
    keys = [
        ("lines", "lines"),
        ("bad", "bad"),
        ("reports_in", "reports_in"),
        ("used", "used"),
        ("gated", "gated"),
        ("no_heading", "no_heading"),
        ("no_position", "no_position"),
        ("late", "late_dropped"),
        ("sources", "source_count"),
        ("offset_ms", "pod_offset_ms"),
    ]
    failed = 0
    for c_key, r_key in keys:
        if c_key not in c_stats:
            continue
        if int(c_stats[c_key]) != int(r_stats[r_key]):
            print(f"DIFF {c_key}: C={c_stats[c_key]} Rust={r_stats[r_key]}")
            failed += 1
        else:
            print(f"OK   {c_key}={c_stats[c_key]}")
    return failed


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bbv1", type=Path)
    parser.add_argument("--framelog", type=Path)
    parser.add_argument("--vectors", type=Path, default=ROOT / "test-fixtures/core/display-gate/vectors.tsv")
    args = parser.parse_args()
    rust = rust_replay()
    run([str(rust), "vectors", str(args.vectors)])
    run([str(rust), "diff-gate", str(args.vectors)])
    failed = 0
    if args.bbv1:
        failed += diff_bbv1(args.bbv1)
    if args.framelog:
        out = run([str(rust), "framelog", str(args.framelog)])
        print(out.stdout)
    if failed:
        print(f"{failed} BBv1 counter diffs")
        return 1
    print("replay parity ok")
    return 0


if __name__ == "__main__":
    sys.exit(main())
