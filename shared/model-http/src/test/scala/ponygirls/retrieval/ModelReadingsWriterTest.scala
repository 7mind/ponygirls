package ponygirls.retrieval

import cats.effect.{Deferred,IO,Ref}
import cats.effect.std.Queue
import distage.{Activation,ModuleDef}
import distage.StandardAxis.Repo
import izumi.distage.testkit.model.TestConfig
import ponygirls.testkit.{BackendSpec,CatsFixture}
import cats.syntax.all.*
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.{AtomicBoolean,AtomicLong,AtomicReference}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** The writer loop against a wall clock, a monotonic clock and a sleep that the case moves: no case waits for a
  * minute, and a pass is made when the case lets the loop's sleep end. */
private[retrieval] object WriterLoop {
  import ModelReadingsWriter.*
  val writer="W"*22
  /** The two deadlines of the loop are of one length, and no case lets the loop sleep that long to a boundary: a
    * sleep of that length is a deadline's. */
  private val Deadline: FiniteDuration = ProbeDeadline

  final class Moved extends MonotonicNanos {
    private val nanos=new AtomicLong(7000000000L)
    private val broken = new AtomicBoolean(false)
    def failNext(): Unit = broken.set(true)
    def read(): Long = if (broken.getAndSet(false)) throw new IllegalStateException("private clock detail") else nanos.get
    def pass(time: FiniteDuration): Unit = { nanos.addAndGet(time.toNanos); () }
  }
  /** What the store does with a unit of work that writes. */
  enum Fate {
    case Works
    /** The unit fails and nothing of it exists. */
    case Fails(error: Throwable)
    /** The unit commits, and its caller is told that it failed. */
    case CommitsThenFails(error: Throwable)
    /** The unit never ends. */
    case Hangs
  }
  /** A store over `inner` whose units the case scripts and whose calls it keeps. `refusing`: the calls of the port,
    * by their names, that throw inside their unit, which then leaves nothing. */
  final class Scripted(val inner: ModelReadingsStore) extends ModelReadingsStore {
    val fate=new AtomicReference[Fate](Fate.Works)
    val refusing=new AtomicReference[Map[String,Throwable]](Map.empty)
    /** The units of work that were asked for, whatever became of them. */
    val asked=new AtomicLong
    private val ended=new ConcurrentLinkedQueue[Vector[String]]()
    /** The calls of every unit that ran, in the order the units ended; a unit that the store failed before it ran
      * is `failed`. */
    def units: Vector[Vector[String]] = ended.asScala.toVector
    def calls(name: String): Vector[String] = units.flatten.filter(_.startsWith(name+" "))
    private final class Logged(view: ModelReadings,made: collection.mutable.Buffer[String]) extends ModelReadings {
      private def call[A](name: String,detail: String)(run: => A): A = { made+=s"$name $detail"; refusing.get.get(name).foreach(throw _); run }
      def record(writer: String,minute: Long,readings: List[Reading]): Unit = call("record",minute.toString)(view.record(writer,minute,readings))
      def recordIndex(adoption: AdoptionKey,minute: Long,index: IndexState): Unit = call("recordIndex",s"$minute ${index.embedded}")(view.recordIndex(adoption,minute,index))
      def lastIndex(of: List[AdoptionKey]): List[AdoptionReading] = view.lastIndex(of)
      def settle(hour: Long): Unit = call("settle",hour.toString)(view.settle(hour))
      def expireMinutes(before: Long): Boolean = call("expireMinutes",before.toString)(view.expireMinutes(before))
      def expireHours(before: Long): Boolean = call("expireHours",before.toString)(view.expireHours(before))
      def read(from: Long,until: Long,step: Int): List[Point] = view.read(from,until,step)
      def readHours(from: Long,until: Long,step: Int): List[Point] = view.readHours(from,until,step)
    }
    private def ran[A](work: ModelReadings => A): IO[A] = IO.defer {
      val made=collection.mutable.Buffer.empty[String]
      inner.unit(view => work(new Logged(view,made))).guarantee(IO { ended.add(made.toVector); () })
    }
    def unit[A](work: ModelReadings => A): IO[A] = IO { asked.incrementAndGet(); fate.get }.flatMap {
      case Fate.Works => ran(work)
      case Fate.Fails(error) => IO { ended.add(Vector("failed")); () } *> IO.raiseError(error)
      case Fate.CommitsThenFails(error) => ran(work) *> IO.raiseError(error)
      case Fate.Hangs => IO.never
    }
    def read[A](deadline: FiniteDuration)(work: ModelHistory => A): IO[A] = inner.read(deadline)(work)
    def failureCode(error: Throwable): Option[String] = inner.failureCode(error)
  }
  /** Deadline for a read of the store; the in-memory implementation has no statement to bound. */
  private val Read: FiniteDuration = 1.second

  /** A loop that runs, and what moves it. */
  final class Loop(val recorder: ModelRecorder,monotonic: Moved,val store: Scripted,now: Ref[IO,Instant],
    boundaries: Queue[IO,(FiniteDuration,Deferred[IO,Unit])],val deadlines: Queue[IO,Deferred[IO,Unit]],lines: Ref[IO,Vector[String]],
    parked: Ref[IO,Option[(FiniteDuration,Deferred[IO,Unit])]],val ended: Deferred[IO,String]) {
    val clock: IO[Instant] = now.get
    def sleep(time: FiniteDuration): IO[Unit] = Deferred[IO,Unit].flatMap(wake => (if(time==Deadline) deadlines.offer(wake) else boundaries.offer(time->wake)) *> wake.get)
    def report(line: String): IO[Unit] = lines.update(_:+line)
    def told: IO[Vector[String]] = lines.get
    def failNextRecorderRead: IO[Unit] = IO(monotonic.failNext())
    /** Waits until the loop sleeps to a boundary: what it did before that is done. Answers how long it asked for.
      * A loop that ended instead fails the case at once: no case waits for a loop that is gone. */
    def asleep: IO[FiniteDuration] = parked.get.flatMap {
      case Some((time,_)) => IO.pure(time)
      case None => IO.race(ended.get,boundaries.take).flatMap {
        case Left(how) => IO.raiseError(new IllegalStateException(s"the loop ended: $how"))
        case Right(entry) => parked.set(Some(entry)).as(entry._1)
      }
    }
    /** Moves the clocks without waking the loop. */
    def move(wall: FiniteDuration,passed: FiniteDuration): IO[Unit] = now.update(_.plusNanos(wall.toNanos)) *> IO(monotonic.pass(passed))
    /** Moves the wall clock by `wall` and the monotonic one by `passed`, and ends the loop's sleep. */
    def rouse(wall: FiniteDuration,passed: FiniteDuration): IO[Unit] = asleep *> parked.getAndSet(None).flatMap {
      case Some((_,waker)) => move(wall,passed) *> waker.complete(()).void
      case None => IO.raiseError(new IllegalStateException("the loop is not asleep"))
    }
    /** Ends the loop's sleep `time` later, and waits until it sleeps again. */
    def wake(time: FiniteDuration): IO[FiniteDuration] = rouse(time,time) *> asleep
    /** The time the loop asked to sleep passes: it is at its boundary, and makes what it makes there. */
    def minute: IO[Unit] = asleep.flatMap(wake).void
    /** The deadlines that were asked for so far are forgotten: the next one taken is of what happens next. */
    def forgetDeadlines: IO[Unit] = deadlines.tryTake.flatMap(taken => if(taken.nonEmpty) forgetDeadlines else IO.unit)
    /** A completed query call through the recorder. */
    def call: IO[Unit] = recorder.embedding.call(EmbeddingPurpose.Query).flatMap(marks => marks.queued *> marks.started *> marks.ended(EmbeddingCallEnd.Completed(1,9,None)))
    def minutes(from: Long,until: Long): IO[List[Point]] = store.inner.read(Read)(_.read(from,until,1))
    def hours(from: Long,until: Long): IO[List[Point]] = store.inner.read(Read)(_.readHours(from,until,1))
    def lastIndex(of: AdoptionKey*): IO[List[AdoptionReading]] = store.inner.read(Read)(_.lastIndex(of.toList))
    /** The minutes of `from` to `until` that have a stored reading. */
    def stored(from: Long,until: Long): IO[List[Long]] = minutes(from,until).map(_.map(_.start).distinct)
  }
  def running[A](at: Instant,under: Option[AdoptionKey],probe: IndexProbe,inner: ModelReadingsStore,report: Option[String => IO[Unit]])(prepared: ModelReadingsStore => IO[Unit])(body: Loop => IO[A]): IO[A] = for {
    now <- Ref.of[IO,Instant](at)
    boundaries <- Queue.unbounded[IO,(FiniteDuration,Deferred[IO,Unit])]
    deadlines <- Queue.unbounded[IO,Deferred[IO,Unit]]
    lines <- Ref.of[IO,Vector[String]](Vector.empty)
    parked <- Ref.of[IO,Option[(FiniteDuration,Deferred[IO,Unit])]](None)
    ended <- Deferred[IO,String]
    _ <- prepared(inner)
    monotonic=new Moved
    loop=new Loop(new ModelRecorder(monotonic),monotonic,new Scripted(inner),now,boundaries,deadlines,lines,parked,ended)
    result <- new ModelReadingsWriter(loop.recorder,loop.store,writer,under,probe,loop.clock,loop.sleep,report.getOrElse(loop.report)).run
      .guaranteeCase(outcome => ended.complete(outcome.fold("cancelled",error => s"failed with ${error.getClass.getSimpleName}",_ => "returned")).void)
      .background.use(_ => IO.defer(body(loop)).guarantee(IO(loop.store.fate.set(Fate.Works))))
  } yield result
}

private[retrieval] trait WriterStores {
  def open(namespace: String,expiryPart: Int): ModelReadingsStore
}
private[retrieval] final class MemoryWriterStores extends WriterStores {
  def open(namespace: String,expiryPart: Int): ModelReadingsStore =
    ModelReadingsStore.memory(new MemoryModelReadings(namespace,new MemoryModelReadings.Rows,expiryPart))
}

final class ModelReadingsWriterTest extends ModelReadingsWriterContract {
  protected def repo = Repo.Dummy
  protected def isolatedMinutesPerCall(part: Int): Int = part
}

abstract class ModelReadingsWriterContract extends BackendSpec {
  import ModelReadingsWriter.*
  import WriterLoop.*
  import Aggregate.{Count,Covered,Level}
  private val caseBound=60.seconds
  protected def repo: Repo.AxisChoiceDef
  /** Memory expires stored keys; a time range of the same width reaches only one isolated minute on PostgreSQL. */
  protected def isolatedMinutesPerCall(part: Int): Int
  override protected def config: TestConfig = {
    val base=super.config
    base.copy(activation=base.activation ++ Activation(Repo -> repo),moduleOverrides=base.moduleOverrides ++ new ModuleDef {
      make[WriterStores].tagged(Repo.Dummy).from[MemoryWriterStores]
    })
  }
  private def writerCase(name: String)(body: WriterStores ?=> IO[Unit]): Unit = name in {
    (stores: WriterStores,cats: CatsFixture) => cats.run(IO.defer(body(using stores)).timeout(caseBound))
  }
  private val other="A"*22
  /** The adoption the loops of the cases run under, and another one. */
  private val adoption=AdoptionKey("a"*64,Instant.parse("2026-11-02T03:04:05.123456Z"))
  private val earlier=AdoptionKey("b"*64,Instant.parse("2026-10-01T00:00:00Z"))
  private val unknown=StorageFailure(StorageFailureClass.OutcomeUnknown,None)
  private def minuteAt(text: String): Long = Instant.parse(text).getEpochSecond/60
  private def hourAt(text: String): Long = minuteAt(text)/60
  private def probing(answer: IO[Option[IndexState]]): IndexProbe = new IndexProbe { def state: IO[Option[IndexState]] = answer }
  private val index=IndexState(412,400,9,3)
  private val indexed=List(Point(0,Series.IndexSources,Level(412,412)),Point(0,Series.IndexEmbedded,Level(400,400)),Point(0,Series.IndexPending,Level(9,9)),Point(0,Series.IndexFailed,Level(3,3)))
  private def queries(measure: CallMeasure): Series = Series.call(ModelPair.Queries,measure).get
  /** The points of a minute in which one query call was made and none waited. */
  private def called(minute: Long,calls: Int): List[Point] = List(
    Point(minute,queries(CallMeasure.Completed),Count(calls)),Point(minute,queries(CallMeasure.Texts),Count(calls)),Point(minute,queries(CallMeasure.Bytes),Count(9L*calls)),
    Point(minute,queries(CallMeasure.InFlightMax),Aggregate.Peak(1)),Point(minute,queries(CallMeasure.EndedMax),Aggregate.Peak(calls)),Point(minute,queries(CallMeasure.Wait),Aggregate.Spread(calls,0,Vector(calls.toLong))),
    Point(minute,queries(CallMeasure.Request),Aggregate.Spread(calls,0,Vector(calls.toLong))),Point(minute,queries(CallMeasure.Total),Aggregate.Spread(calls,0,Vector(calls.toLong))),
    Point(minute,Series.ended(ModelRole.Embedding),Aggregate.Peak(calls)))
  private def present(minute: Long,seconds: Long): Point = Point(minute,Series.RecorderMinute,Covered(1,seconds))

  /** Runs `body` beside a loop that began at `at` over a store that `prepared` filled; the loop is cancelled
    * at the end, over a store that works. */
  private def looping[A](at: String,probe: IndexProbe,expiryPart: Int,report: Option[String => IO[Unit]])(prepared: ModelReadingsStore => IO[Unit])(body: Loop => IO[A])(using WriterStores): IO[A] =
    loopingUnder(at,Some(adoption),probe,expiryPart,report)(prepared)(body)
  private def loopingUnder[A](at: String,under: Option[AdoptionKey],probe: IndexProbe,expiryPart: Int,report: Option[String => IO[Unit]])(prepared: ModelReadingsStore => IO[Unit])(body: Loop => IO[A])(using stores: WriterStores): IO[A] =
    running(Instant.parse(at),under,probe,stores.open("controlled-"+java.util.UUID.randomUUID().toString,expiryPart),report)(prepared)(body)
  private def loopAt[A](at: String)(body: Loop => IO[A])(using WriterStores): IO[A] = looping(at,probing(IO.pure(Some(index))),1000,None)(_ => IO.unit)(body)

  "Writer: the production values: a minute's interval, a backlog of ten minutes, hours settled eleven minutes after their end, deadlines of five seconds, minutes kept two days and hours thirty, twenty calls of an expiry a pass" in { (cats: CatsFixture) => cats.run(IO {
    assertEquals(ProbeDeadline,StopDeadline)
    assertEquals(Interval,1.minute)
    assertEquals(MaxBacklogMinutes,10)
    assertEquals(SettleLateness,11.minutes)
    assertEquals((ProbeDeadline,StopDeadline),(5.seconds,5.seconds))
    assertEquals((MinutesKeptDays,HoursKeptDays,ExpiryStepsAPass),(2,30,20))
    val at=Instant.parse("2026-12-05T14:07:00Z")
    assertEquals(untilBoundary(at),1.minute)
    assertEquals(untilBoundary(at.plusNanos(1)),1.minute-1.nano)
    assertEquals(untilBoundary(at.plusSeconds(59).plusNanos(999999999)),1.nano)
    // Each bound is the start of the UTC day that many days back, whatever the time of the day.
    List("2026-12-05T00:00:00Z","2026-12-05T14:07:00Z","2026-12-05T23:59:59.999999999Z").map(Instant.parse).foreach { now =>
      assertEquals(minutesBound(now),minuteAt("2026-12-03T00:00:00Z"))
      assertEquals(hoursBound(now),hourAt("2026-11-05T00:00:00Z"))
    }
    assertEquals(minutesBound(Instant.EPOCH),ModelReadings.FirstMinute)
    assertEquals(hoursBound(Instant.EPOCH),ModelReadings.FirstHour)
  }.timeout(caseBound)) }
  writerCase("Writer: a writer's id is 22 characters of base64url: the loop refuses another as config, and a drawn one is of the form and its own") {
    val recorder=new ModelRecorder(new Moved)
    val store=summon[WriterStores].open("controlled",1)
    List("","W"*21,"W"*23,"W"*21+"=").foreach { id =>
      assertEquals(intercept[RetrievalError](new ModelReadingsWriter(recorder,store,id,None,IndexProbe.none,IO.realTimeInstant,time => IO.sleep(time),_ => IO.unit)).code,"config",id)
    }
    // And the adoption it runs under is a key as a ledger gives one, or none.
    List(AdoptionKey("a"*63,adoption.adoptedAt),AdoptionKey("a"*64,adoption.adoptedAt.plusNanos(1))).foreach { key =>
      assertEquals(intercept[RetrievalError](new ModelReadingsWriter(recorder,store,writer,Some(key),IndexProbe.none,IO.realTimeInstant,time => IO.sleep(time),_ => IO.unit)).code,"config",key.toString)
    }
    drawWriter.replicateA(64).map { drawn =>
      assert(drawn.forall(ModelReadings.isWriter),drawn)
      assertEquals(drawn.distinct.size,64)
    }
  }
  writerCase("Writer: nothing is written before the minute boundary, also when the loop is woken early; at the boundary the minute that ended is written in one unit of work with every reading of it") {
    loopAt("2026-12-05T10:20:30Z") { loop => for {
      asked <- loop.asleep
      _ <- IO(assertEquals(asked,30.seconds))
      _ <- loop.call
      _ <- IO(assertEquals(loop.store.calls("record"),Vector.empty))
      // Woken twenty seconds before its boundary: it sleeps again, for what is left, and has written nothing.
      left <- loop.wake(10.seconds)
      _ <- IO(assertEquals((left,loop.store.calls("record")),(20.seconds,Vector.empty[String])))
      before <- IO(loop.store.units.size)
      next <- loop.wake(20.seconds)
      first=minuteAt("2026-12-05T10:20:00Z")
      _ <- IO {
        assertEquals(next,1.minute)
        // One unit recorded: the minute's readings, and the index's state under the adoption.
        assertEquals(loop.store.units.drop(before).filter(_.exists(_.startsWith("record"))),Vector(Vector(s"record $first",s"recordIndex $first 400")))
      }
      _ <- loop.minutes(first-1,first+2).map(assertEquals(_,called(first,1)++indexed.map(_.copy(start=first)):+present(first,30)))
      // A minute without a call has the index's state and the recorder's presence, and nothing else: no calls, and no gap.
      _ <- loop.minute
      _ <- loop.minutes(first+1,first+2).map(assertEquals(_,indexed.map(_.copy(start=first+1)):+present(first+1,60)))
      _ <- IO(assertEquals(loop.store.calls("record"),Vector(s"record $first",s"record ${first+1}")))
      _ <- loop.told.map(assertEquals(_,Vector.empty))
    } yield () }
  }
  writerCase("Writer: if the recorder clock fails before a drain, the next pass still writes the calls and their whole elapsed interval") {
    loopAt("2026-12-05T10:20:30Z") { loop =>
      val first = minuteAt("2026-12-05T10:20:00Z")
      for {
        _ <- loop.call *> loop.failNextRecorderRead *> loop.minute
        _ <- loop.stored(first, first + 1).map(assertEquals(_, Nil))
        _ <- loop.minute
        _ <- loop.minutes(first, first + 2).map(assertEquals(_, called(first + 1, 1) ++ indexed.map(_.copy(start = first + 1)) :+ present(first + 1, 90)))
        _ <- loop.told.map(lines => assert(lines.size == 1 && !lines.head.contains("private clock detail")))
      } yield ()
    }
  }
  writerCase("Writer: a probe that fails, answers numbers outside their bounds, or gives nothing leaves the minute its other readings and no reading of the index; a failure is told by its code") {
    val answers=new AtomicReference[IO[Option[IndexState]]](IO.raiseError(RetrievalError("unavailable","controlled text of a failure")))
    looping("2026-12-05T10:20:30Z",probing(IO.defer(answers.get)),1000,None)(_ => IO.unit) { loop =>
      val first=minuteAt("2026-12-05T10:20:00Z")
      for {
        _ <- loop.call *> loop.minute
        _ <- IO(answers.set(IO.raiseError(new IllegalStateException("controlled text of a failure")))) *> loop.minute
        _ <- IO(answers.set(IO.raiseError(unknown))) *> loop.minute
        _ <- IO(answers.set(IO.pure(Some(IndexState(1,-1,0,0))))) *> loop.minute
        _ <- IO(answers.set(IO.pure(Some(IndexState(ModelReadings.MaxValue+1,0,0,0))))) *> loop.minute
        _ <- IO(answers.set(IO.pure(None))) *> loop.minute
        _ <- IO(answers.set(IO.pure(Some(index)))) *> loop.minute
        _ <- loop.minutes(first,first+7).map(assertEquals(_,called(first,1)++List(present(first,30))++(1 to 5).toList.map(n => present(first+n,60))++indexed.map(_.copy(start=first+6)):+present(first+6,60)))
        _ <- loop.told.map(assertEquals(_,Vector("model readings: index probe failed code=unavailable","model readings: index probe failed code=internal",
          "model readings: index probe failed code=outcome-unknown","model readings: index probe failed code=out-of-bounds","model readings: index probe failed code=out-of-bounds")))
      } yield ()
    }
  }
  writerCase("Writer: a probe that throws where it is to give its effect leaves the minute its other readings and no reading of the index, is told, and the loop makes its next pass") {
    val throwing=new IndexProbe { def state: IO[Option[IndexState]] = throw new IllegalStateException("controlled failure of a probe") }
    looping("2026-12-05T10:20:30Z",throwing,1000,None)(_ => IO.unit) { loop =>
      val first=minuteAt("2026-12-05T10:20:00Z")
      for {
        _ <- loop.call *> loop.minute
        _ <- loop.minute
        _ <- loop.minutes(first,first+2).map(assertEquals(_,called(first,1)++List(present(first,30),present(first+1,60))))
        _ <- loop.told.map(assertEquals(_,Vector.fill(2)("model readings: index probe failed code=internal")))
      } yield ()
    }
  }
  writerCase("Writer: a probe that is late leaves the minute its other readings and no reading of the index, once the probe's deadline has passed and not before") {
    val gate=Deferred.unsafe[IO,Unit]
    looping("2026-12-05T10:20:30Z",probing(gate.get.as(Some(index))),1000,None)(_ => IO.unit) { loop =>
      val first=minuteAt("2026-12-05T10:20:00Z")
      for {
        asked <- loop.asleep
        _ <- loop.forgetDeadlines
        _ <- loop.rouse(asked,asked)
        // The loop waits for its probe: the deadline it asked for is the probe's, and nothing is written yet.
        deadline <- loop.deadlines.take
        _ <- loop.stored(first,first+1).map(assertEquals(_,Nil))
        _ <- IO(assertEquals(loop.store.calls("record"),Vector.empty))
        _ <- deadline.complete(())
        _ <- loop.asleep
        _ <- loop.minutes(first,first+1).map(assertEquals(_,List(present(first,30))))
        _ <- loop.told.map(assertEquals(_,Vector("model readings: index probe late")))
      } yield ()
    }
  }
  writerCase("Writer: while the store takes nothing, a minute waits, at most ten of them: a newer one drops the oldest, which is told, counted and a gap; when the store works again the minutes that wait are written, the oldest first") {
    loopAt("2026-12-05T10:20:30Z") { loop =>
      val first=minuteAt("2026-12-05T10:20:00Z")
      val Failing=12
      for {
        _ <- loop.asleep
        _ <- IO(loop.store.fate.set(Fate.Fails(unknown)))
        _ <- (loop.call *> loop.minute).replicateA_(Failing)
        _ <- loop.stored(first,first+Failing+1).map(assertEquals(_,Nil))
        _ <- loop.told.map(assertEquals(_,(1 to Failing).toVector.flatMap { n =>
          val dropped=n-MaxBacklogMinutes
          (if(dropped>0) Vector(s"model readings: minute dropped waiting=10 dropped=$dropped") else Vector.empty):+s"model readings: write failed code=outcome-unknown waiting=${n.min(MaxBacklogMinutes)}"
        }))
        before <- IO(loop.store.units.size)
        _ <- IO(loop.store.fate.set(Fate.Works))
        _ <- loop.call *> loop.minute
        // The thirteenth minute is the tenth that waits: the third is dropped for it, and the ten are written in their order.
        _ <- IO(assertEquals(loop.store.units.drop(before).flatten.filter(_.startsWith("record ")),(3 to Failing).toVector.map(n => s"record ${first+n}")))
        _ <- loop.stored(first,first+Failing+1).map(assertEquals(_,(3 to Failing).toList.map(first+_)))
        _ <- loop.told.map(lines => assertEquals(lines.drop(2*Failing-MaxBacklogMinutes),Vector("model readings: minute dropped waiting=10 dropped=3")))
        // Each minute that was written holds the calls that ended in it, and its own seconds.
        _ <- loop.minutes(first+3,first+4).map(assertEquals(_,called(first+3,1)++indexed.map(_.copy(start=first+3)):+present(first+3,60)))
        // The store works: the next minute is written at its boundary, and nothing waits.
        _ <- loop.minute
        _ <- loop.stored(first+Failing+1,first+Failing+2).map(assertEquals(_,List(first+Failing+1)))
      } yield ()
    }
  }
  writerCase("Writer: a minute whose unit committed while the store said that it failed is not written twice: the next pass meets a conflict and lets it go, without a line") {
    loopAt("2026-12-05T10:20:30Z") { loop =>
      val first=minuteAt("2026-12-05T10:20:00Z")
      for {
        _ <- loop.asleep
        _ <- IO(loop.store.fate.set(Fate.CommitsThenFails(unknown)))
        _ <- loop.call *> loop.minute
        _ <- IO(loop.store.fate.set(Fate.Works))
        _ <- loop.call *> loop.minute
        _ <- IO(assertEquals(loop.store.calls("record"),Vector(s"record $first",s"record $first",s"record ${first+1}")))
        _ <- loop.minutes(first,first+2).map(assertEquals(_,called(first,1)++indexed.map(_.copy(start=first))++List(present(first,30))++called(first+1,1)++indexed.map(_.copy(start=first+1)):+present(first+1,60)))
        _ <- loop.told.map(assertEquals(_,Vector("model readings: write failed code=outcome-unknown waiting=1")))
      } yield ()
    }
  }
  writerCase("Writer: a minute that the store refuses for good is told and let go, and the loop goes on: a conflict at its first write, and readings the port calls invalid") {
    loopAt("2026-12-05T10:20:30Z") { loop =>
      val first=minuteAt("2026-12-05T10:20:00Z")
      for {
        _ <- loop.asleep
        // Another process wrote this writer's minute: no id is drawn twice, and a store that says so is believed.
        _ <- loop.store.inner.unit(_.record(writer,first,List(Reading.of(queries(CallMeasure.Completed),77))))
        _ <- loop.call *> loop.minute
        _ <- IO(loop.store.refusing.set(Map("record" -> RetrievalError("invalid","controlled refusal"))))
        _ <- loop.call *> loop.minute
        _ <- IO(loop.store.refusing.set(Map.empty))
        _ <- loop.call *> loop.minute
        _ <- loop.minutes(first,first+3).map(assertEquals(_,List(Point(first,queries(CallMeasure.Completed),Count(77)))++called(first+2,1)++indexed.map(_.copy(start=first+2)):+present(first+2,60)))
        _ <- loop.told.map(assertEquals(_,Vector("model readings: a minute of this writer was stored already","model readings: a minute was refused code=invalid")))
      } yield ()
    }
  }
  writerCase("Writer: after the clock stepped back no minute at or before the last written one is written, and what the recorder held meanwhile is in the first later minute with the seconds it covers; after a step forwards the minutes passed over are a gap") {
    loopAt("2026-12-05T10:20:30Z") { loop =>
      val first=minuteAt("2026-12-05T10:20:00Z")
      for {
        _ <- loop.call *> loop.minute
        // The loop sleeps to 10:22:00; when it wakes the clock says 10:19:00.
        _ <- loop.call
        _ <- loop.rouse(Duration.Zero-2.minutes,1.minute)
        asked <- loop.asleep
        _ <- IO(assertEquals(asked,1.minute))
        // 10:20:00 and 10:21:00: the minutes that ended there are not after the last one written.
        _ <- loop.minute *> loop.call *> loop.minute
        _ <- IO(assertEquals(loop.store.calls("record"),Vector(s"record $first")))
        // 10:22:00: the minute 10:21 is a later one, and holds the four minutes since the last drain.
        _ <- loop.minute
        _ <- IO(assertEquals(loop.store.calls("record"),Vector(s"record $first",s"record ${first+1}")))
        _ <- loop.minutes(first+1,first+2).map(assertEquals(_,called(first+1,2)++indexed.map(_.copy(start=first+1)):+present(first+1,240)))
        // The loop sleeps to 10:23:00; when it wakes the clock says 10:28:00.
        _ <- loop.call
        _ <- loop.rouse(6.minutes,1.minute) *> loop.asleep
        _ <- loop.stored(first,first+9).map(assertEquals(_,List(first,first+1,first+7)))
        _ <- loop.minutes(first+7,first+8).map(assertEquals(_,called(first+7,1)++indexed.map(_.copy(start=first+7)):+present(first+7,60)))
        _ <- loop.told.map(assertEquals(_,Vector.empty))
      } yield ()
    }
  }
  writerCase("Writer: a minute that has a reading of the index keeps it under the loop's adoption, in the minute's unit of work; a minute without one keeps nothing, and the reading of the last minute that had one stays") {
    val answers=new AtomicReference[IO[Option[IndexState]]](IO.pure(Some(index)))
    looping("2026-12-05T10:20:30Z",probing(IO.defer(answers.get)),1000,None)(_.unit(_.recordIndex(earlier,minuteAt("2026-12-01T00:00:00Z"),IndexState(9,8,1,0)))) { loop =>
      val first=minuteAt("2026-12-05T10:20:00Z")
      val before=AdoptionReading(earlier,minuteAt("2026-12-01T00:00:00Z"),IndexState(9,8,1,0))
      for {
        _ <- loop.minute
        // One unit: the minute's readings and the state under the adoption, in that order.
        _ <- IO(assertEquals(loop.store.units.filter(_.exists(_.startsWith("record"))),Vector(Vector(s"record $first",s"recordIndex $first 400"))))
        _ <- loop.lastIndex(adoption,earlier).map(assertEquals(_,List(AdoptionReading(adoption,first,index),before)))
        _ <- IO(answers.set(IO.pure(Some(index.copy(embedded=407,pending=2))))) *> loop.minute
        _ <- loop.lastIndex(adoption,earlier).map(assertEquals(_,List(AdoptionReading(adoption,first+1,index.copy(embedded=407,pending=2)),before)))
        // The probe gives nothing, then fails: the minutes are written, and nothing under the adoption.
        _ <- IO(answers.set(IO.pure(None))) *> loop.minute
        _ <- IO(answers.set(IO.raiseError(unknown))) *> loop.minute
        _ <- IO(assertEquals(loop.store.units.filter(_.exists(_.startsWith("record"))).drop(2),Vector(Vector(s"record ${first+2}"),Vector(s"record ${first+3}"))))
        _ <- loop.lastIndex(adoption,earlier).map(assertEquals(_,List(AdoptionReading(adoption,first+1,index.copy(embedded=407,pending=2)),before)))
      } yield ()
    }
  }
  writerCase("Writer: a loop without an adoption writes the index's readings of a minute and keeps nothing under an adoption; minutes that waited are kept under the adoption with the rest of their units, and a unit that fails keeps nothing") {
    loopingUnder("2026-12-05T10:20:30Z",None,probing(IO.pure(Some(index))),1000,None)(_ => IO.unit) { loop =>
      val first=minuteAt("2026-12-05T10:20:00Z")
      for {
        _ <- loop.minute
        _ <- IO(assertEquals(loop.store.units.filter(_.exists(_.startsWith("record"))),Vector(Vector(s"record $first"))))
        _ <- loop.minutes(first,first+1).map(assertEquals(_,indexed.map(_.copy(start=first)):+present(first,30)))
        _ <- loop.lastIndex(adoption).map(assertEquals(_,Nil))
      } yield ()
    } *> loopAt("2026-12-05T10:20:30Z") { loop =>
      val first=minuteAt("2026-12-05T10:20:00Z")
      for {
        _ <- loop.asleep
        // The store refuses the state under the adoption inside the unit: the minute's readings are not stored either.
        _ <- IO(loop.store.refusing.set(Map("recordIndex" -> unknown)))
        _ <- loop.minute *> loop.minute
        _ <- loop.stored(first,first+2).map(assertEquals(_,Nil))
        _ <- loop.lastIndex(adoption).map(assertEquals(_,Nil))
        _ <- IO(loop.store.refusing.set(Map.empty))
        _ <- loop.minute
        // The three minutes are written, the oldest first, each with its state: the latest minute's is the one kept.
        _ <- IO(assertEquals(loop.store.units.filter(_.forall(call => call.startsWith("record"))).takeRight(3),(0 to 2).toVector.map(n => Vector(s"record ${first+n}",s"recordIndex ${first+n} 400"))))
        _ <- loop.stored(first,first+3).map(assertEquals(_,List(first,first+1,first+2)))
        _ <- loop.lastIndex(adoption).map(assertEquals(_,List(AdoptionReading(adoption,first+2,index))))
      } yield ()
    }
  }
  writerCase("Writer: an hour is settled once eleven minutes have passed after its end and not before; a loop that starts settles the hours of the kept minutes that are due, and those alone") {
    val yesterday=minuteAt("2026-12-04T15:30:00Z"); val early=minuteAt("2026-12-05T08:10:00Z"); val last=minuteAt("2026-12-05T09:59:00Z")
    val beyond=minuteAt("2026-12-02T23:30:00Z")
    def one(n: Long): List[Reading] = List(Reading.of(queries(CallMeasure.Completed),n))
    looping("2026-12-05T10:09:30Z",IndexProbe.none,1000,None) { store =>
      store.unit { readings => readings.record(other,yesterday,one(1)); readings.record(other,early,one(2)); readings.record(other,last,one(4)); readings.record(other,beyond,one(8)) }
    } { loop =>
      def settled: IO[List[(Long,Aggregate)]] = loop.hours(hourAt("2026-12-02T00:00:00Z"),hourAt("2026-12-05T12:00:00Z")).map(_.map(point => point.start->point.held))
      val atStart=List(hourAt("2026-12-04T15:00:00Z")->Count(1),hourAt("2026-12-05T08:00:00Z")->Count(2))
      for {
        _ <- loop.asleep
        // At its start: every due hour of the kept minutes, from the day the minutes' retention begins at, in their order.
        _ <- IO(assertEquals(loop.store.calls("settle"),(hourAt("2026-12-03T00:00:00Z") to hourAt("2026-12-05T08:00:00Z")).toVector.map(hour => s"settle $hour")))
        _ <- settled.map(assertEquals(_,atStart))
        // 10:10:00: ten minutes after the end of the hour of 09:00.
        _ <- loop.minute
        _ <- settled.map(assertEquals(_,atStart))
        // 10:11:00: eleven.
        _ <- loop.minute
        _ <- settled.map(assertEquals(_,atStart:+(hourAt("2026-12-05T09:00:00Z")->Count(4))))
        _ <- IO(assertEquals(loop.store.calls("settle").drop(57),Vector(s"settle ${hourAt("2026-12-05T09:00:00Z")}")))
        // The next hour is not due for another hour: no pass settles again.
        _ <- loop.minute
        _ <- IO(assertEquals(loop.store.calls("settle").size,58))
        _ <- loop.told.map(assertEquals(_,Vector.empty))
      } yield ()
    }
  }
  writerCase("Writer: an hour is not settled while a minute of it waits in this loop, however far the clock stepped: it is settled in the pass that stored the minute, with it, or in the pass that dropped it, without it") {
    val (h9,m57)=(hourAt("2026-12-05T09:00:00Z"),minuteAt("2026-12-05T09:57:00Z"))
    def hour(loop: Loop): IO[List[Aggregate]] = loop.hours(h9,h9+1).map(_.collect { case Point(_,series,held) if series eq queries(CallMeasure.Completed) => held })
    /** 09:57 and 09:58 are stored; 09:59 is refused by the store at 10:00:00 and, the clock having stepped, at 10:12:00,
      * where the settling of the hour is due and the store would take it. */
    def stepped(loop: Loop): IO[Unit] = for {
      _ <- (loop.call *> loop.minute).replicateA_(2)
      _ <- loop.stored(m57,m57+3).map(assertEquals(_,List(m57,m57+1)))
      _ <- IO(loop.store.refusing.set(Map("record" -> unknown)))
      _ <- loop.call *> loop.minute
      _ <- loop.rouse(12.minutes,1.minute) *> loop.asleep
      _ <- IO(assertEquals(loop.store.calls("record").takeRight(1),Vector(s"record ${m57+2}")))
      _ <- hour(loop).map(assertEquals(_,Nil))
    } yield ()
    looping("2026-12-05T09:57:30Z",IndexProbe.none,1000,None)(_ => IO.unit) { loop => for {
      _ <- stepped(loop)
      _ <- IO(loop.store.refusing.set(Map.empty))
      _ <- loop.minute
      // 10:13:00: the minute 09:59 is stored, and the hour is settled with its three minutes.
      _ <- loop.stored(m57,m57+3).map(assertEquals(_,List(m57,m57+1,m57+2)))
      _ <- hour(loop).map(assertEquals(_,List(Count(3))))
    } yield () } *> looping("2026-12-05T09:57:30Z",IndexProbe.none,1000,None)(_ => IO.unit) { loop => for {
      _ <- stepped(loop)
      // Two minutes wait (09:59 and 10:11). Eight more passes fill the backlog, and the hour is still not settled.
      _ <- loop.minute.replicateA_(MaxBacklogMinutes-2)
      _ <- hour(loop).map(assertEquals(_,Nil))
      _ <- loop.told.map(lines => assertEquals(lines.filter(_.contains("dropped")),Vector.empty))
      // The next pass drops 09:59 for a newer minute: nothing of the hour waits any more, and it is settled without it.
      _ <- loop.minute
      _ <- loop.told.map(lines => assertEquals(lines.filter(_.contains("dropped")),Vector("model readings: minute dropped waiting=10 dropped=1")))
      _ <- hour(loop).map(assertEquals(_,List(Count(2))))
    } yield () }
  }
  writerCase("Writer: a settling that fails is told by its code and made again in the next pass, from the hour that failed") {
    val last=minuteAt("2026-12-05T09:59:00Z")
    looping("2026-12-05T10:10:30Z",IndexProbe.none,1000,None)(_.unit(_.record(other,last,List(Reading.of(queries(CallMeasure.Completed),4))))) { loop =>
      val hour=hourAt("2026-12-05T09:00:00Z")
      for {
        _ <- loop.asleep
        _ <- IO(loop.store.refusing.set(Map("settle" -> StorageFailure(StorageFailureClass.ConflictWithWriter,None))))
        _ <- loop.minute
        _ <- loop.hours(hour,hour+1).map(assertEquals(_,Nil))
        _ <- IO(loop.store.refusing.set(Map.empty))
        _ <- loop.minute
        _ <- loop.hours(hour,hour+1).map(assertEquals(_,List(Point(hour,queries(CallMeasure.Completed),Count(4)))))
        _ <- IO(assertEquals(loop.store.calls("settle").takeRight(2),Vector(s"settle $hour",s"settle $hour")))
        _ <- loop.told.map(assertEquals(_,Vector("model readings: settle failed code=conflict-with-writer")))
      } yield ()
    }
  }
  writerCase("Writer: a loop that starts forgets the minutes before the day two days back and the hours before the day thirty days back, exactly, at most twenty calls a pass, and goes on in later passes while the store says that more is left; then no more until the day changes") {
    val oldMinutes=(0 until 100).toList.map(minuteAt("2026-12-02T22:20:00Z")+_)
    val oldHours=(1 to 5).toList.map(hourAt("2026-11-05T00:00:00Z")-_)
    val (keptMinute,keptHour)=(minuteAt("2026-12-03T00:00:00Z"),hourAt("2026-11-05T00:00:00Z"))
    def one: List[Reading] = List(Reading.of(queries(CallMeasure.Completed),1))
    val part=3
    val isolated=oldHours.size+1
    val firstPassDenseMinutes=(ExpiryStepsAPass-isolated/isolatedMinutesPerCall(part))*part
    val remaining=oldMinutes.drop(firstPassDenseMinutes)
    val laterCalls=(remaining.size+part-1)/part
    looping("2026-12-05T10:20:30Z",IndexProbe.none,part,None) { store =>
      store.unit { readings =>
        (oldMinutes:+keptMinute).foreach(readings.record(other,_,one))
        (oldHours:+keptHour).foreach { hour => readings.record(other,hour*60,one); readings.settle(hour) }
      }
    } { loop =>
      def expiries: Int = loop.store.units.count(_.exists(_.startsWith("expireMinutes")))
      val everyMinute=loop.stored(oldMinutes.head,keptMinute+1)
      val everyHour=loop.hours(oldHours.min,keptHour+1).map(_.map(_.start))
      for {
        _ <- loop.asleep
        // A unit is one call for the minutes and one for the hours, with the two bounds; a call forgets three at most.
        _ <- IO {
          assertEquals(expiries,ExpiryStepsAPass)
          assert(loop.store.units.filter(_.exists(_.startsWith("expire"))).forall(_==Vector(s"expireMinutes $keptMinute",s"expireHours $keptHour")))
        }
        // The six isolated minutes precede the dense run; the retained hour outlives its source minute.
        _ <- everyMinute.map(left => assertEquals(left,remaining:+keptMinute))
        _ <- everyHour.map(assertEquals(_,List(keptHour)))
        _ <- loop.minute
        // The last partial batch answers that nothing remains; subsequent passes make no more calls.
        _ <- IO(assertEquals(expiries,ExpiryStepsAPass+laterCalls))
        _ <- everyMinute.map(assertEquals(_,List(keptMinute)))
        _ <- loop.minute *> loop.minute
        _ <- IO(assertEquals(expiries,ExpiryStepsAPass+laterCalls))
        // The loop sleeps to 10:24:00; when it wakes the clock says 00:01:00 of the next day. Its pass is the first of
        // that day: the bounds are a day later, and the minute that was the first kept is forgotten.
        _ <- loop.rouse(13.hours+38.minutes,1.minute) *> loop.asleep
        _ <- IO(assertEquals(loop.store.units.flatten.filter(_.startsWith("expire")).takeRight(2),Vector(s"expireMinutes ${keptMinute+1440}",s"expireHours ${keptHour+24}")))
        _ <- everyMinute.map(assertEquals(_,Nil))
        _ <- everyHour.map(assertEquals(_,Nil))
        _ <- loop.told.map(assertEquals(_,Vector.empty))
      } yield ()
    }
  }
  writerCase("Writer: an expiry that fails is told by its code and made again in the next pass") {
    val old=minuteAt("2026-12-02T23:59:00Z")
    looping("2026-12-05T10:20:30Z",IndexProbe.none,1000,None)(_.unit(_.record(other,old,List(Reading.of(queries(CallMeasure.Completed),1))))) { loop => for {
      _ <- loop.asleep
      _ <- loop.stored(old,old+1).map(assertEquals(_,Nil))
      _ <- IO(assertEquals(loop.store.units.count(_.exists(_.startsWith("expire"))),1))
    } yield () } *> looping("2026-12-05T10:20:30Z",IndexProbe.none,1000,None)(_.unit(_.record(other,old,List(Reading.of(queries(CallMeasure.Completed),1))))) { loop => for {
      _ <- loop.asleep
      // The day changes at the pass of 00:00:00, and the store refuses the expiry there.
      _ <- IO(loop.store.refusing.set(Map("expireMinutes" -> unknown)))
      _ <- loop.rouse(13.hours+39.minutes+30.seconds,30.seconds) *> loop.asleep
      _ <- IO(loop.store.refusing.set(Map.empty))
      before <- IO(loop.store.units.count(_.exists(_.startsWith("expire"))))
      _ <- loop.minute
      _ <- IO(assertEquals(loop.store.units.count(_.exists(_.startsWith("expire"))),before+1))
      _ <- loop.told.map(assertEquals(_,Vector("model readings: expiry failed code=outcome-unknown")))
    } yield () }
  }
  writerCase("Writer: a loop that is cancelled writes the minute in progress with what the recorder holds, and what waits, without asking the probe") {
    val first=minuteAt("2026-12-05T10:20:00Z")
    val asked=new AtomicLong
    looping("2026-12-05T10:20:30Z",probing(IO(asked.incrementAndGet()).as(Some(index))),1000,None)(_ => IO.unit) { loop => for {
      _ <- loop.asleep
      _ <- IO(loop.store.fate.set(Fate.Fails(unknown)))
      _ <- loop.call *> loop.minute
      _ <- loop.call
      _ <- loop.move(20.seconds,20.seconds)
    } yield loop }.flatMap { seen =>
      // The loop was cancelled at 10:21:20, over a store that works again.
      assertEquals(asked.get,1L)
      assertEquals(seen.store.calls("record").takeRight(2),Vector(s"record $first",s"record ${first+1}"))
      seen.minutes(first,first+2).map(assertEquals(_,called(first,1)++indexed.map(_.copy(start=first))++List(present(first,30))++called(first+1,1):+present(first+1,20)))
    }
  }
  writerCase("Writer: a loop that is cancelled while it waits for its probe loses nothing: the minute that ended is written with its calls and without a reading of the index") {
    val first=minuteAt("2026-12-05T10:20:00Z")
    looping("2026-12-05T10:20:30Z",probing(IO.never),1000,None)(_ => IO.unit) { loop => for {
      asked <- loop.asleep
      _ <- loop.call
      _ <- loop.forgetDeadlines
      _ <- loop.rouse(asked,asked)
      // The loop has taken what the recorder held and waits for its probe, which does not answer: the deadline it
      // asked for is the probe's. It is cancelled there, at 10:21:00.
      _ <- loop.deadlines.take
    } yield loop }.flatMap { seen =>
      seen.minutes(first,first+2).map(assertEquals(_,called(first,1)++List(present(first,30),present(first+1,0))))
    }
  }
  writerCase("Writer: a loop that is cancelled with as many minutes waiting as may wait, over a store that takes writes again, writes every one of them and the minute in progress: none is dropped for it") {
    val first=minuteAt("2026-12-05T10:20:00Z")
    loopAt("2026-12-05T10:20:30Z") { loop => for {
      _ <- loop.asleep
      _ <- IO(loop.store.fate.set(Fate.Fails(unknown)))
      _ <- (loop.call *> loop.minute).replicateA_(MaxBacklogMinutes)
      _ <- loop.call
      _ <- loop.move(20.seconds,20.seconds)
    } yield loop }.flatMap { seen =>
      // The loop was cancelled at 10:30:20, over a store that works again: ten minutes waited, and the eleventh was in progress.
      for {
        _ <- seen.stored(first,first+MaxBacklogMinutes+2).map(assertEquals(_,(0 to MaxBacklogMinutes).toList.map(first+_)))
        _ <- seen.minutes(first+MaxBacklogMinutes,first+MaxBacklogMinutes+1).map(assertEquals(_,called(first+MaxBacklogMinutes,1):+present(first+MaxBacklogMinutes,20)))
        _ <- seen.told.map(lines => assertEquals(lines.filter(_.contains("dropped")),Vector.empty))
      } yield ()
    }
  }
  writerCase("Writer: a loop that is cancelled over a store that does not answer gives up when the stop's deadline has passed, and not before") {
    loopAt("2026-12-05T10:20:30Z") { loop => for {
      _ <- loop.asleep
      done <- Deferred[IO,Unit]
      // A second loop over the same clocks, whose store never answers: its cancellation is what this case watches.
      hanging=new Scripted(loop.store.inner)
      _ <- IO(hanging.fate.set(Fate.Hangs))
      _ <- loop.forgetDeadlines
      second <- new ModelReadingsWriter(new ModelRecorder(new Moved),hanging,other,None,IndexProbe.none,loop.clock,loop.sleep,loop.report).run.start
      // Its start is its upkeep, which hangs in the store: it is cancelled there.
      _ <- IO.cede.whileM_(IO(hanging.asked.get==0L))
      cancelling <- (second.cancel *> done.complete(())).start
      deadline <- loop.deadlines.take
      _ <- IO.cede.replicateA_(100)
      _ <- done.tryGet.map(assertEquals(_,None))
      _ <- deadline.complete(())
      _ <- cancelling.joinWithNever
      _ <- done.tryGet.map(assertEquals(_,Some(())))
    } yield () }
  }
  writerCase("Writer: the recorder's faults are told when their number rose, and not again while it stands") {
    loopAt("2026-12-05T10:20:30Z") { loop => for {
      _ <- loop.minute
      marks <- loop.recorder.embedding.call(EmbeddingPurpose.Query)
      _ <- marks.ended(EmbeddingCallEnd.Cancelled) *> marks.ended(EmbeddingCallEnd.Cancelled)
      _ <- loop.minute *> loop.minute
      _ <- marks.started
      _ <- loop.minute
      _ <- loop.told.map(assertEquals(_,Vector("model recorder: faults=1","model recorder: faults=2")))
    } yield () }
  }
  writerCase("Writer: a log that fails stops nothing: the loop goes on writing") {
    val first=minuteAt("2026-12-05T10:20:00Z")
    looping("2026-12-05T10:20:30Z",probing(IO.raiseError(unknown)),1000,Some(_ => IO.raiseError(new IllegalStateException("controlled log failure"))))(_ => IO.unit) { loop => for {
      _ <- loop.asleep
      _ <- IO(loop.store.fate.set(Fate.Fails(unknown)))
      _ <- loop.minute
      _ <- IO(loop.store.fate.set(Fate.Works))
      _ <- loop.minute
      _ <- loop.stored(first,first+2).map(assertEquals(_,List(first,first+1)))
    } yield () }
  }
}
