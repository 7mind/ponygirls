package ponygirls.retrieval.postgres

import java.sql.{Connection,SQLException}
import ponygirls.retrieval.{RetrievalChecks,RetrievalError}

/** Dormant until the link-writing publisher and both physical reference collectors are installed together. */
private[postgres] object DirectAnnMigration {
  import ManifestAnn.{Entries,EntryId}

  private val stored=RetrievalPlan("""SELECT ch.namespace,ch.id AS ref_key,ch.profile,g.space,ch.embedding
    FROM pony_retrieval_chunks ch JOIN pony_retrieval_generations g ON g.namespace=ch.namespace AND g.id=ch.generation""",Nil)

  // JSON strings in the JVM encoder escape ISO control characters, including DELETE and C1; PostgreSQL's
  // to_json leaves those last two ranges literal. Each remaining codepoint has PostgreSQL's JSON escaping.
  // Use ordinality so astral characters stay in place as one UTF-8 codepoint, not two UTF-16 units.
  private[postgres] val policyDigestSql="""encode(sha256(convert_to('["retrieval-profile-v1","'||p.space||'","'||
    (SELECT coalesce(string_agg(CASE WHEN ascii(ch) BETWEEN 127 AND 159 THEN chr(92)||'u'||lpad(to_hex(ascii(ch)),4,'0')
      ELSE substring(to_json(ch)::text FROM 2 FOR length(to_json(ch)::text)-2) END,'' ORDER BY ord),'')
      FROM string_to_table(convert_from(p.policy,'UTF8'),NULL) WITH ORDINALITY AS chars(ch,ord))||'"]','UTF8')),'hex')"""

  // Fingerprints of pg_get_expr(conbin,conrelid,false) for the actual lexical-v6.sql chunks CHECK
  // on the pinned server, with quote_all_identifiers off and on. These recognize the predicate;
  // neither a sibling table nor a reconstructed SQL string supplies the definition we reinstall.
  private val lexicalPredicate="47dd047b88f6c0222cf64192cb5fc6ee977272e6fd560b22b583c486e5df2e3f"
  private val quotedLexicalPredicate="f092d9ba8b13db8f4ff93ae91a4fa5121de1c8a4d2c9113f5e2203ff93e740cc"

  // Registry identifiers hash the stored compact UTF-8 JSON, not a PostgreSQL jsonb re-rendering. Check
  // the referenced descriptors once per binding, including the retired descriptor's extra identity field.
  val step: (Int,String) = 13 -> s"""
DO $$$$ BEGIN
  IF current_setting('transaction_isolation') <> 'read committed' THEN
    RAISE EXCEPTION 'Direct entry conversion requires read committed' USING ERRCODE='25001';
  END IF;
END $$$$;
LOCK TABLE pony_retrieval_chunks IN ACCESS EXCLUSIVE MODE;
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
    SELECT p.*,replace(p.descriptor,'\\u0000','\\u0001')::json AS doc FROM pony_retrieval_profiles p
    WHERE (p.namespace,p.id) IN (SELECT ch.namespace,ch.profile FROM pony_retrieval_chunks ch)
  ), layouts AS (
    SELECT b.*,CASE WHEN json_typeof(doc)='array' THEN CASE
      WHEN json_array_length(doc)=8 AND doc->>0='embedding-space-v2' THEN 1
      WHEN json_array_length(doc)=9 AND doc->>0='embedding-space-v1' AND json_typeof(doc->1)='string'
        AND (doc->>1) COLLATE "C" ~ '^[0-9a-f]{64}$$' THEN 2 END END AS model_pos
    FROM bindings b
  ), checked AS MATERIALIZED (
    SELECT p.namespace,p.id,p.space,p.policy,
      CASE WHEN json_typeof(doc->(model_pos+2))='number' THEN (doc->>(model_pos+2))::numeric END AS dims
    FROM layouts p WHERE p.space=encode(sha256(convert_to(p.descriptor,'UTF8')),'hex')
      AND json_typeof(doc->model_pos)='string' AND doc->>model_pos<>''
      AND json_typeof(doc->(model_pos+1))='string' AND doc->>(model_pos+1)<>''
      AND json_typeof(doc->(model_pos+3))='boolean'
      AND json_typeof(doc->(model_pos+4))='string' AND json_typeof(doc->(model_pos+5))='string'
      AND doc->>(model_pos+6)='cosine'
  ) SELECT FROM pony_retrieval_chunks ch WHERE NOT EXISTS (
    SELECT FROM pony_retrieval_generations g JOIN pony_retrieval_sources s ON s.namespace=g.namespace AND s.id=g.source_id
    JOIN checked p ON p.namespace=g.namespace AND p.id=g.profile AND p.space=g.space AND p.policy=g.policy
    WHERE g.namespace=ch.namespace AND g.id=ch.generation AND g.source_id=ch.source_id AND g.profile=ch.profile
      AND p.dims BETWEEN 1 AND ${ponygirls.retrieval.Vectors.maxDimensions} AND p.dims=vector_dims(ch.embedding))) THEN
    RAISE EXCEPTION 'Direct physical chunk does not match stored generation and profile' USING ERRCODE='23514';
  END IF;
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
  UPDATE pony_retrieval_chunks ch SET $EntryId=v.$EntryId FROM (${DirectAnnContracts.verified(stored).sql}) v
    WHERE ch.namespace=v.namespace AND ch.id=v.ref_key;
  IF outstanding THEN
    EXECUTE format('ALTER TABLE pony_retrieval_chunks ADD CONSTRAINT %I %s',held.conname,held.definition);
    IF NOT EXISTS (SELECT FROM pg_catalog.pg_constraint WHERE conrelid='pony_retrieval_chunks'::regclass
        AND conname=held.conname AND convalidated=held.convalidated AND pg_catalog.pg_get_constraintdef(oid)=held.definition) THEN
      RAISE EXCEPTION 'lexical constraint not restored' USING ERRCODE='PGD01';
    END IF;
  END IF;
END $$$$;
DO $$$$ BEGIN
  IF EXISTS (SELECT FROM pony_retrieval_chunks ch WHERE NOT EXISTS (
    SELECT FROM pony_retrieval_generations g JOIN $Entries e ON e.namespace=g.namespace AND e.profile=g.profile AND e.space=g.space
    WHERE g.namespace=ch.namespace AND g.id=ch.generation AND g.source_id=ch.source_id AND g.profile=ch.profile
      AND e.id=ch.$EntryId AND e.digest=sha256(vector_send(ch.embedding)) AND vector_send(e.embedding)=vector_send(ch.embedding))) THEN
    RAISE EXCEPTION 'Direct physical chunk lacks a byte-verified entry' USING ERRCODE='23514';
  END IF;
END $$$$;
ALTER TABLE pony_retrieval_chunks ALTER COLUMN $EntryId SET NOT NULL;
ALTER TABLE pony_retrieval_chunks ADD FOREIGN KEY (namespace,$EntryId) REFERENCES $Entries(namespace,id) ON DELETE RESTRICT;
CREATE INDEX pony_retrieval_direct_ann_refs ON pony_retrieval_chunks(namespace,$EntryId);
"""

  def apply(c: Connection): Unit = {
    RetrievalChecks(!c.getAutoCommit,"config","retrieval requires caller transaction")
    try Schema.migrate(c,Schema.migrations.takeWhile(_._1<step._1) :+ step)
    catch { case e: SQLException if e.getSQLState=="PGD01" => throw RetrievalError("config","incompatible Direct schema or registry policy") }
  }
}
