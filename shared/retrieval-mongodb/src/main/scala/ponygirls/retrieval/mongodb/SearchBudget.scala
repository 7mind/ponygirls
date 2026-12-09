package ponygirls.retrieval.mongodb

import org.bson.{BsonDocument, BsonNull, BsonValue}
import ponygirls.mongodb.{Doc, Reads, Stored}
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
  def check(count: Long): Unit = if (count > limits.candidates) exceeded("candidate")

  /** Ask for one fixed-size summary of the projected response before asking for the response itself. Both
    * statements run in the same unit: no bytes of a rejected payload have to fit in the driver's buffer. */
  def admit(from: Reads, rows: Seq[BsonDocument], candidates: Option[BsonValue]): Unit = {
    val totals = Doc("_id" -> BsonNull.VALUE, "bytes" -> Doc("$sum" -> Doc("$bsonSize" -> Doc.text("$$ROOT"))))
    candidates.foreach(count => totals.append("candidates", Doc("$sum" -> count)))
    from.aggregate(rows :+ Doc("$group" -> totals), None).headOption.foreach { raw =>
      val size = Stored(from.name, raw)
      candidates.foreach(_ => check(Fields.number(size, "candidates").longValue))
      val bytes = Fields.number(size, "bytes").longValue
      if (bytes > limits.bytes - read) exceeded("read byte")
      read += bytes
    }
  }
  def fetch(from: Reads, rows: Seq[BsonDocument], candidates: Option[BsonValue]): Vector[BsonDocument] = {
    admit(from, rows, candidates)
    from.aggregate(rows, None)
  }
}
