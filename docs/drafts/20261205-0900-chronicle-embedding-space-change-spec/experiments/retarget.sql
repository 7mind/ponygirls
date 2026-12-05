-- The retargeting of a start (U7.R3 to U7.R5), in reference form: the statements of one transaction, after the
-- deployment's profile is registered and every user has a target.
-- psql variable: profile, the deployment's profile (the catalog's preferred one).
-- 1. The owners whose target is another profile of the same policy and descriptor on another embedding space, their
--    target rows locked in owner order (a claim and every writer of an owner's jobs hold that row FOR SHARE:
--    IndexProfiles.scala:42; OwnerProfileSwitch.scala:51-53).
CREATE TEMP TABLE x_moved ON COMMIT DROP AS
  SELECT t.owner,t.profile AS earlier,t.epoch FROM ch_owner_targets t JOIN ch_index_profiles p ON p.profile=t.profile
    JOIN ch_index_profiles n ON n.profile=:'profile'
  WHERE t.profile<>n.profile AND p.policy=n.policy AND p.descriptor=n.descriptor AND p.embedding_space<>n.embedding_space
  ORDER BY t.owner FOR UPDATE OF t;
-- 2. Their live sources, locked in the order of their ids, as an owner's rebuild locks them (ReindexCohort.scala:58):
--    a purge (Auth.scala:525, which takes no target row) and a revision switch take effect before this or after it.
SELECT count(*) AS sources_locked FROM (SELECT s.id FROM ch_sources s JOIN x_moved m ON m.owner=s.owner WHERE NOT s.tombstone ORDER BY s.id FOR UPDATE OF s) locked;
-- 3. One statement. `heads` reads the jobs as they were before it: the live sources of the moved owners whose head
--    has a job under the owner's earlier target, unless the head is published under the new profile already.
--    `moved`: the targets move, each epoch one further. `ended`: every unfinished job of another profile ends and is
--    given another run. `closed`: every job of another profile that had failed at its source's head is given another
--    run. `made`: each head of `heads` gets its job under the new profile: Queued in the place of an unfinished one
--    (its waiting time and class) and of a Complete one (bulk, from now); Failed, with the same code, in the place
--    of a Failed one.
WITH moved AS (
  UPDATE ch_owner_targets t SET profile=:'profile',epoch=t.epoch+1 FROM x_moved m WHERE t.owner=m.owner RETURNING t.owner,m.earlier),
heads AS MATERIALIZED (
  SELECT s.id,s.revision,j.state,j.attempts,j.error,j.failure_stage,j.waiting_since,j.bulk
  FROM x_moved m JOIN ch_sources s ON s.owner=m.owner AND NOT s.tombstone
    JOIN ch_jobs j ON j.session_id=s.id AND j.revision=s.revision AND j.profile=m.earlier
  WHERE NOT EXISTS(SELECT 1 FROM ch_generations g WHERE g.id=s.published AND g.profile=:'profile' AND g.revision=s.revision)),
ended AS (
  UPDATE ch_jobs j SET state='Failed',error='embedding-space-superseded',failure_stage=NULL,fence=j.fence+1,lease_until=NULL,run_id=gen_random_uuid()
  FROM ch_sources s JOIN x_moved m ON m.owner=s.owner
  WHERE j.session_id=s.id AND NOT s.tombstone AND j.profile<>:'profile' AND j.state IN('Queued','Running') RETURNING j.id),
closed AS (
  UPDATE ch_jobs j SET run_id=gen_random_uuid()
  FROM ch_sources s JOIN x_moved m ON m.owner=s.owner
  WHERE j.session_id=s.id AND NOT s.tombstone AND j.profile<>:'profile' AND j.state='Failed' AND j.revision=s.revision RETURNING j.id),
made AS (
  INSERT INTO ch_jobs(id,session_id,revision,profile,state,attempts,error,failure_stage,waiting_since,bulk)
  SELECT gen_random_uuid(),h.id,h.revision,:'profile',
    CASE WHEN h.state='Failed' THEN 'Failed' ELSE 'Queued' END,
    CASE WHEN h.state='Failed' THEN h.attempts ELSE 0 END,
    CASE WHEN h.state='Failed' THEN h.error END,
    CASE WHEN h.state='Failed' THEN h.failure_stage END,
    CASE WHEN h.state IN('Queued','Running') THEN coalesce(h.waiting_since,now()) ELSE now() END,
    CASE WHEN h.state IN('Queued','Running') THEN coalesce(h.bulk,false) ELSE true END
  FROM heads h
  ON CONFLICT(session_id,revision,profile) DO UPDATE SET state=excluded.state,attempts=excluded.attempts,fence=ch_jobs.fence+1,run_id=gen_random_uuid(),
    lease_until=NULL,transient_failures=0,transient_range=NULL,error=excluded.error,failure_stage=excluded.failure_stage,completed_windows=0,total_windows=NULL,
    waiting_since=excluded.waiting_since,bulk=excluded.bulk
  RETURNING state)
SELECT (SELECT count(*) FROM moved) AS owners_retargeted,(SELECT count(*) FROM ended) AS jobs_ended,
  (SELECT count(*) FROM closed) AS failed_runs_closed,(SELECT count(*) FROM made WHERE state='Queued') AS jobs_queued,
  (SELECT count(*) FROM made WHERE state='Failed') AS failures_carried;
