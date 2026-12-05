package haystack.query

import java.time.Instant
import scala.util.control.NonFatal
import ponygirls.retrieval.{EpochSeconds, Principals, RetrievalHit, RetrievalMode, RetrievalQuery, RetrievalReads}
import haystack.domain.{Fault, ItemKey, QualifiedId}
import haystack.retrieval.HaystackRetrieval

/** The reading of a nearest set as `Nearest.read` was before a read could carry more than a page (commit
  * `195b65c44`), kept as it was but for the names of its two bounds, as the oracle of `NearestTest`: every read asks
  * for `nearestPage` hits, and a page is judged whole. Tests only. */
object PagedNearest {
  private def identity(): Nothing = throw Fault("unavailable", "invalid published projection identity")

  def read(index: RetrievalReads, text: SearchText, vector: List[Double], includeArchived: Boolean, now: Instant,
    nearestPerText: Int, nearestPage: Int, verdicts: Vector[PublishedRevision] => Vector[ContextVerdict]): NearestSet = {
    val filters = FindPlan.filters(text)
    val at = EpochSeconds.fromInstant(now)
    val kept = Vector.newBuilder[(ItemKey, Long, RetrievalHit)]
    val seen = scala.collection.mutable.Set.empty[ItemKey]
    var held = 0
    var offset = 0
    var pending = Option.empty[Long]
    var more = true
    while (more) {
      val page = index.search(RetrievalQuery(Principals.one(Nearest.Audience), text.embeddingText, RetrievalMode.Semantic, filters, includeArchived, offset, nearestPage, at), Some(vector))
      if (pending.isEmpty) pending = Some(page.pending)
      val fresh = page.hits.toVector.flatMap { hit =>
        val key = try QualifiedId.decodeKey(hit.id) catch { case NonFatal(_) => identity() }
        val revision = HaystackRetrieval.originatingRevision(hit.version).filter(_ <= Nearest.MaxRevision).getOrElse(identity())
        Option.when(seen.add(key))((key, revision, hit))
      }
      val answered = verdicts(fresh.map((key, revision, _) => PublishedRevision(key, revision)))
      if (answered.length != fresh.length) throw new IllegalArgumentException("one verdict for each published revision")
      fresh.zip(answered).foreach {
        case (member, ContextVerdict.Passes) => kept += member; held += 1
        case (_, ContextVerdict.Fails) => ()
        case (_, ContextVerdict.Absent) => identity()
      }
      offset += page.hits.size
      more = held < nearestPerText && page.hits.size >= nearestPage && offset < page.total
    }
    val members = kept.result().take(nearestPerText).zipWithIndex.map { case ((key, revision, hit), index) => NearestMember(key, index + 1, revision, hit) }
    NearestSet(members, pending.getOrElse(0L))
  }
}
