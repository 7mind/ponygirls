package ponygirls.retrieval.postgres

import java.sql.{Connection,SQLException}
import ponygirls.retrieval.{RetrievalChecks,RetrievalError}

/** Dormant until the link-writing publisher and both physical reference collectors are installed together. */
private[postgres] object DirectAnnMigration {
  import ManifestAnn.{Entries,EntryId}

  private val stored=RetrievalPlan("""SELECT ch.namespace,ch.id AS ref_key,ch.profile,g.space,ch.embedding
    FROM pony_retrieval_chunks ch JOIN pony_retrieval_generations g ON g.namespace=ch.namespace AND g.id=ch.generation""",Nil)

  // Scalar lookups follow the two unique keys in order. With analyzed generations but no entry
  // statistics yet, the flattened join can otherwise hash every generation × entry in one binding.
  // Materialize only the narrow witnesses; the UPDATE still changes only byte-matched physical keys.
  private[postgres] val linkUpdate=s"""WITH links AS MATERIALIZED (
    SELECT ch.namespace,ch.id,(SELECT (
      SELECT e.id FROM $Entries e WHERE e.namespace=ch.namespace AND e.profile=ch.profile AND e.space=g.space
        AND e.digest=sha256(vector_send(ch.embedding)) AND vector_send(e.embedding)=vector_send(ch.embedding)
    ) FROM pony_retrieval_generations g WHERE g.namespace=ch.namespace AND g.id=ch.generation) AS $EntryId
    FROM pony_retrieval_chunks ch
  ) UPDATE pony_retrieval_chunks ch SET $EntryId=v.$EntryId FROM links v
    WHERE ch.namespace=v.namespace AND ch.id=v.id AND v.$EntryId IS NOT NULL"""

  // JSON strings in the JVM encoder escape ISO control characters, including DELETE and C1; PostgreSQL's
  // to_json leaves those last two ranges literal. Each remaining codepoint has PostgreSQL's JSON escaping.
  // Use ordinality so astral characters stay in place as one UTF-8 codepoint, not two UTF-16 units.
  private[postgres] val policyDigestSql="""encode(sha256(convert_to('["retrieval-profile-v1","'||p.space||'","'||
    (SELECT coalesce(string_agg(CASE WHEN ascii(ch) BETWEEN 127 AND 159 THEN chr(92)||'u'||lpad(to_hex(ascii(ch)),4,'0')
      ELSE substring(to_json(ch)::text FROM 2 FOR length(to_json(ch)::text)-2) END,'' ORDER BY ord),'')
      FROM string_to_table(convert_from(p.policy,'UTF8'),NULL) WITH ORDINALITY AS chars(ch,ord))||'"]','UTF8')),'hex')"""

  // PG text cannot hold NUL. For JSON decoding only, shield escaped backslashes first (so a
  // literal backslash followed by u0000 is not a NUL); encode SOH as SOH/SOH and NUL as SOH/STX.
  // The resulting strings are reversible and never used as identities themselves.
  private val descriptorDocSql="""replace(replace(replace(p.descriptor,repeat(chr(92),2),chr(92)||'u005c'),
    chr(92)||'u0001',repeat(chr(92)||'u0001',2)),chr(92)||'u0000',chr(92)||'u0001'||chr(92)||'u0002')::json"""

  // Circe's compact UTF-8 string print, one decoded codepoint per token except the two protected
  // pairs above. No locale-dependent character classes or PostgreSQL JSON pretty-printing.
  private val descriptorStringSql="""(SELECT '"'||coalesce(string_agg(CASE ch COLLATE "C"
    WHEN chr(1)||chr(2) THEN chr(92)||'u0000' WHEN chr(1)||chr(1) THEN chr(92)||'u0001'
    WHEN '"' THEN chr(92)||'"' WHEN chr(92) THEN repeat(chr(92),2)
    WHEN chr(8) THEN chr(92)||'b' WHEN chr(9) THEN chr(92)||'t' WHEN chr(10) THEN chr(92)||'n'
    WHEN chr(12) THEN chr(92)||'f' WHEN chr(13) THEN chr(92)||'r'
    ELSE CASE WHEN ascii(ch)<32 OR ascii(ch) BETWEEN 127 AND 159 THEN chr(92)||'u'||lpad(to_hex(ascii(ch)),4,'0')
      ELSE ch END END,'' ORDER BY seq),'')||'"' FROM (SELECT token[1] AS ch,seq FROM
      regexp_matches((elem #>> '{}') COLLATE "C",chr(1)||'['||chr(1)||chr(2)||']|[^'||chr(1)||']','g')
      WITH ORDINALITY chars(token,seq)) decoded)"""

  // Fingerprints of pg_get_expr(conbin,conrelid,false) for the actual lexical-v6.sql chunks CHECK
  // on the pinned server, with quote_all_identifiers off and on. These recognize the predicate;
  // neither a sibling table nor a reconstructed SQL string supplies the definition we reinstall.
  private val lexicalPredicate="47dd047b88f6c0222cf64192cb5fc6ee977272e6fd560b22b583c486e5df2e3f"
  private val quotedLexicalPredicate="f092d9ba8b13db8f4ff93ae91a4fa5121de1c8a4d2c9113f5e2203ff93e740cc"

  // The graph name records its historical dimension even if no live registry row uses it. Look
  // in the locked table's schema, not the search path; a reserved name on anything else is a collision.
  private val retireGraphs=s"""DO $$$$ DECLARE
    chunks oid := 'pony_retrieval_chunks'::regclass;
    prefix constant text := 'pony_retrieval_hnsw_d';
    previous_path text := pg_catalog.current_setting('search_path');
    vector_schema name;
    vector_extension oid;
    offered record;
    candidate record;
    suffix text;
    dim integer;
  BEGIN
    SELECT e.oid,n.nspname INTO STRICT vector_extension,vector_schema FROM pg_catalog.pg_extension e
      JOIN pg_catalog.pg_namespace n ON n.oid=e.extnamespace WHERE e.extname='vector';
    FOR offered IN
      SELECT idx.oid,idx.relname,idx.relnamespace,n.nspname
      FROM pg_catalog.pg_class t
      JOIN pg_catalog.pg_namespace n ON n.oid=t.relnamespace
      JOIN pg_catalog.pg_class idx ON idx.relnamespace=t.relnamespace
      LEFT JOIN pg_catalog.pg_index i ON i.indexrelid=idx.oid
      LEFT JOIN pg_catalog.pg_am am ON am.oid=idx.relam
      WHERE t.oid=chunks AND (starts_with(idx.relname::text,prefix) OR (i.indrelid=chunks AND am.amname='hnsw'))
      ORDER BY idx.relname
    LOOP
      suffix := substring(offered.relname::text FROM length(prefix)+1);
      IF NOT starts_with(offered.relname::text,prefix) OR suffix COLLATE "C" !~ '^[1-9][0-9]{0,3}$$' THEN
        RAISE EXCEPTION 'unrecognized Direct chunk graph name' USING ERRCODE='PGD01';
      END IF;
      dim := suffix::integer;
      IF NOT EXISTS (SELECT FROM pg_catalog.pg_class idx JOIN pg_catalog.pg_index i ON i.indexrelid=idx.oid
        JOIN pg_catalog.pg_class t ON t.oid=i.indrelid
        WHERE idx.oid=offered.oid AND idx.relnamespace=offered.relnamespace AND idx.relname=offered.relname
          AND idx.relkind='i' AND i.indrelid=chunks AND idx.relowner=t.relowner) THEN
        RAISE EXCEPTION 'unrecognized Direct chunk graph identity' USING ERRCODE='PGD01';
      END IF;
      -- COMMENT acquires ShareUpdateExclusive on the index itself, conflicting with index renames
      -- and option changes. Preserve its comment, and authenticate by OID after taking that lock.
      BEGIN
        EXECUTE pg_catalog.format('COMMENT ON INDEX %I.%I IS %L',offered.nspname,offered.relname,
          pg_catalog.obj_description(offered.oid,'pg_class'));
      EXCEPTION WHEN undefined_object OR undefined_table OR wrong_object_type OR insufficient_privilege THEN
        RAISE EXCEPTION 'Direct chunk graph identity changed during retirement' USING ERRCODE='PGD01';
      END;
      SELECT idx.relkind,idx.reloptions,idx.relowner=t.relowner AS same_owner,
        i.*,am.oid AS method,am.amname,oc.opcname,a.attnum AS embedding_col INTO candidate
      FROM pg_catalog.pg_class idx JOIN pg_catalog.pg_index i ON i.indexrelid=idx.oid
      JOIN pg_catalog.pg_class t ON t.oid=i.indrelid
      JOIN pg_catalog.pg_am am ON am.oid=idx.relam
      JOIN pg_catalog.pg_opclass oc ON oc.oid=i.indclass[0]
      JOIN pg_catalog.pg_attribute a ON a.attrelid=t.oid AND a.attname='embedding' AND NOT a.attisdropped
      WHERE idx.oid=offered.oid AND idx.relnamespace=offered.relnamespace AND idx.relname=offered.relname;
      IF NOT FOUND THEN
        RAISE EXCEPTION 'Direct chunk graph identity changed during retirement' USING ERRCODE='PGD01';
      END IF;
      IF (dim<=${ponygirls.retrieval.Vectors.maxDimensions} AND candidate.relkind='i' AND candidate.indrelid=chunks
        AND candidate.same_owner AND candidate.reloptions IS NULL AND candidate.amname='hnsw'
        AND candidate.indnkeyatts=1 AND candidate.indnatts=1 AND candidate.indkey[0]=0
        AND candidate.indoption[0]=0 AND candidate.indcollation[0]=0 AND NOT candidate.indisunique
        AND NOT candidate.indisexclusion AND NOT candidate.indisprimary AND NOT candidate.indisreplident
        AND candidate.opcname='halfvec_cosine_ops'
      ) IS NOT TRUE THEN
        RAISE EXCEPTION 'unrecognized Direct chunk graph identity' USING ERRCODE='PGD01';
      END IF;
      -- Deparse without search-path shadows. The dependency check is independent of the printed names.
      PERFORM pg_catalog.set_config('search_path',pg_catalog.format('pg_catalog, %I, pg_temp',vector_schema),true);
      IF (pg_catalog.pg_get_expr(candidate.indexprs,chunks,true)=pg_catalog.format('%I(%I)::%I(%s)','l2_normalize','embedding','halfvec',dim)
        AND pg_catalog.pg_get_expr(candidate.indpred,chunks,true)=pg_catalog.format('%I(%I) = %s','vector_dims','embedding',dim)
        AND EXISTS (SELECT FROM pg_catalog.pg_depend d WHERE d.classid='pg_catalog.pg_am'::regclass
          AND d.objid=candidate.method AND d.deptype='e' AND d.refclassid='pg_catalog.pg_extension'::regclass
          AND d.refobjid=vector_extension)
        AND EXISTS (SELECT FROM pg_catalog.pg_depend d WHERE d.classid='pg_catalog.pg_opclass'::regclass
          AND d.objid=candidate.indclass[0] AND d.deptype='e' AND d.refclassid='pg_catalog.pg_extension'::regclass
          AND d.refobjid=vector_extension)
        AND NOT EXISTS (SELECT FROM pg_catalog.pg_depend d WHERE d.classid='pg_catalog.pg_class'::regclass
          AND d.objid=offered.oid AND NOT (
            (d.refclassid='pg_catalog.pg_class'::regclass AND d.refobjid=chunks
              AND d.refobjsubid IN (0,candidate.embedding_col)) OR EXISTS (SELECT FROM pg_catalog.pg_depend member
              WHERE member.classid=d.refclassid AND member.objid=d.refobjid AND member.deptype='e'
                AND member.refclassid='pg_catalog.pg_extension'::regclass AND member.refobjid=vector_extension)))
      ) IS NOT TRUE THEN
        RAISE EXCEPTION 'unrecognized Direct chunk graph definition' USING ERRCODE='PGD01';
      END IF;
      PERFORM pg_catalog.set_config('search_path',previous_path,true);
      -- Concurrent builds and reindexes hold ShareUpdateExclusive on chunks across phases. Acquiring
      -- AccessExclusive before this fresh catalog scan proves that even an invalid match has no builder.
      BEGIN
        EXECUTE pg_catalog.format('DROP INDEX %I.%I',offered.nspname,offered.relname);
      EXCEPTION WHEN undefined_object THEN
        RAISE EXCEPTION 'Direct chunk graph name changed during retirement' USING ERRCODE='PGD01';
      END;
      IF EXISTS (SELECT FROM pg_catalog.pg_class WHERE oid=offered.oid) THEN
        RAISE EXCEPTION 'Direct chunk graph name changed during retirement' USING ERRCODE='PGD01';
      END IF;
    END LOOP;
  END $$$$"""

  // Registry identifiers hash the stored compact UTF-8 JSON, not a PostgreSQL jsonb re-rendering. Check
  // the referenced descriptors once per binding, including the retired descriptor's extra identity field.
  val step: (Int,String) = 13 -> s"""
DO $$$$ BEGIN
  IF current_setting('transaction_isolation') <> 'read committed' THEN
    RAISE EXCEPTION 'Direct entry conversion requires read committed' USING ERRCODE='25001';
  END IF;
END $$$$;
LOCK TABLE pony_retrieval_chunks IN ACCESS EXCLUSIVE MODE;
$retireGraphs;
DO $$$$ BEGIN
  IF NOT EXISTS (SELECT FROM pg_catalog.pg_constraint ch
    WHERE ch.conrelid='pony_retrieval_chunks'::regclass AND ch.conname='pony_retrieval_chunks_check'
      AND ch.contype='c' AND ch.conenforced AND NOT ch.connoinherit
      AND pg_catalog.sha256(pg_catalog.convert_to(pg_catalog.pg_get_expr(ch.conbin,ch.conrelid,false),'UTF8'))
        IN (pg_catalog.decode('$lexicalPredicate','hex'),pg_catalog.decode('$quotedLexicalPredicate','hex'))
      AND NOT EXISTS (SELECT FROM pg_catalog.pg_depend d WHERE d.classid='pg_catalog.pg_constraint'::regclass
        AND d.objid=ch.oid AND (d.refclassid<>'pg_catalog.pg_class'::regclass OR d.refobjid<>ch.conrelid))
      AND NOT EXISTS (SELECT FROM pg_catalog.pg_constraint x WHERE x.conrelid=ch.conrelid AND x.contype='c' AND x.oid<>ch.oid)) THEN
    RAISE EXCEPTION 'unrecognized Direct lexical constraint' USING ERRCODE='PGD01';
  END IF;
END $$$$;
DO $$$$ BEGIN
  IF EXISTS (SELECT FROM pony_retrieval_profiles p
    WHERE (p.namespace,p.id) IN (SELECT ch.namespace,ch.profile FROM pony_retrieval_chunks ch)
      AND p.id IS DISTINCT FROM $policyDigestSql) THEN
    RAISE EXCEPTION 'stored Direct policy does not hash to its binding' USING ERRCODE='PGD01';
  END IF;
EXCEPTION WHEN character_not_in_repertoire THEN
  RAISE EXCEPTION 'invalid stored Direct policy encoding' USING ERRCODE='PGD01';
END $$$$;
ALTER TABLE pony_retrieval_chunks ADD COLUMN $EntryId bigint;
DO $$$$ BEGIN
  IF EXISTS (WITH bindings AS MATERIALIZED (
    SELECT p.*,$descriptorDocSql AS doc FROM pony_retrieval_profiles p
    WHERE (p.namespace,p.id) IN (SELECT ch.namespace,ch.profile FROM pony_retrieval_chunks ch)
  ), layouts AS (
    SELECT b.*,CASE WHEN json_typeof(doc)='array' THEN CASE
      WHEN json_array_length(doc)=8 AND (doc->>0) COLLATE "C"='embedding-space-v2' THEN 1
      WHEN json_array_length(doc)=9 AND (doc->>0) COLLATE "C"='embedding-space-v1' AND json_typeof(doc->1)='string'
        AND (doc->>1) COLLATE "C" ~ '^[0-9a-f]{64}$$' THEN 2 END END AS model_pos
    FROM bindings b
  ), typed AS MATERIALIZED (
    SELECT p.*,
      CASE WHEN json_typeof(doc->(model_pos+2))='number' THEN (doc->>(model_pos+2))::numeric END AS dims
    FROM layouts p WHERE model_pos IS NOT NULL AND json_typeof(doc->model_pos)='string' AND length(doc->>model_pos)>0
      AND json_typeof(doc->(model_pos+1))='string' AND length(doc->>(model_pos+1))>0
      AND json_typeof(doc->(model_pos+3))='boolean'
      AND json_typeof(doc->(model_pos+4))='string' AND json_typeof(doc->(model_pos+5))='string'
      AND (doc->>(model_pos+6)) COLLATE "C"='cosine'
  ), rebuilt AS MATERIALIZED (
    SELECT p.*,(SELECT '['||string_agg(CASE json_typeof(elem)
      WHEN 'string' THEN $descriptorStringSql WHEN 'number' THEN trunc(p.dims)::text
      WHEN 'boolean' THEN (elem::text)::boolean::text END,',' ORDER BY pos)||']'
      FROM json_array_elements(p.doc) WITH ORDINALITY a(elem,pos)) AS canonical
    FROM typed p WHERE p.dims BETWEEN 1 AND ${ponygirls.retrieval.Vectors.maxDimensions} AND trunc(p.dims)=p.dims
  ), checked AS MATERIALIZED (
    SELECT namespace,id,space,policy,dims FROM rebuilt WHERE convert_to(descriptor,'UTF8')=convert_to(canonical,'UTF8')
      AND space COLLATE "C"=encode(sha256(convert_to(canonical,'UTF8')),'hex')
  ) SELECT FROM pony_retrieval_chunks ch WHERE NOT EXISTS (
    SELECT FROM pony_retrieval_generations g JOIN pony_retrieval_sources s ON s.namespace=g.namespace AND s.id=g.source_id
    JOIN checked p ON p.namespace=g.namespace AND p.id=g.profile AND p.space=g.space AND p.policy=g.policy
    WHERE g.namespace=ch.namespace AND g.id=ch.generation AND g.source_id=ch.source_id AND g.profile=ch.profile
      AND p.dims=vector_dims(ch.embedding))) THEN
    RAISE EXCEPTION 'Direct physical chunk does not match stored generation and profile' USING ERRCODE='23514';
  END IF;
EXCEPTION WHEN invalid_text_representation OR numeric_value_out_of_range OR untranslatable_character OR character_not_in_repertoire THEN
  RAISE EXCEPTION 'invalid stored Direct descriptor encoding or width' USING ERRCODE='23514';
END $$$$;
${DirectAnnContracts.insertion(stored).sql};
DO $$$$ DECLARE
  held record;
  outstanding boolean := EXISTS (SELECT FROM pony_retrieval_chunks WHERE lex_build IS NULL);
BEGIN
  IF outstanding THEN
    SELECT conname,pg_catalog.pg_get_constraintdef(oid) AS definition,convalidated INTO STRICT held
    FROM pg_catalog.pg_constraint WHERE conrelid='pony_retrieval_chunks'::regclass AND contype='c';
    IF held.convalidated THEN RAISE EXCEPTION 'unexpected validated lexical state' USING ERRCODE='PGD01'; END IF;
    EXECUTE format('ALTER TABLE pony_retrieval_chunks DROP CONSTRAINT %I',held.conname);
  END IF;
  $linkUpdate;
  IF outstanding THEN
    EXECUTE format('ALTER TABLE pony_retrieval_chunks ADD CONSTRAINT %I %s',held.conname,held.definition);
    IF NOT EXISTS (SELECT FROM pg_catalog.pg_constraint WHERE conrelid='pony_retrieval_chunks'::regclass
        AND conname=held.conname AND convalidated=held.convalidated AND pg_catalog.pg_get_constraintdef(oid)=held.definition) THEN
      RAISE EXCEPTION 'lexical constraint not restored' USING ERRCODE='PGD01';
    END IF;
  END IF;
END $$$$;
DO $$$$ BEGIN
  -- Each predecessor key admits at most one witness. Join by those keys before testing the binding
  -- and wire bytes; no witness or an unknown comparison must be rejected as well as a mismatch.
  IF EXISTS (
    SELECT FROM pony_retrieval_chunks ch
    LEFT JOIN pony_retrieval_generations g ON g.namespace=ch.namespace AND g.id=ch.generation
    LEFT JOIN $Entries e ON e.namespace=g.namespace AND e.id=ch.$EntryId
    WHERE (g.source_id=ch.source_id AND g.profile=ch.profile AND e.profile=g.profile AND e.space=g.space
      AND e.digest=sha256(vector_send(ch.embedding)) AND vector_send(e.embedding)=vector_send(ch.embedding)) IS NOT TRUE
  ) THEN
    RAISE EXCEPTION 'Direct physical chunk lacks a byte-verified entry' USING ERRCODE='23514';
  END IF;
END $$$$;
ALTER TABLE pony_retrieval_chunks ALTER COLUMN $EntryId SET NOT NULL;
ALTER TABLE pony_retrieval_chunks ADD FOREIGN KEY (namespace,$EntryId) REFERENCES $Entries(namespace,id) ON DELETE RESTRICT;
CREATE INDEX pony_retrieval_direct_ann_refs ON pony_retrieval_chunks(namespace,$EntryId);
${DirectAnnMutation.FenceDdl}
"""

  def apply(c: Connection): Unit = {
    RetrievalChecks(!c.getAutoCommit,"config","retrieval requires caller transaction")
    try Schema.migrate(c,Schema.migrations.takeWhile(_._1<step._1) :+ step)
    catch { case e: SQLException if e.getSQLState=="PGD01" => throw RetrievalError("config","incompatible Direct schema or registry policy") }
  }
}
