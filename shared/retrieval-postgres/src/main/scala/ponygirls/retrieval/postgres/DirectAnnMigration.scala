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
    JOIN pg_catalog.pg_constraint h ON h.conrelid='pony_retrieval_head_chunks'::regclass AND h.contype='c'
      AND h.conname='pony_retrieval_head_chunks_check'
    WHERE ch.conrelid='pony_retrieval_chunks'::regclass AND ch.conname='pony_retrieval_chunks_check'
      AND ch.contype='c' AND ch.conenforced AND NOT ch.connoinherit
      AND pg_catalog.pg_get_expr(ch.conbin,ch.conrelid)=pg_catalog.pg_get_expr(h.conbin,h.conrelid)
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
  ), checked AS MATERIALIZED (
    SELECT p.namespace,p.id,p.space,p.policy,
      CASE WHEN p.doc->>0='embedding-space-v2' AND json_array_length(p.doc)=8 THEN (p.doc->>3)::int
           WHEN p.doc->>0='embedding-space-v1' AND json_array_length(p.doc)=9 THEN (p.doc->>4)::int END AS dims
    FROM bindings p WHERE p.space=encode(sha256(convert_to(p.descriptor,'UTF8')),'hex')
  ) SELECT FROM pony_retrieval_chunks ch WHERE NOT EXISTS (
    SELECT FROM pony_retrieval_generations g JOIN pony_retrieval_sources s ON s.namespace=g.namespace AND s.id=g.source_id
    JOIN checked p ON p.namespace=g.namespace AND p.id=g.profile AND p.space=g.space AND p.policy=g.policy
    WHERE g.namespace=ch.namespace AND g.id=ch.generation AND g.source_id=ch.source_id AND g.profile=ch.profile
      AND p.dims=vector_dims(ch.embedding))) THEN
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
