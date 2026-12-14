package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.{Chunk, SearchFilter}
import chronicle.storage.transfer.Manifest.PieceId
import java.lang.management.ManagementFactory
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.mongodb.{Doc, MongoEndpoint, Query, ServerSuite, Stored, WriteUnit}
import ponygirls.retrieval.*
import scala.util.Using

private[mongodb] object MongoHeldFixture extends munit.Assertions {
  import PiecesPreparationContract.{Owner, claim, request, rows}
  import HeldPiecesProof.Outcome

  val config = PiecesCarryFixture.config.copy(indexingPolicy = ponygirls.auth.IndexingPolicy(true, true, true))
  val newer = EmbeddingSpaceCases.space(config, "held-next", 4)
  val vector = List(0.123456789, -0.0, -0.625)
  val width = 8
  private val olderCatalog = IndexProfileCatalog.current(config)
  val catalog = IndexProfileCatalog.current(newer)

  final class AfterCommit extends UnitSeam {
    var after = Option.empty[() => Unit]
    var abort = false
    def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = unit => {
      val answer = work(unit)
      if (abort && unit.wrote && name == MongoHeldRestorePreparation.Prepare) {
        abort = false
        throw StorageFailure(StorageFailureClass.Unavailable, None, new IllegalStateException("restore append aborted"))
      }
      answer
    }
    def part(part: StagedPart): Unit = ()
    def left(name: String): Unit = if (name == MongoHeldRestorePreparation.Prepare) {
      val due = after
      after = None
      due.foreach { run => run(); throw StorageFailure(StorageFailureClass.OutcomeUnknown, None, new IllegalStateException("lost prepare reply")) }
    }
  }
  final class Case(endpoint: MongoEndpoint, val old: MongoPiecesFixture.Case, val startup: MongoSearchStartup, val resolved: MongoSearchStartup.Resolved,
      val seam: AfterCommit, val id: UUID, val key: UUID) {
    def storage: MongoStorage = startup.storage
    def location: MongoEndpoint = endpoint
    def proof: HeldPiecesProof = new MongoHeldPiecesProof(storage, catalog, resolved).producer
    def preparation: MongoHeldRestorePreparation = new MongoHeldRestorePreparation(storage, catalog, resolved)
    def reopen[A](work: MongoHeldRestorePreparation => A): A =
      Using.resource(MongoSearchStartup.open(endpoint, newer, ServerSuite.Limits)) { cold =>
        val saved = cold.saved()
        val resolution = saved.resolve(EmbeddingResolution.declared(newer, saved.adoption))
        val _ = cold.reopen(resolution)
        work(new MongoHeldRestorePreparation(cold.storage, catalog, resolution))
      }
    def scope: PublishedScope = storage.reading(Published.get(_, id).get)
    def preference(choice: IndexingChoice): Unit = {
      val _ = storage.accounts.write(_.accounts.indexing(IndexingService.Chronicle, newer.indexingPolicy).setChoice(Owner, choice))
    }
    def index[A](work: RetrievalReads => A): A = storage.searchUnits.get.readForFill((_, _, pieces, _) => work(pieces))
    def journal(): Option[HeldPiecesWork.Row] = storage.reading(unit => new MongoHeldPiecesJournal.Rows(unit, id).get())
    def edit(collection: Collection, key: String)(change: BsonDocument => Unit): BsonDocument = storage.writing { unit =>
      val rows = collection.in(unit)
      val before = rows.get(key).get
      val copy = before.clone()
      change(copy)
      rows.put(copy)
      before
    }
    def put(collection: Collection, document: BsonDocument): Unit = storage.writing(unit => collection.in(unit).put(document))
    def corpus = SearchStatements.Corpus(Vector(Owner), SearchFilter(None, None, None, None, Nil), Some(Vector(id)))
  }
  def timed[A](name: String, inherited: Boolean = false, size: Int = 1, omission: Boolean = false, threeVersions: Boolean = false)(work: Case => A): A = {
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val start = System.nanoTime()
    try MongoFixture { db =>
      val old = new MongoPiecesFixture.Case(db, config, olderCatalog)
      val (id, generation) = if (inherited) {
        val line = new PiecesCarryFixture.Line(old, config, vector, Vector(12, 15, 18), faithful = true)
        val root = line.next(1)
        assert(old.withoutPreparation(old.archive.publishProblems(root, line.root(root, 12, Vector(0, 10)))))
        val rewrites = 10
        val rootKey = PieceDocs.key(line.key.candidate, rewrites)
        val obsolete = Option.when(threeVersions)(old.archive.reading { unit =>
          Vector(PieceDocs.collection, SearchDocs.words, SearchDocs.vectors).map(c => c -> c.in(unit).get(rootKey).get)
        })
        val child = line.next(2)
        assert(old.withoutPreparation(old.archive.publishProblems(child, line.child(child, 15, Vector(0, 13), Vector.empty))))
        obsolete.foreach { rows =>
          val replaced = PieceDocs.key(line.key.candidate, 13)
          val childRows = old.archive.reading { unit =>
            Vector(PieceDocs.collection, SearchDocs.words, SearchDocs.vectors).map(c => c -> c.in(unit).get(replaced).get)
          }
          val third = line.next(3)
          assert(old.withoutPreparation(old.archive.publishProblems(third, line.child(third, 18, Vector(0, 16), Vector.empty))))
          old.archive.writing(unit => rows.foreach((coll, row) => coll.in(unit).put(row)))
          old.archive.writing(unit => childRows.foreach((coll, row) => coll.in(unit).put(row)))
        }
        (line.session, line.key.candidate)
      } else {
        val id = old.archive.ingest(Owner, request(size, None, 0)).sessionId
        val c = claim(old, config)
        if (omission) assert(old.limitCount(1)(old.archive.publishProblems(c, rows(c, 1, vector))))
        else assert(old.withoutPreparation(old.archive.publishProblems(c, rows(c, 1, vector))))
        (id, old.archive.session(Owner, id).view.generationId.get)
      }
      val seam = new AfterCommit
      Using.resource(MongoSearchStartup.open(db.db.endpoint, newer, ServerSuite.Limits, Limits.production, seam)) { startup =>
        def resolved() = { val saved = startup.saved(); saved.resolve(EmbeddingResolution.declared(newer, saved.adoption)) }
        val _ = startup.start(resolved(), _ => ())
        startup.storage.direct { direct =>
          for (c <- Vector(MongoHeldPiecesJournal.collection, MongoHeldRestoreJournal.collection)) direct.ensure(c.name, c.indexes)
        }
        work(new Case(db.db.endpoint, old, startup, resolved(), seam, id, generation))
      }
    } finally println(f"MongoDB held $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }
  def finish(c: Case, start: Outcome, rows: Int = width): Outcome = {
    var next = start
    var steps = 0
    while (next.isInstanceOf[Outcome.More] && steps < 128) {
      val Outcome.More(at) = next: @unchecked
      next = c.proof.advance(at, rows)
      steps += 1
    }
    next
  }
  def more(out: Outcome): HeldPiecesJournal.Cursor = out match {
    case Outcome.More(at) => at
    case other => fail(s"expected proof checkpoint, got $other")
  }
  def seal(out: Outcome): HeldPiecesProof.Seal = out match {
    case Outcome.Proven(value) => value
    case other => fail(s"expected a held seal, got $other")
  }
}

final class MongoHeldPiecesProofTest extends munit.FunSuite {
  import MongoHeldFixture.*
  import HeldPiecesProof.{Outcome, Reason}
  import PiecesPreparationContract.Owner

  test("an inherited lexical row joins by its fields under a foreign physical key") { timed("lexical containment", inherited = true) { c =>
    val inherited = c.scope.runs.find(_.origin != c.key).get
    val stray = UUID.randomUUID()
    val term = "wolframite"
    val word = SearchDocs.word(Owner, c.id, inherited.origin, inherited.lo, SearchEntry(stray, Vector(term -> 1)))
    val wrong = PieceDocs.key(UUID.randomUUID(), inherited.lo)
    word.put("_id", Doc.text(wrong))
    def visible = c.storage.reading(unit => SearchPages.lexical(unit, c.corpus, term, 0, 20, None).hits.map(_.key))
    assertEquals(visible, Vector.empty)
    val old = c.old.read { reader => reader.facts(reader.plan(PublicationPieces.Target.Published(c.id, c.key))) }
    c.put(SearchDocs.words, word)
    assertEquals(visible, Vector(wrong))
    assertEquals(c.old.read(reader => reader.facts(reader.plan(PublicationPieces.Target.Published(c.id, c.key)))), old)
    assertEquals(finish(c, c.proof.open(c.id)), Outcome.Omitted(c.id, c.key, Reason.Posting))
  }}

  test("a vector joined by the physical range cannot claim foreign attribution or a non-slot key") { timed("vector containment", inherited = true) { c =>
    val run = c.scope.runs.find(_.origin != c.key).get
    val key = PieceDocs.key(run.origin, run.lo) + "extra"
    val vector = SearchDocs.vector(Owner, UUID.randomUUID(), UUID.randomUUID(), 0, MongoHeldFixture.vector)
    vector.put("_id", Doc.text(key))
    def reachable = c.storage.reading(unit => SearchStatements.window(c.corpus, MongoHeldFixture.vector.map(_.toFloat).toArray, 20)
      .in(unit, None).map(_._1.key).contains(key))
    assert(!reachable)
    c.put(SearchDocs.vectors, vector)
    assert(reachable)
    assertEquals(finish(c, c.proof.open(c.id)), Outcome.Omitted(c.id, c.key, Reason.Posting))
  }}

  test("inherited slots retain Float32 bits and sparse ties; parent and revision binding cannot resume or borrow") {
    timed("original authority", inherited = true) { c =>
      val run = c.scope.runs.find(_.origin != c.key).get
      val physical = PieceDocs.key(run.origin, run.lo)
      val (chunk, stored) = c.storage.reading { view =>
        val body = PieceDocs.chunk(Stored(PieceDocs.collection.name, PieceDocs.collection.in(view).get(physical).get))
        val bits = Stored(SearchDocs.vectors.name, SearchDocs.vectors.in(view).get(physical).get).vector(SearchDocs.Embedding)
        body -> bits
      }
      val tie = Some(71)
      c.put(SearchDocs.words, SearchDocs.legacyWord(Owner, c.id, chronicle.storage.transfer.Manifest.PieceId(run.origin, run.lo, chunk.id),
        SearchEntry.of(chunk), tie, true))
      c.put(SearchDocs.vectors, SearchDocs.legacyVector(Owner, c.id, chronicle.storage.transfer.Manifest.PieceId(run.origin, run.lo, chunk.id), stored, tie))
      val intervals = more(c.proof.advance(more(c.proof.open(c.id)), width))
      val at = more(c.proof.advance(intervals, width))
      assert(c.journal().exists(_.content.next > 0))
      val parent = c.edit(GenerationDocs.collection, c.key.toString)(_.put("parent", Doc.text(UUID.randomUUID().toString)))
      assertEquals(c.proof.advance(at, width), Outcome.Stale)
      c.put(GenerationDocs.collection, parent)
      val proved = seal(finish(c, Outcome.More(at)))
      val inherited = c.proof.withSeal(proved)(_.pieces(run.lo, 1).head)
      assertEquals(inherited.chunk.id, chunk.id.toString)
      assertEquals(inherited.ordinal, HeldOrdinal.Legacy(tie))
      assertEquals(inherited.components.get.map(x => java.lang.Float.floatToRawIntBits(x.toFloat)), stored.toList.map(java.lang.Float.floatToRawIntBits))
      val scope = c.scope
      val _ = c.edit(Revisions.collection, Revisions.key(c.id, scope.revision))(_.put("binding", Doc.text(UUID.randomUUID().toString)))
      assertEquals(intercept[DomainError](c.proof.withSeal(proved)(_ => ())).code, "stale-publication")
      val replacement = more(c.proof.open(c.id))
      assertNotEquals(replacement.attempt, at.attempt)
      val target = c.id.toString
      val life = c.index(_.incarnation(target))
      c.old.heldIndex { index =>
        if (life.live) index.purgeManifest(target, life)
        else { val _ = index.createIncarnation(target, life)(true) }
      }
      assertEquals(c.proof.advance(replacement, width), Outcome.Stale)
    }
  }

  test("a grandchild cannot resurrect a physical slot replaced by its immediate parent") {
    timed("resurrected range", inherited = true, threeVersions = true) { c =>
      val current = c.scope
      val Vector(root, parent, latest) = current.runs: @unchecked
      val cut = parent.lo
      val obsolete = PieceDocs.key(root.origin, cut)
      val replaced = PieceDocs.key(parent.origin, cut)
      def semantic = c.storage.reading(unit => SearchStatements.window(c.corpus, vector.map(_.toFloat).toArray, latest.hi)
        .in(unit, None).map(_._1.key))
      val before = semantic
      assert(before.contains(replaced) && !before.contains(obsolete))
      val _ = seal(finish(c, c.proof.open(c.id)))
      c.storage.writing { unit =>
        val rows = GenerationDocs.collection.in(unit)
        val doc = rows.get(c.key.toString).get
        val pieces = doc.getDocument(GenerationDocs.HeldField).getArray(GenerationRows.Kind.Piece.sql)
        val left = pieces.get(0).asDocument
        val right = pieces.get(1).asDocument
        val next = cut + 1
        left.put("hi", Doc.long(next.toLong)); right.put("lo", Doc.long(next.toLong))
        left.put("since", Doc.int(current.version)); right.put("since", Doc.int(current.version))
        rows.put(doc)
        Published.put(unit, current.copy(runs = Vector(root.copy(hi = next), parent.copy(lo = next), latest)))
      }
      assertEquals(semantic.toSet, before.toSet - replaced + obsolete)
      assertEquals(finish(c, c.proof.open(c.id)), Outcome.Omitted(c.id, c.key, Reason.Lineage))
    }
  }

  test("a publication cannot hide its own physical row by shrinking its declared own range") {
    timed("shrunk own range", inherited = true, threeVersions = true) { c =>
      val current = c.scope
      val Vector(root, parent, latest) = current.runs: @unchecked
      val slot = latest.lo
      val donor = PieceDocs.key(parent.origin, slot)
      val own = PieceDocs.key(latest.origin, slot)
      def chunk(key: String) = c.storage.reading { unit =>
        PieceDocs.chunk(Stored(PieceDocs.collection.name, PieceDocs.collection.in(unit).get(key).get)).id.toString
      }
      val donorChunk = chunk(donor)
      val ownChunk = chunk(own)
      assertNotEquals(donorChunk, ownChunk)
      def semantic = c.storage.reading(unit => SearchStatements.window(c.corpus, vector.map(_.toFloat).toArray, latest.hi)
        .in(unit, None).map(_._1.key).toSet)
      val before = semantic
      assert(before.contains(own) && !before.contains(donor))
      val original = seal(finish(c, c.proof.open(c.id)))
      assertEquals(c.proof.withSeal(original)(_.pieces(slot, 1).head.chunk.id), ownChunk)
      c.storage.writing { unit =>
        val rows = GenerationDocs.collection.in(unit)
        val doc = rows.get(c.key.toString).get
        val pieces = doc.getDocument(GenerationDocs.HeldField).getArray(GenerationRows.Kind.Piece.sql)
        val left = pieces.get(pieces.size() - 2).asDocument
        val right = pieces.get(pieces.size() - 1).asDocument
        val next = slot + 1
        left.put("hi", Doc.long(next.toLong)); right.put("lo", Doc.long(next.toLong))
        left.put("since", Doc.int(current.version)); right.put("since", Doc.int(current.version))
        rows.put(doc)
        Published.put(unit, current.copy(runs = Vector(root, parent.copy(hi = next), latest.copy(lo = next))))
      }
      assertEquals(chunk(own), ownChunk)
      assertEquals(semantic, before - own + donor)
      val outcome = finish(c, c.proof.open(c.id))
      outcome match {
        case Outcome.Proven(reopened) =>
          val admitted = c.proof.withSeal(reopened)(_.pieces(slot, 1).head.chunk.id)
          assertEquals(admitted, donorChunk)
          fail(s"proof sealed the replaced child chunk $admitted instead of refusing the hidden own chunk $ownChunk")
        case other => assertEquals(other, Outcome.Omitted(c.id, c.key, Reason.Coverage))
      }
      assertEquals(intercept[DomainError](c.proof.withSeal(original)(_ => ())).code, "stale-publication")
      assertEquals(c.index(_.manifestHead(c.id.toString)), None)
      assertEquals(c.storage.reading(unit => MongoHeldRestoreJournal.collection.in(unit).first(Query.all)), None)
    }
  }

  test("equal numeric ties cannot reverse the physical winner in the restore representation") {
    timed("semantic tie reversal", inherited = true) { c =>
      val run = c.scope.runs.head
      val keys = Vector(0, 1).map(slot => PieceDocs.key(run.origin, slot))
      keys.zipWithIndex.foreach { (key, slot) =>
        val id = new UUID(0L, slot.toLong + 1L)
        val body = c.edit(PieceDocs.collection, key) { row =>
          val chunk = PieceDocs.chunk(Stored(PieceDocs.collection.name, row)).copy(id = id)
          row.put(PublicationRows.Value, Doc.text(Wire.encode(Chunk.codecJson, chunk).noSpaces))
        }
        val chunk = PieceDocs.chunk(Stored(PieceDocs.collection.name, body)).copy(id = id)
        val entry = SearchEntry.of(chunk)
        val physical = PieceId(run.origin, slot, id)
        if (slot == 0) c.put(SearchDocs.words, SearchDocs.word(Owner, c.id, run.origin, slot, entry))
        else {
          c.put(SearchDocs.words, SearchDocs.legacyWord(Owner, c.id, physical, entry, Some(0), true))
          c.put(SearchDocs.vectors, SearchDocs.legacyVector(Owner, c.id, physical, vector.map(_.toFloat).toArray, Some(0)))
        }
      }
      val window = c.storage.reading(unit => SearchStatements.window(c.corpus, vector.map(_.toFloat).toArray, 2).in(unit, None))
      assertEquals(window.map(_._1.key), keys.reverse)
      assertEquals(window.map(_._2).distinct.size, 1)
      assertEquals(finish(c, c.proof.open(c.id)), Outcome.Omitted(c.id, c.key, Reason.Posting))
    }
  }

  test("retiring the exact pointed generation is an omission of its form, not a broken lineage") { timed("retired generation") { c =>
    val _ = c.edit(GenerationDocs.collection, c.key.toString)(_.put("retired", Doc.flag(true)))
    assert(c.storage.reading(unit => Generations.get(unit, c.key).exists(_.retired)))
    assertEquals(finish(c, c.proof.open(c.id)), Outcome.Omitted(c.id, c.key, Reason.Form))
    assertEquals(c.index(_.manifestHead(c.id.toString)), None)
  }}

  test("a complete bounded census seals; the next unrelated lexical row refuses whole") {
    val size = MongoHeldPiecesInventory.PostingRows
    timed("census bound", size = size) { c =>
      val bytes = c.storage.reading(unit => Vector(SearchDocs.words, SearchDocs.vectors, PieceDocs.collection).map { collection =>
        collection.in(unit).all(Query.all.limited(size + 1)).map(MongoTransferAuthority.size).sum
      })
      val start = System.nanoTime()
      val proved = seal(finish(c, c.proof.open(c.id), 128))
      assertEquals(proved.binding.count, size)
      println(f"MongoDB held envelope: $size each words/vectors/pieces, BSON ${bytes.mkString("/")} bytes in ${(System.nanoTime() - start) / 1e9}%.3f s")
      val another = SearchDocs.word(Owner, UUID.randomUUID(), UUID.randomUUID(), 0, SearchEntry(UUID.randomUUID(), Vector("unrelated" -> 1)))
      c.put(SearchDocs.words, another)
      assertEquals(intercept[DomainError](c.proof.withSeal(proved)(_ => ())).code, "stale-publication")
      assertEquals(c.proof.open(c.id), Outcome.Omitted(c.id, c.key, Reason.Count))
      assert(c.journal().exists(r => !r.done && r.content == StageProgress.Empty))
      assertEquals(c.index(_.manifestHead(c.id.toString)), None)
    }
  }
}
