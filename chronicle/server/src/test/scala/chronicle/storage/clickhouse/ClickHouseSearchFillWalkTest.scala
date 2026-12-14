package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.*
import chronicle.SearchFillWalk.PieceDecision
import io.circe.{Json, JsonObject}
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.{Base64, UUID}
import java.util.concurrent.{CountDownLatch, TimeUnit}
import ponygirls.auth.IndexingChoice
import ponygirls.clickhouse.{Engines, Fault, FaultProxy, Held as HeldRequest, Wire as NativeWire, WireAnswer, WireRequest}
import ponygirls.retrieval.*
import ponygirls.retrieval.clickhouse.ClickHouseManifestLedger
import scala.collection.mutable.ArrayBuffer
import scala.concurrent.duration.*

final class ClickHouseSearchFillWalkTest extends munit.FunSuite {
  import ChronicleKinds.*
  import ClickHousePiecesFillFixtures.{Limit, Owner, World}
  import ClickHouseSearchFillFixture.*
  override val munitTimeout = ClickHouseAdapter.LegBound
  /** The short unit of the late-detach case's held repair. */
  private val short = Engines.Units.copy(duration = 2.seconds)

  private def check(name: String)(work: (ClickHouseFixture, World) => Unit): Unit = test(name) {
    val start = System.nanoTime()
    val before = load
    try ClickHouseFixture(f => work(f, new World(f, f.engine(), new UnitGate)))
    finally println(s"search fill walk: $name ${(System.nanoTime() - start) / 1000000L} ms, load $before to $load")
  }

  check("empty prepared archive proves both bindings and the exact saved identity without naming a block") { (f, w) =>
    val ledger = new ClickHouseManifestLedger(EmbeddingLedger.namespace)
    val saved = w.storage.writing(v => ledger.on(v).adopt(EmbeddingManifest(w.catalog.preferred.embedding, None), ManifestSource.Declared, Instant.now()))
    val lines = ArrayBuffer.empty[String]
    val command = walk(w, saved = Some(saved))
    val (engine, wire) = f.recorded()
    val reopened = walk(w, on = Some(f.storage(engine, w.config)), saved = Some(saved))
    val before = slots(f)
    assert(run(reopened, lines))
    assertEquals(slots(f), before)
    assertEquals(intercept[DomainError](run(walk(w), lines)).code, "config")
    val kind = "retrieval.lex-rule"
    def rule(namespace: String): String = Base64.getUrlEncoder.withoutPadding().encodeToString(namespace.getBytes(UTF_8))
    val pieces = rule(SessionProjection.piecesNamespace)
    val heads = rule(SessionProjection.headsNamespace)
    val marker = w.storage.reading(_.get(kind, pieces).get)
    w.storage.writing(_.delete(kind, pieces))
    val missing = slots(f)
    assertEquals(intercept[RetrievalError](run(reopened, lines)).code, "config")
    assertEquals(slots(f), missing)
    w.storage.writing { view =>
      view.put(marker)
      val held = view.get(kind, heads).get
      view.put(held.copy(body = "different lexical rule"))
    }
    val mismatch = slots(f)
    assertEquals(intercept[RetrievalError](run(command, lines)).code, "config")
    assertEquals(slots(f), mismatch)
    assert(wire.commits.isEmpty)
    assertEquals(jobs(f), 0L)
  }

  check("exclusive merged seeks cross a page and a UUID sign boundary; a successor and purge win the repair") { (f, w) =>
    val a = w.request(1, None, 0, "old title")
    val b = w.request(1, None, 0, "purge me")
    val first = w.storage.ingest(Owner, a).sessionId
    val gone = w.storage.ingest(Owner, b).sessionId
    val far = new UUID(-1L, -1L)
    ended(w, padding :+ far)
    w.units.write { (_, pieces, heads) =>
      for (index <- List(pieces, heads)) index.createIncarnation(gone.toString, index.incarnation(gone.toString))(true)
      val life = heads.incarnation(far.toString)
      heads.createIncarnation(far.toString, life)(true)
      ()
    }
    val goneBefore = readIndex(w, gone)
    assert(goneBefore._1.head.isEmpty && goneBefore._2.head.isEmpty && goneBefore._1.life.live && goneBefore._2.life.live)
    val endedAt = "2026-01-02T00:00:00Z"
    val successor = w.request(1, Some(a.source), 1, "new title")
    val update = successor.copy(metadata = successor.metadata.copy(startedAt = Some("2026-01-01T00:00:00Z"), endedAt = Some(endedAt)))
    val moves = ArrayBuffer.empty[UUID]
    val lane = new ClickHouseSearchFillWalk(w.storage, w.catalog, None, Limit, SearchFill.Retries, SearchFill.RetryPause) {
      override protected def beforeWrite(id: UUID): IO[Unit] = IO.blocking {
        moves += id
        if (id == first) w.storage.ingest(Owner, update)
        if (id == gone) markPurged(w, gone)
      }
    }
    val command = walk(w)
    val firstPage = command.heads(None, SearchFillWalk.PageSize)
    val secondPage = command.heads(firstPage.lastOption.map(_._1.id), SearchFillWalk.PageSize)
    val ids = (firstPage ++ secondPage).map(_._1.id)
    assertEquals(ids, (padding ++ Vector(first, gone, far)).sortBy(_.toString).toList)
    assertEquals(firstPage.size, SearchFillWalk.PageSize)
    assertEquals(command.heads(Some(far), SearchFillWalk.PageSize), Nil)
    val lines = ArrayBuffer.empty[String]
    assert(run(lane, lines))
    assertEquals(moves.toList, Vector(first, gone, far).sortBy(_.toString).toList)
    assertEquals(w.storage.session(Owner, first).metadata.title, "new title")
    val head = w.independent.readSnapshot { (_, _, _, heads) =>
      heads.manifestRecords(None, 4).find(_.source == first.toString).get
    }
    assertEquals(head.head.pin.version, "2")
    assert(head.description.attributes.contains(SessionProjection.Keys.project.pair("new title")))
    assert(head.description.attributes.contains(ProjectionAttribute(SessionProjection.Keys.time, InstantAttribute.value(Instant.parse(endedAt)))))
    val after = readIndex(w, gone)
    for ((point, before) <- List(after._1 -> goneBefore._1, after._2 -> goneBefore._2)) {
      assertEquals(point.life, Incarnation(before.life.epoch + 1L, false))
      assertEquals(point.head, None)
    }
    assert(!readIndex(w, far)._2.life.live)
    assert(!w.storage.reading(_.get(PurgeQ.name, PurgeQ.key(gone))).isDefined)
    val cursor = slots(f)
    assert(run(command, lines))
    assertEquals(slots(f), cursor)
  }

  check("open upload authority defers repair without ending the upload or installing its private revision") { (f, w) =>
    import UploadFixtures.*
    val identity = source()
    val base = header(3) ++ pi("m1", "s", "user", "base", 1)
    val next = base ++ pi("m2", "m1", "user", "extension", 2)
    val id = w.storage.ingest(Owner, request(identity, 0, base)).sessionId
    val uploads = w.storage.uploadStore(UploadPolicy.production)
    val upload = uploads.open(Owner, declaration(identity, 1, next, Some(base))).uploadId
    val lines = ArrayBuffer.empty[String]
    val before = slots(f)
    val command = walk(w)
    assert(!run(command, lines))
    assert(lines.last.contains("deferred=1"))
    assertEquals(slots(f), before)
    assert(readIndex(w, id)._2.head.isEmpty)
    assertEquals(uploads.status(Owner, upload).phase, chronicle.api.UploadPhase.Open)
    uploads.abort(Owner, upload)
    assert(run(command, lines))
    assertEquals(readIndex(w, id)._2.head.map(_.pin.version), Some("1"))
  }

  check("a duplicate exactly across the materialized page cut is not EOF or a repair permit") { (f, w) =>
    val id = w.storage.ingest(Owner, w.request(1, None, 0, "duplicated")).sessionId
    ended(w, padding :+ id)
    val before = slots(f)
    val fault = intercept[StorageFailure](run(walk(w), ArrayBuffer.empty[String]))
    assertEquals((fault.failureClass, fault.state), (StorageFailureClass.Fault, Some("stored-row")))
    assertEquals(slots(f), before)
    assert(readIndex(w, id)._2.head.isEmpty)
  }

  check("a truncated source page cannot certify EOF or authorize a head repair") { (f, w) =>
    val id = w.storage.ingest(Owner, w.request(1, None, 0, "missing from reply")).sessionId
    val (engine, proxy) = f.proxied()
    proxy.arm(_.text.contains("/* search-fill sources */"), Fault.Garble(""))
    val before = slots(f)
    val failure = intercept[DomainError](run(walk(w, on = Some(f.storage(engine, w.config))), ArrayBuffer.empty[String]))
    assertEquals(failure.code, "search-fill-unproved")
    assertEquals(slots(f), before)
    assertEquals(readIndex(w, id)._2.head, None)
  }

  check("a counted frame with its lookahead cut short cannot authorize an otherwise full page") { (f, w) =>
    val live = w.storage.ingest(Owner, w.request(1, None, 0, "first candidate")).sessionId
    ended(w, List(new UUID(-1L, -1L)))
    val engine = f.over(wire => new NativeWire {
      def send(request: WireRequest): WireAnswer = {
        val answer = wire.send(request)
        if (answer.status == 200 && ClickHouseFixture.text(request).contains("/* search-fill sources */")) {
          val full = Wire.parse(new String(answer.body, UTF_8)).asObject.get
          val short = JsonObject.fromIterable(full.toIterable.map { (key, value) =>
            key -> value.asArray.fold(value)(xs => Json.fromValues(xs.dropRight(1)))
          })
          answer.copy(body = (Json.fromJsonObject(short).noSpaces + "\n").getBytes(UTF_8))
        } else answer
      }
    })
    val before = slots(f)
    val command = walk(w, on = Some(f.storage(engine, w.config)))
    assertEquals(intercept[DomainError](command.heads(None, 1)).code, "search-fill-unproved")
    assertEquals(slots(f), before)
    assertEquals(readIndex(w, live)._2.head, None)
  }

  check("an inactive future piece version refuses after head repair and before any fill checkpoint") { (_, w) =>
    val (valid, _) = w.root(1)
    val (invalid, _) = w.root(1)
    val kind = GenerationRows.Kind.Piece
    val future = Segment(invalid.candidate, kind, 2, (0, 0L), Points.Open, invalid.candidate, Segment.Open)
    w.storage.writing(_.put(LSegRow.row(future)))
    val lines = ArrayBuffer.empty[String]
    assertEquals(intercept[DomainError](run(walk(w), lines)).code, "invalid-published-lineage")
    for (key <- List(valid, invalid)) {
      assert(readIndex(w, key.session)._2.head.nonEmpty)
      assertEquals(w.seen(key).history, Vector.empty)
      assertEquals(w.seen(key).point.head, None)
    }
  }

  check("malformed metadata leaves a missing head unwritten; indexing consent does not gate another raw head") { (_, w) =>
    val request = w.request(1, None, 0, "ordinary")
    val good = w.storage.ingest(Owner, request).sessionId
    val historical = w.request(1, None, 0, "historical")
    val malformed = historical.copy(metadata = historical.metadata.copy(title = "x" * (RetrievalChecks.MaxSourceIdBytes + 1)))
    val bad = w.storage.ingest(Owner, malformed, historical).sessionId
    ClickHousePiecesFillFixtures.choice(w.storage, IndexingChoice.Disable)
    val lines = ArrayBuffer.empty[String]
    assert(!run(walk(w), lines))
    assert(lines.exists(_.contains(s"unrepresentable session=$bad")))
    assertEquals(readIndex(w, bad)._2, PiecesSwitch.IndexPoint(Incarnation(0L, false), None))
    assertEquals(readIndex(w, good)._2.head.map(_.pin.version), Some("1"))
  }

  check("only the exact receipt qualifies as current; one stale revisit and pacing survive a later fault") { (_, w) =>
    val keys = Vector.fill(3)(w.root(1)._1).sortBy(_.session.toString)
    val Vector(stale, valid, later) = keys: @unchecked
    assertEquals(w.fill(stale), PiecesFill.Outcome.Installed)
    val old = w.seen(stale)
    def replace(suffix: String): Unit = w.units.write { (_, index, _) =>
      val version = s"${stale.candidate}.$suffix"
      val wrong = InputChunk("other", "another install", ChunkProvenance("text", None, None, None))
      val attribute = SessionProjection.Keys.owner.pair(Owner)
      val projection = SourceProjection(stale.session.toString, version, List(wrong), Vector(attribute), Set.empty,
        eligible = true, archived = false, expiresAt = None, owners = Set(Owner), admissionOwner = Some(Owner))
      HeadDualWrite.install(index, projection, UUID.randomUUID().toString)
    }
    replace("first")
    assertEquals(walk(w).piece(stale.session), PieceDecision.Fill)
    val stopped = new IllegalStateException("fixture fails before the last publication")
    var fault = true
    val attempts = ArrayBuffer.empty[UUID]
    val pauses = ArrayBuffer.empty[FiniteDuration]
    val lines = ArrayBuffer.empty[String]
    val lane = new ClickHouseSearchFillWalk(w.storage, w.catalog, None, Limit, SearchFill.Retries, SearchFill.RetryPause) {
      override protected def beforePieces(id: UUID): IO[Unit] = IO.blocking {
        attempts += id
        if (id == stale.session && fault) replace("second")
        if (id == later.session && fault) throw stopped
      }
      override protected def pauseAfterPieces(time: FiniteDuration): IO[Unit] = IO { pauses += time; () }
    }
    assert(intercept[IllegalStateException](run(lane, lines)) eq stopped)
    assert(lines.last.contains("pieces-stale=1") && lines.last.contains("pieces-installed=1"))
    assertEquals(attempts.toList, keys.map(_.session).toList)
    assertEquals(pauses.toList, List(Pace))
    assertEquals(w.seen(stale).history, old.history)
    assertEquals(lane.piece(valid.session), PieceDecision.Current)
    fault = false
    attempts.clear(); pauses.clear()
    assert(!run(lane, lines))
    assertEquals(attempts.toList, List(stale.session, later.session, stale.session))
    assertEquals(pauses.toList, List(Pace))
    assertEquals(lane.piece(later.session), PieceDecision.Current)
  }

  check("an omission is journaled and its replay writes nothing") { (f, w) =>
    val (key, _) = w.root(2)
    val lines = ArrayBuffer.empty[String]
    val command = walk(w, countLimit = 1)
    val before = w.storage.session(Owner, key.session)
    val originalJobs = jobs(f)
    assert(run(command, lines))
    assert(lines.last.contains("pieces-not-indexed-Count=1"))
    assertEquals(w.storage.session(Owner, key.session), before)
    val receipt = w.seen(key)
    assert(receipt.history.last.receipt.exists { case PiecesPreparationJournal.Receipt.NotIndexed(_, _) => true; case _ => false })
    assertEquals(receipt.point.head, None)
    val at = slots(f)
    assert(run(command, lines))
    assertEquals(w.seen(key), receipt)
    assertEquals(slots(f), at)
    assertEquals(jobs(f), originalJobs)
  }

  private val lateDetach = "late publication of a lost detach block remains unknown and cannot make the walk write again"
  check(lateDetach)(detachLate(_, _, delayed = false))
  check(s"$lateDetach: a read of the walk before its repair took longer than the short unit lasts")(detachLate(_, _, delayed = true))

  /** Holds the next data read that `proxy` passes for longer than the short unit lasts, as a slow disk or a cold JVM
    * would; true once one was held. */
  private def slowRead(proxy: FaultProxy): () => Boolean = {
    val (slow, open) = (new CountDownLatch(1), new CountDownLatch(1))
    proxy.arm(call => FaultProxy.pointRead(call) || FaultProxy.allRead(call) || call.text.startsWith("WITH ") || call.parameter("param_kind").nonEmpty,
      Fault.Pause(slow, open))
    Thread.ofPlatform().daemon().start(() => if (slow.await(20, TimeUnit.SECONDS)) { Thread.sleep(short.duration.toMillis + 500); open.countDown() })
    () => slow.getCount == 0
  }

  private def detachLate(f: ClickHouseFixture, w: World, delayed: Boolean): Unit = {
    val id = w.storage.ingest(Owner, w.request(1, None, 0, "late detach")).sessionId
    w.units.write { (_, pieces, heads) =>
      List(pieces, heads).foreach(index => index.createIncarnation(id.toString, index.incarnation(id.toString))(true))
    }
    markPurged(w, id)
    val (engine, proxy) = f.proxied(short)
    val gate = new UnitGate
    val storage = f.storage(engine, w.config, f.limits, gate)
    val held = new HeldRequest
    val parked = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val calls = new java.util.concurrent.atomic.AtomicInteger
    gate.before = name => if (name == ClickHouseSearchFillWalk.RepairUnit) {
      calls.incrementAndGet()
      proxy.arm(FaultProxy.commit, Fault.Hold(held))
      (1 to 2).foreach(_ => proxy.arm(FaultProxy.commit, Fault.Pause(parked, release)))
    }
    val before = readIndex(w, id)
    val at = slots(f)
    // Only the head repair, whose block is lost, runs on the two-second storage. The walk's reads and its pieces run on
    // a walk of the store's ordinary limits, over a proxy that can hold one of its reads.
    val (ordinary, reads) = f.proxied()
    val reading = walk(w, on = Some(f.storage(ordinary, w.config)))
    val repairing = new ClickHouseSearchFillWalk(storage, w.catalog, None, Limit, SearchFill.Retries, SearchFill.RetryPause) {
      override def preflight(): Unit = reading.preflight()
      override def heads(after: Option[UUID], limit: Int): List[(SearchFill.Source, Boolean)] = reading.heads(after, limit)
      override def unsafeLineages(): Long = reading.unsafeLineages()
      override def pieces(after: Option[UUID], limit: Int): List[(UUID, PieceDecision)] = reading.pieces(after, limit)
      override def piece(id: UUID): PieceDecision = reading.piece(id)
      override def installPieces(id: UUID): PiecesFill.Outcome = reading.installPieces(id)
    }
    // With `delayed`, the walk's first data read before its repair is held longer than the short unit lasts.
    val slow = if (delayed) slowRead(reads) else () => true
    val (_, result) = UploadHooks.started("walk-late-detach")(run(repairing, ArrayBuffer.empty[String]))
    try {
      ClickHouseFixture.arriving(held.arrived, result, munitTimeout)
      ClickHouseFixture.arriving(parked, result, munitTimeout)
      val lost = intercept[RuntimeException](ClickHouseFixture.ended(result, munitTimeout))
      assertEquals(StorageFailure.classOf(lost), Some(StorageFailureClass.OutcomeUnknown))
      assertEquals(calls.get(), 1)
      assertEquals(slots(f), at)
      assertEquals(readIndex(w, id), before)
      held.release()
      val after = readIndex(w, id)
      assertEquals((after._1.life, after._2.life), (Incarnation(before._1.life.epoch + 1L, false), Incarnation(before._2.life.epoch + 1L, false)))
      assertEquals(slots(f), at + 1L)
      assert(run(walk(w), ArrayBuffer.empty[String]))
      assertEquals(slots(f), at + 1L)
      assert(slow(), "a read of the walk was held longer than the short unit lasts")
    } finally { held.abandon(); release.countDown() }
  }
}
