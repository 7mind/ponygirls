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
  * Running attempt the choice no longer admits). Admission can reenter the archive, so each read retains immutable rows and checks for a changed indexing epoch when required. */
trait MemorySessionReads extends SessionReads {
  protected def locked[A](work: => A): A
  protected def readingIndexed[A](indexed: Boolean)(work: => A): A
  /** The source if `reader` may read it, else the port's `not-found`. */
  protected def visibleSource(reader: String,id: UUID): MemorySource
  /** What a read of the session charges first: the session's view. `not-found` as [[visibleSource]]. */
  protected def viewCharge(reader: String,id: UUID): Long
  /** The view a read answers of: the given one or the default one, refused as the port refuses a view. */
  protected def selectedView(reader: String,id: UUID,selector: Option[ContentView]): ContentView
  /** Keep immutable row references before calling admission (which can reenter the archive). View refusals
    * still follow admission of the view charge, as on the persistent stores. */
  protected final def chargedView[A](reader: String,id: UUID,selector: Option[ContentView],budget: ReadBudget)(capture: ContentView => A): A = {
    val bytes=viewCharge(reader,id)
    val captured=try Right(capture(selectedView(reader,id,selector))) catch { case refused: DomainError => Left(refused) }
    budget.admit(bytes)
    captured.fold(throw _,identity)
  }
  /** A revision as it was stored. */
  protected def revisionOf(id: UUID,revision: Int): IngestRequest
  /** A generation's chunks in the order of their ordinals. */
  protected def chunksOf(generation: UUID): List[IndexedChunk]
  /** The jobs of the sources `reader` may read. */
  protected def visibleJobs(reader: String): List[JobInfo]

  private def count(name: String,value: Int): Long = JsonUtf8Size(Json.obj(name->Json.fromInt(value)))
  /** A selected row of one stored value. */
  private def valueRow(value: Json): Long = ReadBudget.bytes(Json.obj("value"->value))
  private def text(value: Option[String]): Json = value.fold(Json.Null)(Json.fromString)
  private def number(value: Option[Int]): Json = value.fold(Json.Null)(Json.fromInt)
  /** The page of a view's chunks, their count and what the page charges. */
  private def chunkPage(view: ContentView,all: List[IndexedChunk],offset: Int,limit: Int): (List[Chunk],Int,Long) = view.generationId match {
    case None => (Nil,0,0L)
    case Some(_) =>
      val page=all.drop(offset).take(limit).map(_.chunk)
      (page,all.size,page.map(chunk => valueRow(Wire.encode(Chunk.codecJson,chunk))).sum+count("count",all.size))
  }
  private def chunksIn(view: ContentView): List[IndexedChunk] = view.generationId.fold(List.empty[IndexedChunk])(chunksOf)
  def readSession(reader: String,id: UUID,selector: Option[ContentView],budget: ReadBudget): SessionResult = readingIndexed(true) {
    val (view,source,stored,all)=chargedView(reader,id,selector,budget) { view =>
      (view,visibleSource(reader,id),revisionOf(id,view.revision),chunksIn(view))
    }
    val (chunks,_,chunkBytes)=chunkPage(view,all,0,100)
    budget.admit(ReadBudget.bytes(Json.obj("owner"->Json.fromString(source.owner),"revision"->Json.fromInt(source.revision),"indexed"->number(source.indexed),
      "metadata"->Wire.encode(Metadata.codecJson,stored.metadata),"source"->Wire.encode(SourceIdentity.codecJson,stored.source),
      "completion"->Json.fromString(stored.completion.toString),"redacted"->Json.fromBoolean(stored.redacted)))+chunkBytes)
    SessionResult(SessionInfo(view,id,source.owner,source.revision,source.indexed,stored.metadata,stored.source,stored.completion,stored.redacted),chunks)
  }
  def messages(reader: String,id: UUID,offset: Int,limit: Int,selector: Option[ContentView],budget: ReadBudget): MessagesResult =
    messagesWithin(reader,id,offset,limit,selector,budget,SessionReads.messagePageBytes)
  /** `messages` with `pageBytes` in the place of the port's bound of a page. */
  def messagesWithin(reader: String,id: UUID,offset: Int,limit: Int,selector: Option[ContentView],budget: ReadBudget,pageBytes: Long): MessagesResult = readingIndexed(selector.forall(_.generationId.nonEmpty)) {
    Check.contentPage(offset,limit)
    val (view,all)=chargedView(reader,id,selector,budget)(view => (view,revisionOf(id,view.revision).messages))
    val rows=all.drop(offset).take(limit).map(message => message -> valueRow(Wire.encode(Message.codecJson,message)))
    val page=rows.take(math.max(1,rows.iterator.map(_._2).scanLeft(0L)(_+_).drop(1).count(_<=pageBytes)))
    budget.admit(count("message_count",all.size)+page.map(_._2).sum)
    MessagesResult(page.map(_._1),all.size,offset,view)
  }
  def pageChunks(reader: String,id: UUID,offset: Int,limit: Int,selector: Option[ContentView],budget: ReadBudget): ChunksResult = readingIndexed(selector.forall(_.generationId.nonEmpty)) {
    Check.contentPage(offset,limit)
    val (view,all)=chargedView(reader,id,selector,budget)(view => (view,chunksIn(view)))
    val (chunks,total,bytes)=chunkPage(view,all,offset,limit)
    budget.admit(bytes)
    ChunksResult(chunks,total,offset,view)
  }
  def locateMessage(reader: String,id: UUID,selector: ContentView,messageId: String): MessageLocation = locked {
    Check.text(messageId,256)
    val view=selectedView(reader,id,Some(selector)); val all=revisionOf(id,view.revision).messages
    val position=all.indexWhere(_.id==messageId)
    Check(position>=0,"not-found","message not found")
    MessageLocation(view,position,all.size)
  }
  def statuses(reader: String,offset: Int,limit: Int,budget: ReadBudget): StatusResult = readingIndexed(true) {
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
