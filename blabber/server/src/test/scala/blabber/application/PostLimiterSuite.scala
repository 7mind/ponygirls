package blabber.application

import blabber.application.PostLimiter.Admission
import java.time.{Duration, Instant}

final class PostLimiterSuite extends munit.FunSuite {
  private val start = Instant.parse("2026-11-26T18:40:00Z")
  private def admitted(limiter: PostLimiter, participant: Long, body: String, at: Instant): PostLimiter.Charge = limiter.admit(participant, body, at) match {
    case Admission.Admitted(charge) => charge
    case other => fail("expected an admitted post, got " + other)
  }

  test("the map holds a participant only while one of its windows is open, however many participants posted before") {
    val limiter = new PostLimiter(20, Duration.ofSeconds(60))
    (1L to 500L).foreach(participant => admitted(limiter, participant, "hello", start))
    assertEquals(limiter.participants, 500)
    // The first post after the retention period drops everyone whose windows have passed.
    admitted(limiter, 501L, "hello", start.plusSeconds(60))
    assertEquals(limiter.participants, 1)
  }

  test("entries live as long as the longer of the two windows") {
    val limiter = new PostLimiter(20, Duration.ofSeconds(600))
    admitted(limiter, 1L, "hello", start)
    limiter.prune(start.plusSeconds(599))
    assertEquals(limiter.participants, 1)
    assertEquals(limiter.admit(1L, "hello", start.plusSeconds(599)), Admission.Duplicate)
    limiter.prune(start.plusSeconds(600))
    assertEquals(limiter.participants, 0)
    val short = new PostLimiter(1, Duration.ofSeconds(1))
    admitted(short, 1L, "hello", start)
    short.prune(start.plusSeconds(59))
    assertEquals(short.admit(1L, "other", start.plusSeconds(59)), Admission.RateLimited(Duration.ofSeconds(1)))
    short.prune(start.plusSeconds(60))
    assertEquals(short.participants, 0)
  }

  test("a refused post is not counted, a refunded post is forgotten, and a forgotten participant starts anew") {
    val limiter = new PostLimiter(2, Duration.ofSeconds(60))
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
    val limiter = new PostLimiter(2, Duration.ofSeconds(60))
    val charge = admitted(limiter, 1L, "a body that must not be retained", start)
    val fields = charge.counted.getClass.getDeclaredFields.map(_.getType).toSet
    assertEquals(fields, Set[Class[?]](classOf[Instant], classOf[Array[Byte]]))
    assertEquals(charge.counted.digest.length, 32)
  }
}
