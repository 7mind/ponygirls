package ponygirls.mongodb

import org.bson.{BsonDocument, BsonNull, BsonString, BsonUndefined, BsonValue, RawBsonDocument}
import org.bson.codecs.BsonDocumentCodec
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

/** The runtime's logical count of indexed values, not the storage engine's bytes. Walk a compound index's paths
  * together: two fields of the same array element form one compound key, not a Cartesian product of the array
  * with itself. A missing field and an empty array each still occupy a place in an index. */
private[mongodb] final class IndexEntries(specs: Vector[BsonDocument], limit: Int) {
  private final class Paths(paths: Vector[List[String]], omitRootId: Boolean) {
    private val leaf = paths.contains(Nil)
    private val children = paths.collect { case head :: tail => (head, tail) }.groupMap(_._1)(_._2).toVector.map((field, tails) => (field, new Paths(tails, omitRootId = false)))

    private def wildcard(value: BsonValue, path: Vector[BsonValue]): Iterator[Vector[BsonValue]] = value match {
      case doc: BsonDocument if !doc.isEmpty => doc.entrySet().asScala.iterator.flatMap(e => wildcard(e.getValue, path :+ new BsonString(e.getKey)))
      case array: org.bson.BsonArray if !array.isEmpty => array.iterator().asScala.flatMap(v => wildcard(v, path))
      case v => Iterator.single(path :+ v)
    }

    def keys(value: BsonValue): Iterator[Vector[BsonValue]] = value match {
      case array: org.bson.BsonArray if !array.isEmpty => array.iterator().asScala.flatMap(element)
      case _: org.bson.BsonArray => element(new BsonUndefined())
      case other => element(other)
    }
    private def element(value: BsonValue): Iterator[Vector[BsonValue]] = {
      val start = if (leaf) Vector(value) else Vector.empty[BsonValue]
      children.foldLeft(Iterator.single(start)) { case (prefixes, (field, child)) =>
        prefixes.flatMap { prefix =>
          val suffixes = if (field == "$**" && omitRootId && value.isDocument) {
            value.asDocument.entrySet().asScala.iterator.filterNot(_.getKey == "_id").flatMap(e => wildcard(e.getValue, Vector(new BsonString(e.getKey))))
          } else if (field == "$**") wildcard(value, Vector.empty) else {
            val next = if (value.isDocument) value.asDocument.get(field, BsonNull.VALUE) else BsonNull.VALUE
            child.keys(next)
          }
          suffixes.map(prefix ++ _)
        }
      }
    }
  }
  private val secondary = specs.filterNot(_.getString("name").getValue == "_id_")
  private val indexes = secondary.map { spec =>
    val key = spec.getDocument("key")
    val names = key.keySet.asScala.toVector
    val fields = Option(spec.getDocument("weights", null)).fold(names)(weights => names.filterNot(k => k == "_fts" || k == "_ftsx") ++ weights.keySet.asScala)
    val includeId = Option(spec.getDocument("wildcardProjection", null)).flatMap(p => Option(p.get("_id"))).exists {
      case n: org.bson.BsonNumber => n.intValue() != 0
      case b: org.bson.BsonBoolean => b.getValue
      case _ => false
    }
    new Paths(fields.map(_.split("\\.", -1).toList), omitRootId = !includeId)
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
  /** A BSON document used as an indexed value (or id) compares in field order, unlike BsonDocument.equals. */
  def key(value: BsonValue): AnyRef = if (value.isDocument || value.isArray || value.isJavaScriptWithScope)
    new RawBsonDocument(Doc("v" -> value), new BsonDocumentCodec()).getByteBuffer.asNIO().asReadOnlyBuffer()
  else value
}
