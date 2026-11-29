package manure

import cats.effect.IO
import cats.syntax.all.*
import java.sql.Connection
import ponygirls.auth.IndexingService
import ponygirls.retrieval.*
import ponygirls.retrieval.postgres.{PostgresRetrieval,IndexingWorker,QueryVector,RetrievalTransactions,SemanticScan}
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

object SearchProjection:
  // Eligibility does not change the deployed embedding profile or index format.
  private[manure] def retrieval(config: Config): PostgresRetrieval =
    new PostgresRetrieval("manure",config.embedding.map(e => RetrievalProfile(e.endpoint.space,"manure-metadata-paths-v1")),
      IndexingService.Manure,config.indexingPolicy,SemanticScan.Adaptive(CandidatePolicy.exactScanChunks))

/** Management-only, explicitly metadata+manifest paths. No binary extraction,
  * dereferencing, HTML execution, passwords, token/grant/hash or secret fields.
  */
final class SearchProjection(config: Config, engine: PostgresRetrieval):
  val policy = "manure-metadata-paths-v2"
  private def attribute(key: String,value: String): ProjectionAttribute = ProjectionAttribute(AttributeKey.parse(key),AttributeValue(value))
  def tagKey(tag: String): String = "tag-" + SecretCodec.sha256(Exact.utf8(tag))
  def snapshot(a: Artifact): wire.Artifact = CurrentWire.artifact(a,config.contentUrl(a.id,config.apiOrigin))
  def version(a: Artifact): String = SecretCodec.sha256(Json.arr(
    CurrentWire.encode(wire.Artifact.codecJson,snapshot(a)),
    Json.fromValues(a.manifest.map(e => Json.fromString(e.path))),
    a.expiresAtSeconds.map(v => Json.fromString(SecretCodec.hex(Exact.timestamp(v)))).getOrElse(Json.Null)).noSpaces)
  def initialize(c: Connection): Unit =
    engine.initialize(c)
    Jdbc.exec(c,"CREATE TABLE IF NOT EXISTS manure.search_versions(artifact_id bytea NOT NULL REFERENCES manure.artifacts(id) ON DELETE CASCADE, version bytea NOT NULL, metadata bytea NOT NULL, PRIMARY KEY(artifact_id,version))")
  def put(c: Connection,a: Artifact): Unit =
    if a.state != UploadState.Ready then engine.remove(c,a.id)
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
      engine.put(c,source)
      Jdbc.exec(c,"INSERT INTO manure.search_versions(artifact_id,version,metadata) VALUES(?,?,?) ON CONFLICT DO NOTHING",
        Exact.utf8(a.id),Exact.utf8(revision),Exact.utf8(CurrentWire.encode(wire.Artifact.codecJson,snapshot(a)).noSpaces))
  def remove(c: Connection,id: String): Unit = engine.remove(c,id)
  private[manure] def storedSnapshot(value: Json): wire.Artifact =
    val obj = value.asObject.getOrElse(throw DomainError("unavailable"))
    val metadata = Set("tags","hostname","projectPath")
    val present = obj.keys.toSet.intersect(metadata)
    Require(present.isEmpty || present == metadata,"unavailable")
    val current = if present.nonEmpty then value else Json.fromJsonObject(obj.add("tags",Json.arr()).add("hostname",Json.Null).add("projectPath",Json.Null))
    val decoded = CurrentWire.decode(wire.Artifact.codecJson,current)
    MetadataRules.validate(decoded.tags,decoded.hostname,decoded.projectPath)
    decoded
  def backfill(c: Connection,a: Artifact): Unit =
    backfillSnapshots(c,a.id)
    put(c,a)
    // Creator is immutable across metadata revisions. A retained semantic publication can safely use
    // the authoritative creator even when that publication is older than the current head.
    if a.state == UploadState.Ready then engine.backfillPublishedOwners(c,a.id)(_ => Set(a.createdByUser))
  private def backfillSnapshots(c: Connection,id: String): Unit =
    Jdbc.rows(c,"SELECT version,metadata FROM manure.search_versions WHERE artifact_id=?",Exact.utf8(id)) { r =>
      (Exact.string(r.getBytes(1)),CurrentWire.parse(Exact.string(r.getBytes(2))))
    }.foreach { (version,value) =>
      val current = CurrentWire.encode(wire.Artifact.codecJson,storedSnapshot(value))
      if current != value then Jdbc.exec(c,"UPDATE manure.search_versions SET metadata=? WHERE artifact_id=? AND version=?",Exact.utf8(current.noSpaces),Exact.utf8(id),Exact.utf8(version))
    }
  def pinned(c: Connection,id: String,version: String): wire.Artifact =
    Jdbc.rows(c,"SELECT metadata FROM manure.search_versions WHERE artifact_id=? AND version=?",Exact.utf8(id),Exact.utf8(version)) { r =>
      storedSnapshot(CurrentWire.parse(Exact.string(r.getBytes(1))))
    }.headOption.getOrElse(throw DomainError("search-not-ready"))

final class Search(database: JdbcTransactions, root: manure.storage.RootLease, config: Config,
  auth: Auth, clock: DomainClock, engine: PostgresRetrieval, projection: SearchProjection,
  embedding: Option[EmbeddingClient]):
  def modes: List[wire.SearchMode] = if embedding.nonEmpty then List(wire.SearchMode.Lexical,wire.SearchMode.Semantic,wire.SearchMode.Hybrid) else List(wire.SearchMode.Lexical)
  private def filter(key: String,value: String): AttributeFilter = AttributeFilter.Equal(AttributeKey.parse(key),AttributeValue(value))
  def query(identity: Identity,q: wire.SearchQuery,origin: ApiOrigin): IO[wire.SearchPage] = database.transaction { c =>
    Require(auth.live(new PostgresAuthTxn(c),identity), "unauthorized")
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
    QueryVector(embedding,mode,q.query).flatMap { values => database.transaction { c => root.run {
      Require(auth.live(new PostgresAuthTxn(c),identity), "unauthorized")
      val query = RetrievalQuery(Principals.one(ManagementSearchPrincipal.all.value),q.query,mode,filters,false,0,q.limit,EpochSeconds.fromDouble(clock.now))
      val page = engine.search(c,query,values)
      val hits = page.hits.flatMap { hit =>
        // Reauthorize the exact head/publication before returning its pinned metadata.
        if !auth.live(new PostgresAuthTxn(c),identity) || !engine.visible(c,query.copy(now=EpochSeconds.fromDouble(clock.now)),hit) then None
        else
          val a = projection.pinned(c,hit.id,hit.version).copy(contentUrl=config.contentUrl(hit.id,origin))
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
  * model outside transactions and commits each accepted batch under source/run/
  * profile/fence checks implemented by the shared adapter.
  */
final class SearchWorker(database: JdbcTransactions,root: manure.storage.RootLease,engine: PostgresRetrieval,
  client: Option[EmbeddingClient],settings: Option[EmbeddingSettings]):
  private val transactions = new RetrievalTransactions:
    def transaction[A](f: Connection => A): IO[A] = database.transaction(c => root.run(f(c)))
  private val worker = for
    model <- client
    config <- settings
  yield new IndexingWorker(engine,transactions,model,config.batchSize,config.leaseSeconds,config.pollInterval,IO.realTimeInstant,
    event => IO(System.err.println("manure " + event.line)))
  def once(): IO[Boolean] = worker.fold(IO.pure(false))(_.once)
  def run: IO[Nothing] = worker.fold(IO.never)(_.run)
