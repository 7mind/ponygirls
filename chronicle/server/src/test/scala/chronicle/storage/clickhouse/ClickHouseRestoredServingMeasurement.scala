package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.util.UUID
import ponygirls.auth.IndexingChoice
import ponygirls.retrieval.RetrievalUnit

/** Owned-server measurement, deliberately outside the test lanes (`Test/runMain`, one run on an owned ClickHouse).
  * It replays the two sequences of the round-2 review, which take six to seven minutes each and are no registered
  * cases, and prints for each query the answer or its typed refusal, the metered statements (the payload reader's
  * own budget of 64), the physical rows and bytes read, its time, and the host load at its start and end:
  *
  *  - `table`: 17 ordinary roots, one Archive Table row of the list "mode:lexical synthetic", the roots purged and
  *    restored, the same list again.
  *  - `mcp`: ten ordinary roots, five of them with a one-piece ordinary successor (published revision 2), the
  *    ten-hit MCP page, every current publication purged and restored, the same page again.
  *
  * Without an argument it runs both; `publication` prints what one native publication witness reads. */
object ClickHouseRestoredServingMeasurement {
  import ClickHousePiecesFillFixtures.{Owner, choice}
  import ClickHouseRestoredRoutesFixture.*

  def main(args: Array[String]): Unit = args.toList match {
    case List("publication") => measurePublication()
    case Nil => table(); mcp()
    case List("table") => table()
    case List("mcp") => mcp()
    case other => throw new IllegalArgumentException(s"unknown measurement $other")
  }

  private def load: String = ClickHouseSearchFillFixture.load.toString

  /** The answer or the typed refusal, the statements the reader metered, and what the engine read. */
  private def report[A](name: String, meter: Meter)(summary: Either[String, A] => String)(read: => A): Either[String, A] = {
    meter.drain()
    val before = load
    val start = System.nanoTime()
    val answer = coded(read)
    val seconds = (System.nanoTime() - start) / 1e9
    println(f"MEASURE $name: ${summary(answer)}; ${meter.summary(meter.drain())}; $seconds%.3f s; load $before -> $load")
    answer
  }

  private def listed(d: Deployment, q: ArchiveQuery): ArchiveResult =
    d.archive.browse(Owner, q, ArchiveExpression.parse(q.expression), Nil)

  private def table(): Unit = ClickHouseFixture { f =>
    val w = ClickHouseHeldInstallFixture.world(f)
    val meter = new Meter(f.db.wire())
    val d = new Deployment(f.storage(f.over(_ => meter), w.config), w.catalog.preferred)
    w.units.write((_, pieces, _) => pieces.setAdmissionEnabled(Owner, true))
    val count = 17
    val q = ArchiveQuery(s"mode:lexical $marker", ArchiveSort.Title, SortDirection.Asc, None, 1, false)
    def shown(answer: Either[String, ArchiveResult]): String = answer match {
      case Right(page) => s"rows ${page.rows.size}, total ${page.total}, cursor ${page.nextCursor.nonEmpty}"
      case Left(code) => s"refused $code"
    }
    val roots = timed(s"$count ordinary roots and fills") {
      Vector.fill(count) {
        val (key, _) = w.root(1)
        assertFilled(w.fill(key))
        key.session
      }
    }
    val ordinary = report("table ordinary", meter)(shown)(listed(d, q))
    w.units.write { (_, pieces, _) => roots.foreach(id => pieces.purgeManifest(id.toString, pieces.incarnation(id.toString))) }
    choice(w.storage, IndexingChoice.Disable)
    val earlier = new ClickHouseHeldInstallFixture.Earlier(f, w)
    val lane = earlier.lane()
    val switch = new HeldRestoreSwitch(lane)
    timed(s"$count held seals and installs") { roots.foreach { id => val _ = switch.install(earlier.seal(id, lane)) } }
    choice(w.storage, IndexingChoice.Enable)
    val restored = report("table restored", meter)(shown)(listed(d, q))
    println(s"MEASURE table restored answers like ordinary: ${restored == ordinary}")
  }

  private def assertFilled(outcome: PiecesFill.Outcome): Unit =
    if (outcome != PiecesFill.Outcome.Installed) throw new AssertionError(s"fill ended $outcome")

  private def mcp(): Unit = ClickHouseFixture { f =>
    val w = ClickHouseHeldInstallFixture.world(f)
    val meter = new Meter(f.db.wire())
    val d = new Deployment(f.storage(f.over(_ => meter), w.config), w.catalog.preferred)
    w.units.write((_, pieces, _) => pieces.setAdmissionEnabled(Owner, true))
    val query = SearchQuery(marker, SearchMode.Lexical, filter, 10, 0)
    val roots = timed("ten ordinary roots and fills") {
      Vector.fill(query.limit) {
        val (key, claim) = w.root(1)
        assertFilled(w.fill(key))
        key.session -> claim
      }
    }
    timed("five ordinary successors") {
      roots.take(5).foreach { (_, claim) =>
        val after = w.claim(w.request(1, Some(claim.snapshot.source), claim.revision, "ordinary successor"))
        val rows = new SyntheticRows(after, 1, 1, w.config.embedding.dimensions)
        val prep = new ClickHousePiecesPreparation(w.storage, w.units, w.catalog)
        if (!new ClickHousePiecesSwitch(w.storage, w.units).publish(after, rows)(prep.prepare(after, _, RetrievalUnit.MaxManifestPieces)))
          throw new AssertionError("successor not published")
      }
    }
    def shown(answer: Either[String, SearchResult]): String = answer match {
      case Right(page) => s"hits ${page.hits.size}, total ${page.total}, revisions ${page.hits.map(_.session.view.revision).sorted.mkString(",")}"
      case Left(code) => s"refused $code"
    }
    val ordinary = report("mcp ordinary", meter)(shown)(d.search.search(Owner, query, None))
    val ids = roots.map(_._1)
    w.units.write { (_, pieces, _) => ids.foreach(id => pieces.purgeManifest(id.toString, pieces.incarnation(id.toString))) }
    choice(w.storage, IndexingChoice.Disable)
    val earlier = new ClickHouseHeldInstallFixture.Earlier(f, w)
    val lane = earlier.lane()
    val switch = new HeldRestoreSwitch(lane)
    timed("ten held seals and installs") { ids.foreach { id => val _ = switch.install(earlier.seal(id, lane)) } }
    choice(w.storage, IndexingChoice.Enable)
    val restored = report("mcp restored", meter)(shown)(d.search.search(Owner, query, None))
    println(s"MEASURE mcp restored answers like ordinary: ${restored == ordinary}")
  }
}
