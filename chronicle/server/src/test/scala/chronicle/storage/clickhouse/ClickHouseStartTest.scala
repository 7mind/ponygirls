package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.Scope
import java.nio.file.Files
import java.util.UUID
import ponygirls.clickhouse.{Columns, RecordingWire, Row}
import scala.collection.mutable

/** What only the ClickHouse storage has of a start and of the epochs (ClickHouseStorage; slice A0 of the design): the
  * layout it writes and refuses, what its units read and write and what they cost in statements, that a refused start
  * sends no block, what a reading answers on a store no start prepared, and two engines over one database, which wait
  * for nothing. What every store has is ArchiveLifecycleContract's and AccessEpochsContract's, whose ClickHouse legs
  * run the cases this storage has the parts for. */
final class ClickHouseStartTest extends munit.FunSuite {
  private val config = Fixtures.config()
  private def declared(of: Config): ArchiveDeclaration = ArchiveDeclaration.of(of, IndexProfileCatalog.current(of))
  private val base = declared(config)
  private def users(change: UserConfig => UserConfig): ArchiveDeclaration = declared(config.copy(users = config.users.map(change)))
  private def disabled(id: String): ArchiveDeclaration = users(user => if (user.id == id) user.copy(enabled = false) else user)
  private def started(storage: ClickHouseStorage, declaration: ArchiveDeclaration): List[String] = {
    val lines = mutable.ListBuffer.empty[String]
    storage.start(declaration, line => { lines += line; () })
    lines.toList
  }
  private val filled = List("claim order start fill rows=0")
  /** `declaration`, with `meanwhile` run where a start reads its users: inside its first phase's unit, after the
    * unit's opening read and its reads, before it puts a row. */
  private def meanwhile(declaration: ArchiveDeclaration)(work: => Unit): ArchiveDeclaration = new ArchiveDeclaration {
    def profiles: IndexProfileCatalog = declaration.profiles
    def users: List[DeclaredUser] = { work; declaration.users }
    def accountsEnabled: Boolean = declaration.accountsEnabled
    def tokens: List[ConfiguredToken] = declaration.tokens
  }
  /** The newest version of every row of Chronicle's kinds as `control` holds it, with the slot that wrote it. */
  private def state(fixture: ClickHouseFixture): Map[(String, String), (String, Long, Long)] = fixture.db.rows(
    "SELECT kind, key, argMax(body, seq) AS text, argMax(n1, seq) AS number, max(seq) AS slot, argMax(deleted, seq) AS gone FROM control WHERE kind != 'commit' GROUP BY kind, key")
    .filter(_.whole("gone") == 0).map(row => (row.text("kind"), row.text("key")) -> (row.text("text"), row.whole("number"), row.whole("slot"))).toMap
  /** The slots of the log: one for each unit that committed a block. */
  private def slots(fixture: ClickHouseFixture): Long = fixture.db.rows("SELECT count() AS slots FROM control WHERE kind = 'commit'").head.whole("slots")
  private def enabled(storage: ClickHouseStorage): Map[String, Boolean] = storage.reading(Users.all).map(user => user.id -> user.enabled).toMap
  private def epochs(storage: ClickHouseStorage): (Long, Long) = (storage.security(), storage.indexing())
  private def code(body: => Any): String = intercept[DomainError](body).code
  /** The statements `work` sent through the recorded engine, in their order. */
  private def sent(wire: RecordingWire)(work: => Unit): List[String] = { val before = wire.requests.size; work; wire.requests.drop(before).map(ClickHouseFixture.named) }
  private val tables = List("incarnation", "control", "ch_messages", "ch_raw", "ch_records", "ch_fragments", "ch_passages", "ch_spans", "ch_context", "ch_pieces", "ch_values")

  test("a start lays an empty database out in one block: the tables, the layout's row with its number, both epochs at 0, the declaration's profile and space, and the users with their logins and targets; it fills no job") { ClickHouseFixture { fixture =>
    val storage = fixture.storage()
    assertEquals(started(storage, base), filled)
    val profile = base.profiles.preferred
    val vectors = s"ch_vectors_${profile.embedding.dimensions}"
    assertEquals(fixture.db.rows("SELECT name FROM system.tables WHERE database = currentDatabase()").map(_.text("name")).toSet, (vectors :: tables).toSet)
    val rows = state(fixture)
    val users = List("a", "b", "c")
    assertEquals(rows.keySet, Set("ch.layout" -> "chronicle", "ch.epoch" -> "security", "ch.epoch" -> "indexing", "ch.space" -> profile.embedding.id, "ch.profile" -> profile.profile, "account.layout" -> "version") ++
      users.flatMap(user => List("ch.user" -> user, "ch.login" -> user, "ch.target" -> user, "account.user" -> user)))
    assertEquals(rows("ch.layout" -> "chronicle"), (ChronicleKinds.LayoutVersion.toString, ChronicleKinds.LayoutVersion.toLong, 1L))
    assertEquals(List("security", "indexing").map(key => rows("ch.epoch" -> key)), List(("", 0L, 1L), ("", 0L, 1L)))
    assertEquals(users.map(user => rows("ch.login" -> user)._1), users)
    assertEquals(users.map(user => rows("ch.target" -> user)._2), List(0L, 0L, 0L))
    assertEquals(fixture.db.rows("SELECT seq, count() AS rows, uniqExact(_block_number) AS blocks FROM control GROUP BY seq").map(row => (row.whole("seq"), row.whole("rows"), row.whole("blocks"))),
      Vector((1L, 19L, 1L)), "the header and eighteen rows, one block")
    assertEquals(epochs(storage), (0L, 0L))
    assertEquals(enabled(storage), users.map(_ -> true).toMap)
    assertEquals(storage.reading(view => view.range(TargetRow.kind.page()(None, 10)).map(TargetRow.value)).toMap, users.map(_ -> OwnerTarget(profile.profile, 0L)).toMap)
  }}

  test("invitation readback keeps a fractional microsecond-precision expiry") { ClickHouseFixture { fixture =>
    val storage = fixture.storage()
    started(storage, base)
    val (group, invite) = (UUID.randomUUID(), UUID.randomUUID())
    val stamp = storage.reading(_.stamp)
    val expires = java.time.Instant.ofEpochMilli(stamp).plusSeconds(60L).plusNanos(123000L)
    val micros = Math.addExact(Math.multiplyExact(expires.getEpochSecond, 1000000L), expires.getNano / 1000L)
    val (i, byUser, byGroup) = (ChronicleKinds.Invite, ChronicleKinds.InviteByUser, ChronicleKinds.InviteByGroup)
    storage.writing { view =>
      view.put(Sharing.groupRow(group, "a", "shared"))
      view.put(Row(i.name, i.key(invite), io.circe.Json.obj("group" -> io.circe.Json.fromString(group.toString),
        "target" -> io.circe.Json.fromString("b"), "until" -> io.circe.Json.fromLong(micros), "accepted" -> io.circe.Json.False).noSpaces,
        Columns.empty.copy(t1 = micros)))
      view.put(Row(byUser.name, byUser.key("b", invite), "", Columns.empty))
      view.put(Row(byGroup.name, byGroup.key(group, invite), "", Columns.empty))
    }
    assertEquals(storage.mutations.groups("b").invitations.map(value => java.time.Instant.parse(value.expiresAt)), List(expires))
  }}

  test("a committed layout with an unknown outcome does not prove a serving handle") { ClickHouseFixture { fixture =>
    import cats.effect.IO
    import cats.effect.unsafe.implicits.global
    import java.util.concurrent.atomic.AtomicBoolean
    import ponygirls.clickhouse.{Engines, ManualPace, RecordingWire, Wire, WireAnswer, WireLost, WireRequest}
    val first = new AtomicBoolean(true)
    val pace = new ManualPace
    val wire = new RecordingWire(new Wire {
      private val inner = fixture.db.wire()
      def send(request: WireRequest): WireAnswer = {
        val response = inner.send(request)
        if (ClickHouseFixture.named(request) == "block" && response.status == 200 && first.compareAndSet(true, false)) {
          pace.advance(Engines.Units.duration)
          throw WireLost(WireLost.Reason.Connection)
        }
        response
      }
    })
    Engines.over(fixture.db, Engines.Units, wire, pace).use { engine => IO.blocking {
      val ordinary = fixture.storage(engine)
      val unknown = intercept[StorageFailure](ordinary.writing(_.put(LayoutRow.row(ChronicleKinds.LayoutVersion))))
      assertEquals(unknown.failureClass, StorageFailureClass.OutcomeUnknown)
      assertEquals(ordinary.reading(_.get(ChronicleKinds.Layout.name, ChronicleKinds.LayoutKey)), Some(LayoutRow.row(ChronicleKinds.LayoutVersion)))
      val before = wire.requests.size
      ordinary.writing(_.put(Row("fixture", "after", "", Columns.empty)))
      def guardReads(from: Int): Int = wire.requests.drop(from).count(_.query.exists(_._2 == ClickHouseTransferRows.State))
      assertEquals(guardReads(before), 1, "the first acknowledged write has to judge transfer admission itself")
      val proved = wire.requests.size
      ordinary.writing(_.put(Row("fixture", "proved", "", Columns.empty)))
      assertEquals(guardReads(proved), 0, "proof is retained after acknowledgement")
    }}.unsafeRunSync()
  }}

  test("what the operations cost: a reading of an epoch two statements; a start the tables' statements and one unit for reconciliation of the archive and shared accounts, with a block and its read-back only when it changes a row") { ClickHouseFixture { fixture =>
    val (engine, wire) = fixture.recorded()
    val storage = fixture.storage(engine)
    val creates = (tables :+ s"ch_vectors_${base.profiles.preferred.embedding.dimensions}").map("create " + _)
    val costs = List(
      "start, empty store" -> sent(wire)(storage.start(base, _ => ())),
      "start, laid out, same declaration" -> sent(wire)(storage.start(base, _ => ())),
      "start, laid out, one user changed" -> sent(wire)(storage.start(disabled("b"), _ => ())),
      "security" -> sent(wire) { storage.security(); () },
      "indexing" -> sent(wire) { storage.indexing(); () },
      "a user enabled" -> sent(wire)(storage.writing(Users.enable(_, "b", true))),
      "a user enabled that is enabled" -> sent(wire)(storage.writing(Users.enable(_, "b", true))),
      // Another process on the store: its first unit that may write registers its writer and checks the log's chain.
      "start, reconcile fingerprints on another engine" -> { val (other, sending) = fixture.recorded(); sent(sending)(fixture.storage(other).start(base, _ => ())) })
    costs.foreach((operation, statements) => println(s"chronicle-clickhouse cost: $operation: ${statements.size}: ${statements.mkString(", ")}"))
    val unit = List("opening read", "several reads")
    val block = List("block", "read-back")
    val accountReads = List("several reads", "key of account.layout", "range of account.imperative-user", "range of account.user", "range of account.session", "range of account.token")
    val unchanged = accountReads
    val changed = accountReads ++ List("range of account.token", "range of account.session") ++ List.fill(3)("range of account.token-owner") ++ block
    // Two reads of the engine after the tables' statements, each named here by the head of its text. The tables'
    // definitions, once for an engine: it verifies the tables it starts on. And what collection recorded in the
    // store (the recorded floor), the last statement of every `createTables`.
    val definitions = List("SELECT groupArray(name) AS names, groupArray(create_table_qu")
    val recorded = List("SELECT groupArray(n1) AS floors, groupArray(n2) AS horizons,")
    val admission = List("SELECT countIf(name = 'control') AS control, countIf(name = ", "opening read", "key of ch.transfer.state")
    assertEquals(costs.toMap, Map(
      // The first unit of an engine registers its writer before it opens.
      "start, empty store" -> (admission ++ creates ++ definitions ++ recorded ++ List("registration", "opening read", "several reads") ++ changed),
      "start, laid out, same declaration" -> (creates ++ recorded ++ List("opening read") ++ unchanged),
      "start, laid out, one user changed" -> (creates ++ recorded ++ List("opening read") ++ changed),
      "security" -> List("opening read", "key of ch.epoch"),
      "indexing" -> List("opening read", "key of ch.epoch"),
      "a user enabled" -> (unit ++ block),
      "a user enabled that is enabled" -> unit,
      "start, reconcile fingerprints on another engine" -> (admission ++ creates ++ definitions ++ recorded ++ List("registration", "opening read", "chain page", "several reads") ++ changed)))
  }}

  test("a store of another layout is refused migration-required before any other row of it is read, and nothing is written: one that holds the layout's row alone and one this release laid out") { ClickHouseFixture { fixture =>
    val storage = fixture.storage()
    // The number after this release's: a layout this code does not know.
    val another = (ChronicleKinds.LayoutVersion + 1).toString
    def refused(body: String): Unit = {
      storage.writing(_.put(Row("ch.layout", "chronicle", body, Columns.empty)))
      val before = (state(fixture), slots(fixture))
      val lines = mutable.ListBuffer.empty[String]
      val refusal = intercept[DomainError](storage.start(base, line => { lines += line; () }))
      assertEquals(refusal.code, "migration-required", body)
      assert(refusal.detail.contains(s"layout $body,") && refusal.detail.contains(s"layout ${ChronicleKinds.LayoutVersion}:"), refusal.detail)
      assertEquals((state(fixture), slots(fixture), lines.toList), (before._1, before._2, Nil), body)
    }
    // The engine's tables with the layout's row of another release, and nothing else.
    assertEquals(code(storage.start(meanwhile(base)(throw DomainError("config", "refused before its first put")), _ => ())), "config")
    List(another, "0", s"${ChronicleKinds.LayoutVersion}/importing").foreach(refused)
    // Laid out by this release, then found under another number: its rows are of a layout this code does not know, and
    // one of them cannot be read at all.
    storage.writing(_.delete("ch.layout", "chronicle"))
    assertEquals(started(storage, base), filled)
    storage.writing(_.put(Row("ch.user", "a", "a row of another layout", Columns.empty)))
    List(another, "10").foreach(refused)
    // Under its own number the start reads the rows, and the one it cannot read is the store's fault.
    storage.writing(_.put(LayoutRow.row(ChronicleKinds.LayoutVersion)))
    assertEquals(intercept[StorageFailure](storage.start(base, _ => ())).failureClass, StorageFailureClass.Fault)
  }}

  test("a store of the layout before this one, whose revisions do not hold their extent in typed columns, is refused at a start, migration-required, and nothing is written: no upgrade of it is built") { ClickHouseFixture { fixture =>
    val storage = fixture.storage()
    // A store that a start laid out, as the release before left one: under the number before this release's.
    assertEquals(started(storage, base), filled)
    val earlier = ChronicleKinds.LayoutVersion - 1
    assert(earlier >= 2, "the layout before this one is one that a slice wrote: 2 is slice A1's")
    storage.writing(_.put(LayoutRow.row(earlier)))
    val before = (state(fixture), slots(fixture))
    val lines = mutable.ListBuffer.empty[String]
    val refusal = intercept[DomainError](storage.start(base, line => { lines += line; () }))
    assertEquals((refusal.code, refusal.detail), ("migration-required",
      s"this ClickHouse store is of layout $earlier, and this release reads and writes layout ${ChronicleKinds.LayoutVersion}: start the release that wrote it"))
    assertEquals((state(fixture), slots(fixture), lines.toList), (before._1, before._2, Nil))
    // Under this release's number the same store starts.
    storage.writing(_.put(LayoutRow.row(ChronicleKinds.LayoutVersion)))
    storage.start(base, _ => ())
  }}

  test("a refused start sends no block: a declaration whose users or whose tokens cannot be read, a registered profile or space described otherwise, a login another user holds; the next start does all of it") { ClickHouseFixture { fixture =>
    val storage = fixture.storage()
    assertEquals(started(storage, base), filled)
    val before = (state(fixture), slots(fixture), epochs(storage))
    def unchanged(what: String): Unit = assertEquals((state(fixture), slots(fixture), epochs(storage)), before, what)
    val reported: String => Unit = line => fail(s"a refused start reported $line")
    val unreadable = Files.createTempFile("chronicle-test-", "-password"); Files.writeString(unreadable, "not a password hash")
    // Refused at its users: nothing of the phase was put.
    assertEquals(code(storage.start(users(user => if (user.id == "c") user.copy(passwordHashFile = unreadable.toString) else user), reported)), "config")
    unchanged("unreadable users")
    // Refused at its tokens, after the phase had disabled b and no longer found c.
    val changed = config.copy(users = config.users.filterNot(_.id == "c").map(user => if (user.id == "b") user.copy(enabled = false) else user))
    val token = StaticTokenConfig(UUID.randomUUID(), "a", "synthetic", List(Scope.Read), Files.createTempDirectory("chronicle-test-").resolve("absent").toString)
    assertEquals(code(storage.start(declared(changed.copy(staticTokens = List(token))), reported)), "config")
    unchanged("unreadable tokens")
    // A login another user holds. Declared with it: two declared users with one login are refused by the declaration's
    // rule, `config`, before a row is put (DeclaredDirectoryRule; until the start applied the rule, the store refused
    // this one too, a Fault "login-held"). No longer declared: the store's own refusal.
    val twice = users(user => if (user.id == "b") user.copy(enabled = false) else if (user.id == "c") user.copy(login = "a") else user)
    val retained = declared(config.copy(users = config.users.filterNot(_.id == "c").map(user => if (user.id == "b") user.copy(login = "c") else user)))
    assertEquals(code(storage.start(twice, reported)), "config")
    unchanged("declared with it")
    val failure = intercept[StorageFailure](storage.start(retained, reported))
    assertEquals((failure.failureClass, failure.state), (StorageFailureClass.Fault, Some("login-held")), "no longer declared")
    unchanged("no longer declared")
    // A registered profile and a registered space that the declaration describes otherwise.
    val profile = base.profiles.preferred
    val another = io.circe.Json.obj("another" -> io.circe.Json.fromInt(1))
    List((ProfileRow.row(profile), ProfileRow.row(profile.copy(descriptor = another)), "immutable index profile descriptor mismatch"),
      (SpaceRow.row(profile), SpaceRow.row(profile).copy(body = another.noSpaces), "immutable embedding space descriptor mismatch")).foreach { (row, otherwise, detail) =>
      assertEquals(otherwise.key, row.key)
      storage.writing(_.put(otherwise))
      val planted = (state(fixture), slots(fixture))
      assertEquals(intercept[DomainError](storage.start(declared(changed), reported)), DomainError("config", detail))
      assertEquals((state(fixture), slots(fixture)), planted, detail)
      storage.writing(_.put(row))
    }
    assertEquals(enabled(storage), Map("a" -> true, "b" -> true, "c" -> true))
    // The same declaration that the tokens refused, without the token.
    assertEquals(started(storage, declared(changed)), filled)
    assertEquals(enabled(storage), Map("a" -> true, "b" -> false, "c" -> false))
    assertEquals(epochs(storage), (before._3._1 + 2, before._3._2), "two users changed")
  }}

  test("a reading of an epoch on a database without the tables fails as the store fails, on tables that no start laid out as a fault, and security-state on a laid-out store without the counter, which a start refuses too") { ClickHouseFixture { fixture =>
    val storage = fixture.storage()
    List[() => Long](() => storage.security(), () => storage.indexing()).foreach { reading =>
      val failure = intercept[StorageFailure](reading())
      assertEquals((failure.failureClass, failure.state), (StorageFailureClass.Unavailable, Some("store-unavailable")))
    }
    // The tables without the unit of the first phase: a start whose declaration refused it.
    assertEquals(code(storage.start(meanwhile(base)(throw DomainError("config", "refused before its first put")), _ => ())), "config")
    assertEquals(slots(fixture), 0L)
    List[() => Long](() => storage.security(), () => storage.indexing()).foreach { reading =>
      val failure = intercept[StorageFailure](reading())
      assertEquals((failure.failureClass, failure.state, failure.origin.getMessage), (StorageFailureClass.Fault, Some("unprepared"), "no start has prepared this store"))
    }
    assertEquals(started(storage, base), filled)
    assertEquals(epochs(storage), (0L, 0L))
    storage.writing(_.delete("ch.epoch", "security"))
    assertEquals(intercept[DomainError](storage.security()), DomainError("security-state", "security epoch is unavailable"))
    assertEquals(storage.indexing(), 0L)
    val before = slots(fixture)
    assertEquals(intercept[DomainError](storage.start(disabled("b"), _ => ())), DomainError("security-state", "security epoch is unavailable"))
    assertEquals((slots(fixture), enabled(storage)("b")), (before, true), "no counter is started again")
    storage.writing { view => view.put(EpochRow.row("security", 0L)); view.delete("ch.epoch", "indexing") }
    assertEquals(intercept[DomainError](storage.indexing()), DomainError("security-state", "indexing epoch is unavailable"))
  }}

  test("two engines on one database: of two starts that read one head the second to commit fails with the store's conflict-with-writer and leaves nothing, and made again it does its work; a start that has nothing to put sends no block and is not refused") { ClickHouseFixture { fixture =>
    val (first, second) = (fixture.storage(), fixture.storage())
    assertEquals(started(first, base), filled)
    val before = (slots(fixture), epochs(first))
    // The second engine's unit has read its head when the first engine's start commits the slot after it.
    val lines = mutable.ListBuffer.empty[String]
    val conflict = intercept[ponygirls.storage.StorageFailure](second.start(meanwhile(disabled("c"))(assertEquals(started(first, disabled("b")), filled)), line => { lines += line; () }))
    assertEquals(conflict.failureClass, ponygirls.storage.StorageFailureClass.ConflictWithWriter)
    assertEquals(lines.toList, Nil)
    assertEquals((slots(fixture), enabled(second), epochs(second)), (before._1 + 1, Map("a" -> true, "b" -> false, "c" -> true), (before._2._1 + 1, before._2._2)), "the first engine's start alone")
    // Made again, it reads the head the other left: b is declared enabled again and c disabled.
    assertEquals(started(second, disabled("c")), filled)
    assertEquals((slots(fixture), enabled(first), epochs(first)), (before._1 + 2, Map("a" -> true, "b" -> true, "c" -> false), (before._2._1 + 3, before._2._2)))
    // A start that finds its declaration in the store puts nothing: whatever commits meanwhile, it loses no slot.
    assertEquals(started(second, meanwhile(disabled("c"))(assertEquals(started(first, base), filled))), filled)
    assertEquals((slots(fixture), enabled(second)), (before._1 + 3, Map("a" -> true, "b" -> true, "c" -> true)), "the first engine's start, after which the second's unit ended")
  }}

  test("a reading of an epoch waits for no unit that writes, of its own engine or of another: inside a start's unit it answers the state before the unit, after it the advance") { ClickHouseFixture { fixture =>
    val (first, second) = (fixture.storage(), fixture.storage())
    assertEquals(started(first, base), filled)
    val before = epochs(first)
    val inside = mutable.ListBuffer.empty[(Long, Long)]
    assertEquals(started(first, meanwhile(disabled("b")) { inside += epochs(first); inside += epochs(second); () }), filled)
    assertEquals(inside.toList, List(before, before))
    assertEquals((epochs(first), epochs(second)), ((before._1 + 1, before._2), (before._1 + 1, before._2)))
  }}

  test("the security epoch advances in the block of the users it counts, by one for each: no slot holds an advance without their rows, and none their changed rows without the advance") { ClickHouseFixture { fixture =>
    val storage = fixture.storage()
    val other = Files.createTempFile("chronicle-test-", "-password"); Files.writeString(other, ponygirls.auth.Password.hash("another synthetic".toCharArray))
    started(storage, base)
    started(storage, disabled("b"))
    started(storage, users(user => if (user.id == "c") user.copy(login = "c-renamed", passwordHashFile = other.toString) else user))
    storage.writing(Users.enable(_, "a", false))
    storage.writing(Users.enable(_, "a", false))
    started(storage, users(_.copy(enabled = false)))
    started(storage, base)
    // In each slot: the versions of users' rows, and the security epoch's value when the slot holds one.
    val written = fixture.db.rows("SELECT seq, countIf(kind = 'ch.user') AS users, maxIf(n1, kind = 'ch.epoch' AND key = 'security') AS epoch, countIf(kind = 'ch.epoch' AND key = 'security') AS advanced FROM control WHERE kind != 'commit' GROUP BY seq ORDER BY seq")
      .map(row => (row.whole("seq"), row.whole("users"), row.whole("epoch"), row.whole("advanced")))
    assertEquals(written.map(_._1), Vector(1L, 2L, 3L, 4L, 5L, 6L), "a unit that changes nothing has no slot")
    assertEquals(written.head, (1L, 3L, 0L, 1L), "three new users: the counter starts at 0")
    val advances = written.zip(written.tail).map { case ((_, _, epoch, _), (slot, users, next, advanced)) => (slot, users, next - epoch, advanced) }
    assertEquals(advances, Vector((2L, 1L, 1L, 1L), (3L, 2L, 2L, 1L), (4L, 1L, 1L, 1L), (5L, 2L, 2L, 1L), (6L, 3L, 3L, 1L)))
    assertEquals(storage.security(), 9L)
    assertEquals(storage.reading(view => view.range(LoginRow.kind.page()(None, 10)).map(LoginRow.value)).toMap, Map("a" -> "a", "b" -> "b", "c" -> "c"), "a login that nobody holds any more has no row")
  }}

  test("users whose ids and logins hold the separator and its escape, begin one another or equal another's login are kept apart, and a login passes from one user to another in the order of the declaration") { ClickHouseFixture { fixture =>
    val storage = fixture.storage()
    val hash = config.users.head.passwordHashFile
    def of(users: (String, String)*): ArchiveDeclaration = declared(config.copy(users = users.toList.map((id, login) => UserConfig(id, login, hash, true, false))))
    val odd = List("a" -> "a/b", "a/b" -> "a", "a%2Fb" -> "%", "%" -> "a%2Fb", "ab" -> "x", "x" -> "ab")
    assertEquals(started(storage, of(odd*)), filled)
    assertEquals(storage.reading(Users.all).map(user => user.id -> user.login).toMap, odd.toMap)
    assertEquals(storage.reading(view => view.range(LoginRow.kind.page()(None, 100)).map(LoginRow.value)).toMap, odd.map(_.swap).toMap)
    assertEquals(storage.reading(view => view.range(TargetRow.kind.page()(None, 100)).map(TargetRow.value)).map(_._1).toSet, odd.map(_._1).toSet)
    // "ab" gives its login up before "x" is declared with it; the other way round the store refuses, as the user that
    // is written first is given a login another still holds.
    val passed = odd.map { case ("ab", _) => "ab" -> "y"; case ("x", _) => "x" -> "x"; case other => other }
    assertEquals(intercept[StorageFailure](storage.start(of(passed.reverse*), _ => ())).failureClass, StorageFailureClass.Fault)
    assertEquals(started(storage, of(passed*)), filled)
    assertEquals(storage.reading(view => view.range(LoginRow.kind.page()(None, 100)).map(LoginRow.value)).toMap, passed.map(_.swap).toMap)
  }}

  test("the imperative account counts are zero on a started archive with no imperative accounts") { ClickHouseFixture { fixture =>
    val storage = fixture.storage()
    started(storage, base)
    assertEquals((storage.activeImperativeAccounts(), storage.imperativeAccountsSealedByAnotherKey("key")), (0, 0))
  }}
  // Until the declared directory's rule (DeclaredDirectoryRule: an id and a login of at most 128 characters) this case
  // declared an id and a login of Keys.MaxText+1 characters and an id of that many once each character is written as
  // three, which the store refused for its keys ("a user's id or login is too long for a key of this store"), and an
  // owner at the store's bound, Keys.MaxText/3 characters each written as three. A declaration reaches the store's
  // check no longer: the rule refuses each of them first, and 128 characters are at most 384 in a key (`Keys.fits` for a
  // user stays in the start, unreached through a declaration). The bound of a declared id is the rule's now: an owner
  // of that length whose every character is written as three is taken.
  test("a start refuses a user whose id or login is beyond the declared directory's rule, before it puts a row, and takes one at the bound; the owner's keys of an ingest then fit the engine's") { ClickHouseFixture { fixture =>
    val storage = fixture.storage()
    assertEquals(started(storage, base), filled)
    val before = (state(fixture), slots(fixture))
    def named(id: String, login: String): ArchiveDeclaration = declared(config.copy(users = config.users :+ config.users.head.copy(id = id, login = login)))
    List(named("x" * (Keys.MaxText + 1), "long-id"), named("long-login", "x" * (Keys.MaxText + 1)), named("/" * (Keys.MaxText / 3 + 1), "escaped")).foreach { declaration =>
      val refusal = intercept[DomainError](storage.start(declaration, line => fail(s"a refused start reported $line")))
      assertEquals((refusal.code, refusal.detail), ("config", "invalid user: an id is 1 to 128 characters without U+0000, a login 1 to 128 characters without control characters"))
      assertEquals((state(fixture), slots(fixture)), before)
    }
    // An owner at the bound whose every character is written as three: a user of the store, whose ingest is stored.
    val owner = "/" * chronicle.DeclaredDirectoryRule.maximumLength
    assertEquals(started(storage, named(owner, "at-the-bound")), filled)
    val receipt = storage.ingest(owner, Fixtures.snapshot())
    assertEquals((receipt.revision, storage.statuses(owner, 0, 100).jobs.map(_.id), storage.session(owner, receipt.sessionId).ownerId), (1, List(receipt.jobId), owner))
  }}
}
