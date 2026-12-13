package chronicle

import chronicle.storage.memory.{MemoryArchive,MemoryStorage,MemoryVectorForm}
import java.time.Clock
import java.util.UUID
import ponygirls.retrieval.AdmissionEdge

final class MemoryStartAdmissionTest extends StartAdmissionContract {
  protected def fixture(initial: Config)(run: Store => Unit): Unit = {
    val catalog=IndexProfileCatalog.current(initial)
    val clock=Clock.systemUTC()
    val observer=new Writes
    val archive=new MemoryArchive(initial,catalog,clock,MemoryVectorForm.Text) {
      override protected def afterSearchMutation(ns: String,op: String): Unit = observer.seen(ns,op)
    }
    val budget=new JobBudget(JobLimits.production,clock)
    val storage=new MemoryStorage(archive,initial,catalog,clock,UploadPolicy.production,RawStream.Policy.production.epochWindowBytes,budget)
    run(new Store {
      def start(config: Config,report: String => Unit): Unit = storage.lifecycle.start(ArchiveDeclaration.of(config,catalog),report)
      def auth: Auth = storage.auth
      def accounts: AccountUnits = storage.accounts
      def port: SearchUnits = storage.searchUnits
      def epoch: Long = storage.epochs.security()
      val writes=observer
      // An earlier release could have created groups without writing the index.
      def legacyGroups(owners: Set[String]): Set[AdmissionEdge] = archive.locked {
        owners.map { owner =>
          val group=UUID.randomUUID()
          archive.owned.create(group,owner,"legacy")
          AdmissionEdge(owner,group.toString)
        }
      }
    })
  }
}
