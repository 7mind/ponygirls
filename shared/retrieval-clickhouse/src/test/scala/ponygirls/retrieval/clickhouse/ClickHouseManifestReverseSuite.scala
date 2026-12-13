package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import io.circe.Json
import io.circe.syntax.*
import java.util.concurrent.atomic.AtomicReference
import ponygirls.clickhouse.*
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures
import ponygirls.retrieval.lexical.LexicalRule

private object ReverseFixture {
  def index(namespace: String): ClickHouseRetrieval = new ClickHouseRetrieval(namespace, None, 1, None, RetrievalLayout.Manifest)
  def engine(db: TestDatabase, index: ClickHouseRetrieval): cats.effect.Resource[IO, ClickHouseEngine] =
    Engines.engine(db, Engines.Units).evalTap(_.createTables(index.tables))
  val Authority = Some(ManifestAuthority("manifest reverse", None))
  val Metadata = ManifestDescription(Vector.empty, Set.empty, eligible = true, archived = false, None)
  final class Keys(index: ClickHouseRetrieval, view: ReadView) extends ManifestState(index, view) {
    def sourceKey(source: String): String = key(source)
    def range(t: StageToken, first: Int): String = rangeKey(t, first)
    def stageAddress(t: StageToken): String = stageKey(t)
    def description(t: DescriptionToken): String = descriptionKey(t)
    def version(t: StageToken): String = versionKey(t.source, t.incarnation, t.version)
  }
  final class Store(engine: ClickHouseEngine, index: ClickHouseRetrieval) {
    def write[A](f: RetrievalUnit => A): A = index.units(engine).unit(f).unsafeRunSync()
    def read[A](f: ReadView => A): A = engine.read(f).unsafeRunSync()
    def raw[A](f: WriteView => A): A = engine.write(f).unsafeRunSync()
    def create(source: String): Incarnation = write(_.createIncarnation(source, Incarnation.Initial)(true))
    def begin(source: String, life: Incarnation, version: String, pieces: Vector[InputChunk]): (StageToken, DescriptionToken, StageProgress) = write { u =>
      val current = u.manifestHead(source)
      val description = u.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install(version, current, Set.empty), version,
        Metadata, 0))
      val progress = pieces.foldLeft(StageProgress.Empty)((p, c) => StageProgress.append(p, c, None))
      val token = u.beginStage(StageSpec(source, life, version, current, Authority.get, LexicalRule.id, ManifestMode.WordsOnly, pieces.size,
        description, Set.empty, None, None, progress.digest, None))(Authority)
      (token, description, progress)
    }
    def install(source: String, life: Incarnation, version: String, pieces: Vector[InputChunk]): (StageToken, ManifestPin) = {
      val (token, _, progress) = begin(source, life, version, pieces)
      if (pieces.nonEmpty) write(_.stagePart(token, StagePart.Chunks(0, pieces, Vector.fill(pieces.size)(None)))(Authority))
      write(_.sealStage(token, progress, 0)(Authority))
      token -> write(_.installStage(token)(Authority))
    }
  }
}

final class ClickHouseManifestReverseSuite extends ServerSuite {
  import ClickHouseManifestReverse.*
  import ManifestRows.*
  import ManifestWire.{get, given}
  import ReverseFixture.*

  private def refusal(reason: UnavailableReason)(work: => Any): Unit =
    assertEquals(intercept[RetrievalError](work).reason, Some(reason))

  store.test("exclusive life pages keep headless and non-live fences, including the caller overlay") { db =>
    val main = index("life/ø")
    val other = index("life/øx")
    engine(db, main).use { eng => IO.blocking {
      val local = new Store(eng, main)
      val installed = "installed"
      val headless = "ø/headless"
      val removed = "removed"
      val onlyHead = local.create(installed)
      local.install(installed, onlyHead, "head", Vector.empty)
      val withoutHead = local.create(headless)
      val beforePurge = local.create(removed)
      local.write(_.purgeManifest(removed, beforePurge))
      new Store(eng, other).create("foreign")
      local.read { view =>
        val ordinary = main.reads(view)
        assertEquals(ordinary.manifestRecords(None, 8).map(_.source), List(installed))
        assertEquals(ordinary.incarnation("unknown"), Incarnation.Initial)
        val first = pageLives(view, main, None, 1, MaxPageBytes)
        val second = pageLives(view, main, first.next, 1, MaxPageBytes)
        val last = pageLives(view, main, second.next, 1, MaxPageBytes)
        assertEquals((first.rows ++ second.rows ++ last.rows), Vector(LifeRow(installed, onlyHead), LifeRow(headless, withoutHead),
          LifeRow(removed, Incarnation(beforePurge.epoch + 1, live = false))).sortBy(r => Names.base64(r.source)))
        assertEquals(last.next, None)
        assertEquals(intercept[RetrievalError](pageLives(view, other, first.next, 1, MaxPageBytes)).code, "invalid")
      }
      local.raw { view =>
        main.on(view).createIncarnation("overlay", Incarnation.Initial)(true)
        assertEquals(pageLives(view, main, None, 8, MaxPageBytes).rows.map(_.source).toSet, Set(installed, headless, removed, "overlay"))
      }
    }}.unsafeRunSync()
  }

  store.test("reverse reads refuse the same incompatible namespace binding as serving reads") { db =>
    val main = index("incompatible-binding")
    val source = "session"
    engine(db, main).use { eng => IO.blocking {
      val local = new Store(eng, main)
      assertEquals(local.read(pageLives(_, main, None, 1, MaxPageBytes)).rows, Vector.empty)
      val life = local.create(source)
      val (_, pin) = local.install(source, life, "installed", Vector.empty)
      local.begin(source, life, "preparing", Vector.empty)
      local.raw { view =>
        def refuses(): Unit = {
          val serving = intercept[RetrievalError](main.reads(view).incarnation(source))
          assertEquals(serving.code, "config")
          assertEquals(intercept[RetrievalError](pageLives(view, main, None, 1, MaxPageBytes)).code, serving.code)
          assertEquals(intercept[RetrievalError](probeRangeEnd(view, main, source, life, pin)).code, serving.code)
          assertEquals(intercept[RetrievalError](openStage(view, main, source, life, "preparing")).code, serving.code)
        }
        val rule = view.get(Names.Rule, main.namespaceKey).get
        view.put(rule.copy(body = "incompatible"))
        refuses()
        view.delete(rule.kind, rule.key)
        refuses()
      }
    }}.unsafeRunSync()
  }

  store.test("malformed life keys or flags refuse the page instead of synthesizing a fence") { db =>
    val main = index("life-bindings")
    engine(db, main).use { eng => IO.blocking {
      val local = new Store(eng, main)
      val source = "a"
      local.create(source)
      val good = local.read { view => view.get(Life, new Keys(main, view).sourceKey(source)).get }
      val aliases = Vector(good.copy(key = good.key + "=="), good.copy(columns = good.columns.copy(n2 = 2L)),
        good.copy(columns = good.columns.copy(n1 = -1L)))
      aliases.foreach { malformed =>
        local.raw(_.put(malformed))
        refusal(UnavailableReason.Incomplete)(local.read(pageLives(_, main, None, 8, MaxPageBytes)))
        local.raw { view => view.delete(Life, malformed.key); view.put(good) }
      }
      assertEquals(local.read(pageLives(_, main, None, 8, MaxPageBytes)).rows.map(_.source), Vector(source))
    }}.unsafeRunSync()
  }

  store.test("the current pin's declared prefix still samples when an exact-root tail was planted") { db =>
    val main = index("range-end")
    val piece = InputChunk("one", "alpha", ControlledFixtures.provenance)
    val source = "session"
    engine(db, main).use { eng => IO.blocking {
      val local = new Store(eng, main)
      val life = local.create(source)
      val (token, pin) = local.install(source, life, "one", Vector(piece))
      val (neighbor, _, _) = local.begin(source, life, "adjacent", Vector(piece))
      val count = local.read(main.reads(_).manifestRecords(None, 1).head.chunkCount)
      val samples = local.read(main.reads(_).manifestPieces(source, pin, 0, count))
      val (tail, wrongRoot) = local.read { view =>
        val keys = new Keys(main, view)
        val original = view.get(Range, keys.range(token, 0)).get
        val size = original.columns.copy(n1 = count.toLong)
        val end = StageProgress.append(get[StageProgress](original, "progress"), piece, None)
        val body = Bodies.parse(original).deepMerge(Json.obj("progress" -> end.asJson))
        val target = original.copy(key = keys.range(token, count), body = body.noSpaces, columns = size)
        val adjacent = target.copy(key = keys.range(neighbor, count),
          body = body.deepMerge(Json.obj("root" -> neighbor.id.asJson)).noSpaces)
        target -> adjacent
      }
      def probe = local.read(probeRangeEnd(_, main, source, life, pin))
      local.raw(_.put(wrongRoot))
      assertEquals(probe, None)
      local.raw(_.put(tail.copy(columns = tail.columns.copy(n1 = 0L))))
      refusal(UnavailableReason.Incomplete)(probe)
      local.raw(_.put(tail))
      assertEquals(local.read(main.reads(_).manifestPieces(source, pin, 0, count)), samples)
      assertEquals(probe, Some(RangeTail(count, 1)))
      val (_, installed) = local.install(source, life, "next", Vector.empty)
      assertEquals(intercept[RetrievalError](probe).code, "conflict")
      assertEquals(local.read(probeRangeEnd(_, main, source, life, installed)), None)
    }}.unsafeRunSync()
  }

  store.test("logical coordinates recover the committed attempt and assigned revision after a fresh engine opens") { db =>
    val namespace = "resume"
    val main = index(namespace)
    val source = "session"
    val version = "attempt-a"
    val (life, token, revision, competing) = engine(db, main).use { eng => IO.blocking {
      val local = new Store(eng, main)
      val life = local.create(source)
      val (token, description, _) = local.begin(source, life, version, Vector.empty)
      val (later, _, _) = local.begin(source, life, "zz-competing", Vector.empty)
      val revision = local.read { view => get[String](view.get(Description, new Keys(main, view).description(description)).get, "revision") }
      (life, token, revision, later)
    }}.unsafeRunSync()
    val reopened = index(namespace)
    engine(db, reopened).use { eng => IO.blocking {
      val local = new Store(eng, reopened)
      def recover(logical: String) = local.read(openStage(_, reopened, source, life, logical))
      assertEquals(recover("unknown"), None)
      val expected = Some(OpenStage(token, revision))
      assertEquals(recover(version), expected)
      assert(local.write(_.sealStage(token, StageProgress.Empty, 0)(Authority)).sealedVersion)
      assertEquals(recover(version), expected)
      val pin = local.write(_.installStage(token)(Authority))
      assertEquals(local.read(reopened.reads(_).manifestHead(source)), Some(ManifestHead(pin, revision)))
      assertEquals(recover(version), None)
      local.write(_.abandonStage(competing))
      assertEquals(recover("zz-competing"), None)
    }}.unsafeRunSync()
  }

  store.test("an inconsistent latest or description backlink is not an ordinary absence") { db =>
    val main = index("resume-corrupt")
    val source = "session"
    val version = "left"
    engine(db, main).use { eng => IO.blocking {
      val local = new Store(eng, main)
      val life = local.create(source)
      val (token, description, _) = local.begin(source, life, version, Vector.empty)
      val (other, _, _) = local.begin(source, life, "right", Vector.empty)
      val (link, root) = local.read { view =>
        val keys = new Keys(main, view)
        (view.get(Version, keys.version(token)).get, view.get(Description, keys.description(description)).get)
      }
      def recover = local.read(openStage(_, main, source, life, version))
      def replace(row: Row, field: String, value: Json): Row = row.copy(body = Bodies.parse(row).deepMerge(Json.obj(field -> value)).noSpaces)
      local.raw(_.put(replace(link, "latest", other.asJson)))
      refusal(UnavailableReason.Incomplete)(recover)
      local.raw { view => view.put(link); view.put(replace(root, "assigned", other.asJson)) }
      refusal(UnavailableReason.Incomplete)(recover)
      local.raw(_.put(root))
      assertEquals(recover.map(_.token), Some(token))
    }}.unsafeRunSync()
  }

  store.test("a planted installed flag cannot hide a still-live uninstalled attempt") { db =>
    val main = index("installed-flag")
    val source = "session"
    val version = "attempt"
    engine(db, main).use { eng => IO.blocking {
      val local = new Store(eng, main)
      val life = local.create(source)
      val (token, _, _) = local.begin(source, life, version, Vector.empty)
      assertEquals(local.read(main.reads(_).manifestHead(source)), None)
      local.raw { view =>
        val row = view.get(Version, new Keys(main, view).version(token)).get
        view.put(row.copy(body = Bodies.parse(row).deepMerge(Json.obj("installed" -> true.asJson)).noSpaces))
      }
      refusal(UnavailableReason.Incomplete)(local.read(openStage(_, main, source, life, version)))
    }}.unsafeRunSync()
  }

  store.test("a planted installed latest id cannot contradict the current head of that version") { db =>
    val main = index("installed-latest")
    val source = "session"
    val version = "installed"
    engine(db, main).use { eng => IO.blocking {
      val local = new Store(eng, main)
      val life = local.create(source)
      val (token, pin) = local.install(source, life, version, Vector.empty)
      val original = local.raw { view =>
        val row = view.get(Version, new Keys(main, view).version(token)).get
        val other = token.copy(id = "nonmatching-id")
        view.put(row.copy(body = Bodies.parse(row).deepMerge(Json.obj("latest" -> other.asJson)).noSpaces))
        row
      }
      def recover = local.read(openStage(_, main, source, life, version))
      assertEquals(local.read(main.reads(_).manifestHead(source)).map(_.pin), Some(pin))
      refusal(UnavailableReason.Incomplete)(recover)
      local.raw(_.put(original))
      local.install(source, life, "replacement", Vector.empty)
      assertEquals(recover, None)
      def oldStage = local.read(view => view.get(Stage, new Keys(main, view).stageAddress(token)))
      assert(oldStage.nonEmpty)
      val checkpoint = local.read(main.reads(_).collectionCheckpoint)
      val collection = Iterator.iterate(local.write(_.collectManifest(checkpoint)))(step => local.write(_.collectManifest(step.next)))
      assert(collection.take(8).exists(step => !step.progressed))
      assertEquals(oldStage, None)
      assertEquals(recover, None)
    }}.unsafeRunSync()
  }

  store.test("a priced life cut keeps the next row and an unanswerable first row refuses without mutation") { db =>
    val main = index("priced")
    engine(db, main).use { eng => IO.blocking {
      val local = new Store(eng, main)
      local.create("a" * RetrievalChecks.MaxSourceIdBytes)
      local.create("b" * RetrievalChecks.MaxSourceIdBytes)
      val opened = local.read(pageLives(_, main, None, 1, MaxPageBytes))
      val cut = local.read(pageLives(_, main, None, 2, opened.nativeBytes))
      assertEquals(cut.rows, opened.rows)
      assertEquals(local.read(pageLives(_, main, cut.next, 1, MaxPageBytes)).rows.map(_.source.head), Vector('b'))
      val original = Planted.headers(db)
      refusal(UnavailableReason.CapacityExceeded)(local.read(pageLives(_, main, None, 2, opened.nativeBytes - 1)))
      assertEquals(Planted.headers(db), original)
      assertEquals(local.read(pageLives(_, main, None, 2, MaxPageBytes)).rows.map(_.source.head), Vector('a', 'b'))
    }}.unsafeRunSync()
  }
}

/** Owned-server envelope measurement, not a lane case. The server's HTTP summary measures physical work, and
  * the wire's answer body counts JSONEachRow bytes independently of the adapter's admission charge. */
object MeasureManifestReverse {
  import ClickHouseManifestReverse.*
  import ReverseFixture.*

  private final class Meter(under: Wire) extends Wire {
    val last = new AtomicReference[Option[WireAnswer]](None)
    def send(request: WireRequest): WireAnswer = {
      val answer = under.send(request)
      if (request.query.contains("param_snapshot_kind_0" -> ManifestRows.Life)) last.set(Some(answer))
      answer
    }
    def describe(label: String): Unit = {
      val answer = last.get().get
      println(s"$label http=${answer.status} code=${answer.exceptionCode} responseBytes=${answer.body.length} summary=${answer.summary}")
    }
  }

  def main(args: Array[String]): Unit = {
    require(args.isEmpty, "measure the fixed life page and physical prefix")
    val db = new TestDatabase(OwnedServer.required)
    try {
      val meter = new Meter(db.wire())
      val measured = index("meter")
      Engines.over(db, Engines.Units, meter).use { eng => IO.blocking {
        val local = new Store(eng, measured)
        def plant(index: ClickHouseRetrieval, sources: Iterable[String], epoch: Long): Unit = local.raw { view =>
          if (epoch == 0L) index.on(view).createIncarnation(sources.head, Incarnation.Initial)(true)
          val keys = new Keys(index, view)
          sources.foreach(source => view.put(Row(ManifestRows.Life, keys.sourceKey(source), "", Columns.empty.copy(n1 = epoch, n2 = 1L))))
        }
        val rowBytes = MaxPageBytes / MaxPageRows
        val overhead = ManifestWire.BlockRowOverhead + ManifestRows.Life.length + measured.statements.prefix.length
        val width = (1 to RetrievalChecks.MaxSourceIdBytes).find(n => overhead + Names.base64("x" * n).length == rowBytes).get
        val wide = Vector.tabulate(MaxPageRows)(n => ManifestWire.digit(n).padTo(width, 'x'))
        plant(measured, wide, 0L)
        val page = local.read(pageLives(_, measured, None, MaxPageRows, MaxPageBytes))
        assert(page.rows.map(_.source).toSet == wide.toSet && page.nativeBytes == MaxPageBytes && page.next.isEmpty)
        meter.describe(s"page rows=${page.rows.size} chargedBytes=${page.nativeBytes}")
        val prefix = index("physical")
        val count = MaxPhysicalRows - 1024 // leave room for a boundary granule's rows from the other namespace
        plant(prefix, (0 until count).map(ManifestWire.digit), 0L)
        val one = local.read(pageLives(_, prefix, None, 1, MaxPageBytes))
        assert(one.rows.size == 1 && one.next.nonEmpty)
        meter.describe(s"physical pass liveRows=$count")
        // Keep the live population fixed; the extra work is from retained versions, not a larger answer.
        plant(prefix, (0 to MaxPhysicalRows - count).map(ManifestWire.digit), 1L)
        val before = Planted.headers(db)
        val over = try {
          local.read(pageLives(_, prefix, None, 1, MaxPageBytes))
          None
        } catch { case e: RetrievalError => e.reason }
        assert(over.contains(UnavailableReason.CapacityExceeded) && Planted.headers(db) == before)
        meter.describe(s"physical refusal liveRows=$count retainedRows=${MaxPhysicalRows + 1}")
      }}.unsafeRunSync()
    } finally db.close()
  }
}
