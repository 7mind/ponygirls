package ponygirls.retrieval

import scala.collection.immutable.SortedMap

/** The hand-written in-memory store of the models' readings: the whole of [[ModelReadings]] over immutable rows, one
  * unit of work at a time; a unit that fails leaves the rows untouched. It refuses what the port says is refused.
  * Tests and local experiments only: nothing survives the process.
  *
  * `rows`: what the stores keep. Stores over the same rows and namespace see the same readings, as two processes on
  * one database do. `expiryPart`: the most minutes, or hours, that one call of an expiry forgets (at least 1, else
  * `config`): a call that leaves older ones answers true, as a store that removes in bounded parts does.
  *
  * Where it differs from a database: units of work run one at a time, so none waits for another and none fails by
  * the store itself; a reading is kept as the object it was given, and a row is of a series of the set by its type. */
final class MemoryModelReadings(val namespace: String,rows: MemoryModelReadings.Rows,expiryPart: Int) {
  import MemoryModelReadings.*
  RetrievalChecks.text(namespace,128)
  RetrievalChecks(expiryPart>=1,"config","the part of an expiry of model readings is at least one")

  /** Runs `work` as one unit of work: alone, on the readings as the units before it left them; they change only
    * when it returns. A unit inside another unit of the same rows is refused. */
  def unit[A](work: ModelReadings => A): A = rows.exclusive(namespace) { before =>
    val view=new View(before)
    val result=work(view)
    (view.held,result)
  }
  /** Runs `work` as a unit of work that only reads, the same way; the rows stay as they were. */
  def read[A](work: ModelHistory => A): A = rows.exclusive(namespace)(before => (before,work(new View(before))))

  private final class View(var held: Held) extends ModelReadings {
    def record(writer: String,minute: Long,readings: List[Reading]): Unit = {
      ModelReadings.checkRecord(writer,minute,readings)
      val written=held.minutes.getOrElse(minute,Map.empty)
      RetrievalChecks(!written.contains(writer),"conflict","the writer has readings of that minute")
      held=held.copy(minutes=held.minutes.updated(minute,written.updated(writer,readings)))
    }
    def read(from: Long,until: Long,step: Int): List[Point] = {
      val points=ModelReadings.checkRange(from,until,step,ModelReadings.FirstMinute,ModelReadings.LastMinute)
      (0 until points).toList.flatMap { point =>
        val start=from+point.toLong*step
        gathered(held.minutes.range(start,start+step)).map((series,aggregate) => Point(start,series,aggregate))
      }
    }
    def readHours(from: Long,until: Long,step: Int): List[Point] = {
      val points=ModelReadings.checkRange(from,until,step,ModelReadings.FirstHour,ModelReadings.LastHour)
      (0 until points).toList.flatMap { point =>
        val start=from+point.toLong*step
        joined(held.hours.range(start,start+step).values.toList).map((series,aggregate) => Point(start,series,aggregate))
      }
    }
    def recordIndex(adoption: AdoptionKey,minute: Long,index: IndexState): Unit = {
      ModelReadings.checkIndex(adoption,minute,index)
      if(!held.adoptions.get(adoption).exists(_._1>=minute)) held=held.copy(adoptions=held.adoptions.updated(adoption,(minute,index)))
    }
    def lastIndex(of: List[AdoptionKey]): List[AdoptionReading] = {
      ModelReadings.checkAdoptions(of)
      of.flatMap(adoption => held.adoptions.get(adoption).map { (minute,index) =>
        if(minute<ModelReadings.FirstMinute || minute>ModelReadings.LastMinute || !index.wellFormed) fault("a stored reading of the index under an adoption is outside its bounds")
        AdoptionReading(adoption,minute,index)
      })
    }
    def settle(hour: Long): Unit = {
      RetrievalChecks(hour>=ModelReadings.FirstHour && hour<=ModelReadings.LastHour,"invalid","an hour of model readings outside its bounds")
      if(!held.hours.contains(hour)) {
        val first=hour*ModelReadings.MinutesAnHour
        val row=gathered(held.minutes.range(first,first+ModelReadings.MinutesAnHour))
        if(row.nonEmpty) held=held.copy(hours=held.hours.updated(hour,row))
      }
    }
    def expireMinutes(before: Long): Boolean = {
      RetrievalChecks(before>=ModelReadings.FirstMinute && before<=ModelReadings.LastMinute+1,"invalid","a bound of model readings outside its bounds")
      val (kept,left)=forgotten(held.minutes,before)
      held=held.copy(minutes=kept)
      left
    }
    def expireHours(before: Long): Boolean = {
      RetrievalChecks(before>=ModelReadings.FirstHour && before<=ModelReadings.LastHour+1,"invalid","a bound of model readings outside its bounds")
      val (kept,left)=forgotten(held.hours,before)
      held=held.copy(hours=kept)
      left
    }
    /** `stored` without its first keys before `before`, at most `expiryPart` of them, and whether more are left. */
    private def forgotten[A](stored: SortedMap[Long,A],before: Long): (SortedMap[Long,A],Boolean) = {
      val old=stored.rangeUntil(before).keys.toList
      (stored--old.take(expiryPart),old.size>expiryPart)
    }
  }
}
object MemoryModelReadings {
  /** What one namespace holds: of each minute what each writer read, of each settled hour its row, and of each
    * adoption the minute and the state of the last reading of the index under it. */
  private[retrieval] final case class Held(minutes: SortedMap[Long,Map[String,List[Reading]]],hours: SortedMap[Long,List[(Series,Aggregate)]],
    adoptions: Map[AdoptionKey,(Long,IndexState)])
  private val nothing=Held(SortedMap.empty,SortedMap.empty,Map.empty)
  private def fault(detail: String): Nothing = throw new IllegalStateException("retrieval invariant: "+detail)
  private def added(one: Long,other: Long): Long = try Math.addExact(one,other) catch { case _: ArithmeticException => fault("model readings add up beyond a Long") }
  /** Two histograms' counts, place by place, without the zeros at their end. */
  private def counts(one: Vector[Long],other: Vector[Long]): Vector[Long] =
    one.zipAll(other,0L,0L).map(added).reverse.dropWhile(_==0L).reverse

  /** What the readings of some minutes come to, series by series in the order of [[Series.all]] ([[Aggregate]]). A
    * stored reading that is not well formed is a fault. */
  private def gathered(minutes: SortedMap[Long,Map[String,List[Reading]]]): List[(Series,Aggregate)] = {
    // Of each minute, in the order of the minutes: its writers in the order of their ids, each with its readings.
    val ordered: List[List[(String,List[Reading])]] = minutes.values.toList.map(_.toList.sortBy(_._1))
    ordered.foreach(_.foreach(_._2.foreach(reading => if(!reading.wellFormed) fault("a stored model reading is not of its series' kind or outside its bounds"))))
    Series.all.flatMap { series =>
      // Of each minute that has a reading of the series: the readings of its writers, in the order of their ids.
      val read: List[List[Reading]] = ordered.map(_.flatMap(_._2.find(_.series eq series))).filter(_.nonEmpty)
      Option.when(read.nonEmpty)(series -> (series.kind match {
        case SeriesKind.Counter => Aggregate.Count(read.flatten.map(_.value).foldLeft(0L)(added))
        case SeriesKind.ProcessGauge => Aggregate.Peak(read.map(_.map(_.value).foldLeft(0L)(added)).max)
        case SeriesKind.StoreGauge => val levels=read.map(_.head.value); Aggregate.Level(levels.last,levels.max)
        case SeriesKind.Histogram =>
          val all=read.flatten
          Aggregate.Spread(all.map(_.value).foldLeft(0L)(added),all.map(_.total).foldLeft(0L)(added),all.map(_.buckets).foldLeft(Vector.empty[Long])(counts))
        case SeriesKind.Presence => Aggregate.Covered(read.size,read.map(_.map(_.value).max).foldLeft(0L)(added))
      }))
    }
  }
  /** What the rows of some hours come to, in the order of the hours, series by series ([[ModelHistory.readHours]]).
    * A row of another kind than its series' is a fault. */
  private def joined(hours: List[List[(Series,Aggregate)]]): List[(Series,Aggregate)] = Series.all.flatMap { series =>
    val rows=hours.flatMap(_.collect { case (`series`,aggregate) => aggregate })
    rows.foreach(row => if(kindOf(row)!=series.kind) fault("an hour's row of model readings is not of its series' kind"))
    rows.reduceOption[Aggregate] {
      case (Aggregate.Count(one),Aggregate.Count(other)) => Aggregate.Count(added(one,other))
      case (Aggregate.Peak(one),Aggregate.Peak(other)) => Aggregate.Peak(one.max(other))
      case (Aggregate.Level(_,one),Aggregate.Level(last,other)) => Aggregate.Level(last,one.max(other))
      case (Aggregate.Spread(n,total,one),Aggregate.Spread(m,more,other)) => Aggregate.Spread(added(n,m),added(total,more),counts(one,other))
      case (Aggregate.Covered(minutes,seconds),Aggregate.Covered(further,more)) => Aggregate.Covered(minutes+further,added(seconds,more))
      case _ => fault("an hour's row of model readings is not of its series' kind")
    }.map(series -> _)
  }
  /** The kind of series an aggregate is of. */
  private def kindOf(aggregate: Aggregate): SeriesKind = aggregate match {
    case _: Aggregate.Count => SeriesKind.Counter
    case _: Aggregate.Peak => SeriesKind.ProcessGauge
    case _: Aggregate.Level => SeriesKind.StoreGauge
    case _: Aggregate.Spread => SeriesKind.Histogram
    case _: Aggregate.Covered => SeriesKind.Presence
  }

  /** What stores keep: the readings of every namespace, changed by one unit of work at a time. */
  final class Rows {
    private var namespaces=Map.empty[String,Held]
    private var open=false
    private[MemoryModelReadings] def exclusive[A](namespace: String)(work: Held => (Held,A)): A = synchronized {
      if(open) throw new IllegalStateException("memory model readings invariant: a unit of work inside another")
      open=true
      try {
        val (after,result)=work(namespaces.getOrElse(namespace,nothing))
        namespaces=namespaces.updated(namespace,after)
        result
      } finally open=false
    }
    /** Puts a reading into the rows as it is, with no check: what a store holds that the port did not write. For
      * the suites that hold a store to its check of what it reads. */
    private[retrieval] def plant(namespace: String,writer: String,minute: Long,reading: Reading): Unit = synchronized {
      val held=namespaces.getOrElse(namespace,nothing)
      val written=held.minutes.getOrElse(minute,Map.empty)
      namespaces=namespaces.updated(namespace,held.copy(minutes=held.minutes.updated(minute,written.updated(writer,reading::written.getOrElse(writer,Nil)))))
    }
    /** Puts a reading of the index under an adoption into the rows as it is, with no check, likewise. */
    private[retrieval] def plantIndex(namespace: String,adoption: AdoptionKey,minute: Long,index: IndexState): Unit = synchronized {
      val held=namespaces.getOrElse(namespace,nothing)
      namespaces=namespaces.updated(namespace,held.copy(adoptions=held.adoptions.updated(adoption,(minute,index))))
    }
  }
}
