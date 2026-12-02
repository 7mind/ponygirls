package ponygirls.clickhouse

import cats.effect.unsafe.implicits.global
import java.net.{StandardProtocolFamily, UnixDomainSocketAddress}
import java.nio.ByteBuffer
import java.nio.channels.{Channels, SocketChannel}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.concurrent.{ConcurrentHashMap, CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicReference}
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.collection.mutable
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Random

/** The engine's guarantees at a power loss: an on-demand acceptance, not a suite (the module's README, "Power loss").
  * It runs only inside `nix/tests/with-power-loss-clickhouse.py`, whose server keeps its data on an ext4 file system
  * that loses, at a cut, everything its kernel had not written to the disk. `scripts/test-power-loss.sh` is the one
  * command. Submitters commit units through two engines (two writers, as two processes); what each was told is kept
  * here, outside the disk; the power goes at a chosen point; the server starts on what survived; the log is audited
  * against what was told.
  *
  * Arguments: `name=value` pairs. `scenario` names the report; `seed`; `cuts` is a list of `point:count` or
  * `point:from-to` (a cut at each of that many writes of the disk after the point): `random`, `insert`, `readback`,
  * `acked`, `long` (`long:N-N`: after N units), `staged`, `merge-control`, `merge-staged`, `merged`, `removed`, `mutation`, `mutated`,
  * `start` (a second cut inside the server's start: at one of its `start-writes` writes or within `start-millis`),
  * `rekill` (a cut, units, then SIGKILL: what a later start has of the tokens recorded since), `race`;
  * `measure=N` counts the writes of N commits, of staged `INSERT`s and of starts instead; `tamper=1` changes the log
  * after the cycles and requires the audit to say so (the audit's own negative control);
  * `submitters=N` (4 when not given: two on each engine);
  * `power=kill` ends the server with SIGKILL where the power would go (nothing is lost); `fsync` is `engine` (the
  * tables as the engine makes them), `none`, `files` (`fsync_after_insert` alone) or `directories`; `merges=synced`
  * sets the two thresholds of a merged part's sync to 1 and `merges=unsynced` to 0, whatever the engine's tables say; `old-parts=N` sets `old_parts_lifetime` and `broken-parts=N`
  * `max_suspicious_broken_parts`; `expect=loss` is a negative control: the run fails unless acknowledged units are
  * lost. `renew=N` goes on in a new database after every N cycles: a cut takes back the merges of the kernel's last
  * half minute, so cuts a few seconds apart leave a table with ever more parts and the units ever slower (33 s a
  * cycle after 100 cuts in one database, 4 s at first). `cost=N` measures N merges instead. */
object PowerLossAcceptance {
  private val Accounts = 8
  private val Start = 1000L
  private val Chunks = StagedTable("power_chunks", List(StagedColumn.Text("body")))
  private val CommitText = "INSERT INTO control FORMAT JSONEachRow"
  private val StagedText = s"INSERT INTO ${Chunks.name} FORMAT JSONEachRow"
  /** A commit takes 30 ms here and a start of the server 0.6 s; a unit in doubt is resolved when the server answers
    * again, or its caller is told `outcome-unknown` after the unit's 60 s. */
  private val ProgressBound = 60.seconds
  private val UnitBound = 500.millis
  private val JoinBound = 90.seconds
  private val SettleSeconds = 10
  private val Outage = 20L

  private enum Outcome { case Committed, Absent, Unknown }
  private final class Finding(message: String) extends RuntimeException(message, null, false, false)

  /** The fixture's control socket: one line, one answer. */
  private final class Switch(socket: Path) {
    def ask(line: String): Either[String, String] = {
      val channel = SocketChannel.open(StandardProtocolFamily.UNIX)
      try {
        channel.connect(UnixDomainSocketAddress.of(socket))
        channel.write(ByteBuffer.wrap((line + "\n").getBytes(StandardCharsets.UTF_8)))
        val answer = new String(Channels.newInputStream(channel).readAllBytes(), StandardCharsets.UTF_8).trim
        if (answer == "ok" || answer.startsWith("ok ")) Right(answer.drop(3)) else Left(answer)
      } finally channel.close()
    }
    def done(line: String): String = ask(line).fold(reason => throw new IllegalStateException(s"the fixture's `$line`: $reason"), identity)
  }

  /** The engine's wire with a place to act at the next commit or staged `INSERT`, and the last commit it saw acknowledged. */
  private final class Tap(val inner: Wire) extends Wire {
    val commit = new AtomicReference[WireRequest => WireAnswer](null)
    val staged = new AtomicReference[WireRequest => WireAnswer](null)
    @volatile var acknowledged: Option[WireRequest] = None
    def send(request: WireRequest): WireAnswer = {
      val text = request.query.collectFirst { case ("query", value) => value }.getOrElse("")
      val act = if (text == CommitText) commit.getAndSet(null) else if (text == StagedText) staged.getAndSet(null) else null
      val answer = if (act == null) inner.send(request) else act(request)
      if (text == CommitText && answer.status == 200) acknowledged = Some(request)
      answer
    }
  }

  /** What a submitter remembers between cycles: its next unit and the rows of its acknowledged units that are not deleted. */
  private final class Submitter(val index: Int, seed: Long) {
    val choice = new Random(seed)
    var next = 1
    val live = mutable.ArrayBuffer.empty[String]
  }
  /** What a unit wrote, by the hashes of its texts: its own rows by key, and the rows it staged by ordinal. */
  private final case class Written(rows: List[(String, Int)], deleted: Option[String], staged: Vector[Int])
  private final case class Manifest(from: Int, to: Int, amount: Long, rows: Int, deleted: Option[String], stage: Option[(String, Int)])
  private object Manifest {
    def read(text: String): Manifest = text.split(' ') match {
      case Array(from, to, amount, rows, deleted, stage, staged) =>
        Manifest(from.toInt, to.toInt, amount.toLong, rows.toInt, Option.when(deleted != "-")(deleted), Option.when(stage != "-")(stage -> staged.toInt))
    }
  }

  def main(arguments: Array[String]): Unit = {
    val options = arguments.toList.map(_.split("=", 2)).collect { case Array(name, value) => name -> value }.toMap
    val server = OwnedServer.required
    val switch = new Switch(Path.of(sys.env.getOrElse("PONYGIRLS_POWER_LOSS_SOCKET", throw new IllegalStateException("refused: not inside nix/tests/with-power-loss-clickhouse.py"))))
    val run = new Run(server, switch, options)
    val passed = try run.all() finally run.close()
    if (!passed) sys.exit(1)
  }

  private final class Run(server: OwnedServer, switch: Switch, options: Map[String, String]) {
    private val scenario = options.getOrElse("scenario", "power")
    private val seed = options.getOrElse("seed", "1").toLong
    private val killOnly = options.get("power").contains("kill")
    private val expectLoss = options.get("expect").contains("loss")
    private val random = new Random(seed)
    private val logs = Path.of(sys.env("PONYGIRLS_POWER_LOSS_LOGS"))
    private val evidence = sys.env.get("PONYGIRLS_POWER_LOSS_EVIDENCE").map(Path.of(_))
    private val lines = mutable.ArrayBuffer.empty[String]
    private var db = new TestDatabase(server)
    private var prepared = false
    private val told = new ConcurrentHashMap[String, Outcome]
    private var decided = Map.empty[String, Boolean]
    private val count = options.getOrElse("submitters", "4").toInt
    private var submitters = Vector.tabulate(count)(index => new Submitter(index, seed * 31 + index))
    /** What a submitter does once, right after one of its units was acknowledged, before it makes the next. */
    private val afterAcknowledgement = new AtomicReference[String => Unit](null)
    private val committed = new AtomicInteger
    private val fault = new AtomicReference[String](null)
    private var starts = 1L
    private val serverLines = mutable.LinkedHashMap.empty[String, (Int, String)]
    private val detached = mutable.LinkedHashMap.empty[String, Long]
    private var (cycles, cutsFired, lostUnits, lostCycles, tokensProbed, tokensLost, resent, resentRefused, slotGaps) = (0, 0, 0, 0, 0, 0, 0, 0, 0L)
    private val inDoubt = new AtomicInteger
    private var mostDetached = 0L
    private var repairs = 0
    private val wrote = new ConcurrentHashMap[String, Written]
    private val fresh = new java.util.concurrent.ConcurrentLinkedQueue[String]
    private val sampler = new Random(seed + 7)
    /** By point: the tokens probed after a start and how many of them were still in the window. */
    private val window = mutable.LinkedHashMap.empty[String, (Int, Int)]
    /** By point: the armed cuts that came, and how many of them while the call they were armed for had not returned. */
    private val inFlight = mutable.LinkedHashMap.empty[String, (Int, Int)]
    private var operator = Option.empty[String]
    private val startWrites = options.getOrElse("start-writes", "4").toInt
    private val startMillis = options.getOrElse("start-millis", "400").toInt
    private val points = mutable.LinkedHashMap.empty[String, Int]

    private def say(line: String): Unit = { println(s"power-loss[$scenario]: $line"); lines += line }
    def close(): Unit = {
      evidence.foreach(directory => Files.write(directory.resolve(s"$scenario-seed$seed.txt"), lines.asJava))
      try db.close() catch { case _: Throwable => () }
    }

    /** A statement of the test's own, straight to the server. A kept connection that the server's end closed fails a
      * first request: a read is then asked again. */
    private def rows(text: String): Vector[Record] = {
      def attempt(left: Int): Vector[Record] = try db.rows(text) catch { case _: AssertionError if left > 0 => Thread.sleep(200); attempt(left - 1) }
      attempt(5)
    }
    private def table(name: String): String = s"${db.name}.$name"

    /** The tables as the engine makes them, then what the scenario forces on them: a switch of this harness, not of the engine. */
    private def prepare(): Unit = if (!prepared) {
      val forced = (options.getOrElse("fsync", "engine") match {
        case "engine" => Nil
        case "none" => List("fsync_after_insert = 0", "fsync_part_directory = 0")
        case "files" => List("fsync_part_directory = 0")
        case "directories" => List("fsync_after_insert = 0")
      }) ++ options.get("merges").toList.flatMap { merges =>
        val threshold = if (merges == "synced") 1 else 0
        List(s"min_rows_to_fsync_after_merge = $threshold", s"min_compressed_bytes_to_fsync_after_merge = $threshold")
      } ++
        options.get("old-parts").map(seconds => s"old_parts_lifetime = ${seconds.toInt}").toList ++
        options.get("broken-parts").map(parts => s"max_suspicious_broken_parts = ${parts.toInt}").toList
      if (forced.nonEmpty) List("control", Chunks.name).foreach(name => db.command(s"ALTER TABLE $name MODIFY SETTING ${forced.mkString(", ")}"))
      val settings = rows(s"SELECT name, extract(create_table_query, 'SETTINGS (.*)$$') AS settings FROM system.tables WHERE database = '${db.name}' AND name IN ('control', '${Chunks.name}') ORDER BY name")
      settings.foreach(found => say(s"table ${found.text("name")}: ${found.text("settings")}"))
      prepared = true
    }

    private def engines(taps: Vector[Tap], units: UnitLimits): Vector[(ClickHouseEngine, cats.effect.IO[Unit])] =
      taps.map(tap => ClickHouseEngine.over(tap, Engines.config(db, units), Pace.system).evalTap(_.createTables(List(Chunks))).allocated.unsafeRunSync())

    private def text(choice: Random, length: Int): String = Vector.fill(length)(('a' + choice.nextInt(26)).toChar).mkString

    /** One unit: a transfer between two accounts read as a range, some rows of its own, a delete of a row of an
      * earlier unit, rows staged under a stage it records, and a row that says all of that. */
    private def unit(submitter: Submitter, engine: ClickHouseEngine): Unit = {
      val id = s"u${submitter.index}-${submitter.next}"
      submitter.next += 1
      val choice = submitter.choice
      var made: Written = null
      val outcome = engine.write { view =>
        val held = view.range(KeyRange("acct", "", None, Accounts + 1, reverse = false)).map(found => found.key.toInt -> found.body.toLong).toMap
        val List(from, to) = choice.shuffle((0 until Accounts).toList).take(2)
        val amount = choice.between(1, 51).toLong
        if (held.size != Accounts || held(from) < amount) None
        else {
          view.put(Engines.row("acct", from.toString, (held(from) - amount).toString))
          view.put(Engines.row("acct", to.toString, (held(to) + amount).toString))
          val own = List.tabulate(choice.nextInt(7))(index => s"$id/$index" -> text(choice, choice.between(10, 2000)))
          own.foreach((key, body) => view.put(Engines.row("row", key, body)))
          val deleted = Option.when(submitter.live.nonEmpty && choice.nextInt(3) == 0)(submitter.live(choice.nextInt(submitter.live.size)))
          deleted.foreach(view.delete("row", _))
          if (choice.nextInt(4) == 0) view.put(Engines.row("scratch", id, "to be deleted by a mutation"))
          var bodies = Vector.empty[String]
          val stage = Option.when(choice.nextInt(3) == 0) {
            val opened = view.staging.open(Chunks, "power", id)
            val count = choice.between(1, 9)
            bodies = Vector.fill(count)(text(choice, choice.between(10, 3000)))
            bodies.zipWithIndex.grouped(4).foreach(batch => opened.insert(batch.map((body, ordinal) => StagedRow(ordinal.toLong, List(StagedValue.Text(body))))))
            view.record(opened) -> count
          }
          view.put(Engines.row("unit", id, s"$from $to $amount ${own.size} ${deleted.getOrElse("-")} ${stage.fold("- 0")((name, count) => s"$name $count")}"))
          made = Written(own.map((key, body) => key -> body.hashCode), deleted, bodies.map(_.hashCode))
          Some(made)
        }
      }.attempt.unsafeRunSync()
      outcome match {
        case Right(Some(written)) =>
          told.put(id, Outcome.Committed)
          wrote.put(id, written)
          fresh.add(id)
          submitter.live ++= written.rows.map(_._1)
          written.deleted.foreach(submitter.live -= _)
          committed.incrementAndGet()
          val act = afterAcknowledgement.getAndSet(null)
          if (act != null) act(id)
        case Right(None) => ()
        case Left(StorageFailure(StorageFailureClass.OutcomeUnknown, _)) => told.put(id, Outcome.Unknown); inDoubt.incrementAndGet(); if (made != null) wrote.put(id, made)
        case Left(_: StorageFailure) => told.put(id, Outcome.Absent)
        case Left(failure: ClickHouseFailure) if failure.kind != ClickHouseFailure.Kind.Fault =>
          told.put(id, Outcome.Absent)
          if (failure.kind == ClickHouseFailure.Kind.Unavailable) Thread.sleep(Outage)
        // The writers' queue did not take the unit (it waited behind one in doubt): the unit did not start.
        case Left(_: ponygirls.runtime.RuntimeFailure) => told.put(id, Outcome.Absent)
        case Left(other) =>
          told.put(id, Outcome.Unknown)
          fault.compareAndSet(null, s"unit $id: $other")
      }
    }

    private def awaitCommits(more: Int): Unit = {
      val (target, deadline) = (committed.get + more, System.nanoTime + ProgressBound.toNanos + more * UnitBound.toNanos)
      while (committed.get < target && fault.get == null) {
        if (System.nanoTime > deadline) throw new Finding(s"the submitters committed ${committed.get - (target - more)} of $more units in $ProgressBound")
        Thread.sleep(2)
      }
      if (fault.get != null) throw new Finding(s"an engine failed: ${fault.get}")
    }

    private def cut(): String = if (killOnly) { switch.done("kill"); "the server killed, nothing lost" } else { cutsFired += 1; "power cut now: " + switch.done("cut") }
    /** Waits for the cut that was armed; a cut that the disk's writes did not reach is made at once instead. */
    private def settle(): String = switch.done(s"settle $SettleSeconds") match {
      case fired if fired.startsWith("fired") => cutsFired += 1; fired
      case _ => "the armed write did not come; " + cut()
    }
    private def arm(after: Int, tear: Int): Unit = { switch.done(s"arm $after $tear"); () }
    private def tear(): Int = if (random.nextInt(4) == 0) 512 * random.between(1, 8) else 0
    private def direct(statement: String): Boolean = db.direct.execute(Statement(statement, Nil, Nil, Payload.Alone), 60.seconds) match {
      case Answer.Done(_) => true
      case _ => false
    }
    private def ran(statement: String): Unit = if (!direct(statement)) throw new Finding(s"`$statement` did not run")
    private def parts(name: String, active: Boolean): Set[String] =
      rows(s"SELECT name FROM system.parts WHERE database = '${db.name}' AND table = '$name' AND active = ${if (active) 1 else 0}").map(_.text("name")).toSet
    private def await(latch: CountDownLatch): Unit = if (!latch.await(ProgressBound.toSeconds, TimeUnit.SECONDS)) throw new Finding("no statement of the kind the cut waits for was sent")

    /** Makes the cut of one cycle and says what it was. */
    private def power(point: String, after: Int, taps: Vector[Tap]): String = {
      val reached = new CountDownLatch(1)
      /** Counts an armed cut that came, and whether the call it was armed for had not returned then. */
      def came(settled: String, flying: Boolean): String = {
        if (settled.startsWith("fired")) inFlight.updateWith(point)(seen => Some(seen.fold((1, if (flying) 1 else 0))((cuts, inside) => (cuts + 1, inside + (if (flying) 1 else 0)))))
        settled
      }
      def atInsert(place: AtomicReference[WireRequest => WireAnswer], torn: Int): String = {
        val state = new AtomicReference[String]("in flight")
        place.set { request => arm(after, torn); reached.countDown(); val answer = taps(0).inner.send(request); state.set(s"answered ${answer.status}"); answer }
        await(reached)
        val settled = settle()
        s"armed at write $after after the INSERT was sent" + (if (torn > 0) s", torn after $torn bytes" else "") + s" (the INSERT when the power went: ${state.get}): " + came(settled, state.get == "in flight")
      }
      def replaced(name: String, statement: String, mode: String): String = mode match {
        case "during" =>
          arm(after, 0)
          val returned = try direct(statement) catch { case _: Throwable => false }
          s"armed at write $after after `$statement` was sent (the statement when the power went: ${if (returned) "had returned" else "in flight"}): " + came(settle(), !returned)
        case "done" =>
          val sources = parts(name, active = true)
          ran(statement)
          s"just after `$statement` returned (${(parts(name, active = false) & sources).size} of the ${sources.size} parts it replaced still on the disk): " + cut()
        case "removed" =>
          val sources = parts(name, active = true)
          ran(statement)
          val deadline = System.nanoTime + (options.getOrElse("old-parts", "480").toLong + 30).seconds.toNanos
          while ((parts(name, active = false) & sources).nonEmpty && System.nanoTime < deadline) Thread.sleep(100)
          val left = (parts(name, active = false) & sources).size
          awaitCommits(3)
          s"after `$statement` returned, the ${sources.size} parts it replaced were removed ($left left) and three more units committed: " + cut()
      }
      awaitCommits(if (point == "long") after else random.between(3, 25))
      point match {
        case "random" => cut()
        case "long" => s"after $after units since the last start, with the merges they brought: " + cut()
        case "acked" =>
          val unit = new AtomicReference[String]("")
          afterAcknowledgement.set { id => unit.set(s"right after unit $id was acknowledged to its submitter: " + cut()); reached.countDown() }
          await(reached)
          unit.get
        case "insert" => atInsert(taps(0).commit, tear())
        case "staged" => atInsert(taps(0).staged, tear())
        case "readback" =>
          val slot = new AtomicReference[String]("")
          taps(0).commit.set { request =>
            val answer = taps(0).inner.send(request)
            if (answer.status == 200) { slot.set(request.query.collectFirst { case ("insert_deduplication_token", token) => token }.getOrElse("")); slot.set(slot.get + ": " + cut()) }
            reached.countDown()
            answer
          }
          await(reached)
          s"after the server acknowledged the INSERT of ${slot.get}, before the engine read the slot back"
        case "race" =>
          // The first attempt is sent and runs in the server; the engine is told that its answer was lost and repeats
          // the block at once: the repeat is answered while the first attempt may still be syncing its part.
          val state = new AtomicReference[String]("in flight")
          taps(0).commit.set { request =>
            arm(after, 0)
            val first = new Thread(() => try { val answer = taps(0).inner.send(request); state.set(s"answered ${answer.status}") } catch { case _: Throwable => () })
            first.setDaemon(true)
            first.start()
            reached.countDown()
            throw WireLost(WireLost.Reason.Connection)
          }
          await(reached)
          val settled = settle()
          s"armed at write $after after a commit's first INSERT was sent and its repeat followed (the first INSERT when the power went: ${state.get}): " + came(settled, state.get == "in flight")
        case "merge-control" | "merge" => replaced("control", s"OPTIMIZE TABLE ${table("control")} FINAL", "during")
        case "merge-staged" => replaced(Chunks.name, s"OPTIMIZE TABLE ${table(Chunks.name)} FINAL", "during")
        case "merged" => val name = if (random.nextBoolean()) "control" else Chunks.name; replaced(name, s"OPTIMIZE TABLE ${table(name)} FINAL", "done")
        case "removed" => val name = if (random.nextInt(3) == 0) Chunks.name else "control"; replaced(name, s"OPTIMIZE TABLE ${table(name)} FINAL", "removed")
        case "mutation" => replaced("control", s"ALTER TABLE ${table("control")} DELETE WHERE kind = 'scratch' SETTINGS mutations_sync = 1", "during")
        case "mutated" => replaced("control", s"ALTER TABLE ${table("control")} DELETE WHERE kind = 'scratch' SETTINGS mutations_sync = 1", if (options.contains("old-parts")) "removed" else "done")
        case "start" =>
          // A start makes few writes of the disk before it answers (`measure`): half of these cuts come at one of
          // them, half at a time inside the start.
          val first = cut()
          if (random.nextBoolean()) {
            val write = random.between(1, startWrites + 1)
            arm(write, 0)
            val started = switch.ask("start")
            s"$first; then armed at write $write of the server's start (the start when the power went: ${started.fold(_ => "had not answered", _ => "had answered")}): " + came(settle(), started.isLeft)
          } else {
            val millis = random.between(1, startMillis)
            val answer = switch.done(s"start-cut $millis")
            cutsFired += 1
            s"$first; then the power cut $millis ms into the server's start (${if (answer.contains("answered=0")) "it had not said that it was ready" else "it had said that it was ready"}): " + came("fired " + answer, answer.contains("answered=0"))
          }
        case "rekill" =>
          // What a later start, after no loss, has of the tokens that were recorded since a power loss.
          val first = cut()
          start()
          awaitCommits(5)
          switch.done("kill")
          s"$first; the server started, five more units committed, and the server was killed, nothing lost"
      }
    }

    /** Starts the server on what the disk holds and keeps what it logged about its parts. */
    private def start(): Unit = {
      val running = switch.ask("counters").isRight && (try { db.rows("SELECT 1 AS one"); true } catch { case _: Throwable => false })
      if (!running) switch.ask("start") match {
        case Left(reason) => throw new Finding(s"the server does not start on what survived: $reason")
        case Right(answer) => starts = answer.split(' ').collectFirst { case field if field.startsWith("starts=") => field.drop(7).toLong }.getOrElse(starts)
      }
      val log = logs.resolve(s"server.$starts.log")
      // A table that the start refused: what the server said, then what its message tells an operator to do, so that
      // the audit can say what is there afterwards.
      val attached = try { rows("SELECT count() AS rows FROM control"); rows(s"SELECT count() AS rows FROM ${Chunks.name}"); true } catch { case _: AssertionError => false }
      if (!attached) {
        val refusal = (if (Files.exists(log)) Files.readAllLines(log).asScala.toList else Nil).filter(_.contains("Suspiciously many")).map(_.replaceFirst("^.*?(Suspiciously many \\([^)]*\\)).*?(Cannot attach table `[^`]*`.`[a-z_]*`).*$", "$1 … $2").replaceAll("ponygirls_test_[0-9a-f]+", "<db>").take(200)).distinct
        switch.done("kill")
        switch.done("force-restore")
        switch.ask("start") match {
          case Left(reason) => throw new Finding(s"the server did not attach the tables (${refusal.mkString("; ")}) and does not start with flags/force_restore_data: $reason")
          case Right(answer) => starts = answer.split(' ').collectFirst { case field if field.startsWith("starts=") => field.drop(7).toLong }.getOrElse(starts)
        }
        operator = Some(s"a start that needed an operator: ${if (refusal.isEmpty) "a table was not attached" else refusal.mkString("; ")}; started again with flags/force_restore_data, and the audit above is of that start")
      }
      if (Files.exists(logs.resolve(s"server.$starts.log"))) Files.readAllLines(logs.resolve(s"server.$starts.log")).asScala.foreach { line =>
        if ((line.contains("<Error>") || line.contains("<Warning>")) && !line.contains("Integrity check of the executable") && line.matches(".*(?i)(broken|detach|suspicious|corrupt|temporary director|unexpected|checksum|cannot|no columns|doesn't exist).*")) {
          val message = line.replaceFirst("^.*?<(Error|Warning)> ", "<$1> ")
          val shape = message.replaceAll("[0-9a-f]{8}-[0-9a-f-]{27}", "<uuid>").replaceAll("ponygirls_test_[0-9a-f]+", "<db>").replaceAll("/store/[0-9a-f]{3}/", "/store/<x>/").replaceAll("[0-9]+", "N").take(150)
          serverLines.updateWith(shape)(seen => Some(seen.fold((1, message.take(420)))((count, example) => (count + 1, example))))
        }
      }
      val before = detached.values.sum
      rows(s"SELECT table, reason, count() AS parts FROM system.detached_parts WHERE database = '${db.name}' GROUP BY table, reason").foreach { found =>
        detached.update(s"${found.text("table")} ${found.text("reason")}", found.whole("parts"))
      }
      mostDetached = mostDetached.max(detached.values.sum - before)
    }

    /** The log against what the submitters were told. Returns the units told committed that are not there. */
    private def audit(where: String): (List[String], List[String]) = {
      val problems = mutable.ArrayBuffer.empty[String]
      val slots = rows("SELECT seq, count() AS rows, countIf(kind = 'commit') AS headers, countIf(kind = 'unit') AS units, countIf(kind = 'acct') AS accounts, " +
        "countIf(kind = 'row' AND deleted = 0) AS own, countIf(kind = 'row' AND deleted = 1) AS deletes, uniqExact(_block_number) AS blocks, anyIf(key, kind = 'unit') AS unit, " +
        "anyIf(body, kind = 'unit') AS manifest, anyIf(prev, kind = 'commit') AS prev, anyIf(void, kind = 'commit') AS void FROM control WHERE kind IN ('commit', 'unit', 'acct', 'row') GROUP BY seq ORDER BY seq")
      val present = mutable.LinkedHashMap.empty[String, Manifest]
      slots.foreach { slot =>
        val seq = slot.whole("seq")
        def has(name: String, wanted: Long): Unit = if (slot.whole(name) != wanted) problems += s"slot $seq: $name ${slot.whole(name)}, expected $wanted (a unit in part)"
        has("headers", 1)
        has("blocks", 1)
        if (slot.whole("void") == 1) has("rows", 1)
        else if (slot.whole("units") == 0) { has("accounts", Accounts); has("rows", Accounts + 1L) }
        else {
          val manifest = Manifest.read(slot.text("manifest"))
          present.update(slot.text("unit"), manifest)
          has("units", 1); has("accounts", 2); has("own", manifest.rows); has("deletes", manifest.deleted.size)
          has("rows", 4L + manifest.rows + manifest.deleted.size)
        }
      }
      val links = slots.map(slot => Chain.Link(slot.whole("seq"), slot.whole("prev")))
      if (Chain.check(None, links) != Right(links.lastOption.map(_.slot))) problems += s"the headers are not one chain: ${Chain.check(None, links)}"
      if (links.headOption.exists(first => first.slot != 1 || first.prev != 0)) problems += s"the log begins at slot ${links.head.slot} after ${links.head.prev}: its beginning is gone"
      slotGaps = links.lastOption.fold(0L)(_.slot) - links.size
      val answered = told.asScala.toMap
      val lost = answered.collect { case (id, Outcome.Committed) if !present.contains(id) => id }.toList.sorted
      problems ++= answered.collect { case (id, Outcome.Absent) if present.contains(id) => s"unit $id was told not committed and is there" }
      problems ++= present.keys.filterNot(answered.contains).map(id => s"unit $id is there and no submitter made it")
      problems ++= decided.collect { case (id, was) if present.contains(id) != was => s"unit $id was ${if (was) "there" else "absent"} at an earlier audit and is ${if (was) "absent" else "there"} now" }
      decided = answered.keys.map(id => id -> present.contains(id)).toMap
      val held = rows("SELECT key, argMax(body, seq) AS balance FROM control WHERE kind = 'acct' GROUP BY key").map(found => found.text("key").toInt -> found.text("balance").toLong).toMap
      val replayed = present.values.foldLeft((0 until Accounts).map(_ -> Start).toMap)((state, unit) => state.updated(unit.from, state(unit.from) - unit.amount).updated(unit.to, state(unit.to) + unit.amount))
      if (slots.nonEmpty && held.values.sum != Accounts * Start) problems += s"the balances sum to ${held.values.sum}"
      if (slots.nonEmpty && replayed != held) problems += "replaying the units that are there does not give the balances"
      val gone = rows("SELECT key FROM (SELECT key, argMax(deleted, seq) AS gone FROM control WHERE kind = 'row' GROUP BY key) WHERE gone = 1").map(_.text("key")).toSet
      val deleted = present.values.flatMap(_.deleted).toSet
      if (gone != deleted) problems += s"deleted rows: ${(gone -- deleted).size} that no unit deleted, ${(deleted -- gone).size} that a unit deleted and are there"
      val staged = rows(s"SELECT source, stage, count() AS rows, uniqExact(ordinal) AS ordinals, max(ordinal) AS last FROM ${Chunks.name} GROUP BY source, stage")
        .map(found => (found.text("source"), found.text("stage")) -> (found.whole("rows"), found.whole("ordinals"), found.whole("last"))).toMap
      present.foreach { case (id, manifest) => manifest.stage.foreach { (stage, count) =>
        if (!staged.get((id, stage)).contains((count.toLong, count.toLong, count - 1L))) problems += s"unit $id names stage $stage of $count rows; the table holds ${staged.get((id, stage))}"
      } }
      // The same units through a reading unit of an engine: those acknowledged since the last audit and twenty earlier
      // ones. Their own rows by key, with the texts they were written with, and the rows of their stages by ordinal.
      val recent = Iterator.continually(fresh.poll()).takeWhile(_ != null).toList
      val asked = (recent ++ sampler.shuffle(present.keys.toList).take(20)).distinct.filter(id => present.contains(id) && wrote.containsKey(id))
      if (asked.nonEmpty && problems.isEmpty && lost.isEmpty) {
        val (reader, release) = ClickHouseEngine.over(new Tap(db.wire()), Engines.config(db, Engines.Units), Pace.system).allocated.unsafeRunSync()
        try asked.foreach { id =>
          val (written, manifest) = (wrote.get(id), present(id))
          problems ++= reader.read { view =>
            val found = mutable.ArrayBuffer.empty[String]
            if (view.get("unit", id).isEmpty) found += s"unit $id: an engine does not read its row"
            if (written.rows.nonEmpty) view.getAll(written.rows.map((key, _) => "row" -> key), Nil).rows.zip(written.rows).foreach {
              case (Some(row), (_, hash)) => if (row.body.hashCode != hash) found += s"unit $id: an engine reads row ${row.key} with another text"
              case (None, (key, _)) => if (!deleted(key)) found += s"unit $id: an engine does not read row $key and no unit deleted it"
            }
            manifest.stage.foreach { (stage, count) =>
              val staged = view.staged(Chunks, "power", id, stage, 0, count + 1)
              if (staged.map(_.ordinal) != Vector.range(0L, count.toLong) || staged.flatMap(_.values.collect { case StagedValue.Text(body) => body.hashCode }) != written.staged)
                found += s"unit $id: the rows of stage $stage that an engine reads are not the ones staged"
            }
            found.toList
          }.unsafeRunSync()
        } catch { case failure: ClickHouseFailure => problems += s"an engine could not read the units: $failure" } finally release.unsafeRunSync()
      }
      say(s"  audit $where: ${asked.size} units read through an engine; ${slots.size} slots, head ${links.lastOption.fold(0L)(_.slot)}, ${present.size} units there, told committed ${answered.count(_._2 == Outcome.Committed)}, not committed ${answered.count(_._2 == Outcome.Absent)}, " +
        s"unknown ${answered.count(_._2 == Outcome.Unknown)}; lost ${lost.size}; other problems ${problems.size}")
      (lost, problems.toList)
    }

    private def sent(statement: Statement): Unit = {
      def attempt(left: Int): Unit = db.direct.execute(statement) match {
        case Answer.Done(_) => ()
        case other => if (left > 0) { Thread.sleep(200); attempt(left - 1) } else throw new AssertionError(s"the statement did not run: $other")
      }
      attempt(3)
    }
    private def slotOf(request: WireRequest): Option[Long] = request.query.collectFirst { case ("insert_deduplication_token", token) if token.startsWith("slot-") => token.drop(5).toLong }

    /** What the deduplication window is after a start, asked straight after it: a block of one row that no unit reads,
      * by a writer registered now, under the token of the slot that was acknowledged last before the server went away
      * and of the two slots below it. A token that is still in the window drops the row. The last block the first
      * engine saw acknowledged is also sent again as it was sent: that one carries the session id of the incarnation
      * that is gone and is refused by the constraint `registered`, before deduplication is asked. */
    private def tokens(point: String, before: Vector[Option[WireRequest]]): String = {
      val writer = "probe-" + java.util.UUID.randomUUID()
      sent(Statements.register(writer))
      val slots = before.flatten.flatMap(slotOf).maxOption.toList.flatMap(top => (top - 2 to top).filter(_ >= 1))
      val kept = slots.count { slot =>
        val now = rows("SELECT toUnixTimestamp64Milli(now64(3)) AS now").head.whole("now")
        val key = s"$cycles-$slot"
        val line = s"""{"seq":$slot,"kind":"probe","key":"$key","commit_id":"probe","writer":"$writer","issued_at":"${now / 1000}.${"%03d".format(now % 1000)}","valid_until":"9999999999.000"}""" + "\n"
        sent(Statements.commit(slot, line.getBytes(StandardCharsets.UTF_8)))
        rows(s"SELECT count() AS rows FROM control WHERE kind = 'probe' AND key = '$key'").head.whole("rows") == 0
      }
      window.updateWith(point)(seen => Some(seen.fold((slots.size, kept))((probed, held) => (probed + slots.size, held + kept))))
      before.headOption.flatten.foreach { request =>
        val answer = db.wire().send(request)
        resent += 1
        if (answer.status != 200 && answer.exceptionCode.contains("469") && new String(answer.body, StandardCharsets.UTF_8).contains(ControlTable.Registered)) resentRefused += 1
        else say(s"  a block sent again after the start was answered ${answer.status} ${answer.exceptionCode}")
      }
      if (slots.isEmpty) "no block was acknowledged before" else s"of the tokens of slots ${slots.head} to ${slots.last}, $kept of ${slots.size} were still in the window after the start"
    }

    private def cycle(point: String, after: Int): Unit = {
      cycles += 1
      points.updateWith(point)(count => Some(count.getOrElse(0) + 1))
      fault.set(null)
      operator = None
      val taps = Vector.fill(2)(new Tap(db.wire()))
      val units = if (point == "race") Engines.Units.copy(repeatPause = 5.millis) else Engines.Units
      val opened = try engines(taps, units) catch { case failure: Throwable => throw new Finding(s"the engine does not open: $failure") }
      prepare()
      if (told.isEmpty) {
        opened.head._1.write(view => (0 until Accounts).foreach(account => view.put(Engines.row("acct", account.toString, Start.toString)))).unsafeRunSync()
        // What a cut is to lose is units, not the tables' definitions and what this harness set on them: one sync of a
        // file on the disk commits the file system's journal, and with it everything that was made before.
        val channel = java.nio.channels.FileChannel.open(Path.of(sys.env("PONYGIRLS_OWNED_CLICKHOUSE_ROOT"), "disk", "harness-sync"),
          java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE)
        try { channel.write(ByteBuffer.wrap(Array[Byte](1))); channel.force(true) } finally channel.close()
      }
      val stop = new AtomicBoolean(false)
      val threads = submitters.map { submitter =>
        val thread = new Thread(() => while (!stop.get && fault.get == null) unit(submitter, opened(submitter.index % 2)._1), s"submitter-${submitter.index}")
        thread.start()
        thread
      }
      val before = committed.get
      var failed = Option.empty[Finding]
      val described = try {
        val what = power(point, after, taps)
        val before = taps.map(_.acknowledged)
        start()
        val probed = tokens(point, before)
        // The units that follow the start: a failure here is judged with the audit, which says what the log lost.
        try awaitCommits(2) catch { case found: Finding => failed = Some(found) }
        s"$what; $probed"
      } finally {
        stop.set(true)
        threads.foreach(_.join(JoinBound.toMillis))
        val stuck = threads.filter(_.isAlive).map(_.getName)
        opened.foreach { case (_, release) => try release.unsafeRunSync() catch { case _: Throwable => () } }
        if (stuck.nonEmpty) throw new Finding(s"${stuck.mkString(", ")} did not end within $JoinBound of the cut")
      }
      say(s"cycle $cycles, $point: $described; ${committed.get - before} units committed in the cycle")
      if (described.contains("e2fsck")) repairs += 1
      val (lost, found) = audit(s"after cycle $cycles")
      val problems = found ++ Option(fault.get).map(failure => s"an engine failed: $failure") ++ failed.map(_.getMessage) ++ operator
      if (lost.nonEmpty || problems.nonEmpty) {
        lostUnits += lost.size
        lostCycles += 1
        (lost.take(12).map(id => s"told committed and not there: $id") ++ problems.take(12)).foreach(line => say(s"  FOUND: $line"))
        val kept = if (expectLoss) "nothing (a negative control)" else switch.ask(s"keep $scenario-seed$seed-cycle$cycles").merge
        throw new Finding(s"cycle $cycles ($point, write $after): ${lost.size} acknowledged units lost, ${problems.size} other problems; kept: $kept")
      }
    }

    /** After a loss in a negative control the log is not one the model can go on with: a new database. */
    private def renew(): Unit = {
      try db.close() catch { case _: Throwable => () }
      db = new TestDatabase(server)
      prepared = false
      told.clear()
      decided = Map.empty
      submitters = Vector.tabulate(count)(index => new Submitter(index, seed * 31 + index + cycles * 1000L))
    }

    /** What a merge costs with and without the sync of the merged part: the same parts of 40 units merged each way in turn. */
    private def cost(rounds: Int): Boolean = {
      val taps = Vector.fill(2)(new Tap(db.wire()))
      val opened = engines(taps, Engines.Units)
      prepare()
      opened.head._1.write(view => (0 until Accounts).foreach(account => view.put(Engines.row("acct", account.toString, Start.toString)))).unsafeRunSync()
      val taken = mutable.LinkedHashMap.empty[(String, String), Vector[Double]]
      for (round <- 1 to rounds; mode <- List("0", "1")) {
        List("control", Chunks.name).foreach(name => db.command(s"ALTER TABLE $name MODIFY SETTING min_rows_to_fsync_after_merge = $mode, min_compressed_bytes_to_fsync_after_merge = $mode"))
        (1 to 40).foreach(_ => unit(submitters(0), opened(0)._1))
        List("control", Chunks.name).foreach { name =>
          val parts = rows(s"SELECT count() AS parts FROM system.parts WHERE database = '${db.name}' AND table = '$name' AND active").head.whole("parts")
          val started = System.nanoTime
          ran(s"OPTIMIZE TABLE ${table(name)} FINAL")
          val millis = (System.nanoTime - started) / 1e6
          taken.updateWith((name, mode))(seen => Some(seen.getOrElse(Vector.empty) :+ millis))
          say(f"round $round: OPTIMIZE FINAL of $name, $parts parts, sync of the merged part $mode: $millis%.1f ms")
        }
      }
      opened.foreach(_._2.unsafeRunSync())
      taken.foreach { case ((name, mode), all) => say(f"$name, sync of the merged part $mode: median ${all.sorted.apply(all.size / 2)}%.1f ms, least ${all.min}%.1f, most ${all.max}%.1f over ${all.size} merges") }
      true
    }

    /** The audit's own negative control (`tamper=1`), after the cycles: by mutations of this harness a row of one unit
      * gets another text, a staged row of one unit likewise, and a row of one unit is removed. The audits that follow
      * must say each: the two texts by the units read through an engine, the missing row as a unit in part. */
    private def tampered(): Boolean = {
      val said = mutable.LinkedHashMap.empty[String, Boolean]
      def audited(what: String, wanted: String): Unit = {
        val (_, problems) = audit(what)
        problems.take(3).foreach(line => say(s"  the audit says: $line"))
        said.update(what, problems.exists(_.contains(wanted)))
      }
      val key = submitters.flatMap(_.live).head
      fresh.add(key.takeWhile(_ != '/'))
      ran(s"ALTER TABLE ${table("control")} UPDATE body = 'another text' WHERE kind = 'row' AND key = '$key' SETTINGS mutations_sync = 1")
      audited("after a row of a unit got another text", "with another text")
      val staged = wrote.asScala.toList.sortBy(_._1).collectFirst { case (id, written) if written.staged.nonEmpty && told.get(id) == Outcome.Committed => id }.get
      fresh.add(staged)
      ran(s"ALTER TABLE ${table(Chunks.name)} UPDATE body = 'another text' WHERE source = '$staged' AND ordinal = 0 SETTINGS mutations_sync = 1")
      audited("after a staged row of a unit got another text", "are not the ones staged")
      ran(s"ALTER TABLE ${table("control")} DELETE WHERE kind = 'row' AND key = '$key' SETTINGS mutations_sync = 1")
      audited("after a row of a unit was removed", "a unit in part")
      said.foreach((what, fired) => say(s"the audit $what: ${if (fired) "says so" else "DOES NOT SAY SO"}"))
      said.values.forall(identity)
    }

    /** What the sweeps are sized by: the writes of the disk that a commit's `INSERT`, a staged one and a start make. */
    private def measure(units: Int): Boolean = {
      val taps = Vector.fill(2)(new Tap(db.wire()))
      val opened = engines(taps, Engines.Units)
      prepare()
      opened.head._1.write(view => (0 until Accounts).foreach(account => view.put(Engines.row("acct", account.toString, Start.toString)))).unsafeRunSync()
      def events(): Long = switch.done("counters").split(' ').collectFirst { case field if field.startsWith("events=") => field.drop(7).toLong }.get
      val taken = mutable.LinkedHashMap("a commit's INSERT" -> mutable.ArrayBuffer.empty[Long], "a staged INSERT" -> mutable.ArrayBuffer.empty[Long])
      def counted(name: String)(request: WireRequest): WireAnswer = { val before = events(); val answer = taps(0).inner.send(request); taken(name) += events() - before; answer }
      (1 to units).foreach { _ =>
        taps(0).commit.set(counted("a commit's INSERT"))
        taps(0).staged.set(counted("a staged INSERT"))
        unit(submitters(0), opened(0)._1)
      }
      opened.foreach(_._2.unsafeRunSync())
      taken.foreach { (name, all) => if (all.nonEmpty) say(s"$name, one submitter: writes of the disk until its answer: median ${all.sorted.apply(all.size / 2)}, least ${all.min}, most ${all.max} over ${all.size}") }
      val starts = (1 to 5).map { _ =>
        switch.done("kill")
        val answer = switch.done("start").split(' ').map(_.split('=')).collect { case Array(name, value) => name -> value }.toMap
        answer("writes") -> answer("seconds")
      }
      say(s"a start of the server after SIGKILL: writes of the disk until it answered: ${starts.map(_._1).mkString(", ")}; seconds: ${starts.map(_._2).mkString(", ")}")
      true
    }

    def all(): Boolean = options.get("cost").map(rounds => cost(rounds.toInt)).orElse(options.get("measure").map(units => measure(units.toInt))).getOrElse {
      val plan = options.getOrElse("cuts", "random:10").split(',').toList.flatMap { item =>
        item.split(':') match {
          case Array(point, range) if range.contains('-') => val Array(from, to) = range.split('-').map(_.toInt); (from to to).map(point -> _)
          case Array(point, count) => List.fill(count.toInt)(point -> 0)
        }
      }.map((point, after) => point -> (if (after > 0) after else random.between(1, 60)))
      say(s"seed $seed; ${plan.size} cycles; ${if (killOnly) "SIGKILL of the server instead of a power cut" else "power cuts"}; options ${options.toList.sorted.map((name, value) => s"$name=$value").mkString(" ")}")
      var findings = List.empty[String]
      val started = System.nanoTime
      plan.iterator.takeWhile(_ => findings.isEmpty || expectLoss).foreach { (point, after) =>
        def record(message: String): Unit = {
          findings ::= message
          say(s"FINDING: $message")
          if (expectLoss) { try start() catch { case _: Throwable => () }; renew() }
        }
        try cycle(point, after) catch {
          case found: Finding => record(found.getMessage)
          // A statement of the audit that the server did not run: what the server says of its tables is in its log.
          case failed: AssertionError => record(s"cycle $cycles ($point, write $after): ${failed.getMessage}; kept: ${switch.ask(s"keep $scenario-seed$seed-cycle$cycles").merge}")
        }
        if (findings.isEmpty && !expectLoss && options.get("renew").exists(every => cycles % every.toInt == 0)) {
          say(s"a new database after $cycles cycles")
          renew()
        }
      }
      if (findings.isEmpty && !expectLoss && !options.contains("tamper")) try {
        val opened = engines(Vector.fill(2)(new Tap(db.wire())), Engines.Units)
        try { fault.set(null); val before = committed.get; (0 until 6).foreach(index => unit(submitters(index % count), opened(index % 2)._1)); awaitCommits(before + 2 - committed.get) }
        finally opened.foreach(_._2.unsafeRunSync())
        val (lost, problems) = audit("at the end, after engines opened anew committed")
        if (lost.nonEmpty || problems.nonEmpty) throw new Finding(s"at the end: lost ${lost.take(12)}, problems ${problems.take(12)}")
      } catch { case found: Finding => findings ::= found.getMessage; say(s"FINDING: ${found.getMessage}") }
      say(s"${cycles} cycles in ${(System.nanoTime - started) / 1000000000L} s: ${points.map((point, count) => s"$point $count").mkString(", ")}; cuts made $cutsFired; cycles with a finding $lostCycles; acknowledged units lost $lostUnits; " +
        s"units told `outcome-unknown` ${inDoubt.get}; gaps in the slot numbers at the end $slotGaps")
      say(s"tokens of the slot acknowledged last before the server went away and of the two below it, asked straight after the start, by point (asked, still in the window): ${window.map { case (point, (probed, held)) => s"$point $probed, $held" }.mkString("; ")}")
      say(s"blocks acknowledged before the server went away and sent again as they were sent: $resent, refused by the constraint `registered` (deduplication is not asked): $resentRefused")
      say(s"cuts after which the kernel refused the file system until e2fsck repaired it (a write torn inside the journal): $repairs")
      say(s"armed cuts that came, by point (cuts, of which while the call they were armed for had not returned): ${if (inFlight.isEmpty) "none" else inFlight.map { case (point, (cuts, inside)) => s"$point $cuts, $inside" }.mkString("; ")}")
      say(s"parts detached in the test's database, by table and reason: ${if (detached.isEmpty) "none" else detached.map((key, parts) => s"$key: $parts").mkString("; ")}; most at one start: $mostDetached")
      serverLines.toList.sortBy(-_._2._1).take(12).foreach { case (_, (times, example)) => say(s"server log, $times times, e.g.: $example") }
      if (options.contains("tamper")) {
        val said = findings.isEmpty && tampered()
        say(if (said) "audit control: the audit said each of the three changes that were made to the log" else "audit control FAILED: the audit did not say a change that was made to the log")
        said
      } else if (expectLoss) {
        say(if (lostUnits > 0) s"negative control: the cuts lost $lostUnits acknowledged units in $lostCycles of $cycles cycles" else "negative control FAILED: no acknowledged unit was lost: the mechanism does not test what these settings are for")
        lostUnits > 0
      } else {
        say(if (findings.isEmpty) "PASSED: every check held at every cut" else s"FAILED: ${findings.reverse.mkString(" | ")}")
        findings.isEmpty
      }
    }
  }
}
