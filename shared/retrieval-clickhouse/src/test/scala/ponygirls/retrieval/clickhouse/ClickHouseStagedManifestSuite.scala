package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import ponygirls.clickhouse.{ClickHouseEngine, Columns, Engines, RecordingWire, Row, ServerSuite, UnitLimits, WriteView}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.{ControlledFixtures, ManifestCallerRows}
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import ponygirls.retrieval.lexical.LexicalRule

final class ClickHouseStagedManifestSuite extends ServerSuite {
  private val authority = ManifestAuthority("build", Some("run"))
  private val source = "session"
  private val account = "owner"
  private val reader = "reader"
  private val group = "group"
  private val metadata = ManifestDescription(Vector.empty, Set.empty, eligible = true, archived = false, None)

  store.test("admission through an already-open Direct handle is effective before and after Manifest binding") { db =>
    val direct = new ClickHouseRetrieval("admission", None, 1, None)
    val staged = new ClickHouseRetrieval(direct.namespace, None, 1, None, RetrievalLayout.Manifest)
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(direct.tables ++ staged.tables)).use { engine => IO.blocking {
      val old = direct.units(engine)
      val next = staged.units(engine, Engines.Units)
      old.unit { u =>
        u.setAdmissionEnabled(account, true)
        u.setAdmissionEnabled(reader, true)
      }.unsafeRunSync()
      val piece = InputChunk("one", "alpha", ControlledFixtures.provenance)
      val progress = StageProgress.append(StageProgress.Empty, piece, None)
      next.unit { u =>
        val life = u.createIncarnation(source, u.incarnation(source))(true)
        val d = u.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install("v", None, Set.empty), "prepare", metadata, 0))
        val s = u.beginStage(StageSpec(source, life, "v", None, authority, LexicalRule.id, ManifestMode.WordsOnly, 1, d, Set.empty,
          Some(account), None, progress.digest, None))(Some(authority))
        assertEquals(u.stagePart(s, StagePart.Chunks(0, Vector(piece), Vector(None)))(Some(authority)), progress)
        assert(u.sealStage(s, progress, 0)(Some(authority)).sealedVersion)
        u.installStage(s)(Some(authority))
      }.unsafeRunSync()
      val q = ControlledFixtures.query(RetrievalMode.Lexical).withReader(reader)
      def read() = next.read(_.search(q, None)).unsafeRunSync().hits.map(_.id)
      assertEquals(read(), Nil)
      old.unit { u => u.setAdmissionMembership(account, group, true); u.setAdmissionMembership(reader, group, true) }.unsafeRunSync()
      assertEquals(read(), List(source))
      old.unit(_.setAdmissionEnabled(reader, false)).unsafeRunSync()
      assertEquals(read(), Nil)
      assertEquals(intercept[RetrievalError](old.read(_.search(q, None)).unsafeRunSync()).code, "config")
    } })
  }

  store.test("an exact description page fits; a larger page leaves the prefix unchanged") { db =>
    val staged = new ClickHouseRetrieval("bounds", None, 1, None, RetrievalLayout.Manifest)
    val at = ManifestWire.PairPagePairs
    val values = Vector.tabulate(at + 1)(n => ProjectionAttribute(ControlledFixtures.field, AttributeValue(ManifestWire.digit(n))))
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(staged.tables)).use { engine => IO.blocking {
      val store = staged.units(engine, Engines.Units)
      val token = store.unit { u =>
        val life = u.createIncarnation(source, Incarnation.Initial)(true)
        u.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install("next", None, Set.empty), "pairs", metadata, values.size))
      }.unsafeRunSync()
      def append(first: Int, pairs: Vector[ProjectionAttribute]): Int = store.unit(_.appendDescription(token, first, pairs)).unsafeRunSync()
      val error = intercept[RetrievalError](append(0, values))
      assertEquals(error.reason, Some(UnavailableReason.CapacityExceeded))
      assertEquals(append(0, values.take(at)), at)
      assertEquals(append(at, values.drop(at)), values.size)
    } })
  }

  store.test("a large metadata header and a large singleton pair page fit independently at installation") { db =>
    val staged = new ClickHouseRetrieval("independent", None, 1, None, RetrievalLayout.Manifest)
    val offered = metadata.copy(audience = Set("a" * (118 * 1024)))
    val pair = ProjectionAttribute(ControlledFixtures.field, AttributeValue("v" * (16 * 1024)))
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(staged.tables)).use { engine => IO.blocking {
      val store = staged.units(engine, Engines.Units)
      val desc = store.unit { u =>
        val life = u.createIncarnation(source, Incarnation.Initial)(true)
        u.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install("v", None, Set.empty), "prepare", offered, 2))
      }.unsafeRunSync()
      val next = ProjectionAttribute(ControlledFixtures.field, AttributeValue("z"))
      assertEquals(store.unit(_.appendDescription(desc, 0, Vector(pair))).unsafeRunSync(), 1)
      assertEquals(intercept[RetrievalError](store.unit(_.appendDescription(desc, 1, Vector(pair))).unsafeRunSync()).code, "invalid")
      assertEquals(store.unit(_.appendDescription(desc, 1, Vector(next))).unsafeRunSync(), 2)
      val progress = StageProgress.Empty
      val token = store.unit(_.beginStage(StageSpec(source, desc.incarnation, "v", None, authority, LexicalRule.id,
        ManifestMode.WordsOnly, 0, desc, Set.empty, None, None, progress.digest, None))(Some(authority))).unsafeRunSync()
      assert(store.unit(_.sealStage(token, progress, 0)(Some(authority))).unsafeRunSync().sealedVersion)
      val pin = store.unit(_.installStage(token)(Some(authority))).unsafeRunSync()
      val record = store.read(_.manifestRecords(None, 1).head).unsafeRunSync()
      assertEquals(record.head.pin, pin)
      assertEquals(record.description, offered.copy(attributes = Vector(pair, next)))
    } })
  }

  store.test("an understated budget refuses before mutation; an overstated budget cannot bypass engine admission") { db =>
    val limits = Engines.Units.copy(rows = 4)
    val staged = new ClickHouseRetrieval("switch-limit", None, 1, None, RetrievalLayout.Manifest)
    val wire = new RecordingWire(db.wire())
    run(Engines.over(db, limits, wire).evalTap(_.createTables(staged.tables)).use { engine => IO.blocking {
      def joint[A](supplied: UnitLimits)(work: (RetrievalUnit, WriteView) => A): A =
        engine.write(view => ClickHouseRetrieval.joint(view, supplied)(j => work(j.view(staged), view))).unsafeRunSync()
      def unit[A](work: RetrievalUnit => A): A = joint(limits)((u, _) => work(u))
      val life = unit(_.createIncarnation(source, Incarnation.Initial)(true))
      def prepare(version: String, expected: Option[ManifestHead]): StageToken = {
        val root = unit(_.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install(version, expected, Set.empty), version, metadata, 0)))
        val empty = StageProgress.Empty
        val token = unit(_.beginStage(StageSpec(source, life, version, expected, authority, LexicalRule.id,
          ManifestMode.WordsOnly, 0, root, Set.empty, None, None, empty.digest, None))(Some(authority)))
        assert(unit(_.sealStage(token, empty, 0)(Some(authority))).sealedVersion)
        token
      }
      def refusesBeforeWrite(supplied: UnitLimits, token: StageToken, expected: Option[ManifestHead]): Unit = {
        val sent = wire.requests.size
        val commits = wire.commits.size
        var caught = false
        val error = intercept[RetrievalError](joint(supplied) { (u, _) =>
          intercept[RetrievalError](u.installStage(token)(Some(authority)))
          caught = true
          assertEquals(u.manifestHead(source), expected)
        })
        assert(caught)
        assertEquals(error.reason, Some(UnavailableReason.CapacityExceeded))
        assertEquals(wire.commits.size, commits)
        assert(!wire.requests.drop(sent).exists(_.query.exists(_._2.contains("INSERT INTO retrieval_manifest_"))))
        assertEquals(unit(_.manifestHead(source)), expected)
        assertEquals(unit(_.stageStatus(token)).installed, None)
      }
      val first = prepare("first", None)
      refusesBeforeWrite(limits.copy(rows = 2), first, None)
      unit(_.installStage(first)(Some(authority)))
      val before = unit(_.manifestHead(source))
      val second = prepare("second", before)
      refusesBeforeWrite(limits, second, before)
      val caller = Row("test.switch", "caller", "uncommitted", Columns.empty)
      val full = intercept[StorageFailure](joint(limits.copy(rows = 16)) { (u, view) =>
        val pin = u.installStage(second)(Some(authority))
        view.put(caller)
        assertEquals(u.manifestHead(source).map(_.pin), Some(pin))
      })
      assertEquals(full.failureClass, StorageFailureClass.UnitTooLarge)
      assertEquals(unit(_.manifestHead(source)), before)
      assertEquals(unit(_.stageStatus(second)).installed, None)
      assertEquals(engine.read(_.get(caller.kind, caller.key)).unsafeRunSync(), None)
    } })
  }

  store.test("the contract fixture takes the configured unit limits, and production admits the documented switch budget") { db =>
    val configured = Engines.config(db, Engines.Units.copy(rows = 31, bytes = 4L * 1024 * 1024))
    run(ClickHouseEngine.resource(configured).evalTap(_.createTables(Nil)).use { engine => IO.blocking {
      val fixture = new ClickHouseManifestFixture(db, engine, configured, ControlledFixtures.profile, 1,
        ManifestCallerRows(Some(authority), true, 0L, Map.empty, Set.empty))
      assertEquals(fixture.switchLimits, configured.units)
      assertEquals(ManifestSwitchBudget.forUnit(fixture.switchLimits).rows, 30)
      assertEquals(ManifestSwitchBudget.forUnit(UnitLimits.production), ManifestSwitchBudget(16, 128, 16L * 1024 * 1024, 128L * 1024))
    } })
  }

  for (visible <- List(true, false)) store.test(s"an incompatible Direct handle preserves its request-free ${if (visible) "visibility" else "owner backfill"} answer") { db =>
    val wire = new RecordingWire(db.wire())
    val policy = Option.when(visible)(PreferenceRows("test.policy", "owners/", Names.digest, "n1", "n2", defaultEnabled = true))
    val direct = new ClickHouseRetrieval("early-return", None, 1, policy)
    val staged = new ClickHouseRetrieval(direct.namespace, None, 1, None, RetrievalLayout.Manifest)
    run(Engines.over(db, Engines.Units, wire).evalTap(_.createTables(staged.tables)).use { engine => IO.blocking {
      staged.units(engine, Engines.Units).unit(_.createIncarnation(source, Incarnation.Initial)(true)).unsafeRunSync()
      if (visible) engine.read { view =>
        val index = direct.reads(view)
        val before = wire.requests.size
        assert(!index.visible(ControlledFixtures.query(RetrievalMode.Semantic), source))
        assertEquals(wire.requests.size, before)
        assertEquals(intercept[RetrievalError](index.visible(ControlledFixtures.query(RetrievalMode.Lexical), source)).code, "config")
        assert(wire.requests.size > before)
      }.unsafeRunSync()
      else engine.write { view =>
        val index = direct.on(view)
        val before = wire.requests.size
        index.backfillPublishedOwners(source)(_ => fail("request-free call asked for owners"))
        assertEquals(wire.requests.size, before)
        assertEquals(intercept[RetrievalError](index.remove(source)).code, "config")
        assert(wire.requests.size > before)
      }.unsafeRunSync()
    } })
  }

  store.test("an oversized description header is refused before looking up owner preferences") { db =>
    var lookedUp = false
    val policy = PreferenceRows("test.policy", "owners/", owner => { lookedUp = true; Names.digest(owner) }, "n1", "n2", defaultEnabled = true)
    val staged = new ClickHouseRetrieval("header-limit", None, 1, Some(policy), RetrievalLayout.Manifest)
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(staged.tables)).use { engine => IO.blocking {
      val store = staged.units(engine, Engines.Units)
      val life = store.unit(_.createIncarnation(source, Incarnation.Initial)(true)).unsafeRunSync()
      val large = metadata.copy(audience = Set("x" * (129 * 1024)))
      val owners = Set(account)
      val bad = DescriptionSpec(source, life, DescriptionTarget.Install("v", None, owners), "same-request", large, 0)
      val error = intercept[RetrievalError](store.unit(_.beginDescription(bad)).unsafeRunSync())
      assertEquals(error.reason, Some(UnavailableReason.CapacityExceeded))
      assert(!lookedUp)
      store.unit(_.beginDescription(bad.copy(header = metadata))).unsafeRunSync()
      assert(lookedUp)
    } })
  }

}
