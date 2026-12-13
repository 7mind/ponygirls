package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.{LoginRequest, Scope}
import com.mongodb.client.model.{Collation, CollationStrength}
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.{ConcurrentLinkedQueue, CountDownLatch, ExecutionException, FutureTask, TimeUnit}
import java.util.concurrent.atomic.AtomicBoolean
import org.bson.{BsonDocument, BsonValue}
import ponygirls.mongodb.{Doc, MongoEndpoint, MongoFailure, MongoStore, ServerSuite, WriteUnit}
import ponygirls.runtime.RuntimeFailure
import ponygirls.storage.{StorageFailure as CommonFailure, StorageFailureClass as CommonClass}
import scala.collection.mutable
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** What only the MongoDB storage has of a start and of the epochs (MongoStorage): the layout it writes and refuses,
  * that a start whose declaration the store holds writes nothing and a refused start nothing either, what a reading
  * answers on a database that no start laid out, two stores over one database, which wait for nothing, the users'
  * reconciliation with the security epoch's advances, the bounds of a start's unit, how the store's failures reach a
  * caller, a case's place around a named unit and the three answers of a try with a deadline. What every store has is
  * ArchiveLifecycleContract's and AccessEpochsContract's, whose MongoDB legs run the cases this storage has the parts
  * for. */
final class MongoStartTest extends munit.FunSuite {
  private val config = Fixtures.config()
  private def declared(of: Config): ArchiveDeclaration = ArchiveDeclaration.of(of, IndexProfileCatalog.current(of))
  private val base = declared(config)
  private def users(change: UserConfig => UserConfig): ArchiveDeclaration = declared(config.copy(users = config.users.map(change)))
  private def disabled(id: String): ArchiveDeclaration = users(user => if (user.id == id) user.copy(enabled = false) else user)
  private def started(storage: MongoStorage, declaration: ArchiveDeclaration): List[String] = {
    val lines = mutable.ListBuffer.empty[String]
    storage.start(declaration, line => { lines += line; () })
    lines.toList
  }
  private val filled = List("claim order start fill rows=0")
  /** `declaration`, with `meanwhile` run where a start reads its users: inside its first phase's unit, after the
    * unit's first reads and before it writes. */
  private def meanwhile(declaration: ArchiveDeclaration)(work: => Unit): ArchiveDeclaration = new ArchiveDeclaration {
    def profiles: IndexProfileCatalog = declaration.profiles
    def users: List[DeclaredUser] = { work; declaration.users }
    def accountsEnabled: Boolean = declaration.accountsEnabled
    def tokens: List[ConfiguredToken] = declaration.tokens
  }
  /** The collection that the store of units keeps of its own: its head. */
  private val unitsOwn = "ponygirls_store"
  /** Every document of Chronicle's collections as the server holds it, by its collection and its id. */
  private def state(fixture: MongoFixture): Map[(String, String), BsonDocument] =
    (fixture.collections - unitsOwn).flatMap(collection => fixture.db.rows(collection).map(row => (collection, row.getString("_id").getValue) -> row)).toMap
  /** The writing units that the store has committed. */
  private def head(storage: MongoStorage): Long = storage.reading(_.head)
  private def enabled(storage: MongoStorage): Map[String, Boolean] = storage.reading(Users.all).map(user => user.id -> user.enabled).toMap
  private def epochs(storage: MongoStorage): (Long, Long) = (storage.security(), storage.indexing())
  private def code(body: => Any): String = intercept[DomainError](body).code
  /** `work` begun on a thread of its own. */
  private def begun[A](work: => A): FutureTask[A] = {
    val task = new FutureTask[A](() => work)
    val thread = new Thread(task, "mongo-start-test"); thread.setDaemon(true); thread.start()
    task
  }
  /** What `task` answered, or what it failed with. */
  private def outcome[A](task: FutureTask[A]): A = try task.get(30, TimeUnit.SECONDS) catch { case failed: ExecutionException => throw failed.getCause }
  /** `work` on a thread of its own: a unit of a store is not opened on a thread that has one of that store open. */
  private def aside[A](work: => A): A = outcome(begun(work))
  private def put(storage: MongoStorage, collection: String, document: BsonDocument): Unit = storage.writing(_.in(collection).put(document))
  private def layout(number: BsonValue): BsonDocument = Doc("_id" -> Doc.text("chronicle"), "number" -> number)
  /** What a unit that needs a store of this release's layout is refused with on another. */
  private val unprepared = DomainError("migration-required", "this MongoDB store is not laid out for this release; start this release first")

  test("a start lays an empty database out in one unit: the catalogue's collections with their indexes, the layout's document with its number, both epochs at 0, the declaration's profile and space, and the users with their targets; it fills no job") { MongoFixture { fixture =>
    val storage = fixture.storage(config)
    assertEquals(started(storage, base), filled)
    assertEquals(fixture.collections.filter(_.startsWith("ch_")), Catalogue.all.map(_.name).toSet)
    assert(storage.reading(ponygirls.auth.mongodb.MongoAccounts.hasData), "the shared directory was installed")
    Catalogue.all.foreach(collection => assertEquals(fixture.indexes(collection.name), collection.indexes.map(index => (index.name, index.keys.toBsonDocument, index.unique)).toSet, collection.name))
    assertEquals(fixture.indexes("ch_users"), Set(("login", Doc("login" -> Doc.int(1)), true)))
    val profile = base.profiles.preferred
    val ids = List("a", "b", "c")
    val stored = state(fixture)
    assertEquals(stored.keySet.filter(_._1.startsWith("ch_")), Set("ch_layout" -> "chronicle", "ch_epochs" -> "security", "ch_epochs" -> "indexing", "ch_spaces" -> profile.embedding.id, "ch_profiles" -> profile.profile) ++
      ids.flatMap(id => List("ch_users" -> id, "ch_targets" -> id)))
    assertEquals(stored("ch_layout" -> "chronicle"), layout(Doc.int(Layout.Number)))
    assertEquals(List("security", "indexing").map(counter => stored("ch_epochs" -> counter)), List("security", "indexing").map(counter => Doc("_id" -> Doc.text(counter), "value" -> Doc.long(0L))))
    assertEquals(stored("ch_spaces" -> profile.embedding.id), Doc("_id" -> Doc.text(profile.embedding.id), "descriptor" -> Doc.text(profile.embedding.json.noSpaces)))
    assertEquals(stored("ch_profiles" -> profile.profile), Doc("_id" -> Doc.text(profile.profile), "space" -> Doc.text(profile.embedding.id), "policy" -> Doc.text(profile.policy.toString),
      "descriptor" -> Doc.text(profile.descriptor.noSpaces)))
    val credential = base.users.head.credential
    assertEquals(ids.map(id => stored("ch_users" -> id)), ids.map(id => Doc("_id" -> Doc.text(id), "login" -> Doc.text(id), "enabled" -> Doc.flag(true), "admin" -> Doc.flag(false),
      "credential" -> Doc.text(credential))))
    assertEquals(ids.map(id => stored("ch_targets" -> id)), ids.map(id => Doc("_id" -> Doc.text(id), "profile" -> Doc.text(profile.profile), "epoch" -> Doc.long(0L))))
    assertEquals(head(storage), 1L, "one unit")
    assertEquals(epochs(storage), (0L, 0L))
    val registered = StoredProfile(profile.profile, profile.embedding.id, profile.policy.toString, profile.descriptor)
    assertEquals(storage.reading(unit => (Registry.all(unit), Registry.get(unit, profile.profile), Registry.get(unit, profile.embedding.id))), (Vector(registered), Some(registered), None))
    assertEquals(storage.reading(unit => ids.map(Users.readable(unit, _))), ids.map(Vector(_)))
  }}

  test("a start whose declaration the store holds writes nothing, through the store that laid it out and through another: the head does not move; a start that changes a user is one unit more") { MongoFixture { fixture =>
    val (first, second) = (fixture.storage(config), fixture.storage(config))
    assertEquals(started(first, base), filled)
    val before = (state(fixture), head(first))
    assertEquals(started(first, base), filled)
    assertEquals(started(second, base), filled)
    assertEquals((state(fixture), head(first)), before)
    assertEquals(started(second, disabled("b")), filled)
    assertEquals((head(first), enabled(first), epochs(first)), (before._2 + 1, Map("a" -> true, "b" -> false, "c" -> true), (1L, 0L)))
  }}

  test("a store of another layout is refused migration-required before anything of it is made, and nothing is written: one that holds the layout's document alone, and one this release laid out") { MongoFixture { fixture =>
    val storage = fixture.storage(config)
    storage.direct(_.prepare())
    def refused(number: BsonValue, shown: String): Unit = {
      put(storage, "ch_layout", layout(number))
      val before = (state(fixture), fixture.collections, head(storage))
      val refusal = intercept[DomainError](storage.start(base, line => fail(s"a refused start reported $line")))
      assertEquals((refusal.code, refusal.detail), ("migration-required",
        s"this MongoDB store is of layout $shown, and this release reads and writes layout ${Layout.Number}: start the release that wrote it"))
      assertEquals((state(fixture), fixture.collections, head(storage)), before, shown)
      assertEquals(intercept[DomainError](storage.reading(Layout.require)), unprepared, shown)
    }
    // The layout's document of another release and nothing else: no collection of this release's is made.
    refused(Doc.int(Layout.Number + 1), (Layout.Number + 1).toString)
    refused(Doc.int(0), "0")
    refused(Doc.text(Layout.Number.toString), s"BsonString{value='${Layout.Number}'}")
    assertEquals(fixture.collections, Set("ch_layout", unitsOwn))
    // Laid out by this release, then found under another number: its documents are of a layout this code does not
    // know, and one of them cannot be read at all.
    storage.writing(_.in("ch_layout").delete("chronicle"))
    assertEquals(started(storage, base), filled)
    put(storage, "ch_users", Doc("_id" -> Doc.text("a"), "of" -> Doc.text("another layout")))
    refused(Doc.int(Layout.Number + 1), (Layout.Number + 1).toString)
    // Under its own number the start reads the documents, and the one it cannot read is the store's fault.
    put(storage, "ch_layout", layout(Doc.int(Layout.Number)))
    val failure = intercept[StorageFailure](storage.start(base, _ => ()))
    assertEquals((failure.failureClass, failure.state), (StorageFailureClass.Fault, Some("stored-row")))
  }}

  test("a start on a database in which a collection of the catalogue exists with a collation of its own fails as the store fails, with the code of a database that is not laid out, and writes nothing: under such a collation two users' ids that differ are one key") { MongoFixture { fixture =>
    val storage = fixture.storage(config)
    fixture.db.create("ch_users", Collation.builder().locale("en").collationStrength(CollationStrength.SECONDARY).build())
    val failure = intercept[StorageFailure](storage.start(base, line => fail(s"a refused start reported $line")))
    assertEquals((failure.failureClass, failure.state, failure.origin.getCause.getMessage), (StorageFailureClass.Fault, Some("store-layout"), "the collection ch_users was made with a collation of its own"))
    assertEquals((state(fixture), head(storage), fixture.indexes("ch_users")), (Map.empty[(String, String), BsonDocument], 0L, Set.empty[(String, BsonDocument, Boolean)]))
    assertEquals(intercept[StorageFailure](storage.start(base, _ => ())).state, Some("store-layout"), "made again")
  }}

  test("a refused start writes nothing: a declaration whose users or whose tokens cannot be read, a registered profile or space described otherwise, a login another user holds; the next start does all of it") { MongoFixture { fixture =>
    val storage = fixture.storage(config)
    assertEquals(started(storage, base), filled)
    val before = (state(fixture), head(storage), epochs(storage))
    def unchanged(what: String): Unit = assertEquals((state(fixture), head(storage), epochs(storage)), before, what)
    val reported: String => Unit = line => fail(s"a refused start reported $line")
    val unreadable = Files.createTempFile("chronicle-test-", "-password"); Files.writeString(unreadable, "not a password hash")
    assertEquals(code(storage.start(users(user => if (user.id == "c") user.copy(passwordHashFile = unreadable.toString) else user), reported)), "config")
    unchanged("unreadable users")
    // Refused at its tokens, where the phase had decided to disable b and no longer found c.
    val changed = config.copy(users = config.users.filterNot(_.id == "c").map(user => if (user.id == "b") user.copy(enabled = false) else user))
    val token = StaticTokenConfig(UUID.randomUUID(), "a", "synthetic", List(Scope.Read), Files.createTempDirectory("chronicle-test-").resolve("absent").toString)
    assertEquals(code(storage.start(declared(changed.copy(staticTokens = List(token))), reported)), "config")
    unchanged("unreadable tokens")
    // A login another user holds. Declared with it: the declaration's rule, `config`. No longer declared: the store's
    // own refusal.
    val twice = users(user => if (user.id == "b") user.copy(enabled = false) else if (user.id == "c") user.copy(login = "a") else user)
    val retained = declared(config.copy(users = config.users.filterNot(_.id == "c").map(user => if (user.id == "b") user.copy(login = "c") else user)))
    assertEquals(code(storage.start(twice, reported)), "config")
    unchanged("declared with it")
    val held = intercept[StorageFailure](storage.start(retained, reported))
    assertEquals((held.failureClass, held.state), (StorageFailureClass.Fault, Some("login-held")), "no longer declared")
    unchanged("no longer declared")
    // A registered profile and a registered space that the declaration describes otherwise.
    val profile = base.profiles.preferred
    val another = io.circe.Json.obj("another" -> io.circe.Json.fromInt(1)).noSpaces
    List(("ch_profiles", profile.profile, "immutable index profile descriptor mismatch"), ("ch_spaces", profile.embedding.id, "immutable embedding space descriptor mismatch")).foreach { (collection, id, detail) =>
      val registered = before._1(collection -> id)
      put(storage, collection, registered.clone().append("descriptor", Doc.text(another)))
      val planted = (state(fixture), head(storage))
      assertEquals(intercept[DomainError](storage.start(declared(changed), reported)), DomainError("config", detail))
      assertEquals((state(fixture), head(storage)), planted, detail)
      put(storage, collection, registered)
    }
    assertEquals(enabled(storage), Map("a" -> true, "b" -> true, "c" -> true))
    // The same declaration that the tokens refused, without the token.
    assertEquals(started(storage, declared(changed)), filled)
    assertEquals(enabled(storage), Map("a" -> true, "b" -> false, "c" -> false))
    assertEquals(epochs(storage), (before._3._1 + 2, before._3._2), "two users changed")
  }}

  test("a reading of an epoch on a database that no start laid out fails as the store fails, with the code of a database that is not laid out; security-state on a laid-out store without the counter, which a start refuses too") { MongoFixture { fixture =>
    val storage = fixture.storage(config)
    def unprepared(what: String): Unit = List[() => Long](() => storage.security(), () => storage.indexing()).foreach { reading =>
      val failure = intercept[StorageFailure](reading())
      assertEquals((failure.failureClass, failure.state, failure.origin.getMessage), (StorageFailureClass.Fault, Some("store-layout"), "no start has laid this store out"), what)
    }
    unprepared("an empty database")
    assertEquals(intercept[DomainError](storage.reading(Layout.require)), this.unprepared)
    // The collections without the unit of the first phase: a start whose declaration refused it.
    assertEquals(code(storage.start(meanwhile(base)(throw DomainError("config", "refused before its first write")), _ => ())), "config")
    assertEquals((fixture.collections.filter(name => name.startsWith("ch_") || name == unitsOwn), head(storage)), (Catalogue.all.map(_.name).toSet + unitsOwn, 0L))
    assert(!storage.reading(ponygirls.auth.mongodb.MongoAccounts.hasData))
    unprepared("collections that no start laid out")
    assertEquals(intercept[DomainError](storage.reading(Layout.require)), this.unprepared)
    assertEquals(started(storage, base), filled)
    assertEquals(epochs(storage), (0L, 0L))
    storage.reading(Layout.require)
    storage.writing(_.in("ch_epochs").delete("security"))
    assertEquals(intercept[DomainError](storage.security()), DomainError("security-state", "security epoch is unavailable"))
    assertEquals(storage.indexing(), 0L)
    val before = head(storage)
    assertEquals(intercept[DomainError](storage.start(disabled("b"), _ => ())), DomainError("security-state", "security epoch is unavailable"))
    assertEquals((head(storage), enabled(storage)("b")), (before, true), "no counter is started again")
    storage.writing { unit => unit.in("ch_epochs").put(Doc("_id" -> Doc.text("security"), "value" -> Doc.long(0L))); unit.in("ch_epochs").delete("indexing"); () }
    assertEquals(intercept[DomainError](storage.indexing()), DomainError("security-state", "indexing epoch is unavailable"))
  }}

  test("two stores on one database, as two processes have them: of two starts that are open at once, on an empty database or on one that is laid out, the one that ends first commits, and the other fails with the store's conflict-with-writer and leaves nothing; made again it does its work; a start that has nothing to write is not refused") { MongoFixture { fixture =>
    val (first, second) = (fixture.storage(config), fixture.storage(config))
    // Both lay the empty database out: the second store's unit is open, the database read as empty, when the first
    // store's start commits.
    val early = intercept[CommonFailure](second.start(meanwhile(base)(assertEquals(started(first, base), filled)), line => fail(s"a refused start reported $line")))
    assertEquals(early.failureClass, CommonClass.ConflictWithWriter, "on an empty database")
    val laid = (state(fixture), head(first))
    assertEquals(laid._2, 1L, "the first store's start alone")
    assertEquals(started(second, base), filled)
    assertEquals((state(fixture), head(second)), laid, "made again, it finds the store laid out and writes nothing")
    val before = (head(first), epochs(first))
    // The second store's unit is open, its users read, when the first store's start commits.
    val lines = mutable.ListBuffer.empty[String]
    val conflict = intercept[CommonFailure](second.start(meanwhile(disabled("c"))(assertEquals(started(first, disabled("b")), filled)), line => { lines += line; () }))
    assertEquals(conflict.failureClass, CommonClass.ConflictWithWriter)
    assertEquals(StorageFailure.classOf(conflict), Some(StorageFailureClass.ConflictWithWriter))
    assertEquals(lines.toList, Nil)
    assertEquals((head(second), enabled(second), epochs(second)), (before._1 + 1, Map("a" -> true, "b" -> false, "c" -> true), (before._2._1 + 1, before._2._2)), "the first store's start alone")
    // Made again, it reads the state the other left: b is declared enabled again and c disabled.
    assertEquals(started(second, disabled("c")), filled)
    assertEquals((head(first), enabled(first), epochs(first)), (before._1 + 2, Map("a" -> true, "b" -> true, "c" -> false), (before._2._1 + 3, before._2._2)))
    // A start that finds its declaration in its state writes nothing: whatever commits meanwhile, it is not refused.
    assertEquals(started(second, meanwhile(disabled("c"))(assertEquals(started(first, base), filled))), filled)
    assertEquals((head(second), enabled(second)), (before._1 + 3, Map("a" -> true, "b" -> true, "c" -> true)), "the first store's start, during which the second's unit ended")
  }}

  test("a reading of an epoch waits for no unit that writes, of its own store or of another: inside a start's unit it answers the state before the unit, after it the advance") { MongoFixture { fixture =>
    val (first, second) = (fixture.storage(config), fixture.storage(config))
    assertEquals(started(first, base), filled)
    val before = epochs(first)
    val inside = mutable.ListBuffer.empty[(Long, Long)]
    assertEquals(started(first, meanwhile(disabled("b")) { inside += aside(epochs(first)); inside += epochs(second); () }), filled)
    assertEquals(inside.toList, List(before, before))
    assertEquals((epochs(first), epochs(second)), ((before._1 + 1, before._2), (before._1 + 1, before._2)))
  }}

  test("the security epoch advances in the unit of the users it counts, by one for each: a unit that changes nothing moves no head, and no reader finds a user's change without its advance or the advance without the change") { MongoFixture { fixture =>
    val storage = fixture.storage(config)
    val other = Files.createTempFile("chronicle-test-", "-password"); Files.writeString(other, ponygirls.auth.Password.hash("another synthetic".toCharArray))
    def after(change: => Unit): (Long, Long) = { change; (storage.security(), head(storage)) }
    assertEquals(after { started(storage, base); () }, (0L, 1L), "three new users: no user changed")
    assertEquals(after { started(storage, disabled("b")); () }, (1L, 2L), "b disabled")
    assertEquals(after { started(storage, users(user => if (user.id == "c") user.copy(login = "c-renamed", passwordHashFile = other.toString) else user)); () }, (3L, 3L), "b enabled again, c renamed with another credential")
    assertEquals(after(storage.writing(Users.enable(_, "a", false))), (4L, 4L), "a disabled")
    assertEquals(after(storage.writing(Users.enable(_, "a", false))), (4L, 4L), "a is disabled: nothing is written")
    assertEquals(after(storage.writing(Users.enable(_, "nobody", false))), (4L, 4L), "no such user: nothing is written")
    assertEquals(after { started(storage, users(_.copy(enabled = false))); () }, (6L, 5L), "b disabled, c as it was declared at first and disabled; a is as declared")
    assertEquals(after { started(storage, base); () }, (9L, 6L), "all three enabled")
    assertEquals(storage.reading(Users.all).map(user => user.id -> user.login).toMap, Map("a" -> "a", "b" -> "b", "c" -> "c"))
    // One user disabled and enabled in turn, an advance of one each: in every state b is enabled exactly while the
    // epoch is as far from here as an even number.
    val from = storage.security()
    val done = new AtomicBoolean(false)
    val reader = begun {
      var readings = 0
      while (!done.get) {
        val (user, epoch) = storage.reading(unit => (Users.get(unit, "b").map(_.enabled), Epochs.security(unit)))
        assertEquals(user, Some((epoch - from) % 2 == 0), s"at epoch $epoch")
        readings += 1
      }
      readings
    }
    try (1 to 20).foreach(turn => storage.writing(Users.enable(_, "b", turn % 2 == 0))) finally done.set(true)
    assert(outcome(reader) > 0)
    assertEquals((storage.security(), enabled(storage)("b")), (from + 20, true))
  }}

  test("users whose ids and logins hold the separator of a key and its escape, begin one another or equal another's login are kept apart, and a login passes from one user to another in the order of the declaration") { MongoFixture { fixture =>
    val storage = fixture.storage(config)
    val hash = config.users.head.passwordHashFile
    def of(users: (String, String)*): ArchiveDeclaration = declared(config.copy(users = users.toList.map((id, login) => UserConfig(id, login, hash, true, false))))
    val odd = List("a" -> "a/b", "a/b" -> "a", "a%2Fb" -> "%", "%" -> "a%2Fb", "ab" -> "x", "x" -> "ab")
    assertEquals(started(storage, of(odd*)), filled)
    assertEquals(storage.reading(Users.all).map(user => user.id -> user.login).toMap, odd.toMap)
    assertEquals(storage.reading(Targets.all).keySet, odd.map(_._1).toSet)
    // "ab" gives its login up before "x" is declared with it; the other way round the store refuses, as the user that
    // is written first is given a login another still holds.
    val passed = odd.map { case ("ab", _) => "ab" -> "y"; case ("x", _) => "x" -> "x"; case other => other }
    val before = (state(fixture), head(storage))
    val held = intercept[StorageFailure](storage.start(of(passed.reverse*), _ => ()))
    assertEquals((held.failureClass, held.state), (StorageFailureClass.Fault, Some("login-held")))
    assertEquals((state(fixture), head(storage)), before)
    assertEquals(started(storage, of(passed*)), filled)
    assertEquals(storage.reading(Users.all).map(user => user.id -> user.login).toMap, passed.toMap)
    // Two users that exchange their logins in one start: whichever is written first is given a login the other still holds.
    val exchanged = passed.map { case ("ab", _) => "ab" -> "x"; case ("x", _) => "x" -> "y"; case other => other }
    List(exchanged, exchanged.reverse).foreach(order => assertEquals(intercept[StorageFailure](storage.start(of(order*), _ => ())).state, Some("login-held")))
    assertEquals(storage.reading(Users.all).map(user => user.id -> user.login).toMap, passed.toMap)
  }}

  test("a start refuses a user whose id or login is beyond the declared directory's rule, before it writes, and takes one at the bound, whatever its characters") { MongoFixture { fixture =>
    val storage = fixture.storage(config)
    assertEquals(started(storage, base), filled)
    val before = (state(fixture), head(storage))
    def named(id: String, login: String): ArchiveDeclaration = declared(config.copy(users = config.users :+ config.users.head.copy(id = id, login = login)))
    val bound = DeclaredDirectoryRule.maximumLength
    List(named("x" * (bound + 1), "long-id"), named("long-login", "x" * (bound + 1)), named("", "empty-id")).foreach { declaration =>
      val refusal = intercept[DomainError](storage.start(declaration, line => fail(s"a refused start reported $line")))
      assertEquals((refusal.code, refusal.detail), ("config", "invalid user: an id is 1 to 128 characters without U+0000, a login 1 to 128 characters without control characters"))
      assertEquals((state(fixture), head(storage)), before)
    }
    val owner = "/" * bound
    assertEquals(started(storage, named(owner, "%" * bound)), filled)
    assertEquals(storage.reading(unit => (Users.get(unit, owner).map(_.login), Targets.get(unit, owner), Users.readable(unit, owner))),
      (Some("%" * bound), Some(OwnerTarget(base.profiles.preferred.profile, 0L)), Vector(owner)))
  }}

  test("who may read a source: a reader its own sessions while it is an enabled user, and nobody's otherwise") { MongoFixture { fixture =>
    val storage = fixture.storage(config)
    assertEquals(started(storage, disabled("b")), filled)
    assertEquals(storage.reading(unit => List("a", "b", "nobody", "").map(Users.readable(unit, _))), List(Vector("a"), Vector.empty, Vector.empty, Vector.empty))
    assertEquals(storage.reading(storage.ownerIndexing(_, "a", None)), Indexing(config.indexingPolicy.defaultEnabled, 0L))
  }}

  test("what this storage does not have says so, and names no unit that would build it: archive index and the progress of an embedding change") { MongoFixture { fixture =>
    val storage = fixture.storage(config)
    val members = List[(String, () => Any)]("SearchIndex.embeddingProgress" -> (() => storage.embeddingProgress("a")), "ArchiveIndex" -> (() => storage.archiveIndex))
    members.foreach((what, member) => assertEquals(intercept[NotBuilt](member()).getMessage, s"$what is not built on MongoDB"))
  }}

  test("the store's failures reach a caller in Chronicle's classes, with the store's code as their state: a store that is closed, a deployment that is away, a unit older than its bound, a stored document that cannot be read") { MongoFixture { fixture =>
    def classed(body: => Any): (StorageFailureClass, Option[String]) = { val failure = intercept[StorageFailure](body); (failure.failureClass, failure.state) }
    val storage = fixture.storage(config)
    assertEquals(started(storage, base), filled)
    put(storage, "ch_targets", Doc("_id" -> Doc.text("a"), "profile" -> Doc.text("profile"), "epoch" -> Doc.int(0)))
    assertEquals(classed(storage.reading(Targets.all)), (StorageFailureClass.Fault, Some("stored-row")))
    val brief = fixture.storage(fixture.db.store(ServerSuite.Limits.copy(unit = 300.millis)), config, Limits.production, UnitSeam.none)
    assertEquals(classed(brief.writing { unit => Users.enable(unit, "a", false); Thread.sleep(400) }), (StorageFailureClass.DeadlineExceeded, Some("unit-too-long")))
    assertEquals(enabled(storage)("a"), true)
    val closing = fixture.store()
    val closed = fixture.storage(closing, config, Limits.production, UnitSeam.none)
    assertEquals(closed.security(), 0L)
    closing.close()
    assertEquals(classed(closed.security()), (StorageFailureClass.Closed, Some("runtime-closed")))
    assertEquals(classed(closed.start(base, _ => ())), (StorageFailureClass.Closed, Some("runtime-closed")))
    val socket = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress)
    val port = socket.getLocalPort
    socket.close()
    val absent = MongoStore.open(MongoEndpoint(s"mongodb://127.0.0.1:$port/?replicaSet=absent", fixture.db.name, None), ServerSuite.Limits.copy(selection = 500.millis), "chronicle-test")
    try {
      val away = fixture.storage(absent, config, Limits.production, UnitSeam.none)
      assertEquals(classed(away.security()), (StorageFailureClass.Unavailable, Some("store-unavailable")))
      assertEquals(classed(away.start(base, _ => ())), (StorageFailureClass.Unavailable, Some("store-unavailable")))
    } finally absent.close()
  }}

  test("how each failure of the store is classified: the classes of the common vocabulary, the store's own kinds and the admission's refusals; what a unit's work threw is passed on") {
    def classified(failure: Throwable): (Option[StorageFailureClass], Option[String], Throwable) = { val told = Failures.ofStore(failure); (StorageFailure.classOf(told), StorageFailure.state(told), StorageFailure.reported(told)) }
    val backend = new java.io.IOException("what the backend reported")
    def common(failureClass: CommonClass): CommonFailure = CommonFailure(failureClass, Some(backend))
    List[(Throwable, StorageFailureClass, Option[String])](
      (MongoFailure(MongoFailure.Kind.Unavailable), StorageFailureClass.Unavailable, Some("store-unavailable")),
      (RuntimeFailure("admission-full"), StorageFailureClass.Unavailable, Some("admission-full")),
      (RuntimeFailure("admission-timeout"), StorageFailureClass.Unavailable, Some("admission-timeout")),
      (RuntimeFailure("runtime-closed"), StorageFailureClass.Closed, Some("runtime-closed")),
      (common(CommonClass.OutcomeUnknown), StorageFailureClass.OutcomeUnknown, Some("outcome-unknown")),
      (common(CommonClass.UnitTooLong), StorageFailureClass.DeadlineExceeded, Some("unit-too-long")),
      (MongoFailure(MongoFailure.Kind.Fault), StorageFailureClass.Fault, Some("store-fault")),
      (MongoFailure(MongoFailure.Kind.Layout), StorageFailureClass.Fault, Some("store-layout")),
      (MongoFailure.stored("ch_users", "login"), StorageFailureClass.Fault, Some("stored-row"))
    ).foreach { (failure, failureClass, state) =>
      val (told, code, reported) = classified(failure)
      assertEquals((told, code), (Some(failureClass), state), failure.toString)
      assert(reported eq failure, s"the store's failure is the origin: $failure")
    }
    // The two classes that only a store without waiting raises pass as the store raised them.
    List(CommonClass.ConflictWithWriter -> StorageFailureClass.ConflictWithWriter, CommonClass.UnitTooLarge -> StorageFailureClass.UnitTooLarge).foreach { (raised, failureClass) =>
      val failure = common(raised)
      assert(Failures.ofStore(failure) eq failure)
      assertEquals((StorageFailure.classOf(failure), StorageFailure.code(failure)), (Some(failureClass), Some(raised.code)))
    }
    List[Throwable](DomainError("config", "the work's own"), StorageFailure(StorageFailureClass.Fault, Some("login-held"), backend), RuntimeFailure("credential-file"), new IllegalStateException("a fault of the adapter"))
      .foreach(thrown => assert(Failures.ofStore(thrown) eq thrown, thrown.toString))
  }

  test("a start beyond the bounds of a unit is refused unit-too-large before it writes, by its documents or by its index entries, and the store's head does not move; a start at the bounds is taken") { MongoFixture { fixture =>
    def under(unit: UnitBounds): MongoStorage = fixture.storage(fixture.store(), config, Limits.production.copy(unit = unit), UnitSeam.none)
    def refused(storage: MongoStorage, declaration: ArchiveDeclaration): String = {
      val failure = intercept[StorageFailure](storage.start(declaration, line => fail(s"a refused start reported $line")))
      assertEquals((failure.failureClass, failure.state), (StorageFailureClass.UnitTooLarge, Some("unit-bounds")))
      failure.origin.getMessage
    }
    // The first start of the fixture's declaration: the layout's document and the two counters, a space and a profile,
    // three users, each held by its id and by its login, and their three targets.
    val (documents, entries) = (11, 14)
    val fewer = under(UnitBounds(documents - 1, entries))
    assertEquals(refused(fewer, base), s"a unit would write $documents documents and $entries index entries, and one unit of this store writes at most ${documents - 1} and $entries")
    assertEquals(refused(under(UnitBounds(documents, entries - 1)), base), s"a unit would write $documents documents and $entries index entries, and one unit of this store writes at most $documents and ${entries - 1}")
    assertEquals((state(fixture), head(fewer)), (Map.empty[(String, String), BsonDocument], 0L))
    val storage = under(UnitBounds(documents, entries))
    assertEquals(started(storage, base), filled)
    assertEquals((state(fixture).keys.count(_._1.startsWith("ch_")), head(storage)), (documents, 1L))
    // A start that changes two users: their documents and the counter.
    val before = (state(fixture), head(storage), epochs(storage))
    val changed = users(user => if (user.id == "a") user else user.copy(enabled = false))
    assertEquals(refused(under(UnitBounds(2, 5)), changed), "a unit would write 3 documents and 5 index entries, and one unit of this store writes at most 2 and 5")
    assertEquals((state(fixture), head(storage), epochs(storage)), before)
    assertEquals(started(under(UnitBounds(3, 5)), changed), filled)
    assertEquals((head(storage), epochs(storage), enabled(storage)), (before._2 + 1, (before._3._1 + 2, before._3._2), Map("a" -> true, "b" -> false, "c" -> false)))
  }}

  test("a storage whose units may write more than a unit of its store lets them is refused where it is made, by its documents or by its index entries, with both numbers; one at its store's bounds is made, and its start at those bounds is taken") { MongoFixture { fixture =>
    def store(documents: Int, entries: Int): MongoStore = fixture.db.store(ServerSuite.Limits.copy(unitDocuments = documents, unitIndexEntries = entries))
    def made(of: MongoStore, unit: UnitBounds): MongoStorage = fixture.storage(of, config, Limits.production.copy(unit = unit), UnitSeam.none)
    // A store of two documents a unit under the storage's production limits: a start that changes two users would
    // commit three, the users' and the counter's.
    assertEquals(intercept[IllegalArgumentException](made(store(2, MongoStore.UnitIndexEntries), UnitBounds.production)).getMessage,
      "requirement failed: a unit of this storage may write 25000 documents, and a unit of its store 2")
    assertEquals(intercept[IllegalArgumentException](made(store(MongoStore.UnitDocuments, 99999), UnitBounds.production)).getMessage,
      "requirement failed: a unit of this storage may write 100000 index entries, and a unit of its store 99999")
    intercept[IllegalArgumentException](made(store(10, 14), UnitBounds(11, 14)))
    intercept[IllegalArgumentException](made(store(11, 13), UnitBounds(11, 14)))
    // First start: 11 Chronicle documents and 14 index entries, plus the account layout and three fingerprints.
    val refused = made(store(14, 18), UnitBounds(11, 14))
    assertEquals(intercept[CommonFailure](started(refused, base)).failureClass, CommonClass.UnitTooLarge)
    assertEquals((state(fixture), head(refused)), (Map.empty[(String, String), BsonDocument], 0L))
    assertEquals(started(made(store(15, 18), UnitBounds(11, 14)), base), filled)
    assertEquals(started(made(store(15, 18), UnitBounds(3, 5)), users(user => if (user.id == "a") user else user.copy(enabled = false))), filled)
  }}

  test("a shared installation refused for sweeping one session too many reports the sanitized start failure and commits nothing") { MongoFixture { fixture =>
    val original = fixture.storage(config)
    started(original, base)
    val auth = Auth.over(original.accounts, original.mutations, config, new JobBudget(JobLimits.production, original.accountClock), original.accountClock)
    val sessions = List.fill(3)(Fixtures.signIn(auth, LoginRequest("a", "synthetic"))._2)
    val limit = 9 // Three fingerprints, one user, one epoch, and two (session, epoch) pairs.
    val narrow = fixture.storage(fixture.db.store(ServerSuite.Limits.copy(unitDocuments = limit)), config,
      Limits.production.copy(unit = UnitBounds(limit, Limits.production.unit.indexEntries)), UnitSeam.none)
    val before = (state(fixture), head(original))
    val failure = Main.start(narrow, disabled("a"), line => fail(s"a refused start reported $line"), StoreUnits.Repeats.production)
      .attempt.unsafeRunSync().left.toOption.get
    assertEquals(Main.failureLine(failure), "chronicle failure stage=migrate code=unit-too-large error=StorageFailure message=\"unit-too-large\"")
    assertEquals((state(fixture), head(original)), before)
    assert(sessions.forall(secret => auth.browser(secret).user.id == "a"))
    auth.logout(auth.browser(sessions.head))
    val epoch = original.security()
    assertEquals(started(narrow, disabled("a")), filled)
    assertEquals((enabled(original)("a"), original.security()), (false, epoch + 3L))
    sessions.tail.foreach(secret => intercept[DomainError](auth.browser(secret)))
  }}

  test("configured tokens share the installation's write limit; the refused installation writes no prefix") { MongoFixture { fixture =>
    val original = fixture.storage(config)
    started(original, base)
    val tokens = List.tabulate(3)(n => ConfiguredToken(UUID.randomUUID(), "a", s"synthetic-$n", List(Scope.Read), false, Wire.hash(s"synthetic-$n")))
    def declaration(configured: List[ConfiguredToken]): ArchiveDeclaration = new ArchiveDeclaration {
      def profiles: IndexProfileCatalog = base.profiles
      def users: List[DeclaredUser] = base.users
      def accountsEnabled: Boolean = base.accountsEnabled
      def tokens: List[ConfiguredToken] = configured
    }
    val bounds = UnitBounds(6, 6)
    val narrow = fixture.storage(fixture.db.store(ServerSuite.Limits.copy(unitDocuments = bounds.documents, unitIndexEntries = bounds.indexEntries)),
      config, Limits.production.copy(unit = bounds), UnitSeam.none)
    val before = (state(fixture), head(original))
    val failure = intercept[CommonFailure](started(narrow, declaration(tokens)))
    assertEquals(failure.failureClass, CommonClass.UnitTooLarge)
    assertEquals((state(fixture), head(original)), before)
    val within = tokens.take(2)
    assertEquals(started(narrow, declaration(within)), filled)
    val after = (state(fixture), head(original))
    assertEquals((after._1.keySet -- before._1.keySet).map(_._2), within.map(_.id.toString).toSet)
    assertEquals(after._2, before._2 + 1)
    assertEquals(started(narrow, declaration(within)), filled)
    assertEquals((state(fixture), head(original)), after)
  }}

  test("the production bounds of a unit: 25 000 documents and 100 000 index entries") {
    assertEquals((UnitBounds.production, Limits.production.unit), (UnitBounds(25000, 100000), UnitBounds.production))
  }

  test("a try with a deadline: one that is overdue before it begins is refused Unavailable and its work is not asked for; one that ends in time answers, its unit on a thread of its own and its seam told on its caller's; one cut at its deadline is told OutcomeUnknown while its unit goes on to its end, and the next unit runs after it") { MongoFixture { fixture =>
    val told = new ConcurrentLinkedQueue[String]
    val caller = Thread.currentThread()
    def here: String = if (Thread.currentThread() eq caller) "the caller's thread" else "another thread"
    val seam = new UnitSeam {
      def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = {
        told.add(s"$name asked on $here")
        unit => { told.add(s"$name run on $here"); work(unit) }
      }
      def left(name: String): Unit = { told.add(s"$name left on $here"); () }
      def part(part: StagedPart): Unit = ()
    }
    val storage = fixture.storage(fixture.store(), config, Limits.production, seam)
    assertEquals(started(storage, base), filled)
    def cut(body: => Any): (StorageFailureClass, Option[String]) = { val failure = intercept[StorageFailure](body); (failure.failureClass, failure.state) }
    assertEquals(cut(storage.within(Deadline.now - 1.milli, "try")(Users.enable(_, "b", false))), (StorageFailureClass.Unavailable, Some("deadline")))
    assertEquals((told.asScala.toList, enabled(storage)("b")), (Nil, true), "overdue before it began")
    assertEquals(storage.within(Deadline.now + 30.seconds, "try") { unit => Users.enable(unit, "b", false); "answered" }, "answered")
    assertEquals((told.asScala.toList, enabled(storage)("b")), (List("try asked on the caller's thread", "try run on another thread", "try left on the caller's thread"), false))
    told.clear()
    // The unit writes and then waits for the case, which lets it go on only after its caller was told.
    val (written, release) = (new CountDownLatch(1), new CountDownLatch(1))
    assertEquals(cut(storage.within(Deadline.now + 300.millis, "try") { unit => Users.enable(unit, "c", false); written.countDown(); release.await() }), (StorageFailureClass.OutcomeUnknown, Some("deadline")))
    assert(written.await(30, TimeUnit.SECONDS), "the unit of the try that was cut goes on")
    assertEquals((told.asScala.toList.filter(_.contains("left")), enabled(storage)("c")), (Nil, true), "the unit is open: nothing of it exists yet")
    release.countDown()
    // Units that may write run one at a time: this one runs when the unit of the try has ended, and reads what it wrote.
    assertEquals(storage.writing(Users.get(_, "c").map(_.enabled)), Some(false))
  }}

  test("a case stands around a named unit: the unit runs the work that its seam answers, and the seam is told once the unit has ended; a unit that fails tells its seam nothing and leaves nothing") { MongoFixture { fixture =>
    val events = mutable.ListBuffer.empty[String]
    val failing = new AtomicBoolean(false)
    val seam = new UnitSeam {
      def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = unit => {
        events += s"$name opened wrote=${unit.wrote}"
        val answer = work(unit)
        events += s"$name worked wrote=${unit.wrote}"
        if (failing.get) throw DomainError("test", "the seam fails the unit before its commit")
        answer
      }
      def left(name: String): Unit = { events += s"$name left"; () }
      def part(part: StagedPart): Unit = { events += s"part $part"; () }
    }
    val storage = fixture.storage(fixture.store(), config, Limits.production, seam)
    assertEquals(started(storage, base), filled)
    assertEquals(events.toList, Nil, "a start's unit has no name")
    assertEquals(storage.unit("disable") { unit => Users.enable(unit, "b", false); "answered" }, "answered")
    assertEquals(storage.unit("disable") { unit => Users.enable(unit, "b", false); "as asked" }, "as asked")
    assertEquals(events.toList, List("disable opened wrote=false", "disable worked wrote=true", "disable left", "disable opened wrote=false", "disable worked wrote=false", "disable left"))
    events.clear()
    failing.set(true)
    val before = (enabled(storage), epochs(storage), head(storage))
    assertEquals(code(storage.unit("enable")(Users.enable(_, "b", true))), "test")
    assertEquals(events.toList, List("enable opened wrote=false", "enable worked wrote=true"))
    assertEquals((enabled(storage), epochs(storage), head(storage)), before)
    storage.refusing(StagedPart.Pieces(Set(1, 2)))
    assertEquals(events.last, "part Pieces(Set(1, 2))")
  }}

  test("an independently reserved transfer target refuses start and ordinary writers without laying out or moving the head") { MongoFixture { fixture =>
    MongoTransferProtocolTest.reserveOnly(fixture.db).unsafeRunSync()
    val serving = fixture.storage(config)
    val before = (state(fixture), head(serving), fixture.collections)
    assertEquals(code(started(serving, base)), "transfer-reserved")
    assertEquals(code(put(serving, "ordinary", Doc("_id" -> Doc.text("refused")))), "transfer-reserved")
    assertEquals((state(fixture), head(serving), fixture.collections), before)
  }}

  test("an ordinary startup paused in its first writer cannot commit across a reservation of the same head") { MongoFixture { fixture =>
    val entered = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val serving = fixture.storage(config)
    val startedFirst = begun(started(serving, meanwhile(base) {
      entered.countDown()
      assert(release.await(30, TimeUnit.SECONDS))
    }))
    try {
      assert(entered.await(30, TimeUnit.SECONDS))
      val seam = new MongoTransfer.Seam {
        override def after(step: MongoTransfer.Step): Unit = if (step == MongoTransfer.Step.Reserve)
          throw chronicle.storage.transfer.TransferFailure(chronicle.storage.transfer.Refusal.Interrupted)
      }
      assertEquals(intercept[chronicle.storage.transfer.TransferFailure](MongoTransferProtocolTest.reserveOnly(fixture.db, seam).unsafeRunSync()).code,
        chronicle.storage.transfer.Refusal.Interrupted)
    } finally release.countDown()
    assertEquals(intercept[CommonFailure](outcome(startedFirst)).failureClass, CommonClass.ConflictWithWriter)
    assertEquals(code(started(fixture.storage(config), base)), "transfer-reserved")
    assertEquals(code(put(serving, "ordinary", Doc("_id" -> Doc.text("refused")))), "transfer-reserved")
    assertEquals(fixture.db.rows(Layout.collection.name), Vector.empty)
  }}

  test("an unknown first commit does not prove a serving layout for that handle") { MongoFixture { fixture =>
    val connection = new com.mongodb.ConnectionString(fixture.db.server.uri)
    val primaryPort = connection.getHosts.get(0).split(":")(1).toInt
    val proxy = new ponygirls.mongodb.CutProxy(primaryPort)
    val endpoint = MongoEndpoint(s"mongodb://127.0.0.1:${proxy.port}/?replicaSet=${connection.getRequiredReplicaSetName}&directConnection=true",
      fixture.db.name, None)
    val store = MongoStore.open(endpoint, ServerSuite.Limits.copy(commit = 2.seconds), "chronicle-test")
    try {
      val storage = fixture.storage(store, config, Limits.production, UnitSeam.none)
      proxy.arm(ponygirls.mongodb.CutProxy.Cut.BeforeCommit)
      assertEquals(intercept[StorageFailure](started(storage, base)).failureClass, StorageFailureClass.OutcomeUnknown)
      proxy.heal()
      // Settle the interrupted native transaction without letting this Chronicle handle learn from another writer.
      store.write(_ => ())
      assertEquals(head(storage), 0L)
      MongoTransferProtocolTest.reserveOnly(fixture.db).unsafeRunSync()
      assertEquals(code(put(storage, "ordinary", Doc("_id" -> Doc.text("refused")))), "transfer-reserved")
      assertEquals(fixture.db.rows(Layout.collection.name), Vector.empty)
    } finally { proxy.heal(); store.close(); proxy.close() }
  }}
}
