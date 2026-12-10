package ponygirls.retrieval.mongodb

import org.bson.{BsonDocument, BsonNull, BsonValue}
import ponygirls.mongodb.{Doc, MongoStore, Reads, Stored}
import ponygirls.retrieval.{RetrievalChecks, RetrievalError, UnavailableReason}

private[mongodb] final case class SearchLimits(candidates: Int, bytes: Long, scopeCommandBytes: Int) {
  RetrievalChecks(candidates >= 1 && candidates <= SearchLimits.MaxCandidates && bytes >= 1 && bytes <= SearchLimits.MaxBytes,
    "config", "invalid MongoDB retrieval search bounds")
  RetrievalChecks(scopeCommandBytes >= 1 && scopeCommandBytes <= SearchLimits.MaxScopeCommandBytes,
    "config", "invalid MongoDB scope command bound")
}
private[mongodb] object SearchLimits {
  val MaxCandidates = 32768
  val MaxBytes = 64L * 1024 * 1024
  val MaxScopeCommandBytes: Int = MongoStore.DocumentBytes
  def apply(candidates: Int, bytes: Long): SearchLimits = SearchLimits(candidates, bytes, MaxScopeCommandBytes)
  val production: SearchLimits = SearchLimits(MaxCandidates, MaxBytes, MaxScopeCommandBytes)
}

private[mongodb] final class SearchBudget(limits: SearchLimits) {
  private var read = 0L
  private def exceeded(resource: String): Nothing = throw RetrievalError("unavailable", s"MongoDB retrieval search exceeds its $resource bound")
  def probe: Int = limits.candidates + 1
  def check(count: Long): Unit = if (count > limits.candidates) exceeded("candidate")

  private def requireRoom(bytes: Long, refuse: => Nothing): Unit =
    if (bytes > limits.bytes - read) refuse
  private def consume(bytes: Long, refuse: => Nothing): Unit = {
    requireRoom(bytes, refuse)
    read += bytes
  }
  private def capacity: Nothing = throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)

  /** T3 uses the same BSON byte measure, including the summary itself; its windows and exact counts are
    * not limited by the ordinary search's candidate probe. `read` checks the remaining time on each command. */
  def fetchRank(from: Reads, rows: Seq[BsonDocument])(read: Seq[BsonDocument] => Vector[BsonDocument]): Vector[BsonDocument] = {
    val totals = Doc("_id" -> BsonNull.VALUE, "bytes" -> Doc("$sum" -> Doc("$toLong" -> Doc("$bsonSize" -> Doc.text("$$ROOT")))))
    requireRoom(SearchBudget.MeasureReplyBytes, capacity)
    read(rows :+ Doc("$group" -> totals)).headOption.fold(Vector.empty[BsonDocument]) { raw =>
      consume(Encoded.bytes(raw), capacity)
      consume(Fields.number(Stored(from.name, raw), "bytes").longValue, capacity)
      read(rows)
    }
  }

  /** Ask for one fixed-size summary of the projected response before asking for the response itself. Both
    * statements run in the same unit: no bytes of a rejected payload have to fit in the driver's buffer. */
  def admit(from: Reads, rows: Seq[BsonDocument], candidates: Option[BsonValue]): Unit = {
    val totals = Doc("_id" -> BsonNull.VALUE, "bytes" -> Doc("$sum" -> Doc("$bsonSize" -> Doc.text("$$ROOT"))))
    candidates.foreach(count => totals.append("candidates", Doc("$sum" -> count)))
    from.aggregate(rows :+ Doc("$group" -> totals), None).headOption.foreach { raw =>
      val size = Stored(from.name, raw)
      candidates.foreach(_ => check(Fields.number(size, "candidates").longValue))
      val bytes = Fields.number(size, "bytes").longValue
      consume(bytes, exceeded("read byte"))
    }
  }
  def fetch(from: Reads, rows: Seq[BsonDocument], candidates: Option[BsonValue]): Vector[BsonDocument] = {
    admit(from, rows, candidates)
    from.aggregate(rows, None)
  }
}

private[mongodb] object SearchBudget {
  // A measure is empty or one document with a null _id and a single int64/double byte total.
  private val MeasureReplyBytes = Encoded.bytes(Doc("_id" -> BsonNull.VALUE, "bytes" -> Doc.long(0L))).toLong
}
