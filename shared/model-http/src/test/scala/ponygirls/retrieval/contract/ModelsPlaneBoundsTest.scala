package ponygirls.retrieval.contract

import org.http4s.Status
import ponygirls.retrieval.*
import java.nio.charset.StandardCharsets.UTF_8
import scala.concurrent.duration.*

/** The bound of an answer's size, on the in-memory readings: it is the plane's, whatever stores the readings. */
class ModelsPlaneBoundsTest extends munit.FunSuite {
  import PlaneFixtures.*
  override val munitTimeout = 120.seconds
  test("MP: the largest answer is within the bound of an answer's bytes: every series of the set at the greatest number a reading holds, written by two processes in every minute of a day, with every earlier adoption an answer shows") {
    val f=new PlaneFixture(new MemoryReadingsBackend)
    val Max=ModelReadings.MaxValue
    // Every observation beyond the largest bound: a percentile is then the largest number a percentile can be.
    val readings=Series.all.map(series => if(series.kind==SeriesKind.Histogram) Reading(series,Max,Max,Vector.fill(DurationBounds.counts-1)(0L):+Max) else Reading.of(series,Max))
    val minute=minuteOf(Now)
    f.unit(stored => (minute-1445 to minute).foreach(at => List(writer,otherWriter).foreach(stored.record(_,at,readings))))
    f.unit(_.recordIndex(AdoptionKey(wide33.id,at("2026-12-05T13:39:00Z")),minute,IndexState(Max,Max,Max,Max)))
    (0 until 30).foreach(n => f.adopt(if(n%2==0) wide32 else wide33,ManifestSource.Reported,at("2026-12-05T13:10:00Z").plusSeconds(n*60L)))
    val plane=f.plane(f.bound(wide33,ManifestSource.Reported,AdoptionKey(wide33.id,at("2026-12-05T13:39:00Z")),IdentityState.Changed(narrow33,at("2026-12-05T11:48:00Z"))),Some(annotator))
    val day=f.get(plane,history(HistoryRange.Day))
    assertEquals(day.status,Status.Ok)
    // The answer has everything an answer can have: six entries, each with every failure name, and no point without a number.
    val calls=day.json.hcursor.downField("calls").focus.flatMap(_.asArray).getOrElse(Vector.empty)
    assertEquals(calls.size,ModelPair.values.length+ModelRole.values.length)
    assert(calls.forall(_.hcursor.downField("failed").focus.flatMap(_.asObject).exists(_.size==FailureName.values.length)))
    assert(!day.body.contains("null"),"a point without a number")
    val sizes=(Summary::HistoryRange.values.toList.map(history)).map(path => path -> f.get(plane,path).body.getBytes(UTF_8).length)
    assertEquals(sizes.maxBy(_._2)._1,history(HistoryRange.Day))
    sizes.foreach((path,bytes) => assert(bytes<=ModelsPlane.MaxAnswerBytes,s"$path: $bytes bytes"))
    // The bound leaves room for numbers of any size: were every number of this answer the greatest a Long holds, it would still be within it.
    val numbers="[0-9]+".r.findAllIn(day.body).size
    val digits=Long.MaxValue.toString.length
    assert(day.body.getBytes(UTF_8).length+numbers.toLong*digits<=ModelsPlane.MaxAnswerBytes,s"$numbers numbers")
  }
}
