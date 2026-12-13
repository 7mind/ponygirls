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
import ponygirls.storage.Store
import scala.collection.mutable.ListBuffer

private[chronicle] final class ArchiveSharedApplicationGraph(val app: Application,val archive: SessionArchive & SessionReads,
    val lifecycle: ArchiveLifecycle,val declaration: ArchiveDeclaration,val auth: Auth)

private[chronicle] abstract class ArchiveSharedApplicationCases extends munit.FunSuite {
  protected def fixture(run: (Config,Option[Database]) => Unit): Unit
  private val vector=ProblemPublicationFixtures.vector
  private val reader="a"

  private final class Provider extends Embedder {
    val requests=ListBuffer.empty[String]
    var failed=false
    def documents(owner: String,texts: List[String]): IO[List[List[Double]]]=IO(fail("Archive queried the document provider"))
    def query(owner: String,text: String): IO[List[Double]]=IO {
      assertEquals(owner,reader)
      requests+=text
      if(failed) throw DomainError("model-http","fixture provider refused")
      vector
    }
    def calls(expected: List[String]): Unit = { assertEquals(requests.toList,expected); requests.clear() }
  }
  private def boot(config: Config,db: Option[Database],selection: Option[Json])(run: (ArchiveSharedApplicationGraph,Provider,Boolean) => Unit): Unit = {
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
      // SessionReads and SessionArchive are the same archive on both production bindings.
      make[ArchiveSharedApplicationGraph].from { (app: Application,archive: SessionArchive,lifecycle: ArchiveLifecycle,declaration: ArchiveDeclaration,auth: Auth) =>
        new ArchiveSharedApplicationGraph(app,archive.asInstanceOf[SessionArchive & SessionReads],lifecycle,declaration,auth)
      }
    }
    val module=Main.servingGraph(graph,settings,Client.fromHttpApp[IO](HttpApp.notFound[IO]),ModelFixtures.declared(settings)).overriddenBy(overrides)
    ChronicleInjector().produceGet[ArchiveSharedApplicationGraph](module,Main.servingActivation(file)).use { g => IO.blocking {
      if(file.storage==Store.Memory) g.lifecycle.start(g.declaration,_ => ())
      run(g,provider,shared)
    }}.unsafeRunSync()
  }

  private final case class Corpus(published: UUID,second: UUID,raw: UUID,pin: ContentView,secondPin: ContentView,chunk: UUID)
  private def seed(config: Config,archive: SessionArchive & SessionReads): Corpus = {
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

        provider.failed=true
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
          provider.failed=false
          assertEquals(table(g,identity,ranked).total,2L); provider.calls(List("copper","zinc"))
          assertEquals(cards(g,identity,ranked).page.total,2L); provider.calls(List("copper zinc"))

          var reads=0
          val other=identity.copy(user=identity.user.copy(id="b"))
          val access=ReadAccess(IO { reads+=1; if(reads==1) identity else other },ReadBudget.unrestricted)
          refuse("unauthorized")(g.app.read(access,Operation.ArchiveSearch(ranked)).unsafeRunSync())
          provider.calls(List("copper zinc"))

          def readLexical(access: ReadAccess): Result =
            g.app.read(access,Operation.ArchiveSearch(q("mode:lexical runs"))).unsafeRunSync()
          var charged=0L
          val measure=ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = charged+=bytes })
          assertEquals(readLexical(ReadAccess(IO.pure(identity),measure)),Result.ArchiveSearch(stemmed): Result)
          assert(charged>0)
          val short=ReadBudget.admitted(ReadAdmission.limited(charged-1).unsafeRunSync())
          refuse("read-budget")(readLexical(ReadAccess(IO.pure(identity),short)))
          reads=0
          val ending=ReadAccess(IO {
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
