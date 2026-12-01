package ponygirls.clickhouse

import cats.effect.IO
import java.net.URI
import java.nio.file.{Files, Path}
import java.util.UUID
import scala.concurrent.duration.*

/** The ClickHouse server the runner owns for these suites (`nix/tests/with-owned-clickhouse.py`, started by
  * `shared/clickhouse-runtime/scripts/test-clickhouse.sh`): its endpoint and its control command. The suites never
  * start a server, and they accept only the server whose URL the fixture's marker file names. */
final case class OwnedServer(uri: URI, user: String, passwordFile: Option[Path], control: Path) {
  def endpoint(database: String): Endpoint = Endpoint(uri, database, user, passwordFile)
  /** Ends the server with SIGKILL; returns when it is gone. */
  def kill(): Unit = verb("kill")
  /** Starts the server again on the same data and the same port; returns when it answers. */
  def start(): Unit = verb("start")
  private def verb(name: String): Unit = {
    val process = new ProcessBuilder(control.toString, name).redirectErrorStream(true).start()
    val output = new String(process.getInputStream.readAllBytes()).trim
    if (process.waitFor() != 0) throw new IllegalStateException(s"the fixture's `$name` failed: $output")
  }
}
object OwnedServer {
  val Marker = "ponygirls-owned-clickhouse-test-v1"
  private val Runner = "run shared/clickhouse-runtime/scripts/test-clickhouse.sh in the pinned shell"

  /** The server the environment names, or why it is refused. */
  def from(environment: String => Option[String]): Either[String, OwnedServer] = for {
    url <- environment("CLICKHOUSE_TEST_URL").toRight(s"CLICKHOUSE_TEST_URL required; $Runner")
    root <- environment("PONYGIRLS_OWNED_CLICKHOUSE_ROOT").toRight(s"refused: not inside the owned ClickHouse fixture; $Runner")
    marker = Path.of(root, ".owned-test-only")
    _ <- Either.cond(Files.isRegularFile(marker) && Files.readString(marker).trim == s"$Marker $url", (),
      "refused: CLICKHOUSE_TEST_URL does not name the fixture's own server")
    control <- environment("CLICKHOUSE_TEST_CONTROL").toRight(s"CLICKHOUSE_TEST_CONTROL required; $Runner")
    user <- environment("CLICKHOUSE_TEST_USER").toRight(s"CLICKHOUSE_TEST_USER required; $Runner")
  } yield OwnedServer(URI.create(url), user, environment("CLICKHOUSE_TEST_PASSWORD_FILE").map(Path.of(_)), Path.of(control))

  /** Fails the calling test when the environment names no owned server. */
  def required: OwnedServer = from(sys.env.get).fold(reason => throw new IllegalStateException(reason), identity)
}

/** A statement's rows as they came, for the suites: a `SELECT`'s records, none for a statement that returns none. */
extension (client: ClickHouseClient) {
  def execute(statement: Statement): Answer[Record] = client.rows(statement)(identity)
  def execute(statement: Statement, within: FiniteDuration): Answer[Record] = client.rows(statement, within)(identity)
}

/** A database of its own on the owned server for one test, removed afterwards. */
final class TestDatabase(val server: OwnedServer) extends AutoCloseable {
  val name: String = "ponygirls_test_" + UUID.randomUUID().toString.replace("-", "")
  val endpoint: Endpoint = server.endpoint(name)
  private val wires = new java.util.concurrent.ConcurrentLinkedQueue[HttpWire]
  /** A wire to the test's database through `uri` (the server itself, or a proxy before it), closed with the test. */
  def wire(uri: URI): HttpWire = {
    val wire = HttpWire(endpoint.copy(uri = uri), 5.seconds, ServerSuite.AnswerBytes)
    wires.add(wire)
    wire
  }
  def wire(): HttpWire = wire(server.uri)
  private val system = new ClickHouseClient(wire(), "default", ServerSuite.Statements, ServerSuite.queryIds)
  /** One statement in the test's database, straight to the server. */
  val direct: ClickHouseClient = new ClickHouseClient(wire(), name, ServerSuite.Statements, ServerSuite.queryIds)

  ServerSuite.done(system.execute(Statement(s"CREATE DATABASE $name", Nil, Nil, Payload.Alone)))

  def rows(text: String): Vector[Record] = ServerSuite.done(direct.execute(Statement(text + " FORMAT JSONEachRow", Nil, Nil, Payload.Alone)))
  def command(text: String): Unit = { ServerSuite.done(direct.execute(Statement(text, Nil, Nil, Payload.Alone))); () }
  def close(): Unit = {
    try ServerSuite.done(system.execute(Statement(s"DROP DATABASE IF EXISTS $name SYNC", Nil, Nil, Payload.Alone)))
    finally wires.forEach(_.close())
    ()
  }
}

/** Suites that need the owned server: each test gets a database of its own. Without the fixture's environment every
  * test fails. */
abstract class ServerSuite extends munit.FunSuite {
  import cats.effect.unsafe.implicits.global
  protected def run[A](io: IO[A]): A = io.timeout(ServerSuite.TestBound).unsafeRunSync()
  protected val store: FunFixture[TestDatabase] = FunFixture[TestDatabase](_ => new TestDatabase(OwnedServer.required), _.close())
}
object ServerSuite {
  val TestBound: FiniteDuration = 25.seconds
  val AnswerBytes: Long = 64L * 1024 * 1024
  val Statements: StatementLimits = StatementLimits(20, 25.seconds)
  /** A query id of its own for every statement of a suite's client, as the engine's client has. */
  val queryIds: () => String = () => UUID.randomUUID().toString
  def done(answer: Answer[Record]): Vector[Record] = answer match {
    case Answer.Done(rows) => rows
    case other => throw new AssertionError(s"the statement did not run: $other")
  }
}
