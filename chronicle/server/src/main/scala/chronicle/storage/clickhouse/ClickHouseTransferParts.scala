package chronicle.storage.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.BlockObligation
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import java.nio.ByteBuffer
import java.security.{MessageDigest, SecureRandom}
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import ponygirls.clickhouse.ReadView

private[clickhouse] object ClickHouseTransferParts {
  import ClickHouseTransfer.{CheckedCoverage, FrozenAdmission, FrozenPlan}
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferRows.check

  def compose(parts: Vector[ClickHouseTransferKindSeam]): Vector[ClickHouseTransferKindSeam] =
    parts.groupBy(_.family).toVector.sortBy(_._1.ordinal).map { (_, group) =>
      if (group.size == 1) group.head
      else {
        val members = group.flatMap(partsOf)
        require(members.forall(_.kinds.nonEmpty), "an import part must own a kind")
        val ordered = members.sortBy(_.kinds.iterator.map(_.id).min)
        val windows = ordered.collect { case f: FileWindows => f }
        require(windows.size <= 1, "ambiguous file window provider")
        val admits = ordered.exists(_.isInstanceOf[FrozenAdmission])
        (admits, windows.headOption) match {
          case (true, Some(f)) => new Composite(ordered) with Admits with FileWindows { export f.fileWindow }
          case (false, Some(f)) => new Composite(ordered) with FileWindows { export f.fileWindow }
          case (true, None) => new Composite(ordered) with Admits
          case (false, None) => new Composite(ordered)
        }
      }
    }

  def partsOf(seam: ClickHouseTransferKindSeam): Vector[ClickHouseTransferKindSeam] = seam match {
    case c: Composite => c.parts
    case _ => Vector(seam)
  }
  def plansOf(plan: FrozenPlan): Vector[FrozenPlan] = plan match {
    case c: CompositePlan => c.plans.flatten
    case _ => Vector(plan)
  }

  def coverage(seam: ClickHouseTransferKindSeam, stage: StageView, checked: CheckedCoverage): Option[Bytes] = seam match {
    case c: Composite => c.journalCoverage(stage, checked)
    case _ => seam.coverage(stage, checked.position)
  }

  private def checksum(bytes: Bytes): Bytes = Digest.hash(bytes).bytes
  private val CheckBytes = checksum(Vector.empty).size
  private val TagBytes = Integer.BYTES + CheckBytes
  def tagBytes(seam: ClickHouseTransferKindSeam): Int = if (seam.isInstanceOf[Composite]) TagBytes else 0

  private def price(row: Record, cost: Cost): Cost = {
    check(cost.continuationBytes >= 0 && cost.continuationBytes <= Int.MaxValue - TagBytes, Refusal.Limit, Some(row.kind))
    cost.copy(continuationBytes = cost.continuationBytes + TagBytes)
  }

  private class Composite(val parts: Vector[ClickHouseTransferKindSeam]) extends ClickHouseTransferKindSeam {
    val family = parts.head.family
    private val assignments = parts.zipWithIndex.flatMap { (part, i) => part.kinds.map(_ -> i) }
    private val ownership = assignments.toMap
    require(ownership.size == assignments.size, "overlapping import part kinds")
    require(parts.forall(p => p.groups.keysIterator.forall(p.kinds)), "invalid part group declaration")
    val kinds = ownership.keySet
    val groups = parts.iterator.flatMap(_.groups).toMap
    val tables = parts.flatMap(_.tables).distinct.sortBy(_.name)
    private val kindIds = parts.map(_.kinds.toVector.map(_.id).sorted)
    private val partIds = kindIds.zipWithIndex.map((ids, i) => ids.head -> i).toMap
    private val partition = Digest.hash(utf8(s"$family:${kindIds.map(_.mkString(",")).mkString("/")}")).bytes

    def index(kind: Kind): Int = ownership.getOrElse(kind, throw TransferFailure(Refusal.InvalidRecord, Some(kind)))
    private def owner(kind: Kind): ClickHouseTransferKindSeam = parts(index(kind))
    def stage(row: Record): NativeRow = owner(row.kind).stage(row)
    def restore(kind: Kind, native: Json): Record = owner(kind).restore(kind, native)
    def cost(row: Record, input: FrozenRecord): IO[Cost] = owner(row.kind).cost(row, input).map(price(row, _))
    def page(unit: ReadView, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): Page =
      owner(kind).page(unit, at, kind, after, bounds)
    def productBlock(unit: ReadView, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes =
      owner(obligation.parent.kind).productBlock(unit, at, obligation, offset)

    private val Algorithm = "HmacSHA256"
    private lazy val sweepKey = new SecretKeySpec(new SecureRandom().generateSeed(CheckBytes), Algorithm)
    private def authenticate(bytes: Bytes): Bytes = {
      val mac = Mac.getInstance(Algorithm)
      mac.init(sweepKey)
      mac.doFinal(bytes.toArray).toVector
    }

    // Negative IDs designate a part's unstarted sweep. An ordinary seam caller must present a tag issued
    // by this composite; a public checksum alone cannot prove that the preceding part ended.
    private class Positions(binding: Digest, operation: String, focus: Bytes, stamp: Bytes => Bytes) {
      private val context = Digest.hash(utf8(s"chronicle-transfer-parts/$operation/") ++ binding.bytes ++ partition ++ focus).bytes
      def save(i: Int, tail: Option[Bytes]): Bytes = {
        val id = kindIds(i).head
        val header = ByteBuffer.allocate(Integer.BYTES).putInt(if (tail.isDefined) id else -id).array().toVector
        val payload = tail.fold(header)(header ++ _)
        stamp(context ++ payload) ++ payload
      }
      def read(bytes: Bytes): (Int, Option[Bytes]) = {
        check(bytes.size >= TagBytes, Refusal.InvalidCursor)
        val (received, payload) = bytes.splitAt(CheckBytes)
        val id = ByteBuffer.wrap(payload.take(Integer.BYTES).toArray).getInt()
        val i = partIds.getOrElse(math.abs(id), throw TransferFailure(Refusal.InvalidCursor))
        check(MessageDigest.isEqual(received.toArray, stamp(context ++ payload).toArray) &&
          (id > 0 || bytes.size == TagBytes), Refusal.InvalidCursor)
        i -> Option.when(id > 0)(payload.drop(Integer.BYTES))
      }
      def forPart(position: Option[Bytes], i: Int): Option[Bytes] = position.map { bytes =>
        val (j, tail) = read(bytes)
        check(i == j && tail.isDefined, Refusal.InvalidCursor)
        tail.get
      }
      def sweep(position: Option[Bytes])(step: (ClickHouseTransferKindSeam, Option[Bytes]) => Option[Bytes]): Option[Bytes] = {
        val (i, tail) = position.fold(0 -> Option.empty[Bytes])(read)
        step(parts(i), tail) match {
          case Some(next) =>
            check(!tail.contains(next), Refusal.InvalidCursor)
            Some(save(i, Some(next)))
          case None => Option.when(i + 1 < parts.size)(save(i + 1, None))
        }
      }
    }

    def validate(stage: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = {
      val i = index(row.kind)
      val positions = new Positions(stage.binding, "validate", encodeKey(key(row)), checksum)
      parts(i).validate(stage, row, positions.forPart(position, i)).map(p => positions.save(i, Some(p)))
    }
    def promote(unit: ReadView, stage: StageView, row: Record, position: Option[Bytes]): Promotion = {
      val i = index(row.kind)
      val positions = new Positions(stage.binding, "promote", encodeKey(key(row)), checksum)
      val plan = parts(i).promote(unit, stage, row, positions.forPart(position, i))
      plan.copy(more = plan.more.map(p => positions.save(i, Some(p))))
    }
    def coverage(stage: StageView, position: Option[Bytes]): Option[Bytes] =
      new Positions(stage.binding, "coverage", Vector.empty, authenticate).sweep(position)(_.coverage(stage, _))
    // Only the control can construct CheckedCoverage, after checking the exact position against its
    // native progress and preceding receipt. No process-local key is needed to reopen that checkpoint.
    def journalCoverage(stage: StageView, checked: CheckedCoverage): Option[Bytes] =
      new Positions(stage.binding, "coverage", Vector.empty, checksum).sweep(checked.position)(_.coverage(stage, _))
    def checkProducts(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] =
      new Positions(at.snapshot, "products", Vector.empty, authenticate).sweep(after)(_.checkProducts(unit, at, _, bounds))
  }

  private trait Admits extends FrozenAdmission { self: Composite =>
    def admitFrozen(source: ExportView, manifest: SealedManifest): IO[FrozenPlan] =
      parts.traverse {
        case f: FrozenAdmission => IO.defer(f.admitFrozen(source, manifest)).map(Some(_))
        case _ => IO.pure(None)
      }.map(new CompositePlan(this, _))
  }
  private class CompositePlan(composite: Composite, val plans: Vector[Option[FrozenPlan]]) extends FrozenPlan {
    def cost(row: Record, input: FrozenRecord): IO[Cost] = {
      val i = composite.index(row.kind)
      plans(i) match {
        case Some(plan) => plan.cost(row, input).map(price(row, _))
        case None => composite.cost(row, input)
      }
    }
    override def finish: IO[Unit] = plans.flatten.traverse_(p => IO.defer(p.finish))
  }
}
