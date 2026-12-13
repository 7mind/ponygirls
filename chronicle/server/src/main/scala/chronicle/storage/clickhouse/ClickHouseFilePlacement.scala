package chronicle.storage.clickhouse

import chronicle.{Check, IndexProfileCatalog, ResumableSha256}
import chronicle.api.{IngestReceipt, IngestRequest}
import chronicle.storage.files.{BoundedBlocks, ByteFailure, DiskImmutableBytes, ImmutableBytes, ObjectId, OwnerIdentity, OwnerScope, RootBinding, Sha256,
  Shard, WriterGeneration, WriterToken}
import java.nio.ByteBuffer
import java.nio.file.Path
import java.security.MessageDigest
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseFailure, Parameter, ReadLimits, ReadView, Row, SnapshotQuery, SnapshotTable, WriteView}
import ponygirls.runtime.RuntimeFailure
import ponygirls.storage.{StorageFailure as UnitFailure, StorageFailureClass as UnitClass}
import scala.concurrent.duration.*
import scala.util.control.NonFatal

private[clickhouse] object ClickHouseFilePlacement {
  import ChronicleKinds.*
  import ClickHouseFileRows.*
  import Disposition.*

  /** A reservation is live for this interval after attesting the installed IDs. Expiry refuses naming; it never
    * turns a pending ID into an orphan that can be erased. */
  val NameLease: FiniteDuration = 5.minutes
  val ReserveUnit = "reserveRawFiles"
  val PublishUnit = "publishRawFiles"
  val FailUnit = "failRawFiles"
  private val ProofPageRows = 1024
  /** Every kind of the archive except the two this very unit's layout step has just put: a first adoption needs
    * none of the others to hold a row, whether or not the layout row survives. */
  private val Populated: Set[String] = All.iterator.map(_.name).toSet - Layout.name - Epoch.name
  private val AnswerPerSlice = 384L // fixed-width ASCII keys, object IDs and hash, JSON framing and byte count
  private val HashStateBytes = 8 * Integer.BYTES + java.lang.Long.BYTES
  private val HashBlockBytes = 64
  private val DummyGeneration = new UUID(0L, 0L)
  private val DummySha = Sha256("f" * (Sha256.Size * 2))
  private val DummyId = ObjectId(0L, 0L)

  final case class Delta(file: Int, from: Long, length: Long, content: String, chars: Int)
  final case class Prepared(binding: RootBinding, id: ObjectId, owner: Owner, proofs: Vector[SliceProof])
  final case class Whole(placement: ClickHouseFilePlacement, token: WriterToken, resume: StoredRevision => ResumableSha256)

  private final case class Opened(bytes: ImmutableBytes, confirm: () => Unit, release: () => Unit)

  /** The root reservation is part of start's unit. Only the explicit dark resource opens or adopts the directory,
    * after that unit commits. Other starts do not replace the reservation or take ownership of an adopted root. */
  final class Selection private[ClickHouseFilePlacement] (reserved: () => RootBinding, checkAdoptable: RootBinding => Unit,
      inspect: RootBinding => Unit, open: Root => Opened) extends AutoCloseable {
    private var active = Option.empty[(ClickHouseFilePlacement, () => Unit)]
    def start(view: WriteView, current: Option[Root], unprepared: Boolean): Unit = current match {
      case Some(value) => inspect(value.binding)
      case None =>
        if (!unprepared || view.hasAnyKind(Populated)) bindingFailure()
        val binding = reserved()
        checkAdoptable(binding)
        view.put(rootRow(Root(binding, ready = false)))
    }
    def activate(storage: ClickHouseStorage): Unit = synchronized {
      if (active.nonEmpty) throw ByteFailure.Busy("ClickHouse file placement is already open")
      val current = storage.reading(view => archiveRoot(view).getOrElse(bindingFailure()))
      inspect(current.binding)
      val Opened(bytes, confirm, release) = open(current)
      try {
        if (!current.ready) storage.writing { view =>
          if (!archiveRoot(view).contains(current)) bindingFailure()
          view.put(rootRow(current.copy(ready = true)))
        }
        confirm()
        active = Some(new ClickHouseFilePlacement(current.binding, bytes) -> release)
      } catch { case NonFatal(error) =>
        try release() catch { case NonFatal(suppressed) if suppressed ne error => error.addSuppressed(suppressed) }
        throw error
      }
    }
    def placement: ClickHouseFilePlacement = synchronized { active.map(_._1).getOrElse(bindingFailure()) }
    def close(): Unit = synchronized { active.foreach(_._2()); active = None }
  }
  def disk(path: Path): Selection = diskWith(DiskImmutableBytes.reserve(path, _), DiskImmutableBytes.checkAdoptable(path, _),
    DiskImmutableBytes.adopt(path, _), DiskImmutableBytes.openExclusive(path, _))

  def diskWith(reserve: UUID => RootBinding, checkAdoptable: RootBinding => Unit, adopt: RootBinding => Unit,
      openExclusive: RootBinding => DiskImmutableBytes): Selection = new Selection(
    () => reserve(UUID.randomUUID()), checkAdoptable, binding => {
      val current = reserve(binding.archive)
      if (current.device != binding.device || current.inode != binding.inode) bindingFailure()
    }, current => {
      if (!current.ready) adopt(current.binding)
      val bytes = openExclusive(current.binding)
      Opened(bytes, () => bytes.confirmOrdinaryRoot(), () => bytes.close())
    })
  def withBytes(binding: RootBinding, bytes: ImmutableBytes): Selection = new Selection(() => binding, _ => (),
    current => if (current != binding) bindingFailure(), _ => Opened(bytes, () => (), () => ()))

  private def cuts(from: Long, total: Long): Iterator[(Long, Long)] = new Iterator[(Long, Long)] {
    private var at = from
    private val end = from + total
    def hasNext: Boolean = at < end
    def next(): (Long, Long) = {
      if (!hasNext) throw new NoSuchElementException("raw proof blocks")
      val start = at
      at += (ProofBytes - at % ProofBytes).min(end - at)
      start -> (at - start)
    }
  }

  /** Budget the two separate blocks before installation. Fixed-width generated IDs and digests can be counted
    * exactly without materializing either proofs or the escaped raw payload. */
  def costs(binding: RootBinding, source: UUID, epoch: UUID, number: Int, deltas: List[Delta], limits: StorageLimits): (Long, Long) = {
    def count(rows: Iterator[Row]): (Long, Long) = rows.foldLeft(0L -> 0L) { case ((versions, bytes), row) =>
      if (RawFiles.maxControlLine(row) > limits.rawUnitRowJson) RawFiles.oversized("raw-index", "a filesystem raw row exceeds the control row bound")
      (versions + 1L) -> (bytes + Measure.of(row))
    }
    def dummy(d: Delta): Owner = Owner(source, epoch, number, d.file, d.from, d.length, DummySha, chronicle.storage.files.WriterGeneration(DummyGeneration))
    val reserve = count(deltas.iterator.map(d => objectRow(binding, Entry(DummyId, Pending, Some(dummy(d)), None, Some(Long.MaxValue)))))
    if (reserve._1 + 1L > limits.unitRows || reserve._2 + Measure.HeaderBytes > limits.unitBytes)
      RawFiles.oversized("raw-index", "filesystem raw reservations exceed the control block bound")
    count(deltas.iterator.flatMap { d =>
      Iterator(objectRow(binding, Entry(DummyId, Named, Some(dummy(d)), None)), owned(source, DummyId)) ++
        cuts(d.from, d.length).map((from, length) => span(source, epoch, d.file, SliceProof(DummyId, from, length, DummySha)))
    })
  }

  def resume(view: ReadView, placement: ClickHouseFilePlacement, previous: StoredRevision): ResumableSha256 = {
    val (root, state) = RevRow.rawEncoding(previous.rawState)
    if (!root.contains(placement.binding)) bindingFailure()
    checkRoot(view, placement.binding)
    val saved = state.filter(_.length == HashStateBytes * 2).map(Content.unhex).getOrElse(invalid())
    val length = ByteBuffer.wrap(saved).getLong(HashStateBytes - java.lang.Long.BYTES)
    val entry = previous.files.head
    check(length == entry.bytes && length >= 0)
    val pending = length % HashBlockBytes
    val tail = if (pending == 0L) Array.emptyByteArray else
      placement.window(view, RawFiles.Manifest(previous.source, previous.revision, previous.binding, previous.epoch, previous.segments,
        List(chronicle.api.RawFileInfo(0, entry.path, entry.sha256, length)), root), 0, length - pending, length)
    val digest = ResumableSha256.resume(saved ++ tail)
    check(Content.hex(digest.digest) == entry.sha256)
    digest
  }
  def midstate(hash: ResumableSha256): String = Content.hex(hash.state.take(HashStateBytes))
  def validMidstate(state: String, length: Long): Boolean = state.length == HashStateBytes * 2 && length >= 0L &&
    state.forall(c => (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')) &&
    ByteBuffer.wrap(Content.unhex(state)).getLong(HashStateBytes - java.lang.Long.BYTES) == length
  def pendingBytes(length: Long): Int = (length % HashBlockBytes).toInt
  def proofCuts(from: Long, length: Long): Iterator[(Long, Long)] = cuts(from, length)

  def reserve(view: WriteView, binding: RootBinding, extents: List[Prepared]): Unit = {
    checkRoot(view, binding)
    val lease = Math.addExact(view.stamp, NameLease.toMillis)
    extents.foreach { p =>
      check(p.binding == binding)
      get(view, binding, p.id).foreach(_ => throw ByteFailure.Collision(p.id))
      view.put(objectRow(binding, Entry(p.id, Pending, Some(p.owner), None, Some(lease))))
    }
  }
  def failed(view: WriteView, binding: RootBinding, extents: List[Prepared]): Unit = {
    checkRoot(view, binding)
    extents.foreach { p =>
      val current = get(view, binding, p.id).filter(e => e.disposition == Pending && e.owner.contains(p.owner)).getOrElse(invalid())
      view.put(objectRow(binding, current.copy(disposition = Failed, lease = None)))
    }
  }

  /** Called on the engine thread with immutable evidence, while the caller still owns the shard scope. */
  def name(view: WriteView, segment: StoredSegment, p: Prepared): Unit = {
    val o = p.owner
    check(o.source == segment.source && o.epoch == segment.epoch && o.segment == segment.number &&
      segment.raw.contains(RawRange(o.file, o.start, o.length)))
    val current = get(view, p.binding, p.id).filter(e => e.disposition == Pending && e.owner.contains(o))
      .getOrElse(throw ByteFailure.Busy("filesystem raw writer is fenced"))
    val until = current.lease.getOrElse(invalid())
    if (view.stamp >= until) throw ByteFailure.Busy("filesystem raw writer has expired")
    view.relyOnLease(until)
    p.proofs.foreach { proof =>
      val row = span(o.source, o.epoch, o.file, proof)
      view.put(row)
    }
    view.put(owned(o.source, p.id))
    view.put(objectRow(p.binding, current.copy(disposition = Named, lease = None)))
  }

  /** A failure thrown while constructing a block, or one the engine documents as leaving nothing of the unit (the
    * unit did not start, the server refused its block, the unit was refused before it was sent), is positive evidence
    * that the block did not commit. Everything else that ends the unit, above all `outcome-unknown` and a lost reply,
    * and everything after the commit (a hook of the caller) is not used to settle an ID. */
  final class Unsubmitted(val error: Throwable) extends RuntimeException(error)
  def refused(error: Throwable): Boolean = error match {
    case failure: UnitFailure => failure.failureClass != UnitClass.OutcomeUnknown
    case _: ClickHouseFailure => true
    case failure: RuntimeFailure => Set("admission-full", "admission-timeout", "runtime-closed").contains(failure.code)
    case _ => false
  }
  private final class Replay(val receipt: IngestReceipt) extends RuntimeException
}

private[clickhouse] final class ClickHouseFilePlacement(val binding: RootBinding, val bytes: ImmutableBytes) {
  import ChronicleKinds.*
  import ClickHouseFileRows.*
  import ClickHouseFilePlacement.*

  def ingest(storage: ClickHouseStorage, catalog: IndexProfileCatalog, owner: String, key: String, request: IngestRequest, snapshot: IngestRequest,
      digest: String, ready: Ingested.Admitted, source: UUID, budget: Ingest.RawBudget, staged: StagedRevision => Unit): IngestReceipt = {
    // Refuse by binding before the physical scope is entered, from the admission's own reading of the archive.
    checkPlacement(ready.placement, Some(binding))
    ready.head.foreach(previous => if (RevRow.rawEncoding(previous.rawState)._1 != Some(binding)) bindingFailure())
    val generation = UUID.randomUUID()
    val token = WriterToken(OwnerIdentity(source, OwnerScope.Writer, request.requestId), WriterGeneration(generation),
      Shard((generation.getMostSignificantBits >>> 56).toInt))
    def resumeBase(previous: StoredRevision): ResumableSha256 = storage.reading { view =>
      Ingest.read(view, catalog, storage.indexingPolicy, storage.limits, owner, key, request, snapshot, digest, Some(source), revision = true) match {
        case Ingested.Replayed(receipt) => throw new Replay(receipt)
        case admission: Ingested.Admitted =>
          Check(admission.head.contains(previous), "internal", "head changed before filesystem raw append")
          resume(view, this, previous)
      }
    }
    try bytes.withStaging(token) {
      val whole = Whole(this, token, resumeBase)
      val plan = Content.plan(owner, source, ready.head, ready.described, snapshot, storage.limits, budget.filesystem, Some(whole))
      val rows = storage.staging(plan)
      val extents = rows.segment.toList.flatMap(_.rawExtents)
      if (extents.nonEmpty) storage.unit(ReserveUnit)(reserve(_, binding, extents))
      def settle(): Unit = if (extents.nonEmpty) storage.unit(FailUnit)(failed(_, binding, extents))
      try {
        try staged(rows) catch { case NonFatal(error) => throw new Unsubmitted(error) }
        val (receipt, named) = storage.publishFiles { view =>
          val receipt = Ingest.commit(view, catalog, storage.indexingPolicy, storage.limits, owner, key, request, snapshot, digest, rows)(storage.nameHead)
          // A receipt replay in the naming unit puts no name. A fresh publication answers from its own writes.
          val named = extents.headOption.exists(p => get(view, binding, p.id).exists(_.disposition == Disposition.Named))
          receipt -> named
        }
        if (!named) settle()
        receipt
      } catch {
        case notSent: Unsubmitted =>
          try settle() catch { case NonFatal(error) if error ne notSent.error => notSent.error.addSuppressed(error) }
          throw Failures.ofStore(notSent.error)
      }
    } catch { case replay: Replay => replay.receipt }
  }

  def prepare(token: WriterToken, source: UUID, epoch: UUID, segment: Int, d: Delta): Prepared = {
    val hash = MessageDigest.getInstance("SHA-256")
    val whole = MessageDigest.getInstance("SHA-256")
    val proofs = Vector.newBuilder[(Long, Long, Sha256)]
    val slices = cuts(d.from, d.length)
    var (from, size) = slices.next()
    var left = size
    val blocks = RawFiles.blocks(d.content, d.chars, d.length)
    val made = bytes.put(token, BoundedBlocks(d.length, None, blocks.blocks.map { block =>
      whole.update(block)
      var at = 0
      while (at < block.length) {
        val take = left.min(block.length - at).toInt
        check(take > 0)
        hash.update(block, at, take)
        at += take
        left -= take
        if (left == 0) {
          proofs += ((from, size, Sha256.fromBytes(hash.digest())))
          if (slices.hasNext) { val next = slices.next(); from = next._1; size = next._2; left = size }
        }
      }
      block
    }))
    check(left == 0 && !slices.hasNext && made.id.shard == token.shard && made.length == d.length && made.sha256 == Sha256.fromBytes(whole.digest()))
    Prepared(binding, made.id, Owner(source, epoch, segment, d.file, d.from, d.length, made.sha256, token.generation),
      proofs.result().map((from, length, sha) => SliceProof(made.id, from, length, sha)))
  }

  def window(view: ReadView, manifest: RawFiles.Manifest, file: Int, from: Long, until: Long): Array[Byte] = {
    if (!manifest.root.contains(binding)) bindingFailure()
    val logicalEnd = manifest.files.lift(file).getOrElse(invalid()).bytes
    check(from >= 0L && until > from && until <= logicalEnd && until - from <= RawFiles.windowBytes(view.maxAnswerBytes))
    val prefixes = (from / ProofBytes to (until - 1) / ProofBytes).toList.map(FileSpan.prefix(manifest.id, manifest.epoch, file, _))
    val keyStart = prefixes.head.length + 1L
    val pageSize = (view.maxAnswerBytes / AnswerPerSlice).max(1L).min(ProofPageRows.toLong)
    def page(after: String): Vector[(String, SliceProof)] = view.select(SnapshotQuery(
      "SELECT key, s1, n1, body, toUInt64OrZero(substring(key, {keyStart:UInt64})) AS start FROM raw_slices " +
        "WHERE key > {after:String} AND start < {end:UInt64} AND (start >= {begin:UInt64} OR n1 > {begin:UInt64} - start) " +
        "ORDER BY key LIMIT {page:UInt32}", List(SnapshotTable.under("raw_slices", FileSpan.name, prefixes)), List(
        "keyStart" -> Parameter.Whole(keyStart), "after" -> Parameter.Text(after), "begin" -> Parameter.Whole(from),
        "end" -> Parameter.Whole(until), "page" -> Parameter.Whole(pageSize)))) { row =>
      val key = row.text("key")
      key -> sliceProof(manifest.id, manifest.epoch, file, key, row.text("s1"), row.whole("n1"), row.text("body"))
    }
    val pointBatch = (ReadLimits.of(view.maxAnswerBytes).answerBytes / 1024L).max(1L).min(ReadLimits.MaxKeys.toLong).toInt
    var at = from
    val result = new Array[Byte]((until - from).toInt)
    val digest = MessageDigest.getInstance("SHA-256")
    // Batch the proof and owner work; a valid window has no fixed limit on the number of short deltas.
    val pages = Iterator.iterate(page(prefixes.head))(last => if (last.size == pageSize) page(last.last._1) else Vector.empty)
    pages.takeWhile(_.nonEmpty).foreach { batch =>
      val slices = batch.map(_._2)
      val ids = slices.map(_.id).distinct
      val owners = ids.grouped(pointBatch).flatMap { batch =>
        val found = view.getAll(batch.map(id => FileObject.name -> FileObject.key(keyId(id))), Nil).rows
        batch.zip(found).map { (id, row) =>
          val e = row.map(entry(binding, _)).getOrElse(invalid())
          check(e.id == id && e.disposition == Disposition.Named)
          val o = e.owner.getOrElse(invalid())
          check(o.source == manifest.id && o.epoch == manifest.epoch && o.segment < manifest.segments && o.file == file && o.end <= logicalEnd)
          id -> o
        }
      }.toMap
      slices.foreach { proof =>
        val owner = owners(proof.id)
        val block = proof.from / ProofBytes * ProofBytes
        check(proof.from == block.max(owner.start) && proof.until == owner.end.min(block + (Long.MaxValue - block).min(ProofBytes)))
        check(proof.from.max(from) == at && proof.until.min(until) > at)
        at = proof.until.min(until)
      }
      ids.foreach(id => bytes.read(id, owners(id).length, 0))
      slices.foreach { proof =>
        val data = bytes.read(proof.id, proof.from - owners(proof.id).start, proof.length.toInt)
        if (data.length != proof.length) throw ByteFailure.Short(proof.id)
        check(Sha256.fromBytes(digest.digest(data)) == proof.sha)
        val start = proof.from.max(from)
        System.arraycopy(data, (start - proof.from).toInt, result, (start - from).toInt, (proof.until.min(until) - start).toInt)
      }
    }
    check(at == until)
    result
  }
}
