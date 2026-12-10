package ponygirls.retrieval

import java.time.Instant
import RankRequest.SemanticScan
import scala.concurrent.duration.*

/** What the in-memory index alone states; the port's contract runs on it beside PostgreSQL in `retrieval-postgres`. */
class MemoryRetrievalTest extends munit.FunSuite {
  private val provenance=ChunkProvenance("metadata",None,None,None)
  private val start=Instant.parse("2030-01-01T00:00:00Z")
  private def index(namespace: String,rows: MemoryRetrieval.Rows): MemoryRetrieval = new MemoryRetrieval(namespace,None,CandidatePolicy.candidatesPerLeg,None,rows,() => start)
  private def source(id: String,chunks: String*): SourceProjection =
    SourceProjection(id,"version-1",chunks.toList.zipWithIndex.map((text,i) => InputChunk(s"chunk-$i",text,provenance)),Vector.empty,Set("reader"),true,false,None)
  private def query(text: String): RetrievalQuery = RetrievalQuery(Principals.one("reader"),text,RetrievalMode.Lexical,Vector.empty,false,0,100,EpochSeconds.fromInstant(start))

  test("BA: a unit of work that fails leaves the rows as they were; a unit inside another unit of the same rows is refused") {
    val rows=new MemoryRetrieval.Rows; val one=index("one",rows); val two=index("two",rows)
    one.unit(_.put(source("kept","alpha")))
    intercept[IllegalStateException](one.unit { u => u.put(source("lost","alpha")); u.remove("kept"); throw new IllegalStateException("controlled failure") })
    assertEquals(one.unit(_.search(query("alpha"),None)).hits.map(_.id),List("kept"))
    List(one,two).foreach { inner =>
      val refused=intercept[IllegalStateException](one.unit { u => u.put(source("outer","alpha")); inner.unit(_.put(source("inner","alpha"))) })
      assertEquals(refused.getMessage,"memory retrieval invariant: a unit of work inside another")
    }
    List(one,two).foreach(index => assertEquals(index.unit(_.search(query("alpha"),None)).hits.map(_.id),if(index eq one) List("kept") else Nil))
  }
  test("BA: a unit of work that only reads runs alone as any unit and leaves the rows as they were: inside another unit of the same rows it is refused") {
    val rows=new MemoryRetrieval.Rows; val one=index("one",rows); val two=index("two",rows)
    one.unit(_.put(source("kept","alpha")))
    assertEquals(one.read(_.search(query("alpha"),None)).hits.map(_.id),List("kept"))
    assertEquals(one.read(view => (view.visible(query("alpha"),"kept"),view.visible(query("alpha"),"absent"))),(true,false))
    List(one,two).foreach { inner =>
      val refused=intercept[IllegalStateException](one.unit { u => u.put(source("outer","alpha")); inner.read(_.search(query("alpha"),None)) })
      assertEquals(refused.getMessage,"memory retrieval invariant: a unit of work inside another")
      assertEquals(intercept[IllegalStateException](one.read(_ => inner.unit(_.put(source("inner","alpha"))))).getMessage,"memory retrieval invariant: a unit of work inside another")
    }
    // A unit that only reads and fails leaves nothing behind either.
    intercept[IllegalStateException](one.read(_ => throw new IllegalStateException("controlled failure")))
    List(one,two).foreach(index => assertEquals(index.read(_.search(query("alpha"),None)).hits.map(_.id),if(index eq one) List("kept") else Nil))
  }
  test("BA: lexical matching uses English stemming and counts occurrences, not prefixes") {
    val memory=index("words",new MemoryRetrieval.Rows)
    memory.unit(_.put(source("one","Alpha beta-gamma","alpha ALPHA delta")))
    def found(text: String): List[(String,Double)] = memory.unit(_.search(query(text),None)).hits.map(hit => (hit.chunk.text,hit.score))
    assertEquals(found("alpha"),List(("alpha ALPHA delta",2.0)))
    assertEquals(found("GAMMA beta"),List(("Alpha beta-gamma",2.0)))
    assertEquals(found("alphas"),List(("alpha ALPHA delta",2.0)))
    // No implicit prefix; positive items must occur in the same chunk.
    List("alph","alpha epsilon","beta delta").foreach(text => assertEquals(found(text),Nil,text))
    // A text without a word finds nothing; an empty text finds every source by its first chunk, with score 0.
    assertEquals(found("!?"),Nil)
    assertEquals(found(""),List(("Alpha beta-gamma",0.0)))
  }
  test("T2 values: an indexing consent transition during a multi-source count refuses before charge") {
    val field=AttributeKey.parse("tag")
    val value=AttributeValue("shared")
    var enabled=true; var revision=0L; var changeOnRead=false
    val policy=new IndexingAllowance {
      def epoch(owner: String): Long = revision
      def allows(owner: String): Boolean = {
        val observed=enabled
        if(changeOnRead) { enabled=false; revision+=1L; changeOnRead=false }
        observed
      }
    }
    val profile=RetrievalProfile(EmbeddingSpace("fixture","immutable",3,false,"","","cosine"),"metadata")
    val memory=new MemoryRetrieval("values",Some(profile),CandidatePolicy.candidatesPerLeg,Some(policy),new MemoryRetrieval.Rows,() => start)
    memory.unit { u =>
      List("one","two").foreach(id => u.put(source(id).copy(attributes=Vector(ProjectionAttribute(field,value)),owners=Set("owner"))))
      List("one","two").foreach(_ => u.publish(u.claim(30,start).get))
    }
    val requested=ValuesQuery(query("").scope,ValueCorpus.Publications,field,ValueOrder.ByValue,None,None,10,ValuesBudget.Unrestricted)
    assertEquals(memory.read(_.values(requested)),List(ValueCount(value,2L)))
    changeOnRead=true
    val charged=requested.copy(budget=ValuesBudget.Admitted(5.seconds,_ => fail("charged a mixed selection")))
    assertEquals(intercept[RetrievalError](memory.read(_.values(charged))).reason,Some(UnavailableReason.IndexingPolicyChanged))
    assertEquals(memory.read(_.values(requested)),Nil)
  }

  test("T3 completed checks the vector leg before union, while best effort permits a short leg") {
    SemanticScan.Completed.requireComplete(1L,1L,2)
    SemanticScan.Completed.requireComplete(7L,2L,2)
    SemanticScan.BestEffort.requireComplete(7L,1L,2)
    val refused=intercept[RetrievalError](SemanticScan.Completed.requireComplete(7L,1L,2))
    assertEquals((refused.code,refused.reason),("unavailable",Some(UnavailableReason.Incomplete)))
  }

  test("T3 read deadline preserves an early failure and supersedes it at expiry") {
    assertEquals(ReadDeadline.StoreDefault.start().remainingNanos,None)
    var current=100L
    val deadline=new ReadDeadline.Running(current,Some(10L),() => current)
    val failure=RetrievalError("invalid","invalid scope")
    current=109L
    assertEquals(deadline.run("selected"),"selected")
    assertEquals(intercept[RetrievalError](deadline.run(throw failure)),failure)
    val late=intercept[RetrievalError](deadline.run { current=110L; throw failure })
    assertEquals(late.reason,Some(UnavailableReason.DeadlineExceeded))
  }

  test("T4 the public Manifest path serializes policy and index on the same root") {
    import MemoryRetrieval.{ManifestPolicy,OwnerPolicy}
    import java.util.concurrent.{Callable,CountDownLatch,Executors,TimeUnit}
    import ponygirls.retrieval.lexical.LexicalRule
    val rows=new MemoryRetrieval.Rows
    val enabled=ManifestPolicy(OwnerPolicy(true,0L),Map.empty)
    val disabled=ManifestPolicy(OwnerPolicy(false,1L),Map.empty)
    val policy=rows.cell(enabled)
    val memory=MemoryRetrieval.manifest("manifest",None,CandidatePolicy.candidatesPerLeg,rows,() => start,Some(policy))
    val legacy=new IndexingAllowance {
      def allows(owner: String): Boolean = true
      def epoch(owner: String): Long = 0L
    }
    assertEquals(intercept[RetrievalError](new MemoryRetrieval("legacy",None,10,Some(legacy),rows,() => start,RetrievalLayout.Manifest)).code,"config")
    val plan=source("head","alpha")
    val auth=Some(ManifestAuthority("build",None))
    val chunk=plan.chunks.head
    val progress=StageProgress.append(StageProgress.Empty,chunk,None)
    val token=memory.unit { u =>
      val incarnation=u.createIncarnation(plan.id,Incarnation.Initial)(true)
      val owners=Set("owner")
      val root=u.beginDescription(DescriptionSpec(plan.id,incarnation,DescriptionTarget.Install(plan.version,None,owners),"metadata",
        ManifestDescription(Vector.empty,plan.audience,true,false,None),0))
      u.beginStage(StageSpec(plan.id,incarnation,plan.version,None,auth.get,LexicalRule.id,ManifestMode.WordsOnly,1,
        root,owners,None,None,progress.digest,None))(auth)
    }
    assertEquals(memory.unit(_.stagePart(token,StagePart.Chunks(0,Vector(chunk),Vector(None)))(auth)),progress)
    assert(memory.unit(_.sealStage(token,progress,0)(auth)).sealedVersion)
    memory.unit(_.installStage(token)(auth))
    assertEquals(intercept[RetrievalError](memory.indexState(start)).code,"config")
    val writerStarted=new CountDownLatch(1)
    val executor=Executors.newSingleThreadExecutor()
    try {
      val writer=memory.read { read =>
        assert(read.visible(query("alpha"),plan.id))
        val queued=executor.submit(new Callable[Boolean] {
          def call(): Boolean = {
            writerStarted.countDown()
            rows.unit { unit =>
              unit.set(policy,disabled)
              unit.view(memory).visible(query("alpha"),plan.id)
            }
          }
        })
        assert(writerStarted.await(5L,TimeUnit.SECONDS))
        assert(read.visible(query("alpha"),plan.id))
        queued
      }
      assert(!writer.get(5L,TimeUnit.SECONDS))
      assert(!memory.unit(_.visible(query("alpha"),plan.id)))
      rows.unit(_.set(policy,ManifestPolicy(OwnerPolicy(true,2L),Map.empty)))
      assert(memory.read(_.visible(query("alpha"),plan.id)))
    } finally executor.shutdownNow()
  }

}
