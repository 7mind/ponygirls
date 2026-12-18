package chronicle

import chronicle.plugins.{BackgroundLog,IndexingModule}
import distage.ModuleDef
import ponygirls.runtime.CheckedModule

/** The fixture already owns its store, model clients, snapshot admission and permits. Assemble only
  * the resource-free worker bindings here, using the module the serving graph includes. */
private[chronicle] object WorkerFixture {
  def apply(archive: SessionArchive,annotator: ProblemPassageAnnotator,embedder: Embedder,config: Config,profiles: IndexProfileCatalog,
    admission: ModelAdmission,logger: logstage.IzLogger,failureBackoff: Worker.FailureBackoff,snapshots: SnapshotAdmission,
    leases: Worker.Leases=Worker.Leases.production,coolDown: Worker.CoolDown=Worker.CoolDown.production,
    repeats: StoreUnits.Repeats=StoreUnits.Repeats.production): Worker = {
    val graph=(IndexingModule ++ BackgroundLog).overriddenBy(new ModuleDef {
      make[WorkerArchive].fromValue(WorkerArchive(archive))
      make[ProblemPassageAnnotator].fromValue(annotator)
      make[Embedder].fromValue(embedder)
      make[Config].fromValue(config)
      make[IndexProfileCatalog].fromValue(profiles)
      make[ModelAdmission].fromValue(admission)
      make[logstage.IzLogger].fromValue(logger)
      make[Worker.FailureBackoff].fromValue(failureBackoff)
      make[SnapshotAdmission].fromValue(snapshots)
      make[Worker.Leases].fromValue(leases)
      make[Worker.CoolDown].fromValue(coolDown)
      make[StoreUnits.Repeats].fromValue(repeats)
    })
    CheckedModule.wire[Worker](graph)
  }
}
