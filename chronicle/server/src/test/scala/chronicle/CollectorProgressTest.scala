package chronicle
import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.api.*
import chronicle.plugins.{BlockingCollectorReports,CollectorProgressModule}
import distage.ModuleDef
import java.time.{Clock,Instant}
import java.util.UUID
import ponygirls.runtime.{CheckedIO,CheckedIOError}
import scala.concurrent.duration.*

/** For fixtures that assemble Application directly. The contract below uses the production bindings. */
private[chronicle] object TestCollectorProgress {
  def apply(store: CollectorProgressStore,clock: Clock): CollectorProgress[CheckedIO] =
    new CollectorProgress.Impl[CheckedIO](new BlockingCollectorReports(store),CollectorProgressModule.now(clock))(using new CheckedIOError)

  val now=Instant.parse("2026-10-26T00:00:00Z")
  def report(id: String,seq: Long): CollectorProgressUpdate = CollectorProgressUpdate(id,seq,UUID.randomUUID(),CollectorPhase.Uploading,now.toString,CollectorCounters(1,1,0,0,0,0,2,0,0,0,0,0,9007199254740993L),10000000000L,9000000000L,Some(1000000000L),None)
}

abstract class CollectorProgressContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  export TestCollectorProgress.{now,report}
  def withStore(f: CollectorProgressStore => Unit): Unit = adapter.store(Fixtures.config())(store => f(store.collectors))
  private def withService(storage: CollectorProgressStore)(run: (CollectorProgress[CheckedIO],StoreClock) => IO[Unit]): Unit = {
    val clock=new StoreClock(now)
    val graph=new ModuleDef {
      include(CollectorProgressModule)
      make[CollectorProgressStore].fromValue(storage)
      make[Clock].fromValue(clock)
    }
    ChronicleInjector().produceGet[CollectorProgress[CheckedIO]](graph).use(s => run(s,clock)).unsafeRunSync()
  }
  private val ingest=Identity(UserInfo("a","a",List(Scope.Ingest)),false,"")
  private val read=Identity(UserInfo("a","a",List(Scope.Read)),false,"")
  private def denied[A](action: CheckedIO[CollectorProgress.Failure,A],code: String): IO[Unit] =
    action.map(result => assertEquals(result.left.toOption.collect { case refused: DomainError => refused.code },Some(code)))

  test("specified: owner scoped durable Long sequences, duplicates never refresh freshness, capacity is per owner") { withStore { s =>
    val r=report("collector",9007199254740993L)
    assertEquals(s.update("a",r,now),CollectorProgressAck(r.sequence,true))
    assertEquals(s.update("a",r.copy(sequence=r.sequence-1),now.plusSeconds(100)),CollectorProgressAck(r.sequence,false))
    assertEquals(s.update("a",r,now.plusSeconds(100)),CollectorProgressAck(r.sequence,false))
    assertEquals(s.status("a").head,(r,now))
    assertEquals(s.status("b"),Nil)
    (1 to 99).foreach(n => s.update("a",report(s"collector-$n",1),now))
    assertEquals(intercept[DomainError](s.update("a",report("overflow",1),now)).code,"invalid")
    assertEquals(s.update("a",r.copy(sequence=r.sequence+1),now.plusSeconds(121)),CollectorProgressAck(r.sequence+1,true))
    assertEquals(s.update("b",report("overflow",1),now),CollectorProgressAck(1,true))
  }}
  test("specified: a disabled or unknown owner cannot leave a collector report") {
    adapter.store(Fixtures.config()) { store =>
      store.disable("a")
      val collectors=store.collectors
      List("a","unknown").foreach { owner =>
        assertEquals(intercept[DomainError](collectors.update(owner,report("collector",1),now)).code,"unauthorized")
        assertEquals(collectors.status(owner),Nil)
      }
    }
  }
  test("specified: validation denies malformed counters/identifiers/timestamps but allows prior pending uploads") { withStore { storage =>
    withService(storage) { (s,clock) =>
      val r=report("collector",1)
      val invalid=List(r.copy(sequence=0),r.copy(collectorId="/raw/path"),r.copy(error=Some("raw error text")),r.copy(startedAt="bad"),r.copy(uploadedBytes=r.totalUploadBytes+1),r.copy(counters=r.counters.copy(scannedBytes= -1)))
      for {
        ack <- s.update(ingest,r).rethrow
        _ = assertEquals(ack,CollectorProgressAck(1,true))
        _ <- invalid.traverse_(bad => denied(s.update(ingest,bad),"invalid"))
        _ <- denied(s.update(read,r),"forbidden")
        _ <- denied(s.update(ingest.copy(browser=true),r),"forbidden")
        _ <- denied(s.status(ingest),"forbidden")
        _ <- IO(clock.advance(120.seconds))
        boundary <- s.status(read).rethrow
        _ = assert(!boundary.collectors.head.stale)
        _ <- IO(clock.advance(1.second))
        later <- s.status(read).rethrow
        _ = assert(later.collectors.head.stale)
      } yield ()
    }
  }}
  test("specified: a refused attempt is timed afresh on execution, but a replay never refreshes the accepted report") { withStore { storage =>
    val failing=new FailingCollectors(storage)
    withService(failing) { (s,clock) =>
      val r=report("later",42)
      val send=s.update(ingest,r).rethrow
      val status=s.status(read).rethrow
      failing.failures.refuse(PortOperation.CollectorReport,() => RaisedAs.Common.failure(StorageFailureClass.ConflictWithWriter))
      for {
        before <- status
        _ = assertEquals(before.collectors,Nil)
        first <- StoreUnits.unrefused(StoreUnits.Repeats.production,_ => IO(clock.advance(10.seconds)))(send)
        _ = assertEquals(first,CollectorProgressAck(r.sequence,true))
        _ <- IO(clock.advance(120.seconds))
        replay <- send
        _ = assertEquals(replay,CollectorProgressAck(r.sequence,false))
        held <- status
        _ = assertEquals(held.collectors,List(CollectorStatus(r,now.plusSeconds(10).toString,false)))
        _ <- IO(clock.advance(1.nano))
        stale <- status
        _ = assert(stale.collectors.head.stale)
        other <- s.status(read.copy(user=read.user.copy(id="b"))).rethrow
        _ = assertEquals(other.collectors,Nil)
      } yield ()
    }
  }}
  test("specified: access precedes validation and storage; classified failures are values and defects remain failures of IO") { withStore { storage =>
    val failing=new FailingCollectors(storage)
    withService(failing) { (s,_) =>
      val r=report("ordered",1)
      val invalid=r.copy(sequence=0)
      val defect=new IllegalStateException("unexpected store failure")
      val refusals=RaisedAs.values.toList.map(_.failure(StorageFailureClass.UnitTooLarge))
      refusals.foreach(failure => failing.failures.refuse(PortOperation.CollectorReport,() => failure))
      failing.failures.refuse(PortOperation.CollectorReport,() => defect)
      for {
        _ <- denied(s.update(read,invalid),"forbidden")
        _ <- denied(s.update(ingest.copy(browser=true),invalid),"forbidden")
        _ <- denied(s.update(ingest,invalid),"invalid")
        _ <- refusals.traverse_(failure => s.update(ingest,r).map(result => assert(result.left.exists(_ eq failure))))
        failed <- s.update(ingest,r).attempt
        _ = assert(failed.left.exists(_ eq defect))
        _ <- denied(s.update(ingest.copy(user=ingest.user.copy(id="unknown")),r),"unauthorized")
        ack <- s.update(ingest,r).rethrow
        _ = assertEquals(ack,CollectorProgressAck(r.sequence,true))
      } yield ()
    }
  }}
}
class CollectorProgressDummyTest extends CollectorProgressContract(MemoryAdapter)
class CollectorProgressPostgresTest extends CollectorProgressContract(PostgresAdapter) {
  test("GoodCommunication specified: identity capacity is atomic under concurrent submissions and reports survive adapter restart") { withStore { s =>
    (1 to 98).foreach(n => s.update("a",report(s"existing-$n",1),now))
    val executor=java.util.concurrent.Executors.newFixedThreadPool(math.min(4,Runtime.getRuntime.availableProcessors()))
    try {
      val attempts=(1 to 12).map { n => executor.submit(new java.util.concurrent.Callable[Boolean] {
        def call(): Boolean = try { s.update("a",report(s"new-$n",1),now); true } catch { case e: DomainError if e.code=="invalid" => false }
      }) }
      assertEquals(attempts.count(_.get(10,java.util.concurrent.TimeUnit.SECONDS)),2)
      assertEquals(s.status("a").size,100)
      val db=new Database(Fixtures.config(),IndexProfileCatalog.current(Fixtures.config())); db.initialize()
      assertEquals(new PostgresCollectorProgressStore(db).status("a"),s.status("a"))
    } finally executor.shutdownNow()
  }}
}
/** The ClickHouse leg (chronicle.storage.clickhouse.ClickHouseCollectorProgress). */
class CollectorProgressClickHouseTest extends CollectorProgressContract(chronicle.storage.clickhouse.ClickHouseAdapter)
