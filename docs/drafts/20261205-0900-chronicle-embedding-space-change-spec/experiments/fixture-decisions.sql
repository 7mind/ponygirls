-- Published decisions (section 4 of the specification): three sources of owner a, all published under P1.
-- `lineage`: a root of windows 0..3 (revision 1); version 1 (revision 2) begins at window 3, where the source grew:
--   it holds its own decision of window 3 and of the new window 4; version 2 (revision 3) begins at window 4, which
--   did not change: it holds a reference to version 1's decision of window 4 and its own of window 5. Version 1's
--   run also holds a decision of window 1 that it never published (left by an attempt that began as a root).
-- `plain`: a generation without a lineage (as a release before migration 028 published), windows 0..1, no content hash.
-- `gap`: a root of windows 0..2 whose decision of window 1 is gone.
-- h_in(run,window) stands for the input hash that the run stored for the window's input (IndexCheckpoints.key);
-- a decision's value names who accepted it.
\set ON_ERROR_STOP 1
CREATE OR REPLACE FUNCTION x_hex(t text) RETURNS text LANGUAGE sql IMMUTABLE AS $$ SELECT encode(sha256(convert_to(t,'UTF8')),'hex') $$;
CREATE OR REPLACE FUNCTION x_id(t text) RETURNS uuid LANGUAGE sql IMMUTABLE AS $$ SELECT md5(t)::uuid $$;
CREATE OR REPLACE FUNCTION h_in(run uuid,w integer) RETURNS text LANGUAGE sql IMMUTABLE AS $$ SELECT x_hex('in:'||run||':'||w) $$;
BEGIN;
INSERT INTO ch_security_epoch(singleton,revision) VALUES(true,0) ON CONFLICT DO NOTHING;
INSERT INTO ch_users(id,login,enabled,credential) VALUES('a','a',true,'x');
INSERT INTO ch_embedding_spaces(id,descriptor) VALUES(x_hex('space-1'),'["embedding-space-v2","m","r1",768,false,"q","d","cosine"]'),
  (x_hex('space-2'),'["embedding-space-v2","m","r2",256,true,"q","d","cosine"]');
INSERT INTO ch_index_profiles(profile,embedding_space,policy,descriptor) VALUES
  ('P1',x_hex('space-1'),'ContextAwareProblemsV1','["index-profile-descriptor-v2",["am","ar","p","65536"],"k"]'),
  ('P2',x_hex('space-2'),'ContextAwareProblemsV1','["index-profile-descriptor-v2",["am","ar","p","65536"],"k"]');
INSERT INTO ch_owner_targets(owner,profile,epoch) VALUES('a','P2',1);
INSERT INTO ch_sources(id,owner,source_key,revision) VALUES(x_id('lineage'),'a','lineage',3),(x_id('plain'),'a','plain',1),(x_id('gap'),'a','gap',1);
INSERT INTO ch_revisions(session_id,revision,snapshot) VALUES(x_id('lineage'),1,'{"digest":"d1"}'),(x_id('lineage'),2,'{"digest":"d2"}'),(x_id('lineage'),3,'{"digest":"d3"}'),
  (x_id('plain'),1,'{"digest":"p1"}'),(x_id('gap'),1,'{"digest":"g1"}');
INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,run_id,lineage,lineage_version) VALUES
  (x_id('root'),x_id('lineage'),1,'P1','ContextAwareProblems',x_id('run root'),x_id('root'),0),
  (x_id('version 1'),x_id('lineage'),2,'P1','ContextAwareProblemsLineage',x_id('run version 1'),x_id('root'),1),
  (x_id('version 2'),x_id('lineage'),3,'P1','ContextAwareProblemsLineage',x_id('run version 2'),x_id('root'),2),
  (x_id('plain generation'),x_id('plain'),1,'P1','ContextAwareProblems',x_id('run plain'),NULL,NULL),
  (x_id('gap generation'),x_id('gap'),1,'P1','ContextAwareProblems',x_id('run gap'),x_id('gap generation'),0);
INSERT INTO ch_generation_lineage(generation,parent,last_window,cut,pieces) VALUES
  (x_id('root'),NULL,3,'{}',40),(x_id('version 1'),x_id('root'),4,'{}',50),(x_id('version 2'),x_id('version 1'),5,'{}',60),(x_id('gap generation'),NULL,2,'{}',30);
UPDATE ch_sources SET published=x_id('version 2') WHERE id=x_id('lineage');
UPDATE ch_sources SET published=x_id('plain generation') WHERE id=x_id('plain');
UPDATE ch_sources SET published=x_id('gap generation') WHERE id=x_id('gap');
INSERT INTO ch_jobs(id,session_id,revision,profile,state,run_id) VALUES
  (x_id('job root'),x_id('lineage'),1,'P1','Complete',x_id('run root')),(x_id('job version 1'),x_id('lineage'),2,'P1','Complete',x_id('run version 1')),
  (x_id('job version 2'),x_id('lineage'),3,'P1','Complete',x_id('run version 2')),(x_id('job plain'),x_id('plain'),1,'P1','Complete',x_id('run plain')),
  (x_id('job gap'),x_id('gap'),1,'P1','Complete',x_id('run gap')),
  (x_id('job new lineage'),x_id('lineage'),3,'P2','Running',x_id('run new lineage')),(x_id('job new plain'),x_id('plain'),1,'P2','Running',x_id('run new plain')),
  (x_id('job new gap'),x_id('gap'),1,'P2','Running',x_id('run new gap'));
CREATE TEMP TABLE x_k(job text,w integer,keyed boolean) ON COMMIT DROP;
INSERT INTO x_k VALUES ('root',0,true),('root',1,true),('root',2,true),('root',3,true),('version 1',1,true),('version 1',3,true),('version 1',4,true),('version 2',5,true),
  ('plain',0,false),('plain',1,false),('gap',0,true),('gap',2,true);
INSERT INTO ch_index_checkpoints(job_id,run_id,stage,window_ordinal,part,input_hash,output_hash,value,content_hash)
  SELECT x_id('job '||job),x_id('run '||job),'Annotation',w,0,h_in(x_id('run '||job),w),x_hex('"decision of '||job||' at window '||w||'"'),'"decision of '||job||' at window '||w||'"',
    CASE WHEN keyed THEN x_hex('ct:P1:'||job||':'||w) END FROM x_k;
INSERT INTO ch_index_checkpoint_refs(job_id,run_id,stage,window_ordinal,part,input_hash,source_job,source_run,source_stage,source_window,source_part,output_hash)
  SELECT x_id('job version 2'),x_id('run version 2'),'Annotation',4,0,h_in(x_id('run version 2'),4),job_id,run_id,'Annotation',4,0,output_hash
  FROM ch_index_checkpoints WHERE job_id=x_id('job version 1') AND window_ordinal=4;
COMMIT;
