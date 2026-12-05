-- Rows of K1 on the real tables: source S at revision 1; job J2 (Complete) holds reference r to part P of job J1
-- (Complete), which also holds part P0.
DELETE FROM ch_index_checkpoint_refs; DELETE FROM ch_index_checkpoints; DELETE FROM ch_generation_retirements;
DELETE FROM ch_search_retirements;
DELETE FROM ch_search_chunks; DELETE FROM ch_chunks; UPDATE ch_sources SET published=NULL; DELETE FROM ch_generations;
DELETE FROM ch_jobs; DELETE FROM ch_sources;
INSERT INTO ch_sources(id,source_key,revision) VALUES('aaaaaaaa-0000-0000-0000-000000000001','s1',1);
INSERT INTO ch_jobs(id,session_id,revision,profile,state,run_id) VALUES
 ('bbbbbbbb-0000-0000-0000-000000000002','aaaaaaaa-0000-0000-0000-000000000001',1,'p2','Complete','cccccccc-0000-0000-0000-000000000002'),
 ('bbbbbbbb-0000-0000-0000-000000000001','aaaaaaaa-0000-0000-0000-000000000001',1,'p1','Complete','cccccccc-0000-0000-0000-000000000001');
INSERT INTO ch_index_checkpoints(job_id,run_id,stage,window_ordinal,part,input_hash,output_hash,value) VALUES
 ('bbbbbbbb-0000-0000-0000-000000000001','cccccccc-0000-0000-0000-000000000001','Embedding',0,0,'i','o','[[1]]'),
 ('bbbbbbbb-0000-0000-0000-000000000001','cccccccc-0000-0000-0000-000000000001','Embedding',1,0,'i','o','[[1]]');
INSERT INTO ch_index_checkpoint_refs(job_id,run_id,stage,window_ordinal,part,input_hash,source_job,source_run,source_stage,source_window,source_part,output_hash)
 VALUES('bbbbbbbb-0000-0000-0000-000000000002','cccccccc-0000-0000-0000-000000000002','Embedding',1,0,'i',
 'bbbbbbbb-0000-0000-0000-000000000001','cccccccc-0000-0000-0000-000000000001','Embedding',1,0,'o');
