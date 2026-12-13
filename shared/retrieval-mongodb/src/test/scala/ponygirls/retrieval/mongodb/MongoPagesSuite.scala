package ponygirls.retrieval.mongodb

import java.time.Instant
import ponygirls.mongodb.{ServerSuite, Stored, TestDatabase}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.{ControlledFixtures, IndexUnderTest}
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** The pages of this store, against the owned server: a head's chunks in pages that its source's document names, a
  * chunk that is cut over pages, a job's vectors in pages of their ordinals, the deletion of a page with its last
  * name, and that a call which changes nothing sends no write. Each case has a database of its own. */
final class MongoPagesSuite extends ServerSuite {
  import ControlledFixtures.{profile, provenance, query, source, vector}
  private val Window = CandidatePolicy.candidatesPerLeg
  private val lexical = query(RetrievalMode.Lexical)
  private def chunked(id: String, texts: Seq[String]): SourceProjection =
    source(id, "", Set("reader")).copy(chunks = texts.zipWithIndex.map((text, n) => InputChunk(s"c$n", text, provenance)).toList)
  /** A vector for the chunk `n` that no other chunk's is as near to. */
  private def leaning(n: Int): List[Double] = List(1.0, 0.001 * (n + 1), 0.0)
  private def reciprocal(rank: Int): Double = 1.0 / (CandidatePolicy.reciprocalRankConstant + rank)
  private final class Opened(db: TestDatabase, namespace: String, limits: RetrievalLimits) {
    val backend = new MongoBackend(db, db.store())
    val adapter: MongoRetrieval = backend.adapter(namespace, Some(profile), Window, None, limits)
    val index = new IndexUnderTest(adapter.units(backend.store))
    def claim(): WorkClaim = index.unit(_.claim(600, Instant.now())).getOrElse(fail("no job is due"))
    def head(id: String): Head = backend.sources(namespace).collectFirst { case (`id`, held) => held.head }.flatten.getOrElse(fail(s"no head of $id"))
    def keys(collection: String): Vector[String] = db.rows(collection).map(Stored(collection, _).id)
    /** A unit of the adapter's calls, held to declare exactly so many documents and index entries to its unit
      * ([[MongoBackend.counted]]): whether it sent a write, and the bytes the library counted in it. */
    def unit(documents: Long, entries: Long)(work: RetrievalUnit => Any): (Boolean, Long) = backend.counted(adapter, documents, entries)(work)
    def semantic(n: Int): RetrievalPage = index.read(_.search(query(RetrievalMode.Semantic), Some(leaning(n))))
    def hybrid(text: String, n: Int): RetrievalPage = index.read(_.search(query(RetrievalMode.Hybrid).copy(text = text), Some(leaning(n))))
  }

  database.test("a head of more chunks than a page holds is several pages, which its source's document names by their first ordinals: it is claimed whole and in order, and a chunk of any page is found by its words and by its vector, alone and in a hybrid query, and delivered as it was projected") { db =>
    val opened = new Opened(db, "pages", RetrievalLimits.production)
    val Count = 600
    val projected = chunked("long", (0 until Count).map(n => s"alpha word$n"))
    opened.index.put(projected)
    val head = opened.head("long")
    assertEquals((head.count, head.starts), (Count, Vector(0, RetrievalLimits.production.pageChunks, 2 * RetrievalLimits.production.pageChunks)))
    assertEquals(opened.keys(MongoRetrieval.Chunks).toSet, head.pages.toSet)
    val claim = opened.claim()
    assertEquals(claim.chunks, projected.chunks)
    claim.chunks.indices.grouped(100).foreach(batch => opened.index.unit(_.accept(claim, batch.head, batch.toList.map(leaning))))
    opened.index.unit(_.publish(claim))
    List(0, 255, 256, 300, 511, 512, Count - 1).foreach { n =>
      assertEquals(opened.index.search(lexical.copy(text = s"word$n")).hits.map(hit => (hit.id, hit.chunk, hit.score)), List(("long", projected.chunks(n), 1.0)), n)
      assertEquals(opened.semantic(n).hits.map(_.chunk), List(projected.chunks(n)), n)
      // The nearest chunk holds both words of the text: one candidate, first by words and by distance.
      val both = opened.hybrid(s"alpha word$n", n)
      assertEquals(both.hits.map(_.chunk), List(projected.chunks(n)), n)
      assertEqualsDouble(both.hits.head.score, 2 * reciprocal(1), 1e-12)
    }
    // The nearest chunk does not hold the word, and the chunk that does lies in another page: the source is found by
    // the one that matches, second by distance.
    val apart = opened.hybrid("word5", 300)
    assertEquals(apart.hits.map(_.chunk), List(projected.chunks(5)))
    assertEqualsDouble(apart.hits.head.score, reciprocal(1) + reciprocal(2), 1e-12)
  }

  database.test("a chunk that does not fit a page is cut: its text is over pages of their own, which begin with its ordinal, each within the bound of a page and cut between characters; the chunk is claimed whole, found by a word of its end, by its vector and in a hybrid query, and delivered whole") { db =>
    val limits = RetrievalLimits.production.copy(pageBytes = 2048)
    val opened = new Opened(db, "cut", limits)
    // Characters of one, two, three and four bytes; each long text has a word of its own at its end.
    def long(last: String): String = "alpha я€😀 " * 700 + last
    val projected = chunked("cut", Seq("alpha first", long("omega"), "alpha middle", long("final"), "alpha last"))
    opened.index.put(projected)
    val head = opened.head("cut")
    assertEquals((head.count, head.starts.distinct, head.starts.sorted), (5, Vector(0, 1, 2, 3, 4), head.starts))
    assert(head.starts.count(_ == 1) > 3 && head.starts.count(_ == 3) > 3, head.starts)
    assertEquals(List(0, 2, 4).map(n => head.starts.count(_ == n)), List(1, 1, 1))
    val pages = db.rows(MongoRetrieval.Chunks)
    assertEquals(pages.map(Stored(MongoRetrieval.Chunks, _).id).toSet, head.pages.toSet)
    pages.foreach(page => assert(Encoded.bytes(page) <= limits.pageBytes, Encoded.bytes(page)))
    // The first page of a cut chunk has the chunk's fields and the few digest keys of this chunk.
    val pieces = head.pagesOf(1).map(key => Fields.documents(Stored(MongoRetrieval.Chunks, pages.find(Stored(MongoRetrieval.Chunks, _).id == key).get), "pieces"))
    assertEquals(pieces.map(_.size).distinct, Vector(1))
    assertEquals(pieces.map(_.head.document.containsKey(LexicalPages.KeysField)), true +: Vector.fill(pieces.size - 1)(false))
    assertEquals(pieces.map(_.head.text("text")).mkString, projected.chunks(1).text)
    val claim = opened.claim()
    assertEquals(claim.chunks, projected.chunks)
    opened.index.unit { unit => unit.accept(claim, 0, claim.chunks.indices.toList.map(leaning)); unit.publish(claim) }
    List("omega" -> 1, "final" -> 3, "middle" -> 2).foreach { (word, n) =>
      assertEquals(opened.index.search(lexical.copy(text = word)).hits.map(_.chunk), List(projected.chunks(n)), word)
      assertEquals(opened.semantic(n).hits.map(_.chunk), List(projected.chunks(n)), word)
      // The nearest chunk is the one that holds the word: its stored analysis is reassembled from its pages.
      val both = opened.hybrid(word, n)
      assertEquals(both.hits.map(_.chunk), List(projected.chunks(n)), word)
      assertEqualsDouble(both.hits.head.score, 2 * reciprocal(1), 1e-12)
    }
    // The nearest chunk is cut and does not hold the word; the one that does is cut as well.
    val apart = opened.hybrid("omega", 3)
    assertEquals(apart.hits.map(_.chunk), List(projected.chunks(1)))
    assertEqualsDouble(apart.hits.head.score, reciprocal(1) + reciprocal(2), 1e-12)
    assertEquals(opened.index.search(lexical.copy(text = "")).hits.map(_.chunk), List(projected.chunks.head))
  }

  database.test("under the production bounds a body of nine MiB and its analysis span pages and come back whole") { db =>
    val opened = new Opened(db, "large", RetrievalLimits.production)
    val text = "lorem ipsum dolor sit amet " * (9 * 1024 * 1024 / 27) + "omega"
    val projected = chunked("large", Seq(text, "alpha after"))
    opened.index.put(projected)
    assertEquals(opened.head("large").starts, Vector(0, 0, 0, 1))
    val sizes = db.rows(MongoRetrieval.Chunks).map(Encoded.bytes)
    assert(sizes.forall(_ <= RetrievalLimits.production.pageBytes) && sizes.max > RetrievalLimits.production.pageBytes - 1024, sizes)
    assertEquals(opened.claim().chunks, projected.chunks)
    assertEquals(opened.index.search(lexical.copy(text = "omega")).hits.map(_.chunk), List(projected.chunks.head))
  }

  database.test("split keys select a chunk across pages, split analysis is exact, and both are charged to the unit") { db =>
    val limits = RetrievalLimits.production.copy(pageBytes = 2048)
    val opened = new Opened(db, "words", limits)
    val words = Vector.tabulate(600)(i => f"w$i%03d")
    // These words are consecutive in text but sort into different key pages.
    val ordered = words.head +: words.last +: words.slice(1, words.size - 1)
    val wordy = chunked("wordy", Seq("alpha", ordered.mkString(" ")))
    val tight = opened.backend.adapter("words", Some(profile), Window, None, limits.copy(unitBytes = 8192))
    val before = opened.backend.store.read(_.head)
    assertEquals(intercept[StorageFailure](opened.backend.store.write(tight.on(_).put(wordy))).failureClass, StorageFailureClass.UnitTooLarge)
    assertEquals((opened.keys(MongoRetrieval.Sources), opened.keys(MongoRetrieval.Chunks), opened.backend.store.read(_.head)), (Vector.empty, Vector.empty, before))
    opened.index.put(wordy)
    val keys = opened.head("wordy").pagesOf(1).toSet
    val pages = db.rows(MongoRetrieval.Chunks).filter(raw => keys(Stored(MongoRetrieval.Chunks, raw).id))
    assert(pages.forall(Encoded.bytes(_) <= limits.pageBytes))
    val pieces = pages.flatMap(raw => Fields.documents(Stored(MongoRetrieval.Chunks, raw), "pieces"))
    assert(pieces.count(_.document.containsKey(LexicalPages.KeysField)) > 1)
    assert(pieces.count(_.document.containsKey(LexicalPages.Analysis)) > 1)
    val phrase = s"\"${words.head} ${words.last}\""
    val hit = opened.index.search(lexical.copy(text = phrase)).hits.head
    assertEquals((hit.chunk, hit.score), (wordy.chunks(1), 2.0))
    assertEquals(opened.index.search(lexical.copy(text = s"alpha -$phrase")).hits.map(_.chunk), List(wordy.chunks.head))
    assertEquals(opened.index.search(lexical.copy(text = s"\"${words.last} ${words.head}\"")).total, 0L)
    val claim = opened.claim()
    opened.index.unit { unit => unit.accept(claim, 0, List(leaning(0), leaning(1))); unit.publish(claim) }
    assertEquals(opened.hybrid(phrase, 1).hits.map(_.chunk), List(wordy.chunks(1)))
  }

  database.test("accepted vectors lie in pages of their ordinals, in the order of the ordinals whatever the order of the batches: batches that cross pages, a batch into a page that exists, the same vectors again in other batches, which write nothing, and another vector for an ordinal, which is a conflict") { db =>
    val opened = new Opened(db, "vectors", RetrievalLimits.production)
    val Count = 150
    opened.index.put(chunked("many", (0 until Count).map(n => s"alpha $n")))
    val claim = opened.claim()
    val job = opened.backend.sources("vectors").head._2.job.get
    assertEquals(job.pages, Vector(0, 64, 128).map(first => s"${job.id}/$first"))
    def held: Vector[(String, Vector[Int])] = db.rows(MongoRetrieval.Vectors).map(Stored(MongoRetrieval.Vectors, _)).map(page => page.id -> Fields.documents(page, "held").map(_.int("n")))
    /** An acceptance that writes so many pages: a document and an index entry each. */
    def accept(ordinals: Range, pages: Int): (Boolean, Long) = opened.unit(pages, pages)(_.accept(claim, ordinals.start, ordinals.toList.map(leaning)))
    // The end first: the page of 64 to 127 is made with its last ordinals, and gets the earlier ones afterwards.
    assertEquals(accept(120 until Count, 2), (true, 2 * RetrievalWrites.PageFraming + 30L * (3 * RetrievalWrites.ComponentBytes + RetrievalWrites.VectorFraming)))
    assertEquals(held.sortBy(_._2.head), Vector(s"${job.id}/64" -> (120 until 128).toVector, s"${job.id}/128" -> (128 until Count).toVector))
    assertEquals(opened.index.read(_.accepted(claim, 0, Count)), None)
    assertEquals(accept(0 until 100, 2)._1, true)
    assertEquals(accept(100 until 120, 1)._1, true)
    assertEquals(held.sortBy(_._2.head), Vector(s"${job.id}/0" -> (0 until 64).toVector, s"${job.id}/64" -> (64 until 128).toVector, s"${job.id}/128" -> (128 until Count).toVector))
    val all = opened.index.read(_.accepted(claim, 0, Count))
    assertEquals(all.map(_.size), Some(Count))
    assertEquals(all, Some((0 until Count).toList.map(n => leaning(n).map(component => Singles.shown(component.toFloat)))))
    assertEquals(opened.index.read(_.accepted(claim, 60, 10)), all.map(_.slice(60, 70)))
    // The same vectors again, whole and in batches of another size: nothing is written.
    val written = opened.backend.store.read(_.head)
    assertEquals(accept(0 until Count, 0), (false, 0L))
    (0 until Count).grouped(37).foreach(batch => assertEquals(accept(batch.head to batch.last, 0), (false, 0L)))
    assertEquals(opened.backend.store.read(_.head), written)
    assertEquals(intercept[RetrievalError](opened.index.unit(_.accept(claim, 70, List(vector)))).code, "conflict")
    // A batch that holds an accepted vector and a new one's conflict writes neither.
    assertEquals(intercept[RetrievalError](opened.index.unit(_.accept(claim, 63, List(leaning(63), vector)))).code, "conflict")
    opened.index.unit(_.publish(claim))
    assertEquals(opened.semantic(149).hits.map(_.chunk.id), List("c149"))
  }

  database.test("a page is deleted in the unit that takes its last name away: an earlier head's chunks when a new head is projected, unless a publication was built from them; a superseded job's vectors with the next head; an earlier publication's chunks and vectors at the next publication; a removed source's chunks and its publication's vectors, while its job's stay; a purged source's all") { db =>
    val opened = new Opened(db, "replaced", RetrievalLimits.production)
    def version(n: Int): SourceProjection = chunked("one", Seq(s"alpha version $n", "alpha second")).copy(version = s"version-$n")
    def source = opened.backend.sources("replaced").head._2
    def stored: (Set[String], Set[String]) = (opened.keys(MongoRetrieval.Chunks).toSet, opened.keys(MongoRetrieval.Vectors).toSet)
    opened.index.put(version(1))
    val first = source
    assertEquals(stored, (first.head.get.pages.toSet, Set.empty[String]))
    // A new head before any publication: the earlier head's page goes, and with it the vectors accepted for its job.
    val superseded = opened.claim()
    opened.index.unit(_.accept(superseded, 0, List(vector)))
    assertEquals(stored._2, Set(s"${first.job.get.id}/0"))
    opened.index.put(version(2))
    val second = source
    assertEquals(stored, (second.head.get.pages.toSet, Set.empty[String]))
    val published = opened.claim()
    opened.index.unit { unit => unit.accept(published, 0, List(vector, vector)); unit.publish(published) }
    // A new head beside a publication: the publication keeps the chunks and the vectors it was built from.
    opened.index.put(version(3))
    val third = source
    assertEquals(stored, ((second.head.get.pages ++ third.head.get.pages).toSet, Set(s"${second.job.get.id}/0")))
    assertEquals(opened.index.read(_.search(query(RetrievalMode.Semantic), Some(vector))).hits.map(hit => hit.version -> hit.chunk.text), List("version-2" -> "alpha version 2"))
    val next = opened.claim()
    opened.index.unit(_.accept(next, 0, List(vector, vector)))
    assertEquals(stored._2, Set(s"${second.job.get.id}/0", s"${third.job.get.id}/0"))
    opened.index.unit(_.publish(next))
    assertEquals(stored, (third.head.get.pages.toSet, Set(s"${third.job.get.id}/0")))
    // Removed: the chunks and the publication go; the vectors accepted for the job are kept, as the port says.
    opened.index.remove("one")
    assertEquals(stored, (Set.empty[String], Set(s"${third.job.get.id}/0")))
    // Projected again after the removal: a new head and a new job, and the kept vectors go with the job they were of.
    opened.index.put(version(3))
    assertEquals(stored, (source.head.get.pages.toSet, Set.empty[String]))
    val last = opened.claim()
    opened.index.unit { unit => unit.accept(last, 0, List(vector, vector)); unit.publish(last) }
    opened.index.purge("one")
    assertEquals((stored, opened.keys(MongoRetrieval.Sources)), ((Set.empty[String], Set.empty[String]), Vector.empty))
    opened.backend.consistent()
  }

  database.test("a call that changes nothing sends no write, and its unit moves no head: the same projection again, alone and among others, an id the index does not hold, a claim that finds no job, a publication made again, and the return of a claim that is not current") { db =>
    val opened = new Opened(db, "unchanged", RetrievalLimits.production)
    val held = List(chunked("one", Seq("alpha one")), chunked("two", Seq("alpha two")))
    opened.index.unit(_.putAll(held))
    val claim = opened.claim()
    val published = opened.index.unit { unit => unit.accept(claim, 0, List(vector)); unit.publish(claim) }
    // The second job is returned at an instant of the case's own: at that instant its back-off lasts.
    val t0 = Instant.parse("2030-01-01T00:00:00Z")
    val other = opened.claim()
    assertEquals(opened.index.unit(_.fail(other, t0)), Some(t0.plusSeconds(2)))
    val before = (opened.backend.store.read(_.head), opened.backend.held("unchanged"))
    // No write was sent, no byte counted, and nothing declared: the unit admits the call beside the whole of its bound.
    val nothing = (false, 0L)
    def unchanged(work: RetrievalUnit => Any): (Boolean, Long) = opened.unit(0, 0)(work)
    assertEquals(unchanged(_.put(held.head)), nothing)
    assertEquals(unchanged(_.putAll(held)), nothing)
    assertEquals(unchanged(_.putAll(held.reverse ++ held)), nothing)
    assertEquals(unchanged(_.remove("absent")), nothing)
    assertEquals(unchanged(_.purge("absent")), nothing)
    assertEquals(unchanged(_.purgeAll(List("absent", "nor-this", "absent"))), nothing)
    assertEquals(unchanged(_.purgeAll(Nil)), nothing)
    assertEquals(unchanged(_.backfillPublishedOwners("one")(_ => fail("an index without account control asks for no owners"))), nothing)
    assertEquals(unchanged(unit => assertEquals(unit.claim(30, t0), None)), nothing)
    assertEquals(unchanged(unit => assertEquals(unit.publish(claim), published)), nothing)
    assertEquals(unchanged(unit => assertEquals(unit.fail(other, t0), None)), nothing)
    assertEquals(unchanged(unit => assertEquals(unit.outstanding(held), Outstanding(Set.empty, Set.empty))), nothing)
    assertEquals((opened.backend.store.read(_.head), opened.backend.held("unchanged")), before)
    // Beside them, a call that changes something writes once, and the head moves by one. It writes its document, with its three index
    // entries, and as a projection it declares the room its source needs: 6 documents and 10 index entries for a source of one label
    // whose head and publication are a page of chunks and a page of vectors.
    val changed = opened.unit(6, 10)(_.put(held.head.copy(archived = true)))
    assertEquals(changed, (true, Encoded.bytes(opened.backend.document("unchanged", "one").get).toLong))
    assertEquals(opened.backend.store.read(_.head), before._1 + 1)
  }
}
