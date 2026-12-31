package chronicle

import java.time.Instant
import java.util.UUID
import java.util.concurrent.{CountDownLatch,TimeUnit}
import java.util.concurrent.atomic.AtomicInteger
import ponygirls.auth.{IndexingChoice,IndexingPolicy,IndexingPreference,IndexingService}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule

abstract class SearchUnitsContract extends munit.FunSuite {
  protected val owner = "a"
  protected val member = "b"
  protected val disabled = "c"
  protected val indexing = IndexingPolicy(defaultEnabled=true,allowOptIn=true,allowOptOut=true)
  private val word = "plum"
  private val field = SessionProjection.Keys.project
  private val value = "synthetic project"
  private val authority = ManifestAuthority("search-units-fixture",None)

  protected final case class Session(id: UUID,indexId: String,previous: Int,current: Int,group: UUID,invitation: UUID)
  protected def seed(archive: SessionArchive,groups: OwnerMutations): Session = {
    val request=Fixtures.snapshot()
    val first=archive.ingest(owner,request)
    val second=archive.ingest(owner,request.copy(requestId=UUID.randomUUID(),expectedRevision=first.revision))
    val group=UUID.randomUUID(); val invitation=UUID.randomUUID()
    groups.mutate(owner) { unit => unit.created(group,"search-units group"); unit.invited(invitation,group,member) }
    Session(first.sessionId,UUID.randomUUID().toString,first.revision,second.revision,group,invitation)
  }
  protected trait ReadingRows {
    def revision: Int
    def preference: IndexingPreference
    def memberJoined: Boolean
  }
  protected trait WritingRows extends ReadingRows {
    def switchRevision(): Unit
    def joinMember(): Unit
  }
  protected type Reader[A] = (ReadingRows,AccountReading,RetrievalReads,RetrievalReads) => A
  protected type Writer[A] = (WritingRows,AccountUnit,RetrievalUnit,RetrievalUnit) => A
  protected trait JointStore {
    def port: SearchUnits
    def accounts: AccountUnits
    def archive: SessionArchive
    def session: Session
    def profile: RetrievalProfile
    def read[A](work: Reader[A]): A
    def readFromAnotherHandle[A](work: Reader[A]): A
    def write[A](work: Writer[A]): A
    /** Observe that the reader has either taken its snapshot or is excluded from it by the writer. */
    def observerAtBoundary(thread: Thread,inSnapshot: CountDownLatch): Unit
    /** Pause the reader at the store's revocation boundary, before its fresh epoch check. */
    def pauseBeforeFence[A](work: Reader[A])(pause: () => Unit): A
  }
  protected def fixture(run: JointStore => Unit): Unit

  private final case class HeldSource(header: HeldPublication,chunk: InputChunk,components: List[Double])
  private final case class HeldCopy(source: HeldSource,binding: RestoreSpec,part: RestorePart) {
    def progress: StageProgress = StageProgress(source.header.chunkCount,source.header.contentDigest)
    def proof: HeldProof = _ == HeldAccess.Import(binding)
  }

  private def heldStage(pieces: RetrievalUnit,id: String,version: String,mode: ManifestMode,progress: StageProgress): StageSpec = {
    val life=pieces.createIncarnation(id,pieces.incarnation(id))(true)
    val owners=Set(owner)
    val header=ManifestDescription(Vector.empty,Set(s"o:$owner"),true,false,None)
    val description=pieces.beginDescription(DescriptionSpec(id,life,DescriptionTarget.Install(version,None,owners),
      UUID.randomUUID().toString,header,0))
    StageSpec(id,life,version,None,authority,LexicalRule.id,mode,progress.next,description,owners,Some(owner),None,progress.digest,None)
  }

  private def checkHeld(view: RetrievalReads,expected: HeldPublication,source: HeldSource): PublishedVectors = {
    val page=view.publishedVectors(expected.source,expected.pin,0,1,ReadDeadline.StoreDefault)(_ == HeldAccess.Export(expected))
    assertEquals(page.held,expected)
    def bits(v: List[Double]): List[Long] = v.map(java.lang.Double.doubleToRawLongBits)
    assertEquals(page.pieces.map(p => (p.slot,p.chunkId,p.ordinal,p.legacyOrdinal,bits(p.components))),
      Vector((0,source.chunk.id,HeldOrdinal.Dense,Some(0),bits(source.components))))
    page
  }

  private def heldCopy(f: JointStore): HeldCopy = {
    val mode: ManifestMode.Vectors=ManifestMode.Vectors(f.profile,ManifestVectorForm.Float32)
    val chunk=InputChunk("held-piece",word,ChunkProvenance("text",None,None,None))
    val components=List.tabulate(f.profile.space.dimensions)(i => if(i==0) 0.75 else -0.5)
    val progress=StageProgress.append(StageProgress.Empty,chunk,Some(components))
    val source=f.write { (_,_,pieces,_) =>
      val stage=heldStage(pieces,f.session.indexId,"ordinary",mode,progress)
      val token=pieces.beginStage(stage)(Some(authority))
      pieces.stagePart(token,StagePart.Chunks(0,Vector(chunk),Vector(Some(components))))(Some(authority))
      StageSeals.finish(pieces,token,progress)(Some(authority))
      val pin=pieces.installStage(token)(Some(authority))
      HeldSource(HeldPublication(SessionProjection.piecesNamespace,stage.source,stage.incarnation,pin,Set(owner),Some(owner),
        LexicalRule.id,mode,progress.next,progress.digest),chunk,components)
    }
    val page=f.read((_,_,pieces,_) => checkHeld(pieces,source.header,source))
    val target=f.write((_,_,pieces,_) => heldStage(pieces,UUID.randomUUID().toString,"restored",mode,progress))
    HeldCopy(source,RestoreSpec(target,page.held,"fixture-export"),
      RestorePart.Chunks(0,page.pieces.map(p => RestorePiece(chunk,p.ordinal,Some(p.components)))))
  }

  private def prepareRestore(pieces: RetrievalUnit,copy: HeldCopy): RestoreToken = {
    val token=pieces.beginRestore(copy.binding)(Some(authority),copy.proof)
    val progress=pieces.restorePart(token,copy.part)(Some(authority),copy.proof)
    assertEquals(progress,copy.progress)
    assertEquals(pieces.sealRestore(token,progress,0)(Some(authority),copy.proof),SealProgress(copy.progress.next,true))
    token
  }

  private final class RestoreHookRefusal extends RuntimeException
  private enum RestoreWrite(val operation: String) {
    case Begin extends RestoreWrite("beginRestore")
    case Part extends RestoreWrite("restorePart")
    case Seal extends RestoreWrite("sealRestore")
    case Switch extends RestoreWrite("restore")
  }

  private def heldWriteRollsBack[E <: Throwable : scala.reflect.ClassTag](f: JointStore,copy: HeldCopy,token: Option[RestoreToken])
      (attempt: RetrievalUnit => E): E = {
    val target=copy.binding.target.source
    val snapshot: Reader[(State,Option[ManifestHead],Option[StageStatus])] = (rows,account,pieces,heads) =>
      (inspect(f)(rows,account,pieces,heads),pieces.manifestHead(target),token.map(t => pieces.stageStatus(t.stage)))
    val before=f.read(snapshot)
    assertEquals(before._2,None)
    assertEquals(before._3.flatMap(_.installed),None)
    var caught=Option.empty[E]
    val refused=intercept[E] {
      f.write { (rows,account,pieces,_) =>
        rows.switchRevision()
        assertEquals(rows.revision,f.session.previous)
        assert(account.updated(disabled,account.credential(disabled).get,false))
        assert(!account.enabled(disabled))
        caught=Some(attempt(pieces))
      }
    }
    assert(caught.exists(_ eq refused))
    assertEquals(f.read(snapshot),before)
    refused
  }

  /** Memory and PostgreSQL register the held-maintenance cases today; the MongoDB and ClickHouse legs register them with their own search units. */
  protected final def registerHeldMaintenance(withHook: ((String,String) => Unit,JointStore => Unit) => Unit): Unit = {
    test("joined held restore preserves the exact publication") { fixture { f =>
      val copy=heldCopy(f)
      val target=copy.binding.target
      val source=copy.source.header
      val refused=intercept[RetrievalError] {
        f.read((_,_,pieces,_) => pieces.publishedVectors(source.source,source.pin,0,1,ReadDeadline.StoreDefault)(copy.proof))
      }
      assertEquals(refused.code,"stale-claim")
      val restored=f.write { (_,_,pieces,_) =>
        val token=prepareRestore(pieces,copy)
        val pin=pieces.restore(token)(Some(authority),copy.proof)
        assertEquals(pin,ManifestPin(target.version,token.stage.id))
        assertEquals(pieces.manifestHead(target.source).map(_.pin),Some(pin))
        copy.source.header.copy(source=target.source,incarnation=target.incarnation,pin=pin)
      }
      f.readFromAnotherHandle { (_,_,pieces,_) =>
        assertEquals(pieces.manifestHead(target.source).map(_.pin),Some(restored.pin))
        checkHeld(pieces,restored,copy.source)
      }
    }}

    test("held maintenance refuses foreign-thread and retained views") { fixture { f =>
      val copy=heldCopy(f)
      val token=f.write((_,_,pieces,_) => prepareRestore(pieces,copy))
      val header=copy.source.header
      val authorityCalls=new AtomicInteger
      val proofCalls=new AtomicInteger
      def observedAuthority: Option[ManifestAuthority] = { authorityCalls.incrementAndGet(); Some(authority) }
      val observedProof: HeldProof = access => {
        proofCalls.incrementAndGet()
        access==HeldAccess.Export(header) || copy.proof.verify(access)
      }
      def rejectRead(view: RetrievalReads): Unit = {
        intercept[IllegalStateException](view.publishedVectors(header.source,header.pin,0,1,ReadDeadline.StoreDefault)(observedProof))
      }
      def foreign(refuse: => Unit): Unit = {
        val (_,result)=UploadHooks.started("held-maintenance-foreign-view")(refuse)
        UploadHooks.outcome(result)
      }
      val readAgain=f.read { (_,_,pieces,_) =>
        foreign(rejectRead(pieces))
        checkHeld(pieces,header,copy.source)
        () => rejectRead(pieces)
      }
      readAgain()
      val writeAgain=f.write { (_,_,pieces,_) =>
        def reject(): Unit = {
          rejectRead(pieces)
          intercept[IllegalStateException](pieces.beginRestore(copy.binding)(observedAuthority,observedProof))
          intercept[IllegalStateException](pieces.restorePart(token,copy.part)(observedAuthority,observedProof))
          intercept[IllegalStateException](pieces.sealRestore(token,copy.progress,0)(observedAuthority,observedProof))
          intercept[IllegalStateException](pieces.restore(token)(observedAuthority,observedProof))
        }
        foreign(reject())
        checkHeld(pieces,header,copy.source)
        assertEquals(pieces.sealRestore(token,copy.progress,0)(Some(authority),copy.proof),SealProgress(copy.progress.next,true))
        () => reject()
      }
      writeAgain()
      assertEquals((authorityCalls.get(),proofCalls.get()),(0,0))
      f.read { (_,_,pieces,_) =>
        assertEquals(pieces.manifestHead(copy.binding.target.source),None)
        assertEquals(pieces.stageStatus(token.stage).installed,None)
      }
    }}

    test("caught false held proof rolls back the joined unit") { fixture { f =>
      val copy=heldCopy(f)
      val token=f.write((_,_,pieces,_) => prepareRestore(pieces,copy))
      val refused=heldWriteRollsBack(f,copy,Some(token)) { pieces =>
        intercept[RetrievalError](pieces.restore(token)(Some(authority),_ => false))
      }
      assertEquals(refused.code,"stale-claim")
    }}

    import RestoreWrite.*
    RestoreWrite.values.foreach { selected =>
      test(s"caught post-${selected.operation} hook refusal rolls back the joined unit") {
        var afterWrite: () => Unit = () => ()
        withHook((namespace,operation) => {
          if(namespace==SessionProjection.piecesNamespace && operation==selected.operation) afterWrite()
        }, f => {
          val copy=heldCopy(f)
          val token=Option.when(selected!=Begin)(f.write { (_,_,pieces,_) =>
            val token=pieces.beginRestore(copy.binding)(Some(authority),copy.proof)
            if(selected==Seal || selected==Switch) pieces.restorePart(token,copy.part)(Some(authority),copy.proof)
            if(selected==Switch) pieces.sealRestore(token,copy.progress,0)(Some(authority),copy.proof)
            token
          })
          heldWriteRollsBack(f,copy,token) { pieces =>
            afterWrite=() => {
              selected match {
                case Begin => ()
                case Part => assertEquals(pieces.stageStatus(token.get.stage).appended,copy.progress)
                case Seal => assertEquals(pieces.stageStatus(token.get.stage).verification,Some(SealProgress(copy.progress.next,true)))
                case Switch =>
                  val target=copy.binding.target
                  val pin=ManifestPin(target.version,token.get.stage.id)
                  assertEquals(pieces.manifestHead(target.source).map(_.pin),Some(pin))
                  assertEquals(pieces.stageStatus(token.get.stage).installed,Some(pin))
              }
              throw new RestoreHookRefusal
            }
            intercept[RestoreHookRefusal] {
              selected match {
                case Begin => pieces.beginRestore(copy.binding)(Some(authority),copy.proof)
                case Part => pieces.restorePart(token.get,copy.part)(Some(authority),copy.proof)
                case Seal => pieces.sealRestore(token.get,copy.progress,0)(Some(authority),copy.proof)
                case Switch => pieces.restore(token.get)(Some(authority),copy.proof)
              }
            }
          }
          // A leaked begin would reserve this version and draft; another checkpoint cannot replay it.
          if(selected==Begin) {
            afterWrite=() => ()
            val different=copy.copy(binding=copy.binding.copy(checkpoint="another-fixture-export"))
            val begun=f.write((_,_,pieces,_) => pieces.beginRestore(different.binding)(Some(authority),different.proof))
            val status=f.read((_,_,pieces,_) => pieces.stageStatus(begun.stage))
            assertEquals(status,StageStatus(StageProgress.Empty,None,None))
          }
        })
      }
    }
  }

  protected def await(latch: CountDownLatch): Unit =
    Check(latch.await(UploadHooks.patience.toSeconds,TimeUnit.SECONDS),"test","joint unit did not reach the barrier")

  private final case class Staged(pieces: StageToken,heads: StageToken)
  private final case class State(revision: Int,choice: IndexingChoice,enabled: Boolean,memberJoined: Boolean,
      pieces: Option[ManifestPin],heads: Option[ManifestPin])
  private def inspect(f: JointStore): Reader[State] = (rows,account,pieces,heads) => {
    val id=f.session.indexId
    State(rows.revision,rows.preference.choice,account.enabled(disabled),rows.memberJoined,
      pieces.manifestHead(id).map(_.pin),heads.manifestHead(id).map(_.pin))
  }
  private def prepare(f: JointStore,pieces: RetrievalUnit,heads: RetrievalUnit): Staged = {
    val id=f.session.indexId
    val owners=Set(owner)
    val audience=Set(s"o:$owner")
    val version=f.session.previous.toString
    def stage(unit: RetrievalUnit,mode: ManifestMode,attributes: Vector[ProjectionAttribute],vector: Option[List[Double]]): StageToken = {
      val fence=unit.incarnation(id)
      val incarnation=if(fence.live) fence else unit.createIncarnation(id,fence)(true)
      val expected=unit.manifestHead(id)
      val header=ManifestDescription(Vector.empty,audience,true,false,None)
      val description=unit.beginDescription(DescriptionSpec(id,incarnation,DescriptionTarget.Install(version,expected,owners),
        UUID.randomUUID().toString,header,attributes.size))
      if(attributes.nonEmpty) assertEquals(unit.appendDescription(description,0,attributes),attributes.size)
      val chunk=InputChunk("one",word,ChunkProvenance("text",None,None,None))
      val progress=StageProgress.append(StageProgress.Empty,chunk,vector)
      val spec=StageSpec(id,incarnation,version,expected,authority,LexicalRule.id,mode,1,description,owners,Some(owner),None,progress.digest,None)
      val token=unit.beginStage(spec)(Some(authority))
      assertEquals(unit.stagePart(token,StagePart.Chunks(0,Vector(chunk),Vector(vector)))(Some(authority)),progress)
      StageSeals.finish(unit,token,progress)(Some(authority))
      token
    }
    val vector=List.tabulate(f.profile.space.dimensions)(i => if(i==0) 1d else 0d)
    Staged(stage(pieces,ManifestMode.Vectors(f.profile,ManifestVectorForm.Float32),Vector.empty,Some(vector)),
      stage(heads,ManifestMode.WordsOnly,Vector(field.pair(value)),None))
  }
  private def staged(f: JointStore): Staged = f.port.write((_,pieces,heads) => prepare(f,pieces,heads))

  private def change(f: JointStore,tokens: Staged): Writer[State] = (rows,account,pieces,heads) => {
    account.accounts.indexing(IndexingService.Chronicle,indexing).setChoice(owner,IndexingChoice.Enable)
    rows.switchRevision()
    rows.joinMember()
    Check(account.updated(disabled,account.credential(disabled).get,false),"test","fixture user was not updated")
    val piece=pieces.installStage(tokens.pieces)(Some(authority))
    val head=heads.installStage(tokens.heads)(Some(authority))
    val result=inspect(f)(rows,account,pieces,heads)
    val expected=State(f.session.previous,IndexingChoice.Enable,false,true,Some(piece),Some(head))
    Check(result==expected,"test",s"expected the writer's state $expected, found $result")
    result
  }

  test("Chronicle rows, account rows and both installed heads are visible to the writer and commit together") { fixture { f =>
    val committed=f.write(change(f,staged(f)))
    assertEquals(f.read(inspect(f)),committed)
    assertEquals(f.readFromAnotherHandle(inspect(f)),committed)
    assertEquals(f.archive.session(member,f.session.id).revision,committed.revision)
  }}

  test("account and retrieval views are restricted to their callback and thread") { fixture { f =>
    val source=f.session.indexId
    val (readAgain,accountAgain,reads)=f.port.read { (account,pieces,heads) =>
      assert(!pieces.isInstanceOf[RetrievalUnit] && !heads.isInstanceOf[RetrievalUnit])
      val accounts=account.accounts
      val (_,other)=UploadHooks.started("search-units-account-view") { scala.util.Try(accounts.tokens(owner)) }
      assert(UploadHooks.outcome(other).failed.toOption.exists(_.isInstanceOf[IllegalStateException]))
      (() => pieces.manifestHead(source),() => account.enabled(owner),accounts)
    }
    val (writeAgain,accountUnit,store,sessions,preferences,held)=f.port.write { (account,_,heads) =>
      val store=account.accounts
      val sessions=store.sessions(() => Vector.empty)
      (() => heads.createIncarnation(source,Incarnation.Initial)(true),account,store,
        sessions,store.indexing(IndexingService.Chronicle,indexing),sessions.holds(owner))
    }
    // What the sessions' view is asked reaches the store: it holds no session and no token of the owner.
    assert(!held)
    intercept[IllegalStateException](readAgain())
    intercept[IllegalStateException](accountAgain())
    intercept[IllegalStateException](reads.tokens(owner))
    intercept[IllegalStateException](writeAgain())
    intercept[IllegalStateException](accountUnit.shared(owner))
    intercept[IllegalStateException](store.tokens(owner))
    intercept[IllegalStateException](sessions.sessionOwner("retained subview"))
    intercept[IllegalStateException](sessions.holds(owner))
    intercept[IllegalStateException](sessions.retained(owner))
    intercept[IllegalStateException](preferences.get(owner))
    assertEquals(f.port.read((_,_,heads) => heads.incarnation(source)),Incarnation.Initial)
  }}

  test("a concurrent reader never sees part of the switch or changes snapshot mid-read") { fixture { f =>
    val tokens=staged(f)
    val before=f.read(inspect(f))
    val writerReady=new CountDownLatch(1); val releaseWriter=new CountDownLatch(1)
    val writerCommitted=new CountDownLatch(1); val snapshot=new CountDownLatch(1)
    val (_,writer)=UploadHooks.started("search-units-switch") {
      try f.write { (rows,account,pieces,heads) =>
        val result=change(f,tokens)(rows,account,pieces,heads)
        writerReady.countDown(); await(releaseWriter)
        result
      } finally writerCommitted.countDown()
    }
    val (readerThread,reader)=try {
      await(writerReady)
      UploadHooks.started("search-units-observer") {
        f.read { (rows,account,pieces,heads) =>
          val first=inspect(f)(rows,account,pieces,heads)
          snapshot.countDown(); await(writerCommitted)
          (first,inspect(f)(rows,account,pieces,heads))
        }
      }
    } catch { case error: Throwable => releaseWriter.countDown(); UploadHooks.outcome(writer); throw error }
    val readWhileOpen=try {
      f.observerAtBoundary(readerThread,snapshot)
      snapshot.getCount==0L
    } finally releaseWriter.countDown()
    val after=UploadHooks.outcome(writer)
    val (first,last)=UploadHooks.outcome(reader)
    assertEquals(first,if(readWhileOpen) before else after)
    assertEquals(last,first)
    assertEquals(f.read(inspect(f)),after)
  }}

  private def unchanged(f: JointStore,tokens: Staged,before: State): Unit = {
    assertEquals(f.read(inspect(f)),before)
    assertEquals(f.archive.session(owner,f.session.id).revision,before.revision)
    f.port.read { (_,pieces,heads) =>
      assertEquals(pieces.stageStatus(tokens.pieces).installed,None)
      assertEquals(heads.stageStatus(tokens.heads).installed,None)
    }
  }
  test("a thrown writer body rolls back Chronicle, accounts and both installs") { fixture { f =>
    val tokens=staged(f); val before=f.read(inspect(f))
    val thrown=new IllegalArgumentException("writer body failed")
    val error=intercept[IllegalArgumentException] {
      f.write { (rows,account,pieces,heads) => change(f,tokens)(rows,account,pieces,heads); throw thrown }
    }
    assert(error eq thrown)
    unchanged(f,tokens,before)
  }}

  test("a refused final authority check rolls back Chronicle, accounts and both installs") { fixture { f =>
    val tokens=staged(f); val before=f.read(inspect(f))
    val finalAuthority="caller authority lost after the switches"
    val error=intercept[DomainError] {
      f.write { (rows,account,pieces,heads) =>
        change(f,tokens)(rows,account,pieces,heads)
        Check(false,"stale-claim",finalAuthority)
      }
    }
    assertEquals(error.detail,finalAuthority)
    unchanged(f,tokens,before)
  }}

  test("even a caught nonstaging retrieval refusal dooms the whole unit") { fixture { f =>
    val tokens=staged(f); val before=f.read(inspect(f))
    val error=intercept[RetrievalError] {
      f.write { (rows,account,pieces,heads) =>
        change(f,tokens)(rows,account,pieces,heads)
        assertEquals(intercept[RetrievalError](heads.purge(f.session.indexId)).code,"config")
      }
    }
    assertEquals(error.code,"config")
    unchanged(f,tokens,before)
  }}

  private def choose(unit: AccountUnit,choice: IndexingChoice): IndexingPreference =
    unit.accounts.indexing(IndexingService.Chronicle,indexing).setChoice(owner,choice)
  private def choose(f: JointStore,choice: IndexingChoice): Unit = { f.accounts.write(unit => choose(unit,choice)); () }

  test("a vector switch after opt-out refuses even with a stage prepared at the current epoch") { fixture { f =>
    choose(f,IndexingChoice.Disable)
    val tokens=staged(f)
    val before=f.read(inspect(f))
    val error=intercept[RetrievalError] {
      f.port.write { (_,pieces,heads) =>
        pieces.installStage(tokens.pieces)(Some(authority))
      }
    }
    assertEquals(error.code,"stale-claim")
    unchanged(f,tokens,before)
  }}

  test("a switch uses an opt-in written inside its own unit") { fixture { f =>
    choose(f,IndexingChoice.Disable)
    val (piece,head)=f.port.write { (account,pieces,heads) =>
      assert(choose(account,IndexingChoice.Enable).enabled(indexing))
      val tokens=prepare(f,pieces,heads)
      (pieces.installStage(tokens.pieces)(Some(authority)),heads.installStage(tokens.heads)(Some(authority)))
    }
    val state=f.read(inspect(f))
    assertEquals((state.choice,state.pieces,state.heads),(IndexingChoice.Enable,Some(piece),Some(head)))
  }}

  List(false,true).foreach { optBackIn =>
    test(if(optBackIn) "fresh epoch refuses a read after off and back on" else "fresh epoch refuses a read after opt-out") { fixture { f =>
      val tokens=staged(f)
      f.port.write { (_,pieces,heads) =>
        pieces.installStage(tokens.pieces)(Some(authority)); heads.installStage(tokens.heads)(Some(authority)); ()
      }
      val ready=new CountDownLatch(1); val release=new CountDownLatch(1)
      val (_,reader)=UploadHooks.started("search-units-epoch-reader") {
        f.pauseBeforeFence(inspect(f))(() => { ready.countDown(); await(release) })
      }
      try {
        await(ready)
        choose(f,IndexingChoice.Disable)
        if(optBackIn) choose(f,IndexingChoice.Enable)
      } finally release.countDown()
      val error=intercept[DomainError](UploadHooks.outcome(reader))
      assertEquals((error.code,error.detail),("unavailable",AccessEpochs.indexingChanged))
    }}
  }

  test("an opted-out head retains field values but its words match nothing") { fixture { f =>
    val tokens=staged(f)
    f.port.write { (_,_,heads) => heads.installStage(tokens.heads)(Some(authority)); () }
    val admission=Principals.one(s"o:$owner")
    val now=EpochSeconds.fromInstant(Instant.parse("2026-01-01T00:00:00Z"))
    val among=Some(SourceIds.of(Set(f.session.indexId)))
    val query=RetrievalQuery(admission,word,RetrievalMode.Lexical,Vector.empty,false,0,1,now,among=among)
    val values=ValuesQuery(RetrievalScope(admission,Vector.empty,false,now,among),ValueCorpus.Heads,field.key,
      ValueOrder.ByValue,None,None,1,ValuesBudget.Unrestricted)
    assertEquals(f.port.read((_,_,heads) => heads.search(query,None).total),1L)
    choose(f,IndexingChoice.Disable)
    f.port.read { (_,_,heads) =>
      assertEquals(heads.values(values),List(ValueCount(AttributeValue(value),1L)))
      assertEquals(heads.search(query,None).total,0L)
    }
  }}
}
