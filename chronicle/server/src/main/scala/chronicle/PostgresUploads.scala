package chronicle

import chronicle.api.*
import chronicle.storage.files.{LogicalView,OwnerScope,Sha256,WriterToken}
import java.sql.{Connection,SQLException,Types}
import java.time.Instant
import java.util.UUID
import scala.util.Using
import ponygirls.retrieval.RetrievalUnit

/** [[UploadStore]] on PostgreSQL (append-only ingest spec §4): an open binds a request intent to the complete
  * declaration of the revision and starts an attempt; parts are validated one at a time and written straight into epoch
  * rows past every committed count, which only the attempt reaches (`ch_epochs.tail_upload`); the commit checks the
  * computed digest, counts and chain against the declaration and makes the revision visible in O(metadata). Every
  * operation is one transaction under the source's ingest lock, then the attempt row, then the source row: the lock order
  * of `/api/ingest` and purge. An open adds its attempt, and a part renews its attempt's lease, under the owner's upload
  * lock, taken last.
  *
  * How the port's guarantees are kept here: the units of one source take effect one after the other by the source's
  * ingest lock (`pg_advisory_xact_lock`), which `/api/ingest` takes too; a part, a commit, an abort and a status hold
  * their attempt's row (`FOR UPDATE`), on which a purge's abort of the live attempt waits, and the switch holds the
  * source's row as `/api/ingest`'s does; one live attempt of a source and one live or Committed attempt of an intent
  * are also the partial unique indexes of migration 025; the owner's live attempts are counted, and a lease renewed,
  * under the owner's upload lock; a message id that the epoch already holds is the unique key of migration 024, caught
  * as `invalid`; the leases are judged by `clock_timestamp()`; a recorded refusal is a transaction that commits and
  * whose call then fails. An open takes no lock that a purge takes, so it can start an attempt on a source that a
  * purge beside it tombstones: the port says what becomes of that attempt. */
sealed class PostgresUploads(db: Database,config: Config,policy: UploadPolicy) extends UploadStore {
  protected def fileStaging: Option[PostgresFileWrites.Staging] = None
  private lazy val files=fileStaging.map(_.selected)
  import PostgresUploads.*
  def limits: UploadLimits = UploadPolicy.limits(config)

  def open(owner: String,declared: UploadOpen): UploadState = {
    Uploads.declared(declared,config)
    // From here on the declaration is the one that is kept and compared: `jsonb` holds no U+0000.
    val open=Uploads.stored(declared)
    val key=Uploads.sourceKey(open.source)
    val digest=Uploads.declarationDigest(open)
    db.transaction { c =>
      OwnerTargets.enabled(c,owner,true)
      Sql.lock(c,s"ingest:$owner:$key")
      Sql.one(c,"SELECT digest,result FROM ch_ingest_receipts WHERE owner=? AND source_key=? AND request_id=?",owner,key,open.requestId)(r =>
        (r.getString(1),Wire.decode(IngestReceipt.codecJson,Sql.json(r,"result")))) match {
        case Some((committed,receipt)) =>
          PostgresFileWrites.checkReceipt(c,receipt,files)
          Uploads.committedAs(committed,digest)
          state(Sql.one(c,s"$selectAttempt WHERE u.owner=? AND u.source_key=? AND u.request_id=? AND u.phase='Committed'",owner,key,open.requestId)(attempt(files))
            .getOrElse(throw Uploads.committedElsewhere))
        case None =>
          Sql.one(c,"SELECT declaration_digest,files_binding FROM ch_uploads WHERE owner=? AND source_key=? AND request_id=? LIMIT 1",owner,key,open.requestId) { r =>
            PostgresFileRows.requireBinding(PostgresFileRows.decodeBinding(r.getBytes(2)),PostgresFileWrites.binding(files))
            r.getString(1)
          }
            .foreach(Uploads.boundTo(_,digest))
          live(c,owner,key,files) match {
            case Some(attempt) if attempt.requestId==open.requestId => state(attempt)
            case Some(_) => throw Uploads.sourceBusy
            case None =>
              db.ingestTarget(c,owner)
              start(c,owner,key,open,digest)
          }
      }
    }
  }
  def status(owner: String,id: UUID): UploadState = settled(c => Right(state(current(c,owner,id))))
  def appendPart(owner: String,id: UUID,part: UploadPart,bodyBytes: Long): UploadState = {
    val content=Uploads.received(part,bodyBytes,config)
    def receive(c: Connection,writer: Option[WriterToken],decided: Unit => Unit): Either[DomainError,UploadState] = {
      val attempt=current(c,owner,id)
      Uploads.writable(attempt).toLeft {
        unpurged(c,owner,attempt)
        if(part.ordinal<attempt.parts) {
          Uploads.replayed(ordinal(c,id,part.ordinal).get,part)
          decided(())
          state(attempt)
        } else {
          Uploads.admitted(config,attempt,part,content)
          writer.foreach { token =>
            PostgresFileRows.requireMeta(token.owner.source==attempt.sessionId,"upload source identity changed")
            db.ingestTarget(c,owner)
            Sql.one(c,"SELECT id,revision,tombstone FROM ch_sources WHERE owner=? AND source_key=? FOR NO KEY UPDATE",owner,attempt.key) { r =>
              Uploads.unpurged(r.getBoolean(3))
              Uploads.unmoved(r.getInt(2),r.getObject(1,classOf[UUID])==attempt.sessionId,attempt.declaration)
            }.getOrElse(Uploads.unmoved(0,true,attempt.declaration))
          }
          write(c,owner,attempt,part,content,writer)
          val result=state(reread(c,id,files))
          decided(())
          result
        }
      }
    }
    fileStaging match {
      case None => settled(c => receive(c,None,_ => ()))
      case Some(staging) =>
        val external=staging.selected
        val source=db.transaction { c =>
          c.setReadOnly(true)
          OwnerTargets.enabled(c,owner,false)
          Sql.one(c,"SELECT session_id,files_binding FROM ch_uploads WHERE owner=? AND id=?",owner,id) { r =>
            PostgresFileRows.requireBinding(PostgresFileRows.decodeBinding(r.getBytes(2)),Some(external.binding))
            r.getObject(1,classOf[UUID])
          }.getOrElse(throw DomainError("not-found","upload not found"))
        }
        val writer=external.token(source,OwnerScope.Attempt,id)
        staging(writer) {
          PostgresFileWrites.confirmed[UploadState,Unit](done => settled(c => receive(c,Some(writer),done))) { _ =>
            db.transaction { c =>
              readAttempt(c,owner,id).filter(_ => ordinal(c,id,part.ordinal).contains(part.sha256)).map(state)
            }
          }
        }
    }
  }
  def commit(owner: String,id: UUID): IngestReceipt = HeadDualWrite.boundary {
    def joined(decided: IngestReceipt => Unit): IngestReceipt = db.searchUnits.writeJoined { (c,_,_,heads) =>
      val attempt=current(c,owner,id)
      val result=attempt.receipt.fold(Uploads.writable(attempt).toLeft(()).flatMap(_ => commit(c,heads,owner,attempt)))(Right(_))
      result.foreach(decided)
      result
    }.fold(error => throw error,identity)
    files match {
      case None => joined(_ => ())
      case Some(_) => PostgresFileWrites.writerBoundary {
        PostgresFileWrites.confirmed[IngestReceipt,IngestReceipt](joined) { expected =>
          db.transaction(c => readAttempt(c,owner,id).flatMap(_.receipt).filter(_==expected))
        }
      }
    }
  }
  def abort(owner: String,id: UUID): UploadState = settled { c =>
    val attempt=current(c,owner,id)
    if(attempt.phase==UploadPhase.Open) Sql.exec(c,"UPDATE ch_uploads SET phase='Aborted',terminal_at=clock_timestamp() WHERE id=?",id)
    Right(state(reread(c,id,files)))
  }

  /** A transaction whose refusal keeps what it wrote (an expired lease, a failed commit): it commits, then fails. */
  private def settled[A](f: Connection => Either[DomainError,A]): A = db.transaction(f).fold(error => throw error,identity)
  /** The attempt under its source's ingest lock and its row lock; an Open one whose lease passed ends Expired. */
  private def current(c: Connection,owner: String,id: UUID): Attempt = {
    OwnerTargets.enabled(c,owner,true)
    val key=Sql.one(c,"SELECT source_key FROM ch_uploads WHERE id=? AND owner=?",id,owner)(_.getString(1)).getOrElse(throw DomainError("not-found","upload not found"))
    Sql.lock(c,s"ingest:$owner:$key")
    // Retention deletes ended attempts without the source's lock: one may be gone once the lock is ours.
    expired(c,Sql.one(c,s"$selectAttempt WHERE u.id=? FOR UPDATE OF u",id)(attempt(files)).getOrElse(throw DomainError("not-found","upload not found")))
  }
  /** No expiry write during readback: serialize with any committing writer and read authoritative receipts. */
  private def readAttempt(c: Connection,owner: String,id: UUID): Option[Attempt] = {
    OwnerTargets.enabled(c,owner,true)
    Sql.one(c,"SELECT source_key FROM ch_uploads WHERE id=? AND owner=?",id,owner)(_.getString(1)).flatMap { key =>
      Sql.lock(c,s"ingest:$owner:$key")
      Sql.one(c,s"$selectAttempt WHERE u.id=? AND u.owner=?",id,owner)(attempt(files))
    }
  }
  private def ordinal(c: Connection,id: UUID,index: Int): Option[String] =
    Sql.one(c,"SELECT sha256 FROM ch_upload_parts WHERE upload=? AND ordinal=?",id,index)(_.getString(1))
  private def state(a: Attempt): UploadState = Uploads.state(a,limits)

  /** A new attempt of the intent, after the source's CAS: an append owns the head epoch's tail, a replacement a new epoch. */
  private def start(c: Connection,owner: String,key: String,open: UploadOpen,digest: String): UploadState = {
    val source=Sql.one(c,"""SELECT s.id,s.revision,s.tombstone,r.files_binding FROM ch_sources s
      LEFT JOIN ch_revisions r ON r.session_id=s.id AND r.revision=s.revision WHERE s.owner=? AND s.source_key=?""",owner,key)(r =>
      (r.getObject(1,classOf[UUID]),r.getInt(2),r.getBoolean(3),PostgresFileRows.decodeBinding(r.getBytes(4))))
    def unpurged(): Unit = Uploads.unpurged(Sql.one(c,"SELECT tombstone FROM ch_sources WHERE owner=? AND source_key=?",owner,key)(_.getBoolean(1)).contains(true))
    unpurged()
    val revision=source.fold(0)(_._2)
    source.filter(_._2>0).foreach(head => PostgresFileRows.requireBinding(head._4,PostgresFileWrites.binding(files)))
    Uploads.startable(revision,open)
    val session=source.fold(UUID.randomUUID())(_._1)
    val id=UUID.randomUUID()
    val base=open.base.map { declared =>
      val head=(if(revision==0) None else EpochWriter.head(c,session,revision,unpurged,files)).filter(h => Uploads.continues(open,declared,h.rawPath,h.digest,h.rawBytes,h.messages,h.chain))
        .getOrElse(throw Uploads.baseMismatch)
      releaseTail(c,head.epoch,files)
      head
    }
    // The owner's live attempts are counted and the new one is added under the owner's upload lock. Only opens take it,
    // always after their source's lock, so opens of the owner's other sources cannot both take the last slot.
    Sql.lock(c,s"uploads:$owner")
    Uploads.withinOwnerBound(Sql.one(c,"SELECT count(*) FROM ch_uploads WHERE owner=? AND phase='Open' AND expires_at>clock_timestamp()",owner)(_.getInt(1)).get,policy)
    base.foreach(head => Sql.exec(c,"UPDATE ch_epochs SET tail_upload=? WHERE id=?",id,head.epoch))
    val epoch=base.fold {
      val epoch=UUID.randomUUID()
      Sql.exec(c,"INSERT INTO ch_epochs(id,session_id,raw_path,tail_upload) VALUES(?,?,?,?)",epoch,session,open.rawPath,id)
      epoch
    }(_.epoch)
    val bindingColumn=files.fold("")(_ => ",files_binding")
    val bindingValue=files.fold("")(_ => ",decode(?,'hex')")
    Using.resource(c.prepareStatement(s"""INSERT INTO ch_uploads(id,owner,source_key,request_id,attempt,session_id,declaration,declaration_digest,epoch,append,
        base_count,base_raw_bytes,base_records,base_message_bytes,base_fragment_count,raw_state,message_chain,message_time,phase,expires_at$bindingColumn)
      VALUES(?,?,?,?,(SELECT coalesce(max(attempt),0)+1 FROM ch_uploads WHERE owner=? AND source_key=? AND request_id=?),?,?::jsonb,?,?,?,?,?,?,?,?,?,?,?,'Open',clock_timestamp()+?::bigint*interval '1 millisecond'$bindingValue)""")) { s =>
      Sql.bind(s,List(id,owner,key,open.requestId,owner,key,open.requestId,session,Wire.encode(UploadOpen.codecJson,open).noSpaces,digest,epoch,base.isDefined,
        base.fold(0)(_.messages),base.fold(0L)(_.rawBytes),base.fold(0)(_.records),base.fold(0L)(_.messageBytes),base.fold(0L)(_.fragments)))
      s.setBytes(18,base.fold(files.fold(ResumableSha256().state)(_.placement.storedSha(ResumableSha256())))(_.rawState)); s.setBytes(19,base.fold(MessageChain.initial)(_.chain))
      base.flatMap(_.messageTime).fold(s.setNull(20,Types.VARCHAR))(time => s.setString(20,time.toString))
      s.setLong(21,policy.ttl.toMillis)
      files.foreach(f => s.setString(22,f.tag))
      s.executeUpdate()
    }
    state(reread(c,id,files))
  }
  /** Writes the part's rows past the attempt's, resolves parentIds against the epoch (pending ones wait for a later part)
    * and records the part's receipt and the attempt's new state, renewing its lease. */
  private def write(c: Connection,owner: String,a: Attempt,part: UploadPart,content: Uploads.Received,writer: Option[WriterToken]): Unit = {
    val prefix=LogicalView(a.sessionId,a.epoch,0,a.baseRawBytes)
    val tail=files.flatMap(_.draft(c,a.sessionId,a.id,a.epoch,a.baseRawBytes,a.rawEnd))
    val digest=files.fold(ResumableSha256.resume(a.rawState))(_.resume(c,prefix,tail,a.rawState))
    val appended=try EpochWriter.append(c,a.epoch,a.messageEnd,content.messages,part.raw,0,a.rawEnd,Math.toIntExact(a.recordEnd),digest,files.isEmpty) catch {
      case error: SQLException if PostgresFailures.uniqueViolationWithin(error) => throw Uploads.duplicateIds
    }
    Check(appended.records==content.records,"internal","written records differ from the validated part")
    Using.resource(c.prepareStatement("DELETE FROM ch_upload_parents WHERE upload=? AND parent_key IN(SELECT decode(k,'hex') FROM unnest(?::text[]) k)")) { s =>
      s.setObject(1,a.id); s.setArray(2,c.createArrayOf("text",content.keys.toArray)); s.executeUpdate()
    }
    Using.resource(c.prepareStatement("""INSERT INTO ch_upload_parents(upload,parent_key) SELECT ?,decode(p.key,'hex') FROM unnest(?::text[],?::text[]) p(id,key)
        WHERE NOT EXISTS(SELECT 1 FROM ch_epoch_messages m WHERE m.epoch=? AND m.message_id=p.id)
          AND NOT EXISTS(SELECT 1 FROM ch_epoch_records r WHERE r.epoch=? AND r.record_key=decode(p.key,'hex')) ON CONFLICT DO NOTHING""")) { s =>
      s.setObject(1,a.id); s.setArray(2,c.createArrayOf("text",content.parents.map(_._1).toArray)); s.setArray(3,c.createArrayOf("text",content.parents.map(_._2).toArray))
      s.setObject(4,a.epoch); s.setObject(5,a.epoch); s.executeUpdate()
    }
    val messages=a.messages+content.messages.size
    val rawBytes=a.rawBytes+content.rawBytes
    val records=Math.addExact(a.records,content.records)
    Sql.exec(c,"INSERT INTO ch_upload_parts(upload,ordinal,sha256,messages_end,raw_end,records_end) VALUES(?,?,?,?,?,?)",a.id,part.ordinal,part.sha256,messages,rawBytes,records)
    val messageTime=(content.messageTime++a.messageTime.map(Instant.parse)).maxOption
    // The lease passed since the attempt was read once an open, counting under the owner's upload lock, could see it
    // ended and give its slot away: the renewal holds that lock and happens only while the lease still runs. Otherwise
    // the part is refused, its rows roll back, and the attempt's earlier staging stays its own for the sweep.
    Sql.lock(c,s"uploads:$owner")
    files.zip(writer).foreach { (external,token) =>
      if(!Sql.one(c,"SELECT expires_at>clock_timestamp() FROM ch_uploads WHERE id=?",a.id)(_.getBoolean(1)).contains(true)) throw Uploads.expired
      external.part(c,token,prefix,tail,a.rawEnd,part.raw,content.rawBytes)
    }
    val renewed=Using.resource(c.prepareStatement(s"""UPDATE ch_uploads SET parts=parts+1,messages=?,raw_bytes=?,records=?,message_bytes=message_bytes+?,fragment_count=fragment_count+?,
        raw_state=?,message_chain=?,max_record_index=greatest(max_record_index,?),message_time=?,expires_at=clock_timestamp()+?::bigint*interval '1 millisecond'
        WHERE id=? AND expires_at>clock_timestamp()""")) { s =>
      s.setInt(1,messages); s.setLong(2,rawBytes); s.setInt(3,records); s.setLong(4,appended.messageBytes); s.setLong(5,appended.fragments)
      s.setBytes(6,files.fold(digest.state)(_.placement.storedSha(digest))); s.setBytes(7,MessageChain.extend(a.chain,content.messages)); s.setInt(8,content.maxRecordIndex.getOrElse(-1))
      messageTime.fold(s.setNull(9,Types.VARCHAR))(time => s.setString(9,time.toString)); s.setLong(10,policy.ttl.toMillis); s.setObject(11,a.id)
      s.executeUpdate()
    }
    if(renewed!=1) throw Uploads.expired
  }
  /** The only visibility point: the staged rows below the declared counts become the next revision of the source. */
  private def commit(c: Connection,heads: RetrievalUnit,owner: String,a: Attempt): Either[DomainError,IngestReceipt] = {
    val open=a.declaration
    val pending=Sql.one(c,"SELECT count(*) FROM ch_upload_parents WHERE upload=?",a.id)(_.getLong(1)).get
    val prefix=LogicalView(a.sessionId,a.epoch,0,a.baseRawBytes)
    val tail=files.flatMap(_.draft(c,a.sessionId,a.id,a.epoch,a.baseRawBytes,a.rawEnd))
    val checked=files.fold(a)(external => a.copy(rawState=external.resume(c,prefix,tail,a.rawState).state))
    Uploads.failing(checked,pending) match {
      case Some(refusal) =>
        Sql.exec(c,"UPDATE ch_uploads SET phase='Failed',failure=?,terminal_at=clock_timestamp() WHERE id=?",refusal.code,a.id)
        Left(refusal)
      case None =>
        val target=db.headIngestTarget(c,owner)
        Sql.exec(c,"INSERT INTO ch_sources(id,owner,source_key) VALUES(?,?,?) ON CONFLICT(owner,source_key) DO NOTHING",a.sessionId,owner,a.key)
        def source(lock: String): Int = Sql.one(c,s"SELECT id,revision,tombstone FROM ch_sources WHERE owner=? AND source_key=?$lock",owner,a.key) { r =>
          Uploads.unpurged(r.getBoolean("tombstone"))
          val revision=r.getInt("revision")
          Uploads.unmoved(revision,r.getObject("id",classOf[UUID])==a.sessionId,open)
          revision
        }.get
        val head=source("")
        val next=head+1
        val previous=if(head==0) None else EpochWriter.head(c,a.sessionId,head,() => source(""),files).map(_.epoch)
        val envelope=Uploads.envelope(open)
        val messageTime=a.messageTime.map(Instant.parse)
        val fileKey=files.map(_ => UUID.randomUUID())
        val columns="session_id,revision,epoch,envelope,message_count,record_count,raw_bytes,message_bytes,fragment_count,raw_state,message_chain,message_time"
        val values="?,?,?,?::jsonb,?,?,?,?,?,?,?,?"
        val insert=files.fold(s"INSERT INTO ch_revisions($columns) VALUES($values)")(_ =>
          s"INSERT INTO ch_revisions($columns,binding_id,files_binding,files_count) VALUES($values,?,decode(?,'hex'),1)")
        Using.resource(c.prepareStatement(insert)) { s =>
          s.setObject(1,a.sessionId); s.setInt(2,next); s.setObject(3,a.epoch); s.setString(4,EpochWriter.envelope(envelope))
          s.setInt(5,a.messageEnd); s.setInt(6,Math.toIntExact(a.recordEnd)); s.setLong(7,a.rawEnd); s.setLong(8,a.baseMessageBytes+a.messageBytes); s.setLong(9,a.baseFragments+a.fragments)
          s.setBytes(10,a.rawState); s.setBytes(11,a.chain)
          messageTime.fold(s.setNull(12,Types.VARCHAR))(time => s.setString(12,time.toString))
          files.foreach(f => { s.setObject(13,fileKey.get); s.setString(14,f.tag) })
          s.executeUpdate()
        }
        ArchiveProjection.persistEpoch(c,a.sessionId,next,envelope,a.messageEnd,messageTime)
        Sql.exec(c,"UPDATE ch_epochs SET tail_upload=NULL WHERE id=? AND tail_upload=?",a.epoch,a.id)
        source(" FOR NO KEY UPDATE")
        Sql.exec(c,"UPDATE ch_sources SET revision=? WHERE id=?",next,a.sessionId)
        val lastTimestamp=EpochWriter.lastTimestamp(envelope.metadata,messageTime)
        EpochWriter.switched(c,EpochWriter.Written(previous,Some(a.epoch),lastTimestamp))
        val receipt=IngestReceipt(open.requestId,a.sessionId,next,Jobs.switched(c,a.sessionId,next,target.profile))
        val stored=Wire.encode(IngestReceipt.codecJson,receipt).noSpaces
        Sql.exec(c,"INSERT INTO ch_ingest_receipts VALUES(?,?,?,?,?::jsonb)",owner,a.key,open.requestId,a.digest,stored)
        Sql.exec(c,"UPDATE ch_uploads SET phase='Committed',receipt=?::jsonb,terminal_at=clock_timestamp(),cleaned=true WHERE id=?",stored,a.id)
        HeadDualWrite.install(heads,owner,a.sessionId,next,envelope,lastTimestamp)
        files.foreach { external =>
          val promoted=external.promote(c,a.sessionId,a.id,prefix,tail,a.rawEnd,open.rawPath,Sha256(open.digest))
          external.placement.installManifest(c,a.sessionId,fileKey.get,Vector(promoted))
        }
        Right(receipt)
    }
  }
}
/** The statements of part uploads that other PostgreSQL adapters run inside their own transactions: `/api/ingest`'s
  * admission against a live attempt ([[PostgresArchive.ingest]]) and the maintenance's sweep of one attempt
  * ([[PostgresMaintenance.sweepUploads]]). A purge aborts its source's live attempt by a statement of its own. */
object PostgresUploads {
  private[chronicle] def external(db: Database,config: Config,policy: UploadPolicy,staging: PostgresFileWrites.Staging): PostgresUploads =
    new PostgresUploads(db,config,policy) { override protected val fileStaging=Some(staging) }
  /** The row of `ch_uploads`: `baseMessageBytes`, `baseFragments`, `messageBytes` and `fragments` are the revision
    * row's budget columns (EpochWriter.Appended), `cleaned` the mark that the attempt owns no staging any more. */
  private final case class Attempt(id: UUID,key: String,requestId: UUID,sessionId: UUID,declaration: UploadOpen,digest: String,epoch: UUID,
    baseCount: Int,baseRawBytes: Long,baseRecords: Int,baseMessageBytes: Long,baseFragments: Long,parts: Int,messages: Int,rawBytes: Long,records: Int,
    messageBytes: Long,fragments: Long,rawState: Array[Byte],chain: Array[Byte],maxRecordIndex: Int,messageTime: Option[String],phase: UploadPhase,cleaned: Boolean,
    receipt: Option[IngestReceipt],failure: Option[String],lastPart: Option[String],expiresIn: Int,expired: Boolean) extends UploadAttempt {
    def messageEnd: Int = baseCount+messages
    def rawEnd: Long = baseRawBytes+rawBytes
    def recordEnd: Long = baseRecords.toLong+records
  }
  private val selectAttempt = """SELECT u.*,(SELECT p.sha256 FROM ch_upload_parts p WHERE p.upload=u.id AND p.ordinal=u.parts-1) AS last_part,
    greatest(0,ceil(extract(epoch FROM u.expires_at-clock_timestamp())))::integer AS expires_in,u.expires_at<=clock_timestamp() AS expired FROM ch_uploads u"""
  private def attempt(files: Option[PostgresFileWrites.External])(r: java.sql.ResultSet): Attempt = {
    PostgresFileRows.requireBinding(PostgresFileRows.decodeBinding(r.getBytes("files_binding")),PostgresFileWrites.binding(files))
    Attempt(r.getObject("id",classOf[UUID]),r.getString("source_key"),r.getObject("request_id",classOf[UUID]),r.getObject("session_id",classOf[UUID]),
      Wire.decode(UploadOpen.codecJson,Sql.json(r,"declaration")),r.getString("declaration_digest"),r.getObject("epoch",classOf[UUID]),
      r.getInt("base_count"),r.getLong("base_raw_bytes"),r.getInt("base_records"),r.getLong("base_message_bytes"),r.getLong("base_fragment_count"),
      r.getInt("parts"),r.getInt("messages"),r.getLong("raw_bytes"),r.getInt("records"),r.getLong("message_bytes"),r.getLong("fragment_count"),
      r.getBytes("raw_state"),r.getBytes("message_chain"),r.getInt("max_record_index"),Option(r.getString("message_time")),
      UploadPhase.parse(r.getString("phase")).get,r.getBoolean("cleaned"),Option(r.getString("receipt")).map(receipt => Wire.decode(IngestReceipt.codecJson,Wire.parse(receipt))),
      Option(r.getString("failure")),Option(r.getString("last_part")),r.getInt("expires_in"),r.getBoolean("expired"))
  }
  private def reread(c: Connection,id: UUID,files: Option[PostgresFileWrites.External]): Attempt =
    Sql.one(c,s"$selectAttempt WHERE u.id=?",id)(attempt(files)).get
  private def expired(c: Connection,a: Attempt): Attempt =
    if(a.phase==UploadPhase.Open && a.expired) {
      Sql.exec(c,"UPDATE ch_uploads SET phase='Expired',terminal_at=clock_timestamp() WHERE id=?",a.id)
      a.copy(phase=UploadPhase.Expired)
    } else a
  /** The source's live attempt, row-locked; one whose lease passed ends Expired and is not live. */
  private def live(c: Connection,owner: String,key: String,files: Option[PostgresFileWrites.External]): Option[Attempt] =
    Sql.one(c,s"$selectAttempt WHERE u.owner=? AND u.source_key=? AND u.phase='Open' FOR UPDATE OF u",owner,key)(attempt(files)).map(expired(c,_)).filter(_.phase==UploadPhase.Open)
  /** A part's source has not been purged since its attempt started (a purge aborts the attempt first, so this is the
    * attempt of a source purged while no part held it). */
  private def unpurged(c: Connection,owner: String,a: Attempt): Unit =
    Uploads.unpurged(Sql.one(c,"SELECT tombstone FROM ch_sources WHERE owner=? AND source_key=?",owner,a.key)(_.getBoolean(1)).contains(true))
  /** The rows of `epoch` beyond its committed counts belong to `tail_upload`: a live owner keeps them (upload-busy); a
    * terminal one loses the companion rows now. An external tail stays claimed for physical cleanup; detaching
    * its companion rows neither retires nor acknowledges its byte inventory. Runs under the source's ingest lock. */
  private def releaseTail(c: Connection,epoch: UUID,files: Option[PostgresFileWrites.External]): Unit =
    Sql.one(c,"SELECT e.tail_upload,u.phase,u.files_binding FROM ch_epochs e LEFT JOIN ch_uploads u ON u.id=e.tail_upload WHERE e.id=? AND e.tail_upload IS NOT NULL",epoch)(r => (r.getObject(1,classOf[UUID]),Option(r.getString(2)),PostgresFileRows.decodeBinding(r.getBytes(3)))).foreach { case (owner,phase,root) =>
      PostgresFileRows.requireBinding(root,PostgresFileWrites.binding(files))
      if(phase.contains("Open")) throw Uploads.sourceBusy
      val floors=PostgresMaintenance.Floors.staged(c,epoch)
      while(PostgresMaintenance.deleteRows(c,epoch,floors)) ()
      Sql.exec(c,"UPDATE ch_epochs SET tail_upload=NULL WHERE id=?",epoch)
      if(files.isEmpty) Sql.exec(c,"UPDATE ch_uploads SET cleaned=true WHERE id=?",owner)
    }
  /** `/api/ingest` on a source (spec §4.6), under its ingest lock: refused while an upload attempt is live; the staging
    * that an ended attempt left in the head's epoch is deleted before the append. */
  private[chronicle] def admitIngest(c: Connection,owner: String,key: String,files: Option[PostgresFileWrites.External]): Unit = {
    if(live(c,owner,key,files).nonEmpty) throw Uploads.ingestBusy
    // Only an ended attempt that was not cleaned can own staging: without one, no epoch is read.
    if(Sql.one(c,"SELECT 1 FROM ch_uploads WHERE owner=? AND source_key=? AND NOT cleaned LIMIT 1",owner,key)(_ => true).nonEmpty)
      Sql.one(c,"SELECT r.epoch FROM ch_sources s JOIN ch_revisions r ON r.session_id=s.id AND r.revision=s.revision WHERE s.owner=? AND s.source_key=? AND r.epoch IS NOT NULL",owner,key)(_.getObject(1,classOf[UUID]))
        .foreach(releaseTail(c,_,files))
  }
  /** One step of the sweep for attempt `id`, under its source's ingest lock: a passed lease ends Expired; the staging of
    * an attempt that ended is deleted, `PostgresMaintenance.rowsPerStatement` rows per step, while the attempt still owns it,
    * then the tail is released (an epoch that no revision references goes with it) and the attempt is marked cleaned
    * (also when another attempt took its tail over). True while staging remains. */
  private[chronicle] def sweep(c: Connection,id: UUID): Boolean =
    Sql.one(c,s"$selectAttempt WHERE u.id=? FOR UPDATE OF u",id)(attempt(None)).map(expired(c,_)).filter(a => a.phase!=UploadPhase.Open && !a.cleaned).exists { a =>
      val more=drainCompanions(c,a)
      if(!more) Sql.exec(c,"UPDATE ch_uploads SET cleaned=true WHERE id=?",id)
      more
    }

  private def ownsCompanions(c: Connection,a: Attempt): Boolean =
    Sql.one(c,"SELECT 1 FROM ch_epochs WHERE id=? AND tail_upload=?",a.epoch,a.id)(_ => true).nonEmpty
  private def drainCompanions(c: Connection,a: Attempt): Boolean =
    ownsCompanions(c,a) && {
      val more=PostgresMaintenance.deleteRows(c,a.epoch,PostgresMaintenance.Floors.staged(c,a.epoch))
      if(!more) {
        val referenced=Sql.one(c,"SELECT 1 FROM ch_revisions WHERE epoch=? LIMIT 1",a.epoch)(_ => true).nonEmpty
        if(referenced) Sql.exec(c,"UPDATE ch_epochs SET tail_upload=NULL WHERE id=?",a.epoch) else Sql.exec(c,"DELETE FROM ch_epochs WHERE id=?",a.epoch)
      }
      more
    }

  private[chronicle] enum FileSweep {
    case Pass,MoreCompanions
    case Retired(owner: chronicle.storage.files.ExtentOwner)
  }
  private def fileSweepAttempt(c: Connection,id: UUID,selected: PostgresFileWrites.External): Option[Attempt] =
    Sql.one(c,s"$selectAttempt WHERE u.id=? FOR UPDATE OF u SKIP LOCKED",id)(attempt(Some(selected)))
      .map(expired(c,_)).filter(a => a.phase!=UploadPhase.Open && !a.cleaned).map { a =>
        PostgresFileRows.requireMeta(a.phase!=UploadPhase.Committed,"a committed upload still owns cleanup")
        a
      }
  private def fileOwner(a: Attempt): chronicle.storage.files.ExtentOwner =
    chronicle.storage.files.ExtentOwner(chronicle.storage.files.OwnerIdentity(a.sessionId,OwnerScope.Attempt,a.id),0)

  /** The ingest lock excludes companion reuse while this unit owns it. Retirement follows from the locked
    * terminal attempt even if another writer already detached its companions. No physical scope is taken here. */
  private[chronicle] def retireForSweep(c: Connection,id: UUID,selected: PostgresFileWrites.External): FileSweep =
    fileSweepAttempt(c,id,selected).fold[FileSweep](FileSweep.Pass) { a =>
      if(drainCompanions(c,a)) FileSweep.MoreCompanions
      else {
        val owner=fileOwner(a)
        selected.placement.retire(c,owner)
        FileSweep.Retired(owner)
      }
    }

  private[chronicle] def finishFileSweep(c: Connection,id: UUID,selected: PostgresFileWrites.External): Unit =
    fileSweepAttempt(c,id,selected).foreach { a =>
      val owner=fileOwner(a)
      PostgresFileRows.requireMeta(!ownsCompanions(c,a) && PostgresFileRows.privateTail(c,owner).isEmpty,
        "external upload cleanup has not retired its staging")
      if(selected.placement.endedTails(c,owner,None,1).isEmpty)
        Sql.exec(c,"UPDATE ch_uploads SET cleaned=true WHERE id=?",id)
    }
}
