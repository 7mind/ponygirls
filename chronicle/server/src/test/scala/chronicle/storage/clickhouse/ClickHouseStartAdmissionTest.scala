package chronicle.storage.clickhouse

import chronicle.*
import java.lang.management.ManagementFactory
import java.util.UUID
import ponygirls.clickhouse.Engines
import ponygirls.retrieval.{AdmissionEdge, AdmissionPage}

final class ClickHouseStartAdmissionTest extends StartAdmissionContract with ClickHouseAdmissionLoad {
  import ClickHouseSearchAdmission.ReplyBudget

  test("one edge over the start envelope refuses without publishing directory, session, epochs or either namespace") {
    refuses(ClickHouseSearchAdmission.PrefixRows + 1, None)
  }

  test("an admission census above its reply budget refuses whole") {
    refuses(12, Some(ReplyBudget(8 * 1024)))
  }

  private def refuses(edges: Int, budget: Option[ReplyBudget]): Unit = ClickHouseFixture { fixture =>
    val initial = Fixtures.config()
    val prepared = new ClickHouseSearchAdmissionFixture(fixture, Engines.Units)
    val storage = prepared.handle(initial)
    val other = prepared.independent(initial)
    val search = prepared.port(storage, other, initial)
    val auth = prepared.auth(storage, initial)
    prepared.start(storage, initial, _ => ())
    val (session, _) = AccountFixtures.session(auth, "b")
    storage.writing { view =>
      Vector.fill(edges)(UUID.randomUUID()).foreach { group =>
        view.put(Sharing.groupRow(group, "a", "legacy"))
        Sharing.transferredMember(group, "a").foreach(view.put)
      }
    }
    def all[A](fetch: (Option[A], Int) => AdmissionPage[A]): Set[A] = {
      val first = fetch(None, AdmissionPage.MaxLimit)
      assertEquals(first.next, None)
      first.rows.toSet
    }
    def image = {
      val control = other.reading { view =>
        (view.head, Epochs.security(view), Epochs.indexing(view), Users.get(view, "a").map(_.login),
          Users.get(view, "b").map(_.enabled), Sharing.groups(view, "a").toSet)
      }
      val facts = search.read { (_, pieces, heads) =>
        Vector(pieces, heads).map(unit => (all(unit.admissionAccounts), all(unit.admissionMemberships)))
      }
      (control, facts, prepared.auth(other, initial).accountSession(session).nonEmpty)
    }
    val before = image
    assert(before._3)
    val changed = initial.copy(users = initial.users.map { user =>
      if (user.id == "a") user.copy(login = "changed-a") else if (user.id == "b") user.copy(enabled = false) else user
    })
    val reports = Vector.newBuilder[String]
    val at = prepared.wire.requests.size
    val meteredAt = prepared.meter.sent.size
    val failure = prepared.observing(storage, (_, _) => (), budget) {
      intercept[StorageFailure](prepared.start(storage, changed, line => { reports += line; () }))
    }
    assertEquals(StorageFailure.code(failure), Some("unit-too-large"))
    assertEquals(reports.result(), Vector.empty[String])
    printCharge(prepared, s"refused ($edges edges)", at, meteredAt)
    assertEquals(image, before)
  }

  private def printCharge(prepared: ClickHouseSearchAdmissionFixture, condition: String, position: Int, meteredAt: Int): Unit = {
    val sent = prepared.wire.requests.drop(position)
    val costs = prepared.meter.sent.drop(meteredAt)
    val blocks = sent.filter(_.query.contains("query" -> "INSERT INTO control FORMAT JSONEachRow"))
    val rows = blocks.iterator.map(_.body.count(_ == '\n'.toByte)).sum
    val bytes = blocks.iterator.map(_.body.length.toLong).sum
    val charge = prepared.lastCharge
    println(s"ClickHouse start admission $condition: ${charge.prefixes} census prefixes, ${charge.rows} logical rows, ${charge.bytes} charged bytes; " +
      s"${sent.size} statements, ${costs.iterator.map(_.examined).sum} native read rows, " +
      s"${costs.iterator.map(_.readBytes).sum} native read bytes, ${blocks.size} blocks, $rows block rows, $bytes block bytes")
  }

  protected def fixture(initial: Config)(run: Store => Unit): Unit = ClickHouseFixture { fixture =>
    val observer = new Writes
    val prepared = new ClickHouseSearchAdmissionFixture(fixture, Engines.Units)
    val storage = prepared.handle(initial)
    val other = prepared.independent(initial)
    prepared.observing(storage, observer.seen, None) {
      run(new Store {
        val writes = observer
        def start(config: Config, report: String => Unit): Unit = prepared.start(storage, config, report)
        lazy val auth: Auth = prepared.auth(storage, initial)
        val accounts = storage.accounts
        val port = prepared.port(storage, other, initial)
        def epoch: Long = other.security()
        def legacyGroups(owners: Set[String]): Set[AdmissionEdge] = storage.writing { view =>
          val groups = owners.toVector.sorted.map(id => id -> UUID.randomUUID())
          assert(owners.subsetOf(Users.all(view).iterator.map(_.id).toSet))
          groups.foreach { (owner, group) =>
            view.put(Sharing.groupRow(group, owner, "legacy"))
            Sharing.transferredMember(group, owner).foreach(view.put)
          }
          groups.iterator.map((owner, group) => AdmissionEdge(owner, group.toString)).toSet
        }
        override def countedStart(config: Config, condition: String): Unit = {
          val os = ManagementFactory.getOperatingSystemMXBean
          val head = other.reading(_.head)
          val position = prepared.wire.requests.size
          val meteredAt = prepared.meter.sent.size
          val load = os.getSystemLoadAverage
          val began = System.nanoTime()
          try start(config, _ => ()) finally {
            printCharge(prepared, condition, position, meteredAt)
            val seconds = (System.nanoTime() - began) / 1e9
            println(f"ClickHouse start admission $condition: $seconds%.3f s; load $load%.2f -> ${os.getSystemLoadAverage}%.2f (1 min)")
          }
          assertEquals(other.reading(_.head) - head, if (condition == "cold") 1L else 0L)
        }
      })
    }
  }
}
