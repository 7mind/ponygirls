package chronicle.storage.mongodb

import chronicle.storage.transfer.{ExportWitness, Refusal}
import chronicle.storage.transfer.Manifest.{Run as _, *}
import java.util.UUID
import ponygirls.mongodb.{ReadUnit, Stored}
import scala.collection.mutable

/** An independent native census for the wire orders not served by an existing index. All steps are
  * on caller-owned reads at the same witnessed head. This state contains neither a unit nor a payload. */
private[mongodb] final class MongoTransferPublicationCoreOrder(expected: ExportWitness.Target) {
  import MongoTransferPublicationCore.*
  import GenerationDocs.IntervalLocation

  private final case class Endpoints(start: Option[IntervalLocation], end: Option[IntervalLocation])
  private enum Phase { case Generations, Passages, Spans, Intervals, Done }
  private var phase = Phase.Generations
  private var after = Option.empty[String]
  private var groups = Vector.empty[((UUID, Int), Vector[(Key, Endpoints)])]
  private var group = 0
  private var sweep = Option.empty[LifetimeSweep]
  private val versionCounts = mutable.HashMap.empty[UUID, Int]
  private var measured = 0L
  private val origins = mutable.HashMap.empty[UUID, (UUID, Option[UUID], Option[Int])]
  private val versions = mutable.HashSet.empty[(UUID, Int)]
  private val nativeRanges = mutable.HashMap.empty[(UUID, chronicle.GenerationRows.Kind), Vector[Run]]
  private val passages = mutable.HashMap.empty[(UUID, Int), UUID]
  private val passageIds = mutable.HashSet.empty[(UUID, UUID)]
  private val spanGroups = mutable.HashMap.empty[Key, Int]
  private val contextGroups = mutable.HashMap.empty[Key, UUID]
  private val intervals = mutable.HashMap.empty[Key, Endpoints]
  private val counts = mutable.HashMap.empty[(UUID, Int), Int]

  /** Charged directory bytes (keys and fixed-width locations), independent of page size. */
  def bytes: Long = measured
  private def charge(key: Key, location: Int): Unit = {
    val next = Math.addExact(measured, encodeKey(key).size.toLong + location)
    ensure(next <= MongoTransferPublicationCoreOrder.DirectoryBytes, Refusal.Limit, key.kind, Some(key))
    measured = next
  }
  private def locate(key: Key, address: IntervalLocation): Unit = {
    val Vector(Part.Id(lineage), Part.Num(lane), _*) = key.parts: @unchecked
    val names = lineage -> lane.toInt
    val old = intervals.getOrElse(key, {
      val count = counts.getOrElse(names, 0) + 1
      ensure(count <= MongoTransferPublicationCoreOrder.IntervalGroup, Refusal.Limit, Kind.Interval, Some(key))
      counts(names) = count
      charge(key, 2 * MongoTransferPublicationCoreOrder.IntervalAddressBytes)
      Endpoints(None, None)
    })
    ensure((if (address.closed) old.end else old.start).isEmpty, Refusal.Duplicate, Kind.Interval, Some(key))
    intervals(key) = if (address.closed) old.copy(end = Some(address)) else old.copy(start = Some(address))
  }

  /** Advance the census, or validate a single group's lifetime/point sweep. True when ready. */
  def step(unit: ReadUnit, at: ExportWitness.Target, bounds: Bounds): Boolean = {
    val kind = phase match {
      case Phase.Generations => Kind.Generation
      case Phase.Passages => Kind.Passage
      case Phase.Spans => Kind.Span
      case Phase.Intervals => Kind.Interval
      case Phase.Done => Kind.Generation
    }
    checked(kind) {
      witness(unit, at, kind)
      ensure(at.snapshot == expected.snapshot, Refusal.TargetChanged, kind)
      phase match {
        case Phase.Generations =>
          if (after.isEmpty) noStage(unit)
          // A generation may contain many descriptors; charge and consume one whole product at a time.
          val docs = native(unit, GenerationDocs.collection, after, 1, Some(GenerationDocs.membershipFields))
          docs.foreach { document =>
            val gen = GenerationDocs.generation(document)
            val key = Key(Kind.Generation, Vector(Part.Id(gen.source), Part.Id(gen.id)))
            ensure(gen.published, Refusal.UnrepresentableStaging, Kind.Generation, Some(key))
            charge(key, 48)
            origins(gen.id) = ((gen.source, gen.lineageId, gen.version))
            // An explicitly retired pin retains its cut and identity, not its logical intervals.
            gen.version.filter(_ => !gen.retired).foreach { version =>
              ensure(versions.add(gen.lineage -> version), Refusal.Duplicate, Kind.Generation, Some(key))
              versionCounts(gen.lineage) = versionCounts.getOrElse(gen.lineage, 0) + 1
              val slice = GenerationDocs.membership(document, gen, history = true).getOrElse(refuse(Refusal.InvalidInterval, Kind.Interval,
                Some(Key(Kind.Interval, Vector(Part.Id(gen.lineage))))))
              PublicationMembership.lanes.foreach { lane =>
                val rows = slice.of(lane)
                ensure(rows.nonEmpty, Refusal.InvalidInterval, Kind.Interval, Some(Key(Kind.Interval, Vector(Part.Id(gen.lineage)))))
                val own = rows.map(_.run).filter(_.origin == gen.id)
                charge(Key(Kind.Generation, Vector(Part.Id(gen.source), Part.Id(gen.id))), own.size * 40)
                nativeRanges((gen.id, lane)) = own
                slice.of(lane).zipWithIndex.foreach { (row, index) =>
                  ensure(row.since <= version, Refusal.InvalidInterval, Kind.Interval, Some(key))
                  if (row.since == version) {
                    val interval = PublicationMembership.record(gen.lineage, lane, row, None)
                    locate(chronicle.storage.transfer.Manifest.key(interval), IntervalLocation(gen.id, lane, index, closed = false))
                  }
                }
                slice.closed.iterator.filter(_.kind == lane).zipWithIndex.foreach { (row, index) =>
                  val interval = PublicationMembership.record(gen.lineage, lane, row.active, Some(version))
                  locate(chronicle.storage.transfer.Manifest.key(interval), IntervalLocation(gen.id, lane, index, closed = true))
                }
              }
            }
            after = Some(gen.id.toString)
          }
          if (docs.isEmpty) { phase = Phase.Passages; after = None }
        case Phase.Passages =>
          val docs = native(unit, PassageDocs.collection, after, bounds.records, Some(PassageDocs.identityFields))
          docs.foreach { document =>
            val (origin, ordinal) = PassageDocs.named(document)
            val id = PassageDocs.identity(document)
            val key = Key(Kind.Passage, Vector(Part.Id(origin), Part.Num(ordinal), Part.Id(id)))
            owns(origin, chronicle.GenerationRows.Kind.Passage, (0, ordinal.toLong), key)
            ensure(passageIds.add(origin -> id) && passages.put((origin, ordinal), id).isEmpty, Refusal.Duplicate, Kind.Passage, Some(key))
            charge(key, 40)
            after = Some(Stored(PassageDocs.collection.name, document).id)
          }
          if (docs.isEmpty) { phase = Phase.Spans; after = None }
        case Phase.Spans =>
          val docs = native(unit, SpanDocs.collection, after, bounds.records, Some(ContentRows.only("_id")))
          docs.foreach { document =>
            val at = SpanDocs.position(document)
            at.passage match {
              case Some(ordinal) =>
                val id = passages.getOrElse((at.origin, ordinal), refuse(Refusal.MissingLink, Kind.Span,
                  Some(Key(Kind.Span, Vector(Part.Id(at.origin))))))
                val prefix = Key(Kind.Span, Vector(Part.Id(at.origin), Part.Id(id)))
                owns(at.origin, chronicle.GenerationRows.Kind.Span, (ordinal, at.ordinal), prefix)
                if (!spanGroups.contains(prefix)) { charge(prefix.copy(parts = prefix.parts :+ Part.Num(0L)), 4); spanGroups(prefix) = ordinal }
              case None =>
                val prefix = Key(Kind.Context, Vector(Part.Id(at.origin)))
                owns(at.origin, chronicle.GenerationRows.Kind.Context, (0, at.ordinal), prefix)
                if (!contextGroups.contains(prefix)) { charge(prefix.copy(parts = prefix.parts :+ Part.Num(0L)), 16); contextGroups(prefix) = at.origin }
            }
            after = Some(Stored(SpanDocs.collection.name, document).id)
          }
          if (docs.isEmpty) {
            groups = intervals.iterator.toVector.groupBy { (key, _) =>
              val Vector(Part.Id(lineage), Part.Num(lane), _*) = key.parts: @unchecked
              (lineage, lane.toInt)
            }.toVector
            phase = Phase.Intervals
          }
        case Phase.Intervals =>
          if (group == groups.size) phase = Phase.Done
          else {
            val current = sweep.getOrElse {
              val ((lineage, lane), entries) = groups(group)
              val created = new LifetimeSweep(lineage, lane, entries)
              sweep = Some(created)
              created
            }
            if (current.step(unit)) { group += 1; sweep = None }
          }
        case Phase.Done => ()
      }
      phase == Phase.Done
    }
  }

  private def owns(origin: UUID, kind: chronicle.GenerationRows.Kind, point: Points.Point, key: Key): Unit = {
    import scala.math.Ordering.Implicits.*
    val (_, _, version) = origins.getOrElse(origin, refuse(Refusal.MissingLink, key.kind, Some(key)))
    if (version.nonEmpty) {
      val runs = nativeRanges.getOrElse((origin, kind), Vector.empty)
      var lo = 0
      var hi = runs.size
      while (lo < hi) {
        val middle = (lo + hi) >>> 1
        if (runs(middle).hi <= point) lo = middle + 1 else hi = middle
      }
      ensure(lo < runs.size && runs(lo).lo <= point && point < runs(lo).hi, Refusal.InvalidInterval, key.kind, Some(key))
    }
  }

  /** One locator batch or one version/lane per witnessed read. The open tree and lifetime events
    * contain only one group's bounded descriptors; repeated carried snapshots are not accumulated. */
  private final class LifetimeSweep(lineage: UUID, lane: Int, entries: Vector[(Key, Endpoints)]) {
    import scala.math.Ordering.Implicits.*
    private val key = Key(Kind.Interval, Vector(Part.Id(lineage), Part.Num(lane)))
    private val exact = mutable.ArrayBuffer.empty[Record.Interval]
    private var loaded = 0
    private val active = mutable.TreeMap.empty[Position, Record.Interval]
    private lazy val starts = exact.toVector.groupBy(_.since.get)
    private lazy val ends = exact.toVector.filter(_.until.nonEmpty).groupBy(_.until.get)
    private val kind = chronicle.GenerationRows.Kind.valueOf(SegmentKind.values(lane).toString)
    private val versionsInGroup = versionCounts.getOrElse(lineage, 0)
    private var seen = 0

    def step(unit: ReadUnit): Boolean = if (loaded < entries.size) {
      val batch = entries.slice(loaded, loaded + Bounds.Production.records)
      val lookups = batch.flatMap { (key, ends) => ends.start.getOrElse(refuse(Refusal.MissingLink, Kind.Interval, Some(key))) +: ends.end.toVector }
      val rows = GenerationDocs.locatedIntervals(unit, lookups)
      exact ++= batch.map { (key, ends) =>
        val start = rows(ends.start.get)
        val row = ends.end.fold(start)(rows)
        ensure(chronicle.storage.transfer.Manifest.key(row) == key && row.copy(until = None) == start, Refusal.InvalidInterval, Kind.Interval, Some(key))
        val source = origins.get(lineage).map(_._1)
        ensure(source.nonEmpty && origins.get(row.origin).map(_._1) == source && row.stagedBy.forall(id => origins.get(id).map(_._1) == source),
          Refusal.MissingLink, Kind.Interval, Some(key))
        row
      }
      loaded += batch.size
      false
    } else {
      ensure(versions.contains(lineage -> seen), Refusal.InvalidInterval, Kind.Interval, Some(key))
      val stored = GenerationDocs.activeAt(unit, lineage, kind, seen, MongoTransferPublicationCoreOrder.IntervalGroup)
      ends.getOrElse(seen, Vector.empty).foreach(row => ensure(active.remove(row.lo).contains(row), Refusal.InvalidInterval, Kind.Interval, Some(key)))
      starts.getOrElse(seen, Vector.empty).foreach { row =>
        val prior = active.maxBefore(row.lo)
        val next = active.minAfter(row.lo)
        ensure(row.lo < row.hi && !active.contains(row.lo) && prior.forall(_._2.hi <= row.lo) && next.forall(row.hi <= _._1), Refusal.InvalidInterval, Kind.Interval, Some(key))
        active(row.lo) = row
      }
      PublicationMembership.validateLane(lineage, kind, active.valuesIterator.map(r => ((r.lo.major, r.lo.minor), (r.hi.major, r.hi.minor))))
      ensure(stored.iterator.sameElements(active.valuesIterator.map(_.copy(until = None))), Refusal.InvalidInterval, Kind.Interval, Some(key))
      seen += 1
      if (seen == versionsInGroup) {
        ensure(starts.keysIterator.forall(_ < seen) && ends.keysIterator.forall(_ < seen), Refusal.InvalidInterval, Kind.Interval, Some(key))
        true
      } else false
    }
  }

  def result(): Order = {
    ensure(phase == Phase.Done, Refusal.NotReady, Kind.Interval)
    def seek[A](entries: IterableOnce[(Key, A)]): Seek[A] = new Seek(entries.iterator.toVector.sortBy(_._1)(using keyOrder))
    Order(expected.snapshot, seek(intervals.iterator.map((key, ends) => key -> ends.end.orElse(ends.start).get)), seek(spanGroups), seek(contextGroups))
  }
}
private[mongodb] object MongoTransferPublicationCoreOrder {
  val IntervalGroup = 10000
  val DirectoryBytes = 128L * 1024 * 1024
  private val IntervalAddressBytes = 24
}
