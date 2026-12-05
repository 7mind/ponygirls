package ponygirls.retrieval

import cats.effect.IO
import java.util.concurrent.atomic.{AtomicBoolean,AtomicLong,AtomicLongArray}
import java.util.function.LongBinaryOperator
import scala.util.control.NonFatal

/** A monotonic clock in nanoseconds: the difference of two readings is a duration, and one reading alone says
  * nothing. */
trait MonotonicNanos {
  def read(): Long
}
object MonotonicNanos {
  /** The clock of the process. */
  val system: MonotonicNanos = new MonotonicNanos {
    def read(): Long = System.nanoTime()
  }
}

/** What a call of an annotation model is for. */
enum AnnotationPurpose { case Annotation, McpTest }
/** The tokens an answer of an annotation model reported: of its prompt and of its completion, each zero or more.
  * The two come together: there is no usage of one of them. */
final case class TokenUsage(inputTokens: Long,outputTokens: Long)
/** How a call of an annotation model ended, as its caller is told. */
enum AnnotationCallEnd {
  /** The caller got its answer. `usage`: the tokens the answer reported, None where it reported none. A caller
    * whose provider reported one of the two counters passes None: such a call is counted as one that reported
    * none, so that the calls with usage are exactly those whose tokens are in both sums. */
  case Completed(usage: Option[TokenUsage])
  /** The caller cancelled the call. */
  case Cancelled
  /** The call failed. `code`: the fixed code of its failure where it has one of the shared layer's; None otherwise. */
  case Failed(code: Option[String])
}
/** The marks of one call of an annotation model, in the order and with the meaning of [[EmbeddingCall]]'s. */
trait AnnotationCall {
  def queued: IO[Unit]
  def started: IO[Unit]
  def left: IO[Unit]
  def ended(end: AnnotationCallEnd): IO[Unit]
}

/** What a recorder held when it was drained: the readings of its calls since the drain before, and the whole seconds
  * that passed since then by its clock. */
final case class Drained(seconds: Long,readings: List[Reading])

/** The measurements of a process's model calls: what the marks of every call come to, series by series
  * ([[Series]]), until a writer drains them ([[ModelReadingsWriter]]). `clock` gives every duration.
  *
  * '''What a call is counted as.''' It ends once: completed, cancelled, or failed under the name of its code
  * ([[FailureName.of]]: a code outside the ten is `other`, and no code is ever kept as it came). The sizes and the
  * tokens are those of completed calls. The calls with usage (`usage_calls`) are the completed calls that reported
  * their tokens, an annotation call's of the prompt and of the completion together ([[TokenUsage]]): a call is
  * among them exactly when its tokens are in the sums. The counters of one call are added one after another, so a
  * call that ends while a drain runs can have them in two minutes: a minute can hold tokens without the call that
  * reported them, and the next that call without its tokens. The calls that ended in a minute, whichever way, are its `ended_max`, of
  * each pair and of each role's pairs together ([[Series.ended]]). The wait is observed when a call gets its running slot, of every call that
  * was told `queued` before; the request's time when a call that held a slot completes; the total, from `queued` to
  * the end, when a call that was told `queued` completes. A failed or cancelled call has neither a request time nor
  * a total: its time is its deadline's or its failure's, not the model's. In flight are the calls between `started`
  * and `left`: a caller tells `left` before its slot is free for another call, so the greatest number in flight is
  * never more than the caller's slots. A call that is told its end without `left` (a mark that was lost) leaves its
  * slot there, so that no lost mark keeps a call in flight for ever; a `left` without a `started` is of a call that
  * was never in flight, and changes nothing.
  *
  * '''What a mark costs.''' A read of the clock, a few atomic additions into arrays made with the recorder, a search
  * among sixty bounds, a lookup among eleven names. It takes no lock, waits for nothing, allocates nothing that
  * grows with a request, calls no store and writes no log: a mark is a plain update of the recorder's own state,
  * which neither waits nor cancels, as [[EmbeddingTelemetry]] asks of a mark.
  *
  * '''A mark never fails.''' What goes wrong inside one (a clock that throws or runs backwards, a number below
  * zero, a mark told out of its order or after the call's end) is caught and counted in [[faults]], and that mark is
  * lost; the calls in flight stay right whatever was lost. A number that would add up beyond a `Long` stays at the
  * greatest one and never comes round to a small one. A drain leaves out a reading whose number is beyond what a
  * reading may hold ([[ModelReadings.MaxValue]]), such a sum among them, and counts it the same way: a missing
  * number, never a wrong one.
  *
  * '''Nothing of a request is here''': a mark is given a purpose, numbers and a code. */
final class ModelRecorder(clock: MonotonicNanos) {
  import ModelRecorder.*
  private val cells: Map[ModelPair,AtomicLongArray] = ModelPair.values.map(_ -> new AtomicLongArray(Cells)).toMap
  private val flying: Map[ModelPair,AtomicLong] = ModelPair.values.map(_ -> new AtomicLong).toMap
  private val peaks: Map[ModelPair,AtomicLong] = ModelPair.values.map(_ -> new AtomicLong).toMap
  private val faulted=new AtomicLong
  private val drainedAt=new AtomicLong(clock.read())

  /** The marks that were lost and the readings that were left out since the recorder was made. */
  def faults: Long = faulted.get
  private def guarded(mark: => Unit): Unit = try mark catch { case NonFatal(_) => faulted.incrementAndGet(); () }

  /** The marks of one call. They are told one after another, by whichever thread its fiber runs on. */
  private final class Marks(pair: ModelPair) {
    private val held=cells(pair)
    @volatile private var queuedAt=Option.empty[Long]
    @volatile private var startedAt=Option.empty[Long]
    private val over=new AtomicBoolean
    /** Whether the call gave back the slot it was counted in flight with. */
    private val gone=new AtomicBoolean
    private def add(cell: Int,amount: Long): Unit = { held.accumulateAndGet(cell,amount,Saturating); () }
    private def observe(total: Int,counts: Int,from: Long,until: Long): Unit = {
      val micros=Math.subtractExact(until,from)/NanosAMicro
      require(micros>=0,"a duration below zero")
      add(total,micros)
      add(counts+DurationBounds.place(micros),1L)
    }
    def queued(): Unit = guarded {
      require(!over.get && queuedAt.isEmpty && startedAt.isEmpty,"a mark out of its order")
      queuedAt=Some(clock.read())
    }
    def started(): Unit = guarded {
      require(!over.get && startedAt.isEmpty,"a mark out of its order")
      val now=clock.read()
      startedAt=Some(now)
      val level=flying(pair).incrementAndGet()
      peaks(pair).accumulateAndGet(level,Math.max)
      queuedAt.foreach(observe(WaitTotal,WaitCounts,_,now))
    }
    def left(): Unit = guarded {
      require(!over.get,"a mark out of its order")
      // A call that was never counted in flight has no slot to give back here.
      if(startedAt.nonEmpty) {
        require(gone.compareAndSet(false,true),"a mark out of its order")
        flying(pair).decrementAndGet()
      }
    }
    def ended(end: End): Unit = guarded {
      require(over.compareAndSet(false,true),"a mark after the end of its call")
      // A call that was not told `left` gives its slot back here, before anything that can go wrong: the calls in
      // flight stay right.
      if(startedAt.nonEmpty && gone.compareAndSet(false,true)) flying(pair).decrementAndGet()
      end match {
        case End.Completed(texts,bytes,inputTokens,outputTokens) =>
          require(texts>=0 && bytes>=0 && inputTokens.forall(_>=0) && outputTokens.forall(_>=0),"a number below zero")
          add(Completed,1L)
          add(Texts,texts.toLong)
          add(Bytes,bytes)
          inputTokens.foreach { tokens => add(InputTokens,tokens); add(UsageCalls,1L) }
          outputTokens.foreach(add(OutputTokens,_))
          if(startedAt.nonEmpty || queuedAt.nonEmpty) {
            val now=clock.read()
            startedAt.foreach(observe(RequestTotal,RequestCounts,_,now))
            queuedAt.foreach(observe(TotalTotal,TotalCounts,_,now))
          }
        case End.Cancelled => add(Cancelled,1L)
        case End.Failed(code) => add(Failures+FailureName.of(code).ordinal,1L)
      }
    }
  }

  /** The telemetry of this process's embedding clients. */
  val embedding: EmbeddingTelemetry = new EmbeddingTelemetry {
    def call(purpose: EmbeddingPurpose): IO[EmbeddingCall] = IO {
      val marks=new Marks(purpose match {
        case EmbeddingPurpose.Document => ModelPair.Documents
        case EmbeddingPurpose.Query => ModelPair.Queries
      })
      new EmbeddingCall {
        def queued: IO[Unit] = IO(marks.queued())
        def started: IO[Unit] = IO(marks.started())
        def left: IO[Unit] = IO(marks.left())
        def ended(end: EmbeddingCallEnd): IO[Unit] = IO(marks.ended(end match {
          case EmbeddingCallEnd.Completed(texts,bytes,tokens) => End.Completed(texts,bytes,tokens,None)
          case EmbeddingCallEnd.Cancelled => End.Cancelled
          case EmbeddingCallEnd.Failed(code) => End.Failed(code)
        }))
      }
    }
  }
  /** The marks of a call of the annotation model that begins now, for a caller that makes that request itself. */
  def annotation(purpose: AnnotationPurpose): IO[AnnotationCall] = IO {
    val marks=new Marks(purpose match {
      case AnnotationPurpose.Annotation => ModelPair.Annotation
      case AnnotationPurpose.McpTest => ModelPair.McpTest
    })
    new AnnotationCall {
      def queued: IO[Unit] = IO(marks.queued())
      def started: IO[Unit] = IO(marks.started())
      def left: IO[Unit] = IO(marks.left())
      def ended(end: AnnotationCallEnd): IO[Unit] = IO(marks.ended(end match {
        case AnnotationCallEnd.Completed(usage) => End.Completed(NoTexts,NoBytes,usage.map(_.inputTokens),usage.map(_.outputTokens))
        case AnnotationCallEnd.Cancelled => End.Cancelled
        case AnnotationCallEnd.Failed(code) => End.Failed(code)
      }))
    }
  }

  /** Takes what the recorder holds and leaves it empty: every series that holds something, as the reading of the
    * minute its caller writes, and the seconds since the drain before (since the recorder was made, the first
    * time). Each number is taken and set to zero in one step, so no call is lost and none is counted twice; a call
    * that ends while a drain runs may have its numbers in this drain and the next. A series that holds nothing has
    * no reading. The greatest number in flight starts again at the calls that are in flight now. */
  def drain(): Drained = {
    val now=clock.read()
    val elapsed=now-drainedAt.getAndSet(now)
    val seconds=if(elapsed>=0) (elapsed+NanosASecond/2)/NanosASecond else { faulted.incrementAndGet(); 0L }
    val pairs=ModelPair.values.toList.map { pair =>
      val held=cells(pair)
      def taken(cell: Int): Long = held.getAndSet(cell,0L)
      def histogram(series: Series,total: Int,counts: Int): Option[Reading] = {
        val places=Vector.tabulate(DurationBounds.counts)(place => taken(counts+place))
        val observations=places.foldLeft(0L)(Saturating.applyAsLong)
        val micros=taken(total)
        // A total whose observation is counted after this drain goes with it: it is put back.
        if(observations==0L) { if(micros!=0L) { held.accumulateAndGet(total,micros,Saturating); () }; None }
        else Some(Reading(series,observations,micros,places.reverse.dropWhile(_==0L).reverse))
      }
      val counted=counters.flatMap((measure,cell) => Series.call(pair,measure).map(series => (measure,series,taken(cell))))
      val failed=FailureName.values.toList.map(failure => Series.failed(pair,failure) -> taken(Failures+failure.ordinal))
      // The calls that ended since the drain before: completed, cancelled and failed together.
      val ended=(counted.collect { case (CallMeasure.Completed | CallMeasure.Cancelled,_,number) => number }++failed.map(_._2)).foldLeft(0L)(Saturating.applyAsLong)
      val level=flying(pair).get
      val peak=peaks(pair).getAndSet(level)
      // A call that got its slot between the two lines above is in flight now: the next minute begins with it.
      peaks(pair).accumulateAndGet(flying(pair).get,Math.max)
      val gauges=Series.call(pair,CallMeasure.InFlightMax).map(_ -> peak).toList++Series.call(pair,CallMeasure.EndedMax).map(_ -> ended)
      (pair.role,ended,(counted.map((_,series,number) => series -> number)++failed++gauges).collect { case (series,number) if number!=0L => Reading.of(series,number) }++
        Series.call(pair,CallMeasure.Wait).flatMap(histogram(_,WaitTotal,WaitCounts))++
        Series.call(pair,CallMeasure.Request).flatMap(histogram(_,RequestTotal,RequestCounts))++
        Series.call(pair,CallMeasure.Total).flatMap(histogram(_,TotalTotal,TotalCounts)))
    }
    // Of each role, the calls of its pairs that ended since the drain before, together.
    val roles=ModelRole.values.toList.map(role => Reading.of(Series.ended(role),pairs.collect { case (`role`,ended,_) => ended }.foldLeft(0L)(Saturating.applyAsLong))).filter(_.value!=0L)
    val readings=pairs.flatMap(_._3)++roles
    val (kept,left)=readings.partition(_.wellFormed)
    faulted.addAndGet(left.size.toLong)
    Drained(seconds,kept)
  }
}
object ModelRecorder {
  /** How a call ended, whatever its role. */
  private enum End {
    case Completed(texts: Int,bytes: Long,inputTokens: Option[Long],outputTokens: Option[Long])
    case Cancelled
    case Failed(code: Option[String])
  }
  private val NanosAMicro = 1000L
  private val NanosASecond = 1000000000L
  /** The sum of two numbers that are not negative, or the greatest `Long` where it would be beyond one: the one
    * place where a number of the recorder grows. */
  private val Saturating: LongBinaryOperator = (one,other) => { val sum=one+other; if(sum<0L) Long.MaxValue else sum }
  /** An annotation call sends no texts of an embedding request. */
  private val NoTexts = 0
  private val NoBytes = 0L
  // The places of a pair's numbers in its array.
  private val Completed = 0
  private val Cancelled = 1
  private val Texts = 2
  private val Bytes = 3
  private val InputTokens = 4
  private val OutputTokens = 5
  private val UsageCalls = 6
  private val Failures = 7
  private val WaitTotal = Failures+FailureName.values.length
  private val WaitCounts = WaitTotal+1
  private val RequestTotal = WaitCounts+DurationBounds.counts
  private val RequestCounts = RequestTotal+1
  private val TotalTotal = RequestCounts+DurationBounds.counts
  private val TotalCounts = TotalTotal+1
  private val Cells = TotalCounts+DurationBounds.counts
  /** The counters of a pair that are no failure, each with its place. */
  private val counters: List[(CallMeasure,Int)] = List(CallMeasure.Completed -> Completed,CallMeasure.Cancelled -> Cancelled,CallMeasure.Texts -> Texts,
    CallMeasure.Bytes -> Bytes,CallMeasure.InputTokens -> InputTokens,CallMeasure.OutputTokens -> OutputTokens,CallMeasure.UsageCalls -> UsageCalls)
}
