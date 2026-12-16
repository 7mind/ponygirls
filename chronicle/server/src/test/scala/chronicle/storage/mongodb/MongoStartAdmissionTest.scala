package chronicle.storage.mongodb

import chronicle.*
import java.lang.management.ManagementFactory
import java.util.UUID
import ponygirls.retrieval.AdmissionEdge

final class MongoStartAdmissionTest extends StartAdmissionContract {
  // The slowest case, 3,000 accounts and 3,000 edges reconciled across pages, completed in 28.5 s of the default 30 s
  // in one batch on a loaded host (15 December 2026; 10.1 s and 10.9 s in two others). Within a tenth of its limit:
  // three times the largest, rounded up to 15 s (Q604). Set by the coordinator.
  override val munitTimeout = scala.concurrent.duration.Duration(90, "s")
  protected def fixture(initial: Config)(run: Store => Unit): Unit = MongoFixture { fixture =>
    val observer = new Writes
    val prepared = new MongoSearchAdmissionFixture(fixture, observer.seen)
    val storage = prepared.handle(initial)
    run(new Store {
      val writes = observer
      def start(config: Config, report: String => Unit): Unit = prepared.start(storage, config, report)
      lazy val auth: Auth = Auth.over(storage.accounts, storage.mutations, initial, new JobBudget(JobLimits.production, storage.accountClock), storage.accountClock)
      val accounts = storage.accounts
      val port = prepared.search(storage)
      def epoch: Long = storage.security()
      def legacyGroups(owners: Set[String]): Set[AdmissionEdge] = storage.writing { view =>
        val groups = owners.toVector.sorted.map(id => id -> UUID.randomUUID())
        assert(owners.subsetOf(Users.all(view).iterator.map(_.id).toSet))
        view.admit(2L * groups.size, groups.size.toLong * (Sharing.groups.entries + Sharing.members.entries))
        Sharing.groups.in(view).insertAll(groups.map((owner, group) => Sharing.groupDocument(group, owner, "legacy")))
        Sharing.members.in(view).insertAll(groups.map((owner, group) => Sharing.memberDocument(group, owner)))
        groups.iterator.map((owner, group) => AdmissionEdge(owner, group.toString)).toSet
      }
      override def countedStart(config: Config, condition: String): Unit = {
        val os = ManagementFactory.getOperatingSystemMXBean
        val head = storage.reading(_.head)
        val load = os.getSystemLoadAverage
        val began = System.nanoTime()
        try start(config, _ => ()) finally {
          val seconds = (System.nanoTime() - began) / 1e9
          println(f"MongoDB start admission $condition: ${writes.recorded.size}%d namespace writes, $seconds%.3f s whole start, load $load%.2f -> ${os.getSystemLoadAverage}%.2f (1 min)")
        }
        assertEquals(storage.reading(_.head) - head, if (condition == "cold") 1L else 0L)
      }
    })
  }
}
