package chronicle.storage.mongodb

import chronicle.{Claim, GenerationRows, PublicationFixtures, ReadBudget, SessionScope, Wire as ProductWire}
import chronicle.storage.transfer.{Fixtures as TransferFixtures, *}
import chronicle.storage.transfer.Manifest.{Run as _, *}
import chronicle.storage.transfer.ImportClosure.BlockObligation
import java.util.UUID
import chronicle.api.{Chunk, JobState, SearchFilter, SearchMode, SearchQuery, Span}
import ponygirls.mongodb.{Doc, Stored}
import scala.concurrent.duration.*

private[mongodb] trait MongoTransferPublicationPiecesFixtures extends MongoPublicationFixtures { self: munit.FunSuite =>

  protected def timed[A](caseName: String)(run: => A): A = {
    val start = System.nanoTime()
    val load = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    try run finally println(s"chronicle-mongodb pieces: $caseName ${(System.nanoTime() - start) / 1000000} ms load=$load")
  }

  protected val one = Bounds(1, Bounds.Production.bytes)
  protected def witness(storage: MongoStorage): ExportWitness.Target = {
    val header = TransferFixtures.header(Placement.Store)
    val target = TargetId(UUID.randomUUID(), "owned", Backend.MongoDB)
    val reservation = Reservation(Frozen(FreezeRequest(FreezeId(header.freeze), target, Placement.Store), header), Digest.hash(Vector.empty))
    ExportWitness.Target(reservation, NativeHead(target, storage.reading(_.head), utf8("test-native-head")))
  }
  protected def id(leading: Long, ending: Long): UUID = new UUID(leading, ending)
  protected def generation(claim: Claim, origin: UUID, count: Int, current: Boolean): StoredGeneration =
    StoredGeneration(origin, claim.sessionId, claim.profile, if (current) GenerationRows.formats.head else null, None, Some(claim.runId), Some(claim.jobId),
      claim.revision, 1, count, None, None, retired = false, Some(Runs.root(origin)))
}

final class MongoTransferPublicationPiecesTest extends munit.FunSuite with MongoTransferPublicationPiecesFixtures {
  override val munitTimeout: Duration = 5.minutes

  private def bits(leading: Float): VectorBits = VectorBits.Present(dimensions, Vector.tabulate(dimensions) { n =>
    java.lang.Float.floatToRawIntBits(if (n == 0) leading else if (n == 1) -0.0f else 0.00006103515625f)
  })
  private def listed(claim: Claim, origin: UUID, ordinal: Int, chunk: UUID, archive: VectorBits, flags: Option[(Option[Int], VectorBits)],
    summary: String = "quarry"): (Chunk, Record.Piece) = {
    val content = Chunk(chunk, claim.sessionId, "dense", summary, List("quarry"), List(Span("k0-dense", 0, 5)), 0.0)
    val payload = ProductWire.encode(Chunk.codecJson, content)
    val raw = canonicalJson(payload)
    val value = if (raw.size > BlockBytes) Value.Blocked(ValueForm.SemanticJson, ValueRef(raw.size.toLong, Digest.hash(raw))) else Value.SemanticJson(payload)
    val search = flags.map((rank, vector) => LegacySearch(rank, vector, PostingEvidence.fromWords(claim.owner, claim.sessionId, IndexSubject.Publication(origin), chunk.toString,
      Vector(CountedWord("dense", 1), CountedWord("quarry", 2)))))
    content -> Record.Piece(PieceId(origin, ordinal, chunk), value, archive, search)
  }
  private def plant(storage: MongoStorage, claim: Claim, gen: StoredGeneration, rows: Vector[(Chunk, Record.Piece)], links: Vector[Record.PieceLink]): Vector[PieceWrite.Checked] = {
    val passage = Outline.root(claim.sessionId, pieces = 1, perPassage = 1, perWindow = 1, "flat").passage(0)
    storage.writing { unit =>
      GenerationDocs.insert(unit, gen, None)
      PassageDocs.collection.in(unit).insert(PassageDocs.document(gen.id, passage))
      val built = rows.map((chunk, row) => MongoTransferPublicationPieces.checkedWrite(unit, row, ProductWire.encode(Chunk.codecJson, chunk), links.find(_.id == row.id.id)))
      PieceWrite.insert(unit, built)
      Published.put(unit, Published.of(claim, gen, 0, gen.holds, List("quarry")))
      Sources.publish(unit, gen.source, Some(PublishedGeneration.Flat(gen.id, claim.revision)))
      val job = JobDocs.get(unit, claim.jobId).get
      JobDocs.put(unit, job.copy(state = JobState.Complete, until = None))
      built
    }
  }
  private def link(piece: Record.Piece): Record.PieceLink = Record.PieceLink(piece.id.origin, piece.id.id, piece.id.ordinal, 0)
  private def scan(storage: MongoStorage, at: ExportWitness.Target, kind: Kind, rows: Vector[Record]): Unit = {
    val ordered = rows.sortBy(key)(using keyOrder)
    var after = Option.empty[Cursor]
    for (row <- ordered) {
      val page = storage.reading(MongoTransferPublicationPieces.page(_, at, kind, after, one))
      assertEquals(page.records.map(encode), Vector(encode(row)))
      after = Some(Cursor(kind, at.snapshot, CursorPosition.Keyset(key(row))))
      assertEquals(page.next, after.filter(_ => row != ordered.last))
    }
    assertEquals(storage.reading(MongoTransferPublicationPieces.page(_, at, kind, after, one)), Page(Vector.empty, None))
  }

  test("listing can identify the first held chunk without manufacturing a lexical hit for it") { timed("wordless listing") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val first = claimed(storage)
    val shape = Outline.root(made.session, pieces = 2, perPassage = 2, perWindow = 1, "quarry")
    assert(storage.publishProblems(first, rootRows(first, shape)))
    val origin = viewOf(storage, made.session).generationId.get
    val wordless = PieceDocs.key(origin, 0)
    storage.writing { unit =>
      assert(SearchDocs.words.in(unit).delete(wordless))
      assert(SearchDocs.vectors.in(unit).delete(wordless))
    }
    val filters = SearchFilter(None, None, None, None, Nil)
    def chunks(text: String): List[java.util.UUID] = storage.search("a", SearchQuery(text, SearchMode.Lexical, filters, 10, 0),
      SessionScope.none, None, ReadBudget.unrestricted).hits.flatMap(_.chunks.map(_.id))
    assertEquals(chunks(""), List(shape.piece(first.runId, 0, dimensions).chunk.id))
    assertEquals(chunks("quarry"), List(shape.piece(first.runId, 1, dimensions).chunk.id))
  } }}

  test("bounded cleanup does not erase the uncharged piece between two selected word rows") { timed("cleanup gap") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val first = claimed(storage)
    val shape = Outline.root(made.session, pieces = 3, perPassage = 3, perWindow = 1, "cleanup")
    assert(storage.publishProblems(first, rootRows(first, shape)))
    val origin = viewOf(storage, made.session).generationId.get
    val key = PieceDocs.key(origin, 1)
    val under = Keys.under(Keys.id(origin))
    storage.writing { unit =>
      assert(SearchDocs.words.in(unit).delete(key))
      assert(SearchDocs.vectors.in(unit).delete(key))
    }
    val two = 2
    val more = storage.writing { unit =>
      val removal = new Removal(unit, two, UnitBounds(documents = 6, indexEntries = 100), 0L, 0L)
      removal.pieces(under, whole = true)
      removal.rows(PieceDocs.collection, under)
      removal.more
    }
    val remaining = fixture.db.rows(PieceDocs.collection.name).map(doc => Stored(PieceDocs.collection.name, doc).id)
    assertEquals(remaining.size, 1)
    assert(more)
  } }}

  test("the published parent's archive bits are not destroyed by losing just legacy search evidence") { timed("parent keeps archive") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val first = claimed(storage)
    val shape = Outline.root(made.session, pieces = 3, perPassage = 3, perWindow = 1, "archive")
    assert(storage.publishProblems(first, rootRows(first, shape)))
    val origin = viewOf(storage, made.session).generationId.get
    val key = PieceDocs.key(origin, 0)
    val expected = Vector.tabulate(dimensions)(n => if (n == 0) -0.0f else n.toFloat / 16.0f)
    storage.writing { unit =>
      val pieces = PieceDocs.collection.in(unit)
      val archive = pieces.get(key).getOrElse(fail("published piece missing"))
      // Arrange an archive contribution whose bits differ from the separately written legacy vector.
      archive.put("archive", Doc.vector(expected.toArray))
      pieces.put(archive)
      assert(SearchDocs.words.in(unit).delete(key))
      assert(SearchDocs.vectors.in(unit).delete(key))
    }
    val actual = storage.reading { unit =>
      val parent = GenerationDocs.get(unit, origin, None).getOrElse(fail("published parent missing"))
      Generations.members(unit, parent, 0L, 1L)
    }
    def raw(values: Seq[Double]): Vector[Int] = values.iterator.map(n => java.lang.Float.floatToRawIntBits(n.toFloat)).toVector
    assertEquals(raw(actual.flatMap(_.vector).flatten), expected.map(java.lang.Float.floatToRawIntBits))
    val before = viewOf(storage, made.session)
    appended(storage, made, 5)
    val next = claimed(storage)
    val revised = shape.continued(4, "changed", relabel = true)
    assert(storage.publishProblems(next, versionRows(storage, next, revised, shape)))
    val successor = viewOf(storage, made.session).generationId.get
    val vector = storage.reading(SearchDocs.vectors.in(_).get(PieceDocs.key(successor, 0))).map(Stored(SearchDocs.vectors.name, _)).map(SearchDocs.vector).get
    assertEquals(raw(vector), expected.map(java.lang.Float.floatToRawIntBits))
    val pinned = read(storage, made.session, before)
    storage.retire(next)
    assertEquals(read(beside(fixture), made.session, before), pinned)
    assert(storage.mutations.mutate("a")(_.purge(made.session)))
    import cats.effect.unsafe.implicits.global
    storage.maintenance.deletePurged.unsafeRunSync()
    assertEquals(storage.reading(PieceDocs.collection.in(_).get(key)), None)
  } }}

  test("physical origin and UUID seeks preserve archive bits, NULL rank, real posting evidence and historical link absence") { timed("seeks and exact postings") { MongoFixture { fixture =>
    val storage = started(fixture)
    source(storage)
    val first = claimed(storage)
    val a = id(Long.MaxValue, 0L)
    val old = listed(first, a, 0, id(0L, 7L), VectorBits.Absent, None)
    plant(storage, first, generation(first, a, 1, current = false), Vector(old), Vector.empty)
    source(storage)
    val second = claimed(storage)
    val b = id(Long.MinValue, 0L)
    val x = listed(second, b, 0, id(Long.MinValue, 1L), bits(1.0f), Some(None -> bits(0.5f)))
    val y = listed(second, b, 1, id(0L, 1L), bits(0.25f), Some(Some(99) -> VectorBits.Absent))
    val z = listed(second, b, 2, id(0L, 2L), bits(0.75f), None)
    val rows = Vector(x, y, z)
    val links = rows.map(p => link(p._2))
    val built = plant(storage, second, generation(second, b, 3, current = true), rows, links)
    println(s"chronicle-mongodb pieces native singleton ${built.map(p => (p.documents, p.indexEntries, p.bsonBytes))}")
    val at = witness(storage)
    val changedDeployment = config.copy(embedding = config.embedding.copy(dimensions = dimensions + 1))
    scan(beside(fixture, of = changedDeployment), at, Kind.Piece, old._2 +: rows.map(_._2))
    scan(beside(fixture), at, Kind.PieceLink, links)
    val wrong = x._2.copy(id = x._2.id.copy(id = UUID.randomUUID()))
    val invalid = Cursor(Kind.Piece, at.snapshot, CursorPosition.Keyset(key(wrong)))
    assertEquals(intercept[TransferFailure](storage.reading(MongoTransferPublicationPieces.page(_, at, Kind.Piece, Some(invalid), one))).code, Refusal.InvalidCursor)
    var check = storage.reading(MongoTransferPublicationPieces.checkProducts(_, at, None, one))
    var steps = 20
    while (check.nonEmpty && steps > 0) { check = storage.reading(MongoTransferPublicationPieces.checkProducts(_, at, check, one)); steps -= 1 }
    assertEquals(check, None)
    val filter = SearchFilter(None, None, None, None, Nil)
    val scope = SessionScope(List(second.sessionId), Nil)
    def hits(mode: SearchMode, query: String, reader: String = "a"): List[UUID] = storage.search(reader, SearchQuery(query, mode, filter, 10, 0), scope,
      Option.when(mode != SearchMode.Lexical)(List.tabulate(dimensions)(n => if (n == 0) 1.0 else 0.0)), ReadBudget.unrestricted).hits.flatMap(_.chunks.map(_.id))
    assertEquals(hits(SearchMode.Lexical, "quarry"), List(y._1.id))
    assertEquals(hits(SearchMode.Semantic, ""), List(x._1.id))
    assertEquals(hits(SearchMode.Hybrid, "quarry"), List(x._1.id))
    assertEquals(hits(SearchMode.Lexical, "quarry", "b"), Nil)
    val native = PieceDocs.key(b, x._2.id.ordinal)
    storage.writing { unit =>
      val words = SearchDocs.words.in(unit)
      val row = words.get(native).get
      row.put(SearchEntry.Counts, Doc("dense" -> Doc.int(1), "quartz" -> Doc.int(2)))
      row.put(SearchEntry.Words, Doc.texts(List("dense", "quartz")))
      words.put(row)
    }
    val fresh = witness(storage)
    val previous = Cursor(Kind.Piece, fresh.snapshot, CursorPosition.Keyset(key(old._2)))
    val altered = storage.reading(MongoTransferPublicationPieces.page(_, fresh, Kind.Piece, Some(previous), one)).records.head
    val expectedSeal = new KindAccumulator(Kind.Piece)
    expectedSeal.add(x._2)
    val actualSeal = new KindAccumulator(Kind.Piece)
    actualSeal.add(altered)
    assertNotEquals(actualSeal.finish(), expectedSeal.finish())
    val eof = Cursor(Kind.PieceLink, at.snapshot, CursorPosition.Keyset(key(links.maxBy(key)(using keyOrder))))
    assertEquals(intercept[TransferFailure](storage.reading(MongoTransferPublicationPieces.page(_, at, Kind.PieceLink, Some(eof), one))).code, Refusal.TargetChanged)
    storage.writing { unit =>
      val words = SearchDocs.words.in(unit)
      val row = words.get(native).get
      row.put(SearchEntry.Owner, Doc.text("b"))
      words.put(row)
    }
    val moved = witness(storage)
    val after = Cursor(Kind.Piece, moved.snapshot, CursorPosition.Keyset(key(old._2)))
    assertEquals(intercept[TransferFailure](storage.reading(MongoTransferPublicationPieces.page(_, moved, Kind.Piece, Some(after), one))).code, Refusal.InvalidPosting)
  } }}

  test("an actual empty word array keeps its legacy row and charges its multikey index entry") { timed("empty postings cost") { MongoFixture { fixture =>
    val storage = started(fixture)
    val message = PublicationFixtures.message("punctuation", 0, "!?")
    storage.ingest("a", PublicationFixtures.request(List(message)))
    val claim = claimed(storage)
    val origin = UUID.randomUUID()
    val chunk = Chunk(UUID.randomUUID(), claim.sessionId, message.text, "", Nil, List(Span(message.id, 0, 2)), 0.0)
    val evidence = LegacySearch(None, VectorBits.Absent, PostingEvidence.fromWords(claim.owner, claim.sessionId, IndexSubject.Publication(origin), chunk.id.toString, Vector.empty))
    val row: Record.Piece = Record.Piece(PieceId(origin, 0, chunk.id), Value.SemanticJson(ProductWire.encode(Chunk.codecJson, chunk)), VectorBits.Absent, Some(evidence))
    val built = plant(storage, claim, generation(claim, origin, 1, current = false), Vector(chunk -> row), Vector.empty).head
    val client = com.mongodb.client.MongoClients.create(fixture.db.server.uri)
    try {
      val database = client.getDatabase(fixture.db.name)
      val tables = Vector(PieceDocs.collection, SearchDocs.words, SearchDocs.vectors)
      val physical = tables.map { table =>
        val measured = database.runCommand(Doc("validate" -> Doc.text(table.name)), classOf[org.bson.BsonDocument]).getDocument("keysPerIndex")
        import scala.jdk.CollectionConverters.*
        measured.values().asScala.iterator.map(_.asNumber().intValue()).sum
      }.sum
      val docs = tables.flatMap(table => fixture.db.rows(table.name))
      assertEquals((built.documents, built.indexEntries, built.bsonBytes), (docs.size, physical, docs.map(ContentRows.size).sum))
      println(s"chronicle-mongodb pieces empty postings ${built.documents}/${built.indexEntries}/${built.bsonBytes}")
    } finally client.close()
    val at = witness(storage)
    assertEquals(storage.reading(MongoTransferPublicationPieces.page(_, at, Kind.Piece, None, one)).records.map(encode), Vector(encode(row)))
  } }}

  test("an invalid archive binding, missing required link and orphan lexical row refuse independently") { timed("piece closure negatives") { MongoFixture { fixture =>
    val storage = started(fixture)
    source(storage)
    val claim = claimed(storage)
    val origin = UUID.randomUUID()
    val (chunk, record) = listed(claim, origin, 0, UUID.randomUUID(), bits(1.0f), None)
    val gen = generation(claim, origin, 1, current = true)
    val expected = link(record)
    val payload = ProductWire.encode(Chunk.codecJson, chunk)
    val wrongWidth = record.copy(vector = VectorBits.Present(dimensions + 1, Vector.fill(dimensions + 1)(0)))
    assertEquals(intercept[TransferFailure](PieceWrite.checked(claim.owner, gen, dimensions, wrongWidth, payload, Some(expected), 0)).code, Refusal.InvalidRecord)
    assertEquals(intercept[TransferFailure](PieceWrite.checked(claim.owner, gen, dimensions, record, payload, None, 0)).code, Refusal.MissingLink)
    plant(storage, claim, gen, Vector(chunk -> record), Vector(expected))
    val piece = PieceDocs.key(origin, 0)
    def setLink(value: org.bson.BsonValue): Unit = storage.writing { unit =>
      val rows = PieceDocs.collection.in(unit)
      rows.put(rows.get(piece).get.append(PieceDocs.Passage, value))
    }
    setLink(Doc.int(1))
    val wrongPassage = witness(storage)
    assertEquals(intercept[TransferFailure](storage.reading(MongoTransferPublicationPieces.page(_, wrongPassage, Kind.PieceLink, None, one))).code, Refusal.MissingLink)
    setLink(org.bson.BsonNull.VALUE)
    val missing = witness(storage)
    assertEquals(intercept[TransferFailure](storage.reading(MongoTransferPublicationPieces.page(_, missing, Kind.Piece, None, one))).code, Refusal.MissingLink)
    setLink(Doc.int(0))
    storage.writing(unit => SearchDocs.words.in(unit).insert(SearchDocs.word(claim.owner, claim.sessionId, origin, 1, SearchEntry.of(chunk))))
    val orphan = witness(storage)
    val initial = storage.reading(MongoTransferPublicationPieces.checkProducts(_, orphan, None, one))
    val first = storage.reading(MongoTransferPublicationPieces.checkProducts(_, orphan, initial, one))
    assertEquals(intercept[TransferFailure](storage.reading(MongoTransferPublicationPieces.checkProducts(_, orphan, first, one))).code, Refusal.MissingLink)
  } }}

  private def checkAll(storage: MongoStorage, at: ExportWitness.Target): Unit = {
    var next = storage.reading(MongoTransferPublicationPieces.checkProducts(_, at, None, one))
    var fuel = 30
    while (next.nonEmpty && fuel > 0) {
      next = storage.reading(MongoTransferPublicationPieces.checkProducts(_, at, next, one)); fuel -= 1
    }
    assertEquals(next, None)
  }

  test("coverage fails when a child holds a physical carried piece beyond its declared count") { MongoFixture { fixture =>
    val storage = started(fixture)
    source(storage)
    val claim = claimed(storage)
    val root = id(0, 1)
    val child = id(0, 2)
    val rows = Vector.tabulate(2)(i => listed(claim, root, i, id(0, i + 10L), VectorBits.Absent, None))
    plant(storage, claim, generation(claim, root, 2, current = false), rows, Vector.empty)
    storage.writing(unit => GenerationDocs.insert(unit, generation(claim, child, 1, current = false).copy(
      lineageId = Some(root), version = Some(1), parent = Some(root), held = Some(Runs.root(root))), None))
    val at = witness(storage)
    assertEquals(intercept[TransferFailure](checkAll(storage, at)).code, Refusal.InvalidDensity)
  } }

  test("an ObjectId auxiliary key cannot hide past a valid string key in either auxiliary sweep") { MongoFixture { fixture =>
    val storage = started(fixture)
    source(storage)
    val claim = claimed(storage)
    val origin = UUID.randomUUID()
    val data = listed(claim, origin, 0, UUID.randomUUID(), bits(1.0f), Some(None -> bits(0.5f)))
    plant(storage, claim, generation(claim, origin, 1, current = false), Vector(data), Vector(link(data._2)))
    for (table <- Vector(SearchDocs.words, SearchDocs.vectors)) {
      val rogue = new org.bson.BsonObjectId()
      storage.writing(unit => table.in(unit).insert(Doc("_id" -> rogue)))
      val at = witness(storage)
      assertEquals(intercept[TransferFailure](checkAll(storage, at)).code, Refusal.InvalidRecord)
      storage.writing(_.in(table.name).deleteAll(com.mongodb.client.model.Filters.eq("_id", rogue)))
    }
  } }

  test("a dense slice at the maintenance key boundary retires in one unit") { MongoFixture { fixture =>
    val rows = 2
    val limits = Limits.production.copy(publications = Limits.production.publications.copy(maintenanceRows = rows))
    val storage = started(fixture, limits = limits)
    val made = source(storage)
    val claim = claimed(storage)
    assert(storage.publishProblems(claim, rootRows(claim, Outline.root(made.session, rows, rows, 1, "dense"))))
    val origin = viewOf(storage, made.session).generationId.get
    val entry = Leftover.Range(made.session, origin, 0L, 0L, rows.toLong)
    storage.writing(Leftovers.put(_, entry))
    val retiring = new Retiring(storage)
    var more = true
    val log = new StatementLog(fixture)
    val sent = try log.during { while (more) more = storage.writing(retiring.step(_, entry)) } finally log.close()
    assertEquals(sent.count(s => s.collection == SearchDocs.words.name && s.operation == "aggregate"), 1)
    assertEquals(sent.count(s => s.collection == Leftovers.collection.name && s.operation == "query"), 1)
  } }

  test("wordless listing resolves the id without decoding its payload before reference admission") { MongoFixture { fixture =>
    val storage = started(fixture)
    source(storage)
    val claim = claimed(storage)
    val origin = UUID.randomUUID()
    val row = listed(claim, origin, 0, UUID.randomUUID(), VectorBits.Absent, None)
    plant(storage, claim, generation(claim, origin, 1, current = true), Vector(row), Vector(link(row._2)))
    storage.writing { unit =>
      val table = PieceDocs.collection.in(unit)
      val key = PieceDocs.key(origin, 0)
      table.put(table.get(key).get.append("value", Doc.text(s"""{"id":"${row._1.id}",<not decoded>""")))
    }
    import cats.effect.unsafe.implicits.global
    val budget = ReadBudget.admitted(chronicle.ReadAdmission.limited(0L).unsafeRunSync())
    val filter = SearchFilter(None, None, None, None, Nil)
    val log = new StatementLog(fixture)
    val sent = try log.during {
      val refusal = intercept[chronicle.DomainError](storage.search("a", SearchQuery("", SearchMode.Lexical, filter, 10, 0), SessionScope.none, None, budget))
      assertEquals(refusal.code, "read-budget")
    } finally log.close()
    assertEquals(sent.filter(_.collection == PieceDocs.collection.name).map(_.answered), Vector(1L))
  } }

  test("the pure preflight builder reports an oversized payload's range") { MongoFixture { fixture =>
    val storage = started(fixture)
    source(storage)
    val claim = claimed(storage)
    val origin = UUID.randomUUID()
    val (chunk, row) = listed(claim, origin, 0, UUID.randomUUID(), VectorBits.Absent, None)
    val oversized = ProductWire.encode(Chunk.codecJson, chunk.copy(summary = "雪" * (3 * BlockBytes)))
    val refusal = intercept[TransferFailure](PieceWrite.checked(claim.owner, generation(claim, origin, 1, current = false), dimensions, row, oversized, None, 0))
    assertEquals((refusal.code, refusal.kind, refusal.range), (Refusal.Limit, Some(Kind.Piece), Some(rangeOf(key(row)))))
  } }

  test("preflight rejects an empty message interval or a piece outside its physical origin") { MongoFixture { fixture =>
    val storage = started(fixture)
    source(storage)
    val claim = claimed(storage)
    val origin = UUID.randomUUID()
    val (chunk, row) = listed(claim, origin, 0, UUID.randomUUID(), VectorBits.Absent, None)
    val short = chunk.copy(spans = List(Span("k0-dense", 5, 5)))
    val payload = ProductWire.encode(Chunk.codecJson, short)
    val gen = generation(claim, origin, 1, current = false)
    val refused = Vector(row.copy(payload = Value.SemanticJson(payload)) -> payload, row.copy(id = row.id.copy(ordinal = 1)) -> ProductWire.encode(Chunk.codecJson, chunk))
      .map((r, json) => scala.util.Try(PieceWrite.checked(claim.owner, gen, dimensions, r, json, None, 0)).failed.toOption.collect { case e: TransferFailure => e.code })
    assertEquals(refused, Vector(Some(Refusal.InvalidBytes), Some(Refusal.InvalidDensity)))
  } }

  test("a tiny link successor still fits a page after a pin with a nontrivial binding") { MongoFixture { fixture =>
    val storage = started(fixture)
    source(storage)
    val claim = claimed(storage)
    val a = id(0, 1)
    val b = id(0, 2)
    val x = listed(claim, a, 0, id(0, 10), VectorBits.Absent, None)
    val y = listed(claim, b, 0, id(0, 20), VectorBits.Absent, None)
    val gen = generation(claim, a, 1, current = false)
    plant(storage, claim, gen, Vector(x), Vector(link(x._2)))
    val second = generation(claim, b, 1, current = false)
    val runs = Vector.tabulate(1300)(i => Run(a, (0, i.toLong), (0, i.toLong + 1))) :+ Run(a, (0, 1300L), Points.Open)
    val wide = gen.copy(lineageId = Some(a), version = Some(0), held = Some(Runs.root(a).copy(passage = runs)))
    val wideDoc = GenerationDocs.document(wide, None)
    assert(ContentRows.size(wideDoc) > 102400L)
    storage.writing { unit =>
      GenerationDocs.collection.in(unit).put(wideDoc)
      GenerationDocs.insert(unit, second, None)
      val passage = Outline.root(claim.sessionId, 1, 1, 1, "flat").passage(0)
      PassageDocs.collection.in(unit).insert(PassageDocs.document(b, passage))
      PieceWrite.insert(unit, Vector(PieceWrite.checked(claim.owner, second, dimensions, y._2, ProductWire.encode(Chunk.codecJson, y._1), Some(link(y._2)), 0)))
    }
    val at = witness(storage)
    val cursor = Some(Cursor(Kind.PieceLink, at.snapshot, CursorPosition.Keyset(key(link(x._2)))))
    assertEquals(storage.reading(MongoTransferPublicationPieces.page(_, at, Kind.PieceLink, cursor, one)).records, Vector(link(y._2)))
  } }

  test("a byte cut leaves the next piece for reopen and block windows come from the complete product payload") { timed("piece block window") { MongoFixture { fixture =>
    val storage = started(fixture)
    source(storage)
    val claim = claimed(storage)
    val origin = UUID.randomUUID()
    val first = listed(claim, origin, 0, UUID.randomUUID(), VectorBits.Absent, None)
    val second = listed(claim, origin, 1, UUID.randomUUID(), VectorBits.Absent, None, "s" * (BlockBytes + 117))
    plant(storage, claim, generation(claim, origin, 2, current = false), Vector(first, second), Vector.empty)
    val at = witness(storage)
    val cut = storage.reading(MongoTransferPublicationPieces.page(_, at, Kind.Piece, None, Bounds(2, encode(first._2).size.toLong)))
    assertEquals(cut.records.map(encode), Vector(encode(first._2)))
    assert(cut.next.nonEmpty)
    val other = beside(fixture)
    val next = other.reading(MongoTransferPublicationPieces.page(_, at, Kind.Piece, cut.next, one))
    assertEquals(next.records.map(encode), Vector(encode(second._2)))
    assertEquals(next.next, None)
    val ref = second._2.payload match { case Value.Blocked(_, ref) => ref; case _ => fail("expected a blocked payload") }
    val obligation = BlockObligation(at.reservation.binding, key(second._2), ValueField.Payload, ValueForm.SemanticJson, ref)
    val raw = canonicalJson(ProductWire.encode(Chunk.codecJson, second._1))
    val head = other.reading(MongoTransferPublicationPieces.productBlock(_, at, obligation, 0L))
    val tail = other.reading(MongoTransferPublicationPieces.productBlock(_, at, obligation, BlockBytes.toLong))
    assertEquals(head ++ tail, raw)
    for ((request, offset) <- List(obligation.copy(parent = key(first._2)) -> 0L, obligation.copy(field = ValueField.Summary) -> 0L, obligation -> 1L))
      assertEquals(intercept[TransferFailure](other.reading(MongoTransferPublicationPieces.productBlock(_, at, request, offset))).code, Refusal.InvalidBytes)
    storage.writing { unit =>
      val row = PieceDocs.collection.in(unit).get(PieceDocs.key(origin, 0)).get
      PieceDocs.collection.in(unit).put(row)
    }
    assertEquals(intercept[TransferFailure](other.reading(MongoTransferPublicationPieces.productBlock(_, at, obligation, 0L))).code, Refusal.TargetChanged)
  } }}

}

final class MongoTransferPublicationPiecesMeasurementsTest extends munit.FunSuite with MongoTransferPublicationPiecesFixtures {
  override val munitTimeout: Duration = 5.minutes

  private def population(storage: MongoStorage, claim: Claim, origin: UUID, n: Int, linked: Boolean, summary: String = "population"): Unit = {
    val originRow = generation(claim, origin, n, current = false)
    val passage = Outline.root(claim.sessionId, pieces = 1, perPassage = 1, perWindow = 1, "population").passage(0)
    storage.writing { unit =>
      GenerationDocs.insert(unit, originRow, None)
      PassageDocs.collection.in(unit).insert(PassageDocs.document(origin, passage))
    }
    val content = Chunk(id(0L, 0L), claim.sessionId, "dense", summary, Nil, List(Span("k0-dense", 0, 5)), 0.0)
    val batch = 2048
    (0 until n).grouped(batch).foreach { group =>
      val docs = group.map { ordinal =>
        val chunk = content.copy(id = id(0L, n.toLong - ordinal))
        PieceDocs.document(PieceId(origin, ordinal, chunk.id), chunk, Option.when(linked)(0), 0, None)
      }
      storage.writing(unit => PieceDocs.collection.in(unit).insertAll(docs))
    }
  }

  test("a product origin with 100,000 reversed UUIDs can seek at either end and refuses one more before installation") { timed("100k link locators") { MongoFixture { fixture =>
    val storage = started(fixture)
    source(storage)
    val claim = claimed(storage)
    val origin = id(0L, 32L)
    val n = 100000
    population(storage, claim, origin, n, linked = true, summary = "雪" * 1000)
    val sampled = storage.reading(PieceDocs.collection.in(_).get(PieceDocs.key(origin, 0))).map(ContentRows.size).get
    println(s"chronicle-mongodb pieces: $n pieces, representative product BSON $sampled bytes")
    val at = witness(storage)
    val log = new StatementLog(fixture)
    try {
      var actual = Option.empty[MongoTransferPublicationPieces.Measured]
      def read(label: String, after: Option[Cursor]): MongoTransferPublicationPieces.Measured = {
        val start = System.nanoTime()
        val statements = log.during { actual = Some(storage.reading(MongoTransferPublicationPieces.measured(_, at, Kind.PieceLink, after, one))) }
        val answer = actual.get
        val set = statements.filter(_.collection == PieceDocs.collection.name)
        println(s"chronicle-mongodb pieces: $label ${answer.locatorVisits}/${answer.gapVisits} locator/gap frontier, ${answer.locatorBson}/${answer.nativeBytes} locator BSON/charged bytes, " +
          s"${set.map(_.keys).sum}/${set.map(_.documents).sum} keys/documents, ${(System.nanoTime() - start) / 1000000} ms")
        assert(!set.exists(_.scanned))
        assertEquals(answer.locatorVisits, n.toLong)
        answer
      }
      def row(i: Int): Record.PieceLink = Record.PieceLink(origin, id(0L, i.toLong), n - i, 0)
      def after(i: Int): Option[Cursor] = Some(Cursor(Kind.PieceLink, at.snapshot, CursorPosition.Keyset(key(row(i)))))
      assertEquals(read("early", None).page.records, Vector(row(1)))
      assertEquals(read("late", after(n - 1)).page.records, Vector(row(n)))
      assertEquals(read("EOF", after(n)).page, Page(Vector.empty, None))
      def physical(label: String, previous: Option[Int]): Unit = {
        val cursor = previous.map(i => Cursor(Kind.Piece, at.snapshot,
          CursorPosition.Keyset(Key(Kind.Piece, Vector(Part.Id(origin), Part.Num(i), Part.Id(id(0L, n.toLong - i)))))))
        val measured = log.during { storage.reading(MongoTransferPublicationPieces.page(_, at, Kind.Piece, cursor, one)); () }
        val pieces = measured.filter(_.collection == PieceDocs.collection.name)
        println(s"chronicle-mongodb pieces: kind 46 $label ${pieces.map(_.keys).sum}/${pieces.map(_.documents).sum} keys/documents")
        assert(!pieces.exists(_.scanned))
      }
      physical("early", None)
      physical("late", Some(n - 2))
      physical("EOF", Some(n - 1))
      val other = id(Long.MinValue, 33)
      val lastOrigin = id(-1L, 34)
      population(storage, claim, other, n, linked = true, summary = "雪" * 1000)
      population(storage, claim, lastOrigin, 1, linked = true)
      val width = 1300
      val spans = Vector.tabulate(width)(i => Run(origin, (0, i.toLong), (0, i.toLong + 1))) :+ Run(origin, (0, width.toLong), Points.Open)
      val root = generation(claim, origin, n, current = false)
      val wide = root.copy(lineageId = Some(origin), version = Some(0), held = Some(Runs.root(origin).copy(passage = spans)))
      val binding = GenerationDocs.document(wide, None)
      storage.writing(unit => GenerationDocs.collection.in(unit).put(binding))
      val changed = witness(storage)
      import MongoTransferPublicationPieces.{admitOrder, OriginCensus, linkBindingBson}
      def shape(uuid: UUID, n: Int): OriginCensus = OriginCensus(uuid, n, n, 0,
        linkBindingBson(storage.reading(GenerationDocs.collection.in(_).get(uuid.toString)).get))
      val shapes = Vector(shape(origin, n), shape(other, n), shape(lastOrigin, 1))
      val bound = Bounds.Production
      admitOrder(shapes.iterator, bound)
      def cross(label: String, from: Record.PieceLink): MongoTransferPublicationPieces.Measured = {
        val cursor = Some(Cursor(Kind.PieceLink, changed.snapshot, CursorPosition.Keyset(key(from))))
        val start = System.nanoTime()
        val statements = log.during { actual = Some(storage.reading(MongoTransferPublicationPieces.measured(_, changed, Kind.PieceLink, cursor, bound))) }
        val visits = statements.filter(_.collection == PieceDocs.collection.name).map(_.documents).sum
        val answer = actual.get
        val load = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
        println(s"chronicle-mongodb pieces: $label ${answer.locatorVisits} locators/$visits piece documents, ${answer.locatorBson}/${answer.nativeBytes} BSON/charged, ${(System.nanoTime() - start) / 1000000} ms load=$load")
        answer
      }
      val pair = cross("adjacent origins", row(n))
      assertEquals(pair.locatorVisits, 2L * n)
      assertEquals(pair.page.records.headOption, Some(Record.PieceLink(other, id(0, 1), n - 1, 0)))
      val stillA = cross("nonterminal anchor", row(n - 1))
      assertEquals(stillA.page.records, Vector(row(n)))
      val sameOrigin = cross("single full-page late", row(n - bound.records))
      assertEquals(sameOrigin.page.records.lastOption, Some(row(n)))
      val forged = Some(Cursor(Kind.PieceLink, changed.snapshot, CursorPosition.Keyset(key(row(n).copy(id = id(0, n + 4L))))))
      assertEquals(intercept[TransferFailure](storage.reading(MongoTransferPublicationPieces.page(_, changed, Kind.PieceLink, forged, one))).code, Refusal.InvalidCursor)
      val terminal = cross("one-link successor", row(n).copy(origin = other))
      assertEquals(terminal.page, Page(Vector(Record.PieceLink(lastOrigin, id(0, 1), 0, 0)), None))
      assertEquals(intercept[TransferFailure](admitOrder(shapes.updated(1, shapes(1).copy(pieces = n + 1L, links = n + 1L)).iterator, bound)).code, Refusal.Limit)
      val wideOnly = shapes.head.bindingBson
      assert(wideOnly > 102400L)
      println(s"chronicle-mongodb pieces: charged wide binding $wideOnly BSON bytes")
      val moreRuns = Limits.production.publications.runs - 4
      val largeBinding = wide.copy(held = Some(wide.holds.copy(passage = Vector.tabulate(moreRuns)(i => Run(origin, (0, i.toLong), (0, i.toLong + 1))) :+
        Run(origin, (0, moreRuns.toLong), Points.Open))))
      val beforeAdmission = storage.reading(_.head)
      val tooWide = shapes.head.copy(bindingBson = linkBindingBson(GenerationDocs.document(largeBinding, None)))
      val rangeRefusal = intercept[TransferFailure](admitOrder(shapes.updated(0, tooWide).iterator, bound))
      assertEquals((rangeRefusal.code, rangeRefusal.kind, rangeRefusal.range),
        (Refusal.Limit, Some(Kind.PieceLink), Some(rangeOf(key(row(1).copy(origin = other))))))
      assertEquals(storage.reading(_.head), beforeAdmission)
      val over = intercept[TransferFailure](MongoTransferPublicationPieces.admitOrigin(origin, n.toLong + 1L, n.toLong + 1L))
      assertEquals((over.code, over.kind, over.range), (Refusal.Limit, Some(Kind.PieceLink), Some(rangeOf(key(row(1))))))
      val chunk = Chunk(id(0L, n.toLong + 1L), claim.sessionId, "dense", "last", Nil, List(Span("k0-dense", 0, 5)), 0.0)
      storage.writing(unit => PieceDocs.collection.in(unit).insert(PieceDocs.document(PieceId(origin, n, chunk.id), chunk, Some(0), 0, None)))
      val tooMany = witness(storage)
      assertEquals(intercept[TransferFailure](storage.reading(MongoTransferPublicationPieces.page(_, tooMany, Kind.PieceLink, None, one))).code, Refusal.Limit)
    } finally log.close()
  } }}

  test("a bounded link seek crosses a gap spanning historical origins and checks both over-limit and trailing gaps") { timed("sparse link seek") { MongoFixture { fixture =>
    val storage = started(fixture)
    source(storage)
    val claim = claimed(storage)
    val gap = MongoTransferPublicationPieces.GapLimit
    val first = id(0L, 1L)
    val following = id(Long.MinValue, 0L)
    population(storage, claim, first, 1, linked = true)
    population(storage, claim, id(0L, 2L), gap / 2, linked = false)
    population(storage, claim, id(Long.MaxValue, 0L), gap - gap / 2, linked = false)
    population(storage, claim, following, 1, linked = true)
    val start: Record.PieceLink = Record.PieceLink(first, id(0L, 1L), 0, 0)
    val end: Record.PieceLink = Record.PieceLink(following, id(0L, 1L), 0, 0)
    def atRow(at: ExportWitness.Target, r: Record.PieceLink): Option[Cursor] = Some(Cursor(Kind.PieceLink, at.snapshot, CursorPosition.Keyset(key(r))))
    val at = witness(storage)
    import MongoTransferPublicationPieces.{admitOrder, OriginCensus}
    def shape(id: UUID, pieces: Long, links: Long, prefix: Long): OriginCensus = OriginCensus(id, pieces, links, prefix,
      MongoTransferPublicationPieces.linkBindingBson(storage.reading(GenerationDocs.collection.in(_).get(id.toString)).get))
    val census = Vector(shape(first, 1, 1, 0), shape(id(0L, 2L), gap / 2, 0, gap / 2),
      shape(id(Long.MaxValue, 0L), gap - gap / 2, 0, gap - gap / 2), shape(following, 1, 1, 0))
    admitOrder(census.iterator, one)
    def read(label: String, at: ExportWitness.Target, from: Record.PieceLink): MongoTransferPublicationPieces.Measured = {
      val log = new StatementLog(fixture)
      var actual = Option.empty[MongoTransferPublicationPieces.Measured]
      val start = System.nanoTime()
      val statements = try log.during { actual = Some(storage.reading(MongoTransferPublicationPieces.measured(_, at, Kind.PieceLink, atRow(at, from), one))) }
      finally log.close()
      val live = statements.filter(_.collection == PieceDocs.collection.name)
      println(s"chronicle-mongodb pieces: gap $label ${live.map(_.keys).sum}/${live.map(_.documents).sum} keys/documents, ${(System.nanoTime() - start) / 1000000} ms")
      assert(!live.exists(_.scanned))
      actual.get
    }
    val measured = read("between origins", at, start)
    assertEquals(measured.page.records, Vector(end))
    assert(measured.gapVisits >= gap.toLong)
    println(s"chronicle-mongodb pieces sparse: ${measured.gapVisits} visits, ${measured.nativeBytes} BSON/seek bytes")
    val late = id(-1L, -2L)
    population(storage, claim, late, gap, linked = false)
    val trailed = witness(storage)
    admitOrder((census :+ shape(late, gap, 0, gap)).iterator, one)
    val tail = read("trailing", trailed, end)
    assertEquals(tail.page, Page(Vector.empty, None))
    val middle = id(Long.MaxValue, -1L)
    population(storage, claim, middle, 1, linked = false)
    val after = witness(storage)
    val beforeRefusal = storage.reading(_.head)
    val over = intercept[TransferFailure](admitOrder((census.init :+ shape(middle, 1, 0, 1) :+ census.last).iterator, one))
    assertEquals((over.code, over.kind, over.range), (Refusal.Limit, Some(Kind.PieceLink), Some(rangeOf(key(end)))))
    assertEquals(intercept[TransferFailure](storage.reading(MongoTransferPublicationPieces.page(_, after, Kind.PieceLink, atRow(after, start), one))).code, Refusal.Limit)
    assertEquals(storage.reading(_.head), beforeRefusal)
  } }}
}
