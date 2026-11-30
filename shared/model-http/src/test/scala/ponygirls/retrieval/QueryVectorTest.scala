package ponygirls.retrieval

import cats.effect.IO
import cats.effect.unsafe.implicits.global

class QueryVectorTest extends munit.FunSuite {
  test("U1: unavailable reasons are closed and fixed: no client is not-configured, a failed query embedding is embedding-failed") {
    def reason(error: Throwable): (String,String,Option[UnavailableReason]) = error match {
      case e: RetrievalError => (e.code,e.detail,e.reason)
      case other => fail("expected a typed retrieval error, got "+other)
    }
    val notConfigured=("unavailable","semantic retrieval is not configured; lexical-only capability",Some(UnavailableReason.NotConfigured))
    val embeddingFailed=("unavailable","query embedding failed",Some(UnavailableReason.EmbeddingFailed))
    val outage=new EmbeddingClient {
      def documents(text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("not a document call"))
      def query(text: String): IO[List[Double]] = IO.raiseError(RetrievalError("model-http","model returned HTTP 503"))
    }
    assertEquals(QueryVector(None,RetrievalMode.Semantic,"alpha").attempt.unsafeRunSync().left.map(reason),Left(notConfigured))
    assertEquals(QueryVector(Some(outage),RetrievalMode.Hybrid,"alpha").attempt.unsafeRunSync().left.map(reason),Left(embeddingFailed))
    assertEquals(QueryVector(Some(outage),RetrievalMode.Lexical,"alpha").unsafeRunSync(),None)
  }
}
