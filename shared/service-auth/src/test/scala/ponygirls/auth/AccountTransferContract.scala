package ponygirls.auth

import cats.effect.unsafe.implicits.global
import java.nio.file.Files
import java.sql.{Connection, DriverManager}
import java.time.{Clock, Instant}
import ponygirls.auth.sso.{IdentityKey, ProviderName, ProviderSignIn, RuleOutcome, SignInRefusal, StoredIdentity}
import scala.util.Using
import AccountTransferSupport.*

/** A store of account rows for a case of a migration: its storage, its rows for a migration read at one state, and a
  * piece of an import as one unit of work. */
trait AccountTransferStore {
  def storage: AccountStorage
  /** `work` over an export of the store's rows at one state. */
  def exporting[A](work: AccountExport => A): A
  /** One piece as one unit of work: kept whole, or refused and not kept at all. */
  def importing(records: Vector[AccountRecord]): Unit
  /** Sessions and tokens as given, stored in one unit by the store's own calls for a new row: for the rows that no
    * operation of the port writes (a session with an end, a token that configuration manages). */
  def storing(sessions: Vector[StoredSession], tokens: Vector[StoredToken]): Unit
}

/** The contract of the export and the import of the account rows between two stores, whatever keeps them: a corpus
  * written through the storage port on the first, exported, imported into the second, which holds nothing; then every
  * answer of the port is the same on both, and the import refuses what the rows refuse. A change of the stored rows
  * extends `AccountRecord`, the corpus and this contract in the same change. */
abstract class AccountTransferContract extends munit.FunSuite {
  override val munitTimeout = scala.concurrent.duration.Duration(180, "s")
  /** Two empty stores: the one that gives and the one that takes. */
  protected def withStores(body: (AccountTransferStore, AccountTransferStore) => Unit): Unit
  private val keys = Files.createTempDirectory("account-transfer-")
  override def afterAll(): Unit = Using.resource(Files.walk(keys))(_.sorted(java.util.Comparator.reverseOrder()).forEach(Files.delete(_)))

  private def all(source: AccountExport, limit: Int): Vector[Vector[AccountRecord]] = {
    def loop(after: Option[String], pieces: Vector[Vector[AccountRecord]]): Vector[Vector[AccountRecord]] = {
      val piece = source.records(after, limit)
      piece.next.fold(pieces :+ piece.records)(next => loop(Some(next), pieces :+ piece.records))
    }
    loop(None, Vector.empty)
  }
  private def refused(unit: => Unit): Option[AccountImportRefusal] = try { unit; None } catch { case AccountImportRefused(refusal) => Some(refusal) }

  test("the corpus exported in small pieces and imported: the second store answers every question of the port as the first does, a session and a token among them, a second factor with the same key, a lock for as long, the preferences with their epochs") {
    withStores { (first, second) =>
      val written = corpus(first.storage, vault(keys))
      val pieces = first.exporting(all(_, 3))
      assert(pieces.forall(_.size <= 3), pieces.map(_.size))
      val records = pieces.flatten
      // Every kind is there, each row once: two fingerprints and a tombstone; two sessions of password sign-ins and
      // three of provider sign-ins; two tokens; three imperative users with credentials of their own and three
      // without; an invitation; three preferences; four identities.
      assertEquals(AccountRecord.Kinds.map(kind => kind -> records.count(_.kind == kind)), Vector(AccountRecord.Fingerprints -> 3, AccountRecord.Sessions -> 5, AccountRecord.Tokens -> 2,
        AccountRecord.ImperativeUsers -> 6, AccountRecord.Enrollments -> 1, AccountRecord.Preferences -> 3, AccountRecord.Identities -> 4))
      // The four identities: of an account, of an application, of a declared user (no account), and one denied.
      assertEquals(records.collect { case record: AccountRecord.Identity => (record.row.account, record.row.outcome) }.toSet,
        Set[(Option[String], RuleOutcome)]((Some("olga"), RuleOutcome.Admit), (Some("quinn"), RuleOutcome.Review), (None, RuleOutcome.Admit), (Some("ruth"), RuleOutcome.Deny)))
      assertEquals(records.distinct.size, records.size)
      assertEquals(records.map(_.kind), records.map(_.kind).sortBy(AccountRecord.Kinds.indexOf))
      // The same rows from the same positions, whatever the pieces' size, and no record tells what it holds.
      assertEquals(first.exporting(all(_, 3)), pieces)
      assertEquals(first.exporting(all(_, 1000)).flatten, records)
      assert(records.forall(_.toString.matches("AccountRecord\\([a-z-]+,<redacted>\\)")), records.map(_.toString))
      pieces.foreach(second.importing)
      // What the second store holds is what was given.
      assertEquals(second.exporting(all(_, 1000)).flatten.toSet, records.toSet)
      val expected = answers(first.storage, written)
      val found = answers(second.storage, written)
      expected.zip(found).foreach((source, target) => assertEquals(target, source))
      assertEquals(found.size, expected.size)
      // The answers are of a corpus that is there: the session and the kept token are live, the signed-out session,
      // the removed user's and the revoked token are not; the counter locks the account at first and not a minute on.
      val answer = found.toMap
      assertEquals(answer("sessions").asInstanceOf[Vector[(String, Option[AccountCredential])]].map((name, credential) => name -> credential.map(_.userId)),
        Vector("alice" -> Some("alice"), "carol" -> None, "ivan" -> Some("ivan"), "signed out" -> None))
      assertEquals(answer("tokens as bearers").asInstanceOf[Vector[(String, Option[AccountCredential])]].map((name, credential) => name -> credential.map(_.userId)),
        Vector("kept" -> Some("alice"), "revoked" -> None))
      def locked(name: String): Map[String, Boolean] = answer(name).asInstanceOf[Either[String, Vector[ListedAccount]]].toOption.get.flatMap(account => account.imperative.map(account.id -> _.locked)).toMap
      val unlocked = Vector("dora", "petra", "olga", "quinn", "ruth").map(_ -> false).toMap
      assertEquals((locked(LockedListing), locked(OpenListing)), (unlocked + ("ivan" -> true), unlocked + ("ivan" -> false)))
      // Provider sign-in on the second store finds what the first one left: the identity's account by the instant that
      // binds the two rows, the application, the declared user; and a new identity gets a name of its own.
      assertEquals(Vector(AdmittedSignIn, WaitingSignIn, AssignedSignIn, DeniedSignIn, FirstSignIn).map(answer), Vector[Any](
        Right(("established", "olga", false)), Right(ProviderSignIn.Waiting("quinn", created = false, byRule = true)), Right(("established", "alice", false)),
        Right(ProviderSignIn.Refused(SignInRefusal.Denied, Some("ruth"))), Right(("established", "olga-2", true))))
      assertEquals(answer("a sign-in with the second factor").asInstanceOf[Either[String, AccountUser]].map(_.id), Right("ivan"))
      assert(answer("the same code again").asInstanceOf[Either[String, AccountUser]].isLeft)
      assertEquals(answer("preferences").asInstanceOf[Vector[(String, IndexingPreference)]].toMap.view.mapValues(_.epoch).toMap, Map("alice" -> 3L, "ivan" -> 1L, "bot" -> 0L, "carol" -> 0L, "nobody" -> 0L))
    }
  }

  test("an import keeps what the rows keep unique and replaces nothing: a second row under a stored key is refused, of every kind, and so is a row the rows refuse; a refused piece leaves no row") {
    withStores { (first, second) =>
      corpus(first.storage, vault(keys))
      val records = first.exporting(all(_, 1000)).flatten
      second.importing(records)
      val held = second.exporting(all(_, 1000)).flatten
      // Each row again, alone and behind a row that would be new: its key is taken.
      records.foreach(record => assertEquals(refused(second.importing(Vector(record))), Some(AccountImportRefusal.Duplicate), record.kind))
      assertEquals(second.exporting(all(_, 1000)).flatten, held)
      withStores { (_, third) =>
        // In one piece: the row before the duplicate is not kept either.
        assertEquals(refused(third.importing(records :+ records.head)), Some(AccountImportRefusal.Duplicate))
        assertEquals(third.exporting(all(_, 1000)).flatten, Vector.empty)
        // Rows under a key of another row: a session of another digest with a stored id, a token of another id with a stored digest.
        val session = records.collectFirst { case record: AccountRecord.Session => record.row }.get
        val token = records.collectFirst { case record: AccountRecord.Token => record.row }.get
        third.importing(records)
        assertEquals(refused(third.importing(Vector(new AccountRecord.Session(session.copy(digest = "0" * 64))))), Some(AccountImportRefusal.Duplicate))
        assertEquals(refused(third.importing(Vector(new AccountRecord.Token(token.copy(id = "issued-another"))))), Some(AccountImportRefusal.Duplicate))
        // Rows the tables refuse: a digest that is none, a user id outside the pattern, a preference under a key that is none.
        val user = records.collectFirst { case record: AccountRecord.Imperative => record.row }.get
        assertEquals(refused(third.importing(Vector(new AccountRecord.Session(session.copy(id = "session-new", digest = "not a digest"))))), Some(AccountImportRefusal.Invalid))
        assertEquals(refused(third.importing(Vector(new AccountRecord.Imperative(user.copy(id = "Not A Name"))))), Some(AccountImportRefusal.Invalid))
        assertEquals(refused(third.importing(Vector(new AccountRecord.Preference(IndexingService.Haystack, "no key", IndexingPreference.inherited)))), Some(AccountImportRefusal.Invalid))
        // An identity under a key that is free, of an account outside the username pattern, and one whose key the rows refuse.
        val identity = records.collectFirst { case record: AccountRecord.Identity => record.row }.get
        val free = identity.copy(key = identity.key.copy(subject = "subject-free"))
        assertEquals(refused(third.importing(Vector(new AccountRecord.Identity(free.copy(account = Some("Not A Name")))))), Some(AccountImportRefusal.Invalid))
        assertEquals(refused(third.importing(Vector(new AccountRecord.Identity(identity.copy(key = identity.key.copy(subject = "subject\u0007free")))))), Some(AccountImportRefusal.Invalid))
        assertEquals(third.exporting(all(_, 1000)).flatten.toSet, records.toSet)
      }
    }
  }

  test("a session's end, a token's scopes and whether configuration manages it are carried exactly: the rows the second store holds are the rows given, value by value, and it answers of them as the first does; a record of a row that differs in one of these values is another record") {
    val hash = ponygirls.auth.Password.hash(AccountTransferSupport.Password.toCharArray)
    val users = Vector(AccountUser("alice", "human", "Alice", Some("alice"), Some(hash), true, AccountOrigin.Declarative))
    val declared = DeclaredDirectory(users, Set.empty)
    val at = Instant.parse("2001-02-03T04:05:06.789012Z")
    def session(name: String, end: Option[Instant]): (String, StoredSession) = {
      val secret = Secrets.generate()
      secret -> StoredSession(s"session-$name", "alice", Secrets.digest(secret), Secrets.digest(hash), end)
    }
    def token(id: String, scopes: Vector[String], managed: Boolean, revoked: Boolean = false): (String, StoredToken) = {
      val secret = Secrets.generate()
      secret -> StoredToken(id, "alice", Secrets.digest(secret), s"Name of $id", at, revoked, scopes, managed)
    }
    // An end long past and one far ahead by every store's clock, to the microsecond, and none.
    val sessions = Vector(session("ended", Some(at)), session("lasting", Some(Instant.parse("2999-12-31T23:59:59.999999Z"))), session("endless", None))
    // Scopes in an order that is not sorted, with a text an array's or a JSON text's form quotes; managed and not, each also revoked.
    val tokens = Vector(token("issued-scoped", Vector("write", "read", "a b,c\"{}\\", "Raw"), managed = false), token("managed-read", Vector("read"), managed = true),
      token("managed-revoked", Vector("raw", "read"), managed = true, revoked = true), token("issued-plain", AccountScopes.Api, managed = false),
      token("issued-revoked", Vector("read", "write"), managed = false, revoked = true))
    def rows(store: AccountTransferStore): (Set[StoredSession], Set[StoredToken]) = {
      val records = store.exporting(all(_, 1000)).flatten
      (records.collect { case record: AccountRecord.Session => record.row }.toSet, records.collect { case record: AccountRecord.Token => record.row }.toSet)
    }
    def answers(storage: AccountStorage): Any = storage.read { store =>
      (sessions.map((secret, row) => row.id -> store.browser(users, secret).map(_.tokenId)), tokens.map((secret, row) => row.id -> store.bearer(users, secret).map(_.tokenId)),
        store.tokens("alice"))
    }.unsafeRunSync()
    withStores { (first, second) =>
      first.storage.transaction(_.installDeclared(declared, users)).unsafeRunSync()
      first.storing(sessions.map(_._2), tokens.map(_._2))
      assertEquals(rows(first), (sessions.map(_._2).toSet, tokens.map(_._2).toSet), "the first store's export does not give the rows as they were stored")
      first.exporting(all(_, 2)).foreach(second.importing)
      assertEquals(rows(second), (sessions.map(_._2).toSet, tokens.map(_._2).toSet), "the second store does not hold the rows given")
      assertEquals(second.exporting(all(_, 1000)).flatten.toSet, first.exporting(all(_, 1000)).flatten.toSet)
      val expected = answers(first.storage)
      assertEquals(answers(second.storage), expected)
      // The answers are of rows that are there: the session past its end is none, the others are live; a token
      // authenticates unless it is revoked; each is listed with its own scopes and as issued or configured.
      assertEquals(expected, (Vector("session-ended" -> None, "session-lasting" -> Some("session-lasting"), "session-endless" -> Some("session-endless")),
        Vector("issued-scoped" -> Some("issued-scoped"), "managed-read" -> Some("managed-read"), "managed-revoked" -> None, "issued-plain" -> Some("issued-plain"), "issued-revoked" -> None),
        Vector("issued-plain", "issued-scoped", "managed-read", "issued-revoked", "managed-revoked").map { id =>
          val row = tokens.map(_._2).find(_.id == id).get
          AccountToken(id, row.name, if (row.managed) "configured" else "issued", Some(at.toString), row.revoked, row.scopes)
        }))
    }
    // A record is its row's every value: one that differs in an end, in a scope, in the order of two scopes or in
    // `managed` alone is another record, with another fingerprint (by which a migration compares two stores).
    val (endless, plain) = (sessions.last._2, tokens(3)._2)
    val others = Vector[(AccountRecord, AccountRecord)](
      new AccountRecord.Session(endless) -> new AccountRecord.Session(endless.copy(expiresAt = Some(at))),
      new AccountRecord.Session(endless.copy(expiresAt = Some(at))) -> new AccountRecord.Session(endless.copy(expiresAt = Some(at.plusNanos(1000)))),
      new AccountRecord.Token(plain) -> new AccountRecord.Token(plain.copy(managed = true)),
      new AccountRecord.Token(plain) -> new AccountRecord.Token(plain.copy(scopes = Vector("api", "read"))),
      new AccountRecord.Token(plain.copy(scopes = Vector("read", "raw"))) -> new AccountRecord.Token(plain.copy(scopes = Vector("raw", "read"))),
      new AccountRecord.Token(plain.copy(scopes = Vector("a", "b"))) -> new AccountRecord.Token(plain.copy(scopes = Vector("a,b"))))
    others.foreach((one, other) => assert(one != other && !java.util.Arrays.equals(one.fingerprint, other.fingerprint), s"two rows of ${one.kind} that differ are one record"))
    assertEquals(new AccountRecord.Token(plain), new AccountRecord.Token(plain.copy()))
  }

  test("the record of an identity holds every value of its row: rows that differ in one value, or hold two values under each other's name, are different records") {
    val row = StoredIdentity(IdentityKey(ProviderName.parse("acme").get, "tenant-one", "subject-one"), Some("olga"), Some("olga.k"), Some("Olga K"), Some("olga@example.org"),
      RuleOutcome.Review, Some("guests"), Instant.parse("2026-01-02T03:04:05.678901Z"), Instant.parse("2026-02-03T04:05:06.789012Z"))
    val others = Vector(row.copy(key = row.key.copy(provider = ProviderName.parse("acme-2").get)), row.copy(key = row.key.copy(scope = "tenant-two")),
      row.copy(key = row.key.copy(subject = "subject-two")), row.copy(key = IdentityKey(row.key.provider, "tenant-onesubject-", "one")), row.copy(account = None),
      row.copy(account = Some("olga-2")), row.copy(login = None), row.copy(name = None), row.copy(email = None), row.copy(login = row.name, name = row.login),
      row.copy(outcome = RuleOutcome.Admit), row.copy(rule = None), row.copy(rule = Some("staff")), row.copy(createdAt = row.createdAt.plusNanos(1000)),
      row.copy(checkedAt = row.checkedAt.plusNanos(1000)), row.copy(createdAt = row.checkedAt, checkedAt = row.createdAt))
    assertEquals((row +: others).map(new AccountRecord.Identity(_): AccountRecord).distinct.size, others.size + 1)
    assertEquals(new AccountRecord.Identity(row.copy()): AccountRecord, new AccountRecord.Identity(row))
  }

  test("an export of a store without a row is one empty piece after the other, and the preferences of another service are not this service's") {
    withStores { (first, second) =>
      assertEquals(first.exporting(all(_, 10)).flatten, Vector.empty)
      first.storage.transaction { store =>
        store.indexing(IndexingService.Manure, Policy).setChoice("alice", IndexingChoice.Disable)
        store.indexing(IndexingService.Haystack, Policy).setChoice("bot", IndexingChoice.Disable)
      }.unsafeRunSync()
      val records = first.exporting(all(_, 10)).flatten
      assertEquals(records.map(_.kind), Vector(AccountRecord.Preferences))
      second.importing(records)
      assertEquals(second.storage.transaction(store => (store.indexing(IndexingService.Haystack, Policy).get("bot"), store.indexing(IndexingService.Manure, Policy).get("alice"))).unsafeRunSync(),
        (IndexingPreference(IndexingChoice.Disable, IndexingChoice.Inherit, 1L), IndexingPreference.inherited))
    }
  }

  test("a token's creation time is carried as the instant the first store holds, to the microsecond and at any date: the first instant of the year 1, the year 1000, either side of 15 October 1582, where a calendar changes, and now; the export gives that instant, and both stores list the token with it") {
    // As PostgreSQL writes them, by the Gregorian calendar at every date: `java.sql.Timestamp` takes a date before
    // 15 October 1582 by the Julian one, and each of the first four for another instant.
    val times = Vector("0001-01-01T00:00:00Z", "1000-06-15T12:34:56.789012Z", "1582-10-04T23:59:59.999999Z", "1582-10-14T23:59:59.999999Z", "1582-10-15T00:00:00Z",
      "2026-12-03T18:07:19.123456Z").map(Instant.parse)
    val tokens = times.zipWithIndex.map((at, index) => StoredToken(s"issued-$index", "alice", Secrets.digest(s"synthetic-token-$index"), s"Created at $at", at, false, AccountScopes.Api, false))
    withStores { (first, second) =>
      first.storing(Vector.empty, tokens)
      val exported = first.exporting(all(_, 1000)).flatten.collect { case record: AccountRecord.Token => record.row }
      first.exporting(all(_, 4)).foreach(second.importing)
      def listed(store: AccountTransferStore): Vector[String] = {
        val listing = store.storage.read(_.tokens("alice")).unsafeRunSync().map(token => token.id -> token.createdAt).toMap
        tokens.map(row => listing.get(row.id).fold("not listed")(_.getOrElse("no creation time")))
      }
      // What each answers for the tokens, in their order.
      val answered = Vector[(String, Vector[String])](
        "the export of the first store" -> tokens.map(row => exported.find(_.id == row.id).fold("no record")(_.createdAt.toString)),
        "the listing of the first store" -> listed(first),
        "the listing of the second store" -> listed(second))
      val differing = for { (what, answers) <- answered; (at, answer) <- times.zip(answers) if answer != at.toString } yield s"$what: $answer for the token created at $at"
      assertEquals(differing, Vector.empty)
    }
  }
}

/** The in-memory storage as a store of a migration. */
final class MemoryTransferStore extends AccountTransferStore {
  val storage: MemoryAccountStorage = new MemoryAccountStorage(Clock.systemUTC())
  def exporting[A](work: AccountExport => A): A = work(storage.exported(IndexingService.Haystack))
  def importing(records: Vector[AccountRecord]): Unit = storage.imported(records)
  def storing(sessions: Vector[StoredSession], tokens: Vector[StoredToken]): Unit = storage.imported(sessions.map(new AccountRecord.Session(_)) ++ tokens.map(new AccountRecord.Token(_)))
}
final class MemoryToMemoryAccountTransferSuite extends AccountTransferContract {
  protected def withStores(body: (AccountTransferStore, AccountTransferStore) => Unit): Unit = body(new MemoryTransferStore, new MemoryTransferStore)

  /** A call on a thread of its own, and what it answered when it ended. */
  private final class Call[A](name: String, work: => A) {
    private val result = new java.util.concurrent.atomic.AtomicReference(Option.empty[Either[Throwable, A]])
    private val thread = new Thread(() => result.set(Some(try Right(work) catch { case failure: Throwable => Left(failure) })), name)
    thread.setDaemon(true)
    thread.start()
    /** Whether the call waits for a lock that `owner` holds. */
    def waitsFor(owner: Thread): Boolean = {
      val info = java.lang.management.ManagementFactory.getThreadMXBean.getThreadInfo(thread.threadId())
      info != null && info.getThreadState == Thread.State.BLOCKED && info.getLockOwnerId == owner.threadId()
    }
    def ended: Boolean = result.get.nonEmpty
    def answer: Either[Throwable, A] = { thread.join(); result.get.get }
  }
  /** A unit of work held open where a case wants it: `open` runs `work` in the unit (a transaction of the storage, or a
    * unit of a lock), which stays open until [[end]]; `thread` is the unit's. */
  private final class Held[A](open: (=> Unit) => A) {
    private val entered = new java.util.concurrent.CountDownLatch(1)
    private val release = new java.util.concurrent.CountDownLatch(1)
    private val owner = new java.util.concurrent.atomic.AtomicReference[Thread]
    private val unit = new Call("held unit", open { owner.set(Thread.currentThread()); entered.countDown(); release.await() })
    entered.await()
    def thread: Thread = owner.get
    /** Lets the unit end; what it answered. A case calls it again on its way out, so that a failed case leaves no unit
      * open. */
    def end(): Either[Throwable, A] = { release.countDown(); unit.answer }
    /** Until each call waits for a lock the unit's thread holds, or has ended: a state each reaches by itself. Which of
      * the two it is, the case asserts. */
    def settled(calls: Call[?]*): Unit = {
      val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(60)
      while (!calls.forall(call => call.waitsFor(thread) || call.ended)) {
        if (System.nanoTime() > deadline) { release.countDown(); fail("a call neither waited for the open unit nor ended") }
        Thread.sleep(1)
      }
    }
  }
  private def preference(storage: MemoryAccountStorage, owner: String): Unit =
    storage.transaction(store => { store.indexing(IndexingService.Haystack, Policy).setChoice(owner, IndexingChoice.Disable); () }).unsafeRunSync()
  private def rows(storage: MemoryAccountStorage): Vector[AccountRecord] = storage.exported(IndexingService.Haystack).records(None, 100).records

  // The storage's snapshot and its import run under the lock of its units of work, whichever lock that is. Each case
  // holds a unit open by latches and asks from other threads: a call that took another lock would not wait, and would
  // read the rows of the open unit, or write beside it.
  test("the in-memory storage's export, its emptiness and an import wait for a transaction that is open: the export and the emptiness are then of the rows as it left them, none when it was refused, and the import is one transaction after it") {
    val giving = new MemoryAccountStorage(Clock.systemUTC())
    preference(giving, "bot")
    val records = rows(giving)
    assertEquals(records.map(_.kind), Vector(AccountRecord.Preferences))

    // A transaction that wrote a row and is refused in the end: nothing of it is kept.
    val storage = new MemoryAccountStorage(Clock.systemUTC())
    val refused = new IllegalStateException("the open transaction is refused")
    val open = new Held[Unit](hold => storage.transaction[Unit] { store =>
      store.indexing(IndexingService.Haystack, Policy).setChoice("alice", IndexingChoice.Disable)
      hold
      throw refused
    }.unsafeRunSync())
    try {
      val exporting = new Call("export", rows(storage))
      val empty = new Call("emptiness", storage.holdsNothing)
      open.settled(exporting, empty)
      assertEquals((exporting.waitsFor(open.thread), empty.waitsFor(open.thread)), (true, true), "the export and the emptiness wait for the open transaction")
      assertEquals(open.end(), Left(refused))
      assertEquals((exporting.answer, empty.answer), (Right(Vector.empty), Right(true)))
    } finally { open.end(); () }

    // A transaction that is kept, and an import of a row under the key it wrote: the import waits, and is then refused
    // as a second row under a stored key, which it could not be before the transaction ended.
    val kept = new Held[Unit](hold => storage.transaction[Unit] { store =>
      store.indexing(IndexingService.Haystack, Policy).setChoice("bot", IndexingChoice.Disable)
      hold
    }.unsafeRunSync())
    try {
      val importing = new Call("import", storage.imported(records))
      kept.settled(importing)
      assertEquals(importing.waitsFor(kept.thread), true, "the import waits for the open transaction")
      assertEquals(kept.end(), Right(()))
      assertEquals(importing.answer, Left(AccountImportRefused(AccountImportRefusal.Duplicate)))
      assertEquals(rows(storage), records)
    } finally { kept.end(); () }
  }

  test("under a composition's lock the in-memory storage's export, its emptiness and an import wait for a unit of the composition that is none of the storage's, and the import then writes as one transaction") {
    val giving = new MemoryAccountStorage(Clock.systemUTC())
    preference(giving, "bot")
    val records = rows(giving)
    val monitor = MemoryMonitor.alone()
    val storage = new MemoryAccountStorage(Clock.systemUTC(), fingerprints => fingerprints, monitor)
    // A unit of another store of the composition, as a chat unit is one: it holds the lock and opens no unit here.
    val other = new Held[Boolean](hold => monitor.unit { hold; storage.held.activeImperativeUsers() == 0 })
    try {
      val exporting = new Call("export", rows(storage))
      val empty = new Call("emptiness", storage.holdsNothing)
      val importing = new Call("import", storage.imported(records))
      other.settled(exporting, empty, importing)
      assertEquals(Vector(exporting, empty, importing).map(_.waitsFor(other.thread)), Vector(true, true, true), "each waits for the composition's unit")
      assertEquals(other.end(), Right(true))
      assertEquals(importing.answer, Right(()))
      // The export and the emptiness ran before the import or after it, in the lock's order, each of one state: all of
      // the piece or none of it.
      assert(exporting.answer == Right(Vector.empty) || exporting.answer == Right(records), "the export is of the rows before the import or after it")
      assert(empty.answer.isRight, "the emptiness was answered")
      assertEquals((rows(storage), storage.holdsNothing), (records, false))
    } finally { other.end(); () }
  }

  // The refusal of a unit of the storage inside an open one, for an import (from the review of slice B2): one thread
  // and no latch, the import asked by the work of the transaction that is open. Under the storage's lock alone the
  // import would run inside that transaction, on its thread, and its rows would be kept with the transaction's.
  test("an import asked inside an open transaction of the in-memory storage is refused there, and no row of its piece is kept: the transaction goes on and keeps what it wrote itself, and the same piece is taken once it has ended") {
    val giving = new MemoryAccountStorage(Clock.systemUTC())
    preference(giving, "bot")
    val records = rows(giving)
    assertEquals(records.map(_.kind), Vector(AccountRecord.Preferences))
    val storage = new MemoryAccountStorage(Clock.systemUTC())
    // No assertion inside the transaction's work: what the import did there is taken out of it and judged afterwards.
    val asked = storage.transaction { store =>
      store.indexing(IndexingService.Haystack, Policy).setChoice("alice", IndexingChoice.Disable)
      try { storage.imported(records); Right(()) } catch { case failure: Throwable => Left(failure) }
    }.unsafeRunSync()
    asked match {
      case Left(failure: IllegalStateException) => assertEquals(failure.getMessage, "nested transaction")
      case other => fail(s"an import inside an open transaction of the storage was not refused as a unit inside a unit: $other")
    }
    // The transaction has ended: it kept its own row, and the storage holds no row of the piece.
    val held = rows(storage)
    assertEquals(held.size, 1)
    assertEquals(held.filter(records.contains), Vector.empty)
    assertEquals(storage.transaction(store => Vector("alice", "bot").map(store.indexing(IndexingService.Haystack, Policy).get)).unsafeRunSync(),
      Vector(IndexingPreference(IndexingChoice.Disable, IndexingChoice.Inherit, 1L), IndexingPreference.inherited))
    storage.imported(records)
    assertEquals(rows(storage).toSet, (held ++ records).toSet)
  }
}

/** The shared PostgreSQL tables as the store that gives: `SharedAccountStorage` over a connection for each unit of
  * work, and the export on one connection in a transaction that only reads at one snapshot, as a migration reads. The
  * tables are emptied before and after each case; they take no import. */
final class PostgresToMemoryAccountTransferSuite extends AccountTransferContract {
  private def connect(): Connection = {
    val jdbc = sys.env.getOrElse("ACCOUNT_TEST_JDBC",
      fail("PostgreSQL required: run shared/service-auth/scripts/test-postgres.sh or nix/tests/shared-jvm.sh, which own the database and set ACCOUNT_TEST_JDBC"))
    val connection = DriverManager.getConnection(jdbc, "account_test", "synthetic-test-password")
    connection.setAutoCommit(false)
    connection
  }
  private def committed[A](work: Connection => A): A = Using.resource(connect()) { c =>
    try { val result = work(c); c.commit(); result } catch { case failure: Throwable => c.rollback(); throw failure }
  }
  private def empty(): Unit = committed { c =>
    Using.resource(c.createStatement())(_.execute("""TRUNCATE ponygirls_imperative_users,ponygirls_imperative_enrollments,
      ponygirls_account_users,ponygirls_account_sessions,ponygirls_account_tokens,ponygirls_indexing_preferences,
      ponygirls_account_identities"""))
    ()
  }
  private object Tables extends AccountTransferStore {
    val storage: AccountStorage = new SharedAccountStorage(new ConnectionTransactions {
      def afterCommit(failure: Throwable): Boolean = false
      def transaction[A](work: Connection => A): cats.effect.IO[A] = cats.effect.IO.blocking(committed(work))
    }, (_, fingerprints) => fingerprints)
    def exporting[A](work: AccountExport => A): A = committed { c =>
      Using.resource(c.createStatement())(_.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY"))
      assert(AccountExportSql.current(c))
      work(AccountExportSql.on(c, IndexingService.Haystack))
    }
    def importing(records: Vector[AccountRecord]): Unit = throw new UnsupportedOperationException("the shared tables take no import")
    def storing(sessions: Vector[StoredSession], tokens: Vector[StoredToken]): Unit = committed { c =>
      val rows = new PostgresAccounts(c)
      sessions.foreach(rows.insertSession)
      tokens.foreach(rows.insertToken)
    }
  }
  protected def withStores(body: (AccountTransferStore, AccountTransferStore) => Unit): Unit = {
    committed { c => AccountSql.initialize(c); ImperativeAccountSql.initialize(c); IndexingPreferenceSql.initialize(c) }
    empty()
    try body(Tables, new MemoryTransferStore) finally empty()
  }

  test("the export tells a layout this code does not read, and changes nothing: tables at another version, tables that are not there") {
    committed { c => AccountSql.initialize(c); ImperativeAccountSql.initialize(c); IndexingPreferenceSql.initialize(c) }
    def current(change: String): Boolean = Using.resource(connect()) { c =>
      try { Using.resource(c.createStatement())(_.execute(change)); AccountExportSql.current(c) } finally c.rollback()
    }
    assertEquals(current("SELECT 1"), true)
    assertEquals(current("UPDATE ponygirls_account_schema SET version=1"), false)
    assertEquals(current("UPDATE ponygirls_imperative_schema SET version=2"), false)
    assertEquals(current("DROP TABLE ponygirls_indexing_preferences"), false)
    assertEquals(current("DROP TABLE ponygirls_imperative_schema"), false)
  }

  test("the export tells tables of account schema 2 that lack a column this code reads, as an older binary leaves them: not current, whichever of the three columns is absent, and nothing is changed") {
    committed { c => AccountSql.initialize(c); ImperativeAccountSql.initialize(c); IndexingPreferenceSql.initialize(c) }
    def current(change: String): Boolean = Using.resource(connect()) { c =>
      try { Using.resource(c.createStatement())(_.execute(change)); AccountExportSql.current(c) } finally c.rollback()
    }
    assertEquals(current("SELECT 1"), true)
    assertEquals(current("ALTER TABLE ponygirls_account_tokens DROP COLUMN scopes"), false)
    assertEquals(current("ALTER TABLE ponygirls_account_tokens DROP COLUMN managed"), false)
    assertEquals(current("ALTER TABLE ponygirls_account_sessions DROP COLUMN expires_at"), false)
    assertEquals(current("ALTER TABLE ponygirls_account_tokens DROP COLUMN scopes, DROP COLUMN managed; ALTER TABLE ponygirls_account_sessions DROP COLUMN expires_at"), false)
    // A column of the name on another table is not the tables' column.
    assertEquals(current("ALTER TABLE ponygirls_account_sessions DROP COLUMN expires_at; ALTER TABLE ponygirls_account_users ADD COLUMN expires_at timestamptz"), false)
    assertEquals(current("SELECT 1"), true)
  }
}
