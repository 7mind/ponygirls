package chronicle

import chronicle.api.*
import java.util.UUID

/** What the cases of a change of the embedding space share
  * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md): configurations of other embedding spaces
  * and of another annotation identity, and what a case reads of a store around a start that retargets. A process
  * of another configuration on a case's store is ContractStore.under. */
object EmbeddingSpaceCases extends munit.Assertions {
  import ArchiveStateFixtures.*
  /** `config` under another embedding space of the same dimensions: its profile is of the same annotation identity
    * (policy and descriptor) and of another space. */
  def space(config: Config,name: String): Config = config.copy(embedding=config.embedding.copy(revision=name))
  /** `config` under another embedding space of `dimensions` dimensions, of the same annotation identity: a vector
    * of that space has another width than one of `config`'s where `dimensions` is not the configuration's. */
  def space(config: Config,name: String,dimensions: Int): Config = config.copy(embedding=config.embedding.copy(revision=name,dimensions=dimensions))
  /** `config` under another annotation model: its profile is of another annotation identity on the same embedding
    * space. */
  def annotated(config: Config,name: String): Config = config.copy(annotation=config.annotation.copy(model=name))
  /** An owner's target as the store keeps it: the profile and the epoch. */
  def target(s: ContractStore,owner: String): (String,Long) = { val found=s.queue.owners(owner); (found.profile,found.targetEpoch) }
  /** The session's jobs as the queue keeps them, by revision and profile. */
  def jobs(s: ContractStore,session: UUID): Map[(Int,String),UUID] = s.queue.rows.collect { case row if row.job.source==session => (row.job.revision,row.job.profile) -> row.job.id }.toMap
  /** The job of the session's head revision under `profile`. */
  def headJob(s: ContractStore,session: UUID,profile: String): Option[UUID] =
    s.queue.rows.collectFirst { case row if row.job.source==session && row.job.revision==row.head && row.job.profile==profile => row.job.id }
  /** A job as a case compares it at two moments: everything the store keeps of it, and its run. */
  def kept(s: ContractStore,job: UUID): (List[String],UUID) = (s.written(job),s.run(job))
  /** The owner's one claimable job fails for good at its head: its last attempt is charged and fails `code` in the
    * annotation stage. The claim's job. */
  def failed(s: ContractStore,owner: String,job: UUID,code: String): Claim = {
    s.plant(job)(_.copy(attempts=Jobs.attemptLimit-1))
    val taken=claim(s,owner)
    assertEquals(taken.jobId,job,"the owner's one claimable job")
    s.archive.fail(taken,code,IndexingStage.Annotation)
    assertEquals(s.job(job),JobRecord(JobState.Failed,Jobs.attemptLimit,Some(code),Some(IndexingStage.Annotation),0,None))
    taken
  }
  /** A partial answer kept for the first window of the claim's revision, as a worker keeps the parts of an answer
    * that stopped before the window's end: an unfinished annotation chain of the claim's job. */
  def chain(s: ContractStore,taken: Claim): Unit = {
    val key=IndexCheckpoints.annotation(taken,0,io.circe.Json.obj())
    val attempt=s.archive.reserveAnnotation(taken,key,false) match {
      case AnnotationReservation.Reserved(attempt) => attempt
      case other => fail(s"the window's first call was to be authorized: $other")
    }
    val answered=ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0,0),ProblemPassages.Point(1,0),false,"kept synthetic goal",List("synthetic"))))
    s.archive.continueAnnotation(taken,key,attempt,AnnotationPartial(answered,2,1,1,Vector(1),UUID.randomUUID()))
    assertEquals((s.partials(taken.jobId).size,s.chainMarkers(taken.jobId).flatten.size),(1,1))
  }
  /** The line that a start tells for the latest record of a retargeting (U7.R8), as a case expects it: the time of
    * the stored row, the profile and the embedding space of `config`, and the numbers given. */
  def changeLine(db: Database,config: Config,earlierProfiles: Int,owners: Int,jobsEnded: Int,jobsQueued: Int,failuresCarried: Int,runsContinued: Int,chainsDropped: Int): String = {
    val at=db.transaction(c => Sql.one(c,"SELECT changed_at FROM ch_embedding_space_changes ORDER BY id DESC LIMIT 1")(_.getObject(1,classOf[java.time.OffsetDateTime]).toInstant)).getOrElse(fail("no retargeting is recorded"))
    s"embedding space last changed: at=$at profile=${config.profile} space=${EmbeddingSpaceDescriptor.from(config.embedding).id} earlierProfiles=$earlierProfiles owners=$owners jobsEnded=$jobsEnded jobsQueued=$jobsQueued failuresCarried=$failuresCarried runsContinued=$runsContinued chainsDropped=$chainsDropped"
  }
  /** The job that a retargeting ended (U7.R4): what it was before, `was` with its run `ran`, and what it is now. Failed
    * with the code of a superseded embedding space, no failure stage, one fence further, no lease, another run; its
    * attempts and its count of failures without progress as they were. */
  def ended(s: ContractStore,job: UUID,was: QueueRow,ran: UUID): Unit = {
    assertEquals(s.job(job),JobRecord(JobState.Failed,was.attempts,Some("embedding-space-superseded"),None,was.consecutive,None),s"the ended job $job")
    assertEquals(s.queueRow(job).fence,was.fence+1,s"the fence of the ended job $job")
    assert(s.run(job)!=ran,s"the ended job $job has another run")
  }
}

/** What a start does to the owners whose target is of another embedding space, on the stores whose lifecycle
  * retargets (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, section 3: U7.R1 to U7.R5, U7.R8's
  * record, U7.R30; of 7.1 and 7.2, a change after a change and a return, what a start alone shows; U7.R15, the
  * class that the renewal of the claim order and a start give a job afterwards). A case starts
  * the store as the process of another configuration (ContractStore.under) and reads the targets, the jobs, the runs
  * that runs continue and the records of the retargetings through the store's hooks. What only PostgreSQL has (the
  * start's decision and its lines, a start that fails, the locks) is EmbeddingSpaceStartPostgresTest's own; what a
  * job of another space then does is the later suites'. The fixture's three users each target the first
  * configuration's profile, so a start under another space of its annotation identity retargets all three. */
abstract class EmbeddingSpaceStartContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  import ArchiveStateFixtures.*
  import EmbeddingSpaceCases.*
  private def store(run: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(run)
  private def queued(s: ContractStore,owner: String): IngestReceipt = s.archive.ingest(owner,revision(source(),0,question))
  /** A session of `owner` published at its head by the owner's one claimable job. */
  private def publishedSession(s: ContractStore,owner: String): IngestReceipt = { val receipt=queued(s,owner); val taken=claim(s,owner); assertEquals(taken.jobId,receipt.jobId); assert(switched(s,taken)); receipt }
  private val superseded="embedding-space-superseded"
  /** The row of a job that a retargeting queued under the deployment's profile: no attempt charged, no lease, no
    * failure, no progress, and the place in the claim order. */
  private def queuedRow(since: Option[java.time.Instant],bulk: Option[Boolean]): QueueRow = QueueRow(JobState.Queued,0,0L,None,0L,since,bulk,None,0,None,0)

  test("rolling back an owner purge restores the continued run") { store { s =>
    val receipt=queued(s,"a")
    val changed=s.under(space(s.config,"space-after-rollback"))
    val before=changed.continuations
    assert(before.values.exists(_._1==receipt.jobId))
    final class Rollback extends RuntimeException
    intercept[Rollback] {
      changed.mutations.mutate("a") { unit =>
        assert(unit.purge(receipt.sessionId))
        throw new Rollback
      }
    }
    assertEquals(changed.continuations,before)
    assertEquals(changed.archive.session("a",receipt.sessionId).revision,1)
  }}

  test("N30: a session published under the earlier target, rebuilt under another annotation identity, whose owner then switched back without backfill: its Complete job under the earlier target gets no job under the deployment's profile, nothing of it can be claimed, and the session waits and refuses nobody") { store { s =>
    val first=s.config; val other=annotated(first,"another-annotation-model"); val next=space(first,"space-2")
    val receipt=publishedSession(s,"a")
    // Rebuilt under another annotation identity. A start of that identity's process retargets nobody: no owner's target
    // is of its policy and descriptor.
    val rebuilding=s.under(other)
    assertEquals(target(rebuilding,"a"),(first.profile,0L))
    rebuilding.rebuild("a")
    assertEquals(target(rebuilding,"a")._1,other.profile)
    val rebuilt=claim(rebuilding,"a")
    assertEquals((rebuilt.sessionId,rebuilt.profile),(receipt.sessionId,other.profile))
    assert(switched(rebuilding,rebuilt))
    // Switched back without backfill, under the first configuration's process: the target moves and no job is written.
    val back=s.under(first)
    back.retarget("a",first.profile)
    assertEquals(target(back,"a")._1,first.profile)
    assertEquals(jobs(back,receipt.sessionId).keySet,Set((1,first.profile),(1,other.profile)))
    assertEquals(List(receipt.jobId,rebuilt.jobId).map(back.job(_).state),List(JobState.Complete,JobState.Complete))
    assertEquals(back.spaceChanges,Nil,"no start retargeted so far")
    val before=List(receipt.jobId,rebuilt.jobId).map(kept(back,_))
    // The start under another embedding space of the first configuration's annotation identity.
    val changed=s.under(next)
    assertEquals(target(changed,"a")._1,next.profile,"the owner is retargeted")
    assertEquals(jobs(changed,receipt.sessionId).keySet,Set((1,first.profile),(1,other.profile)),"no job under the deployment's profile")
    assertEquals(List(receipt.jobId,rebuilt.jobId).map(kept(changed,_)),before,"the session's jobs are not written")
    assertEquals(changed.continuations,Map.empty[(UUID,UUID),(UUID,UUID)])
    assertEquals(changed.spaceChanges.map(record => (record.owners,record.jobsEnded,record.jobsQueued,record.failuresCarried,record.runsContinued)),List((3,0,0,0,0)))
    // Nothing of it can be claimed: no job of the session will ask the annotation model.
    assertEquals(changed.archive.claim(Set(next.profile),ClaimScope.AllOwners,300),None)
    assertEquals(changed.archive.session("a",receipt.sessionId).indexedRevision,Some(1),"the session stays published as it was")
    // U7.R19, U7.R20: published under a profile of another embedding space, with no job under way, it waits; its
    // owner's semantic and hybrid searches are answered, without it.
    assertEquals(changed.search.embeddingProgress("a"),EmbeddingProgress(0,0,1))
    List(SearchMode.Semantic,SearchMode.Hybrid).foreach(mode => assertEquals(changed.search.search("a",SearchQuery("",mode,SearchFilter(None,None,None,None,Nil),10,0),Some(List(1.0,0.0,0.0))).total,0,mode.toString))
    assertEquals(changed.search.search("a",SearchQuery("",SearchMode.Lexical,SearchFilter(None,None,None,None,Nil),10,0),None).total,1)
  }}

  test("U7.R1: of the owners on profiles of another embedding space, those of the deployment's annotation identity are retargeted at the next epoch; one of another annotation identity keeps its target and its jobs, and so does one whose target is not registered") { store { s =>
    val first=s.config; val other=annotated(first,"another-annotation-model"); val next=space(first,"space-2")
    // b's target is of another annotation identity, with a session queued under it by that identity's process; c's is
    // no registered profile.
    val foreign=s.under(other)
    foreign.retarget("b",other.profile)
    val theirs=queued(foreign,"b")
    val own=s.under(first)
    own.retarget("c","a-profile-that-is-not-registered")
    val mine=queued(own,"a")
    assertEquals(jobs(own,theirs.sessionId).keySet,Set((1,other.profile)))
    val before=List("a","b","c").map(target(own,_))
    assertEquals(before.map(_._1),List(first.profile,other.profile,"a-profile-that-is-not-registered"))
    val untouched=kept(own,theirs.jobId)
    val changed=s.under(next)
    assertEquals(List("a","b","c").map(target(changed,_)),List((next.profile,before(0)._2+1),before(1),before(2)))
    assertEquals(kept(changed,theirs.jobId),untouched,"the job of the owner of another annotation identity")
    assertEquals(jobs(changed,theirs.sessionId).keySet,Set((1,other.profile)))
    assertEquals(jobs(changed,mine.sessionId).keySet,Set((1,first.profile),(1,next.profile)))
    assertEquals(changed.spaceChanges.map(record => (record.profile,record.space,record.earlierProfiles,record.owners)),List((next.profile,EmbeddingSpaceDescriptor.from(next.embedding).id,1,1)))
  }}

  test("U7.R2: a second start under the same configuration finds no owner to move: it changes no target, no job, no run that a run continues, and records nothing") { store { s =>
    val next=space(s.config,"space-2")
    val unfinished=queued(s,"a"); val published=publishedSession(s,"b")
    val changed=s.under(next)
    assertEquals(changed.spaceChanges.map(record => (record.owners,record.jobsEnded,record.jobsQueued,record.runsContinued)),List((3,1,2,1)))
    def state(of: ContractStore) = (of.queue.owners,of.queue.rows.map(row => row.job.id -> (of.queueRow(row.job.id),kept(of,row.job.id))).toMap,of.continuations,of.spaceChanges)
    val first=state(changed)
    assertEquals(first._2.size,4)
    assertEquals(state(s.under(next)),first)
    assertEquals(List(unfinished,published).map(receipt => jobs(changed,receipt.sessionId).size),List(2,2))
  }}

  test("U7.R3: a claim taken under the earlier target records no progress, no renewal, no decision, no publication and no failure after the start; the target is at its next epoch") { store { s =>
    val next=space(s.config,"space-2")
    val receipt=queued(s,"a"); val taken=claim(s,"a")
    val key=IndexCheckpoints.annotation(taken,0,io.circe.Json.fromString("the window's input")); val value=io.circe.Json.obj("accepted"->io.circe.Json.fromString("synthetic"))
    assert(s.archive.progress(taken,1,2) && s.archive.renew(taken,300))
    val epoch=target(s,"a")._2
    val changed=s.under(next)
    assertEquals(target(changed,"a"),(next.profile,epoch+1))
    val left=kept(changed,receipt.jobId)
    // The process of the earlier configuration still holds the claim.
    val archive=s.archive
    assert(!archive.progress(taken,2,2)); assert(!archive.renew(taken,300))
    assertEquals(intercept[DomainError](archive.checkpoint(taken,key,value)).code,"stale-claim")
    assertEquals(intercept[DomainError](archive.checkpoint(taken,key)).code,"stale-claim")
    assert(!archive.publishProblems(taken,ProblemsPublication.rows(ProblemPublicationFixtures.oneProblem(taken))))
    archive.fail(taken,"late-failure",IndexingStage.Annotation)
    assertEquals(kept(changed,receipt.jobId),left)
    assertEquals((changed.job(receipt.jobId).error,changed.acceptedParts(receipt.jobId,IndexingStage.Annotation)),(Some(superseded),0))
    assertEquals(changed.archive.session("a",receipt.sessionId).indexedRevision,None)
  }}

  test("U7.R4, U7.R5, U7.R30: each state of a head's job under the earlier target, before and after the start: what is ended and with what, which runs are closed, what stays unwritten, the job under the deployment's profile for each row of the table with its place in the claim order, the run that it continues, and the record's numbers") { store { s =>
    val first=s.config; val next=space(first,"space-2")
    // Owner a, one claimable job at a time. Published at its head, its job Complete.
    val complete=publishedSession(s,"a")
    // Published at its head; its job retried by its owner, and that later run failed for good.
    val refailed=publishedSession(s,"a"); s.retry(refailed.jobId); failed(s,"a",refailed.jobId,"model-http")
    // Never published, its job failed for good.
    val broken=queued(s,"a"); failed(s,"a",broken.jobId,"model-http")
    // A job that failed for good below its source's head, whose head's job waits.
    val olderIdentity=source(); val older=s.archive.ingest("a",revision(olderIdentity,0,question)); failed(s,"a",older.jobId,"model-timeout")
    // Published below its head: the job of the published revision Complete, the head's job waiting.
    val aheadIdentity=source(); val behind=s.archive.ingest("a",revision(aheadIdentity,0,question)); assert(switched(s,claim(s,"a")))
    // Published below its head, the head's job failed for good.
    val lostIdentity=source(); val reached=s.archive.ingest("a",revision(lostIdentity,0,question)); assert(switched(s,claim(s,"a")))
    val lost=s.archive.ingest("a",revision(lostIdentity,1,answered)); failed(s,"a",lost.jobId,"model-http")
    // Published at its head; its job retried by its owner and waiting again.
    val retried=publishedSession(s,"a")
    // From here on the owner has jobs that wait.
    val newer=s.archive.ingest("a",revision(olderIdentity,1,answered))
    val ahead=s.archive.ingest("a",revision(aheadIdentity,1,answered))
    s.retry(retried.jobId)
    val waiting=queued(s,"a")
    ClaimOrderFixtures.order(s,waiting.jobId,7,false,None); ClaimOrderFixtures.order(s,ahead.jobId,8,true,None)
    // Owner b: a job that runs under a lease, with an unfinished annotation chain.
    val running=queued(s,"b"); val leased=claim(s,"b"); chain(s,leased)
    // Owner c: a job held after a transient failure and deferred to the large lane.
    val held=queued(s,"c"); s.plant(held.jobId)(row => ClaimOrderFixtures.Planted.held(s)(row).copy(total=Some(150))); ClaimOrderFixtures.order(s,held.jobId,9,true,None)
    assertEquals(List(complete,behind,reached,older).map(receipt => s.job(receipt.jobId).state),List(JobState.Complete,JobState.Complete,JobState.Complete,JobState.Failed))
    val unfinished=List(newer,ahead,retried,waiting,running,held); val closed=List(refailed,broken,lost)
    assertEquals(unfinished.map(receipt => s.job(receipt.jobId).state),List(JobState.Queued,JobState.Queued,JobState.Queued,JobState.Queued,JobState.Running,JobState.Queued))
    val all=List(complete,refailed,broken,older,newer,behind,ahead,reached,lost,retried,waiting,running,held)
    val rows=all.map(receipt => receipt.jobId -> s.queueRow(receipt.jobId)).toMap; val runs=all.map(receipt => receipt.jobId -> s.run(receipt.jobId)).toMap
    val records=all.map(receipt => receipt.jobId -> s.job(receipt.jobId)).toMap
    val before=all.map(receipt => receipt.jobId -> kept(s,receipt.jobId)).toMap

    val changed=s.under(next)
    val record=changed.spaceChanges match { case List(only) => only; case other => fail(s"one retargeting was to be recorded: $other") }
    assertEquals(List("a","b","c").map(target(changed,_)),List.fill(3)((next.profile,1L)))
    // U7.R4. Unfinished jobs end; jobs that failed at their head get another run and are otherwise as they were; a
    // Complete job and one that failed below its head are not written.
    unfinished.foreach(receipt => ended(changed,receipt.jobId,rows(receipt.jobId),runs(receipt.jobId)))
    closed.foreach { receipt =>
      assertEquals((changed.queueRow(receipt.jobId),changed.job(receipt.jobId)),(rows(receipt.jobId),records(receipt.jobId)),"a job that failed at its head is otherwise unchanged")
      assert(changed.run(receipt.jobId)!=runs(receipt.jobId),"a job that failed at its head has another run")
    }
    List(complete,behind,reached,older).foreach(receipt => assertEquals(kept(changed,receipt.jobId),before(receipt.jobId),"a Complete job and one that failed below its head are not written"))
    assertEquals((changed.partials(running.jobId),changed.chainMarkers(running.jobId)),(Nil,Nil),"the unfinished chain of an ended job is deleted")
    // U7.R5. The job of each head under the deployment's profile.
    def successor(receipt: IngestReceipt): UUID = headJob(changed,receipt.sessionId,next.profile).getOrElse(fail(s"no job under the deployment's profile for the head of ${receipt.sessionId}"))
    val now=Some(record.at)
    // Unfinished, whether its head is published or not: queued in the earlier job's place in the claim order.
    List(newer,ahead,retried,waiting,running,held).foreach { receipt =>
      val was=rows(receipt.jobId)
      assert(was.waitingSince.nonEmpty && was.bulk.nonEmpty)
      assertEquals(changed.queueRow(successor(receipt)),queuedRow(was.waitingSince,was.bulk),s"in the place of the unfinished job ${receipt.jobId}")
    }
    assertEquals(List(waiting,ahead,held).map(receipt => { val row=changed.queueRow(successor(receipt)); (row.waitingSince,row.bulk) }),
      List((7,false),(8,true),(9,true)).map((second,bulk) => (Some(ClaimOrderFixtures.base.plusSeconds(second.toLong)),Some(bulk))))
    // Complete, its head published under the deployment's annotation identity: queued as bulk work from the start's time.
    assertEquals(changed.queueRow(successor(complete)),queuedRow(now,Some(true)))
    // Failed, its head published under the deployment's annotation identity: queued, no attempt charged, as bulk work.
    assertEquals(changed.queueRow(successor(refailed)),queuedRow(now,Some(true)))
    // Failed, its head never published or ahead of its publication: the failure carried, with its code, its stage
    // and its attempts.
    List(broken,lost).foreach(receipt => assertEquals(changed.job(successor(receipt)),JobRecord(JobState.Failed,Jobs.attemptLimit,Some("model-http"),Some(IndexingStage.Annotation),0,None)))
    // One job for each head under the deployment's profile, and none for a revision below a head.
    assertEquals(changed.queue.rows.count(_.job.profile==next.profile),10)
    assertEquals(List(older,behind,reached).map(receipt => jobs(changed,receipt.sessionId).keySet),List.fill(3)(Set((1,first.profile),(2,first.profile),(2,next.profile))))
    // U7.R30. The run of each job that stands in the place of an unfinished or a failed one continues the run that
    // job had before the start; a job in the place of a Complete one continues none.
    val continuing=unfinished++closed
    assertEquals(changed.continuations,continuing.map { receipt => val made=successor(receipt); (made,changed.run(made)) -> (receipt.jobId,runs(receipt.jobId)) }.toMap)
    // U7.R8. The record's numbers.
    assertEquals(record,EmbeddingSpaceChange.Record(record.at,next.profile,EmbeddingSpaceDescriptor.from(next.embedding).id,1,3,6,8,2,9,1))
    // No claim takes a carried failure, and the owner's retry of its failed jobs selects the carried ones alone.
    val claimable=Iterator.continually(changed.archive.claim(Set(next.profile),ClaimScope.AllOwners,300)).takeWhile(_.nonEmpty).flatten.map(_.jobId).toSet
    assertEquals(claimable,(unfinished++List(complete,refailed)).map(successor).toSet)
    assertEquals(changed.retryFailed("a"),2L)
    assertEquals(List(broken,lost).map(receipt => changed.job(successor(receipt)).state),List(JobState.Queued,JobState.Queued))
  }}

  test("MR.R16: a start under another embedding space after an owner's mass retry ends the jobs that the mass retry queued, the renewed one and the re-queued one alike, as it ends every unfinished job of the earlier target, and queues a job of its own for each head under the deployment's profile, with no attempt charged; the owner's target moves by one epoch, and the mass retry's request counts its member superseded") { store { s =>
    val first=s.config; val next=space(first,"space-2")
    val selected=List(UnmatchedDecision.code,"model-http").map { code =>
      val receipt=queued(s,"a")
      s.plant(receipt.jobId)(_.copy(state=JobState.Failed,attempts=1,until=None,error=Some(code)))
      receipt
    }
    val applied=s.massRetry("a")
    assertEquals((applied.counts.renewed,applied.counts.requeued,s.reindex.status("a",applied.requestId)),(1L,1L,ReindexStatusResult(applied.requestId,first.profile,1L,0L,0L,0L,1L)))
    val before=selected.map(receipt => (s.queueRow(receipt.jobId),s.run(receipt.jobId)))
    assertEquals(before.map(_._1.state),List.fill(2)(JobState.Queued))
    val epoch=target(s,"a")._2
    val changed=s.under(next)
    assertEquals(target(changed,"a"),(next.profile,epoch+1))
    selected.zip(before).foreach { case (receipt,(was,ran)) => ended(changed,receipt.jobId,was,ran) }
    val successors=selected.map(receipt => headJob(changed,receipt.sessionId,next.profile).getOrElse(fail(s"no job of the head of ${receipt.sessionId} under the deployment's profile")))
    assertEquals(successors.map(job => (changed.job(job).state,changed.job(job).attempts)),List.fill(2)((JobState.Queued,0)))
    assertEquals(changed.reindex.status("a",applied.requestId),ReindexStatusResult(applied.requestId,first.profile,1L,0L,1L,0L,0L))
  }}

  test("U7.R5: a head without a job under the earlier target gets none, its unfinished job of another profile ends and continues nothing; an owner that is disabled and one whose indexing is off are retargeted as any owner") { store { s =>
    val first=s.config; val other=annotated(first,"another-annotation-model"); val next=space(first,"space-2")
    // The owner's session was queued while its target was of another annotation identity; then the owner switched back
    // without backfill, which wrote no job.
    val foreign=s.under(other)
    foreign.retarget("a",other.profile)
    val orphan=queued(foreign,"a")
    val own=s.under(first)
    own.retarget("a",first.profile)
    assertEquals(jobs(own,orphan.sessionId).keySet,Set((1,other.profile)))
    val disabled=queued(own,"b"); val off=queued(own,"c")
    own.chooseIndexing("c",false)
    val (was,ran)=(own.queueRow(orphan.jobId),own.run(orphan.jobId))
    // The configuration of the other space declares b disabled: its start disables b and retargets it.
    val changed=s.under(next.copy(users=next.users.map(user => if(user.id=="b") user.copy(enabled=false) else user)))
    assertEquals(List("a","b","c").map(changed.queue.owners(_)).map(owner => (owner.enabled,owner.allowed,owner.profile)),List((true,true,next.profile),(false,true,next.profile),(true,false,next.profile)))
    ended(changed,orphan.jobId,was,ran)
    assertEquals(jobs(changed,orphan.sessionId).keySet,Set((1,other.profile)),"no job under the deployment's profile for a head without one under the earlier target")
    List(disabled,off).foreach { receipt =>
      assertEquals(changed.job(receipt.jobId).error,Some(superseded))
      assertEquals(jobs(changed,receipt.sessionId).keySet,Set((1,first.profile),(1,next.profile)))
    }
    assertEquals(changed.continuations.values.map(_._1).toSet,Set(disabled.jobId,off.jobId))
    assertEquals(changed.spaceChanges.map(record => (record.owners,record.jobsEnded,record.jobsQueued,record.failuresCarried,record.runsContinued)),List((3,3,2,0,2)))
  }}

  test("U7.R24, a third space while the archive is embedded again: an unfinished job of the second profile is ended and the job of the third takes its place and continues its run, two links back to the first profile's; a carried failure is carried on with the run it continues; a session published under the second space gets a bulk job") { store { s =>
    val first=s.config; val second=space(first,"space-2"); val third=space(first,"space-3")
    // Still published under space 1 when the third space comes; never published and waiting; never published and failed.
    val stale=publishedSession(s,"a")
    val broken=queued(s,"a"); failed(s,"a",broken.jobId,"model-http")
    val waiting=queued(s,"b")
    val replaced=publishedSession(s,"c")
    val firstRuns=List(stale,broken,waiting,replaced).map(receipt => receipt.jobId -> s.run(receipt.jobId)).toMap
    val middle=s.under(second)
    def under(process: ContractStore,receipt: IngestReceipt): UUID = headJob(process,receipt.sessionId,process.config.profile).getOrElse(fail(s"no job of ${receipt.sessionId} under the process's profile"))
    // The session of c is embedded again under space 2 before the third space comes.
    val again=claim(middle,"c")
    assertEquals(again.jobId,under(middle,replaced)); assert(switched(middle,again))
    val secondJobs=List(stale,broken,waiting,replaced).map(receipt => receipt.jobId -> under(middle,receipt)).toMap
    val secondRuns=secondJobs.values.map(job => job -> middle.run(job)).toMap
    val links=middle.continuations
    assertEquals(links,List(broken,waiting).map(receipt => (secondJobs(receipt.jobId),secondRuns(secondJobs(receipt.jobId))) -> (receipt.jobId,firstRuns(receipt.jobId))).toMap)
    val (staleRow,waitingRow)=(middle.queueRow(secondJobs(stale.jobId)),middle.queueRow(secondJobs(waiting.jobId)))
    val republished=kept(middle,secondJobs(replaced.jobId))

    val last=s.under(third)
    assertEquals(List("a","b","c").map(target(last,_)),List.fill(3)((third.profile,2L)))
    // Unfinished under profile 2: ended, and the job under profile 3 in its place.
    List(stale -> staleRow,waiting -> waitingRow).foreach((receipt,was) => ended(last,secondJobs(receipt.jobId),was,secondRuns(secondJobs(receipt.jobId))))
    assertEquals(last.queueRow(under(last,stale)),queuedRow(staleRow.waitingSince,staleRow.bulk))
    assertEquals(last.queueRow(under(last,waiting)),queuedRow(waitingRow.waitingSince,waitingRow.bulk))
    // The failure carried to profile 2 is carried on to profile 3.
    assertEquals(last.job(under(last,broken)),JobRecord(JobState.Failed,Jobs.attemptLimit,Some("model-http"),Some(IndexingStage.Annotation),0,None))
    // Published under space 2, its job there Complete: a bulk job from this start's time, which continues nothing.
    val record=last.spaceChanges.last
    assertEquals(last.queueRow(under(last,replaced)),queuedRow(Some(record.at),Some(true)))
    assertEquals(kept(last,secondJobs(replaced.jobId)),republished,"the Complete job of the second profile is not written")
    // The runs: each change that found the head's job unfinished or failed added one link, and the earlier links stay.
    def link(receipt: IngestReceipt): ((UUID,UUID),(UUID,UUID)) = { val made=under(last,receipt); (made,last.run(made)) -> (secondJobs(receipt.jobId),secondRuns(secondJobs(receipt.jobId))) }
    assertEquals(last.continuations,links++List(stale,broken,waiting).map(link).toMap)
    assertEquals(last.spaceChanges.map(found => (found.profile,found.earlierProfiles,found.owners,found.jobsEnded,found.jobsQueued,found.failuresCarried,found.runsContinued)),
      List((second.profile,1,3,1,3,1,2),(third.profile,1,3,2,3,1,3)))
  }}

  test("U7.R24, a return to the earlier space: a session that the change had not replaced gets no job and its job of the later profile ends; a replaced one has its job of the earlier profile written again, with another run, as bulk work; an unfinished one's is written again in its place and its run continues the later profile's, which continues the run that the same job had before the change") { store { s =>
    val first=s.config; val second=space(first,"space-2")
    val untouched=publishedSession(s,"a")
    val replaced=publishedSession(s,"b")
    val waiting=queued(s,"c")
    ClaimOrderFixtures.order(s,waiting.jobId,5,false,None)
    val before=List(untouched,replaced,waiting).map(receipt => receipt.jobId -> (s.queueRow(receipt.jobId),s.run(receipt.jobId))).toMap
    val middle=s.under(second)
    def later(receipt: IngestReceipt): UUID = headJob(middle,receipt.sessionId,second.profile).getOrElse(fail(s"no job of ${receipt.sessionId} under the later profile"))
    val again=claim(middle,"b")
    assertEquals(again.jobId,later(replaced)); assert(switched(middle,again))
    val laterRuns=List(untouched,replaced,waiting).map(receipt => later(receipt) -> middle.run(later(receipt))).toMap
    val laterRows=List(untouched,waiting).map(receipt => later(receipt) -> middle.queueRow(later(receipt))).toMap
    val ended1=middle.run(waiting.jobId)
    assert(ended1!=before(waiting.jobId)._2)
    val unreplaced=kept(middle,untouched.jobId)

    val back=s.under(first)
    assertEquals(List("a","b","c").map(target(back,_)),List.fill(3)((first.profile,2L)))
    // Not replaced: published under the earlier profile at its head. No job is written for it, and its job under the
    // later profile is ended.
    assertEquals(kept(back,untouched.jobId),unreplaced)
    assertEquals(back.job(untouched.jobId).state,JobState.Complete)
    ended(back,later(untouched),laterRows(later(untouched)),laterRuns(later(untouched)))
    assertEquals(jobs(back,untouched.sessionId).keySet,Set((1,first.profile),(1,second.profile)))
    // Replaced: its job under the earlier profile, Complete since before the change, is written again.
    val record=back.spaceChanges.last
    assertEquals(back.queueRow(replaced.jobId),queuedRow(Some(record.at),Some(true)).copy(fence=before(replaced.jobId)._1.fence+1))
    assert(back.run(replaced.jobId)!=before(replaced.jobId)._2,"another run")
    assertEquals(back.job(later(replaced)).state,JobState.Complete)
    // Unfinished throughout: the job that the first change ended is written again in the later job's place.
    ended(back,later(waiting),laterRows(later(waiting)),laterRuns(later(waiting)))
    assertEquals(back.queueRow(waiting.jobId),queuedRow(Some(ClaimOrderFixtures.base.plusSeconds(5L)),Some(false)).copy(fence=before(waiting.jobId)._1.fence+2))
    val returned=back.run(waiting.jobId)
    assert(returned!=ended1 && returned!=before(waiting.jobId)._2)
    // The chain passes through the one job twice, by two runs, and ends.
    assertEquals(back.continuations,Map(
      (later(waiting),laterRuns(later(waiting))) -> (waiting.jobId,before(waiting.jobId)._2),
      (waiting.jobId,returned) -> (later(waiting),laterRuns(later(waiting)))))
    assertEquals(back.spaceChanges.map(found => (found.profile,found.owners,found.jobsEnded,found.jobsQueued,found.failuresCarried,found.runsContinued)),
      List((second.profile,3,1,3,0,1),(first.profile,3,2,2,0,1)))
    // The jobs of the earlier profile are the ones a claim takes again.
    val claimable=Iterator.continually(back.archive.claim(Set(first.profile),ClaimScope.AllOwners,300)).takeWhile(_.nonEmpty).flatten.map(_.jobId).toSet
    assertEquals(claimable,Set(replaced.jobId,waiting.jobId))
  }}

  test("U7.R15: after a start under another embedding space the renewal of the claim order files as bulk work every job whose source has an earlier publication, the one that the start had queued as fresh work in the place of an unfinished job among them, and as fresh work the job of a session that was never published, of a new session, of a later revision of a session that is embedded again, and of a session that is published under another annotation identity; a start files a job that lacks its class alike") { store { s =>
    val first=s.config; val other=annotated(first,"another-annotation-model"); val next=space(first,"space-2")
    // Owner a. Published at its head, its job Complete.
    val complete=publishedSession(s,"a")
    // Published below its head, the head's job waiting as fresh work.
    val aheadIdentity=source(); s.archive.ingest("a",revision(aheadIdentity,0,question)); assert(switched(s,claim(s,"a")))
    val ahead=s.archive.ingest("a",revision(aheadIdentity,1,answered))
    // Never published.
    val unpublished=queued(s,"a")
    // Owner c. Published at its head; embedded again after the change, and appended to then.
    val renewedIdentity=source(); val renewed=s.archive.ingest("c",revision(renewedIdentity,0,question)); assert(switched(s,claim(s,"c")))
    // Owner b. Published, then rebuilt under another annotation identity, whose profile it is published under since;
    // its owner switched back without backfill, and the session got a later revision under the first profile.
    val foreignIdentity=source(); s.archive.ingest("b",revision(foreignIdentity,0,question)); assert(switched(s,claim(s,"b")))
    val rebuilding=s.under(other)
    rebuilding.rebuild("b")
    assert(switched(rebuilding,claim(rebuilding,"b")))
    val back=s.under(first)
    back.retarget("b",first.profile)
    val foreign=back.archive.ingest("b",revision(foreignIdentity,1,answered))

    val changed=s.under(next)
    def under(receipt: IngestReceipt): UUID = headJob(changed,receipt.sessionId,next.profile).getOrElse(fail(s"no job of ${receipt.sessionId} under the deployment's profile"))
    // The session of c is embedded again and gets a later revision; a new session comes.
    val again=claim(changed,"c")
    assertEquals(again.jobId,under(renewed)); assert(switched(changed,again))
    val appended=changed.archive.ingest("c",revision(renewedIdentity,1,answered))
    val fresh=queued(changed,"c")
    val jobs=List(under(complete),under(ahead),under(unpublished),under(foreign),appended.jobId,fresh.jobId)
    def classes(of: ContractStore): List[Option[Boolean]] = jobs.map(of.queueRow(_).bulk)
    assertEquals(classes(changed),List(Some(true),Some(false),Some(false),Some(false),Some(false),Some(false)),"as the start and the ingests filed them")
    val filed=List(Some(true),Some(true),Some(false),Some(false),Some(false),Some(false))
    assertEquals(changed.lifecycle.reseedClaimOrder(),ClaimOrderReseed(6,2))
    assertEquals(classes(changed),filed)
    val times=jobs.map(changed.queueRow(_).waitingSince)
    assert(times.head.nonEmpty && times.distinct.size==1,s"one time, the renewal's: $times")
    // A start gives a job that lacks its class the same one.
    jobs.foreach(job => changed.plant(job)(_.copy(waitingSince=None,bulk=None)))
    val restarted=s.under(next)
    assertEquals(classes(restarted),filed)
    assertEquals(restarted.spaceChanges.size,1,"the second start retargeted nobody")
  }}

  test("WR ruling 2, a return to the earlier space over a job that a retry took in that profile's earlier life: the job of a session that was never published, which its owner had retried, is ended by the change and written again by the return, the same row under another run; a renewal of the claim order then files it as fresh work, as it filed the job that the return ended, since no retry took the row after the start wrote it; once its owner retries it, a renewal files it as bulk work") { store { s =>
    val first=s.config; val second=space(first,"space-2")
    val waiting=queued(s,"a")
    s.retry(waiting.jobId)
    assertEquals((s.lifecycle.reseedClaimOrder(),s.queueRow(waiting.jobId).bulk),(ClaimOrderReseed(1,1),Some(true)),"a retried job is bulk work at a renewal")
    val ran=s.run(waiting.jobId)
    val middle=s.under(second)
    val later=headJob(middle,waiting.sessionId,second.profile).getOrElse(fail("no job of the session under the later profile"))
    assertEquals((middle.lifecycle.reseedClaimOrder(),middle.queueRow(later).bulk),(ClaimOrderReseed(1,0),Some(false)),"the later profile's job is a new row, which no retry took")
    val back=s.under(first)
    assertEquals((headJob(back,waiting.sessionId,first.profile),back.job(waiting.jobId).state,back.job(later).state),(Some(waiting.jobId),JobState.Queued,JobState.Failed))
    assert(back.run(waiting.jobId)!=ran,"another run")
    assertEquals((back.lifecycle.reseedClaimOrder(),back.queueRow(waiting.jobId).bulk),(ClaimOrderReseed(1,0),Some(false)),"the row that the return wrote again")
    back.retry(waiting.jobId)
    assertEquals((back.lifecycle.reseedClaimOrder(),back.queueRow(waiting.jobId).bulk),(ClaimOrderReseed(1,1),Some(true)),"retried after the return")
  }}
}
final class EmbeddingSpaceStartDummyTest extends EmbeddingSpaceStartContract(MemoryAdapter)
