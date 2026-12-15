package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.HeldFillWalk.MissingAuthority
import chronicle.plugins.{StoreLaunch, StoreModules}
import chronicle.storage.files.ByteFailure
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import ponygirls.auth.IndexingChoice
import ponygirls.clickhouse.{FaultProxy, Planted, ReadView, Row, WriteView, Wire as NativeWire, WireAnswer, WireRequest}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestSource}
import ponygirls.retrieval.clickhouse.ClickHouseManifestLedger
import ponygirls.runtime.StartFailure.unstage
import ponygirls.storage.Store
import scala.collection.mutable.ArrayBuffer
import scala.concurrent.duration.*
import scala.util.{Failure, Success, Try, Using}

/** The strict maintenance commands of the selected ClickHouse launcher: `search-fill [PACE_MS]` and `search-verify-held`.
  * The cases that go through `DarkStoreProcess.command` use the production module and a configuration file, as the process
  * does. The ones that need a place between two of the command's own steps (a deployment that moves, a lost reply, a
  * metered statement) use the same class the launcher builds, over a storage of the case's own. */
final class ClickHouseStrictSearchCommandsTest extends ClickHouseAdmissionLoad {
  import ClickHouseHeldInstallFixture.{Earlier, world}
  import ClickHouseHeldVerifyFixture.{lane as verifier, run as heldRun, start}
  import ClickHousePiecesFillFixtures.{Owner, World, choice}
  import ClickHouseSearchFillFixture.{load, readIndex, slots}
  import ClickHouseSelectedFixture.*
  import PiecesPreparationJournal.{Key, Reason, Receipt}
  override val munitTimeout = ClickHouseAdapter.LegBound

  private val watch = EmbeddingIdentity.Watch.production
  private val ledger = new ClickHouseManifestLedger(EmbeddingLedger.namespace)

  /** One command through the process entrance: its answer and every line it printed, as the operator sees them. */
  private def run(path: String, name: String, arguments: String*): (Try[Boolean], Vector[String]) = {
    val printed = Vector.newBuilder[String]
    val answer = Try(DarkStoreProcess.command(path, StoreModules.production, StoreLaunch.Command(name, arguments.toList), watch,
      line => { printed += line; () }).unsafeRunSync())
    val lines = printed.result()
    println(s"strict $name ${arguments.toList}: $answer; printed ${lines.size} lines: ${lines.mkString(" | ")}")
    answer -> lines
  }
  private def ok(path: String, name: String, arguments: String*): (Boolean, Vector[String]) = {
    val (answer, lines) = run(path, name, arguments*)
    answer.get -> lines
  }
  /** A refusal is told by its stage and its code, never by its message. */
  private def refusal(answer: Try[Boolean], stage: String): DomainError = answer match {
    case Failure(error) =>
      val (where, _, cause) = unstage(error)
      assertEquals(where, stage, cause.toString)
      cause match {
        case typed: DomainError => typed
        case other => fail(s"expected a typed refusal, got $other")
      }
    case Success(done) => fail(s"the command answered $done instead of refusing at $stage")
  }

  /** The selected deployment of a fixture-created archive: the launcher's own declared start, on a database that has none,
    * BEFORE the fixture's world is constructed over it. A ledgerless archive is never adopted to satisfy the fixture. */
  private def initialized(f: ClickHouseFixture, config: Config): Unit =
    file(settings(config), f.db.endpoint, None)(path => serve(path).use(_ => IO.unit).unsafeRunSync())
  private def restoring(config: Config): Config = config.copy(embedding = config.embedding.copy(model = "restore deployment"))

  private def tableNames(f: ClickHouseFixture): Set[String] =
    f.db.rows("SELECT name FROM system.tables WHERE database = currentDatabase()").map(_.text("name")).toSet
  private def preference(w: World): Option[Row] = {
    val (kind, key) = OwnerAccess.preference(Owner)
    w.independent.readSnapshot((view, _, _, _) => view.get(kind, key))
  }
  private def installed(w: World, key: Key): Unit = {
    val seen = w.seen(key)
    assert(seen.point.life.live && seen.point.head.nonEmpty, s"nothing is installed for ${key.session}")
    assertEquals(seen.history.lastOption.flatMap(_.receipt), seen.point.head.map(h => Receipt.Installed(h.pin)))
  }

  /** The held verifier reads the stored ranges of every installed stage: an installed publication is clean and no
    * "unproved ranges" finding is printed at its address. */
  private def installedHeldVerdict(clean: Boolean, printed: Seq[String], sessions: Seq[UUID]): Unit = {
    assert(clean, s"the held verifier does not find an installed publication clean: ${printed.mkString("; ")}")
    sessions.foreach { id =>
      assert(!printed.exists(line => line.contains("Unproved(step=Ranges") && line.contains(s"session=$id")), s"unproved ranges for $id")
    }
  }

  /** What the command printed is what an independent verifier over the same store finds, finding for finding. */
  private def sameAsAlone(printed: Vector[String], clean: Boolean, alone: (Boolean, Vector[HeldSearchVerify.Finding])): Unit = {
    assertEquals(clean, alone._1)
    assertEquals(printed.init, alone._2.map(finding => ClickHouseStrictSearchCommands.render(finding)))
  }

  private def adopted(w: World): AdoptedManifest = w.storage.writing(view =>
    ledger.on(view).adopt(EmbeddingManifest(EmbeddingSpaceDescriptor.from(w.config.embedding), None), ManifestSource.Declared, Instant.now()))

  /** The ledger leaves the held space and returns to the identical payload: another placed entry, the same manifest. */
  private def returned(w: World, held: AdoptedManifest): Unit = {
    val competing = w.another(UnitSeam.none)
    val other = w.config.embedding.copy(revision = "other-space")
    competing.writing(view => ledger.on(view).adopt(EmbeddingManifest(EmbeddingSpaceDescriptor.from(other), None), ManifestSource.Declared, Instant.now()))
    assertEquals(competing.writing(view => ledger.on(view).adopt(held.manifest, held.source, held.adoptedAt)), held, "the return reused the whole payload")
  }

  /** The deployment leaves its space and comes back to the identical one: two more rows of the newest space change, the
    * last of them naming exactly the deployed profile and space, as the original did. Each is read back independently. */
  private def away(w: World): Unit = {
    val deployed = w.catalog.preferred
    def newest = w.independent.readSnapshot((view, _, _, _) => view.range(SpaceChangeRow.latest).headOption)
    for ((profile, space) <- List(("other-profile", "other-space"), (deployed.profile, deployed.embedding.id))) {
      val order = newest.fold(1L)(row => SpaceChangeRow.value(row)._1 + 1L)
      val row = SpaceChangeRow.row((order, EmbeddingSpaceChange.Record(Instant.now(), profile, space, 0, 0, 0, 0, 0, 0, 0)))
      w.storage.writing(_.put(row))
      assertEquals(newest, Some(row))
    }
  }

  test("an invalid argument is refused before any contact; an unprepared archive is refused strictly and nothing is created") {
    ClickHouseFixture { fixture => Using.resource(new FaultProxy(fixture.db.endpoint.uri)) { proxy =>
      val config = settings(Fixtures.config())
      file(config, fixture.db.endpoint.copy(uri = proxy.uri), None) { path =>
        // The pace belongs to the fill, the verifiers take what they take, and a verb that is none of ours is unavailable.
        val judged = List(("search-fill", List("x"), "config"), ("search-fill", List("-1"), "config"), ("search-fill", List("1", "2"), "config"),
          ("search-fill", List("99999999999999999999"), "config"), ("search-verify-held", List("pieces"), "invalid"),
          ("search-verify", List("held"), "invalid"), ("search-purge", Nil, "unavailable"))
        for ((name, arguments, code) <- judged) assertEquals(refusal(run(path, name, arguments*)._1, name).code, code, s"$name $arguments")
        assertEquals(proxy.calls, Nil, "an invalid argument reached the store")
        val valid = List("search-fill" -> List.empty[String], "search-fill" -> List("5"), "search-verify-held" -> List.empty[String])
        for ((name, arguments) <- valid) {
          assertEquals(refusal(run(path, name, arguments*)._1, name).code, "migration-required")
          assertEquals(tableNames(fixture), Set.empty[String], s"$name prepared a bare database")
        }
        assertEquals(tableNames(fixture), Set.empty[String])
        prepare(config, fixture.db.endpoint)
        val prepared = tableNames(fixture)
        val committed = slots(fixture)
        for ((name, arguments) <- valid) assertEquals(refusal(run(path, name, arguments*)._1, name).code, "migration-required")
        assertEquals(tableNames(fixture), prepared)
        assertEquals(slots(fixture), committed)
      }
    }}
  }

  test("search-fill reinstalls a head and pieces, repairs a detached projected head once, writes nothing on replay; verification agrees") {
    ClickHouseFixture { f =>
      initialized(f, PiecesCarryFixture.config)
      val w = world(f)
      val (key, claim) = w.root(2)
      val id = key.session
      file(settings(w.config), f.db.endpoint, None) { path =>
        // The launcher's own start leaves the admission facts that a fixture's storage does not write; verification judges them.
        serve(path).use(_ => IO.unit).unsafeRunSync()
        assert(!ok(path, "search-verify", "pieces")._1, "the unfilled archive verified clean")
        assert(ok(path, "search-fill", "2")._1)
        installed(w, key)
        assertEquals(readIndex(w, id)._2.head.map(_.pin.version), Some(claim.revision.toString))
        val (piecesPoint, _) = readIndex(w, id)
        val history = w.seen(key).history
        assert(ok(path, "search-verify", "pieces")._1)
        val landed = slots(f)
        assert(ok(path, "search-fill")._1)
        assertEquals(slots(f), landed, "the replay wrote")
        // The real projected head is detached: the head index alone is repaired, the pieces and their journal are not touched.
        w.units.write { (_, _, heads) => require(PiecesPurge.detach(heads, id.toString)) }
        val detached = readIndex(w, id)._2
        assert(detached.head.isEmpty && !detached.life.live)
        assert(ok(path, "search-fill")._1)
        val (pieces, heads) = readIndex(w, id)
        assert(heads.life.live)
        assertEquals(heads.head.map(_.pin.version), Some(claim.revision.toString))
        assertEquals(pieces, piecesPoint)
        assertEquals(w.seen(key).history, history, "the pieces were prepared a second time")
        assert(ok(path, "search-verify", "pieces")._1)
        val (clean, printed) = ok(path, "search-verify-held")
        installedHeldVerdict(clean, printed, List(id))
      }
    }
  }

  test("an ordinary walk that is incomplete still lets the held walk run; the fill answers false until the open upload is gone") {
    ClickHouseFixture { f =>
      import UploadFixtures.*
      initialized(f, PiecesCarryFixture.config)
      val w = world(f)
      val named = source()
      val base = header(3) ++ pi("m1", "s", "user", "base", 1)
      val next = base ++ pi("m2", "m1", "user", "extension", 2)
      val id = w.storage.ingest(Owner, request(named, 0, base)).sessionId
      val uploads = w.storage.uploadStore(UploadPolicy.production)
      val upload = uploads.open(Owner, declaration(named, 1, next, Some(base))).uploadId
      file(settings(w.config), f.db.endpoint, None) { path =>
        val landed = slots(f)
        val (answer, lines) = ok(path, "search-fill")
        assert(!answer)
        assert(lines.contains(ClickHouseStrictSearchCommands.finalLine(ordinary = false, held = true)), "the held walk did not run behind the incomplete ordinary walk")
        assertEquals(slots(f), landed, "the deferred repair wrote")
        assert(readIndex(w, id)._2.head.isEmpty)
        uploads.abort(Owner, upload)
        assert(ok(path, "search-fill")._1)
        assertEquals(readIndex(w, id)._2.head.map(_.pin.version), Some("1"))
      }
    }
  }

  test("held fill: an earlier-space publication installs with indexing off and consent unchanged; the held verifier is independent and not clean") {
    ClickHouseFixture { f =>
      initialized(f, restoring(PiecesCarryFixture.config))
      val w = world(f)
      val (key, _) = w.root(2)
      val id = key.session
      choice(w.storage, IndexingChoice.Disable)
      val e = new Earlier(f, w)
      val catalog = start(e)
      val consent = preference(w)
      assert(consent.nonEmpty)
      file(settings(e.config), f.db.endpoint, None) { path =>
        val (complete, lines) = ok(path, "search-fill")
        assert(complete)
        assert(lines.contains(ClickHouseStrictSearchCommands.render(id, HeldFillWalk.Result.Installed)), "the held installation was not reported")
        val receipt = e.row(id).flatMap(_.receipt).getOrElse(fail("the held walk left no receipt"))
        assertEquals(e.point(id), PiecesSwitch.IndexPoint(receipt.life, Some(receipt.head)))
        assertEquals(preference(w), consent)
        val landed = slots(f)
        assert(ok(path, "search-fill")._1)
        assertEquals(slots(f), landed, "the replay of the installation wrote")
        val (clean, printed) = ok(path, "search-verify-held")
        sameAsAlone(printed, clean, heldRun(verifier(e.storage, catalog)))
        installedHeldVerdict(clean, printed, List(id))
      }
    }
  }

  test("a recorded ordinary omission finishes the fill and leaves verification not clean; the replay writes nothing") {
    ClickHouseFixture { f =>
      initialized(f, PiecesCarryFixture.config)
      val w = world(f)
      val (current, _) = w.root(2)
      assertEquals(w.fill(current), PiecesFill.Outcome.Installed)
      val (omitted, _) = w.root(2)
      assertEquals(w.fill(omitted, limit = 1), PiecesFill.Outcome.NotIndexed(Reason.Count))
      file(settings(w.config), f.db.endpoint, None) { path =>
        val (complete, lines) = ok(path, "search-fill")
        assert(complete, "an omission that was recorded is a finished fill")
        assert(lines.contains(ClickHouseStrictSearchCommands.render(omitted.session, HeldFillWalk.Result.OrdinaryOmission(Reason.Count))))
        val landed = slots(f)
        assert(ok(path, "search-fill")._1)
        assertEquals(slots(f), landed, "the replay wrote")
        val (clean, printed) = ok(path, "search-verify-held")
        assert(!clean, "a recorded omission is not a clean verdict")
        sameAsAlone(printed, clean, heldRun(verifier(w.storage, w.catalog)))
      }
    }
  }

  test("stable damage ends the fill false and is reported by type and session only; the damage is left as it was") {
    ClickHouseFixture { f =>
      initialized(f, PiecesCarryFixture.config)
      val w = world(f)
      val (good, _) = w.root(2)
      val orphan = new UUID(0L, 1L)
      w.units.write { (_, pieces, _) =>
        pieces.createIncarnation(orphan.toString, pieces.incarnation(orphan.toString))(true)
        ()
      }
      val planted = ClickHouseHeldFillPlants.checkpoint(orphan)
      w.storage.writing(_.put(planted))
      def stored = w.independent.readSnapshot((view, _, _, _) => view.get(planted.kind, planted.key))
      assertEquals(stored, Some(planted))
      val life = readIndex(w, orphan)._1
      assert(life.life.live)
      file(settings(w.config), f.db.endpoint, None) { path =>
        val (answer, lines) = run(path, "search-fill")
        assertEquals(answer.get, false)
        assert(lines.contains(ClickHouseStrictSearchCommands.render(orphan, HeldFillWalk.Result.UnfencedWork(orphan, MissingAuthority.SourceRow))))
        assert(!lines.exists(_.contains("0" * 16)), "stored content reached the output")
        installed(w, good)
        assertEquals(stored, Some(planted))
        assertEquals(readIndex(w, orphan)._1, life)
        val (clean, printed) = ok(path, "search-verify-held")
        sameAsAlone(printed, clean, heldRun(verifier(w.storage, w.catalog)))
        assert(!printed.exists(_.contains("0" * 16)), "stored content reached the verdict")
      }
    }
  }

  for (name <- List("search-fill", "search-verify-held")) {
    test(s"$name: a deployment that moved away and back after the launcher observed it is refused before any write") {
      ClickHouseFixture { f =>
        initialized(f, PiecesCarryFixture.config)
        val w = world(f)
        val (key, _) = w.root(2)
        file(settings(w.config), f.db.endpoint, None) { path =>
          val parsed = DarkStoreProcess.read(path)
          val resolved = parsed.embedding match {
            case EmbeddingBlock.Declared(embedding) => parsed.resolved(EmbeddingManifest(EmbeddingSpaceDescriptor.from(embedding), None))
            case _: EmbeddingBlock.Reported => fail("the case requires a declared identity")
          }
          val printed = ArrayBuffer.empty[String]
          var moved = Option.empty[Long]
          val answer = StoreModules.launch(parsed, StoreModules.production, Store.activation(parsed.storage)).use { launch =>
            launch.waited.use(identity).flatMap { observed =>
              val resolution = EmbeddingResolution.declared(resolved, observed.saved)
              IO.blocking { away(w); moved = Some(slots(f)) } *>
                observed.resolve(resolution).strict(resolved, StoreLaunch.Command(name, Nil), line => { printed += line; () }).use(identity)
            }
          }.attempt.unsafeRunSync()
          answer match {
            case Left(error: DomainError) => assertEquals(error.code, ClickHouseHeldReading.OccurrenceChanged)
            case other => fail(s"the stale observation was not refused by type: $other")
          }
          assertEquals(printed.toList, Nil)
          assertEquals(Some(slots(f)), moved, "the stale command wrote")
          val seen = w.seen(key)
          assert(seen.history.isEmpty && seen.point.head.isEmpty && readIndex(w, key.session)._2.head.isEmpty)
          // The same command observed afresh runs: the refusal was of the occurrence, not of the archive.
          val (fresh, _) = ok(path, name)
          if (name == "search-fill") assert(fresh, "the fill that observed the deployment afresh did not complete")
        }
      }
    }
  }

  test("a ledger entry adopted again after another is not the occurrence that was observed, though the saved identity is equal") {
    ClickHouseFixture { f =>
      val w = world(f)
      val held = adopted(w)
      val probed = w.storage.reading(view => ClickHouseStrictSearchCommands.occurrence(view))
      val confirm = (view: ReadView) => Check(ledger.current(view) == Some(held), "conflict", "the ledger changed")
      ClickHouseStrictSearchCommands.bind(w.storage, w.catalog, Some(held), probed, confirm)
      returned(w, held)
      w.storage.reading(view => confirm(view))
      val before = slots(f)
      val refused = intercept[DomainError](ClickHouseStrictSearchCommands.bind(w.storage, w.catalog, Some(held), probed, confirm))
      assertEquals(refused.code, ClickHouseHeldReading.OccurrenceChanged)
      assertEquals(slots(f), before)
    }
  }

  test("a deployment that moves between the ordinary and the held walk ends the command with the committed ordinary prefix standing") {
    ClickHouseFixture { f =>
      val w = world(f)
      val (key, _) = w.root(2)
      val commands = ClickHouseStrictSearchCommands.bind(w.storage, w.catalog, None, w.storage.reading(view => ClickHouseStrictSearchCommands.occurrence(view)), _ => ())
      val printed = ArrayBuffer.empty[String]
      var moved = Option.empty[Long]
      val answer = Try(commands.fill(Duration.Zero, line => { printed += line; () }, IO.blocking { away(w); moved = Some(slots(f)) }).unsafeRunSync())
      println(s"strict fill moved between the walks: $answer; printed ${printed.mkString(" | ")}")
      answer match {
        case Failure(error: DomainError) => assertEquals(error.code, ClickHouseHeldReading.OccurrenceChanged)
        case other => fail(s"the held walk ran under another occurrence: $other")
      }
      installed(w, key)
      assertEquals(Some(slots(f)), moved, "the held walk wrote after the move")
      // The delivered verdict of the same command is not clean either.
      val verdict = Try(commands.verifyHeld(line => { printed += line; () }).unsafeRunSync())
      assertEquals(verdict.toOption, Some(false))
      assert(printed.exists(_.contains(ClickHouseHeldReading.OccurrenceChanged)))
    }
  }

  test("a lost acknowledgement of the ordinary installation is settled by its exact receipt: counted once, and the walk goes on") {
    ClickHouseFixture { f =>
      val w = world(f)
      val (key, _) = w.root(2)
      var committed = Option.empty[Long]
      val lost = StorageFailure(StorageFailureClass.OutcomeUnknown, None, new IllegalStateException("test lost finish reply"))
      val seam = new UnitSeam {
        def unit[A](name: String, work: WriteView => A): WriteView => A = work
        def left(name: String): Unit = if (name == ClickHousePiecesFill.Finish && committed.isEmpty) {
          committed = Some(slots(f))
          throw lost
        }
      }
      val on = w.another(seam)
      val commands = ClickHouseStrictSearchCommands.bind(on, w.catalog, None, on.reading(view => ClickHouseStrictSearchCommands.occurrence(view)), _ => ())
      val printed = ArrayBuffer.empty[String]
      val complete = commands.fill(Duration.Zero, line => { printed += line; () }).unsafeRunSync()
      assert(committed.nonEmpty, "the finish never committed")
      assert(complete)
      installed(w, key)
      assertEquals(w.seen(key).history.size, 1, "the installation was prepared or counted twice")
    }
  }

  test("on a file-placed archive both held commands run on the held ordinary root; another directory in its place is refused for every command, which writes nothing and repairs nothing") {
    ClickHouseFixture { fixture => filesRoot(fixture.db) { parent =>
      val privateAccess = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
      val root = Files.createDirectory(parent.resolve("raw"), privateAccess)
      val config = settings(Fixtures.config())
      prepare(config, fixture.db.endpoint)
      file(config, fixture.db.endpoint, Some(root)) { path =>
        serve(path).use(_ => IO.unit).unsafeRunSync()
        val engine = fixture.engine()
        val head = engine.read(_.head).unsafeRunSync()
        val tables = tableNames(fixture)
        def listing = Using.resource(Files.list(root))(_.count())
        val files = listing
        val verbs = List("search-verify" -> List("pieces"), "search-fill" -> List.empty[String], "search-fill" -> List("5"), "search-verify-held" -> List.empty[String])
        // The valid ordinary root: every command runs on it. The archive is empty, so nothing is written either way.
        for ((name, arguments) <- verbs) assert(ok(path, name, arguments*)._1, s"$name on the held ordinary root")
        assertEquals(engine.read(_.head).unsafeRunSync(), head)
        assertEquals(tableNames(fixture), tables)
        assertEquals(listing, files)
        // Every command stays on the root it is bound to: another directory in its place is refused by the binding with no
        // line, and the right one runs again. Nothing is written, adopted or made in either directory.
        val away = parent.resolve("held")
        Files.move(root, away)
        Files.createDirectory(root, privateAccess)
        try for ((name, arguments) <- verbs) {
          val (answer, lines) = run(path, name, arguments*)
          answer match {
            case Failure(error) =>
              val (where, _, cause) = unstage(error)
              assertEquals(where, name)
              assert(cause.isInstanceOf[ByteFailure.Binding], cause.toString)
            case Success(done) => fail(s"$name answered $done over another root")
          }
          assertEquals(lines, Vector.empty[String], s"$name printed a line over another root")
        } finally {
          assertEquals(listing, 0L)
          Files.delete(root)
          Files.move(away, root)
        }
        for ((name, arguments) <- verbs) assert(ok(path, name, arguments*)._1, s"$name on the held ordinary root again")
        assertEquals(engine.read(_.head).unsafeRunSync(), head)
        assertEquals(tableNames(fixture), tables)
      }
    }}
  }

  private final case class Statement(kind: String, rows: Long, bytes: Long, elapsed: Long)
  private final class Meter(under: NativeWire) extends NativeWire {
    private val seen = new ConcurrentLinkedQueue[Statement]
    def drain(): Vector[Statement] = Iterator.continually(Option(seen.poll())).takeWhile(_.nonEmpty).flatten.toVector
    def send(request: WireRequest): WireAnswer = {
      val start = System.nanoTime()
      val answer = under.send(request)
      val elapsed = System.nanoTime() - start
      val summary = answer.summary.flatMap(io.circe.parser.parse(_).toOption).map(_.hcursor)
      def read(field: String) = summary.flatMap(c => c.get[Long](field).toOption.orElse(c.get[String](field).toOption.flatMap(_.toLongOption))).getOrElse(0L)
      val kind = if (ClickHouseFixture.text(request).contains("held-fill keys")) "held key page" else ClickHouseFixture.named(request)
      seen.add(Statement(kind, read("read_rows"), read("read_bytes"), elapsed))
      answer
    }
  }

  // The held directory reads every physical version of four kinds in one statement, bound at ScanRows, and the ordinary
  // page every version of two. The largest plant that c11a measured admitted (a kind both walks read) is admitted through
  // the command; one version over the bound in a kind that only the held walk reads is refused whole by the held directory
  // after the ordinary walk completed; one over in a kind the ordinary walk reads is refused by it, and no held statement
  // follows. The numbers are printed.
  for ((kind, versions, refused, held) <- List(
      (ChronicleKinds.Tombstone.name, ClickHouseSearchFillRows.ScanRows.toInt - 1024, false, true),
      (ChronicleKinds.HeldPieces.name, ClickHouseSearchFillRows.ScanRows.toInt + 1, true, true),
      (ChronicleKinds.Tombstone.name, ClickHouseSearchFillRows.ScanRows.toInt + 1, true, false))) {
    test(s"limit: $versions physical versions of $kind are ${if (!refused) "admitted" else if (held) "refused whole by the held directory" else "refused whole by the ordinary walk, before the held walk"}") {
      ClickHouseFixture { f =>
        new Planted(f.db).generated(kind, versions, deleted = true, body = "")
        val w = world(f)
        val meter = new Meter(f.db.wire())
        val on = f.storage(f.over(_ => meter), w.config)
        val commands = ClickHouseStrictSearchCommands.bind(on, w.catalog, None, on.reading(view => ClickHouseStrictSearchCommands.occurrence(view)), _ => ())
        meter.drain()
        val before = slots(f)
        val host = load
        val begin = System.nanoTime()
        val answer = Try(commands.fill(Duration.Zero, _ => (), IO.unit).unsafeRunSync())
        val elapsed = (System.nanoTime() - begin) / 1e6
        val statements = meter.drain()
        val pages = statements.filter(_.kind == "held key page")
        println(f"fill over $versions planted versions of $kind: $answer after $elapsed%.1f ms at load $host to $load; ${statements.size} statements; " +
          s"${pages.size} held key pages: ${pages.map(p => s"${p.rows} rows/${p.bytes} bytes/${p.elapsed / 1000000L} ms").mkString(", ")}; " +
          s"slowest statement ${statements.maxByOption(_.elapsed).fold(0L)(_.elapsed / 1000000L)} ms (${statements.maxByOption(_.elapsed).fold("")(_.kind)}), " +
          s"most rows ${statements.maxByOption(_.rows).fold(0L)(_.rows)}")
        assertEquals(slots(f), before, "a command over an empty archive wrote")
        assertEquals(pages.nonEmpty, held)
        if (refused) answer match {
          case Failure(error: DomainError) => assertEquals(error.code, "read-budget")
          case other => fail(s"the scan over the bound was not refused whole: $other")
        } else assertEquals(answer.toOption, Some(true))
      }
    }
  }
}
