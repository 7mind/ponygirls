package chronicle.storage.mongodb

import chronicle.{Check, DomainError, ReadBudget, SessionArchive, SessionReads, SnapshotProjection, SnapshotValidation, Wire}
import chronicle.api.{ChunksResult, ContentView, IngestReceipt, IngestRequest, JobInfo, MessageLocation, MessagesResult, SessionInfo, SessionResult, SourceIdentity, StatusResult}
import java.util.UUID
import ponygirls.mongodb.{MongoStore, ReadUnit}
import scala.concurrent.duration.*

/** Content: sources and their revisions (`StorePart.Content`). Of [[SessionArchive]] the ingest and the description
  * of a session; of [[SessionReads]] the description of a session, its messages, the page of a view's chunks, where
  * a message stands and the status page. The other members of the two ports are other concerns': Find and the context
  * of a message ([[FindPorts]]), the claims and the operations of a claimed job ([[JobPorts]]), publications with the
  * passages of a generation ([[PublicationPorts]]). What a claim reads of its revision (`ClaimedMessages`) is this
  * concern's too.
  *
  * The page of a view's chunks is this concern's read over two functions of the publications: the generation that a
  * view names ([[PublicationPorts.forView]]) and the page of a generation's chunks ([[PublicationPorts.chunkPage]]).
  *
  * The documents of the concern and their reads are [[Sources]], [[Revisions]] and [[Content]]; how a revision is
  * cut, [[Cut]]; the units of an ingest, [[Ingest]]; what the reads of a session are made of, [[Reads]]. The rest of
  * the storage names three things of the concern: this trait, [[ContentPorts.collections]] and [[ContentLimits]]. */
private[mongodb] trait ContentPorts extends SessionArchive with SessionReads with StorageUnits {
  def ingest(owner: String, request: IngestRequest): IngestReceipt = ingest(owner, request, request)
  /** `request` stored as its source's next revision, once `judged` passes the rules of a request: the same request,
    * but for a case's ingest of a start that only an earlier release admitted (`ContractStore.ingestLegacy`). A unit
    * that only reads decides the request against the head that is there and reads what the request may extend; the
    * content is cut in the process, outside any unit; then the units that may write ([[Ingest]], [[IngestAttempt]]).
    * A request that is refused or repeated in the first unit cuts nothing and enters no writers' queue. */
  private[mongodb] def ingest(owner: String, request: IngestRequest, judged: IngestRequest): IngestReceipt = {
    SnapshotValidation.validate(judged, deployment)
    val key = Wire.hash(Wire.canonical(Wire.encode(SourceIdentity.codecJson, request.source)))
    val digest = Wire.hash(Wire.canonical(Wire.encode(IngestRequest.codecJson, request)))
    def decide(unit: ReadUnit): Ingested = Ingest.decide(unit, executable, ownerIndexing(unit, owner, None), owner, key, request, digest)
    def admission(unit: ReadUnit): Either[IngestReceipt, (UUID, Option[HeadLayout])] =
      decide(unit) match {
        case Ingested.Replayed(receipt) => Left(receipt)
        // The id of a source that does not exist yet is the one that its unnamed content is kept under, where it has any.
        case Ingested.Admitted(_, None, _) => Right(Ingests.get(unit, owner, key).fold(UUID.randomUUID())(_.source) -> None)
        case Ingested.Admitted(_, Some(source), _) =>
          Right(source.id -> Some(Content.layout(unit, source.id, source.head).getOrElse(throw DomainError("internal", "head revision of a live source is missing"))))
      }
    // If an upload is still Open, pass through the writer queue so an in-flight naming unit decides first.
    val admitted = try reading(admission) catch { case error: DomainError if error.code == "upload-busy" => writing(admission) }
    admitted match {
      case Left(receipt) => receipt
      case Right((source, head)) =>
        val cut = Cut.separated(source, request.expectedRevision + 1, head, SnapshotProjection(request), limits.content)
        files match {
          case MongoFilePlacement.Native => new IngestAttempt(this, decide, owner, key, request, digest, head, cut.native).run()
          case external: MongoFilePlacement.External => new MongoExternalIngest(this, external, decide, owner, key, request, digest, head, cut).run()
        }
    }
  }
  /** The session as its default view shows it. After the frame of a read of a session ([[Reads.viewed]]): the
    * description of the view's revision, by a statement that answers the envelope and nothing else of the document. */
  def session(reader: String, id: UUID): SessionInfo = Reads.answered(this, indexed = true, None) { unit =>
    val (source, selected, _, indexing) = Reads.viewed(unit, ownerIndexing(unit, _, None), reader, id, None, ReadBudget.unrestricted, None)
    Reads.info(source, selected, Content.description(unit, id, selected.revision, None).getOrElse(Reads.noView).request, indexing)
  }
  /** The description of the view and the first page of its chunks. The envelope and the chunks are fetched last: once
    * the reader may read the source and, in an admitted read, once the description, by its stored cost, and the
    * chunks, by theirs, are charged in one charge, of statements that answer nothing of either. */
  def readSession(reader: String, id: UUID, selector: Option[ContentView], budget: ReadBudget): SessionResult = {
    val within = Reads.bound(this, budget)
    Reads.answered(this, indexed = true, within) { unit =>
      val (source, selected, generation, indexing) = Reads.viewed(unit, ownerIndexing(unit, _, within), reader, id, selector, budget, within)
      val (charge, _, chunks) = Reads.chunkPage(unit, generation, 0, ContentPorts.FirstChunks, within)
      if (budget != ReadBudget.Unrestricted) budget.admit(Math.addExact(charge,
        Revisions.description(Content.described(unit, id, selected.revision, within).getOrElse(Reads.noView), source.owner, source.head, Reads.published(source, indexing).map(_.revision))))
      val described = Content.description(unit, id, selected.revision, within).getOrElse(Reads.noView)
      SessionResult(Reads.info(source, selected, described.request, indexing), chunks())
    }
  }
  def messages(reader: String, id: UUID, offset: Int, limit: Int, selector: Option[ContentView], budget: ReadBudget): MessagesResult =
    messages(reader, id, offset, limit, selector, budget, SessionReads.messagePageBytes)
  /** `messages` with `pageBytes` in the place of the port's bound of a page. After the view and the extent of its
    * revision: one statement gives the stored numbers of the positions asked for and fetches nothing of a message's
    * content ([[Content.sizes]]); the page is cut by the costs and charged by them; then the page's messages are
    * fetched, by two statements over ranges of keys ([[Content.values]]). A page from a position past the last
    * charges the count alone and fetches nothing. */
  private[mongodb] def messages(reader: String, id: UUID, offset: Int, limit: Int, selector: Option[ContentView], budget: ReadBudget, pageBytes: Long): MessagesResult = {
    Check.contentPage(offset, limit)
    val within = Reads.bound(this, budget)
    Reads.answered(this, selector.forall(_.generationId.nonEmpty), within) { unit =>
      val (_, selected, _, extent) = Reads.paged(unit, ownerIndexing(unit, _, within), reader, id, selector, budget, within)
      val asked = if (offset >= extent.messages) Vector.empty else Content.sizes(unit, extent, offset, math.min(extent.messages.toLong, offset.toLong + limit).toInt, within)
      // The longest run from the first whose rows cost at most the bound together, and never fewer than one.
      val page = asked.take(math.max(1, asked.iterator.map(_.cost).scanLeft(0L)(Math.addExact).drop(1).count(_ <= pageBytes)))
      budget.admit(Math.addExact(Reads.count("message_count", extent.messages), page.iterator.map(_.cost).foldLeft(0L)(Math.addExact)))
      MessagesResult(Content.values(unit, extent, page, within).toList, extent.messages, offset, selected)
    }
  }
  /** A page of the chunks of the view's generation ([[Reads.chunkPage]]); a view without a generation has none, and
    * its page charges nothing. */
  def pageChunks(reader: String, id: UUID, offset: Int, limit: Int, selector: Option[ContentView], budget: ReadBudget): ChunksResult = {
    Check.contentPage(offset, limit)
    val within = Reads.bound(this, budget)
    Reads.answered(this, selector.forall(_.generationId.nonEmpty), within) { unit =>
      val (_, selected, generation, _) = Reads.paged(unit, ownerIndexing(unit, _, within), reader, id, selector, budget, within)
      val (charge, total, chunks) = Reads.chunkPage(unit, generation, offset, limit, within)
      budget.admit(charge)
      ChunksResult(chunks(), total, offset, selected)
    }
  }
  /** Where a message stands in the view's revision: one statement by the index of the ids, below the revision's
    * count ([[Content.locate]]). An id is matched as it is written. */
  def locateMessage(reader: String, id: UUID, selector: ContentView, messageId: String): MessageLocation = {
    Check.text(messageId, 256)
    Reads.answered(this, selector.generationId.nonEmpty, None) { unit =>
      val (_, selected, _, extent) = Reads.paged(unit, ownerIndexing(unit, _, None), reader, id, Some(selector), ReadBudget.unrestricted, None)
      val found = Content.locate(unit, extent, messageId, None).getOrElse(throw DomainError("not-found", "message not found"))
      MessageLocation(selected, found.position, extent.messages)
    }
  }
  /** The jobs of sources visible to the reader, each as the store keeps it, but a Running job that its owner's indexing no
    * longer admits, which is shown parked ([[StoredJob.shown]]). Count and page use the same live job relation
    * and owner admission, in the unit's snapshot. An admitted read gets the costs of the ordered page by projection
    * ([[JobDocs.View.costs]]), charges them with the count, then fetches the page. */
  def statuses(reader: String, offset: Int, limit: Int, budget: ReadBudget): StatusResult = {
    Check.page(offset, limit)
    val within = Reads.bound(this, budget)
    Reads.answered(this, indexed = true, within) { unit =>
      val readable = Users.readable(unit, reader, within)
      val indexing = readable.iterator.map(owner => owner -> ownerIndexing(unit, owner, within)).toMap
      if (readable.isEmpty) { budget.admit(Reads.count("count", 0)); StatusResult(Nil, 0) } else {
        val jobs = new JobDocs.View(unit, within)
        val owned = ContentRows.bounded(JobDocs.owned(readable), within)
        val total = Math.toIntExact(jobs.count(owned))
        // A page from a position past the last job charges the count alone and fetches nothing.
        val page = Option.when(offset < total)(owned.skipping(offset).limited(limit))
        if (budget != ReadBudget.Unrestricted) budget.admit(page.fold(Vector.empty[Long])(jobs.costs(_, indexing)).foldLeft(Reads.count("count", total))(Math.addExact))
        StatusResult(page.fold(List.empty[JobInfo])(jobs.read(_).map(job => job.shown(indexing(job.owner))).toList), total)
      }
    }
  }
}
private[mongodb] object ContentPorts {
  /** The collections of the concern, which a start makes with their indexes ([[Catalogue]]): the sources, their
    * revisions and the receipts of the requests that became revisions; the content of the revisions, which is the
    * heads and the pieces of the messages and the strides of the raw files; and the ownership of the content that no
    * committed revision holds. */
  val collections: Vector[Collection] = Vector(Sources.collection, Revisions.collection, Receipts.collection, Heads.collection, Pieces.collection, RawStrides.collection, Ingests.collection)
  /** The chunks that the description of a session comes with: the first page of its view's chunks. */
  private val FirstChunks = 100
}

/** The bounds that the units of content, of Find and of the context of a message keep ([[Limits.content]]), given to
  * the storage's constructor so that a suite can make them small.
  *
  * @param pieceBytes the bytes of a message's text that one piece holds, which the message's head records as its
  *                   step. Production: 65 536. A context read probes and cuts inside one piece, and a probe at the
  *                   end of a piece of 64 KiB took 0.35 to 0.9 ms, against 1.2 to 5.5 ms at 1 MiB
  * @param foldBytes the bytes of the fold of a message's text that one piece's slice holds at the most. Production:
  *                  131 072. A fold has at most one and a half bytes for a byte of its text, so with twice the step
  *                  no message has more slices than steps; no reader relies on it
  * @param rawBytes the bytes of a raw file that one stride holds. Production: 1 MiB
  * @param insertBytes the bytes of documents that one statement of inserts holds at the most, and `insertDocuments`
  *                    their number; a larger document is a statement of its own. Production: 8 MiB and 10 000
  * @param unitBytes the bytes of documents that one unit of an ingest writes at the most, beside the bounds of every
  *                  unit ([[UnitBounds]]); a larger document is written alone. Production: 32 MiB. With a cache of
  *                  1 GiB, units of 33, 65 and 131 MiB of content committed in 0.25 to 0.8 s and one of 196 MiB was
  *                  refused by the server. The largest request of the example configuration (8 MiB of body) is
  *                  within it: it writes 30 MiB at the most, its text twice as octets and its fold, which has at
  *                  most one and a half bytes for a byte of the text, with a tenth more for what follows each slice
  * @param admittedStatement after how long a statement of a read under an admitted budget is ended, and every
  *                          statement of Find and of the context of a message whatever their budget. Production:
  *                          5 seconds, the deadline class of `ReadBudget` and the two reads' own deadline
  *                          (`SessionMessageSearchPolicy`, `MessageContextPolicy`) */
final case class ContentLimits(pieceBytes: Int, foldBytes: Int, rawBytes: Int, insertBytes: Long, insertDocuments: Int, unitBytes: Long, admittedStatement: FiniteDuration) {
  require(pieceBytes >= 1 && rawBytes >= 1 && insertBytes >= 1 && insertDocuments >= 1 && unitBytes >= 1, "a bound of content is positive")
  require(foldBytes >= ContentLimits.ScalarBytes, "a slice of a fold holds at least one scalar")
  require(2L * pieceBytes + foldBytes + ContentLimits.Frame <= MongoStore.DocumentBytes && rawBytes + ContentLimits.Frame <= MongoStore.DocumentBytes, "a piece and a stride are one document each")
  require(admittedStatement >= 1.milli && admittedStatement.toMicros % 1000 == 0, "the bound of a statement is whole milliseconds")
  /** The most bytes of a piece's document, which the cut keeps (a piece holds at most `pieceBytes` octets, each of two
    * bytes in a document, and a slice of the fold), and of a stride's: what a clean-up counts of a document that it does
    * not read. */
  def pieceDocument: Long = 2L * pieceBytes + foldBytes + ContentLimits.Frame
  def strideDocument: Long = rawBytes + ContentLimits.Frame
}
object ContentLimits {
  /** The most bytes of one scalar in UTF-8. */
  private val ScalarBytes = 4
  /** What a document of content holds beside its text or its bytes, at the most: the bytes of a fold that follow a
    * slice ([[Cut.FoldLookahead]]), its key and its names. */
  private[mongodb] val Frame = 65536L
  val production: ContentLimits = ContentLimits(pieceBytes = 65536, foldBytes = 131072, rawBytes = 1024 * 1024, insertBytes = 8L * 1024 * 1024, insertDocuments = 10000,
    unitBytes = 32L * 1024 * 1024, admittedStatement = 5.seconds)
}
