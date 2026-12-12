package ponygirls.retrieval.postgres

import java.sql.Connection
import ponygirls.retrieval.{RetrievalChecks,RetrievalProfile}

/** First lock of a Direct link-changing operation (publish/replace, remove, purge, or a purgeAll batch):
  * version-update the encoded namespace's fence BEFORE any chunk/entry decision, including marker checks
  * that inspect chunks. Then the existing marker FOR SHARE and source FOR UPDATE, publication's sorted
  * shared owner-preference advisory locks (if controlled) and running job FOR UPDATE. Removal supersedes
  * jobs; purge deletes accepts/jobs under the locked source. Only then change physical links. Fresh
  * publication stays inside its savepoint through the lease recheck and pointer/job switch.
  *
  * The fence lasts to transaction end, not callback return. READ COMMITTED waits and subsequent statements
  * see the winner; an obsolete repeatable-read snapshot conflicts (JDBC SQLSTATE 40001). A role's lock
  * deadline raises SQLException (55P03) before any link change. Roll back the failed unit; never retry
  * here. Prior caller locks can still form a deadlock (40P01). Each
  * Direct operation, including purgeAll, belongs to one namespace; a caller composing namespaces must
  * take their fences in ascending encoded namespace order. No fence is needed for a read-only replay.
  */
private[postgres] object DirectAnnMutation {
  import Jdbc.*
  import ManifestAnn.{Entries,EntryId}

  val FenceTable="pony_retrieval_direct_ann_fence"
  val FenceDdl=s"CREATE TABLE $FenceTable(namespace text PRIMARY KEY);"

  final case class Fresh(job: String,binding: RetrievalProfile,generation: String,count: Int)

  private def accepted(ns: String,p: Fresh): RetrievalPlan = RetrievalPlan("""SELECT namespace,ordinal AS ref_key,
    ?::text AS profile,?::text AS space,embedding FROM pony_retrieval_accepted
    WHERE namespace=? AND job_id=? AND ordinal>=0 AND ordinal<?""",List(p.binding.id,p.binding.space.id,ns,p.job,p.count))

  private def affected(ns: String,source: String,purge: Boolean): RetrievalPlan =
    if(purge) RetrievalPlan("ch.namespace=? AND (ch.source_id=? OR ch.generation IN (SELECT id FROM pony_retrieval_generations WHERE namespace=? AND source_id=?))",List(ns,source,ns,source))
    else RetrievalPlan("ch.namespace=? AND ch.source_id=?",List(ns,source))

  // One work relation per caller transaction, including purgeAll. Its rows never leave PostgreSQL. Drain it
  // after each change, not at the start of the next one: an unrelated removal cannot sweep an older orphan.
  private val detached="pg_temp.pony_retrieval_ann_detached"
  private def detach(c: Connection,where: RetrievalPlan): Int = {
    exec(c,s"CREATE TEMP TABLE IF NOT EXISTS $detached(namespace text NOT NULL,$EntryId bigint NOT NULL) ON COMMIT DROP")
    exec(c,s"""WITH gone AS (DELETE FROM pony_retrieval_chunks ch WHERE ${where.sql} RETURNING namespace,$EntryId)
      INSERT INTO $detached SELECT DISTINCT namespace,$EntryId FROM gone""",where.args*)
  }
  private def sweep(c: Connection): Unit = {
    val dead=DirectAnnContracts.deletable(RetrievalPlan(s"SELECT namespace,$EntryId FROM $detached",Nil))
    exec(c,s"DELETE FROM $Entries e USING (${dead.sql}) d WHERE e.namespace=d.namespace AND e.id=d.$EntryId")
    exec(c,s"DELETE FROM $detached")
    ()
  }
  private def insert(c: Connection,ns: String,source: String,p: Fresh,stored: RetrievalPlan): Unit = {
    val links=DirectAnnContracts.verified(stored)
    val count=exec(c,s"""INSERT INTO pony_retrieval_chunks(namespace,generation,source_id,id,chunk_id,ordinal,body,provenance,${LexicalColumns.columns},embedding,profile,$EntryId)
      SELECT h.namespace,?,h.source_id,h.source_id||':'||h.chunk_id,h.chunk_id,h.ordinal,h.body,h.provenance,${LexicalColumns.qualified("h")},a.embedding,?,v.$EntryId
      FROM pony_retrieval_head_chunks h JOIN pony_retrieval_accepted a ON a.namespace=h.namespace AND a.ordinal=h.ordinal AND a.job_id=?
      JOIN (${links.sql}) v ON v.namespace=h.namespace AND v.ref_key=h.ordinal WHERE h.namespace=? AND h.source_id=?""",
      (List[Value](p.generation,p.binding.id,p.job)++links.args++List(ns,source))*)
    if(count!=p.count) throw new IllegalStateException("incomplete byte-verified Direct publication")
  }

  /** `run` stays within this caller transaction; it must not commit or roll back the fence acquisition. */
  def fenced[A](c: Connection,ns: String)(run: Links => A): A = {
    RetrievalChecks(!c.getAutoCommit,"config","retrieval requires caller transaction")
    exec(c,s"INSERT INTO $FenceTable AS f(namespace) VALUES(?) ON CONFLICT(namespace) DO UPDATE SET namespace=f.namespace",ns)
    val links=new Links(c,ns)
    try run(links) finally links.close()
  }

  final class Links private[DirectAnnMutation](c: Connection,ns: String) {
    private var open=true
    private[DirectAnnMutation] def close(): Unit={ open=false }
    private def check(): Unit=if(!open) throw new IllegalStateException("closed Direct mutation scope")

    /** `source` is the encoded key locked by the caller. */
    def replace(source: String,p: Fresh): Unit = {
      check()
      val stored=accepted(ns,p); DirectAnnContracts.intern(c,stored)
      val n=detach(c,affected(ns,source,false))
      insert(c,ns,source,p,stored)
      if(n!=0) sweep(c)
    }
    def erase(source: String,purge: Boolean): Unit = {
      check()
      if(detach(c,affected(ns,source,purge))!=0) sweep(c)
    }
  }
}
