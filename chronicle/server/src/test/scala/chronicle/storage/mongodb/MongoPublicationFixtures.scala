package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.{Chunk, ContentView, PassageInfo, PassageSourceSpan, SourceIdentity, Span}
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import scala.collection.mutable

/** What a publication of a revision holds, as a case writes it down: `pieces` pieces, `perPassage` of them to a
  * passage and `perWindow` to a window, and for each passage the label of its final summary and tags. A passage has
  * [[Outline.Spans]] spans: all but the last are final when it opens, the last when it closes, which is in the
  * window of the next passage's first piece or at the finishing step. A piece carries its passage's final summary
  * and tags (the default metadata horizon) and, with `own`, that many tags of its own beside them, which name its
  * passage's label; a piece at an ordinal of `marked` carries one tag more, as a piece does whose metadata another
  * window reaches than its neighbours'. Everything that a reader is shown of the generation follows from these, up
  * to the ids of the pieces, which name the runs that wrote them. */
private[mongodb] final case class Outline(session: UUID, pieces: Int, perPassage: Int, perWindow: Int, labels: Vector[String], windows: Int, own: Int = 0, marked: Set[Int] = Set.empty) {
  val passages: Int = Outline.count(pieces, perPassage)
  require(labels.size == passages, s"$passages passages have ${labels.size} labels")
  require(windows >= math.max(1, Outline.count(pieces, perWindow)), "a revision has a window for its pieces, and at least one")
  def firstPiece(passage: Int): Int = passage * perPassage
  def pieceCount(passage: Int): Int = math.min(pieces, firstPiece(passage + 1)) - firstPiece(passage)
  def openedAt(passage: Int): Int = firstPiece(passage) / perWindow
  /** The step that closes the passage. */
  def closedAt(passage: Int): Int = if (passage + 1 < passages) openedAt(passage + 1) else windows
  def id(passage: Int): UUID = UUID.nameUUIDFromBytes(s"$session passage $passage".getBytes(UTF_8))
  def summary(passage: Int): String = s"${labels(passage)} passage $passage"
  def tags(passage: Int): List[String] = List(labels(passage), s"p$passage", "every")
  def finalOf(passage: Int): ProblemRows.Final = ProblemRows.Final(summary(passage), tags(passage))
  /** The tags that the piece at `ordinal` carries: its passage's and its own. */
  def pieceTags(ordinal: Int): List[String] = tags(ordinal / perPassage) ++ (0 until own).map(index => s"${labels(ordinal / perPassage)}-$ordinal-$index") ++ Option.when(marked(ordinal))("marked")
  /** The summary and the tags that the piece at `ordinal` carries. */
  def carriedBy(ordinal: Int): ProblemRows.Final = ProblemRows.Final(summary(ordinal / perPassage), pieceTags(ordinal))
  /** The passage as it stands once it holds `held` pieces. */
  private def passage(ordinal: Int, held: Int): ProblemPassages.Passage = ProblemPassages.Passage(id(ordinal), ordinal, s"initial $ordinal", summary(ordinal), tags(ordinal),
    ProblemPassages.SourcePoint(s"m${firstPiece(ordinal)}", firstPiece(ordinal), 0), ProblemPassages.SourcePoint(s"m${firstPiece(ordinal) + held - 1}", firstPiece(ordinal) + held - 1, 8), 8L * held,
    Outline.Spans.toLong, held.toLong)
  def passage(ordinal: Int): ProblemPassages.Passage = passage(ordinal, pieceCount(ordinal))
  /** A span of a passage: the last one tells the passage's extent, so it differs once the passage grows. */
  def span(passage: Int, ordinal: Int): ProblemPassages.SpanUpdate = ProblemPassages.SpanUpdate(id(passage), ordinal.toLong,
    if (ordinal < Outline.Spans - 1) ProblemPassages.SourceSpan(s"m${firstPiece(passage)}", firstPiece(passage), 10 * ordinal, 10 * ordinal + 5)
    else ProblemPassages.SourceSpan(s"m${firstPiece(passage)}", firstPiece(passage), 100, 100 + pieceCount(passage)))
  def text(piece: Int): String = s"piece $piece of the session"
  def piece(run: UUID, ordinal: Int, dimensions: Int): ProblemRows.Piece = {
    val passage = ordinal / perPassage
    val length = text(ordinal).getBytes(UTF_8).length
    ProblemRows.Piece(passage, ordinal, Chunk(ProblemPassages.pieceId(run, ordinal.toLong), session, text(ordinal), summary(passage), pieceTags(ordinal), List(Span(s"m$ordinal", 0, length)), 0.0),
      ProblemRows.Embedded.Accepted((0 until dimensions).map(component => if (component == 0) 1.0 else (ordinal + component) / 1024.0).toList), ProblemPassages.SourceSpan(s"m$ordinal", ordinal, 0, length))
  }
  /** The first piece of the last window, and the passage that is open before that window. */
  val tail: Int = math.min(pieces, (windows - 1) * perWindow)
  val open: Option[Int] = Option.when(tail > 0)((tail - 1) / perPassage)
  /** Where the next version of the lineage continues: before the last window, as the run `run` continues it. */
  def cut(run: UUID, horizon: Int): ProblemRows.Cut = {
    def point(value: ProblemPassages.SourcePoint): Json = Json.obj("messageId" -> Json.fromString(value.messageId), "messagePosition" -> Json.fromInt(value.messagePosition), "byteOffset" -> Json.fromInt(value.byteOffset))
    def span(value: ProblemPassages.SourceSpan): Json = Json.obj("messageId" -> Json.fromString(value.messageId), "messagePosition" -> Json.fromInt(value.messagePosition), "start" -> Json.fromInt(value.start),
      "end" -> Json.fromInt(value.end))
    val state = Json.obj("nextSource" -> Json.obj("messagePosition" -> Json.fromInt(0), "utf16Offset" -> Json.fromInt(0), "byteOffset" -> Json.fromInt(0)),
      "nextPassageOrdinal" -> Json.fromInt(open.fold(0)(_ + 1)), "nextPieceOrdinal" -> Json.fromLong(tail.toLong), "open" -> open.fold(Json.Null) { ordinal =>
        val held = passage(ordinal, tail - firstPiece(ordinal))
        val last = this.span(ordinal, Outline.Spans - 1).span
        Json.obj("passage" -> Json.obj("id" -> Json.fromString(held.id.toString), "ordinal" -> Json.fromInt(held.ordinal), "initialSummary" -> Json.fromString(held.initialSummary),
          "summary" -> Json.fromString(held.summary), "tags" -> Json.arr(held.tags.map(Json.fromString)*), "start" -> point(held.start), "end" -> point(held.end),
          "sourceBytes" -> Json.fromLong(held.sourceBytes), "spanCount" -> Json.fromLong(held.spanCount), "pieceCount" -> Json.fromLong(held.pieceCount)),
          "lastSpan" -> span(last), "sourceTail" -> Json.arr(Json.obj("span" -> span(last), "role" -> Json.fromString("user"), "text" -> Json.fromString("tail"))))
      })
    val window = windows - 1
    val from = math.max(math.max(0L, window.toLong - horizon), open.fold(window)(openedAt).toLong).toInt
    ProblemRows.Cut(window, horizon, ProblemPassages.restore(state, session, run), 0L, ProblemRows.Validation.Snapshot(None, 0, 0, 0L, None, Vector.empty, Vector.empty),
      (from to window).map(of => math.min(pieces, of * perWindow).toLong).toVector)
  }
  /** The outline of a publication that continues this one as the next version of its lineage, of a revision of
    * `pieces` pieces: the passages before the one open at this outline's cut stay as they are; that passage keeps
    * its label unless `relabel`; every later passage has `label`. */
  def continued(pieces: Int, label: String, relabel: Boolean): Outline = {
    require(pieces >= tail, "a version holds at least the pieces before its parent's cut")
    val kept = math.min(open.fold(0)(passage => if (relabel) passage else passage + 1), Outline.count(pieces, perPassage))
    copy(pieces = pieces, labels = labels.take(kept) ++ Vector.fill(Outline.count(pieces, perPassage) - kept)(label), windows = math.max(windows, Outline.count(pieces, perWindow)))
  }
  /** What a reader is shown of the generation. */
  def content: Outline.Content = Outline.Content((0 until passages).map(ordinal => PassageStorage.info(passage(ordinal))).toList,
    (0 until passages).map(ordinal => (0 until Outline.Spans).map { index => val of = span(ordinal, index).span; PassageSourceSpan(of.messageId, of.messagePosition, of.start, of.end) }.toList).toList,
    (0 until pieces).map(ordinal => (text(ordinal), summary(ordinal / perPassage), pieceTags(ordinal))).toList)
  /** How many pieces of the generation carry each tag. */
  def tagCounts: Map[String, Long] = content.chunks.flatMap(_._3.distinct).groupMapReduce(identity)(_ => 1L)(_ + _)
}
private[mongodb] object Outline {
  /** The spans of a passage. */
  val Spans = 3
  private def count(pieces: Int, per: Int): Int = (pieces + per - 1) / per
  /** A revision has at least one window: one without a piece is a window of context alone. */
  def root(session: UUID, pieces: Int, perPassage: Int, perWindow: Int, label: String): Outline =
    Outline(session, pieces, perPassage, perWindow, Vector.fill(count(pieces, perPassage))(label), math.max(1, count(pieces, perWindow)))
  /** What a reader is shown of a generation: its passages, each passage's spans, and of each chunk its text, its
    * summary and its tags. */
  final case class Content(passages: List[PassageInfo], spans: List[List[PassageSourceSpan]], chunks: List[(String, String, List[String])])
}

/** The rows of a publication that an [[Outline]] describes, as the run `run` produces them: step by step, a step a
  * window and the finishing step after the last; of a later version of a lineage (`parent`, whose outline is
  * `before`) the steps from the parent's last window on, the passages from the one open at the parent's cut on, the
  * parent's pieces of that passage whose summary and tags changed, window by window, and the pieces from the cut
  * on. It records what it was asked, and holds what it reads back of the store to what the outlines say. */
private[mongodb] final class OutlinedRows(outline: Outline, run: UUID, dimensions: Int, horizon: Int, val parent: Option[PublicationParent], before: Option[Outline]) extends ProblemRows {
  require(parent.nonEmpty == before.nonEmpty, "a version's rows are made of its parent and the parent's outline")
  val asked = mutable.ListBuffer.empty[String]
  /** What the rows read of the parent: the ordinals whose summary and tags they asked for, and the ranges of pieces
    * that they wrote again. */
  val carried = mutable.ListBuffer.empty[Long]
  val rewritten = mutable.ListBuffer.empty[(Long, Long)]
  /** Runs before each step's pieces are handed over: a case's place between two parts. */
  @volatile var beforePieces: Int => Unit = _ => ()
  /** Runs before each read of the pieces of the parent that the rows write again, outside any unit. */
  @volatile var beforeMembers: () => Unit = () => ()
  private val first = parent.fold(0)(_.cut.window)
  private val tail = parent.fold(0)(of => Math.toIntExact(of.cut.state.nextPieceOrdinal))
  private val continued = parent.flatMap(_.cut.state.open.map(_.passage.ordinal))
  private val seen = parent.fold(0)(of => of.cut.state.open.fold(of.cut.state.nextPassageOrdinal)(_.passage.ordinal))
  val counts: ProblemRows.Counts = ProblemRows.Counts(outline.windows + 1, outline.passages, outline.pieces)
  private def firstSeen(passage: Int): Int = if (continued.contains(passage)) first else outline.openedAt(passage)
  private def step(index: Int): ProblemRows.Passages = {
    val own = seen until outline.passages
    ProblemRows.Passages(own.filter(passage => firstSeen(passage) == index && outline.closedAt(passage) > index).map(outline.passage).toVector,
      own.filter(outline.closedAt(_) == index).map(outline.passage).toVector,
      own.flatMap { passage =>
        (if (firstSeen(passage) == index && !continued.contains(passage)) (0 until Outline.Spans - 1).map(outline.span(passage, _)) else Nil) ++
          Option.when(outline.closedAt(passage) == index)(outline.span(passage, Outline.Spans - 1))
      }.toVector, Vector.empty)
  }
  def passages(from: Int)(write: (Int, ProblemRows.Passages) => Unit): ProblemRows.Replayed = {
    asked += s"passages from $from"
    (first to outline.windows).filter(_ >= from).foreach(index => write(index, step(index)))
    ProblemRows.Replayed(counts, Some(outline.cut(run, horizon)))
  }
  def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit = {
    asked += s"pieces from $from"
    for (of <- parent; open <- of.cut.state.open; old <- before) {
      val passage = open.passage.ordinal
      val windows = of.cut.firstPieces.zip(of.cut.firstPieces.drop(1)).zipWithIndex.map { case ((lo, hi), index) => (of.cut.firstWindow + index, math.max(lo, tail - open.passage.pieceCount), hi) }
        .filter((window, lo, hi) => window >= from && lo < hi)
      val found = stored.carried(windows.map(_._2))
      carried ++= windows.map(_._2)
      windows.zip(found).foreach { case ((window, lo, hi), held) =>
        if (held != old.carriedBy(Math.toIntExact(lo))) throw new AssertionError(s"the parent's piece $lo carries $held, not ${old.carriedBy(Math.toIntExact(lo))}")
        if (held != outline.carriedBy(Math.toIntExact(lo))) {
          beforeMembers()
          val members = stored.members(lo, hi)
          if (members.map(_.ordinal.toLong) != (lo until hi).toVector || members.exists(_.passageOrdinal != passage)) throw new AssertionError(s"the parent's pieces $lo to $hi are not its members: ${members.map(_.ordinal)}")
          rewritten += ((lo, hi))
          beforePieces(window)
          write(window, members.map(member => member.copy(chunk = member.chunk.copy(id = ProblemPassages.pieceId(run, member.ordinal.toLong), summary = outline.summary(passage), tags = outline.pieceTags(member.ordinal)))))
        }
      }
    }
    (first until outline.windows).filter(_ >= from).foreach { index =>
      val pieces = (math.max(tail, index * outline.perWindow) until math.min(outline.pieces, (index + 1) * outline.perWindow)).map { ordinal =>
        val passage = ordinal / outline.perPassage
        val staged = stored.passage(passage)
        if (staged != outline.finalOf(passage)) throw new AssertionError(s"the staged passage $passage reads $staged, not ${outline.finalOf(passage)}")
        outline.piece(run, ordinal, dimensions)
      }.toVector
      beforePieces(index)
      write(index, pieces)
    }
  }
}

/** What the suites of publications on the MongoDB storage share: sources of real ingests whose jobs are claimed by
  * the real claim, publications of [[OutlinedRows]], and what a reader is shown of a view through every page. */
private[mongodb] trait MongoPublicationFixtures extends MongoJobFixtures { self: munit.FunSuite =>
  protected val dimensions: Int = config.embedding.dimensions
  protected val horizon: Int = config.indexing.metadataHorizonWindows
  /** The pages by which a view is read: small, so that a page crosses the runs of a version. */
  private val page = 7
  protected def claimed(storage: MongoStorage, owner: String = "a", lease: Int = 300): Claim = storage.claim(profiles, ClaimScope.Owner(owner), lease).getOrElse(fail(s"no job of $owner to claim"))
  /** A source as its ingests leave it: its identity, its session and its head revision. */
  protected final case class Ingested(identity: SourceIdentity, session: UUID, revision: Int)
  /** A new source of `owner` with one revision of `messages` messages, by a real ingest. */
  protected def source(storage: MongoStorage, owner: String = "a", messages: Int = 3): Ingested = {
    val request = PublicationFixtures.request(PublicationFixtures.dense(messages))
    val receipt = storage.ingest(owner, request)
    Ingested(request.source, receipt.sessionId, receipt.revision)
  }
  /** The next revision of the source, which appends to its head: `messages` messages in all. */
  protected def appended(storage: MongoStorage, of: Ingested, messages: Int, owner: String = "a"): Ingested =
    of.copy(revision = storage.ingest(owner, PublicationFixtures.request(PublicationFixtures.dense(messages), Some(of.identity), of.revision)).revision)
  /** The next revision of the source, which replaces its head's content. */
  protected def replaced(storage: MongoStorage, of: Ingested, owner: String = "a"): Ingested =
    of.copy(revision = storage.ingest(owner, PublicationFixtures.request(PublicationFixtures.passages(2), Some(of.identity), of.revision)).revision)
  /** The rows of a root of `outline` for the claim's run. */
  protected def rootRows(claim: Claim, outline: Outline): OutlinedRows = new OutlinedRows(outline, claim.runId, dimensions, horizon, None, None)
  /** The rows of the next version of the claim's parent, whose outline is `before`. */
  protected def versionRows(storage: MongoStorage, claim: Claim, outline: Outline, before: Outline): OutlinedRows =
    new OutlinedRows(outline, claim.runId, dimensions, horizon, Some(storage.publicationParent(claim).getOrElse(fail("the claim's publication has no parent"))), Some(before))
  protected def publishedOf(storage: MongoStorage, source: UUID): Option[PublishedGeneration] = storage.reading(Sources.get(_, source)).flatMap(_.published)
  protected def viewOf(storage: MongoStorage, source: UUID): ContentView = publishedOf(storage, source).map(of => ContentView(of.revision, Some(of.generation))).getOrElse(fail(s"nothing of $source is published"))
  protected def stagedOf(storage: MongoStorage, claim: Claim): Option[StoredStaging] = storage.reading(StagedDocs.get(_, claim.jobId, claim.runId))
  /** How many pieces of the latest version of `lineage` carry each tag, as the store counts them. */
  protected def tagCounts(storage: MongoStorage, lineage: UUID): Map[String, Long] = storage.reading(TagCounts.counts.under(_, lineage, 100000)).toMap
  private def paged[A](read: Int => (List[A], Long)): List[A] = {
    val (first, total) = read(0)
    first ++ Iterator.iterate(page)(_ + page).takeWhile(_ < total).flatMap(offset => read(offset)._1)
  }
  /** What `reader` is shown of the view of `source`, through every page: its passages and each passage's spans by
    * the ports, its chunks by the page of a generation's chunks. */
  protected def read(storage: MongoStorage, source: UUID, view: ContentView, reader: String = "a"): Outline.Content = {
    val passages = paged { offset => val result = storage.passages(reader, source, offset, page, Some(view)); assertEquals((result.view, result.offset), (view, offset)); (result.passages, result.total) }
    val spans = passages.map(passage => paged { offset => val result = storage.passageSpans(reader, source, passage.id, offset, page, Some(view)); (result.spans, result.total) })
    val chunks = paged { offset =>
      storage.reading { unit =>
        val (_, total, fetch) = PublicationPorts.chunkPage(unit, PublicationPorts.forView(unit, source, view.generationId.getOrElse(fail("a view without a generation has no chunks")), view.revision, None), offset, page, None)
        (fetch(), total.toLong)
      }
    }
    Outline.Content(passages, spans, chunks.map(chunk => (chunk.text, chunk.summary, chunk.tags)))
  }
  protected def code(body: => Any): String = intercept[DomainError](body).code
  /** The hooks of the contract suites for publications over `of`. */
  protected def publications(of: MongoStorage): MongoPublicationHooks = new MongoPublicationHooks { protected def storage: MongoStorage = of }
  /** The job as `change` makes it of the job as the store holds it: a case's arrangement of what no operation of a
    * port arranges on this store yet (a lease's end without the wait, a run that a rebuild replaced). */
  protected def planted(storage: MongoStorage, job: UUID)(change: StoredJob => StoredJob): Unit = storage.writing(unit => JobDocs.put(unit, change(JobDocs.get(unit, job).getOrElse(fail(s"no job $job")))))
  /** The lease of the job, ended a minute ago by the store's clock. */
  protected def lapse(storage: MongoStorage, job: UUID): Unit = { val past = now(storage).minusSeconds(60); planted(storage, job)(_.copy(until = Some(past))) }
  /** The revision that Activity shows as the indexed one of the session of the job `job`, to the session's owner. */
  protected def indexedRevision(storage: MongoStorage, job: UUID, owner: String = "a"): Option[Int] = {
    val index = storage.activity(ActivityClaimOrderView.of(config), java.time.Clock.systemUTC())
    val listed = index.jobs(owner, chronicle.api.ActivityJobsQuery(None, chronicle.api.ActivityJobScope.All, "", chronicle.api.ActivityJobSort.JobId, chronicle.api.SortDirection.Asc, None, 100)).jobs
    listed.find(_.job.id == job).getOrElse(fail(s"Activity lists no job $job")).session.indexedRevision
  }
}
