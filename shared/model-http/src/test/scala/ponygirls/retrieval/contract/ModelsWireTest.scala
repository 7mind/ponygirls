package ponygirls.retrieval.contract

import io.circe.{Json, parser}
import ponygirls.models.api
import ponygirls.retrieval.{ModelsPlane, ModelsWire}
import ponygirls.wire.Ueba
import java.nio.charset.StandardCharsets.UTF_8

class ModelsWireTest extends munit.FunSuite {
  private val root = ModelsPlane.Root
  private def projection(text: String): Json = parser.parse(text).fold(throw _, identity)
  private def roundTrip(path: String, status: Int, value: Json): Array[Byte] = {
    val bytes = ModelsWire.encodeResponse(path, status, value)
    assertEquals(ModelsWire.decodeResponse(path, status, bytes), Right(value))
    bytes
  }

  test("the plane's complete example answers survive the transport, including gaps and omitted counters") {
    val examples = projection(ModelsAnswerExamples.stored).asObject.getOrElse(fail("expected examples"))
    assert(examples.nonEmpty)
    examples.toList.foreach { (name, value) =>
      val range = value.hcursor.get[Option[String]]("range").fold(throw _, identity)
      val path = range.fold(root)(r => s"$root/history/$r")
      val bytes = roundTrip(path, 200, value)
      assert(ModelsWire.decodeResponse(path, 200, bytes.dropRight(1)).isLeft, name)
      assert(ModelsWire.decodeResponse(path, 200, bytes :+ 0.toByte).isLeft, name)
      assert(ModelsWire.decodeResponse(path, 200, value.noSpaces.getBytes(UTF_8)).isLeft, name)
    }
  }

  test("the generated client reads exact wide counts, numeric-looking identifiers and the optional annotation profile") {
    val at = "2026-03-01T04:05:06.123456789Z"
    val profile = "000024"
    val annotation = api.Annotation("測定", "1205", "test", Some(profile))
    val index = api.IndexReading(at, Long.MaxValue, 9007199254740993L, 123, 0)
    val value = projection(s"""{"version":${ModelsPlane.Version},"at":"$at","embedding":null,
      "annotation":{"model":"測定","revision":"1205","policy":"test","profileIdentity":"$profile"},
      "index":{"minute":"$at","sources":${index.sources},"embedded":${index.embedded},"pending":123,"failed":0}}""")
    val bytes = roundTrip(root, 200, value)
    assertEquals(Ueba.decode(api.Summary.codecUeba, bytes), Right(api.Summary(ModelsPlane.Version, at, None, Some(annotation), Some(index))))
    assert(ModelsWire.decodeResponse(s"$root/history/1h", 200, bytes).isLeft)
    assert(ModelsWire.decodeResponse(root, 401, bytes).isLeft)
    assert(ModelsWire.decodeResponse(s"$root/history/2h", 200, bytes).isLeft)
    assert(ModelsWire.decodeResponse(s"$root/", 200, bytes).isLeft)
    intercept[IllegalArgumentException](ModelsWire.encodeResponse(root, 200, value.mapObject(_.remove("at"))))
  }

  test("each host's rejection keeps its own information, even for an unknown Models path") {
    val path = s"$root/history/unknown"
    val envelopes = List(
      """{"code":"not-found","message":"unknown endpoint"}""",
      """{"code":"not-found","message":"unknown operation","reason":null}""",
      """{"code":"forbidden","message":"refused","reason":"session-only"}""",
      """{"code":"not-found","message":"not found","spans":[],"currentRevision":null}""",
      """{"code":"conflict","message":"changed","spans":[{"message":"位置","start":1,"end":2}],"currentRevision":4}""",
      """{"requestId":"00000000-0000-0000-0000-000000000000","result":{"Error":{"failure":{"code":"NotFound","message":"not-found","retryAfterSeconds":null}}}}""",
      """{"requestId":"00112233-4455-6677-8899-aabbccddeeff","result":{"Error":{"failure":{"code":"Unavailable","message":"unavailable","retryAfterSeconds":7}}}}""")
    envelopes.foreach { text =>
      val bytes = roundTrip(path, 404, projection(text))
      assert(Ueba.decode(api.Failure.codecUeba, bytes).isRight)
      assert(ModelsWire.decodeResponse(root, 200, bytes).isLeft)
      assert(ModelsWire.decodeResponse("/api/account/v1", 404, bytes).isLeft)
      assert(ModelsWire.decodeResponse(path, 404, text.getBytes(UTF_8)).isLeft)
      assert(ModelsWire.decodeResponse(path, 404, bytes :+ 0.toByte).isLeft)
    }
  }
}
