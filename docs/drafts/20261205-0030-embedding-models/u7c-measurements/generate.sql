-- Unit U7c, measurements W 1 to W 3: the synthetic rows. psql -v part=base|messages|snapshots|rest [-v shard=0..3]
-- [-v sessions=FILE]. Ids are md5 of a name (syn_id), so that the walk's script names a row without asking for it.
-- A message is 3.5 kB of text that compresses to about half (the readings: 7.27 GB over 2,056,891 messages; the
-- team's sizes are skewed and these are not). The snapshot of a session without an epoch holds its messages and
-- as much again as its files: ITS TRUE SIZE WAS NOT READ. A decision is 2.5 kB (not read either).
SET session_replication_role = replica;
SELECT :'part'='base' AS is_base, :'part'='messages' AS is_messages, :'part'='snapshots' AS is_snapshots, :'part'='rest' AS is_rest \gset
\if :is_base
BEGIN;
CREATE TABLE syn_sessions(i int PRIMARY KEY, kind text NOT NULL, windows int NOT NULL, messages int NOT NULL, chain int NOT NULL);
COPY syn_sessions FROM :'sessions';
CREATE FUNCTION syn_id(text,int,int) RETURNS uuid LANGUAGE sql IMMUTABLE PARALLEL SAFE AS $$ SELECT md5($1||$2||'.'||$3)::uuid $$;
CREATE FUNCTION syn_text(text,int) RETURNS text LANGUAGE sql IMMUTABLE PARALLEL SAFE AS $$ SELECT string_agg(repeat(md5($1||'.'||n),2),' ') FROM generate_series(1,$2) n $$;
INSERT INTO ch_embedding_spaces(id,descriptor) VALUES (repeat('a',64),'{"form":"embedding-space-v2"}');
INSERT INTO ch_index_profiles(profile,embedding_space,policy,descriptor) VALUES
  (repeat('1',64),repeat('a',64),'ContextAwareProblemsV1','["index-profile-descriptor-v2",["m","r","p","4096"],"passages"]'),
  (repeat('2',64),repeat('a',64),'ContextAwareProblemsV1','["index-profile-descriptor-v2",["m","r","p","8192"],"passages"]'),
  (repeat('3',64),repeat('a',64),'ContiguousPassagesV1','["index-profile-descriptor-v1",["h","m","r","p","4096"],"passages"]'),
  (repeat('4',64),repeat('a',64),'LegacyV4','["index-profile-descriptor-v1",["h","m","r","p","4096"],"passages"]');
INSERT INTO ch_users(id,login,enabled,credential) VALUES ('owner-1','owner-1',true,'x');
INSERT INTO ch_owner_targets(owner,profile) VALUES ('owner-1',repeat('1',64));
INSERT INTO ch_sources(id,owner,source_key,revision,published,tombstone)
SELECT syn_id('s',i,0),'owner-1','key-'||i, CASE kind WHEN 'E' THEN chain WHEN 'B' THEN 2 ELSE 1 END,
       CASE WHEN kind IN ('E','L') THEN syn_id('g',i,chain-1) WHEN kind='B' THEN syn_id('g',i,0) END, false FROM syn_sessions;
INSERT INTO ch_epochs(id,session_id,raw_path) SELECT syn_id('e',i,0),syn_id('s',i,0),'raw/'||i FROM syn_sessions WHERE kind IN ('E','N');
-- A version of a chain is a revision of the session's one epoch, with the job and the generation that published it.
INSERT INTO ch_revisions(session_id,revision,epoch,envelope,message_count,record_count,raw_bytes,message_bytes,fragment_count,raw_state,message_chain,message_time)
SELECT syn_id('s',s.i,0),v+1,syn_id('e',s.i,0),jsonb_build_object('digest',md5('d'||s.i||'.'||v)||md5('D'||s.i||'.'||v),'source',repeat('x',850)),
       (s.messages::bigint*(v+1)+s.chain-1)/s.chain,s.messages,s.messages::bigint*3537,s.messages::bigint*3537,s.messages*2,decode(repeat('00',40),'hex'),decode(repeat('00',32),'hex'),'2026-01-01T00:00:00Z'
FROM syn_sessions s CROSS JOIN LATERAL generate_series(0,s.chain-1) v WHERE s.kind IN ('E','N');
INSERT INTO ch_revisions(session_id,revision,snapshot)
SELECT syn_id('s',i,0),r,jsonb_build_object('digest',md5('d'||i)||md5('D'||i),'messages','[]'::jsonb,'files','[]'::jsonb)
FROM syn_sessions CROSS JOIN generate_series(1,2) r WHERE kind='B';
INSERT INTO ch_revision_info(session_id,revision,metadata,source,completion,redacted,message_count)
SELECT syn_id('s',i,0),r,'{}','{}','complete',false,messages FROM syn_sessions CROSS JOIN LATERAL generate_series(1,CASE kind WHEN 'B' THEN 2 ELSE 1 END) r WHERE kind IN ('L','B');
INSERT INTO ch_jobs(id,session_id,revision,profile,state,run_id,completed_windows,total_windows)
SELECT syn_id('j',s.i,v),syn_id('s',s.i,0),v+1,repeat('1',64),
       CASE WHEN s.kind='N' THEN CASE WHEN s.i % 39 < 33 THEN 'Failed' ELSE 'Queued' END WHEN s.kind='B' AND v=1 THEN 'Queued' ELSE 'Complete' END,
       syn_id('r',s.i,v),CASE WHEN s.kind IN ('E','L') THEN s.windows ELSE 0 END,CASE WHEN s.kind IN ('E','L') THEN s.windows END
FROM syn_sessions s CROSS JOIN LATERAL generate_series(0,CASE s.kind WHEN 'B' THEN 1 ELSE s.chain-1 END) v;
INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id,lineage,lineage_version)
SELECT syn_id('g',s.i,v),syn_id('s',s.i,0),v+1,repeat('1',64),'ContextAwareProblemsLineage',s.windows,syn_id('r',s.i,v),syn_id('l',s.i,0),v
FROM syn_sessions s CROSS JOIN LATERAL generate_series(0,s.chain-1) v WHERE s.kind IN ('E','L','B');
-- Version v begins at window floor(v*windows/chain): its parent's last_window, which is what the chain's read takes.
INSERT INTO ch_generation_lineage(generation,parent,last_window,cut,pieces)
SELECT syn_id('g',s.i,v),CASE WHEN v>0 THEN syn_id('g',s.i,v-1) END,
       CASE WHEN v<s.chain-1 THEN ((v+1)*s.windows)/s.chain ELSE greatest(s.windows-1,0) END,
       jsonb_build_object('state',syn_text('c'||s.i||'.'||v,62)),s.windows
FROM syn_sessions s CROSS JOIN LATERAL generate_series(0,s.chain-1) v WHERE s.kind IN ('E','L','B');
COMMIT;
\endif
\if :is_messages
INSERT INTO ch_epoch_messages(epoch,position,message_id,value)
SELECT syn_id('e',s.i,0),p,'m'||p,jsonb_build_object('id','m'||p,'role','user','text',syn_text(s.i||'.'||p,53))
FROM syn_sessions s CROSS JOIN LATERAL generate_series(0,s.messages-1) p WHERE s.kind IN ('E','N') AND s.i % 4 = :shard;
INSERT INTO ch_messages(session_id,revision,position,message_id,value)
SELECT syn_id('s',s.i,0),1,p,'m'||p,jsonb_build_object('id','m'||p,'role','user','text',syn_text(s.i||'.'||p,53))
FROM syn_sessions s CROSS JOIN LATERAL generate_series(0,s.messages-1) p WHERE s.kind='L' AND s.i % 4 = :shard;
\endif
\if :is_snapshots
INSERT INTO ch_revisions(session_id,revision,snapshot)
SELECT syn_id('s',s.i,0),1,jsonb_build_object('digest',md5('d'||s.i)||md5('D'||s.i),'source',repeat('x',850),
  'messages',(SELECT jsonb_agg(m.value ORDER BY m.position) FROM ch_messages m WHERE m.session_id=syn_id('s',s.i,0) AND m.revision=1),
  'files',jsonb_build_array(jsonb_build_object('path','raw.jsonl','content',syn_text('f'||s.i,s.messages*53))))
FROM syn_sessions s WHERE s.kind='L' AND s.i % 4 = :shard;
\endif
\if :is_rest
-- A window's decision is in the run of the last version that begins at or before it (PublishedDecisions.scala:154-161).
INSERT INTO ch_index_checkpoints(job_id,run_id,stage,window_ordinal,part,input_hash,output_hash,value,content_hash)
SELECT syn_id('j',s.i,g.v),syn_id('r',s.i,g.v),t.stage,w,t.part,md5('i'||s.i||'.'||w||t.stage||t.part)||md5('I'||s.i||'.'||w),md5('o'||s.i||'.'||w||t.stage||t.part)||md5('O'||s.i||'.'||w),
       syn_text('a'||s.i||'.'||w||t.stage||t.part,t.blocks),CASE WHEN t.stage='Annotation' THEN md5('k'||s.i||'.'||w)||md5('K'||s.i||'.'||w) END
FROM syn_sessions s CROSS JOIN LATERAL generate_series(0,s.windows-1) w
     CROSS JOIN LATERAL (SELECT least(s.chain-1,((w+1)*s.chain+s.windows-1)/s.windows-1) AS v) g
     CROSS JOIN (VALUES ('Annotation',0,39),('Embedding',0,16),('Embedding',1,16),('Embedding',2,16),('Embedding',3,16)) t(stage,part,blocks)
WHERE s.kind IN ('E','L');
\endif
