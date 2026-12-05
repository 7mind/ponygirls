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
    assert(ManifestEvent.Adopted(Some(first.id),second).line.contains(s"id=${second.id} model=\"controlled\" revision=\"immutable-v2\" dimensions=3 replaced=${first.id}"))
    assert(ManifestEvent.Changed(first.id,second).line.contains("restart to adopt"))
    assert(!ManifestEvent.Adopted(None,second).line.contains("query:"))
  }
  test("AD: a transport's bounds are the endpoint's for the same members, checked without a space") {
    import scala.concurrent.duration.*
    val transport=EmbeddingTransport("http://127.0.0.1:1/v1/embeddings","/run/credentials/embedding",30.seconds,1048576,16,16384,1048576)
    transport.validate()
    transport.endpoint(first.space).validate()
    List(transport.copy(operationUrl="not a url"),transport.copy(operationUrl="http://user@127.0.0.1:1/v1/embeddings"),transport.copy(credentialFile=""),
      transport.copy(deadline=Duration.Zero),transport.copy(deadline=2.days),transport.copy(maxResponseBytes=0),transport.copy(maxBatch=0),
      transport.copy(maxBatch=1025),transport.copy(maxInputBytes=0),transport.copy(maxRequestBytes=0)).foreach { invalid =>
      assertEquals(intercept[RetrievalError](invalid.validate()).code,"config")
    }
    assert(!transport.toString.contains("127.0.0.1") && !transport.toString.contains("credentials"))
  }
  test("AD: a manifest's model and revision reach a line as JSON strings: no line end and no control character of theirs does") {
    val escape=27.toChar.toString
    val hostile=EmbeddingManifest(first.space.copy(model="m\nembedding manifest kept id=forged",revision="r"+escape+"[2J\" x=\"y"),None)
    hostile.validate()
    List(ManifestEvent.Adopted(None,hostile).line,ManifestEvent.Changed(first.id,hostile).line).foreach { line =>
      assert(!line.exists(c => c<' '),line)
      assert(line.contains("model="+io.circe.Json.fromString(hostile.space.model).noSpaces+" revision="+io.circe.Json.fromString(hostile.space.revision).noSpaces+" dimensions=3"),line)
      assert(line.contains("model=\"m\\nembedding manifest kept id=forged\""),line)
    }
  }
}
