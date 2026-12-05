package ponygirls.clickhouse

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import java.util.concurrent.CountDownLatch
import scala.concurrent.duration.*

/** The commit protocol of design 5.2 with its faults forced one by one against the owned server: answers dropped,
  * requests lost, held or paused by a proxy between the engine and the server, and the server killed by its control
  * command. Each case says which attempt meets which fault; nothing is left to timing but in the two cases of a
  * block that the server holds, which verify their schedule ([[whileHeld]]). */
final class FaultSuite extends ServerSuite {
  import Engines.{row, await}

  private def proxied(db: TestDatabase, units: UnitLimits): Resource[IO, (ClickHouseEngine, FaultProxy)] = for {
    proxy <- Resource.fromAutoCloseable(IO(new FaultProxy(db.server.uri)))
    engine <- Engines.over(db, units, db.wire(proxy.uri), Pace.system)
  } yield (engine, proxy)

  private def now(db: TestDatabase): Long = db.rows("SELECT toUnixTimestamp64Milli(now64(3)) AS now").head.whole("now")
  private def passed(db: TestDatabase, instant: Long): Unit = while (now(db) <= instant) Thread.sleep(20)
  /** The rows of one slot: kind, key, body, void. */
  private def slot(db: TestDatabase, slot: Long): Vector[(String, String, String, Long)] =
    db.rows(s"SELECT kind, key, body, void FROM control WHERE seq = $slot ORDER BY kind, key").map(r => (r.text("kind"), r.text("key"), r.text("body"), r.whole("void")))
  private def header(slot: Long, void: Long): (String, String, String, Long) = ("commit", Rows.slotKey(slot), "", void)
  private def headers(db: TestDatabase): Vector[(Long, Long, Long)] =
    db.rows("SELECT seq, prev, void FROM control WHERE kind = 'commit' ORDER BY seq").map(r => (r.whole("seq"), r.whole("prev"), r.whole("void")))
  private def commits(proxy: FaultProxy): Int = proxy.calls.count(FaultProxy.commit)
  /** The read of a slot with the recorded floor, in one statement: what decides a slot after a refusal by the check
    * of the head, and a slot that was read empty. */
  private def vacancyRead(call: WireCall): Boolean = call.text.startsWith("SELECT groupArrayIf(commit_id")
  private val nothing: () => Unit = () => ()

  store.test("the answer to a block is lost: the block is repeated unchanged and the unit is committed once") { db =>
    run(proxied(db, Engines.Units).use { (engine, proxy) =>
      for {
        _ <- engine.write(_.put(row("item", "a", "base")))
        _ <- IO(proxy.arm(FaultProxy.commit, Fault.DropAnswer(nothing)))
        answer <- engine.write { unit => unit.put(row("item", "a", "repeated")); unit.put(row("item", "b", "repeated")); "done" }
      } yield {
        assertEquals((answer, proxy.unused), ("done", 0))
        assertEquals(slot(db, 2), Vector(header(2, 0), ("item", "a", "repeated", 0L), ("item", "b", "repeated", 0L)))
        val sent = proxy.calls.filter(FaultProxy.commit).takeRight(2)
        assert(java.util.Arrays.equals(sent(0).body, sent(1).body) && sent.map(FaultProxy.token).distinct == List(Some("slot-2")), "the repeat is the same block under the same token")
        assertEquals(sent.map(_.parameter("query_id")).distinct.size, 2, "each attempt travels under a query id of its own")
        assertEquals(headers(db), Vector((1L, 0L, 0L), (2L, 1L, 0L)))
        // The repeat is refused by the server's check of the head, which the unit's own block moved: the read that
        // finds the unit committed is the slot's with the recorded floor, and the read-back of a 200 is not sent.
        assert(vacancyRead(proxy.calls.last) && !proxy.calls.takeRight(2).exists(FaultProxy.slotRead), "the read after the repeat is not the slot's with the recorded floor")
      }
    })
  }

  // Real time against the server's clock: the lease is an instant of that clock.
  store.test("the first attempt landed and its answer was lost; the repeat, which arrives after the lease has ended, is refused by the server's check of the head, which the unit's own block moved: the unit is committed") { db =>
    run(proxied(db, Engines.Units).use { (engine, proxy) =>
      val (parked, gate) = (new CountDownLatch(1), new CountDownLatch(1))
      for {
        _ <- IO { proxy.arm(FaultProxy.commit, Fault.DropAnswer(nothing)); proxy.arm(FaultProxy.commit, Fault.Pause(parked, gate)) }
        unit <- engine.write { unit => unit.relyOnLease(unit.stamp + 1500); unit.put(row("item", "a", "landed")); unit.stamp }.start
        // The repeat waits in the proxy until the lease has ended.
        _ <- IO.blocking { await(parked); passed(db, now(db) + 1500); gate.countDown() }
        stamp <- unit.joinWithNever
      } yield {
        assertEquals(proxy.unused, 0)
        assertEquals(slot(db, 1), Vector(header(1, 0), ("item", "a", "landed", 0L)))
        assertEquals((commits(proxy), stamp > 0), (2, true), "the first attempt, the refused repeat, and no void header")
      }
    })
  }

  // Real time against the server's clock: the lease is an instant of that clock.
  store.test("the first attempt was lost; the repeat is refused by `lease`: the slot is closed by a void header and the unit is absent") { db =>
    run(proxied(db, Engines.Units).use { (engine, proxy) =>
      val (parked, gate) = (new CountDownLatch(1), new CountDownLatch(1))
      for {
        _ <- engine.write(_.put(row("item", "a", "base")))
        _ <- IO { proxy.arm(FaultProxy.commit, Fault.DropRequest); proxy.arm(FaultProxy.commit, Fault.Pause(parked, gate)) }
        unit <- Engines.code(engine.write { unit => unit.relyOnLease(unit.stamp + 1500); unit.put(row("item", "a", "lost")) }).start
        _ <- IO.blocking { await(parked); passed(db, now(db) + 1500); gate.countDown() }
        lost <- unit.joinWithNever
        next <- engine.write { unit => unit.put(row("item", "a", "next")); unit.head }
      } yield {
        assertEquals((lost, proxy.unused), (Left("lease-ended"), 0))
        assertEquals(slot(db, 2), Vector(header(2, 1)), "the slot holds the void header and nothing else")
        assertEquals(next, 2L, "the void header is the head")
        assertEquals(headers(db), Vector((1L, 0L, 0L), (2L, 1L, 1L), (3L, 2L, 0L)))
        assertEquals(db.rows("SELECT count() AS rows FROM control WHERE body = 'lost'").map(_.whole("rows")), Vector(0L))
      }
    })
  }

  store.test("a slot whose token is used up without a block: the unit takes the next slot with the same prev") { db =>
    run(proxied(db, Engines.Units).use { (engine, proxy) =>
      for {
        _ <- engine.write(_.put(row("item", "a", "base")))
        // What a server killed between the token's record and the part leaves (design 2.2): made here by a block under
        // the slot's token whose rows are then removed.
        _ <- IO.blocking {
          ServerSuite.done(db.direct.execute(Statements.register("burner")))
          ServerSuite.done(db.direct.execute(Statements.commit(2, Rows.block(Header(2, 1, "burnt", void = false, "burner", now(db), Rows.Forever), Nil))))
          db.command("DELETE FROM control WHERE seq = 2")
          assertEquals(slot(db, 2), Vector.empty)
        }
        _ <- engine.write(_.put(row("item", "a", "after the gap")))
        next <- engine.write { unit => unit.put(row("item", "a", "next")); unit.head }
      } yield {
        assertEquals(slot(db, 3), Vector(header(3, 0), ("item", "a", "after the gap", 0L)))
        assertEquals((slot(db, 2), next), (Vector.empty, 3L))
        assertEquals(headers(db), Vector((1L, 0L, 0L), (3L, 1L, 0L), (4L, 3L, 0L)), "the slot numbers have a gap, the chain has none")
      }
    })
  }

  store.test("the server is killed after the part was added and before the answer: the unit is committed") { db =>
    run(proxied(db, Engines.Units).use { (engine, proxy) =>
      val killed = new CountDownLatch(1)
      for {
        _ <- engine.write(_.put(row("item", "a", "base")))
        _ <- IO(proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => { db.server.kill(); killed.countDown() })))
        unit <- engine.write { unit => unit.put(row("item", "a", "acknowledged by a dead server")); "done" }.start
        _ <- IO.blocking { await(killed); db.server.start() }
        answer <- unit.joinWithNever
        next <- engine.write { unit => unit.put(row("item", "a", "next")); unit.head }
      } yield {
        assertEquals((answer, next), ("done", 2L))
        assertEquals(slot(db, 2), Vector(header(2, 0), ("item", "a", "acknowledged by a dead server", 0L)))
        val writers = db.rows("SELECT writer FROM control WHERE kind = 'commit' ORDER BY seq").map(_.text("writer"))
        assertEquals((writers(0) == writers(1), writers(1) == writers(2)), (true, false), "a fresh session id after the restart")
        assertEquals(headers(db), Vector((1L, 0L, 0L), (2L, 1L, 0L), (3L, 2L, 0L)))
      }
    })
  }

  store.test("the server is killed before the part is added: the unit is absent and its slot is free") { db =>
    run(proxied(db, Engines.Units).use { (engine, proxy) =>
      val held = new Held
      val (parked, gate) = (new CountDownLatch(1), new CountDownLatch(1))
      for {
        _ <- engine.write(_.put(row("item", "a", "base")))
        // The first attempt reaches the server without its last bytes; the repeat waits in the proxy until the server is dead.
        _ <- IO { proxy.arm(FaultProxy.commit, Fault.Hold(held)); proxy.arm(FaultProxy.commit, Fault.Pause(parked, gate)) }
        unit <- Engines.code(engine.write(_.put(row("item", "a", "never whole at the server")))).start
        _ <- IO.blocking { await(held.arrived); await(parked); db.server.kill(); gate.countDown(); held.abandon(); db.server.start() }
        absent <- unit.joinWithNever
        next <- engine.write { unit => unit.put(row("item", "a", "next")); unit.head }
      } yield {
        assertEquals((absent, next), (Left("store-unavailable"), 1L))
        assertEquals(slot(db, 2), Vector(header(2, 0), ("item", "a", "next", 0L)))
        assertEquals(headers(db), Vector((1L, 0L, 0L), (2L, 1L, 0L)))
      }
    })
  }

  store.test("a 200 that cannot be read on the read-back, cut short and not the server's: the slot is read again and the unit is committed") { db =>
    run(proxied(db, Engines.Units).use { (engine, proxy) =>
      for {
        _ <- IO { proxy.arm(FaultProxy.slotRead, Fault.Garble("{\"commit_id\":\"")); proxy.arm(FaultProxy.slotRead, Fault.Replace(FaultProxy.Foreign)) }
        answer <- engine.write { unit => unit.put(row("item", "a", "read back twice in vain")); "done" }
        next <- engine.write { unit => unit.put(row("item", "a", "next")); unit.head }
      } yield {
        assertEquals((answer, next, proxy.unused), ("done", 1L, 0))
        assertEquals(headers(db), Vector((1L, 0L, 0L), (2L, 1L, 0L)))
        assertEquals(commits(proxy), 2, "the block was sent once per unit")
      }
    })
  }

  // Real time against the server's clock: the lease is an instant of that clock.
  store.test("a 200 that cannot be read on the slot read and on the stamp of the close: both are asked again before the void header") { db =>
    run(proxied(db, Engines.Units).use { (engine, proxy) =>
      val (parked, gate) = (new CountDownLatch(1), new CountDownLatch(1))
      for {
        _ <- engine.write(_.put(row("item", "a", "base")))
        _ <- IO {
          proxy.arm(FaultProxy.commit, Fault.DropRequest)
          proxy.arm(FaultProxy.commit, Fault.Pause(parked, gate))
          proxy.arm(FaultProxy.slotRead, Fault.Replace(FaultProxy.Foreign))
          // And once more as the server's own answer without any row.
          proxy.arm(FaultProxy.slotRead, Fault.Garble(""))
        }
        unit <- Engines.code(engine.write { unit => unit.relyOnLease(unit.stamp + 1500); unit.put(row("item", "a", "lost")) }).start
        // The close reads the head and the stamp by the statement of the opening read: its two faults are armed once the
        // unit has opened and its repeat waits, cut short and then as the server's own answer without any row.
        _ <- IO.blocking {
          await(parked)
          proxy.arm(FaultProxy.headRead, Fault.Garble("{\"head\":1,\"stamp\":"))
          proxy.arm(FaultProxy.headRead, Fault.Garble(""))
          passed(db, now(db) + 1500)
          gate.countDown()
        }
        lost <- unit.joinWithNever
        next <- engine.write { unit => unit.put(row("item", "a", "next")); unit.head }
      } yield {
        assertEquals((lost, next, proxy.unused), (Left("lease-ended"), 2L, 0))
        assertEquals(slot(db, 2), Vector(header(2, 1)))
        assertEquals(headers(db), Vector((1L, 0L, 0L), (2L, 1L, 1L), (3L, 2L, 0L)))
      }
    })
  }

  store.test("a snapshot read answered by a 200 that cannot be read fails the unit, whatever its work makes of it") { db =>
    run(proxied(db, Engines.Units).use { (engine, proxy) =>
      for {
        _ <- engine.write(_.put(row("item", "a", "base")))
        _ <- IO(proxy.arm(FaultProxy.pointRead, Fault.Replace(FaultProxy.Foreign)))
        swallowed <- Engines.code(engine.write { unit =>
          try unit.get("item", "a") catch { case scala.util.control.NonFatal(_) => None }
          unit.put(row("item", "a", "written after a failed read"))
        })
        kept <- engine.read(unit => (unit.head, unit.get("item", "a").map(_.body)))
      } yield assertEquals((swallowed, kept, commits(proxy), proxy.unused), (Left("store-unavailable"), (1L, Some("base")), 1, 0))
    })
  }

  store.test("a snapshot read answered 200 without a row by an intermediary that did not pass it on is not 'nothing found': the unit fails and writes nothing") { db =>
    run(proxied(db, Engines.Units).use { (engine, proxy) =>
      for {
        _ <- engine.write(_.put(row("item", "a", "base")))
        _ <- IO(proxy.arm(FaultProxy.pointRead, Fault.Invent("")))
        missed <- Engines.code(engine.write { unit => if (unit.get("item", "a").isEmpty) unit.put(row("item", "a", "written over a row that was not seen")) })
        kept <- engine.read(unit => (unit.head, unit.get("item", "a").map(_.body)))
      } yield assertEquals((missed, kept, commits(proxy), proxy.unused), (Left("store-unavailable"), (1L, Some("base")), 1, 0))
    })
  }

  // A 200 of the server without a row is well-formed: what a server answers whose profile breaks a statement off at a
  // limit instead of failing it, or leaves an aggregate over nothing without its row (ProfileSuite).
  store.test("an empty 200 on the read-back after the block landed is no answer: the unit is committed once, in its own slot") { db =>
    run(proxied(db, Engines.Units).use { (engine, proxy) =>
      for {
        _ <- IO(proxy.arm(FaultProxy.slotRead, Fault.Garble("")))
        answer <- Engines.code(engine.write(_.put(row("item", "a", "landed in slot 1"))))
        landed <- IO.blocking(headers(db))
        _ <- IO(assertEquals((answer, landed), (Right(()), Vector((1L, 0L, 0L))), "the block that landed in slot 1 was sent again for slot 2 with the same prev"))
        next <- engine.write { unit => unit.put(row("item", "a", "next")); unit.head }
      } yield assertEquals((next, headers(db), proxy.unused), (1L, Vector((1L, 0L, 0L), (2L, 1L, 0L)), 0))
    })
  }

  // Real time against the server's clock: the lease is an instant of that clock.
  store.test("an empty 200 on the read of the slot that follows a refusal by the check of the head, after the first attempt landed, is no answer: the read is made again and the unit is reported committed") { db =>
    run(proxied(db, Engines.Units).use { (engine, proxy) =>
      val (parked, gate) = (new CountDownLatch(1), new CountDownLatch(1))
      for {
        _ <- IO {
          proxy.arm(FaultProxy.commit, Fault.DropAnswer(nothing))
          proxy.arm(FaultProxy.commit, Fault.Pause(parked, gate))
          // The repeat is refused by the check of the head, which the unit's own block moved: the read of the slot
          // with the recorded floor decides, and is answered so twice. (The close's two slot reads were, while the
          // repeat was refused by `lease`.)
          (1 to 2).foreach(_ => proxy.arm(vacancyRead, Fault.Garble("")))
        }
        unit <- Engines.code(engine.write { unit => unit.relyOnLease(unit.stamp + 1500); unit.put(row("item", "a", "landed")) }).start
        _ <- IO.blocking { await(parked); passed(db, now(db) + 1500); gate.countDown() }
        answer <- unit.joinWithNever
      } yield {
        assertEquals((answer, slot(db, 1)), (Right(()), Vector(header(1, 0), ("item", "a", "landed", 0L))), "the unit is in its slot and was reported as not committed")
        assertEquals((headers(db), proxy.unused), (Vector((1L, 0L, 0L)), 0))
      }
    })
  }

  // What a proxy or a load balancer before the server can do: answer 200 by itself. The slot's token is then unused on
  // the server, and a writer that took the empty slot for a used-up token would commit in the next one from the same head.
  store.test("a commit answered 200 by an intermediary that did not pass it on is not acknowledged: the block is sent again, and of two writers at one head one commits") { db =>
    run((proxied(db, Engines.Units), Engines.engine(db, Engines.Units)).tupled.use { case ((first, proxy), second) =>
      val (opened, committed) = (new CountDownLatch(1), new CountDownLatch(1))
      for {
        _ <- first.write(_.put(row("item", "a", "base")))
        _ <- IO(proxy.arm(FaultProxy.commit, Fault.Invent("")))
        // The second writer reads head 1 and commits only after the first has been answered.
        other <- Engines.code(second.write { unit => opened.countDown(); await(committed); unit.put(row("item", "a", "of the second, read at " + unit.head)) }).start
        _ <- IO.blocking(await(opened))
        one <- Engines.code(first.write(_.put(row("item", "a", "of the first"))))
        _ <- IO(committed.countDown())
        two <- other.joinWithNever
        landed <- IO.blocking(headers(db))
        next <- Engines.code(first.write(_.put(row("item", "a", "next"))))
      } yield {
        assertEquals(landed, Vector((1L, 0L, 0L), (2L, 1L, 0L)), "two units were committed from head 1: two headers name the same prev")
        assertEquals((one, two, next, proxy.unused), (Right(()), Left("conflict-with-writer"), Right(()), 0))
        assertEquals(commits(proxy), 4, "the base, the block the intermediary answered, the same block again, the next unit")
        val sent = proxy.calls.filter(FaultProxy.commit).slice(1, 3)
        assert(java.util.Arrays.equals(sent(0).body, sent(1).body) && sent.map(FaultProxy.token).distinct == List(Some("slot-2")), "the repeat is the same block under the same token")
      }
    })
  }

  // The case the first version of the design got wrong (5.2, "Changed after review").
  store.test("a first attempt held back inside the restarted server until after the writer registered again is refused, and the unit is absent") { db =>
    run(proxied(db, Engines.Units).use { (engine, proxy) =>
      val held = new Held
      for {
        _ <- engine.write(_.put(row("item", "a", "base")))
        _ <- IO.blocking { db.server.kill(); db.server.start() }
        _ <- IO(proxy.arm(FaultProxy.commit, Fault.Hold(held)))
        // The first attempt waits inside the new incarnation; the repeat is refused `registered`; the writer registers
        // again and reads the slot once. Then the held attempt is evaluated, with the slot still free.
        reported <- Engines.code(engine.write(_.put(row("item", "a", "held"))))
        late <- IO.blocking(held.release())
        present <- IO.blocking(db.rows("SELECT count() AS rows FROM control WHERE body = 'held'").head.whole("rows"))
        next <- engine.write { unit => unit.put(row("item", "b", "after the registration")); unit.head }
      } yield {
        assertEquals(reported, Left("store-unavailable"))
        assertEquals(present, 0L, s"the unit reported as not committed is in the table; the held INSERT was answered ${late.take(15)}")
        assert(late.startsWith("HTTP/1.1 500") && late.contains("Constraint `registered`"), s"the held INSERT was not refused `registered`: ${late.take(200)}")
        assertEquals(next, 1L)
        assertEquals(slot(db, 2), Vector(header(2, 0), ("item", "b", "after the registration", 0L)))
        assertEquals(headers(db), Vector((1L, 0L, 0L), (2L, 1L, 0L)))
      }
    })
  }

  // Real time: the unit's duration, given short through the engine's configuration (and the table's bound with it).
  store.test("a commit in doubt at the unit's deadline is answered outcome-unknown; no other writing unit starts until it is resolved") { db =>
    val short = Engines.Units.copy(duration = 2.seconds)
    run(proxied(db, short).use { (engine, proxy) =>
      val killed = new CountDownLatch(1)
      @volatile var secondRan = false
      for {
        _ <- engine.write(_.put(row("item", "a", "base")))
        _ <- IO(proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => { db.server.kill(); killed.countDown() })))
        started <- IO.monotonic
        first <- Engines.code(engine.write(_.put(row("item", "a", "in doubt")))).start
        _ <- IO.blocking(await(killed))
        second <- Engines.arriving(engine) { unit => secondRan = true; unit.get("item", "a").map(_.body) }
        // The server stays down beyond the unit's deadline.
        unknown <- first.joinWithNever
        answered <- IO.monotonic
        waiting <- IO(secondRan)
        _ <- IO.blocking(db.server.start())
        seen <- second
      } yield {
        assertEquals(unknown, Left("outcome-unknown"))
        // Not before the deadline. That it is told at the deadline and not later is UnitMachineSuite's, against a clock
        // the test moves: the time a loaded host takes beyond the deadline is not the engine's.
        assert(answered - started >= short.duration, s"answered after ${answered - started}, before the unit's deadline")
        assertEquals(waiting, false, "a writing unit started while the commit before it was in doubt")
        assertEquals(seen, Some("in doubt"), "the unit in doubt had landed: the next unit reads it")
        assertEquals(headers(db), Vector((1L, 0L, 0L), (2L, 1L, 0L)))
      }
    })
  }

  // Real time against the server's clock: the table's `not_stale` bound, given short through the engine's configuration.
  store.test("a lost attempt whose repeat comes after the bound: outcome-unknown at the deadline, then the slot is closed by a void header") { db =>
    val short = Engines.Units.copy(duration = 2.seconds)
    run(proxied(db, short).use { (engine, proxy) =>
      val (parked, gate) = (new CountDownLatch(2), new CountDownLatch(1))
      @volatile var stamp = 0L
      for {
        _ <- engine.write(_.put(row("item", "a", "base")))
        // The first attempt is lost. The second waits in the proxy and is given up by the engine at the unit's deadline;
        // the third waits there too, until the server's clock has passed the table's bound.
        _ <- IO { proxy.arm(FaultProxy.commit, Fault.DropRequest); (1 to 2).foreach(_ => proxy.arm(FaultProxy.commit, Fault.Pause(parked, gate))) }
        unknown <- Engines.code(engine.write { unit => stamp = unit.stamp; unit.put(row("item", "a", "stale")) })
        _ <- IO.blocking { await(parked); passed(db, stamp + short.duration.toMillis); gate.countDown() }
        next <- engine.write { unit => unit.put(row("item", "a", "next")); unit.head }
      } yield {
        assertEquals((unknown, next, proxy.unused), (Left("outcome-unknown"), 2L, 0))
        assertEquals(slot(db, 2), Vector(header(2, 1)))
        assertEquals(headers(db), Vector((1L, 0L, 0L), (2L, 1L, 1L), (3L, 2L, 0L)))
        assertEquals(db.rows("SELECT count() AS rows FROM control WHERE body = 'stale'").map(_.whole("rows")), Vector(0L))
      }
    })
  }

  // Real time: the unit's duration, given short through the engine's configuration (and the table's bound with it).
  store.test("the restart exit keeps the caller's deadline: while its registration is not answered the caller is told outcome-unknown at the unit's deadline, and the unit is resolved once the server answers") { db =>
    val short = Engines.Units.copy(duration = 2.seconds)
    def registration(call: WireCall): Boolean = call.parameter("query").contains("INSERT INTO incarnation FORMAT JSONEachRow")
    run(proxied(db, short).use { (engine, proxy) =>
      val (parked, gate) = (new CountDownLatch(1), new CountDownLatch(1))
      val (registering, answered) = (new CountDownLatch(1), new CountDownLatch(1))
      (for {
        _ <- engine.write(_.put(row("item", "a", "base")))
        // The first attempt is lost. The repeat waits in the proxy until the server has forgotten the writer, which is
        // what a restart leaves of `incarnation`, and is then refused `registered`. The registration of the restart
        // exit waits in the proxy as well.
        _ <- IO { proxy.arm(FaultProxy.commit, Fault.DropRequest); proxy.arm(FaultProxy.commit, Fault.Pause(parked, gate)); proxy.arm(registration, Fault.Pause(registering, answered)) }
        started <- IO.monotonic
        unit <- Engines.code(engine.write(_.put(row("item", "a", "in doubt")))).start
        _ <- IO.blocking { await(parked); db.command("TRUNCATE TABLE incarnation"); gate.countDown(); await(registering) }
        // The caller is answered while that registration is still held.
        told <- unit.joinWithNever.timeout(short.duration + 8.seconds)
        waited <- IO.monotonic.map(_ - started)
        held <- IO(answered.getCount)
        _ <- IO(answered.countDown())
        next <- engine.write { unit => unit.put(row("item", "a", "next")); unit.head }
      } yield {
        assertEquals((told, held), (Left("outcome-unknown"), 1L))
        assert(waited >= short.duration, s"answered after $waited, before the unit's deadline")
        assertEquals((next, headers(db), proxy.unused), (1L, Vector((1L, 0L, 0L), (2L, 1L, 0L)), 0))
        assertEquals(db.rows("SELECT count() AS rows FROM control WHERE body = 'in doubt'").map(_.whole("rows")), Vector(0L))
      }).guarantee(IO(answered.countDown()))
    })
  }

  // A unit with a dropped scope (WriteView.attempt) under the faults of a commit: it is a unit like any other.

  private final class Refusal extends RuntimeException("refused by the operation")
  /** A unit that writes inside a scope it then drops, and the rest outside it. */
  private def scoped(rest: String)(unit: WriteView): Unit = {
    unit.put(row("item", "a", rest))
    try unit.attempt { unit.put(row("item", "a", "dropped")); unit.put(row("item", "dropped", "dropped")); unit.delete("item", "kept"); throw new Refusal }
    catch { case _: Refusal => () }
    unit.put(row("item", "b", rest))
  }
  private def dropped(db: TestDatabase): Long = db.rows("SELECT count() AS rows FROM control WHERE body = 'dropped' OR key = 'dropped' OR deleted = 1").head.whole("rows")

  // Real time: the unit's duration, given short through the engine's configuration (and the table's bound with it).
  store.test("a commit in doubt of a unit with a dropped scope: outcome-unknown at the unit's deadline, its repeats the same block, and what landed is the rest alone") { db =>
    val short = Engines.Units.copy(duration = 2.seconds)
    run(proxied(db, short).use { (engine, proxy) =>
      val killed = new CountDownLatch(1)
      for {
        _ <- engine.write(_.put(row("item", "kept", "base")))
        _ <- IO(proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => { db.server.kill(); killed.countDown() })))
        started <- IO.monotonic
        first <- Engines.code(engine.write(scoped("in doubt"))).start
        _ <- IO.blocking(await(killed))
        second <- Engines.arriving(engine)(unit => unit.range(KeyRange("item", "", None, 10, reverse = false)).map(found => found.key -> found.body))
        // The server stays down beyond the unit's deadline.
        unknown <- first.joinWithNever
        answered <- IO.monotonic
        _ <- IO.blocking(db.server.start())
        seen <- second
      } yield {
        assertEquals(unknown, Left("outcome-unknown"))
        assert(answered - started >= short.duration, s"answered after ${answered - started}, before the unit's deadline")
        assertEquals(seen, Vector("a" -> "in doubt", "b" -> "in doubt", "kept" -> "base"), "the unit in doubt had landed: the next unit reads the rest and nothing of the scope")
        assertEquals(slot(db, 2), Vector(header(2, 0), ("item", "a", "in doubt", 0L), ("item", "b", "in doubt", 0L)))
        val sent = proxy.calls.filter(FaultProxy.commit).drop(1)
        assert(sent.size >= 2 && sent.forall(call => java.util.Arrays.equals(call.body, sent.head.body)) && sent.map(FaultProxy.token).distinct == List(Some("slot-2")), "every repeat is the same block under the same token")
        assertEquals((headers(db), dropped(db)), (Vector((1L, 0L, 0L), (2L, 1L, 0L)), 0L))
      }
    })
  }

  store.test("the answer to the block of a unit with a dropped scope is lost: the block is repeated unchanged and the rest is committed once") { db =>
    run(proxied(db, Engines.Units).use { (engine, proxy) =>
      for {
        _ <- engine.write(_.put(row("item", "kept", "base")))
        _ <- IO(proxy.arm(FaultProxy.commit, Fault.DropAnswer(nothing)))
        answer <- Engines.code(engine.write(scoped("repeated")))
      } yield {
        assertEquals((answer, proxy.unused), (Right(()), 0))
        assertEquals(slot(db, 2), Vector(header(2, 0), ("item", "a", "repeated", 0L), ("item", "b", "repeated", 0L)))
        val sent = proxy.calls.filter(FaultProxy.commit).takeRight(2)
        assert(java.util.Arrays.equals(sent(0).body, sent(1).body) && sent.map(FaultProxy.token).distinct == List(Some("slot-2")), "the repeat is the same block under the same token")
        assertEquals((headers(db), dropped(db)), (Vector((1L, 0L, 0L), (2L, 1L, 0L)), 0L))
      }
    })
  }

  store.test("a unit with a dropped scope that loses its slot to another writer fails conflict-with-writer: nothing of it exists, the rest no more than the scope, and made again it commits the rest") { db =>
    run((proxied(db, Engines.Units), Engines.engine(db, Engines.Units)).tupled.use { case ((first, proxy), second) =>
      val (opened, committed) = (new CountDownLatch(1), new CountDownLatch(1))
      for {
        _ <- first.write(_.put(row("item", "kept", "base")))
        slow <- Engines.code(first.write { unit => scoped("of the first, read at " + unit.head)(unit); opened.countDown(); await(committed) }).start
        _ <- IO.blocking(await(opened))
        _ <- second.write(_.put(row("item", "a", "of the second")))
        _ <- IO(committed.countDown())
        lost <- slow.joinWithNever
        between <- second.read(unit => (unit.head, unit.range(KeyRange("item", "", None, 10, reverse = false)).map(found => found.key -> found.body)))
        again <- Engines.code(first.write(unit => scoped("of the first, read at " + unit.head)(unit)))
        after <- second.read(unit => (unit.head, unit.range(KeyRange("item", "", None, 10, reverse = false)).map(found => found.key -> found.body)))
      } yield {
        assertEquals((lost, again), (Left("conflict-with-writer"), Right(())))
        assertEquals(between, (2L, Vector("a" -> "of the second", "kept" -> "base")))
        assertEquals(after, (3L, Vector("a" -> "of the first, read at 2", "b" -> "of the first, read at 2", "kept" -> "base")))
        assertEquals(commits(proxy), 3, "the base, the block that lost its slot, the unit made again")
        assertEquals((headers(db), dropped(db)), (Vector((1L, 0L, 0L), (2L, 1L, 0L), (3L, 2L, 0L)), 0L))
      }
    })
  }

  // Several reads in one statement (ReadView.getAll) under the faults of an answer: what is no answer of the server to
  // the statement fails the read and the unit, as for a key read; in particular nothing reads as "no such row".

  /** The one row of an answer to several reads that found nothing, as the server writes it. */
  private val NothingFound = """{"weight":"0","kinds":[],"keys":[],"bodies":[],"s1s":[],"s2s":[],"n1s":[],"n2s":[],"t1s":[],"a1s":[],"a2s":[]}""" + "\n"
  /** The one row that holds rows of `item`, each a key and a body, with what they measure unless `weight` says otherwise. */
  private def held(found: Seq[(String, String)], weight: Option[Long] = None): String = {
    def each(value: ((String, String)) => String): String = found.map(value).mkString("[", ",", "]")
    val measured = found.map((key, body) => Rows.measure(Change.Put(row("item", key, body)))).sum
    s"""{"weight":"${weight.getOrElse(measured)}","kinds":${each(_ => "\"item\"")},"keys":${each((key, _) => s"\"$key\"")},"bodies":${each((_, body) => s"\"$body\"")},""" +
      s""""s1s":${each(_ => "\"\"")},"s2s":${each(_ => "\"\"")},"n1s":${each(_ => "\"0\"")},"n2s":${each(_ => "\"0\"")},"t1s":${each(_ => "\"0\"")},"a1s":${each(_ => "[]")},"a2s":${each(_ => "[]")}}""" + "\n"
  }
  private def held(key: String, body: String): String = held(List(key -> body))
  /** A unit that reads two keys and a range in one statement and writes where it found no row; its answer is forged by
    * each fault in turn. The log holds `a` and `p/a`, so every read that finds less was answered falsely. */
  private def misread(db: TestDatabase, faults: (String, Fault)*): Unit = run(proxied(db, Engines.Units).use { (engine, proxy) =>
    val ranges = List(KeyRange("item", "p/", None, 10, reverse = false))
    def unit(swallow: Boolean)(view: WriteView): Unit = {
      val found = try view.getAll(List("item" -> "a", "item" -> "none"), ranges) catch { case scala.util.control.NonFatal(error) if swallow => Found(Vector(None, None), Vector(Vector.empty)) }
      if (found.rows.head.isEmpty) view.put(row("item", "a", "written over a row that was not seen"))
      if (found.ranges.head.isEmpty) view.put(row("item", "p/a", "written over a row that was not seen"))
      if (found.rows.head.exists(_.body != "base")) view.put(row("item", "misread", "a row with another body was read"))
    }
    for {
      _ <- engine.write { view => view.put(row("item", "a", "base")); view.put(row("item", "p/a", "base")) }
      answers <- faults.toList.traverse { (what, fault) =>
        // Once as it is, and once with a work that goes on after the read failed.
        List(false, true).traverse(swallow => IO(proxy.arm(FaultProxy.allRead, fault)) *> Engines.code(engine.write(unit(swallow)))).map(what -> _)
      }
      whole <- engine.read(view => (view.head, view.getAll(List("item" -> "a", "item" -> "none"), ranges)))
    } yield {
      assertEquals(answers, faults.toList.map((what, _) => what -> List(Left("store-unavailable"), Left("store-unavailable"))))
      assertEquals(whole, (1L, Found(Vector(Some(row("item", "a", "base")), None), Vector(Vector(row("item", "p/a", "base"))))))
      assertEquals((commits(proxy), proxy.unused), (1, 0), "a unit whose read was answered falsely sent a block")
    }
  })

  store.test("several reads answered by an empty 200, of an intermediary or under the server's own headers, are not 'nothing found': the unit fails and writes nothing") { db =>
    misread(db, "an intermediary that did not pass the statement on" -> Fault.Invent(""), "the server's headers and no row" -> Fault.Garble(""),
      "an intermediary in place of the server's answer" -> Fault.Replace(""))
  }

  store.test("several reads answered by a 200 that does not name the statement's query id fail the unit, whatever the body holds: a page, or a well-formed row") { db =>
    misread(db, "a foreign page" -> Fault.Replace(FaultProxy.Foreign), "a well-formed row that found nothing, not passed on" -> Fault.Invent(NothingFound),
      "a well-formed row that found nothing, in place of the server's" -> Fault.Replace(NothingFound), "a well-formed row with the rows, in place of the server's" -> Fault.Replace(held("a", "base")))
  }

  store.test("several reads answered by a body cut short fail the unit: inside the row, and at the end of a row where two are due to no statement") { db =>
    misread(db, "the row cut inside an array" -> Fault.Garble(held("a", "base").dropRight(40)), "the row cut before its end" -> Fault.Garble(NothingFound.dropRight(2)),
      "the row cut after its first column" -> Fault.Garble("""{"weight":"0"}""" + "\n"), "the row without its last array" -> Fault.Garble(NothingFound.replace(""","a2s":[]""", "")))
  }

  store.test("several reads answered by the rows of another statement fail the unit: a key read's row, a range read's, another slot's, and rows of other keys, other values or another measure") { db =>
    misread(db,
      "a key read's row" -> Fault.Garble("""{"seq":1,"key":"a","deleted":0,"body":"base","s1":"","s2":"","n1":0,"n2":0,"t1":0,"a1":[],"a2":[]}""" + "\n"),
      "a range read's rows" -> Fault.Garble("""{"key":"p/a","body":"base","s1":"","s2":"","n1":0,"n2":0,"t1":0,"a1":[],"a2":[]}""" + "\n"),
      "a slot read's row" -> Fault.Garble("""{"holders":[]}""" + "\n"),
      "two rows of two such statements" -> Fault.Garble(NothingFound + NothingFound),
      "the row of several reads of other keys" -> Fault.Garble(held("b", "base")),
      "a key of the range's kind before its prefix" -> Fault.Garble(held("p", "base")),
      "one key with two values" -> Fault.Garble(held(List("a" -> "base", "a" -> "other"))),
      "arrays of several lengths" -> Fault.Garble(held("a", "base").replace("""["a"]""", """["a","p/a"]""")),
      "rows that measure otherwise" -> Fault.Garble(held(List("a" -> "base"), weight = Some(Rows.measure(Change.Put(row("item", "a", "base"))) - 1))))
  }

  // A void header and a slot that other writers passed (the independent review's finding 1). A void header carries a
  // fresh stamp. Sent without regard to the head, in any round of a close however late, it met nothing but the token
  // of its slot, and a token lasts for a count of blocks: the first two cases, which the head read of the close makes
  // pass. Sent only on a read that shows its slot to follow the head, it was kept out of a slot that the head passed
  // while it was on its way by the token alone, and landed there where the window was exhausted meanwhile. Since the
  // server checks the head at every commit (owner decision Q317) it refuses such a void header when it judges it,
  // within the window of the slot's token and beyond it: the next two cases. What the window is still needed for
  // is a block that the server judged while its `prev` was the head and publishes after the head has moved: the
  // last two cases, with the server held between a block's constraints and its part.

  private val Window = 3
  /** Two engines over a `control` with a deduplication window of [[Window]] blocks, where the token of a slot leaves
    * the window once that many later blocks have landed: the first behind a proxy, the second straight to the server.
    * The window is the engines' own (`Engines.narrow`): production's is no configuration. `through`: what the first
    * engine's wire to the proxy is wrapped in, for a case that keeps what that wire was answered. */
  private def narrowed(db: TestDatabase, units: UnitLimits, through: Wire => Wire = identity): Resource[IO, ((ClickHouseEngine, FaultProxy), ClickHouseEngine)] = for {
    proxy <- Resource.fromAutoCloseable(IO(new FaultProxy(db.server.uri)))
    first <- Engines.narrow(db, units, through(db.wire(proxy.uri)), Window)
    second <- Engines.narrow(db, units, db.wire(), Window)
  } yield ((first, proxy), second)
  /** The answers to the blocks into `control` that an engine sent over a wire, each with its block's request. */
  private final class BlockAnswers {
    private val kept = new java.util.concurrent.CopyOnWriteArrayList[(WireRequest, WireAnswer)]
    def all: List[(WireRequest, WireAnswer)] = { import scala.jdk.CollectionConverters.*; kept.asScala.toList }
    /** `inner`, with the answer to every block it sends kept here. */
    def over(inner: Wire): Wire = request => {
      val answer = inner.send(request)
      if (request.query.contains("query" -> "INSERT INTO control FORMAT JSONEachRow")) kept.add((request, answer))
      answer
    }
  }
  /** What a server killed between the token's record and the part leaves in `slot` (design 2.2, 11 a): its token used
    * up and no block. Made by a block under the slot's token whose rows are then removed. */
  private def ghost(db: TestDatabase, slot: Long): Unit = {
    ServerSuite.done(db.direct.execute(Statements.register("burner")))
    ServerSuite.done(db.direct.execute(Statements.commit(slot, Rows.block(Header(slot, slot - 1, "burnt", void = false, "burner", now(db), Rows.Forever), Nil))))
    db.command(s"DELETE FROM control WHERE seq = $slot")
    assertEquals(this.slot(db, slot), Vector.empty)
  }
  /** Whether the token of `slot` has left the window: a block sent under it lands where nothing but the token
    * stands against it, which is while the table is without the server's check of the head. The last thing a case
    * does with its log, since that block is a header outside the chain. `stale`: the bound of the case's table. */
  private def tokenLeft(db: TestDatabase, slot: Long, stale: Int = ControlTable.StaleSeconds): Boolean = {
    val before = this.slot(db, slot).size
    Planted.unfenced(db, stale)(ServerSuite.done(db.direct.execute(Statements.commit(slot, Rows.block(Header(slot, slot - 1, "probe", void = false, "burner", now(db), Rows.Forever), Nil)))))
    this.slot(db, slot).size > before
  }
  private def voidHeader(call: WireCall): Boolean = FaultProxy.commit(call) && call.text.contains("\"void\":1")
  private def unitBlock(call: WireCall): Boolean = FaultProxy.commit(call) && !voidHeader(call)
  /** The second writer passes slot 2, whose token is used up, and commits until that token has left the window. */
  private def passes(second: ClickHouseEngine): IO[Unit] = (1 to Window + 3).toList.traverse_(n => second.write(_.put(row("item", "b", s"of the second, $n"))))
  private val skipped = Vector((1L, 0L, 0L), (3L, 1L, 0L), (4L, 3L, 0L), (5L, 4L, 0L), (6L, 5L, 0L), (7L, 6L, 0L), (8L, 7L, 0L))

  // Real time against the server's clock: the table's `not_stale` bound, given short through the engine's configuration.
  store.test("a commit in doubt whose slot other writers passed meanwhile is closed without a void header: nothing lands in the slot they skipped, and the chain holds for this writer and for a fresh one") { db =>
    val short = Engines.Units.copy(duration = 2.seconds)
    run(narrowed(db, short).use { case ((first, proxy), second) =>
      val (parked, gate) = (new CountDownLatch(2), new CountDownLatch(1))
      @volatile var stamp = 0L
      for {
        _ <- first.write(_.put(row("item", "a", "base")))
        _ <- IO.blocking(ghost(db, 2))
        // The first writer opens at head 1. Its first attempt for slot 2 is lost; the second waits in the proxy and is
        // given up at the unit's deadline; the third waits there too.
        _ <- IO { proxy.arm(unitBlock, Fault.DropRequest); (1 to 2).foreach(_ => proxy.arm(unitBlock, Fault.Pause(parked, gate))) }
        unknown <- Engines.code(first.write { unit => stamp = unit.stamp; unit.put(row("item", "a", "in doubt")) })
        _ <- IO.blocking { await(parked); passed(db, stamp + short.duration.toMillis) }
        // Meanwhile the second writer, which opens at head 1 as well, finds the token of slot 2 used up, commits in
        // slot 3 with the same prev and goes on. Then the first writer's attempts arrive: the server's check of the
        // head refuses them, before `not_stale` is asked, and the unit ends there, without a close.
        _ <- passes(second)
        _ <- IO(gate.countDown())
        // The first writer's next unit runs once the unit in doubt is resolved.
        next <- Engines.code(first.write(_.put(row("item", "a", "next of the first"))))
        fresh <- Engines.narrow(db, short, db.wire(), Window).use(third => Engines.code(third.write(_.put(row("item", "c", "of a fresh writer")))))
      } yield {
        assertEquals((unknown, slot(db, 2), headers(db), next, fresh), (Left("outcome-unknown"), Vector.empty, skipped ++ Vector((9L, 8L, 0L), (10L, 9L, 0L)), Right(()), Right(())),
          "a void header landed in the slot the second writer had passed, with a prev that the header after it does not name")
        assertEquals((proxy.calls.count(voidHeader), proxy.unused, db.rows("SELECT count() AS rows FROM control WHERE body = 'in doubt'").map(_.whole("rows"))), (0, 0, Vector(0L)))
        assert(tokenLeft(db, 2, 2), "the arrangement: the token of slot 2 had not left the window, so a void header could not have landed")
      }
    })
  }

  // Real time against the server's clock: the table's `not_stale` bound, given short through the engine's configuration.
  store.test("the head is read anew with the stamp of every void header: after a void header that did not arrive, the slot that other writers passed meanwhile gets none") { db =>
    val short = Engines.Units.copy(duration = 2.seconds)
    run(narrowed(db, short).use { case ((first, proxy), second) =>
      val (parked, gate) = (new CountDownLatch(2), new CountDownLatch(1))
      val (read, again) = (new CountDownLatch(1), new CountDownLatch(1))
      val lost = new java.util.concurrent.atomic.AtomicBoolean(false)
      @volatile var stamp = 0L
      for {
        _ <- first.write(_.put(row("item", "a", "base")))
        _ <- IO.blocking(ghost(db, 2))
        _ <- IO {
          proxy.arm(unitBlock, Fault.DropRequest)
          (1 to 2).foreach(_ => proxy.arm(unitBlock, Fault.Pause(parked, gate)))
          // The close's first void header, sent while slot 2 is the one after the head, does not reach the server; the
          // slot read that follows waits in the proxy.
          proxy.arm(call => voidHeader(call) && { lost.set(true); true }, Fault.DropRequest)
          proxy.arm(call => FaultProxy.slotRead(call) && lost.get, Fault.Pause(read, again))
        }
        unknown <- Engines.code(first.write { unit => stamp = unit.stamp; unit.put(row("item", "a", "in doubt")) })
        _ <- IO.blocking { await(parked); passed(db, stamp + short.duration.toMillis); gate.countDown(); await(read) }
        // Between two rounds of the close the second writer passes slot 2 and commits until its token has left the window.
        _ <- passes(second)
        _ <- IO(again.countDown())
        next <- Engines.code(first.write(_.put(row("item", "a", "next of the first"))))
        fresh <- Engines.narrow(db, short, db.wire(), Window).use(third => Engines.code(third.write(_.put(row("item", "c", "of a fresh writer")))))
      } yield {
        assertEquals((unknown, slot(db, 2), headers(db), next, fresh), (Left("outcome-unknown"), Vector.empty, skipped ++ Vector((9L, 8L, 0L), (10L, 9L, 0L)), Right(()), Right(())),
          "a void header landed in the slot the second writer had passed between two rounds of the close")
        assertEquals((proxy.calls.count(voidHeader), proxy.unused), (1, 0), "the one void header that was sent while slot 2 followed the head, and none after the head had moved")
        assert(tokenLeft(db, 2, 2), "the arrangement: the token of slot 2 had not left the window, so a void header could not have landed")
      }
    })
  }

  /** A void header on its way while other writers pass its slot: the first writer, at head 1 with a lease of 1.5 s,
    * loses its first attempt for slot 2, whose token is used up, and is refused `lease` at its repeat; its close
    * reads head 1 with its stamp and sends the void header, which waits in the proxy; the second writer passes slot 2
    * and commits `blocks` units; then the void header travels on, long before `not_stale` would refuse it. What the
    * first writer's caller was told, and what its next unit and a fresh writer are told.
    *
    * What the server answered to the void header is held here, in both cases: the refusal by its check of the head,
    * by the constraint's name. (It was not: while the slot's token is retained, a 200 under which the server had
    * dropped the void header leaves the same caller and the same log. The first review of the server's check of the
    * head.) */
  private def voidOnItsWay(db: TestDatabase, blocks: Int): (Either[String, Unit], Either[String, Unit], Either[String, Unit]) = {
    val answers = new BlockAnswers
    def text(bytes: Array[Byte]): String = new String(bytes, java.nio.charset.StandardCharsets.UTF_8)
    run(narrowed(db, Engines.Units, answers.over).use { case ((first, proxy), second) =>
      val (parked, gate) = (new CountDownLatch(1), new CountDownLatch(1))
      val (onItsWay, forward) = (new CountDownLatch(1), new CountDownLatch(1))
      (for {
        _ <- first.write(_.put(row("item", "a", "base")))
        _ <- IO.blocking(ghost(db, 2))
        _ <- IO { proxy.arm(unitBlock, Fault.DropRequest); proxy.arm(unitBlock, Fault.Pause(parked, gate)); proxy.arm(voidHeader, Fault.Pause(onItsWay, forward)) }
        unit <- Engines.code(first.write { unit => unit.relyOnLease(unit.stamp + 1500); unit.put(row("item", "a", "in doubt")) }).start
        _ <- IO.blocking { await(parked); passed(db, now(db) + 1500); gate.countDown(); await(onItsWay) }
        _ <- (1 to blocks).toList.traverse_(n => second.write(_.put(row("item", "b", s"of the second, $n"))))
        _ <- IO(forward.countDown())
        told <- unit.joinWithNever
        next <- Engines.code(first.write(_.put(row("item", "a", "next of the first"))))
        fresh <- Engines.narrow(db, Engines.Units, db.wire(), Window).use(third => Engines.code(third.write(_.put(row("item", "c", "of a fresh writer")))))
      } yield {
        assertEquals((proxy.calls.count(voidHeader), proxy.unused), (1, 0))
        assertEquals(answers.all.collect { case (request, answer) if text(request.body).contains("\"void\":1") =>
          (answer.status, answer.exceptionCode, text(answer.body).contains(s"Constraint `${ControlTable.FollowsHead}`"))
        }, List((500, Some("469"), true)), "what the server answered to the void header that had waited on its way")
        (told, next, fresh)
      }).guarantee(IO { gate.countDown(); forward.countDown() })
    })
  }

  // Real time against the server's clock: the lease is an instant of that clock.
  store.test("a void header on its way since the read that admitted it is refused by the server's check of the head once another writer has passed its slot, while the slot's token is in the window: nothing lands there, and the chain holds") { db =>
    // One block of the second writer: the token of slot 2 is the third newest of a window of three.
    assertEquals(voidOnItsWay(db, 1), (Left("lease-ended"), Right(()), Right(())))
    assertEquals((slot(db, 2), headers(db)), (Vector.empty, Vector((1L, 0L, 0L), (3L, 1L, 0L), (4L, 3L, 0L), (5L, 4L, 0L))))
  }

  // The kept schedule of the independent review's finding 1, on a window of three blocks beside a bound of 60 s. The
  // void header landed in the passed slot, two headers named one `prev`, and the first writer's next unit and a
  // fresh writer failed `store-fault`: the read of the head could not fence a block that was already on its way, and
  // the token was all that stood against it. The server's own check of the head refuses it.
  // Real time against the server's clock: the lease is an instant of that clock.
  store.test("a void header on its way since the read that admitted it is refused by the server's check of the head also where the window of its slot's token was exhausted meanwhile: nothing lands in the slot that other writers passed, and the chain holds for this writer and for a fresh one") { db =>
    assertEquals(voidOnItsWay(db, Window + 3), (Left("lease-ended"), Right(()), Right(())))
    assertEquals(slot(db, 2), Vector.empty, "a void header is in the passed slot")
    assertEquals(headers(db), skipped ++ Vector((9L, 8L, 0L), (10L, 9L, 0L)), "two headers name one prev")
    assertEquals(ControlTable.covers(Engines.Units.duration.toSeconds, Window), false)
    assert(tokenLeft(db, 2), "the arrangement: the token of slot 2 had not left the window, so the void header could not have landed without the check either")
  }

  // The finding 2 of the same review without a stepped clock: a block whose `prev` the head has passed, with a stamp
  // taken now, which `not_stale` admits as it admits a block after a clock was set back, sent when the server has
  // forgotten the token of its slot. Nothing stood against it; the block landed beside the header that held its slot.
  store.test("a block whose prev the head has passed, sent straight to the server after the token of its slot left the window and with a stamp taken now, is refused by the server's check of the head: nothing lands, and a fresh writer commits") { db =>
    run(narrowed(db, Engines.Units).use { case ((first, _), second) =>
      for {
        _ <- first.write(_.put(row("item", "a", "base")))
        // The second writer takes slot 2 and commits until the token of that slot has left the window.
        _ <- (1 to Window + 3).toList.traverse_(n => second.write(_.put(row("item", "b", s"of the second, $n"))))
        late = Statements.commit(2, Rows.block(Header(2, 1, "late", void = false, "burner", now(db), Rows.Forever), Vector(Planted.put("item", "late", "x"))))
        answer <- IO.blocking { ServerSuite.done(db.direct.execute(Statements.register("burner"))); db.direct.execute(late) }
        fresh <- Engines.narrow(db, Engines.Units, db.wire(), Window).use(third => Engines.code(third.write(_.put(row("item", "c", "of a fresh writer")))))
      } yield {
        assertEquals(answer, Answer.Refused(ControlTable.FollowsHead), "the block landed")
        assertEquals((slot(db, 2).size, db.rows("SELECT count() AS rows FROM control WHERE key = 'late'").head.whole("rows"), fresh), (2, 0L, Right(())))
        assertEquals(headers(db), (1L to 8L).map(n => (n, n - 1, 0L)).toVector)
        // The arrangement: nothing but the check stood against the block. Without it the same block lands.
        assertEquals(Planted.unfenced(db)(db.direct.execute(late)), Answer.Done(Vector.empty))
        assertEquals(db.rows("SELECT count() AS headers FROM control WHERE kind = 'commit' AND seq = 2").head.whole("headers"), 2L)
      }
    })
  }

  // A block sent again, where the server checks the head. Sent again after it landed, a block was dropped under its
  // slot's token and answered 200; the server now refuses it, since the block itself moved the head, and the engine
  // reads the slot (the first case of this suite). The two cases here are of a slot that another writer took.
  store.test("a block sent again after another writer took its slot is refused by the server's check of the head, and the unit fails conflict-with-writer: where the first attempt never arrived, and where it arrived after the other writer's commit and its answer was lost") { db =>
    run((proxied(db, Engines.Units), Engines.engine(db, Engines.Units)).tupled.use { case ((first, proxy), second) =>
      val (parked, gate) = (new CountDownLatch(1), new CountDownLatch(1))
      val (opened, committed) = (new CountDownLatch(1), new CountDownLatch(1))
      for {
        _ <- first.write(_.put(row("item", "a", "base")))
        // The first attempt does not reach the server, and the repeat waits in the proxy while the second writer commits in slot 2.
        _ <- IO { proxy.arm(FaultProxy.commit, Fault.DropRequest); proxy.arm(FaultProxy.commit, Fault.Pause(parked, gate)) }
        unit <- Engines.code(first.write(_.put(row("item", "a", "never arrived")))).start
        _ <- IO.blocking(await(parked))
        _ <- second.write(_.put(row("item", "a", "of the second")))
        _ <- IO(gate.countDown())
        never <- unit.joinWithNever
        // The first writer reads head 2; the second commits in slot 3; then the first attempt arrives, is refused, and its answer is lost.
        _ <- IO(proxy.arm(FaultProxy.commit, Fault.DropAnswer(nothing)))
        slow <- Engines.code(first.write { unit => opened.countDown(); await(committed); unit.put(row("item", "a", "answer lost")) }).start
        _ <- IO.blocking(await(opened))
        _ <- second.write(_.put(row("item", "a", "of the second again")))
        _ <- IO(committed.countDown())
        lost <- slow.joinWithNever
        next <- Engines.code(first.write(_.put(row("item", "a", "next of the first"))))
      } yield {
        assertEquals((never, lost, next, proxy.unused), (Left("conflict-with-writer"), Left("conflict-with-writer"), Right(()), 0))
        assertEquals(headers(db), Vector((1L, 0L, 0L), (2L, 1L, 0L), (3L, 2L, 0L), (4L, 3L, 0L)))
        assertEquals(db.rows("SELECT count() AS rows FROM control WHERE body IN ('never arrived', 'answer lost')").head.whole("rows"), 0L)
        assertEquals(commits(proxy), 6, "the base; two attempts of the first unit; two of the second; the next unit")
      }
    })
  }

  private val SlowKey = "slow"
  /** A wire under which the server publishes a block of [[slowRow]] slowly: such a block into `control` travels with
    * a bound on the bytes a second that its statement may write to the disk (`max_local_write_bandwidth`, a setting
    * of the request and the case's own arrangement), under which the server takes seconds over the block's part
    * after it has judged the block (observed on 26.10.4.207: a block of a header and a row of 2 000 bytes was
    * answered after 2.1 s at 2 000 bytes a second, and after 10.4 s at 550). Every other block travels as it is.
    * (Each block was bounded so, and a later unit of the same engine, of one small row, was held as long as the
    * block the case holds.) The answers to the blocks into `control`, bounded or not, are kept; and the query id of
    * the first block that travelled bounded, which is the attempt a case holds, from before it is sent. */
  private final class SlowBlocks(inner: Wire, bytesPerSecond: Int) extends Wire {
    private val answered = new java.util.concurrent.CopyOnWriteArrayList[WireAnswer]
    private val bounded = new java.util.concurrent.atomic.AtomicReference(Option.empty[String])
    def blocks: List[WireAnswer] = { import scala.jdk.CollectionConverters.*; answered.asScala.toList }
    /** The query id of the attempt that a case holds; None until that attempt is on its way. */
    def heldQueryId: Option[String] = bounded.get
    def send(request: WireRequest): WireAnswer =
      if (!request.query.contains("query" -> "INSERT INTO control FORMAT JSONEachRow")) inner.send(request)
      else {
        val slow = new String(request.body, java.nio.charset.StandardCharsets.UTF_8).contains(s"\"key\":\"$SlowKey\"")
        if (slow) bounded.compareAndSet(None, Engines.asked(request))
        val answer = inner.send(if (slow) request.copy(query = request.query :+ ("max_local_write_bandwidth" -> bytesPerSecond.toString)) else request)
        answered.add(answer)
        answer
      }
  }
  /** The bound under which the two cases below have the server hold a block ([[SlowBlocks]]): the hold, which no case
    * releases, and its margin. Measured on 26.10.4.207 (2026-12-04; the runs, and the host's load beside them, are
    * under `.local/storage-ports/evidence/engine-head-check/round-2/item-2`). At this bound the server answered the
    * block 10.4 s after the case had seen it judged, in each of twelve trials. The second writer's commits meanwhile
    * took, at a quiet host, 22 to 40 ms where the case has one and 142 to 249 ms where it has six (eighteen trials of
    * each): the hold is 260 and 41 times as long. In the six trials of each during which the host's disk took up to
    * 169 MiB a second, they took up to 146 ms and 352 ms: 71 and 29 times. (At 2 000 bytes a second the hold was
    * 2.1 s, six times those 352 ms: the first review of the server's check of the head.) */
  private val HeldBytesASecond = 550
  /** Whether the server holds the attempt that `slow` bounded, judged and not answered: its list of running
    * statements shows that attempt's `INSERT`, by the query id it travels under, with more rows read than the block
    * holds, which are the rows that the check of the head read. (The suites' administrator reads that list.) It is
    * asked of that one statement. (It was asked of every such `INSERT` into `control` in the test's database: another
    * block that the server holds there, as a competing one whose answer was lost can be, stood for the held block
    * once that had been answered. The second review of the server's check of the head.) */
  private def serverHolds(db: TestDatabase, slow: SlowBlocks): Boolean = slow.heldQueryId.exists { id =>
    ServerSuite.done(db.direct.execute(Statement("SELECT count() AS held FROM system.processes WHERE query_id = {id:String} AND written_rows > 0 AND read_rows > written_rows FORMAT JSONEachRow",
      List("id" -> Parameter.Text(id)), Nil, Payload.Alone))).head.whole("held") == 1L
  }
  /** Waits until the server has judged the attempt that `slow` bounded and has not answered it ([[serverHolds]]). */
  private def judged(db: TestDatabase, slow: SlowBlocks): Unit = {
    val until = System.nanoTime() + 20.seconds.toNanos
    while (!serverHolds(db, slow)) { if (System.nanoTime() > until) throw new AssertionError("the server did not judge and hold a block"); Thread.sleep(5) }
  }
  /** A row whose block the server publishes slowly under [[SlowBlocks]], which knows its block by its key. */
  private def slowRow(body: String): Row = row("item", SlowKey, body + " " + "x" * 2000)
  /** `competing`, which a case runs while the server holds the block of [[slowRow]], and then the case's schedule,
    * verified whatever became of `competing`: when it has ended, the attempt that `slow` bounded is still held,
    * judged and not answered ([[serverHolds]]: that attempt and no other), and `control` does not show its row. A
    * hold that ran out first is the arrangement's failure and is told as that, by this message; what `competing`
    * failed with is the case's only where the schedule held. */
  private def whileHeld[A](db: TestDatabase, slow: SlowBlocks, what: String)(competing: IO[A]): IO[A] = competing.attempt.flatMap { ended =>
    IO.blocking {
      val (listed, published) = (serverHolds(db, slow), db.rows(s"SELECT count() AS published FROM control WHERE kind = 'item' AND key = '$SlowKey'").head.whole("published"))
      if (!listed || published != 0L) fail(s"the schedule was missed: when $what had ended, the server no longer held the first writer's block between its judgement and its " +
        s"publication (its statement listed as judged and not answered: $listed; rows of the block in control: $published). The hold is the server's own, a bound on its writing " +
        s"($HeldBytesASecond bytes a second), and it ran out before the competing commits did: the case has shown nothing of the protocol" + ended.fold(error => s" (they ended with $error)", _ => ""))
    } *> IO.fromEither(ended)
  }

  // What does not change (the options paper's "a check before the publication, not a fence at it"): the server reads
  // the head when it judges a block, and adds the block's part later. Real time: the server's own, over that part.
  // The schedule: the server holds the first writer's block for 10.4 s, and the second writer's commit takes 22 to
  // 40 ms at a quiet host ([[HeldBytesASecond]] has both as measured); that the block is still held when that commit
  // has ended is verified ([[whileHeld]]).
  store.test("two blocks that the server judges against one head both pass its check, and the token of their slot decides between them: a block that the server holds after its judgement, while another writer commits in its slot, is answered 200 and dropped, and its unit fails conflict-with-writer") { db =>
    val slow = new SlowBlocks(db.wire(), HeldBytesASecond)
    run((Engines.over(db, Engines.Units, slow), Engines.engine(db, Engines.Units)).tupled.use { (first, second) =>
      for {
        _ <- second.write(_.put(row("item", "a", "base")))
        unit <- Engines.code(first.write(_.put(slowRow("of the first")))).start
        _ <- IO.blocking(judged(db, slow))
        _ <- whileHeld(db, slow, "the second writer's commit")(second.write(_.put(row("item", "a", "of the second"))))
        told <- unit.joinWithNever
        next <- Engines.code(first.write(_.put(row("item", "a", "next of the first"))))
      } yield {
        assertEquals((told, next), (Left("conflict-with-writer"), Right(())))
        assertEquals(slow.blocks.map(answer => (answer.status, answer.exceptionCode)).take(1), List((200, None)), "the first block did not pass the check of the head")
        assertEquals(slot(db, 2), Vector(header(2, 0), ("item", "a", "of the second", 0L)))
        assertEquals(headers(db), Vector((1L, 0L, 0L), (2L, 1L, 0L), (3L, 2L, 0L)))
      }
    })
  }

  // What the relation of `ControlTable.covers` is still for, shown where it is broken: a window of three blocks. No
  // case of a correction, and what the server's check of the head does not close: it is a check when a block is
  // judged, and the token of the block's slot is all that the server asks when it publishes the block.
  // Real time: the server's own, over the held block's part.
  // The schedule: the server holds the first writer's block for 10.4 s, and the second writer's six commits take 142
  // to 249 ms at a quiet host ([[HeldBytesASecond]] has both as measured); that the block is still held when they
  // have ended is verified ([[whileHeld]]).
  store.test("the window must cover the server's delay between a block's judgement and its publication: on a `control` whose window is exhausted within it, a block that was judged while its prev was the head is published in the slot that other writers took meanwhile, and a fresh writer fails store-fault") { db =>
    val slow = new SlowBlocks(db.wire(), HeldBytesASecond)
    run((Engines.narrow(db, Engines.Units, slow, Window), Engines.narrow(db, Engines.Units, db.wire(), Window)).tupled.use { (first, second) =>
      for {
        _ <- second.write(_.put(row("item", "a", "base")))
        unit <- Engines.code(first.write(_.put(slowRow("of the first")))).start
        _ <- IO.blocking(judged(db, slow))
        // The second writer commits in slot 2 and until the token of that slot has left the window.
        _ <- whileHeld(db, slow, "the second writer's six commits")((1 to Window + 3).toList.traverse_(n => second.write(_.put(row("item", "b", s"of the second, $n")))))
        told <- unit.joinWithNever
        fresh <- Engines.narrow(db, Engines.Units, db.wire(), Window).use(third => Engines.code(third.write(_.put(row("item", "c", "of a fresh writer")))))
      } yield {
        assertEquals(slow.blocks.map(answer => (answer.status, answer.exceptionCode)), List((200, None)))
        assertEquals(db.rows("SELECT groupArray(commit_id) AS ids FROM control WHERE kind = 'commit' AND seq = 2").head.texts("ids").size, 2, "the held block was not published beside the header that took its slot")
        assertEquals(headers(db).take(3), Vector((1L, 0L, 0L), (2L, 1L, 0L), (2L, 1L, 0L)), "two headers in one slot name one prev")
        assertEquals((told, fresh), (Left("outcome-unknown"), Left("store-fault")))
        assertEquals(ControlTable.covers(Engines.Units.duration.toSeconds, Window), false)
      }
    })
  }
}
