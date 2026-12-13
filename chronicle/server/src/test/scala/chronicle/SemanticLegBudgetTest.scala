package chronicle

import chronicle.api.*
import java.util.UUID
import ponygirls.auth.{IndexingChoice,IndexingPreferenceSql,IndexingService}
import ponygirls.retrieval.postgres.PostgresCandidatePolicy
import scala.concurrent.duration.*

/** Semantic legs whose scan budget is spent on index entries the reader may not see (spec D22). The fixture puts twice
  * `ef_search` chunks of another owner (2,000 at production's 1,000) nearest the query; a first pass injected to stop
  * after the index's first batch of `ef_search` candidates (`firstScanTuples` 1) meets only those, as production's
  * 200,000-tuple / 16 MiB pass meets ≥ 200,000 staged, in-flight or unvacuumed rows, or the rows a narrow filter
  * rejects. With 400 hidden chunks (twice 200) and the constant at 1,000 the two cases that expect a short first pass
  * found none; the fixture therefore takes its size from the constant (two hidden sessions of
  * `PostgresCandidatePolicy.efSearch` chunks each), with which the eight cases pass at 1,000 and at 200. Reader `a` sees
  * 13 sessions (230 chunks): ten of project `main` near the query and three of project `rare` far from it. */
/** The cases of the budgets of a semantic leg, on a store whose configured embedding space is registered in `form`
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R26): once for each form. */
abstract class SemanticLegBudgetCases(form: SpaceForm) extends munit.FunSuite {
  /** The database on which the suite planted its form, for its end. */
  private var formedOn=Option.empty[(Database,Config)]
  override def afterAll(): Unit = try formedOn.foreach((db,config) => PostgresAdapter.unformed(db,config,form)) finally super.afterAll()
  override val munitTimeout=2.minutes
  private val query=List(1.0,0.0,0.0)
  private val exactLimit=50
  private val budget=SemanticLegBudget(1,exactLimit,10000,64,5000,SemanticLegBudget.gatePieces,exactLimit,exactLimit)
  /** The chunks of each of the two hidden sessions: one batch of the index scan, so that the two hold twice a batch. */
  private val hiddenChunks=PostgresCandidatePolicy.efSearch
  private final case class Shared(config: Config,db: Database,archive: PostgresArchive,hidden: List[UUID],main: List[UUID],rare: List[UUID]) {
    def search(budget: SemanticLegBudget) = new PostgresSearch(db,archive,config,budget)
    def archiveIndex(budget: SemanticLegBudget) = new PostgresArchiveIndex(db,archive,config,budget)
  }
  /** A unit vector at angle `theta` from the query, turned by `turn` around it. */
  private def vector(theta: Double,turn: Double): List[Double] = List(math.cos(theta),math.sin(theta)*math.cos(turn),math.sin(theta)*math.sin(turn))
  private lazy val shared: Shared = {
    if(!sys.env.contains("CHRONICLE_TEST_JDBC")) { Check(!sys.env.contains("CHRONICLE_REQUIRE_POSTGRES"),"test","PostgreSQL required"); assume(false,"PostgreSQL explicitly skipped: use scripts/test-postgres.sh") }
    val config=Fixtures.config(); val db=new Database(config,IndexProfileCatalog.current(config)); db.initialize()
    db.transaction { c =>
      Sql.exec(c,"TRUNCATE ch_sources,ch_revisions,ch_ingest_receipts,ch_jobs,ch_generations,ch_chunks,ch_groups,ch_invites,ch_members CASCADE")
      Sql.exec(c,"UPDATE ch_owner_targets SET profile=?,epoch=0",config.profile)
      PostgresAdapter.unregistered(c,config)
    }
    PostgresAdapter.formed(db,config,form); formedOn=Some((db,config))
    val archive=new PostgresArchive(db,config)
    var ordinal=0
    def publish(owner: String,project: String,vectors: List[List[Double]]): UUID = {
      val base=Fixtures.snapshot()
      val messages=vectors.indices.toList.map(i => Message(s"m$i",None,"user",s"needle $project chunk $ordinal-$i",None,i))
      val raw=messages.map(value => Wire.encode(Message.codecJson,value).noSpaces).mkString("","\n","\n")
      val request=base.copy(source=base.source.copy(producerSessionId=s"session-$ordinal"),metadata=base.metadata.copy(project=Some(project),tags=Nil),
        messages=messages,files=List(RawFile("source.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
      ordinal+=1
      val receipt=archive.ingest(owner,request)
      val claim=archive.claim(Set(config.profile),ClaimScope.Owner(owner),300).get
      val chunks=messages.zip(vectors).map((message,v) => IndexedChunk(Fragments.split(List(message)).head.copy(sessionId=receipt.sessionId),v))
      assert(archive.publish(claim,chunks))
      receipt.sessionId
    }
    // The hidden chunks lie between 0.002 and 0.252 from the query, nearer than every chunk of reader `a`.
    val hidden=(0 until 2).toList.map(s => publish("c","hidden",(0 until hiddenChunks).toList.map(i => vector(0.002+0.25*(s*hiddenChunks+i)/(2*hiddenChunks),i*2.399))))
    val main=(0 until 10).toList.map(s => publish("a","main",(0 until 20).toList.map(i => vector(0.3+0.001*(s*20+i),i*2.399))))
    val rare=(0 until 3).toList.map(s => publish("a","rare",(0 until 10).toList.map(i => vector(1.0+0.01*(s*10+i),i*2.399))))
    db.transaction(c => Sql.exec(c,"ANALYZE"))
    Shared(config,db,archive,hidden,main,rare)
  }
  private def semantic(mode: SearchMode,project: Option[String]) = SearchQuery("needle",mode,SearchFilter(project,None,None,None,Nil),20,0)
  private def archiveQuery(expression: String,limit: Int) = ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,limit,true)
  private def archiveSearch(index: PostgresArchiveIndex,expression: String): ArchiveSearchResult = {
    val q=archiveQuery(expression,ArchiveSearchPolicy.maximumPageSize); val parsed=ArchiveExpression.parse(q.expression)
    index.sourceSearch("a",q,parsed,SearchTexts.of(q,parsed).map(ArchiveVector(_,query)),ReadBudget.unrestricted)
  }
  private def archiveBrowse(index: PostgresArchiveIndex,expression: String): ArchiveResult = {
    val q=archiveQuery(expression,100); val parsed=ArchiveExpression.parse(q.expression)
    index.browse("a",q,parsed,parsed.textOperands.map(ArchiveVector(_,query)))
  }
  private def unavailable(body: => Any): Unit = {
    val error=intercept[DomainError](body)
    assertEquals((error.code,error.detail),("unavailable",SemanticLeg.incompleteDetail))
  }

  test("Blackbox-GoodCommunication: a semantic leg whose scan budget the reader's invisible rows spend is completed, through the index or exactly") {
    val s=shared; val search=s.search(budget); val oracle=s.search(SemanticLegBudget.production)
    // Every visible chunk (230) is more than the exact limit: the second pass scans the index under its larger budget.
    val expected=oracle.searchLegacy("a",semantic(SearchMode.Semantic,None),Some(query))
    assertEquals(expected.hits.map(_.session.id).toSet,(s.main++s.rare).toSet)
    val found=search.search("a",semantic(SearchMode.Semantic,None),Some(query))
    assertEquals((found.total,found.hits.map(_.session.id)),(13,expected.hits.map(_.session.id)))
    assertEquals(search.search("a",semantic(SearchMode.Hybrid,None),Some(query)).hits.map(_.session.id).toSet,(s.main++s.rare).toSet)
    // A narrow filter (30 chunks, within the exact limit) is ranked by an exact scan of its visible set.
    val filtered=search.search("a",semantic(SearchMode.Semantic,Some("rare")),Some(query))
    assertEquals((filtered.total,filtered.hits.map(_.session.id)),(3,oracle.searchLegacy("a",semantic(SearchMode.Semantic,Some("rare")),Some(query)).hits.map(_.session.id)))
    val archive=s.archiveIndex(budget)
    val page=archiveSearch(archive,"mode:semantic needle")
    assertEquals((page.page.total,page.page.rows.size),(13L,10))
    assertEquals(archiveBrowse(archive,"mode:semantic needle").rows.map(_.head.id).toSet,(s.main++s.rare).toSet)
    assertEquals(archiveSearch(archive,"project:rare mode:semantic needle").page.rows.map(_.head.id).toSet,s.rare.toSet)
    assertEquals(archiveBrowse(archive,"project:rare needle").rows.map(_.head.id).toSet,s.rare.toSet)
  }

  test("Blackbox-GoodCommunication: a leg the second pass cannot complete fails unavailable, hybrid included, never a partial window") {
    val s=shared; val exhausted=budget.copy(secondScanTuples=budget.firstScanTuples)
    unavailable(s.search(exhausted).search("a",semantic(SearchMode.Semantic,None),Some(query)))
    unavailable(s.search(exhausted).search("a",semantic(SearchMode.Hybrid,None),Some(query)))
    unavailable(archiveSearch(s.archiveIndex(exhausted),"mode:semantic needle"))
    unavailable(archiveBrowse(s.archiveIndex(exhausted),"needle"))
    // The filtered leg is still exact: within the exact limit no index budget applies.
    assertEquals(s.search(exhausted).search("a",semantic(SearchMode.Semantic,Some("rare")),Some(query)).total,3)
    // So is an Archive term's under a restriction: the count that routes it is of the sessions the restriction admits.
    assertEquals(archiveBrowse(s.archiveIndex(exhausted),"project:rare needle").rows.map(_.head.id).toSet,s.rare.toSet)
  }

  test("Blackbox-GoodCommunication: under a scope a semantic leg depends on no vector scan and no budget: where the unscoped and the filtered search fail unavailable, a scope answers, semantic and hybrid") {
    val s=shared; val index=s.search(SemanticLegBudget(1,0,1,64,5000,SemanticLegBudget.gatePieces,0,0))
    // No exact fallback and no wider pass: a leg that the first scan does not fill fails, the narrow filter's too.
    unavailable(index.search("a",semantic(SearchMode.Semantic,None),Some(query)))
    unavailable(index.search("a",semantic(SearchMode.Semantic,Some("rare")),Some(query)))
    List(SearchMode.Semantic,SearchMode.Hybrid).foreach { mode =>
      val one=index.search("a",semantic(mode,None),SessionScope(List(s.rare.head),Nil),Some(query),ReadBudget.unrestricted)
      assertEquals((one.hits.map(_.session.id),one.total,one.countScope),(List(s.rare.head),1,SearchCountScope.CandidateWindow),mode.toString)
      val every=index.search("a",semantic(mode,None),SessionScope(s.rare++s.main,Nil),Some(query),ReadBudget.unrestricted)
      assertEquals((every.hits.map(_.session.id).toSet,every.total),((s.rare++s.main).toSet,13),mode.toString)
      val filtered=index.search("a",semantic(mode,Some("rare")),SessionScope(s.rare++s.main,Nil),Some(query),ReadBudget.unrestricted)
      assertEquals((filtered.hits.map(_.session.id).toSet,filtered.total),(s.rare.toSet,3),mode.toString)
    }
  }

  test("Blackbox-GoodCommunication: disabled nearest rows do not count toward Search or Archive exact fallback budgets") {
    val s=shared
    val group=UUID.randomUUID()
    def preference(choice: IndexingChoice): Unit = s.db.transaction { c =>
      IndexingPreferenceSql.store(c,IndexingService.Chronicle,s.config.indexingPolicy).setChoice("c",choice)
      ()
    }
    val exhausted=budget.copy(exactScanChunks=250,secondScanTuples=budget.firstScanTuples)
    val expected=(s.main++s.rare).toSet
    s.db.transaction { c =>
      Sql.exec(c,"INSERT INTO ch_groups VALUES(?,'a','synthetic exact budget')",group)
      Sql.exec(c,"INSERT INTO ch_members VALUES(?,'a'),(?,'c')",group,group)
    }
    try {
      val enabled=s.search(SemanticLegBudget.production)
      // While the grant is active reader `a` sees the two hidden sessions beside its own 13. The adapter's exact search
      // ranks every piece of the visible sessions, without a window and without the vector index, so the 15 do not
      // depend on which rows an approximate index returns.
      val visible=enabled.searchLegacy("a",semantic(SearchMode.Semantic,None),Some(query))
      assertEquals((visible.total,visible.hits.map(_.session.id).toSet),(15,s.hidden.toSet++expected))
      // The hidden rows are the nearest of the production search: its first hit is the session of the nearest piece.
      // Nothing more is asserted of it. How many sessions its window holds depends on whether the hidden chunks fill
      // the window (at production's values the first hidden session's alone do, and ranked exactly the window is that
      // one session) and, where they fill it, on which of them an approximate index returns.
      assertEquals(enabled.search("a",semantic(SearchMode.Semantic,None),Some(query)).hits.headOption.map(_.session.id),Some(s.hidden.head))
      preference(IndexingChoice.Disable)
      val result=s.search(exhausted).search("a",semantic(SearchMode.Semantic,None),Some(query))
      assertEquals((result.total,result.hits.map(_.session.id).toSet),(13,expected))
      assertEquals(archiveBrowse(s.archiveIndex(exhausted),"mode:semantic needle").rows.map(_.head.id).toSet,expected)
      val evidence=archiveSearch(s.archiveIndex(exhausted),"mode:semantic needle")
      assertEquals(evidence.page.total,13L)
      assert(evidence.evidence.forall(e => expected(e.sessionId) && e.matches.exists(_.kind==ArchiveMatchKind.Semantic)))
    } finally {
      preference(IndexingChoice.Inherit)
      s.db.transaction { c => Sql.exec(c,"DELETE FROM ch_members WHERE group_id=?",group); Sql.exec(c,"DELETE FROM ch_groups WHERE id=?",group) }
    }
  }

  test("Effectual-GoodCommunication: the second pass ends at its deadline in a savepoint, leaves the transaction usable and restores the settings") {
    val s=shared; val deadline=budget.copy(secondPassMillis=100)
    s.db.transaction { c =>
      SemanticLeg.configure(c,SemanticLegBudget.production)
      Sql.exec(c,"SET LOCAL statement_timeout = '7s'")
      def leg(passes: Map[Unit,LegPass]): Long = if(passes.isEmpty) 0L else Sql.one(c,"SELECT 1 FROM pg_sleep(1)")(_.getLong(1)).get
      unavailable(SemanticLeg.complete(c,deadline,List(()))(leg)(rows => Map(() -> rows))((_,_) => SemanticLeg.visibleCap(deadline).toLong))
      def completed(passes: Map[Unit,LegPass]): Long = if(passes.isEmpty) 0L else SearchPolicy.candidatesPerLeg.toLong
      assertEquals(SemanticLeg.complete(c,deadline,List(()))(completed)(rows => Map(() -> rows))((_,_) => SemanticLeg.visibleCap(deadline).toLong),SearchPolicy.candidatesPerLeg.toLong)
      assertEquals(Sql.one(c,"SELECT current_setting('statement_timeout'),current_setting('hnsw.max_scan_tuples')")(r => (r.getString(1),r.getString(2))),Some(("7s",PostgresCandidatePolicy.maxScanTuples.toString)))
    }
  }

  test("Effectual-GoodCommunication: a scope's exact ranking that the statement deadline ends is unavailable with its own words, never a partial window; one that ends in time is returned") {
    val s=shared
    val refused=intercept[DomainError](s.db.transaction { c =>
      Sql.exec(c,"SET LOCAL statement_timeout = '100ms'")
      SemanticLeg.scoped(Sql.one(c,"SELECT 1 FROM pg_sleep(1)")(_.getLong(1)).get)
    })
    assertEquals((refused.code,refused.detail),("unavailable",SemanticLeg.scopeDeadlineDetail))
    assertEquals(s.db.transaction(c => SemanticLeg.scoped(Sql.one(c,"SELECT 7")(_.getLong(1)).get)),7L)
    // Any other failure of the ranking stays what it is.
    assertEquals(intercept[DomainError](SemanticLeg.scoped(throw DomainError("projection","other"))).code,"projection")
  }

  test("Blackbox-GoodCommunication: every leg of the second execution is checked, also one that was full in the first") {
    // Two Archive operands: the second is short and run again; the rerun repeats every operand, and the first, full
    // before, comes back short (entries published between the executions): the request fails, never partial membership.
    val s=shared; val full=SearchPolicy.candidatesPerLeg.toLong
    s.db.transaction { c =>
      SemanticLeg.configure(c,SemanticLegBudget.production)
      def legs(passes: Map[Int,LegPass]): Map[Int,Long] = if(passes.isEmpty) Map(0 -> full,1 -> 0L) else Map(0 -> 0L,1 -> full)
      unavailable(SemanticLeg.complete(c,budget,List(0,1))(legs)(identity)((_,_) => SemanticLeg.visibleCap(budget).toLong))
    }
  }

  test("unit MF (the medium filter): a leg that the second pass cannot complete is counted once more and ranked exactly where its visible set is within the completion's bound, where it failed unavailable: Search by meaning and hybrid, without a filter and under one, the Archive's search and its list; the sessions are the exact search's") {
    // Both passes end after one batch, which holds the other owner's rows alone; the exact bound (50) is below the
    // reader's 230 chunks and below the 200 of the project `main`.
    val s=shared; val starved=SemanticLegBudget.production.copy(firstScanTuples=1,secondScanTuples=1,exactScanChunks=exactLimit)
    val search=s.search(starved); val oracle=s.search(SemanticLegBudget.production)
    for(project <- List(None,Some("main"))) {
      val expected=oracle.searchLegacy("a",semantic(SearchMode.Semantic,project),Some(query))
      assertEquals(expected.hits.map(_.session.id).toSet,if(project.isEmpty) (s.main++s.rare).toSet else s.main.toSet,project.toString)
      val found=search.search("a",semantic(SearchMode.Semantic,project),Some(query))
      assertEquals((found.total,found.hits.map(_.session.id)),(expected.total,expected.hits.map(_.session.id)),project.toString)
      assertEquals(search.search("a",semantic(SearchMode.Hybrid,project),Some(query)).hits.map(_.session.id).toSet,expected.hits.map(_.session.id).toSet,project.toString)
    }
    val archive=s.archiveIndex(starved)
    val page=archiveSearch(archive,"mode:semantic needle")
    assertEquals((page.page.total,page.page.rows.size),(13L,10))
    assertEquals(archiveBrowse(archive,"mode:semantic needle").rows.map(_.head.id).toSet,(s.main++s.rare).toSet)
    assertEquals(archiveSearch(archive,"project:main mode:semantic needle").page.rows.map(_.head.id).toSet,s.main.toSet)
    assertEquals(archiveBrowse(archive,"project:main needle").rows.map(_.head.id).toSet,s.main.toSet)
  }

  test("unit MF (the medium filter): a second pass that its deadline ends is followed by the exact ranking, which runs under the transaction's own statement timeout and scan settings; they are the transaction's afterwards") {
    val s=shared; val ended=SemanticLegBudget.production.copy(firstScanTuples=1,exactScanChunks=exactLimit,secondPassMillis=100)
    s.db.transaction { c =>
      SemanticLeg.configure(c,SemanticLegBudget.production)
      Sql.exec(c,"SET LOCAL statement_timeout = '7s'")
      def settings: (String,String,String) = Sql.one(c,"SELECT current_setting('statement_timeout'),current_setting('hnsw.max_scan_tuples'),current_setting('hnsw.scan_mem_multiplier')")(r => (r.getString(1),r.getString(2),r.getString(3))).get
      val own=settings
      assertEquals(own,("7s",PostgresCandidatePolicy.maxScanTuples.toString,PostgresCandidatePolicy.scanMemoryMultiplier.toString))
      var under=List.empty[(LegPass,(String,String,String))]
      // The first pass returns nothing; the pass through the index under the second pass's budget outlasts its
      // deadline; the exact pass fills the window.
      def leg(passes: Map[Unit,LegPass]): Long = passes.get(()) match {
        case None => 0L
        case Some(pass) =>
          under:+=(pass -> settings)
          if(pass==LegPass.Index) Sql.one(c,"SELECT 1 FROM pg_sleep(1)")(_.getLong(1)).get else SearchPolicy.candidatesPerLeg.toLong
      }
      // A visible set above the exact bound and within the completion's.
      assertEquals(SemanticLeg.complete(c,ended,List(()))(leg)(rows => Map(() -> rows))((_,_) => SemanticLeg.visibleCap(ended).toLong),SearchPolicy.candidatesPerLeg.toLong)
      assertEquals(under,List(LegPass.Index -> ("100ms",ended.secondScanTuples.toString,ended.secondScanMemoryMultiplier.toString),LegPass.Exact -> own))
      assertEquals(settings,own)
    }
  }

  test("unit MF (the medium filter): every leg of the third execution is checked, also one that was full in the two before") {
    // Two Archive operands: the second is short after the first pass and after the second; the third execution ranks
    // it exactly and repeats every operand, and the first, full before, comes back short: the request fails.
    val s=shared; val full=SearchPolicy.candidatesPerLeg.toLong
    val starved=SemanticLegBudget.production.copy(firstScanTuples=1,exactScanChunks=exactLimit)
    s.db.transaction { c =>
      SemanticLeg.configure(c,SemanticLegBudget.production)
      var executions=List.empty[Map[Int,LegPass]]
      def legs(passes: Map[Int,LegPass]): Map[Int,Long] = { executions:+=passes; if(passes.get(1).contains(LegPass.Exact)) Map(0 -> 0L,1 -> full) else Map(0 -> full,1 -> 0L) }
      unavailable(SemanticLeg.complete(c,starved,List(0,1))(legs)(identity)((_,_) => SemanticLeg.visibleCap(starved).toLong))
      assertEquals(executions,List(Map.empty[Int,LegPass],Map(1 -> LegPass.Index),Map(1 -> LegPass.Exact)))
    }
  }

  test("unit MF (the medium filter): the count that follows a second pass is taken once, past the completion's bound, and decides: a set of the bound's pieces is ranked exactly in a third execution, a set of one piece more is refused after that count, and under a completion's bound of no more than the exact bound nothing is counted again; nothing follows an exact ranking that came back short, alone or beside a leg that was walked; a leg that was ranked exactly beside a walked one is ranked exactly again in the third execution and is not counted again") {
    val s=shared; val full=SearchPolicy.candidatesPerLeg.toLong
    val starved=SemanticLegBudget.production.copy(firstScanTuples=1,exactScanChunks=exactLimit,completedScanChunks=2000)
    val (first,second)=(SemanticLeg.visibleCap(starved),SemanticLeg.visibleCap(starved.completedScanChunks))
    assertEquals((first,second),(SearchPolicy.candidatesPerLeg+1,2001))
    val refused=Left(("unavailable",SemanticLeg.incompleteDetail))
    /** What `complete` makes of legs with the visible sets `sizes`, of which no walk returns a row and an exact
      * ranking `ranked(leg)` rows: its answer or its refusal, the passes of each execution, and each count's leg
      * and cap. */
    def made(budget: SemanticLegBudget,sizes: Map[Int,Long])(ranked: Int => Long): (Either[(String,String),Map[Int,Long]],List[Map[Int,LegPass]],List[(Int,Int)]) = s.db.transaction { c =>
      SemanticLeg.configure(c,SemanticLegBudget.production)
      var executions=List.empty[Map[Int,LegPass]]
      var counts=List.empty[(Int,Int)]
      val legs=sizes.keys.toList.sorted
      def execute(passes: Map[Int,LegPass]): Map[Int,Long] = { executions:+=passes; legs.map(leg => leg -> (if(passes.get(leg).contains(LegPass.Exact)) ranked(leg) else 0L)).toMap }
      def visible(leg: Int,cap: Int): Long = { counts:+=(leg -> cap); math.min(sizes(leg),cap.toLong) }
      val answer=try Right(SemanticLeg.complete(c,budget,legs)(execute)(identity)(visible)) catch { case error: DomainError => Left((error.code,error.detail)) }
      (answer,executions,counts)
    }
    val walked=List(Map.empty[Int,LegPass],Map(0 -> LegPass.Index))
    // One leg, above the exact bound of 50 pieces: at the completion's bound of 2,000, one piece above it, and
    // under a completion's bound that is the exact bound or below it.
    assertEquals(made(starved,Map(0 -> 2000L))(_ => full),(Right(Map(0 -> full)),walked:+Map(0 -> LegPass.Exact),List(0 -> first,0 -> second)))
    assertEquals(made(starved,Map(0 -> 2001L))(_ => full),(refused,walked,List(0 -> first,0 -> second)))
    for(bound <- List(exactLimit,0)) assertEquals(made(starved.copy(completedScanChunks=bound),Map(0 -> 2000L))(_ => full),(refused,walked,List(0 -> first)),s"a completion's bound of $bound")
    // A set of 30 pieces, within the exact bound, of which the exact ranking returns 10: alone, and beside a leg
    // that is walked and stays short.
    assertEquals(made(starved,Map(0 -> 30L))(_ => 10L),(refused,List(Map.empty[Int,LegPass],Map(0 -> LegPass.Exact)),List(0 -> first)))
    assertEquals(made(starved,Map(0 -> 30L,1 -> 2000L))(leg => if(leg==0) 10L else full),(refused,List(Map.empty[Int,LegPass],Map(0 -> LegPass.Exact,1 -> LegPass.Index)),List(0 -> first,1 -> first)))
    // The same two legs where the exact ranking returns the set's 30 pieces: the walked leg alone is counted again,
    // and the third execution ranks both exactly.
    assertEquals(made(starved,Map(0 -> 30L,1 -> 2000L))(leg => if(leg==0) 30L else full),
      (Right(Map(0 -> 30L,1 -> full)),List(Map.empty[Int,LegPass],Map(0 -> LegPass.Exact,1 -> LegPass.Index),Map(0 -> LegPass.Exact,1 -> LegPass.Exact)),List(0 -> first,1 -> first,1 -> second)))
  }

  test("unit LC (the list counts first): the legs of one set that was counted before their first execution: a set of the exact bound's pieces is ranked exactly, every leg in one execution, and nothing is counted again; a set of one piece more goes through the index first, and is the answer where every leg is full; an exact execution that is short in one leg refuses the request and nothing follows it; above the bound a leg that the walk left short is walked again beside the others, the set is counted once more, up to one piece past the completion's bound, and the third execution ranks exactly the leg that was short and no other") {
    val s=shared; val full=SearchPolicy.candidatesPerLeg.toLong
    val starved=SemanticLegBudget.production.copy(firstScanTuples=1,exactScanChunks=exactLimit,completedScanChunks=2000)
    val refused=Left(("unavailable",SemanticLeg.incompleteDetail))
    /** What `counted` makes of the legs 0 and 1 of one set of `visible` pieces, read against the budget's exact
      * bound, where a walk returns `walked(leg)` rows of a leg and an exact ranking `ranked(leg)`: its answer or
      * its refusal, the passes of each execution, and the cap of each count that it asked for. */
    def made(visible: Long)(walked: Int => Long,ranked: Int => Long): (Either[(String,String),Map[Int,Long]],List[Map[Int,LegPass]],List[Int]) = s.db.transaction { c =>
      SemanticLeg.configure(c,SemanticLegBudget.production)
      var executions=List.empty[Map[Int,LegPass]]
      var counts=List.empty[Int]
      val legs=List(0,1)
      def execute(passes: Map[Int,LegPass]): Map[Int,Long] = { executions:+=passes; legs.map(leg => leg -> (if(passes.get(leg).contains(LegPass.Exact)) ranked(leg) else walked(leg))).toMap }
      def recount(cap: Int): Long = { counts:+=cap; math.min(visible,cap.toLong) }
      val answer=try Right(SemanticLeg.counted(c,starved,legs,visible,starved.exactScanChunks,SemanticLeg.unrankedDetail)(recount)(execute)(identity)) catch { case error: DomainError => Left((error.code,error.detail)) }
      (answer,executions,counts)
    }
    val both=Map(0 -> LegPass.Exact,1 -> LegPass.Exact)
    val bound=exactLimit.toLong
    // A set of the bound's pieces: one execution, both legs exact, though a walk would return nothing.
    assertEquals(made(bound)(_ => 0L,_ => bound),(Right(Map(0 -> bound,1 -> bound)),List(both),Nil))
    // One piece more: through the index, and nothing else where both legs hold the set.
    assertEquals(made(bound+1)(_ => bound+1,_ => 0L),(Right(Map(0 -> (bound+1),1 -> (bound+1))),List(Map.empty[Int,LegPass]),Nil))
    // A set within the bound of which the exact ranking returns one piece less in one leg: refused, after that
    // one execution, with the detail that the caller states for a ranking without a scan (here the Archive's); a
    // refusal after a walk, below, has the detail of a scan that ended early.
    assertEquals(made(30L)(_ => full,leg => if(leg==0) 30L else 29L),(Left(("unavailable",SemanticLeg.unrankedDetail)),List(both),Nil))
    // A set at the completion's bound of 2,000 pieces, above the exact bound: the first leg's walk is full and the
    // second's returns nothing, in both passes; the set is counted once more, past the completion's bound, and
    // the third execution ranks the second leg exactly and sends the first through the index again.
    assertEquals(made(2000L)(leg => if(leg==0) full else 0L,_ => full),
      (Right(Map(0 -> full,1 -> full)),List(Map.empty[Int,LegPass],Map(1 -> LegPass.Index),Map(1 -> LegPass.Exact)),List(SemanticLeg.visibleCap(starved.completedScanChunks))))
    // One piece above the completion's bound: refused after that count, and nothing is ranked exactly.
    assertEquals(made(2001L)(leg => if(leg==0) full else 0L,_ => full),(refused,List(Map.empty[Int,LegPass],Map(1 -> LegPass.Index)),List(SemanticLeg.visibleCap(starved.completedScanChunks))))
  }

  test("unit LC (the list counts first), on main: a first execution that leaves no leg short is the read's only execution of its statement: where every leg has a full window nothing is sent after it, no count and no second pass; where a leg gave fewer rows than a window, that leg alone is counted, once, and where it holds the whole of its visible set nothing is executed after the count, neither with the leg exact nor through the index again; one leg, as a search of either door and a list of one term pass it, in the semantic mode and in the hybrid mode alike, and two legs, as a list of two terms passes them") {
    val s=shared; val full=SearchPolicy.candidatesPerLeg.toLong
    // The production's budget, and one whose exact bound is below a window: under it a leg that holds more pieces
    // than that bound would go through the index a second time, were it run again, and not be ranked exactly.
    val narrow=SemanticLegBudget.production.copy(exactScanChunks=exactLimit)
    /** What `complete` makes, under `limits`, of legs whose first execution returns `walked(leg)` rows and whose
      * visible sets are `sizes`: its answer, the passes of each execution, and each count's leg and cap. An
      * execution after the first would return the same rows. The function knows no mode and no stored form: a
      * semantic and a hybrid read pass it the same legs, since the word query of a hybrid read is no leg of it. */
    def made(limits: SemanticLegBudget,walked: Map[Int,Long],sizes: Map[Int,Long]): (Map[Int,Long],List[Map[Int,LegPass]],List[(Int,Int)]) = s.db.transaction { c =>
      SemanticLeg.configure(c,SemanticLegBudget.production)
      var executions=List.empty[Map[Int,LegPass]]
      var counts=List.empty[(Int,Int)]
      def execute(passes: Map[Int,LegPass]): Map[Int,Long] = { executions:+=passes; walked }
      def visible(leg: Int,cap: Int): Long = { counts:+=(leg -> cap); math.min(sizes(leg),cap.toLong) }
      (SemanticLeg.complete(c,limits,walked.keys.toList.sorted)(execute)(identity)(visible),executions,counts)
    }
    val once=List(Map.empty[Int,LegPass])
    for((limits,label) <- List(SemanticLegBudget.production -> "the production's budget",narrow -> s"an exact bound of $exactLimit pieces")) {
      val cap=SemanticLeg.visibleCap(limits)
      // Every leg has a full window: the one execution, and no count, whatever the legs' sets hold beyond it.
      for(legs <- List(List(0),List(0,1))) {
        val walked=legs.map(_ -> full).toMap
        assertEquals(made(limits,walked,legs.map(_ -> 10*full).toMap),(walked,once,Nil),s"$label: ${legs.size} leg(s), each with a full window")
      }
      // A leg with fewer rows than a window, which are the whole of its visible set: no piece, one piece, more
      // pieces than the narrow exact bound, one less than a window. The leg is counted once, to the cap of the
      // exact bound, and nothing is executed after the count. Beside a leg with a full window, which is not
      // counted; and beside a second leg that holds its set as well, where each is counted once.
      for(size <- List(0L,1L,exactLimit+250L,full-1)) {
        assertEquals(made(limits,Map(0 -> size),Map(0 -> size)),(Map(0 -> size),once,List(0 -> cap)),s"$label: one leg that holds its $size visible pieces")
        assertEquals(made(limits,Map(0 -> full,1 -> size),Map(0 -> 10*full,1 -> size)),(Map(0 -> full,1 -> size),once,List(1 -> cap)),s"$label: a leg with a full window and one that holds its $size visible pieces")
        assertEquals(made(limits,Map(0 -> size,1 -> size),Map(0 -> size,1 -> size)),(Map(0 -> size,1 -> size),once,List(0 -> cap,1 -> cap)),s"$label: two legs that hold their $size visible pieces each")
      }
    }
  }

  test("Effectual-GoodCommunication: production semantic leg budgets") {
    assertEquals(SemanticLegBudget.production.secondPassMillis,5000)
    assertEquals((SemanticLegBudget.production.firstScanTuples,SemanticLegBudget.production.gatedScanChunks),(PostgresCandidatePolicy.maxScanTuples,PostgresCandidatePolicy.exactScanChunks))
  }
}
class SemanticLegBudgetTest extends SemanticLegBudgetCases(SpaceForm.Text)
class SemanticLegBudgetPieceTest extends SemanticLegBudgetCases(SpaceForm.Piece)
