package ponygirls.retrieval.postgres

import cats.effect.IO
import ponygirls.auth.{IndexingChoice,IndexingPolicy,IndexingPreferenceSql,IndexingService}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.*
import java.sql.{Connection,DriverManager}
import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.FiniteDuration
import scala.util.Using

/** PostgreSQL through `PostgresRetrieval`: the owned test database, a connection and a transaction for each unit of work. */
private[postgres] object PostgresBackend extends Backend {
  def manifestCapabilities: ManifestCapabilities = ManifestCapabilities(stagedVersions=true,carriedRanges=true,e13=true,raisedPieceLimit=true,collectionBacklog=true)
  override def manifestFixture(profile: RetrievalProfile,window: Int,initial: ManifestCallerRows): ManifestFixture =
    new ManifestPgFixture(profile,window,initial)
  val service=IndexingService.Manure
  def url: String = sys.env.getOrElse("CHRONICLE_TEST_JDBC",throw new IllegalStateException("CHRONICLE_TEST_JDBC required: real PostgreSQL tests must execute"))
  def tx[A](run: Connection => A): A = Using.resource(DriverManager.getConnection(url,"postgres","")) { c =>
    c.setAutoCommit(false)
    try { val out=run(c); c.commit(); out } catch { case scala.util.control.NonFatal(e) => c.rollback(); throw e }
  }
  /** The index as a store whose transactions begin with `prepare`. */
  def store(index: PostgresRetrieval,prepare: Connection => Unit): RetrievalStore = index.units(new RetrievalTransactions {
    def transaction[A](run: Connection => A): IO[A] = IO.uncancelable(_ => IO.blocking(tx { c => prepare(c); run(c) }))
  })
  def store(index: PostgresRetrieval): RetrievalStore = store(index,_ => ())
  def index(namespace: String,profile: Option[RetrievalProfile],candidatesPerLeg: Int,policy: Option[IndexingPolicy]): RetrievalStore = {
    val index=new PostgresRetrieval(namespace,profile,candidatesPerLeg,SemanticScan.Adaptive(PostgresCandidatePolicy.exactScanChunks),policy.map(service -> _))
    tx(index.initialize)
    store(index)
  }
  override def admissionManifest(namespace: String): RetrievalStore = {
    val index=PostgresRetrieval.manifest(namespace,None,CandidatePolicy.candidatesPerLeg,None)
    store(index,c => ())
  }
  override def omitPublishedVector(namespace: String,source: String,ordinal: Int): Unit = tx { c =>
    val changed=Jdbc.exec(c,"""UPDATE pony_retrieval_chunks ch SET embedding='[1]'::vector FROM pony_retrieval_sources s
      WHERE s.namespace=? AND s.id=? AND ch.namespace=s.namespace AND ch.source_id=s.id AND ch.generation=s.published AND ch.ordinal=?""",
      Jdbc.key(namespace),Jdbc.key(source),ordinal)
    require(changed==1,"the fault fixture must find one installed piece")
  }
  /** The transactions of a store's units: a connection and a transaction of the owned test database for each. */
  val transactions: RetrievalTransactions = new RetrievalTransactions {
    def transaction[A](run: Connection => A): IO[A] = IO.uncancelable(_ => IO.blocking(tx(run)))
  }
  /** The adapter itself over the rows of `namespace`, as `index` makes it, without its tables' initialization. */
  def adapter(namespace: String,profile: Option[RetrievalProfile],policy: Option[IndexingPolicy]): PostgresRetrieval =
    new PostgresRetrieval(namespace,profile,CandidatePolicy.candidatesPerLeg,SemanticScan.Adaptive(PostgresCandidatePolicy.exactScanChunks),policy.map(service -> _))
  def probe(namespace: String,profile: Option[RetrievalProfile],policy: Option[IndexingPolicy],clock: IO[Instant],deadline: FiniteDuration): IndexProbe =
    adapter(namespace,profile,policy).probe(transactions,clock,deadline)
  def replaceRuleDigest(namespace: String,from: String,to: String): Boolean = tx { c =>
    Jdbc.one(c,"SELECT to_regclass('pony_retrieval_lex_rules') IS NOT NULL")(_.getBoolean(1)).contains(true) &&
      Jdbc.exec(c,"UPDATE pony_retrieval_lex_rules SET spec_sha256=? WHERE namespace=? AND spec_sha256=?",to,Jdbc.key(namespace),from)==1
  }
  /** The rows of the namespace in every table of the library, read from the catalogue ([[SchemaSnapshot]]). */
  def held(namespace: String): AnyRef = tx(c => SchemaSnapshot.read(c,Set(namespace)).rows)
  def choose(policy: IndexingPolicy,owner: String,choice: IndexingChoice): Unit = tx(c => { IndexingPreferenceSql.store(c,service,policy).setChoice(owner,choice); () })
  def endLeases(namespace: String): Unit = tx(c => { Jdbc.exec(c,"UPDATE pony_retrieval_jobs SET lease_until=clock_timestamp()-interval '1 second' WHERE namespace=? AND state='Running'",Jdbc.key(namespace)); () })
}

private[postgres] trait OnPostgres extends BackendSuite {
  override protected def admissionReadback: Boolean = true
  override protected def unbuiltRestoreDoomsJoint: Boolean = true
  override protected def manifestCapabilities: ManifestCapabilities = PostgresBackend.manifestCapabilities
  protected def backend(): Backend = PostgresBackend
}
/** For PostgreSQL-only cases: the adapter itself and its connections, beside the store the dual cases use. */
private[postgres] final class PgFixture(val profile: Option[RetrievalProfile],candidatesPerLeg: Int,exactScanChunks: Int) {
  def this(profile: Option[RetrievalProfile],candidatesPerLeg: Int) = this(profile,candidatesPerLeg,PostgresCandidatePolicy.exactScanChunks)
  def this(profile: Option[RetrievalProfile]) = this(profile,CandidatePolicy.candidatesPerLeg)
  val index=new PostgresRetrieval("controlled-"+UUID.randomUUID().toString,profile,candidatesPerLeg,exactScanChunks)
  def url: String = PostgresBackend.url
  def tx[A](run: Connection => A): A = PostgresBackend.tx(run)
  tx(index.initialize)
  val store=new IndexUnderTest(PostgresBackend.store(index))
}
