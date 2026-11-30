package chronicle

import chronicle.api.*
import cats.effect.unsafe.implicits.global
import io.circe.Json

/** The values that pin the read budget's measure ([[ReadBudget.bytes]]), each with the bytes the definition gives it.
  * ReadBudgetTest holds the function to these numbers without a store; ReadBudgetPostgresTest holds PostgreSQL's
  * measuring statements to the same numbers. */
private[chronicle] object ReadBudgetCorpus {
  /** A JSON value and its cost. `json` is the value as a producer may write it; a store keeps the same value. */
  final case class Value(label: String,json: Json,bytes: Long)
  /** A row of typed columns: the select list that makes it in PostgreSQL, the row as the store returns it and its cost. */
  final case class Row(label: String,columns: String,json: Json,bytes: Long)

  private def text(label: String,value: String,bytes: Long): Value = Value(label,Json.fromString(value),bytes)
  private def number(literal: String,bytes: Long): Value = Value(s"number $literal",Wire.parse(literal),bytes)
  private def literal(json: String,bytes: Long): Value = Value(json,Wire.parse(json),bytes)
  private def row(label: String,columns: String,json: String,bytes: Long): Row = Row(label,columns,Wire.parse(json),bytes)
  private val shortEscapes="\b\t\n\f\r"
  /** U+0001 to U+001F without the five that have a short escape (no store holds U+0000). */
  private val longEscapes=(1 to 0x1f).map(_.toChar).filterNot(shortEscapes.contains(_)).mkString
  private val c1=(0x80 to 0x9f).map(_.toChar).mkString

  val strings: List[Value] = List(
    text("empty string","",2),
    text("ASCII","plain",7),
    text("quote and backslash","\"\\",6),
    text("the five short escapes",shortEscapes,12),
    text("the other ASCII controls",longEscapes,158),
    text("DEL is literal","\u007f",3),
    text("the C1 controls are literal",c1,66),
    text("solidus is literal","/",3),
    text("two-byte characters","\u00e9\u07ff",6),
    text("three-byte characters","\u0800\u754c\uffff",11),
    text("line and paragraph separators are literal","\u2028\u2029",8),
    text("characters outside the BMP","\ud83d\ude42\udbff\udfff",10),
    text("a combining sequence","e\u0301",5),
    text("an opaque message id","\u03b1\ud83d\ude42\"\t\\\u007f\u0085",17),
    text("the projection of U+0000",SnapshotProjection.text("a\u0000b"),11))

  val numbers: List[Value] = List(
    number("0",1),number("-0",1),number("-0.0",3),number("0.00",4),number("0e5",1),number("0e-5",7),
    number("1",1),number("-1",2),number("2147483647",10),number("-2147483648",11),
    number("9223372036854775807",19),number("-9223372036854775808",20),number("123456789012345678901234567890",30),
    number("1.5",3),number("-1.50",5),number("1.000",5),number("0.1",3),number("0.01639344262295081967",22),
    number("1E3",4),number("1e3",4),number("1.0e2",3),number("1.50e1",4),number("1.5E+2",3),number("1E20",21),number("1.0E10",11),
    number("1e-2",4),number("1.0e-2",5),number("1.5e-3",6),number("1e-7",9),number("-1E-7",10),number("1.0E-5",8),
    // Numbers as the JVM makes them: a double and a float print as Java prints them, a decimal may print an exponent.
    Value("the double 0.0",Json.fromDoubleOrNull(0.0),3),
    Value("the double -0.0",Json.fromDoubleOrNull(-0.0),3),
    Value("the double 1.0E-5",Json.fromDoubleOrNull(1.0E-5),8),
    Value("the double 1.0E10",Json.fromDoubleOrNull(1.0E10),11),
    Value("the double 0.030330882352941176",Json.fromDoubleOrNull(0.030330882352941176),20),
    Value("the float 0.1",Json.fromFloatOrNull(0.1f),3),
    Value("the long minimum",Json.fromLong(Long.MinValue),20),
    Value("the decimal 1E+3",Json.fromBigDecimal(BigDecimal(new java.math.BigDecimal("1E+3"))),4))

  val structures: List[Value] = List(
    literal("null",4),literal("true",4),literal("false",5),
    literal("[]",2),literal("{}",2),literal("[[]]",4),literal("[{}]",4),
    literal("[1,2,3]",9),
    literal("""[null,true,false,"x"]""",24),
    literal("""{"a":1}""",8),
    literal("""{"a":1,"b":[1,{"c":null}]}""",31),
    literal("""{"bb":1,"a":2}""",17),
    literal("""{"":""}""",8),
    Value("a key with a quote and DEL",Json.obj("k\"\u007f"->Json.fromString("")),12),
    Value("a locator row",Wire.encode(MessageSearchHit.codecJson,MessageSearchHit("m0",0)),34),
    Value("a stored message",Wire.encode(Message.codecJson,Message("m0",None,"user","text \u03b1",Some("2026-01-01T00:00:00Z"),2)),120),
    Value("a stored chunk",Wire.encode(Chunk.codecJson,Chunk(new java.util.UUID(0L,1L),new java.util.UUID(0L,2L),"text","summary",List("a","b"),List(Span("m0",0,4)),0.0)),225))

  val values: List[Value] = strings++numbers++structures

  /** The column types of the measured selections (text, integer, bigint, boolean, uuid, numeric, jsonb, json, text[],
    * each also absent), and the types no measured selection has but a store converts the same way. */
  val rows: List[Row] = List(
    row("text and integer: a Find locator","'m0'::text AS \"messageId\",0::integer AS position","""{"messageId":"m0","position":0}""",34),
    row("absent values","NULL::text AS error,NULL::integer AS total_windows,NULL::jsonb AS metadata,NULL::uuid AS published","""{"error":null,"total_windows":null,"metadata":null,"published":null}""",75),
    row("uuid","'00000000-0000-0000-0000-000000000001'::uuid AS id","""{"id":"00000000-0000-0000-0000-000000000001"}""",46),
    row("integer bounds","2147483647::integer AS hi,(-2147483648)::integer AS lo","""{"hi":2147483647,"lo":-2147483648}""",37),
    row("bigint bounds","9223372036854775807::bigint AS hi,(-9223372036854775808)::bigint AS lo","""{"hi":9223372036854775807,"lo":-9223372036854775808}""",55),
    row("boolean","true AS valid,false AS redacted","""{"valid":true,"redacted":false}""",34),
    row("numeric: a relevance, a timestamp order, zero, a negative with its scale kept","1::numeric/61 AS relevance,1767225600000000::numeric AS sort_key,0::numeric AS zero,(-1.50)::numeric AS negative",
      """{"relevance":0.01639344262295081967,"sort_key":1767225600000000,"zero":0,"negative":-1.50}""",97),
    row("text[] and json","ARRAY['b','a\"']::text[] AS tags,ARRAY[]::text[] AS none,to_json(ARRAY['x']::text[]) AS tag_values","""{"tags":["b","a\""],"none":[],"tag_values":["x"]}""",55),
    row("jsonb","'{\"k\":[1,{\"n\":null}],\"score\":1.0E-5}'::jsonb AS value","""{"value":{"k":[1,{"n":null}],"score":0.000010}}""",53),
    Row("text with controls, DEL, a C1 control and a character outside the BMP","E'\\x01\\t\"\\\\'||chr(127)||chr(133)||chr(128578) AS text",Json.obj("text"->Json.fromString("\u0001\t\"\\\u007f\u0085\ud83d\ude42")),31),
    row("two columns of one name: the row has the last","1 AS a,22 AS a","""{"a":22}""",9),
    // No measured selection has these column types; the store turns them into JSON by the same rule.
    row("double precision and real","1.5::float8 AS f,1e20::float8 AS big,1e-7::float8 AS small,0.1::real AS r,'-0'::float8 AS zero","""{"f":1.5,"big":100000000000000000000,"small":0.0000001,"r":0.1,"zero":0}""",81),
    row("a number that is not finite is a string","'NaN'::numeric AS n,'Infinity'::float8 AS f","""{"n":"NaN","f":"Infinity"}""",29))
}

/** The definition of the read budget's measure, pinned without a store. */
final class ReadBudgetTest extends munit.FunSuite {
  import ReadBudgetCorpus.*
  test("BA specified: every value of the corpus costs the bytes the definition gives it") {
    assertEquals(values.map(value => value.label -> ReadBudget.bytes(value.json)),values.map(value => value.label -> value.bytes))
  }
  test("BA specified: every row of the corpus costs the bytes the definition gives it") {
    assertEquals(rows.map(row => row.label -> ReadBudget.bytes(row.json)),rows.map(row => row.label -> row.bytes))
  }
  test("BA specified: a row costs its braces, each member's key, colon and space, and a comma and space between members") {
    values.foreach { value =>
      assertEquals(ReadBudget.bytes(Json.obj("value"->value.json)),11L+value.bytes,value.label)
      assertEquals(ReadBudget.bytes(Json.obj("a"->value.json,"bc"->value.json)),2L+(3L+2L+value.bytes)+2L+(4L+2L+value.bytes),value.label)
      assertEquals(ReadBudget.bytes(Json.arr(value.json,value.json,value.json)),2L+3L*value.bytes+4L,value.label)
    }
  }
  test("BA specified: the order of a row's members does not change its cost") {
    val members=values.zipWithIndex.map((value,index) => s"k$index" -> value.json)
    assertEquals(ReadBudget.bytes(Json.fromFields(members.reverse)),ReadBudget.bytes(Json.fromFields(members)))
  }
  test("BA specified: the measure differs from the wire's compact form by its spaces, DEL, the C1 controls and number forms only") {
    val hit=Wire.encode(MessageSearchHit.codecJson,MessageSearchHit("\u03b1\ud83d\ude42\"\t\\\u007f\u0085",0))
    assertEquals(JsonUtf8Size(hit),53L)
    assertEquals(ReadBudget.bytes(hit),53L+3L-5L-4L)
    assertEquals(JsonUtf8Size(Wire.parse("1E3")),3L)
    assertEquals(ReadBudget.bytes(Wire.parse("1E3")),4L)
    strings.filterNot(value => value.json.asString.get.exists(char => char>=0x7f && char<=0x9f)).foreach(value => assertEquals(ReadBudget.bytes(value.json),JsonUtf8Size(value.json),value.label))
  }
  test("BA specified: what no store holds has no cost: an unpaired surrogate is refused; U+0000 would count as a control") {
    List("\ud800","\udc00","a\ud800z").foreach { text =>
      assertEquals(intercept[DomainError](ReadBudget.bytes(Json.fromString(text))).code,"read-budget")
      assertEquals(intercept[DomainError](ReadBudget.bytes(Json.obj(text->Json.Null))).code,"read-budget")
    }
    assertEquals(ReadBudget.bytes(Json.fromString("\u0000")),8L)
  }
  test("BA specified: a number of any size is measured without being written out") {
    assertEquals(ReadBudget.bytes(Wire.parse("1E2000000000")),2000000001L)
    assertEquals(ReadBudget.bytes(Wire.parse("-1E-2000000000")),2000000003L)
    assertEquals(intercept[DomainError](ReadBudget.bytes(Wire.parse("1E99999999999"))).code,"read-budget")
  }
  test("BA specified: an unrestricted budget charges nothing and an admitted one charges its admission") {
    ReadBudget.unrestricted.admit(throw new AssertionError("an unrestricted read measured"))
    var charged=List.empty[Long]
    val budget=ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = charged=charged:+bytes })
    budget.admit(7L); budget.admit(0L)
    assertEquals(charged,List(7L,0L))
    val limited=ReadBudget.admitted(ReadAdmission.limited(10L).unsafeRunSync())
    limited.admit(10L)
    assertEquals(intercept[DomainError](limited.admit(1L)).code,"read-budget")
  }
}
