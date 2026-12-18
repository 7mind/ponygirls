package ponygirls.retrieval.contract

import ponygirls.retrieval.*
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import cats.effect.{Deferred,IO}
import cats.effect.unsafe.IORuntime
import distage.{Activation,ModuleDef}
import distage.StandardAxis.Repo
import izumi.distage.testkit.model.TestConfig
import ponygirls.testkit.{BackendSpec,CatsFixture}
import cats.syntax.all.*
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

private[retrieval] final case class WorkerBackend(backend: Backend,afterCase: () => Unit)

/** The worker over the port, on every implementation. */
abstract class IndexingWorkerTest extends BackendSpec {
  import ControlledFixtures.*
  protected def repo: Repo.AxisChoiceDef
  override protected def config: TestConfig = {
    val base=super.config
    base.copy(activation=base.activation ++ Activation(Repo -> repo),moduleOverrides=base.moduleOverrides ++ new ModuleDef {
      make[WorkerBackend].tagged(Repo.Dummy).from(() => WorkerBackend(new MemoryBackend,() => ()))
    })
  }
  private def workerCase(name: String)(body: IORuntime ?=> IndexFixture => Unit): Unit = name in {
    (scope: WorkerBackend,runtime: IORuntime,cats: CatsFixture) => cats.run(IO.interruptible {
      try body(using runtime)(new IndexFixture(scope.backend,Some(profile),CandidatePolicy.candidatesPerLeg,runtime))
      finally scope.afterCase()
    }.timeout(30.seconds))
  }
  private def claimCase(name: String)(body: (Claiming,IORuntime) ?=> IndexFixture => Unit): Unit =
    BackendSuite.claimCases(name)((label,way) => workerCase(label)(body(using way,summon[IORuntime])))

  private val start=Instant.parse("2030-01-01T00:00:00Z")
  /** The fixture's index with its units of work in progress counted, from before one begins until it has ended; its
    * own claim, the worker's poll, is counted as one. */
  private def counted(f: IndexFixture,active: AtomicInteger): RetrievalStore = {
    val store=f.index.store
    new RetrievalStore {
      def namespace: String = store.namespace
      def controlsIndexing: Boolean = store.controlsIndexing
      def unit[A](work: RetrievalUnit => A): IO[A] = IO.uncancelable(_ => IO(active.incrementAndGet()) *> store.unit(work).guarantee(IO(active.decrementAndGet()).void))
      def read[A](work: RetrievalReads => A): IO[A] = IO.uncancelable(_ => IO(active.incrementAndGet()) *> store.read(work).guarantee(IO(active.decrementAndGet()).void))
      // The store's own claim, whatever units it is made of, is in progress from before it begins until it has ended.
      def claim(leaseSeconds: Int,now: Instant): IO[Option[WorkClaim]] = IO.uncancelable(_ => IO(active.incrementAndGet()) *> store.claim(leaseSeconds,now).guarantee(IO(active.decrementAndGet()).void))
      def failureCode(error: Throwable): Option[String] = store.failureCode(error)
    }
  }
  protected def recorded(events: ConcurrentLinkedQueue[IndexingEvent]): IndexingEvent => IO[Unit] = event => IO(events.add(event)).void
  workerCase("Blackbox-GoodCommunication: retry reuses accepted batch and model calls never hold a transaction") { f =>
    val active=new AtomicInteger(); val calls=new AtomicInteger()
    val clock=new ManualClock(start); val events=new ConcurrentLinkedQueue[IndexingEvent]()
    f.index.put(source("one","alpha",Set("reader")).copy(chunks=List(InputChunk("a","alpha first",provenance),InputChunk("b","alpha second",provenance))))
    val embedder=new EmbeddingClient {
      def documents(text: List[String]): IO[List[List[Double]]] = IO {
        assertEquals(active.get(),0)
        val n=calls.incrementAndGet()
        if(n==2) throw RetrievalError("model-http","controlled fixture outage")
        List(List(1.0,0.0,0.0))
      }
      def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("worker must not embed queries"))
    }
    val worker=new IndexingWorker(counted(f,active),embedder,1,30,100.millis,clock.now,recorded(events))
    assert(worker.once.attempt.unsafeRunSync().isLeft)
    assertEquals(calls.get(),2)
    assertEquals(events.asScala.toList,List(IndexingEvent.AttemptFailed(f.namespace,"one",1,Some(start.plusSeconds(2)),"model-http")))
    clock.advance(RetrievalUnit.RetryBase)
    assertEquals(worker.once.unsafeRunSync(),true)
    assertEquals(calls.get(),3) // NOT four: the first accepted provider response was reused.
    assertEquals(worker.once.unsafeRunSync(),false)
    assertEquals(f.index.search(query(RetrievalMode.Semantic)).total,1L)
  }
  workerCase("a short answer and a provider defect each return the job without publishing; only once exposes the defect") { f =>
    val clock = new ManualClock(start); val events = new ConcurrentLinkedQueue[IndexingEvent]()
    val defect = new IllegalStateException("private provider detail")
    val calls = new AtomicInteger()
    val provider = new EmbeddingClient {
      def documents(text: List[String]): IO[List[List[Double]]] = IO(calls.incrementAndGet()).flatMap {
        case 1 => IO.pure(Nil)
        case 2 => IO.raiseError(defect)
        case _ => IO.pure(text.map(_ => vector))
      }
      def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("not a query"))
    }
    f.index.put(source("one", "alpha", Set("reader")))
    val worker = new IndexingWorker(f.index.store, provider, 1, 30, 100.millis, clock.now, recorded(events))
    val second = start.plusNanos(RetrievalUnit.retryDelay(1).toNanos)
    val third = second.plusNanos(RetrievalUnit.retryDelay(2).toNanos)
    assertEquals(worker.once.attempt.unsafeRunSync().left.map(refusal), Left("model-output"))
    clock.advance(RetrievalUnit.retryDelay(1))
    assertEquals(worker.once.attempt.unsafeRunSync(), Left(defect))
    assertEquals(events.asScala.toList, List(
      IndexingEvent.AttemptFailed(f.namespace, "one", 1, Some(second), "model-output"),
      IndexingEvent.AttemptFailed(f.namespace, "one", 2, Some(third), "internal")))
    assertEquals(f.index.search(query(RetrievalMode.Semantic)).hits, Nil)
    clock.advance(RetrievalUnit.retryDelay(2))
    assert(worker.once.unsafeRunSync())
    assertEquals(f.index.search(query(RetrievalMode.Semantic)).hits.map(_.id), List("one"))
  }
  workerCase("Blackbox-GoodCommunication: cancellation requeues work without losing accepted batches") { f =>
    val active=new AtomicInteger(); val calls=new AtomicInteger()
    val clock=new ManualClock(start); val events=new ConcurrentLinkedQueue[IndexingEvent]()
    f.index.put(source("one","alpha",Set("reader")).copy(chunks=List(InputChunk("a","alpha first",provenance),InputChunk("b","alpha second",provenance))))
    (for {
      second <- Deferred[IO,Unit]
      embedder = new EmbeddingClient {
        def documents(text: List[String]): IO[List[List[Double]]] = IO(assertEquals(active.get(),0)) *> IO(calls.incrementAndGet()).flatMap {
          case 2 => second.complete(()).void *> IO.never
          case _ => IO.pure(List(List(1.0,0.0,0.0)))
        }
        def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("not a query"))
      }
      worker = new IndexingWorker(counted(f,active),embedder,1,30,100.millis,clock.now,recorded(events))
      fiber <- worker.once.start
      _ <- second.get
      _ <- fiber.cancel
      _ <- IO(clock.advance(RetrievalUnit.RetryBase))
      _ <- worker.once
      _ <- IO { assertEquals(calls.get(),3); assertEquals(f.index.search(query(RetrievalMode.Semantic)).total,1L) }
    } yield ()).timeout(10.seconds).unsafeRunSync()
    assertEquals(events.asScala.toList.collect { case e: IndexingEvent.AttemptFailed => e.code },List("cancelled"))
  }
  workerCase("Blackbox-GoodCommunication: heartbeat keeps a finite lease alive across a slow controlled model call") { f =>
    val active=new AtomicInteger()
    f.index.put(source("one","alpha",Set("reader")))
    val embedder=new EmbeddingClient {
      def documents(text: List[String]): IO[List[List[Double]]] = IO(assertEquals(active.get(),0)) *> IO.sleep(4.seconds).as(List(List(1.0,0.0,0.0)))
      def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("not a query"))
    }
    val worker=new IndexingWorker(counted(f,active),embedder,1,3,100.millis,IO.realTimeInstant,_ => IO.unit)
    assertEquals(worker.once.timeout(10.seconds).unsafeRunSync(),true)
    assertEquals(f.index.search(query(RetrievalMode.Semantic)).total,1L)
  }
  List(false,true).foreach { unknown =>
    workerCase(s"a heartbeat after publication cannot replace the delayed publication result (unknown outcome: $unknown)") { f =>
      val calls=new AtomicInteger(); val events=new ConcurrentLinkedQueue[IndexingEvent]()
      f.index.put(source("one","alpha",Set("reader")))
      // A three-second lease gives a heartbeat every second. Hold only the receipt, not the commit.
      val store=new FailingStore(f.index.store,IO.sleep(2.seconds))
      if(unknown) store.failNext(IndexCall.Publish,StorageFailureClass.OutcomeUnknown,FailurePoint.AfterCommit)
      val worker=new IndexingWorker(store,counting(calls),1,3,100.millis,IO.realTimeInstant,recorded(events))
      val answer=worker.once.attempt.unsafeRunSync()
      assertEquals(f.index.search(query(RetrievalMode.Semantic)).hits.map(_.id),List("one"))
      assertEquals(calls.get(),1)
      if(unknown) {
        assertEquals(answer,Left(StorageFailure(StorageFailureClass.OutcomeUnknown,None)))
        assertEquals(events.asScala.toList,List(IndexingEvent.AttemptFailed(f.namespace,"one",1,None,"outcome-unknown")))
      } else {
        assertEquals(answer,Right(true))
        assertEquals(events.asScala.toList,Nil)
      }
    }
  }
  workerCase("a stale heartbeat cancels a provider still working on a removed source") { f =>
    val events=new ConcurrentLinkedQueue[IndexingEvent]()
    f.index.put(source("one","alpha",Set("reader")))
    (for {
      cancelled <- Deferred[IO,Unit]
      provider = new EmbeddingClient {
        def documents(text: List[String]): IO[List[List[Double]]] =
          (f.index.store.unit(_.remove("one")) *> IO.never).onCancel(cancelled.complete(()).void)
        def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("not a query"))
      }
      worker = new IndexingWorker(f.index.store,provider,1,3,100.millis,IO.realTimeInstant,recorded(events))
      answer <- worker.once.attempt
      stopped <- cancelled.tryGet
      _ <- IO {
        assertEquals(answer.left.map(refusal),Left("stale-claim"))
        assertEquals(stopped,Some(()))
        assertEquals(events.asScala.toList,List(IndexingEvent.AttemptFailed(f.namespace,"one",1,None,"stale-claim")))
      }
    } yield ()).timeout(10.seconds).unsafeRunSync()
  }
  workerCase("a heartbeat failure during embedding cancels the call and returns the job") { f =>
    val events=new ConcurrentLinkedQueue[IndexingEvent]()
    f.index.put(source("one","alpha",Set("reader")))
    val store=new FailingStore(f.index.store)
    (for {
      cancelled <- Deferred[IO,Unit]
      provider = new EmbeddingClient {
        def documents(text: List[String]): IO[List[List[Double]]] =
          (IO(store.failNext(IndexCall.Renew,StorageFailureClass.UnitTooLarge,FailurePoint.Refused)) *> IO.never).onCancel(cancelled.complete(()).void)
        def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("not a query"))
      }
      worker = new IndexingWorker(store,provider,1,3,100.millis,IO.pure(start),recorded(events))
      answer <- worker.once.attempt
      stopped <- cancelled.tryGet
      _ <- IO {
        assertEquals(answer,Left(StorageFailure(StorageFailureClass.UnitTooLarge,None)))
        assertEquals(stopped,Some(()))
        assertEquals(events.asScala.toList,List(IndexingEvent.AttemptFailed(f.namespace,"one",1,Some(start.plusSeconds(2)),"unit-too-large")))
        assertEquals(f.index.search(query(RetrievalMode.Semantic)).total,0L)
      }
    } yield ()).timeout(10.seconds).unsafeRunSync()
  }
  workerCase("R1: five failed embeddings, then a recovered embedder: the job backs off, is never terminal, and publishes") { f =>
    val calls=new AtomicInteger()
    val clock=new ManualClock(start); val events=new ConcurrentLinkedQueue[IndexingEvent]()
    f.index.put(source("one","alpha",Set("reader")))
    val embedder=new EmbeddingClient {
      def documents(text: List[String]): IO[List[List[Double]]] = IO(calls.incrementAndGet()).flatMap { n =>
        if(n<=5) IO.raiseError(RetrievalError("model-http","controlled fixture outage")) else IO.pure(List(List(1.0,0.0,0.0)))
      }
      def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("not a query"))
    }
    val worker=new IndexingWorker(counted(f,new AtomicInteger()),embedder,1,30,100.millis,clock.now,recorded(events))
    (1 to 5).foreach { attempt =>
      assert(worker.once.attempt.unsafeRunSync().isLeft)
      assertEquals(worker.once.unsafeRunSync(),false) // not due before its back-off
      clock.advance(RetrievalUnit.retryDelay(attempt))
    }
    assertEquals(worker.once.unsafeRunSync(),true)
    val page=f.index.search(query(RetrievalMode.Semantic))
    assertEquals((page.hits.map(_.id),page.pending),(List("one"),0L))
    assertEquals(events.asScala.toList.collect { case IndexingEvent.AttemptFailed(_,source,attempt,Some(_),code) => (source,attempt,code) },(1 to 5).toList.map(n => ("one",n,"model-http")))
  }
  workerCase("K1: the worker processes queued sources back to back; pollInterval only applies when idle or after a failure") { f =>
    val calls=new AtomicInteger()
    f.index.put(source("one","alpha",Set("reader"))); f.index.put(source("two","alpha",Set("reader")))
    (for {
      second <- Deferred[IO,Unit]
      embedder = new EmbeddingClient {
        def documents(text: List[String]): IO[List[List[Double]]] = IO(calls.incrementAndGet()).flatMap {
          case 1 => IO.pure(List(List(1.0,0.0,0.0)))
          case _ => second.complete(()) *> IO.never
        }
        def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("not a query"))
      }
      worker = new IndexingWorker(counted(f,new AtomicInteger()),embedder,1,30,1.hour,IO.realTimeInstant,_ => IO.unit)
      _ <- IO.race(worker.run,second.get).timeout(20.seconds)
    } yield ()).unsafeRunSync()
    val page=f.index.search(query(RetrievalMode.Semantic))
    assertEquals((page.hits.map(_.id),page.pending),(List("one"),1L))
  }
  /** An embedder that answers every chunk with the fixtures' vector and counts its calls. */
  private def counting(calls: AtomicInteger): EmbeddingClient = new EmbeddingClient {
    def documents(text: List[String]): IO[List[List[Double]]] = IO { calls.incrementAndGet(); text.map(_ => vector) }
    def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("worker must not embed queries"))
  }
  private val twoChunks=List(InputChunk("a","alpha first",provenance),InputChunk("b","alpha second",provenance))
  // Every class but the refusal for another writer, which costs a job nothing (the cases below).
  StorageFailureClass.values.filterNot(_==StorageFailureClass.ConflictWithWriter).foreach { failureClass =>
    workerCase(s"Blackbox-GoodCommunication: a step the store refuses as ${failureClass.code} ends the attempt under that code: nothing of the step exists, the job is returned with its back-off and the next attempt makes the step again") { f =>
      val calls=new AtomicInteger(); val clock=new ManualClock(start); val events=new ConcurrentLinkedQueue[IndexingEvent]()
      f.index.put(source("one","alpha",Set("reader")).copy(chunks=twoChunks))
      val store=new FailingStore(f.index.store)
      val worker=new IndexingWorker(store,counting(calls),1,30,100.millis,clock.now,recorded(events))
      store.failNext(IndexCall.Accept,failureClass,FailurePoint.Refused)
      assertEquals(worker.once.attempt.unsafeRunSync(),Left(StorageFailure(failureClass,None)))
      assertEquals(calls.get(),1)
      assertEquals(events.asScala.toList,List(IndexingEvent.AttemptFailed(f.namespace,"one",1,Some(start.plusSeconds(2)),failureClass.code)))
      assertEquals(worker.once.unsafeRunSync(),false) // not due before its back-off
      clock.advance(RetrievalUnit.RetryBase)
      assertEquals(worker.once.unsafeRunSync(),true)
      assertEquals(calls.get(),3) // the refused batch was sent again: the store kept nothing of the refused unit
      assertEquals(f.index.search(query(RetrievalMode.Semantic)).total,1L)
      assertEquals(events.size,1)
    }
  }
  workerCase("Blackbox-GoodCommunication: a step the store refuses because another writer committed first is made again within the attempt: the job is charged no attempt and no back-off, and the batch of a refused acceptance is not sent again") { f =>
    val calls=new AtomicInteger(); val clock=new ManualClock(start); val events=new ConcurrentLinkedQueue[IndexingEvent]()
    f.index.put(source("one","alpha",Set("reader")).copy(chunks=twoChunks))
    val store=new FailingStore(f.index.store)
    // The second call of the embedder fails: the one failure that is the job's own.
    val embedder=new EmbeddingClient {
      def documents(text: List[String]): IO[List[List[Double]]] = IO(calls.incrementAndGet()).flatMap { n =>
        if(n==2) IO.raiseError(RetrievalError("model-http","controlled fixture outage")) else IO.pure(text.map(_ => vector))
      }
      def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("worker must not embed queries"))
    }
    val worker=new IndexingWorker(store,embedder,1,30,100.millis,clock.now,recorded(events))
    val repeated=IndexingEvent.UnitRepeated(f.namespace,"one",_,"conflict-with-writer")
    // The acceptance of the first batch is refused twice. It is made again with the vectors in hand, and the attempt goes
    // on to the second batch, whose embedding fails: that failure finds the job in its first attempt, with the first back-off.
    store.refuse(IndexCall.Accept,StorageFailureClass.ConflictWithWriter,_<=2,_ => ())
    assertEquals(worker.once.attempt.unsafeRunSync().left.map(refusal),Left("model-http"))
    assertEquals(calls.get(),2)
    assertEquals(events.asScala.toList,List(repeated(1),repeated(1),IndexingEvent.AttemptFailed(f.namespace,"one",1,Some(start.plusSeconds(2)),"model-http")))
    assertEquals(worker.once.unsafeRunSync(),false) // not due before the back-off of its first attempt
    clock.advance(RetrievalUnit.RetryBase)
    // The second attempt does not send the first batch again: its acceptance took effect when it was made again. The
    // publication is refused once and made again.
    store.failNext(IndexCall.Publish,StorageFailureClass.ConflictWithWriter,FailurePoint.Refused)
    assertEquals(worker.once.unsafeRunSync(),true)
    assertEquals(calls.get(),3)
    assertEquals(f.index.search(query(RetrievalMode.Semantic)).total,1L)
    assertEquals(events.asScala.toList.drop(3),List(repeated(2)))
    assertEquals(worker.once.unsafeRunSync(),false)
  }
  workerCase("Blackbox-GoodCommunication: a renewal of the lease that the store refuses because another writer committed first is made again beside the step in progress, which goes on") { f =>
    val calls=new AtomicInteger(); val events=new ConcurrentLinkedQueue[IndexingEvent]()
    f.index.put(source("one","alpha",Set("reader")))
    val store=new FailingStore(f.index.store)
    // One call that outlasts the lease of three seconds: the job is published only if the lease was renewed meanwhile.
    val embedder=new EmbeddingClient {
      def documents(text: List[String]): IO[List[List[Double]]] = IO(calls.incrementAndGet()) *> IO.sleep(4.seconds).as(text.map(_ => vector))
      def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("not a query"))
    }
    val worker=new IndexingWorker(store,embedder,1,3,100.millis,IO.realTimeInstant,recorded(events))
    // The first try of every renewal is refused: no renewal takes effect unless it is made again.
    store.refuse(IndexCall.Renew,StorageFailureClass.ConflictWithWriter,_%2==1,_ => ())
    assertEquals(worker.once.timeout(10.seconds).unsafeRunSync(),true)
    assertEquals(calls.get(),1) // the call in progress was not cut and made again
    assertEquals(f.index.search(query(RetrievalMode.Semantic)).total,1L)
    val told=events.asScala.toList
    assert(told.nonEmpty && told.forall(_==IndexingEvent.UnitRepeated(f.namespace,"one",1,"conflict-with-writer")),told)
  }
  claimCase("Blackbox-GoodCommunication: a step that the store goes on refusing is made again only while the claim is current: once its lease has ended the step fails stale-claim and the attempt ends as a lost lease ends it") { f =>
    val calls=new AtomicInteger(); val clock=new ManualClock(start); val events=new ConcurrentLinkedQueue[IndexingEvent]()
    f.index.put(source("one","alpha",Set("reader")))
    val store=new FailingStore(f.index.store)
    val worker=new IndexingWorker(store,counting(calls),1,30,100.millis,clock.now,recorded(events))
    // Every acceptance is refused; after the third refusal the lease ends.
    store.refuse(IndexCall.Accept,StorageFailureClass.ConflictWithWriter,_ => true,number => if(number==3) f.endLeases())
    assertEquals(worker.once.attempt.unsafeRunSync().left.map(refusal),Left("stale-claim"))
    assertEquals(calls.get(),1)
    val repeated=IndexingEvent.UnitRepeated(f.namespace,"one",1,"conflict-with-writer")
    assertEquals(events.asScala.toList,List(repeated,repeated,repeated,IndexingEvent.AttemptFailed(f.namespace,"one",1,None,"stale-claim")))
    // Nothing of the refused acceptances was kept, and the job is claimed again as any job whose lease has ended.
    val again=f.index.claim()
    assertEquals(again.map(claim => (claim.sourceId,claim.attempt)),Some(("one",2)))
    assertEquals(f.index.unit(_.accepted(again.get,0,1)),None)
  }
  // A short pause through the worker's constructor: the production pacing is IndexingWorkerRepeatsTest's.
  private val pacing=IndexingWorker.Repeats(40.millis,3)
  /** A plan that refuses nothing: what a case arms once the store is to take every unit again. */
  private def settled(store: FailingStore,call: IndexCall): Unit = store.refuse(call,StorageFailureClass.ConflictWithWriter,_ => false,_ => ())
  workerCase("Blackbox-GoodCommunication: a step that the store goes on refusing while the claim stays current is made again a bounded number of times, after a pause each time: then the attempt ends under conflict-with-writer and the job is returned with its back-off") { f =>
    val calls=new AtomicInteger(); val refusals=new AtomicInteger(); val clock=new ManualClock(start); val events=new ConcurrentLinkedQueue[IndexingEvent]()
    f.index.put(source("one","alpha",Set("reader")))
    val store=new FailingStore(f.index.store)
    val worker=new IndexingWorker(store,counting(calls),1,30,100.millis,clock.now,recorded(events),pacing)
    store.refuse(IndexCall.Accept,StorageFailureClass.ConflictWithWriter,_ => true,_ => { refusals.incrementAndGet(); () })
    val began=System.nanoTime()
    assertEquals(worker.once.attempt.unsafeRunSync(),Left(StorageFailure(StorageFailureClass.ConflictWithWriter,None)))
    val elapsed=(System.nanoTime()-began).nanos
    // The acceptance was made once and again `limit` times, each repeat after the pause and none before it.
    assertEquals(refusals.get(),pacing.limit+1)
    assert(elapsed>=pacing.pause*pacing.limit.toLong,elapsed)
    assertEquals(calls.get(),1)
    val repeated=IndexingEvent.UnitRepeated(f.namespace,"one",1,"conflict-with-writer")
    assertEquals(events.asScala.toList,List.fill(pacing.limit)(repeated):+IndexingEvent.AttemptFailed(f.namespace,"one",1,Some(start.plusSeconds(2)),"conflict-with-writer"))
    // The job was returned, with the back-off of its first attempt; once the store takes the unit, the next attempt publishes.
    settled(store,IndexCall.Accept)
    assertEquals(worker.once.unsafeRunSync(),false)
    clock.advance(RetrievalUnit.RetryBase)
    assertEquals(worker.once.unsafeRunSync(),true)
    assertEquals(calls.get(),2)
    assertEquals(f.index.search(query(RetrievalMode.Semantic)).total,1L)
  }
  claimCase("Blackbox-GoodCommunication: the return of a job that the store goes on refusing is given up after the same bound: the event names no retry time, and the job is claimed again when its lease has ended") { f =>
    val refusals=new AtomicInteger(); val clock=new ManualClock(start); val events=new ConcurrentLinkedQueue[IndexingEvent]()
    f.index.put(source("one","alpha",Set("reader")))
    val store=new FailingStore(f.index.store)
    val outage=new EmbeddingClient {
      def documents(text: List[String]): IO[List[List[Double]]] = IO.raiseError(RetrievalError("model-http","controlled fixture outage"))
      def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("not a query"))
    }
    val worker=new IndexingWorker(store,outage,1,30,100.millis,clock.now,recorded(events),pacing)
    store.refuse(IndexCall.Fail,StorageFailureClass.ConflictWithWriter,_ => true,_ => { refusals.incrementAndGet(); () })
    val began=System.nanoTime()
    assertEquals(worker.once.attempt.unsafeRunSync().left.map(refusal),Left("model-http"))
    val elapsed=(System.nanoTime()-began).nanos
    assertEquals(refusals.get(),pacing.limit+1)
    assert(elapsed>=pacing.pause*pacing.limit.toLong,elapsed)
    val repeated=IndexingEvent.UnitRepeated(f.namespace,"one",1,"conflict-with-writer")
    assertEquals(events.asScala.toList,List.fill(pacing.limit)(repeated):+IndexingEvent.AttemptFailed(f.namespace,"one",1,None,"model-http"))
    // Nothing returned the job: no back-off makes it due, and it is claimed again as any job whose lease has ended.
    settled(store,IndexCall.Fail)
    clock.advance(RetrievalUnit.RetryCap)
    assertEquals(worker.once.unsafeRunSync(),false)
    f.endLeases()
    assertEquals(f.index.claim().map(claim => (claim.sourceId,claim.attempt)),Some(("one",2)))
  }
  claimCase("Blackbox-GoodCommunication: a claim the store refuses because another writer committed first gives the worker no job and costs the job nothing: its next claim is its first") { f =>
    val calls=new AtomicInteger(); val events=new ConcurrentLinkedQueue[IndexingEvent]()
    f.index.put(source("one","alpha",Set("reader")))
    val store=new FailingStore(f.index.store)
    val worker=new IndexingWorker(store,counting(calls),1,30,100.millis,IO.realTimeInstant,recorded(events))
    store.failNext(IndexCall.Claim,StorageFailureClass.ConflictWithWriter,FailurePoint.Refused)
    assertEquals(worker.once.attempt.unsafeRunSync(),Left(StorageFailure(StorageFailureClass.ConflictWithWriter,None)))
    assertEquals((calls.get(),events.asScala.toList),(0,List(IndexingEvent.ClaimFailed(f.namespace,"conflict-with-writer"))))
    assertEquals(f.index.claim().map(claim => (claim.sourceId,claim.attempt)),Some(("one",1)))
  }
  claimCase("Blackbox-GoodCommunication: a unit that committed although the store could not tell is not made twice: accepted vectors are not sent again, a publication stands, a claim runs out with its lease") { f =>
    val calls=new AtomicInteger(); val clock=new ManualClock(start); val events=new ConcurrentLinkedQueue[IndexingEvent]()
    val store=new FailingStore(f.index.store)
    val worker=new IndexingWorker(store,counting(calls),1,30,100.millis,clock.now,recorded(events))
    val unknown=StorageFailure(StorageFailureClass.OutcomeUnknown,None)
    def published: Set[String] = f.index.search(query(RetrievalMode.Semantic)).hits.map(_.id).toSet
    // The acceptance of the first batch commits and its unit fails: the attempt ends, and the next one does not send that batch again.
    f.index.put(source("one","alpha",Set("reader")).copy(chunks=twoChunks))
    store.failNext(IndexCall.Accept,StorageFailureClass.OutcomeUnknown,FailurePoint.AfterCommit)
    assertEquals(worker.once.attempt.unsafeRunSync(),Left(unknown))
    assertEquals(calls.get(),1)
    clock.advance(RetrievalUnit.RetryBase)
    assertEquals(worker.once.unsafeRunSync(),true)
    assertEquals((calls.get(),published),(2,Set("one")))
    // The publication commits and its unit fails: the job is complete, so `fail` returns no time and nothing is due.
    f.index.put(source("two","alpha",Set("reader")))
    store.failNext(IndexCall.Publish,StorageFailureClass.OutcomeUnknown,FailurePoint.AfterCommit)
    assertEquals(worker.once.attempt.unsafeRunSync(),Left(unknown))
    assertEquals((calls.get(),published),(3,Set("one","two")))
    assertEquals(worker.once.unsafeRunSync(),false)
    // The claim commits and its unit fails: no worker holds it, and the job is claimed again once its lease has ended.
    f.index.put(source("three","alpha",Set("reader")))
    store.failNext(IndexCall.Claim,StorageFailureClass.OutcomeUnknown,FailurePoint.AfterCommit)
    assertEquals(worker.once.attempt.unsafeRunSync(),Left(unknown))
    assertEquals(worker.once.unsafeRunSync(),false)
    f.endLeases()
    assertEquals(f.index.claim().map(claim => (claim.sourceId,claim.attempt)),Some(("three",2)))
    assertEquals(events.asScala.toList,List(
      IndexingEvent.AttemptFailed(f.namespace,"one",1,Some(start.plusSeconds(2)),"outcome-unknown"),
      IndexingEvent.AttemptFailed(f.namespace,"two",1,None,"outcome-unknown"),
      IndexingEvent.ClaimFailed(f.namespace,"outcome-unknown")))
  }
  workerCase("Blackbox-GoodCommunication: the worker's poll is the store's own claim, with the worker's lease and its clock, and no unit of work that the worker opens: a poll that finds nothing due asks the store that and nothing else, and a job is claimed by it before the worker's first unit") { f =>
    val calls=new AtomicInteger(); val clock=new ManualClock(start); val events=new ConcurrentLinkedQueue[IndexingEvent]()
    val store=f.index.store
    // The store with a record of what it was asked, in the order of the calls: here to tell the store's own claim
    // from a unit of work, so each is the inner store's own.
    val asked=new ConcurrentLinkedQueue[String]()
    val told=new RetrievalStore {
      def namespace: String = store.namespace
      def controlsIndexing: Boolean = store.controlsIndexing
      def unit[A](work: RetrievalUnit => A): IO[A] = IO(asked.add("unit")) *> store.unit(work)
      def read[A](work: RetrievalReads => A): IO[A] = IO(asked.add("read")) *> store.read(work)
      def claim(leaseSeconds: Int,now: Instant): IO[Option[WorkClaim]] = IO(asked.add(s"claim $leaseSeconds $now")) *> store.claim(leaseSeconds,now)
      def failureCode(error: Throwable): Option[String] = store.failureCode(error)
    }
    // A lease whose third, the worker's heartbeat, is longer than the case.
    val worker=new IndexingWorker(told,counting(calls),1,600,100.millis,clock.now,recorded(events))
    assertEquals(worker.once.unsafeRunSync(),false)
    assertEquals(asked.asScala.toList,List(s"claim 600 $start"))
    f.index.put(source("one","alpha",Set("reader")))
    clock.advance(1.second)
    asked.clear()
    assertEquals(worker.once.unsafeRunSync(),true)
    // The claim, then the units of the job: whether the batch was accepted before, its acceptance, the publication.
    assertEquals(asked.asScala.toList,List(s"claim 600 ${start.plusSeconds(1)}","read","unit","unit"))
    assertEquals((calls.get(),events.asScala.toList,f.index.search(query(RetrievalMode.Semantic)).hits.map(_.id)),(1,Nil,List("one")))
  }
}
