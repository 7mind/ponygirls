# Unit V3, group 1: Chronicle's Models view, the server: build log

Of 2026-12-06, on `agent/em-v3` from `a53b322bc`. The plan is `v3-chronicle-mounting-plan.md` (slices 1 to 4 of its
section 10); the rulings are the coordinator's brief `campaign/unit-V3-group1.md`. `S/` is
`chronicle/server/src/main/scala/chronicle/`, `T/` `chronicle/server/src/test/scala/chronicle/`, `M/`
`chronicle/migrations/`. Logs of runs are under
`/home/pavel/work/flakes/ponygirls/.local/embedding-models-20261205/evidence/V3/group1/` (`E/` below). A single suite
runs through `E/one-suite.sh`: one PostgreSQL cluster of the run's own, made as `chronicle/scripts/test-postgres.sh`
makes one, with the runner's marker, stopped and removed when the run ends.

## The plan's line numbers against this tree

The plan was written at `cebb29a7b`. Between it and `a53b322bc` three files of `S/` changed (`Application.scala`,
`IndexProfiles.scala`, one line, and `Search.scala`) and nothing of `shared/`. Every place the plan names for slices
1 to 4 was read again here and stands at its line: `Models.scala:84,86,96,97,99,100-109,125,178-187`;
`ProblemPassageHttp.scala:54`; `McpTestModel.scala:162-163`; `PostgresLifecycle.scala:194,212,271,281,337-339`;
`EmbeddingIdentity.scala:79-92`; `IndexProfiles.scala:85-103` (its line 118 is the one that changed: the refusal's
code is `embedding-change`); `Database.scala:23,36,40,43,46,298-301`; `PostgresFailures.scala:58-61`;
`plugins/ChroniclePlugin.scala:12-23,28-40,58,72-76`; `Main.scala:16,19-38,39-43,136-142,173-185`;
`Http.scala:18,39-51,177,371-372,398-404,418,421`; `Auth.scala:167,185,283`; `ArchiveIndex.scala:502`;
`GenerationRows.scala:66-69`; `T/ClaimOrderStartLineTest.scala:35`; `T/EmbeddingIdentityFixtures.scala:138-172`;
`T/EmbeddingBlockTest.scala:190-198`; the server's `native-image.properties:1`; in `shared/`,
`PostgresModelReadings.scala:87-92,318-325` and `ModelsPlane.scala:28,175-177,184-187`.

## Slice 1: migration 041 (P5), with S6

**Built.**
- `M/041_model_readings.sql` (new): the three `CREATE TABLE IF NOT EXISTS` of `ch_model_minutes`, `ch_model_hours`
  and `ch_model_adoptions`, each the shared store's statement
  (`PostgresModelReadings.definition`), and the row 41 of `ch_schema_migrations`. No rollback script.
- The server's `native-image.properties:1`: the file's name after 040's.
- `S/PostgresLifecycle.scala`: `migrate(c,"041_model_readings.sql")` after 040's line (now line 275), and three lines
  of the class's comment after the ledger's paragraph.
- `S/ModelMeasurements.scala` (new, its beginning): the object with the three tables' names
  (`ModelMeasurements.tables`) and the namespace, which is the ledger's (`EmbeddingLedger.namespace`, `chronicle`).
  Slice 3 adds the store's side to this file.
- `T/PostgresAdapter.scala:98` (the test tree's reset of a store, no assertion): the three tables are emptied with the
  rest, so that a case finds no readings of the case before it; its comment says so.
- `T/ModelReadingsMigrationTest.scala` (new, S6, two cases): the file's statements are the store's definition but
  for `IF NOT EXISTS`, with the names and the namespace; on PostgreSQL a start records row 41, and a second start of
  the process and a start of a process beside it leave the three tables (the same relation files) and a row of each
  as they were.

**Failed first** (`E/s1-failfirst.log`, the line of 041 in `PostgresLifecycle.start` commented out, everything else
of the slice in place): `ModelReadingsMigrationTest`, 1 failed of 2. The PostgreSQL case failed
`chronicle.StorageFailure: database-unavailable` (`Caused by: ponygirls.runtime.JdbcFailure: database-unavailable`)
at the fixture's reset, whose `TRUNCATE` names the three tables that the start had not made; the runtime prints no
text of PostgreSQL's. The case of the file's statements passed: it needs the file, not the line.

**Runs** (each on a cluster of its own; `E/s1-pass.log`, `E/s1-neighbours.log`):
- `testOnly chronicle.ModelReadingsMigrationTest`: 2 cases, 0 failed.
- `testOnly chronicle.NativeResourcesTest chronicle.ArchiveLifecyclePostgresTest chronicle.EmbeddingIdentityStartTest`
  (the selectors of the native image's resources, the port's start on PostgreSQL, the start with the ledger): 1, 11
  and 15 cases, 0 failed.

**Differences from the plan.** None of substance. The plan's S6 says "a second start changes nothing"; the case also
starts a second process beside the first (`ContractStore.under`), which is the start that another process makes.
The reset of the test tree's stores is not in the plan; without it the readings of one case would be the next one's.

**Not established in this slice.** That an earlier release starts beside the three tables and row 41 was read, not
run (the plan's section 2: each read of `ch_schema_migrations` asks for one number of its own).
