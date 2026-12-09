package ponygirls.auth.mongodb

import cats.effect.IO
import com.mongodb.client.model.Filters
import java.nio.file.{Files, Path}
import java.sql.{Connection, DriverManager}
import java.time.{Clock, Instant}
import java.util.UUID
import ponygirls.auth.*
import ponygirls.mongodb.{MongoStore, Query}
import scala.util.Using

private final class MongoTransferTarget(store: MongoStore) extends AccountTransferStore {
  val storage: AccountStorage = TestStores.storage(store, Clock.systemUTC())
  def importing(records: Vector[AccountRecord]): Unit = store.write(MongoAccounts.imported(_, records))
  def storing(sessions: Vector[StoredSession], tokens: Vector[StoredToken]): Unit =
    throw new UnsupportedOperationException("only the source seeds transfer fixtures")

  // The target side of the contract compares all the rows it received. This observer is test-only; the production
  // adapter has no MongoDB export API and never pages an export from MongoDB.
  def exporting[A](work: AccountExport => A): A = store.read { view =>
    val rows = new UnitRows(view, None)
    val preference = new StoredPreferences {
      def all(service: IndexingService): Vector[(String, IndexingPreference)] = {
        val prefix = PreferenceRows.prefix(service)
        rows.all(MongoAccounts.Preferences, Query(Filters.and(Filters.gte("_id", prefix), Filters.lt("_id", prefix + "~"))))
          .sortBy(_.id).map(row => row.id.drop(prefix.length) -> PreferenceRows.decode(row))
      }
      def get(service: IndexingService, ownerKey: String): Option[IndexingPreference] = PreferenceRows.read(rows, PreferenceRows.prefix(service) + ownerKey)
      def put(service: IndexingService, ownerKey: String, row: IndexingPreference): Unit = throw new UnsupportedOperationException("test observer only reads")
    }
    val records = RepositoryAccountExport.all(new AccountRows(rows), new ImperativeRows(rows), preference, IndexingService.Haystack)
    work(RepositoryAccountExport.of(records))
  }
}

final class MongoFromMemoryAccountTransferSuite extends AccountTransferContract {
  protected def withStores(body: (AccountTransferStore, AccountTransferStore) => Unit): Unit =
    TestStores.initialized((_, store) => body(new MemoryTransferStore, new MongoTransferTarget(store)))

  test("an instant outside BSON's microsecond range refuses the piece without keeping its earlier record") {
    TestStores.initialized { (db, store) =>
      val identity = Secrets.digest("synthetic password identity")
      val user = new AccountRecord.Fingerprint(StoredUser("alice", identity, true))
      val session = new AccountRecord.Session(StoredSession("session-one", "alice", Secrets.digest("synthetic secret"), identity, Some(Instant.MAX)))
      assertEquals(intercept[AccountImportRefused](store.write(MongoAccounts.imported(_, Vector(user, session)))).refusal, AccountImportRefusal.Invalid)
      assertEquals(db.rows(MongoAccounts.Fingerprints), Vector.empty)
      assertEquals(db.rows(MongoAccounts.Sessions), Vector.empty)
    }
  }

}

final class MongoFromPostgresAccountTransferSuite extends AccountTransferContract {
  private val OwnerMarker = "ponygirls-auth-mongodb-postgres-test-v1"
  private val Role = "account_test"
  private def jdbc: String = {
    val url = sys.env.getOrElse("MONGO_ACCOUNT_TEST_JDBC", fail("run shared/service-auth-mongodb/scripts/test-mongodb.sh"))
    val root = sys.env.getOrElse("PONYGIRLS_AUTH_MONGODB_PG_ROOT", fail("an owned PostgreSQL fixture is required"))
    val marker = Path.of(root, ".owned-test-only")
    require(url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/accounts") && Files.isRegularFile(marker) &&
      Files.readString(marker).trim == s"$OwnerMarker $url", "refused: PostgreSQL URL does not name this lane's own cluster")
    url
  }
  private def source[A](work: AccountTransferStore => A): A = {
    val url = jdbc
    val schema = "accounts_" + UUID.randomUUID().toString.replace("-", "")
    def execute(c: Connection, sql: String): Unit = { Using.resource(c.createStatement())(_.execute(sql)); () }
    def connect(): Connection = DriverManager.getConnection(url, Role, "")
    def committed[B](use: Connection => B): B = Using.resource(connect()) { c =>
      c.setSchema(schema)
      c.setAutoCommit(false)
      try { val result = use(c); c.commit(); result } catch { case failure: Throwable => c.rollback(); throw failure }
    }
    Using.resource(connect())(c => execute(c, s"CREATE SCHEMA $schema"))
    try {
      committed { c => AccountSql.initialize(c); ImperativeAccountSql.initialize(c); IndexingPreferenceSql.initialize(c) }
      work(new AccountTransferStore {
        val storage: AccountStorage = new SharedAccountStorage(new ConnectionTransactions {
          def afterCommit(failure: Throwable): Boolean = false
          def transaction[B](use: Connection => B): IO[B] = IO.blocking(committed(use))
        }, (_, fingerprints) => fingerprints)
        def exporting[B](use: AccountExport => B): B = committed { c =>
          execute(c, "SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY")
          require(AccountExportSql.current(c), "test source layout is not current")
          use(AccountExportSql.on(c, IndexingService.Haystack))
        }
        def importing(records: Vector[AccountRecord]): Unit = throw new UnsupportedOperationException("PostgreSQL is the source")
        def storing(sessions: Vector[StoredSession], tokens: Vector[StoredToken]): Unit = committed { c =>
          val rows = new PostgresAccounts(c)
          sessions.foreach(rows.insertSession)
          tokens.foreach(rows.insertToken)
        }
      })
    } finally Using.resource(connect())(c => execute(c, s"DROP SCHEMA $schema CASCADE"))
  }
  protected def withStores(body: (AccountTransferStore, AccountTransferStore) => Unit): Unit =
    source(first => TestStores.initialized((_, store) => body(first, new MongoTransferTarget(store))))
}
