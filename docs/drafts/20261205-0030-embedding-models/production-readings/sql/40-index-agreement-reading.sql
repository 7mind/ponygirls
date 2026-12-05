-- One read-only reading of the unscoped first pass of Chronicle's semantic search (owner's answer Q440).
-- GENERATED from the server's code by a throwaway test (PostgresSearch.statement and pageStatement at local main);
-- do not edit the statements. psql variables that the caller sets with \set before this text:
--   embq_vector  the query's vector as text, 768 numbers in brackets
--   embq_space   the id of the deployment's embedding space
-- Output: one line of names, one line of numbers. Needs psql 16 or newer (\bind).
\pset tuples_only on
SELECT length(set_config('embq.vector', $1, false)) \bind :embq_vector \g /dev/null
SELECT length(set_config('embq.space', $1, false)) \bind :embq_space \g /dev/null
DO $q440$
DECLARE
  v_text text := current_setting('embq.vector');
  v_space text := current_setting('embq.space');
  v_reader text;
  v_ef integer[] := ARRAY[200, 400, 1000];
  v_page text := $stmt$WITH ann AS MATERIALIZED(SELECT ch.id,ch.generation,ch.session_id,ch.revision,ch.ordinal,NULL::tsvector AS document,ch.embedding FROM ch_search_chunks ch WHERE vector_dims(ch.embedding)=768 AND EXISTS(SELECT compatible.embedding_space FROM ch_index_profiles compatible WHERE compatible.profile=ch.profile AND compatible.policy IN('ContextAwareProblemsV1') AND compatible.embedding_space=$1 OFFSET 0) AND (SELECT true FROM ch_sources s CROSS JOIN LATERAL(SELECT own.metadata FROM ch_revision_info own WHERE s.published=ch.generation AND own.session_id=s.id AND own.revision=ch.revision UNION ALL SELECT held.metadata FROM ch_generations p JOIN ch_revision_info held ON held.session_id=s.id AND held.revision=p.revision WHERE p.id=s.published AND s.published<>ch.generation AND (s.published=ch.generation OR (SELECT true FROM ch_lineage_segments held_m WHERE held_m.lineage=p.lineage AND held_m.origin=ch.generation AND held_m.since<=p.lineage_version AND (held_m.until IS NULL OR held_m.until>p.lineage_version) AND held_m.kind='piece' AND ch.ordinal>=held_m.lo AND ch.ordinal<held_m.hi LIMIT 1))) r WHERE s.id=ch.session_id AND (EXISTS(SELECT 1 FROM ch_users ou WHERE ou.id=s.owner AND ou.enabled) AND EXISTS(SELECT 1 FROM ch_users ru WHERE ru.id=$2 AND ru.enabled) AND (s.owner=$3 OR EXISTS(SELECT 1 FROM ch_members a JOIN ch_members b ON a.group_id=b.group_id WHERE a.user_id=$4 AND b.user_id=s.owner)) AND NOT s.tombstone) AND (cardinality((ARRAY[encode(sha256(convert_to((s.owner),'UTF8')),'hex')]))>0 AND NOT EXISTS(
      SELECT 1 FROM unnest((ARRAY[encode(sha256(convert_to((s.owner),'UTF8')),'hex')])) AS indexing_owner(owner_key)
      LEFT JOIN ponygirls_indexing_preferences AS indexing_pref ON indexing_pref.service='chronicle' AND indexing_pref.owner_key=indexing_owner.owner_key
      WHERE indexing_owner.owner_key IS NULL OR NOT COALESCE(indexing_pref.admin_override,indexing_pref.user_choice,true))) OFFSET 0) ORDER BY l2_normalize(ch.embedding)::halfvec(768) <=> l2_normalize($5::vector)::halfvec(768) LIMIT 1000),candidates AS(SELECT * FROM ann),ranked AS(SELECT *,CASE WHEN document @@ websearch_to_tsquery('english',$6) THEN ts_rank_cd(document,websearch_to_tsquery('english',$7)) ELSE 0 END AS lex,embedding <=> $8::vector AS distance FROM candidates),ranked2 AS(SELECT *,row_number() OVER(ORDER BY lex DESC,session_id,ordinal,id) AS lr,row_number() OVER(ORDER BY distance,session_id,ordinal,id) AS vr FROM ranked),scored AS(SELECT *,1.0-distance AS score FROM ranked2),sessions AS(SELECT DISTINCT ON(session_id) * FROM scored ORDER BY session_id,score DESC,session_id,ordinal,id),result_sessions AS MATERIALIZED(SELECT id,session_id,score FROM sessions) SELECT counted.total,(SELECT count(*) FROM ann) AS ann_rows,page.id,page.generation,page.session_id,page.revision,page.score FROM (SELECT count(*) AS total FROM result_sessions) counted LEFT JOIN LATERAL(SELECT hit.id,hs.published AS generation,hit.session_id,hp.revision,hit.score FROM (SELECT * FROM result_sessions ORDER BY score DESC,session_id LIMIT $9 OFFSET $10) hit JOIN ch_sources hs ON hs.id=hit.session_id JOIN ch_generations hp ON hp.id=hs.published) page ON true ORDER BY page.score DESC,page.session_id$stmt$;
  v_leg text := $stmt$SELECT array_agg(leg.id) FROM (SELECT ch.id,ch.generation,ch.session_id,ch.revision,ch.ordinal,NULL::tsvector AS document,ch.embedding FROM ch_search_chunks ch WHERE vector_dims(ch.embedding)=768 AND EXISTS(SELECT compatible.embedding_space FROM ch_index_profiles compatible WHERE compatible.profile=ch.profile AND compatible.policy IN('ContextAwareProblemsV1') AND compatible.embedding_space=$1 OFFSET 0) AND (SELECT true FROM ch_sources s CROSS JOIN LATERAL(SELECT own.metadata FROM ch_revision_info own WHERE s.published=ch.generation AND own.session_id=s.id AND own.revision=ch.revision UNION ALL SELECT held.metadata FROM ch_generations p JOIN ch_revision_info held ON held.session_id=s.id AND held.revision=p.revision WHERE p.id=s.published AND s.published<>ch.generation AND (s.published=ch.generation OR (SELECT true FROM ch_lineage_segments held_m WHERE held_m.lineage=p.lineage AND held_m.origin=ch.generation AND held_m.since<=p.lineage_version AND (held_m.until IS NULL OR held_m.until>p.lineage_version) AND held_m.kind='piece' AND ch.ordinal>=held_m.lo AND ch.ordinal<held_m.hi LIMIT 1))) r WHERE s.id=ch.session_id AND (EXISTS(SELECT 1 FROM ch_users ou WHERE ou.id=s.owner AND ou.enabled) AND EXISTS(SELECT 1 FROM ch_users ru WHERE ru.id=$2 AND ru.enabled) AND (s.owner=$3 OR EXISTS(SELECT 1 FROM ch_members a JOIN ch_members b ON a.group_id=b.group_id WHERE a.user_id=$4 AND b.user_id=s.owner)) AND NOT s.tombstone) AND (cardinality((ARRAY[encode(sha256(convert_to((s.owner),'UTF8')),'hex')]))>0 AND NOT EXISTS(
      SELECT 1 FROM unnest((ARRAY[encode(sha256(convert_to((s.owner),'UTF8')),'hex')])) AS indexing_owner(owner_key)
      LEFT JOIN ponygirls_indexing_preferences AS indexing_pref ON indexing_pref.service='chronicle' AND indexing_pref.owner_key=indexing_owner.owner_key
      WHERE indexing_owner.owner_key IS NULL OR NOT COALESCE(indexing_pref.admin_override,indexing_pref.user_choice,true))) OFFSET 0) ORDER BY l2_normalize(ch.embedding)::halfvec(768) <=> l2_normalize($5::vector)::halfvec(768) LIMIT 1000) leg$stmt$;
  v_sessions uuid[];
  v_pieces uuid[];
  v_all_sessions jsonb := '[]';
  v_all_pieces jsonb := '[]';
  v_row record;
  v_started timestamptz;
  v_leg_rows bigint;
  v_total bigint;
  v_ms bigint;
  v_numbers text[];
  v_per_setting text := '';
  v_pairs text := '';
  a uuid[]; b uuid[]; pa uuid[]; pb uuid[];
BEGIN
  -- The vector is checked before it is cast: a failing cast would put its text into the error.
  IF v_text !~ '^\[[^\[\]]*\]$' THEN
    RAISE EXCEPTION 'embq.vector is not a list in brackets';
  END IF;
  v_numbers := string_to_array(btrim(v_text, '[]'), ',');
  IF cardinality(v_numbers) <> 768 OR EXISTS (SELECT 1 FROM unnest(v_numbers) one WHERE one !~ '^-?[0-9][0-9.]*([eE][+-]?[0-9]+)?$') THEN
    RAISE EXCEPTION 'embq.vector is not 768 numbers';
  END IF;
  IF vector_dims(v_text::vector) <> 768 THEN
    RAISE EXCEPTION 'embq.vector has another dimension than 768';
  END IF;
  IF v_space !~ '^[0-9a-f]{64}$' THEN
    RAISE EXCEPTION 'embq.space is not an embedding space id';
  END IF;
  -- The reader: the enabled owner with the most published sessions. Nothing of it is printed.
  SELECT s.owner INTO v_reader FROM ch_sources s JOIN ch_users u ON u.id = s.owner AND u.enabled
    WHERE s.published IS NOT NULL AND NOT s.tombstone GROUP BY s.owner ORDER BY count(*) DESC, s.owner LIMIT 1;
  IF v_reader IS NULL THEN
    RAISE EXCEPTION 'no enabled owner has a published session';
  END IF;
  FOR i IN 1..array_length(v_ef, 1) LOOP
    PERFORM set_config('hnsw.iterative_scan', 'strict_order', true);
    PERFORM set_config('hnsw.ef_search', v_ef[i]::text, true);
    PERFORM set_config('hnsw.max_scan_tuples', '200000', true);
    PERFORM set_config('hnsw.scan_mem_multiplier', '4', true);
    PERFORM set_config('hnsw.max_scan_tuples', '200000', true);
    v_sessions := '{}'; v_leg_rows := NULL; v_total := NULL;
    v_started := clock_timestamp();
    FOR v_row IN EXECUTE v_page USING v_space, v_reader, v_reader, v_reader, v_text, '"reading"', '"reading"', v_text, 10, 0 LOOP
      v_total := v_row.total; v_leg_rows := v_row.ann_rows;
      IF v_row.session_id IS NOT NULL THEN v_sessions := v_sessions || v_row.session_id; END IF;
    END LOOP;
    v_ms := round(extract(epoch FROM clock_timestamp() - v_started) * 1000);
    -- The leg's pieces: the page statement does not return them, so the leg's own select runs once more, same settings.
    EXECUTE v_leg INTO v_pieces USING v_space, v_reader, v_reader, v_reader, v_text;
    v_pieces := coalesce(v_pieces, '{}');
    v_per_setting := v_per_setting || E'\t' || coalesce(v_leg_rows::text, '') || E'\t' || cardinality(v_sessions) || E'\t' || coalesce(v_total::text, '')
      || E'\t' || cardinality(v_pieces) || E'\t' || v_ms;
    v_all_sessions := v_all_sessions || jsonb_build_array(to_jsonb(v_sessions));
    v_all_pieces := v_all_pieces || jsonb_build_array(to_jsonb(v_pieces));
  END LOOP;
  FOR v_row IN SELECT * FROM (VALUES (1, 2), (1, 3), (2, 3)) AS pair(x, y) LOOP
    SELECT array_agg(value::uuid ORDER BY ordinality) INTO a FROM jsonb_array_elements_text(v_all_sessions -> (v_row.x - 1)) WITH ORDINALITY;
    SELECT array_agg(value::uuid ORDER BY ordinality) INTO b FROM jsonb_array_elements_text(v_all_sessions -> (v_row.y - 1)) WITH ORDINALITY;
    SELECT array_agg(value::uuid) INTO pa FROM jsonb_array_elements_text(v_all_pieces -> (v_row.x - 1));
    SELECT array_agg(value::uuid) INTO pb FROM jsonb_array_elements_text(v_all_pieces -> (v_row.y - 1));
    a := coalesce(a, '{}'); b := coalesce(b, '{}'); pa := coalesce(pa, '{}'); pb := coalesce(pb, '{}');
    v_pairs := v_pairs || (SELECT count(*) FROM unnest(a) one WHERE one = ANY(b)) || E'\t'
      || CASE WHEN cardinality(a) > 0 AND cardinality(b) > 0 AND a[1] = b[1] THEN 1 ELSE 0 END || E'\t'
      || (SELECT count(*) FROM unnest(pa) one WHERE one = ANY(pb)) || E'\t';
  END LOOP;
  PERFORM set_config('embq.result', v_pairs || ltrim(v_per_setting, E'\t'), false);
END
$q440$;
SELECT E'sessions_200_400\tfirst_200_400\tpieces_200_400\tsessions_200_1000\tfirst_200_1000\tpieces_200_1000\tsessions_400_1000\tfirst_400_1000\tpieces_400_1000\tleg_rows_200\tanswer_200\ttotal_200\tleg_ids_200\tms_200\tleg_rows_400\tanswer_400\ttotal_400\tleg_ids_400\tms_400\tleg_rows_1000\tanswer_1000\ttotal_1000\tleg_ids_1000\tms_1000';
SELECT current_setting('embq.result');
