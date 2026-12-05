package ponygirls.retrieval.postgres

import ponygirls.retrieval.*
import ponygirls.runtime.{JdbcFailure,RuntimeFailure,ServerTimeout}
import ponygirls.storage.StorageFailure
import cats.effect.IO
import java.sql.{Connection,ResultSet}
import java.time.OffsetDateTime
import scala.concurrent.duration.FiniteDuration

/** The stored readings of the models of one namespace on PostgreSQL ([[ModelReadings]]): three tables that the caller
  * names. Every call runs on the caller's Connection and in the caller's transaction, as every call of
  * [[PostgresRetrieval]] does: nothing here begins or ends a transaction, and a connection in autocommit is `config`.
  *
  * '''The tables.''' `tables` names three tables of the definition [[PostgresModelReadings.definition]] gives, which
  * the connection resolves by its search path. The adapter's own are [[PostgresModelReadings.AdapterTables]],
  * created by its fifth migration: a service that keeps its index in the adapter's tables names those, and
  * `namespace` is its index's. A service with a schema and migrations of its own (Chronicle) creates the three from
  * the definition in a migration of its own and names them. A name is written into the statements, so it is a plain
  * identifier as [[PostgresManifestLedger]] takes one (lower-case ASCII letters, digits and underscores, no digit
  * first, at most [[PostgresManifestLedger.MaxTableBytes]] bytes), and the three differ, else `config`. They are
  * constants of the caller's code, never values of a configuration.
  *
  *  - '''Minutes''': a row for each namespace, minute, writer and series, `(value, total, buckets)` as
  *    [[Reading]] has them (`buckets` empty for a series that is no histogram).
  *  - '''Hours''': a row for each namespace, settled hour and series; each number of an [[Aggregate]] has a column
  *    of its own. `value`: a counter's sum, a histogram's observations, the last reading of a gauge of the store,
  *    the presence's seconds. `greatest`: the greatest reading of a gauge, of a process or of the store. `minutes`:
  *    the presence's minutes. `total`, `buckets`: a histogram's. A column that a series' kind does not use is 0, or
  *    empty.
  *  - '''Adoptions''': a row for each namespace and adoption (a manifest's id and the adoption's time), with the
  *    minute and the four numbers of the last reading of the index under it.
  *
  * '''A minute is written once by a writer.''' `record` looks for a row of the writer and the minute, then inserts
  * the readings in one statement; a row that another transaction stored in between is met by the table's key, and
  * is `conflict` as well. A writer is one process's loop, which records its minutes one after another.
  *
  * '''Reads''' bring the rows together in the database, a range in one statement of two parts: every series of
  * each point, and the histograms' counts of each point place by place. One statement reads one state of the
  * table at every isolation level, whoever began the transaction: every number of a `read`, of a `readHours` and of
  * the hour a `settle` stores is of the same committed state, and a histogram's counts add up to its observations
  * whatever another writer commits meanwhile. A read takes no lock that a writer, a settling or an expiry waits
  * for. A gauge of the store takes of each minute the reading of the first writer by the codes of its id's
  * characters (`COLLATE "C"`).
  *
  * '''Hours are settled one after another.''' `settle` takes an advisory lock of two keys until the transaction ends
  * ([[PostgresModelReadings.SettleLockClass]] and `hashtext` of the hours' table's name, `:` and the namespace's
  * key: PostgreSQL's key space of [[PostgresManifestLedger]]'s lock, under another first key), looks for a row of the
  * hour after it has the lock, and inserts what a read of the hour's sixty minutes as one point answers: one state
  * of those minutes, and a minute committed after it is in no number of the hour. Under read
  * committed the second of two transactions that settle one hour sees the first's rows and writes nothing; under an
  * isolation level whose statements read the state at the transaction's start it fails by the table's key, and
  * nothing of it exists.
  *
  * '''An expiry forgets whole minutes, or hours, a bounded number a call''': those before its bound among the first
  * [[PostgresModelReadings.ExpiryMinutesACall]] minutes from the oldest stored one (hours:
  * [[PostgresModelReadings.ExpiryHoursACall]]), in one `DELETE`, and then looks whether one before the bound is
  * left. The rows are deleted: the space is PostgreSQL's to give back.
  *
  * '''What is stored is checked at every read''', in the statement that reads it: a row whose series is none of the
  * set, whose numbers are outside their bounds or whose shape is not its series' kind's ([[Reading.wellFormed]] for a
  * minute; for an hour the columns of its kind, counts that add up to the observations, a greatest reading of the
  * store that is not below its last) fails the call with an `IllegalStateException` ("retrieval invariant"), as does
  * a sum beyond a `Long` and a reading of the index under an adoption outside its bounds. */
final class PostgresModelReadings private[postgres](val tables: PostgresModelReadings.Tables,val namespace: String,minutesACall: Int,hoursACall: Int) {
  def this(tables: PostgresModelReadings.Tables,namespace: String) = this(tables,namespace,PostgresModelReadings.ExpiryMinutesACall,PostgresModelReadings.ExpiryHoursACall)
  import Jdbc.*
  import PostgresModelReadings.*
  tables.validate()
  RetrievalChecks.text(namespace,128)
  RetrievalChecks(minutesACall>=1 && hoursACall>=1,"config","the part of an expiry of model readings is at least one")
  private val ns=key(namespace)
  private val (minutes,hours,adoptions)=(tables.minutes,tables.hours,tables.adoptions)

  /** The readings inside the caller's transaction. The caller owns the transaction: nothing here begins or ends it. */
  def on(c: Connection): ModelReadings = new View(c)
  /** The readings as a store: each unit of work is one transaction of `transactions`. A unit that only reads
    * tightens the transaction's statement timeout to its deadline before its first read, and never loosens it
    * ([[ServerTimeout.tightenTransaction]]); a deadline below a millisecond is `config`. A statement that runs out
    * of it is cancelled by PostgreSQL, and the unit fails as `transactions` fails for a cancelled statement. */
  def units(transactions: RetrievalTransactions): ModelReadingsStore = new ModelReadingsStore {
    def unit[A](work: ModelReadings => A): IO[A] = transactions.transaction(c => work(on(c)))
    def read[A](deadline: FiniteDuration)(work: ModelHistory => A): IO[A] = IO.defer {
      RetrievalChecks(deadline.toMillis>=MinDeadlineMillis,"config","a read of model readings needs a deadline of at least a millisecond")
      transactions.transaction { c => exec(c,ServerTimeout.tightenTransaction(ServerTimeout.Statement),deadline.toMillis); work(on(c)) }
    }
    def failureCode(error: Throwable): Option[String] = error match {
      case e: JdbcFailure => Some(e.code)
      case e: RuntimeFailure => Some(e.code)
      case e: StorageFailure => Some(e.failureClass.code)
      case _ => None
    }
  }

  /** Whether a row of the minutes, `m`, is one `record` writes ([[Reading.wellFormed]]); its one parameter is the
    * names of the histogram series. */
  private val minuteWellFormed = s"""m.value>=0 AND m.value<=$Max AND m.total>=0 AND m.total<=$Max AND coalesce(array_ndims(m.buckets),1)=1 AND
      CASE WHEN m.series=ANY(string_to_array(?,',')) THEN cardinality(m.buckets)<=$Counts
        AND coalesce((SELECT bool_and(b IS NOT NULL AND b>=0 AND b<=$Max) AND sum(b)=m.value FROM unnest(m.buckets) b),m.value=0)
        AND (cardinality(m.buckets)=0 OR m.buckets[array_upper(m.buckets,1)]>0)
      ELSE m.total=0 AND cardinality(m.buckets)=0 END"""
  /** A range of minutes in one statement, which reads one state of the table. Its rows of the part [[SeriesPart]]
    * are of each point and series: the readings added, the greatest minute's sum over its writers, the reading of
    * the first writer of the latest minute and the greatest such reading, the minutes, the greatest reading of each
    * minute added, the totals added, and whether every row is well formed. Its rows of the part [[CountsPart]] are
    * of each point, series and place: the counts added; only a row that has counts is opened for them, and most
    * rows are of series that have none. Parameters: for the first part the range's first minute, the step, the
    * histograms' names, the namespace and the range; for the second the first minute, the step, the namespace and
    * the range. */
  private val minutesSql = s"""SELECT $SeriesPart,(g.minute-?)/?,g.series,sum(g.added),max(g.added),(array_agg(g.chosen ORDER BY g.minute DESC))[1],max(g.chosen),count(*),sum(g.most),sum(g.total),bool_and(g.ok),
      NULL::bigint,NULL::numeric
    FROM (SELECT m.minute,m.series,sum(m.value) AS added,(array_agg(m.value ORDER BY m.writer COLLATE "C"))[1] AS chosen,max(m.value) AS most,sum(m.total) AS total,
        bool_and(coalesce($minuteWellFormed,false)) AS ok
      FROM $minutes m WHERE m.namespace=? AND m.minute>=? AND m.minute<? GROUP BY m.minute,m.series) g
    GROUP BY 2,g.series
    UNION ALL
    SELECT $CountsPart,(m.minute-?)/?,m.series,${List.fill(MinuteNumbers)("NULL").mkString(",")},b.place,sum(b.count)
    FROM $minutes m CROSS JOIN LATERAL unnest(m.buckets) WITH ORDINALITY AS b(count,place)
    WHERE m.namespace=? AND m.minute>=? AND m.minute<? AND cardinality(m.buckets)>0 GROUP BY 2,m.series,b.place"""
  /** Whether a row of the hours, `h`, is one `settle` writes. Parameters: the names of the histograms, of the
    * gauges of the store, of the gauges of a process, and the presence's name; every other series is a counter. */
  private val hourWellFormed = s"""h.value>=0 AND h.greatest>=0 AND h.minutes>=0 AND h.total>=0 AND coalesce(array_ndims(h.buckets),1)=1 AND
      CASE WHEN h.series=ANY(string_to_array(?,',')) THEN h.greatest=0 AND h.minutes=0 AND cardinality(h.buckets)<=$Counts
          AND coalesce((SELECT bool_and(b IS NOT NULL AND b>=0) AND sum(b)=h.value FROM unnest(h.buckets) b),h.value=0)
          AND (cardinality(h.buckets)=0 OR h.buckets[array_upper(h.buckets,1)]>0)
        WHEN h.series=ANY(string_to_array(?,',')) THEN h.greatest>=h.value AND h.minutes=0 AND h.total=0 AND cardinality(h.buckets)=0
        WHEN h.series=ANY(string_to_array(?,',')) THEN h.value=0 AND h.minutes=0 AND h.total=0 AND cardinality(h.buckets)=0
        WHEN h.series=? THEN h.greatest=0 AND h.total=0 AND cardinality(h.buckets)=0 AND h.minutes>=1 AND h.minutes<=${ModelReadings.MinutesAnHour}
        ELSE h.greatest=0 AND h.minutes=0 AND h.total=0 AND cardinality(h.buckets)=0 END"""
  /** A range of hours in one statement, as [[minutesSql]] is of minutes. Its rows of the part [[SeriesPart]] are of
    * each point and series: the values added, the greatest `greatest`, the value of the latest hour, the minutes
    * added, the totals added, and whether every row is well formed; those of the part [[CountsPart]] the counts
    * added of each point, series and place. */
  private val hoursSql = s"""SELECT $SeriesPart,(h.hour-?)/?,h.series,sum(h.value),max(h.greatest),(array_agg(h.value ORDER BY h.hour DESC))[1],sum(h.minutes),sum(h.total),
      bool_and(coalesce($hourWellFormed,false)),NULL::bigint,NULL::numeric
    FROM $hours h WHERE h.namespace=? AND h.hour>=? AND h.hour<? GROUP BY 2,h.series
    UNION ALL
    SELECT $CountsPart,(h.hour-?)/?,h.series,${List.fill(HourNumbers)("NULL").mkString(",")},b.place,sum(b.count)
    FROM $hours h CROSS JOIN LATERAL unnest(h.buckets) WITH ORDINALITY AS b(count,place)
    WHERE h.namespace=? AND h.hour>=? AND h.hour<? AND cardinality(h.buckets)>0 GROUP BY 2,h.series,b.place"""

  private final class View(c: Connection) extends ModelReadings {
    private def transaction(): Unit = RetrievalChecks(!c.getAutoCommit,"config","retrieval requires caller transaction")
    /** What one statement answered of a range, as points: each row of the part [[SeriesPart]] as `series` reads
      * it, with the counts of its point and series from the rows of the part [[CountsPart]], whose place and count
      * are the two columns after the first part's `numbers`. Points in the order of their starts, and those of one
      * start in the order of [[Series.all]]. */
    private def ranged(sql: String,numbers: Int,from: Long,step: Int,parameters: List[Value])(series: ResultSet => Found): List[Point] = {
      val (place,counted)=(FirstNumber+numbers,FirstNumber+numbers+1)
      val parts=rows(c,sql,parameters*) { r =>
        if(r.getInt(PartColumn)==SeriesPart) Left(series(r)) else Right((r.getLong(PointColumn),r.getString(SeriesColumn),r.getInt(place),exact(r.getBigDecimal(counted))))
      }
      // The counts of the histograms, by point and series: each a vector in the order of the places.
      val counts: Map[(Long,String),Vector[Long]] = parts.collect { case Right(count) => count }.groupMap(row => (row._1,row._2))(row => row._3 -> row._4).map { (of,places) =>
        val held=places.toMap
        of -> trimmed(Vector.tabulate(places.map(_._1).max)(place => held.getOrElse(place+1,0L)))
      }
      parts.collect { case Left(row) => row }.sortBy(row => (row.point,Series.place(row.series)))
        .map(row => Point(from+row.point*step,row.series,row.held(counts.getOrElse((row.point,row.series.name),Vector.empty))))
    }
    /** The stored minutes of a range as points, of one state of the table: what [[ModelHistory.read]] answers, and
      * what [[settle]] stores of an hour. */
    private def gathered(from: Long,until: Long,step: Int): List[Point] =
      ranged(minutesSql,MinuteNumbers,from,step,List[Value](from,step,HistogramNames,ns,from,until,from,step,ns,from,until)) { r =>
        val series=known(r.getString(SeriesColumn))
        if(!r.getBoolean(11)) fault("a stored model reading is not of its series' kind or outside its bounds")
        val held: Vector[Long] => Aggregate = series.kind match {
          case SeriesKind.Counter => val sum=exact(r.getBigDecimal(4)); _ => Aggregate.Count(sum)
          case SeriesKind.ProcessGauge => val peak=exact(r.getBigDecimal(5)); _ => Aggregate.Peak(peak)
          case SeriesKind.StoreGauge => val (last,greatest)=(r.getLong(6),r.getLong(7)); _ => Aggregate.Level(last,greatest)
          case SeriesKind.Histogram => val (observations,total)=(exact(r.getBigDecimal(4)),exact(r.getBigDecimal(10))); buckets => Aggregate.Spread(observations,total,buckets)
          case SeriesKind.Presence => val (stored,seconds)=(r.getLong(8),exact(r.getBigDecimal(9))); _ => Aggregate.Covered(Math.toIntExact(stored),seconds)
        }
        Found(r.getLong(PointColumn),series,held)
      }
    /** The settled hours of a range as points, of one state of the table ([[ModelHistory.readHours]]). */
    private def joined(from: Long,until: Long,step: Int): List[Point] =
      ranged(hoursSql,HourNumbers,from,step,List[Value](from,step,HistogramNames,StoreGaugeNames,ProcessGaugeNames,Series.RecorderMinute.name,ns,from,until,from,step,ns,from,until)) { r =>
        val series=known(r.getString(SeriesColumn))
        if(!r.getBoolean(9)) fault("an hour's row of model readings is not of its series' kind or outside its bounds")
        val held: Vector[Long] => Aggregate = series.kind match {
          case SeriesKind.Counter => val sum=exact(r.getBigDecimal(4)); _ => Aggregate.Count(sum)
          case SeriesKind.ProcessGauge => val peak=r.getLong(5); _ => Aggregate.Peak(peak)
          case SeriesKind.StoreGauge => val (last,greatest)=(r.getLong(6),r.getLong(5)); _ => Aggregate.Level(last,greatest)
          case SeriesKind.Histogram => val (observations,total)=(exact(r.getBigDecimal(4)),exact(r.getBigDecimal(8))); buckets => Aggregate.Spread(observations,total,buckets)
          case SeriesKind.Presence => val (stored,seconds)=(exact(r.getBigDecimal(7)),exact(r.getBigDecimal(4))); _ => Aggregate.Covered(Math.toIntExact(stored),seconds)
        }
        Found(r.getLong(PointColumn),series,held)
      }

    def record(writer: String,minute: Long,readings: List[Reading]): Unit = {
      transaction()
      ModelReadings.checkRecord(writer,minute,readings)
      RetrievalChecks(one(c,s"SELECT 1 FROM $minutes WHERE namespace=? AND minute=? AND writer=? LIMIT 1",ns,minute,writer)(_ => ()).isEmpty,"conflict",Written)
      val values: List[Value]=readings.flatMap(reading => List[Value](ns,minute,writer,reading.series.name,reading.value,reading.total,array(reading.buckets)))
      val stored=exec(c,s"INSERT INTO $minutes(namespace,minute,writer,series,value,total,buckets) VALUES "+readings.map(_ => "(?,?,?,?,?,?,?::bigint[])").mkString(",")+" ON CONFLICT DO NOTHING",values*)
      RetrievalChecks(stored==readings.size,"conflict",Written)
    }
    def recordIndex(adoption: AdoptionKey,minute: Long,index: IndexState): Unit = {
      transaction()
      ModelReadings.checkIndex(adoption,minute,index)
      exec(c,s"""INSERT INTO $adoptions(namespace,id,adopted_at,minute,sources,embedded,pending,failed) VALUES(?,?,?,?,?,?,?,?)
        ON CONFLICT(namespace,id,adopted_at) DO UPDATE SET minute=EXCLUDED.minute,sources=EXCLUDED.sources,embedded=EXCLUDED.embedded,pending=EXCLUDED.pending,failed=EXCLUDED.failed
        WHERE $adoptions.minute<EXCLUDED.minute""",ns,adoption.manifestId,adoption.adoptedAt,minute,index.sources,index.embedded,index.pending,index.failed)
      ()
    }
    def lastIndex(of: List[AdoptionKey]): List[AdoptionReading] = {
      transaction()
      ModelReadings.checkAdoptions(of)
      if(of.isEmpty) Nil
      else {
        val keys: List[Value]=ns::of.flatMap(adoption => List[Value](adoption.manifestId,adoption.adoptedAt))
        val found=rows(c,s"SELECT id,adopted_at,minute,sources,embedded,pending,failed FROM $adoptions WHERE namespace=? AND (id,adopted_at) IN ("+of.map(_ => "(?,?)").mkString(",")+")",keys*) { r =>
          val reading=AdoptionReading(AdoptionKey(r.getString(1),r.getObject(2,classOf[OffsetDateTime]).toInstant),r.getLong(3),IndexState(r.getLong(4),r.getLong(5),r.getLong(6),r.getLong(7)))
          if(reading.minute<ModelReadings.FirstMinute || reading.minute>ModelReadings.LastMinute || !reading.index.wellFormed) fault("a stored reading of the index under an adoption is outside its bounds")
          reading.adoption -> reading
        }.toMap
        of.flatMap(found.get)
      }
    }
    def read(from: Long,until: Long,step: Int): List[Point] = {
      transaction()
      if(ModelReadings.checkRange(from,until,step,ModelReadings.FirstMinute,ModelReadings.LastMinute)==0) Nil else gathered(from,until,step)
    }
    def readHours(from: Long,until: Long,step: Int): List[Point] = {
      transaction()
      if(ModelReadings.checkRange(from,until,step,ModelReadings.FirstHour,ModelReadings.LastHour)==0) Nil else joined(from,until,step)
    }
    def settle(hour: Long): Unit = {
      transaction()
      RetrievalChecks(hour>=ModelReadings.FirstHour && hour<=ModelReadings.LastHour,"invalid","an hour of model readings outside its bounds")
      exec(c,"SELECT pg_advisory_xact_lock(?,hashtext(?))",SettleLockClass,hours+LockSeparator+ns)
      if(one(c,s"SELECT 1 FROM $hours WHERE namespace=? AND hour=? LIMIT 1",ns,hour)(_ => ()).isEmpty) {
        val first=hour*ModelReadings.MinutesAnHour
        val row=gathered(first,first+ModelReadings.MinutesAnHour,ModelReadings.MinutesAnHour)
        if(row.nonEmpty) {
          val values: List[Value]=row.flatMap { point =>
            val (value,greatest,covered,total,buckets)=point.held match {
              case Aggregate.Count(sum) => (sum,NotUsed,NoMinutes,NotUsed,Vector.empty[Long])
              case Aggregate.Peak(greatest) => (NotUsed,greatest,NoMinutes,NotUsed,Vector.empty[Long])
              case Aggregate.Level(last,greatest) => (last,greatest,NoMinutes,NotUsed,Vector.empty[Long])
              case Aggregate.Spread(observations,total,buckets) => (observations,NotUsed,NoMinutes,total,buckets)
              case Aggregate.Covered(stored,seconds) => (seconds,NotUsed,stored,NotUsed,Vector.empty[Long])
            }
            List[Value](ns,hour,point.series.name,value,greatest,covered,total,array(buckets))
          }
          exec(c,s"INSERT INTO $hours(namespace,hour,series,value,greatest,minutes,total,buckets) VALUES "+row.map(_ => "(?,?,?,?,?,?,?,?::bigint[])").mkString(","),values*)
          ()
        }
      }
    }
    def expireMinutes(before: Long): Boolean = {
      transaction()
      RetrievalChecks(before>=ModelReadings.FirstMinute && before<=ModelReadings.LastMinute+1,"invalid","a bound of model readings outside its bounds")
      forgotten(minutes,"minute",before,minutesACall)
    }
    def expireHours(before: Long): Boolean = {
      transaction()
      RetrievalChecks(before>=ModelReadings.FirstHour && before<=ModelReadings.LastHour+1,"invalid","a bound of model readings outside its bounds")
      forgotten(hours,"hour",before,hoursACall)
    }
    /** Deletes the rows of `table` before `before` among the first `part` values of `column` from the oldest
      * stored one, and answers whether a row before `before` is left. */
    private def forgotten(table: String,column: String,before: Long,part: Int): Boolean = {
      exec(c,s"DELETE FROM $table WHERE namespace=? AND $column<? AND $column<(SELECT min($column) FROM $table WHERE namespace=? AND $column<?)+?",ns,before,ns,before,part)
      one(c,s"SELECT 1 FROM $table WHERE namespace=? AND $column<? LIMIT 1",ns,before)(_ => ()).nonEmpty
    }
  }
}
object PostgresModelReadings {
  /** The three tables of a store of model readings. */
  final case class Tables(minutes: String,hours: String,adoptions: String) {
    /** `config` unless each name is a plain identifier and the three differ. */
    def validate(): Unit = {
      List(minutes,hours,adoptions).foreach(table => RetrievalChecks(table.matches(PlainIdentifier) && table.length<=PostgresManifestLedger.MaxTableBytes,"config","a table of model readings is no plain identifier"))
      RetrievalChecks(Set(minutes,hours,adoptions).size==TableCount,"config","the tables of model readings are three tables")
    }
  }
  /** The tables among the adapter's own, which its fifth migration creates. */
  val AdapterTables: Tables = Tables("pony_retrieval_model_minutes","pony_retrieval_model_hours","pony_retrieval_model_adoptions")
  /** The most minutes one call of an expiry forgets: an hour of them. */
  val ExpiryMinutesACall = 60
  /** The most hours one call of an expiry forgets: a day of them. */
  val ExpiryHoursACall = 24
  /** The first key of every settling's advisory lock, in PostgreSQL's key space of the locks of two keys. */
  val SettleLockClass = 71393727
  private val LockSeparator = ":"
  private val TableCount = 3
  private val MinDeadlineMillis = 1L
  private val PlainIdentifier = "[a-z_][a-z0-9_]*"
  private val Max = ModelReadings.MaxValue
  private val Counts = DurationBounds.counts
  /** In a column of an hour's row that the series' kind does not use. */
  private val NotUsed = 0L
  private val NoMinutes = 0
  private val Written = "the writer has readings of that minute"
  private val NameSeparator = ","
  /** The two parts of a statement that brings a range together, by its first column: a row of a point and series,
    * and a row of a point, series and place of a histogram's counts. Both parts begin with the part, the point and
    * the series; then come the first part's numbers, as many as the range's statement has, and the second part's
    * place and count. */
  private val SeriesPart = 0
  private val CountsPart = 1
  private val PartColumn = 1
  private val PointColumn = 2
  private val SeriesColumn = 3
  private val FirstNumber = 4
  /** The numbers of a row of the first part: of minutes eight, of hours six. */
  private val MinuteNumbers = 8
  private val HourNumbers = 6
  private def names(kind: SeriesKind): String = Series.all.filter(_.kind==kind).map(_.name).mkString(NameSeparator)
  private val HistogramNames = names(SeriesKind.Histogram)
  private val StoreGaugeNames = names(SeriesKind.StoreGauge)
  private val ProcessGaugeNames = names(SeriesKind.ProcessGauge)
  /** The statements that create the tables of a store under the names of `tables`, for a caller's own migration:
    * for [[AdapterTables]], letter for letter the statements of the adapter's fifth migration. `config` for names
    * that the store's constructor refuses. */
  def definition(tables: Tables): String = {
    tables.validate()
    List(
      s"CREATE TABLE ${tables.minutes}(namespace text NOT NULL,minute bigint NOT NULL,writer text NOT NULL,series text NOT NULL,value bigint NOT NULL,total bigint NOT NULL,buckets bigint[] NOT NULL,PRIMARY KEY(namespace,minute,writer,series));",
      s"CREATE TABLE ${tables.hours}(namespace text NOT NULL,hour bigint NOT NULL,series text NOT NULL,value bigint NOT NULL,greatest bigint NOT NULL,minutes integer NOT NULL,total bigint NOT NULL,buckets bigint[] NOT NULL,PRIMARY KEY(namespace,hour,series));",
      s"CREATE TABLE ${tables.adoptions}(namespace text NOT NULL,id text NOT NULL,adopted_at timestamptz NOT NULL,minute bigint NOT NULL,sources bigint NOT NULL,embedded bigint NOT NULL,pending bigint NOT NULL,failed bigint NOT NULL,PRIMARY KEY(namespace,id,adopted_at));"
    ).mkString("\n")
  }
  /** A row of a statement that brought a range together: its point, its series, and its aggregate once the
    * histogram's counts are there. */
  private final case class Found(point: Long,series: Series,held: Vector[Long] => Aggregate)
  private def fault(detail: String): Nothing = throw new IllegalStateException("retrieval invariant: "+detail)
  private def known(name: String): Series = Series.named(name).getOrElse(fault("a stored model reading is of no series of the set"))
  /** A sum as a `Long`; one beyond it is a fault. */
  private def exact(sum: java.math.BigDecimal): Long = try sum.longValueExact catch { case _: ArithmeticException => fault("model readings add up beyond a Long") }
  private def trimmed(counts: Vector[Long]): Vector[Long] = counts.reverse.dropWhile(_==0L).reverse
  /** A histogram's counts as the text of a PostgreSQL array of whole numbers. */
  private def array(counts: Vector[Long]): String = counts.mkString("{",",","}")
}
