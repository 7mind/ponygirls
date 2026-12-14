package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.{Chunk, PassageInfo, PassagePoint, PassageSourceSpan, Span}
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import org.bson.{BsonDocument, BsonNull, BsonValue}
import ponygirls.mongodb.{Doc, MongoFailure, Stored}
import scala.concurrent.duration.*

/** The documents of publications on the MongoDB storage and their reads, over documents that the cases write
  * themselves: each document as its Scaladoc states it, field by field and type by type, and that one which was not
  * written so cannot be read; the versions of a lineage; what a generation holds, read by its runs (a page of
  * chunks with its charge, the passages, a passage by its id, its spans, what a publication reads back of what it
  * staged and of its parent); the two documents that make a piece searchable; the counts of pieces by a tag; and the
  * scope document with its one writer. What the units of a publication do with them is MongoPublicationTest's. */
final class MongoPublicationDocsTest extends munit.FunSuite {
  override val munitTimeout: Duration = 2.minutes
  private val config = Fixtures.config()
  private def started(fixture: MongoFixture): MongoStorage = {
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    storage
  }
  private def text(value: String): BsonValue = Doc.text(value)
  private val nothing: BsonValue = BsonNull.VALUE
  /** `body` fails for a stored document that cannot be read: the store's `stored-row`, which a unit's boundary makes a
    * storage failure of the class `Fault`. */
  private def storedRow(body: => Any)(using munit.Location): Unit = {
    val failure = try { body; fail("a document that this storage does not write was read") } catch { case error: MongoFailure => Failures.ofStore(error); case error: StorageFailure => error }
    assertEquals((StorageFailure.classOf(failure), StorageFailure.state(failure)), (Some(StorageFailureClass.Fault), Some("stored-row")))
  }
  private def refused(body: => Any): (String, String) = { val error = intercept[DomainError](body); (error.code, error.detail) }
  private def rows(fixture: MongoFixture, collection: Collection): Vector[BsonDocument] = fixture.db.rows(collection.name)
  private def put(storage: MongoStorage, collection: Collection, document: BsonDocument): Unit = storage.writing(_.in(collection.name).put(document))
  private val session = UUID.randomUUID()
  private def chunk(text: String, tags: List[String]): Chunk = Chunk(UUID.randomUUID(), session, text, s"summary of $text", tags, List(Span("m1", 4, 4 + text.getBytes(UTF_8).length)), 0.0)
  private def piece(ordinal: Int, text: String, tags: List[String] = Nil, passage: Int = 0): ProblemRows.Piece =
    ProblemRows.Piece(passage, ordinal, chunk(text, tags), ProblemRows.Embedded.Accepted(List(1.0, 0.5 + ordinal, 0.1)), ProblemPassages.SourceSpan("m1", 9, 4, 4 + text.getBytes(UTF_8).length))
  private def passage(ordinal: Int, id: UUID, spans: Long): ProblemPassages.Passage = ProblemPassages.Passage(id, ordinal, "initial", s"passage $ordinal", List("p", s"t$ordinal"),
    ProblemPassages.SourcePoint("m1", 0, 0), ProblemPassages.SourcePoint("m2", 1, 7), 70L, spans, 3L)
  private def staging(job: UUID, run: UUID): StoredStaging = StoredStaging(job, run, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), None, Int.MaxValue, StagedPhase.Passages, 0, None,
    invalid = false, Last.none, Vector.empty, Vector.empty, rows = false, described = false, abandoned = false, 0L)
  private def generation(source: UUID, lineage: Option[UUID] = None): StoredGeneration = {
    val id = UUID.randomUUID()
    StoredGeneration(id, source, "profile", "ContextAwareProblems", lineage.getOrElse(id), UUID.randomUUID(), UUID.randomUUID(), 1, 0, 0, None, None, retired = false, None)
  }
  /** A generation as its switch leaves it: `version` of its lineage, holding `held`. */
  private def published(storage: MongoStorage, staged: StoredGeneration, version: Int, held: Held, cut: Option[String] = None): StoredGeneration = {
    storage.writing { unit => GenerationDocs.insert(unit, staged, cut); GenerationDocs.publish(unit, staged.id, version, held) }
    staged.copy(version = Some(version), held = Some(held))
  }
  private def write(storage: MongoStorage, generation: UUID, pieces: Seq[ProblemRows.Piece]): Unit = storage.writing(PieceWrite.insert(_, pieces.map(PieceWrite.of("a", session, generation, _))))

  test("the catalogue holds the eleven collections of publications, each under its name and with its indexes: the generations by a lineage's versions and by source, the passages by a passage's id, the words by an owner's words, the scope documents by their owner") {
    assertEquals(PublicationPorts.collections.map(_.name), Vector("ch_staged", "ch_generations", "ch_passages", "ch_spans", "ch_pieces", "ch_tag_deltas", "ch_tag_counts", "ch_leftovers", "ch_words",
      "ch_vectors", "ch_published"))
    assert(PublicationPorts.collections.forall(Catalogue.all.contains))
    assertEquals(PublicationPorts.collections.map(_.indexes.map(index => (index.name, index.keys.toBsonDocument, index.unique))), Vector(Vector.empty,
      Vector(("lineage", Doc("lineage" -> Doc.int(1), "version" -> Doc.int(1)), false), ("source", Doc("source" -> Doc.int(1), "_id" -> Doc.int(1)), false)), Vector(("byId", Doc("pid" -> Doc.int(1)), false)), Vector.empty, Vector.empty, Vector.empty, Vector.empty, Vector.empty,
      Vector(("owned", Doc("owner" -> Doc.int(1), "w" -> Doc.int(1)), false)), Vector.empty, Vector(("owner", Doc("owner" -> Doc.int(1)), false))))
    assertEquals(PublicationLimits.production, PublicationLimits(maintenanceRows = 500, runs = 16384, tags = 12000, tagBytes = 8388608L, cutBytes = 4194304L))
    intercept[IllegalArgumentException](PublicationLimits.production.copy(maintenanceRows = 0))
    intercept[IllegalArgumentException](PublicationLimits.production.copy(runs = 2))
  }

  test("a staged generation's document holds the staged generation under its job and its run, each value with the type the layout names and what it lacks as null; read back it is the staged generation; a job's are the keys under its id; and each unit that changes one advances its revision") { MongoFixture { fixture =>
    val storage = started(fixture)
    val (job, run, other) = (UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
    val bare = staging(job, run)
    val (open, parent) = (UUID.randomUUID(), UUID.randomUUID())
    val whole = staging(job, other).copy(parent = Some(parent), horizon = 2, phase = StagedPhase.Pieces, step = 7, counts = Some(ProblemRows.Counts(9, 4, 250)), invalid = true,
      last = Last(3L, 3, 11L, 249L), open = Vector(open -> 4), rewritten = Vector(10L, 74L), rows = true, described = true, abandoned = true, rev = 12L)
    assertEquals(StagedDocs.document(bare), Doc("_id" -> text(s"$job/$run"), "generation" -> text(bare.generation.toString), "source" -> text(bare.source.toString), "lineage" -> text(bare.lineage.toString),
      "parent" -> nothing, "horizon" -> Doc.int(Int.MaxValue), "phase" -> text("Passages"), "step" -> Doc.int(0), "counts" -> nothing, "invalid" -> Doc.flag(false),
      "last" -> Doc("passage" -> Doc.long(-1L), "spanMajor" -> Doc.int(0), "span" -> Doc.long(-1L), "piece" -> Doc.long(-1L)), "open" -> Doc.array(Nil), "rewritten" -> Doc.array(Nil),
      "rows" -> Doc.flag(false), "described" -> Doc.flag(false), "abandoned" -> Doc.flag(false), "rev" -> Doc.long(0L)))
    assertEquals(StagedDocs.document(whole), Doc("_id" -> text(s"$job/$other"), "generation" -> text(whole.generation.toString), "source" -> text(whole.source.toString), "lineage" -> text(whole.lineage.toString),
      "parent" -> text(parent.toString), "horizon" -> Doc.int(2), "phase" -> text("Pieces"), "step" -> Doc.int(7), "counts" -> Doc.array(List(Doc.int(9), Doc.int(4), Doc.int(250))), "invalid" -> Doc.flag(true),
      "last" -> Doc("passage" -> Doc.long(3L), "spanMajor" -> Doc.int(3), "span" -> Doc.long(11L), "piece" -> Doc.long(249L)),
      "open" -> Doc.array(List(Doc("id" -> text(open.toString), "ordinal" -> Doc.int(4)))), "rewritten" -> Doc.array(List(Doc.long(10L), Doc.long(74L))),
      "rows" -> Doc.flag(true), "described" -> Doc.flag(true), "abandoned" -> Doc.flag(true), "rev" -> Doc.long(12L)))
    val elsewhere = staging(UUID.randomUUID(), run)
    storage.writing { unit => StagedDocs.insert(unit, bare); StagedDocs.insert(unit, whole); StagedDocs.insert(unit, elsewhere) }
    assertEquals(storage.reading(unit => (StagedDocs.get(unit, job, run), StagedDocs.get(unit, job, other), StagedDocs.get(unit, run, job))), (Some(bare), Some(whole), None))
    assertEquals(storage.reading(StagedDocs.ofJob(_, job)).toSet, Set(bare, whole))
    assertEquals(storage.reading(StagedDocs.sweepPage(_, None, 10)).map(found => StagedDocs.key(found.job, found.run)), Vector(bare, whole, elsewhere).map(found => StagedDocs.key(found.job, found.run)).sorted)
    val first = storage.reading(StagedDocs.sweepPage(_, None, 1))
    assertEquals(storage.reading(StagedDocs.sweepPage(_, first.lastOption.map(found => StagedDocs.key(found.job, found.run)), 10)).size, 2)
    assertEquals(whole.point, StagedGeneration(whole.generation, StagedPhase.Pieces, 7, Some(ProblemRows.Counts(9, 4, 250)), invalid = true, lineageTags = false, Some(parent), Some(2)))
    assert(bare.point.lineageTags)
    // A unit that changes the document writes it whole under its next revision.
    val advanced = storage.writing(StagedDocs.advance(_, bare.copy(step = 3)))
    assertEquals((advanced, storage.reading(StagedDocs.get(_, job, run))), (bare.copy(step = 3, rev = 1L), Some(bare.copy(step = 3, rev = 1L))))
    storage.writing(StagedDocs.delete(_, whole))
    assertEquals(storage.reading(StagedDocs.ofJob(_, job)), Vector(advanced))
    // A document that this storage did not write so.
    val written = StagedDocs.document(advanced)
    def broken(change: BsonDocument => Unit): Unit = { val changed = written.clone(); change(changed); put(storage, StagedDocs.collection, changed); storedRow(storage.reading(StagedDocs.get(_, job, run))) }
    List("generation", "source", "lineage", "parent", "horizon", "phase", "step", "counts", "invalid", "last", "open", "rewritten", "rows", "described", "abandoned", "rev").foreach(field => broken { changed => changed.remove(field); () })
    broken { changed => changed.put("phase", text("Search")); () }
    broken { changed => changed.put("counts", Doc.array(List(Doc.int(1), Doc.int(2)))); () }
    broken { changed => changed.put("rev", Doc.int(1)); () }
    broken { changed => changed.put("rewritten", Doc.array(List(Doc.int(1)))); () }
    broken { changed => changed.put("open", Doc.array(List(text("a passage")))); () }
    broken { changed => changed.put("generation", text(advanced.generation.toString.toUpperCase)); () }
    put(storage, StagedDocs.collection, written)
    assertEquals(storage.reading(StagedDocs.get(_, job, run)), Some(advanced))
  }}

  test("a generation's document holds the generation under its id: staged, without a version and without what it holds; from its switch on with both, each run as its origin and its two points; its cut stays in the store unless it is asked for; a document that was not written so cannot be read") { MongoFixture { fixture =>
    val storage = started(fixture)
    val staged = generation(UUID.randomUUID()).copy(revision = 3, passages = 4, pieces = 250, parent = Some(UUID.randomUUID()), format = GenerationRows.lineageFormat)
    val cut = """{"window":3,"text":"a cut is megabytes at the most"}"""
    storage.writing(GenerationDocs.insert(_, staged, Some(cut)))
    assertEquals(rows(fixture, GenerationDocs.collection), Vector(Doc("_id" -> text(staged.id.toString), "source" -> text(staged.source.toString), "profile" -> text("profile"),
      "format" -> text("ContextAwareProblemsLineage"), "lineage" -> text(staged.lineage.toString), "run" -> text(staged.run.toString), "job" -> text(staged.job.toString), "revision" -> Doc.int(3),
      "passages" -> Doc.int(4), "pieces" -> Doc.int(250), "version" -> nothing, "parent" -> text(staged.parent.get.toString), "cut" -> text(cut), "retired" -> Doc.flag(false), "held" -> nothing)))
    assertEquals(storage.reading(unit => (Generations.get(unit, staged.id), GenerationDocs.cut(unit, staged.id), Generations.get(unit, UUID.randomUUID()), GenerationDocs.cut(unit, UUID.randomUUID()))),
      (Some(staged), Some(cut), None, None))
    assert(staged.current && !staged.copy(format = "LegacyAnnotations").current)
    storedRow(staged.holds)
    val other = UUID.randomUUID()
    val held = Held(Vector(Run(other, (0, 0L), (0, 200L)), Run(staged.id, (0, 200L), Points.Open)), Vector(Run(other, (0, 0L), (0, 3L)), Run(staged.id, (0, 3L), Points.Open)),
      Vector(Run(other, (0, 0L), (3, 5L)), Run(staged.id, (3, 5L), Points.Open)))
    storage.writing(GenerationDocs.publish(_, staged.id, 2, held))
    def run(origin: UUID, lo: (Int, Long), hi: (Int, Long)): BsonDocument = Doc("g" -> text(origin.toString), "loMajor" -> Doc.int(lo._1), "lo" -> Doc.long(lo._2), "hiMajor" -> Doc.int(hi._1), "hi" -> Doc.long(hi._2))
    val written = rows(fixture, GenerationDocs.collection).head
    assertEquals((written.get("version"), written.get("cut")), (Doc.int(2), text(cut)))
    assertEquals(written.get("held"), Doc("piece" -> Doc.array(List(run(other, (0, 0L), (0, 200L)), run(staged.id, (0, 200L), (Int.MaxValue, Long.MaxValue)))),
      "passage" -> Doc.array(List(run(other, (0, 0L), (0, 3L)), run(staged.id, (0, 3L), (Int.MaxValue, Long.MaxValue)))),
      "span" -> Doc.array(List(run(other, (0, 0L), (3, 5L)), run(staged.id, (3, 5L), (Int.MaxValue, Long.MaxValue))))))
    val switched = staged.copy(version = Some(2), held = Some(held))
    assertEquals((storage.reading(Generations.get(_, staged.id)), switched.holds), (Some(switched), held))
    storage.writing(GenerationDocs.mark(_, staged.id, "LegacyAnnotations", retired = true))
    assertEquals(storage.reading(Generations.get(_, staged.id)), Some(switched.copy(format = "LegacyAnnotations", retired = true)))
    assertEquals(refused(storage.writing(GenerationDocs.mark(_, UUID.randomUUID(), "LegacyAnnotations", retired = true)))._1, "internal")
    def broken(change: BsonDocument => Unit): Unit = { val changed = written.clone(); change(changed); put(storage, GenerationDocs.collection, changed); storedRow(storage.reading(Generations.get(_, staged.id))) }
    List("source", "profile", "format", "lineage", "run", "job", "revision", "passages", "pieces", "version", "parent", "retired", "held").foreach(field => broken { changed => changed.remove(field); () })
    broken { changed => changed.put("version", Doc.long(2L)); () }
    broken { changed => changed.put("held", Doc("piece" -> Doc.array(Nil), "passage" -> Doc.array(Nil))); () }
    broken { changed => changed.put("held", Doc("piece" -> Doc.array(List(Doc("g" -> text("no id"), "loMajor" -> Doc.int(0), "lo" -> Doc.long(0L), "hiMajor" -> Doc.int(0), "hi" -> Doc.long(1L)))), "passage" -> Doc.array(Nil), "span" -> Doc.array(Nil))); () }
    broken { changed => changed.put("lineage", text("not an id")); () }
    // The cut alone can be missing from what a read is given: it is asked for by a statement of its own.
    put(storage, GenerationDocs.collection, { val changed = written.clone(); changed.put("cut", Doc.int(3)); changed })
    assertEquals(storage.reading(Generations.get(_, staged.id)), Some(switched))
    storedRow(storage.reading(GenerationDocs.cut(_, staged.id)))
    storage.writing(GenerationDocs.delete(_, staged.id))
    assertEquals(storage.reading(Generations.get(_, staged.id)), None)
  }}

  test("the versions of a lineage are its published generations in the order of their versions, the root's first, each with the run and the job that published it; a staged generation of the lineage is none of them, and neither is a version of another lineage") { MongoFixture { fixture =>
    val storage = started(fixture)
    val source = UUID.randomUUID()
    val root = published(storage, generation(source), 0, Runs.root(UUID.randomUUID()))
    val versions = (1 to 3).map(version => published(storage, generation(source, Some(root.id)), version, Runs.root(UUID.randomUUID())))
    val staged = generation(source, Some(root.id))
    val elsewhere = published(storage, generation(source), 0, Runs.root(UUID.randomUUID()))
    storage.writing(GenerationDocs.insert(_, staged, None))
    def version(of: StoredGeneration): StoredVersion = StoredVersion(of.lineage, of.version.get, of.id, of.run, of.job)
    assertEquals(storage.reading(Generations.versions(_, root.id, 3)), (root +: versions).map(version).toVector)
    assertEquals(storage.reading(Generations.versions(_, root.id, 1)), Vector(root, versions.head).map(version))
    assertEquals(storage.reading(Generations.versions(_, root.id, 0)), Vector(version(root)))
    assertEquals(storage.reading(unit => (Generations.latest(unit, root.id), Generations.latest(unit, elsewhere.id), Generations.latest(unit, UUID.randomUUID()))),
      (Some(version(versions.last)), Some(version(elsewhere)), None))
    assertEquals(storage.reading(unit => (GenerationDocs.versionOf(unit, root.id, 2), GenerationDocs.versionOf(unit, root.id, 4), GenerationDocs.versionOf(unit, elsewhere.id, 0))),
      (Some(versions(1).id), None, Some(elsewhere.id)))
    // A lineage whose one generation is staged has no version.
    val only = generation(source)
    storage.writing(GenerationDocs.insert(_, only, None))
    assertEquals(storage.reading(unit => (Generations.latest(unit, only.id), Generations.versions(unit, only.id, 9), GenerationDocs.versionOf(unit, only.id, 0))), (None, Vector.empty, None))
  }}

  test("what is left to remove is an entry under its source, its kind and what it names: the rows of a deleted staged generation, a replaced lineage with the next version to clear, a range of an origin's pieces under the ordinal it began at with where it stands; a source's are the keys under its id") { MongoFixture { fixture =>
    val storage = started(fixture)
    val (source, other, generation, lineage, origin) = (UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
    val entries = List[Leftover](Leftover.Staged(source, generation), Leftover.Lineage(source, lineage, 2), Leftover.Range(source, origin, 40L, 55L, 90L), Leftover.Range(source, origin, 100L, 100L, 120L),
      Leftover.Staged(other, generation))
    assertEquals(entries.map(Leftovers.document), List(
      Doc("_id" -> text(s"$source/staged/$generation"), "kind" -> text("staged"), "id" -> text(generation.toString), "lo" -> nothing, "hi" -> nothing, "next" -> Doc.int(0)),
      Doc("_id" -> text(s"$source/lineage/$lineage"), "kind" -> text("lineage"), "id" -> text(lineage.toString), "lo" -> nothing, "hi" -> nothing, "next" -> Doc.int(2)),
      Doc("_id" -> text(s"$source/range/$origin/0000000000000000040"), "kind" -> text("range"), "id" -> text(origin.toString), "lo" -> Doc.long(55L), "hi" -> Doc.long(90L), "next" -> Doc.int(0)),
      Doc("_id" -> text(s"$source/range/$origin/0000000000000000100"), "kind" -> text("range"), "id" -> text(origin.toString), "lo" -> Doc.long(100L), "hi" -> Doc.long(120L), "next" -> Doc.int(0)),
      Doc("_id" -> text(s"$other/staged/$generation"), "kind" -> text("staged"), "id" -> text(generation.toString), "lo" -> nothing, "hi" -> nothing, "next" -> Doc.int(0))))
    storage.writing(unit => entries.foreach(Leftovers.put(unit, _)))
    assertEquals(storage.reading(unit => entries.map(entry => Leftovers.get(unit, entry.key))), entries.map(Option(_)))
    assertEquals(storage.reading(Leftovers.of(_, source, None, 10)).toSet, entries.take(4).toSet)
    val page = storage.reading(Leftovers.of(_, source, None, 3))
    assertEquals((page.size, storage.reading(Leftovers.of(_, source, page.lastOption.map(_.key), 3)).size), (3, 1))
    assertEquals(storage.reading(Leftovers.all(_, None, 10)).toSet, entries.toSet)
    assertEquals(storage.reading(Leftovers.all(_, None, 10)).map(_.key), entries.map(_.key).sorted.toVector)
    // An entry is its own cursor: written again under its key it stands where its unit left it.
    storage.writing(Leftovers.put(_, Leftover.Range(source, origin, 40L, 70L, 90L)))
    assertEquals(storage.reading(Leftovers.get(_, entries(2).key)), Some(Leftover.Range(source, origin, 40L, 70L, 90L)))
    storage.writing(Leftovers.delete(_, entries(1)))
    assertEquals(storage.reading(Leftovers.get(_, entries(1).key)), None)
    val written = Leftovers.document(entries(2))
    def broken(change: BsonDocument => Unit): Unit = { val changed = written.clone(); change(changed); put(storage, Leftovers.collection, changed); storedRow(storage.reading(Leftovers.get(_, entries(2).key))) }
    List("kind", "id", "lo", "hi", "next").foreach(field => broken { changed => changed.remove(field); () })
    broken { changed => changed.put("kind", text("staged")); () }
    broken { changed => changed.put("kind", text("purged")); () }
    broken { changed => changed.put("id", text(UUID.randomUUID().toString)); () }
    broken { changed => changed.put("lo", nothing); () }
  }}

  test("the rows of a generation are a document each under the generation and the row's point: a passage with its id and what a reader is shown of it, a span, a piece with what its chunk costs a read, the ordinal of its passage and the position of its message") { MongoFixture { fixture =>
    val storage = started(fixture)
    val generation = UUID.randomUUID()
    val (first, pid) = (piece(3, "a piece", List("x", "y"), passage = 2), UUID.randomUUID())
    val closed = passage(2, pid, 4L)
    val span = ProblemPassages.SpanUpdate(pid, 12L, ProblemPassages.SourceSpan("m7", 5, 100, 164))
    storage.writing { unit =>
      PieceDocs.collection.in(unit).insert(PieceDocs.document(generation, first))
      PassageDocs.collection.in(unit).insert(PassageDocs.document(generation, closed))
      SpanDocs.collection.in(unit).insert(SpanDocs.document(generation, 2, span))
    }
    val encoded = Wire.encode(Chunk.codecJson, first.chunk)
    assertEquals(rows(fixture, PieceDocs.collection), Vector(Doc("_id" -> text(s"$generation/0000000003"), "value" -> text(encoded.noSpaces), "cost" -> Doc.long(ReadBudget.bytes(Json.obj("value" -> encoded))),
      "passage" -> Doc.int(2), "position" -> Doc.int(9))))
    val info = PassageInfo(pid, 2, "passage 2", List("p", "t2"), PassagePoint("m1", 0, 0), PassagePoint("m2", 1, 7), 70L, 4L, 3L)
    assertEquals(rows(fixture, PassageDocs.collection), Vector(Doc("_id" -> text(s"$generation/0000000002"), "pid" -> text(pid.toString), "initial" -> text(closed.initialSummary), "value" -> text(Wire.encode(PassageInfo.codecJson, info).noSpaces))))
    assertEquals(rows(fixture, SpanDocs.collection), Vector(Doc("_id" -> text(s"$generation/0000000002/0000000000000000012"),
      "value" -> text(Wire.encode(PassageSourceSpan.codecJson, PassageSourceSpan("m7", 5, 100, 164)).noSpaces))))
    val stored = rows(fixture, PieceDocs.collection).map(Stored(PieceDocs.collection.name, _)).head
    assertEquals((PieceDocs.chunk(stored), PieceDocs.cost(stored), PieceDocs.piece(stored, 3, List(0.25, 0.5))), (first.chunk, ReadBudget.bytes(Json.obj("value" -> encoded)), first.copy(embedded = ProblemRows.Embedded.Rewritten(first.chunk.id, Some(List(0.25, 0.5))))))
    assertEquals((PassageDocs.info(rows(fixture, PassageDocs.collection).head), PassageDocs.named(rows(fixture, PassageDocs.collection).head)), (info, (generation, 2)))
    assertEquals((SpanDocs.span(rows(fixture, SpanDocs.collection).head), SpanDocs.ordinal(rows(fixture, SpanDocs.collection).head)), (PassageSourceSpan("m7", 5, 100, 164), 12L))
    storedRow(PieceDocs.chunk(Stored(PieceDocs.collection.name, Doc("_id" -> text("k"), "value" -> text("""{"id":"no chunk"}""")))))
    storedRow(PieceDocs.chunk(Stored(PieceDocs.collection.name, Doc("_id" -> text("k"), "value" -> text("no JSON")))))
    storedRow(PassageDocs.named(Doc("_id" -> text(s"$generation/3"), "pid" -> text(pid.toString))))
  }}

  test("a view names a published generation of its source and its revision, or is refused in the port's order: not found for another source, another revision or a generation that is still staged, then retired, then not in a current format") { MongoFixture { fixture =>
    val storage = started(fixture)
    val source = UUID.randomUUID()
    val current = published(storage, generation(source).copy(revision = 2, pieces = 4, passages = 1), 0, Runs.root(UUID.randomUUID()))
    val staged = generation(source).copy(revision = 2)
    storage.writing(GenerationDocs.insert(_, staged, None))
    val viewed = storage.reading(PublicationPorts.forView(_, source, current.id, 2, None))
    assertEquals((viewed, viewed.id, viewed.pieces, viewed.passages, viewed.holds), (current, current.id, 4, 1, current.holds))
    val noView = ("not-found", "content view not found")
    assertEquals(refused(storage.reading(PublicationPorts.forView(_, UUID.randomUUID(), current.id, 2, None))), noView)
    assertEquals(refused(storage.reading(PublicationPorts.forView(_, source, current.id, 1, None))), noView)
    assertEquals(refused(storage.reading(PublicationPorts.forView(_, source, staged.id, 2, None))), noView)
    assertEquals(refused(storage.reading(PublicationPorts.forView(_, source, UUID.randomUUID(), 2, None))), noView)
    storage.writing(GenerationDocs.mark(_, current.id, "LegacyAnnotations", retired = false))
    assertEquals(refused(storage.reading(PublicationPorts.forView(_, source, current.id, 2, None))), ("unavailable", "indexed content view is not in the current passage format"))
    storage.writing(GenerationDocs.mark(_, current.id, "LegacyAnnotations", retired = true))
    assertEquals(refused(storage.reading(PublicationPorts.forView(_, source, current.id, 2, None))), ("indexed-view-retired", "indexed content view was retired by an explicit rebuild"))
    assertEquals(refused(storage.reading(PublicationPorts.forView(_, source, current.id, 3, None))), noView, "a retired generation of another revision is no view at all")
    storage.writing(GenerationDocs.mark(_, current.id, GenerationRows.lineageFormat, retired = false))
    assertEquals(storage.reading(PublicationPorts.forView(_, source, current.id, 2, None)), current.copy(format = GenerationRows.lineageFormat))
  }}

  test("a page of a generation's chunks is the pieces at its ordinals through the generation's runs, in the order of the ordinals whatever generation wrote each, with the count of the generation's chunks; under a bound it is charged the stored costs of its chunks and the count, and without one nothing; a page that does not hold exactly its ordinals is a fault of the projection") { MongoFixture { fixture =>
    val storage = started(fixture)
    val source = UUID.randomUUID()
    // The root wrote the pieces 0 to 9; its next version wrote 4 and 5 again and the pieces from 8 on, 14 in all.
    val root = generation(source).copy(pieces = 10)
    val next = generation(source, Some(root.id)).copy(pieces = 14, parent = Some(root.id))
    val (old, fresh) = ((0 until 10).map(ordinal => piece(ordinal, s"root $ordinal")), (List(4, 5) ++ (8 until 14)).map(ordinal => piece(ordinal, s"next $ordinal")))
    write(storage, root.id, old); write(storage, next.id, fresh)
    val first = published(storage, root, 0, Runs.root(root.id))
    val held = Runs.next(first.holds, List(GenerationRows.Kind.Piece -> List(((0, 4L), (0, 6L)), ((0, 8L), Points.Open)), GenerationRows.Kind.Passage -> List(((0, 1L), Points.Open)),
      GenerationRows.Kind.Span -> List(((0, 2L), Points.Open))), next.id)
    val second = published(storage, next, 1, held)
    def chunks(of: StoredGeneration, offset: Int, limit: Int): (Long, Int, List[String]) = storage.reading { unit =>
      val (charge, total, fetch) = PublicationPorts.chunkPage(unit, of, offset, limit, Some(5.seconds))
      (charge, total, fetch().map(_.text))
    }
    def cost(pieces: Seq[ProblemRows.Piece]): Long = pieces.map(of => ReadBudget.bytes(Json.obj("value" -> Wire.encode(Chunk.codecJson, of.chunk)))).sum
    def counted(total: Int): Long = JsonUtf8Size(Json.obj("count" -> Json.fromInt(total)))
    val whole = (0 until 14).map(ordinal => if (ordinal < 4 || ordinal == 6 || ordinal == 7) old(ordinal) else fresh.find(_.ordinal == ordinal).get)
    assertEquals(chunks(second, 0, 100), (cost(whole) + counted(14), 14, whole.map(_.chunk.text).toList))
    assertEquals(chunks(second, 3, 4), (cost(whole.slice(3, 7)) + counted(14), 14, List("root 3", "next 4", "next 5", "root 6")))
    assertEquals(chunks(second, 13, 100), (cost(whole.slice(13, 14)) + counted(14), 14, List("next 13")))
    assertEquals(chunks(second, 14, 10), (counted(14), 14, Nil), "a page from an ordinal past the last is empty and charged the count")
    assertEquals(chunks(first, 0, 100), (cost(old) + counted(10), 10, old.map(_.chunk.text).toList), "the parent reads as before its next version")
    assertEquals(chunks(first, 8, 1), (cost(old.slice(8, 9)) + counted(10), 10, List("root 8")))
    // Without a bound the read is charged nothing, and the costs are not asked for.
    val log = new StatementLog(fixture)
    try {
      var page = (0L, 0, List.empty[String])
      val statements = log.during { page = storage.reading { unit => val (charge, total, fetch) = PublicationPorts.chunkPage(unit, second, 3, 4, None); (charge, total, fetch().map(_.text)) } }
      assertEquals(page, (0L, 14, List("root 3", "next 4", "next 5", "root 6")))
      assertEquals(statements.map(_.named), Vector("ch_pieces query"))
    } finally log.close()
    // A generation that says it has more pieces than its runs hold rows of.
    val short = published(storage, generation(source).copy(pieces = 3), 0, Runs.root(root.id).copy(piece = Vector(Run(root.id, (0, 0L), (0, 2L)), Run(UUID.randomUUID(), (0, 2L), Points.Open))))
    assertEquals(chunks(short, 0, 2)._3, List("root 0", "root 1"))
    assertEquals(refused(chunks(short, 0, 3)), ("projection", "publication projection missing"))
    assertEquals(refused(chunks(short, 2, 1)), ("projection", "publication projection missing"))
  }}

  test("the passages of a generation are read by their ordinals through its runs, a passage by its id as the generation holds it, and a passage's spans by their ordinals through the runs of the spans: a passage that was open at the parent's cut keeps its id, and each view reads its own row of it") { MongoFixture { fixture =>
    val storage = started(fixture)
    val source = UUID.randomUUID()
    val root = generation(source).copy(passages = 3)
    val next = generation(source, Some(root.id)).copy(passages = 4, parent = Some(root.id))
    val ids = (0 until 4).map(_ => UUID.randomUUID())
    // The root closed the passages 0 to 2; its next version closed the passage 2 again, with more spans, and 3.
    val (old, fresh) = ((0 until 3).map(ordinal => passage(ordinal, ids(ordinal), 2L)), List(passage(2, ids(2), 5L).copy(summary = "passage 2 continued"), passage(3, ids(3), 1L)))
    def span(passage: Int, ordinal: Long, start: Int): ProblemPassages.SpanUpdate = ProblemPassages.SpanUpdate(ids(passage), ordinal, ProblemPassages.SourceSpan(s"m$passage", passage, start, start + 10))
    storage.writing { unit =>
      PassageDocs.collection.in(unit).insertAll(old.map(PassageDocs.document(root.id, _)) ++ fresh.map(PassageDocs.document(next.id, _)))
      SpanDocs.collection.in(unit).insertAll((for { passage <- 0 until 3; ordinal <- 0 until 2 } yield SpanDocs.document(root.id, passage, span(passage, ordinal.toLong, 100 * ordinal))) ++
        (1 until 5).map(ordinal => SpanDocs.document(next.id, 2, span(2, ordinal.toLong, 1000 * ordinal))) :+ SpanDocs.document(next.id, 3, span(3, 0L, 7)))
    }
    val first = published(storage, root, 0, Runs.root(root.id))
    // The version's own: the passage 2 and those after it; the passage's last span of the parent, 1, and those after it.
    val second = published(storage, next, 1, Runs.next(first.holds, List(GenerationRows.Kind.Piece -> List(((0, 9L), Points.Open)), GenerationRows.Kind.Passage -> List(((0, 2L), Points.Open)),
      GenerationRows.Kind.Span -> List(((2, 1L), Points.Open))), next.id))
    def summaries(of: StoredGeneration, offset: Int, limit: Int): List[String] = storage.reading(Generations.passages(_, of, offset, limit, None)).map(_.summary).toList
    assertEquals(summaries(second, 0, 100), List("passage 0", "passage 1", "passage 2 continued", "passage 3"))
    assertEquals(summaries(second, 1, 2), List("passage 1", "passage 2 continued"))
    assertEquals(summaries(second, 4, 10), Nil)
    assertEquals(summaries(first, 0, 100), List("passage 0", "passage 1", "passage 2"))
    def found(of: StoredGeneration, id: UUID): Option[(Int, String, Long)] = storage.reading(Generations.passage(_, of, id, None)).map(info => (info.ordinal, info.summary, info.spanCount))
    assertEquals((found(second, ids(2)), found(first, ids(2))), (Some((2, "passage 2 continued", 5L)), Some((2, "passage 2", 2L))))
    assertEquals((found(second, ids(0)), found(second, ids(3)), found(first, ids(3)), found(second, UUID.randomUUID())), (Some((0, "passage 0", 2L)), Some((3, "passage 3", 1L)), None, None))
    def starts(of: StoredGeneration, id: UUID, offset: Int, limit: Int): List[Int] = storage.reading { unit =>
      val info = Generations.passage(unit, of, id, None).getOrElse(fail("the generation holds the passage"))
      Generations.spans(unit, of, info, offset, limit, None).map(_.start).toList
    }
    // The version holds the parent's first span of the passage 2 and its own from the second on.
    assertEquals(starts(second, ids(2), 0, 100), List(0, 1000, 2000, 3000, 4000))
    assertEquals(starts(second, ids(2), 1, 2), List(1000, 2000))
    assertEquals(starts(second, ids(2), 5, 10), Nil)
    assertEquals(starts(first, ids(2), 0, 100), List(0, 100))
    assertEquals((starts(second, ids(1), 0, 100), starts(second, ids(3), 0, 100)), (List(0, 100), List(7)))
    // A passage whose count of spans is beyond the rows that the runs hold.
    val more = storage.reading(Generations.passage(_, second, ids(3), None)).get.copy(spanCount = 2L)
    assertEquals(refused(storage.reading(Generations.spans(_, second, more, 0, 100, None))), ("projection", "publication projection missing"))
    assertEquals(refused(storage.reading(Generations.passages(_, second.copy(passages = 5), 0, 100, None))), ("projection", "publication projection missing"))
    // What a publication reads back of what it staged: the final values of its own passages from an ordinal on.
    assertEquals(storage.reading(Generations.finals(_, next.id, 2, 500)), Vector(ProblemRows.Final("passage 2 continued", List("p", "t2")), ProblemRows.Final("passage 3", List("p", "t3"))))
    assertEquals(storage.reading(Generations.finals(_, next.id, 3, 1)), Vector(ProblemRows.Final("passage 3", List("p", "t3"))))
    assertEquals(storage.reading(unit => (Generations.finals(unit, next.id, 0, 500), Generations.finals(unit, next.id, 4, 500))), (Vector.empty, Vector.empty))
  }}

  test("a publication reads of its parent, through the parent's runs, the chunks of pieces at given ordinals, the pieces of a range with their passages, their sources and their vectors, and the tags of the pieces of a range and of the pieces at given ordinals; a vector is read back as it was written, in single precision") { MongoFixture { fixture =>
    val storage = started(fixture)
    val source = UUID.randomUUID()
    val root = generation(source).copy(pieces = 6)
    val next = generation(source, Some(root.id)).copy(pieces = 8, parent = Some(root.id))
    val (old, fresh) = ((0 until 6).map(ordinal => piece(ordinal, s"root $ordinal", List("r", s"r$ordinal"), passage = ordinal / 3)), (4 until 8).map(ordinal => piece(ordinal, s"next $ordinal", List("n"), passage = 2)))
    write(storage, root.id, old); write(storage, next.id, fresh)
    val first = published(storage, root, 0, Runs.root(root.id))
    val second = published(storage, next, 1, Runs.next(first.holds, List(GenerationRows.Kind.Piece -> List(((0, 4L), Points.Open)), GenerationRows.Kind.Passage -> List(((0, 1L), Points.Open)),
      GenerationRows.Kind.Span -> List(((1, 0L), Points.Open))), next.id))
    val whole = old.take(4) ++ fresh
    // What a version reads of its parent to write again: the piece with its parent's chunk and that chunk's stored
    // vector, in single precision.
    def single(piece: ProblemRows.Piece): ProblemRows.Piece = piece.copy(embedded = ProblemRows.Embedded.Rewritten(piece.chunk.id, piece.vector.map(_.map(_.toFloat.toDouble))))
    assertEquals(storage.reading(Generations.members(_, second, 2L, 6L)), whole.slice(2, 6).map(single).toVector)
    assertEquals(storage.reading(Generations.members(_, second, 6L, 100L)), whole.slice(6, 8).map(single).toVector, "no further than the parent's pieces")
    assertEquals(storage.reading(Generations.members(_, first, 4L, 6L)), old.slice(4, 6).map(single).toVector)
    assertEquals(storage.reading(Generations.members(_, second, 8L, 9L)), Vector.empty)
    assertEquals(storage.reading(Generations.carried(_, second, Vector(5L, 0L, 3L, 5L, 11L))), Map(5L -> whole(5).chunk, 0L -> whole(0).chunk, 3L -> whole(3).chunk))
    assertEquals(storage.reading(Generations.carried(_, second, Vector.empty)), Map.empty)
    assertEquals(storage.reading(Generations.tags(_, second, 3L, 6L)), Map(3L -> List("r", "r3"), 4L -> List("n"), 5L -> List("n")))
    assertEquals(storage.reading(Generations.tags(_, first, 4L, 100L)), Map(4L -> List("r", "r4"), 5L -> List("r", "r5")))
    assertEquals(storage.reading(Generations.tagsAt(_, second, Vector(5L, 0L, 3L, 5L, 11L))), Map(5L -> List("n"), 0L -> List("r", "r0"), 3L -> List("r", "r3")))
    assertEquals(storage.reading(Generations.tagsAt(_, first, Vector(4L, 6L, 100L))), Map(4L -> List("r", "r4")), "no further than the parent's pieces")
    assertEquals(storage.reading(Generations.tagsAt(_, second, Vector.empty)), Map.empty)
    // A piece of the parent that has lost its vector cannot be read as a member.
    storage.writing(_.in(SearchDocs.vectors.name).delete(PieceDocs.key(next.id, 5)))
    assertEquals(refused(storage.reading(Generations.members(_, second, 4L, 6L))), ("projection", "publication projection missing"))
    assertEquals(storage.reading(Generations.members(_, second, 0L, 5L)).size, 5)
  }}

  test("what makes a piece searchable is two documents under the piece's key: its words, each once with its count, under its owner, its source, the generation that wrote it and its ordinal, and its vector as the server's vector expressions read it; a unit counts the three documents of a piece and their index entries") { MongoFixture { fixture =>
    val storage = started(fixture)
    val generation = UUID.randomUUID()
    val written = piece(7, "alpha beta alpha", List("gamma"))
    val of = PieceWrite.of("an/owner", session, generation, written)
    val entry = SearchEntry.of(written.chunk)
    assertEquals(of.words, Doc((List("_id" -> text(s"$generation/0000000007"), "owner" -> text("an/owner"), "source" -> text(session.toString), "gen" -> text(generation.toString), "ord" -> Doc.int(7)) ++ entry.fields)*))
    assertEquals(of.words.get("w"), Doc.texts(entry.words))
    assertEquals(of.vector, Doc("_id" -> text(s"$generation/0000000007"), "owner" -> text("an/owner"), "source" -> text(session.toString), "gen" -> text(generation.toString), "ord" -> Doc.int(7),
      "v" -> Doc.vector(Array(1.0f, 7.5f, 0.1f))))
    assertEquals((of.piece, of.ordinal, of.tags), (PieceDocs.document(generation, written), 7, List("gamma")))
    // The key of each document, and of the words' document one entry of its index for each word that differs.
    assertEquals((PieceWrite.Documents, of.indexEntries, entry.words.size), (3, 3 + entry.words.distinct.size, entry.words.distinct.size))
    storage.writing(PieceWrite.insert(_, List(of, PieceWrite.of("an/owner", session, generation, piece(8, "delta")))))
    assertEquals((rows(fixture, PieceDocs.collection).size, rows(fixture, SearchDocs.words).size, rows(fixture, SearchDocs.vectors).size), (2, 2, 2))
    assertEquals(rows(fixture, SearchDocs.words).head, of.words)
    val vector = storage.reading(_.in(SearchDocs.vectors.name).get(s"$generation/0000000007")).map(document => SearchDocs.vector(Stored(SearchDocs.vectors.name, document)))
    assertEquals(vector, Some(Vector(1.0, 7.5, 0.1f.toDouble)))
  }}

  test("the counts of pieces by a tag are a document each under what they count for and the tag's digest: a change is decided of the unit's state and written as one document a tag, deleted where the count comes to 0, moved where it has a document and inserted where it has none; a piece counts once for a tag") { MongoFixture { fixture =>
    val storage = started(fixture)
    val (generation, lineage) = (UUID.randomUUID(), UUID.randomUUID())
    assertEquals(TagCounts.counted(List(List("a", "b", "a"), List("b"), Nil)), Map("a" -> 1L, "b" -> 2L))
    assertEquals(TagCounts.change(List(List("a", "b"), List("b", "c")), List(List("a"), List("c", "d"))), Map("b" -> 2L, "d" -> -1L))
    def changed(counted: TagCounts.Counted, of: UUID, by: Map[String, Long]): TagCounts.TagWrites = storage.writing { unit => val writes = counted.changing(unit, of, by); writes.write(unit); writes }
    val first = changed(TagCounts.deltas, generation, Map("a/b" -> 2L, "b" -> 1L, "c" -> -3L, "none" -> 0L))
    assertEquals((first.documents, first.indexEntries, first.left), (3L, 3L, Map("a/b" -> 2L, "b" -> 1L, "c" -> -3L)))
    assertEquals(rows(fixture, TagCounts.deltas.collection).toSet, Set("a/b" -> 2L, "b" -> 1L, "c" -> -3L).map((tag, count) =>
      Doc("_id" -> text(s"$generation/${Wire.hash(tag)}"), "tag" -> text(tag), "d" -> Doc.long(count))))
    val second = changed(TagCounts.deltas, generation, Map("a/b" -> -2L, "b" -> 4L, "c" -> 4L, "d" -> 4L))
    assertEquals((second.documents, second.left, second.held), (4L, Map("a/b" -> 0L, "b" -> 5L, "c" -> 1L, "d" -> 4L), Map("a/b" -> 2L, "b" -> 1L, "c" -> -3L)))
    assertEquals(storage.reading(TagCounts.deltas.under(_, generation, 10)).toSet, Set("b" -> 5L, "c" -> 1L, "d" -> 4L))
    assertEquals(storage.reading(TagCounts.deltas.under(_, generation, 2)).size, 2)
    assertEquals(storage.reading(TagCounts.deltas.of(_, generation, List("b", "a/b", "d", "b"))), Map("b" -> 5L, "d" -> 4L))
    assertEquals(storage.reading(unit => (TagCounts.deltas.under(unit, lineage, 10), TagCounts.counts.under(unit, generation, 10))), (Vector.empty, Vector.empty), "another generation's, and the lineages' counts")
    // A lineage's counts are the other collection, with the count in a field of its own.
    changed(TagCounts.counts, lineage, Map("b" -> 5L))
    assertEquals(rows(fixture, TagCounts.counts.collection), Vector(Doc("_id" -> text(s"$lineage/${Wire.hash("b")}"), "tag" -> text("b"), "n" -> Doc.long(5L))))
    // A change that writes nothing sends no statement.
    val head = storage.reading(_.head)
    assertEquals((changed(TagCounts.deltas, generation, Map("b" -> 0L)).documents, storage.reading(_.head)), (0L, head))
    put(storage, TagCounts.counts.collection, Doc("_id" -> text(s"$lineage/${Wire.hash("b")}"), "tag" -> text("b"), "n" -> Doc.int(5)))
    storedRow(storage.reading(TagCounts.counts.of(_, lineage, List("b"))))
  }}

  test("a scope document holds what a source has published as a search reads it: the generation with its lineage and its version, the published revision's filter values and what its description costs, the runs of pieces, no run empty, and the tags, each once, with their folds; its one writer puts it whole, and the marks of a generation are written on both documents together") { MongoFixture { fixture =>
    val storage = started(fixture)
    val (source, origin) = (UUID.randomUUID(), UUID.randomUUID())
    val published = this.published(storage, generation(source).copy(pieces = 14, revision = 2), 1, Held(Vector(Run(origin, (0, 0L), (0, 8L)), Run(UUID.randomUUID(), (0, 8L), Points.Open)), Vector.empty, Vector.empty))
    val (generated, metadata) = Published.tagged(List("Zeta", "alpha", "Zeta", "İstanbul"), List("alpha", "Meta", "Meta", "beta"))
    assertEquals((generated, metadata), (Vector("Zeta", "alpha", "İstanbul"), Vector("Meta", "beta")))
    val scope = PublishedScope(source, "a", published.id, published.lineage, "profile", 2, 1, current = true, retired = false, 321L, Some(1767225600000000L), Some("project"), None,
      Published.runs(published.holds.piece, 14), generated, metadata)
    storage.writing(Published.put(_, scope))
    assertEquals(rows(fixture, Published.collection), Vector(Doc("_id" -> text(source.toString), "owner" -> text("a"), "generation" -> text(published.id.toString), "lineage" -> text(published.lineage.toString),
      "profile" -> text("profile"), "revision" -> Doc.int(2), "version" -> Doc.int(1), "current" -> Doc.flag(true), "retired" -> Doc.flag(false), "described" -> Doc.long(321L),
      "start" -> Doc.long(1767225600000000L), "project" -> text("project"), "branch" -> nothing,
      "runs" -> Doc.array(List(Doc("g" -> text(origin.toString), "lo" -> Doc.int(0), "hi" -> Doc.int(8)), Doc("g" -> text(published.holds.piece(1).origin.toString), "lo" -> Doc.int(8), "hi" -> Doc.int(14)))),
      "generated" -> Doc.texts(List("Zeta", "alpha", "İstanbul")), "metadata" -> Doc.texts(List("Meta", "beta")), "folds" -> Doc.texts(List("zeta", "alpha", "i\u0307stanbul", "meta", "beta")))))
    assertEquals(storage.reading(unit => (Published.get(unit, source), Published.get(unit, UUID.randomUUID()))), (Some(scope), None))
    // What the search index reads of it, by its own reader.
    assertEquals(SearchPublication.of(Stored(Published.collection.name, rows(fixture, Published.collection).head)), SearchPublication(source, published.id, 2, current = true, retired = false, 321L))
    assertEquals(Published.tagBytes(scope), ContentRows.size(Doc("generated" -> Doc.texts(generated), "metadata" -> Doc.texts(metadata), "folds" -> Doc.texts((generated ++ metadata).map(TextFold.fold)))))
    // A second put replaces the document whole.
    val later = scope.copy(revision = 3, start = None, project = None, branch = Some("main"), runs = Vector.empty, generated = Vector.empty, metadata = Vector("only"))
    storage.writing(Published.put(_, later))
    assertEquals((rows(fixture, Published.collection).size, storage.reading(Published.get(_, source))), (1, Some(later)))
    intercept[IllegalArgumentException](Published.document(scope.copy(runs = Vector(PieceRun(origin, 4, 4)))))
    intercept[IllegalArgumentException](Published.document(scope.copy(metadata = Vector("alpha"))))
    // The marks follow the generation's own document where it is what its source has published, and nowhere else.
    storage.writing(Published.relabel(_, published.copy(format = "LegacyAnnotations", retired = true)))
    assertEquals(storage.reading(unit => (Generations.get(unit, published.id).map(found => (found.format, found.retired)), Published.get(unit, source).map(found => (found.current, found.retired)))),
      (Some(("LegacyAnnotations", true)), Some((false, true))))
    val replaced = this.published(storage, generation(source), 0, Runs.root(UUID.randomUUID()))
    storage.writing(Published.relabel(_, replaced.copy(retired = true)))
    assertEquals(storage.reading(unit => (Generations.get(unit, replaced.id).map(_.retired), Published.get(unit, source).map(found => (found.current, found.retired)))), (Some(true), Some((false, true))))
    storage.writing(Published.relabel(_, published))
    assertEquals(storage.reading(Published.get(_, source)), Some(later))
    val written = rows(fixture, Published.collection).head
    def broken(change: BsonDocument => Unit): Unit = { val changed = written.clone(); change(changed); put(storage, Published.collection, changed); storedRow(storage.reading(Published.get(_, source))) }
    List("owner", "generation", "lineage", "profile", "revision", "version", "current", "retired", "described", "start", "project", "branch", "runs", "generated", "metadata", "folds").foreach(field =>
      broken { changed => changed.remove(field); () })
    broken { changed => changed.put("folds", Doc.texts(List("another"))); () }
    broken { changed => changed.put("runs", Doc.array(List(Doc("g" -> text(origin.toString), "lo" -> Doc.long(0L), "hi" -> Doc.long(8L))))); () }
  }}

  test("the scope document of a switch is made of the claim's snapshot and of the generation: the start as the search's rule places it, the project and the branch, what the description costs, the pieces that the generation has, and the tags of its pieces beside those of the revision's metadata that are not among them") {
    val base = Fixtures.snapshot()
    val snapshot = base.copy(metadata = base.metadata.copy(startedAt = Some("2026-01-01T00:00:00Z"), project = Some("a project"), gitBranch = Some("a branch"), tags = List("meta", "shared", "meta")))
    val source = UUID.randomUUID()
    val messages = ClaimedMessages.decoded(snapshot.messages)
    val claim = Claim(UUID.randomUUID(), source, 4, 1L, "profile", snapshot, "an owner", 0L, UUID.randomUUID(), RevisionBinding.captured(UUID.randomUUID(), source, 4, snapshot, messages), messages)
    val staged = generation(source).copy(revision = 4, pieces = 5)
    val scope = Published.of(claim, staged, 0, Runs.root(staged.id), List("shared", "own", "own"))
    assertEquals(scope, PublishedScope(source, "an owner", staged.id, staged.lineage, "profile", 4, 0, current = true, retired = false, Revisions.described(snapshot), Some(1767225600000000L), Some("a project"),
      Some("a branch"), Vector(PieceRun(staged.id, 0, 5)), Vector("own", "shared"), Vector("meta")))
    val bare = Published.of(claim.copy(snapshot = base.copy(metadata = base.metadata.copy(startedAt = None, project = None, gitBranch = None, tags = Nil))), staged.copy(pieces = 0), 0, Runs.root(staged.id), Nil)
    assertEquals((bare.start, bare.project, bare.branch, bare.runs, bare.generated, bare.metadata), (None, None, None, Vector.empty, Vector.empty, Vector.empty))
  }
}
