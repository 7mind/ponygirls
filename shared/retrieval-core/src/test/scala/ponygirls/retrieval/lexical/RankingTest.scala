package ponygirls.retrieval.lexical

import java.util.UUID
import java.math.BigDecimal as Decimal
import ponygirls.retrieval.RetrievalError

class RankingTest extends munit.FunSuite {
  private val effective=LexicalRule.compileWeb("red")
  test("lexical cut counts all exact admitted matches; the ninth, better piece survives at 200000 but not 200001") {
    val input=Vector.tabulate(200000)(i => PieceMatch(if(i<9) "session" else "others",i,if(i==0) "z" else "a",if(i==8) 12 else 1))
    val extra=PieceMatch("one-more",0,"x",1)
    val rows=input :+ extra
    val bounded=WordCandidates.BoundedPieces
    val authorized=rows.filterNot(_.sourceKey=="one-more")
    assertEquals(bounded.lexical(effective,authorized),input)
    val cut=bounded.lexical(effective,rows)
    assertEquals(cut.filter(_.sourceKey=="session").map(_.ordinal),(0 until 8).toVector)
    assertEquals(cut.filter(_.sourceKey=="others").map(_.ordinal),(9 until 17).toVector)
    assertEquals(cut.map(_.sourceKey).toSet,Set("session","others","one-more"))
    assertEquals(WordCandidates.AllMatches.lexical(effective,rows),rows)
    assertEquals(bounded.lexical(LexicalRule.compileWeb(""),rows),rows)
  }
  test("hybrid probes at most 10001 matching admitted pieces; through 10000 selects the best including zero") {
    val p=WordCandidates.BoundedPieces
    val all=Vector.tabulate(10000)(i => PieceMatch("A",i,"x",if(i==9999) 4 else 0))
    val extra=PieceMatch("hidden",0,"z",100)
    val corpus=all :+ extra
    assertEquals(p.hybrid(effective,corpus.iterator.filterNot(_==extra),1,false),Vector(all.last))
    assertEquals(p.hybrid(effective,corpus.iterator++Iterator.single(sys.error("read past bound")),1,false),Vector.empty)
    assertEquals(p.hybrid(effective,sys.error("full word reach already covered"),1,true),Vector.empty)
    for(policy <- WordCandidates.values; q <- List("!",""))
      assertEquals(policy.hybrid(LexicalRule.compileWeb(q),sys.error("no effective word leg"),1,false),Vector.empty)
    val neg=LexicalRule.compileWeb("-blue")
    assertEquals(p.hybrid(neg,all.take(2).reverseIterator,1,false),Vector(all.head))
    assertEquals(WordCandidates.AllMatches.hybrid(neg,all.take(2).iterator,1,false),Vector.empty)
  }
  test("source ordering before the cut: namespace keys, then ordinal before chunk id") {
    val a=UUID.fromString("00300000-0000-0000-0000-000000000000"); val b=UUID.fromString("00400000-0000-0000-0000-000000000000")
    assert(SourceSortKey.chronicle(a)<SourceSortKey.chronicle(b)); assert(SourceSortKey.ordinary(a.toString)>SourceSortKey.ordinary(b.toString))
    assertEquals(SourceSortKey.ordinary("a"),"YQ"); assertEquals(SourceSortKey.ordinary("aa"),"YWE")
    val pieces=Vector(PieceMatch("YWE",0,"a",1),PieceMatch("YQ",1,"a",1),PieceMatch("YQ",0,"z",1))
    assertEquals(WordCandidates.AllMatches.hybrid(effective,pieces.iterator,1,false),Vector(pieces.last))
  }
  test("canonical numeric cursor keys round-trip at ties and adjacent scores, not lexicographic decimal order") {
    assertEquals(ScoreCodec.lexical(0),"0"); assertEquals(ScoreCodec.lexical(Long.MaxValue),"9223372036854775807")
    for(bad <- List("00","01","-1","+1","１","1.0")) intercept[IllegalArgumentException](ScoreCodec.readLexical(bad))
    assert(ScoreCodec.readLexical("10")>ScoreCodec.readLexical("2"))
    for((n,key) <- List(-0.0->"0", -0.5->"-0.5", 1e-8->"0.00000001", 1e20->"100000000000000000000",
      (1d/61)->"0.01639344262295082",Math.nextDown(1d/61)->"0.016393442622950817",Double.MinPositiveValue->("0."+"0"*323+"5"))) {
      assertEquals(ScoreCodec.binary64(n),key); assert(ScoreCodec.readBinary64(key)==n)
    }
    for(bad <- List("-0","1e0","0.10")) intercept[IllegalArgumentException](ScoreCodec.readBinary64(bad))
    for(n <- List(Double.NaN,Double.PositiveInfinity,Double.NegativeInfinity)) intercept[RetrievalError](ScoreCodec.binary64(n))
  }
  test("Archive keys compare final decimal route scores, not frequency or decimal sums through binary64") {
    assertEquals(ScoreCodec.decimal(ScoreCodec.archiveList(List(1,1,2))),"0.04891591750396615547")
    assertEquals(ScoreCodec.decimal(ScoreCodec.archiveList(Nil)),"0")
    assertEquals(ScoreCodec.archiveClause(Some(-0.3),true).map(ScoreCodec.decimal),Some("0.01639344262295081967"))
    assertEquals(ScoreCodec.archiveClause(Some(1d/61),true).map(ScoreCodec.decimal),Some("0.01639344262295082"))
    assertEquals(ScoreCodec.archiveClause(None,false),None)
    assertEquals(ScoreCodec.readDecimal("0.01639344262295081967"),new Decimal("0.01639344262295081967"))
    assertNotEquals(ScoreCodec.archiveListRanking,ScoreCodec.archiveClauseRanking)
  }
}
