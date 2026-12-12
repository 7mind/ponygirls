package chronicle.storage.memory

import chronicle.*
import java.time.Clock
import java.util.UUID
import ponygirls.retrieval.{EpochSeconds,MembersRequest,Ranked,RankRequest,ReadDeadline,RetrievalError,RetrievalReads,UnavailableReason,ValueCorpus,MemberRef}
import scala.concurrent.duration.*
import ManifestArchiveInterfaces.*

private[chronicle] object ManifestArchiveJoined {
  type Rank = (RetrievalReads,RankRequest,Option[QualifyingIds],List[Double]) => Ranked
}
private[chronicle] class ManifestArchiveJoined(units: MemorySearchUnits,clock: Clock,nanos: () => Long,
    rankPieces: ManifestArchiveJoined.Rank,within: FiniteDuration) extends Joined {
  def this(units: MemorySearchUnits,clock: Clock,nanos: () => Long,rankPieces: ManifestArchiveJoined.Rank) =
    this(units,clock,nanos,rankPieces,ArchiveSearchPolicy.statementDeadlineMillis.millis)

  private val allowance=within.min(ArchiveSearchPolicy.statementDeadlineMillis.millis).toNanos
  protected def membersRequested(request: MembersRequest): Unit=()
  protected def rankRequested(request: RankRequest,ids: Option[QualifyingIds]): Unit=()
  protected def fetchedPiece(id: UUID): Unit=()

  protected def read[A](reader: String,page: Page,budget: ReadBudget)(work: ReadUnit => A): A = {
    val start=nanos(); val cards=page.surface==Surface.Cards
    val charges=List.newBuilder[Long]
    val measured=if(!cards) ReadBudget.unrestricted else ArchiveSearchPolicy.budget(ReadBudget.admitted(new ReadAdmission {
      def consume(n: Long): Unit={ charges+=n; () }
    }))
    // Admission may commit a write on this very thread. Replay the individual charges after snapshot exit,
    // before readArchiveJoined takes its fresh epoch. Even a source-free card answer passes that boundary.
    def admit(): Unit=if(cards) charges.result() match {
      case Nil => budget.admit(0L)
      case values => values.foreach(n=>budget.admit(n))
    }
    try units.readArchiveJoined(admit) { (archive,pieces,heads,history) =>
      val thread=Thread.currentThread(); var open=true
      def left(): Long = {
        if(Thread.currentThread()!=thread || !open) throw new IllegalStateException("Archive read used outside its callback")
        val remaining=allowance-(nanos()-start)
        Check(remaining>0,"deadline","Archive read exceeded its deadline"); remaining
      }
      def check(): Unit={ left(); () }
      val hydrate=new ManifestArchiveHydration(archive,reader,heads,pieces,history,check,measured,fetchedPiece)
      val field=new ManifestArchiveFields(archive,reader,page,hydrate,check,measured)
      try {
        val unit=new ReadUnit {
          val now=EpochSeconds.fromInstant(clock.instant())
          def remaining: ReadDeadline=ReadDeadline.Within(left().nanos)
          def fields: Fields={ check(); field }
          def hydration: Hydration={ check(); hydrate }
          def semantic(): (StoredVector,Int)={ check(); archive.manifestSemantic(reader) }
          def members[T](request: MembersRequest,initial: T)(append: (T,MemberRef) => T): T = {
            check(); membersRequested(request)
            (if(request.corpus==ValueCorpus.Heads) heads else pieces).members(request,initial)(append)
          }
          def rank(request: RankRequest,ids: Option[QualifyingIds],vector: List[Double]): Ranked = {
            check(); rankRequested(request,ids); rankPieces(pieces,request,ids,vector)
          }
        }
        val result=work(unit); check(); result
      } finally open=false
    } catch { case e: RetrievalError => e.reason match {
      case Some(UnavailableReason.DeadlineExceeded) => throw DomainError("deadline",e.detail)
      case Some(reason) => throw DomainError("unavailable",reason.text)
      case None if e.code=="invalid" || e.code=="read-budget" => throw DomainError(e.code,e.detail)
      case None => ManifestArchiveHydration.mismatch()
    }}
  }
}
