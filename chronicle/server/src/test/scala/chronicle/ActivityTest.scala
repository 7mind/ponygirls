package chronicle
import chronicle.api.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.time.{Clock,Instant}
import java.util.{Base64,UUID}

private object ActivityTestData {
  val now=Instant.parse("2026-10-26T10:00:00Z")
  val user=UserInfo("a","owner",List(Scope.Read))
  val target=Fixtures.config().profile
  val old="old-profile"
  val empty=JobCounts(0,0,0,0,0,0,0,0)
  def collectorQuery(cursor: Option[String],limit: Int): ActivityQuery = ActivityQuery("",ActivityCollectorSort.CollectorId,SortDirection.Asc,cursor,limit)
  def jobsQuery(collectorId: Option[String],scope: ActivityJobScope,cursor: Option[String],limit: Int): ActivityJobsQuery = ActivityJobsQuery(collectorId,scope,"",ActivityJobSort.JobId,SortDirection.Asc,cursor,limit)
  def metadata(head: Head,revision: Int): Metadata = head.metadata.copy(title=head.metadata.title.replace("$revision",revision.toString),startedAt=activity(head,revision).map(_.toString),endedAt=None)
  def activity(head: Head,revision: Int): Option[Instant] = head.activity.map(_.minusSeconds((head.revision-revision).toLong*86400))
  def source(head: Head,revision: Int): SourceIdentity = SourceIdentity(if(revision==head.revision) head.namespace else "wrong-old-namespace",head.roots.getOrElse(revision,"native"),SourceFormat.Pi,head.id.toString,head.subagents.getOrElse(revision,None))
  final case class Head(id: UUID,owner: String,revision: Int,namespace: String,tombstone: Boolean,activity: Option[Instant],metadata: Metadata,subagents: Map[Int,Option[String]]=Map.empty,roots: Map[Int,String])
  final case class Job(info: JobInfo,profile: String,lease: Option[Instant])
  final case class Report(owner: String,value: CollectorProgressUpdate,received: Instant)
  final case class Seed(heads: List[Head],jobs: List[Job],reports: List[Report],disabled: Set[String],observedAt: Instant)
  def id(n: Int): UUID = new UUID(0,n.toLong)
  def head(n: Int,owner: String,revision: Int,namespace: String,tombstone: Boolean): Head = Head(id(n),owner,revision,namespace,tombstone,None,Fixtures.snapshot().metadata.copy(title="revision-$revision"),roots=Map.empty)
  def job(n: Int,session: Int,revision: Int,profile: String,state: JobState,lease: Option[Instant]): Job =
    Job(JobInfo(id(n),id(session),revision,state,5,Some("actual-error"),2,Some(4),None),profile,lease)
  def report(owner: String,name: String,age: Long): Report = Report(owner,CollectorProgressUpdate(name,9007199254740993L,id(1000),CollectorPhase.Uploading,now.minusSeconds(600).toString,CollectorCounters(10,10,0,0,0,0,999,0,0,0,0,0,9007199254740993L),1000,500,Some(500),None),now.minusSeconds(age))
  def seed: Seed = Seed(
    List(head(1,"a",2,"base/episode/child",false),head(2,"a",1,"base/other",false),head(3,"a",1,"orphan/child",false),
      head(4,"a",1,"underXscore/child",false),head(5,"a",1,"under_score/child",false),head(6,"a",1,"percentX/child",false),
      head(7,"a",1,"percent%/child",false),head(8,"b",1,"base/episode/child",false),head(9,"a",1,"purged",true),head(10,"a",1,"baseball/child",false)),
    List(job(1,1,2,target,JobState.Failed,Some(now.plusSeconds(60))),job(2,1,1,target,JobState.Running,Some(now.plusSeconds(60))),
      job(3,1,2,old,JobState.Failed,None),job(4,1,1,old,JobState.Running,Some(now.minusSeconds(1))),
      job(5,2,1,target,JobState.Queued,Some(now.plusSeconds(60))),job(6,3,1,target,JobState.Running,Some(now.plusSeconds(60))),
      job(7,4,1,target,JobState.Running,Some(now)),job(8,5,1,target,JobState.Running,None),job(9,6,1,target,JobState.Complete,None),
      job(10,7,1,old,JobState.Queued,None),job(11,8,1,target,JobState.Failed,None),job(12,9,1,target,JobState.Running,Some(now.plusSeconds(60)))),
    List(report("a","base",120),report("a","base/episode",121),report("a","under_score",0),report("a","percent%",0),report("a","report-only",0),report("b","base",1)),Set.empty,now)
}

abstract class ActivityContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  import ActivityTestData.*
  def withIndex(seed: Seed)(f: ActivityIndex => Unit): Unit = adapter.activity(seed)(f)
  def allJobs(index: ActivityIndex,query: ActivityJobsQuery): List[ActivityJob] = {
    val out=List.newBuilder[ActivityJob]
    var cursor: Option[String]=None
    var pages=0
    var more=true
    while(more) {
      val page=index.jobs("a",query.copy(cursor=cursor))
      out++=page.jobs; cursor=page.nextCursor; more=cursor.nonEmpty; pages+=1
      assert(pages<=300,"job keyset must make progress")
    }
    out.result()
  }
  def allCollectors(index: ActivityIndex,limit: Int): List[ActivityCollector] = allCollectorQuery(index,collectorQuery(None,limit))
  def allCollectorQuery(index: ActivityIndex,query: ActivityQuery): List[ActivityCollector] = {
    val out=List.newBuilder[ActivityCollector]
    var cursor: Option[String]=None
    var pages=0
    var more=true
    while(more) {
      val page=index.summary(user,query.copy(cursor=cursor))
      out++=page.collectors; cursor=page.nextCursor; more=cursor.nonEmpty; pages+=1
      assert(pages<=300,"collector keyset must make progress")
    }
    out.result()
  }
  test("Behavioral-Blackbox Atomic/GoodCommunication specified: owner totals separate current work, history and missing target jobs") { withIndex(seed) { index =>
    val result=index.summary(user,collectorQuery(None,2))
    assertEquals(result.observedAt,now.toString); assertEquals(result.user,user)
    assertEquals(result.archiveHeads,8L); assertEquals(result.headsWithoutTargetJob,2L)
    assertEquals(result.current,JobCounts(6,1,3,1,1,1,1,1))
    assertEquals(result.historical,JobCounts(4,1,2,1,0,1,1,0))
    assertEquals(result.totalCollectors,9L); assertEquals(result.collectors.size,2)
    assert(result.nextCursor.nonEmpty)
    val other=index.summary(user.copy(id="b"),collectorQuery(None,100))
    assertEquals(other.archiveHeads,1L); assertEquals(other.current,JobCounts(1,0,0,1,0,0,0,0)); assertEquals(other.historical,empty)
    val without=index.summary(user.copy(id="c"),collectorQuery(None,100))
    assertEquals(without.archiveHeads,0L); assertEquals(without.current,empty); assertEquals(without.historical,empty)
    assertEquals(without.collectors,Nil); assertEquals(without.totalCollectors,0L); assertEquals(without.nextCursor,None)
  }}
  test("Behavioral-Blackbox Atomic/GoodCommunication specified: collector union uses longest literal boundary and actual report freshness") { withIndex(seed) { index =>
    val collectors=allCollectors(index,2)
    val names=List("base","base/episode","baseball/child","orphan/child","percent%","percentX/child","report-only","underXscore/child","under_score")
    assertEquals(collectors.map(_.collectorId),names)
    def at(id: String): ActivityCollector = collectors.find(_.collectorId==id).get
    assertEquals(at("base").archiveHeads,1L); assertEquals(at("base/episode").archiveHeads,1L)
    assertEquals(at("base/episode").historical,JobCounts(3,0,2,1,0,1,1,0))
    assertEquals(at("base").status.map(_.receivedAt),Some(now.minusSeconds(120).toString))
    assertEquals(at("base").status.map(_.stale),Some(false)); assertEquals(at("base/episode").status.map(_.stale),Some(true))
    assertEquals(at("base").status.get.report.counters.uploaded,999)
    assertEquals(at("report-only").archiveHeads,0L); assertEquals(at("report-only").current,empty)
    assertEquals(at("percent%").headsWithoutTargetJob,1L)
    assertEquals(at("percentX/child").status,None); assertEquals(at("underXscore/child").status,None)
    assertEquals(at("orphan/child").status,None); assert(!collectors.exists(_.collectorId=="orphan"))
    assertEquals(collectors.map(_.archiveHeads).sum,8L); assertEquals(collectors.map(_.headsWithoutTargetJob).sum,2L)
    assertEquals(collectors.map(_.current.total).sum,6L); assertEquals(collectors.map(_.historical.total).sum,4L)
  }}
  test("Behavioral-Blackbox Atomic/GoodCommunication specified: job pages retain actual state, both historical axes, leases and safe retry flags") { withIndex(seed) { index =>
    val query=jobsQuery(None,ActivityJobScope.All,None,3)
    val first=index.jobs("a",query)
    assertEquals(first.observedAt,now.toString); assertEquals(first.total,10L)
    val rows=allJobs(index,query)
    assertEquals(rows.map(_.job.id),(1 to 10).map(id).toList)
    assertEquals(rows.map(_.job),seed.jobs.take(10).map(_.info))
    assertEquals(rows.map(_.profile),seed.jobs.take(10).map(_.profile))
    assertEquals(rows.map(_.leaseExpiresAt),seed.jobs.take(10).map(_.lease.map(_.toString)))
    assertEquals(rows.map(_.classification),List(ActivityJobClass.Current,ActivityJobClass.SupersededRevision,ActivityJobClass.ObsoleteProfile,ActivityJobClass.SupersededRevisionAndProfile)++List.fill(5)(ActivityJobClass.Current)++List(ActivityJobClass.ObsoleteProfile))
    assertEquals(rows.filter(_.retryable).map(_.job.id),List(id(1)))
    assertEquals(rows.filter(_.leaseActive).map(_.job.id),List(id(2),id(6)))
    assertEquals(index.jobs("a",query.copy(scope=ActivityJobScope.Current)).total,6L)
    assertEquals(allJobs(index,query.copy(scope=ActivityJobScope.Current)).map(_.classification).distinct,List(ActivityJobClass.Current))
    assertEquals(index.jobs("a",query.copy(scope=ActivityJobScope.Historical)).total,4L)
    assert(!allJobs(index,query.copy(scope=ActivityJobScope.Historical)).exists(_.retryable))
    assertEquals(index.jobs("b",query).jobs.map(_.job.id),List(id(11)))
    assertEquals(index.jobs("c",query).total,0L)
    assertEquals(index.jobs("c",query).nextCursor,None)
  }}
  test("Behavioral-Blackbox Atomic/GoodCommunication specified: agent classification uses each job revision identity, never its title or HEAD") {
    val varied=seed.copy(heads=seed.heads.map { h =>
      if(h.id==id(1)) h.copy(metadata=h.metadata.copy(title="subagent in title only"),subagents=Map(1->Some("child"),2->None))
      else if(h.id==id(2)) h.copy(metadata=h.metadata.copy(title="main session"),subagents=Map(1->Some("child-2")))
      else h
    })
    withIndex(varied) { index =>
      val q=jobsQuery(None,ActivityJobScope.All,None,1)
      def ids(expression: String,scope: ActivityJobScope=ActivityJobScope.All): List[UUID] = allJobs(index,q.copy(expression=expression,scope=scope)).map(_.job.id)
      assertEquals(ids("agent:subagent"),List(id(2),id(4),id(5)))
      assertEquals(ids("NOT agent:main"),ids("agent:subagent"))
      assertEquals(ids("agent:main"),List(id(1),id(3),id(6),id(7),id(8),id(9),id(10)))
      assertEquals(ids("agent:main AND agent:subagent"),Nil)
      assertEquals(ids("agent:main OR agent:subagent"),(1 to 10).map(id).toList)
      assertEquals(ids("agent:subagent",ActivityJobScope.Current),List(id(5)))
      assertEquals(ids("agent:subagent",ActivityJobScope.Historical),List(id(2),id(4)))
    }
  }
  test("Behavioral-Blackbox Atomic/GoodCommunication specified: recorded yolo profile uses job revision claims with exact case and owner scope") {
    val varied=seed.copy(heads=seed.heads.map { h =>
      if(h.id==id(1)) h.copy(roots=Map(1->"yolo:Historical",2->"yolo:Foo"))
      else if(h.id==id(2)) h.copy(roots=Map(1->"yolo:foo"))
      else if(h.id==id(8)) h.copy(roots=Map(1->"yolo:Foo"))
      else h.copy(metadata=h.metadata.copy(title="yolo:Foo",tags=List("yolo-profile:Foo")))
    })
    withIndex(varied) { index =>
      val q=jobsQuery(None,ActivityJobScope.All,None,1)
      def ids(expression: String,scope: ActivityJobScope): List[UUID] = allJobs(index,q.copy(expression=expression,scope=scope)).map(_.job.id)
      assertEquals(ids("yolo-profile:Foo",ActivityJobScope.All),List(id(1),id(3)))
      assertEquals(ids("yolo-profile:foo",ActivityJobScope.All),List(id(5)))
      assertEquals(ids("yolo-profile:FOO",ActivityJobScope.All),Nil)
      assertEquals(ids("yolo-profile:Historical",ActivityJobScope.Current),Nil)
      assertEquals(ids("yolo-profile:Historical",ActivityJobScope.Historical),List(id(2),id(4)))
      assertEquals(ids("yolo-profile:Foo profile:"+target,ActivityJobScope.All),List(id(1)))
      assertEquals(ids("NOT (yolo-profile:Foo OR yolo-profile:foo OR yolo-profile:Historical)",ActivityJobScope.All),(6 to 10).map(id).toList)
    }
  }
  test("Behavioral-Blackbox Atomic/GoodCommunication regression: sub-microsecond observation never rounds a future lease into expiry") {
    withIndex(seed.copy(observedAt=now.minusNanos(400))) { index =>
      val summary=index.summary(user,collectorQuery(None,100))
      val jobs=index.jobs("a",jobsQuery(None,ActivityJobScope.Current,None,100))
      assertEquals(summary.observedAt,now.minusNanos(400).toString)
      assertEquals(summary.current.activeRunning,2L)
      assertEquals(summary.current.expiredRunning,0L)
      assertEquals(jobs.jobs.count(_.leaseActive).toLong,summary.current.activeRunning)
    }
  }
  test("Behavioral-Blackbox Atomic/GoodCommunication specified: job collector filter selects mapped heads exactly, including report-less namespaces") { withIndex(seed) { index =>
    val q=jobsQuery(Some("base/episode"),ActivityJobScope.All,None,2)
    assertEquals(index.jobs("a",q).total,4L)
    assertEquals(allJobs(index,q).map(_.job.id),(1 to 4).map(id).toList)
    assertEquals(index.jobs("a",q.copy(collectorId=Some("base"))).jobs.map(_.job.id),List(id(5)))
    assertEquals(index.jobs("a",q.copy(collectorId=Some("orphan/child"))).jobs.map(_.job.id),List(id(6)))
    List("orphan","missing","report-only","base' OR true --").foreach { name =>
      val result=index.jobs("a",q.copy(collectorId=Some(name)))
      assertEquals(result.total,0L); assertEquals(result.jobs,Nil); assertEquals(result.nextCursor,None)
    }
  }}
  test("Behavioral-Blackbox Atomic/GoodCommunication specified: cursors validate type, owner and query binding; limits and collector IDs are bounded") { withIndex(seed) { index =>
    val summary=index.summary(user,collectorQuery(None,1)).nextCursor.get
    val query=jobsQuery(None,ActivityJobScope.All,None,1)
    val cursor=index.jobs("a",query).nextCursor.get
    def invalid(f: => Any): Unit = assertEquals(intercept[DomainError](f).code,"invalid")
    invalid(index.summary(user.copy(id="b"),collectorQuery(Some(summary),1)))
    invalid(index.jobs("b",query.copy(cursor=Some(cursor))))
    invalid(index.jobs("a",query.copy(scope=ActivityJobScope.Current,cursor=Some(cursor))))
    invalid(index.jobs("a",query.copy(collectorId=Some("base/episode"),cursor=Some(cursor))))
    val selected=query.copy(collectorId=Some("base/episode"))
    val selectedCursor=index.jobs("a",selected).nextCursor.get
    invalid(index.jobs("a",query.copy(cursor=Some(selectedCursor))))
    invalid(index.summary(user,collectorQuery(Some(cursor),1)))
    invalid(index.jobs("a",query.copy(cursor=Some(summary))))
    val fields=Wire.parse(new String(Base64.getUrlDecoder.decode(cursor),UTF_8)).asArray.get
    List(Json.fromString("not-a-uuid"),Json.fromString("1-1-1-1-1"),Json.fromInt(1),Json.Null).foreach { value =>
      val malformedId=Base64.getUrlEncoder.withoutPadding.encodeToString(Json.fromValues(fields.updated(fields.size-1,value)).noSpaces.getBytes(UTF_8))
      invalid(index.jobs("a",query.copy(cursor=Some(malformedId))))
    }
    val malformed=List("","%%%","e30",Base64.getUrlEncoder.encodeToString(Array(0xff.toByte)),"a"*8193)
    malformed.foreach { value =>
      invalid(index.summary(user,collectorQuery(Some(value),1)))
      invalid(index.jobs("a",query.copy(cursor=Some(value))))
    }
    List(0,-1,101,Int.MaxValue).foreach { limit =>
      invalid(index.summary(user,collectorQuery(None,limit)))
      invalid(index.jobs("a",query.copy(limit=limit)))
    }
    List("","a"*257,"nul\u0000","bad"+0xd800.toChar).foreach(value => invalid(index.jobs("a",query.copy(collectorId=Some(value)))))
    assertEquals(index.summary(user,collectorQuery(Some(summary),100)).collectors.size,8)
    assertEquals(index.jobs("a",query.copy(cursor=Some(cursor),limit=100)).jobs.size,9)
  }}
  test("Behavioral-Blackbox Atomic/GoodCommunication specified: collector and UUID keysets continue beyond 100 without truncation") {
    val heads=(1 to 205).map(n => head(n,"a",1,f"namespace-$n%03d/child",false)).toList
    val jobs=(1 to 205).map(n => job(n,n,1,target,JobState.Queued,None)).toList
    withIndex(Seed(heads,jobs,Nil,Set.empty,now)) { index =>
      val first=index.summary(user,collectorQuery(None,100))
      assertEquals(first.archiveHeads,205L); assertEquals(first.totalCollectors,205L); assertEquals(first.current.total,205L)
      assertEquals(allCollectors(index,100).map(_.collectorId),heads.map(_.namespace))
      val query=jobsQuery(None,ActivityJobScope.All,None,100)
      assertEquals(index.jobs("a",query).total,205L)
      assertEquals(allJobs(index,query).map(_.job.id),jobs.map(_.info.id))
      assertEquals(allJobs(index,query.copy(sort=ActivityJobSort.Collector,direction=SortDirection.Desc)).map(_.job.id),jobs.reverse.map(_.info.id))
      val filtered=collectorQuery(None,2).copy(expression="\"namespace-2\"",sort=ActivityCollectorSort.ArchiveHeads,direction=SortDirection.Desc)
      assertEquals(index.summary(user,filtered).totalCollectors,6L)
      assertEquals(index.summary(user,filtered).allCollectors,205L)
      assertEquals(allCollectorQuery(index,filtered).map(_.collectorId),heads.takeRight(6).map(_.namespace))
    }
  }
  test("Behavioral-Blackbox Atomic/GoodCommunication specified: keysets preserve Unicode collector and unsigned UUID ordering without borrowing another owner's report") {
    val namespaces=List("😀/child","\ue000/child","other-owner/episode","exact","a/\"quoted\"")
    val heads=namespaces.zipWithIndex.map { case (namespace,n) => head(n+1,"a",1,namespace,false) }
    val uuidValues=List("ffffffff-ffff-ffff-ffff-ffffffffffff","80000000-0000-0000-0000-000000000000","00000000-0000-0000-0000-000000000000","7fffffff-ffff-ffff-ffff-ffffffffffff","00000000-0000-0000-8000-000000000000").map(UUID.fromString)
    val jobs=heads.zip(uuidValues).zipWithIndex.map { case ((h,uuid),n) =>
      val base=job(n+1,n+1,1,target,JobState.Queued,None)
      base.copy(info=base.info.copy(id=uuid,error=None,completedWindows=0,totalWindows=None))
    }
    withIndex(Seed(heads,jobs,List(report("b","other-owner",0),report("a","exact",0)),Set.empty,now)) { index =>
      val collectors=allCollectors(index,1)
      assertEquals(collectors.map(_.collectorId),List("a/\"quoted\"","exact","other-owner/episode","\ue000/child","😀/child"))
      assertEquals(collectors.find(_.collectorId=="exact").get.status.map(_.report.collectorId),Some("exact"))
      assertEquals(collectors.find(_.collectorId=="other-owner/episode").get.status,None)
      val actual=allJobs(index,jobsQuery(None,ActivityJobScope.All,None,1))
      assertEquals(actual.map(_.job.id.toString),uuidValues.map(_.toString).sorted)
      assert(actual.forall(j => j.job.error.isEmpty && j.job.totalWindows.isEmpty))
    }
  }
  test("Behavioral-Blackbox Atomic/GoodCommunication specified: live enabled ownership is required despite a retained UserInfo") {
    withIndex(seed.copy(disabled=Set("a"))) { index =>
      assertEquals(intercept[DomainError](index.summary(user,collectorQuery(None,1))).code,"unauthorized")
      assertEquals(intercept[DomainError](index.jobs("a",jobsQuery(None,ActivityJobScope.All,None,1))).code,"unauthorized")
      assertEquals(index.summary(user.copy(id="b"),collectorQuery(None,1)).archiveHeads,1L)
    }
  }
  private final case class ExpectedJobSort(sort: ActivityJobSort,groups: List[List[Int]],nulls: List[Int])
  private final case class ExpectedCollectorSort(sort: ActivityCollectorSort,groups: List[List[Int]],nulls: List[Int])
  private def timed: Seed = seed.copy(heads=seed.heads.map { h =>
    if(Set(3L,6L).contains(h.id.getLeastSignificantBits)) h else h.copy(activity=Some(now.minusSeconds(h.id.getLeastSignificantBits*86400)))
  })
  test("Behavioral-Blackbox Atomic/GoodCommunication specified: metadata Boolean predicates use job revision fields, literal scalars and actual state") { withIndex(seed) { index =>
    val query=jobsQuery(None,ActivityJobScope.All,None,1)
    def selected(expression: String): List[Int] = allJobs(index,query.copy(expression=expression)).map(_.job.id.getLeastSignificantBits.toInt)
    assertEquals(selected("collector:base/episode AND classification:superseded-revision AND lease:active AND status:running"),List(2))
    assertEquals(selected(s"profile:$target AND status:failed"),List(1))
    assertEquals(selected("classification:obsolete-profile"),List(3,10))
    assertEquals(selected("classification:superseded-revision-and-profile"),List(4))
    assertEquals(selected("user:a AND tag:SYNTHETIC AND project:PROJECT AND branch:MAIN AND producer:PI AND format:pi"),(1 to 10).toList)
    assertEquals(selected("model:target-profile"),Nil)
    assertEquals(selected("NOT model:missing"),(1 to 10).toList)
    assertEquals(selected("reason:ACTUAL-ERROR"),(1 to 10).toList)
    assertEquals(selected("lease:inactive"),List(1,5))
    assertEquals(selected("lease:unleased"),List(3,8,9,10))
    assertEquals(selected("\"revision-1\""),List(2,4,5,6,7,8,9,10))
    assertEquals(selected("\"project revision\""),Nil)
    assertEquals(selected("\"must not decode snapshots\""),Nil)
    assertEquals(selected("\"%\""),List(10)); assertEquals(selected("\"_\""),List(8))
    assertEquals(selected("user:b"),Nil)
    val historical=allJobs(index,query.copy(expression="classification:superseded-revision")).head
    assertEquals(historical.session.metadata.title,"revision-1")
    assertEquals(historical.session.view,ContentView(1,None)); assertEquals(historical.session.revision,2)
    assertEquals(historical.session.source.collectorNamespace,"wrong-old-namespace")
    assertEquals(historical.collectorId,"base/episode")
    List("mode:lexical","mode:semantic","phase:Uploading","status:unscheduled").foreach { text =>
      assertEquals(intercept[DomainError](index.jobs("a",query.copy(expression=text))).code,"invalid")
    }
    assertEquals(selected("\"mode:semantic\""),Nil)
  }}
  test("Behavioral-Blackbox Atomic/GoodCommunication specified: collector filtering leaves owner-universe totals explicitly unfiltered") { withIndex(seed) { index =>
    val original=index.summary(user,collectorQuery(None,100))
    val unknown=index.summary(user,collectorQuery(None,1).copy(expression="freshness:unknown"))
    assertEquals(unknown.totalCollectors,4L); assertEquals(unknown.allCollectors,9L)
    assertEquals(unknown.current,original.current); assertEquals(unknown.historical,original.historical)
    assertEquals(unknown.archiveHeads,original.archiveHeads); assertEquals(unknown.headsWithoutTargetJob,original.headsWithoutTargetJob)
    assertEquals(allCollectorQuery(index,collectorQuery(None,1).copy(expression="NOT phase:Uploading")).map(_.collectorId),List("baseball/child","orphan/child","percentX/child","underXscore/child"))
    assertEquals(index.summary(user,collectorQuery(None,10).copy(expression="phase:Uploading AND freshness:stale")).collectors.map(_.collectorId),List("base/episode"))
    assertEquals(index.summary(user,collectorQuery(None,10).copy(expression="collector:percent%")).collectors.map(_.collectorId),List("percent%"))
    assertEquals(index.summary(user,collectorQuery(None,10).copy(expression="\"%\"")).totalCollectors,1L)
    List("mode:lexical","mode:semantic","user:a","status:Running").foreach { text => assertEquals(intercept[DomainError](index.summary(user,collectorQuery(None,1).copy(expression=text))).code,"invalid") }
    val none=index.summary(user,collectorQuery(None,10).copy(expression="collector:nonexistent"))
    assertEquals(none.collectors,Nil); assertEquals(none.totalCollectors,0L); assertEquals(none.allCollectors,9L); assertEquals(none.nextCursor,None)
  }}
  test("Behavioral-Blackbox Atomic/GoodCommunication specified: every job header sorts globally with ascending UUID ties and nulls last in both directions") {
    val varied=timed.copy(jobs=timed.jobs.map { j =>
      val n=j.info.id.getLeastSignificantBits.toInt
      j.copy(info=j.info.copy(attempts=n%3,completedWindows=n%2,totalWindows=if(n%3==0) None else Some(n%4+2),error=if(n%3==0) None else Some(if(n%2==0) "zETA" else "Alpha")))
    })
    val groups=List(
      ExpectedJobSort(ActivityJobSort.LastTimestamp,List(List(10),List(8),List(7),List(2,4,5),List(1,3)),List(6,9)),
      ExpectedJobSort(ActivityJobSort.Title,List(List(2,4,5,6,7,8,9,10),List(1,3)),Nil),
      ExpectedJobSort(ActivityJobSort.Collector,List(List(5),List(1,2,3,4),List(6),List(10),List(9),List(7),List(8)),Nil),
      ExpectedJobSort(ActivityJobSort.State,List(List(9),List(1,3),List(5,10),List(2,4,6,7,8)),Nil),
      ExpectedJobSort(ActivityJobSort.Revision,List(List(2,4,5,6,7,8,9,10),List(1,3)),Nil),
      ExpectedJobSort(ActivityJobSort.Profile,List(List(1,2,5,6,7,8,9),List(3,4,10)),Nil),
      ExpectedJobSort(ActivityJobSort.Attempts,List(List(3,6,9),List(1,4,7,10),List(2,5,8)),Nil),
      ExpectedJobSort(ActivityJobSort.CompletedWindows,List(List(2,4,6,8,10),List(1,3,5,7,9)),Nil),
      ExpectedJobSort(ActivityJobSort.TotalWindows,List(List(4,8),List(1,5),List(2,10),List(7)),List(3,6,9)),
      ExpectedJobSort(ActivityJobSort.LeaseExpiresAt,List(List(4),List(7),List(1,2,5,6)),List(3,8,9,10)),
      ExpectedJobSort(ActivityJobSort.LeaseState,List(List(2,6),List(4,7),List(1,5),List(3,8,9,10)),Nil),
      ExpectedJobSort(ActivityJobSort.Reason,List(List(1,5,7),List(2,4,8,10)),List(3,6,9)),
      ExpectedJobSort(ActivityJobSort.Classification,List(List(1,5,6,7,8,9),List(3,10),List(2),List(4)),Nil),
      ExpectedJobSort(ActivityJobSort.JobId,(1 to 10).map(n => List(n)).toList,Nil),
      ExpectedJobSort(ActivityJobSort.SessionId,List(List(1,2,3,4))++(5 to 10).map(n => List(n)).toList,Nil))
    assertEquals(groups.map(_.sort).toSet,ActivityJobSort.all.toSet)
    withIndex(varied) { index => groups.foreach { expectation => List(SortDirection.Asc,SortDirection.Desc).foreach { direction =>
      val expected=(if(direction==SortDirection.Asc) expectation.groups else expectation.groups.reverse).flatten++expectation.nulls
      val query=jobsQuery(None,ActivityJobScope.All,None,1).copy(sort=expectation.sort,direction=direction)
      val rows=allJobs(index,query)
      assertEquals(rows.map(_.job.id.getLeastSignificantBits.toInt),expected,s"${expectation.sort}/$direction")
      assertEquals(index.jobs("a",query.copy(limit=100)).jobs,rows)
      assertEquals(index.jobs("a",query).total,10L)
    }}}
  }
  test("Behavioral-Blackbox Atomic/GoodCommunication specified: every collector header sorts globally with ascending collector ties and nulls last") {
    val varied=seed.copy(reports=seed.reports.map { r =>
      val phase=r.value.collectorId match {
        case "base/episode" => CollectorPhase.Failed
        case "under_score" => CollectorPhase.Scanning
        case "percent%" => CollectorPhase.Idle
        case "report-only" => CollectorPhase.Discovering
        case _ => CollectorPhase.Uploading
      }
      r.copy(value=r.value.copy(phase=phase))
    })
    val ids=List("base","base/episode","baseball/child","orphan/child","percent%","percentX/child","report-only","underXscore/child","under_score")
    val all=(0 to 8).toList
    def counts(sort: ActivityCollectorSort,one: List[Int]): ExpectedCollectorSort = ExpectedCollectorSort(sort,List(all.filterNot(one.contains),one),Nil)
    val groups=List(
      ExpectedCollectorSort(ActivityCollectorSort.CollectorId,all.map(n => List(n)),Nil),
      ExpectedCollectorSort(ActivityCollectorSort.Phase,List(List(6),List(1),List(4),List(8),List(0)),List(2,3,5,7)),
      ExpectedCollectorSort(ActivityCollectorSort.Freshness,List(List(0,4,6,8),List(1),List(2,3,5,7)),Nil),
      ExpectedCollectorSort(ActivityCollectorSort.ReceivedAt,List(List(1),List(0),List(4,6,8)),List(2,3,5,7)),
      ExpectedCollectorSort(ActivityCollectorSort.ArchiveHeads,List(List(6),List(0,1,2,3,4,5,7,8)),Nil),
      counts(ActivityCollectorSort.HeadsWithoutTargetJob,List(2,4)),counts(ActivityCollectorSort.CurrentTotal,List(0,1,3,5,7,8)),
      counts(ActivityCollectorSort.CurrentQueued,List(0)),counts(ActivityCollectorSort.CurrentRunning,List(3,7,8)),counts(ActivityCollectorSort.CurrentFailed,List(1)),
      counts(ActivityCollectorSort.CurrentComplete,List(5)),counts(ActivityCollectorSort.CurrentActiveRunning,List(3)),counts(ActivityCollectorSort.CurrentExpiredRunning,List(7)),counts(ActivityCollectorSort.CurrentUnleasedRunning,List(8)),
      ExpectedCollectorSort(ActivityCollectorSort.HistoricalTotal,List(List(0,2,3,5,6,7,8),List(4),List(1)),Nil),
      counts(ActivityCollectorSort.HistoricalQueued,List(4)),counts(ActivityCollectorSort.HistoricalRunning,List(1)),counts(ActivityCollectorSort.HistoricalFailed,List(1)),
      ExpectedCollectorSort(ActivityCollectorSort.HistoricalComplete,List(all),Nil),counts(ActivityCollectorSort.HistoricalActiveRunning,List(1)),counts(ActivityCollectorSort.HistoricalExpiredRunning,List(1)),ExpectedCollectorSort(ActivityCollectorSort.HistoricalUnleasedRunning,List(all),Nil))
    assertEquals(groups.map(_.sort).toSet,ActivityCollectorSort.all.toSet)
    withIndex(varied) { index => groups.foreach { expectation => List(SortDirection.Asc,SortDirection.Desc).foreach { direction =>
      val expected=((if(direction==SortDirection.Asc) expectation.groups else expectation.groups.reverse).flatten++expectation.nulls).map(ids)
      val query=collectorQuery(None,1).copy(sort=expectation.sort,direction=direction)
      val rows=allCollectorQuery(index,query)
      assertEquals(rows.map(_.collectorId),expected,s"${expectation.sort}/$direction")
      assertEquals(index.summary(user,query.copy(limit=100)).collectors,rows)
      assertEquals(index.summary(user,query).totalCollectors,9L)
    }}}
  }
  test("Behavioral-Blackbox Atomic/GoodCommunication specified: source date predicates accept extreme Instants without PostgreSQL timestamptz casts") { withIndex(timed) { index =>
    val query=jobsQuery(None,ActivityJobScope.All,None,100)
    List(s"after:${Instant.MIN}",s"before:${Instant.MAX}").foreach { expression => assertEquals(index.jobs("a",query.copy(expression=expression)).total,8L) }
    List(s"after:${Instant.MAX}",s"before:${Instant.MIN}").foreach { expression => assertEquals(index.jobs("a",query.copy(expression=expression)).total,0L) }
    List(s"after:${Instant.MIN}",s"before:${Instant.MAX}").foreach { expression => assertEquals(index.summary(user,collectorQuery(None,100).copy(expression=expression)).totalCollectors,5L) }
    List(s"after:${Instant.MAX}",s"before:${Instant.MIN}").foreach { expression => assertEquals(index.summary(user,collectorQuery(None,100).copy(expression=expression)).totalCollectors,0L) }
    assertEquals(index.jobs("a",query.copy(expression="NOT after:2020-01-01")).jobs.map(_.job.id),List(id(6),id(9)))
    assertEquals(index.jobs("a",query.copy(expression="after:2026-10-25 AND before:2026-10-26")).jobs.map(_.job.id),List(id(1),id(3)))
  }}
  test("Behavioral-Blackbox Atomic/GoodCommunication specified: freshness filtering and emitted flags agree across the microsecond boundary") {
    List(now.minusNanos(400),now,now.plusNanos(400)).foreach { observed => withIndex(seed.copy(observedAt=observed)) { index =>
      val result=index.summary(user,collectorQuery(None,100).copy(expression="collector:base AND freshness:stale"))
      assertEquals(result.totalCollectors,if(observed.isAfter(now)) 1L else 0L)
      assert(result.collectors.forall(_.status.exists(_.stale)))
    }}
  }
  test("Behavioral-Blackbox Atomic/GoodCommunication specified: query-bound cursors reject invalid typed positions, UTF-8 and NUL before SQL") { withIndex(seed) { index =>
    val query=jobsQuery(None,ActivityJobScope.All,None,1).copy(sort=ActivityJobSort.Revision)
    val cursor=index.jobs("a",query).nextCursor.get
    val fields=Wire.parse(new String(Base64.getUrlDecoder.decode(cursor),UTF_8)).asArray.get
    def forge(value: Json): String = Base64.getUrlEncoder.withoutPadding.encodeToString(Json.fromValues(fields.updated(fields.size-2,value)).noSpaces.getBytes(UTF_8))
    val values=List(Json.fromInt(1),Json.Null)++List("not-a-number","NaN","Infinity","1e10000","-1","0.1","9999999999999999999","nul\u0000").map(Json.fromString)
    values.foreach { value => assertEquals(intercept[DomainError](index.jobs("a",query.copy(cursor=Some(forge(value))))).code,"invalid") }
    List(query.copy(expression="status:running"),query.copy(sort=ActivityJobSort.Attempts),query.copy(direction=SortDirection.Desc)).foreach { changed => assertEquals(intercept[DomainError](index.jobs("a",changed.copy(cursor=Some(cursor)))).code,"invalid") }
    val collector=collectorQuery(None,1)
    val next=index.summary(user,collector).nextCursor.get
    List(collector.copy(expression="freshness:unknown"),collector.copy(sort=ActivityCollectorSort.Phase),collector.copy(direction=SortDirection.Desc)).foreach { changed => assertEquals(intercept[DomainError](index.summary(user,changed.copy(cursor=Some(next)))).code,"invalid") }
    val textQuery=query.copy(sort=ActivityJobSort.Title)
    val textCursor=index.jobs("a",textQuery).nextCursor.get
    val textFields=Wire.parse(new String(Base64.getUrlDecoder.decode(textCursor),UTF_8)).asArray.get
    val nul=Base64.getUrlEncoder.withoutPadding.encodeToString(Json.fromValues(textFields.updated(textFields.size-2,Json.fromString("nul\u0000"))).noSpaces.getBytes(UTF_8))
    assertEquals(intercept[DomainError](index.jobs("a",textQuery.copy(cursor=Some(nul)))).code,"invalid")
    val surrogate=Json.fromValues(textFields.updated(textFields.size-2,Json.fromString("replacement-token"))).noSpaces.replace("replacement-token","\\ud800")
    val encoded=Base64.getUrlEncoder.withoutPadding.encodeToString(surrogate.getBytes(UTF_8))
    assertEquals(intercept[DomainError](index.jobs("a",textQuery.copy(cursor=Some(encoded)))).code,"invalid")
  }}
  test("Behavioral-Blackbox Atomic/GoodCommunication specified: long metadata keys page without truncation or serialized-field matching") {
    val long="x"*10000
    val heads=(1 to 3).map(n => head(n,"a",1,s"long-$n",false)).toList.map(h => h.copy(metadata=h.metadata.copy(title=long+h.id.getLeastSignificantBits,tags=List("first","second"))))
    val jobs=(1 to 3).map(n => job(n,n,1,target,JobState.Queued,None)).toList
    withIndex(Seed(heads,jobs,Nil,Set.empty,now)) { index =>
      val query=jobsQuery(None,ActivityJobScope.All,None,1).copy(sort=ActivityJobSort.Title)
      val first=index.jobs("a",query)
      val continuation=ClientEnvelope(UUID.randomUUID(),Operation.ActivityJobs(query.copy(cursor=first.nextCursor)))
      assert(Wire.encode(ClientEnvelope.codecJson,continuation).noSpaces.getBytes(UTF_8).length<=Http.socketFrameBytes)
      val rows=allJobs(index,query)
      assertEquals(rows.map(_.job.id),List(id(1),id(2),id(3)))
      assertEquals(rows.map(_.session.metadata.title),heads.map(_.metadata.title))
      assertEquals(index.jobs("a",query.copy(expression="\"first second\"")).total,0L)
      assertEquals(index.jobs("a",query.copy(expression="tag:first AND tag:second")).total,3L)
    }
  }


  test("Behavioral-Blackbox Atomic/GoodCommunication specified: a sigma's form is the fold's in metadata and in a literal, also where the JVM's lower case gives the other") {
    // The JVM reads a sigma's word; the fold reads the code points beside it (TextFold.fold). The two differ on both capitals.
    val values=List("Α1Σ","α1ς","ΟΣ_ΑΒ","οσ_αβ")
    val heads=values.zipWithIndex.map { (value,n) => val h=head(n+1,"a",1,s"sigma-$n",false); h.copy(metadata=h.metadata.copy(title=value,project=Some(value))) }
    val jobs=heads.indices.map(n => job(n+1,n+1,1,target,JobState.Queued,None)).toList
    withIndex(Seed(heads,jobs,Nil,Set.empty,now)) { index =>
      val query=jobsQuery(None,ActivityJobScope.All,None,100)
      def found(expression: String): List[UUID] = index.jobs("a",query.copy(expression=expression)).jobs.map(_.job.id)
      assertEquals(found("σ"),List(id(1),id(4)))
      assertEquals(found("ς"),List(id(2),id(3)))
      assertEquals(found("project:α1σ"),List(id(1)))
      assertEquals(found("project:α1ς"),List(id(2)))
      assertEquals(found("project:"+Json.fromString("ος_αβ").noSpaces),List(id(3)))
      assertEquals(allJobs(index,query.copy(sort=ActivityJobSort.Title,limit=1)).map(_.job.id),List(id(2),id(1),id(3),id(4)))
      assertEquals(allJobs(index,query.copy(sort=ActivityJobSort.Title,direction=SortDirection.Desc,limit=1)).map(_.job.id),List(id(4),id(3),id(1),id(2)))
    }
  }

}

final class ActivityDummyTest extends ActivityContract(MemoryAdapter) {
  test("specified: receipt pages break ties at PostgreSQL receipt precision") {
    import ActivityTestData.*
    val received=List("a" -> 400L,"b" -> 100L,"aa" -> 600L,"c" -> 126500L)
    val reports=received.map((name,nanos) => report("a",name,0).copy(received=now.plusNanos(nanos)))
    withIndex(seed.copy(heads=Nil,jobs=Nil,reports=reports)) { index =>
      val query=collectorQuery(None,1).copy(sort=ActivityCollectorSort.ReceivedAt)
      val rows=allCollectorQuery(index,query)
      assertEquals(rows.map(_.collectorId),List("a","b","aa","c"))
      assertEquals(rows.flatMap(_.status.map(_.receivedAt)),List(now,now,now.plusNanos(1000),now.plusNanos(127000)).map(_.toString))
    }
  }
  test("specified: a reentrant archive clock cannot split claim-order jobs from their collector reports") {
    import ActivityTestData.*
    val clock=new ReenteringArchiveClock(now)
    val store=clock.startedStore()
    val report=ActivityTestData.report("a","base",0)
    val base=Fixtures.snapshot()
    val first=store.archive.ingest("a",base.copy(source=base.source.copy(collectorNamespace="base/child")))
    val next=Fixtures.snapshot()
    var second=Option.empty[IngestReceipt]
    clock.once {
      second=Some(store.archive.ingest("a",next))
      store.collectors.update("a",report.value,report.received)
    }
    val page=store.activity.claimOrderJobs("a",ActivityClaimOrderJobsQuery(jobsQuery(None,ActivityJobScope.All,None,20),None)).page
    assertEquals(page.jobs.map(j => j.job.id -> j.collectorId).toMap,Map(first.jobId -> "base",second.get.jobId -> next.source.collectorNamespace))
  }
  test("specified: claim-order jobs and collector assignment come from the same archive snapshot") {
    import ActivityTestData.*
    val store=new MemoryStore(Fixtures.config())
    val report=ActivityTestData.report("a","base",0)
    val base=Fixtures.snapshot()
    val request=base.copy(source=base.source.copy(collectorNamespace="base/child"))
    val first=store.archive.ingest("a",request)
    assertEquals(store.collectors.status("a"),Nil)
    // The claim-order observer runs after it has taken the queue snapshot. Commit a report and a new job at this point.
    val next=Fixtures.snapshot()
    var second=Option.empty[UUID]
    val observed=new Clock {
      def getZone: java.time.ZoneId = java.time.ZoneOffset.UTC
      override def withZone(zone: java.time.ZoneId): Clock = Clock.fixed(now,zone)
      def instant(): Instant = {
        assert(second.isEmpty)
        store.collectors.update("a",report.value,report.received)
        second=Some(store.archive.ingest("a",next).jobId)
        now
      }
    }
    val query=jobsQuery(None,ActivityJobScope.All,None,20)
    val page=store.activity(ActivityClaimOrderView.default,observed).claimOrderJobs("a",ActivityClaimOrderJobsQuery(query,None))
    assertEquals(page.page.jobs.map(row => row.job.id -> row.collectorId),List(first.jobId -> "base/child"))
    assertEquals(store.collectors.status("a"),List(report.value -> report.received))
    val index=store.activity(ActivityClaimOrderView.default,Clock.fixed(now,java.time.ZoneOffset.UTC))
    val current=index.jobs("a",query)
    assertEquals(current.jobs.map(_.job.id).toSet,Set(first.jobId,second.get))
    assertEquals(current.jobs.find(_.job.id==first.jobId).map(_.collectorId),Some("base"))
    val assigned=index.summary(user,collectorQuery(None,20)).collectors.find(_.collectorId=="base").get
    assertEquals(assigned.status.map(_.report),Some(report.value))
    assertEquals(assigned.current.total,1L)
  }
}
/** The ClickHouse leg (chronicle.storage.clickhouse.ClickHouseActivity), over a store that holds what a seed plants. */
final class ActivityClickHouseTest extends ActivityContract(chronicle.storage.clickhouse.ClickHouseAdapter)
final class ActivityPostgresTest extends ActivityContract(PostgresAdapter) {
  import ActivityTestData.*
  test("Behavioral-Blackbox GoodCommunication specified: Unicode matching lowercases each entire metadata value before literal LIKE") {
    val marks="\u0345"*3000
    val heads=(1 to 5).map(n => head(n,"a",1,s"unicode-$n",false)).toList.map { h =>
      val title=h.id.getLeastSignificantBits match { case 1 => "aΣ"+marks+"b"; case 2 => "aΣ"+marks+" "; case 3 => "literal%_\\value"; case 4 => "aσ"+marks+"a"; case _ => "aσ" }
      h.copy(metadata=h.metadata.copy(title=title))
    }
    val jobs=(1 to 5).map(n => job(n,n,1,target,JobState.Queued,None)).toList
    withIndex(Seed(heads,jobs,Nil,Set.empty,now)) { index =>
      val query=jobsQuery(None,ActivityJobScope.All,None,100)
      assertEquals(index.jobs("a",query.copy(expression="σ")).jobs.map(_.job.id),List(id(1),id(4),id(5)))
      assertEquals(index.jobs("a",query.copy(expression="ς")).jobs.map(_.job.id),List(id(2)))
      assertEquals(allJobs(index,query.copy(sort=ActivityJobSort.Title,limit=1)).map(_.job.id),List(id(2),id(5),id(4),id(1),id(3)))
      assertEquals(allJobs(index,query.copy(sort=ActivityJobSort.Title,direction=SortDirection.Desc,limit=1)).map(_.job.id),List(id(3),id(1),id(4),id(5),id(2)))
      assertEquals(index.jobs("a",query.copy(expression=Json.fromString("%_\\").noSpaces)).jobs.map(_.job.id),List(id(3)))
    }
  }

}
