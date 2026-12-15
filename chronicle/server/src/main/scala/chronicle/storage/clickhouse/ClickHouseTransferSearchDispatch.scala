package chronicle.storage.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import chronicle.{ArchiveDeclaration, SessionProjection}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import ponygirls.clickhouse.{EngineConfig, ReadView}

/** An explicit, offline entrance. The two native search namespaces share wire kinds, not evidence. */
private[clickhouse] object ClickHouseTransferSearchDispatch {
  // Part of the persisted run identity, including the scratch frame format and sweep order. Raised with the layout at the
  // release: a run that a dark build began is not resumed by it (`Deployment`).
  val Format = "chronicle-transfer-search-dispatch-v2"

  def apply(declaration: ArchiveDeclaration, indexingDefault: Boolean, config: EngineConfig, bounds: Bounds): ClickHouseTransferKindSeam =
    ClickHouseTransferParts.compose(Vector(new ClickHouseTransferSearchDispatch(declaration, indexingDefault, config, bounds),
      new ClickHouseTransferSearchAdmission(declaration, config, bounds))).head

  /** The Files entrance: `parents` is built for the selected directory placement and reservation. */
  def files(declaration: ArchiveDeclaration, indexingDefault: Boolean, config: EngineConfig, bounds: Bounds,
      parents: ClickHouseTransferArchiveParents): ClickHouseTransferKindSeam =
    ClickHouseTransferParts.compose(Vector(new ClickHouseTransferSearchDispatch(declaration, indexingDefault, config, bounds, Some(parents)),
      new ClickHouseTransferSearchAdmission(declaration, config, bounds))).head

  // Charge the sum of both censuses, even though heads candidates are released as they are proved.
  // This is a conservative retained-evidence budget; each arm also keeps its own native answer guards.
  final class Census(val seam: ClickHouseTransferSearchDispatch, val keeps: Record => Boolean, debit: (Key, Long) => Unit) {
    def charge(k: Key, bytes: Long): Unit = debit(k, bytes)
  }
}

private[clickhouse] final class ClickHouseTransferSearchDispatch private[clickhouse] (declaration: ArchiveDeclaration, val indexingDefault: Boolean,
  config: EngineConfig, bounds: Bounds, parents: Option[ClickHouseTransferArchiveParents]) extends ClickHouseTransfer.FrozenAdmission {
  def this(declaration: ArchiveDeclaration, indexingDefault: Boolean, config: EngineConfig, bounds: Bounds) =
    this(declaration, indexingDefault, config, bounds, None)
  import ClickHouseTransfer.FrozenPlan
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferSearchDispatch.*

  private enum Arm(val namespace: String, val tag: Byte) {
    case Heads extends Arm(SessionProjection.headsNamespace, 1.toByte)
    case Pieces extends Arm(SessionProjection.piecesNamespace, 2.toByte)
  }
  import Arm.*

  private val heads = new ClickHouseTransferSearchHeads(config, bounds, indexingDefault)
  private val pieces = parents.fold(new ClickHouseTransferSearchPieces(declaration, indexingDefault, config, bounds))(
    ClickHouseTransferSearchPieces.files(declaration, indexingDefault, config, bounds, _))
  private def owner(arm: Arm): ClickHouseTransfer.FrozenAdmission = arm match {
    case Heads => heads
    case Pieces => pieces
  }
  val family = FamilyOrder.Search
  val kinds = pieces.kinds
  val groups = Map.empty[Logical, GroupLimit]
  val tables = (heads.tables ++ pieces.tables).distinct.sortBy(_.name)
  private val shared = heads.kinds
  require(textOrder.lt(Heads.namespace, Pieces.namespace), "search namespace order changed")

  private def no(k: Key, code: Refusal): Nothing = throw TransferFailure(code, Some(k.kind), Some(rangeOf(k)))
  private def named(k: Key, name: String, code: Refusal): Arm =
    if (name == Heads.namespace && shared(k.kind)) Heads
    else if (name == Pieces.namespace && kinds(k.kind)) Pieces
    else no(k, code)

  private def arm(k: Key, code: Refusal): Arm = {
    val selected = k.parts.headOption match {
      case Some(Part.Text(name)) => named(k, name, code)
      case _ => no(k, code)
    }
    if (k.kind == Logical.IndexInstallation || k.kind == Logical.IndexPiece) {
      (selected, k.parts.lift(2)) match {
        case (Heads, Some(Part.Subject(IndexSubject.Head(_)))) => ()
        case (Pieces, Some(Part.Subject(IndexSubject.Publication(_)))) => ()
        case _ => no(k, code)
      }
    }
    selected
  }

  private val Namespace = "namespace"
  private val Frame = "frame"
  def stage(row: Record): NativeRow = {
    val selected = arm(key(row), Refusal.InvalidRecord)
    val raw = owner(selected).stage(row)
    raw.copy(document = Json.obj(Namespace -> Json.fromString(selected.namespace), Frame -> raw.document))
  }
  def restore(kind: Logical, value: Json): Record = {
    val at = Key(kind, Vector.empty)
    val c = value.hcursor
    val selected = named(at, c.get[String](Namespace).getOrElse(no(at, Refusal.InvalidRecord)), Refusal.InvalidRecord)
    val raw = c.get[Json](Frame).getOrElse(no(at, Refusal.InvalidRecord))
    val row = owner(selected).restore(kind, raw)
    if (arm(key(row), Refusal.InvalidRecord) != selected || stage(row).document != value) no(key(row), Refusal.InvalidRecord)
    row
  }

  def cost(row: Record, input: FrozenRecord): IO[Cost] = IO(arm(key(row), Refusal.InvalidRecord)).flatMap(owner(_).cost(row, input))
  def admitFrozen(source: ExportView, manifest: SealedManifest): IO[FrozenPlan] = IO.defer {
    var room = bounds.bytes
    def census(a: Arm) = new Census(this, r => arm(key(r), Refusal.InvalidRecord) == a, (k, n) => {
      if (n > room) no(k, Refusal.Limit)
      room -= n
    })
    for {
      h <- heads.admitNamespace(source, manifest, Some(census(Heads)))
      p <- pieces.admitNamespace(source, manifest, Some(census(Pieces)))
    } yield new FrozenPlan {
      def cost(row: Record, input: FrozenRecord): IO[Cost] = IO(arm(key(row), Refusal.InvalidRecord)).flatMap {
        case Heads => h.cost(row, input)
        case Pieces => p.cost(row, input)
      }.map(c => c.copy(continuationBytes = Math.addExact(c.continuationBytes, PositionBytes)))
      override def finish: IO[Unit] = h.finish *> p.finish
    }
  }

  private val CheckBytes = Digest.hash(Vector.empty).bytes.size
  private val PositionBytes = CheckBytes + 1
  private val SweepTailBytes = 2 * java.lang.Long.BYTES
  // Even with no search rows, control prices encodeKey + 64 on the mandatory Epochs row, then the outer
  // composite's tag. Both SHA-256 + arm + UUID and the explicit pieces-start marker fit that envelope.
  private val sweepFocus = Key(Logical.IndexExpectation, Vector.empty)
  private final class Position(binding: Digest, operation: String, focus: Key) {
    private val context = Digest.hash(utf8(s"$Format/$operation/") ++ binding.bytes ++ (if (focus.parts.isEmpty) Vector.empty else encodeKey(focus))).bytes
    def save(a: Arm, tail: Bytes): Bytes = {
      val body = a.tag +: tail
      Digest.hash(context ++ body).bytes ++ body
    }
    def read(b: Bytes): (Arm, Bytes) = {
      if (b.size < PositionBytes) no(focus, Refusal.InvalidCursor)
      val (stamp, body) = b.splitAt(CheckBytes)
      val a = Arm.values.find(_.tag == body.head).getOrElse(no(focus, Refusal.InvalidCursor))
      if (Digest.hash(context ++ body).bytes != stamp) no(focus, Refusal.InvalidCursor)
      a -> body.tail
    }
    def forRow(at: Option[Bytes], a: Arm): Option[Bytes] = at.map { pos =>
      val (prior, tail) = read(pos)
      if (prior != a || tail.isEmpty) no(focus, Refusal.InvalidCursor)
      tail
    }
    def sweep(at: Option[Bytes])(step: (ClickHouseTransferKindSeam, Option[Bytes]) => Option[Bytes]): Option[Bytes] = {
      val (a, tail) = at.fold(Heads -> Option.empty[Bytes]) { pos =>
        val (selected, raw) = read(pos)
        if (raw.size != SweepTailBytes && !(selected == Pieces && raw.isEmpty)) no(focus, Refusal.InvalidCursor)
        selected -> Option.when(raw.nonEmpty)(raw)
      }
      step(owner(a), tail) match {
        case Some(next) if next.size == SweepTailBytes && !tail.contains(next) => Some(save(a, next))
        case Some(_) => no(focus, Refusal.InvalidCursor)
        case None => Option.when(a == Heads)(save(Pieces, Vector.empty))
      }
    }
  }
  def validate(view: StageView, row: Record, at: Option[Bytes]): Option[Bytes] = {
    val k = key(row); val a = arm(k, Refusal.InvalidRecord)
    val pos = new Position(view.binding, "validate", k)
    owner(a).validate(view, row, pos.forRow(at, a)).map(pos.save(a, _))
  }
  def promote(unit: ReadView, view: StageView, row: Record, at: Option[Bytes]): Promotion = {
    val k = key(row); val a = arm(k, Refusal.InvalidRecord)
    val pos = new Position(view.binding, "promote", k)
    val plan = owner(a).promote(unit, view, row, pos.forRow(at, a))
    plan.copy(more = plan.more.map(pos.save(a, _)))
  }
  def coverage(view: StageView, at: Option[Bytes]): Option[Bytes] =
    new Position(view.binding, "coverage", sweepFocus).sweep(at)(_.coverage(view, _))
  def checkProducts(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], b: Bounds): Option[Bytes] =
    new Position(at.snapshot, "products", sweepFocus).sweep(after)(_.checkProducts(unit, at, _, b))

  def page(unit: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], b: Bounds): Page = {
    val k = Key(kind, Vector.empty)
    if (!kinds(kind)) no(k, Refusal.InvalidRecord)
    val selected = after.fold(if (shared(kind)) Heads else Pieces) { c =>
      c.check(kind, at.snapshot)
      c.position match {
        case CursorPosition.Keyset(last) => arm(last, Refusal.InvalidCursor)
        case _ => no(k, Refusal.InvalidCursor)
      }
    }
    def read(a: Arm, tail: Option[Cursor]): Page = {
      val p = owner(a).page(unit, at, kind, tail, b)
      p.check(kind, tail, at.snapshot, b)
      p.records.foreach { r => if (arm(key(r), Refusal.InvalidRecord) != a) no(key(r), Refusal.InvalidRecord) }
      p
    }
    val p = read(selected, after)
    // Heads returns a frontier even on its last nonempty page; pieces can finish on a nonempty page.
    // Switch on exhaustion, not on a short page. Never issue an empty or synthetic advancing frontier.
    val result = if (selected == Heads && p.records.isEmpty) read(Pieces, None) else p
    result.check(kind, after, at.snapshot, b)
    result
  }
  def productBlock(unit: ReadView, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes =
    owner(arm(obligation.parent, Refusal.InvalidRecord)).productBlock(unit, at, obligation, offset)
}
