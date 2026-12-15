package chronicle.storage.mongodb

import chronicle.{Check, ChronicleIndexing, DomainError, IndexProfileCatalog, PiecesFill, PiecesPreparation, PiecesPreparationJournal, PiecesSwitch, SearchUnits}
import chronicle.api.Metadata
import java.util.UUID
import ponygirls.mongodb.ReadUnit

/** Dark maintenance entrance for a single published source. No claim, job or serving layout is acquired.
  *
  * A caller that classified the source under a deployment it witnessed (the two fill walks) comes through
  * `MongoPiecesFill.walked`, which judges every unit that decides by the walk's acquired check ([[MongoStrictCheck]]: that same
  * occurrence of the embedding ledger and the placement of its acquisition) on the actual snapshot or
  * writer of the unit: the entrance reads, each checkpoint, the finish and the observation of a lost
  * reply. The three-argument constructor is for a caller that witnessed nothing and states so by using it. */
private[mongodb] final class MongoPiecesFill private (storage: MongoStorage, catalog: IndexProfileCatalog, session: UUID,
    occurrence: MongoPiecesFill.Occurrence) extends PiecesFill.Lane {
  import MongoPiecesFill.*
  import MongoSearchUnits.Switches

  def this(storage: MongoStorage, catalog: IndexProfileCatalog, session: UUID) =
    this(storage, catalog, session, MongoPiecesFill.Occurrence.Unwitnessed)

  private val search = storage.searchUnits.getOrElse(throw new NotBuilt("published pieces fill", None))
  private val preparation = storage.joinedPublication.get._1
  private val profile = search.publicationProfile
  require(profile == SearchUnits.profile(catalog.preferred) && catalog.knownProfiles == storage.knownProfiles,
    "published pieces fill requires the dark assembly's executable catalog")

  def read[A](work: PiecesFill.Entrance => A): A = preparation.read { (unit, native, pieces) =>
    occurrence.confirm(unit)
    val journal = MongoPiecesJournal.read(native)
    work(PiecesFill.Entrance(live(unit), preparation.reader(unit), pieces, profile, catalog, journal.history, metadata(unit, _)))
  }

  def unit[A](work: PiecesFill.Scope => A): A = writing(Checkpoint, Switches.Facts)(work)
  def finish[A](work: PiecesFill.Scope => A): A = writing(Finish, Switches(1, 0))(work)

  private def writing[A](name: String, switches: Switches)(work: PiecesFill.Scope => A): A = storage.unit(name) { unit =>
    // Before any reservation or mutation of this unit. A refusal rolls the unit back whole and leaves every earlier unit.
    occurrence.confirm(unit)
    search.jointOn(unit, switches) { (scope, pieces, _) =>
      SearchNative.writing(unit, scope) { native =>
        val publication = live(unit)
        // Every mutation, including an omission receipt alone, takes MongoStore's common commit fence.
        // A writer that moves the pointer, target or consent after this snapshot thus makes this unit
        // lose whole. No product row is rewritten just to assert authority. The adapter reserves its
        // switch (including its local guard) and the journal charges its actual delta to this same unit.
        val borrowed = PiecesPreparation.Scope(preparation.reader(unit), pieces, profile, catalog,
          MongoPiecesJournal.write(native), () => publication.exists(p => p.current && p.target.nonEmpty &&
            p.indexing.enabled && PiecesPreparation.matchesSpace(catalog, profile, p.profile)))
        scope.mutate(work(PiecesFill.Scope(borrowed, publication)))
      }
    }
  }

  private def live(unit: ReadUnit): Option[PiecesFill.Publication] = MongoPublishedPiecesAuthority.read(storage, unit, session)

  // The revision's envelope and binding are immutable together. Later borrows recheck the binding,
  // not the source's ingest head, which may have moved on while this publication is still current.
  private def metadata(unit: ReadUnit, publication: PiecesFill.Publication): Metadata =
    Content.description(unit, session, publication.revision, None).map(_.request.metadata)
      .getOrElse(throw DomainError("internal", "missing published revision metadata"))

  def observe(key: PiecesPreparationJournal.Key, attempt: Int): PiecesFill.Observed = {
    require(key.session == session)
    // Enter the writer queue so the runtime first settles its previous writer session. Fence the observation
    // too: an earlier unresolved commit holding the common head must not look like a definite rollback.
    storage.writing { unit =>
      // A caller of an obsolete occurrence establishes nothing: the lost reply stays unknown to it, never a rollback.
      occurrence.confirm(unit)
      search.jointOn(unit, Switches.Facts) { (scope, pieces, _) =>
        SearchNative.writing(unit, scope) { native =>
          val publication = live(unit)
          val witness = PiecesSwitch.observation(key, attempt, MongoPiecesJournal.write(native), None, publication.map(_.generation), pieces)
          native.admit(1L, MongoAccountUnits.exclusion.entries.toLong)
          scope.mutate(MongoAccountUnits.touchExclusion(unit))
          PiecesFill.Observed(publication, profile, witness)
        }
      }
    }
  }
}

private[mongodb] object MongoPiecesFill {
  val Checkpoint = "piecesFillCheckpoint"
  val Finish = "piecesFillFinish"

  /** Whether the caller carries an occurrence of the embedding ledger that each deciding unit must still find. */
  sealed trait Occurrence { def confirm(unit: ReadUnit): Unit }
  object Occurrence {
    /** A caller that witnessed no deployment (a test, a direct maintenance call). Only the three-argument constructor. */
    case object Unwitnessed extends Occurrence { def confirm(unit: ReadUnit): Unit = () }
    /** The same strict confirmation a joined reader makes: the kept occurrence is the ledger's latest and carries the
      * installation receipt. It reads the actual unit it is given; it never refreshes the caller's resolution. */
    final class Witnessed(check: ReadUnit => Unit) extends Occurrence { def confirm(unit: ReadUnit): Unit = check(unit) }
  }

  /** The entrance of a walk: every deciding unit is judged by the walk's acquired check first, and a stale one is refused as that
    * check refuses it (`config` for an occurrence of the ledger that is not the kept one). */
  def walked(storage: MongoStorage, catalog: IndexProfileCatalog, session: UUID, check: MongoStrictCheck): MongoPiecesFill =
    new MongoPiecesFill(storage, catalog, session, new Occurrence.Witnessed(unit => { val _ = check(unit) }))
}

/** Read publication authority from the caller's snapshot, without entering the fill lane. */
private[mongodb] object MongoPublishedPiecesAuthority {
  def read(storage: StorageUnits, unit: ReadUnit, session: UUID): Option[PiecesFill.Publication] = for {
    source <- Sources.get(unit, session).filterNot(_.tombstone)
    pointer <- source.published
  } yield {
    val generation = Generations.get(unit, pointer.generation).getOrElse(throw DomainError("internal", "missing published generation"))
    val matches = pointer match {
      case PublishedGeneration.Lineage(_, _, lineage, version) => generation.lineageId.contains(lineage) && generation.version.contains(version)
      case _: PublishedGeneration.Flat => generation.flat
    }
    Check(matches && generation.source == session && generation.revision == pointer.revision && generation.published,
      "internal", "published generation disagrees with source pointer")
    val owner = source.owner
    val target = Users.get(unit, owner).filter(_.enabled).map { _ =>
      val current = Targets.get(unit, owner).getOrElse(throw DomainError("internal", "missing owner target profile"))
      Check(Registry.get(unit, current.profile).nonEmpty, "internal", "owner target profile is not registered")
      current
    }
    val indexing = storage.ownerIndexing(unit, owner, None)
    val binding = MongoPublicationPieces.binding(unit, session, pointer.revision)
    PiecesFill.Publication(owner, generation.id, pointer.revision, binding, generation.profile,
      generation.current && !generation.retired, target, ChronicleIndexing.Eligibility(indexing.allowed, indexing.epoch))
  }
}
