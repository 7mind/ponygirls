package chronicle.storage.mongodb

import chronicle.{Check, CollectorProgress, CollectorProgressStore, DomainError, Wire}
import chronicle.api.{CollectorProgressAck, CollectorProgressUpdate}
import java.time.Instant
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoFailure, Query, ReadUnit, Stored, WriteUnit}
import scala.concurrent.duration.FiniteDuration

/** The collectors' last reports, a document each under its owner's id and the collector's id (`<owner>/<collector>`,
  * [[Keys]]): `sequence`, the report's sequence, which a newer report is compared with without the report being read;
  * `report`, the report as it came, as the text of its wire JSON, so that a number beyond 2^53 stays what it was; and
  * `received`, when it was received, in microseconds. The report holds the collector's id, and the key the owner's:
  * the documents of an owner are the keys under the owner's id ([[Keys.under]]), read and counted by the collection's
  * own index, so the collection has no other. Only a newer report's unit writes a document
  * ([[MongoCollectorProgress]]); a read of Activity reads an owner's in its own unit ([[MongoActivity]]).
  *
  * A document holds what the port was given: the route bounds a report at `CollectorProgress.maxBodyBytes`, and one
  * that the port is given beyond what a document holds (`MongoStore.DocumentBytes`) fails its unit `unit-too-large`.
  *
  * Where the account plane would attach: the removal of an owner removes the documents under the owner's id. */
private[mongodb] object Collectors {
  val collection: Collection = Collection("ch_collectors", Vector.empty)
  private val Sequence = "sequence"
  private val Report = "report"
  private val Received = "received"
  private[mongodb] def id(owner: String, collector: String): String = Keys.of(Keys.text(owner), Keys.text(collector))
  /** Invert only the spells of the native key that the product writer can make. */
  private[mongodb] def named(native: String): (String, String) = {
    def unescape(part: String): String = part.replace("%2F", "/").replace("%25", "%")
    native.split(Keys.Separator, -1) match {
      case Array(a, b) if id(unescape(a), unescape(b)) == native => unescape(a) -> unescape(b)
      case _ => throw MongoFailure.stored(collection.name, "_id")
    }
  }
  private[mongodb] def reportJson(report: CollectorProgressUpdate): io.circe.Json = Wire.encode(CollectorProgressUpdate.codecJson, report)
  /** The report of a document of `owner`'s and when it was received. A report that the wire does not read, one whose
    * sequence is not the document's and one of another collector than the document's key names is no document of
    * this store's. */
  private def kept(owner: String)(document: BsonDocument): (CollectorProgressUpdate, Instant) =
    checked(owner, document)._1

  private[mongodb] def checked(owner: String, document: BsonDocument): ((CollectorProgressUpdate, Instant), io.circe.Json) = {
    val stored = Stored(collection.name, document)
    val (json, report) = try {
      val parsed = Wire.parse(stored.text(Report))
      parsed -> Wire.decode(CollectorProgressUpdate.codecJson, parsed)
    } catch { case _: DomainError => throw MongoFailure.stored(collection.name, Report) }
    if (report.sequence != stored.long(Sequence)) throw MongoFailure.stored(collection.name, Sequence)
    if (stored.id != id(owner, report.collectorId)) throw MongoFailure.stored(collection.name, "_id")
    (report -> stored.instant(Received)) -> json
  }
  /** The sequence of the report that the store keeps of the owner's collector in the unit's state. */
  def sequence(unit: ReadUnit, owner: String, collector: String): Option[Long] =
    collection.in(unit).first(Query.id(id(owner, collector)).projected(Doc(Sequence -> Doc.int(1)))).map(Stored(collection.name, _).long(Sequence))
  /** How many collectors the owner has in the unit's state: one statement, which reads no document. */
  def count(unit: ReadUnit, owner: String): Long = collection.in(unit).count(Keys.under(Keys.text(owner)), None)
  /** The owner's collectors with their last reports and the instants they were received, in the order of the ids'
    * UTF-8 bytes ([[Keys.textOrder]]), as PostgreSQL answers them by `ORDER BY collector_id` under the C collation.
    * One statement, within `within` (None: the store's bound of a statement). The order is made here: the keys' own
    * order is another one for an id that holds `/` or `%` ([[Keys.text]]), which the port's caller admits in no id
    * and the store keeps. */
  def of(unit: ReadUnit, owner: String, within: Option[FiniteDuration]): List[(CollectorProgressUpdate, Instant)] = {
    val owned = Query(Keys.under(Keys.text(owner)))
    collection.in(unit).all(within.fold(owned)(bound => owned.within(bound))).map(kept(owner)).toList.sortBy(_._1.collectorId)(using Keys.textOrder)
  }
  /** The document of the owner's collector with `report` as its last report, in the place of the one before. An
    * instant beyond what 64 bits of microseconds hold is no time of a receipt: `ArithmeticException`, and nothing is
    * written. */
  def put(unit: WriteUnit, owner: String, report: CollectorProgressUpdate, received: Instant): Unit =
    collection.in(unit).put(insertionDocument(owner, report, received))

  private[mongodb] def insertionDocument(owner: String, report: CollectorProgressUpdate, received: Instant): BsonDocument =
    Doc("_id" -> Doc.text(id(owner, report.collectorId)), Sequence -> Doc.long(report.sequence),
      Report -> Doc.text(reportJson(report).noSpaces), Received -> Doc.instant(received))
}

/** `CollectorProgressStore` on the MongoDB storage ([[Collectors]]).
  *
  * A report is one unit that may write ([[Units.CollectorReport]]). It reads the owner's user and the sequence kept
  * of the collector and decides of its own state, every refusal before its write: `unauthorized` unless the owner is
  * an enabled user; a report whose sequence is not above the kept one is acknowledged with the kept sequence and
  * writes nothing, so its unit commits nothing, moves no head and cannot be refused for another writer; a collector
  * that the owner does not have yet is counted in by one statement more and refused `invalid` beyond
  * `CollectorProgress.maxCollectors`. The unit writes one document, which is one index entry.
  *
  * The count and the document are of one unit. In a process the units run one after the other, so the second of two
  * reports that would each make an owner's hundredth collector finds a hundred. Between processes the one of two
  * such units that ends later is refused, the store's `conflict-with-writer`, at its end, or at its write where both
  * report the same collector, and nothing of it exists; made again, as the route makes it, it reads what the other
  * left.
  *
  * A time of receipt is kept in microseconds, cut: a `receivedAt` with finer digits is answered up to a microsecond
  * earlier, as PostgreSQL keeps a time in microseconds. A collector's id of any length is kept, as on PostgreSQL; the
  * port's caller admits 128 characters (`CollectorProgress.validate`). */
final class MongoCollectorProgress private[mongodb] (storage: StorageUnits) extends CollectorProgressStore {
  def update(owner: String, report: CollectorProgressUpdate, receivedAt: Instant): CollectorProgressAck = storage.unit(Units.CollectorReport) { unit =>
    Check(Users.get(unit, owner).exists(_.enabled), "unauthorized", "owner disabled")
    val kept = Collectors.sequence(unit, owner, report.collectorId)
    kept.filter(_ >= report.sequence) match {
      case Some(held) => CollectorProgressAck(held, false)
      case None =>
        if (kept.isEmpty) Check(Collectors.count(unit, owner) < CollectorProgress.maxCollectors, "invalid", "collector identity limit")
        Collectors.put(unit, owner, report, receivedAt)
        CollectorProgressAck(report.sequence, true)
    }
  }
  /** One unit that only reads. No user is asked: what the collectors of a disabled owner reported stays readable,
    * and an owner the store does not know has none. */
  def status(owner: String): List[(CollectorProgressUpdate, Instant)] = storage.reading(Collectors.of(_, owner, None))
}
