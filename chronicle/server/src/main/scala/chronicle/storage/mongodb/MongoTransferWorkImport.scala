package chronicle.storage.mongodb

import cats.effect.IO
import cats.syntax.all.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.ImportClosure.*
import java.lang.ref.WeakReference
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{MongoFailure, ReadUnit, Stored, WriteUnit}

private[mongodb] final class MongoTransferWorkImport(bounds: Bounds) extends MongoTransferKindSeam {
  import MongoTransferKindSeam.*
  import MongoTransferWorkImport.*
  import MongoTransferWorkAcceptedCodec.*
  import MongoTransferWorkQueueCodec.{prepareCollector, prepareJob}
  import Part.Id

  val family = FamilyOrder.Work
  val kinds = Supported
  val collections = Vector(JobDocs.collection, Collectors.collection, ContinuedRuns.collection, Work.collection,
    Attempts.collection, Windows.collection, Values.collection, EndedWindows.collection, WindowLeftovers.collection, Rebuilds.requests, Rebuilds.members)
  private val limits = CheckpointLimits.production
  private val shape = new MongoTransferStage(Shape, _ => this)
  private val cohorts = new MongoTransferWorkImportCohorts(bounds, stageSize)

  def stage(row: Record): NativeRow = NativeRow(MongoTransferWorkImportRows.stage(row), row match {
    case r: Record.Job => Vector("revision/profile" -> Keys.of(Keys.id(r.revision.session), Keys.number(r.revision.revision), Keys.text(r.profile)))
    // The control rechecks this envelope in validation; the stage's unique index spans all pages.
    case r: Record.CohortMember => Vector("job/run" -> Keys.of(Keys.id(r.run.job), Keys.id(r.run.run)))
    case _ => Vector.empty
  })
  def restore(kind: Kind, native: BsonDocument): Record = MongoTransferWorkImportRows.restore(kind, native)

  // Successful whole-kind checks may be shared only within the very same immutable view. No locator or
  // payload is cached, and a new view or a preflight retried after refusal can redo the complete check.
  private var censusView = new WeakReference[ExportView](null)
  private var censusDone = Set.empty[Kind]
  private def census(source: ExportView, kind: Kind)(check: => IO[Unit]): IO[Unit] = IO.defer {
    val done = synchronized((censusView.get eq source) && censusDone(kind))
    if (done) IO.unit else check *> IO {
      synchronized {
        if (!(censusView.get eq source)) {
          censusView = new WeakReference(source)
          censusDone = Set.empty
        }
        censusDone += kind
      }
    }
  }
  private def order[A](source: ExportView, kind: Kind, initial: A)(add: (A, Record) => A): IO[Unit] = {
    def loop(after: Option[Cursor], acc: A): IO[Unit] = source.page(kind, after).flatMap { page =>
      page.check(kind, after, source.witness.snapshot, bounds)
      val next = page.records.foldLeft(acc)(add)
      page.next.fold(source.requireUnchanged)(c => loop(Some(c), next))
    }
    loop(None, initial)
  }
  private def windowCensus(source: ExportView): IO[Unit] =
    census(source, Kind.Partial)(MongoTransferWorkAcceptedGaps.check(source, bounds))

  private def frozen(source: ExportView, k: Key): IO[Option[Record]] = {
    val before = predecessor(k).map(p => Cursor(k.kind, source.witness.snapshot, CursorPosition.Keyset(p)))
    source.page(k.kind, before).map { page =>
      page.check(k.kind, before, source.witness.snapshot, bounds)
      page.records.headOption.filter(key(_) == k)
    }
  }
  private def frozenJob(source: ExportView, id: UUID, k: Key): IO[Record.Job] = frozen(source, jobKey(id)).map {
    _.collect { case r: Record.Job => r }.getOrElse(refuse(Refusal.MissingLink, k))
  }
  private def frozenMarker(source: ExportView, k: Key): IO[Option[Record.ActiveChain]] =
    frozen(source, k.copy(kind = Kind.ActiveChain)).map(_.collect { case r: Record.ActiveChain => r })
  private def stagedMarker(view: StageView, k: Key): Option[Record.ActiveChain] =
    view.get(Link.Exact(k.copy(kind = Kind.ActiveChain))).collect { case r: Record.ActiveChain => r }
  private def stagedJob(view: StageView, id: UUID, k: Key): JobBinding =
    view.get(Link.Exact(jobKey(id))).collect { case r: Record.Job => JobBinding.of(r) }.getOrElse(refuse(Refusal.MissingLink, k))
  private def nativeJob(unit: ReadUnit, id: UUID, k: Key): JobBinding = {
    val doc = MongoTransferWorkAcceptedNative.point(unit, JobDocs.collection, id.toString, k, new MongoTransferWorkAcceptedNative.Budget(bounds.bytes))
    val job = doc.map(JobDocs.job).filter(_.id == id).getOrElse(refuse(Refusal.MissingLink, k))
    JobBinding.of(job)
  }
  private def stagedValue(row: Record, field: ValueField, view: StageView): Bytes =
    assembleStaged(row, field)(view.block(key(row), field, _))

  private def measured(plan: Insertion): Cost = Cost(plan.documents, plan.indexEntries, plan.bsonBytes, plan.largestDocument, continuationBytes = 1)
  private def measured(plan: MongoTransferWorkQueueCodec.Insertion): Cost =
    Cost(plan.documents, plan.indexEntries, plan.bsonBytes.toLong, plan.largestDocument, continuationBytes = 1)
  private def stageSize(row: Record): Long = MongoTransferStage.size(shape.document(row))
  private def stageRoom(row: Record, peers: Record*): Unit = {
    val k = key(row)
    val windows = obligations(Shape, row).map { ob =>
      val count = (ob.ref.length - 1) / BlockBytes + 1
      val one = stageSize(Record.ValueBlock(k, ob.field, 0L, Vector(0.toByte))) - 1L
      ob.ref.length + one * count
    }.sum
    demand(stageSize(row) + windows + peers.iterator.map(stageSize).sum <= bounds.bytes, Refusal.Limit, k)
  }

  def cost(row: Record, input: FrozenRecord): IO[Cost] = located(row)(IO.defer {
    val source = input.source
    val k = key(row)
    def job(id: UUID): IO[Record.Job] = frozenJob(source, id, k)
    def value(field: ValueField): IO[Bytes] = assemble(row, field)(input.block(field, _))
    row match {
      case r if MongoTransferWorkImportCohorts.Kinds(r.kind) => cohorts.cost(r, source)
      case r: Record.Job =>
        frozen(source, Key(Kind.Source, Vector(Id(r.revision.session)))).map { peer =>
          val parent = peer.collect { case s: Record.Source => s }.getOrElse(refuse(Refusal.MissingLink, k))
          measured(prepareJob(r, parent))
        }
      case r: Record.Collector =>
        IO(measured(prepareCollector(r))).flatTap { _ =>
          census(source, r.kind)(order(source, r.kind, MongoTransferWorkQueue.CollectorOrderCost()) {
            case (charge, next: Record.Collector) => charge.add(next)
            case _ => refuse(Refusal.InvalidRecord, k)
          })
        }
      case r: Record.Continuation =>
        census(source, r.kind)(order(source, r.kind, MongoTransferWorkAcceptedNative.ContinuationCost()) {
          case (charge, next: Record.Continuation) => charge.add(next)
          case _ => refuse(Refusal.InvalidRecord, k)
        }) *> job(r.run.job).map { peer =>
          stageRoom(r, peer)
          measured(prepareContinuation(r, JobBinding.of(peer)))
        }
      case r: Record.Checkpoint => for {
        collision <- frozen(source, k.copy(kind = Kind.CheckpointRef))
        _ <- IO(demand(collision.isEmpty, Refusal.Duplicate, k))
        peer <- job(r.id.run.job)
        bytes <- value(ValueField.Payload)
      } yield {
        stageRoom(r, peer)
        measured(prepareCheckpoint(r, JobBinding.of(peer), bytes, referenceAtSameKey = false, limits))
      }
      case r: Record.CheckpointRef => for {
        collision <- frozen(source, k.copy(kind = Kind.Checkpoint))
        _ <- IO(demand(collision.isEmpty, Refusal.Duplicate, k))
        peer <- job(r.id.run.job)
        donor <- frozen(source, links(r).collectFirst { case Link.Exact(at) if at.kind == Kind.Checkpoint => at }.get).map {
          _.collect { case at: Record.Checkpoint => at }.getOrElse(refuse(Refusal.MissingLink, k))
        }
        donorJob <- if (r.id.run.job == r.source.run.job) IO.pure(peer) else job(r.source.run.job)
      } yield {
        stageRoom(r, peer, donor, donorJob)
        measured(prepareReference(r, JobBinding.of(peer), donor, JobBinding.of(donorJob), ownAtSameKey = false))
      }
      case r: Record.Attempt => job(r.window.run.job).map { peer =>
        stageRoom(r, peer)
        measured(prepareAttempt(r, JobBinding.of(peer)))
      }
      case r: Record.Partial => for {
        _ <- windowCensus(source)
        peer <- job(r.window.run.job)
        marker <- frozenMarker(source, k)
        bytes <- value(ValueField.Kept)
      } yield {
        // Control fetches the sibling again to erase it atomically; charge both reads and its one deletion.
        stageRoom(r, (Vector(peer) ++ marker ++ marker)*)
        val plan = measured(prepareWindow(Some(r -> bytes), marker, JobBinding.of(peer), limits))
        marker.fold(plan) { sibling =>
          val blocks = obligations(Shape, r).map(b => (b.ref.length - 1L) / BlockBytes + 1L).sum
          demand(2L + blocks <= bounds.records, Refusal.Limit, k)
          plan.copy(documents = plan.documents + 1L, indexEntries = plan.indexEntries + 2L, bsonBytes = plan.bsonBytes + stageSize(sibling))
        }
      }
      case r: Record.ActiveChain => for {
        _ <- windowCensus(source)
        partial <- frozen(source, k.copy(kind = Kind.Partial))
        peer <- job(r.window.run.job)
      } yield {
        stageRoom(r, (Vector(peer) ++ partial)*)
        if (partial.nonEmpty) Cost(0, 0, 0, 0, continuationBytes = 1)
        else measured(prepareWindow(None, Some(r), JobBinding.of(peer), limits))
      }
      case _ => IO.raiseError(TransferFailure(Refusal.InvalidRecord, Some(row.kind)))
    }
  })

  /** A fresh unit after the control has finished its probes and block closure. In particular, do not
    * materialize a blocked kept value in the same unit that just checked semantic block closure. */
  def validate(view: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = checked(row.kind, Some(key(row))) {
    val k = key(row)
    if (position.isEmpty) Some(Inverse) else {
      demand(position.contains(Inverse), Refusal.InvalidCursor, k)
      def job(id: UUID): JobBinding = stagedJob(view, id, k)
      row match {
        case r if MongoTransferWorkImportCohorts.Kinds(r.kind) => cohorts.validate(view, r)
        case r: Record.Job =>
          val peer = view.get(Link.Exact(Key(Kind.Source, Vector(Id(r.revision.session)))))
            .collect { case s: Record.Source => s }.getOrElse(refuse(Refusal.MissingLink, k))
          prepareJob(r, peer)
        case r: Record.Collector => prepareCollector(r)
        case r: Record.Continuation => prepareContinuation(r, job(r.run.job))
        case r: Record.Checkpoint =>
          val collision = view.get(Link.Exact(k.copy(kind = Kind.CheckpointRef))).nonEmpty
          prepareCheckpoint(r, job(r.id.run.job), stagedValue(r, ValueField.Payload, view), collision, limits)
        case r: Record.CheckpointRef =>
          val donorKey = links(r).collectFirst { case Link.Exact(at) if at.kind == Kind.Checkpoint => at }.get
          val donor = view.get(Link.Exact(donorKey)).collect { case at: Record.Checkpoint => at }.getOrElse(refuse(Refusal.MissingLink, k))
          val receiver = job(r.id.run.job)
          val donorJob = if (receiver.id == donor.id.run.job) receiver else job(donor.id.run.job)
          prepareReference(r, receiver, donor, donorJob, view.get(Link.Exact(k.copy(kind = Kind.Checkpoint))).nonEmpty)
        case r: Record.Attempt => prepareAttempt(r, job(r.window.run.job))
        case r: Record.Partial => prepareWindow(Some(r -> stagedValue(r, ValueField.Kept, view)), stagedMarker(view, k), job(r.window.run.job), limits)
        case r: Record.ActiveChain =>
          if (view.get(Link.Exact(k.copy(kind = Kind.Partial))).isEmpty)
            prepareWindow(None, Some(r), job(r.window.run.job), limits)
        case _ => refuse(Refusal.InvalidRecord, k)
      }
      None
    }
  }

  // No parent must have work. Forward links belong to control; shared-coordinate checks are per row
  // above. Product reverse coverage uses independent native sweeps over jobs, continuations and values.
  def coverage(view: StageView, position: Option[Bytes]): Option[Bytes] = {
    if (position.nonEmpty) throw TransferFailure(Refusal.InvalidCursor)
    None
  }

  def promote(unit: WriteUnit, view: StageView, row: Record, position: Option[Bytes]): Promotion = checked(row.kind, Some(key(row))) {
    val k = key(row)
    demand(position.isEmpty, Refusal.InvalidCursor, k)
    def job(id: UUID): JobBinding = nativeJob(unit, id, k)
    var consumed = Vector.empty[Key]
    row match {
      case r if MongoTransferWorkImportCohorts.Kinds(r.kind) => cohorts.promote(unit, r)
      case r: Record.Job =>
        val b = new MongoTransferWorkAcceptedNative.Budget(bounds.bytes)
        val source = Stored(Sources.collection.name, MongoTransferWorkAcceptedNative.sourceBinding(unit, r.revision.session.toString, k, b))
        demand(MongoTransferWorkAcceptedNative.exists(unit, Revisions.collection, Revisions.key(r.revision.session, r.revision.revision), k, b), Refusal.MissingLink, k)
        prepareJob(r, source.text("owner"), source.flag("tombstone")).write(unit)
      case r: Record.Collector => prepareCollector(r).write(unit)
      case r: Record.Continuation => prepareContinuation(r, job(r.run.job)).writes.write(unit)
      case r: Record.Checkpoint =>
        prepareCheckpoint(r, job(r.id.run.job), stagedValue(r, ValueField.Payload, view), referenceAtSameKey = false, limits).writes.write(unit)
      case r: Record.CheckpointRef =>
        val at = coordinates(r.source, k)
        val donor = MongoTransferWorkAcceptedNative.point(unit, Work.collection, at.key, k, new MongoTransferWorkAcceptedNative.Budget(bounds.bytes))
          .map(Work.work).collect { case own: StoredCheckpoint => own }.getOrElse(refuse(Refusal.MissingLink, k))
        demand(describes(donor, job(r.source.run.job)), Refusal.MissingLink, k)
        prepareReference(r, job(r.id.run.job), donor).writes.write(unit)
      case r: Record.Attempt => prepareAttempt(r, job(r.window.run.job)).writes.write(unit)
      case r: Record.Partial =>
        val marker = stagedMarker(view, k)
        prepareWindow(Some(r -> stagedValue(r, ValueField.Kept, view)), marker, job(r.window.run.job), limits).writes.write(unit)
        consumed = marker.toVector.map(key)
      case r: Record.ActiveChain => prepareWindow(None, Some(r), job(r.window.run.job), limits).writes.write(unit)
      case _ => refuse(Refusal.InvalidRecord, k)
    }
    Promotion(None, consumed)
  }

  def page(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], limits: Bounds): Page = kind match {
    case Kind.Job | Kind.Collector => MongoTransferWorkQueue.page(unit, at, kind, after, limits)
    case Kind.CohortRequest | Kind.CohortMember => cohorts.reader(unit, at).page(unit, at, kind, after, limits)
    case _ => MongoTransferWorkAccepted.page(unit, at, kind, after, limits)
  }
  def productBlock(unit: ReadUnit, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes =
    MongoTransferWorkAccepted.productBlock(unit, at, obligation, offset)
  def checkProducts(unit: ReadUnit, at: ExportWitness.Target, after: Option[Bytes], limits: Bounds): Option[Bytes] = after.flatMap(_.headOption) match {
    case None if after.isEmpty =>
      MongoTransferWorkQueue.checkProducts(unit, at, None, limits).map(QueueSweep ++ _).orElse(Some(AcceptedSweep))
    case Some(0) if after.exists(_.size > 1) =>
      MongoTransferWorkQueue.checkProducts(unit, at, after.map(_.tail), limits).map(QueueSweep ++ _).orElse(Some(AcceptedSweep))
    case Some(1) =>
      MongoTransferWorkAccepted.checkProducts(unit, at, after.map(_.tail).filter(_.nonEmpty), limits).map(AcceptedSweep ++ _).orElse(Some(CohortSweep))
    case Some(2) =>
      cohorts.reader(unit, at).checkProducts(unit, at, after.map(_.tail).filter(_.nonEmpty), limits).map(CohortSweep ++ _)
    case _ => throw TransferFailure(Refusal.InvalidCursor)
  }
}

private[mongodb] object MongoTransferWorkImport {
  import Part.{Id, Num}
  import MongoTransferWorkAcceptedCodec.refuse
  val Supported = Set(Kind.Job, Kind.Collector, Kind.Continuation, Kind.Checkpoint, Kind.CheckpointRef, Kind.Attempt, Kind.Partial, Kind.ActiveChain) ++ MongoTransferWorkImportCohorts.Kinds
  private val Shape = Digest.hash(Vector.empty)
  private val Inverse: Bytes = Vector(0)
  private val QueueSweep: Bytes = Vector(0)
  private val AcceptedSweep: Bytes = Vector(1)
  private val CohortSweep: Bytes = Vector(2)
  private def jobKey(id: UUID): Key = Key(Kind.Job, Vector(Id(id)))
  private def located[A](row: Record)(work: IO[A]): IO[A] = work.adaptError {
    case e: TransferFailure if e.range.isEmpty => e.copy(kind = Some(row.kind), range = Some(rangeOf(key(row))))
    case e: MongoFailure if e.kind == MongoFailure.Kind.StoredRow => TransferFailure(Refusal.InvalidRecord, Some(row.kind), Some(rangeOf(key(row))))
  }

  /** One exclusive seek to the adjacent key on the valid coordinate grid. Carry across zero-valued
    * components without giving the PostgreSQL codecs negative ordinals or an unknown stage tag. */
  private def predecessor(k: Key): Option[Key] = {
    def prior(p: Part): Option[Part] = p match {
      case Id(id) if id.getLeastSignificantBits != 0L => Some(Id(new UUID(id.getMostSignificantBits, id.getLeastSignificantBits - 1L)))
      case Id(id) if id.getMostSignificantBits != 0L => Some(Id(new UUID(id.getMostSignificantBits - 1L, -1L)))
      case _: Id => None
      case Num(n) if n > 0L => Some(Num(n - 1L))
      case Num(0L) => None
      case _ => refuse(Refusal.InvalidRecord, k)
    }
    def maximum(i: Int): Part = k.parts(i) match {
      case _: Id => Id(new UUID(-1L, -1L))
      case _: Num if i == 2 && (k.kind == Kind.Checkpoint || k.kind == Kind.CheckpointRef) => Num(Stage.values.length - 1L)
      case _: Num if i == 2 && (k.kind == Kind.Partial || k.kind == Kind.ActiveChain) => Num(Long.MaxValue)
      case _: Num => Num(Int.MaxValue.toLong)
      case _ => refuse(Refusal.InvalidRecord, k)
    }
    k.parts.indices.reverseIterator.flatMap { i =>
      prior(k.parts(i)).map(p => k.copy(parts = k.parts.take(i) ++ Vector(p) ++ (i + 1 until k.parts.size).map(maximum)))
    }.nextOption()
  }
}
