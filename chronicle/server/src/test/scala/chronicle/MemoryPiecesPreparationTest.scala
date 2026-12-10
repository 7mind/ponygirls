package chronicle

import chronicle.api.JobState
import chronicle.storage.memory.*
import java.util.UUID
import scala.concurrent.duration.*
import ponygirls.retrieval.*

final class MemoryPiecesPreparationTest extends PiecesPreparationContract(MemoryPiecesPreparationFixture)

private object MemoryPiecesPreparationFixture extends PiecesPreparationContract.Backend {
  import PiecesPreparationContract.{Owner,ReaderFault,Step,WidePiece}
  import PiecesPreparationJournal.Journal

  def use(config: Config,form: SpaceForm)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    start(config,IndexProfileCatalog.current(config),form)(work)
  def withAlternate(config: Config,catalog: IndexProfileCatalog)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    start(config,catalog,SpaceForm.Piece)(work)
  private def start(config: Config,catalog: IndexProfileCatalog,form: SpaceForm)(work: PiecesPreparationContract.Fixture => Unit): Unit = {
    val clock=new StoreClock(MemoryStore.start)
    val archive=new Archive(config,catalog,clock,if(form==SpaceForm.Piece) MemoryVectorForm.Piece else MemoryVectorForm.Text)
    archive.start(ArchiveDeclaration.of(config,catalog),_ => ())
    work(archive)
  }
  private final class Archive(config: Config,catalog: IndexProfileCatalog,clock: StoreClock,form: MemoryVectorForm)
      extends MemoryArchive(config,catalog,clock,form) with PiecesPreparationContract.Fixture {
    def archive: SessionArchive & SessionReads = this
    def competing: SessionArchive = this
    private var mutation: String => Unit = _ => ()
    private var committed: () => Unit = () => ()
    private var fault=Option.empty[ReaderFault]
    override protected def afterSearchMutation(namespace: String,operation: String): Unit =
      if(namespace==SessionProjection.piecesNamespace) mutation(operation)
    override protected def afterPiecesPreparationUnit(): Unit = committed()
    override private[chronicle] def publicationPieces: PublicationPieces = {
      val real=super.publicationPieces
      fault.fold(real) { damage => new PublicationPieces {
        import PublicationPieces.*
        def plan(target: Target): Plan = {
          val plan=real.plan(target)
          if(damage==ReaderFault.OverCount) plan.copy(count=RetrievalUnit.MaxSourceChunks+1) else plan
        }
        def vectorForm(plan: Plan): ManifestVectorForm = real.vectorForm(plan)
        def recheck(plan: Plan): Unit = real.recheck(plan)
        def tags(plan: Plan,after: Option[String],limit: Int): TagPage = real.tags(plan,after,limit)
        def facts(plan: Plan): Facts = real.facts(plan)
        def pieces(plan: Plan,first: Int,limit: Int,selection: Selection): Vector[Piece] = real.pieces(plan,first,limit,selection).map { p =>
          damage match {
            case ReaderFault.NonFinite => p.copy(vector=VectorBits.Piece(Vector(java.lang.Float.floatToRawIntBits(Float.NaN),0,0)))
            case ReaderFault.Oversized => p.copy(value=p.value.copy(chunk=p.value.chunk.copy(text=WidePiece)))
            case ReaderFault.OverCount => throw new AssertionError("pieces read despite the count refusal")
          }
        }
      }}
    }
    def read[A](work: PublicationPieces => A): A = locked(work(publicationPieces))
    def joined[A](work: (Journal,RetrievalUnit) => A): A = locked {
      publicationSearchUnits.writePublicationJoined((_,_,pieces,_,journal) => work(journal,pieces))
    }
    def interrupted(step: Step,nth: Int)(work: => Boolean): Boolean = {
      val selected=step match {
        case Step.Begin => "beginStage"
        case Step.Pairs | Step.Record => "appendDescription"
        case Step.Leaf => "stagePart"
        case Step.Seal => "sealStage"
      }
      var calls=0
      mutation=op => if(op==selected) {
        calls+=1
        if(calls==nth) throw RetrievalError.unavailable(UnavailableReason.DeadlineExceeded)
      }
      try work finally mutation=_ => ()
    }
    def afterCommit(action: () => Unit)(work: => Boolean): Boolean = { committed=action; try work finally committed=() => () }
    def byteCeiling: Boolean = false
    def readWithFault(damage: ReaderFault)(work: => Boolean): Boolean = { fault=Some(damage); try work finally fault=None }
    def job(id: UUID): JobState = visibleJobs(Owner).find(_.id==id).get.state
    def verdict(id: UUID): Option[String] = jobs(id).error
    def overlapping[A](claim: Claim)(work: => A): A = locked {
      val row=jobs(claim.jobId)
      row.state=JobState.Complete
      try work finally row.state=JobState.Running
    }
    def expire(claim: Claim): Unit = clock.advance(301.seconds)
    def sweep(claim: Claim): Unit = locked {
      jobs(claim.jobId).state=JobState.Failed
      jobs(claim.jobId).until=None
      publications.sweep()
    }
    def indexing(on: Boolean): Unit = accounts.write { unit =>
      import ponygirls.auth.{IndexingChoice,IndexingService}
      unit.accounts.indexing(IndexingService.Chronicle,config.indexingPolicy).setChoice(Owner,if(on) IndexingChoice.Enable else IndexingChoice.Disable)
      ()
    }
    def retarget(profile: String,epoch: Long): Unit = locked { targets(Owner)=OwnerTarget(profile,epoch); () }
    def abandoned(key: PiecesPreparationJournal.Key): Boolean = locked {
      publications.stagingPoints.exists((_,run,point) => point.generation==key.candidate && run.isEmpty)
    }
    def staged(claim: Claim): UUID = locked(publications.stagingPoints.find(_._1==claim.jobId).get._3.generation)
  }
}
