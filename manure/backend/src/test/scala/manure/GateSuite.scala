package manure

import cats.effect.{Deferred,IO,Ref}
import cats.effect.std.Semaphore
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import distage.*
import manure.plugins.ManurePlugin
import manure.storage.RootLeaseKind
import ponygirls.runtime.CatsIOInjector
import java.util.concurrent.CountDownLatch
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** The process's two exclusions as the wiring picks them (slice S2-PM; design of Manure on the ClickHouse engine,
  * 2.2): the gate's two sides under its two kinds, and the kind of the root lease that `RootDirectories` makes and
  * how it closes it. No case is decided by a clock: what waits is seen in the semaphore's own count or in a thread's
  * stack, and what runs beside something else ends while that is held. The bound of a case is for a gate or a lease
  * that never lets go.
  */
final class GateSuite extends munit.FunSuite:
  private val Bound = 30.seconds
  private def run(body: IO[Unit]): Unit = body.timeout(Bound).unsafeRunSync()
  /** Until `condition` holds: for a state that another fiber is about to reach. */
  private def eventually(condition: IO[Boolean]): IO[Unit] = condition.flatMap(held => if held then IO.unit else IO.cede *> eventually(condition))
  /** A gate of the shared kind over a semaphore the case can read: its count is the permits that are free, or, below
    * zero, the permits its waiters still wait for. */
  private def shared: IO[(Semaphore[IO],Gate)] = Semaphore[IO](SharedGate.Readers).map(permits => (permits,new SharedGate(permits)))

  test("the single kind: both sides take the one permit, so one artifact operation runs at a time, reading or not") { run {
    Semaphore[IO](1L).flatMap { permit =>
      val gate = Gate.single(permit)
      (gate.reading(permit.available),gate.mutating(permit.available),permit.available).tupled.map(assertEquals(_,(0L,0L,1L)))
    }
  }}
  test("the shared kind: readers are inside together") { run { for
    (permits,gate) <- shared
    hold <- Deferred[IO,Unit]
    inside <- Deferred[IO,Unit]
    first <- gate.reading(inside.complete(()) *> hold.get).start
    _ <- inside.get
    // A second reader enters and ends while the first is inside.
    free <- gate.reading(permits.available)
    _ <- hold.complete(())
    _ <- first.joinWithNever
    after <- permits.available
    _ <- IO(assertEquals((free,after),(SharedGate.Readers-2,SharedGate.Readers)))
  yield () }}
  test("the shared kind: a mutator is inside alone, and a reader that asks meanwhile enters when it is done") { run { for
    (permits,gate) <- shared
    hold <- Deferred[IO,Unit]
    inside <- Deferred[IO,Unit]
    entered <- Ref.of[IO,Vector[String]](Vector.empty)
    mutator <- gate.mutating(entered.update(_ :+ "mutator") *> inside.complete(()) *> hold.get *> entered.update(_ :+ "mutator done")).start
    _ <- inside.get
    taken <- permits.available
    reader <- gate.reading(entered.update(_ :+ "reader")).start
    _ <- eventually(permits.count.map(_ == -1L))
    waiting <- entered.get
    _ <- hold.complete(())
    _ <- (mutator.joinWithNever,reader.joinWithNever).tupled
    order <- entered.get
    _ <- IO {
      assertEquals(taken,0L)
      assertEquals(waiting,Vector("mutator"))
      assertEquals(order,Vector("mutator","mutator done","reader"))
    }
  yield () }}
  test("the shared kind: a mutator waits for the readers inside and is admitted before the readers that ask after it") { run { for
    (permits,gate) <- shared
    hold <- Deferred[IO,Unit]
    inside <- Deferred[IO,Unit]
    entered <- Ref.of[IO,Vector[String]](Vector.empty)
    first <- gate.reading(entered.update(_ :+ "first reader") *> inside.complete(()) *> hold.get).start
    _ <- inside.get
    mutator <- gate.mutating(entered.update(_ :+ "mutator")).start
    // The mutator took every free permit and waits for the one the reader holds.
    _ <- eventually(permits.count.map(_ == -1L))
    later <- gate.reading(entered.update(_ :+ "later reader")).start
    _ <- eventually(permits.count.map(_ == -2L))
    waiting <- entered.get
    _ <- hold.complete(())
    _ <- (first.joinWithNever,mutator.joinWithNever,later.joinWithNever).tupled
    order <- entered.get
    free <- permits.available
    _ <- IO {
      assertEquals(waiting,Vector("first reader"))
      assertEquals(order,Vector("first reader","mutator","later reader"))
      assertEquals(free,SharedGate.Readers)
    }
  yield () }}
  test("the shared kind: a mutator that gives up while it waits gives back what it took, and readers are admitted again") { run { for
    (permits,gate) <- shared
    hold <- Deferred[IO,Unit]
    inside <- Deferred[IO,Unit]
    first <- gate.reading(inside.complete(()) *> hold.get).start
    _ <- inside.get
    mutator <- gate.mutating(IO.unit).start
    _ <- eventually(permits.count.map(_ == -1L))
    _ <- mutator.cancel
    back <- permits.count
    // A reader enters and ends while the first is still inside.
    beside <- gate.reading(permits.available)
    _ <- hold.complete(())
    _ <- first.joinWithNever
    _ <- IO(assertEquals((back,beside),(SharedGate.Readers-1,SharedGate.Readers-2)))
  yield () }}
  test("the gates the wiring makes: a gate of the shared kind admits as many readers as a process has requests; PostgreSQL's wiring keeps the exclusive lease and the single gate over the one permit the process makes") { run {
    assertEquals(SharedGate.Readers,Int.MaxValue.toLong)
    for
      made <- Gate.shared
      hold <- Deferred[IO,Unit]
      inside <- Deferred[IO,Unit]
      first <- made.reading(inside.complete(()) *> hold.get).start
      _ <- inside.get
      _ <- made.reading(IO.unit)
      _ <- hold.complete(()) *> first.joinWithNever
      permit <- Semaphore[IO](1L)
      held <- CatsIOInjector().produceGet[Gate](new ModuleDef { include(ManurePlugin); make[Semaphore[IO]].fromValue(permit) },ponygirls.storage.Store.activation(ponygirls.storage.Store.Postgres))
        .use(gate => (gate.reading(permit.available),gate.mutating(permit.available),permit.available).tupled)
      _ <- IO(assertEquals(held,(0L,0L,1L)))
    yield ()
  }}

  /** The thread that is inside `close` of a lease of the class named, once it waits there: its name and its class. */
  private def closer(leaseClass: String): IO[(String,Class[?])] =
    def found: Option[Thread] = Thread.getAllStackTraces.asScala.collectFirst {
      case (thread,stack) if stack.exists(frame => frame.getClassName == leaseClass && frame.getMethodName == "close") &&
        Set(Thread.State.WAITING,Thread.State.BLOCKED)(thread.getState) => thread
    }
    def look: IO[(String,Class[?])] = IO.blocking(found).flatMap(_.fold(IO.cede *> look)(thread => IO.pure((thread.getName,thread.getClass))))
    look
  /** The root directories with a payload lease of `kind`, released while a body of that lease is inside: the kind of
    * the lease and of the control directory's, and the thread that waited in the lease's `close`. */
  private def closedBesideABody(config: Config,kind: Option[RootLeaseKind],leaseClass: String): IO[(RootLeaseKind,(String,Class[?]))] =
    kind.fold(RootDirectories.resource(config,true))(RootDirectories.resource(config,true,_)).allocated.flatMap { (files,release) =>
      val entered = new CountDownLatch(1)
      val leave = new CountDownLatch(1)
      (for
        body <- IO.blocking(files.lease.run { entered.countDown(); leave.await() }).start
        _ <- IO.blocking(entered.await())
        releasing <- release.start
        waiting <- closer(leaseClass)
        _ <- IO(leave.countDown())
        _ <- body.joinWithNever *> releasing.joinWithNever
      yield (files.lease.kind,waiting)).guarantee(IO(leave.countDown()))
    }
  test("RootDirectories makes the payload lease of the kind the wiring names and closes it as that kind asks: a shared lease from a thread of class java.lang.Thread started for the close, an exclusive one on the calling thread") { run {
    BackendFixture.deployment(false).use { deployment => for
      shared <- closedBesideABody(deployment.config,Some(RootLeaseKind.Shared),"manure.storage.SharedRootLease")
      process <- manure.plugins.StoreModules.process(deployment.config,true,ponygirls.storage.Store.activation(ponygirls.storage.Store.Postgres))
      wired <- closedBesideABody(deployment.config,Some(process.lease),"manure.storage.ExclusiveRootLease")
      unnamed <- closedBesideABody(deployment.config,None,"manure.storage.ExclusiveRootLease")
      _ <- IO {
        assertEquals(shared,(RootLeaseKind.Shared,("manure-root-lease-close",classOf[Thread])))
        Vector(wired,unnamed).foreach { (kind,thread) =>
          assertEquals(kind,RootLeaseKind.Exclusive)
          assert(thread._1 != "manure-root-lease-close",s"an exclusive lease was closed from ${thread._1}")
        }
      }
    yield () }
  }}
  test("the in-memory fixtures take the exclusive lease and the single gate unless a suite says otherwise") { run {
    assert(BackendFixture.kinds.get eq ProcessKinds.exclusive)
    BackendFixture.resource(false).use(f => IO(assertEquals(f.lease.kind,RootLeaseKind.Exclusive)))
  }}
