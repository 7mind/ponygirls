package ponygirls.retrieval.contract

import cats.effect.IO
import cats.effect.unsafe.IORuntime
import ponygirls.auth.{IndexingChoice,IndexingPolicy,IndexingPreference}
import ponygirls.retrieval.*
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import java.time.{Duration,Instant}
import java.util.UUID
import java.util.concurrent.atomic.{AtomicBoolean,AtomicInteger,AtomicReference}
import scala.concurrent.duration.FiniteDuration

// The contract suites of the retrieval index: every case is stated against the port (`RetrievalUnit`, `RetrievalStore`, the
// worker over them) and run on each store by a concrete class in the module of that store's adapter. They live here, in
// the test sources of the module that holds `RetrievalStore`, so that a module without PostgreSQL can run them.

private[retrieval] object ControlledFixtures {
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
private[retrieval] final class ManualClock(start: Instant) {
  private val current=new AtomicReference(start)
  val now: IO[Instant] = IO(current.get)
  def advance(by: FiniteDuration): Unit = current.updateAndGet(_.plusNanos(by.toNanos))
}

private[retrieval] final case class ManifestCapabilities(stagedVersions: Boolean,carriedRanges: Boolean,e13: Boolean,
  raisedPieceLimit: Boolean=false,collectionBacklog: Boolean=false) {
  require(stagedVersions || (!carriedRanges && !e13 && !raisedPieceLimit && !collectionBacklog),
    "carried ranges, E13, the raised piece limit and collection backlog require staged versions")
}
private[retrieval] object ManifestCapabilities {
  val Neither: ManifestCapabilities = ManifestCapabilities(false,false,false)
}
private[retrieval] final case class ManifestCallerRows(authority: Option[ManifestAuthority],allowed: Boolean,policyEpoch: Long,
  rows: Map[Incarnation,String],detached: Set[Incarnation])
private[retrieval] trait ManifestCaller {
  def get: ManifestCallerRows
  def set(value: ManifestCallerRows): Unit
}
private[retrieval] trait ManifestFixture {
  def unit[A](work: (RetrievalUnit,RetrievalUnit,ManifestCaller) => A): A
  def withTargetProfile[A](profile: RetrievalProfile)(work: (RetrievalUnit,RetrievalUnit,ManifestCaller) => A): A =
    throw RetrievalError.unavailable(UnavailableReason.RestoreNotImplemented)
  def publishedVectorPagePieces: Int = throw RetrievalError.unavailable(UnavailableReason.RestoreNotImplemented)
  def maxSealSteps(logicalPieces: Int): Int
  def maxCollectionSteps: Int
  def storeTime(): Instant = throw RetrievalError.unavailable(UnavailableReason.CollectionBacklogNotImplemented)
  def descriptionPagePairs: Int
  def hasDescriptionPage(token: DescriptionToken,first: Int): Boolean
  def hasPart(token: StageToken,first: Int): Boolean
  def omitPiece(source: String,ordinal: Int,wholePart: Boolean): Unit
  def purge(source: String,expected: Incarnation,both: Boolean): Unit
  def collectServiceRow(): Boolean
  def heldServiceRow(incarnation: Incarnation): Option[String]
  def visibleServiceRow(incarnation: Incarnation): Option[String]
}

/** What the contract suites ask of an implementation beyond the port: indexes over one set of durable rows, the account
  * preferences an account-controlled index reads, and the end of leases. */
private[retrieval] trait Backend {
  def manifestCapabilities: ManifestCapabilities
  def manifestFixture(profile: RetrievalProfile,window: Int,initial: ManifestCallerRows): ManifestFixture =
    throw RetrievalError.unavailable(UnavailableReason.ManifestNotImplemented)
  /** A profileless Manifest view of a namespace already opened by the admission readback case. */
  def admissionManifest(namespace: String): RetrievalStore =
    throw RetrievalError.unavailable(UnavailableReason.AdmissionReadbackNotImplemented)
  /** An index of `namespace` over the backend's rows, with its ranking window; account-controlled under `policy` when given. */
  def index(namespace: String,profile: Option[RetrievalProfile],candidatesPerLeg: Int,policy: Option[IndexingPolicy]): RetrievalStore
  /** The account's own choice, as its account plane sets it under `policy`. */
  def choose(policy: IndexingPolicy,owner: String,choice: IndexingChoice): Unit
  /** Lets every lease taken so far in the namespace run out. */
  def endLeases(namespace: String): Unit
  /** The probe of the index that `index` gives over the rows of `namespace` with this profile and policy: its store's
    * own ([[IndexProbe.memory]], `PostgresRetrieval.probe`, `ClickHouseRetrieval.probe`), at the instants of `clock`,
    * its statement ended by the store at `deadline` where the store has a statement to end. */
  def probe(namespace: String,profile: Option[RetrievalProfile],policy: Option[IndexingPolicy],clock: IO[Instant],deadline: FiniteDuration): IndexProbe
  /** Replace the digest in the namespace's existing lexical identity row, only if it holds `from`.
    * False if the namespace has no such marker. Used to exercise a live handle across a rule change. */
  def replaceRuleDigest(namespace: String,from: String,to: String): Boolean
  /** What the backend holds of the namespace, as one value: two answers are equal exactly while nothing of the
    * namespace was written between them. */
  def held(namespace: String): AnyRef
  /** T3 fault fixture: keep independently counted admitted pieces and remove a required physical vector.
    * Durable T3 legs must supply this fault in their own test backends (see T3.md); no successful skip. */
  def omitPublishedVector(namespace: String,source: String,ordinal: Int): Unit =
    throw RetrievalError.unavailable(UnavailableReason.RankingNotImplemented)
}
/** The in-memory index: rows of its own for each backend, preferences kept as the account library keeps them, and the
  * system clock moved ahead by what a case lets pass. */
private[retrieval] object MemoryBackend {
  val capabilities: ManifestCapabilities = ManifestCapabilities(true,true,true,raisedPieceLimit=true,collectionBacklog=true)
}
private[retrieval] final class MemoryBackend extends Backend {
  def manifestCapabilities: ManifestCapabilities = MemoryBackend.capabilities
  override def manifestFixture(profile: RetrievalProfile,window: Int,initial: ManifestCallerRows): ManifestFixture = new ManifestFixture {
    import MemoryRetrieval.{ManifestPolicy,OwnerPolicy}
    private val cell=rows.cell(initial)
    private def preference(value: ManifestCallerRows): ManifestPolicy = ManifestPolicy(OwnerPolicy(value.allowed,value.policyEpoch),Map.empty)
    private val policy=rows.cell(preference(initial))
    private val clock=new AtomicReference(now())
    override def storeTime(): Instant = clock.updateAndGet(_.plusMillis(1))
    private def index(namespace: String,space: RetrievalProfile): MemoryRetrieval =
      MemoryRetrieval.manifest(namespace,Some(space),window,rows,() => clock.get(),Some(policy))
    private val left=index(s"manifest-${UUID.randomUUID()}",profile)
    private val right=index(s"manifest-${UUID.randomUUID()}",profile)
    def unit[A](work: (RetrievalUnit,RetrievalUnit,ManifestCaller) => A): A = run(right)(work)
    override def withTargetProfile[A](space: RetrievalProfile)(work: (RetrievalUnit,RetrievalUnit,ManifestCaller) => A): A =
      run(index(right.namespace,space))(work)
    private def run[A](target: MemoryRetrieval)(work: (RetrievalUnit,RetrievalUnit,ManifestCaller) => A): A = rows.unit { joint =>
      val caller=new ManifestCaller {
        def get: ManifestCallerRows = joint.get(cell)
        def set(value: ManifestCallerRows): Unit = {
          joint.set(cell,value)
          joint.set(policy,preference(value))
        }
      }
      work(joint.view(left),joint.view(target),caller)
    }
    override def publishedVectorPagePieces: Int = MemoryManifest.MaxPage
    def maxSealSteps(logicalPieces: Int): Int = logicalPieces+1
    def maxCollectionSteps: Int = 128
    def descriptionPagePairs: Int = MemoryManifest.MaxPage
    def hasDescriptionPage(token: DescriptionToken,first: Int): Boolean = rows.hasManifestDescriptionPage(token,first)
    def hasPart(token: StageToken,first: Int): Boolean = rows.hasManifestPart(token,first)
    def omitPiece(source: String,ordinal: Int,wholePart: Boolean): Unit = rows.omitManifestPiece(left.namespace,source,ordinal,wholePart)
    def purge(source: String,expected: Incarnation,both: Boolean): Unit = unit { (l,r,c) =>
      l.purgeManifest(source,expected)
      if(both) r.purgeManifest(source,expected)
      c.set(c.get.copy(detached=c.get.detached+expected))
    }
    def collectServiceRow(): Boolean = rows.unit { joint =>
      val before=joint.get(cell)
      before.detached.minByOption(_.epoch).exists { retired =>
        joint.set(cell,before.copy(rows=before.rows-retired,detached=before.detached-retired))
        true
      }
    }
    def heldServiceRow(incarnation: Incarnation): Option[String] = rows.unit(_.get(cell).rows.get(incarnation))
    def visibleServiceRow(incarnation: Incarnation): Option[String] = rows.unit { joint =>
      val state=joint.get(cell)
      state.rows.get(incarnation).filterNot(_ => state.detached(incarnation))
    }
  }
  private val rows=new MemoryRetrieval.Rows
  private var ahead=Duration.ZERO
  private var preferences=Map.empty[String,IndexingPreference]
  private def now(): Instant = synchronized(Instant.now().plus(ahead))
  private def preference(owner: String): IndexingPreference = synchronized(preferences.getOrElse(owner,IndexingPreference.inherited))
  private def memory(namespace: String,profile: Option[RetrievalProfile],candidatesPerLeg: Int,policy: Option[IndexingPolicy]): MemoryRetrieval =
    new MemoryRetrieval(namespace,profile,candidatesPerLeg,policy.map { applied => new IndexingAllowance {
      def allows(owner: String): Boolean = preference(owner).enabled(applied)
      def epoch(owner: String): Long = preference(owner).epoch
    } },rows,() => now())
  def index(namespace: String,profile: Option[RetrievalProfile],candidatesPerLeg: Int,policy: Option[IndexingPolicy]): RetrievalStore =
    RetrievalStore.memory(memory(namespace,profile,candidatesPerLeg,policy))
  override def admissionManifest(namespace: String): RetrievalStore =
    RetrievalStore.memory(MemoryRetrieval.manifest(namespace,None,CandidatePolicy.candidatesPerLeg,rows,() => now(),None))
  /** Nothing bounds the in-memory probe: `deadline` has nothing to end. */
  def probe(namespace: String,profile: Option[RetrievalProfile],policy: Option[IndexingPolicy],clock: IO[Instant],deadline: FiniteDuration): IndexProbe =
    IndexProbe.memory(memory(namespace,profile,CandidatePolicy.candidatesPerLeg,policy),clock)
  def replaceRuleDigest(namespace: String,from: String,to: String): Boolean = rows.synchronized {
    rows.lexicalRules.get(namespace).filter(_.specSha256==from).exists { id =>
      rows.lexicalRules.update(namespace,id.copy(specSha256=to)); true
    }
  }
  def held(namespace: String): AnyRef = rows.held(namespace)
  override def omitPublishedVector(namespace: String,source: String,ordinal: Int): Unit = rows.omitPublishedVector(namespace,source,ordinal)
  /** As `IndexingPreferenceSql` changes a row: the epoch advances when the effective setting changes. */
  def choose(policy: IndexingPolicy,owner: String,choice: IndexingChoice): Unit = synchronized {
    val before=preference(owner); val requested=before.copy(choice=choice)
    if(before!=requested) preferences=preferences.updated(owner,requested.copy(epoch=if(before.enabled(policy)==requested.enabled(policy)) before.epoch else before.epoch+1))
  }
  def endLeases(namespace: String): Unit = synchronized { ahead=ahead.plusSeconds(RetrievalUnit.MaxLeaseSeconds+1L) }
}
/** How a case claims a job in a unit of work of its own: the two ways a caller of the port has. The parameter of the
  * contract's cases of a claim: a case that makes such a claim is registered once for each way
  * ([[BackendSuite.claimCase]]) and makes it through [[IndexUnderTest.claim]]. A claim among other calls of one unit
  * of work is that unit's, and has one way. */
private[retrieval] enum Claiming {
  /** A unit of work of the caller that makes the call and no other: `store.unit(_.claim(leaseSeconds,now))`. */
  case InUnit
  /** The store's own call, `store.claim(leaseSeconds,now)`: the indexing worker's poll. */
  case ByCall
}
/** An index through the production seam, with the calls the cases repeat. */
private[retrieval] final class IndexUnderTest(val store: RetrievalStore,runtime: IORuntime) {
  def this(store: RetrievalStore) = this(store,IORuntime.global)
  private given IORuntime = runtime
  def namespace: String = store.namespace
  def unit[A](work: RetrievalUnit => A): A = store.unit(work).unsafeRunSync()
  def read[A](work: RetrievalReads => A): A = store.read(work).unsafeRunSync()
  def put(source: SourceProjection): Unit = unit(_.put(source))
  def remove(id: String): Unit = unit(_.remove(id))
  def purge(id: String): Unit = unit(_.purge(id))
  /** A claim in a unit of work of its own, made the way the case that runs claims ([[Claiming]]). */
  def claim(leaseSeconds: Int,now: Instant)(using claiming: Claiming): Option[WorkClaim] = claiming match {
    case Claiming.InUnit => unit(_.claim(leaseSeconds,now))
    case Claiming.ByCall => store.claim(leaseSeconds,now).unsafeRunSync()
  }
  def claim()(using Claiming): Option[WorkClaim] = claim(30,Instant.now())
  /** Embeds every due job with the fixtures' vector and publishes it, each call a unit of work of the caller: the
    * claims too, whatever the way the case that runs claims. */
  def publishAll(): Unit = {
    def due(): Option[WorkClaim] = unit(_.claim(30,Instant.now()))
    var next=due()
    while(next.nonEmpty) {
      val work=next.get
      if(work.chunks.nonEmpty) unit(_.accept(work,0,List.fill(work.chunks.size)(ControlledFixtures.vector)))
      unit(_.publish(work))
      next=due()
    }
  }
  /** As a service's queries read: in a unit of work that only reads. */
  def search(query: RetrievalQuery): RetrievalPage = read(_.search(query,Option.when(query.mode!=RetrievalMode.Lexical)(ControlledFixtures.vector)))
  def visible(query: RetrievalQuery,id: String): Boolean = read(_.visible(query,id))
}
/** A call of the index that a unit of work makes. */
private[retrieval] enum IndexCall { case Put, Describe, AdmissionEnabled, AdmissionMembership, Values, Facets, BackfillPublishedOwners, Remove, Purge, Claim, Renew, Accepted, Accept, Publish, Fail, RequireCurrent, Search, Rank, Members, Visible, Outstanding }
/** Where a failure of the store falls. */
private[retrieval] enum FailurePoint {
  /** The store runs `work` to its end and then refuses the unit: nothing of it exists. */
  case Refused
  /** The store commits the unit and then fails: all of it exists, and the caller is not told. */
  case AfterCommit
}
/** A store that fails by itself where a case says. `failNext`: the next unit of work that makes `call` fails with a
  * [[StorageFailure]] of the class, refused or after its commit. `refuse`: of the units of work that make `call`,
  * counted from 1, those that `which` names are refused with the class, and `refused` then runs with the unit's
  * number, after the unit and outside it. Only an unknown outcome can follow a commit: the other classes say that
  * nothing of the unit exists. A unit that `work` itself fails is not refused. Every other unit is the inner store's,
  * and so is its own `claim`, failed as a unit that makes [[IndexCall.Claim]] (its Scaladoc says how). */
private[retrieval] final class FailingStore(inner: RetrievalStore,afterPublication: IO[Unit]) extends RetrievalStore {
  def this(inner: RetrievalStore) = this(inner,IO.unit)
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
    def rank(request: RankRequest,vector: Option[List[Double]]): Ranked = { made(IndexCall.Rank); view.rank(request,vector) }
    def members[A](request: MembersRequest,initial: A)(append: (A,MemberRef) => A): A = { made(IndexCall.Members); view.members(request,initial)(append) }
    def visible(query: RetrievalQuery,id: String): Boolean = { made(IndexCall.Visible); view.visible(query,id) }
    def visible(query: RetrievalQuery,hit: RetrievalHit): Boolean = { made(IndexCall.Visible); view.visible(query,hit) }
    def values(query: ValuesQuery): List[ValueCount] = { made(IndexCall.Values); view.values(query) }
    def facets(query: FacetsQuery): List[FacetValueCount] = { made(IndexCall.Facets); view.facets(query) }
    def outstanding(sources: Seq[SourceProjection]): Outstanding = { made(IndexCall.Outstanding); view.outstanding(sources) }
  }
  private final class Whole(view: RetrievalUnit,made: IndexCall => Unit) extends Reads(view,made) with UnbuiltManifest {
    def put(source: SourceProjection): Unit = { made(IndexCall.Put); view.put(source) }
    def describe(id: String,expectedVersion: String,attributes: Vector[ProjectionAttribute],audience: Set[String],eligible: Boolean,archived: Boolean,expiresAt: Option[EpochSeconds]): Unit = {
      made(IndexCall.Describe); view.describe(id,expectedVersion,attributes,audience,eligible,archived,expiresAt)
    }
    def setAdmissionEnabled(account: String,enabled: Boolean): Unit = { made(IndexCall.AdmissionEnabled); view.setAdmissionEnabled(account,enabled) }
    def setAdmissionMembership(account: String,group: String,member: Boolean): Unit = { made(IndexCall.AdmissionMembership); view.setAdmissionMembership(account,group,member) }
    def putAll(sources: Seq[SourceProjection]): Unit = { made(IndexCall.Put); view.putAll(sources) }
    def backfillPublishedOwners(id: String)(ownersForVersion: String => Set[String]): Unit = { made(IndexCall.BackfillPublishedOwners); view.backfillPublishedOwners(id)(ownersForVersion) }
    def remove(id: String): Unit = { made(IndexCall.Remove); view.remove(id) }
    def purge(id: String): Unit = { made(IndexCall.Purge); view.purge(id) }
    def purgeAll(ids: Seq[String]): Unit = { made(IndexCall.Purge); view.purgeAll(ids) }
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
    val publishes=new AtomicBoolean(false)
    // A unit counts once among those that make the call, however often it makes it.
    def made(call: IndexCall): Unit = {
      if(call==IndexCall.Publish) publishes.set(true)
      armed.get.filter(_.call==call).foreach { plan =>
        if(counted.compareAndSet(false,true)) {
          val number=plan.units.incrementAndGet()
          if(plan.which(number)) taken.set(Some((plan,number)))
        }
      }
    }
    // Inside the unit, once `work` has returned: a refused unit throws there, so the inner store keeps nothing of it.
    def ended(result: A): A = taken.get match {
      case Some((plan,_)) if plan.point==FailurePoint.Refused => throw StorageFailure(plan.failureClass,None)
      case _ => result
    }
    // A response can lag a committed publication. No unit or database lock is held during the delay.
    run(made,ended).flatTap(_ => IO.whenA(publishes.get())(afterPublication)).attempt.flatMap {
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
  /** The store's own claim, failed as a unit of work that makes [[IndexCall.Claim]] is, and counted among them.
    * Refused, it is a unit of the inner store that claims and is then refused inside it, as every refused unit of
    * this store is: the inner store ran the claim and is to keep nothing of it, which the cases hold by the job's
    * next claim. Otherwise it is the inner store's own call, whatever units that is made of: after a commit, that
    * call has ended, claim and all, and the caller is told the failure instead. */
  def claim(leaseSeconds: Int,now: Instant): IO[Option[WorkClaim]] = IO.defer {
    val taken=armed.get.filter(_.call==IndexCall.Claim).flatMap { plan => val number=plan.units.incrementAndGet(); Option.when(plan.which(number))((plan,number)) }
    taken match {
      case Some((plan,number)) if plan.point==FailurePoint.Refused =>
        val failure=StorageFailure(plan.failureClass,None)
        // What the claim itself throws comes first, as in every unit: only a unit whose work returned is refused.
        inner.unit[Option[WorkClaim]] { view => view.claim(leaseSeconds,now); throw failure }.recoverWith { case `failure` => IO.blocking(plan.refused(number)) *> IO.raiseError(failure) }
      case Some((plan,_)) => inner.claim(leaseSeconds,now) *> IO.raiseError(StorageFailure(plan.failureClass,None))
      case None => inner.claim(leaseSeconds,now)
    }
  }
}
/** One namespace of a backend for one case. `index`: as a service without account control opens it. */
private[retrieval] final class IndexFixture(val backend: Backend,val profile: Option[RetrievalProfile],val candidatesPerLeg: Int,runtime: IORuntime) {
  val namespace="controlled-"+UUID.randomUUID().toString
  /** Another index over the same rows of the namespace: another profile, another window, or account control. */
  def open(profile: Option[RetrievalProfile],candidatesPerLeg: Int,policy: Option[IndexingPolicy]): IndexUnderTest = new IndexUnderTest(backend.index(namespace,profile,candidatesPerLeg,policy),runtime)
  val index: IndexUnderTest = open(profile,candidatesPerLeg,None)
  def endLeases(): Unit = backend.endLeases(namespace)
  /** The probe of the namespace's index under `profile` and `policy` ([[Backend.probe]]). */
  def probe(profile: Option[RetrievalProfile],policy: Option[IndexingPolicy],clock: IO[Instant],deadline: FiniteDuration): IndexProbe = backend.probe(namespace,profile,policy,clock,deadline)
  /** What the backend holds of the namespace ([[Backend.held]]). */
  def held: AnyRef = backend.held(namespace)
  /** Another namespace of the same backend. */
  def beside(profile: Option[RetrievalProfile]): IndexFixture = new IndexFixture(backend,profile,candidatesPerLeg,runtime)
}
/** A suite of cases written against the port and run by one class for each store: `Memory...`, `Postgres...` (`shared/retrieval-postgres`), `ClickHouse...` (`shared/retrieval-clickhouse`). */
private[retrieval] abstract class BackendSuite extends munit.FunSuite {
  /** The backend of a case; rows of its own at each call where the implementation has them to give. */
  protected def backend(): Backend
  protected def manifestCapabilities: ManifestCapabilities = ManifestCapabilities.Neither
  protected def admissionReadback: Boolean = false
  // PostgreSQL and MongoDB route even the inherited E13 refusal through their joint scope.
  protected def unbuiltRestoreDoomsJoint: Boolean = false
  protected def fixture(profile: Option[RetrievalProfile],candidatesPerLeg: Int): IndexFixture = new IndexFixture(backend(),profile,candidatesPerLeg,IORuntime.global)
  protected def fixture(profile: Option[RetrievalProfile]): IndexFixture = fixture(profile,CandidatePolicy.candidatesPerLeg)
  protected def fixture(): IndexFixture = fixture(Some(ControlledFixtures.profile))
  /** A case of a claim: one that claims a job in a unit of work of its own, through [[IndexUnderTest.claim]], which
    * takes the way from the case. Registered once for each way ([[Claiming]]): under `name` with the claim in a unit
    * of the caller, as the case ran before the store had a call of its own, and under `name` and
    * [[BackendSuite.ByCall]] with the store's own call. `test` cannot register such a case: outside this
    * registration the claim has no way. */
  protected def claimCase(name: String)(body: Claiming ?=> Any)(implicit location: munit.Location): Unit =
    BackendSuite.claimCases(name)((label,way) => test(label)(body(using way)))
}
private[retrieval] object BackendSuite {
  /** What follows the name of a case of a claim where it claims by the store's own call. */
  val ByCall=" [claimed by the store's own call]"
  def claimCases(name: String)(register: (String,Claiming) => Unit): Unit = {
    register(name,Claiming.InUnit)
    register(name+ByCall,Claiming.ByCall)
  }
}
private[retrieval] trait OnMemory extends BackendSuite {
  override protected def admissionReadback: Boolean = true
  override protected def manifestCapabilities: ManifestCapabilities = MemoryBackend.capabilities
  protected def backend(): Backend = new MemoryBackend
}
