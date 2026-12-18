package manure

import izumi.functional.bio.{Applicative2,Error2,F}
import java.time.Instant
import manure.{api => wire}
import manure.storage.RootLease
import ponygirls.auth.AccountFailure
import ponygirls.retrieval.*
import ponygirls.storage.StorageFailure

type SearchIndexFailure = DomainError | RetrievalError | StorageFailure
type SearchFailure = SearchIndexFailure | AccountFailure

/** Each callback runs synchronously, once in its own unit of work. Only a read can discover a changed directory:
  * the same question in a transaction reconciles first. A refusal must abort that transaction, including its
  * reconciliation, before it is returned in the checked channel. */
trait SearchUnits[F[+_,+_]]:
  def read[A](work: SearchReads => A): F[SearchFailure | DirectoryChanged,A]
  def reconcile[A](work: SearchReads => A): F[SearchFailure,A]

/** Credential checks inside the caller's unit, including each hit's delivery check. */
trait SearchAccess:
  def live(accounts: AuthReads,identity: Identity): Boolean

/** The one bound query client. No unit of work is held across admission or the call. */
trait SearchVectors[F[+_,+_]]:
  def configured: Boolean
  def vector(mode: RetrievalMode,text: String): F[RetrievalError,Option[List[Double]]]

trait SearchHits:
  def tagKey(tag: String): String
  def policy: String
  def pinned(tx: SearchReads,id: String,version: String): wire.Artifact

trait SearchService[F[+_,+_]]:
  def modes: List[wire.SearchMode]
  def query(identity: Identity,q: wire.SearchQuery,origin: ApiOrigin): F[SearchFailure,wire.SearchPage]

object SearchService:
  private final case class Prepared(mode: RetrievalMode,filters: Vector[AttributeFilter])

  final class Impl[F[+_,+_]: Error2](units: SearchUnits[F],root: RootLease,config: Config,access: SearchAccess,
    clock: DomainClock,projection: SearchHits,vectors: SearchVectors[F]) extends SearchService[F]:
    def modes: List[wire.SearchMode] = if vectors.configured then List(wire.SearchMode.Lexical,wire.SearchMode.Semantic,wire.SearchMode.Hybrid) else List(wire.SearchMode.Lexical)

    private def reconciled[A](work: SearchReads => A): F[SearchFailure,A] =
      DirectoryRetry.read[F,SearchFailure,A](units.read(work))(units.reconcile(work))

    private def filter(key: String,value: String): AttributeFilter = AttributeFilter.Equal(AttributeKey.parse(key),AttributeValue(value))
    private def prepare(q: wire.SearchQuery): F[DomainError | RetrievalError,Prepared] = F.fromEither {
      if q.query.isEmpty || q.query.length > 4096 || q.limit <= 0 || q.limit > config.limits.maxListLimit || q.cursor.nonEmpty then Left(DomainError("bad-envelope"))
      else try
        MetadataRules.validate(q.filter.tags,q.filter.hostname,q.filter.projectPath)
        val mode = q.mode match
          case wire.SearchMode.Lexical => RetrievalMode.Lexical
          case wire.SearchMode.Semantic => RetrievalMode.Semantic
          case wire.SearchMode.Hybrid => RetrievalMode.Hybrid
        if mode != RetrievalMode.Lexical && !vectors.configured then Left(RetrievalError.unavailable(UnavailableReason.NotConfigured))
        else
          val filters = q.filter.visibility.map(v => filter("visibility",CurrentWire.visibility(v).wire)).toVector ++
            q.filter.kind.map(k => filter("kind",CurrentWire.kind(k).wire)).toVector ++ q.filter.createdByUser.map(u => filter("createdByUser",u)).toVector ++
            q.filter.tags.map(tag => filter(projection.tagKey(tag),tag)) ++ q.filter.hostname.map(filter("hostname",_)) ++ q.filter.projectPath.map(filter("projectPath",_))
          Right(Prepared(mode,filters))
      catch
        case refused: DomainError => Left(refused)
        case refused: RetrievalError => Left(refused)
    }

    /** The root's lease, the fresh credential and time of the query, and each hit's own credential, visibility
      * and version check all belong to this unit. A repeated unit reuses the vector, never a previous snapshot. */
    private def deliver(identity: Identity,q: wire.SearchQuery,origin: ApiOrigin,prepared: Prepared,values: Option[List[Double]]): F[SearchFailure,wire.SearchPage] =
      reconciled { tx => root.run {
        Require(access.live(tx.accounts,identity), "unauthorized")
        val query = RetrievalQuery(Principals.one(ManagementSearchPrincipal.all.value),q.query,prepared.mode,prepared.filters,false,0,q.limit,EpochSeconds.fromDouble(clock.now))
        val page = tx.index.search(query,values)
        val hits = page.hits.flatMap { hit =>
          if !access.live(tx.accounts,identity) || !tx.index.visible(query.copy(now=EpochSeconds.fromDouble(clock.now)),hit) then None
          else
            val a = projection.pinned(tx,hit.id,hit.version).copy(contentUrl=config.contentUrl(hit.id,origin))
            val field = hit.chunk.provenance.field match
              case "name" => wire.EvidenceField.Name
              case "manifest-path" => wire.EvidenceField.ManifestPath
              case "tag" => wire.EvidenceField.Tag
              case "hostname" => wire.EvidenceField.Hostname
              case "project-path" => wire.EvidenceField.ProjectPath
              case _ => throw DomainError("unavailable")
            Some(wire.SearchHit(a,hit.version,hit.generation,projection.policy,hit.profile,hit.embeddingSpace,
              List(wire.SearchEvidence(field,hit.chunk.provenance.pointer,hit.chunk.text,hit.score)),hit.score))
        }
        wire.SearchPage(hits,page.total,if page.countScope == CountScope.ExactMatches then wire.SearchCountScope.ExactMatches else wire.SearchCountScope.CandidateWindow,page.rankingLimit,None,page.pending)
      }}

    def query(identity: Identity,q: wire.SearchQuery,origin: ApiOrigin): F[SearchFailure,wire.SearchPage] =
      reconciled(tx => Require(access.live(tx.accounts,identity), "unauthorized")) *> (for
        prepared <- prepare(q)
        vector <- vectors.vector(prepared.mode,q.query)
        page <- deliver(identity,q,origin,prepared,vector)
      yield page).leftMap {
        // Only the closed reason crosses the boundary; provider codes/text never do.
        case error: RetrievalError => DomainError("search-unavailable",error.reason)
        case other => other
      }

/** Startup reads the last adoption in a unit of its own. Telling the store what to open writes nothing: the
  * payload root's later initialization unit records the decision atomically with the ownership check. */
trait SearchLedger[F[+_,+_]]:
  def adopted(): F[SearchIndexFailure,Option[AdoptedManifest]]
  def opening(value: Option[IndexOpening]): F[SearchIndexFailure,Unit]

trait SearchManifest[F[+_,+_]]:
  def source: ManifestSource
  def current: F[RetrievalError,EmbeddingManifest]

trait SearchAdoption[F[+_,+_]]:
  def decide(): F[SearchIndexFailure,Option[IndexOpening]]

object SearchAdoption:
  final class Impl[F[+_,+_]: Error2](ledger: SearchLedger[F],model: Option[SearchManifest[F]],now: F[Nothing,Instant]) extends SearchAdoption[F]:
    private def reported(service: SearchManifest[F]): F[RetrievalError,Either[String,EmbeddingManifest]] =
      service.current.attempt.flatMap {
        case Right(manifest) => F.pure(Right(manifest))
        // An unusable configuration is a start failure even if we could serve an earlier manifest.
        case Left(error) if error.code == "config" => F.fail(error)
        case Left(error) => F.pure(Left(error.code))
      }

    private def choose(service: SearchManifest[F]): F[SearchIndexFailure,IndexOpening] = for
      saved <- ledger.adopted()
      answer <- reported(service)
      decision <- F.fromEither {
        try Right(Adoption.decide(saved,answer)) catch case refused: RetrievalError => Left(refused)
      }
      at <- now
    yield IndexOpening(saved,decision,service.source,at)

    def decide(): F[SearchIndexFailure,Option[IndexOpening]] = model match
      case None => ledger.opening(None).as(None)
      case Some(service) => choose(service).flatMap(opening => ledger.opening(Some(opening)).as(Some(opening)))

/** The shared retrieval worker owns its claims, admission, fences, renewal, cancellation and back-off. The
  * service chooses whether to run it: a configured block alone (notably during migration) gives it no client. */
trait SearchQueue[F[+_,+_]]:
  def worker(settings: EmbeddingSettings): Option[SearchQueue.Worker[F]]
  def idle: F[Nothing,Nothing]

object SearchQueue:
  final case class Worker[F[+_,+_]](poll: F[SearchFailure,Boolean],loop: F[Nothing,Nothing])

trait SearchClaims[F[+_,+_]]:
  def once(): F[SearchFailure,Boolean]
  def run: F[Nothing,Nothing]

object SearchClaims:
  final class Impl[F[+_,+_]: Applicative2](queue: SearchQueue[F],settings: Option[EmbeddingSettings]) extends SearchClaims[F]:
    private val worker = settings.flatMap(queue.worker)
    def once(): F[SearchFailure,Boolean] = worker.fold(F.pure(false))(_.poll)
    def run: F[Nothing,Nothing] = worker.fold(queue.idle)(_.loop)
