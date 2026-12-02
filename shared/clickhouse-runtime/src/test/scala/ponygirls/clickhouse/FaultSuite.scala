package ponygirls.clickhouse

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import java.util.concurrent.CountDownLatch
import scala.concurrent.duration.*

/** The commit protocol of design 5.2 with its faults forced one by one against the owned server: answers dropped,
  * requests lost, held or paused by a proxy between the engine and the server, and the server killed by its control
  * command. Each case says which attempt meets which fault; nothing is left to timing. */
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
      }
    })
  }

  // Real time against the server's clock: the lease is an instant of that clock.
  store.test("the first attempt landed and its answer was lost; the repeat is refused by `lease`: the unit is committed") { db =>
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
          proxy.arm(FaultProxy.stampRead, Fault.Garble("{\"stamp\":"))
          // And each once more as the server's own answer without any row.
          proxy.arm(FaultProxy.slotRead, Fault.Garble(""))
          proxy.arm(FaultProxy.stampRead, Fault.Garble(""))
        }
        unit <- Engines.code(engine.write { unit => unit.relyOnLease(unit.stamp + 1500); unit.put(row("item", "a", "lost")) }).start
        _ <- IO.blocking { await(parked); passed(db, now(db) + 1500); gate.countDown() }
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
  store.test("an empty 200 on the slot reads of the close after the first attempt landed is no answer: the unit is reported committed") { db =>
    run(proxied(db, Engines.Units).use { (engine, proxy) =>
      val (parked, gate) = (new CountDownLatch(1), new CountDownLatch(1))
      for {
        _ <- IO {
          proxy.arm(FaultProxy.commit, Fault.DropAnswer(nothing))
          proxy.arm(FaultProxy.commit, Fault.Pause(parked, gate))
          // The slot read that opens the close, and the one after the void header.
          (1 to 2).foreach(_ => proxy.arm(FaultProxy.slotRead, Fault.Garble("")))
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
}
