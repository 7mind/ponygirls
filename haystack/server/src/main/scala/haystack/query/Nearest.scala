package haystack.query

import java.time.Instant
import scala.util.control.NonFatal
import ponygirls.retrieval.{EpochSeconds, Principals, RetrievalHit, RetrievalMode, RetrievalQuery, RetrievalReads}
import haystack.domain.{Fault, ItemKey, QualifiedId}
import haystack.retrieval.HaystackRetrieval

/** What a store says of the record of a hit: it holds a current item of that key whose current revision satisfies the
  * search text's context, one that does not, or no current item of that key. */
enum ContextVerdict { case Passes, Fails, Absent }
/** A record of a nearest set: its place from 1, the revision its publication was built from, and the hit. */
final case class NearestMember(key: ItemKey, rank: Int, revision: Long, hit: RetrievalHit)
/** The records nearest in meaning to one search text that satisfy its context, nearest first. `pending`: the records
  * in the index's scope whose current revision is not published yet. */
final case class NearestSet(members: Vector[NearestMember], pending: Long)

object Nearest {
  /** The one audience of Haystack's projections. */
  val Audience = "authenticated"
  private def identity(): Nothing = throw Fault("unavailable", "invalid published projection identity")

  /** The nearest set of `text`: the index's semantic ranking for `vector` under the filters of the text's context,
    * read page by page from one view until the set is full, a page is short or the ranking ends, keeping the records
    * `verdicts` passes. `verdicts` answers one verdict for each key, in the keys' order. A record the index repeats
    * is taken once. A hit whose id is no qualified key, whose version names no revision or whose key has no current
    * item fails the answer. */
  def read(index: RetrievalReads, text: SearchText, vector: List[Double], includeArchived: Boolean, now: Instant,
    bounds: FindBounds, verdicts: Vector[ItemKey] => Vector[ContextVerdict]): NearestSet = {
    val filters = FindPlan.filters(text)
    val at = EpochSeconds.fromInstant(now)
    val kept = Vector.newBuilder[(ItemKey, Long, RetrievalHit)]
    val seen = scala.collection.mutable.Set.empty[ItemKey]
    var held = 0
    var offset = 0
    var pending = Option.empty[Long]
    var more = true
    while (more) {
      val page = index.search(RetrievalQuery(Principals.one(Audience), text.embeddingText, RetrievalMode.Semantic, filters, includeArchived, offset, bounds.nearestPage, at), Some(vector))
      if (pending.isEmpty) pending = Some(page.pending)
      val fresh = page.hits.toVector.flatMap { hit =>
        val key = try QualifiedId.decodeKey(hit.id) catch { case NonFatal(_) => identity() }
        val revision = HaystackRetrieval.originatingRevision(hit.version).getOrElse(identity())
        Option.when(seen.add(key))((key, revision, hit))
      }
      val answered = verdicts(fresh.map(_._1))
      if (answered.length != fresh.length) throw new IllegalArgumentException("one verdict for each key")
      fresh.zip(answered).foreach {
        case (member, ContextVerdict.Passes) => kept += member; held += 1
        case (_, ContextVerdict.Fails) => ()
        case (_, ContextVerdict.Absent) => identity()
      }
      offset += page.hits.size
      more = held < bounds.nearestPerText && page.hits.size >= bounds.nearestPage && offset < page.total
    }
    val members = kept.result().take(bounds.nearestPerText).zipWithIndex.map { case ((key, revision, hit), index) => NearestMember(key, index + 1, revision, hit) }
    NearestSet(members, pending.getOrElse(0L))
  }
}
