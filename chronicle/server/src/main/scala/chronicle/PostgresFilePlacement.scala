package chronicle

import chronicle.storage.files.*
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.sql.{Connection,SQLException}
import java.util.{Arrays,UUID}
import scala.util.Using
import scala.util.control.NonFatal

private[chronicle] object PostgresFilePlacement {
  enum View {
    // The caller has rejoined the authorized revision and the pin in this read unit.
    case Committed(value: LogicalView)
    // The caller has rejoined the authorized attempt in this unit.
    case Private(owner: ExtentOwner,token: WriterToken,tail: UUID,end: Long)
  }
  final case class ManifestFile(view: LogicalView,path: String,digest: Sha256)
  final case class Candidate(id: ObjectId,generation: WriterGeneration)
  enum EraseUnit { case Claim,Acknowledge }
  enum ReclaimResult { case Busy,Skipped,Erased }
  /** Database-wide shard keys in a separate advisory key space from ingest and job locks. The fixture-only
    * gate pool is separate from the archive work pool. Its two roles use distinct existing admissions:
    * a collector cannot use a request slot a staging writer needs, nor be forced to queue behind one. */
  final class Gate(sessions: Database) {
    Check(sessions.separateReservedAdmission,"config","file staging and reclaim need separate gate admissions")
    private val lockClass=0x43484653 // CHFS

    // Only the advisory lock lives on this session, not a transaction around disk I/O. In particular,
    // a dropped claim connection does not release the gate, and idle-in-transaction timeout cannot drop it.
    private def session[A](c: Connection)(work: => A): A = {
      c.setAutoCommit(true)
      Using.resource(new AutoCloseable {
        def close(): Unit = if(!c.isClosed) c.setAutoCommit(false)
      })(_ => work)
    }
    private def lockStatement[A](c: Connection)(sql: => A): A = try sql catch {
      case error: SQLException =>
        // If a reply was lost, never return a potentially locked session to idle circulation.
        try c.abort(_.run()) catch { case NonFatal(abort) => error.addSuppressed(abort) }
        throw error
    }
    // The standing read locks the control table, which only a transaction may do. Give it one of its own, ended
    // before the callback; the session's advisory locks outlive it. Any server error, a lost reply of the commit
    // or rollback included, aborts the session (lockStatement); autocommit returns on every path that keeps it.
    private def standing(c: Connection,root: RootBinding): Boolean = lockStatement(c) {
      var aborted=false
      c.setAutoCommit(false)
      try {
        val active=PostgresTransferFence.unnamedReclaimActive(c,root)
        c.commit()
        active
      } catch { case error: Throwable =>
        // A rollback whose reply is lost aborts the session here, whatever the primary failure was.
        try lockStatement(c)(c.rollback()) catch { case NonFatal(rollback) => aborted=true; error.addSuppressed(rollback) }
        throw error
      } finally if(!aborted && !c.isClosed) c.setAutoCommit(true)
    }
    private def held[A](c: Connection,shard: Shard,unlock: String)(work: => A): A =
      Using.resource(new AutoCloseable {
        def close(): Unit = if(!c.isClosed) lockStatement(c) {
          PostgresFileRows.requireMeta(Sql.one(c,unlock,lockClass,shard.value)(_.getBoolean(1)).contains(true),
            "raw shard gate was not held")
        }
      })(_ => work)

    private[PostgresFilePlacement] def staging[A](root: RootBinding,token: WriterToken)
        (work: ((ExtentOwner,ObjectId) => Unit) => A): A = sessions.transaction { c => session(c) {
      val shard=token.shard
      // Advisory acquisition and reservations are separate autocommit statements. A session setting covers
      // each reservation; the next pool borrow DISCARDs ALL before handing the session back out.
      lockStatement(c)(Sql.exec(c,"SELECT pg_advisory_lock_shared(?,?),pg_catalog.set_config('synchronous_commit','on',false)",
        lockClass,shard.value))
      held(c,shard,"SELECT pg_advisory_unlock_shared(?,?)") {
        work { (owner,id) =>
          PostgresFileRows.requireMeta(c.getAutoCommit && owner.identity==token.owner && id.shard==shard,
            "raw reservation does not match the staging scope")
          val inserted=try PostgresFileRows.reserveObject(c,root,owner,token,id) catch {
            case error: Throwable =>
              // A missing acknowledgement grants no right to create either name. Close the physical session
              // before returning its pool handle; neither its GUC state nor its possibly held lock is reusable.
              try c.abort(_.run()) catch { case NonFatal(abort) => error.addSuppressed(abort) }
              try c.close() catch { case NonFatal(close) => error.addSuppressed(close) }
              throw error
          }
          if(inserted==0) throw ByteFailure.Collision(id)
          PostgresFileRows.requireMeta(inserted==1,"raw reservation insert was not confirmed")
        }
      }
    }}
    def tryReclaim[A](shard: Shard)(work: => A): Option[A] = sessions.tryPlacementGateSession { c => session(c) {
      val locked=lockStatement(c)(Sql.one(c,"SELECT pg_try_advisory_lock(?,?)",lockClass,shard.value)(_.getBoolean(1)).get)
      Option.when(locked)(held(c,shard,"SELECT pg_advisory_unlock(?,?)")(work))
    }}.flatten
    def tryUnnamedReclaim[A](shard: Shard,root: RootBinding)(work: => A): Option[A] = sessions.tryPlacementGateSession { c => session(c) {
      val locked=lockStatement(c)(Sql.one(c,"SELECT pg_try_advisory_lock(?,?)",lockClass,shard.value)(_.getBoolean(1)).get)
      if(!locked) None else held(c,shard,"SELECT pg_advisory_unlock(?,?)") {
        if(!lockStatement(c)(PostgresTransferFence.tryUnnamedTransfer(c,sessionScoped=true))) None
        else Using.resource(new AutoCloseable {
          def close(): Unit = if(!c.isClosed) lockStatement(c)(PostgresTransferFence.unlockUnnamedTransfer(c))
        })(_ => Option.when(standing(c,root))(work))
      }
    }}.flatten
  }
  /** The admission (not the SQL unit) was busy. The callback was never run. */
  final class EraseAdmissionBusy extends RuntimeException with scala.util.control.NoStackTrace
  trait EraseUnits {
    def gate: Gate
    /** A fresh snapshot, not the transaction that may have lost its reply. No queueing for an admission;
      * signal [[EraseAdmissionBusy]] instead of running the callback when no work slot is available. */
    def read[A](work: Connection => A): A
    /** Same-thread, caller-owned SQL unit; returns only after a confirmed commit. Same admission rule as `read`. */
    def write[A](step: EraseUnit)(work: Connection => A): A
  }
}

/** Dark metadata adapter. The caller still owns authority: use the existing ingest/attempt/source order, locks,
  * receipt/ordinal checks and database-clock lease decision. Reserve/recheck, name, publish and install a manifest
  * in caller-owned transactions; the revision, head, job and receipt are the caller's joined commit. Readback of
  * the archive's authoritative receipt (or ordinal) settles an uncertain naming reply, not compensation or a new put.
  *
  * Guard order: acquire the PostgreSQL shard gate (shared wait for a staging writer, exclusive try for a reclaimer),
  * then take the physical shard scope and keep it through the naming outcome or through erase and acknowledgement.
  * Release the physical scope first. Take archive locks before the placement source row; all placement mutations for a source serialize
  * on that row except the source-independent object reservation. A named claim takes no archive lock; it rereads
  * the inventory after taking the placement lock in READ COMMITTED. No SQL unit waits for a physical guard. Takeover changes a generation, not already accepted bytes.
  *
  * Readers take neither lock. Each authorized snapshot yields exact verified bytes or failure. A repeatable-read
  * reader predating purge can resolve the old manifest and still get Missing/Short from the byte store. No bytes
  * escape a failed window, and erasure does not wait for readers. Retirement is monotone and is not an unlink. */
private[chronicle] final class PostgresFilePlacement(binding: RootBinding,bytes: ReservedObjectBytes)
    extends ExtentPlacement[Connection,Connection] with EraseClaims[Connection] {
  import PostgresFilePlacement.*
  import PostgresFileRows.*

  type Extent = View
  /** The frozen placement seam can defer consumption. This is a one-shot input, never a prepared ID:
    * the only installed ID exists inside name's transaction and cannot escape it. */
  final class Prepared private[PostgresFilePlacement] (private[PostgresFilePlacement] val staging: Staging,
      private[PostgresFilePlacement] var input: Option[BoundedBlocks])
  private sealed trait Scope
  private final class Staging(val token: WriterToken,val reserve: (ExtentOwner,ObjectId) => Unit) extends Scope
  private final class Reclaim(val id: ObjectId) extends Scope { var erased=Option.empty[EraseClaim.Ticket] }
  private val scope=new ThreadLocal[Scope]()
  private def inScope[A](held: Scope)(work: => A): A = {
    if(scope.get()!=null) throw ByteFailure.Busy("nested PostgreSQL byte scope")
    scope.set(held)
    try work finally scope.remove()
  }
  def staging[A](token: WriterToken,gate: Gate)(work: => A): A = gate.staging(binding,token) { reserve =>
    inScope(new Staging(token,reserve)) { bytes.withStaging(token)(work) }
  }
  def prepare(token: WriterToken,blocks: BoundedBlocks): Prepared = scope.get() match {
    case held: Staging if held.token==token => new Prepared(held,Some(blocks))
    case _ => throw ByteFailure.Busy("no matching PostgreSQL staging scope")
  }

  private def writer(c: Connection): Unit =
    requireMeta(!c.getAutoCommit && !c.isReadOnly && c.getTransactionIsolation==Connection.TRANSACTION_READ_COMMITTED,
      "raw placement writes require a read-committed transaction")
  private def sourceState(c: Connection,id: UUID,lock: Boolean=false): Boolean = {
    val (root,retired)=source(c,id,lock).getOrElse(invalid("raw source inventory is absent"))
    requireBinding(root,Some(binding))
    retired
  }
  private def live(c: Connection,id: UUID,lock: Boolean=false): Unit = {
    if(lock) writer(c)
    liveSource(c,id,lock)
  }
  private def liveSource(c: Connection,id: UUID,lock: Boolean): Unit =
    if(sourceState(c,id,lock)) throw DomainError("not-found","raw content has been purged")
  private def changed(n: Int): Unit = requireMeta(n==1,"raw placement write did not affect one row")
  private def knownEpoch(c: Connection,k: Key): Epoch = epoch(c,k).getOrElse(invalid("raw extent epoch is absent"))
  private def knownTail(c: Connection,id: UUID): Tail = tail(c,id).getOrElse(invalid("raw extent tail is absent"))
  private def active(c: Connection,owner: ExtentOwner,token: WriterToken): Tail =
    privateTail(c,owner).filter(_.token==token).getOrElse(throw ByteFailure.Busy("raw writer has been fenced"))
  private def atBase(c: Connection,held: Tail): Unit =
    if(knownEpoch(c,held.key).frontier!=held.base) throw ByteFailure.Busy("raw prefix is no longer current")
  private def fresh(c: Connection,owner: ExtentOwner,token: WriterToken): Unit = {
    requireMeta(owner.identity==token.owner && owner.fileIndex>=0,"wrong raw writer identity")
    val inserted=Sql.exec(c,"""INSERT INTO ch_file_generations(source,scope,owner_id,file_index,generation,shard)
      VALUES(?,?,?,?,?,?) ON CONFLICT DO NOTHING""",(ownerParams(owner) ++ Seq(token.generation.value,token.shard.value))*)
    if(inserted!=1) throw ByteFailure.Busy("raw generation was already used")
  }

  /** A private tail appends at the archive-selected committed frontier. A zero-byte file gets a root but no object.
    * An old private slot must be retired explicitly with the caller's archive proof before it can be replaced. */
  def reserve(w: Connection,owner: ExtentOwner,token: WriterToken,prefix: LogicalView): UUID = {
    writer(w)
    val k=key(prefix)
    requireMeta(k.source==owner.identity.source && k.file==owner.fileIndex && k.file>=0 && prefix.committedEnd>=0,"invalid raw prefix")
    Sql.exec(w,"INSERT INTO ch_file_sources(source,binding) VALUES(?,decode(?,'hex')) ON CONFLICT DO NOTHING",k.source,hex(binding.encode))
    live(w,k.source,lock=true)
    if(privateTail(w,owner).nonEmpty) throw ByteFailure.Busy("raw owner already has a private tail")
    epoch(w,k) match {
      case None if prefix.committedEnd==0L =>
        changed(Sql.exec(w,"INSERT INTO ch_file_epochs(source,epoch,file_index) VALUES(?,?,?)",k.params*))
      case Some(value) if value.frontier==prefix.committedEnd => ()
      case _ => throw ByteFailure.Busy("raw prefix is no longer current")
    }
    fresh(w,owner,token)
    val id=UUID.randomUUID()
    changed(Sql.exec(w,"""INSERT INTO ch_file_tails(tail,source,epoch,file_index,scope,owner_id,generation,base,frontier,clean,state)
      VALUES(?,?,?,?,?,?,?,?,?,?,'private')""",id,k.source,k.epoch,k.file,owner.identity.scope.toString,owner.identity.scopeId,
      token.generation.value,prefix.committedEnd,prefix.committedEnd,prefix.committedEnd))
    id
  }
  def takeOver(w: Connection,owner: ExtentOwner,previous: WriterToken,next: WriterToken): Unit = {
    live(w,owner.identity.source,lock=true)
    val held=active(w,owner,previous)
    atBase(w,held)
    fresh(w,owner,next)
    changed(Sql.exec(w,"UPDATE ch_file_tails SET generation=? WHERE tail=?",next.generation.value,held.id))
  }
  def name(w: Connection,owner: ExtentOwner,logicalOffset: Long,prepared: Prepared): Unit = {
    if(scope.get() ne prepared.staging) throw ByteFailure.Busy("raw preparation escaped its staging scope")
    writer(w)
    val token=prepared.staging.token
    requireMeta(owner.identity==token.owner && owner.fileIndex>=0,"wrong raw writer identity")
    val blocks=prepared.input.getOrElse(throw ByteFailure.Busy("raw preparation was already consumed"))
    prepared.input=None
    val proof=new ObjectProof(blocks.length)
    var locked=Option.empty[ObjectId]
    val made=bytes.putReserved(binding,token,blocks.copy(blocks=blocks.blocks.map(proof.accept))) { id =>
      requireMeta(locked.isEmpty,"raw preparation requested more than one object")
      prepared.staging.reserve(owner,id)
      if(!lockReservation(w,binding,owner,token,id)) throw ByteFailure.Busy("raw reservation cannot be named")
      locked=Some(id)
    }
    val (digest,hashes)=proof.finish()
    requireMeta(locked.contains(made.id) && made.length==blocks.length && made.sha256==digest &&
      blocks.expectedSha256.forall(_==digest),"raw preparation does not match the admitted object")
    liveSource(w,owner.identity.source,lock=true)
    val held=active(w,owner,token)
    atBase(w,held)
    requireMeta(logicalOffset==held.end,"raw extent does not join the private tail")
    val next=end(logicalOffset,made.length)
    val stamped=seal(binding,held,made.id,token.generation,logicalOffset,made.length,made.sha256,hashes)
    if(nameReservation(w,binding,owner,held,made,logicalOffset,hashes,stamped)!=1)
      throw ByteFailure.Busy("raw reservation changed before naming")
    changed(Sql.exec(w,"UPDATE ch_file_tails SET frontier=? WHERE tail=?",next,held.id))
  }
  def publish(w: Connection,owner: ExtentOwner,token: WriterToken,expectedEnd: Long): LogicalView = {
    live(w,owner.identity.source,lock=true)
    val held=active(w,owner,token)
    atBase(w,held)
    requireMeta(held.end==expectedEnd,"raw tail does not end at the publication frontier")
    if(held.end>held.base) changed(Sql.exec(w,"""INSERT INTO ch_file_segments(source,epoch,file_index,start_offset,end_offset,tail)
      VALUES(?,?,?,?,?,?)""",(held.key.params ++ Seq(held.base,held.end,held.id))*))
    changed(Sql.exec(w,"UPDATE ch_file_tails SET state='published' WHERE tail=?",held.id))
    changed(Sql.exec(w,"UPDATE ch_file_epochs SET frontier=?,published=true WHERE source=? AND epoch=? AND file_index=?",
      (Seq(held.end) ++ held.key.params)*))
    held.key.view(held.end)
  }
  /** Only the caller, with the authoritative attempt/decision locked, may declare its private tail ended.
    * A published prefix is never retired through an attempt slot. */
  def retire(w: Connection,owner: ExtentOwner): Unit = {
    writer(w)
    source(w,owner.identity.source,lock=true).foreach { (root,_) =>
      requireBinding(root,Some(binding))
      privateTail(w,owner).foreach(held => changed(Sql.exec(w,"UPDATE ch_file_tails SET state='retired' WHERE tail=?",held.id)))
    }
  }
  /** Positive proof from the archive: a tombstoned source with no revisions. Purge both aborts the upload and
    * deletes the revisions in the transaction setting the tombstone; a tombstone is never reopened. */
  def retireSource(w: Connection,id: UUID): Unit = {
    val _=retireSourceWhen(w,id)(true)
  }
  /** Keep source and revision relation admission before the caller's live-attempt check, as at startup. */
  def retireSourceWhen(w: Connection,id: UUID)(ready: => Boolean): Boolean = {
    writer(w)
    val purged=Sql.one(w,"""SELECT s.tombstone AND NOT EXISTS(SELECT 1 FROM ch_revisions r WHERE r.session_id=s.id)
      FROM ch_sources s WHERE s.id=?""",id)(_.getBoolean(1)).contains(true)
    requireMeta(purged,"raw source is not irreversibly hidden")
    val eligible=ready
    if(eligible) source(w,id,lock=true).foreach { (root,retired) =>
      requireBinding(root,Some(binding))
      if(!retired) changed(Sql.exec(w,"UPDATE ch_file_sources SET retired=true WHERE source=?",id))
    }
    eligible
  }

  private final case class RevisionFiles(count: Int,epochView: Option[LogicalView])
  private def revisionFiles(c: Connection,source: UUID,revisionBinding: UUID): RevisionFiles =
    Sql.one(c,"SELECT files_binding,files_count,epoch,raw_bytes FROM ch_revisions WHERE session_id=? AND binding_id=?",
      source,revisionBinding) { r =>
      requireBinding(decodeBinding(r.getBytes("files_binding")),Some(binding))
      val count=r.getInt("files_count")
      requireMeta(count>0,"raw revision has no file count")
      val view=Option(uuid(r,"epoch")).map { epoch =>
        val rawBytes=r.getLong("raw_bytes")
        requireMeta(!r.wasNull() && rawBytes>=0,"raw revision has no valid byte frontier")
        LogicalView(source,epoch,0,rawBytes)
      }
      RevisionFiles(count,view)
    }.getOrElse(throw DomainError("not-found","raw revision is absent"))
  private def checkManifest(source: UUID,revision: RevisionFiles,files: Vector[ManifestFile]): Unit = {
    requireMeta(files.size==revision.count && files.zipWithIndex.forall((file,index) =>
      file.view.source==source && file.view.fileIndex==index),"raw revision has an inconsistent manifest")
    // Being a sealed prefix of an epoch is not enough: this revision authorizes just one epoch and frontier.
    revision.epochView.foreach { expected =>
      requireMeta(files.size==1 && files.head.view==expected,"raw manifest differs from the revision's epoch or byte frontier")
    }
  }
  /** The already inserted revision and all its file rows must commit in the same writer. Never used on replay. */
  def installManifest(w: Connection,source: UUID,revisionBinding: UUID,files: Vector[ManifestFile]): Unit = {
    live(w,source,lock=true)
    checkManifest(source,revisionFiles(w,source,revisionBinding),files)
    files.foreach { file =>
      val v=file.view
      committed(w,v)
      changed(Sql.exec(w,"""INSERT INTO ch_file_manifest(revision_binding,source,epoch,file_index,committed_end,path,sha256)
        VALUES(?,?,?,?,?,?,decode(?,'hex'))""",revisionBinding,source,v.epoch,v.fileIndex,v.committedEnd,file.path,file.digest.hex))
    }
  }
  private def readManifestFile(r: java.sql.ResultSet): ManifestFile =
    ManifestFile(key(r).view(r.getLong("committed_end")),r.getString("path"),Sha256.fromBytes(r.getBytes("sha256")))

  /** A window rechecks only its selected file, on the manifest's primary key. A missing row inside the
    * revision's declared range is an invariant failure, not a way of changing the authorized file list. */
  def manifestFile(r: Connection,source: UUID,revisionBinding: UUID,index: Int): Option[ManifestFile] = {
    val revision=revisionFiles(r,source,revisionBinding)
    live(r,source)
    Option.when(index>=0 && index<revision.count) {
      val file=Sql.one(r,"SELECT * FROM ch_file_manifest WHERE revision_binding=? AND file_index=?",
        revisionBinding,index)(readManifestFile).getOrElse(invalid("raw manifest file is absent"))
      requireMeta(file.view.source==source && file.view.fileIndex==index,"raw revision has an inconsistent manifest")
      revision.epochView.foreach(expected => requireMeta(revision.count==1 && file.view==expected,
        "raw manifest differs from the revision's epoch or byte frontier"))
      file
    }
  }

  def manifest(r: Connection,source: UUID,revisionBinding: UUID): Vector[ManifestFile] = {
    val revision=revisionFiles(r,source,revisionBinding)
    live(r,source)
    val files=Sql.rows(r,"SELECT * FROM ch_file_manifest WHERE revision_binding=? ORDER BY file_index",revisionBinding)(readManifestFile).toVector
    checkManifest(source,revision,files)
    files
  }

  private def committed(c: Connection,v: LogicalView): Epoch = {
    val k=key(v)
    val value=knownEpoch(c,k)
    requireMeta(value.published && v.committedEnd>=0 && v.committedEnd<=value.frontier,"raw view is not committed")
    // Old pins are cuts at publication boundaries, not arbitrary offsets into a newer segment.
    if(v.committedEnd>0 && v.committedEnd!=value.frontier)
      requireMeta(segmentAt(c,k,v.committedEnd-1).exists(_.end==v.committedEnd),"raw view is not a sealed frontier")
    value
  }
  private def checkObject(held: Tail,o: Obj): Unit = {
    requireMeta(o.start>=held.base && o.length>0 && o.length<=ImmutableBytes.MaxObjectBytes && o.end<=held.end &&
      MessageDigest.isEqual(o.seal,seal(binding,held,o.id,o.generation,o.start,o.length,o.sha,o.proof)),"invalid raw object position or proof")
  }
  private def selectedSegment(c: Connection,k: Key,s: Segment,frontier: Long): Tail = {
    val held=knownTail(c,s.tail)
    requireMeta(held.key==k && held.state=="published" && held.base==s.start && held.end==s.end && s.end<=frontier,
      "raw segment disagrees with its published tail")
    held
  }
  def window(r: Connection,extent: View,from: Long,until: Long): Array[Byte] = {
    requireMeta(from>=0 && until>=from && until-from<=ImmutableBytes.MaxReadBytes,"invalid raw byte window")
    val (k,frontier,prefix,privateEnd,staged)=extent match {
      case View.Committed(v) =>
        live(r,v.source)
        (key(v),committed(r,v).frontier,v.committedEnd,v.committedEnd,None)
      case View.Private(owner,token,id,limit) =>
        live(r,owner.identity.source)
        val held=active(r,owner,token)
        val e=knownEpoch(r,held.key)
        requireMeta(held.id==id && limit>=held.base && limit<=held.end && e.frontier>=held.base,"invalid private raw view")
        (held.key,e.frontier,held.base,limit,Some(held))
    }
    requireMeta(until<=privateEnd,"raw byte window exceeds the view")
    val answer=new Array[Byte]((until-from).toInt)
    var at=from
    def fill(held: Tail,stop: Long): Unit = {
      def named(o: Obj): Unit = {
        checkObject(held,o)
        requireMeta(o.ticket.isEmpty && !o.erased,"raw object is not named")
      }
      val found=anchors(r,held,at)
      val first=found.headOption.getOrElse(invalid("missing raw window anchor"))
      val previousEnd=found.lift(1).fold(held.base) { before => named(before); before.end }
      requireMeta(previousEnd==first.start,"raw extent overlap or gap at seek")
      def read(o: Obj): Unit = {
        named(o)
        requireMeta(o.start<=at && o.end>at,"raw extents do not cover the window")
        val through=math.min(stop,o.end)
        while(at<through) {
          val offset=end(o.extent.objectOffset,at-o.start)
          val block=offset/ProofBlockBytes
          val base=block*ProofBlockBytes
          val size=math.min(ProofBlockBytes.toLong,o.length-base).toInt
          val part=bytes.read(o.id,base,size)
          if(part.length!=size) throw ByteFailure.Short(o.id)
          val actual=hash().digest(part)
          val proofOffset=(block*Sha256.Size).toInt
          requireMeta(Arrays.equals(actual,0,Sha256.Size,o.proof,proofOffset,proofOffset+Sha256.Size),"raw bytes do not match the named object proof")
          val inside=(offset-base).toInt
          val count=math.min(through-at,(size-inside).toLong).toInt
          System.arraycopy(part,inside,answer,(at-from).toInt,count)
          at=end(at,count)
        }
      }
      read(first)
      // Seek by starts, not by the bytes already read: an overlap inside those bytes must not disappear.
      var lower=first.start
      var more=lower<stop-1
      while(more) {
        val batch=page(r,held,lower,stop,128)
        batch.foreach { o =>
          requireMeta(o.start==at,"raw extents contain a gap or overlap")
          read(o)
        }
        more=batch.size==128
        if(more) lower=batch.last.start
      }
      requireMeta(at==stop,"raw extents end before the window")
    }
    while(at<until && at<prefix) {
      val segment=segmentAt(r,k,at).getOrElse(invalid("raw window has no published segment"))
      requireMeta(segment.start<=at && segment.end>at,"raw segments contain a gap")
      fill(selectedSegment(r,k,segment,frontier),math.min(math.min(until,prefix),segment.end))
    }
    if(at<until) fill(staged.getOrElse(invalid("raw window has no private suffix")),until)
    answer
  }
  private val ShaStateBytes=8*Integer.BYTES+java.lang.Long.BYTES
  def storedSha(hash: ResumableSha256): Array[Byte] = hash.state.take(ShaStateBytes)
  def resumeSha(r: Connection,view: View,state: Array[Byte]): ResumableSha256 = {
    val length=view match { case View.Committed(v) => v.committedEnd; case View.Private(_,_,_,n) => n }
    requireMeta(state.length==ShaStateBytes && length>=0 && ByteBuffer.wrap(state).getLong(8*Integer.BYTES)==length,
      "raw hash progress does not match the named frontier")
    ResumableSha256.resume(state++window(r,view,length-(length&63),length))
  }

  def tails(r: Connection,id: UUID,after: Option[UUID],limit: Int): Vector[UUID] = {
    requireMeta(limit>0 && limit<=ImmutableBytes.MaxPageSize,"invalid raw inventory page size")
    source(r,id,lock=false).fold(Vector.empty[UUID]) { (root,_) =>
      requireBinding(root,Some(binding))
      val start=after.fold(Seq[Sql.Param](id))(tail => Seq(id,tail))
      val seek=if(after.isDefined) " AND tail>?" else ""
      Sql.rows(r,s"SELECT tail FROM ch_file_tails WHERE source=?$seek ORDER BY tail LIMIT ?",(start :+ limit)*)(uuid(_,"tail")).toVector
    }
  }
  /** Attempt upkeep can resume bounded work by owner even after the private slot stopped selecting the tail. */
  def endedTails(r: Connection,owner: ExtentOwner,after: Option[UUID],limit: Int): Vector[UUID] = {
    requireMeta(limit>0 && limit<=ImmutableBytes.MaxPageSize,"invalid raw inventory page size")
    source(r,owner.identity.source,lock=false).fold(Vector.empty[UUID]) { (root,_) =>
      requireBinding(root,Some(binding))
      val seek=if(after.isDefined) " AND tail>?" else ""
      Sql.rows(r,s"""SELECT tail FROM ch_file_tails WHERE source=? AND scope=? AND owner_id=? AND file_index=?
        AND state='retired' AND clean<frontier$seek ORDER BY tail LIMIT ?""",
        ((ownerParams(owner) ++ after.toList) :+ limit)*)(uuid(_,"tail")).toVector
    }
  }
  private def collectible(c: Connection,held: Tail,sourceRetired: Boolean): Boolean = {
    val segment=Sql.one(c,"SELECT start_offset,end_offset FROM ch_file_segments WHERE tail=?",held.id)(r => (r.getLong(1),r.getLong(2)))
    if(held.state=="published" && held.end>held.base)
      requireMeta(segment.contains((held.base,held.end)) && knownEpoch(c,held.key).frontier>=held.end,"published raw tail lost its segment")
    else requireMeta(segment.isEmpty,"unpublished raw tail has a segment")
    sourceRetired || held.state=="retired"
  }
  def next(r: Connection,tailId: UUID): Option[Candidate] = {
    val held=knownTail(r,tailId)
    if(collectible(r,held,sourceState(r,held.key.source)) && held.clean<held.end) {
      val o=page(r,held,held.clean-1,held.end,1).headOption.getOrElse(invalid("raw cleanup cursor has no object"))
      checkObject(held,o)
      requireMeta(!o.erased && o.start==held.clean,"raw cleanup cursor does not address pending work")
      Some(Candidate(o.id,o.generation))
    } else None
  }
  private def reclaimScope(id: ObjectId): Reclaim = scope.get() match {
    case held: Reclaim if held.id==id => held
    case _ => throw ByteFailure.Busy("no matching PostgreSQL reclaim scope")
  }
  private def ticket(o: Obj): EraseClaim.Ticket = EraseClaim.Ticket(binding,o.id,o.ticket.getOrElse(invalid("raw claim has no ticket")))
  private enum LockedObject {
    case Busy, Missing
    case Held(tail: Tail,obj: Obj,retired: Boolean)
  }
  /** Look up just the lock key. A metadata-only publisher can own this row without staging on the shard;
    * do not wait for it with the gate held. Decide only from inventory reread after the lock is acquired. */
  private def lockObject(w: Connection,id: ObjectId): LockedObject = {
    writer(w)
    Sql.one(w,"""SELECT t.source FROM ch_file_objects o JOIN ch_file_tails t USING(tail)
      WHERE o.object_id=decode(?,'hex')""",id.hex)(uuid(_,"source")).fold[LockedObject](LockedObject.Missing) { source =>
      Sql.one(w,"SELECT binding,retired FROM ch_file_sources WHERE source=? FOR UPDATE SKIP LOCKED",source) { r =>
        requireBinding(decodeBinding(r.getBytes(1)),Some(binding))
        r.getBoolean(2)
      }.fold[LockedObject](LockedObject.Busy) { retired =>
        val (tailId,obj)=objectById(w,id).getOrElse(invalid("raw inventory disappeared during claim"))
        val held=knownTail(w,tailId)
        requireMeta(held.key.source==source,"raw inventory moved between sources")
        checkObject(held,obj)
        LockedObject.Held(held,obj,retired)
      }
    }
  }
  private def tryClaim(w: Connection,id: ObjectId,generation: Option[WriterGeneration]): Option[EraseClaim] = {
    reclaimScope(id)
    lockObject(w,id) match {
      case LockedObject.Busy => None
      case LockedObject.Held(held,o,retired) if !o.erased && generation.contains(o.generation) && o.start==held.clean && collectible(w,held,retired) =>
        Some(if(o.ticket.nonEmpty) ticket(o) else {
          val claim=UUID.randomUUID()
          changed(Sql.exec(w,"UPDATE ch_file_objects SET ticket=? WHERE object_id=decode(?,'hex')",claim,id.hex))
          EraseClaim.Ticket(binding,id,claim)
        })
      case _ => Some(EraseClaim.Skip)
    }
  }
  def claimForErase(w: Connection,id: ObjectId,generation: Option[WriterGeneration]): EraseClaim =
    tryClaim(w,id,generation).getOrElse(EraseClaim.Skip)

  private def tryAcknowledge(w: Connection,t: EraseClaim.Ticket): Boolean = {
    requireBinding(Some(t.root),Some(binding))
    requireMeta(reclaimScope(t.id).erased.contains(t),"physical raw erase has not completed")
    lockObject(w,t.id) match {
      case LockedObject.Busy => false
      case LockedObject.Missing => invalid("raw erase ticket is not in inventory")
      case LockedObject.Held(held,o,retired) =>
        requireMeta(ticket(o)==t,"wrong raw erase ticket")
        if(!o.erased) {
          requireMeta(o.start==held.clean && collectible(w,held,retired),"raw erase ticket is no longer at the cleanup cursor")
          val stamp=seal(binding,held,o.id,o.generation,o.start,o.length,o.sha,Array.emptyByteArray)
          changed(Sql.exec(w,"UPDATE ch_file_objects SET erased=true,proof=''::bytea,seal=decode(?,'hex') WHERE object_id=decode(?,'hex')",
            hex(stamp),t.id.hex))
          changed(Sql.exec(w,"UPDATE ch_file_tails SET clean=? WHERE tail=?",o.end,held.id))
        }
        true
    }
  }
  def ackErased(w: Connection,t: EraseClaim.Ticket): Unit =
    if(!tryAcknowledge(w,t)) throw ByteFailure.Busy("raw erase acknowledgement source is held")
  private def possiblyLostReply(error: StorageFailure): Boolean =
    error.failureClass==StorageFailureClass.OutcomeUnknown ||
      (error.failureClass==StorageFailureClass.Unavailable && error.state.exists(s =>
        s.startsWith("08") || s=="57P01" || s=="57P02"))

  def reclaim(units: EraseUnits,id: ObjectId,generation: Option[WriterGeneration]): ReclaimResult = try {
    val guard=new Reclaim(id)
    units.gate.tryReclaim(id.shard) { inScope(guard) {
      bytes.tryReclaim(id.shard) {
        var issued=Option.empty[EraseClaim.Ticket]
        val claim=try units.write(EraseUnit.Claim) { c =>
          val result=tryClaim(c,id,generation)
          result.collect { case t: EraseClaim.Ticket => t }.foreach(t => issued=Some(t))
          result
        // A dropped COMMIT reply can surface as a disconnect. A definite fault must fail this step even
        // if readback would find a ticket from a previous successful claim.
        } catch { case error: StorageFailure if issued.nonEmpty && possiblyLostReply(error) =>
          Some(issued.filter(t => units.read { r =>
            objectById(r,id).exists { (tailId,o) =>
              val held=knownTail(r,tailId)
              val retired=sourceState(r,held.key.source)
              checkObject(held,o)
              !o.erased && o.ticket.contains(t.claim) && o.start==held.clean && collectible(r,held,retired)
            }
          }).getOrElse(throw error))
        }
        claim match {
          case None => ReclaimResult.Busy
          case Some(EraseClaim.Skip) => ReclaimResult.Skipped
          case Some(t: EraseClaim.Ticket) =>
            bytes.erase(id)
            guard.erased=Some(t)
            if(units.write(EraseUnit.Acknowledge)(c => tryAcknowledge(c,t))) ReclaimResult.Erased else ReclaimResult.Busy
        }
      }.getOrElse(ReclaimResult.Busy)
    }}.getOrElse(ReclaimResult.Busy)
  } catch {
    case busy: EraseAdmissionBusy if busy.getSuppressed.isEmpty => ReclaimResult.Busy
  }
}
