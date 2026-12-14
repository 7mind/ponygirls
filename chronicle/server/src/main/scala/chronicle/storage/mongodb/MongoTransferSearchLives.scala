package chronicle.storage.mongodb

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.util.UUID
import ponygirls.mongodb.{ReadUnit, WriteUnit}
import ponygirls.retrieval.{Incarnation, ManifestCollection, RetrievalError}
import ponygirls.retrieval.mongodb.{MongoManifestImportEvidence as Evidence, MongoManifestNamespaceBinding, MongoRetrieval}
import ponygirls.retrieval.mongodb.MongoManifestReverse.ByteBudget

/** The search-index lives of purged or reopened sessions, carried into a search namespace of the target.
  *
  * A life is the adapter's fence of one source in one namespace: an epoch and a liveness, which PostgreSQL's operations
  * move forward only (a purge detaches a live life to the next epoch, dead; a reopening makes it live again at the
  * same epoch) and never back. The target has no operation that sets an epoch, and the importer adds none: it
  * reaches `(epoch, live)` the only way an epoch is reached, by that many cycles of the adapter's own open and
  * detach, followed by one more open where the life is live. Every cycle is settled in the same writing unit: the
  * detach queues one item of work, and the one collection step that takes it finds the life's rows empty (nothing was
  * ever staged under it) and so reclaims no part. The unit proves it: the namespace's backlog is zero before the first
  * cycle, one after each detach and zero after each settling, each settling is the one `collectManifest` call that
  * progresses the checkpoint by one with no part reclaimed, and any other answer aborts the unit, so that nothing of
  * it is stored. The result is what a native history of the same operations, collected, leaves: the life's row and a
  * checkpoint that has advanced by one for each cycle. It is written by the promotion of the sealed expectation;
  * omissions, and installations in the pieces namespace, find the life established and neither open nor detach it.
  * One life is NOT written here: the heads life of a session whose head is installed stays initial until the
  * installation's own promotion, which requires the initial incarnation and opens the life itself
  * (`MongoTransferSearchHeads.promote`, `MongoHeadDualWrite.install`).
  *
  * A life above [[MaxEpoch]] is refused (`Limit`, kind and range) at the preflight, before anything is reserved. No
  * operator action can lower an epoch, so an archive that holds such a life cannot be transferred by this importer. */
private[mongodb] object MongoTransferSearchLives {
  import MongoTransferSearchHeadsRows.need

  /** The most cycles of one life that one writing unit carries. Each detach reserves the adapter's switch, seven
    * documents of a quarter of a megabyte (`HeaderBytes`) each, and the importer's unit is bounded by
    * [[Bounds.Production]]: the epochs 1 to 4 fit (4 × 1.75 MiB of the 8 MiB), the fifth does not. The adapter's own
    * ceiling would be higher (the 32 MiB of its unit); the importer's is the one that binds. Measured in
    * `MongoTransferSearchLivesTest`: the unit of the largest admitted life, and the refusal above it. */
  val MaxEpoch: Long = 4L

  // The adapter's `HeaderBytes` and `SwitchDocuments`, which this importer prices the same way for every switch.
  private val HeaderBytes = BlockBytes / 4L
  private val SwitchDocuments = 7L
  private val SwitchBytes = SwitchDocuments * HeaderBytes
  // A life row, the layout rule, a checkpoint or an erased work item: each is a few hundred bytes; priced at four KiB.
  private val SmallImage = 4096L

  /** Whether a sealed life is written at all: the initial life is not a row, and no row stands for it. */
  def written(life: Incarnation): Boolean = life != Incarnation.Initial

  /** The peak work of the unit that establishes `life`: one reserved switch for each detach, a life row for each open (and
    * the layout rule, once), and the erase of the work item and the checkpoint of each settling. */
  def cost(life: Incarnation, at: Key): MongoTransferKindSeam.Cost = {
    need(life.epoch >= 0L, at, Refusal.InvalidRecord)
    need(life.epoch <= MaxEpoch, at, Refusal.Limit)
    val purges = life.epoch
    val opens = purges + (if (life.live) 1L else 0L)
    val small = opens + 1L + 2L * purges
    val documents = SwitchDocuments * purges + small
    MongoTransferKindSeam.Cost(documents, documents, SwitchBytes * purges + SmallImage * small, SmallImage)
  }

  private def bound(unit: ReadUnit, index: MongoRetrieval): Boolean =
    try { MongoManifestNamespaceBinding.requireBound(unit, Vector(index)); true } catch {
      case e: RetrievalError if e.code == "config" => false
    }

  /** The life row as the shared evidence reader finds it, by exact key: none where the namespace has no rule yet or the
    * source has no row. A row equal to the initial life is a row like another. */
  def stored(unit: ReadUnit, index: MongoRetrieval, source: String): Option[Incarnation] =
    if (!bound(unit, index)) None
    else Evidence.reader.life(unit, index, source, Evidence.Bound(ByteBudget(Evidence.MaxBytes))) match {
      case Evidence.LifeState.Stored(life) => Some(life)
      case Evidence.LifeState.InitialByDefault => None
    }

  /** Establishes `life` for `session` in the namespace of `index`, in the caller's writing unit, which must be the unit of
    * the sealed expectation's promotion. The slot must be physically empty (no row, no head) and the namespace's queue
    * must be empty: neither an occupied slot nor foreign work is taken for a replay. */
  def establish(unit: WriteUnit, index: MongoRetrieval, session: UUID, life: Incarnation, at: Key): Unit = {
    need(written(life), at, Refusal.InvalidRecord)
    need(life.epoch <= MaxEpoch, at, Refusal.Limit)
    val id = session.toString
    val cycles = life.epoch.toInt
    MongoRetrieval.joint(unit, Vector(index), Map(index.namespace -> cycles)) { views =>
      val native = views.head
      need(native.incarnation(id) == Incarnation.Initial && native.manifestHead(id).isEmpty && stored(unit, index, id).isEmpty,
        at, Refusal.TargetChanged)
      need(native.collectionBacklog.items == 0L, at, Refusal.TargetChanged)
      var checkpoint = native.collectionCheckpoint
      (0 until cycles).foreach { n =>
        val before = n.toLong
        need(native.createIncarnation(id, Incarnation(before, false))(true) == Incarnation(before, true), at, Refusal.ManifestMismatch)
        native.purgeManifest(id, Incarnation(before, true))
        need(native.incarnation(id) == Incarnation(before + 1L, false) && native.manifestHead(id).isEmpty, at, Refusal.ManifestMismatch)
        need(native.collectionBacklog.items == 1L, at, Refusal.ManifestMismatch)
        val settled = native.collectManifest(checkpoint)
        checkpoint += 1L
        need(settled == ManifestCollection(checkpoint, true, 0), at, Refusal.ManifestMismatch)
        need(native.collectionBacklog.items == 0L && native.collectionCheckpoint == checkpoint, at, Refusal.ManifestMismatch)
      }
      if (life.live) need(native.createIncarnation(id, Incarnation(life.epoch, false))(true) == life, at, Refusal.ManifestMismatch)
      need(native.incarnation(id) == life && native.manifestHead(id).isEmpty && native.collectionBacklog.items == 0L,
        at, Refusal.ManifestMismatch)
      need(stored(unit, index, id).contains(life), at, Refusal.ManifestMismatch)
    }
  }
}
