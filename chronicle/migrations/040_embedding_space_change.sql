-- A change of the embedding space (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, U7.R31): the two
-- tables of the retargeting that a start makes of the owners whose profile differs from the deployment's in the
-- embedding space alone. Nothing but that retargeting writes them.
-- ch_run_continuations names the run that a job's run continues (U7.R30): for a job that the retargeting puts in the
-- place of a job whose run it ends, the new job with the run it has from then on, and the earlier job with the run it
-- had. A row is never updated and goes with its job (a purge deletes a session's jobs together). `ended_job` has no
-- foreign key: both jobs are of one session, and a row whose ended job is gone names nothing that a read follows.
-- ch_embedding_space_changes is the record of each retargeting (U7.R8): its time, the deployment's profile and
-- embedding space then, and what it did, in counts. A row is added and never changed.
-- Run by every start; idempotent; DDL only. At its first application the foreign key asks for a lock on ch_jobs, which
-- a start holds exclusively from migration 003 on in any case; a later start finds both tables and asks for none.
-- No rollback script: an earlier release neither reads nor writes the two tables and runs beside them, and no start
-- refuses a migration number that it does not know.
CREATE TABLE IF NOT EXISTS ch_run_continuations(
  job_id uuid NOT NULL REFERENCES ch_jobs(id) ON DELETE CASCADE,
  run_id uuid NOT NULL,
  ended_job uuid NOT NULL,
  ended_run uuid NOT NULL,
  PRIMARY KEY(job_id,run_id),
  CHECK(run_id<>ended_run));
CREATE TABLE IF NOT EXISTS ch_embedding_space_changes(
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  changed_at timestamptz NOT NULL,
  profile text NOT NULL,
  embedding_space text NOT NULL,
  earlier_profiles integer NOT NULL,
  owners integer NOT NULL,
  jobs_ended integer NOT NULL,
  jobs_queued integer NOT NULL,
  failures_carried integer NOT NULL,
  runs_continued integer NOT NULL,
  chains_dropped integer NOT NULL);
INSERT INTO ch_schema_migrations VALUES(40) ON CONFLICT DO NOTHING;
