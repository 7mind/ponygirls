package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID
import ponygirls.mongodb.{Doc, ReadUnit}
import ponygirls.retrieval.{ManifestVectorForm, RetrievalUnit}

/** The neutral fill contract uses the ordinary publication fixture, with native arrangements specific to fill. */
private[chronicle] object MongoFillContractFixture extends PiecesPreparationContract.Backend {
  import PiecesPreparationContract.*
  import PiecesPreparationJournal.Key

  val forms = List(SpaceForm.Piece)
  val pieceCountSealCursor = false

  def use(config: Config, form: SpaceForm)(work: Fixture => Unit): Unit = {
    require(forms.contains(form))
    withAlternate(config, IndexProfileCatalog.current(config))(work)
  }
  def withAlternate(config: Config, catalog: IndexProfileCatalog)(work: Fixture => Unit): Unit =
    MongoFixture(db => work(new FillCase(new MongoPiecesFixture.Case(db, config, catalog), catalog)))

  private final class FillCase(base: MongoPiecesFixture.Case, catalog: IndexProfileCatalog) extends Fixture {
    export base.{fill as _, fillFrom as _, withFill as _, readWithFault as _, addFillTail as _, overlapFillOrigins as _,
      verifyJoined as _, verifyPlantHead as _, verifyDescriptionRequest as _, startTransitionProfile as _, heldIndex as _, read as _, *}
    override def verifyJoined[A](work: (PiecesPreparationJournal.Journal, RetrievalUnit) => A): A = base.verifyJoined(work)
    override def verifyPlantHead(heads: RetrievalUnit, owner: String, id: UUID, revision: Int, request: chronicle.api.IngestRequest): Unit =
      base.verifyPlantHead(heads, owner, id, revision, request)
    override def verifyDescriptionRequest(attempt: PiecesPreparationJournal.Attempt): String = base.verifyDescriptionRequest(attempt)

    // The inherited-view case reads both sides of the comparison under heldIndex. Borrow the product reader
    // from that same native unit rather than opening a nested snapshot, which MongoDB's runtime refuses.
    private val heldUnit = new ThreadLocal[ReadUnit]
    def heldIndex[A](work: RetrievalUnit => A): A = archive.writing { unit =>
      archive.searchUnits.get.jointOn(unit, MongoSearchUnits.Switches(pieces = 1, heads = 0)) { (_, pieces, _) =>
        heldUnit.set(unit)
        try work(pieces) finally heldUnit.remove()
      }
    }
    def read[A](work: PublicationPieces => A): A = Option(heldUnit.get()) match {
      case Some(unit) => work(archive.joinedPublication.get._1.reader(unit))
      case None => base.read(work)
    }

    private val catalogs = scala.collection.mutable.Map[SessionArchive, IndexProfileCatalog](archive -> catalog)
    def startTransitionProfile(next: Config): (SessionArchive, Auth) = {
      val result = base.startTransitionProfile(next)
      catalogs.update(result._1, IndexProfileCatalog.current(next))
      result
    }

    // Hooks span multiple native units. Worker submission in the overlap case publishes the setup before its first read.
    @volatile private var hooks = Option.empty[PiecesFillFixture.Hooks]
    private var damage = Option.empty[ReaderFault]
    def withFill[A](setup: PiecesFillFixture.Hooks)(work: => A): A = {
      val was = hooks
      hooks = Some(setup)
      try work finally hooks = was
    }
    def readWithFault(fault: ReaderFault)(work: => Boolean): Boolean = {
      val was = damage
      damage = Some(fault)
      try base.readWithFault(fault)(work) finally damage = was
    }
    def fill(session: UUID, limit: Int): PiecesFill.Outcome = fillFrom(archive, session, limit)
    def fillFrom(candidate: SessionArchive, session: UUID, limit: Int): PiecesFill.Outcome = {
      val real = new MongoPiecesFill(candidate.asInstanceOf[MongoStorage], catalogs(candidate), session)
      val instrumented = hooks.fold[PiecesFill.Lane](real)(_.lane(real))
      val lane = damage.fold(instrumented)(fault => new PiecesFill.Lane {
        def read[A](work: PiecesFill.Entrance => A): A = instrumented.read(s => work(s.copy(reader = damaged(s.reader, fault))))
        def unit[A](work: PiecesFill.Scope => A): A = instrumented.unit(s => work(s.copy(pieces = s.pieces.copy(reader = damaged(s.pieces.reader, fault)))))
        def finish[A](work: PiecesFill.Scope => A): A = instrumented.finish(work)
        def observe(key: Key, attempt: Int): PiecesFill.Observed = instrumented.observe(key, attempt)
      })
      PiecesFill.run(session, lane, limit)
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
          case ReaderFault.Oversized => p.copy(value = p.value.copy(chunk = p.value.chunk.copy(text = WidePiece)))
          case ReaderFault.OverCount => throw new AssertionError("piece read after count refusal")
        }
      }
    }

    def addFillTail(key: Key): Unit = archive.writing { unit =>
      val gen = Generations.get(unit, key.candidate).get
      val origin = gen.holds.piece.last.origin
      val rows = PieceDocs.collection.in(unit)
      val extra = rows.get(PieceDocs.key(origin, gen.pieces - 1)).get.clone()
      extra.put("_id", Doc.text(PieceDocs.key(origin, gen.pieces)))
      unit.admit(1, PieceDocs.collection.entries.toLong)
      rows.insert(extra)
    }
    def overlapFillOrigins(origin: Key, current: Key): Unit = archive.writing { unit =>
      val gen = Generations.get(unit, current.candidate).get
      val overlap = Run(origin.candidate, Points.First, (0, 1L))
      unit.admit(1, GenerationDocs.collection.entries.toLong)
      GenerationDocs.publish(unit, gen.id, gen.version.get, gen.holds.copy(piece = overlap +: gen.holds.piece))
    }
  }
}
