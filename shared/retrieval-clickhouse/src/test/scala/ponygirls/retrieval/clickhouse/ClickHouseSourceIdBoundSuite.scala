package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import java.time.Instant
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.{RecordingWire, ServerSuite}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures

/** What only this store has of the bound of a source id (`RetrievalChecks.MaxSourceIdBytes`): what a unit sends. The
  * port's sentences are held by `RetrievalContractTest`, on three stores. This case holds that a call which is refused
  * for an id beyond the bound sends nothing beside the opening read of its unit, where before the bound the key of
  * such an id travelled in a read and, from about 98 000 bytes, was refused by the engine with a bare argument error;
  * and that the calls which read the rows of many sources together ask the store for the keys of ids only. Its
  * database is its own, and it reads what the engine sent on its wire. */
final class ClickHouseSourceIdBoundSuite extends ServerSuite with SentStatements {
  import ControlledFixtures.{profile, query, refusal, source, vector}
  private val policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
  private def owned(id: String): SourceProjection = source(id, "alpha", Set("reader")).copy(owners = Set("owner"))
  /** How `work` ended, by the code of its refusal, and the statements it sent. */
  private def made[A](wire: RecordingWire)(work: IO[A]): IO[(Either[String, A], List[String])] =
    for {
      before <- IO(wire.requests.size)
      outcome <- work.attempt
      sent <- IO(wire.requests.drop(before))
    } yield (outcome.left.map(refusal), sent.map(named))

  store.test("a call that is refused for a source id beyond the bound sends nothing beside the opening read of its unit, for an id of one byte too many and for one beyond what a read of the engine takes; putAll and outstanding read the rows of the other sources they are given and ask nothing for that id") { db =>
    val index = new ClickHouseRetrieval("bounded", Some(profile), CandidatePolicy.candidatesPerLeg, Some(TestPreferences.rows(policy)))
    val held = List("held-1", "held-2", "held-3").map(owned)
    // The second is longer than a key that a read of the engine takes (131 072 bytes as it travels).
    val beyond = List("a" * (RetrievalChecks.MaxSourceIdBytes + 1), "a" * 200000)
    val lexical = query(RetrievalMode.Lexical)
    run(recorded(db, index).use { (store, wire) =>
      for {
        _ <- store.unit(_.putAll(held))
        claim <- store.unit(_.claim(60, Instant.now())).map(_.get)
        _ <- store.unit(_.accept(claim, 0, List(vector)))
        hit <- store.read(_.search(lexical, None)).map(_.hits.head)
        refused <- beyond.flatTraverse { id =>
          val (named, elsewhere) = (owned(id), claim.copy(sourceId = id))
          val writing = List[(String, RetrievalUnit => Any)](
            "put" -> (_.put(named)), "putAll" -> (_.putAll(List(named))), "remove" -> (_.remove(id)), "purge" -> (_.purge(id)), "purgeAll" -> (_.purgeAll(List(id))),
            "purgeAll among others" -> (_.purgeAll(List("held-1", id, "held-2"))), "backfillPublishedOwners" -> (_.backfillPublishedOwners(id)(_ => Set("owner"))),
            "visible" -> (_.visible(lexical, id)), "visible for a hit" -> (_.visible(lexical, hit.copy(id = id))),
            "requireCurrent" -> (_.requireCurrent(elsewhere)), "renew" -> (_.renew(elsewhere, 30)), "accepted" -> (_.accepted(elsewhere, 0, 1)),
            "accept" -> (_.accept(elsewhere, 0, List(vector))), "publish" -> (_.publish(elsewhere)), "fail" -> (_.fail(elsewhere, Instant.now())))
          val reading = List[(String, RetrievalReads => Any)](
            "visible, reading" -> (_.visible(lexical, id)), "requireCurrent, reading" -> (_.requireCurrent(elsewhere)), "accepted, reading" -> (_.accepted(elsewhere, 0, 1)))
          (writing.traverse((call, work) => made(wire)(store.unit(work)).map(s"$call, ${id.length} bytes" -> _)),
            reading.traverse((call, work) => made(wire)(store.read(work)).map(s"$call, ${id.length} bytes" -> _))).mapN(_ ++ _)
        }
        // Among others: the rows of the two other sources are asked for by one range, and the refusal is put's.
        among <- beyond.traverse(id => made(wire)(store.unit(_.putAll(List(owned("before"), owned(id), owned("after"))))))
        // Asked about: the row of the held source and its publication by a range each, with or without the other source.
        asked <- beyond.traverse(id => made(wire)(store.read(_.outstanding(List(held.head, owned(id))))))
        alone <- made(wire)(store.read(_.outstanding(List(held.head))))
        left <- store.read(view => (view.search(lexical, None).hits.map(_.id), view.accepted(claim, 0, 1)))
      } yield {
        refused.foreach { case (call, (ended, sent)) => assertEquals((ended.map(_ => ()), sent), (Left("invalid"), List("opening read")), call) }
        assertEquals(refused.size, 2 * 18)
        among.foreach((ended, sent) => assertEquals((ended, sent), (Left("invalid"), List("opening read", range(Names.Source, 2), key(Names.Rule)))))
        val reads = List("opening read", key(Names.Rule), range(Names.Source, 1), range(Names.Publication, 1))
        assertEquals(alone, (Right(Outstanding(Set.empty, Set.empty)), reads))
        assertEquals(asked, beyond.map(id => (Right(Outstanding(Set(id), Set.empty)), reads)))
        assertEquals(left, (List("held-1", "held-2", "held-3"), Some(List(vector))))
      }
    })
  }
}
