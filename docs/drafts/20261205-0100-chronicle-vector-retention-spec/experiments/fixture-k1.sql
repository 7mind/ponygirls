-- Fixture of K1: source S at revision 1; job J2 (Complete, stored first) holds reference r to part P of job J1
-- (Complete, stored second), which also holds part P0 before P.
TRUNCATE ch_revisions,ch_search_retirements,ch_generation_retirements,ch_staged_generations,ch_search_words,ch_search_chunks,ch_chunks,ch_generations,ch_index_checkpoint_refs,ch_index_checkpoints,ch_jobs,ch_sources CASCADE;
INSERT INTO ch_sources(id,revision) VALUES('aaaaaaaa-0000-0000-0000-000000000001',1);
INSERT INTO ch_jobs(id,session_id,revision,profile,state,run_id) VALUES
 ('bbbbbbbb-0000-0000-0000-000000000002','aaaaaaaa-0000-0000-0000-000000000001',1,'p2','Complete','cccccccc-0000-0000-0000-000000000002');
INSERT INTO ch_jobs(id,session_id,revision,profile,state,run_id) VALUES
 ('bbbbbbbb-0000-0000-0000-000000000001','aaaaaaaa-0000-0000-0000-000000000001',1,'p1','Complete','cccccccc-0000-0000-0000-000000000001');
INSERT INTO ch_index_checkpoints(job_id,run_id,stage,window_ordinal,part,input_hash,output_hash,value) VALUES
 ('bbbbbbbb-0000-0000-0000-000000000001','cccccccc-0000-0000-0000-000000000001','Embedding',0,0,'i','o','[[1]]'),
 ('bbbbbbbb-0000-0000-0000-000000000001','cccccccc-0000-0000-0000-000000000001','Embedding',1,0,'i','o','[[1]]');
INSERT INTO ch_index_checkpoint_refs VALUES('bbbbbbbb-0000-0000-0000-000000000002','cccccccc-0000-0000-0000-000000000002','Embedding',1,0,'i',
 'bbbbbbbb-0000-0000-0000-000000000001','cccccccc-0000-0000-0000-000000000001','Embedding',1,0,'o');
