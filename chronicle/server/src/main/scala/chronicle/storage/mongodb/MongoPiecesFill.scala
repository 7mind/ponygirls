package chronicle.storage.mongodb

import chronicle.{Check, ChronicleIndexing, DomainError, IndexProfileCatalog, PiecesFill, PiecesPreparation, PiecesPreparationJournal, PiecesSwitch, SearchUnits}
import chronicle.api.Metadata
import java.util.UUID
import ponygirls.mongodb.ReadUnit

/** Dark maintenance entrance for a single published source. No claim, job or serving layout is acquired. */
private[mongodb] final class MongoPiecesFill(storage: MongoStorage, catalog: IndexProfileCatalog, session: UUID) extends PiecesFill.Lane {
  import MongoPiecesFill.*
  import MongoSearchUnits.Switches

  private val search = storage.searchUnits.getOrElse(throw new NotBuilt("published pieces fill", None))
  private val preparation = storage.joinedPublication.get._1
  private val profile = search.publicationProfile
  require(profile == SearchUnits.profile(catalog.preferred) && catalog.knownProfiles == storage.knownProfiles,
    "published pieces fill requires the dark assembly's executable catalog")

  def read[A](work: PiecesFill.Entrance => A): A = preparation.read { (unit, native, pieces) =>
    val journal = MongoPiecesJournal.read(native)
    work(PiecesFill.Entrance(live(unit), preparation.reader(unit), pieces, profile, catalog, journal.history, metadata(unit, _)))
  }

  def unit[A](work: PiecesFill.Scope => A): A = writing(Checkpoint, Switches.Facts)(work)
  def finish[A](work: PiecesFill.Scope => A): A = writing(Finish, Switches(1, 0))(work)

  private def writing[A](name: String, switches: Switches)(work: PiecesFill.Scope => A): A = storage.unit(name) { unit =>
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
