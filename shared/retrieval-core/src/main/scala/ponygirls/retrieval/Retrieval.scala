package ponygirls.retrieval

import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.time.Instant

/** Closed set of query-time `unavailable` reasons; `text` is the fixed client-safe message. */
enum UnavailableReason(val id: String, val text: String) {
  case NotConfigured extends UnavailableReason("not-configured","semantic retrieval is not configured; lexical-only capability")
  case EmbeddingFailed extends UnavailableReason("embedding-failed","query embedding failed")
}
/** Safe codes/messages only: never include provider bodies, credentials or indexed content. */
final case class RetrievalError(code: String, detail: String, reason: Option[UnavailableReason] = None) extends RuntimeException(detail)
object RetrievalError {
  def unavailable(reason: UnavailableReason): RetrievalError = RetrievalError("unavailable",reason.text,Some(reason))
}
object RetrievalChecks {
  def apply(ok: Boolean, code: String, detail: String): Unit = if(!ok) throw RetrievalError(code,detail)
  def hash(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)).map(b => f"${b & 255}%02x").mkString
  def text(value: String, maximum: Int): Unit = apply(value.nonEmpty && value.length<=maximum && !value.contains('\u0000') && UTF_8.newEncoder().canEncode(value),"invalid","invalid retrieval identifier/text")
  /** The most bytes a source id has, and an id prefix of a query: those of its UTF-8 form, not its characters (owner
    * decision Q307). A longer id has one answer on every store, `invalid`, where each store failed in its own way
    * before. The bound refuses nothing a service builds: the longest id one of them can build has 4 609 bytes
    * (Haystack: an item's key, two components of 256 three-byte characters, percent-encoded), Blabber's have 69 and
    * Manure's 32. */
  val MaxSourceIdBytes = 8192
  /** Whether `id` is within the bound of a source id: its UTF-8 form has at most [[MaxSourceIdBytes]] bytes. The one
    * measure of the bound, for a source id and for an id prefix. No more than the bound is ever encoded: a text of more
    * UTF-16 units has more bytes, since each unit is at least a byte of that form. */
  def idWithinBound(id: String): Boolean = id.length<=MaxSourceIdBytes && id.getBytes(UTF_8).length<=MaxSourceIdBytes
  /** Passes for a source id within its bound ([[idWithinBound]]), else `invalid`: what every call of an index makes of
    * an id its caller gives, before it reads or writes anything by it ([[RetrievalUnit]], "The bound of a source
    * id", says which calls). */
  def sourceId(id: String): Unit = apply(idWithinBound(id),"invalid","source id beyond its bound")
}

final case class EmbeddingSpace(model: String, revision: String, dimensions: Int, sendDimensions: Boolean, queryPrefix: String, documentPrefix: String, normalization: String) {
  def json: Json = Json.arr(Json.fromString("embedding-space-v2"),Json.fromString(model),Json.fromString(revision),Json.fromInt(dimensions),Json.fromBoolean(sendDimensions),Json.fromString(queryPrefix),Json.fromString(documentPrefix),Json.fromString(normalization))
  def id: String = RetrievalChecks.hash(json.noSpaces)
  def validate(): Unit = {
    RetrievalChecks(model.nonEmpty && revision.nonEmpty,"config","immutable embedding model/revision required")
    Vectors.dimensions(dimensions)
    RetrievalChecks(normalization=="cosine","config","unsupported embedding normalization")
  }
}
object EmbeddingSpace {
  def verified(id: String, descriptor: Json): EmbeddingSpace = {
    val values=descriptor.asArray.getOrElse(Vector.empty)
    RetrievalChecks(values.size==8 && values.head.asString.contains("embedding-space-v2") &&
      List(1,2,5,6,7).forall(i=>values(i).asString.nonEmpty) &&
      values(1).asString.exists(_.nonEmpty) && values(2).asString.exists(_.nonEmpty) &&
      values(3).asNumber.flatMap(_.toInt).exists(n=>n>=1 && n<=Vectors.maxDimensions) &&
      values(4).asBoolean.nonEmpty && values(7).asString.contains("cosine") &&
      RetrievalChecks.hash(descriptor.noSpaces)==id,"unavailable","embedding space descriptor is unverified")
    EmbeddingSpace(values(1).asString.get,values(2).asString.get,values(3).asNumber.get.toInt.get,
      values(4).asBoolean.get,values(5).asString.get,values(6).asString.get,values(7).asString.get)
  }
}
final case class RetrievalProfile(space: EmbeddingSpace, policy: String) {
  def id: String = RetrievalChecks.hash(Json.arr(Json.fromString("retrieval-profile-v1"),Json.fromString(space.id),Json.fromString(policy)).noSpaces)
  def validate(): Unit = { space.validate(); RetrievalChecks.text(policy,256) }
}
object Vectors {
  val maxDimensions = 4000
  def dimensions(n: Int): Int = { RetrievalChecks(n>=1 && n<=maxDimensions,"config","indexed embeddings require 1..4000 dimensions"); n }
  def validate(values: List[Double], n: Int): Unit = {
    dimensions(n)
    RetrievalChecks(values.size==n && values.forall(v => v.isFinite && v.toFloat.isFinite) && values.exists(_.toFloat!=0.0f),"invalid","invalid vector dimension/value")
  }
  def sql(values: List[Double], n: Int): String = { validate(values,n); values.mkString("[",",","]") }
  /** Scaled norm avoids overflow for finite original vectors. */
  def cosineDistance(a: List[Double], b: List[Double]): Double = {
    validate(a,a.size); validate(b,a.size)
    def unit(xs: List[Double]): List[Double] = { val scale=xs.map(math.abs).max; val scaled=xs.map(_/scale); val norm=math.sqrt(scaled.map(x => x*x).sum); scaled.map(_/norm) }
    1.0-unit(a).zip(unit(b)).map(_*_).sum.max(-1.0).min(1.0)
  }
}
enum RetrievalMode { case Lexical, Semantic, Hybrid }
enum CountScope { case ExactMatches, CandidateWindow }
object CandidatePolicy {
  /** At most this many sources (each by its best chunk) in the semantic leg's window; chunks in the lexical leg's. */
  val candidatesPerLeg = 1000
  /** A namespace holding at most this many published chunks ranks its semantic leg by an exact scan; above it the
    * approximate HNSW index (which can miss chunks it never reaches, e.g. beside large groups of identical vectors). */
  val exactScanChunks = 20000
  /** Above `exactScanChunks` the HNSW scan reads this many chunks per window slot before keeping each source's best. */
  val annChunksPerCandidate = 4
  val reciprocalRankConstant = 60
  /** `hnsw.ef_search`, at the largest value pgvector 0.8.7 takes (`hnsw.h:62`): the size of the candidate list of the
    * HNSW scan's graph search (`hnswscan.c:60`). Under the iterative scan of [[CandidateSql.configureStatements]] the
    * index returns in batches of at most this many graph elements, the first from that search and each later one
    * from the nearest candidates discarded so far (`hnswscan.c:73-91`); an element gives the heap rows it holds one by
    * one, up to 10 (`hnsw.h:69`, `hnswscan.c:298-331`), and in strict order a row nearer than the last row the index
    * emitted is dropped (`hnswscan.c:318-324`). The first search runs whole before a row is returned and before
    * `maxScanTuples` or the scan's memory are consulted (`hnswscan.c:254-271`). The value sizes that search's
    * candidate list and its visited table (`hnswutils.c:677-684`); whether a scan uses more memory before its first
    * row at a larger value was not measured. The value does not bound what a scan loads or returns before it ends. */
  val efSearch = 1000
  val maxScanTuples = 200000
  val scanMemoryMultiplier = 4
  def rankingLimit(mode: RetrievalMode): Int = if(mode==RetrievalMode.Hybrid) candidatesPerLeg*2 else candidatesPerLeg
  def reciprocal(rank: Int): Double = { RetrievalChecks(rank>=1,"invalid","rank must be positive"); 1.0/(reciprocalRankConstant+rank) }
}
final case class AttributeKey private (value: String)
object AttributeKey {
  def parse(value: String): AttributeKey = {
    RetrievalChecks(value.matches("[a-zA-Z][a-zA-Z0-9_.-]{0,127}"),"invalid","invalid projection attribute key")
    new AttributeKey(value)
  }
}
/** Values are stored as bytes, including NUL; never JSONB or lossy normalized metadata. */
final case class AttributeValue(value: String)
final case class ProjectionAttribute(key: AttributeKey,value: AttributeValue)
sealed trait AttributeFilter
object AttributeFilter { final case class Equal(key: AttributeKey,value: AttributeValue) extends AttributeFilter }
/** Exact epoch seconds, including original binary64 expiry represented as a decimal;
  * deliberately NOT a PostgreSQL timestamptz (which rounds to microseconds).
  *
  * Bounded, so that every store can keep a value and compare two of them exactly: at most
  * [[EpochSeconds.MaxIntegerDigits]] digits before the decimal point and [[EpochSeconds.MaxFractionDigits]] after it,
  * as the value is written (its precision and its scale: zeros at the end of the fraction count, and so do those of
  * a zero written with an exponent). An index refuses a value outside as `invalid` wherever it takes one: the expiry
  * of a projection, the `now` of a query. No clock comes near: an `Instant` has at most 17 digits before the point
  * and 9 after it, and a binary64 number of seconds from 16384 (1970-01-01T04:33:04Z) up has at most 38 after it. */
final case class EpochSeconds(value: BigDecimal)
object EpochSeconds {
  val MaxIntegerDigits = 38
  val MaxFractionDigits = 38
  /** Passes for a value within the bounds, else `invalid`. */
  def check(seconds: EpochSeconds): Unit = {
    val written=seconds.value.bigDecimal
    RetrievalChecks(written.scale<=MaxFractionDigits && written.precision.toLong-written.scale.toLong<=MaxIntegerDigits,"invalid","epoch seconds outside their bounds")
  }
  def fromDouble(value: Double): EpochSeconds = {
    RetrievalChecks(value.isFinite,"invalid","non-finite expiry")
    EpochSeconds(BigDecimal(new java.math.BigDecimal(value)))
  }
  def fromInstant(value: Instant): EpochSeconds = EpochSeconds(BigDecimal(value.getEpochSecond)+BigDecimal(value.getNano)/BigDecimal(1000000000))
}
final case class ChunkProvenance(field: String,pointer: Option[String],start: Option[Int],end: Option[Int])
final case class InputChunk(id: String,text: String,provenance: ChunkProvenance)
/** `owners` are the exact account IDs of this version's contributors, for indexing policy only (not audience). */
final case class SourceProjection(id: String,version: String,chunks: List[InputChunk],attributes: Vector[ProjectionAttribute],audience: Set[String],eligible: Boolean,archived: Boolean,expiresAt: Option[EpochSeconds],owners: Set[String] = Set.empty)
/** The principals of one query: a source is visible when its audience contains at least one of them. Non-empty and
  * bounded; there is no value meaning "every source". Not a case class: no mirror, `apply` or `copy` skips `of`. */
final class Principals private (val values: Set[String]) {
  override def equals(other: Any): Boolean = other match {
    case that: Principals => values==that.values
    case _ => false
  }
  override def hashCode: Int = values.hashCode
  override def toString: String = s"Principals($values)"
}
object Principals {
  /** Blabber's largest query: 512 rooms, three labels each (`r:R`, `d:R:<account>`, `x:R`). */
  val Max = 1536
  /** The invariant, also checked by the adapter at each entry where principals reach SQL. */
  def check(principals: Principals): Unit = check(principals.values)
  private def check(values: Set[String]): Unit =
    RetrievalChecks(values.nonEmpty && values.size<=Max && values.forall(_.nonEmpty),"invalid","invalid retrieval principals")
  def of(values: Set[String]): Principals = {
    check(values)
    new Principals(values)
  }
  def one(value: String): Principals = of(Set(value))
}
/** Beginnings of source ids, which a query gives as a hint of where its scope lies ([[RetrievalQuery.under]]): a source
  * lies under them when its id begins with one of them. Non-empty and bounded: at most [[IdPrefixes.Max]] beginnings,
  * each a non-empty text that can be encoded as UTF-8 in at most as many bytes as a source id has
  * ([[RetrievalChecks.MaxSourceIdBytes]]: a longer text begins no id, and one of exactly that many bytes begins the
  * one id that is equal to it); there is no value meaning "every source" (a query without a hint gives none). Not a
  * case class: no mirror, `apply` or `copy` skips `of`, so no query holds a prefix beyond the bound and no index has
  * to check one. */
final class IdPrefixes private (val values: Set[String]) {
  /** Whether the source of this id lies under the prefixes. */
  def holds(id: String): Boolean = values.exists(id.startsWith)
  override def equals(other: Any): Boolean = other match {
    case that: IdPrefixes => values==that.values
    case _ => false
  }
  override def hashCode: Int = values.hashCode
  override def toString: String = s"IdPrefixes($values)"
}
object IdPrefixes {
  /** Blabber's largest query: 512 rooms, the beginning of a room's source ids for each. */
  val Max = 512
  /** `invalid` unless there are 1 to [[Max]] of them, each non-empty, encodable as UTF-8 and within the bound of a
    * source id ([[RetrievalChecks.idWithinBound]]). */
  def of(values: Set[String]): IdPrefixes = {
    RetrievalChecks(values.nonEmpty && values.size<=Max && values.forall(value => value.nonEmpty && RetrievalChecks.idWithinBound(value) && UTF_8.newEncoder().canEncode(value)),"invalid","invalid retrieval id prefixes")
    new IdPrefixes(values)
  }
  def one(value: String): IdPrefixes = of(Set(value))
}
/** One query of an index. `under`: where the query's scope lies, as a hint for a store that can read less with it, and
  * never a filter of its own. It changes nothing of what the query may see: a caller gives it only when it knows that
  * every source in the query's scope lies under one of the prefixes (the sources of the rooms a query's principals
  * name, where a service begins a source's id with its room). [[RetrievalReads.search]] states what a query with a
  * hint answers, also when the hint is not true. */
final case class RetrievalQuery(principals: Principals,text: String,mode: RetrievalMode,filters: Vector[AttributeFilter],includeArchived: Boolean,offset: Int,limit: Int,now: EpochSeconds,under: Option[IdPrefixes] = None)
final case class RetrievalHit(id: String,version: String,generation: String,profile: Option[String],embeddingSpace: Option[String],chunk: InputChunk,score: Double)
/** `pending`: sources in the query's scope whose current head has no publication under the active profile; 0 for lexical. */
final case class RetrievalPage(hits: List[RetrievalHit],total: Long,countScope: CountScope,rankingLimit: Option[Int],pending: Long)

/** Deterministic original-vector reranking, RRF and best chunk grouping; diagnostic/in-memory reference. */
object Fusion {
  final case class Candidate(id: String,entity: String,lexical: Double,distance: Double)
  final case class Ranked(candidate: Candidate,score: Double)
  def rank(candidates: List[Candidate],mode: RetrievalMode): List[Ranked] = {
    RetrievalChecks(candidates.map(_.id).distinct.size==candidates.size,"invalid","duplicate candidate")
    val lexical=candidates.sortBy(c => (-c.lexical,c.id)).zipWithIndex.map((c,i) => c.id->(i+1)).toMap
    val vector=candidates.sortBy(c => (c.distance,c.id)).zipWithIndex.map((c,i) => c.id->(i+1)).toMap
    val scored=candidates.map { c => Ranked(c,mode match {
      case RetrievalMode.Lexical => c.lexical
      case RetrievalMode.Semantic => 1.0-c.distance
      case RetrievalMode.Hybrid => (if(c.lexical>0) CandidatePolicy.reciprocal(lexical(c.id)) else 0.0)+CandidatePolicy.reciprocal(vector(c.id))
    }) }
    scored.groupBy(_.candidate.entity).values.map(_.sortBy(r => (-r.score,r.candidate.id)).head).toList.sortBy(r => (-r.score,r.candidate.entity))
  }
}
