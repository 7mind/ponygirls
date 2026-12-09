package ponygirls.retrieval.postgres

import ponygirls.retrieval.*

private[postgres] object DigestExamples {
  private val body = ChunkProvenance("body",None,None,None)
  val sources = List(
    Nil,
    List(InputChunk("quoted", "\"fox\" or blue", body)),
    List(InputChunk("z","Red fox runs runs",body)),
    List(InputChunk("a","",body),InputChunk("b","body",body)),
    List(InputChunk("符","CAFÉ42\u0000橋",ChunkProvenance("metadata",Some("/foo~1bar"),Some(0),Some(12)))),
    List(InputChunk("a\"b","one\r\ntwo\\three",body),InputChunk("comma,bracket]","fox",body)))
}

final class InputDigestTest extends munit.FunSuite {
  private val index = new PostgresRetrieval("digest-fixture",None)

  test("default lexical segments retain the earlier PostgreSQL input digest") {
    // These literals were produced by running inputDigest and provenance from e0eb189296.
    val earlier = List(
      "4f53cda18c2baa0c0354bb5f9a3ecbe5ed12ab4d8e11ba873c2f11161202b945",
      "597683f1fba59f5225fdfc9017c8f59ef96c0a16d06a69014ea468436f7971d3",
      "c730c3c288c85e6da9d3ba0f238b21b9181c3e6fbf2491b18738f693996de25f",
      "28c857ec63cbe520ebf44b5356eb6e59813ac7ad15e9988caf3b2c346bfa0a8e",
      "ccb6622c7fd46e8ab6e41e89fb435b0e29372cc934dda772067851ee5ab10390",
      "0eed81cde12984b99d22bdb777e5e0964b833e80626cc6e3fc52bdd3ac007266")
    assertEquals(DigestExamples.sources.map(index.inputDigest),earlier)
    assertEquals(DigestExamples.sources.map(chunks => index.inputDigest(chunks.map(ch => ch.copy(segments=Vector(ch.text))))),earlier)
  }

  test("non-default segments are distinct from the same source with defaults, and from one another") {
    val chunks = DigestExamples.sources.last
    val first = chunks.head
    val forms = List(Vector(first.text), Vector(first.text,""), Vector("",first.text), Vector.empty, Vector(first.text + "x"))
    assertEquals(forms.map(fields => index.inputDigest(first.copy(segments=fields) :: chunks.tail)).distinct.size,forms.size)
  }
}
