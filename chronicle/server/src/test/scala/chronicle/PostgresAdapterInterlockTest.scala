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

  test("a URL names a database of the runner's only as the fixtures of this test tree write one: before `jdbc:postgresql://` nothing, or the prefix of a wrapping driver of this tree, and after `?` parameters of the names that the fixtures append and of no other, whatever a value is; a parameter is judged by its name as the driver takes it, with a value, without one and repeated, and one with nothing in it is refused; a URL that is no PostgreSQL URL names none") {
    marked(s"${PostgresAdapter.Marker} $url") { directory =>
      val owned=PostgresAdapter.owned(environment(root -> directory.toString))
      List(url,s"$url?options=-c%20statement_timeout%3D10000",s"$url?currentSchema=own_1,public&ApplicationName=backfill",s"jdbc:measure-source:$url",s"jdbc:measure-source:$url?currentSchema=own_1").foreach(reported => assert(owned(reported),reported))
      List("jdbc:postgresql://127.0.0.1:1/another?currentSchema=owned",s"jdbc:measure-source:jdbc:postgresql://127.0.0.1:1/another?url=$url","jdbc:h2:mem:owned","").foreach(reported => assert(!owned(reported),reported))
      /** What the interlock decides of each URL, to be compared at once. */
      def decided(urls: List[String]): List[(String,Boolean)] = urls.map(reported => reported -> owned(reported))
      // A UUID as java.util.UUID prints one.
      val unique="0f8fad5b-d9cb-469f-a165-70867728950e"
      val written=List(
        // The four names that the fixtures append, each alone and together; one without a value, and one repeated.
        s"$url?options=-c+enable_indexscan%3Doff",s"$url?currentSchema=%22own_1%22,public",s"$url?ApplicationName=backfill",s"$url?assumeMinServerVersion=9.0",
        s"$url?options=-c%20statement_timeout%3D10000&ApplicationName=backfill&assumeMinServerVersion=9.0",s"$url?currentSchema",s"$url?currentSchema=own_1&currentSchema=own_2",
        // A value is no name: what stands after the first `=` of a parameter, a second `?` too, is its value.
        s"$url?options=PGPORT=2",s"$url?options=-c%20statement_timeout%3D10000?PGPORT=2",
        // The prefix of each wrapping driver of the tree: the five of one name, and the six that a case registers under a name with a UUID of its own.
        s"jdbc:chronicle-source:$url",s"jdbc:measure-source:$url?options=-c%20statement_timeout%3D10000",s"jdbc:chronicle-snapshot:$url",s"jdbc:chronicle-account-characterisation:$url",s"jdbc:chronicle-login-attempts:$url",
        s"jdbc:chronicle-counted:$unique:$url",s"jdbc:chronicle-delayed:$unique:$url",s"jdbc:chronicle-postwrite:$unique:$url",s"jdbc:chronicle-rollback-failure:$unique:$url",s"jdbc:owner-actions-$unique:$url",s"jdbc:heartbeat-$unique:$url?currentSchema=own_1")
      assertEquals(decided(written),written.map(_ -> true))
      val another=List(
        // The names by which PostgreSQL's driver takes a port, a database, a host, a service file and a socket factory; the keys of a service file, which it takes as the first three in any letter case.
        s"$url?PGPORT=2",s"$url?PGDBNAME=another",s"$url?PGHOST=10.0.0.9",s"$url?service=another",s"$url?socketFactory=another.Factory",s"$url?port=2",s"$url?Host=10.0.0.9",s"$url?dbname=another",
        // A name outside the list beside names of it, in every place; without a value; and one that names no destination.
        s"$url?currentSchema=own_1&PGPORT=2",s"$url?PGPORT=2&currentSchema=own_1",s"$url?options=-c%20statement_timeout%3D10000&PGDBNAME=another&ApplicationName=backfill",s"$url?PGPORT",s"$url?socketTimeout=0",
        // A name of the list in another letter case, and with its letters encoded, is another name.
        s"$url?currentschema=own_1",s"$url?OPTIONS=-c%20statement_timeout%3D10000",s"$url?%6Fptions=-c%20statement_timeout%3D10000",
        // A parameter with nothing in it: after the `?`, at the beginning, between two and at the end.
        s"$url?",s"$url?&currentSchema=own_1",s"$url?currentSchema=own_1&&ApplicationName=backfill",s"$url?currentSchema=own_1&",
        // Before the URL: another scheme, a URL of another driver that holds this one, a prefix of the tree twice, more or less than one, and a name of a case's own without its UUID or with another text.
        s"jdbc:another-driver:$url",s"jdbc:h2:mem:fixture;INIT=$url",s"jdbc:measure-source:jdbc:measure-source:$url",s"jdbc:measure-source:jdbc:chronicle-source:$url",s"jdbc:measure-source-2:$url",s"jdbc:measure-source$url",s" $url",
        s"jdbc:heartbeat-:$url",s"jdbc:heartbeat-$url",s"jdbc:heartbeat-1-2-3-4-5:$url",s"jdbc:chronicle-counted:$url",s"jdbc:heartbeat-${unique.toUpperCase}:$url",s"jdbc:heartbeat-$unique:x:$url")
      assertEquals(decided(another),another.map(_ -> false))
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
    // The variable and the configuration hold the marker's URL with a parameter by which the driver takes another port:
    // the marker names the database at the URL's own port, and that one is another.
    marked(s"${PostgresAdapter.Marker} $url") { directory =>
      val elsewhere=s"$url?PGPORT=2"
      val refusal=intercept[IllegalStateException](PostgresAdapter.database(named.copy(jdbcUrl=elsewhere),Some(elsewhere),PostgresAdapter.owned(environment(root -> directory.toString)))(_ => reached=true))
      assertEquals(refusal.getMessage,PostgresAdapter.unowned)
    }
    assert(!reached,"the case ran on a database the runner does not own")
  }

  test("the measurement of the count before a change of the embedding space opens only a database of its run's own: every mode of it, given a database that the runner's marker does not name, is refused by this interlock before it writes a file or asks for a connection") {
    // Nothing listens on that port: a mode that asked for a connection before the interlock would fail by the connection.
    val another="jdbc:postgresql://127.0.0.1:1/another"
    val out=Files.createTempDirectory("chronicle-measurement-interlock-")
    def removed(path: Path): Unit = { if(Files.isDirectory(path)) scala.util.Using.resource(Files.list(path))(_.forEach(removed)); Files.delete(path) }
    try marked(s"${PostgresAdapter.Marker} $url") { directory =>
      val sessions=out.resolve("sessions.tsv"); Files.writeString(sessions,"1\tN\t0\t20\t1\n")
      val into=out.resolve("given")
      // A runner whose marker names another database, and no runner at all.
      List(environment(root -> directory.toString),environment()).foreach { runner =>
        List(List("generate",another,sessions.toString,into.toString),List("walk",another,sessions.toString,into.toString),List("jobs",another,sessions.toString,into.toString),
          List("space",another,into.toString,"second")).foreach { arguments =>
          val refusal=intercept[IllegalStateException](EmbeddingChangeCountMeasurement.run(arguments,runner))
          assertEquals(refusal.getMessage,PostgresAdapter.unowned,arguments.head)
          assert(!Files.exists(into),s"the mode ${arguments.head} wrote before it was refused")
        }
      }
      // A database that the marker names is admitted: the mode that asks for no connection writes its file.
      assert(EmbeddingChangeCountMeasurement.run(List("space",url,into.toString,"second"),environment(root -> directory.toString)))
      assert(Files.isRegularFile(into.resolve("config-second.json")),"the configuration of the other space")
    } finally removed(out)
  }

  test("the reset that removes profiles and users refuses a connection whose URL the marker of this JVM's runner does not name, before its first statement, whatever configuration it is given") {
    // No runner made this database: not the runner of this JVM, if it has one, and no other.
    val refusal=intercept[IllegalStateException](PostgresAdapter.unregistered(connection("jdbc:postgresql://127.0.0.1:1/another?options=-c%20statement_timeout%3D10000"),Fixtures.config()))
    assertEquals(refusal.getMessage,PostgresAdapter.unowned)
    assert(PostgresAdapter.unowned.contains("chronicle/scripts/test-postgres.sh"),"the refusal names the runner")
    // In a JVM of the runner, whose marker names its database: a connection that reports that database's URL with a
    // parameter by which the driver takes another port is a connection of another database.
    PostgresAdapter.named().foreach { mine =>
      val elsewhere=intercept[IllegalStateException](PostgresAdapter.unregistered(connection(s"$mine?PGPORT=1"),Fixtures.config()))
      assertEquals(elsewhere.getMessage,PostgresAdapter.unowned)
    }
  }
}
