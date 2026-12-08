package ponygirls.mongodb

import java.time.Instant
import org.bson.{BinaryVector, BsonArray, BsonBinary, BsonBinarySubType, BsonBoolean, BsonDocument, BsonDouble, BsonInt32, BsonInt64, BsonNull, BsonString, BsonValue}
import scala.jdk.CollectionConverters.*

/** The values of a stored document as an adapter writes them: explicit BSON types, no conversion that guesses one.
  * An instant is a 64-bit number of microseconds since the epoch (what PostgreSQL keeps of a time, and more than a
  * BSON date's milliseconds), so two instants compare as their numbers do. */
object Doc {
  def apply(fields: (String, BsonValue)*): BsonDocument = {
    val document = new BsonDocument()
    fields.foreach { case (name, value) => require(!document.containsKey(name), s"field $name given twice"); document.append(name, value) }
    document
  }
  def text(value: String): BsonValue = new BsonString(value)
  def int(value: Int): BsonValue = new BsonInt32(value)
  def long(value: Long): BsonValue = new BsonInt64(value)
  def double(value: Double): BsonValue = new BsonDouble(value)
  def flag(value: Boolean): BsonValue = BsonBoolean.valueOf(value)
  def bytes(value: Array[Byte]): BsonValue = new BsonBinary(value)
  /** A vector of single-precision numbers as the server's vector expressions read it (`$similarityCosine` and its
    * kin): BSON's binary vector, four bytes a number. [[bytes]] is no vector to them. */
  def vector(values: Array[Float]): BsonValue = new BsonBinary(BinaryVector.floatVector(values))
  def instant(value: Instant): BsonValue = new BsonInt64(micros(value))
  def array(values: Iterable[BsonValue]): BsonValue = new BsonArray(values.toList.asJava)
  def texts(values: Iterable[String]): BsonValue = array(values.map(text))
  /** The value, or BSON's null for None: a field that is always there reads the same in a filter and in an index. */
  def optional[A](value: Option[A])(some: A => BsonValue): BsonValue = value.fold[BsonValue](BsonNull.VALUE)(some)
  /** The microseconds of an instant since the epoch, cut and never rounded up; `ArithmeticException` beyond a `Long`. */
  def micros(value: Instant): Long = Math.addExact(Math.multiplyExact(value.getEpochSecond, 1000000L), (value.getNano / 1000).toLong)
  def ofMicros(value: Long): Instant = Instant.ofEpochSecond(Math.floorDiv(value, 1000000L), Math.floorMod(value, 1000000L) * 1000L)
}

/** A stored document of `collection` as its adapter reads it: each read names a field and the type the adapter wrote
  * it with. A field that is missing or of another type is `stored-row` ([[MongoFailure.stored]]), never a default. */
final case class Stored(collection: String, document: BsonDocument) {
  private def field[A](name: String)(read: PartialFunction[BsonValue, A]): A =
    Option(document.get(name)).flatMap(read.lift).getOrElse(throw MongoFailure.stored(collection, name))
  private def nullable[A](name: String)(read: PartialFunction[BsonValue, A]): Option[A] = document.get(name) match {
    case null => throw MongoFailure.stored(collection, name)
    case value if value.isNull => None
    case value => Some(read.lift(value).getOrElse(throw MongoFailure.stored(collection, name)))
  }
  def id: String = text("_id")
  def text(name: String): String = field(name) { case value: BsonString => value.getValue }
  def int(name: String): Int = field(name) { case value: BsonInt32 => value.getValue }
  def long(name: String): Long = field(name) { case value: BsonInt64 => value.getValue }
  def double(name: String): Double = field(name) { case value: BsonDouble => value.getValue }
  def flag(name: String): Boolean = field(name) { case value: BsonBoolean => value.getValue }
  def bytes(name: String): Array[Byte] = field(name) { case value: BsonBinary if value.getType == BsonBinarySubType.BINARY.getValue => value.getData }
  def vector(name: String): Array[Float] = field(name) { case value: BsonBinary if value.getType == BsonBinarySubType.VECTOR.getValue && value.asVector().getDataType == BinaryVector.DataType.FLOAT32 => value.asVector().asFloat32Vector().getData }
  def instant(name: String): Instant = Doc.ofMicros(long(name))
  def array(name: String): Vector[BsonValue] = field(name) { case value: BsonArray => value.getValues.asScala.toVector }
  def texts(name: String): Vector[String] = array(name).map { case value: BsonString => value.getValue; case _ => throw MongoFailure.stored(collection, name) }
  def nested(name: String): Stored = field(name) { case value: BsonDocument => Stored(collection, value) }
  def textOption(name: String): Option[String] = nullable(name) { case value: BsonString => value.getValue }
  def intOption(name: String): Option[Int] = nullable(name) { case value: BsonInt32 => value.getValue }
  def longOption(name: String): Option[Long] = nullable(name) { case value: BsonInt64 => value.getValue }
  def instantOption(name: String): Option[Instant] = longOption(name).map(Doc.ofMicros)
}
