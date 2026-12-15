package chronicle.storage.mongodb

import com.mongodb.{MongoClientSettings, MongoCredential, MongoException, ServerAddress}
import com.mongodb.client.{MongoClient, MongoClients}
import com.mongodb.client.model.CreateCollectionOptions
import com.mongodb.connection.ClusterConnectionMode
import java.net.{InetAddress, ServerSocket}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.{Base64, UUID}
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.bson.{BsonArray, BsonDocument, BsonInt32, BsonString, BsonValue}
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using
import scala.util.control.NonFatal

/** A private single-member replica set of the pinned `mongod` (`MONGODB_BIN`) that ENFORCES authentication, started and owned
  * by whoever calls [[MongoOwnedRoleFixture.start]]: a key file and `--auth`, a loopback port that the fixture picks, no Unix
  * socket, its data, log, key file and every file it writes in one private directory of the system's temporary directory (mode
  * 0700, its files 0600). It accepts no server, credential, port or path from its caller: the runner's own server
  * (`nix/tests/with-owned-mongodb.py`) is not used and runs without authentication.
  *
  * `start` initiates the set, makes the fixture's administrator over the server's localhost exception, and proves ONCE that a
  * client without a login can neither read nor write (the server's own refusal, `Unauthorized`). It fails, never skips, where
  * `MONGODB_BIN` names no server. `close` ends the server, waits for its exit and removes the directory by its own path; a
  * start that fails closes what it made, and a shutdown hook of the JVM does the same for an ending that skips `close`.
  *
  * Every password, user name and the key are generated for each run and are never printed: [[exposes]] says, as a boolean,
  * whether a text holds any of them. The users and roles of a case are made over the administrator's connection. */
final class MongoOwnedRoleFixture private (binary: String) extends AutoCloseable {
  import MongoOwnedRoleFixture.*

  private val random = new SecureRandom
  /** The fixture's own private directory: everything it writes lives here, and nothing else. */
  val directory: Path = Files.createTempDirectory("ponygirls-owned-roles-", PrivateDirectory)
  private val secrets = ListBuffer.empty[String]
  private val closed = new AtomicBoolean(false)
  private val clients = ListBuffer.empty[MongoClient]
  private var launched = Option.empty[Process]
  private var port = 0
  private var setName = ""
  private var administrator: MongoClient = null
  /** Ends the server and removes the directory when the JVM ends without `close` having run. */
  private val hook = new Thread(() => close(), "owned-role-fixture-shutdown")
  Runtime.getRuntime.addShutdownHook(hook)

  /** The members of the set as the driver and the product's configuration take them: no user, no password, no database. */
  def url: String = s"mongodb://$Loopback:$port/?replicaSet=$setName"

  /** Whether `text` holds a password, a user name or the key of this run. Never print the secrets themselves. */
  def exposes(text: String): Boolean = secrets.synchronized(secrets.exists(text.contains))

  private def token(bytes: Int): String = {
    val found = new Array[Byte](bytes)
    random.nextBytes(found)
    Base64.getUrlEncoder.withoutPadding().encodeToString(found)
  }
  private def register(value: String): String = { secrets.synchronized(secrets += value); value }
  private def secret(bytes: Int): String = register(token(bytes))
  /** A name of this run (letters and digits), a secret like the rest. */
  private def name(prefix: String, bytes: Int): String = register(prefix + token(bytes).filter(_.isLetterOrDigit))

  /** A file of the fixture's directory, mode 0600, written whole. */
  def file(name: String, content: String): Path = {
    val path = Files.createFile(directory.resolve(name), PrivateFile)
    Files.writeString(path, content, UTF_8)
    path
  }

  /** A password file whose password is not that of any user (a fresh secret of this run). */
  def strangerPasswordFile(): Path = file("stranger-" + UUID.randomUUID(), secret(24))
  /** A user name that no user has (a fresh secret of this run). */
  def strangerUser(): String = name("u", 12)

  private def begin(): Unit = {
    val socket = new ServerSocket(0, 1, InetAddress.getByName(Loopback))
    port = try socket.getLocalPort finally socket.close()
    setName = "owned" + token(4).filter(_.isLetterOrDigit)
    val key = file("keyfile", Base64.getEncoder.encodeToString({ val bytes = new Array[Byte](512); random.nextBytes(bytes); bytes }))
    secrets.synchronized(secrets += Files.readString(key))
    val data = Files.createDirectory(directory.resolve("data"), PrivateDirectory)
    val log = file("mongod.log", "")
    val printed = file("mongod.out", "")
    // The umask is the server's own: what mongod creates is private to this user. `exec` leaves mongod itself as the process we hold.
    val launch = List("/bin/sh", "-c", "umask 077; exec \"$@\"", "mongod-owned", binary,
      "--dbpath", data.toString, "--port", port.toString, "--bind_ip", Loopback, "--nounixsocket", "--replSet", setName,
      "--keyFile", key.toString, "--auth", "--logpath", log.toString, "--logappend",
      "--wiredTigerCacheSizeGB", CacheGiB, "--oplogSize", OplogMiB, "--setParameter", "diagnosticDataCollectionEnabled=false")
    val server = new ProcessBuilder(launch.asJava).redirectErrorStream(true)
      .redirectOutput(ProcessBuilder.Redirect.appendTo(printed.toFile)).start()
    launched = Some(server)
    println(s"MongoDB owned role fixture: mongod pid ${server.pid()}")
    def watched(client: MongoClient): MongoClient = {
      clients.synchronized(clients += client)
      // A server that ends while we wait for it closes the client, which ends the wait at once: no polling.
      server.onExit().thenRun(() => client.close())
      client
    }
    def starting[A](work: => A): A = try work catch {
      case NonFatal(error) if !server.isAlive =>
        throw new IllegalStateException("the owned mongod ended while starting:\n" + tail(printed) + "\n" + tail(log), error)
    }
    def settings(credential: Option[MongoCredential], direct: Boolean, application: String): MongoClientSettings = {
      val configured = MongoClientSettings.builder().applicationName(application).applyToClusterSettings { cluster =>
        cluster.hosts(List(new ServerAddress(Loopback, port)).asJava).serverSelectionTimeout(StartBound.toMillis, TimeUnit.MILLISECONDS)
        if (direct) cluster.mode(ClusterConnectionMode.SINGLE) else cluster.requiredReplicaSetName(setName)
        ()
      }
      credential.foreach(configured.credential(_))
      configured.build()
    }
    def ask(client: MongoClient, database: String, fields: (String, BsonValue)*): BsonDocument =
      client.getDatabase(database).runCommand(document(fields*), classOf[BsonDocument])

    // The server answers a direct connection once it listens; the driver's selection is the wait.
    val direct = watched(MongoClients.create(settings(None, direct = true, "owned-role-initiate")))
    starting {
      ask(direct, "admin", "replSetInitiate" -> document("_id" -> text(setName),
        "members" -> new BsonArray(List[BsonValue](document("_id" -> new BsonInt32(0), "host" -> text(s"$Loopback:$port"))).asJava)))
    }
    // A client of the set waits, by the driver's own selection, for the primary.
    val member = watched(MongoClients.create(settings(None, direct = false, "owned-role-first-user")))
    val adminUser = name("admin", 8)
    val adminPassword = secret(32)
    starting {
      ask(member, "admin", "createUser" -> text(adminUser), "pwd" -> text(adminPassword),
        "roles" -> roles("root" -> "admin"), "mechanisms" -> new BsonArray(List[BsonValue](text("SCRAM-SHA-256")).asJava))
    }
    administrator = watched(MongoClients.create(settings(Some(MongoCredential.createScramSha256Credential(adminUser, "admin", adminPassword.toCharArray)), direct = false, AdministratorApplication)))
    starting(ask(administrator, "admin", "ping" -> new BsonInt32(1)))
    proveAuthenticationEnforced(watched(MongoClients.create(settings(None, direct = false, "owned-role-unauthenticated"))))
    requirePrivate()
  }

  /** Nothing under the fixture's directory is open to a group or to others: the server's files, its log and ours. */
  private def requirePrivate(): Unit = {
    val open = Using.resource(Files.walk(directory))(_.iterator().asScala.toVector.filter { path =>
      Files.getPosixFilePermissions(path).asScala.exists(permission => permission.name.startsWith("GROUP") || permission.name.startsWith("OTHERS"))
    })
    require(open.isEmpty, s"${open.size} files of the owned server's directory are open to others")
  }

  /** The proof that makes every later case mean something: a client without a login is refused a read and a write by the
    * server's own `Unauthorized`, and the administrator is not. Made once, before any case. */
  private def proveAuthenticationEnforced(bare: MongoClient): Unit = {
    def refusal(work: => Unit): Option[Int] = try { work; None } catch { case refused: MongoException => Some(refused.getCode) }
    val probe = (client: MongoClient) => client.getDatabase(ProbeDatabase).getCollection(ProbeCollection, classOf[BsonDocument])
    val refused = List(
      refusal { probe(bare).find().first(); () },
      refusal { probe(bare).insertOne(document("_id" -> new BsonInt32(1))); () },
      refusal { bare.listDatabaseNames().first(); () })
    require(refused.forall(_.contains(Unauthorized)), "the owned server did not refuse a client without a login")
    probe(administrator).insertOne(document("_id" -> new BsonInt32(1)))
    require(probe(administrator).find().first() != null, "the administrator of the owned server cannot read")
    administrator.getDatabase(ProbeDatabase).drop()
  }

  private def tail(file: Path): String =
    // A line that holds a secret of this run (the server logs the user it authenticates or creates) is left out.
    try Files.readAllLines(file).asScala.filterNot(exposes).takeRight(LogEndLines).mkString("\n") catch { case NonFatal(_) => "(none)" }

  private def command(database: String, fields: (String, BsonValue)*): BsonDocument =
    administrator.getDatabase(database).runCommand(document(fields*), classOf[BsonDocument])

  /** The names of the collections of `database`, as the administrator sees them. */
  def collections(database: String): Set[String] = administrator.getDatabase(database).listCollectionNames().asScala.toSet

  /** How many documents `collection` of `database` holds, as the administrator counts them. */
  def documents(database: String, collection: String): Long = administrator.getDatabase(database).getCollection(collection).countDocuments()

  /** The names of the indexes of `collection` of `database`, the one of `_id` among them. */
  def indexes(database: String, collection: String): Set[String] =
    administrator.getDatabase(database).getCollection(collection, classOf[BsonDocument]).listIndexes(classOf[BsonDocument]).asScala.map(_.getString("name").getValue).toSet

  /** The documents of `collection` of `database`, as the administrator reads them. */
  def rows(database: String, collection: String): Vector[BsonDocument] =
    administrator.getDatabase(database).getCollection(collection, classOf[BsonDocument]).find().asScala.toVector

  /** A database name of no one else's. */
  def newDatabase(): String = "ponygirls_auth_" + UUID.randomUUID().toString.replace("-", "")

  /** A principal of the deployment: its user is defined in `admin`, its role holds `inherits` (built-in roles on `database`)
    * and `privileges` on `database`, and its password is in a file of the fixture's directory. */
  def principal(database: String, inherits: List[String], privileges: List[Privilege]): Principal = {
    val role = name("r", 8)
    val user = name("u", 8)
    val password = secret(32)
    command("admin", "createRole" -> text(role), "privileges" -> grants(database, privileges), "roles" -> inheriting(database, inherits))
    command("admin", "createUser" -> text(user), "pwd" -> text(password), "roles" -> roles(role -> "admin"),
      "mechanisms" -> new BsonArray(List[BsonValue](text("SCRAM-SHA-256")).asJava))
    new Principal(user, file("password-" + UUID.randomUUID(), password), "admin", role, database)
  }

  /** The administrator changes what a principal's role holds (the whole of it is replaced); the server applies it to the
    * principal's open connections at its next statement. */
  def reshape(principal: Principal, inherits: List[String], privileges: List[Privilege]): Unit = {
    command("admin", "updateRole" -> text(principal.role), "privileges" -> grants(principal.database, privileges),
      "roles" -> inheriting(principal.database, inherits))
    ()
  }

  /** Starts the server's profiler on `database` (level 2), with room for every statement a case makes, and forgets what it kept. */
  def profiling(database: String): Unit = {
    command(database, "profile" -> new BsonInt32(0))
    val db = administrator.getDatabase(database)
    db.getCollection(ProfileCollection).drop()
    db.createCollection(ProfileCollection, new CreateCollectionOptions().capped(true).sizeInBytes(ProfileBytes))
    command(database, "profile" -> new BsonInt32(2))
    ()
  }

  /** Stops the profiler and removes what it kept: a store that starts on `database` finds no collection of the profiler's, which
    * it would take for a foreign one. */
  def unprofile(database: String): Unit = {
    command(database, "profile" -> new BsonInt32(0))
    administrator.getDatabase(database).getCollection(ProfileCollection).drop()
    ()
  }

  /** The statements of `database` since the profiler was started or last read, in the order of the server; the profiler goes on. */
  def statements(database: String): Vector[Statement] = {
    command(database, "profile" -> new BsonInt32(0))
    val kept = administrator.getDatabase(database).getCollection(ProfileCollection, classOf[BsonDocument])
      .find().sort(document("$natural" -> new BsonInt32(1))).asScala.toVector
    profiling(database)
    kept.flatMap { entry =>
      def named(field: String): String = Option(entry.get(field)).filter(_.isString).fold("")(_.asString.getValue)
      val collection = named("ns").stripPrefix(database + ".")
      Option.when(named("ns").startsWith(database + ".") && collection != ProfileCollection) {
        val operation = named("op") match {
          case "command" => Option(entry.get("command")).filter(_.isDocument).flatMap(_.asDocument.keySet.asScala.headOption).getOrElse("command")
          case other => other
        }
        Statement(operation, collection, named("user"), named("appName"))
      }
    }
  }

  /** Whether `statement` was made over the administrator's connection. */
  def administrators(statement: Statement): Boolean = statement.application == AdministratorApplication

  private def stopServer(): Unit = launched.foreach { server =>
    if (server.isAlive) server.destroy()
    // The server's own exit is awaited; a server that does not leave in time is killed, and that exit is awaited too.
    if (!server.waitFor(StopBound.toSeconds, TimeUnit.SECONDS)) { server.destroyForcibly(); server.waitFor() }
    require(!server.isAlive, "the owned mongod is still running")
  }

  private def removeDirectory(): Unit = if (Files.exists(directory)) {
    Using.resource(Files.walk(directory))(_.iterator().asScala.toVector.reverseIterator.foreach(Files.delete(_)))
  }

  /** Ends the clients and the server, waits for its exit and removes the directory. Idempotent. */
  override def close(): Unit = if (closed.compareAndSet(false, true)) {
    try Runtime.getRuntime.removeShutdownHook(hook) catch { case _: IllegalStateException => () }
    val failures = ListBuffer.empty[Throwable]
    def attempt(step: => Unit): Unit = try step catch { case NonFatal(error) => failures += error }
    attempt(clients.synchronized(clients.foreach(client => try client.close() catch { case NonFatal(_) => () })))
    attempt(stopServer())
    attempt(removeDirectory())
    failures.headOption.foreach { first => failures.tail.foreach(first.addSuppressed); throw first }
  }
}

object MongoOwnedRoleFixture {
  private val Loopback = "127.0.0.1"
  private val BinaryVariable = "MONGODB_BIN"
  /** The server's number for a refused privilege (`Unauthorized`). */
  private val Unauthorized = 13
  // The fixture's own bounded waits: the server's start, as the runner's fixture bounds it, and its stop.
  private val StartBound = 120.seconds
  private val StopBound = 30.seconds
  // The runner's own settings for a server of its suites (nix/tests/with-owned-mongodb.py).
  private val CacheGiB = "1"
  private val OplogMiB = "990"
  private val LogEndLines = 20
  private val ProbeDatabase = "owned_role_probe"
  private val ProbeCollection = "probe"
  private val ProfileCollection = "system.profile"
  private val ProfileBytes = 64L * 1024 * 1024
  private val AdministratorApplication = "owned-role-administrator"
  private val PrivateDirectory = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
  private val PrivateFile = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))

  /** A statement that the server ran on a database, by the server's profiler: its operation (the command's name for a
    * command), its collection, and who ran it (the user and the application name of the connection). */
  final case class Statement(operation: String, collection: String, user: String, application: String)

  /** What a role grants: `actions` on one collection of the principal's database (the empty name is every collection of it). */
  final case class Privilege(collection: String, actions: List[String])

  /** Who asks: a user of `admin`, the file with its password, the authentication database, and the role that the fixture's
    * administrator can change. It holds no password. */
  final class Principal private[mongodb] (val user: String, val passwordFile: Path, val source: String, private[mongodb] val role: String,
      private[mongodb] val database: String) {
    override def toString: String = "Principal(<redacted>)"
  }

  private def text(value: String): BsonValue = new BsonString(value)
  private def document(fields: (String, BsonValue)*): BsonDocument = {
    val built = new BsonDocument()
    fields.foreach((name, value) => built.append(name, value))
    built
  }
  private def array(values: Seq[BsonValue]): BsonArray = new BsonArray(values.asJava)
  private def roles(named: (String, String)*): BsonArray = array(named.map((role, db) => document("role" -> text(role), "db" -> text(db))))
  private def inheriting(database: String, names: List[String]): BsonArray = roles(names.map(_ -> database)*)
  private def grants(database: String, privileges: List[Privilege]): BsonArray = array(privileges.map { privilege =>
    document("resource" -> document("db" -> text(database), "collection" -> text(privilege.collection)),
      "actions" -> array(privilege.actions.map(text)))
  })

  /** Starts the server and returns the fixture, or fails (never skips): without `MONGODB_BIN`, or where the server does not
    * start, does not enforce authentication, or cannot be ended. What a failed start made is ended and removed first. */
  def start(): MongoOwnedRoleFixture = {
    val binary = sys.env.get(BinaryVariable).filter(_.nonEmpty)
      .getOrElse(throw new IllegalStateException(s"$BinaryVariable names no mongod: use the pinned shell (nix develop .#chronicle)"))
    val fixture = new MongoOwnedRoleFixture(binary)
    try fixture.begin() catch {
      case NonFatal(error) =>
        try fixture.close() catch { case NonFatal(closing) => error.addSuppressed(closing) }
        throw error
    }
    fixture
  }
}
