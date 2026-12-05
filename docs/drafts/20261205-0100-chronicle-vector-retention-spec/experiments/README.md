# Experiments for the vector retention specification (2026-12-05)

Run by the specification's author on a scratch PostgreSQL 18.7 with pgvector (`POSTGRES_HOME` inside
`nix develop .#chronicle`): a cluster in a temporary directory that listened on a socket in that directory only and
was stopped and deleted afterwards. Synthetic rows only; no suite, no service and no other database was touched.

Statements:

- `setup.sql`: tables with the keys of the real ones (the migrations' lines are named in it) and none of their
  triggers.
- `removal.sql`: the removal unit of E1.R8. `removal-with-pause.sql`: the same with a pause inside the statement,
  after its snapshot and before its first row lock.
- `unit.sql`, `range-unit.sql`: one unit of a generation's and of a superseded range's retirement (E2.R6, E2.R7),
  each with the lock of its retirement row and what it does to that row afterwards (E2.R17).
- `script-statement.sql`: one statement of the script of E2.R11, and the count of what it left.
- `purge.sql`: the statements of the operation `Purge` in the code's order, without the one on `ch_uploads`.
- `fixture-k*.sql`: the rows of each group of experiments.

Each `k*.txt` is one experiment: its sessions with the time at which each started, then the output.

| Group | Files |
|---|---|
| K1, a removal of E1 and a purge | `k1-earlier-form`, `k1-purge-first`, `k1-purge-holds-reference`, `k1-removal-first`, `k1-foreign-key-check` |
| K2, a retirement unit of E2 and a purge; what is passed over; the script | `k2-earlier-form`, `k2-purge-first`, `k2-unit-first`, `k2-queue-row-wait`, `k2-passed-over-rollback`, `k2-search-row-held`, `k2-range-unit`, `k2-script-passed-over`, `k2-key-share-beside-update` |
| K3, a job without its source row | `k3-missing-source` |
| K4, an earlier release beside E1's | `k4-earlier-release`, `k4-reference-after-snapshot` |
| K5, the table's lock at a start | `k5-start-lock` |

How to read them:

- A session that must stop another one inside a statement does so with a row lock that it holds for some seconds,
  not with a trigger.
- Where a wait would be the failure, the session sets a `lock_timeout` of 500 ms (250 ms in K5): a statement that
  had waited for a lock would have ended `55P03`. Three experiments set it to show a wait, and say so in their
  titles: `k1-foreign-key-check`, `k2-queue-row-wait`, `k5-start-lock`.
- `purge.sql` prints, after each deletion, its SQLSTATE and the seconds since the purge began: a deletion that
  shows more than 0.0 s waited that long. After a failed statement the time is not read again (the transaction is
  aborted) and the line shows the last time read; `purge: end of the transaction` is then a rollback.
- A call of a retirement prints for each unit `todo` (the chunks of its batch that had a vector or a search row),
  `processed` and `passed_over`, then `NEXT` (the call goes on), `STOP` (a chunk was passed over; the retirement row
  stays) or `END` (the retirement row is deleted, or was gone).
- Lines of one session are in order. Lines of different sessions are in the order they reached the file, which
  buffering can change by a moment; the purge's seconds are what tells who waited.
- Process and transaction numbers are replaced by `N` and `T`; long lines are cut at 240 characters. Times are those
  of one run and differ by tenths of a second between runs.

## A start beside a unit (the table locks of section 2.4)

Four more files, of the last correction: `start-table-locks.txt`, `k1-start-beside-unit.txt`,
`k2-start-beside-todays-unit.txt`, `k2-start-beside-unit.txt`. They differ from the experiments above in three things.

- **The database is made by the repository's migration files**, not by `setup.sql`: `start.sql` runs them in the
  order of `PostgresLifecycle.start`, with the index statement of `PostgresLifecycle.scala:146` (`start-index.sql`)
  and migration 036, once to make the database and again, in one transaction, as the start of another process. Not
  run: the lifecycle's own statements between the files, migration 034 with the account tables, and the start's
  later transactions (migration 017). `start-standin.sql` makes the one table that migration 032 needs from the
  shared library. `units-migrations.sql` holds what the migrations of E1.R9 and E2.R1 execute; the runs of today's
  unit are made before it is applied.
- **The start is held** for some seconds after one of its files (`pg_sleep`), a stand-in for a start that is at
  that point when the unit begins. Nothing else is arranged: the unit's statements are run as they are.
- **`deadlock_timeout` is 2 s** (PostgreSQL's default is 1 s), to leave time for an observer's reading of
  `pg_locks` (`locks.sql`) while both sessions wait. Which of the two PostgreSQL ends depends on which of them began
  to wait last; the runs arrange each.

Statements: `removal.sql` (E1.R8), `removal-jobs-first.sql` (not the statement of E1.R8: its relations in the
start's order), `todays-unit.sql` and `todays-range-unit.sql` (a generation's and a range's unit of the release
before E2), `unit-plain.sql` and `range-unit-plain.sql` (the same two as E2.R6 and E2.R7 have them),
`script-statement.sql`, `own-locks.sql` (a session's own table locks), `fixture-real-k1.sql`,
`fixture-real-k2.sql`. A line `[file:n] ERROR` names the file and the line of the statement that failed.

| File | What it shows |
|---|---|
| `start-table-locks.txt` | the table locks of a later start, file by file |
| `k1-start-beside-unit.txt` | a unit of E1.R8: the start ended (run 1), the unit ended (run 2); with its relations in the start's order it only waits (run 3) |
| `k2-start-beside-todays-unit.txt` | the release before E2: a generation's unit ended, and a range's unit ended |
| `k2-start-beside-unit.txt` | E2: a generation's unit ended (run 1), the start ended (run 2); a range's unit and the script's statement only wait |
