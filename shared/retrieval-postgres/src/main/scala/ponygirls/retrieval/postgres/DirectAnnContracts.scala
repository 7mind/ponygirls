package ponygirls.retrieval.postgres

import java.sql.Connection
import ponygirls.retrieval.RetrievalProfile

/** Shared relational operations; callers own layout proof, serialization and coverage. None makes an entry
  * visible. In particular `intern` and `verified` are separate statements: a conflicting inserter can
  * commit while the first statement waits without becoming visible in its snapshot. */
private[postgres] object DirectAnnContracts {
  import ManifestAnn.{Entries,EntryId}

  /** `stored`: (namespace,ref_key,profile,space,embedding), all nonnull. Namespace is encoded, ref_key is
    * any SQL type uniquely identifying the reference in that namespace (e.g. accepted ordinal in one job).
    * The inputs of both statements must describe the same stable physical rows. */
  private[postgres] def insertion(stored: RetrievalPlan): RetrievalPlan = RetrievalPlan(s"""INSERT INTO $Entries(namespace,profile,space,digest,embedding)
    SELECT namespace,profile,space,sha256(wire),embedding FROM (
      SELECT DISTINCT ON (namespace,profile,space,wire) namespace,profile,space,wire,embedding
      FROM (SELECT namespace,profile,space,vector_send(embedding) AS wire,embedding FROM (${stored.sql}) s) encoded
    ) distinct_vectors ORDER BY namespace COLLATE "C",profile COLLATE "C",space COLLATE "C",sha256(wire)
    ON CONFLICT(namespace,profile,space,digest) DO NOTHING""",stored.args)

  def intern(c: Connection,stored: RetrievalPlan): Unit = {
    val insert=insertion(stored)
    Jdbc.exec(c,insert.sql,insert.args*)
    ()
  }

  /** Output (namespace,ref_key,ann_entry_id bigint), at most one per input key. A missing row (including a
    * digest collision) must abort the caller's entire change; never switch a publication on a partial match. */
  def verified(stored: RetrievalPlan): RetrievalPlan = RetrievalPlan(s"""SELECT s.namespace,s.ref_key,e.id AS $EntryId
    FROM (${stored.sql}) s JOIN $Entries e ON e.namespace=s.namespace AND e.profile=s.profile AND e.space=s.space
      AND e.digest=sha256(vector_send(s.embedding)) AND vector_send(e.embedding)=vector_send(s.embedding)""",stored.args)

  /** `named`: affected (namespace,ann_entry_id bigint) pairs, possibly repeated. Output has the same columns,
    * one row per existing, now unreferenced entry. Physical references include invisible and retired data. */
  def deletable(named: RetrievalPlan): RetrievalPlan = RetrievalPlan(s"""SELECT e.namespace,e.id AS $EntryId FROM $Entries e
    WHERE (e.namespace,e.id) IN (SELECT n.namespace,n.$EntryId FROM (${named.sql}) n)
    AND NOT EXISTS (SELECT FROM pony_retrieval_chunks c WHERE c.namespace=e.namespace AND c.$EntryId=e.id)
    AND NOT EXISTS (SELECT FROM pony_retrieval_mf_pieces p WHERE p.namespace=e.namespace AND p.$EntryId=e.id)""",named.args)

  /** Only the broad, Ready branch in the read snapshot. Exact, explicit `among`, Direct rank and small scopes
    * have no readiness dependency. Adaptive keeps its bounded chunk count (legacy namespace, controlled
    * admission, or scoped choice within the page); a non-Ready broad branch is config, not the chunk graph.
    * `admittedRefs` has namespace and ann_entry_id once per qualifying logical chunk (not per membership path).
    * Both this count and the caller's expansion use that same admission, including consent of all indexed owners.
    * Output (namespace,ann_entry_id,distance,matches bigint), up to fetch references counted per entry. All ties
    * at the entry cut survive for the caller's GLOBAL encoded-source COLLATE "C", ordinal cut at the crossing
    * chunk distance. Entry ID is not a tiebreaker. Args: wanted, admittedRefs.args, fetch, ns, profile, space, fetch. */
  def orderedEntries(ns: String,binding: RetrievalProfile,wanted: Jdbc.VectorText,admittedRefs: RetrievalPlan,fetch: Long): RetrievalPlan = {
    val dims=binding.space.dimensions
    import ManifestAnnIndex.{expression,predicate}
    RetrievalPlan(s"""SELECT e.namespace,e.id AS $EntryId,
      ${expression(dims,"e.embedding")} <=> ${expression(dims,"?::vector")} AS distance,n.matches FROM $Entries e
      CROSS JOIN LATERAL (SELECT count(*) AS matches FROM (SELECT 1 FROM (${admittedRefs.sql}) r
        WHERE r.namespace=e.namespace AND r.$EntryId=e.id LIMIT ?) bounded) n
      WHERE e.namespace=? AND e.profile=? AND e.space=? AND ${predicate(dims,"e.embedding")} AND n.matches>0
      ORDER BY distance FETCH FIRST ? ROWS WITH TIES""",List(wanted)++admittedRefs.args++List(fetch,ns,binding.id,binding.space.id,fetch))
  }
}
