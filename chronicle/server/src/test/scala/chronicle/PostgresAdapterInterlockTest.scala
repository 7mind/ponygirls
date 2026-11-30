package chronicle

/** The safety interlock of the PostgreSQL test adapter: it starts and empties only the database the runner names. No
  * PostgreSQL is needed: every case ends in the refusal. */
final class PostgresAdapterInterlockTest extends munit.FunSuite {
  test("the adapter refuses a configuration that names another database than the runner's, before it opens that database") {
    val runner="jdbc:postgresql://127.0.0.1:1/owned"
    // Nothing listens on that port: an adapter that opened the configured database before it refused would fail otherwise.
    val another=Fixtures.config().copy(jdbcUrl="jdbc:postgresql://127.0.0.1:1/another")
    var reached=false
    // A runner that names its database; none (the variable unset, which is when Fixtures.config falls back to a fixed URL).
    List(Some(runner),None).foreach { named =>
      val refusal=intercept[DomainError](PostgresAdapter.database(another,named)(_ => reached=true))
      assertEquals((refusal.code,refusal.detail),("test",PostgresAdapter.foreignDatabase))
    }
    assert(!reached,"the case ran on a database the runner does not own")
  }
}
