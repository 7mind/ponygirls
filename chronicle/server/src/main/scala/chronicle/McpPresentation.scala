package chronicle

import chronicle.api.*
import io.circe.Json

enum McpResponseFormat { case Json,Text }
/** What a caller of `tool` can request instead of its complete text result over the cap, beside the default json format. */
final case class McpTextAlternatives(tool: String,alternatives: List[String])

object McpPresentation {
  def format(arguments: Json): McpResponseFormat = {
    Check(arguments.isObject,"invalid","arguments object required")
    arguments.hcursor.downField("responseFormat").focus match {
      case None => McpResponseFormat.Json
      case Some(value) if value.asString.contains("json") => McpResponseFormat.Json
      case Some(value) if value.asString.contains("text") => McpResponseFormat.Text
      case _ => throw DomainError("invalid","responseFormat must be json or text")
    }
  }
  private def content(text: String,error: Boolean): Json = Json.obj(
    "content"->Json.arr(Json.obj("type"->Json.fromString("text"),"text"->Json.fromString(text))),"isError"->Json.fromBoolean(error))

  private val jsonAlternative = "responseFormat json or no responseFormat (the default format, not subject to this limit)"
  /** The refusal of a complete text result over the cap names the cap, the tool and what to request instead. */
  private def textLimitDetail(instead: McpTextAlternatives): String =
    s"${instead.tool} result exceeds the ${McpRunLimits.maximumResultBytes}-byte limit of responseFormat text (readable text plus structuredContent). Instead use: "+
      (jsonAlternative::instead.alternatives).mkString("; ")+"."

  /** The member of a result's `_meta` that holds the id of the session a read resolved from a producer's session id. */
  val namedSession = "sessionId"
  /** `value` with the session its read resolved (`named`), for a read that named its session by the producer's id. */
  private def resolved(value: Json,named: Option[String]): Json =
    named.fold(value)(id => value.mapObject(_.add("_meta",Json.obj(namedSession->Json.fromString(id)))))
  /** The session a result presents: the one its read resolved from a producer's session id, which the result carries in
    * `_meta` (the one place that id is kept: the read writes it, the text and its projection for a model read it),
    * else the `sessionId` of the request. */
  private def presentedSession(arguments: Json,value: Json): Option[String] = value.hcursor.downField("_meta").focus match {
    case None => arguments.hcursor.get[String]("sessionId").toOption
    case Some(meta) =>
      Check(meta.asObject.exists(_.keys.toSet==Set(namedSession)),"mcp-result-limit","invalid result metadata")
      Some(meta.hcursor.get[String](namedSession).fold(_ => throw DomainError("mcp-result-limit","invalid result metadata"),identity))
  }
  def result(value: Result,selected: McpResponseFormat,sessionId: Option[String],instead: McpTextAlternatives): Json = result(value,selected,sessionId,None,instead)
  /** `named`: the id of the session that was read, when the request named it by the producer's id. The result then
    * carries it as `_meta.sessionId`, in both formats, and its text is rendered of that session. */
  def result(value: Result,selected: McpResponseFormat,sessionId: Option[String],named: Option[String],instead: McpTextAlternatives): Json = {
    val canonical=Wire.encode(Result.codecJson,value)
    selected match {
      case McpResponseFormat.Json => resolved(content(canonical.noSpaces,false),named)
      case McpResponseFormat.Text => bounded(resolved(content(McpText.render(value,named.orElse(sessionId)),false).mapObject(_.add("structuredContent",canonical)),named),textLimitDetail(instead))
    }
  }
  def failure(value: Failure,selected: McpResponseFormat): Json = selected match {
    case McpResponseFormat.Json => content(Wire.encode(Failure.codecJson,value).noSpaces,true)
    case McpResponseFormat.Text => bounded(content(McpText.failure(value),true).mapObject(_.add("structuredContent",Wire.encode(Failure.codecJson,value))),McpRunJson.byteLimitExceeded)
  }
  private def bounded(value: Json,byteLimitDetail: String): Json = {
    McpRunJson.check(value,McpRunLimits.maximumResultBytes,"mcp-result-limit",byteLimitDetail)
    value
  }

  /** Only opt-in text is projected; legacy model input is byte-for-byte unchanged. */
  def modelContent(arguments: Json,value: Json): String = format(arguments) match {
    case McpResponseFormat.Json => value.noSpaces
    case McpResponseFormat.Text =>
      Check(value.asObject.exists(members => (members.keys.toSet-"_meta")==Set("content","isError","structuredContent")),"mcp-result-limit","invalid text result envelope")
      val c=value.hcursor
      val blocks=c.get[List[Json]]("content").fold(_ => throw DomainError("mcp-result-limit","invalid text content"),identity)
      Check(blocks.size==1 && blocks.head.asObject.exists(_.keys.toSet==Set("type","text")) && blocks.head.hcursor.get[String]("type").toOption.contains("text"),"mcp-result-limit","one text block required")
      val text=blocks.head.hcursor.get[String]("text").fold(_ => throw DomainError("mcp-result-limit","text required"),identity)
      val error=c.get[Boolean]("isError").fold(_ => throw DomainError("mcp-result-limit","isError required"),identity)
      val canonical=c.downField("structuredContent").focus.get
      val expected=if(error) McpText.failure(Wire.decode(Failure.codecJson,canonical))
        else McpText.render(Wire.decode(Result.codecJson,canonical),presentedSession(arguments,value))
      Check(text==expected,"mcp-result-limit","text does not match the canonical presentation")
      text
  }
}
