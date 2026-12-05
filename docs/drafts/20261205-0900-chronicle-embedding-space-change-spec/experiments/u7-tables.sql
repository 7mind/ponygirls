-- The two tables of U7's migration in reference form (specification U7.R31): the run that a job's run continues
-- (U7.R30), written by the retargeting of a start, and the record of each retargeting (U7.R8), whose latest row
-- every start logs. DDL only; idempotent.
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
