package chronicle

import cats.effect.{IO,Resource}
import cats.syntax.all.*
import java.sql.Connection
import java.time.OffsetDateTime
import ponygirls.retrieval.{AdoptedManifest,Adoption,EmbeddingGuard,EmbeddingManifest,EmbeddingService,EmbeddingTransport,HttpEmbeddingService,IdentityState,ManifestEvent,ManifestSource,RetrievalError}
import ponygirls.retrieval.postgres.PostgresManifestLedger
import ponygirls.runtime.{BlockingJdbcDatabase,JdbcConfig,JdbcLimits,JdbcPoolSizing}
import scala.concurrent.duration.*

/** What a start of the archive is told of the embedding identity its process is built under. `manifest`: the
  * identity; the configuration the process is built from has its space ([[ConfigFile.resolved]]). `source`: how the
  * process came by it. `answer`: what its embedding service answered when the process asked it before this start, or
  * the fixed code of why it could not be asked (the second argument of `Adoption.decide`); a declared identity
  * answers itself. */
final case class EmbeddingResolution(manifest: EmbeddingManifest,source: ManifestSource,answer: Either[String,EmbeddingManifest])
object EmbeddingResolution {
  /** The identity `config` states, for a configuration whose identity nothing reports: the manifest of its embedding
    * space without details, declared, answering itself. */
  def declared(config: Config): EmbeddingResolution = {
    val manifest=EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding),None)
    EmbeddingResolution(manifest,ManifestSource.Declared,Right(manifest))
  }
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
  /** The code of a start that fails because another process's start adopted another manifest after this process read
    * the ledger, and this process could not ask its service ([[settle]]). The start is made again. */
  val overtaken = "embedding-manifest-adopted-meanwhile"
  private val ledger=new PostgresManifestLedger(table,namespace)
  /** What `work` raises of the shared ledger's and the decision's refusals, as this server's error of the same code
    * (their details are fixed texts). */
  private[chronicle] def translated[A](work: => A): A = try work catch { case error: RetrievalError => throw DomainError(error.code,error.detail) }
  /** The adoption saved last, in the caller's transaction: none before the first, and none in a database that has no
    * ledger table yet (no start of this release applied migration 037). Takes no lock. A row that the ledger did not
    * write fails the read (`IllegalStateException`), and with it the start, until it is corrected by hand. */
  def saved(c: Connection): Option[AdoptedManifest] =
    if(Sql.one(c,"SELECT to_regclass(?) IS NOT NULL",table)(_.getBoolean(1)).contains(true)) translated(ledger.on(c).current) else None
  /** [[saved]] before the process has a pool: one transaction on a pool of its own, which opens one connection and is
    * closed with it. It is not the process's service pool, so the pool of the graph, opened later, is the process's
    * only one. A failure of the database leaves as a StorageFailure, as from every unit of the PostgreSQL adapters. */
  def saved(jdbc: JdbcConfig,limits: JdbcLimits): Option[AdoptedManifest] = {
    val runtime=new BlockingJdbcDatabase(jdbc,JdbcPoolSizing.compatible(limits),Database.controlConnections)
    try PostgresFailures.boundary(runtime.transaction(saved)) finally runtime.close()
  }
  /** What a start settled with the ledger: its decision, and after an adoption the owners whose target is a profile of
    * another embedding space than the adopted manifest's. */
  final case class Settled(decision: Adoption,strandedOwners: Int) {
    /** The lines of the start's log: the decision's (`ManifestEvent`), and after an adoption that leaves owners on a
      * profile of another embedding space, what that means for them. */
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
  /** The ledger's part of a start's first transaction, under the start lock, before the profile of `resolution`'s
    * manifest is registered. The start decides again here, from the adoption the ledger holds now and the answer the
    * process got from its service before it was built (`Adoption.decide`): the ledger cannot change between this
    * decision and its record, because every writer of the ledger is a start and holds the start lock.
    *
    *  - The decision names the manifest the process is built under (always, when the service answered: its answer is
    *    that manifest; and when it could not be asked while nothing else was adopted since the process read the
    *    ledger). An adoption is written (the ledger's `adopt`, at the database's clock); a kept and an unverified
    *    manifest write nothing. A start that finds another manifest current than the one its process read, because
    *    another process adopted meanwhile, so adopts its own after it or keeps the one both report, and its line says
    *    which manifest it replaced.
    *  - The decision names another manifest: the service could not be asked, the process is built under the manifest
    *    it read, and another process's start adopted another one meanwhile. The index is not opened under a manifest
    *    that the ledger does not name: the start fails, [[overtaken]], and nothing of it exists. The start made again
    *    reads the ledger anew. */
  def settle(c: Connection,resolution: EmbeddingResolution): Adoption = translated {
    val view=ledger.on(c)
    val decision=Adoption.decide(view.current,resolution.answer)
    Check(decision.manifest.id==resolution.manifest.id,overtaken,"another start adopted another embedding manifest after this process read the ledger, and its embedding service could not be asked")
    decision match {
      case Adoption.Adopted(manifest,_) =>
        view.adopt(manifest,resolution.source,Sql.one(c,"SELECT clock_timestamp()")(_.getObject(1,classOf[OffsetDateTime]).toInstant).get); ()
      case _ => ()
    }
    decision
  }
  /** The owners whose target is a profile of another embedding space than `manifest`'s, read once the start has given
    * every user a target: after this start they are as owners are after a start with a changed `embedding` block. */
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
    * lasts no embedding request is sent and the indexing lanes claim nothing ([[Embedder.onHold]]). A service that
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
  /** The identity of a configuration whose identity nothing reports ([[EmbeddingResolution.declared]]): nothing is
    * asked and no answer is checked. */
  def declared(config: Config,told: String => Unit): EmbeddingIdentity =
    new EmbeddingIdentity(EmbeddingResolution.declared(config),EmbeddingGuard.none,IO.pure(IdentityState.Declared),told)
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
    * saved last ([[EmbeddingLedger.saved]]); then, with no transaction open, asks `service` what it serves, bounded by
    * the watch's deadline; decides (`Adoption.decide`: the reported manifest, or the saved one while the service
    * cannot be asked; with neither, `model-identity-unknown`); and gives the configuration under the decided manifest
    * ([[ConfigFile.resolved]]). It writes nothing: the archive's start records the adoption
    * ([[EmbeddingLedger.settle]]). */
  def resolve(file: ConfigFile,service: EmbeddingService): IO[Resolved] = for {
    saved <- IO.blocking(EmbeddingLedger.saved(file.jdbcConfig,file.databaseLimits))
    answer <- asked(service)
    adoption <- IO(EmbeddingLedger.translated(Adoption.decide(saved,answer)))
    config <- IO(file.resolved(adoption.manifest))
  } yield Resolved(config,EmbeddingResolution(adoption.manifest,ManifestSource.Reported,answer),adoption.verified)
  /** Binds `service` to the resolved manifest for the life of the resource (`EmbeddingService.bind`: the binding
    * watches its service and never rebinds). */
  def bound(resolved: Resolved,service: EmbeddingService,told: String => Unit): Resource[IO,EmbeddingIdentity] =
    service.bind(resolved.resolution.manifest,resolved.verified).adaptError(failure).map(binding => new EmbeddingIdentity(resolved.resolution,binding.guard,binding.state,told))
}
