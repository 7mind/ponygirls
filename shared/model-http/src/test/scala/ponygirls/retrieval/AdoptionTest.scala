package ponygirls.retrieval

import java.time.Instant

class AdoptionTest extends munit.FunSuite {
  private val first=EmbeddingManifest(EmbeddingSpace("controlled","immutable-v1",3,false,"query:","doc:","cosine"),None)
  private val second=EmbeddingManifest(first.space.copy(revision="immutable-v2"),None)
  private val saved=AdoptedManifest(first,ManifestSource.Reported,Instant.parse("2026-12-05T00:00:00Z"))
  test("AD: the saved manifest that the service reports is kept") {
    assertEquals(Adoption.decide(Some(saved),Right(first)),Adoption.Kept(first))
    assert(Adoption.decide(Some(saved),Right(first)).verified)
  }
  test("AD: a reported manifest of the saved one's id is kept as reported, whatever its details") {
    val described=first.copy(details=Some(ManifestDetails("Controlled","a"*64,"runtime","float32","mean",512,3,List(3))))
    assertEquals(described.id,first.id)
    assertEquals(Adoption.decide(Some(saved),Right(described)),Adoption.Kept(described))
  }
  test("AD: a reported manifest of another id is adopted in place of the saved one, and the first one in place of none") {
    assertEquals(Adoption.decide(Some(saved),Right(second)),Adoption.Adopted(second,Some(first)))
    assertEquals(Adoption.decide(None,Right(first)),Adoption.Adopted(first,None))
    assert(Adoption.decide(None,Right(first)).verified)
  }
  test("AD: a service that cannot be asked leaves the saved manifest bound, unverified") {
    val decided=Adoption.decide(Some(saved),Left("model-timeout"))
    assertEquals(decided,Adoption.Unverified(first,"model-timeout"))
    assertEquals(decided.manifest,first)
    assert(!decided.verified)
  }
  test("AD: nothing saved and no answer is no adoption: the start fails model-identity-unknown") {
    assertEquals(intercept[RetrievalError](Adoption.decide(None,Left("model-transport"))).code,"model-identity-unknown")
  }
  test("AD: a line of the log names ids, the model, its revision and dimensions, and nothing else of a manifest") {
    assertEquals(ManifestEvent.Kept(first.id).line,s"embedding manifest kept id=${first.id}")
    assert(ManifestEvent.Adopted(Some(first.id),second).line.contains(s"id=${second.id} model=controlled revision=immutable-v2 dimensions=3 replaced=${first.id}"))
    assert(ManifestEvent.Changed(first.id,second).line.contains("restart to adopt"))
    assert(!ManifestEvent.Adopted(None,second).line.contains("query:"))
  }
}
