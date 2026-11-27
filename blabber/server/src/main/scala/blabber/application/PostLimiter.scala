package blabber.application

import java.security.MessageDigest
import java.nio.charset.StandardCharsets
import java.time.{Duration, Instant}
import scala.collection.mutable

/** In-memory post limits per participant: a number of posts per sliding minute, and no identical body within the
  * duplicate window. It keeps a digest of each counted body, never the body. Entries are dropped when their windows
  * have passed (at the participant's next post, and for everyone at most one retention period later) and when the
  * participant leaves, so the map holds only participants that posted within the last two retention periods. Plain
  * synchronized state: `admit` is called inside the store transaction of the post it counts. */
final class PostLimiter(postsPerMinute: Int, duplicateWindow: Duration) {
  import PostLimiter.*
  require(postsPerMinute > 0 && !duplicateWindow.isNegative && !duplicateWindow.isZero, "invalid post limits")

  private val retention = if (duplicateWindow.compareTo(RateWindow) > 0) duplicateWindow else RateWindow
  private val posts = mutable.HashMap.empty[Long, Vector[Counted]]
  private var pruned = Option.empty[Instant]

  /** Counts one post, or refuses it. A refused post is not counted. */
  def admit(participant: Long, body: String, now: Instant): Admission = synchronized {
    if (pruned.forall(at => Duration.between(at, now).compareTo(retention) >= 0)) prune(now)
    val kept = posts.getOrElse(participant, Vector.empty).filter(_.at.isAfter(now.minus(retention)))
    val counted = new Counted(now, MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8)))
    val recent = kept.filter(_.at.isAfter(now.minus(RateWindow)))
    val admission =
      if (recent.size >= postsPerMinute) Admission.RateLimited(Duration.between(now, recent.map(_.at).min.plus(RateWindow)))
      else if (kept.exists(c => c.at.isAfter(now.minus(duplicateWindow)) && MessageDigest.isEqual(c.digest, counted.digest))) Admission.Duplicate
      else Admission.Admitted(new Charge(participant, counted))
    val next = admission match {
      case _: Admission.Admitted => kept :+ counted
      case _ => kept
    }
    if (next.isEmpty) posts.remove(participant) else posts.update(participant, next)
    admission
  }
  /** Returns the slot of a post that was admitted and then not stored. */
  def refund(charge: Charge): Unit = synchronized {
    posts.get(charge.participant).foreach { counted =>
      val next = counted.filterNot(_ eq charge.counted)
      if (next.isEmpty) posts.remove(charge.participant) else posts.update(charge.participant, next)
    }
  }
  /** A participant that left cannot post: its entries are dropped. */
  def forget(participant: Long): Unit = synchronized { posts.remove(participant); () }
  /** Drops every entry whose windows have passed. */
  def prune(now: Instant): Unit = synchronized {
    pruned = Some(now)
    posts.filterInPlace { (_, counted) => counted.exists(_.at.isAfter(now.minus(retention))) }
    ()
  }
  def participants: Int = synchronized(posts.size)
}
object PostLimiter {
  /** The window of `postsPerMinute`. */
  val RateWindow: Duration = Duration.ofMinutes(1)

  private[application] final class Counted(val at: Instant, val digest: Array[Byte])
  final class Charge private[application] (private[application] val participant: Long, private[application] val counted: Counted)

  enum Admission {
    case Admitted(charge: Charge)
    /** `retryAfter`: until the oldest counted post leaves the rate window. */
    case RateLimited(retryAfter: Duration)
    case Duplicate
  }
}
