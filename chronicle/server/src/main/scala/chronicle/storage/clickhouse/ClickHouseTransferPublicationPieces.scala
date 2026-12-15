package chronicle.storage.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import chronicle.ArchiveDeclaration
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import ponygirls.clickhouse.{EngineConfig, ReadView, StagedTable}

/** Two entrances: `new` serves a database archive and refuses a directory reservation; [[ClickHouseTransferPublicationPieces.files]]
  * takes the parents of the ONE selected directory placement and reservation. */
private[clickhouse] final class ClickHouseTransferPublicationPieces private (declaration: ArchiveDeclaration, config: EngineConfig, bounds: Bounds,
  parents: Option[ClickHouseTransferArchiveParents]) extends ClickHouseTransfer.FrozenAdmission {
  def this(declaration: ArchiveDeclaration, config: EngineConfig, bounds: Bounds) = this(declaration, config, bounds, None)
  import ClickHouseTransferArchiveValues.{check, refuse}
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferPublicationPiecesProof.*
  import ClickHouseTransferPublicationPiecesRows as Rows
  import ClickHouseTransferPublicationPiecesRead as Read

  val family = FamilyOrder.Publication
  val kinds = Rows.kinds
  val groups = Map.empty[Logical, GroupLimit]
  private val widths = ClickHouseTransferAuthority.deployment(declaration).dimensions.toVector.distinct.sorted
  val tables: Vector[StagedTable] = ChronicleTables.Pieces +: widths.map(ChronicleTables.vectors)
  private val parentKinds = Vector(Logical.Generation, Logical.Interval, Logical.Passage, Logical.Span, Logical.Source,
    Logical.Revision, Logical.Message, Logical.Profile, Logical.Space)
  private val workBytes = bounds.bytes.min(ponygirls.clickhouse.ReadLimits.of(config.maxAnswerBytes).answerBytes)

  def stage(row: Record): NativeRow = Rows.stage(row)
  def restore(kind: Logical, native: Json): Record = Rows.restore(kind, native)
  def cost(row: Record, in: FrozenRecord): IO[Cost] = IO.delay(refuse(key(row), Refusal.NotImporting))
  private val emptyCost = Cost(0, 0, 0, 0, 0, Vector.empty, 0, Set.empty, 0)

  /** The text a native writer stores for a piece: the codec's own encoding of its chunk, not the key order of the source's JSON. */
  private def stored(c: chronicle.api.Chunk): Json = chronicle.Wire.encode(chronicle.api.Chunk.codecJson, c)

  private def checkVector(p: Record.Piece, width: Int): Unit = {
    val k = key(p)
    p.vector match {
      case VectorBits.Present(w, _) =>
        check(k, w == width, Refusal.InvalidBytes)
        check(k, widths.contains(w), Refusal.Deployment)
        check(k, p.legacySearch.exists(l => l.rank.contains(p.id.ordinal) && l.vector == p.vector), Refusal.InvalidPosting)
      case VectorBits.Absent => check(k, p.legacySearch.isEmpty, Refusal.InvalidPosting)
    }
  }
  private def inserts(p: Record.Piece, owner: String, source: String, row: ponygirls.clickhouse.StagedRow, width: Int): Vector[ProductInsert] =
    ProductInsert(ChronicleTables.Pieces, owner, source, Vector(row)) +:
      Rows.vector(p).toVector.map(v => ProductInsert(ChronicleTables.vectors(width), owner, source, Vector(v)))

  /** `additionalConsumed` certifies the count, not the companion's control block. A PieceLink has no
    * aliases, native uniqueness claims or windows. Its Remaining replacement has the same measured
    * width as its deletion; reserve both name removals in case this is the last frame in the stage. */
  private def releaseLink(k: Key): Vector[ponygirls.clickhouse.Row] = {
    import ClickHouseTransferRows.{Checked, Index, Named, Remaining, empty, slot}
    val word = slot(Sequence(0L))
    val name = s"$word/$word"
    val locator = ClickHouseTransferStage.id(k)
    Vector(empty(Index, locator), empty(Checked, ClickHouseTransferStage.alias(Link.Exact(k))), empty(Named, name), empty(Remaining, name))
  }

  def admitFrozen(source: ExportView, manifest: SealedManifest): IO[ClickHouseTransfer.FrozenPlan] = IO.defer {
    val census = new Census(workBytes)
    // The full bounded census validates the inverse independently of the caller's copy page size.
    val records = Vector.newBuilder[Record]
    def walk(kind: Logical)(observe: Record => Unit): IO[Long] = {
      val empty = Key(kind, Vector.empty)
      var count = 0L
      def read(after: Option[Cursor]): IO[Unit] = source.page(kind, after).flatMap { page => IO {
        page.check(kind, after, source.witness.snapshot, bounds)
        page.records.foreach(observe)
        count += page.records.size
        if (page.next.isEmpty) check(empty, count == manifest.kinds(kind.ordinal).count, Refusal.ManifestMismatch)
      } *> page.next.fold(IO.unit)(c => IO.defer(read(Some(c)))) }
      read(None).map(_ => count)
    }
    def keep(r: Record): Unit = { census.keep(r); records += r }
    def emptyGenerations: IO[Unit] = {
      val kind = Logical.Generation
      val empty = new EmptyGenerationCensus(workBytes)
      val observed = new KindAccumulator(kind)
      walk(kind) { g => empty.observe(g); observed.add(g) } *> IO {
        check(Key(kind, Vector.empty), observed.finish() == manifest.kinds(kind.ordinal), Refusal.ManifestMismatch)
      }
    }
    val walked = for {
      pieces <- walk(Logical.Piece)(keep)
      links <- walk(Logical.PieceLink)(keep)
      _ <- if (pieces > 0L) parentKinds.traverse_(k => walk(k)(keep))
        else if (links == 0L) emptyGenerations else IO.unit
    } yield ()
    walked *> source.requireUnchanged *> IO {
      val directory = new Directory(records.result())
      directory.prove()
      new ClickHouseTransfer.FrozenPlan {
        private val sized = ClickHouseTransferRows.SizedStage
        def cost(row: Record, in: FrozenRecord): IO[Cost] = row match {
          case p: Record.Piece => Rows.frozen(p, in).map { j =>
            val k = key(p)
            val par = directory.parent(p.id.origin, k)
            val width = directory.width(par, k)
            checkVector(p, width)
            val c = Rows.chunk(k, p.id.id, par.session, j)
            val link = directory.link(p)
            val at = directory.message(p, link, c, par)
            val native = Rows.insertion(p.id.ordinal, stored(c), c, link.passageOrdinal, at)
            val proof = Rows.product(k, par.origin, par.session, par.owner, p.id.ordinal, j.noSpaces, Generations.words(c),
              chronicle.ReadBudget.bytes(Json.obj("value" -> j)).toString, s"${link.passageOrdinal} $at", p.vector)
            check(k, proof.link == link && encode(proof.piece) == encode(p), Refusal.InvalidPosting)
            val parts = inserts(p, par.owner, par.session.toString, native, width)
            val batchRow = batch(par, p.id.ordinal, sized, if (parts.size == 2) sized else "")
            val reference = utf8(s"${batchRow.kind}:${batchRow.key}").size
            val prices = parts.map { i =>
              val (content, frames, chars) = ClickHouseTransferPromotion.evidence(i)
              InsertCost(i.table, i.namespace, i.source, i.rows.size, chars, content.length, frames.head.length, reference)
            }
            val control = Vector(batchRow) ++ directory.scope(par).map(PubRow.row) ++ releaseLink(key(link))
            Cost(control.size.toLong, control.iterator.map(Measure.of).sum, control.map(RawFiles.maxControlLine).max,
              prices.iterator.map(_.rows.toLong).sum, prices.iterator.map(_.characters).sum, prices, 0, Set.empty, additionalConsumed = 1)
          }
          case _: Record.PieceLink => IO.pure(emptyCost)
          case _ => IO.delay(refuse(key(row), Refusal.InvalidRecord))
        }
      }
    }
  }

  def validate(stage: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = {
    check(key(row), position.isEmpty, Refusal.InvalidCursor)
    Rows.stage(row)
    None
  }
  def coverage(stage: StageView, position: Option[Bytes]): Option[Bytes] = {
    check(First, position.isEmpty, Refusal.InvalidCursor)
    val limit = stage.bounds.bytes.min(workBytes)
    val census = new Census(limit)
    def walk(kind: Logical)(observe: Record => Unit): Unit = {
      var last = Option.empty[Key]
      var at = stage.next(kind, Vector.empty, last)
      while (at.nonEmpty) {
        val row = at.get
        val k = key(row)
        check(k, row.kind == kind && last.forall(keyOrder.lt(_, k)), Refusal.InvalidCursor)
        observe(row)
        last = Some(k)
        at = stage.next(kind, Vector.empty, last)
      }
    }
    def collect(kind: Logical): Vector[Record] = {
      val out = Vector.newBuilder[Record]
      walk(kind) { r => census.keep(r); out += r }
      out.result()
    }
    val pieces = collect(Logical.Piece)
    val links = collect(Logical.PieceLink)
    val parents = if (pieces.nonEmpty) parentKinds.flatMap(collect) else {
      if (links.isEmpty) {
        val empty = new EmptyGenerationCensus(limit)
        walk(Logical.Generation)(empty.observe)
      }
      Vector.empty
    }
    val d = new Directory(pieces ++ links ++ parents)
    d.prove()
    pieces.foreach {
      case p: Record.Piece =>
        val k = key(p)
        val parent = d.parent(p.id.origin, k)
        val link = d.link(p)
        val j = Rows.staged(p, stage)
        val c = Rows.chunk(k, p.id.id, parent.session, j)
        d.message(p, link, c, parent)
        checkVector(p, d.width(parent, k))
        check(k, p.legacySearch.forall(_.postings == Rows.evidence(k, p.id, parent.owner, parent.session, Generations.words(c))), Refusal.InvalidPosting)
        check(key(link), stage.get(Link.PieceId(p.id.origin, p.id.id)).contains(p) &&
          stage.get(Link.PassageAt(link.origin, link.passageOrdinal)).exists {
            case pass: Record.Passage => pass.origin == link.origin && pass.position == link.passageOrdinal
            case _ => false
          }, Refusal.MissingLink)
      case other => refuse(key(other), Refusal.InvalidRecord)
    }
    None
  }

  def promote(unit: ReadView, stage: StageView, row: Record, position: Option[Bytes]): Promotion = {
    val k = key(row)
    check(k, position.isEmpty, Refusal.InvalidCursor)
    row match {
      case p: Record.Piece =>
        val l = Rows.linkKey(p)
        val link = stage.get(Link.Exact(l)) match {
          case Some(l: Record.PieceLink) => l
          case _ => refuse(l, Refusal.MissingLink)
        }
        val j = Rows.staged(p, stage)
        val session = j.hcursor.get[java.util.UUID]("sessionId").getOrElse(refuse(k, Refusal.InvalidBytes))
        val parent = Read.parent(unit, session, p.id.origin, k)
        val width = Read.width(unit, parent, k)
        checkVector(p, width)
        val c = Rows.chunk(k, p.id.id, parent.session, j)
        val at = Read.locate(unit, parent, k, c, link.passageOrdinal)
        val plans = inserts(p, parent.owner, session.toString, Rows.insertion(p.id.ordinal, stored(c), c, link.passageOrdinal, at), width)
        def name(piece: String, vectors: String) = BatchRow.row(StoredBatch(parent.g.lineage, chronicle.GenerationRows.Kind.Piece, p.id.origin,
          p.id.ordinal, piece, vectors, (0, p.id.ordinal.toLong), (0, p.id.ordinal.toLong + 1L), 0, 1L))
        Promotion(plans, (out, ack) => {
          check(k, ack.map(a => (a.table, a.namespace, a.source)) == plans.map(i => (i.table, i.namespace, i.source)), Refusal.InvalidBytes)
          val b = name(ack.head.id, ack.lift(1).fold("")(_.id))
          check(k, out.get(b.kind, b.key).isEmpty, Refusal.Duplicate)
          out.put(b)
          Read.scope(out, parent, k).foreach { (head, scope) =>
            val runs = Read.runs(out, head, k)
            if (runs != scope.runs) out.put(PubRow.row(scope.copy(runs = runs)))
          }
        }, None, Vector(l))
      case _ => refuse(k, Refusal.MissingLink) // Each link must have been consumed with its piece.
    }
  }

  def page(unit: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], requested: Bounds): Page = {
    val empty = Key(kind, Vector.empty)
    Read.fixed(unit, at, empty, parents)
    val last = after.map { c => c.check(kind, at.snapshot); c.position match {
      case CursorPosition.Keyset(k) => k
      case _ => refuse(empty, Refusal.InvalidCursor)
    }}
    val all = Read.products(unit, workBytes).map(p => if (kind == Logical.Piece) p.piece else p.link).sortBy(key)(using keyOrder)
    check(empty, last.forall(k => all.exists(r => key(r) == k)), Refusal.InvalidCursor)
    val remaining = all.filter(r => last.forall(keyOrder.lt(_, key(r))))
    var room = requested.bytes
    var count = 0
    while (count < remaining.size && count < requested.records && encode(remaining(count)).size <= room) {
      room -= encode(remaining(count)).size
      count += 1
    }
    check(empty, remaining.isEmpty || count > 0, Refusal.Limit)
    val result = remaining.take(count)
    Page(result, Option.when(count < remaining.size)(Cursor(kind, at.snapshot, CursorPosition.Keyset(key(result.last)))))
  }
  def productBlock(unit: ReadView, at: ExportWitness.Target, o: BlockObligation, offset: Long): Bytes = {
    val k = o.parent
    Read.fixed(unit, at, k, parents)
    check(k, k.kind == Logical.Piece && o.binding == at.reservation.binding && o.field == ValueField.Payload &&
      offset >= 0L && offset < o.ref.length && offset % BlockBytes == 0L, Refusal.InvalidBytes)
    val p = Read.products(unit, workBytes).find(p => key(p.piece) == k).getOrElse(refuse(k, Refusal.MissingLink))
    check(k, ImportClosure.obligations(o.binding, p.piece).contains(o), Refusal.InvalidBytes)
    p.windows.slice(offset.toInt, (offset + BlockBytes).min(o.ref.length).toInt)
  }
  def checkProducts(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], requested: Bounds): Option[Bytes] = {
    Read.fixed(unit, at, First, parents)
    check(First, after.isEmpty, Refusal.InvalidCursor)
    Read.products(unit, workBytes)
    None
  }
}

private[clickhouse] object ClickHouseTransferPublicationPieces {
  /** The Files entrance: `parents` is built for the selected directory placement and reservation. */
  def files(declaration: ArchiveDeclaration, config: EngineConfig, bounds: Bounds,
      parents: ClickHouseTransferArchiveParents): ClickHouseTransferPublicationPieces =
    new ClickHouseTransferPublicationPieces(declaration, config, bounds, Some(parents))
}
