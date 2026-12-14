package chronicle

import cats.effect.{IO,Resource}
import chronicle.api.IngestReceipt
import chronicle.storage.files.*
import chronicle.storage.transfer.PostgresTransferRoot
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.Connection
import java.util.UUID
import ponygirls.runtime.JdbcFailure
import scala.util.control.{NoStackTrace,NonFatal}

/** Fixture-only placement selection. The PostgreSQL shard gate precedes the physical staging guard;
  * both precede archive SQL and span its outcome. Inside SQL the order is
  * owner admission, ingest advisory, attempt (where applicable), source switch, then job and retrieval guards
  * for a head switch. A part takes its late owner advisory after companion writes. Only after these archive
  * locks do writers take the placement source lock: a whole write then prepares and publishes; a part reserves
  * or fences, puts and names before fresh lease renewal; commit only promotes. Open and tail detachment don't
  * take the placement lock. No SQL unit waits for a physical guard. */
private[chronicle] object PostgresFileWrites {
  import PostgresFilePlacement.{Gate,ManifestFile,View}
  import PostgresFileRows.{decodeBinding,hex,requireBinding,requireMeta}

  /** `selected` is the independently pinned full binding, even for an empty archive;
    * `location` is only a candidate. Acquire before ordinary startup and keep any derived
    * adapters within the serving lease. This does not install or adopt a placement. */
  def openSource(location: DiskImmutableBytes.Location,selected: RootBinding,db: Database,
      bindings: PostgresTransferFence.Bindings): Resource[IO,External] =
    PostgresTransferRoot.source(location,selected,db,bindings).map(disk => new External(selected,disk))

  final class Staging(val selected: External,val gate: Gate) {
    def apply[A](token: WriterToken)(work: => A): A =
      writerBoundary(selected.placement.staging(token,gate)(work))
  }

  final class External(val binding: RootBinding,bytes: ReservedObjectBytes) {
    val placement=new PostgresFilePlacement(binding,bytes)
    val tag=hex(binding.encode)

    def unnamedReclaim(db: Database,gate: Gate): PostgresUnnamedFileReclaim =
      new PostgresUnnamedFileReclaim(db,gate,binding,bytes.unnamedReclaimBytes.getOrElse(
        throw DomainError("config","unnamed reclaim requires a filesystem serving root")))

    def archive(db: Database,config: Config,layout: RevisionLayoutPolicy,raws: RawStream.Policy,logger: logstage.IzLogger,gate: Gate): PostgresArchive =
      new PostgresArchive(db,config,layout,raws,logger) { override private[chronicle] val fileStaging=Some(new Staging(External.this,gate)) }
    def uploads(db: Database,config: Config,policy: UploadPolicy,gate: Gate): PostgresUploads =
      PostgresUploads.external(db,config,policy,new Staging(this,gate))

    def token(source: UUID,scope: OwnerScope,id: UUID): WriterToken =
      WriterToken(OwnerIdentity(source,scope,id),WriterGeneration(UUID.randomUUID()),Shard(source.hashCode() & 255))

    def draft(c: Connection,source: UUID,id: UUID,epoch: UUID,base: Long,end: Long): Option[PostgresFileRows.Tail] = {
      val owner=ExtentOwner(OwnerIdentity(source,OwnerScope.Attempt,id),0)
      val tail=PostgresFileRows.privateTail(c,owner)
      requireMeta(tail.fold(base==end)(t => t.key==PostgresFileRows.Key(source,epoch,0) && t.base==base && t.end==end),
        "raw attempt does not match its private tail")
      tail
    }

    def resume(c: Connection,base: LogicalView,tail: Option[PostgresFileRows.Tail],state: Array[Byte]): ResumableSha256 = {
      // A replacement with no accepted raw bytes need not have inventory yet. A zero-byte committed base has
      // no pending literal bytes either; in both cases its chaining state is still checked by the caller.
      if(base.committedEnd==0L && tail.isEmpty) {
        requireMeta(java.util.Arrays.equals(state,placement.storedSha(ResumableSha256())),"invalid empty raw hash progress")
        ResumableSha256()
      } else placement.resumeSha(c,tail.fold[View](View.Committed(base))(t => View.Private(t.owner,t.token,t.id,t.end)),state)
    }

    private def reserve(c: Connection,token: WriterToken,prefix: LogicalView,tail: Option[PostgresFileRows.Tail]): ExtentOwner = {
      val owner=ExtentOwner(token.owner,prefix.fileIndex)
      tail match {
        case None => placement.reserve(c,owner,token,prefix)
        case Some(t) => placement.takeOver(c,owner,t.token,token)
      }
      owner
    }

    def part(c: Connection,token: WriterToken,prefix: LogicalView,tail: Option[PostgresFileRows.Tail],at: Long,text: String,size: Long): Unit = {
      val owner=reserve(c,token,prefix,tail)
      prepare(c,token,owner,at,text,0,size,None)
    }

    def whole(c: Connection,token: WriterToken,prefix: LogicalView,text: String,from: Int,size: Long,
        path: String,digest: Sha256): ManifestFile = {
      val owner=reserve(c,token,prefix,None)
      prepare(c,token,owner,prefix.committedEnd,text,from,size,Option.when(prefix.committedEnd==0L)(digest))
      ManifestFile(placement.publish(c,owner,token,PostgresFileRows.end(prefix.committedEnd,size)),path,digest)
    }

    def promote(c: Connection,source: UUID,id: UUID,prefix: LogicalView,tail: Option[PostgresFileRows.Tail],end: Long,
        path: String,digest: Sha256): ManifestFile = {
      val writer=tail.fold(token(source,OwnerScope.Attempt,id))(_.token)
      val owner=tail.fold(reserve(c,writer,prefix,None))(_.owner)
      ManifestFile(placement.publish(c,owner,writer,end),path,digest)
    }

    private def prepare(c: Connection,token: WriterToken,owner: ExtentOwner,at: Long,text: String,from: Int,
        length: Long,expected: Option[Sha256]): Unit = {
      if(length>0L) {
        val made=placement.prepare(token,BoundedBlocks(length,expected,blocks(text,from)))
        placement.name(c,owner,at,made)
      } else requireMeta(from==text.length,"invalid empty raw delta")
    }
  }

  def binding(files: Option[External]): Option[RootBinding] = files.map(_.binding)
  def checkRevision(c: Connection,id: UUID,revision: Int,files: Option[External],missing: => Unit): Unit = {
    Sql.one(c,"SELECT files_binding FROM ch_revisions WHERE session_id=? AND revision=?",id,revision)(r =>
      requireBinding(decodeBinding(r.getBytes(1)),binding(files))).getOrElse {
      missing
      PostgresFileRows.invalid("revision placement is absent")
    }
  }
  def checkReceipt(c: Connection,receipt: IngestReceipt,files: Option[External]): Unit = {
    val root=Sql.one(c,"SELECT files_binding FROM ch_revisions WHERE session_id=? AND revision=?",receipt.sessionId,receipt.revision)(r =>
      decodeBinding(r.getBytes(1))).getOrElse {
        // Purge deletes revisions, not receipts or the independent external source inventory/fence.
        requireMeta(Sql.one(c,"SELECT tombstone FROM ch_sources WHERE id=?",receipt.sessionId)(_.getBoolean(1)).contains(true),
          "receipt's revision is absent from a live source")
        PostgresFileRows.source(c,receipt.sessionId,lock=false).flatMap(_._1)
      }
    requireBinding(root,binding(files))
  }

  // Request text is already validated scalar Unicode. Never cut a surrogate pair at a UTF-8 block boundary.
  def size(text: String,from: Int): Long = {
    var at=from; var length=0L
    while(at<text.length) {
      val point=text.codePointAt(at)
      length+= (if(point<0x80) 1 else if(point<0x800) 2 else if(point<0x10000) 3 else 4)
      at+=Character.charCount(point)
    }
    length
  }
  private def blocks(text: String,from: Int): Iterator[Array[Byte]] = new Iterator[Array[Byte]] {
    private var at=from
    def hasNext: Boolean = at<text.length
    def next(): Array[Byte] = {
      if(!hasNext) throw new NoSuchElementException("end of UTF-8 input")
      var end=at+math.min(ImmutableBytes.MaxBlockBytes/4,text.length-at)
      if(end<text.length && Character.isHighSurrogate(text.charAt(end-1))) end-=1
      val result=text.substring(at,end).getBytes(UTF_8)
      at=end
      result
    }
  }

  /** Apply only on external writes: a raw reader still gets the seam's typed Missing/Short outcomes. */
  def writerBoundary[A](work: => A): A = try work catch {
    case busy: ByteFailure.Busy => throw StorageFailure(StorageFailureClass.Unavailable,None,busy)
    case fault: ByteFailure => throw StorageFailure(StorageFailureClass.Fault,None,fault)
  }

  /** A callback reached its result, but the reply to its commit may have been lost. Only a fresh authorized
    * readback can settle it; never issue another write and never unlink on failure. */
  def confirmed[A,B](write: (B => Unit) => A)(readback: B => Option[A]): A = {
    var decided=Option.empty[B]
    try write(value => decided=Some(value)) catch {
      case error: StorageFailure if decided.nonEmpty && (error.failureClass==StorageFailureClass.OutcomeUnknown ||
          (error.failureClass==StorageFailureClass.Unavailable && error.state.exists(s => s.startsWith("08") || s=="57P01" || s=="57P02"))) =>
        val found=try readback(decided.get) catch {
          case NonFatal(readError) => error.addSuppressed(readError); throw error
        }
        found.getOrElse(throw error)
    }
  }
  final case class Rescope(source: UUID) extends RuntimeException with NoStackTrace {
    /** The transaction engine suppresses rollback/close failures onto the callback error. A signal with
      * failed cleanup is not proof of abandonment, even though no byte preparation took place. */
    def abandonedSource: UUID = getSuppressed.toList match {
      case Nil => source
      case first :: rest =>
        val failure=first match {
          case jdbc: JdbcFailure => PostgresFailures.failure(jdbc)
          case other => StorageFailure(StorageFailureClass.Fault,None,other)
        }
        rest.foreach(failure.addSuppressed)
        throw failure
    }
  }
}
