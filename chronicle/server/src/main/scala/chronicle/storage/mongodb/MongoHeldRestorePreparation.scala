package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID
import ponygirls.mongodb.WriteUnit
import ponygirls.retrieval.RetrievalUnit

/** Dark preparation, not a switch. proofWrite guards only ADH's checkpoint methods; actual restore
  * operations and their journal always run on the joined writer and share its commit. */
private[mongodb] final class MongoHeldRestorePreparation(storage: MongoStorage, catalog: IndexProfileCatalog,
    check: MongoStrictCheck) extends HeldRestoreWork.Lane {
  def this(storage: MongoStorage, catalog: IndexProfileCatalog, resolution: MongoSearchStartup.Resolved) =
    this(storage, catalog, MongoStrictCheck.direct(storage, catalog, resolution))

  private val proof = new MongoHeldPiecesProof(storage, catalog, check)
  def writer: HeldRestoreWriter = new HeldRestoreWriter(this)

  def unit[A](id: UUID, proofWrite: Boolean)(work: HeldRestoreWork.Scope => A): A = storage.unit(MongoHeldRestorePreparation.Prepare) { unit =>
    proof.search.jointOn(unit, MongoSearchUnits.Switches.Facts) { (scope, pieces, _) => joined(unit, id, pieces, scope, proofWrite)(work) }
  }

  /** The successor supplies its own joined transaction with a switch reservation. No nesting. */
  def joined[A](unit: WriteUnit, id: UUID, pieces: RetrievalUnit, scope: SearchUnitsViews.Scope, proofWrite: Boolean)
      (work: HeldRestoreWork.Scope => A): A = proof.joined(unit, id, pieces, Option.when(proofWrite)(unit), scope) { view =>
    SearchNative.writing(unit, scope) { native =>
      val restore = new MongoHeldRestoreJournal.Rows(unit, id, scope)
      val ordinaryHistory = MongoPiecesJournal.read(native)
      val hasSource = Sources.get(unit, id).exists(s => !s.tombstone && s.published.nonEmpty)
      val seek = new HeldRestoreWork.TagSeek {
        def locate(b: HeldPiecesProof.Binding, tag: String): String = {
          val locator = Wire.hash(tag)
          Check(read(b, locator).contains(tag), "stale-publication", "held tag moved")
          locator
        }
        def read(b: HeldPiecesProof.Binding, locator: String): Option[String] = view.subject() match {
          case HeldPiecesWork.Subject.Ready(current, _, _) if current == b =>
            Published.get(unit, id).flatMap(_.generated.find(t => Wire.hash(t) == locator))
          case _ => PublicationPieces.stale()
        }
      }
      work(new HeldRestoreWork.Scope {
        def hasSourceLock: Boolean = hasSource
        def tags: HeldRestoreWork.TagSeek = seek
        def index: RetrievalUnit = pieces
        def source: HeldPiecesWork.View = view
        def ordinary: PiecesPreparationJournal.Key => Vector[PiecesPreparationJournal.Attempt] = ordinaryHistory.history
        def journal: HeldRestoreJournal.Journal = restore
        def forgetEndedProof(r: HeldRestoreJournal.Row): Unit = scope.mutate {
          HeldRestoreWork.forgetEnded(r, view, restore) {
            new MongoHeldPiecesJournal.Rows(unit, id).erase(unit, view.checkpoint().get)
          }
        }
      })
    }
  }
}

private[mongodb] object MongoHeldRestorePreparation {
  val Prepare = "heldRestorePreparation"
}
