package ponygirls.retrieval.postgres

import ponygirls.auth.{IndexingChoice,IndexingPolicy}
import ponygirls.retrieval.*
import java.time.Instant

/** Scope before every candidate window, count and `pending`, stated against the port and run on both implementations. */
abstract class AuthorizedCandidateTest extends BackendSuite {
  import ControlledFixtures.*
  protected val Window = 25
  // More than an approximate scan's chunk window (and so more than the lexical leg's window).
  private val ForbiddenSources = Window*CandidatePolicy.annChunksPerCandidate+5
  private val FilteredSources = Window*CandidatePolicy.annChunksPerCandidate+5
  private val NearAuthorizedSources = Window
  // Authorized, lexically strongest of the authorized, but vector-farther than the semantic window.
  private val LexicalOnlyAuthorizedSources = 5
  private val AuthorizedSources = NearAuthorizedSources+LexicalOnlyAuthorizedSources
  // Strict lexical rank order by 'alpha' occurrences: excluded > lexical-only authorized > near authorized.
  private val ExcludedText = "alpha alpha alpha alpha nearest"
  private val LexicalOnlyText = "alpha alpha alpha tail"
  private val NearText = "alpha controlled"
  // Own dimension count: PostgreSQL's approximate index of 3 dimensions holds every other suite's identical [1,0,0] vectors.
  protected val Dimensions = 6
  protected val windowProfile: RetrievalProfile = RetrievalProfile(profile.space.copy(dimensions=Dimensions),profile.policy)
  protected def leaning(offset: Double): List[Double] = List.tabulate(Dimensions)(i => if(i==0) 1.0 else if(i==1) offset else 0.0)
  /** Embeds every due job in one unit of work: excluded sources nearest, authorized ones farther in the order of their
    * ordinals; distinct vectors keep an approximate index free of large identical groups. */
  private def publishLeaning(index: IndexUnderTest): Unit = index.unit { u =>
    var claim=u.claim(60,Instant.now())
    while(claim.nonEmpty) {
      val work=claim.get
      val ordinal=work.sourceId.dropWhile(_!='-').drop(1).toInt
      val vector=if(work.sourceId.startsWith("authorized-")) leaning(0.2+ordinal*0.01) else leaning(ordinal*0.001)
      u.accept(work,0,List(vector)); u.publish(work)
      claim=u.claim(60,Instant.now())
    }
  }
  /** The authorized sources in the order of their distance from `leaning(0.0)`. */
  private val oracle=(0 until AuthorizedSources).map(i => s"authorized-$i").toList
  /** The indexes a window case reads its rows through: every way the implementation has to rank them. `probe`: a
    * semantic query of the case. */
  protected def readers(f: IndexFixture,probe: RetrievalQuery): List[IndexUnderTest] = List(f.index)

  test("Blackbox-GoodCommunication: ACL and typed filters precede each candidate-window leg") {
    val f=fixture(Some(windowProfile),Window)
    f.index.unit { u =>
      // More than a full ANN/lexical window of forbidden nearest, lexically strongest candidates.
      (0 until ForbiddenSources).foreach(i => u.put(source(s"forbidden-$i",ExcludedText,Set("other"))))
      // A second full window is authorized but fails the structured filter.
      (0 until FilteredSources).foreach(i => u.put(source(s"filtered-$i",ExcludedText,Set("reader")).copy(attributes=Vector(ProjectionAttribute(field,AttributeValue("excluded"))))))
      (0 until AuthorizedSources).foreach(i => u.put(source(s"authorized-$i",if(i<NearAuthorizedSources) NearText else LexicalOnlyText,Set("reader"))))
    }
    publishLeaning(f.index)
    val q=query(RetrievalMode.Semantic).copy(filters=Vector(AttributeFilter.Equal(field,AttributeValue("controlled"))))
    val indexes=readers(f,q)
    List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
      indexes.foreach { index =>
        val page=index.unit(_.search(q.copy(mode=mode),Some(leaning(0.0))))
        assert(page.hits.forall(h => oracle.contains(h.id)),"unauthorized or filtered candidate leaked")
        assertEquals(page.total,page.hits.size.toLong)
        assert(page.total<=oracle.size.toLong)
        if(mode==RetrievalMode.Lexical) assertEquals(page.total,oracle.size.toLong)
        else {
          // Post-window ACL/filtering would lose the near authorized sources (semantic and hybrid) or the lexical-only
          // authorized sources (hybrid) behind the nearer, lexically stronger excluded ones.
          // Semantic is clipped to the window; hybrid also holds the lexical-only sources outside it.
          val expected=if(mode==RetrievalMode.Semantic) oracle.take(Window) else oracle
          assertEquals(page.total,expected.size.toLong); assertEquals(page.hits.map(_.id).toSet,expected.toSet)
          if(mode==RetrievalMode.Semantic) assertEquals(page.hits.map(_.id),expected)
          assertEquals(page.countScope,CountScope.CandidateWindow)
          assertEquals(page.rankingLimit,Some(if(mode==RetrievalMode.Hybrid) Window*2 else Window))
        }
      }
    }
    // The lexical path is exact, not the candidate-window total, even beyond the window.
    val lexical=f.index.search(query(RetrievalMode.Lexical))
    assertEquals(lexical.total,(FilteredSources+AuthorizedSources).toLong); assertEquals(lexical.countScope,CountScope.ExactMatches)
  }

  /** The sources whose head is parked, where an implementation has rows a case can read. */
  protected def parkedHeads(namespace: String): Option[Set[String]]
  test("Blackbox-GoodCommunication: in a controlled store, parked heads are matched against the set after opt-in and before materialisation") {
    val f=fixture(); val policy=IndexingPolicy(true,allowOptIn=true,allowOptOut=true)
    val index=f.open(f.profile,f.candidatesPerLeg,Some(policy))
    val parkedOwner=s"${f.namespace}/parked"; val indexedOwner=s"${f.namespace}/indexed"
    def choice(value: IndexingChoice): Unit = f.backend.choose(policy,parkedOwner,value)
    val labels=Set("r:one","r:two","d:one:reader","absent")
    val parked=Map("parked-room-one" -> Set("r:one"),"parked-room-two" -> Set("r:two","other"),"parked-direct" -> Set("d:one:reader"),"parked-other-room" -> Set("r:three","d:one:other"))
    choice(IndexingChoice.Disable)
    index.unit { u =>
      parked.foreach((id,audience) => u.put(source(id,"alpha parked",audience).copy(owners=Set(parkedOwner))))
      u.put(source("indexed-room-two","alpha indexed",Set("r:two")).copy(owners=Set(indexedOwner)))
    }
    choice(IndexingChoice.Enable)
    parkedHeads(f.namespace).foreach(assertEquals(_,parked.keySet))
    val q=query(RetrievalMode.Lexical).copy(principals=Principals.of(labels))
    val page=index.unit(_.search(q,None))
    val expected=Set("parked-room-one","parked-room-two","parked-direct","indexed-room-two")
    assertEquals((page.hits.map(_.id).toSet,page.total),(expected,expected.size.toLong))
    index.unit { u =>
      page.hits.foreach(hit => assert(u.visible(q,hit),hit.id))
      assert(!u.visible(q,"parked-other-room"))
    }
  }

  test("Blackbox-GoodCommunication: a set of principals is matched against each audience before each candidate-window leg, the counts, pending and visible") {
    val f=fixture(Some(windowProfile),Window)
    val labels=Set("r:one","r:two","d:one:reader","absent")
    // Authorized by one label each, or by two; never by the other room's labels.
    def authorized(i: Int): Set[String] = i%3 match { case 0 => Set("r:one"); case 1 => Set("r:two","other"); case _ => Set("d:one:reader","r:one") }
    f.index.unit { u =>
      (0 until ForbiddenSources).foreach(i => u.put(source(s"forbidden-$i",ExcludedText,Set("r:three","d:one:other","x:one"))))
      (0 until AuthorizedSources).foreach(i => u.put(source(s"authorized-$i",if(i<NearAuthorizedSources) NearText else LexicalOnlyText,authorized(i))))
    }
    publishLeaning(f.index)
    // Projected, not yet embedded: two in scope, one outside it.
    f.index.unit(u => List("pending-one" -> Set("r:one"),"pending-two" -> Set("d:one:reader"),"pending-other" -> Set("r:three")).foreach((id,audience) => u.put(source(id,NearText,audience))))
    val q=query(RetrievalMode.Semantic).copy(principals=Principals.of(labels))
    val indexes=readers(f,q)
    List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
      indexes.foreach { index =>
        val page=index.unit(_.search(q.copy(mode=mode),Some(leaning(0.0))))
        if(mode==RetrievalMode.Lexical) {
          // The exact lexical scope includes the two unembedded heads in scope.
          assertEquals(page.hits.map(_.id).toSet,oracle.toSet++Set("pending-one","pending-two")); assertEquals(page.total,oracle.size+2L)
          assertEquals(page.pending,0L)
        } else {
          val expected=if(mode==RetrievalMode.Semantic) oracle.take(Window) else oracle
          assertEquals(page.total,expected.size.toLong); assertEquals(page.hits.map(_.id).toSet,expected.toSet)
          if(mode==RetrievalMode.Semantic) assertEquals(page.hits.map(_.id),expected)
          assertEquals(page.pending,2L)
        }
        index.unit { u => page.hits.foreach(hit => assert(u.visible(q.copy(mode=mode),hit),hit.id)) }
      }
    }
    f.index.unit { u =>
      List(RetrievalMode.Lexical,RetrievalMode.Semantic).foreach { mode =>
        assert(!u.visible(q.copy(mode=mode),"forbidden-0"))
        assert(u.visible(q.copy(mode=mode,principals=Principals.one("x:one")),"forbidden-0"))
        (0 until AuthorizedSources).foreach(i => assert(u.visible(q.copy(mode=mode),s"authorized-$i"),s"authorized-$i"))
      }
    }
  }
}
class MemoryAuthorizedCandidateTest extends AuthorizedCandidateTest with OnMemory {
  // The in-memory index has no rows a case can read beside the port.
  protected def parkedHeads(namespace: String): Option[Set[String]] = None
}
/** Beside the dual cases, what only PostgreSQL has: the adapter's default window, and a second reader of the window
  * cases, the approximate (HNSW) index, whose use the query plan shows. */
class PostgresAuthorizedCandidateTest extends AuthorizedCandidateTest with OnPostgres {
  import ControlledFixtures.*
  private val ProductionCandidatesPerLeg = 1000
  protected def parkedHeads(namespace: String): Option[Set[String]] =
    Some(PostgresBackend.tx(c => Jdbc.rows(c,"SELECT id FROM pony_retrieval_sources WHERE namespace=? AND head_parked",Jdbc.key(namespace))(r => Jdbc.unkey(r.getString(1)))).toSet)
  /** The namespace is below the exact-scan threshold; the second index ranks it through the HNSW index, which the planner
    * takes for a namespace that is most of its table (as in production) and here once sorts are discouraged. */
  override protected def readers(f: IndexFixture,probe: RetrievalQuery): List[IndexUnderTest] = {
    val approximate=new PostgresRetrieval(f.namespace,f.profile,Window,0)
    val plan=PostgresBackend.tx { c => Jdbc.exec(c,"SET LOCAL enable_sort = off"); val compiled=approximate.plan(c,probe,Some(leaning(0.0))); Jdbc.rows(c,"EXPLAIN "+compiled.sql,compiled.args*)(_.getString(1)) }
    assert(plan.exists(_.contains(s"pony_retrieval_hnsw_d$Dimensions")),plan.mkString("\n"))
    List(f.index,new IndexUnderTest(PostgresBackend.store(approximate,c => { Jdbc.exec(c,"SET LOCAL enable_sort = off"); () })))
  }

  test("Contract: the production candidate window is 1000 per leg") {
    assertEquals(CandidatePolicy.candidatesPerLeg,ProductionCandidatesPerLeg)
    assertEquals(new PostgresRetrieval("production-window",None).candidatesPerLeg,ProductionCandidatesPerLeg)
  }
}
