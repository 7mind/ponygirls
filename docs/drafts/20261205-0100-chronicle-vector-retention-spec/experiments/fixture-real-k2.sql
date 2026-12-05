-- Rows of K2 on the real tables: source S publishes generation G2 (chunk c9, served). Generation G is replaced: chunks
-- c1..c3 (ordinals 1..3) with their search rows (and the word lists that the trigger of migration 036 writes); its
-- retirement is queued as a generation's (ch_generation_retirements) and as the range [1,4) (ch_search_retirements).
DELETE FROM ch_index_checkpoint_refs; DELETE FROM ch_index_checkpoints; DELETE FROM ch_generation_retirements;
DELETE FROM ch_search_retirements;
DELETE FROM ch_search_chunks; DELETE FROM ch_chunks; UPDATE ch_sources SET published=NULL; DELETE FROM ch_generations;
DELETE FROM ch_jobs; DELETE FROM ch_sources;
INSERT INTO ch_sources(id,source_key,revision) VALUES('aaaaaaaa-0000-0000-0000-000000000001','s1',2);
INSERT INTO ch_generations(id,session_id,revision,profile,passage_format) VALUES
  ('dddddddd-0000-0000-0000-000000000001','aaaaaaaa-0000-0000-0000-000000000001',1,'p1','ContextAwareProblems'),
  ('dddddddd-0000-0000-0000-000000000002','aaaaaaaa-0000-0000-0000-000000000001',2,'p1','ContextAwareProblems');
UPDATE ch_sources SET published='dddddddd-0000-0000-0000-000000000002';
INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal) SELECT ('eeeeeeee-0000-0000-0000-00000000000'||i)::uuid,
  'dddddddd-0000-0000-0000-000000000001','{"text":"t","summary":"s","tags":[]}'::jsonb,to_tsvector('simple','t'),'[1,0]'::vector,i FROM generate_series(1,3) i;
INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal) VALUES('eeeeeeee-0000-0000-0000-000000000009',
  'dddddddd-0000-0000-0000-000000000002','{"text":"t","summary":"s","tags":[]}'::jsonb,to_tsvector('simple','t'),'[1,0]'::vector,1);
INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding,ordinal)
  SELECT ch.id,ch.generation,g.session_id,g.revision,g.profile,ch.document,ch.embedding,ch.ordinal FROM ch_chunks ch JOIN ch_generations g ON g.id=ch.generation;
INSERT INTO ch_generation_retirements VALUES('dddddddd-0000-0000-0000-000000000001',false);
INSERT INTO ch_search_retirements(session_id,origin,piece_lo,piece_hi) VALUES('aaaaaaaa-0000-0000-0000-000000000001','dddddddd-0000-0000-0000-000000000001',1,4);
