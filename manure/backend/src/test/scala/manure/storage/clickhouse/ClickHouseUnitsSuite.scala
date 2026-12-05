package manure.storage.clickhouse

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.nio.file.{Files,Path}
import java.time.Clock
import java.util.concurrent.{CopyOnWriteArrayList,CountDownLatch,TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean,AtomicReference}
import manure.*
import manure.storage.{ConfinedFile,ExistingFileAccess,RelativeName,RootLeaseKind,RootReplaced}
import ponygirls.auth.AccountFailure
import ponygirls.clickhouse.{ClickHouseEngine,Columns,Engines,Holding,KeyRange,ManualPace,RecordingWire,Row,SnapshotQuery,SnapshotTable}
import ponygirls.runtime.RuntimeFailure
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** The unit of work of Manure's storage on ClickHouse ([[ClickHouseUnits]]), in which the members of `Metadata` will
  * run: the root lease around the work and the root's two validations, the fence, a caller that is held while its
  * unit runs, and what a unit keeps of the rows it read and wrote. Each case has a database of its own on the server
  * the runner owns (`ClickHouseLeg`) and a payload root of its own. A row of one of the store's kinds stands for the
  * rows of the members to come.
  *
  * No case is decided by real time, and none sleeps: a unit is kept inside its work by a latch, and a case goes on
  * when the other side has arrived: when the engine holds a cancelled caller (`Holding.await`), and when a thread
  * waits at the monitor of the exclusive lease. The bound of a unit is met on a clock that the case moves
  * (`ManualPace`). A wait for the other side has a guard of 20 s, as the engine's suites' waits have
  * (`Engines.await`): it fails a case whose other side never comes, and decides none that passes.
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
  /** The same with the shared lease, over a wire that records what the process's engine sends, and on `pace`. */
  private def recorded(pace: Option[ManualPace]): Resource[IO,(Serving,RecordingWire)] = for
    owned <- ClickHouseLeg.owned
    files <- RootDirectories.resource(owned._1.config,true,RootLeaseKind.Shared)
    wire = new RecordingWire(owned._2.database.wire())
    engine <- pace.fold(Engines.over(owned._2.database,Engines.Units,wire))(Engines.over(owned._2.database,Engines.Units,wire,_))
  yield (Serving(owned._1.config,files,owned._2,engine),wire)
  /** What `unit` answers, and how many statements the engine sent for it. */
  private def sent[A](wire: RecordingWire)(unit: IO[A]): IO[(A,Int)] = IO(wire.requests.size).flatMap(before => unit.map(answer => (answer,wire.requests.size - before)))
  /** The fence's signal, which has ended when a unit was refused: a case in which it has not fails here. */
  private def signalled(signal: IO[Unit]): IO[Unit] = signal.timeoutTo(20.seconds,IO.raiseError(new AssertionError("the fence's signal did not end")))
  /** The units of the process after a start: the port over the root's rows lays the store out and adopts the root's
    * own binding, and the fence is given what that start accepted, from the two rows as they are then: the receipt's,
    * and with `compared` the binding's (a start whose work did not ask for the binding has none compared). */
  private def started(s: Serving,compared: Boolean): IO[(ClickHouseUnits,RootFence)] =
    val port = new ClickHouseRootBinding(s.engine,s.files.lease)
    val fence = new RootFence
    port.migrate() *> port.initialize(_.adopt(RootBinding.physical(s.files.payload))) *>
      s.store.own.read(view => (view.get("manure.root","binding"),view.get("manure.root","receipt"))).map { (binding,receipt) =>
        fence.accept(RootAccepted(receipt,Option.when(compared)(binding)))
        (new ClickHouseUnits(s.engine,s.files.lease,fence,Clock.systemUTC()),fence)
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

  /** A work that keeps the fence's refusal of its write to itself and returns as one that wrote. */
  private def swallowing(unit: WritingUnit): String =
    try unit.rows.put(row("b","kept to itself"))
    catch case _: StoreRefusal => ()
    "the work returned"

  test("the fence at a unit: a storage whose start accepted the store without a receipt writes until another engine begins a root-identity migration; from then on every unit that may write fails root-binding-changed and writes nothing: at its first use, where its work kept the refusal to itself and returned, and at its end where its work used nothing of the unit or only its head and its clock; a unit that only reads answers, and the fence's signal for the process ends then and not before") {
    serving(RootLeaseKind.Shared).use { s => started(s,true).flatMap { (units,fence) =>
      for
        before <- units.transaction { unit => unit.rows.put(row("a","before the receipt")); "written" }
        idle <- units.transaction(_ => "a work that uses nothing of its unit")
        // Asked without a wait: a signal that had ended and one that has not are not told apart by a race.
        quiet <- IO(fence.signalled)
        _ <- begin(s)
        log <- IO.blocking(this.units(s))
        writing <- failed(units.transaction(_.rows.put(row("b","after the receipt"))))
        reading <- failed(units.transaction(_.rows.get(Password,"a")))
        keeping <- failed(units.transaction(swallowing))
        unused <- failed(units.transaction(_ => "a work that uses nothing of its unit"))
        looking <- failed(units.transaction(unit => (unit.rows.head,unit.rows.stamp)))
        _ <- signalled(fence.refused)
        read <- units.read(unit => (unit.rows.get(Password,"a").map(_.body),unit.rows.get(Password,"b")))
        after <- IO.blocking(this.units(s))
      yield
        assertEquals((before,idle,quiet),("written","a work that uses nothing of its unit",false),"the fence's signal ended before a unit was refused")
        assertEquals(List(writing,reading,keeping,unused,looking),List.fill(5)(changed))
        assertEquals(changed.getMessage,"root-binding-changed")
        assertEquals((read,after),((Option("before the receipt"),None),log),"a refused unit wrote")
    }}.unsafeRunSync()
  }

  /** The uses of a unit that may write, each with the statements of a unit that makes it first and nothing else, in
    * a store where the fence holds: the opening read and the fence's two rows, which ride with a read of the store's
    * rows by their keys and are a statement of their own before every other use, and then the use's own. */
  private val uses: List[(String,WritingUnit => Any,Int,String)] = List(
    ("a read of a row",_.rows.get(Password,"a"),2,"none: the fence's two rows ride with the read"),
    ("a write",_.rows.put(row("written first","by a first use")),4,"the block and its read-back"),
    ("a deletion",_.rows.delete(Password,"never there"),4,"the block and its read-back"),
    ("a range",_.rows.range(KeyRange(Password,"",None,10,reverse = false)),3,"the range"),
    ("a statement of the storage's own",_.rows.select(SnapshotQuery("SELECT key FROM passwords ORDER BY key",List(SnapshotTable("passwords",Password,"")),Nil))(_.text("key")),4,"the statement, and the floor's statement that the engine sends after a statement of an adapter's own"),
    ("the unit's view for an adapter that reads",_.rows.view.get("account.layout","version"),3,"the adapter's read"),
    ("the unit's view for an adapter that writes",_.rows.writing.get("account.layout","version"),3,"the adapter's read"))

  test("the fence is judged at the first use of a unit that may write, whatever the use: the two rows ride with a read of the store's rows, and before a write, a deletion, a range, a statement of the storage's own and the unit's view for an adapter that reads or writes they are read by a statement of their own; once a root-identity migration began each such unit fails root-binding-changed there, its work goes no further, and nothing but the opening read and the two rows was sent") {
    recorded(None).use { (s,wire) =>
      for
        process <- started(s,true)
        units = process._1
        // The first unit of an engine that may write pays what a process pays once; the counts are of the units after it.
        _ <- units.transaction(_.rows.put(row("a","1")))
        holding <- uses.traverse((name,use,_,_) => sent(wire)(units.transaction { unit => use(unit); "the work went on" }).map(name -> _))
        _ <- begin(s)
        // The first unit after another engine's commit reads what that engine added to the chain.
        _ <- failed(units.transaction(_.rows.get(Password,"a")))
        log <- IO.blocking(this.units(s))
        refused <- uses.traverse { (name,use,_,_) =>
          val went = new AtomicBoolean(false)
          sent(wire)(failed(units.transaction { unit => use(unit); went.set(true) })).map(outcome => (name,outcome,went.get))
        }
        after <- IO.blocking(this.units(s))
      yield
        assertEquals(holding,uses.map((name,_,statements,_) => name -> ("the work went on",statements)),"the opening read, the fence's two rows, and the use's own: " + uses.map(_._4))
        assertEquals(refused,uses.map((name,_,_,_) => (name,(changed: Throwable,2),false)),"the opening read and the fence's two rows")
        assertEquals(after,log,"a refused unit wrote")
    }.unsafeRunSync()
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
      val units = new ClickHouseUnits(s.engine,s.files.lease,new RootFence,Clock.systemUTC())
      for
        _ <- new ClickHouseRootBinding(s.engine,s.files.lease).migrate()
        writing <- failed(units.transaction(_ => ran.set(true)))
        reading <- units.read(_.rows.get(Password,"a"))
      yield
        assert(writing.isInstanceOf[IllegalStateException] && !ran.get,writing)
        assertEquals(reading,None)
    }.unsafeRunSync()
  }

  test("what a unit read and wrote of the store's rows is kept for the unit, and the fence's two rows ride with its first read: a row is asked of the store once, a write or a deletion of the unit replaces what the unit read of the row, a unit that uses nothing reads the two rows when its work has returned, and a unit that only reads reads no fence; nothing is kept beyond the unit; and a row of another adapter's kind is not asked of the store's own rows") {
    recorded(None).use { (s,wire) =>
      for
        process <- started(s,true)
        units = process._1
        // The first unit of an engine that may write pays what a process pays once; the counts are of the units after it.
        _ <- units.transaction(_.rows.put(row("a","1")))
        reads <- sent(wire)(units.transaction { unit =>
          val first = unit.rows.all(Vector(Password -> "a",Password -> "b")).map(_.map(_.body))
          (first,unit.rows.get(Password,"a").map(_.body),unit.rows.get(Password,"b"))
        })
        writes <- sent(wire)(units.transaction { unit =>
          val before = unit.rows.all(Vector(Password -> "a",Password -> "b")).map(_.map(_.body))
          unit.rows.put(row("b","2"))
          unit.rows.delete(Password,"a")
          (before,unit.rows.get(Password,"b").map(_.body),unit.rows.get(Password,"a"),unit.rows.get("manure.root","receipt"))
        })
        nothing <- sent(wire)(units.transaction(_ => "nothing used"))
        looked <- sent(wire)(units.transaction(unit => unit.rows.head > 0 && unit.rows.stamp > 0))
        only <- sent(wire)(units.read(unit => (unit.rows.get(Password,"b").map(_.body),unit.rows.get(Password,"b").map(_.body))))
        unread <- sent(wire)(units.read(_ => "nothing read"))
        // The rows of the accounts and of the index are their adapters': by a key, a range, a write or a deletion.
        foreign <- List[UnitRows => Any](_.get("account.layout","version"),_.all(Vector(Password -> "b","retrieval.layout" -> "x")),
          _.read(Vector.empty,Vector(KeyRange("account.token","",None,1,reverse = false))),_.range(KeyRange("account.token","",None,1,reverse = false)),
          _.put(Row("account.layout","version","3",Columns.empty)),_.delete("account.layout","version")).traverse(use => sent(wire)(failed(units.transaction(unit => use(unit.rows)))))
        _ <- s.store.own.write(_.put(row("b","3")))
        anew <- units.read(_.rows.get(Password,"b").map(_.body))
        layout <- s.store.own.read(_.get("account.layout","version").map(_.body))
      yield
        // The opening read alone: the refusal comes before anything is asked of the store.
        foreign.foreach((failure,statements) => assert(failure.isInstanceOf[IllegalStateException] && statements == 1,(failure,statements)))
        assertEquals(layout,None,"a row of the accounts was written through the store's own rows")
        assertEquals(reads,((Vector(Option("1"),None),Option("1"),None),2),"the opening read, and one statement for the two rows and the fence's two")
        assertEquals(writes,((Vector(Option("1"),None),Option("2"),None,None),4),"the opening read, one statement for the two rows and the fence's two, the block and its read-back: a write of the unit did not replace what the unit had read")
        assertEquals((nothing,looked),(("nothing used",2),(true,2)),"the opening read, and the fence's two rows when the work has returned")
        assertEquals((only,unread),(((Option("2"),Option("2")),2),("nothing read",1)),"the opening read and one read of the row; the opening read alone")
        assertEquals(anew,Option("3"),"a row was kept beyond its unit")
    }.unsafeRunSync()
  }

  test("the bring-up of the accounts in a unit records the layout of the account kinds in a store that has none, in the unit's block, and finds it recorded afterwards, writing nothing; a store whose account kinds another layout wrote is refused by the account library's own refusal, and a work that keeps that refusal to itself beside a row it wrote, and returns, is answered the refusal and commits nothing") {
    // The store of this case was bound through the port over the root's rows, which prepares no accounts.
    serving(RootLeaseKind.Shared).use { s =>
      def layout: IO[Option[String]] = s.store.own.read(_.get("account.layout","version").map(_.body))
      for
        process <- started(s,true)
        units = process._1
        before <- (layout,IO.blocking(this.units(s))).tupled
        _ <- units.transaction(_.accounts.initialize())
        recorded <- (layout,IO.blocking(this.units(s))).tupled
        _ <- units.transaction(_.accounts.initialize())
        again <- IO.blocking(this.units(s))
        _ <- s.store.own.write(_.put(Row("account.layout","version","1",Columns.empty)))
        other <- failed(units.transaction(_.accounts.initialize()))
        log <- IO.blocking(this.units(s))
        kept <- failed(units.transaction { unit =>
          unit.rows.put(row("beside","a bring-up that was refused"))
          try unit.accounts.initialize()
          catch case _: AccountFailure => ()
          "the work returned"
        })
        after <- (IO.blocking(this.units(s)),committed(s,"beside")).tupled
      yield
        assertEquals((before._1,recorded._1,recorded._2 - before._2,again - recorded._2),(None,Option("2"),1L,0L))
        assertEquals((other,kept),(AccountFailure("config"): Throwable,AccountFailure("config"): Throwable))
        assertEquals(after,(log,None),"a unit whose bring-up of the accounts was refused committed")
    }.unsafeRunSync()
  }

  test("a read of the store's rows by keys and ranges is one statement where one may hold it: the rows of a range are kept as the keys' are, inside a read and by itself, more keys than one call takes are read in calls of 256, the first of a unit that may write with the fence's two rows among them, and no further call is made for keys whose rows a range of the first call returned") {
    recorded(None).use { (s,wire) =>
      val keys = Vector.tabulate(300)(index => Password -> f"k$index%03d")
      val present = keys.map(_._2).zipWithIndex.collect { case (key,index) if index % 3 == 0 => key }.toSet
      val expected = keys.map((_,key) => Option.when(present(key))("body of " + key))
      /** Four rows after the others, which one range returns. */
      val beyond = Vector("z1","z2","z3","z4")
      for
        process <- started(s,true)
        units = process._1
        _ <- units.transaction(unit => (present ++ beyond).foreach(key => unit.rows.put(row(key,"body of " + key))))
        ranged <- sent(wire)(units.transaction { unit =>
          val found = unit.rows.read(Vector(Password -> "k001"),Vector(KeyRange(Password,"k00",None,3,reverse = false),KeyRange(Password,"k29",None,100,reverse = true)))
          (found.map(_.map(_.key)),unit.rows.get(Password,"k003").map(_.body),unit.rows.get(Password,"k001"),unit.rows.get(Password,"k297").map(_.body))
        })
        first <- sent(wire)(units.transaction(_.rows.all(keys).map(_.map(_.body))))
        later <- sent(wire)(units.transaction { unit => unit.rows.get(Password,"a"); unit.rows.all(keys).map(_.map(_.body)) })
        reading <- sent(wire)(units.read(_.rows.all(keys).map(_.map(_.body))))
        alone <- sent(wire)(units.read { unit =>
          val found = unit.rows.range(KeyRange(Password,"k00",None,3,reverse = false)).map(_.key)
          (found,unit.rows.get(Password,"k003").map(_.body),unit.rows.all(Vector(Password -> "k000",Password -> "k006")).map(_.map(_.body)))
        })
        judged <- sent(wire)(units.transaction { unit =>
          (unit.rows.range(KeyRange(Password,"k00",None,3,reverse = false)).map(_.key),unit.rows.get(Password,"k006").map(_.body))
        })
        covered <- sent(wire)(units.read { unit =>
          // 256 keys, and four more that the range of the first call returns.
          val asked = keys.take(256) ++ beyond.map(Password -> _)
          val found = unit.rows.read(asked,Vector(KeyRange(Password,"z",None,10,reverse = false)))
          (found.map(_.map(_.key)),unit.rows.all(asked).map(_.map(_.body)))
        })
        fenced <- sent(wire)(units.transaction { unit =>
          // The first read of a unit that may write: 254 keys beside the fence's two, and the four that the range returns.
          val asked = keys.take(254) ++ beyond.map(Password -> _)
          val found = unit.rows.read(asked,Vector(KeyRange(Password,"z",None,10,reverse = false)))
          (found.map(_.map(_.key)),unit.rows.all(asked).map(_.map(_.body)))
        })
      yield
        assertEquals(fenced,((Vector(beyond),expected.take(254) ++ beyond.map(key => Option("body of " + key))),2),
          "the opening read and one call of the fence's two rows and 254 keys with the range: a second call was made for keys whose rows the range had returned")
        assertEquals(alone,((Vector("k000","k003","k006"),Option("body of k003"),Vector(Option("body of k000"),Option("body of k006"))),2),
          "the opening read and the range: a row that the range returned was asked for again by its key")
        assertEquals(judged,((Vector("k000","k003","k006"),Option("body of k006")),3),"the opening read, the fence's two rows and the range")
        assertEquals(covered,((Vector(beyond),expected.take(256) ++ beyond.map(key => Option("body of " + key))),2),
          "the opening read and one call of 256 keys with the range: a second call was made for keys whose rows the range had returned")
        assertEquals(ranged,((Vector(Vector("k000","k003","k006"),Vector("k297","k294","k291")),Option("body of k003"),None,Option("body of k297")),2),
          "the opening read, and one statement for the key, the two ranges and the fence's two rows: a row of a range was asked for again")
        assertEquals(first,(expected,3),"the opening read, a call of the fence's two rows and 254 keys, and a call of the other 46")
        assertEquals(later,(expected,4),"the opening read, the first read with the fence's rows, and calls of 256 and of 44 keys")
        assertEquals(reading,(expected,3),"the opening read, and calls of 256 and of 44 keys")
    }.unsafeRunSync()
  }

  test("a first read whose rows measure more than one call is answered reads the fence's two rows first, by themselves, and judges them: where the fence holds, the ranges and then the keys are read one by one, no key whose row a range returned among them, and once a root-identity migration began the unit fails root-binding-changed with no other row read") {
    recorded(None).use { (s,wire) =>
      // Two such rows measure more than a call of several keys is answered: a sixth of the engine's answer bound of 64 MiB.
      val large = "x" * 6000000
      val keys = Vector(Password -> "large-1",Password -> "large-2")
      def sizes(unit: WritingUnit): Vector[Option[Int]] = unit.rows.all(keys).map(_.map(_.body.length))
      /** The two rows by their keys and a range that returns the first of them, in one read; then the two again. */
      def overlapping(rows: UnitRows): (Vector[Vector[String]],Vector[Option[Int]]) =
        val found = rows.read(keys,Vector(KeyRange(Password,"large-1",None,1,reverse = false)))
        (found.map(_.map(_.key)),rows.all(keys).map(_.map(_.body.length)))
      for
        process <- started(s,true)
        units = process._1
        _ <- units.transaction(unit => keys.foreach((_,key) => unit.rows.put(row(key,large))))
        first <- sent(wire)(units.transaction(sizes))
        later <- sent(wire)(units.transaction { unit => unit.rows.get(Password,"a"); sizes(unit) })
        mixed <- sent(wire)(units.read(unit => overlapping(unit.rows)))
        mixedFirst <- sent(wire)(units.transaction(unit => overlapping(unit.rows)))
        _ <- begin(s)
        // The first unit after another engine's commit reads what that engine added to the chain.
        _ <- failed(units.transaction(_.rows.get(Password,"a")))
        refused <- sent(wire)(failed(units.transaction(sizes)))
      yield
        assertEquals(first,(Vector(Option(large.length),Option(large.length)),5),"the opening read, the call that is not answered, the fence's two rows, and the two keys one by one")
        assertEquals(later,(Vector(Option(large.length),Option(large.length)),5),"the opening read, the first read with the fence's rows, the call that is not answered, and the two keys one by one")
        assertEquals(refused,(changed: Throwable,3),"the opening read, the call that is not answered and the fence's two rows: a row was read for a unit that the fence refuses")
        val both = (Vector(Vector("large-1")),Vector(Option(large.length),Option(large.length)))
        assertEquals(mixed,(both,4),"the opening read, the call that is not answered, the range, and the one key whose row the range did not return")
        assertEquals(mixedFirst,(both,5),"the same after the fence's two rows: the row that the range returned was asked for again by its key")
    }.unsafeRunSync()
  }

  test("the bound of a unit is on its reads and on its commit: a work that wrote and returns within it commits, and one that wrote and outlasts it fails the unit unit-too-long, the engine's failure as it is, with no block sent; and a work that wrote nothing, whose reads were made in time, is answered however late it returns") {
    val pace = new ManualPace
    recorded(Some(pace)).use { (s,wire) =>
      val bound = Engines.Units.duration
      for
        process <- started(s,true)
        units = process._1
        // Within the bound: half of it passes inside the work.
        within <- units.transaction { unit => unit.rows.put(row("a","within the bound")); pace.advance(bound / 2); "committed" }
        blocks <- IO(wire.commits.size)
        // The whole bound passes inside the work, after it wrote.
        late <- failed(units.transaction { unit => unit.rows.put(row("a","beyond the bound")); pace.advance(bound) })
        after <- (IO(wire.commits.size),committed(s,"a")).tupled
        // The engine fails no unit that wrote nothing, whatever its age: this one read in time, and its work outlasts the bound.
        idle <- sent(wire)(units.transaction { unit => val read = unit.rows.get(Password,"a").map(_.body); pace.advance(bound); (read,"returned late") })
      yield
        assertEquals((bound,within,late),(60.seconds,"committed",StorageFailure(StorageFailureClass.UnitTooLong,None)))
        assertEquals(after,(blocks,Option("within the bound")),"a unit beyond its bound sent a block")
        assertEquals(idle,((Option("within the bound"),"returned late"),2),"the opening read and the row with the fence's two")
    }.unsafeRunSync()
  }

  test("a unit that the engine's queue does not admit has not started, and the storage passes the queue's refusal on as it is: admission-full, the shared runtime's failure, and the work never runs") {
    val admitted = for
      owned <- ClickHouseLeg.owned
      files <- RootDirectories.resource(owned._1.config,true,RootLeaseKind.Shared)
      config = ClickHouseLeg.config(owned._2.database)
      // A queue of one place, so that the case fills it with one unit.
      engine <- ClickHouseEngine.resource(config.copy(writers = config.writers.copy(maxQueued = 1)))
    yield Serving(owned._1.config,files,owned._2,engine)
    admitted.use { s =>
      val ran = new AtomicBoolean(false)
      val (inside,release) = (new CountDownLatch(1),new CountDownLatch(1))
      (for
        process <- started(s,true)
        units = process._1
        holder <- units.transaction { _ => inside.countDown(); Engines.await(release); "the holder ended" }.start
        _ <- IO.blocking(Engines.await(inside))
        // The one place of the queue is taken by a unit that has arrived there.
        waiting <- Holding.arriving(s.engine)(_ => "the unit that waited ran")
        beyond <- failed(units.transaction(_ => ran.set(true)))
        _ <- IO(release.countDown())
        ended <- (holder.joinWithNever,waiting).tupled
      yield
        assertEquals(beyond,RuntimeFailure("admission-full"))
        assert(!ran.get,"the work of a unit that was not admitted ran")
        assertEquals(ended,("the holder ended","the unit that waited ran"))
      ).guarantee(IO(release.countDown()))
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
