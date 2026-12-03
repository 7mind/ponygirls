package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.time.Instant
import java.util.concurrent.{CopyOnWriteArrayList, CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.{AtomicInteger, AtomicLong}
import ponygirls.auth.{IndexingChoice, IndexingPolicy}
import ponygirls.clickhouse.{ClickHouseEngine, Columns, Engines, OwnedServer, Parameter, Record, Row, SnapshotQuery, SnapshotTable, TestDatabase, Wire, WireAnswer, WireRequest}
import ponygirls.retrieval.*
import scala.concurrent.Await
import scala.concurrent.duration.*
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
  *
  * The polls and the claims of the first two sections are made in a unit of work of the caller
  * (`store.unit(_.claim)`), as a worker polled when their figures were taken: the time of such a unit is how long it
  * holds the writers' queue. A worker's poll is the store's own claim since (`RetrievalStore.claim`), which the
  * third section measures beside it ([[call]]).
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
    def since(from: Int): (Int, Long) = between(from, seen.size)
    /** The same of the statements from `from` until `until`. */
    def between(from: Int, until: Int): (Int, Long) = {
      val sent = seen.asScala.toList.slice(from, until)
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

  /** What the second and the third section write and measure in the queues of one database: histories of finished
    * sources, jobs that cannot be claimed, and timed polls and claims. */
  private final class Queues(engine: ClickHouseEngine, wire: Observed, rounds: Int, random: Random) {
    val past = Moment.code(EpochSeconds(BigDecimal(1000)))
    val terms = Vector(SourceRow.principal("r:measured"))
    def ids(room: String, count: Int): Vector[String] = Vector.tabulate(count)(n => f"$room${n / 1000}%04d:${n % 1000}%06d")
    /** Jobs that are queued and cannot be claimed while `source` is as it is: for each id the source's row, its job's and the job's row of the queue. */
    def stuck(index: ClickHouseRetrieval, named: Seq[String], source: SourceRow): Unit = named.grouped(Batch).foreach { group =>
      engine.write { view =>
        group.foreach { id =>
          val key = index.statements.key(Names.base64(id))
          val job = JobRow.queued(s"job-$id", s"run-$id", source.epoch, profile.id).copy(queue = Some(view.head))
          view.put(source.row(key))
          view.put(job.row(key))
          view.put(DueRow.of(job, source).get.row(index.statements.queued(profile.id, view.head, Names.base64(id))))
        }
      }.unsafeRunSync()
    }
    /** Sources that were embedded: the rows and the versions a projection, a claim, an acceptance and a publication leave, in a unit for each step. */
    def finished(index: ClickHouseRetrieval, named: Seq[String], owners: Vector[String]): Unit = named.grouped(Batch).foreach { group =>
      def key(id: String): String = index.statements.key(Names.base64(id))
      def job(id: String): JobRow = JobRow.queued(s"job-$id", s"run-$id", 1L, profile.id)
      val head = engine.write { view =>
        group.foreach { id =>
          val staged = Some(Staged(s"stage-$id", 1))
          val source = SourceRow("version-1", "digest", profile.id, 1L, "generation", eligible = true, archived = false, "", owners, parked = false, terms, staged, staged)
          val queued = job(id).copy(queue = Some(view.head))
          view.put(source.row(key(id)))
          view.put(queued.row(key(id)))
          view.put(DueRow.of(queued, source).get.row(index.statements.queued(profile.id, view.head, Names.base64(id))))
        }
        view.head
      }.unsafeRunSync()
      engine.write { view =>
        group.foreach { id =>
          val running = job(id).copy(queue = Some(head), state = JobState.Running, attempts = 1, fence = 1L, preference = Some(0L), lease = Some(view.stamp + 30000L))
          view.put(running.row(key(id)))
          view.put(DueRow(running.state, running.instant, 0L, "", owners).row(index.statements.queued(profile.id, head, Names.base64(id))))
        }
      }.unsafeRunSync()
      engine.write { view =>
        group.foreach { id =>
          view.put(AcceptedRow(s"vectors-$id", Vector(0 -> ("d" * 64))).row(s"${key(id)}/job-$id/vectors-$id"))
          view.put(PublicationRow(s"publication-$id", "version-1", profile.id, profile.space.id, owners, Some(Staged(s"stage-$id", 1)), Vector(s"vectors-$id")).row(key(id)))
          view.put(job(id).copy(state = JobState.Complete, attempts = 1, fence = 1L, preference = Some(0L)).row(key(id)))
          view.delete(Names.Due, index.statements.queued(profile.id, head, Names.base64(id)))
        }
      }.unsafeRunSync()
    }
    def expired(owners: Vector[String]): SourceRow =
      SourceRow("version-1", "digest", profile.id, 1L, "generation", eligible = true, archived = false, past, owners, parked = false, terms, None, None)
    def timed[A](unit: => A): (A, Double, Int, Long) = {
      val (from, began) = (wire.size, System.nanoTime())
      val result = unit
      val elapsed = (System.nanoTime() - began) / 1e6
      val (sent, read) = wire.since(from)
      (result, elapsed, sent, read)
    }
    def report(what: String, measured: Seq[(Any, Double, Int, Long)]): Unit = {
      val median = at(measured.map(_._2).sorted, 0.5)
      println(f"$what%-92s ${shown(measured.map(_._2))}%-22s ${median / 5}%5.1f %% of the writers' queue at a poll each 500 ms; statements ${measured.map(_._3).distinct.sorted.mkString("/")}%-4s rows read ${measured.map(_._4).min}%d to ${measured.map(_._4).max}%d (median ${at(measured.map(_._4.toDouble).sorted, 0.5).toLong}%d); load ${load()}")
    }
    /** The polls of one object: the first, which reads the whole queue, and then `rounds` of them. Returns the median of the rows read. */
    def polls(what: String, store: RetrievalStore): Long = {
      def poll(): Unit = assert(store.unit(_.claim(30, now)).unsafeRunSync().isEmpty)
      poll()
      calm()
      val measured = List.fill(rounds)(timed(poll()))
      report(what, measured)
      at(measured.map(_._4.toDouble).sorted, 0.5).toLong
    }
    def claims(what: String, store: RetrievalStore, room: String, owners: Set[String]): Unit = {
      val text = () => List.fill(150)(f"w${random.nextInt(2000)}%04d").mkString(" ")
      (0 until rounds).foreach { n =>
        store.unit(_.put(SourceProjection(f"$room:new$n%04d", "version-1", List.tabulate(3)(chunk => InputChunk(s"chunk-$chunk", text(), provenance)), Vector.empty, Set("r:measured"),
          eligible = true, archived = false, None, owners))).unsafeRunSync()
      }
      calm()
      report(what, List.fill(rounds)(timed(assert(store.unit(_.claim(30, now)).unsafeRunSync().nonEmpty))))
    }
  }

  def main(args: Array[String]): Unit =
    if (args.headOption.contains("pinned")) pinned(args(1).toInt, args(2).toInt) else if (args.headOption.contains("call")) call(args(1).toInt, args(2).toInt) else units(args)

  /** The third section (`measure-queue.sh call SOURCES ROUNDS`): the worker's poll as the store's own claim
    * (`RetrievalStore.claim`), which looks for a due job in a unit that only reads and enters the writers' queue only
    * for a job it found due.
    *
    * Two namespaces of one database, written as the second section writes its histories, each read by an index's
    * object of its own: `sources` sources that were all finished, and nothing else; and one job that cannot be
    * claimed (its source expired and was not purged) queued before `sources` finished sources, which keeps the bound
    * the queue is read from at its row. In each, after the first poll of the object, `rounds` of each:
    *  - a poll that finds nothing due in a unit of the caller, as a worker polled until the store had the call: its
    *    time is how long it holds the writers' queue;
    *  - the same poll by the store's own claim: its time is the look's, which reads what the unit read and is in no
    *    queue of writers;
    *  - the same polls while a unit that writes of another caller is held open in the engine: a unit that may write
    *    would wait for it;
    *  - a claim of a source of three chunks in a unit of the caller, and by the store's own claim, with the look and
    *    the unit that writes timed apart (by the effect the store runs between the two). */
  private def call(sources: Int, rounds: Int): Unit = {
    val random = new Random(20261205L)
    val db = new TestDatabase(OwnedServer.required)
    val wire = new Observed(db.wire())
    val (engine, release) = Engines.over(db, Engines.Units, wire).allocated.unsafeRunSync()
    try {
      val queues = new Queues(engine, wire, rounds, random)
      import queues.*
      def plain(namespace: String): ClickHouseRetrieval = new ClickHouseRetrieval(namespace, Some(profile), ClickHouseRetrieval.CandidatesPerLeg, None)
      engine.createTables(plain("tables").tables).unsafeRunSync()
      type Timed = (Any, Double, Int, Long)
      def line(what: String, measured: Seq[Timed], queue: String): Unit =
        println(f"  $what%-84s ${shown(measured.map(_._2))}%-20s $queue%-58s statements ${measured.map(_._3).distinct.sorted.mkString("/")}%-4s rows read ${measured.map(_._4).min}%d to ${measured.map(_._4).max}%d (median ${at(measured.map(_._4.toDouble).sorted, 0.5).toLong}%d); load ${load()}")
      def share(measured: Seq[Timed]): String = f"${at(measured.map(_._2).sorted, 0.5) / 5}%.1f %% of the writers' queue at one each 500 ms"
      val outside = "outside the writers' queue"
      def measure(title: String, index: ClickHouseRetrieval, room: String): Unit = {
        println(title)
        val (mark, sentAtMark) = (new AtomicLong(), new AtomicInteger())
        // The store as a worker has it; between the look and the unit of a claim, the instant and the statements sent so far are noted.
        val store = index.units(engine, IO { sentAtMark.set(wire.size); mark.set(System.nanoTime()) })
        def inUnit(): Option[WorkClaim] = store.unit(_.claim(30, now)).unsafeRunSync()
        def byCall(): Option[WorkClaim] = store.claim(30, now).unsafeRunSync()
        calm()
        line("the first poll of the index's object, by the store's own claim", List(timed(assert(byCall().isEmpty))), outside)
        calm()
        val before = List.fill(rounds)(timed(assert(inUnit().isEmpty)))
        line("a poll that finds nothing due, in a unit of the caller (a worker's poll until R4)", before, share(before))
        calm()
        line("a poll that finds nothing due, by the store's own claim (a worker's poll now)", List.fill(rounds)(timed(assert(byCall().isEmpty))), "no unit that writes: 0 % of the writers' queue")
        // The same polls while a unit that writes of another caller holds the engine's queue of writers.
        val (begun, released) = (new CountDownLatch(1), new CountDownLatch(1))
        val held = engine.write { _ => val from = System.nanoTime(); begun.countDown(); released.await(120, TimeUnit.SECONDS); (System.nanoTime() - from) / 1e6 }.unsafeToFuture()
        assert(begun.await(60, TimeUnit.SECONDS), "the unit that is held open began")
        val during = try List.fill(rounds)(timed(assert(byCall().isEmpty))) finally released.countDown()
        val heldFor = Await.result(held, 150.seconds)
        line(f"the same $rounds polls while a unit that writes was held open, for $heldFor%.0f ms", during, "none waited for the unit that was held")
        // Sources of three chunks of 150 words: half are claimed in a unit of the caller, half by the store's own claim.
        val text = () => List.fill(150)(f"w${random.nextInt(2000)}%04d").mkString(" ")
        (0 until 2 * rounds).foreach { n =>
          store.unit(_.put(SourceProjection(f"$room:new$n%04d", "version-1", List.tabulate(3)(chunk => InputChunk(s"chunk-$chunk", text(), provenance)), Vector.empty, Set("r:measured"),
            eligible = true, archived = false, None))).unsafeRunSync()
        }
        calm()
        val claimed = List.fill(rounds)(timed(assert(inUnit().nonEmpty)))
        line("a claim in a unit of the caller", claimed, share(claimed))
        calm()
        val parts = List.fill(rounds) {
          val (from, began) = (wire.size, System.nanoTime())
          assert(byCall().nonEmpty)
          val ended = System.nanoTime()
          val (look, unit) = (wire.between(from, sentAtMark.get), wire.since(sentAtMark.get))
          (((), (mark.get - began) / 1e6, look._1, look._2): Timed, ((), (ended - mark.get) / 1e6, unit._1, unit._2): Timed, ((), (ended - began) / 1e6, look._1 + unit._1, look._2 + unit._2): Timed)
        }
        line("a claim by the store's own claim: the look and the unit together", parts.map(_._3), "")
        line("  of it the look", parts.map(_._1), outside)
        line("  of it the unit that writes", parts.map(_._2), share(parts.map(_._2)))
        println(s"  the bound the index reads the queue from: head ${index.floor}; the store's head ${engine.read(_.head).unsafeRunSync()}")
      }
      println(s"call: $sources finished sources in each history, $rounds rounds; server ${OwnedServer.required.uri}; load ${load()}")
      val all = ids("room", sources)
      val finishedOnly = plain("finished")
      finished(finishedOnly, all, Vector.empty)
      measure(s"$sources sources finished, no unfinished job", finishedOnly, "room0000")
      val pinnedFirst = plain("expired-first")
      stuck(pinnedFirst, Vector("a-stuck"), expired(Vector.empty))
      finished(pinnedFirst, all, Vector.empty)
      measure(s"one job that cannot be claimed (its source expired), queued before $sources sources were finished", pinnedFirst, "room0000")
    } finally {
      release.unsafeRunSync()
      db.close()
    }
  }

  /** The second section (`measure-queue.sh pinned SOURCES ROUNDS`): a poll that finds nothing due, and a claim, in
    * queues that hold jobs which are unfinished and cannot be claimed. Such a job's row stays in the queue, and the
    * bound an index reads the queue from ([[ClickHouseRetrieval.floor]]) stays at the oldest of them: every row of
    * the queue put after it is read at each poll, with every version it has, until the engine collects.
    *
    * Six namespaces of one database, each with an index's object of its own, written as the first section writes its
    * corpus. (a) One job that cannot be claimed, put first, then `sources` sources with the history of a
    * projection, a claim, an acceptance and a publication each: once the job of a source that expired long before
    * the claim's time and was not purged, measured after half of the history and after all of it; once, in an
    * account-controlled index, the job of a head whose owner refuses. (b) The same history with a hundredth and a
    * tenth as many jobs of expired sources put evenly through it, a part before each 2 000 finished sources. (c) No
    * history: a tenth of `sources` and `sources` jobs of expired sources and nothing else, one version of each row,
    * which is what a queue holds of them once the engine has collected. (d) A claim of a source of three chunks,
    * `rounds` of them, in (a) and in the larger (c). */
  private def pinned(sources: Int, rounds: Int): Unit = {
    val policy = IndexingPolicy.defaults
    val random = new Random(20261204L)
    val db = new TestDatabase(OwnedServer.required)
    val wire = new Observed(db.wire())
    val (engine, release) = Engines.over(db, Engines.Units, wire).allocated.unsafeRunSync()
    try {
      def plain(namespace: String): ClickHouseRetrieval = new ClickHouseRetrieval(namespace, Some(profile), ClickHouseRetrieval.CandidatesPerLeg, None)
      def controlled(namespace: String): ClickHouseRetrieval = new ClickHouseRetrieval(namespace, Some(profile), ClickHouseRetrieval.CandidatesPerLeg, Some(TestPreferences.rows(policy)))
      engine.createTables(plain("tables").tables).unsafeRunSync()
      engine.write(TestPreferences.choose(_, policy, "ann", IndexingChoice.Disable)).unsafeRunSync()
      val (ann, bob) = (Vector(Names.digest("ann")), Vector(Names.digest("bob")))
      val queues = new Queues(engine, wire, rounds, random)
      import queues.*
      println(s"pinned: $sources finished sources in each history, $rounds rounds; server ${OwnedServer.required.uri}; load ${load()}")

      val one = plain("expired-first")
      stuck(one, Vector("a-stuck"), expired(Vector.empty))
      val all = ids("room", sources)
      finished(one, all.take(sources / 2), Vector.empty)
      val half = polls(s"(a) a poll: one job of an expired source, ${sources / 2} sources finished after it", one.units(engine))
      finished(one, all.drop(sources / 2), Vector.empty)
      val whole = polls(s"(a) a poll: one job of an expired source, $sources sources finished after it", one.units(engine))
      println(f"    rows read for each source finished after the oldest unfinished job: ${(whole - half).toDouble / (sources - sources / 2)}%.2f (from the two lines above)")
      claims("(d) a claim in that queue", one.units(engine), "room0000", Set.empty)

      val refused = controlled("refusing-first")
      stuck(refused, Vector("a-stuck"), SourceRow("version-1", "digest", profile.id, 1L, "generation", eligible = true, archived = false, "", ann, parked = true, terms, None, None))
      finished(refused, all, bob)
      polls(s"(a) a poll: one job of a head whose owner refuses, $sources sources finished after it", refused.units(engine))
      claims("(d) a claim in that queue", refused.units(engine), "room0000", Set("bob"))

      List(sources / 100, sources / 10).foreach { jobs =>
        val spread = plain(s"spread-$jobs")
        val waiting = ids("stuck", jobs).grouped(math.max(1, jobs * Batch / sources)).toVector
        all.grouped(Batch).zipWithIndex.foreach { (group, part) =>
          waiting.lift(part).foreach(stuck(spread, _, expired(Vector.empty)))
          finished(spread, group, Vector.empty)
        }
        polls(s"(b) a poll: $jobs jobs of expired sources put evenly through the history of $sources finished sources", spread.units(engine))
      }

      List(sources / 10, sources).foreach { jobs =>
        val live = plain(s"live-$jobs")
        stuck(live, ids("stuck", jobs), expired(Vector.empty))
        polls(s"(c) a poll: $jobs jobs of expired sources and nothing else, one version of each row", live.units(engine))
        if (jobs == sources) claims("(d) a claim in that queue", live.units(engine), "stuck0000", Set.empty)
      }
    } finally {
      release.unsafeRunSync()
      db.close()
    }
  }

  private def units(args: Array[String]): Unit = {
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
