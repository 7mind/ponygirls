package chronicle

import chronicle.api.*
import cats.effect.IO
import cats.effect.unsafe.implicits.global
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Clock
import java.util.UUID
import java.util.concurrent.{CompletableFuture,TimeUnit}
import scala.concurrent.duration.*

// What only PostgreSQL has of the archive's source search: locks, deadlines, settings, rows no port writes, the count of
// its own charges, and the dispatch through Application. The seven cases that assert what the port fixes (the kernel,
// literal and semantic evidence, authorization before limits, one state, the Historian capsules with their Activity
// index) run on both stores in ArchiveIndexContract.
/** The cases of an Archive search on PostgreSQL, on a store whose configured embedding space is registered in `form`
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R26): once for each form. */
abstract class ArchiveSearchCases(form: SpaceForm) extends munit.FunSuite {
  override val munitTimeout=45.seconds
  private final case class Fixture(config: Config,db: Database,archive: PostgresArchive,index: PostgresArchiveIndex) {
    def vectors(parsed: ParsedArchiveExpression): List[ArchiveVector] = if(parsed.mode==SearchMode.Lexical) Nil else parsed.textOperands.map(value => ArchiveVector(value,List(1.0,0.0,0.0)))
    def search(q: ArchiveQuery,reader: String): ArchiveSearchResult = {
      val parsed=ArchiveExpression.parse(q.expression)
      index.sourceSearch(reader,q,parsed,SearchTexts.of(q,parsed).map(value => ArchiveVector(value,List(1.0,0.0,0.0))),ReadBudget.unrestricted)
    }
    def browse(q: ArchiveQuery,reader: String): ArchiveResult = {
      val parsed=ArchiveExpression.parse(q.expression)
      index.browse(reader,q,parsed,vectors(parsed))
    }
    /** The same database read through a connection pool whose statement timeout is `timeout`; writes and locks stay on this fixture's database. */
    def withStatementTimeout(timeout: FiniteDuration): Fixture = {
      val bounded=config.copy(databaseLimits=config.databaseLimits.copy(statementTimeout=timeout))
      val boundedDb=Fixtures.database(bounded,IndexProfileCatalog.current(bounded))
      val boundedArchive=new PostgresArchive(boundedDb,bounded)
      Fixture(bounded,boundedDb,boundedArchive,new PostgresArchiveIndex(boundedDb,boundedArchive,bounded))
    }
  }
  private def database(run: Fixture => Unit): Unit = {
    if(!sys.env.contains("CHRONICLE_TEST_JDBC")) { Check(!sys.env.contains("CHRONICLE_REQUIRE_POSTGRES"),"test","PostgreSQL required"); assume(false,"PostgreSQL explicitly skipped: use scripts/test-postgres.sh") }
    val config=Fixtures.config(); val db=Fixtures.database(config,IndexProfileCatalog.current(config)); db.initialize()
    db.transaction { c =>
      Sql.exec(c,"TRUNCATE ch_sources,ch_revisions,ch_ingest_receipts,ch_jobs,ch_generations,ch_chunks,ch_groups,ch_invites,ch_members CASCADE")
      Sql.exec(c,"UPDATE ch_owner_targets SET profile=?,epoch=0",config.profile)
      PostgresAdapter.unregistered(c,config)
    }
    PostgresAdapter.formed(db,config,form)
    val archive=new PostgresArchive(db,config)
    try run(Fixture(config,db,archive,new PostgresArchiveIndex(db,archive,config))) finally { try PostgresAdapter.unformed(db,config,form) finally db.close() }
  }
  private def snapshot(texts: List[String]): IngestRequest = {
    val base=Fixtures.snapshot()
    base.copy(messages=texts.zipWithIndex.map { (text,index) => Message(s"m$index",None,"user",text,Some("2026-01-01T00:00:00Z"),index) },metadata=base.metadata.copy(title="metadata-only-token",model=Some("model")))
  }
  private def query(expression: String): ArchiveQuery = ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,10,true)
  private def publish(f: Fixture,owner: String,request: IngestRequest): UUID = {
    val out=f.archive.ingest(owner,request)
    val claim=f.archive.claim(Set(f.config.profile),ClaimScope.Owner(owner),300).get
    assertEquals(claim.sessionId,out.sessionId)
    assert(f.archive.publish(claim,Fragments.split(request.messages).map(chunk => IndexedChunk(chunk.copy(sessionId=out.sessionId),List(1.0,0.0,0.0)))))
    out.sessionId
  }
  /** As `publish`, each piece with the summary and the vector given for its ordinal. */
  private def publishPieces(f: Fixture,owner: String,request: IngestRequest,summary: Int => String,vector: Int => List[Double]): UUID = {
    val out=f.archive.ingest(owner,request)
    val claim=f.archive.claim(Set(f.config.profile),ClaimScope.Owner(owner),300).get
    assertEquals(claim.sessionId,out.sessionId)
    assert(f.archive.publish(claim,Fragments.split(request.messages).zipWithIndex.map((chunk,ordinal) => IndexedChunk(chunk.copy(sessionId=out.sessionId,summary=summary(ordinal)),vector(ordinal)))))
    out.sessionId
  }
  private def whole(request: IngestRequest,position: Int): Span = Span(s"m$position",0,request.messages(position).text.getBytes(UTF_8).length)
  // PostgreSQL-only: the stem and the typed forms are this store's rule of words. That a word's evidence is a place in
  // a published piece is ArchiveIndexContract's.
  test("specified: hybrid evidence of a word is the bytes where it stands in a piece's text, in each of the session's best pieces that hold it, the piece for a match by stem or in a summary, and none for a metadata value") { database { f =>
    val east: Int => List[Double] = _ => List(1.0,0.0,0.0)
    val path=snapshot(List("prelude without it","ünïcode İ path deploy/GatewayDeploy.scala then gateway_deploy.py end","gateway_deploy.py again"))
    val placed=publishPieces(f,"a",path,_ => "a passage",east)
    val stem=snapshot(List("several turbines spin")); val stemmed=publishPieces(f,"a",stem,_ => "a passage",east)
    val summary=snapshot(List("nothing of that kind")); val summarized=publishPieces(f,"a",summary,_ => "one zeppelin",east)
    val titled=f.archive.ingest("a",{ val base=snapshot(List("unrelated")); base.copy(metadata=base.metadata.copy(title="quasar notes")) }).sessionId
    def view(session: UUID): ContentView = f.archive.session("a",session).view
    def evidence(expression: String,session: UUID): List[ArchiveSourceMatch] = f.search(query(expression),"a").evidence.find(_.sessionId==session).getOrElse(fail(s"$expression does not select the session")).matches
    /** `bytes`, `later`: what the place marks in the second and in the third message. */
    def typed(operand: String,bytes: String,later: String): Unit = {
      val found=evidence(Json.fromString(operand).noSpaces,placed)
      // The pieces of the second and of the third message hold the item: they are the session's two best pieces, each a
      // word's place. Which of the two is the better is the store's: its rank of the words, and the pieces' places
      // among the equally near ones.
      assertEquals(found.map(_.copy(span=Span("",0,0))),List.fill(2)(ArchiveSourceMatch(view(placed),Span("",0,0),ArchiveMatchKind.Literal,operand,None)),operand)
      def marked(position: Int): String = {
        val place=found.find(_.span.messageId==s"m$position").getOrElse(fail(s"$operand: no place in the message $position: $found")).span
        new String(path.messages(position).text.getBytes(UTF_8).slice(place.start,place.end),UTF_8)
      }
      assertEquals((marked(1),marked(2)),(bytes,later),operand)
    }
    typed("gateway_deploy.py","gateway_deploy.py","gateway_deploy.py")
    typed("GatewayDeploy","GatewayDeploy","gateway_deploy")
    typed("gateway deploy","GatewayDeploy","gateway_deploy")
    // A match by stem, and a match in the summary: the piece. It is the session's only piece, and is not shown twice.
    assertEquals(evidence("turbine",stemmed),List(ArchiveSourceMatch(view(stemmed),whole(stem,0),ArchiveMatchKind.Literal,"turbine",None)))
    assertEquals(evidence("zeppelin",summarized),List(ArchiveSourceMatch(view(summarized),whole(summary,0),ArchiveMatchKind.Literal,"zeppelin",None)))
    // A metadata value alone: the row, in the head's view, and no evidence.
    val byTitle=f.search(query("quasar"),"a")
    assertEquals(byTitle.page.rows.find(_.head.id==titled).map(_.matchedView),Some(Some(ContentView(1,None))))
    assertEquals(byTitle.evidence.find(_.sessionId==titled).map(_.matches),Some(Nil))
    // mode:lexical keeps the head's literal evidence.
    assertEquals(evidence("mode:lexical turbine",stemmed),List(ArchiveSourceMatch(ContentView(1,None),Span("m0",8,15),ArchiveMatchKind.Literal,"turbine",None)))
  }}
  // PostgreSQL-only: beside ArchiveIndexContract's case of the same subject, the typed form with a separator, by its parts.
  test("specified: the place of a word in a piece that begins inside its message is moved by the piece's span start") { database { f =>
    // One message of two pieces: the word stands in the second, which begins at byte Fragments.maxBytes of the message.
    val text="filler "*300+"then gateway_deploy.py and a copper bridge"
    val request=snapshot(List(text))
    val id=publishPieces(f,"a",request,_ => "a passage",_ => List(1.0,0.0,0.0))
    assertEquals(f.archive.pageChunks("a",id,0,10,None).chunks.map(_.spans.map(span => (span.start,span.end))),List(List((0,Fragments.maxBytes)),List((Fragments.maxBytes,text.length))))
    val bytes=text.getBytes(UTF_8)
    List("copper" -> "copper","gateway_deploy.py" -> "gateway_deploy.py","deploy py" -> "deploy.py").foreach { (operand,marked) =>
      val place=f.search(query(Json.fromString(operand).noSpaces),"a").evidence.head.matches.head
      assertEquals((place.kind,place.span.messageId,new String(bytes.slice(place.span.start,place.span.end),UTF_8)),(ArchiveMatchKind.Literal,"m0",marked),operand)
      assertEquals(place.span.start,text.indexOf(marked),operand)
    }
  }}
  // PostgreSQL-only: a window filled by rows written beside the port, so that a published row is selected by its title alone.
  test("specified: a published row that a metadata value selected has no place of a word: only its semantic piece when its window selects it too, and no evidence when the metadata value alone selected it") { database { f =>
    def titled(title: String,text: String): IngestRequest = { val base=snapshot(List(text)); base.copy(metadata=base.metadata.copy(title=title)) }
    // No piece holds the word of its session's title. The first session's piece is at every operand's vector, the second's the farthest from it.
    // In a space of the form `text` an owner's pieces of one text have one vector, the first that was stored (SV.R9):
    // there the second session's piece is of a text of its own, so that it has the vector it is published with.
    val near=titled("quasar notes","an unrelated source"); val inWindow=publishPieces(f,"a",near,_ => "a passage",_ => List(1.0,0.0,0.0))
    val far=titled("pulsar notes",form match { case SpaceForm.Piece => "an unrelated source"; case SpaceForm.Text => "an unrelated origin" }); val beyondWindow=publishPieces(f,"a",far,_ => "a passage",_ => List(-1.0,0.0,0.0))
    def row(result: ArchiveSearchResult,session: UUID): (Option[ContentView],List[ArchiveSourceMatch]) =
      (result.page.rows.find(_.head.id==session).getOrElse(fail("the session is no row")).matchedView,result.evidence.find(_.sessionId==session).get.matches)
    // The title selects the row and so does the operand's window, which holds every piece of this small corpus: the
    // evidence is the session's one piece as a semantic piece, and no Literal match.
    val view=f.archive.session("a",inWindow).view
    assertEquals(row(f.search(query("quasar"),"a"),inWindow),(Some(view),List(ArchiveSourceMatch(view,whole(near,0),ArchiveMatchKind.Semantic,"quasar",Some("a passage")))))
    // A session with more pieces than a window holds, each nearer to the operand's vector than the second session's piece:
    // an operand that no text holds no longer selects that session, so only its title selects it for `pulsar`.
    val filler=f.archive.ingest("a",snapshot(List("filler"))).sessionId
    val claim=f.archive.claim(Set(f.config.profile),ClaimScope.Owner("a"),300).get
    assertEquals(claim.sessionId,filler)
    TestPublications.stored(f.db,claim,List.tabulate(SearchPolicy.candidatesPerLeg+200)(index => IndexedChunk(Chunk(UUID.randomUUID(),filler,"filler","filler",Nil,List(Span("m0",0,6)),0.0),List(1.0,(index+1)*0.00001,0.0))))
    assert(!f.browse(query("absentterm"),"a").rows.exists(_.head.id==beyondWindow),"the window of an operand does not select the session")
    val alone=f.search(query("pulsar"),"a")
    assert(alone.page.rows.find(_.head.id==beyondWindow).exists(_.publishedView.nonEmpty))
    assertEquals(row(alone,beyondWindow),(Some(ContentView(1,None)),Nil))
  }}
  // PostgreSQL-only: the evidence of a row, and the word lists' reach. That each mode is refused or answered during a
  // change of the embedding space is EmbeddingSpaceSearchContract's.
  test("specified: after a change of the embedding space a waiting session is a member of a text operand by its words alone: in Lexical by its text; in Semantic never; in Hybrid by a word of the operand, with the word's place as its evidence, and not without one; negated, Lexical is exact, Semantic holds for it whatever it says, and Hybrid holds exactly when it has none of the operand's words") { PostgresAdapter.database(Fixtures.config(),form) { first =>
    val before=Fixture(first.config,first.db,first.postgres,first.archiveIndex)
    val embedded=publish(before,"a",snapshot(List("a copper bridge"))); val waiting=publish(before,"a",snapshot(List("a copper kettle"))); val unworded=publish(before,"a",snapshot(List("an iron gate")))
    // The start under another embedding space queues the three sessions; one is embedded again and the others fail.
    val changed=first.under(EmbeddingSpaceCases.space(first.config,"space-2"))
    val f=Fixture(changed.config,changed.db,changed.postgres,changed.archiveIndex)
    Iterator.continually(f.archive.claim(Set(f.config.profile),ClaimScope.Owner("a"),300)).takeWhile(_.nonEmpty).flatten.foreach { taken =>
      if(taken.sessionId==embedded) assert(f.archive.publish(taken,Fragments.split(taken.messages.decoded).map(chunk => IndexedChunk(chunk.copy(sessionId=embedded),List(1.0,0.0,0.0)))))
      else f.archive.fail(taken,"annotation-decision-unmatched",IndexingStage.Annotation)
    }
    assertEquals(changed.search.embeddingProgress("a"),EmbeddingProgress(1,0,2))
    def found(expression: String): Set[UUID] = f.search(query(expression),"a").page.rows.map(_.head.id).toSet
    val selected=List("mode:lexical copper","mode:semantic copper","copper","zinc","mode:lexical NOT copper","mode:semantic NOT copper","NOT copper","NOT zinc").map(expression => expression -> found(expression))
    assertEquals(selected,List("mode:lexical copper" -> Set(embedded,waiting),"mode:semantic copper" -> Set(embedded),"copper" -> Set(embedded,waiting),"zinc" -> Set(embedded),
      "mode:lexical NOT copper" -> Set(unworded),"mode:semantic NOT copper" -> Set(waiting,unworded),"NOT copper" -> Set(unworded),"NOT zinc" -> Set(waiting,unworded)))
    // The waiting row of the Hybrid mode: matched in its published view, by the word's place alone.
    val hybrid=f.search(query("copper"),"a"); val view=f.archive.session("a",waiting).view
    assertEquals(hybrid.page.rows.find(_.head.id==waiting).map(_.matchedView),Some(Some(view)))
    assertEquals(hybrid.evidence.find(_.sessionId==waiting).map(_.matches),Some(List(ArchiveSourceMatch(view,Span("m0",2,8),ArchiveMatchKind.Literal,"copper",None))))
  }}
  /** `text` with every UUID replaced by a fixed one, the same for the same UUID, in the order of their first appearance. */
  private def withFixedIds(text: String): String = {
    val seen=scala.collection.mutable.LinkedHashMap.empty[String,String]
    "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}".r.replaceAllIn(text,found => seen.getOrElseUpdate(found.matched,f"00000000-0000-4000-8000-${seen.size+1}%012d"))
  }
  // PostgreSQL-only: the wire of a real search of the production store. The file is what the web client's test decodes
  // and passes through its validation of a search page (web/tests/archive-search-source.test.ts): when this case fails,
  // the server sends something else than the client was shown to accept, and the file is regenerated only together
  // with the client's rule and that test. The ids of a search are random, so each is replaced by a fixed one in the
  // order of first appearance before the comparison; nothing else of the result differs between two runs.
  test("specified: the wire of a hybrid search result with a word's place is the fixture that the web client validates") { database { f =>
    val request=snapshot(List("a prelude","then a copper bridge"))
    val id=publishPieces(f,"a",request,_ => "a passage",ordinal => if(ordinal==0) List(1.0,0.0,0.0) else List(1.0,0.5,0.0))
    val result=f.search(query("copper"),"a")
    val view=f.archive.session("a",id).view
    // The row is matched in its published view; the word's place, then the nearest semantic piece.
    assertEquals(result.page.rows.map(row => (row.head.id,row.matchedView,row.publishedView)),List((id,Some(view),Some(view))))
    assertEquals(result.evidence.head.matches,List(ArchiveSourceMatch(view,Span("m1",7,13),ArchiveMatchKind.Literal,"copper",None),ArchiveSourceMatch(view,Span("m0",0,9),ArchiveMatchKind.Semantic,"copper",Some("a passage"))))
    val wire=withFixedIds(Wire.encode(ArchiveSearchResult.codecJson,result).spaces2)+"\n"
    assertEquals(wire,java.nio.file.Files.readString(java.nio.file.Path.of("tests","archive-search-word-place.json")))
  }}
  // PostgreSQL-only: the number of charges of the adapter's own selections.
  test("specified: hybrid evidence shows the session's two best pieces in the order of their scores, whichever clauses found them: a word's place for a piece that holds its clause's words, else the piece; a word's piece is charged as a semantic witness is") { database { f =>
    val request=snapshot(List("alpha only","beta here","gamma"))
    // The last piece is at every operand's vector, the others farther from it in their order.
    val id=publishPieces(f,"a",request,_ => "a passage",ordinal => if(ordinal==2) List(1.0,0.0,0.0) else List(1.0,0.1*(ordinal+1),0.0))
    val view=f.archive.session("a",id).view
    def evidence(expression: String): List[ArchiveSourceMatch] = f.search(query(expression),"a").evidence.head.matches
    def word(operand: String,position: Int,start: Int,end: Int): ArchiveSourceMatch = ArchiveSourceMatch(view,Span(s"m$position",start,end),ArchiveMatchKind.Literal,operand,None)
    def piece(operand: String,position: Int): ArchiveSourceMatch = ArchiveSourceMatch(view,whole(request,position),ArchiveMatchKind.Semantic,operand,Some("a passage"))
    // A written AND is one clause of both words, which no piece holds: its two nearest pieces.
    assertEquals(evidence("beta AND alpha"),List(piece("beta alpha",2),piece("beta alpha",0)),"no piece holds both: the nearest pieces")
    // Three clauses, each with one piece that holds its word: the nearest of the three pieces scores best, by its
    // clause, then the second nearest by its own; the third piece is not shown.
    assertEquals(evidence("beta OR alpha OR gamma"),List(word("gamma",2,0,5),word("alpha",0,0,5)),"the two best pieces over the clauses")
    assertEquals(evidence("alpha"),List(word("alpha",0,0,5),piece("alpha",2)),"the piece that holds the word, then the nearest piece")
    assertEquals(evidence("gamma"),List(word("gamma",2,0,5),piece("gamma",0)),"the nearest piece holds the word: the next one follows")
    // The charges of a search whose one row has one piece: the page, the view, the piece; the last two as in Semantic mode.
    val single=publishPieces(f,"b",snapshot(List("delta")),_ => "a passage",_ => List(1.0,0.0,0.0))
    def search(expression: String,admission: ReadAdmission): ArchiveSearchResult = { val parsed=ArchiveExpression.parse(expression); f.index.sourceSearch("b",query(expression),parsed,f.vectors(parsed),ReadBudget.admitted(admission)) }
    def charged(expression: String): (ArchiveSearchResult,List[Long]) = {
      val charges=List.newBuilder[Long]
      (search(expression,new ReadAdmission { def consume(bytes: Long): Unit = charges+=bytes }),charges.result())
    }
    val (hybrid,words)=charged("delta"); val (semantic,window)=charged("mode:semantic delta")
    assertEquals((hybrid.evidence.map(_.matches.map(_.kind)),semantic.evidence.map(_.matches.map(_.kind))),(List(List(ArchiveMatchKind.Literal)),List(List(ArchiveMatchKind.Semantic))))
    assertEquals(hybrid.evidence.head.sessionId,single)
    assertEquals((words.size,words.tail),(3,window.tail))
    assertEquals(search("delta",ReadAdmission.limited(words.sum).unsafeRunSync()),hybrid)
    assertEquals(intercept[DomainError](search("delta",ReadAdmission.limited(words.sum-1).unsafeRunSync())).code,"read-budget")
  }}
  // PostgreSQL-only: rows no port writes (a metadata and a chunk that are not their types), to show that the refusal
  // precedes decoding. The bound of a page for an unrestricted caller is ArchiveIndexContract's.
  test("mandatory page metadata and chunk JSON budgets reject before decoding even with an unrestricted caller") { database { f =>
    // A value that alone is over the search's source budget.
    val over=ArchiveSearchPolicy.maximumSourceBytes.toInt+1
    val out=f.archive.ingest("a",snapshot(List("tiny")))
    f.db.transaction(c => Sql.exec(c,"UPDATE ch_revision_info SET metadata=jsonb_build_object('invalid',repeat('x',?)) WHERE session_id=?",over,out.sessionId))
    assertEquals(intercept[DomainError](f.search(query(""),"a")).code,"read-budget")
    f.db.transaction(c => Sql.exec(c,"UPDATE ch_sources SET tombstone=true WHERE id=?",out.sessionId))
    val id=publish(f,"a",snapshot(List("small source")))
    f.db.transaction(c => Sql.exec(c,"UPDATE ch_chunks SET value=jsonb_build_object('invalid',repeat('x',?)) WHERE generation=(SELECT published FROM ch_sources WHERE id=?)",over,id))
    assertEquals(intercept[DomainError](f.search(query("mode:semantic needle"),"a")).code,"read-budget")
    assertEquals(intercept[DomainError](f.search(query("").copy(limit=11),"a")).code,"invalid")
  }}
  // PostgreSQL-only: the number of charges of the adapter's own selections. That every charge reaches the caller and one
  // byte less returns nothing is ArchiveIndexContract's.
  test("caller admission is cumulative and never reset or enlarged by per-row evidence selection") { database { f =>
    f.archive.ingest("a",snapshot(List("needle one")))
    f.archive.ingest("a",snapshot(List("needle two")))
    var consumed=0L; var calls=0
    val caller=ReadBudget.admitted(new ReadAdmission {
      def consume(bytes: Long): Unit = { calls+=1; consumed+=bytes; Check(calls<3,"read-budget","synthetic caller budget exhausted") }
    })
    val q=query("mode:lexical needle"); val parsed=ArchiveExpression.parse(q.expression)
    assertEquals(intercept[DomainError](f.index.sourceSearch("a",q,parsed,Nil,caller)).code,"read-budget")
    assertEquals(calls,3); assert(consumed>0)
  }}
  // PostgreSQL-only: a setting of the connection.
  test("lexical memory policy is transaction-local and does not change the connection default") { database { f =>
    f.db.transaction { c =>
      val original=Sql.one(c,"SHOW work_mem")(_.getString(1)).get
      Sql.exec(c,"SET LOCAL work_mem='64kB'")
      ArchiveSearchPolicy.configureLexical(c)
      assertEquals(Sql.one(c,"SHOW work_mem")(_.getString(1)),Some("16MB"))
      Sql.exec(c,"SET LOCAL work_mem='32MB'")
      ArchiveSearchPolicy.configureLexical(c)
      assertEquals(Sql.one(c,"SHOW work_mem")(_.getString(1)),Some("32MB"))
      c.commit()
      assertEquals(Sql.one(c,"SHOW work_mem")(_.getString(1)),Some(original))
    }
  }}
  // PostgreSQL-only: a table lock and the statement timeout.
  test("archive search tolerates a database wait shorter than its finite statement budget") { database { f =>
    val lockHold=1500.millis; val budget=3.seconds
    f.archive.ingest("a",snapshot(List("needle")))
    val locked=new CompletableFuture[Boolean]
    val lock=CompletableFuture.runAsync(() => f.db.transaction { c =>
      Sql.exec(c,"LOCK TABLE ch_archive_fragments IN ACCESS EXCLUSIVE MODE")
      locked.complete(true)
      Thread.sleep(lockHold.toMillis)
    })
    locked.get(5,TimeUnit.SECONDS)
    try {
      val bounded=f.withStatementTimeout(budget)
      val start=System.nanoTime()
      assertEquals(bounded.search(query("mode:lexical needle"),"a").page.total,1L)
      val elapsed=(System.nanoTime()-start)/1000000
      assert(elapsed>=lockHold.toMillis*4/5 && elapsed<budget.toMillis,s"unexpected database wait duration: $elapsed ms")
    } finally lock.get(15,TimeUnit.SECONDS)
  }}
  // PostgreSQL-only: a table lock and the statement timeout.
  test("archive search deadline expires at the configured statement timeout and remains observable") { database { f =>
    val budget=1.second; val slack=5.seconds
    f.archive.ingest("a",snapshot(List("needle")))
    val bounded=f.withStatementTimeout(budget)
    f.db.transaction { c =>
      Sql.exec(c,"LOCK TABLE ch_archive_fragments IN ACCESS EXCLUSIVE MODE")
      val start=System.nanoTime()
      val waiting=CompletableFuture.supplyAsync(() => {
        try { bounded.search(query("mode:lexical needle"),"a"); None }
        catch { case error: DomainError => Some(error.code) }
      })
      assertEquals(waiting.get((budget+slack).toSeconds,TimeUnit.SECONDS),Some("deadline"))
      val elapsed=(System.nanoTime()-start)/1000000
      assert(elapsed>=budget.toMillis && elapsed<(budget+slack).toMillis,s"unexpected statement deadline: $elapsed ms")
    }
  }}
  // PostgreSQL-only: a table lock, the legacy revision layout and a timeout of the connection.
  test("stricter inherited SQL deadlines cover witness lock waits and remain observable") { database { f =>
    // Locks the legacy message table: pinned to the legacy layout.
    new PostgresArchive(f.db,f.config,RevisionLayoutPolicy.Legacy).ingest("a",snapshot(List("needle")))
    val separator=if(f.config.jdbcUrl.contains("?")) "&" else "?"
    val options=java.net.URLEncoder.encode("-c statement_timeout=150",UTF_8)
    val config=f.config.copy(jdbcUrl=f.config.jdbcUrl+separator+"options="+options)
    val db=Fixtures.database(config,IndexProfileCatalog.current(config))
    val index=new PostgresArchiveIndex(db,new PostgresArchive(db,config),config)
    val locked=new CompletableFuture[Boolean]; val release=new CompletableFuture[Boolean]
    val lock=CompletableFuture.runAsync(() => f.db.transaction { c => Sql.exec(c,"LOCK TABLE ch_messages IN ACCESS EXCLUSIVE MODE"); locked.complete(true); release.get(15,TimeUnit.SECONDS); () })
    locked.get(5,TimeUnit.SECONDS)
    try {
      val parsed=ArchiveExpression.parse("mode:lexical needle")
      val start=System.nanoTime()
      assertEquals(intercept[DomainError](index.sourceSearch("a",query("mode:lexical needle"),parsed,Nil,ReadBudget.unrestricted)).code,"deadline")
      assert((System.nanoTime()-start)/1000000<3000,"stricter inherited deadline was enlarged")
    } finally { release.complete(true); lock.get(5,TimeUnit.SECONDS) }
  }}
  // PostgreSQL-only: through Application with a browser session; Application takes an Auth, which is built on Database
  // until the owner's mutations have their port (slice C3c).
  test("ordinary browser dispatch uses shared planning, explicit fresh authority, no MCP tool exposure, and no per-card embeddings") { database { f =>
    var queries=0
    val embedder=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = IO { queries+=1; List(1.0,0.0,0.0) }
      def documents(owner: String,texts: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("no source embedding"))
    }
    val auth=new Auth(f.db,f.config)
    val app=TestApplication(f.archive,f.archive,new PostgresSearch(f.db,f.archive,f.config),embedder,auth,new PostgresEpochs(f.db),TestCollectorProgress(new PostgresCollectorProgressStore(f.db),Clock.systemUTC()),f.index,new PostgresActivity(f.db,Clock.systemUTC()),new PostgresExpressionHintIndex(f.db,f.archive,Clock.systemUTC()),ModelFixtures.usage(f.config))
    publish(f,"a",snapshot(List("needle")))
    val identity=auth.browser(Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2)
    def call(q: ArchiveQuery): Result = app.operation(identity,ClientEnvelope(UUID.randomUUID(),Operation.ArchiveSearch(q))).unsafeRunSync()
    assert(call(query("needle OR amber")).isInstanceOf[Result.ArchiveSearch]); assertEquals(queries,2)
    assertEquals(intercept[DomainError](call(query("needle").copy(limit=11))).code,"invalid"); assertEquals(queries,2)
    assertEquals(intercept[DomainError](call(query("needle").copy(cursor=Some("invalid")))).code,"invalid"); assertEquals(queries,2)
    assertEquals(intercept[DomainError](call(query("mode:lexical OR needle"))).code,"invalid")
    assert(!new Mcp(app,new OperationRecord(logstage.IzLogger(),cats.effect.Clock[IO])).tools.asArray.get.exists(_.hcursor.get[String]("name").exists(_.contains("archive"))))
    var fresh=0
    val access=ArchiveIO.access(IO { fresh+=1; Check(fresh<3,"unauthorized","synthetic revocation before delivery"); identity },ReadBudget.unrestricted)
    assertEquals(intercept[DomainError](app.read(access,Operation.ArchiveSearch(query("mode:lexical needle"))).unsafeRunSync()).code,"unauthorized")
  }}
}
class ArchiveSearchTest extends ArchiveSearchCases(SpaceForm.Text)
class ArchiveSearchPieceTest extends ArchiveSearchCases(SpaceForm.Piece)
