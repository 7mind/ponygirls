package ponygirls.mongodb

import com.mongodb.client.{MongoClient, MongoClients}
import com.mongodb.client.model.{Collation, CreateCollectionOptions}
import java.nio.file.{Files, Path}
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.runtime.AdmissionConfig
import scala.concurrent.duration.*

/** The MongoDB server the runner owns for these suites (`nix/tests/with-owned-mongodb.py`, started by
  * `shared/mongodb-runtime/scripts/test-mongodb.sh`): its URI. The suites never start a server, and they accept only
  * the server whose URI the fixture's marker file names. */
final case class OwnedMongo(uri: String) {
  def endpoint(database: String): MongoEndpoint = MongoEndpoint(uri, database, None)
}
object OwnedMongo {
  val Marker = "ponygirls-owned-mongodb-test-v1"
  private val Runner = "run shared/mongodb-runtime/scripts/test-mongodb.sh in the pinned shell"

  /** The server the environment names, or why it is refused. */
  def from(environment: String => Option[String]): Either[String, OwnedMongo] = for {
    uri <- environment("MONGODB_TEST_URL").toRight(s"MONGODB_TEST_URL required; $Runner")
    root <- environment("PONYGIRLS_OWNED_MONGODB_ROOT").toRight(s"refused: not inside the owned MongoDB fixture; $Runner")
    marker = Path.of(root, ".owned-test-only")
    _ <- Either.cond(Files.isRegularFile(marker) && Files.readString(marker).trim == s"$Marker $uri", (), "refused: MONGODB_TEST_URL does not name the fixture's own server")
  } yield OwnedMongo(uri)

  /** Fails the calling test when the environment names no owned server. */
  def required: OwnedMongo = from(sys.env.get).fold(reason => throw new IllegalStateException(reason), identity)
}

/** A database of its own on the owned server for one test, removed afterwards, with the stores a test opens on it
  * (each a process's store: two of them are two processes on one database). */
final class TestDatabase(val server: OwnedMongo) extends AutoCloseable {
  val name: String = "ponygirls_test_" + UUID.randomUUID().toString.replace("-", "")
  val endpoint: MongoEndpoint = server.endpoint(name)
  private val stores = new java.util.concurrent.ConcurrentLinkedQueue[MongoStore]
  private val admin: MongoClient = MongoClients.create(server.uri)
  /** A store on the test's database under `limits`, closed with the test. */
  def store(limits: MongoLimits): MongoStore = { val opened = MongoStore.open(endpoint, limits, "ponygirls-test"); stores.add(opened); opened }
  /** A store under the suites' bounds, laid out. */
  def store(): MongoStore = { val opened = store(ServerSuite.Limits); opened.direct.prepare(); opened }
  /** The documents of a collection as the server holds them now, by a client of the fixture's own, in `_id` order. */
  def rows(collection: String): Vector[BsonDocument] = {
    val found = Vector.newBuilder[BsonDocument]
    admin.getDatabase(name).getCollection(collection, classOf[BsonDocument]).find().sort(new BsonDocument("_id", new org.bson.BsonInt32(1))).forEach(row => { found += row; () })
    found.result()
  }
  /** The names of the indexes of a collection as the server holds them now, the one of `_id` among them. */
  def indexes(collection: String): Set[String] = {
    val found = Set.newBuilder[String]
    admin.getDatabase(name).getCollection(collection, classOf[BsonDocument]).listIndexes(classOf[BsonDocument]).forEach(index => { found += index.getString("name").getValue; () })
    found.result()
  }
  /** Makes `collection` outside any store, by the fixture's own client, with the collation `collation`. */
  def create(collection: String, collation: Collation): Unit = admin.getDatabase(name).createCollection(collection, new CreateCollectionOptions().collation(collation))
  /** How often the owned server has run the command `command` since it started, whoever sent it. The server is the
    * suite's own, and its suites run one at a time: what a test adds to the count is what its stores sent. */
  def ran(command: String): Long = admin.getDatabase("admin").runCommand(new BsonDocument("serverStatus", new org.bson.BsonInt32(1)), classOf[BsonDocument])
    .getDocument("metrics").getDocument("commands").getDocument(command).getNumber("total").longValue
  /** Sets a parameter of the owned server and answers the value it had. The server is the suite's own, and its suites
    * run one at a time: a test that changes a parameter sets it back. */
  def parameter(parameter: String, value: Int): Int =
    admin.getDatabase("admin").runCommand(new BsonDocument("setParameter", new org.bson.BsonInt32(1)).append(parameter, new org.bson.BsonInt32(value)), classOf[BsonDocument]).getNumber("was").intValue
  def close(): Unit = {
    try stores.forEach(_.close())
    finally try admin.getDatabase(name).drop() finally admin.close()
  }
}

/** Suites that need the owned server: each test gets a database of its own. Without the fixture's environment every
  * test fails. */
abstract class ServerSuite extends munit.FunSuite {
  override val munitTimeout: Duration = 120.seconds
  protected val database: FunFixture[TestDatabase] = FunFixture[TestDatabase](_ => new TestDatabase(OwnedMongo.required), _.close())
}
object ServerSuite {
  /** The suites' bounds: production's, with a selection bound that lets a case of an absent server end soon. */
  val Limits: MongoLimits = MongoLimits.production.copy(selection = 2.seconds, connect = 2.seconds, writers = AdmissionConfig(1, 64, 30.seconds))
}
