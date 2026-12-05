package ponygirls.retrieval

import java.time.Instant
import java.time.temporal.ChronoUnit

/** The model a call asks. */
enum ModelRole(val code: String) {
  case Embedding extends ModelRole("embedding")
  case Annotation extends ModelRole("annotation")
}
/** What a call of a model is for: a role and a purpose. The set is closed: these four. */
enum ModelPair(val role: ModelRole,val purpose: String) {
  case Documents extends ModelPair(ModelRole.Embedding,"documents")
  case Queries extends ModelPair(ModelRole.Embedding,"queries")
  case Annotation extends ModelPair(ModelRole.Annotation,"annotation")
  case McpTest extends ModelPair(ModelRole.Annotation,"mcp-test")
}

/** The names a failed call is counted under: the ten codes the shared embedding client and its transport raise, each
  * under its own name, and `other`. */
enum FailureName(val code: String) {
  case Timeout extends FailureName("model-timeout")
  case Transport extends FailureName("model-transport")
  case Http extends FailureName("model-http")
  case Json extends FailureName("model-json")
  case ResponseBound extends FailureName("model-response-bound")
  case Output extends FailureName("model-output")
  case Busy extends FailureName("model-busy")
  case Identity extends FailureName("model-identity")
  case Invalid extends FailureName("invalid")
  case Config extends FailureName("config")
  case Other extends FailureName("other")
}
object FailureName {
  private val coded: Map[String,FailureName] = values.filterNot(_==Other).map(name => name.code -> name).toMap
  /** The name of a failed call: its code's own where the code is one of the ten, [[Other]] for every other code and
    * for a failure without one. A code is never kept as it came: nothing but these eleven names reaches a series. */
  def of(code: Option[String]): FailureName = code.flatMap(coded.get).getOrElse(Other)
}

/** What a series' numbers are, which decides how readings of it add up ([[Aggregate]]). */
enum SeriesKind {
  /** What happened in a minute: the minute's increment. */
  case Counter
  /** A level of one recording process, read once a minute. */
  case ProcessGauge
  /** A level of the store, the same whichever process reads it. */
  case StoreGauge
  /** Durations under the fixed bounds of [[DurationBounds]]. */
  case Histogram
  /** That a process recorded the minute. */
  case Presence
}

/** What is measured of the calls of one [[ModelPair]]. */
enum CallMeasure(val code: String,val kind: SeriesKind) {
  /** Calls that ended with an accepted answer. */
  case Completed extends CallMeasure("completed",SeriesKind.Counter)
  /** Calls their caller cancelled. */
  case Cancelled extends CallMeasure("cancelled",SeriesKind.Counter)
  /** The inputs of completed embedding calls. */
  case Texts extends CallMeasure("texts",SeriesKind.Counter)
  /** The bytes of those inputs as UTF-8, with their prefix. */
  case Bytes extends CallMeasure("bytes",SeriesKind.Counter)
  /** The input tokens of the completed calls that reported their tokens. */
  case InputTokens extends CallMeasure("input_tokens",SeriesKind.Counter)
  /** The completion tokens of the completed annotation calls that reported their tokens. */
  case OutputTokens extends CallMeasure("output_tokens",SeriesKind.Counter)
  /** The completed calls that reported their tokens: an embedding call its input tokens, an annotation call those
    * of the prompt and of the completion together. A call that reported one of the two is counted as one that
    * reported none. */
  case UsageCalls extends CallMeasure("usage_calls",SeriesKind.Counter)
  /** The most calls that held a running slot at one moment of the minute. */
  case InFlightMax extends CallMeasure("in_flight_max",SeriesKind.ProcessGauge)
  /** The calls that ended in the minute: completed, cancelled and failed together. It is a gauge, so that a point
    * of several minutes and an hour's row hold the busiest minute's calls, where the counters hold the sum. */
  case EndedMax extends CallMeasure("ended_max",SeriesKind.ProcessGauge)
  /** From admission to the running slot, of every call that got one. */
  case Wait extends CallMeasure("wait",SeriesKind.Histogram)
  /** From the running slot to the end, of completed calls. */
  case Request extends CallMeasure("request",SeriesKind.Histogram)
  /** From admission to the end, of completed calls: the wait and the request of one call together, which is the time
    * its caller waited. It is a series of its own because a percentile of a sum is not the sum of two percentiles. */
  case Total extends CallMeasure("total",SeriesKind.Histogram)
}
object CallMeasure {
  private val embeddingOnly: Set[CallMeasure] = Set(Texts,Bytes)
  private val annotationOnly: Set[CallMeasure] = Set(OutputTokens)
  /** The measures of a role's calls: an embedding call has inputs and no completion, an annotation call the reverse. */
  def of(role: ModelRole): List[CallMeasure] = role match {
    case ModelRole.Embedding => values.toList.filterNot(annotationOnly)
    case ModelRole.Annotation => values.toList.filterNot(embeddingOnly)
  }
}

/** One series of the models' readings. The set is closed, [[Series.all]]: a series is one of its members, got from
  * this object and from nowhere else, and its name is what a store keeps of it. No name holds anything of a request:
  * a role, a purpose, a measure and a failure's name are fixed words. */
final class Series private (val name: String,val kind: SeriesKind) {
  override def toString: String = name
}
object Series {
  private val Separator = "/"
  private val calls: Map[(ModelPair,CallMeasure),Series] = (for {
    pair <- ModelPair.values.toList
    measure <- CallMeasure.of(pair.role)
  } yield (pair,measure) -> new Series(List(pair.role.code,pair.purpose,measure.code).mkString(Separator),measure.kind)).toMap
  private val failures: Map[(ModelPair,FailureName),Series] = (for {
    pair <- ModelPair.values.toList
    failure <- FailureName.values.toList
  } yield (pair,failure) -> new Series(List(pair.role.code,pair.purpose,"failed",failure.code).mkString(Separator),SeriesKind.Counter)).toMap
  /** The series of a measure of a pair's calls; None for a measure that the pair's role has not ([[CallMeasure.of]]). */
  def call(pair: ModelPair,measure: CallMeasure): Option[Series] = calls.get((pair,measure))
  /** The failed calls of a pair under one name. */
  def failed(pair: ModelPair,failure: FailureName): Series = failures((pair,failure))
  private val AllPurposes = "all"
  private val ofRoles: Map[ModelRole,Series] = ModelRole.values.map(role =>
    role -> new Series(List(role.code,AllPurposes,CallMeasure.EndedMax.code).mkString(Separator),CallMeasure.EndedMax.kind)).toMap
  /** The calls of a role that ended in the minute, whatever they were for: what [[CallMeasure.EndedMax]] is for a
    * pair. It is a series of its own because the busiest minute of a role's calls is the highest of the minutes'
    * sums, which the pairs' highest minutes do not give: they need not be the same minute. No purpose is `all`. */
  def ended(role: ModelRole): Series = ofRoles(role)
  /** The sources the index is to hold under the profile of the manifest in use. */
  val IndexSources: Series = new Series("index/sources",SeriesKind.StoreGauge)
  /** Those of them whose head is published under it. */
  val IndexEmbedded: Series = new Series("index/embedded",SeriesKind.StoreGauge)
  /** Those neither embedded nor failed. */
  val IndexPending: Series = new Series("index/pending",SeriesKind.StoreGauge)
  /** Those not embedded whose job's last attempt failed. */
  val IndexFailed: Series = new Series("index/failed",SeriesKind.StoreGauge)
  /** Written by every recording process for every minute it writes; its value: the seconds its readings cover. */
  val RecorderMinute: Series = new Series("recorder/minute",SeriesKind.Presence)
  val index: List[Series] = List(IndexSources,IndexEmbedded,IndexPending,IndexFailed)
  /** Every series, in a fixed order: of each pair its measures and then its failures, of each role its ended
    * calls, the index's four, the recorder's one. */
  val all: List[Series] = ModelPair.values.toList.flatMap { pair =>
    CallMeasure.of(pair.role).map(measure => calls((pair,measure)))++FailureName.values.toList.map(failure => failures((pair,failure)))
  }++ModelRole.values.toList.map(ofRoles)++index:+RecorderMinute
  private val byName: Map[String,Series] = all.map(series => series.name -> series).toMap
  private val places: Map[Series,Int] = all.zipWithIndex.toMap
  /** The series of a stored name; None for every other text. */
  def named(name: String): Option[Series] = byName.get(name)
  /** The place of a series in [[all]]. */
  def place(series: Series): Int = places(series)
}

/** The bounds of a duration's histogram, in whole microseconds, rising: the first ten are `round(1000 · 10^(k/10))`
  * for k = 0 to 9, and each later ten is ten times the ten before, so that a bucket spans a factor of about 1.26
  * from 1 ms to 794.3 s. A histogram has a count for each bound (the durations at or below it and above the bound
  * before) and one more, the last, for the durations beyond the largest bound. The bounds are part of what the
  * histogram series mean: other bounds would be other series, never another reading of stored counts. */
object DurationBounds {
  private val firstDecade = Vector(1000L,1259L,1585L,1995L,2512L,3162L,3981L,5012L,6310L,7943L)
  private val decades = 6
  private val decade = 10L
  val micros: Vector[Long] = Vector.iterate(firstDecade,decades)(_.map(_*decade)).flatten
  /** The counts of a histogram: one for each bound, and the last. */
  val counts: Int = micros.size+1
  /** The place of a duration's count: that of the first bound it does not exceed, the last place beyond them all. */
  def place(durationMicros: Long): Int = {
    var low=0; var high=micros.size
    while(low<high) {
      val middle=(low+high)>>>1
      if(micros(middle)<durationMicros) low=middle+1 else high=middle
    }
    low
  }
}

/** What one writer read of one series in one minute. `value`: a counter's increment in the minute, a gauge's level,
  * a histogram's number of observations, the presence's seconds. `total`: a histogram's sum of its observations in
  * microseconds, 0 for every other kind. `buckets`: a histogram's counts in the order of [[DurationBounds]], without
  * the zeros at their end; empty for every other kind. */
final case class Reading(series: Series,value: Long,total: Long,buckets: Vector[Long]) {
  /** Whether the reading has the shape of its series' kind and every number of it is 0 to
    * [[ModelReadings.MaxValue]]; a histogram's counts are at most [[DurationBounds.counts]], end with a count that is
    * not zero, and add up to its observations. */
  def wellFormed: Boolean = {
    def within(number: Long): Boolean = number>=0 && number<=ModelReadings.MaxValue
    within(value) && within(total) && buckets.forall(within) && (series.kind match {
      case SeriesKind.Histogram => buckets.size<=DurationBounds.counts && buckets.lastOption.forall(_>0) && buckets.sum==value
      case _ => total==0 && buckets.isEmpty
    })
  }
}
object Reading {
  /** A counter's, a gauge's or the presence's reading. */
  def of(series: Series,value: Long): Reading = Reading(series,value,0L,Vector.empty)
}

/** What a point of a history, or an hour's row, holds of one series: its readings of some minutes brought together,
  * each kind of series in its own way and each number in a place of its own. */
enum Aggregate {
  /** Of a counter: its increments, added over writers and minutes. */
  case Count(sum: Long)
  /** Of a gauge of a process: the readings of one minute added over its writers (two processes each hold what they
    * hold: an upper bound of what was held at one moment, exact for one process), and of the minutes the greatest. */
  case Peak(greatest: Long)
  /** Of a gauge of the store: of one minute the reading of one writer, the first by its id (the order of the
    * characters' codes); it is never added over writers. `last`: that of the latest minute that has one; `greatest`:
    * the greatest of them. */
  case Level(last: Long,greatest: Long)
  /** Of a histogram: the observations, their sum in microseconds and their counts (in the order of
    * [[DurationBounds]], without the zeros at their end), each added over writers and minutes. */
  case Spread(observations: Long,total: Long,buckets: Vector[Long])
  /** Of the recorder's presence. `minutes`: the minutes that at least one process recorded. `seconds`: of each such
    * minute the most seconds one process's readings cover, added. */
  case Covered(minutes: Int,seconds: Long)
}

/** What a history holds of one series in one point: `start` is the point's first minute ([[ModelHistory.read]]) or
  * hour ([[ModelHistory.readHours]]). */
final case class Point(start: Long,series: Series,held: Aggregate)

/** The state of an index, in whole sources. `sources`: those the index is to hold under the profile of the manifest
  * in use; `embedded`: those of them whose head is published under it; `failed`: those not embedded whose job's last
  * attempt failed; `pending`: those not embedded and not failed. Each is 0 to [[ModelReadings.MaxValue]]. */
final case class IndexState(sources: Long,embedded: Long,pending: Long,failed: Long) {
  /** Whether each of the four numbers is within its bounds. */
  def wellFormed: Boolean = readings.forall(_.wellFormed)
  /** The four readings of a minute. */
  def readings: List[Reading] = List(Reading.of(Series.IndexSources,sources),Reading.of(Series.IndexEmbedded,embedded),
    Reading.of(Series.IndexPending,pending),Reading.of(Series.IndexFailed,failed))
}
object IndexState {
  /** What an index without a profile refuses a call for its state with (`config`): it has nothing to embed with. */
  val NoProfile = "the state of an index is told of its profile, and this index has none"
}

/** One adoption of a manifest, as a manifest ledger gives it ([[AdoptedManifest]]): the manifest's id and the time of
  * the adoption. A manifest that was adopted, replaced and adopted anew has two adoptions, of two keys unless both
  * were recorded at the same microsecond: then they are one key, and what is recorded under it is of both. */
final case class AdoptionKey(manifestId: String,adoptedAt: Instant) {
  /** Whether the key is one a ledger gives: an id of 64 lowercase hexadecimal digits ([[EmbeddingManifest.id]]) and a
    * time of whole microseconds from [[ManifestLedger.FirstTime]] to [[ManifestLedger.LastTime]]. */
  def wellFormed: Boolean = manifestId.matches(AdoptionKey.Id) && !adoptedAt.isBefore(ManifestLedger.FirstTime) && !adoptedAt.isAfter(ManifestLedger.LastTime) &&
    adoptedAt.truncatedTo(ChronoUnit.MICROS)==adoptedAt
}
object AdoptionKey {
  private val Id = "[0-9a-f]{64}"
  def of(adopted: AdoptedManifest): AdoptionKey = AdoptionKey(adopted.manifest.id,adopted.adoptedAt)
}
/** What an index held under an adoption when a process last wrote a reading of it under that adoption: the state,
  * and the minute it was read in. */
final case class AdoptionReading(adoption: AdoptionKey,minute: Long,index: IndexState)

/** The calls of [[ModelReadings]] that write nothing: what a unit of work that only reads may make of the stored
  * readings of one namespace. [[ModelReadings]]' Scaladoc is the contract of both calls.
  *
  * '''How readings come together''' is [[Aggregate]]'s to say, kind by kind. A point without a reading of a series
  * has no [[Point]] of it: absent, never zero. The points of an answer are in the order of their starts, and those
  * of one start in the order of [[Series.all]].
  *
  * '''A read answers one state of the store.''' Every number of one [[read]], and of one [[readHours]], is of the
  * same state: what another unit of work commits while the call runs is in all of the answer or in none of it, and
  * a histogram's counts add up to its observations. Two calls of one unit of work are two reads, and the second
  * may answer a later state than the first. */
trait ModelHistory {
  /** The stored minutes `from` (included) to `until` (excluded) in points of `step` minutes: for each point and
    * each series with a reading in it, what its readings of the point's minutes come to. `invalid` for a `from` or
    * an `until` outside [[ModelReadings.FirstMinute]] to [[ModelReadings.LastMinute]], an `until` before `from`, a
    * `step` below 1, a range that is no whole number of steps, and more than [[ModelReadings.MaxPoints]] points. */
  def read(from: Long,until: Long,step: Int): List[Point]
  /** The settled hours `from` (included) to `until` (excluded) in points of `step` hours: for each point and each
    * series with a row in it, what its hours' rows come to: counters and histograms added, a process's gauge by its
    * greatest hour, the store's gauge by the `last` of its latest hour and the greatest `greatest`, the presence's
    * minutes and seconds added. An hour that was not settled has no row and gives nothing. `invalid` as [[read]],
    * with the hours of those minutes for bounds. */
  def readHours(from: Long,until: Long,step: Int): List[Point]
  /** The last reading of the index under each adoption of `of` that has one ([[ModelReadings.recordIndex]]), in
    * the order they were asked; an adoption nothing was written under has none. `invalid` for a key that is not
    * well formed ([[AdoptionKey.wellFormed]]), a key given twice and more than [[ModelReadings.MaxAdoptions]] keys. */
  def lastIndex(of: List[AdoptionKey]): List[AdoptionReading]
}

/** The stored readings of the models of one namespace, inside one unit of work of its caller and whatever stores
  * them: of each minute what each writer read of each series ([[Reading]]), and of each settled hour one row a
  * series ([[Aggregate]]). Every call takes part in the unit of work the view was obtained in and is atomic with
  * the rest of it; a unit that is abandoned leaves nothing.
  *
  * '''Series.''' A series is one of [[Series.all]] and a reading has the shape of its series' kind
  * ([[Reading.wellFormed]]). Nothing else is stored, and nothing of a request is in any of it: no owner, no text,
  * no address, no credential.
  *
  * '''Writers.''' A writer is one recording process: 22 characters of `A-Z a-z 0-9 _ -` (128 random bits as
  * base64url), which name no host and no account. Two writers never share a row, so what they recorded of one
  * minute adds up as [[Aggregate]] says and nothing is counted twice.
  *
  * '''Hours.''' A history of days is read from rows of an hour, which [[settle]] makes once from the hour's stored
  * minutes; minutes are kept for a shorter time than hours. An hour's row holds, of each series with a reading in
  * the hour, exactly what [[ModelHistory.read]] of its sixty minutes as one point answers: a counter's sum, a
  * histogram's added counts, a process's gauge by the greatest minute, the store's gauge by its last minute and by
  * its greatest, the presence by its minutes and seconds.
  *
  * '''A minute recorded after its hour was settled is not in the hour.''' A caller settles an hour only when every
  * process has had the time to write its minutes of it, so this happens only to a process that writes later than
  * that: one whose clock is behind another's, or one that was stopped with unwritten minutes for longer. Such a
  * minute is stored and read as a minute; the hour's row stays as it was made. What is lost is precision of a
  * history, never anything a service works with.
  *
  * '''Adoptions.''' Beside the minutes and the hours the readings keep, for each adoption of a manifest a process
  * ran under ([[AdoptionKey]]), the last reading of the index that was written under it: what the index held under
  * that model when the service last read it, which stays when the model is replaced. It is one row an adoption,
  * never expired and never settled into an hour: it is kept for as long as the ledger has the adoption.
  *
  * '''What is stored is checked at every read.''' A row whose series is none of the set, whose numbers are outside
  * 0 to [[ModelReadings.MaxValue]] (an hour's row: outside a `Long` that is not negative), or whose shape is not its
  * kind's is a fault: the call that reads it ([[ModelHistory.read]], [[ModelHistory.readHours]],
  * [[ModelHistory.lastIndex]], [[settle]]) fails with an `IllegalStateException` ("retrieval invariant"), and the
  * row is neither left out nor read as zero. */
trait ModelReadings extends ModelHistory {
  /** Stores what `writer` read in `minute`, all or none, among the calls of a writer made one after another. A
    * writer is one loop of one process, whose id is drawn at random and which makes its calls one after another: the
    * store does not arbitrate two calls of one writer and minute that run at once, and no caller makes them.
    * Refused before anything is read or written: `invalid` for a writer that is not 22 characters of base64url, a
    * minute outside [[ModelReadings.FirstMinute]] to [[ModelReadings.LastMinute]], no reading, a series given
    * twice, and a reading that is not well formed ([[Reading.wellFormed]]). `conflict` when the writer has readings
    * of that minute: a minute is written once, nothing is added or changed, and a caller that could not learn the
    * outcome of its unit takes `conflict` for "it is stored". Minutes arrive in any order. */
  def record(writer: String,minute: Long,readings: List[Reading]): Unit
  /** Keeps `index`, read in `minute`, as the last reading of the index under `adoption`, unless a reading of that
    * minute or of a later one is kept under it: then nothing changes. So of the readings written under one adoption
    * the one of the latest minute is kept, in whatever order they were written and by however many processes; of
    * two of one minute, the one written first. A writer calls it in the unit of work that records the minute.
    * `invalid` for a key that is not well formed ([[AdoptionKey.wellFormed]]), a minute outside
    * [[ModelReadings.FirstMinute]] to [[ModelReadings.LastMinute]] and a state outside its bounds
    * ([[IndexState.wellFormed]]). */
  def recordIndex(adoption: AdoptionKey,minute: Long,index: IndexState): Unit
  /** Makes the rows of `hour` (the minutes `hour · 60` to `hour · 60 + 59`) from the stored minutes of every
    * writer, as "Hours" says: it stores of the hour what one state of its minutes held, so a minute that another
    * unit of work commits while the call runs is in every number of the hour or in none. An hour that has rows is
    * left as it is, whatever was recorded since: the first
    * settling stands, and a second call changes nothing. An hour without a stored minute gets no row, and a later
    * call may still settle it. `invalid` for an hour outside the hours of [[ModelReadings.FirstMinute]] to
    * [[ModelReadings.LastMinute]]. */
  def settle(hour: Long): Unit
  /** Forgets the minutes before `before`, a bounded part a call: true when minutes before `before` are left, and
    * the call is made again. Once a call has answered false, no call answers from a minute before `before` that
    * was recorded before it: neither [[ModelHistory.read]] nor [[settle]]. A call that answers true has forgotten
    * a bounded part, whole minutes of it, and the rest is still read. Whether the store frees what it forgot is the
    * store's, and so is what it answers of a minute before `before` that is recorded afterwards. Hours, the
    * adoptions' readings and other namespaces are not touched. `invalid` for a `before` outside the minutes'
    * bounds. */
  def expireMinutes(before: Long): Boolean
  /** [[expireMinutes]] for the rows of hours before the hour `before` and [[ModelHistory.readHours]]. Minutes, the
    * adoptions' readings and other namespaces are not touched. */
  def expireHours(before: Long): Boolean
}
object ModelReadings {
  /** The greatest number of a reading: 2^40. No sum of the minutes of thirty days over a hundred writers leaves a
    * `Long`. */
  val MaxValue: Long = 1L<<40
  val MinutesAnHour = 60
  val SecondsAMinute = 60
  val FirstMinute: Long = 0L
  /** The last minute, that of the last time a manifest ledger keeps ([[ManifestLedger.LastTime]]). */
  val LastMinute: Long = ManifestLedger.LastTime.getEpochSecond/SecondsAMinute
  val FirstHour: Long = FirstMinute/MinutesAnHour
  val LastHour: Long = LastMinute/MinutesAnHour
  /** The most points of one read. */
  val MaxPoints = 288
  /** The most adoptions of one read of their readings. */
  val MaxAdoptions = 64
  /** The form of a writer's id. */
  private val Writer = "[A-Za-z0-9_-]{22}"
  def isWriter(text: String): Boolean = text.matches(Writer)
  /** What every implementation refuses of a record, in this order, as `invalid`. */
  def checkRecord(writer: String,minute: Long,readings: List[Reading]): Unit = {
    RetrievalChecks(isWriter(writer),"invalid","a writer of model readings is 22 characters of base64url")
    RetrievalChecks(minute>=FirstMinute && minute<=LastMinute,"invalid","a minute of model readings outside its bounds")
    RetrievalChecks(readings.nonEmpty,"invalid","a minute of model readings without a reading")
    RetrievalChecks(readings.map(_.series).distinct.size==readings.size,"invalid","a series given twice in a minute of model readings")
    RetrievalChecks(readings.forall(_.wellFormed),"invalid","a model reading that is not of its series' kind or outside its bounds")
  }
  /** What every implementation refuses of a reading of the index under an adoption, in this order, as `invalid`. */
  def checkIndex(adoption: AdoptionKey,minute: Long,index: IndexState): Unit = {
    RetrievalChecks(adoption.wellFormed,"invalid","an adoption of model readings is no key of a ledger's adoption")
    RetrievalChecks(minute>=FirstMinute && minute<=LastMinute,"invalid","a minute of model readings outside its bounds")
    RetrievalChecks(index.wellFormed,"invalid","a state of the index outside its bounds")
  }
  /** What every implementation refuses of a read of the adoptions' readings, as `invalid`. */
  def checkAdoptions(of: List[AdoptionKey]): Unit = {
    RetrievalChecks(of.size<=MaxAdoptions,"invalid","too many adoptions in one read of model readings")
    RetrievalChecks(of.forall(_.wellFormed),"invalid","an adoption of model readings is no key of a ledger's adoption")
    RetrievalChecks(of.distinct.size==of.size,"invalid","an adoption given twice in a read of model readings")
  }
  /** What every implementation refuses of a range of `first` to `last`, as `invalid`: the points it has otherwise. */
  def checkRange(from: Long,until: Long,step: Int,first: Long,last: Long): Int = {
    RetrievalChecks(from>=first && until<=last+1 && from<=until,"invalid","a range of model readings outside its bounds")
    RetrievalChecks(step>=1 && (until-from)%step==0 && (until-from)/step<=MaxPoints,"invalid","a range of model readings that is no whole number of steps, or of too many points")
    ((until-from)/step).toInt
  }
}
