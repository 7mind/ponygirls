package ponygirls.retrieval.clickhouse

import java.time.Instant
import ponygirls.clickhouse.ServerSuite
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures

/** What only this store has of `purgeAll`: the statements a unit sends for many sources. The contract of the call is
  * `PurgeTest`, on three stores; this case holds that this store reads what the purges need by ranges of keys, each
  * with a limit, where `purge` of each source reads three keys and a range. Its database is its own, and it reads what
  * the engine sent on its wire. */
final class ClickHousePurgedTogetherSuite extends ServerSuite with SentStatements {
  import ControlledFixtures.{profile, source, vector}
  private def text(i: Int): SourceProjection = source(f"source-$i%03d", s"alpha $i", Set("reader"))

  store.test("purgeAll of sources that are neighbours in the index's order reads them by four ranges of keys, whatever their number, where purge of each reads three keys and a range; sources that other rows separate cost a range more of their rows and of their jobs each, and a source given again costs nothing") { db =>
    val index = new ClickHouseRetrieval("purged", Some(profile), CandidatePolicy.candidatesPerLeg, None)
    val all = (1 to 60).toList.map(text)
    // In the order of their keys, which is the order of the ids' base64url form.
    val ordered = all.map(_.id).sortBy(Names.base64)
    val neighbours = ordered.slice(10, 30)
    // Four other sources between each two of them.
    val scattered = List(32, 37, 42, 47, 52).map(ordered)
    val singly = ordered.slice(55, 58)
    run(recorded(db, index).use { (store, wire) =>
      for {
        _ <- store.unit(_.putAll(all))
        // Every source has a job with an accepted vector, and every fourth a publication.
        _ <- store.unit { unit =>
          Iterator.continually(unit.claim(60, Instant.now())).takeWhile(_.nonEmpty).flatten.zipWithIndex.foreach { (claim, position) =>
            unit.accept(claim, 0, List(vector))
            if (position % 4 == 0) unit.publish(claim)
          }
        }
        together <- sent(wire)(store.unit(_.purgeAll(neighbours ++ neighbours.take(3))))
        apart <- sent(wire)(store.unit(_.purgeAll(scattered)))
        each <- sent(wire)(store.unit(unit => singly.foreach(unit.purge)))
        nothing <- sent(wire)(store.unit(_.purgeAll(Nil)))
        left <- store.read(_.search(RetrievalQuery(Principals.one("reader"), "", RetrievalMode.Lexical, Vector.empty, includeArchived = false, 0, 100, EpochSeconds(BigDecimal("4102444800"))), None))
      } yield {
        val accepted = range(Names.Accepted, RetrievalViews.RowsPerRead)
        assertEquals(together, List("opening read", key(Names.Rule), range(Names.Source, 20), range(Names.Job, 20), range(Names.Publication, 20), accepted, "block", "read-back"))
        // A read of five keys returns the first and the four rows after it, which are of other sources: the next begins
        // at the second key. Of the publications, one for every fourth source, the first read returns those of the
        // sources at 32, 36, 40, 44 and 48, and the last key is asked again.
        assertEquals(apart, List("opening read", key(Names.Rule)) ++ List(5, 4, 3, 2, 1).map(range(Names.Source, _)) ++ List(5, 4, 3, 2, 1).map(range(Names.Job, _)) ++
          List(range(Names.Publication, 5), range(Names.Publication, 1), accepted, "block", "read-back"))
        assertEquals(each, List("opening read") ++ List.fill(3)(List(key(Names.Rule), key(Names.Source), key(Names.Job), key(Names.Publication), accepted)).flatten ++ List("block", "read-back"))
        assertEquals(nothing, List("opening read"))
        assertEquals(left.hits.map(_.id).toSet, ordered.toSet -- neighbours -- scattered -- singly)
      }
    })
  }
}
