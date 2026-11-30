package chronicle

import ProviderBackoffFixtures.*

/** The back-off after model-provider failures (`indexing.providerBackoff`; design note
  * docs/drafts/20261126-1845-indexing-provider-backoff-design.md, owner's decisions Q177/Q178), on both stores, through the
  * production annotator, embedder and ModelHttp against a provider stub on loopback. `orders`: the claim orders of the
  * leg's store, each case once per order. */
abstract class ProviderBackoffContract(adapter: StoreAdapter,orders: List[ClaimOrderSetting]) extends munit.FunSuite {
  // The reproduction (note §1, §3.7: job 7fc785e8 spent five attempts in 62 s on one window). Flag off it documents today's
  // behaviour: a job answered HTTP 429 is Queued again without a next attempt time, claimed again at once, and Failed when
  // its fifth attempt is answered 429, every attempt spending one reservation of the same window.
  for(order <- orders; continuations <- List(false,true)) {
    val mode=s"claimOrder ${order.key}, continuations ${if(continuations) "on" else "off"}"
    test(s"provider back-off off: a job answered HTTP 429 at annotation is offered again at once and fails after five attempts ($mode)") {
      scenario(adapter,order,continuations,backoff=false) { s =>
        s.stub.chat=_ => 429
        val id=s.ingest("a"); val worker=s.worker()
        (1 to Jobs.attemptLimit).foreach { attempt =>
          assert(s.claim(worker),s"attempt $attempt: the job is claimed at once")
          assertEquals(s.stub.chatCalls.get,attempt)
          val state=if(attempt<Jobs.attemptLimit) "Queued" else "Failed"
          assertEquals(s.row(id),JobRow(state,attempt,Some("model-http"),Some("Annotation"),None,0),s"attempt $attempt: no next attempt time")
        }
        assert(!s.claim(worker),"nothing is left to claim")
        assertEquals((s.stub.chatCalls.get,s.ledger(id)),(Jobs.attemptLimit,Jobs.attemptLimit),"one call and one reservation of the window per attempt")
      }
    }
    test(s"provider back-off on: a job answered HTTP 429 at annotation is held with its attempt refunded and not offered again before the hold ends ($mode)") {
      scenario(adapter,order,continuations,backoff=true) { s =>
        s.stub.chat=_ => 429
        val id=s.ingest("a"); val worker=s.worker()
        assert(s.claim(worker))
        val held=s.row(id)
        assertEquals(held.copy(leaseSeconds=None),JobRow("Queued",0,Some("model-http"),Some("Annotation"),None,1),"held, attempt refunded, first of the shared count")
        assert(held.leaseSeconds.exists(seconds => seconds>55 && seconds<=60),s"held for the first interval (60 s): $held")
        assert(!s.claim(worker),"the held job is not claimed before its hold ends")
        assertEquals((s.stub.chatCalls.get,s.ledger(id)),(1,1))
      }
    }
  }
}
final class ProviderBackoffDummyTest extends ProviderBackoffContract(MemoryAdapter,memoryOrders)
final class ProviderBackoffPostgresTest extends ProviderBackoffContract(PostgresAdapter,postgresOrders)
