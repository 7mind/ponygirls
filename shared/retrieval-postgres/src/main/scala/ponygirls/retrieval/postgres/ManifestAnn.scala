package ponygirls.retrieval.postgres

import java.sql.{Connection,SQLException}
import ponygirls.retrieval.{RetrievalChecks,RetrievalError,UnavailableReason,Vectors => CoreVectors}
import ponygirls.storage.{StorageFailure,StorageFailureClass}

/** SQL names and the transaction gate for the Manifest ANN copy. `ns` is the encoded namespace.
  *
  * The writer and reader units will supply these interfaces:
  * {{{
  * ManifestAnnIntern.ensureEntries(c: Connection, ns: String, profile: String, space: String, vectors: Vector[Jdbc.VectorText]): Unit
  * ManifestAnnScan.entryScan(ns: String, base: RetrievalPlan, request: RankRequest, binding: RetrievalProfile, wanted: Jdbc.VectorText, L: Int): RetrievalPlan
  * }}}
  */
private[postgres] object ManifestAnn {
  val Entries = "pony_retrieval_mf_ann_entries"
  val EntryPrimaryKey = "pony_retrieval_mf_ann_entries_pkey"
  val EntryKey = "pony_retrieval_mf_ann_key"
  val EntryId = "ann_entry_id"
  val Refs = "pony_retrieval_mf_ann_refs"
  // The queue already has a text discriminator and text item; an ANN check's item is the entry ID in decimal.
  val CheckKind = "ann-check"
  def indexName(dimensions: Int): String = s"pony_retrieval_mf_ann_hnsw_${CoreVectors.dimensions(dimensions)}"

  private val GateClass = 71393728
  // The same transaction-local marker as the source collector gate in ManifestWrite.
  private val CollectionUnitSetting = "pony_retrieval.collecting"
  private val SharedGate = """SELECT CASE WHEN current_setting(?,true)='on' THEN pg_try_advisory_xact_lock_shared(k,h)
    ELSE EXISTS (SELECT 1 FROM pg_advisory_xact_lock_shared(k,h)) END
    FROM (SELECT ?::integer AS k,hashtext(?) AS h) keys"""

  /** A shared writer waits under the connection's lock/statement deadlines; a mixed collecting unit only tries. */
  def writerGate(c: Connection,ns: String): Unit = {
    RetrievalChecks(!c.getAutoCommit,"config","retrieval requires caller transaction")
    try {
      if(!Jdbc.one(c,SharedGate,CollectionUnitSetting,GateClass,ns)(_.getBoolean(1)).get)
        throw StorageFailure(StorageFailureClass.ConflictWithWriter,None)
    } catch {
      case e: SQLException if Set("40001","40P01","55P03")(e.getSQLState) =>
        throw StorageFailure(StorageFailureClass.ConflictWithWriter,Some(e))
      case e: SQLException if e.getSQLState=="25P03" => throw StorageFailure(StorageFailureClass.UnitTooLong,Some(e))
      case e: SQLException if e.getSQLState=="57014" && e.getMessage.contains("statement timeout") =>
        throw RetrievalError.unavailable(UnavailableReason.DeadlineExceeded)
    }
  }

  /** The collector must check for references in a later statement, after it has the exclusive gate. */
  def trySweepGate(c: Connection,ns: String): Boolean = {
    RetrievalChecks(!c.getAutoCommit,"config","retrieval requires caller transaction")
    Jdbc.one(c,"SELECT pg_try_advisory_xact_lock(?,hashtext(?))",GateClass,ns)(_.getBoolean(1)).get
  }
}
