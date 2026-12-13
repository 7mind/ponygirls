package ponygirls.clickhouse

import cats.syntax.all.*

final class RuntimeInventorySuite extends ServerSuite {
  private def plan(client: ClickHouseClient, table: String, column: String, label: String): Unit = {
    val answer = ServerSuite.done(client.execute(Statement(s"EXPLAIN PLAN json = 1, optimize = 0, actions = 1 SELECT $column FROM $table FORMAT JSONEachRow",
      Nil, Nil, Payload.Alone)))
    println(s"clickhouse inventory plan ($label): ${answer.map(_.text("explain")).mkString("\n")}")
  }

  store.test("physical inventory sees foreign table definitions and rows outside a control head") { db =>
    run(Engines.engine(db, Engines.Units).use { _ =>
      import cats.effect.IO
      IO.blocking {
        val inventory = new RuntimeInventory(db.direct, db.name, Engines.Units)
        val before = inventory.catalog(Nil)
        assert(!before.unexpected)
        inventory.requireUnfilteredControl()
        val policy = "control_policy_" + db.name
        db.command(s"CREATE ROW POLICY $policy ON ${db.name}.control FOR SELECT USING kind != 'import-event' TO CURRENT_USER")
        try intercept[CollectionNotPermitted](inventory.requireUnfilteredControl())
        finally db.command(s"DROP ROW POLICY $policy ON ${db.name}.control")
        plan(db.direct, "control", "kind", "empty MergeTree")
        plan(db.direct, "incarnation", "session", "empty Join")
        val empty = scala.util.Try(inventory.occupied("control"))
        db.command("CREATE TABLE foreign_empty (value String) ENGINE = MergeTree ORDER BY value")
        assert(inventory.catalog(Nil).unexpected)
        db.command("DROP TABLE foreign_empty SYNC")
        assertEquals(inventory.identity(), before.identity)
        val writer = java.util.UUID.randomUUID().toString
        ServerSuite.done(db.direct.execute(Statements.register(writer)))
        val now = db.rows("SELECT toUnixTimestamp64Milli(now64(3)) AS stamp").head.whole("stamp")
        val header = Header(1L, 0L, java.util.UUID.randomUUID().toString, false, writer, now, Rows.Forever)
        val block = Rows.block(header, List(Change.Put(Engines.row("outside", "key", "not committed"))))
        val data = block.drop(block.indexOf('\n'.toByte) + 1)
        ServerSuite.done(db.direct.execute(Statements.commit(header.slot, data)))
        plan(db.direct, "control", "kind", "populated MergeTree")
        plan(db.direct, "incarnation", "session", "Join with registration")
        assertEquals(db.rows("SELECT session, ok FROM incarnation").map(row => row.text("session") -> row.whole("ok")), Vector(writer -> 1L))
        assert(!inventory.invalidRegistrations())
        db.command("INSERT INTO incarnation VALUES ('unexpected', 0)")
        assert(inventory.invalidRegistrations())
        assert(!empty.get)
        assertEquals(inventory.current(), None)
        assert(inventory.occupied("control"))
      }
    })
  }

  store.test("a service principal with only table-specific visibility cannot attest an empty database") { db =>
    import cats.effect.{IO, Resource}
    val user = "inventory_" + java.util.UUID.randomUUID().toString.replace("-", "")
    val config = Engines.config(db, Engines.Units)
    val account = Resource.make(IO.blocking(db.command(s"CREATE USER $user IDENTIFIED WITH no_password")))(_ => IO.blocking(db.command(s"DROP USER $user")))
    val wire = Resource.fromAutoCloseable(IO(HttpWire(config.endpoint.copy(user = user, passwordFile = None), config.connectTimeout, config.maxAnswerBytes)))
    run((Engines.engine(db, Engines.Units) *> account *> wire).use { http => IO.blocking {
      val client = new ClickHouseClient(http, db.name, config.statements, ServerSuite.queryIds)
      val inventory = new RuntimeInventory(client, db.name, config.units)
      db.command("CREATE TABLE foreign_hidden (key String) ENGINE = MergeTree ORDER BY key")
      db.command(s"GRANT SELECT ON system.tables, SELECT ON system.mutations, SELECT ON system.detached_tables, SHOW TABLES ON ${db.name}.control TO $user")
      intercept[CollectionNotPermitted](inventory.catalog(Nil))
      db.command(s"GRANT SHOW TABLES ON ${db.name}.*, SELECT ON ${db.name}.foreign_hidden TO $user")
      assert(inventory.catalog(Nil).unexpected)
      db.command("INSERT INTO foreign_hidden VALUES ('synthetic')")
      val masked = "masked_" + db.name
      db.command(s"CREATE ROW POLICY $masked ON ${db.name}.foreign_hidden FOR SELECT USING 0 TO $user")
      try {
        plan(client, "foreign_hidden", "key", "populated MergeTree with all rows hidden")
        val filtered = ServerSuite.done(client.execute(Statement("SELECT key FROM foreign_hidden FORMAT JSONEachRow", Nil, Nil, Payload.Alone)))
        assert(filtered.isEmpty)
        intercept[CollectionNotPermitted](inventory.occupied("foreign_hidden"))
        db.command(s"GRANT SELECT ON system.parts TO $user")
        plan(client, "system.parts", "rows", "unfiltered active-part metadata")
        assert(inventory.occupied("foreign_hidden"))
        val hiddenParts = "parts_" + db.name
        db.command(s"CREATE ROW POLICY $hiddenParts ON system.parts FOR SELECT USING table != 'foreign_hidden' TO $user")
        try intercept[CollectionNotPermitted](inventory.occupied("foreign_hidden"))
        finally db.command(s"DROP ROW POLICY $hiddenParts ON system.parts")
      } finally db.command(s"DROP ROW POLICY $masked ON ${db.name}.foreign_hidden")
      val policy = "hide_" + db.name
      db.command(s"CREATE ROW POLICY $policy ON system.tables FOR SELECT USING name != 'foreign_hidden' TO $user")
      try intercept[CollectionNotPermitted](inventory.catalog(Nil))
      finally db.command(s"DROP ROW POLICY $policy ON system.tables")
    }})
  }

  store.test("an immutable event recovers its own native witness after later commits") { db =>
    run(Engines.engine(db, Engines.Units).use { engine =>
      val inventory = new RuntimeInventory(db.direct, db.name, Engines.Units)
      val event = Engines.row("import-event", "expected", "committed")
      for {
        _ <- engine.write(_.put(event))
        committed <- cats.effect.IO.blocking(inventory.current().get)
        _ <- engine.write(_.put(Engines.row("another-event", "later", "later")))
        latest <- cats.effect.IO.blocking(inventory.current().get)
        _ <- cats.effect.IO.blocking {
          db.command(s"ALTER TABLE control DELETE WHERE kind = '${Rows.HeaderKind}' AND seq = ${committed.sequence} SETTINGS mutations_sync = 2")
          assertEquals(db.rows(s"SELECT seq FROM control WHERE kind = '${Rows.HeaderKind}' AND seq = ${committed.sequence}").size, 0)
        }
        recovered <- cats.effect.IO.blocking(inventory.event(event.kind, event.key, latest.sequence))
      } yield {
        assertNotEquals(latest, committed)
        assertEquals(recovered, committed)
      }
    })
  }
}
