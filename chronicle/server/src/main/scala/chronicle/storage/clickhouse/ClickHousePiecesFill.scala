package chronicle.storage.clickhouse

import chronicle.{Check, ChronicleIndexing, DomainError, IndexProfileCatalog, PiecesFill, PiecesPreparation, PiecesSwitch, PublicationPieces, SearchUnits, StorageFailure, StorageFailureClass}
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
    writing(Checkpoint, finishing = false, (journal, _) => journal)(work)
  }

  def finish[A](work: PiecesFill.Scope => A): A = {
    rollback.remove()
    val receiptAttempt = new java.util.concurrent.atomic.AtomicReference[RefusedFinish]
    // What `work` itself threw: the engine calls it once, before any block of the unit exists, and commits nothing of a
    // unit whose work threw (ClickHouseFailure.scala:9; Units.scala:1354, the Commit only at :1361). Only this same instance
    // proves that; an error that a layer wrapped, or one raised after the callback returned, does not.
    val escaped = new java.util.concurrent.atomic.AtomicReference[Throwable]
    try writing(Finish, finishing = true, (journal, publication) => new Journal {
      def history(key: Key): Vector[Attempt] = journal.history(key)
      def latest(key: Key): Option[Attempt] = journal.latest(key)
      def openCount(key: Key): Int = journal.openCount(key)
      def replacement(key: Key, fill: Boolean, version: String, life: Incarnation): Option[Attempt] =
        journal.replacement(key, fill, version, life)
      override def beforeNewFill(key: Key): Unit = journal.beforeNewFill(key)
      def record(attempt: Attempt, replaced: Option[Attempt]): Unit = journal.record(attempt, replaced)
      def switched(attempt: Attempt, receipt: Receipt): Unit = {
        receiptAttempt.set(RefusedFinish(attempt, receipt, publication))
        journal.switched(attempt, receipt)
      }
    })(scope => try work(scope) catch { case error: Throwable => escaped.set(error); throw error }) catch {
      case error if provenUnavailable(error) || (error eq escaped.get()) =>
        Option(receiptAttempt.get()).foreach(rollback.set)
        throw error
    }
  }

  private def writing[A](name: String, finishing: Boolean, journal: (Journal, Option[PiecesFill.Publication]) => Journal)
      (work: PiecesFill.Scope => A): A = storage.unit(name) { raw =>
    units.writeJoinedOn(raw) { (view, index) =>
      val publication = if (finishing) readableLayout(live(view)) else live(view)
      ClickHousePublicationPieces.read(view, storage) { reader =>
        // Every checkpoint and receipt names its changes in this writer's block. The engine's follows_head
        // check guards the authority just read, including for a receipt that changes no index rows.
        val checked = if (finishing) finishReader(reader) else reader
        val scope = PiecesPreparation.Scope(checked, index, profile, catalog, journal(ClickHousePiecesJournal.write(view), publication),
          () => publication.exists(p => p.current && p.target.nonEmpty && p.indexing.enabled && PiecesPreparation.matchesSpace(catalog, profile, p.profile)))
        work(PiecesFill.Scope(scope, publication))
      }
    }
  }

  // The neutral switch calls recheck after comparing authority and before the first index mutation. On this writer's own
  // snapshot it reads the WHOLE target through the native reader, once for each plan: the Fill plan that preparation
  // read, and the Published plan that the published reader will use once the pin has landed. A fact either reader
  // rejects (an interval, a duplicate id, a vector, a claim) is the reader's own refusal, and `readableLayout` makes it
  // Stale. There is no window: a target that one read cannot take (more than the reader's page of slots, or its byte and
  // row guards) is refused whole by the reader's typed `read-budget`, with no pin, no receipt and the seal kept.
  private def finishReader(reader: PublicationPieces): PublicationPieces = new PublicationPieces {
    import PublicationPieces.*
    export reader.{facts, pieces, plan, tags, vectorForm}
    override def fillSegments(plan: Plan, after: Option[Long], limit: Int): Option[Vector[FillSegment]] = reader.fillSegments(plan, after, limit)

    def recheck(expected: Plan): Unit = readableLayout {
      val current = reader.plan(expected.target)
      if (current != expected) stale()
      val published = expected.target match {
        case PublicationPieces.Target.Fill(source, generation) => reader.plan(PublicationPieces.Target.Published(source, generation))
        case _ => stale()
      }
      // Flat storage has no intervals (the reader answers None): this fill installs native lineages only.
      if (reader.fillSegments(current, None, 1).isEmpty) stale()
      Vector(current, published).foreach(plan => reader.pieces(plan, 0, plan.count.max(1), Selection.Whole))
      var next = Option.empty[String]
      var more = true
      while (more) {
        next = reader.tags(current, next, PiecesPreparation.WorkingRows).next
        more = next.nonEmpty
      }
    }
  }

  // Only bad evidence is stale. Native read-budget, engine deadline and transport failures retain their types.
  private def readableLayout[A](read: => A): A = try read catch {
    case _: PublicationPieces.NotDense => PublicationPieces.stale()
    case error: DomainError if error.code == "projection" || error.code == "internal" => PublicationPieces.stale()
    case StorageFailure(StorageFailureClass.Fault, Some("stored-row"), _) => PublicationPieces.stale()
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
      // A pointer that names another generation is no outcome of this fill: the lane returns what it read, and the neutral
      // caller, which needs the pointer to name the candidate to answer anything, rethrows the original error.
      if (!conclusive && witness.pointer.contains(key.candidate)) throw new Unsettled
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
