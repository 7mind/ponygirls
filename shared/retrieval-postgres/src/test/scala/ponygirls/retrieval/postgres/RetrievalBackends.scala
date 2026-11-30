package ponygirls.retrieval.postgres

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import ponygirls.auth.{IndexingChoice,IndexingPolicy,IndexingPreference,IndexingPreferenceSql,IndexingService}
import ponygirls.retrieval.*
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import java.sql.{Connection,DriverManager}
import java.time.{Duration,Instant}
import java.util.UUID
import java.util.concurrent.atomic.{AtomicBoolean,AtomicInteger,AtomicReference}
import scala.concurrent.duration.FiniteDuration
import scala.util.Using

private[postgres] object ControlledFixtures {
  val profile=RetrievalProfile(EmbeddingSpace("controlled-fixture","immutable-v1",3,false,"","","cosine"),"controlled-metadata-v1")
  val field=AttributeKey.parse("project")
  val provenance=ChunkProvenance("metadata",Some("/description"),None,None)
  val vector=List(1.0,0.0,0.0)
  val modes=List(RetrievalMode.Lexical,RetrievalMode.Semantic,RetrievalMode.Hybrid)
  def source(id: String,text: String,audience: Set[String]): SourceProjection = SourceProjection(id,"version-1",List(InputChunk("first",text,provenance)),Vector(ProjectionAttribute(field,AttributeValue("controlled"))),audience,true,false,None)
  def query(mode: RetrievalMode): RetrievalQuery = RetrievalQuery(Principals.one("reader"),"alpha",mode,Vector.empty,false,0,100,EpochSeconds(BigDecimal("4102444800")))
  /** The code of the refusal a call ended with. */
  def refusal(error: Throwable): String = error match {
    case e: RetrievalError => e.code
    case other => throw other
  }
}
/** Retry clock advanced by the test; nothing sleeps for a back-off. */
private[postgres] final class ManualClock(start: Instant) {
  private val current=new AtomicReference(start)
  val now: IO[Instant] = IO(current.get)
  def advance(by: FiniteDuration): Unit = current.updateAndGet(_.plusNanos(by.toNanos))
}

/** What the contract suites ask of an implementation beyond the port: indexes over one set of durable rows, the account
  * preferences an account-controlled index reads, and the end of leases. */
private[postgres] trait Backend {
  /** An index of `namespace` over the backend's rows, with its ranking window; account-controlled under `policy` when given. */
  def index(namespace: String,profile: Option[RetrievalProfile],candidatesPerLeg: Int,policy: Option[IndexingPolicy]): RetrievalStore
  /** The account's own choice, as its account plane sets it under `policy`. */
  def choose(policy: IndexingPolicy,owner: String,choice: IndexingChoice): Unit
  /** Lets every lease taken so far in the namespace run out. */
  def endLeases(namespace: String): Unit
}
/** The in-memory index: rows of its own for each backend, preferences kept as the account library keeps them, and the
  * system clock moved ahead by what a case lets pass. */
private[postgres] final class MemoryBackend extends Backend {
  private val rows=new MemoryRetrieval.Rows
  private var ahead=Duration.ZERO
  private var preferences=Map.empty[String,IndexingPreference]
  private def now(): Instant = synchronized(Instant.now().plus(ahead))
  private def preference(owner: String): IndexingPreference = synchronized(preferences.getOrElse(owner,IndexingPreference.inherited))
  def index(namespace: String,profile: Option[RetrievalProfile],candidatesPerLeg: Int,policy: Option[IndexingPolicy]): RetrievalStore =
    RetrievalStore.memory(new MemoryRetrieval(namespace,profile,candidatesPerLeg,policy.map { applied => new IndexingAllowance {
      def allows(owner: String): Boolean = preference(owner).enabled(applied)
      def epoch(owner: String): Long = preference(owner).epoch
    } },rows,() => now()))
  /** As `IndexingPreferenceSql` changes a row: the epoch advances when the effective setting changes. */
  def choose(policy: IndexingPolicy,owner: String,choice: IndexingChoice): Unit = synchronized {
    val before=preference(owner); val requested=before.copy(choice=choice)
    if(before!=requested) preferences=preferences.updated(owner,requested.copy(epoch=if(before.enabled(policy)==requested.enabled(policy)) before.epoch else before.epoch+1))
  }
  def endLeases(namespace: String): Unit = synchronized { ahead=ahead.plusSeconds(RetrievalUnit.MaxLeaseSeconds+1L) }
}
/** PostgreSQL through `PostgresRetrieval`: the owned test database, a connection and a transaction for each unit of work. */
private[postgres] object PostgresBackend extends Backend {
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
    val index=new PostgresRetrieval(namespace,profile,candidatesPerLeg,SemanticScan.Adaptive(CandidatePolicy.exactScanChunks),policy.map(service -> _))
    tx(index.initialize)
    store(index)
  }
  def choose(policy: IndexingPolicy,owner: String,choice: IndexingChoice): Unit = tx(c => { IndexingPreferenceSql.store(c,service,policy).setChoice(owner,choice); () })
  def endLeases(namespace: String): Unit = tx(c => { Jdbc.exec(c,"UPDATE pony_retrieval_jobs SET lease_until=clock_timestamp()-interval '1 second' WHERE namespace=? AND state='Running'",Jdbc.key(namespace)); () })
}

/** An index through the production seam, with the calls the cases repeat. */
private[postgres] final class IndexUnderTest(val store: RetrievalStore) {
  def namespace: String = store.namespace
  def unit[A](work: RetrievalUnit => A): A = store.unit(work).unsafeRunSync()
  def read[A](work: RetrievalReads => A): A = store.read(work).unsafeRunSync()
  def put(source: SourceProjection): Unit = unit(_.put(source))
  def remove(id: String): Unit = unit(_.remove(id))
  def purge(id: String): Unit = unit(_.purge(id))
  def claim(): Option[WorkClaim] = unit(_.claim(30,Instant.now()))
  /** Embeds every due job with the fixtures' vector and publishes it, each call a unit of work as a worker's are. */
  def publishAll(): Unit = {
    var next=claim()
    while(next.nonEmpty) {
      val work=next.get
      if(work.chunks.nonEmpty) unit(_.accept(work,0,List.fill(work.chunks.size)(ControlledFixtures.vector)))
      unit(_.publish(work))
      next=claim()
    }
  }
  /** As a service's queries read: in a unit of work that only reads. */
  def search(query: RetrievalQuery): RetrievalPage = read(_.search(query,Option.when(query.mode!=RetrievalMode.Lexical)(ControlledFixtures.vector)))
  def visible(query: RetrievalQuery,id: String): Boolean = read(_.visible(query,id))
}
/** A call of the index that a unit of work makes. */
private[postgres] enum IndexCall { case Put, BackfillPublishedOwners, Remove, Purge, Claim, Renew, Accepted, Accept, Publish, Fail, RequireCurrent, Search, Visible }
/** Where a failure of the store falls. */
private[postgres] enum FailurePoint {
  /** The store runs `work` to its end and then refuses the unit: nothing of it exists. */
  case Refused
  /** The store commits the unit and then fails: all of it exists, and the caller is not told. */
  case AfterCommit
}
/** A store that fails by itself where a case says. `failNext`: the next unit of work that makes `call` fails with a
  * [[StorageFailure]] of the class, refused or after its commit. `refuse`: of the units of work that make `call`,
  * counted from 1, those that `which` names are refused with the class, and `refused` then runs with the unit's
  * number, after the unit and outside it. Only an unknown outcome can follow a commit: the other classes say that
  * nothing of the unit exists. A unit that `work` itself fails is not refused. Every other unit is the inner store's. */
private[postgres] final class FailingStore(inner: RetrievalStore) extends RetrievalStore {
  private final class Plan(val call: IndexCall,val failureClass: StorageFailureClass,val point: FailurePoint,val which: Int => Boolean,val refused: Int => Unit) {
    val units=new AtomicInteger
  }
  private val armed=new AtomicReference(Option.empty[Plan])
  def failNext(call: IndexCall,failureClass: StorageFailureClass,point: FailurePoint): Unit = {
    require(point==FailurePoint.Refused || failureClass==StorageFailureClass.OutcomeUnknown,"only an unknown outcome can follow a commit")
    armed.set(Some(new Plan(call,failureClass,point,_==1,_ => ())))
  }
  def refuse(call: IndexCall,failureClass: StorageFailureClass,which: Int => Boolean,refused: Int => Unit): Unit =
    armed.set(Some(new Plan(call,failureClass,FailurePoint.Refused,which,refused)))
  def namespace: String = inner.namespace
  def controlsIndexing: Boolean = inner.controlsIndexing
  def failureCode(error: Throwable): Option[String] = inner.failureCode(error)
  private class Reads(view: RetrievalReads,made: IndexCall => Unit) extends RetrievalReads {
    def accepted(claim: WorkClaim,firstOrdinal: Int,count: Int): Option[List[List[Double]]] = { made(IndexCall.Accepted); view.accepted(claim,firstOrdinal,count) }
    def requireCurrent(claim: WorkClaim): Unit = { made(IndexCall.RequireCurrent); view.requireCurrent(claim) }
    def search(query: RetrievalQuery,vector: Option[List[Double]]): RetrievalPage = { made(IndexCall.Search); view.search(query,vector) }
    def visible(query: RetrievalQuery,id: String): Boolean = { made(IndexCall.Visible); view.visible(query,id) }
    def visible(query: RetrievalQuery,hit: RetrievalHit): Boolean = { made(IndexCall.Visible); view.visible(query,hit) }
  }
  private final class Whole(view: RetrievalUnit,made: IndexCall => Unit) extends Reads(view,made) with RetrievalUnit {
    def put(source: SourceProjection): Unit = { made(IndexCall.Put); view.put(source) }
    def backfillPublishedOwners(id: String)(ownersForVersion: String => Set[String]): Unit = { made(IndexCall.BackfillPublishedOwners); view.backfillPublishedOwners(id)(ownersForVersion) }
    def remove(id: String): Unit = { made(IndexCall.Remove); view.remove(id) }
    def purge(id: String): Unit = { made(IndexCall.Purge); view.purge(id) }
    def claim(leaseSeconds: Int,now: Instant): Option[WorkClaim] = { made(IndexCall.Claim); view.claim(leaseSeconds,now) }
    def renew(claim: WorkClaim,leaseSeconds: Int): Unit = { made(IndexCall.Renew); view.renew(claim,leaseSeconds) }
    def accept(claim: WorkClaim,firstOrdinal: Int,vectors: List[List[Double]]): Unit = { made(IndexCall.Accept); view.accept(claim,firstOrdinal,vectors) }
    def publish(claim: WorkClaim): String = { made(IndexCall.Publish); view.publish(claim) }
    def fail(claim: WorkClaim,now: Instant): Option[Instant] = { made(IndexCall.Fail); view.fail(claim,now) }
  }
  /** `run` gets what tells the store of a call, and what ends a unit whose `work` has returned. */
  private def failing[A](run: ((IndexCall => Unit),(A => A)) => IO[A]): IO[A] = IO.defer {
    val taken=new AtomicReference(Option.empty[(Plan,Int)])
    val counted=new AtomicBoolean(false)
    // A unit counts once among those that make the call, however often it makes it.
    def made(call: IndexCall): Unit = armed.get.filter(_.call==call).foreach { plan =>
      if(counted.compareAndSet(false,true)) {
        val number=plan.units.incrementAndGet()
        if(plan.which(number)) taken.set(Some((plan,number)))
      }
    }
    // Inside the unit, once `work` has returned: a refused unit throws there, so the inner store keeps nothing of it.
    def ended(result: A): A = taken.get match {
      case Some((plan,_)) if plan.point==FailurePoint.Refused => throw StorageFailure(plan.failureClass,None)
      case _ => result
    }
    run(made,ended).attempt.flatMap {
      case Right(result) => taken.get match {
        case Some((plan,_)) if plan.point==FailurePoint.AfterCommit => IO.raiseError(StorageFailure(plan.failureClass,None))
        case _ => IO.pure(result)
      }
      case Left(failure) => taken.get match {
        case Some((plan,number)) if failure==StorageFailure(plan.failureClass,None) => IO.blocking(plan.refused(number)) *> IO.raiseError(failure)
        case _ => IO.raiseError(failure)
      }
    }
  }
  def unit[A](work: RetrievalUnit => A): IO[A] = failing[A]((made,ended) => inner.unit(view => ended(work(new Whole(view,made)))))
  def read[A](work: RetrievalReads => A): IO[A] = failing[A]((made,ended) => inner.read(view => ended(work(new Reads(view,made)))))
}
/** One namespace of a backend for one case. `index`: as a service without account control opens it. */
private[postgres] final class IndexFixture(val backend: Backend,val profile: Option[RetrievalProfile],val candidatesPerLeg: Int) {
  val namespace="controlled-"+UUID.randomUUID().toString
  /** Another index over the same rows of the namespace: another profile, another window, or account control. */
  def open(profile: Option[RetrievalProfile],candidatesPerLeg: Int,policy: Option[IndexingPolicy]): IndexUnderTest = new IndexUnderTest(backend.index(namespace,profile,candidatesPerLeg,policy))
  val index: IndexUnderTest = open(profile,candidatesPerLeg,None)
  def endLeases(): Unit = backend.endLeases(namespace)
  /** Another namespace of the same backend. */
  def beside(profile: Option[RetrievalProfile]): IndexFixture = new IndexFixture(backend,profile,candidatesPerLeg)
}
/** A suite of cases written against the port and run by a `Memory...` and a `Postgres...` class. */
private[postgres] abstract class BackendSuite extends munit.FunSuite {
  /** The backend of a case; rows of its own at each call where the implementation has them to give. */
  protected def backend(): Backend
  protected def fixture(profile: Option[RetrievalProfile],candidatesPerLeg: Int): IndexFixture = new IndexFixture(backend(),profile,candidatesPerLeg)
  protected def fixture(profile: Option[RetrievalProfile]): IndexFixture = fixture(profile,CandidatePolicy.candidatesPerLeg)
  protected def fixture(): IndexFixture = fixture(Some(ControlledFixtures.profile))
}
private[postgres] trait OnMemory extends BackendSuite {
  protected def backend(): Backend = new MemoryBackend
}
private[postgres] trait OnPostgres extends BackendSuite {
  protected def backend(): Backend = PostgresBackend
}
/** For PostgreSQL-only cases: the adapter itself and its connections, beside the store the dual cases use. */
private[postgres] final class PgFixture(val profile: Option[RetrievalProfile],candidatesPerLeg: Int,exactScanChunks: Int) {
  def this(profile: Option[RetrievalProfile],candidatesPerLeg: Int) = this(profile,candidatesPerLeg,CandidatePolicy.exactScanChunks)
  def this(profile: Option[RetrievalProfile]) = this(profile,CandidatePolicy.candidatesPerLeg)
  val index=new PostgresRetrieval("controlled-"+UUID.randomUUID().toString,profile,candidatesPerLeg,exactScanChunks)
  def url: String = PostgresBackend.url
  def tx[A](run: Connection => A): A = PostgresBackend.tx(run)
  tx(index.initialize)
  val store=new IndexUnderTest(PostgresBackend.store(index))
}
