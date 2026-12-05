package haystack.storage

import cats.effect.IO
import haystack.query.SearchInput
import haystack.storage.ClickHouseStorageAdapter.Observed
import ponygirls.auth.IndexingPolicy
import ponygirls.auth.clickhouse.AccountKinds
import TestSupport.*

class ClickHouseFindTest extends FindContract(ClickHouseStorageAdapter) {
  /** The statement of the index that answers one page of a search: over its sources, its publications and the
    * accounts' indexing preferences. */
  private val IndexPage = Observed.tables("retrieval.source", "retrieval.publication", AccountKinds.IndexingPreference)
  check("X2: one find opens one unit of the engine, which only reads: it sends what search sends for the items and the accounts' indexing preferences, and one statement of the index for each page of a nearest set") {
    val indexing = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
    val records = Vector(
      Record("p:one", "fact", "actual", "Deploy one", nearness(1), nearness(1), Vector.empty, Alice),
      Record("p:two", "fact", "actual", "Deploy two", nearness(2), nearness(2), Vector.empty, Bot),
      Record("p:three", "fact", "actual", "Rollback three", nearness(3), nearness(3), Vector.empty, Alice))
    run(ClickHouseStorageAdapter.processes(1).use { case (_, stores) =>
      val (store, wire) = stores.head
      /** What `work` adds to the wire's counts, and the statements it sends. */
      def observed[A](work: IO[A]): IO[(A, Vector[Int], Vector[String])] = for {
        before <- IO((wire.counts, wire.sent.size))
        result <- work
        after <- IO((wire.counts, wire.sent))
      } yield (result, after._1.zip(before._1).map(_ - _), after._2.drop(before._2))
      def times(sent: Vector[String]): Map[String, Int] = sent.groupMapReduce(identity)(_ => 1)(_ + _)
      for {
        storage <- started(store, records, profile, indexing)
        _ <- publish(storage, records)
        (_, _, searched) <- observed(storage.items.search(SearchInput("deploy", None, 100, None, ByKey)))
        (found, counts, sent) <- observed(storage.items.find(input("deploy")))
      } yield {
        assertEquals(scored(found), Vector("p:one" -> sum(1, 1), "p:two" -> sum(1, 2), "p:three" -> sum(3)))
        assertEquals(counts.drop(1), Vector(1, 0, 1), "units opened, blocks, units that ended without one")
        assertEquals(sent.head, Observed.Opening)
        assertEquals(times(searched)(Observed.key(AccountKinds.IndexingPreference)), 2, "each of the two accounts is asked once")
        // Three nearest in pages of two: two pages of the one nearest set.
        assertEquals(times(sent), times(searched) + (IndexPage -> 2))
      }
    })
  }
}
