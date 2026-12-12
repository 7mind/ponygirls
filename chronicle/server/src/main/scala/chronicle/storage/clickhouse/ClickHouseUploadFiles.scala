package chronicle.storage.clickhouse

import chronicle.{ResumableSha256, Uploads}
import chronicle.api.UploadPhase
import chronicle.storage.files.{BoundedBlocks, ByteFailure, ImmutableBytes, ObjectId, OwnerIdentity, OwnerScope, ReservedObjectBytes, RootBinding,
  Sha256, Shard, WriterGeneration, WriterToken}
import java.security.MessageDigest
import java.util.UUID
import ponygirls.clickhouse.{ReadView, Row, WriteView}
import scala.util.control.NonFatal

private[clickhouse] object ClickHouseUploadFiles {
  import ChronicleKinds.*
  import ClickHouseFileRows.*
  import ClickHouseFilePlacement.{pendingBytes, proofCuts}
  import Disposition.*

  val ReserveUnit = "reserveUploadFile"
  val FailUnit = "failUploadFile"
  private val DummyUuid = new UUID(0L, 0L)
  val DummyId: ObjectId = ObjectId(0L, 0L)
  private val DummyHash = Sha256("f" * (Sha256.Size * 2))
  private val ProofAnswerBytes = 512L
  private val ProofPageRows = 256

  def checkAttempt(view: ReadView, a: StoredUpload, selected: Option[RootBinding]): Unit = {
    checkPlacement(archiveRoot(view), selected)
    if (a.root != selected) bindingFailure()
  }
  def checkBase(base: StoredRevision, root: Option[RootBinding]): Unit =
    if (RevRow.rawEncoding(base.rawState)._1 != root) bindingFailure()

  final case class ObjectPlan(binding: RootBinding, source: UUID, epoch: UUID, segment: Int, from: Long, length: Long, upload: UploadOwner) {
    def owner(sha: Sha256, generation: WriterGeneration): Owner = Owner(source, epoch, segment, 0, from, length, sha, generation)
    def proofs(id: ObjectId): Iterator[SliceProof] = proofCuts(from, length).map((start, bytes) => SliceProof(id, start, bytes, DummyHash))
    private def shape(disposition: Disposition, ticket: Option[UUID], lease: Option[Long]): Row = objectRow(binding,
      Entry(DummyId, disposition, Some(owner(DummyHash, WriterGeneration(DummyUuid))), ticket, lease, Some(upload)))
    def reserveRow: Row = shape(Pending, None, Some(Long.MaxValue))
    def claimRow: Row = shape(UploadClaim, Some(DummyUuid), None)
    def acceptRows: List[Row] = shape(UploadNamed, None, None) ::
      proofs(DummyId).map(privateProof).toList
  }

  final case class Installed(reservation: Entry, proofs: Vector[SliceProof])

  /** The disk capability chooses/probes an ID, then calls the archive before creating either name. No callback
    * from the writer thread calls the byte store's caller-thread staging interface. */
  def install[A](storage: ClickHouseStorage, placement: ClickHouseFilePlacement, plan: ObjectPlan, raw: Array[Byte])
    (admit: WriteView => Unit)(accept: Installed => Either[Throwable, (A, Boolean)]): A = {
    val bytes = placement.bytes match {
      case reserved: ReservedObjectBytes => reserved
      case _ => throw ByteFailure.Invalid("filesystem upload placement lacks reserved puts")
    }
    val generation = UUID.randomUUID()
    val token = WriterToken(OwnerIdentity(plan.source, OwnerScope.Attempt, plan.upload.id), WriterGeneration(generation),
      Shard((generation.getMostSignificantBits >>> 56).toInt))
    val digest = MessageDigest.getInstance("SHA-256")
    check(plan.binding == placement.binding && raw.length.toLong == plan.length)
    val sha = Sha256.fromBytes(digest.digest(raw))
    val owner = plan.owner(sha, token.generation)
    bytes.withStaging(token) {
      var confirmed = Option.empty[Entry]
      def failed(): Unit = confirmed.foreach { reservation => storage.unit(FailUnit) { view =>
        checkRoot(view, plan.binding)
        check(get(view, plan.binding, reservation.id).contains(reservation))
        view.put(objectRow(plan.binding, reservation.copy(disposition = Failed, lease = None)))
      }}
      def unsubmitted(error: Throwable): Nothing = {
        try failed() catch { case NonFatal(settlement) if settlement ne error => error.addSuppressed(settlement) }
        throw Failures.ofStore(error)
      }
      val made = try bytes.putReserved(plan.binding, token,
        BoundedBlocks(plan.length, Some(sha), raw.grouped(ImmutableBytes.MaxBlockBytes))) { id =>
        confirmed = Some(storage.unit(ReserveUnit) { view =>
          admit(view)
          checkRoot(view, plan.binding)
          get(view, plan.binding, id).foreach(_ => throw ByteFailure.Collision(id))
          val reservation = Entry(id, Pending, Some(owner), None, Some(Math.addExact(view.stamp, ClickHouseFilePlacement.NameLease.toMillis)), Some(plan.upload))
          view.put(objectRow(plan.binding, reservation))
          reservation
        })
      } catch { case NonFatal(error) => unsubmitted(error) }
      val installed = try {
        val reservation = confirmed.getOrElse(invalid())
        check(made.id == reservation.id && made.id.shard == token.shard && made.length == plan.length && made.sha256 == sha)
        val proofs = plan.proofs(made.id).map { cut =>
          digest.update(raw, Math.toIntExact(cut.from - plan.from), Math.toIntExact(cut.length))
          cut.copy(sha = Sha256.fromBytes(digest.digest()))
        }.toVector
        Installed(reservation, proofs)
      } catch { case NonFatal(error) => unsubmitted(error) }
      val (answer, named) = accept(installed).fold(unsubmitted, identity)
      if (!named) failed()
      answer
    }
  }

  def name(view: WriteView, a: StoredUpload, part: StoredUploadPart, installed: Installed): Unit = {
    val root = a.root.getOrElse(bindingFailure())
    val e = installed.reservation
    check(part.file.contains(e.id) && get(view, root, e.id).contains(e))
    validate(e, a, part)
    val until = e.lease.getOrElse(invalid())
    if (view.stamp >= until) throw Uploads.expired
    view.relyOnLease(until)
    installed.proofs.foreach(p => view.put(privateProof(p)))
    view.put(objectRow(root, e.copy(disposition = UploadNamed, lease = None)))
  }

  def validate(e: Entry, a: StoredUpload, p: StoredUploadPart): Owner = {
    val o = e.owner.getOrElse(invalid())
    val s = p.segment.getOrElse(invalid())
    check(p.file.contains(e.id) && p.upload == a.id && e.upload.contains(UploadOwner(a.id, p.ordinal)) &&
      o.source == a.source && s.source == a.source && o.epoch == a.epoch && s.epoch == a.epoch &&
      o.segment == s.number && o.file == 0 && s.raw == List(RawRange(0, o.start, o.length)))
    o
  }

  private def named(view: ReadView, a: StoredUpload, p: StoredUploadPart): (Entry, Owner) = {
    val e = get(view, a.root.getOrElse(bindingFailure()), p.file.getOrElse(invalid())).filter(_.disposition == UploadNamed).getOrElse(invalid())
    e -> validate(e, a, p)
  }

  def proofRows(view: ReadView, objectId: ObjectId, owner: Owner): Vector[(Row, SliceProof)] = {
    val width = (view.maxAnswerBytes / ProofAnswerBytes).max(1L).min(ProofPageRows.toLong).toInt
    def page(after: Option[String]): Vector[Row] = view.range(UploadFileProof.page(keyId(objectId))(after, width))
    val cuts = proofCuts(owner.start, owner.length)
    val rows = Iterator.iterate(page(None))(prev => if (prev.size == width) page(prev.lastOption.map(_.key)) else Vector.empty)
      .takeWhile(_.nonEmpty).flatten.map { r =>
        val p = privateProof(objectId, r)
        check(cuts.hasNext && cuts.next() == (p.from -> p.length))
        r -> p
      }.toVector
    check(!cuts.hasNext)
    rows
  }

  final case class Promotion(entry: Entry, owner: Owner, proofs: Vector[(Row, SliceProof)]) {
    def rows: Long = proofs.size.toLong * 2L + 2L
    def name(view: WriteView, root: RootBinding): Unit = {
      proofs.foreach { (row, proof) =>
        view.put(span(owner.source, owner.epoch, owner.file, proof))
        view.delete(row.kind, row.key)
      }
      view.put(owned(owner.source, entry.id))
      view.put(objectRow(root, entry.copy(disposition = Named, upload = None)))
    }
  }

  def promotion(view: ReadView, a: StoredUpload, p: StoredUploadPart): Promotion = {
    val (e, o) = named(view, a, p)
    Promotion(e, o, proofRows(view, e.id, o))
  }

  /** Reconstruct at most a block fragment, working backwards through the private ordinals, then through the
    * declared base's ordinary spans. The larger reads authenticate each touched bucket slice, not the whole object. */
  def resume(view: ReadView, a: StoredUpload, base: Option[StoredRevision], placement: ClickHouseFilePlacement): ResumableSha256 = {
    val mid = a.frontier.rawState.getOrElse(invalid())
    check(ClickHouseFilePlacement.validMidstate(mid, a.rawEnd))
    val size = pendingBytes(a.rawEnd)
    val tail = new Array[Byte](size)
    val from = a.rawEnd - size
    val baseEnd = base.fold(0L)(_.files.head.bytes)
    check(a.rawEnd >= baseEnd && a.rawEnd - baseEnd == a.rawBytes)
    var at = a.rawEnd
    var ordinal = a.parts
    var segment = a.frontier.segments
    while (at > from.max(baseEnd)) {
      ordinal -= 1
      check(ordinal >= 0)
      val p = view.get(Part.name, Part.key(a.id, ordinal)).map(ClickHouseUploadRows.part).getOrElse(invalid())
      check(p.upload == a.id && p.ordinal == ordinal && p.ends.exists(_.raw == at) && p.lengths.isEmpty)
      p.segment.foreach { s =>
        segment -= 1
        check(s.number == segment && s.source == a.source && s.epoch == a.epoch && s.raw.isEmpty == p.file.isEmpty)
      }
      p.file.foreach { id =>
        val (_, owner) = named(view, a, p)
        check(owner.end == at && owner.start >= baseEnd)
        placement.bytes.read(id, owner.length, 0)
        val begin = from.max(owner.start)
        val digest = MessageDigest.getInstance("SHA-256")
        proofCuts(begin, at - begin).foreach { (logical, _) =>
          val start = (logical / ProofBytes * ProofBytes).max(owner.start)
          val proof = view.get(UploadFileProof.name, UploadFileProof.key(keyId(id), start)).map(privateProof(id, _)).getOrElse(invalid())
          val bucketEnd = start + (Long.MaxValue - start).min(ProofBytes - start % ProofBytes)
          check(proof.from == start && proof.until == owner.end.min(bucketEnd))
          val bytes = placement.bytes.read(id, proof.from - owner.start, Math.toIntExact(proof.length))
          if (bytes.length.toLong != proof.length) throw ByteFailure.Short(id)
          check(Sha256.fromBytes(digest.digest(bytes)) == proof.sha)
          val end = at.min(proof.until)
          System.arraycopy(bytes, Math.toIntExact(logical - proof.from), tail, Math.toIntExact(logical - from), Math.toIntExact(end - logical))
        }
        at = begin
      }
    }
    if (at > from) {
      val rev = base.getOrElse(invalid())
      val file = rev.files.head
      check(at == baseEnd)
      val window = placement.window(view, RawFiles.Manifest(rev.source, rev.revision, rev.binding, rev.epoch, rev.segments,
        List(chronicle.api.RawFileInfo(0, file.path, file.sha256, file.bytes)), Some(placement.binding)), 0, from, baseEnd)
      check(window.length.toLong == baseEnd - from)
      System.arraycopy(window, 0, tail, 0, window.length)
    }
    ResumableSha256.resume(Content.unhex(mid) ++ tail)
  }

  def ended(a: StoredUpload): Boolean = a.phase != UploadPhase.Open && a.phase != UploadPhase.Committed
}
