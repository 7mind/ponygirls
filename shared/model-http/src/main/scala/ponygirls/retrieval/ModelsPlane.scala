package ponygirls.retrieval

import cats.effect.IO
import cats.syntax.all.*
import distage.{ModuleDef, TagKK}
import io.circe.Json
import izumi.functional.bio.{Error2, F}
import ponygirls.runtime.{CheckedIO, CheckedModule}
import org.http4s.{Header,Method,Request,Response,Status}
import org.typelevel.ci.CIString
import java.time.Instant
import scala.concurrent.duration.*

/** What a service's process knows of its embedding, for the models' answer: the manifest it is bound to, how it came
  * by it, the adoption of that manifest it is bound under, what it knows of its service's identity now, and whether
  * the service is embedding its sources again after the adoption of that manifest. `adoption` is the key of the
  * adoption as the service's ledger gave it at the start, the one the process's [[ModelReadingsWriter]] is given.
  * `rebuilding` is the mounting service's to say and the plane derives nothing for it: a service that cannot tell
  * gives a constant false. */
final case class ModelsBinding(manifest: EmbeddingManifest,source: ManifestSource,adoption: AdoptionKey,state: IO[IdentityState],rebuilding: IO[Boolean])
object ModelsBinding {
  /** The facts of a bound embedding service, under `adoption`. */
  def of(bound: BoundEmbedding,adoption: AdoptionKey,rebuilding: IO[Boolean]): ModelsBinding = ModelsBinding(bound.manifest,bound.source,adoption,bound.state,rebuilding)
}
/** A service's read of its manifest ledger for the models' answer: the adoptions, the last one first, at most
  * `limit` ([[ManifestLedger.history]]), in a unit of work of the service's own that only reads. */
trait AdoptionHistory {
  def last(limit: Int): IO[List[AdoptedManifest]]
}
/** The annotation model a service declares in its configuration: its name, its revision and the name of its request
  * policy. */
final case class AnnotationModel(model: String,revision: String,policy: String,profileIdentity: Option[String] = None)
/** A mounting service's part of the models' plane. */
final case class ModelsPlaneSettings(
  /** Whether the service lets this request read the models' answer: it fails with the service's own refusal, which
    * the plane passes on as it is, having read nothing. */
  authorized: Request[IO] => IO[Unit],
  /** A JSON response with the service's headers. */
  respond: (Status,Json) => Response[IO],
  /** The service's response to a refusal of one of the plane's fixed codes ([[ModelsPlane.Refusals]]). */
  refused: String => Response[IO],
  /** The service's log, told a fixed text when an answer failed for no fault of the request. */
  report: String => IO[Unit])

/** A range of the models' history: its name in the path, the seconds of a point, its points, and whether it is read
  * from settled hours (else from minutes). */
enum HistoryRange(val code: String,val stepSeconds: Int,val points: Int,val hours: Boolean) {
  case Hour extends HistoryRange("1h",60,60,false)
  case Day extends HistoryRange("24h",300,288,false)
  case Week extends HistoryRange("7d",3600,168,true)
  case Month extends HistoryRange("30d",14400,180,true)
}

/** The models' answer of a service under `/api/models/` over http4s: two resources, both `GET` and without a query,
  * which a dashboard's Models view reads. Shared code behind each service's own authentication: nothing here is a
  * part of a service's wire contract.
  *
  * `binding`: None for a service without an embedding block (`config` unless its adoption is a key a ledger gives,
  * [[AdoptionKey.wellFormed]], of the bound manifest's id). `history`: the service's manifest ledger. `annotation`:
  * the annotation model of a service that has one. `clock`: the answer's time.
  *
  * '''Every request''' under `/api/models/` is first given to `settings.authorized`; its failure is the request's
  * outcome, and nothing was read. Then: any other path or method is `not-found`; a query string is `invalid`. Every
  * response carries exactly one `Cache-Control: no-store`.
  *
  * '''`/api/models/v1`''': the models in use. `version` 1; `at`, the clock's time; `embedding`, null without an
  * embedding block, else `manifest` (`id`, `model`, `revision`, `dimensions`, `normalization`, the two prefixes as
  * the manifest states them, `details` or null), `source` (`reported`, `declared`), `identity` (`state`: `declared`;
  * `verified` with `at`; `unverified` with `since`; `changed` with `since` and the `reported` manifest: the hold is
  * this state of an answer of status 200), `rebuilding` (present and true while the service says so, absent
  * otherwise), `adopted` (the ledger's last adoption, `id`, `source`, `at`, or null: its id can differ from the
  * bound manifest's when another process adopted since this one started, and neither is hidden) and `earlier` (the
  * adoptions before that one, the newest first, at most [[ModelsPlane.MaxEarlier]]: `manifest`, `source`, `from`,
  * `until`, the time of the adoption that replaced it; `earlierTruncated`, true, is present where the ledger holds
  * more). An earlier adoption has `embedded` and `at` where the readings hold a reading of the index under it
  * ([[ModelReadings.recordIndex]]): the last reading written under that adoption, and its minute. A process that
  * still runs under an adoption after the ledger replaced it goes on writing them, so `at` can be later than
  * `until`. Both are absent for an adoption nothing was written under (one made before this was recorded).
  * `annotation` (`model`, `revision`, `policy`) is present for a service that
  * has such a model. `index`: the last reading of the index under the key of the adoption this process is bound
  * under (`binding.adoption`; [[AdoptionKey]]; [[ModelReadings.recordIndex]]) where its minute is among the last
  * [[ModelsPlane.IndexWindowMinutes]] minutes of the answer's time (`minute`, `sources`, `embedded`, `pending`,
  * `failed`), or null: without an embedding block, where nothing was written under that key (so after a start that
  * adopted under a key of its own, until the process has written its first minute: what an earlier process read
  * under an adoption of another key is not this member), and where the last such reading is older, or of a later
  * minute than the answer's. Under a key that two adoptions share the member is the last reading written under
  * either: the process bound under the later of them answers the earlier one's until it has written its own. A process
  * bound under an adoption that the ledger has since replaced (`adopted` is another's) answers the reading under
  * its own: the one that adoption has among `earlier` where that list reaches it (at most
  * [[ModelsPlane.MaxEarlier]] adoptions), and the member does not depend on the list. The numbers are whole sources
  * as the service's probe counts them; for the services of the shared index `failed` is the sources returned by a
  * failed attempt and waiting for their retry.
  *
  * '''`/api/models/v1/history/<range>`''', `<range>` one of `1h`, `24h`, `7d`, `30d` ([[HistoryRange]]): `version`,
  * `range`, `from`, `until`, `stepSeconds`. `from` and `until` are whole multiples of `stepSeconds` since the epoch,
  * `until` is excluded, and the last point is the step that holds the answer's time: it may be partly recorded, or
  * not yet. `1h` and `24h` are read from the stored minutes, `7d` and `30d` from the settled hours, which end
  * [[ModelReadingsWriter.SettleLateness]] behind. Then one value a point, in arrays:
  *  - `covered`: the minutes of the point that a process recorded; 0 is a gap.
  *  - `calls`: an entry for each pair of role and purpose that has a reading in the range, and an entry of the
  *    purpose `all` for a role of which two have (their numbers added, their histograms added before a percentile
  *    is taken). An entry has `role`, `purpose`; `completed`, `cancelled`; `failed`, an object of the failure names
  *    that occur in the range; `texts`, `bytes` (embedding), `inputTokens`, `usageCalls`, `outputTokens`
  *    (annotation); `inFlightMax` (a pair's entry only: the pairs' greatest numbers in flight were not at one
  *    moment); and `wait`, `request`, `total`, each with `count`, `p50`, `p95`, `p99` in microseconds. A number of a
  *    point is null where nothing was recorded in it, and a percentile where it has no observation. `range` holds
  *    the same members once for the whole range, and `busiest`: null where no call ended in the range (a stored
  *    reading of no ended call is none), else `calls`, the most calls that ended in one minute, with `from` and
  *    `seconds` (60 or 3600), the minute it was or, on the ranges read from hours, the hour it was in; of several
  *    such, the latest.
  *  - `index`: `sources`, `embedded`, `pending`, `failed` (the last reading of the point), `pendingMax` (its
  *    greatest); null in a point without a reading.
  *  - `marks`: `at` and `id` of the adoptions inside the range that replaced another, the oldest first, among the
  *    last [[ModelsPlane.MaxEarlier]] and the current one. The first adoption of a ledger is no mark.
  *
  * '''A percentile''' is the nearest rank in the added counts of the histogram, placed linearly inside the bucket it
  * falls in ([[DurationBounds]]); in the last bucket, beyond the largest bound, it is that bound.
  *
  * '''Bounds.''' The numbers of an answer and the texts of its manifests are at most [[ModelsPlane.MaxAnswerBytes]]
  * bytes: at most 288 points, six entries, and the arrays of an entry; a manifest's texts are bounded by its format
  * ([[EmbeddingManifest.MaxBytes]]). The three texts of an annotation model are a service's configuration and add
  * their own length. Each resource reads the readings in one unit of work that only reads, each statement of which
  * the store bounds by [[ModelsPlane.ReadDeadline]]: the deadline is of a statement, not of an answer. A store that
  * fails, or a statement that runs out of that deadline, is `unavailable`; anything else that fails an answer (a
  * stored row that fails its read among it) is `internal`, and `settings.report` is told one fixed line.
  *
  * '''What a reader is given of a manifest.''' Every text of the bound manifest and of a reported one (model,
  * revision, the two prefixes, the details) is given to every reader of the answer as the service states it: whoever
  * writes a manifest puts nothing private into it (no address, no path, no credential).
  *
  * '''Never in an answer''': an address, a credential or its file, an owner, an account, a text of a request or of
  * an answer, a vector, a failure's detail, a writer's id. Not in version 1: during a hold, the times of the last
  * check and of the last match; a time since which the annotation model is in use. */
final class ModelsPlane(store: ModelReadingsStore,binding: Option[ModelsBinding],history: AdoptionHistory,annotation: Option[AnnotationModel],clock: IO[Instant],
  settings: ModelsPlaneSettings) {
  import ModelsPlane.*
  RetrievalChecks(binding.forall(bound => bound.adoption.wellFormed && bound.adoption.manifestId==bound.manifest.id),"config","the adoption of a binding of the models' plane is no key of a ledger's adoption of the bound manifest")

  private val answers = CheckedModule.wire[Answers[CheckedIO]](new ModuleDef {
    include(logic[CheckedIO])
    make[ModelReadingsStore].fromValue(store)
    make[Readings[CheckedIO]].from[HistoryReads]
    make[CheckedIO[Problem, Instant]].fromValue(checked(store, clock))
    make[Int => CheckedIO[Problem, List[AdoptedManifest]]].fromValue(limit => checked(store, history.last(limit)))
    make[Option[Binding[CheckedIO]]].fromValue(binding.map { bound =>
      Binding[CheckedIO](bound.manifest, bound.source, bound.adoption, checked(store, bound.state), checked(store, bound.rebuilding))
    })
    make[Option[AnnotationModel]].fromValue(annotation)
    make[ModelLog[CheckedIO]].fromValue(ModelLog.callback(settings.report))
  })

  /** The mounting service owns authorization. Its refusal is never converted to an error of the plane. */
  val routes: PartialFunction[Request[IO],IO[Response[IO]]] = {
    case request if request.uri.path.renderString.startsWith(Space) => answered(request).map(noStore)
  }
  private def answered(request: Request[IO]): IO[Response[IO]] = settings.authorized(request) *> IO.defer {
    answers.answer(request.method == Method.GET, request.uri.path.renderString, request.uri.query.nonEmpty)
      .map(_.map(settings.respond(Status.Ok, _)))
      .handleError(error => Left(problem(store, error))) // a defect while computing or rendering an answer
      .flatMap {
        case Right(response) => IO.pure(response)
        case Left(failure) => answers.refused(failure)(settings.refused).rethrow
      }
  }
  /** The plane's caching rule; a responder that already writes exactly it keeps its headers as they are. */
  private def noStore(response: Response[IO]): Response[IO] =
    if(response.headers.headers.filter(_.name==CacheControl).map(_.value)==List(NoStore)) response
    else response.removeHeader(CacheControl).putHeaders(Header.Raw(CacheControl,NoStore))
}
object ModelsPlane {
  private[retrieval] enum Problem { case Missing, Query, Store, StoredRow, Internal }
  private[retrieval] final case class Binding[F[+_, +_]](manifest: EmbeddingManifest, source: ManifestSource, adoption: AdoptionKey,
    state: F[Problem, IdentityState], rebuilding: F[Problem, Boolean])
  private[retrieval] trait Readings[F[+_, +_]] {
    def read[A](deadline: FiniteDuration)(work: ModelHistory => A): F[Problem, A]
  }
  private[retrieval] trait Answers[F[+_, +_]] {
    def answer(get: Boolean, path: String, hasQuery: Boolean): F[Problem, Json]
    def refused[A](failure: Problem)(respond: String => A): F[Nothing, A]
  }
  private def problem(store: ModelReadingsStore, error: Throwable): Problem =
    if (store.failureCode(error).nonEmpty) Problem.Store
    else error match {
      case fault: IllegalStateException if Option(fault.getMessage).exists(_.startsWith(Invariant)) => Problem.StoredRow
      case _ => Problem.Internal
    }
  private def checked[A](store: ModelReadingsStore, action: IO[A]): CheckedIO[Problem, A] =
    action.attempt.map(_.left.map(error => problem(store, error)))
  private final class HistoryReads(store: ModelReadingsStore) extends Readings[CheckedIO] {
    def read[A](deadline: FiniteDuration)(work: ModelHistory => A): CheckedIO[Problem, A] = checked(store, store.read(deadline)(work))
  }
  private[retrieval] def logic[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    make[Answers[F]].from[Impl[F]]
  }

  private final class Impl[F[+_, +_]: Error2](store: Readings[F], binding: Option[Binding[F]], history: Int => F[Problem, List[AdoptedManifest]],
    annotation: Option[AnnotationModel], clock: F[Problem, Instant], log: ModelLog[F]) extends Answers[F] {
    def answer(get: Boolean, path: String, hasQuery: Boolean): F[Problem, Json] = {
      val resource: Option[Instant => F[Problem, Json]] =
        if (!get) None
        else if (path == Root) Some(summary)
        else HistoryRange.values.find(range => path == HistoryRoot + range.code).map(range => now => past(range, now))
      resource match {
        case None => F.fail(Problem.Missing)
        case Some(_) if hasQuery => F.fail(Problem.Query)
        case Some(read) => clock.flatMap(read)
      }
    }
    def refused[A](failure: Problem)(respond: String => A): F[Nothing, A] = failure match {
      case Problem.Missing => F.pure(respond(NotFound))
      case Problem.Query => F.pure(respond(Invalid))
      case Problem.Store => F.pure(respond(Unavailable))
      case Problem.StoredRow | Problem.Internal =>
        val line = if (failure == Problem.StoredRow) StoredRowLine else FailedLine
        log.report(line).catchAll(_ => F.unit).as(respond(Internal))
    }

    private def summary(now: Instant): F[Problem, Json] = binding match {
      case None => F.pure(current(now,Json.Null,Json.Null))
      case Some(bound) => for {
        state <- bound.state
        rebuilding <- bound.rebuilding
        adoptions <- history(AdoptionsRead)
        shown=adoptions.drop(1).take(MaxEarlier)
        minute=Math.floorDiv(now.getEpochSecond,SecondsAMinute)
        counted <- store.read(ReadDeadline)(_.lastIndex((bound.adoption::shown.map(AdoptionKey.of)).distinct))
      } yield {
        val under=counted.map(reading => reading.adoption -> reading).toMap
        // An earlier adoption was replaced by the one before it in the ledger's order, the newest first.
        val earlier=shown.zip(adoptions).map { (entry,next) =>
          Json.obj(List("manifest" -> manifest(entry.manifest),"source" -> source(entry.source),"from" -> time(entry.adoptedAt),"until" -> time(next.adoptedAt))++
            under.get(AdoptionKey.of(entry)).toList.flatMap(reading => List("embedded" -> Json.fromLong(reading.index.embedded),"at" -> time(minuteStart(reading.minute))))*)
        }
        val embedding=Json.obj(List("manifest" -> manifest(bound.manifest),"source" -> source(bound.source),"identity" -> identity(state))++
          Option.when(rebuilding)("rebuilding" -> Json.True)++
          List("adopted" -> adoptions.headOption.fold(Json.Null)(adopted => Json.obj("id" -> Json.fromString(adopted.manifest.id),"source" -> source(adopted.source),"at" -> time(adopted.adoptedAt))),
            "earlier" -> Json.arr(earlier*))++
          Option.when(adoptions.size>MaxEarlier+1)("earlierTruncated" -> Json.True)*)
        current(now,embedding,under.get(bound.adoption).filter(reading => reading.minute>minute-IndexWindowMinutes && reading.minute<=minute).fold(Json.Null) { reading =>
          val index=reading.index
          Json.obj("minute" -> time(minuteStart(reading.minute)),"sources" -> Json.fromLong(index.sources),"embedded" -> Json.fromLong(index.embedded),"pending" -> Json.fromLong(index.pending),"failed" -> Json.fromLong(index.failed))
        })
      }
    }
    private def current(now: Instant,embedding: Json,index: Json): Json = Json.obj(List("version" -> Json.fromInt(Version),"at" -> time(now),"embedding" -> embedding)++
      annotation.map(model => "annotation" -> Json.obj((List("model" -> Json.fromString(model.model),"revision" -> Json.fromString(model.revision),"policy" -> Json.fromString(model.policy)) ++
        model.profileIdentity.map(id => "profileIdentity" -> Json.fromString(id)))*))++
      List("index" -> index)*)

    private def past(range: HistoryRange,now: Instant): F[Problem, Json] = {
      val step=range.stepSeconds.toLong
      val until=(Math.floorDiv(now.getEpochSecond,step)+1)*step
      val from=until-range.points*step
      // What is read are rows of a minute or of an hour; a point is `stride` of them.
      val row=if(range.hours) SecondsAnHour else SecondsAMinute
      val stride=(step/row).toInt
      for {
        adoptions <- if(binding.isEmpty) F.pure(Nil) else history(AdoptionsRead)
        read <- store.read(ReadDeadline) { stored =>
          def rows(first: Long,last: Long,by: Int): List[Point] = if(range.hours) stored.readHours(first,last,by) else stored.read(first,last,by)
          val points=rows(from/row,until/row,stride)
          (points,busiest(points,stride,rows))
        }
      } yield {
        val (points,busy)=read
        val grid=new Grid(points,Vector.tabulate(range.points)(point => from/row+point.toLong*stride))
        val pairs=ModelPair.values.toList.filter(pair => seriesOf(pair).exists(grid.present))
        val entries=ModelRole.values.toList.flatMap { role =>
          val of=pairs.filter(_.role==role)
          of.map(pair => Entry(role,pair.purpose,List(pair),Series.call(pair,CallMeasure.EndedMax),Series.call(pair,CallMeasure.InFlightMax)))++
            Option.when(of.size>1)(Entry(role,AllPurposes,of,Some(Series.ended(role)),None))
        }
        def level(series: Series)(of: Aggregate.Level => Long): Json = Json.arr(grid.all.map(at => grid.at(at,series).collect { case held: Aggregate.Level => of(held) }.fold(Json.Null)(Json.fromLong))*)
        // An adoption that has an older one behind it in what the ledger answered replaced it: the oldest answered has
        // none there, and is the ledger's first or one whose predecessor was not asked for.
        val marks=adoptions.dropRight(1).reverse.filter(adopted => adopted.adoptedAt.getEpochSecond>=from && adopted.adoptedAt.getEpochSecond<until)
        Json.obj("version" -> Json.fromInt(Version),"range" -> Json.fromString(range.code),"from" -> time(Instant.ofEpochSecond(from)),"until" -> time(Instant.ofEpochSecond(until)),
          "stepSeconds" -> Json.fromInt(range.stepSeconds),"covered" -> Json.arr(grid.all.map(at => Json.fromInt(grid.covered(at)))*),
          "calls" -> Json.arr(entries.map(entry => calls(entry,grid,busy,row))*),
          "index" -> Json.obj("sources" -> level(Series.IndexSources)(_.last),"embedded" -> level(Series.IndexEmbedded)(_.last),"pending" -> level(Series.IndexPending)(_.last),
            "pendingMax" -> level(Series.IndexPending)(_.greatest),"failed" -> level(Series.IndexFailed)(_.last)),
          "marks" -> Json.arr(marks.map(adopted => Json.obj("at" -> time(adopted.adoptedAt),"id" -> Json.fromString(adopted.manifest.id)))*))
      }
    }
  }

  val Root = "/api/models/v1"
  private val Space = "/api/models/"
  private val HistoryRoot = Root+"/history/"
  val Version = 1
  /** The most earlier adoptions of an answer. */
  val MaxEarlier = 20
  /** What the ledger is asked for: the current adoption, the earlier ones of an answer, and one more, by which the
    * plane knows that the ledger holds more. */
  private val AdoptionsRead = MaxEarlier+2
  /** The minutes, the answer's last, among which the last reading of the index under the bound adoption is given. */
  val IndexWindowMinutes = 60
  /** How long the store lets each statement of the plane's read last: a deadline of a statement, not of an answer. */
  val ReadDeadline: FiniteDuration = 5.seconds
  /** The most bytes, as compact JSON, of an answer's numbers and of the texts of its manifests, which the manifest's
    * format bounds ([[EmbeddingManifest.MaxBytes]]). The three texts of an annotation model are a service's
    * configuration: they add their own length, and nothing here checks it. */
  val MaxAnswerBytes = 2*1024*1024
  /** The reading of a minute, or of an hour, in which no call ended: no busiest one. */
  private val NoCalls = 0L
  private val NotFound = "not-found"
  private val Invalid = "invalid"
  private val Unavailable = "unavailable"
  private val Internal = "internal"
  /** The codes the plane gives `settings.refused`. */
  val Refusals: List[String] = List(NotFound,Invalid,Unavailable,Internal)
  private val Invariant = "retrieval invariant"
  private val StoredRowLine = "models plane: a stored row failed its read"
  private val FailedLine = "models plane: an answer failed"
  private val CacheControl = CIString("Cache-Control")
  private val NoStore = "no-store"
  private val SecondsAMinute = ModelReadings.SecondsAMinute.toLong
  private val SecondsAnHour = SecondsAMinute*ModelReadings.MinutesAnHour
  private val AllPurposes = "all"
  private val Percentiles: List[(String,Int)] = List("p50" -> 50,"p95" -> 95,"p99" -> 99)
  private val Hundred = 100
  private val Histograms: List[(String,CallMeasure)] = List("wait" -> CallMeasure.Wait,"request" -> CallMeasure.Request,"total" -> CallMeasure.Total)
  /** The counters of an entry by their members' names, in the answer's order; an entry has those of its role. */
  private val Counters: List[(String,CallMeasure)] = List("texts" -> CallMeasure.Texts,"bytes" -> CallMeasure.Bytes,"inputTokens" -> CallMeasure.InputTokens,
    "outputTokens" -> CallMeasure.OutputTokens,"usageCalls" -> CallMeasure.UsageCalls)

  private def time(at: Instant): Json = Json.fromString(at.toString)
  private def minuteStart(minute: Long): Instant = Instant.ofEpochSecond(minute*SecondsAMinute)
  private def source(of: ManifestSource): Json = Json.fromString(of match {
    case ManifestSource.Reported => "reported"
    case ManifestSource.Declared => "declared"
  })
  private def manifest(of: EmbeddingManifest): Json = Json.obj("id" -> Json.fromString(of.id),"model" -> Json.fromString(of.space.model),"revision" -> Json.fromString(of.space.revision),
    "dimensions" -> Json.fromInt(of.space.dimensions),"normalization" -> Json.fromString(of.space.normalization),"queryPrefix" -> Json.fromString(of.space.queryPrefix),
    "documentPrefix" -> Json.fromString(of.space.documentPrefix),
    "details" -> of.details.fold(Json.Null)(d => Json.obj("name" -> Json.fromString(d.name),"weights" -> Json.fromString(d.weights),"runtime" -> Json.fromString(d.runtime),
      "dtype" -> Json.fromString(d.dtype),"pooling" -> Json.fromString(d.pooling),"maxInputTokens" -> Json.fromInt(d.maxInputTokens),"nativeDimensions" -> Json.fromInt(d.nativeDimensions),
      "matryoshka" -> Json.arr(d.matryoshka.map(Json.fromInt)*))))
  private def identity(state: IdentityState): Json = state match {
    case IdentityState.Declared => Json.obj("state" -> Json.fromString("declared"))
    case IdentityState.Verified(at) => Json.obj("state" -> Json.fromString("verified"),"at" -> time(at))
    case IdentityState.Unverified(since) => Json.obj("state" -> Json.fromString("unverified"),"since" -> time(since))
    case IdentityState.Changed(reported,since) => Json.obj("state" -> Json.fromString("changed"),"since" -> time(since),"reported" -> manifest(reported))
  }
  /** The series of the calls that ended in a minute: each pair's, and each role's. */
  private val endedSeries: List[Series] = ModelPair.values.toList.flatMap(Series.call(_,CallMeasure.EndedMax))++ModelRole.values.toList.map(Series.ended)
  private def seriesOf(pair: ModelPair): List[Series] = CallMeasure.of(pair.role).flatMap(Series.call(pair,_))++FailureName.values.toList.map(Series.failed(pair,_))
  private def peaks(points: List[Point],series: Series): List[(Long,Long)] = points.collect { case Point(start,of,Aggregate.Peak(greatest)) if of eq series => start -> greatest }
  /** The latest of the rows with the greatest value, among the rows in which a call ended: a stored reading of no
    * ended call is no busiest row. */
  private def greatest(rows: List[(Long,Long)]): Option[(Long,Long)] = rows.filter((_,value) => value>NoCalls).maxByOption((start,value) => (value,start))
  /** Of each series of ended calls that has a reading above none in `points`: the stored row (a minute, or an hour)
    * with the most calls, the latest of several, and its calls. Where a point is several rows, the rows of the point
    * that holds the most are read again one by one, in the same unit of work: a read of its own, which answers the
    * state it finds. Where another process's minute was committed between the two reads, the row given is that
    * later state's, and its calls can be more than the answer's other numbers hold. */
  private def busiest(points: List[Point],stride: Int,rows: (Long,Long,Int) => List[Point]): Map[Series,(Long,Long)] = {
    val winners=endedSeries.flatMap(series => greatest(peaks(points,series)).map(series -> _))
    if(stride==1) winners.toMap
    else winners.groupBy((_,winner) => winner._1).toList.flatMap { (start,of) =>
      val single=rows(start,start+stride,1)
      of.flatMap((series,_) => greatest(peaks(single,series)).map(series -> _))
    }.toMap
  }

  /** The points of a range by their starts, for the members of an answer. */
  private final class Grid(points: List[Point],starts: Vector[Long]) {
    private val cells: Map[(Long,Series),Aggregate] = points.map(point => (point.start,point.series) -> point.held).toMap
    val present: Set[Series] = points.map(_.series).toSet
    /** The starts of the range's points, in their order. */
    val all: List[Long] = starts.toList
    def at(start: Long,series: Series): Option[Aggregate] = cells.get((start,series))
    /** The minutes of a point that a process recorded. */
    def covered(start: Long): Int = at(start,Series.RecorderMinute).collect { case Aggregate.Covered(minutes,_) => minutes }.getOrElse(0)
  }
  /** An entry of `calls`: a role and a purpose, the pairs whose readings it adds, the series of its busiest minute
    * and, for a pair, of its greatest number in flight. */
  private final case class Entry(role: ModelRole,purpose: String,pairs: List[ModelPair],ended: Option[Series],inFlight: Option[Series])
  private def sum(numbers: List[Long]): Long = numbers.foldLeft(0L)((total,number) => Math.addExact(total,number))
  private def added(one: Vector[Long],other: Vector[Long]): Vector[Long] = one.zipAll(other,0L,0L).map((count,more) => Math.addExact(count,more))
  private def number(value: Option[Long]): Json = value.fold(Json.Null)(Json.fromLong)

  /** The `p`-th percentile of a histogram of `observations` in microseconds: the nearest rank in its counts, placed
    * linearly inside the bucket it falls in; in the last bucket, beyond the largest bound, that bound. None without
    * an observation. */
  private[retrieval] def percentile(buckets: Vector[Long],observations: Long,p: Int): Option[Long] = Option.when(observations>0) {
    val rank=((BigInt(observations)*p+(Hundred-1))/Hundred).max(BigInt(1))
    val bounds=DurationBounds.micros
    val below=buckets.scanLeft(BigInt(0))(_+_)
    val place=below.tail.indexWhere(_>=rank) match {
      case -1 => bounds.size
      case found => found
    }
    if(place>=bounds.size) bounds.last
    else {
      val lower=if(place==0) 0L else bounds(place-1)
      (BigInt(lower)+(BigInt(bounds(place)-lower)*(rank-below(place))+BigInt(buckets(place))/2)/BigInt(buckets(place))).toLong
    }
  }

  private def calls(entry: Entry,grid: Grid,busy: Map[Series,(Long,Long)],rowSeconds: Long): Json = {
    /** Of a point: what the entry's pairs read of a measure, or nothing where none did. */
    def read[A](start: Long,series: List[Series])(of: PartialFunction[Aggregate,A]): List[A] = series.flatMap(grid.at(start,_)).collect(of)
    /** A number of a point: what was read, 0 where the point was recorded and nothing was read, null in a gap. */
    def counted(start: Long,read: List[Long]): Option[Long] = if(read.nonEmpty) Some(sum(read)) else Option.when(grid.covered(start)>0)(0L)
    def counter(series: List[Series]): (Json,Json) = {
      val values=grid.all.map(start => counted(start,read(start,series) { case Aggregate.Count(n) => n }))
      (Json.arr(values.map(number)*),Json.fromLong(sum(values.flatten)))
    }
    def measured(measure: CallMeasure): List[Series] = entry.pairs.flatMap(Series.call(_,measure))
    def histogram(measure: CallMeasure): (Json,Json) = {
      val spreads=grid.all.map { start =>
        val of=read(start,measured(measure)) { case spread: Aggregate.Spread => spread }
        (counted(start,of.map(_.observations)),of.map(_.buckets).foldLeft(Vector.empty[Long])(added))
      }
      val whole=spreads.map(_._2).foldLeft(Vector.empty[Long])(added)
      val observations=sum(spreads.flatMap(_._1))
      (Json.obj(("count" -> Json.arr(spreads.map((count,_) => number(count))*))::Percentiles.map((name,p) =>
          name -> Json.arr(spreads.map((count,buckets) => number(percentile(buckets,count.getOrElse(0L),p)))*))*),
        Json.obj(("count" -> Json.fromLong(observations))::Percentiles.map((name,p) => name -> number(percentile(whole,observations,p)))*))
    }
    val failures=FailureName.values.toList.filter(name => entry.pairs.exists(pair => grid.present(Series.failed(pair,name))))
      .map(name => name.code -> counter(entry.pairs.map(Series.failed(_,name))))
    val counters=(("completed" -> CallMeasure.Completed)::("cancelled" -> CallMeasure.Cancelled)::Nil).map((name,measure) => name -> counter(measured(measure)))
    val sizes=Counters.filter((_,measure) => CallMeasure.of(entry.role).contains(measure)).map((name,measure) => name -> counter(measured(measure)))
    val inFlight=entry.inFlight.toList.map { series =>
      val values=grid.all.map(start => counted(start,read(start,List(series)) { case Aggregate.Peak(greatest) => greatest }))
      "inFlightMax" -> (Json.arr(values.map(number)*),Json.fromLong(values.flatten.maxOption.getOrElse(0L)))
    }
    val histograms=Histograms.map((name,measure) => name -> histogram(measure))
    val busiest=entry.ended.flatMap(busy.get).fold(Json.Null) { (start,ended) =>
      Json.obj("calls" -> Json.fromLong(ended),"from" -> time(Instant.ofEpochSecond(start*rowSeconds)),"seconds" -> Json.fromLong(rowSeconds))
    }
    def members(of: ((Json,Json)) => Json): List[(String,Json)] =
      counters.map((name,both) => name -> of(both))++List("failed" -> Json.obj(failures.map((name,both) => name -> of(both))*))++sizes.map((name,both) => name -> of(both))++
        inFlight.map((name,both) => name -> of(both))++histograms.map((name,both) => name -> of(both))
    Json.obj(List("role" -> Json.fromString(entry.role.code),"purpose" -> Json.fromString(entry.purpose))++members(_._1)++
      List("range" -> Json.obj(members(_._2):+("busiest" -> busiest)*))*)
  }
}
