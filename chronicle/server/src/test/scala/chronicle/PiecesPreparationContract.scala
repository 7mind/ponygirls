package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.api.{ContentView,IngestRequest,JobState,SearchFilter,SearchMode,SearchQuery,SourceIdentity}
import java.util.UUID
import scala.concurrent.duration.*
import ponygirls.retrieval.*

/** Judge the call inside the fixture, then also check that the fixture propagated its outcome. */
private[chronicle] object ProductCall extends munit.Assertions {
  def originates(error: Throwable, supplied: Throwable): Boolean = {
    val visited=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap[Throwable,java.lang.Boolean]())
    Iterator.iterate(error)(_.getCause).takeWhile(cause => cause!=null && visited.add(cause)).exists(_ eq supplied)
  }

  // Limit: this witnesses that SOME switch refused as raced, not that the publication under test reached its own
  // check: a fixture that runs a second real switch inside its callback and lets that refusal escape also passes.
  def switchRace(error: Throwable): Boolean = error match {
    case failure: StorageFailure => failure.origin.isInstanceOf[PiecesSwitch.Raced]
    case _ => false
  }

  def failed[E <: Throwable: scala.reflect.ClassTag](wrap: (() => Boolean) => Any)(work: => Any)(witness: => Unit): E = {
    var observed=Option.empty[E]
    var calls=0
    val propagated=intercept[E] {
      wrap(() => {
        calls+=1
        val error=intercept[E](work)
        witness
        observed=Some(error)
        throw error
      })
    }
    val error=observed.getOrElse(fail("the fixture did not run the failing product call"))
    assertEquals(calls,1)
    assert(propagated eq error)
    error
  }

  def returned[A](wrap: (() => A) => A)(work: => A)(witness: => Unit): A = {
    var observed=Option.empty[A]
    var calls=0
    val propagated=wrap(() => {
      calls+=1
      val answer=work
      witness
      observed=Some(answer)
      answer
    })
    val answer=observed.getOrElse(fail("the fixture did not run the returning product call"))
    assertEquals(calls,1)
    assertEquals(propagated,answer)
    answer
  }
}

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
  enum SwitchStop { case Written, Committed }
  enum ReaderFault { case Absent, NonFinite, OverCount, Oversized }
  // The text is both a body and a segment; PostgreSQL's 8 MiB leaf cannot hold it alone.
  lazy val WidePiece: String = " "*(4*1024*1024)+"very wide piece"
  trait Fixture {
    def archive: SessionArchive & SessionReads
    def competing: SessionArchive
    def legacy(id: UUID,text: String): List[(ContentView,UUID)]
    def removedTagsPage(work: => Boolean): Boolean
    def traceCarry(trace: PiecesCarryFixture.Trace)(work: => Boolean): Boolean
    def read[A](work: PublicationPieces => A): A
    def joined[A](work: (Journal,RetrievalUnit) => A): A
    /** Test-only stops, on the actual retrieval mutation or just before the journal write. */
    def interrupted(step: Step,nth: Int)(work: => Boolean): Boolean
    /** Observe a commit, then run a fixture action before the next unit or legacy switch. */
    def afterCommit(action: () => Unit)(work: => Boolean): Boolean
    /** Reproduce publication by the preparation-only build, leaving its committed seal uninstalled. */
    def withoutIndexInstall(work: => Boolean): Boolean
    def withoutPreparation(work: => Boolean): Boolean
    def fill(session: UUID,limit: Int): PiecesFill.Outcome
    def fillFrom(archive: SessionArchive,session: UUID,limit: Int): PiecesFill.Outcome
    def withFill[A](setup: PiecesFillFixture.Hooks)(work: => A): A
    /** Keep the real fill and observation. A native override must reach the install and receipt in
      * the overlay, then prove no control write was submitted; an unchanged read after a lost reply is not proof. */
    def abortFillBeforeSubmit[A](hooks: PiecesFillFixture.Hooks,failure: StorageFailure)(work: => A): A = {
      hooks.installFailure=Some(failure)
      withFill(hooks)(work)
    }
    def verifyLane(candidate: SessionArchive,settings: Config): SearchVerify.Lane
    def verifyWrite[A](work: (RetrievalUnit,RetrievalUnit) => A): A
    def verifyJoined[A](work: (Journal,RetrievalUnit) => A): A = joined(work)
    def verifyPlantHead(heads: RetrievalUnit,owner: String,id: UUID,revision: Int,request: IngestRequest): Unit =
      HeadDualWrite.install(heads,owner,id,revision,request,None)
    def verifyDescriptionRequest(attempt: Attempt): String = UUID.randomUUID().toString
    def verifyOwners: OwnerMutations
    def shared: SearchIndex
    def purgeFilled(session: UUID): Unit
    def retireFilled(generation: UUID): Unit
    def addFillTail(key: PiecesPreparationJournal.Key): Unit
    def overlapFillOrigins(origin: PiecesPreparationJournal.Key,current: PiecesPreparationJournal.Key): Unit
    def attemptsUsed(job: UUID): Int
    def catchInsideSwitch(continued: () => Unit)(work: => Boolean): Boolean
    def atSwitch(stop: SwitchStop)(action: () => Unit)(work: => Boolean): Boolean
    /** Abort the real publication switch before submission. Signal reached at the injected fault,
      * not from recovery, and leave the fresh observation to the switch. */
    def abortPublicationBeforeSubmit(failure: StorageFailure)(reached: () => Unit)(work: => Boolean): Boolean =
      atSwitch(SwitchStop.Written)(() => { reached(); throw failure })(work)
    def limitCount(limit: Int)(work: => Boolean): Boolean
    /** Plant the damage of a recorded terminal attempt: the stored `recorded` with only its reason `reason`. The default is the
      * journal's own write; a store whose journal refuses to rewrite a terminal attempt arranges it natively. The caller reads
      * the whole changed attempt back before it publishes. */
    def damageReason(recorded: Attempt,reason: Reason): Unit = joined((journal,_) => journal.record(recorded.copy(reason=Some(reason)),None))
    def refuseSingleton(work: => Boolean): Boolean
    def reindex: OwnerReindex
    def retirements: Int
    def heldIndex[A](work: RetrievalUnit => A): A
    def readIndex[A](work: (RetrievalReads,RetrievalReads) => A): A
    def expireAtCompletion(claim: Claim)(work: => Boolean): Boolean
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

    // Job transition contract: observe the journal and both namespaces in a single owning unit.
    def readTransition[A](work: (Journal,RetrievalReads,RetrievalReads,AnyRef) => A): A
    def observeTransitionWrites[A](observe: (String,String) => Unit)(work: => A): A
    def transitionJob(id: UUID): TransitionJob
    def positionTransitionHold(claim: Claim,pastEnd: Boolean): Unit
    def loseTransitionRecord[A](provider: Boolean)(work: SessionArchive => A): A
    def transitionAuth: Auth
    def startTransitionProfile(config: Config): (SessionArchive,Auth)
  }
  trait Backend {
    def forms: List[SpaceForm]
    /** These held cases exercise evidence, not the shared-text representation itself. */
    def heldEvidenceForm: SpaceForm = if(forms.contains(SpaceForm.Text)) SpaceForm.Text else SpaceForm.Piece
    def pieceCountSealCursor: Boolean
    def use(config: Config,form: SpaceForm)(work: Fixture => Unit): Unit
    def withAlternate(config: Config,catalog: IndexProfileCatalog)(work: Fixture => Unit): Unit
  }
  // The current public deployment builder builds one executable profile. Give both production archives
  // the same two-profile catalog in this fixture, without adding a product switch for the test.
  private def withProfile(config: Config,alternate: Config): (IndexProfileCatalog,IndexProfile) = {
    val preferred=IndexProfileCatalog.current(config).preferred
    val earlier=IndexProfileCatalog.current(alternate).preferred
    val constructor=classOf[IndexProfileCatalog].getDeclaredConstructors.find(_.getParameterCount==2).get
    constructor.setAccessible(true)
    (constructor.newInstance(List(preferred,earlier),preferred).asInstanceOf[IndexProfileCatalog],earlier)
  }
  def alternate(config: Config): (IndexProfileCatalog,IndexProfile) =
    withProfile(config,config.copy(embedding=config.embedding.copy(revision="earlier-test-space")))
  def alternateAnnotation(config: Config): (IndexProfileCatalog,IndexProfile) =
    withProfile(config,config.copy(annotation=config.annotation.copy(model="earlier-test-annotation")))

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

  // Job transition contract.
  final case class TransitionJob(state: JobState,run: UUID,fence: Long,indexingEpoch: Long,until: Option[java.time.Instant])
}

abstract class PiecesPreparationContract(backend: PiecesPreparationContract.Backend) extends munit.FunSuite {
  import PiecesPreparationContract.*
  import PiecesPreparationJournal.*
  override val munitTimeout=2.minutes

  /** The joint replacement's faults every store arranges. A method, not a value: the constructor reads it while it registers the cases. */
  protected def jointFaults: List[String] = List("write refusal","final lease","lost rollback","lost commit","mixed recovery")

  private def lostPreparation[E <: Throwable: scala.reflect.ClassTag](f: PiecesPreparationContract.Fixture,supplied: E)(publish: => Boolean): Unit = {
    var events=0
    val failed=ProductCall.failed[E](run => f.afterCommit(() => { events+=1; throw supplied })(run()))(publish)(assertEquals(events,1))
    assert(failed eq supplied)
  }

  private def piecesQuery(id: UUID): RetrievalQuery = RetrievalQuery(SourceAdmission.Reader(Owner),"finding",RetrievalMode.Lexical,
    Vector.empty,false,0,10,EpochSeconds.fromInstant(MemoryStore.start),None,Some(SourceIds.of(Set(id.toString))))
  private final case class VisiblePieces(head: Option[ManifestHead],total: Long,hits: List[RetrievalHit])
  private val EmptyPieces=VisiblePieces(None,0L,Nil)
  private def visiblePieces(index: RetrievalReads,id: UUID): VisiblePieces = {
    val answer=index.search(piecesQuery(id),None)
    VisiblePieces(index.manifestHead(id.toString),answer.total,answer.hits)
  }
  private def checkUninstalled(index: RetrievalReads,id: UUID): Unit = {
    assertEquals(visiblePieces(index,id),EmptyPieces)
  }
  private def installed(f: PiecesPreparationContract.Fixture,attempt: Attempt): ManifestPin = {
    val saved=history(f,attempt.key).last
    f.readIndex { (index,_) =>
      val source=attempt.key.session.toString
      val actual=index.manifestRecords(None,16).find(_.source==source).get
      assertEquals(saved,attempt.copy(receipt=Some(Receipt.Installed(actual.head.pin))))
      assertEquals(actual.head.pin.version,attempt.version.get)
      assertEquals(actual.incarnation,attempt.binding.indexed.get.incarnation)
      assertEquals(actual.chunkCount,attempt.binding.count)
      assertEquals(actual.digest,attempt.binding.indexed.get.digest)
      assertEquals(index.stageStatus(attempt.stage.get).installed,Some(actual.head.pin))
      actual.head.pin
    }
  }
  private def history(f: PiecesPreparationContract.Fixture,key: Key): Vector[Attempt] = f.joined((journal,_) => journal.history(key))
  private final class ReadBack extends RuntimeException(null,null,false,false)
  private def receipt(f: PiecesPreparationContract.Fixture,claim: Claim,key: Key,before: VisiblePieces): Attempt = {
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
    if(backend.pieceCountSealCursor) assertEquals(attempt.checked,plan.count)
    assertEquals(attempt.pairs,pairs.size)
    // The port only exposes pairs of installed roots. Read them after a fixture-only install that always rolls back.
    intercept[ReadBack] {
      f.joined { (_,index) =>
        assertEquals(visiblePieces(index,key.session),before)
        val token=attempt.stage.get
        assertEquals(index.stageStatus(token),StageStatus(progress,Some(SealProgress(attempt.checked,true)),None))
        val pin=index.installStage(token)(Some(attempt.authority))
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
    f.readIndex((index,_) => assertEquals(visiblePieces(index,key.session),before))
    attempt
  }

  for(form <- backend.forms) test(s"$form: whole pieces, named metadata, several leaves, text first winner and empty seal") {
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
            observed=Some(receipt(f,current,key,EmptyPieces))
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
        installed(f,prepared)
        // Remove the queued newer head's job from the next fixture claim order.
        val newer=claim(f,config)
        assertEquals(newer.sessionId,current.sessionId)
        assert(f.archive.publishProblems(newer,rows(newer,0,List(1.0,0.0,0.0))))
      }
    }
  }

  // Limit: the captured classification is bound to the KIND of injected input, not to this interruption's own: a
  // fixture that rethrows a real failure it caught at another step is not told apart.
  test("begin, pair, leaf and seal refusals or a journal failure roll the index step back; replay seals the same token") {
    val config=Fixtures.config()
    backend.use(config,SpaceForm.Piece) { f =>
      f.archive.ingest(Owner,request(3*PiecesPreparation.WorkingRows+11,None,0))
      val current=claim(f,config)
      val offered=rows(current,300,List(1.0,0.0,0.0))
      var key=Option.empty[Key]
      for((step,nth) <- List((Step.Record,1),(Step.Pairs,1),(Step.Begin,1),(Step.Leaf,2),(Step.Seal,2))) {
        val error=ProductCall.failed[StorageFailure](run => f.interrupted(step,nth)(run()))(f.archive.publishProblems(current,offered))(())
        assertEquals(error.failureClass,StorageFailureClass.DeadlineExceeded)
        error.origin match {
          case RetrievalError("unavailable",_,Some(UnavailableReason.DeadlineExceeded)) => ()
          case _ => fail("the classified input was not the selected retrieval deadline")
        }
        key=Some(Key(current.sessionId,f.staged(current)))
        assertEquals(f.job(current.jobId),JobState.Running)
        if(step==Step.Begin) {
          val prefix=history(f,key.get).last
          assert(prefix.pairs>0 && prefix.pairs<prefix.binding.indexed.get.pairCount)
          assertEquals(prefix.stage,None)
        }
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
      lostPreparation(f,lost)(f.archive.publishProblems(current,offered))
      assertEquals(history(f,key.get).last.stage,Some(started))
      var projected=Option.empty[Attempt]
      assert(f.afterCommit(() => if(history(f,key.get).last.state==State.Sealed)
        projected=Some(receipt(f,current,key.get,EmptyPieces)))(f.archive.publishProblems(current,offered)))
      val finished=history(f,key.get)
      assertEquals(finished.size,1)
      assertEquals(finished.head.stage,Some(started))
      assertEquals(finished.head.state,State.Sealed)
      installed(f,projected.get)
    }
  }

  test("a new fence for identical bytes keeps the version and replaces the earlier token") {
    val config=Fixtures.config()
    backend.use(config,SpaceForm.Piece) { f =>
      f.archive.ingest(Owner,request(PiecesPreparation.WorkingRows+23,None,0))
      val old=claim(f,config)
      val supplied=rows(old,2,List(1.0,0.0,0.0))
      val uncertain=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("lost preparation commit response"))
      lostPreparation(f,uncertain)(f.archive.publishProblems(old,supplied))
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

  test("confirmed same-version replacements free open slots without a sweep") {
    val config=Fixtures.config()
    backend.use(config,SpaceForm.Piece) { f =>
      f.archive.ingest(Owner,request(PiecesPreparation.WorkingRows+23,None,0))
      var current=claim(f,config)
      val supplied=rows(current,2,List(1.0,0.0,0.0))
      val interrupted=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("interrupted preparation"))
      var previous=Option.empty[Attempt]
      for(number <- 1 to AttemptsPerCandidate+1) {
        lostPreparation(f,interrupted)(f.archive.publishProblems(current,supplied))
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
      assertEquals(f.joined((j,_) => j.openCount(previous.get.key)),0)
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
        val status=f.readIndex((i,_) => i.stageStatus(attempt.stage.get))
        assertEquals(status.appended,attempt.appended)
        assertEquals(status.verification.fold(0)(_.checked),attempt.checked)
        assertEquals(status.verification.exists(_.sealedVersion),attempt.state==State.Sealed)
        checkpoints+=((attempt.appended.next,attempt.checked,attempt.state))
      })(f.archive.publishProblems(current,rows(current,count,List(1.0,0.0,0.0)))))
      val pages=checkpoints.result()
      val (first,initial,state)=pages.head
      assert(first>0 && first<count)
      assertEquals((initial,state),(0,State.Preparing))
      assertEquals(pages.last._3,State.Sealed)
      pages.zip(pages.tail).foreach { case ((_,before,_),(appended,after,state)) =>
        assertEquals(appended,count)
        assert(after>before || (after==before && state==State.Sealed))
      }
      if(backend.pieceCountSealCursor) assertEquals(pages.tail,Vector((count,first,State.Preparing),(count,count,State.Sealed)))
    }
  }

  test("a damaged vector read after P3 records only vector and leaves the legacy publication intact") {
    val config=Fixtures.config()
    backend.use(config,SpaceForm.Piece) { f =>
      val snapshot=f.archive.ingest(Owner,request(4,None,0))
      val current=claim(f,config)
      assert(ProductCall.returned[Boolean](run => f.readWithFault(ReaderFault.NonFinite)(run()))(f.archive.publishProblems(current,rows(current,4,List(1.0,0.0,0.0))))(()))
      val view=f.archive.session(Owner,snapshot.sessionId).view
      val key=Key(snapshot.sessionId,view.generationId.get)
      val attempt=history(f,key).last
      assertEquals(attempt.reason,Some(Reason.Vector))
      assertEquals(attempt.state,State.NotIndexable)
      assertEquals(attempt.stage,None)
      assertEquals(f.archive.pageChunks(Owner,snapshot.sessionId,0,10,None).total,4)
    }
  }

  for(fault <- List(ReaderFault.OverCount,ReaderFault.Oversized)) test(s"$fault: distinguish a forged count from an indivisible refusal") {
    val config=Fixtures.config()
    backend.use(config,SpaceForm.Piece) { f =>
      val source=f.archive.ingest(Owner,request(1,None,0))
      val current=claim(f,config)
      if(fault==ReaderFault.OverCount) {
        // Both the integrity check and a substituted reader error can surface DomainError("internal", …).
        // readWithFault(fault)(work) exposes no reader callback to witness the returned count.
        val error=ProductCall.failed[DomainError](run => f.readWithFault(fault)(run()))(f.archive.publishProblems(current,rows(current,1,List(1.0,0.0,0.0))))(())
        assertEquals(error.code,"internal")
        assertEquals(f.job(current.jobId),JobState.Running)
        assertEquals(f.archive.session(Owner,source.sessionId).view.generationId,None)
        f.readIndex((index,_) => checkUninstalled(index,source.sessionId))
      } else {
        assert(ProductCall.returned[Boolean](run => f.readWithFault(fault)(run()))(f.archive.publishProblems(current,rows(current,1,List(1.0,0.0,0.0))))(()))
        val legacy=f.archive.pageChunks(Owner,source.sessionId,0,10,None)
        assertEquals(legacy.chunks.map(_.text),List(finding(0)))
        val key=Key(source.sessionId,legacy.view.generationId.get)
        val actual=history(f,key).last
        val reason=Option.when(f.byteCeiling)(Reason.Piece)
        assertEquals(actual.reason,reason)
        assertEquals(actual.state,if(reason.nonEmpty) State.NotIndexable else State.Sealed)
        reason match {
          case Some(Reason.Piece) =>
            f.readIndex((index,_) => checkUninstalled(index,source.sessionId))
            // The token stays journaled for bounded collection, but detach immediately fences it out.
            assertEquals(intercept[RetrievalError](f.joined((_,index) => index.stageStatus(actual.stage.get))).code,"stale-claim")
          case _ => f.readIndex((index,_) => assertEquals(index.stageStatus(actual.stage.get).installed.map(_.version),actual.version))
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

  test("an executable claim under another annotation profile in the same space publishes searchable index pieces") {
    val config=Fixtures.config()
    val (catalog,earlier)=alternateAnnotation(config)
    backend.withAlternate(config,catalog) { f =>
      f.retarget(earlier.profile,1L)
      val source=f.archive.ingest(Owner,request(1,None,0))
      val current=f.archive.claim(Set(earlier.profile),ClaimScope.Owner(Owner),300).get
      val vector=List(1.0,0.0,0.0)
      assert(f.archive.publishProblems(current,rows(current,1,vector)))
      val view=f.archive.session(Owner,source.sessionId).view
      val attempt=history(f,Key(source.sessionId,view.generationId.get)).last
      assertEquals(attempt.binding.profile,earlier.profile)
      val pin=installed(f,attempt)
      f.readIndex { (index,_) =>
        val query=piecesQuery(source.sessionId).copy(text="",mode=RetrievalMode.Semantic)
        val page=index.search(query,Some(vector))
        assertEquals(page.total,1L)
        assertEquals(page.hits.map(hit => (hit.id,hit.version,hit.chunk.text)),List((source.sessionId.toString,pin.version,finding(0))))
      }
    }
  }

  for(reason <- Reason.values; predecessor <- List(false,true)) test(s"$reason gap with predecessor=$predecessor detaches only pieces; next version opens normally") {
    val config=Fixtures.config()
    val (catalog,earlier)=alternate(config)
    backend.withAlternate(config,catalog) { f =>
      val source=request(1,None,0)
      val vector=List(1.0,0.0,0.0)
      if(reason==Reason.Profile && !predecessor) f.retarget(earlier.profile,1L)
      val first=f.archive.ingest(Owner,source)
      def submit(c: Claim): Boolean = f.archive.publishProblems(c,rows(c,1,vector))
      if(predecessor) {
        assert(submit(claim(f,config)))
        if(reason==Reason.Profile) f.retarget(earlier.profile,1L)
        f.archive.ingest(Owner,request(1,Some(source.source),1))
      }
      val id=first.sessionId.toString
      val before=f.readIndex((pieces,heads) => (pieces.incarnation(id),pieces.manifestHead(id),heads.manifestHead(id)))
      assertEquals(before._2.isDefined,predecessor)
      assert(before._3.nonEmpty)
      val gap=if(reason==Reason.Profile) f.archive.claim(Set(earlier.profile),ClaimScope.Owner(Owner),300).get else claim(f,config)
      reason match {
        case Reason.Count => assert(ProductCall.returned[Boolean](run => f.limitCount(0)(run()))(submit(gap))(()))
        case Reason.Piece => assert(ProductCall.returned[Boolean](run => f.refuseSingleton(run()))(submit(gap))(()))
        case Reason.Profile => assert(submit(gap))
        case Reason.Vector => assert(ProductCall.returned[Boolean](run => f.readWithFault(ReaderFault.NonFinite)(run()))(submit(gap))(()))
      }
      val view=f.archive.session(Owner,first.sessionId).view
      val attempt=history(f,Key(first.sessionId,view.generationId.get)).last
      assertEquals(attempt.binding.count,1)
      assertEquals(attempt.reason,Some(reason))
      val expected=Incarnation(if(predecessor) before._1.epoch+1 else before._1.epoch,false)
      assertEquals(attempt.receipt,Some(Receipt.NotIndexed(Option.when(predecessor)(Detached(before._1,before._2.map(_.pin))),expected)))
      assertEquals(f.job(gap.jobId),JobState.Complete)
      f.readIndex { (pieces,heads) =>
        checkUninstalled(pieces,first.sessionId)
        assertEquals(pieces.incarnation(id),expected)
        assertEquals(heads.manifestHead(id),before._3)
      }
      if(reason==Reason.Profile) f.retarget(config.profile,2L)
      f.archive.ingest(Owner,request(1,Some(source.source),gap.revision))
      assert(submit(claim(f,config)))
      val next=f.archive.session(Owner,first.sessionId).view.generationId.get
      val candidate=history(f,Key(first.sessionId,next)).last
      assertEquals(candidate.binding.indexed.get.expected,None)
      assertEquals(candidate.binding.indexed.get.incarnation,expected.copy(live=true))
      installed(f,candidate.copy(receipt=None))
    }
  }

  for(reason <- List(Reason.Piece,Reason.Count)) test(s"$reason gap cannot detach a headless successor incarnation") {
    val config=Fixtures.config()
    backend.use(config,SpaceForm.Piece) { f =>
      val source=request(1,None,0)
      val id=f.archive.ingest(Owner,source).sessionId
      def publish(c: Claim): Boolean = f.archive.publishProblems(c,rows(c,1,List(1.0,0.0,0.0)))
      assert(publish(claim(f,config)))
      val predecessor=f.readIndex((index,_) => index.incarnation(id.toString))
      f.archive.ingest(Owner,request(1,Some(source.source),1))
      val c=claim(f,config)
      val head=f.readIndex((_,heads) => heads.manifestHead(id.toString))
      var attempt=Option.empty[Attempt]
      var draft=Option.empty[DescriptionToken]
      val afterPrepare=() => if(draft.isEmpty) {
        val key=Key(id,f.staged(c))
        val terminal=history(f,key).last
        if(terminal.state==State.NotIndexable) {
          assertEquals(terminal.reason,Some(reason))
          attempt=Some(terminal)
          f.joined { (_,index) =>
            index.purgeManifest(id.toString,predecessor)
            val successor=index.createIncarnation(id.toString,Incarnation(predecessor.epoch+1,false))(true)
            draft=Some(index.beginDescription(DescriptionSpec(id.toString,successor,
              DescriptionTarget.Install("successor",None,Set(Owner)),"successor-draft",ManifestDescription(Vector.empty,Set.empty,true,false,None),1)))
          }
        }
      }
      assert(ProductCall.returned[Boolean](run => {
        def prepare=f.afterCommit(afterPrepare)(run())
        if(reason==Reason.Piece) f.refuseSingleton(prepare) else f.limitCount(0)(prepare)
      })(publish(c))(assert(draft.nonEmpty)))
      val held=attempt.get
      assertEquals(f.archive.session(Owner,id).view,ContentView(2,Some(held.key.candidate)))
      assertEquals(f.job(c.jobId),JobState.Complete)
      assertEquals(history(f,held.key).last,held.copy(receipt=Some(Receipt.NotIndexed(None,draft.get.incarnation))))
      f.readIndex { (index,heads) =>
        checkUninstalled(index,id)
        assertEquals(heads.manifestHead(id.toString),head)
      }
      f.joined { (_,index) =>
        assertEquals(index.incarnation(id.toString),draft.get.incarnation)
        assertEquals(index.appendDescription(draft.get,0,Vector(SessionProjection.Keys.publishedTag.pair("successor"))),1)
      }
    }
  }

  for(upgrade <- List(true,false)) test(if(upgrade) "count gap preserves the published predecessor's uninstalled seal"
    else "count gap preserves a superseded generation's headless draft") {
    val config=Fixtures.config()
    backend.use(config,SpaceForm.Piece) { f =>
      val source=request(if(upgrade) 1 else PiecesPreparation.WorkingRows+1,None,0)
      val id=f.archive.ingest(Owner,source).sessionId
      def publish(c: Claim): Boolean = f.archive.publishProblems(c,rows(c,1,List(1.0,0.0,0.0)))
      val older=claim(f,config)
      val earlier=if(upgrade) {
        assert(f.withoutIndexInstall(publish(older)))
        f.archive.session(Owner,id).view.generationId.get
      } else {
        val stop=new RuntimeException("stop after the first committed draft")
        lostPreparation(f,stop)(publish(older))
        f.expire(older)
        f.staged(older)
      }
      val key=Key(id,earlier)
      val old=history(f,key).last
      assertEquals(old.state,if(upgrade) State.Sealed else State.Preparing)
      assertEquals(old.receipt,None)
      val token=old.stage.get
      val incarnation=token.incarnation
      val uninstalled=f.readIndex { (index,_) =>
        checkUninstalled(index,id)
        assertEquals(index.incarnation(id.toString),incarnation)
        index.stageStatus(token)
      }
      f.archive.ingest(Owner,request(1,Some(source.source),1))
      if(!upgrade) assertEquals(f.verdict(older.jobId),Some(Jobs.supersededRevision))
      val head=f.readIndex((_,heads) => heads.manifestHead(id.toString))
      assert(head.nonEmpty)
      val gap=claim(f,config)
      assertEquals(gap.revision,2)
      var committed=0
      val lost=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("lost headless gap response"))
      // atSwitch can swallow the callback: an acknowledged commit has the same Boolean, receipt, job and pointer.
      // Recovery reads through the product's own unit, not a fixture read exposed by atSwitch(stop)(action)(work).
      val published=ProductCall.returned[Boolean](run => f.limitCount(0) {
        if(upgrade) f.atSwitch(SwitchStop.Committed)(() => { committed+=1; throw lost })(run()) else run()
      })(publish(gap))(if(upgrade) assertEquals(committed,1))
      assert(published)
      if(upgrade) assertEquals(committed,1)
      val view=f.archive.session(Owner,id).view
      assertEquals(view.revision,2)
      val refusal=history(f,Key(id,view.generationId.get)).last
      assertEquals(refusal.reason,Some(Reason.Count))
      assertEquals(refusal.binding.indexed,None)
      assertEquals(refusal.receipt,Some(Receipt.NotIndexed(None,incarnation)))
      assertEquals(f.job(gap.jobId),JobState.Complete)
      assertEquals(history(f,key).last,old)
      f.readIndex { (index,heads) =>
        checkUninstalled(index,id)
        assertEquals(index.incarnation(id.toString),incarnation)
        assertEquals(index.stageStatus(token),uninstalled)
        assertEquals(heads.manifestHead(id.toString),head)
      }
      f.archive.ingest(Owner,request(1,Some(source.source),2))
      assert(publish(claim(f,config)))
      val next=history(f,Key(id,f.archive.session(Owner,id).view.generationId.get)).last
      assertEquals(next.binding.indexed.get.incarnation,incarnation)
      assertEquals(next.binding.indexed.get.expected,None)
      val pin=installed(f,next.copy(receipt=None))
      f.readIndex { (index,_) =>
        val found=visiblePieces(index,id)
        assertEquals(found.head.map(_.pin),Some(pin))
        assertEquals(found.total,1L)
        assert(found.hits.nonEmpty)
      }
    }
  }

  test("a persisted refusal cannot substitute count for the vector reason preflight proves") {
    val config=Fixtures.config()
    backend.use(config,SpaceForm.Piece) { f =>
      val source=request(1,None,0)
      val id=f.archive.ingest(Owner,source).sessionId
      def publish(c: Claim): Boolean = f.archive.publishProblems(c,rows(c,1,List(1.0,0.0,0.0)))
      assert(publish(claim(f,config)))
      val previous=f.archive.session(Owner,id).view
      val before=f.readIndex((index,_) => visiblePieces(index,id))
      f.archive.ingest(Owner,request(1,Some(source.source),1))
      val c=claim(f,config)
      val stop=new RuntimeException("stop after refusing the non-finite vector")
      var events=0
      val stopped=ProductCall.failed[RuntimeException](run => f.readWithFault(ReaderFault.NonFinite) {
        f.afterCommit(() => { events+=1; throw stop })(run())
      })(publish(c))(assertEquals(events,1))
      assert(stopped eq stop)
      val key=Key(id,f.staged(c))
      val attempt=history(f,key).last
      assertEquals(attempt.reason,Some(Reason.Vector))
      val corrupt=attempt.copy(reason=Some(Reason.Count))
      f.damageReason(attempt,Reason.Count)
      assertEquals(history(f,key).last,corrupt)
      // Both the integrity check and a substituted reader error can surface DomainError("internal", …).
      // readWithFault(fault)(work) exposes no reader callback to witness the damaged vector.
      val failure=ProductCall.failed[DomainError](run => f.readWithFault(ReaderFault.NonFinite)(run()))(publish(c))(())
      assertEquals(failure.code,"internal")
      assertEquals(f.archive.session(Owner,id).view,previous)
      assertEquals(f.job(c.jobId),JobState.Running)
      assertEquals(history(f,key).last,corrupt)
      f.readIndex((index,_) => assertEquals(visiblePieces(index,id),before))
    }
  }

  for(fault <- jointFaults) test(s"joint replacement: $fault") {
    val config=Fixtures.config()
    backend.use(config,SpaceForm.Piece) { f =>
      val source=request(1,None,0)
      val receipt=f.archive.ingest(Owner,source)
      val id=receipt.sessionId.toString
      val root=claim(f,config)
      def publish(c: Claim): Boolean = f.archive.publishProblems(c,rows(c,1,List(1.0,0.0,0.0)))
      assert(publish(root))
      val previous=f.archive.session(Owner,root.sessionId).view
      val priorPin=f.readIndex((index,_) => index.manifestHead(id))
      val retirements=f.retirements
      val plan=f.reindex.preview(Owner)
      val cohort=UUID.randomUUID()
      f.reindex.apply(Owner,cohort,plan.targetProfile,plan.selectionHash,true)
      val c=claim(f,config)
      val untouched=f.reindex.status(Owner,cohort)
      val head=f.readIndex((_,heads) => heads.manifestHead(id))
      val unknown=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("simulated lost switch response"))
      val disconnected=StorageFailure(StorageFailureClass.Unavailable,Some("08006"),new RuntimeException("simulated disconnect after commit"))
      var events=0
      def failure(stop: SwitchStop,error: RetrievalError): StorageFailure = {
        val failed=ProductCall.failed[StorageFailure](run => f.atSwitch(stop)(() => { events+=1; throw error })(run()))(publish(c))(assertEquals(events,1))
        assert(ProductCall.originates(failed,error))
        failed
      }
      var prepared=Option.empty[Attempt]
      assertEquals(fault match {
        case "final lease" => ProductCall.returned[Boolean](run => f.expireAtCompletion(c)(run()))(publish(c))(())
        // atSwitch can swallow the callback: an acknowledged commit has the same Boolean, receipt, job and pointer.
        // Recovery reads through the product's own unit, not a fixture read exposed by atSwitch(stop)(action)(work).
        case "lost commit" => ProductCall.returned[Boolean](run => f.atSwitch(SwitchStop.Committed)(() => { events+=1; throw disconnected }) {
          f.afterCommit(() => {
            val key=Key(c.sessionId,f.staged(c))
            val at=history(f,key).last
            if(at.state==State.Sealed) prepared=Some(at)
          })(run())
        })(publish(c))(assertEquals(events,1))
        case "mixed recovery" =>
          var fromPublish=Option.empty[(StorageFailure,Int)]
          val propagated=intercept[StorageFailure] {
            f.atSwitch(SwitchStop.Committed)(() => {
              events+=1
              // A different committed operation changed the observed index state after the real switch.
              f.joined((_,index) => index.purgeManifest(id,index.incarnation(id)))
              throw unknown
            }) {
              val failed=intercept[StorageFailure](publish(c))
              fromPublish=Some(failed -> events)
              throw failed
            }
          }
          val (failed,reached)=fromPublish.getOrElse(fail("the fixture did not run the failing publication"))
          assertEquals(reached,1)
          assert(failed eq unknown)
          assert(propagated eq failed)
          false
        case "lost rollback" =>
          val failed=ProductCall.failed[StorageFailure](run => f.abortPublicationBeforeSubmit(unknown)(() => events+=1)(run()))(publish(c))(assertEquals(events,1))
          assertEquals(failed.failureClass,StorageFailureClass.ConflictWithWriter)
          assert(failed.origin eq unknown)
          false
        case "caught stale refusal" =>
          var continued=false
          val supplied=RetrievalError("stale-claim","refusal after index mutation")
          val refused=ProductCall.failed[StorageFailure](run => f.catchInsideSwitch(() => continued=true) {
            f.atSwitch(SwitchStop.Written)(() => { events+=1; throw supplied })(run())
          })(publish(c)) {
            assertEquals(events,1)
            assert(continued,"the switch must reach final completion after catching the refusal inside its scope")
          }
          assertEquals(refused.failureClass,StorageFailureClass.Fault)
          assert(ProductCall.originates(refused,supplied))
          false
        case _ =>
          assertEquals(failure(SwitchStop.Written,RetrievalError.unavailable(UnavailableReason.DeadlineExceeded)).failureClass,StorageFailureClass.DeadlineExceeded); false
      },fault=="lost commit")
      if(fault=="lost commit") {
        assertEquals(events,1)
        val at=prepared.get
        assertNotEquals(installed(f,at),priorPin.get.pin)
        assertEquals(f.archive.session(Owner,c.sessionId).view.generationId,Some(at.key.candidate))
        assertEquals(f.job(c.jobId),JobState.Complete)
        assertEquals(f.reindex.status(Owner,cohort).complete,1L)
        assert(f.retirements>retirements)
      } else if(fault=="mixed recovery") {
        assertEquals(events,1)
        assertNotEquals(f.archive.session(Owner,c.sessionId).view,previous)
        assertEquals(f.job(c.jobId),JobState.Complete)
        f.readIndex((index,_) => checkUninstalled(index,c.sessionId))
      } else {
        if(fault!="final lease") assertEquals(events,1)
        assertEquals(f.archive.session(Owner,c.sessionId).view,previous)
        assertEquals(f.job(c.jobId),JobState.Running)
        assertEquals(f.reindex.status(Owner,cohort),untouched)
        assertEquals(f.retirements,retirements)
        val key=Key(c.sessionId,f.staged(c))
        val at=history(f,key).last
        assertEquals(at.receipt,None)
        f.readIndex { (index,_) =>
          assertEquals(index.manifestHead(id),priorPin)
          assertEquals(index.stageStatus(at.stage.get).installed,None)
        }
      }
      assertEquals(f.readIndex((_,heads) => heads.manifestHead(id)),head)
    }
  }

  for(change <- List("W","epoch","target","incarnation","metadata")) test(s"a sealed attempt cannot switch after $change changes its witness or authority") {
    val config=Fixtures.config()
    backend.use(config,SpaceForm.Piece) { f =>
      val source=request(1,None,0)
      val first=f.archive.ingest(Owner,source)
      if(change=="metadata") {
        val firstClaim=claim(f,config)
        assert(f.archive.publishProblems(firstClaim,rows(firstClaim,1,List(1.0,0.0,0.0))))
        f.archive.ingest(Owner,request(1,Some(source.source),1))
      }
      val previous=f.archive.session(Owner,first.sessionId).view
      val c=claim(f,config)
      val id=c.sessionId.toString
      var changedHead=Option.empty[ManifestHead]
      var jobAfterChange=Option.empty[JobState]
      var prepared=Option.empty[Attempt]
      def duringPublish(run: () => Boolean): Boolean = f.afterCommit(() => if(prepared.isEmpty) {
        val key=Key(c.sessionId,f.staged(c))
        val at=history(f,key).last
        if(at.state==State.Sealed) {
          prepared=Some(at)
          change match {
            case "W" => f.archive.discardCheckpoints(c,IndexingStage.Embedding,0)
            case "epoch" => f.indexing(false); f.indexing(true)
            case "target" => f.retarget(c.profile,c.targetEpoch+1)
            case "incarnation" => f.joined((_,index) => index.purgeManifest(id,at.binding.indexed.get.incarnation))
            case _ => f.joined { (_,index) =>
              val prior=index.manifestHead(id).get
              index.describeManifest(id,prior,ManifestDescription(Vector.empty,Set.empty,true,false,None))
              changedHead=index.manifestHead(id)
              assertEquals(changedHead.map(_.pin),Some(prior.pin))
              assertNotEquals(changedHead,Some(prior))
            }
          }
          jobAfterChange=Some(f.job(c.jobId))
        }
      })(run())
      def publish=f.archive.publishProblems(c,rows(c,1,List(1.0,0.0,0.0)))
      if(Set("W","incarnation","metadata")(change)) {
        val failed=ProductCall.failed[StorageFailure](duringPublish)(publish)(assert(jobAfterChange.nonEmpty))
        assertEquals(failed.failureClass,StorageFailureClass.ConflictWithWriter)
        assert(ProductCall.switchRace(failed))
      } else assert(!ProductCall.returned[Boolean](duringPublish)(publish)(assert(jobAfterChange.nonEmpty)))
      val at=prepared.get
      assertEquals(history(f,at.key).last,at)
      assertEquals(f.archive.session(Owner,c.sessionId).view,previous)
      assertEquals(Some(f.job(c.jobId)),jobAfterChange)
      f.readIndex((index,_) => assertEquals(index.manifestHead(id),changedHead))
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
          val replaced=ProductCall.returned[Boolean](run => f.afterCommit(() => if(held.isEmpty) {
            held=history(f,Key(candidate.sessionId,f.staged(candidate))).lastOption
            f.archive.discardCheckpoints(candidate,IndexingStage.Embedding,0)
            val other=middle.get
            assert(f.competing.publishProblems(other,rows(other,1,List(1.0,0.0,0.0))))
          })(run()))(f.archive.publishProblems(candidate,supplied))(assert(held.nonEmpty))
          assert(!replaced)
          assertEquals(f.job(candidate.jobId),JobState.Running)
          assert(f.abandoned(held.get.key))
          assertEquals(f.archive.session(Owner,first.sessionId).view.revision,2)
          assertEquals(history(f,held.get.key),Vector(held.get))
          false
        } else {
          val before=f.legacy(candidate.sessionId,"dense finding 0")
          assert(before.nonEmpty)
          val previousPieces=f.readIndex((index,_) => visiblePieces(index,candidate.sessionId))
          val predecessor=history(f,Key(candidate.sessionId,parent.generationId.get)).last
          assertEquals(predecessor.receipt,Some(Receipt.Installed(previousPieces.head.get.pin)))
          assertEquals(previousPieces.total,1L)
          assert(previousPieces.hits.nonEmpty)
          assert(f.removedTagsPage {
            f.afterCommit(() => {
              val key=Key(candidate.sessionId,f.staged(candidate))
              if(history(f,key).last.state==State.Sealed) {
                assertEquals(f.archive.session(Owner,candidate.sessionId).view,parent)
                assertEquals(f.legacy(candidate.sessionId,"dense finding 0"),before)
                val actual=f.read(_.plan(PublicationPieces.candidate(candidate)))
                assert(actual.ranges.exists(_.kind==PublicationPieces.RangeKind.Inherited))
                held=Some(receipt(f,candidate,key,previousPieces))
              }
            })(f.archive.publishProblems(candidate,supplied))
          })
          val after=f.legacy(candidate.sessionId,"dense finding 0")
          assertEquals(after,before.map((_,id) => (ContentView(2,Some(held.get.key.candidate)),id)))
          installed(f,held.get)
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
      val published=ProductCall.returned[Boolean](run => f.afterCommit(() => if(earlier.isEmpty) {
        earlier=history(f,Key(old.sessionId,f.staged(old))).lastOption
        f.archive.discardCheckpoints(old,IndexingStage.Embedding,0)
        f.archive.ingest(Owner,request(2,Some(source.source),1))
        val next=f.overlapping(old)(claim(f,config))
        assertEquals(next.revision,2)
        assert(f.competing.publishProblems(next,rows(next,2,List(1.0,0.0,0.0))))
        newer=Some(f.archive.session(Owner,receipt.sessionId).view)
      })(run()))(f.archive.publishProblems(old,supplied))(assert(newer.nonEmpty))
      assert(!published)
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
      def duringPreparation(run: () => Boolean): Boolean = f.afterCommit(() => if(held.isEmpty) {
        held=history(f,Key(current.sessionId,f.staged(current))).lastOption
        change match {
          case "sweep" => f.sweep(current)
          case "lease" => f.expire(current)
          case "target" => f.retarget(current.profile,current.targetEpoch+1)
          case "off/on" => f.indexing(false); f.indexing(true)
          case "W" => f.archive.discardCheckpoints(current,IndexingStage.Embedding,0)
        }
      })(run())
      def publish=f.archive.publishProblems(current,offered)
      if(change=="W") {
        val failed=ProductCall.failed[StorageFailure](duringPreparation)(publish)(assert(held.nonEmpty))
        assertEquals(failed.failureClass,StorageFailureClass.ConflictWithWriter)
        assert(ProductCall.switchRace(failed))
      } else assert(!ProductCall.returned[Boolean](duringPreparation)(publish)(assert(held.nonEmpty)))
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

/** The store's switch reaches its final completion inside the scope whose commit-time guard refuses: a refusal caught inside
  * the scope still lets the switch write its last row, and only the guard stops the commit. This adds the case that arranges it. */
trait SwitchReachesFinalCompletionInsideGuardedScope extends PiecesPreparationContract {
  override protected def jointFaults: List[String] = List("write refusal","caught stale refusal","final lease","lost rollback","lost commit","mixed recovery")
}
