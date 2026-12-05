-- The production-size fixture half way through a change to profile 2: of the sources with an even number, the job
-- under profile 2 is Complete and its generation published (a root); of every 40th source the job has failed.
BEGIN;
INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id,lineage,lineage_version)
  SELECT x_id('n'||x.i),s.id,s.revision,x_hex('profile-2'),'ContextAwareProblems',1,j.run_id,x_id('n'||x.i),0
  FROM generate_series(2,12352,2) x(i) JOIN ch_sources s ON s.id=x_id('s'||x.i) JOIN ch_jobs j ON j.session_id=s.id AND j.revision=s.revision AND j.profile=x_hex('profile-2');
UPDATE ch_sources s SET published=x_id('n'||x.i) FROM generate_series(2,12352,2) x(i) WHERE s.id=x_id('s'||x.i);
UPDATE ch_jobs j SET state='Complete' FROM ch_sources s JOIN ch_generations g ON g.id=s.published WHERE j.session_id=s.id AND j.revision=s.revision AND j.profile=g.profile AND g.profile=x_hex('profile-2');
UPDATE ch_jobs j SET state='Failed',error='annotation-decision-unmatched',failure_stage='Annotation' FROM generate_series(1,12352,40) x(i)
  WHERE j.session_id=x_id('s'||x.i) AND j.profile=x_hex('profile-2') AND j.state='Queued';
COMMIT;
ANALYZE ch_jobs; ANALYZE ch_generations; ANALYZE ch_sources;
