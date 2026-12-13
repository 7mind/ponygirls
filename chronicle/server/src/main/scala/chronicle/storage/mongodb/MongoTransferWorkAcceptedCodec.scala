package chronicle.storage.mongodb

import cats.effect.{IO, Sync, SyncIO}
import cats.syntax.all.*
import chronicle.{IndexCheckpoints, IndexingStage, StorageFailure, StorageFailureClass}
import chronicle.storage.transfer.{Manifest, Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import org.bson.{BsonDocument, RawBsonDocument}
import org.bson.codecs.BsonDocumentCodec
import ponygirls.mongodb.MongoFailure
import scala.util.control.NonFatal

/** Checked conversions and insert-only plans for WORK-B. Bind a historical coordinate to its immutable job,
  * never to the run or retry epoch which happens to be current in that job. */
private[mongodb] object MongoTransferWorkAcceptedCodec {
  val ValueBytes = BlockBytes + BlockBytes / 2
  val RowBytes = 32 * 1024
  val ChunkCount = 64
  private val JsonDepth = 64
  private val NumberLexeme = 1024
  private val jsonParser = new io.circe.jawn.JawnParser(maxValueSize = Some(ValueBytes), allowDuplicateKeys = false)

  final case class JobBinding(id: UUID, source: UUID, profile: String, revision: Int)
  object JobBinding {
    def of(job: StoredJob): JobBinding = JobBinding(job.id, job.source, job.profile, job.revision)
    def of(job: Record.Job): JobBinding = JobBinding(job.job, job.revision.session, job.profile, job.revision.revision)
  }
  final case class Insertion(writes: JobWrites, bsonBytes: Long, largestDocument: Long) {
    def documents: Long = writes.documents
    def indexEntries: Long = writes.indexEntries
  }
  private def bsonSize(doc: BsonDocument): Long = new RawBsonDocument(doc, new BsonDocumentCodec()).getByteBuffer.remaining().toLong
  private def plan(row: BsonDocument, writes: JobWrites, k: Key, value: Option[(Values.Place, Vector[String])] = None): Insertion = {
    val base = bsonSize(row)
    demand(base <= RowBytes, Refusal.Limit, k)
    val chunks = value.toVector.flatMap { (place, text) =>
      text.zipWithIndex.map((chunk, n) => bsonSize(Values.document(place, n, chunk)))
    }
    Insertion(value.fold(writes)((place, text) => writes.and(Values.writing(place, text))), base + chunks.sum, (base +: chunks).max)
  }

  def refuse(code: Refusal, k: Key): Nothing = throw TransferFailure(code, Some(k.kind), Some(rangeOf(k)))
  def demand(ok: Boolean, code: Refusal, k: Key): Unit = if (!ok) refuse(code, k)
  def checked[A](kind: Kind, k: Option[Key])(work: => A): A = try work catch {
    case f: MongoFailure if f.kind == MongoFailure.Kind.StoredRow =>
      throw TransferFailure(Refusal.InvalidRecord, Some(kind), k.map(rangeOf))
  }
  private def boundJob(id: UUID, job: JobBinding, k: Key): Unit = demand(job.id == id, Refusal.MissingLink, k)

  def stage(at: IndexingStage, k: Key): Stage = at match {
    case IndexingStage.Annotation => Stage.Annotation
    case IndexingStage.Embedding => Stage.Embedding
    case _ => refuse(Refusal.InvalidRecord, k)
  }
  def coordinates(at: CheckpointId, k: Key): Coordinates = {
    demand(at.window >= 0 && at.part >= 0, Refusal.InvalidRecord, k)
    Coordinates(at.run.job, at.run.run, IndexingStage.valueOf(at.stage.toString), at.window, at.part)
  }
  def checkpointId(at: Coordinates, k: Key): CheckpointId = CheckpointId(Run(at.job, at.run), stage(at.stage, k), at.window, at.part)

  def continuation(edge: ContinuedRuns.Edge): Record.Continuation = Record.Continuation(Run(edge.run._1, edge.run._2), Run(edge.donor._1, edge.donor._2))
  def prepareContinuation(row: Record.Continuation, job: JobBinding): Insertion = {
    val k = key(row)
    boundJob(row.run.job, job, k)
    val receiving = row.run.job -> row.run.run
    val donor = row.ended.job -> row.ended.run
    plan(ContinuedRuns.document(job.source, receiving, donor), ContinuedRuns.link(job.source, receiving, donor), k)
  }

  def checkpoint(own: StoredCheckpoint, value: Value, k: Key): Record.Checkpoint =
    Record.Checkpoint(checkpointId(own.at, k), own.input, own.output, own.content, value)
  def reference(ref: StoredReference, k: Key): Record.CheckpointRef =
    Record.CheckpointRef(checkpointId(ref.at, k), checkpointId(ref.named, k), ref.input, ref.output)
  def describes(work: StoredWork, job: JobBinding): Boolean =
    work.at.job == job.id && work.source == job.source && work.profile == job.profile && work.revision == job.revision
  def names(ref: StoredReference, own: StoredCheckpoint): Boolean =
    ref.named == own.at && ref.at != own.at && ref.source == own.source && ref.at.stage == own.at.stage && ref.output == own.output

  def prepareCheckpoint(row: Record.Checkpoint, job: JobBinding, bytes: Bytes, referenceAtSameKey: Boolean, limits: CheckpointLimits): Insertion = {
    val k = key(row)
    boundJob(row.id.run.job, job, k)
    demand(!referenceAtSameKey, Refusal.Duplicate, k)
    val text = valueText(row.payload, bytes, ValueForm.Opaque, k)
    valueJson(text, row.outputHash, k)
    val chunks = admitted(text, limits, k)
    val own = StoredCheckpoint(coordinates(row.id, k), row.inputHash, row.outputHash, job.source, job.profile, job.revision, row.contentHash, chunks.size)
    plan(Work.document(own), Work.inserting(own), k, Some(own.place -> chunks))
  }

  /** The donor is the exact kind-35 link from the frozen view, closed independently of this reference. */
  def prepareReference(row: Record.CheckpointRef, job: JobBinding, donor: Record.Checkpoint, donorJob: JobBinding, ownAtSameKey: Boolean): Insertion = {
    val k = key(row)
    boundJob(row.id.run.job, job, k)
    demand(!ownAtSameKey, Refusal.Duplicate, k)
    boundJob(donor.id.run.job, donorJob, k)
    val own = StoredCheckpoint(coordinates(donor.id, k), donor.inputHash, donor.outputHash, donorJob.source, donorJob.profile, donorJob.revision, donor.contentHash, 0)
    prepareReference(row, job, own)
  }
  /** During promotion kind 35 has already been consumed; use its checked product row. */
  def prepareReference(row: Record.CheckpointRef, job: JobBinding, own: StoredCheckpoint): Insertion = {
    val k = key(row)
    boundJob(row.id.run.job, job, k)
    val ref = StoredReference(coordinates(row.id, k), row.inputHash, row.outputHash, job.source, job.profile, job.revision, coordinates(row.source, k))
    demand(names(ref, own), Refusal.MissingLink, k)
    plan(Work.document(ref), Work.inserting(ref), k)
  }

  def attempt(at: StoredAttempt): Record.Attempt = Record.Attempt(AttemptWindow(Run(at.job, at.run), at.epoch, at.window), at.attempt,
    at.input, at.fence, at.reason, at.accepted, at.kept, at.chain)
  def validateAttempt(row: Record.Attempt, k: Key): Unit = {
    demand(row.window.retry >= 0L && row.window.window >= 0, Refusal.InvalidRecord, k)
    demand(row.attempt > 0 && row.attempt <= chronicle.AnnotationAttempts.reservationLimit && row.fence >= 0L &&
      row.acceptedContinuations.forall(n => n >= 0 && n <= chronicle.AnnotationAttempts.continuationLimit), Refusal.InvalidRecord, k)
    row.rejection.foreach { reason =>
      try chronicle.AnnotationAttempts.validateReason(reason) catch { case _: chronicle.DomainError => refuse(Refusal.InvalidRecord, k) }
    }
  }
  def prepareAttempt(row: Record.Attempt, job: JobBinding): Insertion = {
    val k = key(row)
    boundJob(row.window.run.job, job, k)
    validateAttempt(row, k)
    val at = StoredAttempt(row.window.run.job, row.window.run.run, row.window.retry, row.window.window, row.attempt, row.inputHash, row.fence,
      row.rejection, row.continuedKeptHash, row.chain, row.acceptedContinuations)
    plan(Attempts.document(at), Attempts.inserting(at), k)
  }

  def scope(row: StoredWindow): AttemptWindow = AttemptWindow(Run(row.job, row.run), row.epoch, row.window)
  def partial(window: StoredWindow, partial: KeptPartial, value: Value): Record.Partial =
    Record.Partial(scope(window), partial.profile, partial.content, partial.input, partial.attempt, partial.windowFragments, partial.covered,
      partial.continuations, partial.stops, partial.chain, partial.format, value, partial.keptHash)
  def marker(window: StoredWindow): Option[Record.ActiveChain] = window.marker match {
    case ChainMarker.Absent => None
    case ChainMarker.Cleared => Some(Record.ActiveChain(scope(window), None))
    case ChainMarker.Live(chain) => Some(Record.ActiveChain(scope(window), Some(chain)))
  }

  /** Size the complete shared product row once, with its siblings and kept chunks in the same insertion plan.
    * Preflight first runs [[MongoTransferWorkAcceptedGaps.check]] over both kinds; no single row proves pageability. */
  def prepareWindow(part: Option[(Record.Partial, Bytes)], active: Option[Record.ActiveChain], job: JobBinding, limits: CheckpointLimits): Insertion = {
    val focus = part.map(_._1).orElse(active).getOrElse(throw TransferFailure(Refusal.InvalidRecord, Some(Kind.Partial)))
    val k = key(focus)
    val at = part.map(_._1.window).orElse(active.map(_.window)).get
    demand(active.forall(_.window == at) && at.retry >= 0L && at.window >= 0, Refusal.InvalidRecord, k)
    boundJob(at.run.job, job, k)
    val chain = active.fold(ChainMarker.Absent)(row => row.chain.fold(ChainMarker.Cleared)(ChainMarker.Live.apply))
    val kept = part.map { (row, bytes) =>
      demand(row.profile == job.profile, Refusal.MissingLink, k)
      val text = valueText(row.kept, bytes, ValueForm.SemanticJson, k)
      val json = valueJson(text, row.keptHash, k)
      demand(canonical(json, bytes.size, k) == bytes, Refusal.InvalidBytes, k)
      val chunks = admitted(text, limits, k)
      KeptPartial(row.profile, row.contentHash, row.inputHash, row.attempt, row.windowFragments, row.coveredFragments, row.continuations,
        row.stops, row.chain, row.format, row.keptHash, chunks.size) -> chunks
    }
    val row = StoredWindow(at.run.job, at.run.run, at.retry, at.window, kept.map(_._1), chain)
    plan(Windows.document(row), Windows.inserting(row), k, kept.map(e => row.place -> e._2))
  }

  def bytes(text: String, k: Key): Bytes = {
    demand(text.length <= ValueBytes, Refusal.Limit, k)
    val encoded = try utf8(text) catch { case _: TransferFailure => refuse(Refusal.InvalidBytes, k) }
    demand(encoded.size <= ValueBytes, Refusal.Limit, k)
    encoded
  }
  /** Read an admitted value during preflight/promotion, not the whole source page. The caller supplies the
    * seam's exact (parent, field, offset) accessor. Refuse an oversized announcement before asking for a block. */
  def assemble(row: Record, field: ValueField)(read: Long => IO[Record.ValueBlock]): IO[Bytes] = assembleIn(row, field)(read)
  def assembleStaged(row: Record, field: ValueField)(read: Long => Record.ValueBlock): Bytes =
    assembleIn[SyncIO](row, field)(offset => SyncIO(read(offset))).unsafeRunSync()

  private def assembleIn[F[_]: Sync](row: Record, field: ValueField)(read: Long => F[Record.ValueBlock]): F[Bytes] = Sync[F].defer {
    val k = key(row)
    val value = values(row).find(_._1 == field).map(_._2).getOrElse(refuse(Refusal.InvalidRecord, k))
    value match {
      case Value.Opaque(raw) =>
        demand(raw.size <= BlockBytes, Refusal.InvalidBytes, k)
        Sync[F].pure(raw)
      case Value.SemanticJson(json) => Sync[F].delay(canonical(json, BlockBytes, k)).map { raw =>
        demand(raw.size <= BlockBytes, Refusal.InvalidBytes, k)
        raw
      }
      case Value.Blocked(form, ref) =>
        demand(ref.length > BlockBytes && form == valueForm(row.kind, field), Refusal.InvalidBytes, k)
        demand(ref.length <= ValueBytes, Refusal.Limit, k)
        val check = new ByteCheck(ref)
        def step(out: Bytes): F[Bytes] = Sync[F].defer {
          if (check.offset == ref.length) Sync[F].delay {
            try check.finish() catch { case _: TransferFailure => refuse(Refusal.InvalidBytes, k) }
            out
          }
          else read(check.offset).flatMap { block =>
            demand(block.parent == k && block.field == field && block.offset == check.offset, Refusal.InvalidBytes, k)
            try check.block(block.offset, block.bytes) catch { case _: TransferFailure => refuse(Refusal.InvalidBytes, k) }
            step(out ++ block.bytes)
          }
        }
        step(Vector.empty)
    }
  }
  def valueText(row: Value, bytes: Bytes, form: ValueForm, k: Key): String = {
    demand(bytes.nonEmpty, Refusal.InvalidBytes, k)
    demand(bytes.size <= ValueBytes, Refusal.Limit, k)
    row match {
      case Value.Blocked(actual, ref) =>
        demand(actual == form && bytes.size > BlockBytes && ref == ValueRef(bytes.size.toLong, Digest.hash(bytes)), Refusal.InvalidBytes, k)
      case Value.Opaque(raw) => demand(form == ValueForm.Opaque && bytes.size <= BlockBytes && raw == bytes, Refusal.InvalidBytes, k)
      case Value.SemanticJson(json) => demand(form == ValueForm.SemanticJson && bytes.size <= BlockBytes && canonical(json, bytes.size, k) == bytes, Refusal.InvalidBytes, k)
    }
    try UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toArray)).toString catch { case NonFatal(_) => refuse(Refusal.InvalidBytes, k) }
  }
  private def admitted(text: String, limits: CheckpointLimits, k: Key): Vector[String] = {
    demand(text.length.toLong <= ChunkCount.toLong * limits.chunkChars, Refusal.Limit, k)
    val chunks = try Values.admitted(text, limits) catch {
      case failure: StorageFailure if StorageFailure.classOf(failure).contains(StorageFailureClass.UnitTooLarge) => refuse(Refusal.Limit, k)
    }
    demand(chunks.size <= ChunkCount, Refusal.Limit, k)
    chunks
  }

  /** Bound nesting before any recursive JSON operation. Product kept answers have a fixed shallow shape, and
    * checkpoints must also survive the product's sorted-key printer to verify their own output hash. */
  def valueJson(text: String, hash: String, k: Key): Json = {
    var depth = 0
    var inString = false
    var escaped = false
    text.foreach { ch =>
      if (escaped) escaped = false
      else if (inString && ch == '\\') escaped = true
      else if (ch == '"') inString = !inString
      else if (!inString) {
        if (ch == '[' || ch == '{') { depth += 1; demand(depth <= JsonDepth, Refusal.Limit, k) }
        else if (ch == ']' || ch == '}') depth -= 1
      }
    }
    val json = jsonParser.parse(text).toOption.getOrElse(refuse(Refusal.InvalidBytes, k))
    demand(IndexCheckpoints.hash(json) == hash, Refusal.InvalidBytes, k)
    json
  }
  /** Canonical numbers may expand exponents. Account for the plain decimal width before calling the frozen
    * printer, and cap the result. Kept answer coordinates are small integers, but retained BSON is untrusted. */
  def canonical(json: Json, sourceBytes: Int, k: Key): Bytes = canonical(json, sourceBytes, k, _ => ())
  def canonical(json: Json, sourceBytes: Int, k: Key, admitWidth: Long => Unit): Bytes = {
    demand(sourceBytes <= ValueBytes, Refusal.Limit, k)
    var width = 0L
    def charge(next: Long): Unit = { width += next; demand(width <= ValueBytes, Refusal.Limit, k) }
    def string(value: String): Unit = {
      charge(2L)
      var index = 0
      while (index < value.length) {
        val point = value.codePointAt(index)
        demand(point < Character.MIN_SURROGATE.toInt || point > Character.MAX_SURROGATE.toInt, Refusal.InvalidBytes, k)
        charge(point match {
          case '"' | '\\' | '\b' | '\f' | '\n' | '\r' | '\t' => 2L
          case n if n < 32 => 6L
          case n if n < 128 => 1L
          case n if n < 2048 => 2L
          case n if n < 65536 => 3L
          case _ => 4L
        })
        index += Character.charCount(point)
      }
    }
    def check(value: Json, depth: Int): Unit = {
      demand(depth <= JsonDepth, Refusal.Limit, k)
      value.fold(charge(4), bool => charge(if (bool) 4 else 5), number => {
        demand(number.toString.length <= NumberLexeme, Refusal.Limit, k)
        val decimal = try number.toBigDecimal.getOrElse(refuse(Refusal.InvalidBytes, k)).bigDecimal.stripTrailingZeros() catch {
          case _: ArithmeticException => refuse(Refusal.Limit, k)
        }
        val precision = decimal.precision.toLong
        val scale = decimal.scale.toLong
        val unsigned = if (scale <= 0) precision - scale else if (precision > scale) precision + 1L else scale + 2L
        charge(if (decimal.signum == 0) 1L else unsigned + (if (decimal.signum < 0) 1L else 0L))
      }, string, values => {
        charge(2L + math.max(0, values.size - 1)); values.foreach(check(_, depth + 1))
      }, fields => {
        charge(2L + fields.size + math.max(0, fields.size - 1))
        fields.toIterable.foreach { (name, value) => string(name); check(value, depth + 1) }
      })
    }
    check(json, 0)
    admitWidth(width)
    val encoded = Manifest.canonicalJson(json)
    demand(encoded.size <= width, Refusal.InvalidBytes, k)
    encoded
  }

  def wireValue(form: ValueForm, bytes: Bytes, json: Json): Value =
    if (bytes.size > BlockBytes) Value.Blocked(form, ValueRef(bytes.size.toLong, Digest.hash(bytes)))
    else if (form == ValueForm.Opaque) Value.Opaque(bytes) else Value.SemanticJson(json)
}
