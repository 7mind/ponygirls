package ponygirls.retrieval.postgres

import ponygirls.retrieval.*
import ponygirls.retrieval.contract.*
import java.time.Instant
import scala.concurrent.duration.*

class MemoryRetrievalContractTest extends RetrievalContractTest with OnMemory {
  // The in-memory index ignores a query's id prefixes.
  protected def readsUnderIdPrefixes: Boolean = false
}
class PostgresRetrievalContractTest extends RetrievalContractTest with OnPostgres {
  override val munitTimeout: Duration = PostgresRetrievalContractTest.CaseBound
  // PostgreSQL ignores a query's id prefixes: the statement of a query is the same with them.
  protected def readsUnderIdPrefixes: Boolean = false
  // PostgreSQL only: rewrites the rows of the profile registry to the retired v1 form.
  test("BG: a publication under a retired v1 registry row is never served and is declared pending until the source is projected again and re-embedded") {
    import ControlledFixtures.*
    import Jdbc.*
    import io.circe.Json
    val fixture=new PgFixture(Some(profile)); val ns=key(fixture.index.namespace)
    fixture.store.put(source("preserved","alpha",Set("reader"))); fixture.store.publishAll()
    val legacyDescriptor=Json.arr((Vector(Json.fromString("embedding-space-v1"),Json.fromString("b"*64))++profile.space.json.asArray.get.tail)*)
    val legacySpace=RetrievalChecks.hash(legacyDescriptor.noSpaces)
    val legacyProfile=RetrievalChecks.hash(Json.arr(Json.fromString("retrieval-profile-v1"),Json.fromString(legacySpace),Json.fromString(profile.policy)).noSpaces)
    fixture.tx { c=>
      exec(c,"INSERT INTO pony_retrieval_profiles VALUES(?,?,?,?,?)",ns,legacyProfile,legacySpace,legacyDescriptor.noSpaces,bytes(profile.policy))
      exec(c,"UPDATE pony_retrieval_sources SET target_profile=? WHERE namespace=?",legacyProfile,ns)
      exec(c,"UPDATE pony_retrieval_jobs SET profile=? WHERE namespace=?",legacyProfile,ns)
      exec(c,"UPDATE pony_retrieval_generations SET profile=?,space=? WHERE namespace=?",legacyProfile,legacySpace,ns)
      exec(c,"UPDATE pony_retrieval_chunks SET profile=? WHERE namespace=?",legacyProfile,ns)
    }
    fixture.tx(fixture.index.initialize)
    val retired=fixture.store.search(query(RetrievalMode.Semantic)); assertEquals((retired.hits,retired.pending),(Nil,1L))
    assertEquals(fixture.store.search(query(RetrievalMode.Lexical)).hits.map(_.id),List("preserved"))
    assertEquals(fixture.tx(c=>fixture.index.claim(c,30,Instant.now())),None)
    // Haystack and Manure project every source again at start-up: the source moves to the configured profile.
    fixture.store.put(source("preserved","alpha",Set("reader"))); fixture.store.publishAll()
    assertEquals(fixture.store.search(query(RetrievalMode.Semantic)).hits.map(hit=>(hit.id,hit.profile)),List(("preserved",Some(profile.id))))
    assertEquals(fixture.tx(c=>one(c,"SELECT descriptor FROM pony_retrieval_profiles WHERE namespace=? AND id=?",ns,legacyProfile)(_.getString(1))),Some(legacyDescriptor.noSpaces))
  }
}
object PostgresRetrievalContractTest {
  /** The bound of a case of [[PostgresRetrievalContractTest]], where munit's default is 30 s: of that class and of no
    * other. `MemoryRetrievalContractTest` and every other suite of this module keep the default. It is twice the worst
    * time observed, 57 s, rounded up, and was decided by the owner (decision Q319), not chosen to pass a run. It is a
    * ceiling, not a budget: alone, the slowest case took 17 to 21 s.
    *
    * That case is "Blackbox: caller-owned page limits above 100 preserve selection, offsets and count scope", which
    * sends 8,737 statements in 818 transactions on PostgreSQL:
    *
    * | Run | Seconds | 1-minute load |
    * |---|---|---|
    * | the whole suite, two earlier runs of 2026-12-01 | 13.9, 14.6 | 60 at the start of the `shared-jvm` lane for one, not recorded for the other |
    * | the case alone, durable cluster, three runs of 2026-12-02 | 17.5, 18.9, 21.3 | 71 to 99 |
    * | the case alone, non-durable cluster, three runs of 2026-12-02 | 16.7, 18.9, 19.8 | 71 to 94 |
    * | inside the `shared-jvm` lane, 2026-12-01 | 57 (cut at 30) | 61 rising to 91 |
    * | inside the `shared-jvm` Nix check, 2026-12-02 | 30.9 (cut at 30) | 62 at the start of `scripts/verify manure`, 44 at its end |
    * | inside the lane, 2026-12-02 | 34.4 (cut at 30) | 56 rising above 100 |
    *
    * "Cut at 30": the run failed by the default bound. The time is still the case's own, because munit does not
    * interrupt a case: it fails one that is running at the bound ("test timed out after 120 seconds" from here on) and
    * reports it when the case's body returns. */
  val CaseBound: FiniteDuration = 120.seconds
}
