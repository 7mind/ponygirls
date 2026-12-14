package chronicle

import java.sql.Connection
import java.time.Clock
import java.util.UUID
import scala.concurrent.duration.*
import ponygirls.auth.{IndexingPolicy,IndexingService}
import ponygirls.retrieval.*
import ponygirls.retrieval.postgres.{ManifestAnnIndex,ManifestCompletionBudget,ManifestRankScan,PostgresRetrieval}
import ponygirls.runtime.ServerTimeout
import ManifestArchiveInterfaces.*

private[chronicle] object PostgresManifestArchiveRead {
  type Rank = (RetrievalReads,RankRequest,Option[QualifyingIds],List[Double]) => Ranked
  trait Observer {
    def retrieval(scope: RetrievalScope,deadline: ReadDeadline,ids: Option[QualifyingIds]): Unit = ()
    def fetched(id: UUID): Unit = ()
  }
  private object Silent extends Observer
  /** The shared index's own bound of a selective exact ranking. It was measured with this number (the shared
    * library's `ManifestCompletionMeasurement` uses the same budget). The legacy reader's exact bound
    * ([[SemanticLegBudget.exactPieces]]) moves by that reader's own measurements; this one follows only after the
    * shared index has been measured at the new number. */
  val selectiveExactSlots=125000
  private val active=new ThreadLocal[Boolean]
  private val timeout=ServerTimeout.tightenTransaction(ServerTimeout.Statement)

  private def statement[A](c: Connection,deadline: ManifestArchiveDeadline)(work: => A): A = try {
    Sql.exec(c,timeout,deadline.leftNanos.nanos.toMillis.max(1L).min(ArchiveSearchPolicy.statementDeadlineMillis.toLong))
    val result=work
    deadline.leftNanos
    result
  } catch { case error if PostgresFailures.statementCancelled(error) =>
    throw DomainError("deadline","Archive read statement deadline exceeded")
  }

  final class Guard(c: Connection,deadline: ManifestArchiveDeadline) {
    private val thread=Thread.currentThread()
    private var open=true
    def check(): Unit = {
      if(Thread.currentThread()!=thread || !open) throw new IllegalStateException("Archive read used outside its callback")
    }
    def left: FiniteDuration = { check(); deadline.leftNanos.nanos }
    def statement[A](work: => A): A = { check(); PostgresManifestArchiveRead.statement(c,deadline)(work) }
    def close(): Unit = open=false
  }
}

/** A callback has one PostgreSQL snapshot; the caller's admission may do arbitrary work after it closes.
  * A separate, fresh epoch read then vetoes the answer even if it is empty. Nothing is bound to the selector here. */
private[chronicle] final class PostgresManifestArchiveRead(archive: PostgresArchive,indexing: IndexingPolicy,
    settings: SearchDoor.SharedIndex,clock: Clock,dispatch: PostgresManifestArchiveRead.Rank,
    ticker: () => Long,observer: PostgresManifestArchiveRead.Observer) extends Joined {
  import PostgresManifestArchiveRead.*
  def this(archive: PostgresArchive,indexing: IndexingPolicy,settings: SearchDoor.SharedIndex,clock: Clock,dispatch: PostgresManifestArchiveRead.Rank) =
    this(archive,indexing,settings,clock,dispatch,() => System.nanoTime(),PostgresManifestArchiveRead.Silent)

  private val db=archive.db
  private val deployment=db.profiles.preferred
  private val indexingControl=Some(IndexingService.Chronicle -> indexing)
  private val profile=Some(SearchUnits.profile(deployment))
  private val pieces=settings.scan match {
    case SearchDoor.Scan.Exact => PostgresRetrieval.manifest(SessionProjection.piecesNamespace,profile,
      SearchPolicy.candidatesPerLeg,indexingControl,ManifestRankScan.Exact)
    case SearchDoor.Scan.Approximate => PostgresRetrieval.manifest(SessionProjection.piecesNamespace,profile,
      SearchPolicy.candidatesPerLeg,indexingControl,ManifestCompletionBudget(PostgresManifestArchiveRead.selectiveExactSlots,SemanticLegBudget.completedPieces))
  }
  private val heads=PostgresRetrieval.manifest(SessionProjection.headsNamespace,None,SearchPolicy.candidatesPerLeg,indexingControl)

  protected def read[A](reader: String,page: Page,budget: ReadBudget)(work: ReadUnit => A): A = {
    if(active.get()) throw new IllegalStateException("nested Archive read")
    val deadline=new ManifestArchiveDeadline(settings.within,ticker)
    val cards=page.surface==Surface.Cards
    var charge=0L
    val measured=if(cards) ArchiveSearchPolicy.budget(ReadBudget.admitted(new ReadAdmission {
      def consume(bytes: Long): Unit = charge=ReadSources.sum(List(charge,bytes))
    })) else ReadBudget.unrestricted
    val materialization=ReadMaterialization(measured)
    active.set(true)
    val (answer,observed)=try db.transaction { c =>
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
      c.setReadOnly(true)
      val guard=new Guard(c,deadline)
      try {
        val epoch=guard.statement(IndexedRead.epoch(c))
        val sampled=EpochSeconds.fromInstant(clock.instant())
        val result=SearchUnitsViews.scoped { scoped =>
          val pubs=scoped.reads(pieces.reads(c)); val raw=scoped.reads(heads.reads(c))
          val hydrationAdapter=new PostgresManifestArchiveHydration(c,archive,reader,guard,materialization,pubs,raw,observer)
          val fieldsAdapter=new PostgresManifestArchiveFields(c,archive,reader,page,guard,materialization,hydrationAdapter)
          work(new ReadUnit {
            def fields: Fields = { guard.check(); fieldsAdapter }
            def hydration: Hydration = { guard.check(); hydrationAdapter }
            def now: EpochSeconds = { guard.check(); sampled }
            def remaining: ReadDeadline = ReadDeadline.Within(guard.left)
            def members[B](request: MembersRequest,initial: B)(append: (B,MemberRef) => B): B = guard.statement {
              observer.retrieval(request.scope,request.deadline,None)
              val index=if(request.corpus==ValueCorpus.Heads) raw else pubs
              index.members(request,initial)(append)
            }
            def rank(request: RankRequest,ids: Option[QualifyingIds],vector: List[Double]): Ranked = guard.statement {
              observer.retrieval(request.scope,request.deadline,ids)
              dispatch(pubs,request,ids,vector)
            }
            def semantic(): (StoredVector,Int) = guard.statement {
              (IndexProfiles.semantic(c,reader,archive,deployment,materialization),deployment.embedding.dimensions)
            }
          })
        }
        guard.left
        (result,epoch)
      } finally guard.close()
    } catch {
      case error: RetrievalError if error.getCause.isInstanceOf[ManifestAnnIndex.NotReady] =>
        val refused=DomainError("unavailable","semantic vector index unavailable")
        refused.initCause(error.getCause)
        throw refused
      case error: RetrievalError => error.reason match {
        case Some(UnavailableReason.IndexingPolicyChanged) => throw DomainError("unavailable",AccessEpochs.indexingChanged)
        case Some(UnavailableReason.DeadlineExceeded) => throw DomainError("deadline","Archive retrieval deadline exceeded")
        case Some(reason) => throw DomainError("unavailable",reason.text)
        case None if error.code=="invalid" || error.code=="read-budget" => throw DomainError(error.code,error.detail)
        case None => PostgresManifestArchiveSql.mismatch()
      }
    } finally active.remove()
    deadline.leftNanos
    if(cards) budget.admit(charge)
    deadline.leftNanos
    val current=db.transaction(c => statement(c,deadline)(IndexedRead.epoch(c)))
    deadline.leftNanos
    Check(current==observed,"unavailable",AccessEpochs.indexingChanged)
    answer
  }
}
