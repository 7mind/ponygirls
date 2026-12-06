package chronicle

import cats.effect.IO
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.retrieval.AnnotationPurpose

object ProblemPassageHttp {
  def request(config: ModelConfig,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): Json = {
    val source=window.sourceJson.mapObject(_.add("previous",previous.map(ProblemPassages.carryJson).getOrElse(Json.Null)))
    val payload=Json.obj("model"->Json.fromString(config.model),"temperature"->Json.fromInt(0),"max_tokens"->Json.fromInt(config.requestPolicy.responseTokens),
      "response_format"->ProblemPassages.responseFormat(window),"messages"->Json.arr(
        Json.obj("role"->Json.fromString("system"),"content"->Json.fromString(ProblemPassages.systemPrompt)),
        Json.obj("role"->Json.fromString("user"),"content"->Json.fromString(source.noSpaces))))
    val request=config.requestPolicy.applyTo(payload)
    val size=request.noSpaces.getBytes(UTF_8).length
    Check(size-window.encodedSourceContentBytes<=ProblemPassages.requestReserveBytes,"config","passage request exceeds reserved context/schema budget")
    Check(size<=ProblemPassages.maximumRequestBytes,"invalid","passage request byte bound")
    request
  }

  def response(window: ProblemPassages.Window,hasPrevious: Boolean,json: Json): ProblemPassages.Decision = response(window,hasPrevious,json,false)
  /** `continuations` (`indexing.annotationContinuations`, ANNOT2): an answer that stops at a fragment boundary is returned;
    * otherwise it is `annotation-partition-incomplete` as any answer that does not cover the window. */
  def response(window: ProblemPassages.Window,hasPrevious: Boolean,json: Json,continuations: Boolean): ProblemPassages.Decision = {
    import ModelRejectionReason.*
    import ModelRejectionLocation as Location
    import ModelRejectionDetail.*
    val choices=json.hcursor.get[List[Json]]("choices").fold(_ => throw ModelRejection.at(ChoicesDecode,Location.Choices,
      Shape(ModelValueShape.of(json.hcursor.downField("choices").focus))),identity)
    if(choices.size!=1) throw ModelRejection.at(ChoiceCount,Location.Choices,Count(choices.size,1))
    val choice=choices.head.hcursor
    val finish=choice.get[String]("finish_reason").fold(_ => throw ModelRejection.at(FinishDecode,Location.Finish,
      Shape(ModelValueShape.of(choice.downField("finish_reason").focus))),identity)
    if(finish=="length") throw ModelRejection.from(TokenLimit)
    if(finish!="stop") throw ModelRejection.at(FinishNotStop,Location.Finish)
    val message=choice.downField("message")
    if(!List("refusal","tool_calls","function_call").forall(field => message.downField(field).focus.forall(_.isNull)))
      throw ModelRejection.at(RefusalOrToolCall,Location.Message)
    val content=message.get[String]("content").fold(_ => throw ModelRejection.at(ContentDecode,Location.Content,
      Shape(ModelValueShape.of(message.downField("content").focus))),identity)
    if(content.isEmpty) throw ModelRejection.at(ContentEmpty,Location.Content,TextUnits(0))
    val decoded=io.circe.parser.parse(content).fold(_ => throw ModelRejection.at(ModelJsonInvalid,Location.Content),identity)
    if(continuations) ProblemPassages.ingressCovered(window,hasPrevious,decoded) else ProblemPassages.ingress(window,hasPrevious,decoded)
  }
}

/** Each request is one model call (`http.marks`): an answer that [[ProblemPassageHttp.response]] refuses is a failed one.
  * What the indexing job does afterwards with an answer that is returned to it is not told to the mark: an answer that
  * the job rejects in its own bookkeeping ([[Worker]]'s `keep`: a boundary stop that it does not keep) is a completed
  * call, with its tokens. */
final class OpenAIProblemPassageAnnotator(http: ModelHttp,config: Config) extends ProblemPassageAnnotator {
  private val continuations=config.indexing.annotationContinuations
  def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] =
    annotateGuarded(owner,window,previous,IO.unit)
  override private[chronicle] def annotateGuarded(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry],beforeDispatch: IO[Unit]): IO[ProblemPassages.Decision] = IO.defer {
    val cfg=config.annotation
    val request=ProblemPassageHttp.request(cfg,window,previous)
    http.marks.annotation(AnnotationPurpose.Annotation)(call =>
      http.postDecoded(call,ModelCallContext(owner,ModelWorkload.IndexAnnotation),cfg.endpoint,cfg.credentialFile,cfg.timeoutSeconds,cfg.maxResponseBytes,request,beforeDispatch)(ProblemPassageHttp.response(window,previous.nonEmpty,_,continuations)))
  }
  override def tailRequestFits(window: ProblemPassages.Window,covered: Int,previous: Option[ProblemPassages.Carry]): Boolean =
    try { ProblemPassageHttp.request(config.annotation,ProblemPassages.tail(window,covered),previous); true }
    catch { case _: DomainError => false }
}
