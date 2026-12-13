package ponygirls.retrieval

import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.time.Instant
import java.util.{HexFormat,IdentityHashMap}
import scala.annotation.tailrec
import scala.concurrent.duration.FiniteDuration

/** Closed set of query-time `unavailable` reasons; `text` is the fixed client-safe message. */
enum UnavailableReason(val id: String, val text: String) {
  case NotConfigured extends UnavailableReason("not-configured","semantic retrieval is not configured; lexical-only capability")
  case EmbeddingFailed extends UnavailableReason("embedding-failed","query embedding failed")
  case DeadlineExceeded extends UnavailableReason("deadline-exceeded","retrieval read deadline exceeded")
  case IndexingPolicyChanged extends UnavailableReason("indexing-policy-changed","indexing policy changed during retrieval")
  case Incomplete extends UnavailableReason("incomplete","retrieval candidate window is incomplete")
  case CapacityExceeded extends UnavailableReason("capacity-exceeded","retrieval read exceeds store capacity")
  case RankingNotImplemented extends UnavailableReason("ranking-not-implemented","retrieval ranking capability not implemented by this adapter")
  case CarriedRangesNotImplemented extends UnavailableReason("carried-ranges-not-implemented","retrieval carried ranges not implemented by this adapter")
  case ManifestNotImplemented extends UnavailableReason("manifest-not-implemented","retrieval manifest capability not implemented by this adapter")
  case RestoreNotImplemented extends UnavailableReason("restore-not-implemented","held publication maintenance is not implemented by this adapter")
  case ScopeNotImplemented extends UnavailableReason("scope-not-implemented","retrieval scope capability not implemented by this adapter")
  case CollectionBacklogNotImplemented extends UnavailableReason("collection-backlog-not-implemented","retrieval collection backlog is not implemented by this adapter")
  case AdmissionReadbackNotImplemented extends UnavailableReason("admission-readback-not-implemented","retrieval admission readback is not implemented by this adapter")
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
  private[retrieval] def encodable(value: String): Unit =
    apply(UTF_8.newEncoder().canEncode(value),"invalid","invalid Unicode retrieval value")
  private[retrieval] def nonemptyKey(value: String): Boolean =
    value.nonEmpty && idWithinBound(value) && UTF_8.newEncoder().canEncode(value)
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
  val reciprocalRankConstant = 60
  def rankingLimit(mode: RetrievalMode): Int = if(mode==RetrievalMode.Hybrid) candidatesPerLeg*2 else candidatesPerLeg
  def reciprocal(rank: Int): Double = { RetrievalChecks(rank>=1,"invalid","rank must be positive"); 1.0/(reciprocalRankConstant.toLong+rank) }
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
object AttributeFilter {
  sealed trait Leaf extends AttributeFilter
  final case class Equal(key: AttributeKey,value: AttributeValue) extends Leaf
  final case class Range(key: AttributeKey,from: Option[AttributeValue],to: Option[AttributeValue]) extends Leaf
  final case class And(left: AttributeFilter,right: AttributeFilter) extends AttributeFilter
  final case class Or(left: AttributeFilter,right: AttributeFilter) extends AttributeFilter
  final case class Not(filter: AttributeFilter) extends AttributeFilter
  /** A routed formula reuses leaf objects for copies of the original input leaves. */
  final case class Routed(filter: AttributeFilter) extends AttributeFilter

  /** Instructions are numbered from one, in dependency order. A negative reference tests the negated result. */
  private[retrieval] enum Step {
    case Atom(leaf: Leaf)
    case Both(left: Int,right: Int)
    case Either(left: Int,right: Int)
  }
  private[retrieval] final case class Program(steps: Vector[Step],roots: Vector[Int]) {
    def holds(atom: Leaf => Boolean): Boolean = {
      val evaluated=new Array[Boolean](steps.size+1)
      def at(ref: Int): Boolean = if(ref<0) !evaluated(-ref) else evaluated(ref)
      steps.iterator.zipWithIndex.foreach { (step,index) =>
        evaluated(index+1)=step match {
          case Step.Atom(leaf) => atom(leaf)
          case Step.Both(left,right) => at(left) && at(right)
          case Step.Either(left,right) => at(left) || at(right)
        }
      }
      roots.forall(at)
    }
  }

  private[retrieval] def compile(filters: Vector[AttributeFilter]): Program = {
    val routed=new IdentityHashMap[AttributeFilter,java.lang.Boolean]()
    @tailrec def check(todo: List[(AttributeFilter,Boolean)],leaves: Int): Unit = todo match {
      case Nil => ()
      case (filter,shared)::rest =>
        if(shared && routed.put(filter,true)!=null) check(rest,leaves)
        else filter match {
          case Routed(inner) => check((inner,true)::rest,leaves)
          case Not(inner) => check((inner,shared)::rest,leaves)
          case And(left,right) => check((left,shared)::(right,shared)::rest,leaves)
          case Or(left,right) => check((left,shared)::(right,shared)::rest,leaves)
          case _: Leaf =>
            RetrievalChecks(leaves<RetrievalUnit.MaxFilters,"invalid","too many retrieval filter leaves")
            check(rest,leaves+1)
        }
    }
    check(filters.iterator.map(_ -> false).toList,0)

    val refs=new IdentityHashMap[AttributeFilter,Int]()
    val steps=Vector.newBuilder[Step]
    var size=0
    def emit(step: Step): Int = { steps+=step; size+=1; size }
    @tailrec def build(todo: List[(AttributeFilter,Boolean)]): Unit = todo match {
      case Nil => ()
      case (filter,ready)::rest =>
        if(refs.containsKey(filter)) build(rest)
        else if(ready) {
          val ref=filter match {
            case Not(inner) => -refs.get(inner)
            case Routed(inner) => refs.get(inner)
            case And(left,right) => emit(Step.Both(refs.get(left),refs.get(right)))
            case Or(left,right) => emit(Step.Either(refs.get(left),refs.get(right)))
            case leaf: Leaf =>
              leaf match {
                case Equal(_,value) => RetrievalChecks.encodable(value.value)
                case Range(_,from,to) => (from.iterator++to.iterator).foreach(v => RetrievalChecks.encodable(v.value))
              }
              emit(Step.Atom(leaf))
          }
          refs.put(filter,ref)
          build(rest)
        } else {
          val visit=(filter,true)::rest
          filter match {
            case Not(inner) => build((inner,false)::visit)
            case Routed(inner) => build((inner,false)::visit)
            case And(left,right) => build((left,false)::(right,false)::visit)
            case Or(left,right) => build((left,false)::(right,false)::visit)
            case _: Leaf => build(visit)
          }
        }
    }
    build(filters.iterator.map(_ -> false).toList)
    Program(steps.result(),filters.map(refs.get))
  }
}
object AttributeValue {
  private[retrieval] val byteOrder: Ordering[AttributeValue] = (left,right) =>
    java.util.Arrays.compareUnsigned(left.value.getBytes(UTF_8),right.value.getBytes(UTF_8))
}
/** Sortable raw attribute representation for an instant; independent of expiry's EpochSeconds. */
object InstantAttribute {
  private val NanoDigits=9
  def value(instant: Instant): AttributeValue = {
    val nano=instant.getNano.toString
    AttributeValue(HexFormat.of().toHexDigits(instant.getEpochSecond ^ Long.MinValue)+("0"*(NanoDigits-nano.length))+nano)
  }
  def before(key: AttributeKey,until: Instant): AttributeFilter.Range =
    if(until==Instant.MIN) AttributeFilter.Range(key,Some(value(Instant.MAX)),Some(value(Instant.MIN)))
    else AttributeFilter.Range(key,None,Some(value(until.minusNanos(1L))))
}

object ProjectionAttribute {
  val ordering: Ordering[ProjectionAttribute] = Ordering.by[ProjectionAttribute,(String,AttributeValue)](a => (a.key.value,a.value))(using Ordering.Tuple2(using Ordering.String,AttributeValue.byteOrder))
  private[retrieval] def canonical(attributes: Vector[ProjectionAttribute]): Vector[ProjectionAttribute] = {
    RetrievalChecks(attributes.distinct.size==attributes.size,"invalid","duplicate projection attribute pair")
    attributes.foreach(a => RetrievalChecks.encodable(a.value.value))
    attributes.sorted(using ordering)
  }
}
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
/** `text` is the returned and embedded body. Only `segments`, in order, supply the lexical document. */
final case class InputChunk(id: String,text: String,provenance: ChunkProvenance,segments: Vector[String]) {
  lazy val segmentsDigest: String = lexical.RuleIdentity.segmentsDigest(segments)
}
object InputChunk {
  def apply(id: String,text: String,provenance: ChunkProvenance): InputChunk = withSegments(id,text,provenance,Vector(text))
  def withSegments(id: String,text: String,provenance: ChunkProvenance,segments: Vector[String]): InputChunk = new InputChunk(id,text,provenance,segments)
}
/** `owners` are the exact account IDs of this version's contributors, for indexing policy only (not audience). */
final case class SourceProjection(id: String,version: String,chunks: List[InputChunk],attributes: Vector[ProjectionAttribute],audience: Set[String],eligible: Boolean,archived: Boolean,expiresAt: Option[EpochSeconds],owners: Set[String] = Set.empty,admissionOwner: Option[String] = None)
/** Alternatives, not a union: a reader never falls back to principal labels. */
sealed trait SourceAdmission
object SourceAdmission {
  final case class Reader(account: String) extends SourceAdmission
  private[retrieval] def checkKey(value: String): Unit =
    RetrievalChecks(RetrievalChecks.nonemptyKey(value),"invalid","invalid retrieval admission key")
}
/** The principals of one query: a source is visible when its audience contains at least one of them. Non-empty and
  * bounded; there is no value meaning "every source". Not a case class: no mirror, `apply` or `copy` skips `of`. */
final class Principals private (val values: Set[String]) extends SourceAdmission {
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
/** A present explicit set, including the empty set. Not an id-prefix hint. */
final class SourceIds private (val values: Set[String]) {
  override def equals(other: Any): Boolean = other match {
    case that: SourceIds => values==that.values
    case _ => false
  }
  override def hashCode: Int = values.hashCode
}
object SourceIds {
  val Max = 1000
  def of(values: Set[String]): SourceIds = {
    RetrievalChecks(values.size<=Max && values.forall(RetrievalChecks.nonemptyKey),"invalid","invalid retrieval source scope")
    new SourceIds(values)
  }
}
final case class RetrievalScope(admission: SourceAdmission,filters: Vector[AttributeFilter],includeArchived: Boolean,now: EpochSeconds,among: Option[SourceIds])
/** One query of an index. `text` is the original embedding input; for lexical and hybrid search it is also the
  * input to [[lexical.LexicalRule.compileWeb]]. The returned chunk body need not be a lexical segment. `under`: where the query's scope lies, as a hint for a store that can read less with it, and
  * never a filter of its own. It changes nothing of what the query may see: a caller gives it only when it knows that
  * every source in the query's scope lies under one of the prefixes (the sources of the rooms a query's principals
  * name, where a service begins a source's id with its room). [[RetrievalReads.search]] states what a query with a
  * hint answers, also when the hint is not true. */
final case class RetrievalQuery(admission: SourceAdmission,text: String,mode: RetrievalMode,filters: Vector[AttributeFilter],includeArchived: Boolean,offset: Int,limit: Int,now: EpochSeconds,under: Option[IdPrefixes],among: Option[SourceIds]) {
  def this(principals: Principals,text: String,mode: RetrievalMode,filters: Vector[AttributeFilter],includeArchived: Boolean,offset: Int,limit: Int,now: EpochSeconds,under: Option[IdPrefixes] = None,among: Option[SourceIds] = None) =
    this(principals: SourceAdmission,text,mode,filters,includeArchived,offset,limit,now,under,among)

  /** The legacy accessor exists on the query but only answers for principal admission. */
  def principals: Principals = admission match {
    case labels: Principals => labels
    case _: SourceAdmission.Reader => throw RetrievalError("invalid","reader admission has no principals")
  }
  /** Keep the legacy parameter name and preserve the current admission when changing other query parameters. */
  def copy(principals: SourceAdmission = admission,text: String = this.text,mode: RetrievalMode = this.mode,filters: Vector[AttributeFilter] = this.filters,
    includeArchived: Boolean = this.includeArchived,offset: Int = this.offset,limit: Int = this.limit,now: EpochSeconds = this.now,
    under: Option[IdPrefixes] = this.under,among: Option[SourceIds] = this.among): RetrievalQuery = {
    (admission,principals) match {
      case (_: SourceAdmission.Reader,_: Principals) => throw RetrievalError("invalid","reader admission cannot acquire principals by copy")
      case _ => new RetrievalQuery(principals,text,mode,filters,includeArchived,offset,limit,now,under,among)
    }
  }
  def withReader(account: String): RetrievalQuery = copy(principals=SourceAdmission.Reader(account))
  def scope: RetrievalScope = RetrievalScope(admission,filters,includeArchived,now,among)
  private[retrieval] def principalsForLegacyScope: Principals = admission match {
    case labels: Principals if among.isEmpty => labels
    case _ => throw RetrievalError.unavailable(UnavailableReason.ScopeNotImplemented)
  }
  private[retrieval] def legacyScope: (Principals,Vector[AttributeFilter.Equal]) = {
    val principalScope=principalsForLegacyScope
    val equal=filters.map {
      case filter: AttributeFilter.Equal => filter
      case _ => throw RetrievalError.unavailable(UnavailableReason.ScopeNotImplemented)
    }
    (principalScope,equal)
  }
}
object RetrievalQuery {
  def apply(principals: Principals,text: String,mode: RetrievalMode,filters: Vector[AttributeFilter],includeArchived: Boolean,offset: Int,limit: Int,now: EpochSeconds,under: Option[IdPrefixes] = None,among: Option[SourceIds] = None): RetrievalQuery =
    new RetrievalQuery(principals: SourceAdmission,text,mode,filters,includeArchived,offset,limit,now,under,among)
}

enum ValueCorpus { case Heads, Publications }
enum ValueOrder { case ByValue, ByCount }
enum ValueCursor {
  case ByValue(value: AttributeValue)
  case ByCount(count: Long,value: AttributeValue)
}
enum ValuesBudget {
  case Unrestricted
  case Admitted(within: FiniteDuration,charge: Long => Unit)
}
final case class ValuesQuery(scope: RetrievalScope,corpus: ValueCorpus,key: AttributeKey,order: ValueOrder,after: Option[ValueCursor],contains: Option[String],limit: Int,budget: ValuesBudget)
object ValuesQuery { val MaxLimit = 300 }
final case class FacetField(kind: Int,key: AttributeKey,limit: Int)
final case class FacetsQuery(scope: RetrievalScope,corpus: ValueCorpus,fields: Vector[FacetField],budget: ValuesBudget)
final case class FacetValueCount(kind: Int,ordinal: Int,value: AttributeValue,count: Long)
object FacetValueCount {
  private val additionalSyntaxBytes="\"kind\": , \"ordinal\": , ".length
  def bytes(kind: Int,ordinal: Int,value: AttributeValue,count: Long): Long =
    ValueCount.bytes(value,count)+additionalSyntaxBytes+kind.toString.length+ordinal.toString.length
}
final case class ValueCount(value: AttributeValue,count: Long)
object ValueCount {
  /** Byte measure of one delivered row, without building that row's JSON. */
  def bytes(value: AttributeValue,count: Long): Long = {
    val bytes=value.value.codePoints().mapToLong {
      case '"' | '\\' | '\b' | '\t' | '\n' | '\f' | '\r' => 2L
      case cp if cp<0x20 => 6L
      case cp if cp<=0x7f => 1L
      case cp if cp<=0x7ff => 2L
      case cp if cp<=0xffff => 3L
      case _ => 4L
    }.sum()
    bytes+"{\"value\": \"\", \"n\": }".length+count.toString.length
  }
}
/** The lexical score represents exact nonnegative integer credit. Where serialized as score keys, use
  * [[lexical.ScoreCodec.lexical]] for that integer (unsigned decimal, no redundant leading zeros) and
  * [[lexical.ScoreCodec.binary64]] for semantic and hybrid scores (finite, shortest round-tripping decimal in
  * plain notation, no trailing fractional zeros, signed zero as `0`). Compare scores numerically. */
final case class RetrievalHit(id: String,version: String,generation: String,profile: Option[String],embeddingSpace: Option[String],chunk: InputChunk,score: Double)
/** `pending`: sources in the query's scope whose current head has no publication under the active profile; 0 for lexical. */
final case class RetrievalPage(hits: List[RetrievalHit],total: Long,countScope: CountScope,rankingLimit: Option[Int],pending: Long)

/** Deterministic original-vector reranking, RRF and best chunk grouping; diagnostic/in-memory reference. */
object Fusion {
  /** `sourceKey` is already encoded; projection ordinal, not chunk id, completes the key. */
  final case class Candidate(sourceKey: String,ordinal: Int,lexical: Long,distance: Double) {
    require(ordinal>=0 && lexical>=0)
    def key: (String,Int) = (sourceKey,ordinal)
  }
  final case class Ranked(candidate: Candidate,score: Double)
  def rank(candidates: List[Candidate],mode: RetrievalMode): List[Ranked] = {
    RetrievalChecks(candidates.distinctBy(_.key).size==candidates.size,"invalid","duplicate candidate")
    val lexical=candidates.sortBy(c => (-c.lexical,c.key)).zipWithIndex.map((c,i) => c.key->(i+1)).toMap
    val vector=candidates.sortBy(c => (c.distance,c.key)).zipWithIndex.map((c,i) => c.key->(i+1)).toMap
    val scored=candidates.map { c => Ranked(c,mode match {
      case RetrievalMode.Lexical => c.lexical.toDouble
      case RetrievalMode.Semantic => 1.0-c.distance
      case RetrievalMode.Hybrid => (if(c.lexical>0) CandidatePolicy.reciprocal(lexical(c.key)) else 0.0)+CandidatePolicy.reciprocal(vector(c.key))
    }) }
    scored.groupBy(_.candidate.sourceKey).values.map(_.minBy(r => (-r.score,r.candidate.ordinal))).toList.sortBy(r => (-r.score,r.candidate.sourceKey))
  }
}
