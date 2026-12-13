package chronicle.storage.clickhouse

import chronicle.{Check, HeadDualWrite, StorageFailure, StorageFailureClass, TextFold}
import io.circe.Json
import java.time.Instant
import ponygirls.clickhouse.WriteView
import ponygirls.retrieval.{DescriptionToken, ProjectionAttribute, RetrievalError, RetrievalUnit, UnavailableReason}

private[clickhouse] object ClickHouseHeadWrite {
  type Naming = (WriteView, String, StoredRevision, Option[String]) => Unit

  def install(units: ClickHouseSearchUnits, view: WriteView, owner: String, revision: StoredRevision, last: Option[String])(installed: () => Unit): Unit =
    HeadDualWrite.boundary {
      try units.writeHeadsOn(view) { heads =>
        HeadDualWrite.install(heads, owner, revision.source, revision.revision, revision.request, last.map(Instant.parse))
        installed()
      } catch {
        case error: RetrievalError if error.reason.contains(UnavailableReason.CapacityExceeded) =>
          throw StorageFailure(StorageFailureClass.UnitTooLarge, Some("metadata-head"), error)
      }
    }

  // ManifestWire charges the already encoded pair JSON as a JSON string again, and separately
  // charges its exact and folded scope terms. Leave room for the row and its bounded UUID-based keys.
  private val DescriptionRowBytes = 128L * 1024L
  private val DescriptionFraming = 2L * 1024L
  private def pairBytes(pair: ProjectionAttribute): Long = {
    val key = pair.key.value
    val value = pair.value.value
    val encoded = Json.obj("key" -> Json.fromString(key), "value" -> Json.fromString(value)).noSpaces
    Measure.json(encoded) + Measure.json(s"f$key=$value") + Measure.json(s"l$key=${TextFold.fold(value)}") + 3L
  }

  def appendDescription(heads: RetrievalUnit, token: DescriptionToken, first: Int, pairs: Vector[ProjectionAttribute]): Int = {
    val sorted = pairs.sorted(using ProjectionAttribute.ordering).iterator.map(pair => pair -> pairBytes(pair)).buffered
    var cursor = first
    while (sorted.hasNext) {
      val (one, cost) = sorted.next()
      val page = Vector.newBuilder[ProjectionAttribute]
      page += one
      var bytes = DescriptionFraming + cost
      while (sorted.hasNext && bytes + sorted.head._2 <= DescriptionRowBytes) {
        val (pair, charge) = sorted.next()
        page += pair
        bytes += charge
      }
      // A singleton cannot be split. For it, leave admission to the adapter's exact row check.
      val batch = page.result()
      val end = heads.appendDescription(token, cursor, batch)
      Check(end == cursor + batch.size, "internal", "incomplete head description page")
      cursor = end
    }
    cursor
  }
}
