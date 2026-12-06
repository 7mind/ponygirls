package chronicle

import chronicle.api.*
import java.util.UUID
import ponygirls.retrieval.CandidatePolicy
import scala.concurrent.duration.*
import scala.util.Using

/** Search by the vectors of a space of the form `text`
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R9 to SV.R15), and that a space of the form
  * `piece` is searched by the statements of the release before the unit (SV.R22, N7). On the suite's database, through
  * PostgreSQL's adapters of the ports. */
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
  private def vectorStatements(sent: List[String]): List[String] =
    sent.map(PieceStatements.text).distinct.filter(statement => List("<=>","vector_dims","hnsw.","ch_embedding_spaces","ch.embedding","::vector","halfvec","ch_text_").exists(statement.contains))

  test("N7: the searches of a space of the form piece send the statements of the release before the unit: the legs of Search and of an Archive operand through the index and exactly, the counts, the hybrid legs, the oracle, and the settings of a scan") { PostgresAdapter.database(Fixtures.config(),SpaceForm.Piece) { store =>
    // Twice a batch of the index's scan of pieces that the reader may not read, nearest to the query: a first pass
    // that ends after one batch (SemanticLegBudgetTest's fixture) is short, so the count and the second pass follow.
    (0 until 2).foreach(session => publish(store,"c","hidden",spread(s"hidden $session",CandidatePolicy.efSearch,0.002+0.125*session,0.127+0.125*session)))
    val visible=(0 until 2).toList.map(session => publish(store,"a","main",spread(s"main $session",5,0.3+0.02*session,0.31+0.02*session)))
    store.db.transaction(c => Sql.exec(c,"ANALYZE"))
    val recorded=new RecordedStatements
    Using.resource(Database.withFactory(store.config,IndexProfileCatalog.current(store.config),recorded)) { db =>
      val archive=new PostgresArchive(db,store.config)
      val budget=SemanticLegBudget(1,50,10000,64,5000)
      val search=new PostgresSearch(db,archive,store.config,budget,LexicalRanking.production)
      val many=new PostgresSearch(db,archive,store.config,budget,LexicalRanking(SearchPolicy.rankedPieces,SearchPolicy.rankedSessionPieces,-1,SearchPolicy.rankedWindow))
      val filtered=SearchFilter(Some("main"),None,Some("2000-01-01T00:00:00Z"),None,List("t"))
      def asked(text: String,mode: SearchMode,filter: SearchFilter): SearchQuery = SearchQuery(text,mode,filter,20,0)
      val scope=SessionScope(visible,Nil)
      recorded.taken()
      assertEquals(search.search("a",asked("",SearchMode.Semantic,none),Some(east)).total,2)
      assertEquals(search.search("a",asked("",SearchMode.Semantic,filtered),Some(east)).total,0)
      assertEquals(search.search("a",asked("",SearchMode.Semantic,none),scope,Some(east),ReadBudget.unrestricted).total,2)
      assertEquals(search.search("a",asked("needle",SearchMode.Hybrid,none),Some(east)).total,2)
      assertEquals(search.search("a",asked("",SearchMode.Hybrid,none),Some(east)).total,2)
      assertEquals(many.search("a",asked("needle",SearchMode.Hybrid,none),Some(east)).total,2)
      assertEquals(search.search("a",asked("needle",SearchMode.Hybrid,none),scope,Some(east),ReadBudget.unrestricted).total,2)
      assertEquals(search.search("a",asked("",SearchMode.Lexical,none),None).total,2)
      assertEquals(search.searchLegacy("a",asked("",SearchMode.Semantic,none),Some(east)).total,2)
      assertEquals(search.searchLegacy("a",asked("needle",SearchMode.Hybrid,none),Some(east)).total,2)
      assertEquals(search.searchLegacy("a",asked("needle",SearchMode.Lexical,none),None).total,2)
      val index=new PostgresArchiveIndex(db,archive,store.config,budget)
      def operands(expression: String,limit: Int): (ArchiveQuery,ParsedArchiveExpression,List[ArchiveVector]) = {
        val query=ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,limit,true); val parsed=ArchiveExpression.parse(query.expression)
        (query,parsed,parsed.textOperands.map(ArchiveVector(_,east)))
      }
      def browse(expression: String): ArchiveResult = { val (query,parsed,vectors)=operands(expression,100); index.browse("a",query,parsed,vectors) }
      assertEquals(browse("mode:semantic needle").rows.size,2)
      val (query,parsed,vectors)=operands("mode:semantic needle",ArchiveSearchPolicy.maximumPageSize)
      assertEquals(index.sourceSearch("a",query,parsed,vectors,ReadBudget.unrestricted).page.rows.size,2)
      assertEquals(browse("project:main needle").rows.size,2)
    }
    assertEquals(vectorStatements(recorded.taken()),PieceSearchStatements.sent)
  }}
}
