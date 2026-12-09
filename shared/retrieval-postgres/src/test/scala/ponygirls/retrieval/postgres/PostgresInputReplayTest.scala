package ponygirls.retrieval.postgres

import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.source

final class PostgresInputReplayTest extends munit.FunSuite {
  test("same-version replay refuses invalid UTF-16 even when UTF-8 replacement would match the original") {
    val index = new PgFixture(None).store
    val broken = "\ud800"
    val where = ChunkProvenance("?",Some("?"),None,None)
    val original = InputChunk("?","?",where)
    val held = source("source","",Set("reader")).copy(chunks=List(original))
    index.put(held)
    for (chunk <- List(
      InputChunk(original.id,broken,where),
      original.copy(id=broken),
      original.copy(provenance=where.copy(field=broken)),
      original.copy(provenance=where.copy(pointer=Some(broken))))) {
      assertEquals(intercept[RetrievalError](index.put(held.copy(chunks=List(chunk)))).code,"invalid")
    }
    index.put(held)
  }
}
