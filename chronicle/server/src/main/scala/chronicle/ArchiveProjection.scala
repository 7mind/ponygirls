package chronicle

import chronicle.api.*
import java.sql.Connection
import java.time.Instant
import java.util.UUID
import scala.util.{Try,Using}

/** The archive's lexical projection: what an ingest stores of a revision for literal matching. Of each projected field,
  * a message text or a metadata value (`metadataValues`), the store keeps the `fragments` of its case fold,
  * [[TextFold.fold]]: stored data that the port fixes for every backend (owner decision Q254). A field is folded whole
  * and then cut: a fragment is a slice of the field's fold, which the fold of a slice of the field need not be (a
  * capital sigma is folded by what stands beside it). PostgreSQL folds in SQL (`lexical`, `persistEpoch`,
  * EpochWriter.append), and TextFoldPostgresTest holds the fragments it stores equal to the definition's. */
object ArchiveProjection {
  val fragmentBytes = 4096
  val overlapScalars = 512
  val lexicalVersion = 1
  private val backfillRevisions = 4
  private val messageFetchSize = 32
  private val batchSize = 128

  /** The fragments of a folded field, in its order: each the longest run of whole code points from its start that has
    * at most `fragmentBytes` UTF-8 bytes; the next begins `overlapScalars` code points before the end of the one before
    * it, so that every occurrence of at most that many code points lies whole in one fragment. */
  def fragments(value: String): Iterator[String] = new Iterator[String] {
    private var start = 0
    def hasNext: Boolean = start < value.length
    def next(): String = {
      if(!hasNext) throw new NoSuchElementException("archive fragment")
      var end = start
      var bytes = 0
      while(end < value.length && bytes + utf8Bytes(value.codePointAt(end)) <= fragmentBytes) {
        val point = value.codePointAt(end)
        bytes += utf8Bytes(point)
        end += Character.charCount(point)
      }
      val result = value.substring(start,end)
      if(end == value.length) start = end
      else {
        val next = value.offsetByCodePoints(end,-overlapScalars)
        Check(next > start,"projection","archive fragment did not advance")
        start = next
      }
      result
    }
  }
  private def utf8Bytes(point: Int): Int = if(point <= 0x7f) 1 else if(point <= 0x7ff) 2 else if(point <= 0xffff) 3 else 4
  /** Whether a projected field holds the text operand of an archive expression: the fold of the operand occurs, code
    * point by code point, in one stored fragment of the field. So every occurrence of at most `overlapScalars` code
    * points is found, and a longer one where one fragment holds it whole (a fragment has at most `fragmentBytes` bytes).
    * Nothing in the operand is a wildcard. The port's rule of the archive's lexical membership (ArchiveIndex), which
    * PostgreSQL computes as `fragment LIKE lower(pattern COLLATE pg_unicode_fast)` over the stored fragments. */
  def holds(field: String,operand: String): Boolean = { val sought=TextFold.fold(operand); fragments(TextFold.fold(field)).exists(_.contains(sought)) }
  /** Whether a head holds the operand: one of its projected fields does, a metadata value (`metadataValues`) or a
    * message's text. */
  def holds(metadata: Metadata,source: SourceIdentity,messages: Iterator[Message],operand: String): Boolean =
    metadataValues(metadata,source).exists(holds(_,operand)) || messages.exists(message => holds(message.text,operand))
  def parsedTime(value: Option[String]): Option[Instant] = value.flatMap(s => Try(Instant.parse(s)).toOption)
  def latest(metadata: Metadata,messages: Iterator[Message]): Option[Instant] = {
    val times = messages.flatMap(m => parsedTime(m.timestamp))
    val maximum = times.foldLeft(Option.empty[Instant]) { (previous,next) => Some(previous.fold(next)(old => if(next.isAfter(old)) next else old)) }
    maximum.orElse(parsedTime(metadata.endedAt)).orElse(parsedTime(metadata.startedAt))
  }
  def timestampOrder(time: Instant): String = java.math.BigDecimal.valueOf(time.getEpochSecond).add(java.math.BigDecimal.valueOf(time.getNano.toLong,9)).toPlainString
  def metadataValues(metadata: Metadata,source: SourceIdentity): List[String] =
    List(metadata.title,metadata.producer,source.format.toString,source.producerSessionId) ++ metadata.project ++ metadata.workdir ++ metadata.gitRemote ++ metadata.gitBranch ++ metadata.gitCommit ++ metadata.model ++ metadata.tags

  private final class Writer(c: Connection,id: UUID,revision: Int) extends AutoCloseable {
    private val message = c.prepareStatement("INSERT INTO ch_messages(session_id,revision,position,message_id,value) VALUES(?,?,?,?,?::jsonb)")
    private val fragment = c.prepareStatement("INSERT INTO ch_archive_fragments(session_id,revision,ordinal,value) VALUES(?,?,?,?)")
    private var messageBatch = 0
    private var fragmentBatch = 0
    private var ordinal = 0
    def addFoldedText(value: String): Unit = fragments(value).foreach { text =>
      Sql.bind(fragment,List(id,revision,ordinal,text)); fragment.addBatch(); ordinal += 1; fragmentBatch += 1
      if(fragmentBatch == batchSize) { fragment.executeBatch(); fragmentBatch = 0 }
    }
    def addMessage(value: Message,position: Int): Unit = {
      Sql.bind(message,List(id,revision,position,value.id,Wire.encode(Message.codecJson,value).noSpaces))
      message.addBatch(); messageBatch += 1
      if(messageBatch == batchSize) { message.executeBatch(); messageBatch = 0 }
    }
    def flush(): Unit = {
      if(messageBatch > 0) { message.executeBatch(); messageBatch = 0 }
      if(fragmentBatch > 0) { fragment.executeBatch(); fragmentBatch = 0 }
    }
    def close(): Unit = { message.close(); fragment.close() }
  }
  // lower under pg_unicode_fast is TextFold.fold in SQL, here and in persistEpoch (TextFoldPostgresTest).
  private def lexical(c: Connection,id: UUID,revision: Int,metadata: Metadata,source: SourceIdentity,writer: Writer): Unit =
    folded(c,"SELECT lower(field.value COLLATE pg_unicode_fast) FROM (SELECT jsonb_array_elements_text(?::jsonb) AS value UNION ALL SELECT value->>'text' FROM ch_messages WHERE session_id=? AND revision=?) field",List(metadataJson(metadata,source),id,revision),writer)
  private def metadataJson(metadata: Metadata,source: SourceIdentity): String = io.circe.Json.arr(metadataValues(metadata,source).map(io.circe.Json.fromString)*).noSpaces
  private def folded(c: Connection,sql: String,args: List[Sql.Param],writer: Writer): Unit =
    Using.resource(c.prepareStatement(sql)) { statement =>
      Sql.bind(statement,args); statement.setFetchSize(messageFetchSize)
      Using.resource(statement.executeQuery()) { rows => while(rows.next()) writer.addFoldedText(rows.getString(1)) }
    }
  private def info(c: Connection,id: UUID,revision: Int,metadata: Metadata,source: SourceIdentity,completion: Completion,redacted: Boolean,time: Option[Instant],count: Int): Unit = {
    val timestamp = time.fold("NULL")(_ => "?")
    val args: List[Sql.Param] = List(id,revision,Wire.encode(Metadata.codecJson,metadata).noSpaces,Wire.encode(SourceIdentity.codecJson,source).noSpaces,completion.toString,redacted) ++ time.toList.flatMap(t => List[Sql.Param](t.toString,timestampOrder(t))) ++ List(count)
    Sql.exec(c,s"INSERT INTO ch_revision_info(session_id,revision,metadata,source,completion,redacted,last_timestamp,last_timestamp_order,message_count,lexical_version) VALUES(?,?,?::jsonb,?::jsonb,?,?,$timestamp,${if(time.isDefined) "?::numeric" else "NULL"},?,$lexicalVersion)",args*)
  }
  def persist(c: Connection,id: UUID,revision: Int,request: IngestRequest): Unit = {
    Using.resource(new Writer(c,id,revision)) { writer =>
      request.messages.zipWithIndex.foreach { case (message,position) => writer.addMessage(message,position) }
      writer.flush()
      lexical(c,id,revision,request.metadata,request.source,writer)
      writer.flush()
    }
    info(c,id,revision,request.metadata,request.source,request.completion,request.redacted,latest(request.metadata,request.messages.iterator),request.messages.size)
  }
  /** An epoch revision's projection: its metadata fragments and info row. Its message fragments are the epoch's rows, and
    * `messageTime` is the latest message timestamp (the first choice of `latest`); `request` carries the envelope, the
    * revision has `messageCount` messages. */
  def persistEpoch(c: Connection,id: UUID,revision: Int,request: IngestRequest,messageCount: Int,messageTime: Option[Instant]): Unit = {
    Using.resource(new Writer(c,id,revision)) { writer =>
      folded(c,"SELECT lower(value COLLATE pg_unicode_fast) FROM jsonb_array_elements_text(?::jsonb) field(value)",List(metadataJson(request.metadata,request.source)),writer)
      writer.flush()
    }
    info(c,id,revision,request.metadata,request.source,request.completion,request.redacted,messageTime.orElse(parsedTime(request.metadata.endedAt)).orElse(parsedTime(request.metadata.startedAt)),messageCount)
  }
  /** Rebuilds the projection of legacy revisions whose info row is missing or of another lexical version. Epoch revisions
    * get theirs in their ingest transaction; one without it, or of another version, refuses the start (rebuilding epoch
    * fragments is a separate task when the version changes). */
  def backfill(db: Database): Unit = {
    db.transaction { c =>
      val stale=Sql.one(c,s"SELECT count(*) FROM ch_revisions r LEFT JOIN ch_revision_info i ON i.session_id=r.session_id AND i.revision=r.revision WHERE r.epoch IS NOT NULL AND (i.session_id IS NULL OR i.lexical_version<>$lexicalVersion)")(_.getLong(1)).get
      Check(stale==0,"migration-required",s"$stale epoch revisions lack the archive projection of lexical version $lexicalVersion; rebuild their epoch fragments before starting this release")
    }
    var more = true
    while(more) more = db.transaction { c =>
      Sql.lock(c,"archive-projection-backfill")
      val missing = Sql.rows(c,s"SELECT r.session_id,r.revision,i.session_id IS NOT NULL AS has_info FROM ch_revisions r LEFT JOIN ch_revision_info i ON i.session_id=r.session_id AND i.revision=r.revision WHERE r.epoch IS NULL AND (i.session_id IS NULL OR i.lexical_version<>$lexicalVersion) ORDER BY r.session_id,r.revision LIMIT $backfillRevisions FOR UPDATE OF r")(r => (r.getObject(1,classOf[UUID]),r.getInt(2),r.getBoolean(3)))
      missing.foreach { case (id,revision,hasInfo) =>
        val select=if(hasInfo) "SELECT metadata,source,completion,redacted FROM ch_revision_info WHERE session_id=? AND revision=?" else "SELECT snapshot->'metadata' AS metadata,snapshot->'source' AS source,snapshot->>'completion' AS completion,(snapshot->>'redacted')::boolean AS redacted FROM ch_revisions WHERE session_id=? AND revision=?"
        val (metadata,source,completion,redacted) = Sql.one(c,select,id,revision) { r =>
          (Wire.decode(Metadata.codecJson,Sql.json(r,"metadata")),Wire.decode(SourceIdentity.codecJson,Sql.json(r,"source")),Completion.parse(r.getString("completion")).get,r.getBoolean("redacted"))
        }.get
        var count = 0
        var maximum = Option.empty[Instant]
        Using.resource(new Writer(c,id,revision)) { writer =>
          if(!hasInfo) Using.resource(c.prepareStatement("SELECT item.value FROM ch_revisions r CROSS JOIN LATERAL jsonb_array_elements(r.snapshot->'messages') WITH ORDINALITY item(value,position) WHERE r.session_id=? AND r.revision=? ORDER BY item.position")) { statement =>
            Sql.bind(statement,List(id,revision)); statement.setFetchSize(messageFetchSize)
            Using.resource(statement.executeQuery()) { rows => while(rows.next()) {
              val message = Wire.decode(Message.codecJson,Wire.parse(rows.getString(1)))
              writer.addMessage(message,count); count += 1
              parsedTime(message.timestamp).foreach { time => maximum = Some(maximum.fold(time)(old => if(time.isAfter(old)) time else old)) }
            }}
          }
          writer.flush()
          if(hasInfo) Sql.exec(c,"DELETE FROM ch_archive_fragments WHERE session_id=? AND revision=?",id,revision)
          lexical(c,id,revision,metadata,source,writer)
          writer.flush()
        }
        if(hasInfo) Sql.exec(c,"UPDATE ch_revision_info SET lexical_version=? WHERE session_id=? AND revision=?",lexicalVersion,id,revision)
        else info(c,id,revision,metadata,source,completion,redacted,maximum.orElse(parsedTime(metadata.endedAt)).orElse(parsedTime(metadata.startedAt)),count)
      }
      if(missing.isEmpty) Sql.exec(c,"INSERT INTO ch_schema_migrations VALUES(6) ON CONFLICT DO NOTHING")
      missing.nonEmpty
    }
  }
}
