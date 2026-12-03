package chronicle

import chronicle.api.*
import java.nio.file.Files
import java.util.UUID
import scala.collection.mutable

/** The archive's lifecycle on both stores (ArchiveLifecycle; slice F4 of the storage ports): what a port can tell of a
  * start and of the reseed. A repeated start changes nothing; a start ends the unfinished jobs of older revisions and
  * leaves the others; it gives the unfinished jobs their missing claim-order values; it reconciles the users with the
  * declaration and seeds a new user's target; refused in its first phase, before its users step, inside it (a login
  * that another user holds) or after it (tokens that cannot be read), it changes nothing; the reseed renews the claim
  * order and converges. Not here, PostgreSQL-only by nature: the migrations, the guards that refuse a start, the
  * index builds, the down scripts and the boundaries of the phases (ClaimOrderMigrationTest, EpochSchemaTest,
  * ArchiveProjectionTest, ArchiveHeadCandidateTest and the suites of the migrations). Not here until the accounts have
  * a port (slice F5): the sessions a start deletes, the configured tokens it reconciles and the imperative accounts,
  * with the two diagnostics that count them (PersistentBrowserSessionTest, StaticTokenTest, AccountHttpTest).
  * A third store, on ClickHouse, runs the cases whose parts it has (StorePart); what only that store has of a start is
  * chronicle.storage.clickhouse.ClickHouseStartTest. */
abstract class ArchiveLifecycleContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  import ArchiveStateFixtures.*
  private def store(run: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(run)
  private def code(body: => Any): String = intercept[DomainError](body).code
  /** A start of the store with what `declared` declares: the lines it reported. */
  private def started(s: ContractStore,declared: Config): List[String] = {
    val lines=mutable.ListBuffer.empty[String]
    s.lifecycle.start(s.declaration(declared),line => { lines+=line; () })
    lines.toList
  }
  private def filled(rows: Int): List[String] = List(s"claim order start fill rows=$rows")
  private def queued(s: ContractStore,owner: String,content: UploadFixtures.Content=question): IngestReceipt = s.archive.ingest(owner,revision(source(),0,content))
  /** The job without its claim-order values, as an older release queued it. */
  private def unordered(s: ContractStore,job: UUID): Unit = s.plant(job)(_.copy(waitingSince=None,bulk=None))
  /** The owner's rebuild, confirmed: the job its cohort queued for the session's head. */
  private def rebuilt(s: ContractStore,owner: String,session: UUID): UUID = {
    s.rebuild(owner)
    s.queue.rows.collect { case row if row.job.source==session && row.job.revision==row.head && row.job.state==JobState.Queued => row.job.id } match {
      case List(job) => job
      case other => throw new AssertionError(s"the rebuild was to queue one job for the head: $other")
    }
  }
  private def order(s: ContractStore,job: UUID): (Option[java.time.Instant],Option[Boolean]) = { val row=s.queueRow(job); (row.waitingSince,row.bulk) }
  /** A partial answer kept for the first window of the claim's revision, as a worker keeps the parts of an answer
    * that stopped before the window's end. */
  private def keep(s: ContractStore,claim: Claim): Unit = {
    val key=IndexCheckpoints.annotation(claim,0,io.circe.Json.obj())
    val attempt=s.archive.reserveAnnotation(claim,key,false) match {
      case AnnotationReservation.Reserved(attempt) => attempt
      case other => throw new AssertionError(s"the window's first call was to be authorized: $other")
    }
    val kept=ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0,0),ProblemPassages.Point(1,0),false,"kept synthetic goal",List("synthetic"))))
    s.archive.continueAnnotation(claim,key,attempt,AnnotationPartial(kept,2,1,1,Vector(1),UUID.randomUUID())); ()
  }
  /** The queue as the store keeps it, job by job, and the owners. */
  private def queue(s: ContractStore) = { val snapshot=s.queue; (snapshot.rows.map(row => row.job.id -> s.queueRow(row.job.id)).toMap,snapshot.owners) }
  /** A case that needs these parts of its store beside its start, its users and its epochs: a case of the stores that
    * have them (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts)("a start repeated with the same declaration changes nothing that a port answers, and fills no job") { store { s =>
    val archive=s.archive
    val identity=source(); val first=archive.ingest("a",revision(identity,0,question))
    val view=published(s,claim(s,"a"))
    archive.ingest("a",revision(identity,1,answered))
    val failed=queued(s,"b"); archive.fail(claim(s,"b"),IndexingBudget.exceededCode)
    val running=queued(s,"c"); val attempt=claim(s,"c")
    s.share("a","c"); s.chooseIndexing("b",false)
    def all()=(List("a","c","b").map(reader => reads(s,reader,first.sessionId,List(view,ContentView(1,None),ContentView(2,None)))),reads(s,"b",failed.sessionId,Nil),queue(s),s.retirements,s.epochs.indexing())
    val before=all(); val security=s.epochs.security()
    assertEquals(started(s,s.config),filled(0))
    assertEquals(all(),before)
    assert(s.epochs.security()>=security)
    // The attempt that ran across the start is still current.
    assert(archive.renew(attempt,300)); assertEquals(s.job(running.jobId).state,JobState.Running)
    assertEquals(started(s,s.config),filled(0))
    assertEquals(all().copy(_3=before._3),before,"but for the lease the renewal moved")
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("a start ends the unfinished jobs of older revisions superseded, whatever their lease, and leaves Complete, Failed and head jobs as they are") { store { s =>
    val archive=s.archive
    // a: revision 1 published (Complete); revision 2 unfinished under revision 3, as a previous process left it.
    val identity=source(); val complete=archive.ingest("a",revision(identity,0,question))
    published(s,claim(s,"a"))
    val left=archive.ingest("a",revision(identity,1,answered))
    val head=archive.ingest("a",revision(identity,2,answered++UploadFixtures.pi("u2","a1","user","more",3)))
    s.plant(left.jobId)(_.copy(state=JobState.Queued,error=None))
    // b: revision 1 Running under a valid lease, which a newer head left to its claim.
    val leasedSource=source(); val leased=archive.ingest("b",revision(leasedSource,0,question))
    val attempt=claim(s,"b")
    val waiting=archive.ingest("b",revision(leasedSource,1,answered))
    assertEquals(s.job(leased.jobId).state,JobState.Running)
    // c: an older revision's job that failed of its own keeps its verdict.
    val failedSource=source(); val failed=archive.ingest("c",revision(failedSource,0,question))
    archive.fail(claim(s,"c"),IndexingBudget.exceededCode)
    val current=archive.ingest("c",revision(failedSource,1,answered))
    val untouched=List(complete.jobId,head.jobId,waiting.jobId,failed.jobId,current.jobId).map(job => job -> s.queueRow(job))
    val fences=(s.queueRow(left.jobId).fence,s.queueRow(leased.jobId).fence)
    started(s,s.config)
    List(left.jobId,leased.jobId).foreach { job => val record=s.job(job); assertEquals((record.state,record.error,record.until),(JobState.Failed,Some(Jobs.supersededRevision),None)) }
    assert(s.queueRow(left.jobId).fence>fences._1 && s.queueRow(leased.jobId).fence>fences._2,"a superseded job has a new fence")
    assert(!archive.renew(attempt,300),"the claim the start ended is no longer current")
    assertEquals(untouched.map((job,_) => job -> s.queueRow(job)),untouched)
    assertEquals(s.job(failed.jobId).error,Some(IndexingBudget.exceededCode))
    // The heads the older jobs held up are claimed now.
    assertEquals(claim(s,"a").jobId,head.jobId); assertEquals(claim(s,"b").jobId,waiting.jobId)
  }}
  on(StorePart.Content,StorePart.Jobs)("a start that ends an unfinished job of an older revision superseded leaves it without the stage of its last failure; a job that failed of its own keeps its verdict and its stage") { store { s =>
    val archive=s.archive
    // a: the job of revision 1 failed once with a stage and was claimed again; a newer head left it Running under its
    // valid lease, as a previous process left it.
    val identity=source(); val older=archive.ingest("a",revision(identity,0,question))
    archive.fail(claim(s,"a"),"model-timeout",IndexingStage.Embedding)
    assertEquals(claim(s,"a").jobId,older.jobId)
    val head=archive.ingest("a",revision(identity,1,answered))
    val left=s.job(older.jobId)
    assertEquals((left.state,left.error,left.stage),(JobState.Running,Some("model-timeout"),Some(IndexingStage.Embedding)))
    // b: an older revision's job that failed of its own, with a stage.
    val failedSource=source(); val failed=archive.ingest("b",revision(failedSource,0,question))
    archive.fail(claim(s,"b"),IndexingBudget.exceededCode,IndexingStage.Embedding)
    archive.ingest("b",revision(failedSource,1,answered))
    val verdict=s.job(failed.jobId)
    assertEquals((verdict.state,verdict.error,verdict.stage),(JobState.Failed,Some(IndexingBudget.exceededCode),Some(IndexingStage.Embedding)))
    started(s,s.config)
    val ended=s.job(older.jobId)
    assertEquals((ended.state,ended.error,ended.stage),(JobState.Failed,Some(Jobs.supersededRevision),None))
    // What the owner's status read shows of the job is what the store keeps of it.
    val shown=archive.statuses("a",0,100).jobs.find(_.id==older.jobId).get
    assertEquals((shown.state,shown.error,shown.failureStage),(JobState.Failed,Some(Jobs.supersededRevision),None))
    assertEquals(s.job(failed.jobId),verdict,"a job that failed of its own keeps its verdict and its stage")
    assertEquals(claim(s,"a").jobId,head.jobId)
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts)("a start gives every unfinished job the claim-order values it lacks, from one time: bulk for a current rebuild's member and for a retried job, fresh otherwise") { store { s =>
    val plain=queued(s,"a")
    val retried=queued(s,"a"); s.retry(retried.jobId)
    val member=rebuilt(s,"b",queued(s,"b").sessionId)
    val moved=rebuilt(s,"c",queued(s,"c").sessionId); s.targetEpoch("c",s.queue.owners("c").targetEpoch+1)
    val kept=queued(s,"a"); val since=java.time.Instant.parse("2026-01-02T03:04:05Z"); s.plant(kept.jobId)(_.copy(waitingSince=Some(since),bulk=Some(true)))
    val half=queued(s,"a"); s.plant(half.jobId)(_.copy(waitingSince=Some(since),bulk=None))
    val finished=queued(s,"a"); s.plant(finished.jobId)(_.copy(state=JobState.Complete,waitingSince=None,bulk=None))
    val lacking=List(plain.jobId,retried.jobId,member,moved)
    lacking.foreach(unordered(s,_))
    val before=s.now
    assertEquals(started(s,s.config),filled(5))
    assertEquals(lacking.map(order(s,_)._2),List(Some(false),Some(true),Some(true),Some(false)))
    val times=lacking.map(order(s,_)._1)
    assert(times.forall(_.nonEmpty) && times.distinct.size==1,s"one time for all: $times")
    assert(!times.head.get.isBefore(before.minusSeconds(1)),s"the start's time: ${times.head}, not before $before")
    assertEquals(order(s,kept.jobId),(Some(since),Some(true)))
    assertEquals(order(s,half.jobId),(Some(since),Some(false)))
    assertEquals(order(s,finished.jobId),(None,None))
    assertEquals(started(s,s.config),filled(0))
    assertEquals(lacking.map(order(s,_)._1),times)
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts)("reseedClaimOrder renews every unfinished job's values from one time, files them as a start does, leaves the finished ones, and converges") { store { s =>
    val plain=queued(s,"a"); s.plant(plain.jobId)(_.copy(bulk=Some(true)))
    val retried=queued(s,"a"); s.retry(retried.jobId); s.plant(retried.jobId)(_.copy(bulk=Some(false)))
    val member=rebuilt(s,"b",queued(s,"b").sessionId)
    val lacking=queued(s,"a"); unordered(s,lacking.jobId)
    val finished=queued(s,"a"); s.plant(finished.jobId)(_.copy(state=JobState.Failed,error=Some("synthetic-failure")))
    val jobs=List(plain.jobId,retried.jobId,member,lacking.jobId)
    def kept()=(jobs:+finished.jobId).map { job => val row=s.queueRow(job); (row.state,row.attempts,row.fence,row.until,row.error) }
    val before=kept(); val untouched=s.queueRow(finished.jobId); val start=s.now
    val first=s.lifecycle.reseedClaimOrder()
    assertEquals(first,ClaimOrderReseed(4,2))
    assertEquals(first.line,"claim order reseed rows=4 bulk=2 fresh=2")
    assertEquals(jobs.map(job => order(s,job)._2),List(Some(false),Some(true),Some(true),Some(false)))
    val times=jobs.map(job => order(s,job)._1)
    assert(times.forall(_.nonEmpty) && times.distinct.size==1 && !times.head.get.isBefore(start.minusSeconds(1)),s"one time, the reseed's: $times")
    assertEquals(s.queueRow(finished.jobId),untouched)
    assertEquals(kept(),before,"no state, attempt, fence, lease or failure changed")
    val second=s.lifecycle.reseedClaimOrder()
    assertEquals(second,first)
    assertEquals(jobs.map(job => order(s,job)._2),List(Some(false),Some(true),Some(true),Some(false)))
    assert(!order(s,plain.jobId)._1.get.isBefore(times.head.get))
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("a start seeds the target of a newly declared user, and disables a user the declaration removed or declares disabled, which keeps what it owns") { store { s =>
    val archive=s.archive; val base=s.config
    val owned=queued(s,"c"); val view=published(s,claim(s,"c"))
    assertEquals(code(archive.ingest("e",revision(source(),0,question))),"unauthorized")
    assert(!s.queue.owners.contains("e"))
    val changed=base.copy(users=base.users.filterNot(_.id=="c").map(user => if(user.id=="b") user.copy(enabled=false) else user):+base.users.head.copy(id="e",login="e"))
    started(s,changed)
    val owners=s.queue.owners
    assertEquals(owners("e"),QueueSnapshot.Owner("e",true,s.catalog.preferred.profile,0L,base.indexingPolicy.defaultEnabled,0L))
    assertEquals(List("a","b","c").map(owners(_).enabled),List(true,false,false))
    val added=archive.ingest("e",revision(source(),0,question))
    assertEquals(claim(s,"e").jobId,added.jobId)
    List("b","c").foreach(user => assertEquals(code(archive.ingest(user,revision(source(),0,question))),"unauthorized",user))
    assertEquals(code(archive.session("c",owned.sessionId)),"not-found")
    assertEquals(owners("c").profile,s.catalog.preferred.profile)
    // Declared again, the users are enabled with what they owned; the user no longer declared is disabled in its turn.
    started(s,base)
    assertEquals(List("a","b","c","e").map(s.queue.owners(_).enabled),List(true,true,true,false))
    assertEquals(archive.session("c",owned.sessionId).view,view)
    assertEquals(archive.messages("c",owned.sessionId,0,100,None).messages.map(_.text),List("question"))
    assertEquals(code(archive.ingest("e",revision(source(),0,question))),"unauthorized")
  }}
  on()("a start advances the security epoch with each user it changes: one it enables, one it disables, one whose credential or login it replaces; no start moves the indexing epoch") { store { s =>
    val base=s.config
    // Declared disabled, a user is written as it stands: only the user a start changes is a changed row.
    def declared(change: UserConfig => UserConfig): Config = base.copy(users=base.users.map(user => change(user.copy(enabled=false))))
    val other=Files.createTempFile("chronicle-test-","-password"); Files.writeString(other,Password.hash("another synthetic".toCharArray))
    started(s,declared(identity))
    val indexing=s.epochs.indexing()
    def advances(what: String,declaration: Config): Unit = {
      val security=s.epochs.security()
      started(s,declaration)
      assert(s.epochs.security()>security,s"a start that $what advances the security epoch")
      assertEquals(s.epochs.indexing(),indexing,what)
    }
    advances("enables a user",declared(user => if(user.id=="b") user.copy(enabled=true) else user))
    assertEquals(List("a","b","c").map(s.queue.owners(_).enabled),List(false,true,false))
    advances("disables a user",declared(identity))
    advances("replaces a user's credential",declared(user => if(user.id=="b") user.copy(passwordHashFile=other.toString) else user))
    val renamed: UserConfig => UserConfig = user => if(user.id=="b") user.copy(passwordHashFile=other.toString,login="b-renamed") else user
    advances("replaces a user's login",declared(renamed))
    // c alone enabled, then no longer declared: the one row that start changes is the removed user's.
    advances("enables another user",declared(user => renamed(if(user.id=="c") user.copy(enabled=true) else user)))
    advances("no longer declares a user that was enabled",{ val all=declared(renamed); all.copy(users=all.users.filterNot(_.id=="c")) })
    assertEquals(List("a","b","c").map(s.queue.owners(_).enabled),List(false,false,false))
    started(s,base)
    assertEquals(s.epochs.indexing(),indexing)
    assertEquals(List("a","b","c").map(s.queue.owners(_).enabled),List(true,true,true))
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Find,StorePart.Context)("a start that its declaration refuses in the first phase changes nothing and reports nothing; the next start does it all") { store { s =>
    val archive=s.archive; val base=s.config
    val identity=source(); val older=archive.ingest("a",revision(identity,0,question))
    val head=archive.ingest("a",revision(identity,1,answered))
    s.plant(older.jobId)(_.copy(state=JobState.Queued,error=None))
    unordered(s,head.jobId)
    val unreadable=Files.createTempFile("chronicle-test-","-password"); Files.writeString(unreadable,"not a password hash")
    val refused=base.copy(users=base.users.filterNot(_.id=="c"):+base.users.head.copy(id="c",login="c",passwordHashFile=unreadable.toString,enabled=false))
    val before=(queue(s),reads(s,"a",older.sessionId,List(ContentView(1,None),ContentView(2,None))),s.epochs.security(),s.epochs.indexing())
    val lines=mutable.ListBuffer.empty[String]
    assertEquals(code(s.lifecycle.start(s.declaration(refused),line => { lines+=line; () })),"config")
    assertEquals(lines.toList,Nil)
    assertEquals((queue(s),reads(s,"a",older.sessionId,List(ContentView(1,None),ContentView(2,None))),s.epochs.security(),s.epochs.indexing()),before)
    assertEquals(s.job(older.jobId).state,JobState.Queued); assertEquals(order(s,head.jobId),(None,None))
    assertEquals(archive.ingest("c",revision(source(),0,question)).revision,1)
    assertEquals(started(s,base),filled(1))
    assertEquals(s.job(older.jobId).error,Some(Jobs.supersededRevision))
    assert(order(s,head.jobId)._1.nonEmpty)
  }}
  on(StorePart.Content,StorePart.Jobs)("a start refused after its users step changes nothing: its declaration's tokens cannot be read, after the phase ended older jobs, filled a job's claim-order values, removed a kept partial answer and wrote its users; the next start does it all") { store { s =>
    val archive=s.archive; val base=s.config
    // a: an older revision's job left unfinished, and a head job without its claim-order values.
    val identity=source(); val older=archive.ingest("a",revision(identity,0,question))
    val head=archive.ingest("a",revision(identity,1,answered))
    s.plant(older.jobId)(_.copy(state=JobState.Queued,error=None))
    unordered(s,head.jobId)
    // b: an older revision's attempt under a valid lease, with a partial answer kept for its first window.
    val leasedSource=source(); val leased=archive.ingest("b",revision(leasedSource,0,question))
    val attempt=claim(s,"b"); keep(s,attempt)
    archive.ingest("b",revision(leasedSource,1,answered))
    assertEquals((s.partials(leased.jobId).size,s.chainMarkers(leased.jobId).flatten.size),(1,1))
    // The declaration disables b and no longer has c, and names a token whose secret cannot be read.
    val changed=base.copy(users=base.users.filterNot(_.id=="c").map(user => if(user.id=="b") user.copy(enabled=false) else user))
    val unreadable=changed.copy(staticTokens=List(StaticTokenConfig(UUID.randomUUID(),"a","synthetic",List(Scope.Read),Files.createTempDirectory("chronicle-test-").resolve("absent").toString)))
    def state()=(List("a","b","c").map(s.queue.owners(_).enabled),s.epochs.security(),s.epochs.indexing(),queue(s),s.partials(leased.jobId),s.chainMarkers(leased.jobId))
    val before=state()
    assertEquals(before._1,List(true,true,true))
    val lines=mutable.ListBuffer.empty[String]
    assertEquals(code(s.lifecycle.start(s.declaration(unreadable),line => { lines+=line; () })),"config")
    assertEquals(lines.toList,Nil)
    assertEquals(state(),before)
    assert(archive.renew(attempt,300),"the attempt that the phase had ended is current")
    // The same declaration without the token does it all.
    assertEquals(started(s,changed),filled(1))
    assertEquals(List("a","b","c").map(s.queue.owners(_).enabled),List(true,false,false))
    assert(s.epochs.security()>before._2); assertEquals(s.epochs.indexing(),before._3)
    List(older.jobId,leased.jobId).foreach(job => assertEquals(s.job(job).error,Some(Jobs.supersededRevision)))
    assert(order(s,head.jobId)._1.nonEmpty)
    assertEquals((s.partials(leased.jobId),s.chainMarkers(leased.jobId)),(Nil,Nil))
    assert(!archive.renew(attempt,300))
  }}
  on(StorePart.Content,StorePart.Jobs)("a start that gives a user the login another user holds is refused: config before a user is written when the other is declared with it, by the store itself after it wrote users when the other is no longer declared; it changes nothing, and a start that gives the user a free login is taken") { store { s =>
    val archive=s.archive; val base=s.config
    val identity=source(); val older=archive.ingest("a",revision(identity,0,question))
    val head=archive.ingest("a",revision(identity,1,answered))
    s.plant(older.jobId)(_.copy(state=JobState.Queued,error=None))
    unordered(s,head.jobId)
    def state()=(List("a","b","c").map(s.queue.owners(_).enabled),s.epochs.security(),s.epochs.indexing(),queue(s))
    val before=state()
    // b is declared disabled; then c, written after it, is declared with the login that a holds.
    val twice=base.copy(users=base.users.map(user => if(user.id=="b") user.copy(enabled=false) else if(user.id=="c") user.copy(login="a") else user))
    // c is no longer declared and keeps its login; b is declared with it.
    val retained=base.copy(users=base.users.filterNot(_.id=="c").map(user => if(user.id=="b") user.copy(login="c") else user))
    // Two declared users with one login: the declaration's rule (DeclaredDirectoryRule), before anything is written.
    assertEquals(code(s.lifecycle.start(s.declaration(twice),line => fail(s"a refused start reported $line"))),"config","declared with it")
    assertEquals(state(),before,"declared with it")
    // The login of a user that is no longer declared: the store's own refusal.
    val refused=intercept[StorageFailure](s.lifecycle.start(s.declaration(retained),line => fail(s"a refused start reported $line")))
    assertEquals(refused.failureClass,StorageFailureClass.Fault,"no longer declared")
    assertEquals(state(),before,"no longer declared")
    assertEquals(started(s,base.copy(users=base.users.filterNot(_.id=="c").map(user => if(user.id=="b") user.copy(login="b-renamed") else user))),filled(1))
    assertEquals(List("a","b","c").map(s.queue.owners(_).enabled),List(true,true,false))
    assert(s.epochs.security()>before._2)
    assertEquals(s.job(older.jobId).error,Some(Jobs.supersededRevision))
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts)("a declaration outside the directory's rule is refused config and changes nothing: an empty id, an id over 128 characters, an empty login, a login over 128 characters or with a control character, two users with one id; at the bounds it is taken") { store { s =>
    val archive=s.archive; val base=s.config
    val identity=source(); val older=archive.ingest("a",revision(identity,0,question))
    val head=archive.ingest("a",revision(identity,1,answered))
    s.plant(older.jobId)(_.copy(state=JobState.Queued,error=None))
    unordered(s,head.jobId)
    def state()=(s.queue.owners.keySet,List("a","b","c").map(s.queue.owners(_).enabled),s.epochs.security(),s.epochs.indexing(),queue(s))
    val before=state()
    def added(id: String,login: String): Config = base.copy(users=base.users:+base.users.head.copy(id=id,login=login))
    val long="x"*128
    // An id with U+0000 is refused by the same rule (CoreTest holds it): PostgreSQL takes no such text, so this
    // fixture could not take the id back.
    List(
      "an empty id" -> added("","synthetic-empty-owner"),
      "an id over the bound" -> added(long+"x","e"),
      "an empty login" -> added("e",""),
      "a login over the bound" -> added("e",long+"x"),
      "a login with a control character" -> added("e","e\u0007"),
      "two users with one id" -> base.copy(users=base.users:+base.users.head.copy(login="another"))
    ).foreach { (what,declared) =>
      val refusal=intercept[DomainError](s.lifecycle.start(s.declaration(declared),line => fail(s"a refused start reported $line")))
      assertEquals(refusal.code,"config",what)
      // The refusal names the rule and no value of the declaration.
      assert(!List("synthetic-empty-owner","another",long).exists(refusal.detail.contains),what)
      assertEquals(state(),before,what)
    }
    // At the bounds: an id and a login of 128 characters, an id with a control character that is not U+0000.
    assertEquals(started(s,added(long,long.replace('x','y'))),filled(1))
    assert(s.queue.owners(long).enabled)
    started(s,added("e\u0007","e"))
    assert(s.queue.owners("e\u0007").enabled)
  }}
}
final class ArchiveLifecycleDummyTest extends ArchiveLifecycleContract(MemoryAdapter)
final class ArchiveLifecyclePostgresTest extends ArchiveLifecycleContract(PostgresAdapter)
final class ArchiveLifecycleClickHouseTest extends ArchiveLifecycleContract(chronicle.storage.clickhouse.ClickHouseAdapter)
