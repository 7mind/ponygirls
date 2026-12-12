package ponygirls.retrieval.lexical

class FixtureTest extends munit.FunSuite {
  import LexicalRule.*
  private case class Chunk(source: String, ordinal: Int, id: String, doc: LexDoc)
  private def chunks(source: String, rows: (String,String)*)=rows.toVector.zipWithIndex.map { case ((id,body),i) => Chunk(source,i,id,analyze(Vector(body))) }
  private val sources=chunks("A","z"->"Red fox runs runs","a"->"red fox")++chunks("B","x"->"fox red running")++
    chunks("C","x"->"red the fox")++chunks("D","x"->"blue fox")++chunks("E","x"->"the!")++chunks("F","z"->"red","a"->"fox")++
    chunks("H","x"->"red red fox")++chunks("J")
  private def rank(query: String, corpus: Vector[Chunk]) = {
    val plan=compileWeb(query)
    corpus.filterNot(_.source=="H").flatMap(c => evaluate(plan,c.doc).map(c -> _)).groupBy(_._1.source).values
      .map(_.minBy((c,n) => (-n,c.ordinal))).toVector.sortBy((c,n) => (-n,SourceSortKey.ordinary(c.source)))
      .map((c,n) => s"${c.source}/${c.id}:$n")
  }
  private val examples=List(
    "red fox" -> "A/z:2 B/x:2 C/x:2", "runs running run" -> "A/z:2 B/x:1", "\"red fox\"" -> "A/z:2",
    "\"red the fox\"" -> "C/x:2", "\"red fox\" oR blue" -> "A/z:2 D/x:1", "fox -red" -> "D/x:1 F/a:1",
    "-fox" -> "E/x:0 F/z:0", "red or fox run" -> "A/z:3 B/x:2 C/x:1 F/z:1", "" -> "A/z:0 B/x:0 C/x:0 D/x:0 E/x:0 F/z:0",
    " " -> "", "!!!" -> "", "the" -> "", "-the" -> "", "or" -> "", "\"\"" -> "")
  examples.foreach { (q,expected) => test(s"reference lexical page for [$q]") { assertEquals(rank(q,sources).mkString(" "),expected) } }
  test("counts are independent of page and hidden/chunkless sources") {
    val ranked=rank("red fox",sources)
    assertEquals((ranked.length,ranked.slice(1,2),ranked.drop(3)),(3,Vector("B/x:2"),Vector.empty[String]))
  }
  test("one long term, one NUL separator, and one credit per occurrence in overlapping phrase witnesses") {
    val long="界"*1500
    assertEquals(rank(long,chunks("A","z"->s"$long $long")++chunks("B","x"->(long.dropRight(1)+"橋"))),Vector("A/z:2"))
    assertEquals(rank("café42 橋",chunks("A","z"->"CAFÉ42\u0000橋")++chunks("B","x"->"cafe42 橋")),Vector("A/z:2"))
    assertEquals(rank("\"fox fox\"",chunks("A","z"->"fox fox fox")++chunks("B","x"->"fox")),Vector("A/z:3"))
  }

  // One chunk per source, already scoped. Distances are exact and fixed independently of the lexical calculation.
  private def hybrid(q: String, policy: WordCandidates, docs: Vector[(String,String,Int)], excluded: Vector[TermPlan]) = {
    val plan=compileWeb(q)
    val corpus=docs.map((id,text,dist) => (id,analyze(Vector(text)),dist))
    val vector=corpus.minBy((id,_,dist) => (dist,SourceSortKey.ordinary(id)))._1
    val lexical=policy.hybrid(plan,corpus.iterator.flatMap((id,d,_) => evaluate(plan,d).map(n => PieceMatch(SourceSortKey.ordinary(id),0,id,n))),1,false)
    val union=corpus.filter((id,_,_) => id==vector || lexical.exists(_.pieceId==id))
    val kept=applyExcluded(union,excluded)(_._2).map((id,d,dist) => (id,evaluate(plan,d).getOrElse(0L),dist))
    val vr=kept.sortBy((id,_,dist) => (dist,SourceSortKey.ordinary(id))).map(_._1)
    val lr=kept.sortBy((id,n,_) => (-n,SourceSortKey.ordinary(id))).map(_._1)
    kept.map { (id,n,_) => id -> ((if(n>0) 1d/(61+lr.indexOf(id)) else 0d)+1d/(61+vr.indexOf(id))) }.sortBy((id,s) => (-s,SourceSortKey.ordinary(id)))
  }
  test("hybrid positive and zero matches are different: one-word window; no vector veto from typed minus") {
    val corpus=Vector(("A","blue",0),("B","running",1)); val all=WordCandidates.AllMatches
    assertEquals(hybrid("runs",all,corpus,Vector.empty),Vector("B"->(1d/61+1d/62),"A"->(1d/61)))
    for(q <- List("-blue","!!!","")) assertEquals(hybrid(q,all,corpus,Vector.empty),Vector("A"->(1d/61)))
    assertEquals(rank("-blue",chunks("A","z"->"blue")++chunks("B","x"->"running")),Vector("B/x:0"))
    assertEquals(hybrid("-blue",WordCandidates.BoundedPieces,corpus,Vector.empty),Vector("A"->(1d/61),"B"->(1d/62)))
  }
  test("archive exclusions remove candidates after both windows, before either rank; stop-only exclusions never veto") {
    val docs=Vector(("A","copper tunnel",0),("B","copper",1),("C","copper",2)); val p=WordCandidates.BoundedPieces
    val both=Vector("B"->(1d/61+1d/62),"A"->(1d/61))
    assertEquals(hybrid("copper -tunnel",p,docs,Vector.empty),both)
    assertEquals(hybrid("copper -tunnel",p,docs,Vector(compileTerm(Vector("the")))),both)
    val ex=Vector(compileTerm(Vector("tunnel")))
    assertEquals(hybrid("copper -tunnel",p,docs,ex),Vector("B"->(2d/61)))
    assert(metadataExcluded(docs.map(x => analyze(Vector(x._2))),ex))
    assert(!metadataExcluded(Vector(analyze(Vector("copper"))),ex))
  }
  test("equal vector distances are cut by source key before the one-row window") {
    val docs=Vector(("aa","blue",1),("a","red",1))
    assertEquals(hybrid("",WordCandidates.AllMatches,docs,Vector.empty),Vector("a"->(1d/61)))
  }
  test("lexical evaluates the supplied version, not its predecessor or replacement") {
    val all=WordCandidates.AllMatches
    assertEquals(rank("run",chunks("A","z"->"blue")),Vector.empty)
    assertEquals(hybrid("run",all,Vector(("A","runs",0)),Vector.empty),Vector("A"->(2d/61)))
    assertEquals(hybrid("run",all,Vector(("A","blue",0)),Vector.empty),Vector("A"->(1d/61)))
    assertEquals(rank("fox",Vector.empty),Vector.empty); assertEquals(rank("fox",chunks("A","z"->"fox fox")),Vector("A/z:2"))
  }
}
