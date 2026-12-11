package manure.storage.clickhouse

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.nio.file.{Files,Path}
import java.util.concurrent.{CopyOnWriteArrayList,CountDownLatch}
import java.util.concurrent.atomic.AtomicReference
import manure.*
import manure.storage.{RootLeaseKind,RootReplaced}
import ponygirls.auth.AccountFailure
import ponygirls.clickhouse.{ClickHouseEngine,Columns,Engines,Holding,KeyRange,Row,Wire,WireAnswer,WireRequest}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** The start-up port of a serving storage on ClickHouse ([[ClickHouseStartup]], through [[ClickHouseStorage]]): what
  * it adds to the port over the root's rows, whose own cases are `ClickHouseRootPortsSuite`'s. Each case has a
  * database and a payload root of its own. None is decided by time: a unit is kept inside its work by a latch, a
  * step is made at a statement of the unit by a wire that calls the case before it sends, and a wait for the other
  * side has the guard of 20 s that the engine's suites' waits have, which decides no case that passes. */
final class ClickHouseStartupSuite extends munit.FunSuite:
  import ManureKinds.Password
  private val changed = StoreRefusal(StoreRefusal.Reason.RootBindingChanged)
  private val volume = RootVolumeWitness(RootVolume("storage.example.test","computedisk-original"),"pod","claim","volume",Path.of("/data"))
  private def plan(database: RootMigrationDatabase,legacy: PhysicalRootBinding): RootMigrationPlan =
    RootMigrationPlan(database,Path.of("/payload"),None,legacy,legacy,volume,None,None,Vector.tabulate(RootMarker.Bytes)(_.toByte),"evidence of the suite")
  private def failed[A](call: IO[A]): IO[Throwable] = call.attempt.map(_.fold(identity,_ => fail("the call succeeded")))
  private final case class Serving(config: Config,files: RootDirectories,store: ClickHouseDeployment,engine: ClickHouseEngine,storage: ClickHouseStorage):
    def own: PhysicalRootBinding = RootBinding.physical(files.payload)
  private def storage(config: Config,files: RootDirectories,engine: ClickHouseEngine): ClickHouseStorage =
    new ClickHouseStorage(engine,files.lease,config,java.time.Clock.systemUTC())
  private val serving: Resource[IO,Serving] = for
    owned <- ClickHouseLeg.owned
    files <- RootDirectories.resource(owned._1.config,true,RootLeaseKind.Shared)
    engine <- ClickHouseLeg.engine(owned._2.database)
  yield Serving(owned._1.config,files,owned._2,engine,storage(owned._1.config,files,engine))
  /** The real wire, which calls the case before it sends a statement. */
  private final class Tapped(inner: Wire,before: WireRequest => Unit) extends Wire:
    def send(request: WireRequest): WireAnswer = { before(request); inner.send(request) }
  /** A process whose engine calls `before` ahead of every statement it sends, under a lease of `kind`. */
  private def tapped(kind: RootLeaseKind,before: WireRequest => Unit): Resource[IO,Serving] = for
    owned <- ClickHouseLeg.owned
    files <- RootDirectories.resource(owned._1.config,true,kind)
    engine <- Engines.over(owned._2.database,Engines.Units,new Tapped(owned._2.database.wire(),before))
  yield Serving(owned._1.config,files,owned._2,engine,storage(owned._1.config,files,engine))
  /** Another process on the same store and payload root, with a storage and an engine of its own. */
  private def another[A](s: Serving)(body: ClickHouseStorage => IO[A]): IO[A] =
    ClickHouseLeg.engine(s.store.database).use(engine => body(storage(s.config,s.files,engine)))
  /** The fence's signal, which has ended when a unit was refused: a case in which it has not fails here. */
  private def signalled(signal: IO[Unit]): IO[Unit] = signal.timeoutTo(20.seconds,IO.raiseError(new AssertionError("the fence's signal did not end")))
  /** The keys of the rows that the units of the cases wrote. */
  private def written(s: Serving): IO[Vector[String]] = s.store.own.read(_.range(KeyRange(Password,"",None,10,reverse = false)).map(_.key))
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

  private val FirstDimension = 3
  private val OtherDimension = 4
  private def reported(dimension: Int): IndexOpening =
    import ponygirls.retrieval.*
    val manifest = EmbeddingManifest(EmbeddingSpace("fixture","v1",dimension,false,"","","cosine"),None)
    IndexOpening(None,Adoption.Adopted(manifest,None),ManifestSource.Reported,java.time.Instant.now())

  private def lexical(s: Serving): IO[Long] =
    import ponygirls.retrieval.*
    val query = RetrievalQuery(Principals.one("fixture"),"fixture",RetrievalMode.Lexical,Vector.empty,false,0,1,EpochSeconds.fromDouble(0.0))
    s.storage.search.read(_.index.search(query,None).total)

  test("pre-opening ledger preparation does not commit after the observed receipt changes") {
    serving.use { s =>
      val bare = new ClickHouseRootBinding(s.engine,s.files.lease)
      for
        _ <- s.storage.binding.migrate() *> bare.initialize(_.adopt(s.own)) *> s.storage.binding.observe()
        _ <- begin(s)
        before <- IO.blocking(blocks(s))
        refused <- failed(s.storage.search.adopted())
        after <- IO.blocking(blocks(s))
      yield assertEquals((refused,after),(changed,before))
    }.unsafeRunSync()
  }

  test("pre-opening ledger preparation does not commit on a replaced root") {
    serving.use { s =>
      val path = s.config.dataDir
      val aside = path.resolveSibling("payloads-moved")
      for
        _ <- s.storage.binding.observe() *> s.storage.binding.migrate()
        before <- IO.blocking(blocks(s))
        _ <- IO.blocking { Files.move(path,aside); Files.createDirectory(path) }
        refused <- failed(s.storage.search.adopted()).guarantee(IO.blocking { Files.delete(path); Files.move(aside,path); () })
        after <- IO.blocking(blocks(s))
      yield
        assert(refused.isInstanceOf[RootReplaced])
        assertEquals(after,before)
    }.unsafeRunSync()
  }

  test("refusing a reported binding leaves only an empty dimension table; a later start can reuse it or choose another") {
    def vectorTable(dimension: Int): String = s"retrieval_vectors_$dimension"
    def counts(s: Serving): Map[String,Long] = tables(s).map { table =>
      table -> s.store.database.rows(s"SELECT count() AS rows FROM $table").head.whole("rows")
    }.toMap
    List(FirstDimension,OtherDimension).traverse_ { dimension => serving.use { s =>
      val retry = reported(dimension)
      for
        _ <- s.storage.binding.migrate() *> s.storage.search.opening(Some(reported(FirstDimension)))
        before <- IO.blocking(counts(s))
        refused <- failed(s.storage.binding.initialize { unit => unit.adopt(s.own); throw DomainError("fixture-refusal") })
        after <- IO.blocking(counts(s))
        state <- s.storage.binding.observe()
        history <- s.store.manifests
        closed <- failed(lexical(s))
        _ <- IO {
          assertEquals(refused,DomainError("fixture-refusal"))
          assertEquals(after,before.updated(vectorTable(FirstDimension),0L))
          assertEquals(state.binding,None)
          assertEquals(history,Nil)
          assert(closed.isInstanceOf[IllegalStateException])
        }
        _ <- s.storage.search.opening(Some(retry)) *> s.storage.binding.initialize(_.adopt(s.own))
        prepared <- IO.blocking(tables(s).toSet)
        bound <- s.storage.binding.observe()
        saved <- s.store.manifests
      yield
        assertEquals(prepared,after.keySet + vectorTable(dimension))
        assertEquals(bound.binding,Some(s.own): Option[RootBinding])
        assertEquals(saved,List(retry.adopted))
    }}.unsafeRunSync()
  }

  test("a search read and a metadata transaction on a lexical-only store leave its tables unchanged") {
    serving.use { s =>
      for
        _ <- s.storage.binding.migrate() *> s.storage.search.opening(None) *> s.storage.binding.initialize(_.adopt(s.own))
        before <- IO.blocking(tables(s))
        _ <- lexical(s).map(assertEquals(_,0L))
        _ <- s.storage.metadata.transaction { tx =>
          tx.put(Artifact("a" * 32,"lexical fixture",ArtifactKind.Directory,Visibility.Internal,"owner","token","",0.0,None,None,
            UploadState.Uploading,0,0,0,None,0.0,"[]",Vector.empty,None,None))
        }
        after <- IO.blocking(tables(s))
      yield assertEquals(after,before)
    }.unsafeRunSync()
  }

  test("repeating initialize without another decision reuses the accepted profile without adopting again") {
    serving.use { s =>
      val opening = reported(FirstDimension)
      for
        _ <- s.storage.binding.migrate() *> s.storage.search.opening(Some(opening))
        _ <- s.storage.binding.initialize(_.adopt(s.own))
        _ <- s.storage.binding.initialize(_ => ())
        history <- s.store.manifests
      yield assertEquals(history,List(opening.adopted))
    }.unsafeRunSync()
  }

  test("migrate lays the store out and then makes the index's staged tables, and the unit of the binding writes the layouts of the account kinds and of the index with the binding and the mark in one block; made again, migrate writes nothing and the unit the mark alone") {
    serving.use { s =>
      for
        _ <- s.storage.binding.migrate()
        made <- IO.blocking((tables(s),blocks(s)))
        _ <- s.storage.binding.initialize(_.adopt(s.own))
        _ <- s.storage.binding.migrate() *> s.storage.binding.initialize(_ => ())
        after <- IO.blocking((tables(s),blocks(s).drop(1).map(_.map(_.takeWhile(_ != '/')))))
      yield
        assertEquals(made,(Vector("control","incarnation","retrieval_chunks_v3","retrieval_parked_v3"),Vector(Vector("manure.layout/version","manure.store/identity"))))
        assertEquals(after,(made._1,Vector(Vector("account.layout","manure.root","manure.store","retrieval.layout","retrieval.lex-rule"),Vector("manure.store"))))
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

  test("a start does not pass on an observation that is no longer the store's: where another engine began a root-identity migration between the observation and the unit of the binding, the unit fails root-binding-changed and writes nothing; a port that never observed is not held to an observation, and a storage whose start accepted the store with that receipt writes") {
    serving.use { s =>
      for
        _ <- s.storage.binding.migrate() *> s.storage.binding.initialize(_.adopt(s.own))
        _ <- s.storage.binding.observe()
        _ <- begin(s)
        log <- IO.blocking(blocks(s))
        stale <- failed(s.storage.binding.initialize(_ => ()))
        after <- IO.blocking(blocks(s))
        // Another process's storage, which has observed nothing: its unit of the binding is held to no observation.
        // What it accepted is the store with the receipt: the fence judges its units by that, and they write.
        other <- another(s)(storage => (storage.binding.initialize(_ => ()) *> storage.units.transaction(_.rows.put(Row(Password,"a","written",Columns.empty)))).attempt)
        stored <- written(s)
      yield assertEquals((stale,after,other,stored),(changed,log,Right(()),Vector("a")))
    }.unsafeRunSync()
  }

  test("the fence goes by what the start accepted through this port: after a start whose work adopted the binding, and after one whose work only read the binding that the store holds, a replaced binding refuses the next unit that may write, which writes nothing; after one whose work asked for no binding a replaced binding does not refuse it, and a receipt does; before a start has ended the storage runs no unit that may write") {
    List("adopted","read","not asked").traverse_ { start => serving.use { s =>
      for
        _ <- s.storage.binding.observe() *> s.storage.binding.migrate()
        unstarted <- failed(write(s,"before the unit of the binding"))
        _ <- start match
          case "adopted" => s.storage.binding.initialize(_.adopt(s.own))
          // The store has its binding from an earlier process. This process's start reads it and adopts nothing, as
          // every restart of the service does; or asks for none, as a start does that enforces none.
          case _ => another(s)(_.binding.initialize(_.adopt(s.own))) *>
            s.storage.binding.initialize(unit => if start == "read" then assert(unit.stored.nonEmpty))
        _ <- write(s,"a")
        _ <- s.store.rebind(PhysicalRootBinding(0x1234L,0x5678L).bytes)
        rebound <- write(s,"b").attempt
        _ <- begin(s)
        fenced <- failed(write(s,"c"))
        _ <- signalled(s.storage.fenced)
        stored <- written(s)
      yield
        assert(unstarted.isInstanceOf[IllegalStateException],unstarted)
        assertEquals((rebound,fenced,stored),if start == "not asked" then (Right(()),changed,Vector("a","b")) else (Left(changed),changed,Vector("a")),s"the binding of the start: $start")
    }}.unsafeRunSync()
  }

  test("what the start-up port adds to the unit of the binding runs inside the root lease, and the root is validated after it, before the unit's block: a root replaced under its path while the layout of the accounts is read fails the unit, and neither the binding it adopted, nor a layout's row, nor a mark is written") {
    val step = new AtomicReference[() => Unit](() => ())
    tapped(RootLeaseKind.Shared,request => if request.query.contains("param_kind" -> "account.layout") then step.getAndSet(() => ()).apply()).use { s =>
      val path = s.config.dataDir
      val aside = path.resolveSibling("payloads-moved")
      for
        _ <- s.storage.binding.migrate()
        log <- IO.blocking(blocks(s))
        // The root is replaced when the unit, whose work has returned, reads the layout of the accounts.
        _ <- IO(step.set { () => Files.move(path,aside); Files.createDirectory(path); () })
        replaced <- failed(s.storage.binding.initialize(_.adopt(s.own)))
        // The root is put back before anything else uses it.
        _ <- IO.blocking { Files.delete(path); Files.move(aside,path) }
        after <- (IO.blocking(blocks(s)),s.storage.binding.observe()).tupled
        again <- s.storage.binding.initialize(_.adopt(s.own)).attempt
      yield
        assert(replaced.isInstanceOf[RootReplaced],replaced)
        assertEquals((after._1,after._2.binding),(log,None),"the unit of a start on a replaced root wrote")
        assertEquals(again,Right(()))
    }.unsafeRunSync()
  }

  // The case above holds that the root is validated after the preparations; it passes as well where they run when the
  // lease was given back, since the validation follows them either way (the second review's
  // startup-preparation-lease-not-pinned). A body of the exclusive lease runs under the lease's own monitor: whether
  // the thread of the unit holds it is asked at each statement of the preparations, whatever is validated afterwards.
  test("what the start-up port adds to the unit of the binding runs inside the root lease: with the exclusive lease, the thread of the unit holds the lease when it reads the receipt, the account layout, the lexical rule and the queue layout, and has given it back when the unit's block is sent") {
    val lease = new AtomicReference[AnyRef](null)
    val sent = new CopyOnWriteArrayList[(String,Boolean)]
    /** The point reads of the unit by their kinds, and its block, each with whether its thread holds the lease. */
    def note(request: WireRequest): Unit = Option(lease.get).foreach { held =>
      val query = request.query.toMap
      val statement = query.get("param_kind").filter(_ => query.contains("param_key"))
        .orElse(Option.when(query.get("query").contains("INSERT INTO control FORMAT JSONEachRow"))("the block"))
      statement.foreach(name => sent.add(name -> Thread.holdsLock(held)))
    }
    tapped(RootLeaseKind.Exclusive,note).use { s =>
      for
        _ <- s.storage.binding.migrate()
        _ <- IO(lease.set(s.files.lease))
        _ <- s.storage.binding.initialize(_.adopt(s.own)).guarantee(IO(lease.set(null)))
      // The first queue-layout read rules out an unmarked old layout, the second is for queue initialization.
      yield assertEquals(sent.asScala.toList,List("manure.root" -> true,"account.layout" -> true,"retrieval.lex-rule" -> true,"retrieval.layout" -> true,"retrieval.layout" -> true,"the block" -> false))
    }.unsafeRunSync()
  }

  test("the unit of the binding of a serving storage holds its caller: a start that is cancelled while its work is inside is let go only when its unit has ended, with the block committed; it gave the fence nothing, and the storage runs no unit that may write until a start has ended") {
    serving.use { s =>
      val events = new CopyOnWriteArrayList[String]
      val (inside,release) = (new CountDownLatch(1),new CountDownLatch(1))
      (for
        _ <- s.storage.binding.migrate()
        caller <- s.storage.binding.initialize { unit => unit.adopt(s.own); inside.countDown(); Engines.await(release); events.add("the work ended") }
          .onCancel(IO.blocking(events.add(s"the caller was let go with ${blocks(s).size} blocks committed")).void).start
        _ <- IO.blocking(Engines.await(inside))
        cancelling <- caller.cancel.start
        _ <- IO.blocking(Holding.await(s.engine,1))
        held <- IO(events.asScala.toList)
        _ <- IO(release.countDown())
        _ <- cancelling.joinWithNever
        outcome <- caller.join
        unstarted <- failed(write(s,"after a cancelled start"))
        bound <- s.storage.binding.observe().map(_.binding)
        started <- (s.storage.binding.initialize(_ => ()) *> write(s,"a")).attempt
      yield
        assertEquals(held,Nil,"the caller was let go while the work of its unit was inside")
        assert(outcome.isCanceled,outcome)
        // The block of `migrate` and the block of the unit.
        assertEquals(events.asScala.toList,List("the work ended","the caller was let go with 2 blocks committed"))
        assert(unstarted.isInstanceOf[IllegalStateException],unstarted)
        assertEquals((bound,started),(Option[RootBinding](s.own),Right(())))
      ).guarantee(IO(release.countDown()))
    }.unsafeRunSync()
  }

  test("an earlier index layout is refused as store-layout-unknown in pre-opening and in the binding unit, without any committed layout, binding, mark or adoption") {
    val namespace = java.util.Base64.getUrlEncoder.withoutPadding.encodeToString("manure".getBytes("UTF-8"))
    val job = Row("retrieval.job",namespace + "/aXRlbQ","{}",Columns.empty)
    val layout = Row("retrieval.layout",namespace,"2",Columns.empty)
    List(List(job),List(job,layout)).traverse_ { earlier => serving.use { s =>
      for
        _ <- s.storage.binding.migrate() *> s.store.own.write(view => earlier.foreach(view.put))
        log <- IO.blocking(blocks(s))
        preOpening <- failed(s.storage.search.adopted())
        _ <- s.storage.search.opening(Some(reported(FirstDimension)))
        refused <- failed(s.storage.binding.initialize(_.adopt(s.own)))
        after <- (IO.blocking(blocks(s)),s.storage.binding.observe(),s.store.manifests).tupled
      yield
        assertEquals((preOpening,refused),(StoreRefusal(StoreRefusal.Reason.OtherLayout),StoreRefusal(StoreRefusal.Reason.OtherLayout)))
        assertEquals((refused.getMessage,after._1,after._2.binding,after._3),("store-layout-unknown",log,None,Nil))
    }}.unsafeRunSync()
  }
