package ponygirls.retrieval.mongodb

import org.bson.BsonDocument
import ponygirls.retrieval.{RetrievalChecks, RetrievalError}

private[mongodb] final case class SearchLimits(candidates: Int, bytes: Long) {
  RetrievalChecks(candidates >= 1 && candidates <= SearchLimits.MaxCandidates && bytes >= 1 && bytes <= SearchLimits.MaxBytes,
    "config", "invalid MongoDB retrieval search bounds")
}
private[mongodb] object SearchLimits {
  val MaxCandidates = 32768
  val MaxBytes = 64L * 1024 * 1024
  val production: SearchLimits = SearchLimits(MaxCandidates, MaxBytes)
}

private[mongodb] final class SearchBudget(limits: SearchLimits) {
  private var read = 0L
  private def exceeded(resource: String): Nothing = throw RetrievalError("unavailable", s"MongoDB retrieval search exceeds its $resource bound")
  def probe: Int = limits.candidates + 1
  def check(count: Int): Unit = if (count > limits.candidates) exceeded("candidate")
  def charge(document: BsonDocument): Unit = {
    read += Encoded.bytes(document)
    if (read > limits.bytes) exceeded("read byte")
  }
}
