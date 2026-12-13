#!/usr/bin/env python3
"""Build one tab-separated Bluetooth SIG table for both apps.

Reads the assigned-numbers YAML already on disk (no PyYAML, no download):
  company_identifiers.yaml, uuids_service.yaml, uuids_member.yaml
Writes UTF-8 lines `C|S|M <TAB> hex <TAB> name`, sorted by id.

  python3 tools/btrx_sig_tables/make_sig_tables.py [src_dir]
"""

import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parents[2]
DEFAULT_SRC = pathlib.Path.home() / "Projects/btrx/archive/box-workspace-2026-12-05/btrx-ident"
OUTS = (
    ROOT / "app/src/main/assets/btrx/sig_tables.txt",
    ROOT / "apple/Sources/R2CCore/Resources/sig_tables.txt",
)


def unquote(raw):
    text = raw.strip()
    if len(text) >= 2 and text[0] == text[-1] and text[0] in "'\"":
        body = text[1:-1]
        if text[0] == "'":
            body = body.replace("''", "'")
        else:
            body = body.replace('\\"', '"')
        return body
    return text


def pairs(path, key_name):
    found = {}
    current = None
    for line in path.read_text(encoding="utf-8").splitlines():
        stripped = line.strip()
        if stripped.startswith("#") or not stripped:
            continue
        if stripped.startswith("- "):
            stripped = stripped[2:].strip()
        if stripped.startswith(key_name + ":"):
            token = stripped.split(":", 1)[1].strip()
            current = int(token, 16)
        elif stripped.startswith("name:") and current is not None:
            name = unquote(stripped.split(":", 1)[1])
            name = name.replace("\t", " ").replace("\n", " ")
            if current not in found and name:
                found[current] = name
            current = None
    return found


def render(companies, services, members):
    lines = []
    for kind, table in (("C", companies), ("S", services), ("M", members)):
        for ident in sorted(table):
            lines.append(f"{kind}\t{ident:04X}\t{table[ident]}")
    return "\n".join(lines) + "\n"


def main():
    src = pathlib.Path(sys.argv[1]) if len(sys.argv) > 1 else DEFAULT_SRC
    companies = pairs(src / "company_identifiers.yaml", "value")
    services = pairs(src / "uuids_service.yaml", "uuid")
    members = pairs(src / "uuids_member.yaml", "uuid")
    text = render(companies, services, members)
    for out in OUTS:
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(text, encoding="utf-8")
    print(f"companies {len(companies)} services {len(services)} members {len(members)} bytes {len(text.encode('utf-8'))}")


if __name__ == "__main__":
    main()
