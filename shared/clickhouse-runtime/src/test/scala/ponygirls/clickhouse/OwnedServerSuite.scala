package ponygirls.clickhouse

import java.nio.file.Files

/** The fixture itself: the server answers, dies by SIGKILL and comes back on the same data; and the interlock that
  * keeps the suites off a server the runner does not own. */
final class OwnedServerSuite extends ServerSuite {
  store.test("the owned server is the pinned version and keeps its data over SIGKILL") { db =>
    assertEquals(db.rows("SELECT version() AS version").map(_.text("version")), Vector("26.10.4.207"))
    db.command("CREATE TABLE kept(x UInt8) ENGINE = MergeTree ORDER BY x")
    db.command("INSERT INTO kept VALUES (7)")
    db.server.kill()
    assertEquals(db.direct.execute(Statement("SELECT 1 FORMAT JSONEachRow", Nil, Nil, Payload.Alone)), Answer.Lost(WireLost.Reason.Connection))
    db.server.start()
    assertEquals(db.rows("SELECT x FROM kept").map(_.whole("x")), Vector(7L))
  }

  test("a server is refused without the fixture's marker, and when the marker names another server") {
    val root = Files.createTempDirectory("ponygirls-ch-interlock-")
    try {
      val url = "http://127.0.0.1:1"
      def environment(values: (String, String)*): String => Option[String] = values.toMap.get
      val complete = List("CLICKHOUSE_TEST_URL" -> url, "CLICKHOUSE_TEST_CONTROL" -> "/nonexistent", "CLICKHOUSE_TEST_USER" -> "default")
      assertEquals(OwnedServer.from(environment(complete*)).left.map(_.takeWhile(_ != ';')), Left("refused: not inside the owned ClickHouse fixture"))
      val inside = complete :+ ("PONYGIRLS_OWNED_CLICKHOUSE_ROOT" -> root.toString)
      val refused = Left("refused: CLICKHOUSE_TEST_URL does not name the fixture's own server")
      assertEquals(OwnedServer.from(environment(inside*)), refused)
      Files.writeString(root.resolve(".owned-test-only"), s"${OwnedServer.Marker} http://127.0.0.1:2\n")
      assertEquals(OwnedServer.from(environment(inside*)), refused)
      Files.writeString(root.resolve(".owned-test-only"), s"${OwnedServer.Marker} $url\n")
      assertEquals(OwnedServer.from(environment(inside*)).map(_.uri.toString), Right(url))
    } finally {
      Files.deleteIfExists(root.resolve(".owned-test-only"))
      Files.delete(root)
    }
  }
}
