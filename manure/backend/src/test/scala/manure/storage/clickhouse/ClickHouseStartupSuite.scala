package manure.storage.clickhouse

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.nio.file.Path
import manure.*
import manure.storage.RootLeaseKind
import ponygirls.auth.AccountFailure
import ponygirls.clickhouse.{ClickHouseEngine,Columns,Row}

/** The start-up port of a serving storage on ClickHouse ([[ClickHouseStartup]], through [[ClickHouseStorage]]): what
  * it adds to the port over the root's rows, whose own cases are `ClickHouseRootPortsSuite`'s. Each case has a
  * database and a payload root of its own. None is decided by time. */
final class ClickHouseStartupSuite extends munit.FunSuite:
  import ManureKinds.Password
  private val changed = StoreRefusal(StoreRefusal.Reason.RootBindingChanged)
  private val volume = RootVolumeWitness(RootVolume("storage.example.test","computedisk-original"),"pod","claim","volume",Path.of("/data"))
  private def plan(database: RootMigrationDatabase,legacy: PhysicalRootBinding): RootMigrationPlan =
    RootMigrationPlan(database,Path.of("/payload"),None,legacy,legacy,volume,None,None,Vector.tabulate(RootMarker.Bytes)(_.toByte),"evidence of the suite")
  private def failed[A](call: IO[A]): IO[Throwable] = call.attempt.map(_.fold(identity,_ => fail("the call succeeded")))
  private final case class Serving(config: Config,files: RootDirectories,store: ClickHouseDeployment,storage: ClickHouseStorage):
    def own: PhysicalRootBinding = RootBinding.physical(files.payload)
  private val serving: Resource[IO,Serving] = for
    owned <- ClickHouseLeg.owned
    files <- RootDirectories.resource(owned._1.config,true,RootLeaseKind.Shared)
    engine <- ClickHouseLeg.engine(owned._2.database)
  yield Serving(owned._1.config,files,owned._2,new ClickHouseStorage(engine,files.lease,ClickHouseStorage.index(owned._1.config)))
  private def begin(s: Serving): IO[Unit] = ClickHouseLeg.engine(s.store.database).use { engine =>
    new ClickHouseRootMigration(engine,s.store.database.endpoint).exclusive(unit => unit.begin(plan(unit.view.database,s.own)))
  }
  private def tables(s: Serving): Vector[String] =
    s.store.database.rows("SELECT name FROM system.tables WHERE database = currentDatabase() ORDER BY name").map(_.text("name"))
  /** The rows of each unit that committed, oldest first: kind and key. */
  private def blocks(s: Serving): Vector[Vector[String]] =
    s.store.database.rows("SELECT seq, kind, key FROM control WHERE kind != 'commit' ORDER BY seq, kind, key").groupBy(_.whole("seq")).toVector.sortBy(_._1)
      .map(_._2.map(row => row.text("kind") + "/" + row.text("key")))
  private def write(s: Serving,key: String): IO[Unit] = s.storage.units.transaction(_.rows.put(Row(Password,key,"written",Columns.empty)))

  test("migrate lays the store out and then makes the index's staged tables, and the unit of the binding writes the layouts of the account kinds and of the index with the binding and the mark in one block; made again, migrate writes nothing and the unit the mark alone") {
    serving.use { s =>
      for
        _ <- s.storage.binding.migrate()
        made <- IO.blocking((tables(s),blocks(s)))
        _ <- s.storage.binding.initialize(_.adopt(s.own))
        _ <- s.storage.binding.migrate() *> s.storage.binding.initialize(_ => ())
        after <- IO.blocking((tables(s),blocks(s).drop(1).map(_.map(_.takeWhile(_ != '/')))))
      yield
        assertEquals(made,(Vector("control","incarnation","retrieval_chunks","retrieval_parked"),Vector(Vector("manure.layout/version","manure.store/identity"))))
        assertEquals(after,(made._1,Vector(Vector("account.layout","manure.root","manure.store","retrieval.layout"),Vector("manure.store"))))
    }.unsafeRunSync()
  }

  test("a store of another layout gets none of the index's tables, and one whose account kinds another layout wrote is refused by the unit of the binding with the account library's own refusal: neither the binding it adopted nor a mark is written") {
    serving.use { s =>
      for
        _ <- s.store.own.createTables(Nil) *> s.store.own.write(_.put(Row("manure.layout","version","2",Columns.empty)))
        refused <- failed(s.storage.binding.migrate())
        foreign <- IO.blocking(tables(s))
      yield assertEquals((refused,foreign),(StoreRefusal(StoreRefusal.Reason.OtherLayout),Vector("control","incarnation")))
    }.unsafeRunSync()
    serving.use { s =>
      for
        _ <- s.storage.binding.migrate() *> s.store.own.write(_.put(Row("account.layout","version","1",Columns.empty)))
        log <- IO.blocking(blocks(s))
        refused <- failed(s.storage.binding.initialize(_.adopt(s.own)))
        after <- (IO.blocking(blocks(s)),s.storage.binding.observe()).tupled
      yield
        assertEquals(refused,AccountFailure("config"))
        assertEquals((after._1,after._2.binding),(log,None))
    }.unsafeRunSync()
  }

  test("a start does not pass on an observation that is no longer the store's: where another engine began a root-identity migration between the observation and the unit of the binding, the unit fails root-binding-changed and writes nothing; a port that never observed is not held to an observation") {
    serving.use { s =>
      for
        _ <- s.storage.binding.migrate() *> s.storage.binding.initialize(_.adopt(s.own))
        _ <- s.storage.binding.observe()
        _ <- begin(s)
        log <- IO.blocking(blocks(s))
        stale <- failed(s.storage.binding.initialize(_ => ()))
        after <- IO.blocking(blocks(s))
        // Another process's storage, which has observed nothing: its unit of the binding is held to no observation.
        other <- ClickHouseLeg.engine(s.store.database).use(engine => new ClickHouseStorage(engine,s.files.lease,ClickHouseStorage.index(s.config)).binding.initialize(_ => ()).attempt)
      yield assertEquals((stale,after,other),(changed,log,Right(())))
    }.unsafeRunSync()
  }

  test("the fence goes by what the start accepted through this port: after a start whose work asked for the binding the storage writes until the receipt or the binding changes, and after one whose work asked for none a replaced binding does not refuse it, a receipt does") {
    List(true,false).traverse_ { asked => serving.use { s =>
      for
        _ <- s.storage.binding.observe() *> s.storage.binding.migrate()
        unstarted <- failed(write(s,"before the unit of the binding"))
        _ <- s.storage.binding.initialize(_.adopt(s.own))
        // A later start of the process's storage whose work asks for no binding, as a start does that enforces none.
        _ <- if asked then IO.unit else s.storage.binding.initialize(_ => ())
        _ <- write(s,"a")
        _ <- if asked then IO.unit else s.store.rebind(PhysicalRootBinding(0x1234L,0x5678L).bytes)
        rebound <- write(s,"b").attempt
        _ <- begin(s)
        fenced <- failed(write(s,"c"))
        _ <- s.storage.fenced
      yield
        assert(unstarted.isInstanceOf[IllegalStateException],unstarted)
        assertEquals((rebound,fenced),(Right(()),changed),s"asked=$asked")
    }}.unsafeRunSync()
  }
