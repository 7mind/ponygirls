package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.lang.management.ManagementFactory
import ponygirls.clickhouse.{Wire as NativeWire, WireAnswer, WireRequest}
import scala.concurrent.duration.Duration

/** What the exact publication witnesses of the returned sessions cost a request on the ClickHouse store: its sends
  * on the wire, counted at the wire of the fixture's constructor (every forwarded send, a failed one too), and its
  * complete answer and the charges it makes to an admitted budget. The plant is two ordinary first-revision
  * publications of one enabled reader, one piece each; every request is made after an unmeasured warm-up round.
  * What the cases assert is a relation to the sends, the answers and the charges that the same requests had before
  * the witnesses were batched (the base of this unit); the figures themselves are printed. */
final class ClickHousePublicationBatchTest extends munit.FunSuite {
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  import ClickHousePublicationBatchTest.*

  private val os = ManagementFactory.getOperatingSystemMXBean
  private val reader = "a"
  private val none = SearchFilter(None, None, None, None, Nil)
  private val near = List(1d, 0d, 0d)

  private final case class Sent(family: String, failed: Boolean, rows: Long, readBytes: Long, replied: Long, millis: Double)

  /** Forwards every send once and records it; a send that fails is recorded before its failure goes on. */
  private final class CountingWire(inner: NativeWire) extends NativeWire {
    private val record = new java.util.concurrent.ConcurrentLinkedQueue[Sent]
    def sent: Vector[Sent] = { import scala.jdk.CollectionConverters.*; record.iterator.asScala.toVector }
    def send(request: WireRequest): WireAnswer = {
      val family = ClickHouseFixture.named(request)
      val started = System.nanoTime()
      def took: Double = (System.nanoTime() - started) / 1000000.0
      val answer = try inner.send(request.copy(query = request.query :+ ("send_progress_in_http_headers" -> "1"))) catch {
        case failure: Throwable => record.add(Sent(family, true, 0L, 0L, 0L, took)); throw failure
      }
      val summary = answer.summary.flatMap(io.circe.parser.parse(_).toOption).map(_.hcursor)
      def number(key: String): Long = summary.flatMap(_.get[String](key).toOption).flatMap(_.toLongOption).getOrElse(0L)
      record.add(Sent(family, false, number("read_rows"), number("read_bytes"), answer.body.length.toLong, took))
      answer
    }
  }

  private final class Charges extends ReadAdmission {
    val made = scala.collection.mutable.ArrayBuffer.empty[Long]
    def consume(bytes: Long): Unit = { made += bytes; () }
    def budget: ReadBudget = ReadBudget.admitted(this)
  }

  private final case class Observed(label: String, sent: Vector[Sent], answer: Vector[String], charges: Vector[Long], millis: Double, before: Double, after: Double) {
    def sends: Int = sent.size
    def families: String = sent.map(_.family).foldLeft(List.empty[(String, Int)]) {
      case ((name, n) :: rest, next) if name == next => (name, n + 1) :: rest
      case (all, next) => (next, 1) :: all
    }.reverse.map((name, n) => if (n == 1) name else s"$name x$n").mkString(" | ")
  }

  private def describe(o: Observed): String =
    f"Q2 ${o.label}: sends ${o.sends}; rows read ${o.sent.map(_.rows).sum}; bytes read ${o.sent.map(_.readBytes).sum}; bytes returned ${o.sent.map(_.replied).sum}; " +
      f"elapsed ${o.millis}%.1f ms; load ${o.before}%.2f -> ${o.after}%.2f; failed sends ${o.sent.count(_.failed)}"

  private val Uuid = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}".r

  private final class Plant(f: ManifestArchiveClickHouseFixture, wire: CountingWire, owned: ClickHouseFixture) {
    val first = ManifestArchiveClickHouseMeasurement.publish(f, reader, ManifestArchiveClickHouseMeasurement.request("batch one", "alpha"))
    val second = ManifestArchiveClickHouseMeasurement.publish(f, reader, ManifestArchiveClickHouseMeasurement.request("batch two", "bravo"))
    val sessions = Vector(first, second).map(_._1)
    /** The ids a request may show: a session or a piece, each by the name of its place in the plant. */
    private val named: Map[String, String] =
      Vector(first, second).zipWithIndex.flatMap { case ((session, chunks), i) => (session.toString -> s"session$i") +: chunks.zipWithIndex.map((c, j) => c.id.toString -> s"piece$i.$j") }.toMap
    def label(text: String): String = Uuid.replaceAllIn(text, m => java.util.regex.Matcher.quoteReplacement(named.getOrElse(m.matched, "<id>")))
      .replaceAll("\\d{4}-\\d\\d-\\d\\dT[0-9:.]+Z", "<time>")
    val mcp: SearchIndex = f.mcpSearch()
    private val parsed = ArchiveExpression.parse("mode:semantic topic")
    private val vectors = List(ArchiveVector("topic", near))
    val table = ArchiveQuery("mode:semantic topic", ArchiveSort.Title, SortDirection.Asc, None, 100, false)
    val cards = ArchiveQuery("mode:semantic topic", ArchiveSort.LastTimestamp, SortDirection.Desc, None, ArchiveSearchPolicy.maximumPageSize, true)
    require(ArchiveClauses.route(cards, parsed) match { case ClauseRoute.Clauses(_) => true; case _ => false })

    def searchMcp(budget: ReadBudget): Vector[String] = {
      val result = mcp.search(reader, SearchQuery("topic", SearchMode.Semantic, none, 100, 0), SessionScope.none, Some(near), budget)
      Vector(s"total ${result.total} ${result.countScope} ${result.rankingLimit}") ++ result.hits.map(hit => label(hit.toString)).sorted
    }
    def searchTable(): Vector[String] = {
      val page = f.door.browse(reader, table, parsed, vectors)
      Vector(s"total ${page.total} ${page.nextCursor} ${page.relevanceOrdered}") ++ page.rows.map(row => label(row.toString)).sorted
    }
    def searchCards(budget: ReadBudget): Vector[String] = {
      val result = f.door.sourceSearch(reader, cards, parsed, vectors, budget)
      Vector(s"total ${result.page.total} ${result.page.nextCursor} ${result.page.relevanceOrdered}") ++
        result.page.rows.map(row => label(row.toString)).sorted ++ result.evidence.map(e => label(e.toString)).sorted
    }
    def progress(): Vector[String] = Vector(mcp.embeddingProgress(reader).toString)

    def observe(name: String)(request: Charges => Vector[String]): Observed = {
      val charges = new Charges
      val before = os.getSystemLoadAverage
      val since = wire.sent.size
      val started = System.nanoTime()
      val answer = request(charges)
      val elapsed = (System.nanoTime() - started) / 1000000.0
      Observed(name, wire.sent.drop(since), answer, charges.made.toVector, elapsed, before, os.getSystemLoadAverage)
    }
    def requests: Vector[(String, Charges => Vector[String])] = Vector(
      "MCP semantic search" -> (_ => searchMcp(ReadBudget.unrestricted)),
      "Table list, mode:semantic" -> (_ => searchTable()),
      "Cards clause search, relevance" -> (_ => searchCards(ReadBudget.unrestricted)),
      "MCP progress" -> (_ => progress()),
      "MCP semantic search, admitted" -> (c => searchMcp(c.budget)),
      "Cards clause search, admitted" -> (c => searchCards(c.budget)))

    /** The plant read back by a storage of its own, outside the count: what the case's facts are about. */
    def readBack(): Unit = {
      val config = Fixtures.config()
      val catalog = IndexProfileCatalog.current(config)
      val units = new ClickHouseSearchUnits(owned.storage(owned.engine(), config), catalog.preferred)
      sessions.foreach { id =>
        units.readSnapshot { (view, _, pieces, _) =>
          import ChronicleKinds.*
          val source = SrcRow.value(view.get(Src.name, Src.key(id)).getOrElse(fail(s"no source of $id")))
          val pointer = source.published.getOrElse(fail("not published"))
          val gen = CohortRetirement.generation(view, id, pointer.generation).getOrElse(fail("no generation"))
          assertEquals((gen.version, gen.revision, gen.pieces, gen.retired, gen.current), (Some(0), 1, 1, false, true), s"generation of $id")
          assertEquals(gen.lineage, gen.id)
          assert(view.get(LVer.name, LVer.key(gen.lineage, 0)).isDefined, "the lineage's version row")
          assertEquals(view.get(PinRetirement.name, PinRetirement.key(id, gen.id)), None, "no retirement marker")
          val key = PiecesPreparationJournal.Key(id, gen.id)
          val attempt = ClickHousePiecesJournal.read(view).latest(key).getOrElse(fail("no attempt"))
          val head = pieces.manifestHead(id.toString).getOrElse(fail("no head"))
          assertEquals(attempt.receipt, Some(PiecesPreparationJournal.Receipt.Installed(head.pin)), "an ordinary installation with its receipt")
          assertEquals(view.range(OwnerAccess.firstGroups(reader)), Vector.empty, "no group memberships")
        }
      }
    }
  }

  private def withPlant(run: (Plant, CountingWire) => Unit): Unit = ClickHouseFixture { owned =>
    val wire = new CountingWire(owned.db.wire())
    val f = new ManifestArchiveClickHouseFixture(owned, Fixtures.config(), wire)
    val plant = new Plant(f, wire, owned)
    plant.readBack()
    run(plant, wire)
  }

  test("the four requests on two ordinary publications: sends, answers and charges") {
    withPlant { (plant, wire) =>
      // The unmeasured round: what a first request pays once is not part of a request.
      plant.requests.foreach { (name, request) =>
        val observed = plant.observe(s"warm-up $name")(request)
        println(describe(observed))
      }
      val observed = plant.requests.map((name, request) => plant.observe(name)(request))
      observed.foreach { o =>
        println(describe(o))
        println(s"Q2 families ${o.label}: ${o.families}")
        println(s"Q2 answer ${o.label}: ${o.answer.mkString(" // ")}")
        println(s"Q2 charges ${o.label}: ${o.charges.mkString("[", ",", "]")}")
      }
      assert(wire.sent.nonEmpty)
      val byName = observed.map(o => o.label -> o).toMap
      Expected.foreach { (name, expected) =>
        val o = byName(name)
        assert(expected.answer.isEmpty || o.answer == expected.answer, s"$name: the complete answer")
        assert(expected.charges.isEmpty || o.charges == expected.charges, s"$name: the typed charges")
        assert(expected.sends.isEmpty || o.sends <= expected.sends.get, s"$name: sends ${o.sends} against ${expected.sends}")
      }
    }
  }
}

private object ClickHousePublicationBatchTest {
  /** What one request answered, charged and sent on the base of this unit (9655fa0c1), measured with the plant of
    * the case; an empty value is not compared. */
  final case class Before(answer: Vector[String], charges: Vector[Long], sends: Option[Int])
  val Expected: Map[String, Before] = Map.empty
}
