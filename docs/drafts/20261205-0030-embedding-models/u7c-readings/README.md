# Unit U7c: statements for readings of the team's Chronicle database

Eight statements, one a file; what each reads and what it answers is in its first lines and in point 10 of
`../u7c-outline.md`. They return counts, sums, sizes and plans: `c6` returns forms and no value, `c7` and `c8`
return a plan with its times and no row of a table. The coordinator runs them on the team's database; this unit
does not connect to it.

## The check on a scratch cluster (2026-12-06, 01:33 to 01:36 UTC)

- **The cluster:** PostgreSQL 18.7 with pgvector from the repository's shell (`nix develop .#chronicle`,
  `POSTGRES_HOME`), in a directory of this unit's under `/mnt/dev-data/pavel-legacy-rehearsal/`, a Unix socket
  only. Its schema: the migration files 001 to 033 through `psql`, in the order in which a start runs them
  (`chronicle/server/src/main/scala/chronicle/PostgresLifecycle.scala:250-265`), and the table of the indexing
  preferences by the statement of `shared/service-auth/src/main/scala/ponygirls/auth/IndexingPreferences.scala:53-56`.
  That is the schema of the team's database at reading 31 (migrations to 33), without what a start writes itself.
- **The session:** as the readings are run: `default_transaction_read_only=on`, a statement timeout of 20 s, a
  lock timeout of 2 s.
- **Run twice:** on the empty schema, and on a fixture of five sources written for the check (one published at its
  head by version 1 of a lineage, one published below a head whose job failed, one never published, one published
  under a profile that no row registers, one tombstone; two owners, one of them disabled with indexing off; one
  registered profile with a descriptor of the v1 form). The fixture is not in the repository.
- **Result:** all eight parse, plan and execute in both runs, and on the fixture each answered what the fixture
  holds (`c1`: three sources carried and one queued, the one under the unregistered profile named so; `c2`: one
  owner that no claim asks; `c5`: four chain members, one chain without a job; `c6`: one row of the v1 form).
  No statement was changed; `c3` gained two lines of comment on what it touches.
- **Not checked:** a plan or a time on rows of the team's number. `c7` and `c8` are `EXPLAIN (ANALYZE, BUFFERS)`
  and execute their statement; every other statement can be given a plain `EXPLAIN` first.

## Run on the team's database (2026-12-06, 01:36 to 01:39 UTC)

The coordinator ran the eight statements as they are at `73ce81fab`: production readings 43 to 50 on the campaign's
line (`31fa9728f`), in the last section of `../production-readings/README.md` there, with reading 51 (the
migrations and relations again). The outputs are not copied here. The database was then at migrations to 39
(reading 51), not at 33 as at reading 31: a release had been rolled out there on 2026-12-05 at 22:47 UTC. The
specification `docs/drafts/20261206-0100-chronicle-embedding-change-count-spec.md` cites them as **[M 43]** to
**[M 51]** (its 9.2).

## A ninth statement, asked by the measurement W 2 (2026-12-06)

`c9-snapshots-of-heads-without-an-epoch.sql`: the stored sizes of the snapshots of the published heads without an
epoch, with their windows. It reads sizes and counts only. Checked on the scratch cluster of the measurements
(`../u7c-measurements/README.md`) in a read-only session; the coordinator then ran it on the team's database as
production reading 54 (2026-12-06, 03:25 UTC; on the campaign's line).
