package chronicle.storage.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import chronicle.{ArchiveProjection, Wire as ApiWire}
import chronicle.api.{IngestRequest, Message}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{EngineConfig, ReadLimits, ReadView}
import ponygirls.retrieval.clickhouse.ClickHouseManifestReverse
import ponygirls.retrieval.{Incarnation, SourceProjection}
import scala.collection.mutable

/** Explicit import part; a mixed search transfer needs a dispatcher outside this part. */
private[clickhouse] final class ClickHouseTransferSearchHeads(config: EngineConfig, runBounds: Bounds, defaultIndexing: Boolean)
    extends ClickHouseTransfer.FrozenAdmission {
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferSearchHeadsRows.*
  private val products = new ClickHouseTransferSearchHeadsPromotion(config, defaultIndexing)
  private val readback = new ClickHouseTransferSearchHeadsRead(products)
  private val ScratchRoom = 1024L
  private val CensusCopies = 6L
  private val CoverageBytes = 2 * java.lang.Long.BYTES
  private val LifeRowCharge = Measure.HeaderBytes + 256L // kind, encoded namespace, and canonical UUID key
  val family = FamilyOrder.Search
  val kinds = ClickHouseTransferSearchHeadsRows.kinds
  val tables = products.tables
  val groups = Map.empty[Logical, GroupLimit]
  export ClickHouseTransferSearchHeadsRows.{stage, restore}
  export readback.{page, checkProducts}

  private def fromRevision(s: Record.Source, rev: Record.Revision, k: Key, stamp: Option[Instant]): (IngestRequest, SourceProjection) = checked(k) {
    need(k, !s.tombstone && rev.id == RevisionId(s.session, s.revision), Refusal.MissingLink)
    val request = ClickHouseTransferArchiveProducts.envelope(k, semantic(rev.envelope, k))
    request -> projected(s.session, s.revision, s.owner, s.sourceKey, request, stamp, k)
  }
  private def timestamp(row: Record, origin: ArchiveOrigin, i: Int, k: Key): Option[Instant] = checked(k) {
    row match {
      case r: Record.Message if r.origin == origin && r.position == i =>
        val message = ApiWire.decode(Message.codecJson, semantic(r.message, k))
        need(k, r.id == message.id, Refusal.MissingLink)
        ArchiveProjection.parsedTime(message.timestamp)
      case _ => refuse(k, Refusal.MissingLink)
    }
  }
  private def frozenExact(v: ExportView, keyAt: Key, prev: Key, k: Key): IO[Record] = {
    val after = Some(Cursor(keyAt.kind, v.witness.snapshot, CursorPosition.Keyset(prev)))
    v.page(keyAt.kind, after).map { pg =>
      pg.check(keyAt.kind, after, v.witness.snapshot, runBounds)
      pg.records.headOption.filter(key(_) == keyAt).getOrElse(refuse(k, Refusal.MissingLink))
    }
  }
  private def time(v: ExportView, rev: Record.Revision, k: Key, parent: Record => Unit): IO[Option[Instant]] = rev.prefix match {
    case Some(p) => IO.pure(p.messageTime)
    case None => IO.defer {
      need(k, rev.messages >= 0 && rev.messages <= LegacyMessages, Refusal.Limit)
      (0 until rev.messages).toVector.traverse { i =>
        frozenExact(v, messageKey(rev.origin, i), messageKey(rev.origin, i - 1), k).map { row =>
          parent(row)
          timestamp(row, rev.origin, i, k)
        }
      }.map(_.flatten.maxOption)
    }
  }
  private def frozenProjection(v: ExportView, s: Record.Source, k: Key, parent: Record => Unit): IO[(IngestRequest, SourceProjection)] = {
    val id = RevisionId(s.session, s.revision)
    frozenExact(v, revisionKey(id), revisionKey(id.copy(revision = id.revision - 1)), k).flatMap {
      case rev: Record.Revision =>
        parent(rev)
        time(v, rev, k, parent).map(fromRevision(s, rev, k, _))
      case _ => IO.raiseError(TransferFailure(Refusal.MissingLink, Some(k.kind), Some(rangeOf(k))))
    }
  }
  private val noCost = Cost(0, 0, 0, 0, 0, Vector.empty, CoverageBytes, Set.empty, 0)

  /** The census is charged before retaining a scratch candidate. It is local to preflight and discarded
    * after deriving the exact frame proofs and per-step capacity. No payload is kept as reopen authority. */
  def admitFrozen(source: ExportView, manifest: SealedManifest): IO[ClickHouseTransfer.FrozenPlan] =
    admitNamespace(source, manifest, None)

  private[clickhouse] def admitNamespace(source: ExportView, manifest: SealedManifest,
    dispatch: Option[ClickHouseTransferSearchDispatch.Census]): IO[ClickHouseTransfer.FrozenPlan] = IO.defer {
    val evidence = mutable.LinkedHashMap.empty[Key, Record]
    val charged = mutable.Map.empty[Key, (Digest, Cost)]
    var room = runBounds.bytes
    var sources = 0
    var lifeBytes = 0L
    var lives = 0
    val lifeRoom = ReadLimits.of(config.maxAnswerBytes).answerBytes.min(ClickHouseManifestReverse.MaxPageBytes)
    need(focus(Logical.IndexExpectation), lifeRoom > 0L, Refusal.Limit)
    def scan(kind: Logical)(each: Record => IO[Unit]): IO[Unit] = {
      val summary = dispatch.map(_ => new KindAccumulator(kind))
      def at(after: Option[Cursor]): IO[Unit] = IO.defer {
        source.page(kind, after).flatMap { page =>
          IO {
            page.check(kind, after, source.witness.snapshot, runBounds)
            summary.foreach { acc =>
              page.records.foreach(acc.add)
              if (page.next.isEmpty) need(Key(kind, Vector.empty), acc.finish() == manifest.kinds(kind.ordinal), Refusal.ManifestMismatch)
            }
          } *> page.records.traverse_(each) *> page.next.fold(IO.unit)(next => at(Some(next)))
        }
      }
      at(None)
    }
    def save(row: Record, cost: Cost): Unit = charged.update(key(row), Digest.hash(encode(row)) -> cost)
    def retain(row: Record): Unit = {
      val k = key(row)
      val wire = encode(row).size.toLong
      need(k, wire <= (room - ScratchRoom) / CensusCopies, Refusal.Limit)
      val size = wire * CensusCopies + ScratchRoom
      dispatch.foreach(_.charge(k, size))
      admissible(row)
      need(k, evidence.put(k, row).isEmpty, Refusal.Duplicate)
      room -= size
    }
    def prove(s: Record.Source): IO[Unit] = IO.defer {
      import ClickHouseTransferRows.pack
      import ClickHouseTransferStage.given
      var work = 0L
      def priceRead(row: Record, native: NativeRow): Unit = {
        val token = source.witness.snapshot.hex
        val size = utf8(pack(ClickHouseTransferStage.Frame(token, token, native.document))).size.toLong
        // The link closure and the family may both restore a frame in one control unit.
        work += 2L * size
        need(key(row), work <= runBounds.bytes, Refusal.Limit)
      }
      def parent(r: Record): Unit = priceRead(r, ClickHouseTransferArchiveImportFrames.stage(r))
      def search(r: Record): Unit = priceRead(r, dispatch.fold(stage(r))(_.seam.stage(r)))
      parent(s)
      val k = expectationKey(s.session)
      sources += 1
      need(k, sources <= SourceRows, Refusal.Limit)
      val found = evidence.remove(k).map(_.asInstanceOf[Record.IndexExpectation])
      val life = found.fold(Incarnation.Initial)(r => Incarnation(r.incarnation, r.live))
      val named = found.flatMap(_.installation)
      val p = if (s.tombstone) IO.pure(None) else frozenProjection(source, s, k, parent).map(Some(_))
      p.map { projection =>
        val candidate = expect(s.session, s.owner, projection.map(_._2), life, named)
        need(k, candidate.isDefined == found.isDefined, Refusal.MissingLink)
        need(k, found == candidate, Refusal.ManifestMismatch)
        found.foreach { r =>
          // The reverse census pages every stored life, dead ones included.
          if (Incarnation(r.incarnation, r.live) != Incarnation.Initial) {
            lives += 1
            lifeBytes += LifeRowCharge
            need(k, lives <= ClickHouseManifestReverse.MaxPageRows && lifeBytes <= lifeRoom, Refusal.Limit)
          }
          search(r)
          save(r, products.cost(r))
        }
        named.foreach { id =>
          val at = installationKey(id)
          val installation = evidence.remove(at).getOrElse(refuse(at, Refusal.MissingLink)).asInstanceOf[Record.IndexInstallation]
          val (req, p) = projection.getOrElse(refuse(at, Refusal.MissingLink))
          need(at, installation.incarnation == life.epoch, Refusal.MissingLink)
          proveInstallation(installation, p)
          search(installation)
          p.chunks.zipWithIndex.foreach { (chunk, slot) =>
            val k = slotKey(id, slot, chunk.id)
            val row = evidence.remove(k).getOrElse(refuse(k, Refusal.InvalidDensity)).asInstanceOf[Record.IndexPiece]
            provePiece(row, installation, p)
            search(row)
            save(row, noCost)
          }
          save(installation, products.cost(installation, p, req, runBounds))
        }
      }
    }
    kinds.toVector.sortBy(_.id).traverse_(k => scan(k)(r => IO {
      if (dispatch.forall(_.keeps(r))) retain(r)
    })) *> scan(Logical.Source) {
      case s: Record.Source => prove(s)
      case r => IO(refuse(key(r), Refusal.InvalidRecord))
    } *> IO {
      evidence.keysIterator.nextOption().foreach { k =>
        refuse(k, if (k.kind == Logical.IndexPiece) Refusal.InvalidDensity else Refusal.MissingLink)
      }
      val proved = charged.toMap
      new ClickHouseTransfer.FrozenPlan {
        def cost(row: Record, input: FrozenRecord): IO[Cost] = IO {
          val k = key(row)
          val (hash, cost) = proved.getOrElse(k, refuse(k, Refusal.MissingLink))
          need(k, hash == Digest.hash(encode(row)), Refusal.ManifestMismatch)
          cost
        }
      }
    }
  }
  def cost(row: Record, input: FrozenRecord): IO[Cost] = IO(refuse(key(row), Refusal.NotReady))

  private def exact(view: StageView, target: Key, k: Key): Record = view.get(Link.Exact(target)).getOrElse(refuse(k, Refusal.MissingLink))
  private def stagedSource(view: StageView, session: UUID, k: Key): Record.Source = exact(view, sourceKey(session), k).asInstanceOf[Record.Source]
  private def stagedProjection(view: StageView, s: Record.Source, k: Key): SourceProjection = {
    val r = exact(view, revisionKey(RevisionId(s.session, s.revision)), k).asInstanceOf[Record.Revision]
    val latest = r.prefix match {
      case Some(p) => p.messageTime
      case None =>
        need(k, r.messages >= 0 && r.messages <= LegacyMessages, Refusal.Limit)
        (0 until r.messages).iterator.flatMap { i => timestamp(exact(view, messageKey(r.origin, i), k), r.origin, i, k) }.maxOption
    }
    fromRevision(s, r, k, latest)._2
  }
  def validate(view: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = checked(key(row)) {
    val k = key(row)
    need(k, position.isEmpty, Refusal.InvalidCursor)
    admissible(row)
    row match {
      case r: Record.IndexExpectation =>
        val s = stagedSource(view, r.session, k)
        val p = Option.unless(s.tombstone)(stagedProjection(view, s, k))
        need(k, expect(s.session, s.owner, p, Incarnation(r.incarnation, r.live), r.installation).contains(r), Refusal.ManifestMismatch)
        r.installation.foreach(id => exact(view, installationKey(id), k))
      case r: Record.IndexInstallation =>
        val s = stagedSource(view, r.id.session, k)
        val e = exact(view, expectationKey(r.id.session), k).asInstanceOf[Record.IndexExpectation]
        need(k, e.installation.contains(r.id) && e.live && e.incarnation == r.incarnation, Refusal.MissingLink)
        val p = stagedProjection(view, s, k)
        proveInstallation(r, p)
        p.chunks.zipWithIndex.foreach { (chunk, i) =>
          val at = slotKey(r.id, i, chunk.id)
          val piece = view.get(Link.Exact(at)).getOrElse(refuse(at, Refusal.InvalidDensity)).asInstanceOf[Record.IndexPiece]
          provePiece(piece, r, p)
        }
      case r: Record.IndexPiece =>
        val i = exact(view, installationKey(r.installation), k).asInstanceOf[Record.IndexInstallation]
        val s = stagedSource(view, i.id.session, k)
        provePiece(r, i, stagedProjection(view, s, k))
      case _ => refuse(k, Refusal.UnrepresentableStaging)
    }
    None
  }
  def coverage(view: StageView, position: Option[Bytes]): Option[Bytes] = {
    val after = position.map { bytes =>
      need(focus(Logical.IndexExpectation), bytes.size == CoverageBytes, Refusal.InvalidCursor)
      val buf = java.nio.ByteBuffer.wrap(bytes.toArray)
      sourceKey(new UUID(buf.getLong(), buf.getLong()))
    }
    view.next(Logical.Source, Vector.empty, after).map { row =>
      val s = row.asInstanceOf[Record.Source]
      val k = expectationKey(s.session)
      if (!s.tombstone) need(k, view.get(Link.Exact(k)).nonEmpty, Refusal.MissingLink)
      java.nio.ByteBuffer.allocate(CoverageBytes).putLong(s.session.getMostSignificantBits).putLong(s.session.getLeastSignificantBits).array().toVector
    }
  }
  def promote(unit: ReadView, view: StageView, row: Record, position: Option[Bytes]): Promotion = {
    val k = key(row)
    admissible(row)
    row match {
      case r: Record.IndexExpectation =>
        need(k, position.isEmpty, Refusal.InvalidCursor)
        val s = products.archive(unit, r.session, k)
        val p = s.toOption.map(products.projection(unit, _, k)._2)
        need(k, expect(r.session, s.fold(identity, _.owner), p, Incarnation(r.incarnation, r.live), r.installation).contains(r), Refusal.ManifestMismatch)
        products.establish(r)
      case r: Record.IndexInstallation =>
        val s = products.liveArchive(unit, r.id.session, k)
        val (request, projection) = products.projection(unit, s, k)
        proveInstallation(r, projection)
        products.promote(unit, r, projection, request, position)
      case _: Record.IndexPiece =>
        need(k, position.isEmpty, Refusal.InvalidCursor)
        products.noChange
      case _ => refuse(k, Refusal.UnrepresentableStaging)
    }
  }
  def productBlock(unit: ReadView, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes =
    refuse(obligation.parent, Refusal.UnrepresentableStaging)
}
