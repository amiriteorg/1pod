#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname "$0")/.." && pwd)
cd "$ROOT"

python3 - << 'PY'
import hashlib, shutil, subprocess
from pathlib import Path
root = Path(".").resolve()
dst = Path("/tmp/1pod-web-verify")
if dst.exists():
    shutil.rmtree(dst)
for rel in ("Source", "Assets", "1Pod-Player.html"):
    source = root / rel
    target = dst / rel
    if source.is_dir():
        shutil.copytree(source, target)
    else:
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(source, target)
before = hashlib.sha256((dst / "1Pod-Player.html").read_bytes()).hexdigest()
subprocess.check_call(["python3", "Source/build.py"], cwd=dst)
after = hashlib.sha256((dst / "1Pod-Player.html").read_bytes()).hexdigest()
print("web_player_sha", after)
if before != after:
    raise SystemExit("python3 Source/build.py changed 1Pod-Player.html")
print("web_player_byte_identical")
PY

if command -v swift >/dev/null 2>&1; then
  (cd "$ROOT/Native/OnePodCore" && swift test)
else
  echo "swift is not on PATH"
  exit 1
fi

if grep -R --include='*.swift' -n 'WKWebView\|import WebKit' "$ROOT/iOS/1Pod"; then
  echo "iOS/1Pod still embeds the HTML player"
  exit 1
fi
echo "no_wkwebview"
echo "verify_ok"
