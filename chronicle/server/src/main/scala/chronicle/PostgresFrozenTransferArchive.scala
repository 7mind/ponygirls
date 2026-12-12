package chronicle

import cats.effect.IO

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import PostgresFrozenTransferRead.*
import PostgresTransferBlockSeam.*
import PostgresTransferFence.ReadSession
import PostgresTransferOrderSeam.{Index, Partition}
import PostgresTransferRenderSeam.Renderer
import java.nio.ByteBuffer
import java.sql.ResultSet
import java.time.{Instant, OffsetDateTime}
import java.util.UUID

/** Private readers. The caller owns the checked transaction and the order/block directory handles. */
private[chronicle] final class PostgresFrozenTransferArchive(witness: Frozen, renderer: Renderer, order: Index,
  fileReads: PostgresFrozenTransferArchiveFiles.Reads) extends KindReader {
  import PostgresFrozenTransferArchive.*
  private val prepared = new PostgresFrozenTransferArchiveOrder(order, fileReads)
  val kinds: Set[Kind] = directKinds ++ prepared.kinds + Kind.Revision

  def prepareStep(s: ReadSession, frozen: Frozen, kind: Kind): Boolean = {
    requireRead(frozen == witness, Refusal.SourceChanged, kind)
    prepared.prepareStep(s, frozen, kind)
  }
  def compareStep(s: ReadSession, frozen: Frozen, kind: Kind): Boolean = {
    requireRead(frozen == witness, Refusal.SourceChanged, kind)
    prepared.compareStep(s, frozen, kind)
  }
  def orderKinds: Set[Kind] = PostgresFrozenTransferArchive.orderKinds
  def storeFileWindow(s: ReadSession, frozen: Frozen, file: FileId, offset: Long, length: Int): Bytes = {
    val c = new UnitRead(s, Kind.File, frozen.header.placement)
    c.need(c.placement == Placement.Store, Refusal.Placement)
    fileReads.window(c, prepared.fileCut(c, frozen, file), offset, length)
  }

  /** The caller holds the matching exclusive root for this entire IO and rechecks it outside SQL in
    * `checkRoot`. Each Files slice independently checks the whole Frozen witness under the fence.
    * The filled prefix of this window is never returned, cached, or made durable. */
  def fileWindow(fence: PostgresTransferFence, frozen: Frozen, file: FileId, offset: Long, length: Int,
    checkRoot: IO[Unit]): IO[Bytes] = frozen.header.placement match {
    case Placement.Store => fence.readFrozen(frozen)(s => storeFileWindow(s, frozen, file, offset, length))
    case Placement.Files(_) => IO.defer {
      requireRead(length >= 0 && length <= BlockBytes, Refusal.InvalidBytes, Kind.File)
      val result = new Array[Byte](length)
      def next(filled: Int): IO[Bytes] = (checkRoot *> fence.readFrozen(frozen) { s =>
        val c = new UnitRead(s, Kind.File, frozen.header.placement)
        val consumed = fileReads.externalSlice(c, prepared.fileCut(c, frozen, file), offset, result, filled)
        c.need(consumed == result.length || consumed > filled, Refusal.InvalidBytes)
        if (consumed == result.length) Right(result.toVector) else Left(consumed)
      }).flatMap {
        case Right(bytes) => IO.pure(bytes)
        case Left(consumed) => next(consumed)
      }
      next(0)
    }
  }

  def parents(s: ReadSession, frozen: Frozen, kind: Kind, after: Option[Cursor], bounds: Bounds): ParentPage = {
    val ctx = new UnitRead(s, kind, frozen.header.placement)
    ctx.need(frozen == witness, Refusal.SourceChanged)
    val snap = ExportWitness.Source(frozen).snapshot
    val at = after.map { c => c.check(kind, snap); c.position match {
      case CursorPosition.Keyset(last) => last
      case _ => ctx.fail(Refusal.InvalidCursor)
    }}
    val next: Option[Key] => Option[Candidate] = kind match {
      case Kind.Source | Kind.Revision | Kind.IngestReceipt | Kind.TerminalUpload | Kind.UploadPart =>
        val layout = directOrder(kind)
        requireOrders(s, Vector(layout))
        cursor => direct(ctx, layout, cursor)
      case _ => prepared.reader(ctx, frozen)
    }
    val origins = Option.when(kind == Kind.Message)(prepared.legacyEvidence(ctx, frozen))
    // Legacy snapshot selections still detoast a whole snapshot. Only proved Messages batch like epoch rows.
    val single = kind == Kind.Revision || kind == Kind.RevisionFile || kind == Kind.FileBlock ||
      kind == Kind.File || kind == Kind.Origin || kind == Kind.TerminalUpload
    val limit = if (single) 1 else math.min(bounds.records, 2)
    val records = Vector.newBuilder[Record]
    val entries = Vector.newBuilder[PreparedField]
    var framed = 0L; var native = 0L; var consumed = 0; var examined = 0
    var prior = at; var ended = false; var shortened = false
    while (consumed < limit && !ended && !shortened) {
      val loaded = try next(prior) catch {
        case TransferFailure(Refusal.Limit, _, _) if consumed > 0 => shortened = true; None
      }
      if (!shortened) loaded match {
        case None => ended = true
        case Some(candidate) =>
          examined += 1
          val rowLookup = legacyRow(ctx, candidate.key, origins.getOrElse(ctx.fail(Refusal.NotReady)))
          val proven = try Some(prove(ctx, candidate, rowLookup)) catch {
            case TransferFailure(Refusal.Limit, _, _) if consumed > 0 => None
          }
          proven match {
            case Some((row, fields, charged)) =>
              native += charged
              val frame = encode(row).size.toLong
              if (frame > bounds.bytes - framed) shortened = true
              else {
                records += row; entries ++= fields; prior = Some(key(row)); consumed += 1
                framed += frame
                row match {
                  case Record.Message(_: ArchiveOrigin.Legacy, _, _, _) if !rowLookup => shortened = true
                  case _ => ()
                }
              }
            case None => shortened = true
          }
      }
    }
    ctx.need(ended || consumed > 0, Refusal.Limit)
    val page = Page(records.result(), Option.when(!ended)(Cursor(kind, snap, CursorPosition.Keyset(prior.get))))
    page.check(kind, after, snap, bounds)
    ParentPage(ReadPage(page, examined, native, framed), entries.result())
  }

  private def legacyRow(c: UnitRead, parent: Key, origins: => Partition): Boolean = (parent.kind, parent.parts) match {
    case (Kind.Message, Vector(Part.Archive(ArchiveOrigin.Legacy(id)), Part.Num(position))) =>
      prepared.legacyRow(c, origins, id, c.count(position))
    case _ => false
  }

  private def prove(ctx: UnitRead, candidate: Candidate, rowLookup: Boolean): (Record, Vector[PreparedField], Long) = {
    val fields = Vector.newBuilder[PreparedField]
    var charge = candidate.charge
    val values = candidate.datums.map { case (field, locator) =>
      val admitted = renderer.admit(ctx.s, ctx.kind, datum(ctx, candidate.key, field, locator, rowLookup))
      val proof = admitted.prove()
      charge += admitted.nativeCharge.textBytes
      val value = if (proof.ref.length <= BlockBytes) Value.SemanticJson(proof.json) else {
        fields += PreparedField(Entry(candidate.key, field, ValueForm.SemanticJson, proof.ref, locator), Grid.Datum)
        Value.Blocked(ValueForm.SemanticJson, proof.ref)
      }
      value -> proof.json
    }
    val row = candidate.materialize(values)
    ctx.need(key(row) == candidate.key)
    (row, fields.result(), charge)
  }

  def block(s: ReadSession, entry: Entry, window: Window): Bytes = {
    val ctx = new UnitRead(s, entry.parent.kind, Placement.Store) // datum locators never read raw bytes
    val offset = window match {
      case Window.Datum(at) => at
      case _ => ctx.fail(Refusal.InvalidBytes)
    }
    val expectedForm = valueForm(ctx.kind, entry.field)
    ctx.need(entry.form == expectedForm)
    val rowLookup = legacyRow(ctx, entry.parent, prepared.legacyEvidence(ctx, witness))
    val order = ctx.kind match {
      case Kind.Message => entry.parent.parts.headOption match {
        case Some(Part.Archive(ArchiveOrigin.Epoch(_))) => EpochMessages
        case Some(Part.Archive(ArchiveOrigin.Legacy(_))) => if (rowLookup) LegacyPositions else Revisions
        case _ => ctx.fail(Refusal.InvalidRecord)
      }
      case _ => directOrder(ctx.kind)
    }
    requireOrders(s, (if (order == EpochMessages) Vector(Revisions, order) else Vector(order)))
    renderer.admit(s, ctx.kind, datum(ctx, entry.parent, entry.field, entry.locator, rowLookup)).window(entry.ref, offset)
  }

  private def direct(ctx: UnitRead, order: Ordered, cursor: Option[Key]): Option[Candidate] = {
    val start = cursor.map(k => directArgs(ctx, k))
    val costs = ctx.kind match {
      case Kind.Source => charge(accountFieldBytes("owner"), accountFieldBytes("source_key"))
      case Kind.IngestReceipt => charge(accountFieldBytes("owner"), accountFieldBytes("source_key"), accountFieldBytes("digest"))
      case Kind.TerminalUpload => charge(accountFieldBytes("owner"), accountFieldBytes("source_key"), accountFieldBytes("failure"),
        accountFieldBytes("declaration_digest"), accountFieldBytes("message_time"))
      case Kind.UploadPart => charge(accountFieldBytes("sha256"))
      case Kind.Revision => charge()
      case _ => ctx.fail(Refusal.SourceLayout)
    }
    val columns = ctx.kind match {
      case Kind.Source => "id,owner,source_key,revision,published,tombstone"
      case Kind.Revision => "session_id,revision"
      case Kind.IngestReceipt => "owner,source_key,request_id,digest"
      case Kind.TerminalUpload => "id,owner,source_key,request_id,attempt,session_id,epoch,append,declaration_digest,base_count,base_raw_bytes,base_records,base_message_bytes,base_fragment_count,messages,raw_bytes,records,message_bytes,fragment_count,raw_state,message_chain,message_time,parts,max_record_index,phase,receipt IS NOT NULL,failure,expires_at,terminal_at,files_binding"
      case Kind.UploadPart => "upload,ordinal,sha256,messages_end,raw_end,records_end"
      case _ => ctx.fail(Refusal.SourceLayout)
    }
    val range = RowRange(order, ctx.table(order), start, costs, columns)
    ctx.one(range.sizeProbe(1))(_.getLong(1)).map { bytes =>
      ctx.need(bytes > 0 && bytes <= NativeBytes, Refusal.Limit)
      // Do not execute nested lookups on a partially loaded JDBC ResultSet.
      val make = ctx.must(range.payload(1))(r => decodeDirect(ctx, r, bytes))
      make()
    }
  }

  private def decodeDirect(c: UnitRead, r: ResultSet, charged: Long): () => Candidate = c.kind match {
    case Kind.Source =>
      val row = Record.Source(c.uuid(r, 1), c.text(r, 2), c.text(r, 3), r.getInt(4), c.optId(r, 5), r.getBoolean(6))
      () => plain(row, charged)
    case Kind.Revision =>
      val id = RevisionId(c.uuid(r, 1), r.getInt(2))
      () => {
        val m = revision(c, id)
        val p = m.prefix.map { p =>
          val full = if (m.external) fileReads.revisionState(c, m, p) else p.rawState
          p.copy(rawState = full)
        }
        val k = Key(c.kind, Vector(Part.Id(id.session), Part.Num(id.revision)))
        Candidate(k, charged, Vector(ValueField.Envelope -> locator(c, k))) { values =>
          val (value, json) = values.head
          val digest = json.hcursor.get[Option[String]]("digest").fold(_ => c.fail(Refusal.InvalidRecord), identity)
          Record.Revision(id, m.binding, m.origin, digest, value, p, m.messages, m.files)
        }
      }
    case Kind.IngestReceipt =>
      val owner = c.text(r, 1); val src = c.text(r, 2); val request = c.uuid(r, 3); val digest = c.text(r, 4)
      val k = Key(c.kind, Vector(Part.Text(owner), Part.Text(src), Part.Id(request)))
      () => Candidate(k, charged, Vector(ValueField.Result -> locator(c, k))) { values =>
        Record.IngestReceipt(owner, src, request, digest, values.head._1)
      }
    case Kind.TerminalUpload =>
      val upload = c.uuid(r, 1); val owner = c.text(r, 2); val source = c.text(r, 3); val req = c.uuid(r, 4)
      val attempt = r.getInt(5); val session = c.uuid(r, 6); val epoch = c.uuid(r, 7); val append = r.getBoolean(8)
      val digest = c.text(r, 9); val base = UploadBase(r.getInt(10), r.getLong(11), r.getInt(12), r.getLong(13), r.getLong(14))
      val rawEnd = c.add(base.rawBytes, r.getLong(16))
      val end = Prefix(c.count(c.add(base.messageCount, r.getInt(15))), c.count(c.add(base.recordCount, r.getInt(17))),
        rawEnd, c.add(base.messageBytes, r.getLong(18)), c.add(base.fragmentCount, r.getLong(19)),
        c.rawState(r.getBytes(20), rawEnd, c.bound(r.getBytes(30))), c.digest(r, 21), c.parsedTime(r, 22))
      val parts = r.getInt(23); val max = r.getInt(24)
      val terminal = c.text(r, 25) match {
        case "Open" => c.fail(Refusal.LiveWork)
        case "Committed" => Terminal.Committed
        case "Aborted" => Terminal.Aborted
        case "Expired" => Terminal.Expired
        case "Failed" => Terminal.Failed
        case _ => c.fail(Refusal.InvalidRecord)
      }
      val receipt = r.getBoolean(26); c.need(receipt == (terminal == Terminal.Committed))
      val failure = Option(r.getString(27)); val expires = c.instant(r, 28); val at = c.instant(r, 29)
      val k = Key(c.kind, Vector(Part.Id(upload)))
      val loc = locator(c, k)
      () => Candidate(k, charged, Vector(ValueField.Declaration -> loc) ++ Option.when(receipt)(ValueField.Receipt -> loc)) { values =>
        Record.TerminalUpload(upload, owner, source, req, attempt, session, epoch, append, values.head._1, digest,
          base, end, parts, max, terminal, values.lift(1).map(_._1), failure, expires, at)
      }
    case Kind.UploadPart =>
      val id = c.uuid(r, 1); val pos = r.getInt(2); val sha = c.text(r, 3)
      val messages = r.getInt(4); val raw = r.getLong(5); val records = r.getInt(6)
      () => {
        val row = c.must(Query(s"SELECT phase,parts,base_count,base_raw_bytes,base_records FROM ONLY ${c.table(Uploads)} WHERE id=?", Seq(id))) { u =>
          c.need(c.text(u, 1) != "Open", Refusal.LiveWork)
          c.need(pos >= 0 && pos < u.getInt(2))
          Record.UploadPart(id, pos, sha, c.count(c.add(u.getInt(3), messages)), c.add(u.getLong(4), raw), c.count(c.add(u.getInt(5), records)))
        }
        plain(row, charged)
      }
    case _ => c.fail(Refusal.SourceLayout)
  }
}

private[chronicle] object PostgresFrozenTransferArchive {
  val Sources = Ordered("ch_sources", Vector("id"))
  val Revisions = Ordered(PostgresFrozenTransferArchiveLegacy.Relation, Vector("session_id", "revision"))
  val Epochs = Ordered("ch_epochs", Vector("id"))
  val EpochMessages = Ordered("ch_epoch_messages", Vector("epoch", "position"))
  val LegacyPositions = Ordered("ch_messages", Vector("session_id", "revision", "position"))
  val EpochKeys = Ordered("ch_epoch_records", Vector("epoch", "record_index", "record_key"))
  val Receipts = Ordered("ch_ingest_receipts", Vector("owner", "source_key", "request_id"))
  val Uploads = Ordered("ch_uploads", Vector("id"))
  val Parts = Ordered("ch_upload_parts", Vector("upload", "ordinal"))
  val orderKinds: Set[Kind] = Set(Kind.Origin, Kind.Message, Kind.RecordKey, Kind.RevisionFile, Kind.File, Kind.FileBlock, Kind.FileExtent)
  val directKinds: Set[Kind] = Set(Kind.Source, Kind.IngestReceipt, Kind.TerminalUpload, Kind.UploadPart)

  final class UnitRead(val s: ReadSession, val kind: Kind, val placement: Placement) {
    def fail(code: Refusal): Nothing = throw TransferFailure(code, Some(kind))
    def need(ok: Boolean, code: Refusal = Refusal.InvalidRecord): Unit = requireRead(ok, code, kind)
    def table(o: Ordered): String = s.table(o.relation)
    def one[A](q: Query)(read: ResultSet => A): Option[A] = Sql.rows(s.connection, q.sql, q.args*)(read) match {
      case Nil => None
      case a :: Nil => Some(a)
      case _ => fail(Refusal.Duplicate)
    }
    def must[A](q: Query)(read: ResultSet => A): A = one(q)(read).getOrElse(fail(Refusal.MissingLink))
    def uuid(r: ResultSet, col: Int): UUID = optId(r, col).getOrElse(fail(Refusal.InvalidRecord))
    def optId(r: ResultSet, col: Int): Option[UUID] = Option(r.getObject(col, classOf[UUID]))
    def text(r: ResultSet, col: Int): String = Option(r.getString(col)).getOrElse(fail(Refusal.InvalidRecord))
    def add(a: Long, b: Long): Long = { need(a >= 0 && b >= 0 && b <= Long.MaxValue - a); a + b }
    def count(n: Long, code: Refusal = Refusal.InvalidRecord): Int = { need(n >= 0 && n <= Int.MaxValue, code); n.toInt }
    def instant(r: ResultSet, col: Int): Instant = Option(r.getObject(col, classOf[OffsetDateTime])).getOrElse(fail(Refusal.InvalidRecord)).toInstant
    def parsedTime(r: ResultSet, col: Int): Option[Instant] = Option(r.getString(col)).map { t =>
      try Instant.parse(t) catch { case _: java.time.format.DateTimeParseException => fail(Refusal.InvalidRecord) }
    }
    def sha(v: String): Digest = try Digest.parse(v) catch { case _: TransferFailure => fail(Refusal.InvalidBytes) }
    def digest(r: ResultSet, col: Int): Digest = {
      val v = r.getBytes(col); need(v != null && v.length == chronicle.storage.files.Sha256.Size, Refusal.InvalidBytes); Digest(v.toVector)
    }
    def bound(raw: Array[Byte]): Boolean = {
      import chronicle.storage.files.{ByteFailure, RootBinding}
      val tag = Option(raw).map(b => try RootBinding.decode(b) catch { case _: ByteFailure.Binding => fail(Refusal.Placement) })
      val expected = placement match {
        case Placement.Store => None
        case Placement.Files(binding) => Some(binding)
      }
      need(tag == expected, Refusal.Placement)
      tag.nonEmpty
    }
    def rawState(raw: Array[Byte], bytes: Long, compact: Boolean): Bytes = {
      val fixed = ResumableSha256().state.length
      val pending = if (compact) 0 else (bytes & 63).toInt
      need(bytes >= 0 && raw != null && raw.length == fixed + pending &&
        ByteBuffer.wrap(raw).getLong(fixed - java.lang.Long.BYTES) == bytes, Refusal.InvalidBytes)
      raw.toVector
    }
  }

  // Keep the loaded metadata separate from each datum and never retain a proof beyond the framed prefix.
  final case class Candidate(key: Key, charge: Long, datums: Vector[(ValueField, Locator)])
    (val materialize: Vector[(Value, io.circe.Json)] => Record)
  def plain(row: Record, charged: Long = 256L): Candidate = Candidate(key(row), charged, Vector.empty)(_ => row)
  def directOrder(k: Kind): Ordered = k match {
    case Kind.Source => Sources
    case Kind.Revision => Revisions
    case Kind.IngestReceipt => Receipts
    case Kind.TerminalUpload => Uploads
    case Kind.UploadPart => Parts
    case _ => throw TransferFailure(Refusal.SourceLayout, Some(k))
  }
  private def directArgs(c: UnitRead, k: Key): Vector[Sql.Param] = k.parts.map {
    case Part.Id(id) => id
    case Part.Num(n) => c.count(n, Refusal.InvalidCursor)
    case Part.Text(t) => t
    case _ => c.fail(Refusal.InvalidCursor)
  }
  def revArgs(id: RevisionId): Vector[Sql.Param] = Vector(id.session, id.revision)
  val RevisionWhere = "session_id=? AND revision=?"
  def revisionId(c: UnitRead, k: Key): RevisionId = k.parts.take(2) match {
    case Vector(Part.Id(s), Part.Num(n)) => RevisionId(s, c.count(n, Refusal.InvalidCursor))
    case _ => c.fail(Refusal.InvalidCursor)
  }
  final case class RevisionMeta(id: RevisionId, binding: UUID, origin: ArchiveOrigin, prefix: Option[Prefix],
    messages: Int, files: Int, external: Boolean)
  def revision(c: UnitRead, id: RevisionId): RevisionMeta = revision(c, id, None)
  def revision(c: UnitRead, id: RevisionId, provedLength: Option[Int]): RevisionMeta = {
    val q = Query(s"""SELECT binding_id,epoch,message_count,record_count,raw_bytes,message_bytes,fragment_count,
      raw_state,message_chain,message_time,files_binding,files_count FROM ONLY ${c.table(Revisions)} WHERE $RevisionWhere""", revArgs(id))
    val result = c.must(q) { r =>
      val b = c.uuid(r, 1); val e = c.optId(r, 2); val external = c.bound(r.getBytes(11))
      val p = e.map { _ =>
        val n = r.getLong(5)
        Prefix(c.count(r.getInt(3)), c.count(r.getInt(4)), n, c.add(0, r.getLong(6)), c.add(0, r.getLong(7)),
          c.rawState(r.getBytes(8), n, external), c.digest(r, 9), c.parsedTime(r, 10))
      }
      (b, e, external, p, r.getInt(12))
    }
    val (b, epoch, external, prefix, filesCount) = result
    def length(files: Boolean): Int = c.must(PostgresFrozenTransferArchiveLegacy.count(c.s, id, files)) { r =>
      val n = r.getInt(1); c.need(!r.wasNull()); c.count(n)
    }
    val messages = prefix.fold(provedLength.getOrElse(length(false)))(_.messageCount)
    val files = if (external) filesCount else if (epoch.nonEmpty) 1 else length(true)
    c.need(files >= 0 && (epoch.isEmpty || files == 1) && (!external || files > 0))
    RevisionMeta(id, b, epoch.fold[ArchiveOrigin](ArchiveOrigin.Legacy(id))(ArchiveOrigin.Epoch.apply), prefix, messages, files, external)
  }

  def locator(c: UnitRead, k: Key): Locator = Locator(k.parts.flatMap {
    case Part.Id(u) => Vector(Coordinate.Id(u))
    case Part.Num(n) => Vector(Coordinate.Number(n))
    case Part.Text(t) => Vector(Coordinate.Text(t))
    case Part.Archive(ArchiveOrigin.Legacy(r)) => Vector(Coordinate.Id(r.session), Coordinate.Number(r.revision))
    case Part.Archive(ArchiveOrigin.Epoch(e)) => Vector(Coordinate.Id(e))
    case _ => c.fail(Refusal.InvalidRecord)
  })
  def epochLocator(c: UnitRead, k: Key, cut: RevisionId): Locator =
    Locator(locator(c, k).parts ++ Vector(Coordinate.Id(cut.session), Coordinate.Number(cut.revision)))

  def datum(c: UnitRead, k: Key, f: ValueField, loc: Locator, rowLookup: Boolean): Query = {
    c.need(k.kind == c.kind)
    val keyParts = locator(c, k).parts
    val epochMessage = k.parts.headOption.exists {
      case Part.Archive(_: ArchiveOrigin.Epoch) => f == ValueField.Message && k.kind == Kind.Message
      case _ => false
    }
    c.need(if (epochMessage) loc.parts.startsWith(keyParts) && loc.parts.size == keyParts.size+2 else loc.parts == keyParts)
    (k.kind, f, k.parts) match {
      case (Kind.Revision, ValueField.Envelope, Vector(Part.Id(_), Part.Num(_))) =>
        PostgresFrozenTransferArchiveLegacy.envelope(c.s, revisionId(c, k))
      case (Kind.Message, ValueField.Message, Vector(Part.Archive(ArchiveOrigin.Legacy(r)), Part.Num(i))) =>
        if (rowLookup) PostgresFrozenTransferArchiveLegacy.messageRow(c, r, c.count(i))
        else PostgresFrozenTransferArchiveLegacy.message(c.s, r, c.count(i))
      case (Kind.Message, ValueField.Message, Vector(Part.Archive(ArchiveOrigin.Epoch(e)), Part.Num(i))) =>
        val coords = loc.parts.drop(keyParts.size) match {
          case Vector(Coordinate.Id(session), Coordinate.Number(n)) => Vector[Sql.Param](session, c.count(n))
          case _ => c.fail(Refusal.InvalidRecord)
        }
        Query(s"""SELECT m.value FROM ONLY ${c.table(EpochMessages)} m WHERE m.epoch=? AND m.position=?
          AND EXISTS(SELECT 1 FROM ONLY ${c.table(Revisions)} r WHERE r.session_id=? AND r.revision=?
            AND r.epoch=m.epoch AND m.position<r.message_count)""", Vector[Sql.Param](e, c.count(i)) ++ coords)
      case (Kind.IngestReceipt, ValueField.Result, _) =>
        Query(s"SELECT result FROM ONLY ${c.table(Receipts)} WHERE owner=? AND source_key=? AND request_id=?", directArgs(c, k))
      case (Kind.TerminalUpload, ValueField.Declaration | ValueField.Receipt, Vector(Part.Id(id))) =>
        val column = if (f == ValueField.Declaration) "declaration" else "receipt"
        Query(s"SELECT $column FROM ONLY ${c.table(Uploads)} WHERE id=? AND phase<>'Open'", Seq(id))
      case _ => c.fail(Refusal.InvalidRecord)
    }
  }
}
