package haystack.query

import java.time.Instant
import scala.util.control.NonFatal
import ponygirls.retrieval.{EpochSeconds, Principals, RetrievalHit, RetrievalMode, RetrievalQuery, RetrievalReads}
import haystack.domain.{Fault, ItemKey, QualifiedId}
import haystack.retrieval.HaystackRetrieval

/** The record of a hit and the revision the hit was built from. */
final case class PublishedRevision(key: ItemKey, revision: Long)
/** What a store says of a published revision. `Absent`: it holds no current item of that key whose current revision
  * is at least that revision (revisions are contiguous, so it holds no such revision). Otherwise whether the item's
  * current revision satisfies the search text's context. */
enum ContextVerdict { case Passes, Fails, Absent }
/** A record of a nearest set: its place from 1, the revision its publication was built from, and the hit. */
final case class NearestMember(key: ItemKey, rank: Int, revision: Long, hit: RetrievalHit)
/** The records nearest in meaning to one search text that satisfy its context, nearest first. `pending`: the records
  * in the index's scope whose current revision is not published yet. */
final case class NearestSet(members: Vector[NearestMember], pending: Long)

object Nearest {
  /** The one audience of Haystack's projections. */
  val Audience = "authenticated"
  /** The last revision an item can have. */
  val MaxRevision: Long = Int.MaxValue.toLong
  private def identity(): Nothing = throw Fault("unavailable", "invalid published projection identity")

  /** The nearest set of `text`: the index's semantic ranking for `vector` under the filters of the text's context,
    * read from one view until the set is full, a read is short or the ranking ends, keeping the records `verdicts`
    * passes. The first read asks for a page, each later one for `bounds.nearestLater` hits. The hits of a read are
    * taken page by page, and a page only while the set is not full: `verdicts` is asked once for each page taken,
    * about its records the index did not give before, and answers one verdict for each published revision, in
    * their order. A record the index repeats is taken once. A hit of a page taken whose id is no qualified key,
    * whose version names no revision from 1 to `MaxRevision`, or whose revision the store does not hold
    * (`ContextVerdict.Absent`) fails the answer; a hit of a page that is not taken is not looked at. So the set, its
    * `pending`, the calls of `verdicts` and the failures are those of a reading that asks for one page at a time,
    * whatever `bounds.nearestLater` is, while the ranking is the same for every read. */
  def read(index: RetrievalReads, text: SearchText, vector: List[Double], includeArchived: Boolean, now: Instant,
    bounds: FindBounds, verdicts: Vector[PublishedRevision] => Vector[ContextVerdict]): NearestSet = {
    val filters = FindPlan.filters(text)
    val at = EpochSeconds.fromInstant(now)
    val kept = Vector.newBuilder[(ItemKey, Long, RetrievalHit)]
    val seen = scala.collection.mutable.Set.empty[ItemKey]
    var held = 0
    var offset = 0
    var pending = Option.empty[Long]
    var more = true
    while (more) {
      val asked = if (offset == 0) bounds.nearestPage else bounds.nearestLater
      val read = index.search(RetrievalQuery(Principals.one(Audience), text.embeddingText, RetrievalMode.Semantic, filters, includeArchived, offset, asked, at), Some(vector))
      if (pending.isEmpty) pending = Some(read.pending)
      val pages = read.hits.toVector.grouped(bounds.nearestPage)
      var taken = 0
      // A read's first page is taken, since the read was asked for; a later page of it where a reading of one page at
      // a time would ask for that page: while the set is not full and the index's count says that hits follow.
      while (pages.hasNext && (taken == 0 || (held < bounds.nearestPerText && offset + taken < read.total))) {
        val page = pages.next()
        taken += page.size
        val fresh = page.flatMap { hit =>
          val key = try QualifiedId.decodeKey(hit.id) catch { case NonFatal(_) => identity() }
          val revision = HaystackRetrieval.originatingRevision(hit.version).filter(_ <= MaxRevision).getOrElse(identity())
          Option.when(seen.add(key))((key, revision, hit))
        }
        val answered = verdicts(fresh.map((key, revision, _) => PublishedRevision(key, revision)))
        if (answered.length != fresh.length) throw new IllegalArgumentException("one verdict for each published revision")
        fresh.zip(answered).foreach {
          case (member, ContextVerdict.Passes) => kept += member; held += 1
          case (_, ContextVerdict.Fails) => ()
          case (_, ContextVerdict.Absent) => identity()
        }
      }
      offset += read.hits.size
      more = held < bounds.nearestPerText && read.hits.size >= asked && offset < read.total
    }
    val members = kept.result().take(bounds.nearestPerText).zipWithIndex.map { case ((key, revision, hit), index) => NearestMember(key, index + 1, revision, hit) }
    NearestSet(members, pending.getOrElse(0L))
  }
}
