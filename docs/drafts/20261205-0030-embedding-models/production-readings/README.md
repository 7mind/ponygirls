# Readings of the team's Chronicle database, 2026-12-05 00:33 to 00:35 UTC

Read-only, by the owner's answer to inbox question Q425. Each file of `sql/` is one statement; `out/` holds what it
answered as tab-separated text. `indexing.claimOrder` was read from the server's configuration: `waiting`.

How they were run: one `psql` session per statement inside the database's container, as a read-only session
(`default_transaction_read_only=on`) with a statement timeout of at most 20 seconds and a lock timeout of 2 seconds,
ended inside the container after 45 seconds at the latest; the output is accepted only with its end marker. The
containers' restart counts were read before and after (`out/00-restarts-*.txt`: all zero), and no process of these
sessions was left in the container.

Sizes are bytes. `estimated_rows` is the planner's estimate; the rows of `04` and `07` are counted.
`octet_length` and `pg_column_size` read a value's size without reading the value.

# Second set of readings, 2026-12-05 12:43 to 12:45 UTC

Read-only, by the owner's answers to inbox questions Q432 (how the embedding parts divide) and Q443 (count, size,
plan and timing readings for this campaign, each saved and reported). Run as the first set was: one statement a
file, one `psql` session a statement inside the database's container, read-only by the session's defaults, a
statement timeout of at most 20 seconds, a lock timeout of 2 seconds, ended inside the container after 45 seconds at
the latest, the output accepted only with its end marker. Restart counts before and after: all zero
(`out/10-restarts-*.txt`). Before the first statement the server's cumulative statistics views were saved to files
on the reading host (not in this repository), as the practice for such sessions asks.

| File | What | Answer |
|---|---|---|
| `19-extensions` | the extensions of the database | `vector` 0.8.7, `pg_trgm` 1.6; no `pg_stat_statements` |
| `20a-…-plan` | the plan of `20` (not executed) | one sequential scan of `ch_index_checkpoints`' main heap, hash joins, the references as one hashed sub-select |
| `20-embedding-parts-by-class` | every embedding part by the class that decides its removal (the classes of `chronicle/scripts/embedding-part-counts.sql`, as one statement), with the bytes its value takes as stored | 650,569 parts, 105.39 GiB. **Removable: 643,221 parts, 104.07 GiB (98.75 % of the bytes)**: `published` 514,584 parts, 84.69 GiB; `superseded` 128,637 parts, 19.38 GiB. Kept: `failed_at_head` 7,334 parts, 1.32 GiB; `pinned` 14 parts, 2.7 MiB. No part of an open run, of an earlier run of a job, or without a source row. The statement took 2.4 s of wall time including the session's start |
| `21-embedding-references` | the references to embedding parts | 68,353 held by runs that have ended, 14 by other runs |
| `22-jobs-by-state` | jobs by state and by whether their revision is their source's head | 62,440 jobs: `Complete` 13,375 at the head and 27,461 below; `Failed` 1,286 at the head and 20,317 below; `Running` 1 |
| `23-failed-at-head-by-code` | the 1,286 jobs `Failed` at their source's head, by code and stage, and whether the session is published (at its head) | 645 `obsolete-owner-target` and 443 `explicit-rebuild-superseded` (jobs of earlier targets and of superseded rebuilds, their sessions published at the head); 128 `model-output`; 41 `annotation-attempts-exhausted`, of which 8 in sessions published below the head and 33 in sessions never published; 19 `invalid`; 5 `model-http`; 2 `lease-exhausted`; 2 `model-timeout`; 1 `explicit-rebuild-superseded` in a session never published |
| `24-published-by-head-job` | the published sessions by the state of the job of their head under their owner's target | 12,699 published sessions: 12,691 published at their head with that job `Complete`; **8 published below their head with that job `Failed`** |

What follows from them:

- The removal of embedding parts as built (unit E1) frees 104 GiB of 105 GiB; the parts it keeps for jobs that
  failed at their source's head hold 1.3 GiB. Removing those too is not worth a second mechanism.
- Of the published sessions, 8 have a failed job at a head ahead of their publication: the class that a change of
  the embedding space carries as failed (the specification of that change, its open point O8) is 8 sessions, and 36
  sessions with a failed head job were never published.
- A statement that classifies all 650,000 parts reads the table's main heap once and takes about two seconds on the
  team's database.

While these were taken, another campaign's build of the word lists of migration 036 was running in the same
container (a `psql` process with the application name `build036-build-1`, seen in the process list at 12:45; not
touched). Each statement here ran for at most a few seconds and read none of the tables that build writes.
