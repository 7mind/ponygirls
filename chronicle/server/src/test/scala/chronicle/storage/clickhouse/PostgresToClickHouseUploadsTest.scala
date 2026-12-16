package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, Wire as _, *}
import chronicle.storage.transfer.TransferPairSupport as Pair
import java.nio.file.{Files, Path}
import java.util.UUID
import ponygirls.clickhouse.{Engines, RuntimeInventory as Physical}
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class PostgresToClickHouseUploadsTest extends munit.FunSuite with ClickHouseContentFixtures {
  // The one case completed in 135.7 s, 144.9 s, 154.3 s and, in a sandboxed lane part on a loaded host, 226.3 s
  // (15 December 2026) under the store's 5 minutes for a leg. Three times the largest, rounded up to 15 s (Q626). Set by
  // the coordinator on 16 December.
  override val munitTimeout = scala.concurrent.duration.Duration(690, "s")
  private val wide = Pair.Wide
  private val kinds = (Pair.Authority ++ Vector(Logical.Adoption, Logical.Space, Logical.Profile, Logical.OwnerTarget,
    Logical.TerminalUpload, Logical.UploadPart, Logical.ValueBlock) ++ ClickHouseTransferArchiveImport.kinds).toSet

  private def folder: Resource[IO, Path] = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-uploads-pair"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }
  private def drain(view: ExportView, kind: Logical, after: Option[Cursor]): IO[Vector[Record]] = view.page(kind, after).flatMap { page =>
    page.check(kind, after, view.witness.snapshot, wide)
    page.next.fold(IO.pure(page.records))(next => IO.defer(drain(view, kind, Some(next))).map(page.records ++ _))
  }

  private def footprint(fixture: ClickHouseFixture): Long = fixture.db.rows(
    "SELECT sum(bytes_on_disk) AS bytes FROM system.parts WHERE active AND database = currentDatabase()").head.whole("bytes")

  test("Store transfer restores sparse append markers and exact receipt replay") {
    ClickHouseFixture { fixture =>
      Pair.postgres { cfg => Pair.started(cfg) { db =>
        import UploadFixtures.{declaration, part, pi, request, send}
        val owner = cfg.users.head.id
        val archive = new PostgresArchive(db, cfg, RevisionLayoutPolicy.Epochs)
        val uploads = new PostgresUploads(db, cfg, UploadPolicy.production)
        val source = identity()
        val base = UploadFixtures.header(3) ++ pi("m", "s", "user", "nonzero base", 1)
        val one = pi("r", "m", "assistant", "first delta", 2)
        val two = pi("n", "r", "user", "second delta", 3)
        val firstAsk = request(source, 0, base)
        archive.ingest(owner, firstAsk)
        val ask = declaration(source, 1, base ++ one ++ two, Some(base))
        val abandoned = uploads.open(owner, ask).uploadId
        uploads.abort(owner, abandoned)
        val gap = uploads.open(owner, ask).uploadId
        uploads.abort(owner, gap)
        val committed = uploads.open(owner, ask).uploadId
        send(uploads, owner, committed, part(0, one))
        send(uploads, owner, committed, part(1, two))
        val receipt = uploads.commit(owner, committed)

        val directSource = identity()
        val directOpen = declaration(directSource, 0, base ++ one ++ two, None)
        val competitor = uploads.open(owner, directOpen).uploadId
        uploads.abort(owner, competitor)
        val directAbort = uploads.open(owner, directOpen).uploadId
        send(uploads, owner, directAbort, part(0, base))
        send(uploads, owner, directAbort, part(1, one))
        uploads.abort(owner, directAbort)
        val directAsk = request(directSource, 0, base).copy(requestId = directOpen.requestId)
        val direct = new PostgresArchive(db, cfg, RevisionLayoutPolicy.Legacy).ingest(owner, directAsk)

        val extra = Vector.fill(ClickHouseTransferUploadsImportProof.MaxAttempts - 4) {
          val id = uploads.open(owner, declaration(identity(), 0, UploadFixtures.Content(Nil, Nil), None)).uploadId
          uploads.abort(owner, id)
          id
        }
        db.transaction { c =>
          (extra :+ competitor :+ abandoned).foreach(id => PostgresUploads.sweep(c, id))
          PostgresUploads.sweep(c, directAbort)
          // Model retained history after maintenance; do not remove the committed or competing intent.
          Sql.exec(c, "DELETE FROM ch_uploads WHERE id=?", gap)
          Sql.exec(c, "DELETE FROM ch_upload_parts WHERE upload=? AND ordinal=0", committed)
          Sql.exec(c, "DELETE FROM ch_upload_parts WHERE upload=? AND ordinal=1", directAbort)
          Sql.exec(c, "UPDATE ch_uploads SET phase='Expired',expires_at='2026-03-01 01:02:03.123456Z',terminal_at='2026-03-01 01:02:04.234567Z' WHERE id=?", directAbort)
        }
        val expected = uploads.status(owner, committed)
        val expired = uploads.status(owner, directAbort)
        val competing = uploads.status(owner, competitor)
        assertEquals(expired.lastPartSha256, None)

        val input = Pair.inputs(cfg, db)
        val binding = input.binding
        val physical = new Physical(fixture.db.direct, fixture.db.name, Engines.Units)
        val engineConfig = Engines.config(fixture.db, Engines.Units).copy(maxAnswerBytes = 2000000L)
        val id = TargetId(physical.identity(), fixture.db.name, Backend.ClickHouse)
        val fence = new PostgresTransferFence(db, binding)
        val prep = for {
          path <- folder
          frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), id, Placement.Store)))
          read <- PostgresTransferPreparation.open(fence, frozen, path, db.profiles, cfg.indexingPolicy.defaultEnabled, None)
        } yield read
        prep.use { read =>
          val source = new StoreExport {
            def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = work(new ExportView {
              val witness = ExportWitness.Source(read.frozen)
              def requireUnchanged = read.requireUnchanged
              def validateClosure = requireUnchanged
              def page(kind: Logical, after: Option[Cursor]) =
                if (kinds(kind)) read.page(kind, after, bounds) else IO.pure(Page(Vector.empty, None))
              def fileWindow(file: FileId, offset: Long, length: Int) = read.fileWindow(file, offset, length)
            })
          }
          read.prepareForSeal(wide, wide) *> source.exporting(wide) { view => for {
            manifest <- ExportView.scan(view, wide)
            rows <- kinds.toVector.traverse(k => drain(view, k, None).map(k -> _)).map(_.toMap)
            reservation = Reservation(read.frozen, manifest.root)
            data = Pair.Slice(source, manifest, reservation, rows)
            open = ClickHouseTransferSliceOpen.resource(engineConfig, input.declaration, Placement.Store,
              binding.accountKeyIdentity, binding.adoption, binding.policy, wide)
            _ <- open.use { target =>
              val actual = rows(Logical.TerminalUpload).map(_.asInstanceOf[Record.TerminalUpload])
              val stopped = actual.find(_.upload == directAbort).get
              val next = stopped.copy(upload = new UUID(-1L, -1L), attempt = stopped.attempt + 1)
              val tooMany = (actual :+ next).sortBy(key)(using keyOrder)
              def changed(kind: Logical, patch: (Page, Option[Cursor]) => Page): ExportView = new ExportView {
                val witness = view.witness
                def requireUnchanged = view.requireUnchanged
                def validateClosure = requireUnchanged
                def fileWindow(file: FileId, offset: Long, length: Int) = view.fileWindow(file, offset, length)
                def page(k: Logical, after: Option[Cursor]) = view.page(k, after).map(p => if (k == kind) patch(p, after) else p)
              }
              val over = changed(Logical.TerminalUpload, (_, after) => {
                val remaining = after.fold(tooMany)(c => tooMany.dropWhile(r => !keyOrder.lt(c.position.asInstanceOf[CursorPosition.Keyset].last, key(r))))
                val one = remaining.take(1)
                Page(one, Option.when(remaining.size > 1)(Cursor(Logical.TerminalUpload, view.witness.snapshot, CursorPosition.Keyset(key(one.head)))))
              })
              val receiptKey = ClickHouseTransferArchiveProducts.receiptKey(owner, Uploads.sourceKey(ask.source), ask.requestId)
              def wrong(f: Record.IngestReceipt => Record.IngestReceipt): ExportView = changed(Logical.IngestReceipt, (page, _) =>
                page.copy(records = page.records.map {
                  case r: Record.IngestReceipt if key(r) == receiptKey => f(r)
                  case r => r
                }))
              def refusal(source: ExportView, expected: TransferFailure): IO[Unit] = for {
                seal <- ExportView.scan(source, wide)
                outcome <- target.preflight(Reservation(read.frozen, seal.root), seal, source).attempt
                standing <- target.standing()
              } yield {
                assertEquals(outcome.left.toOption, Some(expected))
                assert(standing.isInstanceOf[TargetStanding.Empty])
              }
              refusal(over, TransferFailure(Refusal.Limit, Some(next.kind), Some(rangeOf(key(next))))) *>
                refusal(wrong(_.copy(digest = Wire.hash("not this declaration"))),
                  TransferFailure(Refusal.MissingLink, Some(receiptKey.kind), Some(rangeOf(receiptKey)))) *>
                refusal(wrong(_.copy(result = Value.SemanticJson(Wire.encode(chronicle.api.IngestReceipt.codecJson, receipt.copy(jobId = direct.jobId))))),
                  TransferFailure(Refusal.InvalidRecord, Some(receiptKey.kind), Some(rangeOf(receiptKey))))
            }
            start <- IO(System.nanoTime())
            copied <- open.use(Pair.copy(_, data, wide))
            staged <- IO(System.nanoTime())
            scratch <- IO(footprint(fixture))
            partial <- open.use { target =>
              def untilHeader(progress: Progress): IO[Progress] = IO.defer {
                assert(progress.phase.isInstanceOf[Phase.Link])
                target.fill(reservation, progress, wide).flatMap { entry =>
                  val products = fixture.db.rows(s"SELECT countIf(kind='${ChronicleKinds.Upload.name}') AS headers, " +
                    s"countIf(kind='${ChronicleKinds.Part.name}') AS parts FROM control").head
                  if (products.whole("headers") == 0L) untilHeader(entry.next)
                  else IO { assertEquals(products.whole("parts"), 0L); entry.next }
                }
              }
              untilHeader(copied)
            }
            coexisting <- IO(footprint(fixture))
            _ <- open.use(Pair.fill(_, reservation, wide, partial))
            promoted <- IO(System.nanoTime())
            ready <- IO(footprint(fixture))
            verified <- open.use(Pair.verify(_, data, Pair.Single))
            checked <- IO(System.nanoTime())
            _ <- IO {
              val n = rows(Logical.TerminalUpload).size + rows(Logical.UploadPart).size
              val peak = scratch.max(coexisting).max(ready)
              println(s"Uploads pair: $n rows; preflight+stage ${(staged - start) / 1e9}s; validate+promote ${(promoted - staged) / 1e9}s; readback ${(checked - promoted) / 1e9}s; peak sampled active bytes=$peak")
            }
            retired <- fence.retire(reservation, verified)
            _ <- open.use(_.complete(verified, retired, None))
            _ <- IO {
              val serving = fixture.storage(fixture.engine(), cfg)
              val target = serving.uploadStore(UploadPolicy.production)
              assertEquals(target.status(owner, committed), expected)
              assertEquals(target.status(owner, directAbort), expired)
              assertEquals(target.open(owner, ask), expected)
              assertEquals(target.commit(owner, committed), receipt)
              assertEquals(code(send(target, owner, committed, part(2, two)))._1, "conflict")
              assertEquals(code(send(target, owner, directAbort, part(2, two)))._1, "upload-expired")
              assertEquals(serving.ingest(owner, directAsk), direct)
              assertEquals(code(target.open(owner, ask.copy(digest = Wire.hash("different body"))))._1, "conflict")
              assertEquals(code(target.open(owner, directOpen))._1, "conflict")
              val (attempt, competingKey, competingIntent) = serving.reading { view =>
                val own = ClickHouseUploadRows.required(view, directAbort)
                val key = ClickHouseUploadRows.intentKey(ClickHouseUploadRows.required(view, competitor))
                (own, key, view.get(ChronicleKinds.Intent.name, key).get)
              }
              serving.maintenance.sweepUploads.unsafeRunSync()
              assertEquals(code(target.status(owner, directAbort))._1, "not-found")
              assertEquals(target.status(owner, competitor), competing)
              assertEquals(target.status(owner, committed), expected)
              serving.reading { view =>
                assertEquals(view.get(ChronicleKinds.Intent.name, ClickHouseUploadRows.intentKey(attempt)), None)
                assertEquals(view.get(ChronicleKinds.Intent.name, competingKey), Some(competingIntent))
                assertEquals(view.get(ChronicleKinds.Part.name, ChronicleKinds.Part.key(directAbort, 0)), None)
                assert(view.get(ChronicleKinds.Part.name, ChronicleKinds.Part.key(committed, 1)).nonEmpty)
              }
              assertEquals(serving.ingest(owner, directAsk), direct)
            }
          } yield () }
        }.unsafeRunSync()
      }}
    }
  }
}
