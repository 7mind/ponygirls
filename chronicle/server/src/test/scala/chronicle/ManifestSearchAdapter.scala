package chronicle

import chronicle.api.*
import chronicle.storage.memory.{MemoryArchive,MemoryManifestSearch}
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Clock
import java.util.UUID
import scala.concurrent.duration.*
import ponygirls.retrieval.*

private[chronicle] abstract class ManifestSearchAdapter(base: StoreAdapter) extends StoreAdapter {
  import ManifestSearchAdapter.*
  def store(config: Config)(run: ContractStore => Unit): Unit = base.store(config)(run)
  def unstarted(config: Config)(run: (ArchiveLifecycle,AccessEpochs) => Unit): Unit = base.unstarted(config)(run)
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = base.activity(seed)(run)
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = base.hints(seed)(run)
  override def searchIndex(s: ContractStore): SearchIndex = index(s,contractDeadline)
  /** The contract's short rank deadline, shorter than [[ManifestSearchAdapter.contractDeadline]]: honest work of its cases
    * must finish under it in real time. A leg whose honest read is several statements states its own. */
  def shortIndexDeadline: FiniteDuration = 1.second
  def index(s: ContractStore,within: FiniteDuration): SearchIndex
  def units(s: ContractStore): SearchUnits
  final def probe(s: ContractStore)(run: (SearchIndex,() => List[String]) => Unit): Unit = probeWithin(s,contractDeadline)(run)
  def probeWithin(s: ContractStore,within: FiniteDuration)(run: (SearchIndex,() => List[String]) => Unit): Unit
  def preferenceDuring(s: ContractStore,change: () => Unit): SearchIndex = searchIndex(s)
  def publishWithLimit(s: ContractStore,taken: Claim,chunks: List[IndexedChunk],maximum: Int): Boolean

  def publish(s: ContractStore,owner: String,original: IngestRequest,parts: List[Piece]): IngestReceipt = {
    val request=namedPieces(original,parts.map(_.text))
    val receipt=s.archive.ingest(owner,request)
    val taken=s.archive.claim(Set(s.config.profile),ClaimScope.Owner(owner),300).get
    // Keep one piece per historical row. The publication writer only accepts modern annotations;
    // restore any historical excess as raw attributes on the exact pin that this publication installed.
    val legal=parts.map(p => p.copy(tags=p.tags.filter(legalTag).take(ProblemPassages.maximumTags)))
    Check(s.archive.publish(taken,chunks(taken,legal)),"test","synthetic corpus did not publish")
    if(legal!=parts) {
      val view=s.archive.session(owner,receipt.sessionId).view
      val publication=SessionProjection.Publication(view.generationId.get,view.revision,None,request.metadata,parts.flatMap(_.tags))
      units(s).write { (_,pieces,_) =>
        val id=receipt.sessionId.toString
        pieces.describeManifest(id,pieces.manifestHead(id).get,
          ManifestDescription(SessionProjection.publishedAttributes(publication),Set.empty,true,false,None))
      }
    }
    receipt
  }
}

private[chronicle] object ManifestSearchAdapter {
  val contractDeadline: FiniteDuration = 30.seconds
  val clock: Clock = Clock.systemUTC()
  final case class Piece(text: String,tags: List[String],vector: List[Double])
  private def legalTag(tag: String): Boolean = tag.nonEmpty && tag.codePointCount(0,tag.length)<=ProblemPassages.tagScalars
  def namedPieces(original: IngestRequest,texts: List[String]): IngestRequest = {
    val messages=texts.zipWithIndex.map((text,i) => Message(s"m$i",None,"user",text,None,i))
    val raw=messages.map(value => Wire.encode(Message.codecJson,value).noSpaces).mkString("","\n","\n")
    original.copy(messages=messages,files=List(RawFile("source.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
  }
  def chunks(claim: Claim,parts: List[Piece]): List[IndexedChunk] =
    claim.messages.decoded.zip(parts).map((message,piece) => IndexedChunk(Fragments.split(List(message)).head.copy(sessionId=claim.sessionId,
      summary="synthetic",tags=piece.tags),piece.vector))

  private def group(owner: String,reader: String): UUID = UUID.nameUUIDFromBytes(s"$owner/$reader".getBytes(UTF_8))
  def share(s: ContractStore,owner: String,reader: String): Unit = {
    val id=group(owner,reader); val invitation=UUID.randomUUID()
    s.mutations.mutate(owner) { unit => if(!unit.owns(id)) unit.created(id,"shared"); unit.invited(invitation,id,reader) }
    s.mutations.mutate(reader) { unit =>
      Check(unit.invitation(invitation).contains(id),"test","sharing invitation missing")
      unit.accepted(invitation,id)
    }
  }
  def revoke(s: ContractStore,owner: String,reader: String): Unit = s.mutations.mutate(owner)(_.removed(group(owner,reader),reader))
  def enable(s: ContractStore,user: String,enabled: Boolean): Unit = {
    val declared=s.config.copy(users=s.config.users.map(u => if(u.id==user) u.copy(enabled=enabled) else u))
    s.lifecycle.start(s.declaration(declared),_ => ())
  }

  object Memory extends ManifestSearchAdapter(MemoryAdapter) {
    override def refusesNestedSearchWrite: Boolean = true
    private def memory(s: ContractStore): MemoryStore = s.asInstanceOf[MemoryStore]
    def index(s: ContractStore,within: FiniteDuration): SearchIndex = new MemoryManifestSearch(memory(s).storage,within,clock)
    def units(s: ContractStore): SearchUnits = memory(s).storage.searchUnits
    override def preferenceDuring(s: ContractStore,change: () => Unit): SearchIndex = new MemoryManifestSearch(memory(s).storage,contractDeadline,clock) {
      override protected def beforeFence(): Unit = change()
    }
    def probeWithin(s: ContractStore,within: FiniteDuration)(run: (SearchIndex,() => List[String]) => Unit): Unit = {
      val deliveries=scala.collection.mutable.ListBuffer.empty[String]
      val search=new MemoryManifestSearch(memory(s).storage,within,clock) {
        override protected def fetched(selection: String): Unit = { deliveries += selection; () }
      }
      run(search,() => deliveries.toList)
    }
    def publishWithLimit(s: ContractStore,taken: Claim,chunks: List[IndexedChunk],maximum: Int): Boolean =
      memory(s).archive.asInstanceOf[DummyArchive].withManifestPiecesLimit(maximum)(s.archive.publish(taken,chunks))
  }
  object Postgres extends ManifestSearchAdapter(PostgresAdapter) {
    private def postgres(s: ContractStore): PostgresStore = s.asInstanceOf[PostgresStore]
    def index(s: ContractStore,within: FiniteDuration): SearchIndex = new PostgresManifestSearch(postgres(s).postgres,SearchDoor.SharedIndex(within,SearchDoor.Scan.Exact),clock)
    def units(s: ContractStore): SearchUnits = postgres(s).db.searchUnits
    def publishWithLimit(s: ContractStore,taken: Claim,chunks: List[IndexedChunk],maximum: Int): Boolean =
      new PostgresArchive(postgres(s).db,s.config) { override protected def piecesCountLimit: Int = maximum }
        .publishProblems(taken,ProblemsPublication.rows(TestPublications.from(taken,chunks)))
    /** Only the retrieval statements need the Manifest heads relation, not the Chronicle snapshot guards. */
    def withIndexLocked[A](s: ContractStore)(read: => A): A = postgres(s).db.transaction { holder =>
      Sql.exec(holder,"LOCK TABLE pony_retrieval_mf_heads IN ACCESS EXCLUSIVE MODE")
      read
    }
    def trace(s: ContractStore)(run: (PostgresArchive,SourceProbe) => Unit): Unit = {
      val probe=new SourceProbe
      java.sql.DriverManager.registerDriver(probe)
      try {
        val config=s.config.copy(jdbcUrl=probe.url(s.config.jdbcUrl))
        scala.util.Using.resource(Fixtures.database(config,s.catalog))(db => run(new PostgresArchive(db,s.config),probe))
      } finally java.sql.DriverManager.deregisterDriver(probe)
    }
    def probeWithin(s: ContractStore,within: FiniteDuration)(run: (SearchIndex,() => List[String]) => Unit): Unit = trace(s) { (archive,probe) =>
      val search=new PostgresManifestSearch(archive,SearchDoor.SharedIndex(within,SearchDoor.Scan.Exact),clock)
      val delivered=scala.collection.mutable.ListBuffer.empty[String]
      probe.afterBytes(column => if(column=="value") { delivered += "values"; () })
      def fetched(): List[String] = probe.observations.collect {
        case SourceEvent.Query(_,columns) if columns.contains("metadata") && columns.contains("source") => "description"
        case SourceEvent.Query(_,List("id","value")) => "chunk"
      } ++ delivered.toList
      run(search,() => fetched())
    }
  }
}

final class SearchIndexManifestDummyTest extends SearchIndexContract(ManifestSearchAdapter.Memory)
final class SearchIndexManifestPostgresTest extends SearchIndexContract(ManifestSearchAdapter.Postgres) {
  test("a fresh PostgreSQL store does not inherit the previous store's sharing") {
    val leg=ManifestSearchAdapter.Postgres
    val config=Fixtures.config()
    val reader="a"; val owner="b"
    val query=SearchQuery("needle",SearchMode.Lexical,SearchFilter(None,None,None,None,Nil),10,0)
    def publish(s: ContractStore): UUID =
      leg.publish(s,owner,Fixtures.snapshot(),List(ManifestSearchAdapter.Piece("needle",Nil,ProblemPublicationFixtures.vector))).sessionId
    def found(s: ContractStore,by: String): List[UUID] =
      leg.searchIndex(s).search(by,query,None).hits.map(_.session.id)

    PostgresAdapter.database(config) { s =>
      s.share(owner,reader)
      val shared=publish(s)
      // A start picks up fixture sharing, which was arranged directly in the directory.
      s.db.initialize()
      assertEquals(found(s,reader),List(shared))
    }
    PostgresAdapter.database(config) { s =>
      val privateSession=publish(s)
      assertEquals(found(s,owner),List(privateSession))
      assertEquals(found(s,reader),Nil)
    }
  }
}
