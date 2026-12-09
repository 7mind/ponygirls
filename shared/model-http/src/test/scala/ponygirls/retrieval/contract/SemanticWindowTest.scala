package ponygirls.retrieval.contract

import ponygirls.retrieval.*
import java.time.Instant

/** The semantic leg's window of sources by their best chunk, stated against the port and run on every implementation. */
abstract class SemanticWindowTest extends BackendSuite {
  import ControlledFixtures.*
  protected def chunksPerCandidate: Int
  protected def profileOf(dimensions: Int): RetrievalProfile = RetrievalProfile(EmbeddingSpace("controlled-window","immutable-v1",dimensions,false,"","","cosine"),"controlled-metadata-v1")
  /** Unit vector along axis 0, leaning by the given offsets. */
  protected def lean(dimensions: Int,offsets: (Int,Double)*): List[Double] = {
    val values=List.tabulate(dimensions)(i => (if(i==0) 1.0 else 0.0)+offsets.collect { case (`i`,offset) => offset }.sum)
    val norm=math.sqrt(values.map(x => x*x).sum)
    values.map(_/norm)
  }
  protected def sourceWith(id: String,chunks: Int): SourceProjection = source(id,"alpha",Set("reader")).copy(chunks=List.tabulate(chunks)(i => InputChunk(s"chunk-$i",s"alpha $i",provenance)))
  protected def publish(index: IndexUnderTest,sources: Seq[SourceProjection])(vectors: WorkClaim => List[List[Double]]): Unit = {
    sources.foreach(index.put)
    index.unit { u => Iterator.continually(u.claim(60,Instant.now())).takeWhile(_.nonEmpty).flatten.foreach { work => u.accept(work,0,vectors(work)); u.publish(work) } }
  }
  protected def semantic(index: IndexUnderTest,vector: List[Double]): RetrievalPage =
    index.unit(_.search(query(RetrievalMode.Semantic).copy(limit=CandidatePolicy.candidatesPerLeg),Some(vector)))
  /** The indexes the window case reads its rows through: every way the implementation has to rank them. */
  protected def readers(f: IndexFixture,vector: List[Double]): List[IndexUnderTest] = List(f.index)
  /** The published sources by their best chunk's distance from `vector`, where an implementation can rank them beside the port. */
  protected def ranking(f: IndexFixture,vector: List[Double]): Option[List[String]]
  test("ANN-3: the window counts sources, so a few sources' near chunks do not crowd out the next") {
    val dimensions=4; val window=4
    val f=fixture(Some(profileOf(dimensions)),window)
    // window-1 sources with more chunks than the window, all nearer than the target; together with the target's chunk they
    // still fit an approximate scan's window*chunksPerCandidate chunks.
    val crowdChunks=(window*chunksPerCandidate-1)/(window-1)
    assert((window-1)*crowdChunks>window)
    publish(f.index,(0 until window-1).map(i => sourceWith(s"crowd-$i",crowdChunks)))(w => List.tabulate(w.chunks.size)(k => lean(dimensions,1 -> 0.01*(w.sourceId.last.asDigit*crowdChunks+k+1))))
    publish(f.index,List(sourceWith("target",1),sourceWith("far",1)))(w => List(lean(dimensions,1 -> (if(w.sourceId=="target") 0.01*((window-1)*crowdChunks+1) else 0.5))))
    val vector=lean(dimensions)
    val exact=(0 until window-1).map(i => s"crowd-$i").toList++List("target","far")
    ranking(f,vector).foreach(assertEquals(_,exact))
    readers(f,vector).foreach { index =>
      val page=semantic(index,vector)
      assertEquals(page.hits.map(_.id),exact.take(window)); assertEquals(page.total,window.toLong)
    }
  }
}
