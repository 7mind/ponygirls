#!/usr/bin/env python3
"""Checks that every `path:lines` of the design names a file of this tree that has those lines (not what they say).
Paths without a directory are under chronicle/server/src/main/scala/chronicle/; `migrations/` is chronicle/migrations/.
Usage, from the repository root: check_citations.py"""
import os, re, sys
DOC = 'docs/drafts/20261201-1717-chronicle-clickhouse-design.md'
SCALA = 'chronicle/server/src/main/scala/chronicle/'
text = open(DOC).read().replace('\n', ' ')
found, bad, last = 0, [], None
for match in re.finditer(r'`(?:\[R )?((?:[\w./-]+/)?[\w.-]+\.(?:scala|md|py|sql|ts|json))?: ?(\d+)(?:-(\d+))?((?:, \d+(?:-\d+)?)*)\]?`', text):
    path, first, until, more = match.group(1), int(match.group(2)), match.group(3), match.group(4)
    path = path or last
    if path is None: bad.append((match.group(0), 'no file before it')); continue
    last = path
    full = path if os.path.exists(path) else SCALA + path if os.path.exists(SCALA + path) else 'chronicle/' + path if os.path.exists('chronicle/' + path) else None
    if full is None: bad.append((match.group(0), 'no such file')); continue
    lines = sum(1 for _ in open(full, errors='replace'))
    numbers = [first] + ([int(until)] if until else []) + [int(n) for n in re.findall(r'\d+', more or '')]
    found += 1
    if max(numbers) > lines: bad.append((match.group(0), f'{full} has {lines} lines'))
print(f'{found} citations with lines; {len(bad)} do not resolve')
for item in bad: print('  ', item)
sys.exit(1 if bad else 0)
