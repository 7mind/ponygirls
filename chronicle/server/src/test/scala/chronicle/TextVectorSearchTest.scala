package chronicle

import chronicle.api.*
import java.util.UUID
import ponygirls.retrieval.postgres.{CandidateSql,PostgresCandidatePolicy}
import scala.concurrent.duration.*
import scala.util.Using

/** Search by the vectors of a space of the form `text`
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R9 to SV.R15), and what the searches of a
  * space of the form `piece` send, by kind and in order (N7). On the suite's database, through PostgreSQL's adapters
  * of the ports. */
final class TextVectorSearchTest extends munit.FunSuite {
  override val munitTimeout=2.minutes
  private val east=List(1.0,0.0,0.0)
  private val none=SearchFilter(None,None,None,None,Nil)
  /** A unit vector at angle `theta` from `east`, turned by `turn` around it. */
  private def vector(theta: Double,turn: Double): List[Double] = List(math.cos(theta),math.sin(theta)*math.cos(turn),math.sin(theta)*math.sin(turn))
  /** A new session of `owner` in `project`, a message a piece, published through the archive's port: each text with
    * the vector that was accepted for it. */
  private def publish(store: PostgresStore,owner: String,project: String,pieces: List[(String,List[Double])]): UUID = {
    val base=Fixtures.snapshot()
    val messages=pieces.zipWithIndex.map { case ((text,_),index) => Message(s"m$index",None,"user",text,None,index) }
    val raw=messages.map(value => Wire.encode(Message.codecJson,value).noSpaces).mkString("","\n","\n")
    val request=base.copy(source=base.source.copy(producerSessionId=s"session-${UUID.randomUUID()}"),metadata=base.metadata.copy(project=Some(project),tags=Nil),
      messages=messages,files=List(RawFile("source.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
    val receipt=store.postgres.ingest(owner,request)
    val claim=store.postgres.claim(Set(store.config.profile),ClaimScope.Owner(owner),300).get
    assertEquals(claim.sessionId,receipt.sessionId)
    assert(store.postgres.publish(claim,messages.zip(pieces).map { case (message,(_,accepted)) => IndexedChunk(Fragments.split(List(message)).head.copy(sessionId=receipt.sessionId),accepted) }))
    receipt.sessionId
  }
  /** Pieces of texts of their own, `count` of them from the angle `from` to the angle `to` of `east`. */
  private def spread(label: String,count: Int,from: Double,to: Double): List[(String,List[Double])] =
    (0 until count).toList.map(i => s"needle $label piece $i" -> vector(from+(to-from)*i/count,i*2.399))
  /** The statements of a recorded run that read or rank by a stored vector, count a leg's visible set, set a setting
    * of the index's scan or read the registry of the embedding spaces: each once, in the order in which it was first
    * sent, with its runs of white space as one space. */
  private def vectorStatements(sent: List[String]): List[String] = sent.map(PieceStatements.text).distinct.filter(ofVectors)
  /** Whether a statement is one of those: [[vectorStatements]]' test of one statement. The names are looked for in
    * the statement as [[folded]] gives it. */
  private def ofVectors(statement: String): Boolean = { val lower=folded(statement); List("<=>","vector_dims",scanSettings,registry,"ch.embedding","::vector","halfvec","ch_text_").exists(lower.contains) }
  /** A statement with its letters in lower case, as PostgreSQL reads a name that is not quoted: of a table, a
    * column, a type, a function or a setting, `CH_EMBEDDING_SPACES` and `ch_embedding_spaces` are one name, so the
    * letter case in which a statement writes a name is no part of what tells the statement. The names that a
    * statement is told by are written here in lower case, as the schema and pgvector have them. (A quoted name
    * and a string's text are folded with the rest: a statement is chosen by this and never compared by it.) */
  private def folded(statement: String): String = statement.toLowerCase(java.util.Locale.ROOT)
  /** Two of the names by which a statement is one of those, and by which a case tells a statement that no builder of
    * the product names: a statement that reads the registry's table is a read of the registry however it is worded,
    * and a setting in pgvector's namespace is a setting of the scan. Neither is a wording of the product's.
    *
    * `registry`: the table of the registry of the embedding spaces. The PostgreSQL adapter has no value of this
    * name that a suite can take: its statements write it (IndexProfiles, StoredVector), and
    * PostgresLifecycle.requireKnownVectorForms holds it in a local value. (ChronicleKinds.Space.replaces holds the
    * same word, as the ClickHouse design's note of what the kind is in PostgreSQL: a description, where other kinds
    * have prose.)
    *
    * `scanSettings`: pgvector's namespace of the settings of its HNSW index's scan (`hnsw.ef_search`,
    * `hnsw.max_scan_tuples`, …): the extension's name, not the product's. */
  private val registry="ch_embedding_spaces"
  private val scanSettings="hnsw."
  /** Whether a statement names the registry's table, and whether it names a setting of pgvector's namespace, in
    * whatever letter case ([[folded]]). */
  private def readsRegistry(statement: String): Boolean = folded(statement).contains(registry)
  private def setsScan(statement: String): Boolean = folded(statement).contains(scanSettings)
  /** The kind of a statement that a request sent and that no builder of the product names: it is told by
    * exclusion, whatever its text, and a case says where the request sends such a statement, and how many. The
    * count of an Archive operand's visible set is one: the product builds it and sends it in one
    * (PostgresArchiveIndex.visibleCount), and no builder of it is open to a suite. */
  private val unnamed="a statement that no builder names"

  /** A store whose configured space is of the form `text`, with the space. */
  private def text(run: (PostgresStore,StoredVector.Text) => Unit): Unit = PostgresAdapter.database(Fixtures.config(),SpaceForm.Text) { store =>
    PostgresAdapter.stored(store.db,store.config) match {
      case space: StoredVector.Text => run(store,space)
      case other => fail(s"the configured space of a store of the form text is $other")
    }
  }
  private def meaning(mode: SearchMode,filter: SearchFilter): SearchQuery = SearchQuery("",mode,filter,100,0)
  private val semantic=meaning(SearchMode.Semantic,none)
  /** The leg of `q` through the index, for `reader`: the statement's relations up to the leg, with the leg alone
    * read. What a search adds when a leg comes back short (the count, the second pass) is not in it. */
  private def leg(store: PostgresStore,reader: String,q: SearchQuery,vector: List[Double],scope: Option[String]): SearchStatement =
    store.search.statement(reader,q,Some(vector),Some(PostgresAdapter.stored(store.db,store.config)),LegPass.Index,scope)
  /** The pieces that the leg of `q` through the index gives `reader`, as the statement's own relation holds them. */
  private def window(store: PostgresStore,reader: String,q: SearchQuery,vector: List[Double],scope: Option[String]): List[UUID] = {
    val built=leg(store,reader,q,vector,scope)
    store.db.transaction { c => SemanticLeg.configure(c,SemanticLegBudget.production); Sql.rows(c,built.sql+" SELECT id FROM ann",built.args*)(_.getObject(1,classOf[UUID])) }
  }
  /** The search rows of `session`, in the contract's order of exact ties. */
  private def pieces(store: PostgresStore,session: UUID): List[UUID] = store.db.transaction(c => Sql.rows(c,"SELECT id FROM ch_search_chunks WHERE session_id=? ORDER BY ordinal,id",session)(_.getObject(1,classOf[UUID])))
  private def unavailable(read: => Any,clue: String,detail: String=SemanticLeg.incompleteDetail): Unit = { val error=intercept[DomainError](read); assertEquals((error.code,error.detail),("unavailable",detail),clue) }
  /** An archive expression's page for reader a, every operand embedded as `vector`. */
  private def browse(index: PostgresArchiveIndex,expression: String,vector: List[Double]): ArchiveResult = {
    val query=ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,100,true); val parsed=ArchiveExpression.parse(query.expression)
    index.browse("a",query,parsed,parsed.textOperands.map(ArchiveVector(_,vector)))
  }
  /** The statement of an archive expression with one operand by meaning, as a page is built for reader a. */
  private def operand(store: PostgresStore,expression: String,vector: List[Double]): ArchiveSql = {
    val query=ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,100,true); val parsed=ArchiveExpression.parse(query.expression)
    store.archiveIndex.statement("a",query,parsed,parsed.textOperands.map(ArchiveVector(_,vector)),None,Some(PostgresAdapter.stored(store.db,store.config)))
  }
  /** The rows of the operand's leg `a0`: the statement's relations, read by a select of the leg in the place of the
    * page's select (SemanticLegCorpusTest.legRows). */
  private def operandRows(store: PostgresStore,sql: ArchiveSql): List[(UUID,Double)] = {
    val at=sql.text.indexOf(" SELECT counted.total,page.*,")
    assert(at>0,sql.text)
    val relations=sql.text.substring(0,at)
    store.db.transaction { c =>
      SemanticLeg.configure(c,SemanticLegBudget.production)
      Sql.rows(c,s"$relations SELECT id,distance FROM a0 ORDER BY distance,id",sql.args.take(relations.count(_=='?'))*)(r => (r.getObject(1,classOf[UUID]),r.getDouble(2)))
    }
  }
  /** The plan by which a statement ran, as a search binds it (`generic` false: planned for the bound values) or as
    * PostgreSQL keeps it for a prepared statement once it plans for no value (SearchManyMatchesTest.ran). */
  private def ran(store: PostgresStore,sql: String,args: List[Sql.Param],generic: Boolean): String = ranWith(store,sql,args,generic)
  /** [[ran]] after the settings `settings` of the transaction. */
  private def ranWith(store: PostgresStore,sql: String,args: List[Sql.Param],generic: Boolean,settings: String*): String = store.db.transaction { c =>
    SemanticLeg.configure(c,SemanticLegBudget.production)
    settings.foreach(Sql.exec(c,_))
    if(!generic) Sql.one(c,"EXPLAIN (ANALYZE,FORMAT JSON) "+sql,args*)(_.getString(1)).get else {
      val parts=sql.split("\\?",-1)
      assertEquals(parts.size-1,args.size,"one bound value a parameter")
      def constant(value: Sql.Param): String = value match { case text: String => "'"+text.replace("'","''")+"'"; case id: UUID => s"'$id'"; case other => other.toString }
      Sql.exec(c,"PREPARE text_vector_test_leg AS "+parts.head+parts.tail.zipWithIndex.map((part,index) => s"$$${index+1}$part").mkString)
      try {
        Sql.exec(c,"SET LOCAL plan_cache_mode = force_generic_plan")
        Sql.one(c,s"EXPLAIN (ANALYZE,FORMAT JSON) EXECUTE text_vector_test_leg(${args.map(constant).mkString(",")})")(_.getString(1)).get
      } finally Sql.exec(c,"DEALLOCATE text_vector_test_leg")
    }
  }
  private def kind(node: io.circe.Json): String = node.hcursor.get[String]("Node Type").toOption.getOrElse("")
  private def inputs(node: io.circe.Json): List[io.circe.Json] = node.hcursor.downField("Plans").values.toList.flatten
  private def below(node: io.circe.Json): List[io.circe.Json] = node :: inputs(node).flatMap(below)
  /** SV.R10's ordered plan of the leg that is the relation `relation` of an executed plan: under the leg's limit a
    * nested loop and no sort; the loop's outer side the scan of the space's vector index, an entry a row; its inner
    * side the entry's pieces, sorted inside the loop, once for each entry that the scan gave. Returns the entries
    * that the scan gave. */
  private def ordered(plan: String,relation: String,space: StoredVector.Text,clue: String): Long = {
    val made=RankedSearches.nodes(plan).find(_.hcursor.get[String]("Subplan Name").toOption.contains(s"CTE $relation")).getOrElse(fail(s"$clue: no relation $relation in the plan\n$plan"))
    // The leg is the relation itself, or the relation under a limit that it joins (the hybrid mode's word lists):
    // the first limit from the relation down, outside the plans of the predicates' subqueries.
    def limited(node: io.circe.Json): Option[io.circe.Json] =
      if(kind(node)=="Limit") Some(node) else inputs(node).filterNot(_.hcursor.get[String]("Parent Relationship").toOption.exists(Set("InitPlan","SubPlan"))).flatMap(limited).headOption
    val root=limited(made).getOrElse(fail(s"$clue: no limit in the relation\n$plan"))
    val loop=inputs(root) match { case List(one) => one; case other => fail(s"$clue: the limit has ${other.size} inputs\n$plan") }
    assertEquals(kind(loop),"Nested Loop",s"$clue: no sort stands between the limit and the loop\n$plan")
    val (outer,inner)=inputs(loop).filterNot(_.hcursor.get[String]("Parent Relationship").toOption.exists(Set("InitPlan","SubPlan"))) match { case List(first,second) => (first,second); case other => fail(s"$clue: the loop has ${other.size} sides\n$plan") }
    assertEquals((kind(outer),outer.hcursor.get[String]("Index Name").toOption,outer.hcursor.get[String]("Relation Name").toOption),("Index Scan",Some(space.index),Some(space.vectors)),s"$clue\n$plan")
    assert(below(inner).exists(node => kind(node)=="Sort"),s"$clue: an entry's pieces are sorted inside the loop\n$plan")
    val entries=RankedSearches.returned(outer)
    assertEquals(below(inner).filter(node => kind(node)=="Sort").map(_.hcursor.get[Double]("Actual Loops").toOption.map(math.round)),List(Some(entries)),s"$clue: the pieces of each entry are sorted once\n$plan")
    entries
  }

  test("N7: what the searches of a space of the form piece send, by kind and in order: a read by meaning sends before its first leg two reads of the registry of the spaces, then each setting of the index's scan that the product holds in its list, once and in the list's order, and then the first pass's bound; a search whose pass through the vector index came back short sends that pass, the count and the exact pass, by meaning and in hybrid mode, with a text and without; under a filter the count and the exact pass and none through the index; under a scope the exact pass alone, which ranks the scope's pieces; the lexical search of the empty text and a search by the statement of before send one statement; a list's operand without a required field is sent through the index, counted and ranked exactly, and under a required field the list counts first (unit LC): it sends the count and then its page once, the operand ranked exactly, and no page through the index; and a search that is answered by clauses sends its clause's walk, count and exact ranking; each statement is told by the product's builder of it, and the count of a list's operand, which no builder names, by its place, between the list's two page statements or before its one, and its number, one; from the first statement of a request that a builder names to the last, every statement that the request sent is counted, whatever it reads") { PostgresAdapter.database(Fixtures.config(),SpaceForm.Piece) { store =>
    // Twice a batch of the index's scan of pieces that the reader may not read, nearest to the query: a first pass
    // that ends after one batch (SemanticLegBudgetTest's fixture) is short, so the count and the second pass follow.
    (0 until 2).foreach(session => publish(store,"c","hidden",spread(s"hidden $session",PostgresCandidatePolicy.efSearch,0.002+0.125*session,0.127+0.125*session)))
    val visible=(0 until 2).toList.map(session => publish(store,"a","main",spread(s"main $session",5,0.3+0.02*session,0.31+0.02*session)))
    store.db.transaction(c => Sql.exec(c,"ANALYZE"))
    val recorded=new RecordedStatements
    Using.resource(Database.withFactory(store.config,IndexProfileCatalog.current(store.config),recorded)) { db =>
      val archive=new PostgresArchive(db,store.config)
      val budget=SemanticLegBudget(1,50,10000,64,5000,SemanticLegBudget.gatePieces,50,50)
      val search=new PostgresSearch(db,archive,store.config,budget,LexicalRanking.production)
      // This ranking sent a hybrid search the statement for many matches that reads every matching row. No ranking
      // chooses a statement of a hybrid search any more: its search sends what `search` sends.
      val many=new PostgresSearch(db,archive,store.config,budget,LexicalRanking(SearchPolicy.rankedPieces,SearchPolicy.rankedSessionPieces,-1,SearchPolicy.rankedWindow,place=PlaceForms.Withheld))
      val index=new PostgresArchiveIndex(db,archive,store.config,budget)
      val filtered=SearchFilter(Some("main"),None,Some("2000-01-01T00:00:00Z"),None,List("t"))
      def asked(text: String,mode: SearchMode,filter: SearchFilter): SearchQuery = SearchQuery(text,mode,filter,20,0)
      val scope=SessionScope(visible,Nil)
      // A statement's kind is told by what the product's own builders give for the search that sent it, with every
      // run of white space as one space: the whole text, or for a statement that a door ends with a final select
      // of its own the text up to that select. No wording of a statement is written here, so a statement written
      // otherwise with the same meaning keeps its kind. A statement that no builder names is told by a name in it:
      // a read of the registry of the spaces by the registry's table, a setting of the index's scan by pgvector's
      // name of its settings (the settings that the product holds as a list are told by the list). What is none
      // of these is [[unnamed]], whatever its text and whatever it reads: the expectations below say where a
      // request sends such a statement, and how many. Which statements of a request are read for that, `sent`
      // says.
      val vectors=PostgresAdapter.stored(store.db,store.config)
      val module=new PieceRetrieval(store.config,budget,LexicalRanking.production)
      type Kind=(String => Boolean,String)
      def is(built: String): String => Boolean = { val whole=PieceStatements.text(built); _==whole }
      def begins(built: String): String => Boolean = { val head=PieceStatements.text(built); _.startsWith(head) }
      // The settings of the scan that the product holds as a list: each a kind of its own, told by the list's own
      // statement and named by its place in the list. `besides`: the kind of a setting of pgvector's namespace
      // that the list does not hold.
      val settings: List[Kind]=CandidateSql.configureStatements.zipWithIndex.map((setting,place) => is(setting) -> s"scan setting ${place+1} of the product's list")
      val besides="a scan setting that the product's list does not hold"
      /** What `read` sent, each statement with its kind, in the order sent. From the first statement of the request
        * that a builder of `known` names to the last, every statement that the request sent is an entry, whatever
        * it reads: a request that sends between two of its named statements one more than the expectation holds is
        * told, also where that statement reads no vector and no table of a space. Before the first of the named
        * statements and after the last, the entries are the statements of [[ofVectors]], every one of them: a read
        * of the registry and a setting of the scan are an entry each, as often as they are sent. What else a
        * request sends there (its reads of the reader and of the sessions before a leg, its reads of what it
        * found after one) is no part of what the case holds. */
      def sent(known: List[Kind])(read: => Any): List[(String,String)] = {
        recorded.taken()
        val _=read
        val all=recorded.taken().map(PieceStatements.text)
        val named=all.zipWithIndex.collect { case (statement,place) if known.exists(_._1(statement)) => place }
        all.zipWithIndex.collect { case (statement,place) if ofVectors(statement) || named.headOption.exists(from => place>=from && place<=named.last) =>
          (known++settings).collectFirst { case (told,kind) if told(statement) => kind }
            .getOrElse(if(readsRegistry(statement)) "space" else if(setsScan(statement)) besides else unnamed) -> statement
        }
      }
      /** Holds the kinds of what `read` sent, in their order. A failure shows the beginning of each statement
        * beside its kind: the texts are no part of what is compared. */
      def holds(clue: String,known: List[Kind],kinds: List[String])(read: => Any): Unit = {
        val trace=sent(known)(read)
        val shown=trace.map((kind,statement) => s"\n  $kind: ${statement.take(240)}").mkString
        assertEquals(trace.map(_._1),kinds,s"$clue; what was sent, a statement a line:$shown")
      }
      /** What the retrieval of pieces sends for `built` and `text`: the count, and the statement of each way, told
        * by `finished` of what the retrieval builds for the way. */
      def retrieved(built: Admission,text: PieceText,finished: SearchStatement => String => Boolean): List[Kind] =
        (is(module.count(built,vectors).sql) -> "count") :: VectorWay.values.toList.filter(way => way!=VectorWay.Scope || built.scope.isDefined).map(way => finished(module.candidates(built,text,vectors,way)) -> way.toString)
      /** The agents' search of `q`, under the case's scope or under none, by the door's own builders: the count of
        * the admission that the door gives the retrieval, and the door's statement of each pass of the leg, through
        * the index and exact, ended as a page. The door builds the query of a hybrid search's words itself: none is
        * written here. Its exact pass ranks the pieces of the admitted sessions, and under a scope those of the
        * scope's sessions.
        *
        * After them, for a search without words, what the retrieval builds for the same admission in each of its
        * ways: a statement that is none of the door's passes and one of these is named by its way, so that a read
        * which took another way than the door's pass shows which. (A search with words has no such names: the
        * query of its words is the door's to build.) */
      def ofSearch(q: SearchQuery,scoped: Boolean): List[Kind] = {
        val within=Option.when(scoped)(visible.map(_.toString).sorted.mkString("{",",","}"))
        val admission=search.admitted("a",q.filter,within)
        val passes=LegPass.values.toList.map(pass => is(search.pageStatement(search.statement("a",q,Some(east),Some(vectors),pass,within),q).sql) -> pass.toString)
        val ways=if(q.mode==SearchMode.Hybrid && q.query.nonEmpty) Nil
          else retrieved(admission,PieceText(q.mode,east,None,WordReach.Embedded,Nil),plan => is(search.pageStatement(plan,q).sql)).tail.map((told,way) => told -> s"the retrieval's way $way, and no pass of the door's")
        (is(module.count(admission,vectors).sql) -> "count") :: passes ++ ways
      }
      def found(result: SearchResult,total: Int): Unit = assertEquals(result.total,total)
      // What a read by meaning sends before its first leg, every statement of it, for a reader whose own indexing
      // is on (IndexProfiles.semantic, then SemanticLeg.configure):
      //  - two reads of the registry of the spaces. The first is of the reader's own target with the descriptor of
      //    its space: the line `OwnerTargets.read(c,reader,false)` of IndexProfiles.semantic, which a reader whose
      //    own indexing is on reaches. The second is of the configured space's row: the line
      //    `StoredVector.ofDescribed(c,embedding.id,…)` of IndexProfiles.semantic, one read that verifies the
      //    space's descriptor and gives the stored form of its vectors ("it sends no statement more for the
      //    form", StoredVector.ofDescribed);
      //  - the settings of the index's scan: each statement of the list that the product holds of them
      //    (CandidateSql.configureStatements, which SearchPolicy.configure sends), once and in the list's order;
      //    and after them one more, the first pass's bound of the entries that the scan visits,
      //    SemanticLeg.configure's own statement. That one sets a setting of the list once more, with the
      //    budget's value in the place of the policy's, so its place is after the list: sent before it, the
      //    list's value would stand. No builder gives it: it is told as a setting of pgvector's namespace that
      //    the list does not hold (this case's budget gives the first pass a bound of its own, 1, another than
      //    the policy's). A request that sends one of the list's settings twice and another not at all sends as
      //    many settings, and is told.
      val first=List.fill(2)("space")++settings.map(_._2)++List(besides)
      // A walk that came back short, then the count and the exact ranking.
      val short=List("Index","count","Exact")
      val (byMeaning,worded,wordless)=(asked("",SearchMode.Semantic,none),asked("needle",SearchMode.Hybrid,none),asked("",SearchMode.Hybrid,none))
      holds("by meaning",ofSearch(byMeaning,false),first++short)(found(search.search("a",byMeaning,Some(east)),2))
      val under=asked("",SearchMode.Semantic,filtered)
      holds("by meaning, under a filter",ofSearch(under,false),first++List("count","Exact"))(found(search.search("a",under,Some(east)),0))
      holds("by meaning, under a scope",ofSearch(byMeaning,true),first++List("Exact"))(found(search.search("a",byMeaning,scope,Some(east),ReadBudget.unrestricted),2))
      holds("hybrid, a text",ofSearch(worded,false),first++short)(found(search.search("a",worded,Some(east)),2))
      holds("hybrid, no text",ofSearch(wordless,false),first++short)(found(search.search("a",wordless,Some(east)),2))
      holds("hybrid, a text, under the ranking that withholds the forms through the index of a list's place",ofSearch(worded,false),first++short)(found(many.search("a",worded,Some(east)),2))
      holds("hybrid, a text, under a scope",ofSearch(worded,true),first++List("Exact"))(found(search.search("a",worded,scope,Some(east),ReadBudget.unrestricted),2))
      // The lexical search of the empty text: one statement, and nothing of a space or of a scan.
      val empty=asked("",SearchMode.Lexical,none)
      holds("lexical, the empty text",List(is(search.pageStatement(search.statement("a",empty,None,None,LegPass.Index,None),empty).sql) -> "lexical"),List("lexical"))(found(search.search("a",empty,None),2))
      // The statement of before, the oracle of the suites: one statement.
      def before(q: SearchQuery): List[Kind] = {
        val meant=q.mode!=SearchMode.Lexical
        List(is(search.pageStatement(search.legacyStatement("a",q,Option.when(meant)(east),Option.when(meant)(vectors)),q).sql) -> "before")
      }
      holds("the statement of before, by meaning",before(byMeaning),first++List("before"))(found(search.searchLegacy("a",byMeaning,Some(east)),2))
      holds("the statement of before, hybrid",before(worded),first++List("before"))(found(search.searchLegacy("a",worded,Some(east)),2))
      val word=asked("needle",SearchMode.Lexical,none)
      holds("the statement of before, lexical",before(word),List("before"))(found(search.searchLegacy("a",word,None),2))
      // The Archive's list without a required field: its page statement with the operand's leg through the index,
      // the count of the operand's visible set, and the page statement once more with the operand ranked exactly.
      // The product's builder of a list's statement names the two page statements. The count has no builder
      // (PostgresArchiveIndex.visibleCount builds it and sends it in one): it is the one statement that no builder
      // names among all that the request sends between the two page statements, whatever they read.
      // Under a required field the list counts first (unit LC): the count, which has no builder either
      // (PostgresArchiveIndex.gatedCount), and then the page statement once, with the operand ranked exactly; no
      // page statement through the index. That count stands before the one statement that a builder names, where
      // `sent` reads the statements of [[ofVectors]]: it is the one of them that no builder names.
      def operands(expression: String,limit: Int): (ArchiveQuery,ParsedArchiveExpression,List[ArchiveVector]) = {
        val query=ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,limit,true); val parsed=ArchiveExpression.parse(query.expression)
        (query,parsed,parsed.textOperands.map(ArchiveVector(_,east)))
      }
      def ofOperand(query: ArchiveQuery,parsed: ParsedArchiveExpression,texts: List[ArchiveVector]): List[Kind] = List(
        is(index.statement("a",query,parsed,texts,None,Some(vectors),Map.empty[Int,LegPass]).text) -> "operand through the index",
        is(index.statement("a",query,parsed,texts,None,Some(vectors),Map(0 -> LegPass.Exact)).text) -> "operand exactly")
      val listed=first++List("operand through the index",unnamed,"operand exactly")
      val countedFirst=first++List(unnamed,"operand exactly")
      def list(expression: String,kinds: List[String]): Unit = {
        val (query,parsed,texts)=operands(expression,100)
        holds(s"the list of `$expression`",ofOperand(query,parsed,texts),kinds)(assertEquals(index.browse("a",query,parsed,texts).rows.size,2))
      }
      list("mode:semantic needle",listed)
      // The Archive's search by meaning: answered by clauses, its one clause by the retrieval of pieces over the
      // web's admission, each statement ended by the web's final select. The kinds are the retrieval's ways.
      val (query,parsed,_)=operands("mode:semantic needle",ArchiveSearchPolicy.maximumPageSize)
      val clause=ArchiveClauses.route(query,parsed) match { case ClauseRoute.Clauses(List(one)) => one; case other => fail(s"`${query.expression}`: not one clause: $other") }
      val ofClause=retrieved(index.admitted("a",clause.filter),PieceText(SearchMode.Semantic,east,None,WordReach.Embedded,Nil),plan => begins(plan.sql))
      holds("a search that is answered by clauses",ofClause,first++List("Index","count","Sessions"))(assertEquals(index.sourceSearch("a",query,parsed,SearchTexts.of(query,parsed).map(ArchiveVector(_,east)),ReadBudget.unrestricted).page.rows.size,2))
      // A hybrid operand under a required field: the list counts first.
      list("project:main needle",countedFirst)
    }
  }}

  test("unit NF, ruling 7: in a space of the form text a list request whose operand's first pass came back short sends the pass through the space's index, the count of the operand's visible set and the page once more, its operand not ranked through the index") { text { (store,space) =>
    // N7's fixture in the other form: twice a batch of the index's scan of pieces that the reader may not read,
    // nearest to the query, so that a first pass that ends after one batch is short; ten pieces of the reader's own.
    (0 until 2).foreach(session => publish(store,"c","hidden",spread(s"hidden $session",PostgresCandidatePolicy.efSearch,0.002+0.125*session,0.127+0.125*session)))
    (0 until 2).foreach(session => publish(store,"a","main",spread(s"main $session",5,0.3+0.02*session,0.31+0.02*session)))
    store.db.transaction(c => Sql.exec(c,"ANALYZE"))
    val recorded=new RecordedStatements
    Using.resource(Database.withFactory(store.config,IndexProfileCatalog.current(store.config),recorded)) { db =>
      val index=new PostgresArchiveIndex(db,new PostgresArchive(db,store.config),store.config,SemanticLegBudget(1,50,10000,64,5000,SemanticLegBudget.gatePieces,50,50))
      val query=ArchiveQuery("mode:semantic needle",ArchiveSort.LastTimestamp,SortDirection.Desc,None,100,true); val parsed=ArchiveExpression.parse(query.expression)
      val texts=parsed.textOperands.map(ArchiveVector(_,east))
      recorded.taken()
      assertEquals(index.browse("a",query,parsed,texts).rows.size,2)
      // What the request sent from the first of its statements that a builder names to the last, every statement
      // of it. The product's builder of a list's statement names the two page statements: with the operand's leg
      // through the space's index, and with the leg exact. The count of the leg's visible set has no builder
      // (PostgresArchiveIndex.visibleCount builds it and sends it in one): it is told by exclusion, the one
      // statement that no builder names, between the two, whatever its text.
      def page(passes: Map[Int,LegPass]): String = PieceStatements.text(index.statement("a",query,parsed,texts,None,Some(space),passes).text)
      val (through,exactly)=(page(Map.empty),page(Map(0 -> LegPass.Exact)))
      assertNotEquals(through,exactly,"the page statement with the operand's leg exact is another than the one with the leg through the index")
      val sent=recorded.taken().map(PieceStatements.text).map(statement => (if(statement==through) "operand through the index" else if(statement==exactly) "operand exactly" else unnamed) -> statement)
      val named=sent.indices.filter(place => sent(place)._1!=unnamed)
      val shown=sent.map((kind,statement) => s"\n  $kind: ${statement.take(240)}").mkString
      assertEquals(named.headOption.toList.flatMap(from => sent.slice(from,named.last+1).map(_._1)),List("operand through the index",unnamed,"operand exactly"),
        s"the pass through the space's index, the count, and the page once more; what was sent, a statement a line:$shown")
    }
  }}

  test("N2, SV.R10: the rows of a leg through the index are of the sessions that the reader's search reaches and of no other: more pieces than a window holds of another owner, nearer to the query and one of them of the reader's own text, leave the reader's one piece the leg's one row; a filter and a scope each leave out a session of the reader's own with that text") { text { (store,space) =>
    val shared="a text that two owners and three sessions have"
    val foreign=publish(store,"c","hidden",(shared -> vector(0.001,0.0)) :: spread("hidden",SearchPolicy.candidatesPerLeg+100,0.002,0.2))
    val kept=publish(store,"a","kept",List(shared -> vector(0.3,0.0)))
    val left=publish(store,"a","left",List(shared -> vector(0.3,1.0)))
    store.db.transaction(c => Sql.exec(c,"ANALYZE"))
    assertEquals(store.textVectors.count(_._2==StoredVector.key(shared)),2,"a vector of the text for each of its owners")
    val own=(pieces(store,kept)++pieces(store,left)).toSet
    assertEquals(own.size,2)
    assertEquals(window(store,"a",semantic,east,None).toSet,own)
    assertEquals(window(store,"a",meaning(SearchMode.Semantic,none.copy(project=Some("kept"))),east,None),pieces(store,kept))
    assertEquals(window(store,"a",semantic,east,Some(List(left).mkString("{",",","}"))),pieces(store,left))
    assertEquals(window(store,"a",meaning(SearchMode.Hybrid,none),east,None).toSet,own,"the hybrid leg")
    // The page of the same statement: the count of the leg's rows beside the count of its sessions.
    val built=leg(store,"a",meaning(SearchMode.Semantic,none.copy(project=Some("kept"))),east,None)
    val page=store.search.pageStatement(built,semantic)
    assertEquals(store.db.transaction { c => SemanticLeg.configure(c,SemanticLegBudget.production); Sql.rows(c,page.sql,page.args*)(r => (r.getInt("total"),r.getLong("ann_rows"),r.getObject("session_id",classOf[UUID]))) },List((1,1L,kept)))
    val found=store.search.search("a",semantic,Some(east))
    assertEquals((found.hits.map(_.session.id).toSet,found.total),(Set(kept,left),2))
    assertEquals(store.search.search("c",semantic,Some(east)).hits.map(_.session.id),List(foreign))
  }}

  test("SV.R10: the predicate stands before the limit: an entry's pieces that the reader's filter leaves out take no place of its pieces that the filter admits: of one text of an owner in two sessions of two projects, as many pieces in each as a window holds, a filter by the project of the session that is later in the order of ties leaves the leg that session's pieces, all of them: by meaning alone in that order, and in hybrid mode, where the leg's rows are a join's and have no order of their own, as a set") { text { (store,space) =>
    val each=SearchPolicy.candidatesPerLeg
    // Two sessions of owner a in two projects, each with a window's number of pieces of the one text: one entry of
    // the space's index, of twice as many pieces as the leg's limit.
    val projects=List("one","other").map { project =>
      val base=Fixtures.snapshot()
      store.postgres.ingest("a",base.copy(metadata=base.metadata.copy(project=Some(project),tags=Nil))).sessionId -> project
    }.toMap
    val claims=List.fill(2)(store.postgres.claim(Set(store.config.profile),ClaimScope.Owner("a"),300).get)
    assertEquals(claims.map(_.sessionId).toSet,projects.keySet)
    claims.foreach(claim => store.storePublication(claim,List.tabulate(each)(_ => IndexedChunk(Chunk(UUID.randomUUID(),claim.sessionId,"a text of two windows of pieces","synthetic",Nil,Nil,0.0),east))))
    store.db.transaction(c => Sql.exec(c,"ANALYZE"))
    assertEquals(store.textVectors.size,1,"one vector for the text")
    // The order of ties begins with the session's id: which of the two sessions is the later one is read from the
    // ids that they were given, and the filter names that session's project. The entry's first pieces in the order
    // of ties, as many as the limit, are then all of the session that the filter leaves out.
    val List(earlier,later)=projects.keys.toList.sortBy(_.toString)
    assertEquals(store.db.transaction(c => Sql.rows(c,"SELECT DISTINCT session_id FROM ch_search_chunks ORDER BY session_id")(_.getObject(1,classOf[UUID]))),List(earlier,later),"as PostgreSQL orders the two ids")
    val admitted=pieces(store,later)
    assertEquals((pieces(store,earlier).size,admitted.size),(each,each))
    List(SearchMode.Semantic,SearchMode.Hybrid).foreach { mode =>
      val held=window(store,"a",meaning(mode,none.copy(project=Some(projects(later)))),east,None)
      assertEquals(held.size,each,s"$mode: the leg's rows are as many as the filter admits of the entry's pieces, up to the limit")
      // By meaning alone the relation that holds the leg's rows is the nearest statement itself, which orders
      // them: they are all at one distance here, so they come in the order of ties. In hybrid mode that relation
      // is the nearest statement joined to the words (`ann` of PieceRetrieval.candidates), and a join gives its
      // rows in no order of its own: the rule is which pieces take the window's places. Its rows are compared as
      // a set, which with their number says that each piece of the admitted session is there once.
      if(mode==SearchMode.Semantic) assertEquals(held,admitted,s"$mode: every row is of the session that the filter admits, in the order of ties, and none of the other")
      else assertEquals(held.toSet,admitted.toSet,s"$mode: the rows are the pieces of the session that the filter admits, each of them, and none of the other")
    }
    val found=store.search.search("a",meaning(SearchMode.Semantic,none.copy(project=Some(projects(later)))),Some(east))
    assertEquals((found.hits.map(_.session.id),found.total),(List(later),1))
  }}

  /** Two sessions of owner a with one text, published under the fixture's space, of the form `first`: the one that
    * will wait with the vector nearest to the query, the other with a farther one. Then the store as the process
    * under another space of the same dimensions has it, that space registered in the form `second`: there the one is
    * embedded again, with the farther vector, and the other waits, its job failed. `run` is given the first store,
    * the second, the embedded session and the waiting one. */
  private def changed(first: SpaceForm,second: SpaceForm)(run: (PostgresStore,PostgresStore,UUID,UUID) => Unit): Unit = PostgresAdapter.database(Fixtures.config(),first) { store =>
    import EmbeddingSpaceSearchCases.{far,near,unmatched}
    def same(): UUID = store.postgres.ingest("a",WindowReuseFixtures.request(List(WindowReuseFixtures.message("m0",0,"one text in two sessions of two spaces")))).sessionId
    def claims(process: PostgresStore): Iterator[Claim] = Iterator.continually(process.postgres.claim(Set(process.config.profile),ClaimScope.Owner("a"),300)).takeWhile(_.nonEmpty).flatten
    def publish(process: PostgresStore,taken: Claim,accepted: List[Double]): Unit =
      assert(process.postgres.publish(taken,Fragments.split(taken.messages.decoded).map(chunk => IndexedChunk(chunk.copy(sessionId=taken.sessionId),accepted))))
    val (embedded,waiting)=(same(),same())
    claims(store).foreach(taken => publish(store,taken,if(taken.sessionId==waiting) near else far))
    val next=store.under(EmbeddingSpaceCases.space(store.config,"space-2"),second)
    assertEquals((store.form,next.form),(first,second))
    claims(next).foreach(taken => if(taken.sessionId==embedded) publish(next,taken,far) else next.postgres.fail(taken,unmatched,IndexingStage.Annotation))
    assertEquals(next.search.embeddingProgress("a"),EmbeddingProgress(1,0,1))
    run(store,next,embedded,waiting)
  }
  /** What no leg, ranking, count or total of the store's configured space holds: the waiting session's piece. */
  private def embeddedAlone(store: PostgresStore,embedded: UUID,waiting: UUID,clue: String): Unit = {
    import EmbeddingSpaceSearchCases.near
    val own=store.db.transaction(c => Sql.rows(c,"SELECT s.id FROM ch_search_chunks s JOIN ch_index_profiles p ON p.profile=s.profile WHERE s.session_id=? AND p.embedding_space=?",embedded,EmbeddingSpaceDescriptor.from(store.config.embedding).id)(_.getObject(1,classOf[UUID])))
    assertEquals(own.size,1,clue)
    List(SearchMode.Semantic,SearchMode.Hybrid).foreach { mode =>
      assertEquals(window(store,"a",meaning(mode,none),near,None),own,s"$clue: the leg through the index, $mode")
      List(SessionScope.none,SessionScope(List(embedded,waiting),Nil)).foreach { scope =>
        val found=store.search.search("a",meaning(mode,none),scope,Some(near),ReadBudget.unrestricted)
        assertEquals((found.hits.map(_.session.id),found.total,found.hits.map(_.chunks.map(_.id))),(List(embedded),1,List(own)),s"$clue: $mode $scope")
      }
    }
    assertEquals(store.search.searchLegacy("a",semantic,Some(near)).hits.map(_.session.id),List(embedded),s"$clue: the oracle")
    val page=browse(store.archiveIndex,"mode:semantic anything",near)
    assertEquals((page.rows.map(_.head.id),page.total),(List(embedded),1L),s"$clue: an Archive operand")
    assertEquals(operandRows(store,operand(store,"mode:semantic anything",near)).map(_._1),own,s"$clue: the operand's leg")
  }
  /** A reference of each search row of `session` in the reference table of `space`, under the key of the row's text
    * and its owner a, whose vector the space has: what only the test of a row's profile keeps out of a leg. */
  private def referredFrom(store: PostgresStore,space: StoredVector.Text,session: UUID): Unit = store.db.transaction { c =>
    assertEquals(Sql.exec(c,s"INSERT INTO ${space.pieces}(chunk,owner,text_key) SELECT s.id,'a',sha256(convert_to(ch.value->>'text','UTF8')) FROM ch_search_chunks s JOIN ch_chunks ch ON ch.id=s.id WHERE s.session_id=? AND NOT EXISTS(SELECT 1 FROM ${space.pieces} r WHERE r.chunk=s.id)",session),1)
  }
  private def textSpace(store: PostgresStore): StoredVector.Text = PostgresAdapter.stored(store.db,store.config) match { case space: StoredVector.Text => space; case other => fail(s"the configured space is $other") }

  test("N1, SV.R14: between two spaces of the form text, a waiting session's piece of a text that an embedded session also has, nearer to the query, is in no window, ranking, count or total; nor is it once its search row has a reference to the text's vector in the configured space's own table") { changed(SpaceForm.Text,SpaceForm.Text) { (first,second,embedded,waiting) =>
    embeddedAlone(second,embedded,waiting,"both spaces of the form text")
    // The same key is in both spaces' tables, each with the vector of its own space.
    val key=StoredVector.key("one text in two sessions of two spaces")
    assertEquals((first.textVectors,second.textVectors),(Set(("a",key)),Set(("a",key))))
    referredFrom(second,textSpace(second),waiting)
    embeddedAlone(second,embedded,waiting,"the waiting session's row referred from the configured space's table")
    first.breaking()
  }}

  test("N1, SV.R14: with the configured space of the form text and a waiting session of a space of the form piece, and the reverse, the waiting session's piece is in no window, ranking, count or total") {
    changed(SpaceForm.Piece,SpaceForm.Text) { (first,second,embedded,waiting) =>
      embeddedAlone(second,embedded,waiting,"a waiting session of a space of the form piece")
      referredFrom(second,textSpace(second),waiting)
      embeddedAlone(second,embedded,waiting,"its row, which holds a vector, referred from the configured space's table")
      first.breaking()
    }
    changed(SpaceForm.Text,SpaceForm.Piece) { (_,second,embedded,waiting) => embeddedAlone(second,embedded,waiting,"a waiting session of a space of the form text, the configured one of the form piece") }
  }

  test("N3, SV.R10: a staged piece, which has a reference and no search row, is in no window, whatever its vector") { text { (store,space) =>
    val served=publish(store,"a","served",List("a served text" -> vector(0.5,0.0)))
    // A publication of the same owner stopped between its pieces and its search rows: its vectors are the nearest.
    store.postgres.ingest("a",ProblemPublicationFixtures.request(List("a staged text","another staged text")))
    val claim=ArchiveStateFixtures.claim(store,"a")
    val built=ProblemPublicationFixtures.oneProblem(claim)
    val rows=ProblemsPublication.rows(new ProblemsPublication(built.chunks.map(_.copy(vector=east)),built.passages,built.spans,built.links,built.context))
    store.failing(StoreFault(StoreOperation.SearchEntries(0),StorageFailureClass.DeadlineExceeded,FaultEffect.Refused,1))
    intercept[StorageFailure](store.postgres.publishProblems(claim,rows))
    val staged=store.staged(claim.jobId).getOrElse(fail("the stopped publication staged nothing"))
    val (references,searchRows)=store.db.transaction(c => Sql.one(c,s"SELECT (SELECT count(*) FROM ${space.pieces} r JOIN ch_chunks ch ON ch.id=r.chunk WHERE ch.generation=?),(SELECT count(*) FROM ch_search_chunks WHERE generation=?)",staged,staged)(r => (r.getInt(1),r.getInt(2))).get)
    assertEquals((references,searchRows),(2,0))
    assertEquals(store.textVectors.size,3)
    List(SearchMode.Semantic,SearchMode.Hybrid).foreach { mode =>
      assertEquals(window(store,"a",meaning(mode,none),east,None),pieces(store,served),mode.toString)
      val found=store.search.search("a",meaning(mode,none),Some(east))
      assertEquals((found.hits.map(_.session.id),found.total),(List(served),1),mode.toString)
    }
    assertEquals(browse(store.archiveIndex,"mode:semantic anything",east).rows.map(_.head.id),List(served))
  }}

  test("N8, SV.R10: the window of a query at a text that 330 pieces of one owner have, among 100 pieces of other texts, holds all 430") { text { (store,space) =>
    val repeated=List.fill(330)("a text of 330 pieces" -> east)
    val sessions=List(publish(store,"a","repeated",repeated.take(165)),publish(store,"a","repeated",repeated.drop(165)),publish(store,"a","others",spread("other",100,0.05,1.2)))
    store.db.transaction(c => Sql.exec(c,"ANALYZE"))
    assertEquals(store.textVectors.size,101,"one vector for the repeated text")
    val all=sessions.flatMap(pieces(store,_))
    assertEquals(all.size,430)
    val held=window(store,"a",semantic,east,None)
    assertEquals((held.size,held.toSet),(430,all.toSet))
    val found=store.search.search("a",semantic,Some(east))
    assertEquals((found.hits.map(_.session.id).toSet,found.total),(sessions.toSet,3))
  }}

  test("SV.R10: a text with 1,200 visible pieces nearest to the query fills the window with its first 1,000 in the order of exact ties, session, place and id, whatever the order in which they were stored, and no piece of the next text is in it") { text { (store,space) =>
    val each=400
    // Three sessions of one text, their publications made in the descending order of the sessions' ids.
    val ingested=List.fill(3)(store.postgres.ingest("a",Fixtures.snapshot()).sessionId)
    val claims=List.fill(3)(store.postgres.claim(Set(store.config.profile),ClaimScope.Owner("a"),300).get)
    assertEquals(claims.map(_.sessionId).toSet,ingested.toSet)
    claims.sortBy(_.sessionId.toString).reverse.foreach { claim =>
      store.storePublication(claim,List.tabulate(each)(index => IndexedChunk(Chunk(UUID.randomUUID(),claim.sessionId,"a text of 1,200 pieces","synthetic",Nil,Nil,0.0),east)))
    }
    val next=publish(store,"a","next",spread("next",50,0.1,0.4))
    store.db.transaction(c => Sql.exec(c,"ANALYZE"))
    val ordered=ingested.sortBy(_.toString).flatMap(pieces(store,_))
    assertEquals(ordered.size,3*each)
    val held=window(store,"a",semantic,east,None)
    assertEquals(held.size,SearchPolicy.candidatesPerLeg)
    assertEquals(held,ordered.take(SearchPolicy.candidatesPerLeg),"the first 1,000 of the text's pieces, in the order of exact ties")
    val found=store.search.search("a",semantic,Some(east))
    assertEquals((found.hits.map(_.session.id).toSet,found.total),(ingested.toSet,3),"the next text's session is in no window")
    assert(!found.hits.map(_.session.id).contains(next))
    // The Archive's operand has the same window.
    assertEquals(operandRows(store,operand(store,"mode:semantic anything",east)).map(_._1).toSet,ordered.take(SearchPolicy.candidatesPerLeg).toSet)
  }}

  test("SV.R12: a visible search row whose reference was removed makes a leg over fewer than 1,000 visible pieces short, and the search is refused unavailable, through Search in both modes and through an Archive operand; with the reference back it is answered") { text { (store,space) =>
    val session=publish(store,"a","main",spread("main",6,0.1,0.5))
    val victim=pieces(store,session).head
    val (owner,key)=store.db.transaction(c => Sql.one(c,s"DELETE FROM ${space.pieces} WHERE chunk=? RETURNING owner,encode(text_key,'hex')",victim)(r => (r.getString(1),r.getString(2))).get)
    List(SearchMode.Semantic,SearchMode.Hybrid).foreach(mode => unavailable(store.search.search("a",meaning(mode,none),Some(east)),mode.toString))
    unavailable(browse(store.archiveIndex,"mode:semantic anything",east),"an Archive operand")
    // Under a restriction the Archive counts first and ranks the set exactly, with no scan of the index: the
    // refusal of a ranking that returned fewer pieces than were counted has that route's own detail.
    unavailable(browse(store.archiveIndex,"project:main mode:semantic anything",east),"an Archive operand under a restriction that admits the session",SemanticLeg.unrankedDetail)
    assertEquals(store.search.search("a",SearchQuery("",SearchMode.Lexical,none,100,0),None).total,1,"the lexical mode reads no vector")
    store.db.transaction(c => Sql.exec(c,s"INSERT INTO ${space.pieces}(chunk,owner,text_key) VALUES(?,?,decode(?,'hex'))",victim,owner,key))
    assertEquals(store.search.search("a",semantic,Some(east)).total,1)
    assertEquals(browse(store.archiveIndex,"mode:semantic anything",east).total,1L)
  }}

  test("SV.R10: the plan of a leg through the index of a space of the form text is the ordered one, for Search in both modes and for an Archive operand, planned for the bound values and as a generic plan: under the limit a nested loop over the scan of the space's vector index, an entry's pieces sorted inside the loop, no sort above the limit; an Archive operand's set of sessions is made once a statement") { text { (store,space) =>
    // Two owners' texts in the one index, the reader's own in two sessions; a third of the reader's pieces repeat a text.
    publish(store,"c","hidden",spread("hidden",800,0.01,1.0))
    publish(store,"a","main",spread("main",600,0.02,1.1))
    publish(store,"a","main",spread("main",300,0.02,1.1)++spread("more",300,0.03,1.2))
    // The fixture's statistics are those of its rows before a statement is explained.
    store.db.transaction(c => Sql.exec(c,"ANALYZE"))
    val filtered=none.copy(project=Some("main"))
    List(false,true).foreach { generic =>
      List(meaning(SearchMode.Semantic,none),meaning(SearchMode.Semantic,filtered),SearchQuery("needle",SearchMode.Hybrid,none,100,0)).foreach { q =>
        val built=leg(store,"a",q,east,None)
        val entries=ordered(ran(store,built.sql+" SELECT count(*) FROM ann",built.args,generic),"ann",space,s"$q, generic $generic")
        assert(entries>1,s"$q, generic $generic: $entries entries")
      }
      val archive=operand(store,"project:main mode:semantic anything",east)
      val plan=ran(store,archive.text,archive.args,generic)
      val entries=ordered(plan,"a0",space,s"an Archive operand, generic $generic")
      assert(entries>1,s"an Archive operand, generic $generic: $entries entries")
      // The sessions that the operand's rows are tested against: read from the corpus once, however many entries.
      val relation=RankedSearches.nodes(plan).find(_.hcursor.get[String]("Subplan Name").toOption.contains("CTE a0")).get
      val sets=below(relation).filter(node => node.hcursor.get[String]("CTE Name").toOption.contains("corpus"))
      assertEquals(sets.map(_.hcursor.get[Double]("Actual Loops").toOption),List(Some(1.0)),s"generic $generic\n$plan")
    }
  }}

  test("SV.R11: the exact pass of a leg and a scope's ranking, in a space of the form text, take their order from no vector index: every visible piece's distance is computed and the pieces are sorted, for Search in both modes, under a scope, and for an Archive operand, planned for the bound values and as a generic plan, also where the planner is told that a sort costs everything") { text { (store,space) =>
    // The index's order of entries is approximate, and a scan of it ends at its budget: a pass that took its order
    // from it would be the first pass again. The stored type is the index's own, so the order of the distance alone
    // is one that the index could give; the statement computes the distance behind a fence, and sorts.
    publish(store,"c","hidden",spread("hidden",300,0.01,1.0))
    val session=publish(store,"a","main",spread("main",600,0.02,1.1))
    store.db.transaction(c => Sql.exec(c,"ANALYZE"))
    val stored=Some(PostgresAdapter.stored(store.db,store.config))
    def indexScans(plan: String): List[String] = RankedSearches.nodes(plan).flatMap(_.hcursor.get[String]("Index Name").toOption).filter(_==space.index)
    /** The statement's plan, as the planner chooses it and where it is told to avoid a sort at any cost. */
    def plans(sql: String,args: List[Sql.Param],generic: Boolean): List[String] = List(ran(store,sql,args,generic),ranWith(store,sql,args,generic,"SET LOCAL enable_sort = off"))
    val scope=Some(List(session).map(_.toString).mkString("{",",","}"))
    for(generic <- List(false,true)) {
      for(q <- List(semantic,SearchQuery("needle",SearchMode.Hybrid,none,100,0)); within <- List(None,scope)) {
        val built=store.search.statement("a",q,Some(east),stored,LegPass.Exact,within)
        plans(built.sql+" SELECT count(*) FROM ann",built.args,generic).foreach(plan => assertEquals(indexScans(plan),Nil,s"$q, scope $within, generic $generic\n$plan"))
        // The exact pass has every visible piece of the reader, to the window's bound.
        assertEquals(store.db.transaction { c => SemanticLeg.configure(c,SemanticLegBudget.production); Sql.one(c,built.sql+" SELECT count(*) FROM ann",built.args*)(_.getInt(1)) },Some(600),s"$q, scope $within")
      }
      val query=ArchiveQuery("project:main mode:semantic anything",ArchiveSort.LastTimestamp,SortDirection.Desc,None,100,true); val parsed=ArchiveExpression.parse(query.expression)
      val archive=store.archiveIndex.statement("a",query,parsed,parsed.textOperands.map(ArchiveVector(_,east)),None,stored,Map(0 -> LegPass.Exact))
      plans(archive.text,archive.args,generic).foreach(plan => assertEquals(indexScans(plan),Nil,s"an Archive operand, generic $generic\n$plan"))
    }
  }}

  test("SV.R13, SV.R15: a search of a space of the form text sets the scan as one of a space of the form piece does, and a query's vector that is refused sends no statement of a leg") {
    /** One session of reader a in `store` and a search by meaning of it, under a first pass of one tuple, on a pool
      * that records: what the search sent ([[vectorStatements]]). `after` goes on with that search on that pool. */
    def searched(store: PostgresStore)(after: (PostgresSearch,RecordedStatements) => Unit): List[String] = {
      publish(store,"a","main",spread("main",5,0.1,0.5))
      val recorded=new RecordedStatements
      Using.resource(Database.withFactory(store.config,IndexProfileCatalog.current(store.config),recorded)) { db =>
        val search=new PostgresSearch(db,new PostgresArchive(db,store.config),store.config,SemanticLegBudget(1,50,10000,64,5000,SemanticLegBudget.gatePieces,50,50),LexicalRanking.production)
        recorded.taken()
        assertEquals(search.search("a",semantic,Some(east)).total,1)
        val sent=vectorStatements(recorded.taken())
        after(search,recorded)
        sent
      }
    }
    /** The settings of the index's scan among `sent`. */
    def scan(sent: List[String]): List[String] = sent.filter(setsScan)
    var ofText=List.empty[String]
    text { (store,space) =>
      ofText=searched(store) { (search,recorded) =>
        List(List(1.0,0.0),List(0.0,0.0,0.0),List(Double.NaN,0.0,0.0),List(1e39,0.0,0.0)).foreach { refused =>
          assertEquals(intercept[DomainError](search.search("a",semantic,Some(refused))).code,"invalid",refused.toString)
          assertEquals(vectorStatements(recorded.taken()).filter(statement => statement.contains(space.vectors) || statement.contains("ch_search_chunks")),Nil,refused.toString)
        }
      }
      assert(ofText.exists(_.contains(space.vectors)),ofText.toString)
    }
    // The same session and the same search in a space of the form piece.
    var ofPiece=List.empty[String]
    PostgresAdapter.database(Fixtures.config(),SpaceForm.Piece)(store => ofPiece=searched(store)((_,_) => ()))
    assert(scan(ofPiece).nonEmpty,s"a search of a space of the form piece sets the scan: $ofPiece")
    assertEquals(scan(ofText),scan(ofPiece))
  }

  test("SV.R10, SV.R15: an Archive operand's distance is the cosine distance between the stored 2-byte vector and the query's vector as the server converts it, through the index and in the exact pass, and its sessions are ranked by it") { text { (store,space) =>
    // Stored vectors whose direction a 2-byte unit vector holds exactly (A14), each in a session of its own; a query
    // that the rounding moves.
    val stored=List(List(1.0,0.0,0.0),List(0.5,0.5,0.0),List(0.0,1.0,0.0),List(0.0,0.0,1.0))
    val sessions=stored.zipWithIndex.map((accepted,index) => publish(store,"a","main",List(s"a text of its own $index" -> accepted)))
    val asked=List(100000.0,33333.0,0.0)
    val converted=space.query(asked).toList.map(_.toDouble)
    def distance(of: List[Double]): Double = 1.0-of.zip(converted).map(_*_).sum/math.sqrt(of.map(v => v*v).sum*converted.map(v => v*v).sum)
    val expected=sessions.zip(stored).map((session,accepted) => pieces(store,session).head -> distance(accepted)).sortBy(_._2)
    val rows=operandRows(store,operand(store,"mode:semantic anything",asked))
    assertEquals(rows.map(_._1),expected.map(_._1))
    rows.zip(expected).foreach { case ((piece,found),(_,wanted)) => assert(math.abs(found-wanted)<1e-6,s"$piece: $found, not $wanted") }
    // Ranked by relevance, the page has the sessions nearest first.
    val query=ArchiveQuery("mode:semantic anything",ArchiveSort.LastTimestamp,SortDirection.Desc,None,100,true); val parsed=ArchiveExpression.parse(query.expression)
    assertEquals(store.archiveIndex.browse("a",query,parsed,parsed.textOperands.map(ArchiveVector(_,asked))).rows.map(_.head.id),expected.map((piece,_) => sessions(sessions.indexWhere(session => pieces(store,session).contains(piece)))))
    // The exact pass of a leg that came back short has the same distances: a budget whose first pass is one entry.
    val exact=new PostgresArchiveIndex(store.db,store.postgres,store.config,SemanticLegBudget(1,50,10000,64,5000,SemanticLegBudget.gatePieces,50,50))
    assertEquals(exact.browse("a",query,parsed,parsed.textOperands.map(ArchiveVector(_,asked))).rows.map(_.head.id).toSet,sessions.toSet)
  }}

  test("SV.R10, a leg's readers: the witnesses of a page's row are the session's pieces nearest by their stored distances, in that order, where the pieces are equal for the index, which returns them in an order that it does not define") { text { (store,space) =>
    // 120 unit vectors at one angle from the query (a cosine of 0.5625, which a 2-byte float holds), turned about it.
    // The index orders an entry by the inner product of the value that it holds and the query's, here the first
    // component alone: all are equal for it. Their stored distances differ, by the rounding of the other two.
    val count=120; val side=math.sqrt(1-0.5625*0.5625)
    val sessions=List("first","second","third").map(ring => publish(store,"a","main",List.tabulate(count)(turn => s"a piece of the $ring ring $turn" -> List(0.5625,side*math.cos(turn*2.399),side*math.sin(turn*2.399)))))
    val asked=List(1.0,0.0,0.0)
    val compared=space.query(asked).mkString("[",",","]")
    // By the stored values: every entry is equal for the index; and each session's pieces, sorted here by the
    // statement's distance, the place and the id, as the contract orders a row's witnesses.
    val nearest=store.db.transaction { c =>
      assertEquals(Sql.one(c,s"SELECT count(DISTINCT l2_normalize(v.embedding) <#> ?::${space.parameter}),count(*) FROM ${space.vectors} v",compared)(r => (r.getInt(1),r.getInt(2))),Some((1,3*count)))
      sessions.map { session =>
        val rows=Sql.rows(c,s"SELECT v.embedding <=> ?::${space.parameter},sc.ordinal,sc.id::text FROM ch_search_chunks sc${space.referred("sc.id")} WHERE sc.session_id=?",compared,session)(r => (r.getDouble(1),r.getInt(2),r.getString(3)))
        assertEquals((rows.size,rows.map(_._1).distinct.size>count/2),(count,true),"the pieces of a ring are at many distances")
        session -> rows.sorted.take(ArchiveSearchPolicy.maximumMatches).map(row => s"m${row._2}")
      }.toMap
    }
    val query=ArchiveQuery("mode:semantic anything",ArchiveSort.LastTimestamp,SortDirection.Desc,None,ArchiveSearchPolicy.maximumPageSize,true); val parsed=ArchiveExpression.parse(query.expression)
    val found=store.archiveIndex.sourceSearch("a",query,parsed,SearchTexts.of(query,parsed).map(ArchiveVector(_,asked)),ReadBudget.unrestricted)
    assertEquals(found.page.rows.map(_.head.id).toSet,sessions.toSet)
    found.page.rows.zip(found.evidence).foreach((row,evidence) => assertEquals(evidence.matches.map(_.span.messageId),nearest(row.head.id),s"the witnesses of ${row.head.id}"))
  }}
}
