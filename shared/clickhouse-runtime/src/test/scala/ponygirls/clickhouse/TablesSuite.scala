package ponygirls.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import java.util.concurrent.CountDownLatch

/** The tables an engine starts on (the independent review's finding 4): an engine refuses `control`, `incarnation` and
  * a declared staged table that are not what its own statements make, before any unit, and opens on those that are.
  * Each wrong table is made by hand, as the server's administrator, from the engine's statement with one thing
  * changed. */
final class TablesSuite extends ServerSuite {
  import Engines.{row, await}

  private def headers(db: TestDatabase): Vector[(Long, Long)] =
    db.rows("SELECT seq, prev FROM control WHERE kind = 'commit' ORDER BY seq, commit_id").map(r => (r.whole("seq"), r.whole("prev")))
  private def code(started: Either[Throwable, Any]): Either[Option[String], String] = started.map(_ => "started").left.map(Engines.storeCode)
  private val Refused = Left(Some("store-layout"))
  private def control(db: TestDatabase): String = ControlTable.control(db.name, Engines.Units.duration.toSeconds.toInt)
  /** The engine's statement with one text of it replaced: a table that differs from the engine's in that. */
  private def otherwise(statement: String, from: String, to: String): String = {
    assert(statement.contains(from), s"the statement does not hold `$from`")
    statement.replace(from, to)
  }
  private val Chunks = StagedTable("chunks", List(StagedColumn.Text("chunk_id"), StagedColumn.SearchableText("body"), StagedColumn.Vector("embedding", 2)))

  store.test("an engine does not start on a `control` whose deduplication window is 0, on which two writers at one head would both land") { db =>
    db.command(ControlTable.incarnation)
    db.command(otherwise(control(db), "non_replicated_deduplication_window = 100000", "non_replicated_deduplication_window = 0"))
    val (read, committed) = (new CountDownLatch(1), new CountDownLatch(1))
    // What follows the start is what the table lets happen, and runs only if both engines start.
    val started = run((Engines.engine(db, Engines.Units), Engines.engine(db, Engines.Units)).tupled.use { (first, second) =>
      for {
        other <- Engines.code(second.write { unit => read.countDown(); await(committed); unit.put(row("item", "a", "of the second, read at " + unit.head)) }).start
        _ <- IO.blocking(await(read))
        one <- Engines.code(first.write(_.put(row("item", "a", "of the first"))))
        _ <- IO(committed.countDown())
        two <- other.joinWithNever
      } yield s"the first writer: $one, the second, at the same head: $two"
    }.attempt)
    assertEquals((started.left.map(Engines.storeCode), headers(db)), (Refused, Vector.empty), "the engines started, and the blocks of two writers at one head are both in slot 1")
  }

  store.test("an engine does not start on a partitioned `control`, on which one unit would be several parts") { db =>
    db.command(ControlTable.incarnation)
    db.command(otherwise(control(db), "ENGINE = MergeTree ORDER BY", "ENGINE = MergeTree PARTITION BY kind ORDER BY"))
    val started = run(Engines.engine(db, Engines.Units).use(_.write(_.put(row("item", "a", "one unit")))).attempt)
    val parts = db.rows("SELECT uniqExact(_part) AS parts FROM control WHERE seq = 1").head.whole("parts")
    assertEquals((code(started), parts), (Refused, 0L), "the engine started and wrote the header and the row of one unit as that many parts")
  }

  store.test("an engine does not start on a staged table that does not sync its parts, where an acknowledged row could be lost under a durable row that names it") { db =>
    db.command(otherwise(Chunks.create, ", fsync_after_insert = 1, fsync_part_directory = 1", ""))
    val started = run(Engines.engine(db, Engines.Units).use { engine =>
      engine.createTables(List(Chunks)) *> engine.staging { staging =>
        val stage = staging.open(Chunks, "namespace", "source")
        stage.insert(List(StagedRow(0, List(StagedValue.Text("c"), StagedValue.Text("staged without a sync"), StagedValue.Vector(Vector(1f, 2f))))))
        stage.rows
      }
    }.attempt)
    val staged = db.rows("SELECT count() AS rows FROM chunks").head.whole("rows")
    assertEquals((code(started), staged), (Refused, 0L), "the engine started and staged that many acknowledged rows in the table")
  }

  /** The statements of `main` at 86bb2894, as text: a store that an engine of that release laid out, before the
    * tables were verified, before collection, and before the server checked the head: its `control` has no
    * `follows_head`. */
  private def laidOutBefore(db: TestDatabase): Unit = {
    db.command("CREATE TABLE IF NOT EXISTS incarnation(session String, ok UInt8) ENGINE = Join(ANY, LEFT, session) SETTINGS persistent = 0")
    db.command(s"""CREATE TABLE IF NOT EXISTS control(
                  |  seq UInt64, kind LowCardinality(String), key String, deleted UInt8, body String,
                  |  s1 String, s2 String, n1 Int64, n2 Int64, t1 DateTime64(6), a1 Array(String), a2 Array(String),
                  |  commit_id String, prev UInt64, void UInt8, writer String, issued_at DateTime64(3), valid_until DateTime64(3),
                  |  CONSTRAINT registered CHECK joinGet('${db.name}.incarnation', 'ok', writer) = 1,
                  |  CONSTRAINT not_stale CHECK issued_at >= now64(3) - INTERVAL 60 SECOND,
                  |  CONSTRAINT lease CHECK valid_until >= now64(3))
                  |ENGINE = MergeTree ORDER BY (kind, key, seq)
                  |SETTINGS non_replicated_deduplication_window = 100000, fsync_after_insert = 1, fsync_part_directory = 1,
                  |         enable_block_number_column = 1, enable_block_offset_column = 1""".stripMargin)
    db.command("CREATE TABLE IF NOT EXISTS chunks(namespace String, source String, stage String, ordinal UInt32, chunk_id String, body String, embedding Array(Float32), " +
      "INDEX body_text body TYPE text(tokenizer = splitByNonAlpha, preprocessor = lower(body)), CONSTRAINT dimension CHECK length(embedding) = 2) " +
      "ENGINE = MergeTree ORDER BY (namespace, source, stage, ordinal) SETTINGS non_replicated_deduplication_window = 10000, fsync_after_insert = 1, fsync_part_directory = 1")
  }

  // The owner's decision with the server's check of the head: no upgrade is built, and a store laid out before is
  // made again. (The engine started on such a store, on which nothing but the token of a slot kept a block out
  // that the head had passed.)
  store.test("an engine does not start on a store laid out before the server checked the head, whose `control` has no `follows_head`, also once an administrator added the constraint, which then stands after `lease`; with `control` made again by the start it starts, again and beside another engine") { db =>
    laidOutBefore(db)
    assertEquals(start(db, List(Chunks)), Refused)
    db.command(s"ALTER TABLE control ADD CONSTRAINT ${ControlTable.FollowsHead} CHECK ${ControlTable.followsHead(db.name)}")
    assertEquals(start(db, List(Chunks)), Refused)
    db.command("DROP TABLE control SYNC")
    val heads = run((Engines.engine(db, Engines.Units), Engines.engine(db, Engines.Units)).tupled.use { (first, second) =>
      for {
        _ <- first.createTables(List(Chunks)) *> first.createTables(List(Chunks)) *> second.createTables(List(Chunks))
        one <- first.write { unit => unit.put(row("item", "a", "of the first")); unit.head }
        two <- second.write { unit => unit.put(row("item", "a", "of the second")); unit.head }
      } yield (one, two)
    })
    assertEquals((heads, headers(db)), ((0L, 1L), Vector((1L, 0L), (2L, 1L))))
  }

  /** A fresh engine with production's bounds over the store: what its start says. */
  private def start(db: TestDatabase, staged: List[StagedTable] = Nil, units: UnitLimits = Engines.Units): Either[Option[String], String] =
    code(run(ClickHouseEngine.resource(Engines.config(db, units)).use(_.createTables(staged)).attempt))
  private def remade(db: TestDatabase, table: String, statement: String): Unit = {
    db.command(s"DROP TABLE IF EXISTS $table SYNC")
    db.command(statement)
  }

  store.test("every setting the protocol relies on is verified with its value, and so are the engine, the keys, the columns and the constraints: a `control` that differs in one of them refuses the start") { db =>
    db.command(ControlTable.incarnation)
    val own = control(db)
    val wrong = List(
      "a window of 99 999 blocks" -> otherwise(own, "non_replicated_deduplication_window = 100000", "non_replicated_deduplication_window = 99999"),
      "no window" -> otherwise(own, "non_replicated_deduplication_window = 100000, ", ""),
      "parts that are not synced" -> otherwise(own, "fsync_after_insert = 1", "fsync_after_insert = 0"),
      "no fsync_after_insert" -> otherwise(own, "fsync_after_insert = 1, ", ""),
      "a part directory that is not synced" -> otherwise(own, "fsync_part_directory = 1", "fsync_part_directory = 0"),
      "no fsync_part_directory" -> otherwise(own, " fsync_part_directory = 1,", ""),
      "no block numbers" -> otherwise(own, "enable_block_number_column = 1", "enable_block_number_column = 0"),
      "no block offsets" -> otherwise(own, ", enable_block_offset_column = 1", ""),
      "a setting the engine does not make" -> (own + ", merge_with_ttl_timeout = 3600"),
      "another engine" -> otherwise(own, "ENGINE = MergeTree ORDER BY", "ENGINE = ReplacingMergeTree ORDER BY"),
      "another sorting key" -> otherwise(own, "ORDER BY (kind, key, seq)", "ORDER BY (kind, seq, key)"),
      "a primary key of its own" -> otherwise(own, "ORDER BY (kind, key, seq)", "PRIMARY KEY (kind, key) ORDER BY (kind, key, seq)"),
      "a sampling key" -> otherwise(own, "ORDER BY (kind, key, seq)", "ORDER BY (kind, key, seq) SAMPLE BY seq"),
      "a TTL" -> otherwise(own, "ORDER BY (kind, key, seq)", "ORDER BY (kind, key, seq) TTL toDateTime(t1) + INTERVAL 1 YEAR"),
      "a column of another type" -> otherwise(own, "prev UInt64", "prev Int64"),
      "a column with a default" -> otherwise(own, "void UInt8", "void UInt8 DEFAULT 0"),
      "a column more" -> otherwise(own, "seq UInt64,", "seq UInt64, extra String,"),
      "a column less" -> otherwise(own, " a2 Array(String),", ""),
      "columns in another order" -> otherwise(own, "n1 Int64, n2 Int64", "n2 Int64, n1 Int64"),
      "no `registered`" -> otherwise(own, s"CONSTRAINT registered CHECK joinGet('${db.name}.incarnation', 'ok', writer) = 1,", ""),
      "`registered` over another table" -> otherwise(own, s"joinGet('${db.name}.incarnation'", "joinGet('default.incarnation'"),
      "no `follows_head`" -> otherwise(own, s"\n  CONSTRAINT follows_head CHECK ${ControlTable.followsHead(db.name)},", ""),
      "a `follows_head` that judges every row" -> otherwise(own, "CHECK kind != 'commit' OR prev IN", "CHECK prev IN"),
      "a `follows_head` over every header" -> otherwise(own, " ORDER BY key DESC LIMIT 1))", "))"),
      "a `follows_head` over another table" -> otherwise(own, s"FROM ${db.name}.control WHERE", "FROM default.control WHERE"),
      "a `follows_head` after the bounds against the clock" -> otherwise(otherwise(own, s"\n  CONSTRAINT follows_head CHECK ${ControlTable.followsHead(db.name)},", ""),
        "CONSTRAINT lease CHECK valid_until >= now64(3))", s"CONSTRAINT lease CHECK valid_until >= now64(3),\n  CONSTRAINT follows_head CHECK ${ControlTable.followsHead(db.name)})"),
      "no `lease`" -> otherwise(own, ",\n  CONSTRAINT lease CHECK valid_until >= now64(3))", ")"),
      "a `lease` that holds for a second longer" -> otherwise(own, "valid_until >= now64(3))", "valid_until >= now64(3) - INTERVAL 1 SECOND)"),
      "a `not_stale` on another clock" -> otherwise(own, "issued_at >= now64(3) - INTERVAL 60 SECOND", "issued_at >= now64(6) - INTERVAL 60 SECOND"),
      "a `not_stale` of a longer unit" -> otherwise(own, "INTERVAL 60 SECOND", "INTERVAL 1 MINUTE"),
      "a `not_stale` shorter than the engine's unit" -> otherwise(own, "INTERVAL 60 SECOND", "INTERVAL 59 SECOND"),
      "a `not_stale` of two minutes" -> otherwise(own, "INTERVAL 60 SECOND", "INTERVAL 120 SECOND"),
      "a `not_stale` of an hour" -> otherwise(own, "INTERVAL 60 SECOND", "INTERVAL 3600 SECOND"),
      "a `not_stale` beyond an hour" -> otherwise(own, "INTERVAL 60 SECOND", "INTERVAL 3601 SECOND"),
      "a constraint more" -> otherwise(own, "CONSTRAINT lease CHECK", "CONSTRAINT extra CHECK seq > 0, CONSTRAINT lease CHECK"),
      "an index more" -> otherwise(own, "CONSTRAINT lease CHECK", "INDEX extra body TYPE minmax, CONSTRAINT lease CHECK"),
      "a view of that name" -> "CREATE VIEW control AS SELECT 1 AS seq")
    val started = wrong.map { (what, statement) =>
      db.command("DROP TABLE IF EXISTS control SYNC")
      try db.command(statement.replace("CREATE TABLE IF NOT EXISTS control", "CREATE TABLE control"))
      catch { case refused: AssertionError => throw new AssertionError(s"$what: ${refused.getMessage}") }
      what -> start(db)
    }
    assertEquals(started, wrong.map((what, _) => what -> Refused))
    // And the engine's own statement again, after all of them: it starts and commits.
    remade(db, "control", own)
    assertEquals(start(db), Right("started"))
  }

  store.test("the bound of `not_stale` is the engine's unit duration, or production's 60 s under an engine of shorter units: a start beside production's table is admitted, and no engine starts on a bound it did not ask for") { db =>
    val long = Engines.Units
    val short = Engines.Units.copy(duration = scala.concurrent.duration.Duration(2, "s"))
    assertEquals((start(db, units = long), start(db, units = short), start(db, units = long)), (Right("started"), Right("started"), Right("started")))
    db.command("DROP TABLE control SYNC")
    assertEquals((start(db, units = short), start(db, units = long), start(db, units = short)), (Right("started"), Refused, Right("started")))
    // A bound between the two, and one above production's: neither engine's own, and not production's.
    val refused = List(30, 61, 3600).map { seconds =>
      remade(db, "control", otherwise(control(db), "INTERVAL 60 SECOND", s"INTERVAL $seconds SECOND"))
      seconds -> (start(db, units = short), start(db, units = long))
    }
    assertEquals(refused, List(30, 61, 3600).map(_ -> (Refused, Refused)))
    assertEquals(ControlTable.StaleSeconds, 60)
  }

  store.test("a table brought to the engine's settings by ALTER is the engine's: the settings of a definition are compared by name and value, in whatever order the server keeps them") { db =>
    db.command(otherwise(Chunks.create, ", fsync_after_insert = 1, fsync_part_directory = 1", ""))
    db.command(ControlTable.incarnation)
    db.command(otherwise(control(db), "non_replicated_deduplication_window = 100000, fsync_after_insert = 1,", "fsync_after_insert = 0,"))
    val before = (start(db), start(db, List(Chunks)))
    db.command("ALTER TABLE control MODIFY SETTING fsync_after_insert = 1, non_replicated_deduplication_window = 100000")
    val half = (start(db), start(db, List(Chunks)))
    db.command(s"ALTER TABLE ${Chunks.name} MODIFY SETTING fsync_after_insert = 1, fsync_part_directory = 1")
    val after = start(db, List(Chunks))
    assertEquals((before, half, after), ((Refused, Refused), (Right("started"), Refused), Right("started")))
    val kept = db.rows(s"SELECT name, engine_full FROM system.tables WHERE database = currentDatabase() AND name IN ('control', '${Chunks.name}') ORDER BY name").map(_.text("engine_full").replaceFirst(".* SETTINGS ", ""))
    // The server keeps an altered setting where it was and appends a new one: the order differs from that of the engine's statement.
    assert(kept.exists(_.matches(".*index_granularity = [0-9]+, .*")), s"the server keeps the settings in the statement's order after all: $kept")
  }

  store.test("a unit does not wait for a start's read of other tables' definitions: while that read is in flight, a unit of an engine that has verified its two tables opens, commits and ends, and the engine closes") { db =>
    val (held, release) = (new CountDownLatch(1), new CountDownLatch(1))
    val inner = db.wire()
    // The read of the staged table's definition waits; every other statement travels.
    val wire: Wire = request => {
      if (new String(request.body, java.nio.charset.StandardCharsets.UTF_8).startsWith("SELECT groupArray(name) AS names") && request.query.contains("param_t0" -> Chunks.name)) {
        held.countDown()
        await(release)
      }
      inner.send(request)
    }
    import scala.concurrent.duration.*
    val ended = run((for {
      allocated <- ClickHouseEngine.over(wire, Engines.config(db, Engines.Units), Pace.system).allocated
      (engine, close) = allocated
      _ <- engine.createTables(Nil)
      declaring <- engine.createTables(List(Chunks)).start
      _ <- IO.blocking(await(held))
      written <- engine.write { unit => unit.put(row("item", "a", "beside a start's read")); unit.head }.timeout(8.seconds).attempt
      read <- engine.read(_.get("item", "a").map(_.body)).timeout(8.seconds).attempt
      closed <- close.timeout(8.seconds).attempt
      waiting <- IO(release.getCount)
      _ <- IO(release.countDown())
      declared <- declaring.joinWithNever.attempt
    } yield (written.left.map(_.getClass.getSimpleName), read.left.map(_.getClass.getSimpleName), closed.left.map(_.getClass.getSimpleName), waiting, declared.isRight)).guarantee(IO(release.countDown())))
    assertEquals(ended, (Right(0L), Right(Some("beside a start's read")), Right(()), 1L, true), "a unit, or the engine's close, waited for the read of a staged table's definition")
  }

  store.test("an `incarnation` that keeps its registrations over a restart, or is of another engine or other columns, refuses the start; so does a staged table that differs from its declaration") { db =>
    val registrations = List(
      "persistent" -> otherwise(ControlTable.incarnation, "persistent = 0", "persistent = 1"),
      "persistent by default" -> otherwise(ControlTable.incarnation, " SETTINGS persistent = 0", ""),
      "a table that is no join" -> otherwise(ControlTable.incarnation, "ENGINE = Join(ANY, LEFT, session) SETTINGS persistent = 0", "ENGINE = Memory"),
      "a join of another strictness" -> otherwise(ControlTable.incarnation, "Join(ANY, LEFT, session)", "Join(ALL, LEFT, session)"),
      "another type" -> otherwise(ControlTable.incarnation, "ok UInt8", "ok UInt16"))
    // `control` names `incarnation` in a constraint, so it goes first; the start makes it again where the server lets it.
    val refusedRegistrations = registrations.map { (what, statement) =>
      db.command("DROP TABLE IF EXISTS control SYNC")
      remade(db, "incarnation", statement)
      what -> start(db)
    }
    db.command("DROP TABLE IF EXISTS control SYNC")
    remade(db, "incarnation", ControlTable.incarnation)
    val staged = List(
      "a window of its own" -> otherwise(Chunks.create, "non_replicated_deduplication_window = 10000", "non_replicated_deduplication_window = 100"),
      "no sync of a part" -> otherwise(Chunks.create, "fsync_after_insert = 1", "fsync_after_insert = 0"),
      "no sync of the directory" -> otherwise(Chunks.create, ", fsync_part_directory = 1", ""),
      "a partition key" -> otherwise(Chunks.create, "ENGINE = MergeTree ORDER BY", "ENGINE = MergeTree PARTITION BY namespace ORDER BY"),
      "another sorting key" -> otherwise(Chunks.create, "ORDER BY (namespace, source, stage, ordinal)", "ORDER BY (source, stage, ordinal)"),
      "another dimension" -> otherwise(Chunks.create, "length(embedding) = 2", "length(embedding) = 3"),
      "no text index" -> otherwise(Chunks.create, "INDEX body_text body TYPE text(tokenizer = splitByNonAlpha, preprocessor = lower(body)), ", ""),
      "a column less" -> otherwise(Chunks.create, "chunk_id String, ", ""))
    val refusedStaged = staged.map { (what, statement) => remade(db, Chunks.name, statement); what -> start(db, List(Chunks)) }
    // A staged table is verified where it is declared: a start that does not declare this one does not read it.
    val undeclared = start(db)
    remade(db, Chunks.name, Chunks.create)
    // A declaration of other columns under the name of a table that is there.
    val redeclared = start(db, List(StagedTable(Chunks.name, List(StagedColumn.Text("body")))))
    assertEquals((refusedRegistrations, refusedStaged), (registrations.map((what, _) => what -> Refused), staged.map((what, _) => what -> Refused)))
    assertEquals((undeclared, redeclared, start(db, List(Chunks))), (Right("started"), Refused, Right("started")))
  }

  store.test("a table is verified once by an engine, by one statement after the tables' own; a start that declares a staged table anew reads that one; a second start of the same tables sends their statements and no more") { db =>
    val wire = new RecordingWire(db.wire())
    def texts(from: Int): List[String] = wire.requests.drop(from).map { request =>
      val text = new String(request.body, java.nio.charset.StandardCharsets.UTF_8)
      if (text.startsWith("CREATE")) text.takeWhile(_ != '(').trim else text.take(32)
    }
    val Created = "CREATE TABLE IF NOT EXISTS"
    val Read = "SELECT groupArray(name) AS names"
    // The last statement of every `createTables`: what collection recorded in the store (the recorded floor).
    val Floor = "SELECT groupArray(n1) AS floors,"
    run(ClickHouseEngine.over(wire, Engines.config(db, Engines.Units), Pace.system).use { engine =>
      for {
        _ <- engine.createTables(Nil)
        first <- IO(wire.requests.size)
        _ <- engine.createTables(List(Chunks))
        second <- IO(wire.requests.size)
        _ <- engine.createTables(List(Chunks)) *> engine.createTables(Nil)
        third <- IO(wire.requests.size)
        _ <- engine.write(_.put(row("item", "a", "after the start"))) *> engine.read(_.get("item", "a"))
      } yield {
        assertEquals(texts(0).take(first), List(s"$Created incarnation", s"$Created control", Read, Floor))
        assertEquals(texts(first).take(second - first), List(s"$Created incarnation", s"$Created control", s"$Created chunks", Read, Floor))
        assertEquals(texts(second).take(third - second), List(s"$Created incarnation", s"$Created control", s"$Created chunks", Floor, s"$Created incarnation", s"$Created control", Floor))
        val read = wire.requests(second - 2)
        assertEquals(read.query.filter((name, _) => name.startsWith("param_") || name.startsWith("show_")),
          List("show_create_query_identifier_quoting_rule" -> "always", "show_create_query_identifier_quoting_style" -> "Backticks",
            "show_table_uuid_in_table_create_query_if_not_nil" -> "0", "param_t0" -> "chunks"))
        assertEquals(texts(third).count(_.startsWith(Read)), 0, "a unit of an engine that verified its tables reads no definition")
      }
    })
  }

  store.test("no session of the server decides how a definition is written: under one that quotes otherwise and writes a table's UUID into it, an engine starts on its own tables and refuses another's as without it") { db =>
    def under(settings: (String, String)*)(staged: List[StagedTable]): Either[Option[String], String] = {
      val wire = new SessionWire(db.wire(), db.name)
      settings.foreach(wire.set(_, _))
      code(run(ClickHouseEngine.over(wire, Engines.config(db, Engines.Units), Pace.system).use(_.createTables(staged)).attempt))
    }
    val sessions = List(
      List("show_create_query_identifier_quoting_rule" -> "'when_necessary'"), List("show_create_query_identifier_quoting_style" -> "'DoubleQuotes'"),
      List("show_table_uuid_in_table_create_query_if_not_nil" -> "1"),
      List("show_create_query_identifier_quoting_rule" -> "'user_display'", "show_create_query_identifier_quoting_style" -> "'DoubleQuotes'", "show_table_uuid_in_table_create_query_if_not_nil" -> "1"))
    assertEquals(sessions.map(settings => under(settings*)(List(Chunks))), sessions.map(_ => Right("started")))
    remade(db, Chunks.name, otherwise(Chunks.create, "fsync_after_insert = 1", "fsync_after_insert = 0"))
    assertEquals(sessions.map(settings => under(settings*)(List(Chunks))), sessions.map(_ => Refused))
  }

  store.test("an engine whose `createTables` was not called verifies its two tables before its first unit, reading or writing, and sends nothing of a unit to tables that are not its own") { db =>
    db.command(ControlTable.incarnation)
    db.command(otherwise(control(db), "non_replicated_deduplication_window = 100000", "non_replicated_deduplication_window = 0"))
    def unstarted[A](work: ClickHouseEngine => IO[A]): (Either[Option[String], String], List[String]) = {
      val wire = new RecordingWire(db.wire())
      val ended = code(run(ClickHouseEngine.over(wire, Engines.config(db, Engines.Units), Pace.system).use(work).attempt))
      ended -> wire.requests.map(request => new String(request.body, java.nio.charset.StandardCharsets.UTF_8).take(32))
    }
    val Read = "SELECT groupArray(name) AS names"
    assertEquals(unstarted(_.write(_.put(row("item", "a", "into a table that is not the engine's")))), (Refused, List(Read)))
    assertEquals(unstarted(_.read(_.get("item", "a"))), (Refused, List(Read)))
    assertEquals(headers(db), Vector.empty)
    remade(db, "control", control(db))
    val (written, sent) = unstarted(engine => engine.write(_.put(row("item", "a", "into the engine's table"))) *> engine.read(_.get("item", "a").map(_.body)))
    assertEquals((written, sent.count(_ == Read), sent.head, headers(db)), (Right("started"), 1, Read, Vector((1L, 0L))))
  }

  store.test("an engine whose `createTables` was not called, on a database without the tables: no layout is refused where none was made, its units fail store-unavailable by the server's own refusal as before, and run once another engine has laid the store out") { db =>
    val wire = new RecordingWire(db.wire())
    def named(from: Int): List[String] = wire.requests.drop(from).map(request => request.query.toMap.getOrElse("query", new String(request.body, java.nio.charset.StandardCharsets.UTF_8)).take(32))
    val Read = "SELECT groupArray(name) AS names"
    run(ClickHouseEngine.over(wire, Engines.config(db, Engines.Units), Pace.system).use { engine =>
      for {
        written <- engine.write(_.put(row("item", "a", "into no table"))).attempt
        read <- engine.read(_.get("item", "a")).attempt
        before <- IO(wire.requests.size)
        _ <- IO.blocking(assertEquals(start(db), Right("started")))
        after <- engine.write { unit => unit.put(row("item", "a", "after another engine's start")); unit.head }
        again <- engine.read(_.get("item", "a").map(_.body))
      } yield {
        def refused(ended: Either[Throwable, Any]): Either[(String, Option[Int]), String] = ended.map(_ => "ran").left.map { case failure: ClickHouseFailure => failure.code -> failure.exception; case other => throw other }
        // The server knows no such table: code 60, as before the tables were verified. It is told from the read of the
        // definitions now: neither the writer's registration nor an opening read is sent to a table that is not verified.
        assertEquals((refused(written), refused(read)), (Left("store-unavailable" -> Some(60)), Left("store-unavailable" -> Some(60))))
        assertEquals(named(0).take(before), List(Read, Read))
        assertEquals((after, again, named(before).count(_ == Read)), (0L, Some("after another engine's start"), 1), "the tables are read once more, found, and known from then on")
      }
    })
  }

  store.test("laidOut answers which of the engine's two tables are there by one statement that makes none, and by one more where incarnation stands alone: neither on a database without them, incarnation alone where a start made the first of the two, both once a start has made them, control alone where incarnation was dropped, and both of a `control` that is not the engine's, which a start then refuses as before; of a database that is not there it fails store-unavailable with the server's code") { db =>
    val wire = new RecordingWire(db.wire())
    def tables: Vector[String] = db.rows("SELECT name FROM system.tables WHERE database = currentDatabase() ORDER BY name").map(_.text("name"))
    val Asked = "SELECT countIf(name = 'control') AS control, countIf(name = 'incarnation') AS incarnation FROM system.tables WHERE database = currentDatabase()"
    // The read of one table's definition, which the question sends where `incarnation` stands alone (the next case).
    val Judged = "SELECT groupArray(name) AS names, groupArray(create_table_query) AS definitions FROM system.tables WHERE database = currentDatabase() AND name IN ({t0:String})"
    def sent: List[String] = wire.requests.map { request =>
      val text = new String(request.body, java.nio.charset.StandardCharsets.UTF_8)
      List(Asked, Judged).find(text.startsWith).getOrElse(text.take(48))
    }
    run(ClickHouseEngine.over(wire, Engines.config(db, Engines.Units), Pace.system).use { engine =>
      for {
        none <- engine.laidOut
        untouched <- IO.blocking(tables)
        _ <- IO.blocking(db.command(ControlTable.incarnation))
        first <- engine.laidOut
        _ <- IO.blocking(assertEquals(start(db), Right("started")))
        both <- engine.laidOut
        // The log without the writers' table, which no statement of the engine leaves, and which the server refuses to
        // leave (its code 630: the constraint of `control` names the table) unless the statement says that a table
        // another depends on may go. The question makes nothing of it.
        _ <- IO.blocking(ServerSuite.done(db.direct.execute(Statement("DROP TABLE incarnation SYNC", Nil, List("check_table_dependencies" -> "0"), Payload.Alone))))
        log <- engine.laidOut
        alone <- IO.blocking(tables)
        _ <- IO.blocking(db.command(ControlTable.incarnation))
        // A table of the name that is not the engine's is there all the same: what it is, a start says.
        _ <- IO.blocking(remade(db, "control", otherwise(control(db), "non_replicated_deduplication_window = 100000", "non_replicated_deduplication_window = 0")))
        another <- engine.laidOut
        after <- IO.blocking(tables)
      } yield {
        assertEquals((none, untouched), (EngineTables(control = false, incarnation = false), Vector.empty[String]), "a database without the tables")
        assertEquals(first, EngineTables(control = false, incarnation = true), "the first of the two that a start makes")
        assertEquals((log, alone), (EngineTables(control = true, incarnation = false), Vector("control")), "the log without the writers' table")
        assertEquals((both, another, after), (EngineTables(control = true, incarnation = true), both, Vector("control", "incarnation")))
        // The engine sent the five questions, after the second of them the read of `incarnation`'s definition, and nothing
        // else: no table's statement, no read of `control`'s definition, no unit.
        assertEquals(sent, List(Asked, Asked, Judged, Asked, Asked, Asked))
      }
    })
    assertEquals(start(db), Refused)
    // A database that is not there is no store to ask about: the server's refusal is told, with its code.
    val here = Engines.config(db, Engines.Units)
    val nowhere = run(ClickHouseEngine.resource(here.copy(endpoint = here.endpoint.copy(database = db.name + "_absent"))).use(_.laidOut).attempt)
    assertEquals(nowhere.left.map { case failure: ClickHouseFailure => failure.code -> failure.exception; case other => throw other }, Left("store-unavailable" -> Some(81)))
  }

  // Manure's second review (S2-M1): a start makes `control` beside an `incarnation` before it refuses one that is not the
  // engine's, so a caller that `laidOut` had told of a database without the log was told store-layout after that start.
  store.test("laidOut judges an incarnation that stands alone as a start judges it, by the read of that one definition: the engine's own is answered as there; one that is not the engine's fails store-layout, whatever makes it another's, and nothing is made beside it; one that goes between the two statements fails store-unavailable with the server's code for a table it does not know; nothing counts as verified by the question, and with `control` there it judges nothing") { db =>
    def tables: Vector[String] = db.rows("SELECT name FROM system.tables WHERE database = currentDatabase() ORDER BY name").map(_.text("name"))
    val Read = "SELECT groupArray(name) AS names"
    def reads(wire: RecordingWire): List[List[(String, String)]] =
      wire.requests.filter(request => new String(request.body, java.nio.charset.StandardCharsets.UTF_8).startsWith(Read)).map(_.query.filter(_._1.startsWith("param_")))
    val foreign = List(
      "persistent" -> otherwise(ControlTable.incarnation, "persistent = 0", "persistent = 1"),
      "persistent by default" -> otherwise(ControlTable.incarnation, " SETTINGS persistent = 0", ""),
      "a table that is no join" -> otherwise(ControlTable.incarnation, "ENGINE = Join(ANY, LEFT, session) SETTINGS persistent = 0", "ENGINE = Memory"),
      "a join of another strictness" -> otherwise(ControlTable.incarnation, "Join(ANY, LEFT, session)", "Join(ALL, LEFT, session)"),
      "another type" -> otherwise(ControlTable.incarnation, "ok UInt8", "ok UInt16"))
    val wire = new RecordingWire(db.wire())
    run(ClickHouseEngine.over(wire, Engines.config(db, Engines.Units), Pace.system).use { engine =>
      for {
        refused <- foreign.traverse { (what, statement) =>
          IO.blocking(remade(db, "incarnation", statement)) *> (engine.laidOut.attempt, IO.blocking(tables)).mapN((answer, left) => (what, code(answer), left))
        }
        _ <- IO.blocking(remade(db, "incarnation", ControlTable.incarnation))
        own <- engine.laidOut
        judged <- IO(reads(wire))
        // A start after the question reads both definitions, as a start that no question came before.
        _ <- engine.createTables(Nil)
        started <- IO(reads(wire).drop(judged.size))
        both <- engine.laidOut
        after <- IO(reads(wire).size)
      } yield {
        assertEquals(refused, foreign.map((what, _) => (what, Refused, Vector("incarnation"))))
        assertEquals(own, EngineTables(control = false, incarnation = true))
        assertEquals(judged, List.fill(foreign.size + 1)(List("param_t0" -> "incarnation")), "one read of that one definition for each question")
        assertEquals(started.map(_.map(_._2).sorted), List(List("control", "incarnation")), "the start read the two definitions")
        assertEquals((both, after), (EngineTables(control = true, incarnation = true), judged.size + 1), "with both tables there the question reads no definition")
      }
    })
    // The table goes after the first statement found it: the second statement removes it before it is sent on.
    db.command("DROP TABLE control SYNC")
    val inner = db.wire()
    val leaving: Wire = request => {
      if (new String(request.body, java.nio.charset.StandardCharsets.UTF_8).startsWith(Read)) db.command("DROP TABLE incarnation SYNC")
      inner.send(request)
    }
    val gone = run(ClickHouseEngine.over(leaving, Engines.config(db, Engines.Units), Pace.system).use(_.laidOut).attempt)
    assertEquals((gone.left.map { case failure: ClickHouseFailure => failure.code -> failure.exception; case other => throw other }, tables), (Left("store-unavailable" -> Some(60)), Vector.empty[String]))
  }

  // The second reviewer's finding on X6: a table that the definitions' read did not show was left to the unit, which
  // then ran on whatever was made in between, unverified. Here `control` is made without deduplication right after the
  // read that did not find it.
  store.test("a unit does not run on a `control` that was made after the read that did not find it: the unit fails store-unavailable from the verification, nothing is sent to the table, and the next unit reads the definitions again and refuses the table") { db =>
    db.command(ControlTable.incarnation)
    val unverified = control(db).replace(s"non_replicated_deduplication_window = ${ControlTable.DeduplicationWindow}", "non_replicated_deduplication_window = 0")
    val made = new java.util.concurrent.atomic.AtomicBoolean(false)
    val inner = new RecordingWire(db.wire())
    val wire = new Wire {
      def send(request: WireRequest): WireAnswer = {
        val answer = inner.send(request)
        if (new String(request.body, java.nio.charset.StandardCharsets.UTF_8).startsWith("SELECT groupArray(name) AS names") && made.compareAndSet(false, true)) db.command(unverified)
        answer
      }
    }
    run(ClickHouseEngine.over(wire, Engines.config(db, Engines.Units), Pace.system).use { engine =>
      for {
        first <- engine.write(_.put(row("item", "a", "into a table nobody verified"))).attempt
        sent <- IO(inner.requests.size)
        second <- engine.write(_.put(row("item", "a", "again"))).attempt
        read <- engine.read(_.get("item", "a")).attempt
      } yield {
        def told(ended: Either[Throwable, Any]): Either[(String, Option[Int]), String] = ended.map(_ => "ran").left.map { case failure: ClickHouseFailure => failure.code -> failure.exception; case other => throw other }
        assertEquals((told(first), sent, headers(db)), (Left("store-unavailable" -> Some(60)), 1, Vector.empty), "the unit ran, or something was sent after the read of the definitions")
        assertEquals((told(second), told(read)), (Left("store-layout" -> None), Left("store-layout" -> None)))
      }
    })
  }

  // The second review of the combined slice (item 10 of X6's second review). The read of the definitions is 1 042
  // bytes for the engine's two tables, more with every staged table, and the read of the recorded floor follows it
  // at every start: both went through the engine's bound for an answer of data, so that under a small one, which is
  // a valid configuration and served small reads before the tables were verified, every start failed
  // `store-unavailable`, on a store with nothing wrong in it.
  private def small(db: TestDatabase): EngineConfig = Engines.config(db, Engines.Units).copy(maxAnswerBytes = 512)
  // Both held of a store laid out by the statements of the release before the tables were verified as well, which
  // the engine took then; since the server checks the head that store is another layout, and is told as that under
  // the small bound too, and not as a server that did not answer.
  for ((whose, layOut, told) <- List[(String, TestDatabase => Unit, Either[Option[String], (Long, Option[String])])](
    ("the engine's own statements: it commits and reads", _ => (), Right((0L, Some("under a small bound")))),
    ("the statements of the release before the server checked the head: it is refused store-layout", laidOutBefore, Left(Some("store-layout"))))) {
    store.test(s"an engine whose bound for an answer of data is 512 bytes starts on a store laid out by $whose: its reads of the tables' definitions and of the recorded floor have bounds of their own") { db =>
      layOut(db)
      val served = run(ClickHouseEngine.resource(small(db)).use { engine =>
        for {
          _ <- engine.createTables(List(Chunks)) *> engine.createTables(List(Chunks))
          head <- engine.write { unit => unit.put(row("item", "a", "under a small bound")); unit.head }
          read <- engine.read(_.get("item", "a").map(_.body))
        } yield (head, read)
      }.attempt)
      assertEquals(served.left.map(Engines.storeCode), told)
      // An engine whose `createTables` is not called reads the definitions before its first unit, under the same bound.
      assertEquals(run(ClickHouseEngine.resource(small(db)).use(_.read(_.get("item", "a").map(_.body))).attempt).left.map(Engines.storeCode), told.map(_._2))
    }
  }

  store.test("under a bound of 512 bytes for an answer of data a table that is not the engine's is refused as under any: one that differs in a setting, and one whose definition is longer than the engine allows the answer, which is a table of another layout and no fault of the server's") { db =>
    def refusal(config: EngineConfig, staged: List[StagedTable] = Nil): Either[Option[String], String] = code(run(ClickHouseEngine.resource(config).use(_.createTables(staged)).attempt))
    db.command(ControlTable.incarnation)
    remade(db, "control", otherwise(control(db), "non_replicated_deduplication_window = 100000", "non_replicated_deduplication_window = 0"))
    val window = refusal(small(db))
    // A `control` with two hundred columns more: its definition alone is several times the engine's.
    remade(db, "control", otherwise(control(db), "valid_until DateTime64(3),", "valid_until DateTime64(3), " + (1 to 200).map(number => s"more_$number String").mkString(", ") + ","))
    val longer = (refusal(small(db)), refusal(Engines.config(db, Engines.Units)))
    remade(db, "control", control(db))
    // A staged table with a column the declaration does not have, and one with two hundred of them.
    remade(db, "chunks", otherwise(Chunks.create, "chunk_id String,", "chunk_id String, more String,"))
    val column = refusal(small(db), List(Chunks))
    remade(db, "chunks", otherwise(Chunks.create, "chunk_id String,", "chunk_id String, " + (1 to 200).map(number => s"more_$number String").mkString(", ") + ","))
    val columns = (refusal(small(db), List(Chunks)), refusal(Engines.config(db, Engines.Units), List(Chunks)))
    remade(db, "chunks", Chunks.create)
    val own = refusal(small(db), List(Chunks))
    // A floor row longer than this layout writes one: a later engine's, as one that names another layout is.
    new Planted(db).unit(Change.Put(Floor(1, 600000, 600000, "3" * 400).row))
    val floor = (refusal(small(db)), refusal(Engines.config(db, Engines.Units)))
    assertEquals((window, longer, column, columns, own, floor), (Refused, (Refused, Refused), Refused, (Refused, Refused), Right("started"), (Refused, Refused)))
  }

  test("the definitions are read by statements that are bounded by bytes: each travels with the allowance of the tables it asks for, twice what the engine holds of them, a table goes to the next statement where the allowance would pass the budget, and one that needs more by itself travels alone; an answer beyond its allowance is a table that is not the engine's") {
    val staged = (1 to 3).map(number => StagedTable(s"staged_$number", List(StagedColumn.Text("body")))).toList
    val held = Map("control" -> ControlTable.controlHeld("d", 60, ControlTable.DeduplicationWindow), "incarnation" -> ControlTable.incarnationHeld("d")) ++ staged.map(table => table.name -> table.held("d"))
    def asked(request: WireRequest): List[String] = request.query.collect { case (name, value) if name.startsWith("param_t") => value }
    def answer(request: WireRequest, longer: Boolean): WireAnswer = {
      val row = io.circe.Json.obj("names" -> io.circe.Json.fromValues(asked(request).map(io.circe.Json.fromString)), "definitions" -> io.circe.Json.fromValues(asked(request).map(name => io.circe.Json.fromString(held(name)))))
      val body = (row.noSpaces + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)
      // As the wire tells it: the body within the request's own bound, or that it is beyond it.
      if (longer || request.most.exists(_ < body.length)) WireAnswer(200, None, None, Engines.asked(request), Array.emptyByteArray, beyond = true) else Engines.answered(request, row.noSpaces + "\n")
    }
    def verified(budget: Long, longer: Boolean = false): (Either[Option[String], String], List[(List[String], Option[Long])]) = {
      val wire = new ScriptedWire(answer(_, longer))
      val check = new TableCheck(new ClickHouseClient(wire, "d", ServerSuite.Statements, ServerSuite.queryIds), "d", 60, ControlTable.DeduplicationWindow, budget)
      val outcome = code(scala.util.Try { check.verify(staged, made = true); check.verify(staged, made = true) }.toEither)
      (outcome, wire.requests.map(request => (asked(request), request.most)))
    }
    def room(names: String*): Long = 64 + names.map(name => 2L * (name.length + held(name).length + 2) + 16).sum
    val names = List("control", "incarnation", "staged_1", "staged_2", "staged_3")
    // The engine's own tables hold nothing that JSON writes otherwise than it is: an allowance counts their bytes.
    assert(held.values.forall(text => io.circe.Json.fromString(text).noSpaces.length == text.length + 2))
    // Within production's budget one statement reads them all, once: the second call sends nothing.
    assertEquals(verified(TableCheck.AnswerBudget), (Right("started"), List((names, Some(room(names*))))))
    assertEquals(TableCheck.AnswerBudget, 1048576L)
    // A budget that is `control`'s own allowance: nothing fits beside it, three of the smaller tables fit one
    // statement, and the fourth is beyond it.
    val three = List("incarnation", "staged_1", "staged_2")
    assert(room(three*) <= room("control") && room((three :+ "staged_3")*) > room("control"), s"${room("control")}, ${room(three*)}")
    assertEquals(verified(room("control")), (Right("started"), List((List("control"), Some(room("control"))), (three, Some(room(three*))), (List("staged_3"), Some(room("staged_3"))))))
    // A budget below every table's own allowance: each travels alone, with what it needs.
    assertEquals(verified(1L), (Right("started"), names.map(name => (List(name), Some(room(name))))))
    // The answer is beyond what was allowed for it: the store's tables are not the engine's, and nothing further is read.
    assertEquals(verified(1L, longer = true), (Refused, List((List("control"), Some(room("control"))))))
  }

  store.test("the deduplication window of `control` is production's for every engine a service opens: an engine of the suites made with a window of three blocks refuses production's table, and production's engine refuses that one") { db =>
    def narrow(window: Int): Either[Option[String], String] = code(run(Engines.narrow(db, Engines.Units, db.wire(), window).use(_ => IO.unit).attempt))
    assertEquals((start(db), narrow(3)), (Right("started"), Refused))
    db.command("DROP TABLE control SYNC")
    assertEquals((narrow(3), start(db), narrow(4), narrow(3)), (Right("started"), Refused, Refused, Right("started")))
    assertEquals(db.rows("SELECT create_table_query AS made FROM system.tables WHERE database = currentDatabase() AND name = 'control'").head.text("made").contains("non_replicated_deduplication_window = 3,"), true)
    assertEquals(ControlTable.DeduplicationWindow, 100000)
  }

  test("the window covers a block's life or the engine is not configured: 100 000 blocks against 500 a second for the stale bound and 40 s, so a unit of 159 s at the most, a statement of 40 s on the server at the most, and no table of production's window with a longer bound") {
    import scala.concurrent.duration.*
    assertEquals((ControlTable.DeduplicationWindow, ControlTable.BlockRateCeiling, ControlTable.PublicationSeconds, ControlTable.MaxStaleSeconds), (100000, 500, 40, 159))
    assertEquals((ControlTable.covers(60, 100000), ControlTable.covers(159, 100000), ControlTable.covers(160, 100000), ControlTable.covers(3600, 100000)), (true, true, false, false))
    val production = EngineConfig.production(Endpoint(java.net.URI.create("http://127.0.0.1:1"), "db", "user", None))
    def refused(config: EngineConfig): Option[String] = scala.util.Try(config.validate()).failed.toOption.map { case refusal: IllegalArgumentException => refusal.getMessage; case other => throw other }
    assertEquals(refused(production), None)
    assertEquals(refused(production.copy(units = production.units.copy(duration = 159.seconds))), None)
    assertEquals(refused(production.copy(units = production.units.copy(duration = 160.seconds))), Some("requirement failed: a unit's duration is at most 159 s: the deduplication window covers no longer bound"))
    assertEquals(refused(production.copy(units = production.units.copy(duration = 1.hour))).nonEmpty, true)
    assertEquals(refused(production.copy(statements = StatementLimits(40, 45.seconds))), None)
    assertEquals(refused(production.copy(statements = StatementLimits(41, 45.seconds))), Some("requirement failed: the server's bound on a statement is beyond what the deduplication window allows a block"))
    // The statement of the table: production's window only with a bound it covers; the suites' window is outside the relation.
    assert(ControlTable.control("db", 159).contains("INTERVAL 159 SECOND"))
    intercept[IllegalArgumentException](ControlTable.control("db", 160))
    intercept[IllegalArgumentException](ControlTable.control("db", 3600))
    assert(ControlTable.control("db", 60, 3).contains("non_replicated_deduplication_window = 3,"))
  }
}
