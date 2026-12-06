#!/usr/bin/env python3
"""Writes the records of stored runs that score.py reads, one JSON line per session, gzipped: LABEL.jsonl.gz.

    export.py TARGET_DIR LABEL_DIR...

A record holds the run's timeline, the messages of its session and the files its task is checked on; not the
request payloads (the system prompt), not the undisclosed reasoning, and of a long tool result its beginning.
`score.py TARGET_DIR/LABEL.jsonl.gz` gives what `score.py LABEL_DIR` gives.
"""
import gzip
import json
import sys
from pathlib import Path

from score import records_of


def main():
    if len(sys.argv) < 3: sys.exit(__doc__)
    target = Path(sys.argv[1])
    target.mkdir(parents=True, exist_ok=True)
    for label in sys.argv[2:]:
        records, unfinished = records_of(label)
        note = f'; interrupted and left out: {", ".join(unfinished)}' if unfinished else ''
        if not records: print(f'{Path(label).name}: no finished session, nothing written{note}'); continue
        usage = {name: sum(entry['message']['usage'][name] for record in records for entry in record['entries'] if entry['type'] == 'message' and entry['message']['role'] == 'assistant')
                 for name in ('input', 'cacheRead', 'output')}
        # mtime 0: the same records give the same bytes.
        with open(target / f'{Path(label).name}.jsonl.gz', 'wb') as raw, gzip.GzipFile(fileobj=raw, mode='wb', compresslevel=9, mtime=0) as out:
            for record in records: out.write((json.dumps(record, sort_keys=True) + '\n').encode())
        print(f'{Path(label).name}: {len(records)} sessions, tokens {usage}{note}')


if __name__ == '__main__':
    main()
