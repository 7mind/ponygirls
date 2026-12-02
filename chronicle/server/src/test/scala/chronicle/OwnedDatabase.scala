package chronicle

import java.sql.{Connection,DriverManager}
import java.util.{Properties,UUID}
import scala.util.Using

/** A database of a case's own in the runner's cluster, for the cases whose subject is a new database or rows that no
  * other suite may find: made with the extensions the service needs, dropped when the case ends. The cluster is the one
  * the runner's JDBC URL names (PostgresAdapter.required: outside the runners such a case is skipped). */
private[chronicle] object OwnedDatabase {
  private val original=Fixtures.config()
  private val maintenance=original.jdbcUrl.drop(original.jdbcUrl.lastIndexOf('/')+1)
  private def url(database: String): String = original.jdbcUrl.take(original.jdbcUrl.lastIndexOf('/')+1)+database
  /** The name of the database that `config` names. */
  def name(config: Config): String = config.jdbcUrl.drop(config.jdbcUrl.lastIndexOf('/')+1)
  /** A connection of the fixture's superuser to `config`'s database, outside the service's pool. */
  def connected[A](config: Config)(run: Connection => A): A = {
    val properties=new Properties; properties.setProperty("user",config.databaseUser); properties.setProperty("password",Fixtures.databasePassword)
    Using.resource(DriverManager.getConnection(config.jdbcUrl,properties))(run)
  }
  private def admin(config: Config,statements: String*): Unit =
    connected(config)(c => statements.foreach(sql => Using.resource(c.createStatement())(_.execute(sql))))
  /** `run` with the fixture's configuration naming a new database, which nothing has started. */
  def created[A](prefix: String)(run: Config => A): A = {
    PostgresAdapter.required()
    val database=prefix+"_"+UUID.randomUUID().toString.replace("-","")
    val owner=original.copy(jdbcUrl=url(maintenance)); val config=original.copy(jdbcUrl=url(database))
    admin(owner,s"CREATE DATABASE $database")
    try { admin(config,"CREATE EXTENSION vector","CREATE EXTENSION pg_trgm"); run(config) }
    finally admin(owner,s"DROP DATABASE $database WITH (FORCE)")
  }
  /** The service's pool on `config`'s database, closed afterwards. */
  def service[A](config: Config)(run: Database => A): A = Using.resource(new Database(config,IndexProfileCatalog.current(config)))(run)
}
