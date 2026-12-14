package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesPreparationJournal.{Journal, Key}
import io.circe.Json
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import ponygirls.clickhouse.{Columns, Fault, FaultProxy, Row as NativeRow, WriteView}
import ponygirls.retrieval.{RetrievalReads, RetrievalUnit, RestoreSpec}
import ponygirls.retrieval.clickhouse.ChronicleTransitionCensus

/** The omission contract's damage and recovery operations on ClickHouse, over the actual joined Archive and held
  * producer of [[ClickHouseHeldProofLegFixture]] (one owned database for each case). The earlier archive, the transition
  * archive, the catalog, the restore preparation and the install are the product's own; this adds only what the leg
  * plants or injects, each in the store's own stored form:
  *
  *  - A damage edits ONE field of the body of the native `HeldRestore` row, keeping its kind, key and every typed column
  *    (the nonce `s1` included). Both ends are witnessed by a handle of an engine of its own, as native rows: the row
  *    captured before equals the product's decoding of it (`original`), the writer's unit finds that exact row before
  *    it writes, the row after is the captured one with the one field changed (a difference of exactly that JSON path), and
  *    the same is read again after the product call. The decoded row is compared too where the canonical decoder accepts
  *    the damage; a damaged life is not canonical, so it is never decoded.
  *  - A published count is edited the same way, in the body of the selected generation's `Gen` row.
  *  - A lost reply is raised at the intended boundary of the real switch unit: before its block exists (inside the unit's
  *    own work, after the withdrawal's index mutation, observed on the handle's retrieval mutations) or after the engine
  *    acknowledged the unit (the handle's `left`). The fixture never answers for the product: it proves that the error
  *    that escaped the engine's work is the one it raised and that no commit was recorded, or that exactly one was.
  *  - A pending writer is a real unit of an engine of its own, held inside its callback after it read the source, with a row
  *    of its own to commit. A read fault is the proxy's: a request of the writer's engine that never reaches the server. */
private[clickhouse] object ClickHouseHeldOmissionLegFixture extends PiecesPreparationContract.Backend with HeldOmissionDamageFixture {
  import ChronicleKinds.{Gen, HeldRestore, Src}
  import ClickHouseHeldProofLegFixture.Archive
  import HeldOmissionDamage.*
  import HeldRestoreJournal.Row

  val forms = List(SpaceForm.Piece)
  val pieceCountSealCursor: Boolean = ClickHouseHeldProofLegFixture.pieceCountSealCursor

  /** The configuration each archive of the running case was started with. */
  private val configs = new ConcurrentHashMap[SessionArchive, Config]()
  private val deployments = new ConcurrentHashMap[SessionArchive, Deployment]()

  def use(config: Config, form: SpaceForm)(work: PiecesPreparationContract.Fixture => Unit): Unit = {
    require(forms.contains(form))
    ClickHouseHeldProofLegFixture.use(config, form)(inner => within(inner, config, work))
  }
  def withAlternate(config: Config, catalog: IndexProfileCatalog)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    ClickHouseHeldProofLegFixture.withAlternate(config, catalog)(inner => within(inner, config, work))
  private def within(inner: PiecesPreparationContract.Fixture, config: Config, work: PiecesPreparationContract.Fixture => Unit): Unit = {
    configs.put(inner.archive, config)
    try work(new Case(inner)) finally { configs.clear(); deployments.clear(); captured.clear() }
  }

  /** The case's fixture: the proof fixture's, except that a transition archive is recorded when it is started, and that a
    * read of the journal and the indexes after a deployment goes through that deployment's units. The earlier archive's
    * pieces reader has the earlier profile: a search through it could not show a restored index of the later one. */
  private final class Case(inner: PiecesPreparationContract.Fixture) extends PiecesPreparationContract.Fixture {
    export inner.{readTransition as _, startTransitionProfile as _, *}
    private val started = new java.util.concurrent.CopyOnWriteArrayList[Archive]()

    def startTransitionProfile(settings: Config): (SessionArchive, Auth) = {
      val result = inner.startTransitionProfile(settings)
      configs.put(result._1, settings)
      started.add(ClickHouseHeldProofLegFixture.archive(result._1))
      result
    }

    def readTransition[A](work: (Journal, RetrievalReads, RetrievalReads, AnyRef) => A): A =
      if (started.isEmpty) inner.readTransition(work)
      else started.get(started.size - 1).units.readSnapshot { (view, _, pieces, heads) =>
        val reading = ClickHousePiecesJournal.read(view)
        val journal = new Journal {
          export reading.{history, latest}
          def openCount(key: Key): Int = outside
          def replacement(key: Key, fill: Boolean, version: String, life: ponygirls.retrieval.Incarnation): Option[PiecesPreparationJournal.Attempt] = outside
          def record(attempt: PiecesPreparationJournal.Attempt, replaced: Option[PiecesPreparationJournal.Attempt]): Unit = outside
          def switched(attempt: PiecesPreparationJournal.Attempt, receipt: PiecesPreparationJournal.Receipt): Unit = outside
        }
        work(journal, pieces, heads, ChronicleTransitionCensus.read(view, Vector(SessionProjection.piecesNamespace, SessionProjection.headsNamespace)))
      }
    private def outside: Nothing = throw new UnsupportedOperationException("not an omission fixture operation")
  }

  // ---- what a case holds of one archive -----------------------------------------------------------------------------

  /** A loss of the real switch reply of the next publication through `Deployment.writer`. */
  private final case class Loss(commit: Boolean, failure: StorageFailure, ended: () => Unit, entered: () => Unit)

  /** What the switch unit's callback did, read at the engine's boundary of the unit: the callback of the engine's own
    * `work` is this wrapper, so what it catches is what escaped the work, and a `left` is only reached after the engine
    * answered the unit. */
  private final class Switching extends UnitSeam {
    @volatile var loss = Option.empty[Loss]
    val escaped = new AtomicReference[Throwable]
    @volatile var commitsAtEntry = -1L
    @volatile var commitsAtLeft = -1L
    @volatile var commits: () => Long = () => -1L
    def arm(next: Loss, counting: () => Long): Unit = {
      require(loss.isEmpty && escaped.get() == null)
      commits = counting; commitsAtEntry = -1L; commitsAtLeft = -1L
      loss = Some(next)
    }
    def disarm(): Unit = { loss = None; escaped.set(null) }
    def unit[A](name: String, work: WriteView => A): WriteView => A =
      if (name != Units.PublishSwitch || loss.isEmpty) work
      else view => {
        commitsAtEntry = commits()
        loss.foreach(_.entered())
        try work(view) catch { case error: Throwable => escaped.set(error); throw error }
      }
    def left(name: String): Unit = if (name == Units.PublishSwitch) loss.filter(_.commit).foreach { l =>
      commitsAtLeft = commits()
      l.ended()
      throw l.failure
    }
  }

  private final class Deployment(val archive: Archive, val config: Config) {
    val lane = new ClickHouseHeldRestoreSwitch(archive.native, archive.units, archive.catalog.preferred)
    val reconcile = new ClickHouseHeldOmissionReconcile(archive.native, archive.units)
    val seam = new Switching
    /** The writer of the omission: a handle of an engine of its own beside the archive's, whose statements pass through a
      * proxy that does nothing until a case arms a fault. */
    private lazy val through: (ponygirls.clickhouse.ClickHouseEngine, FaultProxy) = archive.db.proxied()
    def proxy: FaultProxy = through._2
    lazy val writer: ClickHouseStorage =
      ClickHouseStorage.withHeadWrites(through._1, config, archive.catalog, global, archive.db.limits, seam, None, () => ())
    lazy val units: ClickHouseSearchUnits = writer.searchUnits.get
    /** The plants are written by one engine and witnessed by another, and a pending writer is a third. */
    lazy val planter: ClickHouseStorage = archive.db.storage(archive.db.engine(), config)
    lazy val witnesser: ClickHouseStorage = archive.db.storage(archive.db.engine(), config)
    lazy val holder: ClickHouseStorage = archive.db.storage(archive.db.engine(), config)
    def commits(): Long = archive.db.db.rows("SELECT count() AS n FROM control WHERE kind = 'commit'").head.whole("n")
  }
  private def deployment(a: SessionArchive): Deployment = {
    val h = ClickHouseHeldProofLegFixture.archive(a)
    deployments.computeIfAbsent(a, _ => new Deployment(h, Option(configs.get(a)).getOrElse(fail("an archive of no case of this fixture"))))
  }

  def lane(a: SessionArchive): HeldRestoreSwitch.Lane = deployment(a).lane
  def reconciliation(a: SessionArchive): HeldOmissionReconcile.Lane = deployment(a).reconcile

  // ---- the ordinary switch with a count limit, and its losses -------------------------------------------------------

  /** The next publication of the claim through the real switch and a real preparation with a candidate count limit of
    * none: a successor with pieces omits them. */
  def omit(a: SessionArchive, claim: Claim, rows: ProblemRows): Boolean = {
    val d = deployment(a)
    val preparation = new ClickHousePiecesPreparation(d.writer, d.units, d.archive.catalog)
    new ClickHousePiecesSwitch(d.writer, d.units).publish(claim, rows)(staged => preparation.prepare(claim, staged, 0))
  }

  /** `publish` with the loss of the switch's reply. Before its block: the failure is raised from inside the unit's own
    * work, after the withdrawal changed the index. After it: from the handle's `left`, which the engine reaches only
    * after it answered the unit. In both, `ended` is told at the fault. */
  def lose(a: SessionArchive, commit: Boolean, failure: StorageFailure, ended: () => Unit, entered: () => Unit = () => ())(publish: => Boolean): Boolean = {
    val d = deployment(a)
    var raised = 0
    val told = () => { raised += 1; ended() }
    val pieces = SessionProjection.piecesNamespace
    d.seam.arm(Loss(commit, failure, told, entered), d.commits)
    val outcome =
      try scala.util.Success(
        if (commit) publish
        else d.writer.accountUnits.observingRetrievalMutations { (namespace, operation) =>
          if (namespace == pieces && operation == "purgeManifest" && raised == 0) { told(); throw failure }
        }(publish))
      catch { case error: Throwable => scala.util.Failure(error) }
    try {
      assertEquals(raised, 1)
      if (commit) {
        // The engine answered the unit with its block recorded; only then was the reply lost.
        assertEquals(d.seam.commitsAtLeft, d.seam.commitsAtEntry + 1L)
        assert(d.seam.escaped.get() == null)
      } else {
        // The error that left the engine's work is the one raised, and the unit recorded no block.
        assert(d.seam.escaped.get() eq failure, "the raised failure is not what escaped the unit's work")
        assertEquals(d.commits(), d.seam.commitsAtEntry)
      }
    } finally d.seam.disarm()
    outcome.get
  }

  private val HeldWriterKind = "heldomissionwriter"

  /** A writer of an engine of its own, still inside its unit after it read the source's row, with a row of its own to
    * write: what it commits, if it can, is that row, keyed by the source. */
  def heldWriter(a: SessionArchive, id: UUID)(work: => Unit): Unit = deployment(a).holder.writing { view =>
    assert(view.get(Src.name, Src.key(id)).map(SrcRow.value).exists(_.published.nonEmpty))
    view.put(NativeRow(HeldWriterKind, id.toString, "{}", Columns.empty))
    work
  }
  /** What a handle of another engine finds of the held writer's row. */
  def heldWriterRow(a: SessionArchive, id: UUID): Option[NativeRow] = deployment(a).witnesser.reading(_.get(HeldWriterKind, id.toString))

  /** The next read of the omission writer's engine that opens a snapshot never reaches the server. */
  def faultNextRead(a: SessionArchive): Unit = deployment(a).proxy.arm(FaultProxy.headRead, Fault.DropRequest)
  def unusedFaults(a: SessionArchive): Int = deployment(a).proxy.unused

  // ---- damage of the stored restoration ------------------------------------------------------------------------------

  private final case class Captured(before: NativeRow, after: NativeRow, path: String)
  private val captured = new ConcurrentHashMap[UUID, Captured]()

  private def parsed(text: String): Json = io.circe.parser.parse(text).fold(e => fail(s"a body is not JSON: $e"), identity)

  /** The leaves at which two bodies differ: a path for each, where a value of another type or a missing member is one. */
  private def differences(a: Json, b: Json, path: String = ""): List[String] = (a.asObject, b.asObject) match {
    case (Some(x), Some(y)) => (x.keys.toList ++ y.keys.toList).distinct.flatMap { k =>
      (x(k), y(k)) match {
        case (Some(p), Some(q)) => differences(p, q, s"$path/$k")
        case _ => List(s"$path/$k")
      }
    }
    case _ => (a.asArray, b.asArray) match {
      case (Some(x), Some(y)) if x.size == y.size => x.zip(y).zipWithIndex.flatMap { case ((p, q), i) => differences(p, q, s"$path/$i") }.toList
      case _ => if (a == b) Nil else List(path)
    }
  }

  /** The body with the one field of the damage replaced, and the path of that field. */
  private def damaged(body: Json, damage: HeldOmissionDamage): (Json, String) = {
    val cursor = body.hcursor
    val (done, path) = damage match {
      case MissingReceipt => cursor.downField("receipt").set(Json.Null) -> "/receipt"
      case Birth(revision) => cursor.downField("source").downN(1).set(Json.fromString(revision.toString)) -> "/source/1"
      case Life(epoch) => cursor.downField("receipt").downN(0).downN(0).set(Json.fromLong(epoch)) -> "/receipt/0/0"
      case Metadata(revision) => cursor.downField("receipt").downN(1).downN(2).set(Json.fromString(revision)) -> "/receipt/1/2"
      case OriginPin(_) | AttemptAuthority(_) => fail("the stored restoration derives the origin pin and the target authority from the seal inputs")
    }
    done.top.getOrElse(fail("the field of the damage is not in the stored row")) -> path
  }

  private def stored(d: Deployment, id: UUID): Option[NativeRow] = d.witnesser.reading(_.get(HeldRestore.name, HeldRestore.key(id)))

  /** A birth is an input to the stored seal; its request is that seal rebuilt, by the proof's own rows, over the chosen birth. */
  override def birthRequest(original: Row, binding: HeldPiecesProof.Binding, proof: => HeldPiecesWork.Row): RestoreSpec = {
    val real = proof
    assertEquals(HeldPiecesWork.seal(original.seal.binding, real), original.seal)
    HeldPiecesWork.seal(binding, real).request
  }

  override def witness(archive: SessionArchive, lane: HeldRestoreSwitch.Lane, original: Row, damage: HeldOmissionDamage, expected: Row): () => Unit = {
    val d = deployment(archive)
    val id = original.cursor.session
    // The capture. The row the store holds, read by a handle of an engine of its own, is the one the product decodes to
    // `original`; a row that is not (already damaged, already erased) is no before-image.
    val before = stored(d, id).getOrElse(fail("no stored restoration to damage"))
    assertEquals(parsed(before.body).noSpaces, before.body)
    assertEquals(ClickHouseHeldRestoreRows.current(id, before), original)
    assertEquals(lane.read(id, None)(_.journal.current), Some(original))
    val (body, path) = damaged(parsed(before.body), damage)
    damage match {
      case MissingReceipt => assert(!parsed(before.body).hcursor.downField("receipt").focus.exists(_.isNull), "the receipt to erase was not in the row")
      case Life(epoch) => assertEquals(expected.receipt.map(_.life.epoch), Some(epoch))
      case Metadata(revision) => assertEquals(expected.receipt.map(_.head.metadataRevision), Some(revision))
      case _ => ()
    }
    val after = before.copy(body = body.noSpaces)
    assertNotEquals(after, before)
    assertEquals(differences(parsed(before.body), parsed(after.body)), List(path))
    assertEquals((after.kind, after.key, after.columns), (before.kind, before.key, before.columns))
    require(captured.put(id, Captured(before, after, path)) == null, "an earlier plant is still waiting for its writer")
    () => {
      val seen = stored(d, id).getOrElse(fail("the stored restoration is gone"))
      assertEquals(seen, after)
      assertEquals(differences(parsed(before.body), parsed(seen.body)), List(path))
      assertEquals((seen.kind, seen.key, seen.columns.s1), (before.kind, before.key, before.columns.s1))
      // The canonical decoder refuses a life that is not the target's: never decode the damaged life.
      if (!damage.isInstanceOf[Life]) assertEquals(lane.read(id, None)(_.journal.current), Some(expected))
    }
  }

  def plant(archive: SessionArchive, lane: HeldRestoreSwitch.Lane, original: Row, damage: HeldOmissionDamage): Unit = {
    val d = deployment(archive)
    val id = original.cursor.session
    val plan = Option(captured.remove(id)).getOrElse(fail("a plant without a witnessed before-image"))
    // The writer finds exactly the captured row (key, body, every typed column and so the nonce) and changes it.
    d.planter.writing { view =>
      assertEquals(view.get(HeldRestore.name, HeldRestore.key(id)), Some(plan.before))
      view.put(plan.after)
    }
  }

  // ---- the published count -------------------------------------------------------------------------------------------

  private def generationRow(d: Deployment, id: UUID, selected: UUID): (Option[UUID], Option[NativeRow]) = d.witnesser.reading { view =>
    (view.get(Src.name, Src.key(id)).map(SrcRow.value).flatMap(_.published).map(_.generation), view.get(Gen.name, Gen.key(id, selected)))
  }

  def publishedCount(archive: SessionArchive, id: UUID, generation: UUID): Int = {
    val (pointer, row) = generationRow(deployment(archive), id, generation)
    assertEquals(pointer, Some(generation))
    GenRow.value(row.getOrElse(fail("the selected generation has no row"))).pieces
  }

  /** Only the `pieces` of the selected generation's row, the whole rows compared before and after. */
  def changePublishedCount(archive: SessionArchive, id: UUID, selected: UUID, before: Int, after: Int): Unit = {
    val d = deployment(archive)
    val (pointer, found) = generationRow(d, id, selected)
    assertEquals(pointer, Some(selected))
    val row = found.getOrElse(fail("the selected generation has no row"))
    assertEquals(GenRow.value(row).pieces, before)
    assertEquals(parsed(row.body).noSpaces, row.body)
    val body = parsed(row.body).hcursor.downField("pieces").set(Json.fromInt(after)).top.get
    val changed = row.copy(body = body.noSpaces)
    assertNotEquals(changed, row)
    assertEquals(differences(parsed(row.body), body), List("/pieces"))
    d.planter.writing { view =>
      assertEquals(view.get(Gen.name, Gen.key(id, selected)), Some(row))
      view.put(changed)
    }
    assertEquals(generationRow(d, id, selected), (Some(selected), Some(changed)))
    assertEquals(GenRow.value(changed).pieces, after)
  }
}
