package blabber.application

import blabber.application.PostLimiter.Admission
import java.time.{Duration, Instant}
import java.util.concurrent.atomic.AtomicLong

/** A fixed clock: every instant is given. */
final class PostLimiterSuite extends munit.FunSuite {
  private val start = Instant.parse("2026-11-26T18:40:00Z")
  private val minute = Duration.ofSeconds(60)
  private val requests = new AtomicLong
  /** A post of a request of its own. */
  private def post(limiter: PostLimiter, participant: Long, body: String, at: Instant): Admission =
    limiter.admit(participant, "request-" + requests.incrementAndGet(), body, at)
  private def admitted(admission: Admission): PostLimiter.Charge = admission match {
    case Admission.Admitted(charge) => charge
    case other => fail("expected an admitted post, got " + other)
  }
  private def admitted(limiter: PostLimiter, participant: Long, body: String, at: Instant): PostLimiter.Charge = admitted(post(limiter, participant, body, at))

  test("the map never holds more participants than its capacity: one that does not fit is refused until a window has passed, and no open window is dropped for it") {
    val limiter = new PostLimiter(PostLimiter.Settings(2, minute, capacity = 3))
    admitted(limiter, 1L, "a", start)
    admitted(limiter, 2L, "a", start.plusSeconds(10))
    admitted(limiter, 3L, "a", start.plusSeconds(20))
    (4L to 200L).foreach(participant => assertEquals(post(limiter, participant, "a", start.plusSeconds(30)), Admission.Saturated(Duration.ofSeconds(30))))
    assertEquals(limiter.participants, 3)
    // Those inside are limited as before: nothing of theirs was dropped.
    assertEquals(post(limiter, 1L, "a", start.plusSeconds(30)), Admission.Duplicate)
    admitted(limiter, 1L, "b", start.plusSeconds(30))
    assertEquals(post(limiter, 1L, "c", start.plusSeconds(31)), Admission.RateLimited(Duration.ofSeconds(29)))
    // Participant 1 posted again, so the first window to pass is participant 2's, at 70 s.
    assertEquals(post(limiter, 4L, "a", start.plusSeconds(69)), Admission.Saturated(Duration.ofSeconds(1)))
    assertEquals(limiter.participants, 3)
    admitted(limiter, 4L, "a", start.plusSeconds(70))
    assertEquals(limiter.participants, 3)
    assertEquals(post(limiter, 5L, "a", start.plusSeconds(70)), Admission.Saturated(Duration.ofSeconds(10)))
    // After every window has passed the map is free again.
    admitted(limiter, 5L, "a", start.plusSeconds(200))
    assertEquals(limiter.participants, 1)
  }

  test("what was counted for a participant when it left is dropped, and makes room at once; what it posts after returning stays") {
    val limiter = new PostLimiter(PostLimiter.Settings(2, minute, capacity = 1))
    admitted(limiter, 1L, "a", start)
    assertEquals(post(limiter, 2L, "a", start), Admission.Saturated(minute))
    val leaving = limiter.held(1L)
    // The session attaches again and posts before the detach's count is dropped.
    admitted(limiter, 1L, "b", start.plusSeconds(1))
    limiter.forget(leaving)
    assertEquals(limiter.participants, 1)
    assertEquals(post(limiter, 1L, "b", start.plusSeconds(2)), Admission.Duplicate)
    admitted(limiter, 1L, "a", start.plusSeconds(2))
    limiter.forget(limiter.held(1L))
    assertEquals(limiter.participants, 0)
    admitted(limiter, 2L, "a", start.plusSeconds(2))
    // What is held and never dropped (a detach that did not commit) changes nothing.
    limiter.held(2L)
    assertEquals(post(limiter, 2L, "a", start.plusSeconds(3)), Admission.Duplicate)
  }

  test("a request that is already counted is admitted on that count: neither a duplicate nor a second count") {
    val limiter = new PostLimiter(PostLimiter.Settings(2, minute, PostLimiter.Capacity))
    val first = admitted(limiter.admit(1L, "call-1", "same words", start))
    assertEquals(limiter.admit(1L, "call-2", "same words", start.plusSeconds(1)), Admission.Duplicate)
    val again = admitted(limiter.admit(1L, "call-1", "same words", start.plusSeconds(2)))
    assert(again.counted eq first.counted)
    admitted(limiter.admit(1L, "call-3", "other words", start.plusSeconds(3)))
    // Two counts fill the minute, also for the request that is counted: it is not asked again.
    assertEquals(limiter.admit(1L, "call-4", "third words", start.plusSeconds(4)), Admission.RateLimited(Duration.ofSeconds(56)))
    admitted(limiter.admit(1L, "call-1", "same words", start.plusSeconds(5)))
    // Refunded, the request is new again.
    limiter.refund(again)
    admitted(limiter.admit(1L, "call-4", "third words", start.plusSeconds(6)))
    assertEquals(limiter.admit(1L, "call-1", "same words", start.plusSeconds(7)), Admission.RateLimited(Duration.ofSeconds(56)))
  }

  test("entries live as long as the longer of the two windows") {
    val limiter = new PostLimiter(PostLimiter.Settings(20, Duration.ofSeconds(600), PostLimiter.Capacity))
    admitted(limiter, 1L, "hello", start)
    limiter.prune(start.plusSeconds(599))
    assertEquals(limiter.participants, 1)
    assertEquals(post(limiter, 1L, "hello", start.plusSeconds(599)), Admission.Duplicate)
    limiter.prune(start.plusSeconds(600))
    assertEquals(limiter.participants, 0)
    val short = new PostLimiter(PostLimiter.Settings(1, Duration.ofSeconds(1), PostLimiter.Capacity))
    admitted(short, 1L, "hello", start)
    short.prune(start.plusSeconds(59))
    assertEquals(post(short, 1L, "other", start.plusSeconds(59)), Admission.RateLimited(Duration.ofSeconds(1)))
    short.prune(start.plusSeconds(60))
    assertEquals(short.participants, 0)
  }

  test("a refused post is not counted and a refunded post is forgotten") {
    val limiter = new PostLimiter(PostLimiter.Settings(2, minute, PostLimiter.Capacity))
    admitted(limiter, 1L, "one", start)
    val second = admitted(limiter, 1L, "two", start.plusSeconds(10))
    assertEquals(post(limiter, 1L, "three", start.plusSeconds(20)), Admission.RateLimited(Duration.ofSeconds(40)))
    assertEquals(post(limiter, 1L, "three", start.plusSeconds(59)), Admission.RateLimited(Duration.ofSeconds(1)))
    limiter.refund(second)
    assertEquals(post(limiter, 1L, "one", start.plusSeconds(20)), Admission.Duplicate)
    admitted(limiter, 1L, "two", start.plusSeconds(20))
    admitted(limiter, 2L, "one", start.plusSeconds(21))
  }

  test("the limiter holds a digest of a body, never the body") {
    val limiter = new PostLimiter(PostLimiter.Settings(2, minute, PostLimiter.Capacity))
    val charge = admitted(limiter, 1L, "a body that must not be retained", start)
    assertEquals(charge.counted.getClass.getDeclaredFields.map(_.getType).toSet, Set[Class[?]](classOf[Instant], classOf[String], classOf[Array[Byte]]))
    assert(charge.counted.requestId.startsWith("request-"))
    assertEquals(charge.counted.digest.length, 32)
  }

  test("the production capacity") {
    assertEquals(PostLimiter.Capacity, 16384)
  }
}
