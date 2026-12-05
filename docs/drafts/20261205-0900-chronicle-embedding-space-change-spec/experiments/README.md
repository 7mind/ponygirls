# Experiments of the embedding-space change specification

Run on 2026-12-05 on a scratch PostgreSQL 18.7 with pgvector (the `POSTGRES_HOME` of `nix develop .#chronicle`), in a
cluster of its own under a temporary directory, reached through its socket only, stopped and deleted afterwards. No
database of a service was touched. The host was shared and loaded (load average 40 to 86 on 128 cores) and the
cluster ran with `fsync` off: a time below compares two statements on the same rows; it is no statement about the
team's database.

`schema.sql` makes the schema from the repository's migration files, in the order of `PostgresLifecycle.start`, with
the three migrations of the units in review (037 of `agent/em-chronicle-identity`, 038 of `agent/em-e1`, 039 of
`agent/em-e2`), which `reset.sh` takes from a directory of copies made with `git show <branch>:<path>`. The copies
are of 08:32 UTC; at 09:45 UTC the files of 037 and 039 were the same on their branches and that of 038 differed in
its comment only. The vector index and migrations 017 and 034 are not made.

Every row is synthetic and holds no text of any session. A hash that the server computes over a window's input is
replaced by a stand-in of the same structure: `h_in(run, window)` stands for the input hash that the run stored for
the window (`IndexCheckpoints.key`), and a statement that compares with "the input hash recomputed for the earlier
run" compares with `h_in` of that run. So the experiments show what the statements select among stored rows, their
plans and their times. They do not show that the server recomputes the hash of a real window correctly: that is the
building unit's test (the specification, section 10).

| File | What it shows | Cited in |
|---|---|---|
| `predicates.sql` | the predicates of the code that the statements share, as psql variables | – |
| `fixture-retarget.sql`, `retarget.sql`, `retarget-report.sql`, `retarget-parts.sql`, `retarget.out` | the retargeting of a start, one source for each situation: before, after, the embedding parts' runs by E1's condition, a second start, and the return to the earlier profile | 3.2, 3.4, 4.7, 4.8, 7.2 |
| `fixture-decisions.sql`, `published-chain.sql`, `decisions-walk.sql`, `decisions-take.sql`, `decisions.out` | the versions of a published lineage, the decision taken for each window, the windows where nothing matches, and the same walk through the references of a generation that a change published; the read's time at the team's counts | 4.3, 7.1 |
| `fixture-production.sql`, `mid-change.sql`, `refusal-today.sql`, `refusal.sql`, `production-size.out` | at the team's row counts (12,352 published sources, about 37,900 generations, 59,000 jobs, 143,000 decisions): the times of today's refusal and of the read that replaces it, before, at the beginning of and half way through a change; the time and the write-ahead log of the retargeting | 3.2, 6.1, 6.2 |
| `index-of-a-new-dimension.sql`, `index-of-a-new-dimension.out` | what the index of a dimension that no row has costs to create over 100,000 vectors of 768 components: the scan, the lock inside a transaction, the concurrent build | 3.5 |
| `stored-forms.sql`, `stored-forms.out` | the bytes of a stored vector in pgvector's 4-byte and 2-byte forms, and that the functions of the search statements exist for the 2-byte form | 8.4, 11 (O5) |

To run them again: enter `nix develop .#chronicle`, make a cluster (`initdb`, `pg_ctl` with `listen_addresses=''` and
a socket directory), export `SCR` (the socket directory), `PGH` (`$POSTGRES_HOME`), `W` (the worktree) and `B` (the
directory with the three branch migrations), then `./reset.sh <database> <fixture>` and the statements with the psql
variables each file names.
