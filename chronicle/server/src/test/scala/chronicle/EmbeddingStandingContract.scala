package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.*
import java.util.UUID
import scala.concurrent.duration.*

abstract class EmbeddingStandingContract(adapter: StoreAdapter) extends munit.FunSuite {
  import ArchiveStateFixtures.{answered,claim,question,revision,source,switched}
  import EmbeddingSpaceCases.{annotated,failed,headJob,space}
  import EmbeddingStanding.*

  override val munitTimeout=adapter.caseBound(2.minutes)
  protected def standing(store: ContractStore): EmbeddingStanding
  protected def unknownPublication(store: ContractStore,session: IngestReceipt,owner: String): Unit
  protected trait SnapshotStore {
    def archive: SessionArchive
    def profile: String
    def mutations: OwnerMutations
    def standing: EmbeddingStanding
    def during[A](read: EmbeddingStanding => A)(change: => Unit): A
  }
  protected def snapshotStore(run: SnapshotStore => Unit): Unit

  protected val unknownProfile="not-a-registered-profile"
  private val leaseSeconds=300
  private val zero=EmbeddingProgress(0,0,0)
  private def store(run: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(run)
  private def ingest(s: ContractStore,owner: String): IngestReceipt = s.archive.ingest(owner,revision(source(),0,question))
  private def publish(s: ContractStore,owner: String): IngestReceipt = publish(s.archive,s.config.profile,owner)
  private def publish(archive: SessionArchive,profile: String,owner: String): IngestReceipt = {
    val receipt=archive.ingest(owner,revision(source(),0,question))
    val taken=archive.claim(Set(profile),ClaimScope.Owner(owner),leaseSeconds).getOrElse(fail(s"no job for $owner"))
    assertEquals(taken.jobId,receipt.jobId)
    assert(archive.publishProblems(taken,ProblemsPublication.rows(ProblemPublicationFixtures.oneProblem(taken))))
    receipt
  }
  private def invitation(mutations: OwnerMutations,owner: String,reader: String): (UUID,UUID) = {
    val group=UUID.randomUUID(); val invitation=UUID.randomUUID()
    mutations.mutate(owner) { unit => unit.created(group,"Standing readers"); unit.invited(invitation,group,reader) }
    (group,invitation)
  }
  private def admit(mutations: OwnerMutations,reader: String,group: UUID,invitation: UUID): Unit = mutations.mutate(reader) { unit =>
    assertEquals(unit.invitation(invitation),Some(group)); unit.accepted(invitation,group)
  }
  private def share(s: ContractStore,owner: String,reader: String): UUID = {
    val mutations=s.mutations
    val (group,invite)=invitation(mutations,owner,reader); admit(mutations,reader,group,invite); group
  }
  private def setEnabled(s: ContractStore,owner: String,enabled: Boolean): Unit = s.accounts.write { unit =>
    assert(unit.updated(owner,unit.taken(owner).getOrElse(fail("owner has no account row")),enabled))
  }
  private def chooseIndexing(s: ContractStore,owner: String,enabled: Boolean): Unit = s.accounts.write { unit =>
    import ponygirls.auth.{IndexingChoice,IndexingService}
    unit.accounts.indexing(IndexingService.Chronicle,s.config.indexingPolicy)
      .setChoice(owner,if(enabled) IndexingChoice.Enable else IndexingChoice.Disable)
    ()
  }
  private def counts(port: EmbeddingStanding,sessions: EmbeddingProgress,pieces: EmbeddingProgress): Unit = {
    assertEquals(port.archive,Archive(sessions,pieces))
    assertEquals(port.rebuilding,sessions.pending>0L)
  }

  test("live group membership, owner enablement and purge govern reader and archive standing") { store { s =>
    val own=publish(s,"a"); val shared=publish(s,"b")
    val port=standing(s)
    val one=EmbeddingProgress(1,0,0); val two=EmbeddingProgress(2,0,0)
    assertEquals(port.visible("a"),Visible(false,one)); counts(port,two,two)
    assertEquals(intercept[DomainError](port.status("a",shared.sessionId)).code,"not-found")
    val group=share(s,"b","a")
    assertEquals(port.visible("a"),Visible(false,two))
    assertEquals(port.status("a",shared.sessionId),ArchiveStatus.Complete)
    setEnabled(s,"b",false)
    assertEquals(port.visible("a"),Visible(false,one)); counts(port,one,one)
    List("b","missing-reader").foreach { reader =>
      val refused=intercept[DomainError](port.visible(reader))
      assertEquals((refused.code,refused.detail),("unauthorized","owner disabled"),reader)
    }
    setEnabled(s,"b",true)
    assertEquals(port.visible("a"),Visible(false,two))
    s.mutations.mutate("b")(_.removed(group,"a"))
    assertEquals(port.visible("a"),Visible(false,one)); counts(port,two,two)
    s.mutations.mutate("a")(unit => assert(unit.purge(own.sessionId)))
    assertEquals(port.visible("a"),Visible(false,zero)); counts(port,one,one)
    assertEquals(intercept[DomainError](port.status("a",own.sessionId)).code,"not-found")
  }}

  test("an unknown target leaves known publications counted, but an unknown publication does not count") { store { s =>
    def publishEmpty(process: ContractStore): Unit = {
      val taken=claim(process,"a")
      val empty=ProblemPublicationFixtures.build(taken,(window,_) =>
        ProblemPassages.Decision(Vector(ProblemPassages.Part.context(ProblemPassages.Point(0,0),window.terminal))))
      assert(process.archive.publishProblems(taken,empty))
    }
    val own=ingest(s,"a"); publishEmpty(s)
    publish(s,"b")
    val theirs=publish(s,"c")
    val changed=s.under(space(s.config,"space-with-unknown"))
    publishEmpty(changed)
    share(changed,"b","a"); share(changed,"c","a")
    ingest(changed,"c")
    val port=standing(changed)
    assertEquals(port.visible("a"),Visible(false,EmbeddingProgress(1,2,0)))
    changed.retarget("c",unknownProfile)
    val waiting=EmbeddingProgress(1,1,1)
    assertEquals(port.visible("a"),Visible(true,waiting)); counts(port,waiting,EmbeddingProgress(0,1,1))
    changed.mutations.mutate("c")(unit => assert(unit.purge(theirs.sessionId)))
    val known=EmbeddingProgress(1,1,0); val pending=EmbeddingProgress(0,1,0)
    assertEquals(port.visible("a"),Visible(true,known)); counts(port,known,pending)
    chooseIndexing(changed,"c",false)
    assertEquals(port.visible("a"),Visible(false,known))
    unknownPublication(changed,own,"a")
    assertEquals(port.visible("a"),Visible(true,pending)); counts(port,pending,pending)
  }}

  test("retarget and rebuild can make a publication pending, but failure and retry leave it waiting") { store { s =>
    val published=publish(s,"a")
    val changed=s.under(space(s.config,"space-to-rebuild"))
    val port=standing(changed)
    val pending=EmbeddingProgress(0,1,0); val waiting=EmbeddingProgress(0,0,1)
    val job=headJob(changed,published.sessionId,changed.config.profile).getOrElse(fail("start did not queue the head"))
    assertEquals(port.visible("a"),Visible(false,pending)); counts(port,pending,pending)
    assertEquals(port.status("a",published.sessionId),ArchiveStatus.Queued)
    failed(changed,"a",job,"synthetic-failure")
    assertEquals(port.visible("a"),Visible(false,waiting)); counts(port,waiting,waiting)
    assertEquals(port.status("a",published.sessionId),ArchiveStatus.Failed)
    changed.mutations.mutate("a")(_.retryJob(job))
    assertEquals(port.status("a",published.sessionId),ArchiveStatus.Queued)
    assertEquals(port.visible("a"),Visible(false,waiting)); counts(port,waiting,waiting)
    val retried=claim(changed,"a")
    assertEquals(port.status("a",published.sessionId),ArchiveStatus.Running)
    counts(port,waiting,waiting)
    changed.archive.fail(retried,"annotation-decision-unmatched")
    assertEquals(port.status("a",published.sessionId),ArchiveStatus.Failed)
    changed.rebuild("a")
    assertEquals(port.visible("a"),Visible(false,pending)); counts(port,pending,pending)
    assertEquals(port.status("a",published.sessionId),ArchiveStatus.Queued)
    changed.mutations.mutate("a")(_.retryJob(job))
    assertEquals(port.visible("a"),Visible(false,waiting)); counts(port,waiting,waiting)
  }}

  test("a newer head waits; a compatible publication uses space identity even with a newer job and different profile") { store { s =>
    val request=revision(source(),0,question)
    val own=s.archive.ingest("a",request)
    assert(switched(s,claim(s,"a")))
    s.archive.ingest("a",revision(request.source,1,answered))
    val same=s.under(annotated(s.config,"another-annotation-model"))
    val compatible=EmbeddingProgress(1,0,0)
    assertEquals(standing(same).visible("a"),Visible(false,compatible))
    counts(standing(same),compatible,compatible)
    val changed=same.under(space(s.config,"same-width-different-space"))
    val waiting=EmbeddingProgress(0,0,1)
    assertEquals(standing(changed).status("a",own.sessionId),ArchiveStatus.Queued)
    assertEquals(standing(changed).visible("a"),Visible(false,waiting)); counts(standing(changed),waiting,waiting)
    changed.retarget("a",s.config.profile)
    assertEquals(standing(changed).visible("a"),Visible(false,waiting))
  }}

  test("a running job parks on opt-out and stays parked on a stale epoch after re-enable, without mutation") { store { s =>
    val receipt=publish(s,"b")
    val changed=s.under(space(s.config,"space-to-park"))
    share(changed,"b","a")
    val port=standing(changed)
    val job=claim(changed,"b")
    val before=changed.queueRow(job.jobId)
    assertEquals(port.status("a",receipt.sessionId),ArchiveStatus.Running)
    chooseIndexing(changed,"b",false)
    assertEquals(port.visible("a"),Visible(false,zero)); counts(port,zero,zero)
    assertEquals(port.status("a",receipt.sessionId),ArchiveStatus.Queued)
    assertEquals(changed.queueRow(job.jobId),before)
    // Opt-out also advances the epoch; isolate the consent check from the stale-epoch check.
    val disabledEpoch=changed.queue.owners("b").indexingEpoch
    val parked=before.copy(indexingEpoch=disabledEpoch)
    changed.plant(job.jobId)(_ => parked)
    assertEquals(port.status("a",receipt.sessionId),ArchiveStatus.Queued)
    assertEquals(changed.queueRow(job.jobId),parked)
    chooseIndexing(changed,"b",true)
    assertEquals(port.status("a",receipt.sessionId),ArchiveStatus.Queued)
    assertEquals(changed.queueRow(job.jobId),parked)
    val pending=EmbeddingProgress(0,1,0)
    assertEquals(port.visible("a"),Visible(false,pending)); counts(port,pending,pending)
    // The old head job is still Running, but no job of this head is under the newly selected target.
    val third=space(s.config,"registered-target-with-no-job")
    changed.register(third); changed.retarget("b",third.profile)
    assertEquals(port.status("a",receipt.sessionId),ArchiveStatus.Unscheduled)
    val waiting=EmbeddingProgress(0,0,1)
    assertEquals(port.visible("a"),Visible(false,waiting)); counts(port,waiting,waiting)
  }}

  private def checkStanding(s: ContractStore,sessions: EmbeddingProgress,pieces: EmbeddingProgress): Unit = {
    val port=standing(s)
    assertEquals(port.visible("a"),Visible(false,sessions))
    counts(port,sessions,pieces)
  }
  private def onePiece(s: ContractStore,embedded: Long,pending: Long,waiting: Long): Unit = {
    val total=EmbeddingProgress(embedded,pending,waiting)
    checkStanding(s,total,total)
  }
  private def headId(s: ContractStore,receipt: IngestReceipt): UUID =
    headJob(s,receipt.sessionId,s.config.profile).getOrElse(fail("no job under the deployment profile at the head"))

  test("only the archive counts an unshared pending session; a registered foreign target with queued work still waits") { store { s =>
    val first=s.config
    publish(s,"a"); publish(s,"c")
    val other=annotated(first,"foreign-annotation-identity")
    val foreign=s.under(other)
    val plan=foreign.mutations.profileSwitchPlan("b")(_ => ())
    assertEquals((plan.currentProfile,plan.targetProfile),(first.profile,other.profile))
    foreign.mutations.mutate("b")(_.profileSwitch(OwnerProfileSwitch.Apply(UUID.randomUUID(),plan.targetProfile,plan.selectionHash)))
    val kept=publish(foreign,"b")
    foreign.mutations.mutate("b")(_.retryJob(kept.jobId))
    val changed=foreign.under(space(first,"space-with-foreign-target"))
    share(changed,"b","a")
    assert(switched(changed,claim(changed,"a")))
    val port=standing(changed)
    assertEquals(port.status("a",kept.sessionId),ArchiveStatus.Queued)
    assertEquals(port.visible("a"),Visible(false,EmbeddingProgress(1,0,1)))
    assertEquals(port.visible("c"),Visible(false,EmbeddingProgress(0,1,0)))
    val all=EmbeddingProgress(1,1,1)
    counts(port,all,all)
    share(changed,"c","a")
    assertEquals(port.visible("a"),Visible(false,all))
    assertEquals(changed.queue.owners("b").profile,other.profile)
  }}

  test("large-lane deferral and transient hold remain pending; a newer head waits behind the held job once it runs again") { store { s =>
    val request=revision(source(),0,question)
    val published=s.archive.ingest("b",request)
    assert(switched(s,claim(s,"b")))
    val changed=s.under(space(s.config,"space-with-holds")); share(changed,"b","a")
    val pending=headId(changed,published)
    onePiece(changed,0,1,0)
    val running=claim(changed,"b")
    assertEquals(running.jobId,pending)
    assertEquals(standing(changed).status("a",published.sessionId),ArchiveStatus.Running)
    onePiece(changed,0,1,0)
    assert(changed.archive.defer(running,LargeJobs.windows+1))
    assertEquals(changed.archive.claim(Set(changed.config.profile),ClaimScope.Owner("b"),leaseSeconds,LargeJobs.Skipped),None)
    onePiece(changed,0,1,0)
    changed.archive.holdTransient(claim(changed,"b"),Some(IndexingStage.Embedding),Deadline.now+30.seconds) match {
      case TransientOutcome.Held(_,_) => ()
      case other => fail(s"the job was to be held: $other")
    }
    val until=changed.job(pending).until.getOrElse(fail("the job has no hold"))
    assertEquals(changed.archive.claim(Set(changed.config.profile),ClaimScope.Owner("b"),leaseSeconds),None)
    onePiece(changed,0,1,0)
    changed.advance(java.time.Duration.between(changed.now,until).toMillis.millis+1.second)
    assertEquals(claim(changed,"b").jobId,pending)
    val newer=changed.archive.ingest("b",revision(request.source,1,answered))
    assertEquals(changed.archive.claim(Set(changed.config.profile),ClaimScope.Owner("b"),leaseSeconds),None)
    onePiece(changed,0,0,1)
    changed.advance((leaseSeconds+1).seconds)
    val head=claim(changed,"b")
    assertEquals(head.jobId,newer.jobId)
    onePiece(changed,0,0,1)
    assert(switched(changed,head))
    checkStanding(changed,EmbeddingProgress(1,0,0),EmbeddingProgress(2,0,0))
  }}

  test("single and bulk retries still wait when queued, running, or failed again; a new head after retry also waits") { store { s =>
    val request=revision(source(),0,question)
    val single=s.archive.ingest("b",request); assert(switched(s,claim(s,"b")))
    val bulk=publish(s,"c")
    val changed=s.under(space(s.config,"space-with-retries"))
    share(changed,"b","a"); share(changed,"c","a")
    val (singleJob,bulkJob)=(headId(changed,single),headId(changed,bulk))
    onePiece(changed,0,2,0)
    failed(changed,"b",singleJob,"model-http"); failed(changed,"c",bulkJob,"model-http")
    onePiece(changed,0,0,2)
    changed.mutations.mutate("b")(_.retryJob(singleJob))
    onePiece(changed,0,0,2)
    val plan=changed.mutations.retryFailedPlan("c")
    val result=changed.mutations.mutate("c")(_.retryFailed(UUID.randomUUID(),plan.targetProfile,plan.selectionHash,true))
    assertEquals(result.retried,1L)
    onePiece(changed,0,0,2)
    val (first,second)=(claim(changed,"b"),claim(changed,"c"))
    assertEquals((first.jobId,second.jobId),(singleJob,bulkJob))
    onePiece(changed,0,0,2)
    changed.archive.fail(first,UnmatchedDecision.code,IndexingStage.Annotation)
    assertEquals(standing(changed).status("a",single.sessionId),ArchiveStatus.Failed)
    onePiece(changed,0,0,2)
    assert(switched(changed,second))
    onePiece(changed,1,0,1)
    changed.mutations.mutate("b")(_.retryJob(singleJob))
    onePiece(changed,1,0,1)
    val newer=changed.archive.ingest("b",revision(request.source,1,answered))
    onePiece(changed,1,0,1)
    val head=claim(changed,"b")
    assertEquals(head.jobId,newer.jobId)
    onePiece(changed,1,0,1)
    assert(switched(changed,head))
    checkStanding(changed,EmbeddingProgress(2,0,0),EmbeddingProgress(3,0,0))
  }}

  test("retrying an already queued or running job moves its publication from pending to waiting") { store { s =>
    val queued=publish(s,"b"); val running=publish(s,"c")
    val changed=s.under(space(s.config,"space-with-early-retry"))
    share(changed,"b","a"); share(changed,"c","a")
    val taken=claim(changed,"c")
    assertEquals(standing(changed).status("a",queued.sessionId),ArchiveStatus.Queued)
    assertEquals(standing(changed).status("a",running.sessionId),ArchiveStatus.Running)
    onePiece(changed,0,2,0)
    val queuedJob=headId(changed,queued)
    changed.mutations.mutate("b")(_.retryJob(queuedJob))
    onePiece(changed,0,1,1)
    changed.mutations.mutate("c")(_.retryJob(taken.jobId))
    assertEquals(standing(changed).status("a",running.sessionId),ArchiveStatus.Queued)
    onePiece(changed,0,0,2)
  }}

  test("a third-space start requeues retried work, but not as pending when the named publication is behind the head") { store { s =>
    val atHead=publish(s,"b")
    val request=revision(source(),0,question)
    s.archive.ingest("c",request); assert(switched(s,claim(s,"c")))
    val middle=s.under(space(s.config,"middle-space"))
    share(middle,"b","a"); share(middle,"c","a")
    val earlier=headId(middle,atHead)
    middle.mutations.mutate("b")(_.retryJob(earlier))
    middle.archive.ingest("c",revision(request.source,1,answered))
    onePiece(middle,0,0,2)
    val last=middle.under(space(s.config,"third-space"))
    assertEquals(last.job(earlier).state,JobState.Failed)
    onePiece(last,0,1,1)
    assert(switched(last,claim(last,"b")))
    onePiece(last,1,0,1)
    assert(switched(last,claim(last,"c")))
    checkStanding(last,EmbeddingProgress(2,0,0),EmbeddingProgress(3,0,0))
  }}

  test("on return to a space the reused head job is pending again and an older retried row cannot mark a new head retried") { store { s =>
    val first=s.config
    val same=publish(s,"b")
    val request=revision(source(),0,question)
    val grown=s.archive.ingest("c",request); assert(switched(s,claim(s,"c")))
    List("b" -> same,"c" -> grown).foreach { (owner,receipt) =>
      s.mutations.mutate(owner)(_.retryJob(receipt.jobId))
      assert(switched(s,claim(s,owner)))
    }
    val middle=s.under(space(first,"space-before-return"))
    share(middle,"b","a"); share(middle,"c","a")
    val newer=middle.archive.ingest("c",revision(request.source,1,answered))
    assertEquals(headId(middle,grown),newer.jobId)
    List("b","c").foreach(owner => assert(switched(middle,claim(middle,owner))))
    checkStanding(middle,EmbeddingProgress(2,0,0),EmbeddingProgress(3,0,0))
    val back=middle.under(first)
    assertEquals(headId(back,same),same.jobId)
    assertNotEquals(headId(back,grown),grown.jobId)
    assertEquals(back.job(grown.jobId).state,JobState.Complete)
    checkStanding(back,EmbeddingProgress(0,2,0),EmbeddingProgress(0,3,0))
    back.mutations.mutate("b")(_.retryJob(same.jobId))
    checkStanding(back,EmbeddingProgress(0,1,1),EmbeddingProgress(0,2,1))
    val running=claim(back,"c")
    assertEquals(running.jobId,headId(back,grown))
    checkStanding(back,EmbeddingProgress(0,1,1),EmbeddingProgress(0,2,1))
    assert(switched(back,running))
    checkStanding(back,EmbeddingProgress(1,0,1),EmbeddingProgress(2,0,1))
  }}

  test("a start that does not retarget preserves waiting for a retried job") { store { s =>
    val published=publish(s,"b")
    val next=space(s.config,"unchanged-restart-space")
    val changed=s.under(next)
    share(changed,"b","a")
    val job=headId(changed,published)
    onePiece(changed,0,1,0)
    changed.mutations.mutate("b")(_.retryJob(job))
    onePiece(changed,0,0,1)
    assertEquals(claim(changed,"b").jobId,job)
    val previousChanges=changed.spaceChanges
    val again=changed.under(next)
    assertEquals(again.spaceChanges,previousChanges)
    assertEquals(headId(again,published),job)
    onePiece(again,0,0,1)
    again.advance((leaseSeconds+1).seconds)
    assertEquals(claim(again,"b").jobId,job)
    onePiece(again,0,0,1)
  }}

  test("retarget carries a newer head's failure, but queues a failed job whose head is published") { store { s =>
    val atHead=publish(s,"b")
    s.mutations.mutate("b")(_.retryJob(atHead.jobId))
    failed(s,"b",atHead.jobId,"model-http")
    val request=revision(source(),0,question)
    val prior=s.archive.ingest("c",request); assert(switched(s,claim(s,"c")))
    val newer=s.archive.ingest("c",revision(request.source,1,answered))
    failed(s,"c",newer.jobId,"model-http")
    val changed=s.under(space(s.config,"space-with-carried-failure"))
    share(changed,"b","a"); share(changed,"c","a")
    assertEquals(standing(changed).status("a",atHead.sessionId),ArchiveStatus.Queued)
    assertEquals(standing(changed).status("a",prior.sessionId),ArchiveStatus.Failed)
    onePiece(changed,0,1,1)
    assert(switched(changed,claim(changed,"b")))
    onePiece(changed,1,0,1)
  }}

  test("archive counts zero-piece sessions and all pieces of a named incremental publication") { store { s =>
    import PublicationFixtures.{Scripted,Vectors,context,request,steady}
    var parent=Option.empty[PublicationParent]
    val archive=new ForwardingArchive(s.archive) {
      override def publicationParent(taken: Claim): Option[PublicationParent] = {
        parent=super.publicationParent(taken); parent
      }
    }
    val worker=ModelFixtures.worker(archive,new Scripted,new Vectors,s.config,new WorkerLog().logger)
    def work(): Unit = assert(worker.once.unsafeRunSync())
    val blank=s.archive.ingest("a",request(List(context(0)))); work()
    assertEquals(s.job(blank.jobId).state,JobState.Complete)
    counts(standing(s),EmbeddingProgress(1,0,0),zero)
    val base=request(steady(100))
    val receipt=s.archive.ingest("b",base); work()
    val root=s.archive.session("b",receipt.sessionId).view
    assertEquals(root.revision,1)
    val before=s.chunks("b",receipt.sessionId,root,0,100).chunks.map(_.id).toSet
    val appended=s.archive.ingest("b",request(steady(200),Some(base.source),1))
    counts(standing(s),EmbeddingProgress(2,0,0),EmbeddingProgress(13,0,0))
    work()
    assertEquals(s.job(appended.jobId).state,JobState.Complete)
    assertEquals(parent.map(_.generation),root.generationId)
    val current=s.archive.session("b",receipt.sessionId).view
    val now=s.chunks("b",receipt.sessionId,current,0,100).chunks.map(_.id).toSet
    assert((before intersect now).nonEmpty,"at least one piece was carried from the first generation")
    counts(standing(s),EmbeddingProgress(2,0,0),EmbeddingProgress(25,0,0))
  }}

  test("a group change beside a read cannot splice new admission into an existing snapshot") { snapshotStore { s =>
    publish(s.archive,s.profile,"a")
    List.fill(2)(publish(s.archive,s.profile,"b"))
    val (group,invite)=invitation(s.mutations,"b","a")
    val one=Visible(false,EmbeddingProgress(1,0,0)); val three=Visible(false,EmbeddingProgress(3,0,0))
    assertEquals(s.standing.visible("a"),one)
    assertEquals(s.during(_.visible("a"))(admit(s.mutations,"a",group,invite)),one)
    assertEquals(s.standing.visible("a"),three)
  }}
}
