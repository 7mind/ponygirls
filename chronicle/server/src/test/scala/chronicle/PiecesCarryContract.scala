package chronicle

import chronicle.api.{Chunk,ContentView,Span}
import io.circe.Json
import java.lang.reflect.{InvocationTargetException,Proxy}
import java.util.UUID
import scala.collection.mutable.ArrayBuffer
import scala.concurrent.duration.*
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule

private[chronicle] object PiecesCarryFixture {
  import PiecesPreparationJournal.*

  final case class Append(first: Int,count: Int,parentFirst: Option[Int])
  final class Trace(slots: Int) {
    var plan: Option[PublicationPieces.Plan] = None
    val parts=ArrayBuffer.empty[Append]
    val legacy=ArrayBuffer.empty[(Int,Int,PublicationPieces.Selection)]
    val begins=ArrayBuffer.empty[StageSpec]
    var journal: Attempt => Attempt = identity
    var sample: (Int,Int,() => Vector[ManifestPiece]) => Vector[ManifestPiece] = (_,_,read) => read()
    var part: (Append,() => StageProgress) => StageProgress = (_,write) => write()
    var status: (StageToken,() => StageStatus) => StageStatus = (_,read) => read()
    var before: () => Unit = () => ()
    var beforeDescription: () => Unit = () => ()
    var refused: () => Unit = () => ()
    var committed: () => Unit = () => ()
    var beforeRead: () => Unit = () => ()
    var readCommitted: () => Unit = () => ()
    var readRefused: () => Unit = () => ()
    val sealRequests=ArrayBuffer.empty[(StageToken,Int)]
    def seals: Int = sealRequests.size
    var sealedVersion=false
    var units=0
    private def proxy[A](cls: Class[A],real: A)(handle: (String,Array[AnyRef],() => AnyRef) => AnyRef): A =
      cls.cast(Proxy.newProxyInstance(cls.getClassLoader,Array(cls),( _,method,args) => handle(method.getName,args,() =>
        try method.invoke(real,Option(args).getOrElse(Array.empty[AnyRef])*) catch { case e: InvocationTargetException => throw e.getCause })))

    private def traced(original: PublicationPieces): PublicationPieces = new PublicationPieces {
      import PublicationPieces.*
      def plan(target: Target): Plan = { val p=original.plan(target); Trace.this.plan=Some(p); p }
      def vectorForm(p: Plan): ManifestVectorForm = original.vectorForm(p)
      def recheck(p: Plan): Unit = original.recheck(p)
      def pieces(p: Plan,first: Int,limit: Int,selection: Selection): Vector[Piece] = {
        legacy+=((first,limit,selection)); original.pieces(p,first,limit,selection)
      }
      def tags(p: Plan,after: Option[String],limit: Int): TagPage = original.tags(p,after,limit)
      def facts(p: Plan): Facts = original.facts(p)
    }

    def lane(real: PiecesPreparation.CandidateLane): PiecesPreparation.CandidateLane = new PiecesPreparation.CandidateLane {
      def readCandidate[A](work: PiecesPreparation.CandidateRead => A): A = {
        beforeRead()
        val answer=try real.readCandidate { scope =>
          val index=proxy(classOf[RetrievalReads],scope.index) { (name,args,run) => name match {
            case "stageStatus" => status(args(0).asInstanceOf[StageToken],() => run().asInstanceOf[StageStatus])
            case "manifestPieces" => sample(args(2).asInstanceOf[Int],args(3).asInstanceOf[Int],() => run().asInstanceOf[Vector[ManifestPiece]])
            case _ => run()
          }}
          work(scope.copy(reader=traced(scope.reader),index=index,latest=key => scope.latest(key).map(journal)))
        } catch { case scala.util.control.NonFatal(error) => readRefused(); throw error }
        readCommitted()
        answer
      }
      override def carrySlots: Int = slots
      def requireStaging(): Unit = real.requireStaging()
      def unit[A](work: PiecesPreparation.Scope => A): A = {
        before()
        val answer=try real.unit { scope =>
          val index=proxy(classOf[RetrievalUnit],scope.index) { (name,args,run) => name match {
            case "beginDescription" => beforeDescription(); run()
            case "beginStage" => begins+=args(0).asInstanceOf[StageSpec]; run()
            case "stageStatus" => status(args(0).asInstanceOf[StageToken],() => run().asInstanceOf[StageStatus])
            case "stagePart" =>
              val append=args(1).asInstanceOf[StagePart] match {
                case StagePart.Chunks(first,chunks,_) => Append(first,chunks.size,None)
                case StagePart.Carried(first,count,parent) => Append(first,count,Some(parent))
              }
              parts+=append
              part(append,() => run().asInstanceOf[StageProgress])
            case "sealStage" =>
              val result=run().asInstanceOf[SealProgress]
              sealRequests+=((args(0).asInstanceOf[StageToken],args(2).asInstanceOf[Int]))
              sealedVersion=result.sealedVersion
              result
            case _ => run()
          }}
          val j=proxy(classOf[Journal],scope.journal) { (name,_,run) =>
            name match {
              case "history" => run().asInstanceOf[Vector[Attempt]].map(journal)
              case "latest" => run().asInstanceOf[Option[Attempt]].map(journal)
              case _ => run()
            }
          }
          work(scope.copy(reader=traced(scope.reader),index=index,journal=j))
        }
        catch { case scala.util.control.NonFatal(error) => refused(); throw error }
        units+=1
        committed()
        answer
      }
    }
  }

  private def message(slot: Int): chronicle.api.Message = PublicationFixtures.message(s"k$slot-dense",slot,s"dense finding $slot")

  /** A single passage with selected rewrite windows. Contract rows cover the exact admitted source; the SQL-only
    * cost fixture supplies synthetic rows so the number of ingested messages need not scale with the shape. */
  final class Rows(claim: Claim,val parent: Option[PublicationParent],count: Int,cutStarts: Vector[Int],written: Vector[Range],
    vector: List[Double],horizon: Int,faithful: Boolean) extends ProblemRows {
    import ProblemPassages.*
    private val source=Source(List(if(faithful) message(0) else PublicationFixtures.message("shape",0,"one passage")))
    private val win=source.next(SourceCursor.start).get
    private val initial=accept(State.start(claim.sessionId,claim.runId),win,Decision(Vector(Part(Point(0,0),win.terminal,false,"shape",Nil)))).state
    private val template=parent.flatMap(_.cut.state.open).getOrElse(initial.open.get)
    private def span(slot: Int): SourceSpan = if(!faithful) template.lastSpan else {
      val m=message(slot)
      SourceSpan(m.id,slot,0,m.text.length)
    }
    private def extent(n: Int): Passage = template.passage.copy(pieceCount=n.toLong,summary=s"revision ${claim.revision}",tags=List(s"r${claim.revision}"),
      end=span(n-1).endPoint,spanCount=if(faithful) n.toLong else 1L,
      sourceBytes=if(faithful) (0 until n).iterator.map(slot => span(slot).end.toLong).sum else template.passage.sourceBytes)
    private val passage=extent(count)
    /** The state whose open passage (the parent's, or this publication's own) has reached piece `n`. */
    private def reaching(n: Int): State = {
      val json=stateJson(parent.map(_.cut.state).filter(_.open.nonEmpty).getOrElse(initial)).mapObject { root =>
        val open=root("open").get.mapObject(o => o.add("passage",o("passage").get.mapObject(_.add("pieceCount",Json.fromInt(n))
          .add("spanCount",Json.fromLong(if(faithful) n.toLong else 1L)))))
        root.add("nextPieceOrdinal",Json.fromInt(n)).add("open",open)
      }
      restore(json,claim.sessionId,claim.runId)
    }
    private val cut=cutStarts.lastOption.map { tail =>
      val state=if(tail==0) State.start(claim.sessionId,claim.runId) else reaching(tail)
      ProblemRows.Cut(cutStarts.size-1,horizon,state,0,new ProblemRows.Validation(claim.sessionId).snapshot,cutStarts.map(_.toLong))
    }
    /** The production producer's sequence (Models.Replay.passages) for this source. Its windows run from the parent's cut
      * (its window and next piece) or from 0, split at this publication's own cut starts (a cut's first pieces are those of
      * its windows), at absolute window indices; the step after the last window is the finishing step. The passage is
      * offered as opened, with the extent it has reached, in the first window this publication has (a continued one too).
      * ProblemRows.Spans releases a window's spans but the open passage's last, which the finishing step releases as it
      * closes the passage with its final extent. */
    def passages(from: Int)(write: (Int,ProblemRows.Passages) => Unit): ProblemRows.Replayed = {
      val first=parent.fold(0)(_.cut.window)
      val start=parent.fold(0)(_.cut.state.nextPieceOrdinal.toInt)
      val ends=(cutStarts.filter(_<count) :+ count).filter(_>start).distinct
      val pending=new ProblemRows.Spans(parent.flatMap(_.cut.state.open).map(o => SpanUpdate(passage.id,o.passage.spanCount-1,span(o.passage.spanCount.toInt-1))).toVector)
      (start +: ends).zip(ends).zipWithIndex.foreach { case ((lo,hi),i) =>
        val updates=if(faithful) (lo until hi).map(slot => SpanUpdate(passage.id,slot.toLong,span(slot))).toVector else Vector(SpanUpdate(passage.id,0,span(0)))
        val released=pending.step(Delta(reaching(hi),Vector.empty,updates,Vector.empty,Vector.empty))
        if(first+i>=from) write(first+i,ProblemRows.Passages(if(i==0) Vector(extent(hi)) else Vector.empty,Vector.empty,released,Vector.empty))
      }
      val total=first+ends.size
      val released=pending.step(Delta(State.start(claim.sessionId,claim.runId),Vector.empty,Vector.empty,Vector.empty,Vector.empty))
      if(total>=from) write(total,ProblemRows.Passages(Vector.empty,Vector(passage),released,Vector.empty))
      ProblemRows.Replayed(ProblemRows.Counts(total+1,1,count),cut)
    }
    def pieces(from: Int,stored: ProblemRows.Stored)(write: (Int,Vector[ProblemRows.Piece]) => Unit): Unit =
      written.zipWithIndex.drop(from).foreach { (interval,step) =>
        interval.grouped(PiecesPreparation.WorkingRows).foreach { slots =>
          write(step,slots.iterator.map { slot =>
            val text=if(faithful) message(slot).text else s"piece $slot"
            val s=span(slot)
            val chunk=Chunk(pieceId(claim.runId,slot.toLong),claim.sessionId,text,passage.summary,passage.tags,List(Span(s.messageId,0,text.length)),0.0)
            ProblemRows.Piece(0,slot,chunk,ProblemRows.Embedded.Accepted(vector),s)
          }.toVector)
        }
      }
  }

  val OrdinaryVector=List(1.0,0.123456789,0.875123456)
  val Horizon=16
  def config: Config = {
    val base=Fixtures.config()
    base.copy(indexing=base.indexing.copy(incrementalPublication=true,metadataHorizonWindows=Horizon))
  }
  final class Line(f: PiecesPreparationContract.Fixture,config: Config,vector: List[Double],sourceCounts: Vector[Int],faithful: Boolean) {
    import PiecesPreparationContract.{Owner,claim}
    private val request=PublicationFixtures.request(List.tabulate(sourceCounts.head)(message))
    val session=f.archive.ingest(Owner,request).sessionId
    def next(revision: Int): Claim = {
      if(revision>1) f.archive.ingest(Owner,PublicationFixtures.request(List.tabulate(sourceCounts(revision-1))(message),Some(request.source),revision-1))
      claim(f,config)
    }
    def root(claim: Claim,count: Int,cut: Vector[Int]): Rows = new Rows(claim,None,count,cut,Vector(0 until count),vector,Horizon,faithful)
    def child(claim: Claim,count: Int,cut: Vector[Int],rewritten: Vector[Range]): Rows = {
      val parent=f.archive.publicationParent(claim).get
      new Rows(claim,Some(parent),count,cut,rewritten :+ (parent.cut.state.nextPieceOrdinal.toInt until count),vector,Horizon,faithful)
    }
    def view: ContentView = f.archive.session(Owner,session).view
    def key: Key = Key(session,view.generationId.get)
    def head: Option[ManifestHead] = f.readIndex((i,_) => i.manifestHead(session.toString))
    def history(key: Key): Vector[Attempt] = f.joined((j,_) => j.history(key))
  }
}

abstract class PiecesCarryContract(backend: PiecesPreparationContract.Backend) extends munit.FunSuite {
  import PiecesCarryFixture.*
  import PiecesPreparationContract.Fixture as PublicationFixture
  import PiecesPreparationJournal.*
  import PublicationPieces.{RangeKind,Selection}

  override val munitTimeout=2.minutes
  private val Working=47
  private val ParentCount=620
  private val Cut=Vector(0,110,156,279,310,602)
  private val Rewritten=Vector(110 until 156,279 until 310)
  private val ChildCount=650
  private val ChildCut=Vector(0,491,628)
  private def fixture(form: SpaceForm)(work: (PublicationFixture,Line) => Unit): Unit = {
    val settings=config
    backend.use(settings,form)(f => work(f,new Line(f,settings,OrdinaryVector,Vector(ParentCount,ChildCount,ChildCount+23),true)))
  }
  private def parent(f: PublicationFixture,line: Line,cut: Vector[Int]): Claim = {
    val claim=line.next(1)
    assert(f.archive.publishProblems(claim,line.root(claim,ParentCount,cut)))
    claim
  }
  private def readProjection(f: PublicationFixture,claim: Claim): (Vector[PublicationPieces.Piece],ManifestVectorForm,Vector[ProjectionAttribute]) = f.read { r =>
    val p=r.plan(PublicationPieces.candidate(claim))
    val rows=(0 until p.count by Working).toVector.flatMap(first => r.pieces(p,first,Working,Selection.Whole))
    val tags=r.tags(p,None,Working)
    assertEquals(tags.next,None)
    val pairs=SessionProjection.publishedAttributes(SessionProjection.Publication(p.publication.generation,claim.revision,None,claim.snapshot.metadata,tags.tags.toList))
      .sorted(using ProjectionAttribute.ordering)
    (rows,r.vectorForm(p),pairs)
  }
  private def equalProjection(f: PublicationFixture,line: Line,expected: (Vector[PublicationPieces.Piece],ManifestVectorForm,Vector[ProjectionAttribute])): Unit = {
    val (rows,form,pairs)=expected
    val assembled=rows.map { p =>
      val vector=p.vector.widened.map(_.toDouble).toList
      val digest=StageProgress.pieceDigest(SessionProjection.pieceChunk(p.value.chunk),Some(vector))
      (ManifestPiece(p.slot,p.id.toString,digest,true), PublishedVector(p.slot,p.id.toString,HeldOrdinal.Dense,vector))
    }
    val progress=assembled.foldLeft(StageProgress.Empty)((p,row) => StageProgress.combine(p,row._1.digest))
    val key=line.key
    f.heldIndex { index =>
      val source=line.session.toString
      val actual=index.manifestRecords(None,16).find(_.source==source).get
      assertEquals(actual.digest,progress.digest)
      assertEquals(actual.head.pin.version,s"${key.candidate}.${progress.digest}")
      assertEquals(actual.chunkCount,rows.size)
      assertEquals(actual.description.attributes,pairs)
      assertEquals(actual.mode,ManifestMode.Vectors(SearchUnits.profile(IndexProfileCatalog.current(config).preferred),form))
      val samples=(0 until rows.size by Working).toVector.flatMap { first =>
        val size=Working.min(rows.size-first)
        val digests=index.manifestPieces(source,actual.head.pin,first,size)
        val vectors=index.publishedVectors(source,actual.head.pin,first,size,ReadDeadline.StoreDefault)(new HeldProof {
          def verify(access: HeldAccess): Boolean = access match {
            case HeldAccess.Export(h) => h.pin==actual.head.pin && h.incarnation==actual.incarnation && h.contentDigest==actual.digest
            case _ => false
          }
        }).pieces
        digests.zip(vectors)
      }
      assertEquals(samples,assembled)
    }
  }
  private def compareAppends(trace: Trace): Unit = {
    val plan=trace.plan.get
    val inherited=plan.ranges.filter(_.kind==RangeKind.Inherited).flatMap(r => r.first until r.end)
    val appended=trace.parts.flatMap(p => (p.first until p.first+p.count).map(n => (n,p.parentFirst.map(_+n-p.first)))).toVector
    assertEquals(appended,(0 until plan.count).map(n => n -> Option.when(inherited.contains(n))(n)).toVector)
    assert(trace.legacy.nonEmpty)
    assert(trace.legacy.forall { (first,size,selection) => selection==Selection.Fresh &&
      !(first until first+size).exists(inherited.contains) })
  }

  for(form <- backend.forms) test(s"$form: carry split origins through child and grandchild after legacy retirement") {
    fixture(form) { (f,line) =>
      val root=parent(f,line,Cut)
      val old=line.head.get.pin
      val child=line.next(2)
      def publish(c: Claim,rows: Rows,previous: ManifestPin): Trace = {
        val trace=new Trace(Working)
        var expected=Option.empty[(Vector[PublicationPieces.Piece],ManifestVectorForm,Vector[ProjectionAttribute])]
        trace.committed=() => {
          val key=Key(c.sessionId,f.staged(c))
          val latest=line.history(key).last
          assertEquals(line.head.map(_.pin),Some(previous))
          if(latest.state==State.Sealed) expected=Some(readProjection(f,c))
        }
        assert(f.traceCarry(trace)(f.archive.publishProblems(c,rows)))
        compareAppends(trace)
        f.archive.retire(c)
        equalProjection(f,line,expected.get)
        trace
      }
      val childTrace=publish(child,line.child(child,ChildCount,ChildCut,Rewritten),old)
      assert(childTrace.parts.count(_.parentFirst.isDefined)>Rewritten.size+1)
      val middle=line.head.get.pin
      val grandchild=line.next(3)
      publish(grandchild,line.child(grandchild,ChildCount+23,Vector.empty,Vector.empty),middle)
      f.archive.retire(root)
    }
  }

  private def whole(trace: Trace): Unit = {
    assertEquals(trace.begins.map(_.parent).toVector,Vector(None))
    val all=trace.parts.flatMap(p => p.first until p.first+p.count).toVector
    assertEquals(all,(0 until trace.plan.get.count).toVector)
    assert(trace.parts.forall(_.parentFirst.isEmpty))
  }

  test("root stages whole") {
    fixture(SpaceForm.Piece) { (f,line) =>
      val trace=new Trace(Working)
      f.traceCarry(trace) { parent(f,line,Cut); true }
      whole(trace)
    }
  }

  for(miss <- List("no inherited slots","no receipt","not-indexable parent","restored parent","different pin","different incarnation",
    "different owner","different executable profile","different form","compatible parent too short")) test(s"$miss stages whole") {
    fixture(SpaceForm.Piece) { (f,line) =>
      if(miss=="not-indexable parent") f.limitCount(0) { parent(f,line,Cut); true }
      else if(miss=="no receipt" || miss=="restored parent") f.withoutIndexInstall { parent(f,line,Cut); true }
      else parent(f,line,if(miss=="no inherited slots") Vector(0) else Cut)
      val parentKey=line.key
      if(miss=="different pin" || miss=="restored parent") replacePin(f,line,miss=="restored parent")
      if(miss=="restored parent") assert(line.head.isDefined)
      val short=Option.when(miss=="compatible parent too short") {
        val shortVersion=s"${parentKey.candidate}.${StageProgress.Empty.digest}"
        val (token,pin)=installAlternative(f,line,false,shortVersion)
        val checked=f.readIndex((index,_) => index.stageStatus(token).verification.get.checked)
        if(backend.pieceCountSealCursor) assertEquals(checked,0)
        (token,pin,checked)
      }
      val trace=new Trace(Working)
      trace.journal = a => if(a.key!=parentKey) a else miss match {
        case "different incarnation" => a.copy(binding=a.binding.copy(indexed=a.binding.indexed.map(i => i.copy(incarnation=i.incarnation.copy(epoch=i.incarnation.epoch+1)))))
        case "different owner" => a.copy(binding=a.binding.copy(owner="another owner"))
        case "different executable profile" => a.copy(binding=a.binding.copy(profile="another profile"))
        case "different form" => a.copy(binding=a.binding.copy(indexed=a.binding.indexed.map(_.copy(form=ManifestVectorForm.Float16))))
        case "compatible parent too short" =>
          val (token,pin,cursor)=short.get
          a.copy(binding=a.binding.copy(count=0,indexed=a.binding.indexed.map(_.copy(digest=StageProgress.Empty.digest))),
            stage=Some(token),appended=StageProgress.Empty,checked=cursor,receipt=Some(Receipt.Installed(pin)))
        case _ => a
      }
      val child=line.next(2)
      val rows=line.child(child,ChildCount,ChildCut,if(miss=="no inherited slots") Vector.empty else Rewritten)
      assert(f.traceCarry(trace)(f.archive.publishProblems(child,rows)))
      whole(trace)
    }
  }

  private def replacePin(f: PublicationFixture,line: Line,restored: Boolean): Unit = {
    installAlternative(f,line,restored,s"other-${UUID.randomUUID()}")
    ()
  }

  private def installAlternative(f: PublicationFixture,line: Line,restored: Boolean,version: String): (StageToken,ManifestPin) = {
    val old=line.head
    val source=line.session.toString
    val profile=SearchUnits.profile(IndexProfileCatalog.current(config).preferred)
    val mode: ManifestMode.Vectors=ManifestMode.Vectors(profile,ManifestVectorForm.Float32)
    val owner=PiecesPreparationContract.Owner
    val authority=ManifestAuthority("test replacement",None)
    val pieces=if(!restored) Vector.empty else f.read { reader =>
      val view=line.view
      val plan=reader.plan(PublicationPieces.Target.Published(line.session,view.generationId.get))
      (0 until plan.count by Working).toVector.flatMap { first =>
        reader.pieces(plan,first,Working,Selection.Whole).map(p =>
          RestorePiece(SessionProjection.pieceChunk(p.value.chunk),HeldOrdinal.Dense,Some(p.vector.widened.map(_.toDouble).toList)))
      }
    }
    val progress=pieces.foldLeft(StageProgress.Empty)(HeldProgress.append)
    f.heldIndex { index =>
      val life=index.incarnation(source)
      val target=DescriptionTarget.Install(version,old,Set(owner))
      val description=index.beginDescription(DescriptionSpec(source,life,target,version,ManifestDescription(Vector.empty,Set.empty,true,false,None),0))
      val spec=StageSpec(source,life,version,old,authority,LexicalRule.id,mode,progress.next,description,Set(owner),Some(owner),None,progress.digest,None)
      if(restored) {
        val held=HeldPublication(SessionProjection.piecesNamespace,source,life,ManifestPin(version,"held fixture"),Set(owner),Some(owner),LexicalRule.id,mode,progress.next,progress.digest)
        val restore=RestoreSpec(spec,held,version)
        val proof=new HeldProof { def verify(a: HeldAccess): Boolean = a==HeldAccess.Import(restore) }
        val token=index.beginRestore(restore)(Some(authority),proof)
        pieces.grouped(Working).zipWithIndex.foreach { (page,i) =>
          index.restorePart(token,RestorePart.Chunks(i*Working,page))(Some(authority),proof)
        }
        var seal=SealProgress(0,false)
        while(!seal.sealedVersion) seal=index.sealRestore(token,progress,seal.checked)(Some(authority),proof)
        (token.stage,index.restore(token)(Some(authority),proof))
      } else {
        val token=index.beginStage(spec)(Some(authority))
        index.sealStage(token,StageProgress.Empty,0)(Some(authority))
        (token,index.installStage(token)(Some(authority)))
      }
    }
  }

  private def pending(f: PublicationFixture,line: Line)(work: (Claim,Rows,ManifestPin) => Unit): Unit = {
    parent(f,line,Cut)
    val old=line.head.get.pin
    val child=line.next(2)
    work(child,line.child(child,ChildCount,ChildCut,Rewritten),old)
  }

  for(change <- List("parent replaced","authority lost","incomplete parent read")) test(s"$change ends carry without whole fallback") {
    fixture(SpaceForm.Piece) { (f,line) => pending(f,line) { (child,rows,old) =>
      val trace=new Trace(Working)
      if(change=="incomplete parent read") trace.sample=(_,_,read) => read().dropRight(1)
      else trace.committed=() => if(trace.units==1) {
        if(change=="parent replaced") replacePin(f,line,false) else { f.indexing(false); f.indexing(true) }
      }
      val predecessor=line.view
      val result=scala.util.Try(f.traceCarry(trace)(f.archive.publishProblems(child,rows)))
      assert(!result.toOption.contains(true))
      if(change=="incomplete parent read") assertEquals(StorageFailure.classOf(result.failed.get),Some(StorageFailureClass.Unavailable))
      assertEquals(line.view,predecessor)
      if(change!="parent replaced") assertEquals(line.head.map(_.pin),Some(old))
      assert(!trace.begins.exists(_.parent.isEmpty))
      assert(!trace.legacy.exists(_._3==Selection.Whole))
    }}
  }

  for((where,slot) <- List("an inherited" -> 0,"a replaced" -> Rewritten.head.head,"a late replaced" -> Rewritten.last.head))
    test(s"a well-formed changed parent digest at $where slot cannot define the child's digest") {
    fixture(SpaceForm.Piece) { (f,line) => pending(f,line) { (child,rows,old) =>
      val trace=new Trace(Working)
      trace.sample=(first,_,read) => {
        val page=read()
        if(slot<first || slot>=first+page.size) page else page.updated(slot-first,page(slot-first).copy(digest=Wire.hash("another finite vector")))
      }
      val error=intercept[StorageFailure](f.traceCarry(trace)(f.archive.publishProblems(child,rows)))
      assertEquals(StorageFailure.classOf(error),Some(StorageFailureClass.Fault))
      assertEquals(line.head.map(_.pin),Some(old))
      assertEquals(line.view.revision,1)
      assert(trace.begins.isEmpty)
    }}
  }

  test("a receipt contradicting its sealed count is not a short-parent miss") {
    fixture(SpaceForm.Piece) { (f,line) => pending(f,line) { (child,rows,old) =>
      val key=line.key
      val trace=new Trace(Working)
      trace.journal = a => if(a.key==key) a.copy(binding=a.binding.copy(count=0)) else a
      intercept[DomainError](f.traceCarry(trace)(f.archive.publishProblems(child,rows)))
      assertEquals(line.head.map(_.pin),Some(old))
      assertEquals(line.view.revision,1)
      assert(trace.begins.isEmpty)
    }}
  }

  test("a replaced parent after a refused first fresh leaf cannot restart whole") {
    fixture(SpaceForm.Piece) { (f,line) => pending(f,line) { (child,_,old) =>
      val rows=line.child(child,ChildCount,ChildCut,Vector(0 until 110))
      val trace=new Trace(Working)
      var refused=false
      trace.part=(part,write) => if(!refused && part.first==0 && part.parentFirst.isEmpty && part.count>1) {
        refused=true
        throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
      } else write()
      trace.refused=() => if(refused && line.head.exists(_.pin==old)) {
        assert(line.history(Key(line.session,f.staged(child))).isEmpty)
        replacePin(f,line,false)
      }
      val error=intercept[StorageFailure](f.traceCarry(trace)(f.archive.publishProblems(child,rows)))
      assertEquals(StorageFailure.classOf(error),Some(StorageFailureClass.ConflictWithWriter))
      assert(refused)
      assertEquals(line.view.revision,1)
      assertEquals(trace.begins.map(_.parent).toVector,Vector(Some(old)))
    }}
  }

  test("a same-generation rewrite between read pages cannot journal a stale candidate prefix") {
    fixture(SpaceForm.Piece) { (f,line) => pending(f,line) { (child,rows,parentPin) =>
      import PiecesPreparationContract.Step
      val trace=new Trace(Working)
      var moved=Option.empty[Key]
      trace.readCommitted=() => if(moved.isEmpty && trace.legacy.nonEmpty) {
        val plan=trace.plan.get
        val key=Key(line.session,plan.publication.generation)
        moved=Some(key)
        f.competing.discardCheckpoints(child,IndexingStage.Embedding,0)
        // Finish the replacement's P2 and P3, but stop its real preparation before it can commit a prefix.
        val stopped=intercept[StorageFailure](f.interrupted(Step.Pairs,1)(f.archive.publishProblems(child,rows)))
        assertEquals(stopped.failureClass,StorageFailureClass.DeadlineExceeded)
        val replacement=f.read(_.plan(PublicationPieces.candidate(child)))
        assertEquals(replacement.publication.generation,key.candidate)
        assertNotEquals(replacement.basis.staged,plan.basis.staged)
      }
      val error=intercept[StorageFailure](f.traceCarry(trace)(f.archive.publishProblems(child,rows)))
      assertEquals(error.failureClass,StorageFailureClass.ConflictWithWriter)
      assertEquals(line.history(moved.get),Vector.empty)
      assertEquals(line.head.map(_.pin),Some(parentPin))
      assertEquals(line.view.revision,1)
      assert(f.archive.publishProblems(child,rows))
      assertEquals(line.history(moved.get).map(_.state),Vector(State.Sealed))
    }}
  }

  for(change <- List("metadata","pin")) test(s"$change movement after preflight but before the first write leaves no candidate prefix") {
    fixture(SpaceForm.Piece) { (f,line) => pending(f,line) { (child,rows,parentPin) =>
      val trace=new Trace(Working)
      var moved=Option.empty[ManifestHead]
      trace.before=() => if(moved.isEmpty) {
        val old=line.head.get
        if(change=="pin") replacePin(f,line,false)
        else f.joined { (_,index) =>
          val source=line.session.toString
          val description=index.manifestRecords(None,16).find(_.source==source).get.description
          index.describeManifest(source,old,description.copy(audience=Set("new audience")))
        }
        moved=line.head
        assertNotEquals(moved,Some(old))
        assertEquals(moved.exists(_.pin==parentPin),change=="metadata")
      }
      val error=intercept[StorageFailure](f.traceCarry(trace)(f.archive.publishProblems(child,rows)))
      assertEquals(error.failureClass,StorageFailureClass.ConflictWithWriter)
      assertEquals(line.history(Key(line.session,f.staged(child))),Vector.empty)
      assert(trace.begins.isEmpty)
      assertEquals(line.head,moved)
      assertEquals(line.view.revision,1)
    }}
  }

  test("a metadata refresh replaces the uninstalled carry attempt under the same claim") {
    fixture(SpaceForm.Piece) { (f,line) => pending(f,line) { (child,rows,old) =>
      val trace=new Trace(Working)
      trace.committed=() => if(trace.parts.exists(_.parentFirst.isDefined))
        throw StorageFailure(StorageFailureClass.OutcomeUnknown,None,new IllegalStateException("test lost answer"))
      intercept[StorageFailure](f.traceCarry(trace)(f.archive.publishProblems(child,rows)))
      val childKey=Key(line.session,f.staged(child))
      val first=line.history(childKey).last
      val head=line.head.get
      f.joined { (_,index) =>
        val source=line.session.toString
        val description=index.manifestRecords(None,16).find(_.source==source).get.description
        index.describeManifest(source,head,description.copy(audience=Set("new audience")))
      }
      val refreshed=line.head.get
      assertEquals(refreshed.pin,old)
      assertNotEquals(refreshed,head)
      val next=new Trace(Working)
      assert(f.traceCarry(next)(f.archive.publishProblems(child,rows)))
      val installed=line.history(childKey).last
      assertEquals(installed.version,first.version)
      assertNotEquals(installed.stage,first.stage)
      assertEquals(next.begins.map(spec => (spec.parent,spec.expected)).toVector,Vector((Some(old),Some(refreshed))))
    }}
  }

  for(change <- List("replaced","missing status","disagreeing status")) test(s"a parent proof with a $change checkpoint ${if(change=="replaced") "is stale" else "is a fault"}") {
    fixture(SpaceForm.Piece) { (f,line) => pending(f,line) { (child,rows,old) =>
      val trace=new Trace(Working)
      val token=line.history(line.key).last.stage.get
      trace.status=(stage,read) => if(stage!=token) read() else if(change=="disagreeing status") {
        val status=read()
        status.copy(appended=status.appended.copy(next=status.appended.next-1))
      } else throw RetrievalError("stale-claim","recover parent proof in a new unit")
      trace.readRefused=() => if(change=="replaced" && line.head.exists(_.pin==old)) replacePin(f,line,false)
      val error=intercept[StorageFailure](f.traceCarry(trace)(f.archive.publishProblems(child,rows)))
      assertEquals(StorageFailure.classOf(error),Some(if(change=="replaced") StorageFailureClass.ConflictWithWriter else StorageFailureClass.Fault))
      assertEquals(line.view.revision,1)
      assert(trace.begins.isEmpty)
    }}
  }

  test("a parent status refusal followed by claim loss does not report a fault at the unchanged pin") {
    fixture(SpaceForm.Piece) { (f,line) => pending(f,line) { (child,rows,old) =>
      val trace=new Trace(Working)
      val token=line.history(line.key).last.stage.get
      var expired=false
      trace.status=(stage,read) => if(stage==token) throw RetrievalError("stale-claim","interrupted parent status") else read()
      trace.readRefused=() => if(!expired) { expired=true; f.expire(child) }
      assert(!f.traceCarry(trace)(f.archive.publishProblems(child,rows)))
      assert(expired)
      assertEquals(line.history(Key(line.session,f.staged(child))),Vector.empty)
      assertEquals(line.head.map(_.pin),Some(old))
    }}
  }

  test("singleton sample capacity falls back to whole before beginning") {
    fixture(SpaceForm.Piece) { (f,line) => pending(f,line) { (child,rows,_) =>
      val trace=new Trace(Working)
      val tried=ArrayBuffer.empty[Int]
      trace.sample=(_,count,_) => { tried+=count; throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded) }
      assert(f.traceCarry(trace)(f.archive.publishProblems(child,rows)))
      assert(tried.head>1 && tried.last==1)
      assert(tried.zip(tried.drop(1)).forall((a,b) => a>b))
      whole(trace)
    }}
  }

  for(single <- List(false,true)) test(if(single) "singleton carried append capacity fails and leaves the parent" else "carried append capacity splits without advancing") {
    fixture(SpaceForm.Piece) { (f,line) => pending(f,line) { (child,rows,old) =>
      val trace=new Trace(Working)
      trace.part=(part,write) => if(part.parentFirst.isDefined && (single || part.count>19)) throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded) else write()
      val attempt=scala.util.Try(f.traceCarry(trace)(f.archive.publishProblems(child,rows)))
      assert(trace.parts.take(2).forall(_.first==0))
      assert(trace.parts(1).count<trace.parts.head.count)
      if(single) {
        assertEquals(StorageFailure.classOf(attempt.failed.get),Some(StorageFailureClass.UnitTooLarge))
        assertEquals(line.head.map(_.pin),Some(old))
        assertEquals(line.view.revision,1)
      } else assertEquals(attempt.get,true)
      assert(trace.begins.forall(_.parent.contains(old)))
    }}
  }

  protected final def carryFromResumedSeal(): Unit = fixture(SpaceForm.Piece) { (f,line) => pending(f,line) { (child,rows,old) =>
    var switches=Vector.empty[ManifestPin]
    def publish(trace: Trace): Boolean = f.atSwitch(PiecesPreparationContract.SwitchStop.Committed)(() => switches :+= line.head.get.pin) {
      f.traceCarry(trace)(f.archive.publishProblems(child,rows))
    }
    val stopped=new Trace(Working)
    stopped.committed=() => if(stopped.seals>0 && !stopped.sealedVersion)
      throw StorageFailure(StorageFailureClass.OutcomeUnknown,None,new IllegalStateException("lost nonfinal seal response"))
    assertEquals(intercept[StorageFailure](publish(stopped)).failureClass,StorageFailureClass.OutcomeUnknown)
    val key=Key(line.session,f.staged(child))
    val saved=line.history(key).last
    val token=saved.stage.get
    assertEquals(saved.state,State.Preparing)
    assert(saved.checked>0)
    assertEquals(f.readIndex((i,_) => i.stageStatus(token)),StageStatus(saved.appended,Some(SealProgress(saved.checked,false)),None))
    assertEquals(line.head.map(_.pin),Some(old))
    assertEquals(switches,Vector.empty)

    val resumed=new Trace(Working)
    assert(publish(resumed))
    assertEquals(resumed.sealRequests.headOption,Some(token -> saved.checked))
    val pin=line.head.get.pin
    assertEquals(switches,Vector(pin))
    assertEquals(line.key,key)
    assertEquals(line.history(key).last.stage,Some(token))
    assertEquals(line.history(key).last.receipt,Some(Receipt.Installed(pin)))
    assertEquals(f.readIndex((i,_) => i.stageStatus(token).installed),Some(pin))

    val next=line.next(3)
    val carried=new Trace(Working)
    assert(f.traceCarry(carried)(f.archive.publishProblems(next,line.child(next,ChildCount+23,Vector.empty,Vector.empty))))
    assertEquals(line.view.revision,3)
    assertEquals(carried.begins.map(_.parent).toVector,Vector(Some(pin)))
    assert(carried.parts.exists(_.parentFirst.isDefined))
    compareAppends(carried)
  }}

  for(point <- List("append rollback","lost append answer","lost seal answer")) test(s"$point replays the carried checkpoint without switching early") {
    fixture(SpaceForm.Piece) { (f,line) => pending(f,line) { (child,rows,old) =>
      val trace=new Trace(Working)
      val lost=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new IllegalStateException("test lost answer"))
      if(point=="append rollback") trace.part=(part,write) => { val answer=write(); if(part.parentFirst.isDefined) throw lost; answer }
      else trace.committed=() => if((point=="lost append answer" && trace.parts.exists(_.parentFirst.isDefined)) ||
        (point=="lost seal answer" && trace.seals>0)) throw lost
      intercept[StorageFailure](f.traceCarry(trace)(f.archive.publishProblems(child,rows)))
      val key=Key(line.session,f.staged(child))
      val saved=line.history(key).lastOption
      assertEquals(line.head.map(_.pin),Some(old))
      assertEquals(line.view.revision,1)
      if(point=="append rollback") assert(saved.forall(_.appended==StageProgress.Empty))
      else assert(saved.exists(a => a.binding.indexed.get.carryParent.contains(old) && a.appended.next>0))
      if(point=="lost seal answer") assert(saved.exists(_.checked>0))
      val resume=new Trace(Working)
      assert(f.traceCarry(resume)(f.archive.publishProblems(child,rows)))
      val done=line.history(key).last
      saved.flatMap(_.stage).foreach(token => assertEquals(done.stage,Some(token)))
      assert(resume.parts.forall(_.first>=saved.fold(0)(_.appended.next)))
      assertEquals(line.view.revision,2)
      assertEquals(done.appended.next,ChildCount)
    }}
  }
}
