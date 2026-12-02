#!/usr/bin/env python3
"""Checks the citations of docs/drafts/20261202-0055-blabber-clickhouse-design.md: every `[R path:lines]` names a file
that exists and lines it has; `[E n]` lines of the engine's README; `[Plan n]` lines of the plan. Run from the repository
root. It does not check that a line says what the design claims of it."""
import os, re, sys

DESIGN = 'docs/drafts/20261202-0055-blabber-clickhouse-design.md'
SHORT = {'BS/': 'blabber/server/src/main/scala/blabber/', 'BT/': 'blabber/server/src/test/scala/blabber/'}
ENGINE = 'shared/clickhouse-runtime/README.md'
PLAN = 'docs/drafts/20261130-1135-storage-ports-plan.md'
text = open(DESIGN).read()
lengths = {}
def length(path):
    if path not in lengths: lengths[path] = sum(1 for _ in open(path)) if os.path.isfile(path) else None
    return lengths[path]
def numbers(spec): return [int(n) for n in re.findall(r'\d+', spec)]
bad, checked, skipped = [], 0, 0
for match in re.finditer(r'\[R ([^\]:]+)(?::([0-9,\- ]+))?\]', text):
    path, lines = match.group(1).strip(), match.group(2)
    if path.startswith('…') or path == '' or ' ' in path: skipped += 1; continue   # a path shortened in the text
    for short, full in SHORT.items():
        if path.startswith(short): path = full + path[len(short):]
    total = length(path)
    checked += 1
    if total is None: bad.append(f'no such file: {path}')
    elif lines and max(numbers(lines)) > total: bad.append(f'{path} has {total} lines, cited {lines}')
for mark, path in (('E', ENGINE), ('Plan', PLAN)):
    for match in re.finditer(r'\[' + mark + r' ([0-9,\- ]+)\]', text):
        checked += 1
        if max(numbers(match.group(1))) > length(path): bad.append(f'{path} has {length(path)} lines, cited {match.group(1)}')
print(f'{checked} citations checked, {skipped} with a shortened path skipped, {len(bad)} wrong')
for line in bad: print('  ' + line)
sys.exit(1 if bad else 0)
