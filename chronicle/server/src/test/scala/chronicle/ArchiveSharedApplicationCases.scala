package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import chronicle.plugins.StoreModules
import distage.ModuleDef
import io.circe.Json
import java.util.UUID
import org.http4s.HttpApp
import org.http4s.client.Client
import ponygirls.retrieval.EmbeddingManifest
import ponygirls.runtime.CheckedIO
import ponygirls.storage.Store
import scala.collection.mutable.ListBuffer

private[chronicle] final class ArchiveSharedApplicationGraph(val app: Application,val service: ArchiveApplication[CheckedIO],val archive: SessionArchive,
    val lifecycle: ArchiveLifecycle,val declaration: ArchiveDeclaration,val auth: Auth,val rpc: BrowserRpc,val protocol: VersionedWire)

private[chronicle] abstract class ArchiveSharedApplicationCases extends munit.FunSuite {
  protected def fixture(run: (Config,Option[Database]) => Unit): Unit
  private val vector=ProblemPublicationFixtures.vector
  private val reader="a"

  private final class Provider extends Embedder {
    val requests=ListBuffer.empty[String]
    var rejection=Option.empty[Throwable]
    def documents(owner: String,texts: List[String]): IO[List[List[Double]]]=IO(fail("Archive queried the document provider"))
    def query(owner: String,text: String): IO[List[Double]]=IO {
      assertEquals(owner,reader)
      requests+=text
      rejection.foreach(error => throw error)
      vector
    }
    def calls(expected: List[String]): Unit = { assertEquals(requests.toList,expected); requests.clear() }
  }
  private def boot(config: Config,db: Option[Database],selection: Option[Json])(run: (ArchiveSharedApplicationGraph,Provider,Boolean) => Unit): Unit =
    bootIO(config,db,selection)((g,provider,shared) => IO.blocking(run(g,provider,shared)))

  private def bootIO(config: Config,db: Option[Database],selection: Option[Json])(run: (ArchiveSharedApplicationGraph,Provider,Boolean) => IO[Unit]): Unit = {
    val original=IdentityCases.json(config,IdentityCases.declared(config))
    val storage=if(db.isEmpty) original.mapObject(_.add("storage",Json.fromString("memory"))) else original
    val file=ConfigFile.parse(selection.fold(storage)(SearchSelectionCases.selected(storage,_)))
    val settings=file.resolved(EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding),None))
    // The expectation comes from what the case REQUESTED; the parser's answer is asserted against it, so a parser that
    // ignored an explicit selection fails here instead of quietly running the legacy expectations.
    val shared=selection.contains(SearchSelectionCases.shared)
    assertEquals(file.search.choice,if(shared) SearchDoor.Shared else SearchDoor.Legacy)
    val provider=new Provider
    val overrides=new ModuleDef {
      make[Embedder].fromValue(provider: Embedder)
      db.foreach(value => make[Database].fromValue(value))
      if(!shared) make[SearchDoor.SharedIndex].tagged(SearchDoor.Shared).from(() => fail("legacy requested the joined reader's settings"): SearchDoor.SharedIndex)
    }
    val graph=StoreModules.production ++ new ModuleDef {
      make[ArchiveSharedApplicationGraph]
    }
    val module=Main.servingGraph(graph,settings,Client.fromHttpApp[IO](HttpApp.notFound[IO]),ModelFixtures.declared(settings)).overriddenBy(overrides)
    ChronicleInjector().produceGet[ArchiveSharedApplicationGraph](module,Main.servingActivation(file)).use { g => IO.blocking {
      if(file.storage==Store.Memory) g.lifecycle.start(g.declaration,_ => ())
      run(g,provider,shared)
    }.flatten }.unsafeRunSync()
  }

  private final case class Corpus(published: UUID,second: UUID,raw: UUID,pin: ContentView,secondPin: ContentView,chunk: UUID)
  private def seed(config: Config,archive: SessionArchive): Corpus = {
    def source(title: String,text: String): IngestRequest = {
      val made=ManifestSearchAdapter.namedPieces(Fixtures.snapshot(),List(text))
      made.copy(metadata=made.metadata.copy(title=title,tags=Nil))
    }
    def published(title: String,text: String): (UUID,ContentView,UUID) = {
      val base=source(title,text)
      val r=ManifestSearchAdapter.namedPieces(base,List(text,"contextonly"))
      val saved=archive.ingest(reader,r).sessionId
      val claim=archive.claim(Set(config.profile),ClaimScope.Owner(reader),300).get
      assertEquals(claim.sessionId,saved)
      val piece=Fragments.split(r.messages.take(1)).head.copy(sessionId=saved,summary="galloping",tags=List("grazing"))
      assert(archive.publish(claim,List(IndexedChunk(piece,vector))))
      (saved,archive.session(reader,saved).view,piece.id)
    }
    val (first,pin,chunk)=published("Training A","sprinters running copper zinc the !!!")
    val (second,secondPin,_)=published("Training B","running copper zinc")
    val raw=archive.ingest(reader,source("unpublishedtitle","rawonly the !!!")).sessionId
    Corpus(first,second,raw,pin,secondPin,chunk)
  }

  private def q(expression: String,limit: Int=10,relevance: Boolean=false): ArchiveQuery =
    ArchiveQuery(expression,ArchiveSort.Title,SortDirection.Asc,None,limit,relevance)
  private def call(g: ArchiveSharedApplicationGraph,i: Identity,op: Operation): Result =
    g.app.operation(i,ClientEnvelope(UUID.randomUUID(),op)).unsafeRunSync()
  private def table(g: ArchiveSharedApplicationGraph,i: Identity,query: ArchiveQuery): ArchiveResult =
    call(g,i,Operation.Archive(query)).asInstanceOf[Result.Archive].result
  private def cards(g: ArchiveSharedApplicationGraph,i: Identity,query: ArchiveQuery): ArchiveSearchResult =
    call(g,i,Operation.ArchiveSearch(query)).asInstanceOf[Result.ArchiveSearch].result
  private def ids(page: ArchiveResult): List[UUID] = page.rows.map(_.head.id)
  private def refuse(code: String)(run: => Any): Unit = assertEquals(intercept[DomainError](run).code,code)

  private def code[A](result: Either[ArchiveCommandFailure,A]): Option[String] = result.left.toOption.collect { case refused: DomainError => refused.code }

  test("a context read rechecks the credential before the pinned security epoch, including after the snapshot") { fixture { (config,db) =>
    bootIO(config,db,None) { (g,_,_) =>
      val (_,owner)=AccountFixtures.session(g.auth,reader)
      val (_,other)=AccountFixtures.session(g.auth,reader)
      val request=Fixtures.snapshot()
      val id=g.archive.ingest(reader,request).sessionId
      val op=Operation.ReadMessageContext(id,ContentView(1,None),Span(request.messages.head.id,0,1),0,4)
      var first=true
      for {
        swapped <- g.app.contextReadAccess(owner,IO.pure(other))
        ending <- g.app.contextReadAccess(owner,IO.blocking {
          if(first) first=false else g.auth.logout(other)
          g.auth.currentBrowser(owner)
        })
        changed <- g.service.read(ending,op)
        _ = assertEquals(code(changed),Some("authorization-changed"))
        replaced <- g.service.read(swapped,op)
        _ = assertEquals(code(replaced),Some("unauthorized"))
        fresh <- g.app.operation(owner,ClientEnvelope(UUID.randomUUID(),op))
      } yield fresh match {
        case Result.MessageContext(context) => assertEquals(context.excerpts.head.text,request.messages.head.text.take(5))
        case other => fail(s"expected a fresh context, got $other")
      }
    }
  }}

  test("a named read returns the resolved id, but an authority failure after rendering withholds the result unchanged") { fixture { (config,db) =>
    bootIO(config,db,Some(SearchSelectionCases.shared)) { (g,_,_) =>
      val (_,owner)=AccountFixtures.session(g.auth,reader)
      val request=Fixtures.snapshot()
      val id=g.archive.ingest(reader,request).sessionId
      val read=ArchiveTool.NamedRead(request.source.producerSessionId,Operation.GetMessages(_,0,1,None))
      def present(result: Result,named: Option[String]): (List[String],Option[String]) = result match {
        case Result.Messages(page) => (page.messages.map(_.text),named)
        case other => fail(s"expected the named session's messages, got $other")
      }
      val failed=StorageFailure(StorageFailureClass.Closed,None,new IllegalStateException("fixture closed"))
      var rendered=false
      val access=ArchiveIO.access(IO { if(rendered) throw failed; owner },ReadBudget.unrestricted)
      for {
        visible <- g.app.tool(TestApplication.current(owner),read)(present)
        _ = assertEquals(visible,(request.messages.map(_.text),Some(id.toString)))
        answer <- g.service.tool(access,read) { (result,named) => rendered=true; present(result,named) }
      } yield assert(answer.left.exists(_ eq failed))
    }
  }}

  test("ordinary Search preserves provider failures except the identity guard; Archive refuses the whole page") { fixture { (config,db) =>
    bootIO(config,db,Some(SearchSelectionCases.shared)) { (g,provider,_) =>
      val (_,owner)=AccountFixtures.session(g.auth,reader)
      val search=Operation.Search(SearchQuery("copper",SearchMode.Hybrid,SearchFilter(None,None,None,None,Nil),10,0))
      val ask=g.service.read(TestApplication.current(owner),search)
      val refused=new ModelHttpStatus(429,"fixture status")
      val defect=new IllegalStateException("fixture provider failed")
      def reject(error: Throwable): IO[Unit] = IO { provider.rejection=Some(error) }
      for {
        _ <- reject(new EmbeddingHeld("model-identity","fixture hold"))
        held <- ask
        _ = assertEquals(code(held),Some("embedding-held"))
        cards <- g.service.operation(owner,ClientEnvelope(UUID.randomUUID(),Operation.ArchiveSearch(q("copper"))))
        _ = assertEquals(code(cards),Some("unavailable"))
        _ <- reject(DomainError("model-identity","fixture refused stamp"))
        unstamped <- ask
        _ = assertEquals(code(unstamped),Some("unavailable"))
        _ <- reject(refused)
        status <- ask
        _ = assert(status.left.exists(_ eq refused))
        raised <- g.app.operation(owner,ClientEnvelope(UUID.randomUUID(),search)).attempt
        _ = assert(raised.left.exists(_ eq refused))
        _ <- reject(defect)
        unclassified <- ask.attempt
        _ = assert(unclassified.left.exists(_ eq defect))
        table <- g.service.operation(owner,ClientEnvelope(UUID.randomUUID(),Operation.Archive(q("copper"))))
      } yield assertEquals(code(table),Some("unavailable"))
    }
  }}

  test("a token's rejected selection is receipted; replay after budget exhaustion keeps its actor and costs no fresh charge") { fixture { (config,db) =>
    bootIO(config,db,None) { (g,_,_) =>
      val (_,owner)=AccountFixtures.session(g.auth,reader)
      val issued=g.auth.issueAccountToken(owner,"operator",Vector(Scope.Read.toString,JobOperations.scope),Vector(ponygirls.auth.AccountJson.actor(reader)),true)
      val token=g.auth.bearer(issued.secret)
      val apply=ClientEnvelope(UUID.randomUUID(),Operation.ApplyRetryFailed(config.profile,"0"*64,true))
      for {
        first <- g.app.job(token,apply)
        _ = assertEquals(first.receipt,Some(Receipted(first.result,false,Some(UUID.fromString(issued.token.id)))))
        _ = assert(first.result match { case Result.Error(failure) => failure.code=="conflict"; case _ => false })
        _ <- IO((1 until g.auth.jobs.limits.applyRetryFailed).foreach(_ => g.auth.jobs.charge(reader,JobOperation.ApplyRetryFailed)))
        replay <- g.app.job(token,apply)
        _ = assertEquals(replay,first.copy(receipt=first.receipt.map(_.copy(replayed=true))))
        fresh <- g.service.job(token,apply.copy(requestId=UUID.randomUUID()))
        _ = assert(fresh.left.exists(_.isInstanceOf[JobLimitReached]))
        denied <- g.service.job(token,apply.copy(operation=Operation.CreateGroup("forbidden")))
      } yield assertEquals(code(denied),Some("forbidden"))
    }
  }}

  test("only the committed logout can be delivered after revocation; an unsupported version cannot log out") { fixture { (config,db) =>
    bootIO(config,db,None) { (g,_,_) =>
      val (secret,owner)=AccountFixtures.session(g.auth,reader)
      val logout=ClientEnvelope(UUID.randomUUID(),Operation.Logout())
      val version=Wire.versions.current
      val fresh=IO.blocking(g.auth.browser(secret))
      g.rpc.connection(UUID.randomUUID()).use { connection => for {
        unsupported <- g.rpc.execute(owner,logout,"unsupported",connection).attempt
        _ = assert(unsupported.left.exists { case DomainError("version-mismatch",_) => true; case _ => false })
        live <- fresh
        queued <- g.rpc.execute(live,ClientEnvelope(UUID.randomUUID(),Operation.Whoami()),version,connection)
        handle <- g.rpc.execute(live,ClientEnvelope(UUID.randomUUID(),Operation.McpTestTools()),version,connection)
        catalog <- g.rpc.materialize(handle,fresh,version,g.protocol)
        _ = assert(Wire.decode(ServerEnvelope.codecJson,catalog).result.isInstanceOf[Result.McpTestTools])
        committed <- g.rpc.execute(live,logout,version,connection)
        withheld <- g.rpc.materialize(queued,fresh,version,g.protocol).attempt
        _ = assert(withheld.left.exists { case DomainError("unauthorized",_) => true; case _ => false })
        expired <- g.rpc.materialize(handle,fresh,version,g.protocol).attempt
        _ = assert(expired.left.exists { case DomainError("unauthorized",_) => true; case _ => false })
        sent <- g.rpc.materialize(committed,fresh,version,g.protocol)
        _ = assertEquals(Wire.decode(ServerEnvelope.codecJson,sent).requestId,logout.requestId)
      } yield () }
    }
  }}

  test("boot selects both Archive surfaces, preserving legacy and distinguishing shared lexical pins and preflight") { fixture { (config,db) =>
    var kept=Option.empty[Corpus]
    List(None,Some(SearchSelectionCases.legacy),Some(SearchSelectionCases.shared)).foreach { selection =>
      boot(config,db,selection) { (g,provider,shared) =>
        val corpus=kept.getOrElse(seed(config,g.archive))
        if(db.nonEmpty) kept=Some(corpus)
        import corpus.*
        val identity=g.auth.browser(Fixtures.signIn(g.auth,LoginRequest(reader,"synthetic"))._2)
        def lexical(text: String,expected: List[UUID]): ArchiveSearchResult = {
          val query=q(s"mode:lexical $text")
          val list=table(g,identity,query); val found=cards(g,identity,query)
          assertEquals((ids(list),list.total),(expected,expected.size.toLong),text)
          assertEquals(found.page,list,text)
          assertEquals(found.evidence.map(_.sessionId),expected,text)
          found
        }
        val both=List(published,second)
        val stemmed=lexical("runs",if(shared) both else Nil)
        if(shared) {
          assertEquals(stemmed.page.rows.map(_.matchedView),List(Some(pin),Some(secondPin)))
          assertEquals(stemmed.evidence.map(_.matches.map(_.view)),List(List(pin),List(secondPin)))
          lexical("gallops",both); lexical("grazes",both)
          lexical("the",Nil); lexical("\"!!!\"",Nil)
        }
        val rawHit=lexical("rawonly",if(shared) Nil else List(raw))
        if(!shared) assertEquals(rawHit.evidence.flatMap(_.matches).map(_.view),List(ContentView(1,None)))
        lexical("print",if(shared) Nil else List(published))
        lexical("contextonly",if(shared) Nil else both)
        val title=lexical("unpublishedtitle",List(raw))
        assertEquals(title.page.rows.head.matchedView,Some(ContentView(1,None)))
        assertEquals(title.evidence.head.matches,Nil)
        val found=call(g,identity,Operation.SearchSessionMessages(published,pin,"print",None,10)).asInstanceOf[Result.SessionMessageSearch].result
        assertEquals(found.view,pin)
        assertEquals(found.hits.size,1)
        table(g,identity,q("project:project")); cards(g,identity,q("project:project"))
        provider.calls(Nil)

        provider.rejection=Some(DomainError("model-http","fixture provider refused"))
        val column=q("copper AND zinc").copy(sort=ArchiveSort.MessageCount)
        val invalid=column.copy(cursor=Some(ArchivePaging.cursor(column,reader,Some("not-a-number"),published,pin.revision)))
        for (request <- List(Operation.Archive(invalid),Operation.ArchiveSearch(invalid))) {
          refuse(if(shared) "invalid" else "unavailable")(call(g,identity,request))
          provider.calls(if(shared) Nil else List("copper"))
        }
        if(shared) {
          val ranked=q("copper AND zinc",relevance=true)
          val score="0.10000000000000001"
          val bad=ranked.copy(cursor=Some(ArchivePaging.relevanceCursor(ranked,reader,ManifestArchiveRules.clauseRanking,score,None,published)))
          refuse("invalid")(cards(g,identity,bad)); provider.calls(Nil)
          refuse("unavailable")(cards(g,identity,ranked)); provider.calls(List("copper zinc"))
          provider.rejection=None
          assertEquals(table(g,identity,ranked).total,2L); provider.calls(List("copper","zinc"))
          assertEquals(cards(g,identity,ranked).page.total,2L); provider.calls(List("copper zinc"))

          var reads=0
          val other=identity.copy(user=identity.user.copy(id="b"))
          val access=ArchiveIO.access(IO { reads+=1; if(reads==1) identity else other },ReadBudget.unrestricted)
          refuse("unauthorized")(g.app.read(access,Operation.ArchiveSearch(ranked)).unsafeRunSync())
          provider.calls(List("copper zinc"))

          def readLexical(access: ReadAccess[CheckedIO]): Result =
            g.app.read(access,Operation.ArchiveSearch(q("mode:lexical runs"))).unsafeRunSync()
          var charged=0L
          val measure=ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = charged+=bytes })
          assertEquals(readLexical(ArchiveIO.access(IO.pure(identity),measure)),Result.ArchiveSearch(stemmed): Result)
          assert(charged>0)
          val short=ReadBudget.admitted(ReadAdmission.limited(charged-1).unsafeRunSync())
          refuse("read-budget")(readLexical(ArchiveIO.access(IO.pure(identity),short)))
          reads=0
          val ending=ArchiveIO.access(IO {
            reads+=1
            if(reads==3) throw DomainError("unauthorized","fixture credential was revoked")
            identity
          },measure)
          val before=charged
          refuse("unauthorized")(readLexical(ending))
          assertEquals(charged-before,before)

          val query=q("mode:lexical runs",limit=1,relevance=true)
          val first=table(g,identity,query)
          val cursor=first.nextCursor.getOrElse(fail("the first page must have a suffix"))
          val suffix=query.copy(cursor=Some(cursor))
          val position=ArchivePaging.decode(suffix,reader,true,ManifestArchiveRules.listRanking).get
          assertEquals(position.id,first.rows.head.head.id)
          val last=table(g,identity,suffix)
          assertEquals(first.rows++last.rows,table(g,identity,query.copy(limit=10)).rows)
          assertEquals((ids(first)++ids(last)).toSet,both.toSet)
          assertEquals((first.total,last.total,last.nextCursor),(2L,2L,None))
          assertEquals(cards(g,identity,query).page,first)
          assertEquals(cards(g,identity,suffix).page,last)
          val columnLexical=query.copy(sort=ArchiveSort.MessageCount,preferRelevance=false)
          val columnFirst=table(g,identity,columnLexical)
          val columnNext=columnLexical.copy(cursor=Some(columnFirst.nextCursor.getOrElse(fail("missing column suffix"))))
          val columnLast=cards(g,identity,columnNext).page
          assertEquals(columnFirst.rows++columnLast.rows,table(g,identity,columnLexical.copy(limit=10)).rows)
          val otherRule=ArchivePaging.relevanceCursor(query,reader,ManifestArchiveRules.clauseRanking,"0",None,published)
          refuse("invalid")(table(g,identity,query.copy(cursor=Some(otherRule))))
          provider.calls(Nil)

          db.foreach { database =>
            // Corrupt the posting's join back to the publication while raw Lexical evidence remains readable.
            database.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_search_chunks SET revision=revision+1 WHERE id=?",chunk),1))
            try {
              val query=q("mode:lexical copper")
              val legacy=new PostgresArchiveIndex(database,g.archive.asInstanceOf[PostgresArchive],config)
              assertEquals(ids(legacy.sourceSearch(reader,query,ArchiveExpression.parse(query.expression),Nil,ReadBudget.unrestricted).page),both)
              refuse("projection")(table(g,identity,query))
              refuse("projection")(cards(g,identity,query))
            } finally database.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_search_chunks SET revision=revision-1 WHERE id=?",chunk),1))
          }
        }
      }
    }
  }}
}
