package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesCollection.Namespace
import chronicle.api.*
import java.time.Clock
import java.util.UUID
import munit.Assertions.*
import ponygirls.retrieval.CollectionBacklog

/** The logical pieces sweep's contract over the preparation leg's fixture ([[ClickHousePreparationLegFixture]]), one owned database for
  * each case.
  *
  *  - Publication, claims, the staged sweep and every plant are the preparation leg's. Added to its fixture are what this contract also
  *    does: the legacy publication (`withoutPreparation`), the real [[ClickHousePiecesFill]] with the contract's hooks, the real ordinary
  *    verifier, the owner mutations and the shared search, all on the competitor's handle of the same database.
  *  - The sweep is the real [[ClickHousePiecesSweep]] and the collection the real [[ClickHousePiecesCollection]], both on one storage of
  *    their own (an engine of its own over the same database, with no place around its units). The collector's pass is the product's order:
  *    [[PiecesSweep.beforeCollection]] of that sweep and that collection; the default sweep is not run in addition.
  *  - A restart keeps the stored notices and discards the sweep's scheduling in this process.
  *  - The port operations observed are the sweeper's own storage's mutations of the Pieces namespace.
  *  - Nothing here collects physically: across every pass of the sweep and of the collection the search tables' rows and bytes (what the
  *    staging wrote) are read through the database's own client before and after and must be unchanged. A stale token or a drained queue
  *    is the store's logical answer; `storedRows` is `None`, the logical-store branch the contract names. */
private[clickhouse] object ClickHouseSweepLegFixture extends PiecesSweepContract.Backend {
  def use(config: Config, budget: Int)(work: PiecesSweepContract.Store => Unit): Unit =
    ClickHousePreparationLegFixture.use(config, SpaceForm.Piece)(preparation => work(new Case(preparation, config, budget)))

  private final class Case(prepared: PiecesPreparationContract.Fixture, config: Config, budget: Int) extends PiecesSweepContract.Store {
    private val peer = ClickHouseHeldProofLegFixture.archive(prepared.competing)
    private val sweeping: ClickHouseStorage =
      ClickHouseStorage.withHeadWrites(peer.db.engine(), config, peer.catalog, global, peer.db.limits, UnitSeam.none, None, () => ())
    private val units = sweeping.searchUnits.get
    private val log = new WorkerLog
    private val clock = Clock.systemUTC()
    private val collection = new ClickHousePiecesCollection(sweeping)
    @volatile private var sweep = new ClickHousePiecesSweep(sweeping, units, budget, log.logger)
    private val other = peer.native.maintenance

    val preparation: PiecesPreparationContract.Fixture = new Publication(prepared, peer, config)

    // ---- what staging wrote is not collected -----------------------------------------------------------------------------------

    private def physical: List[(Long, Long)] = units.tables.map { table =>
      val columns = table.columns.map(c => s"`${c.name}`").mkString(", ")
      val row = peer.db.db.rows(s"SELECT count() AS n, sum(length(toJSONString(tuple($columns)))) AS bytes FROM ${table.name}").head
      row.whole("n") -> row.whole("bytes")
    }
    /** The pass, then the same payload of every search table as before it, whatever the pass answered. */
    private def keeping[A](pass: => A): A = {
      val before = physical
      val outcome = scala.util.Try(pass)
      assertEquals(physical, before, "a pass of the sweep or of the collection changed the physical staged payload")
      outcome.get
    }

    val maintenance: StorageMaintenance = new StorageMaintenance {
      def pruneCandidates: IO[Unit] = other.pruneCandidates
      def deletePurged: IO[Unit] = other.deletePurged
      def sweepUploads: IO[Unit] = other.sweepUploads
      def tune: IO[Unit] = other.tune
      def sweepStaged: IO[Unit] = other.sweepStaged
      def retire: IO[Unit] = other.retire
      def collectIndex: IO[Unit] = for {
        before <- IO.blocking(physical)
        outcome <- PiecesSweep.beforeCollection(sweep.run, collection.run(log.logger, clock)).attempt
        _ <- IO.blocking(assertEquals(physical, before, "the collector's pass changed the physical staged payload"))
        _ <- IO.fromEither(outcome)
      } yield ()
    }

    def sweepOnly: Unit = keeping(sweep.pass())
    def restartSweep(): Unit = sweep = new ClickHousePiecesSweep(sweeping, units, budget, log.logger)
    def logs: List[String] = log.lines
    def purge(id: UUID): Unit = ClickHouseSweepFixture.purge(peer.native, config, id)
    def storedRows: Option[(Int, Int)] = None
    def backlog(namespace: Namespace): CollectionBacklog =
      units.readSnapshot((_, _, pieces, heads) => (if (namespace == Namespace.Pieces) pieces else heads).collectionBacklog)
    def observeSweep[A](observe: String => Unit)(run: => A): A =
      sweeping.accountUnits.observingRetrievalMutations((namespace, operation) => if (namespace == SessionProjection.piecesNamespace) observe(operation))(run)
  }

  /** The preparation leg's fixture with the operations of fill, verification and legacy publication that this contract also uses. Every
    * other operation is the preparation leg's (and refuses where that leg does). */
  private final class Publication(prepared: PiecesPreparationContract.Fixture, peer: ClickHouseHeldProofLegFixture.Archive, config: Config)
      extends PiecesPreparationContract.Fixture {
    export prepared.{archive as _, withoutPreparation as _, fill as _, fillFrom as _, withFill as _, verifyLane as _, verifyOwners as _,
      shared as _, purgeFilled as _, *}

    @volatile private var historical = false
    @volatile private var hooks = Option.empty[PiecesFillFixture.Hooks]

    /** The publication of the store before preparation existed: the plain legacy switch, with no index install. */
    val archive: SessionArchive & SessionReads = {
      val forward = prepared.archive
      new ForwardingArchive(forward) with SessionReads {
        def readSession(reader: String, id: UUID, view: Option[ContentView], budget: ReadBudget): SessionResult = forward.readSession(reader, id, view, budget)
        def messages(reader: String, id: UUID, from: Int, limit: Int, view: Option[ContentView], budget: ReadBudget): MessagesResult =
          forward.messages(reader, id, from, limit, view, budget)
        def pageChunks(reader: String, id: UUID, from: Int, limit: Int, view: Option[ContentView], budget: ReadBudget): ChunksResult =
          forward.pageChunks(reader, id, from, limit, view, budget)
        export forward.{locateMessage, passages, passageSpans}
        def statuses(reader: String, from: Int, limit: Int, budget: ReadBudget): StatusResult = forward.statuses(reader, from, limit, budget)
        def readMessageContext(reader: String, id: UUID, view: ContentView, anchor: Span, before: Int, after: Int, budget: ReadBudget): MessageContextResult =
          forward.readMessageContext(reader, id, view, anchor, before, after, budget)
        def searchSessionMessages(reader: String, id: UUID, view: ContentView, literal: String, cursor: Option[String], limit: Int,
            budget: ReadBudget): SessionMessageSearchResult = forward.searchSessionMessages(reader, id, view, literal, cursor, limit, budget)
        override def publishProblems(claim: Claim, rows: ProblemRows): Boolean =
          if (historical) peer.native.publishProblems(claim, rows) else forward.publishProblems(claim, rows)
      }
    }

    def withoutPreparation(work: => Boolean): Boolean = {
      require(!historical)
      historical = true
      try work finally historical = false
    }
    def withFill[A](setup: PiecesFillFixture.Hooks)(work: => A): A = {
      val was = hooks
      hooks = Some(setup)
      try work finally hooks = was
    }
    def fill(session: UUID, limit: Int): PiecesFill.Outcome = fillFrom(archive, session, limit)
    def fillFrom(candidate: SessionArchive, session: UUID, limit: Int): PiecesFill.Outcome = {
      val real: PiecesFill.Lane = new ClickHousePiecesFill(peer.native, peer.units, peer.catalog, session)
      PiecesFill.run(session, hooks.fold(real)(_.lane(real)), limit)
    }
    def verifyLane(candidate: SessionArchive, settings: Config): SearchVerify.Lane = new ClickHouseSearchVerify(peer.native, peer.catalog)
    def verifyOwners: OwnerMutations = peer.native.mutations
    lazy val shared: SearchIndex =
      peer.native.manifestSearch(peer.catalog.preferred, ManifestSearchAdapter.contractDeadline, ManifestSearchAdapter.clock, _ => ())
    def purgeFilled(session: UUID): Unit = ClickHouseSweepFixture.purge(peer.native, config, session)
  }
}
