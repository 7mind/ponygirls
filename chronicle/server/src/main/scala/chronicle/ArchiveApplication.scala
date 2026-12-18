package chronicle

import chronicle.api.*
import izumi.functional.bio.{Error2,F}
import java.util.UUID

type ArchiveFailure = DomainError | StorageFailure | ponygirls.storage.StorageFailure
type ArchiveCommandFailure = ArchiveFailure | JobLimitReached

/** The shared validators and wire codecs signal a refusal with DomainError. A programming error is not one. */
private[chronicle] object ArchiveCheck {
  def apply[A](check: => A): Either[DomainError,A] = try Right(check) catch { case refused: DomainError => Left(refused) }
}

/** A call on a synchronous port is one blocking unit. The selected store owns its snapshot, deadlines and charges;
  * the application owns the authority on either side. Planning an Archive page opens no snapshot. */
private[chronicle] trait ArchiveSources[F[+_,+_]] {
  def sessions[A](read: SessionReads => A): F[ArchiveFailure,A]
  def search[A](read: SearchIndex => A): F[ArchiveFailure,A]
  def activity[A](read: ActivityIndex => A): F[ArchiveFailure,A]
  def raw(reader: String,id: UUID,revision: Option[Int]): F[ArchiveFailure,RawResult]
  def hints(reader: String,query: ExpressionHintQuery): F[ArchiveFailure,ExpressionHintsResult]
  def producerSessions(reader: String,id: String,budget: ReadBudget): F[ArchiveFailure,List[ProducerSession]]
  def planBrowse(reader: String,q: ArchiveQuery): F[DomainError,ArchivePage[ArchiveResult]]
  def planSearch(reader: String,q: ArchiveQuery,budget: ReadBudget): F[DomainError,ArchivePage[ArchiveSearchResult]]
  def select[A](plan: ArchivePage[A],reader: String,vectors: List[ArchiveVector]): F[ArchiveFailure,A]
  def security: F[ArchiveFailure,Long]
  def indexing: F[ArchiveFailure,Long]
  def admit(budget: ReadBudget,bytes: => Long): F[DomainError,Unit]
}

/** Each account read or mutation runs in its own unit, including its in-transaction credential checks. */
private[chronicle] trait ArchiveAccounts[F[+_,+_]] {
  def currentBrowser(expected: Identity): F[ArchiveFailure,Identity]
  def tokens(i: Identity): F[ArchiveFailure,TokensResult]
  def groups(i: Identity): F[ArchiveFailure,GroupsResult]
  def receipt(i: Identity,id: UUID): F[ArchiveFailure,Result]
  def previewRetryFailed(i: Identity): F[ArchiveFailure,RetryFailedPlan]
  def previewMassRetry(i: Identity): F[ArchiveFailure,MassRetryPlan]
  def previewOwnerReindex(i: Identity): F[ArchiveFailure,OwnerReindexPlan]
  def reindexStatus(i: Identity,id: UUID): F[ArchiveFailure,ReindexStatusResult]
  def mutate(i: Identity,e: ClientEnvelope,repeats: Option[StoreUnits.Repeats]): F[ArchiveCommandFailure,Result]
  def charge(owner: String,operation: JobOperation): F[JobLimitReached,Unit]
  def operateJob(i: Identity,e: ClientEnvelope): F[ArchiveCommandFailure,Receipted]
}

private[chronicle] trait ArchiveModels[F[+_,+_]] {
  def usage(i: Identity): F[DomainError,ModelUsageResult]
  def query(owner: String,text: String): F[ArchiveFailure,List[Double]]
  def operand(owner: String,text: String): F[ArchiveModels.OperandFailed.type,List[Double]]
}
private[chronicle] object ArchiveModels {
  case object OperandFailed
}

/** A parsed read-only tool. A producer id is resolved under a separate read before reading the session itself. */
enum ArchiveTool {
  case OperationRead(operation: Operation)
  case TagRead(query: TagSearchQuery)
  case ScopedSearchRead(query: SearchQuery,scope: SessionScope)
  case ScopedFacetsRead(filter: SearchFilter,scope: SessionScope)
  case NamedRead(producerSessionId: String,operation: UUID => Operation)
}

final case class JobAnswer(operation: JobOperation,result: Result,receipt: Option[Receipted])

trait ArchiveApplication[F[+_,+_]] {
  def collectorProgress(i: Identity,r: CollectorProgressUpdate): F[ArchiveFailure,CollectorProgressAck]
  def operationVersion(i: Identity,e: ClientEnvelope,version: String): F[ArchiveCommandFailure,Result]
  def operation(i: Identity,e: ClientEnvelope): F[ArchiveCommandFailure,Result]
  def job(i: Identity,e: ClientEnvelope): F[ArchiveCommandFailure,JobAnswer]
  def contextReadAccess(expected: Identity,fresh: F[ArchiveFailure,Identity]): F[ArchiveFailure,ReadAccess[F]]
  def read(access: ReadAccess[F],operation: Operation): F[ArchiveFailure,Result]
  def toolAccess(i: Identity,call: ArchiveTool,context: F[ArchiveFailure,ReadAccess[F]]): F[ArchiveFailure,ReadAccess[F]]
  def tool[A](access: ReadAccess[F],call: ArchiveTool)(render: (Result,Option[String]) => A): F[ArchiveFailure,A]
}

object ArchiveApplication {
  private[chronicle] final class Impl[F[+_,+_]: Error2](sources: ArchiveSources[F],accounts: ArchiveAccounts[F],models: ArchiveModels[F],
      collectors: CollectorProgress[F]) extends ArchiveApplication[F] {
    private val emptyFilter=SearchFilter(None,None,None,None,Nil)
    private def checked[A](check: => A): F[DomainError,A] = F.fromEither(ArchiveCheck(check))
    private def current(i: Identity): ReadAccess[F] = ReadAccess[F](F.pure(i),ReadBudget.unrestricted)

    def collectorProgress(i: Identity,r: CollectorProgressUpdate): F[ArchiveFailure,CollectorProgressAck] = collectors.update(i,r)

    def operationVersion(i: Identity,e: ClientEnvelope,version: String): F[ArchiveCommandFailure,Result] =
      checked(Check(Wire.versions.supported.contains(version),"version-mismatch","unsupported API version")).flatMap(_ => operation(i,e))

    def operation(i: Identity,e: ClientEnvelope): F[ArchiveCommandFailure,Result] = {
      val uid=i.user.id
      def permitted(run: => F[ArchiveFailure,Result]): F[ArchiveFailure,Result] = checked(i.requireScope(Scope.Read)).flatMap(_ => run)
      e.operation match {
        case Operation.Hello(versions) => checked { Wire.negotiate(versions); Result.Hello(Wire.versions,i.user) }
        case Operation.Ping(nonce) => checked { Check.text(nonce,128); Result.Pong(nonce) }
        case Operation.Pong(nonce) => F.pure(Result.Pong(nonce))
        case Operation.Whoami() | Operation.Search(_) | Operation.ScopedSearch(_,_) | Operation.ScopedFacets(_,_) |
             Operation.GetSession(_,_) | Operation.GetChunks(_,_,_,_) | Operation.GetMessages(_,_,_,_) | Operation.SearchSessionMessages(_,_,_,_,_) |
             Operation.Related(_,_) | Operation.Facets(_) | Operation.IngestStatus(_,_) => read(current(i),e.operation)
        case _: Operation.ArchiveSearch | _: Operation.ReadMessageContext =>
          contextReadAccess(i,accounts.currentBrowser(i)).flatMap(access => read(access,e.operation))
        case Operation.Archive(q) => permitted {
          for {
            plan <- sources.planBrowse(uid,q)
            vectors <- plan.embed(models.operand)
            page <- sources.select(plan,uid,vectors)
          } yield Result.Archive(page)
        }
        case Operation.ExpressionHints(q) => permitted(sources.hints(uid,q).map(Result.ExpressionHints.apply))
        case Operation.ModelUsage() => models.usage(i).map(Result.ModelUsage.apply)
        case Operation.GetPassages(id,view,offset,limit) => permitted(sources.sessions(a => Result.Passages(a.passages(uid,id,offset,limit,Some(view)))))
        case Operation.GetPassageSpans(id,view,passageId,offset,limit) => permitted(sources.sessions(a => Result.PassageSpans(a.passageSpans(uid,id,passageId,offset,limit,Some(view)))))
        case Operation.Activity(q) => permitted(sources.activity(a => Result.Activity(a.summary(i.user,q))))
        case Operation.ActivityJobs(q) => permitted(sources.activity(a => Result.ActivityJobs(a.jobs(uid,q))))
        case Operation.ActivityClaimOrderSummary() => permitted(sources.activity(a => Result.ActivityClaimOrderSummary(a.claimOrderSummary(i.user))))
        case Operation.ActivityClaimOrderJobs(q) => permitted(sources.activity(a => Result.ActivityClaimOrderJobs(a.claimOrderJobs(uid,q))))
        case Operation.LocateMessage(id,view,messageId) => permitted(sources.sessions(a => Result.LocatedMessage(a.locateMessage(uid,id,view,messageId))))
        case Operation.GetRaw(id,revision) => permitted {
          checked(i.requireScope(Scope.Raw)).flatMap(_ => sources.raw(uid,id,revision)).map(Result.Raw.apply)
        }
        case Operation.CollectionStatus() => collectors.status(i).map(Result.CollectionStatus.apply)
        case Operation.ListTokens() => accounts.tokens(i).map(Result.Tokens.apply)
        case Operation.ListGroups() => accounts.groups(i).map(Result.Groups.apply)
        case Operation.Receipt(id) => accounts.receipt(i,id)
        case Operation.PreviewRetryFailed() => accounts.previewRetryFailed(i).map(Result.RetryFailedPreview.apply)
        case Operation.PreviewMassRetry() => accounts.previewMassRetry(i).map(Result.MassRetryPreview.apply)
        case Operation.PreviewOwnerReindex() => accounts.previewOwnerReindex(i).map(Result.OwnerReindexPreview.apply)
        case Operation.GetReindexStatus(id) => accounts.reindexStatus(i,id).map(Result.ReindexStatus.apply)
        // A refused browser mutation leaves nothing outside its store unit. A token's charge is taken inside a
        // fresh execution and cannot be returned, so a token mutation is made once even on a writer conflict.
        case _ => accounts.mutate(i,e,Option.when(i.browser)(StoreUnits.Repeats.production))
      }
    }

    /** Inside the HTTP route's permit, after decoding. A read is charged before dispatch; a mutation charges
      * only at fresh execution in its receipted unit, never on a replay. */
    def job(i: Identity,e: ClientEnvelope): F[ArchiveCommandFailure,JobAnswer] = checked(i.requireOperator(e.operation)).flatMap { _ =>
      JobOperations.admitted(e.operation) match {
        case Some(read @ (JobOperation.ActivityJobs | JobOperation.PreviewRetryFailed)) =>
          accounts.charge(i.user.id,read).flatMap(_ => operation(i,e)).map(JobAnswer(read,_,None))
        case Some(mutation @ (JobOperation.RetryJob | JobOperation.ApplyRetryFailed)) =>
          accounts.operateJob(i,e).map(receipt => JobAnswer(mutation,receipt.result,Some(receipt)))
        case None => F.fail(DomainError("forbidden","browser session required"))
      }
    }

    def contextReadAccess(expected: Identity,fresh: F[ArchiveFailure,Identity]): F[ArchiveFailure,ReadAccess[F]] = sources.security.map { epoch =>
      val verify=for {
        identity <- fresh
        _ <- checked(Check(identity.user.id==expected.user.id && identity.browser==expected.browser && identity.credentialHash==expected.credentialHash,"unauthorized","context credential changed"))
        observed <- sources.security
        _ <- checked(Check(observed==epoch,"authorization-changed","access changed during context read"))
      } yield identity
      ReadAccess[F](verify,ReadBudget.unrestricted)
    }

    /** A scoped operation must name at least one id: a read of the whole corpus is Search or Facets. */
    private def named(scope: SearchScope): F[DomainError,SessionScope] = checked {
      val value=SessionScope(scope.sessionIds,scope.producerSessionIds)
      Check(!value.isEmpty,"invalid","a session scope names at least one id")
      SessionScopePolicy.validate(value); value
    }

    def read(access: ReadAccess[F],operation: Operation): F[ArchiveFailure,Result] = {
      val budget=access.budget
      def session(read: (SessionReads,String) => Result): F[ArchiveFailure,Result] =
        access.snapshot(i => sources.sessions(a => read(a,i.user.id)))
      operation match {
        case Operation.Whoami() => access.fresh.flatMap { i =>
          sources.admit(budget,JsonUtf8Size(Wire.encode(UserInfo.codecJson,i.user))).as(Result.Whoami(i.user))
        }
        case Operation.Search(q) => query(access,q,SessionScope.none).map(Result.Search.apply)
        case Operation.ScopedSearch(q,scope) => named(scope).flatMap(query(access,q,_)).map(Result.Search.apply)
        case Operation.ScopedFacets(f,scope) => named(scope).flatMap(facets(access,f,_))
        case Operation.ArchiveSearch(q) => for {
          _ <- checked(ArchiveSearchPolicy.page(q.limit))
          planner <- access.identity
          plan <- sources.planSearch(planner.user.id,q,budget)
          vectors <- plan.embed(models.operand)
          page <- access.snapshot(i => sources.select(plan,i.user.id,vectors))
        } yield Result.ArchiveSearch(page)
        case Operation.GetSession(id,view) => session((a,uid) => Result.Session(a.readSession(uid,id,view,budget)))
        case Operation.GetChunks(id,offset,limit,view) => session((a,uid) => Result.Chunks(a.pageChunks(uid,id,offset,limit,view,budget)))
        case Operation.ReadMessageContext(id,view,anchor,before,after) => session((a,uid) => Result.MessageContext(a.readMessageContext(uid,id,view,anchor,before,after,budget)))
        case Operation.GetMessages(id,offset,limit,view) => session((a,uid) => Result.Messages(a.messages(uid,id,offset,limit,view,budget)))
        case Operation.SearchSessionMessages(id,view,literal,cursor,limit) => session((a,uid) => Result.SessionMessageSearch(a.searchSessionMessages(uid,id,view,literal,cursor,limit,budget)))
        case Operation.Related(id,limit) => related(access,id,limit)
        case Operation.Facets(f) => facets(access,f,SessionScope.none)
        case Operation.IngestStatus(offset,limit) => session((a,uid) => Result.Status(a.statuses(uid,offset,limit,budget)))
        case _ => F.fail(DomainError("invalid","operation is not a source read tool"))
      }
    }

    private def facets(access: ReadAccess[F],filter: SearchFilter,scope: SessionScope): F[ArchiveFailure,Result] =
      access.snapshot(i => sources.search(index => Result.Facets(index.facets(i.user.id,filter,scope,access.budget))))

    /** The seed and retrieval use separate snapshots. Even an empty result depends on the seed's generation. */
    private def related(access: ReadAccess[F],id: UUID,limit: Int): F[ArchiveFailure,Result] = for {
      _ <- checked(Check.page(0,limit))
      epoch <- sources.indexing
      text <- access.snapshot(i => sources.sessions(_.pageChunks(i.user.id,id,0,1,None,access.budget).chunks.headOption.map(_.summary).getOrElse("")))
      hits <- if(text.isEmpty) F.pure(Nil) else query(access,SearchQuery(text.take(2048),SearchMode.Lexical,emptyFilter,math.min(limit+1,100),0),SessionScope.none)
        .map(_.hits.filterNot(_.session.id==id).take(limit))
      observed <- sources.indexing
      _ <- checked(Check(observed==epoch,"unavailable",AccessEpochs.indexingChanged))
    } yield Result.Related(RelatedResult(hits))

    private def query(access: ReadAccess[F],q: SearchQuery,scope: SessionScope): F[ArchiveFailure,SearchResult] = for {
      _ <- checked(SearchPolicy.validateQuery(q,false))
      planner <- access.identity
      // Only a hold (by type) and an answer refused for its stamp are translated. No fallback to another mode.
      vector <- if(q.mode==SearchMode.Lexical) F.pure(None) else models.query(planner.user.id,q.query).map(Some(_)).leftMap {
        case _: EmbeddingHeld => DomainError("embedding-held",Application.embeddingHeld)
        case DomainError("model-identity",_) => DomainError("unavailable",Application.embeddingStampRefused)
        case other => other
      }
      result <- access.snapshot(i => sources.search(_.search(i.user.id,q,scope,vector,access.budget)))
    } yield result

    def toolAccess(i: Identity,call: ArchiveTool,context: F[ArchiveFailure,ReadAccess[F]]): F[ArchiveFailure,ReadAccess[F]] = call match {
      case ArchiveTool.OperationRead(_: Operation.ReadMessageContext) => context
      case _ => F.pure(current(i))
    }

    def tool[A](access: ReadAccess[F],call: ArchiveTool)(render: (Result,Option[String]) => A): F[ArchiveFailure,A] = {
      import ArchiveTool.*
      val selected: F[ArchiveFailure,(Result,Option[String])] = call match {
        case OperationRead(op) => read(access,op).map(_ -> None)
        case TagRead(q) => access.snapshot(i => sources.search(_.tags(i.user.id,q,access.budget)))
          .map(tags => Result.Facets(FacetsResult(Nil,Nil,tags)) -> None)
        case ScopedSearchRead(q,scope) => query(access,q,scope).map(answer => Result.Search(answer) -> None)
        case ScopedFacetsRead(filter,scope) => facets(access,filter,scope).map(_ -> None)
        case NamedRead(name,operation) =>
          access.snapshot(i => sources.producerSessions(i.user.id,name,access.budget).flatMap(found => checked(SessionScopePolicy.single(found))))
            .flatMap(id => read(access,operation(id)).map(_ -> Some(id.toString)))
      }
      for {
        answer <- selected
        _ <- access.fresh
        rendered <- checked(render(answer._1,answer._2))
        _ <- access.fresh
      } yield rendered
    }
  }
}
