package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID

final class MongoHeldRestoreSwitchContractTest private (backend: MongoHeldMixedBackend) extends HeldRestoreSwitchContract(backend) {
  def this() = this(new MongoHeldMixedBackend)

  protected def lane(a: SessionArchive): HeldRestoreSwitch.Lane=backend.world.deployment(a).switch
  protected def mixedInstall(a: SessionArchive): HeldMixedInstallFixture=backend.world.damage
  protected def ties(a: SessionArchive,generation: UUID,count: Int): Vector[Option[Int]]=Vector.tabulate(count)(Some(_))
  protected def contest(f: PiecesPreparationContract.Fixture,a: SessionArchive,trace: PiecesCarryFixture.Trace,c: Claim): Boolean = {
    val active=backend.world.deployment(a)
    val competing=backend.world.earlier.opened(active.config,active.catalog)
    val _=competing.reading(MongoSearchStartup.reopenOn(_,active.kept,active.catalog))
    f.traceCarry(trace)(competing.publishProblems(c,PiecesPreparationContract.rows(c,2,List(3d,4d,0d))))
  }
  override protected def abortSwitchBeforeSubmit[A](a: SessionArchive,l: HeldRestoreSwitch.Lane,id: UUID)
    (work: (HeldRestoreWork.Scope,Option[String]) => A)(supplied: StorageFailure): Nothing =
    backend.world.deployment(a).submission.abort(l.write(id)(work))(supplied)

  override def munitTestTransforms: List[TestTransform] = super.munitTestTransforms :+
    new TestTransform("MongoDB switch elapsed time and host load",t => t.withBody(() => MongoHeldSwitchContractTiming.timed(t.name)(t.body())))
}

private[mongodb] object MongoHeldSwitchContractTiming {
  def timed[A](name: String)(work: => A): A = {
    val host=java.lang.management.ManagementFactory.getOperatingSystemMXBean
    val load=host.getSystemLoadAverage; val start=System.nanoTime()
    try work finally println(f"MongoDB switch contract $name: ${(System.nanoTime()-start)/1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }
}
