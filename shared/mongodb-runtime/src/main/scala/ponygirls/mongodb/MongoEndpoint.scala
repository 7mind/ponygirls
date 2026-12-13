package ponygirls.mongodb

import com.mongodb.ConnectionString
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.Locale
import ponygirls.runtime.{AdmissionConfig, RuntimeFailure}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

/** Who asks a MongoDB deployment: the user, the file that holds its password and nothing else (one trailing line end is
  * not part of the password), and the database the user is defined in (`admin` for a user of the deployment, the
  * store's own database for a user made there). The password is read when a store is opened, never kept in a
  * configuration. */
final case class MongoLogin(user: String, passwordFile: Path, source: String)

/** Where a store on MongoDB is and who asks.
  *
  * @param uri the members of one replica set, as the driver takes them: `mongodb://host[:port][,host[:port]…]/?replicaSet=NAME`
  *   with the driver's options other than credential-bearing options. It names no user, no password and no database.
  *   A replica set is required (one member is enough): MongoDB has
  *   multi-document transactions on replica sets only, and every unit of work is one
  * @param database the store's database: one store a database
  * @param login who asks; None for a deployment without access control (a test server on loopback) */
final case class MongoEndpoint(uri: String, database: String, login: Option[MongoLogin]) {
  override def toString: String = "MongoEndpoint(<redacted>)"

  /** Refuses, with an `IllegalArgumentException` whose text holds no URI or option value, what no store can be opened on. */
  def validate(): Unit = { checkedConnectionString(); () }

  /** The validated store location, not the connection URI. Only the replica set is carried over from the options. */
  def identity: MongoEndpoint.Identity = {
    val parsed = checkedConnectionString()
    MongoEndpoint.Identity(parsed.getHosts.asScala.toVector, Option(parsed.getRequiredReplicaSetName), database, parsed.isSrvProtocol)
  }

  private[mongodb] def checkedConnectionString(): ConnectionString = {
    MongoEndpoint.refuseCredentialOptions(uri)
    val parsed = try new ConnectionString(uri) catch { case NonFatal(_) => throw new IllegalArgumentException("invalid MongoDB URI") }
    require(parsed.getUsername == null && parsed.getPassword == null, "a MongoDB URI names no user and no password: the login does")
    require(parsed.getDatabase == null, "a MongoDB URI names no database: the endpoint does")
    require(parsed.getRequiredReplicaSetName != null || parsed.isSrvProtocol, "a MongoDB URI names its replica set: units of work are transactions")
    require(MongoEndpoint.name(database), "invalid MongoDB database name")
    login.foreach { who =>
      require(who.user.nonEmpty && !who.user.contains('\u0000'), "invalid MongoDB user")
      require(MongoEndpoint.name(who.source), "invalid MongoDB authentication database")
    }
    parsed
  }
  /** The login's password as its file holds it now; `credential-file` for a file that cannot be read or holds none. */
  private[mongodb] def password(who: MongoLogin): Array[Char] = {
    val text = try new String(Files.readAllBytes(who.passwordFile), UTF_8) catch { case NonFatal(_) => throw RuntimeFailure("credential-file") }
    val password = text.stripSuffix("\n").stripSuffix("\r")
    if (password.isEmpty) throw RuntimeFailure("credential-file")
    password.toCharArray
  }
}
object MongoEndpoint {
  /** The seed hosts with their configured ports (or the SRV name), replica set, and database. Callers recording
    * a location use these fields explicitly; diagnostic rendering does not include option values. */
  final case class Identity(hosts: Vector[String], replicaSet: Option[String], database: String, srv: Boolean) {
    override def toString: String = "MongoEndpoint.Identity(<redacted>)"
  }

  // Driver 5.16.0 ConnectionString: SOCKS5 authentication uses proxyUsername and proxyPassword;
  // createCredentials copies authMechanismProperties into the credential (e.g. AWS_SESSION_TOKEN).
  private val CredentialOptions = Vector("proxyUsername", "proxyPassword", "authMechanismProperties")
    .map(option => option.toLowerCase(Locale.ROOT) -> option).toMap

  private def refuseCredentialOptions(uri: String): Unit = {
    val query = uri.indexOf('?')
    // Match ConnectionString.parseOptions: both separators, case-insensitive keys, and only values URL-decoded.
    // Check before constructing the driver object, even if a credential option would make it throw or be ignored.
    if (query >= 0) uri.substring(query + 1).split("&|;").iterator.foreach { part =>
      val equals = part.indexOf('=')
      if (equals >= 0) CredentialOptions.get(part.substring(0, equals).toLowerCase(Locale.ROOT)).foreach { option =>
        throw new IllegalArgumentException(s"a MongoDB URI must not contain the credential option $option")
      }
    }
  }

  /** A database name every MongoDB deployment takes: 1 to 63 of the characters `A-Z a-z 0-9 _ -`. */
  private[mongodb] def name(value: String): Boolean = value.nonEmpty && value.length <= 63 && value.forall(c => c < 128 && (c.isLetterOrDigit || c == '_' || c == '-'))
}

/** The bounds of a store; all fields required.
  *
  * @param connect how long a connection attempt may take
  * @param selection how long a statement waits for the replica set's primary before it fails `store-unavailable`
  * @param statement how long the server lets a read of a unit run, unless the unit's adapter gives the read a shorter
  *   bound of its own: the server ends the read then, and the unit fails `unit-too-long`
  * @param answerMargin how much longer than `statement` the client waits for an answer, so that the server's end of a
  *   statement arrives before the client gives the connection up
  * @param unit how long a unit of work lasts at the most, from its opening to the start of its commit: a statement of
  *   an older unit is not sent, and the unit fails `unit-too-long`. It must be shorter than the deployment's
  *   `transactionLifetimeLimitSeconds` (60 by default), at which the server ends a transaction by itself
  * @param commit how long the server lets a commit run before it ends it (the transaction's `maxCommitTimeMS`), and
  *   for how long, from the commit's start, the store asks again about a commit whose outcome an answer left open: an
  *   outcome that is open after that time fails the unit `outcome-unknown`. It is no bound of the client's wait for an
  *   answer, which is `statement` and `answerMargin` each time the commit is asked: an answer that arrives says the
  *   outcome, however long after this bound it arrives
  * @param writers the queue of writing units: its `maxActive` is 1 (one unit at a time per process), `maxQueued` units
  *   wait in arrival order, and one that waited `queueTimeout` fails `admission-timeout`
  * @param readers how many reading units and direct calls run at once, and how many wait */
final case class MongoLimits(connect: FiniteDuration, selection: FiniteDuration, statement: FiniteDuration, answerMargin: FiniteDuration, unit: FiniteDuration,
  commit: FiniteDuration, writers: AdmissionConfig, readers: AdmissionConfig, unitDocuments: Int, unitIndexEntries: Int) {
  def validate(): Unit = {
    writers.validate()
    readers.validate()
    require(writers.maxActive == 1, "writing units run one at a time")
    require(unitDocuments >= 1 && unitIndexEntries >= 1, "a unit may write at least one document and one index entry")
    require(List(connect, selection, statement, answerMargin, unit, commit).forall(bound => bound >= 1.milli && bound <= 1.hour && bound.toMicros % 1000 == 0), "a bound of a store is whole milliseconds, 1 ms to 1 h")
  }
}
object MongoLimits {
  /** The production bounds: 5 s to connect and to find the primary, 20 s a statement on the server and 25 s on the
    * client, 45 s a unit (under the server's 60 s for a transaction), 10 s a commit on the server, 64 waiting writers, 8 readers at
    * once, and what the stores of a unit may declare to write in it ([[WriteUnit.admit]]): [[MongoStore.UnitDocuments]]
    * documents and [[MongoStore.UnitIndexEntries]] index entries. */
  val production: MongoLimits = MongoLimits(5.seconds, 5.seconds, 20.seconds, 5.seconds, 45.seconds, 10.seconds, AdmissionConfig(1, 64, 30.seconds), AdmissionConfig(8, 64, 30.seconds),
    MongoStore.UnitDocuments, MongoStore.UnitIndexEntries)
}
