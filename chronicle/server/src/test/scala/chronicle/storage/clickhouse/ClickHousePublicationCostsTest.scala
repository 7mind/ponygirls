package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import ponygirls.clickhouse.{RecordingWire, WriteView}
import scala.collection.mutable
import scala.concurrent.duration.*

/** Rows of a publication that no model and no accepted work stand behind: `passages` passages of `each` pieces, a
  * step a passage and the finishing step, each piece with a vector of `dimensions` dimensions and a text of `text`
  * characters. The storage validates no publication (the worker's replay does), so these rows are published and read
  * as any other: what a publication of a given size costs is measured without a worker's reads beside it. */
private[clickhouse] final class SyntheticRows(claim: Claim, passages: Int, each: Int, dimensions: Int, text: Int = 200) extends ProblemRows {
  val parent: Option[PublicationParent] = None
  private def id(kind: Int, ordinal: Int): UUID = new UUID(claim.runId.getMostSignificantBits ^ kind, ordinal.toLong)
  private def span(passage: Int): ProblemPassages.SourceSpan = ProblemPassages.SourceSpan(s"m$passage", passage, 0, each * text)
  private def passage(ordinal: Int): ProblemPassages.Passage = ProblemPassages.Passage(id(1, ordinal), ordinal, "synthetic summary", "synthetic summary", List("synthetic", s"tag-${ordinal % 7}"),
    ProblemPassages.SourcePoint(s"m$ordinal", ordinal, 0), ProblemPassages.SourcePoint(s"m$ordinal", ordinal, each * text), each.toLong * text, 1L, each.toLong)
  def passages(from: Int)(write: (Int, ProblemRows.Passages) => Unit): ProblemRows.Replayed = {
    (from until passages).foreach { step =>
      write(step, ProblemRows.Passages(Vector.empty, Vector(passage(step)), Vector(ProblemPassages.SpanUpdate(id(1, step), 0L, span(step))), Vector(step.toLong -> ProblemPassages.SourceSpan(s"c$step", step, 0, 1))))
    }
    if (from <= passages) write(passages, ProblemRows.Passages(Vector.empty, Vector.empty, Vector.empty, Vector.empty))
    ProblemRows.Replayed(ProblemRows.Counts(passages + 1, passages, passages * each), None)
  }
  def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit = (from until passages).foreach { step =>
    write(step, Vector.tabulate(each) { index =>
      val ordinal = step * each + index
      ProblemRows.Piece(step, ordinal, Chunk(id(2, ordinal), claim.sessionId, f"piece $ordinal%08d " + "x" * (text - 15), "synthetic summary", List("synthetic", s"tag-${step % 7}"),
        List(Span(s"m$step", index * text, (index + 1) * text)), 0.0), ProblemRows.Embedded.Accepted(Vector.tabulate(dimensions)(dimension => ((ordinal * 31 + dimension) % 997) / 997.0)), span(step))
    })
  }
}
/** A seam that records, for each unit of an operation of a claimed job and of the maintenance, the statements it
  * sent through the recorded wire, from its opening read to the end of its block's read-back, and how long it took. */
private[clickhouse] final class RecordedUnits(wire: RecordingWire) extends UnitSeam {
  private val from = new java.util.concurrent.ConcurrentHashMap[String, (Int, Long)]
  val units = new java.util.concurrent.ConcurrentLinkedQueue[(String, List[String], Long)]
  def unit[A](name: String, work: WriteView => A): WriteView => A = { from.put(name, (wire.requests.size, System.nanoTime())); work }
  def left(name: String): Unit = { val (statements, started) = from.get(name); units.add((name, wire.requests.drop(statements).map(ClickHouseFixture.named), (System.nanoTime() - started) / 1000000L)); () }
}

/** What a publication, a retirement, a sweep and the reads of a generation cost on the ClickHouse storage (slice A3
  * of the design; its 4.1 and 4.3): the statements of each on the engine's wire, pinned, and the times of one host
  * under its load, printed and pinned nowhere. The opening read, the block and the read-back are the engine's own
  * statements, "several reads" is its one statement for several keys and ranges, and a key or a range by itself is
  * its statement too: a change of the engine's protocol (a statement more in every unit, for a collection floor)
  * changes every list here, and nothing else of the storage. */
final class ClickHousePublicationCostsTest extends munit.FunSuite with ClickHouseContentFixtures {
  import scala.jdk.CollectionConverters.*
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  private val profiles: Set[String] = IndexProfileCatalog.current(config).knownProfiles
  private def owned(storage: ClickHouseStorage, owner: String = "a"): Option[Claim] = storage.claim(profiles, ClaimScope.Owner(owner), 300)
  private val reads = List("opening read", "several reads")
  private val unit = reads ++ List("block", "read-back")
  // Three statements are the engine's own beside the storage's: its statement that holds the recorded floor of
  // collection against the unit's head, after each statement of the storage's own; its one read of the server's clock
  // for the stages of a staging call outside a unit; and its own row, the stage floor, where a unit records a stage.
  private val floor = ClickHouseFixture.Floor
  private val clock = ClickHouseFixture.Clock
  private val ticketScan = List("opening read", "statement: a page of rows", floor)
  private val claimPartProbe = List("opening read", "range of ch.ckpt")
  private val maintenancePartProbe = List("opening read", "key of ch.partposition", "range of ch.ckpt")
  /** A unit that records the stages of the part staged before it. */
  private val recording = reads ++ List("key of engine.floor", "block", "read-back")
  /** The record of a part of pieces that have tags: it reads the staged generation's counts of the tags it changes. */
  private val counting = reads ++ List("several reads", "key of engine.floor", "block", "read-back")
  /** The switch of a generation that has pieces: the runs of pieces its scope row names, by a statement of the storage's. */
  private val switching = reads ++ List("statement: runs of pieces", floor, "block", "read-back")
  private def rowsOf(fixture: ClickHouseFixture, slot: Long): Long = fixture.db.rows(s"SELECT count() AS rows FROM control WHERE seq = $slot AND kind != 'commit'").head.whole("rows")
  private def median(times: Seq[Long]): (Long, Long) = { val sorted = times.sorted; (sorted(sorted.size / 2), sorted((sorted.size * 9) / 10)) }
  /** A claimed job of a new source of `owner`. */
  private def claimed(storage: ClickHouseStorage, owner: String = "a"): Claim = { storage.ingest(owner, Fixtures.snapshot()); owned(storage, owner).getOrElse(fail("a job is claimed")) }

  test("what a publication costs: a root of one part in each phase is four units and five staged INSERTs, 28 statements; a switch's block is 14 row versions and two for each tag of the generation's pieces; publicationParent is a unit that only reads, of two statements where nothing is published; a page of chunks, of passages and of a passage's spans is one statement each after the view, and the engine's floor after each statement of the storage's own; a retirement and a sweep without work write nothing") { ClickHouseFixture { fixture =>
    val (engine, wire) = fixture.recorded()
    val seam = new RecordedUnits(wire)
    val storage = fixture.storage(engine, config, fixture.limits, seam); storage.start(declared(), _ => ())
    var statements = 0
    def cost(what: String, expected: List[String], blocks: Int = 0, rows: Int = 0)(work: => Unit): Unit = {
      val at = load; val before = slots(fixture)
      val (sentNow, milliseconds) = timed(sent(wire)(work))
      println(s"chronicle-clickhouse cost: $what: ${sentNow.size}: ${sentNow.mkString(", ")}${if (blocks > 0) s"; $blocks block${if (blocks > 1) "s" else ""}, $rows row versions in the last" else ""}")
      println(s"chronicle-clickhouse time: $what: $milliseconds ms (one run; load $at)")
      assertEquals(sentNow, expected, what)
      assertEquals(slots(fixture) - before, blocks.toLong, s"$what: blocks")
      if (blocks > 0) assertEquals(rowsOf(fixture, slots(fixture)), rows.toLong, s"$what: the row versions of its block")
      statements += sentNow.size
    }
    val claim = claimed(storage)
    cost("publicationParent, nothing published", reads)(assertEquals(storage.publicationParent(claim), None))
    // Three passages of four pieces: one part of the passages, one of the pieces.
    seam.units.clear()
    val staged = List(clock, "staged ch_passages", "staged ch_spans", "staged ch_context")
    cost("publishProblems, a root of 3 passages and 12 pieces", unit ++ staged ++ recording ++ List(clock, "staged ch_pieces", "staged ch_vectors_3") ++ counting ++ switching, blocks = 4, rows = 22) {
      assert(storage.publishProblems(claim, new SyntheticRows(claim, 3, 4, 3)))
    }
    val made = seam.units.asScala.toList
    assertEquals(made.map(of => of._1 -> of._2), List(Units.PublishStart -> unit, Units.PublishPassages -> recording, Units.PublishPieces -> counting, Units.PublishSwitch -> switching))
    println(s"chronicle-clickhouse time: the units of that publication: ${made.map(of => s"${of._1} ${of._3} ms").mkString(", ")} (load $load)")
    // The blocks of its units: the staged generation; three recorded parts, the generation's row and the staged generation; one part, the staged generation and its
    // changes of the counts of the pieces' four tags; the switch: its 12 rows, the scope row and the tags' row, and for each of the four tags its lineage's count
    // put and the staged change deleted.
    val last = slots(fixture)
    assertEquals((last - 3 to last).map(rowsOf(fixture, _)).toList, List(1L, 5L, 6L, 22L))
    cost("retire, nothing to retire", List("opening read", "statement: a page of rows", floor) ++ ticketScan ++ claimPartProbe)(storage.retire(claim))
    cost("sweepStaged, nothing staged", List("opening read", "statement: a page of rows", floor, "opening read", "statement: a page of rows", floor) ++ ticketScan)(storage.maintenance.sweepStaged.unsafeRunSync())
    cost("the maintenance's retire, nothing to retire", List("opening read", "statement: a page of rows", floor) ++ ticketScan ++ maintenancePartProbe)(storage.maintenance.retire.unsafeRunSync())
    // The reads of the generation, each with the read's last step (an opening read alone while the head did not move).
    val session = claim.sessionId
    val pinned = reads ++ List("key of ch.gen", "key of ch.pinretirement")
    val viewed = pinned ++ List("statement: extent of a revision", floor)
    cost("pageChunks, a page of the published generation", viewed ++ List("statement: chunks", floor, "opening read"))(assertEquals(storage.pageChunks("a", session, 0, 100, None).chunks.size, 12))
    cost("pageChunks, admitted", viewed ++ List("statement: costs of chunks", floor, "statement: chunks", floor, "opening read")) {
      assertEquals(storage.pageChunks("a", session, 0, 100, None, ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = () })).total, 12)
    }
    cost("passages, a page", viewed ++ List("statement: passages", floor, "opening read"))(assertEquals(storage.passages("a", session, 0, 100, None).total, 3L))
    val passage = storage.passages("a", session, 0, 100, None).passages.head.id
    cost("passageSpans, a page", viewed ++ List("statement: a passage by its id", floor, "statement: spans of a passage", floor, "opening read"))(assertEquals(storage.passageSpans("a", session, passage, 0, 100, None).total, 1L))
    cost("readSession of the default view, a generation published", pinned ++ List("key of ch.rev", "statement: chunks", floor, "opening read"))(assertEquals(storage.readSession("a", session, None).chunks.size, 12))
    cost("publicationParent, a root without a cut published", reads ++ List("key of ch.gen"))(assertEquals(storage.publicationParent(claim), None))
    // What a job reads of its source's publication where the published generation is of the claim's own revision:
    // the generation's row by its key, and no revision's extent. The Complete job is queued again under another run,
    // as an owner's retry leaves it (slice A5): no port of this storage gives a published revision's job a claim yet.
    val complete = jobOf(storage, claim.jobId)
    storage.writing(JobRows.put(_, complete.copy(state = JobState.Queued, run = UUID.randomUUID(), fence = complete.fence + 1, attempts = 0, retryEpoch = complete.retryEpoch + 1)))
    val again = owned(storage).getOrElse(fail("the job is claimed again"))
    cost("publishedContent, the published generation of the claim's revision", reads ++ List("key of ch.gen"))(assertEquals(storage.publishedContent(again).map(_.revision), Some(again.revision)))
    // A generation of another profile than the claim's, which no job of this store meets before a retargeting
    // exists (its row is written again under another profile's name here): that profile's row is read by its key, one
    // statement more, and no page of the registry.
    val published = storage.reading(_.get(GenRow.kind.name, GenRow.key(again.sessionId, source(storage, again.sessionId).published.get.generation)).map(GenRow.value)).get
    storage.writing(_.put(GenRow.row(published.copy(profile = "a-profile-that-no-start-registered"))))
    cost("publishedContent, a published generation of another profile than the claim's", reads ++ List("key of ch.gen", "key of ch.profile"))(assertEquals(storage.publishedContent(again), None))
    println(s"chronicle-clickhouse cost: $statements statements in all")
  }}

  test("what an incremental version, a retirement and a sweep cost: the version's switch reads its lineage's latest version, its open segments, its tag counts and the runs of pieces the version holds by a statement each, ten statements in all with the engine's floor after each statement of the storage's own; a retirement and a sweep are units of four statements for each bounded part, and the sweep's first unit deletes the staged generation") { ClickHouseFixture { fixture =>
    val (engine, wire) = fixture.recorded()
    val seam = new RecordedUnits(wire)
    val storage = fixture.storage(engine, config, fixture.limits, seam); storage.start(declared(), _ => ())
    import PublicationFixtures.*
    def worker(archive: SessionArchive): Worker = ModelFixtures.worker(archive, new Scripted, new Vectors, config, new WorkerLog().logger)
    def drain(archive: SessionArchive): Unit = while (worker(archive).once.unsafeRunSync()) {}
    def units(name: String): List[(List[String], Long)] = seam.units.asScala.toList.filter(_._1 == name).map(of => of._2 -> of._3)
    // What a job reads of its source's publication, once in each run of a worker: the statements of each read, in the
    // order of the runs (a unit that only reads has no name: the worker's archive records it).
    val content = new java.util.concurrent.ConcurrentLinkedQueue[List[String]]
    val observed = new ForwardingArchive(storage) {
      override def publishedContent(claim: Claim): Option[PublishedContent] = { var answer = Option.empty[PublishedContent]; content.add(sent(wire) { answer = storage.publishedContent(claim) }); answer }
    }
    val first = storage.ingest("a", request(long(150))); drain(observed)
    val source = store(storage).headSnapshot("a", first.sessionId).source
    val decided = (units(Units.WindowDecision), units(Units.WindowWork))
    seam.units.clear()
    storage.ingest("a", request(long(260), Some(source), 1)); drain(observed)
    // The first revision's job read that nothing is published, in the two statements of a unit that only reads; the
    // appended revision's job reads the published generation's row by its key and the extents of the two revisions
    // by one statement of the storage's own, which the engine's floor follows: five. No block either time.
    assertEquals(content.asScala.toList, List(reads, reads ++ List("key of ch.gen", "statement: extents of revisions", floor)))
    println(s"chronicle-clickhouse cost: publishedContent in a worker's run: ${content.asScala.toList.map(of => s"${of.size}: ${of.mkString(", ")}").mkString("; ")}")
    // Neither run took a decision of another run (the version's windows begin at its parent's cut, with other inputs):
    // every read of a decision, and of an embedding part, was a unit that only reads, and no unit of either name was made.
    assertEquals((decided, units(Units.WindowDecision), units(Units.WindowWork)), ((Nil, Nil), Nil, Nil))
    val switch = units(Units.PublishSwitch)
    assertEquals(switch.map(_._1), List(reads ++ List("range of ch.lver", "statement: open segments", floor, "range of ch.ltag", "statement: runs of pieces", floor, "block", "read-back")))
    // A part of a version's pieces reads the tags of the parent's pieces that its own replace, then the staged counts it changes.
    assertEquals((units(Units.PublishStart).map(_._1), units(Units.PublishPassages).map(_._1).distinct, units(Units.PublishPieces).map(_._1).distinct),
      (List(unit), List(recording), List(reads ++ List("statement: tags of pieces", floor, "several reads", "key of engine.floor", "block", "read-back"))))
    println(s"chronicle-clickhouse cost: an incremental version (110 messages appended to 150): start ${units(Units.PublishStart).size} unit, ${units(Units.PublishPassages).size} of passages, " +
      s"${units(Units.PublishPieces).size} of pieces, switch ${switch.head._1.size} statements and ${rowsOf(fixture, slots(fixture) - 0)} row versions in the last block written")
    println(s"chronicle-clickhouse time: an incremental version's switch ${switch.head._2} ms; its other units ${(units(Units.PublishStart) ++ units(Units.PublishPassages) ++ units(Units.PublishPieces)).map(_._2).mkString(", ")} ms (load $load)")
    // A root that replaces the lineage, its retirement left by the worker; then the retirement, one part.
    storage.ingest("a", request(dense(60), Some(source), 2))
    assert(worker(new ForwardingArchive(storage) { override def retire(claim: Claim): Unit = () }).once.unsafeRunSync())
    seam.units.clear()
    val (retired, milliseconds) = timed(sent(wire)(storage.maintenance.retire.unsafeRunSync()))
    assertEquals(retired, List("opening read", "statement: a page of rows", floor, "opening read", "several reads", "statement: parts that name vectors", floor, "block", "read-back") ++ ticketScan ++ maintenancePartProbe ++
      List("several reads", "several reads", "statement: SELECT donor, seen, measured, admitted, ", floor, "block", "read-back"))
    println(s"chronicle-clickhouse cost: the maintenance's retire, one replaced lineage of ${units(Units.Retire).size} unit: ${retired.size}: ${retired.mkString(", ")}; $milliseconds ms (load $load)")
    // A staged generation whose job ended: the sweep's unit, and the unit that removes its recorded parts.
    val stopped = storage.ingest("b", request(dense(70)))
    val stop = new AtomicBoolean(true)
    val stopping = fixture.storage(fixture.engine(), config, fixture.limits, new UnitSeam {
      def unit[A](name: String, work: WriteView => A): WriteView => A = if (name == Units.PublishSwitch && stop.getAndSet(false)) throw StorageFailure(StorageFailureClass.Unavailable, None, new java.io.IOException("synthetic")) else work
      def left(name: String): Unit = ()
    })
    assert(worker(stopping).once.unsafeRunSync())
    storage.writing(view => JobRows.put(view, jobOf(storage, stopped.jobId).copy(state = JobState.Failed, until = None)))
    seam.units.clear()
    val (swept, sweeping) = timed(sent(wire)(storage.maintenance.sweepStaged.unsafeRunSync()))
    assertEquals(swept, List("opening read", "statement: a page of rows", floor, "several reads") ++ unit ++ List("opening read", "statement: a page of rows", floor, "opening read", "several reads", "several reads", "block", "read-back") ++ ticketScan)
    assertEquals(seam.units.asScala.toList.map(_._1), List(Units.SweepStaged, Units.Retire))
    println(s"chronicle-clickhouse cost: sweepStaged, one staged generation of ${swept.size} statements: ${swept.mkString(", ")}; $sweeping ms (load $load)")
  }}

  test("how long publications take, and what one writers' queue carries of them beside renewals: the medians of a small root and of its units, and publications a second alone and beside four workers that renew") { ClickHouseFixture { fixture =>
    val (engine, wire) = fixture.recorded()
    val seam = new RecordedUnits(wire)
    val storage = fixture.storage(engine, config, fixture.limits, seam); storage.start(declared(), _ => ())
    val runs = 12
    val claims = (0 until runs).map(_ => claimed(storage)).toVector
    val at = load
    seam.units.clear()
    val times = claims.map(claim => timed(assert(storage.publishProblems(claim, new SyntheticRows(claim, 3, 4, 3))))._2)
    val (p50, p90) = median(times)
    val queue = seam.units.asScala.toList.groupMap(_._1)(_._3).view.mapValues(of => median(of)._1).toMap
    println(f"chronicle-clickhouse median: a root of 3 passages and 12 pieces: $p50 ms, p90 $p90 ms; ${1000.0 / p50}%.1f a second one after another ($runs runs; load $at to $load)")
    println(s"chronicle-clickhouse median: its units, from the opening read to the read-back: start ${queue(Units.PublishStart)} ms, passages ${queue(Units.PublishPassages)} ms, pieces ${queue(Units.PublishPieces)} ms, " +
      s"switch ${queue(Units.PublishSwitch)} ms: ${queue.values.sum} ms of the writers' queue a publication")
    // Beside renewals: four workers renew a claim each while publications are made one after another.
    val renewing = (0 until 4).map(_ => claimed(storage, "b")).toVector
    val publishing = (0 until runs).map(_ => claimed(storage)).toVector
    val (stop, renewed) = (new AtomicBoolean(false), new AtomicInteger(0))
    val from = load
    val threads = renewing.zipWithIndex.map((claim, worker) => UploadHooks.started(s"renewing-$worker") { while (!stop.get) { assert(storage.renew(claim, 300)); renewed.incrementAndGet() } })
    val (beside, elapsed) = timed(publishing.map(claim => timed(assert(storage.publishProblems(claim, new SyntheticRows(claim, 3, 4, 3))))._2))
    stop.set(true); threads.foreach((_, task) => task.get(2, TimeUnit.MINUTES))
    println(f"chronicle-clickhouse rate: publications beside 4 workers that renew: ${median(beside)._1} ms each, ${runs * 1000.0 / elapsed}%.1f publications and ${renewed.get * 1000.0 / elapsed}%.1f renewals a second (load $from to $load)")
  }}

  test("a large generation: a root of 1 000 passages and 10 000 pieces of 1 024 dimensions is published in parts of at most 500 rows or 8 MiB, each a unit of five statements after its staged INSERTs and the engine's read of the clock before them (six for a part of pieces, which reads the tag counts it changes), four where it staged nothing; no block of it holds more than the switch's 30 row versions; its last pages are read as its first") { ClickHouseFixture { fixture =>
    val wide = config.copy(embedding = config.embedding.copy(dimensions = 1024))
    val (engine, wire) = fixture.recorded()
    val seam = new RecordedUnits(wire)
    val storage = fixture.storage(engine, wide, fixture.limits, seam); storage.start(declared(wide), _ => ())
    storage.ingest("c", Fixtures.snapshot())
    val claim = storage.claim(IndexProfileCatalog.current(wide).knownProfiles, ClaimScope.Owner("c"), 300).getOrElse(fail("a job is claimed"))
    val before = (slots(fixture), load)
    seam.units.clear()
    val (sentNow, milliseconds) = timed(sent(wire)(assert(storage.publishProblems(claim, new SyntheticRows(claim, 1000, 10, 1024)))))
    val made = seam.units.asScala.toList
    val blocks = (before._1 + 1 to slots(fixture)).map(rowsOf(fixture, _))
    println(s"chronicle-clickhouse cost: a root of 1 000 passages and 10 000 pieces of 1 024 dimensions: ${sentNow.size} statements, ${sentNow.count(_.startsWith("staged "))} staged INSERTs, " +
      s"${blocks.size} blocks of at most ${blocks.max} row versions; $milliseconds ms (load ${before._2} to $load)")
    println(s"chronicle-clickhouse median: its units: passages ${median(made.filter(_._1 == Units.PublishPassages).map(_._3))._1} ms (${made.count(_._1 == Units.PublishPassages)}), " +
      s"pieces ${median(made.filter(_._1 == Units.PublishPieces).map(_._3))._1} ms (${made.count(_._1 == Units.PublishPieces)}), switch ${made.filter(_._1 == Units.PublishSwitch).map(_._3).mkString} ms; " +
      s"the staged INSERTs took the rest: ${milliseconds - made.map(_._3).sum} ms")
    val pieces = sentNow.count(_ == "staged ch_pieces")
    // A part that staged rows is the engine's one read of the clock, its INSERTs and a unit that records its stages; a
    // unit before which nothing was staged (the start, the passages' last step, the switch) is the four statements.
    val stagings = sentNow.count(_ == clock)
    assertEquals((sentNow.count(_ == "staged ch_vectors_1024"), made.count(of => of._2 == recording || of._2 == counting), made.count(_._2 == unit), made.count(_._2 == switching), blocks.max, blocks.last),
      (pieces, stagings, made.size - stagings - 1, 1, 30L, 30L))
    // A part of pieces is cut at 8 MiB by the port's measure of a piece, which counts 24 bytes for each of its vector's numbers.
    assert(pieces >= 20 && made.count(_._1 == Units.PublishPieces) >= pieces && made.count(_._1 == Units.PublishPieces) <= pieces + 1, s"$pieces parts of pieces")
    val (page, reading) = timed(storage.pageChunks("c", claim.sessionId, 9900, 100, None))
    val (described, passages) = timed(storage.passages("c", claim.sessionId, 900, 100, None))
    assertEquals((page.chunks.size, page.total, described.passages.size, described.total), (100, 10000, 100, 1000L))
    println(s"chronicle-clickhouse time: the last page of its chunks $reading ms, of its passages $passages ms (load $load)")
  }}

  test("a switch that would meet more open segments of its lineage than the storage's bound is refused as too large before it has put a row: nothing is published, the parent stays the source's generation, and the bound in production is 16 384 segments") { ClickHouseFixture { fixture =>
    import PublicationFixtures.*
    assertEquals((StorageLimits.LineageSegments, fixture.limits.lineageSegments), (16384, 16384))
    val storage = fixture.storage(fixture.engine(), config, fixture.limits.copy(lineageSegments = 3)); storage.start(declared(), _ => ())
    def worker(archive: SessionArchive): Worker = ModelFixtures.worker(archive, new Scripted, new Vectors, config, new WorkerLog().logger)
    val first = storage.ingest("a", request(long(150))); assert(worker(storage).once.unsafeRunSync())
    val parent = storage.session("a", first.sessionId).view
    val second = storage.ingest("a", request(long(260), Some(store(storage).headSnapshot("a", first.sessionId).source), 1))
    val refused = mutable.ListBuffer.empty[Option[StorageFailureClass]]
    val before = new AtomicInteger(0)
    val archive = new ForwardingArchive(storage) {
      override def publishProblems(claim: Claim, rows: ProblemRows): Boolean = {
        before.set(storage.reading(view => view.range(ChronicleKinds.LSeg.page()(None, 1000)).size))
        try storage.publishProblems(claim, rows) catch { case failed: Throwable => refused += StorageFailure.classOf(failed); throw failed }
      }
    }
    assert(worker(archive).once.unsafeRunSync())
    assertEquals(refused.toList, List(Some(StorageFailureClass.UnitTooLarge)))
    // The version's four kinds meet four open segments of the root: one more than this storage's bound.
    assertEquals((storage.session("a", first.sessionId).view, storage.reading(view => view.range(ChronicleKinds.LSeg.page()(None, 1000)).size), before.get, jobOf(storage, second.jobId).state == JobState.Complete),
      (parent, 4, 4, false))
  }}
}
