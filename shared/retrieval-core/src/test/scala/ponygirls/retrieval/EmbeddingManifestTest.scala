package ponygirls.retrieval

import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8

class EmbeddingManifestTest extends munit.FunSuite {
  private val cases: Json = {
    val stream=getClass.getResourceAsStream("/embedding-manifest-cases.json")
    try io.circe.parser.parse(new String(stream.readAllBytes(),UTF_8)).toOption.get finally stream.close()
  }
  private def listed(member: String): List[(String,Json)] =
    cases.hcursor.get[List[Json]](member).toOption.get.map(entry => (entry.hcursor.get[String]("name").toOption.get,entry.hcursor.downField("document").focus.get))
  test("EM: every valid document of the shared cases gives its manifest, whose id is the id of its embedding space") {
    val ids=cases.hcursor.get[List[Json]]("valid").toOption.get.map(_.hcursor.get[String]("id").toOption.get)
    assert(ids.nonEmpty)
    listed("valid").zip(ids).foreach { case ((name,document),id) =>
      val manifest=EmbeddingManifest.parse(document)
      assertEquals(manifest.id,id,name)
      assertEquals(manifest.id,manifest.space.id,name)
      assertEquals(EmbeddingManifest.parse(manifest.json.noSpaces),manifest,name)
    }
  }
  test("EM: every refused document of the shared cases is model-identity, and the refusal holds none of its text") {
    val refused=listed("refused")
    assert(refused.nonEmpty)
    refused.foreach { (name,document) =>
      val error=intercept[RetrievalError](EmbeddingManifest.parse(document))
      assertEquals(error.code,"model-identity",name)
      assert(!document.noSpaces.split('"').filter(_.length>12).exists(error.detail.contains),name)
    }
  }
  test("EM: details take no part in a manifest's id; every member of the space does") {
    val manifest=EmbeddingManifest.parse(listed("valid").head._2)
    assert(manifest.details.nonEmpty)
    assertEquals(manifest.copy(details=None).id,manifest.id)
    assertEquals(manifest.copy(details=manifest.details.map(_.copy(runtime="another runtime",weights="b"*64))).id,manifest.id)
    assertNotEquals(manifest.copy(space=manifest.space.copy(revision=manifest.space.revision+"x")).id,manifest.id)
    assertNotEquals(manifest.copy(space=manifest.space.copy(queryPrefix="")).id,manifest.id)
  }
  test("EM: a document is written with its members in their order, details last and absent when there are none") {
    val manifest=EmbeddingManifest.parse(listed("valid").head._2)
    assertEquals(manifest.json.asObject.get.keys.toList,List("format","model","revision","dimensions","sendDimensions","queryPrefix","documentPrefix","normalization","details"))
    assertEquals(manifest.copy(details=None).json.asObject.get.keys.toList,List("format","model","revision","dimensions","sendDimensions","queryPrefix","documentPrefix","normalization"))
  }
  test("EM: a text beyond the document's bound and a text that is no JSON are refused before anything is read of them") {
    val manifest=EmbeddingManifest.parse(listed("valid").head._2)
    val padded=manifest.json.noSpaces+" "*EmbeddingManifest.MaxBytes
    assertEquals(intercept[RetrievalError](EmbeddingManifest.parse(padded)).code,"model-identity")
    assertEquals(intercept[RetrievalError](EmbeddingManifest.parse("{")).code,"model-identity")
    assertEquals(EmbeddingManifest.parse(manifest.json.spaces2),manifest)
  }
  test("EM: the bounds of a manifest that no document can state are refused by validate") {
    val manifest=EmbeddingManifest.parse(listed("valid").head._2)
    def refused(changed: EmbeddingManifest): Unit = assertEquals(intercept[RetrievalError](changed.validate()).code,"model-identity")
    refused(manifest.copy(space=manifest.space.copy(model="m"*(EmbeddingManifest.MaxNameLength+1))))
    refused(manifest.copy(space=manifest.space.copy(documentPrefix="p"*(EmbeddingManifest.MaxPrefixLength+1))))
    refused(manifest.copy(details=manifest.details.map(_.copy(maxInputTokens=0))))
    refused(manifest.copy(details=manifest.details.map(_.copy(name=""))))
    refused(manifest.copy(details=manifest.details.map(d => d.copy(nativeDimensions=EmbeddingManifest.MaxNativeDimensions+1,matryoshka=Nil))))
    refused(manifest.copy(details=manifest.details.map(_.copy(matryoshka=(1 to EmbeddingManifest.MaxWidths+1).toList))))
    manifest.validate()
  }
  test("EM: a text that UTF-8 cannot encode is refused: its id would be the id of another text") {
    val manifest=EmbeddingManifest.parse(listed("valid").head._2)
    val unpaired=manifest.copy(space=manifest.space.copy(queryPrefix="q\ud800"))
    assertEquals(unpaired.id,manifest.copy(space=manifest.space.copy(queryPrefix="q?")).id)
    assertEquals(intercept[RetrievalError](unpaired.validate()).code,"model-identity")
    assertEquals(intercept[RetrievalError](manifest.copy(details=manifest.details.map(_.copy(runtime="r\udfff"))).validate()).code,"model-identity")
    manifest.copy(space=manifest.space.copy(queryPrefix="q\ud83d\ude00")).validate()
  }
  test("EM: a manifest whose document is beyond the bound is refused, so that every valid manifest can be written and read back") {
    val manifest=EmbeddingManifest.parse(listed("valid").head._2)
    // A control character is six bytes of a document: both prefixes and the four texts of the details at their
    // greatest lengths are within every other bound and beyond this one.
    val controls="\u0001"*EmbeddingManifest.MaxPrefixLength
    val names="\u0001"*EmbeddingManifest.MaxNameLength
    val wide=manifest.copy(space=manifest.space.copy(queryPrefix=controls,documentPrefix=controls),
      details=manifest.details.map(_.copy(name=names,runtime=names,dtype=names,pooling=names)))
    assert(wide.json.noSpaces.getBytes(UTF_8).length>EmbeddingManifest.MaxBytes)
    assertEquals(intercept[RetrievalError](wide.validate()).code,"model-identity")
    val within=manifest.copy(space=manifest.space.copy(queryPrefix="q"*EmbeddingManifest.MaxPrefixLength,documentPrefix="d"*EmbeddingManifest.MaxPrefixLength))
    within.validate()
    assertEquals(EmbeddingManifest.parse(within.json.noSpaces),within)
  }
  test("EM: the text an id is the hash of has only the escapes JSON requires, so that any JSON writer reproduces it") {
    val space=EmbeddingSpace("m\u00e4","r",8,true,"q\t\"\\\n\u0001\u2028","d\u6587","cosine")
    assertEquals(space.json.noSpaces,"[\"embedding-space-v2\",\"m\u00e4\",\"r\",8,true,\"q\\t\\\"\\\\\\n\\u0001\u2028\",\"d\u6587\",\"cosine\"]")
    assertEquals(space.id,RetrievalChecks.hash(space.json.noSpaces))
  }
}
