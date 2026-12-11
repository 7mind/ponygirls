package chronicle.storage.memory

import chronicle.*

import chronicle.api.*
import chronicle.storage.files.{ExtentOwner,OwnerIdentity,OwnerScope}
import chronicle.storage.memory.MemoryFilePlacement.{Content,External,Local,Remote}
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.UUID
import scala.collection.mutable
import ponygirls.retrieval.RetrievalUnit

/** A point inside a unit of work of the uploads' port, or of an ingest, at which a case can hold the unit
  * (ContractStore.held): the unit has read what it decides on and has decided, and nothing of it has taken effect. */
/** What the in-memory archive ([[MemoryArchive]]) keeps of part uploads (slice F6 of the storage ports): [[UploadStore]]
  * as PostgresUploads keeps it, stated again by hand. Where the protocol decides without stored state the two apply
  * one function ([[Uploads]]: the checks of a declaration and of a part, the limits' arithmetic, the commit's
  * comparison, what an attempt answers); what PostgreSQL's statements and keys decide is stated again here, and
  * UploadStoreContract holds the two together. Every member is called under the archive's monitor, so every
  * operation is one unit. An exception restores its entry state. The two recorded refusals (an ended lease, a failed
  * commit) return their refusal from the unit rather than throwing inside it.
  *
  * An attempt holds what its parts brought (`received`) until its commit makes it the revision's, or until the sweep
  * removes it. `owns` says that it still holds it and `cleaned` that nothing of the attempt is left to remove, as
  * PostgreSQL's column does. PostgreSQL keeps those rows past the committed counts of an epoch
  * (`ch_epochs.tail_upload`), where the next writer of the source writes, so there that writer removes them first;
  * nothing a port answers tells when they went (UploadStore, ''What is kept''), and this archive leaves them to its
  * sweep. That is this archive's own way, the least it has to do, and it is not held to it: the port lets a store
  * remove them when the attempt ends, and no case asserts that an ended attempt still holds them here before the
  * sweep (StorageMaintenanceContract asserts that none is left after it). */
private[chronicle] class MemoryUploads(archive: MemoryUploads.Archive) {
  import MemoryUploads.*
  protected def opening(): Unit = ()
  protected def appending(): Unit = ()
  protected def committing(): Unit = ()
  protected def leaseChanged(id: UUID,until: Option[Instant]): Unit = ()
  /** One accepted part: its stored messages and its raw lines. */
  private[chronicle] final case class Part(messages: List[Message],raw: Option[String])
  /** The head an attempt appends to: its messages, its raw and the number of its records. */
  private[chronicle] final case class Base(messages: List[Message],local: Option[String],remote: Option[Remote],rawBytes: Long,records: Int,keys: Set[String])
  private[chronicle] final class Record(val id: UUID,val owner: String,val key: String,val requestId: UUID,val number: Int,val session: UUID,val declaration: UploadOpen,val digest: String,
      val epoch: UUID,private var base: Option[Base],var expires: Instant) extends UploadAttempt {
    var phase: UploadPhase = UploadPhase.Open
    var failure: Option[String] = None
    var receipt: Option[IngestReceipt] = None
    var terminal: Option[Instant] = None
    var owns=true
    var cleaned=false
    var received=Vector.empty[Part]
    /** The digest of every accepted part by its ordinal: kept with the attempt, also once what it received is removed. */
    var digests=Vector.empty[String]
    var messages=0
    var rawBytes=0L
    var records=0
    private var nativeState = if(archive.external.isDefined) Array.emptyByteArray else base.flatMap(_.local).fold(ResumableSha256().state)(raw => ResumableSha256().update(raw.getBytes(UTF_8)).state)
    var extents: Option[Content] = archive.external.map(_.initial(base.flatMap(_.remote)))
    def rawState: Array[Byte] = extents.fold(nativeState)(content => archive.external.get.fullState(content))
    def advanceDigest(raw: String): Unit = nativeState=ResumableSha256.resume(nativeState).update(raw.getBytes(UTF_8)).state
    def storesNativeRaw: Boolean = base.exists(_.local.exists(_.nonEmpty)) || received.exists(_.raw.exists(_.nonEmpty))
    def hasDigestState: Boolean = nativeState.nonEmpty || extents.nonEmpty
    var chain: Array[Byte] = MessageChain.extend(MessageChain.initial,base.fold(List.empty[Message])(_.messages))
    var maxRecordIndex= -1
    /** The message ids of the revision so far, and the keys of everything a parentId can name in it: its message ids
      * and the ids of its raw records (PostgreSQL: the epoch's message rows and record keys). */
    val messageIds: mutable.Set[String] = mutable.Set.from(base.toList.flatMap(_.messages.map(_.id)))
    val known: mutable.Set[String] = mutable.Set.from(base.toList.flatMap { head =>
      head.messages.map(msg => Uploads.key(msg.id))++head.keys
    })
    /** The keys of the parentIds that nothing of the revision has brought yet (`ch_upload_parents`). */
    val pending=mutable.Set.empty[String]
    def parts: Int = digests.size
    private val baseMessages=base.fold(0)(_.messages.size)
    private val baseBytes=base.fold(0L)(_.rawBytes)
    private val baseRecords=base.fold(0)(_.records)
    def messageEnd: Int = baseMessages+messages
    def rawEnd: Long = baseBytes+rawBytes
    def recordEnd: Long = baseRecords.toLong+records
    def lastPart: Option[String] = digests.lastOption
    def expiresIn: Int = math.max(0L,math.ceil(java.time.Duration.between(archive.now,expires).toNanos/1e9).toLong).toInt
    def detach(): Unit = {
      base=None; received=Vector.empty; nativeState=Array.emptyByteArray; extents=None; chain=Array.emptyByteArray
      messageIds.clear(); known.clear(); pending.clear()
      owns=false
    }
    def release(): Unit = { detach(); cleaned=true }
    def kept(): () => Unit = {
      val disposition=(phase,failure,receipt,terminal,expires,owns,cleaned)
      val payload=(base,received,digests,messages,rawBytes,records,nativeState,chain,maxRecordIndex,extents)
      import MemoryUnit.*
      together(contents(messageIds),contents(known),contents(pending),() => {
        phase=disposition._1; failure=disposition._2; receipt=disposition._3; terminal=disposition._4
        expires=disposition._5; owns=disposition._6; cleaned=disposition._7
        base=payload._1; received=payload._2; digests=payload._3; messages=payload._4; rawBytes=payload._5
        records=payload._6; nativeState=payload._7; chain=payload._8; maxRecordIndex=payload._9; extents=payload._10
      })
    }
    /** The revision this attempt commits: the base's raw and messages, then the parts', under the declaration. */
    def revision: IngestRequest = Uploads.envelope(declaration).copy(messages=base.toList.flatMap(_.messages)++received.flatMap(_.messages),
      files=if(archive.external.isDefined) Nil else List(RawFile(declaration.rawPath,declaration.digest,base.flatMap(_.local).getOrElse("")+received.flatMap(_.raw).mkString)))
    def remoteFiles: Option[List[Remote]] = extents.map(content => List(Remote(declaration.rawPath,declaration.digest,content)))
  }
  private[chronicle] val attempts=mutable.LinkedHashMap.empty[UUID,Record]
  private def leased(a: Record,until: Instant): Unit = { a.expires=until; leaseChanged(a.id,Some(until)) }

  /** The lease has ended by the store's clock (`expires_at<=clock_timestamp()`), whatever the attempt's phase says. */
  private def ended(a: Record): Boolean = !a.expires.isAfter(archive.reading)
  private[chronicle] def live(a: Record): Boolean = a.phase==UploadPhase.Open && !ended(a)
  private def expire(a: Record): Unit = { a.phase=UploadPhase.Expired; a.terminal=Some(archive.now) }
  private def of(owner: String,key: String): Iterator[Record] = attempts.valuesIterator.filter(a => a.owner==owner && a.key==key)
  private def state(config: Config,a: Record): UploadState = Uploads.state(a,UploadPolicy.limits(config))
  /** A unit whose refusal keeps what it recorded (PostgresUploads.settled). */
  private def settled[A](result: Either[DomainError,A]): A = result.fold(refusal => throw refusal,identity)
  private def updating[A](id: UUID)(work: => A): A = MemoryUnit.run(attempts.get(id).fold(() => ())(_.kept()))(work)
  /** The attempt for an operation of its own (PostgresUploads.current): an Open one whose lease has ended is recorded
    * Expired. */
  private def current(owner: String,id: UUID): Record = {
    archive.enabled(owner)
    val a=attempts.get(id).filter(_.owner==owner).getOrElse(throw DomainError("not-found","upload not found"))
    if(a.phase==UploadPhase.Open && ended(a)) expire(a)
    a
  }

  def open(config: Config,policy: UploadPolicy,owner: String,declared: UploadOpen): UploadState = {
    Uploads.declared(declared,config)
    // From here on the declaration is the one that is kept and compared, as PostgreSQL keeps it (Uploads.stored).
    val open=Uploads.stored(declared)
    val key=Uploads.sourceKey(open.source)
    val digest=Uploads.declarationDigest(open)
    archive.enabled(owner)
    archive.receipt(owner,key,open.requestId) match {
      case Some(committed) =>
        Uploads.committedAs(committed,digest)
        state(config,of(owner,key).find(a => a.requestId==open.requestId && a.phase==UploadPhase.Committed).getOrElse(throw Uploads.committedElsewhere))
      case None =>
        of(owner,key).find(_.requestId==open.requestId).foreach(bound => Uploads.boundTo(bound.digest,digest))
        // The source's Open attempt: live, or with an ended lease that this open records when it starts an attempt
        // (PostgreSQL: in the open's transaction, so only if the open commits).
        val standing=of(owner,key).find(_.phase==UploadPhase.Open)
        standing.filter(live) match {
          case Some(attempt) if attempt.requestId==open.requestId => state(config,attempt)
          case Some(_) => throw Uploads.sourceBusy
          case None =>
            archive.admit(owner)
            val source=archive.source(owner,key)
            Uploads.unpurged(source.exists(_.purged))
            val revision=source.fold(0)(_.revision)
            Uploads.startable(revision,open)
            val session=source.fold(UUID.randomUUID())(_.id)
            val base=open.base.map { declared =>
              (if(revision==0) None else archive.head(session,revision)).filter { (_,head,raw) =>
                Uploads.continues(open,declared,raw.path,head.digest,raw.size,head.messages.size,MessageChain.extend(MessageChain.initial,head.messages))
              }.getOrElse(throw Uploads.baseMismatch)
            }
            Uploads.withinOwnerBound(attempts.valuesIterator.count(a => a.owner==owner && live(a)),policy)
            opening()
            // Nothing refuses the open from here on.
            standing.foreach(expire)
            val number=of(owner,key).filter(_.requestId==open.requestId).map(_.number).maxOption.getOrElse(0)+1
            val record=new Record(UUID.randomUUID(),owner,key,open.requestId,number,session,open,digest,base.fold(UUID.randomUUID())(_._1),
              base.map { (_,head,file) => file match {
                case Local(raw) =>
                  val ids=List.newBuilder[String]
                  val records=UploadValidation.records(raw.file.content)(ids ++= _)
                  Base(head.messages,Some(raw.file.content),None,raw.size,records,UploadValidation.parentKeys(ids.result()).iterator.map(Uploads.key).toSet)
                case remote: Remote =>
                  Base(head.messages,None,Some(remote),remote.size,remote.content.records,remote.content.keys)
              } },archive.now)
            leased(record,archive.now.plusNanos(policy.ttl.toNanos))
            attempts(record.id)=record
            state(config,record)
        }
    }
  }
  def status(config: Config,owner: String,id: UUID): UploadState = updating(id)(state(config,current(owner,id)))
  def appendPart(config: Config,policy: UploadPolicy,owner: String,id: UUID,part: UploadPart,bodyBytes: Long): UploadState = archive.external match {
    case None => archive.locked {
      val content=Uploads.received(part,bodyBytes,config)
      settled(updating(id)(admitPart(config,owner,id,part,content) { a =>
        appending()
        requireLease(a)
        import MemoryFilePlacement.{AlreadyDecoded,InStore,LocalWrite}
        InStore.name(LocalWrite(raw => a.received:+=Part(content.messages,Some(raw)),() => ()),ExtentOwner(attemptOwner(a),0),a.rawEnd,AlreadyDecoded(part.raw))
        a.advanceDigest(part.raw)
        accepted(config,policy,a,part,content)(archive.now)
      })).merge
    }
    case Some(files) =>
      val content=Uploads.received(part,bodyBytes,config)
      val admitted=archive.committed {
        settled(updating(id)(admitPart(config,owner,id,part,content)(a => files.fresh(attemptOwner(a)))))
      }
      admitted.fold(identity,token => files.staging(token) { archive.committed {
        settled(MemoryUnit.run(files.kept())(updating(id)(admitPart(config,owner,id,part,content) { a =>
          val source=archive.source(owner,a.key)
          Uploads.unmoved(source.fold(0)(_.revision),source.forall(_.id==a.session),a.declaration)
          Check(attemptOwner(a)==token.owner,"internal","wrong upload writer")
          a.extents=Some(files.part(token,a.extents.get,part.raw,content) {
            appending()
            requireLease(a)
          })
          a.received:+=Part(content.messages,None)
          accepted(config,policy,a,part,content) {
            val renewal=archive.now
            if(!a.expires.isAfter(renewal)) throw Uploads.expired
            renewal
          }
        }))).merge
      } })
  }
  private def attemptOwner(a: Record): OwnerIdentity = OwnerIdentity(a.session,OwnerScope.Attempt,a.id)
  private def requireLease(a: Record): Unit = if(ended(a)) throw Uploads.expired
  private def admitPart[A](config: Config,owner: String,id: UUID,part: UploadPart,content: Uploads.Received)(write: Record => A): Either[DomainError,Either[UploadState,A]] = {
    val a=current(owner,id)
    Uploads.writable(a).toLeft {
      Uploads.unpurged(archive.source(owner,a.key).exists(_.purged))
      if(part.ordinal<a.parts) {
        Uploads.replayed(a.digests(part.ordinal),part)
        Left(state(config,a))
      } else {
        Uploads.admitted(config,a,part,content)
        if(content.messages.exists(message => a.messageIds(message.id))) throw Uploads.duplicateIds
        Right(write(a))
      }
    }
  }
  private def accepted(config: Config,policy: UploadPolicy,a: Record,part: UploadPart,content: Uploads.Received)(renewal: => Instant): UploadState = {
    a.messageIds++=content.messages.map(_.id)
    a.known++=content.keys
    a.pending--=content.keys
    a.pending++=content.parents.collect { case (_,key) if !a.known(key) => key }
    a.digests:+=part.sha256
    a.messages+=content.messages.size; a.rawBytes+=content.rawBytes; a.records=Math.addExact(a.records,content.records)
    a.chain=MessageChain.extend(a.chain,content.messages)
    a.maxRecordIndex=math.max(a.maxRecordIndex,content.maxRecordIndex.getOrElse(-1))
    leased(a,renewal.plusNanos(policy.ttl.toNanos))
    state(config,a)
  }
  def commit(owner: String,id: UUID): IngestReceipt = settled(archive.writeHead { heads =>
    val a=current(owner,id)
    a.receipt.fold(Uploads.writable(a).toLeft(()).flatMap(_ => committing(heads,owner,a)))(Right(_))
  })
  /** The only visibility point (PostgresUploads.commit): the recorded refusal, or the archive's head switch. */
  private def committing(heads: RetrievalUnit,owner: String,a: Record): Either[DomainError,IngestReceipt] = Uploads.failing(a,a.pending.size.toLong) match {
    case Some(refusal) =>
      a.phase=UploadPhase.Failed; a.failure=Some(refusal.code); a.terminal=Some(archive.now)
      Left(refusal)
    case None =>
      archive.admit(owner)
      val source=archive.source(owner,a.key)
      Uploads.unpurged(source.exists(_.purged))
      Uploads.unmoved(source.fold(0)(_.revision),source.forall(_.id==a.session),a.declaration)
      committing()
      val receipt=archive.switch(heads,owner,a.key,a.session,a.revision,a.epoch,a.declaration.requestId,a.digest,a.remoteFiles)
      archive.external.foreach(_.promote(a.id))
      // What the attempt received is the revision's now: it owns nothing, and nothing of it is left to remove.
      a.release()
      a.phase=UploadPhase.Committed; a.receipt=Some(receipt); a.terminal=Some(archive.now)
      archive.afterHeadWrite()
      Right(receipt)
  }
  def abort(config: Config,owner: String,id: UUID): UploadState = updating(id) {
    val a=current(owner,id)
    if(a.phase==UploadPhase.Open) { a.phase=UploadPhase.Aborted; a.terminal=Some(archive.now) }
    state(config,a)
  }

  /** `ingest` on a source, before it decides anything else (PostgresUploads.admitIngest): refused while an attempt of
    * the source is live. */
  def refuseIngest(owner: String,key: String): Unit = if(of(owner,key).exists(live)) throw Uploads.ingestBusy
  /** An `ingest` that stores a revision of the source: an attempt of the source whose lease has ended is recorded
    * Expired (PostgresUploads.admitIngest records it in the ingest's transaction, so only when that commits). */
  def ingesting(owner: String,key: String): Unit = of(owner,key).filter(a => a.phase==UploadPhase.Open).toList.foreach(expire)
  /** What a purge of the source calls first, in its unit (Auth, Operation.Purge): the source's Open attempt, whatever
    * its lease, ends Aborted with the failure Uploads.purged. */
  def purged(owner: String,key: String): Unit = of(owner,key).foreach { a =>
    if(a.phase==UploadPhase.Open) {
      a.phase=UploadPhase.Aborted; a.failure=Some(Uploads.purged); a.terminal=Some(archive.now)
    }
    archive.external match {
      case None => a.release()
      case Some(files) => files.purge(a.session); a.detach()
    }
  }
  def kept(): () => Unit = MemoryUnit.together((MemoryUnit.map(attempts)::attempts.valuesIterator.map(_.kept()).toList)*)
  /** The maintenance's step (PostgresMaintenance.sweepUploads): an Open attempt whose lease has ended is recorded
    * Expired; what an ended attempt received goes while the attempt still owns it, and the attempt is cleaned; then an
    * ended attempt that did not commit, is cleaned and ended longer ago than the retention is forgotten, with the
    * digests of its parts. One unit: nothing is in flight beside it. */
  private def endedPayload = attempts.valuesIterator.filter(a => a.phase!=UploadPhase.Open && !a.cleaned)
  def retireEnded(): Unit = {
    endLeases()
    archive.external.foreach(files => endedPayload.foreach { a =>
      files.retireAttempt(a.session,a.id)
      a.detach()
    })
  }
  private def endLeases(): Unit = attempts.valuesIterator.filter(a => a.phase==UploadPhase.Open && ended(a)).toList.foreach(expire)
  def sweep(): Unit = {
    if(archive.external.isEmpty) endLeases()
    endedPayload.filterNot(a => archive.external.exists(_.pending(a.id))).toList.foreach { a =>
      if(archive.external.isDefined) a.release()
      else MemoryFilePlacement.InStore.retire(MemoryFilePlacement.LocalWrite(_ => (),() => a.release()),ExtentOwner(attemptOwner(a),0))
    }
    val horizon=archive.now.minusNanos(Uploads.retention.toNanos)
    val retired=attempts.valuesIterator.filter(a => a.cleaned && Set(UploadPhase.Aborted,UploadPhase.Expired,UploadPhase.Failed)(a.phase) && a.terminal.exists(_.isBefore(horizon))).map(_.id).toList
    attempts--=retired; retired.foreach(id => leaseChanged(id,None))
  }

}
private[chronicle] object MemoryUploads {
  /** A source as an attempt finds it: its id, its head revision, whether it is purged. */
  final case class Source(id: UUID,revision: Int,purged: Boolean)
  /** What the uploads read and change of the archive that keeps them. */
  trait Archive {
    def writeHead[A](work: RetrievalUnit => A): A
    def afterHeadWrite(): Unit
    def external: Option[External]
    def locked[A](work: => A): A
    def committed[A](work: => A): A
    /** The store's clock, and the instant at which an operation judges the ends of leases by it. */
    def now: Instant
    def reading: Instant
    /** Refuses `unauthorized` for an owner that is not enabled. */
    def enabled(owner: String): Unit
    /** The admission of the owner's target that an ingest makes (`unavailable`). */
    def admit(owner: String): Unit
    def source(owner: String,key: String): Option[Source]
    /** The stored revision when the store keeps it as the lines of one raw file, with the epoch that holds it. */
    def head(source: UUID,revision: Int): Option[(UUID,IngestRequest,MemoryFilePlacement.File)]
    /** The digest bound to a request id that committed, by an ingest or by an upload. */
    def receipt(owner: String,key: String,requestId: UUID): Option[String]
    /** The archive's head switch, as its ingest makes it: `request` becomes the next revision of the source (created
      * as `session` when it has none), stored in `epoch`; the jobs switch; the receipt is stored under the request id
      * with `digest`. */
    def switch(heads: RetrievalUnit,owner: String,key: String,session: UUID,request: IngestRequest,epoch: UUID,requestId: UUID,digest: String,files: Option[List[Remote]]): IngestReceipt
  }
}
