package manure.storage.clickhouse

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.nio.file.{Files,Path}
import java.util.concurrent.{CopyOnWriteArrayList,CountDownLatch,TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean,AtomicReference}
import manure.*
import manure.storage.{ConfinedFile,ExistingFileAccess,RelativeName,RootLeaseKind,RootReplaced}
import ponygirls.clickhouse.{ClickHouseEngine,Columns,Engines,Holding,RecordingWire,Row}
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import scala.jdk.CollectionConverters.*

/** The unit of work of Manure's storage on ClickHouse ([[ClickHouseUnits]]), in which the members of `Metadata` will
  * run: the root lease around the work and the root's two validations, the fence, a caller that is held while its
  * unit runs, and what a unit keeps of the rows it read and wrote. Each case has a database of its own on the server
  * the runner owns (`ClickHouseLeg`) and a payload root of its own. A row of one of the store's kinds stands for the
  * rows of the members to come.
  *
  * No case is decided by real time, and none sleeps: a unit is kept inside its work by a latch, and a case goes on
  * when the other side has arrived: when the engine holds a cancelled caller (`Holding.await`), and when a thread
  * waits at the monitor of the exclusive lease.
  */
final class ClickHouseUnitsSuite extends munit.FunSuite:
  import ManureKinds.Password
  private val changed = StoreRefusal(StoreRefusal.Reason.RootBindingChanged)
  private val volume = RootVolumeWitness(RootVolume("storage.example.test","computedisk-original"),"pod","claim","volume",Path.of("/data"))
  private def plan(database: RootMigrationDatabase,legacy: PhysicalRootBinding): RootMigrationPlan =
    RootMigrationPlan(database,Path.of("/payload"),None,legacy,legacy,volume,None,None,Vector.tabulate(RootMarker.Bytes)(_.toByte),"evidence of the suite")
  private def row(key: String,body: String): Row = Row(Password,key,body,Columns.empty)
  private def failed[A](call: IO[A]): IO[Throwable] = call.attempt.map(_.fold(identity,_ => fail("the call succeeded")))

  /** A process that serves on a store of its own: its configuration, its claimed root directories with a lease of
    * the payload root, the deployment's store and the process's engine. */
  private final case class Serving(config: Config,files: RootDirectories,store: ClickHouseDeployment,engine: ClickHouseEngine)
  private def serving(kind: RootLeaseKind): Resource[IO,Serving] = for
    owned <- ClickHouseLeg.owned
    files <- RootDirectories.resource(owned._1.config,true,kind)
    engine <- ClickHouseLeg.engine(owned._2.database)
  yield Serving(owned._1.config,files,owned._2,engine)
  /** The units of the process after a start: the port over the root's rows lays the store out and adopts the root's
    * own binding, and the fence is given what that start accepted, from the two rows as they are then: the receipt's,
    * and with `compared` the binding's (a start whose work did not ask for the binding has none compared). */
  private def started(s: Serving,compared: Boolean): IO[(ClickHouseUnits,RootFence)] =
    val port = new ClickHouseRootBinding(s.engine,s.files.lease)
    val fence = new RootFence
    port.migrate() *> port.initialize(_.adopt(RootBinding.physical(s.files.payload))) *>
      s.store.own.read(view => (view.get("manure.root","binding"),view.get("manure.root","receipt"))).map { (binding,receipt) =>
        fence.accept(RootAccepted(receipt,Option.when(compared)(binding)))
        (new ClickHouseUnits(s.engine,s.files.lease,fence),fence)
      }
  /** Another engine begins a root-identity migration on the store: the receipt, `pending`. */
  private def begin(s: Serving): IO[Unit] = ClickHouseLeg.engine(s.store.database).use { engine =>
    new ClickHouseRootMigration(engine,s.store.database.endpoint).exclusive(unit => unit.begin(plan(unit.view.database,RootBinding.physical(s.files.payload))))
  }
  private def committed(s: Serving,key: String): IO[Option[String]] = s.store.own.read(_.get(Password,key).map(_.body))
  private def units(s: Serving): Long = s.store.database.rows("SELECT count() AS units FROM control WHERE kind = 'commit' AND void = 0").head.whole("units")
  /** Waits, for no time but for the state, until `arrived`; a case in which it never does fails here. */
  private def await(what: String)(arrived: => Boolean): Unit =
    val bound = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
    while !arrived do
      if System.nanoTime() - bound > 0 then fail(what + " did not come")
      Thread.onSpinWait()
  /** Whether a thread waits to enter a body of the exclusive lease, at the monitor that the body in progress holds. */
  private def atLease: Boolean = Thread.getAllStackTraces.asScala.exists((thread,stack) => thread.getState == Thread.State.BLOCKED &&
    stack.exists(frame => frame.getClassName == "manure.storage.ExclusiveRootLease" && frame.getMethodName == "run"))

  /** A work that keeps the fence's refusal of its first write to itself and goes on to another. */
  private def swallowing(unit: WritingUnit): Unit =
    try unit.rows.put(row("b","kept to itself"))
    catch case _: StoreRefusal => ()
    unit.rows.delete(Password,"a")

  test("the fence at a unit: a storage whose start accepted the store without a receipt writes until another engine begins a root-identity migration; from then on a unit that may write fails root-binding-changed at its first use and writes nothing, also where its work keeps the refusal to itself, a unit that only reads answers, and the fence's signal for the process ends then and not before") {
    serving(RootLeaseKind.Shared).use { s => started(s,true).flatMap { (units,fence) =>
      for
        before <- units.transaction { unit => unit.rows.put(row("a","before the receipt")); "written" }
        quiet <- IO.race(fence.refused,IO.unit)
        _ <- begin(s)
        log <- IO.blocking(this.units(s))
        writing <- failed(units.transaction(_.rows.put(row("b","after the receipt"))))
        reading <- failed(units.transaction(_.rows.get(Password,"a")))
        keeping <- failed(units.transaction(swallowing))
        unused <- units.transaction(_ => "a work that uses nothing of its unit")
        _ <- fence.refused
        read <- units.read(unit => (unit.rows.get(Password,"a").map(_.body),unit.rows.get(Password,"b")))
        after <- IO.blocking(this.units(s))
      yield
        assertEquals((before,quiet),("written",Right(())),"the fence's signal ended before a unit was refused")
        assertEquals(List(writing,reading,keeping),List(changed,changed,changed))
        assertEquals((changed.getMessage,unused),("root-binding-changed","a work that uses nothing of its unit"))
        assertEquals((read,after),((Option("before the receipt"),None),log),"a refused unit wrote")
    }}.unsafeRunSync()
  }

  test("the fence compares the binding where the start's work asked for it, and only there: after the binding's row was replaced, a storage whose start compared it is refused its next unit that may write, and one whose start compared none writes on; and a unit that read the two rows before a receipt landed inside its work does not commit") {
    (List(true,false).traverse_ { compared => serving(RootLeaseKind.Shared).use { s => for
      process <- started(s,compared)
      _ <- s.store.rebind(PhysicalRootBinding(0x1234L,0x5678L).bytes)
      outcome <- process._1.transaction(_.rows.put(row("a","after another binding"))).attempt
      stored <- committed(s,"a")
    yield assertEquals((outcome,stored),if compared then (Left(changed),None) else (Right(()),Option("after another binding")),s"compared=$compared")
    }} *> serving(RootLeaseKind.Shared).use { s => for
      process <- started(s,true)
      // The unit is judged at its first use and passes; the receipt lands while its work goes on; its block then
      // names a head that is no longer the newest.
      lost <- failed(process._1.transaction { unit => unit.rows.put(row("a","under the binding of before")); begin(s).unsafeRunSync() })
      stored <- committed(s,"a")
    yield assertEquals((lost,stored),(StorageFailure(StorageFailureClass.ConflictWithWriter,None),None))
    }).unsafeRunSync()
  }

  test("a storage whose start has not ended its unit of the binding runs no unit that may write: the unit fails before its work runs, and a unit that only reads runs") {
    serving(RootLeaseKind.Shared).use { s =>
      val ran = new AtomicBoolean(false)
      val units = new ClickHouseUnits(s.engine,s.files.lease,new RootFence)
      for
        _ <- new ClickHouseRootBinding(s.engine,s.files.lease).migrate()
        writing <- failed(units.transaction(_ => ran.set(true)))
        reading <- units.read(_.rows.get(Password,"a"))
      yield
        assert(writing.isInstanceOf[IllegalStateException] && !ran.get,writing)
        assertEquals(reading,None)
    }.unsafeRunSync()
  }

  test("what a unit read and wrote of the store's rows is kept for the unit, and the fence's two rows ride with its first read: a row is asked of the store once, a write of the unit answers the reads after it, a unit whose first use is a write reads the two rows by a statement of their own, one that uses nothing sends none, and a unit that only reads reads no fence; nothing is kept beyond the unit") {
    ClickHouseLeg.owned.flatMap(owned => RootDirectories.resource(owned._1.config,true,RootLeaseKind.Shared).map(files => (owned,files))).use { case (owned,files) =>
      val wire = new RecordingWire(owned._2.database.wire())
      Engines.over(owned._2.database,Engines.Units,wire).use { engine =>
        val s = Serving(owned._1.config,files,owned._2,engine)
        /** What `unit` answers, and how many statements the engine sent for it. */
        def sent[A](unit: IO[A]): IO[(A,Int)] = IO(wire.requests.size).flatMap(before => unit.map(answer => (answer,wire.requests.size - before)))
        for
          process <- started(s,true)
          units = process._1
          // The first unit of an engine that may write pays what a process pays once; the counts are of the units after it.
          _ <- units.transaction(_.rows.put(row("a","1")))
          reads <- sent(units.transaction { unit =>
            val first = unit.rows.all(Vector(Password -> "a",Password -> "b")).map(_.map(_.body))
            (first,unit.rows.get(Password,"a").map(_.body),unit.rows.get(Password,"b"))
          })
          writes <- sent(units.transaction { unit =>
            unit.rows.put(row("b","2"))
            unit.rows.delete(Password,"a")
            (unit.rows.get(Password,"b").map(_.body),unit.rows.get(Password,"a"),unit.rows.get("manure.root","receipt"))
          })
          nothing <- sent(units.transaction(_ => "nothing used"))
          only <- sent(units.read(unit => (unit.rows.get(Password,"b").map(_.body),unit.rows.get(Password,"b").map(_.body))))
          _ <- owned._2.own.write(_.put(row("b","3")))
          anew <- units.read(_.rows.get(Password,"b").map(_.body))
        yield
          assertEquals(reads,((Vector(Option("1"),None),Option("1"),None),2),"the opening read, and one statement for the two rows and the fence's two")
          assertEquals(writes,((Option("2"),None,None),4),"the opening read, the fence's two rows, the block and its read-back")
          assertEquals(nothing,("nothing used",1),"the opening read alone")
          assertEquals(only,((Option("2"),Option("2")),2),"the opening read and one read of the row")
          assertEquals(anew,Option("3"),"a row was kept beyond its unit")
      }
    }.unsafeRunSync()
  }

  test("with the shared lease two units that only read are inside their work at the same time, and a unit that may write begins, commits and is answered while a unit that only reads is held inside its work, which goes on reading its own state") {
    serving(RootLeaseKind.Shared).use { s =>
      val events = new CopyOnWriteArrayList[String]
      val (inside,release) = (new CountDownLatch(1),new CountDownLatch(1))
      for
        process <- started(s,true)
        units = process._1
        first <- units.read { unit =>
          events.add("the first is inside"); inside.countDown(); Engines.await(release)
          events.add("the first ends"); unit.rows.get(Password,"a")
        }.start
        _ <- IO.blocking(Engines.await(inside))
        _ <- units.read(_ => events.add("the second was inside"))
        _ <- units.transaction { unit => unit.rows.put(row("a","beside a read")); events.add("the writing unit was inside") }
        stored <- committed(s,"a")
        beside <- IO(events.asScala.toList)
        _ <- IO(release.countDown())
        read <- first.joinWithNever
      yield
        assertEquals(beside,List("the first is inside","the second was inside","the writing unit was inside"))
        assertEquals((stored,read),(Option("beside a read"),None),"the unit that only reads did not read the state it opened at")
    }.unsafeRunSync()
  }

  test("with the exclusive lease a second unit that only reads, and a unit that may write, wait at the lease while a unit that only reads is inside its work: each enters when the one inside has ended, and the writing unit commits only then") {
    List(false,true).traverse_ { writing => serving(RootLeaseKind.Exclusive).use { s =>
      val events = new CopyOnWriteArrayList[String]
      val (inside,release) = (new CountDownLatch(1),new CountDownLatch(1))
      for
        process <- started(s,true)
        units = process._1
        first <- units.read { _ => events.add("the first is inside"); inside.countDown(); Engines.await(release); events.add("the first ends") }.start
        _ <- IO.blocking(Engines.await(inside))
        second <- (if writing then units.transaction { unit => events.add("the second is inside"); unit.rows.put(row("a","after the read")) }
          else units.read { _ => events.add("the second is inside"); () }).start
        _ <- IO.blocking(await("a thread at the lease")(atLease))
        waiting <- (IO(events.asScala.toList),committed(s,"a")).tupled
        _ <- IO(release.countDown())
        _ <- first.joinWithNever *> second.joinWithNever
        stored <- committed(s,"a")
      yield
        assertEquals(waiting,(List("the first is inside"),None),s"writing=$writing")
        assertEquals(events.asScala.toList,List("the first is inside","the first ends","the second is inside"),s"writing=$writing")
        assertEquals(stored,Option.when(writing)("after the read"))
    }}.unsafeRunSync()
  }

  test("the root is validated when the work of a unit begins and, in a unit that may write, once more before its block is sent: a root replaced under its path while the work is inside fails the unit with nothing written, and on a replaced root no work of either kind of unit runs") {
    serving(RootLeaseKind.Shared).use { s =>
      val path = s.config.dataDir
      val aside = path.resolveSibling("payloads-moved")
      val ran = new AtomicBoolean(false)
      def replace(): Unit = { Files.move(path,aside); Files.createDirectory(path) }
      /** The root is put back before anything else uses it. */
      val restore = IO.blocking { Files.delete(path); Files.move(aside,path) }
      for
        process <- started(s,true)
        units = process._1
        log <- IO.blocking(this.units(s))
        returning <- failed(units.transaction { unit => unit.rows.put(row("a","on a root that was replaced")); replace() })
        _ <- restore *> IO.blocking(replace())
        entering <- failed(units.transaction(_ => ran.set(true)))
        reading <- failed(units.read(_ => ran.set(true)))
        _ <- restore
        after <- (IO.blocking(this.units(s)),committed(s,"a")).tupled
        again <- units.transaction { unit => unit.rows.put(row("a","on the root itself")); "written" }
      yield
        List(returning,entering,reading).foreach(failure => assert(failure.isInstanceOf[RootReplaced],failure))
        assert(!ran.get,"the work of a unit ran on a root that was replaced")
        assertEquals((after,again),((log,None),"written"))
    }.unsafeRunSync()
  }

  test("a caller cancelled after its unit began is held until the unit has ended: the work opens a file after the cancellation came, the caller is let go only when the work has returned and the block is committed, and it closes the file its unit opened; the payload root then closes, which it refuses while a file of it is open") {
    serving(RootLeaseKind.Shared).use { s =>
      val events = new CopyOnWriteArrayList[String]
      val opened = new AtomicReference[ConfinedFile](null)
      val (inside,release) = (new CountDownLatch(1),new CountDownLatch(1))
      // As a file route's: what the work opened is left where the caller's own end finds it.
      val close = IO.blocking { events.add(Option(opened.getAndSet(null)).fold("the caller found no file") { file => file.close(); "the caller closed the file" }) }.void
      for
        process <- started(s,true)
        _ <- IO.blocking(Files.write(s.config.dataDir.resolve("held.bin"),Array[Byte](1,2,3)))
        caller <- process._1.transaction { unit =>
          unit.rows.put(row("a","of a held caller"))
          inside.countDown(); Engines.await(release)
          opened.set(s.files.payload.openExistingFile(RelativeName.parse("held.bin"),ExistingFileAccess.ReadOnly))
          events.add("the work opened the file")
        }.onCancel(close).start
        _ <- IO.blocking(Engines.await(inside))
        cancelling <- caller.cancel.start
        _ <- IO.blocking(Holding.await(s.engine,1))
        held <- IO(events.asScala.toList)
        _ <- IO(release.countDown())
        _ <- cancelling.joinWithNever
        outcome <- caller.join
        stored <- committed(s,"a")
      yield
        assertEquals(held,Nil,"the caller was let go while the work of its unit was inside")
        assert(outcome.isCanceled,outcome)
        assertEquals(events.asScala.toList,List("the work opened the file","the caller closed the file"))
        assertEquals(stored,Option("of a held caller"))
    }.unsafeRunSync()
  }
