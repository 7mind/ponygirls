package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.util.UUID
import scala.concurrent.duration.Duration

final class ClickHouseRestoredWitnessTest extends munit.FunSuite with ClauseSearchFixtures {
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  import ClickHousePiecesFillFixtures.Owner
  import ClickHouseRestoredRoutesFixture.*
  private val lex = SearchQuery(marker, SearchMode.Lexical, filter, 10, 0)

  test("a missing or substituted terminal fact refuses identified contributors, not anonymous totals") {
    timed("terminal and anchor") { restore { t =>
      t.indexing(true)
      val d = t.active
      val not = card(s"mode:lexical NOT $marker")
      assertEquals(listed(d.archive, not, Owner).total, 0L)
      val original = t.earlier.row(t.id).get
      assertEquals(original.receipt, Some(t.receipt))
      def mcp = coded(d.search.search(Owner, lex, None).total)
      def table = coded(listed(d.archive, not, Owner).total)
      def totals = (d.search.search(Owner, lex.copy(offset = 1), None), d.search.facets(Owner, filter, SessionScope.none, ReadBudget.unrestricted),
        d.search.tags(Owner, TagSearchQuery("tag", filter, None, 10, SessionScope.none), ReadBudget.unrestricted))
      val before = totals
      assertEquals((before._1.total, before._1.hits), (1, Nil))
      val absent = original.copy(receipt = None)
      assertEquals(terminal(t, absent), absent)
      assertEquals((mcp, table, totals), (Left("projection"), Left("projection"), before))
      val received = t.receipt
      val changed = original.copy(receipt = Some(original.installed(received.life, received.head.copy(metadataRevision = UUID.randomUUID().toString))))
      val b = received.binding
      val exchanged = rebound(original, b.copy(source = b.source.copy(firstRevision = UUID.randomUUID())))
      for (damaged <- List(changed, exchanged)) {
        assertEquals(terminal(t, damaged), damaged)
        assertEquals((mcp, table), (Left("projection"), Left("projection")))
      }
      assertEquals(terminal(t, original), original)
      val t0 = received.token.stage
      val wrong = t0.copy(id = UUID.randomUUID().toString)
      assertEquals(anchor(t, wrong), Some(wrong))
      assertEquals((mcp, table), (Left("projection"), Left("projection")))
      assertEquals(anchor(t, t0), Some(t0))
      assertEquals((mcp, table), (Right(1), Right(0L)))
      val w = t.earlier.world
      val other = w.claim(w.request(1, None, 0, "aaa ordinary"))
      assert(w.storage.publishProblems(other, new SyntheticRows(other, 1, 1, w.config.embedding.dimensions)))
      assertEquals(w.fill(w.key(other.sessionId)), PiecesFill.Outcome.Installed)
      val first = ArchiveQuery(s"mode:lexical $marker", ArchiveSort.Title, SortDirection.Asc, None, 1, false)
      val lead = listed(d.archive, first, Owner)
      assertEquals((lead.rows.map(_.head.id), lead.total), (List(other.sessionId), 2L))
      assert(lead.nextCursor.nonEmpty)
      val tail = listed(d.archive, first.copy(cursor = lead.nextCursor), Owner)
      assertEquals((tail.rows.map(_.head.id), tail.total, tail.nextCursor), (List(t.id), 2L, None))
      assertEquals(anchor(t, wrong), Some(wrong))
      assertEquals(coded(listed(d.archive, first, Owner)), Left("projection"))
    }}
  }

  test("a carried slot proves the original posting and both native run stages without loading a Table body") {
    timed("carried locator and tie") { ClickHouseFixture { f =>
      val w = ClickHouseHeldInstallFixture.world(f)
      // Build the ordinary control before the carried fixture queues its newer ingest.
      val controlProject = "offpagecontrol"
      val controlText = "dense finding 0 control"
      val request = PublicationFixtures.request(List(PublicationFixtures.message("m0", 0, controlText)))
      val control = w.claim(request.copy(metadata = request.metadata.copy(title = "aaa ordinary", project = Some(controlProject))))
      val plain = new SyntheticRows(control, 1, 1, w.config.embedding.dimensions, text = controlText.length)
      val rows = new ProblemRows {
        export plain.{parent, passages}
        def pieces(from: Int, stored: ProblemRows.Stored)(append: (Int, Vector[ProblemRows.Piece]) => Unit): Unit =
          plain.pieces(from, stored)((step, ps) => append(step, ps.map(p => p.copy(chunk = p.chunk.copy(text = controlText)))))
      }
      assert(w.storage.publishProblems(control, rows))
      assertEquals(w.fill(w.key(control.sessionId)), PiecesFill.Outcome.Installed)
      val shape = w.carried()
      val t = install(f, w, shape.child)
      t.indexing(true)
      val meter = new Meter(f.db.wire())
      val d = t.observed(meter)
      val needle = "\"dense finding 0\""
      val q = card(s"mode:lexical ($needle AND NOT project:$controlProject)")
      val rootChunk = ProblemPassages.pieceId(shape.root.runId, 0L)
      val key = PubRow.key(Owner, t.id)
      def scope = t.earlier.storage.reading(v => v.get(ChronicleKinds.Pub.name, key).map(PubRow.value).get)
      val healthy = scope
      val run = healthy.runs.find(_.lo == 0L).get
      val childRun = healthy.runs.find(_.lo > 0L).get
      val at = NativePosting(Owner, t.id, run.stage, 0)
      val original = at.read(f).get
      assertEquals(original.id, rootChunk)
      val through = meter.measure("Table at 263 carried pieces")(listed(d.archive, q, Owner))
      assertEquals(through.rows.map(_.matchedView), List(Some(t.view)))
      assertEquals(d.bodies.toVector, Vector.empty)
      val first = ArchiveQuery(s"mode:lexical $needle", ArchiveSort.Title, SortDirection.Asc, None, 1, false)
      val beforeDamage = listed(d.archive, first, Owner)
      assertEquals((beforeDamage.rows.map(_.head.id), beforeDamage.total), (List(control.sessionId), 2L))
      val changed = healthy.copy(runs = healthy.runs.map(r => if (r == run) r.copy(vectors = childRun.vectors) else r))
      t.earlier.storage.writing(_.put(PubRow.row(changed)))
      assertEquals(scope, changed)
      assertEquals(coded(listed(d.archive, q, Owner)), Left("projection"))
      t.earlier.storage.writing(_.put(PubRow.row(healthy)))
      assertEquals(scope, healthy)
      val wrong = original.copy(id = UUID.randomUUID())
      at.replace(f, wrong)
      assertEquals(at.read(f), Some(wrong))
      assertEquals(t.earlier.row(t.id).flatMap(_.receipt), Some(t.receipt))
      val token = t.receipt.token.stage
      assertEquals(t.earlier.storage.reading(v => ClickHouseHeldRestoreJournal.read(v, t.id).anchor(token.incarnation, token.version)), Some(token))
      val not = coded(listed(d.archive, card(s"mode:lexical NOT $needle"), Owner).total)
      val offPage = coded(listed(d.archive, first, Owner).total)
      val noAdmission = ReadBudget.admitted(new ReadAdmission { def consume(n: Long): Unit = fail("unbound reference admitted") })
      assertEquals(coded(d.search.search(Owner, lex.copy(query = needle), SessionScope.none, None, noAdmission)), Left("projection"))
      assertEquals(coded(listed(d.archive, q, Owner)), Left("projection"))
      assertEquals(coded(searched(d.archive, q, Owner)), Left("projection"))
      at.delete(f)
      assertEquals(at.read(f), None)
      assertEquals(coded(listed(d.archive, q, Owner)), Left("projection"))
      assertEquals(d.bodies.toVector, Vector.empty)
      assertEquals((not, offPage), (Left("projection"), Left("projection")))
    }}
  }

  test("Table binds a large restored locator, while Cards admits the body only below its source limit") {
    timed("Table and Cards body limit") { ClickHouseFixture { f =>
      val w = ClickHouseHeldInstallFixture.world(f)
      val limit = ArchiveSearchPolicy.maximumSourceBytes.toInt
      def withBody(word: String, bytes: Int): Plant = {
        val text = word + " " + "." * (bytes - word.length - 1)
        val request = PublicationFixtures.request(List(PublicationFixtures.message("m0", 0, text)))
        val c = w.claim(request.copy(metadata = request.metadata.copy(title = word)))
        val underlying = new SyntheticRows(c, 1, 1, w.config.embedding.dimensions, text = bytes)
        val body = new ProblemRows {
          export underlying.{parent, passages}
          def pieces(from: Int, stored: ProblemRows.Stored)(append: (Int, Vector[ProblemRows.Piece]) => Unit): Unit =
            underlying.pieces(from, stored)((step, ps) => append(step, ps.map { p =>
              p.copy(chunk = p.chunk.copy(text = text, summary = word))
            }))
        }
        assert(w.storage.publishProblems(c, body))
        install(f, w, c)
      }
      val small = withBody("ginger", limit - 8192)
      small.indexing(true)
      val large = withBody("pepper", limit + 1)
      large.indexing(true)
      val meter = new Meter(f.db.wire())
      val d = large.observed(meter)
      def query(word: String) = card(s"mode:lexical $word")
      val table = meter.measure("Table with over-limit body")(listed(d.archive, query("pepper"), Owner))
      assertEquals(table.rows.map(_.matchedView), List(Some(large.view)))
      assertEquals(d.bodies.toVector, Vector.empty)
      var admitted = 0L
      val budget = ReadBudget.admitted(new ReadAdmission { def consume(n: Long): Unit = admitted += n })
      val fit = meter.measure("Cards fit")(searched(d.archive, query("ginger"), Owner, budget = budget))
      assertEquals(fit.page.rows.map(_.matchedView), List(Some(small.view)))
      assertEquals(fit.evidence.flatMap(_.matches.map(_.span)), List(Span("m0", 0, "ginger".length)))
      println(s"Cards admitted $admitted source bytes (body text ${limit - 8192} bytes; refused body text ${limit + 1} bytes)")
      val fetched = d.bodies.toVector
      assertEquals(fetched.size, 1)
      assertEquals(meter.measure("Cards refusal")(coded(searched(d.archive, query("pepper"), Owner))), Left("read-budget"))
      assertEquals(d.bodies.toVector, fetched)
    }}
  }
}
