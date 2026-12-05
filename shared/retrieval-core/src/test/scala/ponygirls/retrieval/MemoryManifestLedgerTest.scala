package ponygirls.retrieval

import java.time.Instant

/** What the in-memory ledger alone states; the port's contract runs on it in `model-http`. */
class MemoryManifestLedgerTest extends munit.FunSuite {
  private val manifest=EmbeddingManifest(EmbeddingSpace("controlled","immutable-v1",3,false,"query:","doc:","cosine"),None)
  private val at=Instant.parse("2026-12-05T00:00:00Z")
  test("ML: a unit of work that fails leaves the rows as they were; a unit inside another unit of the same rows is refused") {
    val rows=new MemoryManifestLedger.Rows; val one=new MemoryManifestLedger("one",rows); val two=new MemoryManifestLedger("two",rows)
    val kept=two.unit(_.adopt(manifest,ManifestSource.Declared,at))
    intercept[IllegalStateException](one.unit { ledger => ledger.adopt(manifest,ManifestSource.Declared,at); throw new IllegalStateException("controlled failure") })
    assertEquals(one.unit(_.current),None)
    List(one,two).foreach { inner =>
      val refused=intercept[IllegalStateException](one.unit { ledger => ledger.adopt(manifest,ManifestSource.Declared,at); inner.unit(_.current) })
      assertEquals(refused.getMessage,"memory manifest ledger invariant: a unit of work inside another")
    }
    assertEquals((one.unit(_.history(ManifestLedger.MaxHistory)),two.unit(_.history(ManifestLedger.MaxHistory))),(Nil,List(kept)))
  }
  test("ML: ledgers over other rows share nothing: a unit of one runs inside a unit of the other, and each keeps its own adoptions") {
    val one=new MemoryManifestLedger("shared-name",new MemoryManifestLedger.Rows); val other=new MemoryManifestLedger("shared-name",new MemoryManifestLedger.Rows)
    val (outer,inner)=one.unit { ledger => (ledger.adopt(manifest,ManifestSource.Declared,at),other.unit(_.current)) }
    assertEquals((inner,one.unit(_.current),other.unit(_.current)),(None,Some(outer),None))
  }
  test("ML: a namespace is an identifier of the retrieval library: an empty one, one beyond 128 characters and one with NUL are invalid") {
    List("","n"*129,"with\u0000nul").foreach { namespace =>
      assertEquals(intercept[RetrievalError](new MemoryManifestLedger(namespace,new MemoryManifestLedger.Rows)).code,"invalid")
    }
    new MemoryManifestLedger("n"*128,new MemoryManifestLedger.Rows)
  }
}
