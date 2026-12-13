package chronicle.storage.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import chronicle.ArchiveDeclaration
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.{EngineConfig, ReadView, Row, StagedTable}
import scala.collection.mutable

private[clickhouse] final class ClickHouseTransferWorkCohorts(declaration: ArchiveDeclaration, config: EngineConfig,
  bounds: Bounds) extends ClickHouseTransfer.FrozenAdmission {
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferWorkCohorts.*
  import ClickHouseTransferWorkCohortsFrames.*
  import ClickHouseTransferWorkCohortsProducts as Products
  import ClickHouseTransferWorkCohortsRead as Readback

  val family = FamilyOrder.Work
  val kinds = Set(Logical.CohortRequest, Logical.CohortMember)
  val tables = Vector.empty[StagedTable]
  val groups = Map(Logical.CohortRequest -> GroupLimit(1, OwnerRequests, GroupBytes),
    Logical.CohortMember -> GroupLimit(2, RequestMembers, GroupBytes))
  def stage(row: Record): NativeRow = ClickHouseTransferWorkCohortsFrames.stage(row)
  def restore(kind: Logical, native: Json): Record = ClickHouseTransferWorkCohortsFrames.restore(kind, native)

  private def mutationKey(k: Key) = k.copy(kind = Logical.Mutation)
  private def sourceKey(session: UUID) = Key(Logical.Source, Vector(Part.Id(session)))
  private def typedRequest(row: Record, k: Key): Record.CohortRequest = row match {
    case q: Record.CohortRequest if key(q) == k => q
    case _ => refuse(k, Refusal.InvalidRecord)
  }
  private def stageReceipt(s: StageView, k: Key): Option[Products.Receipt] = s.get(Link.Exact(mutationKey(k))).map {
    case m: Record.Mutation if key(m) == mutationKey(k) => Products.frozenReceipt(m)
    case _ => refuse(k, Refusal.InvalidRecord)
  }
  private def stageSource(s: StageView, row: Record.CohortMember): Option[Products.Source] = s.get(Link.Exact(sourceKey(row.session))).map {
    case src: Record.Source if src.session == row.session => Products.Source(src.owner, src.tombstone)
    case _ => refuse(key(row), Refusal.InvalidRecord)
  }

  private def charge(k: Key, rows: Vector[Row], continuation: Int): Cost = {
    val bytes = rows.iterator.map(Measure.of).sum
    val largest = rows.iterator.map(RawFiles.maxControlLine).max
    requireAt(k, rows.size + 1 <= config.units.rows && bytes <= config.units.bytes - Measure.HeaderBytes &&
      largest <= config.units.rowJson && rows.forall(row => Measure.of(row) <= Readback.byteRoom(config.maxAnswerBytes)), Refusal.Limit)
    Cost(rows.size.toLong, bytes, largest, 0L, 0L, Vector.empty, continuation, Set.empty, additionalConsumed = 0)
  }

  def cost(row: Record, input: FrozenRecord): IO[Cost] = IO.raiseError(TransferFailure(Refusal.InvalidRecord, Some(row.kind), Some(rangeOf(key(row)))))

  def admitFrozen(source: ExportView, manifest: SealedManifest): IO[ClickHouseTransfer.FrozenPlan] = IO.defer {
    val requests = mutable.HashMap.empty[Key, (String, String)]
    val sessions = mutable.HashSet.empty[UUID]
    val memberJobs = mutable.HashSet.empty[UUID]
    val retained = mutable.HashMap.empty[UUID, Products.RetainedRun]
    val receipts = mutable.HashMap.empty[Key, (Option[Products.Receipt], Long)]
    val sources = mutable.HashMap.empty[UUID, Products.Source]
    val snapshot = source.witness.snapshot
    val authority = new ClickHouseTransferAuthority(ClickHouseTransferAuthority.deployment(declaration), config, bounds)
    val sizes = mutable.Map.empty[Logical, Int].withDefaultValue(0)
    def walk(kind: Logical)(consume: Record => Unit): IO[Unit] = {
      val acc = new KindAccumulator(kind)
      def more(after: Option[Cursor]): IO[Unit] = source.page(kind, after).flatMap { page =>
        IO {
          page.check(kind, after, snapshot, bounds)
          page.records.foreach { r => consume(r); acc.add(r) }
        } *> page.next.fold(IO.unit)(c => IO.defer(more(Some(c))))
      }
      more(None) *> IO {
        if (acc.finish() != manifest.kinds(kind.ordinal)) throw TransferFailure(Refusal.ManifestMismatch, Some(kind))
      }
    }
    def admit(r: Record): Unit = {
      val k = key(r)
      requireAt(k, sizes(k.kind) < KindRows, Refusal.Limit)
      sizes(k.kind) += 1
    }
    for {
      _ <- walk(Logical.CohortRequest) {
        case r: Record.CohortRequest => admit(r); requests.update(key(r), Products.digests(r))
        case row => refuse(key(row), Refusal.InvalidRecord)
      }
      _ <- walk(Logical.CohortMember) {
        case r: Record.CohortMember => admit(r); sessions.add(r.session); memberJobs.add(r.run.job); ()
        case row => refuse(key(row), Refusal.InvalidRecord)
      }
      _ <- IO.defer(if (requests.isEmpty) IO.unit else walk(Logical.Mutation) {
        case m: Record.Mutation => requests.get(key(m).copy(kind = Logical.CohortRequest)).foreach { (rebuild, retry) =>
          val frame = ClickHouseTransferStage.prepare(m, snapshot, _ => authority).frameBytes
          val exact = Option.when(m.digest == rebuild || m.digest == retry)(Products.frozenReceipt(m))
          receipts.update(key(m), exact -> frame)
        }
        case _ => ()
      })
      _ <- IO.defer(if (sessions.isEmpty) IO.unit else walk(Logical.Source) {
        case s: Record.Source if sessions(s.session) =>
          requireAt(key(s), encode(s).size <= SourceFrameBytes / 4L, Refusal.Limit)
          sources.update(s.session, Products.Source(s.owner, s.tombstone))
        case _ => ()
      })
      _ <- IO.defer(if (memberJobs.isEmpty) IO.unit else walk(Logical.Job) {
        case j: Record.Job if memberJobs(j.job) => retained.update(j.job, Products.RetainedRun(j.run, j.revision.session, None))
        case _ => ()
      })
    } yield new ClickHouseTransfer.FrozenPlan {
      private val found = mutable.LinkedHashMap.empty[Key, (CohortRequest, Long)]
      private val latest = mutable.HashMap.empty[String, LatestRequest]
      private val members = mutable.Map.empty[Key, Long].withDefaultValue(0L)
      private val perSource = mutable.Map.empty[(String, UUID), Int].withDefaultValue(0)
      private val frames = mutable.Map.empty[Key, Long].withDefaultValue(0L)
      private val locator = mutable.Map.empty[Key, Long].withDefaultValue(0L)
      private val claims = mutable.HashSet.empty[NativeIdentity]
      private val native = new Readback.Census(config.maxAnswerBytes)
      private def remember(k: Key, rows: Vector[Row]): Unit = rows.foreach(native.add(k, _))
      def cost(row: Record, input: FrozenRecord): IO[Cost] = IO {
        val k = key(row)
        requireAt(k, input.source.witness.snapshot == snapshot, Refusal.SourceChanged)
        val scratch = ClickHouseTransferStage.prepare(row, snapshot, _ => ClickHouseTransferWorkCohorts.this)
        scratch.ids.foreach(id => requireAt(k, claims.add(id), Refusal.Duplicate))
        row match {
          case r: Record.CohortRequest =>
            val receipt = receipts.remove(mutationKey(k))
            requireAt(k, scratch.frameBytes + receipt.fold(0L)(_._2) <= bounds.bytes, Refusal.Limit)
            val q = Products.request(r, receipt.flatMap(_._1))
            requireAt(k, q.acceptedTotal <= RequestMembers, Refusal.Limit)
            val rows = Products.requestRows(q, latest.get(r.owner))
            found.update(k, q -> scratch.frameBytes)
            if (rows.size > 1) latest.update(q.owner, q.latest)
            remember(k, rows.take(1))
            charge(k, rows, position(snapshot, k).size)
          case r: Record.CohortMember =>
            val parent = requestKey(r.owner, r.request)
            val (q, bytes) = found.getOrElse(parent, refuse(k, Refusal.MissingLink))
            requireAt(k, scratch.frameBytes + bytes + (if (sources.contains(r.session)) SourceFrameBytes else 0L) <= bounds.bytes, Refusal.Limit)
            Products.checkRun(r, retained.get(r.run.job))
            val m = Products.member(r, parent, q.profile, sources.get(r.session))
            val source = r.owner -> r.session
            perSource(source) += 1
            requireAt(k, perSource(source) <= SourceMembers, Refusal.Limit)
            members(parent) += 1L
            frames(parent) += scratch.frameBytes
            val address = ClickHouseTransferStage.locators(scratch, SizedName, 0, snapshot, scratch.frameBytes).head
            locator(parent) = locator(parent).max(Measure.of(address))
            requireAt(k, frames(parent) <= GroupBytes && frames(parent) + locator(parent) + bytes <= bounds.bytes &&
              locator(parent) <= ponygirls.clickhouse.ReadLimits.of(config.maxAnswerBytes).answerBytes, Refusal.Limit)
            val rows = CohortRows.memberRows(m)
            remember(k, rows)
            charge(k, rows, 0)
          case _ => refuse(k, Refusal.InvalidRecord)
        }
      }
      override def finish: IO[Unit] = IO {
        found.foreach { (k, pair) => requireAt(k, members(k) == pair._1.acceptedTotal, Refusal.InvalidDensity) }
        latest.foreach { (o, v) => native.add(requestKey(o, v.request), LatestRequestRow.row(o -> v)) }
      }
    }
  }

  def validate(s: StageView, row: Record, pos: Option[Bytes]): Option[Bytes] = {
    val k = key(row)
    requireAt(k, pos.isEmpty, Refusal.InvalidCursor)
    row match {
      case r: Record.CohortRequest => Products.request(r, stageReceipt(s, k))
      case r: Record.CohortMember =>
        val parent = requestKey(r.owner, r.request)
        val q = typedRequest(s.get(Link.Exact(parent)).getOrElse(refuse(k, Refusal.MissingLink)), parent)
        // Profile comes from the request projection, never from a current job or from its receipt profile.
        // Preflight joins the sealed Job census; control proves the restored frames against that same seal.
        // Promotion checks the job again from product state, after the earlier Job kind has been installed.
        Products.member(r, key(q), q.targetProfile, stageSource(s, r))
      case _ => refuse(k, Refusal.InvalidRecord)
    }
    None
  }

  def coverage(s: StageView, pos: Option[Bytes]): Option[Bytes] = {
    val after = pos.map { b =>
      val c = decodeCursor(ClickHouseTransferRegistryBlocks.text(b, Key(Logical.CohortRequest, Vector.empty)))
      c.check(Logical.CohortRequest, s.binding)
      c.position match {
        case CursorPosition.Keyset(k) => k
        case _ => throw TransferFailure(Refusal.InvalidCursor, Some(Logical.CohortRequest))
      }
    }
    s.next(Logical.CohortRequest, Vector.empty, after).map { row =>
      val k = key(row)
      val q = typedRequest(row, k)
      val count = Products.heads(q)
      val group = s.group(Logical.CohortMember, k.parts)
      requireAt(k, group.size.toLong == count && group.forall(m => key(m).parts.startsWith(k.parts)), Refusal.InvalidDensity)
      position(s.binding, k)
    }
  }

  def promote(unit: ReadView, s: StageView, row: Record, pos: Option[Bytes]): Promotion = {
    val k = key(row)
    requireAt(k, pos.isEmpty, Refusal.InvalidCursor)
    val rows = row match {
      case r: Record.CohortRequest =>
        val q = Products.request(r, Products.readReceipt(unit, r))
        Products.requestRows(q, CohortRows.latest(unit, q.owner))
      case r: Record.CohortMember =>
        val q = CohortRows.request(unit, r.owner, r.request).getOrElse(refuse(k, Refusal.MissingLink))
        Products.checkNativeRun(unit, r)
        CohortRows.memberRows(Products.member(r, requestKey(q.owner, q.request), q.profile, Products.readSource(unit, r.session, k)))
      case _ => refuse(k, Refusal.InvalidRecord)
    }
    Promotion(Vector.empty, (v, acks) => {
      requireAt(k, acks.isEmpty, Refusal.InvalidRecord)
      rows.foreach { r =>
        requireAt(k, r.kind == LatestRequestRow.kind.name || v.get(r.kind, r.key).isEmpty, Refusal.Duplicate)
        v.put(r)
      }
    }, None, Vector.empty)
  }

  def page(unit: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], limits: Bounds): Page =
    Readback.page(unit, at, kind, after, limits)
  def productBlock(unit: ReadView, at: ExportWitness.Target, o: BlockObligation, offset: Long): Bytes =
    refuse(o.parent, Refusal.InvalidBytes)
  def checkProducts(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], limits: Bounds): Option[Bytes] = {
    if (after.nonEmpty) throw TransferFailure(Refusal.InvalidCursor, Some(Logical.CohortRequest))
    Readback.check(unit, at)
    None
  }
}

private[clickhouse] object ClickHouseTransferWorkCohorts {
  val KindRows = 128
  val OwnerRequests = 32
  val RequestMembers = 32
  val SourceMembers = 32
  val GroupBytes = 256L * 1024L
  private val SourceFrameBytes = 64L * 1024L
  private val SizedName = List.fill(2)(ClickHouseTransferRows.slot(Sequence(0))).mkString("/")
  private def position(binding: Digest, k: Key): Bytes = utf8(encodeCursor(Cursor(k.kind, binding, CursorPosition.Keyset(k))))
}
