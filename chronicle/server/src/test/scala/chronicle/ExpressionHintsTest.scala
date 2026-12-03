package chronicle

import chronicle.api.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.time.{Instant,ZoneOffset}
import java.time.format.DateTimeFormatter
import java.util.UUID

private object HintTestData {
  val now=Instant.parse("2026-10-26T12:00:00Z")
  val target="hint-current-target"
  val archive=ExpressionHintTarget.Archive()
  val collectors=ExpressionHintTarget.ActivityCollectors()
  def jobs(scope: ActivityJobScope,collector: Option[String]): ExpressionHintTarget = ExpressionHintTarget.ActivityJobs(scope,collector)
  final case class Revision(number: Int,metadata: Metadata,source: SourceIdentity,time: String)
  final case class Head(id: UUID,owner: String,revisions: List[Revision],publishedTags: List[String],tombstone: Boolean) {
    def current: Revision = revisions.maxBy(_.number)
  }
  final case class Job(id: UUID,session: UUID,revision: Int,profile: String,reason: String)
  final case class Report(owner: String,collector: String,received: Instant)
  final case class Seed(heads: List[Head],jobs: List[Job],reports: List[Report],users: List[String],disabled: Set[String],shared: Set[(String,String)])
  def id(n: Int): UUID = new UUID(0,n.toLong)
  def head(n: Int,owner: String,namespace: String,projects: List[String],tags: List[String],publishedTags: List[String]): Head = {
    val source=Fixtures.snapshot()
    Head(id(n),owner,projects.zipWithIndex.map { case (project,index) =>
      Revision(index+1,source.metadata.copy(title="synthetic hint fixture",project=Some(project),gitBranch=Some("branch-"+project),producer="producer-"+project,model=Some("model-"+project),tags=tags),source.source.copy(collectorNamespace=if(index==projects.size-1) namespace else "wrong-old-namespace"),now.minusSeconds((projects.size-index).toLong).toString)
    },publishedTags,false)
  }
  def seed: Seed = {
    val heads=List(head(1,"a","base/episode/child",List("old-project","current-project"),List("head-tag"),List("published-tag")),
      head(2,"a","orphan/child",List("orphan-project"),Nil,Nil),head(3,"a","percentX/child",List("wildcard-neighbor"),Nil,Nil),
      head(4,"a","percent%/child",List("literal-percent"),Nil,Nil),head(5,"b","base/episode/child",List("private-b"),List("private-tag"),Nil),
      head(6,"c","disabled/child",List("disabled-c"),Nil,Nil),head(7,"a","purged",List("purged-project"),Nil,List("purged-published")).copy(tombstone=true))
    val jobs=List(Job(id(101),id(1),2,target,"current-reason"),Job(id(102),id(1),1,target,"historical-reason"),Job(id(103),id(1),2,"obsolete-profile","obsolete-reason"),Job(id(104),id(2),1,target,"orphan-reason"),Job(id(105),id(3),1,target,"wildcard-reason"),Job(id(106),id(4),1,target,"percent-reason"),Job(id(107),id(5),1,target,"private-reason"),Job(id(108),id(7),1,target,"purged-reason"))
    Seed(heads,jobs,List(Report("a","base",now),Report("a","base/episode",now),Report("a","percent%",now),Report("a","report-only",now),Report("b","orphan",now)),List("a","b","c"),Set("c"),Set.empty)
  }
}
private trait HintFixture {
  def index: ExpressionHintIndex
  def sharing(reader: String,owner: String,enabled: Boolean): Unit
  def enabled(user: String,value: Boolean): Unit
  def purge(id: UUID): Unit
  def append(id: UUID,project: String): Unit
  def report(owner: String,collector: String): Unit
  def target(owner: String,profile: String): Unit
}

abstract class ExpressionHintsContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  /** A case that needs these parts of its store beside the hints: a case of the stores that have them (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  import HintTestData.*
  def fixture(seed: Seed)(f: HintFixture => Unit): Unit = adapter.hints(seed)(f)
  private def query(target: ExpressionHintTarget,expression: String,limit: Int): ExpressionHintQuery = ExpressionHintQuery(target,expression,expression.length,limit)
  private def labels(f: HintFixture,reader: String,target: ExpressionHintTarget,expression: String): List[String] = f.index.hints(reader,query(target,expression,20)).hints.map(_.label)
  on()("Blackbox Atomic/GoodCommunication specified: format hints include Historian independently of corpus and preserve parser insertion contracts") { fixture(seed.copy(heads=Nil,jobs=Nil,reports=Nil)) { f =>
    List(archive,jobs(ActivityJobScope.Current,None),jobs(ActivityJobScope.Historical,Some("missing"))).foreach { target =>
      assertEquals(labels(f,"a",target,"format:"),List("claude","codex","historian","pi"))
      assertEquals(labels(f,"a",target,"project:missing AND format:HI"),List("historian"))
      val result=f.index.hints("a",query(target,"format:hi",20))
      assertEquals(result.hints.map(_.insertText),List("\"historian\""))
    }
    assertEquals(labels(f,"a",collectors,"format:"),Nil)
  }}
  on()("Blackbox Atomic/GoodCommunication specified: agent hints are fixed independently of corpus, scope and other clauses") { fixture(seed.copy(heads=Nil,jobs=Nil,reports=Nil)) { f =>
    List(archive,jobs(ActivityJobScope.Current,None),jobs(ActivityJobScope.Historical,Some("missing"))).foreach { target =>
      assertEquals(labels(f,"a",target,"agent:"),List("main","subagent"))
      assertEquals(labels(f,"a",target,"project:missing AND agent:SU"),List("subagent"))
    }
    assertEquals(labels(f,"a",collectors,"agent:"),Nil)
  }}
  on(StorePart.Publications)("Blackbox Atomic/GoodCommunication specified: Archive uses authorized live HEAD metadata plus the published tag union, independent of clauses") { fixture(seed) { f =>
    assertEquals(labels(f,"a",archive,"project:"),List("current-project","literal-percent","orphan-project","wildcard-neighbor"))
    assertEquals(labels(f,"a",archive,"tag:"),List("head-tag","published-tag"))
    assertEquals(labels(f,"a",archive,"project:missing AND tag:"),List("head-tag","published-tag"))
    assertEquals(labels(f,"a",archive,"user:"),List("a"))
    assertEquals(labels(f,"b",archive,"project:"),List("private-b"))
    assertEquals(intercept[DomainError](labels(f,"c",archive,"project:")).code,"unauthorized")
    assert(!labels(f,"a",archive,"project:").exists(value => value.contains("old-") || value.contains("purged") || value.contains("private") || value.contains("disabled")))
    f.append(id(1),"newest-project")
    assert(labels(f,"a",archive,"project:").contains("newest-project"))
    assert(!labels(f,"a",archive,"project:").contains("current-project"))
    assertEquals(labels(f,"a",archive,"tag:"),List("head-tag","published-tag"))
  }}
  on(StorePart.Accounts)("Blackbox Atomic/GoodCommunication specified: recorded yolo profile hints use authorized revision claims, never tags or policy hashes") {
    val varied=seed.copy(heads=seed.heads.map(h => h.copy(revisions=h.revisions.map { r =>
      val root=if(h.id==id(1)) { if(r.number==1) "yolo:Historical" else "yolo:Foo" }
        else if(h.id==id(2)) "yolo:foo" else if(h.id==id(5)) "yolo:Private" else "yolo:invalid\n"
      r.copy(source=r.source.copy(discoveryRootId=root),metadata=r.metadata.copy(tags=r.metadata.tags:+"yolo-profile:Pretend"))
    })))
    fixture(varied) { f =>
      val current=jobs(ActivityJobScope.Current,None); val historical=jobs(ActivityJobScope.Historical,None)
      assertEquals(labels(f,"a",archive,"yolo-profile:"),List("Foo","foo"))
      assertEquals(labels(f,"a",current,"yolo-profile:"),List("Foo","foo"))
      assertEquals(labels(f,"a",historical,"yolo-profile:"),List("Foo","Historical"))
      assertEquals(labels(f,"a",current,"profile:"),List(target))
      assertEquals(labels(f,"a",collectors,"yolo-profile:"),Nil)
      f.sharing("a","b",true)
      assertEquals(labels(f,"a",archive,"yolo-profile:P"),List("Private"))
      assertEquals(labels(f,"a",current,"yolo-profile:P"),Nil)
      f.sharing("a","b",false)
      assertEquals(labels(f,"a",archive,"yolo-profile:P"),Nil)
      f.enabled("a",false)
      assertEquals(intercept[DomainError](labels(f,"a",archive,"yolo-profile:")).code,"unauthorized")
    }
  }
  on(StorePart.Accounts)("Blackbox Atomic/GoodCommunication specified: sharing, revocation, restoration, owner disable and purge are re-evaluated without cached values") { fixture(seed) { f =>
    f.sharing("a","b",true)
    assert(labels(f,"a",archive,"project:").contains("private-b"))
    assertEquals(labels(f,"a",archive,"user:"),List("a","b"))
    f.sharing("a","b",false)
    assert(!labels(f,"a",archive,"project:").contains("private-b"))
    f.sharing("a","b",true)
    assert(labels(f,"a",archive,"project:").contains("private-b"))
    f.enabled("b",false)
    assert(!labels(f,"a",archive,"project:").contains("private-b"))
    f.enabled("b",true)
    f.purge(id(5))
    assert(!labels(f,"a",archive,"project:").contains("private-b"))
    f.enabled("a",false)
    assertEquals(intercept[DomainError](labels(f,"a",archive,"status:")).code,"unauthorized")
  }}
  on(StorePart.Accounts)("Blackbox Atomic/GoodCommunication specified: Activity job metadata is owner-only and revision/profile scoped, not Archive facets") { fixture(seed.copy(shared=Set(("a","b")))) { f =>
    val current=jobs(ActivityJobScope.Current,None); val historical=jobs(ActivityJobScope.Historical,None)
    assertEquals(labels(f,"a",current,"project:"),List("current-project","literal-percent","orphan-project","wildcard-neighbor"))
    assertEquals(labels(f,"a",historical,"project:"),List("current-project","old-project"))
    assertEquals(labels(f,"a",historical,"reason:"),List("historical-reason","obsolete-reason"))
    assertEquals(labels(f,"a",jobs(ActivityJobScope.All,None),"profile:"),List(target,"obsolete-profile"))
    assertEquals(labels(f,"a",current,"tag:"),List("head-tag"))
    assert(!labels(f,"a",jobs(ActivityJobScope.All,None),"project:").contains("private-b"))
    assertEquals(labels(f,"b",jobs(ActivityJobScope.All,None),"project:"),List("private-b"))
    f.target("a","opaque-new-target")
    assertEquals(labels(f,"a",current,"project:"),Nil)
    assert(labels(f,"a",historical,"reason:").contains("current-reason"))
  }}
  on()("Blackbox Atomic/GoodCommunication specified: collector universes use owner reports and longest literal HEAD assignment, never guessed prefixes") { fixture(seed) { f =>
    assertEquals(labels(f,"a",collectors,"collector:"),List("base","base/episode","orphan/child","percent%","percentX/child","report-only"))
    assertEquals(labels(f,"a",jobs(ActivityJobScope.All,Some("base/episode")),"project:"),List("current-project","old-project"))
    List("base","orphan","percentX","report-only","base' OR true --").foreach { collector => assertEquals(labels(f,"a",jobs(ActivityJobScope.All,Some(collector)),"project:"),Nil) }
    assertEquals(labels(f,"a",jobs(ActivityJobScope.Current,Some("percent%")),"project:"),List("literal-percent"))
    assertEquals(labels(f,"a",jobs(ActivityJobScope.Current,Some("orphan/child")),"collector:"),List("orphan/child"))
    assertEquals(labels(f,"a",jobs(ActivityJobScope.Historical,Some("base/episode")),"collector:"),List("base/episode"))
    f.report("a","base/episode/child")
    assertEquals(labels(f,"a",jobs(ActivityJobScope.All,Some("base/episode")),"project:"),Nil)
    assertEquals(labels(f,"a",jobs(ActivityJobScope.All,Some("base/episode/child")),"project:"),List("current-project","old-project"))
    assertEquals(labels(f,"a",collectors,"collector:orphan"),List("orphan/child"))
    assertEquals(labels(f,"a",collectors,"after:").map(Instant.parse).distinct,List(now))
  }}
  on()("Blackbox Atomic/GoodCommunication specified: Unicode matching lowers the entire candidate before literal prefix matching and exact deterministic dedup") {
    val projects=List("Kelvin","kelvin","İstanbul","i\u0307stanbul","aΣ\u0345b","aΣ\u0345 ","literal%_\\value","literalXneighbor","é","e\u0301","\ue000","😀")
    val heads=projects.zipWithIndex.map { case (value,n) => head(n+1,"a","unicode-"+n,List(value),Nil,Nil) }
    fixture(seed.copy(heads=heads,jobs=Nil,reports=Nil)) { f =>
      assertEquals(labels(f,"a",archive,"project:k"),List("kelvin","Kelvin"))
      assertEquals(labels(f,"a",archive,"project:i"),List("i\u0307stanbul","İstanbul"))
      assertEquals(labels(f,"a",archive,"project:aσ"),List("aΣ\u0345b"))
      assertEquals(labels(f,"a",archive,"project:aς"),List("aΣ\u0345 "))
      assertEquals(labels(f,"a",archive,"project:"+Json.fromString("literal%_").noSpaces),List("literal%_\\value"))
      val all=labels(f,"a",archive,"project:")
      assertEquals(all.size,projects.size)
      assertEquals(all.takeRight(2),List("\ue000","😀"))
      assert(all.contains("é") && all.contains("e\u0301"))
    }
  }
  on()("Blackbox Atomic/GoodCommunication specified: a sigma's form is the fold's in a candidate and in a prefix, also where the JVM's lower case gives the other") {
    // The JVM reads a sigma's word; the fold reads the code points beside it (TextFold.fold). The two differ on both capitals.
    val projects=List("Α1Σ","α1ς","ΟΣ_ΑΒ","οσ_αβ")
    val heads=projects.zipWithIndex.map { case (value,n) => head(n+1,"a","sigma-"+n,List(value),Nil,Nil) }
    fixture(seed.copy(heads=heads,jobs=Nil,reports=Nil)) { f =>
      assertEquals(labels(f,"a",archive,"project:α1σ"),List("Α1Σ"))
      assertEquals(labels(f,"a",archive,"project:α1ς"),List("α1ς"))
      assertEquals(labels(f,"a",archive,"project:Α1Σ"),List("Α1Σ"))
      assertEquals(labels(f,"a",archive,"project:ος"),List("ΟΣ_ΑΒ"))
      assertEquals(labels(f,"a",archive,"project:οσ"),List("οσ_αβ"))
      assertEquals(labels(f,"a",archive,"project:"),List("α1ς","Α1Σ","ΟΣ_ΑΒ","οσ_αβ"))
    }
  }
  on()("Blackbox Atomic/GoodCommunication specified: opaque empty, long, control and Unicode identities/filter IDs are retained, while uninsertable whole values are omitted observably") {
    // The owners are ids that a configuration may declare (DeclaredDirectoryRule: 1 to 128 characters without U+0000).
    // Until that rule this case also had the empty id and ids of 50,000 and 50,001 characters, each omitted from the
    // `user:` hints as a value that cannot be inserted; the largest admitted id is now of 128 characters (at most 384
    // bytes), so the long pair is two ids at that bound, both offered. No other id reaches these hints: a head is a
    // candidate only while its owner is enabled (Database.visible), and a user is enabled by a declaration or as an
    // active imperative account. A whole value that cannot be inserted is the long collector below.
    // This line and the comment above are commit 15deb1eab of the branch agent/chronicle-sessions-on-library (owner decision Q332),
    // with the bound as a number where that branch names it, DeclaredDirectoryRule.maximumLength, which is not defined here yet.
    val owners=List("o"*128,"o"*127+"x","🙂é\t\n\u0001", "é","e\u0301")
    val heads=owners.zipWithIndex.map { case (owner,n) => head(n+1,owner,"collector-"+n,List("owned-"+n),Nil,Nil) }
    val rows=heads.zipWithIndex.map { case (h,n) => Job(id(100+n),h.id,1,target,"own-reason") }
    fixture(Seed(heads,rows,Nil,owners,Set.empty,Set.empty)) { f =>
      owners.zipWithIndex.foreach { case (owner,n) =>
        assertEquals(labels(f,owner,archive,"project:"),List("owned-"+n))
        assertEquals(labels(f,owner,jobs(ActivityJobScope.Current,None),"project:"),List("owned-"+n))
        val result=f.index.hints(owner,query(archive,"user:",20))
        if(owner.isEmpty || owner.getBytes(UTF_8).length>512) { assertEquals(result.hints,Nil); assert(result.truncated) }
        else assertEquals(result.hints.map(h => Wire.parse(h.insertText).asString.get),List(owner))
      }
    }
    // 1,000 characters in all: over the 512 bytes a hint may measure, and within every store's keys (owner decision Q335).
    val collector="long/"+"x"*995
    val own=head(1,"a",collector,List("long-collector-project"),Nil,Nil)
    fixture(seed.copy(heads=List(own),jobs=List(Job(id(10),own.id,1,target,"reason")),reports=List(Report("a",collector,now)))) { f =>
      assertEquals(labels(f,"a",jobs(ActivityJobScope.Current,Some(collector)),"project:"),List("long-collector-project"))
      assertEquals(labels(f,"a",jobs(ActivityJobScope.All,Some("")),"project:"),Nil)
      val result=f.index.hints("a",query(collectors,"collector:",20))
      assertEquals(result.hints,Nil); assert(result.truncated)
    }
  }
  on()("Blackbox Atomic/GoodCommunication specified: candidates and complete wire response stay bounded; oversize metadata is not materialized as a candidate") {
    val values=(1 to 25).map(n => "\u0001"*509+f"$n%03d").toList
    val heads=(values:+("x"*200000)).zipWithIndex.map { case (value,n) => head(n+1,"a","bounded-"+n,List(value),Nil,Nil) }
    fixture(seed.copy(heads=heads,jobs=Nil,reports=Nil)) { f =>
      val q=query(archive,"project:",20)
      val result=f.index.hints("a",q)
      assert(result.truncated); assert(result.hints.nonEmpty && result.hints.size<20)
      assert(result.hints.forall(h => values.contains(h.label) && Wire.parse(h.insertText).asString.contains(h.label)))
      assert(Wire.encode(ServerEnvelope.codecJson,ServerEnvelope(id(99),Result.ExpressionHints(result))).noSpaces.getBytes(UTF_8).length<=48*1024)
      val oversized=f.index.hints("a",query(archive,"project:x",20))
      assertEquals(oversized.hints,Nil); assert(oversized.truncated)
      val short=f.index.hints("a",query(archive,"project:",1))
      assertEquals(short.hints.size,1); assert(short.truncated)
    }
  }
}

final class ExpressionHintsDummyTest extends ExpressionHintsContract(MemoryAdapter)
/** The ClickHouse leg (chronicle.storage.clickhouse.ClickHouseExpressionHints): the cases that need neither a published
  * generation's tags (slice A3) nor sharing or a purge (slice A5). */
final class ExpressionHintsClickHouseTest extends ExpressionHintsContract(chronicle.storage.clickhouse.ClickHouseAdapter)
/** The in-memory side of the hint contract: a store over the seed's rows and the changes the cases make to them. */
private final class DummyHints(initial: HintTestData.Seed) extends HintFixture {
  import HintTestData.*
  private var state=initial
  private var profiles=initial.users.map(_ -> HintTestData.target).toMap
  private def live(reader: String): List[Head] = state.heads.filter(head => !head.tombstone && !state.disabled.contains(head.owner) && (head.owner==reader || state.shared.contains((reader,head.owner))))
  private def assignment(reader: String,head: Head): String = {
    val namespace=head.current.source.collectorNamespace
    state.reports.filter(r => r.owner==reader && (namespace==r.collector || namespace.startsWith(r.collector+"/"))).map(_.collector).sortWith { (a,b) =>
      val lengths=Integer.compare(b.codePointCount(0,b.length),a.codePointCount(0,a.length))
      if(lengths!=0) lengths<0 else TextOrder.codePoints.lt(a,b)
    }.headOption.getOrElse(namespace)
  }
  private def metadata(owner: String,revision: Revision,tags: List[String],field: HintField): List[String] = field match {
    case HintField.User => List(owner)
    case HintField.Project => revision.metadata.project.toList
    case HintField.Branch => revision.metadata.gitBranch.toList
    case HintField.Producer => List(revision.metadata.producer)
    case HintField.Model => revision.metadata.model.toList
    case HintField.YoloProfile => RecordedYoloProfile.fromRootId(revision.source.discoveryRootId).toList
    case HintField.Tag | HintField.Tags => revision.metadata.tags++tags
    case HintField.After | HintField.Before => List(revision.time)
    case _ => throw new AssertionError("unexpected metadata hint field")
  }
  val index: ExpressionHintIndex = new CorpusExpressionHintIndex(new ExpressionHintStore {
    def read(reader: String,target: ExpressionHintTarget,field: Option[HintField],prefix: String,limit: Int): HintValues = {
      Check(state.users.contains(reader) && !state.disabled.contains(reader),"unauthorized","reader disabled")
      val owned=live(reader).filter(_.owner==reader)
      val universe=field.toList.flatMap { selected => target match {
        case _: ExpressionHintTarget.Archive => live(reader).flatMap(h => metadata(h.owner,h.current,h.publishedTags,selected))
        case _: ExpressionHintTarget.ActivityCollectors => selected match {
          case HintField.Collector => state.reports.filter(_.owner==reader).map(_.collector)++owned.map(assignment(reader,_))
          case HintField.After | HintField.Before => state.reports.filter(_.owner==reader).map(r => DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSS'Z'").withZone(ZoneOffset.UTC).format(r.received))
          case _ => throw new AssertionError("unexpected collector hint field")
        }
        case ExpressionHintTarget.ActivityJobs(scope,collector) => owned.flatMap { head =>
          state.jobs.filter(_.session==head.id).filter { job =>
            val current=job.revision==head.current.number && job.profile==profiles(reader)
            (scope==ActivityJobScope.All || ((scope==ActivityJobScope.Current)==current)) && collector.forall(_==assignment(reader,head))
          }.flatMap { job => selected match {
            case HintField.Collector => List(assignment(reader,head))
            case HintField.Profile => List(job.profile)
            case HintField.Reason => List(job.reason)
            case _ => metadata(head.owner,head.revisions.find(_.number==job.revision).get,Nil,selected)
          }}
        }
      }}
      val matched=universe.distinct.filter(value => TextFold.fold(value).startsWith(TextFold.fold(prefix)))
      // ExpressionHintStore.read: by their folds and then by themselves, both by code point.
      val bounded=matched.filter(value => value.nonEmpty && value.getBytes(UTF_8).length<=512).sortBy(value => (TextFold.fold(value),value))(using Ordering.Tuple2(using TextOrder.codePoints,TextOrder.codePoints))
      HintValues(now,bounded.take(limit),bounded.size!=matched.size)
    }
  })
  def sharing(reader: String,owner: String,enabled: Boolean): Unit = state=state.copy(shared=if(enabled) state.shared+((reader,owner)) else state.shared-((reader,owner)))
  def enabled(user: String,value: Boolean): Unit = state=state.copy(disabled=if(value) state.disabled-user else state.disabled+user)
  def purge(id: UUID): Unit = state=state.copy(heads=state.heads.map(h => if(h.id==id) h.copy(tombstone=true) else h))
  def append(id: UUID,project: String): Unit = state=state.copy(heads=state.heads.map(h => if(h.id==id) h.copy(revisions=h.revisions:+h.current.copy(number=h.current.number+1,metadata=h.current.metadata.copy(project=Some(project)))) else h))
  def report(owner: String,collector: String): Unit = state=state.copy(reports=state.reports.filterNot(r => r.owner==owner && r.collector==collector):+Report(owner,collector,now))
  def target(owner: String,profile: String): Unit = profiles=profiles.updated(owner,profile)
}

final class ExpressionHintsPostgresTest extends ExpressionHintsContract(PostgresAdapter) {
  import HintTestData.*
  test("Blackbox GoodCommunication specified: numeric preflight and bounded fetch share one RR authority/metadata snapshot") {
    val shared=head(1,"b","shared",List("shared-before"),Nil,Nil)
    PostgresAdapter.hintsDatabase(seed.copy(heads=List(shared),jobs=Nil,reports=Nil,disabled=Set.empty,shared=Set(("a","b")))) { (provided,db) =>
      val barrier=91731402L
      val timeoutSeconds=10
      db.transaction { c =>
        Sql.exec(c,"CREATE SEQUENCE hint_scans")
        Sql.exec(c,s"""CREATE FUNCTION hint_barrier(value jsonb) RETURNS jsonb LANGUAGE plpgsql VOLATILE AS $$$$
          BEGIN IF nextval('hint_scans')=2 THEN PERFORM pg_advisory_lock($barrier); PERFORM pg_advisory_unlock($barrier); END IF; RETURN value; END $$$$""")
        Sql.exec(c,"ALTER TABLE ch_revision_info RENAME TO hint_revision_info_source")
        Sql.exec(c,"CREATE VIEW ch_revision_info AS SELECT session_id,revision,hint_barrier(metadata) AS metadata,source,completion,redacted,last_timestamp,last_timestamp_order,message_count,lexical_version FROM hint_revision_info_source")
      }
      db.transaction { control =>
        Sql.exec(control,"SELECT pg_advisory_lock(?)",barrier)
        val executor=java.util.concurrent.Executors.newSingleThreadExecutor()
        val query=ExpressionHintQuery(archive,"project:","project:".length,20)
        val future=java.util.concurrent.CompletableFuture.supplyAsync(() => provided.index.hints("a",query),executor)
        try {
          val deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(timeoutSeconds)
          def scans: Long = Sql.one(control,"SELECT last_value FROM hint_scans")(_.getLong(1)).get
          while(scans<2 && System.nanoTime()<deadline) Thread.sleep(10)
          assertEquals(scans,2L,"bounded fetch must wait after the numeric preflight")
          provided.sharing("a","b",false)
          Sql.exec(control,"SELECT pg_advisory_unlock(?)",barrier)
          val result=future.get(timeoutSeconds,java.util.concurrent.TimeUnit.SECONDS)
          assertEquals(result.hints.map(_.label),List("shared-before"))
          assertEquals(provided.index.hints("a",query).hints,Nil,"the next request must observe the committed revocation")
        } finally {
          Sql.exec(control,"SELECT pg_advisory_unlock(?)",barrier)
          executor.shutdownNow()
        }
      }
    }
  }
}
