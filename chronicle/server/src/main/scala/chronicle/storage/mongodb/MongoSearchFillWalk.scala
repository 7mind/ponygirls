package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.{ContentView, SessionInfo}
import com.mongodb.client.model.Filters
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.UUID
import ponygirls.mongodb.{Doc, MongoFailure, Query, ReadUnit, Stored}
import ponygirls.retrieval.{RetrievalError, RetrievalReads, RetrievalUnit, UnavailableReason}

/** Dark maintenance only: prepare with normal joined startup, never by walking.
  *
  * Every deciding read and write of the walk (the preflight, each page of heads and of pieces decisions, a repair, the proof of a
  * lineage and each unit of a pieces install) is judged by the acquired check `check` first ([[MongoStrictCheck]]), on the snapshot
  * or the writer of that very unit. The command's walk is built over the check of its acquisition; the three-argument constructor
  * is the fixtures', over a storage that a case opened itself. */
private[mongodb] final class MongoSearchFillWalk(storage: MongoStorage, catalog: IndexProfileCatalog,
    check: MongoStrictCheck) extends SearchFillWalk.Lane {
  def this(storage: MongoStorage, catalog: IndexProfileCatalog, resolution: MongoSearchStartup.Resolved) =
    this(storage, catalog, MongoStrictCheck.direct(storage, catalog, resolution))

  import MongoSearchFillWalk.*
  import SearchFillWalk.{HeadOutcome, PieceDecision}

  private val search = storage.searchUnits.getOrElse(throw new NotBuilt("search fill walk", None))
  require(search.publicationProfile == SearchUnits.profile(catalog.preferred) && catalog.knownProfiles == storage.knownProfiles,
    "search fill walk requires the joined assembly's executable catalog")

  private def prepared(unit: ReadUnit): Unit = {
    check(unit)
    ()
  }
  def preflight(): Unit = storage.reading(prepared)

  def heads(after: Option[UUID], limit: Int): List[(SearchFill.Source, Boolean)] = search.readForVerify { (unit, _, pieces, heads) =>
    prepared(unit)
    page(unit, after, limit).map { source =>
      val row = walked(source)
      row -> SearchFill.differs(row, pieces, heads)
    }
  }

  def repairHead(walk: SearchFill.Source): HeadOutcome = try storage.unit(Repair) { unit =>
    prepared(unit)
    val source = Sources.get(unit, walk.id).getOrElse(throw DomainError("internal", "missing walked source"))
    Check(source.owner == walk.owner && source.key == walk.key && Sources.keyed(unit, source.owner, source.key).contains(source),
      "internal", "walked source identity changed")
    Check(Users.get(unit, source.owner).nonEmpty, "internal", "missing source owner")
    Check(Targets.get(unit, source.owner).exists(t => Registry.get(unit, t.profile).nonEmpty), "internal", "missing registered owner target")
    // Observe the upload in the same writer. An open upload names no revision: only Sources.head can do so.
    // A concurrent naming, purge or upload change that wins the common commit fence aborts this repair whole.
    UploadRows.open(unit, source.owner, source.key).foreach { upload =>
      Check(!source.tombstone && upload.source == source.id, "internal", "open upload disagrees with source")
    }
    val id = source.id.toString
    // Reserve only switches that can actually be used, on the same writer snapshot.
    val (piecesLive, headsLive, oldHead) = search.jointOn(unit, MongoSearchUnits.Switches.Facts) { (_, pieces, heads) =>
      (source.tombstone && pieces.incarnation(id).live, source.tombstone && heads.incarnation(id).live, heads.manifestHead(id))
    }
    if (source.tombstone) {
      if (!piecesLive && !headsLive) HeadOutcome.Current
      else search.jointOn(unit, MongoSearchUnits.Switches(if (piecesLive) 1 else 0, if (headsLive) 1 else 0)) { (_, pieces, heads) =>
        PiecesPurge.detach(pieces, id)
        PiecesPurge.detach(heads, id)
        HeadOutcome.Detached
      }
    } else if (oldHead.exists(_.pin.version == source.head.toString)) HeadOutcome.Current
    else {
      val head = projection(unit, source)
      try search.jointOn(unit, MongoSearchUnits.Switches(0, 1)) { (_, _, heads) =>
        MongoHeadDualWrite.install(heads, head, s"chronicle-search-fill:$id:${source.head}")
      } catch {
        case error: RetrievalError if error.code == "invalid" || error.reason.contains(UnavailableReason.CapacityExceeded) =>
          throw new ProjectionRefused(error)
        case error if StorageFailure.classOf(error).contains(StorageFailureClass.UnitTooLarge) =>
          throw new ProjectionRefused(error)
      }
      if (oldHead.isEmpty) HeadOutcome.Installed else HeadOutcome.Replaced
    }
  } catch {
    case refused: ProjectionRefused if clean(refused) && clean(refused.getCause) => HeadOutcome.Unrepresentable
  }

  def headBusy(error: Throwable): Boolean =
    StorageFailure.classOf(error).contains(StorageFailureClass.ConflictWithWriter) && clean(error)

  def unsafeLineages(): Long = {
    // Each proof borrows a fresh snapshot and re-reads the live pointer; no page keeps a snapshot open.
    var after = Option.empty[UUID]
    var unsafe = 0L
    def paged(): List[StoredSource] = storage.reading { unit => prepared(unit); page(unit, after, SearchFillWalk.PageSize) }
    var sources = paged()
    while (sources.nonEmpty) {
      sources.foreach { walked =>
        if (!storage.reading { unit => prepared(unit); Sources.get(unit, walked.id).forall(safeLineage(unit, _)) }) unsafe += 1
      }
      after = Some(sources.last.id)
      sources = paged()
    }
    unsafe
  }

  private def decision(native: SearchNative.Reading, pieces: RetrievalReads, row: StoredSource): PieceDecision =
    if (row.tombstone || row.published.isEmpty) PieceDecision.Absent
    else {
      val last = MongoPiecesJournal.read(native).latest(PiecesPreparationJournal.Key(row.id, row.published.get.generation))
      val id = row.id.toString
      // Same exact witness as PiecesFill's read entrance, not a generation prefix (which does not bind life or pin).
      if (last.exists(a => a.receipt.exists {
        case PiecesPreparationJournal.Receipt.Installed(pin) =>
          pieces.manifestHead(id).exists(_.pin == pin) && a.binding.indexed.exists(_.incarnation == pieces.incarnation(id))
        case _ => false
      })) PieceDecision.Current else PieceDecision.Fill
    }

  def pieces(after: Option[UUID], limit: Int): List[(UUID, PieceDecision)] = search.readForVerify { (unit, native, pieces, _) =>
    prepared(unit)
    page(unit, after, limit).map(row => row.id -> decision(native, pieces, row))
  }
  def piece(id: UUID): PieceDecision = search.readForVerify { (unit, native, pieces, _) =>
    prepared(unit)
    Sources.get(unit, id).fold(PieceDecision.Absent)(decision(native, pieces, _))
  }
  def installPieces(id: UUID): PiecesFill.Outcome =
    PiecesFill.run(id, MongoPiecesFill.walked(storage, catalog, id, check), RetrievalUnit.MaxManifestPieces)

  private def safeLineage(unit: ReadUnit, source: StoredSource): Boolean = source.tombstone || source.published.forall { pointer =>
    GenerationDocs.forSwitch(unit, pointer.generation).exists { (gen, exact) =>
      val base = gen.source == source.id && gen.revision == pointer.revision && gen.revision > 0 && gen.revision <= source.head &&
        gen.published && gen.pieces >= 0
      if (!base) false
      else pointer match {
        case _: PublishedGeneration.Flat => gen.flat
        case PublishedGeneration.Lineage(_, _, lineage, version) =>
          val runs = gen.holds.piece
          if (gen.holds.size > storage.limits.publications.runs) throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
          // Mongo stores resolved runs on each version, not mutable global intervals. A later version of this
          // lineage (or a duplicate live version) contradicts the source pointer. Active exact intervals, when
          // present, must already have been introduced; the range/origin checks apply to both native encodings.
          gen.lineageId.contains(lineage) && gen.version.contains(version) && latestOnly(unit, lineage, version, gen.id) &&
            denseRuns(runs) && exact.forall(_.of(GenerationRows.Kind.Piece).forall(row => row.since >= 0 && row.since <= version)) &&
            Published.get(unit, source.id).exists(scope => scope.generation == gen.id && scope.owner == source.owner &&
              scope.revision == gen.revision && scope.lineage == lineage && scope.version == version &&
              scope.runs == Published.runs(runs, gen.pieces)) && originsMatch(unit, gen, lineage, version, runs, exact)
      }
    }
  }
}

private[mongodb] object MongoSearchFillWalk {
  val Repair = "searchFillRepairHead"

  private def page(unit: ReadUnit, after: Option[UUID], limit: Int): List[StoredSource] = {
    require(limit > 0 && limit <= SearchFillWalk.PageSize)
    val seek = after.fold(Filters.empty())(id => Filters.gt("_id", id.toString))
    Sources.collection.in(unit).all(Query(seek).sorted(ContentRows.ascending).hinted(ContentRows.ascending).limited(limit))
      .iterator.map(Sources.source).toList
  }
  private def walked(source: StoredSource): SearchFill.Source =
    SearchFill.Source(source.id, source.owner, source.key, source.head, source.tombstone, source.published.map(_.generation))

  // Do not turn a poisoned/uncertain rollback into a retry or a successful omission.
  @scala.annotation.tailrec
  private def clean(error: Throwable): Boolean = if (error.getSuppressed.nonEmpty) false else {
    val origin = StorageFailure.reported(error)
    (origin eq error) || clean(origin)
  }
  private final class ProjectionRefused(cause: Throwable) extends RuntimeException(cause)
  private def projection(unit: ReadUnit, source: StoredSource): ponygirls.retrieval.SourceProjection = try {
    val revision = Content.description(unit, source.id, source.head, None)
      .getOrElse(throw DomainError("projection", "missing stored head revision"))
    val req = revision.request
    val info = SessionInfo(ContentView(source.head, None), source.id, source.owner, source.head, None,
      req.metadata, req.source, req.completion, req.redacted)
    val time = revision.last.map(Instant.parse).orElse(ArchiveProjection.latest(info.metadata, Iterator.empty))
    SessionProjection.liveHead(info, time)
  } catch {
    case error: MongoFailure if error.kind == MongoFailure.Kind.StoredRow => throw new ProjectionRefused(error)
    case error: DateTimeParseException => throw new ProjectionRefused(error)
    case error: DomainError if Set("projection", "invalid")(error.code) => throw new ProjectionRefused(error)
  }

  private def latestOnly(unit: ReadUnit, lineage: UUID, version: Int, id: UUID): Boolean = {
    val newerOrEqual = Filters.and(Filters.eq("lineage", lineage.toString), Filters.gte("version", Doc.int(version)))
    val rows = GenerationDocs.collection.in(unit).all(Query(newerOrEqual).hinted(GenerationDocs.Lineage.keys)
      .projected(ContentRows.keyAlone).limited(2))
    rows.size == 1 && Stored(GenerationDocs.collection.name, rows.head).id == id.toString
  }

  private def denseRuns(runs: Vector[Run]): Boolean = {
    import scala.math.Ordering.Implicits.*
    var until = Points.First
    runs.forall { r =>
      val valid = r.lo == until && r.lo._1 == 0 && r.lo._2 >= 0 && r.lo < r.hi &&
        (r.hi == Points.Open || (r.hi._1 == 0 && r.hi < Points.Open))
      until = r.hi
      valid
    } && until == Points.Open
  }

  /** A bounded header join, not a scan of lineage history or a read of physical pieces. The rank and physical-tail
    * checks remain with the stock fill lane. Each inherited origin must be a published version of this source/lineage;
    * the immediate parent must be the preceding version and the origin must not postdate interval introduction. */
  private def originsMatch(unit: ReadUnit, gen: StoredGeneration, lineage: UUID, version: Int, runs: Vector[Run],
      exact: Option[PublicationMembership.Slice]): Boolean = {
    if (version == 0) return gen.parent.isEmpty && gen.id == lineage && runs == Runs.root(gen.id).piece
    if (gen.parent.isEmpty || gen.parent.contains(gen.id)) return false
    val byOrigin = exact.fold(runs.map(r => r.origin -> version))(_.of(GenerationRows.Kind.Piece).map(a => a.run.origin -> a.since))
      .groupMapReduce(_._1)(_._2)((a, b) => math.min(a, b))
    val required = byOrigin.updated(gen.parent.get, math.min(byOrigin.getOrElse(gen.parent.get, version), version - 1))
    val selectedThrough = Runs.ordinals(runs, 0L, gen.pieces.toLong).groupMapReduce(_.origin)(_.hi._2)(math.max)
    val collection = GenerationDocs.collection
    required.keysIterator.grouped(SearchFillWalk.PageSize).forall { batch =>
      val requested = batch.map(_.toString).toSet
      val published = Filters.and(Filters.in("_id", requested.toSeq*), Filters.`type`(GenerationDocs.HeldField, org.bson.BsonType.DOCUMENT))
      val rows = collection.in(unit).all(Query(published).projected(ContentRows.only("source", "lineage", "version", "pieces", "retired"))
        .limited(requested.size)).map(Stored(collection.name, _))
      val versioned = rows.flatMap { row =>
        val id = ContentRows.uuid(collection, "_id", row.id)
        row.intOption("version").filter { v =>
          row.text("source") == gen.source.toString && row.textOption("lineage").contains(lineage.toString) &&
            selectedThrough.get(id).forall(_ <= row.int("pieces").toLong) && (gen.retired || !row.flag("retired")) &&
            v >= 0 && v <= required(id) && (if (gen.parent.contains(id)) v == version - 1 else id == gen.id || v < version)
        }.map(v => row.id -> v)
      }
      if (versioned.size != requested.size) false
      else {
        val seek = Filters.and(Filters.eq("lineage", lineage.toString), Filters.in("version", versioned.map((_, v) => Doc.int(v))*))
        val located = collection.in(unit).all(Query(seek).hinted(GenerationDocs.Lineage.keys)
          .projected(ContentRows.only("version")).limited(versioned.size + 1)).map(Stored(collection.name, _))
        located.size == versioned.size && located.map(row => row.id -> row.int("version")).toSet == versioned.toSet
      }
    }
  }
}
