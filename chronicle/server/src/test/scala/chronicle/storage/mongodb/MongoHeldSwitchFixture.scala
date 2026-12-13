package chronicle.storage.mongodb

import chronicle.*
import chronicle.PiecesPreparationJournal.Key
import java.lang.management.ManagementFactory
import java.util.UUID
import ponygirls.mongodb.{MongoStore, ServerSuite}
import ponygirls.retrieval.*
import scala.util.Using

/** Native arrangements of the installation and its succession: a published session in the earlier space whose
  * restore the newer deployment prepares, a second handle on the same database, and test-only damage of the journal
  * (the product journal refuses an illegal rewrite, so none of this goes through it). */
private[mongodb] object MongoHeldSwitchFixture extends munit.Assertions {
  import HeldRestorePreparation.Outcome
  import MongoHeldFixture.*
  import PiecesPreparationContract.{Owner, claim, request, rows}

  /** One session of `size` messages, published in the earlier space without a preparation, the newer deployment
    * started on it. `source` names the session for a later revision. */
  def planted[A](name: String, size: Int = 3)(work: (Case, Claim) => A): A = {
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val start = System.nanoTime()
    try MongoFixture { db =>
      val old = new MongoPiecesFixture.Case(db, config, IndexProfileCatalog.current(config))
      val id = old.archive.ingest(Owner, request(size, None, 0)).sessionId
      val first = claim(old, config)
      assert(old.withoutPreparation(old.archive.publishProblems(first, rows(first, 1, vector))))
      val generation = old.archive.session(Owner, id).view.generationId.get
      val seam = new AfterCommit
      Using.resource(MongoSearchStartup.open(db.db.endpoint, newer, ServerSuite.Limits, Limits.production, seam)) { startup =>
        def resolved() = { val saved = startup.saved(); saved.resolve(EmbeddingResolution.declared(newer, saved.adoption)) }
        val _ = startup.start(resolved(), _ => ())
        startup.storage.direct { direct =>
          for (c <- Vector(MongoHeldPiecesJournal.collection, MongoHeldRestoreJournal.collection)) direct.ensure(c.name, c.indexes)
        }
        work(new Case(db.db.endpoint, old, startup, resolved(), seam, id, generation), first)
      }
    } finally println(f"MongoDB held switch $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }

  /** A second handle on the database, in the newer space unless `space` says otherwise. */
  final class Handle(val storage: MongoStorage, val resolved: MongoSearchStartup.Resolved, catalog: IndexProfileCatalog) {
    def lane: MongoHeldRestoreSwitch = new MongoHeldRestoreSwitch(storage, catalog, resolved)
    def reconcile: MongoHeldOmissionReconcile = new MongoHeldOmissionReconcile(storage)
  }
  def handle[A](c: Case, seam: UnitSeam = UnitSeam.none, prepare: MongoPiecesPreparation.Hooks = MongoPiecesPreparation.Hooks())(work: Handle => A): A = {
    val store = MongoStore.open(c.location, ServerSuite.Limits, "held-switch-handle")
    try {
      val storage = MongoStorage.withSearchUnits(store, newer, catalog, Limits.production, seam, MongoSearchUnits.Hooks.none,
        MongoFilePlacement.Native, prepare)
      val saved = MongoSearchStartup.saved(store)
      val resolved = saved.resolve(EmbeddingResolution.declared(newer, saved.adoption))
      storage.reading(MongoSearchStartup.reopenOn(_, resolved, catalog.preferred))
      work(new Handle(storage, resolved, catalog))
    } finally store.close()
  }

  /** Back in the earlier space: that deployment starts on the database again, and its lane reads the installation. */
  def original[A](c: Case)(work: MongoHeldRestoreSwitch => A): A = {
    val older = IndexProfileCatalog.current(config)
    Using.resource(MongoSearchStartup.open(c.location, config, ServerSuite.Limits)) { startup =>
      def resolved() = { val saved = startup.saved(); saved.resolve(EmbeddingResolution.declared(config, saved.adoption)) }
      val _ = startup.start(resolved(), _ => ())
      work(new MongoHeldRestoreSwitch(startup.storage, older, resolved()))
    }
  }

  def lane(c: Case): MongoHeldRestoreSwitch = new MongoHeldRestoreSwitch(c.storage, catalog, c.resolved)

  def prepared(l: MongoHeldRestoreSwitch, id: UUID): Outcome.Prepared = {
    val writer = new HeldRestoreWriter(l.preparation)
    var out = writer.open(id)
    var steps = 0
    while (out.isInstanceOf[Outcome.More] && steps < 128) {
      val Outcome.More(at) = out: @unchecked
      out = writer.advance(at, width)
      steps += 1
    }
    out match {
      case done: Outcome.Prepared =>
        assertEquals(new HeldRestoreWriter(l.preparation).open(id), done)
        done
      case other => fail(s"expected a prepared restoration, got $other")
    }
  }

  class Forward(val real: HeldRestoreSwitch.Lane) extends HeldRestoreSwitch.Lane {
    def preparation: HeldRestoreWork.Lane = real.preparation
    def write[A](id: UUID)(work: (HeldRestoreWork.Scope, Option[String]) => A): A = real.write(id)(work)
    def read[A](id: UUID, ended: Option[String])(work: HeldRestoreSwitch.Read => A): A = real.read(id, ended)(work)
  }
  /** Replay and recognition must not enter the switching writer. */
  def readonly(l: HeldRestoreSwitch.Lane): HeldRestoreSwitch = new HeldRestoreSwitch(new Forward(l) {
    override def write[A](id: UUID)(work: (HeldRestoreWork.Scope, Option[String]) => A): A = throw new AssertionError("replay entered the switching writer")
  })
  /** The writer's unit takes effect or is rolled back, and its caller is told the reply is lost either way. */
  def lost(l: HeldRestoreSwitch.Lane, commit: Boolean, failure: Throwable, between: () => Unit = () => ()): HeldRestoreSwitch.Lane = new Forward(l) {
    override def write[A](id: UUID)(work: (HeldRestoreWork.Scope, Option[String]) => A): A = {
      val rollback = new IllegalStateException("roll back this switch")
      try real.write(id) { (s, x) => val answer = work(s, x); if (!commit) throw rollback; answer }
      catch { case e: IllegalStateException if e eq rollback => () }
      between()
      throw failure
    }
  }

  def read[A](l: HeldRestoreSwitch.Lane, id: UUID)(work: HeldRestoreSwitch.Read => A): A = l.read(id, None)(work)
  def row(l: HeldRestoreSwitch.Lane, id: UUID): Option[HeldRestoreJournal.Row] = read(l, id)(_.journal.current)
  def head(c: Case): Option[ManifestHead] = c.index(_.manifestHead(c.id.toString))
  def stage(c: Case, token: StageToken): StageStatus = c.index(_.stageStatus(token))

  /** What an installation must leave alone: the publication, its pointer, the ordinary journal and the heads. */
  def unaffected(c: Case): (Option[Option[PublishedGeneration]], Option[PublishedScope], Vector[PiecesPreparationJournal.Attempt], Option[ManifestHead]) =
    c.storage.searchUnits.get.readForVerify { (unit, native, _, heads) =>
      (Sources.get(unit, c.id).map(_.published), Published.get(unit, c.id), MongoPiecesJournal.read(native).history(Key(c.id, c.key)),
        heads.manifestHead(c.id.toString))
    }

  /** The next revision of the session, claimed by the deployment that serves `storage`. */
  def successor(storage: MongoStorage, first: Claim, size: Int, previous: Int): Claim = {
    val _ = storage.ingest(Owner, request(size, Some(first.snapshot.source), previous))
    val next = storage.claim(Set(newer.profile), ClaimScope.Owner(Owner), 300).getOrElse(fail("no claim for the successor"))
    assertEquals(next.revision, previous + 1)
    next
  }
  /** The newer space has four dimensions. */
  val successorVector: List[Double] = List(3d, 4d, 0d, 0d)

  /** The ordinary publication of a successor; a refusal is told with its detail, then passed on as it is. */
  def publish(storage: MongoStorage, claim: Claim, vectors: ProblemRows): Boolean =
    try storage.publishProblems(claim, vectors) catch {
      case e: DomainError => println(s"held switch publication of revision ${claim.revision} refused: ${e.code}: ${e.detail}"); throw e
    }
  def pointer(storage: MongoStorage, id: UUID): UUID = storage.session(Owner, id).view.generationId.get

  /** The row of the held journal, rewritten natively: `change` sees what the journal stores and replaces it. */
  def damage(c: Case)(change: HeldRestoreJournal.Row => HeldRestoreJournal.Row): Unit = c.storage.writing { unit =>
    val rows = MongoHeldRestoreJournal.collection.in(unit)
    val id = Keys.of(Keys.id(c.id), Keys.text("current"))
    rows.put(MongoHeldRestoreRows.document(id, change(MongoHeldRestoreRows.read(rows.get(id).get))))
  }
  /** The same attempt sealed over another binding, as the journal reconstructs a seal from a binding. */
  def rebound(r: HeldRestoreJournal.Row, b: HeldPiecesProof.Binding): HeldRestoreJournal.Row = {
    val seal = HeldPiecesWork.seal(b, HeldPiecesWork.Row(HeldPiecesJournal.Cursor(b.source.session, r.seal.attempt, 0L, HeldPiecesJournal.Phase.Seal),
      b.source.generation, "", 0L, StageProgress(b.count, r.seal.request.held.contentDigest), r.seal.pairs, "", 0, true, None))
    r.copy(seal = seal, effective = seal.request.copy(target = seal.request.target.copy(replaces = r.effective.target.replaces)))
  }

  /** The ordinary publication's switch unit, lost after it was rolled back (`rollback`) or after it committed (`lose`). */
  final class SwitchSeam extends UnitSeam {
    var rollback = false
    var lose = false
    var after: () => Unit = () => ()
    val failure: Throwable = StorageFailure(StorageFailureClass.OutcomeUnknown, None, new RuntimeException("lost ordinary switch reply"))
    def unit[A](name: String, work: ponygirls.mongodb.WriteUnit => A): ponygirls.mongodb.WriteUnit => A =
      if (name == Units.PublishSwitch && rollback) unit => { val _ = work(unit); rollback = false; throw failure } else work
    def left(name: String): Unit = if (name == Units.PublishSwitch && lose) { lose = false; after(); throw failure }
    def part(part: StagedPart): Unit = ()
  }
}
