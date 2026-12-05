package ponygirls.retrieval

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.util.concurrent.atomic.AtomicLong
import scala.concurrent.duration.*

/** The recorder against a clock the case moves: every duration it reads is one the case set. */
class ModelRecorderTest extends munit.FunSuite {
  override val munitTimeout = 60.seconds
  /** A monotonic clock that stands still until the case moves it. */
  private final class Moved extends MonotonicNanos {
    private val nanos=new AtomicLong(5000000000L)
    @volatile var broken=false
    def read(): Long = if(broken) throw new IllegalStateException("controlled clock failure") else nanos.get
    def pass(time: FiniteDuration): Unit = { nanos.addAndGet(time.toNanos); () }
  }
  private def series(pair: ModelPair,measure: CallMeasure): Series = Series.call(pair,measure).get
  private val documents=ModelPair.Documents
  private def held(drained: Drained): Map[String,Reading] = drained.readings.map(reading => reading.series.name -> reading).toMap
  private def numbers(drained: Drained): Map[String,Long] = held(drained).view.mapValues(_.value).toMap
  /** A call of documents through all its marks: `wait` in the queue, `request` in its slot. */
  private def completed(recorder: ModelRecorder,clock: Moved,wait: FiniteDuration,request: FiniteDuration,end: EmbeddingCallEnd): Unit =
    recorder.embedding.call(EmbeddingPurpose.Document).flatMap { call =>
      call.queued *> IO(clock.pass(wait)) *> call.started *> IO(clock.pass(request)) *> call.left *> call.ended(end)
    }.unsafeRunSync()

  test("Recorder: a completed call is every number of its pair, and its wait and its request are the clock's, each in the count of the first bound it does not exceed") {
    val clock=new Moved; val recorder=new ModelRecorder(clock)
    completed(recorder,clock,3.millis,250.millis,EmbeddingCallEnd.Completed(2,18,Some(7)))
    clock.pass(61400.millis)
    val drained=recorder.drain()
    // 3 ms is beyond the bound of 2.512 ms and within that of 3.162 ms, the sixth; 250 ms within 251.2 ms, the
    // twenty-fifth; the two together, 253 ms, beyond it and within 316.2 ms, the twenty-sixth.
    assertEquals(held(drained),Map(
      "embedding/documents/completed" -> Reading.of(series(documents,CallMeasure.Completed),1),
      "embedding/documents/texts" -> Reading.of(series(documents,CallMeasure.Texts),2),
      "embedding/documents/bytes" -> Reading.of(series(documents,CallMeasure.Bytes),18),
      "embedding/documents/input_tokens" -> Reading.of(series(documents,CallMeasure.InputTokens),7),
      "embedding/documents/usage_calls" -> Reading.of(series(documents,CallMeasure.UsageCalls),1),
      "embedding/documents/in_flight_max" -> Reading.of(series(documents,CallMeasure.InFlightMax),1),
      "embedding/documents/ended_max" -> Reading.of(series(documents,CallMeasure.EndedMax),1),
      "embedding/all/ended_max" -> Reading.of(Series.ended(ModelRole.Embedding),1),
      "embedding/documents/wait" -> Reading(series(documents,CallMeasure.Wait),1,3000,Vector.fill(5)(0L):+1L),
      "embedding/documents/request" -> Reading(series(documents,CallMeasure.Request),1,250000,Vector.fill(24)(0L):+1L),
      "embedding/documents/total" -> Reading(series(documents,CallMeasure.Total),1,253000,Vector.fill(25)(0L):+1L)))
    // The seconds since the recorder was made, to the nearest: 3 ms, 250 ms and 61.4 s.
    assertEquals(drained.seconds,62L)
    // A drain leaves the recorder empty.
    clock.pass(400.millis)
    assertEquals(recorder.drain(),Drained(0L,Nil))
    assertEquals(recorder.faults,0L)
  }
  test("Recorder: a duration on a bound is in that bound's count, one beyond it in the next, one beyond the last bound in the last count; the bounds are sixty, from 1 ms to 794.3 s, each ten ten times the ten before") {
    val bounds=DurationBounds.micros
    assertEquals(bounds.take(10),Vector(1000L,1259L,1585L,1995L,2512L,3162L,3981L,5012L,6310L,7943L))
    assertEquals((bounds.size,bounds.last,DurationBounds.counts),(60,794300000L,61))
    assertEquals(bounds.drop(10),bounds.dropRight(10).map(_*10))
    assertEquals(bounds,bounds.sorted.distinct)
    assertEquals(List(0L,1L,1000L,1001L,1259L,1260L,794300000L,794300001L,Long.MaxValue).map(DurationBounds.place),List(0,0,0,1,1,2,59,60,60))
    val clock=new Moved; val recorder=new ModelRecorder(clock)
    List(1000.micros,1001.micros,794300.millis,794301.millis,2.days).foreach(request => completed(recorder,clock,Duration.Zero,request,EmbeddingCallEnd.Completed(1,1,None)))
    val drained=held(recorder.drain())
    val request=drained("embedding/documents/request")
    assertEquals(request.value,5L)
    assertEquals(request.buckets.zipWithIndex.filter(_._1>0),Vector(1L->0,1L->1,1L->59,2L->60))
    assertEquals(request.total,1000L+1001L+794300000L+794301000L+2.days.toMicros)
    // No call waited: each wait is in the first count, and the counts after it are not kept; each total is its request.
    assertEquals(drained("embedding/documents/wait"),Reading(series(documents,CallMeasure.Wait),5,0,Vector(5L)))
    assertEquals(drained("embedding/documents/total"),request.copy(series=series(documents,CallMeasure.Total)))
  }
  test("Recorder: a failed call is counted under the name of its code where that is one of the ten, and under other for every other code and for none; no code is a name by itself") {
    val clock=new Moved; val recorder=new ModelRecorder(clock)
    val ten=List("model-timeout","model-transport","model-http","model-json","model-response-bound","model-output","model-busy","model-identity","invalid","config")
    assertEquals(FailureName.values.toList.map(_.code),ten:+"other")
    val others=List(Some("stale-claim"),Some("conflict"),Some("other"),Some("controlled text of a request"),Some(""),Some("MODEL-TIMEOUT"),None)
    (ten.map(Some(_))++others).foreach { code =>
      recorder.embedding.call(EmbeddingPurpose.Query).flatMap(_.ended(EmbeddingCallEnd.Failed(code))).unsafeRunSync()
    }
    val drained=recorder.drain()
    assertEquals(numbers(drained),ten.map(code => s"embedding/queries/failed/$code" -> 1L).toMap+("embedding/queries/failed/other" -> others.size.toLong)+
      ("embedding/queries/ended_max" -> (ten.size+others.size).toLong)+("embedding/all/ended_max" -> (ten.size+others.size).toLong))
    // What a reading names is a series of the set, whatever code the call was told with.
    assert(drained.readings.forall(reading => Series.all.exists(_ eq reading.series)))
    assert(!Series.all.exists(_.name.contains("controlled")))
    assertEquals(recorder.faults,0L)
  }
  test("Recorder: the set of series is closed: ninety-three names, twenty-two for each embedding pair, twenty-one for each annotation pair, one for each role, four of the index and the recorder's") {
    assertEquals(Series.all.size,93)
    assertEquals(Series.all.map(_.name).distinct.size,93)
    assertEquals(Series.all.filter(_.name.contains("/all/")).map(_.name),List("embedding/all/ended_max","annotation/all/ended_max"))
    assertEquals(Series.all.count(_.name.startsWith("embedding/documents/")),22)
    assertEquals(Series.all.count(_.name.startsWith("embedding/queries/")),22)
    assertEquals(Series.all.count(_.name.startsWith("annotation/annotation/")),21)
    assertEquals(Series.all.count(_.name.startsWith("annotation/mcp-test/")),21)
    assertEquals(ModelPair.values.toList.flatMap(pair => List(CallMeasure.Wait,CallMeasure.Request,CallMeasure.Total).map(series(pair,_).name)).count(Series.named(_).nonEmpty),12)
    assertEquals(Series.all.takeRight(5).map(_.name),List("index/sources","index/embedded","index/pending","index/failed","recorder/minute"))
    assertEquals(Series.call(ModelPair.Annotation,CallMeasure.Texts),None)
    assertEquals(Series.call(ModelPair.McpTest,CallMeasure.Bytes),None)
    assertEquals(Series.call(ModelPair.Queries,CallMeasure.OutputTokens),None)
    Series.all.foreach(series => assert(Series.named(series.name).exists(_ eq series)))
    assertEquals(Series.named("embedding/documents/failed/stale-claim"),None)
    assertEquals(Series.all.map(_.kind).groupBy(identity).view.mapValues(_.size).toMap,
      Map(SeriesKind.Counter -> 66,SeriesKind.ProcessGauge -> 10,SeriesKind.Histogram -> 12,SeriesKind.StoreGauge -> 4,SeriesKind.Presence -> 1))
  }
  test("Recorder: a call that leaves the queue, a cancelled call and a failed call have neither a request time nor a total; a call's wait is observed when it gets its slot, whatever ends it") {
    val clock=new Moved; val recorder=new ModelRecorder(clock)
    // Left the queue without a slot.
    recorder.embedding.call(EmbeddingPurpose.Document).flatMap(call => call.queued *> IO(clock.pass(40.millis)) *> call.ended(EmbeddingCallEnd.Cancelled)).unsafeRunSync()
    // Got its slot after 2 ms and failed in it; got its slot at once and was cancelled in it.
    completed(recorder,clock,2.millis,9.seconds,EmbeddingCallEnd.Failed(Some("model-timeout")))
    completed(recorder,clock,Duration.Zero,7.seconds,EmbeddingCallEnd.Cancelled)
    val drained=held(recorder.drain())
    assertEquals(drained.keySet,Set("embedding/documents/cancelled","embedding/documents/failed/model-timeout","embedding/documents/in_flight_max","embedding/documents/ended_max","embedding/all/ended_max","embedding/documents/wait"))
    assertEquals((drained("embedding/documents/cancelled").value,drained("embedding/documents/ended_max").value,drained("embedding/all/ended_max").value),(2L,3L,3L))
    assertEquals(drained("embedding/documents/wait"),Reading(series(documents,CallMeasure.Wait),2,2000,Vector(1L,0L,0L,0L,1L)))
  }
  test("Recorder: the greatest number in flight is of the minute: it starts each minute at the calls that are in flight then, and a minute without a call in flight has no reading of it") {
    val clock=new Moved; val recorder=new ModelRecorder(clock)
    def inFlight(): Option[Long] = numbers(recorder.drain()).get("embedding/queries/in_flight_max")
    val calls=List.fill(3)(recorder.embedding.call(EmbeddingPurpose.Query).flatTap(call => call.queued *> call.started).unsafeRunSync())
    def end(call: EmbeddingCall): Unit = call.ended(EmbeddingCallEnd.Completed(1,1,None)).unsafeRunSync()
    assertEquals(inFlight(),Some(3L))
    end(calls(0))
    // The minute began with three in flight.
    assertEquals(inFlight(),Some(3L))
    assertEquals(inFlight(),Some(2L))
    end(calls(1)); end(calls(2))
    assertEquals(inFlight(),Some(2L))
    assertEquals(inFlight(),None)
    // A call that was refused before it got a slot was never in flight.
    recorder.embedding.call(EmbeddingPurpose.Query).flatMap(_.ended(EmbeddingCallEnd.Failed(Some("model-busy")))).unsafeRunSync()
    assertEquals(inFlight(),None)
  }
  test("Recorder: a call is in flight from started to left: one that left its slot and was not told its end is not in flight, one that is told its end without left gives its slot back there, and a left without a start, a second left and a left after the end give nothing back") {
    val clock=new Moved; val recorder=new ModelRecorder(clock)
    def marks: EmbeddingCall = recorder.embedding.call(EmbeddingPurpose.Query).unsafeRunSync()
    def peak(): Option[Long] = numbers(recorder.drain()).get("embedding/queries/in_flight_max")
    // One call left its slot and waits for its end; the next has the slot: one in flight, never two.
    val (one,two)=(marks,marks)
    (one.queued *> one.started *> one.left *> two.queued *> two.started).unsafeRunSync()
    assertEquals(peak(),Some(1L))
    (one.ended(EmbeddingCallEnd.Completed(1,4,None)) *> two.left *> two.ended(EmbeddingCallEnd.Cancelled)).unsafeRunSync()
    // The minute began with the second call in flight, and ends with none.
    assertEquals((peak(),peak()),(Some(1L),None))
    assertEquals(recorder.faults,0L)
    // An end without left (the mark was lost) gives the slot back.
    val lost=marks
    (lost.queued *> lost.started *> lost.ended(EmbeddingCallEnd.Failed(None))).unsafeRunSync()
    assertEquals((peak(),peak()),(Some(1L),None))
    assertEquals(recorder.faults,0L)
    // A left without a start is of a call that was never in flight: nothing is given back, and it is no fault.
    val never=marks
    (never.queued *> never.left *> never.ended(EmbeddingCallEnd.Cancelled)).unsafeRunSync()
    val held=marks
    (held.queued *> held.started).unsafeRunSync()
    assertEquals((peak(),recorder.faults),(Some(1L),0L))
    // A second left and a left after the end are faults, and give nothing back a second time: the call that holds its slot stays in flight.
    val twice=marks
    (twice.queued *> twice.started *> twice.left *> twice.left *> twice.ended(EmbeddingCallEnd.Cancelled) *> twice.left).unsafeRunSync()
    assertEquals(recorder.faults,2L)
    assertEquals(peak(),Some(2L))
    assertEquals(peak(),Some(1L))
    (held.left *> held.ended(EmbeddingCallEnd.Cancelled)).unsafeRunSync()
    assertEquals((peak(),peak()),(Some(1L),None))
  }
  test("Recorder: the calls of the annotation model are in flight from started to left, as the embedding model's are") {
    val clock=new Moved; val recorder=new ModelRecorder(clock)
    def peak(): Option[Long] = numbers(recorder.drain()).get("annotation/annotation/in_flight_max")
    val (one,two)=(recorder.annotation(AnnotationPurpose.Annotation).unsafeRunSync(),recorder.annotation(AnnotationPurpose.Annotation).unsafeRunSync())
    (one.queued *> one.started *> one.left *> two.queued *> two.started).unsafeRunSync()
    assertEquals(peak(),Some(1L))
    (one.ended(AnnotationCallEnd.Completed(Some(TokenUsage(3,4)))) *> two.left *> two.ended(AnnotationCallEnd.Cancelled)).unsafeRunSync()
    assertEquals((peak(),peak(),recorder.faults),(Some(1L),None,0L))
  }
  test("Recorder: calls that end on many fibers while drains go on are each counted once: the drains add up to the calls that were made") {
    val recorder=new ModelRecorder(MonotonicNanos.system)
    val Fibers=8; val Calls=4000
    val one=recorder.embedding.call(EmbeddingPurpose.Document).flatMap(call => call.queued *> call.started *> call.ended(EmbeddingCallEnd.Completed(3,11,Some(5))))
    val work=(1 to Fibers).toList.parTraverse_(_ => one.replicateA_(Calls))
    val drains=(for {
      running <- work.start
      during <- IO(recorder.drain()).flatMap(drained => IO.cede.as(drained)).replicateA(200)
      _ <- running.joinWithNever
      last <- IO(recorder.drain())
    } yield during:+last).unsafeRunSync()
    val made=(Fibers*Calls).toLong
    def sum(name: String): Long = drains.flatMap(_.readings).filter(_.series.name==name).map(_.value).sum
    assertEquals(sum("embedding/documents/completed"),made)
    assertEquals(sum("embedding/documents/texts"),made*3)
    assertEquals(sum("embedding/documents/bytes"),made*11)
    assertEquals(sum("embedding/documents/input_tokens"),made*5)
    assertEquals(sum("embedding/documents/usage_calls"),made)
    assertEquals(sum("embedding/documents/wait"),made)
    assertEquals(sum("embedding/documents/request"),made)
    assertEquals(sum("embedding/documents/total"),made)
    // The calls that ended in each drain's span add up to the calls made, too.
    assertEquals(sum("embedding/documents/ended_max"),made)
    assertEquals(sum("embedding/all/ended_max"),made)
    // Every reading of every drain is one a store takes, and nothing is in flight at the end.
    assert(drains.flatMap(_.readings).forall(_.wellFormed))
    assertEquals(numbers(recorder.drain()).get("embedding/documents/in_flight_max"),None)
    assertEquals(recorder.faults,0L)
  }
  test("Recorder: the calls that ended in a minute are counted for each pair and for each role's pairs together, whichever way they ended; a minute without an ended call has neither") {
    val clock=new Moved; val recorder=new ModelRecorder(clock)
    def ended(purpose: EmbeddingPurpose,end: EmbeddingCallEnd): Unit = recorder.embedding.call(purpose).flatMap(call => call.queued *> call.started *> call.left *> call.ended(end)).unsafeRunSync()
    def figures(): Map[String,Long] = numbers(recorder.drain()).view.filterKeys(_.endsWith("ended_max")).toMap
    // A minute of three calls of documents and one of queries, then one of one and five: the role's figure of each is the sum.
    List(EmbeddingCallEnd.Completed(1,4,None),EmbeddingCallEnd.Cancelled,EmbeddingCallEnd.Failed(None)).foreach(ended(EmbeddingPurpose.Document,_))
    ended(EmbeddingPurpose.Query,EmbeddingCallEnd.Completed(1,4,None))
    assertEquals(figures(),Map("embedding/documents/ended_max" -> 3L,"embedding/queries/ended_max" -> 1L,"embedding/all/ended_max" -> 4L))
    ended(EmbeddingPurpose.Document,EmbeddingCallEnd.Cancelled)
    (1 to 5).foreach(_ => ended(EmbeddingPurpose.Query,EmbeddingCallEnd.Failed(Some("model-busy"))))
    assertEquals(figures(),Map("embedding/documents/ended_max" -> 1L,"embedding/queries/ended_max" -> 5L,"embedding/all/ended_max" -> 6L))
    // A call that is in flight has not ended.
    val held=recorder.embedding.call(EmbeddingPurpose.Query).unsafeRunSync()
    (held.queued *> held.started).unsafeRunSync()
    assertEquals(figures(),Map.empty[String,Long])
    recorder.annotation(AnnotationPurpose.McpTest).flatMap(_.ended(AnnotationCallEnd.Cancelled)).unsafeRunSync()
    assertEquals(figures(),Map("annotation/mcp-test/ended_max" -> 1L,"annotation/all/ended_max" -> 1L))
  }
  test("Recorder: the calls of the annotation model are of their own pairs, with the tokens of the prompt and of the completion and no texts") {
    val clock=new Moved; val recorder=new ModelRecorder(clock)
    def call(purpose: AnnotationPurpose,end: AnnotationCallEnd): Unit =
      recorder.annotation(purpose).flatMap(call => call.queued *> call.started *> IO(clock.pass(2.seconds)) *> call.ended(end)).unsafeRunSync()
    call(AnnotationPurpose.Annotation,AnnotationCallEnd.Completed(Some(TokenUsage(1200,300))))
    call(AnnotationPurpose.Annotation,AnnotationCallEnd.Completed(None))
    call(AnnotationPurpose.Annotation,AnnotationCallEnd.Completed(None))
    call(AnnotationPurpose.McpTest,AnnotationCallEnd.Failed(Some("model-http")))
    call(AnnotationPurpose.McpTest,AnnotationCallEnd.Cancelled)
    assertEquals(numbers(recorder.drain()),Map(
      "annotation/annotation/completed" -> 3L,"annotation/annotation/input_tokens" -> 1200L,"annotation/annotation/usage_calls" -> 1L,
      "annotation/annotation/output_tokens" -> 300L,"annotation/annotation/in_flight_max" -> 1L,"annotation/annotation/ended_max" -> 3L,"annotation/annotation/wait" -> 3L,
      "annotation/annotation/request" -> 3L,"annotation/annotation/total" -> 3L,"annotation/mcp-test/failed/model-http" -> 1L,"annotation/mcp-test/cancelled" -> 1L,
      "annotation/mcp-test/in_flight_max" -> 1L,"annotation/mcp-test/ended_max" -> 2L,"annotation/mcp-test/wait" -> 2L,"annotation/all/ended_max" -> 5L))
  }
  test("Recorder: the token sums of a minute are of exactly its calls with usage: a completed call that reported its tokens adds to the calls with usage and to both sums, zeros among them, and one that reported none adds to none of the three") {
    val clock=new Moved; val recorder=new ModelRecorder(clock)
    def call(end: AnnotationCallEnd): Unit = recorder.annotation(AnnotationPurpose.Annotation).flatMap(call => call.queued *> call.started *> call.ended(end)).unsafeRunSync()
    /** Of the minute that ends here: the completed calls, those with usage, and the sums of their two counters. */
    def minute(): (Long,Long,Long,Long) = {
      val held=numbers(recorder.drain())
      def of(measure: String): Long = held.getOrElse(s"annotation/annotation/$measure",0L)
      (of("completed"),of("usage_calls"),of("input_tokens"),of("output_tokens"))
    }
    call(AnnotationCallEnd.Completed(Some(TokenUsage(120,60))))
    assertEquals(minute(),(1L,1L,120L,60L))
    // No usage: none was reported, or one of the two counters alone, which its caller passes as none. An end
    // cannot say half a usage.
    call(AnnotationCallEnd.Completed(None))
    assertEquals(minute(),(1L,0L,0L,0L))
    // A minute of both kinds: the sums are of the three calls with usage, one of which reported zeros.
    List(AnnotationCallEnd.Completed(Some(TokenUsage(120,60))),AnnotationCallEnd.Completed(None),AnnotationCallEnd.Completed(Some(TokenUsage(0,0))),AnnotationCallEnd.Completed(None),
      AnnotationCallEnd.Completed(Some(TokenUsage(1000,7))),AnnotationCallEnd.Cancelled,AnnotationCallEnd.Failed(None)).foreach(call)
    assertEquals(minute(),(5L,3L,1120L,67L))
  }
  test("Recorder: a mark never fails: a clock that throws, a clock that runs backwards, a number below zero and a mark after the end are counted as faults, and the calls in flight stay right") {
    val clock=new Moved; val recorder=new ModelRecorder(clock)
    def marks: EmbeddingCall = recorder.embedding.call(EmbeddingPurpose.Document).unsafeRunSync()
    // A clock that throws at every mark: nothing is raised, the call was never in flight and is counted as completed.
    val blind=marks
    clock.broken=true
    (blind.queued *> blind.started *> blind.ended(EmbeddingCallEnd.Completed(1,4,None))).unsafeRunSync()
    clock.broken=false
    assertEquals(recorder.faults,2L)
    assertEquals(numbers(recorder.drain()),Map("embedding/documents/completed" -> 1L,"embedding/documents/texts" -> 1L,"embedding/documents/bytes" -> 4L,"embedding/documents/ended_max" -> 1L,"embedding/all/ended_max" -> 1L))
    // A clock that runs backwards between two marks: the duration is lost, the slot is counted and given back.
    val backwards=marks
    (backwards.queued *> IO(clock.pass(Duration.Zero-1.second)) *> backwards.started *> IO(clock.pass(Duration.Zero-1.second)) *> backwards.ended(EmbeddingCallEnd.Completed(1,4,None))).unsafeRunSync()
    assertEquals(recorder.faults,4L)
    clock.pass(3.seconds)
    assertEquals(numbers(recorder.drain()).get("embedding/documents/in_flight_max"),Some(1L))
    assertEquals(numbers(recorder.drain()).get("embedding/documents/in_flight_max"),None)
    // Numbers below zero: the end is not counted, the slot is given back.
    List(EmbeddingCallEnd.Completed(-1,4,None),EmbeddingCallEnd.Completed(1,-4,None),EmbeddingCallEnd.Completed(1,4,Some(-7))).foreach { end =>
      val call=marks
      (call.queued *> call.started *> call.ended(end)).unsafeRunSync()
    }
    assertEquals(recorder.faults,7L)
    assertEquals(numbers(recorder.drain()),Map("embedding/documents/in_flight_max" -> 1L,"embedding/documents/wait" -> 3L))
    assertEquals(numbers(recorder.drain()),Map.empty[String,Long])
    // A second end, and a mark after the end, are lost: the call is counted once.
    val twice=marks
    (twice.ended(EmbeddingCallEnd.Cancelled) *> twice.ended(EmbeddingCallEnd.Cancelled) *> twice.queued *> twice.started).unsafeRunSync()
    assertEquals(recorder.faults,10L)
    assertEquals(numbers(recorder.drain()),Map("embedding/documents/cancelled" -> 1L,"embedding/documents/ended_max" -> 1L,"embedding/all/ended_max" -> 1L))
  }
  test("Recorder: a drain leaves out a reading whose number is beyond what a reading may hold, counts it as a fault, and gives every other reading") {
    val clock=new Moved; val recorder=new ModelRecorder(clock)
    val beyond=ModelReadings.MaxValue+1
    completed(recorder,clock,Duration.Zero,1.second,EmbeddingCallEnd.Completed(2,beyond,Some(Long.MaxValue)))
    completed(recorder,clock,Duration.Zero,1.second,EmbeddingCallEnd.Completed(2,1,Some(Long.MaxValue)))
    val drained=numbers(recorder.drain())
    // The bytes are beyond the greatest number; the tokens, added, are beyond a Long.
    assertEquals(drained.keySet,Set("embedding/documents/completed","embedding/documents/texts","embedding/documents/usage_calls","embedding/documents/in_flight_max","embedding/documents/ended_max","embedding/all/ended_max",
      "embedding/documents/wait","embedding/documents/request","embedding/documents/total"))
    assertEquals(recorder.faults,2L)
    completed(recorder,clock,Duration.Zero,1.second,EmbeddingCallEnd.Completed(1,ModelReadings.MaxValue,None))
    assertEquals(numbers(recorder.drain()).get("embedding/documents/bytes"),Some(ModelReadings.MaxValue))
    assertEquals(recorder.faults,2L)
  }
  test("Recorder: numbers that add up beyond a Long stay at its greatest and are left out as a fault: they never come round to a small number that looks like a reading") {
    val clock=new Moved; val recorder=new ModelRecorder(clock)
    // Thirty-two counts of 2^59 are 2^64, which a Long that wraps takes for nothing; one more token would make it 1.
    val Huge=1L<<59
    (1 to 32).foreach(_ => completed(recorder,clock,Duration.Zero,Duration.Zero,EmbeddingCallEnd.Completed(1,1,Some(Huge))))
    completed(recorder,clock,Duration.Zero,Duration.Zero,EmbeddingCallEnd.Completed(1,1,Some(1L)))
    val drained=numbers(recorder.drain())
    assertEquals(drained.get("embedding/documents/input_tokens"),None)
    assertEquals(recorder.faults,1L)
    assertEquals((drained("embedding/documents/completed"),drained("embedding/documents/usage_calls"),drained("embedding/documents/bytes")),(33L,33L,33L))
    // The cell was emptied with the drain: the next minute's tokens are its own.
    completed(recorder,clock,Duration.Zero,Duration.Zero,EmbeddingCallEnd.Completed(1,1,Some(7L)))
    assertEquals(numbers(recorder.drain()).get("embedding/documents/input_tokens"),Some(7L))
    assertEquals(recorder.faults,1L)
  }
  test("Recorder: through the shared client a call is in flight while it holds its slot and no longer: with one slot, a call that is told its end late is not counted beside the call that has the slot after it") {
    import cats.effect.Deferred
    import org.http4s.{HttpApp,Response,Status}
    import org.http4s.client.Client
    val clock=new Moved; val recorder=new ModelRecorder(clock)
    val credential=java.nio.file.Files.createTempFile("controlled-recorder-credential",".txt")
    try {
      val app: HttpApp[IO]=cats.data.Kleisli(_ => IO.pure(Response[IO](Status.Ok).withEntity("""{"data":[{"index":0,"embedding":[1,0,0]}]}""")))
      val endpoint=EmbeddingEndpoint("http://localhost/fixture","controlled","immutable-v1",3,false,"doc:","query:","cosine",credential.toString,15.seconds,4096,4,4096,8192)
      val peak=(for {
        reached <- Deferred[IO,Unit]
        gate <- Deferred[IO,Unit]
        begun=new java.util.concurrent.atomic.AtomicInteger
        // The recorder's marks, but the first call's end waits for the case. A mark that waits is the case's own (the
        // contract forbids one): it holds the first call between the moment it gave its slot back and its end.
        telemetry=new EmbeddingTelemetry {
          def call(purpose: EmbeddingPurpose): IO[EmbeddingCall] = recorder.embedding.call(purpose).map { inner =>
            val first=begun.incrementAndGet()==1
            new EmbeddingCall {
              def queued: IO[Unit] = inner.queued
              def started: IO[Unit] = inner.started
              def left: IO[Unit] = inner.left
              def ended(end: EmbeddingCallEnd): IO[Unit] = IO.whenA(first)(reached.complete(()).void *> gate.get) *> inner.ended(end)
            }
          }
        }
        client <- EmbeddingClient.make(Client.fromHttpApp(app),endpoint,1,1,telemetry)
        one <- client.query("one").start
        _ <- reached.get
        // The first call has its answer and its slot is free; the second takes the slot and ends.
        _ <- client.query("two")
        seen <- IO(numbers(recorder.drain()).get("embedding/queries/in_flight_max"))
        _ <- gate.complete(())
        _ <- one.joinWithNever
      } yield seen).unsafeRunSync()
      assertEquals(peak,Some(1L))
      assertEquals(numbers(recorder.drain()).get("embedding/queries/completed"),Some(1L))
      assertEquals(recorder.faults,0L)
    } finally { java.nio.file.Files.delete(credential); () }
  }
  test("Recorder: through the shared client a call is measured by the recorder's clock and sized by the client; a recorder whose clock throws fails no call") {
    import org.http4s.{HttpApp,Response,Status}
    import org.http4s.client.Client
    val clock=new Moved; val recorder=new ModelRecorder(clock)
    val credential=java.nio.file.Files.createTempFile("controlled-recorder-credential",".txt")
    try {
      val app: HttpApp[IO]=cats.data.Kleisli(_ => IO(clock.pass(80.millis)).as(Response[IO](Status.Ok).withEntity("""{"data":[{"index":0,"embedding":[1,0,0]}],"usage":{"prompt_tokens":4}}""")))
      val endpoint=EmbeddingEndpoint("http://localhost/fixture","controlled","immutable-v1",3,false,"doc:","query:","cosine",credential.toString,15.seconds,4096,4,4096,8192)
      val client=EmbeddingClient.make(Client.fromHttpApp(app),endpoint,1,0,recorder.embedding).unsafeRunSync()
      assertEquals(client.query("one").unsafeRunSync(),List(1.0,0.0,0.0))
      assertEquals(intercept[RetrievalError](client.documents(List.fill(5)("one")).unsafeRunSync()).code,"invalid")
      val drained=held(recorder.drain())
      assertEquals(drained.view.mapValues(_.value).toMap,Map("embedding/queries/completed" -> 1L,"embedding/queries/texts" -> 1L,"embedding/queries/bytes" -> 9L,
        "embedding/queries/input_tokens" -> 4L,"embedding/queries/usage_calls" -> 1L,"embedding/queries/in_flight_max" -> 1L,"embedding/queries/ended_max" -> 1L,
        "embedding/queries/wait" -> 1L,"embedding/queries/request" -> 1L,"embedding/queries/total" -> 1L,"embedding/documents/failed/invalid" -> 1L,"embedding/documents/ended_max" -> 1L,"embedding/all/ended_max" -> 2L))
      assertEquals((drained("embedding/queries/request").total,drained("embedding/queries/total").total),(80000L,80000L))
      clock.broken=true
      assertEquals(client.query("two").unsafeRunSync(),List(1.0,0.0,0.0))
      clock.broken=false
      assert(recorder.faults>0L)
    } finally { java.nio.file.Files.delete(credential); () }
  }
}
