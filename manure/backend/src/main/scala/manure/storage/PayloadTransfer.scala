package manure.storage

import cats.effect.IO
import izumi.functional.bio.{Error2,F}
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
  def directories(entries: Vector[ManifestEntry]): Set[String] = entries.iterator.flatMap { e =>
    e.path.indices.iterator.filter(i => e.path.charAt(i) == '/').map(i => e.path.substring(0,i))
  }.toSet

private[storage] final class TraversePayloads[F[+_, +_]: Error2](session: StoredSession[F]) extends PayloadTraversal[F]:
  import PayloadTransfer.*

  def admit(read: PayloadReader[F]): F[MigrationError,String] = for
    admission <- artifacts(read,None,(Map.empty[PayloadLimit,Long],true)) { case ((counts,compatible),a) =>
      for
        found <- read.admission(a)
        extra <- read.extraLimits(a,found.valueCount)
        next = (found.limits ++ extra).foldLeft(counts)((totals,limit) => totals.updated(limit,totals.getOrElse(limit,0L)+1L))
      yield (next,compatible && found.compatibleGrid)
    }
    (violations,compatible) = admission
    global <- read.storeAdmission
    _ <- F.ifThenFail(violations.nonEmpty || global.nonEmpty)(PayloadLimit.refusal(violations.toVector ++ global))
    _ <- F.ifThenFail(!compatible)(TransferFailure.PayloadChunks)
    metadata <- read.admissionDigest
    id <- digest(read,metadata,TransferFailure.PayloadState)
    _ <- read.validateReceipts
  yield id

  private def artifacts[A](view: MigrationPages[F],after: Option[String],initial: A)
    (take: (A,Artifact) => F[MigrationError,A]): F[MigrationError,A] =
    def loop(cursor: Option[String],held: A): F[MigrationError,A] = view.page(TransferKind.Artifacts,cursor).flatMap { page =>
      F.foldLeft(page.rows)(held) { (value,row) => row match
        case TransferRow.ArtifactRow(artifact) => take(value,artifact)
        case _ => F.fail(TransferFailure.Invalid)
      }.flatMap(next => page.next.fold[F[MigrationError,A]](F.pure(next))(id => loop(Some(id),next)))
    }
    loop(after,initial)

  private def entries[A](tree: TransferTree[F],after: Option[PayloadNode],initial: A)
    (take: (A,PayloadNode) => F[MigrationError,A]): F[MigrationError,A] =
    def loop(cursor: Option[PayloadNode],held: A): F[MigrationError,A] = tree.entries(cursor).flatMap { page =>
      F.foldLeft(page)(held)(take).flatMap { next =>
        if page.size < EntryPage then F.pure(next) else loop(Some(page.last),next)
      }
    }
    loop(after,initial)

  private def blocks[A](tree: TransferTree[F],node: PayloadNode,start: Long,initial: A)
    (take: (A,Long,Array[Byte]) => F[MigrationError,A]): F[MigrationError,A] =
    val size = node.size.getOrElse(0L)
    def loop(offset: Long,held: A): F[MigrationError,A] =
      if offset == size then F.pure(held)
      else if offset < 0 || offset > size then F.fail(TransferFailure.Invalid)
      else
        val length = (size-offset).min(PageBytes.toLong).toInt
        tree.read(node,offset,length).flatMap { bytes =>
          if bytes.length != length then F.fail(TransferFailure.Differs)
          else take(held,offset,bytes).flatMap(next => loop(offset + length,next))
        }
    loop(start,initial)

  def copy(view: PayloadReader[F],mark: ImportMarker): F[MigrationError,Unit] =
    def put(change: PayloadChange,held: PayloadProgress,next: PayloadProgress): F[MigrationError,PayloadProgress] =
      session.takePayload(mark,held,next,change) *> session.checkpoint(TransferStep.PayloadPage).as(next)
    def file(tree: TransferTree[F],node: PayloadNode,held: PayloadProgress): F[MigrationError,PayloadProgress] =
      blocks(tree,node,held.offset,held) { (progress,offset,bytes) =>
        put(PayloadChange.Block(progress.artifact.get,node.path,offset,bytes),progress,progress.copy(offset=offset+bytes.length))
      }
    def tree(a: Artifact,start: PayloadProgress,resume: Boolean): F[MigrationError,PayloadProgress] = view.tree(a).flatMap { read =>
      val held = if resume then F.pure(start) else put(PayloadChange.Tree(a),start,PayloadProgress(Some(a.id),None,0L,false))
      held.flatMap { progress =>
        val prior = progress.path.fold[F[MigrationError,Option[PayloadNode]]](F.pure(None))(path => read.entry(path).map(Some(_)))
        prior.flatMap { previous =>
          previous.fold[F[MigrationError,PayloadProgress]](F.pure(progress))(file(read,_,progress)).flatMap(entries(read,previous,_) { (held,node) =>
            put(PayloadChange.Entry(a.id,node),held,held.copy(path=Some(node.path),offset=0L)).flatMap(file(read,node,_))
          })
        }
      }
    }
    session.payloadProgress(mark).flatMap { progress =>
      F.unless(progress.finished) {
        val active = progress.artifact.fold[F[MigrationError,PayloadProgress]](F.pure(progress))(id => view.artifact(id).flatMap(tree(_,progress,true)))
        active.flatMap(held => artifacts(view,held.artifact,held)((last,a) => tree(a,last,false)))
          .flatMap(last => put(PayloadChange.End,last,PayloadProgress.done)).void
      }
    }

  private val Modulus = BigInt(1) << 256
  /** A tree fingerprint combines the hashes of independent topology records, since the two stores' bounded
    * inventories have different orderings. Each file record includes the SHA-256 of its full logical bytes. */
  def digest(view: TransferTrees[F],metadata: TransferDigest.Content,refusal: => TransferFailure): F[MigrationError,String] =
    session.sha256.flatMap { hash =>
      def add(fields: Json*): F[Nothing,Unit] = hash.append(Exact.utf8(Json.arr(fields*).noSpaces + "\n"))
      add("manure-store-payload-v1".asJson,TransferDigest.id(metadata).asJson) *> artifacts(view,None,()) { (_,a) =>
        val manifest = scala.collection.immutable.TreeMap.from(a.manifest.map(e => e.path -> e))
        view.tree(a).flatMap { tree => entries(tree,None,(0,0L,BigInt(0))) { case ((seen,count,sum),node) =>
          val listed = manifest.get(node.path)
          val parent = node.path + "/"
          val valid = listed match
            case None => node.directory && manifest.rangeFrom(parent).headOption.exists(_._1.startsWith(parent))
            case Some(e) => node.directory == e.directory && (if e.directory then node.size.isEmpty
              else if a.state == UploadState.Ready || e.size == 0 then node.size.contains(e.size)
              else node.size.forall(n => n >= 0 && n <= e.size))
          if !valid then F.fail(refusal)
          else for
            fileHash <- session.sha256
            _ <- blocks(tree,node,0L,())((_,_,bytes) => fileHash.append(bytes))
            sha <- if node.size.isDefined then fileHash.finish.map(Some(_)) else F.pure(None)
            _ <- F.ifThenFail(a.state == UploadState.Ready && !node.directory && sha != listed.map(_.sha256))(refusal)
            record = Json.arr(node.path.asJson,node.directory.asJson,node.size.asJson,sha.asJson).noSpaces
            fingerprint = MessageDigest.getInstance("SHA-256").digest(Exact.utf8(record))
          yield (seen + (if listed.isDefined then 1 else 0),Math.incrementExact(count),(sum + BigInt(1,fingerprint)).mod(Modulus))
        }.flatMap { (seen,count,sum) =>
          F.ifThenFail(seen != manifest.size || count != manifest.size + directories(a.manifest).count(!manifest.contains(_)))(refusal) *>
            add(a.id.asJson,(a.state == UploadState.Ready).asJson,count.asJson,String.format("%064x",sum.bigInteger).asJson)
        }}
      } *> hash.finish
    }
