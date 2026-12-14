package chronicle.storage.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import io.circe.Json
import ponygirls.clickhouse.{EngineConfig, ReadView, StagedTable}
import java.util.UUID

/** Own payload rows only. Generation/interval addresses and source ownership come from each phase's independent
  * witnessed parents: frozen rows, restored frames, then installed products. Two entrances: `new` serves a database
  * archive and refuses a directory reservation; [[ClickHouseTransferPublicationPayload.files]] takes the parents of the
  * ONE selected directory placement and reservation, and also identifies each published revision through them. */
private[clickhouse] final class ClickHouseTransferPublicationPayload private (config: EngineConfig, bounds: Bounds,
    parents: Option[ClickHouseTransferArchiveParents]) extends ClickHouseTransfer.FrozenAdmission {
  def this(config: EngineConfig, bounds: Bounds) = this(config, bounds, None)
  import ClickHouseTransferArchiveValues.{check, refuse}
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferPublicationPayloadRows as Rows
  import ClickHouseTransferPublicationPayloadProof.*
  import ClickHouseTransferPublicationPayloadRead as Read
  import ClickHouseTransferRows.SizedStage

  val family = FamilyOrder.Publication
  val kinds = Rows.kinds
  val tables: Vector[StagedTable] = Rows.lanes.map((k, _) => Rows.table(k))
  val groups = Map.empty[Logical, GroupLimit]
  private val logicalKinds = Vector(Logical.Generation, Logical.Interval) ++ Rows.lanes.map(_._1)
  private val inverseStep = Vector(1.toByte)
  private val admittingBytes = bounds.bytes.min(ponygirls.clickhouse.ReadLimits.of(config.maxAnswerBytes).answerBytes)

  private def fixed(unit: ReadView, at: ExportWitness.Target, k: Key): Unit =
    parents.fold(Read.fixed(unit, at, k))(Read.fixed(unit, at, k, _))

  def stage(row: Record): NativeRow = Rows.stage(row)
  def restore(kind: Logical, native: Json): Record = Rows.restore(kind, native)
  def cost(row: Record, source: FrozenRecord): IO[Cost] = IO.raiseError(TransferFailure(Refusal.NotImporting, Some(row.kind), Some(rangeOf(key(row)))))

  private def src(session: UUID): Key = Key(Logical.Source, Vector(Part.Id(session)))
  private def rev(p: Pin): Key = Key(Logical.Revision, Vector(Part.Id(p.session), Part.Num(p.revision)))
  private def sourceOf(p: Pin, r: Record): Record.Source = r match {
    case s: Record.Source if s.session == p.session && s.revision >= p.revision && !s.tombstone => s
    case _ => refuse(p.key, Refusal.MissingLink)
  }
  private def atOrigin(pins: Map[UUID, Pin], row: Record): Pin = {
    val p = pins.getOrElse(Rows.origin(row), refuse(key(row), Refusal.MissingLink))
    check(key(row), !p.retired, Refusal.MissingLink)
    p
  }
  private def batch(p: Pin, row: Record, ordinal: Int, stage: String): ponygirls.clickhouse.Row = {
    val lo = Rows.point(row, ordinal)
    // Every authored row is held at its own version. Its resolved dense coordinates fit the admitted
    // cardinality, so the pair fits a Batch key injectively (including span ordinals that restart).
    check(key(row), lo._1 >= 0 && lo._1 < CensusRows && lo._2 >= 0 && lo._2 < CensusRows, Refusal.Limit)
    val n = lo._1 * CensusRows + lo._2.toInt
    BatchRow.row(StoredBatch(p.lineage, Rows.lane(row.kind), p.id, n, stage, "", lo, Points.after(lo), 0, 1L))
  }
  private def insertion(p: Pin, owner: String, row: Record, ordinal: Int, closed: Option[Rows.Closed]): ProductInsert =
    ProductInsert(Rows.table(row.kind), owner, p.session.toString, Vector(Rows.insertion(row, ordinal, closed)))

  def admitFrozen(source: ExportView, manifest: SealedManifest): IO[ClickHouseTransfer.FrozenPlan] = IO.defer {
    val census = new Census(admittingBytes)
    def walk(kind: Logical)(accept: Record => Unit): IO[Unit] = {
      var count = 0L
      def read(after: Option[Cursor]): IO[Unit] = source.page(kind, after).flatMap { page =>
        IO {
          check(Key(kind, Vector.empty), page.records.size <= bounds.records, Refusal.Limit)
          page.records.foreach { r => check(key(r), r.kind == kind); accept(r) }
          page.check(kind, after, source.witness.snapshot, bounds)
          count = Math.addExact(count, page.records.size.toLong)
          if (page.next.isEmpty) check(Key(kind, Vector.empty), count == manifest.kinds(kind.ordinal).count, Refusal.ManifestMismatch)
        } *> page.next.fold(IO.unit)(next => IO.defer(read(Some(next))))
      }
      read(None)
    }
    val captured = Vector.newBuilder[Record]
    def keep(r: Record): Unit = { census.record(r); captured += r }
    logicalKinds.traverse_(kind => walk(kind)(keep)).flatMap { _ =>
      val all = captured.result()
      val g = all.collect { case r: Record.Generation => pin(r) }
      val i = all.collect { case r: Record.Interval if payloadInterval(r) => r }
      val directory = new Directory(g, i, all.filter(r => kinds(r.kind)))
      val live = g.filterNot(_.retired)
      val sourceKeys = live.iterator.map(p => src(p.session)).toSet
      val revisionKeys = live.iterator.map(rev).toSet
      val found = scala.collection.mutable.Map.empty[Key, Record]
      def needed(keys: Set[Key])(row: Record): Unit = if (keys(key(row))) {
        check(key(row), !found.contains(key(row)), Refusal.Duplicate)
        census.record(row); found(key(row)) = row
      }
      directory.prove(None)
      // Match the exact set from the two parent kinds even when the publication lanes contain no rows.
      val parents = if (live.isEmpty) IO.unit else walk(Logical.Source)(needed(sourceKeys)) *> walk(Logical.Revision)(needed(revisionKeys))
      parents *> source.requireUnchanged *> IO {
        val owners = live.map { p =>
          check(p.key, found.contains(rev(p)), Refusal.MissingLink)
          p.id -> sourceOf(p, found.getOrElse(src(p.session), refuse(p.key, Refusal.MissingLink))).owner
        }.toMap
        new ClickHouseTransfer.FrozenPlan {
          private val descriptions = scala.collection.mutable.Map.empty[Key, chronicle.api.PassageInfo]
          override def finish: IO[Unit] = IO(directory.prove(Some(descriptions.toMap)))
          private val native = scala.collection.mutable.Map.empty[Logical, (Int, Long)]
          def cost(row: Record, input: FrozenRecord): IO[Cost] = IO.defer {
            val k = key(row)
            val p = atOrigin(directory.byId, row)
            val ordinal = directory.ordinal(row)
            val closed = row match {
              case r: Record.Passage => Rows.frozen(r, input).map(Some(_))
              case _ => IO.pure(None)
            }
            closed.map { body =>
              body.foreach(b => descriptions(k) = b.info)
              val insert = insertion(p, owners(p.id), row, ordinal, body)
              val physical = insert.rows.head
              // Admit the actual receiving representation, not just its portable value size. The native reader
              // loads and orders a whole kind regardless of the record count a caller requests.
              val raw = Read.weight(physical) + RawFiles.StageWidthPlaceholder.length
              val (n, used) = native.getOrElse(row.kind, (0, 0L))
              check(k, n < PhysicalStageRows && raw <= Read.room(config.maxAnswerBytes, admittingBytes, n + 1) - used, Refusal.Limit)
              native(row.kind) = (n + 1, used + raw)
              check(k, encode(Rows.product(k, p.id, physical).record) == encode(row), Refusal.InvalidBytes)
              val (content, frames, chars) = ClickHouseTransferPromotion.evidence(insert)
              val b = batch(p, row, ordinal, SizedStage)
              val ref = utf8(b.kind + ":" + b.key).size
              check(k, RawFiles.maxControlLine(b) <= config.units.rowJson, Refusal.Limit)
              val staged = InsertCost(insert.table, insert.namespace, insert.source, 1, chars, content.length, frames.head.length, ref)
              Cost(1L, Measure.of(b), RawFiles.maxControlLine(b), 1L, chars, Vector(staged), inverseStep.size, Set.empty, 0)
            }
          }
        }
      }
    }
  }

  def validate(stage: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = {
    val k = key(row)
    Rows.shape(row)
    row match {
      case p: Record.Passage =>
        val separate = values(p).exists(_._2.isInstanceOf[Value.Blocked])
        if (separate && position.isEmpty) Some(inverseStep)
        else {
          check(k, position == Option.when(separate)(inverseStep), Refusal.InvalidCursor)
          Rows.staged(p, stage)
          None
        }
      case _ => check(k, position.isEmpty, Refusal.InvalidCursor); None
    }
  }
  def coverage(stage: StageView, position: Option[Bytes]): Option[Bytes] = {
    check(PublicationKey, position.isEmpty, Refusal.InvalidCursor)
    val census = new Census(admittingBytes.min(stage.bounds.bytes))
    def walk(kind: Logical): Vector[Record] = {
      val out = Vector.newBuilder[Record]
      var before = Option.empty[Key]
      var next = stage.next(kind, Vector.empty, before)
      while (next.nonEmpty) {
        val r = next.get
        val k = key(r)
        check(k, r.kind == kind && before.forall(keyOrder.lt(_, k)), Refusal.InvalidCursor)
        census.record(r); out += r; before = Some(k)
        next = stage.next(kind, Vector.empty, before)
      }
      out.result()
    }
    val g = walk(Logical.Generation).map(r => pin(r.asInstanceOf[Record.Generation]))
    val i = walk(Logical.Interval).collect { case r: Record.Interval if payloadInterval(r) => r }
    val rows = Rows.lanes.flatMap((kind, _) => walk(kind))
    val d = new Directory(g, i, rows)
    val descriptions = rows.collect { case r: Record.Passage => key(r) -> Rows.stagedDescription(r, stage) }.toMap
    d.prove(Some(descriptions))
    val found = scala.collection.mutable.Map.empty[Key, Record]
    def parent(k: Key): Record = found.getOrElseUpdate(k, {
      val r = stage.get(Link.Exact(k)).getOrElse(refuse(k, Refusal.MissingLink))
      census.record(r)
      r
    })
    g.filterNot(_.retired).foreach { p => sourceOf(p, parent(src(p.session))); parent(rev(p)) }
    None
  }

  def promote(unit: ReadView, stage: StageView, row: Record, position: Option[Bytes]): Promotion = {
    val k = key(row)
    check(k, position.isEmpty, Refusal.InvalidCursor)
    val p = atOrigin(pins(Read.generations(unit, k, admittingBytes)), row)
    val owner = Read.owner(unit, p, k)
    val (ordinal, closed) = row match {
      case s: Record.Span => (Read.passageOrdinal(unit, p, owner, s, admittingBytes), None)
      case pass: Record.Passage => (0, Some(Rows.staged(pass, stage)))
      case _ => (0, None)
    }
    val planned = batch(p, row, ordinal, SizedStage)
    val insert = insertion(p, owner, row, ordinal, closed)
    Promotion(Vector(insert), (out, acknowledged) => acknowledged match {
      case Vector(a) if a.table == insert.table && a.namespace == owner && a.source == p.session.toString =>
        check(k, out.get(planned.kind, planned.key).isEmpty, Refusal.Duplicate)
        out.put(batch(p, row, ordinal, a.id))
      case _ => refuse(k, Refusal.InvalidBytes)
    }, None, Vector.empty)
  }

  private def cursor(kind: Logical, at: ExportWitness.Target, after: Option[Cursor]): Option[Key] = after.map { c =>
    c.check(kind, at.snapshot)
    c.position match {
      case CursorPosition.Keyset(last) => last
      case _ => refuse(Key(kind, Vector.empty), Refusal.InvalidCursor)
    }
  }
  def page(unit: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], requested: Bounds): Page = {
    val last = cursor(kind, at, after)
    val anchor = last.getOrElse(Key(kind, Vector.empty))
    fixed(unit, at, anchor)
    val actual = Read.products(unit, kind, last, admittingBytes)
    check(anchor, last.forall(k => actual.exists(p => key(p.record) == k)), Refusal.InvalidCursor)
    val rows = actual.iterator.map(_.record).filter(r => last.forall(keyOrder.lt(_, key(r))))
    val out = Vector.newBuilder[Record]
    var room = requested.bytes
    var count = 0
    var stopped = false
    while (!stopped && count < requested.records && rows.hasNext) {
      val r = rows.next()
      val bytes = encode(r).size
      if (bytes <= room) { out += r; room -= bytes; count += 1 }
      else { check(key(r), count > 0, Refusal.Limit); stopped = true }
    }
    val answer = out.result()
    Page(answer, Option.when(stopped || rows.hasNext)(Cursor(kind, at.snapshot, CursorPosition.Keyset(key(answer.last)))))
  }
  def productBlock(unit: ReadView, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes = {
    val k = obligation.parent
    fixed(unit, at, k)
    check(k, k.kind == Logical.Passage && obligation.binding == at.reservation.binding && offset >= 0 && offset < obligation.ref.length && offset % BlockBytes == 0,
      Refusal.InvalidBytes)
    val product = Read.products(unit, k.kind, Some(k), admittingBytes).find(p => key(p.record) == k).getOrElse(refuse(k, Refusal.MissingLink))
    val live = ImportClosure.obligations(at.reservation.binding, product.record)
    check(k, live.contains(obligation), Refusal.InvalidBytes)
    val bytes = product.windows.getOrElse(obligation.field, refuse(k, Refusal.InvalidBytes))
    bytes.slice(offset.toInt, (offset + BlockBytes).min(obligation.ref.length).toInt)
  }
  def checkProducts(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], requested: Bounds): Option[Bytes] = {
    fixed(unit, at, PublicationKey)
    check(PublicationKey, after.isEmpty, Refusal.InvalidCursor)
    parents.fold(Read.prove(unit, admittingBytes))(Read.prove(unit, admittingBytes, _))
    None
  }
}

private[clickhouse] object ClickHouseTransferPublicationPayload {
  /** The Files entrance: `parents` is built for the selected directory placement and reservation. */
  def files(config: EngineConfig, bounds: Bounds, parents: ClickHouseTransferArchiveParents): ClickHouseTransferPublicationPayload =
    new ClickHouseTransferPublicationPayload(config, bounds, Some(parents))
}
