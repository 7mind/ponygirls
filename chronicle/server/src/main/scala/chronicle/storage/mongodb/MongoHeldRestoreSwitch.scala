package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID
import ponygirls.mongodb.ReadUnit
import ponygirls.retrieval.RetrievalReads

/** Dark installation of a sealed earlier-space publication. The install writer joins the runtime's unit once,
  * with one pieces switch and no heads switch, and the restore, its receipt and the journal commit together.
  * Nothing selects this lane. */
private[mongodb] final class MongoHeldRestoreSwitch(storage: MongoStorage, catalog: IndexProfileCatalog,
    check: MongoStrictCheck) extends HeldRestoreSwitch.Lane {
  import MongoHeldRestoreSwitch.*

  def this(storage: MongoStorage, catalog: IndexProfileCatalog, resolution: MongoSearchStartup.Resolved) =
    this(storage, catalog, MongoStrictCheck.direct(storage, catalog, resolution))

  val preparation: MongoHeldRestorePreparation = new MongoHeldRestorePreparation(storage, catalog, check)
  private val proof = new MongoHeldPiecesProof(storage, catalog, check)
  private val search = proof.search

  def write[A](id: UUID)(work: (HeldRestoreWork.Scope, Option[String]) => A): A = storage.unit(Install) { unit =>
    search.jointOn(unit, MongoSearchUnits.Switches(1, 0)) { (scope, pieces, _) =>
      preparation.joined(unit, id, pieces, scope, false)(s => work(s, Some(Install)))
    }
  }

  /** A replay reads one snapshot. A recovery, which names the writer it must exclude, observes through the
    * majority-committed writer fence instead (as the ordinary switch's recovery does): a commit that was still in
    * flight is settled or refused before the state is compared. */
  def read[A](id: UUID, ended: Option[String])(work: HeldRestoreSwitch.Read => A): A =
    if (ended.isEmpty) search.readForVerify { (unit, native, pieces, _) =>
      SearchUnitsViews.scoped(scope => viewed(unit, native, pieces, scope, id, work))
    } else storage.writing { unit =>
      search.jointOn(unit, MongoSearchUnits.Switches.Facts) { (scope, pieces, _) =>
        val answer = SearchNative.reading(unit)(native => viewed(unit, native, pieces, scope, id, work))
        unit.admit(1, MongoAccountUnits.exclusion.entries)
        MongoAccountUnits.touchExclusion(unit)
        answer
      }
    }

  private def viewed[A](unit: ReadUnit, native: SearchNative.Reading, pieces: RetrievalReads, scope: SearchUnitsViews.Scope,
      id: UUID, work: HeldRestoreSwitch.Read => A): A = proof.joined(unit, id, pieces, None, scope) { source =>
    val ordinary = MongoPiecesJournal.read(native)
    work(HeldRestoreSwitch.Read(pieces, source, MongoHeldRestoreJournal.read(unit, id), key => ordinary.history(key),
      binding => MongoHeldOmissionReconcile.publication(unit, binding.source.session).exists(_.binds(binding))))
  }
}

private[mongodb] object MongoHeldRestoreSwitch {
  val Install = "heldRestoreInstall"
}
