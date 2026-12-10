package chronicle.storage.memory

import chronicle.*

import chronicle.api.*
import io.circe.Json
import java.util.UUID

/** A source as the session reads of the in-memory archive take it: its owner, its head revision and the revision of
  * its published generation. */
final case class MemorySource(owner: String,revision: Int,indexed: Option[Int])

/** The reads [[SessionReads]] adds to the three narrower read traits, as the in-memory archive answers them. The
  * archive gives its state through the members below, each called under the archive's lock, and refuses there what
  * the port refuses of an id and of a view; what is charged here is what the port states for each read, a row by
  * ReadBudget.bytes and a derived value by JsonUtf8Size. The archive answers of an owner's indexing choice as the port
  * states it (the default view, a view with a generation, the revision of the published generation, a job whose
  * Running attempt the choice no longer admits). It runs one operation at a time, so no choice changes while a read
  * runs: no read of it fails `unavailable` for a changed one. */
trait MemorySessionReads extends SessionReads {
  /** The source if `reader` may read it, else the port's `not-found`. */
  protected def visibleSource(reader: String,id: UUID): MemorySource
  /** What a read of the session charges first: the session's view. `not-found` as [[visibleSource]]. */
  protected def viewCharge(reader: String,id: UUID): Long
  /** The view a read answers of: the given one or the default one, refused as the port refuses a view. */
  protected def selectedView(reader: String,id: UUID,selector: Option[ContentView]): ContentView
  /** A revision as it was stored. */
  protected def revisionOf(id: UUID,revision: Int): IngestRequest
  /** A generation's chunks in the order of their ordinals. */
  protected def chunksOf(generation: UUID): List[Chunk]
  /** The jobs of the sources `reader` may read. */
  protected def visibleJobs(reader: String): List[JobInfo]

  private def count(name: String,value: Int): Long = JsonUtf8Size(Json.obj(name->Json.fromInt(value)))
  /** A selected row of one stored value. */
  private def valueRow(value: Json): Long = ReadBudget.bytes(Json.obj("value"->value))
  private def text(value: Option[String]): Json = value.fold(Json.Null)(Json.fromString)
  private def number(value: Option[Int]): Json = value.fold(Json.Null)(Json.fromInt)
  /** The page of a view's chunks, their count and what the page charges. */
  private def chunkPage(view: ContentView,offset: Int,limit: Int): (List[Chunk],Int,Long) = view.generationId match {
    case None => (Nil,0,0L)
    case Some(generation) =>
      val all=chunksOf(generation); val page=all.drop(offset).take(limit)
      (page,all.size,page.map(chunk => valueRow(Wire.encode(Chunk.codecJson,chunk))).sum+count("count",all.size))
  }
  def readSession(reader: String,id: UUID,selector: Option[ContentView],budget: ReadBudget): SessionResult = synchronized {
    budget.admit(viewCharge(reader,id)); val view=selectedView(reader,id,selector)
    val source=visibleSource(reader,id); val stored=revisionOf(id,view.revision)
    val (chunks,_,chunkBytes)=chunkPage(view,0,100)
    budget.admit(ReadBudget.bytes(Json.obj("owner"->Json.fromString(source.owner),"revision"->Json.fromInt(source.revision),"indexed"->number(source.indexed),
      "metadata"->Wire.encode(Metadata.codecJson,stored.metadata),"source"->Wire.encode(SourceIdentity.codecJson,stored.source),
      "completion"->Json.fromString(stored.completion.toString),"redacted"->Json.fromBoolean(stored.redacted)))+chunkBytes)
    SessionResult(SessionInfo(view,id,source.owner,source.revision,source.indexed,stored.metadata,stored.source,stored.completion,stored.redacted),chunks)
  }
  def messages(reader: String,id: UUID,offset: Int,limit: Int,selector: Option[ContentView],budget: ReadBudget): MessagesResult =
    messagesWithin(reader,id,offset,limit,selector,budget,SessionReads.messagePageBytes)
  /** `messages` with `pageBytes` in the place of the port's bound of a page. */
  def messagesWithin(reader: String,id: UUID,offset: Int,limit: Int,selector: Option[ContentView],budget: ReadBudget,pageBytes: Long): MessagesResult = synchronized {
    Check.contentPage(offset,limit)
    budget.admit(viewCharge(reader,id)); val view=selectedView(reader,id,selector)
    val all=revisionOf(id,view.revision).messages
    val rows=all.drop(offset).take(limit).map(message => message -> valueRow(Wire.encode(Message.codecJson,message)))
    val page=rows.take(math.max(1,rows.iterator.map(_._2).scanLeft(0L)(_+_).drop(1).count(_<=pageBytes)))
    budget.admit(count("message_count",all.size)+page.map(_._2).sum)
    MessagesResult(page.map(_._1),all.size,offset,view)
  }
  def pageChunks(reader: String,id: UUID,offset: Int,limit: Int,selector: Option[ContentView],budget: ReadBudget): ChunksResult = synchronized {
    Check.contentPage(offset,limit)
    budget.admit(viewCharge(reader,id)); val view=selectedView(reader,id,selector)
    val (chunks,total,bytes)=chunkPage(view,offset,limit)
    budget.admit(bytes)
    ChunksResult(chunks,total,offset,view)
  }
  def locateMessage(reader: String,id: UUID,selector: ContentView,messageId: String): MessageLocation = synchronized {
    Check.text(messageId,256)
    val view=selectedView(reader,id,Some(selector)); val all=revisionOf(id,view.revision).messages
    val position=all.indexWhere(_.id==messageId)
    Check(position>=0,"not-found","message not found")
    MessageLocation(view,position,all.size)
  }
  def statuses(reader: String,offset: Int,limit: Int,budget: ReadBudget): StatusResult = synchronized {
    Check.page(offset,limit)
    // The order of the ids' texts is the order of their bytes.
    val all=visibleJobs(reader).sortBy(_.id.toString); val page=all.drop(offset).take(limit)
    budget.admit(count("count",all.size)+page.map { job =>
      ReadBudget.bytes(Json.obj("id"->Json.fromString(job.id.toString),"session_id"->Json.fromString(job.sessionId.toString),"revision"->Json.fromInt(job.revision),
        "state"->Json.fromString(job.state.toString),"attempts"->Json.fromInt(job.attempts),"error"->text(job.error),"failure_stage"->text(job.failureStage.map(_.toString)),
        "completed_windows"->Json.fromInt(job.completedWindows),"total_windows"->number(job.totalWindows)))
    }.sum)
    StatusResult(page,all.size)
  }
}
