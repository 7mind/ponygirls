package ponygirls.clickhouse

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import scala.concurrent.duration.*

final class CollectionGuardSuite extends ServerSuite {
  private val LeaseKind = "case.lease"
  private val LeaseKey = "writer"
  private val First = "first-holder"
  private val Second = "second-holder"
  private val Lifetime = 1.hour
  private val Guard = PassGuard(LeaseKind, LeaseKey, First)
  private val Item = "item"
  private val Staged = StagedTable("guard_bytes", List(StagedColumn.Text("payload")), List(StageNames.s1(Item)))
  private val Other = Staged.copy(name = "other_guard_bytes")
  private val Cutoff = CollectionLimits.production.deleteWait
  private val OldVersions = 48L
  private val RetainedVersions = 4L
  private val BeforeRegistration = "mt_pause_before_register_mutation"
  private val BeforeRewrite = "mt_mutate_task_pause_in_prepare"

  private def lease(holder: String, end: Long): Row = Row(LeaseKind, LeaseKey, holder, Columns.empty.copy(n1 = end))
  private def acquire(holder: String)(view: WriteView): Unit = {
    assert(!view.get(LeaseKind, LeaseKey).exists(_.columns.n1 > view.stamp), "the previous holder still holds the lease")
    val end = view.stamp + Lifetime.toMillis
    view.relyOnLease(end)
    view.put(lease(holder, end))
  }
  private def expire(view: WriteView): Unit = view.put(lease(First, view.stamp - 1))
  private def handoff(old: ClickHouseEngine, next: ClickHouseEngine): IO[Unit] = old.write(expire) *> next.write(acquire(Second))

  private def plant(db: TestDatabase): Unit = {
    val log = new Planted(db)
    (1L to OldVersions / RetainedVersions).foreach { version =>
      log.unit((1L to RetainedVersions).map(key => Planted.put(Item, s"k$key", s"v$version"))*)
    }
  }
  private def count(db: TestDatabase, from: String): Long = db.rows(s"SELECT count() AS n FROM $from").head.whole("n")
  private def versions(db: TestDatabase): Long = count(db, s"control WHERE kind = '$Item'")
  private def mutations(table: String): String = s"system.mutations WHERE database = currentDatabase() AND table = '$table'"
  private def statement(call: WireCall): String = call.parameter("query").getOrElse(call.text)
  private def deleting(call: WireCall): Boolean = statement(call).startsWith("ALTER TABLE") && statement(call).contains(" DELETE WHERE ")
  private def looking(call: WireCall): Boolean = statement(call).startsWith("SELECT") && call.parameter("param_guard_holder").nonEmpty
  private def proxy(db: TestDatabase): Resource[IO, FaultProxy] = Resource.fromAutoCloseable(IO(new FaultProxy(db.server.uri)))
  private def collect(engine: ClickHouseEngine, guarded: Boolean): IO[Collected] =
    if (guarded) engine.collect(Nil, Guard) else engine.collect(Nil)

  private def oldStage(db: TestDatabase): Unit = oldStage(db, Staged)
  private def oldStage(db: TestDatabase, table: StagedTable): Unit = {
    val stamp = Planted.now(db) - 3.hours.toMillis
    db.command(s"INSERT INTO ${table.name} VALUES ('case', 'source', '$stamp-old', 0, 'bytes')")
  }
  private def stoppedMerges(db: TestDatabase, tables: List[String]): Resource[IO, Unit] =
    tables.traverse_(table => Resource.make(IO.blocking(db.command(s"SYSTEM STOP MERGES $table")))(_ => IO.blocking(db.command(s"SYSTEM START MERGES $table"))))
  private def delete(db: TestDatabase, table: String, condition: String, guarded: Boolean): IO[Unit] = IO.blocking {
    val plain = Statement(s"ALTER TABLE $table DELETE WHERE $condition", Nil, Collecting.Sent, Payload.Alone)
    ServerSuite.done(db.direct.execute(if (guarded) Collecting.guardedDelete(plain, Guard) else plain))
    ()
  }
  private def unfinished(db: TestDatabase, table: String): Long = count(db, s"${mutations(table)} AND NOT is_done")
  private def engine(db: TestDatabase, wire: Wire, pace: Pace, staged: List[StagedTable]): Resource[IO, ClickHouseEngine] =
    ClickHouseEngine.over(wire, Engines.config(db, Engines.Units), pace).evalTap(_.createTables(staged))
  private def engine(db: TestDatabase): Resource[IO, ClickHouseEngine] = engine(db, db.wire(), Pace.system, Nil)

  private final class Failpoint(db: TestDatabase, name: String) {
    private var released = false
    def paused: IO[Unit] = IO.blocking(db.command(s"SYSTEM WAIT FAILPOINT $name PAUSE"))
    def restart: IO[Unit] = IO.blocking {
      db.server.kill()
      released = true // The process that held the failpoint is gone.
      db.server.start()
    }
    def release: IO[Unit] = IO.blocking {
      if (!released) {
        db.command(s"SYSTEM NOTIFY FAILPOINT $name")
        db.command(s"SYSTEM DISABLE FAILPOINT $name")
        released = true
      }
    }
  }
  private def failpoint(db: TestDatabase, name: String): Resource[IO, Failpoint] =
    Resource.make(IO.blocking { db.command(s"SYSTEM ENABLE FAILPOINT $name"); new Failpoint(db, name) })(_.release)

  List(false, true).foreach { guarded =>
    store.test(s"a delete registered after the successor settled is inert only with a guard ($guarded)") { db =>
      plant(db)
      run((engine(db), engine(db), failpoint(db, BeforeRegistration)).tupled.use { (old, next, hold) =>
        for {
          _ <- old.write(acquire(First))
          pass <- collect(old, guarded).start
          _ <- hold.paused
          _ <- handoff(old, next)
          settled <- next.settleDeletes(Nil)
          _ = assert(settled, "the delete is not yet registered")
          _ <- hold.release
          report <- pass.joinWithNever
        } yield {
          assertEquals(report.guardLost, guarded)
          assertEquals(versions(db), if (guarded) OldVersions else RetainedVersions)
          if (guarded) assertEquals(report.removed, 0L)
        }
      })
    }

    store.test(s"a registered delete is unfinished at handoff and settles after release (guarded=$guarded)") { db =>
      plant(db)
      val oldPace = new ManualPace
      val nextPace = new ManualPace
      run((engine(db, db.wire(), oldPace, Nil), engine(db, db.wire(), nextPace, Nil), failpoint(db, BeforeRewrite)).tupled.use { (old, next, hold) =>
        for {
          _ <- old.write(acquire(First))
          _ <- IO(oldPace.duringNextPause(() => oldPace.advance(Cutoff)))
          pass <- collect(old, guarded).start
          _ <- hold.paused
          report <- pass.joinWithNever
          _ = assertEquals(report.unfinished, List("control"))
          _ <- handoff(old, next)
          _ <- IO(nextPace.duringNextPause(() => nextPace.advance(Cutoff)))
          unfinished <- next.settleDeletes(Nil)
          _ = assert(!unfinished, "the registered delete is still parked")
          _ <- hold.release
          settled <- next.settleDeletes(Nil)
        } yield {
          assert(settled, "the registered delete is over")
          assertEquals(versions(db), if (guarded) OldVersions else RetainedVersions)
        }
      })
    }

    store.test(s"a pass parked at its first wait sends further deletes after handoff only without a guard ($guarded)") { db =>
      plant(db)
      val (parked, gate) = (new CountDownLatch(1), new CountDownLatch(1))
      val resources = for {
        wire <- proxy(db)
        old <- engine(db, db.wire(wire.uri), Pace.system, Nil)
        next <- engine(db)
      } yield (wire, old, next)
      run(resources.use { (wire, old, next) =>
        val waitsAfterDelete = (call: WireCall) => statement(call).contains("FROM system.mutations") && wire.calls.exists(deleting)
        (for {
          _ <- old.write(acquire(First))
          _ <- IO(wire.arm(waitsAfterDelete, Fault.Pause(parked, gate)))
          pass <- collect(old, guarded).start
          _ <- IO.blocking(Engines.await(parked))
          done <- next.settleDeletes(Nil)
          _ = assert(done, "the first delete finished while the guard held")
          _ <- handoff(old, next)
          _ <- IO(gate.countDown())
          report <- pass.joinWithNever
        } yield {
          assertEquals(report.guardLost, guarded)
          assertEquals(wire.calls.count(deleting) > 1, !guarded)
          assertEquals(versions(db), RetainedVersions, "the first delete was already registered under the old holder")
          assertEquals(report.headers > 0, !guarded)
        }).guarantee(IO(gate.countDown()))
      })
    }
  }

  private val Invalid: List[(String, Option[WriteView => Unit])] = List(
    "absent" -> None,
    "of another shape" -> Some(view => view.put(Row(LeaseKind, LeaseKey, "", Columns.empty.copy(s1 = First, n1 = view.stamp + Lifetime.toMillis)))),
    "deleted" -> Some(view => view.delete(LeaseKind, LeaseKey)),
    "expired" -> Some(expire),
    "owned by another holder" -> Some(view => view.put(lease(Second, view.stamp + Lifetime.toMillis)))
  )
  Invalid.foreach { (shape, replace) =>
    store.test(s"a guard $shape at the first look refuses even the floor unit and sends no delete") { db =>
      plant(db)
      run(proxy(db).flatMap(wire => engine(db, db.wire(wire.uri), Pace.system, Nil).map((wire, _))).use { (wire, collector) =>
        for {
          _ <- replace.traverse_(change => collector.write(acquire(First)) *> collector.write(change))
          report <- collector.collect(Nil, Guard)
        } yield {
          assert(report.guardLost)
          assert(report.line.endsWith(" guard-lost=true"))
          assertEquals(report.removed, 0L)
          assertEquals(Planted.floor(db), None)
          assertEquals(versions(db), OldVersions)
          assert(!wire.calls.exists(deleting))
        }
      })
    }
  }

  List(Nil, List(Staged)).foreach { staged =>
    store.test(s"the final look reports expiry even with ${if (staged.isEmpty) "no delete" else "one completed staged delete"}") { db =>
      val (parked, gate) = (new CountDownLatch(1), new CountDownLatch(1))
      run(proxy(db).flatMap(wire => engine(db, db.wire(wire.uri), Pace.system, staged).map((wire, _))).use { (wire, collector) =>
        val deletes = staged.size
        val looks = deletes + 2
        (for {
          _ <- collector.write(acquire(First))
          _ <- IO.blocking(staged.foreach(_ => oldStage(db)))
          mark <- IO(wire.calls.size)
          _ <- IO(wire.arm(call => looking(call) && wire.calls.drop(mark).count(looking) == looks, Fault.Pause(parked, gate)))
          pass <- collector.collect(staged, Guard).start
          _ <- IO.blocking(Engines.await(parked))
          _ <- collector.write(expire)
          _ <- IO(gate.countDown())
          report <- pass.joinWithNever
        } yield {
          val requests = wire.calls.drop(mark)
          assertEquals(requests.count(deleting), deletes)
          assertEquals(requests.count(looking), looks)
          assert(report.guardLost)
          assertEquals(report.removed, deletes.toLong)
          if (staged.nonEmpty) {
            val stamp = db.rows(s"SELECT toUnixTimestamp64Milli(issued_at) AS stamp FROM control WHERE kind = 'commit' AND seq = ${report.head + 1}").head.whole("stamp")
            assertEquals(stamp - report.stageFloor, 7200.seconds.toMillis)
          }
        }).guarantee(IO(gate.countDown()))
      })
    }
  }

  store.test("a staged delete left unfinished across restart ends without removing anything after handoff") { db =>
    val pace = new ManualPace
    val staged = List(Staged)
    run((engine(db, db.wire(), pace, staged), engine(db, db.wire(), Pace.system, staged), failpoint(db, BeforeRewrite)).tupled.use { (old, next, hold) =>
      for {
        _ <- old.write(acquire(First))
        _ <- IO.blocking(oldStage(db))
        _ <- IO(pace.duringNextPause(() => pace.advance(Cutoff)))
        pass <- old.collect(staged, Guard).start
        _ <- hold.paused
        report <- pass.joinWithNever
        _ = assertEquals(report.unfinished, List(Staged.name))
        _ <- handoff(old, next)
        _ = assertEquals(count(db, s"${mutations(Staged.name)} AND NOT is_done"), 1L)
        _ <- hold.restart
        settled <- next.settleDeletes(staged)
      } yield {
        assert(settled)
        assertEquals(count(db, s"${mutations(Staged.name)} AND is_done"), 1L)
        assertEquals(count(db, Staged.name), 1L)
      }
    })
  }

  store.test("settle cannot combine Y's early empty list with X's later empty list") { db =>
    val tables = List(Other, Staged) // Y, then X in a per-table settle.
    val pace = new ManualPace
    val (observed, reply) = (new CountDownLatch(1), new CountDownLatch(1))
    val inner = db.wire()
    val first = new AtomicBoolean(true)
    val wire: Wire = request => {
      val answer = inner.send(request)
      val sql = request.query.collectFirst { case ("query", text) => text }.getOrElse(new String(request.body, java.nio.charset.StandardCharsets.UTF_8))
      if (sql.contains("FROM system.mutations") && !request.query.contains("param_table" -> "control") && first.getAndSet(false)) {
        observed.countDown()
        Engines.await(reply)
      }
      answer
    }
    val store = (engine(db, db.wire(), Pace.system, tables), engine(db, wire, pace, tables)).tupled
    run(store.use { (old, next) =>
      stoppedMerges(db, tables.map(_.name)).use { _ =>
        (for {
          _ <- old.write(acquire(First))
          _ <- IO.blocking(tables.foreach(oldStage(db, _)))
          _ <- delete(db, Staged.name, "1", guarded = true)
          // X remains pending while Y's delete is held before registration.
          settled <- failpoint(db, BeforeRegistration).use { heldY =>
            for {
              pendingY <- delete(db, Other.name, "1", guarded = true).start
              _ <- heldY.paused
              _ <- handoff(old, next)
              _ <- IO(pace.duringNextPause(() => pace.advance(Cutoff)))
              settling <- next.settleDeletes(tables).start
              _ <- IO.blocking(Engines.await(observed))
              _ <- heldY.release
              _ <- pendingY.joinWithNever
              _ <- IO.blocking {
                assertEquals((unfinished(db, Staged.name), unfinished(db, Other.name)), (1L, 1L))
                db.rows(s"KILL MUTATION WHERE database = currentDatabase() AND table = '${Staged.name}' AND NOT is_done")
                assertEquals(unfinished(db, Staged.name), 0L)
                reply.countDown()
              }
              result <- settling.joinWithNever
            } yield result
          }
        } yield assert(!settled, "Y registered before X ended, so there was no empty list")).guarantee(IO(reply.countDown()))
      }
    })
  }

  store.test("settle has one cutoff even with unfinished deletes on control and two staged tables") { db =>
    val tables = List(Staged, Other)
    val names = "control" :: tables.map(_.name)
    val pace = new ManualPace
    val pauses = new AtomicInteger(0)
    def atPause(): Unit = {
      pauses.incrementAndGet()
      pace.advance(Cutoff)
      pace.duringNextPause(() => atPause())
    }
    run(engine(db, db.wire(), pace, tables).use { collector =>
      stoppedMerges(db, names).use { _ =>
        for {
          _ <- collector.write(acquire(First))
          _ <- IO.blocking(tables.foreach(oldStage(db, _)))
          _ <- names.traverse_(name => delete(db, name, "1", guarded = true))
          _ <- IO.blocking(names.foreach(name => assertEquals(unfinished(db, name), 1L)))
          _ <- IO(pace.duringNextPause(() => atPause()))
          settled <- collector.settleDeletes(tables)
          _ = assert(!settled)
          _ = assertEquals(pauses.get(), 1)
          _ <- IO(pace.duringNextPause(() => {
            db.rows("KILL MUTATION WHERE database = currentDatabase() AND NOT is_done")
            pace.advance(Cutoff)
          }))
          emptyAtCutoff <- collector.settleDeletes(tables)
        } yield assert(emptyAtCutoff, "an empty look still succeeds at the cutoff")
      }
    })
  }

  store.test("settle ends a failed delete but neither waits for nor kills an unrelated failed mutation") { db =>
    plant(db)
    val tables = List(Staged)
    run(engine(db, db.wire(), Pace.system, tables).use { collector =>
      for {
        _ <- IO.blocking {
          oldStage(db)
          db.command(s"ALTER TABLE ${Staged.name} UPDATE payload = toString(throwIf(payload = 'bytes')) WHERE 1")
        }
        _ <- delete(db, "control", "throwIf(kind = 'item') = 0", guarded = false)
        _ <- IO.blocking {
          val started = System.nanoTime()
          while (count(db, s"${mutations(Staged.name)} AND NOT is_done AND latest_fail_reason != ''") == 0L) {
            assert(System.nanoTime() - started < ServerSuite.TestBound.toNanos, "the UPDATE never failed on the server")
            Thread.`yield`()
          }
        }
        settled <- collector.settleDeletes(tables)
      } yield {
        assert(settled)
        assertEquals(unfinished(db, "control"), 0L)
        assertEquals(unfinished(db, Staged.name), 1L)
        assertEquals(versions(db), OldVersions)
        assertEquals(count(db, Staged.name), 1L)
      }
    })
  }

  store.test("the before-delete effect commits through the writer and runs once across multiple deletes") { db =>
    plant(db)
    val calls = new AtomicInteger
    val (parked, wireGate) = (new CountDownLatch(1), new CountDownLatch(1))
    run(proxy(db).use { wire => (engine(db, db.wire(wire.uri), Pace.system, Nil), engine(db)).tupled.use { (holder, observer) =>
      (for {
        _ <- holder.write(acquire(First))
        _ <- IO(wire.arm(deleting, Fault.Pause(parked, wireGate)))
        pass <- holder.collectChecked(Nil, Guard, holder.write { view =>
          calls.incrementAndGet()
          view.put(Engines.row("case.intent", "mark", "written"))
        }).start
        _ <- IO.blocking(Engines.await(parked))
        mark <- observer.read(_.get("case.intent", "mark"))
        _ = assert(mark.nonEmpty, "the first submit sees a committed mark")
        _ <- IO(wireGate.countDown())
        report <- pass.joinWithNever
      } yield {
        assertEquals(calls.get(), 1)
        assert(wire.calls.count(deleting) > 1)
        assert(report.report.removed > 0)
        assertEquals(versions(db), RetainedVersions)
      }).guarantee(IO(wireGate.countDown()))
    }})
  }

  store.test("before-delete failure is propagated without submitting any delete") { db =>
    plant(db)
    val refused = new IllegalStateException("durable mark refused")
    run(proxy(db).use { wire => engine(db, db.wire(wire.uri), Pace.system, Nil).use { holder =>
      for {
        _ <- holder.write(acquire(First))
        answer <- holder.collectChecked(Nil, Guard, IO.raiseError(refused)).attempt
      } yield {
        answer match {
          case Left(CollectionInterrupted(writes, reason)) =>
            assertEquals(reason, refused)
            assertEquals(writes.floor, CollectionWrite.Written)
          case other => fail(s"expected interrupted admission, got $other")
        }
        assert(!wire.calls.exists(deleting))
        assertEquals(versions(db), OldVersions)
      }
    }})
  }

  store.test("before-delete does not run on an empty pass, a missing table or an already lost guard") { db =>
    val calls = new AtomicInteger
    val effect = IO(calls.incrementAndGet()).void
    run(engine(db).use { holder =>
      for {
        emptyLost <- holder.collectChecked(Nil, Guard, effect)
        _ <- holder.write(acquire(First))
        empty <- holder.collectChecked(Nil, Guard, effect)
        missing <- Engines.code(holder.collectChecked(List(Staged), Guard, effect))
      } yield {
        assert(emptyLost.report.guardLost)
        assert(!emptyLost.writes.began)
        assertEquals(empty.report.removed, 0L)
        assert(!empty.report.guardLost)
        assertEquals(missing, Left("store-unavailable"))
        assertEquals(calls.get(), 0)
      }
    })
  }

  store.test("the guard is checked again after the before-delete effect") { db =>
    plant(db)
    run(proxy(db).use { wire => engine(db, db.wire(wire.uri), Pace.system, Nil).use { holder =>
      for {
        _ <- holder.write(acquire(First))
        report <- holder.collectChecked(Nil, Guard, holder.write(expire))
      } yield {
        assert(report.report.guardLost)
        assert(!wire.calls.exists(deleting))
        assertEquals(versions(db), OldVersions)
      }
    }})
  }

  store.test("legacy guarded collection still works without the checked collector's temporary-table grant") { db =>
    plant(db)
    val calls = new AtomicInteger
    val core = s"SELECT ON ${db.name}.control, ALTER DELETE ON ${db.name}.control, INSERT ON ${db.name}.control, " +
      s"SELECT ON ${db.name}.incarnation, INSERT ON ${db.name}.incarnation"
    run(engine(db).use { holder =>
      holder.write(acquire(First)) *> mutationObserver(db, Pace.system, core).use { (user, observer) =>
        for {
          _ <- IO.blocking(db.command(s"REVOKE ${Collecting.ExplainMutations} FROM $user"))
          checked <- observer.collectChecked(Nil, Guard, IO(calls.incrementAndGet()).void).attempt
          report <- observer.collect(Nil, Guard)
        } yield {
          checked match {
            case Left(error: CollectionNotPermitted) => assertEquals(error.missing, List(Collecting.ExplainMutations))
            case other => fail(s"expected the checked collector's privilege refusal, got $other")
          }
          assertEquals(calls.get(), 0)
          assert(!report.guardLost)
          assertEquals(versions(db), RetainedVersions)
        }
      }
    })
  }

  private def mutationObserver(db: TestDatabase, pace: Pace, grants: String): Resource[IO, (String, ClickHouseEngine)] =
    mutationObserver(db, pace, grants, db.endpoint.uri)

  private def mutationObserver(db: TestDatabase, pace: Pace, grants: String, uri: java.net.URI): Resource[IO, (String, ClickHouseEngine)] = {
    val user = "observer_" + java.util.UUID.randomUUID().toString.replace("-", "")
    val config = Engines.config(db, Engines.Units)
    for {
      _ <- Resource.make(IO.blocking(db.command(s"CREATE USER $user IDENTIFIED WITH no_password")))(_ => IO.blocking(db.command(s"DROP USER $user")))
      _ <- Resource.eval(IO.blocking(db.command(s"GRANT SELECT ON system.mutations, CREATE TEMPORARY TABLE ON *.*, $grants TO $user")))
      wire <- Resource.fromAutoCloseable(IO(HttpWire(config.endpoint.copy(uri = uri, user = user, passwordFile = None), config.connectTimeout, config.maxAnswerBytes)))
      observer <- ClickHouseEngine.over(wire, config, pace)
    } yield (user, observer)
  }

  private def refusedGrants(answer: Either[Throwable, Boolean]): List[String] = answer match {
    case Left(error: CollectionNotPermitted) => error.missing
    case other => fail(s"expected CollectionNotPermitted, got $other")
  }

  store.test("a privilege refusal never invokes the before-delete effect") { db =>
    plant(db)
    val calls = new AtomicInteger
    run(engine(db).use { holder =>
      holder.write(acquire(First)) *> mutationObserver(db, Pace.system, s"SELECT ON ${db.name}.control").use { (_, observer) =>
        observer.collectChecked(Nil, Guard, IO(calls.incrementAndGet()).void).attempt.map { answer =>
          answer match {
            case Left(error: CollectionNotPermitted) => assertEquals(error.missing, List(s"ALTER DELETE ON ${db.name}.control"))
            case other => fail(s"expected admission to refuse, got $other")
          }
          assertEquals(calls.get(), 0)
        }
      }
    })
  }

  List(true, false).foreach { revoke =>
    val scenario = if (revoke) "names a denied staged delete" else "keeps a lost staged delete answer uncertain"
    store.test(s"checked collection $scenario") { db =>
      val (entered, proceed, answered) = (new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1))
      val grant = s"ALTER DELETE ON ${db.name}.${Staged.name}"
      val core = s"SELECT, INSERT, ALTER DELETE ON ${db.name}.control, SELECT, INSERT ON ${db.name}.incarnation, " +
        s"SELECT(stage) ON ${db.name}.${Staged.name}, $grant"
      def submission(call: WireCall): Boolean = deleting(call) && statement(call).startsWith(s"ALTER TABLE ${Staged.name} ")
      run(proxy(db).use { wire =>
        val fixtures = engine(db, db.wire(), Pace.system, List(Staged)).flatMap { holder =>
          mutationObserver(db, Pace.system, core, wire.uri).map((user, observer) => (holder, user, observer))
        }
        fixtures.use { (holder, user, observer) =>
          val mark = observer.write(_.put(Engines.row("case.intent", "mark", "written")))
          for {
            _ <- IO.blocking(oldStage(db))
            _ <- holder.write(acquire(First))
            _ <- IO(wire.arm(submission, if (revoke) Fault.Pause(entered, proceed) else Fault.DropAnswer(() => answered.countDown())))
            result <- observer.collectChecked(List(Staged), Guard, mark).attempt.background.use { answer =>
              val interrupt = if (revoke) IO.blocking {
                Engines.await(entered)
                db.command(s"REVOKE $grant FROM $user")
                proceed.countDown()
              } else IO.blocking(Engines.await(answered))
              (interrupt *> answer.flatMap(_.embedNever)).guarantee(IO(proceed.countDown()))
            }
            retained <- holder.read(_.get("case.intent", "mark"))
          } yield {
            result match {
              case Left(CollectionInterrupted(writes, reason)) =>
                assertEquals(writes, CollectionWrites(CollectionWrite.Written, CollectionWrite.Written))
                if (revoke) reason match {
                  case denied: CollectionNotPermitted => assertEquals(denied.missing, List(grant))
                  case other => fail(s"expected the target grant denial, got $other")
                }
                else assertEquals(reason, ClickHouseFailure(ClickHouseFailure.Kind.Unavailable))
              case other => fail(s"expected an interrupted checked pass, got $other")
            }
            assert(retained.nonEmpty)
            assertEquals(wire.calls.count(submission), 1)
          }
        }
      })
    }
  }

  store.test("named settlement refuses a row policy that hides a held delete despite SELECT and inventory grants") { db =>
    val pace = new ManualPace
    val policy = "hide_" + db.name
    run((engine(db, db.wire(), Pace.system, List(Staged)) *> mutationObserver(db, pace, s"SHOW TABLES ON ${db.name}.*")).use { (user, successor) =>
      failpoint(db, BeforeRewrite).use { hold =>
        Resource.make(IO.blocking(db.command(s"CREATE ROW POLICY $policy ON system.mutations FOR SELECT USING database != '${db.name}' TO $user")))(
          _ => IO.blocking(db.command(s"DROP ROW POLICY IF EXISTS $policy ON system.mutations"))).use { _ =>
          for {
            _ <- IO.blocking(oldStage(db))
            _ <- delete(db, Staged.name, "1", guarded = false)
            _ <- hold.paused
            legacy <- successor.settleDeletes(List(Staged))
            answer <- successor.settleNamedDeletes(List(Staged.name)).attempt
            _ = assert(legacy, "the legacy overload observes the filtered list unchanged")
            _ = assertEquals(refusedGrants(answer), List(Collecting.UnfilteredMutations))
            _ <- IO.blocking(db.command(s"DROP ROW POLICY $policy ON system.mutations"))
            _ <- IO(pace.duringNextPause(() => pace.advance(Cutoff)))
            pending <- successor.settleNamedDeletes(List(Staged.name))
            _ <- hold.release
            settled <- successor.settleNamedDeletes(List(Staged.name))
          } yield {
            assert(!pending)
            assert(settled)
          }
        }
      }
    })
  }

  List(1, 2).foreach { at =>
    store.test(s"named settlement names the mutation-list grant when it is withdrawn at look $at") { db =>
      val (entered, proceed) = (new CountDownLatch(1), new CountDownLatch(1))
      val looks = new AtomicInteger
      val grant = Collecting.ReadMutations
      run(proxy(db).use { wire =>
        val fixtures = engine(db, db.wire(), Pace.system, List(Staged)) *>
          mutationObserver(db, new ManualPace, s"SHOW TABLES ON ${db.name}.*", wire.uri)
        fixtures.use { (user, successor) => failpoint(db, BeforeRewrite).use { hold =>
          (for {
            _ <- IO.blocking(oldStage(db))
            _ <- delete(db, Staged.name, "1", guarded = false)
            _ <- hold.paused
            _ <- IO(wire.arm(call => statement(call).contains("FROM system.mutations WHERE") && looks.incrementAndGet() == at,
              Fault.Pause(entered, proceed)))
            checking <- successor.settleNamedDeletes(List(Staged.name)).attempt.start
            _ <- IO.blocking(Engines.await(entered))
            _ <- IO.blocking(db.command(s"REVOKE $grant FROM $user"))
            _ <- IO(proceed.countDown())
            answer <- checking.joinWithNever
          } yield assertEquals(refusedGrants(answer), List(grant))).guarantee(IO(proceed.countDown()))
        }}
      })
    }
  }

  store.test("a named observe-only successor needs ALTER DELETE only to end a failed delete") { db =>
    val pace = new ManualPace
    val alter = s"ALTER DELETE ON ${db.name}.${Staged.name}"
    run((engine(db, db.wire(), Pace.system, List(Staged)) *> mutationObserver(db, pace, s"SHOW TABLES ON ${db.name}.*")).use { (user, successor) =>
      failpoint(db, BeforeRewrite).use { hold =>
        for {
          _ <- IO.blocking(oldStage(db))
          _ <- delete(db, Staged.name, "throwIf(payload = 'bytes') = 0", guarded = false)
          _ <- hold.paused
          _ <- IO(pace.duringNextPause(() => pace.advance(Cutoff)))
          pending <- successor.settleNamedDeletes(List(Staged.name))
          _ <- hold.release
          _ <- IO.blocking {
            val started = System.nanoTime()
            while (count(db, s"${mutations(Staged.name)} AND NOT is_done AND latest_fail_reason != ''") == 0L) {
              assert(System.nanoTime() - started < ServerSuite.TestBound.toNanos, "the DELETE never failed on the server")
              Thread.`yield`()
            }
          }
          refused <- successor.settleNamedDeletes(List(Staged.name)).attempt
          remains <- IO.blocking(unfinished(db, Staged.name))
          _ <- IO.blocking(db.command(s"GRANT $alter TO $user"))
          settled <- successor.settleNamedDeletes(List(Staged.name))
        } yield {
          assert(!pending)
          assertEquals(refusedGrants(refused), List(alter))
          assertEquals(remains, 1L)
          assert(settled)
          assertEquals(count(db, Staged.name), 1L)
        }
      }
    })
  }

  store.test("collection table verification agrees with collect on missing or incompatible definitions without writing") { db =>
    def snapshot = IO.blocking {
      val tables = db.rows("SELECT name FROM system.tables WHERE database = currentDatabase() ORDER BY name").map(_.text("name"))
      (tables, count(db, "control"), count(db, "incarnation"))
    }
    def refused(engine: ClickHouseEngine, code: String): IO[Unit] = for {
      before <- snapshot
      verified <- Engines.code(engine.verifyCollectionTables(List(Staged)))
      collected <- Engines.code(engine.collect(List(Staged)))
      after <- snapshot
    } yield {
      assertEquals(verified, Left(code))
      assertEquals(collected, verified)
      assertEquals(after, before)
    }
    run(engine(db).use { engine =>
      for {
        _ <- refused(engine, "store-unavailable")
        _ <- IO.blocking(db.command(s"CREATE TABLE ${Staged.name} (n UInt64) ENGINE = Memory"))
        _ <- refused(engine, "store-layout")
        _ <- IO.blocking { db.command(s"DROP TABLE ${Staged.name} SYNC"); db.command(Staged.create) }
        before <- snapshot
        _ <- engine.verifyCollectionTables(List(Staged))
        after <- snapshot
      } yield assertEquals(after, before)
    })
  }

  store.test("named settlement requires inventory visibility for a dropped target and still waits on live targets") { db =>
    val user = "settle_named_" + java.util.UUID.randomUUID().toString.replace("-", "")
    val database = db.name
    val inventory = s"SHOW TABLES ON $database.*"
    val target = s"SHOW TABLES ON $database.${Staged.name}"
    val account = Resource.make(IO.blocking(db.command(s"CREATE USER $user IDENTIFIED WITH no_password")))(_ => IO.blocking(db.command(s"DROP USER $user")))
    val config = Engines.config(db, Engines.Units)
    val pace = new ManualPace
    val observing = Resource.fromAutoCloseable(IO(HttpWire(config.endpoint.copy(user = user, passwordFile = None), config.connectTimeout, config.maxAnswerBytes)))
      .flatMap(wire => ClickHouseEngine.over(wire, config, pace))
    def missing(answer: Either[Throwable, Boolean]): List[String] = answer match {
      case Left(error: CollectionNotPermitted) => error.missing
      case other => fail(s"expected CollectionNotPermitted, got $other")
    }
    run((engine(db, db.wire(), Pace.system, List(Staged, Other)) *> account *> observing).use { next =>
      failpoint(db, BeforeRewrite).use { hold =>
        for {
          _ <- IO.blocking {
            oldStage(db)
            db.command(s"DROP TABLE ${Other.name} SYNC")
            db.command(s"GRANT SELECT ON system.mutations, CREATE TEMPORARY TABLE ON *.*, SHOW TABLES ON $database.control, SHOW TABLES ON $database.${Other.name} TO $user")
          }
          unproven <- next.settleNamedDeletes(List(Other.name)).attempt
          hidden <- next.settleNamedDeletes(List(Staged.name)).attempt
          _ = assertEquals(missing(unproven), List(inventory))
          _ = assertEquals(missing(hidden), List(target))
          _ <- IO.blocking(db.command(s"GRANT $inventory TO $user"))
          _ <- delete(db, Staged.name, "1", guarded = false)
          _ <- hold.paused
          _ <- IO(pace.duringNextPause(() => pace.advance(Cutoff)))
          unfinished <- next.settleNamedDeletes(List(Other.name, Staged.name))
          _ = assert(!unfinished, "confirming the dropped table must not hide an unfinished live delete")
          _ <- hold.release
          settled <- next.settleNamedDeletes(List(Other.name, Staged.name))
          strict <- next.settleDeletes(List(Other)).attempt
        } yield {
          assert(settled)
          assertEquals(missing(strict), List(s"SHOW TABLES ON $database.${Other.name}"))
        }
      }
    })
  }

  store.test("settle requires mutation-list and target visibility, and sees a pending staged delete without ALTER DELETE") { db =>
    val user = "settle_" + java.util.UUID.randomUUID().toString.replace("-", "")
    val list = "SELECT ON system.mutations"
    val target = s"SHOW TABLES ON ${db.name}.${Staged.name}"
    val tables = List(Staged)
    val pace = new ManualPace
    val account = Resource.make(IO.blocking(db.command(s"CREATE USER $user IDENTIFIED WITH no_password")))(_ => IO.blocking(db.command(s"DROP USER $user")))
    def missing(answer: Either[Throwable, Boolean]): List[String] = answer match {
      case Left(error: CollectionNotPermitted) => error.missing
      case other => fail(s"expected CollectionNotPermitted, got $other")
    }
    val config = Engines.config(db, Engines.Units)
    val observing = Resource.fromAutoCloseable(IO(HttpWire(config.endpoint.copy(user = user, passwordFile = None), config.connectTimeout, config.maxAnswerBytes)))
      .flatMap(wire => ClickHouseEngine.over(wire, config, pace))
    val fixtures = engine(db, db.wire(), Pace.system, tables) *> stoppedMerges(db, List(Staged.name)) *> account *> observing
    run(fixtures.use { next =>
      for {
        _ <- IO.blocking {
          oldStage(db)
          db.command(s"GRANT SELECT ON ${db.name}.control TO $user")
        }
        _ <- delete(db, Staged.name, "1", guarded = false)
        noList <- next.settleDeletes(Nil).attempt
        _ = assertEquals(missing(noList), List(list))
        _ <- IO.blocking(db.command(s"GRANT $list TO $user"))
        hidden <- next.settleDeletes(tables).attempt
        _ = assertEquals(missing(hidden), List(target))
        _ <- IO.blocking(db.command(s"GRANT $target TO $user"))
        _ <- IO(pace.duringNextPause(() => pace.advance(Cutoff)))
        settled <- next.settleDeletes(tables)
        _ = assert(!settled, "the restricted identity can see the unfinished delete")
        _ <- IO.blocking(db.rows(s"KILL MUTATION WHERE database = currentDatabase() AND table = '${Staged.name}' AND NOT is_done"))
        empty <- next.settleDeletes(tables)
      } yield assert(empty)
    })
  }

  store.test("settle refuses visibility revoked between polls of a pending delete") { db =>
    val user = "settle_" + java.util.UUID.randomUUID().toString.replace("-", "")
    val target = s"SHOW TABLES ON ${db.name}.${Staged.name}"
    val tables = List(Staged)
    val pace = new ManualPace
    val (parked, gate) = (new CountDownLatch(1), new CountDownLatch(1))
    val account = Resource.make(IO.blocking(db.command(s"CREATE USER $user IDENTIFIED WITH no_password")))(_ => IO.blocking(db.command(s"DROP USER $user")))
    val config = Engines.config(db, Engines.Units)
    val observer = Resource.fromAutoCloseable(IO(HttpWire(config.endpoint.copy(user = user, passwordFile = None), config.connectTimeout, config.maxAnswerBytes)))
      .flatMap(wire => ClickHouseEngine.over(wire, config, pace))
    run((engine(db, db.wire(), Pace.system, tables) *> account *> observer).use { next =>
      failpoint(db, BeforeRewrite).use { hold =>
        (for {
          _ <- IO.blocking {
            oldStage(db)
            db.command(s"GRANT SELECT ON system.mutations, SHOW TABLES ON ${db.name}.control, $target TO $user")
          }
          _ <- delete(db, Staged.name, "1", guarded = false)
          _ <- hold.paused
          _ <- IO(pace.duringNextPause(() => { parked.countDown(); Engines.await(gate) }))
          settling <- next.settleDeletes(tables).attempt.start
          _ <- IO.blocking(Engines.await(parked))
          _ <- IO.blocking {
            db.command(s"REVOKE $target FROM $user")
            assertEquals(unfinished(db, Staged.name), 1L)
            gate.countDown()
          }
          answer <- settling.joinWithNever
          _ = answer match {
            case Left(error: CollectionNotPermitted) => assertEquals(error.missing, List(target))
            case other => fail(s"expected CollectionNotPermitted during the same wait, got $other")
          }
          _ <- IO.blocking(db.command(s"GRANT $target TO $user"))
          _ <- hold.release
          _ <- IO.blocking(db.rows(s"KILL MUTATION WHERE database = currentDatabase() AND table = '${Staged.name}' AND NOT is_done"))
          empty <- next.settleDeletes(tables)
        } yield assert(empty)).guarantee(IO(gate.countDown()))
      }
    })
  }

  store.test("settle ends failed deletes on two tables at different polls") { db =>
    val tables = List(Staged, Other)
    val pace = new ManualPace
    def awaitFailure(table: StagedTable): Unit = {
      val started = System.nanoTime()
      while (count(db, s"${mutations(table.name)} AND NOT is_done AND latest_fail_reason != ''") == 0L) {
        assert(System.nanoTime() - started < ServerSuite.TestBound.toNanos, s"${table.name} did not fail its delete")
        Thread.`yield`()
      }
    }
    val wire = new RecordingWire(db.wire())
    run(engine(db, wire, pace, tables).use { next =>
      stoppedMerges(db, List(Other.name)).use { _ =>
        for {
          _ <- IO.blocking(tables.foreach(oldStage(db, _)))
          _ <- tables.traverse_(table => delete(db, table.name, "throwIf(payload = 'bytes') = 0", guarded = false))
          ids <- IO.blocking(tables.map(table => table.name -> db.rows(s"SELECT mutation_id FROM ${mutations(table.name)} AND NOT is_done").head.text("mutation_id")))
          _ <- IO.blocking(awaitFailure(Staged))
          _ <- IO(pace.duringNextPause(() => {
            assertEquals(unfinished(db, Staged.name), 0L, "the first failed delete was ended")
            assertEquals(unfinished(db, Other.name), 1L, "the second delete is not yet failed")
            db.command(s"SYSTEM START MERGES ${Other.name}")
            awaitFailure(Other)
            pace.duringNextPause(() => pace.advance(Cutoff))
          }))
          settled <- next.settleDeletes(tables)
        } yield {
          assert(settled, "the second failed delete did not have to wait for the cutoff")
          assertEquals(unfinished(db, Other.name), 0L)
          val kills = wire.requests.filter(request => request.query.exists { case (name, value) => name == "query" && value.startsWith("KILL MUTATION") } ||
            new String(request.body, java.nio.charset.StandardCharsets.UTF_8).startsWith("KILL MUTATION"))
          assertEquals(kills.map { request =>
            val parameters = request.query.toMap
            parameters("param_table") -> parameters("param_id")
          }, ids)
        }
      }
    })
  }

}
