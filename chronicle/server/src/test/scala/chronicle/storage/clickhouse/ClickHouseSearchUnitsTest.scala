package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import ponygirls.auth.{IndexingChoice, IndexingPreference, IndexingService}
import ponygirls.auth.clickhouse.ClickHouseAccounts
import ponygirls.clickhouse.{Engines, ReadView, RecordingWire, StagedRow, StagedValue, Staging, UnitLimits, WriteView}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.Duration
import scala.util.Try

final class ClickHouseSearchUnitsTest extends SearchUnitsContract {
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound

  registerHeldMaintenance(fixtureWithHook)

  private class Owned(fixture: ClickHouseFixture, afterRestoreMutation: (String, String) => Unit) {
    def this(fixture: ClickHouseFixture) = this(fixture, (_, _) => ())

    private val config = Fixtures.config().copy(indexingPolicy = indexing)
    private val catalog = IndexProfileCatalog.current(config)
    private val engine = fixture.engine()
    val storage = fixture.storage(engine, config)
    val units = new ClickHouseSearchUnits(storage, catalog.preferred, () => (), afterRestoreMutation)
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
          // Exercise the real membership mutations using only the fixture's borrowed control operations.
          val sharing = new AccountWrites(new WriteView {
            export view.{head, stamp, maxAnswerBytes, get, range, getAll, staged, select, unitLimits, put, delete, relyOnLease, record, attempt}
            def staging: Staging = throw new UnsupportedOperationException("the membership fixture does not stage rows")
          })
          view.required {
            Sharing.add(sharing, session.group, member)
            Sharing.accepted(sharing, invitation)
            sharing.usable()
          }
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

  protected def fixture(run: JointStore => Unit): Unit = fixtureWithHook((_, _) => (), run)

  private def fixtureWithHook(afterRestoreMutation: (String, String) => Unit, run: JointStore => Unit): Unit = ClickHouseFixture { fixture =>
    val owned = new Owned(fixture, afterRestoreMutation)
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

  private class JoinedChange(owned: Owned) {
    val id = owned.session.indexId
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
    val vector = List.tabulate(profile.space.dimensions)(i => if (i == 0) 1d else 0d)
    val mode: ManifestMode.Vectors = ManifestMode.Vectors(profile, ManifestVectorForm.Float32)
    val (pieceToken, headToken) = owned.units.write { (_, pieces, heads) =>
      (stage(pieces, mode, Some(vector)), stage(heads, ManifestMode.WordsOnly, None))
    }
    def inspect: Reader[BudgetState] = (rows, account, pieces, heads) => BudgetState(rows.revision, rows.preference.choice,
      account.enabled(disabled), rows.memberJoined, pieces.manifestHead(id).map(_.pin), heads.manifestHead(id).map(_.pin))
    def install(extraPreference: Boolean): Writer[BudgetState] = (rows, account, pieces, heads) => {
      rows.switchRevision()
      rows.joinMember()
      Check(account.updated(disabled, account.credential(disabled).get, false), "test", "fixture user was not updated")
      if (extraPreference) account.accounts.indexing(IndexingService.Chronicle, indexing).setChoice(owner, IndexingChoice.Enable)
      pieces.installStage(pieceToken)(Some(authority))
      heads.installStage(headToken)(Some(authority))
      inspect(rows, account, pieces, heads)
    }
    def readback(on: ClickHouseSearchUnits) = owned.read(on) { (rows, account, pieces, heads) =>
      (inspect(rows, account, pieces, heads), pieces.stageStatus(pieceToken).installed, heads.stageStatus(headToken).installed)
    }
  }

  test("the combined Chronicle, account and two-Manifest block refuses its first nonfit whole") {
    def probe(bounds: UnitLimits, extraPreference: Boolean, fits: Boolean): Option[Block] = ClickHouseFixture { fixture =>
      val owned = new Owned(fixture)
      val observer = owned.bind(owned.another(), () => ())
      val joined = new JoinedChange(owned)
      import joined.*
      val before = owned.read(observer)(inspect)
      val (writer, wire) = owned.recorded(bounds)
      val startAt = wire.commits.size
      val want = BudgetState(owned.session.previous, if (extraPreference) IndexingChoice.Enable else before.choice,
        false, true, Some(ManifestPin(version, pieceToken.id)), Some(ManifestPin(version, headToken.id)))
      val completed = new AtomicReference[BudgetState]()
      def change(): Unit = owned.write(writer) { (rows, account, pieces, heads) =>
        completed.set(install(extraPreference)(rows, account, pieces, heads))
      }
      val began = System.nanoTime()
      val refusal = if (fits) { change(); None } else Some(intercept[ponygirls.storage.StorageFailure](change()))
      val elapsed = (System.nanoTime() - began) / 1e6
      // Both switches and all other mutations got through the callback, including on the refused path.
      assertEquals(Option(completed.get()), Some(want))
      val sent = wire.commits.drop(startAt)
      val observed = readback(observer)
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

  test("a native search writer cannot leave behind a usable stager") { ClickHouseFixture { fixture =>
    val owned = new Owned(fixture)
    val (escaped, stager) = owned.units.writeJoined { (view, _, _, _) =>
      val native: Any = view
      val exposed = native match {
        case write: WriteView => Try(write.staging).toOption
        case _ => None
      }
      (view, exposed)
    }
    val table = ChronicleTables.Messages
    val namespace = "search-units-escape"
    val source = UUID.randomUUID().toString
    val escapedRows = stager.toList.flatMap { staging =>
      val stage = staging.open(table, namespace, source)
      stage.insert(Vector(StagedRow(0, List("message", "body", "body", "4", "4").map(StagedValue.Text.apply))))
      owned.another().reading(_.staged(table, namespace, source, stage.id, 0, 1))
    }
    assertEquals(escapedRows, Nil)
    val kind = SrcRow.kind
    val row = owned.storage.reading(_.get(kind.name, kind.key(owned.session.id)).get)
    intercept[IllegalStateException](escaped.put(row))
  }}

  test("a foreign thread cannot mutate or poison a live native search writer") { ClickHouseFixture { fixture =>
    val owned = new Owned(fixture)
    val kind = SrcRow.kind
    val row = owned.storage.reading(_.get(kind.name, kind.key(owned.session.id)).get)
    val poison = new IllegalArgumentException("foreign thread's refusal")
    val result = Try(owned.units.writeJoined { (view, account, _, _) =>
      val native: Any = view
      val (_, foreign) = UploadHooks.started("foreign-search-unit-writer") {
        Try {
          native match {
            case writes: AccountWrites => writes.refuse(poison)
            case _ => view.put(row)
          }
        }
      }
      val attempted = UploadHooks.outcome(foreign)
      view.put(row)
      (attempted, account.enabled(owner))
    })
    assert(result.isSuccess)
    val (attempted, enabled) = result.get
    assert(attempted.failed.toOption.exists(_.isInstanceOf[IllegalStateException]))
    assert(enabled)
  }}

  test("a caught restore refusal rolls back Chronicle, accounts and both installs") { ClickHouseFixture { fixture =>
    val owned = new Owned(fixture)
    val observer = owned.bind(owned.another(), () => ())
    val joined = new JoinedChange(owned)
    import joined.*
    val before = readback(observer)
    val inner = new AtomicReference[RetrievalError]()
    val proofChecked = new AtomicReference[HeldAccess]()
    val outer = Try(owned.write(owned.units) { (rows, account, pieces, heads) =>
      val installed = install(extraPreference = true)(rows, account, pieces, heads)
      val piece = installed.pieces.get
      val life = pieces.incarnation(id)
      val expected = pieces.manifestHead(id)
      val version = UUID.randomUUID().toString
      val header = ManifestDescription(Vector.empty, audience, true, false, None)
      val description = pieces.beginDescription(DescriptionSpec(id, life, DescriptionTarget.Install(version, expected, owners),
        UUID.randomUUID().toString, header, 0))
      val digest = StageProgress.append(StageProgress.Empty, chunk, Some(vector)).digest
      val target = StageSpec(id, life, version, expected, authority, LexicalRule.id, mode, 1, description, owners, Some(owner), None, digest, None)
      val held = HeldPublication(SessionProjection.piecesNamespace, id, life, piece, owners, Some(owner), LexicalRule.id, mode, 1, digest)
      val restore = RestoreSpec(target, held, "expired-export")
      val error = intercept[RetrievalError](pieces.beginRestore(restore)(Some(authority), access => { proofChecked.set(access); false }))
      inner.set(error)

    })
    assertEquals(readback(observer), before)
    assertEquals(Option(inner.get()).map(_.code), Some("stale-claim"))
    assert(proofChecked.get().isInstanceOf[HeldAccess.Import])
    assert(outer.failed.toOption.exists(_ eq inner.get()))
  }}
}
