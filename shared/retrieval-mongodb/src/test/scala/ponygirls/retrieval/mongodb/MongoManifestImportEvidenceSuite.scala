package ponygirls.retrieval.mongodb

import com.mongodb.client.MongoClients
import java.nio.file.{Files, Path}
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, ServerSuite, TestDatabase}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.{provenance, query}
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.retrieval.mongodb.MongoManifestImportEvidence.*
import ponygirls.retrieval.mongodb.MongoManifestReverse.{ByteBudget, FirstSlot, PageRequest, RowLimit, SlotCount}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** Evidence for an importer's readback on real stored documents. Every expectation about what the stored rows are
  * is read back through the fixture's own client, never through the readers under test. */
final class MongoManifestImportEvidenceSuite extends ServerSuite {
  private val Staged = MongoRetrieval.Staged
  private val Authority = ManifestAuthority("writer", None)
  private val Description = ManifestDescription(Vector.empty, Set("reader"), true, false, None)

  private def fixtureTest(name: String)(run: TestDatabase => Unit): Unit = database.test(name) { db =>
    timed(s"case '$name'")(run(db))
  }
  private def timed[A](name: String)(run: => A): A = {
    val load = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    val start = System.nanoTime()
    val result = run
    println(f"m9e $name%s ${(System.nanoTime() - start) / 1e9}%.3f s at load $load%s")
    result
  }

  private final class Fixture(db: TestDatabase, namespace: String = "evidence") {
    val store = db.store()
    def indexFor(name: String): MongoRetrieval = new MongoRetrieval(name, None, CandidatePolicy.candidatesPerLeg,
      None, RetrievalLimits.production, RetrievalLayout.Manifest)
    val index = indexFor(namespace)
    val keys = new StagedKeys(index.ns)
    MongoRetrieval.prepare(store)
    store.write(unit => MongoManifestNamespaceBinding.checkOrBind(unit, Vector(index)))

    def write[A](run: RetrievalUnit => A): A = store.write(unit => run(index.on(unit)))
    def forward[A](run: RetrievalReads => A): A = store.read(unit => run(index.reads(unit)))
    def put(rows: BsonDocument*): Unit = store.write(unit => rows.foreach(unit.in(Staged).put))
    /** The row as the fixture's own client reads it from the server. */
    def raw(key: String): BsonDocument = db.rows(Staged).find(_.getString("_id").getValue == key).get
    def physical(prefix: String): Vector[BsonDocument] = db.rows(Staged).filter(_.getString("_id").getValue.startsWith(prefix))
    def range(token: StageToken, first: Int, count: Int): BsonDocument =
      StagedDocuments.row(keys.range(token.id, first), "first" -> Doc.int(first), "count" -> Doc.int(count))
    /** Replaces every range row of the root by bare rows of these coordinates. */
    def setRanges(token: StageToken, ranges: (Int, Int)*): Unit = {
      val stale = physical(keys.ranges(token.id)).map(_.getString("_id").getValue)
      store.write { unit =>
        stale.foreach(unit.in(Staged).delete)
        ranges.foreach((first, count) => unit.in(Staged).put(range(token, first, count)))
      }
    }

    def install(source: String, version: String, sizes: Vector[Int] = Vector.empty, carry: Boolean = false,
        text: Int => String = _ => "alpha"): StageToken = {
      val current = forward(_.manifestHead(source))
      val incarnation = forward(_.incarnation(source)) match {
        case found if found.live => found
        case retired => write(_.createIncarnation(source, retired)(true))
      }
      val desc = write(_.beginDescription(DescriptionSpec(source, incarnation, DescriptionTarget.Install(version, current, Set.empty),
        version, Description, 0)))
      val chunks = Vector.tabulate(sizes.sum)(i => InputChunk(s"chunk-$i", text(i), provenance))
      val content = chunks.foldLeft(StageProgress.Empty)(StageProgress.append(_, _, None))
      val spec = StageSpec(source, incarnation, version, current, Authority, LexicalRule.id, ManifestMode.WordsOnly,
        content.next, desc, Set.empty, None, Option.when(carry)(current.get.pin), content.digest, None)
      val token = write(_.beginStage(spec)(Some(Authority)))
      var first = 0
      sizes.foreach { count =>
        val next = first + count
        val part = if (carry) StagePart.Carried(first, count, first)
          else StagePart.Chunks(first, chunks.slice(first, next), Vector.fill(count)(None))
        write(_.stagePart(token, part)(Some(Authority)))
        first = next
      }
      var seal = SealProgress(0, false)
      (0 until math.max(1, sizes.size)).iterator.takeWhile(_ => !seal.sealedVersion).foreach { _ =>
        seal = write(_.sealStage(token, content, seal.checked)(Some(Authority)))
      }
      assert(seal.sealedVersion)
      assertEquals(write(_.installStage(token)(Some(Authority))), ManifestPin(version, token.id))
      token
    }
  }

  private def sources(records: List[ManifestRecord]): List[String] = records.map(_.source)

  fixtureTest("existing readers do not see a life without a head or a purged life that the server holds") { db =>
    val f = new Fixture(db)
    val kept = f.install("kept", "v1", Vector(1))
    val ghost = f.write(_.createIncarnation("ghost", Incarnation.Initial)(true))
    val gone = f.install("gone", "v1", Vector(1))
    f.write(_.purgeManifest(gone.source, gone.incarnation))
    val stored = f.physical(f.keys.life("")).map(row => row.getString("_id").getValue -> (row.getInt64("epoch").getValue, row.getBoolean("live").getValue))
    assertEquals(stored.toMap, Map(
      f.keys.life("kept") -> (kept.incarnation.epoch, true), f.keys.life("ghost") -> (ghost.epoch, true), f.keys.life("gone") -> (gone.incarnation.epoch + 1L, false)))
    assertEquals(sources(f.forward(_.manifestRecords(None, 10))), List("kept"))
    assertEquals(f.forward(_.manifestHead("ghost")), None)
    assertEquals(f.forward(_.manifestHead("gone")), None)
  }

  fixtureTest("existing readers do not see a range at or beyond the declared count") { db =>
    val f = new Fixture(db)
    val token = f.install("sample", "v1", Vector(2, 1))
    val pin = ManifestPin(token.version, token.id)
    val before = f.forward(_.manifestPieces(token.source, pin, 0, 3))
    f.put(f.range(token, 3, 1))
    assertEquals(f.raw(f.keys.range(token.id, 3)).getInt32("count").getValue, 1)
    assertEquals(f.forward(_.manifestPieces(token.source, pin, 0, 3)), before)
    val empty = f.install("empty", "v0")
    f.put(f.range(empty, 0, 1))
    assertEquals(f.physical(f.keys.ranges(empty.id)).size, 1)
    assertEquals(f.forward(_.manifestRecords(None, 10)).map(r => r.source -> r.chunkCount).toMap, Map("sample" -> 3, "empty" -> 0))
  }

  fixtureTest("existing readers keep their dense samples when two chunks' stored addresses are swapped, and hydrate by id from the other") { db =>
    val f = new Fixture(db)
    val token = f.install("sample", "v1", Vector(2), text = i => if (i == 0) "alpha" else "beta")
    val pin = ManifestPin(token.version, token.id)
    val Lexical = query(RetrievalMode.Lexical)
    val before = f.forward(_.manifestPieces(token.source, pin, 0, 2))
    assertEquals(f.forward(_.search(Lexical, None)).hits.map(_.chunk.id), List("chunk-0"))
    val zero = f.keys.seen(token.id, "chunk-0")
    val one = f.keys.seen(token.id, "chunk-1")
    val (a, b) = (f.raw(zero), f.raw(one))
    assertEquals((a.getInt32("slot").getValue, b.getInt32("slot").getValue), (0, 1))
    f.put(a.clone().append("slot", Doc.int(1)), b.clone().append("slot", Doc.int(0)))
    assertEquals((f.raw(zero).getInt32("slot").getValue, f.raw(one).getInt32("slot").getValue), (1, 0))
    assertEquals(f.forward(_.manifestPieces(token.source, pin, 0, 2)), before)
    assertEquals(f.forward(_.search(Lexical, None)).hits.map(_.chunk.id), List("chunk-1"))
  }

  // ---------------------------------------------------------------------------------------------------------------
  // The evidence reader. Planted damage goes through the fixture's typed row operations (`put`, `drop`) and is read
  // back through the fixture's own client before the reader is called.

  private val WholeBytes = 2L * 1024 * 1024
  private val Incomplete = UnavailableReason.Incomplete
  private val Capacity = UnavailableReason.CapacityExceeded
  private def ask(rows: Int, bytes: Long = WholeBytes, time: ReadDeadline = ReadDeadline.StoreDefault): PageRequest =
    PageRequest(RowLimit(rows), ByteBudget(bytes), time)
  private def refused(reason: UnavailableReason)(run: => Any): Unit =
    assertEquals(intercept[RetrievalError](run).reason, Some(reason))
  private def coordinates(found: Vector[RangeFact]): Vector[(Int, Int)] = found.map(r => r.first.value -> r.count.value)

  private final class Evidence(val f: Fixture) {
    def life(source: String): LifeState = f.store.read(reader.life(_, f.index, source, Bound(ByteBudget(WholeBytes))))
    def lives(after: Option[LifePosition], request: PageRequest): Vector[StoredLife] = f.store.read(reader.lives(_, f.index, after, request))
    /** Every stored life row, `rows` a page, until the empty page. */
    def walkLives(rows: Int): Vector[StoredLife] = {
      var after = Option.empty[LifePosition]
      val found = Vector.newBuilder[StoredLife]
      var more = true
      while (more) {
        val page = lives(after, ask(rows))
        found ++= page
        after = page.lastOption.map(_.position).orElse(after)
        more = page.nonEmpty
      }
      found.result()
    }
    def binding(token: StageToken, declared: Int): RangeBinding =
      RangeBinding(token, f.forward(_.manifestHead(token.source)).get, SlotCount(declared))
    def ranges(binding: RangeBinding, after: Option[RangeCursor], request: PageRequest): RangePage =
      f.store.read(reader.ranges(_, f.index, binding, after, request))
    /** Pages of `rows` to the first empty page; every page, in order. */
    def walkRanges(binding: RangeBinding, rows: Int): Vector[RangePage] = {
      val pages = Vector.newBuilder[RangePage]
      var cursor = Option.empty[RangeCursor]
      var last = ranges(binding, cursor, ask(rows))
      pages += last
      while (!last.exhausted) {
        cursor = last.cursor
        last = ranges(binding, cursor, ask(rows))
        pages += last
      }
      pages.result()
    }
    def addresses(binding: RangeBinding, first: Int, count: Int, request: PageRequest = ask(StagedView.PageRows)): Vector[ChunkAddress] =
      f.store.read(reader.addresses(_, f.index, binding, AddressWindow(LogicalSlot(first), SlotCount(count)), request))
  }

  private def sourcesOf(found: Vector[StoredLife]): Vector[String] = found.map(_.source)

  fixtureTest("stored lives are walked by physical seek: a headless life and a purged life appear once each") { db =>
    val f = new Fixture(db)
    val e = new Evidence(f)
    val adjacent = new Fixture(db, "evidence-elsewhere")
    assertEquals(e.walkLives(2), Vector.empty[StoredLife])
    val kept = f.install("kept", "v1", Vector(1))
    val ghost = f.write(_.createIncarnation("ghost", Incarnation.Initial)(true))
    val gone = f.install("gone", "v1", Vector(1))
    f.write(_.purgeManifest(gone.source, gone.incarnation))
    Vector("á", "aa", "a", "𐐷").foreach(id => f.write(_.createIncarnation(id, Incarnation.Initial)(true)))
    adjacent.install("elsewhere", "v1", Vector(1))
    adjacent.write(_.createIncarnation("headless-elsewhere", Incarnation.Initial)(true))
    val stored = f.physical(f.keys.life("")).map { row =>
      val key = row.getString("_id").getValue
      Keys.text(key.stripPrefix(f.keys.life(""))) -> Incarnation(row.getInt64("epoch").getValue, row.getBoolean("live").getValue)
    }
    assertEquals(stored.size, 7)
    val before = db.rows(Staged)
    val unit = f.store.read(_.head)
    val walked = e.walkLives(1)
    assertEquals(walked.map(l => l.source -> l.incarnation), stored)
    assertEquals(sourcesOf(walked).distinct, sourcesOf(walked))
    assertEquals(walked.find(_.source == "ghost").map(_.incarnation), Some(ghost))
    assertEquals(walked.find(_.source == "gone").map(_.incarnation), Some(Incarnation(gone.incarnation.epoch + 1L, false)))
    assertEquals(walked.find(_.source == "kept").map(_.incarnation), Some(kept.incarnation))
    assertEquals(f.forward(_.manifestRecords(None, 10)).map(_.source).toSet, Set("kept"))
    assertEquals(sourcesOf(e.walkLives(3)), sourcesOf(walked))
    val opening = e.lives(None, ask(3))
    val rest = e.lives(Some(opening.last.position), ask(10))
    assertEquals(sourcesOf(opening ++ rest), sourcesOf(walked))
    assertEquals(e.lives(Some(rest.last.position), ask(10)), Vector.empty[StoredLife])
    refused(Incomplete)(adjacent.store.read(reader.lives(_, adjacent.index, Some(opening.last.position), ask(1))))
    assertEquals(e.life("ghost"), LifeState.Stored(ghost))
    assertEquals(e.life("absent"), LifeState.InitialByDefault)
    assertEquals(f.forward(_.incarnation("absent")), Incarnation.Initial)
    assertEquals(db.rows(Staged), before)
    assertEquals(f.store.read(_.head), unit)
  }

  fixtureTest("a stored life row of another shape or key is not end of file, even after valid rows") { db =>
    val f = new Fixture(db)
    val e = new Evidence(f)
    f.write(_.createIncarnation("a", Incarnation.Initial)(true))
    f.write(_.createIncarnation("c", Incarnation.Initial)(true))
    val tail = e.walkLives(1)
    val prefix = f.keys.life("")
    val good = f.raw(f.keys.life("c"))
    val first = e.lives(None, ask(1)).head.position
    val malformed = Vector(
      "!!" -> good, // not base64url
      Keys.base64("b") + "=" -> good, // a padded form of a valid key
      "Yg" + "x" -> good, // decodes, but the trailing bits are not canonical
      "" -> good, // the directory itself
      "_w" -> good, // bytes that are not UTF-8 text
      Keys.base64("b") -> good.clone().append("epoch", Doc.int(1)),
      Keys.base64("b") -> good.clone().append("live", Doc.text("true")),
      Keys.base64("b") -> good.clone().append("epoch", Doc.long(-1L)),
      Keys.base64("b") -> good.clone().append("guard", Doc.text("")))
    malformed.foreach { (suffix, row) =>
      val planted = row.clone().append("_id", Doc.text(prefix + suffix))
      f.put(planted)
      assertEquals(f.raw(prefix + suffix).getString("_id").getValue, prefix + suffix)
      // Behind the first valid row, a malformed row is not end of file; below it, the walk from the start meets it.
      if (suffix > Keys.base64("a")) refused(Incomplete)(e.lives(Some(first), ask(2)))
      refused(Incomplete)(e.lives(None, ask(3)))
      f.store.write(_.in(Staged).delete(prefix + suffix))
    }
    assertEquals(e.walkLives(1).map(_.source), tail.map(_.source))
    f.put(good.clone().append("_id", Doc.text(prefix + Keys.base64("b"))))
    assertEquals(e.walkLives(1).map(_.source), Vector("a", "b", "c"))
    val unbound = f.indexFor("unbound")
    refused(Incomplete)(f.store.read(reader.lives(_, unbound, None, ask(1))))
    refused(Incomplete)(f.store.read(reader.life(_, unbound, "a", Bound(ByteBudget(WholeBytes)))))
  }

  private def install3(f: Fixture): (StageToken, RangeBinding) = {
    val e = new Evidence(f)
    val token = f.install("sample", "v1", Vector(2, 1))
    token -> e.binding(token, 3)
  }

  fixtureTest("the end of a range is attested only by an empty page, and a surplus tail never certifies it") { db =>
    val f = new Fixture(db)
    val e = new Evidence(f)
    val (token, bound) = install3(f)
    val dense = e.walkRanges(bound, 1)
    assertEquals(dense.map(p => coordinates(p.ranges)), Vector(Vector(0 -> 2), Vector(2 -> 1), Vector.empty[(Int, Int)]))
    assertEquals(dense.map(_.coverage), Vector(Coverage.Open(SlotCount(2)), Coverage.Open(SlotCount(3)), Coverage.Exact))
    assertEquals(dense.map(_.exhausted), Vector(false, false, true))
    val whole = e.ranges(bound, None, ask(5))
    assertEquals((coordinates(whole.ranges), whole.coverage, whole.exhausted), (Vector(0 -> 2, 2 -> 1), Coverage.Open(SlotCount(3)), false))

    // An extra tail range at the exact end, behind a short page.
    f.setRanges(token, 0 -> 2, 2 -> 1, 3 -> 1)
    assertEquals(f.raw(f.keys.range(token.id, 3)).getInt32("count").getValue, 1)
    val extra = e.walkRanges(bound, 2)
    assertEquals(extra.map(p => coordinates(p.ranges)), Vector(Vector(0 -> 2, 2 -> 1), Vector(3 -> 1), Vector.empty[(Int, Int)]))
    val surplus = Coverage.Faulted(Fault.Surplus(FirstSlot(3), SlotCount(1)))
    assertEquals(extra.map(_.coverage), Vector(Coverage.Open(SlotCount(3)), surplus, surplus))
    // A range that reaches past the declared end.
    f.setRanges(token, 0 -> 2, 2 -> 2)
    assertEquals(e.walkRanges(bound, 1).map(_.coverage), Vector(Coverage.Open(SlotCount(2)),
      Coverage.Faulted(Fault.Surplus(FirstSlot(2), SlotCount(2))), Coverage.Faulted(Fault.Surplus(FirstSlot(2), SlotCount(2)))))
    // A cover that stops short, a gap and an overlap: none is the declared end.
    f.setRanges(token, 0 -> 2)
    assertEquals(e.walkRanges(bound, 2).map(_.coverage), Vector(Coverage.Open(SlotCount(2)), Coverage.Short(SlotCount(2))))
    f.setRanges(token, 0 -> 1, 2 -> 1)
    assertEquals(e.walkRanges(bound, 5).last.coverage, Coverage.Faulted(Fault.Gap(FirstSlot(1), FirstSlot(2))))
    f.setRanges(token, 0 -> 2, 1 -> 2)
    assertEquals(e.walkRanges(bound, 5).last.coverage, Coverage.Faulted(Fault.Overlap(FirstSlot(2), FirstSlot(1))))
    // A fault on an earlier page stays with the cursor.
    f.setRanges(token, 0 -> 1, 2 -> 1, 3 -> 1)
    assertEquals(e.walkRanges(bound, 1).map(_.coverage).last, Coverage.Faulted(Fault.Gap(FirstSlot(1), FirstSlot(2))))
  }

  fixtureTest("a zero-count root is Exact on an empty first page and never when a range sits at zero") { db =>
    val f = new Fixture(db)
    val e = new Evidence(f)
    val empty = f.install("empty", "v0")
    val bound = e.binding(empty, 0)
    val page = e.ranges(bound, None, ask(1))
    assertEquals((page.ranges, page.coverage, page.exhausted, page.cursor.isEmpty), (Vector.empty[RangeFact], Coverage.Exact, true, true))
    f.setRanges(empty, 0 -> 1)
    val surplus = Coverage.Faulted(Fault.Surplus(FirstSlot(0), SlotCount(1)))
    assertEquals(e.walkRanges(bound, 3).map(_.coverage), Vector(surplus, surplus))
    assertEquals(e.walkRanges(bound, 1).map(_.coverage), Vector(surplus, surplus))
  }

  fixtureTest("range evidence is rebound to the installed token, whole head and declared count on every call") { db =>
    val f = new Fixture(db)
    val e = new Evidence(f)
    val (token, bound) = install3(f)
    val first = e.ranges(bound, None, ask(1))
    val cursor = first.cursor
    refused(Incomplete)(e.ranges(bound.copy(declared = SlotCount(4)), None, ask(1)))
    refused(Incomplete)(e.ranges(bound.copy(declared = SlotCount(2)), None, ask(1)))
    refused(Incomplete)(e.ranges(bound.copy(head = bound.head.copy(metadataRevision = "other")), None, ask(1)))
    refused(Incomplete)(e.ranges(bound.copy(token = token.copy(version = "other")), None, ask(1)))
    refused(Incomplete)(e.ranges(bound.copy(token = token.copy(source = "other")), None, ask(1)))
    refused(Incomplete)(e.ranges(bound.copy(head = bound.head.copy(pin = ManifestPin("other", token.id))), None, ask(1)))
    refused(Incomplete)(e.ranges(bound.copy(declared = SlotCount(2)), cursor, ask(1)))
    // A continuation of one binding presented under another is no end either.
    val other = f.install("other", "v1", Vector(1))
    val otherBound = e.binding(other, 1)
    refused(Incomplete)(e.ranges(otherBound, cursor, ask(1)))
    refused(Incomplete)(f.store.read(reader.ranges(_, f.indexFor("evidence-elsewhere"), bound, None, ask(1))))

    // One page, then the installation is replaced: the old continuation is not an empty tail.
    val replaced = f.install("sample", "v2", Vector(1))
    refused(Incomplete)(e.ranges(bound, cursor, ask(1)))
    refused(Incomplete)(e.ranges(bound, None, ask(1)))
    assertEquals(e.walkRanges(e.binding(replaced, 1), 1).map(_.coverage), Vector(Coverage.Open(SlotCount(1)), Coverage.Exact))
    // Within one borrow too: a snapshot that began before the replacement still sees the old installation.
    val witness = e.binding(replaced, 1)
    val seen = db.store().read { unit =>
      val page = reader.ranges(unit, f.index, witness, None, ask(1))
      f.install("sample", "v3", Vector(1))
      assertEquals(reader.ranges(unit, f.index, witness, page.cursor, ask(1)).coverage, Coverage.Exact)
      page
    }
    assert(seen.cursor.nonEmpty)
    refused(Incomplete)(e.ranges(witness, seen.cursor, ask(1)))
  }

  /** The expected address of every logical slot of a root, from the stored ranges and pieces alone, read through the
    * fixture's own client: (logical slot, chunk id, origin, physical slot). */
  private def expectedAddresses(f: Fixture, token: StageToken): Vector[(Int, String, String, Int)] =
    f.physical(f.keys.ranges(token.id)).flatMap { range =>
      val (first, count, origin, offset) = (range.getInt32("first").getValue, range.getInt32("count").getValue,
        range.getString("origin").getValue, range.getInt32("offset").getValue)
      (0 until count).map { i =>
        (first + i, f.raw(f.keys.piece(origin, offset + i)).getString("chunk").getValue, origin, offset + i)
      }
    }
  private def facts(found: Vector[ChunkAddress]): Vector[(Int, String, String, Int)] =
    found.map(a => (a.logical.value, a.chunk, a.origin.value, a.physical.value))

  /** A version that carries chunks [from, from + count) of the installed parent, keeping their physical origins. */
  private def carried(f: Fixture, parent: StageToken, parentChunks: Vector[InputChunk], from: Int, count: Int, version: String): StageToken = {
    val source = parent.source
    val current = f.forward(_.manifestHead(source))
    val incarnation = f.forward(_.incarnation(source))
    val desc = f.write(_.beginDescription(DescriptionSpec(source, incarnation, DescriptionTarget.Install(version, current, Set.empty), version, Description, 0)))
    val chunks = parentChunks.slice(from, from + count)
    val content = chunks.foldLeft(StageProgress.Empty)(StageProgress.append(_, _, None))
    val spec = StageSpec(source, incarnation, version, current, Authority, LexicalRule.id, ManifestMode.WordsOnly, content.next, desc, Set.empty,
      None, Some(current.get.pin), content.digest, None)
    val token = f.write(_.beginStage(spec)(Some(Authority)))
    f.write(_.stagePart(token, StagePart.Carried(0, count, from))(Some(Authority)))
    var seal = SealProgress(0, false)
    (0 until count).iterator.takeWhile(_ => !seal.sealedVersion).foreach { _ =>
      seal = f.write(_.sealStage(token, content, seal.checked)(Some(Authority)))
    }
    assert(seal.sealedVersion)
    f.write(_.installStage(token)(Some(Authority)))
    token
  }

  private def chunkNames(n: Int): Vector[InputChunk] = Vector.tabulate(n)(i => InputChunk(s"chunk-$i", "alpha", provenance))

  fixtureTest("each chunk's by-id address is checked against the address its ranges and offsets resolve, carried offsets included") { db =>
    val f = new Fixture(db)
    val e = new Evidence(f)
    val parent = f.install("session", "base", Vector(2, 2, 1))
    val parentBound = e.binding(parent, 5)
    val whole = e.addresses(parentBound, 0, 5)
    assertEquals(facts(whole), expectedAddresses(f, parent))
    assertEquals(whole.map(_.chunk), Vector.tabulate(5)(i => s"chunk-$i"))
    assertEquals(whole.map(_.physical.value), Vector(0, 1, 0, 1, 0))
    assert(whole.forall(_.agrees))
    assertEquals(e.addresses(parentBound, 1, 3), whole.slice(1, 4))
    assertEquals(e.addresses(parentBound, 4, 1), whole.takeRight(1))

    // The child carries chunks 1..3: logical 0 is physical 1 of the first origin, logical 1 and 2 are physical 0 and 1 of the next.
    val child = carried(f, parent, chunkNames(5), from = 1, count = 3, "carried")
    val childBound = e.binding(child, 3)
    val atOrigins = expectedAddresses(f, parent).map(_._3).distinct
    val untouched = e.addresses(childBound, 0, 3)
    assertEquals(facts(untouched), Vector((0, "chunk-1", atOrigins(0), 1), (1, "chunk-2", atOrigins(1), 0), (2, "chunk-3", atOrigins(1), 1)))
    assertEquals(facts(untouched), expectedAddresses(f, child))
    assert(untouched.forall(_.agrees))
    assertEquals(e.walkRanges(childBound, 1).last.coverage, Coverage.Exact)

    val dense = f.forward(_.manifestPieces(child.source, ManifestPin(child.version, child.id), 0, 3))
    def plant(chunk: String)(change: BsonDocument => BsonDocument): Unit = {
      val key = f.keys.seen(child.id, chunk)
      val before = f.raw(key)
      val after = change(before.clone())
      f.put(after)
      assertEquals(f.raw(key), after)
    }
    def restore(): Unit = {
      Vector("chunk-1", "chunk-2", "chunk-3").zip(untouched).foreach { (chunk, a) =>
        f.put(StagedDocuments.row(f.keys.seen(child.id, chunk), "origin" -> Doc.text(a.origin.value), "slot" -> Doc.int(a.physical.value)))
      }
      assertEquals(e.addresses(childBound, 0, 3), untouched)
    }
    // A logical ordinal used as the physical slot.
    plant("chunk-1")(_.append("slot", Doc.int(0)))
    val ordinal = e.addresses(childBound, 0, 3)
    assertEquals(ordinal.map(_.marker), Vector(Marker.Elsewhere(OriginId(atOrigins(0)), PhysicalSlot(0)), Marker.Agrees, Marker.Agrees))
    assertEquals(ordinal.map(_.agrees), Vector(false, true, true))
    assertEquals(f.forward(_.manifestPieces(child.source, ManifestPin(child.version, child.id), 0, 3)), dense)
    restore()
    // The middle element's origin, not an endpoint.
    plant("chunk-2")(_.append("origin", Doc.text(atOrigins(0))))
    assertEquals(e.addresses(childBound, 0, 3).map(_.marker), Vector(Marker.Agrees, Marker.Elsewhere(OriginId(atOrigins(0)), PhysicalSlot(0)), Marker.Agrees))
    restore()
    // Two chunks of one origin exchange their slots: the dense samples cannot tell.
    plant("chunk-2")(_.append("slot", Doc.int(1)))
    plant("chunk-3")(_.append("slot", Doc.int(0)))
    assertEquals(e.addresses(childBound, 0, 3).map(_.agrees), Vector(true, false, false))
    assertEquals(f.forward(_.manifestPieces(child.source, ManifestPin(child.version, child.id), 0, 3)), dense)
    restore()
    f.store.write(_.in(Staged).delete(f.keys.seen(child.id, "chunk-3")))
    assertEquals(f.physical(f.keys.seen(child.id, "chunk-3")), Vector.empty[BsonDocument])
    assertEquals(e.addresses(childBound, 0, 3).map(_.marker), Vector(Marker.Agrees, Marker.Agrees, Marker.Missing))
    // Windows over the untouched mapping still agree, wherever they start.
    restore()
    assertEquals(e.addresses(childBound, 1, 2), untouched.drop(1))
    // A chunk id twice in a version has one by-id address at most: the other slot cannot agree.
    val duplicate = f.install("twice", "v1", Vector(2), text = _ => "alpha")
    val twice = e.binding(duplicate, 2)
    assertEquals(e.addresses(twice, 0, 2).map(_.agrees), Vector(true, true))
    val repeated = f.raw(f.keys.piece(expectedAddresses(f, duplicate)(1)._3, 1))
    f.put(repeated.clone().append("chunk", Doc.text("chunk-0")))
    assertEquals(e.addresses(twice, 0, 2).map(a => (a.chunk, a.agrees)), Vector(("chunk-0", true), ("chunk-0", false)))
  }

  fixtureTest("a slot that cannot be resolved independently is Incomplete, never a verdict, and bad requests are invalid") { db =>
    val f = new Fixture(db)
    val e = new Evidence(f)
    val token = f.install("sample", "v1", Vector(2, 2))
    val bound = e.binding(token, 4)
    val good = expectedAddresses(f, token)
    assertEquals(facts(e.addresses(bound, 0, 4)), good)
    def damaged(key: String)(change: BsonDocument => BsonDocument): Unit = {
      val before = f.raw(key)
      val planted = change(before.clone())
      f.put(planted)
      assertEquals(f.raw(key), planted)
      try refused(Incomplete)(e.addresses(bound, 0, 4)) finally { f.put(before); assertEquals(f.raw(key), before) }
    }
    def without(field: String)(row: BsonDocument): BsonDocument = { row.remove(field); row }
    val (second, origin) = (good(2), good(2)._3)
    val rangeKey = f.keys.range(token.id, 2)
    damaged(rangeKey)(_.append("origin", Doc.text("not-an-origin")))
    damaged(rangeKey)(_.append("origin", Doc.text(UUID.randomUUID().toString)))
    damaged(rangeKey)(_.append("offset", Doc.int(1)))
    damaged(rangeKey)(_.append("offset", Doc.int(-1)))
    damaged(rangeKey)(_.append("count", Doc.int(3)))
    damaged(rangeKey)(_.append("first", Doc.int(1)))
    damaged(rangeKey)(_.append("count", Doc.long(2L)))
    damaged(f.keys.part(origin))(_.append("count", Doc.int(1)))
    damaged(f.keys.part(origin))(_.append("references", Doc.int(0)))
    damaged(f.keys.piece(origin, 1))(_.append("slot", Doc.int(0)))
    damaged(f.keys.piece(origin, 1))(_.append("chunk", Doc.text("")))
    damaged(f.keys.piece(origin, 1))(without("chunk"))
    damaged(f.keys.seen(token.id, second._2))(_.append("slot", Doc.text("1")))
    damaged(f.keys.seen(token.id, second._2))(without("origin"))
    damaged(f.keys.life(token.source))(_.append("epoch", Doc.long(token.incarnation.epoch + 1L)))
    damaged(f.keys.head(token.source))(_.append("root", Doc.text(UUID.randomUUID().toString)))
    // A range missing from inside the window, a piece missing from the physical rows.
    val dropped = f.raw(rangeKey)
    f.store.write(_.in(Staged).delete(rangeKey))
    refused(Incomplete)(e.addresses(bound, 0, 4))
    refused(Incomplete)(e.addresses(bound, 2, 2))
    f.put(dropped)
    val piece = f.raw(f.keys.piece(origin, 1))
    f.store.write(_.in(Staged).delete(f.keys.piece(origin, 1)))
    refused(Incomplete)(e.addresses(bound, 0, 4))
    assertEquals(facts(e.addresses(bound, 0, 2)), good.take(2))
    f.put(piece)
    assertEquals(facts(e.addresses(bound, 0, 4)), good)
    // The caller's witness is compared, not completed.
    refused(Incomplete)(e.addresses(bound.copy(declared = SlotCount(5)), 0, 4))
    refused(Incomplete)(e.addresses(bound.copy(head = bound.head.copy(metadataRevision = "other")), 0, 4))
    refused(Incomplete)(e.addresses(bound.copy(token = token.copy(incarnation = Incarnation(token.incarnation.epoch + 1L, true))), 0, 4))
    refused(Incomplete)(f.store.read(reader.addresses(_, f.indexFor("evidence-elsewhere"), bound, AddressWindow(LogicalSlot(0), SlotCount(1)), ask(1))))
    def invalid(first: Int, count: Int, rows: Int = 4): Unit =
      assertEquals(intercept[RetrievalError](e.addresses(bound, first, count, ask(rows))).code, "invalid")
    invalid(0, 5, 5)
    invalid(3, 2)
    invalid(-1, 1)
    invalid(0, 0)
    invalid(0, 4, 3)
    assertEquals(intercept[RetrievalError](e.addresses(bound.copy(declared = SlotCount(-1)), 0, 1)).code, "invalid")
  }

  // What one call reserves of its unit's shared account: the reverse reader's reservation, the head point read, and
  // for a page of lives the layout binding (two points) and the seek, each statement sizing before it reads.
  private def rangesPage(rows: Int): Long = MongoManifestImportEvidence.reverseDocuments(rows) + 2L
  private def livesPage(rows: Int): Long = 2L * rows + 4L

  fixtureTest("calls on one unit share one account with the reverse reader's, and one call over it is refused whole before sending") { db =>
    val f = new Fixture(db)
    val e = new Evidence(f)
    val (_, bound) = install3(f)
    val rows = StagedView.PageRows
    val before = db.rows(Staged)
    val head = f.store.read(_.head)
    def aggregates: Long = db.ran("aggregate")
    // Six full pages of lives and six of ranges are the whole ceiling but 315 documents: the first statement's replay is counted once.
    val used = 1L + 6 * livesPage(rows) + 6 * rangesPage(rows)
    val room = (MongoManifestImportEvidence.UnitDocuments - used - 4L) / 2L
    assertEquals(room, 155L)
    f.store.read { unit =>
      (1 to 6).foreach(_ => assertEquals(reader.lives(unit, f.index, None, ask(rows)).size, 1))
      (1 to 6).foreach(_ => assertEquals(reader.ranges(unit, f.index, bound, None, ask(rows)).ranges.size, 2))
      val sent = aggregates
      refused(Capacity)(reader.ranges(unit, f.index, bound, None, ask(rows)))
      refused(Capacity)(reader.lives(unit, f.index, None, ask(room.toInt + 1)))
      assertEquals(aggregates, sent)
      assertEquals(reader.lives(unit, f.index, None, ask(room.toInt)).size, 1)
      assert(aggregates > sent)
      val spent = aggregates
      refused(Capacity)(reader.life(unit, f.index, "sample", Bound(ByteBudget(WholeBytes))))
      assertEquals(aggregates, spent)
    }
    assertEquals(db.rows(Staged), before)
    assertEquals(f.store.read(_.head), head)
    // A refusal of one unit does not touch another's account.
    assertEquals(e.lives(None, ask(rows)).size, 1)
  }

  fixtureTest("a unit's bytes are one account too: small calls run out of them long before documents, and the next is refused whole") { db =>
    val f = new Fixture(db)
    val (_, bound) = install3(f)
    val before = db.rows(Staged)
    val oneRow = MongoManifestImportEvidence.reverseBytes(1)
    f.store.read { unit =>
      var admitted = 0
      var refusal = Option.empty[RetrievalError]
      while (refusal.isEmpty) {
        try { reader.ranges(unit, f.index, bound, None, ask(1)); admitted += 1 } catch { case e: RetrievalError => refusal = Some(e) }
      }
      assertEquals(refusal.flatMap(_.reason), Some(Capacity))
      // Each call is granted the reverse reader's bytes, and its own head read spends a little more.
      assert(admitted.toLong * oneRow <= MongoManifestImportEvidence.UnitBytes && (admitted + 1L) * (oneRow + 4096L) > MongoManifestImportEvidence.UnitBytes,
        s"$admitted calls of ${oneRow}")
      val sent = db.ran("aggregate")
      refused(Capacity)(reader.ranges(unit, f.index, bound, None, ask(1)))
      assertEquals(db.ran("aggregate"), sent)
    }
    assertEquals(db.rows(Staged), before)
  }

  fixtureTest("the shared account's model of a reverse call is the reverse reader's own boundary") { db =>
    val f = new Fixture(db)
    val token = f.install("ranges", "v1")
    val rows = StagedView.PageRows
    f.store.write(_.in(Staged).insertAll(Vector.tabulate(rows + 1)(i => f.range(token, i, 1))))
    val perPage = MongoManifestImportEvidence.reverseDocuments(rows)
    val pages = ((MongoManifestImportEvidence.UnitDocuments - 1L) / perPage).toInt
    val left = MongoManifestImportEvidence.UnitDocuments - 1L - pages * perPage
    val remainder = ((left - 12L) / 2L).toInt
    def page(unit: ponygirls.mongodb.ReadUnit, count: Int): Int =
      MongoManifestReverse.reader.ranges(unit, f.index, token, None, MongoManifestReverse.PageRequest(RowLimit(count), ByteBudget(WholeBytes))).size
    def full(unit: ponygirls.mongodb.ReadUnit): Unit = (1 to pages).foreach(_ => assertEquals(page(unit, rows), rows))
    f.store.read { unit => full(unit); refused(Capacity)(page(unit, rows)) }
    f.store.read { unit => full(unit); assertEquals(page(unit, remainder), remainder) }
    f.store.read { unit => full(unit); refused(Capacity)(page(unit, remainder + 1)) }
    assertEquals((pages, remainder), (12, 133))
  }

  fixtureTest("a call that cannot afford its bytes, or whose caller time ran out, fails whole and changes nothing") { db =>
    val f = new Fixture(db)
    val e = new Evidence(f)
    val (_, bound) = install3(f)
    val before = db.rows(Staged)
    refused(Capacity)(e.ranges(bound, None, ask(1, bytes = 1024)))
    refused(Capacity)(e.ranges(bound, None, ask(1, bytes = WholeBytes + 1)))
    refused(Capacity)(e.ranges(bound, None, ask(StagedView.PageRows + 1)))
    refused(Capacity)(e.lives(None, ask(1, bytes = 8)))
    refused(Capacity)(e.addresses(bound, 0, 3, ask(3, bytes = 300)))
    assertEquals(intercept[RetrievalError](e.lives(None, ask(0))).code, "invalid")
    assertEquals(intercept[RetrievalError](e.lives(None, ask(1, bytes = 0))).code, "invalid")
    val time = 3.seconds
    assertEquals(e.lives(None, ask(1, time = ReadDeadline.within(time, () => 0L))).size, 1)
    def expiring(): ReadDeadline = {
      var observed = 0L
      ReadDeadline.within(time, () => { val at = observed; observed += 1.second.toNanos; at })
    }
    refused(UnavailableReason.DeadlineExceeded)(e.lives(None, ask(1, time = expiring())))
    refused(UnavailableReason.DeadlineExceeded)(e.ranges(bound, None, ask(1, time = expiring())))
    refused(UnavailableReason.DeadlineExceeded)(e.addresses(bound, 0, 3, ask(3, time = expiring())))
    assertEquals(db.rows(Staged), before)
  }

  // The measured envelope: 1024 life rows, 1024 ranges, and a 1024-slot window over 1024 one-chunk origins (the most
  // statements and keys a window can need), each against its profile on the owned server, then one typed whole refusal.
  fixtureTest("one admitted envelope and one whole refusal are measured on the server, and read nothing it may not") { db =>
    val f = new Fixture(db)
    val e = new Evidence(f)
    val maximum = StagedView.PageRows
    val token = f.install("big", "v1")
    val root = token.id
    val origins = Vector.tabulate(maximum)(_ => UUID.randomUUID().toString)
    val ids = Vector.tabulate(maximum)(i => f"chunk-$i%04d")
    val rows = Vector.newBuilder[BsonDocument]
    origins.indices.foreach { i =>
      rows += StagedDocuments.row(f.keys.range(root, i), "first" -> Doc.int(i), "count" -> Doc.int(1), "origin" -> Doc.text(origins(i)), "offset" -> Doc.int(0))
      rows += StagedDocuments.row(f.keys.part(origins(i)), "count" -> Doc.int(1), "references" -> Doc.int(1))
      rows += StagedDocuments.row(f.keys.piece(origins(i), 0), "slot" -> Doc.int(0), "chunk" -> Doc.text(ids(i)))
      rows += StagedDocuments.row(f.keys.seen(root, ids(i)), "origin" -> Doc.text(origins(i)), "slot" -> Doc.int(0))
    }
    val source = (0 until maximum).map(i => f"life-$i%04d").toVector
    source.foreach(s => rows += StagedDocuments.row(f.keys.life(s), "epoch" -> Doc.long(0L), "live" -> Doc.flag(true), "guard" -> Doc.text("g")))
    f.store.write(_.in(Staged).insertAll(rows.result()))
    val head = f.raw(f.keys.head(token.source))
    f.put(head.clone().append("identity", head.getDocument("identity").clone().append("count", Doc.int(maximum))))
    assertEquals(f.raw(f.keys.head(token.source)).getDocument("identity").getInt32("count").getValue, maximum)
    val bound = e.binding(token, maximum)
    val unchanged = db.rows(Staged)
    val applied = f.store.read(_.head)
    Using.resource(MongoClients.create(db.server.uri)) { client =>
      val owned = client.getDatabase(db.name)
      val profile = owned.getCollection("system.profile", classOf[BsonDocument])
      def measure[A](name: String, ceilingDocs: Long, ceilingKeys: Long, floorDocs: Long = 0L)(run: => A): A = {
        profile.drop()
        owned.runCommand(Doc("profile" -> Doc.int(2)))
        val start = System.nanoTime()
        val load = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
        val result = try run finally owned.runCommand(Doc("profile" -> Doc.int(0)))
        val wall = (System.nanoTime() - start) / 1e9
        val all = profile.find().iterator()
        val records = try all.asScala.toVector finally all.close()
        val ours = Set(s"${db.name}.$Staged", s"${db.name}.${MongoRetrieval.Layouts}")
        val scans = records.filter(p => Option(p.get("ns")).exists(v => ours(v.asString().getValue)))
        def sum(field: String): Long = scans.flatMap(p => Option(p.get(field))).map(_.asNumber().longValue()).sum
        val docs = sum("docsExamined")
        val keys = sum("keysExamined")
        val longest = scans.flatMap(p => Option(p.get("millis"))).map(_.asNumber().longValue()).maxOption.getOrElse(0L)
        assert(floorDocs <= docs && docs <= ceilingDocs && keys <= ceilingKeys, s"$name examined $docs documents and $keys keys")
        val plans = scans.flatMap(p => Option(p.get("planSummary"))).map(_.asString().getValue).toSet
        if (ceilingDocs > 0) assert(docs > 0 && keys > 0 && plans.nonEmpty, s"missing execution evidence for $name")
        assert(plans.forall(plan => plan.contains("IXSCAN { _id: 1 }") || plan == "IDHACK"), s"$name plans: $plans")
        println(f"m9e measured $name%s: statements=${scans.size}%d docs=$docs%d keys=$keys%d response=${sum("responseLength")}%d B " +
          f"longest statement=$longest%d ms wall=$wall%.3f s load=$load%s plans=$plans%s")
        result
      }
      val reserved = MongoManifestImportEvidence.Cost
      val maxLives = measure("lives at 1024 rows", reserved.lives(maximum).documents + 1, reserved.lives(maximum).keys + 2, floorDocs = maximum) {
        e.lives(None, ask(maximum))
      }
      assertEquals(maxLives.size, maximum)
      measure("ranges at 1024 rows", reserved.ranges(maximum).documents + 1, reserved.ranges(maximum).keys + 2, floorDocs = maximum) {
        val page = e.ranges(bound, None, ask(maximum))
        assertEquals(page.ranges.size, maximum)
        assertEquals(page.coverage, Coverage.Open(SlotCount(maximum)))
      }
      val window = measure("addresses over 1024 slots in 1024 origins", reserved.addresses(maximum).documents + 1,
        reserved.addresses(maximum).keys + 2, floorDocs = 4L * maximum) {
        e.addresses(bound, 0, maximum)
      }
      assertEquals(facts(window), Vector.tabulate(maximum)(i => (i, ids(i), origins(i), 0)))
      assert(window.forall(_.agrees))
      measure("addresses with one slot over the window limit", 0, 0) {
        refused(Capacity)(e.addresses(bound, 0, maximum + 1, ask(maximum + 1)))
      }
      measure("addresses without room for their bytes", reserved.addresses(maximum).documents + 1, reserved.addresses(maximum).keys + 2) {
        refused(Capacity)(e.addresses(bound, 0, maximum, ask(maximum, bytes = 64L * 1024)))
      }
    }
    assertEquals(db.rows(Staged), unchanged)
    assertEquals(f.store.read(_.head), applied)
  }
}
