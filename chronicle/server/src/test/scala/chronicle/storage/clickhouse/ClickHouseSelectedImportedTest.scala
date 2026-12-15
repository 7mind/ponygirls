package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import chronicle.plugins.StoreLaunch
import chronicle.plugins.StoreModules
import chronicle.storage.clickhouse.ClickHouseSelectedImportedFixture.Import
import chronicle.storage.files.{FileLayout, RootBinding}
import chronicle.storage.transfer.{Refusal, TargetStanding, TransferFailure}
import chronicle.storage.transfer.Fixtures as SourceFixture
import chronicle.storage.transfer.Manifest.Bounds
import java.net.{InetAddress, ServerSocket}
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import ponygirls.clickhouse.{Columns, EngineConfig, Row, TestDatabase}
import ponygirls.retrieval.{EmbeddingManifest, ManifestSource, RetrievalLayout, RetrievalProfile}
import ponygirls.retrieval.clickhouse.{ClickHouseManifestLedger, ClickHouseRetrieval}
import ponygirls.runtime.StartFailure.unstage
import ponygirls.storage.Store
import scala.collection.mutable.ArrayBuffer
import scala.util.{Failure, Success, Try, Using}

/** The selected launcher on a completed Store import. The import is REAL and made under the bounds of the transfer command
  * and the authority of the configuration file that the launcher reads ([[ClickHouseSelectedImportedFixture]]); every case
  * goes through the production module and that file, as the process does. A refusal is told by its stage and its code or
  * type, never by its message; a plant is made in the store's own stored form and read back independently. */
final class ClickHouseSelectedImportedTest extends ClickHouseAdmissionLoad {
  import ClickHouseSelectedFixture.*

  override val munitTimeout = ClickHouseAdapter.LegBound

  private val watch = EmbeddingIdentity.Watch.production
  private val production = Bounds.Production
  private val ledger = new ClickHouseManifestLedger(EmbeddingLedger.namespace)

  /** The configuration as the launcher resolves it from the file: the trusted authority of the import. */
  private def resolved(path: String): Config = {
    val parsed = DarkStoreProcess.read(path)
    parsed.embedding match {
      case EmbeddingBlock.Declared(embedding) => parsed.resolved(EmbeddingManifest(EmbeddingSpaceDescriptor.from(embedding), None))
      case _: EmbeddingBlock.Reported => fail("the case requires a declared identity")
    }
  }

  private def timed[A](what: String)(work: => A): A = {
    val started = System.nanoTime()
    def load = java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
    val before = load
    try work finally println(f"selected imported: $what ${(System.nanoTime() - started) / 1e9}%.3f s; load $before%.2f -> $load%.2f")
  }

  private def head(f: ClickHouseFixture): Long = f.db.rows("SELECT max(seq) AS head FROM control").head.whole("head")
  private type Image = (Vector[(String, String)], Vector[(Long, String, String, String, Long, String)])
  /** Every definition and every physical row of `control`, read back independently of the product. */
  private def image(f: ClickHouseFixture): Image = (
    f.db.rows("SELECT name, create_table_query FROM system.tables WHERE database = currentDatabase() ORDER BY name")
      .map(row => row.text("name") -> row.text("create_table_query")),
    f.db.rows("SELECT seq, kind, key, body, deleted, commit_id FROM control ORDER BY seq, kind, key, commit_id")
      .map(row => (row.whole("seq"), row.text("kind"), row.text("key"), row.text("body"), row.whole("deleted"), row.text("commit_id"))))
  private def bound(world: Import): Boolean = run(world.engine.read(view => ClickHouseImportedStoreEvidence.bindings(view, world.catalogue)))
  private def run[A](work: IO[A]): A = work.unsafeRunSync()

  /** One command through the process entrance: its answer and every line it printed. */
  private def command(path: String, name: String, arguments: String*): (Try[Boolean], Vector[String]) = {
    val printed = Vector.newBuilder[String]
    val began = System.nanoTime()
    val answer = Try(DarkStoreProcess.command(path, StoreModules.production, StoreLaunch.Command(name, arguments.toList), watch,
      line => { printed += line; () }).unsafeRunSync())
    val lines = printed.result()
    val load = java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
    println(f"selected imported $name ${arguments.toList}: ${(System.nanoTime() - began) / 1e9}%.3f s at load $load%.2f; $answer; printed ${lines.size} lines: ${lines.mkString(" | ")}")
    answer -> lines
  }
  /** The stage and the cause of a failed answer. */
  private def failed[A](answer: Try[A]): (String, Throwable) = answer match {
    case Failure(error) => val (where, _, cause) = unstage(error); where -> cause
    case Success(done) => fail(s"the call answered $done instead of refusing")
  }
  private def code(cause: Throwable): String = cause match {
    case typed: DomainError => typed.code
    case failure: TransferFailure => fail(s"expected a code, got a transfer refusal ${failure.code}")
    case other => fail(s"expected a typed refusal, got $other")
  }
  private def serving(path: String): (String, Throwable) = failed(Try(serve(path).use(_ => IO.unit).unsafeRunSync()))
  private val Verbs = List("search-verify" -> List("pieces"), "search-fill" -> List.empty[String], "search-verify-held" -> List.empty[String])

  private val Evidence = ClickHouseSelectedFailures.importedAnswer(ClickHouseImportedStoreStart.Reason.Evidence).code
  private val Declaration = ClickHouseSelectedFailures.importedAnswer(ClickHouseImportedStoreStart.Reason.Declaration).code
  private val InheritedFiles = ClickHouseSelectedFailures.importedAnswer(ClickHouseImportedStoreStart.Reason.Placement).code
  private val Registry = ClickHouseSelectedFailures.importedAnswer(ClickHouseImportedStoreStart.Reason.Registry).code
  private val Changed = ClickHouseSelectedFailures.answer(ClickHouseDeclaredBootstrap.Reason.Moved).code

  /** `path` refuses with `expected` by serving and by each strict verb, and by the stopped report where it is asked, and the
    * database is as it was. `observation`: the refusal is the observation's (every one of them is refused at the stage
    * `identity`, and the stopped report with them); otherwise it is the checked start's, which the report does not run. */
  private def refuses(f: ClickHouseFixture, path: String, expected: String, observation: Boolean, report: Boolean): Unit = {
    val before = image(f)
    val (stage, cause) = serving(path)
    if (observation) assertEquals(stage, "identity")
    assertEquals(code(cause), expected)
    for ((name, arguments) <- if (report) Verbs :+ ("collect-store" -> List.empty[String]) else Verbs) {
      val (answer, lines) = command(path, name, arguments*)
      val (where, error) = failed(answer)
      if (observation) assertEquals(where, "identity", name)
      assertEquals(code(error), expected, name)
      assertEquals(lines, Vector.empty[String], s"$name printed before it refused")
    }
    assertEquals(image(f), before, "a refusal changed the database")
  }

  test("a real completed Store import is started: the first serving binds the namespaces, an ordinary write and a reopen keep the original completion") {
    ClickHouseFixture { f =>
      val config = settings(ClickHouseSelectedImportedFixture.configuration())
      file(config, f.db.endpoint, None) { path =>
        val world = new Import(f, resolved(path), production, None)
        val done = timed("real import")(world.complete())
        val probed = run(ClickHouseImportedStoreStart.probe(world.settings))
        assert(!bound(world), "the import leaves both namespaces unbound")
        val completed = head(f)
        val request = Fixtures.snapshot()
        val began = System.nanoTime()
        def load = java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
        // The selected ports of the first start: an ordinary write by the owner and a read of it. (The account projection of
        // a login is the ordinary start's own; this import's source has no accounts, so no sign-in is made here.)
        val receipt = serve(path).use { running => IO.blocking {
          println(f"selected imported: complete startup with the first binding ${(System.nanoTime() - began) / 1e9}%.3f s; load $load%.2f")
          val written = running.root.archive.ingest("a", request)
          assertEquals(running.root.reads.messages("a", written.sessionId, 0, 10, None).messages, request.messages)
          written
        }}.unsafeRunSync()
        assert(bound(world), "the first serving binds both namespaces")
        assert(head(f) > completed, "the binding and the write follow the completion")
        serve(path).use(running => IO.blocking(assertEquals(running.root.reads.messages("a", receipt.sessionId, 0, 10, None).messages, request.messages))).unsafeRunSync()
        // A listener that cannot bind: the start of a bound store writes nothing and releases what it held.
        val settled = head(f)
        Using.resource(new ServerSocket(0, 1, InetAddress.getLoopbackAddress)) { occupied =>
          file(config.copy(listenPort = occupied.getLocalPort), f.db.endpoint, None) { busy =>
            val (where, cause) = serving(busy)
            assertEquals(where, "bind")
            assert(cause.isInstanceOf[java.net.BindException], cause.toString)
          }
        }
        assertEquals(head(f), settled, "a start of a bound store wrote")
        serve(path).use(_ => IO.unit).unsafeRunSync()
        assertEquals(head(f), settled, "a start of a bound store wrote")
        // Everything is closed. The completion is the original one, at a later head.
        assertEquals(run(ClickHouseImportedStoreStart.probe(world.settings)).occurrence, probed.occurrence)
        assertEquals(world.standing, TargetStanding.Complete(done))
      }
    }
  }

  test("strict commands and the stopped report on the exact Store successor never bind an unstarted import; after the first start they run and report") {
    ClickHouseFixture { f =>
      val config = settings(ClickHouseSelectedImportedFixture.configuration())
      file(config, f.db.endpoint, None) { path =>
        val world = new Import(f, resolved(path), production, None)
        world.complete()
        val unstarted = image(f)
        // Before: the stopped report's inventory refuses a store whose namespaces are unbound, and prints nothing. No
        // command binds them to obtain an answer; what the verbs answer is printed, and nothing is written.
        val (reported, none) = command(path, "collect-store")
        failed(reported)._2 match {
          case ClickHouseCollectionInventory.Refused(reason) => assertEquals(reason, ClickHouseCollectionInventory.Reason.ManifestBinding)
          case other => fail(s"expected the inventory's refusal of an unbound namespace, got $other")
        }
        assertEquals(none, Vector.empty[String])
        for ((name, arguments) <- Verbs) assert(!command(path, name, arguments*)._1.toOption.contains(true), s"$name answered clean on an unbound store")
        assertEquals(image(f), unstarted, "a strict command on an unstarted import wrote")
        assert(!bound(world))

        serve(path).use(_ => IO.unit).unsafeRunSync()
        assert(bound(world), "the first serving binds both namespaces")
        val settled = head(f)
        // After: the witness fill (ordinary, then held), the ordinary verification and the held verification run on the
        // successor, and the report is the one report and the refusal of deletion.
        for ((name, arguments) <- Verbs) {
          val (answer, lines) = command(path, name, arguments*)
          assert(answer.get, s"$name on the started successor: $lines")
        }
        assertEquals(head(f), settled, "a command over an empty successor wrote")
        val (report, lines) = command(path, "collect-store")
        failed(report)._2 match {
          case ClickHouseCollectionReport.Refused(reason) => assertEquals(reason, ClickHouseCollectionReport.Reason.DeletionDisabled)
          case other => fail(s"expected the refusal of deletion, got $other")
        }
        assertEquals(lines.size, 1, "one report, and nothing else")
        assert(lines.head.contains("placement=store") && lines.head.contains("imported=true"), lines.head)
        assertEquals(head(f), settled, "the report wrote")
      }
    }
  }

  private def rewritten(f: ClickHouseFixture, kind: String, to: String, seq: Long): Unit = {
    f.db.command(s"ALTER TABLE control UPDATE commit_id = '$to' WHERE kind = '$kind' AND key = '${ClickHouseTransferRows.Archive}' AND seq = $seq SETTINGS mutations_sync = 2")
    assertEquals(f.db.rows(s"SELECT commit_id FROM control WHERE kind = '$kind' AND key = '${ClickHouseTransferRows.Archive}' AND deleted = 0").head.text("commit_id"), to)
  }

  test("a completed import is refused by its reason, typed and unchanged: damage, another authority or declaration, a disk, a namespace, a stale continuation and file residue") {
    ClickHouseFixture { f =>
      val config = settings(ClickHouseSelectedImportedFixture.configuration())
      file(config, f.db.endpoint, None) { path =>
        val world = new Import(f, resolved(path), production, None)
        val done = world.complete()
        val probed = run(ClickHouseImportedStoreStart.probe(world.settings))
        val parsed = DarkStoreProcess.read(path)
        val trusted = resolved(path)

        // The completion's own token rewritten alone, read back: damaged evidence at the observation (the whole refusal).
        val token = new String(done.head.token.toArray, java.nio.charset.StandardCharsets.UTF_8)
        rewritten(f, ClickHouseTransferRows.CompleteEvent, UUID.randomUUID().toString, done.head.generation)
        timed("whole refusal: damaged occurrence")(serving(path))
        refuses(f, path, Evidence, observation = true, report = true)
        rewritten(f, ClickHouseTransferRows.CompleteEvent, token, done.head.generation)
        assertEquals(run(ClickHouseImportedStoreStart.probe(world.settings)).occurrence, probed.occurrence)

        // Another authority: a user that the import did not know as enabled. The observation passes; the checked start refuses.
        file(config.copy(users = trusted.users.map(u => if (u.id == "zz134") u.copy(enabled = true) else u)), f.db.endpoint, None) { other =>
          timed("whole refusal: another authority")(serving(other))
          refuses(f, other, Declaration, observation = false, report = false)
        }
        // Another declared embedding is not rebound to a historical transfer.
        file(config.copy(embedding = trusted.embedding.copy(revision = "another revision")), f.db.endpoint, None) { other =>
          refuses(f, other, code(ClickHouseSelectedFailures.declaration), observation = false, report = false)
        }
        // A disk is the placement of another archive.
        filesRoot(f.db) { parent =>
          val root = Files.createDirectory(parent.resolve("raw"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
          file(config, f.db.endpoint, Some(root)) { onDisk =>
            refuses(f, onDisk, ClickHouseSelectedFailures.answer(ClickHouseDeclaredBootstrap.Reason.Placement).code, observation = true, report = true)
          }
          assertEquals(Using.resource(Files.list(root))(_.count()), 0L, "a disk was touched")
        }

        // A namespace that the import left unbound: a rule row that is not exact, then data without any rule. Neither is
        // bound by the start, and the other namespace stays as it was.
        val rule = "retrieval.lex-rule"
        val source = "retrieval.source"
        def key(namespace: String): String = java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(namespace.getBytes(java.nio.charset.StandardCharsets.UTF_8))
        val pieces = SessionProjection.piecesNamespace
        def newest(kind: String, k: String): Option[(String, Long)] =
          f.db.rows(s"SELECT body, deleted FROM control WHERE kind = '$kind' AND key = '$k' ORDER BY seq DESC LIMIT 1").headOption.map(row => row.text("body") -> row.whole("deleted"))
        run(world.engine.write(_.put(Row(rule, key(pieces), "another digest", Columns.empty.copy(n1 = ClickHouseRetrieval.Layout.toLong)))))
        assertEquals(newest(rule, key(pieces)).map(_._1), Some("another digest"))
        refuses(f, path, Registry, observation = false, report = false)
        run(world.engine.write(_.delete(rule, key(pieces))))
        assertEquals(newest(rule, key(pieces)).map(_._2), Some(1L))
        val planted = Row(source, key(pieces) + "/planted", "", Columns.empty)
        run(world.engine.write(_.put(planted)))
        assertEquals(newest(source, planted.key).map(_._2), Some(0L))
        refuses(f, path, Registry, observation = false, report = false)
        run(world.engine.write(_.delete(source, planted.key)))
        assertEquals(newest(source, planted.key).map(_._2), Some(1L))
        assert(!bound(world), "a refusal bound a namespace")

        // One observation, continued after the adoption left and returned: its serving start, its strict commands and its
        // stopped report are each refused as a change, with no line and no block; a fresh selection serves.
        StoreModules.launch(parsed, StoreModules.production, Store.activation(parsed.storage)).use { launch =>
          launch.waited.use(identity).flatMap { observed =>
            val resolution = EmbeddingResolution.declared(trusted, observed.saved)
            val open = observed.resolve(resolution)
            IO.blocking {
              val other = world.manifest.copy(space = world.manifest.space.copy(revision = "planted"))
              run(world.engine.write(view => ledger.on(view).adopt(other, ManifestSource.Declared, SourceFixture.now)))
              run(world.engine.write(view => ledger.on(view).adopt(world.manifest, ManifestSource.Declared, SourceFixture.now)))
              assertEquals(f.db.rows(s"SELECT count() AS n FROM control WHERE kind = '${ClickHouseManifestLedger.Kind}' AND deleted = 0").head.whole("n"), 3L)
              image(f)
            }.flatMap { before =>
              val printed = ArrayBuffer.empty[String]
              def answer(work: IO[Any]): IO[Unit] = work.attempt.map {
                case Left(error: DomainError) => assertEquals(error.code, Changed)
                case other => fail(s"the stale continuation was not refused as a change: $other")
              }
              answer(open.serving(trusted, EmbeddingIdentity.declared(resolution, _ => ())).start.use(_ => IO.unit)) *>
                (Verbs :+ ("collect-store" -> List.empty[String])).foldLeft(IO.unit) { (acc, verb) =>
                  acc *> answer(open.strict(trusted, StoreLaunch.Command(verb._1, verb._2), line => { printed += line; () }).use(identity))
                } *> IO {
                  assertEquals(printed.toList, Nil)
                  assertEquals(image(f), before, "a stale continuation wrote")
                }
            }
          }
        }.unsafeRunSync()
        assert(!bound(world))
        serve(path).use(_ => IO.unit).unsafeRunSync()
        assert(bound(world))
        assertEquals(world.standing, TargetStanding.Complete(done))

        // File residue: a Store import has none, and a directory is never inherited here.
        run(world.engine.write(_.put(ClickHouseFileRows.rootRow(ClickHouseFileRows.Root(
          RootBinding(FileLayout.Version, UUID.randomUUID(), UUID.randomUUID(), 1L, 1L), ready = true)))))
        assertEquals(f.db.rows(s"SELECT count() AS n FROM control WHERE kind = '${ChronicleKinds.FileRoot.name}' AND deleted = 0").head.whole("n"), 1L)
        refuses(f, path, InheritedFiles, observation = true, report = true)
      }
    }
  }

  /** Puts the serving reservation row of `reserved` and reads it back from the table, independently of the product: the newest
    * live row of the reservation's kind and key is the planted one, flagged Serving. */
  private def planted(f: ClickHouseFixture, world: Import, reserved: chronicle.storage.transfer.Reservation): Unit = {
    val row = ClickHouseTransferRows.state(reserved, serving = true)
    run(world.engine.write(_.put(row)))
    val stored = f.db.rows(s"SELECT s1, body FROM control WHERE kind = '${ClickHouseTransferRows.State}' AND key = '${ClickHouseTransferRows.Archive}' AND deleted = 0 ORDER BY seq DESC LIMIT 1").head
    assertEquals(stored.text("s1"), ClickHouseTransferRows.Serving)
    assertEquals(stored.text("body"), row.body)
  }

  test("a reserved or verified import, a planted completion and a Files reservation are refused by their own types and change nothing") {
    ClickHouseFixture { f =>
      val config = settings(ClickHouseSelectedImportedFixture.configuration())
      file(config, f.db.endpoint, None) { path =>
        val world = new Import(f, resolved(path), production, None)
        world.reserve()
        // A reservation is a reservation: the transfer owns the database.
        val before = image(f)
        val (stage, cause) = serving(path)
        assertEquals(stage, "identity")
        cause match {
          case failure: TransferFailure => assertEquals(failure.code, Refusal.NotReady)
          case other => fail(s"expected the reservation's answer, got $other")
        }
        assertEquals(image(f), before)
        // Verified is not complete either: the transfer still owns the database, and nothing of the import is started.
        world.verify()
        val verified = image(f)
        val (again, held) = serving(path)
        assertEquals(again, "identity")
        held match {
          case failure: TransferFailure => assertEquals(failure.code, Refusal.NotReady)
          case other => fail(s"expected the reservation's answer, got $other")
        }
        assertEquals(image(f), verified)
        // A Serving flag with a verification and none of a completion's evidence is damaged evidence, not a completed import.
        planted(f, world, world.reservation)
        refuses(f, path, Evidence, observation = true, report = true)
        // A Files reservation, serving: a transferred directory, which this entrance does not start and never touches.
        val files = world.filesReservation(RootBinding(FileLayout.Version, UUID.randomUUID(), UUID.randomUUID(), 1L, 1L))
        planted(f, world, files)
        refuses(f, path, InheritedFiles, observation = true, report = true)
      }
    }
  }

  private val Earlier = 5
  private def earlier(config: Config): Config = config.copy(embedding = config.embedding.copy(dimensions = Earlier, revision = "retained earlier width"))
  private def tableNames(db: TestDatabase): Set[String] = db.rows("SELECT name FROM system.tables WHERE database = currentDatabase()").map(_.text("name")).toSet

  /** A native store of the product, started as the launcher starts it, released again. */
  private def nativeStart(g: ClickHouseFixture, config: Config): Unit = {
    val engine = EngineConfig.production(g.db.endpoint)
    val seen = run(ClickHouseDeclaredBootstrap.probe(engine, config, NativeStoreSettings.Placement.InStore))
    run(ClickHouseDeclaredBootstrap.start(engine, config, EmbeddingResolution.declared(config, seen.saved), NativeStoreSettings.Placement.InStore, seen,
      ClickHouseDeclaredBootstrap.Seam.none).use(_ => IO.unit))
  }
  /** Every table of the database: its engine, settings, keys, definition and ordered columns, as the server stores them, with the
    * database's own name the only thing normalized. */
  private def physical(db: TestDatabase): Map[String, Vector[String]] = {
    def plain(text: String): String = text.replace(db.name, "<database>")
    val columns = db.rows("SELECT table, name, type, position FROM system.columns WHERE database = currentDatabase() ORDER BY table, position")
      .groupMap(_.text("table"))(column => s"${column.whole("position")} ${column.text("name")} ${column.text("type")}")
    db.rows("SELECT name, engine, engine_full, sorting_key, primary_key, partition_key, create_table_query FROM system.tables WHERE database = currentDatabase()")
      .map(table => table.text("name") -> (List("engine", "engine_full", "sorting_key", "primary_key", "partition_key", "create_table_query").map(field => plain(table.text(field))).toVector ++
        columns.getOrElse(table.text("name"), Vector.empty)))
      .toMap
  }
  /** The registered spaces, as the registry stores them. */
  private def spaces(db: TestDatabase): Vector[(String, String)] =
    db.rows(s"SELECT key, argMax(body, seq) AS latest, argMax(deleted, seq) AS gone FROM control WHERE kind = '${ChronicleKinds.Space.name}' GROUP BY key HAVING gone = 0 ORDER BY key")
      .map(row => row.text("key") -> row.text("latest"))
  private type Rule = (String, String, String, String, String, Long, Long, Long, Vector[String], Vector[String], Long)
  /** The latest version of every lexical rule, with every typed field; the sequence, the writer and the commit are not read. */
  private def rules(db: TestDatabase): Vector[Rule] =
    db.rows("SELECT kind, key, argMax(body, seq) AS r_body, argMax(s1, seq) AS r_s1, argMax(s2, seq) AS r_s2, argMax(n1, seq) AS r_n1, argMax(n2, seq) AS r_n2, " +
      "toUnixTimestamp64Micro(argMax(t1, seq)) AS r_t1, argMax(a1, seq) AS r_a1, argMax(a2, seq) AS r_a2, argMax(deleted, seq) AS r_deleted " +
      "FROM control WHERE kind = 'retrieval.lex-rule' GROUP BY kind, key ORDER BY key")
      .map(row => (row.text("kind"), row.text("key"), row.text("r_body"), row.text("r_s1"), row.text("r_s2"), row.whole("r_n1"), row.whole("r_n2"), row.whole("r_t1"), row.texts("r_a1"), row.texts("r_a2"), row.whole("r_deleted")))

  /** The tables of the pieces index of a space of `width` dimensions, as its adapter declares them, that no other width shares. */
  private def widthTables(world: Import, width: Int): Set[String] = {
    def declaredBy(dimensions: Int): Set[String] = new ClickHouseRetrieval(SessionProjection.piecesNamespace,
      Some(RetrievalProfile(world.catalogue.preferred.embedding.copy(dimensions = dimensions), SessionProjection.retrievalPolicy)), SearchPolicy.candidatesPerLeg, None,
      RetrievalLayout.Manifest).tables.map(_.name).toSet
    declaredBy(width) -- declaredBy(world.catalogue.preferred.embedding.dimensions)
  }

  test("an intact import that retains an earlier width is what a native store taken through that width and then the configured one is: tables, definitions, registry and, once served, rules") {
    ClickHouseFixture { f =>
      val config = settings(ClickHouseSelectedImportedFixture.configuration())
      file(config, f.db.endpoint, None) { path =>
        val trusted = resolved(path)
        // The reference: a native store at the earlier width and revision, released, then at the configured declaration.
        val (nativeTables, nativeSpaces, nativeRules) = ClickHouseFixture { g =>
          nativeStart(g, earlier(trusted))
          nativeStart(g, trusted)
          (physical(g.db), spaces(g.db), rules(g.db))
        }
        assertEquals(nativeSpaces.size, 2)
        assertEquals(nativeRules.size, 2, "one rule of each namespace, none of a width")

        // The subject: the real import, and nothing that the case made.
        val world = new Import(f, trusted, production, Some(Earlier))
        timed("real import with a retained width")(world.complete())
        val imported = physical(f.db)
        val transfer = Set(ClickHouseTransferRows.AuthorityTable.name, ClickHouseTransferRows.FamilyTable.name)
        assert(transfer.subsetOf(imported.keySet), "the two tables of the transfer")
        assertEquals(imported.keySet -- transfer, nativeTables.keySet)
        assertEquals(imported -- transfer, nativeTables)
        assertEquals(widthTables(world, Earlier).intersect(imported.keySet), widthTables(world, Earlier))
        // The registry kept the earlier space as its descriptor was registered, and the configured one.
        assertEquals(spaces(f.db), nativeSpaces)
        // Unbound before the first serving; bound exactly as the native store is after it.
        assertEquals(rules(f.db), Vector.empty[Rule])
        serve(path).use(_ => IO.unit).unsafeRunSync()
        assertEquals(rules(f.db), nativeRules)
        assertEquals(physical(f.db) -- transfer, nativeTables, "the first serving changed a definition")
      }
    }
  }

  test("a Manifest table of a retained width that is missing from an intact import is refused by the width before any write, and nothing is repaired") {
    ClickHouseFixture { f =>
      val config = settings(ClickHouseSelectedImportedFixture.configuration())
      file(config, f.db.endpoint, None) { path =>
        val world = new Import(f, resolved(path), production, Some(Earlier))
        world.complete()
        val missing = widthTables(world, Earlier)
        assertEquals(missing.size, 1)
        assert(missing.subsetOf(tableNames(f.db)), "the import made the retained width's Manifest table")
        f.db.command(s"DROP TABLE ${missing.head} SYNC")
        assert(missing.intersect(tableNames(f.db)).isEmpty, "the table is gone")
        refuses(f, path, code(ClickHouseSelectedFailures.widths), observation = true, report = true)
        assert(missing.intersect(tableNames(f.db)).isEmpty, "a refusal repaired the table")
        assert(!bound(world), "a refusal bound a namespace")
      }
    }
  }

  test("a completed import that retains an earlier width is served, released, served again, read and written through the second handle") {
    ClickHouseFixture { f =>
      val config = settings(ClickHouseSelectedImportedFixture.configuration())
      file(config, f.db.endpoint, None) { path =>
        val world = new Import(f, resolved(path), production, Some(Earlier))
        val done = world.complete()
        run(ClickHouseDeclaredBootstrap.probe(world.settings, resolved(path), chronicle.NativeStoreSettings.Placement.InStore)).standing match {
          case ClickHouseDeclaredBootstrap.Standing.Transfer(_, ClickHouseDeclaredBootstrap.Mode.Complete) => ()
          case other => fail(s"expected the completed import, got $other")
        }
        assert(!bound(world), "the import leaves both namespaces unbound")
        val first = Fixtures.snapshot()
        val receipt = timed("retained width: first serving")(serve(path).use { running => IO.blocking {
          val written = running.root.archive.ingest("a", first)
          assertEquals(running.root.reads.messages("a", written.sessionId, 0, 10, None).messages, first.messages)
          written
        }}.unsafeRunSync())
        assert(bound(world), "the first serving binds both namespaces")
        // Released whole. The second acquisition rebinds nothing and runs no DDL: the database is as the first handle left it.
        val settled = image(f)
        val second = Fixtures.snapshot()
        serve(path).use { running => IO.blocking {
          assertEquals(running.root.reads.messages("a", receipt.sessionId, 0, 10, None).messages, first.messages)
          assertEquals(image(f), settled, "the second acquisition changed the database")
          val written = running.root.archive.ingest("a", second)
          assertEquals(running.root.reads.messages("a", written.sessionId, 0, 10, None).messages, second.messages)
        }}.unsafeRunSync()
        assertEquals(world.standing, TargetStanding.Complete(done))
      }
    }
  }
}
