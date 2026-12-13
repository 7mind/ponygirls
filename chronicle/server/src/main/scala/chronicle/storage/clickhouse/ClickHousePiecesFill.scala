package chronicle.storage.clickhouse

import chronicle.{Check, ChronicleIndexing, GenerationRows, IndexProfileCatalog, PiecesFill, PiecesPreparation, PiecesSwitch, PublicationPieces, SearchUnits, StorageFailure, StorageFailureClass}
import chronicle.PiecesPreparationJournal.*
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseFailure, ReadView}
import ponygirls.retrieval.Incarnation

/** Dark maintenance entrance for one native published lineage; neither a claim nor the ingest head is authority. */
private[clickhouse] final class ClickHousePiecesFill(storage: ClickHouseStorage, units: ClickHouseSearchUnits,
    catalog: IndexProfileCatalog, session: UUID) extends PiecesFill.Lane {
  import ChronicleKinds.{Gen, Profile, Rev, Space, Src, Target, User}
  import ClickHousePiecesFill.*

  private val profile = units.publicationProfile
  require(profile == SearchUnits.profile(catalog.preferred) && catalog.knownProfiles == storage.knownProfiles,
    "published pieces fill requires the dark assembly's executable catalog")

  // finish's callback runs on the writer thread; the result and observe belong to the synchronous caller.
  // Only a proven refusal of this exact attempt grants the caller one unchanged observation.
  private val rollback = new ThreadLocal[RefusedFinish]

  def read[A](work: PiecesFill.Entrance => A): A = {
    rollback.remove()
    units.readSnapshot { (view, _, index, _) =>
      ClickHousePublicationPieces.read(view, storage) { reader =>
        val journal = ClickHousePiecesJournal.read(view)
        work(PiecesFill.Entrance(live(view), reader, index, profile, catalog, journal.history, publication => {
          val revision = Reads.revision(view, session, publication.revision)
          Check(publication.revisionBinding.contains(revision.binding), "internal", "published revision binding changed inside its snapshot")
          revision.request.metadata
        }))
      }
    }
  }

  def unit[A](work: PiecesFill.Scope => A): A = {
    rollback.remove()
    writing(Checkpoint, (_, journal, _) => journal)(work)
  }

  def finish[A](work: PiecesFill.Scope => A): A = {
    rollback.remove()
    val receiptAttempt = new java.util.concurrent.atomic.AtomicReference[RefusedFinish]
    try writing(Finish, (view, journal, publication) => new Journal {
      def history(key: Key): Vector[Attempt] = journal.history(key)
      def latest(key: Key): Option[Attempt] = journal.latest(key)
      def openCount(key: Key): Int = journal.openCount(key)
      def replacement(key: Key, fill: Boolean, version: String, life: Incarnation): Option[Attempt] =
        journal.replacement(key, fill, version, life)
      override def beforeNewFill(key: Key): Unit = journal.beforeNewFill(key)
      def record(attempt: Attempt, replaced: Option[Attempt]): Unit = journal.record(attempt, replaced)
      def switched(attempt: Attempt, receipt: Receipt): Unit = {
        // The index puts are still buffered. Recheck the native directory on this writer before either
        // the pin or the receipt can land: a late overlap need not change the generation descriptor.
        requireDense(view, publication.getOrElse(PublicationPieces.stale()))
        receiptAttempt.set(RefusedFinish(attempt, receipt, publication))
        journal.switched(attempt, receipt)
      }
    })(work) catch {
      case error if provenUnavailable(error) =>
        Option(receiptAttempt.get()).foreach(rollback.set)
        throw error
    }
  }

  private def writing[A](name: String, journal: (ReadView, Journal, Option[PiecesFill.Publication]) => Journal)
      (work: PiecesFill.Scope => A): A = storage.unit(name) { raw =>
    units.writeJoinedOn(raw) { (view, index) =>
      val publication = live(view)
      ClickHousePublicationPieces.read(view, storage) { reader =>
        // Every checkpoint and receipt names its changes in this writer's block. The engine's follows_head
        // check guards the authority just read, including for a receipt that changes no index rows.
        val scope = PiecesPreparation.Scope(reader, index, profile, catalog, journal(view, ClickHousePiecesJournal.write(view), publication),
          () => publication.exists(p => p.current && p.target.nonEmpty && p.indexing.enabled && PiecesPreparation.matchesSpace(catalog, profile, p.profile)))
        work(PiecesFill.Scope(scope, publication))
      }
    }
  }

  private def requireDense(view: ReadView, publication: PiecesFill.Publication): Unit = {
    import ClickHousePublicationPiecesRows.{Work, density, intervals, pastEnd}
    val generation = CohortRetirement.generation(view, session, publication.generation).getOrElse(Stored.broken(Gen))
    val count = generation.pieces.toLong
    val pageSize = PiecesPreparation.WorkingRows
    try {
      pastEnd(view, new Work, Generations.Held.version(publication.owner, generation, GenerationRows.Kind.Piece), generation.pieces)
      var end = 0L
      var after = Option.empty[Long]
      var more = true
      while (more) {
        val (page, lookahead) = intervals(view, new Work, generation, after, pageSize + 1).splitAt(pageSize)
        page.iterator.zipWithIndex.foreach { (interval, i) =>
          val segment = interval.fill
          density(segment.from == end)
          segment.until match {
            case Some(next) => density(next > end && next <= count); end = next
            case None => density(i == page.size - 1 && lookahead.isEmpty && end <= count); end = count
          }
        }
        // The next page seeks by exclusive upper bound. Inspect the lookahead before an equal upper bound
        // can fall behind that seek, hiding an overlap on the other side of a page boundary.
        more = lookahead.nonEmpty
        density(if (more) lookahead.head.fill.from == end else end == count)
        after = Some(end)
      }
    } catch { case _: PublicationPieces.NotDense => PublicationPieces.stale() }
  }

  private def live(view: ReadView): Option[PiecesFill.Publication] = for {
    source <- view.get(Src.name, Src.key(session)).map(SrcRow.value).filterNot(_.tombstone)
    pointer <- source.published
  } yield {
    val g = CohortRetirement.generation(view, session, pointer.generation).getOrElse(Stored.broken(Gen))
    Check(source.id == session && g.source == session && g.published && g.pointer == pointer && g.revision <= source.head,
      "internal", "published generation disagrees with source pointer")
    val owner = source.owner
    val standing = Reads.all(view, Vector(User.name -> User.key(owner), Target.name -> Target.key(owner), OwnerAccess.preference(owner))).rows
    val target = standing(0).map(UserRow.value).filter(_.enabled).map { user =>
      val (boundOwner, target) = standing(1).map(TargetRow.checked).getOrElse(Stored.broken(Target))
      Check(user.id == owner && boundOwner == owner, "internal", "published owner disagrees with owner target")
      registered(view, target.profile)
      target
    }
    val indexing = OwnerAccess.indexing(standing(2), storage.indexingPolicy)
    catalog.find(g.profile).foreach { executable =>
      val registeredProfile = registered(view, g.profile)
      val space = view.get(Space.name, Space.key(executable.embedding.id)).map(SpaceRow.checked).getOrElse(Stored.broken(Space))
      Check(registeredProfile.space == space.id && space == executable.embedding && registeredProfile.policy == executable.policy.toString &&
        registeredProfile.descriptor == executable.descriptor, "internal", "published profile disagrees with executable descriptor")
    }
    val revision = ClickHousePublicationPiecesRows.revision(view, new ClickHousePublicationPiecesRows.Work, session, pointer.revision)
      .getOrElse(Stored.broken(Rev))
    val current = g.current && g.version.exists(_ >= 0) && !CohortRetirement.retired(view, g)
    PiecesFill.Publication(owner, g.id, pointer.revision, Some(revision.binding), g.profile, current, target,
      ChronicleIndexing.Eligibility(indexing.allowed, indexing.epoch))
  }

  private def registered(view: ReadView, id: String): StoredProfile =
    view.get(Profile.name, Profile.key(id)).map(ProfileRow.checked).filter(_.profile == id).getOrElse(Stored.broken(Profile))

  def observe(key: Key, attempt: Int): PiecesFill.Observed = {
    require(key.session == session)
    val proof = Option(rollback.get())
    rollback.remove()
    units.readSnapshot { (view, _, index, _) =>
      val publication = live(view)
      val found = ClickHousePiecesJournal.read(view).history(key).find(_.number == attempt)
      val witness = PiecesSwitch.Observation(found, None, publication.map(_.generation), PiecesSwitch.point(index, session.toString))
      // A receipt still has to match the exact prepared tuple, pointer, head and life in the neutral protocol.
      // An unchanged read after OutcomeUnknown says nothing about whether a sent INSERT can still land.
      val conclusive = witness.pointer.contains(key.candidate) && found.exists { a =>
        a.binding.origin == Origin.PublishedFill && (a.receipt match {
          case Some(Receipt.Installed(pin)) => witness.index.head.exists(_.pin == pin) && a.binding.indexed.exists(_.incarnation == witness.index.life)
          case Some(Receipt.NotIndexed(None, life)) => witness.index == PiecesSwitch.IndexPoint(life, None)
          case None => proof.exists { refused =>
            refused.attempt == a && refused.publication == publication && (refused.receipt match {
              case Receipt.Installed(_) => a.binding.indexed.exists(i => witness.index == PiecesSwitch.IndexPoint(i.incarnation, i.expected))
              case Receipt.NotIndexed(None, life) => witness.index == PiecesSwitch.IndexPoint(life, None)
              case _ => false
            })
          }
          case _ => false
        })
      }
      if (!conclusive) throw new Unsettled
      PiecesFill.Observed(publication, profile, witness)
    }
  }
}

private[clickhouse] object ClickHousePiecesFill {
  val Checkpoint = "piecesFillCheckpoint"
  val Finish = "piecesFillFinish"

  private final case class RefusedFinish(attempt: Attempt, receipt: Receipt, publication: Option[PiecesFill.Publication])
  private final class Unsettled extends RuntimeException("published fill outcome is not settled")

  // The runtime's Unavailable has no pending control insert (ClickHouseFailure.scala:30–36 and
  // Units.scala:1772–1776,1801–1816). Do not
  // infer absence from the public class alone: other layers can also report Unavailable.
  private def provenUnavailable(error: Throwable): Boolean = error match {
    case StorageFailure(StorageFailureClass.Unavailable, _, ClickHouseFailure(ClickHouseFailure.Kind.Unavailable, _)) => true
    case _ => false
  }
}
