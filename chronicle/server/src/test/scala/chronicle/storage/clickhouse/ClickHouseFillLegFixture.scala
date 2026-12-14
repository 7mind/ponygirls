package chronicle.storage.clickhouse

import chronicle.*
import chronicle.PiecesPreparationContract.ReaderFault
import chronicle.PiecesPreparationJournal.Key
import chronicle.api.ContentView
import java.util.UUID
import ponygirls.clickhouse.ReadView
import ponygirls.retrieval.{ManifestVectorForm, RetrievalUnit}

/** The neutral published-fill contract over the actual joined Archive and held producer of
  * [[ClickHouseHeldProofLegFixture]], one owned database for each case. The decoration adds only what the fill needs:
  * the real [[ClickHousePiecesFill]] with its injections, the real preparation and switch with their traces, and
  * plants in the store's own stored form that are read back before a fill is called. */
private[clickhouse] object ClickHouseFillLegFixture extends PiecesPreparationContract.Backend {
  import ClickHouseHeldProofLegFixture.Archive

  val forms = List(SpaceForm.Piece)
  val pieceCountSealCursor: Boolean = ClickHouseHeldProofLegFixture.pieceCountSealCursor

  def use(config: Config, form: SpaceForm)(work: PiecesPreparationContract.Fixture => Unit): Unit = {
    require(forms.contains(form))
    ClickHouseHeldProofLegFixture.use(config, form)(inner => work(new FillCase(inner, config)))
  }
  def withAlternate(config: Config, catalog: IndexProfileCatalog)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    ClickHouseHeldProofLegFixture.withAlternate(config, catalog)(inner => work(new FillCase(inner, config)))

  private final class FillCase(inner: PiecesPreparationContract.Fixture, config: Config) extends PiecesPreparationContract.Fixture {
    import ChronicleKinds.{Gen, LSeg, LVer, Pub, Src}

    export inner.{archive as _, read as _, heldIndex as _, fill as _, fillFrom as _, withFill as _, abortFillBeforeSubmit as _,
      legacy as _, traceCarry as _, withoutIndexInstall as _, verifyLane as _, shared as _, retireFilled as _,
      overlapFillOrigins as _, addFillTail as _, attemptsUsed as _, limitCount as _, readWithFault as _, *}

    private val base: Archive = ClickHouseHeldProofLegFixture.archive(inner.archive)
    private val peer: Archive = ClickHouseHeldProofLegFixture.archive(inner.competing)
    private val native = base.native

    private def underlying(a: SessionArchive): Archive = a match {
      case p: Publishing => p.base
      case other => ClickHouseHeldProofLegFixture.archive(other)
    }

    // Preparation and the ordinary switch run on the storage's own lane. Only a case that needs a trace, a count limit
    // or a seal that is never installed assembles that same lane by hand, as the purge leg does.
    @volatile private var carry = Option.empty[PiecesCarryFixture.Trace]
    @volatile private var countLimit = RetrievalUnit.MaxManifestPieces
    @volatile private var skipInstall = false

    private final class Publishing(val base: Archive) extends ForwardingArchive(base) with SessionReads {
      export base.{readSession, messages, pageChunks, locateMessage, passages, passageSpans, statuses, readMessageContext, searchSessionMessages}

      override def publishProblems(claim: Claim, rows: ProblemRows): Boolean = {
        val store = base.native
        val units = base.units
        def prepare = new ClickHousePiecesPreparation(store, units, base.catalog, lane => carry.fold(lane)(_.lane(lane)))
        if (skipInstall)
          // The preparation-only build: the seal commits, the ordinary switch publishes, nothing installs it.
          store.publishContinuing(claim, rows) { (staged, finish) =>
            staged.foreach { s => prepare.prepare(claim, s, countLimit); () }
            finish(Publication.Ordinary)
          }
        else if (carry.nonEmpty || countLimit != RetrievalUnit.MaxManifestPieces)
          new ClickHousePiecesSwitch(store, units).publish(claim, rows)(staged => prepare.prepare(claim, staged, countLimit))
        else base.publishProblems(claim, rows)
      }
    }
    val archive: SessionArchive & SessionReads = new Publishing(base)

    def traceCarry(trace: PiecesCarryFixture.Trace)(work: => Boolean): Boolean = {
      carry = Some(trace)
      try work finally carry = None
    }
    def limitCount(limit: Int)(work: => Boolean): Boolean = {
      countLimit = limit
      try work finally countLimit = RetrievalUnit.MaxManifestPieces
    }
    def withoutIndexInstall(work: => Boolean): Boolean = {
      skipInstall = true
      try work finally skipInstall = false
    }

    // The inherited-view case reads both sides of the comparison under heldIndex: nested reads borrow the view of the
    // writer already open, never a second engine unit.
    private val held = new ThreadLocal[ReadView]
    def heldIndex[A](work: RetrievalUnit => A): A = peer.units.writeJoined { (view, _, pieces, _) =>
      held.set(view)
      try work(pieces) finally held.remove()
    }
    def read[A](work: PublicationPieces => A): A = Option(held.get()) match {
      case Some(view) => ClickHousePublicationPieces.read(view, peer.native)(work)
      case None => inner.read(work)
    }

    def legacy(id: UUID, text: String): List[(ContentView, UUID)] = PiecesPreparationContract.searchLegacy(peer.native, id, text)
    lazy val shared: SearchIndex = peer.native.manifestSearch(peer.catalog.preferred, ManifestSearchAdapter.contractDeadline, ManifestSearchAdapter.clock, _ => ())
    def verifyLane(candidate: SessionArchive, settings: Config): SearchVerify.Lane = {
      val deployment = underlying(candidate)
      new ClickHouseSearchVerify(deployment.native, deployment.catalog)
    }
    def attemptsUsed(job: UUID): Int = peer.native.reading { view =>
      val kind = JobRows.kind
      JobRows.value(kind, view.get(kind.name, kind.key(job)).get.body).attempts
    }
    // The stored retirement the ordinary store marks a replaced generation with.
    def retireFilled(generation: UUID): Unit = new ClickHouseStore(config, peer.native, () => peer.native).retire(generation)

    // Hooks span several native units. The overlap case publishes its setup before the first read of the second fill.
    @volatile private var hooks = Option.empty[PiecesFillFixture.Hooks]
    @volatile private var aborting = Option.empty[StorageFailure]
    @volatile private var damage = Option.empty[ReaderFault]
    def withFill[A](setup: PiecesFillFixture.Hooks)(work: => A): A = {
      val was = hooks
      hooks = Some(setup)
      try work finally hooks = was
    }
    def readWithFault(fault: ReaderFault)(work: => Boolean): Boolean = {
      val was = damage
      damage = Some(fault)
      try work finally damage = was
    }
    override def abortFillBeforeSubmit[A](setup: PiecesFillFixture.Hooks, failure: StorageFailure)(work: => A): A = {
      val was = aborting
      aborting = Some(failure)
      try withFill(setup)(work) finally aborting = was
    }
    def fill(session: UUID, limit: Int): PiecesFill.Outcome = fillFrom(archive, session, limit)
    def fillFrom(candidate: SessionArchive, session: UUID, limit: Int): PiecesFill.Outcome = {
      val target = underlying(candidate)
      val real = new ClickHousePiecesFill(target.native, target.units, target.catalog, session)
      val armed = aborting.fold[PiecesFill.Lane](real)(new Unsubmitted(real, target, session, _))
      val instrumented = hooks.fold(armed)(_.lane(armed))
      val lane = damage.fold(instrumented)(fault => new PiecesFill.Lane {
        def read[A](work: PiecesFill.Entrance => A): A = instrumented.read(s => work(s.copy(reader = damaged(s.reader, fault))))
        def unit[A](work: PiecesFill.Scope => A): A = instrumented.unit(s => work(s.copy(pieces = s.pieces.copy(reader = damaged(s.pieces.reader, fault)))))
        def finish[A](work: PiecesFill.Scope => A): A = instrumented.finish(work)
        def observe(key: Key, attempt: Int): PiecesFill.Observed = instrumented.observe(key, attempt)
      })
      PiecesFill.run(session, lane, limit)
    }

    /** The real lane up to the end of its finish: the callback runs to its last line, so the installation and the receipt
      * are in the writer's overlay (read back there), and then leaves with the supplied failure before the engine has a
      * block to submit. What the engine does with a callback that threw is its own: its unit commits nothing. The fixture
      * answers nothing and observes nothing; the neutral protocol and the lane's own observation recover. */
    private final class Unsubmitted(real: ClickHousePiecesFill, target: Archive, session: UUID, failure: StorageFailure) extends PiecesFill.Lane {
      def read[A](work: PiecesFill.Entrance => A): A = real.read(work)
      def unit[A](work: PiecesFill.Scope => A): A = real.unit(work)
      def observe(key: Key, attempt: Int): PiecesFill.Observed = real.observe(key, attempt)
      private def commits: Long = target.db.db.rows("SELECT count() AS n FROM control WHERE kind = 'commit'").head.whole("n")
      def finish[A](work: PiecesFill.Scope => A): A = {
        val before = commits
        var reached = false
        try real.finish[A] { scope =>
          work(scope)
          val publication = scope.publication.getOrElse(throw new AssertionError("the finish ran without a publication"))
          val attempt = scope.pieces.journal.history(Key(session, publication.generation)).lastOption
          val head = PiecesSwitch.point(scope.pieces.index, session.toString).head
          if (!attempt.exists(a => head.exists(h => a.receipt.contains(PiecesPreparationJournal.Receipt.Installed(h.pin)))))
            throw new AssertionError("the finish's installation and receipt are not both in its overlay")
          reached = true
          throw failure
        } catch {
          case thrown: StorageFailure if thrown eq failure =>
            if (!reached) throw new AssertionError("the failure left before the finish reached its end")
            if (commits != before) throw new AssertionError("a block was submitted by the aborted finish")
            throw thrown
        }
      }
    }

    private def damaged(reader: PublicationPieces, fault: ReaderFault): PublicationPieces = new PublicationPieces {
      import PublicationPieces.*
      def plan(target: Target): Plan = {
        val real = reader.plan(target)
        if (fault == ReaderFault.OverCount) real.copy(count = RetrievalUnit.MaxManifestPieces + 1) else real
      }
      def recheck(plan: Plan): Unit = reader.recheck(plan)
      def vectorForm(plan: Plan): ManifestVectorForm = reader.vectorForm(plan)
      override def fillSegments(plan: Plan, after: Option[Long], limit: Int): Option[Vector[FillSegment]] = reader.fillSegments(plan, after, limit)
      def tags(plan: Plan, after: Option[String], limit: Int): TagPage = reader.tags(plan, after, limit)
      def facts(plan: Plan): Facts = reader.facts(plan)
      def pieces(plan: Plan, first: Int, limit: Int, selection: Selection): Vector[Piece] = reader.pieces(plan, first, limit, selection).map { p =>
        fault match {
          case ReaderFault.Absent => p.copy(vector = VectorBits.Absent)
          case ReaderFault.NonFinite => p.copy(vector = VectorBits.Piece(Vector(java.lang.Float.floatToRawIntBits(Float.NaN), 0, 0)))
          case ReaderFault.Oversized => p.copy(value = p.value.copy(chunk = p.value.chunk.copy(text = PiecesPreparationContract.WidePiece)))
          case ReaderFault.OverCount => throw new AssertionError("piece read after count refusal")
        }
      }
    }

    // The held producer plants one physical surplus slot in the last stage and reads the row back. A reader reaches a stage
    // row only through the directory (a batch states the points it holds), so a row outside every batch is no member of the
    // publication. The fill's tail is a slot that the DIRECTORY claims beyond the count: the last batch's range and its row
    // count grow by that slot, and both are read back.
    def addFillTail(key: Key): Unit = {
      inner.addFillTail(key)
      val gen = native.reading(view => GenRow.value(view.get(Gen.name, GenRow.key(key.session, key.candidate)).get))
      def batches: Vector[StoredBatch] = native.reading { view =>
        view.range(ChronicleKinds.Batch.page(gen.lineage, GenerationRows.Kind.Piece.sql)(None, 64)).map(BatchRow.value)
      }
      val last = batches.filter(_.hi == (0, gen.pieces.toLong))
      require(last.size == 1, s"expected one batch that ends at the count: $last")
      native.writing(_.put(BatchRow.row(last.head.copy(hi = (0, gen.pieces + 1L), rows = last.head.rows + 1))))
      require(batches.exists(b => b.n == last.head.n && b.origin == last.head.origin && b.hi == (0, gen.pieces + 1L) && b.rows == last.head.rows + 1),
        "the directory does not claim the surplus slot")
    }


    // Two origins at slot zero. The segments of one lineage are keyed by (version it starts at, first point): at version 0
    // there is room for only one that holds slot zero. So the current root becomes the lineage's version 1, beside the
    // version that holds slot zero for its own origin, and a segment of the earlier publication's origin starts at version 1
    // with the same first slot. The pointer, the version row and the scope row follow, so that the readers reach the segments.
    def overlapFillOrigins(origin: Key, current: Key): Unit = {
      def segments(lineage: UUID): Vector[Segment] = native.reading { view =>
        view.range(LSeg.page(lineage, GenerationRows.Kind.Piece.sql)(None, 16)).map(LSegRow.value)
      }
      val lineage = native.reading(view => GenRow.value(view.get(Gen.name, GenRow.key(current.session, current.candidate)).get)).lineage
      val before = segments(lineage)
      require(before.size == 1 && before.head.origin == current.candidate && before.head.since == 0 && before.head.lo == (0, 0L) && before.head.hi == Points.Open,
        s"unexpected current segments: $before")
      native.writing { view =>
        val gen = GenRow.value(view.get(Gen.name, GenRow.key(current.session, current.candidate)).get)
        require(gen.version.contains(0) && gen.lineage == lineage && gen.parent.isEmpty)
        val next = gen.copy(version = Some(1))
        val source = SrcRow.value(view.get(Src.name, Src.key(current.session)).get)
        require(source.published.contains(gen.pointer))
        val scope = PubRow.value(view.get(Pub.name, PubRow.key(source.owner, current.session)).get)
        require(scope.generation == gen.id && scope.version == 0)
        view.put(GenRow.row(next))
        view.put(LVerRow.row(StoredVersion(lineage, 1, gen.id, gen.publishingRun, gen.publishingJob)))
        view.put(SrcRow.row(source.copy(published = Some(next.pointer))))
        view.put(PubRow.row(scope.copy(version = 1)))
        view.put(LSegRow.row(Segment(lineage, GenerationRows.Kind.Piece, 1, (0, 0L), (0, 1L), origin.candidate, Segment.Open)))
      }
      // Read back by a separate unit: the two origins both hold slot zero of the one version the pointer names.
      val after = segments(lineage)
      val written = native.reading { view =>
        val gen = GenRow.value(view.get(Gen.name, GenRow.key(current.session, current.candidate)).get)
        val source = SrcRow.value(view.get(Src.name, Src.key(current.session)).get)
        val version = StoredVersion(lineage, 1, gen.id, gen.publishingRun, gen.publishingJob)
        (gen.version, source.published.map(_.version), view.get(LVer.name, LVer.key(lineage, 1)).map(LVerRow.value).contains(version))
      }
      require(written == (Some(1), Some(1), true), s"the pointer and version rows disagree: $written")
      val holding = after.filter(s => s.since <= 1 && s.until > 1 && s.lo == (0, 0L))
      require(holding.map(_.origin).toSet == Set(current.candidate, origin.candidate) && holding.size == 2, s"two origins do not hold slot zero: $after")
    }
  }
}
