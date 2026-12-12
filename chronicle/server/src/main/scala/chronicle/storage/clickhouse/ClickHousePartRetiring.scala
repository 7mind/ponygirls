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
    val candidates = page.take(Candidates)
    val selected = Vector.newBuilder[(String, String)]
    var rows = 0
    var measured = Measure.HeaderBytes
    var last = after
    var result = Option.empty[Progress]
    var position = 0
    // No census is needed if no checkpoint on this page is eligible, and never one census per candidate.
    lazy val inbound = references(view, candidates(position).key).groupBy(_.named)
    val maxDeletes = math.min(bound, view.unitLimits.rows - 1)
    while (position < candidates.size && result.isEmpty) {
      val row = candidates(position)
      val part = CkptRow.value(row)
      if (part.stage == Embedding) {
        try evidence.ended(part.job, part.run).filter(job => claim.forall(of => of.sessionId == job.source && of.owner == job.owner)).foreach { job =>
          val edges = inbound.getOrElse(row.key, Vector.empty)
          // Bad or cross-source legacy bindings aren't evidence for deleting a reference (nor its target).
          if (edges.forall(edge => edge.stage == Embedding && edge.output == part.output)) {
            val changes = Vector(Ckpt.name -> row.key) ++ part.content.map(content => CkHash.name -> CkHashRow.key(job.source, job.profile, part, content)) ++
              edges.map(edge => CkRef.name -> CkRefRow.key(edge.job, edge.run, edge.stage, edge.window, edge.part))
            val cost = changes.iterator.map((kind, key) => Measure.deletion(kind, key)).sum
            if (changes.size > maxDeletes) throw Limit("part-delete-rows", changes.size.toLong, maxDeletes.toLong)
            if (cost + Measure.HeaderBytes > view.unitLimits.bytes) throw Limit("part-delete-bytes", cost + Measure.HeaderBytes, view.unitLimits.bytes)
            if (edges.nonEmpty) evidence.load(edges.map(_.job))
            if (edges.forall(edge => evidence.ended(edge.job, edge.run).exists(holder => holder.source == job.source && holder.owner == job.owner))) {
              if (rows + changes.size > maxDeletes || measured + cost > view.unitLimits.bytes) result = Some(Next(last.get))
              else {
                selected ++= changes
                rows += changes.size
                measured += cost
              }
            }
          }
        } catch { case limit: Limit =>
          result = Some(if (last == after) Blocked(after, row.key, limit, position + 1 < page.size) else Next(last.get))
        }
      }
      if (result.isEmpty) last = Some(row.key)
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

  private final case class Edge(key: String, body: String, seen: Long, bytes: Long)
  /** CkRef keys are holder addresses, not donor addresses. No prefix, including a claim's, proves absence.
    * Read their exact targets from one complete bounded census. On overflow the answer contains only the
    * measurement, never a prefix that can be used as evidence. Bound the native read including old versions. */
  private def references(view: ReadView, first: String): Vector[StoredReference] = {
    val bytes = ReferenceBytes.min(ReadLimits.of(view.maxAnswerBytes).answerBytes)
    val fits = s"seen <= $ReferenceRows AND measured <= $bytes"
    val weight = s"${Measure.HeaderBytes + CkRef.name.length} + length(key) + length(body)"
    val query = SnapshotQuery(s"SELECT if($fits, key, '') AS edge_key, if($fits, body, '') AS edge_body, seen, measured FROM " +
      s"(SELECT key, body, count() OVER () AS seen, sum($weight) OVER () AS measured, row_number() OVER () AS ordinal " +
      s"FROM (SELECT key, body FROM refs LIMIT ${ReferenceRows + 1})) WHERE ($fits) OR ordinal = 1 " +
      s"SETTINGS max_threads=1, max_rows_to_read=$NativeRows, max_bytes_to_read=$NativeBytes, max_memory_usage=$NativeMemory, read_overflow_mode='throw'",
      List(SnapshotTable("refs", CkRef.name, "")), Nil)
    def refused(meter: String, detail: String): Nothing =
      throw StorageFailure(StorageFailureClass.UnitTooLarge, Some(meter), new CensusLimit(first, meter, detail))
    val found = try view.select(query)(r => Edge(r.text("edge_key"), r.text("edge_body"), r.whole("seen"), r.whole("measured")))
      catch { case error: ClickHouseFailure if error.exception.exists(NativeLimits.contains) =>
        val (meter, limit) = NativeLimits(error.exception.get)
        refused(meter, s"limit=$limit")
      }
    found.headOption.foreach { head =>
      if (head.seen > ReferenceRows) refused("part-reference-rows", s"atLeast=${head.seen} limit=$ReferenceRows")
      if (head.bytes > bytes) refused("part-reference-bytes", s"atLeast=${head.bytes} limit=$bytes")
      if (head.seen != found.size || found.iterator.map(row => Measure.of(Row(CkRef.name, row.key, row.body, Columns.empty))).sum != head.bytes) Stored.broken(CkRef)
    }
    found.map(row => CkRefRow.value(Row(CkRef.name, row.key, row.body, Columns.empty)))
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
    def ended(id: UUID, run: UUID): Option[StoredJob] = {
      load(Vector(id))
      jobs(id).filter(job => job.id == id && sources(job.source).exists { source =>
        source.id == job.source && !source.tombstone && source.owner == job.owner && job.revision <= source.head &&
          (job.run != run || job.state == JobState.Complete || (job.state == JobState.Failed && job.revision < source.head))
      })
    }
  }
}
