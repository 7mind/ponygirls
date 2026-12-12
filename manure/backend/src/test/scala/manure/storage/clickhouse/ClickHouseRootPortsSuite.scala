package manure.storage.clickhouse

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.nio.file.{Files,Path}
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import manure.*
import manure.storage.{RootLeaseKind,RootReplaced}
import ponygirls.clickhouse.{Answer,ClickHouseEngine,ClickHouseFailure,Columns,EngineConfig,Engines,Fault,FaultProxy,Held,ManualPace,Payload,Row,Statement}
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import scala.concurrent.duration.*

/** What only the ClickHouse storage of the two root ports has (`manure.storage.clickhouse`), beside the contract
  * that it shares with the other stores (`RootBindingClickHouseSuite`): what its units answer on a database that was
  * never laid out or not to its end, the store's layout and its number, rows that this storage did not write, units
  * of two engines at one head, the mark of a start against a block that an earlier engine left on its way, and the
  * bound of a unit around a start's work. Each case has a database of its own on the server the runner owns
  * (`ClickHouseLeg`) and a payload root of its own.
  *
  * No case is decided by real time, and none sleeps: the order of two engines' steps is made by latches inside a
  * unit's work and by a proxy that holds a statement until the case lets it go, and the case of a unit's bound moves
  * a clock that the engine's test sources give an engine (`ManualPace`).
  */
final class ClickHouseRootPortsSuite extends munit.FunSuite:
  import StoreRefusal.Reason
  private val empty = RootOwnershipState(None,None,true,None)
  private val other = PhysicalRootBinding(0x1234L,0x5678L)
  private val volume = RootVolumeWitness(RootVolume("storage.example.test","computedisk-original"),"pod","claim","volume",Path.of("/data"))
  private val required = DomainError("migration-required")
  private val conflict = StorageFailure(StorageFailureClass.ConflictWithWriter,None)
  /** The engine's refusal of a unit on a database that has no `control`: the server's code for a table it does not
    * know. */
  private val unavailable = ClickHouseFailure(ClickHouseFailure.Kind.Unavailable,Some(60))
  private def plan(database: RootMigrationDatabase,legacy: PhysicalRootBinding,evidence: String,pod: String = "pod"): RootMigrationPlan =
    RootMigrationPlan(database,Path.of("/payload"),None,legacy,legacy,volume.copy(podUid=pod),None,None,Vector.tabulate(RootMarker.Bytes)(_.toByte),evidence)
  private def hex(bytes: Array[Byte]): String = java.util.HexFormat.of().formatHex(bytes)
  private def same(stored: Option[Array[Byte]],binding: RootBinding): Boolean = stored.exists(java.util.Arrays.equals(_,binding.bytes))

  /** A deployment whose store nothing has touched: its claimed root directories and its store. */
  private val deployment: Resource[IO,(RootDirectories,ClickHouseDeployment)] =
    ClickHouseLeg.owned.flatMap((deployment,store) => RootDirectories.resource(deployment.config,true).tupleRight(store))
  private def deployed(body: (RootDirectories,ClickHouseDeployment) => IO[Unit]): Unit = deployment.use(body.tupled).unsafeRunSync()
  private def binding(store: ClickHouseDeployment,files: RootDirectories): Resource[IO,ClickHouseRootBinding] =
    ClickHouseLeg.engine(store.database).map(new ClickHouseRootBinding(_,files.lease))
  private def migration(store: ClickHouseDeployment): Resource[IO,ClickHouseRootMigration] =
    ClickHouseLeg.engine(store.database).map(new ClickHouseRootMigration(_,store.database.endpoint))
  private def ports(store: ClickHouseDeployment,files: RootDirectories): Resource[IO,(ClickHouseRootBinding,ClickHouseRootMigration)] =
    (binding(store,files),migration(store)).tupled
  /** A proxy before the store's server, and an engine whose every statement passes it. The engine makes no table. */
  private def proxied(store: ClickHouseDeployment): Resource[IO,(FaultProxy,ClickHouseEngine)] = for
    proxy <- Resource.fromAutoCloseable(IO(new FaultProxy(store.database.server.uri)))
    config = ClickHouseLeg.config(store.database)
    engine <- ClickHouseEngine.resource(config.copy(endpoint = config.endpoint.copy(uri = proxy.uri)))
  yield (proxy,engine)
  /** The store laid out and bound to its root's own binding by a start that has ended. */
  private def bound(store: ClickHouseDeployment,files: RootDirectories): IO[PhysicalRootBinding] =
    val own = RootBinding.physical(files.payload)
    binding(store,files).use(root => root.migrate() *> root.initialize(_.adopt(own))).as(own)

  /** What a call fails with. */
  private def failed[A](call: IO[A]): IO[Throwable] = call.attempt.map(_.fold(identity,_ => fail("the call succeeded")))
  /** The units that committed: one header each in the log. */
  private def units(store: ClickHouseDeployment): Long =
    store.database.rows("SELECT count() AS units FROM control WHERE kind = 'commit' AND void = 0").head.whole("units")
  /** Every version of a row that the log holds, oldest first: its body, or none for a version that deletes it. */
  private def versions(store: ClickHouseDeployment,kind: String,key: String): Vector[Option[String]] =
    store.database.rows(s"SELECT body, deleted FROM control WHERE kind = '$kind' AND key = '$key' ORDER BY seq").map(row => Option.when(row.whole("deleted") == 0)(row.text("body")))
  private def plant(store: ClickHouseDeployment,kind: String,key: String,body: String,columns: Columns = Columns.empty): IO[Unit] =
    store.own.write(_.put(Row(kind,key,body,columns)))
  /** The tables of the store's database, by name. */
  private def tables(store: ClickHouseDeployment): Vector[String] =
    store.database.rows("SELECT name FROM system.tables WHERE database = currentDatabase() ORDER BY name").map(_.text("name"))
  /** Removes `incarnation` from under the log. The server refuses that of itself (its code 630: a constraint of
    * `control` names the table) unless the statement says that a table another depends on may go: so a store is left
    * by a hand that insisted, or by a restore of `control` alone. */
  private def dropWriters(store: ClickHouseDeployment): Unit =
    store.database.direct.command(Statement("DROP TABLE incarnation SYNC",Nil,List("check_table_dependencies" -> "0"),Payload.Alone)) match
      case Answer.Done(_) => ()
      case other => fail(s"the table was not removed: $other")

  test("on a database without the engine's tables every unit of the two ports answers as its port says and none makes a table: the observation is empty, the views are migration-required, and the two units that may write fail as the store, by the engine") {
    deployed { (files,store) => ports(store,files).use { (root,commands) =>
      for
        observed <- root.observe()
        adopting <- failed(root.initialize(_ => fail("the work of a unit ran on a database without tables")))
        snapshot <- failed(commands.snapshot(identity))
        read <- failed(commands.read(identity))
        exclusive <- failed(commands.exclusive(_ => fail("the work of a unit ran on a database without tables")))
        untouched <- store.pristine
      yield
        assertEquals(observed,empty)
        assertEquals((adopting,exclusive),(unavailable,unavailable))
        assertEquals((snapshot,read),(required,required))
        assert(untouched,"a unit made a table")
    }}
  }

  // The first review's advisory `control-without-incarnation`, its first half: the engine makes `incarnation` before
  // `control`, so this is what a first start leaves that failed between the two. The table is the engine's own; one
  // that is not is the next case.
  test("on a database that holds the engine's table of writers alone, which a start leaves that failed between the two tables, every unit answers as on a database without tables and none makes the log: the observation is empty, the views are migration-required, and the two units that may write fail as the store, by the engine; migrate then makes the log and lays the store out") {
    deployed { (files,store) => ports(store,files).use { (root,commands) =>
      val own = RootBinding.physical(files.payload)
      for
        // Both tables as an engine makes them, and the log removed: `incarnation` is the engine's own.
        _ <- ClickHouseLeg.engine(store.database).use(_.createTables(Nil)) *> IO.blocking(store.database.command("DROP TABLE control SYNC"))
        observed <- root.observe()
        adopting <- failed(root.initialize(_ => fail("the work of a unit ran on a database without the log")))
        snapshot <- failed(commands.snapshot(identity))
        read <- failed(commands.read(identity))
        exclusive <- failed(commands.exclusive(_ => fail("the work of a unit ran on a database without the log")))
        untouched <- IO.blocking(tables(store))
        _ <- root.migrate()
        made <- IO.blocking((tables(store),versions(store,"manure.layout","version"),units(store)))
        _ <- root.initialize(_.adopt(own))
        bound <- (root.observe(),commands.snapshot(_.binding)).tupled
      yield
        assertEquals(observed,empty)
        assertEquals((adopting,exclusive),(unavailable,unavailable))
        assertEquals((snapshot,read),(required,required))
        assertEquals(untouched,Vector("incarnation"),"a unit made a table")
        assertEquals(made,(Vector("control","incarnation"),Vector(Option("1")),1L))
        assertEquals(bound,(empty.copy(binding=Some(own)),own: RootBinding))
    }}
  }

  // The second review's finding `refused-migrate-changes-observation-on-foreign-incarnation`: a table named
  // `incarnation` that is not the engine's, alone, was observed as a database without the log; `migrate` then made
  // `control` beside it before the engine refused the table, and the same observation failed store-layout.
  test("a database whose only table of the engine's names is an `incarnation` that is not the engine's is refused as the engine refuses a table of another layout, store-layout: by the observation, migrate, the unit of the binding and every unit of the root commands, the same before a refused migrate and after it, and no table is made; whether the table keeps its registrations over a restart or is no join at all") {
    List("ENGINE = Join(ANY, LEFT, session) SETTINGS persistent = 1","ENGINE = Memory").foreach { engine => deployed { (files,store) => ports(store,files).use { (root,commands) =>
      val foreign = ClickHouseFailure(ClickHouseFailure.Kind.Layout)
      def all: IO[List[Throwable]] = List(root.observe(),store.observe,root.initialize(_ => fail("the work of a unit ran on a database of another layout")),
        commands.snapshot(identity),commands.read(identity),commands.exclusive(_ => fail("the work of a unit ran on a database of another layout"))).traverse(failed)
      for
        // The engine's table of writers by its name and its columns, and not by what keeps it.
        _ <- IO.blocking(store.database.command(s"CREATE TABLE incarnation(session String, ok UInt8) $engine"))
        before <- IO.blocking(tables(store))
        first <- all
        migrating <- failed(root.migrate())
        second <- all
        after <- IO.blocking(tables(store))
      yield
        assertEquals((first,migrating,second),(List.fill(6)(foreign),foreign,List.fill(6)(foreign)),engine)
        assertEquals((before,after),(Vector("incarnation"),before),s"a table was made beside the one that is not the engine's: $engine")
        assertEquals((foreign.getMessage,foreign.exception),("store-layout",None))
    }}}
  }

  // The first review's finding `refused-partial-migration-changes-observation`, with the other half of the advisory
  // `control-without-incarnation`: every `laidOut` that was no stood for a database without tables, so a log without
  // `incarnation` was observed empty, and a `migrate` that was then refused had completed the tables on its way, after
  // which the same observation found the binding.
  test("a database that holds the engine's log and not its table of writers is a store that is partly there: the observation, migrate, the unit of the binding and every unit of the root commands each fail as the store itself, store-partly-there, the same before a refused migrate and after it, and nothing is made or written; whether the log holds a store of this layout with its binding, or a binding under the row of another layout") {
    List(false,true).foreach { foreign => deployed { (files,store) => ports(store,files).use { (root,commands) =>
      val partly = StoreRefusal(Reason.PartlyThere)
      val own = RootBinding.physical(files.payload)
      def rows: Long = store.database.rows("SELECT count() AS rows FROM control").head.whole("rows")
      def all: IO[List[Throwable]] = List(root.observe(),store.observe,root.initialize(_ => fail("the work of a unit ran on a store that is partly there")),
        commands.snapshot(identity),commands.read(identity),commands.exclusive(_ => fail("the work of a unit ran on a store that is partly there"))).traverse(failed)
      for
        _ <- if foreign then store.own.createTables(Nil) *> plant(store,"manure.layout","version","2") *> plant(store,"manure.root","binding",hex(own.bytes))
          else bound(store,files).void
        whole <- store.observe
        _ <- IO.blocking(dropWriters(store))
        before <- IO.blocking((tables(store),rows))
        first <- all
        migrating <- failed(root.migrate())
        second <- all
        after <- IO.blocking((tables(store),rows))
      yield
        assertEquals(whole,empty.copy(binding=Some(own)),"the store that the log holds")
        assertEquals((first,migrating,second),(List.fill(6)(partly),partly,List.fill(6)(partly)),s"under the row of another layout: $foreign")
        assertEquals((before._1,after),(Vector("control"),before),"no table was made and no row written")
        assertEquals((partly.getMessage,partly.code),("store-partly-there","store-partly-there"))
    }}}
  }

  test("a migrate that fails by the store after it made the tables leaves a store that counts as not laid out: an observation finds nothing, the views are migration-required, the unit of the binding and an exclusive unit are refused store-not-laid-out with nothing written, and the next migrate lays the store out") {
    deployed { (files,store) => (proxied(store),migration(store)).tupled.use { case ((proxy,engine),commands) =>
      val root = new ClickHouseRootBinding(engine,files.lease)
      val unlaid = StoreRefusal(Reason.NotLaidOut)
      for
        // The opening read of migrate's unit does not reach the server: the tables are made, the unit is not.
        _ <- IO(proxy.arm(FaultProxy.headRead,Fault.DropRequest))
        migrating <- failed(root.migrate())
        made <- store.pristine.map(!_)
        observed <- root.observe()
        adopting <- failed(root.initialize(_ => fail("the work of a unit ran on a store that is not laid out")))
        views <- List(commands.snapshot(identity),commands.read(identity)).traverse(failed)
        exclusive <- failed(commands.exclusive(_ => fail("the work of a unit ran on a store that is not laid out")))
        written <- IO.blocking(units(store))
        _ <- root.migrate() *> root.initialize(_ => ())
        laid <- IO.blocking((versions(store,"manure.layout","version"),units(store)))
      yield
        assertEquals((Engines.storeCode(migrating),proxy.unused,made),(Some("store-unavailable"),0,true))
        assertEquals((observed,views),(empty,List(required,required)))
        assertEquals((adopting,exclusive,written),(unlaid,unlaid,0L))
        assertEquals((unlaid.getMessage,unlaid.code),("store-not-laid-out","store-not-laid-out"))
        assertEquals(laid,(Vector(Option("1")),2L),"the layout's unit and the unit of the binding")
    }}
  }

  test("a store of another layout is refused by the store's own failure and stays as it was: by migrate, by the unit of the binding and by every unit of the root commands, whether its row holds another number or the word of a store that a migration is filling; an observation, which reads no layout, answers") {
    List("2","1/importing","01").foreach { body => deployed { (files,store) => ports(store,files).use { (root,commands) =>
      for
        _ <- store.own.createTables(Nil) *> plant(store,"manure.layout","version",body)
        before <- IO.blocking(units(store))
        migrating <- failed(root.migrate())
        adopting <- failed(root.initialize(_ => fail("the work of a unit ran on a store of another layout")))
        views <- List(commands.snapshot(identity),commands.read(identity),commands.exclusive(_.view)).traverse(failed)
        observed <- root.observe()
        after <- IO.blocking((units(store),versions(store,"manure.layout","version"),versions(store,"manure.store","identity")))
      yield
        val unknown = StoreRefusal(Reason.OtherLayout)
        assertEquals((migrating,adopting,views),(unknown,unknown,List.fill(3)(unknown)),body)
        assertEquals((observed,after),(empty,(before,Vector(Option(body)),Vector.empty)),body)
        assertEquals(unknown.getMessage,"store-layout-unknown")
    }}}
  }

  test("the layout and the store's number are written once: a second migrate writes nothing and takes no slot, every unit of the root commands finds the same view, whose store is the endpoint's address, account and database with that number, and a store laid out apart from it has another number") {
    (deployment,deployment).tupled.use { case ((files,store),(elsewhereFiles,elsewhere)) => ports(store,files).use { (root,commands) =>
      for
        own <- bound(store,files)
        first <- commands.snapshot(identity)
        _ <- root.migrate()
        second <- commands.read(identity)
        third <- commands.exclusive(_.view)
        log <- IO.blocking((versions(store,"manure.layout","version"),versions(store,"manure.store","identity"),units(store)))
        _ <- bound(elsewhere,elsewhereFiles)
        foreign <- migration(elsewhere).use(_.snapshot(identity))
      yield
        val endpoint = store.database.endpoint
        assert(first.database.oid > 0,first.database.oid)
        assertEquals(first,RootMigrationView(RootMigrationDatabase(endpoint.uri.toString,endpoint.user,endpoint.database,first.database.oid),own,None,None))
        assertEquals((second,third),(first,first))
        assertEquals(log,(Vector(Option("1")),Vector(Option(first.database.oid.toString)),2L),"the layout's unit and the unit of the binding, and none for the second migrate or the exclusive unit that wrote nothing")
        assert(foreign.database.oid > 0 && foreign.database.oid != first.database.oid && foreign.database.name != first.database.name,foreign.database)
    }}.unsafeRunSync()
  }

  test("two engines lay a store out at once: one writes the layout and the number; the other, whose unit read the same head, fails conflict-with-writer and wrote nothing, and made again it finds the work done") {
    deployed { (files,store) => (proxied(store),binding(store,files)).tupled.use { case ((proxy,engine),direct) =>
      val held = new ClickHouseRootBinding(engine,files.lease)
      val (parked,gate) = (new CountDownLatch(1),new CountDownLatch(1))
      for
        // The block of the first call's unit waits on its way until the second call has ended.
        _ <- IO(proxy.arm(FaultProxy.commit,Fault.Pause(parked,gate)))
        losing <- held.migrate().attempt.start
        _ <- IO.blocking(Engines.await(parked))
        _ <- direct.migrate()
        number <- IO.blocking(versions(store,"manure.store","identity"))
        _ <- IO(gate.countDown())
        lost <- losing.joinWithNever
        _ <- held.migrate()
        after <- IO.blocking((versions(store,"manure.layout","version"),versions(store,"manure.store","identity"),units(store)))
      yield
        assertEquals((lost,number.size),(Left(conflict),1))
        assertEquals(after,(Vector(Option("1")),number,1L))
    }}
  }

  test("two units of work adopt at once: one stores its binding; the other, which read no binding at the same head, fails conflict-with-writer and stores nothing, and started again it sees the stored one") {
    deployed { (files,store) =>
      val own = RootBinding.physical(files.payload)
      val (read,committed) = (new CountDownLatch(1),new CountDownLatch(1))
      val seen = new AtomicReference(Option.empty[Vector[Byte]])
      // Two bodies inside the lease at once: the shared kind, which the storage of the artifacts is wired with.
      val lease = Resource.make(IO.blocking(files.payload.lease(RootLeaseKind.Shared)))(RootDirectories.close)
      (lease,ClickHouseLeg.engine(store.database),ClickHouseLeg.engine(store.database)).tupled.use { (shared,one,two) =>
        val (first,second) = (new ClickHouseRootBinding(one,shared),new ClickHouseRootBinding(two,shared))
        for
          _ <- first.migrate()
          losing <- second.initialize { unit =>
            assertEquals(unit.stored.map(_.toVector),None)
            unit.adopt(other)
            read.countDown()
            Engines.await(committed)
          }.attempt.start
          _ <- IO.blocking(Engines.await(read))
          _ <- first.initialize(_.adopt(own))
          _ <- IO(committed.countDown())
          lost <- losing.joinWithNever
          _ <- second.initialize { unit => unit.adopt(other); seen.set(unit.stored.map(_.toVector)) }
          after <- store.observe
          stored <- IO.blocking(versions(store,"manure.root","binding"))
        yield
          assertEquals(lost,Left(conflict))
          assertEquals((seen.get,after.binding),(Some(own.bytes.toVector),Some(own: RootBinding)))
          assertEquals(stored,Vector(Option(hex(own.bytes))),"one version of the binding: the unit that lost wrote none, and adopt replaces none")
      }
    }
  }

  test("two exclusive units begin at once: one keeps its receipt; the other, which found no receipt at the same head, fails conflict-with-writer and nothing of it exists, and made again it finds the receipt and is refused") {
    deployed { (files,store) => (migration(store),migration(store)).tupled.use { (first,second) =>
      val (read,committed) = (new CountDownLatch(1),new CountDownLatch(1))
      for
        own <- bound(store,files)
        view <- first.snapshot(identity)
        (one,two) = (plan(view.database,own,"the first plan"),plan(view.database,own,"the second plan"))
        losing <- second.exclusive { unit =>
          assertEquals(unit.view.migration,None)
          read.countDown()
          Engines.await(committed)
          unit.begin(two)
        }.attempt.start
        _ <- IO.blocking(Engines.await(read))
        _ <- first.exclusive(_.begin(one))
        _ <- IO(committed.countDown())
        lost <- losing.joinWithNever
        again <- failed(second.exclusive { unit =>
          assertEquals(unit.view.migration,Some(StoredRootMigration(one,StoredRootMigration.Pending)))
          unit.begin(two)
        })
        after <- store.observe
      yield
        assertEquals((lost,again),(Left(conflict),StoreRefusal(Reason.ReceiptExists)))
        assertEquals(after,empty.copy(binding=Some(own),migration=Some(StoredRootMigration(one,StoredRootMigration.Pending))))
    }}
  }

  // The first review's finding `exclusive-noop-race`: the engine answers a unit that wrote nothing without a look at
  // the head, so such a unit of `exclusive` ended on a view that another engine had changed under it.
  test("an exclusive unit that writes nothing ends with a fresh read of the binding and the receipt: it fails conflict-with-writer where another engine's unit began a receipt inside its work, and where one replaced the binding there; it ends as it read where only a start's mark was committed inside its work, and where nothing was") {
    deployed { (files,store) => (binding(store,files),migration(store),migration(store)).tupled.use { (root,first,second) =>
      /** A unit of `second` that writes nothing; `inside` is committed through another engine while its work holds
        * the view it read. */
      def around(inside: IO[Unit]): IO[Either[Throwable,RootMigrationView]] =
        val (read,committed) = (new CountDownLatch(1),new CountDownLatch(1))
        for
          held <- second.exclusive { unit =>
            read.countDown()
            Engines.await(committed)
            unit.view
          }.attempt.start
          _ <- IO.blocking(Engines.await(read))
          _ <- inside
          _ <- IO(committed.countDown())
          ended <- held.joinWithNever
        yield ended
      for
        own <- bound(store,files)
        view <- first.snapshot(identity)
        one = plan(view.database,own,"the first plan")
        alone <- around(IO.unit)
        // A start of the service beside the command: its unit takes a slot for its mark and changes neither row.
        marked <- around(root.initialize(unit => assert(same(unit.stored,own))))
        before <- IO.blocking(units(store))
        begun <- around(first.exclusive(_.begin(one)))
        rebound <- around(store.rebind(other.bytes))
        after <- IO.blocking(units(store))
        last <- second.exclusive(_.view)
      yield
        assertEquals((alone,marked),(Right(view),Right(view)))
        assertEquals(begun,Left(conflict),"the unit read no receipt, and one was begun before its end")
        assertEquals(rebound,Left(conflict),"the unit read one binding, and another was stored before its end")
        assertEquals(after,before + 2,"the two units of the other engines, and none of the units that failed")
        assertEquals(last,view.copy(binding=other,migration=Some(StoredRootMigration(one,StoredRootMigration.Pending))))
    }}
  }

  /** A block that an earlier engine sent and that the server has not taken yet: the receipt of `first`, begun through
    * `proxy`. The first sending is inside the server without its last bytes (`held`), and its repeat waits in the
    * proxy until `gate` opens. The fiber is the earlier engine's call. */
  private def onItsWay(proxy: FaultProxy,earlier: ClickHouseRootMigration,first: RootMigrationPlan,held: Held,gate: CountDownLatch) =
    val parked = new CountDownLatch(1)
    for
      _ <- IO { proxy.arm(FaultProxy.commit,Fault.Hold(held)); proxy.arm(FaultProxy.commit,Fault.Pause(parked,gate)) }
      pending <- earlier.exclusive(_.begin(first)).attempt.start
      _ <- IO.blocking { Engines.await(held.arrived); Engines.await(parked) }
    yield pending

  test("a block that an earlier engine left on its way does not land once a start's unit of the binding has committed, also where the binding is stored and the start adopts nothing: the mark of the start holds the slot the block was sent for") {
    deployed { (files,store) => (proxied(store),binding(store,files),migration(store)).tupled.use { case ((proxy,engine),root,commands) =>
      val (held,gate) = (new Held,new CountDownLatch(1))
      for
        own <- bound(store,files)
        first <- commands.snapshot(view => plan(view.database,own,"a plan of the earlier engine"))
        pending <- onItsWay(proxy,new ClickHouseRootMigration(engine,store.database.endpoint),first,held,gate)
        before <- IO.blocking((units(store),versions(store,"manure.store","start").size))
        // The next start: the binding is stored, and its work adopts nothing.
        _ <- root.initialize(unit => assert(same(unit.stored,own)))
        after <- IO.blocking((units(store),versions(store,"manure.store","start").size))
        answer <- IO.blocking(held.release())
        observed <- store.observe
        landed <- IO.blocking(units(store))
        _ <- IO(gate.countDown())
        told <- pending.joinWithNever
        last <- store.observe
      yield
        assertEquals(after,(before._1 + 1,before._2 + 1),"the start's unit took a slot for its mark alone")
        // The server judges the earlier block when it is whole, by its check of the head, which the mark's unit has moved.
        assertEquals(answer.takeWhile(_ != '\r'),"HTTP/1.1 500 Internal Server Error","the server judged the earlier block when it was whole")
        assert(answer.contains("follows_head"),"the server refused the earlier block by its check of the head: " + answer.take(600))
        assertEquals((observed,landed),(empty.copy(binding=Some(own)),after._1),"the earlier engine's receipt is in the store")
        assertEquals((told,last,proxy.unused),(Left(conflict),observed,0))
    }}
  }

  test("a block that an earlier engine left on its way and that lands between the opening read and the commit of a start's unit of the binding fails that unit conflict-with-writer; the next start reads what landed") {
    deployed { (files,store) => (proxied(store),binding(store,files),migration(store)).tupled.use { case ((proxy,engine),root,commands) =>
      val (held,gate) = (new Held,new CountDownLatch(1))
      val answer = new AtomicReference("")
      for
        own <- bound(store,files)
        first <- commands.snapshot(view => plan(view.database,own,"a plan of the earlier engine"))
        pending <- onItsWay(proxy,new ClickHouseRootMigration(engine,store.database.endpoint),first,held,gate)
        // The start's unit has read its head and the binding; the earlier block is completed before the unit ends.
        refused <- failed(root.initialize { unit => assert(same(unit.stored,own)); answer.set(held.release()) })
        marks <- IO.blocking(versions(store,"manure.store","start").size)
        _ <- root.initialize(unit => assert(same(unit.stored,own)))
        observed <- store.observe
        _ <- IO(gate.countDown())
        told <- pending.joinWithNever
      yield
        assertEquals(answer.get.takeWhile(_ != '\r'),"HTTP/1.1 200 OK")
        assertEquals((refused,marks),(conflict,1),"the unit that lost its slot left no mark")
        assertEquals(observed,empty.copy(binding=Some(own),migration=Some(StoredRootMigration(first,StoredRootMigration.Pending))))
        assertEquals((told,proxy.unused),(Right(()),0),"the earlier engine's unit is committed: its repeat finds its own header in the slot")
    }}
  }

  test("every unit of the binding writes the mark of its start with the stamp of its opening read, on a store without a binding and on one with it; a unit whose work fails writes none") {
    deployed { (files,store) => binding(store,files).use { root =>
      val own = RootBinding.physical(files.payload)
      for
        _ <- root.migrate()
        _ <- root.initialize(_ => ())
        _ <- root.initialize(_.adopt(own))
        _ <- root.initialize(unit => assert(same(unit.stored,own)))
        thrown <- failed(root.initialize(_ => throw DomainError("owned-fault")))
        marks <- IO.blocking(store.database.rows("SELECT body, toUnixTimestamp64Milli(issued_at) AS opened FROM control WHERE kind = 'manure.store' AND key = 'start' ORDER BY seq")
          .map(row => row.text("body") -> row.whole("opened").toString))
        log <- IO.blocking(units(store))
      yield
        assertEquals(thrown,DomainError("owned-fault"))
        assertEquals((marks.size,log),(3,4L),"the layout's unit, and a unit with a mark for each of the three starts")
        marks.foreach((body,opened) => assertEquals(body,opened))
    }}
  }

  // The timing rule (AGENTS.md): the production default in a test of its own. The case after this one runs on it.
  test("production's bound of a unit is 60 s, and the engines of this suite have it: the leg's, and the one whose clock a case moves") {
    deployed { (_,store) => IO {
      assertEquals(EngineConfig.production(store.database.endpoint).units.duration,60.seconds)
      assertEquals((ClickHouseLeg.config(store.database).units.duration,Engines.Units.duration),(60.seconds,60.seconds))
    }}
  }

  // The first review's finding `elapsed-time-test`: this case had a bound of two seconds and slept it out. It runs on a
  // clock that the case moves, the engine's own for its suites (`ManualPace`): the engine is production's but for that
  // clock, its bound of a unit production's, and no real time decides either half.
  test("the bound of a unit covers the work of the unit of the binding: a work that returns within it commits, and one that outlasts it fails the unit unit-too-long, with neither the binding it adopted nor a mark written") {
    deployed { (files,store) =>
      val own = RootBinding.physical(files.payload)
      val pace = new ManualPace
      val bound = Engines.Units.duration
      (binding(store,files),Engines.over(store.database,Engines.Units,store.database.wire(),pace)).tupled.use { (laying,engine) =>
        val root = new ClickHouseRootBinding(engine,files.lease)
        for
          _ <- laying.migrate()
          // Within the bound: half of it passes inside the work.
          _ <- root.initialize(_ => pace.advance(bound / 2))
          before <- IO.blocking((units(store),versions(store,"manure.store","start").size))
          // The whole bound passes inside the work, after it adopted.
          late <- failed(root.initialize { unit =>
            unit.adopt(own)
            pace.advance(bound)
          })
          after <- IO.blocking((units(store),versions(store,"manure.store","start").size))
          observed <- store.observe
        yield
          assertEquals(late,StorageFailure(StorageFailureClass.UnitTooLong,None))
          assertEquals((before,after,observed),((2L,1),before,empty))
      }
    }
  }

  // The first review's finding `admission-failure-type` is not built as it asked (the second ruling on it): a refusal
  // of the engine's admission is the shared runtime's failure with its code, the type and the codes by which Manure's
  // callers know such a refusal on PostgreSQL too, and the root ports hand it on untranslated. This case holds that.
  // The queue is filled without a wait: one unit stands inside its work, and a second has arrived behind it.
  test("a refusal of the engine's admission passes through the root ports as it is, the runtime's failure with its code: admission-full from the unit of the binding, from migrate and from an exclusive unit while the writers' queue is full, and from an observation and the views while the readers admit no more; no work runs, nothing is written, and the ports answer again once the units have ended") {
    deployed { (files,store) =>
      val config = ClickHouseLeg.config(store.database)
      // One writing unit may wait behind the one that runs, and one reading unit runs with none waiting.
      val narrow = config.copy(writers = config.writers.copy(maxQueued = 1),readers = config.readers.copy(maxActive = 1,maxQueued = 0))
      ClickHouseEngine.resource(narrow).use { engine =>
        val (root,commands) = (new ClickHouseRootBinding(engine,files.lease),new ClickHouseRootMigration(engine,store.database.endpoint))
        val full = ponygirls.runtime.RuntimeFailure("admission-full")
        val (writing,reading,release) = (new CountDownLatch(1),new CountDownLatch(1),new CountDownLatch(1))
        for
          own <- bound(store,files)
          before <- IO.blocking(units(store))
          running <- engine.write { _ => writing.countDown(); Engines.await(release) }.start
          _ <- IO.blocking(Engines.await(writing))
          waiting <- Engines.arriving(engine)(_ => ())
          writers <- List(root.initialize(_ => fail("the work of a unit ran that the queue had refused")),root.migrate(),
            commands.exclusive(_ => fail("the work of a unit ran that the queue had refused"))).traverse(failed)
          held <- engine.read { _ => reading.countDown(); Engines.await(release) }.start
          _ <- IO.blocking(Engines.await(reading))
          readers <- List(root.observe(),commands.snapshot(identity),commands.read(identity)).traverse(failed)
          _ <- IO(release.countDown())
          _ <- running.joinWithNever *> waiting *> held.joinWithNever
          after <- IO.blocking(units(store))
          observed <- root.observe()
          view <- commands.exclusive(_.view.binding)
        yield
          assertEquals((writers,readers),(List.fill(3)(full),List.fill(3)(full)))
          assertEquals((full.getMessage,after),("admission-full",before),"the code is the whole message, and no refused call wrote")
          assertEquals((observed,view),(empty.copy(binding=Some(own)),own: RootBinding))
      }
    }
  }

  test("the root is validated when the work of the unit of the binding begins and once more when it has returned, and so is an observation's: on a root that was replaced under its path an observation fails, with the engine's tables and without them, and the work does not run; a root that is replaced while the work runs writes nothing, neither the binding the work adopted nor a mark") {
    ClickHouseLeg.owned.use { (deployment,store) => RootDirectories.resource(deployment.config,true).use { files => binding(store,files).use { root =>
      val own = RootBinding.physical(files.payload)
      val path = deployment.config.dataDir
      val aside = path.resolveSibling("payloads-moved")
      val ran = new java.util.concurrent.atomic.AtomicBoolean(false)
      def replace(): Unit = { Files.move(path,aside); Files.createDirectory(path) }
      /** The root is put back before anything else uses it. */
      val restore = IO.blocking { Files.delete(path); Files.move(aside,path) }
      for
        _ <- IO.blocking(replace())
        unlaid <- failed(root.observe())
        _ <- restore *> root.migrate() *> IO.blocking(replace())
        observing <- failed(root.observe())
        entering <- failed(root.initialize(_ => ran.set(true)))
        _ <- restore
        returning <- failed(root.initialize { unit => unit.adopt(own); replace() })
        _ <- restore
        log <- IO.blocking((units(store),versions(store,"manure.store","start").size))
        observed <- root.observe()
      yield
        List(unlaid,observing,entering,returning).foreach(failure => assert(failure.isInstanceOf[RootReplaced],failure))
        assert(!ran.get,"the work of a unit ran on a root that was replaced")
        assertEquals((log,observed),((1L,0),empty),"the layout's unit alone")
    }}}.unsafeRunSync()
  }

  test("the store's own refusals of a receipt, each with nothing written: a finish in a store that never had a receipt, a plan larger than a receipt may be, a second begin; and an exclusive unit that changes nothing takes no slot") {
    deployed { (files,store) => migration(store).use { commands =>
      for
        own <- bound(store,files)
        view <- commands.snapshot(identity)
        first = plan(view.database,own,"first plan")
        large = plan(view.database,own,"large plan","p"*RootMigrationPlan.MaximumBytes)
        absent <- failed(commands.exclusive(_.finish(first)))
        tooLarge <- failed(commands.exclusive(_.begin(large)))
        before <- IO.blocking(units(store))
        _ <- commands.exclusive(_.begin(first))
        again <- failed(commands.exclusive(_.begin(plan(view.database,own,"second plan"))))
        // PostgreSQL judges the length of a plan before its key.
        both <- failed(commands.exclusive(_.begin(large)))
        seen <- commands.exclusive(_.view.migration)
        after <- IO.blocking((units(store),versions(store,"manure.root","receipt").size))
      yield
        assert(large.bytes.length > RootMigrationPlan.MaximumBytes)
        assertEquals((absent,tooLarge,again,both),(StoreRefusal(Reason.ReceiptAbsent),StoreRefusal(Reason.ReceiptTooLarge),StoreRefusal(Reason.ReceiptExists),StoreRefusal(Reason.ReceiptTooLarge)))
        assertEquals(List(absent,tooLarge,again).map(_.getMessage),List("receipt-absent","receipt-too-large","receipt-exists"))
        assertEquals((seen,after),(Some(StoredRootMigration(first,StoredRootMigration.Pending)),(before + 1,1)))
    }}
  }

  test("the fixture's arrangements: a binding that was removed leaves a store that the next unit of the binding adopts into, the record of an offline import is observed and is part of every view, and an observation says that the store holds an artifact once a row of that kind is there") {
    deployed { (files,store) => ports(store,files).use { (root,commands) =>
      val record = ImportedDestination("0123456789abcdef0123456789abcdef","/var/lib/manure-control","f"*64,true)
      for
        own <- bound(store,files)
        _ <- store.unbind
        unbound <- store.observe
        view <- failed(commands.snapshot(identity))
        _ <- root.initialize { unit => assertEquals(unit.stored.map(_.toVector),None); unit.adopt(other) }
        adopted <- root.observe()
        _ <- store.imported(record)
        observed <- root.observe()
        found <- commands.snapshot(identity)
        _ <- store.rebind(own.bytes)
        rebound <- commands.exclusive(_.view)
        // What the storage of the artifacts will write: a row of their kind, whatever it holds.
        _ <- plant(store,"manure.artifact","0123456789abcdef0123456789abcdef","{}")
        holding <- root.observe()
      yield
        assertEquals((unbound,view),(empty,required))
        assertEquals((adopted,observed),(empty.copy(binding=Some(other)),RootOwnershipState(Some(record),Some(other),true,None)))
        assertEquals((found.binding,found.destination,rebound),(other: RootBinding,Some(record),found.copy(binding=own)))
        assertEquals(holding,RootOwnershipState(Some(record),Some(own),false,None))
    }}
  }

  test("a binding's row that holds no binding is refused root-binding-invalid by the observation and by every view, whether its body is no hexadecimal text or bytes that are no binding; the unit of the binding gives the bytes that are stored and replaces none") {
    deployed { (files,store) => ports(store,files).use { (root,commands) =>
      val invalid = DomainError("root-binding-invalid")
      val stored = new AtomicReference(Option.empty[Vector[Byte]])
      for
        own <- bound(store,files)
        _ <- plant(store,"manure.root","binding","zz")
        text <- List(root.observe(),store.observe,commands.snapshot(identity),commands.read(identity),commands.exclusive(_.view),
          root.initialize(_ => fail("the work of a unit ran over a binding that cannot be read"))).traverse(failed)
        _ <- plant(store,"manure.root","binding","0102AB")
        upper <- failed(root.observe())
        _ <- plant(store,"manure.root","binding","010203")
        bytes <- List(root.observe(),commands.snapshot(identity),commands.exclusive(_.view)).traverse(failed)
        _ <- root.initialize { unit => unit.adopt(own); stored.set(unit.stored.map(_.toVector)) }
        kept <- IO.blocking(versions(store,"manure.root","binding").last)
      yield
        assertEquals((text,upper,bytes),(List.fill(6)(invalid),invalid,List.fill(3)(invalid)))
        assertEquals((stored.get,kept),(Some(Vector[Byte](1,2,3)),Option("010203")))
    }}
  }

  test("a receipt's row that is not what this storage writes, and a destination's row that is no record, are refused as the ports name them by the observation and by every view: migration-receipt-invalid, migration-required") {
    deployed { (files,store) => ports(store,files).use { (root,commands) =>
      def all: IO[List[Throwable]] = List(root.observe(),store.observe,commands.snapshot(identity),commands.read(identity),commands.exclusive(_.view)).traverse(failed)
      for
        own <- bound(store,files)
        first <- commands.snapshot(view => plan(view.database,own,"first plan"))
        _ <- commands.exclusive(_.begin(first))
        // The receipt as it is stored, with the status of no receipt.
        _ <- plant(store,"manure.root","receipt",ManureRows.receipt(first,StoredRootMigration.Pending).body,Columns.empty.copy(s1 = "done",s2 = first.sha256))
        receipt <- all
        // A finish does not reach its comparison: the unit's view is refused first.
        finishing <- failed(commands.exclusive(_.finish(first)))
        _ <- store.own.write(_.put(ManureRows.receipt(first,StoredRootMigration.Pending)))
        restored <- store.observe
        _ <- plant(store,"manure.root","destination","""{"id":"0123456789abcdef0123456789abcdef","root":"/control","source":"","writesStarted":"yes"}""")
        destination <- all
      yield
        val invalid = DomainError("migration-receipt-invalid")
        assertEquals((receipt,finishing),(List.fill(5)(invalid),invalid))
        assertEquals(restored,empty.copy(binding=Some(own),migration=Some(StoredRootMigration(first,StoredRootMigration.Pending))))
        assertEquals(destination,List.fill(5)(required))
    }}
  }

  // The first review's finding `foreign-typed-columns`: only the body of a row was judged, so a row with something in
  // a typed column that its kind does not use passed for this storage's own.
  test("a row with the body this storage writes and a field in a typed column that its kind does not use is refused as the row is whose body is another's: the layout's row by migrate, which then writes no number, by the unit of the binding and by every unit of the root commands; the number's by migrate and by those units; the binding's and the receipt's by an observation as well") {
    (deployment,deployment).tupled.use { case ((files,store),(elsewhereFiles,elsewhere)) => ports(store,files).use { (root,commands) =>
      val unknown = StoreRefusal(Reason.OtherLayout)
      val unbinding = DomainError("root-binding-invalid")
      def units3: IO[List[Throwable]] = List(commands.snapshot(identity),commands.read(identity),commands.exclusive(_.view)).traverse(failed)
      def all: IO[List[Throwable]] = List(root.observe(),store.observe,commands.snapshot(identity),commands.read(identity),commands.exclusive(_.view)).traverse(failed)
      for
        // The review's example: the engine's tables, and a layout row of this build's number with a text in `s1`.
        _ <- elsewhere.own.createTables(Nil) *> plant(elsewhere,"manure.layout","version","1",Columns.empty.copy(s1 = "x"))
        laying <- binding(elsewhere,elsewhereFiles).use(fresh => failed(fresh.migrate()))
        unlaid <- IO.blocking((units(elsewhere),versions(elsewhere,"manure.store","identity")))
        own <- bound(store,files)
        first <- commands.snapshot(view => plan(view.database,own,"first plan"))
        _ <- commands.exclusive(_.begin(first))
        whole <- commands.snapshot(identity)
        written = ManureRows.receipt(first,StoredRootMigration.Pending)
        number = whole.database.oid.toString
        before <- IO.blocking(units(store))
        // The review's other example: the receipt as it is stored, and a number in a column that a receipt does not use.
        _ <- plant(store,"manure.root","receipt",written.body,written.columns.copy(n1 = 1L))
        receipt <- all
        _ <- plant(store,"manure.root","receipt",written.body,written.columns)
        _ <- plant(store,"manure.root","binding",hex(own.bytes),Columns.empty.copy(a1 = Vector("")))
        bindings <- all
        adopting <- failed(root.initialize(_ => fail("the work of a unit ran over a binding's row that is not this storage's")))
        _ <- plant(store,"manure.root","binding",hex(own.bytes))
        _ <- plant(store,"manure.store","identity",number,Columns.empty.copy(t1 = 1L))
        migrating <- failed(root.migrate())
        numbers <- units3
        _ <- plant(store,"manure.store","identity",number)
        restored <- commands.snapshot(identity)
        _ <- plant(store,"manure.layout","version","1",Columns.empty.copy(s2 = "x"))
        layouts <- List(root.migrate(),root.initialize(_ => fail("the work of a unit ran over a layout's row that is not this storage's"))).traverse(failed)
        views <- units3
        observed <- root.observe()
        after <- IO.blocking((units(store),versions(store,"manure.store","identity")))
      yield
        assertEquals((laying,unlaid),(unknown,(1L,Vector.empty)),"the row the case planted, and no number")
        assertEquals(receipt,List.fill(5)(DomainError("migration-receipt-invalid")))
        assertEquals((bindings,adopting),(List.fill(5)(unbinding),unbinding))
        assertEquals(migrating :: numbers,List.fill(4)(StoreRefusal(Reason.IdentityInvalid)))
        assertEquals(restored,whole,"each row as this storage writes it is read again")
        assertEquals(layouts ++ views,List.fill(5)(unknown))
        assertEquals(observed,empty.copy(binding=Some(own),migration=Some(StoredRootMigration(first,StoredRootMigration.Pending))),"an observation reads no layout")
        assertEquals(after,(before + 7,Vector.fill(3)(Option(number))),"the seven rows the case planted, and nothing of a refused call")
    }}.unsafeRunSync()
  }

  // The first review's finding `identity-reissued`: this case asserted that `migrate` drew another number for a store
  // that was laid out and had lost its own, by which a plan made for that very store went stale.
  test("a store that is laid out and has no number for itself, or a row that holds none, fails every view as the store itself, and migrate refuses it and writes nothing: a store that lost its number is given no other") {
    deployed { (files,store) => ports(store,files).use { (root,commands) =>
      val invalid = StoreRefusal(Reason.IdentityInvalid)
      def views: IO[List[Throwable]] = List(commands.snapshot(identity),commands.read(identity),commands.exclusive(_.view)).traverse(failed)
      for
        own <- bound(store,files)
        first <- commands.snapshot(_.database.oid)
        _ <- plant(store,"manure.store","identity","0")
        held <- views
        migrating <- failed(root.migrate())
        observed <- root.observe()
        _ <- store.own.write(_.delete("manure.store","identity"))
        absent <- views
        before <- IO.blocking(units(store))
        again <- failed(root.migrate())
        still <- views
        after <- root.observe()
        log <- IO.blocking((versions(store,"manure.store","identity"),versions(store,"manure.layout","version"),units(store)))
      yield
        assertEquals((held,migrating,absent),(List.fill(3)(invalid),invalid,List.fill(3)(invalid)))
        assertEquals((again,still),(invalid,List.fill(3)(invalid)),"the layout's row is there and the number's is not")
        assertEquals((observed,after,invalid.getMessage),(empty.copy(binding=Some(own)),observed,"store-identity-invalid"))
        assertEquals(log,(Vector(Option(first.toString),Option("0"),None),Vector(Option("1")),before),"no number was issued, and the refused migrate wrote nothing")
    }}
  }

  // What follows needs no server: the rows as text.

  test("the rows of the store are what the design's 3.2 names: the kinds, the keys, and the bodies of the layout, the store's number, the mark of a start and the binding") {
    assertEquals(ManureKinds.All,Vector("manure.layout","manure.store","manure.root","manure.artifact","manure.manifest","manure.listed","manure.password","manure.receipt",
      "manure.onetime","manure.content","manure.onetime-of","manure.content-of","manure.onetime-by","manure.content-by","manure.search-version",
      "manure.editing","manure.value","manure.edit"))
    assertEquals(ManureRows.layout,Row("manure.layout","version","1",Columns.empty))
    assertEquals(ManureRows.identity(Long.MaxValue),Row("manure.store","identity","9223372036854775807",Columns.empty))
    assertEquals(ManureRows.start(1764856789123L),Row("manure.store","start","1764856789123",Columns.empty))
    assertEquals(ManureRows.binding(other.bytes),Row("manure.root","binding","00000000000012340000000000005678",Columns.empty))
    intercept[IllegalArgumentException](ManureRows.identity(0L))
  }

  test("the store's number and the layout are read strictly: a number is the decimal digits of a positive number of 63 bits and nothing else, and a layout is this build's only by its own digits") {
    def number(body: String): Either[Throwable,Long] = scala.util.Try(ManureRows.identity(Row("manure.store","identity",body,Columns.empty))).toEither
    assertEquals(List("1","42","9223372036854775807").map(number),List(Right(1L),Right(42L),Right(Long.MaxValue)))
    List("","0","-1","+1","01"," 1","1 ","1.0","9223372036854775808","99999999999999999999","0x10","one").foreach { body =>
      assertEquals(number(body),Left(StoreRefusal(Reason.IdentityInvalid)),body)
    }
    assertEquals(List("1","01","2","1/importing",""," 1").map(body => ManureRows.current(Row("manure.layout","version",body,Columns.empty))),List(true,false,false,false,false,false))
  }

  test("a destination's row is a record only as a JSON object of exactly its four members with their types; anything else is migration-required") {
    def record(body: String): Either[Throwable,ImportedDestination] = scala.util.Try(ManureRows.destination(Row("manure.root","destination",body,Columns.empty))).toEither
    assertEquals(record("""{"id":"a","root":"/r","source":"","writesStarted":false}"""),Right(ImportedDestination("a","/r","",false)))
    assertEquals(record("""{"writesStarted":true,"source":"s","root":"/r","id":"a"}"""),Right(ImportedDestination("a","/r","s",true)))
    List("","null","[]","{}","""{"id":"a","root":"/r","source":""}""","""{"id":"a","root":"/r","source":"","writesStarted":false,"more":1}""",
      """{"id":"a","root":"/r","source":null,"writesStarted":false}""","""{"id":"a","root":"/r","source":"","writesStarted":"false"}""",
      """{"id":1,"root":"/r","source":"","writesStarted":false}""","""{"id":"a","id":"a","root":"/r","source":"","writesStarted":false}""",
      """{"id":"a","root":"/r","source":"","writesStarted":false} x""").foreach(body => assertEquals(record(body),Left(required),body))
  }

  test("a receipt's row is judged as PostgreSQL's adapter judges its row: it is the receipt of the plan it holds only when its form, its two copies of the hash, its two bindings, the plan's own bytes and its status all agree; a stored plan that does not decode fails as its decoding fails") {
    val first = plan(RootMigrationDatabase("http://127.0.0.1:8123","manure","manure",7L),other,"first plan")
    val written = ManureRows.receipt(first,StoredRootMigration.Pending)
    def read(row: Row): Either[Throwable,StoredRootMigration] = scala.util.Try(ManureRows.receipt(row)).toEither
    def body(change: Map[String,io.circe.Json] => Map[String,io.circe.Json]): Row =
      written.copy(body = io.circe.Json.fromFields(change(io.circe.parser.parse(written.body).toOption.flatMap(_.asObject).get.toMap)).noSpaces)
    def text(value: String): io.circe.Json = io.circe.Json.fromString(value)
    def base64(bytes: Array[Byte]): String = java.util.Base64.getEncoder.encodeToString(bytes)
    /** A row that agrees with itself over other bytes than a plan's own. */
    def holding(bytes: Array[Byte]): Row = body(_.updated("plan",text(base64(bytes))).updated("sha256",text(SecretCodec.sha256(bytes))))
      .copy(columns = written.columns.copy(s2 = SecretCodec.sha256(bytes)))
    assertEquals(written.columns,Columns.empty.copy(s1 = "pending",s2 = first.sha256))
    assertEquals(io.circe.parser.parse(written.body).toOption.flatMap(_.asObject).map(_.toMap),Some(Map("plan" -> text(base64(first.bytes)),"sha256" -> text(first.sha256),
      "legacy" -> text(hex(first.legacy.bytes)),"portable" -> text(hex(first.portable.bytes)))))
    assertEquals(read(written),Right(StoredRootMigration(first,"pending")))
    assertEquals(read(ManureRows.receipt(first,StoredRootMigration.Applied)),Right(StoredRootMigration(first,"applied")))
    val invalid = Left(DomainError("migration-receipt-invalid"))
    val second = plan(first.database,other,"second plan")
    val large = plan(first.database,other,"large plan","p"*RootMigrationPlan.MaximumBytes)
    val unpadded = base64(first.bytes).reverse.dropWhile(_ == '=').reverse
    List(
      "a status that is none" -> written.copy(columns = written.columns.copy(s1 = "done")),
      "no status" -> written.copy(columns = written.columns.copy(s1 = "")),
      "another hash in the typed column" -> written.copy(columns = written.columns.copy(s2 = second.sha256)),
      "another hash in the body" -> body(_.updated("sha256",text(second.sha256))),
      "another legacy binding" -> body(_.updated("legacy",text(hex(PhysicalRootBinding(1L,2L).bytes)))),
      "another portable binding" -> body(_.updated("portable",text(hex(second.portable.bytes).reverse))),
      "another plan under this one's hash" -> body(_.updated("plan",text(base64(second.bytes)))),
      "a member more" -> body(_.updated("more",text(""))),
      "a member less" -> body(_ - "legacy"),
      "a member of another type" -> body(_.updated("sha256",io.circe.Json.fromInt(1))),
      "no object" -> written.copy(body = "[]"),
      "no JSON" -> written.copy(body = ""),
      "a plan that is no base64" -> body(_.updated("plan",text("*"))),
      "a plan's bytes in other words than the plan's own" -> holding(first.json.spaces2.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
      "a plan larger than a receipt may be" -> ManureRows.receipt(large,StoredRootMigration.Pending)
    ).foreach((what,row) => assertEquals(read(row),invalid,what))
    if unpadded != base64(first.bytes) then assertEquals(read(body(_.updated("plan",text(unpadded)))),invalid,"a plan's base64 without its padding")
    // As PostgreSQL's adapter: bytes that are no plan fail as the decoding fails, with its own code or its own failure.
    assertEquals(read(holding("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8))),Left(DomainError("migration-plan-invalid")))
    assertEquals(read(holding("{".getBytes(java.nio.charset.StandardCharsets.UTF_8))),Left(DomainError("bad-envelope")))
    assert(read(holding(Array[Byte](-1))).left.exists(_.isInstanceOf[java.nio.charset.CharacterCodingException]))
  }

  test("a binding's row is the lower-case hexadecimal digits of whole bytes, which are given back as they were stored; anything else is root-binding-invalid") {
    def bytes(body: String): Either[Throwable,Vector[Byte]] = scala.util.Try(ManureRows.binding(Row("manure.root","binding",body,Columns.empty)).toVector).toEither
    assertEquals(List("","00","ff10").map(bytes),List(Right(Vector.empty[Byte]),Right(Vector[Byte](0)),Right(Vector[Byte](-1,16))))
    List("0","FF","0g","00 ","0x00","zz").foreach(body => assertEquals(bytes(body),Left(DomainError("root-binding-invalid")),body))
    assertEquals(bytes(ManureRows.binding(other.bytes).body),Right(other.bytes.toVector))
  }

  test("a row that holds anything in a typed column its kind does not use is not this storage's, whatever its body: each of the seven columns of the layout's row, of the number's, of the binding's and of the destination's, and each of the five that a receipt does not use, is refused as the row's body is") {
    val foreign: List[(String,Columns => Columns)] = List("s1" -> (_.copy(s1 = "x")),"s2" -> (_.copy(s2 = "x")),"n1" -> (_.copy(n1 = 1L)),"n2" -> (_.copy(n2 = -1L)),
      "t1" -> (_.copy(t1 = 1L)),"a1" -> (_.copy(a1 = Vector(""))),"a2" -> (_.copy(a2 = Vector("x"))))
    val first = plan(RootMigrationDatabase("http://127.0.0.1:8123","manure","manure",7L),other,"first plan")
    val record = Row("manure.root","destination","""{"id":"a","root":"/r","source":"","writesStarted":false}""",Columns.empty)
    val receipt = ManureRows.receipt(first,StoredRootMigration.Applied)
    def refusal[A](read: => A): Option[Throwable] = scala.util.Try(read).failed.toOption
    // Each row as this storage writes it is read.
    assertEquals((ManureRows.current(ManureRows.layout),ManureRows.identity(ManureRows.identity(7L)),ManureRows.binding(ManureRows.binding(other.bytes)).toVector),(true,7L,other.bytes.toVector))
    assertEquals((ManureRows.destination(record),ManureRows.receipt(receipt)),(ImportedDestination("a","/r","",false),StoredRootMigration(first,"applied")))
    foreign.foreach { (column,change) =>
      def holding(row: Row): Row = row.copy(columns = change(row.columns))
      assertEquals(ManureRows.current(holding(ManureRows.layout)),false,column)
      assertEquals(refusal(ManureRows.identity(holding(ManureRows.identity(7L)))),Some(StoreRefusal(Reason.IdentityInvalid)),column)
      assertEquals(refusal(ManureRows.binding(holding(ManureRows.binding(other.bytes)))),Some(DomainError("root-binding-invalid")),column)
      assertEquals(refusal(ManureRows.destination(holding(record))),Some(required),column)
      // `s1` and `s2` are a receipt's own: the case of the receipt's row holds what they may be.
      if !Set("s1","s2")(column) then assertEquals(refusal(ManureRows.receipt(holding(receipt))),Some(DomainError("migration-receipt-invalid")),column)
    }
  }

  test("every reason of the storage's own refusal has its code, which is its whole message") {
    assertEquals(Reason.values.toList.map(reason => reason -> StoreRefusal(reason).getMessage),List(Reason.NotLaidOut -> "store-not-laid-out",Reason.OtherLayout -> "store-layout-unknown",
      Reason.ReceiptExists -> "receipt-exists",Reason.ReceiptTooLarge -> "receipt-too-large",Reason.ReceiptAbsent -> "receipt-absent",Reason.IdentityInvalid -> "store-identity-invalid",
      Reason.PartlyThere -> "store-partly-there",Reason.RootBindingChanged -> "root-binding-changed"))
  }
