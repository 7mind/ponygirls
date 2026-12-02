"""Checks the `[R path:lines]` citations of docs/drafts/20261202-0009-manure-clickhouse-design.md: each names a file of
the repository (a path under manure/backend/src/main/scala/manure/ may be given by its file name, as the design's
section 1 says) that has the cited lines. Run from the repository root. Not production code."""
import os
import re
import sys

DESIGN = 'docs/drafts/20261202-0009-manure-clickhouse-design.md'
SHORT = 'manure/backend/src/main/scala/manure/'
text = open(DESIGN).read().replace('\n', ' ')
bad = checked = 0
for match in re.finditer(r'\[R ([^\]:]+?)(?::([0-9][0-9, \-]*))?\]', text):
    path, lines = match.group(1).strip(), match.group(2)
    found = next((p for p in (path, SHORT + path) if os.path.exists(p)), None)
    checked += 1
    if found is None:
        bad += 1; print('no such file:', path); continue
    if lines is None or os.path.isdir(found): continue
    length = sum(1 for _ in open(found, errors='replace'))
    for part in lines.split(','):
        last = int(part.strip().split('-')[-1])
        if last > length:
            bad += 1; print(f'{path}: line {last} beyond {length}')
print(f'{checked} citations, {bad} bad')
sys.exit(1 if bad else 0)
