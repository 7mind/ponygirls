package ponygirls.mongodb

import org.bson.{BsonDocument, BsonNull, BsonUndefined, BsonValue, RawBsonDocument}
import org.bson.codecs.BsonDocumentCodec
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

/** The runtime's logical count of indexed values, not the storage engine's bytes. Walk a compound index's paths
  * together: two fields of the same array element form one compound key, not a Cartesian product of the array
  * with itself. A missing field and an empty array each still occupy a place in an index. */
private[mongodb] final class IndexEntries(specs: Vector[BsonDocument], limit: Int) {
  private final class Paths(paths: Vector[List[String]]) {
    private val leaf = paths.contains(Nil)
    private val children = paths.collect { case head :: tail => (head, tail) }.groupMap(_._1)(_._2).toVector.map((field, tails) => (field, new Paths(tails)))

    def keys(value: BsonValue): Iterator[Vector[BsonValue]] = value match {
      case array: org.bson.BsonArray if !array.isEmpty => array.iterator().asScala.flatMap(element)
      case _: org.bson.BsonArray => element(new BsonUndefined())
      case other => element(other)
    }
    private def element(value: BsonValue): Iterator[Vector[BsonValue]] = {
      val start = if (leaf) Vector(value) else Vector.empty[BsonValue]
      children.foldLeft(Iterator.single(start)) { case (prefixes, (field, child)) =>
        val next = if (value.isDocument) value.asDocument.get(field, BsonNull.VALUE) else BsonNull.VALUE
        prefixes.flatMap(prefix => child.keys(next).map(prefix ++ _))
      }
    }
  }
  private val secondary = specs.filterNot(_.getString("name").getValue == "_id_")
  private val indexes = secondary.map { spec =>
    val key = spec.getDocument("key")
    IndexEntries.requireSupported(key)
    new Paths(key.keySet.asScala.toVector.map(_.split("\\.", -1).toList))
  }
  val hasSecondary: Boolean = indexes.nonEmpty
  val hasUniqueSecondary: Boolean = secondary.exists(_.getBoolean("unique", org.bson.BsonBoolean.FALSE).getValue)

  /** A replacement writes the new entries and removes the old entries not among them. This union has the same
    * cost in either direction. Count every occurrence in an indexed array, even if its value is repeated. */
  def cost(before: Option[BsonDocument], after: Option[BsonDocument]): Long = {
    var count = 1L // _id, also on a collection first created in this transaction
    def one(): Unit = {
      count += 1
      if (count > limit) throw StorageFailure(StorageFailureClass.UnitTooLarge, None)
    }
    indexes.foreach { index =>
      val old = mutable.HashMap.empty[Vector[AnyRef], Int]
      // A compound key with an array can share one (possibly large) embedded value among many keys.
      val normalized = new java.util.IdentityHashMap[BsonValue, AnyRef]
      def signature(parts: Vector[BsonValue]): Vector[AnyRef] = parts.map(v => normalized.computeIfAbsent(v, IndexEntries.key))
      before.foreach { doc => index.keys(doc).foreach { parts =>
        one(); if (after.nonEmpty) { val key = signature(parts); old.update(key, old.getOrElse(key, 0) + 1) }
      } }
      after.foreach { doc => index.keys(doc).foreach { parts =>
        val key = if (old.nonEmpty) signature(parts) else Vector.empty
        old.get(key) match {
          case Some(1) => old.remove(key); ()
          case Some(n) => old.update(key, n - 1)
          case None => one()
        }
      } }
    }
    count
  }
}

private[mongodb] object IndexEntries {
  /** The kinds whose indexed field paths the unit can count. Check both declarations and installed keys. */
  def requireSupported(keys: BsonDocument): Unit = keys.entrySet.asScala.foreach { field =>
    val direction = field.getValue
    require(direction.isNumber && math.abs(direction.asNumber.doubleValue()) == 1,
      s"unsupported MongoDB index kind: ${if (direction.isString) direction.asString.getValue else direction.getBsonType}")
    val path = field.getKey
    require(path != "$**" && !path.endsWith(".$**"), "unsupported MongoDB index kind: wildcard")
  }

  /** A BSON document used as an indexed value (or id) compares in field order, unlike BsonDocument.equals. */
  def key(value: BsonValue): AnyRef = if (value.isDocument || value.isArray || value.isJavaScriptWithScope)
    new RawBsonDocument(Doc("v" -> value), new BsonDocumentCodec()).getByteBuffer.asNIO().asReadOnlyBuffer()
  else value
}
