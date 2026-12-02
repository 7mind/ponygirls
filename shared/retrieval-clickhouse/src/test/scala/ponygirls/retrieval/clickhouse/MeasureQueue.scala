package ponygirls.retrieval.clickhouse

import cats.effect.unsafe.implicits.global
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import ponygirls.clickhouse.{Columns, Engines, OwnedServer, Parameter, Record, Row, SnapshotQuery, SnapshotTable, TestDatabase, Wire, WireAnswer, WireRequest}
import ponygirls.retrieval.*
import scala.jdk.CollectionConverters.*
import scala.util.Random

/** What the module's README states of the embedding worker's units in an index that holds a source for each message
  * of a chat: a poll that finds nothing due, a claim, an acceptance and a publication, over a namespace whose sources
  * were all embedded before, and the same poll and claim as the index made them before a claim read the queue
  * (`shared/retrieval-clickhouse/scripts/measure-queue.sh`). Taken on the owned server. Not a suite: what it prints
  * is a measurement of one host at one time.
  *
  * The corpus: `sources` sources in rooms of a thousand, each with the rows and the history that a projection, a
  * claim, an acceptance and a publication leave in `control`: the source's row; three versions of its job's row
  * (queued, claimed, complete); three of its row of the queue (put, changed by the claim, deleted by the
  * publication); the row of its acceptance and its publication. They are written as the index writes them, by its
  * own row types, in units of 2 000 sources for each of the three steps, so that the versions lie in parts of their
  * own as units leave them; their chunks and vectors are not staged, since no statement here reads them. On top,
  * `rounds` sources with three chunks of 150 words each go through the index itself for each measurement.
  *
  * "Before" is the statement a claim sent until the queue, over every job and every source of the namespace, as it
  * stood for an index without account control: in a unit that writes, as a poll was; and with the read of the
  * claimed source's chunks and the write of its job's row, as a claim was. It is measured last, on the same store,
  * and leaves the jobs it claims without their rows of the queue, which nothing reads afterwards.
  *
  * Arguments: the sources, the rounds of each measurement, and optionally a backlog: so many jobs more, queued and
  * due, of sources without chunks, beside which a claim is measured again, as while a namespace is embedded for the
  * first time.
  */
object MeasureQueue {
  private val profile = RetrievalProfile(EmbeddingSpace("measured", "immutable-v1", 768, false, "", "", "cosine"), "measured-v1")
  private val provenance = ChunkProvenance("message", None, None, None)
  private val Batch = 2000
  private val now = Instant.parse("2030-01-01T00:00:00Z")

  /** The engine's wire with what the server said of each statement it answered (`X-ClickHouse-Summary`). */
  private final class Observed(inner: Wire) extends Wire {
    private val seen = new CopyOnWriteArrayList[(WireRequest, Option[String])]
    def send(request: WireRequest): WireAnswer = { val answer = inner.send(request); seen.add(request -> answer.summary); answer }
    def size: Int = seen.size
    /** Of the statements since `from`: how many, and the rows the server read for them. */
    def since(from: Int): (Int, Long) = {
      val sent = seen.asScala.toList.drop(from)
      (sent.size, sent.flatMap(_._2).flatMap(summary => io.circe.parser.parse(summary).toOption.flatMap(_.hcursor.get[String]("read_rows").toOption).flatMap(_.toLongOption)).sum)
    }
  }
  private def load(): String = scala.util.Using.resource(scala.io.Source.fromFile("/proc/loadavg"))(_.mkString.split(' ').take(3).mkString(" "))
  /** Waits while the host's 1-minute load is 64 or more, for twenty minutes at the most. */
  private def calm(): Unit = {
    val waited = Iterator.continually(load().takeWhile(_ != ' ').toDouble).take(120).takeWhile { minute => if (minute >= 64) Thread.sleep(10000); minute >= 64 }.size
    if (waited > 0) println(s"waited ${waited * 10} s for the load to fall below 64: load ${load()}")
  }
  private def at(sorted: Seq[Double], share: Double): Double = sorted(math.min(sorted.size - 1, (sorted.size * share).toInt))
  private def shown(times: Seq[Double]): String = { val sorted = times.sorted; f"${at(sorted, 0.5)}%.1f / ${at(sorted, 0.9)}%.1f ms" }

  /** The statement of a claim before the queue, for an index without account control: every job and every source of
    * the namespace, joined. */
  private def earlier(index: ClickHouseRetrieval, stamp: Long): SnapshotQuery = {
    val prefix = index.statements.prefix
    val text = s"""SELECT * FROM (SELECT j.key AS key, toInt64(0) AS policy,
      |  j.body AS job, j.profile AS job_profile, j.state AS job_state, j.due AS job_due, j.epoch AS job_epoch,
      |  s.head AS source, s.stage AS source_stage, s.expires AS source_expires, s.flags AS source_flags, s.epoch AS source_epoch, s.terms AS source_terms, s.owners AS source_owners
      |FROM (SELECT key, body, s1 AS profile, s2 AS state, n1 AS due, n2 AS epoch FROM jobs WHERE s1 = {profile:String} AND s2 IN ('queued', 'running')) AS j
      |INNER JOIN (SELECT key, body AS head, s1 AS stage, s2 AS expires, n1 AS flags, n2 AS epoch, a1 AS terms, a2 AS owners FROM sources
      |  WHERE bitAnd(n1, 1) = 1 AND (s2 = '' OR s2 > {now:String}) AND JSONExtractString(body, 'target') = {profile:String} AND 1) AS s ON s.key = j.key
      |WHERE j.epoch = s.epoch AND ((j.state = 'queued' AND j.due <= {retry:Int64}) OR (j.state = 'running' AND (j.due < {stamp:Int64})))
      |ORDER BY key ASC LIMIT 1)""".stripMargin
    SnapshotQuery(text, List(SnapshotTable("jobs", Names.Job, prefix), SnapshotTable("sources", Names.Source, prefix)), List("profile" -> Parameter.Text(profile.id),
      "now" -> Parameter.Text(Moment.code(EpochSeconds.fromInstant(now))), "retry" -> Parameter.Whole(now.getEpochSecond * 1000000L), "stamp" -> Parameter.Whole(stamp * 1000L)))
  }

  /** The job and the source of a row of that statement's answer, as the claim read them. */
  private def found(record: Record): (String, JobRow, SourceRow) = {
    val key = record.text("key")
    (key, JobRow.of(Row(Names.Job, key, record.text("job"), Columns(record.text("job_profile"), record.text("job_state"), record.whole("job_due"), record.whole("job_epoch"), 0L, Vector.empty, Vector.empty))),
      SourceRow.of(Row(Names.Source, key, record.text("source"), Columns(record.text("source_stage"), record.text("source_expires"), record.whole("source_flags"), record.whole("source_epoch"), 0L,
        record.texts("source_terms"), record.texts("source_owners")))))
  }

  def main(args: Array[String]): Unit = {
    val List(sources, rounds) = args.toList.take(2).map(_.toInt)
    val backlog = args.lift(2).fold(0)(_.toInt)
    val random = new Random(20261203L)
    def text(): String = List.fill(150)(f"w${random.nextInt(2000)}%04d").mkString(" ")
    def real(id: String): SourceProjection =
      SourceProjection(id, "version-1", List.tabulate(3)(n => InputChunk(s"chunk-$n", text(), provenance)), Vector.empty, Set("r:measured"), eligible = true, archived = false, None)
    val vector = List.tabulate(768)(n => if (n == 0) 1.0 else 0.001 * (n % 7))
    val db = new TestDatabase(OwnedServer.required)
    val index = new ClickHouseRetrieval("measured", Some(profile), ClickHouseRetrieval.CandidatesPerLeg, None)
    val wire = new Observed(db.wire())
    val (engine, release) = Engines.over(db, Engines.Units, wire).allocated.unsafeRunSync()
    try {
      engine.createTables(index.tables).unsafeRunSync()
      val store = index.units(engine)
      val statements = index.statements
      println(s"corpus: $sources sources, each with the history of one projection, claim, acceptance and publication; $rounds rounds; server ${OwnedServer.required.uri}; load ${load()}")
      val began = System.nanoTime()
      val ids = (0 until sources).map(n => f"room${n / 1000}%04d:${n % 1000}%06d")
      def job(n: Int): JobRow = JobRow.queued(s"job-$n", s"run-$n", 1L, profile.id)
      def key(id: String): String = statements.key(Names.base64(id))
      ids.zipWithIndex.grouped(Batch).foreach { group =>
        // A projection: the head, its job and the job's row of the queue.
        val heads = engine.write { view =>
          group.foreach { (id, n) =>
            val staged = Some(Staged(s"stage-$n", 1))
            view.put(SourceRow("version-1", s"digest-$n", profile.id, 1L, s"generation-$n", eligible = true, archived = false, "", Vector.empty, parked = false,
              Vector(SourceRow.principal(s"r:${id.take(8)}")), staged, staged).row(key(id)))
            val queued = job(n).copy(queue = Some(view.head))
            view.put(queued.row(key(id)))
            view.put(DueRow(queued.state, queued.instant, 0L, "", Vector.empty).row(statements.queued(profile.id, view.head, Names.base64(id))))
          }
          view.head
        }.unsafeRunSync()
        // A claim: the job's row and its row of the queue, in place.
        engine.write { view =>
          group.foreach { (id, n) =>
            val running = job(n).copy(queue = Some(heads), state = JobState.Running, attempts = 1, fence = 1L, preference = Some(0L), lease = Some(view.stamp + 30000L))
            view.put(running.row(key(id)))
            view.put(DueRow(running.state, running.instant, 0L, "", Vector.empty).row(statements.queued(profile.id, heads, Names.base64(id))))
          }
        }.unsafeRunSync()
        // An acceptance and a publication: the accepted row, the publication, the job complete, its row of the queue deleted.
        engine.write { view =>
          group.foreach { (id, n) =>
            view.put(AcceptedRow(s"vectors-$n", Vector(0 -> ("d" * 64))).row(s"${key(id)}/job-$n/vectors-$n"))
            view.put(PublicationRow(s"publication-$n", "version-1", profile.id, profile.space.id, Vector.empty, Some(Staged(s"stage-$n", 1)), Vector(s"vectors-$n")).row(key(id)))
            view.put(job(n).copy(state = JobState.Complete, attempts = 1, fence = 1L, preference = Some(0L)).row(key(id)))
            view.delete(Names.Due, statements.queued(profile.id, heads, Names.base64(id)))
          }
        }.unsafeRunSync()
      }
      val versions = db.rows("SELECT toString(kind) AS kind, count() AS versions, uniqExact(key) AS keys FROM control WHERE startsWith(kind, 'retrieval.') GROUP BY kind ORDER BY kind")
        .map(row => s"${row.text("kind")} ${row.whole("versions")} versions of ${row.whole("keys")} keys").mkString("; ")
      println(f"loaded in ${(System.nanoTime() - began) / 1e9}%.0f s: $versions; load ${load()}")

      /** A unit, timed from before it is asked for until it has ended: with an empty queue of writers, how long it
        * holds that queue. The statements it sent and the rows the server read for them. */
      def timed[A](unit: => A): (A, Double, Int, Long) = {
        val (from, began) = (wire.size, System.nanoTime())
        val result = unit
        val elapsed = (System.nanoTime() - began) / 1e6
        val (sent, read) = wire.since(from)
        (result, elapsed, sent, read)
      }
      def report(what: String, measured: Seq[(Any, Double, Int, Long)]): Unit =
        println(f"$what%-62s ${shown(measured.map(_._2))}%-22s statements ${measured.map(_._3).distinct.sorted.mkString("/")}%-6s rows read ${measured.map(_._4).min}%d to ${measured.map(_._4).max}%d; load ${load()}")
      def poll(): Option[WorkClaim] = store.unit(_.claim(30, now)).unsafeRunSync()

      calm()
      // The first poll of a process: nothing is known of the queue, and it is read from its beginning, once.
      report("the first poll of an index's object, nothing due", List(timed(poll())))
      calm()
      report("a poll that finds nothing due", List.fill(rounds)(timed(assert(poll().isEmpty))))
      // The worker's three units, each source in turn, among the sources of a room in the middle of the namespace.
      val fresh = (0 until rounds).map(n => f"room${sources / 2000}%04d:new$n%04d")
      fresh.foreach(id => store.unit(_.put(real(id))).unsafeRunSync())
      calm()
      val worked = fresh.map { _ =>
        val claimed = timed(poll().get)
        val accepted = timed(store.unit(_.accept(claimed._1, 0, List.fill(3)(vector))).unsafeRunSync())
        val published = timed(store.unit(_.publish(claimed._1)).unsafeRunSync())
        (claimed, accepted, published)
      }
      report("a claim", worked.map(_._1))
      report("an acceptance of three vectors of 768 dimensions", worked.map(_._2))
      report("a publication", worked.map(_._3))
      println(f"the three together                                             ${shown(worked.map(unit => unit._1._2 + unit._2._2 + unit._3._2))}")
      report("a poll that finds nothing due, afterwards", List.fill(rounds)(timed(assert(poll().isEmpty))))
      println(s"the bound the index reads the queue from: head ${index.floor}; the store's head ${engine.read(_.head).unsafeRunSync()}")

      if (backlog > 0) {
        // Jobs that wait: a claim reads all their rows of the queue to take the first by id.
        (0 until backlog).map(n => SourceProjection(f"zz-backlog:$n%06d", "version-1", Nil, Vector.empty, Set("r:measured"), eligible = true, archived = false, None))
          .grouped(Batch).foreach(group => store.unit(_.putAll(group)).unsafeRunSync())
        calm()
        report(s"a claim beside $backlog queued jobs", List.fill(rounds)(timed(poll().get)))
        // The claimed ones are published and the rest purged, so that what follows finds nothing due.
        Iterator.continually(engine.read(_.range(ponygirls.clickhouse.KeyRange(Names.Source, statements.under("zz-backlog:"), None, 1000, reverse = false))).unsafeRunSync())
          .takeWhile(_.nonEmpty).foreach(rows => store.unit(_.purgeAll(rows.map(row => Names.text(statements.source(row.key))))).unsafeRunSync())
        report("a poll that finds nothing due, after the backlog", List.fill(rounds)(timed(assert(poll().isEmpty))))
      }

      // Before the queue: the statement over every job and every source, in a unit that writes, as a poll was.
      calm()
      def earlierPoll(): Option[String] = engine.write(view => view.select(earlier(index, view.stamp))(_.text("key")).headOption).unsafeRunSync()
      report("before: a poll that finds nothing due", List.fill(rounds)(timed(assert(earlierPoll().isEmpty))))
      val old = (0 until rounds).map(n => f"room${sources / 2000}%04d:old$n%04d")
      old.foreach(id => store.unit(_.put(real(id))).unsafeRunSync())
      calm()
      // As a claim was: the statement, the job's row, the chunks of its head.
      report("before: a claim", old.map(_ => timed(engine.write { view =>
        val (due, taken, head) = view.select(earlier(index, view.stamp))(found).head
        view.put(taken.copy(state = JobState.Running, attempts = taken.attempts + 1, fence = taken.fence + 1, preference = Some(0L), lease = Some(view.stamp + 30000L)).row(due))
        view.staged(Names.Chunks, index.namespaceKey, statements.source(due), head.input.get.stage, 0L, RetrievalViews.ChunksPerStatement).size
      }.unsafeRunSync())))
    } finally {
      release.unsafeRunSync()
      db.close()
    }
  }
}
