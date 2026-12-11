package ponygirls.retrieval.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.{ClickHouseEngine, Engines, RecordingWire, ServerSuite, TestDatabase, Wire, WireAnswer, WireRequest}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures
import scala.concurrent.duration.*

/** What only this store has of the index's probe (`ClickHouseRetrieval.probe`; its contract is `IndexProbeContract`,
  * on three stores): what a probe sends, the bound its statement carries, and the server's end of a statement at that
  * bound. Each case has a database of its own and reads what the engine sent on its wire. */
final class ClickHouseIndexProbeSuite extends ServerSuite {
  import ControlledFixtures.{profile, refusal, source}
  private val policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
  private val At = Instant.parse("2100-01-01T00:00:00Z")
  private def text(id: String): SourceProjection = source(id, s"alpha $id", Set("reader")).copy(owners = Set("owner"))
  private def over(db: TestDatabase, index: ClickHouseRetrieval, wire: Wire): Resource[IO, ClickHouseEngine] = Engines.over(db, Engines.Units, wire).evalTap(_.createTables(index.tables))
  /** The statement of a request as the server reads it, and the kinds of the tables it declares. */
  private def statement(request: WireRequest): String = request.query.toMap.getOrElse("query", new String(request.body, UTF_8))
  private def kinds(request: WireRequest): List[String] = request.query.collect { case (name, kind) if name.startsWith("param_snapshot_kind_") => kind }
  private def opening(request: WireRequest): Boolean = statement(request).startsWith("SELECT ifNull((SELECT seq FROM control")
  /** The engine's own statement, which it sends after every statement of an adapter: its read of the recorded floor of collection. */
  private def floor(request: WireRequest): Boolean = statement(request).startsWith("SELECT (SELECT throwIf(max(n1) > {head:UInt64}, {snapshot_collected:String})")
  /** The setting a statement's own time bound travels as, in seconds. */
  private val Bound = "max_execution_time"

  /** The real wire, but a statement that carries `bound` as its own time bound is sent with another text: one that
    * outlasts every bound of a case, the server's own sleep of ten milliseconds for each of a thousand rows, a row a
    * block. Everything else of the request is as the engine made it, the bound among it: what the server does with a
    * statement of the probe that is not done at its bound. */
  private final class Outlasting(inner: Wire, bound: String) extends Wire {
    private val Slow = "SELECT toUInt64(sleepEachRow(0.01)) AS sources, toUInt64(0) AS embedded, toUInt64(0) AS failed FROM numbers(1000) FORMAT JSONEachRow"
    @volatile var replaced = 0
    def send(request: WireRequest): WireAnswer =
      if (!request.query.contains(Bound -> bound)) inner.send(request)
      else {
        replaced += 1
        val inLine = request.query.exists(_._1 == "query")
        inner.send(request.copy(query = request.query.map { case ("query", _) => "query" -> Slow; case other => other } :+ ("max_block_size" -> "1"), body = if (inLine) request.body else Slow.getBytes(UTF_8)))
      }
  }

  store.test("a probe is one unit that only reads: its opening read and one statement over the sources, the publications and the jobs of the namespace, and over the accounts' preferences in an account-controlled index; the statement carries the deadline the probe was made with as its own bound, and nothing is written") { db =>
    val plain = new ClickHouseRetrieval("probed", Some(profile), CandidatePolicy.candidatesPerLeg, None)
    val controlled = new ClickHouseRetrieval("probed", Some(profile), CandidatePolicy.candidatesPerLeg, Some(TestPreferences.rows(policy)))
    val wire = new RecordingWire(db.wire())
    run(over(db, controlled, wire).use { engine =>
      def sent(probe: IndexProbe): IO[(Option[IndexState], List[WireRequest])] = IO(wire.requests.size).flatMap(before => probe.state.map(_ -> wire.requests.drop(before)))
      for {
        _ <- controlled.units(engine).unit(_.putAll(List("a", "b", "c").map(text)))
        commits <- IO(wire.commits.size)
        (told, requests) <- sent(controlled.probe(engine, IO.pure(At), 1500.millis))
        (untold, unowned) <- sent(plain.probe(engine, IO.pure(At), 250.millis))
      } yield {
        assertEquals((told, untold), (Some(IndexState(3, 0, 3, 0)), Some(IndexState(3, 0, 3, 0))))
        assertEquals((requests.map(opening), unowned.map(opening)), (List(true, false, false, false), List(true, false, false, false)))
        assertEquals((requests.map(floor), unowned.map(floor)), (List(false, false, false, true), List(false, false, false, true)), "after the probe's statement the engine reads the recorded floor")
        assertEquals(kinds(requests(2)), List(Names.Source, Names.Publication, Names.Job, TestPreferences.Kind))
        assertEquals(kinds(unowned(2)), List(Names.Source, Names.Publication, Names.Job))
        assertEquals((requests(2).query.filter(_._1 == Bound), unowned(2).query.filter(_._1 == Bound)), (List(Bound -> "1.500"), List(Bound -> "0.250")))
        assertEquals(wire.commits.size, commits)
      }
    })
  }

  store.test("a timeout of the statement under the probe's bound is the probe's unit-too-long, shown on a stand-in statement: the server ends one that is not done at the bound, when the bound has passed and not before; over the wire as it is the same probe answers. How long the probe's own statement runs is not asserted") { db =>
    val index = new ClickHouseRetrieval("probed", Some(profile), CandidatePolicy.candidatesPerLeg, None)
    val Short = 300.millis
    val slow = new Outlasting(db.wire(), "0.300")
    run(over(db, index, slow).use { engine =>
      for {
        _ <- index.units(engine).unit(_.put(text("held")))
        began <- IO(System.nanoTime())
        failed <- index.probe(engine, IO.pure(At), Short).state.attempt
        lasted <- IO((System.nanoTime() - began).nanos)
        // Another deadline is another bound: this statement is the probe's own, and is done long before it.
        answered <- index.probe(engine, IO.pure(At), 5.seconds).state
      } yield {
        assertEquals(failed.left.map(error => Engines.storeCode(error).getOrElse(throw error)), Left("unit-too-long"))
        assert(lasted >= Short, lasted)
        assertEquals((slow.replaced, answered), (1, Some(IndexState(1, 0, 1, 0))))
      }
    })
  }

  store.test("a job's row of another epoch than its source's, which no call of the index leaves queued, decides nothing: the source is pending; the same row at the source's epoch is a job returned by a failed attempt") { db =>
    val index = new ClickHouseRetrieval("probed", Some(profile), CandidatePolicy.candidatesPerLeg, None)
    run(over(db, index, db.wire()).use { engine =>
      val probe = index.probe(engine, IO.pure(At), 5.seconds)
      val key = index.statements.key(Names.base64("held"))
      /** The job's row written over as queued with two attempts made, at the epoch `of` gives from its own. */
      def returned(of: Long => Long): IO[Unit] = engine.write { view =>
        val job = JobRow.of(view.get(Names.Job, key).getOrElse(fail("the source has no job")))
        view.put(job.copy(epoch = of(job.epoch), attempts = 2).row(key))
      }
      for {
        _ <- index.units(engine).unit(_.put(text("held")))
        queued <- probe.state
        _ <- returned(_ + 1)
        elsewhere <- probe.state
        _ <- returned(_ - 1)
        here <- probe.state
      } yield assertEquals((queued, elsewhere, here), (Some(IndexState(1, 0, 1, 0)), Some(IndexState(1, 0, 1, 0)), Some(IndexState(1, 0, 0, 1))))
    })
  }

  store.test("a probe needs an index with a profile and a deadline of whole milliseconds, at least one, else config; what a deadline has below a microsecond is dropped: a millisecond and a nanosecond is taken and sent as a millisecond; a deadline beyond what the engine lets a statement run is refused at the probe, before its statement is sent") { db =>
    val index = new ClickHouseRetrieval("probed", Some(profile), CandidatePolicy.candidatesPerLeg, None)
    val wire = new RecordingWire(db.wire())
    run(over(db, index, wire).use { engine =>
      List(Duration.Zero, 999.micros, 1500.micros).foreach(deadline => assertEquals(refusal(intercept[RetrievalError](index.probe(engine, IO.pure(At), deadline))), "config", deadline.toString))
      val unprofiled = new ClickHouseRetrieval("probed", None, CandidatePolicy.candidatesPerLeg, None)
      assertEquals(refusal(intercept[RetrievalError](unprofiled.probe(engine, IO.pure(At), 1.second))), "config")
      for {
        unread <- engine.read(view => unprofiled.indexState(view, At)).attempt
        before <- IO(wire.requests.size)
        _ <- index.probe(engine, IO.pure(At), 1.milli + 1.nano).state.attempt
        sent <- IO(wire.requests.drop(before).filter(request => kinds(request).contains(Names.Source)).last.query.filter(_._1 == Bound))
        beyond <- index.probe(engine, IO.pure(At), ServerSuite.Statements.serverSeconds.seconds + 1.milli).state.attempt
      } yield {
        assertEquals(unread.left.map(refusal), Left("config"))
        assertEquals(sent, List(Bound -> "0.001"))
        assert(beyond.left.exists(_.isInstanceOf[IllegalArgumentException]), beyond.toString)
        assertEquals(wire.requests.count(request => kinds(request).contains(Names.Source)), 1, "no statement over the sources was sent but that of the millisecond and a nanosecond")
      }
    })
  }
}
