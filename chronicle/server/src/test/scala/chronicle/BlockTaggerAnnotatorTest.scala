package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.api.Message
import io.circe.Json
import org.http4s.{Message as _, *}
import org.http4s.client.Client
import ProblemPassages.*

class BlockTaggerAnnotatorTest extends munit.FunSuite {
  private def win(messages: List[Message]): Window = Source(messages).next(SourceCursor.start).get

  test("dense toolResult and bashExecution messages coalesce into single units while preserving human cuts and Unicode scalar offsets") {
    val logBlock = (1 to 12).map(i => s"line $i: pool=chronicle-worker timeout_ms=5000\n").mkString
    val messages = List(
      Message("m0", None, "user", "Fix 🚀 timeout\n(tab 3 active)", None, 0),
      Message("m1", None, "toolResult", logBlock, None, 1),
      Message("m2", None, "bashExecution", logBlock, None, 2),
      Message("m3", None, "assistant", "Raised maxConnections to 32.", None, 3),
    )
    val w = win(messages)
    val items = BlockTagger.messageUnits(w)
    // m0 splits into 2 lines; m1 coalesces into 1; m2 coalesces into 1; m3 is 1 line -> 5 units total
    assertEquals(items.size, 5)
    assertEquals(items(0).role, "user")
    // "Fix 🚀 timeout\n" has 14 Unicode scalars (🚀 is 1 scalar, 2 UTF-16 chars)
    assertEquals(items(0).end, Point(0, 14))
    assertEquals(items(1).role, "user")
    assertEquals(items(1).end, Point(1, 0))
    assertEquals(items(2).role, "toolResult")
    assertEquals(items(3).role, "bashExecution")
    assertEquals(items(4).role, "assistant")
    assertEquals(items(4).end, w.terminal)

    // Compact tagger view abbreviates dense output blocks to <= ViewChars
    val chunks = BlockTagger.compactChunks(w, None, items)
    assertEquals(chunks.size, items.size + 1)
    assert(chunks(3).length < logBlock.length)
    assert(chunks(3).contains("\u2026"))
  }

  test("margin penalizes spurious NEW inside an open output message but not on a new message") {
    val messages = List(
      Message("m0", None, "user", "Check disk usage", None, 0),
      Message("m1", None, "assistant", "Line one\nLine two", None, 1),
      Message("m2", None, "assistant", "Separate message", None, 2),
    )
    val w = win(messages)
    val items = BlockTagger.messageUnits(w)
    assertEquals(items.size, 4)
    // Unit 0 (user): NEW; Unit 1 (m1 line 1): CONTINUE; Unit 2 (m1 line 2, interior): NEW=2.5 vs CONTINUE=2.0 -> penalized to 1.5 -> CONTINUE;
    // Unit 3 (m2, new messageId): NEW=2.5 vs CONTINUE=2.0 -> NOT penalized -> NEW
    val logits = Vector(
      Vector(0.0, 5.0, 0.0),
      Vector(0.0, 0.0, 5.0),
      Vector(0.0, 2.5, 2.0),
      Vector(0.0, 2.5, 2.0),
    )
    val preds = BlockTagger.decodeBlocks(w, None, items, logits, margin = 1.0)
    assertEquals(preds, Vector(BlockTagger.New, BlockTagger.Continue, BlockTagger.Continue, BlockTagger.New))
  }

  test("whitespace-only units never open a task or produce empty notes") {
    val messages = List(
      Message("m0", None, "user", "   \nInvestigate failure\n   ", None, 0),
    )
    val w = win(messages)
    val items = BlockTagger.messageUnits(w)
    assertEquals(items.size, 3)
    // Model tries to predict NEW on all 3 units; leading whitespace becomes Context, trailing whitespace attaches as Continue
    val logits = Vector.fill(3)(Vector(0.0, 5.0, 0.0))
    val dec = BlockTagger.decision(w, None, items, logits, margin = 1.0)
    assertEquals(dec.parts.size, 2)
    assertEquals(dec.parts(0).kind, Kind.Context)
    assertEquals(dec.parts(1).kind, Kind.Problem)
    assertEquals(dec.parts(1).continuePrevious, false)
    assert(dec.parts(1).summary.contains("Investigate failure"))
  }

  test("previous carry uses initialSummary so prior prefix does not recursively nest") {
    val messages = List(
      Message("m5", None, "toolResult", "pg_pool active=32 max=32 timeout_ms=5000", None, 5),
    )
    val w = win(messages)
    val items = BlockTagger.messageUnits(w)
    val priorWindow = win(List(Message("m4", None, "assistant", "checking", None, 4)))
    val priorDecision = Decision(Vector(Part(Point(0, 0), priorWindow.terminal, false, "user: Diagnose pool exhaustion", List("pool"))))
    val state1 = ProblemPassages.accept(ProblemPassages.State.start(java.util.UUID.randomUUID(), java.util.UUID.randomUUID()), priorWindow, priorDecision).state
    val carry = state1.carry.get.copy(updatedSummary = "prior: user: Diagnose pool exhaustion \u00b7 toolResult: old output")
    val logits = Vector(Vector(0.0, 0.0, 5.0))
    val dec = BlockTagger.decision(w, Some(carry), items, logits, margin = 1.0)
    assertEquals(dec.parts.size, 1)
    assertEquals(dec.parts(0).continuePrevious, true)
    assert(dec.parts(0).summary.startsWith("prior: user: Diagnose pool exhaustion"))
    assert(!dec.parts(0).summary.contains("prior: prior:"))
    assert(!dec.parts(0).tags.contains("toolresult"))
  }

  test("TaggerProblemPassageAnnotator round-trips through ModelHttp and returns validated Decision") {
    val base = Fixtures.config()
    val cfg = base.copy(annotation = base.annotation.copy(protocol = AnnotationProtocol.BlockTagger, transitionMargin = 1.0))
    val w = win(List(
      Message("m0", None, "user", "List nonempty census partitions\n(tab 3 selected)", None, 0),
    ))
    val app = HttpApp[IO] { req =>
      req.as[String].map { body =>
        val json = Wire.parse(body)
        val chunks = json.hcursor.get[Vector[String]]("chunks").toOption.get
        assertEquals(chunks.size, 3) // prefix + 2 line units
        val resp = Json.obj(
          "ok" -> Json.True,
          "prompt_tokens" -> Json.fromInt(240),
          "logits" -> Json.arr(
            Json.arr(Json.fromDoubleOrNull(0.0), Json.fromDoubleOrNull(5.0), Json.fromDoubleOrNull(0.0)),
            Json.arr(Json.fromDoubleOrNull(5.0), Json.fromDoubleOrNull(0.0), Json.fromDoubleOrNull(0.0)),
          ),
          "usage" -> Json.obj("prompt_tokens" -> Json.fromInt(240), "completion_tokens" -> Json.fromInt(0), "total_tokens" -> Json.fromInt(240)),
        )
        Response[IO](Status.Ok).withEntity(resp.noSpaces)
      }
    }
    val annotator = new TaggerProblemPassageAnnotator(ModelFixtures.http(Client.fromHttpApp(app), cfg), cfg)
    val dec = annotator.annotate("owner", w, None).unsafeRunSync()
    assertEquals(dec.parts.size, 2)
    assertEquals(dec.parts(0).kind, Kind.Problem)
    assertEquals(dec.parts(0).end, Point(0, 32))
    assert(dec.parts(0).summary.contains("List nonempty census partitions"))
    assertEquals(dec.parts(1).kind, Kind.Context)
    assertEquals(dec.parts(1).end, w.terminal)
  }
}
