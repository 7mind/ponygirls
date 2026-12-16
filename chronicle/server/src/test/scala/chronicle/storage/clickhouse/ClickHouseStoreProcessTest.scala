package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import chronicle.storage.files.ByteFailure
import chronicle.storage.transfer.{Refusal, TransferFailure}
import io.circe.Json
import java.net.{InetAddress, ServerSocket}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.util.UUID
import org.http4s.ember.client.EmberClientBuilder
import ponygirls.clickhouse.{ClickHouseFailure, Columns, FaultProxy, Row}
import ponygirls.retrieval.ManifestSource
import ponygirls.retrieval.clickhouse.ClickHouseManifestLedger
import ponygirls.runtime.StartFailure.unstage
import scala.util.Using

final class ClickHouseStoreProcessTest extends ClickHouseAdmissionLoad {
  // The slowest case (store placement: the listener and the joined worker publication restart) completed in 13.7 s to
  // 18.9 s in fourteen runs and in 22.2 s once on a loaded host (15 December 2026) under the default 30 s. Three times
  // the largest, rounded up to 15 s (Q626). Set by the coordinator on 16 December.
  override val munitTimeout = scala.concurrent.duration.Duration(75, "s")
  import ClickHouseSelectedFixture.*

  private def refused(io: IO[Any], stage: String)(check: Throwable => Unit): Unit = io.attempt.unsafeRunSync() match {
    case Left(error) =>
      val (where, _, cause) = unstage(error)
      assertEquals(where, stage, cause.toString)
      check(cause)
    case Right(_) => fail(s"$stage unexpectedly succeeded")
  }

  private def domain(error: Throwable, code: String): Unit = error match {
    case found: DomainError => assertEquals(found.code, code)
    case other => fail(s"expected $code, got $other")
  }

  private def unbound(error: Throwable): Unit = assert(error.isInstanceOf[ByteFailure.Binding], error.toString)

  test("a ledger change between the selected observation and writer leaves the database and root unchanged") {
    ClickHouseFixture { fixture =>
      val config = settings(Fixtures.config())
      val engine = fixture.engine()
      val ledger = new ClickHouseManifestLedger(EmbeddingLedger.namespace)
      prepare(config, fixture.db.endpoint)
      filesRoot(fixture.db) { root => file(config, fixture.db.endpoint, Some(root)) { path =>
        val planted = engine.write(view => ledger.on(view).adopt(IdentityCases.manifest(config), ManifestSource.Declared, Instant.EPOCH))
          .flatMap(adopted => engine.read(_.head).map(head => (adopted, head)))
        var before = Option.empty[(ponygirls.retrieval.AdoptedManifest, Long)]
        val tables = fixture.db.rows("SELECT name FROM system.tables WHERE database = currentDatabase()").map(_.text("name")).toSet
        refused(serve(path, _ => planted.flatMap(found => IO { before = Some(found) })).use(_ => IO.unit), "migrate")(domain(_, "conflict"))
        val (adopted, head) = before.getOrElse(fail("no competing adoption was planted"))
        engine.read { view =>
          assertEquals(view.head, head, "no new block of archive state")
          assertEquals(ledger.current(view), Some(adopted))
          assertEquals(view.get(ChronicleKinds.Layout.name, ChronicleKinds.LayoutKey), None)
        }.unsafeRunSync()
        assertEquals(fixture.db.rows("SELECT name FROM system.tables WHERE database = currentDatabase()").map(_.text("name")).toSet, tables)
        assertEquals(Using.resource(Files.list(root))(_.count()), 0L)
        refused(serve(path).use(_ => IO.unit), "identity")(domain(_, ClickHouseSelectedFailures.answer(ClickHouseDeclaredBootstrap.Reason.Unlaid).code))
      }}
    }
  }

  test("the shipped standby and PostgreSQL's migrate refuse the same file before any store client; strict verify does not prepare a bare database") {
    ClickHouseFixture { fixture => Using.resource(new FaultProxy(fixture.db.endpoint.uri)) { proxy =>
      val config = settings(Fixtures.config())
      file(config, fixture.db.endpoint.copy(uri = proxy.uri), None) { path =>
        List("serve-standby", "migrate").foreach { operation =>
          val (code, _, lines) = IdentityCases.command(operation, path)
          assertEquals(code, 1)
          assertEquals(lines.map(_.split(' ').slice(2, 5).toList), List(List(s"stage=$operation", "code=config", "error=DomainError")))
        }
        assertEquals(proxy.calls, Nil)
        refused(verify(path, _ => fail("unprepared verify reported")), "search-verify")(domain(_, "migration-required"))
        assertEquals(fixture.db.rows("SELECT name FROM system.tables WHERE database = currentDatabase()"), Vector.empty)
      }
    }}
  }

  test("strict verification refuses a wrong Manifest vector table even on an empty archive, without changing the tables") {
    ClickHouseFixture { fixture =>
      val config = settings(Fixtures.config())
      val db = fixture.db
      prepare(config, db.endpoint)
      file(config, db.endpoint, None) { path =>
        serve(path).use(_ => IO.unit).unsafeRunSync()
        assert(verify(path, _ => ()).unsafeRunSync())
        val vectors = s"retrieval_manifest_vectors_${config.embedding.dimensions}"
        db.command(s"DROP TABLE $vectors SYNC")
        db.command(s"CREATE TABLE $vectors (unused UInt8) ENGINE = Memory")
        def tables = db.rows("SELECT name, create_table_query FROM system.tables WHERE database = currentDatabase() ORDER BY name")
          .map(row => row.text("name") -> row.text("create_table_query"))
        val before = tables
        refused(verify(path, _ => ()), "identity") {
          case failure: DomainError => assertEquals(failure.code, ClickHouseSelectedFailures.answer(ClickHouseDeclaredBootstrap.Reason.Catalogue).code)
          case other => fail(s"expected a catalogue refusal, got $other")
        }
        assertEquals(tables, before)
      }
    }
  }

  test("a transfer reservation prevents selection without adopting a filesystem root") {
    ClickHouseFixture { fixture => filesRoot(fixture.db) { root =>
      val config = settings(Fixtures.config())
      prepare(config, fixture.db.endpoint)
      val engine = fixture.engine()
      import ClickHouseTransferRows.*
      engine.write(_.put(Row(State, Archive, "", Columns.empty.copy(s1 = Approved)))).unsafeRunSync()
      val head = engine.read(_.head).unsafeRunSync()
      file(config, fixture.db.endpoint, Some(root)) { path =>
        refused(serve(path).use(_ => IO.unit), "identity") {
          case failure: TransferFailure => assertEquals(failure.code, Refusal.NotReady)
          case other => fail(s"expected transfer refusal, got $other")
        }
      }
      assertEquals(engine.read(_.head).unsafeRunSync(), head)
      assertEquals(Using.resource(Files.list(root))(_.count()), 0L)
    }}
  }

  test("store placement: the listener and joined worker publication restart into MCP and Archive") {
    ClickHouseFixture { fixture =>
      val config = settings(Fixtures.config())
      val request = Fixtures.snapshot()
      val message = request.messages.head
      val term = "archive"
      val vector = List(1.0, 0.0, 0.0)
      prepare(config, fixture.db.endpoint)
      file(config, fixture.db.endpoint, None) { path =>
        EmberClientBuilder.default[IO].build.use { client =>
          val first = serve(path).use { running =>
            val http = new Listener(running, client)
            for {
              cookie <- http.login()
              token <- http.token(cookie)
              json <- http.post("/api/ingest", Some(Wire.encode(IngestRequest.codecJson, request)), token)
              receipt = Wire.decode(IngestReceipt.codecJson, json)
              raw <- http.raw(receipt, cookie)
              _ <- IO.blocking {
                assertEquals(raw, request.files.head.content)
                val worker = running.root.worker.archive
                val claim = worker.claim(worker.knownProfiles, ClaimScope.Owner("a"), 300).get
                assertEquals(claim.jobId, receipt.jobId)
                val piece = Chunk(UUID.randomUUID(), receipt.sessionId, message.text, "synthetic problem", List("tested"),
                  List(Span(message.id, 0, message.text.getBytes(UTF_8).length)), 0.0)
                assert(worker.publishProblems(claim, ProblemsPublication.rows(TestPublications.from(claim, List(IndexedChunk(piece, vector))))))
              }
            } yield (receipt, token)
          }
          first.flatMap { (receipt, token) =>
            for {
              clean <- verify(path, _ => ())
              _ <- IO(assert(clean, "the ordinary publication and both namespace rules must verify"))
              _ <- serve(path).use { running =>
                val http = new Listener(running, client)
                for {
                  cookie <- http.login()
                  raw <- http.raw(receipt, cookie)
                  _ <- IO.blocking {
                    assertEquals(raw, request.files.head.content)
                    val root = running.root
                    assertEquals(root.reads.messages("a", receipt.sessionId, 0, 10, None).messages, request.messages)
                    val args = Json.obj("query" -> Json.fromString(term), "mode" -> Json.fromString("lexical"),
                      "producerSessionIds" -> Json.arr(Json.fromString(request.source.producerSessionId)))
                    SearchSelectionCases.invoke(running.address.getPort, token, "search_sessions", args) match {
                      case Result.Search(found) => assertEquals(found.hits.map(_.session.id), List(receipt.sessionId))
                      case other => fail(s"expected an ordinary search hit, got $other")
                    }
                    val query = ArchiveQuery(s"mode:semantic $term", ArchiveSort.Title, SortDirection.Asc, None, 10, true)
                    val parsed = ArchiveExpression.parse(query.expression)
                    val vectors = SearchTexts.of(query, parsed).map(ArchiveVector(_, vector))
                    val page = root.archiveIndex.sourceSearch("a", query, parsed, vectors, ReadBudget.unrestricted)
                    assertEquals(page.page.rows.map(_.head.id), List(receipt.sessionId))
                    assertEquals(root.archiveIndex.producerSessions("a", request.source.producerSessionId, ReadBudget.unrestricted).map(_.id), List(receipt.sessionId))
                  }
                } yield ()
              }
            } yield ()
          }
        }.unsafeRunSync()
      }
    }
  }

  test("disk placement: failed bind releases the root; a replacement cannot serve and restoring it preserves uploaded bytes") {
    ClickHouseFixture { fixture => filesRoot(fixture.db) { parent =>
      val privateAccess = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
      val root = Files.createDirectory(parent.resolve("raw"), privateAccess)
      val away = parent.resolve("held")
      val config = settings(Fixtures.config())
      prepare(config, fixture.db.endpoint)
      Using.resource(new ServerSocket(0, 1, InetAddress.getLoopbackAddress)) { occupied =>
        file(config.copy(listenPort = occupied.getLocalPort), fixture.db.endpoint, Some(root)) { path =>
          refused(serve(path).use(_ => IO.unit), "bind")(error => assert(error.isInstanceOf[java.net.BindException], error.toString))
        }
      }
      file(config, fixture.db.endpoint, Some(root)) { path =>
        assert(verify(path, _ => ()).unsafeRunSync(), "strict verify must judge both joined rules even on an empty corpus")
        val content = UploadFixtures.header(3) ++ UploadFixtures.pi("u", "s", "user", "synthetic upload λ", 1)
        EmberClientBuilder.default[IO].build.use { client =>
          serve(path).use { running =>
            val http = new Listener(running, client)
            val base = "/api/ingest/uploads"
            val upload = UploadFixtures.declaration(UploadFixtures.source(), 0, content, None)
            for {
              cookie <- http.login()
              token <- http.token(cookie)
              json <- http.post(base, Some(Wire.encode(UploadOpen.codecJson, upload)), token)
              opened = Wire.decode(UploadState.codecJson, json)
              _ <- http.post(s"$base/${opened.uploadId}/parts", Some(Wire.encode(UploadPart.codecJson, UploadFixtures.part(0, content))), token)
              committed <- http.post(s"$base/${opened.uploadId}/commit", None, token)
            } yield Wire.decode(IngestReceipt.codecJson, committed)
          }.flatMap { receipt =>
            IO.blocking {
              Files.move(root, away)
              Files.createDirectory(root, privateAccess)
            } *> IO.blocking(refused(serve(path).use(_ => IO.unit), "migrate")(unbound)).guarantee(IO.blocking {
              assertEquals(Using.resource(Files.list(root))(_.count()), 0L)
              Files.delete(root)
              Files.move(away, root)
              ()
            }) *> serve(path).use { running =>
              val http = new Listener(running, client)
              http.login().flatMap(http.raw(receipt, _)).map(raw => assertEquals(raw, content.raw))
            }
          }
        }.unsafeRunSync()
      }
    }}
  }

  test("a change to the observed ledger refuses start before the directory and profiles change") {
    ClickHouseFixture { fixture =>
      val config = Fixtures.config()
      val declared = ArchiveDeclaration.of(config, IndexProfileCatalog.current(config))
      val engine = fixture.engine()
      val ledger = new ClickHouseManifestLedger(EmbeddingLedger.namespace)
      engine.createTables(ChronicleTables.all(declared.profiles.profiles.map(_.embedding.dimensions))).unsafeRunSync()
      val saved = engine.read(ledger.current).unsafeRunSync()
      assertEquals(saved, None)
      val manifest = IdentityCases.manifest(config)
      val adopted = engine.write(view => ledger.on(view).adopt(manifest, ManifestSource.Declared, Instant.EPOCH)).unsafeRunSync()
      val before = engine.read(_.head).unsafeRunSync()
      val storage = fixture.storage(engine, config)
      val lines = scala.collection.mutable.ListBuffer.empty[String]
      val refusal = intercept[DomainError](storage.startConfirmed(declared, line => { lines += line; () }) { view =>
        Check(ledger.current(view) == saved, "conflict", "the manifest ledger changed after the probe")
      })
      assertEquals(refusal.code, "conflict")
      assertEquals(lines.toList, Nil)
      engine.read { view =>
        assertEquals(view.head, before)
        assertEquals(ledger.current(view), Some(adopted))
        assertEquals(view.get(ChronicleKinds.Layout.name, ChronicleKinds.LayoutKey), None)
      }.unsafeRunSync()
    }
  }
}
