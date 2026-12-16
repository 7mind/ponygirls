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

/** A Store-placement slice on the joined Registry and Archive entrance, not an all-family transfer. */
final class PostgresToClickHouseArchiveTest extends munit.FunSuite with ClickHouseContentFixtures {
  // The one case completed in 110.9 s, 116.6 s, 130.7 s and, in a sandboxed lane part on a loaded host, 183.4 s
  // (15 December 2026) under the store's 5 minutes for a leg. Three times the largest, rounded up to 15 s (Q626). Set by
  // the coordinator on 16 December.
  override val munitTimeout = scala.concurrent.duration.Duration(555, "s")
  private val wide = Pair.Wide
  private val kinds = (Pair.Authority ++ Vector(Logical.Adoption, Logical.Space, Logical.Profile, Logical.OwnerTarget) ++
    ClickHouseTransferArchiveImport.kinds ++ Vector(Logical.ValueBlock)).toSet

  private def folder: Resource[IO, Path] = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-archive-pair"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }
  private def slice(read: PostgresTransferPreparation): StoreExport = new StoreExport {
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = work(new ExportView {
      val witness = ExportWitness.Source(read.frozen)
      def requireUnchanged = read.requireUnchanged
      def validateClosure = requireUnchanged // prepareForSeal already certified the frozen PostgreSQL source.
      def page(kind: Logical, after: Option[Cursor]) =
        if (kinds(kind)) read.page(kind, after, bounds) else IO.pure(Page(Vector.empty, None))
      def fileWindow(file: FileId, offset: Long, length: Int) = read.fileWindow(file, offset, length)
    })
  }
  private def collected(view: ExportView, kind: Logical): IO[Vector[Record]] = {
    def walk(after: Option[Cursor], acc: Vector[Record]): IO[Vector[Record]] = view.page(kind, after).flatMap { page =>
      page.check(kind, after, view.witness.snapshot, wide)
      val next = acc ++ page.records
      assert(next.size <= wide.records)
      page.next.fold(IO.pure(next))(last => IO.defer(walk(Some(last), next)))
    }
    walk(None, Vector.empty)
  }

  test("frozen PostgreSQL archive keeps old cuts and promotes raw-only growth once") {
    ClickHouseFixture { fixture =>
      Pair.postgres { cfg => Pair.started(cfg) { db =>
        val owner = cfg.users.head.id
        val archive = new PostgresArchive(db, cfg, RevisionLayoutPolicy.Epochs)
        val base = UploadFixtures.header(3) ++ UploadFixtures.pi("m", "s", "user", "portable message", 1)
        val one = UploadFixtures.request(identity(), 0, base)
        val start = "{\"text\":\""
        val prefix = base.raw + "{}\n" + start
        val longLine = start + "x" * (BlockBytes - utf8(prefix).size - 1) + "🙂\"}"
        val rawOnly = base ++ UploadFixtures.Content(List("{}", longLine, "{\"id\":\"raw-parent\"}"), Nil)
        val next = UploadFixtures.request(one.source, 1, rawOnly)
        val first = archive.ingest(owner, one)
        val second = archive.ingest(owner, next)
        val legacyArchive = new PostgresArchive(db, cfg, RevisionLayoutPolicy.Legacy)
        val legacyBase = revision(identity(), 0, List("p" -> "legacy message"))
        val plain = legacyBase.copy(files = legacyBase.files :+ chronicle.api.RawFile("empty.jsonl", Wire.hash(""), ""))
        val legacy = legacyArchive.ingest(owner, plain)
        val oldReceipt = revision(identity(), 0, List("p" -> "then purged")).copy(requestId = new UUID(0L, 2L))
        val greatestReceipt = again(oldReceipt, 1).copy(requestId = new UUID(0L, 1L))
        val purged = archive.ingest(owner, oldReceipt)
        val latest = archive.ingest(owner, greatestReceipt)
        val mutations = new PostgresOwnerMutations(new PostgresAccountUnits(db, () => db.searchUnits))
        assert(mutations.mutate(owner)(_.purge(purged.sessionId)))

        val input = Pair.inputs(cfg, db)
        val binding = input.binding
        val physical = new Physical(fixture.db.direct, fixture.db.name, Engines.Units)
        val engineConfig = Engines.config(fixture.db, Engines.Units)
        val targetId = TargetId(physical.identity(), fixture.db.name, Backend.ClickHouse)
        val fence = new PostgresTransferFence(db, binding)
        val prep = for {
          path <- folder
          frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), targetId, Placement.Store)))
          read <- PostgresTransferPreparation.open(fence, frozen, path, db.profiles, cfg.indexingPolicy.defaultEnabled, None)
        } yield read
        prep.use { read =>
          val source = slice(read)
          read.prepareForSeal(wide, wide) *> source.exporting(wide) { view => for {
            manifest <- ExportView.scan(view, wide)
            rows <- kinds.toVector.traverse(k => collected(view, k).map(k -> _)).map(_.toMap)
            reservation = Reservation(read.frozen, manifest.root)
            _ <- IO(assert(rows(Logical.FileBlock).exists { case b: Record.FileBlock => b.offset == BlockBytes; case _ => false }))
            wrongTombstone = new ExportView {
              def witness = view.witness
              def requireUnchanged = view.requireUnchanged
              def validateClosure = view.validateClosure
              def fileWindow(file: FileId, offset: Long, length: Int) = view.fileWindow(file, offset, length)
              def page(kind: Logical, after: Option[Cursor]) = view.page(kind, after).map { page =>
                page.copy(records = page.records.map {
                  case s: Record.Source if s.session == purged.sessionId => s.copy(revision = s.revision - 1)
                  case other => other
                })
              }
            }
            open = ClickHouseTransferSliceOpen.resource(engineConfig, input.declaration, Placement.Store,
              binding.accountKeyIdentity, binding.adoption, binding.policy, wide)
            improper <- ExportView.scan(wrongTombstone, wide)
            failure <- open.use(_.preflight(Reservation(read.frozen, improper.root), improper, wrongTombstone)).attempt
            _ <- IO {
              val k = ClickHouseTransferSources.sourceKey(purged.sessionId)
              assertEquals(failure.left.toOption, Some(TransferFailure(Refusal.ManifestMismatch, Some(Logical.Source), Some(rangeOf(k)))))
            }
            data = Pair.Slice(source, manifest, reservation, rows)
            from <- IO(System.nanoTime())
            copied <- open.use(Pair.copy(_, data, wide))
            staged <- IO(System.nanoTime())
            result <- open.use { reopened => for {
              _ <- Pair.fill(reopened, reservation, wide, copied)
              installed <- IO(System.nanoTime())
              _ <- reopened.exporting(wide) { target =>
                val origin = rows(Logical.Revision).collectFirst { case r: Record.Revision if r.id.session == first.sessionId => r.origin }.get
                val file = FileId(origin, 0)
                val offset = BlockBytes.toLong - 5L
                for {
                  expected <- view.fileWindow(file, offset, 12)
                  actual <- target.fileWindow(file, offset, 12)
                } yield assertEquals(actual, expected)
              }
              verified <- Pair.verify(reopened, data, Pair.Single)
            } yield (installed, verified) }
            (installed, verified) = result
            end <- IO(System.nanoTime())
            _ <- IO {
              val bytes = fixture.db.rows("SELECT sum(bytes_on_disk) AS bytes FROM system.parts WHERE active AND database = currentDatabase()").head.whole("bytes")
              val n = ClickHouseTransferArchiveImport.kinds.iterator.map(rows(_).size).sum
              println(s"Archive paired: $n rows; copy ${(staged - from) / 1e9}s; validate+promote ${(installed - staged) / 1e9}s; readback ${(end - installed) / 1e9}s; Ready active parts=$bytes; load=$load")
            }
            retired <- fence.retire(reservation, verified)
            complete <- open.use(_.complete(verified, retired, None))
            _ <- IO {
              val serving = fixture.storage(fixture.engine(), cfg)
              val raws = serving.rawStore(BlockBytes)
              assertEquals(raws.raw(owner, first.sessionId, Some(first.revision)).files, one.files)
              assertEquals(raws.raw(owner, second.sessionId, Some(second.revision)).files, next.files)
              assertEquals(serving.ingest(owner, next), second)
              assertEquals(code(serving.ingest(owner, next.copy(redacted = !next.redacted)))._1, "conflict")
              assertEquals(serving.ingest(owner, plain), legacy)
              assertEquals(serving.ingest(owner, greatestReceipt), latest)
              assertEquals(code(serving.ingest(owner, greatestReceipt.copy(redacted = !greatestReceipt.redacted)))._1, "conflict")
              val legacyCut = revisionOf(serving, legacy.sessionId, legacy.revision)
              assertEquals(legacyCut.rawState, None)
              val child = UploadFixtures.pi("child", "raw-parent", "assistant", "child of raw-only record", rawOnly.lines.size)
              val ask = UploadFixtures.declaration(one.source, second.revision, rawOnly ++ child, Some(rawOnly))
              val uploads = serving.uploadStore(UploadPolicy.production)
              val upload = uploads.open(owner, ask).uploadId
              UploadFixtures.send(uploads, owner, upload, UploadFixtures.part(0, child))
              val third = uploads.commit(owner, upload)
              assertEquals(revisionOf(serving, third.sessionId, third.revision).epoch, revisionOf(serving, second.sessionId, second.revision).epoch)
              assertEquals(raws.raw(owner, first.sessionId, Some(first.revision)).files, one.files)
            }
            replay <- open.use(_.complete(verified, retired, None))
            _ <- IO(assertEquals(replay, complete))
          } yield () }
        }.unsafeRunSync()
      }}
    }
  }
}
