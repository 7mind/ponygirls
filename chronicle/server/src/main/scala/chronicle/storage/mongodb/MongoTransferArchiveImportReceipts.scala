package chronicle.storage.mongodb

import cats.{Applicative, Id}
import cats.syntax.all.*
import chronicle.Wire
import chronicle.api.{IngestReceipt, UploadOpen}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import com.mongodb.client.model.Filters
import io.circe.Json
import java.util.{HexFormat, UUID}
import ponygirls.mongodb.{Query, ReadUnit, Stored, WriteUnit}

private[mongodb] object MongoTransferArchiveImportReceipts {
  import MongoTransferArchiveImportValues.{located, need}
  import MongoTransferArchiveNative.{Meter, production, refuse}
  import MongoTransferArchiveReceiptsAdmission as Admission
  import MongoTransferKindSeam.StageView

  type Resolve[F[_]] = (Record, ValueField, Value) => F[Json]
  val kinds: Set[Kind] = MongoTransferArchiveReceipts.kinds
  val collections: Vector[Collection] = Vector(Receipts.collection, UploadRows.attempts, UploadRows.parts)
  private val CommitAlias = "committed-intent"
  private val hex = HexFormat.of()

  def meter(row: Record): Meter = new Meter(key(row), production)
  def json(row: Record)(bytes: Bytes): Json = located(row)(Wire.parse(Content.decoded(bytes.toArray)))
  def resolved[F[_]: Applicative](row: Record.TerminalUpload, resolve: Resolve[F]): F[Admission.Values] =
    (resolve(row, ValueField.Declaration, row.declaration), row.receipt.traverse(resolve(row, ValueField.Receipt, _))).mapN(Admission.Values.apply)
  def intentKey(owner: String, key: String, request: UUID): Key = Key(Kind.IngestReceipt, Vector(Part.Text(owner), Part.Text(key), Part.Id(request)))
  private def terminalKey(id: UUID): Key = Key(Kind.TerminalUpload, Vector(Part.Id(id)))
  def identity(row: Record.TerminalUpload): Vector[(String, String)] =
    Option.when(row.terminal == Terminal.Committed)(CommitAlias -> MongoTransferStage.id(intentKey(row.owner, row.sourceKey, row.request))).toVector

  // StageView has no family-defined link variant. Seek the control's native uniqueness index for the
  // locator only; restore the selected terminal through the reservation-bound, budgeted stage reader.
  private def commitFor(unit: WriteUnit, view: StageView, row: Record.IngestReceipt): Option[Record.TerminalUpload] = {
    val collection = MongoTransferStage.collection
    def text(s: String): String = hex.formatHex(utf8(s).toArray)
    val alias = s"native:${Kind.TerminalUpload.id}:${text(CommitAlias)}:${text(MongoTransferStage.id(key(row)))}"
    val prefix = MongoTransferStage.id(Key(Kind.TerminalUpload, Vector.empty)) + "!"
    collection.in(unit).first(Query(Filters.eq("unique", alias)).hinted(collection.indexes.head.keys).projected(ContentRows.keyAlone)).map { doc =>
      val address = Stored(collection.name, doc).id
      need(address.startsWith(prefix), row, Refusal.MissingLink)
      val upload = ContentRows.uuid(collection, "_id", address.substring(prefix.length))
      view.get(Link.Exact(terminalKey(upload))) match {
        case Some(a: Record.TerminalUpload) if a.terminal == Terminal.Committed && intentKey(a.owner, a.sourceKey, a.request) == key(row) => a
        case _ => refuse(key(row), Refusal.MissingLink)
      }
    }
  }

  /** How the terminal's raw frontier is offered. A directory archive's is compact, and its pending literal bytes are the last bytes of the
    * committed revision (or of the base, where nothing was appended): the target's own extents hold them, and the admission binds them and the
    * frontier to the digest the declaration states. A source that is a tombstone has no revision: only a frontier that is its own whole state stands. */
  private def frontier(unit: WriteUnit, row: Record.TerminalUpload, resolve: Resolve[Id], files: Option[MongoTransferArchiveFiles.Placement]): Admission.Frontier =
    files.fold[Admission.Frontier](Admission.Frontier.Whole) { held =>
      val open = Admission.decode(UploadOpen.codecJson, resolved[Id](row, resolve).declaration, meter(row))._1
      val pending = (row.end.rawBytes % ShaBlock).toInt
      val live = pending > 0 && Sources.keyed(unit, row.owner, row.sourceKey).exists(s => s.id == row.session && !s.tombstone)
      Admission.Frontier.Compact(Admission.continuing(row, open).filter(_ => live).map { number =>
        val revision = MongoTransferArchiveNative.revision(unit, RevisionId(row.session, number), meter(row))
        need(revision.files.size == 1 && revision.files.head.bytes == row.end.rawBytes, row, Refusal.InvalidBytes)
        row.end.rawState ++ held.window(unit, revision.extent.epoch, 0, row.end.rawBytes, row.end.rawBytes - pending, pending).toVector
      })
    }
  private val ShaBlock = 64

  def promote(unit: WriteUnit, view: StageView, row: Record, resolve: Resolve[Id], files: Option[MongoTransferArchiveFiles.Placement]): Unit = {
    Admission.charge(row)
    row match {
      case r: Record.IngestReceipt =>
        val supplied = resolve(r, ValueField.Result, r.result)
        val decoded = Admission.decode(IngestReceipt.codecJson, supplied, meter(r))._1
        val source = Sources.keyed(unit, r.owner, r.sourceKey).getOrElse(refuse(key(r), Refusal.MissingLink))
        val committed = commitFor(unit, view, r).map { a =>
          Admission.charge(a)
          // The entire frozen certificate, including available archive cuts, precedes any promotion.
          val binding = Admission.Binding(r.owner, r.sourceKey, r.digest, decoded)
          Admission.terminal(a, resolved[Id](a, resolve), Admission.Related(None, None, Some(binding)), frontier(unit, a, resolve, files))
        }
        Receipts.insert(unit, Admission.receipt(r, supplied, source, committed))
      case r: Record.TerminalUpload =>
        val supplied = resolved[Id](r, resolve)
        val receipt = Option.when(r.terminal == Terminal.Committed) {
          val source = Sources.keyed(unit, r.owner, r.sourceKey).filter(_.id == r.session).getOrElse(refuse(key(r), Refusal.MissingLink))
          val stored = Receipts.get(unit, source.id, r.request).getOrElse(refuse(key(r), Refusal.MissingLink))
          val binding = Admission.binding(r.owner, r.sourceKey, stored)
          need(stored.digest == MongoUploads.receiptDigest(binding.digest), r, Refusal.MissingLink)
          binding
        }
        UploadRows.insertTerminal(unit, Admission.terminal(r, supplied, Admission.Related(None, None, receipt), frontier(unit, r, resolve, files)))
      case r: Record.UploadPart =>
        val a = UploadRows.get(unit, r.upload).getOrElse(refuse(key(r), Refusal.MissingLink))
        UploadRows.insertTerminalPart(unit, a, Admission.marker(a, r))
      case _ => refuse(key(row), Refusal.InvalidRecord)
    }
  }
  final case class Readers(archive: MongoTransferArchiveContent, receipts: MongoTransferArchiveReceipts)

  /** Keep each census and the receipt-family's reverse sweep in separate short checked snapshots. */
  final class Readback(at: ExportWitness.Target) {
    private val archive = new MongoTransferArchiveCensus.Builder(at)
    private val receipts = new MongoTransferArchiveReceipts.Census(at)
    private var content = Option.empty[MongoTransferArchiveContent]
    private var retained = Option.empty[MongoTransferArchiveReceipts]
    private var audit = Option.empty[Bytes]

    def step(unit: ReadUnit, at: ExportWitness.Target, limits: Bounds): Boolean = (content, retained) match {
      case (None, _) =>
        if (!archive.step(unit, at)) content = Some(new MongoTransferArchiveContent(archive.finish()))
        true
      case (_, None) =>
        if (!receipts.step(unit, at)) retained = Some(new MongoTransferArchiveReceipts(receipts.finish()))
        true
      case (_, Some(reader)) =>
        audit = reader.checkProducts(unit, at, audit, limits)
        audit.nonEmpty
    }
    def finish(): Readers = Readers(content.getOrElse(throw TransferFailure(Refusal.NotReady)), retained.getOrElse(throw TransferFailure(Refusal.NotReady)))
  }
}
