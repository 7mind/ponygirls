package ponygirls.retrieval

class RetrievalCoreTest extends munit.FunSuite {
  private val space=EmbeddingSpace("synthetic","immutable-v1",3,false,"query:","document:","cosine")
  test("BA: durable space identity binds all semantic fields, excludes credentials") {
    space.validate()
    val changes=List(space.copy(model="other"),space.copy(revision="v2"),space.copy(dimensions=4),space.copy(sendDimensions=true),space.copy(queryPrefix=""),space.copy(documentPrefix=""),space.copy(normalization="other"))
    changes.foreach(s => assertNotEquals(s.id,space.id))
    assertEquals(space.id,RetrievalChecks.hash(space.json.noSpaces))
  }
  test("BA: verified accepts only v2 descriptors; a retired v1 descriptor of the same model and corruption are unavailable") {
    import io.circe.Json
    val v1=Json.arr((Vector(Json.fromString("embedding-space-v1"),Json.fromString("a"*64))++space.json.asArray.get.tail)*)
    assertEquals(EmbeddingSpace.verified(space.id,space.json),space)
    List(v1,Json.Null,Json.arr(Json.fromInt(3)),Json.arr(space.json.asArray.get.init*)).foreach { value=>
      assertEquals(intercept[RetrievalError](EmbeddingSpace.verified(RetrievalChecks.hash(value.noSpaces),value)).code,"unavailable")
    }
    assertEquals(intercept[RetrievalError](EmbeddingSpace.verified("0"*64,space.json)).code,"unavailable")
  }
  test("BA: vectors reject malformed dimensions, float overflow/underflow, non-finite, zero") {
    List(List(1.0,0.0),List(Double.NaN,0.0,1.0),List(Double.PositiveInfinity,0.0,1.0),List(1e100,0.0,0.0),List(1e-200,0.0,0.0),List(0.0,0.0,0.0)).foreach(v => intercept[RetrievalError](Vectors.validate(v,3)))
    assertEquals(Vectors.sql(List(1.0,0.0,0.0),3),"[1.0,0.0,0.0]")
    assertEqualsDouble(Vectors.cosineDistance(List(1.0,0.0,0.0),List(0.0,1.0,0.0)),1.0,1e-12)
    intercept[RetrievalError](Vectors.dimensions(4001))
  }
  test("BA: RRF k60 deterministic ties and entity best chunk grouping") {
    val c=List(Fusion.Candidate("b","one",2,0.2),Fusion.Candidate("a","one",2,0.2),Fusion.Candidate("z","two",0,0.0))
    val result=Fusion.rank(c,RetrievalMode.Hybrid)
    assertEquals(result.map(_.candidate.id),List("a","z"))
    assertEqualsDouble(result.head.score,1.0/61+1.0/62,1e-12)
    assertEquals(Fusion.rank(c.reverse,RetrievalMode.Hybrid),result)
  }
  test("BA: identifier-only SQL API cannot inject predicates") {
    assert(CandidateSql.annDistance(3,"ch.embedding").contains("halfvec(3)"))
    intercept[RetrievalError](CandidateSql.annDistance(3,"embedding) OR true --"))
    intercept[RetrievalError](AttributeKey.parse("name' OR true"))
    assert(CandidateSql.rerankCtes(RetrievalMode.Semantic,"source_id","halfvec(768)").contains("embedding <=> ?::halfvec(768) AS distance"))
    List("vector) OR true --","halfvec","halfvec(0)","text").foreach(refused => intercept[RetrievalError](CandidateSql.rerankCtes(RetrievalMode.Semantic,"source_id",refused)))
  }
  test("BA: the reranking relations of the shared index, as texts: what Haystack's and Manure's index sent before the cast of a query's vector became an argument of the function, in each mode") {
    val ranked="ranked AS(SELECT *,CASE WHEN document @@ websearch_to_tsquery('english',?) THEN ts_rank_cd(document,websearch_to_tsquery('english',?)) ELSE 0 END AS lex,embedding <=> ?::vector AS distance FROM candidates),ranked2 AS(SELECT *,row_number() OVER(ORDER BY lex DESC,id) AS lr,row_number() OVER(ORDER BY distance,id) AS vr FROM ranked),scored AS(SELECT *,"
    val sessions=" AS score FROM ranked2),sessions AS(SELECT DISTINCT ON(source_id) * FROM scored ORDER BY source_id,score DESC,id)"
    assertEquals(CandidateSql.rerankCtes(RetrievalMode.Lexical,"source_id","vector"),ranked+"lex"+sessions)
    assertEquals(CandidateSql.rerankCtes(RetrievalMode.Semantic,"source_id","vector"),ranked+"1.0-distance"+sessions)
    assertEquals(CandidateSql.rerankCtes(RetrievalMode.Hybrid,"source_id","vector"),ranked+"(CASE WHEN lex>0 THEN 1.0/(60+lr) ELSE 0 END)+1.0/(60+vr)"+sessions)
    assertEquals(CandidateSql.rerankCtes(RetrievalMode.Hybrid,"source_id","vector",List("id"),Some("query")),ranked.replace("websearch_to_tsquery('english',?)","query")+"(CASE WHEN lex>0 THEN 1.0/(60+lr) ELSE 0 END)+1.0/(60+vr)"+sessions)
  }
  test("unit W, W-3: the reranking relations where a candidate may have no stored vector: the hybrid score has a second form, which counts the vector rank of a candidate that has a distance alone, and every other relation is the first form's; the first form is the text of a caller that names nothing and of one that names it; no other mode has a second form") {
    val ties=List("session_id","ordinal","id")
    val first="(CASE WHEN lex>0 THEN 1.0/(60+lr) ELSE 0 END)+1.0/(60+vr)"
    val required=CandidateSql.rerankCtes(RetrievalMode.Hybrid,"session_id","halfvec(768)",ties,Some("query"))
    assert(required.contains(s"scored AS(SELECT *,$first AS score FROM ranked2)"),required)
    assertEquals(CandidateSql.rerankCtes(RetrievalMode.Hybrid,"session_id","halfvec(768)",ties,Some("query"),vectors=CandidateVectors.Required),required)
    assertEquals(CandidateSql.rerankCtes(RetrievalMode.Hybrid,"session_id","halfvec(768)",ties,Some("query"),vectors=CandidateVectors.Optional),
      required.replace(first,"(CASE WHEN lex>0 THEN 1.0/(60+lr) ELSE 0 END)+(CASE WHEN distance IS NULL THEN 0 ELSE 1.0/(60+vr) END)"))
    assertEquals(CandidateSql.rerankCtes(RetrievalMode.Hybrid,"source_id","vector",vectors=CandidateVectors.Optional),
      CandidateSql.rerankCtes(RetrievalMode.Hybrid,"source_id","vector").replace(first,"(CASE WHEN lex>0 THEN 1.0/(60+lr) ELSE 0 END)+(CASE WHEN distance IS NULL THEN 0 ELSE 1.0/(60+vr) END)"))
    List(RetrievalMode.Lexical,RetrievalMode.Semantic).foreach { mode =>
      assertEquals(CandidateSql.rerankCtes(mode,"source_id","vector",vectors=CandidateVectors.Required),CandidateSql.rerankCtes(mode,"source_id","vector"))
      intercept[RetrievalError](CandidateSql.rerankCtes(mode,"source_id","vector",vectors=CandidateVectors.Optional))
    }
  }
  test("BA: the settings of a candidate scan through the HNSW index, as production sets them") {
    assertEquals(CandidateSql.configureStatements,List("SET LOCAL hnsw.iterative_scan = strict_order","SET LOCAL hnsw.ef_search = 1000",
      "SET LOCAL hnsw.max_scan_tuples = 200000","SET LOCAL hnsw.scan_mem_multiplier = 4"))
  }
  test("BA: a query's principals are a non-empty set of non-empty labels, at most 512 rooms of three labels") {
    assertEquals(Principals.Max,512*3)
    val labels=(0 until Principals.Max).map(i => s"label-$i").toSet
    assertEquals(Principals.of(labels).values,labels)
    assertEquals(Principals.one("reader").values,Set("reader"))
    List(Set.empty[String],labels+"one-too-many",Set("reader","")).foreach { refused =>
      assertEquals(intercept[RetrievalError](Principals.of(refused)).code,"invalid")
    }
    assertEquals(intercept[RetrievalError](Principals.one("")).code,"invalid")
  }
  test("BA: Principals has no construction path that skips its checks: no mirror, no constructor, no apply, no copy") {
    assert(compileErrors("summon[scala.deriving.Mirror.ProductOf[Principals]]").nonEmpty)
    assert(compileErrors("new Principals(Set.empty[String])").nonEmpty)
    assert(compileErrors("Principals(Set.empty[String])").nonEmpty)
    assert(compileErrors("Principals.one(\"reader\").copy(values=Set.empty[String])").nonEmpty)
    assertEquals(Principals.of(Set("a","b")),Principals.of(Set("b","a")))
    assertEquals(Principals.of(Set("a","b")).hashCode,Principals.of(Set("b","a")).hashCode)
    assertNotEquals(Principals.one("a"),Principals.one("b"))
  }
  test("BA: a query's id prefixes are a non-empty set of non-empty texts, at most 512, one for each room of the largest query; a source lies under them when its id begins with one, and a query gives none unless it names some") {
    assertEquals(IdPrefixes.Max,512)
    val prefixes=(0 until IdPrefixes.Max).map(i => s"room-$i/").toSet
    assertEquals(IdPrefixes.of(prefixes).values,prefixes)
    assertEquals(IdPrefixes.one("room-1/").values,Set("room-1/"))
    // Text that cannot be encoded begins no id.
    List(Set.empty[String],prefixes+"one-too-many",Set("room-1/",""),Set("room-1/","\ud800")).foreach { refused =>
      assertEquals(intercept[RetrievalError](IdPrefixes.of(refused)).code,"invalid")
    }
    val rooms=IdPrefixes.of(Set("room-1/","room-2/"))
    assertEquals(List("room-1/7","room-2/","room-3/7","room-1","Room-1/7","").map(rooms.holds),List(true,true,false,false,false,false))
    assertEquals(RetrievalQuery(Principals.one("reader"),"",RetrievalMode.Lexical,Vector.empty,false,0,1,EpochSeconds(BigDecimal(0))).under,None)
    // As Principals: no construction path skips the checks, and two sets of the same prefixes are equal.
    assert(compileErrors("summon[scala.deriving.Mirror.ProductOf[IdPrefixes]]").nonEmpty)
    assert(compileErrors("new IdPrefixes(Set.empty[String])").nonEmpty)
    assert(compileErrors("IdPrefixes(Set.empty[String])").nonEmpty)
    assert(compileErrors("IdPrefixes.one(\"room-1/\").copy(values=Set.empty[String])").nonEmpty)
    assertEquals(IdPrefixes.of(Set("a","b")),IdPrefixes.of(Set("b","a")))
    assertEquals(IdPrefixes.of(Set("a","b")).hashCode,IdPrefixes.of(Set("b","a")).hashCode)
    assertNotEquals(IdPrefixes.one("a"),IdPrefixes.one("b"))
  }
  test("BA: a source id has at most 8 192 bytes of UTF-8, counted in bytes and not in characters, and so has an id prefix of a query: one byte more is invalid, whatever the number of its characters") {
    import java.nio.charset.StandardCharsets.UTF_8
    assertEquals(RetrievalChecks.MaxSourceIdBytes,8192)
    /** Some("invalid") for a refused id, None for one that passes. */
    def refusal(id: String): Option[String] = try { RetrievalChecks.sourceId(id); None } catch { case e: RetrievalError => Some(e.code) }
    // Exactly the bound, in characters of one, two, three and four bytes (the last are two UTF-16 units each).
    val longest=List("a"*8192,"я"*4096,"€"*2730+"ab","😀"*2048)
    assertEquals(longest.map(id => (id.getBytes(UTF_8).length,id.length)),List((8192,8192),(8192,4096),(8192,2732),(8192,4096)))
    // One byte more: the second has a third of the bound's characters, and is refused as the first is.
    val beyond=List("a"*8193,"€"*2731,"я"*4096+"a","😀"*2048+"a","€"*8192,"a"*1000000)
    assertEquals(beyond.take(4).map(id => (id.getBytes(UTF_8).length,id.length)),List((8193,8193),(8193,2731),(8193,4097),(8193,4097)))
    (longest++List("","a","room-1/7")).foreach(id => assertEquals((refusal(id),RetrievalChecks.idWithinBound(id)),(None,true),id.take(8)))
    beyond.foreach(id => assertEquals((refusal(id),RetrievalChecks.idWithinBound(id)),(Some("invalid"),false),id.take(8)))
    // A prefix of exactly the bound begins the one id that is equal to it; a longer text begins no id and is no prefix.
    longest.foreach { prefix =>
      val one=IdPrefixes.one(prefix)
      assertEquals((one.values,one.holds(prefix),one.holds(prefix.dropRight(1))),(Set(prefix),true,false),prefix.take(8))
    }
    assertEquals(IdPrefixes.of(longest.toSet).values,longest.toSet)
    beyond.foreach { prefix =>
      assertEquals(intercept[RetrievalError](IdPrefixes.one(prefix)).code,"invalid",prefix.take(8))
      assertEquals(intercept[RetrievalError](IdPrefixes.of(Set("room-1/",prefix,"room-2/"))).code,"invalid",prefix.take(8))
    }
  }
  test("BA: exact binary64 expiry never rounds to microsecond") {
    val x=1000.0000001
    val seconds=EpochSeconds.fromDouble(x)
    assertEquals(seconds.value.bigDecimal,new java.math.BigDecimal(x))
    assertNotEquals(seconds.value,BigDecimal(1000))
  }
  test("BA: epoch seconds have at most 38 digits before the decimal point and 38 after it, as they are written") {
    assertEquals((EpochSeconds.MaxIntegerDigits,EpochSeconds.MaxFractionDigits),(38,38))
    /** Some("invalid") for a refused value, None for one that passes; any other failure is the case's. */
    def refusal(text: String): Option[String] = try { EpochSeconds.check(EpochSeconds(BigDecimal(text))); None } catch { case e: RetrievalError => Some(e.code) }
    List("0","0.000","-0.0","1","9"*38,"-"+"9"*38,"9"*38+"."+"9"*38,"-"+"9"*38+"."+"9"*38,"1e37","1.5e37","1e-38","-1e-38","0."+"0"*37+"1","5."+"0"*38,"0e+37","0e-38")
      .foreach(text => assertEquals(refusal(text),None,text))
    // Zeros count as they are written, at the end of a fraction and in a zero with an exponent; no exponent leaves the check.
    List("1e38","-1e38","9"*39,"1e-39","-1e-39","0."+"0"*38+"1","1."+"0"*38+"1","5."+"0"*39,"0e+38","0e-39",
      "1e2147483647","100e2147483647","1e-2147483647","0e2147483647","0e-2147483647")
      .foreach(text => assertEquals(refusal(text),Some("invalid"),text))
  }
  test("BA: no clock of the services comes near the bounds of epoch seconds") {
    def digits(seconds: EpochSeconds): (Int,Int) = {
      EpochSeconds.check(seconds)
      val exact=seconds.value.bigDecimal.stripTrailingZeros
      (exact.precision-exact.scale,exact.scale.max(0))
    }
    // An instant: at most 17 digits before the point (the whole range of `Instant`) and 9 after it.
    assertEquals(List(java.time.Instant.MAX,java.time.Instant.MIN).map(instant => digits(EpochSeconds.fromInstant(instant))),List((17,9),(17,0)))
    assertEquals(digits(EpochSeconds.fromInstant(java.time.Instant.parse("2026-11-30T12:00:00.123456789Z"))),(10,9))
    // A binary64 number of seconds between 2^30 and 2^32 (2004 to 2106) is a multiple of 2^-22: at most 22 digits after the point.
    List(Math.nextUp(1073741824.0),1764500000.123,Math.nextDown(2147483648.0),Math.nextUp(2147483648.0),Math.nextDown(4294967296.0)).foreach { seconds =>
      val (integer,fraction)=digits(EpochSeconds.fromDouble(seconds))
      assert(integer==10 && fraction<=22,s"$seconds: $integer $fraction")
    }
    // Where a binary64 number leaves the bound: below 2^14 seconds (1970-01-01T04:33:04Z) its fraction can have 39 digits.
    assertEquals(digits(EpochSeconds.fromDouble(Math.nextUp(16384.0))),(5,38))
    assertEquals(intercept[RetrievalError](EpochSeconds.check(EpochSeconds.fromDouble(Math.nextDown(16384.0)))).code,"invalid")
  }
  test("BA: the view of a unit of work that only reads has none of the calls that write: the compiler refuses them") {
    val refused=List(
      compileErrors("(??? : RetrievalReads).put(???)"),
      compileErrors("(??? : RetrievalReads).backfillPublishedOwners(???)(???)"),
      compileErrors("(??? : RetrievalReads).remove(???)"),
      compileErrors("(??? : RetrievalReads).purge(???)"),
      compileErrors("(??? : RetrievalReads).claim(???,???)"),
      compileErrors("(??? : RetrievalReads).renew(???,???)"),
      compileErrors("(??? : RetrievalReads).accept(???,???,???)"),
      compileErrors("(??? : RetrievalReads).publish(???)"),
      compileErrors("(??? : RetrievalReads).fail(???,???)"))
    refused.foreach(error => assert(error.contains("is not a member of ponygirls.retrieval.RetrievalReads"),error))
    // The reads are on both views; the calls that write on the view of a unit that may write.
    assertEquals(compileErrors("(??? : RetrievalReads).requireCurrent(???); (??? : RetrievalUnit).requireCurrent(???); (??? : RetrievalUnit).publish(???)"),"")
  }
}
