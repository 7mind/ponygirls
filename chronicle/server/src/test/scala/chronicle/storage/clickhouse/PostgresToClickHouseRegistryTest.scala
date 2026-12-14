package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{EmbeddingLedger, IndexProfileCatalog, IndexProfiles, OwnerProfileSwitch, OwnerTarget, OwnerTargets, PostgresTransferFence, PostgresTransferPreparation}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.TransferPairSupport.*
import io.circe.Json
import java.nio.file.{Files, Path}
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{Engines, RuntimeInventory as Physical}
import ponygirls.retrieval.ManifestSource
import ponygirls.retrieval.clickhouse.ClickHouseManifestLedger
import ponygirls.retrieval.postgres.PostgresManifestLedger
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class PostgresToClickHouseRegistryTest extends munit.FunSuite {
  override val munitTimeout = ClickHouseAdapter.LegBound

  private val kinds = Authority ++ Vector(Logical.Adoption, Logical.Space, Logical.Profile, Logical.OwnerTarget, Logical.ValueBlock)
  private def directory: Resource[IO, Path] = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-registry-pair"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }
  private def drain(view: ExportView, kind: Logical, bounds: Bounds): IO[Vector[Record]] = {
    def loop(at: Option[Cursor], acc: Vector[Record], left: Int): IO[Vector[Record]] = IO.defer {
      if (left <= 0) throw TransferFailure(Refusal.Limit, Some(kind))
      view.page(kind, at).flatMap { page =>
        page.check(kind, at, view.witness.snapshot, bounds)
        val all = acc ++ page.records
        page.next.fold(IO.pure(all))(next => loop(Some(next), all, left - 1))
      }
    }
    loop(None, Vector.empty, 32)
  }
  /** The prepared reader is real; only the set of kinds is sliced. These registry fixtures have no archive/work
    * records and no blocked values outside the slice. The transfer control checks the closure before promoting. */
  private def slice(read: PostgresTransferPreparation): StoreExport = new StoreExport {
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = read.requireUnchanged *> work(new ExportView {
      val witness = ExportWitness.Source(read.frozen)
      def requireUnchanged: IO[Unit] = read.requireUnchanged
      def validateClosure: IO[Unit] = read.requireUnchanged
      def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = read.fileWindow(file, offset, length)
      def page(kind: Logical, after: Option[Cursor]): IO[Page] =
        if (kinds.contains(kind)) read.page(kind, after, bounds) else IO.pure(Page(Vector.empty, None))
    })
  }

  test("a product-written PostgreSQL registry and its windows survive native reserve, reopen and readback") {
    postgres { initial =>
      val config = initial.copy(users = initial.users.map(u => if (u.id == "c") u.copy(enabled = false) else u))
      started(config) { db =>
        val current = db.profiles.preferred
        val historical = IndexProfileCatalog.current(config.copy(embedding = config.embedding.copy(
          dimensions = current.embedding.dimensions + 2, revision = "retained earlier space"))).preferred
        val alternative = IndexProfileCatalog.current(config.copy(annotation = config.annotation.copy(model = "earlier annotation")))
        val (history, previous) = db.transaction { c =>
          // The source prices the stored TOAST datum conservatively. This value crosses the block grid
          // through JSON escaping, while its binary JSONB fits that separate source-side budget.
          val escaped = "\u0001"
          val escapedBytes = canonicalJson(Json.fromString(escaped)).size - 2 // enclosing quotes
          val descriptor = Json.arr(Json.fromString(escaped * (BlockBytes / escapedBytes + 1) + "😀"))
          val blocked = IndexProfileCatalog.contextAware(historical.embedding, descriptor)
          IndexProfiles.register(c, blocked)
          alternative.register(c)
          val plan = OwnerProfileSwitch.preview(c, "a", alternative)
          OwnerProfileSwitch.apply(c, "a", OwnerProfileSwitch.Apply(UUID.randomUUID(), plan.targetProfile, plan.selectionHash), alternative)
          val ledger = new PostgresManifestLedger(EmbeddingLedger.table, EmbeddingLedger.namespace).on(c)
          val start = ledger.current.get.manifest
          val other = start.copy(space = historical.embedding)
          val at = Instant.parse("2026-01-02T03:04:05.123456Z")
          ledger.adopt(other, ManifestSource.Reported, at)
          ledger.adopt(start, ManifestSource.Declared, at.plusNanos(1000L))
          (ledger.history(3), OwnerTargets.read(c, "a", lock = false))
        }
        val source = inputs(config, db)
        val binding = source.binding
        ClickHouseFixture { f =>
          val cfg = Engines.config(f.db, Engines.Units)
          def opened = ClickHouseTransferSliceOpen.resource(cfg, source.declaration, binding.placement, binding.accountKeyIdentity,
            binding.adoption, binding.policy, Wide)
          val fence = new PostgresTransferFence(db, binding)
          val fixture = for {
            root <- directory
            empty <- Resource.eval(opened.use(pristine))
            frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
            read <- PostgresTransferPreparation.open(fence, frozen, root, db.profiles, config.indexingPolicy.defaultEnabled, None)
          } yield read
          fixture.use { read => for {
            _ <- read.prepareForSeal(Wide, Single)
            source = slice(read)
            small <- source.exporting(Single)(v => kinds.traverse(k => drain(v, k, Single).map(k -> _)).map(_.toMap))
            _ <- IO(assert(small(Logical.ValueBlock).nonEmpty))
            manifest <- source.exporting(Wide)(ExportView.scan(_, Wide))
            captured = Slice(source, manifest, Reservation(read.frozen, manifest.root), small)
            staged <- opened.use(copy(_, captured, Wide))
            _ <- opened.use { target => for {
              standing <- target.standing(Some(captured.reservation.id))
              _ <- IO(assertEquals(standing, TargetStanding.Reserved(captured.reservation, staged)))
              tables <- IO.blocking(new Physical(f.db.direct, f.db.name, Engines.Units).catalog(
                ChronicleTables.all(List(current.embedding.dimensions, historical.embedding.dimensions)) ++
                  List(ClickHouseTransferRows.AuthorityTable, ClickHouseTransferRows.FamilyTable)))
              _ <- IO(assert(!tables.unexpected && tables.names.contains(ChronicleTables.vectors(historical.embedding.dimensions).name)))
              _ <- fill(target, captured.reservation, Wide, staged)
              verified <- verify(target, captured, Single)
              _ <- target.complete(verified, Retirement(captured.reservation, verified, UUID.randomUUID()), None)
            } yield () }
          } yield () }.unsafeRunSync()
          val product = f.storage(f.engine(), config)
          val ledger = new ClickHouseManifestLedger(EmbeddingLedger.namespace)
          assertEquals(product.reading(view => ledger.history(view, history.size)), history)
          val handler = new ClickHouseProfileSwitch(db.profiles)
          val plan = product.reading(handler.plan(_, "a"))
          assertEquals(plan.currentProfile, previous.profile)
          product.writing(handler.apply(_, "a", OwnerProfileSwitch.Apply(UUID.randomUUID(), plan.targetProfile, plan.selectionHash)))
          assertEquals(product.reading(view => TargetRow.checked(view.get(TargetRow.kind.name, TargetRow.kind.key("a")).get)._2),
            OwnerTarget(current.profile, previous.epoch + 1L))
        }
      }
    }
  }
}
