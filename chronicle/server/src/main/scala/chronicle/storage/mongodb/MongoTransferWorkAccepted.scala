package chronicle.storage.mongodb

import chronicle.IndexingStage
import chronicle.api.JobState
import chronicle.storage.transfer.{Backend, ExportWitness, Refusal, TransferFailure}
import chronicle.storage.transfer.ImportClosure.BlockObligation
import chronicle.storage.transfer.Manifest.*
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{ReadUnit, Stored}
import scala.collection.mutable
import scala.util.control.NonFatal

/** Dark WORK product view. The caller checks catalogue, reservation and native head before lending a short
  * majority snapshot. This view does not retain a handle, cache payloads, or issue authority. */
private[mongodb] object MongoTransferWorkAccepted {
  import MongoTransferWorkAcceptedCodec.*
  import MongoTransferWorkAcceptedNative.*
  import Part.{Id as KeyId, Num}

  private def checkAt(unit: ReadUnit, at: ExportWitness.Target): Unit = {
    if (at.reservation.target != at.head.target || at.head.target.backend != Backend.MongoDB || unit.head != at.head.generation)
      throw TransferFailure(Refusal.TargetChanged)
  }
  private def cursor(kind: Kind, at: ExportWitness.Target, after: Option[Cursor]): Option[Key] = after.map { c =>
    try c.check(kind, at.snapshot) catch { case _: TransferFailure => throw TransferFailure(Refusal.InvalidCursor, Some(kind)) }
    c.position.asInstanceOf[CursorPosition.Keyset].last
  }
  private def jobPrefix(kind: Kind, job: UUID, run: UUID): Key = Key(kind, Vector(KeyId(job), KeyId(run)))
  private def windowKey(kind: Kind, job: UUID, run: UUID, epoch: Long, window: Int): Key =
    Key(kind, Vector(KeyId(job), KeyId(run), Num(epoch), Num(window)))
  private def workKey(kind: Kind, at: Coordinates): Key = Key(kind,
    Vector(KeyId(at.job), KeyId(at.run), Num(stage(at.stage, jobPrefix(kind, at.job, at.run)).ordinal), Num(at.window), Num(at.part)))
  private def continuationKey(native: String): Key = checked(Kind.Continuation, None) {
    val parts = StoredKeys.parts(ContinuedRuns.collection, Id, native, 3)
    StoredKeys.id(ContinuedRuns.collection, Id, parts(0))
    jobPrefix(Kind.Continuation, StoredKeys.id(ContinuedRuns.collection, Id, parts(1)), StoredKeys.id(ContinuedRuns.collection, Id, parts(2)))
  }
  private def int(n: Long, k: Key): Int = {
    demand(n >= 0L && n <= Int.MaxValue, Refusal.InvalidCursor, k)
    n.toInt
  }
  private def coordinates(k: Key): Coordinates = k.parts match {
    case Vector(KeyId(job), KeyId(run), Num(stage), Num(window), Num(part)) if stage >= 0 && stage < Stage.values.length =>
      Coordinates(job, run, IndexingStage.valueOf(Stage.fromOrdinal(stage.toInt).toString), int(window, k), int(part, k))
    case _ => refuse(Refusal.InvalidCursor, k)
  }
  private def scope(k: Key): (UUID, UUID, Long, Int) = k.parts match {
    case Vector(KeyId(job), KeyId(run), Num(epoch), Num(window)) if epoch >= 0L => (job, run, epoch, int(window, k))
    case _ => refuse(Refusal.InvalidCursor, k)
  }
  private def nativeKey(k: Key): String = k.kind match {
    case Kind.Checkpoint | Kind.CheckpointRef => coordinates(k).key
    case Kind.Attempt => k.parts match {
      case Vector(KeyId(job), KeyId(run), Num(epoch), Num(window), Num(attempt)) if epoch >= 0L && attempt > 0L =>
        Attempts.key(job, run, epoch, int(window, k), int(attempt, k))
      case _ => refuse(Refusal.InvalidCursor, k)
    }
    case Kind.Partial | Kind.ActiveChain =>
      val (job, run, epoch, window) = scope(k)
      Windows.key(job, run, epoch, window)
    case _ => refuse(Refusal.InvalidCursor, k)
  }

  private final class Read(unit: ReadUnit, nativeRoom: Long) {
    private val budget = new Budget(nativeRoom)
    private val jobs = mutable.Map.empty[UUID, (StoredJob, Boolean)]
    private val sources = mutable.Map.empty[UUID, (String, Boolean)]
    private val revisions = mutable.Set.empty[(UUID, Int)]
    def finish(kind: Kind, k: Option[Key]): Unit = budget.time(kind, k)
    private def raw(c: Collection, id: String, k: Key, max: Int = RowBytes): Option[BsonDocument] = point(unit, c, id, k, budget, max)
    private def required(c: Collection, id: String, k: Key): BsonDocument = raw(c, id, k).getOrElse(refuse(Refusal.MissingLink, k))

    /** The purge writer keeps the job, and then the source's ticket, until all the owned work has been erased.
      * Only their exact binding proves deletion in progress; missing parents are not in themselves evidence. */
    private def source(id: UUID, k: Key): (String, Boolean) = sources.getOrElseUpdate(id, {
      val parent = Stored(Sources.collection.name, sourceBinding(unit, id.toString, k, budget))
      val purging = exists(unit, PurgedSources.queue, id.toString, k, budget)
      demand(parent.flag("tombstone") == purging, Refusal.MissingLink, k)
      parent.text("owner") -> purging
    })
    private def job(id: UUID, k: Key): (StoredJob, Boolean) = jobs.getOrElseUpdate(id, {
      // JobDocs.get is the serving join, which hides purged jobs. Read the bounded native row first so a
      // broken link is never treated as purge. Decode with the same checked product codec as JobDocs.get.
      val held = JobDocs.job(required(JobDocs.collection, id.toString, k))
      val (owner, purged) = source(held.source, k)
      demand(held.id == id && held.owner == owner, Refusal.MissingLink, k)
      if (!purged && !revisions(held.source -> held.revision)) {
        demand(held.revision > 0 && exists(unit, Revisions.collection, Revisions.key(held.source, held.revision), k, budget), Refusal.MissingLink, k)
        revisions += held.source -> held.revision
      }
      held -> !purged
    })
    private def checkedWork(held: StoredWork, k: Key): Boolean = {
      val (parent, live) = job(held.at.job, k)
      demand(describes(held, JobBinding.of(parent)), Refusal.MissingLink, k)
      live
    }

    private lazy val wholeJobsEnded: Set[UUID] = {
      val keys = locators(unit, WindowLeftovers.collection, Kind.Partial,
        keyQuery(keyRange(None), Ascending, LeftoverRows + 1))
      edges(unit, WindowLeftovers.collection, Kind.Partial)
      val jobs = mutable.HashSet.empty[UUID]
      var used = 0L
      keys.zipWithIndex.foreach { (id, index) =>
        val first = checked(Kind.Partial, None)(StoredKeys.id(WindowLeftovers.collection, Id, id))
        val k = jobPrefix(Kind.Partial, first, first)
        demand(index < LeftoverRows, Refusal.Limit, k)
        val row = raw(WindowLeftovers.collection, id, k, (LeftoverBytes - used).toInt).getOrElse(refuse(Refusal.TargetChanged, k))
        val bson = new org.bson.RawBsonDocument(row, new org.bson.codecs.BsonDocumentCodec()).getByteBuffer.remaining()
        used += bson
        demand(used <= LeftoverBytes, Refusal.Limit, k)
        val decoded = checked(Kind.Partial, Some(k))(WindowLeftovers.leftover(row))
        demand(jobs.size.toLong + decoded.jobs.size <= LeftoverMembers, Refusal.Limit, k)
        decoded.jobs.foreach(member => demand(jobs.add(member), Refusal.Duplicate, k))
      }
      jobs.toSet
    }
    private def windowLive(window: StoredWindow, k: Key): Boolean = {
      val (parent, live) = job(window.job, k)
      if (!live) false
      else {
        val exact = EndedWindows.key(window.job, window.run, window.epoch)
        val ended = raw(EndedWindows.collection, exact, k).exists(row => EndedWindows.names(row, window.job, window.run, window.epoch))
        val jobWide = wholeJobsEnded(window.job)
        // A legacy job-wide ticket may be from a retarget, not a revision switch; the failure code is not its scope.
        demand(!jobWide || parent.state == JobState.Failed, Refusal.InvalidRecord, k)
        demand(!ended || !parent.unfinished || parent.run != window.run || parent.retryEpoch > window.epoch, Refusal.InvalidRecord, k)
        if (ended || jobWide) false
        else {
          demand(window.partial.forall(_.profile == parent.profile), Refusal.MissingLink, k)
          true
        }
      }
    }

    def continuation(native: String, k: Key): Option[Record.Continuation] = checked(k.kind, Some(k)) {
      val edge = ContinuedRuns.decode(required(ContinuedRuns.collection, native, k))
      val (parent, live) = job(edge.run._1, k)
      demand(edge.source == parent.source, Refusal.MissingLink, k)
      Option.when(live)(MongoTransferWorkAcceptedCodec.continuation(edge))
    }
    private def own(held: StoredCheckpoint, k: Key): (Bytes, Value) = {
      val raw = text(unit, held.place, held.chunks, k, budget)
      val encoded = bytes(raw, k)
      val json = valueJson(raw, held.output, k)
      budget.time(k)
      encoded -> wireValue(ValueForm.Opaque, encoded, json)
    }
    private def kept(window: StoredWindow, partial: KeptPartial, k: Key): (Bytes, Value) = {
      val raw = text(unit, window.place, partial.chunks, k, budget)
      val encoded = bytes(raw, k)
      val json = valueJson(raw, partial.keptHash, k)
      val canonicalBytes = canonical(json, encoded.size, k, width => budget.expansion(width - encoded.size, k))
      budget.time(k)
      canonicalBytes -> wireValue(ValueForm.SemanticJson, canonicalBytes, json)
    }
    private def work(native: String, k: Key): Option[StoredWork] = raw(Work.collection, native, k).map(Work.work)
    private def reference(row: StoredReference, k: Key): Record.CheckpointRef = {
      val donor = work(row.named.key, k).collect { case own: StoredCheckpoint => own }.getOrElse(refuse(Refusal.MissingLink, k))
      demand(names(row, donor) && checkedWork(donor, k), Refusal.MissingLink, k)
      MongoTransferWorkAcceptedCodec.reference(row, k)
    }
    def workRow(native: String, k: Key): Option[Record] = checked(k.kind, Some(k)) {
      val row = work(native, k).getOrElse(refuse(Refusal.TargetChanged, k))
      if (!checkedWork(row, k)) None
      else row match {
        case held: StoredCheckpoint if k.kind == Kind.Checkpoint => Some(checkpoint(held, own(held, k)._2, k))
        case ref: StoredReference if k.kind == Kind.CheckpointRef => Some(reference(ref, k))
        case _ => refuse(Refusal.InvalidRecord, k)
      }
    }
    def attemptRow(native: String, k: Key): Option[Record.Attempt] = checked(k.kind, Some(k)) {
      val row = Attempts.attempt(required(Attempts.collection, native, k))
      Option.when(job(row.job, k)._2) {
        val record = attempt(row)
        validateAttempt(record, k)
        record
      }
    }
    private def window(native: String, k: Key): Option[StoredWindow] = raw(Windows.collection, native, k).map(Windows.window)
    def windowRow(native: String, k: Key): Option[Record] = checked(k.kind, Some(k)) {
      if (!windowEmits(unit, native, k, budget)) None
      else {
        val row = window(native, k).getOrElse(refuse(Refusal.TargetChanged, k))
        if (!windowLive(row, k)) None
        else if (k.kind == Kind.ActiveChain) marker(row)
        else row.partial.map(p => partial(row, p, kept(row, p, k)._2))
      }
    }
    def block(o: BlockObligation, offset: Long): Bytes = checked(o.parent.kind, Some(o.parent)) {
      val k = o.parent
      val (bytes, value) = (k.kind, o.field, o.form) match {
        case (Kind.Checkpoint, ValueField.Payload, ValueForm.Opaque) =>
          val at = coordinates(k)
          val row = work(at.key, k).collect { case own: StoredCheckpoint => own }.getOrElse(refuse(Refusal.InvalidBytes, k))
          demand(checkedWork(row, k), Refusal.InvalidBytes, k)
          own(row, k)
        case (Kind.Partial, ValueField.Kept, ValueForm.SemanticJson) =>
          val row = window(nativeKey(k), k).filter(windowLive(_, k)).getOrElse(refuse(Refusal.InvalidBytes, k))
          kept(row, row.partial.getOrElse(refuse(Refusal.InvalidBytes, k)), k)
        case _ => refuse(Refusal.InvalidBytes, k)
      }
      demand(value == Value.Blocked(o.form, o.ref), Refusal.InvalidBytes, k)
      val end = math.min(bytes.size.toLong, offset + BlockBytes.toLong)
      bytes.slice(offset.toInt, end.toInt)
    }

    /** Visit the physical work relation without the variant/stage filter of the emitter. An extra live valid
      * row is emitted by its own kind, so the control compares its canonical frame, not just a count. */
    def checkWork(native: String): Unit = checked(Kind.Checkpoint, None) {
      val coordinate = Work.coordinates(Id, native)
      val ownKey = workKey(Kind.Checkpoint, coordinate)
      val row = work(native, ownKey).getOrElse(refuse(Refusal.TargetChanged, ownKey))
      if (checkedWork(row, ownKey)) row match {
        case held: StoredCheckpoint => own(held, ownKey); ()
        case ref: StoredReference => reference(ref, workKey(Kind.CheckpointRef, coordinate)); ()
      }
    }
    def checkWindow(native: String, k: Key): Unit = checked(k.kind, Some(k)) {
      val row = window(native, k).getOrElse(refuse(Refusal.TargetChanged, k))
      if (windowLive(row, k)) row.partial.foreach(p => kept(row, p, k))
    }
    def checkChunk(native: String): Unit = checked(Kind.Checkpoint, None) {
      val (owner, number) = Values.owner(native)
      owner match {
        case Values.Owner.Work(at) =>
          val k = workKey(Kind.Checkpoint, at)
          if (job(at.job, k)._2) {
            val row = work(at.key, k).collect { case own: StoredCheckpoint => own }.getOrElse(refuse(Refusal.MissingLink, k))
            demand(checkedWork(row, k) && number < row.chunks, Refusal.InvalidBytes, k)
          }
        case Values.Owner.Window(jobId, run, epoch, ordinal) =>
          val k = windowKey(Kind.Partial, jobId, run, epoch, ordinal)
          if (job(jobId, k)._2) {
            val row = window(Windows.key(jobId, run, epoch, ordinal), k).getOrElse(refuse(Refusal.MissingLink, k))
            if (windowLive(row, k)) demand(row.partial.exists(number < _.chunks), Refusal.InvalidBytes, k)
          }
      }
    }
  }

  /** BSON key order of UUID text, fixed-width numbers and the two stage names agrees with Manifest.keyOrder.
    * The split equality arms avoid examining even a large prefix of the opposite kind or the other stage. */
  private[mongodb] def workLocators(unit: ReadUnit, k: Kind, after: Option[String]): Vector[String] = {
    val stages = Vector(IndexingStage.Annotation, IndexingStage.Embedding)
    stages.flatMap { stage =>
      val filter = Work.transferRange(stage, k == Kind.CheckpointRef, after)
      locators(unit, Work.collection, k, keyQuery(filter, Work.EmbeddingOwn.keys, Inspected + 1))
    }.sorted(using Keys.textOrder).take(Inspected + 1)
  }
  private def nativeLocators(unit: ReadUnit, c: Collection, k: Kind, after: Option[String], limit: Int): Vector[String] = {
    edges(unit, c, k)
    locators(unit, c, k, keyQuery(keyRange(after), Ascending, limit))
  }
  private def attemptKey(native: String): Key = checked(Kind.Attempt, None) {
    val c = Attempts.collection; val p = StoredKeys.parts(c, Id, native, 5)
    val at = windowKey(Kind.Attempt, StoredKeys.id(c, Id, p(0)), StoredKeys.id(c, Id, p(1)), StoredKeys.long(c, Id, p(2)), StoredKeys.int(c, Id, p(3)))
    at.copy(parts = at.parts :+ Num(StoredKeys.int(c, Id, p(4))))
  }
  private def keyOfWindow(native: String, kind: Kind): Key = checked(kind, None) {
    val c = Windows.collection; val p = StoredKeys.parts(c, Id, native, 4)
    windowKey(kind, StoredKeys.id(c, Id, p(0)), StoredKeys.id(c, Id, p(1)), StoredKeys.long(c, Id, p(2)), StoredKeys.int(c, Id, p(3)))
  }
  private def continuationOrder(unit: ReadUnit): Vector[(Key, String)] = {
    val order = chargedContinuationLocators(unit)(continuationKey).map(native => continuationKey(native) -> native).sortBy(_._1)(using keyOrder)
    order.iterator.zip(order.iterator.drop(1)).foreach { (left, right) =>
      if (left._1 == right._1) refuse(Refusal.Duplicate, right._1)
    }
    order
  }
  private def startIn(order: Vector[(Key, String)], k: Option[Key]): Int = k.fold(0) { start =>
    var lo = 0; var hi = order.size
    while (lo < hi) {
      val mid = (lo + hi) >>> 1
      if (keyOrder.lteq(order(mid)._1, start)) lo = mid + 1 else hi = mid
    }
    lo
  }

  def page(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): Page = {
    checkAt(unit, at)
    val start = cursor(kind, at, after)
    val read = new Read(unit, NativeRoom)
    val (candidates, load) = kind match {
      case Kind.Continuation =>
        val order = continuationOrder(unit)
        (order.iterator.drop(startIn(order, start)).take(Inspected + 1), read.continuation)
      case Kind.Checkpoint | Kind.CheckpointRef =>
        val native = workLocators(unit, kind, start.map(nativeKey)).iterator.map { loc =>
          checked(kind, None)(workKey(kind, Work.coordinates(Id, loc))) -> loc
        }
        (native, read.workRow)
      case Kind.Attempt =>
        val native = nativeLocators(unit, Attempts.collection, kind, start.map(nativeKey), Inspected + 1).iterator.map(loc => attemptKey(loc) -> loc)
        (native, read.attemptRow)
      case Kind.Partial | Kind.ActiveChain =>
        val native = nativeLocators(unit, Windows.collection, kind, start.map(nativeKey), Inspected + 1).iterator.map(loc => keyOfWindow(loc, kind) -> loc)
        (native, read.windowRow)
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
    }
    var rows = Vector.empty[Record]
    var charged = 0L
    var seen = 0
    def done(next: Option[Key]): Page = {
      read.finish(kind, next.orElse(rows.lastOption.map(key)))
      if (rows.isEmpty) next.foreach(refuse(Refusal.Limit, _))
      val out = Page(rows, next.map(_ => Cursor(kind, at.snapshot, CursorPosition.Keyset(key(rows.last)))))
      out.check(kind, after, at.snapshot, bounds)
      out
    }
    while (candidates.hasNext) {
      val (k, loc) = candidates.next()
      if (seen == Inspected || rows.size == bounds.records) return done(Some(k))
      seen += 1
      val observed = try load(loc, k) catch {
        case TransferFailure(Refusal.Limit, _, _) if rows.nonEmpty => return done(Some(k))
      }
      observed match {
        case Some(row) =>
          demand(key(row) == k, Refusal.InvalidRecord, k)
          val framed = encode(row).size.toLong
          if (framed > bounds.bytes - charged) return done(Some(k))
          rows :+= row; charged += framed
        case None => ()
      }
    }
    done(None)
  }

  def productBlock(unit: ReadUnit, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes = {
    checkAt(unit, at)
    val k = obligation.parent
    demand(obligation.binding == at.reservation.binding && obligation.ref.length > BlockBytes && offset >= 0L &&
      offset < obligation.ref.length && offset % BlockBytes == 0L, Refusal.InvalidBytes, k)
    demand(obligation.ref.length <= ValueBytes, Refusal.Limit, k)
    new Read(unit, NativeRoom).block(obligation, offset)
  }

  private enum Sweep(val collection: Collection, val kind: Kind) {
    case Edges extends Sweep(ContinuedRuns.collection, Kind.Continuation)
    case WorkRows extends Sweep(Work.collection, Kind.Checkpoint)
    case AttemptsRows extends Sweep(Attempts.collection, Kind.Attempt)
    case WindowRows extends Sweep(Windows.collection, Kind.Partial)
    case Chunks extends Sweep(Values.collection, Kind.Checkpoint)
  }
  /** Independent native order over each physical collection. Records covered by a permit may fail closed in
    * this pass even when a variant-specific seek could not see them; orphan value ranges are not ignored. */
  def checkProducts(unit: ReadUnit, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = {
    checkAt(unit, at)
    val stamp = at.snapshot.bytes
    def position(sweep: Sweep, loc: String): Bytes = stamp ++ Vector(sweep.ordinal.toByte) ++ utf8(loc)
    val (sweep, start) = after.fold(Sweep.Edges -> Option.empty[String]) { raw =>
      val n = stamp.size
      if (raw.size <= n || raw.size > n + 256 || !raw.startsWith(stamp) || raw(n) < 0 || raw(n) >= Sweep.values.length)
        throw TransferFailure(Refusal.InvalidCursor)
      val loc = try UTF_8.newDecoder().decode(ByteBuffer.wrap(raw.drop(n + 1).toArray)).toString catch {
        case NonFatal(_) => throw TransferFailure(Refusal.InvalidCursor)
      }
      val relation = Sweep.fromOrdinal(raw(n))
      if (loc.nonEmpty) try relation match {
        case Sweep.Edges => continuationKey(loc)
        case Sweep.WorkRows => Work.coordinates(Id, loc)
        case Sweep.AttemptsRows => attemptKey(loc)
        case Sweep.WindowRows => keyOfWindow(loc, Kind.Partial)
        case Sweep.Chunks => Values.owner(loc)
      } catch { case NonFatal(_) => throw TransferFailure(Refusal.InvalidCursor, Some(relation.kind)) }
      relation -> Option.when(loc.nonEmpty)(loc)
    }
    val read = new Read(unit, bounds.bytes)
    if (sweep == Sweep.Edges && start.isEmpty) continuationOrder(unit)
    val rows = nativeLocators(unit, sweep.collection, sweep.kind, start, bounds.records + 1)
    var last = Option.empty[String]
    val scan = rows.take(bounds.records).iterator
    while (scan.hasNext) {
      val loc = scan.next()
      try sweep match {
        case Sweep.Edges => read.continuation(loc, continuationKey(loc)); ()
        case Sweep.WorkRows => read.checkWork(loc)
        case Sweep.AttemptsRows => read.attemptRow(loc, attemptKey(loc)); ()
        case Sweep.WindowRows => read.checkWindow(loc, keyOfWindow(loc, Kind.Partial))
        case Sweep.Chunks => read.checkChunk(loc)
      } catch {
        case TransferFailure(Refusal.Limit, _, _) if last.nonEmpty => return last.map(position(sweep, _))
      }
      last = Some(loc)
    }
    read.finish(sweep.kind, None)
    if (rows.size > bounds.records) last.map(position(sweep, _))
    else Sweep.values.lift(sweep.ordinal + 1).map(position(_, ""))
  }
}
