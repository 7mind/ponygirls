package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import io.circe.Json
import io.circe.syntax.*
import java.util.concurrent.atomic.{AtomicBoolean, AtomicLong}
import ponygirls.clickhouse.*
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.*

/** Range rows as a stage's physical partition stores them. The first cases show what the readers that exist before
  * the evidence reader cannot see: the stored rows are read back by a statement of the test's own, not by a reader of
  * the library. The rest plant damage through typed fixture operations in the stored form of the store. */
final class ClickHouseManifestRangeEvidenceSuite extends ServerSuite {
  import ClickHouseManifestRangeEvidence.*
  import ManifestRows.*
  import ManifestWire.given
  import ReverseFixture.*

  private val Source = "session"
  private def chunk(n: Int): InputChunk = InputChunk(s"id-$n", s"alpha $n", ControlledFixtures.provenance)
  private val Wide = PageRequest(MaxPageRows, MaxPageBytes)
  private def one(rows: Int) = PageRequest(rows, MaxPageBytes)

  private def refused(reason: UnavailableReason)(work: => Any): Unit = assertEquals(intercept[RetrievalError](work).reason, Some(reason))
  private def coded(code: String)(work: => Any): Unit = assertEquals(intercept[RetrievalError](work).code, code)

  /** A stage that appends one range per part, sealed and installed through the writer. */
  private def stage(local: Store, source: String, life: Incarnation, version: String, parts: Vector[Vector[InputChunk]]): (StageToken, ManifestPin) = {
    val pieces = parts.flatten
    val (token, _, _) = local.begin(source, life, version, pieces)
    var progress = StageProgress.Empty
    parts.foreach { part =>
      progress = local.write(_.stagePart(token, StagePart.Chunks(progress.next, part, Vector.fill(part.size)(None)))(Authority))
    }
    var sealing = SealProgress(0, false)
    while (!sealing.sealedVersion) {
      val next = local.write(_.sealStage(token, progress, sealing.checked)(Authority))
      assert(next.sealedVersion || next.checked > sealing.checked)
      sealing = next
    }
    token -> local.write(_.installStage(token)(Authority))
  }

  /** A stage whose first `carried` pieces are those of `parent` from `parentFirst`, then the `fresh` ones. */
  private def child(local: Store, source: String, life: Incarnation, version: String, parent: ManifestPin, inherited: Vector[InputChunk],
      parentFirst: Int, fresh: Vector[InputChunk]): (StageToken, ManifestPin) = {
    val pieces = inherited ++ fresh
    val token = local.write { u =>
      val current = u.manifestHead(source)
      val description = u.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install(version, current, Set.empty), version, Metadata, 0))
      val progress = pieces.foldLeft(StageProgress.Empty)((p, c) => StageProgress.append(p, c, None))
      u.beginStage(StageSpec(source, life, version, current, Authority.get, LexicalRule.id, ManifestMode.WordsOnly, pieces.size,
        description, Set.empty, None, Some(parent), progress.digest, None))(Authority)
    }
    val carried = local.write(_.stagePart(token, StagePart.Carried(0, inherited.size, parentFirst))(Authority))
    val full = local.write(_.stagePart(token, StagePart.Chunks(carried.next, fresh, Vector.fill(fresh.size)(None)))(Authority))
    var sealing = SealProgress(0, false)
    while (!sealing.sealedVersion) {
      val next = local.write(_.sealStage(token, full, sealing.checked)(Authority))
      assert(next.sealedVersion || next.checked > sealing.checked)
      sealing = next
    }
    token -> local.write(_.installStage(token)(Authority))
  }

  /** What `control` holds for the stage's ranges: the newest version of every key, no row the server deleted. */
  private def stored(db: TestDatabase, local: Store, token: StageToken): Vector[(String, Long, Long)] = {
    val prefix = local.read(view => ClickHouseManifestRangeEvidence.prefix(view, index(token.namespace), token))
    assert(prefix.forall(c => c.isLetterOrDigit || "/-_".contains(c)))
    db.rows(s"""SELECT key, argMax(n1, seq) AS n1, argMax(n2, seq) AS n2 FROM control
      |WHERE kind = '$Range' AND startsWith(key, '$prefix') GROUP BY key HAVING argMax(deleted, seq) = 0 ORDER BY key""".stripMargin)
      .map(r => (r.text("key").stripPrefix(prefix), r.whole("n1"), r.whole("n2")))
  }
  private def digits(first: Long, count: Long): (String, Long, Long) = (ManifestWire.digit(first.toInt), first, count)

  private def shape(page: RangePage): Vector[(Int, Int, Int)] = page.ranges.map(r => (r.first, r.count, r.offset))
  /** Every page to the empty one: the page sizes and the ranges. */
  private def walk(local: Store, main: ClickHouseRetrieval, token: StageToken, rows: Int): (Vector[Int], Vector[(Int, Int, Int)]) = {
    val sizes = Vector.newBuilder[Int]
    val all = Vector.newBuilder[(Int, Int, Int)]
    var after = Option.empty[RangePosition]
    var done = false
    while (!done) {
      val page = local.read(ranges(_, main, token, after, one(rows)))
      sizes += page.ranges.size
      all ++= shape(page)
      after = page.next.orElse(after)
      done = page.end
    }
    sizes.result() -> all.result()
  }
  private def row(local: Store, kind: String, address: String): Row = local.read(_.get(kind, address).get)
  private def replace(row: Row, fields: (String, Json)*): Row = row.copy(body = Bodies.parse(row).deepMerge(Json.obj(fields*)).noSpaces)

  store.test("a clean end probe and a leading sample do not enumerate a second start inside the count") { db =>
    val main = index("range-overlap")
    engine(db, main).use { eng => IO.blocking {
      val local = new Store(eng, main)
      val life = local.create(Source)
      val pieces = Vector(chunk(0), chunk(1))
      val (token, pin) = stage(local, Source, life, "overlap", Vector(pieces))
      val original = local.read { view => view.get(Range, new Keys(main, view).range(token, 0)).get }
      val address = local.read(view => new Keys(main, view).range(token, 1))
      val inside = original.copy(key = address, columns = original.columns.copy(n1 = 1L, n2 = 1L),
        body = Bodies.parse(original).deepMerge(Json.obj("partFirst" -> 1.asJson)).noSpaces)
      local.raw(_.put(inside))
      assertEquals(stored(db, local, token), Vector(digits(0, 2), digits(1, 1)))
      local.read { view =>
        assertEquals(main.reads(view).manifestPieces(Source, pin, 0, 1).map(_.chunkId), Vector(pieces.head.id))
        assertEquals(ClickHouseManifestReverse.probeRangeEnd(view, main, Source, life, pin), None)
        val page = ranges(view, main, token, None, Wide)
        assertEquals(shape(page), Vector((0, 2, 0), (1, 1, 1)))
        assert(page.ranges.head.end > page.ranges(1).first) // the overlap, in the evidence
      }
    }}.unsafeRunSync()
  }

  store.test("an interior range that is gone and two rows beyond the count are listed, never skipped") { db =>
    val main = index("range-gap")
    engine(db, main).use { eng => IO.blocking {
      val local = new Store(eng, main)
      val life = local.create(Source)
      val (token, pin) = stage(local, Source, life, "gap", Vector.tabulate(3)(n => Vector(chunk(n))))
      assertEquals(stored(db, local, token).map(_._2), Vector(0L, 1L, 2L))
      local.raw(view => view.delete(Range, new Keys(main, view).range(token, 1)))
      assertEquals(stored(db, local, token).map(_._2), Vector(0L, 2L))
      local.read { view =>
        assertEquals(main.reads(view).manifestPieces(Source, pin, 0, 1).map(_.chunkId), Vector("id-0"))
        assertEquals(ClickHouseManifestReverse.probeRangeEnd(view, main, Source, life, pin), None)
      }
      assertEquals(walk(local, main, token, 1), (Vector(1, 1, 0), Vector((0, 1, 0), (2, 1, 0))))
      val original = row(local, Range, local.read(view => new Keys(main, view).range(token, 0)))
      val extra = local.read { view =>
        val keys = new Keys(main, view)
        Vector(3, 4).map(n => original.copy(key = keys.range(token, n), columns = original.columns.copy(n1 = n.toLong)))
      }
      extra.foreach(r => local.raw(_.put(r)))
      assertEquals(stored(db, local, token).map(_._2), Vector(0L, 2L, 3L, 4L))
      assertEquals(local.read(ClickHouseManifestReverse.probeRangeEnd(_, main, Source, life, pin)), Some(ClickHouseManifestReverse.RangeTail(3, 1)))
      assertEquals(walk(local, main, token, 2), (Vector(2, 2, 0), Vector((0, 1, 0), (2, 1, 0), (3, 1, 0), (4, 1, 0))))
    }}.unsafeRunSync()
  }

  store.test("ordinary, carried and held stages page in physical order and end only with an empty page") { db =>
    val main = index("range-pages")
    val held = index("range-held")
    val engineA = engine(db, main)
    engineA.use { eng => IO.blocking {
      val local = new Store(eng, main)
      val life = local.create(Source)
      val common = Vector.tabulate(6)(chunk)
      val (parent, pin) = stage(local, Source, life, "parent", Vector(common.slice(0, 2), common.slice(2, 3), common.slice(3, 6)))
      assertEquals(stored(db, local, parent), Vector(digits(0, 2), digits(2, 1), digits(3, 3)))
      val whole = local.read(ranges(_, main, parent, None, Wide))
      assertEquals(shape(whole), Vector((0, 2, 0), (2, 1, 0), (3, 3, 0)))
      assertEquals(whole.head.pin, pin)
      assertEquals(walk(local, main, parent, 2), (Vector(2, 1, 0), shape(whole)))
      assertEquals(walk(local, main, parent, 1)._1, Vector(1, 1, 1, 0))
      // A page that ends exactly at the last range is not the end: the next call says so.
      val last = local.read(ranges(_, main, parent, None, one(3)))
      assertEquals(last.ranges.size, 3)
      assert(!last.end && local.read(ranges(_, main, parent, last.next, Wide)).end)

      // The caller's own overlay is part of the snapshot, and no cursor holds one.
      local.raw { view =>
        val first = ranges(view, main, parent, None, one(1))
        val original = view.get(Range, new Keys(main, view).range(parent, 3)).get
        view.put(original.copy(key = new Keys(main, view).range(parent, 6), columns = original.columns.copy(n1 = 6L, n2 = 1L)))
        assertEquals(shape(ranges(view, main, parent, first.next, Wide)), Vector((2, 1, 0), (3, 3, 0), (6, 1, 0)))
      }
      assertEquals(walk(local, main, parent, 8)._2.last, (6, 1, 0))


      // Slots 1 to 3 of the parent carried, then one fresh piece: a carried range keeps the offset it points at.
      val (carried, _) = child(local, Source, life, "child", pin, common.slice(1, 4), 1, Vector(chunk(9)))
      assertEquals(stored(db, local, carried), Vector(digits(0, 1), digits(1, 1), digits(2, 1), digits(3, 1)))
      assertEquals(walk(local, main, carried, 3), (Vector(3, 1, 0), Vector((0, 1, 1), (1, 1, 0), (2, 1, 0), (3, 1, 0))))

    }}.unsafeRunSync()

    // A held restore: its ranges are the same rows, its pieces' vectors are not read.
    val mode: ManifestMode.Vectors = ManifestMode.Vectors(ControlledFixtures.profile, ManifestVectorForm.Float32)
    val data = Vector(RestorePiece(chunk(0), HeldOrdinal.Legacy(None), Some(ControlledFixtures.vector)),
      RestorePiece(chunk(1), HeldOrdinal.Legacy(Some(Int.MaxValue)), Some(ControlledFixtures.vector)))
    engine(db, held).use { eng => IO.blocking {
      val local = new Store(eng, held)
      val life = local.create(Source)
      val progress = data.foldLeft(StageProgress.Empty)(HeldProgress.append)
      val head = HeldPublication("legacy", "source", Incarnation(4L, true), ManifestPin("exported", "immutable-pin"), Set("owner"), Some("owner"),
        LexicalRule.id, mode, progress.next, progress.digest)
      val spec = local.write { u =>
        val current = u.manifestHead(Source)
        val description = u.beginDescription(DescriptionSpec(Source, life, DescriptionTarget.Install("retained", current, Set("owner")), "retained", Metadata, 0))
        RestoreSpec(StageSpec(Source, life, "retained", current, Authority.get, LexicalRule.id, mode, progress.next, description,
          Set("owner"), Some("owner"), None, progress.digest, None), head, "signed-export")
      }
      val proof: HeldProof = _ == HeldAccess.Import(spec)
      val token = local.write(_.beginRestore(spec)(Authority, proof))
      var done = StageProgress.Empty
      data.zipWithIndex.foreach { (piece, n) => done = local.write(_.restorePart(token, RestorePart.Chunks(n, Vector(piece)))(Authority, proof)) }
      var sealing = SealProgress(0, false)
      while (!sealing.sealedVersion) {
        val next = local.write(_.sealRestore(token, done, sealing.checked)(Authority, proof))
        assert(next.sealedVersion || next.checked > sealing.checked)
        sealing = next
      }
      local.write(_.restore(token)(Authority, proof))
      assertEquals(stored(db, local, token.stage), Vector(digits(0, 1), digits(1, 1)))
      assertEquals(walk(local, held, token.stage, 1), (Vector(1, 1, 0), Vector((0, 1, 0), (1, 1, 0))))
    }}.unsafeRunSync()
  }

  store.test("a stage that declares no piece ends at its first page, and the end rebinds like any page") { db =>
    val main = index("range-empty")
    engine(db, main).use { eng => IO.blocking {
      val local = new Store(eng, main)
      val life = local.create(Source)
      val (token, pin) = stage(local, Source, life, "empty", Vector.empty)
      assertEquals(stored(db, local, token), Vector.empty)
      val first = local.read(ranges(_, main, token, None, Wide))
      assert(first.end && first.next.isEmpty && first.head.pin == pin)
      assertEquals(walk(local, main, token, 1), (Vector(0), Vector.empty))
      // A range planted under an empty count is not an empty stage: it is listed.
      val parts = stage(local, "other", local.create("other"), "other", Vector(Vector(chunk(0))))
      val source = row(local, Range, local.read(view => new Keys(main, view).range(parts._1, 0)))
      val planted = source.copy(key = local.read(view => new Keys(main, view).range(token, 0)))
      local.raw(_.put(planted))
      refused(UnavailableReason.Incomplete)(local.read(ranges(_, main, token, None, Wide))) // another stage's root is not this stage's
      local.raw(_.put(replace(planted, "root" -> token.id.asJson)))
      assertEquals(shape(local.read(ranges(_, main, token, None, Wide))), Vector((0, 1, 0)))
      // The end of a followed cursor rebinds: a replaced token is a conflict, not the old token's end.
      val listed = local.read(ranges(_, main, token, None, Wide))
      assert(local.read(ranges(_, main, token, listed.next, Wide)).end)
      stage(local, Source, life, "later", Vector.empty)
      coded("conflict")(local.read(ranges(_, main, token, listed.next, Wide)))
      coded("conflict")(local.read(ranges(_, main, token, None, Wide)))
    }}.unsafeRunSync()
  }

  store.test("a malformed range or a stage that does not name its installation refuses at the page it is on") { db =>
    val main = index("range-malformed")
    val neighbour = index("range-malformed-x")
    engine(db, main).use { eng => IO.blocking {
      val local = new Store(eng, main)
      val life = local.create(Source)
      val (token, _) = stage(local, Source, life, "damage", Vector.tabulate(3)(n => Vector(chunk(n))))
      val other = new Store(eng, neighbour)
      val (foreign, _) = stage(other, Source, other.create(Source), "neighbour", Vector.tabulate(3)(n => Vector(chunk(n))))
      val (address, good) = local.read { view =>
        val key = new Keys(main, view).range(token, 1)
        key -> view.get(Range, key).get
      }
      // The pages before the damaged row are clean, the page that holds it refuses, whatever the row limit.
      val mutants: Vector[(String, Row, Int)] = Vector(
        ("key disagrees with its first slot", good.copy(columns = good.columns.copy(n1 = 5L)), 1),
        ("zero count", good.copy(columns = good.columns.copy(n2 = 0L)), 1),
        ("count beyond a part", good.copy(columns = good.columns.copy(n2 = ManifestWire.PartPieces + 1L)), 1),
        ("another root", replace(good, "root" -> "another-root".asJson), 1),
        ("offset beyond a part", replace(good, "partFirst" -> ManifestWire.PartPieces.asJson), 1),
        ("body that is no document", good.copy(body = "not a document"), 1),
        ("a stray column", good.copy(columns = good.columns.copy(t1 = 1L)), 1),
        ("a key that is not canonical", good.copy(key = address + "x"), 2))
      mutants.foreach { (name, bad, clean) =>
        local.raw(_.put(bad))
        val seen = Vector.newBuilder[(Int, Int, Int)]
        var after = Option.empty[RangePosition]
        val failure = intercept[RetrievalError] {
          while (true) {
            val page = local.read(ranges(_, main, token, after, one(1)))
            assert(!page.end, name)
            seen ++= shape(page)
            after = page.next
          }
        }
        assertEquals(failure.reason, Some(UnavailableReason.Incomplete), name)
        assertEquals(seen.result(), Vector((0, 1, 0), (1, 1, 0)).take(clean), name)
        refused(UnavailableReason.Incomplete)(local.read(ranges(_, main, token, None, Wide)))
        assertEquals(shape(local.read(ranges(_, neighbour, foreign, None, Wide))).size, 3, name)
        if (bad.key != good.key) local.raw(_.delete(Range, bad.key))
        local.raw(_.put(good))
      }
      assertEquals(shape(local.read(ranges(_, main, token, None, Wide))).size, 3)

      // The installation's other rows must name the same stage.
      val keys = local.read { view => val k = new Keys(main, view); (k.version(token), k.stageAddress(token)) }
      val (version, attempt) = (row(local, Version, keys._1), row(local, Stage, keys._2))
      Vector[(String, Row, Row)](
        ("version not installed", replace(version, "installed" -> false.asJson), version),
        ("version names another stage", replace(version, "latest" -> token.copy(id = "another").asJson), version),
        ("stage retired", attempt.copy(columns = attempt.columns.copy(n1 = 1L)), attempt),
        ("stage not sealed", replace(attempt, "sealed" -> false.asJson), attempt)).foreach { (name, bad, restore) =>
        local.raw(_.put(bad))
        refused(UnavailableReason.Incomplete)(local.read(ranges(_, main, token, None, Wide)))
        local.raw(_.put(restore))
        assertEquals(shape(local.read(ranges(_, main, token, None, Wide))).size, 3, name)
      }
    }}.unsafeRunSync()
  }

  store.test("a position and a token are rebound on every call; bounds refuse whole; a deadline and a lost reply are typed") { db =>
    val main = index("range-rebind")
    val lost = new AtomicBoolean(false)
    val clock = new AtomicLong(0L)
    val wire = new Wire {
      private val under = db.wire()
      def send(request: WireRequest): WireAnswer = {
        if (lost.get() && request.query.contains("param_snapshot_kind_0" -> Range)) { clock.addAndGet(10.minutes.toNanos); throw WireLost(WireLost.Reason.Connection) }
        under.send(request)
      }
    }
    Engines.over(db, Engines.Units, wire).evalTap(_.createTables(main.tables)).use { eng => IO.blocking {
      val local = new Store(eng, main)
      val life = local.create(Source)
      val (token, pin) = stage(local, Source, life, "first", Vector.tabulate(3)(n => Vector(chunk(n))))
      val second = local.create("second")
      val (neighbour, _) = stage(local, "second", second, "first", Vector.tabulate(2)(n => Vector(chunk(n))))
      val opened = local.read(ranges(_, main, token, None, one(1)))
      val cursor = opened.next
      val foreignCursor = local.read(ranges(_, main, neighbour, None, one(1))).next
      val headers = Planted.headers(db)

      // Invalid requests: nothing in the store changes the answer.
      coded("invalid")(local.read(ranges(_, main, token, None, PageRequest(0, MaxPageBytes))))
      coded("invalid")(local.read(ranges(_, main, token, None, PageRequest(1, 0L))))
      coded("invalid")(local.read(ranges(_, main, token.copy(incarnation = Incarnation(life.epoch, live = false)), None, Wide)))
      coded("invalid")(local.read(ranges(_, main, token.copy(namespace = "elsewhere"), None, Wide)))
      coded("invalid")(local.read(ranges(_, index("range-rebind-x"), token, None, Wide)))
      coded("invalid")(local.read(ranges(_, main, token, foreignCursor, Wide)))
      coded("invalid")(local.read(ranges(_, main, neighbour, cursor, Wide)))

      // Capacity: one beyond a cap refuses whole; the exact reply fits and one byte less does not.
      refused(UnavailableReason.CapacityExceeded)(local.read(ranges(_, main, token, None, PageRequest(MaxPageRows + 1, MaxPageBytes))))
      refused(UnavailableReason.CapacityExceeded)(local.read(ranges(_, main, token, None, PageRequest(1, MaxPageBytes + 1))))
      val need = local.read { view =>
        val k = new Keys(main, view)
        val binding = Vector(Head -> k.sourceKey(Source), Life -> k.sourceKey(Source), Version -> k.version(token), Stage -> k.stageAddress(token))
        (binding ++ (0 to 2).map(n => Range -> k.range(token, n))).map((kind, key) => ManifestWire.blockCharge(view.get(kind, key).get)).sum
      }
      assertEquals(local.read(ranges(_, main, token, None, PageRequest(3, need))).ranges.size, 3)
      refused(UnavailableReason.CapacityExceeded)(local.read(ranges(_, main, token, None, PageRequest(3, need - 1))))
      refused(UnavailableReason.CapacityExceeded)(local.read(ranges(_, main, token, None, PageRequest(1, 64L))))
      refused(UnavailableReason.CapacityExceeded)(local.read(ClickHouseManifestRangeEvidence.ranges(_, main, token, None, Wide, Bounds(1, Production.physicalBytes))))
      refused(UnavailableReason.CapacityExceeded)(local.read(ClickHouseManifestRangeEvidence.ranges(_, main, token, None, Wide, Bounds(Production.physicalRows, 1L))))
      assertEquals(Planted.headers(db), headers)

      // Deadlines: a passed one before any statement, one that passes on the way, and a lost reply on either side.
      def within(limit: FiniteDuration, tick: Long) = {
        val now = new AtomicLong(0L)
        ReadDeadline.within(limit, () => now.getAndAdd(tick))
      }
      refused(UnavailableReason.DeadlineExceeded)(local.read(ranges(_, main, token, None, PageRequest(1, MaxPageBytes, within(1.milli, 1.second.toNanos)))))
      refused(UnavailableReason.DeadlineExceeded)(local.read(ranges(_, main, token, None, PageRequest(3, MaxPageBytes, within(1.hour, 20.minutes.toNanos)))))
      assertEquals(local.read(ranges(_, main, token, None, PageRequest(3, MaxPageBytes, within(1.hour, 1.milli.toNanos)))).ranges.size, 3)
      lost.set(true)
      val before = intercept[Throwable](local.read(ranges(_, main, token, None, PageRequest(3, MaxPageBytes, ReadDeadline.within(1.hour, () => clock.get())))))
      assert(!before.isInstanceOf[RetrievalError] && Engines.storeCode(before).nonEmpty, before.toString)
      refused(UnavailableReason.DeadlineExceeded)(local.read(ranges(_, main, token, None, PageRequest(3, MaxPageBytes, ReadDeadline.within(5.minutes, () => clock.get())))))
      lost.set(false)

      // A refreshed description is a new head under the same pin: the position is stale, a fresh read is not.
      local.write(u => u.describeManifest(Source, u.manifestHead(Source).get, Metadata.copy(audience = Set("reader"))))
      coded("conflict")(local.read(ranges(_, main, token, cursor, Wide)))
      val refreshed = local.read(ranges(_, main, token, None, Wide))
      assertEquals((refreshed.head.pin, refreshed.ranges.size), (pin, 3))
      assert(refreshed.head != opened.head)

      // A replacement installation: neither the old token's end nor its ranges answer for the new one.
      val (replacement, _) = stage(local, Source, life, "second", Vector.tabulate(2)(n => Vector(chunk(n))))
      coded("conflict")(local.read(ranges(_, main, token, refreshed.next, Wide)))
      coded("conflict")(local.read(ranges(_, main, token, None, Wide)))
      coded("invalid")(local.read(ranges(_, main, replacement, refreshed.next, Wide)))
      assertEquals(shape(local.read(ranges(_, main, replacement, None, Wide))), Vector((0, 1, 0), (1, 1, 0)))

      // The same version under another token, planted in the head: the old token is stale and the new one has no
      // installed version or sealed stage that names it.
      val head = row(local, Head, local.read(view => new Keys(main, view).sourceKey("second")))
      val clone = neighbour.copy(id = "planted-token")
      val replaced = replace(head, "head" -> Json.obj("pin" -> Json.obj("id" -> clone.id.asJson)), "token" -> clone.asJson, "id" -> clone.id.asJson,
        "generation" -> clone.id.asJson)
      local.raw(_.put(replaced))
      coded("conflict")(local.read(ranges(_, main, neighbour, foreignCursor, Wide)))
      refused(UnavailableReason.Incomplete)(local.read(ranges(_, main, clone, None, Wide)))
      coded("invalid")(local.read(ranges(_, main, clone, foreignCursor, Wide)))
    }}.unsafeRunSync()
  }
}
