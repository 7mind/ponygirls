package ponygirls.retrieval.postgres

import ponygirls.retrieval.*
import java.sql.{Connection,DriverManager}
import java.time.Instant
import java.util.UUID
import scala.util.Using

private[postgres] object ControlledFixtures {
  val profile=RetrievalProfile(EmbeddingSpace("controlled-fixture","immutable-v1",3,false,"","","cosine"),"controlled-metadata-v1")
  val field=AttributeKey.parse("project")
  val provenance=ChunkProvenance("metadata",Some("/description"),None,None)
  def source(id: String,text: String,audience: Set[String]): SourceProjection = SourceProjection(id,"version-1",List(InputChunk("first",text,provenance)),Vector(ProjectionAttribute(field,AttributeValue("controlled"))),audience,true,false,None)
  def query(mode: RetrievalMode): RetrievalQuery = RetrievalQuery(Principals.one("reader"),"alpha",mode,Vector.empty,false,0,100,EpochSeconds(BigDecimal("4102444800")))
}
private[postgres] trait RetrievalContractStore {
  def put(source: SourceProjection): Unit
  def remove(id: String): Unit
  def purge(id: String): Unit
  def publishAll(): Unit
  def search(query: RetrievalQuery): RetrievalPage
  def visible(query: RetrievalQuery,id: String): Boolean
}
/** Hand-written strict in-memory reference for the common publication/visibility contract;
  * FTS stemming and ANN scan behavior are intentionally tested separately on PostgreSQL. */
private[postgres] final class MemoryStore extends RetrievalContractStore {
  import ControlledFixtures.*
  private var sources=Map.empty[String,SourceProjection]
  private var published=Map.empty[String,(SourceProjection,String)]
  def put(source: SourceProjection): Unit = {
    sources.get(source.id).foreach(old => RetrievalChecks(old.version!=source.version || old.chunks==source.chunks,"conflict","source version reused"))
    sources+=source.id->source
  }
  def remove(id: String): Unit = { sources.get(id).foreach(s => sources+=id->s.copy(eligible=false,audience=Set.empty)); published-=id }
  def purge(id: String): Unit = { sources-=id; published-=id }
  def publishAll(): Unit = sources.values.filter(_.eligible).foreach(s => published+=s.id->(s,UUID.randomUUID().toString))
  def visible(q: RetrievalQuery,id: String): Boolean = sources.get(id).exists { s =>
    s.eligible && (q.includeArchived || !s.archived) && s.expiresAt.forall(_.value>q.now.value) && s.audience.exists(q.principals.values.contains) && q.filters.forall {
      case AttributeFilter.Equal(k,v) => s.attributes.contains(ProjectionAttribute(k,v))
    }
  }
  def search(q: RetrievalQuery): RetrievalPage = {
    val semantic=q.mode!=RetrievalMode.Lexical
    val scoped=sources.values.toList.filter(s => visible(q,s.id))
    val selected=scoped.flatMap { current =>
      val served=if(!semantic) Some((current,"head")) else published.get(current.id)
      served.flatMap { (s,generation) => s.chunks.filter(ch => semantic || ch.text.contains(q.text)).sortBy(_.id).headOption.map { ch =>
        RetrievalHit(s.id,s.version,generation,if(semantic) Some(profile.id) else None,if(semantic) Some(profile.space.id) else None,ch,1.0)
      } }
    }.sortBy(_.id)
    val pending=if(semantic) scoped.count(s => !published.get(s.id).exists(_._1.version==s.version)).toLong else 0L
    RetrievalPage(selected.drop(q.offset).take(q.limit),selected.size.toLong,if(semantic) CountScope.CandidateWindow else CountScope.ExactMatches,if(semantic) Some(CandidatePolicy.rankingLimit(q.mode)) else None,pending)
  }
}
private[postgres] final class PgFixture(val profile: Option[RetrievalProfile],candidatesPerLeg: Int,exactScanChunks: Int) {
  def this(profile: Option[RetrievalProfile],candidatesPerLeg: Int) = this(profile,candidatesPerLeg,CandidatePolicy.exactScanChunks)
  def this(profile: Option[RetrievalProfile]) = this(profile,CandidatePolicy.candidatesPerLeg)
  val index=new PostgresRetrieval("controlled-"+UUID.randomUUID().toString,profile,candidatesPerLeg,exactScanChunks)
  val url=sys.env.getOrElse("CHRONICLE_TEST_JDBC",throw new IllegalStateException("CHRONICLE_TEST_JDBC required: real PostgreSQL tests must execute"))
  def tx[A](run: Connection => A): A = Using.resource(DriverManager.getConnection(url,"postgres","")) { c =>
    c.setAutoCommit(false)
    try { val out=run(c); c.commit(); out } catch { case scala.util.control.NonFatal(e) => c.rollback(); throw e }
  }
  tx(index.initialize)
  val store: RetrievalContractStore = new RetrievalContractStore {
    def put(source: SourceProjection): Unit = tx(c => index.put(c,source))
    def remove(id: String): Unit = tx(c => index.remove(c,id))
    def purge(id: String): Unit = tx(c => index.purge(c,id))
    def publishAll(): Unit = {
      var claim=tx(c => index.claim(c,30,Instant.now()))
      while(claim.nonEmpty) {
        val work=claim.get
        if(work.chunks.nonEmpty) tx(c => index.accept(c,work,0,List.fill(work.chunks.size)(List(1.0,0.0,0.0))))
        tx(c => index.publish(c,work))
        claim=tx(c => index.claim(c,30,Instant.now()))
      }
    }
    def search(query: RetrievalQuery): RetrievalPage = tx(c => index.search(c,query,if(query.mode==RetrievalMode.Lexical) None else Some(List(1.0,0.0,0.0))))
    def visible(query: RetrievalQuery,id: String): Boolean = tx(c => index.visible(c,query,id))
  }
}
abstract class RetrievalContractTest extends munit.FunSuite {
  import ControlledFixtures.*
  protected def fresh(): RetrievalContractStore
  test("Blackbox: opaque non-UUID IDs, NUL metadata/content round trip without invalidating writes") {
    val store=fresh(); val s=source("not-a-uuid\u0000/α","alpha\u0000original",Set("reader")).copy(version="v\u0000one",attributes=Vector(ProjectionAttribute(field,AttributeValue("with\u0000nul"))))
    store.put(s); store.publishAll()
    List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
      val page=store.search(query(mode).copy(filters=Vector(AttributeFilter.Equal(field,AttributeValue("with\u0000nul")))))
      assertEquals(page.total,1L); assertEquals(page.hits.head.id,s.id); assertEquals(page.hits.head.version,s.version); assertEquals(page.hits.head.chunk,s.chunks.head)
    }
  }
  test("Blackbox: current ACL/filter/archive/exact expiry are applied before counts and selection") {
    val store=fresh(); val base=source("visible","alpha",Set("reader"))
    List(base,base.copy(id="hidden",audience=Set("other")),base.copy(id="archived",archived=true),base.copy(id="expired",expiresAt=Some(EpochSeconds(BigDecimal("4102444800")))),base.copy(id="tiny-future",expiresAt=Some(EpochSeconds(BigDecimal("4102444800.00000000001"))))).foreach(store.put)
    store.publishAll()
    List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
      val page=store.search(query(mode)); assertEquals(page.hits.map(_.id).toSet,Set("visible","tiny-future")); assertEquals(page.total,2L)
      assertEquals(store.search(query(mode).copy(filters=Vector(AttributeFilter.Equal(field,AttributeValue("absent"))))).total,0L)
      assertEquals(store.search(query(mode).copy(includeArchived=true)).total,3L)
    }
  }
  test("Blackbox: a source is visible when its audience intersects the query's principals, in every mode, count and pending") {
    val store=fresh()
    val audiences=Map("room-one" -> Set("r:1"),"room-two" -> Set("r:2"),"direct" -> Set("d:1:alice","x:1"),"other-room" -> Set("r:3"),"nobody" -> Set.empty[String])
    audiences.foreach((id,audience) => store.put(source(id,"alpha",audience)))
    store.publishAll()
    store.put(source("unpublished-room-one","beta",Set("r:1"))); store.put(source("unpublished-other-room","beta",Set("r:3")))
    val cases=List(
      Set("r:1","r:2","d:1:alice","absent") -> Set("room-one","room-two","direct"),
      Set("d:1:alice","x:1") -> Set("direct"),
      Set("x:1") -> Set("direct"),
      Set("r:3","r:2") -> Set("other-room","room-two"),
      Set("absent") -> Set.empty[String])
    List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
      cases.foreach { (labels,expected) =>
        val q=query(mode).copy(principals=Principals.of(labels))
        val page=store.search(q)
        assertEquals((page.hits.map(_.id).toSet,page.total),(expected,expected.size.toLong),s"$mode $labels")
        audiences.keys.foreach(id => assertEquals(store.visible(q,id),expected.contains(id),s"$mode $labels $id"))
      }
      if(mode!=RetrievalMode.Lexical) {
        assertEquals(store.search(query(mode).copy(principals=Principals.of(Set("r:1","r:2")))).pending,1L)
        assertEquals(store.search(query(mode).copy(principals=Principals.of(Set("r:1","r:3")))).pending,2L)
      }
    }
  }
  test("Blackbox: purge removes one source from every mode, is idempotent, and a later projection of its id starts afresh") {
    val store=fresh(); val purged=source("purged","alpha",Set("reader"))
    store.put(purged); store.put(source("kept","alpha",Set("reader"))); store.publishAll()
    store.purge("purged"); store.purge("purged"); store.purge("never-projected")
    List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
      val page=store.search(query(mode)); assertEquals((page.hits.map(_.id),page.total,page.pending),(List("kept"),1L,0L))
      assert(!store.visible(query(mode),"purged"))
    }
    // The same version with other content is a new projection, not a reuse of a version that no longer exists.
    val renewed=purged.copy(chunks=List(InputChunk("renewed","alpha renewed",provenance)))
    store.put(renewed)
    assertEquals(store.search(query(RetrievalMode.Semantic)).pending,1L)
    store.publishAll()
    val page=store.search(query(RetrievalMode.Semantic))
    assertEquals(page.hits.map(h => (h.id,h.chunk)).toSet,Set(("kept",source("kept","alpha",Set("reader")).chunks.head),("purged",renewed.chunks.head)))
  }
  test("Blackbox: caller-owned page limits above 100 preserve selection, offsets and count scope") {
    val store=fresh()
    (1 to 201).foreach(i => store.put(source(f"artifact-$i%03d","alpha",Set("reader"))))
    store.publishAll()
    List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
      val page=store.search(query(mode).copy(limit=200))
      assertEquals(page.hits.size,200); assertEquals(page.total,201L)
      assertEquals(page.hits.map(_.id).distinct.size,200)
      val tail=store.search(query(mode).copy(offset=200,limit=200))
      assertEquals(tail.hits.size,1); assertEquals(tail.total,201L)
      assertEquals((page.hits ++ tail.hits).map(_.id).toSet,(1 to 201).map(i => f"artifact-$i%03d").toSet)
      List(201,Int.MaxValue).foreach(limit => assertEquals(store.search(query(mode).copy(limit=limit)).hits.size,201))
      assertEquals(page.countScope,if(mode==RetrievalMode.Lexical) CountScope.ExactMatches else CountScope.CandidateWindow)
      assertEquals(page.rankingLimit,if(mode==RetrievalMode.Lexical) None else Some(CandidatePolicy.rankingLimit(mode)))
    }
  }
  test("Blackbox: live revocation/delete prevents hydration of previously pinned hit") {
    val store=fresh(); val s=source("one","alpha",Set("reader")); store.put(s); store.publishAll()
    val hit=store.search(query(RetrievalMode.Semantic)).hits.head
    store.put(s.copy(audience=Set.empty))
    assert(!store.visible(query(RetrievalMode.Semantic),hit.id)); assertEquals(store.search(query(RetrievalMode.Lexical)).total,0L)
    store.put(s); store.remove(s.id)
    assert(!store.visible(query(RetrievalMode.Lexical),hit.id)); assertEquals(store.search(query(RetrievalMode.Lexical)).total,0L)
  }
  test("Blackbox: old immutable publication remains served until complete source replacement") {
    val store=fresh(); val old=source("one","alpha old",Set("reader")); store.put(old); store.publishAll()
    store.put(old.copy(version="version-2",chunks=List(InputChunk("second","alpha new",provenance))))
    val served=store.search(query(RetrievalMode.Semantic)); assertEquals((served.hits.head.version,served.pending),("version-1",1L))
    assertEquals(store.search(query(RetrievalMode.Lexical)).hits.head.version,"version-2")
    store.publishAll(); val replaced=store.search(query(RetrievalMode.Semantic)); assertEquals((replaced.hits.head.version,replaced.pending),("version-2",0L))
  }
  test("Blackbox: exact lexical vs bounded semantic/hybrid count scope is explicit even empty pages") {
    val store=fresh(); store.put(source("one","alpha",Set("reader"))); store.publishAll()
    val lex=store.search(query(RetrievalMode.Lexical).copy(offset=1)); assertEquals(lex.total,1L); assertEquals(lex.hits,Nil); assertEquals(lex.countScope,CountScope.ExactMatches); assertEquals(lex.rankingLimit,None)
    List(RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode => val page=store.search(query(mode)); assertEquals(page.countScope,CountScope.CandidateWindow); assertEquals(page.rankingLimit,Some(CandidatePolicy.rankingLimit(mode))) }
  }
}
class MemoryRetrievalContractTest extends RetrievalContractTest {
  protected def fresh(): RetrievalContractStore = new MemoryStore
}
class PostgresRetrievalContractTest extends RetrievalContractTest {
  protected def fresh(): RetrievalContractStore = new PgFixture(Some(ControlledFixtures.profile)).store
  test("Blackbox-GoodCommunication: 37 caller filters and the bounded maximum remain exact conjunctions in every mode") {
    import ControlledFixtures.*
    val fixture=new PgFixture(Some(profile))
    val attributes=Vector.tabulate(PostgresRetrieval.MaxFilters)(i => ProjectionAttribute(AttributeKey.parse("filter-"+i),AttributeValue("value-"+i)))
    val filters=attributes.map(a => AttributeFilter.Equal(a.key,a.value))
    fixture.store.put(source("matching","alpha",Set("reader")).copy(attributes=attributes))
    fixture.store.put(source("excluded","alpha",Set("reader")).copy(attributes=attributes.updated(0,attributes.head.copy(value=AttributeValue("other")))))
    fixture.store.publishAll()
    List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
      List(37,PostgresRetrieval.MaxFilters).foreach { count =>
        val page=fixture.store.search(query(mode).copy(filters=filters.take(count)))
        assertEquals(page.total,1L);assertEquals(page.hits.map(_.id),List("matching"))
      }
      val overflow=query(mode).copy(filters=filters :+ filters.head)
      assertEquals(intercept[RetrievalError](fixture.store.search(overflow)).code,"invalid")
    }
  }
  test("Blackbox-GoodCommunication: the bounded maximum of principals remains one exact disjunction in every mode") {
    import ControlledFixtures.*
    val fixture=new PgFixture(Some(profile))
    val labels=(0 until Principals.Max).map(i => s"label-$i").toSet
    fixture.store.put(source("matching","alpha",Set(s"label-${Principals.Max-1}","outside")))
    fixture.store.put(source("excluded","alpha",Set("outside")))
    fixture.store.publishAll()
    fixture.store.put(source("pending","alpha",Set("label-0")))
    List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
      val q=query(mode).copy(principals=Principals.of(labels))
      val page=fixture.store.search(q)
      val expected=if(mode==RetrievalMode.Lexical) Set("matching","pending") else Set("matching")
      assertEquals((page.hits.map(_.id).toSet,page.total,page.pending),(expected,expected.size.toLong,if(mode==RetrievalMode.Lexical) 0L else 1L))
      assert(fixture.store.visible(q,"matching")); assert(!fixture.store.visible(q,"excluded"))
    }
  }
  test("Blackbox-GoodCommunication: the adapter refuses principals that break the invariant at search and at both visible checks") {
    import ControlledFixtures.*
    // Only reflection reaches the private constructor; the adapter is the boundary and checks again.
    def unchecked(values: Set[String]): Principals = {
      val constructor=classOf[Principals].getDeclaredConstructor(classOf[Set[?]])
      constructor.setAccessible(true)
      constructor.newInstance(values)
    }
    val fixture=new PgFixture(Some(profile)); val s=source("one","alpha",Set("reader","")); fixture.store.put(s); fixture.store.publishAll()
    val hit=fixture.store.search(query(RetrievalMode.Semantic)).hits.head
    List(Set.empty[String],(0 to Principals.Max).map(i => s"label-$i").toSet,Set("reader","")).foreach { values =>
      List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
        val q=query(mode).copy(principals=unchecked(values))
        assertEquals(intercept[RetrievalError](fixture.store.search(q)).code,"invalid",s"$mode ${values.size}")
        assertEquals(intercept[RetrievalError](fixture.tx(c => fixture.index.visible(c,q,"one"))).code,"invalid")
        assertEquals(intercept[RetrievalError](fixture.tx(c => fixture.index.visible(c,q,hit))).code,"invalid")
      }
    }
  }
  test("Blackbox-GoodCommunication: nonpositive page limits remain invalid in every mode") {
    import ControlledFixtures.*
    val store=fresh()
    List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
      List(0,-1,Int.MinValue).foreach { limit =>
        assertEquals(intercept[RetrievalError](store.search(query(mode).copy(limit=limit))).code,"invalid")
      }
    }
  }
  test("BG: a publication under a retired v1 registry row is never served and is declared pending until the source is projected again and re-embedded") {
    import ControlledFixtures.*
    import Jdbc.*
    import io.circe.Json
    val fixture=new PgFixture(Some(profile)); val ns=key(fixture.index.namespace)
    fixture.store.put(source("preserved","alpha",Set("reader"))); fixture.store.publishAll()
    val legacyDescriptor=Json.arr((Vector(Json.fromString("embedding-space-v1"),Json.fromString("b"*64))++profile.space.json.asArray.get.tail)*)
    val legacySpace=RetrievalChecks.hash(legacyDescriptor.noSpaces)
    val legacyProfile=RetrievalChecks.hash(Json.arr(Json.fromString("retrieval-profile-v1"),Json.fromString(legacySpace),Json.fromString(profile.policy)).noSpaces)
    fixture.tx { c=>
      exec(c,"INSERT INTO pony_retrieval_profiles VALUES(?,?,?,?,?)",ns,legacyProfile,legacySpace,legacyDescriptor.noSpaces,bytes(profile.policy))
      exec(c,"UPDATE pony_retrieval_sources SET target_profile=? WHERE namespace=?",legacyProfile,ns)
      exec(c,"UPDATE pony_retrieval_jobs SET profile=? WHERE namespace=?",legacyProfile,ns)
      exec(c,"UPDATE pony_retrieval_generations SET profile=?,space=? WHERE namespace=?",legacyProfile,legacySpace,ns)
      exec(c,"UPDATE pony_retrieval_chunks SET profile=? WHERE namespace=?",legacyProfile,ns)
    }
    fixture.tx(fixture.index.initialize)
    val retired=fixture.store.search(query(RetrievalMode.Semantic)); assertEquals((retired.hits,retired.pending),(Nil,1L))
    assertEquals(fixture.store.search(query(RetrievalMode.Lexical)).hits.map(_.id),List("preserved"))
    assertEquals(fixture.tx(c=>fixture.index.claim(c,30,Instant.now())),None)
    // Haystack and Manure project every source again at start-up: the source moves to the configured profile.
    fixture.store.put(source("preserved","alpha",Set("reader"))); fixture.store.publishAll()
    assertEquals(fixture.store.search(query(RetrievalMode.Semantic)).hits.map(hit=>(hit.id,hit.profile)),List(("preserved",Some(profile.id))))
    assertEquals(fixture.tx(c=>one(c,"SELECT descriptor FROM pony_retrieval_profiles WHERE namespace=? AND id=?",ns,legacyProfile)(_.getString(1))),Some(legacyDescriptor.noSpaces))
  }
}
