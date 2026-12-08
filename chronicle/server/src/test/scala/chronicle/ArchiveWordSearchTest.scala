package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.*
import io.circe.Json
import java.sql.Connection
import java.util.UUID
import scala.concurrent.duration.*

/** The word part of a text operand in the archive's default mode, on PostgreSQL (word-search specification, sections 7
  * and 8): which sessions an operand's words select, through the published pieces' word lists and the heads' metadata
  * lists, and which statements read those lists.
  *
  * A case that asserts membership arranges that no window selects the session under test: one session of the reader
  * ([[filler]]) holds more pieces than a window, each nearer to every operand's vector than any piece under test. What
  * a hybrid search returns beside that session was selected by words alone, and each case first asserts that an operand
  * no text holds returns that session and nothing else.
  *
  * PostgreSQL only: stemming, the stop list and the cut at a change of case are this store's rule. What every store
  * keeps of the word part is ArchiveIndexContract's. */
final class ArchiveWordSearchTest extends munit.FunSuite {
  override val munitTimeout=5.minutes
  /** The vector of every operand. */
  private val west=List(-1.0,0.0,0.0)
  /** The vector of the pieces under test that a case publishes itself: the farthest from every operand's. */
  private val east=List(1.0,0.0,0.0)
  private val beyondWindow=200
  private val absent="absentterm"
  private def database(run: PostgresStore => Unit): Unit = PostgresAdapter.database(Fixtures.config())(run)
  private def snapshot(title: String,texts: List[String]): IngestRequest = {
    val base=Fixtures.snapshot()
    val messages=texts.zipWithIndex.map((text,index) => Message(s"m$index",None,"user",text,None,index))
    val raw=messages.map(message => Json.obj("id"->Json.fromString(message.id),"text"->Json.fromString(message.text)).noSpaces+"\n").mkString
    base.copy(metadata=base.metadata.copy(title=title,tags=Nil),messages=messages,files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
  }
  private def claim(s: PostgresStore,owner: String,session: UUID): Claim = {
    val taken=s.postgres.claim(Set(s.config.profile),ClaimScope.Owner(owner),300).get
    assertEquals(taken.sessionId,session)
    taken
  }
  /** One piece a message, each with `east`. */
  private def pieces(session: UUID,request: IngestRequest,summary: String,tags: List[String]): List[IndexedChunk] =
    Fragments.split(request.messages).map(chunk => IndexedChunk(chunk.copy(sessionId=session,summary=summary,tags=tags),east))
  private def publish(s: PostgresStore,owner: String,request: IngestRequest): UUID = {
    val session=s.postgres.ingest(owner,request).sessionId
    assert(s.postgres.publish(claim(s,owner,session),pieces(session,request,"",Nil)))
    session
  }
  /** A session of reader a with more pieces than a window holds, each within 0.00001 of every operand's vector. */
  private def filler(s: PostgresStore): UUID = {
    val session=s.postgres.ingest("a",snapshot("filler",List("filler"))).sessionId
    s.storePublication(claim(s,"a",session),List.tabulate(SearchPolicy.candidatesPerLeg+beyondWindow)(index =>
      IndexedChunk(Chunk(UUID.randomUUID(),session,"filler","filler",Nil,Nil,0.0),List(-1.0,(index+1)*0.00001,0.0))))
    session
  }
  private def literal(operand: String): String = Json.fromString(operand).noSpaces
  private def query(expression: String): ArchiveQuery = ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,100,false)
  private def vectors(parsed: ParsedArchiveExpression): List[ArchiveVector] = if(parsed.mode==SearchMode.Lexical) Nil else parsed.textOperands.map(ArchiveVector(_,west))
  private def rows(s: PostgresStore,expression: String): List[ArchiveRow] = {
    val parsed=ArchiveExpression.parse(expression)
    s.archiveIndex.browse("a",query(expression),parsed,vectors(parsed)).rows
  }
  /** The corpus of a membership case: the filler, which the window of every operand selects and nothing else. */
  private final class Corpus(val s: PostgresStore) {
    val filler: UUID = ArchiveWordSearchTest.this.filler(s)
    def windowAlone(): Unit = assertEquals(rows(s,absent).map(_.head.id),List(filler),"the window of an operand selects the filler alone")
    /** The sessions an expression selects beside the filler. */
    def found(expression: String): Set[UUID] = rows(s,expression).map(_.head.id).toSet-filler
    def row(expression: String,session: UUID): ArchiveRow = rows(s,expression).find(_.head.id==session).getOrElse(fail(s"$expression does not select the session"))
  }
  /** The stored form of the vectors of the store's configured space, by which a statement with a window is built. */
  private def stored(s: PostgresStore): Option[StoredVector] = Some(PostgresAdapter.stored(s.db,s.config))
  private def statement(s: PostgresStore,expression: String): String = {
    val parsed=ArchiveExpression.parse(expression)
    s.archiveIndex.statement("a",query(expression),parsed,vectors(parsed),None,stored(s)).text
  }
  private def count(s: PostgresStore,sql: String,args: Sql.Param*): Int = s.db.transaction(c => Sql.one(c,sql,args*)(_.getInt(1)).get)
  /** Leaves no entry of the word index pending, as ArchiveOneTermCases.settled does and for its reason: what a
    * fixture's last merge of the pending list left decides between the index and a sequential scan of the lists,
    * and a merge by another session while the fixture is written (an autovacuum worker's) moves it. Measured on
    * 2026-12-08 (PostgreSQL 18.7) with the 5,000 passages of the case of the word in every passage: written
    * undisturbed, by one statement, they leave 222 pages pending and the index costs 1,050 against the sequential
    * scan's 1,313; with one merge by a second session while the statement ran, 300, 459 and 508 pages were left
    * and the planner took the sequential scan (index 1,378 at 300 pages). */
  private def settled(s: PostgresStore): Unit = s.db.transaction { c => Sql.exec(c,"SELECT gin_clean_pending_list(?::regclass)",Database.wordIndex); () }
  private def published(s: PostgresStore,owner: String,session: UUID): ContentView = { val view=s.postgres.session(owner,session).view; assert(view.generationId.nonEmpty); view }
  private val generic="force_generic_plan"
  private val automatic="auto"
  /** The plan of a statement as a prepared statement of the connection's session under the plan cache mode given, for
    * the rest of the transaction: planned, not executed. Under `force_generic_plan` it is the plan that serves every
    * execution, in which no argument is a constant. */
  private def preparedPlan(c: Connection,sql: ArchiveSql,mode: String): String = {
    val pieces=sql.text.split("\\?",-1).toList
    assertEquals(pieces.size-1,sql.args.size,"every question mark of the statement is a parameter")
    val numbered=pieces.head+pieces.tail.zipWithIndex.map((piece,index) => s"$$${index+1}$piece").mkString
    def constant(value: Sql.Param): String = value match {
      case text: String => "'"+text.replace("'","''")+"'"
      case id: UUID => s"'$id'"
      case other => other.toString
    }
    Sql.exec(c,"PREPARE ch_test_page AS "+numbered)
    try {
      Sql.exec(c,s"SET LOCAL plan_cache_mode = $mode")
      Sql.rows(c,s"EXPLAIN EXECUTE ch_test_page(${sql.args.map(constant).mkString(",")})")(_.getString(1)).mkString("\n")
    } finally Sql.exec(c,"DEALLOCATE ch_test_page")
  }

  test("specified: hybrid finds an operand's words or its parts as a phrase, in a path, a file name and a camel-case name, and not a part of a word") { database { s =>
    val corpus=new Corpus(s); import corpus.found
    def stored(text: String): UUID = publish(s,"a",snapshot("stored",List(text)))
    val dotted=stored("see chronicle.ArchiveIndex here"); val prefixed=stored("PostgresArchiveIndex"); val file=stored("ArchiveIndex.scala"); val snake=stored("archive_index")
    val lower=stored("archiveindex"); val upper=stored("ARCHIVEINDEX"); stored("the archive of an index"); stored("index archive")
    val path=stored("deploy/team-services/gateway_deploy.py"); val spaced=stored("gateway deploy py"); val noted=stored("gateway deploy notes py"); val turned=stored("py gateway deploy"); stored("mygateway")
    val plural=stored("two gateways")
    corpus.windowAlone()
    // R7's table, against every stored form.
    assertEquals(found("ArchiveIndex"),Set(dotted,prefixed,file,snake,lower,upper),"the compound, or its parts as a phrase")
    assertEquals(found("archiveindex"),Set(dotted,file,lower,upper),"the compound alone: a word typed without a change of case has no parts of its own")
    assertEquals(found(literal("Archive Index")),Set(dotted,prefixed,file,snake),"two words: a phrase of the parts")
    assertEquals(found(literal("chronicle.ArchiveIndex")),Set(dotted))
    assertEquals(found(literal("chronicle.archiveindex")),Set(dotted))
    assertEquals(found("chive"),Set.empty[UUID],"a part of a word is no word")
    assertEquals(found(literal("gateway_deploy.py")),Set(path,spaced),"separators are one thing: the phrase stands in the path and between spaces, and nowhere else")
    assertEquals(found("gateway"),Set(path,spaced,noted,turned,plural),"a word inside a path, and by its stem; not inside a longer word")
  }}
  test("specified: the parts of an operand are asked only when the store drops none of them") { database { s =>
    val corpus=new Corpus(s); import corpus.found
    def stored(text: String): UUID = publish(s,"a",snapshot("stored",List(text)))
    val hashed=stored("PostgresArchiveIndex 5e907de146")
    val apart=stored("call to string here"); val compound=stored("call toString here"); val string=stored("a string value")
    val snake=stored("from_json reader"); val camel=stored("fromJson reader")
    stored("for each item"); val each=stored("items.forEach(run)")
    corpus.windowAlone()
    assertEquals(found(literal("ArchiveIndex 5e907de146")),Set(hashed),"found by its parts, with a word that the parser reads as two tokens")
    assertEquals(found("toString"),Set(compound),"`to` is a stop word: the parts are not asked, and `to string` is not found")
    assertEquals(found("to_string"),Set(apart,compound,string),"what was typed is asked as the store reads it: `string`")
    assertEquals(found("fromJson"),Set(camel)); assertEquals(found("from_json"),Set(snake,camel))
    assertEquals(found("for_each"),Set.empty[UUID],"a name made of stop words finds nothing by words")
    assertEquals(found("forEach"),Set(each))
  }}
  test("specified: a replaced piece is not found while it waits for retirement, and a held piece of an earlier origin is") { database { s =>
    import SearchWordsFixtures.{drain,messages,request,worker}
    val corpus=new Corpus(s); import corpus.found
    def holding(generation: UUID,word: String): Int = count(s,"SELECT count(*) FROM ch_search_words WHERE generation=? AND words @@ phraseto_tsquery('english',?)",generation,word)
    // A replaced generation: the second revision is published as a root by the publication alone, without the retirement that follows it.
    val first=snapshot("replaced",List("obsoleteword first"))
    val session=publish(s,"a",first)
    val replaced=published(s,"a",session).generationId.get
    corpus.windowAlone()
    assertEquals(found("obsoleteword"),Set(session))
    val second=snapshot("replaced",List("freshword second")).copy(source=first.source,expectedRevision=1)
    s.postgres.ingest("a",second)
    val taken=claim(s,"a",session)
    assert(s.postgres.publishProblems(taken,ProblemsPublication.rows(TestPublications.from(taken,pieces(session,second,"",Nil)))))
    assertNotEquals(published(s,"a",session).generationId.get,replaced)
    assertEquals((holding(replaced,"obsoleteword"),count(s,"SELECT count(*) FROM ch_generation_retirements WHERE generation=?",replaced)),(1,1),"the replaced piece and its list wait for the retirement")
    assertEquals((found("obsoleteword"),found("freshword")),(Set.empty[UUID],Set(session)))
    // A held piece: the production worker publishes 130 messages as a root and 70 appended ones incrementally; the first
    // 130 pieces stay the root's rows.
    val steady=worker(s.postgres,s.config,false)
    val grown=s.postgres.ingest("a",request(messages(130,"opening kubectl"),None,0)).sessionId
    drain(steady)
    val root=published(s,"a",grown).generationId.get
    s.postgres.ingest("a",request(messages(200,"opening kubectl"),Some(s.postgres.headSnapshot("a",grown).source),1))
    drain(steady)
    val current=published(s,"a",grown).generationId.get
    assertNotEquals(current,root)
    assertEquals((holding(root,"kubectl"),holding(current,"kubectl"),holding(root,"finding150"),holding(current,"finding150")),(1,0,0,1),"the first message's piece is the root's row, an appended one the new generation's")
    assertEquals((found("kubectl"),found("finding150")),(Set(grown),Set(grown)))
    assertEquals(corpus.row("kubectl",grown).matchedView,Some(published(s,"a",grown)))
  }}
  test("specified: a staged piece is not found, nor a superseded one while it waits for retirement") { database { s =>
    import SearchWordsFixtures.{messages,request,worker}
    val corpus=new Corpus(s); import corpus.found
    def uuids(sql: String,args: Sql.Param*): List[UUID] = s.db.transaction(c => Sql.rows(c,sql,args*)(_.getObject(1,classOf[UUID])))
    /** The one summary of the generation's own pieces, which names the window annotated last, as a word. */
    def summaryWord(generation: UUID): String = s.db.transaction(c => Sql.rows(c,"SELECT DISTINCT value->>'summary' FROM ch_chunks WHERE generation=?",generation)(_.getString(1))) match {
      case List(summary) => summary.split(' ').last
      case other => fail(s"one summary expected, got $other")
    }
    def holding(generation: UUID,word: String): Int = count(s,"SELECT count(*) FROM ch_search_words WHERE generation=? AND words @@ phraseto_tsquery('english',?)",generation,word)
    // Every appended window changes the summary of the one passage, so an incremental publication writes every piece again.
    val changing=worker(s.postgres,s.config,true)
    val session=s.postgres.ingest("a",request(messages(600,"opening terraform"),None,0)).sessionId
    while(changing.once.unsafeRunSync()) {}
    val origin=published(s,"a",session).generationId.get
    val before=summaryWord(origin)
    corpus.windowAlone()
    assertEquals(found(before),Set(session))
    s.postgres.ingest("a",request(messages(700,"opening terraform"),Some(s.postgres.headSnapshot("a",session).source),1))
    // Staged: the publication stops between two statements of its search rows (SearchWordsStorageTest's device).
    s.db.transaction { c =>
      Sql.exec(c,"CREATE FUNCTION ch_test_stop() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF (SELECT ordinal FROM ch_chunks ch WHERE ch.id=NEW.id)>=500 THEN RAISE EXCEPTION 'stopped'; END IF; RETURN NEW; END $$")
      Sql.exec(c,"CREATE TRIGGER ch_test_stop BEFORE INSERT ON ch_search_chunks FOR EACH ROW EXECUTE FUNCTION ch_test_stop()")
    }
    try assert(changing.once.unsafeRunSync()) finally s.db.transaction(c => Sql.exec(c,"DROP FUNCTION ch_test_stop() CASCADE"))
    val staged=uuids("SELECT generation FROM ch_staged_generations") match { case List(one) => one; case other => fail(s"one staged generation expected, got $other") }
    val after=summaryWord(staged)
    assertNotEquals(after,before)
    assertEquals((published(s,"a",session).generationId.get,holding(staged,after)),(origin,500),"the staged generation's lists hold the new summary's word")
    assertEquals((found(after),found(before)),(Set.empty[UUID],Set(session)))
    // Superseded: the publication completes, and the retirement of the origin's search rows is refused, as a crash
    // after the switch leaves them to the maintenance pass.
    s.db.transaction { c =>
      Sql.exec(c,"CREATE FUNCTION ch_test_keep() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'kept'; END $$")
      Sql.exec(c,s"CREATE TRIGGER ch_test_keep BEFORE DELETE ON ch_search_chunks FOR EACH ROW WHEN (OLD.generation='$origin'::uuid) EXECUTE FUNCTION ch_test_keep()")
    }
    try assert(changing.once.unsafeRunSync()) finally s.db.transaction(c => Sql.exec(c,"DROP FUNCTION ch_test_keep() CASCADE"))
    assertNotEquals(published(s,"a",session).generationId.get,origin)
    assertEquals((holding(origin,before),count(s,"SELECT count(*) FROM ch_search_retirements WHERE origin=?",origin)),(600,1),"the superseded pieces and their lists wait for the retirement")
    assertEquals((found(before),found(after)),(Set.empty[UUID],Set(session)))
  }}
  test("specified: an unpublished head is found in hybrid by a word of its title and not by a word of its text, text newer than a publication only by lexical, an owner whose indexing is off by no text; matchedView of each") { database { s =>
    val corpus=new Corpus(s); import corpus.{found,row}
    // A publication, a head revision after it, and a head without a publication.
    val first=snapshot("granite ledger",List("obsidian memo"))
    val session=publish(s,"a",first)
    val view=published(s,"a",session)
    val other=publish(s,"b",snapshot("feldspar ledger",List("gypsum memo")))
    s.postgres.ingest("a",snapshot("marble ledger",List("pumice memo")).copy(source=first.source,expectedRevision=1))
    val head=s.postgres.ingest("a",snapshot("quartz ledger",List("basalt memo"))).sessionId
    corpus.windowAlone()
    assertEquals((found("quartz"),found("basalt")),(Set(head),Set.empty[UUID]))
    assertEquals((row("quartz",head).matchedView,row("quartz",head).publishedView),(Some(ContentView(1,None)),None),"a metadata value: the head's view")
    assertEquals((found("mode:lexical quartz"),found("mode:lexical basalt")),(Set(head),Set(head)))
    assertEquals((found("obsidian"),found("pumice"),found("marble"),found("granite")),(Set(session),Set.empty[UUID],Set(session),Set.empty[UUID]),"the published piece and the head's title; not the head's text, not the published revision's title")
    assertEquals(row("obsidian",session).matchedView,Some(view),"a piece: the published view")
    assertEquals(row("marble",session).matchedView,Some(ContentView(2,None)),"a metadata value: the head's view")
    assertEquals(row("obsidian OR marble",session).matchedView,Some(view),"a piece and a metadata value: the published view")
    assertEquals((found("mode:lexical pumice"),found("mode:lexical obsidian")),(Set(session),Set.empty[UUID]))
    assertEquals(row("mode:lexical pumice",session).matchedView,Some(ContentView(2,None)))
    // Another owner's session, shared with the reader, while its owner's indexing is on and off.
    s.share("b","a")
    assertEquals((found("gypsum"),found("feldspar")),(Set(other),Set(other)))
    s.chooseIndexing("b",false)
    assertEquals((found("gypsum"),found("feldspar"),found("mode:lexical gypsum")),(Set.empty[UUID],Set.empty[UUID],Set.empty[UUID]))
    assertEquals(found("user:b OR gypsum"),Set(other)); assertEquals(row("user:b OR gypsum",other).matchedView,None)
  }}
  test("specified: hybrid finds a word of a head's title, project, branch and tag, a phrase inside one value and not across two") { database { s =>
    val corpus=new Corpus(s); import corpus.found
    val base=snapshot("Fix gateway_deploy.py",List("unrelated text"))
    val head=s.postgres.ingest("a",base.copy(metadata=base.metadata.copy(project=Some("ponygirls-infra"),gitBranch=Some("agent/ArchiveIndex"),tags=List("flaky test","ci")))).sessionId
    corpus.windowAlone()
    List("gateway","fix",literal("deploy.py"),literal("Fix gateway"),"infra","ponygirls",literal("ponygirls infra"),"ArchiveIndex",literal("archive index"),literal("agent/ArchiveIndex"),"flaky","ci",literal("flaky test")).foreach { operand =>
      assertEquals(found(operand),Set(head),operand)
    }
    List(literal("py ponygirls"),literal("infra agent"),literal("test ci"),literal("index flaky"),"unrelated","gate").foreach { operand =>
      assertEquals(found(operand),Set.empty[UUID],operand)
    }
  }}
  test("specified: an operand without a word selects by its window alone in hybrid; mode:lexical finds it literally") { database { s =>
    val corpus=new Corpus(s)
    val arrow=publish(s,"a",snapshot("stored",List("alpha -> beta")))
    corpus.windowAlone()
    assertEquals(rows(s,literal("->")).map(_.head.id),List(corpus.filler),"no lexical part: the window's sessions and no other")
    assertEquals(corpus.found("mode:lexical "+literal("->")),Set(arrow))
    assertEquals(corpus.found(literal("->")+" OR alpha"),Set(arrow),"beside an operand that has a word")
  }}
  test("specified: the hybrid statement reads no fragment table") { database { s =>
    List("needle","mode:hybrid needle",literal("gateway_deploy.py")+" OR ArchiveIndex","needle AND NOT amber AND project:project",literal("->"),literal("->")+" OR needle").foreach { expression =>
      val text=statement(s,expression)
      assert(!text.contains("ch_archive_fragments") && !text.contains("ch_epoch_fragments"),expression)
    }
  }}
  test("specified: a statement without a hybrid word operand reads no word list") { database { s =>
    val lists=List("ch_search_words","metadata_words","i.words")
    List("","project:project AND NOT tag:x","mode:lexical needle","mode:lexical ab","mode:semantic needle","mode:semantic",literal("->"),literal("->")+" OR "+literal("!=")).foreach { expression =>
      val text=statement(s,expression)
      lists.foreach(name => assert(!text.contains(name),s"$expression names $name"))
    }
    List("needle","ArchiveIndex",literal("->")+" OR needle","project:project AND NOT needle").foreach { expression =>
      val text=statement(s,expression)
      lists.foreach(name => assert(text.contains(name),s"$expression does not name $name"))
    }
    // mode:lexical keeps its fragment tables.
    List("mode:lexical needle","mode:lexical ab").foreach { expression =>
      val text=statement(s,expression)
      assert(text.contains("ch_archive_fragments") && text.contains("ch_epoch_fragments"),expression)
    }
    // The lists stay out of a page: a hybrid page has the columns of a semantic one.
    def columns(expression: String): List[String] = s.db.transaction { c =>
      val parsed=ArchiveExpression.parse(expression); val sql=s.archiveIndex.statement("a",query(expression),parsed,vectors(parsed),None,stored(s))
      Sql.exec(c,"CREATE TEMP TABLE ch_test_page ON COMMIT DROP AS "+sql.text,sql.args*)
      Sql.rows(c,"SELECT attname FROM pg_attribute WHERE attrelid='pg_temp.ch_test_page'::regclass AND attnum>0 ORDER BY attnum")(_.getString(1))
    }
    assertEquals(columns("needle"),columns("mode:semantic needle"))
  }}
  test("specified: an operand's query is evaluated once, also in a generic plan") { database { s =>
    val conditions=List("Index Cond","Recheck Cond","Filter")
    // An operand of one word, one with parts of its own (the guard's form), and both in one statement.
    for(expression <- List("needle","ArchiveIndex","needle OR ArchiveIndex"); mode <- List(generic,automatic)) {
      val parsed=ArchiveExpression.parse(expression)
      val page=s.archiveIndex.statement("a",query(expression),parsed,vectors(parsed),None,stored(s))
      val plan=s.db.transaction(c => preparedPlan(c,page,mode)).linesIterator.toList
      val conditional=plan.filter(line => conditions.exists(line.contains))
      // The pieces part and the metadata part compare with the query, in a condition that does not compute it.
      assert(conditional.exists(_.contains("words @@")) && conditional.exists(_.contains("list @@")),s"$expression $mode\n${plan.mkString("\n")}")
      assertEquals(conditional.filter(_.contains("phraseto_tsquery")),Nil,s"$expression $mode\n${plan.mkString("\n")}")
    }
  }}
  test("regression: a word in every passage is read through the index") { database { s =>
    val passages=5000
    val session=s.postgres.ingest("a",snapshot("plan",List("plan"))).sessionId
    val taken=claim(s,"a",session)
    val generation=UUID.randomUUID()
    // A passage of the production average: about a hundred distinct words, and one word that every passage holds.
    val chunk=Wire.encode(Chunk.codecJson,Chunk(new UUID(0,0),session,"","",Nil,Nil,0.0)).noSpaces
    s.db.transaction { c =>
      Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id) VALUES(?,?,?,?,'ContextAwareProblems',0,?)",generation,session,taken.revision,taken.profile,taken.runId)
      Sql.exec(c,"""INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal)
        SELECT md5('plan-chunk'||i)::uuid,?,?::jsonb||jsonb_build_object('id',md5('plan-chunk'||i)::uuid,'text','everyword '||(SELECT string_agg('w'||((i*31+j*17)%20000),' ') FROM generate_series(1,100) j)),''::tsvector,'[1,0,0]'::vector,i
        FROM generate_series(0,?) i""",generation,chunk,passages-1)
      Sql.exec(c,"INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding,ordinal) SELECT ch.id,ch.generation,g.session_id,g.revision,g.profile,ch.document,ch.embedding,ch.ordinal FROM ch_chunks ch JOIN ch_generations g ON g.id=ch.generation WHERE g.id=?",generation)
      // The rows above have their vectors in them, as a space of the form piece keeps one: they are moved to where the
      // configured space's form keeps a vector (SV.R5).
      PostgresAdapter.settled(c,s.config)
      Sql.exec(c,"UPDATE ch_sources SET published=? WHERE id=?",generation,session)
    }
    settled(s)
    assertEquals(count(s,"SELECT count(*) FROM ch_search_words WHERE words @@ phraseto_tsquery('english','everyword')"),passages)
    val parsed=ArchiveExpression.parse("everyword")
    val page=s.archiveIndex.statement("a",query("everyword"),parsed,vectors(parsed),None,stored(s))
    s.db.transaction { c =>
      // The copy differs from the table in one thing: its column has the default statistics target.
      Sql.exec(c,"CREATE TEMP TABLE ch_test_words_copy ON COMMIT DROP AS SELECT * FROM ch_search_words")
      Sql.exec(c,"CREATE INDEX ch_test_words_copy_fts ON ch_test_words_copy USING gin(words)")
      Sql.exec(c,"ANALYZE ch_search_words"); Sql.exec(c,"ANALYZE ch_test_words_copy")
      assertEquals(Sql.rows(c,"SELECT tablename::text FROM pg_stats WHERE attname='words' AND tablename IN('ch_search_words','ch_test_words_copy')")(_.getString(1)),List("ch_test_words_copy"))
      // Planned, not executed: the subject is the planner's choice. The page statement, whatever plan the cache serves.
      List(automatic,generic).foreach { mode =>
        val indexed=preparedPlan(c,page,mode)
        assert(indexed.contains("Bitmap Index Scan on ch_search_words_fts") && !indexed.contains("Seq Scan on ch_search_words"),s"$mode\n$indexed")
      }
      // The reproduction of what the missing statistics prevent (R22). The statement itself cannot show it any more: its
      // query reaches the predicate as the result of a sub-select, which the planner does not see. So the predicate is
      // put in its inline form with the text as a constant, as a custom plan sees an argument.
      val asked="(SELECT query FROM q0)"
      assertEquals(page.text.sliding(asked.length).count(_==asked),2,"the pieces part and the metadata part read the operand's query")
      val inline=page.text.replace(asked,"phraseto_tsquery('english','everyword')")
      def plan(text: String): String = Sql.rows(c,"EXPLAIN "+text,page.args*)(_.getString(1)).mkString("\n")
      val indexed=plan(inline)
      assert(indexed.contains("Bitmap Index Scan on ch_search_words_fts") && !indexed.contains("Seq Scan on ch_search_words"),indexed)
      assert(inline.contains("ch_search_words w"))
      val copied=plan(inline.replace("ch_search_words w","ch_test_words_copy w"))
      assert(copied.contains("Seq Scan on ch_test_words_copy") && !copied.contains("ch_test_words_copy_fts"),copied)
    }
  }}
}
