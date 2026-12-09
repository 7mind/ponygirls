package ponygirls.retrieval.mongodb

import java.time.Instant
import org.bson.BsonDocument
import ponygirls.auth.{IndexingChoice, IndexingPolicy}
import ponygirls.mongodb.{Doc, MongoLimits, MongoStore, ServerSuite, TestDatabase, WriteUnit}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** The bound of a unit on this store, against the owned server. The count of documents and index entries is the
  * unit's: what each call declares to it, that the declarations of every view and of the caller add up, and that a
  * call beyond the store's bound of a unit fails `unit-too-large` before its first write, at the production bounds
  * where the refusal costs little and at small ones elsewhere. A projection is admitted only where a unit has the
  * room, in documents and index entries, that its source needs to be removed, purged and replaced; that this room
  * is closed is also held without the server, over many histories of one document. The count of bytes is of the
  * indexes' own writes, for a unit, and the room is not of bytes. Each case that uses the server has a database of
  * its own. */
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
  /** How many documents each collection of an index holds on the database: sources, pages of chunks, pages of vectors. */
  private def stored(db: TestDatabase): (Int, Int, Int) = (db.rows(MongoRetrieval.Sources).size, db.rows(MongoRetrieval.Chunks).size, db.rows(MongoRetrieval.Vectors).size)
  /** The index of one namespace of a backend under `limits`: several of them over one backend are views of the same
    * documents under different bounds of the library. */
  private final class Opened(val backend: MongoBackend, limits: RetrievalLimits, policy: Option[IndexingPolicy]) {
    def this(db: TestDatabase, limits: RetrievalLimits) = this(new MongoBackend(db, db.store()), limits, None)
    private val db = backend.db
    val adapter: MongoRetrieval = backend.adapter("bounds", Some(profile), Window, policy, limits)
    /** A unit of one view's calls. */
    def unit[A](work: RetrievalUnit => A): A = backend.store.write(opened => work(adapter.on(opened)))
    /** A unit of one view's calls for which the library declares exactly so much ([[MongoBackend.counted]]). */
    def counts(documents: Long, entries: Long)(work: RetrievalUnit => Any): Unit = { backend.counted(adapter, documents, entries)(work); () }
    /** [[counts]], answering the documents and the index entries that the unit wrote and deleted ([[MongoBackend.writing]]). */
    def writing(documents: Long, entries: Long)(work: RetrievalUnit => Any): (Long, Long) = backend.writing(adapter, documents, entries)(work)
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
    def stored: (Int, Int, Int) = MongoBoundsSuite.this.stored(db)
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

  database.test("a batch is bounded by the unit: under the production bounds of the store putAll of 12 501 small new sources is refused unit-too-large before any write and 12 500 are written; of those, purgeAll of 8 334 is refused before any delete and 8 333 are purged") { db =>
    val opened = new Opened(db, production)
    val sources = (1 to 12501).map(n => small(f"source-$n%05d"))
    opened.refused(_.putAll(sources))
    // A first projection also admits the namespace's rule document. It cannot fit beside this exact-full batch.
    opened.refused(_.putAll(sources.init))
    opened.unit(_.put(labelled("bind-rule", 1)))
    opened.unit(_.purge("bind-rule"))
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

  database.test("under the production bounds of the store the largest audience of one source is 49 998 labels, and 49 996 where its head is a page of chunks and its job a page of vectors: one label more is refused at the projection; the source of the most labels is replaced by one of as many other labels while it is new, while it is published and after its removal, and it is removed and purged, each in one unit; a source whose chunks are 33 MiB is refused by its bytes, and one whose document is beyond what a document holds is refused") { db =>
    val opened = new Opened(db, production)
    def most(version: Int, audience: Set[String]): SourceProjection = labelled("most", audience).copy(version = s"version-$version")
    opened.refused(_.put(most(1, labels(1 to 49999))))
    // Its document has 50 000 index entries. The room it needs is that of a replacement: such a document, and the 49 998 labels and the place in the queue that go.
    opened.counts(2, 99999)(_.put(most(1, labels(1 to 49998))))
    // The same head with one label more.
    opened.refused(_.put(most(1, labels(1 to 49999))))
    opened.counts(1, 99999)(_.put(most(2, labels(50001 to 99998))))
    val claim = opened.claimOf("most")
    opened.counts(1, 50001)(_.publish(claim))
    opened.counts(1, 99999)(_.put(most(3, labels(1 to 49998))))
    // A removal takes the labels and the place in the queue away and leaves a document of three entries.
    opened.counts(1, 50002)(_.remove("most"))
    opened.counts(1, 99999)(_.put(most(3, labels(1 to 49998))))
    opened.counts(1, 50000)(_.purge("most"))
    // With a chunk: a replacement writes a page and deletes at the most three, the pages of a parked head, of its job and of the head
    // that was indexed before it; and the purge of a document that names three heads and two jobs deletes five pages, six documents.
    opened.refused(_.put(source("paged", "alpha", labels(1 to 49997))))
    opened.counts(6, 99999)(_.put(source("paged", "alpha", labels(1 to 49996))))
    val text = "lorem ipsum dolor sit amet " * (33 * MiB / 5 / 27)
    opened.refused(_.put(source("heavy", "", Set("reader")).copy(chunks = (0 until 5).map(n => InputChunk(s"c$n", text, provenance)).toList)))
    opened.refused(_.put(source("wide", "", (1 to 5).map(n => s"$n" * (4 * MiB)).toSet).copy(chunks = Nil)))
    assertEquals(opened.stored, (1, 1, 0))
    opened.backend.consistent()
  }

  database.test("a projection leaves its source removable and purgeable, each in one unit, and replaceable by one as large as far as documents and index entries go: where a unit of the store is 18 documents and 39 index entries, the largest source a projection admits has ten labels and five pages of chunks, and one label more, or one page more, is refused and nothing of it is written; that source is replaced by one as large while it is new, after its removal, while it is published, while its owner refuses and when the owner allows again, and it is purged; the two largest calls about it are a unit of the store each, its purge where its document names the most, which is 18 documents, and its replacement over a parked head whose job was superseded, which is 39 index entries") { db =>
    val policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
    val backend = new MongoBackend(db, bounded(db, 18, 39))
    // A chunk a page: a head of five chunks is five pages of chunks, and its job's vectors are one page.
    val paged = production.copy(pageChunks = 1)
    val opened = new Opened(backend, paged, Some(policy))
    // The same documents through an index without a profile, account-controlled too: its projections queue no job.
    val lexical = backend.adapter("bounds", None, Window, Some(policy), paged)
    def large(version: Int, audience: Int = 10, chunks: Int = 5): SourceProjection = source("large", "", labels(version * 100 + 1 to version * 100 + audience))
      .copy(version = s"version-$version", owners = Set("owner"), chunks = (0 until chunks).map(n => InputChunk(s"c$n", s"alpha $version $n", provenance)).toList)
    def parked: Vector[Boolean] = backend.sources("bounds").map(_._2.parked)
    // The room it needs. In documents: the purge of its document when that names the chunks of three such heads and the vectors of two
    // such jobs, seventeen pages. In index entries: a replacement as large over a parked head, which writes a document of twelve entries
    // and five pages, takes ten labels and the place in the queue away, and deletes the eleven pages of the parked head, of its job and
    // of the head that was indexed before it.
    opened.refused(_.put(large(1, audience = 11)))
    opened.refused(_.put(large(1, chunks = 6)))
    opened.counts(18, 39)(_.put(large(1)))
    // Replaced while it is new: the five pages of its head and the page its job's vectors would be in go.
    opened.counts(18, 39)(_.put(large(2)))
    assertEquals(opened.stored, (1, 5, 0))
    // Removed: its chunks go, with the ten labels and the place in the queue; and projected again.
    opened.counts(6, 19)(_.remove("large"))
    assertEquals(opened.stored, (1, 0, 0))
    opened.counts(18, 39)(_.put(large(3)))
    val claim = opened.claim()
    opened.counts(1, 1)(_.accept(claim, 0, List.fill(5)(vector)))
    opened.counts(1, 13)(_.publish(claim))
    // Replaced while it is published: the publication keeps its pages beside the new head's.
    opened.counts(18, 39)(_.put(large(4)))
    assertEquals(opened.stored, (1, 10, 1))
    // Replaced while its owner refuses: the head is parked, and the document names the chunks of three heads.
    backend.choose(policy, "owner", IndexingChoice.Disable)
    opened.counts(18, 39)(_.put(large(5)))
    assertEquals((opened.stored, parked), ((1, 15, 1), Vector(true)))
    // Replaced when the owner allows again: the document and five pages are written, and the eleven pages of the parked head, of its
    // job and of the head that was indexed before it are deleted. The job of the new head has the place in the queue of the parked one's.
    backend.choose(policy, "owner", IndexingChoice.Enable)
    assertEquals(opened.writing(18, 39)(_.put(large(6))), (17L, 38L))
    assertEquals((opened.stored, parked), ((1, 10, 1), Vector(false)))
    // Parked through the index without a profile, which supersedes the job and takes it out of the queue; then replaced through the
    // index with the profile: as before, and the place in the queue is written. That is every index entry of a unit.
    backend.choose(policy, "owner", IndexingChoice.Disable)
    backend.counted(lexical, 18, 39)(_.put(large(7)))
    assertEquals((opened.stored, parked), ((1, 15, 1), Vector(true)))
    backend.choose(policy, "owner", IndexingChoice.Enable)
    assertEquals(opened.writing(18, 39)(_.put(large(8))), (17L, 39L))
    assertEquals((opened.stored, parked), ((1, 10, 1), Vector(false)))
    // Parked again, and purged where its document names the most, fifteen pages of chunks and two of vectors by their names: that is
    // every document of a unit.
    backend.choose(policy, "owner", IndexingChoice.Disable)
    opened.counts(18, 39)(_.put(large(9)))
    assertEquals((opened.stored, parked), ((1, 15, 1), Vector(true)))
    opened.counts(18, 29)(_.purge("large"))
    assertEquals(opened.stored, (0, 0, 0))
    backend.consistent()
  }

  database.test("whatever a source of the largest size goes through, each call about it fits a unit of its own by its documents and index entries: for a source of many pages of chunks, for one of more pages of vectors and for one without chunks, each under a store whose unit is exactly the room of that source, through four indexes over the same documents (with a profile and without, account-controlled and not), one label more is refused; where the source's document names the most, the pages of three such heads' chunks and of two such jobs' vectors, its purge is every document of a unit, its replacement every index entry, and its removal, its publication, its attribution and its projection as large through each index, while the owner refuses and when the owner allows, are admitted; and of three hundred calls taken by chance none is refused for the size of its unit, and no document names more pages") { db =>
    val policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
    // Labels, chunks, and the chunks a page holds: five pages of chunks and one of vectors; one page of chunks and three of vectors; none.
    List((10, 5, 1), (4, 130, 256), (12, 0, 256)).zipWithIndex.foreach { case ((audience, chunks, pageChunks), shape) =>
      val (p, q) = ((chunks + pageChunks - 1) / pageChunks, (chunks + MongoRetrieval.PageVectors - 1) / MongoRetrieval.PageVectors)
      // The room, as the README states it.
      val room = (1 + 3 * p + 2 * q, math.max(4 + audience + 3 * p + 2 * q, 3 + 2 * audience + 3 * p + q))
      val backend = new MongoBackend(db, bounded(db, room._1, room._2))
      val (namespace, owner, limits) = (s"walk-$shape", s"owner-$shape", production.copy(pageChunks = pageChunks))
      val (embedding, controlled) = (backend.adapter(namespace, Some(profile), Window, None, limits), backend.adapter(namespace, Some(profile), Window, Some(policy), limits))
      val (lexical, lexicalControlled) = (backend.adapter(namespace, None, Window, None, limits), backend.adapter(namespace, None, Window, Some(policy), limits))
      val indexes = Vector(embedding, controlled, lexical, lexicalControlled)
      var versions = 0
      var last = Option.empty[SourceProjection]
      /** A source of the shape, each time of another version, other labels and other chunks. */
      def large(labelled: Int = audience): SourceProjection = {
        versions += 1
        last = Some(source("large", "", labels(versions * 100 + 1 to versions * 100 + labelled)).copy(version = s"version-$versions", owners = Set(owner),
          chunks = (0 until chunks).map(n => InputChunk(s"c$n", s"alpha $versions $n", provenance)).toList))
        last.get
      }
      def unit[A](index: MongoRetrieval)(work: RetrievalUnit => A): A = backend.store.write(opened => work(index.on(opened)))
      def choose(choice: IndexingChoice): Unit = backend.choose(policy, owner, choice)
      /** How many pages the source's document names. */
      def named: Int = backend.sources(namespace).map((_, held) => held.chunkPages.size + held.vectorPages.size).sum
      /** A claim through `index`, every vector of its job and its publication, each in a unit of its own: whether a job was due. */
      def published(index: MongoRetrieval): Boolean = unit(index)(_.claim(600, Instant.now())).fold(false) { claim =>
        if (claim.chunks.nonEmpty) unit(index)(_.accept(claim, 0, List.fill(claim.chunks.size)(vector)))
        unit(index)(_.publish(claim))
        true
      }
      /** Whatever the source's document is, makes it name the most: a head that is published, a head that is indexed in its place, and
        * a head that `parking` projects while the owner refuses, each with its job's vectors where the job is kept. */
      def filled(parking: MongoRetrieval): Unit = {
        choose(IndexingChoice.Enable)
        unit(embedding)(_.put(large()))
        assert(published(embedding), s"shape $shape")
        unit(embedding)(_.put(large()))
        choose(IndexingChoice.Disable)
        unit(parking)(_.put(large()))
        assertEquals((named, backend.sources(namespace).map(_._2.parked)), (3 * p + 2 * q, Vector(true)), s"shape $shape")
      }
      // Bind the rule before measuring the room for one source (which is one document for a chunkless source).
      val setup = db.store()
      setup.write(embedding.on(_).put(labelled("bind-rule", 1)))
      setup.write(embedding.on(_).purge("bind-rule"))
      assertEquals(intercept[StorageFailure](unit(embedding)(_.put(large(audience + 1)))).failureClass, StorageFailureClass.UnitTooLarge, s"shape $shape")
      // The two largest calls are a unit each: the purge by its documents; and by its index entries the replacement over a parked head
      // whose job an index without a profile superseded, which writes the place in the queue beside the labels it writes and takes away.
      filled(controlled)
      backend.counted(lexical, room._1, 2 + audience + 3 * p + 2 * q)(_.purge("large"))
      filled(lexicalControlled)
      assertEquals(backend.writing(embedding, room._1, room._2)(_.put(large())), ((1 + 3 * p + q).toLong, room._2.toLong), s"shape $shape")
      // Every other call about the document that names the most, whichever index parked its head.
      val closing = List[(String, () => Any)](
        "removal" -> (() => unit(lexical)(_.remove("large"))),
        "publication" -> (() => published(embedding)),
        "attribution to an owner" -> (() => unit(controlled)(_.backfillPublishedOwners("large")(_ => Set(owner)))),
        "attribution to no owner" -> (() => unit(controlled)(_.backfillPublishedOwners("large")(_ => Set.empty))),
        "the same version when the owner allows" -> (() => { choose(IndexingChoice.Enable); unit(controlled)(_.put(last.get)); unit(lexicalControlled)(_.put(last.get)) }),
        "the same version with other labels" -> (() => { choose(IndexingChoice.Enable); indexes.foreach(index => unit(index)(_.put(last.get.copy(audience = labels(1 to audience))))) })) ++
        indexes.zipWithIndex.flatMap { (index, n) =>
          List(s"projection through index $n while the owner refuses" -> (() => unit(index)(_.put(large()))),
            s"projection through index $n when the owner allows" -> (() => { choose(IndexingChoice.Enable); unit(index)(_.put(large())) }))
        }
      for (parking <- List(controlled, lexicalControlled); (name, call) <- closing) {
        filled(parking)
        try call() catch { case failed: StorageFailure => fail(s"shape $shape: $name", failed) }
        backend.consistent()
      }
      // Calls taken by chance: a projection as large through any of the four indexes, the owner's choice, a claim with its vectors and
      // its publication through an index with a profile, an attribution, a removal, a purge.
      val chance = new scala.util.Random(20261208L + shape)
      val made = scala.collection.mutable.Map.empty[String, Int].withDefaultValue(0)
      var most = 0
      (1 to 300).foreach { step =>
        val index = indexes(chance.nextInt(indexes.size))
        val call = chance.nextInt(10) match {
          case 0 | 1 | 2 => unit(index)(_.put(large())); "put"
          case 3 => choose(if (chance.nextBoolean()) IndexingChoice.Disable else IndexingChoice.Enable); "preference"
          case 4 | 5 | 6 => if (published(indexes(chance.nextInt(2)))) "publish" else "no claim"
          case 7 => unit(controlled)(_.backfillPublishedOwners("large")(_ => if (chance.nextBoolean()) Set(owner) else Set.empty)); "attribution"
          case 8 => unit(index)(_.remove("large")); "remove"
          case 9 => unit(index)(_.purge("large")); "purge"
        }
        made(call) += 1
        try backend.consistent() catch { case failed: AssertionError => fail(s"shape $shape, after step $step, a $call", failed) }
        most = math.max(most, named)
      }
      assert(List("put", "publish", "attribution", "remove", "purge").forall(made(_) >= 5), s"shape $shape: $made")
      assert(most <= 3 * p + 2 * q, s"shape $shape: $most")
    }
  }

  database.test("the room of a source counts what its document still names of a larger earlier one: a head of three pages of chunks needs 12 documents and 15 index entries alone, and 13 and 16 where its document names the three pages of vectors of an earlier job beside it; under a store of exactly that unit the source is replaced by one as large while its owner refuses, and then by one whose unit deletes the pages of both heads and of the earlier job, which is 13 documents and 16 index entries; the same where the earlier job is the publication's and the source is removed in between") { db =>
    val policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
    val (wide, narrow) = (new MongoBackend(db, db.store()), new MongoBackend(db, bounded(db, 13, 16)))
    // A chunk a page for the later heads; the earlier head is one page of 130 chunks, whose job's vectors are three pages.
    val paged = production.copy(pageChunks = 1)
    val embedding = wide.adapter("earlier", Some(profile), Window, None, production)
    def projection(id: String, version: Int, chunks: Int): SourceProjection = source(id, "", Set.empty).copy(version = s"version-$version", owners = Set("owner"),
      chunks = (0 until chunks).map(n => InputChunk(s"c$n", s"alpha $version $n", provenance)).toList)
    def lexical(backend: MongoBackend, policy: Option[IndexingPolicy]): MongoRetrieval = backend.adapter("earlier", None, Window, policy, paged)
    def write[A](work: RetrievalUnit => A): A = wide.store.write(unit => work(embedding.on(unit)))
    // Such a source alone, where nothing earlier is named.
    wide.counted(lexical(wide, None), 12, 15)(_.put(projection("alone", 1, 3)))
    wide.counted(lexical(wide, None), 4, 6)(_.purge("alone"))
    List("superseded", "published").foreach { id =>
      // The earlier source, with every vector of its job; in the second history it is published.
      write(_.put(projection(id, 1, 130)))
      val claim = write(_.claim(600, Instant.now())).getOrElse(fail("no job is due"))
      write(_.accept(claim, 0, List.fill(130)(vector)))
      if (id == "published") write(_.publish(claim))
      assertEquals(stored(db), (1, 1, 3), id)
      // Projected with three chunks through an index without a profile: the job is kept, superseded or complete, and its vectors stay named.
      wide.counted(lexical(wide, None), 13, 16)(_.put(projection(id, 2, 3)))
      if (id == "published") {
        // Removed: the chunks of the head and of the publication go, and the job's vectors stay until the next job.
        assertEquals(stored(db), (1, 4, 3))
        narrow.counted(lexical(narrow, None), 5, 7)(_.remove(id))
        assertEquals(stored(db), (1, 0, 3))
        narrow.counted(lexical(narrow, None), 13, 16)(_.put(projection(id, 3, 3)))
      }
      assertEquals(stored(db), (1, 3, 3), id)
      // Replaced by one as large while its owner refuses, through an account-controlled index: the head is parked beside the indexed one.
      narrow.choose(policy, "owner", IndexingChoice.Disable)
      narrow.counted(lexical(narrow, Some(policy)), 13, 16)(_.put(projection(id, 4, 3)))
      assertEquals((stored(db), narrow.sources("earlier").map(_._2.parked)), ((1, 6, 3), Vector(true)), id)
      // Replaced through the index with the profile: the document, three pages written, and the six pages of both heads and the three
      // of the earlier job deleted; three entries of the document, its place in the queue, and one for each page.
      narrow.counted(narrow.adapter("earlier", Some(profile), Window, None, paged), 13, 16)(_.put(projection(id, 5, 3)))
      assertEquals(stored(db), (1, 3, 0), id)
      narrow.choose(policy, "owner", IndexingChoice.Enable)
      narrow.counted(lexical(narrow, None), 5, 7)(_.purge(id))
      assertEquals(stored(db), (0, 0, 0), id)
      narrow.consistent()
    }
  }

  test("the room of a source is closed, held without a server on what the calls leave of a source's document and on what they count: from a document of any history, a unit of exactly the room that its last projection needs holds every later call about the source, and no later projection that is no larger needs more; 20 000 histories taken by chance, of sources of eight shapes and three audiences, projected through indexes with a profile and without, parked and not, claimed, published, attributed, removed and purged") {
    val chance = new scala.util.Random(20261209L)
    /** The labels of an audience, the pages of a head's chunks and the pages of its job's vectors. */
    final case class Size(labels: Int, pages: Int, vectors: Int) { def within(other: Size): Boolean = labels <= other.labels && pages <= other.pages && vectors <= other.vectors }
    val sizes = for (labels <- Vector(0, 1, 3); (pages, vectors) <- Vector((0, 0), (1, 1), (1, 4), (2, 1), (4, 1), (2, 2), (7, 3), (3, 7))) yield Size(labels, pages, vectors)
    val Profile = "profile"
    val absent = SourceDoc("", "", "", 0L, None, parked = false, None, eligible = true, archived = false, None, Vector.empty, Vector.empty, Vector.empty, None, None, None, "")
    var ids = 0
    def id(): String = { ids += 1; s"id-$ids" }
    def pick[A](among: Vector[A]): A = among(chance.nextInt(among.size))
    def often(tenths: Int): Boolean = chance.nextInt(10) < tenths
    (1 to 20000).foreach { history =>
      var held = Option.empty[SourceDoc]
      // The size of each version that was projected: the same version again has the chunks it had.
      val versions = scala.collection.mutable.Map.empty[String, Size]
      // The room of the projection that the rest of the history is held to: none while the history is free.
      var room = Option.empty[(Long, Long)]
      val calls = Vector.newBuilder[String]
      /** A call that leaves `next` of the document, adds so many pages and, a projection, asks for the room `asked`: where it changes
        * anything it declares what it writes and deletes ([[Change.counted]]) or, where that is more, the room. */
      def leave(call: String, next: Option[SourceDoc], pages: Int = 0, asked: (Long, Long) = (0L, 0L)): Unit = {
        val change = Change("key", held, next, Vector.fill(pages)(new BsonDocument() -> 0L))
        if (!change.nothing) declare(s"$call leaving $next", (math.max(change.counted._1, asked._1), math.max(change.counted._2, asked._2)))
        held = next
      }
      def declare(call: String, declared: (Long, Long)): Unit = {
        calls += s"$call: $declared"
        room.foreach(bound => assert(declared._1 <= bound._1 && declared._2 <= bound._2, s"history $history, beyond the room $bound:\n${calls.result().mkString("\n")}"))
      }
      /** A projection through an index with a profile or without, account-controlled or not, as `RetrievalWrites.change` makes it. */
      def project(version: String, size: Size): Unit = {
        val (target, controlled) = (if (often(6)) Profile else "", often(5))
        val owners = if (controlled && often(7)) Vector("owner") else Vector.empty
        val allowed = owners.isEmpty || often(5)
        val audience = held.map(_.audience).filter(kept => kept.size == size.labels && often(3)).getOrElse(Vector.fill(size.labels)(id()))
        val projected = held.getOrElse(absent).copy(eligible = often(9), owners = owners, audience = audience)
        versions(version) = size
        if (held.forall(document => document.version != version || document.target != target || document.head.isEmpty)) {
          val next = projected.headed(version, "digest", target, Head(id(), size.vectors * MongoRetrieval.PageVectors, Vector.range(0, size.pages)), !allowed, Option.when(target == Profile)((id(), id())))
          leave(s"projection of $size", Some(next), size.pages, next.need)
        } else {
          val next = if (projected.parked && allowed) projected.settled else projected
          leave(s"projection of $size, its head kept", Some(next), 0, next.need)
        }
      }
      def step(among: Vector[Size]): Unit = chance.nextInt(12) match {
        case 0 | 1 | 2 | 3 =>
          held.filter(_ => often(3)).map(_.version) match {
            case Some(version) => val size = versions(version).copy(labels = pick(among).labels); if (among.contains(size)) project(version, size)
            case None => project(id(), pick(among))
          }
        case 4 => // a claim through an index with a profile
          for (document <- held; job <- document.job if document.queue.contains(Profile) && document.head.nonEmpty)
            leave("claim", Some(document.copy(job = Some(job.copy(state = JobState.Running, attempts = job.attempts + 1, fence = job.fence + 1)))))
        case 5 | 6 => // a publication, by the claim of the job
          for (document <- held; job <- document.job; head <- document.head if document.queue.contains(Profile))
            leave("publication", Some(document.published(id(), Profile, "space", job.copy(state = JobState.Running), head)))
        case 7 => // the return of a claim
          for (document <- held; job <- document.job if job.state == JobState.Running) leave("return", Some(document.copy(job = Some(job.copy(state = JobState.Queued)))))
        case 8 => // an acceptance: a page for each page of the job's vectors at the most
          for (document <- held; job <- document.job if job.state == JobState.Running && job.pages.nonEmpty) { val pages = 1L + chance.nextInt(job.pages.size); declare("acceptance", (pages, pages)) }
        case 9 => // an attribution through an account-controlled index, to an owner or to none
          for (document <- held; published <- document.pub if published.owners.isEmpty) {
            if (often(5)) leave("attribution", Some(document.copy(pub = Some(published.copy(owners = Vector("owner"))))))
            else if (document.target == Profile && document.owners.nonEmpty && document.job.exists(done => done.epoch == document.epoch && done.state == JobState.Complete))
              leave("attribution that queues a job", Some(document.queuedAgain(id(), id(), Profile)))
          }
        case 10 => held.foreach(document => leave("removal", Some(document.removed)))
        case 11 => if (held.nonEmpty) leave("purge", None)
      }
      (1 to chance.nextInt(15)).foreach(_ => step(sizes))
      // The projection whose room the rest is held to, of a new version, and what may follow it: projections that are no larger.
      val size = pick(sizes)
      project(id(), size)
      room = held.map(_.need)
      val within = sizes.filter(_.within(size))
      (1 to 26).foreach(_ => step(within))
    }
  }

  database.test("an index entry that a call deletes counts as one that it writes: three sources of 40 000 labels each are not removed in one unit, two of them are, and the third in another; a projection that puts fewer other labels in the place of labels counts both, and one that only takes labels away counts each once") { db =>
    val opened = new Opened(db, production)
    // A new source declares the room it needs, which is more than it writes: the 40 002 entries of its document, and the 40 000 labels and the place in the queue that go when it is replaced.
    opened.counts(2, 80003)(_.put(labelled("first", 40000))) // The first write also binds the namespace's rule.
    List("second", "third").foreach(id => opened.counts(1, 80003)(_.put(labelled(id, 40000))))
    opened.refused(unit => List("first", "second", "third").foreach(unit.remove))
    // The document a removal leaves has no label and no place in the queue: its three entries, the 40 000 that go, and the place it had in the queue.
    opened.counts(2, 80008) { unit => unit.remove("first"); unit.remove("second") }
    opened.counts(1, 40004)(_.remove("third"))
    opened.counts(1, 90003)(_.put(labelled("fourth", 45000)))
    // Other labels in the place of more: the 20 002 entries of the document it leaves and the 45 000 that go, which is more than the room it needs.
    opened.counts(1, 65002)(_.put(labelled("fourth", labels(100001 to 120000))))
    // Fewer of its labels: the 5 002 entries of the document it leaves and the 15 000 that go.
    opened.counts(1, 20002)(_.put(labelled("fourth", labels(100001 to 105000))))
    assertEquals(opened.stored, (4, 0, 0))
    opened.backend.consistent()
  }

  database.test("the count is the unit's: of every call that every view of every index makes in it, of the ledger's adoptions, and of what the caller declares for its own writes; the call that would take it beyond the store's bound of a unit is the one refused, whatever it would write alone, and nothing of the unit is kept") { db =>
    // A store whose units write six documents, the room that one small source needs: its document and its page are two.
    val six = new Opened(new MongoBackend(db, bounded(db, 6, 100000)), production, None)
    six.refusedUnit { unit => List("a", "b", "c", "d").foreach(id => six.adapter.on(unit).put(small(id))) }
    six.refused(_.putAll(List("a", "b", "c", "d").map(small)))
    six.refused(_.putAll(List("a", "b", "c").map(small)))
    six.unit(_.put(labelled("bind-rule", 1)))
    six.unit(_.purge("bind-rule"))
    six.backend.store.write { unit => List("a", "b", "c").foreach(id => six.adapter.on(unit).put(small(id))) }
    assertEquals(six.stored, (3, 3, 0))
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
    few.backend.store.write { unit => beside.on(unit).put(labelled("bind-rule", 1)); beside.on(unit).purge("bind-rule") }
    few.backend.store.write { unit => own(unit, "one", "two"); (1 to 3).foreach(n => few.adapter.on(unit).put(small(s"kept-$n"))); beside.on(unit).put(small("kept-4")) }
    assertEquals((few.stored, db.rows("callers").size), ((7, 7, 0), 2))
    // Each of the sources has three documents by name: itself, a page of chunks, a page of vectors. Four of them are twelve.
    few.refused(_.purgeAll(List("a", "b", "c", "kept-1")))
    few.refusedUnit { unit => few.adapter.on(unit).purgeAll(List("a", "b", "c")); beside.on(unit).purge("kept-4") }
    few.counts(9, 15)(_.purgeAll(List("a", "b", "absent", "c", "a")))
    assertEquals(few.stored, (4, 4, 0))
    few.backend.consistent()
  }

  database.test("nothing of a call that is refused is counted, its documents, its index entries or its bytes: in a store whose unit is six documents, a unit in which its caller has declared and written four documents is refused the publication of a second version, which is three documents; the caller that catches the refusal declares and writes one document more, and a call of the library that is every byte of its index's bound of a unit is admitted beside; the unit is kept with what it wrote, and the first version is still served") { db =>
    val backend = new MongoBackend(db, bounded(db, 6, 100000))
    val index = backend.adapter("refused", Some(profile), Window, None, production)
    def unit[A](through: MongoRetrieval)(work: RetrievalUnit => A): A = backend.store.write(opened => work(through.on(opened)))
    def version(n: Int): SourceProjection = small("one").copy(version = s"version-$n")
    def claimed(): WorkClaim = {
      val claim = unit(index)(_.claim(600, Instant.now())).getOrElse(fail("no job is due"))
      unit(index)(_.accept(claim, 0, List(vector)))
      claim
    }
    // The first version published; the second projected, claimed and given its vector, each in a unit of its own.
    unit(index)(_.put(version(1)))
    val first = claimed()
    unit(index)(_.publish(first))
    unit(index)(_.put(version(2)))
    val second = claimed()
    // What a renewal of the claim writes, the source's document, and an index whose bound of a unit's bytes is exactly that.
    val renewal = backend.store.write { opened => index.on(opened).renew(second, 600); UnitCounts.bytes(opened) }
    val exact = backend.adapter("refused", Some(profile), Window, None, production.copy(unitBytes = renewal.toInt))
    backend.store.direct.ensure("callers", Nil)
    def own(opened: WriteUnit, ids: String*): Unit = { opened.admit(ids.size.toLong, ids.size.toLong); ids.foreach(id => opened.in("callers").insert(Doc("_id" -> Doc.text(id)))) }
    val (counted, written) = backend.store.write { opened =>
      own(opened, "a", "b", "c", "d")
      // The publication would write the source's document and delete the page of the first version's chunk and the page of its vector.
      assertEquals(intercept[StorageFailure](index.on(opened).publish(second)).failureClass, StorageFailureClass.UnitTooLarge)
      own(opened, "e")
      exact.on(opened).renew(second, 600)
      (UnitCounts.bytes(opened), UnitCounts.written(opened))
    }
    assertEquals((counted, written), (renewal, (1L, 3L)))
    assertEquals(db.rows("callers").size, 5)
    val served = backend.store.read(opened => index.reads(opened).search(ControlledFixtures.query(RetrievalMode.Semantic), Some(vector)).hits.map(_.version))
    assertEquals((served, backend.sources("refused").map(_._2.version)), (List("version-1"), Vector("version-2")))
    backend.consistent()
  }

  database.test("what a projection admits is removed and purged, each in one unit, and replaced as far as documents and index entries go: under a store whose unit is exactly the room of the source, six documents and ten index entries, and an index whose bound of a unit's bytes is 8 000, a source of a version of 2 000 characters and a chunk of 4 000 is projected and published, and its replacement by a source as large is refused for its bytes, since the source's document holds the publication's version beside its own; the replacement is made as a removal and a projection, in two units; through an index of the production's bytes the replacement is one unit; and the source is purged in one unit") { db =>
    val backend = new MongoBackend(db, bounded(db, 6, 10))
    val (tight, wide) = (backend.adapter("bytes", Some(profile), Window, None, production.copy(unitBytes = 8000)), backend.adapter("bytes", Some(profile), Window, None, production))
    def unit[A](through: MongoRetrieval)(work: RetrievalUnit => A): A = backend.store.write(opened => work(through.on(opened)))
    def version(letter: Char): SourceProjection = source("one", letter.toString * 3 + "!" * 3997, Set("reader")).copy(version = letter.toString * 2000)
    def published(): Unit = {
      val claim = unit(tight)(_.claim(600, Instant.now())).getOrElse(fail("no job is due"))
      unit(tight)(_.accept(claim, 0, List(vector)))
      unit(tight)(_.publish(claim))
    }
    def held: (Long, (Int, Int, Int), Vector[String]) = (backend.store.read(_.head), stored(db), backend.sources("bytes").map(_._2.version.take(1)))
    unit(tight)(_.put(version('a')))
    published()
    // The replacement's document has two versions of 2 000 characters, its own and the publication's, and its page a chunk of 4 000.
    val before = held
    assertEquals(intercept[StorageFailure](unit(tight)(_.put(version('b')))).failureClass, StorageFailureClass.UnitTooLarge)
    assertEquals(held, before)
    // In two units: the removal, which writes the document without its publication, and the projection.
    unit(tight)(_.remove("one"))
    assertEquals(stored(db), (1, 0, 1))
    unit(tight)(_.put(version('b')))
    published()
    assertEquals(held._3, Vector("b"))
    // Where bytes do not bound it, the replacement is one unit of the store, whose unit is the room of the source.
    backend.counted(wide, 6, 10)(_.put(version('c')))
    assertEquals((stored(db), held._3), ((1, 2, 1), Vector("c")))
    backend.counted(tight, 5, 7)(_.purge("one"))
    assertEquals(stored(db), (0, 0, 0))
    backend.consistent()
  }

  database.test("with a small bound of index entries, and small bounds of an index's bytes: a source's labels, a head's pages, a head's text and the vectors of an acceptance are refused beyond them and written within them; the bytes of a unit are counted over its views, and another unit begins at nothing") { db =>
    val backend = new MongoBackend(db, bounded(db, 25000, 40))
    def under(limits: RetrievalLimits): Opened = new Opened(backend, limits, None)
    def paged(id: String, chunks: Int): SourceProjection = source(id, "", Set("reader", "writer")).copy(chunks = (0 until chunks).map(n => InputChunk(s"c$n", s"alpha $n", provenance)).toList)
    // A source without chunks needs three index entries and twice its labels.
    val entries = under(production)
    entries.refused(_.put(labelled("nineteen", 19)))
    entries.counts(2, 39)(_.put(labelled("eighteen", 18)))
    // A chunk a page: a source of two labels and ten chunks needs 33 documents and 38 index entries, one of eleven chunks 41 entries.
    val pages = under(production.copy(pageChunks = 1))
    pages.refused(_.put(paged("eleven", 11)))
    pages.counts(33, 38)(_.put(paged("ten", 10)))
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

  database.test("what the calls about one source declare: a projection the room its source needs, where that is more than it writes; a claim, a renewal, a return and an attribution their source's document; a publication, a removal and a purge the pages that lose their last name beside, by their names; and each the entries of the document that go: its place in the queue where that changes, and its labels where it is removed") { db =>
    val policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
    // Two chunks a page: a head of three chunks is two pages, and its job's vectors are one. A source of two labels has four index entries.
    val opened = new Opened(db, production.copy(pageChunks = 2))
    val controlled = new Opened(opened.backend, production.copy(pageChunks = 2), Some(policy))
    def version(n: Int): SourceProjection = source("one", "", Set("reader", "writer")).copy(version = s"version-$n", chunks = (0 until 3).map(c => InputChunk(s"c$c", s"alpha $n $c", provenance)).toList)
    val t0 = Instant.parse("2030-01-01T00:00:00Z")
    // It writes a document and two pages, six index entries. The room of such a source: the nine documents of the purge of a document that
    // names three heads' chunks and two jobs' vectors; and fourteen index entries, of that purge and of a replacement over a parked head alike.
    opened.counts(9, 14)(_.put(version(1)))
    assertEquals(opened.stored, (1, 2, 0))
    val first = opened.claim()
    opened.counts(1, 4)(_.renew(first, 600))
    opened.counts(1, 4)(_.fail(first, t0))
    val again = opened.unit(_.claim(600, t0.plusSeconds(2))).get
    opened.counts(1, 1)(_.accept(again, 0, List.fill(3)(vector)))
    // The first publication replaces none; the job leaves the queue.
    opened.counts(1, 5)(_.publish(again))
    // In an account-controlled index over the same documents the publication has no owners yet: its attribution is one write.
    controlled.counts(1, 4)(_.backfillPublishedOwners("one")(_ => Set("owner")))
    // A new head beside the publication, which keeps the earlier head's pages and its job's vectors: the room is the same.
    opened.counts(9, 14)(_.put(version(2)))
    assertEquals(opened.stored, (1, 4, 1))
    val second = opened.claim()
    opened.unit(_.accept(second, 0, List.fill(3)(vector)))
    // The earlier publication's two pages of chunks and its page of vectors go.
    opened.counts(4, 8)(_.publish(second))
    // The two pages of chunks go and the job's vectors are kept; the document it leaves has three entries, and its two labels go.
    opened.counts(3, 7)(_.remove("one"))
    opened.counts(9, 14)(_.put(version(2)))
    // The document, two pages of chunks and the page its job's vectors would be in.
    opened.counts(4, 7)(_.purge("one"))
    assertEquals(opened.stored, (0, 0, 0))
  }
}
