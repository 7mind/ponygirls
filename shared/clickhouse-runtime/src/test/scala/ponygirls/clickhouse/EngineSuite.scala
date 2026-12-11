package ponygirls.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import java.util.concurrent.{CopyOnWriteArrayList, CountDownLatch}
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** The ordinary paths of the engine against the owned server: commit, snapshot reads, a unit's own writes, the conflict
  * of two writers, the queue, the bounds and the leases. */
final class EngineSuite extends ServerSuite {
  import Engines.{row, await}

  private def head(db: TestDatabase): Long = db.rows("SELECT ifNull(max(seq), 0) AS head FROM control WHERE kind = 'commit'").head.whole("head")
  private def all(kind: String): KeyRange = KeyRange(kind, "", None, 1000, reverse = false)

  store.test("a write view reports its own engine's configured unit limits") { db =>
    val configured = Engines.config(db, Engines.Units.copy(rows = 9, bytes = 4096L, rowJson = 2048))
    run(ClickHouseEngine.resource(configured).evalTap(_.createTables(Nil)).use { engine =>
      engine.write(unit => unit.attempt(unit.unitLimits)).map(found => assertEquals(found, configured.units))
    })
  }

  store.test("read and write views report their engine's configured answer bound") { db =>
    val configured = Engines.config(db, Engines.Units).copy(maxAnswerBytes = 1024L * 1024)
    run(ClickHouseEngine.resource(configured).evalTap(_.createTables(Nil)).use { engine =>
      for {
        read <- engine.read(_.maxAnswerBytes)
        write <- engine.write(view => view.attempt(view.maxAnswerBytes))
      } yield assertEquals((read, write), (configured.maxAnswerBytes, configured.maxAnswerBytes))
    })
  }

  store.test("the rows a unit wrote are committed together in one slot and read by the next unit; a unit that writes nothing takes no slot") { db =>
    run(Engines.engine(db, Engines.Units).use { engine =>
      for {
        answer <- engine.write { unit =>
          assertEquals((unit.head, unit.get("item", "a")), (0L, None))
          unit.put(row("item", "a", "1"))
          unit.put(Row("item", "b", "2", Columns("s", "t", -1, 2, 1767225600000001L, Vector("x"), Vector("y", "z"))))
          unit.put(row("other", "a", "3"))
          "written"
        }
        read <- engine.read(unit => (unit.head, unit.get("item", "a"), unit.get("item", "b"), unit.range(all("item")).map(_.key), unit.get("item", "c")))
        nothing <- engine.write(unit => unit.get("item", "a").map(_.body))
      } yield {
        assertEquals(answer, "written")
        assertEquals(read, (1L, Some(row("item", "a", "1")), Some(Row("item", "b", "2", Columns("s", "t", -1, 2, 1767225600000001L, Vector("x"), Vector("y", "z")))), Vector("a", "b"), None))
        assertEquals(nothing, Some("1"))
        assertEquals(db.rows("SELECT seq, count() AS rows, uniqExact(_block_number) AS blocks FROM control GROUP BY seq").map(r => (r.whole("seq"), r.whole("rows"), r.whole("blocks"))),
          Vector((1L, 4L, 1L)))
      }
    })
  }

  store.test("a unit reads its own writes: point and range reads see its puts and deletes before the commit, and nobody else does") { db =>
    run(Engines.engine(db, Engines.Units).use { engine =>
      for {
        _ <- engine.write { unit => List("a", "b", "c", "d").foreach(key => unit.put(row("item", key, "old"))) }
        own <- engine.write { unit =>
          unit.put(row("item", "b", "new"))
          unit.delete("item", "c")
          unit.put(row("item", "e", "added"))
          unit.put(row("item", "f", "added and withdrawn"))
          unit.delete("item", "f")
          unit.delete("other", "a")
          (unit.get("item", "b").map(_.body), unit.get("item", "c"), unit.get("item", "e").map(_.body), unit.get("item", "f"),
            unit.range(all("item")).map(found => found.key -> found.body), unit.range(all("item").copy(limit = 3)).map(_.key))
        }
        after <- engine.read(_.range(all("item")).map(found => found.key -> found.body))
      } yield {
        val expected = Vector("a" -> "old", "b" -> "new", "d" -> "old", "e" -> "added")
        assertEquals(own, (Some("new"), None, Some("added"), None, expected, Vector("a", "b", "d")))
        assertEquals(after, expected)
      }
    })
  }

  store.test("a deleted row is absent and its earlier version does not come back; a later put returns it") { db =>
    run(Engines.engine(db, Engines.Units).use { engine =>
      for {
        _ <- engine.write(unit => List("a", "b").foreach(key => unit.put(row("item", key, "first"))))
        _ <- engine.write(_.delete("item", "a"))
        gone <- engine.read(unit => (unit.get("item", "a"), unit.range(all("item")).map(_.key)))
        _ <- engine.write(_.put(row("item", "a", "second")))
        back <- engine.read(unit => (unit.get("item", "a").map(_.body), unit.range(all("item")).map(_.key)))
      } yield assertEquals((gone, back), ((None, Vector("b")), (Some("second"), Vector("a", "b"))))
    })
  }

  store.test("a range read is bounded and ordered by the keys' UTF-8 bytes: prefix, beyond, limit, reverse") { db =>
    // U+FFFF sorts before U+1F600 by bytes and after it by UTF-16 units.
    val keys = Vector("p/", "p/a", "p/a\u0000", "p/b", "p/\uffff", "p/😀", "q/a")
    run(Engines.engine(db, Engines.Units).use { engine =>
      for {
        _ <- engine.write(unit => (keys :+ "o/z").foreach(key => unit.put(row("item", key, key))))
        read <- engine.read { unit =>
          def keysOf(range: KeyRange): Vector[String] = unit.range(range).map(_.key)
          (keysOf(KeyRange("item", "p/", None, 100, reverse = false)), keysOf(KeyRange("item", "p/", Some("p/a"), 2, reverse = false)),
            keysOf(KeyRange("item", "p/", None, 2, reverse = true)), keysOf(KeyRange("item", "p/", Some("p/b"), 100, reverse = true)),
            keysOf(KeyRange("item", "", None, 100, reverse = false)).size, keysOf(KeyRange("none", "", None, 100, reverse = false)))
        }
      } yield assertEquals(read, (Vector("p/", "p/a", "p/a\u0000", "p/b", "p/\uffff", "p/😀"), Vector("p/a\u0000", "p/b"), Vector("p/😀", "p/\uffff"),
        Vector("p/a\u0000", "p/a", "p/"), 8, Vector.empty))
    })
  }

  store.test("of two writers that read the same head one commits; the other fails conflict-with-writer and nothing of it exists") { db =>
    run((Engines.engine(db, Engines.Units), Engines.engine(db, Engines.Units)).tupled.use { (first, second) =>
      val (opened, committed) = (new CountDownLatch(1), new CountDownLatch(1))
      for {
        _ <- first.write(_.put(row("item", "a", "base")))
        slow <- first.write { unit =>
          unit.put(row("item", "a", "of the first, read at " + unit.head))
          unit.put(row("item", "only-first", "x"))
          opened.countDown()
          await(committed)
        }.attempt.start
        _ <- IO.blocking(await(opened))
        _ <- second.write(_.put(row("item", "a", "of the second")))
        _ <- IO(committed.countDown())
        lost <- slow.joinWithNever
        state <- second.read(unit => (unit.head, unit.get("item", "a").map(_.body), unit.get("item", "only-first")))
        again <- first.write { unit => unit.put(row("item", "a", "of the first, read at " + unit.head)) } *> first.read(_.get("item", "a").map(_.body))
      } yield {
        assertEquals(lost.left.map(StorageFailure.classOf), Left(Some(StorageFailureClass.ConflictWithWriter)))
        assertEquals(state, (2L, Some("of the second"), None))
        assertEquals(again, Some("of the first, read at 2"))
        assertEquals(db.rows("SELECT count() AS headers, uniqExact(seq) AS slots FROM control WHERE kind = 'commit'").map(r => (r.whole("headers"), r.whole("slots"))), Vector((3L, 3L)))
      }
    })
  }

  store.test("a reading unit keeps its snapshot while writers commit, and does not wait for a writing unit") { db =>
    run(Engines.engine(db, Engines.Units).use { engine =>
      val (reading, moved, writing, release) = (new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1))
      for {
        _ <- engine.write(unit => List("a", "b").foreach(key => unit.put(row("item", key, "1"))))
        reader <- engine.read { unit =>
          val before = (unit.head, unit.get("item", "a").map(_.body), unit.range(all("item")).map(_.body))
          reading.countDown()
          await(moved)
          (before, (unit.head, unit.get("item", "a").map(_.body), unit.range(all("item")).map(_.body)))
        }.start
        _ <- IO.blocking(await(reading))
        _ <- engine.write { unit => unit.put(row("item", "a", "2")); unit.delete("item", "b"); unit.put(row("item", "c", "2")) }
        // A writing unit that holds the queue: readers pass it.
        holder <- engine.write { unit => writing.countDown(); await(release); unit.put(row("item", "a", "3")) }.start
        _ <- IO.blocking(await(writing))
        during <- engine.read(unit => (unit.head, unit.get("item", "a").map(_.body)))
        _ <- IO(moved.countDown())
        seen <- reader.joinWithNever
        _ <- IO(release.countDown()) *> holder.joinWithNever
        after <- engine.read(unit => (unit.head, unit.get("item", "a").map(_.body)))
      } yield {
        val old = (1L, Some("1"), Vector("1", "1"))
        assertEquals(seen, (old, old))
        assertEquals((during, after), ((2L, Some("2")), (3L, Some("3"))))
      }
    })
  }

  store.test("writing units run one at a time, in the order they arrived, each on the state the one before it left") { db =>
    val units = 12
    run(Engines.engine(db, Engines.Units).use { engine =>
      val (holding, release) = (new CountDownLatch(1), new CountDownLatch(1))
      val order = new CopyOnWriteArrayList[Int]
      def unit(index: Int)(view: WriteView): Int = {
        if (index == 1) { holding.countDown(); await(release) }
        order.add(index)
        val counter = view.get("counter", "c").fold(0)(_.body.toInt)
        view.put(row("counter", "c", (counter + 1).toString))
        counter
      }
      for {
        first <- Engines.arriving(engine)(unit(1))
        _ <- IO.blocking(await(holding))
        // Each of these has arrived when its outer effect ends: the order of arrival is the order of this list.
        rest <- (2 to units).toList.traverse(index => Engines.arriving(engine)(unit(index)))
        _ <- IO(release.countDown())
        seen <- (first :: rest).sequence
        last <- engine.read(_.get("counter", "c").map(_.body))
      } yield {
        assertEquals(order.asScala.toList, (1 to units).toList)
        assertEquals(seen, (0 until units).toList)
        assertEquals((last, head(db)), (Some(units.toString), units.toLong))
      }
    })
  }

  // The queue's timeout is real time, given short through the engine's configuration; UnitMachineSuite holds the default.
  store.test("the writers' queue is finite: a unit beyond it, one that waited too long, a withdrawn one and one after the close do not run") { db =>
    val config = Engines.config(db, Engines.Units)
    val narrow = config.copy(writers = config.writers.copy(maxQueued = 2, queueTimeout = 400.millis))
    val (holding, release) = (new CountDownLatch(1), new CountDownLatch(1))
    val ran = new CopyOnWriteArrayList[String]
    def refusal(io: IO[?]): IO[Either[String, Unit]] = io.attempt.map(_.left.map { case failure: ponygirls.runtime.RuntimeFailure => failure.code }.void)
    run(ClickHouseEngine.resource(narrow).evalTap(_.createTables(Nil)).use { engine =>
      for {
        holder <- Engines.arriving(engine) { _ => holding.countDown(); await(release); ran.add("holder") }
        _ <- IO.blocking(await(holding))
        started <- IO.monotonic
        waiting <- Engines.arriving(engine)(_ => ran.add("waited too long"))
        cancelled <- engine.write(_ => ran.add("withdrawn")).start
        _ <- IO.blocking(while (engine.waiting < 2) Thread.onSpinWait())
        beyond <- refusal(engine.write(_ => ran.add("beyond the queue")))
        _ <- cancelled.cancel
        late <- refusal(waiting)
        waited <- IO.monotonic.map(_ - started)
        _ <- IO(release.countDown()) *> holder
        after <- engine.write { _ => ran.add("after"); "ran" }
      } yield {
        assertEquals((beyond, late, after), (Left("admission-full"), Left("admission-timeout"), "ran"))
        assert(waited >= narrow.writers.queueTimeout, s"told after $waited")
        engine
      }
    }.flatMap(closed => refusal(closed.write(_ => ran.add("after the close")))).map { closed =>
      assertEquals(closed, Left("runtime-closed"))
      assertEquals(ran.asScala.toList, List("holder", "after"))
    })
  }

  store.test("a unit withdrawn by its caller's cancellation leaves the queue: its place is free and it never runs") { db =>
    val config = Engines.config(db, Engines.Units)
    val narrow = config.copy(writers = config.writers.copy(maxQueued = 2))
    val (holding, release) = (new CountDownLatch(1), new CountDownLatch(1))
    val ran = new CopyOnWriteArrayList[String]
    run(ClickHouseEngine.resource(narrow).evalTap(_.createTables(Nil)).use { engine =>
      for {
        holder <- Engines.arriving(engine) { _ => holding.countDown(); await(release); ran.add("holder") }
        _ <- IO.blocking(await(holding))
        withdrawn <- List("first", "second").traverse(name => engine.write(_ => ran.add("withdrawn " + name)).start)
        _ <- IO.blocking(while (engine.waiting < 2) Thread.onSpinWait())
        _ <- withdrawn.traverse_(_.cancel)
        left <- IO(engine.waiting)
        // The queue has its two places again.
        later <- List("third", "fourth").traverse(name => Engines.arriving(engine)(_ => ran.add(name)))
        _ <- IO(release.countDown()) *> holder *> later.sequence
      } yield {
        assertEquals(left, 0, "withdrawn units still hold places of the queue")
        assertEquals(ran.asScala.toList, List("holder", "third", "fourth"))
      }
    })
  }

  // The queue's timeout is real time, given short through the engine's configuration.
  store.test("a unit that waited too long leaves the queue") { db =>
    val config = Engines.config(db, Engines.Units)
    val narrow = config.copy(writers = config.writers.copy(queueTimeout = 300.millis))
    val (holding, release) = (new CountDownLatch(1), new CountDownLatch(1))
    run(ClickHouseEngine.resource(narrow).evalTap(_.createTables(Nil)).use { engine =>
      for {
        holder <- Engines.arriving(engine) { _ => holding.countDown(); await(release) }
        _ <- IO.blocking(await(holding))
        late <- engine.write(_ => ()).attempt
        left <- IO(engine.waiting)
        _ <- IO(release.countDown()) *> holder
      } yield {
        assertEquals(late.left.map { case failure: ponygirls.runtime.RuntimeFailure => failure.code }, Left("admission-timeout"))
        assertEquals(left, 0, "the unit that gave up still holds a place of the queue")
      }
    })
  }

  store.test("a caller cancelled while its unit arrived is not served: the unit is withdrawn and never runs") { db =>
    val (holding, release) = (new CountDownLatch(1), new CountDownLatch(1))
    val ran = new CopyOnWriteArrayList[String]
    run(Engines.engine(db, Engines.Units).use { engine =>
      for {
        holder <- Engines.arriving(engine) { _ => holding.countDown(); await(release); ran.add("holder") }
        _ <- IO.blocking(await(holding))
        // The cancellation comes after the unit arrived and before its caller starts to wait for it.
        cancelled <- engine.write({ unit => ran.add("of a cancelled caller"); unit.put(row("item", "a", "of a cancelled caller")) }, IO.canceled).start
        outcome <- cancelled.join
        left <- IO(engine.waiting)
        _ <- IO(release.countDown()) *> holder
        after <- engine.write { unit => ran.add("after"); unit.get("item", "a") }
      } yield {
        assert(outcome.isCanceled)
        assertEquals((left, after, ran.asScala.toList), (0, None, List("holder", "after")))
      }
    })
  }

  store.test("a closing engine runs none of the units that still wait: they are answered runtime-closed, and the unit in doubt outcome-unknown") { db =>
    val attempts = new java.util.concurrent.atomic.AtomicInteger
    val ran = new CopyOnWriteArrayList[String]
    // The server takes no block: the first unit stays in doubt and holds the queue.
    val deaf: Wire = { val wire = db.wire(); request =>
      if (request.query.contains("query" -> "INSERT INTO control FORMAT JSONEachRow")) { attempts.incrementAndGet(); throw WireLost(WireLost.Reason.Connection) }
      wire.send(request)
    }
    def code(io: IO[?]): IO[String] = io.attempt.map {
      case Left(failure: StorageFailure) => failure.failureClass.code
      case Left(failure: ponygirls.runtime.RuntimeFailure) => failure.code
      case other => other.toString
    }
    run(for {
      allocated <- Engines.over(db, Engines.Units, deaf, Pace.system).allocated
      (engine, close) = allocated
      doubtful <- Engines.arriving(engine) { unit => ran.add("in doubt"); unit.put(row("item", "a", "in doubt")) }
      _ <- IO.blocking(while (attempts.get < 2) Thread.onSpinWait())
      waiting <- List("first", "second", "third").traverse(name => Engines.arriving(engine) { unit => ran.add(name); unit.put(row("item", name, "never")) })
      _ <- close
      answers <- (doubtful :: waiting).traverse(code)
      late <- code(engine.write(_ => ran.add("after the close")))
    } yield {
      assertEquals(answers, List("outcome-unknown", "runtime-closed", "runtime-closed", "runtime-closed"))
      assertEquals((late, ran.asScala.toList), ("runtime-closed", List("in doubt")))
    })
  }

  // Real time: the unit's duration and the pause, given short through the engine's configuration; UnitMachineSuite holds
  // the same against a clock the test moves, and the production bounds.
  store.test("a store that acknowledges every block and shows every slot empty: the caller is told outcome-unknown at the unit's deadline, the slots are taken at the pace of repeats, and the engine closes") { db =>
    val short = Engines.Units.copy(duration = 2.seconds)
    val blocks = new java.util.concurrent.atomic.AtomicInteger
    val closed = new CountDownLatch(1)
    // No block reaches the server, and every slot is read as empty, in answers that name the statement's query id.
    val forgetful: Wire = { val wire = db.wire(); request =>
      if (request.query.contains("query" -> "INSERT INTO control FORMAT JSONEachRow")) { blocks.incrementAndGet(); Engines.answered(request, "") }
      else if (new String(request.body, java.nio.charset.StandardCharsets.UTF_8).startsWith("SELECT groupArray(commit_id) AS holders FROM control")) Engines.answered(request, "{\"holders\":[]}\n")
      else wire.send(request)
    }
    run(for {
      allocated <- Engines.over(db, short, forgetful, Pace.system).allocated
      (engine, close) = allocated
      started <- IO.monotonic
      unknown <- Engines.code(engine.write(_.put(row("item", "a", "in no slot"))))
      // The blocks are counted before the time is read: the writer goes on sending, and a count taken later would hold
      // blocks of a time that was not measured.
      sent <- IO(blocks.get)
      waited <- IO.monotonic.map(_ - started)
      // The close waits for the writer's thread and cannot be cancelled: it runs beside the test, which waits for it
      // as it waits for any other side (`await`).
      _ <- (close *> IO(closed.countDown())).start
      _ <- IO.blocking(await(closed))
    } yield {
      assert(waited >= short.duration, s"answered after $waited, before the unit's deadline")
      // One pause before every block but the first.
      assertEquals((unknown, sent <= (waited / short.repeatPause).toInt + 1), (Left("outcome-unknown"), true), s"$sent blocks in $waited")
      assertEquals(head(db), 0L)
    })
  }

  store.test("a unit above the row bound or the byte bound is refused before its block is sent; one at the bound commits") { db =>
    val wire = new RecordingWire(db.wire())
    val rows = Engines.Units.copy(rows = 4)
    val bytes = Engines.Units.copy(bytes = Rows.RowOverheadBytes * 3 + 100)
    def fill(count: Int, body: String)(unit: WriteView): Unit = (1 to count).foreach(index => unit.put(row("item", index.toString, body)))
    run((Engines.over(db, rows, wire, Pace.system), Engines.over(db, bytes, wire, Pace.system)).tupled.use { (byRows, byBytes) =>
      for {
        tooMany <- Engines.code(byRows.write(fill(4, "")))
        tooBig <- Engines.code(byBytes.write(fill(2, "x" * 100)))
        sent <- IO(wire.commits.size)
        atBound <- Engines.code(byRows.write(fill(3, "")))
        fits <- Engines.code(byBytes.write(fill(2, "x" * 40)))
      } yield {
        assertEquals((tooMany, tooBig, sent), (Left("unit-too-large"), Left("unit-too-large"), 0))
        assertEquals((atBound, fits, wire.commits.size, head(db)), (Right(()), Right(()), 2, 2L))
      }
    })
  }

  store.test("the engine's measure of a block is not below what the server counts for it") { db =>
    val wire = new RecordingWire(db.wire())
    val summaries = new CopyOnWriteArrayList[Long]
    val summarising: Wire = request => {
      val answer = wire.send(request)
      if (request.query.contains("query" -> "INSERT INTO control FORMAT JSONEachRow"))
        answer.summary.flatMap(io.circe.parser.parse(_).toOption).flatMap(_.hcursor.get[String]("written_bytes").toOption).foreach(bytes => summaries.add(bytes.toLong))
      answer
    }
    val shapes: List[Vector[Row]] = List(
      Vector(row("k", "a", "")),
      (1 to 500).map(index => row("kind-" + index % 7, "key-" + index, "")).toVector,
      (1 to 50).map(index => Row("item", "key-" + index, "é😀\u0000" * 200, Columns("s" * 300, "", 1, 2, 3, Vector.fill(40)(""), Vector.fill(10)("中" * 20)))).toVector)
    run(Engines.over(db, Engines.Units, summarising, Pace.system).use { engine =>
      shapes.traverse(rows => engine.write(unit => rows.foreach(unit.put))).map { _ =>
        val measured = shapes.map(rows => rows.map(found => Rows.measure(Change.Put(found))).sum + Rows.RowOverheadBytes)
        assertEquals(summaries.size, shapes.size)
        measured.zip(summaries.asScala.toList).foreach((mine, servers) => assert(mine >= servers, s"measured $mine below the server's $servers"))
      }
    })
  }

  store.test("a unit that outlived its bound by the engine's clock is refused before its block is sent") { db =>
    val wire = new RecordingWire(db.wire())
    val pace = new ManualPace
    run(Engines.over(db, Engines.Units, wire, pace).use { engine =>
      for {
        late <- Engines.code(engine.write { unit => unit.put(row("item", "a", "late")); pace.advance(Engines.Units.duration) })
        sent <- IO(wire.commits.size)
        inTime <- Engines.code(engine.write { unit => unit.put(row("item", "a", "in time")); pace.advance(Engines.Units.duration - 1.second) })
      } yield assertEquals((late, sent, inTime, head(db)), (Left("unit-too-long"), 0, Right(()), 1L))
    })
  }

  // Real time against the server's clock: the bound is the table's own, given short through the engine's configuration.
  store.test("the server refuses the block of a unit older than the table's bound, and a snapshot read after its deadline") { db =>
    val short = Engines.Units.copy(duration = 2.seconds)
    def passed(db: TestDatabase, instant: Long): Unit = while (db.rows("SELECT toUnixTimestamp64Milli(now64(3)) AS now").head.whole("now") <= instant) Thread.sleep(20)
    // The engine's own clock stands still, so only the server can refuse.
    run(Engines.over(db, short, db.wire(), new ManualPace).use { engine =>
      for {
        early <- Engines.code(engine.write { unit => unit.put(row("item", "a", "early")); passed(db, unit.stamp + 200) })
        stale <- Engines.code(engine.write { unit => unit.put(row("item", "a", "stale")); passed(db, unit.stamp + 2000) })
        expired <- Engines.code(engine.read { unit => unit.get("item", "a"); passed(db, unit.stamp + 2000); unit.get("item", "a") })
        ranged <- Engines.code(engine.read { unit => passed(db, unit.stamp + 2000); unit.range(all("item")) })
        kept <- engine.read(_.get("item", "a").map(_.body))
      } yield assertEquals((early, stale, expired, ranged, kept, head(db)), (Right(()), Left("unit-too-long"), Left("unit-too-long"), Left("unit-too-long"), Some("early"), 1L))
    })
  }

  // Real time against the server's clock: a lease is an instant of that clock.
  store.test("a unit commits while the leases it relied on last, and the server refuses its block once the earliest has ended") { db =>
    def passed(instant: Long): Unit = while (db.rows("SELECT toUnixTimestamp64Milli(now64(3)) AS now").head.whole("now") <= instant) Thread.sleep(20)
    run(Engines.engine(db, Engines.Units).use { engine =>
      for {
        held <- Engines.code(engine.write { unit => unit.relyOnLease(unit.stamp + 600000); unit.relyOnLease(unit.stamp + 30000); unit.put(row("item", "a", "held")) })
        ended <- Engines.code(engine.write { unit =>
          unit.relyOnLease(unit.stamp + 600000)
          unit.relyOnLease(unit.stamp + 300)
          unit.put(row("item", "a", "ended"))
          passed(unit.stamp + 300)
        })
        kept <- engine.read(_.get("item", "a").map(_.body))
      } yield {
        assertEquals((held, ended, kept, head(db)), (Right(()), Left("lease-ended"), Some("held"), 1L))
        val stored = db.rows("SELECT toUnixTimestamp64Milli(valid_until) - toUnixTimestamp64Milli(issued_at) AS lease FROM control WHERE kind = 'commit'")
        assertEquals(stored.map(_.whole("lease")), Vector(30000L))
      }
    })
  }

  store.test("a unit whose work fails commits nothing, and the next unit runs") { db =>
    run(Engines.engine(db, Engines.Units).use { engine =>
      for {
        failed <- engine.write[Unit] { unit => unit.put(row("item", "a", "never")); throw new IllegalArgumentException("refused by the caller") }.attempt
        next <- engine.write { unit => unit.put(row("item", "b", "next")); unit.get("item", "a") }
      } yield {
        assertEquals(failed.left.map(_.getMessage), Left("refused by the caller"))
        assertEquals((next, head(db)), (None, 1L))
      }
    })
  }

  store.test("after a restart of the server a writer's unit fails store-unavailable once and the next commits under a fresh session id") { db =>
    run(Engines.engine(db, Engines.Units).use { engine =>
      for {
        _ <- engine.write(_.put(row("item", "a", "before")))
        _ <- IO.blocking { db.server.kill(); db.server.start() }
        refused <- Engines.code(engine.write(_.put(row("item", "a", "refused"))))
        _ <- engine.write(_.put(row("item", "a", "after")))
        last <- engine.read(unit => (unit.head, unit.get("item", "a").map(_.body)))
      } yield {
        assertEquals((refused, last), (Left("store-unavailable"), (2L, Some("after"))))
        val writers = db.rows("SELECT writer FROM control WHERE kind = 'commit' ORDER BY seq").map(_.text("writer"))
        assertEquals((writers.size, writers.distinct.size), (2, 2))
      }
    })
  }

  store.test("an engine that met its fault tells who waits for it, and tells nothing while its log is whole") { db =>
    run(Engines.engine(db, Engines.Units).use { engine =>
      for {
        _ <- engine.write(_.put(row("item", "a", "1")))
        whole <- IO.race(engine.faulted, engine.read(_.get("item", "a").map(_.body)))
        _ <- IO.blocking(Engines.breakChain(db))
        met <- Engines.code(engine.write(_.put(row("item", "a", "2"))))
        _ <- engine.faulted
        again <- engine.faulted
      } yield assertEquals((whole, met, again), (Right(Some("1")), Left("store-fault"), ()))
    })
  }

  store.test("a header that names another prev is the engine's fault: every unit fails store-fault from then on") { db =>
    run(Engines.engine(db, Engines.Units).use { engine =>
      for {
        _ <- engine.write(_.put(row("item", "a", "1")))
        _ <- engine.write(_.put(row("item", "a", "2")))
        // A second header that names slot 1 as its prev: what a slot written twice, or a lost token, would leave.
        _ <- IO.blocking {
          ServerSuite.done(db.direct.execute(Statements.register("intruder")))
          val now = db.rows("SELECT toUnixTimestamp64Milli(now64(3)) AS stamp").head.whole("stamp")
          // No such header passes the server's check of the head: it is put there while the table is without the check.
          Planted.unfenced(db)(ServerSuite.done(db.direct.execute(Statements.commit(3, Rows.block(Header(3, 1, "intruding", void = false, "intruder", now, Rows.Forever), Nil)))))
        }
        faulted <- Engines.code(engine.write(_.put(row("item", "a", "3"))))
        later <- Engines.code(engine.write(_.put(row("item", "a", "4"))))
        reading <- Engines.code(engine.read(_.get("item", "a")))
      } yield assertEquals((faulted, later, reading, head(db)), (Left("store-fault"), Left("store-fault"), Left("store-fault"), 3L))
    })
  }

  store.test("a writer that starts on a long log checks its whole chain before its first unit: the scan costs the unit nothing and survives a failed page") { db =>
    val paged = Engines.Units.copy(chainPage = 3)
    val pace = new ManualPace
    val scans = new CopyOnWriteArrayList[String]
    @volatile var failing = true
    // Every page of headers takes most of a unit's duration by the engine's clock; the second page of the first scan is lost.
    val slow: Wire = { val wire = db.wire(); request =>
      if (new String(request.body, java.nio.charset.StandardCharsets.UTF_8).startsWith("SELECT arrayMap(link -> link.1, links) AS slots")) {
        scans.add(request.query.toMap.apply("param_after"))
        pace.advance(paged.duration * 2 / 3)
        if (scans.size == 2 && failing) { failing = false; throw WireLost(WireLost.Reason.Connection) }
      }
      wire.send(request)
    }
    run(Engines.engine(db, Engines.Units).use(first => (1 to 10).toList.traverse_(index => first.write(_.put(row("item", "a", index.toString))))) *>
      Engines.over(db, paged, slow, pace).use { late =>
        for {
          failed <- Engines.code(late.write(_.put(row("item", "a", "of a late writer"))))
          written <- Engines.code(late.write(_.put(row("item", "a", "of a late writer"))))
          seen <- late.read(unit => (unit.head, unit.get("item", "a").map(_.body)))
        } yield {
          assertEquals((failed, written, seen), (Left("store-unavailable"), Right(()), (11L, Some("of a late writer"))))
          assertEquals(scans.asScala.toList, List("", Rows.slotKey(3), Rows.slotKey(3), Rows.slotKey(6), Rows.slotKey(9)), "the second scan goes on after the page the first one checked")
        }
      })
  }

  store.test("a view is the unit's alone: it refuses use after the unit ended, writes in a reading unit, and malformed rows") { db =>
    run(Engines.engine(db, Engines.Units).use { engine =>
      for {
        escaped <- engine.write(unit => unit)
        reading <- engine.read(unit => unit)
        malformed <- engine.write { unit =>
          List(() => unit.put(row("commit", "a", "")), () => unit.put(row("", "a", "")), () => unit.put(row("item", "", "")), () => unit.put(row("item", "\ud83d", "")),
            () => unit.put(row("item", "a", "lone \udc00")), () => unit.put(Row("item", "a", "", Columns.empty.copy(t1 = -1))), () => unit.relyOnLease(-1),
            () => { unit.range(all("item").copy(limit = 0)); () }).map(attempt => intercept[IllegalArgumentException](attempt()))
        }
      } yield {
        intercept[IllegalStateException](escaped.get("item", "a"))
        intercept[IllegalStateException](escaped.put(row("item", "a", "")))
        intercept[IllegalStateException](reading.asInstanceOf[WriteView].put(row("item", "a", "")))
        assertEquals((malformed.size, head(db)), (8, 0L))
      }
    })
  }

  // A scope inside a unit (WriteView.attempt).

  private final class Refusal extends RuntimeException("refused by the operation")
  /** Every row version the log holds, header rows too, without what two logs of the same units differ in: the ids of
    * the commits and of the writers, and the stamps. */
  private def versions(db: TestDatabase): Vector[String] =
    db.rows("SELECT seq, kind, key, deleted, body, s1, s2, n1, n2, toUnixTimestamp64Micro(t1) AS t1, a1, a2, prev, void, toUnixTimestamp64Milli(valid_until) AS until FROM control ORDER BY seq, kind, key")
      .map(found => List(found.whole("seq"), found.text("kind"), found.text("key"), found.whole("deleted"), found.text("body"), found.text("s1"), found.text("s2"), found.whole("n1"),
        found.whole("n2"), found.whole("t1"), found.texts("a1"), found.texts("a2"), found.whole("prev"), found.whole("void"), found.whole("until")).mkString("|"))
  /** The unit's state of `item`, read each way: key by key, as a range, and by a statement. */
  private def items(unit: ReadView): (List[Option[String]], Vector[(String, String)], Vector[(String, String)]) =
    (List("a", "b", "c", "d", "e", "f").map(key => unit.get("item", key).map(_.body)), unit.range(all("item")).map(found => found.key -> found.body),
      unit.select(SnapshotQuery("SELECT key, body FROM items ORDER BY key", List(SnapshotTable("items", "item", "")), Nil))(found => found.text("key") -> found.text("body")))
  private def told(pairs: (String, String)*): (List[Option[String]], Vector[(String, String)], Vector[(String, String)]) =
    (List("a", "b", "c", "d", "e", "f").map(pairs.toMap.get), pairs.toVector, pairs.toVector)

  store.test("a unit with a dropped scope commits exactly the rest: its log holds the rows that the log of the same unit without the scope holds") { db =>
    val other = new TestDatabase(db.server)
    try run((Engines.engine(db, Engines.Units), Engines.engine(other, Engines.Units)).tupled.use { (scoped, plain) =>
      def story(engine: ClickHouseEngine, withScope: Boolean) = for {
        _ <- engine.write(unit => List("a", "b", "c", "d").foreach(key => unit.put(row("item", key, "old"))))
        own <- engine.write { unit =>
          unit.put(Row("item", "a", "new", Columns("s", "t", -1, 2, 1767225600000001L, Vector("x"), Vector("y", "z"))))
          unit.delete("item", "b")
          unit.put(row("item", "e", "added"))
          if (withScope) intercept[Refusal](unit.attempt {
            // Over the unit's own writes, over committed rows, and new rows of two kinds.
            unit.put(row("item", "a", "dropped"))
            unit.put(row("item", "b", "dropped"))
            unit.delete("item", "c")
            unit.delete("item", "e")
            unit.put(row("item", "f", "dropped"))
            unit.put(row("other", "x", "dropped"))
            unit.delete("other", "y")
            throw new Refusal
          })
          unit.put(row("item", "d", "after the scope"))
          items(unit)
        }
        after <- engine.read(items)
      } yield (own, after)
      (story(scoped, withScope = true), story(plain, withScope = false)).tupled.map { (withScope, without) =>
        val expected = told("a" -> "new", "c" -> "old", "d" -> "after the scope", "e" -> "added")
        assertEquals((withScope, without), ((expected, expected), (expected, expected)))
        assertEquals(versions(db), versions(other))
        assertEquals(versions(db).size, 5 + 5, "slot 1: a header and four rows; slot 2: a header and the rows a, b, d, e")
        assertEquals(db.rows("SELECT count() AS rows FROM control WHERE body = 'dropped' OR kind = 'other'").map(_.whole("rows")), Vector(0L))
      }
    }) finally other.close()
  }

  store.test("a unit reads its own writes before, inside and after a scope: a kept scope's puts and deletes stay, a dropped scope's are gone, and nobody else sees any before the commit") { db =>
    run(Engines.engine(db, Engines.Units).use { engine =>
      val (inScope, release) = (new CountDownLatch(1), new CountDownLatch(1))
      for {
        _ <- engine.write(unit => List("a", "b", "c", "d").foreach(key => unit.put(row("item", key, "old"))))
        writing <- engine.write { unit =>
          unit.put(row("item", "a", "unit"))
          unit.delete("item", "b")
          val before = items(unit)
          val inKept = unit.attempt {
            unit.put(row("item", "c", "kept"))
            unit.delete("item", "d")
            unit.put(row("item", "e", "kept"))
            items(unit)
          }
          val afterKept = items(unit)
          var inDropped = told()
          intercept[Refusal](unit.attempt {
            unit.put(row("item", "a", "dropped"))
            unit.put(row("item", "b", "dropped"))
            unit.delete("item", "c")
            unit.put(row("item", "d", "dropped"))
            unit.delete("item", "e")
            unit.put(row("item", "f", "dropped"))
            inDropped = items(unit)
            inScope.countDown()
            await(release)
            throw new Refusal
          })
          (before, inKept, afterKept, inDropped, items(unit))
        }.start
        _ <- IO.blocking(await(inScope))
        outside <- engine.read(items)
        _ <- IO(release.countDown())
        own <- writing.joinWithNever
        committed <- engine.read(items)
      } yield {
        val kept = told("a" -> "unit", "c" -> "kept", "e" -> "kept")
        assertEquals(own, (told("a" -> "unit", "c" -> "old", "d" -> "old"), kept, kept, told("a" -> "dropped", "b" -> "dropped", "d" -> "dropped", "f" -> "dropped"), kept))
        assertEquals((outside, committed), (told("a" -> "old", "b" -> "old", "c" -> "old", "d" -> "old"), kept))
      }
    })
  }

  store.test("a dropped scope's writes do not count for the unit's bounds: a unit at its row bound or at its byte bound commits after a scope that went beyond it; a kept scope's count") { db =>
    val wire = new RecordingWire(db.wire())
    val rows = Engines.Units.copy(rows = 4)
    val bytes = Engines.Units.copy(bytes = Rows.RowOverheadBytes * 3 + 100)
    def fill(unit: WriteView, keys: Range, body: String): Unit = keys.foreach(index => unit.put(row("item", index.toString, body)))
    run((Engines.over(db, rows, wire, Pace.system), Engines.over(db, bytes, wire, Pace.system)).tupled.use { (byRows, byBytes) =>
      for {
        atRowBound <- Engines.code(byRows.write { unit =>
          fill(unit, 1 to 2, "")
          intercept[Refusal](unit.attempt { fill(unit, 1 to 9, "beyond the bound"); throw new Refusal })
          fill(unit, 3 to 3, "")
        })
        atByteBound <- Engines.code(byBytes.write { unit =>
          fill(unit, 1 to 1, "x" * 40)
          intercept[Refusal](unit.attempt { fill(unit, 1 to 2, "y" * 5000); throw new Refusal })
          fill(unit, 2 to 2, "x" * 40)
        })
        sent <- IO(wire.commits.size)
        keptRows <- Engines.code(byRows.write { unit => fill(unit, 4 to 5, ""); unit.attempt(fill(unit, 6 to 7, "")) })
        keptBytes <- Engines.code(byBytes.write { unit => fill(unit, 4 to 4, "x" * 40); unit.attempt(fill(unit, 5 to 5, "x" * 100)) })
        held <- byRows.read(_.range(all("item")).map(found => found.key -> found.body))
      } yield {
        assertEquals((atRowBound, atByteBound, sent), (Right(()), Right(()), 2))
        assertEquals((keptRows, keptBytes, wire.commits.size, head(db)), (Left("unit-too-large"), Left("unit-too-large"), 2, 2L))
        assertEquals(held, Vector("1" -> "x" * 40, "2" -> "x" * 40, "3" -> ""))
      }
    })
  }

  store.test("a lease that only a dropped scope relied on is not the unit's: its block lands although that lease has ended; a kept scope's lease is the unit's") { db =>
    run(Engines.engine(db, Engines.Units).use { engine =>
      for {
        // A lease that had ended before the unit opened: the server refuses a block that relies on it.
        dropped <- Engines.code(engine.write { unit =>
          unit.put(row("item", "a", "the rest"))
          intercept[Refusal](unit.attempt { unit.relyOnLease(unit.stamp - 1); unit.put(row("item", "a", "dropped")); throw new Refusal })
        }.void)
        kept <- Engines.code(engine.write { unit => unit.attempt { unit.relyOnLease(unit.stamp - 1); unit.put(row("item", "a", "kept")) } })
        seen <- engine.read(unit => (unit.head, unit.get("item", "a").map(_.body)))
      } yield assertEquals((dropped, kept, seen), (Right(()), Left("lease-ended"), (1L, Some("the rest"))))
    })
  }

  store.test("a scope is the unit's alone: it is refused after the unit ended and in a reading unit, and a write the engine refuses inside it drops it like any failure") { db =>
    @volatile var ran = false
    run(Engines.engine(db, Engines.Units).use { engine =>
      for {
        escaped <- engine.write(unit => unit)
        reading <- engine.read(unit => intercept[IllegalStateException](unit.asInstanceOf[WriteView].attempt { ran = true }).getMessage)
        malformed <- engine.write { unit =>
          unit.put(row("item", "a", "the rest"))
          intercept[IllegalArgumentException](unit.attempt { unit.put(row("item", "b", "dropped")); unit.put(row("commit", "a", "")) })
          (unit.get("item", "a").map(_.body), unit.get("item", "b"))
        }
        // A read that failed inside a scope ends the unit, kept or dropped, as any failed read does.
        failed <- Engines.code(engine.write { unit =>
          unit.put(row("item", "c", "of a unit whose read failed"))
          intercept[IllegalArgumentException](unit.attempt { unit.range(all("item").copy(limit = 0)); () })
          try unit.attempt { unit.select(SnapshotQuery("SELECT no_such_column FROM items", List(SnapshotTable("items", "item", "")), Nil))(_.text("no_such_column")); () }
          catch { case scala.util.control.NonFatal(_) => () }
        })
        seen <- engine.read(unit => (unit.head, unit.range(all("item")).map(found => found.key -> found.body)))
      } yield {
        assertEquals(intercept[IllegalStateException](escaped.attempt { ran = true }).getMessage, "the unit of work has ended")
        assertEquals((ran, reading, malformed, failed, seen), (false, "the unit only reads", (Some("the rest"), None), Left("store-unavailable"), (1L, Vector("a" -> "the rest"))))
      }
    })
  }

  private def kindPresentByRange(unit: ReadView, kinds: Set[String]): Boolean = kinds.exists(kind => unit.range(all(kind).copy(limit = 1)).nonEmpty)

  store.test("kind presence matches one-row ranges at the view's head, in one request per nonempty set") { db =>
    val wire = new RecordingWire(db.wire())
    val asks = Vector(Set("absent", "gone"), Set("absent", "rewritten"), Set("absent", "live"), Set("absent", "later"), Set.empty[String])
    def seen(unit: ReadView): Vector[Boolean] = asks.map { kinds =>
      val before = wire.requests.size
      val present = unit.hasAnyKind(kinds)
      assertEquals(wire.requests.size - before, if (kinds.isEmpty) 0 else 1, kinds.toString)
      assertEquals(present, kindPresentByRange(unit, kinds), kinds.toString)
      present
    }
    run(Engines.over(db, Engines.Units, wire, Pace.system).use { engine =>
      val (reading, moved) = (new CountDownLatch(1), new CountDownLatch(1))
      for {
        _ <- engine.write { unit => List("gone", "rewritten", "live", "unasked").foreach(kind => unit.put(row(kind, "key", "first"))) }
        _ <- engine.write { unit => unit.delete("gone", "key"); unit.delete("rewritten", "key") }
        _ <- engine.write(_.put(row("rewritten", "key", "back")))
        reader <- engine.read { unit => reading.countDown(); await(moved); seen(unit) }.start
        _ <- IO.blocking(await(reading))
        _ <- engine.write { unit => unit.delete("live", "key"); unit.put(row("later", "key", "new")) }.guarantee(IO(moved.countDown()))
        snapshot <- reader.joinWithNever
        latest <- engine.read(seen)
      } yield {
        assertEquals(snapshot, Vector(false, true, true, false, false))
        assertEquals(latest, Vector(false, true, false, true, false))
      }
    })
  }

  store.test("kind presence sees the writing unit's own versions, without conflating equal keys of different kinds") { db =>
    val wire = new RecordingWire(db.wire())
    run(Engines.over(db, Engines.Units, wire, Pace.system).use { engine =>
      for {
        _ <- engine.write { unit => unit.put(row("removed", "shared", "old")); unit.put(row("kept", "shared", "old")) }
        results <- engine.write { unit =>
          unit.delete("removed", "shared")
          unit.put(row("added", "shared", "new"))
          Vector(Set("removed", "missing"), Set("removed", "kept"), Set("removed", "added")).map { kinds =>
            val before = wire.requests.size
            val present = unit.hasAnyKind(kinds)
            assertEquals(wire.requests.size - before, 1, kinds.toString)
            assertEquals(present, kindPresentByRange(unit, kinds), kinds.toString)
            present
          }
        }
      } yield assertEquals(results, Vector(false, true, true))
    })
  }

  store.test("kind presence uses the names a set enumerates, not its ordering equivalence") { db =>
    val ignoringCase = Ordering.fromLessThan[String]((left, right) => left.compareToIgnoreCase(right) < 0)
    val asked = scala.collection.immutable.TreeSet("item")(using ignoringCase)
    run(Engines.engine(db, Engines.Units).use { engine =>
      engine.write { unit =>
        unit.put(row("ITEM", "pending", "not asked for"))
        val expected = kindPresentByRange(unit, asked)
        assert(!expected)
        assertEquals(unit.hasAnyKind(asked), expected)
        unit.put(row("item", "pending", "asked for"))
        assert(unit.hasAnyKind(asked))
      }
    })
  }

  store.test("kind presence reads a thousand kind names in one request") { db =>
    val wire = new RecordingWire(db.wire())
    val kinds = (0 until 1000).iterator.map(index => s"k$index").toSet
    run(Engines.over(db, Engines.Units, wire, Pace.system).use { engine =>
      for {
        _ <- engine.write { unit => unit.put(row("k999", "key", "the only match")); unit.put(row("unasked", "key", "another kind")) }
        found <- engine.read { unit =>
          val before = wire.requests.size
          val present = unit.hasAnyKind(kinds)
          assertEquals(wire.requests.size - before, 1)
          present
        }
      } yield assert(found)
    })
  }

  // Several reads in one statement (ReadView.getAll).

  /** The same keys and ranges read one by one. */
  private def oneByOne(unit: ReadView, keys: Seq[(String, String)], ranges: Seq[KeyRange]): Found = Found(keys.map(unit.get(_, _)).toVector, ranges.map(unit.range).toVector)
  private def allReads(wire: RecordingWire): Int = wire.requests.count(request => new String(request.body, java.nio.charset.StandardCharsets.UTF_8).startsWith("SELECT weight, arrayMap("))

  store.test("several reads in one statement read each key as a key read does and each range as a range read does: absent and deleted keys, typed columns, the order of the keys' bytes") { db =>
    val wire = new RecordingWire(db.wire())
    val typed = Row("item", "p/b", "typed é😀\u0000 \"quoted\" \\ /", Columns("s\u0001", "t", -1, Long.MaxValue, 1767225600000001L, Vector("x", ""), Vector("y\n", "z", "😀")))
    // U+FFFF sorts before U+1F600 by bytes and after it by UTF-16 units.
    val keys = Vector("p/", "p/a", "p/a\u0000", "p/\uffff", "p/😀", "q/a", "o/z")
    val asked = Vector("item" -> "p/b", "item" -> "none", "item" -> "p/gone", "other" -> "p/b", "item" -> "p/😀", "item" -> "p/b", "none" -> "x", "item" -> "", "item" -> "p/a\u0000")
    val ranges = Vector(KeyRange("item", "p/", None, 100, reverse = false), KeyRange("item", "p/", Some("p/a"), 2, reverse = false), KeyRange("item", "p/", None, 2, reverse = true),
      KeyRange("item", "p/", Some("p/b"), 100, reverse = true), KeyRange("item", "", None, 100, reverse = false), KeyRange("none", "", None, 100, reverse = false),
      KeyRange("item", "p/", Some("p/😀"), 5, reverse = false), KeyRange("other", "p", None, 1, reverse = false), KeyRange("item", "p/", None, 100, reverse = false))
    run(Engines.over(db, Engines.Units, wire, Pace.system).use { engine =>
      for {
        _ <- engine.write { unit => keys.foreach(key => unit.put(row("item", key, key))); unit.put(typed); unit.put(row("item", "p/gone", "to be deleted")); unit.put(row("other", "p/b", "of another kind")) }
        _ <- engine.write(_.delete("item", "p/gone"))
        read <- engine.read { unit =>
          val before = wire.requests.size
          val all = unit.getAll(asked, ranges)
          (all, wire.requests.size - before, oneByOne(unit, asked, ranges), unit.getAll(Nil, Nil), unit.getAll(Vector("none" -> "x"), Nil), unit.getAll(Nil, Vector(KeyRange("none", "", None, 1, reverse = false))))
        }
      } yield {
        val (all, statements, single, nothing, absent, empty) = read
        assertEquals(all, single)
        assertEquals(statements, 1, "the keys and the ranges were read by more than one statement")
        assertEquals(all.rows, Vector(Some(typed), None, None, Some(row("other", "p/b", "of another kind")), Some(row("item", "p/😀", "p/😀")), Some(typed), None, None, Some(row("item", "p/a\u0000", "p/a\u0000"))))
        assertEquals(all.ranges.map(_.map(_.key)), Vector(Vector("p/", "p/a", "p/a\u0000", "p/b", "p/\uffff", "p/😀"), Vector("p/a\u0000", "p/b"), Vector("p/😀", "p/\uffff"),
          Vector("p/a\u0000", "p/a", "p/"), Vector("o/z", "p/", "p/a", "p/a\u0000", "p/b", "p/\uffff", "p/😀", "q/a"), Vector.empty, Vector.empty, Vector("p/b"),
          Vector("p/", "p/a", "p/a\u0000", "p/b", "p/\uffff", "p/😀")))
        assertEquals((nothing, absent, empty), (Found(Vector.empty, Vector.empty), Found(Vector(None), Vector.empty), Found(Vector.empty, Vector(Vector.empty))))
        assertEquals(allReads(wire), 3, "a call that asks nothing sends nothing")
      }
    })
  }

  store.test("several reads in one statement apply a unit's own puts and deletes as key and range reads do: its rows enter a range, its deletes leave it, within the limit and in either order") { db =>
    val wire = new RecordingWire(db.wire())
    val asked = Vector("item" -> "p/a", "item" -> "p/b", "item" -> "p/c", "item" -> "p/d", "item" -> "p/new", "item" -> "p/none", "other" -> "x", "other" -> "y")
    val ranges = Vector(KeyRange("item", "p/", None, 100, reverse = false), KeyRange("item", "p/", None, 2, reverse = false), KeyRange("item", "p/", None, 3, reverse = true),
      KeyRange("item", "p/", Some("p/b"), 2, reverse = false), KeyRange("item", "p/", Some("p/e"), 2, reverse = true), KeyRange("other", "", None, 1, reverse = false),
      KeyRange("item", "", None, 100, reverse = false))
    run(Engines.over(db, Engines.Units, wire, Pace.system).use { engine =>
      for {
        _ <- engine.write { unit => List("p/a", "p/b", "p/c", "p/d", "p/e", "p/f", "q/a").foreach(key => unit.put(row("item", key, "old"))); unit.put(row("other", "x", "old")) }
        own <- engine.write { unit =>
          val before = unit.getAll(asked, ranges)
          // The first two rows of the range are deleted, a row is put before them and one between the others, the last is rewritten.
          unit.delete("item", "p/a")
          unit.delete("item", "p/b")
          unit.put(row("item", "p/", "own"))
          unit.put(row("item", "p/new", "own"))
          unit.put(row("item", "p/f", "own"))
          unit.delete("other", "x")
          unit.put(row("other", "y", "own"))
          unit.put(row("item", "z", "own, added and withdrawn"))
          unit.delete("item", "z")
          val sent = wire.requests.size
          val all = unit.getAll(asked, ranges)
          val statements = wire.requests.size - sent
          // Its own rows alone, and no range: no statement.
          val mine = unit.getAll(Vector("item" -> "p/a", "item" -> "p/new", "other" -> "y", "item" -> "z"), Nil)
          (before, all, statements, wire.requests.size - sent, oneByOne(unit, asked, ranges), mine)
        }
        after <- engine.read(unit => unit.getAll(asked, ranges) -> oneByOne(unit, asked, ranges))
      } yield {
        val (before, all, statements, sent, single, mine) = own
        assertEquals((all, statements, sent), (single, 1, 1))
        assertEquals(before.rows.map(_.map(_.body)), Vector(Some("old"), Some("old"), Some("old"), Some("old"), None, None, Some("old"), None))
        assertEquals(all.rows.map(_.map(_.body)), Vector(None, None, Some("old"), Some("old"), Some("own"), None, None, Some("own")))
        assertEquals(all.ranges.map(_.map(found => found.key -> found.body)), Vector(
          Vector("p/" -> "own", "p/c" -> "old", "p/d" -> "old", "p/e" -> "old", "p/f" -> "own", "p/new" -> "own"), Vector("p/" -> "own", "p/c" -> "old"),
          Vector("p/new" -> "own", "p/f" -> "own", "p/e" -> "old"), Vector("p/c" -> "old", "p/d" -> "old"), Vector("p/d" -> "old", "p/c" -> "old"), Vector("y" -> "own"),
          Vector("p/" -> "own", "p/c" -> "old", "p/d" -> "old", "p/e" -> "old", "p/f" -> "own", "p/new" -> "own", "q/a" -> "old")))
        assertEquals(mine, Found(Vector(None, Some(row("item", "p/new", "own")), Some(row("other", "y", "own")), None), Vector.empty))
        assertEquals(after, (all, all), "the committed unit is read as it read itself")
      }
    })
  }

  // Real time against the server's clock: the bound is the table's own, given short through the engine's configuration.
  store.test("several reads in one statement are of the unit's snapshot: what commits meanwhile is not read, and after the snapshot's deadline the read fails unit-too-long") { db =>
    val short = Engines.Units.copy(duration = 2.seconds)
    def passed(instant: Long): Unit = while (db.rows("SELECT toUnixTimestamp64Milli(now64(3)) AS now").head.whole("now") <= instant) Thread.sleep(20)
    val asked = Vector("item" -> "a", "item" -> "b", "item" -> "c")
    val ranges = Vector(all("item"))
    run((Engines.engine(db, Engines.Units), Engines.over(db, short, db.wire(), new ManualPace)).tupled.use { (engine, brief) =>
      val (reading, moved) = (new CountDownLatch(1), new CountDownLatch(1))
      for {
        _ <- engine.write(unit => List("a", "b").foreach(key => unit.put(row("item", key, "1"))))
        reader <- engine.read { unit =>
          val before = unit.getAll(asked, ranges)
          reading.countDown()
          await(moved)
          (unit.head, before, unit.getAll(asked, ranges), oneByOne(unit, asked, ranges))
        }.start
        _ <- IO.blocking(await(reading))
        _ <- engine.write { unit => unit.put(row("item", "a", "2")); unit.delete("item", "b"); unit.put(row("item", "c", "2")) }
        _ <- IO(moved.countDown())
        seen <- reader.joinWithNever
        now <- engine.read(unit => unit.head -> unit.getAll(asked, ranges))
        expired <- Engines.code(brief.read { unit => unit.getAll(asked, ranges); passed(unit.stamp + 2000); unit.getAll(asked, ranges) })
        swallowed <- Engines.code(brief.write { unit =>
          passed(unit.stamp + 2000)
          try unit.getAll(asked, ranges) catch { case scala.util.control.NonFatal(_) => () }
          unit.put(row("item", "a", "written after a read that failed"))
        })
      } yield {
        val old = Found(Vector(Some(row("item", "a", "1")), Some(row("item", "b", "1")), None), Vector(Vector(row("item", "a", "1"), row("item", "b", "1"))))
        assertEquals(seen, (1L, old, old, old))
        assertEquals(now, (2L, Found(Vector(Some(row("item", "a", "2")), None, Some(row("item", "c", "2"))), Vector(Vector(row("item", "a", "2"), row("item", "c", "2"))))))
        assertEquals((expired, swallowed, head(db)), (Left("unit-too-long"), Left("unit-too-long"), 2L))
      }
    })
  }

  store.test("the rows of several reads are bounded by a sixth of the engine's answer bound: rows of text that JSON writes six times as long arrive at the bound, and beyond it the call is refused and the unit goes on") { db =>
    // An answer bound of 64 KiB: the rows of one call measure 10 837 bytes at the most. A row here measures 512 bytes and 1 030 of text.
    val config = Engines.config(db, Engines.Units).copy(maxAnswerBytes = 64 * 1024)
    val most = ReadLimits.of(64 * 1024).answerBytes
    val body = "\u0001" * 1024
    val asked = (1 to 8).map(index => "item" -> index.toString)
    run((ClickHouseEngine.resource(config), Engines.engine(db, Engines.Units)).tupled.use { (engine, writer) =>
      for {
        _ <- writer.write(unit => (1 to 8).foreach(index => unit.put(row("item", index.toString, body))))
        read <- engine.write { unit =>
          val within = unit.getAll(asked.take(7), Nil)
          val refusals = List(() => unit.getAll(asked, Nil), () => unit.getAll(Nil, Vector(all("item"))), () => unit.getAll(asked.take(4), Vector(all("item").copy(limit = 4))))
            .map(call => intercept[IllegalArgumentException](call()).getMessage)
          // A row of the unit's own does not count, and of a range the rows the statement returns: as many as its limit and the
          // unit's writes inside it. The unit commits after the refusals.
          unit.put(row("item", "8", "own"))
          val limited = unit.getAll(asked.takeRight(1), Vector(all("item").copy(limit = 6)))
          (within.rows.flatten.map(_.body.length), refusals, limited.rows.map(_.map(_.body)), limited.ranges.map(_.map(_.key)))
        }
        after <- writer.read(_.get("item", "8").map(_.body))
      } yield {
        assertEquals(most, 10837L)
        val (within, refusals, own, limited) = read
        assertEquals(within, Vector.fill(7)(1024))
        assertEquals(refusals, List(s"getAll: the rows found measure ${8 * 1541} bytes, more than $most", s"getAll: the rows found measure ${8 * 1541} bytes, more than $most",
          s"getAll: the rows found measure ${8 * 1541} bytes, more than $most"))
        assertEquals((own, limited, after), (Vector(Some("own")), Vector((1 to 6).map(_.toString).toVector), Some("own")))
      }
    })
  }

  store.test("the refusal of rows that measure too much for one answer has a type of its own, with the measure and the bound: an adapter that matches it reads the same keys and ranges one by one, and what a caller got wrong is not of that type") { db =>
    // An answer bound of 64 KiB: the rows of one call measure 10 837 bytes at the most, and a row here 1 541.
    val config = Engines.config(db, Engines.Units).copy(maxAnswerBytes = 64 * 1024)
    val asked = (1 to 8).map(index => "item" -> index.toString).toVector
    val ranges = Vector(all("item"), all("item").copy(limit = 3, reverse = true))
    /** What an adapter does with several reads: one statement, and the same reads one by one when their rows are too
      * many for one answer; whether it fell back. Any other refusal is passed on. */
    def read(unit: ReadView, keys: Vector[(String, String)], ranges: Vector[KeyRange]): (Found, Boolean) =
      try unit.getAll(keys, ranges) -> false catch { case _: AnswerTooLarge => oneByOne(unit, keys, ranges) -> true }
    run((ClickHouseEngine.resource(config), Engines.engine(db, Engines.Units)).tupled.use { (engine, writer) =>
      for {
        _ <- writer.write(unit => (1 to 8).foreach(index => unit.put(row("item", index.toString, "x" * 1024))))
        own <- engine.write { unit =>
          val within = read(unit, asked.take(7), Vector.empty)
          val beyond = read(unit, asked, ranges)
          val refusal = intercept[AnswerTooLarge](unit.getAll(asked, Vector.empty))
          val wrong = List(() => unit.getAll((1 to 1025).map(index => "item" -> index.toString), Nil), () => unit.getAll(Nil, List.fill(129)(all("item"))),
            () => unit.getAll(List("commit" -> "a"), Nil)).map(call => intercept[IllegalArgumentException](call()))
          // What the caller got wrong is passed on by the adapter's read, which catches the one type only.
          val passedOn = intercept[IllegalArgumentException](read(unit, (1 to 1025).map(index => "item" -> index.toString).toVector, Vector.empty))
          unit.put(row("item", "9", "written after the fall-back"))
          (within, beyond, (refusal.measured, refusal.most, refusal.getMessage), (wrong :+ passedOn).map(_.isInstanceOf[AnswerTooLarge]))
        }
        after <- writer.read(unit => oneByOne(unit, asked, ranges) -> unit.get("item", "9").map(_.body))
      } yield {
        val (within, beyond, refusal, wrong) = own
        val rows = (1 to 8).map(index => row("item", index.toString, "x" * 1024)).toVector
        assertEquals(within, Found(rows.take(7).map(Some(_)), Vector.empty) -> false)
        assertEquals(beyond, Found(rows.map(Some(_)), Vector(rows, rows.reverse.take(3))) -> true)
        assertEquals(refusal, (8 * 1541L, 10837L, "getAll: the rows found measure 12328 bytes, more than 10837"))
        assertEquals(wrong, List(false, false, false, false))
        assertEquals(after, Found(rows.map(Some(_)), Vector(rows :+ row("item", "9", "written after the fall-back"), Vector(row("item", "9", "written after the fall-back"), rows(7), rows(6)))) -> Some("written after the fall-back"))
      }
    })
  }

  store.test("a call at the bounds of what one call may ask, 256 keys and 64 ranges, is answered by the server in one statement as the same reads one by one are, in its largest form: every key of a kind of its own and every range beyond a key") { db =>
    val wire = new RecordingWire(db.wire())
    // 256 keys, each of a kind of its own, of which every second one is there; 64 prefixes of three rows each and a
    // range of each, from either end, beyond a key, of one to three rows.
    val keys = (0 until ReadLimits.MaxKeys).map(index => f"k$index%03d" -> "a").toVector
    val prefixes = (0 until ReadLimits.MaxRanges).map(index => f"p$index%02d/").toVector
    val ranges = prefixes.zipWithIndex.map { (prefix, index) =>
      val reverse = index % 2 == 1
      KeyRange("item", prefix, Some(prefix + (if (reverse) "2" else "0")), 1 + index % 3, reverse)
    }
    run(Engines.over(db, Engines.Units, wire, Pace.system).use { engine =>
      for {
        _ <- engine.write { unit =>
          keys.zipWithIndex.foreach { case ((kind, key), index) => if (index % 2 == 0) unit.put(Row(kind, key, s"body of $kind", Columns(kind, "", index, 0, 0, Vector(kind), Vector.empty))) }
          for (prefix <- prefixes; place <- 0 until 3) unit.put(row("item", s"$prefix$place", s"body of $prefix$place"))
        }
        all <- engine.read { unit =>
          val sent = wire.requests.size
          val found = unit.getAll(keys, ranges)
          (found, wire.requests.drop(sent))
        }
        // The same reads one by one, in eight units at once: nothing commits meanwhile, so all of them read one state.
        single <- keys.grouped(32).toList.zip(ranges.grouped(8).toList).parTraverse((someKeys, someRanges) => engine.read(unit => oneByOne(unit, someKeys, someRanges)))
      } yield {
        val (found, requests) = all
        assertEquals((keys.size, ranges.size, requests.size), (256, 64, 1))
        assertEquals(found, Found(single.flatMap(_.rows).toVector, single.flatMap(_.ranges).toVector))
        assertEquals((found.rows.count(_.nonEmpty), found.ranges.map(_.size).sum, found.ranges.count(_.nonEmpty)), (128, 106, 64))
        // The server takes a request of 1 000 fields: the statement's parameters are a kind and a key for each key, four
        // for each range, and the bound, the head and the deadline; the rest is what the engine sends with every statement.
        val fields = requests.head.query
        // Its kinds, its keys, its ranges, three of the snapshot and the bound, and the messages of the engine's two checks.
        assertEquals(fields.count(_._1.startsWith("param_")), 256 + 256 + 4 * 64 + 3 + 2)
        assert(fields.size <= 1000, s"the largest call travels in ${fields.size} fields, more than the server takes")
      }
    })
  }

  // The independent review's finding 8. The head moves by two slots before every reading of it by a writer whose page
  // is one header: its own wire makes the other writer commit, so nothing is left to time.
  store.test("closing an engine returns while a unit's opening follows a head that keeps advancing: the unit, whose work has not run, is answered runtime-closed") { db =>
    val paged = Engines.Units.copy(chainPage = 1)
    val advancing = new java.util.concurrent.atomic.AtomicBoolean(false)
    val ran = new java.util.concurrent.atomic.AtomicBoolean(false)
    val readings = new CountDownLatch(4)
    run(Engines.engine(db, Engines.Units).use { other =>
      val inner = db.wire()
      val wire: Wire = request => {
        if (advancing.get && Sent.of(request) == Sent.Open) {
          (1 to 2).foreach(_ => run(other.write(_.put(row("item", "a", "of the other writer")))))
          readings.countDown()
        }
        inner.send(request)
      }
      for {
        _ <- other.write(_.put(row("item", "a", "base")))
        allocated <- Engines.over(db, paged, wire, Pace.system).allocated
        (engine, close) = allocated
        _ <- IO(advancing.set(true))
        unit <- engine.write { unit => ran.set(true); unit.put(row("item", "b", "of a unit whose opening does not end")) }.attempt.start
        // The opening has read the head four times and follows it still.
        _ <- IO.blocking(await(readings))
        closing <- close.start
        closed <- IO.race(closing.joinWithNever, IO.sleep(10.seconds))
        // Whatever became of the close: the head stands still from here on, and everything ends.
        _ <- IO(advancing.set(false))
        answer <- unit.joinWithNever
        _ <- closing.joinWithNever
      } yield {
        assertEquals(closed, Left(()), "10 s after it was asked, the engine's close had not returned: the unit's opening followed the head")
        assertEquals((answer.left.map { case failure: ponygirls.runtime.RuntimeFailure => failure.code; case other => throw other }, ran.get), (Left("runtime-closed"), false))
      }
    })
  }

  // Real time: the unit's duration, given short through the engine's configuration (and the table's bound with it).
  store.test("a unit that outlived its duration reads neither the store nor its own writes: both reads fail unit-too-long, and nothing of the unit is written") { db =>
    val short = Engines.Units.copy(duration = 2.seconds)
    def passed(instant: Long): Unit = while (db.rows("SELECT toUnixTimestamp64Milli(now64(3)) AS now").head.whole("now") <= instant) Thread.sleep(20)
    val seen = new CopyOnWriteArrayList[Either[String, String]]
    /** A unit that writes a row, outlives its duration and then reads: what the read said is kept beside the unit's answer. */
    def late(read: WriteView => Option[Row])(unit: WriteView): Unit = {
      unit.put(row("item", "own", "the unit's own row"))
      val started = System.nanoTime()
      passed(unit.stamp + short.duration.toMillis)
      // The engine's own clock has passed the unit's duration too.
      while (System.nanoTime() - started < short.duration.toNanos) Thread.sleep(20)
      seen.add(scala.util.Try(read(unit)).toEither.map(_.fold("no row")(_.body)).left.map(error => Engines.storeCode(error).getOrElse(throw error)))
      ()
    }
    run(Engines.engine(db, short).use { engine =>
      for {
        _ <- engine.write(_.put(row("item", "kept", "base")))
        own <- Engines.code(engine.write(late(_.get("item", "own"))))
        several <- Engines.code(engine.write(late(_.getAll(List("item" -> "own"), Nil).rows.head)))
        stored <- Engines.code(engine.write(late(_.get("item", "kept"))))
        after <- engine.read(unit => (unit.head, unit.get("item", "own")))
      } yield {
        assertEquals(seen.asScala.toList, List.fill(3)(Left("unit-too-long")), "the unit's own row was read after the unit's deadline, where a read of the store is refused")
        assertEquals((List(own, several, stored), after), (List.fill(3)(Left("unit-too-long")), (1L, None)))
      }
    })
  }
}
