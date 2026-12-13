package chronicle.storage.mongodb

import chronicle.{Claim, IndexingStage, StorageFailure, StorageFailureClass}
import chronicle.api.JobState
import com.mongodb.client.model.{Aggregates, Filters}
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, Query, ReadUnit, Stored, WriteUnit}
import java.util.UUID
import scala.collection.mutable

/** An ended run's own embedding part, its value chunks and the exact inbound legacy embedding references are
  * one deletion group. The read-only probe avoids empty transactions. All deletion decisions are made again in
  * the ordered writer's snapshot; the runtime's head fence protects them from another process's commits. */
private[mongodb] final class PartRetiring(storage: StorageUnits) {
  import PartRetiring.*

  private val bounds = UnitBounds(
    math.min(storage.limits.unit.documents, UnitBounds.production.documents),
    math.min(storage.limits.unit.indexEntries, UnitBounds.production.indexEntries))

  def claim(claim: Claim): Unit = {
    val scope = Some(Scope(claim.sessionId, claim.jobId, claim.runId))
    if (storage.reading(found(_, scope))) {
      var more = true
      var after = Option.empty[String]
      while (more) storage.unit(Units.RetireParts)(step(_, scope, after)) match {
        case More(next) => after = next
        case Done => more = false
        case Blocked(_, _, error) => throw error
      }
    }
  }

  def pass(): Unit = if (storage.reading(unit => cursor(unit).nonEmpty || found(unit, None))) {
    var more = true
    var steps = 0
    while (more && steps < StepsPerPass) {
      storage.unit(Units.RetireParts)(unit => step(unit, None, cursor(unit))) match {
        case More(_) => ()
        case Done => more = false
        case Blocked(prior, key, error) =>
          // Only bookkeeping may pass an indivisible refusal. Even on the final step, its deletion took no
          // write budget: advance separately so the next pass does not stop at the very same group.
          storage.unit(Units.PassOversizedPart) { unit =>
            if (cursor(unit) == prior) {
              bounds.admit(1, cursorRows.entries)
              cursorRows.in(unit).put(cursorDoc(key))
            }
          }
          throw error
      }
      steps += 1
    }
  }

  private def found(unit: ReadUnit, scope: Option[Scope]): Boolean =
    Work.collection.in(unit).first(Work.retirementPage(scope.map(_.range), None, 1).projected(ContentRows.keyAlone)).nonEmpty

  private def step(unit: WriteUnit, scope: Option[Scope], after: Option[String]): Step = {
    val page = Work.collection.in(unit).all(Work.retirementPage(scope.map(_.range), after, Candidates + 1))
    val evidence = new Evidence(unit)
    val groups = Vector.newBuilder[Group]
    var total = Cost.empty
    var position = 0
    var probes = ProbeRows
    var last = after
    var answer: Option[Step] = None
    val candidates = math.min(page.size, Candidates)
    while (position < candidates && answer.isEmpty) {
      val row = page(position)
      val own = Work.work(row) match {
        case own: StoredCheckpoint => own
        case _ => StoredKeys.broken(Work.collection, "kind")
      }
      if (scope.forall(_.source == own.source) && evidence.ended(own)) {
        if (own.chunks < 1) StoredKeys.broken(Work.collection, "chunks")
        val withoutEdges = Cost(1L + own.chunks, Work.collection.entries.toLong + own.chunks, ContentRows.size(row))
        val available = math.min(bounds.documents - withoutEdges.documents,
          (bounds.indexEntries - withoutEdges.entries) / Work.collection.entries)
        // One sentinel proves non-fit, and the total number of reverse rows fetched in this unit is bounded
        // even when many candidates are pinned. A partially examined group starts afresh in the next unit.
        val edgeLimit = math.max(0L, available).toInt + 1
        val read = math.min(edgeLimit, probes)
        val references = if (read == 0) Vector.empty else Work.collection.in(unit).all(Work.inbound(own.at, read))
        probes -= references.size
        val edges = references.map(Work.work)
        val valid = edges.forall {
          case edge: StoredReference => edge.at.stage == IndexingStage.Embedding && edge.named == own.at && edge.source == own.source && edge.output == own.output
          case _ => false
        }
        if (valid && evidence.endedAll(edges)) {
          if (read < edgeLimit && references.size == read) answer = Some(More(last))
          else {
            val metadata = withoutEdges + Cost(references.size.toLong, references.size.toLong * Work.collection.entries, references.iterator.map(ContentRows.size).sum)
            val cost = if (fits(metadata)) metadata + Cost(0, 0, chunkBytes(unit, own)) else metadata
            if (!fits(cost) && position == 0) {
              answer = Some(Blocked(after, own.at.key, refusal(own.at, cost)))
            } else if (!fits(total + cost)) {
              answer = Some(More(last))
            } else {
              groups += Group(own, edges.map(_.at.key))
              total += cost
            }
          }
        }
      }
      if (answer.isEmpty) last = Some(own.at.key)
      position += 1
    }
    val result = answer.getOrElse(if (page.size > candidates) More(last) else Done)
    result match {
      case blocked: Blocked => blocked
      case _ =>
        val next = result match { case More(key) => key; case _ => None }
        val move = scope.isEmpty && after != next
        val charged = if (move) total + Cost.cursor(next.orElse(after).get) else total
        // The end of a page need not move the cursor. If a move is useful but would not fit beside
        // the deletions, the deleted keys themselves make progress: resume from the unchanged cursor.
        val keep = total.documents > 0 && !fits(charged)
        admit(if (keep) total else charged)
        val selected = groups.result()
        remove(unit, Work.collection, selected.flatMap(group => group.own.at.key +: group.edges))
        remove(unit, Values.collection, selected.flatMap(group => (0 until group.own.chunks).map(group.own.place.key)))
        if (move && !keep) next match {
          case Some(key) => cursorRows.in(unit).put(cursorDoc(key))
          case None => cursorRows.in(unit).delete(CursorId); ()
        }
        if (keep) More(after) else result
    }
  }

  private def fits(cost: Cost): Boolean = cost.documents <= bounds.documents && cost.entries <= bounds.indexEntries && cost.bytes <= UnitBytes
  private def admit(cost: Cost): Unit = {
    bounds.admit(cost.documents, cost.entries)
    if (cost.bytes > UnitBytes)
      throw StorageFailure(StorageFailureClass.UnitTooLarge, Some(UnitBounds.State), new IllegalStateException(s"part removal would take ${cost.bytes} BSON bytes, beyond $UnitBytes"))
  }
  private def refusal(at: Coordinates, cost: Cost): StorageFailure = {
    // The reverse probe may have stopped at a sentinel; chunk bytes may not have been read.
    val exceeded = Vector(("documents", cost.documents, bounds.documents.toLong),
      ("index entries", cost.entries, bounds.indexEntries.toLong), ("BSON preimage bytes", cost.bytes, UnitBytes))
      .collect { case (meter, observed, limit) if observed > limit => s"$meter >= $observed (limit $limit)" }
    StorageFailure(StorageFailureClass.UnitTooLarge, Some(UnitBounds.State),
      new IllegalStateException(s"embedding part ${at.key} exceeds ${UnitBounds.State}: ${exceeded.mkString(", ")}"))
  }
}

private[mongodb] object PartRetiring {
  private val Candidates = 256
  private val StepsPerPass = 8
  private val ProbeRows = UnitBounds.production.documents + 1
  // Measured BSON preimages, not driver response sizes. An admitted checkpoint can hold up to 48 MiB of text.
  private val UnitBytes = 64L * 1024 * 1024
  val cursorRows: Collection = Collection("ch_part_retirement", Vector.empty)
  private val CursorId = "parts"
  private val After = "after"
  private val Size = "bytes"
  private def cursorDoc(key: String): BsonDocument = Doc("_id" -> Doc.text(CursorId), After -> Doc.text(key))
  private def cursor(unit: ReadUnit): Option[String] = cursorRows.in(unit).get(CursorId).map(doc => Stored(cursorRows.name, doc).text(After))

  private final case class Scope(source: UUID, job: UUID, run: UUID) {
    def range: org.bson.conversions.Bson = Keys.under(Keys.id(job), Keys.id(run), Keys.text(IndexingStage.Embedding.toString))
  }
  private sealed trait Step
  private case object Done extends Step
  private final case class More(after: Option[String]) extends Step
  private final case class Blocked(prior: Option[String], key: String, error: StorageFailure) extends Step
  private final case class Group(own: StoredCheckpoint, edges: Vector[String])
  private final case class Cost(documents: Long, entries: Long, bytes: Long) {
    def +(other: Cost): Cost = Cost(documents + other.documents, entries + other.entries, bytes + other.bytes)
  }
  private object Cost {
    val empty: Cost = Cost(0, 0, 0)
    def cursor(key: String): Cost = Cost(1, cursorRows.entries, ContentRows.size(cursorDoc(key)))
  }

  private final class Evidence(unit: ReadUnit) {
    private val jobs = mutable.Map.empty[UUID, Option[StoredJob]]
    private val sources = mutable.Map.empty[UUID, Option[StoredSource]]
    // JobDocs.get/all exclude a marker in this same snapshot, even during physical purge.
    def ended(work: StoredWork): Boolean = jobs.getOrElseUpdate(work.at.job, JobDocs.get(unit, work.at.job)).exists { job =>
      job.source == work.source && job.profile == work.profile && job.revision == work.revision &&
        sources.getOrElseUpdate(job.source, Sources.get(unit, job.source)).exists { source =>
          !source.tombstone && source.owner == job.owner &&
            (job.run != work.at.run || job.state == JobState.Complete || (job.state == JobState.Failed && job.revision < source.head))
        }
    }
    def endedAll(edges: Vector[StoredWork]): Boolean = {
      val unknown = edges.iterator.map(_.at.job).filterNot(jobs.contains).toVector.distinct
      val live = JobDocs.all(unit, unknown).map(job => job.id -> job).toMap
      unknown.foreach(id => jobs(id) = live.get(id))
      edges.forall(ended)
    }
  }

  /** Return only ids and sizes, not the chunk texts. Probe at most one row beyond the checkpoint's chunk count. */
  private def chunkBytes(unit: ReadUnit, own: StoredCheckpoint): Long = {
    val docs = Values.collection.in(unit).aggregate(Seq(Aggregates.`match`(own.place.all), Aggregates.limit(own.chunks + 1),
      Aggregates.project(Doc(Size -> Doc("$bsonSize" -> Doc.text("$$ROOT"))))), None)
    val ids = docs.map(doc => Stored(Values.collection.name, doc).id).toSet
    if (ids.size != own.chunks || !(0 until own.chunks).forall(n => ids.contains(own.place.key(n)))) StoredKeys.broken(Values.collection, "_id")
    docs.iterator.map(_.getInt32(Size).getValue.toLong).sum
  }

  private def remove(unit: WriteUnit, collection: Collection, keys: Vector[String]): Unit =
    if (keys.nonEmpty && collection.in(unit).deleteAll(Filters.in("_id", keys*)) != keys.size) StoredKeys.broken(collection, "_id")
}
