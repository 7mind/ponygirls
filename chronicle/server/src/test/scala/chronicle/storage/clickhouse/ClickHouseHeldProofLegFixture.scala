package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesPreparationContract.{Owner, ReaderFault, Step, SwitchStop, TransitionJob}
import chronicle.PiecesPreparationJournal.{Journal, Key}
import chronicle.api.*
import java.time.Clock
import java.util.UUID
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.clickhouse.{ReadView, Row, WriteView}
import ponygirls.retrieval.{RetrievalReads, RetrievalUnit}
import ponygirls.retrieval.clickhouse.ChronicleTransitionCensus

/** An actual joined Archive and held producer for each declaration, over one owned database.
  * There is no background collector. All damage is scoped to the named row of this case. */
private[clickhouse] object ClickHouseHeldProofLegFixture extends PiecesPreparationContract.Backend {
  import munit.Assertions.*
  import ChronicleKinds.{Gen, Profile, Pub, Rev, Target}
  import HeldPiecesProofContract.EvidenceDamage
  import EvidenceDamage.*

  val forms = List(SpaceForm.Piece)
  val pieceCountSealCursor = true
  private val namespaces = Vector(SessionProjection.piecesNamespace, SessionProjection.headsNamespace)

  def use(settings: Config, form: SpaceForm)(work: PiecesPreparationContract.Fixture => Unit): Unit = {
    require(forms.contains(form))
    withAlternate(settings, IndexProfileCatalog.current(settings))(work)
  }
  def withAlternate(settings: Config, catalog: IndexProfileCatalog)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    ClickHouseFixture(db => work(new Fixture(db, settings, catalog)))

  private final class Unsubmitted extends RuntimeException(null, null, false, false)

  final class Archive(val native: ClickHouseStorage, val catalog: IndexProfileCatalog, val db: ClickHouseFixture,
      legacy: () => Boolean) extends ForwardingArchive(native) with SessionReads {
    val units = native.searchUnits.get
    lazy val proof = new ClickHouseHeldPiecesProof(native, units, catalog.preferred)
    def readSession(reader: String, id: UUID, view: Option[ContentView], budget: ReadBudget): SessionResult = native.readSession(reader, id, view, budget)
    def messages(reader: String, id: UUID, from: Int, limit: Int, view: Option[ContentView], budget: ReadBudget): MessagesResult =
      native.messages(reader, id, from, limit, view, budget)
    def pageChunks(reader: String, id: UUID, from: Int, limit: Int, view: Option[ContentView], budget: ReadBudget): ChunksResult =
      native.pageChunks(reader, id, from, limit, view, budget)
    export native.{locateMessage, passages, passageSpans}
    def statuses(reader: String, from: Int, limit: Int, budget: ReadBudget): StatusResult = native.statuses(reader, from, limit, budget)
    def readMessageContext(reader: String, id: UUID, view: ContentView, anchor: Span, before: Int, after: Int, budget: ReadBudget): MessageContextResult =
      native.readMessageContext(reader, id, view, anchor, before, after, budget)
    def searchSessionMessages(reader: String, id: UUID, view: ContentView, literal: String, cursor: Option[String], limit: Int,
        budget: ReadBudget): SessionMessageSearchResult = native.searchSessionMessages(reader, id, view, literal, cursor, limit, budget)
    override def publishProblems(claim: Claim, rows: ProblemRows): Boolean =
      if (legacy()) native.publishProblems(claim, rows) else native.publishWithPieces(claim, rows)
  }

  def archive(a: SessionArchive): Archive = a match {
    case h: Archive => h
    case _ => throw new IllegalArgumentException("expected a held-proof fixture Archive")
  }

  def abort[A](a: SessionArchive, real: HeldPiecesWork.Store, id: UUID)(action: HeldPiecesWork.View => A)(supplied: => StorageFailure): Nothing = {
    require(real eq archive(a).proof.journalStore)
    val stopped = new Unsubmitted
    // The engine propagates a callback exception as-is; this particular exception can only leave
    // the callback before handoff. Do not treat a native unknown plus an unchanged read as rollback.
    var failure = Option.empty[StorageFailure]
    try real.unit[Nothing](id, true) { view =>
      action(view)
      failure = Some(supplied)
      throw stopped
    } catch { case e: Unsubmitted if e eq stopped => throw failure.get }
  }

  def ties(a: SessionArchive, generation: UUID): Vector[Option[Int]] = {
    val h = archive(a)
    val scope = h.native.reading { view =>
      // Pub key prefix is this owner, with filter on the actual generation below. The per-case
      // database contains only the historical plant for this Piece-form test.
      val scopes = view.range(Pub.page(Owner)(None, 2)).map(PubRow.value).filter(_.generation == generation)
      assertEquals(scopes.size, 1)
      scopes.head
    }
    h.native.reading(view => ClickHousePublicationPieces.read(view, h.native) { r =>
      val plan = r.plan(PublicationPieces.Target.Published(scope.source, generation))
      r.pieces(plan, 0, plan.count, PublicationPieces.Selection.Whole).map(_.value.pin.rankingOrdinal)
    })
  }

  def replaceRevisionBinding(a: SessionArchive, id: UUID, revision: Int, replacement: UUID): Unit =
    archive(a).native.writing { view =>
      val row = RevRow.value(view.get(Rev.name, Rev.key(id, revision)).get)
      view.put(RevRow.row(row.copy(binding = replacement)))
    }

  private def edit(a: Archive, kind: String, key: String)(change: (WriteView, Row) => Unit): () => Unit = {
    val before = a.native.writing { view =>
      val old = view.get(kind, key).get
      change(view, old)
      old
    }
    () => a.native.writing(_.put(before))
  }

  private def published(a: Archive, id: UUID, generation: UUID): (PublishedScope, StoredGeneration) = a.native.reading { view =>
    val pub = PubRow.value(view.get(Pub.name, PubRow.key(Owner, id)).get)
    assertEquals(pub.generation, generation)
    pub -> GenRow.value(view.get(Gen.name, Gen.key(id, generation)).get)
  }

  private def sql(s: String): String = "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'"
  private def stagePrefix(source: UUID, stage: String, owner: String = Owner): String =
    s"namespace=${sql(owner)} AND source=${sql(source.toString)} AND stage=${sql(stage)}"
  private def slot(source: UUID, stage: String, ordinal: Long, owner: String = Owner): String =
    s"${stagePrefix(source, stage, owner)} AND ordinal=$ordinal"

  def damage(a: SessionArchive, id: UUID, generation: UUID, piece: UUID, damage: EvidenceDamage): () => Unit = {
    val h = archive(a)
    damage match {
      case MissingDisabledTarget => edit(h, Target.name, Target.key(Owner))((view, row) => view.delete(row.kind, row.key))
      case MissingProfile | WrongDescriptor =>
        val (_, g) = published(h, id, generation)
        edit(h, Profile.name, Profile.key(g.profile)) { (view, row) =>
          if (damage == MissingProfile) view.delete(row.kind, row.key)
          else view.put(ProfileRow.row(ProfileRow.checked(row).copy(descriptor = io.circe.Json.arr())))
        }
      case _ =>
        val (pub, g) = published(h, id, generation)
        val width = h.native.reading(view => SpaceRow.checked(view.get(ChronicleKinds.Space.name,
          ChronicleKinds.Space.key(ProfileRow.checked(view.get(Profile.name, Profile.key(g.profile)).get).space)).get).dimensions)
        val db = h.db.db
        val pieces = ChronicleTables.Pieces.name
        val named = pub.runs.flatMap { run =>
          // Physical reads use the full owner/source/stage prefix; both stored slots and granules count.
          db.rows(s"SELECT ordinal FROM $pieces WHERE ${stagePrefix(id, run.stage)} AND ordinal>=${run.lo} AND ordinal<${run.hi} " +
            s"AND JSONExtractString(value,'id')=${sql(piece.toString)}").map(r => run -> r.whole("ordinal"))
        }
        assertEquals(named.size, 1)
        val (run, ordinal) = named.head
        val lexical = slot(id, run.stage, ordinal)
        def words() = db.rows(s"SELECT value,words,cost,link FROM $pieces WHERE $lexical")
          .map(r => Vector("value", "words", "cost", "link").map(r.text))
        val beforeWords = words()
        assertEquals(beforeWords.size, 1)
        val isPosting = damage == MissingPosting
        val table = if (isPosting) pieces else ChronicleTables.vectors(width).name
        val oldSlot = if (isPosting) lexical else slot(id, run.vectors, ordinal)
        val replacement = damage match {
          case WrongVectorProvenance =>
            // Stage is the native reference, not a separately editable column. Move the vector
            // to a different stage, leaving the acknowledged reference and lexical evidence alone.
            val foreign = run.vectors.dropRight(36) + UUID.randomUUID().toString
            assert(ClickHouseTransferSources.stageName(foreign))
            Some(s"${sql(foreign)} AS stage" -> slot(id, foreign, ordinal))
          case ForeignVectorOwner =>
            val foreign = "another-owner"
            Some(s"${sql(foreign)} AS namespace" -> slot(id, run.vectors, ordinal, foreign))
          case _ => None
        }
        val saved = "held_damage_before"
        def count(on: String, predicate: String): Long = db.rows(s"SELECT count() AS n FROM $on WHERE $predicate").head.whole("n")
        def delete(predicate: String): Unit = db.command(s"ALTER TABLE $table DELETE WHERE $predicate SETTINGS mutations_sync=2")
        // A posting shares the native body row. Deleting the posting deletes that one physical row;
        // stripping its words would leave a physical posting that can still join the legacy search.
        assertEquals(count(table, oldSlot), 1L)
        def bits(where: String): Vector[Vector[Long]] = db.rows(s"SELECT arrayMap(x -> reinterpretAsUInt32(x),embedding) AS bits FROM $table WHERE $where")
          .map(_.wholes("bits"))
        val beforeBits = if (isPosting) Vector.empty else bits(oldSlot)
        db.command(s"CREATE TABLE $saved ENGINE = Memory AS SELECT * FROM $table WHERE $oldSlot")
        assertEquals(count(saved, oldSlot), 1L)
        delete(oldSlot)
        assertEquals(count(table, oldSlot), 0L)
        replacement.foreach { (rewrite, where) =>
          assertEquals(count(table, where), 0L)
          db.command(s"INSERT INTO $table SELECT * REPLACE($rewrite) FROM $saved SETTINGS insert_deduplicate=0")
          assertEquals(bits(where), beforeBits)
        }
        if (!isPosting) assertEquals(words(), beforeWords)
        () => {
          replacement.foreach { (_, where) => delete(where) }
          db.command(s"INSERT INTO $table SELECT * FROM $saved SETTINGS insert_deduplicate=0")
          assertEquals(count(table, oldSlot), 1L)
          assertEquals(words(), beforeWords)
          if (!isPosting) assertEquals(bits(oldSlot), beforeBits)
          db.command(s"DROP TABLE $saved")
        }
    }
  }

  private final class Fixture(db: ClickHouseFixture, config: Config, catalog: IndexProfileCatalog) extends PiecesPreparationContract.Fixture {
    private val engine = db.engine()
    private val clock = Clock.systemUTC()
    private var historical = false
    private def attach(settings: Config, profiles: IndexProfileCatalog): Archive = {
      val store = ClickHouseStorage.withHeadWrites(engine, settings, profiles, global, db.limits, UnitSeam.none, None, () => ())
      new Archive(store, profiles, db, () => historical)
    }
    private def start(settings: Config, profiles: IndexProfileCatalog): Archive = {
      val h = attach(settings, profiles)
      h.native.start(ArchiveDeclaration.of(settings, profiles), _ => ())
      h.native.writing(h.units.initialize)
      h
    }
    val archive: Archive = start(config, catalog)
    private val peer = attach(config, catalog)
    def competing: SessionArchive = peer
    private def auth(h: Archive, settings: Config): Auth =
      Auth.over(h.native.accounts, h.native.mutations, settings, new JobBudget(JobLimits.production, clock), clock)
    def transitionAuth: Auth = auth(peer, config)
    def startTransitionProfile(settings: Config): (SessionArchive, Auth) = {
      val h = start(settings, IndexProfileCatalog.current(settings))
      h -> auth(h, settings)
    }

    def withoutPreparation(work: => Boolean): Boolean = {
      require(!historical)
      historical = true
      try work finally historical = false
    }
    def read[A](work: PublicationPieces => A): A = peer.native.reading(view => ClickHousePublicationPieces.read(view, peer.native)(work))
    def readIndex[A](work: (RetrievalReads, RetrievalReads) => A): A = peer.units.readSnapshot((_, _, pieces, heads) => work(pieces, heads))
    def joined[A](work: (Journal, RetrievalUnit) => A): A = peer.units.writeJoined { (view, _, pieces, _) =>
      work(ClickHousePiecesJournal.write(view), pieces)
    }
    def readTransition[A](work: (Journal, RetrievalReads, RetrievalReads, AnyRef) => A): A =
      peer.units.readSnapshot { (view, _, pieces, heads) =>
        val reading = ClickHousePiecesJournal.read(view)
        val journal = new Journal {
          export reading.{history, latest}
          def openCount(key: Key): Int = outsideProof
          def replacement(key: Key, fill: Boolean, version: String, life: ponygirls.retrieval.Incarnation): Option[PiecesPreparationJournal.Attempt] = outsideProof
          def record(attempt: PiecesPreparationJournal.Attempt, replaced: Option[PiecesPreparationJournal.Attempt]): Unit = outsideProof
          def switched(attempt: PiecesPreparationJournal.Attempt, receipt: PiecesPreparationJournal.Receipt): Unit = outsideProof
        }
        work(journal, pieces, heads, ChronicleTransitionCensus.read(view, namespaces))
      }
    def verifyWrite[A](work: (RetrievalUnit, RetrievalUnit) => A): A = peer.units.write((_, pieces, heads) => work(pieces, heads))
    def heldIndex[A](work: RetrievalUnit => A): A = verifyWrite((pieces, _) => work(pieces))
    def fill(session: UUID, limit: Int): PiecesFill.Outcome = fillFrom(archive, session, limit)
    def fillFrom(a: SessionArchive, session: UUID, limit: Int): PiecesFill.Outcome = {
      val h = ClickHouseHeldProofLegFixture.archive(a)
      PiecesFill.run(session, new ClickHousePiecesFill(h.native, h.units, h.catalog, session), limit)
    }
    def purgeFilled(id: UUID): Unit = ClickHouseSweepFixture.purge(peer.native, config, id)
    def indexing(on: Boolean): Unit = peer.native.accounts.write { unit =>
      val _ = unit.accounts.indexing(IndexingService.Chronicle, config.indexingPolicy)
        .setChoice(Owner, if (on) IndexingChoice.Enable else IndexingChoice.Disable)
    }
    def retarget(profile: String, epoch: Long): Unit = peer.native.writing(_.put(TargetRow.row(Owner -> OwnerTarget(profile, epoch))))

    private def stored(view: ReadView, id: UUID): StoredJob = {
      val kind = JobRows.kind
      JobRows.value(kind, view.get(kind.name, kind.key(id)).get.body)
    }
    def transitionJob(id: UUID): TransitionJob = peer.native.reading { view =>
      val j = stored(view, id)
      TransitionJob(j.state, j.run, j.fence, j.indexingEpoch, j.until.map(ClickHouseJobTimes.instant))
    }
    def job(id: UUID): JobState = transitionJob(id).state
    def verdict(id: UUID): Option[String] = peer.native.reading(stored(_, id).error)
    def staged(claim: Claim): UUID = peer.native.reading(view => view.get(ChronicleKinds.SGen.name,
      SGenRow.key(claim.jobId, claim.runId)).map(SGenRow.value).get.generation)

    def addFillTail(key: Key): Unit = {
      val (pub, g) = published(archive, key.session, key.candidate)
      val table = ChronicleTables.Pieces.name
      val last = pub.runs.last
      val extra = slot(key.session, last.stage, g.pieces.toLong)
      def found = db.db.rows(s"SELECT ordinal FROM $table WHERE $extra").map(_.whole("ordinal"))
      assertEquals(found, Vector.empty)
      db.db.command(s"INSERT INTO $table SELECT * REPLACE(toUInt32(${g.pieces}) AS ordinal) " +
        s"FROM (SELECT * FROM $table WHERE ${slot(key.session, last.stage, last.hi - 1)}) SETTINGS insert_deduplicate=0")
      assertEquals(found, Vector(g.pieces.toLong))
    }

    private def outsideProof: Nothing = throw new UnsupportedOperationException("not a held-proof fixture operation")
    def legacy(id: UUID, text: String): List[(ContentView, UUID)] = outsideProof
    def removedTagsPage(work: => Boolean): Boolean = outsideProof
    def traceCarry(trace: PiecesCarryFixture.Trace)(work: => Boolean): Boolean = outsideProof
    def interrupted(step: Step, nth: Int)(work: => Boolean): Boolean = outsideProof
    def afterCommit(action: () => Unit)(work: => Boolean): Boolean = outsideProof
    def withoutIndexInstall(work: => Boolean): Boolean = outsideProof
    def withFill[A](setup: PiecesFillFixture.Hooks)(work: => A): A = outsideProof
    def verifyLane(candidate: SessionArchive, settings: Config): SearchVerify.Lane = outsideProof
    def verifyOwners: OwnerMutations = outsideProof
    def shared: SearchIndex = outsideProof
    def retireFilled(generation: UUID): Unit = outsideProof
    def overlapFillOrigins(origin: Key, current: Key): Unit = outsideProof
    def attemptsUsed(job: UUID): Int = outsideProof
    def catchInsideSwitch(continued: () => Unit)(work: => Boolean): Boolean = outsideProof
    def atSwitch(stop: SwitchStop)(action: () => Unit)(work: => Boolean): Boolean = outsideProof
    def limitCount(limit: Int)(work: => Boolean): Boolean = outsideProof
    def refuseSingleton(work: => Boolean): Boolean = outsideProof
    def reindex: OwnerReindex = outsideProof
    def retirements: Int = outsideProof
    def expireAtCompletion(claim: Claim)(work: => Boolean): Boolean = outsideProof
    def readWithFault(fault: ReaderFault)(work: => Boolean): Boolean = outsideProof
    def byteCeiling: Boolean = outsideProof
    def overlapping[A](current: Claim)(work: => A): A = outsideProof
    def expire(claim: Claim): Unit = outsideProof
    def sweep(claim: Claim): Unit = outsideProof
    def abandoned(key: Key): Boolean = outsideProof
    def observeTransitionWrites[A](observe: (String, String) => Unit)(work: => A): A = outsideProof
    def positionTransitionHold(claim: Claim, pastEnd: Boolean): Unit = outsideProof
    def loseTransitionRecord[A](provider: Boolean)(work: SessionArchive => A): A = outsideProof
  }
}
