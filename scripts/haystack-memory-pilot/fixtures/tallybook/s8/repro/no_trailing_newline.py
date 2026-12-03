"""csvkit-lite 0.3.2: read_rows drops the last row of a file that does not end with a newline.

Run from the repository root: python3 repro/no_trailing_newline.py
"""
import os
import sys
import tempfile

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "vendor"))
import csvkit_lite  # noqa: E402

with tempfile.TemporaryDirectory() as directory:
    path = os.path.join(directory, "two_rows.csv")
    with open(path, "w", encoding="utf-8") as handle:
        handle.write("a,1\nb,2")
    rows = csvkit_lite.read_rows(path)

print("expected:", [["a", "1"], ["b", "2"]])
print("got:     ", rows)
sys.exit(0 if len(rows) == 2 else 1)
