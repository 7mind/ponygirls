package chronicle

import java.nio.file.{Files,Path}

/** The safety interlock of the PostgreSQL test fixtures: they start and empty only a database that the runner names
  * for this JVM and that the runner's marker names as one it made. No PostgreSQL is needed: every case ends in a
  * decision or in the refusal. */
final class PostgresAdapterInterlockTest extends munit.FunSuite {
  private val url="jdbc:postgresql://127.0.0.1:1/owned"
  private val root="PONYGIRLS_OWNED_CHRONICLE_POSTGRES_ROOT"
  private def environment(values: (String,String)*): String => Option[String] = values.toMap.get
  /** A runner's root directory whose marker file holds `lines`, removed afterwards. */
  private def marked[A](lines: String*)(run: Path => A): A = {
    val directory=Files.createTempDirectory("chronicle-pg-interlock-")
    try { Files.writeString(directory.resolve(".owned-test-only"),lines.map(_+"\n").mkString); run(directory) }
    finally { Files.delete(directory.resolve(".owned-test-only")); Files.delete(directory) }
  }
  /** A connection that reports `reported` as its URL and does nothing else: any other call fails the case. */
  private def connection(reported: String): java.sql.Connection = {
    def stub[A](of: Class[A])(answer: PartialFunction[String,AnyRef]): A = java.lang.reflect.Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](of),new java.lang.reflect.InvocationHandler {
      def invoke(self: AnyRef,method: java.lang.reflect.Method,arguments: Array[AnyRef]): AnyRef = answer.applyOrElse(method.getName,(name: String) => fail(s"the reset reached the database: ${of.getSimpleName}.$name"))
    }).asInstanceOf[A]
    stub(classOf[java.sql.Connection]) { case "getMetaData" => stub(classOf[java.sql.DatabaseMetaData]) { case "getURL" => reported } }
  }

  test("the adapter refuses a configuration that names another database than the runner's, before it opens that database") {
    val runner="jdbc:postgresql://127.0.0.1:1/owned"
    // Nothing listens on that port: an adapter that opened the configured database before it refused would fail otherwise.
    val another=Fixtures.config().copy(jdbcUrl="jdbc:postgresql://127.0.0.1:1/another")
    var reached=false
    // A runner that names its database; none (the variable unset, which is when Fixtures.config falls back to a fixed URL).
    List(Some(runner),None).foreach { named =>
      val refusal=intercept[DomainError](PostgresAdapter.database(another,named,_ => true)(_ => reached=true))
      assertEquals((refusal.code,refusal.detail),("test",PostgresAdapter.foreignDatabase))
    }
    assert(!reached,"the case ran on a database the runner does not own")
  }

  test("a database is the runner's own only where the marker file of the runner's root names its JDBC URL: not without a root, not under a root without the file, not where the file names other URLs or holds the URL without the marker word") {
    assert(!PostgresAdapter.owned(environment())(url),"no root")
    val empty=Files.createTempDirectory("chronicle-pg-interlock-")
    try assert(!PostgresAdapter.owned(environment(root -> empty.toString))(url),"a root without the file") finally Files.delete(empty)
    marked(s"${PostgresAdapter.Marker} jdbc:postgresql://127.0.0.1:2/owned",s"${PostgresAdapter.Marker} jdbc:postgresql://127.0.0.1:1/another",url,s"another-word $url") { directory =>
      assert(!PostgresAdapter.owned(environment(root -> directory.toString))(url),"a file that names other URLs")
    }
    // One line for each database of a run: the runner's groups.
    marked(s"${PostgresAdapter.Marker} jdbc:postgresql://127.0.0.1:2/owned",s"${PostgresAdapter.Marker} $url") { directory =>
      val owned=PostgresAdapter.owned(environment(root -> directory.toString))
      assert(owned(url) && owned("jdbc:postgresql://127.0.0.1:2/owned"),"a file that names the URL")
      assert(!owned("jdbc:postgresql://127.0.0.1:1/owned_too") && !owned("jdbc:postgresql://127.0.0.1:11/owned") && !owned("jdbc:postgresql://127.0.0.1:1/"),"a URL that begins or ends as a named one is another database")
    }
  }

  test("a URL names its database with and without what a driver reports beside it: the parameters of a connection, and the prefix of a fixture's wrapping driver; a URL that is no PostgreSQL URL names none") {
    marked(s"${PostgresAdapter.Marker} $url") { directory =>
      val owned=PostgresAdapter.owned(environment(root -> directory.toString))
      List(url,s"$url?options=-c%20statement_timeout%3D10000",s"$url?currentSchema=own_1,public&ApplicationName=backfill",s"jdbc:measure-source:$url",s"jdbc:measure-source:$url?currentSchema=own_1").foreach(reported => assert(owned(reported),reported))
      List("jdbc:postgresql://127.0.0.1:1/another?currentSchema=owned",s"jdbc:measure-source:jdbc:postgresql://127.0.0.1:1/another?url=$url","jdbc:h2:mem:owned","").foreach(reported => assert(!owned(reported),reported))
    }
  }

  test("the adapter refuses a configuration that names the runner's variable's database where the marker does not name it, before it opens that database") {
    // Nothing listens on that port.
    val named=Fixtures.config().copy(jdbcUrl=url)
    var reached=false
    marked(s"${PostgresAdapter.Marker} jdbc:postgresql://127.0.0.1:1/another") { directory =>
      List(PostgresAdapter.owned(environment()),PostgresAdapter.owned(environment(root -> directory.toString))).foreach { owned =>
        val refusal=intercept[IllegalStateException](PostgresAdapter.database(named,Some(url),owned)(_ => reached=true))
        assertEquals(refusal.getMessage,PostgresAdapter.unowned)
      }
    }
    assert(!reached,"the case ran on a database the runner does not own")
  }

  test("the reset that removes profiles and users refuses a connection whose URL the marker of this JVM's runner does not name, before its first statement, whatever configuration it is given") {
    // No runner made this database: not the runner of this JVM, if it has one, and no other.
    val refusal=intercept[IllegalStateException](PostgresAdapter.unregistered(connection("jdbc:postgresql://127.0.0.1:1/another?options=-c%20statement_timeout%3D10000"),Fixtures.config()))
    assertEquals(refusal.getMessage,PostgresAdapter.unowned)
    assert(PostgresAdapter.unowned.contains("chronicle/scripts/test-postgres.sh"),"the refusal names the runner")
  }
}
