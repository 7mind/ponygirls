package ponygirls.mongodb

import org.bson.{BsonDocument, RawBsonDocument}
import org.bson.codecs.BsonDocumentCodec
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** A unit's admission charges, including declarations, and the BSON sizes of the documents it wrote (the
  * resulting document for a replacement, the removed document for a deletion). Not wire or disk bytes. */
final case class WriteCost(documents: Long, indexEntries: Long, bsonBytes: Long)
final case class MeasuredCommit(head: Long, cost: WriteCost) {
  private[mongodb] def attach(marker: BsonDocument): BsonDocument = {
    require(!marker.containsKey(MeasuredCommit.Field), "the runtime supplies the marker's measurement")
    marker.clone().append(MeasuredCommit.Field, Doc("head" -> Doc.long(head), "documents" -> Doc.long(cost.documents),
      "indexEntries" -> Doc.long(cost.indexEntries), "bsonBytes" -> Doc.long(cost.bsonBytes)))
  }
}
object MeasuredCommit {
  private val Field = "measured"
  def fromMarker(collection: String, marker: BsonDocument): MeasuredCommit = {
    val stored = Stored(collection, marker).nested(Field)
    MeasuredCommit(stored.long("head"), WriteCost(stored.long("documents"), stored.long("indexEntries"), stored.long("bsonBytes")))
  }
}

/** A measured unit either only observes, or inserts one marker in the same commit as its data and the runtime
  * fence. The runtime adds its restart-readable measurement to that marker, including the marker's own cost. */
sealed trait MeasuredWrite[+A]
object MeasuredWrite {
  final case class Observed[A](answer: A) extends MeasuredWrite[A]
  final case class Record[A](collection: String, marker: BsonDocument, answer: A) extends MeasuredWrite[A]
}

enum MeasuredResult[+A] {
  case Observed(answer: A)
  case Recorded(answer: A, commit: MeasuredCommit)
}

private[mongodb] final class BsonMeter {
  private var total = 0L
  def bytes: Long = total
  def size(document: BsonDocument): Long = {
    val bytes = new RawBsonDocument(document, new BsonDocumentCodec()).getByteBuffer.remaining().toLong
    if (bytes > MongoStore.DocumentBytes) throw StorageFailure(StorageFailureClass.UnitTooLarge, None)
    bytes
  }
  def record(document: BsonDocument): Unit = total = Math.addExact(total, size(document))
}
