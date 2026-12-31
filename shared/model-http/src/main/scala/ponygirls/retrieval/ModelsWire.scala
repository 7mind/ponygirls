package ponygirls.retrieval

import baboon.runtime.shared.{BaboonBinCodec, BaboonCodecContext, BaboonJsonCodec}
import io.circe.Json
import ponygirls.models.api
import ponygirls.wire.Ueba
import java.util.Locale
import scala.util.Try

/** The service owns admission, response headers, status and the shape of its refusals. Only the local projection
  * between that service and ModelsPlane uses Json. A body is one Summary, History or Failure in compact UEBA. */
object ModelsWire {
  // Allow room for configuration texts in addition to the plane's bound on readings and manifests.
  private val MaxFrameBytes = 4 * 1024 * 1024
  private val Context = BaboonCodecContext.Compact
  private def invalid = new IllegalArgumentException("invalid Models response")

  def encodeResponse(path: String, status: Int, value: Json): Array[Byte] =
    // In particular, never propagate a generated JSON decoder's error containing the input object.
    Try(resource(path, status).encode(value)).fold(_ => throw invalid, identity)

  def decodeResponse(path: String, status: Int, bytes: Array[Byte]): Either[Throwable, Json] = Try {
    require(bytes.length <= MaxFrameBytes)
    resource(path, status).decode(bytes)
  }.toEither.left.map(_ => invalid)

  private final class Resource[A](json: BaboonJsonCodec[A], binary: BaboonBinCodec[A], input: Json => Json, output: Json => Json) {
    def encode(value: Json): Array[Byte] = Ueba.encode(binary, json.decode(Context, input(value)).toTry.get)
    def decode(bytes: Array[Byte]): Json = output(json.encode(Context, Ueba.decode(binary, bytes).toTry.get))
  }
  private def resource(path: String, status: Int): Resource[?] = {
    if (status == 200 && path == ModelsPlane.Root)
      new Resource(api.Summary.codecJson, api.Summary.codecUeba, summaryInput, summaryOutput)
    else if (status == 200 && HistoryRange.values.exists(range => path == s"${ModelsPlane.Root}/history/${range.code}"))
      new Resource(api.History.codecJson, api.History.codecUeba, historyInput, historyOutput)
    else if (status >= 400 && status < 600 && path.startsWith("/api/models/"))
      new Resource(api.Failure.codecJson, api.Failure.codecUeba, failureInput, failureOutput)
    else throw invalid
  }

  // Generated JSON codecs require explicit nulls even for optional members. The plane omits some of those and
  // deliberately includes others (no index, no adoption, no percentile or point, etc.). Keep the distinction.
  extension (value: Json) {
    private def member(name: String): Json = value.asObject.flatMap(_(name)).getOrElse(throw invalid)
    private def update(name: String)(f: Json => Json): Json = value.mapObject(_.add(name, f(value.member(name))))
    private def rename(from: String, to: String): Json = value.mapObject(_.remove(from).add(to, value.member(from)))
    private def fill(names: String*): Json = value.mapObject(obj => names.foldLeft(obj) { (fields, name) =>
      if (fields.contains(name)) fields else fields.add(name, Json.Null)
    })
    private def omit(names: String*): Json = value.mapObject(obj => names.foldLeft(obj) { (fields, name) =>
      if (fields(name).exists(_.isNull)) fields.remove(name) else fields
    })
    private def variant: (String, Json) = value.asObject.flatMap(_.toList.headOption).getOrElse(throw invalid)
  }

  private def summaryInput(value: Json): Json = value.fill("annotation")
    .update("annotation")(_.fill("profileIdentity"))
    .update("embedding")(_.fill("rebuilding", "earlierTruncated")
      .update("identity") { identity =>
        val state = identity.member("state").asString.getOrElse(throw invalid)
        Json.obj(state.capitalize -> identity.mapObject(_.remove("state")))
      }
      .update("earlier")(_.mapArray(_.map(_.fill("embedded", "at")))))

  private def summaryOutput(value: Json): Json = value
    .update("annotation")(_.omit("profileIdentity")).omit("annotation")
    .update("embedding")(_.omit("rebuilding", "earlierTruncated")
      .update("identity") { identity =>
        val (tag, payload) = identity.variant
        payload.mapObject(_.add("state", Json.fromString(tag.toLowerCase(Locale.ROOT))))
      }
      .update("earlier")(_.mapArray(_.map(_.update("embedded")(counts).omit("embedded", "at")))))
    .update("index") { index =>
      List("sources", "embedded", "pending", "failed").foldLeft(index)((obj, name) => obj.update(name)(counts))
    }

  // Baboon's i64 JSON projection is decimal text. Restore integral readings only in numeric fields, never in ids,
  // revisions or times. Nested histograms, failures and index series can all contain gaps.
  private def counts(value: Json): Json = value.asString match {
    case Some(number) => Json.fromLong(number.toLong)
    case None => value.mapArray(_.map(counts)).mapObject(_.mapValues(counts))
  }
  private val OptionalCounters = List("texts", "bytes", "inputTokens", "outputTokens", "usageCalls", "inFlightMax")
  private val Measures = OptionalCounters ++ List("completed", "cancelled", "failed", "waitTime", "request", "total")
  private def measuresInput(value: Json): Json = value.fill(OptionalCounters*).rename("wait", "waitTime")
  private def measuresOutput(value: Json): Json = Measures.foldLeft(value)((obj, name) => obj.update(name)(counts))
    .omit(OptionalCounters*).rename("waitTime", "wait")
  private def historyInput(value: Json): Json = value.update("calls")(_.mapArray(_.map { entry =>
    measuresInput(entry).update("range")(measuresInput)
  }))
  private def historyOutput(value: Json): Json = value.update("index")(counts).update("calls")(_.mapArray(_.map { entry =>
    measuresOutput(entry).update("range")(totals => measuresOutput(totals).update("busiest")(_.update("calls")(counts)))
  }))

  // The host's own failure projection identifies the branch. Manure's Result.Error is the only result possible
  // here: carry its request id and failure, without depending on the rest of the management protocol.
  private def failureInput(value: Json): Json = {
    val fields = value.asObject.getOrElse(throw invalid)
    if (fields.contains("requestId")) Json.obj("Manure" -> Json.obj("requestId" -> value.member("requestId"),
      "failure" -> value.member("result").member("Error").member("failure")))
    else if (fields.contains("spans")) Json.obj("Haystack" -> value)
    else if (fields.contains("reason")) Json.obj("Blabber" -> value)
    else Json.obj("Chronicle" -> value)
  }
  private def failureOutput(value: Json): Json = value.variant match {
    case ("Manure", payload) => Json.obj("requestId" -> payload.member("requestId"),
      "result" -> Json.obj("Error" -> Json.obj("failure" -> payload.member("failure"))))
    case (_, payload) => payload
  }
}
