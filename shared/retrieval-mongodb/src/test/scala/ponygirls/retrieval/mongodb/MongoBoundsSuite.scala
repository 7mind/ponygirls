package ponygirls.retrieval.mongodb

import java.time.Instant
import ponygirls.auth.IndexingPolicy
import ponygirls.mongodb.{Doc, MongoLimits, MongoStore, ServerSuite, TestDatabase, WriteUnit}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** The bound of a unit on this store, against the owned server. The count of documents and index entries is the
  * unit's: what each call declares to it, that the declarations of every view and of the caller add up, and that a
  * call beyond the store's bound of a unit fails `unit-too-large` before its first write, at the production bounds
  * where the refusal costs little and at small ones elsewhere. The count of bytes is the library's, for a unit. Each
  * case has a database of its own. */
final class MongoBoundsSuite extends ServerSuite {
  import ControlledFixtures.{profile, provenance, source, vector}
  private val Window = CandidatePolicy.candidatesPerLeg
  private val production = RetrievalLimits.production
  private val MiB = 1024 * 1024
  private def small(id: String): SourceProjection = source(id, "alpha", Set("reader"))
  private def labels(range: Range): Set[String] = range.map(n => f"label-$n%06d").toSet
  private def labelled(id: String, audience: Set[String]): SourceProjection = source(id, "", audience).copy(chunks = Nil)
  private def labelled(id: String, count: Int): SourceProjection = labelled(id, labels(1 to count))
  /** A store on the case's database whose units may write so much, laid out. */
  private def bounded(db: TestDatabase, documents: Int, entries: Int): MongoStore = {
    val store = db.store(ServerSuite.Limits.copy(unitDocuments = documents, unitIndexEntries = entries))
    store.direct.prepare()
    store
  }
  /** The index of one namespace of a backend under `limits`: several of them over one backend are views of the same
    * documents under different bounds of the library. */
  private final class Opened(val backend: MongoBackend, limits: RetrievalLimits, policy: Option[IndexingPolicy]) {
    def this(db: TestDatabase, limits: RetrievalLimits) = this(new MongoBackend(db, db.store()), limits, None)
    private val db = backend.db
    val adapter: MongoRetrieval = backend.adapter("bounds", Some(profile), Window, policy, limits)
    /** A unit of one view's calls. */
    def unit[A](work: RetrievalUnit => A): A = backend.store.write(opened => work(adapter.on(opened)))
    /** A unit of one view's calls that declare exactly so much to it ([[MongoBackend.counted]]). */
    def counts(documents: Long, entries: Long)(work: RetrievalUnit => Any): Unit = { backend.counted(adapter, documents, entries)(work); () }
    def claim(): WorkClaim = unit(_.claim(600, Instant.now())).getOrElse(fail("no job is due"))
    /** The claim of the job of the source `id`: the jobs of the sources before it are claimed on the way. */
    def claimOf(id: String): WorkClaim = Iterator.continually(claim()).find(_.sourceId == id).get
    /** A unit of the store, of any number of views, that is refused for its size and leaves the store as it was. */
    def refusedUnit(work: WriteUnit => Any): Unit = {
      val before = held
      assertEquals(intercept[StorageFailure](backend.store.write(work)).failureClass, StorageFailureClass.UnitTooLarge)
      assertEquals(held, before, "the refused unit wrote nothing")
    }
    def refused(work: RetrievalUnit => Any): Unit = refusedUnit(opened => work(adapter.on(opened)))
    private def count(collection: String): Int = db.rows(collection).size
    /** How many documents each collection of the index holds: sources, pages of chunks, pages of vectors. */
    def stored: (Int, Int, Int) = (count(MongoRetrieval.Sources), count(MongoRetrieval.Chunks), count(MongoRetrieval.Vectors))
    /** The head of the store, which every unit that wrote moved, and what the collections hold. */
    def held: (Long, (Int, Int, Int)) = (backend.store.read(_.head), stored)
  }

  test("the library's own production bounds: 32 MiB of a unit's bytes, pages of 256 chunks and of 8 MiB, pages of 64 vectors; the documents and index entries of a unit are the store's, and the suites' store has production's; bounds that are not positive, and a page larger than a document, are config") {
    assertEquals((production, MongoRetrieval.PageVectors), (RetrievalLimits(32 * MiB, 256, 8 * MiB), 64))
    assertEquals((MongoLimits.production.unitDocuments, MongoLimits.production.unitIndexEntries), (MongoStore.UnitDocuments, MongoStore.UnitIndexEntries))
    assertEquals((ServerSuite.Limits.unitDocuments, ServerSuite.Limits.unitIndexEntries), (25000, 100000))
    production.validate()
    List(production.copy(unitBytes = 0), production.copy(pageChunks = 0), production.copy(pageBytes = 0), production.copy(pageBytes = MongoStore.DocumentBytes + 1)).foreach { limits =>
      assertEquals(intercept[RetrievalError](limits.validate()).code, "config", limits.toString)
      assertEquals(intercept[RetrievalError](new MongoRetrieval("bounds", None, Window, None, limits)).code, "config", limits.toString)
    }
  }

  database.test("under the production bounds of the store putAll of 12 501 small new sources is refused unit-too-large before any write and 12 500 are written; of those, purgeAll of 8 334 is refused before any delete and 8 333 are purged") { db =>
    val opened = new Opened(db, production)
    val sources = (1 to 12501).map(n => small(f"source-$n%05d"))
    opened.refused(_.putAll(sources))
    // A source's document and the page of its one chunk; three index entries of the document and the page's one.
    opened.counts(25000, 50000)(_.putAll(sources.init))
    assertEquals(opened.stored, (12500, 12500, 0))
    // A source's document, the page of its chunk and the page that its job's vector would be in.
    val ids = sources.map(_.id)
    opened.refused(_.purgeAll(ids.take(8334)))
    opened.counts(24999, 41665)(_.purgeAll(ids.take(8333)))
    assertEquals(opened.stored, (4167, 4167, 0))
    opened.backend.consistent()
  }

  database.test("under the production bounds of the store a source of 99 999 labels is refused by its index entries, as a new source and where the index holds it with fewer, and one of 99 998 is written; a source whose chunks are 33 MiB is refused by its bytes; a source whose document is beyond what a document holds is refused") { db =>
    val opened = new Opened(db, production)
    opened.refused(_.put(labelled("labelled", 99999)))
    opened.counts(1, 100000)(_.put(labelled("labelled", 99998)))
    // The head is kept: the one document that would be written has an entry too many.
    opened.refused(_.put(labelled("labelled", 99999)))
    val text = "lorem ipsum dolor sit amet " * (33 * MiB / 5 / 27)
    opened.refused(_.put(source("heavy", "", Set("reader")).copy(chunks = (0 until 5).map(n => InputChunk(s"c$n", text, provenance)).toList)))
    opened.refused(_.put(source("wide", "", (1 to 5).map(n => s"$n" * (4 * MiB)).toSet).copy(chunks = Nil)))
    assertEquals(opened.stored, (1, 0, 0))
  }

  database.test("an index entry that a call deletes counts as one that it writes: two sources of 60 000 labels each are not removed in one unit and are removed in two; a projection that takes labels away counts them once, and one that puts other labels in their place counts both; a source of the most labels that can be projected is not published and not removed until it is projected with fewer") { db =>
    val opened = new Opened(db, production)
    opened.counts(1, 60002)(_.put(labelled("first", 60000)))
    opened.counts(1, 60002)(_.put(labelled("second", 60000)))
    opened.refused { unit => unit.remove("first"); unit.remove("second") }
    // The document a removal leaves has no label and no place in the queue: its three entries, the 60 000 that go, and the place it had in the queue.
    opened.counts(1, 60004)(_.remove("first"))
    opened.counts(1, 60004)(_.remove("second"))
    // The same head with fewer labels: the 20 002 entries of the document it leaves and the 40 000 that go.
    opened.counts(1, 60002)(_.put(labelled("third", 60000)))
    opened.counts(1, 60002)(_.put(labelled("third", 20000)))
    // Other labels in the place of all of them: those that are written and those that go.
    opened.refused(_.put(labelled("third", labels(100001 to 180000))))
    opened.counts(1, 100000)(_.put(labelled("third", labels(100001 to 179998))))
    // The most labels a new source can have: its job is claimed, and its publication, which takes the job out of the queue, and its
    // removal, which takes the labels away, are each an entry or more too many until its caller projects it with fewer.
    opened.counts(1, 100000)(_.put(labelled("most", 99998)))
    val claim = opened.claimOf("most")
    opened.refused(_.publish(claim))
    opened.refused(_.remove("most"))
    opened.counts(1, 100000)(_.put(labelled("most", 49999)))
    opened.counts(1, 50002)(_.publish(claim))
    opened.counts(1, 50002)(_.remove("most"))
    opened.counts(1, 3)(_.purge("most"))
    assertEquals(opened.stored, (3, 0, 0))
    opened.backend.consistent()
  }

  database.test("the count is the unit's: of every call that every view of every index makes in it, of the ledger's adoptions, and of what the caller declares for its own writes; the call that would take it beyond the store's bound of a unit is the one refused, whatever it would write alone, and nothing of the unit is kept") { db =>
    // A store whose units write two documents: a small source is its document and its page.
    val pair = new Opened(new MongoBackend(db, bounded(db, 2, 100000)), production, None)
    pair.refusedUnit { unit => pair.adapter.on(unit).put(small("a")); pair.adapter.on(unit).put(small("b")) }
    pair.refused(_.putAll(List(small("a"), small("b"))))
    pair.unit(_.put(small("a")))
    assertEquals(pair.stored, (1, 1, 0))
    // A store whose units write ten documents, on the same database: five small sources.
    val few = new Opened(new MongoBackend(db, bounded(db, 10, 100000)), production, None)
    val beside = few.backend.adapter("beside", Some(profile), Window, None)
    few.backend.store.direct.ensure("callers", Nil)
    few.refused(_.putAll((1 to 6).map(n => small(s"together-$n"))))
    few.refused(unit => (1 to 6).foreach(n => unit.put(small(s"apart-$n"))))
    few.refusedUnit(unit => (1 to 6).foreach(n => few.adapter.on(unit).put(small(s"views-$n"))))
    // Two indexes in one unit, and the ledger of adopted manifests: the unit's one count.
    few.refusedUnit { unit => (1 to 3).foreach(n => few.adapter.on(unit).put(small(s"here-$n"))); (1 to 3).foreach(n => beside.on(unit).put(small(s"there-$n"))) }
    val manifest = EmbeddingManifest(EmbeddingSpace("controlled-fixture", "immutable-v1", 4, false, "query: ", "document: ", "cosine"),
      Some(ManifestDetails("Controlled model", "a" * 64, "controlled-runtime 1.0", "float32", "mean", 512, 8, List(8, 4, 2))))
    val ledger = new MongoManifestLedger("bounds")
    few.refusedUnit { unit => (1 to 5).foreach(n => few.adapter.on(unit).put(small(s"with-$n"))); ledger.on(unit).adopt(manifest, ManifestSource.Declared, Instant.parse("2030-01-01T00:00:00Z")) }
    assertEquals(few.backend.store.read(ledger.current), None)
    // What the caller declares for writes of its own is counted with the library's.
    def own(unit: WriteUnit, ids: String*): Unit = { unit.admit(ids.size.toLong, ids.size.toLong); ids.foreach(id => unit.in("callers").insert(Doc("_id" -> Doc.text(id)))) }
    few.refusedUnit { unit => own(unit, "refused"); (1 to 5).foreach(n => few.adapter.on(unit).put(small(s"after-$n"))) }
    few.backend.store.write { unit => own(unit, "one", "two"); (1 to 3).foreach(n => few.adapter.on(unit).put(small(s"kept-$n"))); beside.on(unit).put(small("kept-4")) }
    assertEquals((few.stored, db.rows("callers").size), ((5, 5, 0), 2))
    // Each of the sources has three documents by name: itself, a page of chunks, a page of vectors. The namespace holds four.
    few.refused(_.purgeAll(List("a", "kept-1", "kept-2", "kept-3")))
    few.refusedUnit { unit => few.adapter.on(unit).purgeAll(List("a", "kept-1", "kept-2")); beside.on(unit).purge("kept-4") }
    few.counts(9, 15)(_.purgeAll(List("a", "kept-1", "absent", "kept-2", "a")))
    assertEquals(few.stored, (2, 2, 0))
    few.backend.consistent()
  }

  database.test("with a small bound of index entries, and small bounds of the library's bytes: a source's labels, a head's pages, a head's text and the vectors of an acceptance are refused beyond them and written within them; the bytes of a unit are counted over its views, and another unit begins at nothing") { db =>
    val backend = new MongoBackend(db, bounded(db, 25000, 10))
    def under(limits: RetrievalLimits): Opened = new Opened(backend, limits, None)
    def paged(id: String, chunks: Int): SourceProjection = source(id, "", Set("reader", "writer")).copy(chunks = (0 until chunks).map(n => InputChunk(s"c$n", s"alpha $n", provenance)).toList)
    val entries = under(production)
    entries.refused(_.put(labelled("nine", 9)))
    entries.counts(1, 10)(_.put(labelled("eight", 8)))
    // Four index entries of the document and one of each page: seven pages are an entry too many.
    val pages = under(production.copy(pageChunks = 1))
    pages.refused(_.put(paged("seven", 7)))
    pages.counts(7, 10)(_.put(paged("six", 6)))
    val bytes = under(production.copy(unitBytes = 4096))
    bytes.refused(_.put(source("long", "alpha " * 800, Set("reader"))))
    entries.unit(_.put(paged("vectors", 40)))
    val claim = bytes.claimOf("vectors")
    // A vector of three components counts 140 bytes and a page 128: thirty in one page are beyond 4 096 bytes, twenty-eight are 4 048.
    val (vectorBytes, pageBytes) = (3L * RetrievalWrites.ComponentBytes + RetrievalWrites.VectorFraming, RetrievalWrites.PageFraming.toLong)
    assertEquals((vectorBytes, pageBytes), (140L, 128L))
    bytes.refused(_.accept(claim, 0, List.fill(30)(vector)))
    bytes.refused { unit => unit.accept(claim, 0, List.fill(20)(vector)); unit.accept(claim, 20, List.fill(10)(vector)) }
    // The bytes are the unit's: two views of one unit, and a view of another bound of bytes, add to one count.
    bytes.refusedUnit { unit => bytes.adapter.on(unit).accept(claim, 0, List.fill(20)(vector)); bytes.adapter.on(unit).accept(claim, 20, List.fill(10)(vector)) }
    bytes.refusedUnit { unit => entries.adapter.on(unit).accept(claim, 0, List.fill(20)(vector)); bytes.adapter.on(unit).accept(claim, 20, List.fill(10)(vector)) }
    val exact = (pageBytes + 28 * vectorBytes).toInt
    under(production.copy(unitBytes = exact - 1)).refused(_.accept(claim, 0, List.fill(28)(vector)))
    assertEquals(backend.counted(under(production.copy(unitBytes = exact)).adapter, 1, 1)(_.accept(claim, 0, List.fill(28)(vector))), (true, exact.toLong))
    // Another unit begins at nothing.
    assertEquals(backend.counted(bytes.adapter, 1, 1)(_.accept(claim, 28, List.fill(12)(vector))), (true, pageBytes + 12 * vectorBytes))
    backend.consistent()
  }

  database.test("what the calls about one source declare: a claim, a renewal, a return and an attribution their source's document; a new head its pages beside; a publication, a removal and a purge the pages that lose their last name, by their names; and each the entries of the document that go: its place in the queue where that changes, and its labels where it is removed") { db =>
    val policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
    // Two chunks a page: a head of three chunks is two pages. A source of two labels has four index entries.
    val opened = new Opened(db, production.copy(pageChunks = 2))
    val controlled = new Opened(opened.backend, production.copy(pageChunks = 2), Some(policy))
    def version(n: Int): SourceProjection = source("one", "", Set("reader", "writer")).copy(version = s"version-$n", chunks = (0 until 3).map(c => InputChunk(s"c$c", s"alpha $n $c", provenance)).toList)
    val t0 = Instant.parse("2030-01-01T00:00:00Z")
    opened.counts(3, 6)(_.put(version(1)))
    val first = opened.claim()
    opened.counts(1, 4)(_.renew(first, 600))
    opened.counts(1, 4)(_.fail(first, t0))
    val again = opened.unit(_.claim(600, t0.plusSeconds(2))).get
    opened.counts(1, 1)(_.accept(again, 0, List.fill(3)(vector)))
    // The first publication replaces none; the job leaves the queue.
    opened.counts(1, 5)(_.publish(again))
    // In an account-controlled index over the same documents the publication has no owners yet: its attribution is one write.
    controlled.counts(1, 4)(_.backfillPublishedOwners("one")(_ => Set("owner")))
    // The publication keeps the earlier head's pages and its job's vectors; the new job enters the queue.
    opened.counts(3, 7)(_.put(version(2)))
    val second = opened.claim()
    opened.unit(_.accept(second, 0, List.fill(3)(vector)))
    // The earlier publication's two pages of chunks and its page of vectors go.
    opened.counts(4, 8)(_.publish(second))
    // The two pages of chunks go and the job's vectors are kept; the document it leaves has three entries, and its two labels go.
    opened.counts(3, 7)(_.remove("one"))
    // A new head's two pages, and the page of the superseded job's vectors goes; the entry of an audience without a label goes, and the job enters the queue.
    opened.counts(4, 9)(_.put(version(2)))
    // The document, two pages of chunks and the page its job's vectors would be in.
    opened.counts(4, 7)(_.purge("one"))
    assertEquals(opened.stored, (0, 0, 0))
  }
}
