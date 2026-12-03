package haystack.storage

import cats.effect.IO
import cats.syntax.all.*
import haystack.domain.Fault
import haystack.storage.clickhouse.{ClickHouseStorage, HaystackKinds}
import ponygirls.clickhouse.{ClickHouseEngine, Columns, Engines, OwnedServer, Row, TestDatabase, UnitLimits}
import TestSupport.*

/** A ClickHouse store whose layout row another build wrote, as going back meets it: a build of a higher layout number
  * leaves a store an earlier build's import filled, and a store that any build left stays left. ClickHouse only: the
  * layout's row is this store's. */
final class ClickHouseRetiredLayoutTest extends ContractSuite {
  private val source = ImportSource("postgresql/7000000000000000001/16384/1764672000000000", "content-of-the-case")
  private def store(body: (ClickHouseEngine, ClickHouseStorage) => IO[Unit]): Unit = {
    val database = new TestDatabase(OwnedServer.required)
    try run(ClickHouseEngine.resource(Engines.config(database, UnitLimits.production)).use(engine =>
      body(engine, ClickHouseStorage(engine, TransferSupport.policy, TransferSupport.profile, TransferSupport.indexing))))
    finally database.close()
  }
  /** The layout's row as a build wrote it. */
  private def lay(engine: ClickHouseEngine, body: String): IO[Unit] = engine.write(_.put(Row(HaystackKinds.Store, HaystackKinds.LayoutKey, body, Columns.empty)))
  private def laid(engine: ClickHouseEngine): IO[Option[String]] = engine.read(_.get(HaystackKinds.Store, HaystackKinds.LayoutKey).map(_.body))
  private val left = Left(Fault("config", StoreImport.retiredText(source.origin)))

  test("a store that an earlier build's import filled, its layout row that build's number, with the import ended or in the middle: this build says of the import what the row of the import says, leaves the store by its own mark, and the store then refuses a start in words that name the source") {
    val earlier = HaystackKinds.PreviousLayout.toString
    Vector(earlier -> true, earlier + "/importing" -> false).foreach { (body, ended) => store { (engine, storage) => for {
      _ <- storage.beginImport(Activity, source, "start")
      _ <- IO.whenA(ended)(storage.completeImport(0L))
      _ <- lay(engine, body)
      _ <- storage.importState.map(assertEquals(_, if (ended) ImportState.Complete(source) else ImportState.OtherBuild(source, later = false)))
      _ <- storage.retireImport(source)
      _ <- laid(engine).map(assertEquals(_, Some(HaystackKinds.RetiredLayout)))
      _ <- storage.importState.map(assertEquals(_, ImportState.Retired(source)))
      _ <- storage.migrate(Activity).attempt.map(assertEquals(_, left))
    } yield () } }
  }

  test("a store that a build of another layout number left stays left for this build: it says so of the import, refuses a start and the projection's first page in words, takes neither a piece nor the import's last unit, and leaving it again writes nothing; an origin that is no name is not printed") {
    Vector("2/retired", "7/retired").foreach { body => store { (engine, storage) => for {
      _ <- storage.beginImport(Activity, source, "start")
      _ <- lay(engine, body)
      _ <- storage.importState.map(assertEquals(_, ImportState.Retired(source)))
      starts <- (storage.migrate(Activity).attempt, storage.initializeProjection.attempt).tupled; _ = assertEquals(starts, (left, left))
      _ <- storage.importRevisions(1L, Vector.empty, "next").attempt.map(assertEquals(_, Left(TransferRefused(TransferRefusal.NotImporting))))
      _ <- storage.completeImport(0L).attempt.map(assertEquals(_, Left(TransferRefused(TransferRefusal.NotImporting))))
      _ <- storage.retireImport(source) *> laid(engine).map(assertEquals(_, Some(body)))
    } yield () } }
    // A store that a later build laid out, its import ended or not: this build says so and marks nothing.
    val later = (HaystackKinds.LayoutVersion + 1).toString
    Vector(later -> true, later + "/importing" -> false, "no layout of any build" -> true).foreach { (body, ended) => store { (engine, storage) => for {
      _ <- storage.beginImport(Activity, source, "start")
      _ <- IO.whenA(ended)(storage.completeImport(0L))
      _ <- lay(engine, body)
      _ <- storage.importState.map(assertEquals(_, ImportState.OtherBuild(source, later = true)))
      _ <- storage.retireImport(source).attempt.map(assertEquals(_, Left(TransferRefused(TransferRefusal.LaterLayout))))
      _ <- laid(engine).map(assertEquals(_, Some(body)))
    } yield () } }
    val unnamed = ImportSource("a \"store\" that\nnames nothing", "content-of-the-case")
    store { (_, storage) => for {
      _ <- storage.beginImport(Activity, unnamed, "start") *> storage.retireImport(unnamed)
      _ <- storage.importState.map(assertEquals(_, ImportState.Retired(unnamed)))
      _ <- storage.migrate(Activity).attempt.map(assertEquals(_, Left(Fault("config", "unknown database migration"))))
    } yield () }
  }
}
