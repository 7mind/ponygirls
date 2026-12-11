package ponygirls.clickhouse

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import java.util.concurrent.CountDownLatch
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

  private def oldStage(db: TestDatabase): Unit = {
    val stamp = Planted.now(db) - 3.hours.toMillis
    db.command(s"INSERT INTO ${Staged.name} VALUES ('case', 'source', '$stamp-old', 0, 'bytes')")
  }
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

  store.test("settle ends a failed delete and confirms an empty list") { db =>
    plant(db)
    run(engine(db).use { engine =>
      for {
        _ <- IO.blocking(db.command("ALTER TABLE control DELETE WHERE throwIf(kind = 'item') = 0"))
        settled <- engine.settleDeletes(Nil)
      } yield {
        assert(settled)
        assertEquals(count(db, s"${mutations("control")} AND NOT is_done"), 0L)
        assertEquals(versions(db), OldVersions)
      }
    })
  }

  store.test("settle refuses a user without SELECT ON system.mutations, and needs no ALTER DELETE on an empty list") { db =>
    val user = "settle_" + java.util.UUID.randomUUID().toString.replace("-", "")
    val privileges = "SELECT ON system.mutations"
    val account = Resource.make(IO.blocking(db.command(s"CREATE USER $user IDENTIFIED WITH no_password")))(_ => IO.blocking(db.command(s"DROP USER $user")))
    run(account.use { _ =>
      val config = Engines.config(db, Engines.Units)
      ClickHouseEngine.resource(config.copy(endpoint = config.endpoint.copy(user = user, passwordFile = None))).use { engine =>
        for {
          refused <- engine.settleDeletes(Nil).attempt
          _ = refused match {
            case Left(error: CollectionNotPermitted) => assertEquals(error.missing, List(privileges))
            case other => fail(s"expected CollectionNotPermitted, got $other")
          }
          _ <- IO.blocking(db.command(s"GRANT $privileges TO $user"))
          settled <- engine.settleDeletes(Nil)
        } yield assert(settled)
      }
    })
  }
}
