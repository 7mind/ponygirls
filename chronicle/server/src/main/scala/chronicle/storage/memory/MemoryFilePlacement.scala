package chronicle.storage.memory

import chronicle.*
import chronicle.api.{IngestRequest,RawFile,RawFileInfo}
import chronicle.storage.files.*
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantReadWriteLock
import scala.collection.immutable.{TreeMap,TreeSet}

private[chronicle] object MemoryFilePlacement {
  sealed trait Selection
  case object Native extends Selection
  final case class OnBytes(bytes: ImmutableBytes,binding: RootBinding) extends Selection

  sealed trait File {
    def path: String
    def sha256: String
    def size: Long
    final def describe(index: Int): RawFileInfo = RawFileInfo(index,path,sha256,size)
  }
  final case class Local(raw: MemoryRawFile) extends File {
    def path: String = raw.file.path
    def sha256: String = raw.file.sha256
    def size: Long = raw.size
  }
  final case class Remote(path: String,sha256: String,content: Content) extends File {
    def size: Long = content.length
  }

  /** A persistent, seekable root. Extending an upload base copies only tree nodes on the insertion path. */
  final case class Content(length: Long,extents: TreeMap[Long,FileExtent],sha: Array[Byte],records: Int,keys: Set[String])
  private val StateBytes=8*Integer.BYTES+java.lang.Long.BYTES
  private val BlockChars=ImmutableBytes.MaxBlockBytes/4
  private val Empty=Content(0L,TreeMap.empty,ResumableSha256().state,0,Set.empty)

  final case class LocalWrite(install: String => Unit,release: () => Unit)
  sealed trait LocalPreparation { def text: String }
  final case class AlreadyDecoded(text: String) extends LocalPreparation
  object InStore extends ExtentPlacement[Unit,LocalWrite] {
    type Prepared = LocalPreparation
    type Extent = MemoryRawFile
    def prepare(token: WriterToken,blocks: BoundedBlocks): LocalPreparation = new LocalPreparation {
      def text: String = {
        val bytes=new java.io.ByteArrayOutputStream()
        blocks.blocks.foreach(bytes.write(_))
        val value=bytes.toByteArray
        Check(value.length.toLong==blocks.length && blocks.expectedSha256.forall(d => d.hex==digest(value)),"internal","invalid native raw preparation")
        new String(value,UTF_8)
      }
    }
    def name(w: LocalWrite,owner: ExtentOwner,logicalOffset: Long,prepared: LocalPreparation): Unit = w.install(prepared.text)
    def window(r: Unit,extent: MemoryRawFile,from: Long,until: Long): Array[Byte] = extent.window(from,until)
    def retire(w: LocalWrite,owner: ExtentOwner): Unit = w.release()
    // Native callers already have the validated string. Naming uses it without encoding it first.
    def file(source: UUID,index: Int,raw: RawFile): Local = {
      var named=Option.empty[Local]
      name(LocalWrite(text => named=Some(Local(MemoryRawFile(raw.copy(content=text)))),() => ()),
        ExtentOwner(OwnerIdentity(source,OwnerScope.Epoch,source),index),0L,AlreadyDecoded(raw.content))
      named.get
    }
  }

  private def digest(bytes: Array[Byte]): String = Sha256.fromBytes(MessageDigest.getInstance("SHA-256").digest(bytes)).hex
  private def blocks(text: String,from: Int,until: Int): Iterator[Array[Byte]] = new Iterator[Array[Byte]] {
    private var at=from
    def hasNext: Boolean = at<until
    def next(): Array[Byte] = {
      if(!hasNext) throw new NoSuchElementException("end of UTF-8 input")
      var end=at+math.min(BlockChars,until-at)
      if(end<until && Character.isHighSurrogate(text.charAt(end-1))) end-=1
      val encoded=text.substring(at,end).getBytes(UTF_8)
      at=end
      encoded
    }
  }
  private def width(point: Int): Int = if(point<0x80) 1 else if(point<0x800) 2 else if(point<0x10000) 3 else 4
  /** Seek an input string's UTF-8 offset without building its bytes, returning None when it cuts a scalar. */
  private def prefix(text: String,length: Long): Option[Int] = {
    var at=0; var size=0L
    while(at<text.length && size<length) {
      val point=text.codePointAt(at); size+=width(point); at+=Character.charCount(point)
    }
    Option.when(size==length)(at)
  }
  private def length(text: String,from: Int): Long = {
    var at=from; var size=0L
    while(at<text.length) { val point=text.codePointAt(at); size+=width(point); at+=Character.charCount(point) }
    size
  }
  private def prefixDigest(text: String,at: Int): String = {
    val digest=MessageDigest.getInstance("SHA-256")
    blocks(text,0,at).foreach(digest.update)
    Sha256.fromBytes(digest.digest()).hex
  }
  def boundary[A](work: => A): A = try work catch {
    case busy: ByteFailure.Busy => throw StorageFailure(StorageFailureClass.Unavailable,None,busy)
    case fault: ByteFailure => throw StorageFailure(StorageFailureClass.Fault,None,fault)
  }

  final case class Naming(token: WriterToken,install: FileExtent => Unit)
  private final case class ObjectRow(owner: ExtentOwner,generation: WriterGeneration,length: Long,digest: Sha256)
  private given Ordering[ObjectId] = Ordering.by(id => (id.high,id.low))
  private val NoObjects=TreeSet.empty[ObjectId]
  private final case class Rows(objects: Map[ObjectId,ObjectRow],sources: Map[UUID,TreeSet[ObjectId]],attempts: Map[UUID,TreeSet[ObjectId]],
      purged: Set[UUID],retired: Set[UUID],purgeWork: Set[UUID],uploadWork: Set[UUID],tickets: Map[ObjectId,EraseClaim.Ticket],fenced: Set[ObjectId])
  private val EraseBatch=256

  final class External(resource: OnBytes) extends ExtentPlacement[Unit,Naming] with EraseClaims[Unit] {
    type Prepared = FilePreparation
    type Extent = FileExtent
    private val bytes=resource.bytes
    private val activeWriter=new ThreadLocal[WriterToken]()
    // Same-archive reclaim may delay staging, not refuse it. Both locks precede the archive writer;
    // the byte store's own scopes still exclude users outside this adapter.
    private val localShards=Array.fill(256)(new ReentrantReadWriteLock(true))
    private var rows=Rows(Map.empty,Map.empty,Map.empty,Set.empty,Set.empty,Set.empty,Set.empty,Map.empty,Set.empty)
    def kept(): () => Unit = { val saved=rows; () => rows=saved }
    def fresh(owner: OwnerIdentity): WriterToken =
      WriterToken(owner,WriterGeneration(UUID.randomUUID()),Shard(owner.source.hashCode() & 255))
    def staging[A](token: WriterToken)(work: => A): A = boundary {
      val staging=localShards(token.shard.value).readLock()
      staging.lock()
      try bytes.withStaging(token) {
        activeWriter.set(token)
        try work finally activeWriter.remove()
      } finally staging.unlock()
    }
    def prepare(token: WriterToken,blocks: BoundedBlocks): FilePreparation = FilePreparation(token,bytes.put(token,blocks))
    def name(w: Naming,owner: ExtentOwner,logicalOffset: Long,prepared: FilePreparation): Unit = {
      val token=w.token; val result=prepared.bytes; val id=result.id; val identity=owner.identity
      Check(token==activeWriter.get() && token==prepared.token && identity==token.owner && id.shard==token.shard,"internal","wrong raw writer generation")
      Check(!rows.purged(identity.source) && !rows.retired(identity.scopeId) && !rows.objects.contains(id) && !rows.fenced(id),
        "internal","raw object is already named or fenced")
      Check(owner.fileIndex>=0 && logicalOffset>=0L && result.length>0L && result.length<=Long.MaxValue-logicalOffset,
        "internal","invalid raw extent")
      rows=rows.copy(objects=rows.objects.updated(id,ObjectRow(owner,token.generation,result.length,result.sha256)),
        sources=rows.sources.updated(identity.source,rows.sources.getOrElse(identity.source,NoObjects)+id),
        attempts=if(identity.scope==OwnerScope.Attempt) rows.attempts.updated(identity.scopeId,rows.attempts.getOrElse(identity.scopeId,NoObjects)+id) else rows.attempts)
      w.install(FileExtent(logicalOffset,result.length,id,0L))
    }
    private def rawRead(id: ObjectId,offset: Long,count: Int): Array[Byte] = {
      val answer=boundary {
        try bytes.read(id,offset,count) catch {
          case _: ByteFailure.Short | _: ByteFailure.Missing => throw DomainError("internal","named raw bytes do not cover the recorded extent")
        }
      }
      Check(answer.length==count,"internal","inexact immutable byte read")
      answer
    }
    def window(r: Unit,extent: FileExtent,from: Long,until: Long): Array[Byte] = {
      val allocated=rows.objects.getOrElse(extent.objectId,throw DomainError("internal","raw extent has no object"))
      Check(extent.offset>=0 && extent.length>0 && extent.objectOffset>=0 && extent.length<=allocated.length-extent.objectOffset &&
        from>=extent.offset && until>from && until-extent.offset<=extent.length && until-from<=ImmutableBytes.MaxReadBytes,
        "internal","invalid immutable byte range")
      rawRead(extent.objectId,Math.addExact(extent.objectOffset,from-extent.offset),(until-from).toInt)
    }
    def read(content: Content,from: Long,until: Long): Array[Byte] = {
      Check(from>=0 && until>=from && until<=content.length && until-from<=Int.MaxValue,"internal","invalid raw file range")
      val answer=new Array[Byte]((until-from).toInt)
      if(from<until) {
        val first=content.extents.maxBefore(from+1).getOrElse(throw DomainError("internal","raw file has no extent at offset"))
        val extents=content.extents.iteratorFrom(first._1)
        var at=from
        while(at<until) {
          Check(extents.hasNext,"internal","raw file ends before its manifest length")
          val (start,extent)=extents.next()
          Check(start==extent.offset && start<=at && (at==from || start==at) && extent.length>0 && extent.length<=content.length-start &&
            at-start<extent.length,"internal","raw extents do not join")
          val end=math.min(until,start+extent.length)
          while(at<end) {
            val next=at+math.min(end-at,ImmutableBytes.MaxReadBytes.toLong)
            val part=window((),extent,at,next)
            System.arraycopy(part,0,answer,(at-from).toInt,part.length)
            at=next
          }
        }
      }
      answer
    }
    def initial(base: Option[Remote]): Content = base.fold(Empty)(_.content)
    def fullState(content: Content): Array[Byte] = {
      val pending=(content.length & 63).toInt
      if(pending==0) content.sha else content.sha++read(content,content.length-pending,content.length)
    }
    private def append(token: WriterToken,index: Int,base: Content,text: String,from: Int,size: Long,expected: Option[Sha256],
        records: Int,keys: IterableOnce[String])(admitted: => Unit): Content = {
      if(size==0L) { admitted; base }
      else {
        val hash=ResumableSha256.resume(fullState(base))
        val prepared=prepare(token,BoundedBlocks(size,expected,blocks(text,from,text.length).map(block => { hash.update(block); block })))
        Check(prepared.bytes.length==size && hash.length==Math.addExact(base.length,size),"internal","raw preparation length changed")
        admitted
        var named=base.extents
        name(Naming(token,extent => named=named.updated(extent.offset,extent)),ExtentOwner(token.owner,index),base.length,prepared)
        Content(hash.length,named,hash.state.take(StateBytes),Math.addExact(base.records,records),base.keys++keys)
      }
    }
    def part(token: WriterToken,base: Content,raw: String,received: Uploads.Received)(admitted: => Unit): Content =
      append(token,0,base,raw,0,received.rawBytes,None,received.records,received.keys)(admitted)

    /** The archive has already checked source/head and validated the entire request; only an epoch continuation may share its raw prefix. */
    def ingest(token: WriterToken,request: IngestRequest,head: Option[Remote],canContinue: Boolean): (List[Remote],Boolean) = {
      val continued=for {
        previous <- head if canContinue && request.files.head.path==previous.path
        at <- prefix(request.files.head.content,previous.size)
        if prefixDigest(request.files.head.content,at)==previous.sha256
      } yield (previous.content,at)
      val stored=request.files.zipWithIndex.map { (file,index) =>
        val (base,from)=continued.getOrElse((Empty,0))
        val ids=List.newBuilder[String]
        val records=UploadValidation.records(file.content.substring(from))(ids ++= _)
        val keys=UploadValidation.parentKeys(ids.result()).iterator.map(Uploads.key)
        val content=append(token,index,base,file.content,from,length(file.content,from),Option.when(from==0)(Sha256(file.sha256)),records,keys)(())
        Remote(file.path,file.sha256,content)
      }
      (stored,continued.nonEmpty)
    }

    /** Commit promotes the whole attempt root, not its individual objects. The source index keeps all old revisions. */
    def promote(attempt: UUID): Unit = {
      Check(!rows.retired(attempt),"internal","cannot promote retired raw extents")
      rows=rows.copy(attempts=rows.attempts-attempt)
    }
    def pending(attempt: UUID): Boolean = rows.attempts.contains(attempt)
    def retire(w: Naming,owner: ExtentOwner): Unit = {
      val attempt=owner.identity.scopeId
      if(pending(attempt) && !rows.retired(attempt))
        rows=rows.copy(retired=rows.retired+attempt,uploadWork=rows.uploadWork+attempt)
    }
    def retireAttempt(source: UUID,attempt: UUID): Unit = {
      val identity=OwnerIdentity(source,OwnerScope.Attempt,attempt)
      // Retirement is metadata-only and never opens a physical scope.
      retire(Naming(fresh(identity),_ => ()),ExtentOwner(identity,0))
    }
    def purge(source: UUID): Unit = if(!rows.purged(source)) {
      val next=if(rows.sources.contains(source)) rows.purgeWork+source else rows.purgeWork
      rows=rows.copy(purged=rows.purged+source,purgeWork=next)
    }
    def pendingPurge: Boolean = rows.purgeWork.nonEmpty
    private def eligible(row: ObjectRow): Boolean = {
      val owner=row.owner.identity
      rows.purged(owner.source) || (owner.scope==OwnerScope.Attempt && rows.retired(owner.scopeId) && rows.attempts.contains(owner.scopeId))
    }
    def claimForErase(w: Unit,id: ObjectId,generation: Option[WriterGeneration]): EraseClaim = rows.objects.get(id) match {
      case Some(row) if generation.contains(row.generation) && eligible(row) =>
        rows.tickets.getOrElse(id,{
          val ticket=new EraseClaim.Ticket(resource.binding,id,UUID.randomUUID())
          rows=rows.copy(tickets=rows.tickets.updated(id,ticket),fenced=rows.fenced+id)
          ticket
        })
      case _ => EraseClaim.Skip
    }
    def ackErased(w: Unit,ticket: EraseClaim.Ticket): Unit = {
      val id=ticket.id
      Check(rows.tickets.get(id).contains(ticket),"internal","wrong raw erase ticket")
      val owner=rows.objects(id).owner.identity
      def remove(index: Map[UUID,TreeSet[ObjectId]],key: UUID): Map[UUID,TreeSet[ObjectId]] = index.get(key) match {
        case Some(ids) if ids.size==1 && ids(id) => index-key
        case Some(ids) => index.updated(key,ids-id)
        case None => index
      }
      rows=rows.copy(objects=rows.objects-id,tickets=rows.tickets-id,sources=remove(rows.sources,owner.source),attempts=remove(rows.attempts,owner.scopeId))
    }

    // Iterate the immutable set as it stood when this step started, not work added during the pass.
    def cleanupGroups(purge: Boolean): Iterator[UUID] = (if(purge) rows.purgeWork else rows.uploadWork).iterator
    def batch(purge: Boolean,group: UUID): Vector[(ObjectId,WriterGeneration)] = {
      val index=if(purge) rows.sources else rows.attempts
      index.getOrElse(group,NoObjects).iterator.take(EraseBatch).filter { id =>
        // All the objects of an attempt have one source. Purged attempts are left to deletePurged.
        purge || !rows.purged(rows.objects(id).owner.identity.source)
      }.map(id => (id,rows.objects(id).generation)).toVector
    }
    def finishCleanup(purge: Boolean,group: UUID): Unit = {
      if(purge) {
        if(!rows.sources.contains(group)) rows=rows.copy(purgeWork=rows.purgeWork-group)
      } else if(!pending(group)) rows=rows.copy(uploadWork=rows.uploadWork-group,retired=rows.retired-group)
    }
    def reclaim(shard: Shard)(work: => Unit): Boolean = boundary {
      val reclaim=localShards(shard.value).writeLock()
      // Do not wait for staging or bypass a writer already waiting for this shard.
      if(!reclaim.tryLock(0L,TimeUnit.NANOSECONDS)) false
      else try bytes.tryReclaim(shard)(work).nonEmpty finally reclaim.unlock()
    }
    def erase(id: ObjectId): Unit = boundary(bytes.erase(id))
  }
}
