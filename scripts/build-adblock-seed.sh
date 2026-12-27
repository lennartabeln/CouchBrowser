#!/usr/bin/env bash
# Regenerates the bundled initial filter archive (assets/adblock_seed.zip)
# from the same sources AdBlocker.kt uses for automatic updates.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

python3 - "$ROOT" <<'PY'
import concurrent.futures
import re
import sys
import urllib.request
import zipfile
from pathlib import Path

root = Path(sys.argv[1])
blocker = (root / "app/src/main/java/de/couchbrowser/tv/AdBlocker.kt").read_text()
sources = re.findall(r'Source\(\s*"([^"]+)",\s*"([^"]+)"', blocker)
sources.append(("resources.json",
                "https://raw.githubusercontent.com/brave/adblock-resources/master/dist/resources.json"))
out = root / "app/src/main/assets/adblock_seed.zip"

def fetch(item):
    name, url = item
    req = urllib.request.Request(url, headers={
        "User-Agent": "CouchBrowser-seed-builder/1.0",
        "Accept": "text/plain,application/json,*/*",
    })
    with urllib.request.urlopen(req, timeout=90) as response:
        data = response.read()
    if len(data) < 64:
        raise SystemExit(f"Download too small: {name}")
    return name, data

with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
    files = dict(pool.map(fetch, sources))

tmp = out.with_suffix(".zip.tmp")
with zipfile.ZipFile(tmp, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
    for name, _ in sources:
        info = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
        info.compress_type = zipfile.ZIP_DEFLATED
        archive.writestr(info, files[name])
tmp.replace(out)
print(f"Wrote {out} ({out.stat().st_size} bytes, {len(files)} files)")
PY
