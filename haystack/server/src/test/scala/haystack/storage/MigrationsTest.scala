package haystack.storage

import cats.effect.IO
import cats.syntax.all.*
import haystack.domain.*
import haystack.storage.postgres.{MigrationRefused, Migrations, PostgresItemRepository, Sql}
import ponygirls.runtime.{JdbcDatabase, JdbcFailure}
import java.nio.charset.StandardCharsets
import TestSupport.*

/** Effectual-GoodCommunication: actual legacy schema fixtures and production
  * migration transactions, not rewritten golden expectations or a fake upgrader.
  * PostgreSQL only: the schema migrations of the PostgreSQL adapter.
  */
class MigrationsTest extends ContractSuite {
  private def legacy(database: JdbcDatabase, versions: Vector[String] = Vector("0001-initial", "0002-search", "0003-tags")): IO[Unit] = database.transaction { c =>
    versions.foreach { version =>
      val stream = Option(getClass.getResourceAsStream("/" + version + ".sql")).getOrElse(fail("missing production migration " + version))
      val text = try new String(stream.readAllBytes(), StandardCharsets.UTF_8) finally stream.close()
      val statement = c.createStatement()
      try statement.execute(text) finally statement.close()
      Sql.update(c, "INSERT INTO schema_migrations(version) VALUES(?)", version)
    }
    Sql.update(c, "INSERT INTO store_metadata(id,activity_project_id) VALUES(1,?)", Activity)
    ()
  }
  private val throughFive = Vector("0001-initial", "0002-search", "0003-tags", "0004-scala-current", "0005-exact-numeric-query")
  private def seedOldTags(db: JdbcDatabase): IO[Vector[(String, Int, String)]] = db.transaction { c =>
    val early = Vector.tabulate(128)(i => f"aa$i%03d")
    val special = Vector("zzneedle", "İzmir", "ΟΣ", "ΟΣΑ", "ＺＺwide", "ﬁxture", "𐐀name", "zzneedle")
    val expected = Vector.newBuilder[(String, Int, String)]
    (early ++ special).grouped(64).zipWithIndex.foreach { case (tags, index) =>
      val item = "legacy-tags-" + index
      val text = doc(fields = "{\"n\":9007199254740993}", extra = ",\"tags\":" + io.circe.Json.arr(tags.map(io.circe.Json.fromString)*).noSpaces)
      Sql.update(c, "INSERT INTO items(project_id,item_id,revision,document,document_text,created_at,created_by,modified_at,modified_by) VALUES('p',?,1,?::jsonb,?,?,'historical-author',?,'historical-author')", item, text, text, Now, Now)
      Sql.update(c, "INSERT INTO item_revisions(project_id,item_id,revision,document,document_text,modified_at,modified_by,token_id) VALUES('p',?,1,?::jsonb,?,?,'historical-author','old-token')", item, text, text, Now)
      tags.zipWithIndex.foreach { case(tag, position) => expected += ((item, position, tag)) }
    }
    expected.result()
  }
  test("0006 backfills prefix-eligible ROOT tags before the bound without rewriting historical rows") { run(emptyDatabase.use { db => for {
    _ <- legacy(db, throughFive)
    expected <- seedOldTags(db)
    before <- snapshot(db)
    _ <- Migrations.initialize(db, Activity)
    rows <- db.transaction(c => Sql.rows(c, "SELECT item_id,position,tag,tag_folded FROM item_tag_values ORDER BY item_id COLLATE \"C\",position")(r => (r.getString(1), r.getInt(2), r.getString(3), r.getString(4))))
    _ = assertEquals(rows, expected.map { case(item, position, tag) => (item, position, tag, tag.toLowerCase(java.util.Locale.ROOT)) })
    folded = rows.map(r => r._3 -> r._4).toMap
    _ = assertEquals(folded("İzmir"), "i\u0307zmir"); _ = assertEquals(folded("ΟΣ"), "ος"); _ = assertEquals(folded("ΟΣΑ"), "οσα")
    _ = assertEquals(folded("ＺＺwide"), "ｚｚwide"); _ = assertEquals(folded("ﬁxture"), "ﬁxture"); _ = assertEquals(folded("𐐀name"), "𐐨name")
    completion <- new PostgresItemRepository(db).complete("tag:zz")
    _ = assertEquals(completion, Vector("tag:zzneedle"))
    after <- snapshot(db); _ = assertEquals(after, before)
    _ <- Migrations.initialize(db, Activity)
    count <- db.transaction(c => Sql.rows(c, "SELECT count(*) FROM item_tag_values")(_.getLong(1)).head)
    _ = assertEquals(count, expected.size.toLong)
  } yield () }) }
  test("0006 DDL and backfill roll back together when its migration ledger insert fails") { run(emptyDatabase.use { db => for {
    _ <- legacy(db, throughFive)
    expected <- seedOldTags(db)
    before <- snapshot(db)
    _ <- db.transaction { c =>
      Sql.update(c, "CREATE FUNCTION reject_test_tag_migration() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'synthetic tag migration failure'; END $$")
      Sql.update(c, "CREATE TRIGGER reject_test_tag_migration BEFORE INSERT ON schema_migrations FOR EACH ROW WHEN (NEW.version = '0006-tag-completion') EXECUTE FUNCTION reject_test_tag_migration()")
    }
    _ <- (for {
      failure <- Migrations.initialize(db, Activity).attempt
      _ = assert(failure.left.toOption.exists(_.isInstanceOf[JdbcFailure]))
      absent <- db.transaction(c => Sql.rows(c, "SELECT to_regclass('item_tag_values') IS NULL")(_.getBoolean(1)).head)
      _ = assert(absent)
      versions <- db.transaction(c => Sql.rows(c, "SELECT version FROM schema_migrations ORDER BY version")(_.getString(1)))
      _ = assertEquals(versions, throughFive)
      after <- snapshot(db); _ = assertEquals(after, before)
    } yield ()).guarantee(db.transaction { c =>
      Sql.update(c, "DROP TRIGGER reject_test_tag_migration ON schema_migrations")
      Sql.update(c, "DROP FUNCTION reject_test_tag_migration()")
      ()
    })
    _ <- Migrations.initialize(db, Activity)
    count <- db.transaction(c => Sql.rows(c, "SELECT count(*) FROM item_tag_values")(_.getLong(1)).head)
    _ = assertEquals(count, expected.size.toLong)
    after <- snapshot(db); _ = assertEquals(after, before)
  } yield () }) }
  private def snapshot(db: JdbcDatabase): IO[Map[String, Vector[String]]] = db.transaction { c =>
    Vector("items", "item_revisions", "item_links", "item_search", "write_requests", "store_metadata").map { table =>
      table -> Sql.rows(c, s"SELECT row_to_json(t)::text FROM $table t ORDER BY row_to_json(t)::text")(_.getString(1))
    }.toMap
  }
  private def ledger(db: JdbcDatabase) = db.transaction(c => Sql.rows(c,
    "SELECT version,applied_at FROM schema_migrations ORDER BY version")(r => r.getString(1) -> r.getTimestamp(2).toInstant))

  test("a new start leaves predecessor data readable but prevents another predecessor start") { run(emptyDatabase.use { db =>
    val items = new PostgresItemRepository(db)
    def readItems = items.allCurrent().map(_.map(item => (item.key,item.revision,item.documentCanonical,item.metadata)))
    for {
      _ <- Migrations.initialize(db, Activity, Migrations.preFenceVersions)
      operation = op()
      _ <- items.commit(operation, Alice, Now)
      _ <- Migrations.initialize(db, Activity, Migrations.preFenceVersions)
      before <- snapshot(db)
      oldLedger <- ledger(db)
      read <- readItems
      _ = assert(read.nonEmpty)
      _ <- Migrations.initialize(db, Activity)
      fenced <- ledger(db)
      _ <- expectFault(Migrations.initialize(db, Activity, Migrations.preFenceVersions), "config")
      refusedLedger <- ledger(db)
      refusedData <- snapshot(db)
      _ = assertEquals(refusedLedger, fenced)
      _ = assertEquals(refusedData, before)
      _ = assertEquals(fenced.filter(row => oldLedger.exists(_._1 == row._1)), oldLedger)
      _ <- Migrations.initialize(db, Activity)
      repeated <- ledger(db)
      _ = assertEquals(repeated, fenced)
      after <- snapshot(db)
      _ = assertEquals(after, before)
      reread <- readItems
      _ = assertEquals(reread, read)
    } yield ()
  }) }

  test("eight concurrent startup migrations on an empty database converge once") { run(emptyDatabase.use { db => for {
    _ <- Vector.fill(8)(Migrations.initialize(db, Activity)).parSequence_
    recorded <- ledger(db)
    _ <- expectFault(Migrations.initialize(db, Activity, Migrations.preFenceVersions), "config")
    _ <- Migrations.initialize(db, Activity)
    reopened <- ledger(db)
    _ = assertEquals(reopened, recorded)
    metadata <- db.transaction(c => Sql.rows(c, "SELECT activity_project_id FROM store_metadata")(_.getString(1)))
    _ = assertEquals(metadata, Vector(Activity))
    cutovers <- db.transaction(c => Sql.rows(c, "SELECT contract FROM haystack_contract_cutovers ORDER BY contract")(_.getString(1)))
    _ = assertEquals(cutovers, Vector("haystack.api/1.0.0", "haystack.replay/node-retired"))
  } yield () }) }

  test("activity namespace mismatch fails closed without changing existing metadata or history") { run(initializedDatabase.use { db => for {
    _ <- new PostgresItemRepository(db).commit(op(), Alice, Now)
    before <- snapshot(db)
    fault <- expectFault(Migrations.initialize(db, "other-namespace"), "config")
    _ = assert(fault.message.contains("namespace"))
    after <- snapshot(db); _ = assertEquals(after, before)
    _ <- Migrations.initialize(db, Activity)
  } yield () }) }

  test("unknown migration version is rejected and never erased/reinterpreted") { run(emptyDatabase.use { db => for {
    _ <- legacy(db)
    _ <- db.transaction(c => Sql.update(c, "INSERT INTO schema_migrations(version) VALUES('9999-future')"))
    before <- snapshot(db)
    unknown <- expectFault(Migrations.initialize(db, Activity), "config")
    // The text of a refused schema, as every build has told it: the store is not retired, and no line says more.
    _ = assertEquals(unknown.message, "unknown database migration")
    after <- snapshot(db); _ = assertEquals(after, before)
    versions <- db.transaction(c => Sql.rows(c, "SELECT version FROM schema_migrations ORDER BY version")(_.getString(1)))
    _ = assertEquals(versions, Vector("0001-initial", "0002-search", "0003-tags", "9999-future"))
    missing <- db.transaction(c => Sql.rows(c, "SELECT to_regclass('haystack_contract_cutovers') IS NULL")(_.getBoolean(1)).head)
    _ = assert(missing)
  } yield () }) }

  test("the row that retires a store is one row of the ledger that no migration is named as: a start on the store is refused before any effect, as a configuration fault that names the store it was left for and when; its export opens and says for what; the same retirement again writes nothing; another one, and a ledger that holds an unknown row, are refused; a name that holds a credential or passes the bound, and a text that is no digest, are refused before the database is asked; restoring removes exactly that row, and the store starts as it was") { run(emptyDatabase.use { db => for {
    _ <- Migrations.initialize(db, Activity)
    storage = postgres.PostgresStorage(db, TransferSupport.policy, None, TransferSupport.indexing)
    _ <- storage.initializeProjection *> storage.items.commit(op(), Alice, Now)
    ledger = db.transaction(c => Sql.rows(c, "SELECT version,applied_at FROM schema_migrations ORDER BY version")(r => r.getString(1) -> r.getTimestamp(2).toInstant))
    refusal = (unit: IO[Unit]) => unit.attempt.map(_.left.toOption.collect { case TransferRefused(found) => found })
    retirement = Retirement.of("http://clickhouse.example:8123/haystack", "content")
    before <- (snapshot(db), ledger).tupled
    _ <- storage.retire(retirement)
    rows <- ledger
    _ = assertEquals(rows.map(_._1).diff(before._2.map(_._1)), Vector("migrated-to=http://clickhouse.example:8123/haystack content=" + retirement.content))
    retired <- (snapshot(db), ledger).tupled
    fault <- expectFault(Migrations.initialize(db, Activity), "config")
    _ = assertEquals(fault.message, s"the store was migrated to http://clickhouse.example:8123/haystack at ${rows.last._2.truncatedTo(java.time.temporal.ChronoUnit.SECONDS)} and retired: " +
      "start the server on that store, or go back with revert-store")
    _ <- storage.retire(retirement)
    _ <- (snapshot(db), ledger).tupled.map(assertEquals(_, retired))
    _ <- storage.exporting(PieceBounds.production)(view => IO.pure(view.retirement)).map(assertEquals(_, Some(retirement)))
    origin <- storage.exporting(PieceBounds.production)(view => IO.pure(view.origin))
    _ <- storage.standing.map(assertEquals(_, StoreStanding(origin, Some(retirement))))
    other = Retirement.of("http://clickhouse.example:8123/another", "content")
    _ <- refusal(storage.retire(other)).map(assertEquals(_, Some(TransferRefusal.SourceRetired)))
    _ <- refusal(storage.restore(other)).map(assertEquals(_, Some(TransferRefusal.SourceRetired)))
    // What a row does not hold: a user and a password, a query, a blank, more than the bound, a text that is no digest.
    invalid = Vector("http://user:password@clickhouse.example:8123/haystack", "http://clickhouse.example:8123/haystack?user=u", "clickhouse example", "h" * 401, "").map(Retirement(_, retirement.content)) :+
      Retirement(retirement.successor, "content")
    _ <- invalid.traverse_(held => (storage.retire(held).attempt, storage.restore(held).attempt).mapN((retire, restore) =>
      assert(retire.left.exists(_.isInstanceOf[IllegalArgumentException]) && restore.left.exists(_.isInstanceOf[IllegalArgumentException]), held)))
    _ <- (snapshot(db), ledger).tupled.map(assertEquals(_, retired))
    // A build takes back only what it can read: account tables at a version above this binary's are a later build's.
    _ <- Vector("ponygirls_account_schema" -> 2, "ponygirls_imperative_schema" -> 1).traverse_ { (table, own) => for {
      _ <- db.transaction(c => Sql.update(c, s"UPDATE $table SET version=${own + 1}"))
      _ <- refusal(storage.standing.void).map(assertEquals(_, Some(TransferRefusal.RetiredByLater)))
      _ <- refusal(storage.restore(retirement)).map(assertEquals(_, Some(TransferRefusal.RetiredByLater)))
      _ <- refusal(storage.exporting(PieceBounds.production)(_ => IO.unit)).map(assertEquals(_, Some(TransferRefusal.RetiredByLater)))
      _ <- db.transaction(c => Sql.update(c, s"UPDATE $table SET version=$own"))
    } yield () }
    _ <- (snapshot(db), ledger).tupled.map(assertEquals(_, retired))
    _ <- storage.restore(retirement)
    _ <- (snapshot(db), ledger).tupled.map(assertEquals(_, before))
    _ <- storage.restore(retirement) *> Migrations.initialize(db, Activity)
    _ <- storage.exporting(PieceBounds.production)(view => IO.pure(view.retirement)).map(assertEquals(_, None))
    // A row that is neither a migration nor the retirement: the store is not one the tool retires or takes back.
    _ <- db.transaction(c => Sql.update(c, "INSERT INTO schema_migrations(version) VALUES('9999-future')"))
    _ <- refusal(storage.retire(retirement)).map(assertEquals(_, Some(TransferRefusal.SourceNotCurrent)))
    _ <- refusal(storage.restore(retirement)).map(assertEquals(_, Some(TransferRefusal.SourceNotCurrent)))
    _ <- refusal(storage.standing.void).map(assertEquals(_, Some(TransferRefusal.SourceNotCurrent)))
    _ <- db.transaction(c => Sql.update(c, "INSERT INTO schema_migrations(version) VALUES(?)", "migrated-to=http://clickhouse.example:8123/haystack content=" + retirement.content))
    // One row of the retirement's form beside a row named as a migration that this binary does not have: a later build retired the store.
    time <- db.transaction(c => Sql.rows(c, "SELECT applied_at FROM schema_migrations WHERE version LIKE 'migrated-to=%'")(_.getTimestamp(1).toInstant.truncatedTo(java.time.temporal.ChronoUnit.SECONDS)).head)
    later <- expectFault(Migrations.initialize(db, Activity), "config")
    _ = assertEquals(later.message, s"the store was migrated to http://clickhouse.example:8123/haystack at $time and retired by a later build of this server than this binary: use that build or a later one")
    all = Vector(storage.standing.void, storage.restore(retirement), storage.exporting(PieceBounds.production)(_ => IO.unit))
    _ <- all.traverse_(refusal(_).map(assertEquals(_, Some(TransferRefusal.RetiredByLater))))
    // A row of neither form beside them, or a second row of the retirement's form, is of no build: unknown, as before.
    _ <- Vector("a row of no form", "migrated-to=http://clickhouse.example:8123/another content=" + retirement.content).traverse_ { row => for {
      _ <- db.transaction(c => Sql.update(c, "INSERT INTO schema_migrations(version) VALUES(?)", row))
      unknown <- expectFault(Migrations.initialize(db, Activity), "config"); _ = assertEquals(unknown.message, "unknown database migration")
      _ <- all.traverse_(refusal(_).map(assertEquals(_, Some(TransferRefusal.SourceNotCurrent))))
      _ <- db.transaction(c => Sql.update(c, "DELETE FROM schema_migrations WHERE version=?", row))
    } yield () }
    _ <- all.traverse_(refusal(_).map(assertEquals(_, Some(TransferRefusal.RetiredByLater))))
  } yield () }) }

  test("retirement during startup refuses the manifest lookup, index opening and remaining projection") { run(emptyDatabase.use { db =>
    val storage = postgres.PostgresStorage(db, TransferSupport.policy, None, TransferSupport.indexing)
    val retirement = Retirement.of("http://clickhouse.example:8123/haystack", "content")
    for {
      _ <- storage.migrate(Activity) *> storage.initializeProjection *> storage.items.commit(op(), Alice, Now)
      projection <- storage.openIndex(_ => ())
      _ <- storage.retire(retirement)
      refused <- expectFault(storage.migrate(Activity), "config")
      _ <- expectFault(storage.saved, "config").map(assertEquals(_, refused))
      _ <- expectFault(storage.initializeProjection, "config").map(assertEquals(_, refused))
      _ <- expectFault(projection, "config").map(assertEquals(_, refused))
    } yield ()
  }) }

  test("a store that an earlier build laid out and retired, its ledger short of this binary's later migrations: it says for what it is retired and is taken back as it is, and the next start applies what is missing; it is not exported, which says that it is retired and names the way back, and not retired anew; an unretired store of an earlier layout is told as before") { run(emptyDatabase.use { db => for {
    _ <- legacy(db, throughFive)
    storage = postgres.PostgresStorage(db, TransferSupport.policy, None, TransferSupport.indexing)
    refusal = (unit: IO[Unit]) => unit.attempt.map(_.left.toOption.collect { case TransferRefused(found) => found })
    exported = refusal(storage.exporting(PieceBounds.production)(_ => IO.unit))
    retirement = Retirement.of("http://clickhouse.example:8123/haystack", "content")
    // Not retired, of an earlier layout: nothing new.
    _ <- exported.map(assertEquals(_, Some(TransferRefusal.SourceNotCurrent)))
    _ <- refusal(storage.retire(retirement)).map(assertEquals(_, Some(TransferRefusal.SourceNotCurrent)))
    earlier <- storage.standing; _ = assertEquals(earlier.retirement, None)
    // As the earlier build retired it: its migrations and the one row.
    _ <- db.transaction(c => Sql.update(c, "INSERT INTO schema_migrations(version) VALUES(?)", "migrated-to=http://clickhouse.example:8123/haystack content=" + retirement.content))
    _ <- storage.standing.map(assertEquals(_, StoreStanding(earlier.origin, Some(retirement))))
    _ <- exported.map(assertEquals(_, Some(TransferRefusal.SourceRetiredEarlier)))
    _ <- refusal(storage.retire(retirement)).map(assertEquals(_, Some(TransferRefusal.SourceNotCurrent)))
    fault <- expectFault(Migrations.initialize(db, Activity), "config"); _ = assert(fault.message.startsWith("the store was migrated to http://clickhouse.example:8123/haystack at "), fault.message)
    _ <- storage.restore(retirement)
    versions <- db.transaction(c => Sql.rows(c, "SELECT version FROM schema_migrations ORDER BY version")(_.getString(1))); _ = assertEquals(versions, throughFive)
    _ <- Migrations.initialize(db, Activity)
    _ <- storage.standing.map(assertEquals(_, StoreStanding(earlier.origin, None)))
    _ <- storage.exporting(PieceBounds.production)(view => IO.pure(view.retirement)).map(assertEquals(_, None))
  } yield () }) }

  test("injected cutover ledger failure rolls back schema changes and successful retry installs once") { run(emptyDatabase.use { db => for {
    _ <- legacy(db)
    _ <- db.transaction { c =>
      Sql.update(c, "CREATE FUNCTION reject_test_migration() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'synthetic migration failure'; END $$")
      Sql.update(c, "CREATE TRIGGER reject_test_migration BEFORE INSERT ON schema_migrations FOR EACH ROW WHEN (NEW.version = '0004-scala-current') EXECUTE FUNCTION reject_test_migration()")
    }
    _ <- (for {
      failure <- Migrations.initialize(db, Activity).attempt
      _ = assert(failure.left.toOption.exists(_.isInstanceOf[JdbcFailure]))
      state <- db.transaction { c =>
        (Sql.rows(c, "SELECT version FROM schema_migrations ORDER BY version")(_.getString(1)),
          Sql.rows(c, "SELECT to_regclass('haystack_contract_cutovers') IS NULL")(_.getBoolean(1)).head)
      }
      _ = assertEquals(state._1, Vector("0001-initial", "0002-search", "0003-tags")); _ = assert(state._2)
    } yield ()).guarantee(db.transaction { c => Sql.update(c, "DROP TRIGGER reject_test_migration ON schema_migrations"); Sql.update(c, "DROP FUNCTION reject_test_migration()"); () })
    _ <- Migrations.initialize(db, Activity)
    _ <- Migrations.initialize(db, Activity)
    cutovers <- db.transaction(c => Sql.rows(c, "SELECT contract FROM haystack_contract_cutovers ORDER BY contract")(_.getString(1)))
    _ = assertEquals(cutovers, Vector("haystack.api/1.0.0", "haystack.replay/node-retired"))
  } yield () }) }

  test("coordinated current-contract cutover preserves all acknowledged documents, authors, history and links") {
    val original = doc("original", "{\"n\":9007199254740993,\"decimal\":0.10}")
    val latest = doc("latest", "{\"unicode\":\"café 🐎\",\"decimal\":1.00e2}").replace("\"links\":[]", "\"links\":[[\"origin\",\"else:missing\"]]")
    run(emptyDatabase.use { db => for {
      _ <- legacy(db)
      _ <- db.transaction { c =>
        Sql.update(c, "INSERT INTO items(project_id,item_id,revision,document,document_text,created_at,created_by,modified_at,modified_by) VALUES('p','legacy',2,?::jsonb,?,?,?,?,'bot')", latest, latest, Now, "alice", Later)
        Sql.update(c, "INSERT INTO item_revisions(project_id,item_id,revision,document,document_text,modified_at,modified_by,token_id) VALUES('p','legacy',1,?::jsonb,?,?,'alice','old-human-token')", original, original, Now)
        Sql.update(c, "INSERT INTO item_revisions(project_id,item_id,revision,document,document_text,modified_at,modified_by,token_id) VALUES('p','legacy',2,?::jsonb,?,?,'bot','old-agent-token')", latest, latest, Later)
        Sql.update(c, "INSERT INTO item_links VALUES('p','legacy',0,'origin','else','missing')")
        Sql.update(c, "INSERT INTO item_search VALUES('p','legacy',ARRAY['legacy'],ARRAY['legacy text'])")
      }
      before <- snapshot(db)
      _ <- Migrations.initialize(db, Activity)
      after <- snapshot(db); _ = assertEquals(after, before)
      repo = new PostgresItemRepository(db)
      current <- repo.current(ItemKey("p", "legacy")); old <- repo.revision(ItemKey("p", "legacy"), 1L); history <- repo.history(ItemKey("p", "legacy"))
      _ = assertEquals(current.get.documentCanonical, latest); _ = assertEquals(old.get.documentCanonical, original)
      _ = assertEquals(current.get.metadata, ItemMetadata(Now, "alice", Later, "bot"))
      _ = assertEquals(history.map(h => (h.revision, h.modifiedBy, h.tokenId)), Vector((2L, "bot", "old-agent-token"), (1L, "alice", "old-human-token")))
      fresh <- repo.commit(op(key = "p:legacy", revision = 2L, document = doc("new-current-format")), Alice, Later.plusSeconds(1))
      _ = assertEquals(fresh.revision, 3L)
      preserved <- repo.revision(ItemKey("p", "legacy"), 2L); _ = assertEquals(preserved.get.documentCanonical, latest)
    } yield () })
  }

  test("0007 refuses a leftover Node-era replay row: startup fails and changes nothing; once the row is gone no insert may omit or misstate the format") {
    val throughSix = throughFive :+ "0006-tag-completion"
    val nodeId = requestId()
    def formatDefault(db: JdbcDatabase): IO[Boolean] = db.transaction(c => Sql.rows(c,
      "SELECT column_default IS NOT NULL FROM information_schema.columns WHERE table_name='write_requests' AND column_name='digest_format'")(_.getBoolean(1)).head)
    def refused(db: JdbcDatabase, insert: String): IO[Unit] = db.transaction(c => Sql.update(c, insert, requestId())).attempt
      .map(result => assert(result.left.toOption.exists(_.isInstanceOf[JdbcFailure]), result))
    run(emptyDatabase.use { db => for {
      _ <- legacy(db, throughSix)
      _ <- db.transaction(c => Sql.update(c, "INSERT INTO write_requests(principal_user,token_id,request_id,digest_format,digest,outcome,created_at) VALUES(?,?,?::uuid,'haystack-op-v1',?,?::jsonb,?)", Alice.userId, Alice.tokenId, nodeId, "f" * 64, "{\"kind\":\"committed\",\"revision\":1}", Now))
      before <- snapshot(db)
      failure <- Migrations.initialize(db, Activity).attempt
      refusal = failure.left.toOption.collect { case refused: MigrationRefused => refused }.getOrElse(fail("expected MigrationRefused, got " + failure))
      _ = assertEquals(refusal.version, "0007-node-replay-retired"); _ = assert(refusal.getMessage.contains("count 1)"), refusal.getMessage)
      versions <- db.transaction(c => Sql.rows(c, "SELECT version FROM schema_migrations ORDER BY version")(_.getString(1)))
      _ = assertEquals(versions, throughSix)
      kept <- formatDefault(db); _ = assert(kept)
      after <- snapshot(db); _ = assertEquals(after, before)
      _ <- db.transaction(c => Sql.update(c, "DELETE FROM write_requests WHERE request_id=?::uuid", nodeId))
      _ <- Migrations.initialize(db, Activity)
      dropped <- formatDefault(db); _ = assert(!dropped)
      _ <- db.transaction(c => Sql.update(c, "INSERT INTO write_requests(principal_user,token_id,request_id,digest_format,digest,outcome) VALUES('alice','t1',?::uuid,'haystack-op-scala-v1','f','{}')", requestId()))
      _ <- refused(db, "INSERT INTO write_requests(principal_user,token_id,request_id,digest,outcome) VALUES('alice','t1',?::uuid,'f','{}')")
      _ <- refused(db, "INSERT INTO write_requests(principal_user,token_id,request_id,digest_format,digest,outcome) VALUES('alice','t1',?::uuid,'haystack-op-v1','f','{}')")
    } yield () })
  }
}
