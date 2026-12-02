package ponygirls.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import java.util.concurrent.{ConcurrentHashMap, CopyOnWriteArrayList, Semaphore}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Random

/** The protocol under SIGKILL, as experiment 11 of the design: two writers that share nothing but the table move
  * amounts between accounts, a reader sums the balances at its snapshots, and the server is killed at moments the
  * writers' progress picks. The run is bounded by counts, of committed units and of kills, not by time. */
final class RandomisedSuite extends ServerSuite {
  import Engines.row

  private val Accounts = 10
  private val Start = 1000
  private val Kills = 5
  /** Units committed between two kills, and after the last one: drawn from this range. */
  private val Between = 25 to 60
  private val Outage = 20.millis
  override val munitTimeout: Duration = 5.minutes

  private enum Outcome { case Committed, Absent, Unknown }
  /** What the operation of a dropped scope throws, and the mark of the journal row such a scope wrote. */
  private object Refused extends RuntimeException("refused by the operation", null, false, false)
  private val Dropped = "-dropped"

  /** A wire that counts what the commit protocol met. */
  private final class Counting(inner: Wire) extends Wire {
    val (attempts, unknown, refused) = (new AtomicInteger, new AtomicInteger, new AtomicInteger)
    def send(request: WireRequest): WireAnswer =
      if (!request.query.contains("query" -> "INSERT INTO control FORMAT JSONEachRow")) inner.send(request)
      else {
        attempts.incrementAndGet()
        val answer = try inner.send(request) catch { case lost: WireLost => unknown.incrementAndGet(); throw lost }
        if (answer.exceptionCode.contains("469")) refused.incrementAndGet() else if (answer.status != 200) unknown.incrementAndGet()
        answer
      }
  }

  store.test("two writers, a reader and several SIGKILLs: every acknowledged unit is there, no refused one is, one header per slot, one chain, every snapshot whole") { db =>
    val total = Accounts.toLong * Start
    val log = new ConcurrentHashMap[String, Outcome]
    val totals = new CopyOnWriteArrayList[Long]
    val committed = new Semaphore(0)
    val stop = new AtomicBoolean(false)
    val random = new Random(11)
    val (wire0, wire1) = (new Counting(db.wire()), new Counting(db.wire()))
    val wires = List(wire0, wire1)

    def balances(unit: ReadView): Map[Int, Long] = unit.range(KeyRange("acct", "", None, Accounts + 1, reverse = false)).map(found => found.key.toInt -> found.body.toLong).toMap

    def writer(name: String, engine: ClickHouseEngine, seed: Int): IO[Unit] = {
      val choice = new Random(seed)
      def unit(number: Int): IO[Unit] = {
        val id = s"$name-$number"
        engine.write { view =>
          val held = balances(view)
          val List(from, to) = choice.shuffle((0 until Accounts).toList).take(2)
          val amount = choice.between(1, 51)
          if (held(from) < amount) false
          else {
            view.put(row("acct", from.toString, (held(from) - amount).toString))
            view.put(row("acct", to.toString, (held(to) + amount).toString))
            view.put(row("xfer", id, s"$from $to $amount"))
            true
          }
        }.attempt.flatMap {
          case Right(true) => IO { log.put(id, Outcome.Committed); committed.release() }
          case Right(false) => IO.unit
          case Left(StorageFailure(StorageFailureClass.OutcomeUnknown, _)) => IO { log.put(id, Outcome.Unknown); () }
          // After every other failure of the store but the engine's fault nothing of the unit exists.
          case Left(_: StorageFailure) => IO { log.put(id, Outcome.Absent); () }
          case Left(failure: ClickHouseFailure) if failure.kind != ClickHouseFailure.Kind.Fault =>
            IO { log.put(id, Outcome.Absent); () } *> IO.sleep(Outage).whenA(failure.kind == ClickHouseFailure.Kind.Unavailable)
          case Left(other) => IO.raiseError(other)
        }
      }
      def loop(number: Int): IO[Unit] = IO(stop.get).ifM(IO.unit, unit(number) *> loop(number + 1))
      loop(1)
    }

    def reader(engine: ClickHouseEngine): IO[Unit] = {
      val snapshot = engine.read { view =>
        val first = balances(view)
        // The same state again, key by key, later in the same unit.
        val again = (0 until Accounts).map(account => account -> view.get("acct", account.toString).fold(0L)(_.body.toLong)).toMap
        assertEquals(again, first, s"a reading unit saw two states at head ${view.head}")
        first.values.sum
      }.attempt.flatMap {
        case Right(sum) => IO { totals.add(sum); () }
        case Left(failure: ClickHouseFailure) if failure.kind == ClickHouseFailure.Kind.Unavailable => IO.sleep(Outage)
        case Left(other) => IO.raiseError(other)
      }
      def loop: IO[Unit] = IO(stop.get).ifM(IO.unit, snapshot *> loop)
      loop
    }

    /** The audit of experiment 11, on what the table holds now and what the writers were answered so far. */
    def audit(label: String): Unit = {
      val answered = log.asScala.toMap
      val headers = db.rows("SELECT seq, prev, void FROM control WHERE kind = 'commit' ORDER BY seq").map(r => (r.whole("seq"), r.whole("prev"), r.whole("void")))
      assertEquals(headers.map(_._1).distinct.size, headers.size, s"$label: a slot holds more than one header")
      assertEquals(Chain.check(None, headers.map((slot, prev, _) => Chain.Link(slot, prev))), Right(headers.lastOption.map(_._1)), s"$label: the headers are not one chain")
      val head = headers.last._1
      assertEquals(db.rows("SELECT seq FROM control GROUP BY seq HAVING uniqExact(_block_number) > 1").size, 0, s"$label: a unit's rows are in more than one block")
      val present = db.rows("SELECT key FROM control WHERE kind = 'xfer'").map(_.text("key")).toSet
      assertEquals(answered.collect { case (id, Outcome.Committed) if !present(id) => id }, Nil, s"$label: units answered as committed are missing")
      assertEquals(answered.collect { case (id, Outcome.Absent) if present(id) => id }, Nil, s"$label: units answered as not committed are present")
      val held = db.rows(s"SELECT key, argMax(body, seq) AS balance FROM control WHERE kind = 'acct' AND seq <= $head GROUP BY key").map(r => r.text("key").toInt -> r.text("balance").toLong).toMap
      assertEquals(held.values.sum, total, s"$label: the balances at the head")
      val replayed = db.rows(s"SELECT body FROM control WHERE kind = 'xfer' AND seq <= $head ORDER BY seq").foldLeft((0 until Accounts).map(_ -> Start.toLong).toMap) { (state, journal) =>
        val Array(from, to, amount) = journal.text("body").split(' ').map(_.toInt)
        state.updated(from, state(from) - amount).updated(to, state(to) + amount)
      }
      assertEquals(replayed, held, s"$label: replaying the journal rows does not give the balances")
      val journal = db.rows(s"SELECT count() AS rows FROM control WHERE kind = 'xfer' AND seq <= $head").head.whole("rows")
      assertEquals(journal, headers.count((slot, _, void) => void == 0 && slot <= head).toLong - 1, s"$label: journal rows and commits that are not void")
    }

    run({
      val engines = (Engines.over(db, Engines.Units, wire0, Pace.system), Engines.over(db, Engines.Units, wire1, Pace.system), Engines.engine(db, Engines.Units)).tupled
      engines.use { (first, second, reading) =>
        for {
          _ <- first.write(view => (0 until Accounts).foreach(account => view.put(row("acct", account.toString, Start.toString))))
          fibers <- List(writer("w0", first, 0), writer("w1", second, 1), reader(reading)).traverse(_.start)
          // Each kill comes when the writers have committed so many more units, wherever they are in the next ones.
          _ <- (1 to Kills).toList.traverse_ { kill =>
            IO.interruptible(committed.acquire(random.between(Between.start, Between.end + 1))) *>
              IO.blocking { db.server.kill(); db.server.start(); audit(s"after restart $kill") }
          }
          _ <- IO.interruptible(committed.acquire(random.between(Between.start, Between.end + 1)))
          _ <- IO(stop.set(true))
          _ <- fibers.traverse_(_.joinWithNever)
        } yield ()
      } *> IO.blocking {
        audit("writers stopped")
        val outcomes = log.asScala.values.groupBy(identity).view.mapValues(_.size).toMap.withDefaultValue(0)
        assertEquals(totals.asScala.toSet, Set(total), "a reader's snapshot did not sum to the constant total")
        assert(outcomes(Outcome.Committed) >= (Kills + 1) * Between.start && !totals.isEmpty)
        val headers = db.rows("SELECT count() AS headers, countIf(void = 1) AS void, max(seq) AS head FROM control WHERE kind = 'commit'").head
        println(s"RandomisedSuite: $Kills kills; units committed ${outcomes(Outcome.Committed)}, not committed ${outcomes(Outcome.Absent)}, outcome unknown ${outcomes(Outcome.Unknown)}; " +
          s"reader snapshots ${totals.size}; commit INSERTs ${wires.map(_.attempts.get).sum}, of unknown outcome ${wires.map(_.unknown.get).sum}, refused ${wires.map(_.refused.get).sum}; " +
          s"headers ${headers.whole("headers")}, void ${headers.whole("void")}, head ${headers.whole("head")}")
      }
    }.timeout(4.minutes).void)
  }

  // The kill case once more, with what slices X4 and X2 added to the engine in its generator: in one unit of three a
  // writer first makes a transfer inside a scope that is dropped, half of the transfers are made inside a scope that is
  // kept, and the writers and the reader read their accounts by several reads in one statement beside the same reads
  // one by one. The audit is the protocol's, and holds besides that the log has no row and no delete of a dropped scope.
  // A defect of a scope or of those reads fails this case and not the protocol's own, above.
  store.test("two writers whose units write inside scopes they drop or keep, a reader, and several SIGKILLs: the protocol's audit holds, nothing of a dropped scope is in the log, and several reads in one statement equal the same reads one by one") { db =>
    val total = Accounts.toLong * Start
    val log = new ConcurrentHashMap[String, Outcome]
    val totals = new CopyOnWriteArrayList[Long]
    val committed = new Semaphore(0)
    val stop = new AtomicBoolean(false)
    val random = new Random(11)
    val (wire0, wire1) = (new Counting(db.wire()), new Counting(db.wire()))
    val wires = List(wire0, wire1)

    def balances(unit: ReadView): Map[Int, Long] = unit.range(KeyRange("acct", "", None, Accounts + 1, reverse = false)).map(found => found.key.toInt -> found.body.toLong).toMap
    /** Several reads in one statement (ReadView.getAll) against the same reads one by one, in the unit's state, with
      * its own rows when it wrote any: every account and one that is not there, all accounts as a range and from
      * their end, and the last transfers of each writer. */
    def sameReads(unit: ReadView, where: String): Unit = {
      val keys = (0 to Accounts).map(account => "acct" -> account.toString) :+ ("xfer" -> "none")
      val ranges = Vector(KeyRange("acct", "", None, Accounts + 1, reverse = false), KeyRange("acct", "", Some("5"), 3, reverse = true),
        KeyRange("xfer", "w0-", None, 2, reverse = true), KeyRange("xfer", "w1-", None, 2, reverse = false))
      assertEquals(unit.getAll(keys, ranges), Found(keys.map(unit.get(_, _)).toVector, ranges.map(unit.range)), s"$where: several reads in one statement and the same reads one by one differ at head ${unit.head}")
    }

    def writer(name: String, engine: ClickHouseEngine, seed: Int): IO[Unit] = {
      val choice = new Random(seed)
      // What the scopes of this writer's units do. Drawn apart from the units' own choices, which stay those of a run
      // without scopes.
      val scopes = new Random(seed + 100)
      def unit(number: Int): IO[Unit] = {
        val id = s"$name-$number"
        engine.write { view =>
          val held = balances(view)
          val List(from, to) = choice.shuffle((0 until Accounts).toList).take(2)
          val amount = choice.between(1, 51)
          // In one unit of three, a transfer that its operation refuses after it was written: a scope that is dropped
          // (WriteView.attempt). Inside it the unit reads the scope's rows; afterwards nothing of it may be left, in
          // the unit's reads or in the log, whatever becomes of the unit.
          if (scopes.nextInt(3) == 0) {
            try view.attempt {
              view.put(row("acct", from.toString, (held(from) - amount - 1).toString))
              view.delete("acct", to.toString)
              view.put(row("xfer", id + Dropped, s"$from $to ${amount + 1}"))
              val inside = balances(view)
              assertEquals((inside.get(from), inside.get(to), inside.size), (Some(held(from) - amount - 1), None, Accounts - 1), s"unit $id read other rows than its scope's")
              throw Refused
            } catch { case Refused => () }
            assertEquals(balances(view), held, s"unit $id reads another state after a dropped scope")
          }
          def transfer(): Unit = {
            view.put(row("acct", from.toString, (held(from) - amount).toString))
            view.put(row("acct", to.toString, (held(to) + amount).toString))
            view.put(row("xfer", id, s"$from $to $amount"))
          }
          if (held(from) < amount) false
          else {
            // Half of the transfers are made inside a scope that is kept.
            if (scopes.nextBoolean()) view.attempt(transfer()) else transfer()
            // One unit in four reads its accounts once more, with its own rows, both ways.
            if (scopes.nextInt(4) == 0) sameReads(view, s"unit $id, after its writes")
            true
          }
        }.attempt.flatMap {
          case Right(true) => IO { log.put(id, Outcome.Committed); committed.release() }
          case Right(false) => IO.unit
          case Left(StorageFailure(StorageFailureClass.OutcomeUnknown, _)) => IO { log.put(id, Outcome.Unknown); () }
          // After every other failure of the store but the engine's fault nothing of the unit exists.
          case Left(_: StorageFailure) => IO { log.put(id, Outcome.Absent); () }
          case Left(failure: ClickHouseFailure) if failure.kind != ClickHouseFailure.Kind.Fault =>
            IO { log.put(id, Outcome.Absent); () } *> IO.sleep(Outage).whenA(failure.kind == ClickHouseFailure.Kind.Unavailable)
          case Left(other) => IO.raiseError(other)
        }
      }
      def loop(number: Int): IO[Unit] = IO(stop.get).ifM(IO.unit, unit(number) *> loop(number + 1))
      loop(1)
    }

    def reader(engine: ClickHouseEngine): IO[Unit] = {
      val snapshot = engine.read { view =>
        val first = balances(view)
        // The same state again, key by key, later in the same unit.
        val again = (0 until Accounts).map(account => account -> view.get("acct", account.toString).fold(0L)(_.body.toLong)).toMap
        assertEquals(again, first, s"a reading unit saw two states at head ${view.head}")
        sameReads(view, "a reading unit")
        first.values.sum
      }.attempt.flatMap {
        case Right(sum) => IO { totals.add(sum); () }
        case Left(failure: ClickHouseFailure) if failure.kind == ClickHouseFailure.Kind.Unavailable => IO.sleep(Outage)
        case Left(other) => IO.raiseError(other)
      }
      def loop: IO[Unit] = IO(stop.get).ifM(IO.unit, snapshot *> loop)
      loop
    }

    /** The audit of experiment 11, on what the table holds now and what the writers were answered so far. */
    def audit(label: String): Unit = {
      val answered = log.asScala.toMap
      val headers = db.rows("SELECT seq, prev, void FROM control WHERE kind = 'commit' ORDER BY seq").map(r => (r.whole("seq"), r.whole("prev"), r.whole("void")))
      assertEquals(headers.map(_._1).distinct.size, headers.size, s"$label: a slot holds more than one header")
      assertEquals(Chain.check(None, headers.map((slot, prev, _) => Chain.Link(slot, prev))), Right(headers.lastOption.map(_._1)), s"$label: the headers are not one chain")
      val head = headers.last._1
      assertEquals(db.rows("SELECT seq FROM control GROUP BY seq HAVING uniqExact(_block_number) > 1").size, 0, s"$label: a unit's rows are in more than one block")
      val present = db.rows("SELECT key FROM control WHERE kind = 'xfer'").map(_.text("key")).toSet
      assertEquals(present.filter(_.endsWith(Dropped)), Set.empty[String], s"$label: rows of dropped scopes are in the log")
      assertEquals(db.rows("SELECT count() AS rows FROM control WHERE deleted = 1").map(_.whole("rows")), Vector(0L), s"$label: deletes of dropped scopes are in the log")
      assertEquals(answered.collect { case (id, Outcome.Committed) if !present(id) => id }, Nil, s"$label: units answered as committed are missing")
      assertEquals(answered.collect { case (id, Outcome.Absent) if present(id) => id }, Nil, s"$label: units answered as not committed are present")
      val held = db.rows(s"SELECT key, argMax(body, seq) AS balance FROM control WHERE kind = 'acct' AND seq <= $head GROUP BY key").map(r => r.text("key").toInt -> r.text("balance").toLong).toMap
      assertEquals(held.values.sum, total, s"$label: the balances at the head")
      val replayed = db.rows(s"SELECT body FROM control WHERE kind = 'xfer' AND seq <= $head ORDER BY seq").foldLeft((0 until Accounts).map(_ -> Start.toLong).toMap) { (state, journal) =>
        val Array(from, to, amount) = journal.text("body").split(' ').map(_.toInt)
        state.updated(from, state(from) - amount).updated(to, state(to) + amount)
      }
      assertEquals(replayed, held, s"$label: replaying the journal rows does not give the balances")
      val journal = db.rows(s"SELECT count() AS rows FROM control WHERE kind = 'xfer' AND seq <= $head").head.whole("rows")
      assertEquals(journal, headers.count((slot, _, void) => void == 0 && slot <= head).toLong - 1, s"$label: journal rows and commits that are not void")
    }

    run({
      val engines = (Engines.over(db, Engines.Units, wire0, Pace.system), Engines.over(db, Engines.Units, wire1, Pace.system), Engines.engine(db, Engines.Units)).tupled
      engines.use { (first, second, reading) =>
        for {
          _ <- first.write(view => (0 until Accounts).foreach(account => view.put(row("acct", account.toString, Start.toString))))
          fibers <- List(writer("w0", first, 0), writer("w1", second, 1), reader(reading)).traverse(_.start)
          // Each kill comes when the writers have committed so many more units, wherever they are in the next ones.
          _ <- (1 to Kills).toList.traverse_ { kill =>
            IO.interruptible(committed.acquire(random.between(Between.start, Between.end + 1))) *>
              IO.blocking { db.server.kill(); db.server.start(); audit(s"after restart $kill") }
          }
          _ <- IO.interruptible(committed.acquire(random.between(Between.start, Between.end + 1)))
          _ <- IO(stop.set(true))
          _ <- fibers.traverse_(_.joinWithNever)
        } yield ()
      } *> IO.blocking {
        audit("writers stopped")
        val outcomes = log.asScala.values.groupBy(identity).view.mapValues(_.size).toMap.withDefaultValue(0)
        assertEquals(totals.asScala.toSet, Set(total), "a reader's snapshot did not sum to the constant total")
        assert(outcomes(Outcome.Committed) >= (Kills + 1) * Between.start && !totals.isEmpty)
        val headers = db.rows("SELECT count() AS headers, countIf(void = 1) AS void, max(seq) AS head FROM control WHERE kind = 'commit'").head
        println(s"RandomisedSuite: $Kills kills; units committed ${outcomes(Outcome.Committed)}, not committed ${outcomes(Outcome.Absent)}, outcome unknown ${outcomes(Outcome.Unknown)}; " +
          s"reader snapshots ${totals.size}; commit INSERTs ${wires.map(_.attempts.get).sum}, of unknown outcome ${wires.map(_.unknown.get).sum}, refused ${wires.map(_.refused.get).sum}; " +
          s"headers ${headers.whole("headers")}, void ${headers.whole("void")}, head ${headers.whole("head")}")
      }
    }.timeout(4.minutes).void)
  }

  // The generator of a log of its own for the reads: units of puts and deletes over two kinds, some inside scopes that
  // are kept or dropped, with keys whose bytes, code units and prefixes order differently. No kill: its subject is what
  // the reads return, at every head and inside every unit.
  store.test("several reads in one statement equal the same reads one by one at every head of a randomised log, with a unit's own rows and across its scopes; the log is the model's") { db =>
    val random = new Random(4)
    val kinds = Vector("a", "b")
    // NUL, a letter of two bytes, the last character of three bytes and one of four: U+FFFF is before U+1F600 by bytes and after it by code units.
    val alphabet = Vector("a", "b", "/", "\u0000", "é", "\uffff", "😀")
    def text(least: Int, most: Int): String = Vector.fill(random.between(least, most + 1))(alphabet(random.nextInt(alphabet.size))).mkString
    def kind(): String = kinds(random.nextInt(kinds.size))
    def range(): KeyRange = KeyRange(kind(), text(0, 2), Option.when(random.nextInt(3) == 0)(text(0, 3)), if (random.nextInt(4) == 0) 1000 else random.between(1, 5), random.nextBoolean())
    var reads = 0
    // What is compared is written with every character outside printable ASCII as its code: one text for one key, and a
    // failure's report holds no character that a report cannot.
    def shown(text: String): String = text.flatMap(char => if (char >= ' ' && char < 127 && char != '\\') char.toString else f"\\u${char.toInt}%04x")
    def rows(found: Found): Found = Found(found.rows.map(_.map(row => row.copy(key = shown(row.key)))), found.ranges.map(_.map(row => row.copy(key = shown(row.key)))))
    def compare(unit: ReadView, where: String): Unit = {
      val keys = Vector.fill(random.nextInt(7))(kind() -> text(1, 3))
      val ranges = Vector.fill(random.nextInt(5))(range())
      reads += 1
      assertEquals(rows(unit.getAll(keys, ranges)), rows(Found(keys.map(unit.get(_, _)), ranges.map(unit.range))),
        s"$where, head ${unit.head}: keys ${keys.map((kind, key) => kind -> shown(key))} ranges ${ranges.map(range => range.copy(prefix = shown(range.prefix), beyond = range.beyond.map(shown)))}")
    }
    /** The model: the rows a unit would leave, by kind and key. */
    var model = Map.empty[(String, String), String]
    def state(unit: ReadView): Map[(String, String), String] =
      kinds.flatMap(kind => unit.range(KeyRange(kind, "", None, 100000, reverse = false))).map(found => (found.kind, shown(found.key)) -> found.body).toMap
    run(Engines.engine(db, Engines.Units).use { engine =>
      (1 to 40).toList.traverse_ { number =>
        engine.write { unit =>
          var pending = model
          def write(): Unit = {
            val (ofKind, key) = (kind(), text(1, 3))
            if (random.nextInt(4) == 0) { unit.delete(ofKind, key); pending -= ((ofKind, shown(key))) }
            else { val body = s"$number-${random.nextInt(1000)}"; unit.put(row(ofKind, key, body)); pending += (ofKind, shown(key)) -> body }
          }
          compare(unit, s"unit $number before its writes")
          (1 to random.nextInt(10)).foreach { _ =>
            random.nextInt(4) match {
              case 0 =>
                // A scope that is dropped: the model keeps what it held before.
                val before = pending
                try unit.attempt { (1 to random.between(1, 5)).foreach(_ => write()); compare(unit, s"unit $number inside a scope"); throw Refused } catch { case Refused => pending = before }
              case 1 => unit.attempt((1 to random.between(1, 4)).foreach(_ => write()))
              case _ => write()
            }
          }
          compare(unit, s"unit $number after its writes")
          assertEquals(state(unit), pending, s"unit $number reads other rows than it wrote")
          model = pending
        } *> engine.read { unit =>
          compare(unit, s"a reading unit after unit $number")
          assertEquals(state(unit), model, s"the log after unit $number is not the model's")
        }
      }
    })
    assert(reads >= 120 && model.nonEmpty, s"$reads comparisons over ${model.size} rows")
  }

  override protected def run[A](io: IO[A]): A = {
    import cats.effect.unsafe.implicits.global
    io.unsafeRunSync()
  }
}
