package ponygirls.retrieval.contract

import cats.effect.IO
import cats.effect.unsafe.IORuntime
import distage.{Activation,ModuleDef}
import distage.StandardAxis.Repo
import izumi.distage.testkit.model.TestConfig
import ponygirls.testkit.{BackendSpec,CatsFixture}
import cats.syntax.all.*
import ponygirls.retrieval.*
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.duration.*

/** A row that the port did not write, of one kind of fault each. */
private[retrieval] enum PlantedRow {
  /** A row of a name that is no series of the set. */
  case AnotherSeries
  /** A number below zero. */
  case NegativeNumber
  /** Counts in the row of a counter. */
  case CountsOnCounter
  /** More counts than a histogram has. */
  case MoreCountsThanBounds
}
/** What the contract of the models' readings asks of an implementation beyond the port. */
private[retrieval] trait ReadingsBackend {
  /** A store of `namespace` over the backend's durable rows: another object at each call, over the same rows. */
  def store(namespace: String): ModelReadingsStore
  /** The most minutes, or hours, one call of an expiry forgets in the stores of this backend; None for a store whose
    * expiry is whole in one call. */
  def expiryPart: Option[Int]
  /** Puts a row of `writer` at `minute` into the namespace's stored minutes that the port did not write, in the
    * store's own terms. False where the store cannot hold such a row. */
  def plant(namespace: String,writer: String,minute: Long,row: PlantedRow): Boolean
  /** Puts a reading of the index under `adoption` at `minute` into the namespace's stored rows that the port did not
    * write: one of its numbers is below zero. */
  def plantIndex(namespace: String,adoption: AdoptionKey,minute: Long): Unit
}
/** The in-memory readings: rows of its own for each backend, and an expiry of three minutes or hours a call. A row
  * of another name cannot be held: a stored series is one of the set by its type. */
private[retrieval] final class MemoryReadingsBackend extends ReadingsBackend {
  private val rows=new MemoryModelReadings.Rows
  private val Part=3
  def store(namespace: String): ModelReadingsStore = ModelReadingsStore.memory(new MemoryModelReadings(namespace,rows,Part))
  def expiryPart: Option[Int] = Some(Part)
  def plant(namespace: String,writer: String,minute: Long,row: PlantedRow): Boolean = {
    import ReadingsFixtures.{completed,waited}
    val planted=row match {
      case PlantedRow.AnotherSeries => None
      case PlantedRow.NegativeNumber => Some(Reading(completed,-1L,0L,Vector.empty))
      case PlantedRow.CountsOnCounter => Some(Reading(completed,1L,0L,Vector(1L)))
      case PlantedRow.MoreCountsThanBounds => Some(Reading(waited,1L,5L,Vector.fill(DurationBounds.counts)(0L):+1L))
    }
    planted.foreach(rows.plant(namespace,writer,minute,_))
    planted.nonEmpty
  }
  def plantIndex(namespace: String,adoption: AdoptionKey,minute: Long): Unit = rows.plantIndex(namespace,adoption,minute,IndexState(1L,-1L,0L,0L))
}
/** A store held to its word that `work` runs once, as the ledger's `CountedStore`. */
private[retrieval] final class CountedReadings(inner: ModelReadingsStore) extends ModelReadingsStore {
  private def counted[V,A](unit: (V => A) => IO[A])(work: V => A): IO[A] = IO.defer {
    val calls=new AtomicInteger
    unit { view => calls.incrementAndGet(); work(view) }.attempt.flatMap { outcome =>
      IO(org.scalatest.Assertions.assert(calls.get==1 || (calls.get==0 && outcome.isLeft),s"a unit of work ran its work ${calls.get} times")) *> IO.fromEither(outcome)
    }
  }
  def unit[A](work: ModelReadings => A): IO[A] = counted[ModelReadings,A](inner.unit)(work)
  def read[A](deadline: FiniteDuration)(work: ModelHistory => A): IO[A] = counted[ModelHistory,A](inner.read(deadline))(work)
  def failureCode(error: Throwable): Option[String] = inner.failureCode(error)
}
/** One namespace of a backend for one case, through the production seam. */
private[retrieval] final class ReadingsFixture(val backend: ReadingsBackend)(using IORuntime) {
  val namespace="controlled-"+UUID.randomUUID().toString
  /** Another store object over the same rows of the namespace; every unit of work of it counts the calls of its work. */
  def open(): ModelReadingsStore = new CountedReadings(backend.store(namespace))
  val store: ModelReadingsStore = open()
  def unit[A](work: ModelReadings => A): A = store.unit(work).unsafeRunSync()
  def read[A](work: ModelHistory => A): A = store.read(ReadingsFixtures.ReadDeadline)(work).unsafeRunSync()
  def record(writer: String,minute: Long,readings: Reading*): Unit = unit(_.record(writer,minute,readings.toList))
  /** The stored minutes `from` to `until` as points of one minute. */
  def minutes(from: Long,until: Long): List[Point] = read(_.read(from,until,1))
  /** The settled hours `from` to `until` as points of one hour. */
  def hours(from: Long,until: Long): List[Point] = read(_.readHours(from,until,1))
  def plant(writer: String,minute: Long,row: PlantedRow): Boolean = backend.plant(namespace,writer,minute,row)
  def recordIndex(adoption: AdoptionKey,minute: Long,index: IndexState): Unit = unit(_.recordIndex(adoption,minute,index))
  def lastIndex(of: AdoptionKey*): List[AdoptionReading] = read(_.lastIndex(of.toList))
  /** Another namespace of the same backend. */
  def beside(): ReadingsFixture = new ReadingsFixture(backend)
}
private[retrieval] object ReadingsFixtures {
  /** Writers in the order of their ids: by the codes of their characters, a capital before a small letter. */
  val first="A"*22
  val second="B"*22
  val third="a"*22
  /** An hour, and its first minute. */
  val hour=490000L
  val minute=hour*ModelReadings.MinutesAnHour
  val completed=Series.call(ModelPair.Documents,CallMeasure.Completed).get
  val texts=Series.call(ModelPair.Documents,CallMeasure.Texts).get
  val inFlight=Series.call(ModelPair.Documents,CallMeasure.InFlightMax).get
  val waited=Series.call(ModelPair.Documents,CallMeasure.Wait).get
  val indexPending=Series.IndexPending
  val recorded=Series.RecorderMinute
  def count(n: Long): Reading = Reading.of(completed,n)
  /** A histogram of one observation of `micros` in the place `place`, and no other. */
  def spread(place: Int,micros: Long): Reading = Reading(waited,1L,micros,Vector.fill(place)(0L):+1L)
  def point(start: Long,series: Series,held: Aggregate): Point = Point(start,series,held)
  /** What a case lets a statement of a read last: a case that is not about the deadline never comes near it. */
  val ReadDeadline: FiniteDuration = 30.seconds
  /** Adoptions as a ledger gives them: two manifests' ids, and times of whole microseconds. */
  val adoptedAt: Instant = Instant.parse("2026-11-02T03:04:05.123456Z")
  val modelA=AdoptionKey("a"*64,adoptedAt)
  val modelB=AdoptionKey("b"*64,adoptedAt.plusSeconds(86400))
  /** The first manifest adopted anew, later. */
  val modelAAgain=AdoptionKey("a"*64,adoptedAt.plusSeconds(2*86400))
  def state(embedded: Long): IndexState = IndexState(embedded+7,embedded,5L,2L)
}

/** A new set of rows per open on memory; the owned database on the other legs. */
private[retrieval] final case class ReadingsSource(open: () => ReadingsBackend)

private[retrieval] abstract class ReadingsSpec[A] extends BackendSpec {
  protected def repo: Repo.AxisChoiceDef
  protected def caseBound: FiniteDuration
  protected def open(backend: ReadingsBackend,runtime: IORuntime): A
  override protected def config: TestConfig = {
    val base=super.config
    base.copy(activation=base.activation ++ Activation(Repo -> repo),moduleOverrides=base.moduleOverrides ++ new ModuleDef {
      make[ReadingsSource].tagged(Repo.Dummy).fromValue(ReadingsSource(() => new MemoryReadingsBackend))
    })
  }
  protected final def stored(name: String)(body: IORuntime ?=> (() => A) => Unit): Unit = name in {
    (source: ReadingsSource,runtime: IORuntime,cats: CatsFixture) =>
      cats.run(IO.interruptible(body(using runtime)(() => open(source.open(),runtime))).timeout(caseBound))
  }
}

/** The stored readings of the models, stated against the port ([[ModelReadings]] in the units of work of a
  * [[ModelReadingsStore]]) and run on every implementation by a class in the module of that store's adapter. */
abstract class ModelReadingsContractTest extends ReadingsSpec[ReadingsFixture] {
  import ControlledFixtures.refusal
  import ReadingsFixtures.*
  import Aggregate.{Count,Covered,Level,Peak,Spread}
  protected def caseBound: FiniteDuration = 30.seconds
  protected def open(backend: ReadingsBackend,runtime: IORuntime): ReadingsFixture = new ReadingsFixture(backend)(using runtime)
  private def refused[A](run: => A): String = refusal(intercept[RetrievalError](run))
  private val Max=ModelReadings.MaxValue

  "Writer: a refused adoption write rolls back its minute; stopping flushes both the waiting minute and the partial one, but only the first has a probe" in {
    (source: ReadingsSource,runtime: IORuntime,cats: CatsFixture) => cats.run((for {
      f <- IO.blocking(open(source.open(),runtime))
      sampled=state(13)
      probe=new IndexProbe { def state: IO[Option[IndexState]] = IO.pure(Some(sampled)) }
      at=Instant.ofEpochSecond(minute*ModelReadings.SecondsAMinute+30)
      _ <- WriterLoop.running(at,Some(modelA),probe,f.store,None)(_ => IO.unit) { loop => for {
        _ <- loop.asleep
        _ <- IO(loop.store.refusing.set(Map("recordIndex" -> StorageFailure(StorageFailureClass.ConflictWithWriter,None))))
        _ <- loop.call *> loop.minute
        _ <- f.store.read(ReadDeadline)(r => (r.read(minute,minute+1,1),r.lastIndex(List(modelA)))).map(assertEquals(_,(Nil,Nil)))
        _ <- IO(loop.store.refusing.set(Map.empty))
        _ <- loop.call *> loop.call *> loop.move(20.seconds,20.seconds)
      } yield () }
      reopened <- IO.blocking(f.open())
      saved <- reopened.read(ReadDeadline)(r => (r.read(minute,minute+2,1),r.lastIndex(List(modelA))))
    } yield {
      val (points,adoptions)=saved
      val calls=Series.call(ModelPair.Queries,CallMeasure.Completed).get
      assertEquals(points.filter(_.series eq calls),List(point(minute,calls,Count(1)),point(minute+1,calls,Count(2))))
      assertEquals(points.filter(_.series eq recorded),List(point(minute,recorded,Covered(1,30)),point(minute+1,recorded,Covered(1,20))))
      assertEquals(points.filter(_.series eq indexPending),List(point(minute,indexPending,Level(sampled.pending,sampled.pending))))
      assertEquals(adoptions,List(AdoptionReading(modelA,minute,sampled)))
    }).timeout(caseBound))
  }

  stored("MR: a reading that is not of its series' kind or outside its bounds, a writer or a minute outside its form, no reading and a series given twice are invalid, and nothing is stored") { fixture =>
    val f=fixture()
    val malformed=List(
      "a counter with a total" -> Reading(completed,1L,1L,Vector.empty),
      "a counter with counts" -> Reading(completed,1L,0L,Vector(1L)),
      "a gauge with counts" -> Reading(inFlight,1L,0L,Vector(1L)),
      "a store's gauge with a total" -> Reading(indexPending,1L,1L,Vector.empty),
      "the presence with a total" -> Reading(recorded,60L,1L,Vector.empty),
      "a number below zero" -> Reading(completed,-1L,0L,Vector.empty),
      "a number beyond the greatest" -> Reading(completed,Max+1,0L,Vector.empty),
      "a total beyond the greatest" -> Reading(waited,1L,Max+1,Vector(1L)),
      "a count below zero" -> Reading(waited,0L,1L,Vector(1L,-1L,1L)),
      "more counts than a histogram has" -> Reading(waited,1L,1L,Vector.fill(DurationBounds.counts)(0L):+1L),
      "counts that end with a zero" -> Reading(waited,1L,1L,Vector(1L,0L)),
      "counts that do not add up to the observations" -> Reading(waited,2L,1L,Vector(1L)))
    malformed.foreach { (what,reading) =>
      assertEquals(refused(f.record(first,minute,count(1),reading.copy(series=if(reading.series eq completed) texts else reading.series))),"invalid",what)
    }
    List("A"*21,"A"*23,"A"*21+"+","A"*21+"/","").foreach(writer => assertEquals(refused(f.record(writer,minute,count(1))),"invalid",writer))
    List(ModelReadings.FirstMinute-1,ModelReadings.LastMinute+1).foreach(at => assertEquals(refused(f.record(first,at,count(1))),"invalid",at.toString))
    assertEquals(refused(f.unit(_.record(first,minute,Nil))),"invalid")
    assertEquals(refused(f.record(first,minute,count(1),count(2))),"invalid")
    assertEquals(f.minutes(minute,minute+1),Nil)
    // The greatest numbers, and the two ends of the minutes, are within the bounds.
    f.record(first,ModelReadings.FirstMinute,Reading.of(completed,Max))
    f.record(first,ModelReadings.LastMinute,Reading(waited,Max,Max,Vector.fill(DurationBounds.counts-1)(0L):+Max))
    assertEquals(f.minutes(ModelReadings.FirstMinute,ModelReadings.FirstMinute+1),List(point(ModelReadings.FirstMinute,completed,Count(Max))))
    assertEquals(f.minutes(ModelReadings.LastMinute,ModelReadings.LastMinute+1),List(point(ModelReadings.LastMinute,waited,Spread(Max,Max,Vector.fill(DurationBounds.counts-1)(0L):+Max))))
  }
  stored("MR: a row that the port did not write fails the read that meets it and the settling of its hour, and is neither left out nor read as zero; a read of a range without it succeeds") { fixture =>
    val planted=PlantedRow.values.toList.filter { row =>
      val f=fixture()
      f.record(first,minute,count(1))
      f.record(first,minute+2,count(2))
      val held=f.plant(second,minute+1,row)
      if(held) {
        intercept[IllegalStateException](f.minutes(minute,minute+3))
        intercept[IllegalStateException](f.read(_.read(minute,minute+ModelReadings.MinutesAnHour,ModelReadings.MinutesAnHour)))
        intercept[IllegalStateException](f.unit(_.settle(hour)))
        assertEquals(f.hours(hour,hour+1),Nil,row.toString)
        assertEquals(f.minutes(minute,minute+1),List(point(minute,completed,Count(1))),row.toString)
        assertEquals(f.minutes(minute+2,minute+3),List(point(minute+2,completed,Count(2))),row.toString)
      }
      held
    }
    assert(planted.size>=3,s"the backend held only $planted")
  }
  stored("MR: a minute written twice by one writer is a conflict: the first readings stand and nothing is added, whatever the second holds") { fixture =>
    val f=fixture()
    f.record(first,minute,count(3),spread(4,2000L))
    assertEquals(refused(f.record(first,minute,count(3),spread(4,2000L))),"conflict")
    assertEquals(refused(f.record(first,minute,Reading.of(texts,9))),"conflict")
    assertEquals(f.minutes(minute,minute+1),List(point(minute,completed,Count(3)),point(minute,waited,Spread(1,2000L,Vector(0,0,0,0,1)))))
    // Another minute of the writer, and the same minute of another, are other rows.
    f.record(first,minute+1,count(1))
    f.record(second,minute,count(1))
    assertEquals(f.minutes(minute,minute+2).collect { case Point(start,series,Count(n)) if series eq completed => start->n },List(minute->4L,minute+1->1L))
  }
  stored("MR: two writers of one minute are both stored: counters and histograms add, a process's gauge adds, the store's gauge is one writer's, the first by its id, and the presence counts the minute once with its longest cover") { fixture =>
    val f=fixture()
    // Recorded in the reverse order of the writers' ids: the order of the ids decides, not that of the writes.
    f.record(third,minute,count(1),Reading.of(inFlight,2),Reading.of(indexPending,300),Reading.of(recorded,60),spread(2,1500L))
    f.record(second,minute,count(10),Reading.of(inFlight,5),Reading.of(indexPending,200),Reading.of(recorded,180),spread(5,3000L))
    f.record(first,minute,count(100),Reading.of(inFlight,1),Reading.of(recorded,45),Reading(waited,2L,4000L,Vector(1L,0L,1L)))
    assertEquals(f.minutes(minute,minute+1),List(
      point(minute,completed,Count(111)),point(minute,inFlight,Peak(8)),point(minute,waited,Spread(4,8500L,Vector(1,0,2,0,0,1))),
      point(minute,indexPending,Level(200,200)),point(minute,recorded,Covered(1,180))))
  }
  stored("MR: units of work that record at the same time, of two writers and of one, store every minute once: a unit succeeds, or is a conflict, or fails by the store because another writer committed first") { fixture =>
    val f=fixture()
    val Units=8
    val writers=List(first,second)
    val outcomes=(1 to Units).toList.parTraverse(n => f.open().unit(_.record(writers(n%2),minute,List(count(1)))).attempt).unsafeRunSync()
    outcomes.collect { case Left(failure) => failure }.foreach {
      case RetrievalError("conflict",_,_) => ()
      case StorageFailure(StorageFailureClass.ConflictWithWriter,_) => ()
      case other => throw other
    }
    // A unit that the store refused for another writer left nothing: its minute is recorded when it is made again.
    writers.foreach(writer => try f.record(writer,minute,count(1)) catch { case RetrievalError("conflict",_,_) => () })
    assertEquals(f.minutes(minute,minute+1),List(point(minute,completed,Count(2))))
  }
  stored("MR: a gap is a gap: minutes without a row have no point of any series, the presence among them, and the points around them are as they were") { fixture =>
    val f=fixture()
    f.record(first,minute,count(1),Reading.of(recorded,60))
    f.record(first,minute+4,count(2),Reading.of(recorded,60))
    assertEquals(f.minutes(minute,minute+5),List(
      point(minute,completed,Count(1)),point(minute,recorded,Covered(1,60)),point(minute+4,completed,Count(2)),point(minute+4,recorded,Covered(1,60))))
    // A minute that a process recorded without a call has its presence and no other series: no calls, and no gap.
    f.record(first,minute+2,Reading.of(recorded,60))
    assertEquals(f.minutes(minute+1,minute+4),List(point(minute+2,recorded,Covered(1,60))))
    assertEquals(f.read(_.read(minute,minute+6,6)),List(point(minute,completed,Count(3)),point(minute,recorded,Covered(3,180))))
  }
  stored("MR: minutes recorded in falling order are read in rising order, and points of several minutes bring them together: sums, the greatest minute of a process's gauge, the last and the greatest of the store's") { fixture =>
    val f=fixture()
    List(5,4,3,2,1,0).foreach { n =>
      f.record(first,minute+n,count(n+1),Reading.of(inFlight,List(3,9,1,4,2,7)(n)),Reading.of(indexPending,List(50,40,90,10,20,30)(n)),Reading.of(recorded,60),spread(n,1000L*(n+1)))
    }
    assertEquals(f.minutes(minute,minute+6).collect { case Point(start,series,Count(n)) if series eq completed => start->n },(0 to 5).toList.map(n => (minute+n)->(n+1).toLong))
    assertEquals(f.read(_.read(minute,minute+6,3)),List(
      point(minute,completed,Count(6)),point(minute,inFlight,Peak(9)),point(minute,waited,Spread(3,6000L,Vector(1,1,1))),
      point(minute,indexPending,Level(90,90)),point(minute,recorded,Covered(3,180)),
      point(minute+3,completed,Count(15)),point(minute+3,inFlight,Peak(7)),point(minute+3,waited,Spread(3,15000L,Vector(0,0,0,1,1,1))),
      point(minute+3,indexPending,Level(30,30)),point(minute+3,recorded,Covered(3,180))))
    assertEquals(f.read(_.read(minute,minute+6,6)).collect { case Point(_,series,level: Level) if series eq indexPending => level },List(Level(30,90)))
  }
  stored("MR: a range is from its first minute to before its last, in whole steps and at most MaxPoints points; anything else is invalid") { fixture =>
    val f=fixture()
    f.record(first,minute,count(1))
    f.record(first,minute+1,count(2))
    assertEquals(f.minutes(minute,minute),Nil)
    assertEquals(f.minutes(minute+1,minute+2),List(point(minute+1,completed,Count(2))))
    assertEquals(f.minutes(minute-1,minute+1),List(point(minute,completed,Count(1))))
    val Points=ModelReadings.MaxPoints
    assertEquals(f.read(_.read(minute,minute+Points,1)).size,2)
    assertEquals(f.read(_.read(minute,minute+2L*Points,2)),List(point(minute,completed,Count(3))))
    assertEquals(f.read(_.read(ModelReadings.LastMinute,ModelReadings.LastMinute+1,1)),Nil)
    List[(Long,Long,Int)]((minute,minute+Points+1,1),(minute,minute+3,2),(minute,minute+1,0),(minute,minute+1,-1),(minute+1,minute,1),
      (ModelReadings.FirstMinute-1,ModelReadings.FirstMinute,1),(ModelReadings.LastMinute+1,ModelReadings.LastMinute+2,1)).foreach { (from,until,step) =>
      assertEquals(refused(f.read(_.read(from,until,step))),"invalid",s"$from $until $step")
    }
    val (firstHour,lastHour)=(ModelReadings.FirstHour,ModelReadings.LastHour)
    assertEquals(f.read(_.readHours(lastHour,lastHour+1,1)),Nil)
    List[(Long,Long,Int)]((hour,hour+Points+1,1),(hour,hour+3,2),(hour,hour+1,0),(hour+1,hour,1),(firstHour-1,firstHour,1),(lastHour+1,lastHour+2,1)).foreach { (from,until,step) =>
      assertEquals(refused(f.read(_.readHours(from,until,step))),"invalid",s"$from $until $step")
    }
  }
  stored("MR: a unit of work that throws after a record leaves nothing; namespaces do not see each other; another store object over the same rows reads what the first wrote; a unit that only reads sees what units wrote") { fixture =>
    val f=fixture()
    intercept[IllegalStateException](f.unit { readings => readings.record(first,minute,List(count(1))); readings.settle(hour); throw new IllegalStateException("controlled failure") })
    assertEquals((f.minutes(minute,minute+1),f.hours(hour,hour+1)),(Nil,Nil))
    f.record(first,minute,count(1))
    val other=f.beside()
    assertEquals(other.minutes(minute,minute+1),Nil)
    other.record(first,minute,count(7))
    other.unit(_.settle(hour))
    assertEquals(f.hours(hour,hour+1),Nil)
    assertEquals(f.open().read(ReadDeadline)(_.read(minute,minute+1,1)).unsafeRunSync(),List(point(minute,completed,Count(1))))
    assertEquals(f.open().unit(_.read(minute,minute+1,1)).unsafeRunSync(),List(point(minute,completed,Count(1))))
    // A unit reads what it wrote.
    assertEquals(f.unit { readings => readings.record(second,minute,List(count(2))); readings.read(minute,minute+1,1) },List(point(minute,completed,Count(3))))
  }
  stored("MR: settling an hour makes its rows from the stored minutes of every writer: exactly what a read of its sixty minutes as one point answers") { fixture =>
    val f=fixture()
    f.record(first,minute-1,count(1000),Reading.of(recorded,60))
    f.record(third,minute,count(1),Reading.of(inFlight,2),Reading.of(indexPending,300),Reading.of(recorded,60),spread(2,1500L))
    f.record(second,minute,count(10),Reading.of(inFlight,5),Reading.of(indexPending,200),Reading.of(recorded,90))
    f.record(first,minute+30,count(100),Reading.of(inFlight,6),Reading.of(indexPending,150),Reading.of(recorded,60),spread(5,3000L))
    f.record(first,minute+59,count(1000),Reading.of(indexPending,170),Reading.of(recorded,60))
    f.record(first,minute+60,count(5000),Reading.of(recorded,60))
    val asOnePoint=f.read(_.read(minute,minute+ModelReadings.MinutesAnHour,ModelReadings.MinutesAnHour))
    assertEquals(asOnePoint,List(
      point(minute,completed,Count(1111)),point(minute,inFlight,Peak(7)),point(minute,waited,Spread(2,4500L,Vector(0,0,1,0,0,1))),
      point(minute,indexPending,Level(170,200)),point(minute,recorded,Covered(3,210))))
    assertEquals(f.hours(hour,hour+1),Nil)
    f.unit(_.settle(hour))
    assertEquals(f.hours(hour,hour+1),asOnePoint.map(p => point(hour,p.series,p.held)))
    // The hours beside it were not settled, and the minutes are all there.
    assertEquals(f.hours(hour-1,hour+2),asOnePoint.map(p => point(hour,p.series,p.held)))
    assertEquals(f.minutes(minute-1,minute+61).map(_.start).distinct,List(minute-1,minute,minute+30,minute+59,minute+60))
  }
  stored("MR: the first settling of an hour stands: a second one changes nothing, and a minute recorded after it is read as a minute and is not in the hour; an hour without a stored minute gets no row and is settled later; an hour outside its bounds is invalid") { fixture =>
    val f=fixture()
    f.unit(_.settle(hour))
    assertEquals(f.hours(hour,hour+1),Nil)
    f.record(first,minute,count(1),Reading.of(recorded,60))
    f.unit(_.settle(hour))
    val settled=List(point(hour,completed,Count(1)),point(hour,recorded,Covered(1,60)))
    assertEquals(f.hours(hour,hour+1),settled)
    f.record(second,minute+5,count(10),Reading.of(recorded,60))
    f.unit(_.settle(hour))
    f.open().unit(_.settle(hour)).unsafeRunSync()
    assertEquals(f.hours(hour,hour+1),settled)
    assertEquals(f.minutes(minute+5,minute+6),List(point(minute+5,completed,Count(10)),point(minute+5,recorded,Covered(1,60))))
    List(ModelReadings.FirstHour-1,ModelReadings.LastHour+1).foreach(at => assertEquals(refused(f.unit(_.settle(at))),"invalid",at.toString))
    f.unit { readings => readings.settle(ModelReadings.FirstHour); readings.settle(ModelReadings.LastHour) }
  }
  stored("MR: a read of hours brings their rows together: counters and histograms add, a process's gauge is its greatest hour, the store's gauge the last of its latest hour and the greatest of all, the presence adds; an hour that was not settled gives nothing") { fixture =>
    val f=fixture()
    def at(n: Int): Long = (hour+n)*ModelReadings.MinutesAnHour
    f.record(first,at(0),count(1),Reading.of(inFlight,4),Reading.of(indexPending,90),Reading.of(recorded,60),spread(1,1100L))
    f.record(first,at(0)+1,count(2),Reading.of(indexPending,20),Reading.of(recorded,60))
    f.record(first,at(1),count(10),Reading.of(inFlight,9),Reading.of(indexPending,50),Reading.of(recorded,60),spread(3,1900L))
    f.record(first,at(2),count(100),Reading.of(recorded,60))
    f.record(first,at(3),count(1000),Reading.of(inFlight,2),Reading.of(indexPending,70),Reading.of(recorded,60))
    f.record(first,at(4),count(5000),Reading.of(indexPending,999),Reading.of(recorded,60))
    f.unit { readings => List(0,1,2,3).foreach(n => readings.settle(hour+n)) }
    assertEquals(f.read(_.readHours(hour,hour+6,3)),List(
      point(hour,completed,Count(113)),point(hour,inFlight,Peak(9)),point(hour,waited,Spread(2,3000L,Vector(0,1,0,1))),
      point(hour,indexPending,Level(50,90)),point(hour,recorded,Covered(4,240)),
      point(hour+3,completed,Count(1000)),point(hour+3,inFlight,Peak(2)),point(hour+3,indexPending,Level(70,70)),point(hour+3,recorded,Covered(1,60))))
    assertEquals(f.hours(hour+4,hour+6),Nil)
    assertEquals(f.read(_.readHours(hour,hour+4,4)).collect { case Point(_,series,level: Level) if series eq indexPending => level },List(Level(70,90)))
  }
  stored("MR: an expiry of minutes forgets exactly the minutes before its bound, in the parts the store takes, and touches neither the hours nor another namespace; a second one changes nothing") { fixture =>
    val f=fixture(); val other=f.beside()
    val Old=10
    (0 until Old).foreach(n => f.record(first,minute+n,count(1)))
    f.record(second,minute+Old-1,count(1))
    f.record(first,minute+Old,count(7))
    other.record(first,minute,count(1))
    f.unit(_.settle(hour))
    val settled=f.hours(hour,hour+1)
    val bound=minute+Old
    def expire(): Boolean = f.unit(_.expireMinutes(bound))
    var calls=1; var more=expire()
    // While the store says that more is left, a further call forgets more, and never a minute at or after the bound.
    while(more) {
      val left=f.minutes(minute,bound).size
      assert(left>0)
      assertEquals(f.minutes(bound,bound+1),List(point(bound,completed,Count(7))))
      more=expire(); calls+=1
      assert(f.minutes(minute,bound).size<left)
    }
    f.backend.expiryPart.foreach(part => assertEquals(calls,(Old+part-1)/part))
    assertEquals(f.minutes(minute,bound),Nil)
    assertEquals(f.minutes(bound,bound+1),List(point(bound,completed,Count(7))))
    assertEquals(expire(),false)
    assertEquals(f.minutes(bound,bound+1),List(point(bound,completed,Count(7))))
    assertEquals(f.hours(hour,hour+1),settled)
    assertEquals(other.minutes(minute,minute+1),List(point(minute,completed,Count(1))))
    // What was forgotten makes no hour: one that is settled now holds the kept minutes alone.
    val later=f.beside()
    later.record(first,minute,count(1)); later.record(first,minute+1,count(2))
    assertEquals(later.unit(_.expireMinutes(minute+1)),false)
    later.unit(_.settle(hour))
    assertEquals(later.hours(hour,hour+1),List(point(hour,completed,Count(2))))
    List(ModelReadings.FirstMinute-1,ModelReadings.LastMinute+2).foreach(at => assertEquals(refused(f.unit(_.expireMinutes(at))),"invalid",at.toString))
  }
  stored("MR: an expiry of hours forgets exactly the hours before its bound, in the parts the store takes, and touches neither the minutes nor another namespace; a second one changes nothing") { fixture =>
    val f=fixture(); val other=f.beside()
    val Old=10
    def at(n: Int): Long = (hour+n)*ModelReadings.MinutesAnHour
    (0 to Old).foreach(n => f.record(first,at(n),count(n+1)))
    other.record(first,at(0),count(1))
    f.unit { readings => (0 to Old).foreach(n => readings.settle(hour+n)) }
    other.unit(_.settle(hour))
    val bound=hour+Old
    def expire(): Boolean = f.unit(_.expireHours(bound))
    var calls=1; var more=expire()
    while(more) {
      val left=f.read(_.readHours(hour,bound,1)).size
      assert(left>0)
      more=expire(); calls+=1
      assert(f.read(_.readHours(hour,bound,1)).size<left)
    }
    f.backend.expiryPart.foreach(part => assertEquals(calls,(Old+part-1)/part))
    assertEquals(f.read(_.readHours(hour,bound,1)),Nil)
    assertEquals(f.hours(bound,bound+1),List(point(bound,completed,Count(Old+1))))
    assertEquals(expire(),false)
    assertEquals(f.hours(bound,bound+1),List(point(bound,completed,Count(Old+1))))
    assertEquals(f.minutes(at(0),at(0)+1),List(point(at(0),completed,Count(1))))
    assertEquals(other.hours(hour,hour+1),List(point(hour,completed,Count(1))))
    List(ModelReadings.FirstHour-1,ModelReadings.LastHour+2).foreach(at => assertEquals(refused(f.unit(_.expireHours(at))),"invalid",at.toString))
  }
  stored("MR: the reading of the index kept under an adoption is that of the latest minute, in whatever order the readings were written; one of the same minute changes nothing; a unit that throws leaves none") { fixture =>
    val f=fixture()
    assertEquals(f.lastIndex(modelA),Nil)
    intercept[IllegalStateException](f.unit { readings => readings.recordIndex(modelA,minute,state(1)); throw new IllegalStateException("controlled failure") })
    assertEquals(f.lastIndex(modelA),Nil)
    // Written in the order 5, 9, 7, 9, 2: the ninth minute's first reading is the one that stays.
    List(5 -> 50L,9 -> 90L,7 -> 70L,9 -> 91L,2 -> 20L).foreach { (n,embedded) =>
      f.recordIndex(modelA,minute+n,state(embedded))
      assertEquals(f.lastIndex(modelA),List(AdoptionReading(modelA,minute+(if(n==5) 5 else 9),state(if(n==5) 50L else 90L))),n.toString)
    }
    // Another store object over the same rows, as another process of the service: its later minute replaces, its earlier one does not.
    f.open().unit { readings => readings.recordIndex(modelA,minute+8,state(80)); readings.recordIndex(modelA,minute+10,state(100)) }.unsafeRunSync()
    assertEquals(f.lastIndex(modelA),List(AdoptionReading(modelA,minute+10,state(100))))
    // The two ends of the minutes and the greatest numbers are within the bounds.
    val Max=ModelReadings.MaxValue
    f.recordIndex(modelB,ModelReadings.FirstMinute,IndexState(Max,Max,Max,Max))
    assertEquals(f.lastIndex(modelB),List(AdoptionReading(modelB,ModelReadings.FirstMinute,IndexState(Max,Max,Max,Max))))
    f.recordIndex(modelB,ModelReadings.LastMinute,IndexState(0,0,0,0))
    assertEquals(f.lastIndex(modelB),List(AdoptionReading(modelB,ModelReadings.LastMinute,IndexState(0,0,0,0))))
  }
  stored("MR: an adoption's reading is its own: another adoption's and another namespace's are not read, a manifest adopted anew is another adoption, and an adoption nothing was written under has none; a read answers in the order it was asked") { fixture =>
    val f=fixture(); val other=f.beside()
    f.recordIndex(modelA,minute,state(10))
    f.recordIndex(modelAAgain,minute+3,state(30))
    other.recordIndex(modelA,minute+5,state(99))
    other.recordIndex(modelB,minute+5,state(98))
    val (first,again)=(AdoptionReading(modelA,minute,state(10)),AdoptionReading(modelAAgain,minute+3,state(30)))
    assertEquals(f.lastIndex(modelA,modelB,modelAAgain),List(first,again))
    assertEquals(f.lastIndex(modelAAgain,modelB,modelA),List(again,first))
    assertEquals(f.lastIndex(modelB),Nil)
    assertEquals(f.lastIndex(),Nil)
    assertEquals(other.lastIndex(modelA,modelB,modelAAgain),List(AdoptionReading(modelA,minute+5,state(99)),AdoptionReading(modelB,minute+5,state(98))))
    // A unit reads what it wrote, and a unit that only reads sees what units wrote.
    assertEquals(f.unit { readings => readings.recordIndex(modelB,minute+1,state(20)); readings.lastIndex(List(modelB)) },List(AdoptionReading(modelB,minute+1,state(20))))
    assertEquals(f.open().read(ReadDeadline)(_.lastIndex(List(modelB))).unsafeRunSync(),List(AdoptionReading(modelB,minute+1,state(20))))
  }
  stored("MR: a key that no ledger gives, a minute or a state outside its bounds, a key asked twice and more keys than a read takes are invalid, and nothing is stored") { fixture =>
    val f=fixture()
    val keys=List(
      "an id of 63 digits" -> AdoptionKey("a"*63,adoptedAt),"an id of 65 digits" -> AdoptionKey("a"*65,adoptedAt),"an id with a capital" -> AdoptionKey("A"*64,adoptedAt),
      "an id with another letter" -> AdoptionKey("g"*64,adoptedAt),"a time of nanoseconds" -> AdoptionKey("a"*64,adoptedAt.plusNanos(1)),
      "a time before the first" -> AdoptionKey("a"*64,ManifestLedger.FirstTime.minusSeconds(1)),"a time after the last" -> AdoptionKey("a"*64,ManifestLedger.LastTime.plusSeconds(1)))
    keys.foreach { (what,key) =>
      assertEquals(refused(f.recordIndex(key,minute,state(1))),"invalid",what)
      assertEquals(refused(f.lastIndex(modelA,key)),"invalid",what)
    }
    List(ModelReadings.FirstMinute-1,ModelReadings.LastMinute+1).foreach(at => assertEquals(refused(f.recordIndex(modelA,at,state(1))),"invalid",at.toString))
    List(IndexState(-1,0,0,0),IndexState(0,-1,0,0),IndexState(0,0,-1,0),IndexState(0,0,0,-1),IndexState(ModelReadings.MaxValue+1,0,0,0),IndexState(0,0,0,ModelReadings.MaxValue+1))
      .foreach(index => assertEquals(refused(f.recordIndex(modelA,minute,index)),"invalid",index.toString))
    assertEquals(refused(f.lastIndex(modelA,modelB,modelA)),"invalid")
    def key(n: Int): AdoptionKey = AdoptionKey("a"*64,adoptedAt.plusSeconds(n.toLong))
    assertEquals(refused(f.read(_.lastIndex((0 to ModelReadings.MaxAdoptions).toList.map(key)))),"invalid")
    assertEquals(f.read(_.lastIndex((1 to ModelReadings.MaxAdoptions).toList.map(key))),Nil)
    // The two ends of an adoption's time are within the bounds.
    List(ManifestLedger.FirstTime,ManifestLedger.LastTime).foreach { at =>
      f.recordIndex(AdoptionKey("c"*64,at),minute,state(3))
      assertEquals(f.lastIndex(AdoptionKey("c"*64,at)),List(AdoptionReading(AdoptionKey("c"*64,at),minute,state(3))))
    }
    assertEquals(f.lastIndex(modelA,modelB),Nil)
  }
  stored("MR: neither an expiry nor a settling touches the adoptions' readings, and a reading of the index under an adoption is no minute and no hour") { fixture =>
    val f=fixture()
    f.unit { readings => readings.record(first,minute,List(count(1),Reading.of(indexPending,5))); readings.recordIndex(modelA,minute,state(10)) }
    f.recordIndex(modelB,minute+1,state(20))
    val kept=List(AdoptionReading(modelA,minute,state(10)),AdoptionReading(modelB,minute+1,state(20)))
    assertEquals(f.minutes(minute,minute+2),List(point(minute,completed,Count(1)),point(minute,indexPending,Level(5,5))))
    f.unit(_.settle(hour))
    assertEquals(f.hours(hour,hour+1),List(point(hour,completed,Count(1)),point(hour,indexPending,Level(5,5))))
    assertEquals(f.lastIndex(modelA,modelB),kept)
    // Everything a store may forget is forgotten: the minutes and the hours to their last.
    while(f.unit(_.expireMinutes(ModelReadings.LastMinute+1))) ()
    while(f.unit(_.expireHours(ModelReadings.LastHour+1))) ()
    assertEquals((f.minutes(minute,minute+2),f.hours(hour,hour+1)),(Nil,Nil))
    assertEquals(f.lastIndex(modelA,modelB),kept)
  }
  stored("MR: a reading of the index under an adoption that the port did not write fails the read that meets it; a read of other adoptions succeeds, and a later reading replaces it") { fixture =>
    val f=fixture()
    f.recordIndex(modelA,minute,state(10))
    f.backend.plantIndex(f.namespace,modelB,minute)
    intercept[IllegalStateException](f.lastIndex(modelA,modelB))
    intercept[IllegalStateException](f.lastIndex(modelB))
    assertEquals(f.lastIndex(modelA,modelAAgain),List(AdoptionReading(modelA,minute,state(10))))
    f.recordIndex(modelB,minute+1,state(20))
    assertEquals(f.lastIndex(modelB),List(AdoptionReading(modelB,minute+1,state(20))))
  }
}
/** The contract on the in-memory readings. */
final class MemoryModelReadingsContractTest extends ModelReadingsContractTest {
  protected def repo = Repo.Dummy
}
