-- Decisions that a job accepted and did not publish, and references (specification 4.3, 4.5, 4.6, 7; corrections K1
-- and K2). Owner a targets P1. P1, P2 and P3 are one annotation identity on three embedding spaces; PX is another
-- annotation identity on space 1.
-- The hashes are stand-ins of the same structure as the server's: h_key(run, profile, binding, digest, input) for
-- IndexCheckpoints.key (the input hash) and h_content(profile, input) for the content key. An input is a label:
-- two windows have the same input when they have the same label. So a statement here can recompute, as U7.R10
-- requires, the input hash of ANY stored decision for the run that holds it.
-- Sources (their ids are x_id(name)):
--  `ref`     published at its head (revision 2), windows 0..4. The published run holds window 0 itself and windows
--            1..4 by reference. The reference of window 1 carries the genuine input hash of input x1 and names a
--            genuine decision of ANOTHER input, y1 (the state that migration 027 permits). The one of window 2 is
--            right. The one of window 3 names a decision for x3 of a job of another annotation identity, the one
--            of window 4 a decision for x4 of another session.
--  `mid`     never published, head revision 2. The job of revision 1 was superseded after deciding windows 0 and 1.
--            The head's job is running: it holds windows 0 and 1 by reference, window 2 itself without a content
--            key and window 3 itself. An earlier run of the same job holds another decision for window 3's input, and
--            its id sorts first.
--  `app`     published at revision 1 (windows 0..2, the last one cut), head revision 2: the last window grew. The
--            head's job is running and holds windows 2 and 3.
--  `cut`     published at revision 1 (windows 0..1) by decisions without a content key; at revision 2 the last
--            published window kept its input. The head's job failed after it had decided that window again (as
--            every release before U7 does for a decision without a content key) and window 2 after it. Its
--            decision of window 2 was made for the passage that its own decision of window 1 carries: another
--            input than the one a job has that takes the published decision of window 1.
--  `retry`   published at its head (revision 1, windows 0..1). The owner retried the Complete job, which gave it
--            another run (Database.scala:217); that run decided both windows again, with other results, and
--            failed. (An interrupted rebuild's member is the same state.)
--  `v1`      published at revision 1 by decisions whose input hashes hold another profile id than the job has
--            (4.9). The head's job failed after it had decided every window under today's profile id.
--  `v1 only` the same publication at its head, and nothing else.
--  `moved`   published at revision 1 (windows 0..1). The job of revision 2 decided windows 1 (which had grown) and 2
--            and was superseded by revision 3, whose job has just been queued and holds nothing.
\set ON_ERROR_STOP 1
CREATE OR REPLACE FUNCTION x_hex(t text) RETURNS text LANGUAGE sql IMMUTABLE AS $$ SELECT encode(sha256(convert_to(t,'UTF8')),'hex') $$;
CREATE OR REPLACE FUNCTION x_id(t text) RETURNS uuid LANGUAGE sql IMMUTABLE AS $$ SELECT md5(t)::uuid $$;
CREATE OR REPLACE FUNCTION h_key(run uuid,profile text,binding uuid,digest text,input text) RETURNS text LANGUAGE sql IMMUTABLE AS
  $$ SELECT x_hex('accepted-index-work-v2|'||run||'|'||profile||'|'||binding||'|'||digest||'|k|'||input) $$;
CREATE OR REPLACE FUNCTION h_content(profile text,input text) RETURNS text LANGUAGE sql IMMUTABLE AS $$ SELECT x_hex('window-reuse-v1|'||profile||'|'||input) $$;
-- A decision that the run of a job accepts for an input, as the server writes it; `hashed_as` is the profile id in
-- its input hash (the job's own, but for the rows of `v1`).
CREATE OR REPLACE FUNCTION x_decide(job text,run text,w integer,input text,keyed boolean,hashed_as text DEFAULT NULL) RETURNS void LANGUAGE sql AS $$
  INSERT INTO ch_index_checkpoints(job_id,run_id,stage,window_ordinal,part,input_hash,output_hash,value,content_hash)
  SELECT j.id,x_id(run),'Annotation',w,0,h_key(x_id(run),coalesce(hashed_as,j.profile),r.binding_id,r.snapshot->>'digest',input),
    x_hex(to_jsonb('decision for '||input||' by '||run)::text),to_jsonb('decision for '||input||' by '||run),CASE WHEN keyed THEN h_content(j.profile,input) END
  FROM ch_jobs j JOIN ch_revisions r ON r.session_id=j.session_id AND r.revision=j.revision WHERE j.id=x_id(job) $$;
-- A reference that the run of a job records for an input, naming the decision at (named job, named run, named window).
CREATE OR REPLACE FUNCTION x_refer(job text,run text,w integer,input text,named_job text,named_run text,named_w integer) RETURNS void LANGUAGE sql AS $$
  INSERT INTO ch_index_checkpoint_refs(job_id,run_id,stage,window_ordinal,part,input_hash,source_job,source_run,source_stage,source_window,source_part,output_hash)
  SELECT j.id,x_id(run),'Annotation',w,0,h_key(x_id(run),j.profile,r.binding_id,r.snapshot->>'digest',input),k.job_id,k.run_id,'Annotation',k.window_ordinal,0,k.output_hash
  FROM ch_jobs j JOIN ch_revisions r ON r.session_id=j.session_id AND r.revision=j.revision,ch_index_checkpoints k
  WHERE j.id=x_id(job) AND k.job_id=x_id(named_job) AND k.run_id=x_id(named_run) AND k.stage='Annotation' AND k.window_ordinal=named_w AND k.part=0 $$;
BEGIN;
INSERT INTO ch_security_epoch(singleton,revision) VALUES(true,0) ON CONFLICT DO NOTHING;
INSERT INTO ch_users(id,login,enabled,credential) VALUES('a','a',true,'x');
INSERT INTO ch_embedding_spaces(id,descriptor) VALUES(x_hex('space-1'),'["embedding-space-v2","m","r1",768,false,"q","d","cosine"]'),
  (x_hex('space-2'),'["embedding-space-v2","m","r2",256,true,"q","d","cosine"]'),(x_hex('space-3'),'["embedding-space-v2","m","r3",256,true,"q","d","cosine"]');
INSERT INTO ch_index_profiles(profile,embedding_space,policy,descriptor) VALUES
  ('P1',x_hex('space-1'),'ContextAwareProblemsV1','["index-profile-descriptor-v2",["am","ar","p","65536"],"k"]'),
  ('P2',x_hex('space-2'),'ContextAwareProblemsV1','["index-profile-descriptor-v2",["am","ar","p","65536"],"k"]'),
  ('P3',x_hex('space-3'),'ContextAwareProblemsV1','["index-profile-descriptor-v2",["am","ar","p","65536"],"k"]'),
  ('PX',x_hex('space-1'),'ContextAwareProblemsV1','["index-profile-descriptor-v2",["other","ar","p","65536"],"k"]');
INSERT INTO ch_owner_targets(owner,profile,epoch) VALUES('a','P1',1);
CREATE TABLE x_names(id uuid PRIMARY KEY,name text);
INSERT INTO x_names SELECT x_id(n),n FROM unnest(ARRAY['ref','other','mid','app','cut','v1','v1 only','moved','retry']) n;
INSERT INTO ch_sources(id,owner,source_key,revision) SELECT id,'a',name,CASE WHEN name IN('other','v1 only','retry') THEN 1 WHEN name='moved' THEN 3 ELSE 2 END FROM x_names;
INSERT INTO ch_revisions(session_id,revision,snapshot) SELECT s.id,r,jsonb_build_object('digest',s.source_key||' '||r) FROM ch_sources s CROSS JOIN LATERAL generate_series(1,s.revision) r;
-- The jobs: 'j <source> <revision> <profile>', each with the run 'r <source> <revision> <profile>'.
CREATE TEMP TABLE x_j(name text,revision integer,profile text,state text,error text,stage text,attempts integer) ON COMMIT DROP;
INSERT INTO x_j VALUES
  ('ref',1,'P1','Failed','superseded-revision',NULL,1),('ref',2,'P1','Complete',NULL,NULL,1),('ref',2,'PX','Failed','superseded-revision',NULL,1),
  ('other',1,'P1','Complete',NULL,NULL,1),
  ('mid',1,'P1','Failed','superseded-revision',NULL,1),('mid',2,'P1','Running',NULL,NULL,1),
  ('app',1,'P1','Complete',NULL,NULL,1),('app',2,'P1','Running',NULL,NULL,1),
  ('cut',1,'P1','Complete',NULL,NULL,1),('cut',2,'P1','Failed','model-http','Embedding',5),
  ('v1',1,'P1','Complete',NULL,NULL,1),('v1',2,'P1','Failed','model-http','Embedding',5),
  ('v1 only',1,'P1','Complete',NULL,NULL,1),
  ('moved',1,'P1','Complete',NULL,NULL,1),('moved',2,'P1','Failed','superseded-revision',NULL,1),('moved',3,'P1','Queued',NULL,NULL,0),
  ('retry',1,'P1','Failed','model-http','Embedding',5);
INSERT INTO ch_jobs(id,session_id,revision,profile,state,error,failure_stage,attempts,run_id,waiting_since,bulk,fence)
  SELECT x_id('j '||name||' '||revision||' '||profile),x_id(name),revision,profile,state,error,stage,attempts,x_id('r '||name||' '||revision||' '||profile),
    timestamptz '2026-12-05 08:00:00+00',false,3 FROM x_j;
-- The published generations: roots, each with its cut (the index of its last window).
CREATE TEMP TABLE x_g(name text,revision integer,last_window integer) ON COMMIT DROP;
INSERT INTO x_g VALUES ('ref',2,4),('other',1,4),('app',1,2),('cut',1,1),('v1',1,1),('v1 only',1,1),('moved',1,1),('retry',1,1);
INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,run_id,lineage,lineage_version)
  SELECT x_id('g '||name),x_id(name),revision,'P1','ContextAwareProblems',x_id('r '||name||' '||revision||' P1'),x_id('g '||name),0 FROM x_g;
INSERT INTO ch_generation_lineage(generation,parent,last_window,cut,pieces) SELECT x_id('g '||name),NULL,last_window,'{}',10 FROM x_g;
UPDATE ch_sources s SET published=x_id('g '||g.name) FROM x_g g WHERE s.id=x_id(g.name);
\o /dev/null
-- ref
SELECT x_decide('j ref 2 P1','r ref 2 P1',0,'x0',true);
SELECT x_decide('j ref 1 P1','r ref 1 P1',1,'y1',true),x_decide('j ref 1 P1','r ref 1 P1',2,'x2',true);
SELECT x_decide('j ref 2 PX','r ref 2 PX',3,'x3',true);
SELECT x_decide('j other 1 P1','r other 1 P1',4,'x4',true);
SELECT x_refer('j ref 2 P1','r ref 2 P1',1,'x1','j ref 1 P1','r ref 1 P1',1),x_refer('j ref 2 P1','r ref 2 P1',2,'x2','j ref 1 P1','r ref 1 P1',2),
  x_refer('j ref 2 P1','r ref 2 P1',3,'x3','j ref 2 PX','r ref 2 PX',3),x_refer('j ref 2 P1','r ref 2 P1',4,'x4','j other 1 P1','r other 1 P1',4);
-- mid
SELECT x_decide('j mid 1 P1','r mid 1 P1',0,'m0',true),x_decide('j mid 1 P1','r mid 1 P1',1,'m1',true);
SELECT x_refer('j mid 2 P1','r mid 2 P1',0,'m0','j mid 1 P1','r mid 1 P1',0),x_refer('j mid 2 P1','r mid 2 P1',1,'m1','j mid 1 P1','r mid 1 P1',1);
SELECT x_decide('j mid 2 P1','r mid 2 P1',2,'m2',false),x_decide('j mid 2 P1','r mid 2 P1',3,'m3',true);
-- The label of this run is chosen so that its id sorts before the id of the run that the start ends: today's order
-- among candidates of one revision is by ids.
SELECT x_decide('j mid 2 P1','the first run of j mid 2 P1',3,'m3',true);
-- app
SELECT x_decide('j app 1 P1','r app 1 P1',0,'a0',true),x_decide('j app 1 P1','r app 1 P1',1,'a1',true),x_decide('j app 1 P1','r app 1 P1',2,'a2 as it was at revision 1',true);
SELECT x_decide('j app 2 P1','r app 2 P1',2,'a2',true),x_decide('j app 2 P1','r app 2 P1',3,'a3',true);
-- cut
SELECT x_decide('j cut 1 P1','r cut 1 P1',0,'c0',false),x_decide('j cut 1 P1','r cut 1 P1',1,'c1',false);
SELECT x_decide('j cut 2 P1','r cut 2 P1',1,'c1',true),x_decide('j cut 2 P1','r cut 2 P1',2,'c2 after the ended run''s decision of window 1',true);
-- v1, v1 only
SELECT x_decide('j v1 1 P1','r v1 1 P1',0,'v0',false,'P1 as model identity v1 named it'),x_decide('j v1 1 P1','r v1 1 P1',1,'v1',false,'P1 as model identity v1 named it');
SELECT x_decide('j v1 2 P1','r v1 2 P1',0,'v0',true),x_decide('j v1 2 P1','r v1 2 P1',1,'v1',true),x_decide('j v1 2 P1','r v1 2 P1',2,'v2',true);
SELECT x_decide('j v1 only 1 P1','r v1 only 1 P1',0,'w0',false,'P1 as model identity v1 named it'),x_decide('j v1 only 1 P1','r v1 only 1 P1',1,'w1',false,'P1 as model identity v1 named it');
-- retry: the generation's run is 'r retry 1 P1'; the job's run since the retry is 'r retry 1 P1 retried'.
UPDATE ch_jobs SET run_id=x_id('r retry 1 P1 retried') WHERE id=x_id('j retry 1 P1');
SELECT x_decide('j retry 1 P1','r retry 1 P1',0,'t0',true),x_decide('j retry 1 P1','r retry 1 P1',1,'t1',true);
SELECT x_decide('j retry 1 P1','r retry 1 P1 retried',0,'t0',true),x_decide('j retry 1 P1','r retry 1 P1 retried',1,'t1',true);
-- moved
SELECT x_decide('j moved 1 P1','r moved 1 P1',0,'h0',true),x_decide('j moved 1 P1','r moved 1 P1',1,'h1 as it was at revision 1',true);
SELECT x_decide('j moved 2 P1','r moved 2 P1',1,'h1',true),x_decide('j moved 2 P1','r moved 2 P1',2,'h2',true);
\o
-- An unfinished chain of annotation answers of the running job of `mid`, at the window it was deciding.
INSERT INTO ch_annotation_partials(job_id,run_id,retry_epoch,window_ordinal,profile,content_hash,input_hash,attempt,window_fragments,covered_fragments,continuations,stops,chain_id,format,kept,kept_hash)
  VALUES(x_id('j mid 2 P1'),x_id('r mid 2 P1'),0,4,'P1',x_hex('c'),x_hex('i'),1,8,3,1,ARRAY[3],x_id('chain'),'f','[]',x_hex('k'));
-- The inputs that a job of the head revision has, window by window, and whether the window is of published content
-- (U7.R13: the revision continues the published one and every fragment is of a message of the published revision;
-- for a job of another space such a window is expected). A job takes the published decisions for published content
-- (U7.R11), so the input of a window beyond it is the one that those decisions carry.
CREATE TABLE x_inputs(name text,w integer,input text,expected boolean,PRIMARY KEY(name,w));
INSERT INTO x_inputs VALUES ('ref',0,'x0',true),('ref',1,'x1',true),('ref',2,'x2',true),('ref',3,'x3',true),('ref',4,'x4',true),
  ('mid',0,'m0',false),('mid',1,'m1',false),('mid',2,'m2',false),('mid',3,'m3',false),('mid',4,'m4',false),
  ('app',0,'a0',true),('app',1,'a1',true),('app',2,'a2',false),('app',3,'a3',false),('app',4,'a4',false),
  ('cut',0,'c0',true),('cut',1,'c1',true),('cut',2,'c2 after the published decision of window 1',false),
  ('retry',0,'t0',true),('retry',1,'t1',true),
  ('v1',0,'v0',true),('v1',1,'v1',true),('v1',2,'v2',false),
  ('v1 only',0,'w0',true),('v1 only',1,'w1',true),
  ('moved',0,'h0',true),('moved',1,'h1',false),('moved',2,'h2',false),('moved',3,'h3',false);
CREATE TABLE x_runs AS SELECT id AS job,run_id FROM ch_jobs;
COMMIT;
