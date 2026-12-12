package ponygirls.mongodb

import com.mongodb.{MongoClientSettings, MongoCredential, ReadConcern, ReadPreference}
import com.mongodb.client.{MongoClients, MongoCursor}
import com.mongodb.client.model.Projections
import java.util.UUID
import java.util.concurrent.TimeUnit
import org.bson.BsonDocument
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.util.Using
import scala.util.control.NonFatal

/** Physical, read-only catalogue observations on the primary. MongoDB does not put listCollections in a
  * transaction. An observation does not exclude DDL; the caller must fence data and decide when to re-inspect. */
object MongoInventory {
  final class Object private[mongodb] (val name: String, val kind: String, val options: BsonDocument,
    val indexes: Vector[BsonDocument], val hasDocuments: Boolean, val uuid: Option[UUID]) {
    override def toString: String = "MongoInventory.Object(<redacted>)"
  }
  final class Database private[mongodb] (val objects: Vector[Object], val headRows: Vector[BsonDocument]) {
    def runtime: Option[Object] = objects.find(_.name == MongoStore.StoreCollection)
    def generation: Option[Long] = headRows.find(row => Option(row.get("_id")).exists(_ == Doc.text(MongoStore.HeadId)))
      .flatMap(row => Option(row.get("n")).filter(_.isInt64).map(_.asInt64().getValue))
    def exactHead(at: Long): Boolean = headRows == Vector(Doc("_id" -> Doc.text(MongoStore.HeadId), "n" -> Doc.long(at), "layout" -> Doc.int(MongoStore.Layout)))
    def pristine: Boolean = exactHead(0L)
    override def toString: String = "MongoInventory.Database(<redacted>)"
  }

  def read(endpoint: MongoEndpoint, limits: MongoLimits): Database = {
    val connection = endpoint.checkedConnectionString()
    limits.validate()
    val settings = MongoClientSettings.builder().applyConnectionString(connection).applicationName("ponygirls-inventory")
      .applyToSocketSettings { socket => socket.connectTimeout(limits.connect.toMillis, TimeUnit.MILLISECONDS).readTimeout((limits.statement + limits.answerMargin).toMillis, TimeUnit.MILLISECONDS); () }
      .applyToClusterSettings { cluster => cluster.serverSelectionTimeout(limits.selection.toMillis, TimeUnit.MILLISECONDS); () }
      .readPreference(ReadPreference.primary()).readConcern(ReadConcern.MAJORITY).retryReads(false).maxAdaptiveRetries(0)
    endpoint.login.foreach { who =>
      val password = endpoint.password(who)
      try settings.credential(MongoCredential.createScramSha256Credential(who.user, who.source, password)) finally java.util.Arrays.fill(password, '\u0000')
    }
    val opened = System.nanoTime()
    def within(): Long = {
      val remaining = (limits.unit.toNanos - (System.nanoTime() - opened)) / 1000000L
      if (remaining < 1L) throw StorageFailure(StorageFailureClass.UnitTooLong, None)
      math.min(remaining, limits.statement.toMillis)
    }
    def collect(cursor: MongoCursor[BsonDocument]): Vector[BsonDocument] = Using.resource(cursor) { cur =>
      val out = Vector.newBuilder[BsonDocument]
      while ({ within(); cur.hasNext }) out += cur.next()
      out.result()
    }
    try Using.resource(MongoClients.create(settings.build())) { client =>
      val db = client.getDatabase(endpoint.database)
      val listed = collect(db.listCollections(classOf[BsonDocument]).maxTime(within(), TimeUnit.MILLISECONDS).iterator())
      val objects = listed.map { info =>
        val name = info.getString("name").getValue
        val kind = info.getString("type").getValue
        val collection = db.getCollection(name, classOf[BsonDocument])
        val indexes = if (kind == "collection") collect(collection.listIndexes(classOf[BsonDocument]).maxTime(within(), TimeUnit.MILLISECONDS).iterator()) else Vector.empty
        val present = kind != "view" && collection.find().projection(Projections.include("_id")).maxTime(within(), TimeUnit.MILLISECONDS).limit(1).first() != null
        val uuid = Option(info.get("info")).filter(_.isDocument).flatMap(in => Option(in.asDocument().get("uuid")))
          .filter(_.isBinary).map(_.asBinary().asUuid())
        new Object(name, kind, info.getDocument("options"), indexes, present, uuid)
      }
      val head = if (!objects.exists(n => n.name == MongoStore.StoreCollection && n.kind == "collection")) Vector.empty
        else collect(db.getCollection(MongoStore.StoreCollection, classOf[BsonDocument]).find().limit(2).maxTime(within(), TimeUnit.MILLISECONDS).iterator())
      within()
      new Database(objects, head)
    } catch { case NonFatal(error) => throw MongoFailure.classify(error, MongoFailure.Phase.Work, System.nanoTime() - opened >= limits.unit.toNanos) }
  }
}
