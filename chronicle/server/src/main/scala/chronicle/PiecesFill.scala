package chronicle

import chronicle.api.Metadata
import java.util.UUID
import ponygirls.retrieval.*
import scala.util.control.NonFatal

/** Populate the pieces index of a live published generation, without taking any job authority. */
private[chronicle] object PiecesFill {
  import PiecesPreparationJournal.*
  import PiecesSwitch.{IndexPoint,Observation,point}

  enum Hold { case EmbeddingSpace, StoredForm, OwnerDisabled, IndexingDisabled }
  enum Outcome {
    case Installed, AlreadyInstalled, Stale, Absent
    case NotIndexed(reason: Reason)
    case Held(why: Hold)
  }
  import Outcome.*

  final case class Publication(owner: String,generation: UUID,revision: Int,revisionBinding: Option[UUID],profile: String,
    current: Boolean,target: Option[OwnerTarget],indexing: ChronicleIndexing.Eligibility) {
    def bind(plan: PublicationPieces.Plan): Binding = {
      val identity=revisionBinding.getOrElse(throw DomainError("internal","missing published revision binding"))
      Check(plan.basis.pointer.contains(generation) && plan.publication.revision==revision,"internal","published pieces header disagrees with plan")
      Binding(Origin.PublishedFill,owner,target.get.epoch,indexing.epoch,profile,revision,identity,Some(generation),plan.count,None)
    }
  }
  final case class Authority(publication: Option[Publication],reader: PublicationPieces,
    profile: RetrievalProfile,catalog: IndexProfileCatalog,history: Key => Vector[Attempt]) {
    def matchesSpace(id: String): Boolean = PiecesPreparation.matchesSpace(catalog,profile,id)
  }
  final case class Entrance(publication: Option[Publication],reader: PublicationPieces,index: RetrievalReads,
    profile: RetrievalProfile,catalog: IndexProfileCatalog,history: Key => Vector[Attempt],metadata: Publication => Metadata) {
    def authority: Authority = Authority(publication,reader,profile,catalog,history)
    def matchesSpace(id: String): Boolean = authority.matchesSpace(id)
  }
  final case class Scope(pieces: PiecesPreparation.Scope,publication: Option[Publication])
  final case class Observed(publication: Option[Publication],profile: RetrievalProfile,witness: Observation)
  trait Lane {
    def read[A](work: Entrance => A): A
    def unit[A](work: Scope => A): A
    /** Lock the publication's owner authority and source before the callback can install. */
    def finish[A](work: Scope => A): A
    def observe(key: Key,attempt: Int): Observed
  }
  private final case class Ready(publication: Publication,plan: PublicationPieces.Plan,binding: Binding,
    metadata: Metadata,profile: RetrievalProfile,index: IndexPoint,previous: Option[Attempt])

  private def settled(a: Attempt,index: IndexPoint): Option[Outcome] = a.receipt.flatMap {
    case Receipt.Installed(pin) =>
      Option.when(recorded(a,pin).matches(index.head,index.life))(AlreadyInstalled)
    case Receipt.NotIndexed(_,remaining) =>
      Option.when(index==IndexPoint(remaining,None))(NotIndexed(a.reason.get))
  }

  enum Expected {
    case Absent
    case Held(why: Hold)
    case NotIndexable(why: Reason)
    case Install(plan: PublicationPieces.Plan)
  }
  final case class Installation(pin: ManifestPin,count: Int,incarnation: Option[Incarnation]) {
    def matches(head: Option[ManifestHead],life: => Incarnation): Boolean = head.exists(_.pin==pin) && incarnation.contains(life)
  }
  private def recorded(attempt: Attempt,pin: ManifestPin): Installation =
    Installation(pin,attempt.binding.count,attempt.binding.indexed.map(_.incarnation))
  private def installed(attempt: Attempt): Option[Installation] =
    attempt.receipt.collect { case Receipt.Installed(pin) => recorded(attempt,pin) }
  final case class Expectation(expected: Expected,installed: Option[Installation],lastInstalled: Option[Installation],readable: Boolean) {
    def alreadyInstalled(head: Option[ManifestHead],life: => Incarnation): Boolean = lastInstalled.exists(_.matches(head,life))
  }

  private def hold(scope: Authority,p: Publication): Option[Hold] =
    if(!scope.matchesSpace(p.profile)) Some(Hold.EmbeddingSpace)
    else if(!p.current) Some(Hold.StoredForm)
    else if(p.target.isEmpty) Some(Hold.OwnerDisabled)
    else if(!p.indexing.enabled) Some(Hold.IndexingDisabled)
    else None

  private def publishedPlan(scope: Authority,session: UUID,p: Publication): PublicationPieces.Plan =
    scope.reader.plan(PublicationPieces.Target.Fill(session,p.generation))

  /** The part of the entrance's decision that requires neither index occupancy nor a piece payload. */
  def expected(session: UUID,scope: Authority,countLimit: Int): Expectation = scope.publication match {
    case None => Expectation(Expected.Absent,None,None,false)
    case Some(p) =>
      val history=scope.history(Key(session,p.generation))
      val terminal=history.reverseIterator.find(a => a.state==State.NotIndexable || a.state==State.Sealed)
      val receipt=history.reverseIterator.flatMap(installed).nextOption()
      val answer=hold(scope,p) match {
        case Some(why) => Expected.Held(why)
        case None => terminal match {
          case Some(a) if a.state==State.NotIndexable => Expected.NotIndexable(a.reason.get)
          case _ => try {
            val plan=publishedPlan(scope,session,p)
            if(plan.count>countLimit) Expected.NotIndexable(Reason.Count) else Expected.Install(plan)
          } catch { case _: PublicationPieces.NotDense => Expected.Held(Hold.StoredForm) }
        }
      }
      Expectation(answer,receipt,history.lastOption.flatMap(installed),p.current)
  }

  def run(session: UUID,lane: Lane,countLimit: Int): Outcome = try {
    Check(countLimit>=0 && countLimit<=RetrievalUnit.MaxManifestPieces,"invalid","invalid published pieces count limit")
    val source=session.toString
    def open(scope: Entrance): Either[Outcome,Ready] = scope.publication match {
      case None => Left(Absent)
      case Some(p) =>
        val index=point(scope.index,source)
        val last=scope.history(Key(session,p.generation)).lastOption
        val terminal=last.flatMap(settled(_,index))
        val authority=scope.authority
        lazy val held=hold(authority,p)
        terminal match {
          case Some(AlreadyInstalled) => Left(AlreadyInstalled)
          case _ if held.nonEmpty => Left(Held(held.get))
          case Some(outcome) => Left(outcome)
          case _ if index.head.nonEmpty || last.exists(a => a.binding.origin!=Origin.PublishedFill || a.receipt.nonEmpty) => Left(Stale)
          case _ =>
            val plan=publishedPlan(authority,session,p)
            Right(Ready(p,plan,p.bind(plan),scope.metadata(p),scope.profile,index,last))
        }
    }
    val entrance=try lane.read(open) catch { case _: PublicationPieces.NotDense => Left(Held(Hold.StoredForm)) }
    entrance match {
      case Left(outcome) => outcome
      case Right(ready) =>
        def validates(scope: Scope): Boolean = scope.publication.contains(ready.publication) && scope.pieces.profile==ready.profile &&
          scope.pieces.matchesSpace(ready.publication.profile)
        var committedPoint=ready.index
        val prepared=PiecesPreparation.preparePublished(ready.plan,ready.metadata,ready.binding,new PiecesPreparation.PublishedLane {
          def read[A](work: PublicationPieces => A): A = lane.read { scope =>
            if(!scope.publication.contains(ready.publication) || scope.profile!=ready.profile || !scope.matchesSpace(ready.publication.profile))
              PublicationPieces.stale()
            scope.reader.recheck(ready.plan)
            work(scope.reader)
          }
          def unit[A](work: PiecesPreparation.Scope => A): A = {
            var before=committedPoint
            try {
              val (answer,after)=lane.unit { scope =>
                if(!validates(scope)) PublicationPieces.stale()
                before=point(scope.pieces.index,source)
                if(before.head!=ready.index.head || before.life.epoch!=ready.index.life.epoch) PublicationPieces.stale()
                val result=work(scope.pieces)
                (result,point(scope.pieces.index,source))
              }
              committedPoint=after
              answer
            } catch {
              case failure if refusedWrite(failure) =>
                // The write unit has rolled back. Observe without taking the contested guards again.
                if(changed(lane,ready,before,failure)) PublicationPieces.stale()
                throw failure
            }
          }
          def requireStaging(): Unit = PublicationPieces.stale()
        },countLimit,ready.profile,ready.index,ready.previous)
        prepared.fold[Outcome](Held(Hold.StoredForm))(switch(lane,ready,_,validates))
    }
  } catch {
    case error: DomainError if error.code=="stale-publication" => Stale
    case _: PiecesSwitch.Raced => Stale
    case _: PublicationPieces.NotDense => throw DomainError("internal","published pieces layout changed inside a preparation")
    case error: RetrievalError => throw PiecesPreparation.storageFailure(error)
  }

  private def refusedWrite(error: Throwable): Boolean = error match {
    case e: RetrievalError => Set("conflict","stale-claim")(e.code)
    case _ => StorageFailure.classOf(error).contains(StorageFailureClass.ConflictWithWriter)
  }

  private def changed(lane: Lane,ready: Ready,before: IndexPoint,error: Throwable): Boolean =
    try lane.read { scope =>
      !scope.publication.contains(ready.publication) || scope.profile!=ready.profile ||
        point(scope.index,ready.plan.target.session.toString)!=before
    } catch { case NonFatal(read) => if(read ne error) error.addSuppressed(read); throw error }

  private def switch(lane: Lane,ready: Ready,finished: PiecesPreparation.Prepared,validates: Scope => Boolean): Outcome = {
    val prepared=finished.attempt
    var pending=Option.empty[IndexPoint]
    var expectedReceipt=Option.empty[Receipt]
    try lane.finish { scope =>
      if(!validates(scope)) PublicationPieces.stale()
      val p=scope.pieces
      p.reader.recheck(ready.plan)
      val key=prepared.key
      val index=point(p.index,key.session.toString)
      p.journal.history(key).lastOption match {
        case Some(a) if a.copy(receipt=None)==prepared =>
          settled(a,index).getOrElse {
            if(a.receipt.nonEmpty || a.binding.copy(indexed=None)!=ready.binding) PublicationPieces.stale()
            pending=Some(index)
            val (receipt,answer)=a.state match {
              case State.Sealed =>
                // The locked product binding and exact journal checkpoint above authorize just this fill proof.
                (PiecesSwitch.installSealed(a,index,p.index)(Some(a.authority)),Installed)
              case State.NotIndexable =>
                if(!finished.indexPoint.contains(index) || index.head.nonEmpty) PublicationPieces.stale()
                // Never detach this incarnation: a different (ordinary) generation can have a draft in it.
                (Receipt.NotIndexed(None,index.life),NotIndexed(a.reason.get))
              case _ => throw DomainError("internal","published pieces preparation is not terminal")
            }
            expectedReceipt=Some(receipt)
            p.journal.switched(a,receipt)
            answer
          }
        case _ => Stale
      }
    } catch {
      case error if refusedWrite(error) =>
        if(changed(lane,ready,pending.orElse(finished.indexPoint).getOrElse(ready.index),error)) Stale else throw error
      case NonFatal(error) if pending.nonEmpty && StorageFailure.classOf(error).exists(c =>
        c==StorageFailureClass.OutcomeUnknown || c==StorageFailureClass.Unavailable) =>
        val before=pending.get
        val observed=observe(lane,prepared,error)
        val seen=observed.witness
        val committed=seen.attempt.filter(a => a.copy(receipt=None)==prepared && a.receipt.nonEmpty && expectedReceipt.forall(a.receipt.contains))
        if(seen.pointer.contains(prepared.key.candidate) && committed.nonEmpty) {
          settled(committed.get,seen.index) match {
            case Some(AlreadyInstalled) => Installed
            case Some(answer) => answer
            case None => throw error
          }
        } else if(seen.pointer.contains(prepared.key.candidate) && seen.attempt.contains(prepared) && seen.index==before &&
          observed.publication.contains(ready.publication) && observed.profile==ready.profile)
          throw StorageFailure(StorageFailureClass.ConflictWithWriter,None,error)
        else throw error
    }
  }

  private def observe(lane: Lane,attempt: Attempt,error: Throwable): Observed =
    try lane.observe(attempt.key,attempt.number) catch {
      case NonFatal(read) => if(read ne error) error.addSuppressed(read); throw error
    }

}
