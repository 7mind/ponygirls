package chronicle
import chronicle.api.*
import java.sql.Connection
import java.util.UUID
import scala.util.Using
import scala.concurrent.duration.*

/** The search statements over an indexed corpus, on a space of the form `form`
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R26). The corpus is written by SQL of the
  * suite's own with a vector in each chunk's row, and moved to where the form stores it (PostgresAdapter.settled).
  * On the form `text` each piece has a text of its own, so that each is an entry of the space's index, as each
  * search row is one of the index of a `piece` space: a corpus of two texts would be six entries there. What a case
  * reads of a plan or of a stored vector it reads by the form ([[hnsw]], [[exactScore]]). */
abstract class IndexedSearchCases(form: SpaceForm) extends munit.FunSuite {
  override val munitTimeout=2.minutes
  private val corpusSize=12000
  private val testDimensions=32
  private val resultSize=20
  private val minimumRecall=0.95
  private val prepareExecutions=9
  private val highDimensionCorpusSize=2048
  private def vector(seed: Int,dimensions: Int): List[Double] = (1 to dimensions).map(d => math.sin(seed*d*0.031)+math.cos(seed*d*0.017)).toList
  private case class CorpusKey(dimensions: Int,size: Int)
  private case class SearchDatabase(config: Config,db: Database,archive: PostgresArchive,index: PostgresSearch)
  private case class SeededCorpus(key: CorpusKey,database: SearchDatabase,members: List[(UUID,String)])
  // Serial suites own the shared database; only memberships may change between same-key cases.
  private var seededCorpus=Option.empty[SeededCorpus]
  private def clear(db: Database): Unit = db.transaction(c => Sql.exec(c,"TRUNCATE ch_sources,ch_revisions,ch_ingest_receipts,ch_jobs,ch_generations,ch_chunks,ch_groups,ch_invites,ch_members,ponygirls_account_tokens,ponygirls_account_sessions,ch_mutations CASCADE"))
  private def clearCorpus(): Unit = {
    val previous=seededCorpus; seededCorpus=None
    previous.foreach(corpus => unseeded(corpus.database))
  }
  private def unseeded(database: SearchDatabase): Unit = { clear(database.db); PostgresAdapter.unformed(database.db,database.config,form) }
  /** The vector index that a leg of the corpus's space scans: of the form `piece` the one over the search rows of
    * the space's dimensions, of the form `text` the space's own. */
  private def hnsw(db: Database,config: Config): String = PostgresAdapter.stored(db,config) match { case StoredVector.Piece => StoredVector.Piece.index(config.embedding.dimensions); case text: StoredVector.Text => text.index }
  /** The cosine similarity of the stored vector of the chunk `id` and `asked`, computed by PostgreSQL where the
    * form keeps the vector: of the form `piece` from the chunk's row and the query's vector as it is given; of the
    * form `text` from the vector that the chunk's reference names and the query's vector as the form converts it
    * (SV.R15). */
  private def exactScore(db: Database,config: Config,asked: List[Double],id: UUID): Double = db.transaction { c =>
    PostgresAdapter.stored(db,config) match {
      case StoredVector.Piece => Sql.one(c,"SELECT 1.0-(embedding <=> ?::vector) FROM ch_chunks WHERE id=?",asked.mkString("[",",","]"),id)(_.getDouble(1)).get
      case text: StoredVector.Text => Sql.one(c,s"SELECT 1.0-(${text.distance("v.embedding")}) FROM ch_chunks ch${text.referred("ch.id")} WHERE ch.id=?",PostgresSearch.queryVector(text,asked,config),id)(_.getDouble(1)).get
    }
  }
  override def afterAll(): Unit = try clearCorpus() finally super.afterAll()
  private def openDatabase(dimensions: Int): SearchDatabase = {
    if(!sys.env.contains("CHRONICLE_TEST_JDBC")) { Check(!sys.env.contains("CHRONICLE_REQUIRE_POSTGRES"),"test","PostgreSQL required"); assume(false,"PostgreSQL explicitly skipped: use scripts/test-postgres.sh") }
    val original=Fixtures.config(); val config=original.copy(embedding=original.embedding.copy(dimensions=dimensions))
    val db=new Database(config,IndexProfileCatalog.current(config)); db.initialize()
    db.transaction { c =>
      Sql.exec(c,"TRUNCATE ch_sources,ch_revisions,ch_ingest_receipts,ch_jobs,ch_generations,ch_chunks,ch_groups,ch_invites,ch_members,ponygirls_account_tokens,ponygirls_account_sessions,ch_mutations CASCADE")
      Sql.exec(c,"UPDATE ch_owner_targets SET profile=?,epoch=0",config.profile)
      PostgresAdapter.unregistered(c,config)
    }
    PostgresAdapter.formed(db,config,form)
    val archive=new PostgresArchive(db,config)
    SearchDatabase(config,db,archive,new PostgresSearch(db,archive,config))
  }
  private def members(db: Database): List[(UUID,String)] = db.transaction(c => Sql.rows(c,"SELECT group_id,user_id FROM ch_members ORDER BY group_id,user_id")(r => (r.getObject(1,classOf[UUID]),r.getString(2))))
  private def assertCorpus(corpus: SeededCorpus): Unit = corpus.database.db.transaction { c =>
    List("ch_sources","ch_revisions","ch_generations","ch_chunks","ch_search_chunks","ch_revision_info","ch_messages").foreach { table =>
      assertEquals(Sql.one(c,s"SELECT count(*) FROM $table")(_.getInt(1)),Some(corpus.key.size),table)
    }
    val vectors=PostgresAdapter.stored(corpus.database.db,corpus.database.config) match {
      case StoredVector.Piece => "SELECT count(*) FROM ch_search_chunks WHERE vector_dims(embedding)=?"
      case text: StoredVector.Text => s"SELECT count(*) FROM ch_search_chunks sc${text.referred("sc.id")} WHERE sc.embedding IS NULL AND vector_dims(v.embedding)=?"
    }
    assertEquals(Sql.one(c,vectors,corpus.key.dimensions)(_.getInt(1)),Some(corpus.key.size))
    assertEquals(Sql.one(c,"SELECT count(*) FROM ch_revision_info WHERE lexical_version=?",ArchiveProjection.lexicalVersion)(_.getInt(1)),Some(corpus.key.size))
    assertEquals(Sql.rows(c,"SELECT version FROM ch_schema_migrations WHERE version IN(2,6) ORDER BY version")(_.getInt(1)),List(2,6))
    assertEquals(Sql.one(c,"SELECT count(*) FROM ch_revision_info i JOIN ch_revisions r USING(session_id,revision) WHERE (i.metadata,i.source,i.completion,i.redacted,i.message_count) IS DISTINCT FROM (r.snapshot->'metadata',r.snapshot->'source',r.snapshot->>'completion',(r.snapshot->>'redacted')::boolean,jsonb_array_length(r.snapshot->'messages'))")(_.getInt(1)),Some(0))
    assertEquals(Sql.one(c,"SELECT count(*) FROM ch_messages m JOIN ch_revisions r USING(session_id,revision) WHERE m.value IS DISTINCT FROM r.snapshot->'messages'->m.position")(_.getInt(1)),Some(0))
    assertEquals(Sql.one(c,"SELECT count(*) FROM ch_search_chunks sc JOIN ch_chunks ch ON ch.id=sc.id JOIN ch_generations g ON g.id=ch.generation JOIN ch_sources s ON s.id=g.session_id WHERE (sc.generation,sc.session_id,sc.revision,sc.profile,sc.document,sc.embedding) IS DISTINCT FROM (s.published,s.id,g.revision,g.profile,ch.document,ch.embedding)")(_.getInt(1)),Some(0))
  }
  private def corpus(dimensions: Int,size: Int)(f: (Config,Database,PostgresArchive,PostgresSearch) => Unit): Unit = {
    val key=CorpusKey(dimensions,size)
    val current=seededCorpus.filter(_.key==key).getOrElse {
      clearCorpus()
      val database=openDatabase(dimensions)
      try {
        seed(database.config,database.db,size)
        val prepared=SeededCorpus(key,database,members(database.db))
        assertCorpus(prepared)
        database.db.initialize()
        assertCorpus(prepared)
        seededCorpus=Some(prepared)
        prepared
      } catch { case error: Throwable => unseeded(database); throw error }
    }
    assertCorpus(current)
    assertEquals(members(current.database.db),current.members)
    val database=current.database
    try f(database.config,database.db,database.archive,database.index)
    finally database.db.transaction { c =>
      Sql.exec(c,"DELETE FROM ch_members")
      current.members.foreach { case (group,user) => Sql.exec(c,"INSERT INTO ch_members VALUES(?,?)",group,user) }
    }
  }
  private val haystackTemplate=1
  // The fixture's classes: one session in `targetEvery` holds `targetterm`; of `ownerClasses` sessions one is `a`'s, one `b`'s.
  private val targetEvery=61
  private val ownerClasses=100
  private val ownerA=0
  private val ownerB=1
  private val needleTemplate=37
  // Production backfill projects one template revision per project class and the rest are copied (identical snapshots);
  // the HNSW index is dropped so that Database.initialize() builds it in one pass instead of one insert per row. That
  // is of the form `piece`: a start builds no index of a `text` space over a filled table, so there the space's
  // index stays and takes one insertion for each piece, when the vectors that the start's backfill copied into the
  // search rows are moved to the space's tables.
  private def seed(config: Config,db: Database,size: Int): Unit = {
    val snapshot=Wire.encode(IngestRequest.codecJson,Fixtures.snapshot()).noSpaces
    val chunk=Wire.encode(Chunk.codecJson,Fragments.split(Fixtures.snapshot().messages).head).noSpaces
    val fixture=s"CREATE TEMP TABLE fixture AS SELECT i,md5('source'||i)::uuid AS sid,md5('generation'||i)::uuid AS gid,md5('chunk'||i)::uuid AS cid,CASE WHEN i%100=0 THEN 'a' WHEN i%100=1 THEN 'b' ELSE 'c' END AS owner FROM generate_series(1,$size)i"
    val revision="INSERT INTO ch_revisions SELECT sid,1,jsonb_set(?::jsonb,'{metadata,project}',to_jsonb(CASE WHEN i%37=0 THEN 'needle' ELSE 'haystack' END)) FROM fixture"
    val templates=s"i IN($haystackTemplate,$needleTemplate)"
    db.transaction { c =>
      Sql.exec(c,fixture)
      Sql.exec(c,"INSERT INTO ch_sources(id,owner,source_key,revision,published) SELECT sid,owner,i::text,1,gid FROM fixture")
      Sql.exec(c,s"$revision WHERE $templates",snapshot)
      Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format) SELECT gid,sid,1,?,'ContextAwareProblems' FROM fixture",config.profile)
      val own=form match { case SpaceForm.Piece => ""; case SpaceForm.Text => "||' piece '||i" }
      Sql.exec(c,s"INSERT INTO ch_chunks SELECT cid,gid,?::jsonb || jsonb_build_object('id',cid,'sessionId',sid,'text',CASE WHEN i%61=0 THEN 'targetterm synthetic' ELSE 'commonterm synthetic' END$own),to_tsvector('english',CASE WHEN i%61=0 THEN 'targetterm synthetic' ELSE 'commonterm synthetic' END),(SELECT array_agg(sin(i*d*0.031)+cos(i*d*0.017))::vector FROM generate_series(1,${config.embedding.dimensions})d),0 FROM fixture",chunk)
      Sql.exec(c,"DELETE FROM ch_schema_migrations WHERE version=2")
      form match { case SpaceForm.Piece => Sql.exec(c,s"DROP INDEX ch_search_hnsw_d${config.embedding.dimensions}"); case SpaceForm.Text => () }
      val ab=UUID.randomUUID(); val bc=UUID.randomUUID()
      Sql.exec(c,"INSERT INTO ch_groups VALUES(?,'a','AB'),(?,'b','BC')",ab,bc)
      Sql.exec(c,"INSERT INTO ch_members VALUES(?,'a'),(?,'b'),(?,'b'),(?,'c')",ab,ab,bc,bc)
    }
    ArchiveProjection.backfill(db)
    db.transaction { c =>
      Sql.exec(c,fixture)
      Sql.exec(c,s"$revision WHERE NOT($templates)",snapshot)
      ProjectionFixture.copy(c,s"SELECT md5('source'||CASE WHEN i%37=0 THEN $needleTemplate ELSE $haystackTemplate END)::uuid,sid FROM fixture WHERE NOT($templates)")
    }
    db.initialize()
    db.transaction(PostgresAdapter.settled(_,config))
    db.transaction(c => Sql.exec(c,"ANALYZE"))
  }
  private val emptyFilter=SearchFilter(None,None,None,None,Nil)
  private def query(mode: SearchMode): SearchQuery = SearchQuery("targetterm",mode,emptyFilter,resultSize,0)
  private def explain(c: Connection,statement: SearchStatement): String = Sql.rows(c,"EXPLAIN (ANALYZE,BUFFERS) "+statement.sql,statement.args*)(_.getString(1)).mkString("\n")
  private def literal(value: Sql.Param): String = value match {
    case s: String => "'"+s.replace("'","''")+"'"
    case u: UUID => "'"+u.toString+"'"
    case other => other.toString
  }
  private def genericExplain(c: Connection,statement: SearchStatement): String = Using.resource(c.prepareStatement(statement.sql)) { prepared =>
    (1 to prepareExecutions).foreach { _ => Sql.bind(prepared,statement.args); Using.resource(prepared.executeQuery())(rows => while(rows.next()) ()) }
    Sql.exec(c,"SET LOCAL plan_cache_mode = force_generic_plan")
    Sql.bind(prepared,statement.args); Using.resource(prepared.executeQuery())(rows => while(rows.next()) ())
    val cached=Sql.one(c,"SELECT name,generic_plans FROM pg_prepared_statements WHERE statement LIKE ?",statement.sql.take(32)+"%")(r => (r.getString(1),r.getLong(2))).get
    assert(cached._2>0,"must exercise a generic server-prepared plan")
    Sql.rows(c,s"EXPLAIN (ANALYZE,BUFFERS) EXECUTE \"${cached._1}\"(${statement.args.map(literal).mkString(",")})")(_.getString(1)).mkString("\n")
  }
  test("Effectual-GoodCommunication regression: production SQL naturally uses HNSW and GIN, including generic JDBC plans; disabled-index control does not") { corpus(testDimensions,corpusSize) { (config,db,archive,index) =>
    val semantic=query(SearchMode.Semantic); val embedding=Some(vector(42,testDimensions)); val stored=Some(PostgresAdapter.stored(db,config))
    val vectorIndex=hnsw(db,config)
    // Without its indexes a leg reads every row of the relation whose index it scans: the search rows of a `piece`
    // space, the vector table of a `text` space.
    val scanned=stored.get match { case StoredVector.Piece => "ch_search_chunks"; case text: StoredVector.Text => text.vectors }
    val page=index.pageStatement(index.statement("c",semantic,embedding,stored),semantic)
    db.transaction { c =>
      SearchPolicy.configure(c)
      val natural=explain(c,page); println("PRODUCTION NATURAL HNSW\n"+natural)
      assert(natural.contains(vectorIndex),natural)
      val count=index.statement("c",semantic,embedding,stored)
      val countPlan=explain(c,SearchStatement(count.sql+" SELECT count(*) FROM sessions",count.args))
      println("PRODUCTION NATURAL ANN COUNT\n"+countPlan); assert(countPlan.contains(vectorIndex),countPlan)
      val lexical=query(SearchMode.Lexical)
      val lexicalPage=index.pageStatement(index.statement("c",lexical,None,None),lexical)
      val gin=explain(c,lexicalPage); println("PRODUCTION NATURAL GIN\n"+gin)
      // Lexical mode reads the word lists alone: their index, and neither the search rows nor the old index.
      assert(gin.contains("ch_search_words_fts"),gin); assert(!gin.contains("ch_search_fts") && !gin.contains("ch_search_chunks"),gin)
      val hybrid=query(SearchMode.Hybrid)
      val hybridPlan=explain(c,index.pageStatement(index.statement("c",hybrid,embedding,stored),hybrid)); println("PRODUCTION NATURAL HYBRID\n"+hybridPlan)
      assert(hybridPlan.contains(vectorIndex) && hybridPlan.contains("ch_search_words_fts") && !hybridPlan.contains("ch_search_fts"),hybridPlan)
      // The empty lexical query under a scope has no word to start from: it reaches the scope's pieces through the
      // index of their sessions and reads no list. Planned, not executed: the subject is the planner's choice.
      val scope=Sql.rows(c,"SELECT id FROM ch_sources WHERE owner='c' ORDER BY id LIMIT 3")(_.getObject(1,classOf[UUID])).mkString("{",",","}")
      val browse=SearchQuery("",SearchMode.Lexical,emptyFilter,resultSize,0)
      val scopedPage=index.pageStatement(index.statement("c",browse,None,None,LegPass.Index,Some(scope)),browse)
      val scoped=Sql.rows(c,"EXPLAIN "+scopedPage.sql,scopedPage.args*)(_.getString(1)).mkString("\n"); println("PRODUCTION SCOPED EMPTY LEXICAL\n"+scoped)
      assert(scoped.contains("ch_search_session") && !scoped.contains("ch_search_words"),scoped)
      val generic=genericExplain(c,page)
      println("PRODUCTION GENERIC HNSW\n"+generic); assert(generic.contains(vectorIndex),generic)
      val genericGin=genericExplain(c,lexicalPage)
      println("PRODUCTION GENERIC GIN\n"+genericGin); assert(genericGin.contains("ch_search_words_fts") && !genericGin.contains("ch_search_fts"),genericGin)
      Sql.exec(c,"SET LOCAL enable_indexscan = off"); Sql.exec(c,"SET LOCAL enable_bitmapscan = off")
      // Planned, not executed: the control asserts the shape of the plan, and without its indexes the statement runs
      // for 19 to 24 s under the 30 s statement deadline.
      val disabled=Sql.rows(c,"EXPLAIN "+page.sql,page.args*)(_.getString(1)).mkString("\n"); println("PRODUCTION INDEX-DISABLED CONTROL\n"+disabled)
      assert(!disabled.contains(vectorIndex),disabled)
      assert(disabled.contains(s"Seq Scan on $scanned"),disabled)
    }
  }}
  test("Blackbox-GoodCommunication: ANN recall against exact full-vector oracle survives selective ACL, filters and nontransitive groups") { corpus(testDimensions,corpusSize) { (config,db,archive,index) =>
    List(("a",100,emptyFilter),("b",101,emptyFilter),("c",42,emptyFilter),("a",3700,emptyFilter.copy(project=Some("needle"))),("c",74,emptyFilter.copy(project=Some("needle")))).foreach { case (reader,target,filter) =>
      val q=query(SearchMode.Semantic).copy(filter=filter)
      val embedding=Some(vector(target,testDimensions))
      val exact=index.searchLegacy(reader,q,embedding)
      val ann=index.search(reader,q,embedding)
      val truth=exact.hits.map(_.session.id).toSet
      val recall=ann.hits.count(h => truth.contains(h.session.id)).toDouble/truth.size
      println(s"RECALL reader=$reader project=${filter.project} exactTotal=${exact.total} candidateTotal=${ann.total} recall@$resultSize=$recall")
      assert(recall>=minimumRecall,s"recall=$recall reader=$reader")
      assertEquals(ann.countScope,SearchCountScope.CandidateWindow); assertEquals(ann.rankingLimit,Some(SearchPolicy.candidatesPerLeg))
      ann.hits.foreach { h =>
        assert(h.session.ownerId==reader || (reader=="a" && h.session.ownerId=="b") || reader=="b" || (reader=="c" && h.session.ownerId=="b"))
        assertEquals(h.score,exactScore(db,config,embedding.get,h.chunks.head.id))
      }
    }
    val lexical=index.search("a",query(SearchMode.Lexical),None)
    assertEquals(lexical.countScope,SearchCountScope.ExactMatches); assertEquals(lexical.rankingLimit,None)
    // The sessions whose piece holds the term, of the owners reader `a` reads: its own and those of `b`.
    assertEquals(lexical.total,(1 to corpusSize).count(i => i%targetEvery==0 && (i%ownerClasses==ownerA || i%ownerClasses==ownerB)))
    val hybrid=index.search("a",query(SearchMode.Hybrid),Some(vector(100,testDimensions)))
    assertEquals(hybrid.countScope,SearchCountScope.CandidateWindow); assertEquals(hybrid.rankingLimit,Some(SearchPolicy.rankingLimit(SearchMode.Hybrid)))
    val bounded=index.search("b",query(SearchMode.Semantic),Some(vector(101,testDimensions)))
    assert(bounded.total<=SearchPolicy.candidatesPerLeg); assert(bounded.total<corpusSize)
    assertEquals(intercept[DomainError](index.search("b",query(SearchMode.Semantic).copy(offset=SearchPolicy.candidatesPerLeg),Some(vector(101,testDimensions)))).code,"invalid")
    db.transaction(c => Sql.exec(c,"DELETE FROM ch_members WHERE user_id='b'"))
    val privateOnly=index.search("a",query(SearchMode.Semantic),Some(vector(100,testDimensions)))
    assertEquals(privateOnly.total,corpusSize/100); assert(privateOnly.hits.forall(_.session.ownerId=="a"))
  }}
  test("specified: the statement for many matches returns what the statement of today returns over 12,000 sessions of three owners in nontransitive groups, with and without a filter, in lexical and in hybrid mode") { corpus(testDimensions,corpusSize) { (config,db,archive,index) =>
    val searches=new RankedSearches(config)
    try {
      val needle=emptyFilter.copy(project=Some("needle"))
      def same(reader: String,text: String,mode: SearchMode,filter: SearchFilter=emptyFilter,offset: Int=0): SearchResult =
        searches.same(reader,SearchQuery(text,mode,filter,resultSize,offset),vector=Option.when(mode==SearchMode.Hybrid)(vector(100,testDimensions))).toOption.get
      // A rare word, a word of nearly every piece, a phrase, a negated term; a filter; a page further in.
      val lexical=(for(reader <- List("a","b","c")) yield {
        List("targetterm","\"commonterm synthetic\"").foreach(same(reader,_,SearchMode.Lexical))
        same(reader,"commonterm",SearchMode.Lexical,offset=resultSize*3)
        reader -> (same(reader,"commonterm",SearchMode.Lexical).total,same(reader,"synthetic -commonterm",SearchMode.Lexical).total,same(reader,"commonterm",SearchMode.Lexical,needle).total)
      }).toMap
      // The fixture's classes: reader `a` reads its own sessions and those of `b`; `b` reads everyone's.
      def common(classes: Int => Boolean,project: Int => Boolean=_ => true): Int = (1 to corpusSize).count(i => classes(i%ownerClasses) && i%targetEvery!=0 && project(i))
      def target(classes: Int => Boolean): Int = (1 to corpusSize).count(i => classes(i%ownerClasses) && i%targetEvery==0)
      val (own,everyone)=((owner: Int) => owner==ownerA || owner==ownerB,(_: Int) => true)
      assertEquals(lexical("a"),(common(own),target(own),common(own,_%needleTemplate==0)))
      assertEquals(lexical("b"),(common(everyone),target(everyone),common(everyone,_%needleTemplate==0)))
      assert(lexical("c")._1>lexical("a")._1 && lexical("c")._1<lexical("b")._1,lexical.toString)
      for(reader <- List("a","b"); text <- List("targetterm","commonterm")) same(reader,text,SearchMode.Hybrid)
      same("a","commonterm",SearchMode.Hybrid,needle)
      searches.same("a",SearchQuery("-commonterm",SearchMode.Lexical,emptyFilter,resultSize,0),unindexable=true)
    } finally searches.close()
  }}

  test("specified: the window of the statement for many matches changes no answer over 12,000 sessions of three owners in nontransitive groups, with and without a filter, in lexical and in hybrid mode") { corpus(testDimensions,corpusSize) { (config,db,archive,index) =>
    val searches=new RankedSearches(config)
    try {
      val needle=emptyFilter.copy(project=Some("needle"))
      // A session of this corpus has one piece, at ordinal 0: under every window the first step takes every matching
      // piece of thousands of sessions and the second finds every session without one unfinished.
      val windows=List(1,SearchPolicy.rankedWindow,RankedSearches.wide)
      val numbers=List((0,1),(0,SearchPolicy.rankedSessionPieces),(corpusSize,1),(0,Int.MaxValue))
      val totals=for((reader,mode,text,filter) <- List(("a",SearchMode.Lexical,"commonterm",emptyFilter),("b",SearchMode.Lexical,"commonterm",needle),("c",SearchMode.Lexical,"targetterm",emptyFilter),("a",SearchMode.Hybrid,"commonterm",emptyFilter))) yield
        (reader,mode,text) -> searches.unchanged(reader,SearchQuery(text,mode,filter,resultSize,0),Nil,Option.when(mode==SearchMode.Hybrid)(vector(100,testDimensions)))(numbers,windows).view.mapValues(_._1).toMap
      // The fixture's classes, as in the case above: reader `a` reads its own sessions and those of `b`.
      val own=(1 to corpusSize).count(i => (i%ownerClasses==ownerA || i%ownerClasses==ownerB) && i%targetEvery!=0)
      assertEquals(totals.toMap.apply(("a",SearchMode.Lexical,"commonterm")),numbers.map(_ -> own).toMap)
      assert(totals.forall(_._2.values.forall(_>0)),totals.toString)
    } finally searches.close()
  }}

  test("Effectual-GoodCommunication: 2048-dimensional embeddings use halfvec HNSW while preserving float vectors and exact cosine scores") { corpus(2048,highDimensionCorpusSize) { (config,db,archive,index) =>
    val highQuery=query(SearchMode.Semantic)
    db.transaction { c =>
      SearchPolicy.configure(c)
      val plan=explain(c,index.pageStatement(index.statement("b",highQuery,Some(vector(17,2048)),Some(PostgresAdapter.stored(db,config))),highQuery))
      println("PRODUCTION NATURAL 2048D HNSW\n"+plan); assert(plan.contains(hnsw(db,config)),plan)
    }
    val exact=index.searchLegacy("b",highQuery,Some(vector(17,2048)))
    val approximate=index.search("b",highQuery,Some(vector(17,2048)))
    val truth=exact.hits.map(_.session.id).toSet
    val recall=approximate.hits.count(h => truth.contains(h.session.id)).toDouble/truth.size
    println(s"RECALL dimensions=2048 corpus=$highDimensionCorpusSize recall@$resultSize=$recall")
    assert(recall>=minimumRecall)
    val request=Fixtures.snapshot(); val out=archive.ingest("a",request)
    val values=vector(17,2048); val chunk=Fragments.split(request.messages).head.copy(sessionId=out.sessionId)
    assert(archive.publish(archive.claim(Set(config.profile),ClaimScope.AllOwners,300).get,List(IndexedChunk(chunk,values))))
    val result=index.search("a",query(SearchMode.Semantic),Some(values))
    assertEquals(result.hits.head.session.id,out.sessionId); assert(math.abs(result.hits.head.score-1.0)<0.000001)
    db.transaction { c =>
      PostgresAdapter.stored(db,config) match {
        // The row keeps the 4-byte floats that it was given; the index is over their 2-byte form.
        case StoredVector.Piece =>
          assertEquals(Sql.one(c,"SELECT vector_dims(embedding),pg_typeof(embedding)::text FROM ch_search_chunks WHERE id=?",chunk.id)(r => (r.getInt(1),r.getString(2))),Some((2048,"vector")))
          val definition=Sql.one(c,"SELECT indexdef FROM pg_indexes WHERE indexname='ch_search_hnsw_d2048'")(_.getString(1)).get
          assert(definition.contains("halfvec(2048)"),definition)
        // The piece's one stored vector is its owner's of its text, 2-byte floats of the space's dimensions, which the
        // space's index holds as they are; its search row holds none (SV.R2, SV.R5).
        case text: StoredVector.Text =>
          assertEquals(Sql.one(c,s"SELECT vector_dims(v.embedding),pg_typeof(v.embedding)::text,sc.embedding IS NULL FROM ch_search_chunks sc${text.referred("sc.id")} WHERE sc.id=?",chunk.id)(r => (r.getInt(1),r.getString(2),r.getBoolean(3))),Some((2048,"halfvec",true)))
          val definition=Sql.one(c,"SELECT indexdef FROM pg_indexes WHERE indexname=?",text.index)(_.getString(1)).get
          assert(definition.contains(text.vectors) && definition.contains("hnsw (embedding halfvec_cosine_ops)"),definition)
      }
    }
    assertEquals(intercept[DomainError](config.copy(embedding=config.embedding.copy(dimensions=4001)).validate()).code,"config")
  }}
}
class IndexedSearchTest extends IndexedSearchCases(SpaceForm.Text)
class IndexedSearchPieceTest extends IndexedSearchCases(SpaceForm.Piece)
