package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.api.{ContentView,IngestRequest,JobState,SearchFilter,SearchMode,SearchQuery,SourceIdentity}
import java.util.UUID
import scala.concurrent.duration.*
import ponygirls.retrieval.*

private[chronicle] object PiecesPreparationContract {
  import PiecesPreparationJournal.*

  val Owner="a"
  val Marker="firstwinner"
  def finding(i: Int): String = s"original finding $i"+(if(i==0) s" $Marker" else "")
  val RemovedTagPrefix="!removed-"
  def removedTag(n: Int): String = f"$RemovedTagPrefix$n%08d"
  def searchLegacy(search: SearchIndex,id: UUID,text: String): List[(ContentView,UUID)] =
    search.search(Owner,SearchQuery(text,SearchMode.Lexical,SearchFilter(None,None,None,None,Nil),10,0),
      SessionScope(List(id),Nil),None,ReadBudget.unrestricted).hits.flatMap(hit => hit.chunks.map(chunk => (hit.session.view,chunk.id)))
  enum Step { case Begin, Pairs, Leaf, Seal, Record }
  enum ReaderFault { case NonFinite, OverCount, Oversized }
  // The text is both a body and a segment; PostgreSQL's 8 MiB leaf cannot hold it alone.
  lazy val WidePiece: String = " "*(4*1024*1024)+"very wide piece"
  trait Fixture {
    def archive: SessionArchive & SessionReads
    def competing: SessionArchive
    def legacy(id: UUID,text: String): List[(ContentView,UUID)]
    def removedTagsPage(work: => Boolean): Boolean
    def read[A](work: PublicationPieces => A): A
    def joined[A](work: (Journal,RetrievalUnit) => A): A
    /** Test-only stops, on the actual retrieval mutation or just before the journal write. */
    def interrupted(step: Step,nth: Int)(work: => Boolean): Boolean
    /** Observe a commit, then run a fixture action before the next unit or legacy switch. */
    def afterCommit(action: () => Unit)(work: => Boolean): Boolean
    def readWithFault(fault: ReaderFault)(work: => Boolean): Boolean
    def byteCeiling: Boolean
    def job(id: UUID): JobState
    def verdict(id: UUID): Option[String]
    def overlapping[A](current: Claim)(work: => A): A
    def expire(claim: Claim): Unit
    def sweep(claim: Claim): Unit
    def indexing(on: Boolean): Unit
    def retarget(profile: String,epoch: Long): Unit
    def staged(claim: Claim): UUID
    def abandoned(key: Key): Boolean
  }
  trait Backend {
    def use(config: Config,form: SpaceForm)(work: Fixture => Unit): Unit
    def withAlternate(config: Config,catalog: IndexProfileCatalog)(work: Fixture => Unit): Unit
  }
  // The current public deployment builder builds one executable profile. Give both production archives
  // the same two-profile catalog in this fixture, without adding a product switch for the test.
  def alternate(config: Config): (IndexProfileCatalog,IndexProfile) = {
    val preferred=IndexProfileCatalog.current(config).preferred
    val earlier=IndexProfileCatalog.current(config.copy(embedding=config.embedding.copy(revision="earlier-test-space"))).preferred
    val constructor=classOf[IndexProfileCatalog].getDeclaredConstructors.find(_.getParameterCount==2).get
    constructor.setAccessible(true)
    (constructor.newInstance(List(preferred,earlier),preferred).asInstanceOf[IndexProfileCatalog],earlier)
  }

  def claim(f: Fixture,config: Config): Claim = f.archive.claim(Set(config.profile),ClaimScope.Owner(Owner),300).get
  def request(count: Int,source: Option[SourceIdentity],previous: Int): IngestRequest = {
    val data=if(count==0) List(PublicationFixtures.context(0)) else List.tabulate(count)(i => PublicationFixtures.message(s"n$i",i,finding(i)))
    val base=PublicationFixtures.request(data,source,previous)
    base.copy(metadata=base.metadata.copy(project=Some(s"project of revision ${previous+1}"),tags=List("tag0","\uE000","\uD800\uDC00")))
  }
  def rows(claim: Claim,tags: Int,vector: List[Double]): ProblemRows = {
    import ProblemPassages.*
    val publication=ProblemPublicationFixtures.build(claim,(window,_) => Decision(window.fragments.zipWithIndex.map { (fragment,i) =>
      val index=fragment.messagePosition
      val labels=if(tags<=1) List.fill(tags)("tag0") else List(s"tag${index%(tags-1)}","\uD800\uDC00")
      if(fragment.messageId.startsWith("c")) Part.context(Point(i,0),Point(i+1,0)) else Part(Point(i,0),Point(i+1,0),false,"recorded observation",labels)
    }))
    val base=ProblemsPublication.rows(publication)
    new ProblemRows {
      def parent: Option[PublicationParent] = None
      def passages(from: Int)(write: (Int,ProblemRows.Passages) => Unit): ProblemRows.Replayed = base.passages(from)(write)
      def pieces(from: Int,stored: ProblemRows.Stored)(write: (Int,Vector[ProblemRows.Piece]) => Unit): Unit =
        base.pieces(from,stored)((step,parts) => write(step,parts.map(_.copy(embedded=ProblemRows.Embedded.Accepted(vector)))))
    }
  }
}

abstract class PiecesPreparationContract(backend: PiecesPreparationContract.Backend) extends munit.FunSuite {
  import PiecesPreparationContract.*
  import PiecesPreparationJournal.*
  override val munitTimeout=2.minutes

  private def piecesQuery(id: UUID): RetrievalQuery = RetrievalQuery(SourceAdmission.Reader(Owner),"finding",RetrievalMode.Lexical,
    Vector.empty,false,0,10,EpochSeconds.fromInstant(MemoryStore.start),None,Some(SourceIds.of(Set(id.toString))))
  private def checkUninstalled(index: RetrievalReads,id: UUID): Unit = {
    assertEquals(index.manifestHead(id.toString),None)
    assertEquals(index.search(piecesQuery(id),None).total,0L)
  }
  private def history(f: PiecesPreparationContract.Fixture,key: Key): Vector[Attempt] = f.joined((journal,_) => journal.history(key))
  private final class ReadBack extends RuntimeException(null,null,false,false)
  private def receipt(f: PiecesPreparationContract.Fixture,claim: Claim,key: Key): Attempt = {
    val plan=f.read(_.plan(PublicationPieces.candidate(claim)))
    val progress=(0 until plan.count by PiecesPreparation.WorkingRows).iterator.flatMap(first =>
      f.read(_.pieces(plan,first,PiecesPreparation.WorkingRows,PublicationPieces.Selection.Whole))).foldLeft(StageProgress.Empty) { (progress,p) =>
      StageProgress.append(progress,SessionProjection.pieceChunk(p.value.chunk),Some(p.vector.widened.map(_.toDouble).toList))
    }
    val tags=Iterator.unfold(Option(Option.empty[String]))(_.map { cursor =>
      val page=f.read(_.tags(plan,cursor,19)); (page.tags,page.next.map(Some(_)))
    }).flatten.toList
    val pairs=SessionProjection.publishedAttributes(SessionProjection.Publication(key.candidate,claim.revision,None,claim.snapshot.metadata,tags))
      .sorted(using ProjectionAttribute.ordering)
    val storedForm=f.read(_.vectorForm(plan))
    val attempt=history(f,key).last
    assertEquals(attempt.state,State.Sealed)
    assertEquals(attempt.version,Some(s"${key.candidate}.${progress.digest}"))
    assertEquals(attempt.appended,progress)
    assertEquals(attempt.checked,plan.count)
    assertEquals(attempt.pairs,pairs.size)
    // The port only exposes pairs of installed roots. Read them after a fixture-only install that always rolls back.
    intercept[ReadBack] {
      f.joined { (_,index) =>
        checkUninstalled(index,key.session)
        val token=attempt.stage.get
        assertEquals(index.stageStatus(token),StageStatus(progress,Some(SealProgress(plan.count,true)),None))
        val pin=index.installStage(token)(Some(attempt.binding.authority))
        val actual=index.manifestRecords(None,16).find(_.source==key.session.toString).get
        assertEquals(actual.description.attributes,pairs)
        assertEquals(actual.head.pin,pin)
        assertEquals(actual.chunkCount,plan.count)
        assertEquals(actual.digest,progress.digest)
        // Positive control: the same query can reach the pieces when the fixture installs them.
        assertEquals(index.search(piecesQuery(key.session),None).total,if(plan.count==0) 0L else 1L)
        assertEquals(actual.mode,ManifestMode.Vectors(SearchUnits.profile(IndexProfileCatalog.current(Fixtures.config()).preferred),storedForm))
        throw new ReadBack
      }
    }
    f.joined((_,index) => checkUninstalled(index,key.session))
    attempt
  }

  for(form <- SpaceForm.values) test(s"$form: whole pieces, named metadata, several leaves, text first winner and empty seal") {
    val config=Fixtures.config()
    backend.use(config,form) { f =>
      val requests=List(request(1,None,0),request(2*PiecesPreparation.WorkingRows+7,None,0),request(0,None,0))
      requests.zipWithIndex.foreach { (snapshot,i) =>
        val received=f.archive.ingest(Owner,snapshot)
        val current=claim(f,config)
        assertEquals(current.sessionId,received.sessionId)
        f.archive.ingest(Owner,request(0,Some(snapshot.source),1))
        val offered=if(i==1) List(0.0,1.0,0.0) else List(1.0,0.0,0.0)
        var observed=Option.empty[Attempt]
        var expectedHit=Option.empty[UUID]
        // Observe once all preparation units have committed, without handing a view across units.
        assert(f.afterCommit(() => {
          val key=Key(current.sessionId,f.staged(current))
          if(history(f,key).lastOption.exists(_.state==State.Sealed)) {
            assertEquals(f.archive.session(Owner,current.sessionId).view.generationId,None)
            assertEquals(f.legacy(current.sessionId,Marker),Nil)
            expectedHit=f.read { reader =>
              val plan=reader.plan(PublicationPieces.candidate(current))
              reader.pieces(plan,0,1,PublicationPieces.Selection.Whole).headOption.map(_.id)
            }
            observed=Some(receipt(f,current,key))
            if(i==1) {
              val actual=f.read { reader => val plan=reader.plan(PublicationPieces.candidate(current)); reader.pieces(plan,0,1,PublicationPieces.Selection.Whole).head }
              val first=if(form==SpaceForm.Text) List(1.0,0.0,0.0) else offered
              assertEquals(actual.vector.widened.map(_.toDouble).toList,first)
            }
          }
        })(f.archive.publishProblems(current,rows(current,if(i==1) 280 else 1,offered))))
        val prepared=observed.get
        assertEquals(f.archive.session(Owner,current.sessionId).view,ContentView(1,Some(prepared.key.candidate)))
        assertEquals(f.legacy(current.sessionId,Marker),expectedHit.toList.map(id => (ContentView(1,Some(prepared.key.candidate)),id)))
        assertEquals(history(f,prepared.key),Vector(prepared))
        f.joined((_,index) => checkUninstalled(index,current.sessionId))
        // Remove the queued newer head's job from the next fixture claim order.
        val newer=claim(f,config)
        assertEquals(newer.sessionId,current.sessionId)
        assert(f.archive.publishProblems(newer,rows(newer,0,List(1.0,0.0,0.0))))
      }
    }
  }

  test("begin, pair, leaf and seal refusals or a journal failure roll the index step back; replay seals the same token") {
    val config=Fixtures.config()
    backend.use(config,SpaceForm.Piece) { f =>
      f.archive.ingest(Owner,request(3*PiecesPreparation.WorkingRows+11,None,0))
      val current=claim(f,config)
      val offered=rows(current,300,List(1.0,0.0,0.0))
      var key=Option.empty[Key]
      for((step,nth) <- List((Step.Record,1),(Step.Pairs,1),(Step.Begin,1),(Step.Leaf,2),(Step.Seal,2))) {
        val error=intercept[StorageFailure](f.interrupted(step,nth)(f.archive.publishProblems(current,offered)))
        assertEquals(error.failureClass,StorageFailureClass.DeadlineExceeded)
        key=Some(Key(current.sessionId,f.staged(current)))
        assertEquals(f.job(current.jobId),JobState.Running)
        f.joined { (journal,index) =>
          checkUninstalled(index,current.sessionId)
          journal.history(key.get).lastOption match {
            case None => assertEquals(index.incarnation(current.sessionId.toString),Incarnation.Initial)
            case Some(attempt) => attempt.stage.foreach { token =>
              val status=index.stageStatus(token)
              assertEquals(status.appended,attempt.appended)
              assertEquals(status.verification.fold(0)(_.checked),attempt.checked)
            }
          }
        }
      }
      val started=history(f,key.get).last.stage.get
      val lost=new RuntimeException("simulated lost preparation response")
      val seen=intercept[RuntimeException] {
        f.afterCommit(() => throw lost)(f.archive.publishProblems(current,offered))
      }
      assert(seen eq lost)
      assertEquals(history(f,key.get).last.stage,Some(started))
      assert(f.archive.publishProblems(current,offered))
      val finished=history(f,key.get)
      assertEquals(finished.size,1)
      assertEquals(finished.head.stage,Some(started))
      assertEquals(finished.head.state,State.Sealed)
    }
  }

  test("a new fence for identical bytes keeps the version and replaces the earlier token") {
    val config=Fixtures.config()
    backend.use(config,SpaceForm.Piece) { f =>
      f.archive.ingest(Owner,request(PiecesPreparation.WorkingRows+23,None,0))
      val old=claim(f,config)
      val supplied=rows(old,2,List(1.0,0.0,0.0))
      val uncertain=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("lost preparation commit response"))
      assert(intercept[StorageFailure](f.afterCommit(() => throw uncertain)(f.archive.publishProblems(old,supplied))) eq uncertain)
      val key=Key(old.sessionId,f.staged(old))
      val token=history(f,key).last.stage.get
      f.expire(old)
      val next=claim(f,config)
      assertEquals(next.runId,old.runId)
      assertNotEquals(next.fence,old.fence)
      assert(f.archive.publishProblems(next,supplied))
      val attempts=history(f,key)
      assertEquals(attempts.map(_.version),Vector(Some(token.version)))
      assertEquals(attempts.map(_.state),Vector(State.Sealed))
      assertEquals(attempts.head.number,2)
      assertNotEquals(attempts.last.stage,Some(token))
      assertEquals(intercept[RetrievalError](f.joined((_,index) => index.stageStatus(token))).code,"stale-claim")
    }
  }

  test("confirmed same-version replacements free room beyond the bounded history") {
    val config=Fixtures.config()
    backend.use(config,SpaceForm.Piece) { f =>
      f.archive.ingest(Owner,request(PiecesPreparation.WorkingRows+23,None,0))
      var current=claim(f,config)
      val supplied=rows(current,2,List(1.0,0.0,0.0))
      val interrupted=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("interrupted preparation"))
      var previous=Option.empty[Attempt]
      for(number <- 1 to AttemptsPerCandidate+1) {
        assert(intercept[StorageFailure](f.afterCommit(() => throw interrupted)(f.archive.publishProblems(current,supplied))) eq interrupted)
        val key=Key(current.sessionId,f.staged(current))
        val now=history(f,key).last
        assertEquals(now.number,number)
        previous.foreach { held =>
          assertEquals(now.key,held.key)
          assertEquals(now.version,held.version)
          assertNotEquals(now.request,held.request)
          assertEquals(intercept[RetrievalError](f.joined((_,index) => index.stageStatus(held.stage.get))).code,"stale-claim")
        }
        previous=Some(now)
        f.indexing(false); f.indexing(true)
        val next=claim(f,config)
        assertEquals(next.runId,current.runId)
        current=next
      }
      assert(f.archive.publishProblems(current,supplied))
      assertEquals(history(f,previous.get.key).last.state,State.Sealed)
    }
  }

  test("the journal commits each seal page even when both leaves fit the row budget together") {
    val config=Fixtures.config()
    backend.use(config,SpaceForm.Piece) { f =>
      val count=PiecesPreparation.WorkingRows/2+20
      f.archive.ingest(Owner,request(count,None,0))
      val current=claim(f,config)
      val checkpoints=Vector.newBuilder[(Int,Int,State)]
      assert(f.afterCommit(() => {
        val attempt=history(f,Key(current.sessionId,f.staged(current))).last
        checkpoints+=((attempt.appended.next,attempt.checked,attempt.state))
      })(f.archive.publishProblems(current,rows(current,count,List(1.0,0.0,0.0)))))
      val Vector((first,0,State.Preparing),second,last)=checkpoints.result(): @unchecked
      assert(first>0 && first<count)
      assertEquals(second,(count,first,State.Preparing))
      assertEquals(last,(count,count,State.Sealed))
    }
  }

  test("a damaged vector read after P3 records only vector and leaves the legacy publication intact") {
    val config=Fixtures.config()
    backend.use(config,SpaceForm.Piece) { f =>
      val snapshot=f.archive.ingest(Owner,request(4,None,0))
      val current=claim(f,config)
      assert(f.readWithFault(ReaderFault.NonFinite)(f.archive.publishProblems(current,rows(current,4,List(1.0,0.0,0.0)))))
      val view=f.archive.session(Owner,snapshot.sessionId).view
      val key=Key(snapshot.sessionId,view.generationId.get)
      val attempt=history(f,key).last
      assertEquals(attempt.reason,Some(Reason.Vector))
      assertEquals(attempt.state,State.NotIndexable)
      assertEquals(attempt.stage,None)
      assertEquals(f.archive.pageChunks(Owner,snapshot.sessionId,0,10,None).total,4)
    }
  }

  for(fault <- List(ReaderFault.OverCount,ReaderFault.Oversized)) test(s"$fault preflight or indivisible refusal leaves the legacy switch intact") {
    val config=Fixtures.config()
    backend.use(config,SpaceForm.Piece) { f =>
      val source=f.archive.ingest(Owner,request(1,None,0))
      val current=claim(f,config)
      assert(f.readWithFault(fault)(f.archive.publishProblems(current,rows(current,1,List(1.0,0.0,0.0)))))
      val legacy=f.archive.pageChunks(Owner,source.sessionId,0,10,None)
      assertEquals(legacy.chunks.map(_.text),List(finding(0)))
      val key=Key(source.sessionId,legacy.view.generationId.get)
      val actual=history(f,key).last
      val reason=if(fault==ReaderFault.OverCount) Some(Reason.Count) else Option.when(f.byteCeiling)(Reason.Piece)
      assertEquals(actual.reason,reason)
      assertEquals(actual.state,if(reason.nonEmpty) State.NotIndexable else State.Sealed)
      f.joined { (_,index) =>
        checkUninstalled(index,source.sessionId)
        reason match {
          case Some(Reason.Count) => assertEquals(actual.stage,None)
          case Some(Reason.Piece) =>
            // Its earlier unit committed a draft and begin. Refusing the leaf must keep that open reference.
            assertEquals(index.stageStatus(actual.stage.get).appended,StageProgress.Empty)
          case _ => assertEquals(index.stageStatus(actual.stage.get).verification,Some(SealProgress(1,true)))
        }
      }
    }
  }

  test("an executable claim under the other profile publishes only its legacy pieces") {
    val config=Fixtures.config()
    val (catalog,earlier)=alternate(config)
    backend.withAlternate(config,catalog) { f =>
      f.retarget(earlier.profile,1L)
      val source=f.archive.ingest(Owner,request(1,None,0))
      val current=f.archive.claim(Set(earlier.profile),ClaimScope.Owner(Owner),300).get
      assert(f.archive.publishProblems(current,rows(current,1,List(1.0,0.0,0.0))))
      val view=f.archive.session(Owner,source.sessionId).view
      val attempt=history(f,Key(source.sessionId,view.generationId.get)).last
      assertEquals(attempt.reason,Some(Reason.Profile))
      assertEquals(attempt.description,None)
      assertEquals(attempt.stage,None)
      assertEquals(f.archive.pageChunks(Owner,source.sessionId,0,10,None).total,1)
    }
  }

  private def streamed(f: PiecesPreparationContract.Fixture,config: Config,behind: Option[Claim])(publish: (Claim,ProblemRows) => Boolean): Unit = {
    var result=Option.empty[scala.util.Try[Boolean]]
    val capture=new ForwardingArchive(f.archive) {
      override def claim(profiles: Set[String],scope: ClaimScope,leaseSeconds: Int,large: LargeJobs): Option[Claim] =
        behind.fold(super.claim(profiles,scope,leaseSeconds,large))(held => f.overlapping(held)(super.claim(profiles,scope,leaseSeconds,large)))
      override def publishProblems(claim: Claim,rows: ProblemRows): Boolean = {
        val answer=scala.util.Try(publish(claim,rows))
        result=Some(answer)
        answer.get
      }
    }
    val vectors=new Embedder {
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.pure(List.fill(text.size)(List(1.0,0.0,0.0)))
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
    }
    val processed=ModelFixtures.worker(capture,new PublicationFixtures.Scripted,vectors,config,new WorkerLog().logger).once.unsafeRunSync()
    assert(processed)
    result.get.get
    ()
  }

  for(replaceParent <- List(false,true)) test(if(replaceParent) "a replaced parent abandons the still-leased incremental stage"
    else "incremental legacy publication seals the whole logical version") {
    val base=Fixtures.config()
    val config=base.copy(indexing=base.indexing.copy(incrementalPublication=true,metadataHorizonWindows=2))
    backend.use(config,SpaceForm.Piece) { f =>
      val count=PiecesPreparation.WorkingRows+ProblemPassages.maximumWindowFragments
      val request=PublicationFixtures.request(PublicationFixtures.dense(count))
      val first=f.archive.ingest(Owner,request)
      streamed(f,config,None)(f.archive.publishProblems)
      val parent=f.archive.session(Owner,first.sessionId).view
      def append(extra: Int,previous: Int): Unit = {
        f.archive.ingest(Owner,PublicationFixtures.request(PublicationFixtures.dense(count+extra),Some(request.source),previous))
        ()
      }
      append(1,1)
      val middle=Option.when(replaceParent)(claim(f,config))
      middle.foreach(_ => append(2,2))
      streamed(f,config,middle) { (candidate,supplied) =>
        assertEquals(supplied.parent.map(_.generation),parent.generationId)
        var held=Option.empty[Attempt]
        if(replaceParent) {
          assert(!f.afterCommit(() => if(held.isEmpty) {
            held=history(f,Key(candidate.sessionId,f.staged(candidate))).lastOption
            f.archive.discardCheckpoints(candidate,IndexingStage.Embedding,0)
            val other=middle.get
            assert(f.competing.publishProblems(other,rows(other,1,List(1.0,0.0,0.0))))
          })(f.archive.publishProblems(candidate,supplied)))
          assertEquals(f.job(candidate.jobId),JobState.Running)
          assert(f.abandoned(held.get.key))
          assertEquals(f.archive.session(Owner,first.sessionId).view.revision,2)
          assertEquals(history(f,held.get.key),Vector(held.get))
          false
        } else {
          val before=f.legacy(candidate.sessionId,"dense finding 0")
          assert(before.nonEmpty)
          assert(f.removedTagsPage {
            f.afterCommit(() => {
              val key=Key(candidate.sessionId,f.staged(candidate))
              if(history(f,key).last.state==State.Sealed) {
                assertEquals(f.archive.session(Owner,candidate.sessionId).view,parent)
                assertEquals(f.legacy(candidate.sessionId,"dense finding 0"),before)
                val actual=f.read(_.plan(PublicationPieces.candidate(candidate)))
                assert(actual.ranges.exists(_.kind==PublicationPieces.RangeKind.Inherited))
                held=Some(receipt(f,candidate,key))
              }
            })(f.archive.publishProblems(candidate,supplied))
          })
          val after=f.legacy(candidate.sessionId,"dense finding 0")
          assertEquals(after,before.map((_,id) => (ContentView(2,Some(held.get.key.candidate)),id)))
          f.joined((_,index) => checkUninstalled(index,candidate.sessionId))
          assertEquals(f.archive.session(Owner,first.sessionId).view,ContentView(2,Some(held.get.key.candidate)))
          assertEquals(held.get.appended.next,count+1)
          true
        }
      }
    }
  }

  test("a newer published revision supersedes a still-leased candidate after preparation starts") {
    val config=Fixtures.config()
    backend.use(config,SpaceForm.Piece) { f =>
      val source=request(2*PiecesPreparation.WorkingRows+7,None,0)
      val receipt=f.archive.ingest(Owner,source)
      val old=claim(f,config)
      val supplied=rows(old,2,List(1.0,0.0,0.0))
      var earlier=Option.empty[Attempt]
      var newer=Option.empty[ContentView]
      assert(!f.afterCommit(() => if(earlier.isEmpty) {
        earlier=history(f,Key(old.sessionId,f.staged(old))).lastOption
        f.archive.discardCheckpoints(old,IndexingStage.Embedding,0)
        f.archive.ingest(Owner,request(2,Some(source.source),1))
        val next=f.overlapping(old)(claim(f,config))
        assertEquals(next.revision,2)
        assert(f.competing.publishProblems(next,rows(next,2,List(1.0,0.0,0.0))))
        newer=Some(f.archive.session(Owner,receipt.sessionId).view)
      })(f.archive.publishProblems(old,supplied)))
      assertEquals((f.job(old.jobId),f.verdict(old.jobId)),(JobState.Failed,Some(Jobs.supersededRevision)))
      assertEquals(f.archive.session(Owner,receipt.sessionId).view,newer.get)
      assertEquals(history(f,earlier.get.key),Vector(earlier.get))
    }
  }

  for(change <- List("lease","sweep","target","off/on","W")) test(s"$change ends the earlier preparation authority") {
    val config=Fixtures.config()
    backend.use(config,SpaceForm.Piece) { f =>
      f.archive.ingest(Owner,request(2*PiecesPreparation.WorkingRows+7,None,0))
      val current=claim(f,config)
      val offered=rows(current,2,List(1.0,0.0,0.0))
      var held=Option.empty[Attempt]
      assert(!f.afterCommit(() => if(held.isEmpty) {
        held=history(f,Key(current.sessionId,f.staged(current))).lastOption
        change match {
          case "sweep" => f.sweep(current)
          case "lease" => f.expire(current)
          case "target" => f.retarget(current.profile,current.targetEpoch+1)
          case "off/on" => f.indexing(false); f.indexing(true)
          case "W" => f.archive.discardCheckpoints(current,IndexingStage.Embedding,0)
        }
      })(f.archive.publishProblems(current,offered)))
      val earlier=held.get
      assertEquals(earlier.state,State.Preparing)
      assertEquals(history(f,earlier.key),Vector(earlier))
      assertEquals(f.archive.session(Owner,current.sessionId).view.generationId,None)
      if(change=="W") {
        assert(f.archive.publishProblems(current,rows(current,2,List(0.0,1.0,0.0))))
        val attempts=history(f,earlier.key)
        assertEquals(attempts.size,2)
        assertEquals(attempts.head,earlier)
        assertNotEquals(attempts.last.version,earlier.version)
        assertEquals(attempts.last.state,State.Sealed)
      }
    }
  }
}
