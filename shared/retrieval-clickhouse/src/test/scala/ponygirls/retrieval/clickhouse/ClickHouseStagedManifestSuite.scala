package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import ponygirls.clickhouse.{Engines, RecordingWire, ServerSuite, UnitLimits}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures
import ponygirls.retrieval.lexical.LexicalRule

final class ClickHouseStagedManifestSuite extends ServerSuite {
  private val authority = ManifestAuthority("build", Some("run"))
  private val source = "session"
  private val account = "owner"
  private val reader = "reader"
  private val group = "group"
  private val metadata = ManifestDescription(Vector.empty, Set.empty, eligible = true, archived = false, None)

  store.test("a carried tail fits the million-piece header, but a slot past it or a wrapped end refuses") { db =>
    val staged = new ClickHouseRetrieval("carry-bound", None, 1, None, RetrievalLayout.Manifest)
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(staged.tables)).use { engine => IO.blocking {
      val store = staged.units(engine)
      val token = store.unit { u =>
        val life = u.createIncarnation(source, Incarnation.Initial)(true)
        val d = u.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install("tail", None, Set.empty), "tail", metadata, 0))
        val digest = RetrievalChecks.hash("header-only carried tail")
        u.beginStage(StageSpec(source, life, "tail", None, authority, LexicalRule.id, ManifestMode.WordsOnly, 1000000, d,
          Set.empty, None, None, digest, None))(Some(authority))
      }.unsafeRunSync()
      def refusal(first: Int, count: Int): String = intercept[RetrievalError] {
        store.unit(_.stagePart(token, StagePart.Carried(first, count, 0))(Some(authority))).unsafeRunSync()
      }.code
      // The exact tail passes extent validation and reaches the dense-prefix check.
      assertEquals(refusal(999424, 576), "conflict")
      assertEquals(refusal(999424, 577), "invalid")
      assertEquals(refusal(Int.MaxValue, 2), "invalid")
      assertEquals(store.read(_.stageStatus(token)).unsafeRunSync(), StageStatus(StageProgress.Empty, None, None))
    } })
  }

  store.test("admission through an already-open Direct handle is effective before and after Manifest binding") { db =>
    val direct = new ClickHouseRetrieval("admission", None, 1, None)
    val staged = new ClickHouseRetrieval(direct.namespace, None, 1, None, RetrievalLayout.Manifest)
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(direct.tables ++ staged.tables)).use { engine => IO.blocking {
      val old = direct.units(engine)
      val next = staged.units(engine)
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
      val store = staged.units(engine)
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
      val store = staged.units(engine)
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

  store.test("the switch uses the current engine budget and refuses before mutation") { db =>
    val limits = Engines.Units.copy(rows = 4)
    val staged = new ClickHouseRetrieval("switch-limit", None, 1, None, RetrievalLayout.Manifest)
    val wire = new RecordingWire(db.wire())
    run(Engines.over(db, limits, wire).evalTap(_.createTables(staged.tables)).use { engine => IO.blocking {
      def unit[A](work: RetrievalUnit => A): A =
        engine.write(view => ClickHouseRetrieval.joint(view)(j => work(j.view(staged)))).unsafeRunSync()
      val life = unit(_.createIncarnation(source, Incarnation.Initial)(true))
      def prepare(version: String, expected: Option[ManifestHead]): StageToken = {
        val root = unit(_.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install(version, expected, Set.empty), version, metadata, 0)))
        val empty = StageProgress.Empty
        val token = unit(_.beginStage(StageSpec(source, life, version, expected, authority, LexicalRule.id,
          ManifestMode.WordsOnly, 0, root, Set.empty, None, None, empty.digest, None))(Some(authority)))
        assert(unit(_.sealStage(token, empty, 0)(Some(authority))).sealedVersion)
        token
      }
      def refusesBeforeWrite(token: StageToken, expected: Option[ManifestHead]): Unit = {
        val sent = wire.requests.size
        val commits = wire.commits.size
        var caught = false
        val error = intercept[RetrievalError](unit { u =>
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
      unit(_.installStage(first)(Some(authority)))
      val before = unit(_.manifestHead(source))
      val second = prepare("second", before)
      refusesBeforeWrite(second, before)
      assertEquals(ManifestSwitchBudget.forUnit(UnitLimits.production), ManifestSwitchBudget(16, 128, 16L * 1024 * 1024, 128L * 1024))
    } })
  }

  for (visible <- List(true, false)) store.test(s"an incompatible Direct handle preserves its request-free ${if (visible) "visibility" else "owner backfill"} answer") { db =>
    val wire = new RecordingWire(db.wire())
    val policy = Option.when(visible)(PreferenceRows("test.policy", "owners/", Names.digest, "n1", "n2", defaultEnabled = true))
    val direct = new ClickHouseRetrieval("early-return", None, 1, policy)
    val staged = new ClickHouseRetrieval(direct.namespace, None, 1, None, RetrievalLayout.Manifest)
    run(Engines.over(db, Engines.Units, wire).evalTap(_.createTables(staged.tables)).use { engine => IO.blocking {
      staged.units(engine).unit(_.createIncarnation(source, Incarnation.Initial)(true)).unsafeRunSync()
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
      val store = staged.units(engine)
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


  for (shape <- Vector("predecessor", "queue", "checkpoint")) store.test(s"Manifest backlog refuses the $shape layout without binding or mutation") { db =>
    val staged = new ClickHouseRetrieval("backlog", None, 1, None, RetrievalLayout.Manifest)
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(staged.tables)).use { engine => IO.blocking {
      import ponygirls.clickhouse.{Columns, Row}
      val store = staged.units(engine)
      val ns = staged.statements.prefix
      val marker = Names.Rule -> staged.namespaceKey
      val (kind, key) = shape match {
        case "predecessor" => marker
        case "queue" => ManifestRows.Queue -> (ns + ManifestWire.number(0L))
        case "checkpoint" => ManifestRows.Checkpoint -> ns
      }
      engine.write { w =>
        val old = LexicalRule.id.specSha256 + ":manifest"
        w.put(Row(kind, key, if (shape == "predecessor") old else "", Columns.empty.copy(n1 = ClickHouseRetrieval.Layout)))
      }.unsafeRunSync()
      def contents = engine.read(r => (r.head, r.get(marker._1, marker._2), r.get(kind, key))).unsafeRunSync()
      val before = contents
      assertEquals(intercept[RetrievalError](store.read(_.collectionBacklog).unsafeRunSync()).code, "config")
      assertEquals(intercept[RetrievalError](store.unit(_.createIncarnation(source, Incarnation.Initial)(true)).unsafeRunSync()).code, "config")
      var caught = false
      assertEquals(intercept[RetrievalError] {
        engine.write { w => ClickHouseRetrieval.joint(w) { joint =>
          val u = joint.view(staged)
          u.setAdmissionEnabled(reader, true)
          assertEquals(intercept[RetrievalError](u.collectionBacklog).code, "config")
          caught = true
        } }.unsafeRunSync()
      }.code, "config")
      assert(caught)
      assertEquals(contents, before)
    } })
  }

  store.test("Manifest backlog sees joint queue inserts and deletes without changing a pinned read") { db =>
    val staged = new ClickHouseRetrieval("backlog", None, 1, None, RetrievalLayout.Manifest)
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(staged.tables)).use { engine => IO.blocking {
      def unit[A](f: (RetrievalUnit, java.time.Instant) => A): A = engine.write { w =>
        ClickHouseRetrieval.joint(w)(joint => f(joint.view(staged), java.time.Instant.ofEpochMilli(w.stamp)))
      }.unsafeRunSync()
      def read[A](f: RetrievalReads => A): A = staged.units(engine).read(f).unsafeRunSync()
      val idle = CollectionBacklog(0L, None, None)
      val other = "another-source"
      val (first, second) = unit { (u, _) =>
        u.createIncarnation(source, Incarnation.Initial)(true) -> u.createIncarnation(other, Incarnation.Initial)(true)
      }
      val before = unit { (u, at) =>
        u.purgeManifest(source, first)
        val backlog = CollectionBacklog(1L, Some(at), Some(at))
        assertEquals(u.collectionBacklog, backlog)
        backlog
      }
      def drain(u: RetrievalUnit, pending: CollectionBacklog): Unit = {
        var cursor = u.collectionCheckpoint
        Iterator.range(0, 16).takeWhile(_ => u.collectionBacklog.items > 0L).foreach { _ =>
          val step = u.collectManifest(cursor)
          assert(step.progressed)
          val remaining = u.collectionBacklog
          assert(remaining == idle || remaining == pending)
          assertEquals(u.collectManifest(cursor), step)
          assertEquals(u.collectionBacklog, remaining)
          cursor = step.next
        }
        assertEquals(u.collectionBacklog, idle)
      }
      read { pinned =>
        assertEquals(pinned.collectionBacklog, before)
        unit((u, _) => drain(u, before))
        unit { (u, at) =>
          u.purgeManifest(other, second)
          val pending = CollectionBacklog(1L, Some(at), Some(at))
          assertEquals(u.collectionBacklog, pending)
          drain(u, pending)
        }
        assertEquals(pinned.collectionBacklog, before)
      }
      assertEquals(read(_.collectionBacklog), idle)
    } })
  }

  store.test("Manifest backlog gives replaced metadata and a writer last-unpin fresh origins") { db =>
    val staged = new ClickHouseRetrieval("backlog", None, 1, None, RetrievalLayout.Manifest)
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(staged.tables)).use { engine => IO.blocking {
      def unit[A](f: (RetrievalUnit, java.time.Instant) => A): A = engine.write { w =>
        ClickHouseRetrieval.joint(w)(joint => f(joint.view(staged), java.time.Instant.ofEpochMilli(w.stamp)))
      }.unsafeRunSync()
      def read[A](f: RetrievalReads => A): A = staged.units(engine).read(f).unsafeRunSync()
      val empty = StageProgress.Empty
      val idle = CollectionBacklog(0L, None, None)
      val life = unit((u, _) => u.createIncarnation(source, Incarnation.Initial)(true))
      val offered = ManifestDescription(Vector.empty, Set.empty, eligible = true, archived = false, None)
      def prepare(version: String, expected: Option[ManifestHead], parent: Option[ManifestPin]): StageToken = unit { (u, _) =>
        val d = u.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install(version, expected, Set.empty), version, offered, 0))
        u.beginStage(StageSpec(source, life, version, expected, authority, LexicalRule.id, ManifestMode.WordsOnly, 0, d,
          Set.empty, None, parent, empty.digest, None))(Some(authority))
      }
      def seal(u: RetrievalUnit, token: StageToken): Unit = assert(u.sealStage(token, empty, 0)(Some(authority)).sealedVersion)
      def publish(token: StageToken): ManifestHead = unit { (u, _) =>
        seal(u, token)
        u.installStage(token)(Some(authority))
        u.manifestHead(source).get
      }
      def drain(): Unit = {
        Iterator.range(0, 16).takeWhile(_ => read(_.collectionBacklog).items > 0L).foreach { _ =>
          assert(unit((u, _) => u.collectManifest(u.collectionCheckpoint)).progressed)
        }
        assertEquals(read(_.collectionBacklog), idle)
      }
      val parent = publish(prepare("parent", None, None))
      val child = prepare("child", Some(parent), Some(parent.pin))
      val winner = publish(prepare("winner", Some(parent), None))
      assertEquals(read(_.collectionBacklog).items, 1L) // the pinned parent is not queued yet
      val retiredAt = read(_.collectionBacklog).oldest.get
      // Leave no other retirement that could determine the minimum instead of the metadata check.
      drain()
      assert(!ClickHouseManifestFixture.storeTime(engine).isBefore(retiredAt))
      val edited = unit { (u, at) =>
        u.describeManifest(source, winner, offered.copy(audience = Set("reader")))
        assertEquals(u.collectionBacklog, CollectionBacklog(1L, Some(at), None))
        at
      }
      assert(edited.isAfter(retiredAt))
      drain()
      val refresh = unit { (u, _) =>
        val current = u.manifestHead(source).get
        u.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Refresh(current), "refresh", offered, 0))
      }
      assert(!ClickHouseManifestFixture.storeTime(engine).isBefore(edited))
      val applied = unit { (u, at) =>
        val head = u.applyDescription(refresh)
        assertEquals(u.collectionBacklog, CollectionBacklog(1L, Some(at), None))
        assertEquals(u.applyDescription(refresh), head)
        assertEquals(u.collectionBacklog, CollectionBacklog(1L, Some(at), None))
        at
      }
      assert(applied.isAfter(edited))
      drain()
      assert(!ClickHouseManifestFixture.storeTime(engine).isBefore(applied))
      val unpinned = unit { (u, at) =>
        seal(u, child)
        assertEquals(u.collectionBacklog, CollectionBacklog(1L, Some(at), None))
        at
      }
      assert(unpinned.isAfter(applied))
      assertEquals(read(_.collectionBacklog), CollectionBacklog(1L, Some(unpinned), None))
      drain()
    } })
  }

  store.test("Manifest backlog distinguishes epoch zero from a malformed origin") { db =>
    val staged = new ClickHouseRetrieval("backlog", None, 1, None, RetrievalLayout.Manifest)
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(staged.tables)).use { engine => IO.blocking {
      import ponygirls.clickhouse.{Columns, Row}
      val store = staged.units(engine)
      val ns = staged.statements.prefix
      store.unit(_.createIncarnation(source, Incarnation.Initial)(true)).unsafeRunSync()
      def seed(suffix: String, columns: Columns): Unit = engine.write(w =>
        w.put(Row(ManifestRows.Queue, ns + suffix, "", columns))).unsafeRunSync()
      seed("valid", Columns.empty.copy(t1 = 0L, n2 = QueueOrigin.Purge))
      def backlog = store.read(_.collectionBacklog).unsafeRunSync()
      val epoch = Some(java.time.Instant.EPOCH)
      assertEquals(backlog, CollectionBacklog(1L, epoch, epoch))
      seed("broken", Columns.empty)
      intercept[IllegalStateException](backlog)

      def admitted = store.read(_.admissionAccounts(None, 1)).unsafeRunSync()
      val before = admitted
      var caught = false
      intercept[IllegalStateException] {
        engine.write { w => ClickHouseRetrieval.joint(w) { joint =>
          val u = joint.view(staged)
          u.setAdmissionEnabled(reader, true)
          assertEquals(u.admissionAccounts(None, 1).rows, Vector(reader))
          intercept[IllegalStateException](u.collectionBacklog)
          caught = true
        } }.unsafeRunSync()
      }
      assert(caught)
      assertEquals(admitted, before)
    } })
  }
}
