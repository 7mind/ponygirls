-- Fixture of K2: source S publishes generation G2 (chunk c9, served). Generation G is replaced: chunks c1..c3
-- (ordinals 1..3) with their search rows and word lists, and its retirement is queued, as a generation's
-- (ch_generation_retirements) and as the range [1,4) of its pieces (ch_search_retirements).
TRUNCATE ch_revisions,ch_search_retirements,ch_generation_retirements,ch_staged_generations,ch_search_words,ch_search_chunks,ch_chunks,ch_generations,ch_index_checkpoint_refs,ch_index_checkpoints,ch_jobs,ch_sources CASCADE;
INSERT INTO ch_sources(id,revision) VALUES('aaaaaaaa-0000-0000-0000-000000000001',2);
INSERT INTO ch_revisions VALUES('aaaaaaaa-0000-0000-0000-000000000001',1),('aaaaaaaa-0000-0000-0000-000000000001',2);
INSERT INTO ch_generations VALUES('dddddddd-0000-0000-0000-000000000001','aaaaaaaa-0000-0000-0000-000000000001',1,'p1'),
  ('dddddddd-0000-0000-0000-000000000002','aaaaaaaa-0000-0000-0000-000000000001',2,'p1');
UPDATE ch_sources SET published='dddddddd-0000-0000-0000-000000000002';
INSERT INTO ch_chunks SELECT ('eeeeeeee-0000-0000-0000-00000000000'||i)::uuid,'dddddddd-0000-0000-0000-000000000001','{}'::jsonb,
  to_tsvector('simple','t'),'[1,0]'::vector,i FROM generate_series(1,3) i;
INSERT INTO ch_chunks VALUES('eeeeeeee-0000-0000-0000-000000000009','dddddddd-0000-0000-0000-000000000002','{}'::jsonb,to_tsvector('simple','t'),'[1,0]'::vector,1);
INSERT INTO ch_search_chunks SELECT ch.id,ch.generation,g.session_id,g.revision,g.profile,ch.document,ch.embedding,ch.ordinal
  FROM ch_chunks ch JOIN ch_generations g ON g.id=ch.generation;
INSERT INTO ch_search_words SELECT id,document FROM ch_search_chunks;
INSERT INTO ch_generation_retirements VALUES('dddddddd-0000-0000-0000-000000000001',false);
INSERT INTO ch_search_retirements VALUES('aaaaaaaa-0000-0000-0000-000000000001','dddddddd-0000-0000-0000-000000000001',1,4);
