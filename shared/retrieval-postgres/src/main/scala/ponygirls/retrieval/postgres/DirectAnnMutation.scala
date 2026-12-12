package ponygirls.retrieval.postgres

import java.sql.Connection
import ponygirls.retrieval.{RetrievalChecks,RetrievalProfile}

/** Physical work only. `ns` and `source` are stored keys, not raw handles. The caller has proved the
  * layout and locked its source, preference and job rows.
  * Replacement belongs inside publication's savepoint, before the final lease check and pointer switch. */
private[postgres] object DirectAnnMutation {
  import Jdbc.*
  import ManifestAnn.{Entries,EntryId}

  final case class Fresh(job: String,binding: RetrievalProfile,generation: String,count: Int)

  private[postgres] def accepted(ns: String,p: Fresh): RetrievalPlan = RetrievalPlan("""SELECT namespace,ordinal AS ref_key,
    ?::text AS profile,?::text AS space,embedding FROM pony_retrieval_accepted
    WHERE namespace=? AND job_id=? AND ordinal>=0 AND ordinal<?""",List(p.binding.id,p.binding.space.id,ns,p.job,p.count))

  private[postgres] def affected(ns: String,source: String,purge: Boolean): RetrievalPlan =
    if(purge) RetrievalPlan("ch.namespace=? AND (ch.source_id=? OR ch.generation IN (SELECT id FROM pony_retrieval_generations WHERE namespace=? AND source_id=?))",List(ns,source,ns,source))
    else RetrievalPlan("ch.namespace=? AND ch.source_id=?",List(ns,source))

  // One work relation per caller transaction, including purgeAll. Its rows never leave PostgreSQL. Drain it
  // after each change, not at the start of the next one: an unrelated removal cannot sweep an older orphan.
  private val detached="pg_temp.pony_retrieval_ann_detached"
  private[postgres] def detach(c: Connection,where: RetrievalPlan): Int = {
    exec(c,s"CREATE TEMP TABLE IF NOT EXISTS $detached(namespace text NOT NULL,$EntryId bigint NOT NULL) ON COMMIT DROP")
    exec(c,s"""WITH gone AS (DELETE FROM pony_retrieval_chunks ch WHERE ${where.sql} RETURNING namespace,$EntryId)
      INSERT INTO $detached SELECT DISTINCT namespace,$EntryId FROM gone""",where.args*)
  }
  private[postgres] def sweep(c: Connection): Unit = {
    val dead=DirectAnnContracts.deletable(RetrievalPlan(s"SELECT namespace,$EntryId FROM $detached",Nil))
    exec(c,s"DELETE FROM $Entries e USING (${dead.sql}) d WHERE e.namespace=d.namespace AND e.id=d.$EntryId")
    exec(c,s"DELETE FROM $detached")
    ()
  }
  private[postgres] def insert(c: Connection,ns: String,source: String,p: Fresh,stored: RetrievalPlan): Unit = {
    val links=DirectAnnContracts.verified(stored)
    val count=exec(c,s"""INSERT INTO pony_retrieval_chunks(namespace,generation,source_id,id,chunk_id,ordinal,body,provenance,${LexicalColumns.columns},embedding,profile,$EntryId)
      SELECT h.namespace,?,h.source_id,h.source_id||':'||h.chunk_id,h.chunk_id,h.ordinal,h.body,h.provenance,${LexicalColumns.qualified("h")},a.embedding,?,v.$EntryId
      FROM pony_retrieval_head_chunks h JOIN pony_retrieval_accepted a ON a.namespace=h.namespace AND a.ordinal=h.ordinal AND a.job_id=?
      JOIN (${links.sql}) v ON v.namespace=h.namespace AND v.ref_key=h.ordinal WHERE h.namespace=? AND h.source_id=?""",
      (List[Value](p.generation,p.binding.id,p.job)++links.args++List(ns,source))*)
    if(count!=p.count) throw new IllegalStateException("incomplete byte-verified Direct publication")
  }

  // Use the logical key, not the current id: a last-reference purge can delete the row while a publisher
  // waits. UPSERT then creates its successor. Never overwrite an existing embedding, even on a collision.
  private def serialize(c: Connection,where: RetrievalPlan,stored: Option[RetrievalPlan]): Unit = {
    // A generation-arm purge can name a row also being removed by its physical source. Lock the actual
    // old chunks before deriving keys: an UPDATE lock skips a concurrently deleted row at read committed
    // (or refuses the stale snapshot). Otherwise an UPSERT from the old snapshot can resurrect its parent.
    // Finish this phase in a separate statement: no join plan can interleave the two lock orders. The
    // caller holds the source row; a legal publisher cannot add rows of the source or its generations.
    val n=one(c,s"""SELECT count(*) FROM (SELECT 1 FROM pony_retrieval_chunks ch WHERE ${where.sql}
      ORDER BY ch.namespace COLLATE "C",ch.id COLLATE "C" FOR UPDATE OF ch) held""",where.args*)(_.getLong(1)).get
    if(n==0 && stored.isEmpty) return
    val old=s"""SELECT e.namespace,e.profile,e.space,e.digest,e.embedding FROM $Entries e
      WHERE (e.namespace,e.id) IN (SELECT ch.namespace,ch.$EntryId FROM pony_retrieval_chunks ch WHERE ${where.sql})"""
    val more=stored.fold("")(p => s" UNION ALL SELECT namespace,profile,space,sha256(vector_send(embedding)),embedding FROM (${p.sql}) s")
    exec(c,s"""INSERT INTO $Entries AS held(namespace,profile,space,digest,embedding)
      SELECT namespace,profile,space,digest,embedding FROM (
        SELECT DISTINCT ON (namespace,profile,space,digest) * FROM ($old$more) affected
      ) keys ORDER BY namespace COLLATE "C",profile COLLATE "C",space COLLATE "C",digest
      ON CONFLICT(namespace,profile,space,digest) DO UPDATE SET space=held.space""",(where.args++stored.toList.flatMap(_.args))*)
    ()
  }

  def replace(c: Connection,ns: String,source: String,p: Fresh): Unit = {
    RetrievalChecks(!c.getAutoCommit,"config","retrieval requires caller transaction")
    val where=affected(ns,source,false); val stored=accepted(ns,p)
    serialize(c,where,Some(stored))
    DirectAnnContracts.intern(c,stored)
    val n=detach(c,where)
    insert(c,ns,source,p,stored)
    if(n!=0) sweep(c)
  }

  def erase(c: Connection,ns: String,source: String,purge: Boolean): Unit = {
    RetrievalChecks(!c.getAutoCommit,"config","retrieval requires caller transaction")
    val where=affected(ns,source,purge)
    serialize(c,where,None)
    if(detach(c,where)!=0) sweep(c)
  }
}
