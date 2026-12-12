package manure.storage

import cats.effect.IO
import io.circe.Json
import io.circe.syntax.*
import java.security.MessageDigest
import manure.*
import manure.storage.clickhouse.MetadataRows.given
import ponygirls.auth.AccountRecord
import ponygirls.retrieval.AdoptedManifest

private[manure] enum TransferKind:
  case Root, Manifest, Accounts, Artifacts, Extras, Receipts, OneTime, Content, Edits
  def limit: Int = this match
    case Root | Manifest | Artifacts | Extras | Edits => 1
    case _ => 64

private[manure] enum TransferRow(val kind: TransferKind):
  case Root(binding: RootBinding, destination: Option[ImportedDestination], receipt: Option[StoredRootMigration]) extends TransferRow(TransferKind.Root)
  case Manifest(value: AdoptedManifest) extends TransferRow(TransferKind.Manifest)
  case Account(value: AccountRecord) extends TransferRow(TransferKind.Accounts)
  case ArtifactRow(value: Artifact) extends TransferRow(TransferKind.Artifacts)
  case Extras(id: String, password: Option[ExternalPasswordSecret], editing: Option[Editing], values: Vector[ValueEntry]) extends TransferRow(TransferKind.Extras)
  case ReceiptRow(value: Receipt) extends TransferRow(TransferKind.Receipts)
  case SingleUse(value: OneTimeGrant) extends TransferRow(TransferKind.OneTime)
  case Reusable(value: ContentGrant) extends TransferRow(TransferKind.Content)
  case EditRow(value: Edit) extends TransferRow(TransferKind.Edits)

  final override def toString: String = s"TransferRow($kind,<redacted>)"
  def fingerprint: Array[Byte] =
    def hash(parts: Json*): Array[Byte] = MessageDigest.getInstance("SHA-256").digest(Exact.utf8(Json.arr(parts*).noSpaces))
    this match
      case Root(binding,destination,receipt) => hash(java.util.HexFormat.of().formatHex(binding.bytes).asJson,
        destination.map(d => Json.arr(d.id.asJson,d.root.asJson,d.source.asJson,d.writesStarted.asJson)).asJson,
        receipt.map(r => Json.arr(r.plan.sha256.asJson,r.status.asJson)).asJson)
      case Manifest(a) => hash(a.manifest.json,a.source.toString.asJson,a.adoptedAt.toString.asJson)
      case Account(a) => a.fingerprint
      case ArtifactRow(a) => hash(a.asJson)
      case Extras(id,p,e,v) => hash(id.asJson,p.map(_.reveal).asJson,e.asJson,v.asJson)
      case ReceiptRow(r) => hash(r.asJson)
      case SingleUse(g) => hash(g.asJson)
      case Reusable(g) => hash(g.asJson)
      case EditRow(e) => hash(e.asJson)

private[manure] final case class TransferPage(rows: Vector[TransferRow],next: Option[String])
private[manure] object TransferPage:
  def ordered(kind: TransferKind,rows: Vector[(String,TransferRow)]): TransferPage =
    TransferPage(rows.map(_._2),Option.when(rows.size == kind.limit)(rows.last._1))
  def metadata(kind: TransferKind,reads: MetadataReads,after: Option[String]): TransferPage = kind match
    case TransferKind.Artifacts => ordered(kind,reads.artifacts(after,kind.limit).map(a => a.id -> TransferRow.ArtifactRow(a)))
    case TransferKind.Extras => ordered(kind,reads.ids(after,kind.limit).map(id =>
      id -> TransferRow.Extras(id,reads.externalPassword(id),reads.editing(id),reads.values(id))))
    case _ => throw new IllegalStateException("not an artifact transfer page")

/** A head whose snapshot can authorize completion. MongoDB also checks the majority-committed witness. */
private[manure] final case class TransferFence(head: Long,witness: Option[String],payloadHead: Option[Long])

private[manure] trait ExportView:
  def fence: Option[TransferFence]
  def page(kind: TransferKind,after: Option[String]): IO[TransferPage]

private[manure] trait StoreExport:
  def exporting[A](work: ExportView => IO[A]): IO[A]

private[manure] final case class ImportSource(origin: String, digest: String, owner: String, target: String)
private[manure] final case class ImportProgress(kind: Int, after: Option[String], sequence: Long):
  def next(page: TransferPage): ImportProgress = page.next match
    case Some(cursor) => ImportProgress(kind,Some(cursor),Math.incrementExact(sequence))
    case None => ImportProgress(kind + 1,None,Math.incrementExact(sequence))
  def finished: Boolean = kind == TransferKind.values.length
private[manure] final case class ImportMarker(source: ImportSource,progress: ImportProgress,complete: Boolean):
  def text: String = Json.arr(source.origin.asJson,source.digest.asJson,source.owner.asJson,source.target.asJson,progress.kind.asJson,
    progress.after.asJson,progress.sequence.asJson,complete.asJson).noSpaces
private[manure] object ImportMarker:
  val initial = ImportProgress(0,None,0)
  def read(text: String): ImportMarker =
    def invalid: Nothing = throw TransferFailure.Invalid
    def get[A: io.circe.Decoder](j: Json): A = j.as[A].getOrElse(invalid)
    CurrentWire.parse(text).asArray match
      case Some(Vector(origin,digest,owner,target,kind,after,sequence,complete)) =>
        val mark = ImportMarker(ImportSource(get[String](origin),get[String](digest),get[String](owner),get[String](target)),
          ImportProgress(get[Int](kind),get[Option[String]](after),get[Long](sequence)),get[Boolean](complete))
        if !Vector(mark.source.origin,mark.source.digest,mark.source.owner,mark.source.target).forall(_.matches("[0-9a-f]{64}")) ||
          mark.progress.kind < 0 || mark.progress.kind > TransferKind.values.length || mark.progress.sequence < 0 ||
          (mark.progress.finished && mark.progress.after.nonEmpty) || (mark.complete && !mark.progress.finished) then invalid
        mark
      case _ => invalid
  def importing(mark: Option[ImportMarker],progress: ImportProgress): ImportMarker =
    mark.filter(m => !m.complete && m.progress == progress).getOrElse(throw TransferFailure.Changed)

private[manure] enum ImportState:
  case Empty, Occupied
  case Present(marker: ImportMarker)

/** Receipt use when imported and when finished on the configured chunk grid. */
private[manure] final case class UploadBudget(stored: Long,atFinish: Long,compatible: Boolean,maxReceiptBytes: Long):
  def required: Long = math.max(stored,atFinish)

private[manure] trait StoreImport extends StoreExport:
  def state: IO[ImportState]
  def validateArtifact(artifact: Artifact,receipts: Long): Unit
  /** Extra target-specific finish checks after an empty target is reserved, before the source is retired. */
  def validateProjections(view: ExportView,receipts: Artifact => UploadBudget): IO[Unit] = IO.unit
  def begin(source: ImportSource): IO[Unit]
  /** Confirm the matching reservation durably; a previously observed marker alone need not suffice. */
  def confirmReservation(source: ImportSource): IO[Unit]
  def verifying[A](mark: ImportMarker)(work: ExportView => IO[A]): IO[A] = exporting(work)
  def take(mark: ImportMarker,page: TransferPage): IO[Unit]
  def complete(mark: ImportMarker,verified: TransferFence): IO[Unit]

private[manure] trait StoreRetirement extends StoreExport:
  /** Validate and digest while the source cannot change; only commit retirement if preparation succeeds. */
  def freeze(prepare: (String,Option[ImportSource],ExportView,Artifact => UploadBudget) => IO[ImportSource]): IO[ImportSource]

private[manure] final class TransferFailure(val code: String,val detail: String) extends RuntimeException(code)
private[manure] object TransferFailure:
  def Filesystem = new TransferFailure("configuration","migrate-store with files: filesystem cannot carry store-backed payloads")
  def StorePlacement = new TransferFailure("payload-placement-conflict","migrate-store requires matching files placement; filesystem and store placements cannot be mixed")
  def PayloadState = new TransferFailure("transfer-payload-state","the source has publishing or inconsistent payloads; serve PostgreSQL once to recover, then stop it and retry")
  def PayloadChunks = new TransferFailure("transfer-upload-chunk-size","unfinished upload receipts do not fit the configured chunk grid")
  def Configuration = new TransferFailure("configuration","migrate-store requires a PostgreSQL database and storage: clickhouse or mongodb")
  def Retired = new TransferFailure("store-retired","this PostgreSQL store is retired; complete migrate-store or serve its completed target")
  def Pending = new TransferFailure("store-importing","this store has an unfinished import; resume with migrate-store")
  def Occupied = new TransferFailure("target-occupied","the target is not empty or belongs to a different transfer")
  def Invalid = new TransferFailure("transfer-invalid","the store has an unreadable or inconsistent transfer state")
  def Changed = new TransferFailure("transfer-changed","the target changed; stop its writers and resume the transfer")
  def Differs = new TransferFailure("verification-failed","the target differs from the retired PostgreSQL store; do not serve it")
  def SourceLayout = new TransferFailure("source-not-current","the PostgreSQL store is not laid out as this binary reads it; upgrade and serve it first")
  def WrongRoot = new TransferFailure("root-transfer-owner","the payload root does not authorize this store")
  def IncompatibleChunks(id: String) = new TransferFailure("transfer-upload-chunk-size",
    "an unfinished upload has receipts incompatible with the configured chunk size: " + safeArtifactId(id))
  private def safeArtifactId(id: String): String =
    if id.matches("[0-9a-f]{32}") then id else "sha256:" + SecretCodec.sha256(Exact.utf8(id))
  def Oversized(id: String) = new TransferFailure("transfer-artifact-too-large",
    "an artifact cannot fit the target's limits: " + safeArtifactId(id))

private[manure] object TransferDigest:
  private val Modulus = BigInt(1) << 256
  final case class Kind(count: Long,sum: BigInt):
    def add(row: TransferRow): Kind = Kind(Math.incrementExact(count),(sum + BigInt(1,row.fingerprint)).mod(Modulus))
    def json: Json = Json.arr(count.asJson,String.format("%064x",sum.bigInteger).asJson)
  type Content = Vector[Kind]
  def id(content: Content): String = SecretCodec.sha256(Exact.utf8(Json.arr(content.map(_.json)*).noSpaces))
  def read(view: ExportView,validate: TransferRow => Unit): IO[Content] =
    import cats.syntax.all.*
    TransferKind.values.toVector.traverse { kind =>
      def loop(after: Option[String],digest: Kind): IO[Kind] = view.page(kind,after).flatMap { page =>
        val next = page.rows.foldLeft(digest)((held,row) => { validate(row); held.add(row) })
        page.next.fold(IO.pure(next))(cursor => loop(Some(cursor),next))
      }
      loop(None,Kind(0L,BigInt(0)))
    }
