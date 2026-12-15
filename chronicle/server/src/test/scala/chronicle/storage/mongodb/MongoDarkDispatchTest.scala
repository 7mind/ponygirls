package chronicle.storage.mongodb

import cats.effect.{Deferred, ExitCode, IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.plugins.{StoreLaunch, StoreModules}
import chronicle.storage.files.{DiskImmutableBytes, FileLayout, RootBinding}
import chronicle.storage.mongodb.MongoCollectionControl as Control
import chronicle.storage.transfer.Manifest.Bounds
import com.mongodb.client.MongoClients
import distage.{DIKey, Module, ModuleDef}
import io.circe.Json
import java.lang.management.ManagementFactory
import java.nio.file.{Files, Path}
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoFailure}
import ponygirls.runtime.StartFailure.unstage
import scala.jdk.CollectionConverters.*
import scala.util.Using

object MongoDarkDispatchTest {
  /** The graph's root of a serving process: the one joined archive the serving acquired. */
  final class Root(val selected: MongoSelectedStore)
}

/** The process boundary of the dark MongoDB store: the dispatch of the server's commands over a validated native configuration
  * ([[MongoDarkDispatch]]), over the real launch graph and a real owned server, and the line that `Main.failureLine` prints of what
  * each standing raises. A refusal is told by the type and the code of its cause; the line is checked to carry that code and
  * nothing of the store's stored text, a path or a credential. Every plant is made in the store's own stored form and read back
  * independently before a verb is run. The stopped-store authority of `collect-store` is a fixture of this suite. */
final class MongoDarkDispatchTest extends munit.FunSuite {
  import MongoDarkDispatchTest.Root
  import MongoSelectedFixture.{config, directory, disk, file, prepare, serve}

  private val production: Module = StoreModules.production ++ new ModuleDef { make[Root] }
  /** A serving that listens is a failure of the case: nothing of a refused standing may serve, and a case must not wait on one. */
  private val neverServing = new MongoDarkDispatch.Hooks[Root](_ => IO.unit, (_, _) => IO.raiseError(new IllegalStateException("a refused standing served")))
  private val unreachable = "mongodb://127.0.0.1:1/?replicaSet=unreachable"

  private def timed(name: String)(run: => Unit): Unit = {
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val start = System.nanoTime()
    try run finally
      println(f"MongoDB dark dispatch $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }

  /** What a verb through the dispatch did: its exit or its failure, and the lines it reported to the operator. */
  private final case class Ran(result: Either[Throwable, Option[ExitCode]], lines: Vector[String])

  private def run(graph: Module, args: List[String], hooks: MongoDarkDispatch.Hooks[Root]): Ran = {
    val lines = new ConcurrentLinkedQueue[String]
    val result = MongoDarkDispatch.run[Root](args, DarkStoreProcess.read, graph, MongoSelectedFixture.watch, line => { lines.add(line); () }, hooks)
      .attempt.unsafeRunSync()
    Ran(result, lines.iterator.asScala.toVector)
  }
  private def run(args: List[String]): Ran = run(production, args, neverServing)

  /** The stage and the typed code of a refusal, and the one line the process prints of it. A cause that carries no code is told by its type. */
  private final case class Refusal(stage: String, code: String, line: String)
  private def refusal(ran: Ran): Refusal = ran.result match {
    case Left(error) =>
      val (stage, _, cause) = unstage(error)
      val code = cause match {
        case domain: DomainError => domain.code
        case other => s"<${other.getClass.getSimpleName}>"
      }
      val line = Main.failureLine(error)
      println(s"MongoDB dark dispatch observed stage=$stage code=$code line=$line")
      Refusal(stage, code, line)
    case Right(done) => fail(s"expected a refusal, got $done and ${ran.lines}")
  }
  /** What the process line says, taken from its typed code: it begins as the line of a failure at that stage with that code. */
  private def told(found: Refusal): Boolean = found.line.startsWith(s"chronicle failure stage=${found.stage} code=${found.code} ")

  private type Image = (Map[String, Set[BsonDocument]], Map[String, Set[(String, BsonDocument, Boolean)]])
  private def image(f: MongoFixture): Image =
    f.collections.iterator.map(name => name -> f.db.rows(name).toSet).toMap -> f.collections.iterator.map(name => name -> f.indexes(name)).toMap

  private def dropped(f: MongoFixture, collection: String): Unit =
    Using.resource(MongoClients.create(f.db.server.uri))(client => client.getDatabase(f.db.name).getCollection(collection).drop())

  /** The configuration of a store that nothing answers at: the endpoint is refused at once, the bound is the shortest allowed. */
  private def unanswered(path: Path, f: MongoFixture): String = {
    val written = file(path, f, config(), None)
    val json = Wire.parse(Files.readString(Path.of(written)))
    Files.writeString(Path.of(written), json.mapObject(_.add("mongodb", Json.obj("url" -> Json.fromString(unreachable),
      "database" -> Json.fromString(f.db.endpoint.database), "startWaitMs" -> Json.fromInt(1000)))).noSpaces)
    written
  }

  test("bad arguments, a missing provider and the PostgreSQL verbs are refused typed before any contact; a valid verb then meets the unreachable store") {
    timed("admission") { MongoFixture { f => directory { dir =>
      val dead = unanswered(dir.resolve("dead.json"), f)
      val live = file(dir.resolve("live.json"), f, config(), None)
      val root = disk(dir, "data")
      val onDisk = file(dir.resolve("disk.json"), f, config(), Some(root))
      def judged(path: String) = List(
        List("collect-store", path, "now") -> ("collect-store" -> "invalid"),
        List("collect-store", path) -> ("collect-store" -> "collection-unavailable"),
        List("search-verify", path, "unknown") -> ("search-verify" -> "invalid"),
        List("search-verify-held", path, "more") -> ("search-verify-held" -> "invalid"),
        List("search-fill", path, "soon") -> ("search-fill" -> "config"),
        List("search-verify") -> ("search-verify" -> "invalid"),
        List("count-embedding-change", path, "not-a-profile") -> ("count-embedding-change" -> "invalid"),
        List("migrate", path, "more") -> ("migrate" -> "invalid"),
        List("migrate", path) -> ("migrate" -> "config"),
        List("reseed-claim-order", path) -> ("reseed-claim-order" -> "config"),
        List("serve-standby", path) -> ("serve-standby" -> "config"),
        List("count-embedding-change", path) -> ("count-embedding-change" -> "config"))
      def answers(path: String) = judged(path).map((args, _) => args.head -> refusal(run(args)))
      Using.resource(new StatementLog(f)) { log =>
        val statements = log.during {
          for (path <- List(dead, live, onDisk)) {
            val seen = answers(path)
            assertEquals(seen.map((verb, found) => verb -> found.code), judged(path).map((args, expected) => args.head -> expected._2))
            assertEquals(seen.map(_._2.stage), judged(path).map(_._2._1))
            assert(seen.forall(found => told(found._2)), seen.toString)
          }
        }
        assertEquals(statements, Vector.empty[Statement])
      }
      assertEquals(Using.resource(Files.list(root))(_.count()), 0L, "the directory was touched before a refusal")
      // A verb that is not the store's, and a verb of no one, are the caller's.
      List(List("password-hash"), List("migrate-store", dead, "run"), List("bogus", dead)).foreach { args =>
        assertEquals(run(args).result.map(_.isDefined), Right(false), args.toString)
      }
      // A valid verb reaches the store that nothing answers at: the store's own code, in the stage that waited for it.
      val reached = List("search-verify", "search-fill", "search-verify-held", "serve").map(verb => verb -> refusal(run(List(verb, dead))))
      assertEquals(reached.map((verb, found) => verb -> (found.stage -> found.code)), reached.map((verb, _) => verb -> ("identity" -> "store-unavailable")))
      assert(reached.forall(found => told(found._2)), reached.toString)
    }}}
  }

  private def standing(name: String, expected: String)(plant: (MongoFixture, Config) => Unit): Unit =
    test(s"a database that is $name is refused by serving and by a strict verb, typed, and nothing is made") {
      timed(name) { MongoFixture { f => directory { dir =>
        val c = config()
        val path = file(dir.resolve("store.json"), f, c, None)
        plant(f, c)
        val before = image(f)
        val served = refusal(run(List("serve", path)))
        val strict = refusal(run(List("search-verify", path)))
        assertEquals(image(f), before)
        assertEquals(served.code, expected)
        assert(told(served) && told(strict), s"$served $strict")
        // A strict verb never starts what serving refuses: it answers a typed code of its own.
        assert(!strict.code.startsWith("<"), strict.toString)
      }}}
    }

  standing("foreign: an empty collection beside the head", "store-catalogue") { (f, _) =>
    Using.resource(f.store()) { store => store.direct.prepare(); store.direct.ensure("foreign_empty", Nil) }
  }
  standing("holding documents without a layout", "store-unlaid") { (f, _) =>
    Using.resource(f.store()) { store =>
      store.direct.prepare()
      store.write { unit =>
        unit.admit(1L, 2L)
        PurgedSources.queue.in(unit).put(Doc("_id" -> Doc.text("stray")))
      }
    }
  }
  standing("laid out with a bare collection missing", "store-incomplete") { (f, c) =>
    prepare(f, c)
    dropped(f, MutationReceipts.collection.name)
    assert(!f.collections.contains(MutationReceipts.collection.name))
  }
  standing("laid out under another layout number", "migration-required") { (f, c) =>
    prepare(f, c)
    f.store().write { unit =>
      unit.admit(1L, 1L)
      val rows = Layout.collection.in(unit)
      rows.put(rows.get("chronicle").get.clone().append("number", Doc.int(Layout.Number + 1)))
    }
  }
  standing("reserved by a transfer", "transfer-reserved") { (f, _) =>
    MongoTransferProtocolTest.reserveOnly(f.db).unsafeRunSync(); ()
  }

  test("a layout number that is text, a path and a credential is never printed by a verb, a line or a report") {
    timed("sentinel") { MongoFixture { f => directory { dir =>
      val c = config()
      val pieces = List("sentinel-user", "sentinel-pass", "10.9.8.7", "/etc/sentinel/key.pem", "sentinel-token")
      val text = s"mongodb://${pieces(0)}:${pieces(1)}@${pieces(2)}:27017/db?authSource=${pieces(3)} Bearer ${pieces(4)}"
      prepare(f, c)
      f.store().write { unit =>
        unit.admit(1L, 1L)
        val rows = Layout.collection.in(unit)
        rows.put(rows.get("chronicle").get.clone().append("number", Doc.text(text)))
      }
      val stored = f.db.rows(Layout.collection.name).map(_.toString).mkString
      assert(pieces.forall(stored.contains), "the sentinel is not in the stored form")
      val path = file(dir.resolve("store.json"), f, c, None)
      val before = image(f)
      val ran = List("serve", "serve-standby", "search-verify", "search-verify-held", "search-fill").map(verb => run(List(verb, path)))
      val printed = ran.flatMap(one => one.lines ++ one.result.left.toOption.map(Main.failureLine))
      assertEquals(printed.size, ran.map(one => one.lines.size + 1).sum)
      for (piece <- pieces) assert(!printed.exists(_.contains(piece)), s"$piece was printed: $printed")
      assert(ran.forall(_.result.isLeft))
      assertEquals(image(f), before)
    }}}
  }

  test("a placement that is not the archive's, a replaced root and a held root each have a code of their own, at a fill as at a serving") {
    timed("placement") { MongoFixture { f => directory { dir =>
      val c = config()
      prepare(f, c)
      val native = file(dir.resolve("native.json"), f, c, None)
      serve(native).use(_ => IO.unit).unsafeRunSync()
      val root = disk(dir, "data")
      val onDisk = file(dir.resolve("disk.json"), f, c, Some(root))
      val before = image(f)
      val misplaced = List("serve", "search-verify", "search-fill").map(verb => verb -> refusal(run(List(verb, onDisk))))
      assertEquals(image(f), before)
      // A directory selected for an archive that lives in the store: the serving, the verification and the fill say so.
      assertEquals(misplaced.map((verb, found) => verb -> found.code),
        List("serve" -> "store-placement", "search-verify" -> "store-placement", "search-fill" -> "store-placement"))
      assert(misplaced.forall(found => told(found._2)), misplaced.toString)

      val other = MongoFixture { g => directory { dir2 =>
        val d = config()
        prepare(g, d)
        val place = disk(dir2, "data")
        val path = file(dir2.resolve("disk.json"), g, d, Some(place))
        serve(path).use(_ => IO.unit).unsafeRunSync()
        val binding = g.store().read(MongoFilePlacement.binding).get
        val unplaced = file(dir2.resolve("native.json"), g, d, None)
        def codes(selection: String) = List("serve", "search-fill").map(verb => refusal(run(List(verb, selection))))
        val wrong = codes(unplaced)
        val held = Using.resource(DiskImmutableBytes.openExclusive(place, binding))(_ => codes(path))
        val original = Files.move(place, dir2.resolve("original"))
        disk(dir2, "data")
        val replaced = codes(path)
        Files.delete(place)
        Files.move(original, place)
        List(wrong, held, replaced)
      }}
      assert(other.flatten.forall(told), other.toString)
      assertEquals(other.map(_.head.code), List("store-placement", "store-busy", "store-binding"))
      // The fill meets the same three standings with the same codes.
      assertEquals(other.map(_(1).code), other.map(_.head.code))
    }}}
  }

  private def authority(covering: Option[Control.Target], busy: Boolean, unavailable: Boolean, losing: Boolean): Control.Offline = new Control.Offline {
    def exclusive(wanted: Control.Target): Resource[IO, Control.Stopped] =
      if (busy) Resource.raiseError[IO, Control.Stopped, Throwable](Control.Refused(Control.Reason.Busy))
      else if (unavailable) Resource.raiseError[IO, Control.Stopped, Throwable](new java.io.IOException("the fixture's authority is not available"))
      else Resource.pure(new Control.Stopped {
        def target: Control.Target = covering.getOrElse(wanted)
        def proof: IO[Unit] = if (losing) IO.raiseError(new IllegalStateException("the fixture's authority is lost")) else IO.unit
      })
  }
  private def collecting(offline: Control.Offline): Module = StoreModules.production.overriddenBy(new ModuleDef {
    make[StoreLaunch].from((selected: NativeStoreSettings) => MongoSelectedStore.launchCollecting(selected, offline))
  }) ++ new ModuleDef { make[Root] }

  test("collect-store through the dispatch: an idle pass exits 0 with one report; every refusal of the fixture authority has its own code at the process line") {
    timed("collect-store") { MongoFixture { f => directory { dir =>
      val c = config()
      prepare(f, c)
      val path = file(dir.resolve("store.json"), f, c, None)
      serve(path).use(_ => IO.unit).unsafeRunSync()
      val elsewhere = Control.Target(f.db.endpoint.identity, MongoSearchReady.Placement.Disk(dir.resolve("elsewhere")))
      val before = image(f)
      val idle = run(collecting(authority(None, false, false, false)), List("collect-store", path), neverServing)
      assertEquals(idle.result.toOption.flatten, Some(ExitCode.Success))
      assertEquals(idle.lines.size, 1)
      val refused = List(
        "busy" -> authority(None, true, false, false),
        "unavailable" -> authority(None, false, true, false),
        "target" -> authority(Some(elsewhere), false, false, false),
        "lost" -> authority(None, false, false, true)).map { (name, offline) =>
        name -> refusal(run(collecting(offline), List("collect-store", path), neverServing))
      }
      assertEquals(refused.map((name, found) => name -> found.code), List("busy" -> "collection-busy", "unavailable" -> "collection-authority-unavailable",
        "target" -> "collection-target", "lost" -> "collection-guard-lost"))
      assert(refused.forall(found => told(found._2) && found._2.stage == "collect-store"), refused.toString)
      assertEquals(image(f), before)
    }}}
  }

  test("an unavailable or damaged store keeps the store's own code, and an unknown commit stays no verdict") {
    val unknown = Failures.ofStore(ponygirls.storage.StorageFailure(ponygirls.storage.StorageFailureClass.OutcomeUnknown, None))
    assert(MongoSelectedFailures.process(unknown) eq unknown)
    val kinds = List(MongoFailure.Kind.Unavailable, MongoFailure.Kind.Fault, MongoFailure.Kind.Layout, MongoFailure.Kind.StoredRow)
    val codes = kinds.map { kind =>
      val failure = MongoFailure(kind)
      List(failure, Failures.ofStore(failure)).map { error =>
        MongoSelectedFailures.process(error) match {
          case domain: DomainError => domain.code
          case other => fail(s"untyped $other")
        }
      }.distinct
    }
    assertEquals(codes, kinds.map(kind => List(kind.code)))
  }

  test("a failed pass and an unknown outcome have codes of their own, told from a refusal of the authority") {
    val unit = "piecesCollection"
    val denied = Control.Failure(Control.Diagnostic(unit, Control.Cause.MissingPrivilege, None, None, Some(13)))
    val unknown = Control.Failure(Control.Diagnostic(unit, Control.Cause.OutcomeUnknown, None, None, None))
    val fault = Control.Failure(Control.Diagnostic(unit, Control.Cause.Fault, None, None, Some(2)))
    val refused = Control.Reason.values.toList.map(reason => Control.Refused(reason))
    val codes = (List(denied, unknown, fault) ++ refused).map { error =>
      MongoSelectedFailures.process(error) match {
        case domain: DomainError => domain.code
        case other => fail(s"untyped $other")
      }
    }
    assertEquals(codes.distinct.size, codes.size)
  }

  test("an imported Files directory selected over a database with no completed import: each strict verb is refused by its own stage and code and writes nothing; collect-store is refused before any contact") {
    timed("imported files entrance") { MongoFixture { f => directory { dir =>
      val c = config()
      val root = disk(dir, "data")
      val path = file(dir.resolve("disk.json"), f, c, Some(root))
      val pin = RootBinding(FileLayout.Version, UUID.randomUUID(), UUID.randomUUID(), 1L, 1L)
      val graph = StoreModules.production.overriddenBy(new ModuleDef {
        make[StoreLaunch].from((selected: NativeStoreSettings) => MongoSelectedStore.launchImportedFiles(selected, pin, Bounds.Production))
      }) ++ new ModuleDef { make[Root] }
      def entries = Using.resource(Files.list(root))(_.count())
      val before = image(f)
      // A strict verb reads the store before it answers, so the statements are not counted: what holds is that it writes nothing.
      val strict = List("search-verify", "search-verify-held", "search-fill").map(verb => verb -> refusal(run(graph, List(verb, path), neverServing)))
      assertEquals(strict.map((verb, found) => verb -> (found.stage -> found.code)), strict.map((verb, _) => verb -> ("identity" -> "conflict")))
      assert(strict.forall(found => told(found._2)), strict.toString)
      assertEquals(image(f), before)
      assertEquals(entries, 0L)
      // The collection control is refused at admission, before the store is contacted.
      Using.resource(new StatementLog(f)) { log =>
        val statements = log.during {
          val collecting = refusal(run(graph, List("collect-store", path), neverServing))
          assertEquals(collecting.stage -> collecting.code, "collect-store" -> "collection-unavailable")
          assert(told(collecting), collecting.toString)
        }
        assertEquals(statements, Vector.empty[Statement])
      }
      assertEquals(entries, 0L)
    }}}
  }

  /** The residue of [[MongoStrictFillTest]]: a source purged through the serving process whose index entries are then made live
    * again, as a purge interrupted after its commit would leave them. A fill has this to repair and a verification finds it. */
  private def residue(path: String): Unit = serve(path).use { running => IO.blocking {
    val storage = running.root.selected.storage
    val id = running.root.worker.archive.ingest(PiecesPreparationContract.Owner, PiecesPreparationContract.request(1, None, 0)).sessionId
    MongoAccountHooks.purge(storage, id)
    storage.searchUnits.get.writeJoined(MongoSearchUnits.Switches.Facts) { (_, _, pieces, heads) =>
      for (index <- List(pieces, heads)) index.createIncarnation(id.toString, index.incarnation(id.toString))(true)
    }
  }}.unsafeRunSync()

  test("on a started disk-placed archive with work to repair, a verification finds it and a fill repairs it: each ends with its own final line, and the verification then passes") {
    timed("disk-placed strict verbs") { MongoFixture { f => directory { dir =>
      val c = config()
      prepare(f, c)
      val root = disk(dir, "data")
      val path = file(dir.resolve("disk.json"), f, c, Some(root))
      residue(path)
      val damaged = image(f)
      val found = run(List("search-verify", path))
      assertEquals(found.result.toOption.flatten, Some(ExitCode.Error))
      assertEquals(found.lines.count(_.startsWith("search-verify final")), 1)
      assertEquals(image(f), damaged)
      val filled = run(List("search-fill", path))
      assertEquals(filled.result.toOption.flatten, Some(ExitCode.Success))
      assertEquals(filled.lines.lastOption, Some(MongoSearchCommands.finalOutcome(true, true)))
      assertNotEquals(image(f), damaged)
      val verified = run(List("search-verify", path))
      assertEquals(verified.result.toOption.flatten, Some(ExitCode.Success))
      assertEquals(verified.lines.count(_.startsWith("search-verify final")), 1)
    }}}
  }

  test("on a disk-placed archive that was never started, a fill and a verification answer migration-required in the dispatch's own words, and write nothing") {
    timed("disk-placed never started") { MongoFixture { f => directory { dir =>
      val c = config()
      val root = disk(dir, "data")
      val path = file(dir.resolve("disk.json"), f, c, Some(root))
      val words = MongoSelectedFailures.process(DomainError("migration-required", "text of the store")).getMessage
      val before = image(f)
      val seen = List("search-fill", "search-verify").map(verb => verb -> refusal(run(List(verb, path))))
      assertEquals(seen.map((verb, found) => verb -> found.code), seen.map((verb, _) => verb -> "migration-required"))
      assert(seen.forall(found => told(found._2) && found._2.line.contains(words)), seen.toString)
      assertEquals(image(f), before)
      assertEquals(Using.resource(Files.list(root))(_.count()), 0L)
    }}}
  }

  test("on a laid-out disk-placed archive that no serving installed, a fill and a verification answer migration-required, as under a native selection, and write nothing") {
    timed("disk-placed laid out, never installed") { MongoFixture { f => directory { dir =>
      val c = config()
      prepare(f, c)
      val root = disk(dir, "data")
      val path = file(dir.resolve("disk.json"), f, c, Some(root))
      val before = image(f)
      val seen = List("search-fill", "search-verify", "search-verify-held").map(verb => verb -> refusal(run(List(verb, path))))
      assertEquals(seen.map((verb, found) => verb -> found.code), seen.map((verb, _) => verb -> "migration-required"))
      assert(seen.forall(found => told(found._2)), seen.toString)
      assertEquals(image(f), before)
      assertEquals(Using.resource(Files.list(root))(_.count()), 0L)
    }}}
  }

  test("a verb's verdict is its exit: incomplete exits nonzero, complete exits zero, and the report is the verb's own line") {
    timed("exit") { MongoFixture { f => directory { dir =>
      val path = file(dir.resolve("store.json"), f, config(), None)
      def verdict(complete: Boolean): Module = StoreModules.production.overriddenBy(new ModuleDef {
        make[StoreLaunch].fromValue(new StoreLaunch(
          Resource.pure(IO.pure(new StoreLaunch.Observation(None, _ => new StoreLaunch.Open(
            (_, _) => throw new IllegalStateException("a strict verb does not serve"),
            (_, _, told) => Resource.pure(IO(told("report")).as(complete)))))),
          _ => IO.unit))
      }) ++ new ModuleDef { make[Root] }
      val incomplete = run(verdict(false), List("search-verify", path), neverServing)
      val complete = run(verdict(true), List("search-verify", path), neverServing)
      assertEquals((incomplete.result.toOption.flatten, incomplete.lines), (Some(ExitCode.Error), Vector("report")))
      assertEquals((complete.result.toOption.flatten, complete.lines), (Some(ExitCode.Success), Vector("report")))
    }}}
  }

  test("serve plans one serving graph without PostgreSQL's database and listen; a report is one final line, and a refusal still ends it") {
    timed("serving and reports") { MongoFixture { f => directory { dir =>
      val c = config()
      prepare(f, c)
      val path = file(dir.resolve("store.json"), f, c, None)
      // serve-standby is refused before any plan (the admission case above), so only serve plans a graph and listens.
      for (verb <- List("serve")) {
        val program = for {
          keys <- Deferred[IO, Set[DIKey]]
          listening <- Deferred[IO, Unit]
          hooks = new MongoDarkDispatch.Hooks[Root](found => keys.complete(found).void, (_, _) => listening.complete(()).void)
          fiber <- MongoDarkDispatch.run[Root](List(verb, path), DarkStoreProcess.read, production, MongoSelectedFixture.watch, _ => (), hooks).start
          seen <- IO.race(listening.get, fiber.join)
          planned <- seen match {
            case Left(_) => keys.get
            case Right(outcome) => IO.raiseError[Set[DIKey]](new AssertionError(s"$verb ended before it listened: $outcome"))
          }
          _ <- fiber.cancel
        } yield planned
        val planned = program.unsafeRunSync()
        assert(planned.nonEmpty, s"$verb planned nothing")
        assert(!planned.contains(DIKey[Database]), s"$verb planned PostgreSQL's database")
      }
      val verified = run(List("search-verify", path))
      assertEquals(verified.result.toOption.flatten, Some(ExitCode.Success))
      assertEquals(verified.lines.count(_.startsWith("search-verify final")), 1)

      val rule = f.db.rows(ponygirls.retrieval.mongodb.MongoRetrieval.Layouts).find(_.containsKey("retrievalLayout")).get.getString("_id").getValue
      f.store().write { unit =>
        unit.admit(1L, 1L)
        assert(unit.in(ponygirls.retrieval.mongodb.MongoRetrieval.Layouts).delete(rule))
      }
      val damaged = image(f)
      val refused = run(List("search-verify", path))
      assertEquals(refusal(refused).code, "migration-required")
      assertEquals(refused.lines.count(_.startsWith("search-verify final")), 1)
      assertEquals(image(f), damaged)
    }}}
  }
}
