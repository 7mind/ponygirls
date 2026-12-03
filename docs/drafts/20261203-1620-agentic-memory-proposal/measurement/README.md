# Measurement

Scripts of the review of 2026-12-03. They read the local Pi session logs and write counts.

1. `python3 extract_events.py <data-dir>` reads `~/.pi/agent/sessions` and `~/.pi/agent/subagents` and writes
   `sessions.jsonl`, `events.jsonl`, `users.jsonl` and `writes.jsonl` into `<data-dir>` (about 80 MB for six
   weeks; under 20 seconds on a large host). These files hold private content: tool arguments, results and
   user messages, cut to bounded lengths. Keep them out of version control.
2. `MEMREV_DATA=<data-dir> MEMREV_REPO=<this checkout> ./run.sh` recomputes the tables and `baselines.md`.
   `MEMREV_WORK_TREE=<dir>` labels one directory tree in the tables by working directory. `run.sh` writes
   `positions.jsonl`, `puts.jsonl`, `tables*.md` and `private-outside-uses.txt` beside the scripts; all of them
   are ignored by the `.gitignore` here, and the last three kinds hold keys, tags and queries.

`baselines.md` is the state on 2026-12-03 (sessions started 2026-10-22 to 2026-12-03). The flow attribution in
`hayflow.py` knows the two prescribed flows (skill drafts and evidence; GitHub accounting): a record of a new
type counts as "outside the flows", which is what metrics M1 to M3 measure.
