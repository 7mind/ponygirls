package chronicle.storage.mongodb

import com.mongodb.client.{MongoClient, MongoClients}
import com.mongodb.client.model.CreateCollectionOptions
import org.bson.{BsonDocument, BsonInt32, BsonValue}
import scala.jdk.CollectionConverters.*

/** A statement that the server ran on a case's database, as the server's profiler kept it: the collection, the
  * operation in the server's word for it (`query`, `getmore`, `insert`, `update`, `remove`, and of a command its
  * name: `aggregate`, which a count is, and `findAndModify`, which the change of the store's head is), the plan where
  * the statement read, what it examined and answered, and `bound`, the milliseconds that the statement was given on
  * the server where the profiler kept them (it keeps no bound of a further batch, and none of a statement whose text
  * it cut). */
final case class Statement(collection: String, operation: String, plan: Option[String], keys: Long, documents: Long, answered: Long, bound: Option[Long]) {
  /** The collection and the operation: how a case names the statements it expects. */
  def named: String = s"$collection $operation"
  /** Whether the statement read its collection without an index. */
  def scanned: Boolean = plan.exists(_.startsWith(Statement.Scan))
  /** Whether this is a further batch of the answer of a statement before it, and no statement of its own. */
  def further: Boolean = operation == Statement.More
  override def toString: String = s"$named${plan.fold("")(of => s" by $of")} (keys $keys, documents $documents, answered $answered)"
}
object Statement {
  private val Scan = "COLLSCAN"
  private val More = "getmore"
}

/** What the server ran on a fixture's database while a case's work ran: the database's profiler, at the level that
  * keeps every operation, read by a client of its own. It keeps the statements of a unit as the server took them,
  * each with its plan: the reads and the writes of the storage's collections and the change of the store's head. A
  * unit's commit and its end without one are commands of another database and are not among them. The database is
  * the case's own, removed with it. */
final class StatementLog(fixture: MongoFixture) extends AutoCloseable {
  private val client: MongoClient = MongoClients.create(fixture.db.server.uri)
  private val database = client.getDatabase(fixture.db.name)
  private def level(value: Int): Unit = { database.runCommand(new BsonDocument(StatementLog.Command, new BsonInt32(value))); () }
  private def number(value: BsonValue): Long = if (value == null) 0L else value.asNumber.longValue
  private def statement(kept: BsonDocument): Option[Statement] = {
    val collection = kept.getString("ns").getValue.stripPrefix(fixture.db.name + ".")
    val operation = kept.getString("op").getValue match {
      case StatementLog.CommandOperation => kept.getDocument("command").getFirstKey
      case other => other
    }
    Option.when(StatementLog.archiveCollection(collection) || collection == StatementLog.Units)(Statement(collection, operation,
      Option(kept.get("planSummary")).map(_.asString.getValue), number(kept.get("keysExamined")), number(kept.get("docsExamined")), number(kept.get("nreturned")),
      Option(kept.getDocument("command").get(StatementLog.Bound)).map(_.asNumber.longValue)))
  }
  /** The statements that the server ran on the storage's collections and on the store's own while `work` ran, in the
    * order in which it took them. */
  def during(work: => Unit): Vector[Statement] = {
    database.getCollection(StatementLog.Kept).drop()
    database.createCollection(StatementLog.Kept, new CreateCollectionOptions().capped(true).sizeInBytes(StatementLog.KeptBytes))
    level(StatementLog.Everything)
    try work finally level(StatementLog.Nothing)
    database.getCollection(StatementLog.Kept, classOf[BsonDocument]).find().sort(new BsonDocument("$natural", new BsonInt32(1))).asScala.toVector.flatMap(statement)
  }
  def close(): Unit = client.close()
}
object StatementLog {
  /** The profiler's command with its levels, and the collection it keeps the operations in. */
  private val Command = "profile"
  private val Everything = 2
  private val Nothing = 0
  private val Kept = "system.profile"
  /** The bytes of the profiler's collection, which keeps the latest operations within them and no more (the server's
    * own is 1 MiB): room for the statements of a read of 100 000 jobs, which are a hundred of some 50 KiB each with
    * their further batches. */
  private val KeptBytes = 64L * 1024 * 1024
  private val CommandOperation = "command"
  /** The field of a statement's text that holds its bound of time on the server. */
  private val Bound = "maxTimeMS"
  /** The collections whose statements a case counts: the storage's, and the one of the store's head. */
  private val Storage = "ch_"
  private val Units = "ponygirls_store"
  private val Preferences = "ponygirls_indexing_preferences"
  private[mongodb] def archiveCollection(collection: String): Boolean = collection.startsWith(Storage) || collection == Preferences
}
