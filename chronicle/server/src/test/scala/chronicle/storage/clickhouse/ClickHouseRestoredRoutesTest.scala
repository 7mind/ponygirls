package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import java.util.UUID
import ponygirls.auth.IndexingChoice
import ponygirls.retrieval.{RetrievalUnit, ValueCorpus}
import scala.concurrent.duration.*

final class ClickHouseRestoredRoutesTest extends munit.FunSuite with ClauseSearchFixtures {
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  import ClickHousePiecesFillFixtures.Owner
  import ClickHouseRestoredRoutesFixture.*

  test("an installed earlier-space publication serves through MCP, Table and Cards after consent") {
    timed("both doors after consent") { restore { t =>
      val d = t.active
      val lex = SearchQuery(marker, SearchMode.Lexical, filter, 10, 0)
      val archive = card(s"mode:lexical $marker")
      assertEquals(d.index(_.manifestHead(t.id.toString)), Some(t.receipt.head))
      assertEquals(d.search.search(Owner, lex, None).total, 0)
      t.indexing(true)
      val mcp = coded(d.search.search(Owner, lex, None).hits.map(_.session.view))
      val table = coded(listed(d.archive, archive, Owner).rows.map(_.matchedView))
      val cards = coded(searched(d.archive, archive, Owner).page.rows.map(_.matchedView))
      assertEquals((mcp, table, cards), (Right(List(t.view)), Right(List(Some(t.view))), Right(List(Some(t.view)))))
      val next = t.earlier.world.request(2, Some(t.claim.snapshot.source), t.claim.revision, "only the new ingest")
      assertEquals(t.earlier.world.storage.ingest(Owner, next).sessionId, t.id)
      val published = d.search.search(Owner, lex, None).hits.head.session
      assertEquals((published.view, published.metadata.title), (t.view, t.claim.snapshot.metadata.title))
      assertEquals(listed(d.archive, archive, Owner).rows.head.head.view, ContentView(t.claim.revision + 1, None))
      val semantic = lex.copy(query = "observation", mode = SearchMode.Semantic)
      val meaning = card("mode:semantic observation")
      val direction = List(0d, 1d, 2d)
      val vectors = Map("observation" -> direction)
      assertEquals(d.profile.embedding.dimensions, t.original.profile.embedding.dimensions)
      assertNotEquals(d.profile.embedding.id, t.original.profile.embedding.id)
      assertEquals(d.search.search(Owner, semantic, Some(direction)).total, 0)
      assertEquals(searched(d.archive, meaning, Owner, vectors).page.total, 0L)
      val back = t.original
      val hit = back.search.search(Owner, semantic, Some(direction)).hits.head
      assertEquals(hit.session.view, t.view)
      assert(hit.score > 0.999999)
      assertEquals(searched(back.archive, meaning, Owner, vectors).evidence.flatMap(_.matches.map(_.view)).distinct, List(t.view))
      assertEquals(back.index(_.manifestHead(t.id.toString)), Some(t.receipt.head))
    }}
  }

  test("sharing changes deliver the admitted restored page, but the final indexing fence vetoes it") {
    timed("admission and final indexing fence") { restore { t =>
      t.indexing(true)
      val w = t.earlier.world
      val d = t.active
      val reader = "b"
      val group = UUID.randomUUID()
      val invitation = UUID.randomUUID()
      val q = card(s"mode:lexical $marker")
      def read(budget: ReadBudget) = d.archive.planSearch(reader, q, budget).execute(reader, Nil)
      def admitted(change: => Unit) = ReadBudget.admitted(new ReadAdmission { def consume(n: Long): Unit = change })
      val writer = ClickHouseStorage.withHeadWrites(t.fixture.engine(), w.config, w.catalog, global, t.fixture.limits,
        UnitSeam.none, None, () => ())
      writer.searchUnits.get.write { (_, pieces, heads) =>
        pieces.setAdmissionEnabled(reader, true)
        heads.setAdmissionEnabled(reader, true)
      }
      def share(): Unit = {
        writer.mutations.mutate(Owner) { account => account.created(group, "restored readers"); account.invited(invitation, group, reader) }
        writer.mutations.mutate(reader)(_.accepted(invitation, group))
      }
      def projectTotal(reader: String): Int = d.search.facets(reader, filter, SessionScope.none, ReadBudget.unrestricted).projects.map(_.count).sum
      assertEquals(read(ReadBudget.unrestricted).page.total, 0L)
      assertEquals(projectTotal(reader), 0)
      share()
      assertEquals(projectTotal(reader), 1)
      val healthy = read(ReadBudget.unrestricted)
      assertEquals(healthy.page.rows.map(_.head.id), List(t.id))
      assertEquals(healthy.evidence.flatMap(_.matches.map(_.view)), List(t.view))
      var revoked = false
      val delivered = read(admitted { writer.mutations.mutate(Owner)(_.removed(group, reader)); revoked = true })
      assert(revoked)
      assertEquals(delivered, healthy)
      assertEquals(read(ReadBudget.unrestricted).page.total, 0L)
      assertEquals(projectTotal(reader), 0)
      val own = d.archive.planSearch(Owner, q, admitted(t.indexing(false)))
      assertEquals(coded(own.execute(Owner, Nil)), Left("unavailable"))
      assertEquals(d.archive.planSearch(Owner, q, ReadBudget.unrestricted).execute(Owner, Nil).page.total, 0L)
      t.indexing(true)
      val fenced = new Deployment(t.earlier.storage, t.earlier.deployed, () => t.indexing(false))
      assertEquals(coded(fenced.search.facets(Owner, filter, SessionScope.none, ReadBudget.unrestricted)), Left("unavailable"))
      assertEquals(projectTotal(Owner), 0)
    }}
  }

  test("ended ordinary evidence permits restore; a later ordinary switch never hydrates the old locator") {
    timed("ordinary equivalence and succession") { ClickHouseFixture { f =>
      import ManifestArchiveInterfaces.{Address, Surface}
      val w = ClickHouseHeldInstallFixture.world(f)
      val (key, claim) = w.root(2)
      w.units.write((_, pieces, _) => pieces.setAdmissionEnabled(Owner, true))
      assertEquals(w.fill(key), PiecesFill.Outcome.Installed)
      val other = w.claim(w.request(1, None, 0, "aaa ordinary"))
      assert(w.storage.publishProblems(other, new SyntheticRows(other, 1, 1, w.config.embedding.dimensions)))
      assertEquals(w.fill(w.key(other.sessionId)), PiecesFill.Outcome.Installed)
      val d = new Deployment(w.storage, w.catalog.preferred)
      val lex = SearchQuery(marker, SearchMode.Lexical, filter, 1, 0)
      val q = ArchiveQuery(s"mode:lexical $marker", ArchiveSort.Title, SortDirection.Asc, None, 1, false)
      def answers() = {
        val first = listed(d.archive, q, Owner)
        val cards = searched(d.archive, q, Owner)
        val ranked = List(0, 1).map(offset => d.search.search(Owner, lex.copy(offset = offset), None))
        (ranked, first, listed(d.archive, q.copy(cursor = first.nextCursor), Owner), cards,
          searched(d.archive, q.copy(cursor = cards.page.nextCursor), Owner))
      }
      val control = answers()
      assertEquals(control._1.map(_.total), List(2, 2))
      assertEquals((control._2.rows.map(_.head.id), control._3.rows.map(_.head.id), control._3.total),
        (List(other.sessionId), List(key.session), 2L))
      assert(control._2.nextCursor.nonEmpty && control._4.page.nextCursor.nonEmpty)
      val ordinaryLife = d.index(_.incarnation(key.session.toString))
      w.units.write((_, pieces, _) => pieces.purgeManifest(key.session.toString, ordinaryLife))
      val t = install(f, w, claim)
      t.indexing(true)
      assert(t.receipt.life.epoch > ordinaryLife.epoch)
      assertEquals(answers(), control)
      def readOrdinary() = w.storage.reading(v => ClickHousePiecesJournal.read(v).latest(key).get)
      val ended = readOrdinary()
      val competing = ended.copy(binding = ended.binding.copy(indexed = ended.binding.indexed.map(_.copy(incarnation = t.receipt.life))),
        description = ended.description.map(_.copy(incarnation = t.receipt.life)), stage = ended.stage.map(_.copy(incarnation = t.receipt.life)))
      w.storage.writing(_.put(ClickHousePiecesJournalRows.row(competing)))
      assertEquals(readOrdinary(), competing)
      val challenged = List(0, 1).map(offset => coded(d.search.search(Owner, lex.copy(offset = offset), None)))
      assertEquals(challenged, control._1.map(page => if (page.hits.exists(_.session.id == t.id)) Left("projection") else Right(page)))
      assertEquals(coded(listed(d.archive, q, Owner)), Left("projection"))
      w.storage.writing(_.put(ClickHousePiecesJournalRows.row(ended)))
      assertEquals(readOrdinary(), ended)
      val id = control._1.flatMap(_.hits).find(_.session.id == t.id).get.chunks.head.id
      val pin = t.receipt.head.pin
      val address = Address(ValueCorpus.Publications, t.id, pin.version, Some(pin.id), t.receipt.life, 0, id.toString)
      val page = ManifestArchiveRules.page(Surface.Table, Owner, q)
      def bind() = d.joined.joined(Owner, page, ReadBudget.unrestricted)(_.hydration.bind(address))
      assertEquals(bind().view, t.view)
      val after = w.claim(w.request(1, Some(claim.snapshot.source), claim.revision, "ordinary successor"))
      val rows = new SyntheticRows(after, 1, 1, w.config.embedding.dimensions)
      val prep = new ClickHousePiecesPreparation(w.storage, w.units, w.catalog)
      assert(new ClickHousePiecesSwitch(w.storage, w.units).publish(after, rows)(prep.prepare(after, _, RetrievalUnit.MaxManifestPieces)))
      assertEquals(coded(bind()), Left("projection"))
      assertEquals(d.search.search(Owner, lex.copy(limit = 2), None).hits.find(_.session.id == t.id).map(_.session.view),
        Some(w.storage.session(Owner, t.id).view))
    }}
  }
}

final class ClickHouseRestoredPageTest extends munit.FunSuite {
  // One case: the ten-publication parity page completed in 345 s (load 36) and 305 s on 14 December 2026. Three times
  // the largest, rounded up to 15 s (Q626). Set by the coordinator.
  override val munitTimeout = 1050.seconds
  import ClickHousePiecesFillFixtures.Owner
  import ClickHouseRestoredRoutesFixture.*

  test("ten restored native locators fit the same MCP page as ten ordinary installations") {
    timed("full ordinary and restored MCP page") { ClickHouseFixture { f =>
      val w = ClickHouseHeldInstallFixture.world(f)
      val meter = new Meter(f.db.wire())
      val d = new Deployment(f.storage(f.over(_ => meter), w.config), w.catalog.preferred)
      w.units.write((_, pieces, _) => pieces.setAdmissionEnabled(Owner, true))
      val query = SearchQuery(marker, SearchMode.Lexical, filter, 10, 0)
      val roots = timed("ten ordinary roots and fills") {
        Vector.fill(query.limit) {
          val (key, _) = w.root(1)
          assertEquals(w.fill(key), PiecesFill.Outcome.Installed)
          key.session
        }
      }
      val ordinary = meter.measure("ordinary ten-hit page")(d.search.search(Owner, query, None))
      assertEquals(ordinary.total, roots.size)
      assertEquals(ordinary.hits.map(_.session.id).toSet, roots.toSet)
      w.units.write { (_, pieces, _) =>
        roots.foreach { id =>
          val key = id.toString
          pieces.purgeManifest(key, pieces.incarnation(key))
        }
      }
      ClickHousePiecesFillFixtures.choice(w.storage, ponygirls.auth.IndexingChoice.Disable)
      val earlier = new ClickHouseHeldInstallFixture.Earlier(f, w)
      val lane = earlier.lane()
      val switch = new HeldRestoreSwitch(lane)
      timed("ten held seals and installs") {
        roots.foreach { id =>
          val _ = switch.install(earlier.seal(id, lane))
        }
      }
      ClickHousePiecesFillFixtures.choice(w.storage, ponygirls.auth.IndexingChoice.Enable)
      val restored = meter.measure("restored ten-hit page")(coded(d.search.search(Owner, query, None)))
      assertEquals(restored, Right(ordinary))
    }}
  }
}

/** The cost of a restored page over an ordinary page of the same publications, counted by the reader's own meter
  * (the statements that carry the payload reader's limits, of its request budget of 64): it must not grow with the
  * number of restored contributors or of re-published hits, or a healthy restored page is refused `read-budget`
  * where the same page of ordinary publications fits. */
final class ClickHouseRestoredCostTest extends munit.FunSuite with ClauseSearchFixtures {
  // Two cases; they completed in 153 to 166 s and 127 to 143 s (load 36) on 14 December 2026. Three times the largest,
  // rounded up to 15 s (Q626). Set by the coordinator.
  override val munitTimeout: Duration = 510.seconds
  import ClickHousePiecesFillFixtures.{Owner, World, choice}
  import ClickHouseRestoredRoutesFixture.*

  /** Purges the ordinary installations of `ids` and installs each earlier-space publication again, indexing off meanwhile. */
  private final class Restoring(f: ClickHouseFixture, w: World) {
    private lazy val earlier = new ClickHouseHeldInstallFixture.Earlier(f, w)
    private lazy val lane = earlier.lane()
    private lazy val switch = new HeldRestoreSwitch(lane)
    def apply(ids: Seq[UUID]): Unit = {
      choice(w.storage, IndexingChoice.Disable)
      ids.foreach(id => w.units.write((_, pieces, _) => pieces.purgeManifest(id.toString, pieces.incarnation(id.toString))))
      ids.foreach { id => val _ = switch.install(earlier.seal(id, lane)) }
      choice(w.storage, IndexingChoice.Enable)
    }
  }
  private def metered(samples: Vector[Sample]): Int = samples.count(_.metered)

  private def rooted(w: World, project: String): Claim = {
    val c = w.claim(w.request(1, None, 0, project))
    assert(w.storage.publishProblems(c, new SyntheticRows(c, 1, 1, w.config.embedding.dimensions)))
    assertEquals(w.fill(w.key(c.sessionId)), PiecesFill.Outcome.Installed)
    c
  }
  private def republished(w: World, from: Claim, project: String): Unit = {
    val after = w.claim(w.request(1, Some(from.snapshot.source), from.revision, project))
    val prep = new ClickHousePiecesPreparation(w.storage, w.units, w.catalog)
    assert(new ClickHousePiecesSwitch(w.storage, w.units).publish(after, new SyntheticRows(after, 1, 1, w.config.embedding.dimensions))(
      prep.prepare(after, _, RetrievalUnit.MaxManifestPieces)))
  }

  /** What a restored Table page meters over the same page of ordinary publications: `count` roots, restored all. */
  private def tableExtra(count: Int): Int = ClickHouseFixture { f =>
    val w = ClickHouseHeldInstallFixture.world(f)
    val meter = new Meter(f.db.wire())
    val d = new Deployment(f.storage(f.over(_ => meter), w.config), w.catalog.preferred)
    w.units.write((_, pieces, _) => pieces.setAdmissionEnabled(Owner, true))
    val roots = Vector.fill(count)(rooted(w, "legacy root").sessionId)
    val q = ArchiveQuery(s"mode:lexical $marker", ArchiveSort.Title, SortDirection.Asc, None, 1, false)
    val (ordinary, plain) = meter.taken(listed(d.archive, q, Owner))
    assertEquals((ordinary.rows.size, ordinary.total), (1, count.toLong))
    assert(metered(plain) > 0, "the meter knows no statement of the reader")
    new Restoring(f, w)(roots)
    val (restored, over) = meter.taken(listed(d.archive, q, Owner))
    assertEquals(restored, ordinary)
    metered(over) - metered(plain)
  }

  test("an Archive page meters the same extra statements for two and for three identified restored contributors") {
    timed("Table statements by restored contributors") {
      val two = tableExtra(2)
      assertEquals(two, tableExtra(3))
    }
  }

  test("an MCP page meters the same extra statements for one and for two re-published hits") {
    timed("MCP statements by re-published hits") { ClickHouseFixture { f =>
      val w = ClickHouseHeldInstallFixture.world(f)
      val meter = new Meter(f.db.wire())
      val d = new Deployment(f.storage(f.over(_ => meter), w.config), w.catalog.preferred)
      w.units.write((_, pieces, _) => pieces.setAdmissionEnabled(Owner, true))
      // Page x: one re-published hit and one of the first revision. Page y: two re-published hits.
      val x = Vector(rooted(w, "x"), rooted(w, "x"))
      val y = Vector(rooted(w, "y"), rooted(w, "y"))
      republished(w, x.head, "x")
      y.foreach(republished(w, _, "y"))
      def page(project: String) = SearchQuery(marker, SearchMode.Lexical, SearchFilter(Some(project), None, None, None, Nil), 10, 0)
      val (ordinaryX, plainX) = meter.taken(coded(d.search.search(Owner, page("x"), None)))
      val (ordinaryY, plainY) = meter.taken(coded(d.search.search(Owner, page("y"), None)))
      assertEquals(ordinaryX.map(_.hits.size), Right(2))
      assertEquals(ordinaryY.map(_.hits.size), Right(2))
      assert(metered(plainX) > 0 && metered(plainY) > 0, "the meter knows no statement of the reader")
      new Restoring(f, w)((x ++ y).map(_.sessionId))
      val (restoredX, ofX) = meter.taken(coded(d.search.search(Owner, page("x"), None)))
      val (restoredY, ofY) = meter.taken(coded(d.search.search(Owner, page("y"), None)))
      assertEquals(metered(ofX) - metered(plainX), metered(ofY) - metered(plainY))
      assertEquals((restoredX, restoredY), (ordinaryX, ordinaryY))
    }}
  }
}
