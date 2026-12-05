-- The situations of a retargeting (section 3 of the specification), one source each. Owner a targets P1 (space 1);
-- owner x targets PX (space 1, another annotation descriptor); owner d targets P2 (space 2) already. The start that
-- adopts has P2 as its profile. A source is named by its situation; its id is x_id(name).
\set ON_ERROR_STOP 1
CREATE OR REPLACE FUNCTION x_hex(t text) RETURNS text LANGUAGE sql IMMUTABLE AS $$ SELECT encode(sha256(convert_to(t,'UTF8')),'hex') $$;
CREATE OR REPLACE FUNCTION x_id(t text) RETURNS uuid LANGUAGE sql IMMUTABLE AS $$ SELECT md5(t)::uuid $$;
BEGIN;
INSERT INTO ch_security_epoch(singleton,revision) VALUES(true,0) ON CONFLICT DO NOTHING;
INSERT INTO ch_users(id,login,enabled,credential) VALUES('a','a',true,'x'),('x','x',true,'x'),('d','d',true,'x');
INSERT INTO ch_embedding_spaces(id,descriptor) VALUES(x_hex('space-1'),'["embedding-space-v2","m","r1",768,false,"q","d","cosine"]'),
  (x_hex('space-2'),'["embedding-space-v2","m","r2",256,true,"q","d","cosine"]');
INSERT INTO ch_index_profiles(profile,embedding_space,policy,descriptor) VALUES
  ('P1',x_hex('space-1'),'ContextAwareProblemsV1','["index-profile-descriptor-v2",["am","ar","p","65536"],"k"]'),
  ('P2',x_hex('space-2'),'ContextAwareProblemsV1','["index-profile-descriptor-v2",["am","ar","p","65536"],"k"]'),
  ('PX',x_hex('space-1'),'ContextAwareProblemsV1','["index-profile-descriptor-v2",["other","ar","p","65536"],"k"]'),
  ('P0',x_hex('space-1'),'ContextAwareProblemsV1','["index-profile-descriptor-v2",["older","ar","p","65536"],"k"]');
INSERT INTO ch_owner_targets(owner,profile,epoch) VALUES('a','P1',4),('x','PX',0),('d','P2',0);
CREATE TEMP TABLE x_s(name text,owner text,head integer,tombstone boolean) ON COMMIT DROP;
INSERT INTO x_s VALUES
  ('published at its head','a',1,false),('published at its head, a retry of its job failed','a',1,false),('head ahead, its job queued as fresh work','a',2,false),('head ahead, its job running under a lease','a',2,false),
  ('head ahead, its job failed','a',2,false),('never published, its job queued','a',1,false),('never published, its job held','a',1,false),
  ('published under another annotation identity, no job under the target','a',1,false),
  ('rebuilt under another annotation identity, then switched back: the job under the target complete','a',1,false),('purged','a',1,true),
  ('published under the new profile at its head','a',1,false),('published under the earlier profile, a superseded job of the new one','a',1,false),
  ('member of a rebuild that has not reached it','a',1,false),('of an owner on another annotation identity','x',1,false),
  ('of an owner on the new profile','d',1,false);
INSERT INTO ch_sources(id,owner,source_key,revision,tombstone) SELECT x_id(name),owner,name,head,tombstone FROM x_s;
INSERT INTO ch_revisions(session_id,revision,snapshot) SELECT x_id(name),r,'{}'::jsonb FROM x_s CROSS JOIN LATERAL generate_series(1,head) r;
CREATE TEMP TABLE x_g(name text,revision integer,profile text) ON COMMIT DROP;
INSERT INTO x_g VALUES ('published at its head',1,'P1'),('published at its head, a retry of its job failed',1,'P1'),('head ahead, its job queued as fresh work',1,'P1'),('head ahead, its job running under a lease',1,'P1'),
  ('head ahead, its job failed',1,'P1'),('published under another annotation identity, no job under the target',1,'P0'),
  ('rebuilt under another annotation identity, then switched back: the job under the target complete',1,'P0'),
  ('published under the new profile at its head',1,'P2'),('published under the earlier profile, a superseded job of the new one',1,'P1'),
  ('member of a rebuild that has not reached it',1,'P1'),('of an owner on another annotation identity',1,'PX'),('of an owner on the new profile',1,'P2');
INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,run_id,lineage,lineage_version)
  SELECT x_id('g:'||name),x_id(name),revision,profile,'ContextAwareProblems',x_id('r:'||name||':'||revision||':'||profile),x_id('g:'||name),0 FROM x_g;
UPDATE ch_sources s SET published=x_id('g:'||g.name) FROM x_g g WHERE s.id=x_id(g.name);
-- The jobs: (source, revision, profile, state, error, lease, waiting since, bulk).
CREATE TEMP TABLE x_j(name text,revision integer,profile text,state text,error text,lease interval,waited interval,bulk boolean) ON COMMIT DROP;
INSERT INTO x_j VALUES
  ('published at its head',1,'P1','Complete',NULL,NULL,NULL,NULL),
  ('published at its head, a retry of its job failed',1,'P1','Failed','model-http',NULL,'6 days',true),
  ('head ahead, its job queued as fresh work',1,'P1','Complete',NULL,NULL,NULL,NULL),('head ahead, its job queued as fresh work',2,'P1','Queued',NULL,NULL,'90 seconds',false),
  ('head ahead, its job running under a lease',1,'P1','Complete',NULL,NULL,NULL,NULL),('head ahead, its job running under a lease',2,'P1','Running',NULL,'5 minutes','2 hours',false),
  ('head ahead, its job failed',1,'P1','Complete',NULL,NULL,NULL,NULL),('head ahead, its job failed',2,'P1','Failed','annotation-exhausted',NULL,'3 days',false),
  ('never published, its job queued',1,'P1','Queued',NULL,NULL,'10 seconds',false),
  ('never published, its job held',1,'P1','Queued','database-transient','10 minutes','1 hour',false),
  ('published under another annotation identity, no job under the target',1,'P0','Complete',NULL,NULL,NULL,NULL),
  ('rebuilt under another annotation identity, then switched back: the job under the target complete',1,'P1','Complete',NULL,NULL,NULL,NULL),
  ('rebuilt under another annotation identity, then switched back: the job under the target complete',1,'P0','Complete',NULL,NULL,NULL,NULL),
  ('purged',1,'P1','Queued',NULL,NULL,'1 minute',false),
  ('published under the new profile at its head',1,'P2','Complete',NULL,NULL,NULL,NULL),('published under the new profile at its head',1,'P1','Failed','embedding-space-superseded',NULL,NULL,true),
  ('published under the earlier profile, a superseded job of the new one',1,'P1','Complete',NULL,NULL,NULL,NULL),
  ('published under the earlier profile, a superseded job of the new one',1,'P2','Failed','embedding-space-superseded',NULL,'5 days',true),
  ('member of a rebuild that has not reached it',1,'P1','Queued',NULL,NULL,'4 hours',true),
  ('of an owner on another annotation identity',1,'PX','Complete',NULL,NULL,NULL,NULL),
  ('of an owner on the new profile',1,'P2','Complete',NULL,NULL,NULL,NULL);
INSERT INTO ch_jobs(id,session_id,revision,profile,state,error,lease_until,waiting_since,bulk,run_id,attempts,fence)
  SELECT x_id('j:'||name||':'||revision||':'||profile),x_id(name),revision,profile,state,error,clock_timestamp()+lease,
    CASE WHEN waited IS NULL THEN NULL ELSE timestamptz '2026-12-05 08:00:00+00'-waited END,bulk,x_id('r:'||name||':'||revision||':'||profile),
    CASE WHEN state='Failed' THEN 5 WHEN state='Queued' THEN 0 ELSE 1 END,7 FROM x_j;
INSERT INTO ch_reindex_requests(owner,request_id,target_profile,selection_hash,result) VALUES('a',x_id('rebuild'),'P1',x_hex('selection'),'{}');
INSERT INTO ch_reindex_members(owner,request_id,session_id,revision,job_id,run_id,target_epoch,previous_generation)
  SELECT 'a',x_id('rebuild'),x_id(n),1,x_id('j:'||n||':1:P1'),x_id('r:'||n||':1:P1'),4,x_id('g:'||n) FROM (VALUES('member of a rebuild that has not reached it')) v(n);
-- An embedding part of the run of each job that has worked: E1 removes a part once its run has ended (E1.R6).
INSERT INTO ch_index_checkpoints(job_id,run_id,stage,window_ordinal,part,input_hash,output_hash,value)
  SELECT j.id,j.run_id,'Embedding',0,0,x_hex('in'),x_hex('[]'),'[]' FROM ch_jobs j WHERE j.state IN('Running','Failed') OR j.error IS NOT NULL;
CREATE TABLE x_names AS SELECT x_id(name) AS id,name FROM x_s;
CREATE TABLE x_runs AS SELECT id AS job,run_id FROM ch_jobs;
COMMIT;
