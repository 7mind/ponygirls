package chronicle

import chronicle.api.*
import java.time.{Clock,Instant,ZoneOffset}
import java.time.temporal.ChronoUnit
import java.util.UUID
import ponygirls.auth.{IndexingPreferenceSql,IndexingService}

/** Activity's claim-order view (claim-order spec §7, design note §6, B6) over a real archive: why a job is not running, its
  * waiting age and class, the per-class counts of the owner's own jobs, and "N ahead" — the only value that reads other
  * owners' jobs, as a count. Every order comes from stored fixture values; the read is evaluated at a fixed observation
  * instant, so leases and back-offs are stored relative to it.
  *
  * On both stores (slice F7): a case ingests through the archive's port, sets job rows, the owners' indexing choices and
  * a user's enabled flag through the store's hooks (QueueHooks.plant and chooseIndexing, ContractStore.disable), reads
  * through the store's Activity index (ActivityHooks: PostgresActivity with the statements of ActivityQueueSql on
  * PostgreSQL, MemoryActivity with ClaimRule over the queue of the in-memory archive) and, where it shows that the
  * advertised order is the claim's, claims through the archive's port. */
abstract class ActivityClaimOrderContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  /** A case that needs these parts of its store beside its Activity index: a case of the stores that have them (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  /** A case's store with its observation instant: the store's clock when the case began, in whole seconds (PostgreSQL's is
    * the database's; an in-memory store's stands at its start). Every read of `activity` is judged at it, whatever the
    * store's clock says by then; the real claims some cases make are judged by the store's clock, at it or shortly after. */
  private final case class Fixture(store: ContractStore,now: Instant) {
    def archive: SessionArchive = store.archive
    def minutes(n: Long): Instant = now.plusSeconds(n*60)
  }
  /** One empty store for one case, under the default configuration. */
  protected def withStore(run: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(run)
  private def withFixture(run: Fixture => Unit): Unit = withStore(store => run(Fixture(store,store.now.truncatedTo(ChronoUnit.SECONDS))))
  private final case class Row(owner: String,session: UUID,job: UUID,title: String,identity: SourceIdentity)
  private def source(f: Fixture,owner: String,title: String): Row = {
    val base=Fixtures.snapshot()
    val receipt=f.archive.ingest(owner,base.copy(metadata=base.metadata.copy(title=title)))
    Row(owner,receipt.sessionId,receipt.jobId,title,base.source)
  }
  /** Revision 2 of `row`'s source (other content); returns its job. */
  private def revise(f: Fixture,row: Row): Row = {
    val base=Fixtures.snapshot()
    val text="synthetic second revision"
    val raw=base.files.head.content.replace(base.messages.head.text,text)
    val request=base.copy(source=row.identity,expectedRevision=1,digest=Wire.hash(raw),files=List(base.files.head.copy(content=raw,sha256=Wire.hash(raw))),
      metadata=base.metadata.copy(title=row.title),messages=List(base.messages.head.copy(text=text)))
    val receipt=f.archive.ingest(row.owner,request)
    assertEquals(receipt.revision,2)
    row.copy(job=receipt.jobId)
  }
  private def epoch(f: Fixture,owner: String): Long = f.store.queue.owners(owner).indexingEpoch
  /** Stores a job row exactly: state, lease, attempts, waiting age, class, window count and its indexing epoch (the owner's
    * current one, unless `invalidated`). */
  private def set(f: Fixture,row: Row,state: JobState,lease: Option[Instant]=None,attempts: Int=0,waiting: Option[Instant]=None,bulk: Option[Boolean]=Some(false),total: Option[Int]=None,invalidated: Boolean=false): Unit = {
    val e=epoch(f,row.owner)+(if(invalidated) 7 else 0)
    f.store.plant(row.job)(_.copy(state=state,attempts=attempts,indexingEpoch=e,until=lease,waitingSince=waiting,bulk=bulk,total=total))
  }
  /** Activity of a deployment with `lanes` worker lanes (the default four unless a case needs one), observing at the case's instant. */
  private def activity(f: Fixture,mode: ClaimOrderMode,lanes: Int=4): ActivityIndex = f.store.activity(ActivityClaimOrderView(mode,lanes),Clock.fixed(f.now,ZoneOffset.UTC))
  protected val waiting=ClaimOrderMode.Waiting(1,1)
  protected def query(scope: ActivityJobScope=ActivityJobScope.All): ActivityJobsQuery = ActivityJobsQuery(None,scope,"",ActivityJobSort.JobId,SortDirection.Asc,None,100)
  /** A job of the claim-order read: the job list's row and its claim-order entry (the dashboard merges them by job id). */
  private final case class Claimed(item: ActivityJob,claim: ActivityJobClaimOrder) {
    def job: JobInfo = item.job
    def session: SessionInfo = item.session
    def leaseActive: Boolean = item.leaseActive
    def waiting: Option[ActivityJobWaiting] = claim.waiting
    def ahead: Option[Long] = claim.ahead
    def waitingSince: Option[String] = claim.waitingSince
    def bulk: Option[Boolean] = claim.bulk
  }
  private def merged(result: ActivityClaimOrderJobsResult): List[Claimed] = {
    assertEquals(result.jobs.map(_.jobId),result.page.jobs.map(_.job.id),"one claim-order entry per job, in the page's order")
    result.page.jobs.zip(result.jobs).map(Claimed.apply)
  }
  protected def claimQuery(q: ActivityJobsQuery=query(),order: Option[ActivityClaimOrderSort]=None): ActivityClaimOrderJobsQuery = ActivityClaimOrderJobsQuery(q,order)
  private def jobs(f: Fixture,mode: ClaimOrderMode,owner: String,lanes: Int=4): Map[UUID,Claimed] =
    merged(activity(f,mode,lanes).claimOrderJobs(owner,claimQuery())).map(j => j.job.id -> j).toMap
  protected def user(owner: String): UserInfo = UserInfo(owner,owner,List(Scope.Read))
  private def summary(f: Fixture,mode: ClaimOrderMode,owner: String,lanes: Int=4): ActivityQueue = activity(f,mode,lanes).claimOrderSummary(user(owner)).queue
  protected val collectors=ActivityQuery("",ActivityCollectorSort.CollectorId,SortDirection.Asc,None,100)
  /** Every Activity read of `owner` through `read`, by its name. */
  protected def reads(read: ActivityIndex,owner: String): List[(String,() => Any)] = List(
    "summary" -> (() => read.summary(user(owner),collectors)),"jobs" -> (() => read.jobs(owner,query())),
    "claimOrderSummary" -> (() => read.claimOrderSummary(user(owner))),"claimOrderJobs" -> (() => read.claimOrderJobs(owner,claimQuery())))

  on()("defaults: today's claim order unless configured") {
    assertEquals(ClaimOrderMode.of(Fixtures.config()),ClaimOrderMode.SourceId)
  }

  on(StorePart.Content,StorePart.Jobs)("every waiting reason from the stored row, a Running row with an ended lease never reported as running, the size reason by the claim order") { withFixture { f =>
    val queued=source(f,"a","queued"); val held=source(f,"a","held"); val sized=source(f,"a","sized"); val expired=source(f,"a","expired")
    val exhausted=source(f,"a","exhausted"); val invalidated=source(f,"a","invalidated"); val running=source(f,"a","running")
    val failed=source(f,"a","failed")
    set(f,queued,JobState.Queued,waiting=Some(f.minutes(-50)))
    set(f,held,JobState.Queued,lease=Some(f.minutes(30)),attempts=2,waiting=Some(f.minutes(-40)))
    set(f,sized,JobState.Queued,waiting=Some(f.minutes(-30)),bulk=Some(true),total=Some(150))
    set(f,expired,JobState.Running,lease=Some(f.minutes(-5)),attempts=2,waiting=Some(f.minutes(-20)))
    set(f,exhausted,JobState.Running,lease=Some(f.minutes(-5)),attempts=Jobs.attemptLimit,waiting=Some(f.minutes(-10)))
    set(f,invalidated,JobState.Running,lease=Some(f.minutes(10)),attempts=1,waiting=Some(f.minutes(-8)),invalidated=true)
    set(f,running,JobState.Running,lease=Some(f.minutes(10)),attempts=1,waiting=Some(f.minutes(-6)))
    set(f,failed,JobState.Failed,attempts=5,waiting=Some(f.minutes(-4)))
    // A source whose older revision is still Running with a valid lease: its next revision's job waits for it, and the
    // older job is not current.
    val blocked=source(f,"a","blocked")
    set(f,blocked,JobState.Running,lease=Some(f.store.now.plusSeconds(3600)),attempts=1,waiting=Some(f.minutes(-3)))
    val blockedHead=revise(f,blocked)
    set(f,blockedHead,JobState.Queued,waiting=Some(f.minutes(-3)))
    List(ClaimOrderMode.SourceId -> ActivityJobWaiting.AwaitingLargePermit(),waiting -> ActivityJobWaiting.AwaitingLargeLane()).foreach { (mode,large) =>
      val read=jobs(f,mode,"a")
      def reason(row: Row): Option[ActivityJobWaiting] = read(row.job).waiting
      assertEquals(reason(queued),Some(ActivityJobWaiting.Queued()),mode.toString)
      assertEquals(reason(held),Some(ActivityJobWaiting.Held(f.minutes(30).toString)))
      assertEquals(reason(sized),Some(large),mode.toString)
      assertEquals(reason(expired),Some(ActivityJobWaiting.LeaseExpiredAwaitingReclaim()))
      assert(!read(expired.job).leaseActive)
      assertEquals(reason(exhausted),Some(ActivityJobWaiting.LeaseExhaustedPending()))
      assert(!read(exhausted.job).leaseActive)
      assertEquals(reason(invalidated),Some(ActivityJobWaiting.AwaitingReclaim()))
      assertEquals(reason(running),None); assert(read(running.job).leaseActive)
      assertEquals(reason(failed),None)
      assertEquals(reason(blockedHead),Some(ActivityJobWaiting.BlockedByOlderRevision(1)))
      assertEquals(reason(blocked),None,"an older revision has no scheduler reason")
      assertEquals(read(queued.job).waitingSince,Some(f.minutes(-50).toString)); assertEquals(read(queued.job).bulk,Some(false))
      assertEquals(read(sized.job).bulk,Some(true))
      // Only candidates have a position.
      List(held,exhausted,running,failed,blockedHead).foreach(row => assertEquals(read(row.job).ahead,None,row.title))
      // Under today's order with several lanes only a job the large-job permit is needed for has a single rank.
      val ranked=if(mode==ClaimOrderMode.SourceId) List(sized) else List(queued,sized,expired,invalidated)
      ranked.foreach(row => assert(read(row.job).ahead.nonEmpty,row.title))
      List(queued,expired,invalidated).filterNot(ranked.contains).foreach(row => assertEquals(read(row.job).ahead,None,row.title))
    }
    // The older revision's lease ends: still not current, no reason; the claim's first phase supersedes it before it
    // selects, so its head is no longer held: Queued.
    set(f,blocked,JobState.Running,lease=Some(f.minutes(-1)),attempts=1,waiting=Some(f.minutes(-3)))
    val after=jobs(f,ClaimOrderMode.SourceId,"a")
    assertEquals(after(blocked.job).waiting,None)
    assertEquals(after(blockedHead.job).waiting,Some(ActivityJobWaiting.Queued()))
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts)("an owner whose indexing is off: IndexingOff before reclaim, hold or size, and no position") { withFixture { f =>
    val expired=source(f,"a","expired"); val invalidated=source(f,"a","invalidated"); val held=source(f,"a","held"); val sized=source(f,"a","sized")
    val queued=source(f,"a","queued")
    set(f,expired,JobState.Running,lease=Some(f.minutes(-5)),attempts=2,waiting=Some(f.minutes(-20)))
    set(f,held,JobState.Queued,lease=Some(f.minutes(30)),waiting=Some(f.minutes(-10)))
    set(f,sized,JobState.Queued,waiting=Some(f.minutes(-30)),total=Some(150))
    set(f,queued,JobState.Queued,waiting=Some(f.minutes(-40)))
    set(f,invalidated,JobState.Running,lease=Some(f.minutes(10)),attempts=1,waiting=Some(f.minutes(-8)),invalidated=true)
    f.store.chooseIndexing("a",false)
    List(ClaimOrderMode.SourceId,waiting).foreach { mode =>
      val read=jobs(f,mode,"a")
      List(expired,invalidated,held,sized,queued).foreach { row =>
        assertEquals(read(row.job).waiting,Some(ActivityJobWaiting.IndexingOff()),row.title)
        assertEquals(read(row.job).ahead,None,row.title)
      }
      val counts=summary(f,mode,"a")
      assertEquals(counts.fresh,ActivityClassQueue(5,0,0,0,Some(f.minutes(-40).toString)))
      assertEquals(counts.awaitingLarge,0L); assertEquals(counts.largeAhead,None)
    }
  }}

  on(StorePart.Content,StorePart.Jobs)("the 25 Nov case: two head jobs Running with ended leases behind queued work read as awaiting reclaim, never running or queued") { withFixture { f =>
    val behind=(1 to 6).map(n => source(f,"a",s"queued-$n")).toList
    behind.zipWithIndex.foreach((row,n) => set(f,row,JobState.Queued,waiting=Some(f.minutes(-10L-n))))
    val small=source(f,"a","small"); val large=source(f,"a","large")
    set(f,small,JobState.Running,lease=Some(f.minutes(-30)),attempts=1,waiting=Some(f.minutes(-120)))
    set(f,large,JobState.Running,lease=Some(f.minutes(-30)),attempts=1,waiting=Some(f.minutes(-110)),total=Some(150))
    List(ClaimOrderMode.SourceId,waiting).foreach { mode =>
      val read=jobs(f,mode,"a")
      List(small,large).foreach { row =>
        val job=read(row.job)
        assertEquals(job.waiting,Some(ActivityJobWaiting.LeaseExpiredAwaitingReclaim()),row.title)
        assertEquals(job.job.state,JobState.Running); assert(!job.leaseActive)
      }
      assertEquals(activity(f,mode).summary(user("a"),collectors).current.activeRunning,0L)
      assertEquals(summary(f,mode,"a").fresh,ActivityClassQueue(8,8,0,2,Some(f.minutes(-120).toString)))
    }
    // Waiting: the oldest of their class. Both are fresh: the small one first, the large one behind it.
    val ordered=jobs(f,waiting,"a")
    assertEquals(ordered(small.job).ahead,Some(0L)); assertEquals(ordered(large.job).ahead,Some(1L))
    assertEquals(behind.map(row => ordered(row.job).ahead.get),List(2L,3L,4L,5L,6L,7L).reverse)
  }}

  /** Owner `a`'s jobs, and owner `b`'s planted ahead of them in every order: `b`'s jobs are older, and "b" sorts after
    * "a" only in today's owner order. */
  private final case class Planted(a: Map[String,Row],b: Map[String,Row])
  private def plantA(f: Fixture): Map[String,Row] = {
    val rows=List("a-fresh","a-bulk","a-reclaim","a-sized","a-held","a-unclassified").map(t => t -> source(f,"a",t)).toMap
    set(f,rows("a-fresh"),JobState.Queued,waiting=Some(f.minutes(-10)))
    set(f,rows("a-bulk"),JobState.Queued,waiting=Some(f.minutes(-20)),bulk=Some(true))
    set(f,rows("a-reclaim"),JobState.Running,lease=Some(f.minutes(-1)),attempts=1,waiting=Some(f.minutes(-30)))
    set(f,rows("a-sized"),JobState.Queued,waiting=Some(f.minutes(-5)),bulk=Some(true),total=Some(150))
    set(f,rows("a-held"),JobState.Queued,lease=Some(f.minutes(20)),waiting=Some(f.minutes(-60)))
    set(f,rows("a-unclassified"),JobState.Queued,waiting=None,bulk=None)
    rows
  }
  private def plantB(f: Fixture): Map[String,Row] = {
    val rows=List("b-fresh-old","b-fresh-mid","b-bulk","b-sized","b-fresh-new","b-held").map(t => t -> source(f,"b",t)).toMap
    set(f,rows("b-fresh-old"),JobState.Queued,waiting=Some(f.minutes(-40)))
    set(f,rows("b-fresh-mid"),JobState.Queued,waiting=Some(f.minutes(-15)))
    set(f,rows("b-bulk"),JobState.Queued,waiting=Some(f.minutes(-25)),bulk=Some(true))
    set(f,rows("b-sized"),JobState.Queued,waiting=Some(f.minutes(-50)),total=Some(150))
    set(f,rows("b-fresh-new"),JobState.Queued,waiting=Some(f.minutes(-1)))
    set(f,rows("b-held"),JobState.Queued,lease=Some(f.minutes(20)),waiting=Some(f.minutes(-70)))
    rows
  }

  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts)("ahead under Waiting: candidates of every eligible owner before the job in its class order, sized jobs in lane 0's") { withFixture { f =>
    plantA(f)
    def ahead(owner: String): Map[String,Option[Long]] = jobs(f,waiting,owner).values.map(j => j.session.metadata.title -> j.ahead).toMap
    assertEquals(ahead("a"),Map("a-fresh" -> Some(1L),"a-bulk" -> Some(0L),"a-reclaim" -> Some(0L),"a-sized" -> Some(0L),"a-held" -> None,"a-unclassified" -> None))
    plantB(f)
    assertEquals(ahead("a"),Map("a-fresh" -> Some(3L),"a-bulk" -> Some(1L),"a-reclaim" -> Some(1L),"a-sized" -> Some(1L),"a-held" -> None,"a-unclassified" -> None))
    assertEquals(ahead("b"),Map("b-fresh-old" -> Some(0L),"b-fresh-mid" -> Some(2L),"b-bulk" -> Some(0L),"b-sized" -> Some(0L),"b-fresh-new" -> Some(4L),"b-held" -> None))
    val queue=summary(f,waiting,"a")
    assertEquals(queue.claimOrder,ActivityClaimOrder.Waiting)
    assertEquals(queue.awaitingLarge,1L); assertEquals(queue.largeAhead,Some(1L))
    // An owner whose indexing is off is not eligible: its jobs are not ahead of anyone's.
    f.store.chooseIndexing("b",false)
    assertEquals(ahead("a")("a-fresh"),Some(1L))
  }}

  private def uuidOrder(x: UUID,y: UUID): Int = java.util.Arrays.compareUnsigned(bytes(x),bytes(y))
  private def bytes(u: UUID): Array[Byte] = java.nio.ByteBuffer.allocate(16).putLong(u.getMostSignificantBits).putLong(u.getLeastSignificantBits).array()
  /** The advertised order: every job of `owners` with a rank, by rank. */
  private def advertised(f: Fixture,mode: ClaimOrderMode,lanes: Int,owners: String*): List[(UUID,Long)] =
    owners.toList.flatMap(owner => jobs(f,mode,owner,lanes).values.flatMap(j => j.ahead.map(j.job.id -> _))).sortBy(_._2)

  on(StorePart.Content,StorePart.Jobs)("ahead under SourceId: today's order (owner id, then source id) over every candidate with one lane; with more, only for jobs the permit is needed for") { withFixture { f =>
    val a=plantA(f); val b=plantB(f)
    val candidates=List("a-fresh","a-bulk","a-reclaim","a-unclassified","a-sized").map(a)++List("b-fresh-old","b-fresh-mid","b-bulk","b-fresh-new","b-sized").map(b)
    def earlier(row: Row): Long = candidates.count(o => o.owner<row.owner || (o.owner==row.owner && uuidOrder(o.session,row.session)<0)).toLong
    def read(lanes: Int): Map[String,Option[Long]] = List("a","b").flatMap(owner => jobs(f,ClaimOrderMode.SourceId,owner,lanes).values.map(j => j.session.metadata.title -> j.ahead)).toMap
    val held=Map("a-held" -> None,"b-held" -> None)
    assertEquals(read(1),candidates.map(r => r.title -> Some(earlier(r))).toMap++held)
    // b's small jobs come after a's sized one in owner order: with one lane (the permit at every claim) it is ahead of them.
    assert(List("b-fresh-old","b-fresh-mid","b-bulk","b-fresh-new").forall(t => read(1)(t).exists(_>=earlier(a("a-sized"))+1)))
    val permitOnly=Set("a-sized","b-sized")
    assertEquals(read(4),candidates.map(r => r.title -> Option.when(permitOnly(r.title))(earlier(r))).toMap++held)
  }}

  on(StorePart.Content,StorePart.Jobs)("the advertised order is the claim's: with one lane, successive real claims take the jobs in rank order across owners") { withFixture { f =>
    plantA(f); plantB(f)
    val order=advertised(f,ClaimOrderMode.SourceId,1,"a","b")
    assertEquals(order.map(_._2),order.indices.map(_.toLong).toList,"ranks are 0..n-1 without gaps across owners")
    val claimed=order.map(_ => f.archive.claim(f.archive.knownProfiles,ClaimScope.AllOwners,300,LargeJobs.Admitted).map(_.jobId))
    assertEquals(claimed,order.map(r => Some(r._1)))
    assertEquals(f.archive.claim(f.archive.knownProfiles,ClaimScope.AllOwners,300,LargeJobs.Admitted),None,"no candidate was left unranked")
  }}

  on(StorePart.Content,StorePart.Jobs)("the advertised order is the claim's under Waiting: real lane claims (ClaimOrder) take each group in rank order — lane 0 the sized jobs, a bulk lane the bulk class, a fresh lane the fresh class") { withFixture { f =>
    plantA(f); plantB(f)
    val read=List("a","b").flatMap(owner => jobs(f,waiting,owner).values).filter(_.ahead.nonEmpty)
    def group(j: Claimed): String = if(j.job.state==JobState.Queued && j.job.totalWindows.nonEmpty) "sized" else if(j.bulk.contains(true)) "bulk" else "fresh"
    List("sized" -> ClaimLane.of(0,1,1),"bulk" -> ClaimLane.of(1,1,1),"fresh" -> ClaimLane.of(2,1,1)).foreach { (name,lane) =>
      val advertised=read.filter(j => group(j)==name).sortBy(_.ahead.get)
      assert(advertised.size>=2,name)
      assertEquals(advertised.map(_.ahead.get),advertised.indices.map(_.toLong).toList,s"$name ranks are 0..n-1")
      val claimed=advertised.map(_ => f.archive.claimInLane(f.archive.knownProfiles,ClaimScope.AllOwners,300,lane) match {
        case ClaimOutcome.Claimed(claim) => Some(claim.jobId)
        case other => fail(s"$name: $other")
      })
      assertEquals(claimed,advertised.map(j => Some(j.job.id)),s"$name: the lane's claims follow the advertised order")
    }
  }}

  on(StorePart.Content,StorePart.Jobs)("candidates follow the claim's predicates: an older revision whose lease ended does not hold its head (the claim supersedes it first); a Running head without a lease is never a candidate") { withFixture { f =>
    val freed=source(f,"a","freed"); val unleased=source(f,"a","unleased"); val held=source(f,"a","held-by-older")
    List(freed,held).foreach(row => set(f,row,JobState.Running,lease=Some(f.store.now.plusSeconds(3600)),attempts=1,waiting=Some(f.minutes(-30))))
    val freedHead=revise(f,freed); val heldHead=revise(f,held)
    set(f,freed,JobState.Running,lease=Some(f.minutes(-5)),attempts=1,waiting=Some(f.minutes(-30)))
    set(f,freedHead,JobState.Queued,waiting=Some(f.minutes(-20))); set(f,heldHead,JobState.Queued,waiting=Some(f.minutes(-25)))
    set(f,unleased,JobState.Running,lease=None,attempts=1,waiting=Some(f.minutes(-40)))
    List((ClaimOrderMode.SourceId,1),(waiting,4)).foreach { (mode,lanes) =>
      val read=jobs(f,mode,"a",lanes)
      assertEquals((read(freedHead.job).waiting,read(freedHead.job).ahead),(Some(ActivityJobWaiting.Queued()),Some(0L)),mode.toString)
      assertEquals((read(heldHead.job).waiting,read(heldHead.job).ahead),(Some(ActivityJobWaiting.BlockedByOlderRevision(1)),None),mode.toString)
      assertEquals((read(unleased.job).waiting,read(unleased.job).ahead,read(unleased.job).leaseActive),(Some(ActivityJobWaiting.RunningWithoutLease()),None,false),mode.toString)
      val counts=summary(f,mode,"a",lanes).fresh
      assertEquals((counts.queued,counts.claimable,counts.awaitingReclaim),(3L,1L,0L),mode.toString)
    }
    assertEquals(f.archive.claim(f.archive.knownProfiles,ClaimScope.AllOwners,300,LargeJobs.Admitted).map(_.jobId),Some(freedHead.job),"the next real claim takes the advertised candidate")
    assertEquals(f.archive.claim(f.archive.knownProfiles,ClaimScope.AllOwners,300,LargeJobs.Admitted),None,"neither the held head nor the unleased Running job is taken")
  }}

  on(StorePart.Content,StorePart.Jobs)("the Class and Why-not-running orders are deterministic and page by cursor: reasons in their precedence, then none; bulk, fresh, then unclassified") { withFixture { f =>
    plantA(f); plantB(f)
    List(ActivityClaimOrderSort.WaitingReason,ActivityClaimOrderSort.JobClass).foreach { sort => List(SortDirection.Asc,SortDirection.Desc).foreach { direction =>
      val q=query().copy(direction=direction)
      val whole=merged(activity(f,waiting).claimOrderJobs("a",claimQuery(q,Some(sort))))
      val paged=Iterator.unfold(Option(Option.empty[String])) { cursor => cursor.map { at =>
        val page=activity(f,waiting).claimOrderJobs("a",claimQuery(q.copy(cursor=at,limit=1),Some(sort))); (merged(page),page.page.nextCursor.map(Some(_)))
      }}.flatten.toList
      assertEquals(paged.map(_.job.id),whole.map(_.job.id),s"$sort $direction")
      def key(j: Claimed): Option[Int] = sort match {
        case ActivityClaimOrderSort.JobClass => j.bulk.map(b => if(b) 0 else 1)
        case _ => j.waiting.map(w => ActivityQueueSql.reasonOrder.indexOf(w.getClass.getSimpleName)+1)
      }
      val keyed=whole.map(key)
      val (present,missing)=(keyed.takeWhile(_.nonEmpty).flatten,keyed.dropWhile(_.nonEmpty))
      assert(missing.forall(_.isEmpty),s"$sort $direction: no key last")
      assertEquals(present,if(direction==SortDirection.Asc) present.sorted else present.sorted.reverse,s"$sort $direction")
      assert(present.distinct.size>1,s"$sort $direction orders distinct keys")
    }}
  }}

  on(StorePart.Content,StorePart.Jobs)("another owner's jobs change only the ahead counts of the claim-order read: no other field or byte of any response, and nothing of theirs is named") { withFixture { f =>
    plantA(f)
    val user=this.user("a")
    def responses(mode: ClaimOrderMode): (ActivityClaimOrderJobsResult,ActivityClaimOrderSummaryResult,ActivityJobsResult,ActivityResult) = {
      val read=activity(f,mode)
      (read.claimOrderJobs("a",claimQuery()),read.claimOrderSummary(user),read.jobs("a",query()),read.summary(user,collectors))
    }
    def counts(result: ActivityClaimOrderJobsResult): List[Option[Long]] = result.jobs.map(_.ahead)
    def withoutCounts(result: ActivityClaimOrderJobsResult): String = Wire.encode(ActivityClaimOrderJobsResult.codecJson,result.copy(jobs=result.jobs.map(_.copy(ahead=None)))).noSpaces
    def summaryWithoutCounts(result: ActivityClaimOrderSummaryResult): String = Wire.encode(ActivityClaimOrderSummaryResult.codecJson,result.copy(queue=result.queue.copy(largeAhead=None))).noSpaces
    val modes=List(ClaimOrderMode.SourceId,waiting)
    val alone=modes.map(responses)
    val b=plantB(f)
    val together=modes.map(responses)
    alone.zip(together).zip(modes).foreach { case (((jobsAlone,summaryAlone,listAlone,activityAlone),(jobsTogether,summaryTogether,listTogether,activityTogether)),mode) =>
      assertEquals(withoutCounts(jobsTogether),withoutCounts(jobsAlone),mode.toString)
      assertEquals(summaryWithoutCounts(summaryTogether),summaryWithoutCounts(summaryAlone),mode.toString)
      // The replies of the existing operations do not change at all.
      assertEquals(Wire.encode(ActivityJobsResult.codecJson,listTogether).noSpaces,Wire.encode(ActivityJobsResult.codecJson,listAlone).noSpaces,mode.toString)
      assertEquals(Wire.encode(ActivityResult.codecJson,activityTogether).noSpaces,Wire.encode(ActivityResult.codecJson,activityAlone).noSpaces,mode.toString)
      val text=Wire.encode(ActivityClaimOrderJobsResult.codecJson,jobsTogether).noSpaces+Wire.encode(ActivityClaimOrderSummaryResult.codecJson,summaryTogether).noSpaces
      b.values.foreach { row => List(row.job.toString,row.session.toString,row.title).foreach(value => assert(!text.contains(value),s"$mode names $value")) }
    }
    val (waitingAlone,waitingTogether)=(alone(1),together(1))
    assertNotEquals(counts(waitingTogether._1),counts(waitingAlone._1),"the counts include the other owner's older jobs")
    assertNotEquals(waitingTogether._2.queue.largeAhead,waitingAlone._2.queue.largeAhead)
  }}

  on(StorePart.Content,StorePart.Jobs)("per-class counts read the owner's own jobs only") { withFixture { f =>
    plantA(f); plantB(f)
    val queue=summary(f,waiting,"a")
    assertEquals(queue.fresh,ActivityClassQueue(3,2,1,1,Some(f.minutes(-60).toString)))
    assertEquals(queue.bulk,ActivityClassQueue(2,2,0,0,Some(f.minutes(-20).toString)))
    assertEquals(queue.unclassified,ActivityClassQueue(1,1,0,0,None))
    assertEquals(summary(f,ClaimOrderMode.SourceId,"a").copy(claimOrder=ActivityClaimOrder.Waiting,largeAhead=None),queue.copy(largeAhead=None))
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts)("an owner whose retained target this deployment does not execute: both claim-order reads answer, its jobs ProfileNotRun (IndexingOff when its indexing is also off) without a rank (the existing reads keep their answer)") { withFixture { f =>
    val queued=source(f,"a","queued"); val expired=source(f,"a","expired")
    set(f,queued,JobState.Queued,waiting=Some(f.minutes(-10)))
    set(f,expired,JobState.Running,lease=Some(f.minutes(-5)),attempts=1,waiting=Some(f.minutes(-20)))
    val rotated=f.store.config.copy(annotation=f.store.config.annotation.copy(revision="synthetic-rotation"))
    val catalog=IndexProfileCatalog.current(rotated)
    assert(!catalog.knownProfiles(f.store.catalog.preferred.profile))
    // Another deployment on the same store: it executes the rotated catalog's profile, not the owners' target.
    f.store.activityOf(catalog) { other =>
      val observed=Clock.fixed(f.now,ZoneOffset.UTC)
      List(ClaimOrderMode.SourceId -> 1,waiting -> 4).foreach { (mode,lanes) =>
        val read=other(ActivityClaimOrderView(mode,lanes),observed)
        val listed=merged(read.claimOrderJobs("a",claimQuery())).map(j => j.job.id -> j).toMap
        List(queued,expired).foreach { row =>
          assertEquals((listed(row.job).waiting,listed(row.job).ahead),(Some(ActivityJobWaiting.ProfileNotRun()),None),s"$mode ${row.title}")
        }
        val queue=read.claimOrderSummary(user("a")).queue
        assertEquals(queue.fresh,ActivityClassQueue(2,0,0,0,Some(f.minutes(-20).toString)),mode.toString)
        assertEquals((queue.awaitingLarge,queue.largeAhead),(0L,None),mode.toString)
        assertEquals(intercept[DomainError](read.jobs("a",query())).code,"unavailable","the existing job list answers as before")
      }
      f.store.chooseIndexing("a",false)
      val off=merged(other(ActivityClaimOrderView(waiting,4),observed).claimOrderJobs("a",claimQuery()))
      assertEquals(off.map(_.waiting).distinct,List(Some(ActivityJobWaiting.IndexingOff())),"indexing off comes first")
    }
  }}

  on(StorePart.Content,StorePart.Jobs)("one observation instant of microseconds: observedAt, the lease flags, reasons, candidates and ranks all at it, also between two microseconds") { withFixture { f =>
    val row=source(f,"a","ended")
    val lease=f.minutes(-1)
    set(f,row,JobState.Running,lease=Some(lease),attempts=1,waiting=Some(f.minutes(-20)))
    def read(at: Instant): (ActivityClaimOrderJobsResult,ActivityClaimOrderSummaryResult) = {
      val activity=f.store.activity(ActivityClaimOrderView(ClaimOrderMode.SourceId,1),Clock.fixed(at,ZoneOffset.UTC))
      (activity.claimOrderJobs("a",claimQuery()),activity.claimOrderSummary(user("a")))
    }
    // At the lease's own microsecond (and 500 ns into it) the lease is no longer valid and a claim, which needs an earlier
    // lease, cannot take it yet: awaiting reclaim, not a candidate.
    List(lease,lease.plusNanos(500)).foreach { at =>
      val (listed,queue)=read(at)
      assertEquals(listed.page.observedAt,lease.toString,at.toString); assertEquals(queue.observedAt,lease.toString,at.toString)
      val job=merged(listed).head
      assertEquals((job.leaseActive,job.waiting,job.ahead),(false,Some(ActivityJobWaiting.LeaseExpiredAwaitingReclaim()),None),at.toString)
      assertEquals((queue.queue.fresh.claimable,queue.queue.fresh.awaitingReclaim),(0L,1L),at.toString)
    }
    // From the next microsecond (also 500 ns into it) a claim takes it: a candidate with its rank.
    val next=lease.plus(1,ChronoUnit.MICROS)
    List(next,next.plusNanos(500)).foreach { at =>
      val (listed,queue)=read(at)
      assertEquals(listed.page.observedAt,next.toString,at.toString); assertEquals(queue.observedAt,next.toString,at.toString)
      val job=merged(listed).head
      assertEquals((job.leaseActive,job.waiting,job.ahead),(false,Some(ActivityJobWaiting.LeaseExpiredAwaitingReclaim()),Some(0L)),at.toString)
      assertEquals((queue.queue.fresh.claimable,queue.queue.fresh.awaitingReclaim),(1L,1L),at.toString)
    }
  }}

  on(StorePart.Content,StorePart.Jobs)("the claim-order read carries the job list unchanged, with cursors of its own: neither list accepts the other's") { withFixture { f =>
    plantA(f); plantB(f)
    List(ActivityJobSort.Title,ActivityJobSort.JobId,ActivityJobSort.LastTimestamp).foreach { sort =>
      val q=query().copy(sort=sort,scope=ActivityJobScope.Current)
      val read=activity(f,waiting)
      val claimed=read.claimOrderJobs("a",claimQuery(q))
      assertEquals(Wire.encode(ActivityJobsResult.codecJson,claimed.page).noSpaces,Wire.encode(ActivityJobsResult.codecJson,read.jobs("a",q)).noSpaces,sort.toString)
      val first=read.jobs("a",q.copy(limit=2)); val claimFirst=read.claimOrderJobs("a",claimQuery(q.copy(limit=2)))
      assertEquals(claimFirst.page.jobs,first.jobs,sort.toString)
      val (listCursor,claimCursor)=(first.nextCursor.get,claimFirst.page.nextCursor.get)
      assertEquals(read.claimOrderJobs("a",claimQuery(q.copy(limit=2,cursor=Some(claimCursor)))).page.jobs,read.jobs("a",q.copy(limit=2,cursor=Some(listCursor))).jobs,sort.toString)
      assertEquals(intercept[DomainError](read.jobs("a",q.copy(limit=2,cursor=Some(claimCursor)))).code,"invalid",sort.toString)
      assertEquals(intercept[DomainError](read.claimOrderJobs("a",claimQuery(q.copy(limit=2,cursor=Some(listCursor))))).code,"invalid",sort.toString)
      val ordered=read.claimOrderJobs("a",claimQuery(q.copy(limit=2),Some(ActivityClaimOrderSort.WaitingSince))).page.nextCursor.get
      assertEquals(intercept[DomainError](read.claimOrderJobs("a",claimQuery(q.copy(limit=2,cursor=Some(ordered))))).code,"invalid",sort.toString)
    }
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts)("the summary's running count is the claim-order read's own: current Running jobs with a valid lease and no waiting reason, in its snapshot") { withFixture { f =>
    val running=source(f,"a","running"); val expired=source(f,"a","expired"); val invalidated=source(f,"a","invalidated"); val unleased=source(f,"a","unleased")
    val older=source(f,"a","older")
    set(f,running,JobState.Running,lease=Some(f.minutes(10)),attempts=1,waiting=Some(f.minutes(-5)))
    set(f,expired,JobState.Running,lease=Some(f.minutes(-5)),attempts=1,waiting=Some(f.minutes(-6)))
    set(f,invalidated,JobState.Running,lease=Some(f.minutes(10)),attempts=1,waiting=Some(f.minutes(-7)),invalidated=true)
    set(f,unleased,JobState.Running,lease=None,attempts=1,waiting=Some(f.minutes(-8)))
    set(f,older,JobState.Running,lease=Some(f.store.now.plusSeconds(3600)),attempts=1,waiting=Some(f.minutes(-9)))
    set(f,revise(f,older),JobState.Queued,waiting=Some(f.minutes(-9)))
    List(ClaimOrderMode.SourceId,waiting).foreach { mode =>
      val listed=jobs(f,mode,"a").values.toList
      val shownRunning=listed.count(j => j.item.classification==ActivityJobClass.Current && j.job.state==JobState.Running && j.waiting.isEmpty).toLong
      assertEquals((summary(f,mode,"a").activeRunning,shownRunning),(1L,1L),mode.toString)
    }
    f.store.chooseIndexing("a",false)
    assertEquals(summary(f,waiting,"a").activeRunning,0L,"a job whose owner's indexing is off is not counted running")
  }}

  on(StorePart.Content,StorePart.Jobs)("a lease that ends between two reads: every claim-order summary counts the job once — running before, awaiting reclaim after — never both") { withFixture { f =>
    val row=source(f,"a","ending")
    val lease=f.minutes(1)
    set(f,row,JobState.Running,lease=Some(lease),attempts=1,waiting=Some(f.minutes(-10)))
    def read(at: Instant): (ActivityQueue,ActivityResult) = {
      val activity=f.store.activity(ActivityClaimOrderView(waiting,4),Clock.fixed(at,ZoneOffset.UTC))
      (activity.claimOrderSummary(user("a")).queue,activity.summary(user("a"),collectors))
    }
    val (before,activityBefore)=read(lease.minusSeconds(1))
    val (after,_)=read(lease.plusSeconds(1))
    assertEquals((before.activeRunning,before.fresh.awaitingReclaim),(1L,0L),"before the lease ends: running")
    assertEquals((after.activeRunning,after.fresh.awaitingReclaim),(0L,1L),"after: awaiting reclaim, not running")
    // The two snapshots a dashboard mixing reads would combine: Activity before (one active lease) and the claim order after.
    assertEquals((activityBefore.current.activeRunning,after.fresh.awaitingReclaim),(1L,1L))
    List(before,after).foreach(q => assertEquals(q.activeRunning+q.fresh.awaitingReclaim,1L,"one summary counts the job exactly once"))
  }}

  on(StorePart.Content,StorePart.Jobs)("a disabled or unknown owner is unauthorized for every Activity read") { withFixture { f =>
    source(f,"a","read")
    val read=activity(f,waiting)
    f.store.disable("c")
    try List("c","nobody").foreach { owner => reads(read,owner).foreach { (label,run) =>
      val refused=intercept[DomainError](run())
      assertEquals((refused.code,refused.detail),("unauthorized","owner disabled"),s"$label of $owner")
    }} finally f.store.enable("c")
  }}
}
final class ActivityClaimOrderDummyTest extends ActivityClaimOrderContract(MemoryAdapter)
/** The PostgreSQL leg, with the case that only PostgreSQL has: the statements a read prepares. */
final class ActivityClaimOrderTest extends ActivityClaimOrderContract(PostgresAdapter) {
  /** A case's emptied database. As before the contract, the owners' indexing preferences that a case set are put back
    * afterwards: the next suite of the group's database finds them as this one did. */
  private def database(run: PostgresStore => Unit): Unit = PostgresAdapter.database(Fixtures.config()) { store =>
    val owners=List("a","b","c")
    def preferences(c: java.sql.Connection) = IndexingPreferenceSql.store(c,IndexingService.Chronicle,store.config.indexingPolicy)
    val before=store.db.transaction(c => owners.map(o => o -> preferences(c).get(o)))
    try run(store)
    finally store.db.transaction { c => before.foreach { (o,p) => val s=preferences(c); s.setChoice(o,p.choice); s.setOverride(o,p.overrideChoice) } }
  }
  override protected def withStore(run: ContractStore => Unit): Unit = database(run)

  // PostgreSQL-only: the statements a read prepares, as a probing JDBC driver sees them (SourceProbe), and which of them reads ch_users.
  test("every Activity read tests the owner's enabled row in one statement, the one that reads its target; a disabled or unknown owner is unauthorized") { database { store =>
    val db=store.db; val now=store.now.truncatedTo(ChronoUnit.SECONDS)
    val base=Fixtures.snapshot(); store.archive.ingest("a",base.copy(metadata=base.metadata.copy(title="read")))
    val probe=new SourceProbe
    java.sql.DriverManager.registerDriver(probe)
    try {
      val probed=Fixtures.database(store.config.copy(jdbcUrl=probe.url(store.config.jdbcUrl)),db.profiles)
      try {
        val read=new PostgresActivity(probed,Clock.fixed(now,ZoneOffset.UTC),ActivityClaimOrderView(waiting,4))
        // The statements of one read whose rows come from ch_users, as the read prepared them.
        def ownerStatements(run: () => Any): List[String] = {
          val before=probe.observations.size
          run()
          probe.observations.drop(before).collect { case SourceEvent.Statement(_,sql) if sql.contains("FROM ch_users") =>
            if(sql.startsWith("SELECT t.profile,t.epoch,p.embedding_space,e.descriptor FROM ch_users u")) "target of the enabled owner" else sql
          }
        }
        db.transaction(c => Sql.exec(c,"UPDATE ch_users SET enabled=false WHERE id='c'"))
        try List("c","nobody").foreach { owner => reads(read,owner).foreach { (label,run) =>
          val refused=intercept[DomainError](run())
          assertEquals((refused.code,refused.detail),("unauthorized","owner disabled"),s"$label of $owner")
        }} finally db.transaction(c => Sql.exec(c,"UPDATE ch_users SET enabled=true WHERE id='c'"))
        reads(read,"a").foreach { (label,run) => assertEquals(ownerStatements(run),List("target of the enabled owner"),label) }
      } finally probed.close()
    } finally java.sql.DriverManager.deregisterDriver(probe)
  }}
}
/** The ClickHouse leg (chronicle.storage.clickhouse.ClickHouseActivity): the cases that need no owner's indexing choice (slice A5). */
final class ActivityClaimOrderClickHouseTest extends ActivityClaimOrderContract(chronicle.storage.clickhouse.ClickHouseAdapter)
