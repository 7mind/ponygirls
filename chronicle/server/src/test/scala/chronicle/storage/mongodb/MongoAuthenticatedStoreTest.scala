package chronicle.storage.mongodb

import cats.effect.{Deferred, IO, Ref}
import cats.effect.std.Queue
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesCollection.Namespace.{Heads, Pieces}
import chronicle.api.*
import chronicle.plugins.StoreLaunch.Command
import chronicle.plugins.StoreModules
import chronicle.storage.mongodb.MongoCollectionControl as Control
import chronicle.storage.mongodb.MongoOwnedRoleFixture.{Principal, Privilege, Statement}
import distage.{Module, ModuleDef}
import io.circe.Json
import izumi.logstage.api.Log
import izumi.logstage.api.logger.LogSink
import java.io.{ByteArrayOutputStream, OutputStream, PrintStream, PrintWriter, StringWriter}
import java.lang.management.ManagementFactory
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import ponygirls.mongodb.{MongoFailure, ServerSuite}
import ponygirls.retrieval.mongodb.MongoRetrieval
import ponygirls.runtime.RuntimeFailure
import ponygirls.runtime.StartFailure.unstage
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** Chronicle's MongoDB store against a server that ENFORCES authentication ([[MongoOwnedRoleFixture]]: a key file and
  * `--auth`, a private replica set the suite owns), through the product's own doors: the launcher that serves a native
  * configuration and the strict command, each with a login read from a file. The server the runner owns for the other suites
  * runs without authentication and is not used here.
  *
  * Every principal is a user of the deployment's `admin` database with a role that the fixture's administrator made; the
  * administrator only makes users and roles, reads back what the product left, and changes a role between two turns. What the
  * store does it does as its principal: the server's own profiler names the user of each statement.
  *
  * A refusal is told by its type and its code. No password, user name or key is printed: a case compares booleans
  * ([[MongoOwnedRoleFixture.exposes]]) over the process line, the failure's text with its causes, the logged warnings and what
  * the process wrote to its output. */
final class MongoAuthenticatedStoreTest extends ServerSuite {
  import MongoSelectedFixture.{command, config, serve}
  import PiecesPreparationContract.{Owner, request, rows}

  private val owned = new Fixture[MongoOwnedRoleFixture]("owned MongoDB with authentication enforced") {
    private var held: MongoOwnedRoleFixture = null
    def apply(): MongoOwnedRoleFixture = held
    override def beforeAll(): Unit = { held = MongoOwnedRoleFixture.start() }
    override def afterAll(): Unit = if (held != null) held.close()
  }
  override def munitFixtures = List(owned)
  private def server: MongoOwnedRoleFixture = owned()

  private val interval = 7.seconds
  private val readWriteAdmin = List("readWrite", "dbAdmin")
  /** What a principal that lacks `remove` of one collection holds beside it: the actions of the built-in roles except `remove`. */
  private val everythingButRemove = List("find", "insert", "update", "killCursors", "listIndexes", "listCollections", "collStats", "dbStats",
    "createCollection", "createIndex", "dropIndex", "collMod")
  private val query = SearchQuery("finding", SearchMode.Lexical, SearchFilter(None, None, None, None, Nil), 10, 0)
  private val privateDirectory = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))

  private def timed(name: String)(run: => Unit): Unit = {
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val start = System.nanoTime()
    try run finally
      println(f"MongoDB authenticated store $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }

  /** What a login offers: a user, the file of its password and the database the user is defined in. */
  private final case class Offered(user: String, passwordFile: Path, source: String)
  private def offered(principal: Principal): Offered = Offered(principal.user, principal.passwordFile, principal.source)

  /** The native configuration of a store on the owned server, declared as the dispatch's own cases declare it. Only the
    * fixture's directory holds it (mode 0600). */
  private def configFile(base: Config, database: String, login: Option[Offered]): String = {
    val jdbc = List("jdbcUrl", "databaseUser", "databasePasswordFile", "databaseLimits")
    val section = List("url" -> Json.fromString(server.url), "database" -> Json.fromString(database)) ++
      login.toList.flatMap(who => List("user" -> Json.fromString(who.user), "passwordFile" -> Json.fromString(who.passwordFile.toString), "authSource" -> Json.fromString(who.source)))
    val content = IdentityCases.json(base, IdentityCases.declared(base)).mapObject { fields =>
      jdbc.foldLeft(fields)((obj, name) => obj.remove(name))
        .add("storage", Json.fromString("mongodb"))
        .add("mongodb", Json.obj(section*))
        .add("search", Json.obj("index" -> Json.fromString("shared"), "indexDeadlineMs" -> Json.fromInt(5000)))
    }
    server.file("store-" + UUID.randomUUID() + ".json", content.noSpaces).toString
  }

  private def chain(error: Throwable): List[Throwable] = Iterator.iterate(error)(_.getCause).takeWhile(_ != null).take(16).toList

  /** What the process says of a refused start: its stage, the code of the one line it prints, the type of the cause, the store's
    * own code and the server's number where the cause is the store's failure, and every text that carries the failure. */
  private final case class Refusal(stage: String, code: String, cause: Throwable, store: Option[(String, Option[Int])], line: String, texts: String)
  private def refusal(error: Throwable): Refusal = {
    val (stage, _, cause) = unstage(error)
    val line = Main.failureLine(error)
    val written = new StringWriter
    error.printStackTrace(new PrintWriter(written))
    Refusal(stage, "code=([a-z0-9-]+)".r.findFirstMatchIn(line).fold("")(_.group(1)), cause,
      chain(cause).collectFirst { case failure: MongoFailure => failure.code -> failure.server }, line, written.toString)
  }

  private val production: Module = StoreModules.production ++ new ModuleDef { make[MongoDarkDispatchTest.Root] }
  /** A serving that listens is a failure of the case: nothing of a refused standing may serve. */
  private val neverServing = new MongoDarkDispatch.Hooks[MongoDarkDispatchTest.Root](_ => IO.unit,
    (_, _) => IO.raiseError(new IllegalStateException("a refused standing served")))

  /** A start that is refused at the launcher: what the store raised, by its type and its own failure, and the text of it. */
  private def launched(path: String): (Refusal, String) = {
    val (ran, output) = captured(serve(path).use(_ => IO.unit).attempt.unsafeRunSync())
    ran.fold(refusal, _ => fail("a refused start served")) -> output
  }
  /** The same start at the dark dispatch: the process's answer of it, the one line and its code. Neither door may serve. */
  private def dispatched(path: String): (Refusal, String) = {
    val (ran, output) = captured(MongoDarkDispatch.run[MongoDarkDispatchTest.Root](List("serve", path), DarkStoreProcess.read, production,
      MongoSelectedFixture.watch, _ => (), neverServing).attempt.unsafeRunSync())
    ran.fold(refusal, _ => fail("a refused start served")) -> output
  }

  private final class Tee(first: OutputStream, second: OutputStream) extends OutputStream {
    def write(byte: Int): Unit = { first.write(byte); second.write(byte) }
    override def write(bytes: Array[Byte], from: Int, length: Int): Unit = { first.write(bytes, from, length); second.write(bytes, from, length) }
    override def flush(): Unit = { first.flush(); second.flush() }
  }
  /** `work` and what the process wrote to its standard output and error meanwhile (still passed on). */
  private def captured[A](work: => A): (A, String) = {
    val kept = new ByteArrayOutputStream
    val (out, err) = (System.out, System.err)
    System.setOut(new PrintStream(new Tee(out, kept), true))
    System.setErr(new PrintStream(new Tee(err, kept), true))
    try { val done = work; (done, kept.toString("UTF-8")) } finally { System.setOut(out); System.setErr(err) }
  }

  /** The logger of a case's maintenance, and the lines it was told, as the product's own warnings read. */
  private final class Logged {
    private val lines = new ConcurrentLinkedQueue[String]
    val logger: logstage.IzLogger = logstage.IzLogger(Log.Level.Warn, List(new LogSink {
      def flush(entry: Log.Entry): Unit = {
        lines.add(entry.message.template.parts.zipAll(entry.message.args.map(arg => String.valueOf(arg.value)), "", "").map(_ + _).mkString); ()
      }
    }))
    def all: String = lines.iterator().asScala.mkString("\n")
  }

  private final case class Tick(delay: FiniteDuration, elapsed: Deferred[IO, Unit], cancelled: Deferred[IO, Unit])
  private def waitForTick(sleeps: Queue[IO, Tick])(delay: FiniteDuration): IO[Unit] =
    IO.uncancelable { poll =>
      for {
        elapsed <- Deferred[IO, Unit]
        cancelled <- Deferred[IO, Unit]
        _ <- sleeps.offer(Tick(delay, elapsed, cancelled))
        _ <- poll(elapsed.get).onCancel(cancelled.complete(()).void)
      } yield ()
    }
  /** The scheduled maintenance of a serving process with a clock that the case turns: `pass` releases one wait and returns once
    * the next wait, which acknowledges the whole preceding pass, has been entered. */
  private final class Turns(sleeps: Queue[IO, Tick], held: Ref[IO, Option[Tick]]) {
    def pass: IO[Unit] = for {
      tick <- held.get.flatMap(_.fold(sleeps.take)(IO.pure))
      _ <- tick.elapsed.complete(())
      next <- sleeps.take
      _ <- held.set(Some(next))
    } yield ()
  }
  private def scheduled[A](storage: MongoStorage, logger: logstage.IzLogger)(drive: Turns => IO[A]): IO[A] = for {
    sleeps <- Queue.unbounded[IO, Tick]
    held <- Ref.of[IO, Option[Tick]](None)
    done <- EpochMaintenance.resource(storage.maintenance, logger, interval, waitForTick(sleeps)).use(_ => drive(new Turns(sleeps, held)))
  } yield done

  private def backlogs(storage: MongoStorage) = storage.searchUnits.get.collectionBacklogs
  private def last(storage: MongoStorage): Control.Outcome = storage.upkeep.get.last.getOrElse(fail("the scheduled turn left no typed account of a pass"))
  /** The lanes of a pass whose collection ran; none where it was held by another turn or the whole step was overlapped. */
  private def lanes(outcome: Control.Outcome): List[Control.Lane] = outcome match {
    case Control.Outcome.Ran(_, Control.Collection.Turn(_, pieces, heads)) => List(pieces, heads)
    case _ => Nil
  }

  private def actionOf(operation: String): String = operation match {
    case "query" | "find" | "getmore" | "getMore" | "aggregate" | "count" | "distinct" => "find"
    case "update" | "findAndModify" => "update"
    case "remove" | "delete" => "remove"
    case "create" => "createCollection"
    case "createIndexes" => "createIndex"
    case other => other
  }
  /** The actions that the statements of the principal needed, as the server's profiler shows what it ran (not a narrowing of the role). */
  private def needed(statements: Vector[Statement]): String = statements.map(statement => actionOf(statement.operation)).distinct.sorted.mkString(",")

  /** For each action, the collections whose statements needed it. */
  private def touched(statements: Vector[Statement]): String =
    statements.groupBy(statement => actionOf(statement.operation)).toList.sortBy(_._1)
      .map((action, made) => s"$action@${made.map(_.collection).distinct.sorted.mkString("+")}").mkString(" ")

  private def ingestAndPublish(running: DarkStoreProcess.Running[MongoSelectedFixture.Ports], count: Int): java.util.UUID = {
    val worker = running.root.worker.archive
    val receipt = worker.ingest(Owner, request(count, None, 0))
    val claim = worker.claim(worker.knownProfiles, ClaimScope.Owner(Owner), 300).get
    assert(worker.publishProblems(claim, rows(claim, 1, List(1.0, 0.0, 0.0))))
    receipt.sessionId
  }
  private def hitsOf(storage: MongoStorage) =
    storage.manifestSearch(ManifestSearchAdapter.contractDeadline, ManifestSearchAdapter.clock).search(Owner, query, None).hits.map(_.session.view).toSet

  test("a principal with the privileges the product asks for starts a new archive, serves, publishes, restarts and runs one scheduled pass") {
    timed("full principal") {
      val database = server.newDatabase()
      // No document names what a start, a serving and a collection need: the built-in roles of the store's database, and the
      // actions each phase used are read below from the server's own profiler.
      val principal = server.principal(database, readWriteAdmin, Nil)
      val path = configFile(config(), database, Some(offered(principal)))
      val who = s"${principal.user}@${principal.source}"
      val logged = new Logged
      // The profiler's collection is the server's own and no part of a store: it is removed before every start, so that the product
      // never meets it, and the start of an archive is therefore not among the statements read below.
      val (first, output) = captured {
        serve(path).use { running => IO.blocking {
          val storage = running.root.selected.storage
          server.profiling(database)
          val id = ingestAndPublish(running, 1)
          val view = storage.session(Owner, id).view
          assertEquals(hitsOf(storage), Set(view))
          val serving = server.statements(database)
          server.unprofile(database)
          (id, view, serving)
        }}.unsafeRunSync()
      }
      val (kept, view, serving) = first
      val (second, writing, collecting, passed) = serve(path).use { running =>
        val storage = running.root.selected.storage
        for {
          second <- IO.blocking {
            server.profiling(database)
            // Read and write through the second handle.
            assertEquals(storage.session(Owner, kept).view, view)
            val second = ingestAndPublish(running, 2)
            assertEquals(hitsOf(storage), Set(view, storage.session(Owner, second).view))
            MongoAccountHooks.purge(storage, second)
            assert(List(Pieces, Heads).forall(ns => backlogs(storage)(ns).items > 0L), "the purge left no work for the collection")
            second
          }
          writing <- IO.blocking(server.statements(database))
          _ <- scheduled(storage, logged.logger)(_.pass)
          pass <- IO.blocking(last(storage) -> server.statements(database))
          _ <- IO.blocking(server.unprofile(database))
        } yield (second, writing, pass._2, pass._1)
      }.unsafeRunSync()
      assert(second != kept)
      // One scheduled pass: the sweep, then the collection, completed with its typed outcome and the queues empty.
      passed match {
        case Control.Outcome.Ran(None, Control.Collection.Turn(_, pieces, heads)) =>
          assert(pieces.advanced > 0 && heads.advanced > 0, "the pass collected nothing")
          assertEquals((pieces.end, heads.end), (Control.End.Idle, Control.End.Idle))
        case other => fail(s"the scheduled pass did not complete: ${other.line}")
      }
      assertEquals(passed.state, Control.State.Idle)
      // The strict command, with the same login, reads the published archive.
      assert(command(path, Command("search-verify", List("pieces")), _ => ()).unsafeRunSync())
      val all = serving ++ writing ++ collecting
      val mine = all.filterNot(server.administrators)
      assert(mine.exists(_.user == who), "the principal made no statement")
      assert(mine.forall(statement => statement.user == who || statement.user.isEmpty), "a statement was made by another user")
      println(s"MongoDB authenticated store observed actions: serving=[${needed(serving)}] second-handle=[${needed(writing)}] collection=[${needed(collecting)}]")
      println(s"MongoDB authenticated store observed remove at: ${all.filter(statement => statement.operation == "remove" || statement.operation == "delete").map(_.collection).distinct.sorted.mkString(",")}")
      println(s"MongoDB authenticated store observed pass: ${passed.line}")
      println(s"MongoDB authenticated store observed collection pass needs: ${touched(collecting)}")
      assert(server.exposes(who), "the check does not know the principal")
      assert(!server.exposes(output + logged.all + passed.line), "the full principal's run printed a credential")
    }
  }

  private def unreadable(): Path = {
    val path = server.strangerPasswordFile()
    Files.setPosixFilePermissions(path, java.util.Set.of())
    // A process that can read a file of mode 000 (root) is given a file that no process can read as one.
    if (!Files.isReadable(path)) path else { Files.delete(path); Files.createDirectory(path, privateDirectory) }
  }

  private val logins: List[(String, Principal => Option[Offered])] = List(
    ("a wrong password", (principal: Principal) => Some(offered(principal).copy(passwordFile = server.strangerPasswordFile()))),
    ("an empty password file", (principal: Principal) => Some(offered(principal).copy(passwordFile = server.file("empty-" + UUID.randomUUID(), "")))),
    ("an unreadable password file", (principal: Principal) => Some(offered(principal).copy(passwordFile = unreadable()))),
    ("an unknown user", (principal: Principal) => Some(offered(principal).copy(user = server.strangerUser()))),
    ("a wrong authentication database", (principal: Principal) => Some(offered(principal).copy(source = principal.database))),
    ("no login at all", (_: Principal) => None))

  /** What each refused login is, by type and by code: the server's own refusal of the login is the store's `store-fault` without the
    * server's number (the driver's authentication failure carries none); a file that gives no password never reaches the server and is
    * the runtime's `credential-file`; no login at all reaches the server, which refuses the first statement with its `Unauthorized`. */
  private val Unauthorized = 13
  private val expected: Map[String, (String, Option[(String, Option[Int])])] = Map(
    "a wrong password" -> ("store-fault", Some("store-fault" -> None)),
    "an empty password file" -> ("credential-file", None),
    "an unreadable password file" -> ("credential-file", None),
    "an unknown user" -> ("store-fault", Some("store-fault" -> None)),
    "a wrong authentication database" -> ("store-fault", Some("store-fault" -> None)),
    "no login at all" -> ("store-fault", Some("store-fault" -> Some(Unauthorized))))

  for ((label, offer) <- logins) test(s"a start is refused typed, before any write, and prints no credential: $label") {
    timed(label) {
      val database = server.newDatabase()
      val principal = server.principal(database, readWriteAdmin, Nil)
      val login = offer(principal)
      // The store's own wait: a server that answers refuses a login at once, and a shorter wait of the test's would turn
      // a slow answer on a loaded host into another code.
      val path = configFile(config(), database, login)
      // The sentinels: what the check below looks for is known to it. The user's name and the password in the file are among the
      // fixture's secrets, so a text that held either would be told as exposed.
      login.foreach { who =>
        assert(server.exposes(s"line ${who.user} end"), "the check does not know the user")
        if (Files.isRegularFile(who.passwordFile) && Files.isReadable(who.passwordFile) && Files.size(who.passwordFile) > 0L)
          assert(server.exposes(s"line ${Files.readString(who.passwordFile)} end"), "the check does not know the password")
      }
      val (raw, rawOutput) = launched(path)
      val (told, toldOutput) = dispatched(path)
      println(s"MongoDB authenticated store observed refusal [$label]: stage=${raw.stage}/${told.stage} code=${raw.code}/${told.code} store=${raw.store} cause=${raw.cause.getClass.getSimpleName}")
      val (code, store) = expected(label)
      assertEquals(told.code, code)
      assertEquals(raw.store, store)
      assertEquals(raw.cause.isInstanceOf[RuntimeFailure], store.isEmpty)
      // Nothing was written: the database is read back empty through the administrator.
      assertEquals(server.collections(database), Set.empty[String])
      assert(!server.exposes(List(raw, told).map(found => found.line + found.texts).mkString + rawOutput + toldOutput), "a refusal printed a credential")
    }
  }

  test("a principal that lacks `remove` on the index collection serves, reads and writes; its scheduled pass is refused by the server, typed, and the next turn runs again") {
    timed("lacking remove on the index collection") {
      val database = server.newDatabase()
      val principal = server.principal(database, readWriteAdmin, Nil)
      val path = configFile(config(), database, Some(offered(principal)))
      val logged = new Logged
      // The archive is started and its work is queued while the principal can do everything: a purge removes in the index too.
      serve(path).use { running => IO.blocking {
        val storage = running.root.selected.storage
        val kept = ingestAndPublish(running, 1)
        val removed = ingestAndPublish(running, 2)
        MongoAccountHooks.purge(storage, removed)
        assert(List(Pieces, Heads).forall(ns => backlogs(storage)(ns).items > 0L), "the purge left no work for the collection")
        assertNotEquals(kept, removed)
      }}.unsafeRunSync()
      val denied = MongoRetrieval.Staged
      val existing = server.collections(database)
      assert(existing.contains(denied), "the index collection does not exist")
      val narrowed = Privilege("", everythingButRemove) :: (existing - denied).toList.sorted.map(collection => Privilege(collection, List("remove")))
      server.reshape(principal, Nil, narrowed)
      val (queued, turned) = serve(path).use { running => for {
        began <- IO.blocking {
          val storage = running.root.selected.storage
          // It serves, reads and writes without that action.
          val id = ingestAndPublish(running, 1)
          assert(hitsOf(storage).nonEmpty && storage.session(Owner, id).view.generationId.nonEmpty)
          (storage, backlogs(storage))
        }
        storage = began._1
        queued = began._2
        passes <- scheduled(storage, logged.logger) { turns => for {
          _ <- turns.pass
          first <- IO.blocking((last(storage), backlogs(storage)))
          _ <- turns.pass
          second <- IO.blocking((last(storage), backlogs(storage)))
          // The administrator grants what the denial's remedy says: the required actions on that collection, no wider role.
          _ <- IO.blocking(server.reshape(principal, Nil, narrowed :+ Privilege(denied, Control.RequiredActions)))
          _ <- turns.pass
          granted <- IO.blocking((last(storage), backlogs(storage)))
        } yield (first, second, granted) }
      } yield (queued, passes) }.unsafeRunSync()
      val ((first, afterFirst), (second, afterSecond), (granted, afterGrant)) = turned
      println(s"MongoDB authenticated store observed denied pass 1: ${first.line}")
      println(s"MongoDB authenticated store observed denied pass 2: ${second.line}")
      println(s"MongoDB authenticated store observed granted pass: ${granted.line}")
      def denial(outcome: Control.Outcome): Control.Diagnostic = outcome.decisive.getOrElse(fail("the pass named no failure"))
      // The server's own refusal: its number, the privilege cause and a remedy; not an unknown commit, not a pass that collected.
      for (outcome <- List(first, second)) {
        assertEquals(outcome.state, Control.State.Failed)
        assertEquals(denial(outcome).cause, Control.Cause.MissingPrivilege)
        assert(denial(outcome).server.contains(Unauthorized) && denial(outcome).remedy.nonEmpty, "the denial is not the server's, or names no remedy")
        assert(outcome.diagnostics.forall(_.cause != Control.Cause.OutcomeUnknown), "a denial was told as an unknown outcome")
        // The sweep came first and the collection ran in the same pass; a denied lane ended failed with its work still queued.
        assert(lanes(outcome).nonEmpty, "the collection did not run after the sweep")
        val denied = lanes(outcome).filter(_.failure.exists(_.cause == Control.Cause.MissingPrivilege))
        assert(denied.nonEmpty && denied.forall(lane => lane.end == Control.End.Failed && lane.queued.exists(_.items > 0L)), "a denied lane was told done")
      }
      def at(outcome: Control.Outcome): java.time.Instant = outcome match {
        case Control.Outcome.Ran(_, Control.Collection.Turn(instant, _, _)) => instant
        case _ => fail("the pass did not run its collection")
      }
      assert(at(second).isAfter(at(first)), "the next turn did not run again")
      assert(List(afterFirst, afterSecond).forall(_.values.exists(_.items > 0L)), "a denied pass left no work queued")
      assertEquals(granted.state, Control.State.Idle)
      assert(lanes(granted).forall(lane => lane.failure.isEmpty && lane.advanced > 0), "the granted pass did not collect")
      assert(afterGrant.values.forall(_.items == 0L), "the granted pass left work")
      assert(!server.exposes(logged.all + first.line + second.line + granted.line), "the passes printed a credential")
    }
  }

  test("a principal that lacks what a start needs is refused typed on a new archive, and a start with the grant completes it") {
    timed("lacking what a start needs") {
      // No creation of a collection or an index: everything else that the principal can do on its database.
      val creation = List("createCollection", "createIndex")
      val withoutCreationActions = List("find", "insert", "update", "remove", "listCollections", "listIndexes")
      val withoutCreation = List(Privilege("", withoutCreationActions))
      val database = server.newDatabase()
      val principal = server.principal(database, Nil, withoutCreation)
      val path = configFile(config(), database, Some(offered(principal)))
      val (raw, rawOutput) = launched(path)
      val other = server.newDatabase()
      val (told, toldOutput) = dispatched(configFile(config(), other, Some(offered(server.principal(other, Nil, withoutCreation)))))
      // What each refused start left, read back through the administrator: the collections and their document counts.
      def left(name: String): List[(String, Long)] = server.collections(name).toList.sorted.map(collection => collection -> server.documents(name, collection))
      println(s"MongoDB authenticated store observed start without creation: stage=${raw.stage}/${told.stage} code=${raw.code}/${told.code} store=${raw.store} cause=${raw.cause.getClass.getSimpleName} launcher-left=${left(database)} dispatch-left=${left(other)}")
      assert(!server.exposes(List(raw, told).map(found => found.line + found.texts).mkString + rawOutput + toldOutput), "a refusal printed a credential")
      // The server's own refusal, told by its store code and its number, not by `internal` or by a driver's text.
      assertEquals(raw.store, Some("store-fault" -> Some(Unauthorized)))
      // The process line names the standing: the server's authorization refusal of a configured principal (ruling L).
      assertEquals(told.code, "store-grants")
      // The residue is the standing the next start re-enters (MongoDeclaredBootstrap header, "What survives an interruption"): the bare
      // collections without their indexes, no document but the store's head at 0, in both databases (ruling J).
      for (name <- List(database, other)) {
        assertEquals(left(name), List(("ch_epochs", 0L), ("ch_layout", 0L), ("ch_users", 0L), ("ponygirls_store", 1L)))
        for (collection <- left(name).map(_._1)) assertEquals(server.indexes(name, collection), Set("_id_"))
        assertEquals(server.rows(name, "ponygirls_store").map(_.get("n").asNumber.longValue), Vector(0L))
      }
      // The grant is given, creation of collections and indexes and nothing else beside what it had: the next start completes what the
      // refused one left, and the archive serves.
      server.reshape(principal, Nil, List(Privilege("", creation ++ withoutCreationActions)))
      serve(path).use(running => IO.blocking {
        val id = ingestAndPublish(running, 1)
        assertEquals(hitsOf(running.root.selected.storage).size, 1)
        assert(id != null)
      }).unsafeRunSync()
    }
  }
}
