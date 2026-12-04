package ponygirls.auth.clickhouse

import cats.effect.unsafe.implicits.global
import java.time.{Clock, Instant, ZoneOffset}
import ponygirls.auth.{AccountFailure, AccountRepository, AccountScopes, IndexingChoice, IndexingPolicy, IndexingPreference, IndexingService, Secrets, StoredSession, StoredToken, StoredUser}
import ponygirls.clickhouse.{ClickHouseEngine, Columns, Engines, KeyRange, Row, SnapshotQuery, SnapshotTable, WriteView}
import scala.concurrent.duration.*
import scala.util.Try

/** What the ClickHouse account storage adds to the contracts it shares with the other stores: the rows it writes and
  * the name space they are in, the texts it keeps and those it refuses beyond PostgreSQL, the end of a unit in which the
  * store refused a call, its layout, set reads beyond one statement, a caller's unit that holds the accounts and rows
  * of its own, the preferences as another adapter's statement reads them, and the clock. */
final class ClickHouseAccountRowsSuite extends munit.FunSuite {
  import Synthetic.{declared, head, state, users, verified}

  private val At = Instant.parse("2001-02-03T04:05:06.789012Z")
  private val clock = Clock.fixed(At, ZoneOffset.UTC)
  /** The check of the synthetic password, and the hash it is made against, before the first unit of work of a case:
    * nothing is derived while a unit is open (owner decision Q266), and a sign-in of these cases is one unit, the one
    * that decides. */
  override def beforeAll(): Unit = {
    super.beforeAll()
    verified
    ()
  }
  private def accounts(view: WriteView): (UnitRows, AccountRepository) = {
    val rows = new UnitRows(view, Some(view))
    (rows, new AccountRows(rows))
  }
  /** A fault of the store: an exception that is no refusal of the account logic. */
  private def fault(what: String)(body: => Any): Throwable = {
    val failure = Try(body).failed.toOption.getOrElse(fail(s"the store accepted $what"))
    assert(!failure.isInstanceOf[AccountFailure], s"$what is a fault of the store, not a refusal of the account logic: $failure")
    failure
  }

  test("a session and a token are rows of the account kinds under the documented keys, each unit one block; neither secret is stored; they leave with their entries") {
    TestStores.engine { (db, engine) =>
      val storage = TestStores.storage(engine, clock)
      storage.transaction(_.installDeclared(declared, users)).unsafeRunSync()
      val session = storage.transaction(_.loginReplacing(users, "alice", Synthetic.Secret, verified, None)).unsafeRunSync().session
      val issued = storage.transaction(_.issue(users, session.credential, "Synthetic client")).unsafeRunSync()
      val (owner, digest, token) = (Secrets.digest("alice"), session.credential.digest, Secrets.digest(issued.secret))
      val base = Vector("account.layout" -> "version", "account.user" -> "alice", "account.user" -> "bob")
      val sessionRows = Vector("account.session" -> digest, "account.session-id" -> session.credential.tokenId, "account.session-owner" -> s"$owner/$digest")
      val tokenRows = Vector("account.token" -> token, "account.token-id" -> issued.token.id, "account.token-owner" -> s"$owner/${issued.token.id}")
      assertEquals(state(db).map((kind, key, _) => kind -> key), (base ++ sessionRows ++ tokenRows).sorted)
      assertEquals(state(db).collect { case ("account.session-id", _, body) => body } ++ state(db).collect { case ("account.token-id", _, body) => body }, Vector(digest, token))
      assertEquals(db.rows("SELECT seq, uniqExact(_block_number) AS blocks, countIf(kind != 'commit' AND NOT startsWith(kind, 'account.')) AS foreign FROM control GROUP BY seq ORDER BY seq")
        .map(row => (row.whole("seq"), row.whole("blocks"), row.whole("foreign"))), (1L to 4L).toVector.map(slot => (slot, 1L, 0L)))
      // The secrets are canonical base64url: fit for a literal.
      Vector(session.secret, issued.secret).foreach { secret =>
        assertEquals(db.rows(s"SELECT count() AS rows FROM control WHERE position(body, '$secret') > 0 OR position(key, '$secret') > 0").head.whole("rows"), 0L)
      }
      storage.transaction(_.revoke(users, session.credential, issued.token.id)).unsafeRunSync()
      assertEquals(state(db).collect { case (kind, _, body) if kind == "account.token" || kind == "account.token-owner" => body.contains("\"revoked\":true") }, Vector(true, true))
      storage.transaction(_.logout(users, session.secret)).unsafeRunSync()
      assertEquals(state(db).map((kind, key, _) => kind -> key), (base ++ tokenRows).sorted)
    }
  }

  test("ids, owners and names are kept as written, whatever text the tables would hold: read back by key, by owner and in whole") {
    val texts = Vector("plain", "a b", " leading", "trailing ", "tab\there", "line\nbreak", "return\rhere", "quote'\"`", "back\\slash\\\\n", "percent%41%00",
      "plus+and&equals=?#", "slash/and//more", "curly{braces}[]", "semi;colon,comma", "\u0001control\u007f", "A", "a", "\u00e9", "e\u0301", "\uffff", "\ud83d\ude00", "x" * 300)
    val identity = Secrets.digest("synthetic identity")
    val fingerprints = texts.map(text => StoredUser(text, identity, enabled = text.length % 2 == 0))
    val sessions = texts.zipWithIndex.map((text, index) => StoredSession(s"session-$text", text, Secrets.digest(s"session $index"), identity, None))
    val tokens = texts.zipWithIndex.map((text, index) => StoredToken(s"issued-$text", text, Secrets.digest(s"token $index"), s"name $text", At.plusSeconds(index.toLong), revoked = index % 3 == 0, scopes = AccountScopes.Api, managed = false))
    def read(repository: AccountRepository) = (repository.allUsers.sortBy(_.id), texts.map(repository.user), repository.sessions.sortBy(_.digest),
      texts.map(repository.ownerSessions), sessions.map(row => repository.session(row.digest)), repository.allTokens.sortBy(_.digest), texts.map(repository.tokens),
      tokens.map(row => (repository.token(row.id), repository.tokenByDigest(row.digest))))
    val expected = (fingerprints.sortBy(_.id), fingerprints.map(Some(_)), sessions.sortBy(_.digest), sessions.map(Vector(_)), sessions.map(Some(_)),
      tokens.sortBy(_.digest), tokens.map(Vector(_)), tokens.map(row => (Some(row), Some(row))))
    TestStores.engine { (_, engine) =>
      val own = engine.write { view =>
        val (rows, repository) = accounts(view)
        fingerprints.foreach(repository.putUser)
        sessions.foreach(repository.insertSession)
        tokens.foreach(repository.insertToken)
        rows.verify()
        read(repository)
      }.unsafeRunSync()
      assertEquals(own, expected, "the unit's own reads")
      assertEquals(engine.read(view => read(new AccountRows(new UnitRows(view, None)))).unsafeRunSync(), expected, "a later unit's reads")
    }
  }

  test("refused here where PostgreSQL stores it: text that UTF-8 cannot encode, to store and to look up, and an empty id to store; an empty id is found nowhere") {
    val lone = "ali\ud800ce"
    val digest = Secrets.digest("synthetic row")
    val session = StoredSession("session-synthetic", "alice", digest, digest, None)
    val token = StoredToken("issued-synthetic", "alice", digest, "Synthetic client", At, false, AccountScopes.Api, false)
    Vector[(String, AccountRepository => Any)](
      "an owner that UTF-8 cannot encode, of a session" -> (_.insertSession(session.copy(owner = lone))),
      "an id that UTF-8 cannot encode, of a session" -> (_.insertSession(session.copy(id = lone))),
      "a name that UTF-8 cannot encode, of a token" -> (_.insertToken(token.copy(name = lone))),
      "an id that UTF-8 cannot encode, of a fingerprint" -> (_.putUser(StoredUser(lone, digest, true))),
      "an id that UTF-8 cannot encode, to look up" -> (_.user(lone)),
      "an owner that UTF-8 cannot encode, to list sessions of" -> (_.ownerSessions(lone)),
      "an owner that UTF-8 cannot encode, to list tokens of" -> (_.tokens(lone)),
      "an owner that UTF-8 cannot encode, to lock" -> (_.lockOwner(lone)),
      "an empty id of a fingerprint" -> (_.putUser(StoredUser("", digest, true))),
      "an empty id of a session" -> (_.insertSession(session.copy(id = ""))),
      "an empty id of a token" -> (_.insertToken(token.copy(id = "")))
    ).foreach { (refusal, call) =>
      TestStores.engine { (db, engine) =>
        // The work swallows the fault and returns: the unit must still not commit.
        val ended = engine.write { view =>
          val (rows, repository) = accounts(view)
          fault(refusal)(call(repository))
          rows.verify()
        }.attempt.unsafeRunSync()
        assert(ended.left.exists(!_.isInstanceOf[AccountFailure]), s"$refusal did not end the unit: $ended")
        assertEquals((head(db), state(db)), (0L, Vector.empty), refusal)
      }
    }
    TestStores.engine { (_, engine) =>
      val absent = engine.write { view =>
        val (rows, repository) = accounts(view)
        repository.insertSession(session)
        repository.insertToken(token)
        repository.deleteToken("")
        repository.revokeToken("")
        rows.verify()
        (repository.user(""), repository.token(""), repository.ownerSessions(""), repository.tokens(""))
      }.unsafeRunSync()
      assertEquals(absent, (None, None, Vector.empty, Vector.empty))
    }
  }

  test("a unit in which the store refused a call commits nothing, whatever its work makes of the refusal; every later call of the store in it fails") {
    TestStores.engine { (db, engine) =>
      val storage = TestStores.storage(engine, clock)
      storage.transaction(_.installDeclared(declared, users)).unsafeRunSync()
      val session = storage.transaction(_.loginReplacing(users, "alice", Synthetic.Secret, verified, None)).unsafeRunSync().session
      val before = (head(db), state(db))
      var later = Option.empty[Throwable]
      val ended = storage.transaction { store =>
        store.issue(users, session.credential, "written before the refusal")
        // U+0000 in a lookup: PostgreSQL fails the statement and with it the transaction.
        fault("U+0000 in an owner to list tokens of")(store.tokens("ali\u0000ce"))
        later = Try(store.tokens("alice")).failed.toOption
        "the work returned"
      }.attempt.unsafeRunSync()
      assert(ended.left.exists(_.getMessage.contains("text with U+0000")), s"the unit ended $ended")
      assert(later.exists(_.getMessage.contains("an earlier call of the unit of work failed")), s"a call after the refusal: $later")
      assertEquals((head(db), state(db)), before)
      // The same over a view the caller supplies: the caller's unit ends with the refusal.
      val composed = engine.write { view =>
        view.put(Row("consumer.note", "a", "written beside the accounts", Columns.empty))
        ClickHouseAccounts.writing(view, clock, fingerprints => fingerprints) { store =>
          Try(store.tokens("ali\u0000ce"))
          ()
        }
      }.attempt.unsafeRunSync()
      assert(composed.left.exists(_.getMessage.contains("text with U+0000")), s"the caller's unit ended $composed")
      assertEquals((head(db), state(db), db.rows("SELECT count() AS rows FROM control WHERE kind = 'consumer.note'").head.whole("rows")), (before._1, before._2, 0L))
      // A unit that only reads raises the refusal too, instead of an answer made after it.
      val read = storage.read { store => Try(store.tokens("ali\u0000ce")); "an answer after a failed read" }.attempt.unsafeRunSync()
      assert(read.left.exists(_.getMessage.contains("text with U+0000")), s"the reading unit ended $read")
    }
  }

  // Real time against the server's clock: the engine's collection pass removes what is older than its horizon, which
  // is four seconds for this case's engine.
  test("a collection pass in the middle of the accounts' work: the account rows are what they were, the versions and the deletes that no unit can read are gone, and the accounts go on") {
    TestStores.database { db =>
      val (engine, release) = ClickHouseEngine.resource(Engines.collecting(db, 2.seconds, 4.seconds, 4.seconds)).evalTap(_.createTables(Nil)).allocated.unsafeRunSync()
      try {
        val storage = TestStores.storage(engine, clock)
        storage.transaction(_.installDeclared(declared, users)).unsafeRunSync()
        val ended = storage.transaction(_.loginReplacing(users, "alice", Synthetic.Secret, verified, None)).unsafeRunSync().session
        val issued = storage.transaction(_.issue(users, ended.credential, "Synthetic client")).unsafeRunSync()
        storage.transaction(_.revoke(users, ended.credential, issued.token.id)).unsafeRunSync()
        storage.transaction(_.logout(users, ended.secret)).unsafeRunSync()
        val session = storage.transaction(_.loginReplacing(users, "alice", Synthetic.Secret, verified, None)).unsafeRunSync().session
        def versions: Long = db.rows("SELECT count() AS rows FROM control WHERE startsWith(kind, 'account.')").head.whole("rows")
        val (before, written, last) = (state(db), versions, head(db))
        assert(written > before.size + 4, "the work left versions that are superseded and deletes")
        Thread.sleep(4500)
        val done = engine.collect(Nil).unsafeRunSync()
        assertEquals((done.floorBefore, done.floorAfter, done.headers, done.ended, done.unfinished), (0L, last, last - 1, Nil, Nil))
        assertEquals(state(db), before)
        // One version of each row is left: the revoked token's earlier versions and the ended session's rows are gone.
        assertEquals((versions, written - versions), (before.size.toLong, done.superseded.values.sum + done.tombstones.values.sum))
        assert(done.tombstones.getOrElse("account.session", 0L) == 1 && done.superseded.getOrElse("account.token", 0L) >= 1, done.line)
        // The accounts go on over the collected store: the session of before the pass issues a token and ends.
        val later = storage.transaction(_.issue(users, session.credential, "Later client")).unsafeRunSync()
        storage.transaction(_.logout(users, session.secret)).unsafeRunSync()
        assertEquals(state(db).map(_._1).distinct, Vector("account.layout", "account.token", "account.token-id", "account.token-owner", "account.user"))
        assertEquals(state(db).count(_._1 == "account.token"), 2)
        assert(later.token.id != issued.token.id)
      } finally release.unsafeRunSync()
    }
  }

  test("the layout of the account kinds is recorded once; a store of another layout is refused as config and left as it is") {
    TestStores.engine { (db, engine) =>
      val storage = new ClickHouseAccountStorage(engine, clock, (_, fingerprints) => fingerprints)
      assertEquals((head(db), state(db)), (0L, Vector.empty))
      storage.initialize.unsafeRunSync()
      val recorded = Vector(("account.layout", "version", ClickHouseAccounts.LayoutVersion.toString))
      assertEquals((head(db), state(db)), (1L, recorded))
      storage.initialize.unsafeRunSync()
      assertEquals((head(db), state(db)), (1L, recorded), "recording it again takes no slot")
      engine.write(_.put(Row("account.layout", "version", (ClickHouseAccounts.LayoutVersion + 1).toString, Columns.empty))).unsafeRunSync()
      assertEquals(intercept[AccountFailure](storage.initialize.unsafeRunSync()).code, "config")
      assertEquals((head(db), state(db)), (2L, Vector(("account.layout", "version", (ClickHouseAccounts.LayoutVersion + 1).toString))))
    }
  }

  test("a set read longer than one statement's page is whole, of the unit's own writes and of what is committed") {
    val identity = Secrets.digest("synthetic identity")
    val fingerprints = (1 to 2 * UnitRows.Page + 500).toVector.map(number => StoredUser(f"user-$number%05d", identity, true))
    TestStores.engine { (_, engine) =>
      val own = engine.write { view =>
        val (rows, repository) = accounts(view)
        fingerprints.foreach(repository.putUser)
        rows.verify()
        repository.allUsers
      }.unsafeRunSync()
      assertEquals(own, fingerprints)
      assertEquals(engine.read(view => new AccountRows(new UnitRows(view, None)).allUsers).unsafeRunSync(), fingerprints)
    }
  }

  test("a caller's unit holds the accounts and rows of its own: both are committed together, in one block, or neither") {
    TestStores.engine { (db, engine) =>
      def unit(fail: Boolean) = engine.write { view =>
        ClickHouseAccounts.initialize(view)
        view.put(Row("consumer.item", "a", "the caller's own row", Columns.empty))
        val session = ClickHouseAccounts.writing(view, clock, fingerprints => fingerprints) { store =>
          store.installDeclared(declared, users)
          store.loginReplacing(users, "alice", Synthetic.Secret, verified, None).session
        }
        if (fail) throw new IllegalStateException("the caller's work failed after the accounts' part")
        (session, ClickHouseAccounts.reading(view, clock)(_.browser(users, session.secret)))
      }
      assert(unit(fail = true).attempt.unsafeRunSync().isLeft)
      assertEquals((head(db), db.rows("SELECT count() AS rows FROM control").head.whole("rows")), (0L, 0L))
      val (session, own) = unit(fail = false).unsafeRunSync()
      assertEquals(own, Some(session.credential), "the caller reads the accounts' writes of its unit")
      assertEquals(db.rows("SELECT uniqExact(seq) AS slots, uniqExact(_block_number) AS blocks, countIf(kind = 'consumer.item') AS own, countIf(startsWith(kind, 'account.')) AS accounts FROM control")
        .map(row => (row.whole("slots"), row.whole("blocks"), row.whole("own"), row.whole("accounts"))), Vector((1L, 1L, 1L, 6L)))
      assertEquals(engine.read(view => (view.range(KeyRange("consumer.item", "", None, 10, reverse = false)).map(_.body),
        ClickHouseAccounts.reading(view, clock)(_.browser(users, session.secret)))).unsafeRunSync(), (Vector("the caller's own row"), Some(session.credential)))
    }
  }

  test("an indexing preference is one row for each service and owner, with what a statement of another adapter filters by; a unit of any kind reads it") {
    val policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
    val owners = Vector("alice", "bob", "A\u0000\u00e9", "carol")
    TestStores.engine { (db, engine) =>
      val storage = TestStores.storage(engine, clock)
      storage.transaction { store =>
        val (haystack, manure) = (store.indexing(IndexingService.Haystack, policy), store.indexing(IndexingService.Manure, policy))
        haystack.setChoice("alice", IndexingChoice.Disable)
        haystack.setOverride("alice", IndexingChoice.Enable)
        haystack.setOverride("bob", IndexingChoice.Disable)
        haystack.setChoice("A\u0000\u00e9", IndexingChoice.Disable)
        manure.setChoice("alice", IndexingChoice.Disable)
      }.unsafeRunSync()
      val expected = Vector(IndexingPreference(IndexingChoice.Disable, IndexingChoice.Enable, 2), IndexingPreference(IndexingChoice.Inherit, IndexingChoice.Disable, 1),
        IndexingPreference(IndexingChoice.Disable, IndexingChoice.Inherit, 1), IndexingPreference.inherited)
      assertEquals(engine.read(view => owners.map(ClickHouseAccounts.preference(view, IndexingService.Haystack, _))).unsafeRunSync(), expected)
      assertEquals(storage.transaction(store => owners.map(store.indexing(IndexingService.Haystack, policy).get)).unsafeRunSync(), expected)
      assertEquals(intercept[AccountFailure](engine.read(ClickHouseAccounts.preference(_, IndexingService.Haystack, "owner\ud800")).unsafeRunSync()).code, "invalid")
      assertEquals(db.rows("SELECT key, s1, s2, n1 FROM control WHERE kind = 'account.indexing-preference' AND seq = (SELECT max(seq) FROM control) ORDER BY key")
        .map(row => (row.text("key"), row.text("s1"), row.text("s2"), row.whole("n1"))).sortBy(_._1), Vector(
          (s"haystack/${Secrets.digest("A\u0000\u00e9")}", "disabled", "inherit", 1L), (s"haystack/${Secrets.digest("alice")}", "disabled", "enabled", 2L),
          (s"haystack/${Secrets.digest("bob")}", "inherit", "disabled", 1L), (s"manure/${Secrets.digest("alice")}", "disabled", "inherit", 1L)).sortBy(_._1))
    }
  }

  // What an index that is bound to the preferences reads in a statement of its own (`IndexingPreferenceLayout`):
  // PostgreSQL's counterpart is the case on `allowsAllSql` and `epochSql`.
  Vector(true, false).foreach { default =>
    test(s"the published expressions over the preference rows, evaluated by ClickHouse at a snapshot, answer what IndexingPreferences answers: every choice and override, indexing ${if (default) "enabled" else "disabled"} by default") {
      val policy = IndexingPolicy(defaultEnabled = default, allowOptIn = true, allowOptOut = true)
      val choices = IndexingChoice.values.toVector
      val accounts = for { choice <- choices; overridden <- choices } yield (s"account/${choice.ordinal} ${overridden.ordinal}", choice, overridden)
      val (service, other) = (IndexingService.Haystack, IndexingService.Manure)
      TestStores.engine { (_, engine) =>
        val storage = TestStores.storage(engine, clock)
        val answered = storage.transaction { store =>
          val preferences = store.indexing(service, policy)
          accounts.foreach { (owner, choice, overridden) =>
            // Through both explicit choices first: every account has a row, also the one that inherits twice, and the
            // epochs differ from account to account.
            preferences.setChoice(owner, IndexingChoice.Disable)
            preferences.setChoice(owner, IndexingChoice.Enable)
            preferences.setChoice(owner, choice)
            preferences.setOverride(owner, overridden)
          }
          // Another service's preference of the same account is another row, under another prefix.
          store.indexing(other, policy).setOverride(accounts.head._1, IndexingChoice.Disable)
          accounts.map((owner, _, _) => owner -> preferences.get(owner)).toMap
        }.unsafeRunSync()
        val statement = SnapshotQuery(
          s"SELECT key, ifNull(${IndexingPreferenceLayout.Enabled}, 2) AS enabled, ${IndexingPreferenceLayout.Epoch} AS epoch FROM preferences",
          List(SnapshotTable("preferences", IndexingPreferenceLayout.Kind, IndexingPreferenceLayout.prefix(service))), Nil)
        val evaluated = engine.read(_.select(statement)(row => row.text("key") -> (row.whole("enabled"), row.whole("epoch")))).unsafeRunSync().toMap
        assertEquals(evaluated.keySet, accounts.map((owner, _, _) => IndexingPreferenceLayout.prefix(service) + IndexingPreferenceLayout.key(owner)).toSet)
        accounts.foreach { (owner, choice, overridden) =>
          val (enabled, epoch) = evaluated(IndexingPreferenceLayout.prefix(service) + IndexingPreferenceLayout.key(owner))
          val preference = answered(owner)
          assertEquals((preference.choice, preference.overrideChoice), (choice, overridden))
          // 2 stands for NULL: the service's default decides, exactly when neither chose.
          assertEquals(enabled == 2, choice == IndexingChoice.Inherit && overridden == IndexingChoice.Inherit, owner)
          assertEquals((if (enabled == 2) default else enabled == 1, epoch), (preference.enabled(policy), preference.epoch), owner)
        }
        // An account that never changed anything has no row: the default, and epoch 0.
        assertEquals(engine.read(ClickHouseAccounts.preference(_, service, "an account without a row")).unsafeRunSync(), IndexingPreference.inherited)
        assertEquals(accounts.map((owner, _, _) => answered(owner).epoch).distinct.size > 1, true, "the epochs of the accounts do not differ")
      }
    }
  }

  test("the creation time of an issued token is the storage's clock, not the server's") {
    TestStores.storage(clock) { storage =>
      storage.transaction(_.installDeclared(declared, users)).unsafeRunSync()
      val session = storage.transaction(_.loginReplacing(users, "alice", Synthetic.Secret, verified, None)).unsafeRunSync().session
      val issued = storage.transaction(_.issue(users, session.credential, "Synthetic client")).unsafeRunSync()
      assertEquals(issued.token.createdAt, Some(At.toString))
      assertEquals(storage.read(_.tokens("alice")).unsafeRunSync().map(_.createdAt), Vector(Some(At.toString)))
    }
  }

  // ---- layout 2: a session's end, a token's scopes and whether configuration manages it ----

  private def json(body: String): io.circe.JsonObject = io.circe.parser.parse(body).toOption.flatMap(_.asObject).getOrElse(fail("a body that is no JSON object"))
  private val Digest = Secrets.digest("synthetic row of a layout")
  private val Ending = StoredSession("session-ending", "alice", Digest, Digest, Some(At))
  private val Scoped = StoredToken("issued-scoped", "alice", Digest, "Scoped", At, false, Vector("write", "read"), true)

  test("layout 2 is the layout recorded, and its bodies hold every value of a row: a session's with its end or null, a token's with its scopes in their order and whether configuration manages it, the same under each of the row's three keys") {
    assertEquals(ClickHouseAccounts.LayoutVersion, 2)
    TestStores.engine { (db, engine) =>
      val storage = TestStores.storage(engine, clock)
      storage.transaction(_.installDeclared(declared, users)).unsafeRunSync()
      val session = storage.transaction(_.loginReplacing(users, "alice", Synthetic.Secret, verified, None)).unsafeRunSync().session
      val issued = storage.transaction(_.issue(users, session.credential, "Synthetic client")).unsafeRunSync()
      engine.write { view =>
        val (rows, repository) = accounts(view)
        repository.insertSession(Ending)
        repository.insertToken(Scoped)
        rows.verify()
      }.unsafeRunSync()
      def bodies(kinds: String*): Vector[(String, io.circe.JsonObject)] = state(db).collect { case (kind, key, body) if kinds.contains(kind) => key -> json(body) }
      assertEquals(state(db).collectFirst { case ("account.layout", "version", body) => body }, Some("2"))
      val sessions = bodies("account.session", "account.session-owner")
      assertEquals(sessions.map(_._2.keys.toVector).distinct, Vector(Vector("id", "owner", "digest", "passwordIdentity", "expires")))
      assertEquals(sessions.map((_, body) => body("id").flatMap(_.asString).getOrElse("") -> body("expires").map(_.noSpaces).getOrElse("absent")).toSet,
        Set(session.credential.tokenId -> "null", "session-ending" -> s"\"$At\""))
      val tokens = bodies("account.token", "account.token-owner")
      assertEquals(tokens.map(_._2.keys.toVector).distinct, Vector(Vector("id", "owner", "digest", "name", "createdAt", "revoked", "scopes", "managed")))
      assertEquals(tokens.map((_, body) => (body("id").flatMap(_.asString).getOrElse(""), body("scopes").map(_.noSpaces).getOrElse("absent"), body("managed").map(_.noSpaces).getOrElse("absent"))).toSet,
        Set((issued.token.id, "[\"api\"]", "false"), ("issued-scoped", "[\"write\",\"read\"]", "true")))
      assertEquals((sessions.size, tokens.size), (4, 4))
    }
  }

  test("the bodies are read strictly: a body without its end, its scopes or its managed flag, as layout 1 wrote it, or with one of them of another type, is a fault of the read and never a row with a default") {
    val (session, token) = (json(AccountCodecs.encode(Ending)), json(AccountCodecs.encode(Scoped)))
    assertEquals((AccountCodecs.session("account.session", session.toJson.noSpaces), AccountCodecs.token("account.token", token.toJson.noSpaces)), (Ending, Scoped))
    assertEquals(AccountCodecs.session("account.session", session.add("expires", io.circe.Json.Null).toJson.noSpaces), Ending.copy(expiresAt = None))
    import io.circe.Json
    val unreadable = Vector[(String, () => Any)](
      "a session without its end" -> (() => AccountCodecs.session("account.session", session.remove("expires").toJson.noSpaces)),
      "a session whose end is a number" -> (() => AccountCodecs.session("account.session", session.add("expires", Json.fromLong(981173106L)).toJson.noSpaces)),
      "a session whose end is no instant" -> (() => AccountCodecs.session("account.session", session.add("expires", Json.fromString("never")).toJson.noSpaces)),
      "a token without its scopes" -> (() => AccountCodecs.token("account.token", token.remove("scopes").toJson.noSpaces)),
      "a token without its managed flag" -> (() => AccountCodecs.token("account.token", token.remove("managed").toJson.noSpaces)),
      "a token with neither" -> (() => AccountCodecs.token("account.token", token.remove("scopes").remove("managed").toJson.noSpaces)),
      "a token whose scopes are null" -> (() => AccountCodecs.token("account.token", token.add("scopes", Json.Null).toJson.noSpaces)),
      "a token whose scopes are one text" -> (() => AccountCodecs.token("account.token", token.add("scopes", Json.fromString("api")).toJson.noSpaces)),
      "a token with a scope that is null" -> (() => AccountCodecs.token("account.token", token.add("scopes", Json.arr(Json.fromString("read"), Json.Null)).toJson.noSpaces)),
      "a token whose managed flag is null" -> (() => AccountCodecs.token("account.token", token.add("managed", Json.Null).toJson.noSpaces)),
      "a token whose managed flag is a text" -> (() => AccountCodecs.token("account.token", token.add("managed", Json.fromString("false")).toJson.noSpaces)))
    unreadable.foreach { (what, read) =>
      val failure = fault(what)(read())
      assert(failure.getMessage.contains("an unreadable row of account."), s"$what: $failure")
      assert(!failure.getMessage.contains(Digest), "the failure carries the body")
    }
  }

  test("a store of layout 1 is refused when it is opened, as config, and left as it is; it gives no export, and its bodies are a fault of every read that meets them") {
    TestStores.engine { (db, engine) =>
      val owner = Secrets.digest("alice")
      // The rows as layout 1 wrote them: the layout's row, a session and a token under their three keys each.
      val sessionBody = s"""{"id":"session-old","owner":"alice","digest":"$Digest","passwordIdentity":"$Digest"}"""
      val tokenBody = s"""{"id":"issued-old","owner":"alice","digest":"$Digest","name":"Old","createdAt":"$At","revoked":false}"""
      engine.write { view =>
        Vector(Row("account.layout", "version", "1", Columns.empty), Row("account.session", Digest, sessionBody, Columns.empty), Row("account.session-id", "session-old", Digest, Columns.empty),
          Row("account.session-owner", s"$owner/$Digest", sessionBody, Columns.empty), Row("account.token", Digest, tokenBody, Columns.empty),
          Row("account.token-id", "issued-old", Digest, Columns.empty), Row("account.token-owner", s"$owner/issued-old", tokenBody, Columns.empty)).foreach(view.put)
      }.unsafeRunSync()
      val before = (head(db), state(db))
      val storage = new ClickHouseAccountStorage(engine, clock, (_, fingerprints) => fingerprints)
      assertEquals(intercept[AccountFailure](storage.initialize.unsafeRunSync()).code, "config")
      assertEquals(intercept[AccountFailure](engine.write(ClickHouseAccounts.initialize).unsafeRunSync()).code, "config")
      assertEquals(engine.read(ClickHouseAccounts.current).unsafeRunSync(), false)
      assertEquals((head(db), state(db)), before)
      // A reader that was not stopped by the layout meets bodies it does not read: each read fails, none answers a row.
      Vector[(String, AccountRepository => Any)]("the session by its digest" -> (_.session(Digest)), "the sessions" -> (_.sessions), "the owner's sessions" -> (_.ownerSessions("alice")),
        "the token by its digest" -> (_.tokenByDigest(Digest)), "the token by its id" -> (_.token("issued-old")), "the tokens" -> (_.allTokens), "the owner's tokens" -> (_.tokens("alice"))
      ).foreach { (what, read) =>
        val ended = engine.read(view => read(new AccountRows(new UnitRows(view, None)))).attempt.unsafeRunSync()
        assert(ended.left.exists(failure => !failure.isInstanceOf[AccountFailure] && failure.getMessage.contains("an unreadable row of account.")), s"$what of a layout-1 store: $ended")
      }
      assert(engine.read(view => ClickHouseAccounts.exported(view, IndexingService.Haystack).records(Some("1:"), 10)).attempt.unsafeRunSync().isLeft, "an export read a layout-1 session")
      assertEquals((head(db), state(db)), before)
    }
  }

  test("the store's clock is the stamp of the unit: a session whose end is the stamp is not live in that unit and one a millisecond later is, whatever the storage's clock says; a later unit judges by its own stamp") {
    TestStores.engine { (_, engine) =>
      // The storage's clock stands in 2001: were it asked, every end set here would be ahead.
      val storage = TestStores.storage(engine, clock)
      storage.transaction(_.installDeclared(declared, users)).unsafeRunSync()
      val identity = Secrets.digest(Synthetic.Hash)
      val secrets = Vector.fill(4)(Secrets.generate())
      val (stamp, now, seen) = engine.write { view =>
        val (rows, repository) = accounts(view)
        val now = repository.now
        Vector("at" -> now, "later" -> now.plusMillis(1), "behind" -> now.minusSeconds(3600), "ahead" -> now.plusSeconds(3600)).zip(secrets).foreach { case ((name, end), secret) =>
          repository.insertSession(StoredSession(s"session-$name", "alice", Secrets.digest(secret), identity, Some(end)))
        }
        rows.verify()
        (view.stamp, now, ClickHouseAccounts.reading(view, clock)(reads => secrets.map(reads.browser(users, _).map(_.tokenId))))
      }.unsafeRunSync()
      assertEquals(now, Instant.ofEpochMilli(stamp))
      assertEquals(seen, Vector(None, Some("session-later"), None, Some("session-ahead")))
      val later = storage.read(reads => secrets.map(reads.browser(users, _).map(_.tokenId))).unsafeRunSync()
      val again = engine.read(_.stamp).unsafeRunSync()
      assert(again >= stamp, s"the server's clock went back: $again after $stamp")
      assertEquals((later(0), later(2), later(3)), (None, None, Some("session-ahead")))
    }
  }
}
