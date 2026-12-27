package haystack.storage

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import haystack.domain.*
import haystack.storage.postgres.{Migrations,PostgresItemRepository,PostgresStorage,Sql}
import java.lang.reflect.{InvocationTargetException, Method, Proxy}
import java.sql.{Connection, Driver, DriverManager}
import java.util.Properties
import java.util.concurrent.ConcurrentLinkedQueue
import scala.jdk.CollectionConverters.*
import TestSupport.*
import TransferSupport.*

/** PostgreSQL only: what the export does with a database no port can arrange (a layout other than this binary's, rows
  * that contradict each other, a text outside the write envelope, each made by SQL), and the statements it sends,
  * which are PostgreSQL's own. What an export gives of a store the ports wrote is the contract's (`StoreExportContract`). */
final class PostgresExportRowsTest extends ContractSuite {
  private def all[A](read: Option[String] => IO[ExportPiece[A]]): IO[Vector[Vector[A]]] = {
    def loop(after: Option[String], pieces: Vector[Vector[A]]): IO[Vector[Vector[A]]] = read(after).flatMap(piece => piece.next.fold(IO.pure(pieces :+ piece.records))(next => loop(Some(next), pieces :+ piece.records)))
    loop(None, Vector.empty)
  }
  /** The whole export in pieces of one record, so that every row is once the first and once the last of a piece. */
  private def exported(storage: StoreExport, bounds: PieceBounds = PieceBounds(1, 1000)): IO[Either[TransferRefusal, (Int, Int)]] =
    storage.exporting(bounds)(view => (all(view.revisions), all(view.writes)).mapN((revisions, writes) => revisions.flatten.size -> writes.flatten.size)).attempt.map {
      case Right(counts) => Right(counts)
      case Left(TransferRefused(refusal)) => Left(refusal)
      case Left(other) => throw other
    }
  /** A store with three items the ports wrote (`p:a` of three revisions, `p:b` and `p:c` of one), then changed by SQL. */
  private def changed(name: String, expected: Either[TransferRefusal, (Int, Int)])(change: Connection => Unit): Unit = test(name) {
    run(PostgresStorageAdapter.store.use { case store: PostgresStorageAdapter.Store => for {
      storage <- IO(store.source(policy, profile, indexing))
      _ <- storage.migrate(Activity) *> storage.initializeProjection
      _ <- storage.items.commit(op("p:a"), Alice, Now) *> storage.items.commit(op("p:a", 1L, doc("second")), Bot, Later) *> storage.items.commit(op("p:a", 2L, doc("third")), Alice, Later)
      _ <- storage.items.commit(op("p:b"), Bot, Now) *> storage.items.commit(op("p:c"), Alice, Now)
      whole <- exported(storage); _ = assertEquals(whole, Right(5 -> 5))
      _ <- store.sql(change)
      found <- exported(storage); _ = assertEquals(found, expected)
      // Whatever the pieces' size: the rows are judged, not their place in a piece.
      large <- exported(storage, PieceBounds.production); _ = assertEquals(large, expected)
    } yield () })
  }
  private val inconsistent = Left(TransferRefusal.SourceInconsistent)
  changed("a history that lost its first revision is refused", inconsistent)(Sql.update(_, "DELETE FROM item_revisions WHERE item_id='a' AND revision=1"))
  changed("a history with a gap is refused", inconsistent)(Sql.update(_, "DELETE FROM item_revisions WHERE item_id='a' AND revision=2"))
  changed("an item whose current revision has no row is refused", inconsistent)(Sql.update(_, "DELETE FROM item_revisions WHERE item_id='a' AND revision=3"))
  changed("the last item without its current revision is refused", inconsistent)(Sql.update(_, "DELETE FROM item_revisions WHERE item_id='c'"))
  changed("an item without a revision is refused: the first, one in the middle", inconsistent)(Sql.update(_, "DELETE FROM item_revisions WHERE item_id IN ('a','b')"))
  changed("an item without a revision before all others and after all others is refused", inconsistent) { c =>
    Sql.update(c, "INSERT INTO items SELECT project_id,'0',revision,document,document_text,created_at,created_by,modified_at,modified_by FROM items WHERE item_id='b'")
    Sql.update(c, "INSERT INTO items SELECT project_id,'z',revision,document,document_text,created_at,created_by,modified_at,modified_by FROM items WHERE item_id='b'")
  }
  changed("revisions of an item that has no row are refused", inconsistent)(Sql.update(_, "DELETE FROM items WHERE item_id='b'"))
  changed("a revision beyond the item's current one is refused", inconsistent)(Sql.update(_, "UPDATE items SET revision=2 WHERE item_id='a'"))
  changed("an item whose own text is not its current revision's is refused", inconsistent)(Sql.update(_, "UPDATE items SET document_text=replace(document_text,'third','other') WHERE item_id='a'"))
  changed("an item whose own author is not its current revision's is refused", inconsistent)(Sql.update(_, "UPDATE items SET modified_by='somebody' WHERE item_id='a'"))
  changed("a text outside the write envelope is refused, in an earlier revision too", Left(TransferRefusal.SourceUnreadable))(
    Sql.update(_, """UPDATE item_revisions SET document_text='{"title":"no shape"}' WHERE item_id='a' AND revision=1"""))
  changed("a recorded outcome that is not one is refused", Left(TransferRefusal.SourceUnreadable))(Sql.update(_, """UPDATE write_requests SET outcome='"text"'::jsonb WHERE token_id='t2'"""))
  changed("rows that say one thing are exported whole, whatever was done to rows that are not carried", Right(5 -> 5))(Sql.update(_, "DELETE FROM item_search"))

  test("a database of another layout is refused and nothing of it is changed: one that no server migrated, one without the last migration, one with a migration this binary does not know") {
    run(PostgresStorageAdapter.store.use { case store: PostgresStorageAdapter.Store => for {
      storage <- IO(store.source(policy, profile, indexing))
      empty <- exported(storage); _ = assertEquals(empty, Left(TransferRefusal.SourceNotCurrent))
      untouched <- store.sql(c => Sql.rows(c, "SELECT count(*) FROM pg_tables WHERE schemaname='public'")(_.getLong(1)).head); _ = assertEquals(untouched, 0L)
      _ <- storage.migrate(Activity)
      current <- exported(storage); _ = assertEquals(current, Right(0 -> 0))
      required = Migrations.preFenceVersions.last
      _ <- store.sql(Sql.update(_, "DELETE FROM schema_migrations WHERE version=?", required))
      ledger = store.sql(c => Sql.rows(c, "SELECT version,applied_at FROM schema_migrations ORDER BY version")(r => r.getString(1) -> r.getTimestamp(2).toInstant))
      gap <- ledger
      earlier <- exported(storage); _ = assertEquals(earlier, Left(TransferRefusal.SourceNotCurrent))
      unchanged <- ledger; _ = assertEquals(unchanged, gap)
      _ <- store.sql(Sql.update(_, "INSERT INTO schema_migrations(version) VALUES(?),('9999-later')", required))
      foreign <- ledger
      later <- exported(storage); _ = assertEquals(later, Left(TransferRefusal.SourceNotCurrent))
      retained <- ledger; _ = assertEquals(retained, foreign)
    } yield () })
  }

  test("a populated predecessor can export without installing retrieval or changing the service ledger") {
    run(emptyDatabase.use { db =>
      val source = PostgresStorage(db, policy, None, indexing)
      val ledger = db.transaction(c => Sql.rows(c, "SELECT version,applied_at FROM schema_migrations ORDER BY version")(r => r.getString(1) -> r.getTimestamp(2).toInstant))
      for {
        _ <- Migrations.initialize(db, Activity, Migrations.preFenceVersions)
        _ <- new PostgresItemRepository(db).commit(op(), Alice, Now)
        before <- ledger
        result <- exported(source)
        _ = assertEquals(result, Right(1 -> 1))
        after <- ledger
        _ = assertEquals(after, before)
        retrieval <- db.transaction(c => Sql.rows(c,"SELECT to_regclass('pony_retrieval_migrations') IS NULL")(_.getBoolean(1)).head)
        _ = assert(retrieval)
      } yield ()
    })
  }

  test("a partially installed retrieval layout is not a transfer source") {
    run(PostgresStorageAdapter.store.use { case store: PostgresStorageAdapter.Store => for {
      storage <- IO(store.source(policy, profile, indexing))
      _ <- storage.migrate(Activity) *> storage.initializeProjection
      _ <- store.sql(Sql.update(_, "ALTER TABLE pony_retrieval_extra_attributes RENAME TO missing_extra_attributes"))
      _ <- exported(storage).map(assertEquals(_, Left(TransferRefusal.SourceNotCurrent)))
      refused <- storage.retire(Retirement.of("http://clickhouse.example:8123/haystack", "content")).attempt
      _ = assertEquals(refused, Left(TransferRefused(TransferRefusal.SourceNotCurrent)))
      _ <- storage.standing.map(state => assertEquals(state.retirement, None))
      _ <- store.sql(Sql.update(_, "ALTER TABLE missing_extra_attributes RENAME TO pony_retrieval_extra_attributes"))
      _ <- store.sql(Sql.update(_, "ALTER VIEW pony_retrieval_mf_read_sources RENAME TO missing_retrieval_view"))
      _ <- exported(storage).map(assertEquals(_, Left(TransferRefusal.SourceNotCurrent)))
    } yield () })
  }

  /** A JDBC driver ahead of PostgreSQL's that keeps the text of every statement a connection prepares. */
  private final class Recorder extends Driver {
    private val postgres = new org.postgresql.Driver
    val statements = new ConcurrentLinkedQueue[String]
    def connect(url: String, info: Properties): Connection = Option(postgres.connect(url, info)).map { opened =>
      classOf[Connection].cast(Proxy.newProxyInstance(getClass.getClassLoader, Array[Class[?]](classOf[Connection]), (_, method: Method, args: Array[AnyRef]) => {
        if (method.getName == "prepareStatement") statements.add(args(0).toString.replaceAll("\\s+", " ").trim)
        try method.invoke(opened, (if (args == null) Array.empty[AnyRef] else args)*) catch { case failure: InvocationTargetException => throw failure.getCause }
      }))
    }.orNull
    def acceptsURL(url: String): Boolean = postgres.acceptsURL(url)
    def getPropertyInfo(url: String, info: Properties): Array[java.sql.DriverPropertyInfo] = postgres.getPropertyInfo(url, info)
    def getMajorVersion: Int = postgres.getMajorVersion
    def getMinorVersion: Int = postgres.getMinorVersion
    def jdbcCompliant: Boolean = postgres.jdbcCompliant
    def getParentLogger: java.util.logging.Logger = postgres.getParentLogger
  }
  private val recorded: Resource[IO, Recorder] = Resource.make(IO {
    val recorder = new Recorder
    val registered = DriverManager.getDrivers.asScala.toVector.filter(_.isInstanceOf[org.postgresql.Driver])
    registered.foreach(DriverManager.deregisterDriver)
    DriverManager.registerDriver(recorder)
    registered.foreach(DriverManager.registerDriver)
    recorder
  })(recorder => IO(DriverManager.deregisterDriver(recorder)))

  test("an export is one transaction that only reads, and a piece is the same few statements whatever the store holds: ranges of a primary key with a limit, never a table to its end") {
    run(recorded.flatMap(recorder => PostgresStorageAdapter.store.map(recorder -> _)).use { (recorder, store) => for {
      storage <- IO(store.source(policy, profile, indexing))
      _ <- storage.migrate(Activity) *> storage.initializeProjection
      /** The statements of one export in pieces of four records, and how many pieces of each kind it took. */
      traced = IO(recorder.statements.clear()) *> storage.exporting(PieceBounds(4, 100000))(view => (all(view.revisions), all(view.writes), all(view.accounts)).mapN((revisions, writes, accounts) =>
        (revisions.size, writes.size, accounts.size))).map(pieces => pieces -> recorder.statements.asScala.toVector)
      _ <- (1 to 3).toVector.traverse_(i => storage.items.commit(op(s"p:$i"), Alice, Now))
      (few, small) <- traced
      _ <- (4 to 60).toVector.traverse_(i => storage.items.commit(op(s"p:$i"), Alice, Now) *> storage.items.commit(op(s"p:$i", 1L, doc("again")), Bot, Later))
      _ <- storage.accounts.transaction { store => val preferences = store.indexing(ponygirls.auth.IndexingService.Haystack, indexing); (1 to 9).foreach(i => preferences.setChoice(s"user$i", ponygirls.auth.IndexingChoice.Disable)) }
      (many, large) <- traced
      // The pool's reset of a borrowed connection, then the transaction's own statements.
      own = (statements: Vector[String]) => statements.dropWhile(!_.startsWith("SET TRANSACTION"))
      _ = assertEquals(own(small).head, "SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY")
      _ = assertEquals(own(small).count(_.startsWith("SET TRANSACTION")), 1)
      // Opening, fourteen statements: the snapshot, the layout (two statements of Haystack's tables, seven of the account
      // tables': their three schemas and the table of the identities of provider sign-in, two versions, and the
      // catalog's read of the columns added to the account tables without a new version; two reads of the retrieval adapter: the relations of its inventory, then its recorded
      // ledger, by which the layout is chosen), the project, the store's name. Then two statements for each piece of revisions (the
      // revisions with their items; the items' keys of the range), one for each piece of recorded writes and one for
      // each piece of account rows (a kind without a row is one piece; nine preferences are three).
      opening = 14
      _ = assertEquals((few, own(small).size), ((1, 1, 7), opening + 2 * 1 + 1 + 7))
      _ = assertEquals((many, own(large).size), ((30, 30, 9), opening + 2 * 30 + 30 + 9))
      // The same texts, whatever the store holds. A kind's first piece has no position and the later ones have one;
      // a range of items has a lower end after the first piece and an upper end before the last: eight texts for
      // the items and the recorded writes, of which a store of several pieces sends seven and a store of one piece
      // the eighth; one text for each kind of account rows, and one more for a kind of several pieces.
      pieces = (statements: Vector[String]) => own(statements).drop(opening).distinct
      _ = assertEquals(pieces(large).size, 7 + 7 + 1, pieces(large))
      _ = assertEquals((pieces(large) ++ pieces(small)).distinct.size, 8 + 7 + 1, pieces(small))
      _ = assert((pieces(large) ++ pieces(small)).forall(_.contains(" LIMIT ?")), pieces(large))
      _ = assert(own(large).tail.forall(_.startsWith("SELECT")), own(large))
    } yield () })
  }
}
