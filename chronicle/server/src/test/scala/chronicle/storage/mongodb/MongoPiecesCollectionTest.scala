package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesCollection.Namespace
import chronicle.PiecesCollection.Namespace.{Heads, Pieces}
import izumi.logstage.api.Log
import izumi.logstage.api.logger.LogSink
import java.time.{Clock, Instant, ZoneOffset}
import java.util.UUID
import java.util.concurrent.{ConcurrentLinkedQueue, CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicLong, AtomicReference}
import ponygirls.mongodb.{ServerSuite, WriteUnit}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.retrieval.mongodb.MongoRetrieval
import scala.jdk.CollectionConverters.*

final class MongoPiecesCollectionTest extends munit.FunSuite {
  private val source = "detached"
  private val survivor = "survivor"
  private val owner = "a"
  private val idle = CollectionBacklog(0L, None, None)
  private val authority = ManifestAuthority("collection-fixture", None)
  private val quiet = logstage.IzLogger(Log.Level.Info, Nil)
  private val clock = Clock.systemUTC()
  private val one = 1
  private val piecesStep = MongoPiecesCollection.stepName(Pieces)

  private final class AroundStep extends UnitSeam {
    var before: (String, WriteUnit) => Unit = (_, _) => ()
    var beforeCommit: (String, WriteUnit) => Unit = (_, _) => ()
    var afterCommit: String => Unit = _ => ()
    def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = unit => {
      before(name, unit)
      val answer = work(unit)
      beforeCommit(name, unit)
      answer
    }
    def left(name: String): Unit = afterCommit(name)
    def part(part: StagedPart): Unit = ()
  }

  private final class Report extends LogSink {
    private val lines = new ConcurrentLinkedQueue[String]
    val logger = logstage.IzLogger(Log.Level.Info, List(this))
    def flush(entry: Log.Entry): Unit = {
      val text = entry.message.template.parts.zipAll(entry.message.args.map(arg => String.valueOf(arg.value)), "", "").map(_ + _).mkString
      lines.add(text)
      ()
    }
    def fields(namespace: Namespace): Map[String, String] = lines.iterator().asScala.flatMap(_.split("; ")).find(_.contains(namespace.label))
      .iterator.flatMap(_.split(" ")).filter(_.contains("=")).map { word =>
        val index = word.indexOf('=')
        word.take(index) -> word.drop(index + 1)
      }.toMap
  }

  private final class Owned(val prepared: MongoSearchAdmissionFixture, val storage: MongoStorage, config: Config) {
    val port = prepared.search(storage)
    def backlogs: Map[Namespace, CollectionBacklog] = port.collectionBacklogs
    def cursors: (Long, Long) = port.readForFill((_, _, pieces, heads) => pieces.collectionCheckpoint -> heads.collectionCheckpoint)
    def run(steps: Int, at: Clock, logger: logstage.IzLogger): Unit = port.piecesCollection.run(steps, at, logger).unsafeRunSync()
    def run(): Unit = port.piecesCollection.run(quiet, clock).unsafeRunSync()
    def freshReader: MongoSearchUnits = prepared.search(prepared.independent(config))
    def limited(bounds: UnitBounds): MongoSearchUnits = {
      val runtime = prepared.fixture.db.store(ServerSuite.Limits.copy(unitDocuments = bounds.documents, unitIndexEntries = bounds.indexEntries))
      prepared.search(prepared.handle(runtime, config, Limits.production.copy(unit = bounds), UnitSeam.none))
    }
    def rows = prepared.fixture.db.rows(MongoRetrieval.Staged)
    def storedChunks(prefix: String) = rows.filter(row => row.containsKey("chunk") && row.getString("chunk").getValue.startsWith(prefix))
  }

  private def owned(seam: UnitSeam)(run: Owned => Unit): Unit = MongoFixture { fixture =>
    val config = Fixtures.config().copy(indexingPolicy = ponygirls.auth.IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true))
    val prepared = new MongoSearchAdmissionFixture(fixture, (_, _) => ())
    val storage = prepared.handle(prepared.runtime, config, Limits.production, seam)
    prepared.start(storage, config, _ => ())
    run(new Owned(prepared, storage, config))
  }

  private type Lives = (Incarnation, Incarnation)
  private def lives(port: MongoSearchUnits, id: String): Lives =
    port.writeJoined(MongoSearchUnits.Switches.Facts) { (_, _, pieces, heads) =>
      (pieces.createIncarnation(id, Incarnation.Initial)(true), heads.createIncarnation(id, Incarnation.Initial)(true))
    }

  private def detach(port: MongoSearchUnits, id: String, current: Lives): Instant =
    port.writeJoined(MongoSearchUnits.Switches.Pair) { (native, _, pieces, heads) =>
      pieces.purgeManifest(id, current._1)
      heads.purgeManifest(id, current._2)
      native.now
    }

  private def chunks(prefix: String, count: Int): Vector[InputChunk] = Vector.tabulate(count) { i =>
    InputChunk(s"$prefix-$i", s"Synthetic collection fixture $i", ChunkProvenance("text", None, None, None))
  }

  private type Pins = (ManifestHead, ManifestHead)
  private def publish(port: MongoSearchUnits, id: String, current: Lives, version: String, content: Vector[InputChunk],
      parent: Option[(Pins, Int)]): (Pins, Instant) = {
    val profile = port.publicationProfile
    val vector = List.tabulate(profile.space.dimensions)(i => if (i == 0) 1d else 0d)
    def stage(u: RetrievalUnit, life: Incarnation, mode: ManifestMode, component: Option[List[Double]], old: Option[ManifestHead]): StageToken = {
      val owners = Set(owner)
      val metadata = ManifestDescription(Vector.empty, Set.empty, eligible = true, archived = false, None)
      val desc = u.beginDescription(DescriptionSpec(id, life, DescriptionTarget.Install(version, old, owners), version, metadata, 0))
      val progress = content.foldLeft(StageProgress.Empty)((held, c) => StageProgress.append(held, c, component))
      val token = u.beginStage(StageSpec(id, life, version, old, authority, LexicalRule.id, mode, content.size, desc,
        owners, Some(owner), old.map(_.pin), progress.digest, None))(Some(authority))
      val part = parent.fold[StagePart](StagePart.Chunks(0, content, Vector.fill(content.size)(component))) { (_, first) =>
        StagePart.Carried(0, content.size, first)
      }
      assertEquals(u.stagePart(token, part)(Some(authority)), progress)
      StageSeals.finish(u, token, progress)(Some(authority))
      token
    }
    val (left, right) = port.writeJoined(MongoSearchUnits.Switches.Facts) { (_, _, pieces, heads) =>
      stage(pieces, current._1, ManifestMode.Vectors(profile, ManifestVectorForm.Float32), Some(vector), parent.map(_._1._1)) ->
        stage(heads, current._2, ManifestMode.WordsOnly, None, parent.map(_._1._2))
    }
    port.writeJoined(MongoSearchUnits.Switches.Pair) { (native, _, pieces, heads) =>
      pieces.installStage(left)(Some(authority))
      heads.installStage(right)(Some(authority))
      (pieces.manifestHead(id).get -> heads.manifestHead(id).get) -> native.now
    }
  }

  test("both Manifest namespaces report the actual pending purge, ahead of any collecting write") { owned(UnitSeam.none) { f =>
    val at = detach(f.port, source, lives(f.port, source))
    val queued = CollectionBacklog(1L, Some(at), Some(at))
    assertEquals(f.backlogs, Map(Pieces -> queued, Heads -> queued))
    val before = f.cursors
    f.run(one, clock, quiet)
    assertEquals(f.cursors, (before._1 + 1L, before._2 + 1L))
    assertEquals(f.backlogs, Map(Pieces -> idle, Heads -> idle))
  }}

  test("a writer conflict rolls back only its namespace's turn and reports the native purge age") {
    val seam = new AroundStep
    owned(seam) { f =>
      val at = detach(f.port, source, lives(f.port, source))
      val before = f.cursors
      val conflict = ponygirls.storage.StorageFailure(ponygirls.storage.StorageFailureClass.ConflictWithWriter, None)
      seam.beforeCommit = (name, unit) => if (name == piecesStep && unit.wrote) throw conflict
      val report = new Report
      val age = 137L
      f.run(one, Clock.fixed(at.plusSeconds(age), ZoneOffset.UTC), report.logger)
      assertEquals(f.cursors, before._1 -> (before._2 + 1L))
      assertEquals(f.backlogs(Pieces), CollectionBacklog(1L, Some(at), Some(at)))
      assertEquals(f.backlogs(Heads), idle)
      val pieces = report.fields(Pieces)
      assertEquals((pieces("end"), pieces("steps"), pieces("backlogItems"), pieces("oldestPurgeSeconds")), ("busy", "0", "1", age.toString))
      assertEquals(report.fields(Heads)("steps"), "1")
    }
  }

  test("an unknown result with the original durable cursor is not counted or retried") {
    val seam = new AroundStep
    owned(seam) { f =>
      val at = detach(f.port, source, lives(f.port, source))
      val before = f.cursors
      val lost = StorageFailure(StorageFailureClass.OutcomeUnknown, None, new IllegalStateException("synthetic loss before commit"))
      val uncommitted = new AtomicBoolean(true)
      seam.beforeCommit = (name, unit) => if (name == piecesStep && unit.wrote && uncommitted.getAndSet(false)) throw lost
      val report = new Report
      assert(intercept[StorageFailure](f.run(one, clock, report.logger)) eq lost)
      assertEquals(f.cursors, before._1 -> (before._2 + 1L))
      assertEquals(f.backlogs(Pieces), CollectionBacklog(1L, Some(at), Some(at)))
      val fields = report.fields(Pieces)
      assertEquals((fields("end"), fields("steps"), fields("reclaimedParts")), ("failed", "0", "0"))
    }
  }

  for (committed <- Vector(false, true)) test(s"one lane coalesces an overlapping tick during recovery (committed=$committed)") {
    val seam = new AroundStep
    owned(seam) { f =>
      val at = detach(f.port, source, lives(f.port, source))
      val before = f.cursors
      val runtime = f.prepared.runtime
      val readersFull = new CountDownLatch(runtime.limits.readers.maxActive)
      val release = new CountDownLatch(1)
      val resolver = new AtomicReference[Thread]
      val lost = StorageFailure(StorageFailureClass.OutcomeUnknown, None, new IllegalStateException("synthetic loss at the commit boundary"))
      val armed = new AtomicBoolean(true)
      def loseResult(): Unit = {
        resolver.set(Thread.currentThread())
        throw lost
      }
      seam.beforeCommit = (name, unit) =>
        if (name == piecesStep && unit.wrote && !committed && armed.getAndSet(false)) loseResult()
      seam.afterCommit = name => if (name == piecesStep) {
        if (committed && armed.getAndSet(false)) loseResult()
        // If an overlapping tick enters its writer, unblock both pass reports so the test observes the violation.
        release.countDown()
      }
      val first = new Report
      val second = new Report
      val held = Vector.fill(runtime.limits.readers.maxActive) {
        UploadHooks.started("hold-collection-reader") {
          runtime.read { _ =>
            readersFull.countDown()
            val released = release.await(UploadHooks.patience.toSeconds, TimeUnit.SECONDS)
            assert(released, "the held reader was not released")
          }
        }._2
      }
      val result = try {
        val filled = readersFull.await(UploadHooks.patience.toSeconds, TimeUnit.SECONDS)
        assert(filled, "the runtime's read slots must all be held before attempting recovery")
        val (_, collecting) = UploadHooks.started("collect-with-unknown-result") {
          scala.util.Try(f.run(one, clock, first.logger))
        }
        val recovering = UploadHooks.await {
          Option(resolver.get()).exists { resolver =>
            resolver.getState == Thread.State.TIMED_WAITING && resolver.getStackTrace.exists(frame =>
              frame.getClassName == classOf[MongoSearchUnits].getName && frame.getMethodName == "collectionCursor")
          }
        }
        assert(recovering, "the first tick must be queued for its checkpoint read before the second starts")
        val (_, overlap) = UploadHooks.started("overlap-during-collection-recovery")(f.run(one, clock, second.logger))
        UploadHooks.outcome(overlap)
        release.countDown()
        UploadHooks.outcome(collecting)
      } finally {
        release.countDown()
        held.foreach(UploadHooks.outcome)
      }
      assertEquals(second.fields(Pieces), Map.empty[String, String])
      assertEquals(second.fields(Heads), Map.empty[String, String])
      assertEquals(f.cursors, (before._1 + (if (committed) 1L else 0L), before._2 + 1L))
      assertEquals(first.fields(Heads)("steps"), "1")
      if (committed) {
        result.get
        assertEquals(first.fields(Pieces)("steps"), "1")
        assertEquals(f.backlogs(Pieces), idle)
      } else {
        assert(result.failed.toOption.contains(lost))
        assertEquals(first.fields(Pieces)("steps"), "0")
        assertEquals(f.backlogs(Pieces), CollectionBacklog(1L, Some(at), Some(at)))
        f.run(one, clock, second.logger)
        assertEquals((second.fields(Pieces)("steps"), f.cursors), ("1", (before._1 + 1L, before._2 + 1L)))
      }
    }
  }

  test("retired origin payload survives a carried leaf in both namespaces and is erased only after its last reference") { owned(UnitSeam.none) { f =>
    val original = chunks("original", 2)
    val content = chunks("unrelated", 1)
    val living = lives(f.port, source)
    val (parent, _) = publish(f.port, source, living, "parent", original, None)
    val (other, _) = publish(f.port, survivor, lives(f.port, survivor), "untouched", content, None)
    val (child, retired) = publish(f.port, source, living, "carried", original.drop(1), Some(parent -> 1))
    f.backlogs.values.foreach { backlog =>
      assert(backlog.items > 0L)
      assertEquals(backlog.oldest, Some(retired))
      assertEquals(backlog.oldestPurge, None)
    }
    val origin = f.storedChunks("original-")
    val unrelated = f.storedChunks("unrelated-")
    assertEquals(origin.size, original.size * 2)
    assertEquals(unrelated.size, content.size * 2)
    def readChildren(p: RetrievalReads, h: RetrievalReads) =
      p.manifestPieces(source, child._1.pin, 0, 1) -> h.manifestPieces(source, child._2.pin, 0, 1)
    def readSurvivors(p: RetrievalReads, h: RetrievalReads) =
      p.manifestPieces(survivor, other._1.pin, 0, 1) -> h.manifestPieces(survivor, other._2.pin, 0, 1)
    val held = f.port.readForFill((_, _, p, h) => readChildren(p, h))
    val keep = f.port.readForFill((_, _, p, h) => readSurvivors(p, h))
    assertEquals(Vector(held._1.head.chunkId, held._2.head.chunkId), Vector.fill(2)(original.last.id))
    f.run()
    assertEquals(f.backlogs, Map(Pieces -> idle, Heads -> idle))
    assertEquals(f.storedChunks("original-"), origin)
    assertEquals(f.port.readForFill((_, _, p, h) => readChildren(p, h)), held)

    f.port.readForFill { (_, _, p, h) =>
      assertEquals(readChildren(p, h), held) // establish the snapshot before detachment and reclamation
      val (_, write) = UploadHooks.started("detach-carried-leaf") {
        val at = detach(f.port, source, living)
        val queued = CollectionBacklog(1L, Some(at), Some(at))
        assertEquals(f.backlogs, Map(Pieces -> queued, Heads -> queued))
        f.run()
      }
      UploadHooks.outcome(write)
      assertEquals(readChildren(p, h), held)
      assertEquals(readSurvivors(p, h), keep)
    }
    assertEquals(f.backlogs, Map(Pieces -> idle, Heads -> idle))
    assertEquals(f.storedChunks("original-"), Vector.empty)
    assertEquals(f.storedChunks("unrelated-"), unrelated)
    f.port.readForFill { (_, _, p, h) =>
      assertEquals((p.manifestHead(source), h.manifestHead(source)), (None, None))
      assertEquals(readSurvivors(p, h), keep)
    }
  }}

  test("a writer queued inside a step commits before the next step; an overlapping tick cannot consume it") {
    val seam = new AroundStep
    owned(seam) { f =>
      val inStep = new CountDownLatch(1)
      val release = new CountDownLatch(1)
      val piecesTurns = new AtomicInteger(0)
      val group = UUID.randomUUID()
      val current = lives(f.port, source)
      publish(f.port, source, current, "queued", chunks("queued", 1), None)
      detach(f.port, source, current)
      val before = f.cursors
      // MUnit evaluates assertions under a suite-wide lock. Never hold it while waiting for another test thread.
      seam.beforeCommit = (name, unit) => if (name == piecesStep) {
        if (piecesTurns.incrementAndGet() == 1) {
          inStep.countDown()
          val released = release.await(UploadHooks.patience.toSeconds, TimeUnit.SECONDS)
          assert(released, "the held collection unit was not released")
        } else {
          val visible = Sharing.group(unit, group)
          assert(visible.nonEmpty, "the waiting archive writer must be visible to the next unit")
        }
      }
      val (_, collection) = UploadHooks.started("first-collector-tick")(f.run(2, clock, quiet))
      val writing = try {
        val entered = inStep.await(UploadHooks.patience.toSeconds, TimeUnit.SECONDS)
        assert(entered, "the first collection unit did not reach its commit boundary")
        val (writer, result) = UploadHooks.started("queued-archive-writer")(f.storage.mutations.mutate(owner)(_.created(group, "Queued writer")))
        val queued = UploadHooks.await {
          val stack = writer.getStackTrace
          writer.getState == Thread.State.TIMED_WAITING &&
            stack.exists(frame => frame.getClassName == "java.util.concurrent.Semaphore" && frame.getMethodName == "tryAcquire") &&
            stack.exists(frame => frame.getClassName == "ponygirls.mongodb.Gate" && frame.getMethodName == "run")
        }
        assert(queued, "the archive writer must be queued before releasing the collection unit")
        val (_, overlapping) = UploadHooks.started("overlapping-collector-tick")(f.run(one, clock, quiet))
        UploadHooks.outcome(overlapping)
        assert(!result.isDone)
        assertEquals(f.cursors, before)
        result
      } finally release.countDown()
      UploadHooks.outcome(writing)
      UploadHooks.outcome(collection)
      assertEquals(f.cursors, (before._1 + 2L, before._2 + 2L))
    }
  }

  test("a full leaf refuses whole below its debit, then a lost acknowledgement is observed and counted exactly once") {
    val seam = new AroundStep
    owned(seam) { f =>
      val page = 1024
      val payload = chunks("measured", page)
      val life = lives(f.port, source)
      // Retire only in pieces so the timed step is the only one that writes.
      publish(f.port, source, life, "measured", payload, None)
      f.port.writeJoined(MongoSearchUnits.Switches.Pair)((_, _, p, _) => p.purgeManifest(source, life._1))
      f.run(one, clock, quiet) // detach discovery enqueues the stage; the next step removes its first leaf
      val before = f.cursors
      val pending = f.backlogs
      val images = f.rows
      val head = f.storage.reading(_.head)
      val debit = page + 3 // 1 range + 1 origin header + 1 collection checkpoint; Staged has only its _id index.
      val bounded = f.limited(UnitBounds(debit - 1, ServerSuite.Limits.unitIndexEntries))
      val refusal = intercept[Throwable](bounded.piecesCollection.run(one, clock, quiet).unsafeRunSync())
      assertEquals(StorageFailure.classOf(refusal), Some(StorageFailureClass.UnitTooLarge))
      assertEquals((f.cursors, f.backlogs, f.rows, f.storage.reading(_.head)), (before, pending, images, head))

      val began = new AtomicLong
      val elapsed = new AtomicLong
      val reopened = f.freshReader
      val lost = StorageFailure(StorageFailureClass.OutcomeUnknown, None, new IllegalStateException("synthetic loss after commit"))
      seam.before = (name, _) => if (name == piecesStep) began.set(System.nanoTime())
      seam.afterCommit = name => if (name == piecesStep) {
        elapsed.set(System.nanoTime() - began.get())
        assertEquals(reopened.collectionCursor(Pieces), before._1 + 1L)
        throw lost
      }
      val report = new Report
      f.run(one, clock, report.logger)
      assertEquals(f.cursors, (before._1 + 1L, before._2))
      assertEquals(f.storage.reading(_.head), head + 1L)
      val fields = report.fields(Pieces)
      assertEquals((fields("steps"), fields("reclaimedParts")), ("1", "1"))
      assertEquals(f.storedChunks("measured-").size, page) // the other namespace still has all its pieces
      val beforeRows = images.map(row => row.getString("_id").getValue -> row).toMap
      val afterRows = f.rows.map(row => row.getString("_id").getValue -> row).toMap
      assertEquals((beforeRows.keySet -- afterRows.keySet).size, page + 2)
      assertEquals(afterRows.count((id, row) => !beforeRows.get(id).contains(row)), 1)
      println(f"MongoDB collection envelope: $debit%d charged documents and index entries, one $page%d-piece Float32 origin and its range/header/checkpoint, ${elapsed.get() / 1e6}%.2f ms; ${debit - 1}%d-document refusal kept the task and checkpoint")
    }
  }
}
