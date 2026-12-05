-- Synthetic rows of production's counts (production-readings M 02, M 05, M 06, M 07): 2 owners who share a group,
-- 12,352 live sources each with a published generation of profile P1, 2,325 of them published as a later version
-- of a lineage (1 to 21 later versions: about 37,900 generations), about 59,000 jobs, about 157,000 annotation
-- decisions and about 12,800 references. No text of any kind: a decision's value is '{}'.
-- A source i: revisions 1..v+1 in one epoch (50 messages a revision); its root has 3..14 windows and publishes
-- revision 1; version k publishes revision k+1, does the parent's last window again and adds one window.
-- Hashes are stand-ins with the structure of the real ones: h_in(run,window) for the input hash of the run that
-- accepted (IndexCheckpoints.key: run, profile, binding, digest, input), h_ct(profile,source,window) for the content
-- hash (IndexCheckpoints.annotation: profile, input). Sources 2,001 to 5,358 (3,358 of them, 325 with later versions) hold decisions without a content hash.
\set ON_ERROR_STOP 1
CREATE OR REPLACE FUNCTION x_hex(t text) RETURNS text LANGUAGE sql IMMUTABLE AS $$ SELECT encode(sha256(convert_to(t,'UTF8')),'hex') $$;
CREATE OR REPLACE FUNCTION x_id(t text) RETURNS uuid LANGUAGE sql IMMUTABLE AS $$ SELECT md5(t)::uuid $$;
BEGIN;
INSERT INTO ch_security_epoch(singleton,revision) VALUES(true,0) ON CONFLICT DO NOTHING;
INSERT INTO ch_users(id,login,enabled,credential) VALUES('a','a',true,'x'),('b','b',true,'x'),('c','c',true,'x');
INSERT INTO ch_groups(id,owner,name) VALUES(x_id('group'),'a','g');
INSERT INTO ch_members(group_id,user_id) VALUES(x_id('group'),'a'),(x_id('group'),'b');
INSERT INTO ch_embedding_spaces(id,descriptor) VALUES(x_hex('space-1'),'["embedding-space-v2","m","r1",768,false,"q","d","cosine"]'),
  (x_hex('space-2'),'["embedding-space-v2","m","r2",256,true,"q","d","cosine"]');
INSERT INTO ch_index_profiles(profile,embedding_space,policy,descriptor) VALUES
  (x_hex('profile-1'),x_hex('space-1'),'ContextAwareProblemsV1','["index-profile-descriptor-v2",["am","ar","p","65536"],"problem-context-coverage-v1:k"]'),
  (x_hex('profile-2'),x_hex('space-2'),'ContextAwareProblemsV1','["index-profile-descriptor-v2",["am","ar","p","65536"],"problem-context-coverage-v1:k"]'),
  (x_hex('profile-x'),x_hex('space-1'),'ContextAwareProblemsV1','["index-profile-descriptor-v2",["other","ar","p","65536"],"problem-context-coverage-v1:k"]');
INSERT INTO ch_owner_targets(owner,profile) VALUES('a',x_hex('profile-1')),('b',x_hex('profile-1')),('c',x_hex('profile-1'));
CREATE TEMP TABLE x_src ON COMMIT DROP AS
  SELECT i, x_id('s'||i) AS id, CASE WHEN i%3=0 THEN 'b' ELSE 'a' END AS owner,
    CASE WHEN i<=2325 THEN 1+i%21 ELSE 0 END AS versions, 3+i%12 AS root_windows, i>2000 AND i<=5358 AS unkeyed
  FROM generate_series(1,12352) i;
CREATE TEMP TABLE x_gen ON COMMIT DROP AS
  SELECT s.i, s.id AS source, s.owner, k, x_id('g'||s.i||'/'||k) AS id, x_id('g'||s.i||'/0') AS lineage, x_id('r'||s.i||'/'||k) AS run,
    x_id('j'||s.i||'/'||k) AS job, k+1 AS revision, s.root_windows+k AS windows, s.versions, s.unkeyed
  FROM x_src s CROSS JOIN LATERAL generate_series(0,s.versions) k;
INSERT INTO ch_sources(id,owner,source_key,revision,published) SELECT id,owner,'k'||i,versions+1,NULL FROM x_src;
INSERT INTO ch_epochs(id,session_id,raw_path) SELECT x_id('e'||i),id,'p' FROM x_src;
INSERT INTO ch_revisions(session_id,revision,epoch,envelope,message_count,record_count,raw_bytes,message_bytes,fragment_count,raw_state,message_chain)
  SELECT g.source,g.revision,x_id('e'||g.i),jsonb_build_object('digest',x_hex('digest'||g.i||'/'||g.revision)),50*g.revision,50*g.revision,1000,1000,10,
    decode(repeat('00',40),'hex'),decode(repeat('00',32),'hex') FROM x_gen g;
INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id,lineage,lineage_version)
  SELECT id,source,revision,x_hex('profile-1'),CASE WHEN k=0 THEN 'ContextAwareProblems' ELSE 'ContextAwareProblemsLineage' END,1,run,lineage,k FROM x_gen;
INSERT INTO ch_generation_lineage(generation,parent,last_window,cut,pieces)
  SELECT id,CASE WHEN k=0 THEN NULL ELSE x_id('g'||i||'/'||(k-1)) END,windows-1,'{}'::jsonb,windows*20 FROM x_gen;
UPDATE ch_sources s SET published=x_id('g'||x.i||'/'||x.versions) FROM x_src x WHERE s.id=x.id;
-- One Complete job a published revision, with its generation's run; then jobs that failed or were superseded.
INSERT INTO ch_jobs(id,session_id,revision,profile,state,attempts,run_id,completed_windows,total_windows,waiting_since,bulk)
  SELECT job,source,revision,x_hex('profile-1'),'Complete',1,run,windows,windows,NULL,NULL FROM x_gen;
INSERT INTO ch_jobs(id,session_id,revision,profile,state,attempts,error)
  SELECT x_id('jx'||i),id,1,x_hex('profile-x'),'Failed',1,'profile-switch-superseded' FROM x_src;
INSERT INTO ch_jobs(id,session_id,revision,profile,state,attempts,error)
  SELECT x_id('j0'||i),id,1,'retired-profile','Failed',1,'explicit-rebuild-superseded' FROM x_src WHERE i<=9000;
-- The decisions: a root's windows 0..last; a version's new last window, and its parent's last window again: by a
-- decision of its own where the source grew into that window (even k), by reference to the parent's where it did
-- not (odd k).
INSERT INTO ch_index_checkpoints(job_id,run_id,stage,window_ordinal,part,input_hash,output_hash,value,content_hash)
  SELECT g.job,g.run,'Annotation',w,0,x_hex('in:'||g.run||':'||w),x_hex('{}'),'{}',CASE WHEN g.unkeyed THEN NULL ELSE x_hex('ct:profile-1:'||g.i||':'||g.revision||':'||w) END
  FROM x_gen g CROSS JOIN LATERAL generate_series(CASE WHEN g.k=0 THEN 0 WHEN g.k%2=0 THEN g.windows-2 ELSE g.windows-1 END,g.windows-1) w;
INSERT INTO ch_index_checkpoint_refs(job_id,run_id,stage,window_ordinal,part,input_hash,source_job,source_run,source_stage,source_window,source_part,output_hash)
  SELECT g.job,g.run,'Annotation',g.windows-2,0,x_hex('in:'||g.run||':'||(g.windows-2)),k.job_id,k.run_id,'Annotation',k.window_ordinal,0,k.output_hash
  FROM x_gen g JOIN LATERAL (
    -- The checkpoint that holds the parent's decision of that window: the parent's own, or the one its reference names.
    SELECT c.job_id,c.run_id,c.window_ordinal,c.output_hash FROM ch_index_checkpoints c
    WHERE c.job_id=x_id('j'||g.i||'/'||(g.k-1)) AND c.run_id=x_id('r'||g.i||'/'||(g.k-1)) AND c.stage='Annotation' AND c.window_ordinal=g.windows-2 AND c.part=0
    UNION ALL
    SELECT c.job_id,c.run_id,c.window_ordinal,c.output_hash FROM ch_index_checkpoints c
    WHERE g.k>=2 AND (g.k-1)%2=1 AND c.job_id=x_id('j'||g.i||'/'||(g.k-2)) AND c.run_id=x_id('r'||g.i||'/'||(g.k-2)) AND c.stage='Annotation' AND c.window_ordinal=g.windows-2 AND c.part=0
    LIMIT 1) k ON true
  WHERE g.k>0 AND g.k%2=1 AND NOT g.unkeyed;
COMMIT;
ANALYZE;
SELECT (SELECT count(*) FROM ch_sources) AS sources,(SELECT count(*) FROM ch_generations) AS generations,(SELECT count(*) FROM ch_jobs) AS jobs,
  (SELECT count(*) FROM ch_index_checkpoints) AS decisions,(SELECT count(*) FROM ch_index_checkpoint_refs) AS decision_references,
  (SELECT count(*) FROM ch_generations WHERE lineage_version>0 AND id IN(SELECT published FROM ch_sources)) AS published_later_versions;
