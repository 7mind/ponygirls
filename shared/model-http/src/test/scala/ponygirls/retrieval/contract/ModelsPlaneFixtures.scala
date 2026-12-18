package ponygirls.retrieval.contract

import cats.effect.IO
import cats.effect.unsafe.IORuntime
import io.circe.{Json,Printer}
import org.http4s.{Header,Method,Request,Response,Status,Uri}
import org.typelevel.ci.CIString
import ponygirls.retrieval.*
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.{AtomicInteger,AtomicLong,AtomicReference}
import scala.concurrent.duration.*

/** What a plane answered: its status, its headers, its body as it was sent, and the body as JSON. */
private[retrieval] final case class PlaneAnswer(status: Status,headers: List[(String,String)],body: String) {
  def json: Json = io.circe.parser.parse(body).fold(failure => throw new AssertionError(s"the body is no JSON: ${failure.message}"),identity)
  def header(name: String): List[String] = headers.collect { case (of,value) if of.equalsIgnoreCase(name) => value }
}
/** A monotonic clock that stands still until a case moves it. */
private[retrieval] final class MovedClock extends MonotonicNanos {
  private val nanos=new AtomicLong(5000000000L)
  def read(): Long = nanos.get
  def pass(time: FiniteDuration): Unit = { nanos.addAndGet(time.toNanos); () }
}
/** One service for one case of the plane: a namespace of a backend's readings, a ledger the case fills, a clock the
  * case sets, and what the plane told and asked. */
private[retrieval] final class PlaneFixture(val backend: ReadingsBackend,private[contract] val runtime: IORuntime) {
  def this(backend: ReadingsBackend) = this(backend,IORuntime.global)
  private given IORuntime = runtime
  val namespace="controlled-"+UUID.randomUUID().toString
  private val inner: ModelReadingsStore = backend.store(namespace)
  val now=new AtomicReference[Instant](PlaneFixtures.Now)
  /** The ledger's adoptions, the last one first. */
  val adoptions=new AtomicReference[List[AdoptedManifest]](Nil)
  /** The limits the ledger was asked with. */
  val asked=new AtomicReference[Vector[Int]](Vector.empty)
  /** The lines the plane gave the service's log. */
  val lines=new AtomicReference[Vector[String]](Vector.empty)
  /** The units of work of the readings that the plane began, and the deadlines it gave them. */
  val reads=new AtomicReference[Vector[FiniteDuration]](Vector.empty)
  /** What the readings' store does when the plane reads; None for what the store does itself. */
  val failing=new AtomicReference[Option[Throwable]](None)
  /** The requests `authorized` was given, and the failure it answers with, if any. */
  val authorizations=new AtomicInteger
  val refusing=new AtomicReference[Option[Throwable]](None)

  def unit[A](work: ModelReadings => A): A = inner.unit(work).unsafeRunSync()
  /** Adopts as a ledger does: a manifest of the current adoption's id is not adopted again. */
  def adopt(manifest: EmbeddingManifest,source: ManifestSource,at: Instant): AdoptedManifest = {
    val adopted=AdoptedManifest(manifest,source,at)
    adoptions.updateAndGet(held => if(held.headOption.exists(_.manifest.id==manifest.id)) held else adopted::held)
    adopted
  }
  private val store: ModelReadingsStore = new ModelReadingsStore {
    def unit[A](work: ModelReadings => A): IO[A] = IO.raiseError(new AssertionError("the plane opened a unit of work that writes"))
    def read[A](deadline: FiniteDuration)(work: ModelHistory => A): IO[A] = IO(reads.updateAndGet(_:+deadline)) *> failing.get.fold(inner.read(deadline)(work))(IO.raiseError)
    def failureCode(error: Throwable): Option[String] = inner.failureCode(error)
  }
  private val history: AdoptionHistory = new AdoptionHistory {
    def last(limit: Int): IO[List[AdoptedManifest]] = IO { asked.updateAndGet(_:+limit); adoptions.get.take(limit) }
  }
  private val settings=ModelsPlaneSettings(
    _ => IO(authorizations.incrementAndGet()) *> refusing.get.fold(IO.unit)(IO.raiseError),
    (status,json) => Response[IO](status).withEntity(json.noSpaces).putHeaders(Header.Raw(CIString("Content-Type"),"application/json")),
    code => Response[IO](PlaneFixtures.status(code)).withEntity(s"""{"error":"$code"}"""),
    line => IO { lines.updateAndGet(_:+line); () })
  /** The plane of a service of this binding and annotation model. */
  def plane(binding: Option[ModelsBinding],annotation: Option[AnnotationModel]): ModelsPlane = new ModelsPlane(store,binding,history,annotation,IO(now.get),settings)
  /** A binding to `manifest` under `adoption` whose state is `state`, of a service that is not embedding again. */
  def bound(manifest: EmbeddingManifest,source: ManifestSource,adoption: AdoptionKey,state: IdentityState): Option[ModelsBinding] =
    Some(ModelsBinding(manifest,source,adoption,IO.pure(state),IO.pure(false)))
  def ask(plane: ModelsPlane,method: Method,path: String): PlaneAnswer = {
    val request=Request[IO](method,Uri.unsafeFromString(path))
    plane.routes.lift(request).getOrElse(throw new AssertionError(s"the plane has no answer for $path"))
      .flatMap(response => response.body.compile.to(Array).map(bytes => PlaneAnswer(response.status,response.headers.headers.map(header => header.name.toString -> header.value),new String(bytes,UTF_8)))).unsafeRunSync()
  }
  def get(plane: ModelsPlane,path: String): PlaneAnswer = ask(plane,Method.GET,path)
  /** The answer of status 200 as JSON. */
  def ok(plane: ModelsPlane,path: String): Json = {
    val answer=get(plane,path)
    munit.Assertions.assertEquals(answer.status,Status.Ok,answer.body)
    answer.json
  }
  /** A recording process of this service: calls through a recorder, written minute by minute. */
  def process(writer: String): Recording = new Recording(this,writer)
}
/** A process that records for a fixture's service: its calls go through a [[ModelRecorder]], and a minute is what
  * the recorder held when the minute is written, with the presence and, where given, the index's state. */
private[retrieval] final class Recording(fixture: PlaneFixture,writer: String) {
  private given IORuntime = fixture.runtime
  private val clock=new MovedClock
  val recorder=new ModelRecorder(clock)
  /** A call of the embedding model that waited and ran for the given times. */
  def embedded(purpose: EmbeddingPurpose,wait: FiniteDuration,request: FiniteDuration,end: EmbeddingCallEnd): Unit =
    recorder.embedding.call(purpose).flatMap(call => call.queued *> IO(clock.pass(wait)) *> call.started *> IO(clock.pass(request)) *> call.left *> call.ended(end)).unsafeRunSync()
  /** A call of the annotation model likewise. */
  def annotated(purpose: AnnotationPurpose,wait: FiniteDuration,request: FiniteDuration,end: AnnotationCallEnd): Unit =
    recorder.annotation(purpose).flatMap(call => call.queued *> IO(clock.pass(wait)) *> call.started *> IO(clock.pass(request)) *> call.left *> call.ended(end)).unsafeRunSync()
  /** What `readings` records of `minute`: what the recorder held, the presence of a whole minute, and the index. */
  def write(readings: ModelReadings,minute: Long,index: Option[IndexState]): Unit =
    readings.record(writer,minute,Reading.of(Series.RecorderMinute,ModelReadings.SecondsAMinute.toLong)::recorder.drain().readings:::index.toList.flatMap(_.readings))
  /** Writes the minute in a unit of work of its own. */
  def minute(at: Long,index: Option[IndexState]): Unit = fixture.unit(write(_,at,index))
  /** Writes the minute as the writer loop of a process bound under `adoption` does: its readings and, in the same
    * unit of work, the index's state under the adoption. */
  def minuteUnder(adoption: AdoptionKey,at: Long,index: IndexState): Unit = fixture.unit { readings => write(readings,at,Some(index)); readings.recordIndex(adoption,at,index) }
}
private[retrieval] object PlaneFixtures {
  /** The time of every answer of the examples: no point of a range begins at it. */
  val Now: Instant = Instant.parse("2026-12-05T14:02:30Z")
  val writer="exampleWriterAAAAAAAAA"
  val otherWriter="exampleWriterBBBBBBBBB"
  def status(code: String): Status = code match {
    case "not-found" => Status.NotFound
    case "invalid" => Status.BadRequest
    case "unavailable" => Status.ServiceUnavailable
    case "internal" => Status.InternalServerError
    case other => throw new AssertionError(s"the plane refused with a code that is none of its own: $other")
  }
  def minuteOf(at: Instant): Long = Math.floorDiv(at.getEpochSecond,60L)
  def hourOf(at: Instant): Long = Math.floorDiv(at.getEpochSecond,3600L)
  def at(text: String): Instant = Instant.parse(text)
  /** The manifests of the mockups: one model, served at 768 and at 256 dimensions by two versions of its runtime. */
  def gemma(dimensions: Int,runtime: String): EmbeddingManifest = EmbeddingManifest(
    EmbeddingSpace("google/embeddinggemma-2",s"914f7f89a1b2c3d4e5f60718293a4b5c6d7e8f90:vllm-$runtime:bf16:text-only:8192:mean",dimensions,sendDimensions=dimensions!=768,
      "task: search result | query: ","title: none | text: ","cosine"),
    Some(ManifestDetails("EmbeddingGemma 2","5c0e21ab"*8,s"vLLM $runtime","bfloat16","mean",8192,768,List(512,256,128))))
  val wide32: EmbeddingManifest = gemma(768,"0.32.0")
  val wide33: EmbeddingManifest = gemma(768,"0.33.0")
  val narrow33: EmbeddingManifest = gemma(256,"0.33.0")
  /** The adoption of [[narrow33]] that the cases and the examples bind under where they have no other: the evening
    * before [[Now]]. */
  val narrowAdoption: AdoptionKey = AdoptionKey(narrow33.id,at("2026-12-04T22:00:00Z"))
  /** An identity that a configuration declares: no details. */
  val declared: EmbeddingManifest = EmbeddingManifest(EmbeddingSpace("example/declared-embedder","2026-09-01",1024,sendDimensions=false,"query: ","passage: ","cosine"),None)
  val annotator=AnnotationModel("deepseek-ai/DeepSeek-V4.1-Flash-1017","2026-10-17","strict-json-schema:responseTokens32768")
  /** The printing two answers are compared in: compact, the members of every object in the order of their names. */
  val canonical: Printer = Printer.noSpaces.copy(sortKeys=true)
  val Summary = ModelsPlane.Root
  def history(range: HistoryRange): String = s"${ModelsPlane.Root}/history/${range.code}"
}
