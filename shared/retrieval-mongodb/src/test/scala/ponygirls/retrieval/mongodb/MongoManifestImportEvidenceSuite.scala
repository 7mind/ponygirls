package ponygirls.retrieval.mongodb

import java.nio.file.{Files, Path}
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, ServerSuite, TestDatabase}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.{provenance, query}
import ponygirls.retrieval.lexical.LexicalRule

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
}
