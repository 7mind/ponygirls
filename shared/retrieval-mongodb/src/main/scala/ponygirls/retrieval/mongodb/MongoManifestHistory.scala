package ponygirls.retrieval.mongodb

import com.mongodb.client.model.Aggregates
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, MongoFailure, ReadUnit, Stored}
import ponygirls.retrieval.{AdoptedManifest, ManifestLedger, RetrievalChecks}

/** A bounded forward read of one ledger, in the caller's snapshot. No writer or secondary index. The
  * payload prefix is chosen from server-side BSON sizes in that same snapshot; an oversized next row
  * is reported, not skipped, and never materialized by this reader. */
object MongoManifestHistory {
  final case class Row(ordinal: Long, adoption: AdoptedManifest, document: String)
  final case class Batch(rows: Vector[Row], more: Boolean, candidates: Int, examinedBytes: Long, nativeBytes: Long)

  private val Size = "nativeBytes"
  private val Order = Doc("_id" -> Doc.int(1))
  private val Name = MongoRetrieval.Manifests
  private[mongodb] def ordered(ledger: MongoManifestLedger, after: Option[Long], records: Int): Vector[Bson] =
    Vector(Aggregates.`match`(ledger.historyRange(after)), Aggregates.sort(Order), Aggregates.limit(records))
  private[mongodb] val sizes: Bson = Aggregates.project(Doc("_id" -> Doc.int(0), Size -> Doc("$bsonSize" -> Doc.text("$$ROOT"))))

  /** A nonempty continuation always resumes after the last returned ordinal. `more` with no rows
    * means the first candidate cannot fit `nativeBytes`, not that this namespace ended. */
  def seek(unit: ReadUnit, ledger: MongoManifestLedger, after: Option[Long], records: Int, nativeBytes: Long): Batch = {
    RetrievalChecks(after.forall(_ > 0) && records > 0 && records <= ManifestLedger.MaxHistory && nativeBytes > 0, "invalid", "invalid manifest history seek")
    val in = unit.in(Name)
    val candidates = in.aggregate(ordered(ledger, after, records) :+ sizes, None).map(Stored(Name, _).int(Size).toLong)
    var room = nativeBytes
    val admitted = candidates.takeWhile { size =>
      val fits = size <= room
      if (fits) room -= size
      fits
    }.size
    val rows = if (admitted == 0) Vector.empty else in.aggregate(ordered(ledger, after, admitted), None).map { doc =>
      val (ordinal, adoption, document) = ledger.historyRow(doc)
      Row(ordinal, adoption, document)
    }
    if (rows.size != admitted) throw MongoFailure.stored(Name, "_id")
    Batch(rows, admitted < candidates.size || candidates.size == records, candidates.size, candidates.sum, nativeBytes - room)
  }
}
