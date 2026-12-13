package chronicle

import chronicle.api.*
import chronicle.storage.files.{LogicalView,Sha256,WriterToken}
import chronicle.PostgresFilePlacement.View
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.sql.{Connection,PreparedStatement,Types}
import java.time.Instant
import java.util.UUID
import scala.util.Using

/** How `/api/ingest` stores a new revision. `Legacy` writes a snapshot with per-revision message and fragment rows;
  * `Epochs` stores every epoch-safe revision in an epoch (append-only ingest spec §3) and the others as `Legacy`. */
enum RevisionLayoutPolicy {
  case Legacy,Epochs
}
object RevisionLayoutPolicy {
  /** Every reader resolves epoch revisions through RevisionContent. */
  val production: RevisionLayoutPolicy = Epochs
}

/** The revision writer of `/api/ingest`, inside its transaction before the switch: the layout decision, the legacy writer
  * and the epoch writer, which appends only the delta to the head's epoch or writes the whole revision into a new epoch. */
object EpochWriter {
  /** The head's epoch before the switch and the written revision's epoch; None is the legacy layout. */
  final case class Written(previous: Option[UUID],epoch: Option[UUID],lastTimestamp: Option[Instant],finishFiles: () => Unit = () => ())
  /** An epoch revision: its epoch's raw path, its digest, counts, raw SHA-256 midstate and message chain. */
  private[chronicle] final case class Head(epoch: UUID,rawPath: String,digest: String,rawBytes: Long,messages: Int,records: Int,messageBytes: Long,fragments: Long,rawState: Array[Byte],chain: Array[Byte],messageTime: Option[Instant])
  /** What `append` wrote: the UTF-8 bytes of the message values, their fragment bound and the raw records. */
  private[chronicle] final case class Appended(messageBytes: Long,fragments: Long,records: Int)
  /** Raw segments hold whole lines and stay within this size unless one line is longer. */
  val segmentBytes: Int = 1024*1024
  /** A Problem passage fragment ends at the last scalar that fits, so each fragment of a text but its last holds at least
    * this many bytes: ceil(text bytes / fragmentTextBytes) bounds a text's fragments (the indexing budget). */
  val fragmentTextBytes: Int = ProblemPassages.maximumFragmentBytes-3
  /** The writer's transaction lets the fragment trigram index's pending list grow to this size and merges it with this
    * much memory, instead of the 4 MB defaults (ingest-c L6: fewer posting-page rewrites, 16-34 % less upload WAL).
    * Searches through the index scan the pending list until it is merged; the maintenance pass empties it. */
  val fragmentIndexMergeBytes: Long = 32L*1024*1024
  /** The fragment table's size (its statistics' row estimate) from which the writer batches merges; below it the 4 MB
    * defaults stay. With a full 32 MiB list the planner prices the trigram index above a sequential scan of a small
    * table: measured (ingest-c L6G), lexical searches read the whole table at 120,000 fragments (+0.8-1.1 s) and kept
    * the index from 160,000 (+0.02 s); this is 2.5 times that. */
  val fragmentIndexMergeMinimumFragments: Long = 400000
  private val batchSize = 128
  private val messageFetchSize = 32

  /** `head` is the revision the ingest read without a lock; a purge that committed since deleted it, and `recheckSource`,
    * the ingest's own source check, then fails with `gone`. */
  def write(c: Connection,layout: RevisionLayoutPolicy,id: UUID,head: Int,next: Int,snapshot: IngestRequest,recheckSource: () => Unit,
      external: Option[(PostgresFileWrites.External,WriterToken)]): Written = {
    val current=if(head==0) None else this.head(c,id,head,recheckSource,external.map(_._1))
    val previous=current.map(_.epoch)
    if(layout==RevisionLayoutPolicy.Legacy || !epochSafe(snapshot)) {
      val finish=external match {
        case None =>
          Sql.exec(c,"INSERT INTO ch_revisions(session_id,revision,snapshot) VALUES(?,?,?::jsonb)",id,next,Wire.encode(IngestRequest.codecJson,snapshot).noSpaces)
          () => ()
        case Some((files,token)) =>
          val key=UUID.randomUUID()
          val stored=Wire.encode(IngestRequest.codecJson,snapshot.copy(files=Nil)).mapObject(_.remove("files")).noSpaces
          Sql.exec(c,"INSERT INTO ch_revisions(session_id,revision,binding_id,snapshot,files_binding,files_count) VALUES(?,?,?,?::jsonb,decode(?,'hex'),?)",
            id,next,key,stored,files.tag,snapshot.files.size)
          () => {
            // Legacy files never continue a prior revision. Their epoch is the immutable revision binding.
            val manifest=snapshot.files.iterator.zipWithIndex.map { (file,index) =>
              files.whole(c,token,LogicalView(id,key,index,0L),file.content,0,PostgresFileWrites.size(file.content,0),file.path,Sha256(file.sha256))
            }.toVector
            files.placement.installManifest(c,id,key,manifest)
          }
      }
      ArchiveProjection.persist(c,id,next,snapshot)
      Written(previous,None,ArchiveProjection.latest(snapshot.metadata,snapshot.messages.iterator),finish)
    } else {
      val file=snapshot.files.head
      val base=current.flatMap(head => prefixEnd(head,file,snapshot.messages).map(head -> _))
      val epoch=base.fold {
        val epoch=UUID.randomUUID()
        Sql.exec(c,"INSERT INTO ch_epochs(id,session_id,raw_path) VALUES(?,?,?)",epoch,id,file.path)
        epoch
      }(_._1.epoch)
      val (time,finish)=epochRevision(c,id,next,epoch,snapshot,base,external)
      Written(previous,Some(epoch),time,finish)
    }
  }
  /** The stored revision `revision` of source `id`: an epoch revision, or None for a legacy one. The caller read the
    * revision without a lock; a purge that committed since deleted it, and `recheckSource`, the caller's own source check,
    * then fails with `gone`. */
  private[chronicle] def head(c: Connection,id: UUID,revision: Int,recheckSource: () => Unit,files: Option[PostgresFileWrites.External]): Option[Head] =
    Sql.one(c,"SELECT r.epoch,e.raw_path,r.envelope->>'digest',r.raw_bytes,r.message_count,r.record_count,r.message_bytes,r.fragment_count,r.raw_state,r.message_chain,r.message_time,r.files_binding FROM ch_revisions r LEFT JOIN ch_epochs e ON e.id=r.epoch WHERE r.session_id=? AND r.revision=?",id,revision) { r =>
      PostgresFileRows.requireBinding(PostgresFileRows.decodeBinding(r.getBytes(12)),PostgresFileWrites.binding(files))
      Option(r.getObject(1,classOf[UUID])).map(epoch => Head(epoch,r.getString(2),r.getString(3),r.getLong(4),r.getInt(5),r.getInt(6),r.getLong(7),r.getLong(8),r.getBytes(9),r.getBytes(10),Option(r.getString(11)).map(Instant.parse)))
    }.getOrElse { recheckSource(); throw DomainError("internal","head revision of a live source is missing") }
  /** An epoch revision's envelope: the request without messages and files. */
  private[chronicle] def envelope(snapshot: IngestRequest): String =
    Wire.encode(IngestRequest.codecJson,snapshot.copy(messages=Nil,files=Nil)).mapObject(_.remove("messages").remove("files")).noSpaces
  /** In the switch, after the source row moved to the written revision: leaving the previous head's epoch supersedes it. */
  def switched(c: Connection,written: Written): Unit =
    written.previous.filterNot(written.epoch.contains).foreach(epoch => Sql.exec(c,"UPDATE ch_epochs SET candidates='prune' WHERE id=? AND candidates='current'",epoch))

  /** One file whose raw is empty or ends with a newline. Several files, or a last record without a newline (which
    * SnapshotValidation accepts), have no line-aligned epoch representation and keep the legacy layout. */
  private def epochSafe(snapshot: IngestRequest): Boolean =
    snapshot.files.size==1 && (snapshot.files.head.content.isEmpty || snapshot.files.head.content.endsWith("\n"))
  /** The end (exclusive) of the line of `content` that starts at `from`: after its newline, or the end of the content. */
  private def lineEnd(content: String,from: Int): Int = { val newline=content.indexOf('\n',from); if(newline<0) content.length else newline+1 }
  private[chronicle] def hex(bytes: Array[Byte]): String = bytes.map(b => f"${b & 255}%02x").mkString
  /** Where the head's raw ends in `file` when the request extends the head: the same path, the head's messages are the
    * request's first ones (chain v1), and the head's raw bytes are whole lines of the file with the head's digest. */
  private def prefixEnd(head: Head,file: RawFile,messages: List[Message]): Option[Int] =
    if(file.path!=head.rawPath || messages.size<head.messages || !java.util.Arrays.equals(MessageChain.extend(MessageChain.initial,messages.iterator.take(head.messages)),head.chain)) None
    else {
      val digest=MessageDigest.getInstance("SHA-256")
      var chars=0
      var bytes=0L
      while(bytes<head.rawBytes && chars<file.content.length) {
        val end=lineEnd(file.content,chars)
        val line=file.content.substring(chars,end).getBytes(UTF_8)
        digest.update(line); bytes+=line.length; chars=end
      }
      Option.when(bytes==head.rawBytes && hex(digest.digest())==head.digest)(chars)
    }

  /** Writes the messages, raw lines and record keys past the base (the head in the same epoch, or nothing in a new epoch),
    * their fragments, and the revision row with its counts, raw SHA-256 midstate and message chain. */
  private def epochRevision(c: Connection,id: UUID,next: Int,epoch: UUID,snapshot: IngestRequest,base: Option[(Head,Int)],
      external: Option[(PostgresFileWrites.External,WriterToken)]): (Option[Instant],() => Unit) = {
    val head=base.map(_._1)
    val firstPosition=head.fold(0)(_.messages)
    val delta=snapshot.messages.drop(firstPosition)
    val file=snapshot.files.head
    val from=base.fold(0)(_._2)
    val prefix=LogicalView(id,epoch,0,head.fold(0L)(_.rawBytes))
    val digest=head.fold(ResumableSha256()) { h => external.fold(ResumableSha256.resume(h.rawState)) { (files,_) =>
      files.placement.resumeSha(c,View.Committed(prefix),h.rawState)
    }}
    val appended=append(c,epoch,firstPosition,delta,file.content,from,prefix.committedEnd,head.fold(0)(_.records),digest,external.isEmpty)
    // Self-check of the stored state: the head's midstate continued over the delta reproduces the validated digest.
    Check(hex(digest.digest)==snapshot.digest,"internal","stored raw digest state does not reproduce the request digest")
    val messageTime=(delta.iterator.flatMap(message => ArchiveProjection.parsedTime(message.timestamp))++head.flatMap(_.messageTime)).maxOption
    val key=external.map(_ => UUID.randomUUID())
    val columns="session_id,revision,epoch,envelope,message_count,record_count,raw_bytes,message_bytes,fragment_count,raw_state,message_chain,message_time"
    val values="?,?,?,?::jsonb,?,?,?,?,?,?,?,?"
    val insert=external.fold(s"INSERT INTO ch_revisions($columns) VALUES($values)")(_ =>
      s"INSERT INTO ch_revisions($columns,binding_id,files_binding,files_count) VALUES($values,?,decode(?,'hex'),1)")
    Using.resource(c.prepareStatement(insert)) { s =>
      s.setObject(1,id); s.setInt(2,next); s.setObject(3,epoch); s.setString(4,envelope(snapshot))
      s.setInt(5,snapshot.messages.size); s.setInt(6,head.fold(0)(_.records)+appended.records); s.setLong(7,digest.length)
      s.setLong(8,head.fold(0L)(_.messageBytes)+appended.messageBytes); s.setLong(9,head.fold(0L)(_.fragments)+appended.fragments)
      s.setBytes(10,external.fold(digest.state)(_._1.placement.storedSha(digest))); s.setBytes(11,MessageChain.extend(head.fold(MessageChain.initial)(_.chain),delta))
      messageTime.fold(s.setNull(12,Types.VARCHAR))(time => s.setString(12,time.toString))
      external.foreach { (files,_) => s.setObject(13,key.get); s.setString(14,files.tag) }
      s.executeUpdate()
    }
    ArchiveProjection.persistEpoch(c,id,next,snapshot,snapshot.messages.size,messageTime)
    val finish=external.fold[() => Unit](() => ()) { (files,token) => () => {
      val named=files.whole(c,token,prefix,file.content,from,digest.length-prefix.committedEnd,file.path,Sha256(file.sha256))
      files.placement.installManifest(c,id,key.get,Vector(named))
    }}
    (lastTimestamp(snapshot.metadata,messageTime),finish)
  }
  private[chronicle] def lastTimestamp(metadata: Metadata,messageTime: Option[Instant]): Option[Instant] =
    messageTime.orElse(ArchiveProjection.parsedTime(metadata.endedAt)).orElse(ArchiveProjection.parsedTime(metadata.startedAt))

  /** Writes into `epoch` past its rows: `messages` at positions from `firstPosition`, the lines of `content` from
    * character `from` as raw segments at byte offset `offset` (`digest` continues over their bytes), the SHA-256 keys of
    * their records' `id`/`uuid` strings from record index `firstRecord`, and of each written message the fragments of its
    * text's case fold (ArchiveProjection; PostgreSQL's `lower` under pg_unicode_fast is TextFold.fold in SQL). */
  private[chronicle] def append(c: Connection,epoch: UUID,firstPosition: Int,messages: List[Message],content: String,from: Int,offset: Long,firstRecord: Int,digest: ResumableSha256,keepRaw: Boolean = true): Appended = {
    var messageBytes=0L
    var fragmentCount=0L
    Using.resource(new Batch(c,"INSERT INTO ch_epoch_messages(epoch,position,message_id,value) VALUES(?,?,?,?::jsonb)")) { rows =>
      messages.zipWithIndex.foreach { case (message,index) =>
        val value=Wire.encode(Message.codecJson,message).noSpaces
        messageBytes+=value.getBytes(UTF_8).length
        fragmentCount+=(message.text.getBytes(UTF_8).length+fragmentTextBytes-1)/fragmentTextBytes
        rows.add { s => s.setObject(1,epoch); s.setInt(2,firstPosition+index); s.setString(3,message.id); s.setString(4,value) }
      }
      rows.flush()
    }
    var records=0
    Using.resource(new Batch(c,"INSERT INTO ch_epoch_records(epoch,record_index,record_key) VALUES(?,?,?)")) { keys =>
      def writeRecords(raw: Option[PreparedStatement]): Unit = {
        val keyDigest=MessageDigest.getInstance("SHA-256")
        var segmentOffset=offset
        var start=from
        var end=start
        var size=0L
        def segment(): Unit = if(end>start) {
          raw.foreach { s => s.setObject(1,epoch); s.setLong(2,segmentOffset); s.setString(3,content.substring(start,end)); s.executeUpdate() }
          segmentOffset+=size; start=end; size=0L
        }
        while(end<content.length) {
          val stop=lineEnd(content,end)
          val line=content.substring(end,stop)
          val bytes=line.getBytes(UTF_8)
          if(size>0 && size+bytes.length>segmentBytes) segment()
          digest.update(bytes); size+=bytes.length; end=stop
          // The validation's records, line by line: the count composes across revisions and parts because each one's raw
          // ends with a newline.
          UploadValidation.recordLines(line).foreach { record =>
            val json=io.circe.parser.parse(record).fold(_ => throw DomainError("internal","validated raw record does not parse"),identity)
            val index=firstRecord+records
            UploadValidation.parentKeys(List("id","uuid").flatMap(field => json.hcursor.get[String](field).toOption).distinct).foreach { key =>
              val hashed=keyDigest.digest(key.getBytes(UTF_8))
              keys.add { s => s.setObject(1,epoch); s.setInt(2,index); s.setBytes(3,hashed) }
            }
            records+=1
          }
        }
        segment()
      }
      if(keepRaw) Using.resource(c.prepareStatement("INSERT INTO ch_epoch_raw(epoch,byte_offset,content) VALUES(?,?,?)"))(raw => writeRecords(Some(raw)))
      else writeRecords(None)
      keys.flush()
    }
    // The written messages are read back through the key's range, not by reading the whole epoch (each S1 append and
    // each part of an upload into a large epoch would otherwise read all of it).
    RevisionContent.keyOrdered(c)
    batchFragmentIndexMerges(c)
    Using.resource(new Batch(c,"INSERT INTO ch_epoch_fragments(epoch,position,part,value) VALUES(?,?,?,?)")) { fragments =>
      Using.resource(c.prepareStatement("SELECT position,lower(value->>'text' COLLATE pg_unicode_fast) FROM ch_epoch_messages WHERE epoch=? AND position>=? AND position<? ORDER BY position")) { statement =>
        statement.setObject(1,epoch); statement.setInt(2,firstPosition); statement.setInt(3,firstPosition+messages.size); statement.setFetchSize(messageFetchSize)
        Using.resource(statement.executeQuery()) { rows => while(rows.next()) {
          val position=rows.getInt(1)
          ArchiveProjection.fragments(rows.getString(2)).zipWithIndex.foreach { case (text,part) =>
            fragments.add { s => s.setObject(1,epoch); s.setInt(2,position); s.setInt(3,part); s.setString(4,text) }
          }
        }}
      }
      fragments.flush()
    }
    Appended(messageBytes,fragmentCount,records)
  }
  /** For the rest of the transaction, once the fragment table holds `fragmentIndexMergeMinimumFragments` (by its
    * statistics: no count), an insert that grows the fragment trigram index's pending list past `fragmentIndexMergeBytes`
    * merges it into the tree with as much memory: a merge rewrites every posting page it touches, so fewer, larger merges
    * write less WAL. The index has no `gin_pending_list_limit` of its own, so the setting applies. */
  private def batchFragmentIndexMerges(c: Connection): Unit =
    if(Sql.one(c,"SELECT reltuples>=? FROM pg_class WHERE oid='ch_epoch_fragments'::regclass",fragmentIndexMergeMinimumFragments)(_.getBoolean(1)).contains(true)) {
      val size=s"${fragmentIndexMergeBytes/1024}kB"
      Sql.exec(c,"SELECT set_config('gin_pending_list_limit',?,true),set_config('work_mem',?,true)",size,size)
      ()
    }
  /** Inserts of one statement, executed every `batchSize` rows and by `flush`. */
  private final class Batch(c: Connection,sql: String) extends AutoCloseable {
    private val statement=c.prepareStatement(sql)
    private var pending=0
    def add(bind: PreparedStatement => Unit): Unit = {
      bind(statement); statement.addBatch(); pending+=1
      if(pending==batchSize) flush()
    }
    def flush(): Unit = if(pending>0) { statement.executeBatch(); pending=0 }
    def close(): Unit = statement.close()
  }
}
