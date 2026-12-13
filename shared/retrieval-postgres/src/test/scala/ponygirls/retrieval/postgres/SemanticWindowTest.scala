package ponygirls.retrieval.postgres

import ponygirls.retrieval.*
import ponygirls.retrieval.contract.*

class MemorySemanticWindowTest extends SemanticWindowTest with OnMemory {
  protected def chunksPerCandidate: Int = 4
  // The in-memory index ranks through the port only.
  protected def ranking(f: IndexFixture,vector: List[Double]): Option[List[String]] = None
}
/** Beside the dual case, what only PostgreSQL has: the HNSW index above `exactScanChunks` published chunks as a second
  * reader of that case, the count that selects it, and PostgreSQL's own ranking of nearly equal distances. Each case
  * has its own dimension count: an HNSW index is partial per dimension count and shared by every namespace of the
  * database. */
class PostgresSemanticWindowTest extends SemanticWindowTest with OnPostgres {
  protected def chunksPerCandidate: Int = PostgresCandidatePolicy.annChunksPerCandidate
  import ControlledFixtures.*
  /** Oracle: every published source by its best chunk's cosine distance. */
  private def exactRanking(namespace: String,vector: List[Double]): List[String] = PostgresBackend.tx { c =>
    Jdbc.rows(c,"SELECT source_id FROM pony_retrieval_chunks WHERE namespace=? GROUP BY source_id ORDER BY min(embedding <=> ?::vector),source_id",Jdbc.key(namespace),vector.mkString("[",",","]"))(r => Jdbc.unkey(r.getString(1)))
  }
  private def hnsw(namespace: String,profile: Option[RetrievalProfile],window: Int): PostgresRetrieval = {
    PostgresBackend.tx(c => DirectAnnReadFixture.ensureReady(c,profile.get.space.dimensions))
    new PostgresRetrieval(namespace,profile,window,0)
  }
  // The planner takes the HNSW scan for a namespace that is most of its table (one service per database, as in production);
  // in this shared test database a bitmap scan + sort can cost less, so sorts are discouraged.
  private def preferIndex(c: java.sql.Connection): Unit = Jdbc.exec(c,"SET LOCAL enable_sort = off")
  private def reading(index: PostgresRetrieval): IndexUnderTest = new IndexUnderTest(PostgresBackend.store(index,preferIndex))
  private def usesHnsw(index: PostgresRetrieval,vector: List[Double]): Boolean = PostgresBackend.tx { c =>
    preferIndex(c)
    val compiled=index.plan(c,query(RetrievalMode.Semantic),Some(vector))
    CandidateSql.configureStatements.foreach(Jdbc.exec(c,_))
    DirectAnnReadFixture.walked(DirectAnnReadFixture.explain(c,compiled),index.profile.get.space.dimensions)
  }
  protected def ranking(f: IndexFixture,vector: List[Double]): Option[List[String]] = Some(exactRanking(f.namespace,vector))
  /** ANN-3 on both sides of the threshold: the fixture's index below it, and the HNSW index. */
  override protected def readers(f: IndexFixture,vector: List[Double]): List[IndexUnderTest] = {
    val approximate=hnsw(f.namespace,f.profile,f.candidatesPerLeg)
    assert(usesHnsw(approximate,vector))
    List(f.index,reading(approximate))
  }

  test("ANN-1: half of the chunks share one vector; below the threshold semantic ranks like the exact scan, which ranks each late target first") {
    val dimensions=8
    val f=new PgFixture(Some(profileOf(dimensions)))
    // 400 identical rows: 40 HNSW elements (10 heap rows each) fill each other's 32-slot neighbour lists, so no edge leaves them.
    publish(f.store,(0 until 4).map(i => sourceWith(s"duplicate-$i",100)))(w => List.fill(w.chunks.size)(lean(dimensions)))
    // 400 distinct vectors leaning along axes 5 and 6: nearer to the duplicates than to any target.
    publish(f.store,(0 until 4).map(i => sourceWith(s"distinct-$i",100))) { w =>
      val i=w.sourceId.last.asDigit
      List.tabulate(w.chunks.size) { k => val angle=2*math.Pi*(i*100+k)/400; lean(dimensions,5 -> 0.3*math.cos(angle),6 -> 0.3*math.sin(angle)) }
    }
    // Each target leans along its own axis (±1..±4): nearer to the duplicates than to another target.
    val targets=(0 until 8).map(j => s"target-$j" -> lean(dimensions,(1+j/2) -> (if(j%2==0) 0.15 else -0.15)))
    publish(f.store,targets.map((id,_) => sourceWith(id,1)))(w => List(targets.toMap.apply(w.sourceId)))
    val approximate=reading(hnsw(f.index.namespace,f.profile,CandidatePolicy.candidatesPerLeg))
    val ranked=targets.map { (id,vector) =>
      val exact=exactRanking(f.index.namespace,vector)
      assertEquals(exact.head,id)
      (id,exact,semantic(reading(f.index),vector).hits.map(_.id),semantic(approximate,vector).hits.map(_.id))
    }
    assertEquals(ranked.map(_._3),ranked.map(_._2))
    // Diagnostic only, not asserted: through the HNSW index a target is reached only if it drew an upper layer (p ~ 1/16
    // each, an internal of pgvector 0.8), so the index usually loses most targets of this corpus.
    val lost=ranked.collect { case (id,_,_,viaIndex) if !viaIndex.headOption.contains(id) => id }
    println(s"ANN-1 diagnostic: the HNSW index does not rank ${lost.size}/${targets.size} targets first")
  }
  test("ordinary exact pages have the planted target, duplicate tie page and complete counts for every axis") {
    import DirectAnnFixture.Window
    DirectAnnFixture.withLinked { s =>
      val index=s.reader(Window.namespace,Window.profile,SemanticScan.Exact)
      Window.answers.foreach { a =>
        val page=s.tx(c => index.search(c,a.query,Some(a.vector)))
        assertEquals(page.hits.map(h => h.id -> h.chunk.id),a.hits)
        assertEquals((page.total,page.pending,page.countScope,page.rankingLimit),(a.total,a.pending,CountScope.CandidateWindow,Some(a.limit)))
      }
    }
  }
  test("ANN retrieval reranks returned chunks at original precision before either source cut") {
    val f=new PgFixture(Some(profile),1,0) // force the approximate branch; all three chunks fit the four-row fetch
    f.tx(c => DirectAnnReadFixture.ensureReady(c,profile.space.dimensions))
    def leaning(y: Double)=List(1.0,y,0.0)
    publish(f.store,List(sourceWith("A",2)))(_ => List(leaning(1.0001),leaning(1.0)))
    def winners=List(RetrievalMode.Semantic,RetrievalMode.Hybrid).map { mode =>
      f.store.search(query(mode).copy(text="")).hits.map(h => h.id -> h.chunk.id)
    }
    // The normalized halfvecs tie, but ordinal one is closer. A subsequent, still closer source sorts later by id.
    assertEquals(winners,List.fill(2)(List("A" -> "chunk-1")))
    publish(f.store,List(sourceWith("B",1)))(_ => List(leaning(0.9999)))
    assertEquals(winners,List.fill(2)(List("B" -> "chunk-0")))
  }
  test("ANN-2: the exact scan holds up to and including the threshold; one more published chunk selects the HNSW index") {
    val dimensions=5; val threshold=3
    val f=new PgFixture(Some(profileOf(dimensions)),CandidatePolicy.candidatesPerLeg,threshold)
    publish(f.store,List(sourceWith("first",2),sourceWith("second",1)))(w => List.tabulate(w.chunks.size)(k => lean(dimensions,1 -> 0.1*(k+1))))
    f.store.put(sourceWith("unpublished",1))
    assert(!usesHnsw(f.index,lean(dimensions)),"exact scan expected at the threshold; head chunks are not published chunks")
    f.tx(c => DirectAnnReadFixture.ensureReady(c,dimensions))
    assert(!usesHnsw(f.index,lean(dimensions)),"a Ready index does not change the inclusive exact threshold")
    publish(f.store,Nil)(_ => List(lean(dimensions,2 -> 0.1)))
    assert(usesHnsw(f.index,lean(dimensions)),"HNSW index expected above the threshold")
  }
}
