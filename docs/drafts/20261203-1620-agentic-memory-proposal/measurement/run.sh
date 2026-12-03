#!/bin/sh
# Recompute every number of the report. Reads $MEMREV_DATA (produced by extract_events.py; default ./data) and the session logs
# named there; writes only into this directory. Nothing is sent anywhere.
set -eu
cd "$(dirname "$0")"
python3 rescan.py                 # positions.jsonl, puts.jsonl (second pass over the logs, about 10 s on 48 cores)
python3 tables1.py  > tables1.md  # questions 1 and 2
python3 tables3.py  > tables3.md  # question 3 (also writes private-outside-uses.txt: private detail, not for the report)
python3 tables3b.py > tables3b.md # question 3, addenda
python3 tables4.py  > tables4.md  # questions 4, 5, 6
python3 baselines.py > baselines.md  # question 7
cat tables1.md tables3.md tables3b.md tables4.md baselines.md > tables.md
