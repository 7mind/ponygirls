package chronicle.storage.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.NativeStoreSettings.Placement
import chronicle.api.*
import chronicle.plugins.{StoreLaunch, StoreModules}
import chronicle.storage.files.ByteFailure
import chronicle.storage.transfer.{Refusal, TransferFailure}
import java.net.{InetAddress, ServerSocket}
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import org.http4s.ember.client.EmberClientBuilder
import ponygirls.clickhouse.{Columns, EngineConfig, FaultProxy, Row}
import ponygirls.retrieval.EmbeddingManifest
import ponygirls.retrieval.clickhouse.ClickHouseManifestLedger
import ponygirls.runtime.StartFailure.unstage
import ponygirls.storage.Store
import scala.collection.mutable.ArrayBuffer
import scala.util.{Failure, Success, Try, Using}

/** The selected ClickHouse launcher joined to the declared first start: it probes once, classifies once and takes exactly one
  * route. The cases go through the production module and a configuration file, as the process does. */
final class ClickHouseSelectedLaunchJoinTest extends ClickHouseAdmissionLoad {
  import ClickHouseDeclaredBootstrap.Reason
  import ClickHouseSearchFillFixture.slots
  import ClickHouseSelectedFixture.*

  override val munitTimeout = ClickHouseAdapter.LegBound

  private val watch = EmbeddingIdentity.Watch.production
  private val privateAccess = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
  private val ledger = new ClickHouseManifestLedger(EmbeddingLedger.namespace)

  private def ingest(running: Running, client: org.http4s.client.Client[IO], request: IngestRequest): IO[(IngestReceipt, String)] = {
    val http = new Listener(running, client)
    for {
      cookie <- http.login()
      token <- http.token(cookie)
      json <- http.post("/api/ingest", Some(Wire.encode(IngestRequest.codecJson, request)), token)
      receipt = Wire.decode(IngestReceipt.codecJson, json)
      raw <- http.raw(receipt, cookie)
    } yield (receipt, raw)
  }

  /** One command through the process entrance: its answer and every line it printed. */
  private def run(path: String, name: String, arguments: String*): (Try[Boolean], Vector[String]) = {
    val printed = Vector.newBuilder[String]
    val answer = Try(DarkStoreProcess.command(path, StoreModules.production, StoreLaunch.Command(name, arguments.toList), watch,
      line => { printed += line; () }).unsafeRunSync())
    val lines = printed.result()
    println(s"join $name ${arguments.toList}: $answer; printed ${lines.size} lines")
    answer -> lines
  }
  /** A refusal is told by its stage and its type or code, never by its message. */
  private def refused(answer: Try[Boolean], stage: String): Throwable = answer match {
    case Failure(error) =>
      val (where, _, cause) = unstage(error)
      assertEquals(where, stage, cause.toString)
      cause
    case Success(done) => fail(s"the command answered $done instead of refusing at $stage")
  }
  private def code(error: Throwable): String = error match {
    case typed: DomainError => typed.code
    case other => fail(s"expected a typed refusal, got $other")
  }
  private def served(path: String): Throwable = Try(serve(path).use(_ => IO.unit).unsafeRunSync()) match {
    case Failure(error) => unstage(error)._3
    case Success(_) => fail("the serving start unexpectedly succeeded")
  }
  private def stage(path: String): String = Try(serve(path).use(_ => IO.unit).unsafeRunSync()) match {
    case Failure(error) => unstage(error)._1
    case Success(_) => fail("the serving start unexpectedly succeeded")
  }

  private def tableNames(f: ClickHouseFixture): Set[String] =
    f.db.rows("SELECT name FROM system.tables WHERE database = currentDatabase()").map(_.text("name")).toSet
  private type Image = (Vector[(String, String)], Vector[(Long, String, String, String, Long)])
  /** Every definition and every physical row of `control`, read back independently of the product. */
  private def image(f: ClickHouseFixture): Image = {
    val tables = f.db.rows("SELECT name, create_table_query FROM system.tables WHERE database = currentDatabase() ORDER BY name")
      .map(row => row.text("name") -> row.text("create_table_query"))
    val control = if (!tables.exists(_._1 == "control")) Vector.empty else
      f.db.rows("SELECT seq, kind, key, body, deleted FROM control ORDER BY seq, kind, key")
        .map(row => (row.whole("seq"), row.text("kind"), row.text("key"), row.text("body"), row.whole("deleted")))
    (tables, control)
  }
  private def planted(f: ClickHouseFixture)(change: ponygirls.clickhouse.WriteView => Unit): Unit = f.engine().write(change).unsafeRunSync()
  private def archived(f: ClickHouseFixture, config: Config): Unit =
    ClickHouseDeclaredBootstrap.start(EngineConfig.production(f.db.endpoint), config, EmbeddingResolution.declared(config, None), Placement.InStore)
      .use(_ => IO.unit).unsafeRunSync()

  test("a fresh database with a declared configuration is started by the selected launcher, and reopened with its bytes") {
    ClickHouseFixture { fixture =>
      val config = settings(Fixtures.config())
      val request = Fixtures.snapshot()
      file(config, fixture.db.endpoint, None) { path =>
        EmberClientBuilder.default[IO].build.use { client =>
          for {
            first <- serve(path).use(running => ingest(running, client, request))
            _ <- IO(assertEquals(first._2, request.files.head.content))
            again <- serve(path).use { running =>
              val http = new Listener(running, client)
              http.login().flatMap(http.raw(first._1, _))
            }
          } yield assertEquals(again, request.files.head.content)
        }.unsafeRunSync()
      }
    }
  }

  test("an archive kept by the declared start is reopened by the selected launcher") {
    ClickHouseFixture { fixture =>
      // The declared start takes a valid configuration of its own; the file carries the process settings.
      val config = Fixtures.config()
      val content = UploadFixtures.header(3) ++ UploadFixtures.pi("u", "s", "user", "kept archive λ", 1)
      val engine = EngineConfig.production(fixture.db.endpoint)
      val resolution = EmbeddingResolution.declared(config, None)
      val receipt = ClickHouseDeclaredBootstrap.start(engine, config, resolution, Placement.InStore).use { ready =>
        IO.blocking {
          val uploads = ready.native.uploadStore(UploadPolicy.production)
          val opened = uploads.open("a", UploadFixtures.declaration(UploadFixtures.source(), 0, content, None))
          UploadFixtures.send(uploads, "a", opened.uploadId, UploadFixtures.part(0, content))
          uploads.commit("a", opened.uploadId)
        }
      }.unsafeRunSync()
      file(settings(config), fixture.db.endpoint, None) { path =>
        EmberClientBuilder.default[IO].build.use { client =>
          serve(path).use { running =>
            val http = new Listener(running, client)
            http.login().flatMap(http.raw(receipt, _))
          }
        }.map(raw => assertEquals(raw, content.raw)).unsafeRunSync()
      }
    }
  }

  test("on a disk: a failed listener bind leaves the started archive and releases the root; the restart serves the uploaded bytes") {
    ClickHouseFixture { fixture => filesRoot(fixture.db) { parent =>
      val root = Files.createDirectory(parent.resolve("raw"), privateAccess)
      val config = settings(Fixtures.config())
      val request = Fixtures.snapshot()
      Using.resource(new ServerSocket(0, 1, InetAddress.getLoopbackAddress)) { occupied =>
        file(config.copy(listenPort = occupied.getLocalPort), fixture.db.endpoint, Some(root)) { path =>
          val (where, _, cause) = Try(serve(path).use(_ => IO.unit).unsafeRunSync()).failed.map(unstage).get
          assertEquals(where, "bind")
          assert(cause.isInstanceOf[java.net.BindException], cause.toString)
        }
      }
      file(config, fixture.db.endpoint, Some(root)) { path =>
        EmberClientBuilder.default[IO].build.use { client =>
          for {
            first <- serve(path).use(running => ingest(running, client, request))
            again <- serve(path).use { running =>
              val http = new Listener(running, client)
              http.login().flatMap(http.raw(first._1, _))
            }
          } yield assertEquals(again, request.files.head.content)
        }.unsafeRunSync()
      }
    }}
  }

  test("every standing that is not a new, a prepared or a kept ordinary archive is refused with its own typed answer, by serving and by a strict verb, and nothing changes") {
    val valid = Fixtures.config()
    val config = settings(valid)
    import ChronicleKinds.*
    def refusing(label: String)(build: ClickHouseFixture => Unit)(expected: Throwable => Unit): Unit = ClickHouseFixture { fixture =>
      build(fixture)
      val before = image(fixture)
      file(config, fixture.db.endpoint, None) { path =>
        assertEquals(stage(path), "identity", label)
        expected(served(path))
        expected(refused(run(path, "search-verify")._1, "identity"))
      }
      assertEquals(image(fixture), before, label)
    }
    def answers(reason: Reason): Throwable => Unit = error => assertEquals(code(error), ClickHouseSelectedFailures.answer(reason).code)
    def ledgerKey(f: ClickHouseFixture): String = f.engine().read(_.range(ponygirls.clickhouse.KeyRange(ClickHouseManifestLedger.Kind, "", None, 5, reverse = false)).map(_.key).head).unsafeRunSync()

    refusing("rows with no layout")(f => { prepare(config, f.db.endpoint); planted(f)(_.put(Row("outside", "key", "not ours", Columns.empty))) })(answers(Reason.Unlaid))
    refusing("a foreign table")(f => { prepare(config, f.db.endpoint); f.db.command("CREATE TABLE foreign_table (x String) ENGINE = MergeTree ORDER BY x") })(answers(Reason.Catalogue))
    refusing("rows in a stage table")(f => { prepare(config, f.db.endpoint); f.db.command("INSERT INTO ch_values (namespace, source, stage, ordinal, value) VALUES ('n', 's', 'x', 0, 'v')") })(answers(Reason.Occupied))
    refusing("a reservation of a transfer")(f => { prepare(config, f.db.endpoint)
      planted(f)(_.put(Row(ClickHouseTransferRows.State, ClickHouseTransferRows.Archive, "", Columns.empty.copy(s1 = ClickHouseTransferRows.Approved)))) }) {
      case failure: TransferFailure => assertEquals(failure.code, Refusal.NotReady)
      case other => fail(s"expected the reservation's answer, got $other")
    }
    // A Serving flag alone is no completed import: its evidence is missing, which is damage (a real completed import is
    // started by the selected launcher; ClickHouseSelectedImportedTest).
    refusing("a Serving flag with none of a completion's evidence")(f => { prepare(config, f.db.endpoint)
      planted(f)(_.put(Row(ClickHouseTransferRows.State, ClickHouseTransferRows.Archive, "", Columns.empty.copy(s1 = ClickHouseTransferRows.Serving)))) })(
      error => assertEquals(code(error), ClickHouseSelectedFailures.importedAnswer(ClickHouseImportedStoreStart.Reason.Evidence).code))
    refusing("an ordinary archive without an adoption") { f =>
      val catalog = IndexProfileCatalog.current(valid)
      ClickHouseStorage.withHeadWrites(f.engine(), valid, catalog, global, f.limits, UnitSeam.none, None, () => ()).start(ArchiveDeclaration.of(valid, catalog), _ => ())
    }(answers(Reason.Unadopted))
    refusing("a table of an established archive removed")(f => { archived(f, valid); f.db.command("DROP TABLE ch_values SYNC") })(answers(Reason.Incomplete))
    refusing("a counter of an established archive removed")(f => { archived(f, valid); planted(f)(_.delete(Epoch.name, IndexingKey)) })(answers(Reason.Counters))
    refusing("the profile of an established archive removed") { f =>
      archived(f, valid)
      planted(f)(_.delete(Profile.name, Profile.key(IndexProfileCatalog.current(valid).preferred.profile)))
    }(answers(Reason.Registry))
    refusing("the adoption of an established archive removed")(f => { archived(f, valid); planted(f)(_.delete(ClickHouseManifestLedger.Kind, ledgerKey(f))) })(answers(Reason.Unadopted))
    refusing("another layout number")(f => { archived(f, valid); planted(f)(_.put(LayoutRow.row(LayoutVersion + 1))) })(answers(Reason.LayoutNumber))
  }

  test("the answers of the refusals have a code of their own each, and none is the generic one") {
    val codes = Reason.values.toList.map(ClickHouseSelectedFailures.answer(_).code)
    assertEquals(codes.distinct, codes)
    assert(!codes.contains(ClickHouseSelectedFailures.Unsafe))
  }

  test("a strict verb on a bare or prepared database never reaches the declared start; malformed arguments make no call") {
    ClickHouseFixture { fixture => Using.resource(new FaultProxy(fixture.db.endpoint.uri)) { proxy =>
      val config = settings(Fixtures.config())
      file(config, fixture.db.endpoint.copy(uri = proxy.uri), None) { path =>
        val malformed = List(("search-fill", List("x")), ("search-fill", List("1", "2")), ("search-verify", List("held")), ("search-verify-held", List("pieces")),
          ("collect-store", List("now")), ("search-purge", Nil))
        for ((name, arguments) <- malformed) refused(run(path, name, arguments*)._1, name)
        assertEquals(proxy.calls, Nil, "malformed arguments reached the store")
        val valid = List("search-verify" -> List.empty[String], "search-fill" -> List.empty[String], "search-verify-held" -> List.empty[String], "collect-store" -> List.empty[String])
        for ((name, arguments) <- valid) {
          assertEquals(code(refused(run(path, name, arguments*)._1, name)), "migration-required")
          assertEquals(tableNames(fixture), Set.empty[String], name)
        }
        prepare(config, fixture.db.endpoint)
        val prepared = image(fixture)
        for ((name, arguments) <- valid) assertEquals(code(refused(run(path, name, arguments*)._1, name)), "migration-required")
        assertEquals(image(fixture), prepared)
      }
    }}
  }

  private def moved(f: ClickHouseFixture): Unit = {
    val engine = f.engine()
    val newest = engine.read(_.range(SpaceChangeRow.latest).headOption).unsafeRunSync()
    val order = newest.fold(1L)(row => SpaceChangeRow.value(row)._1 + 1L)
    engine.write(_.put(SpaceChangeRow.row((order, EmbeddingSpaceChange.Record(Instant.now(), "other-profile", "other-space", 0, 0, 0, 0, 0, 0, 0))))).unsafeRunSync()
  }

  test("strict verbs succeed on the started archive; a continuation of an earlier observation is refused after the deployment moved, with no line and no write") {
    ClickHouseFixture { fixture =>
      val config = settings(Fixtures.config())
      file(config, fixture.db.endpoint, None) { path =>
        serve(path).use(_ => IO.unit).unsafeRunSync()
        for ((name, arguments) <- List("search-verify" -> List("pieces"), "search-fill" -> Nil, "search-verify-held" -> Nil)) {
          val (answer, lines) = run(path, name, arguments*)
          assert(answer.get, s"$name on the started archive: $lines")
        }
        val parsed = DarkStoreProcess.read(path)
        val resolved = parsed.embedding match {
          case EmbeddingBlock.Declared(embedding) => parsed.resolved(EmbeddingManifest(EmbeddingSpaceDescriptor.from(embedding), None))
          case _: EmbeddingBlock.Reported => fail("the case requires a declared identity")
        }
        StoreModules.launch(parsed, StoreModules.production, Store.activation(parsed.storage)).use { launch =>
          // One observation, three continuations of it: the deployment moves after the probe.
          launch.waited.use(identity).flatMap { observed =>
            val open = observed.resolve(EmbeddingResolution.declared(resolved, observed.saved))
            IO.blocking(moved(fixture)) *> IO.blocking(slots(fixture)).flatMap { landed =>
              List("search-verify" -> List("pieces"), "search-fill" -> Nil, "search-verify-held" -> Nil).traverse_ { case (name, arguments) =>
                val printed = ArrayBuffer.empty[String]
                open.strict(resolved, StoreLaunch.Command(name, arguments), line => { printed += line; () }).use(identity).attempt.map { answer =>
                  answer match {
                    case Left(error: DomainError) => assertEquals(error.code, ClickHouseHeldReading.OccurrenceChanged)
                    case other => fail(s"$name: the stale observation was not refused by type: $other")
                  }
                  assertEquals(printed.toList, Nil)
                }
              } *> IO(assertEquals(slots(fixture), landed, "a stale command wrote"))
            }
          }
        }.unsafeRunSync()
      }
    }
  }

  /** The same service under another declaration: its width is what changes (and so its space, and its profile). */
  private def wider(config: Config, dimensions: Int): Config = config.copy(embedding = config.embedding.copy(dimensions = dimensions))
  private def resolved(path: String): Config = {
    val parsed = DarkStoreProcess.read(path)
    parsed.embedding match {
      case EmbeddingBlock.Declared(embedding) => parsed.resolved(EmbeddingManifest(EmbeddingSpaceDescriptor.from(embedding), None))
      case _: EmbeddingBlock.Reported => fail("the case requires a declared identity")
    }
  }

  test("an adopted archive changes its declaration through the selected launcher, serves its own bytes, and returns; strict commands bind the occurrence after the change") {
    ClickHouseFixture { fixture =>
      val a = settings(Fixtures.config())
      val b = wider(a, 5)
      val request = Fixtures.snapshot()
      file(a, fixture.db.endpoint, None) { onA => file(b, fixture.db.endpoint, None) { onB =>
        EmberClientBuilder.default[IO].build.use { client =>
          for {
            first <- serve(onA).use(running => ingest(running, client, request))
            _ <- IO(assertEquals(first._2, request.files.head.content))
            // B: the old deployment is whole, the declaration differs: the start changes it, and the archive's bytes are the archive's.
            _ <- serve(onB).use { running =>
              val http = new Listener(running, client)
              http.login().flatMap(http.raw(first._1, _)).map(raw => assertEquals(raw, request.files.head.content))
            }
            // Strict commands of the new declaration are bound to what the change committed; the old declaration is refused and writes nothing.
            _ <- IO.blocking {
              for ((name, arguments) <- List("search-verify" -> List("pieces"), "search-fill" -> Nil, "search-verify-held" -> Nil))
                assert(run(onB, name, arguments*)._1.isSuccess, s"$name under the changed declaration was refused")
              val before = image(fixture)
              for ((name, arguments) <- List("search-verify" -> List("pieces"), "search-fill" -> Nil, "search-verify-held" -> Nil))
                assertEquals(code(refused(run(onA, name, arguments*)._1, name)), ClickHouseSelectedFailures.answer(Reason.Identity).code)
              assertEquals(image(fixture), before)
            }
            // A again: an earlier declaration returns, the bytes are still the archive's.
            again <- serve(onA).use { running =>
              val http = new Listener(running, client)
              http.login().flatMap(http.raw(first._1, _))
            }
          } yield assertEquals(again, request.files.head.content)
        }.unsafeRunSync()
      }}
    }
  }

  test("a continuation of an earlier observation is refused after the archive changed and returned: typed, no block, no table, no adoption; a fresh selection serves") {
    ClickHouseFixture { fixture =>
      val a = settings(Fixtures.config())
      val b = wider(a, 5)
      file(a, fixture.db.endpoint, None) { onA => file(b, fixture.db.endpoint, None) { onB =>
        serve(onA).use(_ => IO.unit).unsafeRunSync()
        val parsed = DarkStoreProcess.read(onA)
        val config = resolved(onA)
        StoreModules.launch(parsed, StoreModules.production, Store.activation(parsed.storage)).use { launch =>
          launch.waited.use(identity).flatMap { observed =>
            val resolution = EmbeddingResolution.declared(config, observed.saved)
            val open = observed.resolve(resolution)
            // B is installed and A is returned before the old continuation is used.
            IO.blocking { serve(onB).use(_ => IO.unit).unsafeRunSync(); serve(onA).use(_ => IO.unit).unsafeRunSync() } *> IO.blocking(image(fixture)).flatMap { before =>
              val printed = ArrayBuffer.empty[String]
              for {
                started <- open.serving(config, EmbeddingIdentity.declared(resolution, _ => ())).start.use(_ => IO.unit).attempt
                _ <- IO(started match {
                  case Left(error: DomainError) => assertEquals(error.code, ClickHouseSelectedFailures.answer(Reason.Moved).code)
                  case other => fail(s"the stale serving continuation was not refused by type: $other")
                })
                strict <- open.strict(config, StoreLaunch.Command("search-verify", List("pieces")), line => { printed += line; () }).use(identity).attempt
                _ <- IO(strict match {
                  case Left(error: DomainError) => assertEquals(error.code, ClickHouseHeldReading.OccurrenceChanged)
                  case other => fail(s"the stale strict continuation was not refused by type: $other")
                })
              } yield {
                assertEquals(printed.toList, Nil)
                assertEquals(image(fixture), before)
              }
            }
          }
        }.unsafeRunSync()
        serve(onA).use(_ => IO.unit).unsafeRunSync()
      }}
    }
  }

  /** The stopped report on a started archive: one report, then the refusal of deletion; nothing is stored. The same
    * database with a foreign table is refused at identification and prints no report. */
  private def reported(fixture: ClickHouseFixture, path: String, where: String): Unit = {
    serve(path).use(_ => IO.unit).unsafeRunSync()
    val before = image(fixture)
    val (answer, lines) = run(path, "collect-store")
    refused(answer, "collect-store") match {
      case ClickHouseCollectionReport.Refused(reason) => assertEquals(reason, ClickHouseCollectionReport.Reason.DeletionDisabled)
      case other => fail(s"expected the refusal of deletion, got $other")
    }
    assertEquals(lines.size, 1, "one report, and nothing else")
    assert(lines.head.contains(s"placement=$where"), "the report names the placement of the archive")
    assertEquals(image(fixture), before, "the report stored or changed something")
    // The root was held for the report only: the archive serves again.
    serve(path).use(_ => IO.unit).unsafeRunSync()
    fixture.db.command("CREATE TABLE foreign_table (x String) ENGINE = MergeTree ORDER BY x")
    val (invalid, none) = run(path, "collect-store")
    assertEquals(code(refused(invalid, "identity")), ClickHouseSelectedFailures.answer(Reason.Catalogue).code)
    assertEquals(none, Vector.empty[String], "an invalid inventory printed a report")
  }

  test("collect-store on the started archive in the store reports once and refuses deletion; an invalid inventory prints no report") {
    ClickHouseFixture { fixture => file(settings(Fixtures.config()), fixture.db.endpoint, None)(path => reported(fixture, path, "store")) }
  }

  test("collect-store on the started archive on a disk holds the exact root, reports once, refuses deletion and releases the root") {
    ClickHouseFixture { fixture => filesRoot(fixture.db) { parent =>
      val root = Files.createDirectory(parent.resolve("raw"), privateAccess)
      file(settings(Fixtures.config()), fixture.db.endpoint, Some(root))(path => reported(fixture, path, "files"))
    }}
  }
}
