package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.time.Clock
import ponygirls.auth.{IndexingChoice, IndexingPolicy, IndexingPreferences, IndexingService}
import ponygirls.auth.clickhouse.{ClickHouseAccounts, IndexingPreferenceLayout}
import ponygirls.clickhouse.{Engines, ServerSuite}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.{Claiming, ControlledFixtures, IndexUnderTest}

/** The index over the preference rows of the account adapter itself (`shared/service-auth-clickhouse`): written through
  * that adapter's `IndexingPreferences`, read by the index through the layout that adapter publishes
  * (`IndexingPreferenceLayout`), exactly as a service wires the two. The only test of this module that knows the
  * account adapter; the index's main code does not. */
final class ClickHouseAccountLayoutSuite extends ServerSuite {
  // The claims of this suite's cases are made in a unit of work of the caller, as before the store had a call of its own.
  private given Claiming = Claiming.InUnit
  import ControlledFixtures.{modes, profile, query, source, vector}
  private val service = IndexingService.Haystack
  private val policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
  /** What a service passes the index: the published values as they are. */
  private val layout = PreferenceRows(IndexingPreferenceLayout.Kind, IndexingPreferenceLayout.prefix(service), IndexingPreferenceLayout.key, IndexingPreferenceLayout.Enabled,
    IndexingPreferenceLayout.Epoch, policy.defaultEnabled)

  store.test("over the account adapter's own preference rows and its published layout: a source of an account that opted out is not found, and is found again once the account opts in, each at the snapshot of the unit that asks; its job is due and its claim fenced by the same rows") { db =>
    val adapter = new ClickHouseRetrieval("accounts-layout", Some(profile), CandidatePolicy.candidatesPerLeg, Some(layout))
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(adapter.tables)).use { engine =>
      IO.blocking {
        val index = new IndexUnderTest(adapter.units(engine))
        // A change of a preference as the account adapter makes it, in a unit of the engine of its own.
        def change(owner: String)(set: IndexingPreferences => Any): Unit =
          engine.write(view => ClickHouseAccounts.writing(view, Clock.systemUTC(), history => history)(accounts => set(accounts.indexing(service, policy)))).unsafeRunSync()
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
        change(author)(_.setChoice(author, IndexingChoice.Disable))
        modes.foreach { mode =>
          assertEquals(found(mode), (List("beside" -> "version-1"), 0L), mode)
          assertEquals((index.visible(query(mode), "item"), index.visible(query(mode), "beside")), (false, true), mode)
        }
        // A head projected meanwhile is parked, and no job of it is due.
        index.put(item("version-2", "alpha second"))
        assertEquals(index.claim(), None)

        // At the unit's snapshot: a unit that opened before the account opted in again answers from the state it opened
        // at, before and after that commit; the next unit finds the source.
        val (before, after) = engine.read { view =>
          val reads = adapter.reads(view)
          val earlier = reads.search(query(RetrievalMode.Lexical), None).hits.map(_.id)
          change(author)(_.setChoice(author, IndexingChoice.Enable))
          (earlier, reads.search(query(RetrievalMode.Lexical), None).hits.map(_.id))
        }.unsafeRunSync()
        assertEquals((before, after), (List("beside"), List("beside")))
        assertEquals(found(RetrievalMode.Lexical), (List("beside" -> "version-1", "item" -> "version-2"), 0L))
        assertEquals(found(RetrievalMode.Semantic), (List("beside" -> "version-1", "item" -> "version-1"), 1L))

        // And inside one unit: the index reads a preference the same unit wrote.
        val inside = engine.write { view =>
          ClickHouseAccounts.writing(view, Clock.systemUTC(), history => history)(_.indexing(service, policy).setChoice(author, IndexingChoice.Disable))
          val hidden = adapter.on(view).search(query(RetrievalMode.Lexical), None).hits.map(_.id)
          ClickHouseAccounts.writing(view, Clock.systemUTC(), history => history)(_.indexing(service, policy).setChoice(author, IndexingChoice.Enable))
          (hidden, adapter.on(view).search(query(RetrievalMode.Lexical), None).hits.map(_.id))
        }.unsafeRunSync()
        assertEquals(inside, (List("beside"), List("beside", "item")))

        // The job is due again, under the fence of the rows' epochs: a change of the preference, even back, ends the claim.
        val claim = index.claim().get
        assertEquals((claim.sourceId, claim.version), ("item", "version-2"))
        change(author)(_.setChoice(author, IndexingChoice.Disable))
        change(author)(_.setChoice(author, IndexingChoice.Enable))
        assertEquals(intercept[RetrievalError](index.unit(_.accept(claim, 0, List(vector)))).code, "stale-claim")
        index.publishAll()
        assertEquals(found(RetrievalMode.Semantic), (List("beside" -> "version-1", "item" -> "version-2"), 0L))

        // An administrator's override is before the account's choice (the layout's first two cases), and returns to it.
        change(author)(_.setOverride(author, IndexingChoice.Disable))
        modes.foreach(mode => assertEquals(found(mode), (List("beside" -> "version-1"), 0L), mode))
        change(author)(_.setOverride(author, IndexingChoice.Inherit))
        modes.foreach(mode => assertEquals(found(mode), (List("beside" -> "version-1", "item" -> "version-2"), 0L), mode))
      }
    })
  }
}
