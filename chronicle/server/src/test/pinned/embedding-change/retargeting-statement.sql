WITH x_moved(owner,earlier) AS MATERIALIZED (SELECT * FROM unnest(?::text[],?::text[])),
      n AS MATERIALIZED (SELECT profile,embedding_space,policy,descriptor FROM ch_index_profiles WHERE profile=?),
      moved AS (
        UPDATE ch_owner_targets t SET profile=n.profile,epoch=t.epoch+1 FROM x_moved m,n WHERE t.owner=m.owner RETURNING t.owner,m.earlier),
      heads AS MATERIALIZED (
        SELECT s.id,s.revision,j.id AS earlier_job,j.run_id AS earlier_run,j.state,j.attempts,j.error,j.failure_stage,j.waiting_since,j.bulk,
          EXISTS(SELECT 1 FROM ch_generations g JOIN ch_index_profiles gp ON gp.profile=g.profile
            WHERE g.id=s.published AND g.revision=s.revision AND gp.policy=n.policy AND gp.descriptor=n.descriptor) AS head_published
        FROM x_moved m CROSS JOIN n JOIN ch_sources s ON s.owner=m.owner AND NOT s.tombstone
          JOIN ch_jobs j ON j.session_id=s.id AND j.revision=s.revision AND j.profile=m.earlier
        WHERE NOT EXISTS(SELECT 1 FROM ch_generations g WHERE g.id=s.published AND g.profile=n.profile AND g.revision=s.revision)),
      ended AS (
        UPDATE ch_jobs j SET state='Failed',error='embedding-space-superseded',failure_stage=NULL,fence=j.fence+1,lease_until=NULL,run_id=gen_random_uuid()
        FROM ch_sources s JOIN x_moved m ON m.owner=s.owner CROSS JOIN n
        WHERE j.session_id=s.id AND NOT s.tombstone AND j.profile<>n.profile AND j.state IN('Queued','Running') RETURNING j.id),
      chains AS (
        DELETE FROM ch_annotation_partials p USING ended e WHERE p.job_id=e.id RETURNING p.job_id),
      markers AS (
        DELETE FROM ch_annotation_active_chains a USING ended e WHERE a.job_id=e.id RETURNING a.job_id),
      closed AS (
        UPDATE ch_jobs j SET run_id=gen_random_uuid()
        FROM ch_sources s JOIN x_moved m ON m.owner=s.owner CROSS JOIN n
        WHERE j.session_id=s.id AND NOT s.tombstone AND j.profile<>n.profile AND j.state='Failed' AND j.revision=s.revision RETURNING j.id),
      made AS (
        INSERT INTO ch_jobs(id,session_id,revision,profile,state,attempts,error,failure_stage,waiting_since,bulk)
        SELECT gen_random_uuid(),h.id,h.revision,n.profile,
          CASE WHEN h.state='Failed' AND NOT h.head_published THEN 'Failed' ELSE 'Queued' END,
          CASE WHEN h.state='Failed' AND NOT h.head_published THEN h.attempts ELSE 0 END,
          CASE WHEN h.state='Failed' AND NOT h.head_published THEN h.error END,
          CASE WHEN h.state='Failed' AND NOT h.head_published THEN h.failure_stage END,
          CASE WHEN h.state IN('Queued','Running') THEN coalesce(h.waiting_since,now()) ELSE now() END,
          CASE WHEN h.state IN('Queued','Running') THEN coalesce(h.bulk,false) ELSE true END
        FROM heads h CROSS JOIN n WHERE NOT (h.state='Complete' AND NOT h.head_published)
        ON CONFLICT(session_id,revision,profile) DO UPDATE SET state=excluded.state,attempts=excluded.attempts,fence=ch_jobs.fence+1,run_id=gen_random_uuid(),
          annotation_retry_epoch=0,lease_until=NULL,transient_failures=0,transient_range=NULL,error=excluded.error,failure_stage=excluded.failure_stage,completed_windows=0,total_windows=NULL,
          waiting_since=excluded.waiting_since,bulk=excluded.bulk
        RETURNING id,run_id,session_id,revision,state),
      continued AS (
        INSERT INTO ch_run_continuations(job_id,run_id,ended_job,ended_run)
        SELECT made.id,made.run_id,h.earlier_job,h.earlier_run FROM made JOIN heads h ON h.id=made.session_id AND h.revision=made.revision
        WHERE h.state IN('Queued','Running','Failed') RETURNING job_id)
      INSERT INTO ch_embedding_space_changes(changed_at,profile,embedding_space,earlier_profiles,owners,jobs_ended,jobs_queued,failures_carried,runs_continued,chains_dropped)
      SELECT now(),n.profile,n.embedding_space,(SELECT count(DISTINCT earlier) FROM moved),(SELECT count(*) FROM moved),(SELECT count(*) FROM ended),
        (SELECT count(*) FROM made WHERE state='Queued'),(SELECT count(*) FROM made WHERE state='Failed'),(SELECT count(*) FROM continued),(SELECT count(*) FROM chains)
      FROM n