package ponygirls.retrieval.mongodb

import ponygirls.mongodb.ServerSuite
import ponygirls.retrieval.*

final class MongoAdmissionReadSuite extends ServerSuite {
  private def handle(namespace: String): MongoRetrieval =
    new MongoRetrieval(namespace, None, CandidatePolicy.candidatesPerLeg, None, RetrievalLimits.production)

  database.test("admission seeks compare full encoded ids, including keys with a common encoded prefix") { db =>
    val store = db.store()
    MongoRetrieval.prepare(store)
    val index = handle("abc")
    val beside = handle("abcd") // The namespace's encoding extends that of abc, but not its delimited prefix.
    val high = "\uffff" // Base64url starts with 7, so this sorts before the ASCII account abc.
    val accounts = Vector(high, "abc", "abcd")
    val edges = Vector(AdmissionEdge(high, "abc"), AdmissionEdge("abc", high), AdmissionEdge("abc", "abc"),
      AdmissionEdge("abc", "abcd"), AdmissionEdge("abcd", "abc"))
    store.write { unit =>
      val view = index.on(unit)
      accounts.reverseIterator.foreach(view.setAdmissionEnabled(_, true))
      edges.reverseIterator.foreach(edge => view.setAdmissionMembership(edge.account, edge.group, true))
      beside.on(unit).setAdmissionEnabled("abc", true)
      beside.on(unit).setAdmissionMembership("abc", "abc", true)
    }
    store.read { unit =>
      val view = index.reads(unit)
      assertEquals(view.admissionAccounts(None, 2), AdmissionPage(accounts.take(2), Some("abc")))
      assertEquals(view.admissionAccounts(Some("abc"), 2), AdmissionPage(accounts.drop(2), None))
      assertEquals(view.admissionMemberships(None, 3), AdmissionPage(edges.take(3), Some(edges(2))))
      assertEquals(view.admissionMemberships(Some(edges(2)), 3), AdmissionPage(edges.drop(3), None))
      assertEquals(view.admissionMemberships(Some(AdmissionEdge("abc", "abce")), 3), AdmissionPage(edges.takeRight(1), None))
    }
  }

  database.test("admission pages stop at the byte bound rather than the row limit") { db =>
    val store = db.store()
    MongoRetrieval.prepare(store)
    val index = handle("admission-bytes")
    val keyBytes = RetrievalChecks.MaxSourceIdBytes
    val pageAccounts = AdmissionPage.MaxKeyBytesPerPage / keyBytes
    val pageEdges = AdmissionPage.MaxKeyBytesPerPage / (2 * keyBytes)
    val accounts = Vector.tabulate(pageAccounts + 1)(i => f"$i%04d" + "é" * ((keyBytes - 4) / 2))
    val group = "g" * keyBytes
    store.write { unit =>
      val view = index.on(unit)
      accounts.foreach { account =>
        view.setAdmissionEnabled(account, true)
        view.setAdmissionMembership(account, group, true)
      }
    }
    store.read { unit =>
      val view = index.reads(unit)
      val sorted = accounts.sortBy(Keys.base64)
      val edges = sorted.map(AdmissionEdge(_, group))
      val limit = AdmissionPage.MaxLimit
      val enabled = view.admissionAccounts(None, limit)
      assertEquals(enabled, AdmissionPage(sorted.take(pageAccounts), Some(sorted(pageAccounts - 1))))
      assertEquals(view.admissionAccounts(enabled.next, limit), AdmissionPage(sorted.drop(pageAccounts), None))
      val members = view.admissionMemberships(None, limit)
      assertEquals(members, AdmissionPage(edges.take(pageEdges), Some(edges(pageEdges - 1))))
      val remainder = view.admissionMemberships(members.next, limit)
      assertEquals(remainder, AdmissionPage(edges.slice(pageEdges, 2 * pageEdges), Some(edges(2 * pageEdges - 1))))
      assertEquals(view.admissionMemberships(remainder.next, limit), AdmissionPage(edges.drop(2 * pageEdges), None))
    }
  }

  database.test("both admission reads retain the first page's snapshot across a later commit") { db =>
    val store = db.store()
    val writer = db.store()
    MongoRetrieval.prepare(store)
    val index = handle("admission-snapshot")
    val group = "group"
    def set(view: RetrievalUnit, account: String, present: Boolean): Unit = {
      view.setAdmissionEnabled(account, present)
      view.setAdmissionMembership(account, group, present)
    }
    writer.write { unit =>
      val view = index.on(unit)
      set(view, "a", true)
      set(view, "b", true)
    }
    store.read { unit =>
      val view = index.reads(unit)
      val first = view.admissionAccounts(None, 1)
      assertEquals(first, AdmissionPage(Vector("a"), Some("a")))
      writer.write { change =>
        val write = index.on(change)
        set(write, "b", false)
        set(write, "c", true)
      }
      assertEquals(view.admissionAccounts(first.next, 1), AdmissionPage(Vector("b"), None))
      assertEquals(view.admissionMemberships(Some(AdmissionEdge("a", group)), 1),
        AdmissionPage(Vector(AdmissionEdge("b", group)), None))
    }
    store.read { unit =>
      val view = index.reads(unit)
      assertEquals(view.admissionAccounts(Some("a"), 1), AdmissionPage(Vector("c"), None))
      assertEquals(view.admissionMemberships(Some(AdmissionEdge("a", group)), 1),
        AdmissionPage(Vector(AdmissionEdge("c", group)), None))
    }
  }
}
