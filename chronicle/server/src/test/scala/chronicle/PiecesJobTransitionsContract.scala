package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.*
import java.util.UUID
import scala.concurrent.duration.*
import ponygirls.auth.AccountJson
import ponygirls.retrieval.*

abstract class PiecesJobTransitionsContract(backend: PiecesPreparationContract.Backend) extends munit.FunSuite {
  import PiecesPreparationContract.{Fixture as PreparationFixture,Owner,request,rows}
  import PiecesPreparationJournal.{Attempt,Key,Receipt,State}

  override val munitTimeout=2.minutes

  private val lease=300
  private val extendedLease=2*lease
  private val pageSize=64
  private val count=PiecesPreparation.WorkingRows+23
  private val vector=List(1.0,0.0,0.0)
  private val publication=IndexingStage.Publication
  private val retryable="model-timeout"
  private val terminal=UnmatchedDecision.code
  private val settings=List(ClaimOrderSetting.SourceId,ClaimOrderSetting.Waiting)
  private val lane=ClaimLane.of(0,1,1)

  private enum Stop {
    case Draft, OpenStage, Appended, Sealed
    def reached(a: Attempt): Boolean = this match {
      case Draft => a.description.nonEmpty && a.stage.isEmpty && a.pairs>0 && a.pairs<a.binding.indexed.get.pairCount
      case OpenStage => a.stage.nonEmpty && a.appended.next>0 && a.appended.next<a.binding.count
      case Appended => a.stage.nonEmpty && a.appended.next==a.binding.count && a.state==State.Preparing
      case Sealed => a.state==State.Sealed && a.receipt.isEmpty
    }
  }
  private case class Namespace(incarnation: Incarnation,head: Option[ManifestHead],records: List[ManifestRecord],
    pieces: Vector[(String,Vector[ManifestPiece])],accounts: Vector[String],memberships: Vector[AdmissionEdge],collection: Long)
  private case class Observed(pieces: Namespace,heads: Namespace,journal: Map[Key,Vector[Attempt]],
    stages: Map[StageToken,StageStatus],storedDrafts: AnyRef)

  private def pages[A](fetch: Option[A] => AdmissionPage[A]): Vector[A] =
    Iterator.unfold(Option(Option.empty[A]))(_.map { cursor =>
      val p=fetch(cursor); (p.rows,p.next.map(Some(_)))
    }).flatten.toVector
  private def namespace(index: RetrievalReads,id: String): Namespace = {
    val records=Iterator.unfold(Option(Option.empty[String]))(_.flatMap { after =>
      val page=index.manifestRecords(after,pageSize)
      page.lastOption.map(last => (page,Some(Some(last.source))))
    }).flatten.toList
    val pieces=records.map(r => r.source -> (0 until r.chunkCount by pageSize).iterator.flatMap { first =>
      index.manifestPieces(r.source,r.head.pin,first,pageSize.min(r.chunkCount-first))
    }.toVector).toVector
    Namespace(index.incarnation(id),index.manifestHead(id),records,pieces,
      pages(index.admissionAccounts(_,pageSize)),pages(index.admissionMemberships(_,pageSize)),index.collectionCheckpoint)
  }
  private def observe(f: PreparationFixture,id: UUID,keys: List[Key]): Observed = f.readTransition { (journal,pieces,heads,storedDrafts) =>
    val history=keys.map(key => key -> journal.history(key)).toMap
    val stages=history.valuesIterator.flatten.filter { a => a.receipt match {
      // A successful switch can retire its predecessor's installed token. Its journal receipt is still compared.
      case Some(Receipt.Installed(pin)) => pieces.manifestHead(a.key.session.toString).exists(_.pin==pin)
      case _ => true
    }}.flatMap(_.stage).map(token => token -> pieces.stageStatus(token)).toMap
    Observed(namespace(pieces,id.toString),namespace(heads,id.toString),history,stages,storedDrafts)
  }

  private def take(archive: SessionArchive,config: Config): Option[Claim] = {
    val profiles=Set(config.profile); val scope=ClaimScope.Owner(Owner)
    config.indexing.claimOrder match {
      case ClaimOrderSetting.SourceId => archive.claim(profiles,scope,lease)
      case ClaimOrderSetting.Waiting => archive.claimInLane(profiles,scope,lease,lane) match {
        case ClaimOutcome.Claimed(c) => Some(c)
        case ClaimOutcome.Idle => None
        case other => fail(s"could not finish the claim: $other")
      }
    }
  }
  private def publish(archive: SessionArchive,c: Claim): Boolean = archive.publishProblems(c,rows(c,count,vector))
  private def envelope(operation: Operation): ClientEnvelope = ClientEnvelope(UUID.randomUUID(),operation)

  private final class Scenario(val f: PreparationFixture,val config: Config) {
    val archive=f.archive
    val jobs=f.competing
    val auth=f.transitionAuth
    val (cookie,owner)=AccountFixtures.session(auth,Owner)
    auth.mutate(owner,envelope(Operation.CreateGroup("pieces job observers")))
    val original=PublicationFixtures.request(List(PublicationFixtures.message("n0-initial",0,"installed finding")))
    val first=archive.ingest(Owner,original)
    val id=first.sessionId
    // Exercise the real worker, including its selected claim entrance, to leave a known installed publication.
    val worker=ModelFixtures.worker(archive,new PublicationFixtures.Scripted(),new PublicationFixtures.Vectors,config,logstage.IzLogger())
    val produced=config.indexing.claimOrder match {
      case ClaimOrderSetting.SourceId => worker.once.unsafeRunSync()
      case ClaimOrderSetting.Waiting => worker.onceInLane(lane).unsafeRunSync()
    }
    assert(produced)
    assertEquals(f.job(first.jobId),JobState.Complete)
    val predecessor=Key(id,archive.session(Owner,id).view.generationId.get)
    private var keys=List(predecessor)
    val incoming=archive.ingest(Owner,request(count,Some(original.source),1))
    val initial=snapshot
    assert(initial.pieces.head.nonEmpty && initial.heads.head.nonEmpty)
    assert(initial.pieces.pieces.exists((source,pieces) => source==id.toString && pieces.nonEmpty))
    assert(initial.heads.records.exists(r => r.source==id.toString && r.description.attributes.nonEmpty))
    assert(initial.heads.accounts.contains(Owner) && initial.pieces.accounts.contains(Owner))
    assert(initial.heads.memberships.nonEmpty && initial.pieces.memberships.nonEmpty)

    def watch(key: Key): Unit = if(!keys.contains(key)) keys=keys :+ key
    def snapshot: Observed = observe(f,id,keys)
    def unchanged[A](action: String,before: Observed=snapshot)(run: => A): A =
      unchangedWithSnapshot(action,before)(run)._1
    // In this isolated fixture two adjacent actions can share their boundary: no store call or change
    // of watched keys in between. Pass only the materialized result, never a view or a transaction.
    def unchangedWithSnapshot[A](action: String,before: Observed=snapshot)(run: => A): (A,Observed) = {
      val writes=Vector.newBuilder[(String,String)]
      var after=Option.empty[Observed]
      val result=try f.observeTransitionWrites((namespace,operation) => { writes+=((namespace,operation)); () })(run)
      finally {
        assertEquals(writes.result(),Vector.empty,s"$action must not invoke a retrieval write")
        val current=snapshot
        assertEquals(current,before,action)
        after=Some(current)
      }
      result -> after.get
    }
    def claimed(): Claim = claimedWithSnapshot()._1
    def claimedWithSnapshot(before: Observed=snapshot): (Claim,Observed) = unchangedWithSnapshot("claim",before) {
      val c=take(jobs,config).getOrElse(fail("expected a queued job"))
      assertEquals(f.job(c.jobId),JobState.Running)
      c
    }
    def denied(old: Claim): Unit = unchanged("a stale execution could not advance publication") {
      assert(!publish(jobs,old))
    }
    def installed(c: Claim,on: SessionArchive,before: Observed=snapshot): Unit = {
      assert(publish(on,c),s"authorised successor did not publish revision ${c.revision}")
      assertEquals(f.job(c.jobId),JobState.Complete)
      val view=archive.session(Owner,c.sessionId).view
      assertEquals(view.revision,c.revision)
      val key=Key(c.sessionId,view.generationId.get)
      watch(key)
      val after=snapshot
      val record=after.pieces.records.find(_.source==c.sessionId.toString).get
      assertNotEquals(before.pieces.records.find(_.source==record.source).map(_.head.pin),Some(record.head.pin))
      val saved=after.journal(key).last
      saved.binding.origin match {
        case PiecesPreparationJournal.Origin.Claimed(job,run,fence,_) => assertEquals((job,run,fence),(c.jobId,c.runId,c.fence))
        case _ => fail("expected the job to resume its claimed preparation")
      }
      assertEquals(saved.receipt,Some(Receipt.Installed(record.head.pin)))
      assertEquals(after.heads,before.heads,"publication must not replace the independently installed head metadata")
    }
    private def at(stop: Stop,c: Claim)(action: Key => Unit): Boolean = {
      var entered=false
      val answer=f.afterCommit(() => if(!entered) {
        val key=Key(c.sessionId,f.staged(c))
        val checkpoint=f.joined((journal,_) => journal.history(key).last)
        if(stop.reached(checkpoint)) {
          entered=true
          watch(key)
          assertEquals(checkpoint.receipt,None)
          assertEquals(archive.session(Owner,c.sessionId).view.generationId,Some(predecessor.candidate))
          val current=snapshot
          assertEquals(current.pieces.head,initial.pieces.head)
          checkpoint.stage.foreach { token =>
            val progress=current.stages(token)
            assertEquals(progress.appended,checkpoint.appended)
            assertEquals(progress.installed,None)
            assertEquals(progress.verification.exists(_.sealedVersion),stop==Stop.Sealed)
          }
          action(key)
        }
      })(publish(archive,c))
      assert(entered,s"publication never reached $stop")
      answer
    }
    def revoked(stop: Stop,c: Claim)(action: Key => Unit): Unit = {
      var retained=Option.empty[Observed]
      assert(!at(stop,c) { key => action(key); retained=Some(snapshot) },"the in-flight publication lost authority")
      assertEquals(snapshot,retained.get,"in-flight execution wrote after losing authority")
      denied(c)
    }
    def kept(stop: Stop,c: Claim)(action: Key => Unit): Unit = {
      val before=snapshot
      assert(at(stop,c)(action),"publication was still authorised")
      assertEquals(f.job(c.jobId),JobState.Complete)
      val after=snapshot
      assertNotEquals(after.pieces.head,before.pieces.head)
      assertEquals(after.heads,before.heads)
    }
    def retry(job: UUID): Unit = {
      val e=envelope(Operation.RetryJob(job))
      val result=unchanged("owner's single retry")(auth.mutate(owner,e))
      assert(result.isInstanceOf[Result.Mutation])
      assertEquals(auth.receipt(owner,e.requestId),result)
      assertEquals(f.job(job),JobState.Queued)
    }
    def failAs(c: Claim,code: String,state: JobState,before: Observed=snapshot): Unit = {
      unchanged(s"failure record: $code",before)(jobs.fail(c,code,publication))
      assertEquals(f.job(c.jobId),state)
      assertEquals(f.verdict(c.jobId),Some(code))
    }
  }

  private def on(setting: ClaimOrderSetting,stop: Stop,label: String)(body: Scenario => Unit): Unit =
    test(s"$setting / $stop: $label") {
      val base=Fixtures.config()
      val config=base.copy(indexing=base.indexing.copy(claimOrder=setting,providerBackoff=true))
      backend.use(config,SpaceForm.Piece)(f => body(new Scenario(f,config)))
    }

  for(setting <- settings; stop <- Stop.values) {
    on(setting,stop,"progress and renewal preserve the live preparation") { s =>
      val current=s.claimed()
      s.kept(stop,current) { _ =>
        assert(s.unchanged("progress")(s.jobs.progress(current,1,2)))
        val before=s.f.transitionJob(current.jobId)
        assert(s.unchanged("renewal")(s.jobs.renew(current,extendedLease)))
        val renewed=s.f.transitionJob(current.jobId)
        assert(renewed.until.get.isAfter(before.until.get),"renewal did not extend the stored lease")
        assertEquals(renewed.copy(until=before.until),before)
        assertEquals(renewed.state,JobState.Running)
      }
    }

    on(setting,stop,"expiry rejects writes before reclaim; reclaim changes the fence, not the run") { s =>
      val old=s.claimed()
      var successor=Option.empty[Claim]
      s.revoked(stop,old) { _ =>
        s.unchanged("lease ends")(s.f.expire(old))
        assert(!s.unchanged("expired renewal")(s.jobs.renew(old,lease)))
        s.denied(old)
        val next=s.claimed()
        assertEquals((next.jobId,next.runId),(old.jobId,old.runId))
        assert(next.fence>old.fence)
        successor=Some(next)
      }
      s.installed(successor.get,s.jobs)
      s.denied(old)
    }

    on(setting,stop,"claim housekeeping supersedes an older ended lease after an independent head ingest") { s =>
      val old=s.claimed()
      var successor=Option.empty[Claim]
      s.revoked(stop,old) { _ =>
        val newer=s.archive.ingest(Owner,request(1,Some(s.original.source),old.revision))
        assertNotEquals(s.snapshot.heads.head,s.initial.heads.head,"ingest installs new head metadata first")
        assertEquals(s.f.job(old.jobId),JobState.Running,"ingest left the older live lease in place")
        assertEquals(s.unchanged("the older live lease blocks the new head")(take(s.jobs,s.config)),None)
        s.unchanged("older lease ends")(s.f.expire(old))
        val next=s.claimed()
        assertEquals(next.jobId,newer.jobId)
        assertEquals(s.f.job(old.jobId),JobState.Failed)
        assertEquals(s.f.verdict(old.jobId),Some(Jobs.supersededRevision))
        successor=Some(next)
      }
      s.installed(successor.get,s.jobs)
    }

    on(setting,stop,"claim housekeeping ends an exhausted head; the owner's retry can publish") { s =>
      val old=(1 until Jobs.attemptLimit).foldLeft(s.claimed()) { (c,_) =>
        s.unchanged("expire a charged attempt")(s.f.expire(c)); s.claimed()
      }
      s.revoked(stop,old) { _ =>
        s.unchanged("expire the final charged attempt")(s.f.expire(old))
        assertEquals(s.unchanged("exhaustion housekeeping")(take(s.jobs,s.config)),None)
        assertEquals(s.f.job(old.jobId),JobState.Failed)
        assertEquals(s.f.verdict(old.jobId),Some("lease-exhausted"))
        s.retry(old.jobId)
      }
      s.installed(s.claimed(),s.jobs)
    }

    on(setting,stop,"deferral returns the head to the queue") { s =>
      val old=s.claimed()
      s.revoked(stop,old) { _ =>
        assert(s.unchanged("defer")(s.jobs.defer(old,LargeJobs.windows+1)))
        assertEquals(s.f.job(old.jobId),JobState.Queued)
      }
      s.installed(s.claimed(),s.jobs)
    }

    on(setting,stop,"charged failure invalidates the attempt even before another claim") { s =>
      val old=s.claimed()
      s.revoked(stop,old)(_ => s.failAs(old,retryable,JobState.Queued))
      s.installed(s.claimed(),s.jobs)
    }

    on(setting,stop,"parking after consent loss leaves the checkpoint for a new claim") { s =>
      val old=s.claimed()
      s.revoked(stop,old) { _ =>
        s.f.indexing(false)
        s.unchanged("park")(s.jobs.fail(old,retryable,publication))
        assertEquals(s.f.job(old.jobId),JobState.Queued)
        assertEquals(s.unchanged("no claim while indexing disabled")(take(s.jobs,s.config)),None)
        s.f.indexing(true)
      }
      s.installed(s.claimed(),s.jobs)
    }

    on(setting,stop,"consent off and on invalidates an otherwise unchanged Running claim before reclaim") { s =>
      val old=s.claimed()
      s.revoked(stop,old) { _ =>
        val before=s.f.transitionJob(old.jobId)
        assertEquals((before.state,before.run,before.fence,before.indexingEpoch),
          (JobState.Running,old.runId,old.fence,old.indexingEpoch))
        s.unchanged("turn indexing off")(s.f.indexing(false))
        s.unchanged("turn indexing on again")(s.f.indexing(true))
        assertEquals(s.f.transitionJob(old.jobId),before,"no park, retry or reclaim changed the old lease")
      }
      val next=s.claimed()
      assertEquals((next.jobId,next.runId),(old.jobId,old.runId))
      assert(next.indexingEpoch>old.indexingEpoch && next.fence>old.fence)
      s.installed(next,s.jobs)
    }

    for(provider <- List(false,true)) on(setting,stop,if(provider) "provider back-off and lost answer" else "transient hold and lost answer") { s =>
      val old=s.claimed()
      val fault=ProviderFailure(retryable,publication,ProviderFailureClass.Charged,None)
      def record(archive: SessionArchive): TransientOutcome | ProviderOutcome = {
        val deadline=Deadline.now+30.seconds
        if(provider) archive.holdProvider(old,fault,deadline) else archive.holdTransient(old,Some(publication),deadline)
      }
      s.revoked(stop,old) { _ =>
        val lost=intercept[StorageFailure](s.unchanged("record a hold whose answer was lost")(s.f.loseTransitionRecord(provider)(record)))
        assertEquals(lost.failureClass,StorageFailureClass.Unavailable)
        assertEquals(s.f.job(old.jobId),JobState.Queued)
        val result=s.unchanged("recover the hold's outcome")(record(s.jobs))
        result match {
          case TransientOutcome.Held(1,_) | ProviderOutcome.Held(1,_) => ()
          case other => fail(s"first failure was not held: $other")
        }
        assertEquals(s.unchanged("replay of the record again")(record(s.jobs)),result)
        s.f.positionTransitionHold(old,pastEnd=false)
        assertEquals(s.unchanged("hold prevents a claim")(take(s.jobs,s.config)),None)
      }
      s.f.positionTransitionHold(old,pastEnd=true)
      val next=s.claimed()
      assertEquals(s.unchanged("a late record cannot affect its successor")(record(s.jobs)),if(provider) ProviderOutcome.Ended else TransientOutcome.Ended)
      s.installed(next,s.jobs)
    }

    on(setting,stop,"single retry of Failed preserves the run, but does not restore the old claim") { s =>
      val old=s.claimed()
      s.revoked(stop,old) { _ =>
        s.failAs(old,terminal,JobState.Failed)
        s.retry(old.jobId)
      }
      val next=s.claimed()
      assertEquals(next.runId,old.runId)
      s.installed(next,s.jobs)
    }

    on(setting,stop,"single retry of Complete leaves another live preparation undisturbed") { s =>
      val current=s.claimed()
      val sibling=s.archive.ingest(Owner,request(1,None,0))
      val completed=s.claimed()
      assertEquals(completed.jobId,sibling.jobId)
      s.installed(completed,s.jobs)
      s.kept(stop,current) { _ =>
        s.retry(completed.jobId)
        s.denied(completed)
        val next=s.claimed()
        assertEquals(next.jobId,completed.jobId)
        assertNotEquals(next.runId,completed.runId)
        s.installed(next,s.jobs)
      }
    }

    for(mass <- List(false,true)) on(setting,stop,if(mass) "mass retry plan, stale selection, apply and receipt replay" else "bulk retry plan, stale selection, apply and receipt replay") { s =>
      val old=s.claimed()
      s.revoked(stop,old) { _ =>
        // Make the selection go A -> AB with distinct source histories. Only A was in the stale preview.
        s.failAs(old,terminal,JobState.Failed)
        def plan(): (ClientEnvelope,Observed) = if(mass) {
          val (p,after)=s.unchangedWithSnapshot("mass retry plan")(s.auth.previewMassRetry(s.owner))
          envelope(Operation.ApplyMassRetry(p.targetProfile,p.selectionHash,true)) -> after
        } else {
          val (p,after)=s.unchangedWithSnapshot("bulk retry plan")(s.auth.previewRetryFailed(s.owner))
          envelope(Operation.ApplyRetryFailed(p.targetProfile,p.selectionHash,true)) -> after
        }
        val (stale,_)=plan()
        val sibling=s.archive.ingest(Owner,request(1,None,0))
        val (other,afterClaim)=s.claimedWithSnapshot()
        assertEquals(other.jobId,sibling.jobId)
        s.failAs(other,AnnotationAttempts.exhaustedCode,JobState.Failed,afterClaim)
        val refused=s.unchanged("stale selection")(s.auth.mutate(s.owner,stale))
        refused match { case Result.Error(e) => assertEquals(e.code,"conflict"); case other => fail(s"applied stale selection: $other") }
        assertEquals(s.f.job(old.jobId),JobState.Failed)
        assertEquals(s.f.job(sibling.jobId),JobState.Failed)
        val (fresh,afterPlan)=plan()
        val applied=s.unchanged("apply retries without rewriting either index",afterPlan)(s.auth.mutate(s.owner,fresh))
        applied match {
          case Result.MassRetried(r) if mass => assertEquals((r.counts.renewed,r.counts.requeued),(1L,1L))
          case Result.RetryFailed(r) if !mass => assertEquals(r.counts.eligibleCurrentFailed,2L)
          case other => fail(s"retry not applied: $other")
        }
        assertEquals(s.f.job(old.jobId),JobState.Queued)
        assertEquals(s.f.job(sibling.jobId),JobState.Queued)
        val (replayed,afterReplay)=s.unchangedWithSnapshot("accepted receipt replay")(s.auth.mutate(s.owner,fresh))
        assertEquals(replayed,applied)
        assertEquals(s.unchanged("refused receipt replay",afterReplay)(s.auth.mutate(s.owner,stale)),refused)
      }
      val (first,afterFirst)=s.claimedWithSnapshot()
      val (second,afterSecond)=s.claimedWithSnapshot(afterFirst)
      val next=List(first,second).find(_.jobId==old.jobId).get
      if(mass) assertNotEquals(next.runId,old.runId) else assertEquals(next.runId,old.runId)
      s.installed(next,s.jobs,afterSecond)
    }

    on(setting,stop,"rebuild moves authority to a new run; receipt replay does not invalidate it") { s =>
      val old=s.claimed()
      var successor=Option.empty[Claim]
      s.revoked(stop,old) { _ =>
        val plan=s.unchanged("rebuild plan")(s.auth.previewOwnerReindex(s.owner))
        val e=envelope(Operation.ApplyOwnerReindex(plan.targetProfile,plan.selectionHash,true))
        val applied=s.unchanged("apply rebuild")(s.auth.mutate(s.owner,e))
        assert(applied.isInstanceOf[Result.OwnerReindexed])
        assertEquals(s.f.job(old.jobId),JobState.Queued)
        val next=s.claimed()
        assertEquals(next.jobId,old.jobId)
        assertNotEquals(next.runId,old.runId)
        assert(next.targetEpoch>old.targetEpoch)
        assertEquals(s.unchanged("rebuild replay after the successor takes authority")(s.auth.mutate(s.owner,e)),applied)
        successor=Some(next)
      }
      s.installed(successor.get,s.jobs)
    }

    on(setting,stop,"profile switch fences the old profile, but queues no backfill") { s =>
      val old=s.claimed()
      val nextConfig=s.config.copy(annotation=s.config.annotation.copy(model="pieces-job-transitions-next"))
      var successor=Option.empty[(SessionArchive,Claim)]
      s.revoked(stop,old) { _ =>
        val (archive,auth)=s.f.startTransitionProfile(nextConfig)
        val owner=auth.browser(s.cookie)
        val plan=s.unchanged("profile switch plan")(auth.previewOwnerProfileSwitch(owner))
        assertEquals((plan.currentProfile,plan.targetProfile),(old.profile,nextConfig.profile))
        val e=OwnerProfileSwitch.Apply(UUID.randomUUID(),plan.targetProfile,plan.selectionHash)
        def switch(): Unit = auth.applyOwnerProfileSwitch(owner,e,Vector(AccountJson.actor(Owner)))
        s.unchanged("profile switch")(switch())
        assertEquals(s.f.job(old.jobId),JobState.Failed)
        assertEquals(s.f.verdict(old.jobId),Some(OwnerProfileSwitch.superseded))
        s.unchanged("profile switch receipt replay")(switch())
        assertEquals(s.unchanged("profile switch queues no backfill")(take(archive,nextConfig)),None)
        val head=archive.ingest(Owner,request(1,Some(s.original.source),old.revision))
        val next=s.unchanged("claim under the new profile")(take(archive,nextConfig)).get
        assertEquals(next.jobId,head.jobId)
        assert(next.targetEpoch>old.targetEpoch)
        successor=Some((archive,next))
      }
      val (archive,next)=successor.get
      s.installed(next,archive)
    }
  }
}
