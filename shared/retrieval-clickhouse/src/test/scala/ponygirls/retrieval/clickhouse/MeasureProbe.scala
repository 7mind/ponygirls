package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import ponygirls.auth.{IndexingChoice, IndexingPolicy}
import ponygirls.clickhouse.{Engines, OwnedServer, TestDatabase, Wire, WireAnswer, WireRequest}
import ponygirls.retrieval.*
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** What the module's README states of the index's probe (`ClickHouseRetrieval.probe`): its time, and what its unit
  * sends and the server reads for it, in a namespace of SOURCES sources of OWNERS owners
  * (`shared/retrieval-clickhouse/scripts/measure-probe.sh`). Taken on the owned server. Not a suite: what it prints
  * is a measurement of one host at one time.
  *
  * The corpus is written as the index writes its rows, by its own row types, in units of 2 000 sources for each
  * step, as [[MeasureQueue]] writes its own: the rows and the versions a projection, a claim, an acceptance and a
  * publication leave in `control`; chunks and vectors are not staged, since the probe reads none. Nine sources of
  * ten are published at their head. Of the others one in twenty was returned by a failed attempt, one in twenty
  * runs, the rest are queued. One source in fifty has expired at the probe's instant. The owners own a source each
  * in turn, and one in ten of the first thousand has indexing off.
  *
  * Arguments: SOURCES OWNERS ROUNDS. It prints, without account control and with it, what the probe told and the
  * times of ROUNDS probes after a first one; then what a probe made with a deadline of 50 ms and of 10 ms ends
  * with. */
object MeasureProbe {
  private val profile = RetrievalProfile(EmbeddingSpace("measured", "immutable-v1", 3, false, "", "", "cosine"), "measured-v1")
  private val policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
  private val Batch = 2000
  private val now = Instant.parse("2100-01-01T00:00:00Z")
  private final class Observed(inner: Wire) extends Wire {
    private val seen = new CopyOnWriteArrayList[(WireRequest, Option[String])]
    def send(request: WireRequest): WireAnswer = { val answer = inner.send(request); seen.add(request -> answer.summary); answer }
    def size: Int = seen.size
    private def field(summary: String, name: String): Long = io.circe.parser.parse(summary).toOption.flatMap(_.hcursor.get[String](name).toOption).flatMap(_.toLongOption).getOrElse(0L)
    /** Of the statements since `from`: how many, and the rows and bytes the server read for them. */
    def since(from: Int): (Int, Long, Long) = {
      val sent = seen.asScala.toList.drop(from)
      (sent.size, sent.flatMap(_._2).map(field(_, "read_rows")).sum, sent.flatMap(_._2).map(field(_, "read_bytes")).sum)
    }
  }
  private def load(): String = scala.util.Using.resource(scala.io.Source.fromFile("/proc/loadavg"))(_.mkString.split(' ').take(3).mkString(" "))

  def main(args: Array[String]): Unit = {
    val (sources, owners, rounds) = (args(0).toInt, args(1).toInt, args(2).toInt)
    val db = new TestDatabase(OwnedServer.required)
    val wire = new Observed(db.wire())
    val (engine, release) = Engines.over(db, Engines.Units, wire).allocated.unsafeRunSync()
    try {
      val plain = new ClickHouseRetrieval("measured", Some(profile), ClickHouseRetrieval.CandidatesPerLeg, None)
      val controlled = new ClickHouseRetrieval("measured", Some(profile), ClickHouseRetrieval.CandidatesPerLeg, Some(TestPreferences.rows(policy)))
      engine.createTables(plain.tables).unsafeRunSync()
      val terms = Vector(SourceRow.principal("r:measured"))
      def id(i: Int): String = f"room${i / 1000}%04d:$i%08d"
      def key(i: Int): String = plain.statements.key(Names.base64(id(i)))
      def owner(i: Int): Vector[String] = Vector(Names.digest(s"owner-${i % owners}"))
      // Of each fifty sources one has expired at the probe's instant.
      def source(i: Int): SourceRow = SourceRow("version-1", "digest", profile.id, 1L, "generation", eligible = true, archived = false,
        if (i % 50 == 7) Moment.code(EpochSeconds.fromInstant(now)) else "", owner(i), parked = false, terms, Some(Staged(s"stage-$i", 1)), Some(Staged(s"stage-$i", 1)))
      def job(i: Int): JobRow = JobRow.queued(s"job-$i", s"run-$i", 1L, profile.id)
      val began = System.nanoTime()
      (1 to sources).grouped(Batch).foreach { group =>
        // The projection: the source, its job and the job's row of the queue.
        val head = engine.write { view =>
          group.foreach { i =>
            val queued = job(i).copy(queue = Some(view.head))
            view.put(source(i).row(key(i)))
            view.put(queued.row(key(i)))
            view.put(DueRow.of(queued, source(i)).get.row(plain.statements.queued(profile.id, view.head, Names.base64(id(i)))))
          }
          view.head
        }.unsafeRunSync()
        // The claim of nine of ten, and of the tenth where it runs or was returned by a failed attempt.
        engine.write { view =>
          group.foreach { i =>
            if (i % 10 != 0 || i % 200 == 0) {
              val running = job(i).copy(queue = Some(head), state = JobState.Running, attempts = 1, fence = 1L, preference = Some(0L), lease = Some(view.stamp + 30000L))
              view.put(running.row(key(i)))
              view.put(DueRow(running.state, running.instant, 0L, source(i).expires, owner(i)).row(plain.statements.queued(profile.id, head, Names.base64(id(i)))))
            } else if (i % 200 == 10) {
              val returned = job(i).copy(queue = Some(head), attempts = 2, fence = 2L, preference = Some(0L), retry = Some(now.getEpochSecond * 1000000L))
              view.put(returned.row(key(i)))
              view.put(DueRow(returned.state, returned.instant, 0L, source(i).expires, owner(i)).row(plain.statements.queued(profile.id, head, Names.base64(id(i)))))
            }
          }
        }.unsafeRunSync()
        // The acceptance and the publication of nine of ten.
        engine.write { view =>
          group.foreach { i =>
            if (i % 10 != 0) {
              view.put(AcceptedRow(s"vectors-$i", Vector(0 -> ("d" * 64))).row(s"${key(i)}/job-$i/vectors-$i"))
              view.put(PublicationRow(s"publication-$i", "version-1", profile.id, profile.space.id, owner(i), Some(Staged(s"stage-$i", 1)), Vector(s"vectors-$i")).row(key(i)))
              view.put(job(i).copy(state = JobState.Complete, attempts = 1, fence = 1L, preference = Some(0L)).row(key(i)))
              view.delete(Names.Due, plain.statements.queued(profile.id, head, Names.base64(id(i))))
            }
          }
        }.unsafeRunSync()
      }
      // One owner in ten has turned indexing off, among the first thousand owners.
      (0 until math.min(owners, 1000)).filter(_ % 10 == 3).grouped(100).foreach(group => engine.write(view => group.foreach(o => TestPreferences.choose(view, policy, s"owner-$o", IndexingChoice.Disable))).unsafeRunSync())
      println(f"MEASURE corpus: $sources sources of $owners owners written in ${(System.nanoTime() - began) / 1e9}%.0f s; load ${load()}")
      def timed(probe: IndexProbe): (Either[String, IndexState], Double, Int, Long, Long) = {
        val (from, started) = (wire.size, System.nanoTime())
        val told = probe.state.attempt.unsafeRunSync().map(_.get).left.map(error => Engines.storeCode(error).getOrElse(error.toString))
        val elapsed = (System.nanoTime() - started) / 1e6
        val (sent, rows, bytes) = wire.since(from)
        (told, elapsed, sent, rows, bytes)
      }
      List("without account control" -> plain, "account-controlled" -> controlled).foreach { (label, index) =>
        val probe = index.probe(engine, IO.pure(now), 5.seconds)
        timed(probe)
        val measured = List.fill(rounds)(timed(probe))
        val sorted = measured.map(_._2).sorted
        println(f"MEASURE probe, $label, $sources sources of $owners owners: ${measured.head._1} n=${sorted.size} min=${sorted.head}%.1f ms median=${sorted(sorted.size / 2)}%.1f ms max=${sorted.last}%.1f ms; statements ${measured.map(_._3).distinct.mkString("/")}; rows read ${measured.map(_._4).min} to ${measured.map(_._4).max}; bytes read ${measured.map(_._5).min} to ${measured.map(_._5).max}; load ${load()}")
      }
      // The probe's own statement, ended by the server at a deadline it cannot meet.
      List(50.millis, 10.millis).foreach { deadline =>
        val (told, elapsed, _, _, _) = timed(controlled.probe(engine, IO.pure(now), deadline))
        println(f"MEASURE probe with a deadline of ${deadline.toMillis} ms: $told after $elapsed%.1f ms")
      }
    } finally { release.unsafeRunSync(); db.close() }
  }
}
