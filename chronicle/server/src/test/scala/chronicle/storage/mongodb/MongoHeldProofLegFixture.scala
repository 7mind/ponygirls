package chronicle.storage.mongodb

import chronicle.*
import chronicle.PiecesPreparationContract.Fixture as PublicationFixture
import chronicle.PiecesPreparationJournal.{Attempt, Journal, Key}
import chronicle.api.*
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoStore, ReadUnit, ServerSuite, Stored}
import ponygirls.retrieval.RetrievalUnit
import scala.util.Using

/** Owns a Mongo database, a legacy publication writer with the base fixture's preparation seam,
  * and independent joined handles that retain their own startup occurrences. No background work. */
private[mongodb] object MongoHeldProofLegFixture extends PiecesPreparationContract.Backend {
  import HeldPiecesProofContract.EvidenceDamage
  import EvidenceDamage.*
  import munit.Assertions.*

  val forms = List(SpaceForm.Piece)
  val pieceCountSealCursor = MongoPiecesFixture.pieceCountSealCursor

  def use(settings: Config, form: SpaceForm)(work: PublicationFixture => Unit): Unit = {
    require(forms.contains(form))
    withAlternate(settings, IndexProfileCatalog.current(settings))(work)
  }
  def withAlternate(settings: Config, catalog: IndexProfileCatalog)(work: PublicationFixture => Unit): Unit =
    owned(settings, catalog)(work)

  def owned[A](settings: Config, catalog: IndexProfileCatalog)(work: Fixture => A): A = MongoFixture { db =>
    Using.Manager { manager =>
      val fixture = new Fixture(db, manager, settings, catalog)
      try work(fixture) finally fixture.undoDamage()
    }.get
  }

  final class Deployment(val storage: MongoStorage, val settings: Config, val catalog: IndexProfileCatalog,
      val resolution: MongoSearchStartup.Resolved, private[mongodb] val physical: MongoStore,
      private[MongoHeldProofLegFixture] val onClose: (() => Unit) => Unit)
      extends ForwardingArchive(storage) with SessionReads {
    lazy val proof = new MongoHeldPiecesProof(storage, catalog, resolution)
    lazy val restore = new MongoHeldRestorePreparation(storage, catalog, resolution)
    lazy val switch = new MongoHeldRestoreSwitch(storage, catalog, resolution)
    def auth: Auth = Auth.over(storage.accounts, storage.mutations, settings,
      new JobBudget(JobLimits.production, storage.accountClock), storage.accountClock)

    def readSession(reader: String, id: UUID, view: Option[ContentView], budget: ReadBudget): SessionResult =
      storage.readSession(reader, id, view, budget)
    def messages(reader: String, id: UUID, from: Int, limit: Int, view: Option[ContentView], budget: ReadBudget): MessagesResult =
      storage.messages(reader, id, from, limit, view, budget)
    def pageChunks(reader: String, id: UUID, from: Int, limit: Int, view: Option[ContentView], budget: ReadBudget): ChunksResult =
      storage.pageChunks(reader, id, from, limit, view, budget)
    def statuses(reader: String, from: Int, limit: Int, budget: ReadBudget): StatusResult = storage.statuses(reader, from, limit, budget)
    def readMessageContext(reader: String, id: UUID, view: ContentView, anchor: chronicle.api.Span, before: Int, after: Int,
        budget: ReadBudget): MessageContextResult = storage.readMessageContext(reader, id, view, anchor, before, after, budget)
    def searchSessionMessages(reader: String, id: UUID, view: ContentView, literal: String, cursor: Option[String], limit: Int,
        budget: ReadBudget): SessionMessageSearchResult = storage.searchSessionMessages(reader, id, view, literal, cursor, limit, budget)
    export storage.{locateMessage, passages, passageSpans}
  }

  def deployment(a: SessionArchive): Deployment = a match {
    case h: Deployment => h
    case _ => throw new IllegalArgumentException("expected a joined MongoDB fixture Archive")
  }

  final class Fixture private[MongoHeldProofLegFixture] (db: MongoFixture, manager: Using.Manager,
      settings: Config, catalog: IndexProfileCatalog) extends PublicationFixture {
    private val base = new MongoPiecesFixture.Case(db, settings, catalog)
    private val physical = db.store()
    private var cleanup = List.empty[() => Unit]
    private def onClose(undo: () => Unit): Unit = { cleanup = undo :: cleanup }

    /** `exact` is a prior occurrence's own kept resolution: reopening it is read-only and refuses once that
      * occurrence was superseded. Without it the saved adoption is read and resolved now. */
    private def attach(cfg: Config, seam: UnitSeam, start: Boolean, exact: Option[MongoSearchStartup.Resolved]): Deployment = {
      val startup = manager(MongoSearchStartup.open(db.db.endpoint, cfg, ServerSuite.Limits, seam = seam))
      def resolve() = {
        val saved = startup.saved()
        saved.resolve(EmbeddingResolution.declared(cfg, saved.adoption))
      }
      if (start) {
        val _ = startup.start(resolve(), _ => ())
        startup.storage.direct { direct =>
          Vector(MongoPiecesJournalDocs.collection, MongoHeldPiecesJournal.collection, MongoHeldRestoreJournal.collection)
            .foreach(c => direct.ensure(c.name, c.indexes))
        }
      }
      val kept = exact.getOrElse(resolve())
      val _ = startup.reopen(kept)
      new Deployment(startup.storage, cfg, startup.catalog, kept, physical, onClose)
    }

    // Base owns the alternate executable catalog and publication seam. Its preferred profile
    // is identical to the one this real joined start just committed and reopened.
    val archive: Deployment = {
      val joined = start(settings)
      require(catalog.preferred == joined.catalog.preferred)
      new Deployment(base.archive, settings, catalog, joined.resolution, physical, onClose)
    }
    val competing: Deployment = new Deployment(base.competing, settings, catalog, archive.resolution, physical, onClose)
    def start(cfg: Config, seam: UnitSeam = UnitSeam.none): Deployment = attach(cfg, seam, start = true, None)
    /** A fresh handle on the occurrence `prior` kept: its settings and exact resolution, read-only. It refuses when a
      * later start superseded that occurrence, even one that adopted the same space again. */
    def reopen(prior: Deployment, seam: UnitSeam = UnitSeam.none): Deployment =
      attach(prior.settings, seam, start = false, Some(prior.resolution))
    /** A fresh handle on whatever occurrence is saved now (not an earlier one), without starting. */
    def attachLatest(cfg: Config, seam: UnitSeam = UnitSeam.none): Deployment = attach(cfg, seam, start = false, None)
    def startTransitionProfile(cfg: Config): (SessionArchive, Auth) = {
      val active = start(cfg)
      active -> active.auth
    }
    def fillFrom(a: SessionArchive, session: UUID, limit: Int): PiecesFill.Outcome = {
      val h = deployment(a)
      PiecesFill.run(session, new MongoPiecesFill(h.storage, h.catalog, session), limit)
    }

    export base.{legacy, removedTagsPage, traceCarry, read, joined, interrupted, afterCommit,
      withoutIndexInstall, withoutPreparation, fill, withFill,
      verifyWrite, verifyOwners, shared, purgeFilled, retireFilled, attemptsUsed, catchInsideSwitch, atSwitch,
      limitCount, refuseSingleton, reindex, retirements, heldIndex, readIndex, expireAtCompletion, readWithFault,
      byteCeiling, job, verdict, overlapping, expire, sweep, indexing, retarget, staged, abandoned, readTransition,
      observeTransitionWrites, transitionJob, positionTransitionHold, loseTransitionRecord, transitionAuth}
    override def verifyJoined[A](work: (Journal, RetrievalUnit) => A): A = base.verifyJoined(work)
    override def verifyPlantHead(heads: RetrievalUnit, owner: String, id: UUID, revision: Int, request: IngestRequest): Unit =
      base.verifyPlantHead(heads, owner, id, revision, request)
    override def verifyDescriptionRequest(attempt: Attempt): String = base.verifyDescriptionRequest(attempt)
    def verifyLane(a: SessionArchive, cfg: Config): SearchVerify.Lane = {
      val h = deployment(a)
      new MongoSearchVerify(h.storage, h.catalog)
    }
    def overlapFillOrigins(origin: Key, current: Key): Unit = base.overlapFillOrigins(origin, current)

    def addFillTail(key: Key): Unit = {
      val h = archive
      val last = physical.read { unit =>
        val scope = published(unit, key.session, key.candidate)
        scope.runs.last
      }
      val table = PieceDocs.collection
      require(last.origin == key.candidate && last.lo < last.hi)
      val at = PieceDocs.key(last.origin, last.hi)
      val row = physical.read(unit => table.in(unit).get(PieceDocs.key(last.origin, last.hi - 1)).get).clone()
      val donor = PieceDocs.chunk(Stored(table.name, row))
      val extra = donor.copy(id = UUID.randomUUID())
      val _ = row.put("_id", Doc.text(at))
      val _ = row.put(PublicationRows.Value, Doc.text(Wire.encode(Chunk.codecJson, extra).noSpaces))
      assertEquals(MongoHeldProofLegFixture.read(h, table, at), None)
      write(h, table, at, Some(row))
      onClose(() => { write(h, table, at, None); assertEquals(MongoHeldProofLegFixture.read(h, table, at), None) })
      assertEquals(MongoHeldProofLegFixture.read(h, table, at), Some(row))
    }
    private[MongoHeldProofLegFixture] def undoDamage(): Unit = cleanup.foreach(_())
  }

  private def read(h: Deployment, table: Collection, key: String): Option[BsonDocument] =
    h.physical.read(unit => table.in(unit).get(key))
  private def write(h: Deployment, table: Collection, key: String, value: Option[BsonDocument]): Unit =
    h.storage.writing { unit =>
      val rows = table.in(unit)
      value match {
        case Some(doc) => rows.put(doc)
        case None => assert(rows.delete(key))
      }
    }
  private def replace(h: Deployment, table: Collection, key: String)(change: BsonDocument => Option[BsonDocument]): () => Unit = {
    val before = read(h, table, key).get
    val after = change(before.clone())
    assertNotEquals(after, Some(before))
    write(h, table, key, after)
    assertEquals(read(h, table, key), after)
    () => { write(h, table, key, Some(before)); assertEquals(read(h, table, key), Some(before)) }
  }
  private def published(unit: ReadUnit, id: UUID, generation: UUID): PublishedScope = {
    val scope = Published.get(unit, id).get
    assertEquals(scope.generation, generation)
    scope
  }
  private def namedPieces(unit: ReadUnit, scope: PublishedScope): Vector[(PieceRun, Int, Chunk)] =
    scope.runs.flatMap(run => (run.lo until run.hi).map { slot =>
      val table = PieceDocs.collection
      val row = table.in(unit).get(PieceDocs.key(run.origin, slot)).get
      (run, slot, PieceDocs.chunk(Stored(table.name, row)))
    })

  def ties(a: SessionArchive, generation: UUID): Vector[Option[Int]] = deployment(a).physical.read { unit =>
    val g = Generations.get(unit, generation).get
    namedPieces(unit, published(unit, g.source, generation)).map { (run, slot, _) =>
      val key = PieceDocs.key(run.origin, slot)
      def rank(table: Collection): Option[Int] = {
        val row = Stored(table.name, table.in(unit).get(key).get)
        if (row.document.containsKey(SearchDocs.Rank)) row.intOption(SearchDocs.Rank) else Some(row.int(SearchEntry.Ordinal))
      }
      val vector = rank(SearchDocs.vectors)
      assertEquals(rank(SearchDocs.words), vector)
      vector
    }
  }

  def damage(a: SessionArchive, id: UUID, generation: UUID, piece: UUID, damage: EvidenceDamage): () => Unit = {
    val h = deployment(a)
    val scope = h.physical.read(published(_, id, generation))
    damage match {
      case MissingDisabledTarget =>
        assert(!h.physical.read(Users.get(_, scope.owner).get.enabled))
        replace(h, Targets.collection, scope.owner)(_ => None)
      case MissingProfile => replace(h, Registry.profiles, scope.profile)(_ => None)
      case WrongDescriptor => replace(h, Registry.profiles, scope.profile) { row =>
        val _ = row.put(Registry.Descriptor, Doc.text(io.circe.Json.arr().noSpaces))
        Some(row)
      }
      case other =>
        val named = h.physical.read(namedPieces(_, scope)).filter(_._3.id == piece)
        assertEquals(named.size, 1)
        val (run, slot, _) = named.head
        val key = PieceDocs.key(run.origin, slot)
        val body = read(h, PieceDocs.collection, key).get
        val posting = other == MissingPosting
        val table = if (posting) SearchDocs.words else SearchDocs.vectors
        val unaffected = if (posting) SearchDocs.vectors else SearchDocs.words
        val companion = read(h, unaffected, key).get
        def unchanged(): Unit = {
          assertEquals(read(h, PieceDocs.collection, key), Some(body))
          assertEquals(read(h, unaffected, key), Some(companion))
        }
        val undo = replace(h, table, key) { row =>
          other match {
            case MissingPosting | MissingVector => None
            case WrongVectorProvenance =>
              val _ = row.put(SearchEntry.Generation, Doc.text(UUID.randomUUID().toString))
              Some(row)
            case ForeignVectorOwner =>
              val _ = row.put(SearchEntry.Owner, Doc.text("another-owner"))
              Some(row)
            case _ => throw new IllegalArgumentException("expected physical slot damage")
          }
        }
        unchanged()
        () => { undo(); unchanged() }
    }
  }

  /** Replaces only the stored vector bits of one slot of an ordinarily published generation (no independent archive
    * vector exists there) and reads the whole row back; the piece body and the word posting stay as they were. */
  def replaceVector(a: SessionArchive, generation: UUID, slot: Int, bits: Array[Float]): () => Unit = {
    val h = deployment(a)
    val key = PieceDocs.key(generation, slot)
    val body = read(h, PieceDocs.collection, key).get
    val word = read(h, SearchDocs.words, key).get
    val undo = replace(h, SearchDocs.vectors, key) { row =>
      val _ = row.put(SearchDocs.Embedding, Doc.vector(bits))
      Some(row)
    }
    assertEquals(read(h, PieceDocs.collection, key), Some(body))
    assertEquals(read(h, SearchDocs.words, key), Some(word))
    undo
  }

  def replaceRevisionBinding(a: SessionArchive, id: UUID, revision: Int, replacement: UUID): Unit = {
    val h = deployment(a)
    val birth = h.physical.read(MongoPublicationPieces.binding(_, id, 1))
    assert(revision > 1)
    h.onClose(replace(h, Revisions.collection, Revisions.key(id, revision)) { row =>
      val _ = row.put("binding", Doc.text(replacement.toString))
      Some(row)
    })
    assertEquals(h.physical.read(MongoPublicationPieces.binding(_, id, revision)), Some(replacement))
    assertEquals(h.physical.read(MongoPublicationPieces.binding(_, id, 1)), birth)
  }
}
