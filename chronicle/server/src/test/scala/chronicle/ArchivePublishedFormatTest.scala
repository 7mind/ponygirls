package chronicle

import chronicle.api.*
import java.util.UUID

/** The two cases of the archive's published format that assert what the port fixes run on both stores in
  * ArchiveIndexContract; the one left here reads a hint index, which only PostgreSQL has over an archive. */
class ArchivePublishedFormatTest extends munit.FunSuite {
  // PostgreSQL-only: its hint reader has no in-memory store over the archive yet (ExpressionHintStore over DummyArchive);
  // the session reads are SessionReadsContract's, search, facets and the tag catalog SearchIndexContract's.
  test("Blackbox GoodCommunication: a published leftover in an old format is unavailable to its session, message, search, facet, tag and hint readers; revision-only reads stay") { OwnerProfilePostgres.withDatabase { (config,db,archive,catalog) =>
    val request=Fixtures.snapshot(); val receipt=archive.ingest("a",request)
    val claim=archive.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300).get
    assert(archive.publish(claim,List(IndexedChunk(Fragments.split(claim.messages.decoded).head.copy(sessionId=receipt.sessionId,tags=List("generated")),List(1.0,0.0,0.0)))))
    val view=archive.session("a",receipt.sessionId).view
    val search=new PostgresSearch(db,archive,config); val hints=new PostgresExpressionHintIndex(db,archive,java.time.Clock.systemUTC())
    val noFilter=SearchFilter(None,None,None,None,Nil); val lexical=SearchQuery("synthetic",SearchMode.Lexical,noFilter,20,0)
    val reads: List[() => Any]=List(
      () => archive.readSession("a",receipt.sessionId,Some(view)),
      () => archive.messages("a",receipt.sessionId,0,100,Some(view)),
      () => search.search("a",lexical,None),
      () => search.facets("a",noFilter),
      () => search.tags("a",TagSearchQuery("",noFilter,None,100,SessionScope.none)),
      () => hints.hints("a",ExpressionHintQuery(ExpressionHintTarget.Archive(),"tag:",4,20)))
    reads.foreach(read => read())
    Fixtures.leftover(db,view.generationId.get) {
      reads.foreach(read => assertEquals(intercept[DomainError](read()).code,"unavailable"))
      val revision=ContentView(1,None)
      assertEquals(archive.messages("a",receipt.sessionId,0,100,Some(revision)).view,revision)
      assertEquals(archive.raw("a",receipt.sessionId,Some(1)).files,request.files)
    }
    assertEquals(search.search("a",lexical,None).hits.map(_.session.id),List(receipt.sessionId))
  }}
}
