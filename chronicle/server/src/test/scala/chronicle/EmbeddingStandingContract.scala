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
  protected def snapshot[A](store: ContractStore)(read: EmbeddingStanding => A)(change: => Unit): (A,A)

  protected val unknownProfile="not-a-registered-profile"
  private val zero=EmbeddingProgress(0,0,0)
  private def store(run: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(run)
  private def ingest(s: ContractStore,owner: String): IngestReceipt = s.archive.ingest(owner,revision(source(),0,question))
  private def publish(s: ContractStore,owner: String): IngestReceipt = {
    val receipt=ingest(s,owner)
    val taken=claim(s,owner)
    assertEquals(taken.jobId,receipt.jobId)
    assert(switched(s,taken))
    receipt
  }
  private def invitation(s: ContractStore,owner: String,reader: String): (UUID,UUID) = {
    val group=UUID.randomUUID(); val invitation=UUID.randomUUID()
    s.mutations.mutate(owner) { unit => unit.created(group,"Standing readers"); unit.invited(invitation,group,reader) }
    (group,invitation)
  }
  private def admit(s: ContractStore,reader: String,group: UUID,invitation: UUID): Unit = s.mutations.mutate(reader) { unit =>
    assertEquals(unit.invitation(invitation),Some(group)); unit.accepted(invitation,group)
  }
  private def share(s: ContractStore,owner: String,reader: String): UUID = {
    val (group,invite)=invitation(s,owner,reader); admit(s,reader,group,invite); group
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
    List("b","missing-reader").foreach(reader => assertEquals(intercept[DomainError](port.visible(reader)).code,"unauthorized"))
    setEnabled(s,"b",true)
    assertEquals(port.visible("a"),Visible(false,two))
    s.mutations.mutate("b")(_.removed(group,"a"))
    assertEquals(port.visible("a"),Visible(false,one)); counts(port,two,two)
    s.mutations.mutate("a")(unit => assert(unit.purge(own.sessionId)))
    assertEquals(port.visible("a"),Visible(false,zero)); counts(port,one,one)
    assertEquals(intercept[DomainError](port.status("a",own.sessionId)).code,"not-found")
  }}

  test("unknown target on an unpublished head and unknown publication can coexist with pending") { store { s =>
    publish(s,"b")
    val theirs=ingest(s,"c")
    val taken=claim(s,"c")
    val empty=ProblemPublicationFixtures.build(taken,(window,_) =>
      ProblemPassages.Decision(Vector(ProblemPassages.Part.context(ProblemPassages.Point(0,0),window.terminal))))
    assert(s.archive.publishProblems(taken,empty))
    val changed=s.under(space(s.config,"space-with-unknown"))
    share(changed,"b","a"); share(changed,"c","a")
    ingest(changed,"a")
    val port=standing(changed)
    val one=EmbeddingProgress(0,1,0); val two=EmbeddingProgress(0,2,0)
    assertEquals(port.visible("a"),Visible(false,two))
    changed.retarget("a",unknownProfile)
    assertEquals(port.visible("a"),Visible(true,two)); counts(port,two,one)
    changed.retarget("a",changed.config.profile)
    unknownPublication(changed,theirs,"c")
    assertEquals(port.visible("a"),Visible(true,one)); counts(port,one,one)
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

  test("a group change beside a read cannot splice new admission into an existing snapshot") { store { s =>
    publish(s,"a"); publish(s,"b")
    val (group,invite)=invitation(s,"b","a")
    val one=Visible(false,EmbeddingProgress(1,0,0)); val two=Visible(false,EmbeddingProgress(2,0,0))
    assertEquals(snapshot(s)(_.visible("a"))(admit(s,"a",group,invite)),(one,one))
    assertEquals(standing(s).visible("a"),two)
  }}
}
