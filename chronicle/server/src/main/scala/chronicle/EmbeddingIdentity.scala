package chronicle

import cats.effect.{IO,Resource}
import cats.syntax.all.*
import java.sql.{Connection,SQLException}
import java.time.OffsetDateTime
import ponygirls.retrieval.{AdoptedManifest,Adoption,EmbeddingGuard,EmbeddingManifest,EmbeddingService,EmbeddingTransport,HttpEmbeddingService,IdentityState,ManifestEvent,ManifestSource,RetrievalError}
import ponygirls.retrieval.postgres.PostgresManifestLedger
import ponygirls.runtime.{DatabaseWait,JdbcFailure,JdbcLimits}
import scala.concurrent.duration.*

/** What a start of the archive is told of the embedding identity its process is built under. `saved`: the adoption
  * the process read from the ledger before it was built (none: an empty ledger, or a database that has no ledger
  * table yet). `decision`: what the process made of it and of what its embedding service answered
  * (`Adoption.decide`). `source`: how the process came by the decided manifest. The identity is the decision's
  * manifest; the configuration the process is built from has its space ([[ConfigFile.resolved]]). */
final case class EmbeddingResolution(saved: Option[AdoptedManifest],decision: Adoption,source: ManifestSource) {
  def manifest: EmbeddingManifest = decision.manifest
}
object EmbeddingResolution {
  /** The resolution of a configuration whose identity nothing reports, decided on the adoption `saved`: the identity
    * is the manifest of the configuration's embedding space, without details, and answers itself, so it is kept when
    * it is the saved one and adopted otherwise. */
  def declared(config: Config,saved: Option[AdoptedManifest]): EmbeddingResolution =
    EmbeddingResolution(saved,Adoption.decide(saved,Right(EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding),None))),ManifestSource.Declared)
}

/** Chronicle's ledger of adopted manifests: the shared ledger on PostgreSQL (`PostgresManifestLedger`) in a table of
  * Chronicle's own schema, `ch_embedding_manifests` (migration 037), under one namespace, an archive being one index.
  * It is a record of what the archive's index was opened under, start by start; what an owner's passages are embedded
  * with follows from the profile the owner targets, never from this ledger.
  *
  * Its lock is the shared ledger's advisory lock of two keys, which is in another key space of PostgreSQL than
  * Chronicle's locks of one key (the start lock 71393721 among them). A start takes the start lock first. */
object EmbeddingLedger {
  val table = "ch_embedding_manifests"
  val namespace = "chronicle"
  private val ledger=new PostgresManifestLedger(table,namespace)
  /** What `work` raises of the shared ledger's and the decision's refusals, as this server's error of the same code
    * (their details are fixed texts). */
  private[chronicle] def translated[A](work: => A): A = try work catch { case error: RetrievalError => throw DomainError(error.code,error.detail) }
  /** The adoption saved last, in the caller's transaction: none before the first, and none where no start of this
    * release applied migration 037 yet. The ledger is looked for in the schema where a start makes its relations (the
    * first of the connection's search path, as `CREATE TABLE IF NOT EXISTS` looks), not along the path: a table of
    * the name in a later schema is another archive's, and the start will make and read its own. The schema is found by
    * its name as `current_schema()` gives it: a cast of that name to a namespace would read it as SQL text and fold
    * it, and miss a schema whose name needs quoting. Takes no lock. A row that the ledger did not write fails the
    * read (`IllegalStateException`), and with it the start, until it is corrected by hand. */
  def saved(c: Connection): Option[AdoptedManifest] =
    if(Sql.one(c,"SELECT EXISTS(SELECT 1 FROM pg_class r JOIN pg_namespace n ON n.oid=r.relnamespace WHERE r.relname=? AND n.nspname=current_schema())",table)(_.getBoolean(1)).contains(true)) translated(ledger.on(c).current) else None
  /** [[saved]] before the process has a pool, on `connection`: the one on which the start's wait for the database was
    * answered (`DatabaseWait.connection`), so that the read opens no pool and no session of its own. The connection is
    * the caller's, which closes it whatever the read's outcome: nothing here closes it or rolls back on it, and a read
    * that failed is not made again.
    *
    * The read is bounded as a unit of the pool is. First the session is bounded as the pool's reset bounds one
    * (`DatabaseWait.reset`): the reset's statement tightens its statement, lock and idle-in-transaction timeouts to
    * the three bounds of `limits`, none above what the role or the database gives the session, and that statement
    * has the reset's own cap, at which the connection is aborted whatever it waits for. Then one transaction, which
    * changes nothing, every read of an answer under the configured socket timeout: [[saved]] and its COMMIT.
    *
    * A failure of the database leaves as a StorageFailure, as from every unit of the PostgreSQL adapters, of the
    * class and with the SQLSTATE that the read on a pool of its own had: a statement of the bounding that fails, is
    * cut at its cap or loses its session, as the acquisition whose resets failed (`connection-unavailable`); the
    * driver's failure of a statement of the transaction or of its COMMIT, as a failed statement of a unit
    * (`database-unavailable`). A row that the ledger did not write fails the read as it fails [[saved]]. */
  def saved(connection: Connection,limits: JdbcLimits): Option[AdoptedManifest] = PostgresFailures.boundary {
    DatabaseWait.reset(connection,limits)
    try {
      connection.setAutoCommit(false)
      val found=saved(connection)
      connection.commit()
      found
    } catch { case error: SQLException => throw JdbcFailure("database-unavailable",Option(error.getSQLState).filter(_.matches("[A-Z0-9]{5}"))) }
  }
  /** What a start settled with the ledger: the decision it recorded, and after an adoption the owners whose target is
    * a profile of another embedding space than the adopted manifest's once the start has retargeted
    * ([[EmbeddingSpaceChange.retarget]]): those of another policy or descriptor than the deployment's profile, and
    * those whose target is not a registered profile. */
  final case class Settled(decision: Adoption,strandedOwners: Int) {
    /** The lines of the start's log: the decision's (`ManifestEvent`), and after an adoption that leaves owners on a
      * profile of another embedding space, what that means for them. The start's line of the retargeting itself is
      * [[EmbeddingSpaceChange.Record.line]]. */
    def lines: List[String] = {
      val event=decision match {
        case Adoption.Kept(manifest) => ManifestEvent.Kept(manifest.id)
        case Adoption.Adopted(manifest,replaced) => ManifestEvent.Adopted(replaced.map(_.id),manifest)
        case Adoption.Unverified(manifest,code) => ManifestEvent.Unverified(manifest.id,code)
      }
      event.line::Option.when(strandedOwners>0)(Settled.strandedLine(strandedOwners)).toList
    }
  }
  object Settled {
    def strandedLine(owners: Int): String =
      s"embedding manifest adopted: owners whose target profile is of another embedding space keep their earlier profile until they rebuild their archive index owners=$owners"
  }
  /** The ledger's part of a start's first transaction, under the start lock and before the profile of the decided
    * manifest is registered: the decision made durable (`Adoption.record`). The ledger must still hold the adoption
    * the decision was made on, `resolution.saved`: when another process's start adopted since this process read the
    * ledger, the start fails, `conflict`, and nothing of it exists; the start made again reads the ledger anew and
    * decides on what it finds. Every writer of the ledger is a start and holds the start lock, so the comparison is
    * exact, in a transaction that reads the ledger as it is once the lock was given: READ COMMITTED, the level a
    * start sets its first transaction to (PostgresLifecycle.start). A connection of another level, which a caller
    * that does not go through the start could bring, is refused before anything is read, `internal`
    * ([[readCommitted]]): its snapshot could be older than its lock. Then an adoption is written, at the database's
    * clock; a kept and an unverified manifest write nothing. */
  def record(c: Connection,resolution: EmbeddingResolution): Unit = {
    Check(c.getTransactionIsolation==Connection.TRANSACTION_READ_COMMITTED,"internal",readCommitted)
    translated(Adoption.record(ledger.on(c),resolution.saved,resolution.decision,resolution.source,Sql.one(c,"SELECT clock_timestamp()")(_.getObject(1,classOf[OffsetDateTime]).toInstant).get))
  }
  val readCommitted = "the ledger of embedding manifests is recorded in a read-committed transaction"
  /** The adoption that a start is bound under, read in the start's first transaction once [[record]] has succeeded:
    * the ledger's current one, which is the adoption the start made, or the saved one it kept, verified or not, and
    * is of the resolution's manifest. Under the start lock no other start has adopted since `record` compared; once
    * that transaction has ended, the ledger's current adoption can be another process's. `internal` where the ledger
    * holds no adoption or one of another manifest: `record` did not run before in this transaction. */
  def bound(c: Connection,resolution: EmbeddingResolution): AdoptedManifest =
    translated(ledger.on(c).current).filter(_.manifest.id==resolution.manifest.id).getOrElse(throw DomainError("internal","the ledger's current adoption is not of the manifest that the start recorded"))
  /** The adoptions, the last one first, at most `limit`, in the caller's transaction (`ManifestLedger.history`). */
  def history(c: Connection,limit: Int): List[AdoptedManifest] = translated(ledger.on(c).history(limit))
  /** The owners whose target is a profile of another embedding space than `manifest`'s, or no registered profile,
    * read once the start has given every user a target and has retargeted: the owners that the retargeting does not
    * move, whose sessions are embedded again only by their own rebuild. */
  def stranded(c: Connection,manifest: EmbeddingManifest): Int =
    Sql.one(c,"SELECT count(*) FROM ch_owner_targets t LEFT JOIN ch_index_profiles p ON p.profile=t.profile WHERE p.embedding_space IS DISTINCT FROM ?",manifest.id)(_.getInt(1)).get
}

/** The embedding identity of a process that serves: resolved before anything was built from it, and for a reported
  * identity bound to the embedding service for the life of the process.
  *
  * `resolution`: what the start of the archive is told. `guard`: the two checks every embedding request of this
  * process passes (`EmbeddingGuard`; [[OpenAIEmbedder]]): for a reported identity the binding's, for a declared one
  * none. `state`: what the binding knows of its service now (`Declared` throughout for a declared identity). `told`
  * receives the lines of what the archive's start settled with the ledger ([[EmbeddingLedger.Settled.lines]]), once
  * that start has succeeded; `Main` logs them among the start's lines. */
final class EmbeddingIdentity(val resolution: EmbeddingResolution,val guard: EmbeddingGuard,val state: IO[IdentityState],val told: String => Unit) {
  def manifest: EmbeddingManifest = resolution.manifest
  def source: ManifestSource = resolution.source
  /** The hold: the embedding service reports another manifest than the bound one (`IdentityState.Changed`). While it
    * lasts no embedding request is sent and the indexing lanes begin no claim ([[Embedder.onHold]]). A service that
    * cannot be asked (`Unverified`) is no hold. */
  def held: IO[Boolean] = state.map {
    case _: IdentityState.Changed => true
    case _ => false
  }
}
object EmbeddingIdentity {
  /** How a reported identity's binding watches its service: the interval between two questions and the deadline of
    * one. A process passes [[Watch.production]]. */
  final case class Watch(interval: FiniteDuration,manifestDeadline: FiniteDuration)
  object Watch {
    val production: Watch = Watch(HttpEmbeddingService.WatchInterval,HttpEmbeddingService.ManifestDeadline)
  }
  /** The identity of a process whose configuration declares it ([[EmbeddingResolution.declared]]): nothing is asked
    * of the embedding service and no answer is checked. */
  def declared(resolution: EmbeddingResolution,told: String => Unit): EmbeddingIdentity =
    new EmbeddingIdentity(resolution,EmbeddingGuard.none,IO.pure(IdentityState.Declared),told)
  /** How the shared embedding service reaches Chronicle's embedding operation: the block's access, and the bounds of
    * the requests [[OpenAIEmbedder]] makes. */
  def transport(access: EmbeddingAccess): EmbeddingTransport =
    EmbeddingTransport(access.endpoint,access.credentialFile,access.timeoutSeconds.seconds,access.maxResponseBytes,OpenAIEmbedder.maxBatch,OpenAIEmbedder.maxInputBytes,OpenAIEmbedder.maxRequestBytes)
  /** The embedding service of a reported block, for the life of the resource. Its acquisition refuses, `config`, a
    * transport outside its bounds and a manifest URL that is no full HTTP URL of the embedding operation's origin
    * (`HttpEmbeddingService.reported`), as [[ConfigFile.parse]] did where the block was read. `events` is told every
    * transition of a binding. */
  def service(block: EmbeddingBlock.Reported,watch: Watch,events: ManifestEvent => IO[Unit]): Resource[IO,EmbeddingService] =
    HttpEmbeddingService.reported(transport(block.reached),block.manifestUrl,watch.interval,watch.manifestDeadline,events,IO.realTimeInstant).adaptError(failure)
  private val failure: PartialFunction[Throwable,Throwable] = { case error: RetrievalError => DomainError(error.code,error.detail) }
  /** What `service` answers now, as `Adoption.decide` takes it: its manifest, or the code of its failure. `config`
    * (a credential that cannot be read) is no answer and no code: it fails here, as a configuration failure does. */
  def asked(service: EmbeddingService): IO[Either[String,EmbeddingManifest]] = service.current.attempt.flatMap {
    case Right(manifest) => IO.pure(Right(manifest))
    case Left(RetrievalError("config",detail,_)) => IO.raiseError(DomainError("config",detail))
    case Left(error: RetrievalError) => IO.pure(Left(error.code))
    case Left(other) => IO.raiseError(other)
  }
  /** A reported identity, resolved: the configuration under its manifest, what the archive's start is told, and
    * whether the service reported the manifest just now. */
  final case class Resolved(config: Config,resolution: EmbeddingResolution,verified: Boolean)
  /** Resolves the identity of `file`, whose block is reported, before anything is built from it: reads the adoption
    * saved last ([[EmbeddingLedger.saved]]) on `connection`, the connection on which the start's wait for the database
    * was answered, which is open for that read alone; then, with it closed, so with no transaction open and no session
    * of the database held, asks `service` what it serves, bounded by the watch's deadline; decides (`Adoption.decide`:
    * the reported manifest, or the saved one while the service cannot be asked; with neither,
    * `model-identity-unknown`); and gives the configuration under the decided manifest ([[ConfigFile.resolved]]). It
    * writes nothing: the archive's start records the decision ([[EmbeddingLedger.record]]). */
  def resolve(file: ConfigFile,connection: Resource[IO,Connection],service: EmbeddingService): IO[Resolved] = for {
    saved <- connection.use(open => IO.blocking(EmbeddingLedger.saved(open,file.databaseLimits)))
    answer <- asked(service)
    adoption <- IO(EmbeddingLedger.translated(Adoption.decide(saved,answer)))
    config <- IO(file.resolved(adoption.manifest))
  } yield Resolved(config,EmbeddingResolution(saved,adoption,ManifestSource.Reported),adoption.verified)
  /** Binds `service` to the resolved manifest for the life of the resource (`EmbeddingService.bind`: the binding
    * watches its service and never rebinds). */
  def bound(resolved: Resolved,service: EmbeddingService,told: String => Unit): Resource[IO,EmbeddingIdentity] =
    service.bind(resolved.resolution.manifest,resolved.verified).adaptError(failure).map(binding => new EmbeddingIdentity(resolved.resolution,binding.guard,binding.state,told))
}
