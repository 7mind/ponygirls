package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID
import java.util.concurrent.CountDownLatch
import com.mongodb.client.model.Filters
import ponygirls.mongodb.{Doc, Query, Stored}

final class MongoAccountAdmissionTest extends AccountAdmissionContract {
  protected def fixture(extra: List[String])(run: Store => Unit): Unit = MongoFixture { fixture =>
    val initial = config(extra)
    val observer = new Writes
    val prepared = new MongoSearchAdmissionFixture(fixture, observer.seen)
    val storage = prepared.handle(initial)
    val other = prepared.independent(initial)
    prepared.start(storage, initial, _ => ())
    run(new Store {
      val setup = initial
      val clock = storage.accountClock
      private val budget = new JobBudget(JobLimits.production, clock)
      val accounts = storage.accounts
      val mutations = storage.mutations
      def authFor(config: Config): Auth = Auth.over(accounts, mutations, config, budget, clock)
      val auth = authFor(setup)
      val archive: SessionArchive = storage
      val port: MongoSearchUnits = prepared.search(storage)
      val profile = port.publicationProfile
      val writes = observer
      def read[A](group: Option[UUID])(work: Reading[A]): A = prepared.search(other).readJoined { (view, account, pieces, heads) =>
        val members = group.fold(Set.empty[String]) { id =>
          val rows = view.in(Sharing.members.name)
          rows.all(Query(Filters.eq("group", id.toString)).projected(ContentRows.only("user")))
            .iterator.map(doc => Stored(Sharing.members.name, doc).text("user")).toSet
        }
        work(account, members, pieces, heads)
      }
      def readerAtSnapshot(thread: Thread, snapshot: CountDownLatch): Unit = await(snapshot)
      def firstLegacyHold(group: UUID, invitation: UUID, step: LegacyStep): Unit = other.reading { view =>
        step match {
          case LegacyStep.InvitationHeld =>
            val row = Stored(Sharing.invites.name, Sharing.invites.in(view).get(invitation.toString).get)
            assertEquals(Sharing.openInvitation(view, invitation, row.text("target")), Some(group))
          case LegacyStep.GroupHeld => assert(Sharing.group(view, group).nonEmpty)
          case other => fail(s"not a first legacy step: $other")
        }
      }
      def waitingForWriter(thread: Thread, winner: Thread, step: LegacyStep): Unit = {
        // Both Auth objects share the same MongoStore. The contender cannot take its snapshot until the
        // winner's commit; unlike PostgreSQL there is no distinct lock for each row.
        def queued: Boolean = {
          val frames = thread.getStackTrace.toVector
          frames.exists(f => f.getClassName == "ponygirls.mongodb.Gate" && f.getMethodName == "run") &&
            frames.exists(f => f.getClassName == classOf[java.util.concurrent.Semaphore].getName && f.getMethodName == "tryAcquire")
        }
        val end = System.nanoTime() + UploadHooks.patience.toNanos
        var waiting = queued
        while (!waiting && thread.isAlive && System.nanoTime() < end) { Thread.onSpinWait(); waiting = queued }
        assert(winner.isAlive && waiting, s"the contender must wait at the store's writer admission before $step")
      }
      def beforeFence[A](run: => A)(pause: () => Unit): A = prepared.beforeFence(run)(pause)
      def expireInvitations(): Unit = storage.writing { view =>
        val invites = Sharing.invites.in(view)
        val open = Query(Filters.eq("accepted", false)).projected(ContentRows.only("_id"))
        val ids = invites.all(open).map(Stored(Sharing.invites.name, _).id)
        val expired = Doc("$set" -> Doc("expires" -> Doc.instant(view.now.minusMillis(1))))
        view.admit(ids.size, ids.size.toLong * (Sharing.invites.entries + 1))
        ids.foreach(id => assert(invites.update(Query.id(id).filter, expired)))
      }
      def epoch: Long = storage.security()
      def deployNext(): Auth = {
        val changed = next(initial)
        val deployed = prepared.handle(changed)
        prepared.start(deployed, changed, _ => ())
        Auth.over(deployed.accounts, deployed.mutations, changed, budget, clock)
      }
      def underDefault[A](enabled: Boolean)(work: SearchUnits => A): A = {
        val changed = initial.copy(indexingPolicy = initial.indexingPolicy.copy(defaultEnabled = enabled))
        work(prepared.search(prepared.independent(changed)))
      }
    })
  }
}
