package chronicle.storage.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import chronicle.AnnotationAttempts
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.{EngineConfig, ReadLimits, ReadView, Row}

private[clickhouse] final class ClickHouseTransferWorkAccepted(config: EngineConfig, bounds: Bounds)
    extends ClickHouseTransfer.FrozenAdmission {
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferWorkAcceptedRows.*
  import ClickHouseTransferWorkAcceptedRead as Read
  import ClickHouseTransferWorkAcceptedValues as Values
  import ClickHouseTransferRows.{Checked, SizedStage}

  val family = FamilyOrder.Work
  val kinds = ClickHouseTransferWorkAcceptedRows.kinds
  val tables = Vector(ChronicleTables.Values)
  val groups = Map(Logical.Attempt -> GroupLimit(4, AnnotationAttempts.reservationLimit, Read.RowBytes.toLong))
  private val coverageBytes = 256
  private val singleFocus = 1 // additional product/scratch reads must not be packed with other focuses

  def stage(row: Record): NativeRow = ClickHouseTransferWorkAcceptedRows.encode(row)
  def restore(kind: Logical, native: Json): Record = decode(kind, native)
  def cost(row: Record, input: FrozenRecord): IO[Cost] = IO.defer(refuse(Refusal.NotReady, key(row)))

  private def frame(r: Record, snapshot: Digest): ClickHouseTransferStage.Prepared = ClickHouseTransferStage.prepare(r, snapshot, _ => this)
  private def cursor(snapshot: Digest, k: Key): Cursor = Cursor(k.kind, snapshot, CursorPosition.Keyset(k))
  private def findId(input: ExportView, kind: Logical, id: UUID): IO[Option[Record]] = {
    val previous = if (id.getLeastSignificantBits != 0L) Some(new UUID(id.getMostSignificantBits, id.getLeastSignificantBits - 1L))
      else Option.when(id.getMostSignificantBits != 0L)(new UUID(id.getMostSignificantBits - 1L, -1L))
    val at = previous.map(p => cursor(input.witness.snapshot, Key(kind, Vector(Part.Id(p)))))
    input.page(kind, at).map { pg =>
      pg.check(kind, at, input.witness.snapshot, bounds)
      pg.records.headOption.filter(r => key(r) == Key(kind, Vector(Part.Id(id))))
    }
  }
  def admitFrozen(source: ExportView, manifest: SealedManifest): IO[ClickHouseTransfer.FrozenPlan] = IO.defer {
    val plan = new Plan(source)
    // Partials precede their markers on the wire. Retain the bounded marker directory, not value windows.
    val summary = new KindAccumulator(Logical.ActiveChain)
    def walk(after: Option[Cursor]): IO[Unit] = source.page(Logical.ActiveChain, after).flatMap { page =>
      IO {
        page.check(Logical.ActiveChain, after, source.witness.snapshot, bounds)
        page.records.foreach { r => plan.marker(r.asInstanceOf[Record.ActiveChain]); summary.add(r) }
      } *> page.next.fold(IO.unit)(c => IO.defer(walk(Some(c))))
    }
    walk(None) *> IO {
      if (summary.finish() != manifest.kinds(Logical.ActiveChain.ordinal)) throw TransferFailure(Refusal.ManifestMismatch, Some(Logical.ActiveChain))
      plan
    }
  }

  private def product(r: Record, j: Holder, value: Option[(String, Int)], active: Option[Record.ActiveChain]): Vector[Row] = {
    val k = key(r)
    def staged = value.getOrElse(refuse(Refusal.InvalidBytes, k))
    r match {
      case r: Record.Continuation => Vector(continued(r, j.source))
      case r: Record.Checkpoint =>
        val (name, count) = staged
        demand(r.contentHash.forall(h => h.nonEmpty && Keys.fits(h)) && Keys.fits(j.profile), Refusal.InvalidRecord, k)
        val c = owned(r, name, count)
        Vector(CkptRow.row(c)) ++ c.content.map(j.posting(c, _))
      case r: Record.CheckpointRef => Vector(CkRefRow.row(reference(r)))
      case r: Record.Attempt => Vector(AttRow.row(attempt(r)))
      case r: Record.Partial =>
        val (name, count) = staged
        Vector(window(r.window, Some(kept(r, name, count)), active.getOrElse(refuse(Refusal.MissingLink, k)).chain))
      case r: Record.ActiveChain => Vector(window(r.window, None, r.chain))
      case _ => refuse(Refusal.InvalidRecord, k)
    }
  }

  private final class Plan(source: ExportView) extends ClickHouseTransfer.FrozenPlan {
    private val snapshot = source.witness.snapshot
    private var jobs = Map.empty[UUID, (Record.Job, Holder)]
    private var jobBytes = 0L
    private var markerFrame = 0L
    private var marks = Map.empty[Key, Record.ActiveChain]
    private var coInstalled = Set.empty[Key]
    private var checkpoints = Map.empty[Key, (StoredCheckpoint, Holder, Long)]
    private var attempts = Map.empty[AttemptWindow, Vector[Record.Attempt]]
    private var nativeCounts = Map.empty[String, (Int, Long, Long)]
    private var prefixCounts = Map.empty[(String, String), Int]

    def marker(row: Record.ActiveChain): Unit = {
      val k = key(row)
      demand(marks.size < Read.CensusRows, Refusal.Limit, k)
      markerFrame = markerFrame.max(frame(row, snapshot).frameBytes)
      marks = marks.updated(k, row)
    }
    private def findJob(id: UUID, k: Key): IO[(Record.Job, Holder)] = jobs.get(id).fold {
      findId(source, Logical.Job, id).flatMap {
        case Some(j: Record.Job) => findId(source, Logical.Source, j.revision.session).map {
          case Some(s: Record.Source) =>
            val bytes = chronicle.storage.transfer.Manifest.encode(j).size.toLong + utf8(s.owner).size + Measure.HeaderBytes
            demand(bytes <= Read.RowBytes && bytes <= Read.CensusBytes - jobBytes, Refusal.Limit, k)
            val binding = holder(j, s.owner)
            val nativeBytes = Measure.of(JobRows.rows(checked(k)(planJob(j, binding))).head)
            demand(nativeBytes <= Read.RowBytes && nativeBytes <= ReadLimits.of(config.maxAnswerBytes).answerBytes, Refusal.Limit, k)
            jobBytes += bytes
            val result = (j, binding); jobs = jobs.updated(id, result); result
          case _ => refuse(Refusal.MissingLink, k)
        }
        case _ => IO.raiseError(TransferFailure(Refusal.MissingLink, Some(k.kind), Some(rangeOf(k))))
      }
    }(IO.pure)

    private def census(row: Row, k: Key): Unit = {
      val (n, bytes, addresses) = nativeCounts.getOrElse(row.kind, (0, 0L, 0L))
      val weight = Measure.of(row); val address = Measure.deletion(row.kind, row.key)
      demand(n < Read.CensusRows && weight <= Read.RowBytes && weight <= ReadLimits.of(config.maxAnswerBytes).answerBytes &&
        bytes + weight <= Read.CensusBytes && addresses + address <= ReadLimits.of(config.maxAnswerBytes).answerBytes, Refusal.Limit, k)
      nativeCounts = nativeCounts.updated(row.kind, (n + 1, bytes + weight, addresses + address))
    }
    private def prefix(kind: Kind, prefix: String, k: Key): Unit = {
      val address = kind.name -> prefix
      val count = prefixCounts.getOrElse(address, 0)
      demand(count < Read.PrefixRows, Refusal.Limit, k)
      prefixCounts = prefixCounts.updated(address, count + 1)
    }
    private def planJob(row: Record.Job, j: Holder): StoredJob = {
      // Neither timestamp nor target epoch changes when kept is set. Use the maximum width of their native integers.
      val widest = Long.MinValue
      StoredJob(row.job, j.source, j.owner, j.revision, j.profile, chronicle.api.JobState.parse(row.state.toString).get, row.fence, row.run, row.attempts,
        row.holdUntil.map(_ => widest), row.error, row.failureStage, row.completedWindows, row.totalWindows, row.indexingEpoch,
        widest, row.waitingSince.map(_ => JobWait.fromMicros(widest)), row.bulk, row.transientFailures, row.retryEpoch, kept = true)
    }
    private def price(r: Record, focusFrame: Long, j: Record.Job, binding: Holder, active: Option[Record.ActiveChain], text: Option[String]): Cost = {
      val k = key(r)
      val sibling = active.toVector.map(frame(_, snapshot))
      def readCharge(r: Record): Unit = {
        def base64(n: Long) = (n + 2L) / 3L * 4L
        var left = bounds.bytes - focusFrame - sibling.iterator.map(_.frameBytes * 2L).sum
        ClickHouseTransferStage.obligationsAt(snapshot, r).foreach { o =>
          for (offset <- 0L until o.ref.length by BlockBytes.toLong) {
            val marker = Vector(0.toByte)
            val template = frame(Record.ValueBlock(k, o.field, offset, marker), snapshot).frameBytes
            left -= 2L * (template - base64(marker.size) + base64((o.ref.length - offset).min(BlockBytes)))
          }
        }
        demand(left >= 0L, Refusal.Limit, k)
      }
      readCharge(r)
      val insert = text.map(Values.insert(_, binding))
      val rows = product(r, binding, insert.map(p => SizedStage -> p.rows.size), active)
      rows.foreach(census(_, k))
      val jobRows = if (r.kind == Logical.Partial || r.kind == Logical.ActiveChain) {
        val planned = checked(k)(planJob(j, binding))
        val rows = JobRows.rows(planned)
        demand(Measure.of(rows.head) <= Read.RowBytes, Refusal.Limit, k)
        if (planned.unfinished) rows :+ JobRows.queue(planned)
        else rows :+ Row(ChronicleKinds.JobQ.name, ChronicleKinds.JobQ.key(j.job), "", ponygirls.clickhouse.Columns.empty)
      } else Nil
      val erased = sibling.flatMap { p =>
        val loc = ClickHouseTransferStage.locators(p, "0" * 41, 0, snapshot, p.frameBytes)
        val checks = ClickHouseTransferStage.alias(Link.Exact(key(p.row)))
        loc.map(row => Measure.deletion(row.kind, row.key)) ++ Vector(Measure.deletion(Checked, checks),
          Measure.deletion(ClickHouseTransferRows.Named, "0" * 41), Measure.deletion(ClickHouseTransferRows.Remaining, "0" * 41))
      }
      val declaration = insert.toVector.map { p =>
        val (all, frames, chars) = ClickHouseTransferPromotion.evidence(p)
        val head = rows.head
        val size = utf8(text.get).size
        demand(p.rows.size <= Values.MaxRows && size <= (config.maxAnswerBytes - p.rows.size * 128L) / 6L, Refusal.Limit, k)
        InsertCost(p.table, p.namespace, p.source, p.rows.size, chars, all.length, frames.map(_.length).max,
          utf8(head.kind + ":" + head.key).size)
      }
      val writes = rows ++ jobRows
      Cost(writes.size + erased.size, writes.iterator.map(Measure.of).sum + erased.sum,
        writes.iterator.map(RawFiles.maxControlLine).maxOption.getOrElse(0L), declaration.iterator.map(_.rows.toLong).sum,
        declaration.iterator.map(_.characters).sum, declaration, if (r.kind == Logical.ActiveChain) coverageBytes else singleFocus,
        Set.empty, sibling.size)
    }
    def cost(row: Record, input: FrozenRecord): IO[Cost] = IO.defer {
      val k = key(row)
      demand(input.source.witness.snapshot == snapshot, Refusal.SourceChanged, k)
      val id = run(row).job
      lazy val focusFrame = frame(row, snapshot).frameBytes
      if (!coInstalled(k)) {
        def preCap(kind: Kind): Unit = demand(nativeCounts.get(kind.name).forall(_._1 < Read.CensusRows), Refusal.Limit, k)
        preCap(native(k.kind))
        row match {
          case c: Record.Checkpoint if c.contentHash.nonEmpty => preCap(CkHashRow.kind)
          case _ => ()
        }
      }
      for {
        held <- findJob(id, k)
        (j, binding) = held
        marker <- IO {
          row match {
            case p: Record.Partial =>
              val m = marks.getOrElse(k.copy(kind = Logical.ActiveChain), refuse(Refusal.MissingLink, k))
              demand(focusFrame + markerFrame <= bounds.bytes, Refusal.Limit, k)
              checkPartial(p, m, attempts.getOrElse(p.window, Vector.empty), binding)
              coInstalled += key(m)
              Some(m)
            case _ => None
          }
        }
        text <- if (values(row).isEmpty) IO.pure(None) else Values.frozen(row, input, bounds.bytes).map(Some(_))
      } yield {
        text.foreach(Values.verify(row, _))
        row match {
          case c: Record.Checkpoint =>
            val held = owned(c, SizedStage, 0)
            c.contentHash.foreach(h => prefix(CkHashRow.kind, checked(k)(CkHashRow.kind.prefix(binding.source, binding.profile, h)), k))
            checkpoints = checkpoints.updated(k, (held, binding, focusFrame))
          case c: Record.CheckpointRef =>
            demand(!checkpoints.contains(k.copy(kind = Logical.Checkpoint)), Refusal.Duplicate, k)
            val (donor, other, bytes) = checkpoints.getOrElse(checkpoint(c.source), refuse(Refusal.MissingLink, k))
            checkReference(c, binding, donor, other)
            demand(focusFrame + bytes <= bounds.bytes, Refusal.Limit, k)
          case a: Record.Attempt =>
            val table = AttRow.kind
            prefix(table, table.prefix(a.window.run.job, a.window.run.run), k)
            val rows = attempts.getOrElse(a.window, Vector.empty) :+ a
            checkLedger(rows, a.window, binding, k); attempts = attempts.updated(a.window, rows)
          case m: Record.ActiveChain => demand(binding.admitsEpoch(m.window), Refusal.InvalidRecord, k)
          case _ => ()
        }
        if (coInstalled(k)) Cost(0, 0, 0, 0, 0, Vector.empty, coverageBytes, Set.empty, 0)
        else price(row, focusFrame, j, binding, marker, text)
      }
    }.adaptError { case e: TransferFailure if e.range.isEmpty => e.copy(kind = Some(row.kind), range = Some(rangeOf(key(row)))) }
  }

  private def marker(view: StageView, k: Key): Record.ActiveChain = view.get(Link.Exact(k.copy(kind = Logical.ActiveChain))) match {
    case Some(r: Record.ActiveChain) => r
    case _ => refuse(Refusal.MissingLink, k)
  }
  def validate(view: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = {
    val k = key(row)
    demand(position.isEmpty, Refusal.InvalidCursor, k)
    row match {
      case a: Record.Attempt if a.attempt == 1 =>
        val group = view.group(Logical.Attempt, k.parts.dropRight(1)).map(_.asInstanceOf[Record.Attempt])
        checkDensity(group, a.window, k)
      case r: Record.CheckpointRef => view.get(Link.Exact(checkpoint(r.source))) match {
        case Some(c: Record.Checkpoint) =>
          demand(r.source == c.id && r.id.stage == c.id.stage && r.outputHash == c.outputHash, Refusal.MissingLink, k)
        case _ => refuse(Refusal.MissingLink, k)
      }
      case r: Record.Partial =>
        val m = marker(view, k)
        demand(m.chain.forall(_ == r.chain), Refusal.InvalidRecord, k)
      case _ => ()
    }
    None
  }
  def coverage(view: StageView, position: Option[Bytes]): Option[Bytes] = {
    val last = position.map { bytes =>
      val c = decodeCursor(ClickHouseTransferRegistryBlocks.text(bytes, Key(Logical.ActiveChain, Vector.empty)))
      c.check(Logical.ActiveChain, view.binding)
      c.position match {
        case CursorPosition.Keyset(k) => k
        case _ => refuse(Refusal.InvalidCursor, Key(Logical.ActiveChain, Vector.empty))
      }
    }
    val p = view.next(Logical.Partial, Vector.empty, last.map(_.copy(kind = Logical.Partial))).map(key)
    val m = view.next(Logical.ActiveChain, Vector.empty, last).map(key)
    p.foreach(k => demand(m.exists(a => keyOrder.lteq(a, k.copy(kind = Logical.ActiveChain))), Refusal.MissingLink, k))
    m.map(k => utf8(encodeCursor(cursor(view.binding, k))))
  }

  def promote(unit: ReadView, view: StageView, row: Record, position: Option[Bytes]): Promotion = {
    val k = key(row)
    demand(position.isEmpty, Refusal.InvalidCursor, k)
    val j = Read.nativeJob(unit, run(row).job, k)
    val binding = holder(j)
    val m = Option.when(row.kind == Logical.Partial)(marker(view, k))
    val text = Option.when(values(row).nonEmpty)(Values.staged(row, view))
    text.foreach(Values.verify(row, _))
    val insert = text.toVector.map(Values.insert(_, binding))
    row match {
      case a: Record.Attempt => checkAttempt(a, binding)
      case r: Record.Partial => demand(m.exists(n => n.window == r.window && n.chain.forall(_ == r.chain)) &&
        r.profile == binding.profile && binding.admitsEpoch(r.window), Refusal.MissingLink, k)
      case r: Record.ActiveChain => demand(binding.admitsEpoch(r.window), Refusal.MissingLink, k)
      case r: Record.Checkpoint => demand(Read.point(unit, CkRefRow.kind, refKey(r.id), k).isEmpty, Refusal.Duplicate, k)
      case r: Record.CheckpointRef =>
        demand(Read.point(unit, CkptRow.kind, ckptKey(r.id), k).isEmpty, Refusal.Duplicate, k)
        val own = Read.point(unit, CkptRow.kind, ckptKey(r.source), k).map(CkptRow.value).getOrElse(refuse(Refusal.MissingLink, k))
        checkReference(r, binding, own, holder(Read.nativeJob(unit, r.source.run.job, k)))
      case _ => ()
    }
    Promotion(insert, (v, acknowledged) => {
      demand(acknowledged.size == insert.size, Refusal.InvalidBytes, k)
      val value = acknowledged.headOption.map { a =>
        val sent = insert.head
        demand(a.table == sent.table && a.namespace == sent.namespace && a.source == sent.source, Refusal.InvalidBytes, k)
        a.id -> sent.rows.size
      }
      product(row, binding, value, m).foreach { p =>
        demand(v.get(p.kind, p.key).isEmpty, Refusal.Duplicate, k); v.put(p)
      }
      if ((row.kind == Logical.Partial || row.kind == Logical.ActiveChain) && !j.kept) JobRows.put(v, j.copy(kept = true))
    }, None, m.toVector.map(key))
  }
  def page(unit: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], limits: Bounds): Page =
    Read.page(unit, at, kind, after, limits)
  def productBlock(unit: ReadView, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes =
    Read.block(unit, at, obligation, offset)
  def checkProducts(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], limits: Bounds): Option[Bytes] =
    Read.postings(unit, at, after)
}
