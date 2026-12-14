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

  private val statementCeiling=ArchiveSearchPolicy.statementDeadlineMillis.millis
  protected def membersRequested(request: MembersRequest): Unit=()
  protected def rankRequested(request: RankRequest,ids: Option[QualifyingIds]): Unit=()
  protected def fetchedPiece(id: UUID): Unit=()

  protected def read[A](reader: String,page: Page,budget: ReadBudget)(work: ReadUnit => A): A = {
    val deadline=new ManifestArchiveDeadline(within,nanos); val cards=page.surface==Surface.Cards
    val charges=List.newBuilder[Long]
    val measured=if(!cards) ReadBudget.unrestricted else ArchiveSearchPolicy.budget(ReadBudget.admitted(new ReadAdmission {
      def consume(n: Long): Unit={ charges+=n; () }
    }))
    // Admission may commit a write on this very thread. Replay the individual charges after snapshot exit,
    // before readArchiveJoined takes its fresh epoch. Even a source-free card answer passes that boundary.
    def admit(): Unit = {
      deadline.leftNanos
      if(cards) {
        val amounts=charges.result()
        (if(amounts.isEmpty) List(0L) else amounts).foreach { n =>
          budget.admit(n)
          deadline.leftNanos
        }
      }
    }
    try {
      val answer=units.readServingJoined(admit) { (archive,pieces,heads,history,restore) =>
        val thread=Thread.currentThread(); var open=true
        var statement=Option.empty[ManifestArchiveDeadline]
        def left(): Long = {
          if(Thread.currentThread()!=thread || !open) throw new IllegalStateException("Archive read used outside its callback")
          val pageLeft=deadline.leftNanos
          statement.fold(pageLeft)(bound => pageLeft.min(bound.leftNanos))
        }
        def check(): Unit={ left(); () }
        def operation[A](run: => A): A = {
          check()
          val outer=statement
          if(cards && outer.isEmpty) statement=Some(new ManifestArchiveDeadline(statementCeiling,nanos))
          try run finally {
            // An expired bound stays visible to the callback's final check if it caught the refusal.
            check()
            statement=outer
          }
        }
        val hydrate=new ManifestArchiveHydration(archive,reader,heads,pieces,history,restore,check,measured,fetchedPiece)
        val field=new ManifestArchiveFields(archive,reader,page,hydrate,check,measured)
        val fieldsView=new Fields {
          def browse()=operation(field.browse())
          def qualifyingIds(fields: ArchiveExpression)=operation(field.qualifyingIds(fields))
          def finishList(facts: Facts)=operation(field.finishList(facts))
          def finishClauses(facts: Facts)=operation(field.finishClauses(facts))
        }
        val hydrationView=new Hydration {
          def bind(address: Address)=operation(hydrate.bind(address))
          def piece(ref: Bound)=operation(hydrate.piece(ref))
        }
        try {
          val unit=new ReadUnit {
            val now=EpochSeconds.fromInstant(clock.instant())
            def remaining: ReadDeadline = {
              val pageLeft=left().nanos
              ReadDeadline.Within(if(cards) pageLeft.min(statementCeiling) else pageLeft)
            }
            def fields: Fields={ check(); fieldsView }
            def hydration: Hydration={ check(); hydrationView }
            def semantic(): (StoredVector,Int)=operation(archive.manifestSemantic(reader))
            def members[T](request: MembersRequest,initial: T)(append: (T,MemberRef) => T): T = operation {
              membersRequested(request)
              (if(request.corpus==ValueCorpus.Heads) heads else pieces).members(request,initial)(append)
            }
            def rank(request: RankRequest,ids: Option[QualifyingIds],vector: List[Double]): Ranked = operation {
              rankRequested(request,ids); rankPieces(pieces,request,ids,vector)
            }
          }
          val result=work(unit); check(); result
        } finally open=false
      }
      deadline.leftNanos
      answer
    } catch { case e: RetrievalError => e.reason match {
      case Some(UnavailableReason.DeadlineExceeded) => throw DomainError("deadline",e.detail)
      case Some(reason) => throw DomainError("unavailable",reason.text)
      case None if e.code=="invalid" || e.code=="read-budget" => throw DomainError(e.code,e.detail)
      case None => ManifestArchiveHydration.mismatch()
    }}
  }
}
