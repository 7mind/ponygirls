package haystack.http

import baboon.runtime.shared.{BaboonBinCodec,BaboonCodecContext,BaboonJsonCodec}
import haystack.domain.*
import haystack.api
import haystack.application.RetrievalSettings
import io.circe.Json
import ponygirls.losslessjson.LosslessJson
import ponygirls.retrieval.{RetrievalMode,RetrievalPage}
import ponygirls.wire.Ueba
import org.http4s.websocket.WebSocketFrame
import scodec.bits.ByteVector

object Wire {
  val ctx = BaboonCodecContext.Default
  val versions = api.VersionInfo("1.0.0","1.0.0",List("1.0.0"))
  val MaxBodyBytes = 3*1024*1024

  /** The old envelope rejected NUL in every string, including optionals and nested fields. UEBA's UTF-8
    * decoder checks Unicode scalars, but NUL is a scalar. Requests are fixed-depth products and options. */
  private def containsNul(value:Any):Boolean=value match {
    case s:String=>s.indexOf(0)>=0
    case p:Product=>p.productIterator.exists(containsNul)
    case _=>false
  }
  def request[A](codec:BaboonBinCodec[A],bytes:Array[Byte]):A=Ueba.decode(codec,bytes) match {
    case Right(value) if !containsNul(value)=>value
    case _=>throw Fault("bad-envelope","invalid current-contract payload")
  }
  def live(frame:api.LiveFrame):WebSocketFrame.Binary=WebSocketFrame.Binary(ByteVector.view(Ueba.encode(api.LiveFrame.codecUeba,frame)))

  /** JSON is read only for local configuration and the external MCP route. */
  private val envelopeLimits = LosslessJson.Limits(MaxBodyBytes,72,4096,999999)
  def parse(bytes: Array[Byte]): Json = {
    val value=LosslessJson.parseUtf8(bytes,envelopeLimits).fold(_=>throw Fault("bad-envelope","invalid JSON envelope"),value=>value)
    io.circe.parser.parse(LosslessJson.encode(value)).fold(_=>throw Fault("bad-envelope","invalid JSON envelope"),value=>value)
  }
  def encode[A](codec: BaboonJsonCodec[A],value:A):Json=codec.encode(ctx,value)
  def decode[A](codec: BaboonJsonCodec[A],value:Json):A=codec.decode(ctx,value).fold(_=>throw Fault("bad-envelope","invalid current-contract payload"),value=>value)
  def metadata(value:ItemMetadata):api.Metadata=api.Metadata(value.createdAt.toString,value.createdBy,value.modifiedAt.toString,value.modifiedBy)
  def item(value:StoredItem):api.Item=api.Item(value.key.qualified,value.revision.toInt,api.DocumentPayload(value.documentCanonical),metadata(value.metadata))
  def summary(value:haystack.query.SearchSummary):api.Summary=api.Summary(QualifiedId.encodeKey(ItemKey(value.project,value.item)),value.project,value.item,value.revision.toInt,value.title,value.docType,value.status,value.importance,value.humanAttention,value.tags.toList,value.modifiedAt.toString,value.modifiedBy)
  def identity(principal:Principal,activityProjectId:String):api.Identity=api.Identity(principal.userId,principal.userType,principal.tokenId,activityProjectId)
  def retrievalMode(value:api.RetrievalMode):RetrievalMode=value match {
    case api.RetrievalMode.Lexical=>RetrievalMode.Lexical
    case api.RetrievalMode.Semantic=>RetrievalMode.Semantic
    case api.RetrievalMode.Hybrid=>RetrievalMode.Hybrid
  }
  def apiMode(value:RetrievalMode):api.RetrievalMode=value match {
    case RetrievalMode.Lexical=>api.RetrievalMode.Lexical
    case RetrievalMode.Semantic=>api.RetrievalMode.Semantic
    case RetrievalMode.Hybrid=>api.RetrievalMode.Hybrid
  }
  def capabilities(retrieval:RetrievalSettings):api.RetrievalCapabilities=api.RetrievalCapabilities(retrieval.modes.map(apiMode))
  private def evidence(value:haystack.query.Evidence):api.FindEvidence={
    val kind=value.kind match {
      case haystack.query.EvidenceKind.Words=>api.FindEvidenceKind.Words
      case haystack.query.EvidenceKind.Meaning=>api.FindEvidenceKind.Meaning
    }
    api.FindEvidence(kind,value.field,value.pointer,value.revision.toInt,value.excerpt,value.cutBefore,value.cutAfter,value.marks.map(mark=>api.FindMark(mark.start,mark.end)).toList)
  }
  /** The answer of `/api/v1/find`: a score as its decimal text, a fallback reason as its fixed message. */
  def found(answer:haystack.application.FindAnswer):api.FindResult=api.FindResult(
    answer.page.rows.map(row=>api.FindRecord(summary(row.summary),row.score.map(haystack.query.Score.text),row.description.map(start=>api.FindDescription(start.text,start.cut)),row.evidence.map(evidence).toList)).toList,
    answer.cursor,answer.mode.map(apiMode),answer.defaulted,answer.fallbackReason.map(_.text),answer.relevanceOrdered,answer.page.total,answer.nearestPerText,answer.page.pending)
  /** Shared by `/api/v1/retrieve` and the MCP tool: a semantic/hybrid hit must carry the active profile, space and policy. */
  def retrieved(retrieval:RetrievalSettings,mode:RetrievalMode,page:RetrievalPage):api.RetrieveResult={
    val sources=page.hits.map { hit=>
      val revision=hit.version.takeWhile(_!='/').toInt
      val publishedPolicy=hit.version.dropWhile(_!='/').drop(1)
      if(!publishedPolicy.matches("[0-9a-f]{64}")) throw Fault("unavailable","invalid published projection identity")
      if(mode!=RetrievalMode.Lexical && (!hit.profile.contains(retrieval.profile.get.id) || !hit.embeddingSpace.contains(retrieval.profile.get.space.id) || publishedPolicy!=retrieval.policy.id)) throw Fault("unavailable","incompatible published profile")
      api.RetrievedSource(hit.id,revision,hit.chunk.provenance.pointer.getOrElse(""),hit.chunk.text,hit.score,hit.generation,hit.profile,hit.embeddingSpace,publishedPolicy,hit.chunk.provenance.field,hit.chunk.provenance.start,hit.chunk.provenance.end)
    }
    api.RetrieveResult(sources,apiMode(mode),page.countScope.toString,page.total,page.rankingLimit,page.pending)
  }
}
