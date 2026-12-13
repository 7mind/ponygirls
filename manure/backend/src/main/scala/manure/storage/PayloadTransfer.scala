package manure.storage

import cats.effect.IO
import cats.syntax.all.*
import io.circe.Json
import io.circe.syntax.*
import java.security.MessageDigest
import manure.*

private[manure] final case class PayloadNode(path: String,directory: Boolean,size: Option[Long],ref: String)
private[manure] trait PayloadTree:
  def entries(after: Option[PayloadNode]): IO[Vector[PayloadNode]]
  def entry(path: String): IO[PayloadNode]
  def read(node: PayloadNode,offset: Long,length: Int): IO[Array[Byte]]

private[manure] trait PayloadExportView extends ExportView:
  def tree(a: Artifact): IO[PayloadTree]

private[manure] trait PayloadSourceView extends PayloadExportView:
  def artifact(id: String): IO[Artifact]
  def admission(a: Artifact,limits: Limits,receiptCapacity: Long): IO[PayloadAdmission]
  def metadataShape(a: Artifact): IO[PayloadMetadataShape]
  def storeAdmission(limits: Limits): IO[Vector[(PayloadLimit,Long)]]
  def validateReceipts: IO[Unit]

private[manure] final case class PayloadAdmission(limits: Set[PayloadLimit],compatibleGrid: Boolean,valueCount: Long)
private[manure] final case class PayloadMetadataShape(edits: Long,editing: Boolean,password: Boolean)

private[manure] final case class PayloadLimit(name: String,maximum: Long,unit: String)
private[manure] object PayloadLimit:
  def refusal(violations: Vector[(PayloadLimit,Long)]): TransferFailure =
    val details = violations.sortBy(_._1.name).map { (limit,count) =>
      s"${limit.name}: $count affected artifact(s), limit ${limit.maximum} ${limit.unit}"
    }
    new TransferFailure("transfer-payload-limit",details.mkString("; "))

// The last committed tree and entry (and next byte within that entry), rather than a list of processed keys.
private[manure] final case class PayloadProgress(artifact: Option[String],path: Option[String],offset: Long,finished: Boolean):
  def text: String = Json.arr(artifact.asJson,path.asJson,offset.asJson,finished.asJson).noSpaces
private[manure] object PayloadProgress:
  val initial = PayloadProgress(None,None,0L,false)
  val done = initial.copy(finished=true)
  def read(text: String): PayloadProgress =
    def get[A: io.circe.Decoder](j: Json): A = j.as[A].getOrElse(throw TransferFailure.Invalid)
    CurrentWire.parse(text).asArray match
      case Some(Vector(a,p,o,f)) =>
        val progress = PayloadProgress(get[Option[String]](a),get[Option[String]](p),get[Long](o),get[Boolean](f))
        if progress.offset < 0 || (progress.path.isEmpty && progress.offset != 0) ||
          (progress.artifact.isEmpty && progress.path.nonEmpty) || (progress.finished && progress != done) then throw TransferFailure.Invalid
        progress
      case _ => throw TransferFailure.Invalid

private[manure] enum PayloadChange:
  case Tree(artifact: Artifact)
  case Entry(artifact: String,node: PayloadNode)
  case Block(artifact: String,path: String,offset: Long,bytes: Array[Byte])
  case End

private[manure] trait PayloadStoreImport extends StoreImport:
  def payloadLimits: Limits
  def payloadReceiptCapacity: Long = payloadLimits.receiptsPerArtifact
  def artifactPayloadLimits(a: Artifact,source: PayloadSourceView,valueCount: Long): IO[Set[PayloadLimit]] = IO.pure(Set.empty)
  def admissionDigest(view: ExportView): IO[TransferDigest.Content] = TransferDigest.read(view,_ => ())
  /** Repeatable physical preparation of the reserved target, before either copy phase. */
  def preparePayloads(mark: ImportMarker): IO[Unit]
  def payloadProgress(mark: ImportMarker): IO[PayloadProgress]
  def takePayload(mark: ImportMarker,expected: PayloadProgress,next: PayloadProgress,change: PayloadChange): IO[Unit]

private[manure] object PayloadTransfer:
  val PageBytes = 1024 * 1024
  val EntryPage = 32
  def source(view: ExportView): PayloadSourceView = view match
    case payload: PayloadSourceView => payload
    case _ => throw TransferFailure.Invalid

  def artifacts[A](view: ExportView,after: Option[String],initial: A)(take: (A,Artifact) => IO[A]): IO[A] =
    def loop(cursor: Option[String],held: A): IO[A] = view.page(TransferKind.Artifacts,cursor).flatMap { page =>
      page.rows.foldLeftM(held) { (value,row) => row match
        case TransferRow.ArtifactRow(artifact) => take(value,artifact)
        case _ => IO.raiseError(TransferFailure.Invalid)
      }.flatMap(next => page.next.fold(IO.pure(next))(id => loop(Some(id),next)))
    }
    loop(after,initial)

  private def entries[A](tree: PayloadTree,after: Option[PayloadNode],initial: A)(take: (A,PayloadNode) => IO[A]): IO[A] =
    def loop(cursor: Option[PayloadNode],held: A): IO[A] = tree.entries(cursor).flatMap { page =>
      page.foldLeftM(held)(take).flatMap { next =>
        if page.size < EntryPage then IO.pure(next) else loop(Some(page.last),next)
      }
    }
    loop(after,initial)

  private def blocks[A](tree: PayloadTree,node: PayloadNode,start: Long,initial: A)
    (take: (A,Long,Array[Byte]) => IO[A]): IO[A] =
    val size = node.size.getOrElse(0L)
    def loop(offset: Long,held: A): IO[A] =
      if offset == size then IO.pure(held)
      else if offset < 0 || offset > size then IO.raiseError(TransferFailure.Invalid)
      else
        val length = (size-offset).min(PageBytes.toLong).toInt
        tree.read(node,offset,length).flatMap { bytes =>
          if bytes.length != length then IO.raiseError(TransferFailure.Differs)
          else take(held,offset,bytes).flatMap(next => loop(offset + length,next))
        }
    loop(start,initial)

  def copy(view: PayloadSourceView,to: PayloadStoreImport,mark: ImportMarker,at: TransferStep => IO[Unit]): IO[Unit] =
    def put(change: PayloadChange,held: PayloadProgress,next: PayloadProgress): IO[PayloadProgress] =
      to.takePayload(mark,held,next,change) *> at(TransferStep.PayloadPage).as(next)
    def file(tree: PayloadTree,node: PayloadNode,held: PayloadProgress): IO[PayloadProgress] =
      blocks(tree,node,held.offset,held) { (progress,offset,bytes) =>
        put(PayloadChange.Block(progress.artifact.get,node.path,offset,bytes),progress,progress.copy(offset=offset+bytes.length))
      }
    def tree(a: Artifact,start: PayloadProgress,resume: Boolean): IO[PayloadProgress] = view.tree(a).flatMap { read =>
      val held = if resume then IO.pure(start) else put(PayloadChange.Tree(a),start,PayloadProgress(Some(a.id),None,0L,false))
      held.flatMap { progress =>
        val prior = progress.path.traverse(read.entry)
        prior.flatMap { previous =>
          previous.fold(IO.pure(progress))(file(read,_,progress)).flatMap(entries(read,previous,_) { (held,node) =>
            put(PayloadChange.Entry(a.id,node),held,held.copy(path=Some(node.path),offset=0L)).flatMap(file(read,node,_))
          })
        }
      }
    }
    to.payloadProgress(mark).flatMap { progress =>
      IO.unlessA(progress.finished) {
        val active = progress.artifact.fold(IO.pure(progress))(id => view.artifact(id).flatMap(tree(_,progress,true)))
        active.flatMap(held => artifacts(view,held.artifact,held)((last,a) => tree(a,last,false)))
          .flatMap(last => put(PayloadChange.End,last,PayloadProgress.done)).void
      }
    }

  def directories(entries: Vector[ManifestEntry]): Set[String] = entries.iterator.flatMap { e =>
    e.path.indices.iterator.filter(i => e.path.charAt(i) == '/').map(i => e.path.substring(0,i))
  }.toSet

  private val Modulus = BigInt(1) << 256
  /** A tree fingerprint combines the hashes of independent topology records, since the two stores' bounded
    * inventories have different orderings. Each file record includes the SHA-256 of its full logical bytes. */
  def digest(view: ExportView,metadata: TransferDigest.Content,refusal: => TransferFailure): IO[String] = view match
    case read: PayloadExportView =>
      IO.defer {
        val hash = MessageDigest.getInstance("SHA-256")
        def add(fields: Json*): Unit =
          hash.update(Exact.utf8(Json.arr(fields*).noSpaces)); hash.update('\n'.toByte)
        add("manure-store-payload-v1".asJson,TransferDigest.id(metadata).asJson)
        artifacts(view,None,()) { (_,a) =>
          val manifest = scala.collection.immutable.TreeMap.from(a.manifest.map(e => e.path -> e))
          read.tree(a).flatMap { tree => entries(tree,None,(0,0L,BigInt(0))) { case ((seen,count,sum),node) =>
            val listed = manifest.get(node.path)
            val parent = node.path + "/"
            val valid = listed match
              case None => node.directory && manifest.rangeFrom(parent).headOption.exists(_._1.startsWith(parent))
              case Some(e) => node.directory == e.directory && (if e.directory then node.size.isEmpty
                else if a.state == UploadState.Ready || e.size == 0 then node.size.contains(e.size)
                else node.size.forall(n => n >= 0 && n <= e.size))
            if !valid then IO.raiseError(refusal)
            else
              val fileHash = MessageDigest.getInstance("SHA-256")
              blocks(tree,node,0L,()) { (_,_,bytes) => IO(fileHash.update(bytes)) }.flatMap { _ => IO {
                val sha = Option.when(node.size.isDefined)(SecretCodec.hex(fileHash.digest()))
                if a.state == UploadState.Ready && !node.directory && sha != listed.map(_.sha256) then throw refusal
                val record = Json.arr(node.path.asJson,node.directory.asJson,node.size.asJson,sha.asJson).noSpaces
                val fingerprint = MessageDigest.getInstance("SHA-256").digest(Exact.utf8(record))
                (seen + (if listed.isDefined then 1 else 0),Math.incrementExact(count),(sum + BigInt(1,fingerprint)).mod(Modulus))
              }}
          }.flatMap { (seen,count,sum) => IO {
            if seen != manifest.size || count != manifest.size + directories(a.manifest).count(!manifest.contains(_)) then throw refusal
            add(a.id.asJson,(a.state == UploadState.Ready).asJson,count.asJson,String.format("%064x",sum.bigInteger).asJson)
          }} }
        }.as(hash).map(h => SecretCodec.hex(h.digest()))
      }
    case _ => IO.raiseError(TransferFailure.Invalid)
