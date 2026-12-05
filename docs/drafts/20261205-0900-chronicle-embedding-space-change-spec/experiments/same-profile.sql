-- K17 of the last pass: what a job of its publication's own profile takes, on a database with one embedding space
-- of its annotation identity. Run on a database made by `reset.sh <database> fixture-unpublished.sql` (for its
-- stand-in hashes and its helpers); it adds one source, `own`, and removes the profiles of the other spaces.
--   `own`  published at revision 2 as a root (windows 0..3) under P1. Its run holds window 0 as a row with a content
--          key, window 1 as a row without one, window 2 by reference to a row with a content key, and window 3 by
--          reference to a row of the same profile without a content key: the state of review A-3, which the schema
--          permits and no writer produces (the reference is written here by SQL). The job of revision 1, which was
--          superseded, holds the two named rows. The head is revision 3, with a queued job of P1, and the append
--          left the inputs of the four windows as they were.
-- For each window: what the statement of the release before U7 selects (IndexCheckpoints.reusableQuery, its text
-- as on main at ef46c4003, lines 155 to 164, with the claim's session, profile, run and the content key of the
-- input under the claim's profile); what the lookup by position of this document's third version took (the
-- published run's reference followed to the row it names, verified by its recomputed input hash); and whether the
-- release before U7 reads a reference to that row (IndexCheckpoints.referenced, line 121: the named row's content
-- key is the key of the reading job's profile and input).
-- Then the same with a second profile of the same policy and descriptor on the same space, P1b, which the schema
-- permits (007_owner_profiles.sql:5-10) and no writer makes, and under which a job of the session holds a verified
-- decision with a content key for the input of window 1. The last column is what a lookup over every registered
-- profile of the annotation identity would take (step 4 of U7.R11). It is not asked in either state: no profile of
-- the claim's policy and descriptor is registered on another embedding space than the claim's.
\set ON_ERROR_STOP 1
\pset null ''
BEGIN;
DELETE FROM ch_index_profiles WHERE profile IN('P2','P3');
INSERT INTO x_names VALUES(x_id('own'),'own');
INSERT INTO ch_sources(id,owner,source_key,revision) VALUES(x_id('own'),'a','own',3);
INSERT INTO ch_revisions(session_id,revision,snapshot) SELECT x_id('own'),r,jsonb_build_object('digest','own '||r) FROM generate_series(1,3) r;
INSERT INTO ch_jobs(id,session_id,revision,profile,state,error,failure_stage,attempts,run_id,waiting_since,bulk,fence)
  SELECT x_id('j own '||r||' P1'),x_id('own'),r,'P1',st,er,NULL,a,x_id('r own '||r||' P1'),timestamptz '2026-12-05 08:00:00+00',false,3
  FROM (VALUES(1,'Failed','superseded-revision',1),(2,'Complete',NULL,1),(3,'Queued',NULL,0)) v(r,st,er,a);
INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,run_id,lineage,lineage_version)
  VALUES(x_id('g own'),x_id('own'),2,'P1','ContextAwareProblems',x_id('r own 2 P1'),x_id('g own'),0);
INSERT INTO ch_generation_lineage(generation,parent,last_window,cut,pieces) VALUES(x_id('g own'),NULL,3,'{}',10);
UPDATE ch_sources SET published=x_id('g own') WHERE id=x_id('own');
\o /dev/null
SELECT x_decide('j own 2 P1','r own 2 P1',0,'o0',true),x_decide('j own 2 P1','r own 2 P1',1,'o1',false);
SELECT x_decide('j own 1 P1','r own 1 P1',2,'o2',true),x_decide('j own 1 P1','r own 1 P1',3,'o3',false);
SELECT x_refer('j own 2 P1','r own 2 P1',2,'o2','j own 1 P1','r own 1 P1',2),x_refer('j own 2 P1','r own 2 P1',3,'o3','j own 1 P1','r own 1 P1',3);
\o
COMMIT;
CREATE TEMP VIEW x_registry AS
  SELECT policy,descriptor->1->>0 AS annotation_model,count(*) AS profiles,count(DISTINCT embedding_space) AS registered_spaces
  FROM ch_index_profiles GROUP BY 1,2;
CREATE TEMP VIEW x_windows AS
WITH w(w,input,held) AS (VALUES(0,'o0','a row with a content key'),(1,'o1','a row without a content key'),
    (2,'o2','a reference to a row with a content key'),(3,'o3','a reference to a row without a content key (review A-3)')),
claim AS (SELECT x_id('own') AS session,'P1'::text AS profile,x_id('j own 3 P1') AS job,x_id('r own 3 P1') AS run),
today AS (SELECT w.w,t.* FROM w,claim c,LATERAL (
    WITH published AS (SELECT p.id,p.lineage,p.lineage_version,root.run_id AS root_run FROM ch_sources s JOIN ch_generations p ON p.id=s.published
        JOIN ch_generations root ON root.id=CASE WHEN p.lineage_version IS NULL THEN p.id ELSE p.lineage END WHERE s.id=c.session)
      SELECT k.job_id,k.run_id,k.window_ordinal,k.part,k.output_hash,k.value FROM ch_index_checkpoints k JOIN ch_jobs j ON j.id=k.job_id
      WHERE k.content_hash=h_content(c.profile,w.input) AND k.stage='Annotation' AND j.session_id=c.session AND j.profile=c.profile AND (k.job_id,k.run_id)<>(c.job,c.run)
      ORDER BY (EXISTS(SELECT 1 FROM published p JOIN ch_generations g ON g.run_id=k.run_id AND (g.id=p.id OR (p.lineage_version IS NOT NULL AND g.lineage=p.lineage AND g.lineage_version<=p.lineage_version)))
        OR EXISTS(SELECT 1 FROM published p JOIN ch_index_checkpoint_refs r ON r.run_id=p.root_run AND r.source_job=k.job_id AND r.source_run=k.run_id AND r.source_stage=k.stage
          AND r.source_window=k.window_ordinal AND r.source_part=k.part)) DESC,
        j.revision DESC,k.job_id,k.run_id,k.window_ordinal,k.part LIMIT 1) t),
third AS (SELECT w.w,k.job_id,k.run_id,k.window_ordinal,k.content_hash,k.value FROM w,claim c,ch_generations g,ch_index_checkpoint_refs r,ch_index_checkpoints k,ch_jobs kj,ch_revisions kr
  WHERE g.id=x_id('g own') AND r.job_id=x_id('j own 2 P1') AND r.run_id=g.run_id AND r.stage='Annotation' AND r.window_ordinal=w.w AND r.part=0
    AND k.job_id=r.source_job AND k.run_id=r.source_run AND k.stage=r.source_stage AND k.window_ordinal=r.source_window AND k.part=r.source_part AND k.output_hash=r.output_hash
    AND kj.id=k.job_id AND kj.session_id=c.session AND kr.session_id=kj.session_id AND kr.revision=kj.revision
    AND k.input_hash=h_key(k.run_id,kj.profile,kr.binding_id,kr.snapshot->>'digest',w.input)),
-- The lookup by content key over every registered profile of the claim's policy and descriptor, each candidate
-- under the content key of its own profile and verified by its recomputed input hash; today's order.
every AS (SELECT w.w,t.* FROM w,claim c,LATERAL (
    WITH published AS (SELECT p.id,p.lineage,p.lineage_version,root.run_id AS root_run FROM ch_sources s JOIN ch_generations p ON p.id=s.published
        JOIN ch_generations root ON root.id=CASE WHEN p.lineage_version IS NULL THEN p.id ELSE p.lineage END WHERE s.id=c.session)
      SELECT k.job_id,k.run_id,k.window_ordinal,k.content_hash,j.profile,j.revision FROM ch_index_checkpoints k JOIN ch_jobs j ON j.id=k.job_id
        JOIN ch_revisions jr ON jr.session_id=j.session_id AND jr.revision=j.revision
        JOIN ch_index_profiles kp ON kp.profile=j.profile JOIN ch_index_profiles cp ON cp.profile=c.profile AND cp.policy=kp.policy AND cp.descriptor=kp.descriptor
      WHERE k.content_hash=h_content(j.profile,w.input) AND k.stage='Annotation' AND j.session_id=c.session AND (k.job_id,k.run_id)<>(c.job,c.run)
        AND (j.profile=c.profile OR k.input_hash=h_key(k.run_id,j.profile,jr.binding_id,jr.snapshot->>'digest',w.input))
      ORDER BY (EXISTS(SELECT 1 FROM published p JOIN ch_generations g ON g.run_id=k.run_id AND (g.id=p.id OR (p.lineage_version IS NOT NULL AND g.lineage=p.lineage AND g.lineage_version<=p.lineage_version)))
        OR EXISTS(SELECT 1 FROM published p JOIN ch_index_checkpoint_refs r ON r.run_id=p.root_run AND r.source_job=k.job_id AND r.source_run=k.run_id AND r.source_stage=k.stage
          AND r.source_window=k.window_ordinal AND r.source_part=k.part)) DESC,
        j.revision DESC,k.job_id,k.run_id,k.window_ordinal,k.part LIMIT 1) t)
SELECT w.w AS window,w.held AS the_published_generation_holds_it_as,
  coalesce((SELECT 'the row of '||n.name||' revision '||j.revision||' window '||t.window_ordinal FROM today t JOIN ch_jobs j ON j.id=t.job_id JOIN x_names n ON n.id=j.session_id WHERE t.w=w.w),
    'nothing: the annotation model decides') AS the_release_before_u7_takes_and_u7_now,
  coalesce((SELECT 'the row of revision '||j.revision||' window '||t.window_ordinal||CASE WHEN t.content_hash IS DISTINCT FROM h_content(c.profile,w.input) THEN ': a reference that the release before U7 ends its server on' ELSE ': readable' END
      FROM third t JOIN ch_jobs j ON j.id=t.job_id WHERE t.w=w.w),'not asked: no reference there') AS the_third_version_took_by_position,
  coalesce((SELECT 'the row of revision '||t.revision||' '||t.profile||' window '||t.window_ordinal||CASE WHEN t.content_hash IS DISTINCT FROM h_content(c.profile,w.input) THEN ': a reference that the release before U7 ends its server on' ELSE ': readable' END
      FROM every t WHERE t.w=w.w),'nothing') AS a_lookup_over_every_profile_of_the_identity_would_take
FROM w,claim c;
\echo == one profile of the annotation identity: the registry
SELECT * FROM x_registry ORDER BY 2;
\echo == a job of the own profile of its publication (the queued job of revision 3 of own, P1), window by window
SELECT * FROM x_windows ORDER BY 1;
BEGIN;
INSERT INTO ch_index_profiles(profile,embedding_space,policy,descriptor) SELECT 'P1b',embedding_space,policy,descriptor FROM ch_index_profiles WHERE profile='P1';
INSERT INTO ch_jobs(id,session_id,revision,profile,state,error,failure_stage,attempts,run_id,waiting_since,bulk,fence)
  VALUES(x_id('j own 2 P1b'),x_id('own'),2,'P1b','Failed','superseded-revision',NULL,1,x_id('r own 2 P1b'),timestamptz '2026-12-05 08:00:00+00',false,3);
\o /dev/null
SELECT x_decide('j own 2 P1b','r own 2 P1b',1,'o1',true);
\o
COMMIT;
\echo == two profiles of one policy and descriptor on one space (P1 and P1b): the registry
SELECT * FROM x_registry ORDER BY 2;
\echo == the same job, window by window: the release before U7 takes the same rows, and so does U7
SELECT * FROM x_windows ORDER BY 1;
