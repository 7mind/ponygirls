package manure

import cats.effect.IO
import cats.syntax.all.*
import ponygirls.retrieval.*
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

object SearchProjection:
  // Eligibility does not change the deployed embedding profile or index format.
  private[manure] def profile(config: Config): Option[RetrievalProfile] =
    config.embedding.map(e => RetrievalProfile(e.endpoint.space,"manure-metadata-paths-v1"))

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
  /** Projects the artifact as it is stored: a ready one becomes the head of its source under [[version]], owned by its
    * creator, and its snapshot is kept for that version; in any other state the source is hidden. */
  def put(tx: SearchTxn,a: Artifact): Unit =
    if a.state != UploadState.Ready then tx.index.remove(a.id)
    else
      val revision = version(a)
      val chunks = List(InputChunk("name",a.name,ChunkProvenance("name",None,None,None))) ++ a.manifest.zipWithIndex.map { (e,i) =>
        InputChunk("path-" + i,e.path,ChunkProvenance("manifest-path",Some(e.path),None,None))
      } ++ a.tags.zipWithIndex.map { (tag,i) => InputChunk("tag-" + i,tag,ChunkProvenance("tag",None,None,None)) } ++
        a.hostname.map(value => InputChunk("hostname",value,ChunkProvenance("hostname",None,None,None))) ++
        a.projectPath.map(value => InputChunk("project-path",value,ChunkProvenance("project-path",None,None,None)))
      val source = SourceProjection(a.id,revision,chunks,
        Vector(attribute("visibility",a.visibility.wire),attribute("kind",a.kind.wire),attribute("createdByUser",a.createdByUser)) ++
          a.tags.map(tag => attribute(tagKey(tag),tag)) ++ a.hostname.map(attribute("hostname",_)) ++ a.projectPath.map(attribute("projectPath",_)),
        Set(ManagementSearchPrincipal.all.value),true,false,a.expiresAtSeconds.map(EpochSeconds.fromDouble),owners=Set(a.createdByUser))
      tx.index.put(source)
      tx.keepSnapshot(a.id,revision,CurrentWire.encode(wire.Artifact.codecJson,snapshot(a)).noSpaces)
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

/** Explicit durable indexing worker. It never runs on writes/serving, calls the
  * model outside units of work and commits each accepted batch under the source/run/
  * profile/fence checks of the index (`index` is [[SearchStore.indexing]]).
  */
final class SearchWorker(index: RetrievalStore,client: Option[EmbeddingClient],settings: Option[EmbeddingSettings]):
  private val worker = for
    model <- client
    config <- settings
  yield new IndexingWorker(index,model,config.batchSize,config.leaseSeconds,config.pollInterval,IO.realTimeInstant,
    event => IO(System.err.println("manure " + event.line)))
  def once(): IO[Boolean] = worker.fold(IO.pure(false))(_.once)
  def run: IO[Nothing] = worker.fold(IO.never)(_.run)
