package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import ponygirls.clickhouse.{Wire as EngineWire, WireAnswer, WireRequest}
import ponygirls.retrieval.UnavailableReason
import scala.concurrent.duration.*

/** The expiry side of the contract's "a short rank deadline answers an unblocked page" on ClickHouse. The rank's
  * deadline runs on the JVM's monotonic time from the start of the rank (`ReadDeadline.Within`, `RankRead`), not on
  * the index's injected clock, and it spans every statement of the rank. A frame of the rank held, after the server
  * answered it, for the whole deadline therefore ends the rank past its deadline whatever the host's load. */
final class ClickHouseManifestSearchDeadlineTest extends munit.FunSuite {
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  import ClickHouseManifestSearchFixture as Fixture

  private val query = SearchQuery("needle", SearchMode.Lexical, SearchFilter(None, None, None, None, Nil), 10, 0)
  // The leg's short deadline, under which an unheld search answers a page.
  private val deadline: FiniteDuration = Fixture.shortIndexDeadline

  /** The rank's frame: the statement that answers the rank's references (`RankSql.byBytes`). */
  private def frame(request: WireRequest): Boolean = ClickHouseFixture.text(request).contains("kept.2 AS payload")

  test("a ClickHouse rank held past its short deadline answers unavailable with the deadline's reason, not a page and not before the deadline") {
    Fixture.store(Fixtures.config()) { store =>
      val id = Fixture.publish(store, "a", Fixtures.snapshot(), List(ManifestSearchAdapter.Piece("needle", Nil, ProblemPublicationFixtures.vector))).sessionId
      val armed = new AtomicBoolean(false)
      val held = new AtomicInteger(0)
      val index = Fixture.indexOver(store, deadline, inner => new EngineWire {
        def send(request: WireRequest): WireAnswer = {
          val answer = inner.send(request)
          if (frame(request) && armed.compareAndSet(true, false)) {
            held.incrementAndGet()
            val since = System.nanoTime()
            while (System.nanoTime() - since < deadline.toNanos) Thread.sleep(5)
          }
          answer
        }
      })
      assertEquals(index.search("a", query, None).hits.map(_.session.id), List(id))
      armed.set(true)
      val began = System.nanoTime()
      val error = intercept[DomainError](index.search("a", query, None))
      val elapsed = System.nanoTime() - began
      println(f"ClickHouse held rank: ${elapsed / 1e9}%.3fs under a deadline of $deadline; $error")
      assertEquals(held.get, 1)
      assertEquals(error, DomainError("unavailable", UnavailableReason.DeadlineExceeded.text))
      assert(elapsed >= deadline.toNanos, s"the rank answered after ${elapsed} ns, before its deadline of $deadline")
    }
  }
}
