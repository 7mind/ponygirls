package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.clickhouse.*
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.{field, profile, provenance}
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.*

final class ClickHouseAcknowledgedAppendSuite extends ServerSuite with SentStatements {
  import StagedManifest.*
  override def afterEach(context: AfterEach): Unit = {
    println(s"append measurement: ${context.test.name}, host load=${java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage}")
    super.afterEach(context)
  }
  private val authority = Some(ManifestAuthority("build", Some("run")))
  private val owners = Set("owner")
  private val mode: ManifestMode.Vectors = ManifestMode.Vectors(profile, ManifestVectorForm.Float32)
  private val metadata = ManifestDescription(Vector.empty, Set.empty, eligible = true, archived = false, None)
  private val index = new ClickHouseRetrieval("append", Some(profile), 1, None, RetrievalLayout.Manifest)
  private val one = Vector(RestorePiece(InputChunk("c", "alpha", provenance), HeldOrdinal.Dense, Some(List(0.75, -0.0, 0.5))))
  private val control = "test.append-control"

  private final case class Offer(token: StageToken, append: Append, expected: StageProgress)
  private class Session(val engine: ClickHouseEngine) {
    def write[A](f: WriteView => A): A = engine.write(f).unsafeRunSync()
    def read[A](f: ReadView => A): A = engine.read(f).unsafeRunSync()
    def unit[A](f: RetrievalUnit => A): A = index.units(engine).unit(f).unsafeRunSync()
    def begin(source: String, data: Vector[RestorePiece], restoring: Boolean, pairs: Vector[ProjectionAttribute] = Vector.empty): Offer = unit { u =>
      val life = u.createIncarnation(source, Incarnation.Initial)(true)
      val desc = u.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install("v", None, owners), "meta", metadata, pairs.size))
      if (pairs.nonEmpty) u.appendDescription(desc, 0, pairs)
      val p = data.foldLeft(StageProgress.Empty)(HeldProgress.append)
      val spec = StageSpec(source, life, "v", None, authority.get, LexicalRule.id, mode, p.next, desc, owners, Some("owner"), None, p.digest, None)
      if (restoring) {
        val origin = HeldPublication("legacy", source, life, ManifestPin("export", "pin"), owners, Some("owner"), LexicalRule.id, mode, p.next, p.digest)
        val restore = RestoreSpec(spec, origin, "frozen")
        val proof: HeldProof = _ == HeldAccess.Import(restore)
        val token = u.beginRestore(restore)(authority, proof)
        Offer(token.stage, Append.Restore(token, RestorePart.Chunks(0, data), proof), p)
      } else {
        val token = u.beginStage(spec)(authority)
        Offer(token, Append.Ordinary(token, StagePart.Chunks(0, data.map(_.chunk), data.map(_.components))), p)
      }
    }
    def plan(o: Offer): AppendPlan = read(v => planAppend(index, v, Engines.Units, o.append)(authority))
    def open(plan: AppendPlan): Vector[Stage] = engine.staging { s => plan.inserts.map(p => s.open(p.table, p.namespace, p.source)) }.unsafeRunSync()
    def intent(s: Stage): Unit = write(_.put(Row(control, s.id, s.table.name, Columns.empty.copy(s1 = s.namespace, s2 = s.source))))
    def stage(p: AppendPlan): Vector[Stage] = {
      val batch = open(p)
      p.inserts.zip(batch).foreach { (insert, s) => intent(s); s.insert(insert.rows) }
      batch
    }
    def actual(view: ReadView, insert: AppendInsert, id: String): Vector[StagedRow] =
      view.staged(insert.table, insert.namespace, insert.source, id, 0L, insert.rows.size + 1)
    def ack(view: WriteView, p: AppendPlan, batch: Vector[Stage]): Vector[AcknowledgedAppend] = p.inserts.zip(batch).map { (insert, s) =>
      assertEquals(actual(view, insert, s.id), insert.rows)
      AcknowledgedAppend(s.table, s.namespace, s.source, view.record(s))
    }
    def applyPlan(o: Offer, p: AppendPlan, batch: Vector[Stage]): StageProgress = write { view =>
      val result = installAcknowledgedAppend(index, view, o.append, p, ack(view, p, batch))(authority)
      view.put(Row(control, "position", result.next.toString, Columns.empty))
      result
    }
    def ranges(o: Offer): Vector[Row] = read(_.range(KeyRange(ManifestRows.Range,
      index.statements.key(Names.base64(o.token.source)) + "/", None, 2, reverse = false)))
    def progress(o: Offer): StageProgress = read(v => index.reads(v).stageStatus(o.token).appended)
    def empty(o: Offer): Unit = {
      assertEquals(progress(o), StageProgress.Empty)
      assertEquals(ranges(o), Vector.empty)
      assertEquals(read(_.get(control, "position")), None)
    }
    def seal(o: Offer): SealProgress = unit { u => o.append match {
      case Append.Ordinary(t, _) => u.sealStage(t, o.expected, 0)(authority)
      case Append.Restore(t, _, proof) => u.sealRestore(t, o.expected, 0)(authority, proof)
    } }
  }
  private def session(db: TestDatabase, transport: Wire)(body: Session => Unit): Unit =
    run(Engines.over(db, Engines.Units, transport).evalTap(_.createTables(index.tables)).use(e => IO.blocking(body(new Session(e)))))

  private def loseAfter(db: TestDatabase, armed: AtomicBoolean)(matches: WireRequest => Boolean): Wire = {
    val real = db.wire()
    request => {
      val answer = real.send(request)
      if (answer.status == 200 && matches(request) && armed.compareAndSet(true, false)) throw WireLost(WireLost.Reason.Connection)
      answer
    }
  }

  store.test("losing the second staged reply leaves both inserts unnamed; retry uses two new addresses") { db =>
    val armed = new AtomicBoolean(true)
    session(db, loseAfter(db, armed)(r => statement(r).startsWith(s"INSERT INTO ${index.vectors.get.name} "))) { s =>
      val offer = s.begin("lost-vector", one, restoring = false)
      val plan = s.plan(offer)
      val old = s.open(plan)
      val error = intercept[ClickHouseFailure] { plan.inserts.zip(old).foreach { (i, stage) => s.intent(stage); stage.insert(i.rows) } }
      assertEquals(error.kind, ClickHouseFailure.Kind.Unavailable)
      assert(!armed.get())
      s.empty(offer)
      assertEquals(s.plan(offer), plan)
      val fresh = s.stage(plan)
      assertEquals(s.applyPlan(offer, plan, fresh), offer.expected)
      val row = s.ranges(offer).head
      assertEquals(Vector(row.columns.s1, row.columns.s2), fresh.map(_.id))
      fresh.zip(old).foreach { (now, before) =>
        val rule = now.table.named.find(_.kind == row.kind).get
        val names = db.rows(s"SELECT arrayJoin(${rule.stages}) AS name FROM control WHERE kind='${row.kind}' AND key='${row.key}'").map(_.text("name"))
        assertEquals(names, Vector(now.id)); assert(!names.contains(before.id))
        assertEquals(db.rows(s"SELECT count() AS n FROM ${before.table.name} WHERE stage='${before.id}'").head.whole("n"), 1L)
      }
      assert(s.seal(offer).sealedVersion)
      val child = s.unit { u =>
        val t = offer.token
        val parent = u.installStage(t)(authority)
        val head = u.manifestHead(t.source)
        val desc = u.beginDescription(DescriptionSpec(t.source, t.incarnation, DescriptionTarget.Install("child", head, owners), "carry", metadata, 0))
        u.beginStage(StageSpec(t.source, t.incarnation, "child", head, authority.get, LexicalRule.id, mode, offer.expected.next, desc,
          owners, Some("owner"), Some(parent), offer.expected.digest, None))(authority)
      }
      val carried = Offer(child, Append.Ordinary(child, StagePart.Carried(0, offer.expected.next, 0)), offer.expected)
      val reuse = s.plan(carried)
      assertEquals(reuse.inserts, Vector.empty)
      assertEquals(s.applyPlan(carried, reuse, Vector.empty), carried.expected)
      assertEquals(s.ranges(carried).map(r => (r.columns.s1, r.columns.s2)), Vector.fill(2)((row.columns.s1, row.columns.s2)))
      assert(s.seal(carried).sealedVersion)
    }
  }

  store.test("a lost control reply reopens at the committed logical position; only the identical restore offer replays") { db =>
    val armed = new AtomicBoolean(false)
    val transport = loseAfter(db, armed)(named(_) == "block")
    val opened = run(Engines.over(db, Engines.Units, transport).evalTap(_.createTables(index.tables)).use { e => IO.blocking {
      val s = new Session(e)
      val offer = s.begin("reopen", one.map(_.copy(ordinal = HeldOrdinal.Legacy(None))), restoring = true)
      val plan = s.plan(offer)
      val stages = s.stage(plan)
      val unproved = offer.append match {
        case Append.Restore(t, r, _) => Append.Restore(t, r, _ => false)
        case _ => fail("expected restore chunks")
      }
      val ids = stages.map(s => AcknowledgedAppend(s.table, s.namespace, s.source, s.id))
      assertEquals(intercept[RetrievalError](s.write(v => installAcknowledgedAppend(index, v, unproved, plan, ids)(authority))).code, "stale-claim")
      s.empty(offer)
      armed.set(true)
      s.applyPlan(offer, plan, stages)
      assert(!armed.get())
      offer
    } })
    val wire = new RecordingWire(db.wire())
    session(db, wire) { s =>
      val before = s.ranges(opened)
      assertEquals(s.read(_.get(control, "position")).map(_.body), Some(opened.expected.next.toString))
      val sent = wire.requests.size
      val plan = s.plan(opened)
      assertEquals(plan.inserts, Vector.empty)
      assertEquals(s.write(v => installAcknowledgedAppend(index, v, opened.append, plan, Vector.empty)(authority)), opened.expected)
      val different = opened.append match {
        case Append.Restore(t, RestorePart.Chunks(first, pieces), proof) => Append.Restore(t, RestorePart.Chunks(first, pieces.map(_.copy(ordinal = HeldOrdinal.Dense))), proof)
        case _ => fail("expected restore chunks")
      }
      assertEquals(intercept[RetrievalError](s.plan(opened.copy(append = different))).code, "conflict")
      assert(!wire.requests.drop(sent).map(named).exists(x => x == "block" || x == "staged INSERT"))
      assertEquals(s.ranges(opened), before)
      assert(s.seal(opened).sealedVersion)
    }
  }

  store.test("a collection floor between acknowledgement and naming aborts the unit; fresh stages complete it") { db =>
    // The collector advances the real floor over the held table. It hasn't deleted the two ordinary
    // stages: the caller's reread can succeed, but its subsequent record must not name either.
    val duration = 2.seconds
    val horizon = duration * 2
    val engines = for {
      writer <- ClickHouseEngine.resource(Engines.collecting(db, duration, horizon, 1.hour)).evalTap(_.createTables(index.tables))
      pass <- ClickHouseEngine.resource(Engines.collecting(db, duration, horizon, horizon)).evalTap(_.createTables(index.tables))
    } yield (writer, pass)
    run(engines.use { (writer, pass) => IO.blocking {
      val s = new Session(writer)
      val offer = s.begin("floor", one, restoring = false)
      val plan = s.plan(offer)
      val before = s.stage(plan)
      IO.sleep(horizon * 2 + 1.second).unsafeRunSync()
      val floor = pass.collect(List(Names.HeldVectors)).unsafeRunSync().stageFloor
      val error = intercept[StageTooOld](s.applyPlan(offer, plan, before))
      assertEquals(error.stageFloor, Some(floor))
      s.empty(offer)
      val again = s.plan(offer)
      val restaged = s.stage(again)
      assert(before.map(_.id).toSet.intersect(restaged.map(_.id).toSet).isEmpty)
      assertEquals(s.applyPlan(offer, again, restaged), offer.expected)
      assert(s.seal(offer).sealedVersion)
    } })
  }

  store.test("only an ordered complete batch names a range; frame reread and seal independently expose substituted bits") { db =>
    session(db, db.wire()) { s =>
      val offer = s.begin("mapping", one, restoring = false)
      val plan = s.plan(offer)
      val batch = s.stage(plan)
      val coordinates = batch.map(b => AcknowledgedAppend(b.table, b.namespace, b.source, b.id))
      val first = coordinates.head
      val second = coordinates.last
      val wrong = Vector(coordinates.reverse, coordinates.take(1), coordinates :+ second, coordinates.updated(1, second.copy(id = first.id)),
        coordinates.updated(0, first.copy(namespace = second.source)), coordinates.updated(0, first.copy(source = second.namespace)))
      wrong.foreach { addresses =>
        val error = intercept[RetrievalError](s.write(v => installAcknowledgedAppend(index, v, offer.append, plan, addresses)(authority)))
        assertEquals(error.code, "conflict")
        s.empty(offer)
      }
      assertEquals(intercept[RetrievalError](s.write(v => installAcknowledgedAppend(index, v, offer.append, plan, coordinates)(None))).code, "stale-claim")
      // Both raw offers encode the same singles. The offer itself, not just its rounded rows,
      // must still match the plan that the earlier read admitted.
      val altered = Append.Ordinary(offer.token, StagePart.Chunks(0, one.map(_.chunk), Vector(Some(List(0.7500000001, -0.0, 0.5)))))
      assertEquals(s.plan(offer.copy(append = altered)).inserts, plan.inserts)
      assertEquals(intercept[RetrievalError](s.write(v => installAcknowledgedAppend(index, v, altered, plan, coordinates)(authority))).code, "conflict")
      val vector = plan.inserts.last
      val other = s.engine.staging(_.open(vector.table, vector.namespace, vector.source)).unsafeRunSync()
      val changed = vector.rows.map { r => r.values match {
        case List(StagedValue.Wholes(bits)) => r.copy(values = List(StagedValue.Wholes(bits.updated(0, bits.head + 1L))))
        case _ => fail("expected vector components")
      } }
      s.intent(other)
      other.insert(changed)
      val reread = s.read(s.actual(_, vector, other.id))
      assertEquals(reread, changed)
      assertNotEquals(reread, vector.rows)
      // A stage recorded before a later rejection is spent even though its write unit aborts.
      val disposable = s.open(plan).head
      s.intent(disposable)
      disposable.insert(plan.inserts.head.rows)
      val beforePublication = s.read(_.head)
      intercept[AssertionError](s.applyPlan(offer, plan, Vector(disposable, other)))
      assertEquals(s.read(_.head), beforePublication)
      s.empty(offer)
      assertEquals(s.applyPlan(offer, plan, batch), offer.expected)
      val range = s.ranges(offer).head
      // Price a second, equal-width source against the rows actually named in the first block.
      val advanced = s.read(_.range(KeyRange(ManifestRows.Stage, index.statements.key(Names.base64(offer.token.source)) + "/", None, 1, reverse = false)).head)
      val charged = ManifestWire.blockCharge(range) + ManifestWire.blockCharge(advanced) + ManifestWire.BlockRowOverhead
      val twin = s.begin("mapTwin", one, restoring = false)
      def at(bytes: Long): AppendPlan = s.read(v => planAppend(index, v, Engines.Units.copy(bytes = bytes), twin.append)(authority))
      assertEquals(at(charged).progress, twin.expected)
      assertEquals(intercept[RetrievalError](at(charged - 1L)).reason, Some(UnavailableReason.CapacityExceeded))
      assertEquals(s.ranges(twin), Vector.empty)
      assertEquals(s.progress(twin), StageProgress.Empty)
      s.write { view => view.put(range.copy(columns = range.columns.copy(s2 = view.record(other)))) }
      assertEquals(intercept[RetrievalError](s.seal(offer)).code, "incomplete-generation")
      assertEquals(s.read(v => index.reads(v).stageStatus(offer.token).verification), None)
    }
  }

  store.test("one full part fits beside its logical continuation; one piece more is refused before a stage or prefix") { db =>
    val raw = db.wire()
    var measuring = false
    var replies = Vector.empty[Int]
    val wire = new RecordingWire(r => {
      val answer = raw.send(r)
      if (measuring && r.query.exists(_._1 == "param_stage")) replies :+= answer.body.length
      answer
    })
    session(db, wire) { s =>
      val n = ManifestWire.PartPieces
      val body = "a" * 1024
      val data = Vector.tabulate(n + 1)(i => one.head.copy(chunk = InputChunk.withSegments(s"piece-$i", body, provenance, Vector("alpha"))))
      val large = s.begin("over", data, restoring = false)
      val sent = wire.requests.size
      assertEquals(intercept[RetrievalError](s.plan(large)).reason, Some(UnavailableReason.CapacityExceeded))
      assert(!wire.requests.drop(sent).map(named).exists(x => x == "block" || x == "staged INSERT"))
      s.empty(large)
      val pair = ProjectionAttribute(field, AttributeValue("\u0001" * 6800))
      val offer = s.begin("fits", data.take(n), restoring = false, pairs = Vector(pair))
      val pairBytes = s.read(_.range(KeyRange(ManifestRows.PairPage, index.statements.prefix, None, 1, reverse = false)).map(ManifestWire.charge).head)
      val plan = s.plan(offer)
      val narrow = s.read { view => intercept[RetrievalError](planAppend(index, view, Engines.Units.copy(rows = 2), offer.append)(authority)) }
      assertEquals(narrow.reason, Some(UnavailableReason.CapacityExceeded))
      val start = wire.requests.size
      val batch = s.stage(plan)
      val inserted = wire.requests.drop(start).filter(named(_) == "staged INSERT").map(_.body.length)
      measuring = true
      assertEquals(s.applyPlan(offer, plan, batch), offer.expected)
      measuring = false
      assertEquals(replies.size, batch.size)
      val commit = wire.commits.last
      def changedRows(): Vector[Row] = s.read { v => db.rows(s"SELECT kind,key FROM control WHERE seq=${v.head} AND kind != 'commit'").map(r => v.get(r.text("kind"), r.text("key")).get) }
      val rows = changedRows()
      assert(s.seal(offer).sealedVersion)
      s.unit(_.installStage(offer.token)(authority))
      val switches = ManifestSwitchBudget.forUnit(Engines.Units)
      val switched = changedRows()
      val charged = plan.inserts.flatMap(p => p.rows.map(stagedBytes(_, p.namespace, p.source))).sum
      println(s"append: pieces=$n, charged part bytes=$charged, payload INSERT bytes=$inserted, mandatory reread answer bytes=$replies; " +
        s"PageBytes=${ManifestWire.PageBytes}, escaped pair row=$pairBytes/${ManifestWire.ControlBytes}, block versions=${rows.size + 1}, " +
        s"charged bytes=${ManifestWire.BlockRowOverhead + rows.map(ManifestWire.blockCharge).sum}, actual block bytes=${commit.body.length}, one switch=${switched.size} rows/${switched.map(ManifestWire.blockCharge).sum} bytes, budget=$switches")
    }
  }
}
