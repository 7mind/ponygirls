package blabber.application

import blabber.application.PostLimiter.Admission
import java.time.{Duration, Instant}

/** A fixed clock: every instant is given. */
final class PostLimiterSuite extends munit.FunSuite {
  private val start = Instant.parse("2026-11-26T18:40:00Z")
  private val minute = Duration.ofSeconds(60)
  private def admitted(limiter: PostLimiter, participant: Long, body: String, at: Instant): PostLimiter.Charge = limiter.admit(participant, body, at) match {
    case Admission.Admitted(charge) => charge
    case other => fail("expected an admitted post, got " + other)
  }

  test("the map never holds more participants than its capacity: one that does not fit is refused until a window has passed, and no open window is dropped for it") {
    val limiter = new PostLimiter(2, minute, capacity = 3)
    admitted(limiter, 1L, "a", start)
    admitted(limiter, 2L, "a", start.plusSeconds(10))
    admitted(limiter, 3L, "a", start.plusSeconds(20))
    (4L to 200L).foreach(participant => assertEquals(limiter.admit(participant, "a", start.plusSeconds(30)), Admission.Saturated(Duration.ofSeconds(30))))
    assertEquals(limiter.participants, 3)
    // Those inside are limited as before: nothing of theirs was dropped.
    assertEquals(limiter.admit(1L, "a", start.plusSeconds(30)), Admission.Duplicate)
    admitted(limiter, 1L, "b", start.plusSeconds(30))
    assertEquals(limiter.admit(1L, "c", start.plusSeconds(31)), Admission.RateLimited(Duration.ofSeconds(29)))
    // Participant 1 posted again, so the first window to pass is participant 2's, at 70 s.
    assertEquals(limiter.admit(4L, "a", start.plusSeconds(69)), Admission.Saturated(Duration.ofSeconds(1)))
    assertEquals(limiter.participants, 3)
    admitted(limiter, 4L, "a", start.plusSeconds(70))
    assertEquals(limiter.participants, 3)
    assertEquals(limiter.admit(5L, "a", start.plusSeconds(70)), Admission.Saturated(Duration.ofSeconds(10)))
    // After every window has passed the map is free again.
    admitted(limiter, 5L, "a", start.plusSeconds(200))
    assertEquals(limiter.participants, 1)
  }

  test("a participant that left makes room at once") {
    val limiter = new PostLimiter(2, minute, capacity = 1)
    admitted(limiter, 1L, "a", start)
    assertEquals(limiter.admit(2L, "a", start), Admission.Saturated(minute))
    limiter.forget(1L)
    admitted(limiter, 2L, "a", start)
    assertEquals(limiter.participants, 1)
  }

  test("entries live as long as the longer of the two windows") {
    val limiter = new PostLimiter(20, Duration.ofSeconds(600), PostLimiter.Capacity)
    admitted(limiter, 1L, "hello", start)
    limiter.prune(start.plusSeconds(599))
    assertEquals(limiter.participants, 1)
    assertEquals(limiter.admit(1L, "hello", start.plusSeconds(599)), Admission.Duplicate)
    limiter.prune(start.plusSeconds(600))
    assertEquals(limiter.participants, 0)
    val short = new PostLimiter(1, Duration.ofSeconds(1), PostLimiter.Capacity)
    admitted(short, 1L, "hello", start)
    short.prune(start.plusSeconds(59))
    assertEquals(short.admit(1L, "other", start.plusSeconds(59)), Admission.RateLimited(Duration.ofSeconds(1)))
    short.prune(start.plusSeconds(60))
    assertEquals(short.participants, 0)
  }

  test("a refused post is not counted, a refunded post is forgotten, and a forgotten participant starts anew") {
    val limiter = new PostLimiter(2, minute, PostLimiter.Capacity)
    admitted(limiter, 1L, "one", start)
    val second = admitted(limiter, 1L, "two", start.plusSeconds(10))
    assertEquals(limiter.admit(1L, "three", start.plusSeconds(20)), Admission.RateLimited(Duration.ofSeconds(40)))
    assertEquals(limiter.admit(1L, "three", start.plusSeconds(59)), Admission.RateLimited(Duration.ofSeconds(1)))
    limiter.refund(second)
    assertEquals(limiter.admit(1L, "one", start.plusSeconds(20)), Admission.Duplicate)
    admitted(limiter, 1L, "two", start.plusSeconds(20))
    limiter.forget(1L)
    assertEquals(limiter.participants, 0)
    admitted(limiter, 1L, "one", start.plusSeconds(21))
    admitted(limiter, 2L, "one", start.plusSeconds(21))
  }

  test("the limiter holds a digest of a body, never the body") {
    val limiter = new PostLimiter(2, minute, PostLimiter.Capacity)
    val charge = admitted(limiter, 1L, "a body that must not be retained", start)
    val fields = charge.counted.getClass.getDeclaredFields.map(_.getType).toSet
    assertEquals(fields, Set[Class[?]](classOf[Instant], classOf[Array[Byte]]))
    assertEquals(charge.counted.digest.length, 32)
  }

  test("the production capacity") {
    assertEquals(PostLimiter.Capacity, 16384)
  }
}
