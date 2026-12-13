package chronicle.storage.clickhouse

import chronicle.*
import chronicle.HeldRestorePreparation.Outcome
import java.util.UUID
import ponygirls.clickhouse.ClickHouseEngine
import ponygirls.retrieval.StageToken

private[clickhouse] object ClickHouseHeldInstallFixture {
  import ClickHousePiecesFillFixtures.{Owner, World}

  final class Earlier(val fixture: ClickHouseFixture, val world: World) {
    val config = world.config.copy(embedding = world.config.embedding.copy(model = "restore deployment"))
    val deployed = IndexProfileCatalog.current(config).preferred
    world.storage.registerProfiles(List(deployed))
    val storage = handle(fixture.engine())
    val units = new ClickHouseSearchUnits(storage, deployed)
    def handle(engine: ClickHouseEngine, seam: UnitSeam = UnitSeam.none): ClickHouseStorage = fixture.storage(engine, config, fixture.limits, seam)
    def lane(on: ClickHouseStorage = storage): ClickHouseHeldRestoreSwitch =
      new ClickHouseHeldRestoreSwitch(on, new ClickHouseSearchUnits(on, deployed), deployed)
    def seal(id: UUID, on: ClickHouseHeldRestoreSwitch = lane()): Outcome.Prepared = {
      var result = on.preparation.open(id)
      var left = 40
      while (result.isInstanceOf[Outcome.More] && left > 0) {
        result = on.preparation.advance(result.asInstanceOf[Outcome.More].cursor, 128)
        left -= 1
      }
      result match {
        case p: Outcome.Prepared => p
        case other => throw new AssertionError(s"expected a sealed handoff, got $other")
      }
    }
    def row(id: UUID) = storage.reading(v => ClickHouseHeldRestoreJournal.read(v, id).current)
    def point(id: UUID) = units.readSnapshot((_, _, ix, _) => PiecesSwitch.point(ix, id.toString))
    def status(t: StageToken) = units.readSnapshot((_, _, ix, _) => ix.stageStatus(t))
  }

  def world(f: ClickHouseFixture): World = new World(f, f.engine(), new UnitGate)

  final class Succession(f: ClickHouseFixture) {
    val w = world(f)
    val root = w.request(1, None, 0, "held predecessor")
    val first = w.claim(root)
    require(w.storage.publishProblems(first, new SyntheticRows(first, 1, 1, w.config.embedding.dimensions)))
    val old = w.key(first.sessionId)
    val e = new Earlier(f, w)
    val handoff = e.seal(old.session)
    val receipt = new HeldRestoreSwitch(e.lane()).install(handoff)
    def next(previous: Claim, count: Int, title: String): (Claim, ProblemRows) = {
      val c = w.claim(w.request(count, Some(root.source), previous.revision, title))
      c -> new SyntheticRows(c, 1, count, w.config.embedding.dimensions)
    }
    def job(claim: Claim): chronicle.api.JobState = w.storage.reading { view =>
      val kind = ChronicleKinds.Job
      JobRows.value(kind, view.get(kind.name, kind.key(claim.jobId)).get.body).state
    }
    def candidate(claim: Claim): PiecesPreparationJournal.Key = w.storage.reading { view =>
      val s = SGenRow.value(view.get(ChronicleKinds.SGen.name, SGenRow.key(claim.jobId, claim.runId)).get)
      PiecesPreparationJournal.Key(claim.sessionId, s.generation)
    }
    def ordinary(claim: Claim, rows: ProblemRows, limit: Int, on: ClickHouseStorage = w.storage): Boolean = {
      val units = w.search(on)
      val prep = new ClickHousePiecesPreparation(on, units, w.catalog)
      new ClickHousePiecesSwitch(on, units).publish(claim, rows)(prep.prepare(claim, _, limit))
    }
  }
}
