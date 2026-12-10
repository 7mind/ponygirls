package manure

import cats.effect.{IO,Resource}
import cats.syntax.all.*
import ponygirls.retrieval.*
import scala.concurrent.duration.FiniteDuration
import manure.{api => wire}
import io.circe.Json

/** All live managers share the same search audience. Visibility remains a filter
  * attribute, not an ACL; producer indexing eligibility is independent of both.
  * Publication and delivery use one namespaced audience principal rather than
  * enumerating the configured user list.
  */
private[manure] final class ManagementSearchPrincipal private (val value: String)
private[manure] object ManagementSearchPrincipal:
  val all: ManagementSearchPrincipal =
    new ManagementSearchPrincipal(SecretCodec.sha256(Exact.utf8("manure-management-search-principal-v2\u0000all")))

/** The search side of the store that holds the artifacts, as queries, the indexing worker and start-up use it: a port
  * beside [[Metadata]], over the same data. The index is written where the artifacts are written: [[MetadataTxn.put]]
  * and [[MetadataTxn.delete]] project an artifact in the unit of work that changes it, so nothing here changes an
  * artifact and no caller keeps the two in step.
  *
  * A unit of work of this port is atomic: what it writes becomes visible to other units of work together, or not at
  * all. It fails with what `body` threw, and then nothing of it exists. The store's own failures are those of
  * [[Metadata]]: after `unit-too-long`, `unit-too-large` and `conflict-with-writer` nothing of the unit exists; any
  * other failure of the store leaves the outcome unknown, the whole unit or nothing (`outcome-unknown` where the
  * store knows it could not tell). It takes no part in the mutual exclusion of metadata transactions and must not
  * rely on it: every call of a view reads committed data and the unit's own changes, and another unit of work may end
  * between two calls of one unit (a store may exclude that, none promises it).
  */
trait SearchStore:
  /** Runs `body` once as the unit of work of one query, over the accounts, the index and the snapshots of the store.
    * `body` is synchronous. Because an artifact may change between two of its calls, a query delivers a hit only
    * after [[ponygirls.retrieval.RetrievalUnit.visible]] confirmed that hit and it read the snapshot of the hit's
    * version in the same unit: a change in between then withholds the hit or refuses the query, and no hit is
    * delivered with another version's content. */
  def transaction[A](body: SearchTxn => A): IO[A]
  /** Runs `body` once as a unit of work that only reads, over a view that has no call that writes. It sees what units
    * of work that ended wrote and nothing of any other; each call answers from one state; a store may answer every
    * call of the unit from one state and need not, so a query confirms each hit as `transaction` says; where the
    * store can, the unit waits for no unit that writes. It leaves nothing behind, so after any failure it may be run
    * again. Every store says what its unit that only reads is: the port gives no body of its own. */
  def read[A](body: SearchReads => A): IO[A]
  /** The index as the indexing worker uses it: every `unit` is a unit of work of its own, atomic and isolated as
    * [[ponygirls.retrieval.RetrievalUnit]] states, and counts as background work where the store admits requests and
    * background work apart. Where the store has one capacity for its units that write, a request waits behind no
    * more of the worker than its units in progress: one step of its job and one renewal of its lease. No artifact,
    * account or snapshot changes in such a unit. */
  def indexing: RetrievalStore
  /** Offline index maintenance after schema migration and before opening. Stores without offline maintenance
    * do nothing. Work here cannot adopt a root, record a manifest or open a profile. It is separate from the
    * work-first transaction of [[RootBindingStore.initialize]] and may commit in bounded units. */
  def prepareIndex(): IO[Unit] = IO.unit
  /** Start-up of a service whose embedding service says what it serves, after the schema and before [[opening]]:
    * the adoption made last ([[ponygirls.retrieval.ManifestLedger.current]]), in one unit of work that first brings
    * what the store keeps of the index up to date as far as that needs no profile, the ledger of the adopted manifests
    * among it. It opens nothing, adopts nothing and changes no artifact. */
  def adopted(): IO[Option[AdoptedManifest]]
  /** Start-up, before [[RootBindingStore.initialize]]: what that unit of work opens the index of the artifacts
    * under. It reads and writes nothing by itself. The unit of [[RootBindingStore.initialize]] then, after its `work`
    * (the start's last check that the store is its payload root's) and atomic with it:
    *  - `None`: opens the index without a profile; it serves lexical queries only, and nothing of the ledger is read
    *    or written.
    *  - an opening: makes the start's decision durable ([[IndexOpening.record]]: `conflict` when the ledger's current
    *    adoption is no longer the one the decision was made on; an adoption is written, a kept and an unverified
    *    manifest write nothing), then opens the index under the profile of the decision's manifest and brings it up.
    *
    * So a start that is refused in that unit or before it leaves the ledger and the profiles as they were. The index
    * is not used before that unit (a fault, `IllegalStateException`), and it is opened once for the life of its
    * service: again under the same profile changes nothing, under another one is a fault. What is embedded again
    * after an adoption follows from the profile and from [[reproject]], never from the ledger. */
  def opening(opening: Option[IndexOpening]): IO[Unit]
  /** Start-up, before the service serves: recomputes from every stored artifact what the store derives from it for
    * finding it, in the order of the ids and in bounded steps, each a unit of work of its own: what the catalogue
    * matches by, where the store keeps that beside the artifact, and [[SearchProjection.backfill]] (the stored
    * snapshots, the head of the source, the owners of its publication). It changes no artifact and may be repeated;
    * a step that fails leaves the steps before it done and fails the effect. */
  def reproject(): IO[Unit]

/** What a unit of work reads of the search side of the store: the view of a unit that only reads, and the reading
  * half of [[SearchTxn]]. No call here writes. The view is synchronous and is not used after its unit.
  */
trait SearchReads:
  def accounts: AuthReads
  /** The index of the artifacts as this unit of work reads it. It is account-controlled by the indexing preferences
    * these accounts hold, as this unit of work sees them. */
  def index: RetrievalReads
  /** The snapshot of `version` of the artifact: the text `keepSnapshot` kept, or the last `replaceSnapshot` put in its
    * place. */
  def snapshot(id: String,version: String): Option[String]
  /** Every version of the artifact that has a snapshot, with it, in no particular order. */
  def snapshots(id: String): Vector[(String,String)]

/** The search side of the store inside one unit of work that may write: the accounts, the retrieval index of the
  * artifacts (one source per artifact id) and the snapshot kept for each projected version of an artifact, which is
  * what a hit of that version is delivered with. Whatever a unit of work does through this view is part of that unit
  * and takes effect with the rest of it or not at all. The view is synchronous and is not used after its unit.
  */
trait SearchTxn extends SearchReads:
  def accounts: AuthTxn
  /** The index of the artifacts in this unit of work. It is account-controlled by the indexing preferences these
    * accounts hold ([[AuthTxn.indexingPreferences]]), as this unit of work sees them. */
  def index: RetrievalUnit
  /** Keeps `metadata` as the snapshot of `version` of a stored artifact unless that version has one: the first one
    * stays. Refused for an id that names no stored artifact. A snapshot lives as long as its artifact
    * ([[MetadataTxn.delete]] removes it). */
  def keepSnapshot(id: String,version: String,metadata: String): Unit
  /** Puts `metadata` in the place of the snapshot of `version`; nothing for a version without one. */
  def replaceSnapshot(id: String,version: String,metadata: String): Unit

/** What a start opens the index under: its decision about the manifest of its embedding service, the adoption that
  * decision was made on (`saved`: what the start read before it asked the service), and the source and the time an
  * adoption is recorded with. */
final case class IndexOpening(saved: Option[AdoptedManifest],decision: Adoption,source: ManifestSource,at: java.time.Instant):
  def profile: RetrievalProfile = SearchProjection.profile(decision.manifest)
  /** What [[record]] read of the ledger in the unit that ran it last; none before. */
  private val recorded = new java.util.concurrent.atomic.AtomicReference(Option.empty[AdoptedManifest])
  /** Makes the decision durable in `ledger`, inside the unit of work that verifies the store and opens the index
    * ([[ponygirls.retrieval.Adoption.record]]). The adoption the ledger then holds as its last is read in the same
    * unit, for [[adopted]]. */
  def record(ledger: ManifestLedger): Unit =
    Adoption.record(ledger,saved,decision,source,at)
    recorded.set(ledger.current)
  /** The adoption of the decision's manifest that the server runs under, as the ledger gave it in the unit that
    * recorded the decision: the one this start made, or the one it found and kept (verified or not). Its time is the
    * ledger's, cut as the ledger cuts it, so it is the key the readings of the index are kept under
    * (`AdoptionKey.of`). Asked once that unit has ended; before, there is none to tell, and the question is a fault
    * of the caller. */
  def adopted: AdoptedManifest =
    recorded.get.getOrElse(throw new IllegalStateException("manure invariant: the start's adoption is asked before the unit that records it"))

object SearchProjection:
  // Eligibility does not change the deployed embedding profile or index format.
  private val ProfilePolicy = "manure-metadata-paths-v1"
  /** The profile of the index of a service that works under `manifest`. */
  private[manure] def profile(manifest: EmbeddingManifest): RetrievalProfile = RetrievalProfile(manifest.space,ProfilePolicy)

/** Management-only, explicitly metadata+manifest paths. No binary extraction,
  * dereferencing, HTML execution, passwords, token/grant/hash or secret fields.
  * The rules are the same on every store: the store's adapter runs `put`, `remove` and `backfill` on its own
  * [[SearchTxn]], inside the unit of work that holds the artifact.
  */
final class SearchProjection(config: Config):
  val policy = "manure-metadata-paths-v2"
  private def attribute(key: String,value: String): ProjectionAttribute = ProjectionAttribute(AttributeKey.parse(key),AttributeValue(value))
  def tagKey(tag: String): String = "tag-" + SecretCodec.sha256(Exact.utf8(tag))
  def snapshot(a: Artifact): wire.Artifact = CurrentWire.artifact(a,config.contentUrl(a.id,config.apiOrigin))
  def version(a: Artifact): String = SecretCodec.sha256(Json.arr(
    CurrentWire.encode(wire.Artifact.codecJson,snapshot(a)),
    Json.fromValues(a.manifest.map(e => Json.fromString(e.path))),
    a.expiresAtSeconds.map(v => Json.fromString(SecretCodec.hex(Exact.timestamp(v)))).getOrElse(Json.Null)).noSpaces)
  private[manure] def source(a: Artifact): SourceProjection =
    val chunks = List(InputChunk("name",a.name,ChunkProvenance("name",None,None,None))) ++ a.manifest.zipWithIndex.map { (e,i) =>
      InputChunk("path-" + i,e.path,ChunkProvenance("manifest-path",Some(e.path),None,None))
    } ++ a.tags.zipWithIndex.map { (tag,i) => InputChunk("tag-" + i,tag,ChunkProvenance("tag",None,None,None)) } ++
      a.hostname.map(value => InputChunk("hostname",value,ChunkProvenance("hostname",None,None,None))) ++
      a.projectPath.map(value => InputChunk("project-path",value,ChunkProvenance("project-path",None,None,None)))
    SourceProjection(a.id,version(a),chunks,
      Vector(attribute("visibility",a.visibility.wire),attribute("kind",a.kind.wire),attribute("createdByUser",a.createdByUser)) ++
        a.tags.map(tag => attribute(tagKey(tag),tag)) ++ a.hostname.map(attribute("hostname",_)) ++ a.projectPath.map(attribute("projectPath",_)),
      Set(ManagementSearchPrincipal.all.value),true,false,a.expiresAtSeconds.map(EpochSeconds.fromDouble),owners=Set(a.createdByUser))
  /** Projects the artifact as it is stored: a ready one becomes the head of its source under [[version]], owned by its
    * creator, and its snapshot is kept for that version; in any other state the source is hidden. */
  def put(tx: SearchTxn,a: Artifact): Unit =
    if a.state != UploadState.Ready then tx.index.remove(a.id)
    else
      val projected = source(a)
      tx.index.put(projected)
      tx.keepSnapshot(a.id,projected.version,CurrentWire.encode(wire.Artifact.codecJson,snapshot(a)).noSpaces)
  def remove(tx: SearchTxn,id: String): Unit = tx.index.remove(id)
  private[manure] def storedSnapshot(value: Json): wire.Artifact =
    val obj = value.asObject.getOrElse(throw DomainError("unavailable"))
    val metadata = Set("tags","hostname","projectPath")
    val present = obj.keys.toSet.intersect(metadata)
    Require(present.isEmpty || present == metadata,"unavailable")
    val current = if present.nonEmpty then value else Json.fromJsonObject(obj.add("tags",Json.arr()).add("hostname",Json.Null).add("projectPath",Json.Null))
    val decoded = CurrentWire.decode(wire.Artifact.codecJson,current)
    MetadataRules.validate(decoded.tags,decoded.hostname,decoded.projectPath)
    decoded
  /** Start-up's step for one artifact: brings its stored snapshots to the current form, projects it and attributes a
    * publication that has no owners yet. */
  def backfill(tx: SearchTxn,a: Artifact): Unit =
    backfillSnapshots(tx,a.id)
    put(tx,a)
    // Creator is immutable across metadata revisions. A retained semantic publication can safely use
    // the authoritative creator even when that publication is older than the current head.
    if a.state == UploadState.Ready then tx.index.backfillPublishedOwners(a.id)(_ => Set(a.createdByUser))
  private def backfillSnapshots(tx: SearchTxn,id: String): Unit =
    tx.snapshots(id).map((version,metadata) => (version,CurrentWire.parse(metadata))).foreach { (version,value) =>
      val current = CurrentWire.encode(wire.Artifact.codecJson,storedSnapshot(value))
      if current != value then tx.replaceSnapshot(id,version,current.noSpaces)
    }
  /** The artifact as a hit of `version` shows it; `search-not-ready` when that version has no snapshot. */
  def pinned(tx: SearchReads,id: String,version: String): wire.Artifact =
    tx.snapshot(id,version).map(metadata => storedSnapshot(CurrentWire.parse(metadata))).getOrElse(throw DomainError("search-not-ready"))

final class Search(store: SearchStore, root: manure.storage.RootLease, config: Config,
  auth: Auth, clock: DomainClock, projection: SearchProjection,
  embedding: Option[EmbeddingClient]):
  def modes: List[wire.SearchMode] = if embedding.nonEmpty then List(wire.SearchMode.Lexical,wire.SearchMode.Semantic,wire.SearchMode.Hybrid) else List(wire.SearchMode.Lexical)
  private def filter(key: String,value: String): AttributeFilter = AttributeFilter.Equal(AttributeKey.parse(key),AttributeValue(value))
  /** Both units of a query only read: each is run as a unit that only reads, and again as one that may write when
    * it finds the declared directory changed ([[Reconciled]]). */
  def query(identity: Identity,q: wire.SearchQuery,origin: ApiOrigin): IO[wire.SearchPage] = Reconciled.query(store) { tx =>
    Require(auth.live(tx.accounts,identity), "unauthorized")
  } *> IO {
    Require(q.query.nonEmpty && q.query.length <= 4096 && q.limit > 0 && q.limit <= config.limits.maxListLimit && q.cursor.isEmpty, "bad-envelope")
    MetadataRules.validate(q.filter.tags,q.filter.hostname,q.filter.projectPath)
    val mode = q.mode match
      case wire.SearchMode.Lexical => RetrievalMode.Lexical
      case wire.SearchMode.Semantic => RetrievalMode.Semantic
      case wire.SearchMode.Hybrid => RetrievalMode.Hybrid
    if mode != RetrievalMode.Lexical && embedding.isEmpty then throw RetrievalError.unavailable(UnavailableReason.NotConfigured)
    val filters = q.filter.visibility.map(v => filter("visibility",CurrentWire.visibility(v).wire)).toVector ++
      q.filter.kind.map(k => filter("kind",CurrentWire.kind(k).wire)).toVector ++ q.filter.createdByUser.map(u => filter("createdByUser",u)).toVector ++
      q.filter.tags.map(tag => filter(projection.tagKey(tag),tag)) ++ q.filter.hostname.map(filter("hostname",_)) ++ q.filter.projectPath.map(filter("projectPath",_))
    (mode,filters)
  }.flatMap { (mode,filters) =>
    QueryVector(embedding,mode,q.query).flatMap { values => Reconciled.query(store) { tx => root.run {
      Require(auth.live(tx.accounts,identity), "unauthorized")
      val query = RetrievalQuery(Principals.one(ManagementSearchPrincipal.all.value),q.query,mode,filters,false,0,q.limit,EpochSeconds.fromDouble(clock.now))
      val page = tx.index.search(query,values)
      val hits = page.hits.flatMap { hit =>
        // Reauthorize the exact head/publication before returning its pinned metadata.
        if !auth.live(tx.accounts,identity) || !tx.index.visible(query.copy(now=EpochSeconds.fromDouble(clock.now)),hit) then None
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
    }}}
  }.handleErrorWith {
    // Only the closed reason crosses the boundary; provider codes/text never do.
    case error: RetrievalError => IO.raiseError(DomainError("search-unavailable",error.reason))
    case error => IO.raiseError(error)
  }

/** The embedding service of a server for the server's life, and what the server's start makes of it: the manifest the
  * index is opened under, and the binding that the one client of queries and of the indexing worker comes from.
  *
  * `service` is the embedding service the configuration names ([[SearchEmbedding.service]]) and `settings` its block;
  * without either the server is lexical only: a configuration without the block, and a command that asks nothing of an
  * embedding service (`migrate`).
  *
  * A start calls [[decide]] after the schema is brought up and [[bind]] when everything else of it is done. Between
  * the two the start's unit of the payload root records the decision and opens the index, and everything stored is
  * projected again, which is what queues the work when the profile changed. [[client]] is handed on before that (the
  * services are wired before the start runs): a call of it before the start bound the service is a fault
  * (`IllegalStateException`).
  *
  * No embedding call of a server passes another client than the one [[bind]] makes, and that client is given the
  * recorder of the server's measurements: what the recorder is told is every call ([[measured]]).
  */
final class SearchEmbedding(service: Option[EmbeddingService],settings: Option[EmbeddingSettings]):
  private val configured = for
    embedding <- service
    block <- settings
  yield (embedding,block)
  private val bound = new java.util.concurrent.atomic.AtomicReference(Option.empty[(MeasuredEmbedding,EmbeddingClient)])
  /** What the start bound; asked before that, a fault. */
  private def started: (MeasuredEmbedding,EmbeddingClient) =
    bound.get.getOrElse(throw new IllegalStateException("manure invariant: embedding is used before the start bound its service"))
  /** The bound service's client at each call: what [[client]] hands on before the start bound the service. */
  private object Serving extends EmbeddingClient:
    private def serving: IO[EmbeddingClient] = IO(started._2)
    def documents(text: List[String]): IO[List[List[Double]]] = serving.flatMap(_.documents(text))
    override def documents(text: List[String],admit: IO[Unit]): IO[List[List[Double]]] = serving.flatMap(_.documents(text,admit))
    def query(text: String): IO[List[Double]] = serving.flatMap(_.query(text))
  /** The binding of the service to the manifest the index is opened under, from the end of the start on: its manifest,
    * its source and its state are what a status view reads. None before that, and for a server without an embedding
    * service. */
  def binding: Option[BoundEmbedding] = bound.get.map(_._1.binding)
  /** The embedding as the server's measurements take it, from the end of the start on: the binding, the adoption of
    * its manifest as the ledger gave it to the start, and the recording its one client was made with
    * ([[MeasuredEmbedding]]). None for a server without an embedding service; for a server with one, asked before
    * its start bound the service, a fault (`IllegalStateException`): such a server is never taken for a lexical-only
    * one. */
  def measured: Option[MeasuredEmbedding] = configured.map(_ => started._1)
  /** The client of queries and of the indexing worker, with the admission bounds of the block; None for a server
    * without an embedding service. Its calls are the binding's ([[ponygirls.retrieval.BoundEmbedding.client]]): they
    * give no vector of another manifest than the bound one, and fail `model-identity` while the service reports
    * another. */
  val client: Option[EmbeddingClient] = configured.map(_ => Serving)
  /** A start's decision about the manifest, told to the store as what its index is opened under
    * ([[SearchStore.opening]]). Nothing is written here: the decision is made durable, and the index opened, by the
    * start's unit of the payload root ([[RootBindingStore.initialize]]), after that unit made sure that the store is
    * this root's, so that a start which is refused there or before leaves the ledger as it was.
    *
    * With a service: the adoption made last is read ([[SearchStore.adopted]]); the service is asked what it serves
    * with no unit of work open, bounded by its own deadline (a declared one answers without a call);
    * [[ponygirls.retrieval.Adoption.decide]] makes of the two a manifest that is kept, adopted or, when the service
    * could not be asked, the saved one unverified. Every failure of the question is given to that decision as its
    * code, an answer that is no valid manifest among them; `config` (a configuration that cannot be used, such as a
    * credential that cannot be read) fails the start itself. With nothing saved and no answer the start fails
    * `model-identity-unknown`. The opening carries the adoption that was read, the service's source and the time of
    * [[SearchEmbedding.clock]]: the unit that records it refuses `conflict` when another start adopted meanwhile.
    *
    * Without a service nothing is asked or read: the index is opened without a profile, and the answer is None. */
  def decide(store: SearchStore): IO[Option[IndexOpening]] = configured match
    case None => store.opening(None).as(None)
    case Some((embedding,_)) =>
      val answered: IO[Either[String,EmbeddingManifest]] = embedding.current.attempt.flatMap {
        case Right(manifest) => IO.pure(Right(manifest))
        case Left(error: RetrievalError) if error.code != SearchEmbedding.Unusable => IO.pure(Left(error.code))
        case Left(error) => IO.raiseError(error)
      }
      for
        saved <- store.adopted()
        answer <- answered
        decision <- IO(Adoption.decide(saved,answer))
        at <- SearchEmbedding.clock
        opening = IndexOpening(saved,decision,embedding.source,at)
        _ <- store.opening(Some(opening))
      yield Some(opening)
  /** Binds the service to the manifest of `opening`'s decision ([[decide]]'s answer, once the start's unit recorded
    * it) for the life of the resource: [[binding]], [[measured]] and the calls of [[client]] are of this binding from
    * here on. The server's recorder and writer id are drawn here, before the one client exists, and the client is
    * made with the recorder: it is told the marks of every call, a call the binding holds among them
    * (`EmbeddingTelemetry`). Nothing for a server without an embedding service; an opening without a service, or a
    * service without an opening, is a fault. */
  def bind(opening: Option[IndexOpening]): Resource[IO,Unit] = (configured,opening) match
    case (None,None) => Resource.unit
    case (Some((embedding,block)),Some(opened)) =>
      Resource.eval(ModelsRecording.draw).flatMap { recording =>
        embedding.bind(opened.decision.manifest,opened.decision.verified)
          .evalMap(binding => binding.client(block.maxConcurrent,block.maxQueued,recording.recorder.embedding).map(serving => (new MeasuredEmbedding(binding,opened.adopted,recording),serving)))
          .flatMap(made => Resource.make(IO(bound.set(Some(made))))(_ => IO(bound.set(None))))
      }
    case _ => Resource.raiseError[IO,Unit,Throwable](new IllegalStateException("manure invariant: a start's decision about the manifest and its embedding service do not go together"))
object SearchEmbedding:
  /** How often a binding of a reported identity asks its service what it serves, and how long one such question may
    * take. */
  final case class Watch(interval: FiniteDuration,deadline: FiniteDuration)
  object Watch:
    val production: Watch = Watch(HttpEmbeddingService.WatchInterval,HttpEmbeddingService.ManifestDeadline)
  /** The clock of an adoption's time and of a binding's states. */
  val clock: IO[java.time.Instant] = IO.realTimeInstant
  /** The code of a failure of the service's answer that fails a start itself: the configuration cannot be used. */
  private val Unusable = "config"
  /** What a start says after an adoption that replaced another manifest: the consequence for the index, which the
    * shared line of the adoption leaves to the service. The start does not know how many sources that is: the
    * projection that queues them counts nothing. */
  val EmbeddedAgain = "embedding manifest replaced: what the index holds under the earlier embedding space is embedded again"
  /** What a start says of its decision once its unit of the payload root kept it: one line of the decision
    * ([[ponygirls.retrieval.ManifestEvent]]) and, after an adoption that replaced another manifest,
    * [[EmbeddedAgain]]. */
  def lines(decision: Adoption): List[String] = decision match
    case Adoption.Kept(manifest) => List(ManifestEvent.Kept(manifest.id).line)
    case Adoption.Adopted(manifest,replaced) => ManifestEvent.Adopted(replaced.map(_.id),manifest).line :: replaced.toList.map(_ => EmbeddedAgain)
    case Adoption.Unverified(manifest,code) => List(ManifestEvent.Unverified(manifest.id,code).line)
  /** The embedding service `settings` names, of the kind its identity is: a declared one, or a reported one whose
    * bindings ask it every `watch.interval` and tell `events` each transition of their state. `config` for a block
    * the service refuses (a manifest URL of another origin than the operation's): nothing is bound then. */
  def service(settings: EmbeddingSettings,watch: Watch,events: ManifestEvent => IO[Unit]): Resource[IO,EmbeddingService] = settings.identity match
    case EmbeddingIdentity.Declared(space) => HttpEmbeddingService.declared(settings.transport.endpoint(space))
    case EmbeddingIdentity.Reported(manifestUrl) => HttpEmbeddingService.reported(settings.transport,manifestUrl,watch.interval,watch.deadline,events,clock)

/** Explicit durable indexing worker. It never runs on writes/serving, calls the
  * model outside units of work and commits each accepted batch under the source/run/
  * profile/fence checks of the index (`index` is [[SearchStore.indexing]]).
  */
final class SearchWorker(index: RetrievalStore,client: Option[EmbeddingClient],settings: Option[EmbeddingSettings],clock: IO[java.time.Instant]):
  def this(index: RetrievalStore,client: Option[EmbeddingClient],settings: Option[EmbeddingSettings]) =
    this(index,client,settings,IO.realTimeInstant)
  private val worker = for
    model <- client
    config <- settings
  yield new IndexingWorker(index,model,config.batchSize,config.leaseSeconds,config.pollInterval,clock,
    event => IO(System.err.println("manure " + event.line)))
  def once(): IO[Boolean] = worker.fold(IO.pure(false))(_.once)
  def run: IO[Nothing] = worker.fold(IO.never)(_.run)
