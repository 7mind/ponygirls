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
  test("AD: a manifest's model and revision reach a line as JSON strings of printable ASCII: nothing of theirs ends a line, hides or reorders text") {
    val escape=27.toChar.toString
    val lineSeparator=0x2028.toChar.toString
    val paragraphSeparator=0x2029.toChar.toString
    val rightToLeftOverride=0x202e.toChar.toString
    val hostile=EmbeddingManifest(first.space.copy(model="m\nembedding manifest kept id=forged"+lineSeparator+"second"+paragraphSeparator+"third",
      revision="r"+escape+"[2J\" x=\"y"+rightToLeftOverride+"\u00e4"),None)
    hostile.validate()
    List(ManifestEvent.Adopted(None,hostile).line,ManifestEvent.Changed(first.id,hostile).line).foreach { line =>
      assert(line.forall(c => c>=' ' && c<='~'),line)
      assertEquals(line.split("\\R",-1).length,1,line)
      assert(line.contains("model=\"m\\nembedding manifest kept id=forged\\u2028second\\u2029third\""),line)
      assert(line.contains("revision=\"r\\u001b[2J\\\" x=\\\"y\\u202e\\u00e4\" dimensions=3"),line)
    }
    assertEquals(io.circe.parser.parse(ManifestEvent.quoted(hostile.space.model)).toOption.flatMap(_.asString),Some(hostile.space.model))
  }
  test("AD: a reported configuration is checked without anything acquired: the transport's bounds, and a manifest URL of the operation's origin") {
    import scala.concurrent.duration.*
    val transport=EmbeddingTransport("http://127.0.0.1:8000/v1/embeddings","/run/credentials/embedding",30.seconds,1048576,16,16384,1048576)
    HttpEmbeddingService.check(transport,"http://127.0.0.1:8000/v1/embeddings/manifest")
    List("http://127.0.0.1:8001/v1/embeddings/manifest","https://127.0.0.1:8000/v1/embeddings/manifest","http://localhost:8000/v1/embeddings/manifest","/v1/embeddings/manifest","not a url").foreach { url =>
      assertEquals(intercept[RetrievalError](HttpEmbeddingService.check(transport,url)).code,"config",url)
    }
    assertEquals(intercept[RetrievalError](HttpEmbeddingService.check(transport.copy(maxBatch=0),"http://127.0.0.1:8000/v1/embeddings/manifest")).code,"config")
  }
  private val at=Instant.parse("2026-12-05T01:00:00Z")
  private def ledger(): MemoryManifestLedger = new MemoryManifestLedger("adoption",new MemoryManifestLedger.Rows)
  test("AD: a decision is recorded on the adoption it was made on: an adopted manifest is written, a kept and an unverified one write nothing") {
    val rows=ledger()
    rows.unit(Adoption.record(_,None,Adoption.decide(None,Right(first)),ManifestSource.Reported,at))
    val one=rows.unit(_.current)
    assertEquals(one,Some(AdoptedManifest(first,ManifestSource.Reported,at)))
    rows.unit(Adoption.record(_,one,Adoption.decide(one,Right(first)),ManifestSource.Reported,at.plusSeconds(60)))
    rows.unit(Adoption.record(_,one,Adoption.decide(one,Left("model-timeout")),ManifestSource.Reported,at.plusSeconds(120)))
    assertEquals(rows.unit(_.history(10)),one.toList)
    rows.unit(Adoption.record(_,one,Adoption.decide(one,Right(second)),ManifestSource.Reported,at.plusSeconds(180)))
    assertEquals(rows.unit(_.history(10)),List(AdoptedManifest(second,ManifestSource.Reported,at.plusSeconds(180)))++one.toList)
  }
  test("AD: a decision made on an adoption that is no longer the current one is not recorded: conflict, and nothing is written") {
    val rows=ledger()
    val none=rows.unit(_.current)
    // Another start adopts while this one asks its embedding service.
    rows.unit(_.adopt(second,ManifestSource.Reported,at))
    val other=rows.unit(_.history(10))
    List[Adoption](Adoption.decide(none,Right(first)),Adoption.decide(none,Right(second))).foreach { decision =>
      assertEquals(intercept[RetrievalError](rows.unit(Adoption.record(_,none,decision,ManifestSource.Reported,at.plusSeconds(60)))).code,"conflict")
      assertEquals(rows.unit(_.history(10)),other)
    }
    // The same for a start that would keep, or go on unverified with, an adoption that another start has replaced.
    val held=other.headOption
    rows.unit(_.adopt(first,ManifestSource.Reported,at.plusSeconds(120)))
    val replaced=rows.unit(_.history(10))
    List[Adoption](Adoption.decide(held,Right(second)),Adoption.decide(held,Left("model-transport"))).foreach { decision =>
      assertEquals(intercept[RetrievalError](rows.unit(Adoption.record(_,held,decision,ManifestSource.Reported,at.plusSeconds(180)))).code,"conflict")
      assertEquals(rows.unit(_.history(10)),replaced)
    }
  }
}
