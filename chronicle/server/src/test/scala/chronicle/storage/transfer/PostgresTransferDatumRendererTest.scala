package chronicle.storage.transfer

import chronicle.PostgresTransferDatumRenderer
import Manifest.*
import java.nio.charset.StandardCharsets.UTF_8

final class PostgresTransferDatumRendererTest extends munit.FunSuite {
  private val kind = Kind.Profile
  private def proof(s: String) = PostgresTransferDatumRenderer.proof(kind,s)
  private def window(s: String,ref: ValueRef,offset: Long) = PostgresTransferDatumRenderer.window(kind,s,ref,offset)
  private def refuses(code: Refusal)(act: => Any): Unit = assertEquals(intercept[TransferFailure](act).code,code)

  test("a plain value at the exact inline boundary is not treated as an oversized window") {
    val source = "\"" + ("x"*(BlockBytes-2)) + "\""
    val canonical = source.getBytes(UTF_8).toVector
    val got = proof(source)
    // The frozen inline codec admits the actual parsed value; a block read on its reference is illegal.
    val record = Record.Profile("threshold",Fixtures.space,"policy",Value.SemanticJson(got.json))
    assert(encode(record).size > canonical.size)
    refuses(Refusal.InvalidBytes)(window(source,got.ref,0))
  }

  test("grid windows match the frozen canonical JSON including unsigned key order, lexemes and tails") {
    val input = "{\"𐀀\":\"♘\",\"\uE000\":-0.00e+9,\"z\":1.230000E+7,\"escape\":\"a\\t\\\\\\\"\\u2028\",\"body\":\"" +
      ("x"*BlockBytes) + "\",\"nested\":[1e-8,true,null,{}]}"
    val canonical = canonicalJson(io.circe.parser.parse(input).toOption.get)
    val result = proof(input)
    val early = window(input,result.ref,0)
    val late = window(input,result.ref,BlockBytes)
    val checked = new ByteCheck(ValueRef(canonical.size,Digest.hash(canonical)))
    checked.block(0,early); checked.block(BlockBytes,late); checked.finish()
    assert(early ++ late == canonical,"window changed the reference encoder's bytes")
    refuses(Refusal.InvalidBytes)(window(input,result.ref,1))
    refuses(Refusal.InvalidBytes)(window(input,result.ref,2L*BlockBytes))
    val changed = input.replace("♘","♞")
    refuses(Refusal.InvalidBytes)(window(changed,result.ref,BlockBytes))
    refuses(Refusal.InvalidBytes)(window(input,result.ref.copy(length=result.ref.length+1),0))
  }

  test("depth, fanout, decimal expansion and excessive exponents refuse by type before materialization") {
    val deep = "["*100 + "0" + "]"*100
    val wide = "[" + "0,"*100000 + "0]"
    val decimal = "1e-20000000"
    val exponent = "1e" + ("9"*100)
    Vector(deep,wide,decimal,exponent).foreach(s => refuses(Refusal.Limit)(proof(s)))
    refuses(Refusal.InvalidRecord)(proof("[1,"))
  }
  test("a blocked proof refuses a value whose first full window cannot be charged") {
    def datum(n: Int): String = "\"" + "x"*(n-2) + "\""
    var low = 2; var high = 16*BlockBytes
    while (high-low > 1) {
      val mid = low+(high-low)/2
      try { chronicle.PostgresTransferFrozenBudget.preflight(kind,datum(mid),true); low = mid }
      catch { case e: TransferFailure if e.code == Refusal.Limit => high = mid }
    }
    val source = datum(high)
    assert(high > BlockBytes)
    val ref = ValueRef(high,Fixtures.hash) // allocation refusal must precede whole-identity verification
    refuses(Refusal.Limit)(window(source,ref,0))
    refuses(Refusal.Limit)(proof(source))
  }

  test("an inline value retains admission when its lexical charge would not leave room for a block") {
    def datum(zeros: Int): String = "1." + "0"*zeros
    var low = 1; var high = 4096
    while (high-low > 1) {
      val mid = low+(high-low)/2
      try { chronicle.PostgresTransferFrozenBudget.preflight(kind,datum(mid),true); low = mid }
      catch { case e: TransferFailure if e.code == Refusal.Limit => high = mid }
    }
    val bytes = utf8("1")
    assertEquals(proof(datum(high)).ref,ValueRef(bytes.size,Digest.hash(bytes)))
  }
}
