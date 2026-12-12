package ponygirls.retrieval.postgres

import java.sql.{Connection,ResultSet}
import ponygirls.retrieval.{RetrievalChecks,RetrievalError,RetrievalProfile}

private[postgres] object DirectAnnScan {
  import Jdbc.*
  import ManifestAnn.EntryId
  import ManifestAnnIndex.State

  /** `broad` is the page's branch condition (including its lexical guard). NULL means exact or guarded off:
    * the catalog need not even be observed. Expose ann_gate.state with the page, including empty pages. */
  def gate(dimensions: Int,broad: String): RetrievalPlan = {
    val observation=ManifestAnnIndex.observation(dimensions)
    RetrievalPlan(s"ann_gate AS MATERIALIZED(SELECT CASE WHEN $broad THEN ${observation.sql} END AS state)",observation.args)
  }

  /** Execute the complete guarded page, not a catalog preflight. The caller projects ann_gate.state as
    * ann_state even when its page is empty. The settings and the walk use the very same connection. */
  def read[A](c: Connection,dimensions: Int,page: RetrievalPlan)(decode: ResultSet => A): List[A] = {
    RetrievalChecks(!c.getAutoCommit,"config","retrieval requires caller transaction")
    CandidateSql.configureStatements.foreach(exec(c,_))
    rows(c,page.sql,page.args*) { r =>
      Option(r.getString("ann_state")).map(State.valueOf).filterNot(_==State.Ready).foreach { state =>
        val remedy=if(state==State.Pending) "wait for older transactions to end"
          else if(state==State.Foreign) "resolve the conflicting definition before provisioning"
          else if(state==State.Invalid) "repair the invalid index" else "build the adapter's index"
        val error=RetrievalError("config",s"Direct ANN index ${ManifestAnnIndex.name(dimensions)} is $state; $remedy")
        error.initCause(ManifestAnnIndex.NotReady(state)); throw error
      }
      decode(r)
    }
  }

  /** `sources` supplies scope only (it can select from the page's scoped CTE); `allowed` tests the indexed
    * owners. The outer page supplies wanted(v) and ann_gate(state). Output is the existing ann_scan shape. */
  def leg(ns: String,binding: RetrievalProfile,wanted: VectorText,sources: RetrievalPlan,
    allowed: String => String,fetch: Long): RetrievalPlan = {
    val refs=RetrievalPlan(s"""SELECT ch.namespace,ch.$EntryId,ch.id,ch.source_id COLLATE "C" AS source_id,ch.ordinal
      FROM pony_retrieval_chunks ch WHERE ch.namespace=? AND ch.profile=? AND EXISTS (
        SELECT FROM (${sources.sql}) s JOIN pony_retrieval_generations g ON g.namespace=s.namespace
          AND g.source_id=s.id AND g.id=s.published
        WHERE s.namespace=ch.namespace AND s.id=ch.source_id AND g.id=ch.generation
          AND g.profile=ch.profile AND g.space=? AND ${allowed("g.owner_keys")})""",List[Value](ns,binding.id)++sources.args:+binding.space.id)
    val hits=DirectAnnContracts.orderedEntries(ns,binding,wanted,RetrievalPlan("SELECT namespace,ann_entry_id FROM admitted_refs",Nil),fetch)
    // All entries at the same half-distance see the same remaining quota. After taking each entry's
    // possible prefix, the final limit resolves competing prefixes by chunk keys, never by entry ID.
    // The reverse index does not order references by those keys. At the crossing distance, sorting can
    // consume the sum of ALL tied entries' admitted references (and inspect rejected refs for admission),
    // not just F or one entry's list. Only the existing statement deadline bounds this work.
    RetrievalPlan(s"""WITH admitted_refs AS NOT MATERIALIZED(${refs.sql}),hits AS MATERIALIZED(${hits.sql}),
      quotas AS (SELECT *,?::bigint-coalesce(sum(matches) OVER (ORDER BY distance
        GROUPS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING),0) AS remaining FROM hits),
      retained AS MATERIALIZED(SELECT q.namespace,chunk.* FROM quotas q CROSS JOIN LATERAL (
        SELECT r.id,r.source_id,r.ordinal FROM admitted_refs r WHERE r.namespace=q.namespace AND r.$EntryId=q.$EntryId
        ORDER BY r.source_id,r.ordinal LIMIT greatest(0,q.remaining)::bigint
      ) chunk WHERE q.remaining>0 ORDER BY q.distance,chunk.source_id,chunk.ordinal LIMIT ?)
      SELECT r.id,r.source_id,r.ordinal,ch.embedding <=> (SELECT v FROM wanted) AS distance
      FROM retained r JOIN pony_retrieval_chunks ch ON ch.namespace=r.namespace AND ch.id=r.id
      LIMIT CASE WHEN (SELECT state FROM ann_gate)='${State.Ready}' THEN NULL::bigint ELSE 0 END""",
      refs.args++hits.args++List(fetch,fetch))
  }
}
