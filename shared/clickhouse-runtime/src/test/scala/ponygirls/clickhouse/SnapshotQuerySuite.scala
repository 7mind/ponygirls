package ponygirls.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import java.util.concurrent.CountDownLatch
import scala.concurrent.duration.*

/** An adapter's own `SELECT` at a unit's snapshot (`ReadView.select`) against the owned server: filters, orders,
  * aggregates and joins over the typed columns see the unit's one state and, in a writing unit, its own rows. */
final class SnapshotQuerySuite extends ServerSuite {
  import Engines.await

  private def job(key: String, state: String, attempts: Long, due: Long, audience: String*): Row =
    Row("job", key, s"body of $key", Columns(state, "", attempts, 0, due, audience.toVector, Vector.empty))
  private val Jobs = SnapshotTable("jobs", "job", "")
  /** Queued jobs with at least so many attempts that an audience may see: how many, their attempts, their keys. */
  private val Due = SnapshotQuery(
    "SELECT count() AS jobs, sum(n1) AS attempts, arraySort(groupArray(key)) AS keys FROM jobs WHERE s1 = {state:String} AND n1 >= {least:Int64} AND has(a1, {label:String})",
    List(Jobs), List("state" -> Parameter.Text("queued"), "least" -> Parameter.Whole(3), "label" -> Parameter.Text("x")))
  private def due(unit: ReadView): (Long, Long, Vector[String]) = unit.select(Due)(row => (row.whole("jobs"), row.whole("attempts"), row.texts("keys"))).head
  private def seed(engine: ClickHouseEngine): IO[Unit] =
    // t/1 matches only by its first version, t/3 only by a version that is deleted afterwards.
    engine.write(unit => List(job("t/1", "queued", 5, 100, "x"), job("t/2", "queued", 3, 300, "x", "y"), job("t/3", "queued", 9, 200, "x"), job("t/4", "queued", 7, 50, "y"),
      job("u/5", "queued", 4, 10, "x")).foreach(unit.put)) *>
      engine.write { unit => unit.put(job("t/1", "running", 1, 100, "x")); unit.delete("job", "t/3") }

  store.test("a filter and an aggregate over the typed columns are of the unit's snapshot while another writer commits; an older version never matches") { db =>
    run((Engines.engine(db, Engines.Units), Engines.engine(db, Engines.Units)).tupled.use { (engine, other) =>
      val (reading, moved) = (new CountDownLatch(1), new CountDownLatch(1))
      val listing = SnapshotQuery("SELECT key, n1, t1 FROM jobs WHERE s1 = 'queued' ORDER BY t1 DESC, key LIMIT 2", List(Jobs), Nil)
      def list(unit: ReadView): Vector[(String, Long, Long)] = unit.select(listing)(row => (row.text("key"), row.whole("n1"), row.whole("t1")))
      for {
        _ <- seed(engine)
        reader <- engine.read { unit =>
          val before = (unit.head, due(unit), list(unit))
          reading.countDown()
          await(moved)
          (before, (unit.head, due(unit), list(unit)))
        }.start
        _ <- IO.blocking(await(reading))
        _ <- other.write { unit => unit.put(job("t/2", "running", 3, 300, "x")); unit.put(job("t/6", "queued", 8, 400, "x")); unit.delete("job", "u/5") }
        _ <- IO(moved.countDown())
        seen <- reader.joinWithNever
        after <- engine.read(unit => (unit.head, due(unit), list(unit)))
      } yield {
        val old = (2L, (2L, 7L, Vector("t/2", "u/5")), Vector(("t/2", 3L, 300L), ("t/4", 7L, 50L)))
        assertEquals(seen, (old, old))
        assertEquals(after, (3L, (1L, 8L, Vector("t/6")), Vector(("t/6", 8L, 400L), ("t/4", 7L, 50L))))
      }
    })
  }

  store.test("in a writing unit a statement sees the unit's own puts and deletes, joined with a kind it did not touch; nobody else sees them before the commit") { db =>
    run(Engines.engine(db, Engines.Units).use { engine =>
      val (written, looked) = (new CountDownLatch(1), new CountDownLatch(1))
      // The jobs of one tenant whose source is eligible: a join of two kinds, the first narrowed by its key prefix.
      val eligible = SnapshotQuery("SELECT count() AS jobs, sum(mine.n1) AS attempts FROM mine INNER JOIN sources ON sources.key = mine.s2 WHERE sources.s1 = 'eligible' AND mine.s1 = 'queued'",
        List(SnapshotTable("mine", "job", "t/"), SnapshotTable("sources", "source", "")), Nil)
      def joined(unit: ReadView): (Long, Long) = unit.select(eligible)(row => (row.whole("jobs"), row.whole("attempts"))).head
      def of(source: String)(row: Row): Row = row.copy(columns = row.columns.copy(s2 = source))
      for {
        _ <- engine.write { unit =>
          List("a" -> "eligible", "b" -> "barred").foreach((key, state) => unit.put(Row("source", key, "", Columns.empty.copy(s1 = state))))
          List(of("a")(job("t/1", "queued", 5, 0, "x")), of("a")(job("t/2", "queued", 3, 0, "x")), of("b")(job("t/3", "queued", 9, 0, "x")), of("a")(job("u/4", "queued", 7, 0, "x"))).foreach(unit.put)
        }
        writer <- engine.write { unit =>
          val before = (due(unit), joined(unit))
          unit.put(of("a")(job("t/5", "queued", 4, 0, "x")))
          unit.delete("job", "t/1")
          unit.put(of("a")(job("t/3", "queued", 9, 0, "x")))
          written.countDown()
          await(looked)
          (before, (due(unit), joined(unit)))
        }.start
        _ <- IO.blocking(await(written))
        outside <- engine.read(unit => (due(unit), joined(unit)))
        _ <- IO(looked.countDown())
        inside <- writer.joinWithNever
        after <- engine.read(unit => (due(unit), joined(unit)))
      } yield {
        val committed = ((4L, 24L, Vector("t/1", "t/2", "t/3", "u/4")), (2L, 8L))
        val own = ((4L, 23L, Vector("t/2", "t/3", "t/5", "u/4")), (3L, 16L))
        assertEquals((outside, inside, after), (committed, (committed, own), own))
      }
    })
  }

  store.test("a statement reads staged rows through the stages its tables name, and no others") { db =>
    val chunks = StagedTable("head_chunks", List(StagedColumn.Text("chunk_id"), StagedColumn.SearchableText("body"), StagedColumn.Text("provenance")))
    def row(ordinal: Int, body: String): StagedRow = StagedRow(ordinal, List(StagedValue.Text(s"c$ordinal"), StagedValue.Text(body), StagedValue.Text("")))
    // Sources whose published chunks hold a word, with how many of them do.
    val search = SnapshotQuery("SELECT source, count() AS chunks FROM head_chunks WHERE namespace = 'ns' AND (source, stage) IN (SELECT key, body FROM heads) " +
      "AND hasToken(lower(body), {word:String}) GROUP BY source ORDER BY source", List(SnapshotTable("heads", "head", "")), List("word" -> Parameter.Text("needle")))
    run(ClickHouseEngine.resource(Engines.config(db, Engines.Units)).evalTap(_.createTables(List(chunks))).use { engine =>
      def staged(source: String, bodies: String*): IO[Stage] = engine.staging { staging =>
        val stage = staging.open(chunks, "ns", source)
        stage.insert(bodies.zipWithIndex.map((body, ordinal) => row(ordinal, body)))
        stage
      }
      for {
        first <- staged("a", "a needle in hay", "hay", "another Needle")
        _ <- staged("a", "needle needle needle")
        second <- staged("b", "no such word")
        unnamed <- staged("c", "a needle nothing names")
        _ <- engine.write { unit => unit.put(Row("head", "a", unit.record(first), Columns.empty)); unit.put(Row("head", "b", unit.record(second), Columns.empty)) }
        found <- engine.read(_.select(search)(row => row.text("source") -> row.whole("chunks")))
        later <- engine.write { unit => unit.put(Row("head", "c", unit.record(unnamed), Columns.empty)); unit.delete("head", "a"); unit.select(search)(row => row.text("source") -> row.whole("chunks")) }
      } yield assertEquals((found, later), (Vector("a" -> 2L), Vector("c" -> 1L)))
    })
  }

  // Real time against the server's clock: the snapshot's deadline, given short through the engine's configuration.
  store.test("a statement is refused after the snapshot's deadline, cannot write, and one that fails or cannot be read ends its unit") { db =>
    val short = Engines.Units.copy(duration = 2.seconds)
    def passed(instant: Long): Unit = while (db.rows("SELECT toUnixTimestamp64Milli(now64(3)) AS now").head.whole("now") <= instant) Thread.sleep(20)
    def swallowing(unit: WriteView)(query: SnapshotQuery, decode: Record => Any): Unit = {
      try unit.select(query)(decode) catch { case _: ClickHouseFailure => () }
      unit.put(job("t/9", "queued", 1, 0, "x"))
    }
    val count = SnapshotQuery("SELECT count() AS jobs FROM jobs", List(Jobs), Nil)
    run(Engines.over(db, short, db.wire(), new ManualPace).use { engine =>
      for {
        _ <- seed(engine)
        expired <- Engines.code(engine.read { unit => passed(unit.stamp + 2000); unit.select(count)(_.whole("jobs")) })
        refused <- engine.write(swallowing(_)(SnapshotQuery("SELECT nonsense( FROM jobs", List(Jobs), Nil), _.whole("jobs"))).attempt
        unread <- Engines.code(engine.write(swallowing(_)(count, _.whole("another_column"))))
        escaped <- engine.read(_.select(count)(identity)).map(records => intercept[IllegalStateException](records.head.whole("jobs")).getMessage)
        thrown <- engine.read(_.select(count)(row => 1 / (row.whole("jobs") - 4))).attempt
        writing <- engine.read(unit => intercept[IllegalArgumentException](unit.select(SnapshotQuery("INSERT INTO control SELECT * FROM jobs", List(Jobs), Nil))(identity)).getMessage)
        kept <- engine.read(unit => (unit.head, unit.select(count)(_.whole("jobs"))))
      } yield {
        assertEquals(expired, Left("unit-too-long"))
        assertEquals(refused.left.map { case failure: ClickHouseFailure => (failure.code, failure.exception) }, Left(("store-unavailable", Some(62))))
        assertEquals((unread, escaped, writing), (Left("store-unavailable"), "a record is read inside its decoder", "requirement failed: a snapshot statement is one SELECT"))
        assert(thrown.left.exists(_.isInstanceOf[ArithmeticException]), s"what the decoder throws of its own is passed on: $thrown")
        assertEquals(kept, (2L, Vector(4L)), "no unit committed after a statement of its own failed")
      }
    })
  }

  test("a snapshot statement that declares no table, does not read one it declares, or uses a name of the engine's is refused") {
    val jobs = List(Jobs)
    List(SnapshotQuery("SELECT 1", Nil, Nil), SnapshotQuery("SELECT count() FROM job", jobs, Nil), SnapshotQuery("SELECT count() FROM jobs", jobs :+ SnapshotTable("sources", "source", ""), Nil),
      SnapshotQuery("SELECT count() FROM jobs", List(Jobs, Jobs), Nil), SnapshotQuery("SELECT count() FROM control", List(SnapshotTable("control", "job", "")), Nil),
      SnapshotQuery("SELECT count() FROM snapshot_x", List(SnapshotTable("snapshot_x", "job", "")), Nil), SnapshotQuery("SELECT count() FROM jobs", List(SnapshotTable("jobs", "commit", "")), Nil),
      SnapshotQuery("SELECT count() FROM jobs WHERE n1 = {snapshot_head:UInt64}", jobs, List("snapshot_head" -> Parameter.Whole(1))),
      SnapshotQuery("SELECT count() FROM jobs WHERE n1 = {a:Int64}", jobs, List("a" -> Parameter.Whole(1), "a" -> Parameter.Whole(2))),
      SnapshotQuery("WITH 1 AS one SELECT count() FROM jobs", jobs, Nil), SnapshotQuery("selection FROM jobs", jobs, Nil), SnapshotQuery("SELECT 'lone \ud83d' FROM jobs", jobs, Nil),
      // The parameters under which the engine's own checks take their messages, taken by a substitution.
      SnapshotQuery("SELECT throwIf(count() = 0, {snapshot_expired:String}) FROM jobs", jobs, Nil), SnapshotQuery("SELECT throwIf(count() = 0, {\n snapshot_collected : String }) FROM jobs", jobs, Nil))
      .foreach(query => intercept[IllegalArgumentException](query.validate()))
    SnapshotQuery("  select count() FROM jobs", jobs, List("least" -> Parameter.Whole(1))).validate()
    // Those names where they are a text of the statement's own, and no parameter: a literal, an alias, the spelling of a substitution in a literal.
    List("SELECT 'snapshot_expired' FROM jobs", "SELECT count() AS snapshot_collected FROM jobs", "SELECT '{snapshot_expired:String}' FROM jobs").foreach(SnapshotQuery(_, jobs, Nil).validate())
  }

  // What a parameter is in a statement: a substitution as the server's lexer reads one, and not its name. Each text
  // here was sent to 26.10.4.207 with the parameter set (probes p03 and p04 of X9-2's repair round, which have the
  // answers): the first list took the parameter's value, the second answered a text of the statement's own, the
  // third the server refused as no statement.
  test("a statement's text takes a parameter by a substitution, in every spelling of one that the server reads and nowhere else: not in a literal, a quoted identifier, a comment or a heredoc, as the server ends each; and not by the name alone") {
    val S = "{snapshot_expired:String}"
    def takes(text: String): Boolean = Substitutions.takes(text, Set("snapshot_expired", "snapshot_collected"))
    val taken = List(s"SELECT $S AS v", "SELECT {\u00a0snapshot_expired\u00a0:\u00a0String} AS v", "SELECT {\u2003snapshot_expired:String} AS v", "SELECT {\u200bsnapshot_expired:String} AS v",
      "SELECT {\ufeffsnapshot_expired:String} AS v", "SELECT {\f\u000bsnapshot_expired:String} AS v", "SELECT {/* c */snapshot_expired/* d */:String} AS v", "SELECT {/* /* n */ */snapshot_expired:String} AS v",
      "SELECT {/* } */snapshot_expired:String} AS v", "SELECT {-- c\nsnapshot_expired -- d\n:String} AS v", "SELECT {// c\nsnapshot_expired:String} AS v", "SELECT {# c\nsnapshot_expired:String} AS v",
      "SELECT {#! c\nsnapshot_expired:String} AS v", "SELECT 1 AS {snapshot_expired:Identifier}", "SELECT {\n snapshot_expired\n:\nString\n} AS v", "SELECT {snapshot_collected:String} AS v",
      // After what ends where the server ends it.
      s"SELECT 'a\\\\', $S AS v", s"SELECT 'a''', $S AS v", s"SELECT '-- /* ' AS w, $S AS v", s"SELECT 1 AS \"a' b\", $S AS v, 'c' AS w", s"SELECT \u2018 ' \u2019 AS w, $S AS v, \u2018 ' \u2019 AS x",
      s"SELECT 1 AS \u201c ' \u201d, $S AS v, 2 AS \u201c '' \u201d", s"SELECT 1 AS w --$S\n, $S AS v", s"SELECT 1 AS w -- '\n, $S AS v -- '\n", s"SELECT 1 AS w // '\n, $S AS v // '\n",
      s"SELECT 1 AS w # '\n, $S AS v # '\n", s"SELECT 1 AS w #! '\n, $S AS v #! '\n", s"SELECT 1 AS w /* ' */, $S AS v /* ' */", s"SELECT 1 AS w /* /* */ */, $S AS v", s"SELECT 1 AS w -- /*\n, $S AS v -- */\n",
      s"SELECT $$x$$ ' $$x$$ AS w, $S AS v, $$x$$ ' $$x$$ AS y", s"SELECT $$x$$ AS w, $S AS v", s"SELECT 1 AS a$$x$$, $S AS v, 2 AS b$$x$$", s"SELECT map('a', 1) AS w, $S AS v", s"SELECT '$S' AS w, $S AS v")
    val own = List("SELECT 'snapshot_expired' AS v", "SELECT count() AS snapshot_expired", "SELECT 1 AS v -- snapshot_collected", s"SELECT '$S' AS v", s"SELECT 'it''s \\' $S' AS v",
      s"SELECT 'a\\' $S' AS v", s"SELECT 'a'' $S' AS v", s"SELECT 1 AS \"$S\"", s"SELECT 1 AS `$S`", s"SELECT 1 AS \"a\\\" $S\"", s"SELECT 1 AS \"a\"\" $S\"", s"SELECT 1 AS `a\\` $S`", s"SELECT 1 AS `a`` $S`",
      s"SELECT \u2018 ' $S \u2019 AS v", s"SELECT 1 AS \u201c ' $S \u201d", s"SELECT 1 AS v /* $S */", s"SELECT 1 AS v -- $S\n", s"SELECT 1 AS w /* /* */ $S */, 2 AS v", s"SELECT 1 AS w -- c\r, $S AS v",
      s"SELECT $$x$$$S$$x$$ AS v", s"SELECT $$$$$S$$$$ AS v",
      // A brace and the name without the colon are no substitution: the server refuses the statement, which is the adapter's to send.
      "SELECT {snapshot_expired} AS v", "SELECT {#c\nsnapshot_expired:String} AS v", s"SELECT 1 AS w, $$'$S'$$ AS v")
    // No statement for the server, and spelled: not sent by the engine either.
    val refused = List(s"SELECT $S AS v, 'x", s"SELECT $S AS v /* x", s"SELECT 1 AS w #'\n, $S AS v", s"SELECT $$a b$$ $S $$a b$$ AS v", "SELECT {snapshot_expired: 1} AS v", s"SELECT 'x AS w, '$S' AS v, 'y")
    assertEquals((taken.filterNot(takes), own.filter(takes), refused.filterNot(takes)), (Nil, Nil, Nil))
    // Each name by itself, and a name that only begins or ends with one.
    assertEquals((Substitutions.takes(s"SELECT $S", Set("snapshot_collected")), Substitutions.takes("SELECT {snapshot_expired_at:String}, {my_snapshot_expired:String}, {snapshot_expired$:String}", Set("snapshot_expired")),
      Substitutions.takes(s"SELECT $S", Set.empty)), (false, false, false))
  }

  test("a snapshot statement on the wire: its tables as common table expressions, the engine's parameters beside its own, the unit's rows as external tables, read-only") {
    val at = Snapshot(7, 1000, 0, 61000)
    val query = SnapshotQuery("SELECT count() AS c FROM mine, sources WHERE n1 > {least:Int64}", List(SnapshotTable("mine", "job", "t/"), SnapshotTable("sources", "source", "")), List("least" -> Parameter.Whole(3)))
    val own = Vector[Change](Change.Put(job("t/1", "queued", 1, 0)), Change.Delete("job", "t/2"))
    val statement = Statements.select(at, query, kind => if (kind == "job") own else Vector.empty)
    def state(index: Int, versions: String): String =
      "(SELECT key, newest.1 AS body, newest.2 AS s1, newest.3 AS s2, newest.4 AS n1, newest.5 AS n2, newest.6 AS t1, newest.7 AS a1, newest.8 AS a2 " +
        s"FROM (SELECT key, argMax((body, s1, s2, n1, n2, t1, a1, a2, deleted), seq) AS newest FROM ($versions) GROUP BY key) WHERE newest.9 = 0)"
    def committed(index: Int): String = "SELECT seq, key, deleted, body, s1, s2, n1, n2, toUnixTimestamp64Micro(t1) AS t1, a1, a2 FROM control " +
      s"WHERE kind = {snapshot_kind_$index:String} AND startsWith(key, {snapshot_prefix_$index:String}) AND seq <= {snapshot_head:UInt64} " +
      "AND (SELECT throwIf(now64(3) > fromUnixTimestamp64Milli({snapshot_deadline:Int64}), {snapshot_expired:String})) = 0"
    assertEquals(statement.text, "WITH mine AS " + state(0, committed(0) + " UNION ALL SELECT seq, key, deleted, body, s1, s2, n1, n2, t1, a1, a2 FROM snapshot_own_0 WHERE startsWith(key, {snapshot_prefix_0:String})") +
      ", sources AS " + state(1, committed(1)) + " SELECT count() AS c FROM mine, sources WHERE n1 > {least:Int64} FORMAT JSONEachRow")
    assertEquals(statement.parameters, List("least" -> Parameter.Whole(3), "snapshot_kind_0" -> Parameter.Text("job"), "snapshot_prefix_0" -> Parameter.Text("t/"),
      "snapshot_kind_1" -> Parameter.Text("source"), "snapshot_prefix_1" -> Parameter.Text(""), "snapshot_head" -> Parameter.Whole(7), "snapshot_deadline" -> Parameter.Whole(61000)))
    assertEquals(statement.settings, List("readonly" -> "2", "apply_mutations_on_fly" -> "0", "input_format_json_max_object_size" -> "536870912"))
    val Payload.Tables(List(external)) = statement.payload: @unchecked
    assertEquals((external.name, external.structure, new String(external.lines, java.nio.charset.StandardCharsets.UTF_8).linesIterator.size), ("snapshot_own_0", Rows.OverlayStructure, 2))
  }

  store.test("a declared table of several prefixes is one table, read by one statement: the rows under any of its prefixes, each once, with the unit's own rows") { db =>
    val wire = new RecordingWire(db.wire())
    val listing = "SELECT key, n1 FROM jobs ORDER BY key"
    def list(unit: ReadView, table: SnapshotTable): Vector[(String, Long)] = unit.select(SnapshotQuery(listing, List(table), Nil))(row => row.text("key") -> row.whole("n1"))
    // Two prefixes, one of them inside the other, and one that no key has.
    val several = SnapshotTable.under("jobs", "job", List("t/", "u/", "t/2", "none/"))
    run(Engines.over(db, Engines.Units, wire, Pace.system).use { engine =>
      for {
        _ <- seed(engine)
        _ <- engine.write(_.put(job("v/6", "queued", 6, 10, "x")))
        read <- engine.read { unit =>
          val sent = wire.requests.size
          (list(unit, several), wire.requests.size - sent, list(unit, SnapshotTable("jobs", "job", "t/")) ++ list(unit, SnapshotTable("jobs", "job", "u/")), list(unit, Jobs).map(_._1))
        }
        own <- engine.write { unit => unit.put(job("u/7", "queued", 8, 10, "x")); unit.delete("job", "t/2"); unit.put(job("w/8", "queued", 2, 10, "x")); list(unit, several) }
      } yield {
        // One statement, and the floor's after it, as after every statement of an adapter.
        assertEquals(read, (Vector("t/1" -> 1L, "t/2" -> 3L, "t/4" -> 7L, "u/5" -> 4L), 2, Vector("t/1" -> 1L, "t/2" -> 3L, "t/4" -> 7L, "u/5" -> 4L), Vector("t/1", "t/2", "t/4", "u/5", "v/6")))
        assertEquals(own, Vector("t/1" -> 1L, "t/4" -> 7L, "u/5" -> 4L, "u/7" -> 8L))
        assertEquals(several, SnapshotTable("jobs", "job", "t/", List("u/", "t/2", "none/")))
        intercept[IllegalArgumentException](SnapshotTable.under("jobs", "job", Nil))
        intercept[IllegalArgumentException](SnapshotQuery(listing, List(SnapshotTable.under("jobs", "job", List.fill(129)("p/"))), Nil).validate())
      }
    })
  }

  // Real time against the server's clock: the statement's bound is the adapter's, given short with the statement.
  store.test("a statement with a time bound of its own is ended by the server at that bound and not before, and fails unit-too-long: the unit does not commit; within its bound it answers") { db =>
    // A scan without an end, in a scalar subquery of a statement that reads its declared table.
    val endless = "SELECT (SELECT count() FROM system.numbers WHERE sipHash64(number) = 1) AS found, count() AS jobs FROM jobs"
    val counted = SnapshotQuery("SELECT count() AS jobs FROM jobs", List(Jobs), Nil, Some(1.second))
    run(Engines.engine(db, Engines.Units).use { engine =>
      for {
        _ <- seed(engine)
        within <- engine.read(_.select(counted)(_.whole("jobs")))
        started <- IO.monotonic
        ended <- Engines.code(engine.write { unit =>
          try unit.select(SnapshotQuery(endless, List(Jobs), Nil, Some(1.second)))(_.whole("jobs")) catch { case scala.util.control.NonFatal(_) => Vector.empty }
          unit.put(job("t/9", "queued", 1, 1, "x"))
        })
        took <- IO.monotonic.map(_ - started)
        after <- engine.read(unit => (unit.head, unit.get("job", "t/9")))
      } yield {
        assertEquals((within, ended, after), (Vector(4L), Left("unit-too-long"), (2L, None)))
        assert(took >= 1.second, s"ended after $took, before its bound")
        List(0.seconds, 1500.micros, 2.hours).foreach(bound => intercept[IllegalArgumentException](counted.copy(within = Some(bound)).validate()))
      }
    })
  }

  // Real time against the server's clock and the client's wait: both bounds are given short, the client's wait through
  // the engine's configuration (production's is asserted by UnitMachineSuite, "the production bounds") and the
  // statement's with the statement.
  store.test("in an engine whose client waits three seconds, a statement bounded at two is ended by the server while the client still waits, and fails unit-too-long as its bound promises; a bound of three seconds, at which the server and the client would give up together, is refused before anything is sent") { db =>
    val endless = "SELECT (SELECT count() FROM system.numbers WHERE sipHash64(number) = 1) AS found, count() AS jobs FROM jobs"
    val wire = new RecordingWire(db.wire())
    val waitingThree = Engines.config(db, Engines.Units).copy(statements = StatementLimits(20, 3.seconds))
    run((Engines.engine(db, Engines.Units), ClickHouseEngine.over(wire, waitingThree, Pace.system)).tupled.use { (seeding, engine) =>
      for {
        _ <- seed(seeding)
        refused <- engine.read { unit =>
          val sent = wire.requests.size
          val messages = List(3.seconds, 2001.millis).map(bound => intercept[IllegalArgumentException](unit.select(SnapshotQuery(endless, List(Jobs), Nil, Some(bound)))(_.whole("jobs"))).getMessage)
          // Nothing went out for them, and the unit goes on.
          (messages.distinct, wire.requests.size - sent, unit.select(SnapshotQuery("SELECT count() AS jobs FROM jobs", List(Jobs), Nil, Some(2.seconds)))(_.whole("jobs")))
        }
        started <- IO.monotonic
        ended <- Engines.code(engine.read(_.select(SnapshotQuery(endless, List(Jobs), Nil, Some(2.seconds)))(_.whole("jobs"))))
        took <- IO.monotonic.map(_ - started)
      } yield {
        assertEquals(refused, (List("requirement failed: a statement's own bound is at most the engine's bound for a statement, 2 s"), 0, Vector(4L)))
        assertEquals(ended, Left("unit-too-long"), s"after $took")
        assert(took >= 2.seconds, s"ended after $took, before its bound")
      }
    })
  }
}
