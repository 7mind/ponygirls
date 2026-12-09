package ponygirls.retrieval.lexical

import java.security.MessageDigest
import java.util.HexFormat
import ponygirls.retrieval.RetrievalError

class AnalysisTest extends munit.FunSuite {
  test("Unicode 16 full lowercase for every code point alone and in all four sigma contexts") {
    val digest=MessageDigest.getInstance("SHA-256")
    for(cp <- 0 to Character.MAX_CODE_POINT) {
      val p=new String(Character.toChars(cp))
      Vector(p,p+"Σ","Α"+p+"Σ","ΑΣ"+p,"ΑΣ"+p+"Α").foreach { s =>
        val f=Words.fold(s)
        digest.update((f.length>>>8).toByte); digest.update(f.length.toByte)
        f.foreach { u => digest.update((u>>>8).toByte); digest.update(u.toByte) }
      }
    }
    assertEquals(HexFormat.of().formatHex(digest.digest()),"da6fedb07ac52910fdbc8940acfdec4c71935956f65854c67335cc0ba649f498")
  }
  test("Unicode 16 class digests from DerivedCoreProperties and UnicodeData, one byte per code point") {
    val properties=List[(Int => Boolean,String)](
      Words.alphabetic -> "494466a488213d63c98681c9b78e127438c4e8e17ac6bf8ae5ffd455c0706f75",
      Words.digit -> "ab88e3ee0246b07c1571f120d76c05ca84af0f0da81e1b6de44fbdba68b1ec90",
      Words.upper -> "1129d48b343db6f60700ed5ca191f813784019d9694fd66e339d35b65a71e58d",
      Words.lower -> "e615ec618973e10af91e19bfe11287d791487761ce2771aae563fe6d605eb7b5")
    properties.foreach { (check,sha) =>
      val bytes=Array.tabulate[Byte](Character.MAX_CODE_POINT+1)(cp => if(check(cp)) 1 else 0)
      assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)),sha)
    }
  }
  test("word boundaries use Unicode 16 assignments, neither earlier nor later") {
    val red=LexicalRule.compileWeb("red")
    // Sidetic U+10940 is unassigned in 16, alphabetic in 17. Cyrillic U+1C8A became a letter in 16.
    assertEquals(LexicalRule.evaluate(red,LexicalRule.analyze(Vector("red\ud802\udd40"))),Some(1L))
    assertEquals(LexicalRule.evaluate(red,LexicalRule.analyze(Vector("red\u1c8a"))),None)
  }
  test("whole-stream fold precedes cuts, no normalization, no general-number or letter/digit cut") {
    val text="İstanbul αΣ E\u0301cole É x²y½z sha256Sum HTTPServer कि Ⓐ"
    def cut(stream: Stream)=Words.tokens(text,stream).map(_.text)
    assertEquals(cut(Stream.Plain),Vector("i","stanbul","ας","e","cole","é","x","y","z","sha256sum","httpserver","कि","ⓐ"))
    assertEquals(cut(Stream.Parts),Vector("i","stanbul","α","σ","e","cole","é","x","y","z","sha256","sum","http","server","कि","ⓐ"))
  }
  test("postings sorted by unsigned UTF-8; both sets of positions survive; frequency counts distinct original spans") {
    val doc=LexicalRule.analyze(Vector("RunRuns the runs", "run"))
    assertEquals(doc.postings,Vector(
      Posting(Term("run"),4,Vector(Position(0,2),Position(1,0)),Vector(Position(0,0),Position(0,1),Position(0,3),Position(1,0))),
      Posting(Term("runrun"),1,Vector(Position(0,0)),Vector.empty)))
    assertEquals(LexicalRule.analyze(Vector("𐐀 界")).postings.map(_.term.text),Vector("界","𐐨"))
  }
  test("a persisted posting cannot turn corrupt frequency or unsorted positions into a valid answer") {
    val doc=LexicalRule.analyze(Vector("red red")); val p=doc.postings.head
    intercept[IllegalArgumentException](p.copy(frequency= -1L))
    intercept[IllegalArgumentException](p.copy(frequency=5L))
    intercept[IllegalArgumentException](p.copy(plain=p.plain.reverse))
    intercept[IllegalArgumentException](p.copy(parts=Vector.fill(2)(Position(0,0))))
    intercept[IllegalArgumentException](doc.copy(postings=Vector(p,p)))
  }
  test("complete pinned stop-list bytes") {
    val bytes=scala.util.Using.resource(getClass.getResourceAsStream("english.stop"))(_.readAllBytes())
    assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)),
      "b3f772a000465cb76e23adb03b47073c591c156fad8f7af09c8b8e80d6bd8eac")
  }
  test("a term's complete UTF-8 and digest survive a supplementary letter on an encoding boundary") {
    val prefix="a"*8191+"𠀀界"
    val term=Term(prefix+"z")
    val slices=term.utf8Chunks.map(bytes => new String(bytes,java.nio.charset.StandardCharsets.UTF_8)).toVector
    assert(slices.size>1)
    assertEquals(slices.mkString,prefix+"z")
    assertEquals(HexFormat.of().formatHex(term.prefilterKey),"2116e0c06c4d7622dfee6a0d01950437ff1528b2e1bc19f92ed4eaaf950282e9")
    assertEquals(HexFormat.of().formatHex(Term(prefix+"y").prefilterKey),"ca9f94924edacae721b306999500b209d79457e64991bf2c8970d999ab5d73f3")
  }
  test("ordered raw segments are framed even for empty fields, NUL or malformed UTF-16") {
    val forms=Vector(Vector.empty,Vector(""),Vector("",""),Vector("a","b"),Vector("ab"),Vector("b","a"),Vector("a\u0000b"),Vector("\ud800"),Vector("?"))
    assertEquals(forms.map(RuleIdentity.segmentsDigest).distinct.size,forms.size)
    assertEquals(RuleIdentity.segmentsDigest(Vector.empty),"df3f619804a92fdb4057192dc43dd748ea778adc52bc498ce80524c014b81119")
  }
  test("mismatched rule fails closed even when the query would list or match nothing") {
    val doc=LexicalRule.analyze(Vector("red")); val stale=doc.rule.copy(revision=0)
    for(q <- List("red","","!")) {
      val p=LexicalRule.compileWeb(q)
      intercept[RetrievalError](LexicalRule.evaluate(p,doc.copy(rule=stale)))
      intercept[RetrievalError](LexicalRule.matches(p.copy(rule=stale),doc.copy(rule=stale)))
    }
  }
}
