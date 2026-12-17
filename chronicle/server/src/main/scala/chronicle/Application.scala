package chronicle
import chronicle.api.*
import cats.effect.IO
import cats.syntax.all.*
import java.util.UUID
import ponygirls.runtime.CheckedIO
/** `rawArchive`: the raw files' port ([[RawStore]]), whose whole-file read is GetRaw's; the windows of a raw download
  * are read through the same port by the raw stream. A browser's credential is read again, in the two context reads,
  * through `auth` (Auth.currentBrowser: each re-check a unit of the account units that only reads); the epochs are
  * read through `epochs`. */
final class Application(archive: SessionReads,rawArchive: RawStore,searchIndex: SearchIndex,embedder: Embedder,auth: Auth,epochs: AccessEpochs,collectors: CollectorProgress[CheckedIO],archiveIndex: ArchiveIndex,activityIndex: ActivityIndex,hints: ExpressionHintIndex,usage: ModelUsageView) {
  def collectorProgress(i: Identity,r: CollectorProgressUpdate): IO[CollectorProgressAck] = collectors.update(i,r).rethrow
  private val emptyFilter = SearchFilter(None,None,None,None,Nil)
  def operationVersion(i: Identity,e: ClientEnvelope,version: String): IO[Result] = {
    Check(Wire.versions.supported.contains(version),"version-mismatch","unsupported API version")
    operation(i,e)
  }
  def operation(i: Identity,e: ClientEnvelope): IO[Result] = IO.defer {
    val uid = i.user.id
    e.operation match {
      case Operation.Hello(versions) => IO { Wire.negotiate(versions); Result.Hello(Wire.versions,i.user) }
      case Operation.Ping(nonce) => IO { Check.text(nonce,128); Result.Pong(nonce) }
      case Operation.Pong(nonce) => IO.pure(Result.Pong(nonce))
      case Operation.Whoami() | Operation.Search(_) | Operation.ScopedSearch(_,_) | Operation.ScopedFacets(_,_) => read(ReadAccess.current(i),e.operation)
      case Operation.Archive(q) =>
        i.requireScope(Scope.Read)
        archiveIndex match {
          case door: ManifestArchiveDoor =>
            val plan=door.planBrowse(uid,q)
            plan.embed(embedder.query).flatMap(values => IO.blocking(Result.Archive(plan.execute(uid,values))))
          case _ => archivePlan(uid,q).flatMap { (parsed,values) => IO.blocking(Result.Archive(archiveIndex.browse(uid,q,parsed,values))) }
        }
      case request: Operation.ArchiveSearch =>
        contextReadAccess(i,IO.blocking(auth.currentBrowser(i))).flatMap(access => read(access,request))
      case Operation.ExpressionHints(q) => i.requireScope(Scope.Read); IO.blocking(Result.ExpressionHints(hints.hints(uid,q)))
      case Operation.ModelUsage() => usage.read(i).map(Result.ModelUsage.apply)
      case Operation.GetPassages(id,view,offset,limit) => i.requireScope(Scope.Read); IO.blocking(Result.Passages(archive.passages(uid,id,offset,limit,Some(view))))
      case Operation.GetPassageSpans(id,view,passageId,offset,limit) => i.requireScope(Scope.Read); IO.blocking(Result.PassageSpans(archive.passageSpans(uid,id,passageId,offset,limit,Some(view))))
      case Operation.Activity(q) => i.requireScope(Scope.Read); IO.blocking(Result.Activity(activityIndex.summary(i.user,q)))
      case Operation.ActivityJobs(q) => i.requireScope(Scope.Read); IO.blocking(Result.ActivityJobs(activityIndex.jobs(uid,q)))
      case Operation.ActivityClaimOrderSummary() => i.requireScope(Scope.Read); IO.blocking(Result.ActivityClaimOrderSummary(activityIndex.claimOrderSummary(i.user)))
      case Operation.ActivityClaimOrderJobs(q) => i.requireScope(Scope.Read); IO.blocking(Result.ActivityClaimOrderJobs(activityIndex.claimOrderJobs(uid,q)))
      case request: Operation.ReadMessageContext =>
        contextReadAccess(i,IO.blocking(auth.currentBrowser(i))).flatMap(access => read(access,request))
      case Operation.LocateMessage(id,view,messageId) => i.requireScope(Scope.Read); IO.blocking(Result.LocatedMessage(archive.locateMessage(uid,id,view,messageId)))
      case Operation.GetSession(_,_) | Operation.GetChunks(_,_,_,_) | Operation.GetMessages(_,_,_,_) | Operation.SearchSessionMessages(_,_,_,_,_) => read(ReadAccess.current(i),e.operation)
      case Operation.GetRaw(id,revision) => i.requireScope(Scope.Read); i.requireScope(Scope.Raw); IO.blocking(Result.Raw(rawArchive.raw(uid,id,revision)))
      case Operation.Related(_,_) | Operation.Facets(_) | Operation.IngestStatus(_,_) => read(ReadAccess.current(i),e.operation)
      case Operation.CollectionStatus() => collectors.status(i).rethrow.map(Result.CollectionStatus.apply)
      case Operation.ListTokens() => IO.blocking(Result.Tokens(auth.tokens(i)))
      case Operation.ListGroups() => IO.blocking(Result.Groups(auth.groups(i)))
      case Operation.Receipt(id) => IO.blocking(auth.receipt(i,id))
      case Operation.PreviewRetryFailed() => IO.blocking(Result.RetryFailedPreview(auth.previewRetryFailed(i)))
      case Operation.PreviewMassRetry() => IO.blocking(Result.MassRetryPreview(auth.previewMassRetry(i)))
      case Operation.PreviewOwnerReindex() => IO.blocking(Result.OwnerReindexPreview(auth.previewOwnerReindex(i)))
      case Operation.GetReindexStatus(id) => IO.blocking(Result.ReindexStatus(auth.reindexStatus(i,id)))
      // A browser's mutation is one unit of work under its request id that leaves nothing outside the store: a unit
      // that the store refused because another writer committed first left nothing, and is made again inside the
      // operation (StoreUnits). A token's mutation is not: its unit charges the owner's budget in this process's memory
      // at every fresh execution (Auth.receipted), which a refused unit does not give back.
      case _ if i.browser => StoreUnits.unrefused(StoreUnits.Repeats.production)(IO.blocking(auth.mutate(i,e)))
      case _ => IO.blocking(auth.mutate(i,e))
    }
  }
  def contextReadAccess(expected: Identity,fresh: IO[Identity]): IO[ReadAccess] =
    IO.blocking(epochs.security()).map { epoch =>
      val current=fresh.flatTap { identity => IO.blocking {
        Check(identity.user.id==expected.user.id && identity.browser==expected.browser && identity.credentialHash==expected.credentialHash,"unauthorized","context credential changed")
        Check(epochs.security()==epoch,"authorization-changed","access changed during context read")
      }}
      ReadAccess(current,ReadBudget.unrestricted)
    }
  def searchTags(access: ReadAccess,query: TagSearchQuery): IO[Result] =
    access.blocking(i => Result.Facets(FacetsResult(Nil,Nil,searchIndex.tags(i.user.id,query,access.budget))))
  /** The scope of a scoped operation. It names at least one id: a read of the whole corpus is `Search` or `Facets`. */
  private def named(scope: SearchScope): SessionScope = {
    val value=SessionScope(scope.sessionIds,scope.producerSessionIds)
    Check(!value.isEmpty,"invalid","a session scope names at least one id")
    SessionScopePolicy.validate(value); value
  }
  /** `Search` confined to the sessions `scope` names (SearchIndex, ''Scope''). */
  def search(access: ReadAccess,q: SearchQuery,scope: SessionScope): IO[Result] = query(access,q,scope).map(Result.Search.apply)
  /** `Facets` confined to the sessions `scope` names. */
  def facets(access: ReadAccess,f: SearchFilter,scope: SessionScope): IO[Result] =
    access.blocking(i => Result.Facets(searchIndex.facets(i.user.id,f,scope,access.budget)))
  /** The one session a read by the producer's session id `producerSessionId` takes for the caller
    * (ArchiveIndex.producerSessions, SessionScopePolicy.single): a read of its own, before the session's read, which
    * decides again whether the caller may read the session. */
  def sessionNamed(access: ReadAccess,producerSessionId: String): IO[UUID] =
    access.blocking(i => SessionScopePolicy.single(archiveIndex.producerSessions(i.user.id,producerSessionId,access.budget)))
  def read(access: ReadAccess,operation: Operation): IO[Result] = IO.defer {
    val budget=access.budget
    operation match {
      case Operation.Whoami() => access.fresh.map { identity =>
        budget.admit(JsonUtf8Size(Wire.encode(UserInfo.codecJson,identity.user)))
        Result.Whoami(identity.user)
      }
      case Operation.Search(q) => query(access,q,SessionScope.none).map(Result.Search.apply)
      case Operation.ScopedSearch(q,scope) => search(access,q,named(scope))
      case Operation.ScopedFacets(f,scope) => facets(access,f,named(scope))
      case Operation.ArchiveSearch(q) =>
        ArchiveSearchPolicy.page(q.limit)
        archiveIndex match {
          case door: ManifestArchiveDoor =>
            access.identity.flatMap { i =>
              val plan=door.planSearch(i.user.id,q,budget)
              plan.embed(embedder.query).flatMap(values => access.blocking(current => Result.ArchiveSearch(plan.execute(current.user.id,values))))
            }
          case _ =>
            access.identity.flatMap(i => searchPlan(i.user.id,q)).flatMap { (parsed,values) =>
              access.blocking(i => Result.ArchiveSearch(archiveIndex.sourceSearch(i.user.id,q,parsed,values,budget)))
            }
        }
      case Operation.GetSession(id,view) => access.blocking(i => Result.Session(archive.readSession(i.user.id,id,view,budget)))
      case Operation.GetChunks(id,offset,limit,view) => access.blocking(i => Result.Chunks(archive.pageChunks(i.user.id,id,offset,limit,view,budget)))
      case Operation.ReadMessageContext(id,view,anchor,beforeBytes,afterBytes) => access.blocking(i => Result.MessageContext(archive.readMessageContext(i.user.id,id,view,anchor,beforeBytes,afterBytes,budget)))
      case Operation.GetMessages(id,offset,limit,view) => access.blocking(i => Result.Messages(archive.messages(i.user.id,id,offset,limit,view,budget)))
      case Operation.SearchSessionMessages(id,view,literal,cursor,limit) => access.blocking(i => Result.SessionMessageSearch(archive.searchSessionMessages(i.user.id,id,view,literal,cursor,limit,budget)))
      case Operation.Related(id,limit) =>
        Check.page(0,limit)
        // The seed and retrieval use separate snapshots. Results still depend on the seed's generation.
        IO.blocking(epochs.indexing()).flatMap { epoch =>
          access.blocking(i => archive.pageChunks(i.user.id,id,0,1,None,budget).chunks.headOption.map(_.summary).getOrElse("")).flatMap { text =>
            if(text.isEmpty) IO.pure(Result.Related(RelatedResult(Nil)))
            else query(access,SearchQuery(text.take(2048),SearchMode.Lexical,emptyFilter,math.min(limit+1,100),0),SessionScope.none).map(r => Result.Related(RelatedResult(r.hits.filterNot(_.session.id==id).take(limit))))
          }.flatTap(_ => IO.blocking(epochs.requireIndexing(epoch)))
        }
      case Operation.Facets(f) => access.blocking(i => Result.Facets(searchIndex.facets(i.user.id,f,SessionScope.none,budget)))
      case Operation.IngestStatus(offset,limit) => access.blocking(i => Result.Status(archive.statuses(i.user.id,offset,limit,budget)))
      case _ => IO.raiseError(DomainError("invalid","operation is not a source read tool"))
    }
  }
  private def archivePlan(reader: String,q: ArchiveQuery): IO[(ParsedArchiveExpression,List[ArchiveVector])] = IO.defer {
    val parsed=ArchiveExpression.parse(q.expression)
    ArchivePaging.page(q.limit); ArchivePaging.decode(q,reader,ArchiveExpression.relevanceOrdered(q,parsed),archiveIndex.ranking)
    val vectors=if(parsed.mode==SearchMode.Lexical || parsed.textOperands.isEmpty) IO.pure(List.empty[ArchiveVector])
      else parsed.textOperands.traverse(text => embedder.query(reader,text).map(values => ArchiveVector(text,values))).handleErrorWith(_ => IO.raiseError(DomainError("unavailable","query embedding unavailable")))
    vectors.map(values => (parsed,values))
  }
  /** The plan of `ArchiveSearch` (ArchiveIndex.sourceSearch): the expression parsed, and the vectors that its route
    * asks for (ArchiveClauses.route). A request that is answered by clauses: its cursor is one of the ranking of
    * such a search (ArchiveIndex.searchRanking), and each distinct clause's text is embedded once; a negated text
    * is no clause's text and is not embedded. Any other request: the list's plan ([[archivePlan]]). A cursor is
    * refused before anything is embedded. */
  private def searchPlan(reader: String,q: ArchiveQuery): IO[(ParsedArchiveExpression,List[ArchiveVector])] = IO.defer {
    val parsed=ArchiveExpression.parse(q.expression)
    ArchiveClauses.route(q,parsed) match {
      case ClauseRoute.Statements => archivePlan(reader,q)
      case ClauseRoute.Clauses(clauses) =>
        ArchivePaging.decode(q,reader,true,archiveIndex.searchRanking)
        clauses.map(_.text).distinct.traverse(text => embedder.query(reader,text).map(values => ArchiveVector(text,values))).handleErrorWith(_ => IO.raiseError(DomainError("unavailable","query embedding unavailable")))
          .map(values => (parsed,values))
    }
  }
  private def query(access: ReadAccess,q: SearchQuery,scope: SessionScope): IO[SearchResult] = IO.defer {
    SearchPolicy.validateQuery(q,false)
    access.identity.flatMap { identity =>
      // The two refusals of the embedding identity's guard are a leg that cannot be completed: the hold has a code of its
      // own, by its type, and an answer refused for its stamp is `unavailable`. Every other failure of a query embedding
      // leaves as it is.
      val vector = if(q.mode==SearchMode.Lexical) IO.pure(None) else embedder.query(identity.user.id,q.query).map(Some(_))
        .adaptError {
          case _: EmbeddingHeld => DomainError("embedding-held",Application.embeddingHeld)
          case DomainError("model-identity",_) => DomainError("unavailable",Application.embeddingStampRefused)
        }
      vector.flatMap(v => access.blocking(i => searchIndex.search(i.user.id,q,scope,v,access.budget)))
    }
  }
}
object Application {
  /** What Search answers, with the code `embedding-held`, when the embedding of its query is refused by the hold
    * ([[EmbeddingHeld]]: the embedding service reports another manifest than the bound one, and nothing was sent). The
    * server answers no other mode than the one asked; a client may ask again for the lexical one. Archive search
    * answers every failed query embedding `unavailable`. */
  val embeddingHeld = "semantic and hybrid search are held: the embedding service reports another model than the index was built with; word search is not affected"
  /** What Search answers, `unavailable`, when the answer to the embedding of its query is refused for its stamp
    * (`model-identity` that is no hold): it says what was observed of that answer and nothing of what the service
    * reports. */
  val embeddingStampRefused = "semantic and hybrid search failed: an answer of the embedding service does not carry the stamp of the model the index was built with; word search is not affected"
  /** What a semantic or hybrid Search and an archive search with a text operand in such a mode answer, with the code
    * `embedding-change`, while a session that the reader may read waits to be embedded again as it stands after a
    * change of the embedding model ([[SearchIndex.embeddingProgress]]: `pending` above 0). The two numbers are the
    * progress: of the reader's embedded and pending sessions, `embedded` are done; a waiting session is in neither.
    * The server answers no other mode than the one asked; a client may ask again for the lexical one. */
  def embeddingChange(embedded: Long,pending: Long): String =
    s"semantic and hybrid search are refused while the archive is embedded again after a change of the embedding model: $embedded of ${embedded+pending} sessions that you can read are embedded; word search is not affected"
}
