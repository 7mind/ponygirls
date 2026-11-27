package blabber.application

import java.security.MessageDigest
import java.nio.charset.StandardCharsets
import java.time.{Duration, Instant}
import scala.collection.mutable

/** In-memory post limits per participant: a number of posts per sliding minute, and no identical body within the
  * duplicate window. It keeps a digest of each counted body, never the body. The map holds at most `capacity`
  * participants. A participant's entry is dropped when its windows have passed and when it leaves; a participant that
  * does not fit is refused, never admitted uncounted, and no live entry is evicted to make room. Plain synchronized
  * state: `admit` and `forget` are called inside the store transaction, under the room's lock, of the post or detach
  * they belong to. */
final class PostLimiter(postsPerMinute: Int, duplicateWindow: Duration, capacity: Int) {
  import PostLimiter.*
  require(postsPerMinute > 0 && !duplicateWindow.isNegative && !duplicateWindow.isZero && capacity > 0, "invalid post limits")

  /** How long a counted post matters to either limit. */
  private val retention = if (duplicateWindow.compareTo(RateWindow) > 0) duplicateWindow else RateWindow
  private val posts = mutable.HashMap.empty[Long, Vector[Counted]]

  private def live(counted: Vector[Counted], now: Instant): Vector[Counted] = counted.filter(_.at.isAfter(now.minus(retention)))

  /** Counts one post, or refuses it. A refused post is not counted. */
  def admit(participant: Long, body: String, now: Instant): Admission = synchronized {
    val kept = live(posts.getOrElse(participant, Vector.empty), now)
    if (kept.isEmpty) posts.remove(participant)
    if (kept.isEmpty && posts.size >= capacity) prune(now)
    if (kept.isEmpty && posts.size >= capacity)
      // Full of participants with open windows: the first of them to expire makes room.
      Admission.Saturated(Duration.between(now, posts.valuesIterator.map(_.map(_.at).max).min.plus(retention)))
    else {
      val counted = new Counted(now, MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8)))
      val recent = kept.filter(_.at.isAfter(now.minus(RateWindow)))
      if (recent.size >= postsPerMinute) Admission.RateLimited(Duration.between(now, recent.map(_.at).min.plus(RateWindow)))
      else if (kept.exists(c => c.at.isAfter(now.minus(duplicateWindow)) && MessageDigest.isEqual(c.digest, counted.digest))) Admission.Duplicate
      else {
        posts.update(participant, kept :+ counted)
        Admission.Admitted(new Charge(participant, counted))
      }
    }
  }
  /** Returns the slot of a post that was admitted and then not stored. */
  def refund(charge: Charge): Unit = synchronized {
    posts.get(charge.participant).foreach { counted =>
      val next = counted.filterNot(_ eq charge.counted)
      if (next.isEmpty) posts.remove(charge.participant) else posts.update(charge.participant, next)
    }
  }
  /** A participant that left cannot post: its entry is dropped. */
  def forget(participant: Long): Unit = synchronized { posts.remove(participant); () }
  /** Drops every entry whose windows have passed. */
  def prune(now: Instant): Unit = synchronized {
    posts.filterInPlace((_, counted) => live(counted, now).nonEmpty)
    ()
  }
  def participants: Int = synchronized(posts.size)
}
object PostLimiter {
  /** The window of `postsPerMinute`. */
  val RateWindow: Duration = Duration.ofMinutes(1)
  /** The production bound of the map: participants with a post inside their windows, over all rooms. */
  val Capacity = 16384

  private[application] final class Counted(val at: Instant, val digest: Array[Byte])
  final class Charge private[application] (private[application] val participant: Long, private[application] val counted: Counted)

  enum Admission {
    case Admitted(charge: Charge)
    /** `retryAfter`: until the oldest counted post leaves the rate window. */
    case RateLimited(retryAfter: Duration)
    case Duplicate
    /** The map is full of other participants' open windows. `retryAfter`: until the first of them has passed. */
    case Saturated(retryAfter: Duration)
  }
}
