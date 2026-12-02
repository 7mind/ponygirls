package ponygirls.retrieval.postgres

import ponygirls.retrieval.*
import ponygirls.retrieval.contract.*
import java.time.Instant

class MemoryRetrievalContractTest extends RetrievalContractTest with OnMemory {
  // The in-memory index ignores a query's id prefixes.
  protected def readsUnderIdPrefixes: Boolean = false
}
class PostgresRetrievalContractTest extends RetrievalContractTest with OnPostgres {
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
