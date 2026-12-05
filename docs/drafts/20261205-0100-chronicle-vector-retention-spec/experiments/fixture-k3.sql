-- Fixture of K3: a job with its source (Complete) holds parts w0..w4. References to w0, w1, w2 are held by jobs without
-- a source row (session_id NULL): one Complete, one that holds another run, one Failed. A reference to w3 is held by a
-- Complete job with its source; w4 has no reference. Three more jobs without a source (Complete, another run, Failed)
-- hold one part each.
TRUNCATE ch_revisions,ch_search_retirements,ch_generation_retirements,ch_staged_generations,ch_search_words,ch_search_chunks,ch_chunks,ch_generations,ch_index_checkpoint_refs,ch_index_checkpoints,ch_jobs,ch_sources CASCADE;
INSERT INTO ch_sources(id,revision) VALUES('aaaaaaaa-0000-0000-0000-000000000001',2);
INSERT INTO ch_jobs(id,session_id,revision,profile,state,run_id) VALUES
 ('bbbbbbbb-0000-0000-0000-000000000001','aaaaaaaa-0000-0000-0000-000000000001',1,'own','Complete','cccccccc-0000-0000-0000-000000000001'),
 ('bbbbbbbb-0000-0000-0000-00000000000a',NULL,1,'ra','Complete','cccccccc-0000-0000-0000-00000000000a'),
 ('bbbbbbbb-0000-0000-0000-00000000000b',NULL,1,'rb','Running','cccccccc-0000-0000-0000-0000000000bb'),
 ('bbbbbbbb-0000-0000-0000-00000000000c',NULL,1,'rc','Failed','cccccccc-0000-0000-0000-00000000000c'),
 ('bbbbbbbb-0000-0000-0000-00000000000d','aaaaaaaa-0000-0000-0000-000000000001',1,'rd','Complete','cccccccc-0000-0000-0000-00000000000d'),
 ('bbbbbbbb-0000-0000-0000-00000000001d',NULL,1,'jd','Complete','cccccccc-0000-0000-0000-00000000001d'),
 ('bbbbbbbb-0000-0000-0000-00000000001e',NULL,1,'je','Running','cccccccc-0000-0000-0000-0000000000ee'),
 ('bbbbbbbb-0000-0000-0000-00000000001f',NULL,1,'jf','Failed','cccccccc-0000-0000-0000-00000000001f');
INSERT INTO ch_index_checkpoints(job_id,run_id,stage,window_ordinal,part,input_hash,output_hash,value)
 SELECT 'bbbbbbbb-0000-0000-0000-000000000001','cccccccc-0000-0000-0000-000000000001','Embedding',w,0,'i','o','[[1]]' FROM generate_series(0,4) w;
INSERT INTO ch_index_checkpoints(job_id,run_id,stage,window_ordinal,part,input_hash,output_hash,value) VALUES
 ('bbbbbbbb-0000-0000-0000-00000000001d','cccccccc-0000-0000-0000-00000000001d','Embedding',0,0,'i','o','[[1]]'),
 ('bbbbbbbb-0000-0000-0000-00000000001e','cccccccc-0000-0000-0000-00000000001e','Embedding',0,0,'i','o','[[1]]'),
 ('bbbbbbbb-0000-0000-0000-00000000001f','cccccccc-0000-0000-0000-00000000001f','Embedding',0,0,'i','o','[[1]]');
INSERT INTO ch_index_checkpoint_refs
 SELECT ('bbbbbbbb-0000-0000-0000-00000000000'||x)::uuid,('cccccccc-0000-0000-0000-00000000000'||x)::uuid,'Embedding',0,0,'i',
   'bbbbbbbb-0000-0000-0000-000000000001','cccccccc-0000-0000-0000-000000000001','Embedding',w,0,'o'
 FROM (VALUES('a',0),('b',1),('c',2),('d',3)) v(x,w);
