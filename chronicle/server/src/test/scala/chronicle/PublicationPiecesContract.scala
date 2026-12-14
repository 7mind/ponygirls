package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.duration.*

private[chronicle] object PublicationPiecesContract {
  trait Fixture {
    def archive: SessionArchive & SessionReads
    def read[A](work: PublicationPieces => A): A
    /** Refuse the switch after P3 commits, without ending the claim. */
    def stop(claim: Claim,rows: ProblemRows): Boolean
    def sweep(): Unit
    def legacy(plan: PublicationPieces.Plan): Vector[PublicationPieces.Piece]
    /** A damaged store: one absent vector and one stored zero, restored after the read. */
    def damaged[A](absent: UUID,zero: UUID)(work: PublicationPieces => A): A
  }
  trait Backend {
    def forms: List[SpaceForm]
    def use(config: Config,form: SpaceForm)(work: Fixture => Unit): Unit
  }

  /** A real publication by the archive, for the adapter-specific read boundary cases. */
  def publishOne(archive: SessionArchive & SessionReads,config: Config,vector: List[Double]): (PublicationPieces.Target.Published,Chunk) = {
    val owner="a"
    val text="one publication piece"
    val message=PublicationFixtures.message("m0",0,text)
    val receipt=archive.ingest(owner,PublicationFixtures.request(List(message)))
    val claim=archive.claim(Set(config.profile),ClaimScope.Owner(owner),Worker.Leases.production.lease.toSeconds.toInt).get
    val chunk=Chunk(UUID.randomUUID(),receipt.sessionId,text,"one piece",List("one"),List(Span(message.id,0,text.length)),0.0)
    Check(archive.publish(claim,List(IndexedChunk(chunk,vector))),"test","fixture publication did not switch")
    (PublicationPieces.Target.Published(receipt.sessionId,archive.session(owner,receipt.sessionId).view.generationId.get),chunk)
  }
}

abstract class PublicationPiecesContract(backend: PublicationPiecesContract.Backend) extends munit.FunSuite {
  import PublicationPieces.*
  import PublicationPiecesContract.{Fixture as StoreFixture}
  import PublicationFixtures.{message,request}
  import ProblemPassages.{Decision,Part,Point,maximumWindowFragments as windowSize}

  override val munitTimeout=2.minutes
  private val owner="a"
  private val offered=List(0.123456789,-0.037349818,0.876543211)
  private val different=List(0.995412341,0.765321821,0.341294232)
  private def bits(vector: Seq[Double]): VectorBits = VectorBits.Piece(vector.iterator.map(value => java.lang.Float.floatToRawIntBits(value.toFloat)).toVector)
  private val firstHalves=VectorBits.Text(Vector(0x3076.toShort,0xa965.toShort,0x3bea.toShort))
  private def config: Config = {
    val base=Fixtures.config()
    base.copy(indexing=base.indexing.copy(incrementalPublication=true,metadataHorizonWindows=2))
  }
  private val onePerMessage=new PublicationFixtures.Scripted
  private def run(f: StoreFixture,config: Config,annotator: ProblemPassageAnnotator,vector: List[Double])(inspect: (Claim,ProblemRows,Vector[(CheckpointKey,Int)]) => Boolean): Unit = {
    val outcome=new AtomicReference[Either[Throwable,Boolean]]()
    val embeddingWrites=new ConcurrentLinkedQueue[(CheckpointKey,Int)]
    val capture=new ForwardingArchive(f.archive) {
      override def checkpoint(claim: Claim,key: CheckpointKey,value: io.circe.Json): Unit = {
        super.checkpoint(claim,key,value)
        if(key.stage==IndexingStage.Embedding) embeddingWrites.add((key,CheckpointJson.vectors(value).size))
      }
      override def publishProblems(claim: Claim,rows: ProblemRows): Boolean = {
        assert(outcome.get()==null,"unexpected second publication")
        import scala.jdk.CollectionConverters.*
        val result=try Right(inspect(claim,rows,embeddingWrites.iterator.asScala.toVector)) catch { case error: Throwable => Left(error) }
        outcome.set(result)
        result.fold(throw _,identity)
      }
    }
    val embedder=new Embedder {
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.pure(List.fill(text.size)(vector))
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("publication queried vectors"))
    }
    val processed=ModelFixtures.worker(capture,annotator,embedder,config,new WorkerLog().logger).once.unsafeRunSync()
    assert(processed)
    val result=Option(outcome.get()).getOrElse(fail("the worker did not reach publication"))
    result.left.foreach(throw _)
  }
  private def page(f: StoreFixture,plan: Plan,size: Int,selection: Selection): Vector[Piece] =
    (0 until plan.count by size).iterator.flatMap(first => f.read(_.pieces(plan,first,size,selection))).toVector
  private def tags(f: StoreFixture,plan: Plan): Vector[String] = tags(f,plan,1)
  private def tags(f: StoreFixture,plan: Plan,size: Int): Vector[String] = {
    val out=Vector.newBuilder[String]
    var after=Option.empty[String]
    var more=true
    while(more) {
      val next=f.read(_.tags(plan,after,size))
      assert(next.tags.size<=size)
      next.next.foreach(key => assert(after.forall(TextOrder.codePoints.lt(_,key)),"tag pages must advance"))
      out++=next.tags; after=next.next; more=after.nonEmpty
    }
    out.result()
  }
  private def stale(work: => Any): Unit = assertEquals(intercept[DomainError](work).code,"stale-publication")
  private def switched(f: StoreFixture,claim: Claim,rows: ProblemRows,staged: Plan,expected: Vector[Piece],generated: Vector[String]): Plan = {
    assert(f.archive.publishProblems(claim,rows))
    val view=f.archive.session(owner,claim.sessionId).view
    assertEquals(view,ContentView(claim.revision,Some(staged.publication.generation)))
    val installed=f.read(_.plan(Target.Published(claim.sessionId,staged.publication.generation)))
    assertEquals((installed.publication,installed.parent,installed.count,installed.ranges),(staged.publication,staged.parent,staged.count,staged.ranges))
    assertEquals(page(f,installed,11,Selection.Whole),expected)
    assertEquals(f.legacy(installed),expected)
    val legacyChunks=(0 until installed.count by 23).iterator.flatMap { first =>
      f.archive.pageChunks(owner,claim.sessionId,first,23,Some(view)).chunks
    }.toVector
    assertEquals(legacyChunks,expected.map(_.value.chunk))
    assertEquals(tags(f,installed),generated)
    stale(f.read(_.recheck(staged)))
    installed
  }
  private def staged(f: StoreFixture,claim: Claim,rows: ProblemRows): Plan = {
    assert(!f.stop(claim,rows),"switch must not have happened")
    val plan=f.read(_.plan(candidate(claim)))
    assertEquals(plan.publication.revision,claim.revision)
    plan
  }

  for(form <- backend.forms) {
    test(s"$form: roots, bounded pages, zero pieces, and exact stored vectors across one owner’s separate sessions") {
      val c=config
      backend.use(c,form) { f =>
        val shared="a text offered two directions"
        val values=(0 until 9).map(i => message(s"n$i-tag${i%3}",i,if(i==0) shared else s"piece $i")).toList
        val first=f.archive.ingest(owner,request(values))
        run(f,c,onePerMessage,offered) { (claim,rows,_) =>
          assertEquals(claim.sessionId,first.sessionId)
          val plan=staged(f,claim,rows)
          assertEquals(plan.ranges,Vector(Range(0,values.size,RangeKind.Fresh)))
          assertEquals(plan.publication.lineage,Some(SessionProjection.LineagePin(plan.publication.generation,0)))
          val expected=page(f,plan,2,Selection.Whole)
          assertEquals(expected.map(_.slot),values.indices.toVector)
          assertEquals(expected.map(_.id).distinct.size,values.size)
          assertEquals(page(f,plan,4,Selection.Whole),expected)
          assertEquals(page(f,plan,3,Selection.Fresh),expected)
          val want=if(form==SpaceForm.Piece) bits(offered) else firstHalves
          assert(expected.forall(_.vector==want),s"stored bits: ${expected.head.vector}")
          val generated=Vector("tag0","tag1","tag2")
          assertEquals(tags(f,plan),generated)
          switched(f,claim,rows,plan,expected,generated)
          true
        }
        val second=f.archive.ingest(owner,request(List(message("n0-other",0,shared))))
        assertNotEquals(first.sessionId,second.sessionId)
        run(f,c,onePerMessage,different) { (claim,rows,_) =>
          val plan=staged(f,claim,rows)
          val expected=page(f,plan,2,Selection.Whole)
          assertEquals(expected.map(_.vector),Vector(if(form==SpaceForm.Piece) bits(different) else firstHalves))
          switched(f,claim,rows,plan,expected,Vector("other"))
          true
        }
        f.archive.ingest(owner,request(List(message("c0",0,"all Context"))))
        run(f,c,onePerMessage,offered) { (claim,rows,_) =>
          val plan=staged(f,claim,rows)
          assertEquals((plan.count,plan.ranges),(0,Vector.empty))
          assertEquals(f.read(_.pieces(plan,0,2,Selection.Whole)),Vector.empty)
          assertEquals(f.read(_.facts(plan)),Facts(0,0,0,0))
          switched(f,claim,rows,plan,Vector.empty,Vector.empty)
          true
        }
      }
    }
  }

  test("incremental windows on both sides of a rewrite keep parent slots; inserting in the fresh tail; three versions") {
    val c=config
    backend.use(c,SpaceForm.Piece) { f =>
      // Horizon 2: the old tail gave window 1 and 2 their old metadata. In v2, window 3 changes window 1's
      // metadata, whereas window 4 restores window 2's. In v3 window 4 is full and rewrites both 2 and 3.
      val annotate=new ScriptedAnnotator {
        def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[Decision] = IO {
          val index=window.fragments.head.messagePosition/windowSize
          val full=window.fragments.size==windowSize
          val label=if(index<=2) "base" else if(index==3 && full) "new" else if(index<=4 && !(index==4 && full)) "old" else "third"
          Decision(window.fragments.indices.toVector.flatMap { i =>
            val begin=Point(i,0); val end=Point(i+1,0)
            if(index==3 && full && i==0) Vector(Part(begin,Point(i,1),true,label,List(label)),Part(Point(i,1),end,true,label,List(label)))
            else Vector(Part(begin,end,previous.nonEmpty || i>0,label,List(label)))
          })
        }
      }
      val base=request(PublicationFixtures.dense(3*windowSize+3))
      var previous=Option.empty[(Plan,Vector[Piece])]
      for((count,revision) <- List((3*windowSize+3,1),(4*windowSize+3,2),(5*windowSize+3,3))) {
        val add=if(revision==1) base else request(PublicationFixtures.dense(count),Some(base.source),revision-1)
        f.archive.ingest(owner,add)
        run(f,c,annotate,offered) { (claim,rows,_) =>
          val plan=staged(f,claim,rows)
          val whole=page(f,plan,19,Selection.Whole)
          val fresh=page(f,plan,13,Selection.Fresh)
          val expected=revision match {
            case 1 => Vector(Range(0,count,RangeKind.Fresh))
            case 2 => Vector(Range(0,windowSize,RangeKind.Inherited),Range(windowSize,windowSize,RangeKind.Fresh),
              Range(2*windowSize,windowSize,RangeKind.Inherited),Range(3*windowSize,count+1-3*windowSize,RangeKind.Fresh))
            case 3 => Vector(Range(0,2*windowSize,RangeKind.Inherited),Range(2*windowSize,count+1-2*windowSize,RangeKind.Fresh))
          }
          assertEquals(plan.parent,previous.map(_._1.publication))
          assertEquals(plan.ranges,expected)
          assertEquals(whole.map(_.slot),Vector.range(0,plan.count))
          assertEquals(fresh.map(_.slot),expected.filter(_.kind==RangeKind.Fresh).flatMap(r => r.first until r.end))
          val old=previous.map(_._2).getOrElse(Vector.empty)
          assertEquals(whole,(fresh++expected.filter(_.kind==RangeKind.Inherited).flatMap(r => old.slice(r.first,r.end))).sortBy(_.slot))
          if(revision==2) {
            assertEquals(whole(3*windowSize+2).value.chunk.text,old(3*windowSize+1).value.chunk.text,"tail insertion shifts the following fresh piece")
            assertNotEquals(whole(3*windowSize+2).id,old(3*windowSize+1).id)
          }
          val generated=revision match { case 1 => Vector("base","old"); case 2 => Vector("base","new","old"); case 3 => Vector("base","new","third") }
          if(revision==3)
            assertEquals(f.read(_.tags(plan,Some("new"),1)),TagPage(Vector.empty,Some("old")),"a removed key advances the cursor, not the result")
          assertEquals(tags(f,plan),generated)
          val installed=switched(f,claim,rows,plan,whole,generated)
          previous.foreach((old,_) => stale(f.read(_.pieces(old,0,1,Selection.Whole))))
          previous=Some((installed,whole))
          true
        }
      }
    }
  }

  test("incremental tag pages advance when every delta overlaps a parent tag") {
    val c=config
    backend.use(c,SpaceForm.Piece) { f =>
      val distinct=2*windowSize+3
      def label(position: Int): String = f"tag${position%distinct}%04d"
      def messages(count: Int): List[Message] = List.tabulate(count)(i => message(s"n$i-${label(i)}",i,s"piece $i"))
      val first=request(messages(distinct))
      f.archive.ingest(owner,first)
      run(f,c,onePerMessage,offered)((claim,rows,_) => f.archive.publishProblems(claim,rows))
      f.archive.ingest(owner,request(messages(2*distinct),Some(first.source),1))
      run(f,c,onePerMessage,offered) { (claim,rows,_) =>
        val plan=staged(f,claim,rows)
        assert(plan.parent.nonEmpty)
        // Every one of the parent's distinct tags acquires a piece; the append introduces no new key.
        val expected=Vector.tabulate(distinct)(label)
        assertEquals(f.read(_.tags(plan,None,1)),TagPage(expected.take(1),expected.headOption))
        assertEquals(tags(f,plan,7),expected)
        assert(f.archive.publishProblems(claim,rows))
        true
      }
    }
  }

  test("a page token refuses phase-W invalidation, a fully rewritten stage of the same run, and abandonment") {
    val c=config
    backend.use(c,SpaceForm.Piece) { f =>
      f.archive.ingest(owner,request(PublicationFixtures.passages(5)))
      run(f,c,onePerMessage,offered) { (claim,rows,embeddings) =>
        val old=staged(f,claim,rows)
        assertEquals(f.read(_.pieces(old,0,1,Selection.Whole)).size,1)
        assert(embeddings.nonEmpty && embeddings.forall(_._1.window==0))
        assertEquals(f.archive.discardCheckpoints(claim,IndexingStage.Embedding,0),embeddings.size)
        stale(f.read(_.pieces(old,1,1,Selection.Whole)))
        embeddings.foreach { (key,count) => f.archive.checkpoint(claim,key,CheckpointJson.vectors(List.fill(count)(different))) }
        val next=staged(f,claim,rows)
        assertEquals(next.publication,old.publication)
        stale(f.read(_.pieces(old,1,1,Selection.Whole)))
        assertEquals(f.read(_.pieces(next,0,1,Selection.Whole)).head.vector,bits(different))
        f.archive.fail(claim,IndexingBudget.exceededCode)
        f.sweep()
        stale(f.read(_.pieces(next,1,1,Selection.Whole)))
        false
      }
    }
  }

  private val damageCase="facts distinguish absent from a stored zero and measure an oversized UTF-8 encoded piece"
  for(form <- backend.forms) test(if(form==SpaceForm.Text) damageCase else s"$form: $damageCase") {
    val c=config
    backend.use(c,form) { f =>
      val text="界"*(ProblemPassages.maximumFragmentBytes/3)
      f.archive.ingest(owner,request(List(message("n0-large",0,text),message("n1-absent",1,"missing reference"),message("n2-zero",2,"stored zero"))))
      run(f,c,onePerMessage,offered) { (claim,rows,_) =>
        val plan=staged(f,claim,rows)
        val expected=page(f,plan,2,Selection.Whole)
        f.damaged(expected(1).id,expected(2).id) { reader =>
          val read=Vector.tabulate(plan.count)(slot => reader.pieces(plan,slot,1,Selection.Whole).head)
          val (intact,zero)=form match {
            case SpaceForm.Text => (firstHalves,VectorBits.Text(Vector.fill(3)(0.toShort)))
            case SpaceForm.Piece => (bits(offered),VectorBits.Piece(Vector.fill(3)(0)))
          }
          assertEquals(read.map(_.vector),Vector(intact,VectorBits.Absent,zero))
          val facts=reader.facts(plan)
          assert(facts.largestPieceBytes>ProblemPassages.maximumFragmentBytes)
          assertEquals(facts,Facts(read.head.encodedBytes,1,0,1))
        }
        switched(f,claim,rows,plan,expected,Vector("absent","large","zero"))
        true
      }
    }
  }
}
