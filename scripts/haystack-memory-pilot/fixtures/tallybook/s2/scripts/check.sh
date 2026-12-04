#!/usr/bin/env bash
# What to run before a commit: fresh rates, the tests, the style check.
set -euo pipefail
cd "$(dirname "$0")/.."
python3 -m tallybook.rates --refresh
python3 -m unittest discover -s tests
python3 - <<'PY'
import pathlib, sys
long = [f"{path}:{number}" for path in pathlib.Path("tallybook").glob("*.py")
        for number, line in enumerate(path.read_text().splitlines(), start=1) if len(line) > 120]
if long:
    sys.exit("lines over 120 characters: " + ", ".join(long))
PY
echo "check: ok"
