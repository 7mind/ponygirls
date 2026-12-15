package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.ManifestArchiveInterfaces.{Facts, PieceRead}
import chronicle.ProblemPassages.{Decision, Part, Point}
import chronicle.PublicationFixtures.message
import chronicle.api.*
import java.util.UUID
import ponygirls.retrieval.ValueCorpus
import ClickHouseRestoredRoutesFixture.install

/** A ClickHouse store whose publication writer carried a window: the child's batch of its own pieces spans the slots it inherited
  * (`ChroniclePublication.pieces` writes `(0, last + 1)` to `(0, fresh.max + 1)`, with `last` before the first piece at a child's
  * first part), so it holds fewer rows than its range counts. The shared search and the Archive's hydration read the child's own
  * slots; a batch that does not agree with its pieces is still `projection`. */
final class ClickHouseCarriedWindowSearchTest extends munit.FunSuite {
  override val munitTimeout = ClickHouseAdapter.LegBound
  private val east = ProblemPublicationFixtures.vector
  private val owner = "a"
  private val noFilter = SearchFilter(None, None, None, None, Nil)

  /** The hand-over's own history (unit ih1, ruling K) on a native store started as the dark launcher starts it: the first window is
    * full by its JSON size, a second revision appends a passage, and the worker publishes it as a child that carries the first window. */
  test("the native store's shared search finds the session by a word of the carried window and by a word of the appended passage") {
    val config = ClickHouseFixture.config
    val reader = config.users.head.id
    ClickHouseSelectedFixture.withRunning(config) { running => IO.blocking {
      val archive = running.root.archive
      def publish(): Unit = {
        val worker = ModelFixtures.worker(archive, new Notes, Model, config, logstage.IzLogger())
        while (worker.once.unsafeRunSync()) ()
      }
      val first = List(message("n0-tie", 0, "shared finding zero"), message("c1", 1, "\u0001" * (11 * ProblemPassages.maximumFragmentBytes)))
      val firstRequest = PublicationFixtures.request(first)
      val id = archive.ingest(reader, firstRequest).sessionId
      publish()
      archive.ingest(reader, PublicationFixtures.request(first :+ message("n2-zebra", 2, "zebra appended"), Some(firstRequest.source), 1))
      publish()
      def found(word: String): Set[UUID] = running.root.search.search(reader, SearchQuery(word, SearchMode.Lexical, noFilter, 10, 0),
        SessionScope.none, None, ReadBudget.unrestricted).hits.map(_.session.id).toSet
      assertEquals(Vector("finding", "zebra").map(found), Vector(Set(id), Set(id)))
    }}
  }

  private final class Notes extends ScriptedAnnotator {
    def annotate(owner: String, window: ProblemPassages.Window, previous: Option[ProblemPassages.Carry]): IO[Decision] = IO {
      var open = previous.nonEmpty
      val decision = Decision(window.fragments.zipWithIndex.map { (fragment, i) =>
        val (start, end) = (Point(i, 0), Point(i + 1, 0))
        val label = fragment.messageId.dropWhile(_ != '-').drop(1)
        fragment.messageId.head match {
          case 'c' => Part.context(start, end)
          case kind =>
            val continued = open && (kind != 'n' || fragment.byteStart > 0)
            open = true
            Part(start, end, continued, label, List(label))
        }
      })
      ProblemPassages.validate(window, previous.nonEmpty, decision)
      decision
    }
  }
  private object Model extends Embedder {
    def documents(owner: String, text: List[String]): IO[List[List[Double]]] = IO.pure(text.map(_ => east))
    def query(owner: String, text: String): IO[List[Double]] = IO.pure(east)
  }

  /** A session of two windows, then a revision that appends two passages: its child carries the first window, so slot 0 is the
    * parent's and slots 1 (second window) and 2 (appended) are the child's own. */
  private final class Carried(s: ContractStore) {
    val window = ProblemPassages.maximumWindowFragments
    private val worker = ModelFixtures.worker(s.archive, new Notes, Model, s.config, logstage.IzLogger())
    def publish(): Unit = while (worker.once.unsafeRunSync()) ()
    private def filler(from: Int, until: Int) = (from until until).map(i => message(s"c$i", i, s"context $i")).toList
    private def passage(position: Int, word: String) = message(s"n$position-$word", position, s"$word passage")
    private val first = message("n0-quokka", 0, "quokka passage") :: filler(1, window)
    private val revision1 = first :+ passage(window, "narwhal")
    private val request = PublicationFixtures.request(revision1)
    val session: UUID = s.archive.ingest(owner, request).sessionId
    publish()
    val parent: ContentView = s.archive.session(owner, session).view
    s.archive.ingest(owner, PublicationFixtures.request(revision1 ++ filler(window + 1, 2 * window + 1) :+ passage(2 * window + 1, "ibis"), Some(request.source), 1))
    publish()
    val child: ContentView = s.archive.session(owner, session).view
    def found(word: String): List[UUID] = s.search.search(owner, SearchQuery(word, SearchMode.Lexical, noFilter, 10, 0), None).hits.map(_.session.id)
  }

  /** The piece batches of a generation of the session, read back from the store's own rows, by origin. */
  private def batches(store: ContractStore, session: UUID, generation: UUID): Vector[StoredBatch] =
    ClickHouseManifestSearchFixture.units(store).readSnapshot { (read, _, _, _) =>
      val g = GenRow.value(read.get(ChronicleKinds.Gen.name, GenRow.key(session, generation)).get)
      read.range(ChronicleKinds.Batch.page(g.lineage, GenerationRows.Kind.Piece.sql, g.id)(None, 10)).map(BatchRow.value) ++
        g.parent.toVector.flatMap(_ => read.range(ChronicleKinds.Batch.page(g.lineage, GenerationRows.Kind.Piece.sql, g.lineage)(None, 10)).map(BatchRow.value))
    }
  /** Puts the batch's row as the store keeps it and reads it back independently of the search. */
  private def plant(store: ContractStore, session: UUID, generation: UUID, batch: StoredBatch): Unit = {
    ClickHouseManifestSearchFixture.units(store).writeJoined { (archive, _, _, _) => archive.put(BatchRow.row(batch)) }
    assert(batches(store, session, generation).contains(batch), "the planted batch is read back")
  }
  private def refused(work: => Any): String = try { work; "answered" } catch { case e: DomainError => e.code }

  test("the shared search and the Archive's hydration bind the child's own slots, whose batch spans the inherited one") {
    ClickHouseManifestSearchFixture.store(Fixtures.config()) { s =>
      val c = new Carried(s)
      assertNotEquals(c.child, c.parent)
      val own = batches(s, c.session, c.child.generationId.get).find(_.origin == c.child.generationId.get).get
      assert(own.rows < own.hi._2 - own.lo._2, s"the child's batch spans the inherited slot: $own")
      // Two own slots of the child in one request: the second own slot lies after the inherited one in the batch's range.
      ClickHouseManifestSearchFixture.units(s).readSnapshot { (view, _, pieces, heads) =>
        val hydration = new ManifestArchiveClickHouseHydration(view, owner, s.config.indexingPolicy, pieces, heads, () => None, ReadBudget.unrestricted, _ => ())
        val head = pieces.manifestHead(c.session.toString).get
        val manifest = pieces.manifestPieces(c.session.toString, head.pin, 0, 3)
        val bound = hydration.proving(Facts(Vector.empty, Vector.empty)) {
          val asked = List(1, 2).map(slot => hydration.address(ValueCorpus.Publications, c.session, head.pin.version, Some(head.pin.id), slot, manifest(slot).chunkId))
          asked.map(hydration.bind)
        }
        assertEquals(bound.map(_.view), List.fill(2)(c.child))
        val texts = bound.map(ref => hydration.piece(ref) match { case PieceRead.Available(chunk) => chunk.text; case other => fail(s"not read: $other") })
        assertEquals(texts, List("narwhal passage", "ibis passage"))
      }
    }
  }

  test("a child batch whose stored count is no count of its range, and a hit whose slot is outside its batch, are still projection") {
    ClickHouseManifestSearchFixture.store(Fixtures.config()) { s =>
      val c = new Carried(s)
      val generation = c.child.generationId.get
      val own = batches(s, c.session, generation).find(_.origin == generation).get
      val root = batches(s, c.session, generation).find(_.origin != generation).get
      assertEquals(refused(c.found("ibis")), "answered")
      // The stored count is more than the range holds, and none.
      for (rows <- List(own.hi._2 - own.lo._2 + 1, 0L)) {
        plant(s, c.session, generation, own.copy(rows = rows))
        assertEquals(refused(c.found("ibis")), "projection", s"rows $rows")
      }
      plant(s, c.session, generation, own)
      assertEquals(refused(c.found("ibis")), "answered")
      // The range ends before the slot of the hit.
      plant(s, c.session, generation, own.copy(hi = (0, own.hi._2 - 1), rows = own.rows - 1))
      assertEquals(refused(c.found("ibis")), "projection")
      plant(s, c.session, generation, own)
      // A root batch keeps to its range exactly.
      plant(s, c.session, generation, root.copy(rows = root.rows - 1))
      assertEquals(refused(c.found("quokka")), "projection")
      plant(s, c.session, generation, root)
      assertEquals(List("quokka", "narwhal", "ibis").map(c.found), List.fill(3)(List(c.session)))
    }
  }

  /** The same child, published natively with 253 own slots after 10 inherited ones and then installed in a pieces index by the held
    * restore: the Archive's request binds its locators through `slotsAcross`, the shared search through `address`. */
  test("a restored carried child's own slot is read by the shared search and by the Archive's request") {
    ClickHouseFixture { f =>
      val w = ClickHouseHeldInstallFixture.world(f)
      val shape = w.carried()
      val t = install(f, w, shape.child)
      t.indexing(true)
      val d = t.active
      val phrase = "\"dense finding 200\""
      val found = d.search.search(ClickHousePiecesFillFixtures.Owner, SearchQuery(phrase, SearchMode.Lexical, noFilter, 10, 0), None)
      assertEquals(found.hits.map(_.session.view), List(t.view))
      val q = ArchiveQuery(s"mode:lexical $phrase", ArchiveSort.LastTimestamp, SortDirection.Desc, None, ArchiveSearchPolicy.maximumPageSize, true)
      val page = d.archive.browse(ClickHousePiecesFillFixtures.Owner, q, ArchiveExpression.parse(q.expression), Nil)
      assertEquals(page.rows.map(_.matchedView), List(Some(t.view)))
    }
  }
}
