package blabber

import blabber.support.{ChatSuite, MainChild, PostgresAdapter}
import cats.effect.IO
import cats.effect.unsafe.implicits.global
import io.circe.Json
import java.nio.file.{Files, Path}
import scala.concurrent.duration.*
import scala.util.Using

/** PostgreSQL only: the server as `Main` runs it, in a child JVM as deployed, on the lane's own database, from a
  * configuration that selects PostgreSQL and has a `clickhouse` section beside its `database`. What a start on
  * PostgreSQL does has its checks on the native executable; this suite holds one thing of the store's selection that
  * needs a PostgreSQL server which answers: a start that has come past its database asks nothing of the section it
  * did not select. (`ConfigSuite` holds the same for a start whose database is away, without a server.) */
final class PostgresMainSuite extends munit.FunSuite {
  /** The bound of a case of this lane, as every suite on PostgreSQL has it (owner decision Q297): the case as a whole,
    * its two child JVMs included. Each wait of the case ends when that bound has passed since the case began. */
  override val munitTimeout = ChatSuite.Bound
  private val Serving = MainChild.KnownJvmNotices ++ MainChild.BoundListenerNotices
  private val temp = new blabber.support.TempPaths
  override def afterEach(context: AfterEach): Unit = try temp.release() finally super.afterEach(context)
  private def freePort(): Int = Using.resource(new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")))(_.getLocalPort)

  /** The example configuration on the lane's database, with credential files of the case, a listener on a free port
    * and `clickhouse` beside `database`; no key `storage`. */
  private def configuration(dir: Path, clickhouse: Json): String = {
    def file(name: String, content: String): Json = Json.fromString(Files.writeString(dir.resolve(name), content).toString)
    val example = io.circe.parser.parse(Files.readString(Path.of("..", "docs", "config.example.json"))).fold(throw _, identity)
    val credentialed = example.hcursor.downField("auth").downField("users").downArray.downField("passwordHashFile")
      .set(file("operator.pbkdf2", ponygirls.auth.Password.hash("synthetic operator password".toCharArray) + "\n")).up.up
      .downN(1).downField("tokens").downArray.downField("hashFile").set(file("ci.sha256", ponygirls.auth.Secrets.digest(blabber.support.Credentials.token()) + "\n")).top.get
    val owned = PostgresAdapter.config
    val database = credentialed.hcursor.downField("database").withFocus(_.mapObject(_.add("jdbcUrl", Json.fromString(owned.jdbcUrl))
      .add("user", Json.fromString(owned.user)).add("passwordFile", Json.fromString(owned.passwordFile.toString)))).top.get
    Files.writeString(dir.resolve("blabber.json"), database.mapObject(_.add("listenPort", Json.fromInt(freePort())).add("clickhouse", clickhouse)).noSpaces).toString
  }

  test("a start on PostgreSQL that its server answers asks nothing of a clickhouse section beside it: migrate ends with exit 0, serve comes to its ready line and ends with exit 0 at SIGTERM, no line names ClickHouse, and at the section's address, where the case listens, nobody connects") {
    val deadline = System.nanoTime() + ChatSuite.Bound.toNanos
    def left: FiniteDuration = (deadline - System.nanoTime()).max(0L).nanos
    val dir = temp.directory("blabber-postgres-main")
    // A migrated, empty database, as every case of the lane begins with.
    PostgresAdapter.database(PostgresAdapter.config).use(_ => IO.unit).unsafeRunSync()
    Using.resource(new java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))) { listener =>
      listener.setSoTimeout(250)
      // A start that asked the section would connect here and, unanswered, end within the section's own second.
      val path = configuration(dir, Json.obj("url" -> Json.fromString(s"http://127.0.0.1:${listener.getLocalPort}"), "database" -> Json.fromString("blabber_synthetic"),
        "user" -> Json.fromString("synthetic"), "startWaitMs" -> Json.fromInt(1000)))
      assertEquals(MainChild.run(dir, left, "migrate", path), (0, Nil, ""))
      val server = MainChild.start(dir, "serve", path)
      try {
        while (server.alive && !server.output.linesIterator.contains("blabber: ready") && System.nanoTime() < deadline) Thread.sleep(50)
        assert(server.alive && server.output.linesIterator.contains("blabber: ready"), "the server did not come to its ready line: " + server.errors.mkString(" | "))
        server.terminate()
        assertEquals((server.exited(left), server.errors(Serving), server.output.linesIterator.toList), (Some(0), Nil, List("blabber: ready")))
      } finally server.close()
      intercept[java.net.SocketTimeoutException](listener.accept())
    }
  }
}
