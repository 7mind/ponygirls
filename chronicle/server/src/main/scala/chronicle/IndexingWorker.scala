package chronicle

import chronicle.IndexingService.{Admission,Archive,Cause,Failure,Models,Runtime,StagedFailure,WorkerFault}
import chronicle.Worker.{AnnotationExhausted,Answers,Attempt,LanePause}
import io.circe.Json
import izumi.functional.bio.{Error2,F}
import izumi.logstage.api.Log
import java.util.concurrent.atomic.AtomicInteger
import logstage.LogIO2
import scala.concurrent.duration.*

/** A worker runs both phases under one claim and one heartbeat. No model or storage operation
  * is retried by the adapters: the unit, authorization and failure-record budgets differ. */
private[chronicle] final class IndexingWorker[F[+_,+_]: Error2](
  archive: Archive[F],models: Models[F],admission: Admission[F],runtime: Runtime[F],logger: LogIO2[F],
  config: Config,profiles: IndexProfileCatalog,failureBackoff: Worker.FailureBackoff,leases: Worker.Leases,
  coolDown: Worker.CoolDown,repeats: StoreUnits.Repeats
) extends IndexingService[F] {
  private val leaseSeconds = leases.lease.toSeconds.toInt
  private val annotationContinuations = config.indexing.annotationContinuations
  private val providerBackoff = config.indexing.providerBackoff
  private val claimOrder = ClaimOrderMode.of(config)
  private val idleDelay = 1.second

  private def failureCode(error: Cause): String = error match {
    case exhausted: AnnotationExhausted => exhausted.code
    case d: DomainError => d.code
    case _ => "worker-fault"
  }
  private def reported(error: Cause): Throwable = error match {
    case fault: WorkerFault => fault.original
    case other => StorageFailure.reported(other)
  }
  private def failureOrigin(error: Cause): String = reported(error).getStackTrace.find(frame => !Set("chronicle.DomainError","chronicle.DomainError$","chronicle.Check","chronicle.Check$").contains(frame.getClassName)).map(frame => s"${frame.getClassName}.${frame.getMethodName}:${frame.getLineNumber}").getOrElse("unavailable")
  private def exceptionClass(error: Cause): String = reported(error).getClass.getName
  private def sqlState(error: Cause): String = StorageFailure.state(error).getOrElse("unavailable")
  /** Invariant and configuration faults end the worker run (and with it the server). */
  private def fatal(error: DomainError): Boolean = Set("model-telemetry-invariant","internal","config").contains(error.code)
  private def transient(error: Cause): Boolean = StorageFailure.classOf(error).exists(c => Worker.transientClasses(c) || Worker.repeatedClasses(c))
  private def recordRetried(error: Cause): Boolean = StorageFailure.classOf(error).exists(c => Worker.recordRetriedClasses(c) || Worker.repeatedClasses(c))
  private final case class FailureDetails(reason: String,httpStatus: String,structure: Json)
  private def failureDetails(error: Cause): FailureDetails = {
    val status=error match {
      case DomainError("model-http",s"model returned HTTP $value") if value.matches("(?:1|3|4|5)[0-9]{2}") => Some(value.toInt)
      case _ => None
    }
    val rejection=ModelRejection.classify(error)
    val reason=rejection.map(_.reason.value).getOrElse {
      if(status.nonEmpty) "http-status" else error match {
        case exhausted: AnnotationExhausted => exhausted.reason
        case DomainError("model-output","missing embedding data") => "embedding-data-decode"
        case DomainError("model-output","embedding count mismatch") => "embedding-count"
        case DomainError("model-output","missing embedding index") => "embedding-index-decode"
        case DomainError("model-output","invalid embedding") => "embedding-vector-decode"
        case DomainError("model-output","invalid vector dimension/value") => "embedding-vector-validation"
        case DomainError("model-output","invalid embedding indices") => "embedding-indices"
        case DomainError("model-timeout",_) => "model-deadline"
        case DomainError("model-output/truncated",_) => "annotation-token-limit"
        case DomainError("model-output",_) => "model-output-invalid"
        case DomainError("stale-claim",_) => "stale-claim"
        case _ => "unknown"
      }
    }
    FailureDetails(reason,status.fold("unavailable")(_.toString),rejection.map(_.safeDetails).getOrElse(Json.obj()))
  }

  /** Synchronous domain validators signal a refusal with DomainError. Only their caller decides
    * whether that is invalid model output, a corrupt accepted checkpoint, or another failure. */
  private def checked[A](check: => A): F[DomainError,A] = F.fromEither {
    try Right(check) catch { case refused: DomainError => Left(refused) }
  }

  /** A unit refused for another writer has had no effect. Repeat the entire unit, including
    * its reads, within this attempt. A refusal that follows the last repeat ends the unit. */
  private def unrefused[A](repeating: Int => F[Nothing,Unit])(unit: F[Cause,A]): F[Cause,A] = {
    def made(repeated: Int): F[Cause,A] = unit.catchSome {
      case error if repeated<repeats.limit && StoreUnits.refused(error) =>
        repeating(repeated+1) *> runtime.sleep(repeats.pause) *> made(repeated+1)
    }
    made(0)
  }
  private def again[A](claim: Claim,name: String)(unit: F[Cause,A]): F[Cause,A] =
    unrefused(repeat => logger.info(s"job unit repeated jobId=${claim.jobId} fence=${claim.fence} unit=$name repeat=$repeat code=${Worker.refusedCode}"))(unit)
  private def unit[A](claim: Claim,name: String)(operation: SessionArchive => A): F[Cause,A] =
    again(claim,name)(archive(operation))
  private def current(ok: Boolean): F[DomainError,Unit] =
    F.ifThenFail(!ok)(DomainError("stale-claim","indexing claim is no longer current"))

  /** A failure of `continueAnnotation`, the window's paid-answer write while it continues
    * (ANNOT2), leaves the chain unstaged, as a failure of `acceptAnnotation` or the checkpoint does. */
  private final case class PaidWriteFailure(error: Cause)
  private type ChainFailure = Failure | PaidWriteFailure

  private final class Windows(claim: Claim,total: Int,answers: Answers) {
    private val dimensions=config.embedding.dimensions
    /** Decisions this attempt took from another run's accepted work (ingest-limits spec §5.4). */
    val reusedDecisions=new AtomicInteger(0)
    /** Windows this attempt accepted after kept answers, and windows it resumed from a stored partial (ANNOT2). */
    val continuedWindows=new AtomicInteger(0)
    val resumedWindows=new AtomicInteger(0)

    /** Observe the client call, never validation or the write of its answer. With back-off off the
      * worker doesn't attempt, classify or record its result. */
    private def observed[E <: Failure,A](stage: IndexingStage)(call: F[E,A]): F[E,A] = answers match {
      case Answers.Off => Answers.Off.observed(stage)(call)
      case recorded: Answers.Recorded => call.attempt.flatMap { result =>
        runtime.syncSafe(recorded.record(stage,result)) *> F.fromEither(result)
      }
    }
    private def invalidCheckpoint: DomainError = DomainError("internal","invalid accepted checkpoint payload")
    /** The run's own or referenced work, else work another run accepted (and the read recorded
      * as a reference), else `run`. Reuse reserves no annotation attempt and calls no model. */
    private def work[E <: Failure,A](key: CheckpointKey,found: F[E,Option[WindowWork]])(decode: Json => A)(run: => F[E,A]): F[E | DomainError,A] = {
      def decoded(value: Json): F[DomainError,A] = runtime.contained(checked(decode(value))).leftMap(_ => invalidCheckpoint)
      found.flatMap {
        case Some(WindowWork.Accepted(value)) => decoded(value)
        case Some(WindowWork.Reused(value)) =>
          runtime.syncSafe(if(key.stage==IndexingStage.Annotation) { reusedDecisions.incrementAndGet(); () }) *> decoded(value)
        case None => run
      }
    }
    /** `work`, whose `run` result is checkpointed. */
    private def accepted[E <: Failure,A](key: CheckpointKey,found: F[E,Option[WindowWork]])(decode: Json => A,encode: A => Json)(run: => F[E,A]): F[E | Cause,A] =
      work[E | Cause,A](key,found)(decode)(run.tap(value => unit(claim,"checkpoint")(_.checkpoint(claim,key,encode(value)))))

    /** An expected window without a verified published decision fails the window. It reserves no
      * annotation attempt and sends no request, including when embedding under a new space. */
    private def decided(key: CheckpointKey,index: Int,published: Boolean): F[Failure,Option[WindowWork]] =
      unit(claim,"windowDecision")(_.windowDecision(claim,key,published)).flatMap {
        case WindowDecision.Accepted(value) => F.pure(Some(WindowWork.Accepted(value)))
        case WindowDecision.Reused(value) => F.pure(Some(WindowWork.Reused(value)))
        case WindowDecision.Undecided => F.pure(None)
        case WindowDecision.Unmatched(compared) =>
          val generation=compared.generation; val governingVersion=compared.governingVersion.fold("none")(_.toString)
          val stored=compared.stored.word; val verified=compared.verified.word; val contentKey=compared.contentKey
          logger.warn(s"window decision unmatched jobId=${claim.jobId} fence=${claim.fence} windowOrdinal=$index totalWindows=$total publishedGeneration=$generation governingVersion=$governingVersion stored=$stored verified=$verified contentKey=$contentKey") *>
            failed(DomainError(UnmatchedDecision.code,"the published generation holds no decision that is verified for the window's input"),index,IndexingStage.Annotation,0)
      }
    /** A window's decision and accepting authorization (0: accepted earlier). With continuations
      * on store the chain's complete decision with the accepting authorization's continuations;
      * off, ask for the whole window and checkpoint only after full validation. */
    def decision(key: CheckpointKey,window: ProblemPassages.Window,state: ProblemPassages.State,index: Int,published: Boolean): F[Failure,(ProblemPassages.Decision,Int)] = {
      def decode(json: Json) = (ProblemPassages.decode(window,state.carry.nonEmpty,json),0)
      val found=decided(key,index,published)
      if(annotationContinuations) work(key,found)(decode)(annotate(key,window,state,index).flatMap { (merged,attempt,continuations) =>
        unit(claim,"acceptAnnotation")(_.acceptAnnotation(claim,key,attempt,continuations,CheckpointJson.decision(merged))) *>
          runtime.syncSafe { if(continuations>0) { continuedWindows.incrementAndGet(); () } }.as((merged,attempt))
      })
      else accepted(key,found)(decode,value => CheckpointJson.decision(value._1))(
        annotate(key,index)(authorize => observed(IndexingStage.Annotation)(models.annotate(claim.owner,window,state.carry,authorize))
          .tap(value => checked(ProblemPassages.validate(window,state.carry.nonEmpty,value)))))
    }
    def report(completed: Int): F[Cause,Unit] = unit(claim,"progress")(_.progress(claim,completed,total)).flatMap(current)
    private def failed(error: Cause,index: Int,failureStage: IndexingStage,attempt: Int): F[StagedFailure,Nothing] = {
      val stage=failureStage.toString.toLowerCase(java.util.Locale.ROOT)
      val code=failureCode(error); val exceptionClass=IndexingWorker.this.exceptionClass(error)
      val origin=failureOrigin(error); val details=failureDetails(error); val reason=details.reason; val httpStatus=details.httpStatus; val structure=details.structure.noSpaces
      val annotationAttempt=if(attempt==0) "checkpoint" else attempt.toString
      logger.warn(s"window failed jobId=${claim.jobId} fence=${claim.fence} windowOrdinal=$index totalWindows=$total stage=$stage annotationAttempt=$annotationAttempt annotationRejectionLimit=${AnnotationAttempts.rejectionLimit} code=$code exceptionClass=$exceptionClass origin=$origin reason=$reason httpStatus=$httpStatus structure=$structure") *>
        F.fail(StagedFailure(failureStage,error,Option.when(failureStage==IndexingStage.Annotation && attempt>0)(attempt)))
    }
    private def exhausted(reason: String,index: Int,attempt: Int): F[StagedFailure,Nothing] =
      failed(new AnnotationExhausted(reason),index,IndexingStage.Annotation,attempt)
    /** Reserve after admission: an answer still needs a fenced acceptance, and a refused waiter
      * spends no reservation. The authorization is local to this one dispatch. */
    private def authorizedAnnotation[A](reserve: SessionArchive => AnnotationReservation,index: Int)(send: F[Failure,Unit] => F[Failure,A]): F[StagedFailure,(Int,Either[Cause,A])] =
      runtime.syncSafe(new AtomicInteger(0)).flatMap { reserved =>
        val authorize: F[Failure,Unit]=unit(claim,"reserveAnnotation")(reserve).flatMap {
          case AnnotationReservation.Exhausted(reason,attempts) => exhausted(reason,index,attempts)
          case AnnotationReservation.Reserved(attempt) => runtime.syncSafe(reserved.set(attempt))
        }
        runtime.contained(send(authorize)).attempt.flatMap { answer =>
          runtime.syncSafe(reserved.get).flatMap { attempt => answer match {
            case Left(staged: StagedFailure) => F.fail(staged)
            case Left(error: Cause) if attempt==0 => failed(error,index,IndexingStage.Annotation,0)
            case Right(_) if attempt==0 => failed(DomainError("internal","annotation dispatched without authorization"),index,IndexingStage.Annotation,0)
            case Left(error: Cause) => F.pure((attempt,Left(error)))
            case Right(value) => F.pure((attempt,Right(value)))
          }}
        }
      }
    /** An answer rejected as model output is recorded and the same request asked again, up to
      * the rejection limit. No transport or authorization failure spends a validation rejection. */
    private def annotate[A](key: CheckpointKey,index: Int)(send: F[Failure,Unit] => F[Failure,A]): F[StagedFailure,(A,Int)] =
      runtime.contained(authorizedAnnotation(_.reserveAnnotation(claim,key),index)(send).flatMap {
        case (attempt,Right(value)) => F.pure((value,attempt))
        case (attempt,Left(error: DomainError)) if Set("model-output","model-output/truncated").contains(error.code) =>
          val details=failureDetails(error); val reason=details.reason; val structure=details.structure.noSpaces; val code=error.code
          unit(claim,"rejectAnnotation")(_.rejectAnnotation(claim,key,attempt,reason)).flatMap { rejected =>
            logger.warn(s"annotation attempt failed jobId=${claim.jobId} fence=${claim.fence} windowOrdinal=$index totalWindows=$total attempt=$attempt rejected=$rejected rejectionLimit=${AnnotationAttempts.rejectionLimit} reservationLimit=${AnnotationAttempts.reservationLimit} code=$code reason=$reason structure=$structure") *>
              (if(rejected==AnnotationAttempts.rejectionLimit) exhausted(reason,index,attempt)
              else renewed *> annotate(key,index)(send))
          }
        case (attempt,Left(error)) => failed(error,index,IndexingStage.Annotation,attempt)
      }).catchAll {
        case staged: StagedFailure => F.fail(staged)
        case error: Cause => failed(error,index,IndexingStage.Annotation,0)
      }

    /** Kept parts in window coordinates and the epoch's non-final answers so far. */
    private final case class Chain(partial: Option[AnnotationPartial],reasons: Int) {
      def prefix: Boolean = partial.nonEmpty
      def covered: Int = partial.fold(0)(_.covered)
      def kept: Vector[ProblemPassages.Part] = partial.fold(Vector.empty[ProblemPassages.Part])(_.kept.parts)
      def continuations: Int = partial.fold(0)(_.continuations)
    }
    private type Complete = (ProblemPassages.Decision,Int,Int)
    /** The complete decision, accepting authorization and number of kept answers. A partial that
      * fails validation is discarded, never an internal fault. */
    private def annotate(key: CheckpointKey,window: ProblemPassages.Window,state: ProblemPassages.State,index: Int): F[Failure,Complete] =
      runtime.contained(unit(claim,"loadPartial")(_.loadPartial(claim,key)).flatMap {
        case PartialLoad.Exhausted(reason,attempts) => exhausted(reason,index,attempts)
        case PartialLoad.Missing(reasons) => ask(key,window,state,index,Chain(None,reasons))
        case found: PartialLoad.Found =>
          val reasons=found.ledger.count(_.reason.nonEmpty)
          ProblemPassages.resumable(state,window,claim.profile,key,found,models.tailRequestFits) match {
            case Left(discarded) =>
              val reason=discarded.code
              unit(claim,"discardPartial")(_.discardPartial(claim,key)) *>
                logger.warn(s"annotation partial discarded jobId=${claim.jobId} fence=${claim.fence} windowOrdinal=$index totalWindows=$total reason=$reason") *>
                ask(key,window,state,index,Chain(None,reasons))
            case Right(partial) =>
              val covered=partial.covered; val fragments=window.fragments.size; val continuations=partial.continuations
              runtime.syncSafe(resumedWindows.incrementAndGet()) *>
                logger.info(s"annotation partial resumed jobId=${claim.jobId} fence=${claim.fence} windowOrdinal=$index totalWindows=$total coveredFragments=$covered windowFragments=$fragments continuations=$continuations") *>
                ask(key,window,state,index,Chain(Some(partial),reasons))
          }
      }).catchAll {
        case staged: StagedFailure => F.fail(staged)
        case PaidWriteFailure(error) => F.fail(error)
        case error: Cause => failed(error,index,IndexingStage.Annotation,0)
      }
    /** One authorization: the full window, or the rest of it with the carry after the kept parts.
      * Check the merged answer as a decision for the original window, not as a decision for its tail. */
    private def ask(key: CheckpointKey,window: ProblemPassages.Window,state: ProblemPassages.State,index: Int,chain: Chain): F[ChainFailure,Complete] =
      checked((chain.partial.fold(window)(value => ProblemPassages.tail(window,value.covered)),chain.partial.fold(state.carry)(value => ProblemPassages.carryAfter(state,window,value.kept.parts)))).flatMap { (request,previous) =>
        authorizedAnnotation(_.reserveAnnotation(claim,key,chain.prefix),index) { authorize =>
          observed(IndexingStage.Annotation)(models.annotate(claim.owner,request,previous,authorize)).flatMap { answer =>
            checked { val merged=ProblemPassages.merge(chain.covered,chain.kept,answer); (merged,ProblemPassages.coverage(window,state.carry.nonEmpty,merged)) }
          }
        }.flatMap {
          case (attempt,Right((merged,stop))) if stop==window.terminal => F.pure((merged,attempt,chain.continuations))
          case (attempt,Right((merged,stop))) => keep(key,window,state,index,chain,attempt,merged,stop.fragmentIndex)
          case (attempt,Left(error: DomainError)) if Set("model-output","model-output/truncated").contains(error.code) =>
            val details=failureDetails(error)
            rejected(key,window,state,index,chain,attempt,details.reason,error.code,details.structure.noSpaces)
          case (attempt,Left(error)) => failed(error,index,IndexingStage.Annotation,attempt)
        }
      }
    /** Keep a boundary stop unless it is the epoch's fifth non-final answer, or the request for
      * the rest would exceed the request bounds. Commit that partial before asking for the rest. */
    private def keep(key: CheckpointKey,window: ProblemPassages.Window,state: ProblemPassages.State,index: Int,chain: Chain,attempt: Int,merged: ProblemPassages.Decision,stop: Int): F[ChainFailure,Complete] =
      if(chain.reasons>=AnnotationAttempts.continuationLimit) rejected(key,window,state,index,chain,attempt,AnnotationAttempts.continuedReason,"model-output","{}")
      else checked(models.tailRequestFits(window,stop,ProblemPassages.carryAfter(state,window,merged.parts))).flatMap { fits =>
        if(!fits) rejected(key,window,state,index,chain,attempt,AnnotationAttempts.unrequestableReason,"model-output","{}")
        else chain.partial.fold(runtime.chainId)(value => F.pure(value.chain)).flatMap { id =>
          val partial=AnnotationPartial(merged,window.fragments.size,stop,chain.continuations+1,chain.partial.fold(Vector.empty[Int])(_.stops):+stop,id)
          val fragments=window.fragments.size
          runtime.contained(unit(claim,"continueAnnotation")(_.continueAnnotation(claim,key,attempt,partial))).leftMap(PaidWriteFailure(_)).flatMap { reasons =>
            logger.info(s"annotation answer continued jobId=${claim.jobId} fence=${claim.fence} windowOrdinal=$index totalWindows=$total attempt=$attempt coveredFragments=$stop windowFragments=$fragments") *>
              renewed *> ask(key,window,state,index,Chain(Some(partial),reasons))
          }
        }
      }
    private def rejected(key: CheckpointKey,window: ProblemPassages.Window,state: ProblemPassages.State,index: Int,chain: Chain,attempt: Int,reason: String,code: String,structure: String): F[ChainFailure,Complete] =
      unit(claim,"rejectAnnotation")(_.rejectAnnotation(claim,key,attempt,reason,chain.prefix)).flatMap { reasons =>
        logger.warn(s"annotation attempt failed jobId=${claim.jobId} fence=${claim.fence} windowOrdinal=$index totalWindows=$total attempt=$attempt rejected=$reasons rejectionLimit=${AnnotationAttempts.rejectionLimit} reservationLimit=${AnnotationAttempts.reservationLimit} code=$code reason=$reason structure=$structure") *>
          (if(reasons==AnnotationAttempts.rejectionLimit) exhausted(reason,index,attempt)
          else renewed *> ask(key,window,state,index,chain.copy(reasons=reasons)))
      }
    private def renewed: F[Cause,Unit] = unit(claim,"renew")(_.renew(claim,leaseSeconds)).flatMap(current)

    /** One part at a time, checkpointed then dropped. Before sending any part the pieces, vectors
      * and Context spans together must fit the window budget. */
    def embed(delta: ProblemPassages.Delta,index: Int,attempt: Int): F[StagedFailure,Unit] = {
      val chunks=delta.pieces.map(_.chunk).toList
      val batchSize=config.indexing.embeddingBatchSize
      val batches=chunks.grouped(batchSize).toList
      val held=IndexingBudget.window(chunks.size,delta.context.size,dimensions)
      val admitted=F.ifThenFail(held>BigInt(config.maxIndexingBudgetBytes))(DomainError(IndexingBudget.exceededCode,s"indexing window would hold $held bytes, above the budget of ${config.maxIndexingBudgetBytes}"))
      val parts: F[Cause,Unit]=F.traverse_(batches.zipWithIndex) { (batch,part) =>
        val key=IndexCheckpoints.embedding(claim,index,part,EmbeddingSpaceDescriptor.from(config.embedding).id,batch)
        def validated(vectors: List[List[Double]]): List[List[Double]] = { CheckpointJson.validateVectors(vectors,batch.size,dimensions); vectors }
        val found=unit(claim,"windowWork")(_.windowWork(claim,key))
        accepted(key,found)(json => validated(CheckpointJson.vectors(json)),CheckpointJson.vectors)(
          observed(IndexingStage.Embedding)(models.documents(claim.owner,batch.map(_.text),unit(claim,"authorizeModelDispatch")(_.authorizeModelDispatch(claim))))
            .flatMap(vectors => checked(validated(vectors)))).void
      }
      // A part accepted under another batch size addresses other pieces: none of the window's parts is reused.
      runtime.contained(admitted *> parts.catchSome { case _: CheckpointInputMismatch =>
        unit(claim,"discardCheckpoints")(_.discardCheckpoints(claim,IndexingStage.Embedding,index)).flatMap { discarded =>
          val currentParts=batches.size
          logger.warn(s"accepted work discarded jobId=${claim.jobId} fence=${claim.fence} windowOrdinal=$index totalWindows=$total stage=embedding discardedParts=$discarded currentParts=$currentParts embeddingBatchSize=$batchSize")
        } *> parts
      }).catchAll(error => failed(error,index,IndexingStage.Embedding,attempt))
    }
  }

  /** The count pass, through the reader the windows use: the source's windows (an incremental
    * publication's from the parent's cut on, after the windows before it). */
  private def count(claim: Claim,fetch: MessageFetch,parent: Option[PublicationParent]): Int = {
    val source=ProblemPassages.Source(claim.messages.reader(fetch))
    var cursor=parent.fold(ProblemPassages.SourceCursor.start)(_.cut.state.nextSource)
    var total=parent.fold(0)(_.cut.window)
    var next=source.next(cursor)
    while(next.nonEmpty) {
      Check(total<Int.MaxValue,"internal","source window count overflow")
      total+=1; cursor=next.get.next; next=source.next(cursor)
    }
    total
  }
  /** Large is what the job indexes. When allowed to continue a published generation, only the
    * windows from its cut on are charged. Defer a skipped large job without charging an attempt. */
  private def passages(claim: Claim,large: LargeJobs,fetch: MessageFetch,answers: Answers): F[Failure,Unit] =
    unit(claim,"publicationParent")(_.publicationParent(claim)).flatMap { parent =>
      archive.read(count(claim,fetch,parent)).flatMap { total =>
        val indexed=total-parent.fold(0)(_.cut.window)
        if(indexed>LargeJobs.windows && large==LargeJobs.Skipped)
          unit(claim,"defer")(_.defer(claim,total)).flatMap(current) *> (claim.facts.flatMap(_.waitingSince) match {
            case None => logger.info(s"large job deferred jobId=${claim.jobId} totalWindows=$total indexedWindows=$indexed largeJobWindows=${LargeJobs.windows}")
            case Some(since) => runtime.wall.flatMap { now =>
              val waitingSeconds=java.time.Duration.between(since,now).getSeconds
              logger.info(s"large job deferred jobId=${claim.jobId} totalWindows=$total indexedWindows=$indexed largeJobWindows=${LargeJobs.windows} waitingSeconds=$waitingSeconds")
            }
          })
        else indexWindows(claim,ProblemPassages.Source(claim.messages.reader(fetch)),total,parent,answers) *> publish(claim,total,fetch,parent)
      }
    }
  /** Phase W (ingest-limits spec §5.2.3). Between windows keep only passage state with its bounded
    * carry. Each decision may be by reference; embedding parts belong to the run alone. Read what
    * the source publishes once: re-embedding published content under another embedding space must
    * either take the published decision or fail without ever reaching the annotation model. */
  private def indexWindows(claim: Claim,source: ProblemPassages.Source,total: Int,parent: Option[PublicationParent],answers: Answers): F[Failure,Unit] = {
    val windows=new Windows(claim,total,answers)
    def loop(published: Option[PublishedContent],state: ProblemPassages.State,index: Int): F[Failure,Unit] = archive.read(source.next(state.nextSource)).flatMap {
      case None =>
        F.ifThenFail(index!=total)(DomainError("internal","source window count changed")) *> {
          val decisions=windows.reusedDecisions.get
          if(annotationContinuations) {
            val continued=windows.continuedWindows.get; val resumed=windows.resumedWindows.get
            logger.info(s"windows accepted jobId=${claim.jobId} fence=${claim.fence} totalWindows=$total reusedDecisions=$decisions continuedWindows=$continued resumedWindows=$resumed")
          } else logger.info(s"windows accepted jobId=${claim.jobId} fence=${claim.fence} totalWindows=$total reusedDecisions=$decisions")
        }
      case Some(window) =>
        val input=ProblemPassages.input(window,state.carry)
        val key=IndexCheckpoints.annotation(claim,index,input)
        windows.decision(key,window,state,index,published.exists(_.covers(window))).flatMap { (value,attempt) =>
          runtime.contained(checked(ProblemPassages.accept(state,window,value))).leftMap(_ => DomainError("internal","invalid accepted annotation state")).flatMap { delta =>
            windows.embed(delta,index,attempt) *> windows.report(index+1) *> loop(published,delta.state,index+1)
          }
        }
    }
    val first=parent.fold(0)(_.cut.window)
    windows.report(first) *> unit(claim,"publishedContent")(_.publishedContent(claim)).flatMap(loop(_,parent.fold(ProblemPassages.State.start(claim.sessionId,claim.runId))(_.cut.state),first))
  }
  /** Phase P and the switch (ingest-limits spec §5.2.4), then retirement of replaced search rows and
    * the run's own embedding parts. Once switched the job is complete; maintenance can finish retirement. */
  private def publish(claim: Claim,total: Int,fetch: MessageFetch,parent: Option[PublicationParent]): F[StagedFailure,Unit] = {
    val kind=parent.fold("root")(value => s"incremental parent=${value.generation} parentVersion=${value.version} cutWindow=${value.cut.window}")
    val switch=runtime.contained(unit(claim,"publishProblems")(store => store.publishProblems(claim,new IndexingReplay(store,config,claim,total,fetch,parent))).flatMap(current))
      .leftMap(error => StagedFailure(IndexingStage.Publication,error))
    logger.info(s"publication started jobId=${claim.jobId} fence=${claim.fence} totalWindows=$total publication=$kind") *>
      runtime.timed(switch).flatMap { (elapsed,_) =>
        val seconds=elapsed.toSeconds
        logger.info(s"publication switched jobId=${claim.jobId} fence=${claim.fence} totalWindows=$total seconds=$seconds")
      } *> runtime.contained(unit(claim,"retire")(_.retire(claim))).catchAll { error =>
        val exceptionClass=this.exceptionClass(error); val sqlState=this.sqlState(error)
        logger.warn(s"retirement left to maintenance jobId=${claim.jobId} exceptionClass=$exceptionClass sqlState=$sqlState")
      }
  }

  /** The monotonic end the worker knows: from before the claim or the last heartbeat that
    * renewed the lease, less the skew margin; never later than the stored end. */
  private final class AttemptLease(claimed: Deadline) {
    @volatile private var tracked=claimed+leases.lease-leases.skewMargin
    def renewed(at: Deadline): Unit = tracked=at+leases.lease-leases.skewMargin
    def end: Deadline = tracked
  }
  private def process(claim: Claim,large: LargeJobs,lease: AttemptLease): F[DomainError,Attempt] =
    if(providerBackoff) {
      val answers=new Answers.Recorded
      attempt(claim,large,lease,answers).map(failed => Attempt(failed,answers.upstreams))
    } else attempt(claim,large,lease,Answers.Off).as(Attempt.unobserved)

  private def attempt(claim: Claim,large: LargeJobs,lease: AttemptLease,answers: Answers): F[DomainError,Option[IndexingStage]] = {
    val work=archive.fetching(fetch => passages(claim,large,fetch,answers))
    // Each repeat has its own timestamp, taken before the try that renewed the lease.
    val heartbeat=runtime.sleep(leases.renewal) *> again(claim,"renew") {
      runtime.deadline.flatMap(at => archive(_.renew(claim,leaseSeconds)).flatMap(current).as(at))
    }.flatMap(at => runtime.syncSafe(lease.renewed(at)))
    runtime.race(work,F.forever(heartbeat)).as(Option.empty[IndexingStage]).catchAll { failure =>
      val (stage,error,reservation)=failure match {
        case StagedFailure(stage,error,reservation) => (Some(stage),error,reservation)
        case error: Cause => (None,error,None)
      }
      val provider=if(providerBackoff) ProviderBackoff.classify(stage,error) else None
      error match {
        case fatalError: DomainError if fatal(fatalError) => F.fail(fatalError)
        case _ if transient(error) => holdTransient(claim,stage,error,lease).as(None)
        case _ if provider.nonEmpty && stage.nonEmpty => holdProvider(claim,ProviderFailure(failureCode(error),stage.get,provider.get,reservation),error,lease).as(stage)
        case _ =>
          val code=failureCode(error)
          val exceptionClass=this.exceptionClass(error)
          val origin=failureOrigin(error); val details=failureDetails(error); val reason=details.reason; val httpStatus=details.httpStatus
          val sqlState=this.sqlState(error)
          val alert=if(providerBackoff) ProviderBackoff.alert(stage,error) else None
          F.traverse_(alert) { status =>
            val failureStage=stage.fold("none")(_.toString)
            logger.warn(s"model provider configuration alert jobId=${claim.jobId} stage=$failureStage code=$code httpStatus=$status: recorded as before, not held")
          } *> (Worker.storageCode(error) match {
            case None => logger.warn(s"job failed jobId=${claim.jobId} code=$code exceptionClass=$exceptionClass sqlState=$sqlState origin=$origin reason=$reason httpStatus=$httpStatus")
            case Some(storageCode) => logger.warn(s"job failed jobId=${claim.jobId} code=$code exceptionClass=$exceptionClass sqlState=$sqlState origin=$origin reason=$reason httpStatus=$httpStatus storageCode=$storageCode")
          }) *> recording(claim,code)(unit(claim,"fail") { store =>
            stage match { case Some(value) => store.fail(claim,code,value); case None => store.fail(claim,code) }
          }).as(None)
      }
    }
  }
  /** The attempt has stopped, including its heartbeat. A fatal record failure still ends the
    * worker; otherwise report the unrecorded failure and keep the lease. After either a successful
    * or a nonfatal failed record give this lane its normal failure back-off. */
  private def recording(claim: Claim,code: String)(write: => F[Cause,Unit]): F[DomainError,Unit] =
    runtime.contained(write).catchAll {
      case error: DomainError if fatal(error) => F.fail(error)
      case error => failureNotRecorded(claim,code,error)
    } *> runtime.sleep(failureBackoff.delay)

  /** A transient storage failure (restart-robustness spec §4): the job held with back-off,
    * or failed at the consecutive limit. No model is called while the record is retried. */
  private def holdTransient(claim: Claim,stage: Option[IndexingStage],error: Cause,lease: AttemptLease): F[DomainError,Unit] = {
    val sqlState=StorageFailure.state(error).getOrElse("none")
    val errorClass=reported(error).getClass.getSimpleName; val failureStage=stage.fold("none")(_.toString); val code=Jobs.transientCode
    recording(claim,code)(fencedRecord(claim,"holdTransient",lease,error)((store,deadline) => store.holdTransient(claim,stage,deadline)).flatMap {
      case TransientOutcome.Held(consecutive,nextAttemptAt) => Worker.storageCode(error) match {
        case None => logger.warn(s"job held jobId=${claim.jobId} code=$code sqlState=$sqlState class=$errorClass stage=$failureStage consecutive=$consecutive nextAttemptAt=$nextAttemptAt")
        case Some(storageCode) => logger.warn(s"job held jobId=${claim.jobId} code=$code sqlState=$sqlState class=$errorClass stage=$failureStage consecutive=$consecutive nextAttemptAt=$nextAttemptAt storageCode=$storageCode")
      }
      case TransientOutcome.Exhausted(consecutive) => Worker.storageCode(error) match {
        case None => logger.warn(s"job failed jobId=${claim.jobId} code=$code sqlState=$sqlState class=$errorClass stage=$failureStage consecutive=$consecutive nextAttemptAt=none")
        case Some(storageCode) => logger.warn(s"job failed jobId=${claim.jobId} code=$code sqlState=$sqlState class=$errorClass stage=$failureStage consecutive=$consecutive nextAttemptAt=none storageCode=$storageCode")
      }
      case TransientOutcome.Ended =>
        logger.info(s"job not held jobId=${claim.jobId} code=$code sqlState=$sqlState class=$errorClass stage=$failureStage: the claim ended")
    })
  }
  /** One deadline per try: min(now + recordTry, tracked lease end). Only conflicts with a
    * writer repeat immediately, boundedly. After those or a retriable record failure (including
    * an unknown outcome) wait at most the lease left. Never start a try below minimumTry. */
  private def fencedRecord[A](claim: Claim,name: String,lease: AttemptLease,first: Cause)(write: (SessionArchive,Deadline) => A): F[Cause,A] = {
    def waitFor(delay: FiniteDuration): F[Nothing,Unit] = runtime.deadline.flatMap(now => runtime.sleep(delay.min((lease.end-now).max(Duration.Zero))))
    def record(last: Cause,repeated: Int): F[Cause,A] = runtime.deadline.flatMap { now =>
      val end=lease.end; val deadline=if(now+leases.recordTry<end) now+leases.recordTry else end
      if(end-now<leases.minimumTry) F.fail(last)
      else archive(store => write(store,deadline)).catchSome {
        case refused if repeated<repeats.limit && StoreUnits.refused(refused) =>
          val repeat=repeated+1
          logger.info(s"job unit repeated jobId=${claim.jobId} fence=${claim.fence} unit=$name repeat=$repeat code=${Worker.refusedCode}") *>
            waitFor(repeats.pause) *> record(refused,repeat)
        case refused if recordRetried(refused) => waitFor(failureBackoff.delay) *> record(refused,0)
      }
    }
    record(first,0)
  }
  /** A classified provider failure has the same fenced write bounds as a transient storage failure. */
  private def holdProvider(claim: Claim,failure: ProviderFailure,error: Cause,lease: AttemptLease): F[DomainError,Unit] = {
    val code=failure.code; val stage=failure.stage.toString; val failureClass=failure.failureClass.key
    val httpStatus=ProviderBackoff.status(error).fold("unavailable")(_.toString); val reservation=failure.reservation.fold("none")(_.toString)
    recording(claim,code)(fencedRecord(claim,"holdProvider",lease,error)((store,deadline) => store.holdProvider(claim,failure,deadline)).flatMap {
      case ProviderOutcome.Held(hold,holdEnds) =>
        logger.warn(s"job held jobId=${claim.jobId} code=$code httpStatus=$httpStatus stage=$stage class=$failureClass hold=$hold holdEnds=$holdEnds reservation=$reservation")
      case ProviderOutcome.Failed(consecutive,terminal) =>
        val limit=terminal.fold("recorded")(_.key)
        logger.warn(s"job failed jobId=${claim.jobId} code=$code httpStatus=$httpStatus stage=$stage class=$failureClass consecutive=$consecutive limit=$limit reservation=$reservation")
      case ProviderOutcome.Parked =>
        logger.info(s"job not held jobId=${claim.jobId} code=$code httpStatus=$httpStatus stage=$stage: the owner's indexing no longer admits the claim, parked")
      case ProviderOutcome.Ended =>
        logger.info(s"job not held jobId=${claim.jobId} code=$code httpStatus=$httpStatus stage=$stage: the claim ended")
    })
  }
  private def failureNotRecorded(claim: Claim,failureCode: String,error: Cause): F[Nothing,Unit] = {
    val code=this.failureCode(error); val exceptionClass=this.exceptionClass(error); val origin=failureOrigin(error); val sqlState=this.sqlState(error)
    Worker.storageCode(error) match {
      case None => logger.warn(s"job failure not recorded jobId=${claim.jobId} failureCode=$failureCode code=$code exceptionClass=$exceptionClass sqlState=$sqlState origin=$origin")
      case Some(storageCode) => logger.warn(s"job failure not recorded jobId=${claim.jobId} failureCode=$failureCode code=$code exceptionClass=$exceptionClass sqlState=$sqlState origin=$origin storageCode=$storageCode")
    }
  }

  private enum Iteration {
    case Processed(attempt: Attempt)
    case Idle,ClaimFailed
    def processed: Boolean = this match { case Processed(_) => true; case _ => false }
  }
  private def claimFailed(error: Cause): F[Nothing,Iteration] = {
    val code=failureCode(error); val exceptionClass=this.exceptionClass(error); val origin=failureOrigin(error); val sqlState=this.sqlState(error)
    (Worker.storageCode(error) match {
      case None => logger.warn(s"job claim failed code=$code exceptionClass=$exceptionClass sqlState=$sqlState origin=$origin")
      case Some(storageCode) => logger.warn(s"job claim failed code=$code exceptionClass=$exceptionClass sqlState=$sqlState origin=$origin storageCode=$storageCode")
    }).as(Iteration.ClaimFailed)
  }
  /** Track a lease from before its claim, including when another writer refused an earlier try. */
  private def claimed[A](claim: SessionArchive => A): F[Cause,(A,Deadline)] =
    runtime.contained(unrefused(repeat => logger.info(s"job claim repeated repeat=$repeat code=${Worker.refusedCode}"))(
      runtime.deadline.flatMap(before => archive(claim).map(_ -> before))))
  private def iteration: F[DomainError,Iteration] = admission.session {
    admission.tryLarge { admitted =>
      val large=if(admitted) LargeJobs.Admitted else LargeJobs.Skipped
      // A claim decodes no message (ingest-limits spec §5.2.1): it waits for no snapshot admission.
      claimed(_.claim(profiles.knownProfiles,ClaimScope.AllOwners,leaseSeconds,large)).redeem(claimFailed,{
        case (None,_) => F.pure(Iteration.Idle)
        case (Some(claim),claimed) => process(claim,large,new AttemptLease(claimed)).map(Iteration.Processed(_))
      })
    }
  }
  def once: F[DomainError,Boolean] = iteration.map(_.processed)
  def onceObserved: F[DomainError,Option[Attempt]] = iteration.map {
    case Iteration.Processed(attempt) => Some(attempt)
    case _ => None
  }
  /** In the waiting order a contended claim (its probes ran out) waits like an idle one. */
  private def laneIteration(lane: ClaimLane): F[DomainError,Iteration] = admission.session {
    claimed(_.claimInLane(profiles.knownProfiles,ClaimScope.AllOwners,leaseSeconds,lane)).redeem(claimFailed,{
      case (ClaimOutcome.Idle | ClaimOutcome.Contended,_) => F.pure(Iteration.Idle)
      case (ClaimOutcome.Claimed(claim),claimed) =>
        F.traverse_(claim.facts) { facts =>
          runtime.wall.flatMap(now => logger.log(Log.Level.Info)(Log.Message.raw(ClaimFacts.logLine(claim.jobId,facts,lane,now))))
        } *> process(claim,lane.large,new AttemptLease(claimed)).map(Iteration.Processed(_))
    })
  }
  private def inLane[A](lane: ClaimLane)(work: F[DomainError,A]): F[DomainError,A] =
    if(lane.kind==ClaimLane.Kind.Large) admission.ownLarge(work) else work
  def onceInLane(lane: ClaimLane): F[DomainError,Boolean] = inLane(lane)(laneIteration(lane)).map(_.processed)

  /** Ask about an embedding hold before each claim. During a hold at most one attempt per
    * lane is charged: the job in flight, or one whose claim had already begun. */
  def step(index: Int,pause: LanePause): F[DomainError,FiniteDuration] = models.onHold.flatMap {
    case true => F.pure(idleDelay)
    case false => (claimOrder match {
      case ClaimOrderMode.SourceId => iteration
      case ClaimOrderMode.Waiting(largeLanes,bulkLanes) => laneIteration(ClaimLane.of(index,largeLanes,bulkLanes))
    }).flatMap {
      case Iteration.Processed(attempt) => if(providerBackoff) paused(index,pause,attempt) else F.pure(Duration.Zero)
      case Iteration.Idle => F.pure(idleDelay)
      case Iteration.ClaimFailed => F.pure(failureBackoff.delay)
    }
  }
  private def paused(index: Int,state: LanePause,attempt: Attempt): F[Nothing,FiniteDuration] = runtime.syncSafe(state.after(attempt)).flatMap { change =>
    F.traverse_(change.reset)(upstream => logger.info(s"indexing lane cool-down reset lane=$index upstream=$upstream")) *>
      F.traverse_(change.paused) { (upstream,level,pause) =>
        val seconds=pause.toSeconds
        logger.warn(s"indexing lane paused lane=$index upstream=$upstream level=$level pauseSeconds=$seconds")
      }.as(change.delay)
  }
  /** A large lane of the waiting order owns its permit for the whole loop, pauses included. */
  def lane(index: Int): F[DomainError,Nothing] = {
    val pause=new LanePause(coolDown)
    val loop=F.forever(step(index,pause).flatMap(delay => if(delay==Duration.Zero) F.unit else runtime.sleep(delay)))
    claimOrder match {
      case ClaimOrderMode.SourceId => loop
      case ClaimOrderMode.Waiting(largeLanes,bulkLanes) => inLane(ClaimLane.of(index,largeLanes,bulkLanes))(loop)
    }
  }
  def run: F[DomainError,Nothing] = {
    val retired=F.traverse_(config.maxSmallJobBudgetBytes)(value => logger.warn(s"retired configuration key ignored key=maxSmallJobBudgetBytes value=$value: a job's heap is one window, bounded by maxIndexingBudgetBytes"))
    val incremental=config.indexing.incrementalPublication; val horizon=config.indexing.metadataHorizonWindows
    val publication=logger.info(s"indexing publication incrementalPublication=$incremental metadataHorizonWindows=$horizon")
    val lanes=List.tabulate(config.indexing.annotationSessions)(lane)
    retired *> publication *> runtime.parallel(lanes)
  }
}
