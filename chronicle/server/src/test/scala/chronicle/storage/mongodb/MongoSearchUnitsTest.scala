package chronicle.storage.mongodb

import chronicle.*
import java.util.concurrent.CountDownLatch
import ponygirls.auth.IndexingService
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.ReadUnit

final class MongoSearchUnitsTest extends SearchUnitsContract {
  protected def fixture(run: JointStore => Unit): Unit = MongoFixture { fixture =>
    val config = Fixtures.config().copy(indexingPolicy = indexing)
    val prepared = new MongoSearchAdmissionFixture(fixture, (_, _) => ())
    val storage = prepared.handle(config)
    prepared.start(storage, config, _ => ())
    val other = prepared.independent(config)
    val seeded = seed(storage, storage.mutations)
    run(new JointStore {
      val port: MongoSearchUnits = prepared.search(storage)
      val accounts = other.accounts
      val archive: SessionArchive = storage
      val session: Session = seeded
      val profile = port.publicationProfile
      private class Rows(view: ReadUnit) extends ReadingRows {
        def revision: Int = Sources.get(view, session.id).get.head
        def preference = MongoAccounts.preference(view, IndexingService.Chronicle, owner)
        def memberJoined: Boolean = Sharing.isMember(view, session.group, member)
      }
      def read[A](work: Reader[A]): A = readOn(port)(work)
      def readFromAnotherHandle[A](work: Reader[A]): A = readOn(prepared.search(other))(work)
      private def readOn[A](handle: MongoSearchUnits)(work: Reader[A]): A = handle.readJoined { (view, account, pieces, heads) =>
        work(new Rows(view), account, pieces, heads)
      }
      def write[A](work: Writer[A]): A = port.writeJoined(MongoSearchUnits.Switches.Pair) { (view, account, pieces, heads) =>
        work(new Rows(view) with WritingRows {
          def switchRevision(): Unit = {
            view.admit(1, Sources.collection.entries)
            Sources.advance(view, session.id, session.previous)
          }
          def joinMember(): Unit = {
            Check(Sharing.openInvitation(view, session.invitation, member).contains(session.group), "test", "fixture invitation is not open")
            view.admit(3, Sharing.invites.entries + Sharing.members.entries + Epochs.collection.entries)
            Sharing.add(view, session.group, member)
            Sharing.accept(view, session.invitation)
            Epochs.secure(view, 1)
            AccountAdmission.Fact.Membership(member, session.group, true).write(pieces)
            AccountAdmission.Fact.Membership(member, session.group, true).write(heads)
          }
        }, account, pieces, heads)
      }
      def observerAtBoundary(thread: Thread, inSnapshot: CountDownLatch): Unit = await(inSnapshot)
      def pauseBeforeFence[A](work: Reader[A])(hold: () => Unit): A = prepared.beforeFence(read(work))(hold)
    })
  }
}
