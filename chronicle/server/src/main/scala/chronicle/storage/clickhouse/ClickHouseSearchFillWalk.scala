package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.{ArchiveProjection, Check, DomainError, EmbeddingLedger, IndexProfileCatalog, PiecesFill, PiecesPurge, PiecesSwitch,
  SearchFill, SearchFillWalk, StorageFailure, StorageFailureClass, UploadValidation, Uploads}
import chronicle.api.UploadPhase
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import ponygirls.clickhouse.{ReadView, WriteView}
import ponygirls.retrieval.{AdoptedManifest, RetrievalError, RetrievalReads, RetrievalUnit}
import ponygirls.retrieval.clickhouse.ClickHouseManifestLedger
import scala.concurrent.duration.FiniteDuration
import scala.util.control.NonFatal

/** Dark jobless entrance. Uses the caller's deployed profile and saved identity (None for a native archive
  * without an adoption ledger); preflight never adopts one or prepares either Manifest binding. The first preflight
  * also witnesses the deployment occurrence (the space change and the placed ledger entry, absence included): every
  * unit that decides afterwards confirms that same occurrence on its own snapshot or writer, and later preflights
  * compare against it instead of replacing it. A caller that already holds the occurrence (a strict command that goes
  * on into the held walk) passes it as `kept`: every unit, the first preflight's included, compares that one. */
private[clickhouse] class ClickHouseSearchFillWalk(storage: ClickHouseStorage, catalog: IndexProfileCatalog,
    saved: Option[AdoptedManifest], countLimit: Int, retries: Int, retryPause: FiniteDuration,
    kept: Option[ClickHouseHeldReading.Witness] = None) extends SearchFillWalk.Lane {
  import ChronicleKinds.*
  import ClickHouseSearchFillWalk.*
  import ClickHouseSearchFillRows.{Entry, generation, page, entry, unsafe}
  import SearchFillWalk.{HeadOutcome, PieceDecision}
  import HeadOutcome.*

  private val plain = new ClickHouseSearchUnits(storage, catalog.preferred)
  @volatile private var witnessed: Option[ClickHouseSearchUnits] =
    kept.map(ClickHouseSearchUnits.witnessed(storage, catalog.preferred, _))
  private def units: ClickHouseSearchUnits = witnessed.getOrElse(plain)
  private val verifier = new ClickHouseSearchVerify(storage, catalog)
  private val ledger = new ClickHouseManifestLedger(EmbeddingLedger.namespace)
  require(catalog.knownProfiles == storage.knownProfiles && storage.searchUnits.forall(_.publicationProfile == plain.publicationProfile))
  require(countLimit >= 0 && countLimit <= RetrievalUnit.MaxManifestPieces && retries >= 0)

  protected def beforeWrite(id: UUID): IO[Unit] = IO.unit
  protected def beforePieces(id: UUID): IO[Unit] = IO.unit
  protected def pauseAfterPieces(pace: FiniteDuration): IO[Unit] = IO.sleep(pace)

  def run(pace: FiniteDuration, print: String => Unit): IO[Boolean] =
    SearchFillWalk.run(this, retries, retryPause, pace, print, beforeWrite, beforePieces, pauseAfterPieces)

  def preflight(): Unit = {
    val head = storage.reading(_.head)
    // The existing verifier proves the Chronicle layout, the exact profile/space and both actual bindings.
    verifier.preflight()
    storage.reading { view =>
      // Do not combine the verifier's proof with a ledger from a different committed head.
      Check(view.head == head, "search-fill-unproved", "archive changed during ClickHouse search-fill preflight")
      val transfer = view.get(ClickHouseTransferRows.State, ClickHouseTransferRows.Archive)
      Check(transfer.forall(_.columns.s1 == ClickHouseTransferRows.Serving) && ledger.current(view) == saved &&
        saved.forall(_.manifest.space == catalog.preferred.embedding), "config", "prepared ClickHouse deployment identity differs")
      witness(view)
    }
  }

  private def witness(view: ReadView): Unit = synchronized {
    witnessed.fold {
      witnessed = Some(ClickHouseSearchUnits.witnessed(storage, catalog.preferred, ClickHouseHeldReading.witnessOn(storage, view, catalog.preferred)))
    }(_.confirm(view))
  }

  def heads(after: Option[UUID], limit: Int): List[(SearchFill.Source, Boolean)] = units.readSnapshot { (view, _, pieces, heads) =>
    page(view, after, limit).map { e =>
      val row = e.walked
      val id = row.id.toString
      val differs = if (row.tombstone) pieces.incarnation(id).live || heads.incarnation(id).live
      else !currentHead(heads, id, row.revision)
      row -> differs
    }.toList
  }

  private def currentHead(heads: RetrievalReads, id: String, revision: Int): Boolean =
    heads.manifestHead(id).exists(_.pin.version == revision.toString) && heads.incarnation(id).live

  def headBusy(error: Throwable): Boolean = clean(error) && (error.isInstanceOf[UploadBusy] ||
    StorageFailure.classOf(error).contains(StorageFailureClass.ConflictWithWriter))

  def repairHead(walked: SearchFill.Source): HeadOutcome = {
    val expected = new AtomicReference[Repair]
    try storage.unit(RepairUnit) { view =>
      units.confirm(view)
      val now = entry(view, walked.id).getOrElse(Stored.broken(Src))
      Check(now.walked.owner == walked.owner, "internal", "walked source changed owner")
      now match {
        case Entry.Live(s) =>
          Check(!walked.tombstone && s.key == walked.key && s.head >= walked.revision, "internal", "walked source changed identity")
          val revision = authorize(view, s)
          val id = s.id.toString
          val previous = units.writeHeadsOn(view)(heads => PiecesSwitch.point(heads, id))
          if (previous.life.live && previous.head.exists(_.pin.version == s.head.toString)) Current
          else {
            val last = projectionTime(revision, s.key)
            ClickHouseHeadWrite.install(units, view, s.owner, revision, last)(() => ())
            val point = units.writeHeadsOn(view)(heads => PiecesSwitch.point(heads, id))
            Check(point.life.live && point.head.exists(_.pin.version == s.head.toString), "internal", "head repair did not name the live revision")
            val outcome = if (previous.head.isEmpty) Installed else Replaced
            expected.set(Repair(now, outcome, Some(revision.binding), point, None))
            outcome
          }
        case Entry.Ended(id, _) => units.writeIndexesOn(view) { (pieces, heads) =>
          val source = id.toString
          val detachedPieces = PiecesPurge.detach(pieces, source)
          val detachedHead = PiecesPurge.detach(heads, source)
          if (detachedPieces || detachedHead) {
            expected.set(Repair(now, Detached, None, PiecesSwitch.point(heads, source), Some(PiecesSwitch.point(pieces, source))))
            Detached
          } else Current
        }
      }
    } catch {
      case e: ProjectionRefused if clean(e) => Unrepresentable
      case e @ StorageFailure(StorageFailureClass.Fault, _, cause: RetrievalError) if cause.code == "invalid" && clean(e) => Unrepresentable
      case e if StorageFailure.classOf(e).contains(StorageFailureClass.OutcomeUnknown) && clean(e) =>
        // Unchanged reads do not exclude an INSERT that is still in flight. Never ask the walk to retry one.
        val confirmed = try Option(expected.get()).filter(committed) catch {
          case NonFatal(read) => if (read ne e) e.addSuppressed(read); throw e
        }
        confirmed.fold(throw e)(_.outcome)
    }
  }

  private def committed(expect: Repair): Boolean = units.readSnapshot { (view, _, pieces, heads) =>
    val id = expect.entry.walked.id
    entry(view, id).contains(expect.entry) && expect.binding.forall { binding =>
      val revision = expect.entry.walked.revision
      ClickHousePublicationPiecesRows.revision(view, new ClickHousePublicationPiecesRows.Work, id, revision).exists(_.binding == binding)
    } && PiecesSwitch.point(heads, id.toString) == expect.heads && expect.pieces.forall(_ == PiecesSwitch.point(pieces, id.toString))
  }

  /** A fresh writer rereads the source-key link, owner/target, upload authority and current head. Its block
    * cannot commit at another native head. Metadata indexing does not take message-indexing consent. */
  private def authorize(view: WriteView, s: StoredSource): StoredRevision = {
    val found = Reads.all(view, Vector(User.name -> User.key(s.owner), Target.name -> Target.key(s.owner),
      Source.name -> SourceRow.key(s.owner, s.key), SrcBy.name -> SrcBy.key(s.owner, s.id))).rows
    if (!found(0).map(UserRow.value).exists(_.id == s.owner)) Stored.broken(User)
    val (owner, target) = found(1).map(TargetRow.checked).getOrElse(Stored.broken(Target))
    if (owner != s.owner || !view.get(Profile.name, Profile.key(target.profile)).map(ProfileRow.checked).exists(_.profile == target.profile))
      Stored.broken(Target)
    if (!found(2).map(SourceRow.source).contains(s.id)) Stored.broken(Source)
    ClickHouseUploadRows.active(view, s.owner, s.key).foreach { pointer =>
      val upload = ClickHouseUploadRows.required(view, pointer.id)
      if (upload.owner != s.owner || upload.key != s.key || upload.source != s.id || upload.lease != pointer.lease ||
        upload.phase != UploadPhase.Open) Stored.broken(UploadSrc)
      if (pointer.live(view)) throw new UploadBusy
    }
    val described = found(3).map(SrcByRow.value).filter(d => d.owner == s.owner && d.source == s.id && d.revision == s.head)
      .getOrElse(Stored.broken(SrcBy))
    val r = view.get(Rev.name, RevRow.key(s.id, s.head)).map(RevRow.value).getOrElse(
      throw new ProjectionRefused(DomainError("projection", "missing stored head revision")))
    if (r.source != s.id || r.revision != s.head || r.epoch != s.epoch || r.messages != described.messages) Stored.broken(Rev)
    r
  }

  private def projectionTime(r: StoredRevision, key: String): Option[String] = try {
    val request = r.request
    UploadValidation.metadata(request.metadata)
    UploadValidation.source(request.source)
    Check(Uploads.sourceKey(request.source) == key && request.expectedRevision == r.revision - 1,
      "internal", "head envelope disagrees with the source identity")
    val last = r.messageTime.orElse(ArchiveProjection.parsedTime(request.metadata.endedAt).map(_.toString))
      .orElse(ArchiveProjection.parsedTime(request.metadata.startedAt).map(_.toString))
    last.foreach(Instant.parse)
    last
  } catch {
    case e: DomainError if e.code == "invalid" => throw new ProjectionRefused(e)
    case e: DateTimeParseException => throw new ProjectionRefused(e)
  }

  def unsafeLineages(): Long = storage.reading { view =>
    units.confirm(view)
    var count = 0L
    var batch = page(view, None, SearchFillWalk.PageSize)
    while (batch.nonEmpty) {
      batch.foreach {
        case Entry.Live(s) => s.published.foreach { p =>
          if (unsafe(view, generation(view, s, p))) count = Math.incrementExact(count)
        }
        case _: Entry.Ended => ()
      }
      batch = page(view, Some(batch.last.walked.id), SearchFillWalk.PageSize)
    }
    count
  }

  def pieces(after: Option[UUID], limit: Int): List[(UUID, PieceDecision)] = units.readSnapshot { (view, _, pieces, _) =>
    page(view, after, limit).map(e => e.walked.id -> decision(view, pieces, e)).toList
  }
  def piece(id: UUID): PieceDecision = units.readSnapshot { (view, _, pieces, _) =>
    entry(view, id).fold(PieceDecision.Absent)(decision(view, pieces, _))
  }
  private def decision(view: ReadView, index: RetrievalReads, e: Entry): PieceDecision = {
    import chronicle.PiecesPreparationJournal.{Key, Origin, Receipt, State}
    import PieceDecision as D
    e match {
      case Entry.Live(s) if s.published.nonEmpty =>
        val p = s.published.get
        val g = generation(view, s, p)
        val key = Key(s.id, g.id)
        val journal = ClickHousePiecesJournal.read(view).latest(key)
        val installed = journal.flatMap(a => a.receipt.collect { case Receipt.Installed(pin) => a -> pin })
        val exact = installed.exists { (a, pin) =>
          val r = ClickHousePublicationPiecesRows.revision(view, new ClickHousePublicationPiecesRows.Work, s.id, g.revision)
            .getOrElse(Stored.broken(Rev))
          val b = a.binding
          Check(a.key == key && a.state == State.Sealed && b.owner == s.owner && b.profile == g.profile && b.count == g.pieces &&
            b.revision == g.revision && b.revisionBinding == r.binding &&
            (b.origin != Origin.PublishedFill || b.pointer.contains(g.id)) && a.version.contains(pin.version) &&
            a.stage.exists(_.id == pin.id) && b.indexed.exists(_.incarnation.live),
            "internal", "installed receipt does not bind the current publication")
          val life = index.incarnation(s.id.toString)
          life.live && b.indexed.exists(_.incarnation == life) && index.manifestHead(s.id.toString).exists(_.pin == pin)
        }
        if (exact) D.Current else D.Fill
      case _ => D.Absent
    }
  }

  def installPieces(id: UUID): PiecesFill.Outcome = PiecesFill.run(id, new ClickHousePiecesFill(storage, units, catalog, id), countLimit)
}

private[clickhouse] object ClickHouseSearchFillWalk {
  val RepairUnit = "searchFillRepairHead"
  private final class UploadBusy extends RuntimeException
  private final class ProjectionRefused(error: Throwable) extends RuntimeException(error)
  private final case class Repair(entry: ClickHouseSearchFillRows.Entry, outcome: SearchFillWalk.HeadOutcome, binding: Option[UUID],
      heads: PiecesSwitch.IndexPoint, pieces: Option[PiecesSwitch.IndexPoint])

  // Do not turn a failed rollback or a failed observation into a retry or a reported metadata omission.
  @scala.annotation.tailrec
  private def clean(error: Throwable): Boolean = error.getSuppressed.isEmpty &&
    (if (error.getCause == null || (error.getCause eq error)) true else clean(error.getCause))
}
