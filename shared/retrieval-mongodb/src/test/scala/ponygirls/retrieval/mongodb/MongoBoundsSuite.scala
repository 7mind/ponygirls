package ponygirls.retrieval.mongodb

import java.time.Instant
import ponygirls.auth.IndexingPolicy
import ponygirls.mongodb.{MongoStore, ServerSuite, Stored, TestDatabase}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** The bound of a unit on this store, against the owned server: what each call counts of documents, index entries and
  * bytes, and that a call beyond a bound fails `unit-too-large` before its first write, at the production bounds
  * where the refusal costs little and at small ones elsewhere. Each case has a database of its own. */
final class MongoBoundsSuite extends ServerSuite {
  import ControlledFixtures.{profile, provenance, source, vector}
  private val Window = CandidatePolicy.candidatesPerLeg
  private val production = RetrievalLimits.production
  private val MiB = 1024 * 1024
  private def small(id: String): SourceProjection = source(id, "alpha", Set("reader"))
  private def labelled(id: String, labels: Int): SourceProjection = source(id, "", (1 to labels).map(n => f"label-$n%06d").toSet).copy(chunks = Nil)
  /** The index of one namespace of a backend under `limits`: several of them over one backend are views of the same
    * documents under different bounds. */
  private final class Opened(val backend: MongoBackend, limits: RetrievalLimits, policy: Option[IndexingPolicy]) {
    def this(db: TestDatabase, limits: RetrievalLimits) = this(new MongoBackend(db, db.store()), limits, None)
    private val db = backend.db
    val adapter: MongoRetrieval = backend.adapter("bounds", Some(profile), Window, policy, limits)
    /** A unit of one view's calls: what the view counted. */
    def unit(work: RetrievalUnit => Any): Written = backend.store.write { opened =>
      val view = new RetrievalWrites(adapter, opened)
      work(view)
      view.written
    }
    def claim(): WorkClaim = backend.store.write(adapter.on(_).claim(600, Instant.now())).getOrElse(fail("no job is due"))
    /** The claim of the job of the source `id`: the jobs of the sources before it are claimed on the way. */
    def claimOf(id: String): WorkClaim = Iterator.continually(claim()).find(_.sourceId == id).get
    def refused(work: RetrievalUnit => Any): Unit = {
      val before = held
      assertEquals(intercept[StorageFailure](unit(work)).failureClass, StorageFailureClass.UnitTooLarge)
      assertEquals(held, before, "the refused unit wrote nothing")
    }
    private def count(collection: String): Int = db.rows(collection).size
    /** How many documents each collection of the index holds: sources, pages of chunks, pages of vectors. */
    def stored: (Int, Int, Int) = (count(MongoRetrieval.Sources), count(MongoRetrieval.Chunks), count(MongoRetrieval.Vectors))
    /** The head of the store, which every unit that wrote moved, and what the collections hold. */
    def held: (Long, (Int, Int, Int)) = (backend.store.read(_.head), stored)
  }

  test("the production bounds: the runtime's documents and index entries of a unit, 32 MiB of a unit's bytes, pages of 256 chunks and of 8 MiB, pages of 64 vectors; bounds that are not positive, and a page larger than a document, are config") {
    assertEquals(production, RetrievalLimits(MongoStore.UnitDocuments, MongoStore.UnitIndexEntries, 32 * MiB, 256, 8 * MiB))
    assertEquals((production.unitDocuments, production.unitIndexEntries, MongoRetrieval.PageVectors), (25000, 100000, 64))
    production.validate()
    List(production.copy(unitDocuments = 0), production.copy(unitIndexEntries = 0), production.copy(unitBytes = 0), production.copy(pageChunks = 0), production.copy(pageBytes = 0),
      production.copy(pageBytes = MongoStore.DocumentBytes + 1)).foreach { limits =>
      assertEquals(intercept[RetrievalError](limits.validate()).code, "config", limits.toString)
      assertEquals(intercept[RetrievalError](new MongoRetrieval("bounds", None, Window, None, limits)).code, "config", limits.toString)
    }
  }

  database.test("under the production bounds putAll of 12 501 small new sources is refused unit-too-large before any write and 12 500 are written; of those, purgeAll of 8 334 is refused before any delete and 8 333 are purged") { db =>
    val opened = new Opened(db, production)
    val sources = (1 to 12501).map(n => small(f"source-$n%05d"))
    opened.refused(_.putAll(sources))
    // A source's document and the page of its one chunk; three index entries of the document and the page's one.
    assertEquals(opened.unit(_.putAll(sources.init)).copy(bytes = 0L), Written(25000, 50000, 0))
    assertEquals(opened.stored, (12500, 12500, 0))
    // A source's document, the page of its chunk and the page that its job's vector would be in.
    val ids = sources.map(_.id)
    opened.refused(_.purgeAll(ids.take(8334)))
    assertEquals(opened.unit(_.purgeAll(ids.take(8333))).copy(bytes = 0L), Written(24999, 41665, 0))
    assertEquals(opened.stored, (4167, 4167, 0))
    opened.backend.consistent()
  }

  database.test("under the production bounds a source of 99 999 labels is refused by its index entries, as a new source and where the index holds it with fewer, and one of 99 998 is written; a source whose chunks are 33 MiB is refused by its bytes; a source whose document is beyond what a document holds is refused") { db =>
    val opened = new Opened(db, production)
    opened.refused(_.put(labelled("labelled", 99999)))
    assertEquals(opened.unit(_.put(labelled("labelled", 99998))).copy(bytes = 0L), Written(1, 100000, 0))
    // The head is kept: the one document that would be written has an entry too many.
    opened.refused(_.put(labelled("labelled", 99999)))
    val text = "lorem ipsum dolor sit amet " * (33 * MiB / 5 / 27)
    opened.refused(_.put(source("heavy", "", Set("reader")).copy(chunks = (0 until 5).map(n => InputChunk(s"c$n", text, provenance)).toList)))
    opened.refused(_.put(source("wide", "", (1 to 5).map(n => s"$n" * (4 * MiB)).toSet).copy(chunks = Nil)))
    assertEquals(opened.stored, (1, 0, 0))
  }

  database.test("the count is the view's, of every call it made in the unit: the call that would take it beyond a bound is the one refused, whatever it would write alone, and nothing of the unit is kept; documents, index entries and bytes are each a bound") { db =>
    val few = new Opened(db, production.copy(unitDocuments = 10))
    assertEquals(few.stored, (0, 0, 0))
    few.refused(_.putAll((1 to 6).map(n => small(s"together-$n"))))
    few.refused(unit => (1 to 6).foreach(n => unit.put(small(s"apart-$n"))))
    assertEquals(few.unit(unit => (1 to 5).foreach(n => unit.put(small(s"kept-$n")))).copy(bytes = 0L), Written(10, 20, 0))
    // Each of the five has three documents by name: itself, a page of chunks, a page of vectors.
    few.refused(_.purgeAll((1 to 4).map(n => s"kept-$n")))
    few.refused(unit => (1 to 4).foreach(n => unit.purge(s"kept-$n")))
    assertEquals(few.unit(_.purgeAll((1 to 3).map(n => s"kept-$n"))).copy(bytes = 0L), Written(9, 15, 0))
    assertEquals(few.stored, (2, 2, 0))
  }

  database.test("with small bounds of index entries and of bytes: a source's labels, a head's pages, a head's text and the vectors of an acceptance are refused beyond them and written within them; a second acceptance of a view is counted with its first") { db =>
    val backend = new MongoBackend(db, db.store())
    def under(limits: RetrievalLimits): Opened = new Opened(backend, limits, None)
    def paged(id: String, chunks: Int): SourceProjection = source(id, "", Set("reader", "writer")).copy(chunks = (0 until chunks).map(n => InputChunk(s"c$n", s"alpha $n", provenance)).toList)
    val entries = under(production.copy(unitIndexEntries = 10))
    entries.refused(_.put(labelled("nine", 9)))
    assertEquals(entries.unit(_.put(labelled("eight", 8))).copy(bytes = 0L), Written(1, 10, 0))
    // Four index entries of the document and one of each page: seven pages are an entry too many.
    val pages = under(production.copy(unitIndexEntries = 10, pageChunks = 1))
    pages.refused(_.put(paged("seven", 7)))
    assertEquals(pages.unit(_.put(paged("six", 6))).copy(bytes = 0L), Written(7, 10, 0))
    val bytes = under(production.copy(unitBytes = 4096))
    bytes.refused(_.put(source("long", "alpha " * 800, Set("reader"))))
    under(production).unit(_.put(paged("vectors", 40)))
    val claim = bytes.claimOf("vectors")
    // A vector of three components counts 140 bytes and a page 128: thirty in one page are beyond 4 096 bytes, twenty-eight within.
    val (vectorBytes, pageBytes) = (3L * RetrievalWrites.ComponentBytes + RetrievalWrites.VectorFraming, RetrievalWrites.PageFraming.toLong)
    assertEquals((vectorBytes, pageBytes), (140L, 128L))
    bytes.refused(_.accept(claim, 0, List.fill(30)(vector)))
    bytes.refused { unit => unit.accept(claim, 0, List.fill(20)(vector)); unit.accept(claim, 20, List.fill(10)(vector)) }
    assertEquals(bytes.unit(_.accept(claim, 0, List.fill(28)(vector))), Written(1, 1, pageBytes + 28 * vectorBytes))
    // The count is of a view in its unit: another unit begins at nothing.
    assertEquals(bytes.unit(_.accept(claim, 28, List.fill(12)(vector))), Written(1, 1, pageBytes + 12 * vectorBytes))
    backend.consistent()
  }

  database.test("what the calls that cannot exceed alone count: a claim, a renewal, a return and an attribution write their source's document; a new head adds its pages; a publication, a removal and a purge delete the pages that lose their last name, counted by their names") { db =>
    val policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
    // Two chunks a page: a head of three chunks is two pages. A source of two labels has four index entries.
    val opened = new Opened(db, production.copy(pageChunks = 2))
    val controlled = new Opened(opened.backend, production.copy(pageChunks = 2), Some(policy))
    def version(n: Int): SourceProjection = source("one", "", Set("reader", "writer")).copy(version = s"version-$n", chunks = (0 until 3).map(c => InputChunk(s"c$c", s"alpha $n $c", provenance)).toList)
    def counted(work: RetrievalUnit => Any): (Long, Long) = { val written = opened.unit(work); (written.documents, written.entries) }
    val t0 = Instant.parse("2030-01-01T00:00:00Z")
    assertEquals(counted(_.put(version(1))), (3L, 6L), "a document and two pages")
    val first = opened.claim()
    assertEquals(counted(_.renew(first, 600)), (1L, 4L))
    assertEquals(counted(_.fail(first, t0)), (1L, 4L))
    val again = opened.backend.store.write(opened.adapter.on(_).claim(600, t0.plusSeconds(2))).get
    assertEquals(counted(_.accept(again, 0, List.fill(3)(vector))), (1L, 1L), "one page of vectors")
    assertEquals(counted(_.publish(again)), (1L, 4L), "the first publication replaces none")
    // In an account-controlled index over the same documents the publication has no owners yet: its attribution is one write.
    assertEquals(controlled.unit(_.backfillPublishedOwners("one")(_ => Set("owner"))).copy(bytes = 0L), Written(1, 4, 0))
    assertEquals(counted(_.put(version(2))), (3L, 6L), "the publication keeps the earlier head's pages and its job's vectors")
    val second = opened.claim()
    opened.unit(_.accept(second, 0, List.fill(3)(vector)))
    assertEquals(counted(_.publish(second)), (4L, 7L), "the earlier publication's two pages of chunks and its page of vectors go")
    assertEquals(counted(_.remove("one")), (3L, 5L), "the two pages of chunks go and the job's vectors are kept; a removed source has no audience, so three entries")
    assertEquals(counted(_.put(version(2))), (4L, 7L), "a new head's two pages, and the page of the superseded job's vectors goes")
    assertEquals(counted(_.purge("one")), (4L, 7L), "the document, two pages of chunks and the page its job's vectors would be in")
    assertEquals(opened.stored, (0, 0, 0))
  }
}
