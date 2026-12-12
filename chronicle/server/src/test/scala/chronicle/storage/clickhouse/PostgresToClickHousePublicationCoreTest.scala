package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PublicationFixtures.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.TransferPairSupport as Pair
import java.nio.file.{Files, Path}
import java.util.UUID
import ponygirls.clickhouse.{Engines, RuntimeInventory as Physical}
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class PostgresToClickHousePublicationCoreTest extends munit.FunSuite {
  override val munitTimeout = ClickHouseAdapter.LegBound
  private val kinds = Pair.Authority.toSet ++ Set(Logical.Adoption, Logical.Space, Logical.Profile, Logical.OwnerTarget,
    Logical.Generation, Logical.Interval, Logical.Passage, Logical.Span, Logical.Context, Logical.ValueBlock) ++
    ClickHouseTransferArchiveImport.kinds

  private def folder: Resource[IO, Path] = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-core-pair"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }
  private def slice(read: PostgresTransferPreparation): StoreExport = new StoreExport {
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = work(new ExportView {
      val witness = ExportWitness.Source(read.frozen)
      def requireUnchanged = read.requireUnchanged
      def validateClosure = requireUnchanged
      def fileWindow(file: FileId, offset: Long, length: Int) = read.fileWindow(file, offset, length)
      def page(kind: Logical, after: Option[Cursor]) =
        if (kinds(kind)) read.page(kind, after, bounds) else IO.pure(Page(Vector.empty, None))
    })
  }

  test("a frozen publication points to its assigned revision, not the later source head") {
    Pair.postgres { initial =>
      val cfg = initial.copy(indexing = initial.indexing.copy(incrementalPublication = true))
      Pair.started(cfg) { db =>
        val pg = new PostgresArchive(db, cfg)
        val worker = ModelFixtures.worker(pg, new Scripted, new Vectors, cfg, new WorkerLog().logger)
        val requestOne = request(List(context(0)))
        val first = pg.ingest("a", requestOne)
        assert(worker.once.unsafeRunSync())
        val old = pg.session("a", first.sessionId).view
        pg.ingest("a", request(List(context(0), context(1)), Some(requestOne.source), 1))
        val input = Pair.inputs(cfg, db)
        val binding = input.binding
        ClickHouseFixture { fixture =>
          val config = Engines.config(fixture.db, Engines.Units)
          val physical = new Physical(fixture.db.direct, fixture.db.name, Engines.Units)
          val id = TargetId(physical.identity(), fixture.db.name, Backend.ClickHouse)
          val fence = new PostgresTransferFence(db, binding)
          val open = ClickHouseTransfer.resource(config, input.declaration, binding.placement, binding.accountKeyIdentity,
            binding.adoption, binding.policy, Pair.Wide)
          val prep = for {
            path <- folder
            frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), id, Placement.Store)))
            read <- PostgresTransferPreparation.open(fence, frozen, path, db.profiles, cfg.indexingPolicy.defaultEnabled, None)
          } yield read
          prep.use { read =>
            read.prepareForSeal(Pair.Wide, Pair.Wide) *> slice(read).exporting(Pair.Wide) { view => for {
              manifest <- ExportView.scan(view, Pair.Wide)
              src <- view.page(Logical.Source, None)
              generation <- view.page(Logical.Generation, None)
              _ <- IO {
                val s = src.records.collectFirst { case s: Record.Source if s.session == first.sessionId => s }.get
                val g = generation.records.collectFirst { case g: Record.Generation if s.published.contains(g.id.id) => g }.get
                assertEquals(g.revision, old.revision)
                assert(g.revision < s.revision)
              }
              _ <- open.use(_.preflight(Reservation(read.frozen, manifest.root), manifest, view))
            } yield () }
          }.unsafeRunSync()
        }
      }
    }
  }
}
