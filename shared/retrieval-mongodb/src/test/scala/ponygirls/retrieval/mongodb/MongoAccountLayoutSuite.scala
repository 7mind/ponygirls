package ponygirls.retrieval.mongodb

import java.time.Clock
import ponygirls.auth.{IndexingChoice, IndexingPolicy, IndexingPreferences, IndexingService}
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.ServerSuite
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.{Claiming, ControlledFixtures, IndexUnderTest}

/** Preferences written by the account adapter, read through the layout it publishes for a service to wire. */
final class MongoAccountLayoutSuite extends ServerSuite {
  // The claims of this suite's cases are made in a unit of work of the caller, as before the store had a call of its own.
  private given Claiming = Claiming.InUnit
  import ControlledFixtures.{modes, profile, query, source, vector}
  private val service = IndexingService.Haystack
  private val policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
  database.test("account preferences control visibility, due work and the claim fence at the reader's snapshot") { db =>
    val store = db.store()
    val writer = db.store()
    MongoAccounts.initialize(store)
    MongoRetrieval.prepare(store)
    val layout = MongoAccounts.preferenceDocuments(service, policy)
    val adapter = new MongoRetrieval("accounts-layout", Some(profile), CandidatePolicy.candidatesPerLeg, Some(layout), RetrievalLimits.production)
    val index = new IndexUnderTest(adapter.units(store))
    def change(set: IndexingPreferences => Any): Unit = {
      writer.write(view => MongoAccounts.writing(view, Clock.systemUTC(), identity)(accounts => set(accounts.indexing(service, policy))))
      ()
    }
    def found(mode: RetrievalMode): (List[(String, String)], Long) = {
      val page = index.search(query(mode))
      (page.hits.map(hit => (hit.id, hit.version)), page.pending)
    }
    val (author, other) = ("account\u0000/α of any text", "account/other")
    def item(version: String, text: String): SourceProjection = source("item", text, Set("reader")).copy(version = version, owners = Set(author))
    // No row of the account: the service's default allows.
    index.put(item("version-1", "alpha first"))
    index.put(source("beside", "alpha beside", Set("reader")).copy(owners = Set(other)))
    index.publishAll()
    modes.foreach(mode => assertEquals(found(mode), (List("beside" -> "version-1", "item" -> "version-1"), 0L), mode))

    // The account opts out: its source is found in no mode and counted nowhere; the other account's is.
    change(_.setChoice(author, IndexingChoice.Disable))
    modes.foreach { mode =>
      assertEquals(found(mode), (List("beside" -> "version-1"), 0L), mode)
      assertEquals((index.visible(query(mode), "item"), index.visible(query(mode), "beside")), (false, true), mode)
    }
    // A head projected meanwhile is parked, and no job of it is due.
    index.put(item("version-2", "alpha second"))
    assertEquals(index.claim(), None)

    // At the unit's snapshot: a unit that opened before the account opted in again answers from the state it opened
    // at, before and after that commit; the next unit finds the source.
    val (before, after) = store.read { view =>
      val reads = adapter.reads(view)
      val earlier = reads.search(query(RetrievalMode.Lexical), None).hits.map(_.id)
      change(_.setChoice(author, IndexingChoice.Enable))
      (earlier, reads.search(query(RetrievalMode.Lexical), None).hits.map(_.id))
    }
    assertEquals((before, after), (List("beside"), List("beside")))
    assertEquals(found(RetrievalMode.Lexical), (List("beside" -> "version-1", "item" -> "version-2"), 0L))
    assertEquals(found(RetrievalMode.Semantic), (List("beside" -> "version-1", "item" -> "version-1"), 1L))

    // And inside one unit: the index reads a preference the same unit wrote.
    val inside = store.write { view =>
      MongoAccounts.writing(view, Clock.systemUTC(), history => history)(_.indexing(service, policy).setChoice(author, IndexingChoice.Disable))
      val hidden = adapter.on(view).search(query(RetrievalMode.Lexical), None).hits.map(_.id)
      MongoAccounts.writing(view, Clock.systemUTC(), history => history)(_.indexing(service, policy).setChoice(author, IndexingChoice.Enable))
      (hidden, adapter.on(view).search(query(RetrievalMode.Lexical), None).hits.map(_.id))
    }
    assertEquals(inside, (List("beside"), List("beside", "item")))

    // The job is due again, under the fence of the rows' epochs: a change of the preference, even back, ends the claim.
    val claim = index.claim().get
    assertEquals((claim.sourceId, claim.version), ("item", "version-2"))
    change(_.setChoice(author, IndexingChoice.Disable))
    change(_.setChoice(author, IndexingChoice.Enable))
    assertEquals(intercept[RetrievalError](index.unit(_.accept(claim, 0, List(vector)))).code, "stale-claim")
    index.publishAll()
    assertEquals(found(RetrievalMode.Semantic), (List("beside" -> "version-1", "item" -> "version-2"), 0L))

    // An administrator's override is before the account's choice (the layout's first two cases), and returns to it.
    change(_.setOverride(author, IndexingChoice.Disable))
    modes.foreach(mode => assertEquals(found(mode), (List("beside" -> "version-1"), 0L), mode))
    change(_.setOverride(author, IndexingChoice.Inherit))
    modes.foreach(mode => assertEquals(found(mode), (List("beside" -> "version-1", "item" -> "version-2"), 0L), mode))
  }
}
