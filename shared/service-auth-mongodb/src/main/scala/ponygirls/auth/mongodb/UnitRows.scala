package ponygirls.auth.mongodb

import org.bson.BsonDocument
import ponygirls.auth.RowChecks
import ponygirls.mongodb.{Query, ReadUnit, Stored, WriteUnit}
import java.nio.charset.StandardCharsets.UTF_8

private[mongodb] final class UnitRows(val view: ReadUnit, writes: Option[WriteUnit]) {
  private var refused = Option.empty[Throwable]

  // A local validation refusal or an admission failure need not abort the server transaction by itself.
  def call[A](body: => A): A = {
    refused.foreach(first => throw new IllegalStateException("account rows: an earlier call of the unit of work failed", first))
    try body catch {
      case failure: Throwable =>
        refused = Some(failure)
        throw failure
    }
  }
  def verify(): Unit = refused.foreach(failure => throw failure)

  def get(collection: String, id: String): Option[Stored] = view.in(collection).get(id).map(Stored(collection, _))
  def first(collection: String, query: Query): Option[Stored] = view.in(collection).first(query).map(Stored(collection, _))
  def all(collection: String, query: Query): Vector[Stored] = view.in(collection).all(query).map(Stored(collection, _))

  private def write[A](collection: String)(work: WriteUnit => A): A = {
    val unit = writes.getOrElse(throw new IllegalStateException("account rows: the unit of work only reads"))
    unit.admit(1, MongoAccounts.indexEntries(collection))
    work(unit)
  }
  def insert(collection: String, document: BsonDocument): Unit = write(collection)(_.in(collection).insert(document))
  def put(collection: String, document: BsonDocument): Unit = write(collection)(_.in(collection).put(document))
  def delete(collection: String, id: String): Boolean = write(collection)(_.in(collection).delete(id))
}
private[mongodb] object UnitRows {
  def lookup(values: String*): Unit = {
    RowChecks.text(values*)
    if (!values.forall(UTF_8.newEncoder().canEncode(_))) RowChecks.refuse("text that UTF-8 cannot encode")
  }
}
