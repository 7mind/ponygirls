package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.plugins.StoreLaunch.Command
import com.mongodb.client.MongoClients
import java.lang.management.ManagementFactory
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.util.{Base64, UUID}
import org.bson.{BsonDocument, BsonInt32, BsonNull}
import ponygirls.mongodb.ServerSuite
import ponygirls.retrieval.{RetrievalError, UnavailableReason}
import ponygirls.retrieval.mongodb.MongoRetrieval
import ponygirls.runtime.StartFailure.unstage
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The selected in-store `search-fill`: both walks under one witnessed deployment, reported separately. Each case plants its
  * state through typed fixture operations, reads the plant back independently, and judges the verifications before and after
  * on their own: a fill, complete or not, is never taken as a verified index. */
final class MongoStrictFillTest extends munit.FunSuite {
  import HeldFillWalk.Result as Walk
  import HeldSearchVerify.{Address, Finding}
  import HeldSearchVerify.Result as Verdict
  import MongoHeldVerifyFixture.{earlier, install, later, planted, started, verify}
  import MongoSelectedFixture.*
  import PiecesPreparationContract.{Owner, request, rows}

  private val fillAll = Command("search-fill", Nil)
  private val verifyPieces = Command("search-verify", List("pieces"))

  private def timed[A](name: String)(run: => A): A = {
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val start = System.nanoTime()
    try run finally
      println(f"MongoDB strict fill $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }

  private def image(f: MongoFixture) =
    ponygirls.mongodb.MongoInventory.read(f.db.endpoint, ServerSuite.Limits).generation ->
      f.collections.iterator.filterNot(_ == "system.profile").map(name => name -> (f.db.rows(name), f.indexes(name))).toMap

  private def refused[A](work: IO[A], stage: String, code: String): Unit = {
    val (at, _, error) = unstage(intercept[Throwable](work.unsafeRunSync()))
    assertEquals(at, stage)
    assertEquals(error.asInstanceOf[DomainError].code, code)
  }

  private def ran(path: String, operation: Command): (Boolean, Vector[String]) = {
    val lines = Vector.newBuilder[String]
    val answer = command(path, operation, line => { lines += line; () }).unsafeRunSync()
    println(s"MongoDB strict fill ${operation.name} answered $answer: ${lines.result().mkString(" | ")}")
    answer -> lines.result()
  }

  private def fill(on: MongoHeldVerifyFixture.Started): (Boolean, Vector[String]) = {
    val lines = Vector.newBuilder[String]
    val answer = on.command.fill(Duration.Zero, line => { lines += line; () }).unsafeRunSync()
    println(s"MongoDB strict fill answered $answer: ${lines.result().mkString(" | ")}")
    answer -> lines.result()
  }

  private def about(findings: Vector[Finding], id: UUID): Vector[Finding] = findings.filter(_.address match {
    case Address.Publication(source, _, _) => source == id.toString
    case _ => false
  })
  private def resolved(findings: Vector[Finding], id: UUID): Boolean =
    about(findings, id).exists(f => f.result == Verdict.HeldResolvedPrefix || f.result == Verdict.OrdinaryInstalled)

  private def consent(on: MongoHeldVerifyFixture.Started) = {
    val documents = ponygirls.auth.mongodb.MongoAccounts.preferenceDocuments(ponygirls.auth.IndexingService.Chronicle, on.config.indexingPolicy)
    on.storage.reading(unit => on.storage.ownerIndexing(unit, Owner, None)) -> on.db.db.rows(documents.collection)
  }

  /** The longest statement the server profiled while `work` ran, in milliseconds, and the wall time of `work`. */
  private def profiled[A](f: MongoFixture)(work: => A): (A, Long, Double) = Using.resource(MongoClients.create(f.db.server.uri)) { client =>
    val database = client.getDatabase(f.db.name)
    def level(value: Int): Unit = { database.runCommand(new BsonDocument("profile", new BsonInt32(value))); () }
    database.getCollection("system.profile").drop()
    level(2)
    val start = System.nanoTime()
    val answer = try work finally level(0)
    val wall = (System.nanoTime() - start) / 1e9
    val longest = database.getCollection("system.profile", classOf[BsonDocument]).find().asScala
      .flatMap(row => Option(row.get("millis")).map(_.asNumber.longValue)).maxOption.getOrElse(0L)
    (answer, longest, wall)
  }

  /** A source purged through the serving process whose index entries are then made live again, as a purge interrupted after
    * its commit would leave them: the walk's tombstone-live discrepancy, planted through the typed index operations. It
    * needs no file bytes, so it is planted the same way on a native and on a file-placed archive. */
  private def residue(path: String): UUID = serve(path).use { running => IO.blocking {
    val storage = running.root.selected.storage
    val id = running.root.worker.archive.ingest(Owner, request(1, None, 0)).sessionId
    MongoAccountHooks.purge(storage, id)
    storage.searchUnits.get.writeJoined(MongoSearchUnits.Switches.Facts) { (_, _, pieces, heads) =>
      for (index <- List(pieces, heads)) index.createIncarnation(id.toString, index.incarnation(id.toString))(true)
    }
    storage.searchUnits.get.readForFill { (_, _, pieces, heads) =>
      assert(pieces.incarnation(id.toString).live && heads.incarnation(id.toString).live)
    }
    id
  }}.unsafeRunSync()

  test("a bad pace is refused before any database contact, and a bare-only archive is refused without being prepared") {
    timed("arguments and bare-only") { MongoFixture { f => directory { dir =>
      val c = config()
      val path = file(dir.resolve("arguments.json"), f, c, None)
      Using.resource(new StatementLog(f)) { log =>
        val operations = log.during {
          for (arguments <- List(List("x"), List("-1"), List("1", "2"), List("18446744073709551616")))
            refused(command(path, Command("search-fill", arguments), _ => fail("reported fill")), "search-fill", "config")
        }
        assertEquals(operations, Vector.empty[Statement])
      }
      prepare(f, c)
      val bare = image(f)
      refused(command(path, fillAll, _ => fail("reported fill")), "search-fill", "migration-required")
      assertEquals(image(f), bare)
    }}}
  }

  test("a laid-out archive that no serving installed is refused as never started under a directory selection, as under a native one; once it lives in the store the directory selection is a wrong placement") {
    timed("laid out, directory selection") { MongoFixture { f => directory { dir =>
      val c = config()
      prepare(f, c)
      val root = disk(dir, "data")
      val onDisk = file(dir.resolve("disk.json"), f, c, Some(root))
      val native = file(dir.resolve("native.json"), f, c, None)
      val bare = image(f)
      for (operation <- List(fillAll, verifyPieces, Command("search-verify-held", Nil))) {
        refused(command(native, operation, _ => fail("reported")), operation.name, "migration-required")
        refused(command(onDisk, operation, _ => fail("reported")), operation.name, "migration-required")
      }
      assertEquals(image(f), bare)
      assertEquals(Using.resource(Files.list(root))(_.count()), 0L)
      serve(native).use(_ => IO.unit).unsafeRunSync()
      val installed = image(f)
      for (operation <- List(fillAll, verifyPieces, Command("search-verify-held", Nil)))
        refused(command(onDisk, operation, _ => fail("reported")), operation.name, "file-placement")
      assertEquals(image(f), installed)
    }}}
  }

  test("the selected fill repairs an ordinary discrepancy and a replay writes nothing; verification judges before and after") {
    timed("ordinary repair") { MongoFixture { f => directory { dir =>
      val c = config()
      prepare(f, c)
      val path = file(dir.resolve("ordinary.json"), f, c, None)
      residue(path)
      // A source published by a writer that keeps no search index, which the walk must install a head and pieces for.
      val legacy = f.storage(c)
      val received = legacy.ingest(Owner, request(1, None, 0)).sessionId
      val claim = legacy.claim(Set(c.profile), ClaimScope.Owner(Owner), 300).get
      assertEquals(claim.sessionId, received)
      assert(legacy.publishProblems(claim, rows(claim, 1, List(1.0, 0.0, 0.0))))
      val damaged = image(f)
      assert(!ran(path, verifyPieces)._1)
      assertEquals(image(f), damaged)
      val (done, lines) = ran(path, fillAll)
      assert(done, lines.toString)
      assertEquals(lines.last, MongoSearchCommands.finalOutcome(true, true))
      assert(lines.contains(MongoSearchCommands.ordinaryOutcome(true)) && lines.contains(MongoSearchCommands.heldOutcome(true)), lines.toString)
      assertNotEquals(image(f), damaged)
      assert(ran(path, verifyPieces)._1)
      val repaired = image(f)
      val (again, replay) = ran(path, fillAll)
      assert(again, replay.toString)
      assertEquals(image(f), repaired)
    }}}
  }

  /** Whether the purged source of [[residue]] is detached from both indexes now, as a serving process reads it. */
  private def detached(path: String, id: UUID): Boolean = serve(path).use { running => IO.blocking {
    running.root.selected.storage.searchUnits.get.readForFill { (_, _, pieces, heads) =>
      !pieces.incarnation(id.toString).live && !heads.incarnation(id.toString).live
    }
  }}.unsafeRunSync()

  test("an ordinary disk-placed archive: the selected fill repairs real missing work and a replay writes nothing; the directory is left as it is, and verification judges before and after") {
    timed("file placement repair") { MongoFixture { f => directory { dir =>
      val c = config()
      prepare(f, c)
      val root = disk(dir, "data")
      val path = file(dir.resolve("disk-repair.json"), f, c, Some(root))
      val id = residue(path)
      def bytes = Using.resource(Files.walk(root))(_.iterator().asScala.map(p => root.relativize(p) -> (if (Files.isRegularFile(p)) Files.size(p) else -1L)).toVector.sortBy(_._1.toString))
      val damaged = image(f)
      val stored = bytes
      val (dirty, before) = ran(path, verifyPieces)
      assert(!dirty, before.toString)
      assertEquals(image(f), damaged)
      val (done, lines) = ran(path, fillAll)
      assert(done, lines.toString)
      assertEquals(lines.last, MongoSearchCommands.finalOutcome(true, true))
      assert(lines.contains(MongoSearchCommands.ordinaryOutcome(true)) && lines.contains(MongoSearchCommands.heldOutcome(true)), lines.toString)
      assertNotEquals(image(f), damaged)
      assertEquals(bytes, stored)
      assert(ran(path, verifyPieces)._1)
      assert(ran(path, Command("search-verify", Nil))._1)
      val repaired = image(f)
      val (again, replay) = ran(path, fillAll)
      assert(again, replay.toString)
      assertEquals(image(f), repaired)
      assertEquals(bytes, stored)
      assert(detached(path, id))
    }}}
  }

  test("earlier-space sources with indexing off: one is restored by the fill, one replays current; consent is unchanged and the verifier resolves both") {
    timed("mixed held fill") { planted(3, 2) { (on, ids) =>
      val Vector(first, second) = ids: @unchecked
      val consented = consent(on)
      assert(!consented._1.allowed)
      val receipt = install(on, first)
      assertEquals(on.head(first), Some(receipt.head))
      assertEquals(on.head(second), None)
      val (_, pre) = verify(on)
      assert(!resolved(pre, second), pre.toString)
      val ((done, lines), statement, wall) = profiled(on.db)(fill(on))
      println(f"MongoDB strict fill mixed command: wall $wall%.3f s, longest statement $statement ms")
      assert(done, lines.toString)
      assertEquals(lines.last, MongoSearchCommands.finalOutcome(true, true))
      assert(lines.contains(MongoSearchCommands.heldLine(second, Walk.Installed).text), lines.toString)
      assert(!lines.exists(_.contains(first.toString)), "a source that was already current is counted, not listed")
      assert(on.head(second).nonEmpty)
      assertEquals(on.head(first), Some(receipt.head))
      assertEquals(consent(on), consented)
      val (clean, findings) = verify(on)
      assert(clean, findings.toString)
      assert(resolved(findings, first) && resolved(findings, second), findings.toString)
      val committed = on.snapshot
      val (again, replay) = fill(on)
      assert(again, replay.toString)
      assert(replay.forall(!_.contains("session=")), replay.toString)
      assertEquals(on.snapshot, committed)
    }}
  }

  test("a held omission is a settled outcome that the verifier still reports before and after the fill") {
    timed("held omission") { planted(2) { (on, ids) =>
      val id = ids.head
      val run = on.storage.reading(Published.get(_, id).get).runs.head
      val key = PieceDocs.key(run.origin, run.lo)
      on.storage.writing(unit => assert(SearchDocs.words.in(unit).delete(key)))
      assertEquals(on.storage.reading(unit => SearchDocs.words.in(unit).get(key)), None)
      val (_, first) = verify(on)
      assert(!resolved(first, id), first.toString)
      val (done, lines) = fill(on)
      assert(done, lines.toString)
      assert(lines.contains(MongoSearchCommands.heldLine(id, Walk.HeldOmission(HeldPiecesProof.Reason.Posting)).text), lines.toString)
      assertEquals(on.head(id), None)
      val committed = on.snapshot
      val (again, replay) = fill(on)
      assert(again && replay.contains(MongoSearchCommands.heldLine(id, Walk.HeldOmission(HeldPiecesProof.Reason.Posting)).text), replay.toString)
      assertEquals(on.snapshot, committed)
      val (clean, findings) = verify(on)
      assert(!clean, findings.toString)
      assert(about(findings, id).exists(_.result == Verdict.HeldOmission(HeldPiecesProof.Reason.Posting)), findings.toString)
      assert(!resolved(findings, id))
    }}
  }

  test("an incomplete held walk makes the answer false while the ordinary walk's outcome is reported on its own") {
    timed("incomplete held walk") { planted(2, 3) { (on, ids) =>
      val Vector(damaged, other) = ids: @unchecked
      val _ = install(on, damaged)
      on.db.store().write { unit =>
        val key = MongoHeldRestoreJournal.currentKey(damaged)
        val journal = MongoHeldRestoreJournal.collection.in(unit)
        val changed = journal.get(key).get.clone()
        val _ = changed.put("receipt", BsonNull.VALUE)
        journal.put(changed)
      }
      assertEquals(MongoHeldSwitchFixture.row(on.switch, damaged).get.receipt, None)
      val (done, lines) = fill(on)
      assert(!done, lines.toString)
      assertEquals(lines.last, MongoSearchCommands.finalOutcome(true, false))
      assert(lines.contains(MongoSearchCommands.ordinaryOutcome(true)) && lines.contains(MongoSearchCommands.heldOutcome(false)), lines.toString)
      assert(lines.contains(MongoSearchCommands.heldLine(damaged, Walk.ConflictingPoint).text), lines.toString)
      assert(lines.contains(MongoSearchCommands.heldLine(other, Walk.Installed).text), lines.toString)
    }}
  }

  test("a moved deployment is refused by the ordinary walk with the store's own code, the held walk does not run, nothing is written") {
    timed("moved deployment") { planted(2) { (on, ids) =>
      val stale = on.command
      started(on.db, earlier)(_ => ())
      started(on.db, later) { current =>
        val committed = current.snapshot
        val lines = Vector.newBuilder[String]
        val refusal = intercept[DomainError](stale.fill(Duration.Zero, line => { lines += line; () }).unsafeRunSync())
        assertEquals(refusal.code, "config")
        assert(lines.result().forall(!_.contains("session=")), lines.result().toString)
        assertEquals(current.snapshot, committed)
        assertEquals(current.head(ids.head), None)
      }
    }}
  }

  test("128 restore prefixes are walked by the command; the 129th is refused whole with the ordinary walk already reported") {
    timed("prefix limit") { MongoFixture { f => MongoHeldFillFixture.joined(f) { (startup, resolution) =>
      val storage = startup.storage
      val journal = MongoHeldRestoreJournal.collection
      def anchor(n: Long): Unit = storage.writing { unit =>
        unit.admit(1, journal.entries)
        journal.in(unit).insert(new BsonDocument("_id", ponygirls.mongodb.Doc.text(Keys.of(Keys.id(new UUID(0L, n)), Keys.text("anchor"), Keys.number(0)))))
      }
      (1L to 128L).foreach(anchor)
      val commands = new MongoSearchCommands(MongoHeldVerifyFixture.settings(f, Fixtures.config()), resolution)
      val ((complete, within), statement, wall) = profiled(f) {
        val lines = Vector.newBuilder[String]
        commands.fill(Duration.Zero, line => { lines += line; () }).unsafeRunSync() -> lines.result()
      }
      println(f"MongoDB strict fill 128 prefixes: wall $wall%.3f s, longest statement $statement ms")
      assert(complete, within.toString)
      anchor(129L)
      val committed = image(f)
      val lines = Vector.newBuilder[String]
      val ((), statement129, wall129) = profiled(f) {
        val refused = intercept[RetrievalError](commands.fill(Duration.Zero, line => { lines += line; () }).unsafeRunSync())
        assertEquals(refused.reason, Some(UnavailableReason.CapacityExceeded))
      }
      println(f"MongoDB strict fill 129 prefixes: wall $wall129%.3f s, longest statement $statement129 ms")
      assert(lines.result().contains(MongoSearchCommands.ordinaryOutcome(true)), lines.result().toString)
      assertEquals(image(f), committed)
    }}}
  }
}
