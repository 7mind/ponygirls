package ponygirls.retrieval.contract

import io.circe.Json
import ponygirls.retrieval.*
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files,Path}
import java.time.Instant
import scala.concurrent.duration.*

/** The example answers of the models' plane that the Models view's tests read:
  * `shared/model-http/src/test/resources/models-answer-examples.json` holds, under each name below, exactly what the
  * plane answers for the inputs that name's case builds. The names are a contract between the plane's suite and the
  * view's: a name is not changed or taken away without the view's unit.
  *
  * The model names are public ones, as the mockups show them; every other value is made up (the counts, the time
  * 2026-12-05 14:02:30 UTC), and nothing of a host, a deployment, an account or a session is in the file. A case of
  * [[ModelsPlaneContract]] builds each answer on its store and compares it with the file. When an answer changes on
  * purpose, the file is written again by [[main]] and committed with the change. */
private[retrieval] object ModelsAnswerExamples {
  import PlaneFixtures.*
  import ManifestSource.{Declared,Reported}
  val Resource = "models-answer-examples.json"
  /** A named answer: what the plane answers, as JSON, for the inputs `build` gives a fixture. */
  final case class Example(name: String,build: PlaneFixture => Json)

  private val minute=minuteOf(Now)
  private val hour=hourOf(Now)
  private def index(embedded: Long,pending: Long): Option[IndexState] = Some(IndexState(embedded+pending+3,embedded,pending,3))
  private def completed(texts: Int): EmbeddingCallEnd = EmbeddingCallEnd.Completed(texts,texts*40L,Some(texts*11L))
  /** The last three adoptions of the mockups' Chronicle, the newest first: 256 dimensions since the evening before,
    * 768 on the newer runtime before that, and the first on the older runtime. */
  private def threeAdoptions(f: PlaneFixture): Unit = {
    f.adopt(wide32,Reported,at("2026-10-01T09:00:00Z")); f.adopt(wide33,Reported,at("2026-11-26T10:05:00Z")); f.adopt(narrow33,Reported,at("2026-12-04T22:00:00Z")); ()
  }
  /** The readings of the index under the two earlier adoptions, and the index's state of the minute before now, as
    * the process bound under the adoption in use wrote it. */
  private def counted(f: PlaneFixture): Unit = f.unit { readings =>
    readings.recordIndex(AdoptionKey(wide32.id,at("2026-10-01T09:00:00Z")),minuteOf(at("2026-11-26T10:04:00Z")),IndexState(5700012,5699870,140,2))
    readings.recordIndex(AdoptionKey(wide33.id,at("2026-11-26T10:05:00Z")),minuteOf(at("2026-12-04T21:59:00Z")),IndexState(5812443,5812101,330,12))
    f.process(writer).write(readings,minute-1,Some(IndexState(5812443,1801857,4010583,3)))
    readings.recordIndex(narrowAdoption,minute-1,IndexState(5812443,1801857,4010583,3))
  }
  private def summary(binding: PlaneFixture => Option[ModelsBinding],annotation: Option[AnnotationModel])(prepare: PlaneFixture => Unit): PlaneFixture => Json =
    f => { prepare(f); f.ok(f.plane(binding(f),annotation),Summary) }
  private def past(range: HistoryRange)(prepare: PlaneFixture => Unit): PlaneFixture => Json =
    f => { prepare(f); f.ok(f.plane(f.bound(narrow33,Reported,narrowAdoption,IdentityState.Verified(at("2026-12-05T14:02:18Z"))),None),history(range)) }

  /** Calls of both purposes in the minutes `from` to `until` that `recorded` admits, by a fixed pattern of the
    * minute's number: documents in batches, queries one by one, now and then a failure, a cancellation, a wait. */
  private def traffic(f: PlaneFixture,readings: ModelReadings,from: Long,until: Long,recorded: Long => Boolean): Unit = {
    val process=f.process(writer)
    (from until until).filter(recorded).foreach { at =>
      val k=Math.floorMod(at,1000L).toInt
      (0 until k%4).foreach(n => process.embedded(EmbeddingPurpose.Document,(k%3).millis,(40+(k*7+n*13)%160).millis,completed(2+(k+n)%5)))
      (0 until (k/2)%3).foreach(n => process.embedded(EmbeddingPurpose.Query,Duration.Zero,(12+(k*5+n*3)%30).millis,completed(1)))
      if(k%17==0) process.embedded(EmbeddingPurpose.Document,2.millis,3.seconds,EmbeddingCallEnd.Failed(Some("model-timeout")))
      if(k%29==0) process.embedded(EmbeddingPurpose.Query,Duration.Zero,90.millis,EmbeddingCallEnd.Failed(Some("model-http")))
      if(k%41==0) process.embedded(EmbeddingPurpose.Query,1.millis,5.millis,EmbeddingCallEnd.Cancelled)
      process.write(readings,at,index(5812000+at%400,(at*37)%520))
    }
  }
  /** Minutes of an hour range: two recorded minutes an hour, each hour settled. */
  private def settledTraffic(f: PlaneFixture,from: Long,until: Long,recorded: Long => Boolean): Unit = f.unit { readings =>
    (from until until).filter(recorded).foreach { at =>
      traffic(f,readings,at*60,at*60+60,minuteOfHour => minuteOfHour%30==7)
      readings.settle(at)
    }
  }
  /** Every member an answer can have: the four pairs, each with every failure name once, in every minute of the
    * day's range up to the minute in progress. */
  private def everything(f: PlaneFixture): Unit = f.unit { readings =>
    val process=f.process(writer)
    val failures=FailureName.values.toList
    // The range of a day ends with the five minutes that hold now, and begins 288 such steps before that end.
    val first=Math.floorDiv(minute,5L)*5+5-1440
    (first until minute).foreach { at =>
      val k=Math.floorMod(at,1000L).toInt
      val failed=failures.lift((at-first).toInt).map(_.code)
      List(EmbeddingPurpose.Document,EmbeddingPurpose.Query).foreach { purpose =>
        process.embedded(purpose,(k%3).millis,(20+k%50).millis,completed(1+k%3))
        failed.foreach(code => process.embedded(purpose,Duration.Zero,1.millis,EmbeddingCallEnd.Failed(Some(code))))
        if(k%97==0) process.embedded(purpose,Duration.Zero,1.millis,EmbeddingCallEnd.Cancelled)
      }
      List(AnnotationPurpose.Annotation,AnnotationPurpose.McpTest).foreach { purpose =>
        process.annotated(purpose,(k%2).millis,(900+k).millis,AnnotationCallEnd.Completed(Some(TokenUsage(800L+k,120L+k%40))))
        failed.foreach(code => process.annotated(purpose,Duration.Zero,1.millis,AnnotationCallEnd.Failed(Some(code))))
        if(k%97==0) process.annotated(purpose,Duration.Zero,1.millis,AnnotationCallEnd.Cancelled)
      }
      process.write(readings,at,index(5812000,at%300))
    }
  }

  /** Calls of the annotation model in the minutes `from` to `until`, both purposes, by a fixed pattern of the
    * minute's number. Most completed calls report their tokens; now and then one completes without (a provider that
    * sent no usage), and in the minutes of every seventh point of five minutes none reports any: such a point has
    * completed calls and no call with usage. */
  private def annotations(f: PlaneFixture,readings: ModelReadings,from: Long,until: Long): Unit = {
    val process=f.process(writer)
    (from until until).foreach { at =>
      val k=Math.floorMod(at,1000L).toInt
      val silent=Math.floorMod(Math.floorDiv(at,5L),7L)==3L
      def completed(n: Int): AnnotationCallEnd =
        if(silent || (k+n)%4==0) AnnotationCallEnd.Completed(None) else AnnotationCallEnd.Completed(Some(TokenUsage(700L+(k*13+n*29)%900,90L+(k*7+n*11)%60)))
      (0 until 1+k%3).foreach(n => process.annotated(AnnotationPurpose.Annotation,(k%2).millis,(800+(k*17+n*31)%1500).millis,completed(n)))
      if(k%6==0) process.annotated(AnnotationPurpose.McpTest,Duration.Zero,(300+k%200).millis,completed(2))
      if(k%53==0) process.annotated(AnnotationPurpose.Annotation,Duration.Zero,2.seconds,AnnotationCallEnd.Failed(Some("model-timeout")))
      process.write(readings,at,index(5812101,0))
    }
  }

  val all: List[Example] = List(
    Example("summary/no-embedding",summary(_ => None,None)(_ => ())),
    Example("summary/declared",summary(_.bound(declared,Declared,AdoptionKey(declared.id,at("2026-11-20T08:30:00Z")),IdentityState.Declared),None) { f =>
      f.process(writer).minuteUnder(AdoptionKey.of(f.adopt(declared,Declared,at("2026-11-20T08:30:00Z"))),minute-1,IndexState(281,278,0,3))
    }),
    Example("summary/verified",summary(_.bound(narrow33,Reported,narrowAdoption,IdentityState.Verified(at("2026-12-05T14:02:18Z"))),Some(annotator)) { f => threeAdoptions(f); counted(f) }),
    Example("summary/unverified",summary(_.bound(narrow33,Reported,narrowAdoption,IdentityState.Unverified(at("2026-12-05T13:40:00Z"))),None) { f => threeAdoptions(f); counted(f) }),
    Example("summary/changed",summary(_.bound(wide32,Reported,AdoptionKey(wide32.id,at("2026-11-26T10:05:00Z")),IdentityState.Changed(narrow33,at("2026-12-05T11:48:00Z"))),None) { f =>
      f.process(writer).minuteUnder(AdoptionKey.of(f.adopt(wide32,Reported,at("2026-11-26T10:05:00Z"))),minute-1,IndexState(5812443,5812101,330,12))
    }),
    // A process that holds its binding while another adopted: it goes on reading the index under its own adoption, by now an earlier one.
    Example("summary/adopted-elsewhere",summary(_.bound(wide33,Reported,AdoptionKey(wide33.id,at("2026-11-26T10:05:00Z")),IdentityState.Verified(at("2026-12-05T14:02:18Z"))),None) { f =>
      threeAdoptions(f); counted(f)
      f.process(otherWriter).minuteUnder(AdoptionKey(wide33.id,at("2026-11-26T10:05:00Z")),minute-1,IndexState(5812443,5812101,330,12))
    }),
    Example("summary/index-not-read",summary(_.bound(narrow33,Reported,AdoptionKey(narrow33.id,at("2026-12-05T14:01:00Z")),IdentityState.Verified(at("2026-12-05T14:02:18Z"))),None)(f => { f.adopt(narrow33,Reported,at("2026-12-05T14:01:00Z")); () })),
    Example("summary/earlier-counts",summary(_.bound(narrow33,Reported,narrowAdoption,IdentityState.Verified(at("2026-12-05T14:02:18Z"))),None) { f =>
      // The first model, another, the first again, and the one in use: the two adoptions of the first have a count each, the other has none.
      f.adopt(wide32,Reported,at("2026-09-01T09:00:00Z")); f.adopt(wide33,Reported,at("2026-10-01T09:00:00Z"))
      f.adopt(wide32,Reported,at("2026-11-01T09:00:00Z")); f.adopt(narrow33,Reported,at("2026-12-04T22:00:00Z"))
      f.unit { readings =>
        readings.recordIndex(AdoptionKey(wide32.id,at("2026-09-01T09:00:00Z")),minuteOf(at("2026-10-01T08:59:00Z")),IndexState(4100000,4099000,990,10))
        readings.recordIndex(AdoptionKey(wide32.id,at("2026-11-01T09:00:00Z")),minuteOf(at("2026-12-04T21:59:00Z")),IndexState(5800000,5799500,480,20))
      }
    }),
    Example("summary/earlier-truncated",summary(_.bound(narrow33,Reported,narrowAdoption,IdentityState.Verified(at("2026-12-05T14:02:18Z"))),None) { f =>
      // Twenty-four adoptions of two manifests in turn, a day apart, and then the one in use: more than an answer shows.
      (0 until 24).foreach(n => f.adopt(if(n%2==0) wide32 else wide33,Reported,at("2026-11-01T09:00:00Z").plusSeconds(n*86400L)))
      f.adopt(narrow33,Reported,at("2026-12-04T22:00:00Z")); ()
    }),
    Example("summary/rebuilding",f => {
      threeAdoptions(f); counted(f)
      f.ok(f.plane(Some(ModelsBinding(narrow33,Reported,narrowAdoption,cats.effect.IO.pure(IdentityState.Verified(at("2026-12-05T14:02:18Z"))),cats.effect.IO.pure(true))),None),Summary)
    }),
    // A service that has an annotation model and no embedding block.
    Example("summary/no-embedding-annotation",summary(_ => None,Some(annotator))(_ => ())),
    // A bound manifest while the service's read of its ledger answers no adoption: none is given and none is earlier; the index is the reading under the binding's own.
    Example("summary/adopted-none",summary(_.bound(narrow33,Reported,narrowAdoption,IdentityState.Verified(at("2026-12-05T14:02:18Z"))),None)(f => f.process(writer).minuteUnder(narrowAdoption,minute-1,IndexState(5812443,5812101,330,12)))),
    Example("history/1h",past(HistoryRange.Hour)(f => f.unit(traffic(f,_,minute-70,minute,_ => true)))),
    Example("history/24h",past(HistoryRange.Day)(f => f.unit(traffic(f,_,minute-1450,minute,at => at%5!=4)))),
    Example("history/7d",past(HistoryRange.Week)(f => settledTraffic(f,hour-170,hour,_ => true))),
    Example("history/30d",past(HistoryRange.Month)(f => settledTraffic(f,hour-722,hour,_ => true))),
    Example("history/1h-no-calls",past(HistoryRange.Hour)(f => f.unit(readings => (minute-70 until minute).foreach(at => f.process(writer).write(readings,at,index(5812101,0)))))),
    Example("history/1h-gap",past(HistoryRange.Hour)(f => f.unit(traffic(f,_,minute-70,minute,at => at<minute-31 || at>=minute-19)))),
    Example("history/1h-nothing-recorded",past(HistoryRange.Hour)(_ => ())),
    Example("history/7d-mark",past(HistoryRange.Week) { f =>
      // Both adoptions are inside the range: the ledger's first is no mark, the one that replaced it is.
      f.adopt(wide33,Reported,Instant.ofEpochSecond((hour-100)*3600L+300)); f.adopt(narrow33,Reported,at("2026-12-04T22:00:00Z"))
      settledTraffic(f,hour-170,hour,_ => true)
    }),
    // The annotation model alone, with completed calls that reported no tokens: fewer calls with usage than completed ones.
    Example("history/24h-annotation-usage-partial",past(HistoryRange.Day)(f => f.unit(annotations(f,_,minute-1450,minute)))),
    Example("history/24h-largest",past(HistoryRange.Day)(everything)))

  /** The example answers as `backend` gives them, in the file's form: an object of the names in their order, each
    * with its answer in canonical printing on a line of its own. */
  def render(backend: () => ReadingsBackend): String =
    all.map(example => Json.fromString(example.name).noSpaces+":"+canonical.print(example.build(new PlaneFixture(backend())))).mkString("{\n",",\n","\n}\n")
  /** The file's text. */
  def stored: String = {
    val stream=getClass.getClassLoader.getResourceAsStream(Resource)
    if(stream==null) throw new AssertionError(s"the resource $Resource is not there") else try new String(stream.readAllBytes(),UTF_8) finally stream.close()
  }
  /** Writes the file from the in-memory store's answers: `modelHttp/Test/runMain` with the file's path. */
  def main(arguments: Array[String]): Unit = arguments.toList match {
    case List(path) => Files.writeString(Path.of(path),render(() => new MemoryReadingsBackend),UTF_8); ()
    case _ => throw new IllegalArgumentException("usage: the path of models-answer-examples.json")
  }
}
