package chronicle.storage.mongodb

import chronicle.*
import java.util.concurrent.CountDownLatch
import ponygirls.mongodb.{Doc, Query, Stored}

final class MongoSearchUnitsTest extends SearchUnitsContract {
  test("borrowed native units and collection views expire and are confined to the callback thread") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val prepared = new MongoSearchAdmissionFixture(fixture, (_, _) => ())
    val storage = prepared.handle(config)
    prepared.start(storage, config, _ => ())
    val port = prepared.search(storage)
    def refused(call: () => Any): Boolean = scala.util.Try(call()).failed.toOption.exists(_.isInstanceOf[IllegalStateException])
    def probe(view: SearchNative.Reading, more: Vector[() => Any] = Vector.empty): (Vector[Boolean], Vector[() => Any]) = {
      val accounts = view.in(Users.collection.name)
      val _ = view.head // The native runtime caches this value for the unit.
      assert(accounts.get(owner).nonEmpty)
      val operations = Vector[() => Any](() => view.head, () => accounts.get(owner), () => view.in(Users.collection.name)) ++ more
      val (_, worker) = UploadHooks.started("native-search-unit-probe")(operations.map(refused))
      (UploadHooks.outcome(worker), operations)
    }
    val observations = Vector(
      port.readJoined((view, _, _, _) => probe(view)),
      port.readForFill((view, _, _, _) => probe(view)),
      port.writeJoined(MongoSearchUnits.Switches.Facts) { (view, _, _, _) =>
        val accounts = view.in(Users.collection.name)
        probe(view, Vector(() => view.admit(0, 0), () => accounts.update(Query.id(owner).filter, Doc("$set" -> Doc("enabled" -> Doc.flag(false))))))
      })
    val seen = observations.map { (offThread, escaped) => offThread -> escaped.map(refused) }
    assertEquals(seen, observations.map { (_, ops) => Vector.fill(ops.size)(true) -> Vector.fill(ops.size)(true) })
  }}

  registerHeldMaintenance(withHook)

  protected def fixture(run: JointStore => Unit): Unit = withHook((_, _) => (), run)

  private def withHook(afterMutation: (String, String) => Unit, run: JointStore => Unit): Unit = MongoFixture { fixture =>
    val config = Fixtures.config().copy(indexingPolicy = indexing)
    val prepared = new MongoSearchAdmissionFixture(fixture, afterMutation)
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
      private class Rows(view: SearchNative.Reading) extends ReadingRows {
        def revision: Int = Sources.source(view.in(Sources.collection.name).get(session.id.toString).get).head
        def preference = view.preference(owner)
        def memberJoined: Boolean = view.in(Sharing.members.name).get(Sharing.memberKey(session.group, member)).nonEmpty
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
            prepared.advanceSource(view, session.id, session.previous)
          }
          def joinMember(): Unit = {
            val invites = view.in(Sharing.invites.name)
            val row = Stored(Sharing.invites.name, invites.get(session.invitation.toString).get)
            assertEquals(row.text("group"), session.group.toString)
            assertEquals(row.text("target"), member)
            assert(!row.flag("accepted") && row.instant("expires").isAfter(view.now))
            view.admit(3, Sharing.invites.entries + Sharing.members.entries + Epochs.collection.entries)
            view.in(Sharing.members.name).insert(Sharing.memberDocument(session.group, member))
            assert(invites.update(Query.id(session.invitation.toString).filter, Doc("$set" -> Doc("accepted" -> Doc.flag(true)))))
            assert(view.in(Epochs.collection.name).update(Query.id("security").filter, Doc("$inc" -> Doc("value" -> Doc.long(1)))))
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
