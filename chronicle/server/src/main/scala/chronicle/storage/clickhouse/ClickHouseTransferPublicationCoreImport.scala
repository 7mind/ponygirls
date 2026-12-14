package chronicle.storage.clickhouse

import cats.Eval
import cats.effect.IO
import cats.syntax.all.*
import chronicle.api.IngestRequest
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import io.circe.Json
import java.util.UUID
import scala.collection.mutable
import ponygirls.clickhouse.{EngineConfig, ReadView, Row, StagedTable}
import ponygirls.retrieval.ManifestVectorForm

private[clickhouse] object ClickHouseTransferPublicationCoreImport {
  /** The Files entrance: `parents` is built for the selected directory placement and reservation, not for a database one. */
  def files(config: EngineConfig, bounds: Bounds, parents: ClickHouseTransferArchiveParents): ClickHouseTransferPublicationCoreImport =
    new ClickHouseTransferPublicationCoreImport(config, bounds, Some(parents))
  import ClickHouseTransferPublicationCoreValues.*
  val kinds = Set(Logical.Generation, Logical.Interval)
  private[clickhouse] val CoreRows = 32
  private val FlatPieces = 64
  private val CensusRows = 256
  private val CensusBytes = 6L * BlockBytes
  private val Locators = 128
  val limits = ClickHouseTransferPublicationCore.Limits(
    ClickHouseTransferPublicationCoreInventory.Limits(32768, 8L * BlockBytes, CoreRows, CoreRows, BlockBytes),
    Locators, Locators * ClickHouseTransferPublicationCore.AddressCharge, FlatPieces, 6L * BlockBytes)

  def walk(in: ClickHouseTransferKindSeam.StageView, kind: Logical, prefix: Vector[Part] = Vector.empty): Iterator[Record] =
    Iterator.unfold(Option.empty[Key]) { last => in.next(kind, prefix, last).map(r => (r, Some(key(r)))) }

  /** A census lives for one frozen admission or one restored coverage step, never into promotion or export. */
  private final class Census(bounds: Bounds) {
    private var core = 0
    private var records = 0
    private var bytes = bounds.bytes.min(CensusBytes)
    private val seen = mutable.HashSet.empty[Key]
    def add(r: Record): Unit = {
      val k = key(r)
      need(records < CensusRows, k, Refusal.Limit); records += 1
      if (kinds(r.kind)) { need(core < CoreRows, k, Refusal.Limit); core += 1 }
      val size = encode(r).size.toLong
      val weight = r match {
        case _: Record.ValueBlock => (size * 4 + 2) / 3
        case _ => size * 2
      }
      val frame = weight + ClickHouseTransferPublicationCore.AddressCharge
      need(frame <= bytes, k, Refusal.Limit)
      bytes -= frame
      need(seen.add(k), k, Refusal.Duplicate)
    }
  }
}

/** Two entrances. `new ClickHouseTransferPublicationCoreImport(config, bounds)` serves a database archive and refuses a
  * directory reservation. [[ClickHouseTransferPublicationCoreImport.files]] takes the Archive family's reading of the
  * revisions for the ONE selected placement and reservation that the controller built. */
private[clickhouse] final class ClickHouseTransferPublicationCoreImport private (config: EngineConfig, bounds: Bounds,
    parents: Option[ClickHouseTransferArchiveParents]) extends ClickHouseTransfer.FrozenAdmission {
  def this(config: EngineConfig, bounds: Bounds) = this(config, bounds, None)
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferPublicationCore as Core
  import ClickHouseTransferPublicationCoreImport.*
  import ClickHouseTransferPublicationCoreImportRows.*
  import ClickHouseTransferPublicationCoreIntervals as Intervals
  import ClickHouseTransferPublicationCoreValues.*
  import ChronicleKinds.{Job, JobKey, Rev, Src}

  val family = FamilyOrder.Publication
  val kinds = ClickHouseTransferPublicationCoreImport.kinds
  val tables = Vector.empty[StagedTable]
  val groups: Map[Logical, GroupLimit] = Map(Logical.Interval -> GroupLimit(2, limits.scan.groupRows, limits.scan.groupBytes))
  private val nativeRowBytes = StorageLimits.of(config).rowBytes
  private val product = parents.fold(new ClickHouseTransferPublicationCoreImportRead(limits))(ClickHouseTransferPublicationCoreImportRead.files(limits, _))
  // The placement the restored joins are checked under is the reservation's selected one, not a fabricated database one.
  private val selected: Placement = parents.fold[Placement](Placement.Store)(_.placement)

  def cost(r: Record, in: FrozenRecord): IO[Cost] =
    IO.raiseError(TransferFailure(Refusal.NotReady, Some(r.kind), Some(rangeOf(key(r)))))

  // Every generation is priced in the larger form; `form` is the one that it is written in.
  private def admitted(r: Record.Generation, job: Option[UUID], flat: Option[FlatPieces], form: ManifestVectorForm,
    block: Long => Record.ValueBlock): Admitted =
    admit[Eval](r, job, flat, config.units, nativeRowBytes, bounds, form, ClickHouseTransferGenerationVectorForm.Priced)(n => Eval.later(block(n))).value

  private def flat(r: Record.Generation, pieces: Iterator[Record], links: Iterator[Record]): Option[FlatPieces] =
    Option.when(r.lineage.isEmpty && !r.retired) {
      val k = key(r)
      // Ordered reverse scan proves even a zero-piece pin has no linked members.
      val byId = links.map(_.asInstanceOf[Record.PieceLink]).take(limits.flatPieces + 1).toVector
      need(byId.size <= limits.flatPieces, k, Refusal.Limit)
      val index = byId.map(l => l.id -> l).toMap
      need(index.size == byId.size, k, Refusal.Duplicate)
      flatPieces(r, pieces.map(_.asInstanceOf[Record.Piece]).map(p => p.id -> index.get(p.id.id)), byId.iterator, limits.flatPieces)
    }

  private def publishingJob(r: Record.Generation, j: Option[UUID]): Option[UUID] = {
    need(r.run.isEmpty || j.nonEmpty || r.retired, key(r), Refusal.MissingLink)
    r.run.flatMap(_ => j)
  }

  private def flatTags(in: StageView, id: UUID)(observe: Record => Unit): Vector[String] = {
    val prefix = Vector(Part.Id(id))
    val limit = ClickHouseTransferPublicationTagsFacts.GroupRows
    val rows = walk(in, Logical.PublicationTag, prefix).take(limit + 1).map { r =>
      observe(r)
      r match {
        case t: Record.PublicationTag if t.generation == id => t.tag
        case _ => throw TransferFailure(Refusal.InvalidRecord, Some(r.kind), Some(rangeOf(key(r))))
      }
    }.toVector
    need(rows.size <= limit, Key(Logical.PublicationTag, prefix), Refusal.Limit)
    rows
  }

  private def projection(k: Key, owner: String, g: StoredGeneration, ptr: PublishedGeneration, request: IngestRequest)
    (tags: => Vector[String]): Vector[Row] = {
    val rows = publish(owner, g, ptr, request, if (g.flat) tags else Vector.empty)
    if (g.flat) {
      val max = ClickHouseTransferPublicationTagsFacts.GroupBytes.min(ClickHouseTransferPublicationTagsRead.answerRoom(config.maxAnswerBytes))
      need(Measure.of(rows.last) <= max, k, Refusal.Limit)
    }
    rows
  }

  private def plans(placement: Placement, generations: Vector[Record.Generation], intervals: Vector[Record.Interval],
    sources: Vector[Record.Source], revisions: Map[Key, Record.Revision], jobs: Vector[Record.Job],
    pieces: UUID => Iterator[Record], links: UUID => Iterator[Record], tags: UUID => Vector[String],
    windows: (Key, ValueField, Long) => Record.ValueBlock): Map[Key, Cost] = {
    val census = parents.fold(Core.frozenCensus(placement, limits))(Core.filesFrozenCensus(placement, limits, _))
    sources.foreach(census.source)
    val bySource = sources.map(s => s.session -> s).toMap
    val byCoordinates = mutable.Map.empty[(RevisionId, String), UUID]
    jobs.foreach { j => need(byCoordinates.put(j.revision -> j.profile, j.job).isEmpty, key(j), Refusal.Duplicate) }
    val priced = generations.map { r =>
      val k = key(r)
      val s = bySource.get(r.id.session).getOrElse(throw TransferFailure(Refusal.MissingLink, Some(k.kind), Some(rangeOf(k))))
      val rev = revisions.get(revisionKey(r))
      need(r.retired || rev.exists(_.id == RevisionId(r.id.session, r.revision)), k, Refusal.MissingLink)
      val job = publishingJob(r, byCoordinates.get(RevisionId(r.id.session, r.revision) -> r.profile))
      val a = admitted(r, job, flat(r, pieces(r.id.id), links(r.id.id)), ClickHouseTransferGenerationVectorForm.Priced, n => windows(k, ValueField.Cut, n))
      census.generation(a)
      val scope = if (!s.published.contains(r.id.id)) Vector.empty else {
        val ptr = Core.publishedPointer(s, Some(a)).get
        val revision = rev.get
        val headers = ClickHouseTransferArchiveImportPlan.limits
        val in = new ClickHouseTransferArchiveImportPlan.Input {
          def get(at: Key) = revisions.get(at)
          def group(kind: Logical, prefix: Vector[Part]) = Vector.empty
          def block(parent: Key, field: ValueField, n: Long) = windows(parent, field, n)
        }
        val body = ClickHouseTransferArchiveImportPlan.body(in, revision, ValueField.Envelope, revision.envelope, headers.envelopeBytes)
        projection(k, s.owner, a.generation, ptr, ClickHouseTransferArchiveProducts.envelope(key(revision), body))(tags(r.id.id))
      }
      k -> charge(k, a.charged ++ scope, config)
    }
    census.closeIdentities()
    intervals.groupBy(r => r.lineage -> r.segment).toVector.sortBy((a, _) => Intervals.groupKey(a._1, a._2))(using keyOrder).foreach {
      case ((line, lane), rows) => census.intervals(line, lane, rows.iterator)
    }
    census.finish()
    (priced ++ intervals.map(r => key(r) -> Core.cost(r, config.units, nativeRowBytes))).toMap
  }

  def admitFrozen(source: ExportView, manifest: SealedManifest): IO[ClickHouseTransfer.FrozenPlan] = IO.defer {
    val at = source.witness.snapshot
    val census = new Census(bounds)
    def scan(k: Logical)(select: Record => Boolean): IO[Vector[Record]] = {
      val rows = Vector.newBuilder[Record]
      val acc = new KindAccumulator(k)
      var scanned = 0
      def read(after: Option[Cursor]): IO[Unit] = source.page(k, after).flatMap { page =>
        IO {
          page.check(k, after, at, bounds)
          page.records.foreach { r =>
            scanned += 1
            need(scanned <= CensusRows, key(r), Refusal.Limit)
            acc.add(r)
            if (select(r)) { census.add(r); rows += r }
          }
        } *> page.next.fold(IO.unit)(next => IO.defer(read(Some(next))))
      }
      read(None) *> IO {
        if (acc.finish() != manifest.kinds(k.ordinal)) throw TransferFailure(Refusal.ManifestMismatch, Some(k))
        rows.result()
      }
    }
    for {
      _ <- IO(parents.fold(effectivePlacement(manifest.header.placement))(filesPlacement(manifest.header.placement, _)))
      g <- scan(Logical.Generation)(_ => true).map(_.map(_.asInstanceOf[Record.Generation]))
      i <- scan(Logical.Interval)(_ => true).map(_.map(_.asInstanceOf[Record.Interval]))
      subjects = g.map(_.id.session).toSet
      revs = g.filterNot(_.retired).map(revisionKey).toSet
      flat = g.filter(r => r.lineage.isEmpty && !r.retired).map(_.id.id).toSet
      hasWork = g.exists(_.run.nonEmpty)
      s <- if (subjects.isEmpty) IO.pure(Vector.empty) else scan(Logical.Source) { case r: Record.Source => subjects(r.session); case _ => false }
      r <- if (revs.isEmpty) IO.pure(Vector.empty) else scan(Logical.Revision)(r => revs(key(r)))
      j <- if (!hasWork) IO.pure(Vector.empty) else scan(Logical.Job)(_ => true)
      // The decision of the generation's form reads its session's expectation and the installation that it names, by key, when
      // the generation is promoted: the census holds them too (the search family reads them again in its own order).
      ns = ClickHouseTransferSearchPiecesRows.namespace
      x <- if (subjects.isEmpty) IO.pure(Vector.empty) else scan(Logical.IndexExpectation) {
        case r: Record.IndexExpectation => r.namespace == ns && subjects(r.session); case _ => false }
      named = x.collect { case e: Record.IndexExpectation => e.installation }.flatten.toSet
      n <- if (named.isEmpty) IO.pure(Vector.empty) else scan(Logical.IndexInstallation) {
        case r: Record.IndexInstallation => r.id.namespace == ns && named(r.id); case _ => false }
      p <- if (flat.isEmpty) IO.pure(Vector.empty) else scan(Logical.Piece) { case r: Record.Piece => flat(r.id.origin); case _ => false }
      l <- if (flat.isEmpty) IO.pure(Vector.empty) else scan(Logical.PieceLink) { case r: Record.PieceLink => flat(r.origin); case _ => false }
      pointed = s.iterator.collect { case r: Record.Source => r }.flatMap(_.published).filter(flat).toSet
      t <- if (pointed.isEmpty) IO.pure(Vector.empty) else scan(Logical.PublicationTag) {
        case r: Record.PublicationTag => pointed(r.generation)
        case _ => false
      }
      parents = (g ++ r).filter(x => values(x).exists(_._2.isInstanceOf[Value.Blocked])).map(key).toSet
      w <- if (parents.isEmpty) IO.pure(Vector.empty) else scan(Logical.ValueBlock) { case b: Record.ValueBlock => parents(b.parent); case _ => false }
      _ <- source.requireUnchanged
      result <- IO {
        val windows = w.map(x => key(x) -> x.asInstanceOf[Record.ValueBlock]).toMap
        val tags = t.collect { case r: Record.PublicationTag => r }.groupMap(_.generation)(_.tag)
        val costs = plans(manifest.header.placement, g, i, s.map(_.asInstanceOf[Record.Source]), r.map(x => key(x) -> x.asInstanceOf[Record.Revision]).toMap,
          j.map(_.asInstanceOf[Record.Job]), id => p.iterator.filter(_.asInstanceOf[Record.Piece].id.origin == id),
          id => l.iterator.filter(_.asInstanceOf[Record.PieceLink].origin == id), id => tags.getOrElse(id, Vector.empty), (k, f, n) => {
            windows.getOrElse(ClickHouseTransferStage.blockKey(k, f, n), throw TransferFailure(Refusal.InvalidBytes, Some(k.kind), Some(rangeOf(k))))
          })
        val proofs = (g ++ i).map(row => key(row) -> (Digest.hash(encode(row)), costs(key(row)))).toMap
        new ClickHouseTransfer.FrozenPlan {
          def cost(row: Record, in: FrozenRecord): IO[Cost] = IO {
            val k = key(row)
            val proof = proofs.getOrElse(k, throw TransferFailure(Refusal.ManifestMismatch, Some(k.kind), Some(rangeOf(k))))
            need(in.source.witness.snapshot == at && proof._1 == Digest.hash(encode(row)), k, Refusal.ManifestMismatch)
            proof._2
          }
        }
      }
    } yield result
  }

  def validate(in: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = {
    need(position.isEmpty, key(row), Refusal.InvalidCursor)
    None // This part checks the complete restored joins in the bounded coverage step below.
  }

  def coverage(in: StageView, position: Option[Bytes]): Option[Bytes] = {
    need(position.isEmpty, Key(Logical.Generation, Vector.empty), Refusal.InvalidCursor)
    val census = new Census(in.bounds)
    def read(kind: Logical) = walk(in, kind).map { r => census.add(r); r }.toVector
    def require(k: Key) = in.get(Link.Exact(k)).map { r => census.add(r); r }
      .getOrElse(throw TransferFailure(Refusal.MissingLink, Some(k.kind), Some(rangeOf(k))))
    val g = read(Logical.Generation).map(_.asInstanceOf[Record.Generation])
    val intervals = read(Logical.Interval).map(_.asInstanceOf[Record.Interval])
    val sources = g.map(_.id.session).distinct.map(s => require(ClickHouseTransferSources.sourceKey(s)).asInstanceOf[Record.Source])
    val r = g.filterNot(_.retired).map(revisionKey).distinct.map(k => k -> require(k).asInstanceOf[Record.Revision]).toMap
    val jobs = if (g.exists(_.run.nonEmpty)) read(Logical.Job).map(_.asInstanceOf[Record.Job]) else Vector.empty
    // The decision of each generation's form, over the rows that promotion will read by key (each read once, as the census holds it).
    val keyed = mutable.Map.empty[Key, Option[Record]]
    def peek(at: Key): Option[Record] = keyed.getOrElseUpdate(at, in.get(Link.Exact(at)).map { r => census.add(r); r })
    g.foreach(x => ClickHouseTransferGenerationVectorForm.decide(x, peek))
    def dependents(kind: Logical, id: UUID) = walk(in, kind, Vector(Part.Id(id))).map { r => census.add(r); r }
    val windows = mutable.Map.empty[(Key, ValueField, Long), Record.ValueBlock]
    plans(selected, g, intervals, sources, r, jobs, id => dependents(Logical.Piece, id), id => dependents(Logical.PieceLink, id),
      id => flatTags(in, id)(census.add), (k, f, n) => windows.getOrElseUpdate((k, f, n), { val b = in.block(k, f, n); census.add(b); b }))
    None
  }

  private def needRow(unit: ReadView, t: Kind, raw: String, k: Key): Row =
    unit.get(t.name, raw).getOrElse(throw TransferFailure(Refusal.MissingLink, Some(k.kind), Some(rangeOf(k))))

  def promote(unit: ReadView, in: StageView, row: Record, position: Option[Bytes]): Promotion = {
    val k = key(row)
    need(position.isEmpty, k, Refusal.InvalidCursor)
    val (rows, priced) = row match {
      case r: Record.Generation =>
        val s = local(k)(SrcRow.value(needRow(unit, Src, Src.key(r.id.session), k)))
        requireLiveSource(k, r.revision, Some(s.head -> s.tombstone))
        val locator = JobKey.key(r.id.session, r.revision, r.profile)
        val j = r.run.flatMap(_ => unit.get(JobKey.name, locator)).map { address => local(k) {
          val id = Stored.id(JobKey, address.body)
          val raw = needRow(unit, Job, Job.key(id), k)
          val job = JobRows.value(Job, raw.body)
          need(address == Row(JobKey.name, locator, Job.key(id), ponygirls.clickhouse.Columns.empty) && raw == JobRows.rows(job).head && job.id == id && job.owner == s.owner && job.source == r.id.session &&
            job.revision == r.revision && job.profile == r.profile, k, Refusal.MissingLink)
          id
        }}
        val origin = Vector(Part.Id(r.id.id))
        // The codec prices escaping before materializing the cut. Replay its checked windows in this
        // call without charging the StageView for a third copy when control releases the focus.
        val cutWindows = mutable.Map.empty[Long, Record.ValueBlock]
        val a = admitted(r, publishingJob(r, j), flat(r, walk(in, Logical.Piece, origin), walk(in, Logical.PieceLink, origin)),
          ClickHouseTransferGenerationVectorForm.staged(in, r), n => cutWindows.getOrElseUpdate(n, in.block(k, ValueField.Cut, n)))
        val scope = s.published.filter(_.generation == r.id.id).toVector.flatMap { ptr =>
          frozenHead(r.id, r.retired)
          need(ptr == a.generation.pointer, k, Refusal.ManifestMismatch)
          val cut = local(k)(RevRow.value(needRow(unit, Rev, RevRow.key(s.id, r.revision), k)))
          val request = parents.fold(ClickHouseTransferSources.request(s.id, s.key, cut, ClickHouseTransferArchiveImportPlan.limits))(
            ClickHouseTransferPublicationCoreImportRead.filesRequest(unit, _, s, cut, k))
          // Tags' restored coverage proved these exact facts from the staged own payload.
          // We read their prefix, but release no tag siblings with the generation.
          projection(k, s.owner, a.generation, ptr, request)(flatTags(in, r.id.id)(_ => ()))
        }
        (a.rows ++ scope, a.charged ++ scope)
      case i: Record.Interval => val one = Vector(Intervals.intervalRow(i)); (one, one)
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(k.kind), Some(rangeOf(k)))
    }
    charge(k, priced, config)
    Promotion(Vector.empty, (write, ack) => {
      need(ack.isEmpty, k, Refusal.InvalidRecord)
      rows.foreach { r => need(write.get(r.kind, r.key).isEmpty, k, Refusal.Duplicate); write.put(r) }
    }, None, Vector.empty)
  }

  def stage(row: Record): NativeRow = ClickHouseTransferPublicationCoreImportRows.stage(row)
  def restore(kind: Logical, native: Json): Record = ClickHouseTransferPublicationCoreImportRows.restore(kind, native)
  def page(unit: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds): Page = product.page(unit, at, kind, after, bounds)
  def productBlock(unit: ReadView, at: ExportWitness.Target, o: BlockObligation, offset: Long): Bytes = product.block(unit, at, o, offset)
  def checkProducts(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = product.check(unit, at, after, bounds)
}
