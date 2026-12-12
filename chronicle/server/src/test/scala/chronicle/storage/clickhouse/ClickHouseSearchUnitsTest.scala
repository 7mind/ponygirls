package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import ponygirls.auth.{IndexingChoice, IndexingPreference, IndexingService}
import ponygirls.auth.clickhouse.ClickHouseAccounts
import ponygirls.clickhouse.{Engines, ReadView, RecordingWire, UnitLimits}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.Duration

final class ClickHouseSearchUnitsTest extends SearchUnitsContract {
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound

  private class Owned(fixture: ClickHouseFixture) {
    private val config = Fixtures.config().copy(indexingPolicy = indexing)
    private val catalog = IndexProfileCatalog.current(config)
    private val engine = fixture.engine()
    val storage = fixture.storage(engine, config)
    val units = new ClickHouseSearchUnits(storage, catalog.preferred)
    storage.start(ArchiveDeclaration.of(config, catalog), _ => ())
    engine.createTables(units.tables).unsafeRunSync()
    storage.writing(units.initialize)
    val session = seed(storage, storage.mutations)

    def another(): ClickHouseStorage = fixture.storage(fixture.engine(), config)
    def bind(handle: ClickHouseStorage, beforeFence: () => Unit): ClickHouseSearchUnits =
      new ClickHouseSearchUnits(handle, catalog.preferred, beforeFence)

    def recorded(bounds: UnitLimits): (ClickHouseSearchUnits, RecordingWire) = {
      val wire = new RecordingWire(fixture.db.wire())
      val limited = fixture.over(_ => wire, bounds)
      val handle = fixture.storage(limited, config, StorageLimits.of(Engines.config(fixture.db, bounds)))
      handle.writing(_ => ())
      bind(handle, () => ()) -> wire
    }

    def read[A](on: ClickHouseSearchUnits)(work: Reader[A]): A = on.readJoined { (view, account, pieces, heads) =>
      work(new Rows(view, session), account, pieces, heads)
    }
    def write[A](on: ClickHouseSearchUnits)(work: Writer[A]): A = on.writeJoined { (view, account, pieces, heads) =>
      work(new Rows(view, session) with WritingRows {
        def switchRevision(): Unit = {
          view.put(SrcRow.row(source.copy(head = session.previous)))
          // Both revisions in the fixture carry the same metadata and messages.
          view.put(SrcByRow.row(description.copy(revision = session.previous)))
        }
        def joinMember(): Unit = {
          val invitation = Sharing.invitation(view, session.invitation).filter(row =>
            row.group == session.group && row.target == member && row.open(view.stamp)).getOrElse(throw DomainError("test", "fixture invitation is not open"))
          Sharing.add(view, session.group, member)
          Sharing.accepted(view, invitation)
        }
      }, account, pieces, heads)
    }
  }

  private class Rows(view: ReadView, session: Session) extends ReadingRows {
    protected def source: StoredSource = Reads.rawSource(view, owner, session.id)
    protected def description: HeadDescription = {
      val kind = SrcByRow.kind
      SrcByRow.value(view.get(kind.name, kind.key(owner, session.id)).getOrElse(throw DomainError("test", "fixture head description is missing")))
    }
    def revision: Int = {
      val revision = source.head
      Check(description.revision == revision, "test", "fixture archive head moved without its description")
      revision
    }
    def preference: IndexingPreference = ClickHouseAccounts.preference(view, IndexingService.Chronicle, owner)
    def memberJoined: Boolean = Sharing.members(view, session.group).contains(member)
  }

  protected def fixture(run: JointStore => Unit): Unit = ClickHouseFixture { fixture =>
    val owned = new Owned(fixture)
    val observer = owned.another()
    val observing = owned.bind(observer, () => ())
    run(new JointStore {
      val session: Session = owned.session
      def port: SearchUnits = owned.units
      def accounts: AccountUnits = owned.storage.accounts
      def archive: SessionArchive = owned.storage
      def profile: RetrievalProfile = owned.units.publicationProfile
      def read[A](work: Reader[A]): A = owned.read(observing)(work)
      def readFromAnotherHandle[A](work: Reader[A]): A = owned.read(owned.bind(owned.another(), () => ()))(work)
      def write[A](work: Writer[A]): A = owned.write(owned.units)(work)
      def observerAtBoundary(thread: Thread, inSnapshot: CountDownLatch): Unit = await(inSnapshot)
      def pauseBeforeFence[A](work: Reader[A])(hold: () => Unit): A = owned.read(owned.bind(observer, hold))(work)
    })
  }

  private case class BudgetState(revision: Int, choice: IndexingChoice, enabled: Boolean, joined: Boolean,
      pieces: Option[ManifestPin], heads: Option[ManifestPin])
  private case class Block(rows: Int, bytes: Int, millis: Double)

  test("the combined Chronicle, account and two-Manifest block refuses its first nonfit whole") {
    def probe(bounds: UnitLimits, extraPreference: Boolean, fits: Boolean): Option[Block] = ClickHouseFixture { fixture =>
      val owned = new Owned(fixture)
      val id = owned.session.indexId
      val observer = owned.bind(owned.another(), () => ())
      val authority = ManifestAuthority("combined-budget-fixture", None)
      val profile = owned.units.publicationProfile
      val version = owned.session.previous.toString
      val audience = Set(s"o:$owner")
      val owners = Set(owner)
      val chunk = InputChunk("one", "plum", ChunkProvenance("text", None, None, None))
      def stage(unit: RetrievalUnit, mode: ManifestMode, vector: Option[List[Double]]): StageToken = {
        val life = unit.createIncarnation(id, Incarnation.Initial)(true)
        val header = ManifestDescription(Vector.empty, audience, true, false, None)
        val description = unit.beginDescription(DescriptionSpec(id, life, DescriptionTarget.Install(version, None, owners),
          UUID.randomUUID().toString, header, 0))
        val progress = StageProgress.append(StageProgress.Empty, chunk, vector)
        val token = unit.beginStage(StageSpec(id, life, version, None, authority, LexicalRule.id, mode, 1, description,
          owners, Some(owner), None, progress.digest, None))(Some(authority))
        assertEquals(unit.stagePart(token, StagePart.Chunks(0, Vector(chunk), Vector(vector)))(Some(authority)), progress)
        assert(unit.sealStage(token, progress, 0)(Some(authority)).sealedVersion)
        token
      }
      val (pieceToken, headToken) = owned.units.write { (_, pieces, heads) =>
        val vector = List.tabulate(profile.space.dimensions)(i => if (i == 0) 1d else 0d)
        (stage(pieces, ManifestMode.Vectors(profile, ManifestVectorForm.Float32), Some(vector)), stage(heads, ManifestMode.WordsOnly, None))
      }
      def inspect: Reader[BudgetState] = (rows, account, pieces, heads) => BudgetState(rows.revision, rows.preference.choice,
        account.enabled(disabled), rows.memberJoined, pieces.manifestHead(id).map(_.pin), heads.manifestHead(id).map(_.pin))
      val before = owned.read(observer)(inspect)
      val (writer, wire) = owned.recorded(bounds)
      val startAt = wire.commits.size
      val want = BudgetState(owned.session.previous, if (extraPreference) IndexingChoice.Enable else before.choice,
        false, true, Some(ManifestPin(version, pieceToken.id)), Some(ManifestPin(version, headToken.id)))
      val completed = new AtomicReference[BudgetState]()
      def change(): Unit = owned.write(writer) { (rows, account, pieces, heads) =>
        rows.switchRevision()
        rows.joinMember()
        Check(account.updated(disabled, account.credential(disabled).get, false), "test", "fixture user was not updated")
        if (extraPreference) account.accounts.indexing(IndexingService.Chronicle, indexing).setChoice(owner, IndexingChoice.Enable)
        pieces.installStage(pieceToken)(Some(authority))
        heads.installStage(headToken)(Some(authority))
        completed.set(inspect(rows, account, pieces, heads))
      }
      val began = System.nanoTime()
      val refusal = if (fits) { change(); None } else Some(intercept[ponygirls.storage.StorageFailure](change()))
      val elapsed = (System.nanoTime() - began) / 1e6
      // Both switches and all other mutations got through the callback, including on the refused path.
      assertEquals(Option(completed.get()), Some(want))
      val sent = wire.commits.drop(startAt)
      val observed = owned.read(observer) { (rows, account, pieces, heads) =>
        (inspect(rows, account, pieces, heads), pieces.stageStatus(pieceToken).installed, heads.stageStatus(headToken).installed)
      }
      refusal match {
        case None =>
          assertEquals(observed, (want, want.pieces, want.heads))
          assertEquals(sent.size, 1)
          val body = sent.head.body
          Some(Block(body.count(_ == '\n'.toByte), body.length, elapsed))
        case Some(error) =>
          assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.UnitTooLarge))
          assert(sent.isEmpty)
          assertEquals(observed, (before, None, None))
          println(f"joined capacity: refused ${StorageFailure.code(error).get} at row cap ${bounds.rows}, 0 bytes sent, ${elapsed}%.1f ms")
          None
      }
    }

    // Encode the overflow shape on an independent, roomy fixture: engine admission rejects before encoding it
    // on the bounded writer. The extra explicit opt-in adds one preference row without changing effective consent.
    val large = probe(Engines.Units, extraPreference = true, fits = true).get
    val bounds = Engines.Units.copy(rows = large.rows - 1)
    val fitting = probe(bounds, extraPreference = false, fits = true).get
    assertEquals(fitting.rows, bounds.rows)
    println(f"joined capacity: fitted ${fitting.rows} rows, ${fitting.bytes} bytes, ${fitting.millis}%.1f ms; " +
      f"first nonfit shape encoded with room: ${large.rows} rows, ${large.bytes} bytes, ${large.millis}%.1f ms")
    probe(bounds, extraPreference = true, fits = false)
    ()
  }
}
