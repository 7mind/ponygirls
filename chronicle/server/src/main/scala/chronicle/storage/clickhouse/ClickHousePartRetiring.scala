package chronicle.storage.clickhouse

import chronicle.{Claim, IndexingStage, StorageFailure, StorageFailureClass, Wire}
import chronicle.api.JobState
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.{AnswerTooLarge, ClickHouseFailure, Columns, KeyRange, Parameter, ReadLimits, ReadView, Row, SnapshotQuery, SnapshotTable, WriteView}
import scala.collection.mutable

/** Own embedding parts and their inbound legacy edges are one deletion group. The writer's snapshot proves
  * both lifetimes and all references, and the engine fences the block against another process's commit. */
private[clickhouse] final class ClickHousePartRetiring(storage: StorageUnits, bound: Int) {
  import ClickHousePartRetiring.*
  import ChronicleKinds.*

  private val log = System.getLogger(getClass.getName)

  def claim(claim: Claim): Unit = {
    var after = Option.empty[String]
    var more = true
    while (more) storage.unit(RetireUnit)(step(_, Some(claim), after)) match {
      case Next(key) => after = Some(key)
      case Done => more = false
      case Blocked(_, key, limit, _) => throw limit.refusal(key)
    }
  }

  def pass(): Unit = {
    var more = true
    var steps = 0
    try while (more && steps < StepsPerPass) {
      storage.unit(RetireUnit)(view => step(view, None, cursor(view))) match {
        case Next(_) => ()
        case Done => more = false
        case Blocked(prior, key, limit, later) =>
          report(limit.refusal(key))
          // No deletion from the refused group was staged. Only the conditional scan position may move.
          val next = Option.when(later)(key)
          if (next != prior) storage.unit(AdvanceUnit) { view =>
            if (cursor(view) == prior) save(view, next)
          }
          more = later
      }
      steps += 1
    } catch { case failure: StorageFailure if failure.origin.isInstanceOf[CensusLimit] => report(failure) }
  }

  private def report(failure: StorageFailure): Unit = log.log(System.Logger.Level.WARNING, failure.origin.getMessage)

  private def step(view: WriteView, claim: Option[Claim], after: Option[String]): Progress = {
    val prefix = claim.fold("")(of => Ckpt.prefix(of.jobId, of.runId, Embedding.toString))
    val page = view.range(KeyRange(Ckpt.name, prefix, after, Candidates + 1, reverse = false))
    val evidence = new Evidence(view)
    evidence.charge(page)
    val candidates = page.take(Candidates).map(row => row.key -> CkptRow.value(row))
    val selected = Vector.newBuilder[(String, String)]
    var rows = 0
    var measured = Measure.HeaderBytes
    var last = after
    var result = Option.empty[Progress]
    var position = 0
    // No census is needed if no checkpoint on this page is eligible, and never one census per candidate.
    lazy val inbound = references(view, candidates.collect { case (key, part) if part.stage == Embedding => key })
    val maxDeletes = math.min(bound, view.unitLimits.rows - 1)
    while (position < candidates.size && result.isEmpty) {
      val (key, part) = candidates(position)
      if (part.stage == Embedding) {
        try evidence.ended(part.job, part.run).filter(job => claim.forall(of => of.sessionId == job.source && of.owner == job.owner)).foreach { job =>
          inbound.getOrElse(key, References.All(Vector.empty)) match {
            case References.Over(limit) => throw limit
            case References.Later => result = Some(Next(last.get))
            case References.All(edges) =>
              // Prove holders before considering deletion cost. A pin is not a proposed deletion.
              val removable = edges.forall(edge => edge.stage == Embedding && edge.output == part.output) &&
                evidence.endedEdges(edges, job)
              if (removable) {
                val changes = Vector(Ckpt.name -> key) ++ part.content.map(content => CkHash.name -> CkHashRow.key(job.source, job.profile, part, content)) ++
                  edges.map(edge => CkRef.name -> CkRefRow.key(edge.job, edge.run, edge.stage, edge.window, edge.part))
                val cost = changes.iterator.map((kind, key) => Measure.deletion(kind, key)).sum
                if (changes.size > maxDeletes) throw Limit("part-delete-rows", changes.size.toLong, maxDeletes.toLong)
                if (cost + Measure.HeaderBytes > view.unitLimits.bytes) throw Limit("part-delete-bytes", cost + Measure.HeaderBytes, view.unitLimits.bytes)
                if (rows + changes.size > maxDeletes || measured + cost > view.unitLimits.bytes) result = Some(Next(last.get))
                else {
                  selected ++= changes
                  rows += changes.size
                  measured += cost
                }
              }
          }
        } catch { case limit: Limit =>
          result = Some(if (last == after) Blocked(after, key, limit, position + 1 < page.size) else Next(last.get))
        }
      }
      if (result.isEmpty) last = Some(key)
      position += 1
    }
    result.getOrElse(if (page.size > Candidates) Next(last.get) else Done) match {
      case refused: Blocked => refused
      case progress =>
        val next = progress match { case Next(key) => Some(key); case _ => None }
        val move = claim.isEmpty && next != after
        val cursorBytes = if (move) next.fold(Measure.deletion(PartPosition.name, PositionKey))(key => Measure.of(positionRow(key))) else 0L
        // The deletion may fit by itself even when bookkeeping doesn't. Deleted keys make progress in that case.
        val keep = move && rows > 0 && (rows + 2 > view.unitLimits.rows || measured + cursorBytes > view.unitLimits.bytes)
        selected.result().foreach((kind, key) => view.delete(kind, key))
        if (move && !keep) save(view, next)
        if (keep && after.nonEmpty) Next(after.get) else progress
    }
  }
}

private[clickhouse] object ClickHousePartRetiring {
  import ChronicleKinds.*
  private val Embedding = IndexingStage.Embedding
  private val Candidates = 32
  private val StepsPerPass = 8
  private val ProofBatch = 32 // fixed UUID keys; keep each getAll answer bounded separately as well
  private val ProofKeys = 512
  private val ProofBytes = 8L * 1024 * 1024
  private val ReferenceRows = 4096
  private val ReferenceBytes = 4L * 1024 * 1024
  private val NativeRows = 131072
  private val NativeBytes = 64L * 1024 * 1024
  private val NativeMemory = 96L * 1024 * 1024
  private val NativeLimits = Map(158 -> ("part-reference-native-rows", NativeRows.toLong),
    241 -> ("part-reference-memory", NativeMemory), 307 -> ("part-reference-native-bytes", NativeBytes))
  val RetireUnit = "retireParts"
  private val AdvanceUnit = "passOversizedPart"

  private final case class Limit(meter: String, used: Long, most: Long) extends RuntimeException {
    def refusal(key: String): StorageFailure = StorageFailure(StorageFailureClass.UnitTooLarge, Some(meter),
      new IllegalStateException(s"ClickHouse embedding part kept: coordinates=$key meter=$meter measured=$used limit=$most"))
  }
  private final class CensusLimit(key: String, meter: String, comparison: String) extends RuntimeException(
    s"ClickHouse embedding parts kept: firstCoordinates=$key meter=$meter $comparison")
  private sealed trait Progress
  private case object Done extends Progress
  private final case class Next(key: String) extends Progress
  private final case class Blocked(prior: Option[String], key: String, limit: Limit, later: Boolean) extends Progress

  private val PositionKey = PartPosition.key("parts")
  private def cursor(view: ReadView): Option[String] = view.get(PartPosition.name, PositionKey).map { row =>
    Wire.parse(row.body).asString.filter(_.nonEmpty).getOrElse(Stored.broken(PartPosition))
  }
  private def positionRow(key: String): Row = Row(PartPosition.name, PositionKey, Json.fromString(key).noSpaces, Columns.empty)
  private def save(view: WriteView, next: Option[String]): Unit = {
    val cost = next.fold(Measure.deletion(PartPosition.name, PositionKey))(key => Measure.of(positionRow(key))) + Measure.HeaderBytes
    if (cost > view.unitLimits.bytes) throw Limit("part-cursor-bytes", cost, view.unitLimits.bytes).refusal(next.getOrElse("end"))
    next match {
      case Some(key) => view.put(positionRow(key))
      case None => view.delete(PartPosition.name, PositionKey)
    }
  }

  private enum References {
    case All(edges: Vector[StoredReference])
    case Over(limit: Limit)
    case Later
  }
  private final case class Edge(donor: Int, key: String, body: String, seen: Long, bytes: Long, admitted: Boolean)
  private val Uuid = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
  private val Digits = 10
  private val Ordinal = s"(0|[1-9][0-9]{0,${Digits - 1}})"

  /** CkRef keys are holder addresses, not donor addresses. Scan the native reference domain at this head;
    * admit complete donor groups, not a prefix of any group's edges. A nonfit has only its own sentinel and
    * spends none of the other groups' result budget. A fitting group outside the page's cumulative budget
    * is revisited on the next keyset step, never read as an empty result. */
  private def references(view: ReadView, donors: Vector[String]): Map[String, References] = {
    val bytes = ReferenceBytes.min(ReadLimits.of(view.maxAnswerBytes).answerBytes)
    val fits = s"donor > 0 AND seen <= $ReferenceRows AND measured <= $bytes"
    val prefix = "OVER (ORDER BY donor RANGE BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW)"
    val weight = s"${Measure.HeaderBytes + CkRef.name.length} + length(key) + length(body)"
    // The address is derived from the body, even if the holder's stage is not Embedding. Treat an invalid or
    // ambiguous target as unknown, not as evidence that the row cannot name any of these donors.
    val stages = IndexingStage.values.iterator.map(stage => s"'$stage'").mkString(",")
    val valid = s"isValidJSON(body) AND length(fields) = arrayUniq(arrayMap(member -> member.1, fields)) AND " +
      s"match(job, '^$Uuid$$') AND match(run, '^$Uuid$$') AND stage IN ($stages) AND " +
      s"match(win, '^$Ordinal$$') AND match(part, '^$Ordinal$$') AND toInt64OrNull(win) <= ${Int.MaxValue} AND toInt64OrNull(part) <= ${Int.MaxValue}"
    val address = s"if($valid, concat(job, '/', run, '/', stage, '/', leftPad(win, $Digits, '0'), '/', leftPad(part, $Digits, '0')), '')"
    val query = SnapshotQuery("SELECT donor, seen, measured, admitted, if(admitted, key, '') AS edge_key, if(admitted, body, '') AS edge_body FROM " +
      s"(SELECT *, toUInt8($fits AND prefix_rows <= $ReferenceRows AND prefix_bytes <= $bytes) AS admitted FROM " +
      s"(SELECT *, sumIf(toUInt64(1), $fits) $prefix AS prefix_rows, sumIf(weight, $fits) $prefix AS prefix_bytes FROM " +
      "(SELECT *, count() OVER (PARTITION BY donor) AS seen, sum(weight) OVER (PARTITION BY donor) AS measured, " +
      "row_number() OVER (PARTITION BY donor) AS ordinal FROM " +
      s"(SELECT key, body, $weight AS weight, indexOf(splitByChar(' ', {donors:String}), target) AS donor FROM " +
      s"(SELECT key, body, $address AS target FROM " +
      "(SELECT key, body, JSONExtractString(body, 'job') AS job, JSONExtractString(body, 'run') AS run, " +
      "JSONExtractString(body, 'stage') AS stage, JSONExtractRaw(body, 'window') AS win, JSONExtractRaw(body, 'part') AS part, " +
      "JSONExtractKeysAndValuesRaw(body) AS fields FROM refs)) WHERE donor > 0 OR target = '')))) WHERE admitted OR ordinal = 1 " +
      s"SETTINGS max_threads=1, max_rows_to_read=$NativeRows, max_bytes_to_read=$NativeBytes, max_memory_usage=$NativeMemory, read_overflow_mode='throw'",
      List(SnapshotTable("refs", CkRef.name, "")), List("donors" -> Parameter.Text(donors.mkString(" "))))
    val found = try view.select(query)(r => Edge(r.whole("donor").toInt, r.text("edge_key"), r.text("edge_body"), r.whole("seen"), r.whole("measured"), r.whole("admitted") == 1L))
      catch { case error: ClickHouseFailure if error.exception.exists(NativeLimits.contains) =>
        val (meter, limit) = NativeLimits(error.exception.get)
        throw StorageFailure(StorageFailureClass.UnitTooLarge, Some(meter), new CensusLimit(donors.head, meter, s"limit=$limit"))
      }
    found.groupBy(_.donor).map { (index, group) =>
      val donor = donors.lift(index - 1).getOrElse(Stored.broken(CkRef))
      val head = group.head
      val proof = if (head.seen > ReferenceRows) References.Over(Limit("part-reference-rows", head.seen, ReferenceRows.toLong))
      else if (head.bytes > bytes) References.Over(Limit("part-reference-bytes", head.bytes, bytes))
      else if (!head.admitted) References.Later
      else {
        val rows = group.map(row => Row(CkRef.name, row.key, row.body, Columns.empty))
        if (head.seen != rows.size || rows.iterator.map(Measure.of).sum != head.bytes) Stored.broken(CkRef)
        val edges = rows.map(CkRefRow.value)
        if (!edges.forall(_.named == donor)) Stored.broken(CkRef)
        References.All(edges)
      }
      donor -> proof
    }
  }

  private final class Evidence(view: ReadView) {
    private val jobs = mutable.Map.empty[UUID, Option[StoredJob]]
    private val sources = mutable.Map.empty[UUID, Option[StoredSource]]
    private var asked = 0
    private var bytes = 0L
    def charge(rows: Iterable[Row]): Unit = {
      bytes += rows.iterator.map(Measure.of).sum
      if (bytes > ProofBytes) throw Limit("part-proof-bytes", bytes, ProofBytes)
    }
    private def find[A](kind: Kind, keys: Vector[UUID], decode: Row => A)(destination: mutable.Map[UUID, Option[A]]): Unit = {
      val missing = keys.distinct.filterNot(destination.contains)
      asked += missing.size
      if (asked > ProofKeys) throw Limit("part-proof-keys", asked.toLong, ProofKeys.toLong)
      missing.grouped(ProofBatch).foreach { batch =>
        val found = try view.getAll(batch.map(id => kind.name -> kind.key(id)), Nil).rows
        catch { case too: AnswerTooLarge => throw Limit("part-proof-bytes", too.measured, too.most) }
        charge(found.flatten)
        batch.zip(found).foreach { case (id, row) => destination(id) = row.map(decode) }
      }
    }
    def load(ids: Vector[UUID]): Unit = {
      find(Job, ids, row => JobRows.value(Job, row.body))(jobs)
      find(Src, ids.flatMap(id => jobs(id).filter(_.id == id).map(_.source)), SrcRow.value)(sources)
    }
    def endedEdges(edges: Vector[StoredReference], donor: StoredJob): Boolean =
      edges.map(edge => edge.job -> edge.run).distinct.grouped(ProofBatch).forall { batch =>
        load(batch.map(_._1))
        batch.forall((id, run) => ended(id, run).exists(holder => holder.source == donor.source && holder.owner == donor.owner))
      }
    def ended(id: UUID, run: UUID): Option[StoredJob] = {
      load(Vector(id))
      jobs(id).filter(job => job.id == id && sources(job.source).exists { source =>
        source.id == job.source && !source.tombstone && source.owner == job.owner && job.revision <= source.head &&
          (job.run != run || job.state == JobState.Complete || (job.state == JobState.Failed && job.revision < source.head))
      })
    }
  }
}
