package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.{Failure, Result}
import java.util.UUID
import java.util.concurrent.CountDownLatch
import ponygirls.clickhouse.Engines
import ponygirls.retrieval.AdmissionEdge

final class ClickHouseAccountAdmissionTest extends AccountAdmissionContract with ClickHouseAdmissionLoad {
  // The limit of this leg (owner decisions Q600 and Q604; set by the coordinator, not by the unit): the unchanged
  // contract case "delete drains the real member set, not the group display page; full and expired invites write
  // nothing" completed in 81.40 s at a host load of 29 to 72 and was cut at the contract's own 90 seconds after
  // 97.31 s at a load of 55 to 44. About three times the largest measured time is this store's leg bound.
  override val munitTimeout = ClickHouseAdapter.LegBound
  test("admission intents inside a failed receipt are discarded before a different receipt commits") { fixture(Nil) { f =>
    val dropped = UUID.randomUUID()
    val kept = UUID.randomUUID()
    val failed = UUID.randomUUID()
    val successful = UUID.randomUUID()
    val digest = "synthetic digest"
    val refused = DomainError("conflict", "refuse receipt callback")
    val result = Result.Error(Failure("conflict", "kept receipt result"))
    f.writes.clear()
    val receipt = f.mutations.mutate("a") { unit =>
      val error = intercept[DomainError](unit.receipted(failed, digest, None) {
        unit.created(dropped, "dropped")
        throw refused
      })
      assertEquals(error.code, refused.code)
      unit.receipted(successful, digest, None) {
        unit.created(kept, "kept")
        result
      }
    }
    assertEquals(receipt, Receipted(result, false, None))
    assertEquals(intercept[DomainError](f.mutations.receipt("a", failed)).code, "not-found")
    assertEquals(f.mutations.groups("a").groups.map(_.id), List(kept))
    assertEquals(f.mutations.mutate("a")(_.receipted(successful, digest, None)(fail("replayed execute"))), Receipted(result, true, None))
    assertEquals(f.writes.calls.size, 2)
    f.read(None) { (_, _, pieces, heads) =>
      assertEquals(Vector(pieces, heads).map(_.admissionMemberships(None, 10).rows),
        Vector.fill(2)(Vector(AdmissionEdge("a", kept.toString))))
    }
  }}

  protected def fixture(extra: List[String])(run: Store => Unit): Unit = ClickHouseFixture { fixture =>
    val initial = config(extra)
    val observer = new Writes
    val prepared = new ClickHouseSearchAdmissionFixture(fixture, Engines.Units)
    val storage = prepared.handle(initial)
    val other = prepared.independent(initial)
    val waiting = ClickHouseAccountHooks.waiting(prepared.engine)
    prepared.observing(storage, observer.seen, None) {
      prepared.start(storage, initial, _ => ())
      run(new Store {
        val setup = initial
        val clock = prepared.clock
        val accounts = storage.accounts
        val mutations = storage.mutations
        def authFor(config: Config): Auth = prepared.auth(storage, config)
        val auth = authFor(setup)
        val archive: SessionArchive = storage
        val port = prepared.port(storage, other, initial)
        val profile = prepared.search(storage).publicationProfile
        val writes = observer
        def read[A](group: Option[UUID])(work: Reading[A]): A = prepared.reader(other, initial, () => ()).readJoined { (view, account, pieces, heads) =>
          val members = group.fold(Set.empty[String])(id => Sharing.members(view, id).toSet)
          work(account, members, pieces, heads)
        }
        def readerAtSnapshot(thread: Thread, snapshot: CountDownLatch): Unit = await(snapshot)
        def firstLegacyHold(group: UUID, invitation: UUID, step: LegacyStep): Unit = other.reading { view =>
          step match {
            case LegacyStep.InvitationHeld => assert(Sharing.invitation(view, invitation).exists(row => row.group == group && row.open(view.stamp)))
            case LegacyStep.GroupHeld => assert(Sharing.group(view, group).nonEmpty)
            case other => fail(s"not a first legacy step: $other")
          }
        }
        def waitingForWriter(thread: Thread, winner: Thread, step: LegacyStep): Unit = {
          assert(UploadHooks.await(waiting() > 0 || !thread.isAlive) && waiting() == 1 && winner.isAlive,
            s"the contender must wait in the writer queue before $step")
        }
        def beforeFence[A](run: => A)(pause: () => Unit): A = prepared.beforeFence(run)(pause)
        def expireInvitations(): Unit = storage.writing { view =>
          val kind = ChronicleKinds.Invite
          def expire(after: Option[String]): Unit = {
            val page = view.range(kind.page()(after, Users.PageRows))
            page.foreach { row =>
              val key = Stored.id(kind, row.key)
              Sharing.invitation(view, key).filter(_.open(view.stamp)).foreach(Sharing.expire(view, _))
            }
            if (page.size == Users.PageRows) expire(Some(page.last.key))
          }
          expire(None)
        }
        def epoch: Long = other.security()
        def deployNext(): Auth = {
          val changed = next(initial)
          val deployed = prepared.handle(changed)
          prepared.start(deployed, changed, _ => ())
          prepared.auth(deployed, changed)
        }
        def underDefault[A](enabled: Boolean)(work: SearchUnits => A): A = {
          val changed = initial.copy(indexingPolicy = initial.indexingPolicy.copy(defaultEnabled = enabled))
          work(prepared.reader(prepared.independent(changed), changed, () => ()))
        }
      })
    }
  }
}
