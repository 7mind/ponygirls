package ponygirls.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import scala.concurrent.duration.*

/** A session of the server, for the suites: every statement sent through this wire runs in it, and what the session
  * sets holds for each statement that does not send the setting itself, as a setting of the user's profile does. */
final class SessionWire(inner: Wire, database: String) extends Wire {
  private val id = "session-" + java.util.UUID.randomUUID()
  def send(request: WireRequest): WireAnswer = inner.send(request.copy(query = ("session_id" -> id) :: request.query))
  /** `SET name = value` in the session, sent with nothing else; `value` is a literal as ClickHouse writes one. */
  def set(name: String, value: String): Unit = {
    val answer = send(WireRequest(List("database" -> database), s"SET $name = $value".getBytes(StandardCharsets.UTF_8), None, ServerSuite.Statements.deadline))
    assert(answer.status == 200, s"SET $name = $value was refused: ${new String(answer.body, StandardCharsets.UTF_8).take(200)}")
  }
}

/** The engine against settings that a profile or a session of the server carries (design section 11, f): each setting by
  * which the server would answer one of the engine's statements otherwise, or write a block otherwise, is set in a
  * session, and the engine's units read and write what they read and write without it. The settings and their other
  * values are those the design's experiment 21 found on 26.10.4.207. */
final class ProfileSuite extends ServerSuite {
  import Engines.{row, await}

  private def session(db: TestDatabase, settings: (String, String)*): SessionWire = {
    val wire = new SessionWire(db.wire(), db.name)
    settings.foreach(wire.set(_, _))
    wire
  }
  private def all(kind: String): KeyRange = KeyRange(kind, "", None, 1000, reverse = false)
  private def headers(db: TestDatabase): Vector[(Long, Long, Long)] =
    db.rows("SELECT seq, prev, void FROM control WHERE kind = 'commit' ORDER BY seq").map(r => (r.whole("seq"), r.whole("prev"), r.whole("void")))
  /** Per slot: its headers, its rows and the blocks they came in. */
  private def slots(db: TestDatabase): Vector[(Long, Long, Long, Long)] =
    db.rows("SELECT seq, countIf(kind = 'commit') AS headers, count() AS rows, uniqExact(_block_number) AS blocks FROM control GROUP BY seq ORDER BY seq")
      .map(r => (r.whole("seq"), r.whole("headers"), r.whole("rows"), r.whole("blocks")))
  private def now(db: TestDatabase): Long = db.rows("SELECT toUnixTimestamp64Milli(now64(3)) AS now").head.whole("now")

  private val Items = SnapshotTable("items", "item", "")
  /** Aggregates over no row: one row of zeros and empty values. */
  private val OverNone = SnapshotQuery("SELECT count() AS items, sum(n1) AS total, max(body) AS last, groupArray(key) AS keys FROM items WHERE body = 'nothing'", List(Items), Nil)
  private val Listing = SnapshotQuery("SELECT key, body, n1 FROM items ORDER BY key", List(Items), Nil)

  private type Seen = (Long, Option[String], Option[Row], Vector[(String, String)], Vector[Row], Vector[(Long, Long, String, Vector[String])], Vector[(String, String, Long)])
  /** Two writing units and what a reading unit finds after them, by every kind of read. */
  private def story(engine: ClickHouseEngine): IO[Seen] = for {
    _ <- engine.write(unit => List("a", "b", "c").foreach(key => unit.put(Row("item", key, key + "1", Columns.empty.copy(n1 = 7)))))
    _ <- engine.write { unit => unit.put(row("item", "a", "a2")); unit.delete("item", "c") }
    seen <- engine.read(unit => (unit.head, unit.get("item", "a").map(_.body), unit.get("item", "c"), unit.range(all("item")).map(found => found.key -> found.body), unit.range(all("none")),
      unit.select(OverNone)(found => (found.whole("items"), found.whole("total"), found.text("last"), found.texts("keys"))),
      unit.select(Listing)(found => (found.text("key"), found.text("body"), found.whole("n1")))))
  } yield seen
  private val Told: Seen = (2L, Some("a2"), None, Vector("a" -> "a2", "b" -> "b1"), Vector.empty, Vector((0L, 0L, "", Vector.empty)), Vector(("a", "a2", 0L), ("b", "b1", 7L)))

  ProfileSuite.Otherwise.foreach { (setting, value) =>
    store.test(s"$setting = $value in a session of the server: the engine's units read and write as without it") { db =>
      val wire = session(db, setting -> value)
      run(Engines.over(db, Engines.Units, wire, Pace.system).use(story).map { seen =>
        assertEquals(seen, Told)
        assertEquals((headers(db), slots(db)), (Vector((1L, 0L, 0L), (2L, 1L, 0L)), Vector((1L, 1L, 4L, 1L), (2L, 1L, 3L, 1L))))
        assertEquals(db.rows("SELECT name, type FROM system.columns WHERE database = currentDatabase() AND table = 'incarnation' ORDER BY position").map(found => found.text("name") -> found.text("type")),
          Vector("session" -> "String", "ok" -> "UInt8"))
      })
    }
  }

  // Collection (the Chronicle design's 3.5). A pass removes rows by ALTER … DELETE alone, which rewrites parts: no row is
  // ever masked, so `apply_deleted_mask` shapes no answer and is not sent (slice X1a's experiment D: the counts with
  // the mask off were the counts with it on before, while and after such a delete; a lightweight DELETE masks rows).
  // A delete is sent with its own `mutations_sync` and the two settings of where its condition is evaluated.
  store.test("apply_deleted_mask = 0 and the settings of how a delete is sent, in a session of the server: a pass removes what it removes without them, and the engine's reads are the same before and after") { db =>
    val log = new Planted(db)
    log.unit(Planted.put("item", "a", "a1"), Planted.put("item", "b", "b1"), Planted.put("item", "c", "c1"))
    log.unit(Planted.put("item", "a", "a2"), Planted.gone("item", "c"))
    val wire = session(db, "apply_deleted_mask" -> "0", "mutations_sync" -> "2", "mutations_execute_subqueries_on_initiator" -> "1", "mutations_execute_nondeterministic_on_initiator" -> "1",
      "lightweight_delete_mode" -> "'lightweight_update'", "validate_mutation_query" -> "0")
    def seen(engine: ClickHouseEngine): IO[(Option[String], Option[Row], Vector[(String, String)], Vector[(String, String, Long)], Found)] = engine.read(unit =>
      (unit.get("item", "a").map(_.body), unit.get("item", "c"), unit.range(all("item")).map(found => found.key -> found.body),
        unit.select(Listing)(found => (found.text("key"), found.text("body"), found.whole("n1"))), unit.getAll(Vector("item" -> "a", "item" -> "c"), Vector(all("item")))))
    run(Engines.over(db, Engines.Units, wire, Pace.system).use { engine =>
      for {
        before <- seen(engine)
        done <- engine.collect(Nil)
        after <- seen(engine)
      } yield {
        assertEquals((before._1, before._2, before._3), (Some("a2"), None, Vector("a" -> "a2", "b" -> "b1")))
        assertEquals(after, before)
        assertEquals((done.floorAfter, done.superseded, done.tombstones, done.headers, done.ended), (2L, Map("item" -> 2L), Map("item" -> 1L), 1L, Nil))
        assertEquals(Planted.held(db), Vector((2L, "item", "a", false), (1L, "item", "b", false)))
        // No row is masked: the table holds with the mask off what it holds with it on.
        assertEquals(db.rows("SELECT count() AS rows, countIf(_row_exists = 0) AS masked FROM control SETTINGS apply_deleted_mask = 0").map(found => (found.whole("rows"), found.whole("masked"))),
          Vector((db.rows("SELECT count() AS rows FROM control").head.whole("rows"), 0L)))
      }
    })
  }

  // The floor's check in a read's own statement (owner decision Q317) rests on two things of the server: one statement
  // reads its rows and the floor from one set of parts, and a row is gone for a read only when a delete has replaced
  // its part. A profile can change both. With `apply_mutations_on_fly` the server applies a delete it has taken and
  // not yet written to what a statement reads, where the delete's condition is a plain one, and fails every read of
  // the table while a delete with a subquery waits (code 36; slice X8's probe p02). The reads that carry the check
  // send both settings; this session sets them otherwise, beside a delete of a pass that the server holds back.
  store.test("apply_mutations_on_fly = 1 and enable_shared_storage_snapshot_in_query = 0 in a session of the server: beside a delete that the server has taken and not applied, the reads that carry the floor's check are answered as without them") { db =>
    val log = new Planted(db)
    log.unit(Planted.put("item", "a", "a1"), Planted.put("item", "b", "b1"), Planted.put("item", "c", "c1"))
    log.unit(Planted.put("item", "a", "a2"), Planted.gone("item", "c"))
    val wire = session(db, "apply_mutations_on_fly" -> "1", "enable_shared_storage_snapshot_in_query" -> "0")
    def reads(unit: ReadView): (Option[String], Option[Row], Vector[(String, String)], Found) =
      (unit.get("item", "a").map(_.body), unit.get("item", "c"), unit.range(all("item")).map(found => found.key -> found.body), unit.getAll(Vector("item" -> "a", "item" -> "c"), Vector(all("item"))))
    def waiting: Long = db.rows("SELECT count() AS deletes FROM system.mutations WHERE database = currentDatabase() AND table = 'control' AND NOT is_done").head.whole("deletes")
    run((Engines.engine(db, Engines.Units), Engines.over(db, Engines.Units, wire, Pace.system)).tupled.use { (plain, engine) =>
      for {
        expected <- plain.read(reads)
        seen <- engine.read { unit =>
          // The unit is open; the delete of the superseded versions at floor 2 is taken by the server and held back.
          db.command("SYSTEM STOP MERGES control")
          ServerSuite.done(db.direct.execute(Collecting.deleteSuperseded(2, Collecting.Bucket(0, 1))))
          try (waiting, reads(unit), waiting) finally db.command("SYSTEM START MERGES control")
        }
        _ <- IO.blocking(while (waiting > 0) Thread.sleep(20))
        after <- engine.read(reads)
      } yield {
        assertEquals((seen._1, seen._3), (1L, 1L), "the delete was not held back while the unit read: the case showed nothing")
        assertEquals((expected._1, expected._2, expected._3), (Some("a2"), None, Vector("a" -> "a2", "b" -> "b1")))
        assertEquals((seen._2, after), (expected, expected))
        assertEquals(Planted.held(db), Vector((2L, "item", "a", false), (1L, "item", "b", false), (2L, "item", "c", true)))
      }
    })
  }

  // The second review of slice X8, its third round (`read-shapes-still-inherit-on-the-fly-mutations`). The reads that
  // carry the floor's check sent `apply_mutations_on_fly = 0`; the engine's other reads took the profile's value, and
  // under a profile that turns it on the server failed each of them with code 36 while a delete with a subquery
  // waited, at a head that nothing was wrong with: the opening read of a unit, before any checked read was reached;
  // an adapter's statement; a staged read beside a delete of its staged table; the read-back of a block; a start's
  // read of the recorded floor. The setting travels with every read of the engine's tables now. And with the block of
  // a unit, since the server judges a block by a read of `control` (its check of the head): the commit of this case
  // was answered code 36 there, and its unit stayed in doubt until the case's bound.
  store.test("apply_mutations_on_fly = 1 in a session of the server: beside deletes with a subquery that the server has taken and not applied, of `control` and of a staged table, every read of the engine is answered as without it: the opening read of a unit, an adapter's statement, a staged read, the read-back of a block, the stage floor where a stage is recorded, and a start's read of the recorded floor") { db =>
    val chunks = StagedTable("chunks", List(StagedColumn.Text("body")), List(StageNames.s1("head")))
    val named = Stage.id(now(db), "named")
    val log = new Planted(db)
    log.unit(Planted.put("item", "a", "a1"), Planted.put("item", "b", "b1"), Change.Put(Row("head", "h", "", Columns.empty.copy(s1 = named))))
    log.unit(Planted.put("item", "a", "a2"))
    val wire = session(db, "apply_mutations_on_fly" -> "1", "enable_shared_storage_snapshot_in_query" -> "0")
    def waiting(table: String): Long = db.rows(s"SELECT count() AS deletes FROM system.mutations WHERE database = currentDatabase() AND table = '$table' AND NOT is_done").head.whole("deletes")
    /** A unit opened now: its head, an adapter's statement over a declared table, and the rows of the stage that a row names. */
    def reads(engine: ClickHouseEngine): IO[(Long, Vector[(String, String)], Vector[Long])] =
      engine.read(unit => (unit.head, unit.select(Listing)(found => found.text("key") -> found.text("body")), unit.staged(chunks, "ns", "source", named, 0L, 10).map(_.ordinal)))
    val engines = (Engines.engine(db, Engines.Units).evalTap(_.createTables(List(chunks))), Engines.over(db, Engines.Units, wire, Pace.system).evalTap(_.createTables(List(chunks)))).tupled
    run(engines.use { (plain, engine) =>
      for {
        _ <- IO.blocking(db.command(s"INSERT INTO chunks SELECT 'ns', 'source', '$named', number, 'b' FROM numbers(3)"))
        expected <- reads(plain)
        // The deletes of a pass at floor 2, of `control` and of the staged table, are taken by the server and held back.
        held <- IO.blocking {
          List("control", "chunks").foreach(table => db.command(s"SYSTEM STOP MERGES $table"))
          ServerSuite.done(db.direct.execute(Collecting.deleteSuperseded(2, Collecting.Bucket(0, 1))))
          ServerSuite.done(db.direct.execute(Collecting.deleteUnnamed(chunks, Stage.before(now(db) + 1), Collecting.Bucket(0, 1))))
          (waiting("control"), waiting("chunks"))
        }
        outcome <- (for {
          seen <- reads(engine)
          written <- Engines.code(engine.write(_.put(row("item", "c", "c1"))))
          recorded <- Engines.code(engine.write { unit =>
            val stage = unit.staging.open(chunks, "ns", "other")
            stage.insert(List(StagedRow(0, List(StagedValue.Text("b")))))
            unit.put(Row("head", "o", "", Columns.empty.copy(s1 = unit.record(stage))))
          })
          started <- Engines.code(engine.createTables(List(chunks)))
          after <- reads(engine)
          still <- IO.blocking((waiting("control"), waiting("chunks")))
        } yield (seen, written, recorded, started, after, still)).attempt
        _ <- IO.blocking(List("control", "chunks").foreach(table => db.command(s"SYSTEM START MERGES $table")))
      } yield {
        val (seen, written, recorded, started, after, still) = outcome.fold(throw _, identity)
        assertEquals((held, still), ((1L, 1L), (1L, 1L)), "the deletes were not held back while the units ran: the case showed nothing")
        assertEquals(expected, (2L, Vector("a" -> "a2", "b" -> "b1"), Vector(0L, 1L, 2L)))
        assertEquals(seen, expected, "a unit opened while the deletes wait: its opening read, an adapter's statement, a staged read")
        assertEquals((written, recorded, started), (Right(()), Right(()), Right(())), "a unit that commits, a unit that records a stage, a start")
        assertEquals(after, (4L, Vector("a" -> "a2", "b" -> "b1", "c" -> "c1"), Vector(0L, 1L, 2L)))
      }
    })
  }

  // Several reads in one statement (ReadView.getAll): its answer is one row of aggregates and arrays, which each of
  // these settings would leave out, reshape or cut for a statement that did not send its own value.
  private val Asked = Vector("item" -> "a", "item" -> "c", "item" -> "none")
  private val Ranges = Vector(all("item"), KeyRange("item", "", None, 1, reverse = true), all("none"))
  private def several(engine: ClickHouseEngine): IO[(Found, Found, Found)] = for {
    _ <- engine.write(unit => List("a", "b", "c").foreach(key => unit.put(Row("item", key, key + "1", Columns("s", "", 7, 0, 0, Vector("x", "y"), Vector.empty)))))
    own <- engine.write { unit => unit.put(row("item", "a", "a2")); unit.delete("item", "c"); unit.getAll(Asked, Ranges) }
    seen <- engine.read(unit => unit.getAll(Asked, Ranges) -> Found(Asked.map(unit.get(_, _)), Ranges.map(unit.range)))
  } yield (own, seen._1, seen._2)
  private val Several: Found = {
    val b = Row("item", "b", "b1", Columns("s", "", 7, 0, 0, Vector("x", "y"), Vector.empty))
    Found(Vector(Some(row("item", "a", "a2")), None, None), Vector(Vector(row("item", "a", "a2"), b), Vector(b), Vector.empty))
  }

  (ProfileSuite.Otherwise.map(List(_)) ++ ProfileSuite.Delivery).foreach { settings =>
    val named = settings.map((setting, value) => s"$setting = $value").mkString(", ")
    store.test(s"$named in a session of the server: several reads in one statement are answered as without it, a unit's own rows among them") { db =>
      run(Engines.over(db, Engines.Units, session(db, settings*), Pace.system).use(several).map(seen => assertEquals(seen, (Several, Several, Several))))
    }
  }

  // The same reads where they find nothing, which is where the design's experiment 21 found the two settings of an
  // aggregate over nothing, and where the scan of these reads was extended (slice X2b): keys that are not there and
  // ranges that match nothing, alone and in one call; rows found that measure more than a call may be answered, whose
  // answer is the weight and no row; a declared table of several prefixes over no row, and one that the unit's own
  // deletes leave without a row, with aggregates over each.
  private val Absent = Vector("item" -> "none", "none" -> "x", "item" -> "b/")
  private val Empty = Vector(KeyRange("item", "none/", None, 10, reverse = false), all("none"), KeyRange("item", "", Some("b"), 10, reverse = false), KeyRange("item", "", Some("a"), 10, reverse = true))
  private val OverNoRow = SnapshotTable.under("items", "item", List("none/", "void/"))
  private val Emptied = SnapshotTable.under("items", "item", List("a", "none/"))
  private def listed(unit: ReadView, table: SnapshotTable): Vector[String] = unit.select(SnapshotQuery("SELECT key FROM items ORDER BY key", List(table), Nil))(_.text("key"))
  private def summed(unit: ReadView, table: SnapshotTable): Vector[(Long, Long, String, Vector[String])] =
    unit.select(SnapshotQuery("SELECT count() AS items, sum(n1) AS total, max(body) AS last, groupArray(key) AS keys FROM items", List(table), Nil))(found => (found.whole("items"), found.whole("total"), found.text("last"), found.texts("keys")))
  private type Unfound = ((Found, Found, Found), (Vector[String], Vector[(Long, Long, String, Vector[String])]), (Long, Long, Found), (Found, Vector[String], Vector[(Long, Long, String, Vector[String])]))
  /** `brief` is an engine over the same wire whose calls are answered 597 bytes of rows at the most: the two rows of
    * the log measure 1 038. */
  private def unfound(engine: ClickHouseEngine, brief: ClickHouseEngine): IO[Unfound] = for {
    _ <- engine.write(unit => List("a", "b").foreach(key => unit.put(Row("item", key, key + "1", Columns.empty.copy(n1 = 7)))))
    read <- engine.read(unit => (unit.getAll(Absent, Vector.empty), unit.getAll(Vector.empty, Empty), unit.getAll(Absent, Empty)) -> (listed(unit, OverNoRow), summed(unit, OverNoRow)))
    large <- brief.read { unit =>
      val refused = try { unit.getAll(Vector("item" -> "a", "item" -> "b"), Vector.empty); (0L, 0L) } catch { case large: AnswerTooLarge => (large.measured, large.most) }
      (refused._1, refused._2, unit.getAll(Absent, Empty))
    }
    own <- engine.write { unit => unit.delete("item", "a"); (unit.getAll(Absent, Empty), listed(unit, Emptied), summed(unit, Emptied)) }
  } yield (read._1, read._2, large, own)
  private val NothingFound: Unfound = {
    val (keys, ranges) = (Found(Absent.map(_ => None), Vector.empty), Found(Vector.empty, Empty.map(_ => Vector.empty)))
    val both = Found(keys.rows, ranges.ranges)
    val overNothing = Vector((0L, 0L, "", Vector.empty[String]))
    ((keys, ranges, both), (Vector.empty, overNothing), (1038L, 597L, both), (both, Vector.empty, overNothing))
  }

  (ProfileSuite.Otherwise.map(List(_)) ++ ProfileSuite.Delivery).foreach { settings =>
    val named = settings.map((setting, value) => s"$setting = $value").mkString(", ")
    store.test(s"$named in a session of the server: several reads that find nothing, and a declared table of several prefixes over no row, are answered as without it") { db =>
      val wire = session(db, settings*)
      run((Engines.over(db, Engines.Units, wire, Pace.system), ClickHouseEngine.over(wire, Engines.config(db, Engines.Units).copy(maxAnswerBytes = 4096), Pace.system)).tupled
        .use(unfound).map(seen => assertEquals(seen, NothingFound)))
    }
  }

  // What the settings scan of these reads found to change how their answer is spelled and not what it says (the scan of
  // the design's experiment 21, run against them in the follow-up of slice X2): the order in which the rows of the keys
  // come back, whether a slash has its backslash, whether a 64-bit number has quotes. The engine sends none of these
  // settings: it takes the rows of the keys by kind and key, orders a range's rows itself, and reads either spelling.
  private val SpelledKeys = (for (kind <- Vector("a", "b", "c"); place <- 1 to 4) yield kind -> s"p/$place") ++ Vector("a" -> "p/none", "none" -> "p/1")
  private val SpelledRanges = Vector(KeyRange("a", "p/", None, 10, reverse = false), KeyRange("c", "p/", Some("p/4"), 2, reverse = true), all("none"))
  private def spelled(kind: String, key: String): Row = Row(kind, key, s"body of $kind $key", Columns("s/", "", Long.MaxValue, Long.MinValue, 1767225600000001L, Vector("x/y"), Vector.empty))
  private def spelt(engine: ClickHouseEngine): IO[(Found, Found)] =
    engine.write(unit => SpelledKeys.take(12).foreach(unit.put.compose(spelled.tupled))) *>
      engine.read(unit => unit.getAll(SpelledKeys, SpelledRanges) -> Found(SpelledKeys.map(unit.get(_, _)), SpelledRanges.map(unit.range)))
  private val Spelt: Found = Found(SpelledKeys.take(12).map(key => Some(spelled.tupled(key))) ++ Vector(None, None),
    Vector((1 to 4).map(place => spelled("a", s"p/$place")).toVector, Vector(spelled("c", "p/3"), spelled("c", "p/2")), Vector.empty))

  ProfileSuite.Spelled.foreach { (setting, value) =>
    store.test(s"$setting = $value in a session of the server: the answer of several reads is spelled otherwise at the most, and read as without it") { db =>
      run(Engines.over(db, Engines.Units, session(db, setting -> value), Pace.system).use(spelt).map(seen => assertEquals(seen, (Spelt, Spelt))))
    }
  }

  // The two settings by which a profile changes how the server sends an answer, and which the engine does not send:
  // headers written while the statement runs (a refusal then arrives under status 200, with its exception code in a
  // header), and a body held back until the statement has ended. Under each the server names the statement's query id
  // (the design's experiment 20), so every answer is read as the server's.
  ProfileSuite.Delivery.foreach { settings =>
    val named = settings.map((setting, value) => s"$setting = $value").mkString(", ")
    store.test(s"$named in a session of the server: a commit, a read with rows, a read without a row and a refusal are each read as the server's") { db =>
      val wire = new RecordingWire(session(db, settings*))
      run(Engines.over(db, Engines.Units, wire, Pace.system).use { engine =>
        for {
          _ <- engine.write(unit => List("a", "b").foreach(key => unit.put(row("item", key, key + "1"))))
          seen <- engine.read(unit => (unit.head, unit.get("item", "a").map(_.body), unit.get("item", "none"), unit.range(all("item")).map(_.key), unit.range(all("none"))))
          before <- IO(wire.commits.size)
          // A lease that had ended before the unit opened: the server refuses the unit's block by `lease`.
          refused <- Engines.code(engine.write { unit => unit.relyOnLease(unit.stamp - 1); unit.put(row("item", "a", "refused")) })
          blocks <- IO(wire.commits.size - before)
          next <- engine.write { unit => unit.put(row("item", "a", "a2")); unit.head }
        } yield {
          assertEquals(seen, (1L, Some("a1"), None, Vector("a", "b"), Vector.empty))
          assertEquals((refused, blocks), (Left("lease-ended"), 1), "the refusal was not read as the server's: the unit was in doubt and its block sent again")
          assertEquals((next, headers(db)), (1L, Vector((1L, 0L, 0L), (2L, 1L, 0L))), "the refused unit left no header, void or not, and the next unit committed")
        }
      })
    }
  }

  // Real time: the unit's duration, given short through the engine's configuration, bounds the wait of a writer whose
  // slot read is not answered.
  store.test("empty_result_for_aggregation_by_empty_set in a session of the server: an empty slot is still answered by a row, and the unit after a used-up token commits in the next slot") { db =>
    val short = Engines.Units.copy(duration = 2.seconds)
    val wire = new RecordingWire(session(db, "empty_result_for_aggregation_by_empty_set" -> "1"))
    def slotReads: Int = wire.requests.count(request => new String(request.body, StandardCharsets.UTF_8).startsWith("SELECT groupArray(commit_id) AS holders FROM control"))
    run(Engines.over(db, short, wire, Pace.system).use { engine =>
      for {
        _ <- engine.write(_.put(row("item", "a", "base")))
        // A slot whose token is used up without a block, made as FaultSuite makes it.
        _ <- IO.blocking {
          ServerSuite.done(db.direct.execute(Statements.register("burner")))
          ServerSuite.done(db.direct.execute(Statements.commit(2, Rows.block(Header(2, 1, "burnt", void = false, "burner", now(db), Rows.Forever), Nil))))
          db.command("DELETE FROM control WHERE seq = 2")
        }
        before <- IO(slotReads)
        answer <- Engines.code(engine.write(_.put(row("item", "a", "after the gap"))))
        asked <- IO(slotReads - before)
      } yield {
        assertEquals((answer, asked), (Right(()), 2), "the read of the empty slot was not answered and was asked again")
        assertEquals(headers(db), Vector((1L, 0L, 0L), (3L, 1L, 0L)))
      }
    })
  }

  // Real time: the unit's duration, given short through the engine's configuration, is what an engine that left the
  // setting to the profile would wait before it told its caller of a block that the server refuses at every attempt.
  store.test("input_format_json_max_object_size in a session of the server, below a row of the unit: the unit's block lands, and its own rows beside a range read and an adapter's statement are read, by the limit the engine sends with them") { db =>
    val wire = new RecordingWire(session(db, "input_format_json_max_object_size" -> "1000"))
    val long = "x" * 2000
    run(Engines.over(db, Engines.Units.copy(duration = 2.seconds), wire, Pace.system).use { engine =>
      for {
        written <- Engines.code(engine.write(_.put(row("item", "a", long)))).timeoutTo(10.seconds, IO.pure(Left("the writer did not end the unit")))
        own <- Engines.code(engine.write { unit =>
          unit.put(row("item", "b", long))
          assertEquals((unit.range(all("item")).map(_.body.length), unit.select(Listing)(_.text("key"))), (Vector(2000, 2000), Vector("a", "b")))
        }).timeoutTo(10.seconds, IO.pure(Left("the writer did not end the unit")))
      } yield {
        assertEquals((written, own, wire.commits.size), (Right(()), Right(()), 2), "a block was refused by the session's limit and sent again")
        assertEquals(slots(db), Vector((1L, 1L, 2L, 1L), (2L, 1L, 2L, 1L)))
      }
    })
  }

  store.test("kind presence reads a pending key beyond the session's JSON object limit") { db =>
    val wire = session(db, "input_format_json_max_object_size" -> "1000")
    val key = "x" * 2000
    run(Engines.over(db, Engines.Units, wire, Pace.system).use { engine =>
      engine.write { unit =>
        unit.put(row("item", key, "pending"))
        assertEquals(unit.range(all("item")).map(_.key), Vector(key))
        assert(unit.hasAnyKind(Set("item")))
      }
    })
  }

  store.test("deduplicate_insert = 'disable' in a session of the server: a slot still takes one block, and of two writers at one head one commits") { db =>
    val wires = List.fill(2)(session(db, "deduplicate_insert" -> "'disable'"))
    run((Engines.over(db, Engines.Units, wires(0), Pace.system), Engines.over(db, Engines.Units, wires(1), Pace.system)).tupled.use { (first, second) =>
      val (opened, committed) = (new CountDownLatch(1), new CountDownLatch(1))
      for {
        _ <- first.write(_.put(row("item", "a", "base")))
        slow <- Engines.code(first.write { unit => unit.put(row("item", "a", "of the first")); opened.countDown(); await(committed) }).start
        _ <- IO.blocking(await(opened))
        fast <- Engines.code(second.write(_.put(row("item", "a", "of the second"))))
        _ <- IO(committed.countDown())
        lost <- slow.joinWithNever
      } yield {
        assertEquals(slots(db), Vector((1L, 1L, 2L, 1L), (2L, 1L, 2L, 1L)), "a slot holds the blocks of two units")
        assertEquals((fast, lost), (Right(()), Left("conflict-with-writer")))
      }
    })
  }

  store.test("a staged INSERT delivered twice under its token is dropped with deduplicate_insert = 'disable' in a session of the server") { db =>
    val chunks = StagedTable("head_chunks", List(StagedColumn.Text("body")))
    val wire = new RecordingWire(session(db, "deduplicate_insert" -> "'disable'"))
    run(ClickHouseEngine.over(wire, Engines.config(db, Engines.Units), Pace.system).evalTap(_.createTables(List(chunks))).use { engine =>
      for {
        stage <- engine.staging { staging => val stage = staging.open(chunks, "ns", "source"); stage.insert((0 until 5).map(ordinal => StagedRow(ordinal, List(StagedValue.Text("b"))))); stage }
        // What a transport that repeats a request would do: the same request again.
        again <- IO.blocking(wire.send(wire.requests.filter(_.query.contains("query" -> "INSERT INTO head_chunks FORMAT JSONEachRow")).head).status)
      } yield assertEquals((again, db.rows("SELECT count() AS rows FROM head_chunks").map(_.whole("rows"))), (200, Vector(5L)), s"under stage ${stage.id}")
    })
  }

  store.test("block-formation settings in a session of the server: a unit is still one block") { db =>
    val wire = session(db, "min_insert_block_size_rows" -> "1", "min_insert_block_size_bytes" -> "1", "max_insert_block_size" -> "7", "max_insert_block_size_bytes" -> "500",
      "use_strict_insert_block_limits" -> "1")
    run(Engines.over(db, Engines.Units, wire, Pace.system).use { engine =>
      engine.write(unit => (1 to 40).foreach(index => unit.put(row("item", f"key-$index%02d", "x" * 50)))).map { _ =>
        assertEquals(slots(db), Vector((1L, 1L, 41L, 1L)), "a unit's rows came in several blocks")
      }
    })
  }

  // With `use_query_cache` alone the server refuses the opening read (its clock is not a cacheable value), so the cache
  // is met here as a profile would have to carry it to pass that read.
  store.test("the query cache in a session of the server: a slot is read as it is, not as it was read before") { db =>
    val wire = session(db, "use_query_cache" -> "1", "query_cache_nondeterministic_function_handling" -> "'ignore'")
    val client = new ClickHouseClient(wire, db.name, ServerSuite.Statements, ServerSuite.queryIds)
    db.command(ControlTable.incarnation)
    db.command(ControlTable.control(db.name, ControlTable.StaleSeconds))
    ServerSuite.done(db.direct.execute(Statements.register("w")))
    def holders(): Answer[Vector[String]] = client.rows(Statements.slot(1))(_.texts("holders"))
    val before = holders()
    ServerSuite.done(db.direct.execute(Statements.commit(1, Rows.block(Header(1, 0, "landed", void = false, "w", now(db), Rows.Forever), Nil))))
    assertEquals((before, holders()), (Answer.Done(Vector(Vector.empty)), Answer.Done(Vector(Vector("landed")))))
  }
}
object ProfileSuite {
  /** A setting the engine sends with every statement, and another value of it as `SET` takes one: with each of them
    * the server answered a statement of the engine otherwise in the design's experiments 20 and 21.
    * `run_query_in_background` is not here: no session can set it (experiment 21 set it in a user's profile). */
  val Otherwise: List[(String, String)] = List(
    "use_query_cache" -> "1", "http_response_headers" -> "$${'X-ClickHouse-Query-Id':'of-a-session'}$$",
    "format" -> "'TSV'", "input_format" -> "'TSVWithNames'", "output_format" -> "'Null'", "output_format_json_array_of_rows" -> "1",
    "framing_output_format" -> "'JSONEachPacketString'", "compression" -> "'gz'",
    "empty_result_for_aggregation_by_empty_set" -> "1", "aggregate_functions_null_for_empty" -> "1",
    "limit" -> "1", "offset" -> "1", "order" -> "'1 DESC'", "sort" -> "'-1'", "select" -> "'1 AS x'",
    "additional_result_filter" -> "'0'", "additional_table_filters" -> "{'control':'0'}", "implicit_table_at_top_level" -> "'control'",
    "data_type_default_nullable" -> "1")
  /** Settings that the engine leaves to the profile because they change how an answer of several reads in one
    * statement is spelled and not what the engine reads of it: each of them answered the statement with another body
    * on 26.10.4.207 (the rows of the keys in another order; `/` without its backslash; 64-bit numbers in quotes). */
  val Spelled: List[(String, String)] = List("max_block_size" -> "1", "group_by_two_level_threshold" -> "1", "group_by_two_level_threshold_bytes" -> "1",
    "force_aggregation_in_order" -> "1", "serialize_string_in_memory_with_zero_byte" -> "0", "output_format_json_escape_forward_slashes" -> "0",
    "output_format_json_quote_64bit_integers" -> "1")
  /** Settings of how the server sends an answer, which the engine leaves to the profile: progress headers, at an
    * interval short enough for them to be sent before a statement of the suites ends; and the server's own switch for
    * what the engine asks for with every statement (`wait_end_of_query`). */
  val Delivery: List[List[(String, String)]] = List(
    List("send_progress_in_http_headers" -> "1", "http_headers_progress_interval_ms" -> "1"), List("http_wait_end_of_query" -> "1"))
}
