package chronicle.storage.clickhouse

import chronicle.{AnnotationAttempts, DomainError, IndexingStage, StorageFailure}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.Row

private[clickhouse] object ClickHouseTransferWorkAcceptedRows {
  import ClickHouseTransferKindSeam.{NativeIdentity, NativeRow}
  val kinds = Set(Logical.Continuation, Logical.Checkpoint, Logical.CheckpointRef, Logical.Attempt, Logical.Partial, Logical.ActiveChain)
  val order = kinds.toVector.sortBy(_.id)
  def refuse(code: Refusal, k: Key): Nothing = throw TransferFailure(code, Some(k.kind), Some(rangeOf(k)))
  def demand(ok: Boolean, code: Refusal, k: Key): Unit = if (!ok) refuse(code, k)
  def checked[A](k: Key)(body: => A): A = try body catch {
    case _: StorageFailure | _: DomainError | _: IllegalArgumentException | _: IndexOutOfBoundsException => refuse(Refusal.InvalidRecord, k)
  }
  def run(r: Record): Run = r match {
    case r: Record.Continuation => r.run
    case r: Record.Checkpoint => r.id.run
    case r: Record.CheckpointRef => r.id.run
    case r: Record.Attempt => r.window.run
    case r: Record.Partial => r.window.run
    case r: Record.ActiveChain => r.window.run
    case _ => refuse(Refusal.InvalidRecord, key(r))
  }
  def job(id: UUID): Key = Key(Logical.Job, Vector(Part.Id(id)))
  def checkpoint(id: CheckpointId): Key = Key(Logical.Checkpoint, Vector(Part.Id(id.run.job), Part.Id(id.run.run), Part.Num(id.stage.ordinal), Part.Num(id.window), Part.Num(id.part)))
  def native(k: Logical): Kind = k match {
    case Logical.Continuation => ContinuedRunRow.kind
    case Logical.Checkpoint => CkptRow.kind
    case Logical.CheckpointRef => CkRefRow.kind
    case Logical.Attempt => AttRow.kind
    case Logical.Partial | Logical.ActiveChain => PartialRow.kind
    case _ => throw TransferFailure(Refusal.InvalidRecord, Some(k))
  }
  def stage(s: Stage): IndexingStage = IndexingStage.valueOf(s.toString)
  def stage(s: IndexingStage, k: Key): Stage = s match {
    case IndexingStage.Annotation => Stage.Annotation
    case IndexingStage.Embedding => Stage.Embedding
    case _ => refuse(Refusal.InvalidRecord, k)
  }
  def ckptKey(id: CheckpointId): String = CkptRow.key(id.run.job, id.run.run, stage(id.stage), id.window, id.part)
  def refKey(id: CheckpointId): String = CkRefRow.key(id.run.job, id.run.run, stage(id.stage), id.window, id.part)
  def windowKey(w: AttemptWindow): String = PartialRow.key(w.run.job, w.run.run, w.retry, w.window)
  def scope(w: StoredWindow): AttemptWindow = AttemptWindow(Run(w.job, w.run), w.epoch, w.window)
  def scope(a: StoredAttempt): AttemptWindow = AttemptWindow(Run(a.job, a.run), a.epoch, a.window)
  def window(w: AttemptWindow, kept: Option[KeptPartial], chain: Option[UUID]): Row =
    PartialRow.row(StoredWindow(w.run.job, w.run.run, w.retry, w.window, kept, chain))
  def continued(r: Record.Continuation, source: UUID): Row =
    ContinuedRunRow.row(ContinuedRun(source, r.run.job -> r.run.run, r.ended.job -> r.ended.run))
  def owned(r: Record.Checkpoint, name: String, rows: Int): StoredCheckpoint =
    StoredCheckpoint(r.id.run.job, r.id.run.run, stage(r.id.stage), r.id.window, r.id.part, r.inputHash, r.outputHash, r.contentHash, name, rows)
  def reference(r: Record.CheckpointRef): StoredReference =
    StoredReference(r.id.run.job, r.id.run.run, stage(r.id.stage), r.id.window, r.id.part, r.inputHash,
      r.source.run.job, r.source.run.run, stage(r.source.stage), r.source.window, r.source.part, r.outputHash)
  def attempt(r: Record.Attempt): StoredAttempt = StoredAttempt(r.window.run.job, r.window.run.run, r.window.retry, r.window.window,
    r.attempt, r.inputHash, r.fence, r.rejection, r.continuedKeptHash, r.chain, r.acceptedContinuations)
  def attempt(r: StoredAttempt): Record.Attempt = Record.Attempt(scope(r), r.attempt, r.input, r.fence, r.reason, r.accepted, r.kept, r.chain)
  def kept(r: Record.Partial, name: String, rows: Int): KeptPartial = KeptPartial(r.profile, r.contentHash, r.inputHash, r.attempt,
    r.windowFragments, r.coveredFragments, r.continuations, r.stops, r.chain, r.format, r.keptHash, name, rows)
  def kept(w: StoredWindow, r: KeptPartial, value: Value): Record.Partial = Record.Partial(scope(w), r.profile, r.content, r.input,
    r.attempt, r.windowFragments, r.covered, r.continuations, r.stops, r.chain, r.format, value, r.keptHash)

  final case class Holder(source: UUID, owner: String, profile: String, revision: Int, fence: Long, retry: Long, current: Run) {
    // Retargeting can reset the epoch under the same job ID without erasing its ended runs' evidence.
    def admitsEpoch(w: AttemptWindow): Boolean =
      w.run.job == current.job && w.retry >= 0L && (w.run != current || w.retry <= retry)
    def posting(c: StoredCheckpoint, hash: String): Row = CkHashRow.row(CkHashRow.of(source, profile, revision, c, hash))
  }
  def holder(j: StoredJob): Holder = Holder(j.source, j.owner, j.profile, j.revision, j.fence, j.retryEpoch, Run(j.id, j.run))
  def holder(j: Record.Job, owner: String): Holder = Holder(j.revision.session, owner, j.profile, j.revision.revision, j.fence, j.retryEpoch, Run(j.job, j.run))
  def checkReference(r: Record.CheckpointRef, receiving: Holder, donor: StoredCheckpoint, binding: Holder): Unit = {
    val k = key(r)
    demand(r.id != r.source && r.id.stage == r.source.stage && receiving.source == binding.source &&
      receiving.owner == binding.owner && donor.output == r.outputHash && CkptRow.row(donor).key == ckptKey(r.source), Refusal.MissingLink, k)
  }
  def checkAttempt(a: Record.Attempt, job: Holder): Unit = {
    val k = key(a)
    // The last non-final answer may be rejected with the same reason without keeping a part.
    demand(a.attempt > 0 && a.attempt <= AnnotationAttempts.reservationLimit && a.fence >= 0L && a.fence <= job.fence &&
      job.admitsEpoch(a.window) && a.acceptedContinuations.forall(n => n >= 0 && n <= AnnotationAttempts.continuationLimit) &&
      !(a.rejection.nonEmpty && a.acceptedContinuations.nonEmpty) &&
      a.continuedKeptHash.nonEmpty == a.chain.nonEmpty && (a.chain.isEmpty || a.rejection.contains(AnnotationAttempts.continuedReason)), Refusal.InvalidRecord, k)
    a.rejection.foreach(reason => checked(k)(AnnotationAttempts.validateReason(reason)))
  }
  def checkDensity(rows: Vector[Record.Attempt], window: AttemptWindow, k: Key): Unit = {
    demand(rows.zipWithIndex.forall((a, n) => a.window == window && a.attempt == n + 1), Refusal.InvalidDensity, k)
    demand(rows.count(_.rejection.nonEmpty) <= AnnotationAttempts.rejectionLimit, Refusal.InvalidRecord, k)
  }
  def checkLedger(rows: Vector[Record.Attempt], window: AttemptWindow, job: Holder, k: Key): Unit = {
    checkDensity(rows, window, k)
    rows.foreach(checkAttempt(_, job))
  }
  def checkPartial(p: Record.Partial, m: Record.ActiveChain, attempts: Vector[Record.Attempt], job: Holder): Unit = {
    val k = key(p)
    demand(p.window == m.window && m.chain.forall(_ == p.chain) && p.profile == job.profile && job.admitsEpoch(p.window),
      Refusal.MissingLink, k)
    demand(p.continuations > 0 && p.continuations <= AnnotationAttempts.continuationLimit &&
      p.stops.size == p.continuations && p.stops.lastOption.contains(p.coveredFragments) && p.coveredFragments < p.windowFragments &&
      (0 +: p.stops).sliding(2).forall(pair => pair(0) < pair(1)), Refusal.InvalidRecord, k)
    val chain = attempts.filter(_.chain.contains(p.chain))
    demand(chain.size == p.continuations && chain.lastOption.exists(a => a.attempt == p.attempt && a.inputHash == p.inputHash &&
      a.continuedKeptHash.contains(p.keptHash)), Refusal.MissingLink, k)
  }

  private def txt(s: String) = Json.fromString(s)
  private def id(u: UUID) = txt(u.toString)
  private def num(n: Long) = Json.fromLong(n)
  private def opt[A](v: Option[A])(f: A => Json) = v.fold(Json.Null)(f)
  private def parts(r: Run): Vector[Json] = Vector(id(r.job), id(r.run))
  private def parts(c: CheckpointId): Vector[Json] = parts(c.run) ++ Vector(num(c.stage.ordinal), num(c.window), num(c.part))
  private def parts(w: AttemptWindow): Vector[Json] = parts(w.run) ++ Vector(num(w.retry), num(w.window))
  private def datum(v: Value, k: Key): Json = v match {
    case Value.Opaque(raw) => Json.arr(txt(ClickHouseTransferRegistryBlocks.text(raw, k)))
    case Value.SemanticJson(json) => Json.arr(json)
    case Value.Blocked(_, ref) => Json.arr(num(ref.length), txt(ref.sha256.hex))
  }
  def encode(r: Record): NativeRow = {
    val k = key(r)
    val (address, fields) = checked(k) { r match {
      case r: Record.Continuation =>
        (NativeIdentity("work.continued-run", s"${r.run.job}/${r.run.run}"), parts(r.run) ++ parts(r.ended))
      case r: Record.Checkpoint => (NativeIdentity(CkptRow.kind.name, ckptKey(r.id)),
        parts(r.id) ++ Vector(txt(r.inputHash), txt(r.outputHash), opt(r.contentHash)(txt), datum(r.payload, k)))
      case r: Record.CheckpointRef => (NativeIdentity(CkptRow.kind.name, ckptKey(r.id)),
        parts(r.id) ++ parts(r.source) ++ Vector(txt(r.inputHash), txt(r.outputHash)))
      case r: Record.Attempt => (NativeIdentity(AttRow.kind.name, AttRow.kind.key(r.window.run.job, r.window.run.run, r.window.retry, r.window.window, r.attempt)),
        parts(r.window) ++ Vector(num(r.attempt), txt(r.inputHash), num(r.fence), opt(r.rejection)(txt),
          opt(r.acceptedContinuations)(n => num(n)), opt(r.continuedKeptHash)(txt), opt(r.chain)(id)))
      case r: Record.Partial => (NativeIdentity(PartialRow.kind.name, windowKey(r.window)),
        parts(r.window) ++ Vector(txt(r.profile), txt(r.contentHash), txt(r.inputHash), num(r.attempt), num(r.windowFragments),
          num(r.coveredFragments), num(r.continuations), Json.fromValues(r.stops.map(n => num(n))), id(r.chain), txt(r.format), datum(r.kept, k), txt(r.keptHash)))
      case r: Record.ActiveChain => (NativeIdentity("work.active-chain", windowKey(r.window)), parts(r.window) :+ opt(r.chain)(id))
      case _ => refuse(Refusal.InvalidRecord, k)
    }}
    NativeRow(Json.fromValues(fields), Vector(address))
  }
  def decode(kind: Logical, raw: Json): Record = {
    def bad(): Nothing = throw TransferFailure(Refusal.InvalidBytes, Some(kind))
    def seq(j: Json) = j.asArray.getOrElse(bad())
    def text(j: Json) = j.asString.getOrElse(bad())
    def number(j: Json) = j.asNumber.flatMap(_.toLong).getOrElse(bad())
    def int(j: Json) = j.asNumber.flatMap(_.toInt).getOrElse(bad())
    def uuid(j: Json) = try UUID.fromString(text(j)) catch { case _: IllegalArgumentException => bad() }
    def optional[A](j: Json)(f: Json => A) = Option.when(!j.isNull)(f(j))
    val a = seq(raw)
    def at(i: Int) = a.lift(i).getOrElse(bad())
    def run(i: Int) = Run(uuid(at(i)), uuid(at(i + 1)))
    def cp(i: Int) = CheckpointId(run(i), Stage.values.lift(int(at(i + 2))).getOrElse(bad()), int(at(i + 3)), int(at(i + 4)))
    def window = AttemptWindow(run(0), number(at(2)), int(at(3)))
    def value(j: Json, form: ValueForm): Value = seq(j) match {
      case Vector(v) if form == ValueForm.Opaque => Value.Opaque(utf8(text(v)))
      case Vector(v) => Value.SemanticJson(v)
      case Vector(len, digest) => Value.Blocked(form, ValueRef(number(len), Digest.parse(text(digest))))
      case _ => bad()
    }
    (kind, a.size) match {
      case (Logical.Continuation, 4) => Record.Continuation(run(0), run(2))
      case (Logical.Checkpoint, 9) => Record.Checkpoint(cp(0), text(at(5)), text(at(6)), optional(at(7))(text), value(at(8), ValueForm.Opaque))
      case (Logical.CheckpointRef, 12) => Record.CheckpointRef(cp(0), cp(5), text(at(10)), text(at(11)))
      case (Logical.Attempt, 11) => Record.Attempt(window, int(at(4)), text(at(5)), number(at(6)), optional(at(7))(text),
        optional(at(8))(int), optional(at(9))(text), optional(at(10))(uuid))
      case (Logical.Partial, 16) => Record.Partial(window, text(at(4)), text(at(5)), text(at(6)), int(at(7)), int(at(8)), int(at(9)),
        int(at(10)), seq(at(11)).map(int), uuid(at(12)), text(at(13)), value(at(14), ValueForm.SemanticJson), text(at(15)))
      case (Logical.ActiveChain, 5) => Record.ActiveChain(window, optional(at(4))(uuid))
      case _ => bad()
    }
  }
}
