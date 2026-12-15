package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.PublicationFixtures.{message, request as ingestion}
import chronicle.TransferCommandBindings.{Native, NativeRequest, Opener, Release}
import chronicle.api.ContentView
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.Manifest.{Kind as Logical, Wire as _, *}
import chronicle.storage.transfer.TransferPairSupport as Pair
import io.circe.Json
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import ponygirls.clickhouse.Endpoint
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** What the three suites of the Store command on ClickHouse share: an owned PostgreSQL archive with a history written
  * through the product, an owned ClickHouse database, the command's own entrance (`TransferCommand.execute`) with a test
  * release that registers the actual adapter, and the reads a case makes of both databases on fresh connections after the
  * command ended. The command's lines only tell which invocation ended how. */
private[clickhouse] object StoreCommand {
  def run[A](io: IO[A]): A = io.unsafeRunSync()
  def same(obtained: Any, expected: Any, clue: => Any = ""): Unit = munit.Assertions.assertEquals[Any, Any](obtained, expected, clue)
  def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"store command PostgreSQL+ClickHouse case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }
  def names(dir: Path): Set[String] = Using.resource(Files.list(dir))(_.iterator().asScala.map(_.getFileName.toString).toSet)
  private val privateMode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))

  /** The receipts of the transfer that the target stores, by kind, counted over the newest version of each key. */
  val Receipts: Vector[String] = Vector("ch.transfer.state", "ch.transfer.verified", "ch.transfer.complete", "ch.transfer.negative", "ch.transfer.journal")

  /** What the target's native units cost, by phase: the evidence each committed unit returned and the time it took. */
  final class Measure {
    private val rows = ListBuffer.empty[(String, Double, Option[NativeCost.ClickHouse])]
    def add(label: String, seconds: Double, cost: Option[NativeCost.ClickHouse]): Unit = synchronized { rows += ((label, seconds, cost)); () }
    def longest: Double = synchronized(rows.map(_._2).maxOption.getOrElse(0.0))
    def summary: String = synchronized {
      rows.toList.groupBy(_._1).toList.sortBy(_._1).map { (label, all) =>
        val costs = all.flatMap(_._3)
        val priced = if (costs.isEmpty) "" else s" rowVersions=${costs.map(_.rowVersions).sum} (largest unit ${costs.map(_.rowVersions).max}) " +
          s"chargedBytes=${costs.map(_.chargedBytes).sum} (largest unit ${costs.map(_.chargedBytes).max}) stagedRows=${costs.map(_.stagedRows).sum} " +
          s"statementCharacters=${costs.map(_.statementCharacters).sum} (largest unit ${costs.map(_.statementCharacters).max})"
        f"$label: units=${all.size} total=${all.map(_._2).sum}%.1f s longest=${all.map(_._2).max}%.2f s$priced"
      }.mkString("\n    ")
    }
  }

  /** Where a case loses a reply, after the real native call returned. */
  final class Hooks {
    @volatile var afterCommit: (ImportUnit, JournalEntry) => Unit = (_, _) => ()
    @volatile var afterFill: JournalEntry => Unit = _ => ()
    @volatile var afterVerify: Verified => Unit = _ => ()
    @volatile var afterComplete: () => Unit = () => ()
  }

  /** The very importer that the adapter lent the command, delegating every method; only the hooks and the measurement are added. */
  final class Tap(base: StoreImport, hooks: Hooks, measure: Measure) extends StoreImport {
    private def priced(entry: JournalEntry): Option[NativeCost.ClickHouse] = entry.evidence match {
      case CommitEvidence.ClickHouse(_, cost, _) => Some(cost)
      case _ => None
    }
    private def measured(label: String)(work: IO[JournalEntry]): IO[JournalEntry] = work.timed.map { (took, entry) =>
      measure.add(label, took.toNanos / 1e9, priced(entry)); entry
    }
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] =
      base.preflight(reservation, manifest, source).timed.map { (took, admission) => measure.add("Preflight", took.toNanos / 1e9, None); admission }
    def reserve(admission: Admission): IO[TargetStanding] = base.reserve(admission)
    def journal(reservation: Reservation): IO[Progress] = base.journal(reservation)
    def committed(reservation: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = base.committed(reservation, sequence)
    def commit(unit: ImportUnit): IO[JournalEntry] = measured("Copy")(base.commit(unit)).flatTap(entry => IO(hooks.afterCommit(unit, entry)))
    def fill(reservation: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] =
      measured(progress.phase match { case _: Phase.Link => "Link"; case _ => "Fill" })(base.fill(reservation, progress, bounds)).flatTap(entry => IO(hooks.afterFill(entry)))
    def disable(cancelling: Cancelling): IO[Disabled] = base.disable(cancelling)
    def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = base.negativeDecision(id)
    def verifyAt(reservation: Reservation, witness: ReadbackWitness): IO[Verified] =
      base.verifyAt(reservation, witness).timed.map { (took, verified) => measure.add("VerifyAt", took.toNanos / 1e9, None); verified }
        .flatTap(verified => IO(hooks.afterVerify(verified)))
    def complete(verified: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] =
      base.complete(verified, retirement, root).timed.map { (took, done) => measure.add("Complete", took.toNanos / 1e9, None); done }
        .flatTap(_ => IO(hooks.afterComplete()))
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] =
      base.exporting(bounds)(work).timed.map { (took, result) => measure.add("Exporting", took.toNanos / 1e9, None); result }
  }

  final case class Ran(code: Int, out: List[String], err: List[String]) {
    def text: String = (out ++ err).mkString("\n")
    private def refusedLine: List[String] = err.find(_.contains(" refused code=")).toList.flatMap(_.split(" ").toList)
    private def token(name: String): Option[String] = refusedLine.find(_.startsWith(name + "=")).map(_.drop(name.length + 1))
    def refusal: Option[String] = token("code")
    def kind: Option[String] = token("kind")
    def range: Option[String] = token("range")
    /** The phase the command had reached when it refused. */
    def phaseAtRefusal: Option[String] = err.find(_.contains(" refused code=")).flatMap(_.split(" phase=").lift(1)).map(_.takeWhile(_ != '('))
    def unknown: Boolean = err.exists(_.contains(" interrupted status=unknown"))
    def sealedLine: Option[String] = err.find(_.contains(" sealed records=")).map(_.split(" sealed ").last)
  }
  /** The phases the command reported, in order, each once in a row. */
  def phasesOf(ran: Ran): List[String] = ran.err.flatMap(_.split(" phase=").lift(1)).map(_.takeWhile(_ != '(')).foldRight(List.empty[String]) {
    (phase, rest) => if (rest.headOption.contains(phase)) rest else phase :: rest
  }
  def inOrder(seen: List[String], wanted: List[String]): Boolean = {
    var rest = seen
    wanted.forall { w => val i = rest.indexOf(w); i >= 0 && { rest = rest.drop(i + 1); true } }
  }
  /** The seconds from each reported phase to the next, summed by phase name, in the order of first appearance. */
  private def timings(marks: List[(String, Long)], end: Long): String = {
    val spans = marks.zip(marks.drop(1).map(_._2) :+ end).map { case ((phase, at), next) => phase.takeWhile(_ != '(') -> (next - at) / 1e9 }
    val totals = spans.groupMapReduce(_._1)(_._2)(_ + _)
    spans.map(_._1).distinct.map(phase => f"$phase ${totals(phase)}%.1f").mkString(", ")
  }

  def phase(p: Phase): String = p match {
    case Phase.Copy(kind, _) => s"Copy($kind)"
    case _: Phase.Link => "Link"
    case _: Phase.Fill => "Fill"
    case Phase.Ready => "Ready"
  }
  def show(t: TargetStanding): String = t match {
    case TargetStanding.Empty(i) => s"Empty(head ${i.head.generation})"
    case TargetStanding.Reserved(_, p) => s"Reserved(sequence ${p.sequence.value}, ${phase(p.phase)})"
    case TargetStanding.Verified(v) => s"Verified(read head ${v.readHead.generation}, verified head ${v.verifiedHead.generation})"
    case TargetStanding.Complete(c) => s"Complete(head ${c.head.generation})"
    case TargetStanding.Disabled(_) => "Disabled"
    case TargetStanding.Occupied => "Occupied"
  }
  def show(s: SourceStanding): String = s match {
    case _: SourceStanding.Active => "Active"
    case _: SourceStanding.Frozen => "Frozen"
    case _: SourceStanding.Cancelling => "Cancelling"
    case _: SourceStanding.Retired => "Retired"
  }

  /** What the product answers about users and the two epochs: PostgreSQL's before the freeze, ClickHouse's after. */
  final case class Facts(users: Vector[(String, Option[String], Boolean, Option[String])], security: Long, indexing: Long)
  /** One revision as the source holds it before the freeze, read through the source's own product. */
  final case class Imported(session: UUID, revision: Int, messages: Seq[chronicle.api.Message], files: Seq[chronicle.api.RawFile])
  final case class History(owner: String, imported: Vector[Imported], facts: Facts)

  final class World(val cfg: Config, val db: Database, val f: ClickHouseFixture, val dir: Path) {
    val scratch: Path = Files.createDirectory(dir.resolve("transfer"), privateMode)
    val inputs: Pair.Inputs = Pair.inputs(cfg, db)
    val archive: UUID = run(new PostgresTransferFence(db, inputs.binding).standing) match {
      case SourceStanding.Active(a) => a
      case other => throw new AssertionError(s"the fresh archive is not Active: $other")
    }
    val id: FreezeId = FreezeId(UUID.randomUUID())
    val opened = new AtomicInteger(0)
    val hooks = new Hooks
    val measure = new Measure
    val owner: String = cfg.users.head.id
    private val owners: Vector[String] = cfg.users.map(_.id).sorted.toVector

    def clickhouse(endpoint: Endpoint): Json = {
      val target = Json.obj("url" -> Json.fromString(endpoint.uri.toString), "database" -> Json.fromString(endpoint.database), "user" -> Json.fromString(endpoint.user))
      endpoint.passwordFile.fold(target)(p => target.mapObject(_.add("passwordFile", Json.fromString(p.toString))))
    }
    def jsonFor(endpoint: Endpoint): Json =
      TransferCommandTestInputs.put(TransferCommandTestInputs.without(TransferCommandTestInputs.settings(cfg, archive, scratch), "mongodb"), "clickhouse", clickhouse(endpoint))
    def json: Json = jsonFor(f.db.endpoint)
    def spec(file: Json, freeze: FreezeId, mode: String): TransferCommandConfig.Spec =
      TransferCommandConfig.parse(TransferCommandConfig.arguments(TransferCommandTestInputs.invocation("config.json", mode, freeze)), file)
    val target: TransferCommandConfig.Target = spec(json, id, "run").target
    /** The command's own authority over this deployment: what it freezes with, and what the target's run is bound to. */
    val authority: TransferCommandBindings.Authority = run(TransferCommandBindings.source(spec(json, id, "run")).use(s => IO.pure(s.authority)))
    val checkScratch: Path => Path = p => TransferCommandBindings.checkedScratchWithin(dir, p)

    /** The release of the rehearsal: the actual adapter, observed by a count of its openings and tapped for hooks and costs. */
    val release: Release = Release(None, Some(new Opener {
      def open(selected: TransferCommandConfig.Target, request: NativeRequest): Resource[IO, Native] =
        ClickHouseStoreCommandOpener.opener.open(selected, request).map { native =>
          opened.incrementAndGet()
          new Native(native.observed, new Tap(native.importer, hooks, measure))
        }
    }))

    def invoke(mode: String, file: Json = json, freeze: FreezeId = id, via: Release = release): Ran = {
      val path = dir.resolve("config.json")
      Files.writeString(path, file.noSpaces)
      val out, err = ListBuffer.empty[String]
      val marks = ListBuffer.empty[(String, Long)]
      val started = System.nanoTime()
      val code = run(TransferCommand.execute(TransferCommandTestInputs.invocation(path.toString, mode, freeze), via, IO.pure(false),
        line => IO { out.synchronized { out += line }; () },
        line => IO { err.synchronized { err += line; line.split(" phase=").lift(1).foreach(p => marks += (p -> System.nanoTime())) }; () }, checkScratch))
      val total = (System.nanoTime() - started) / 1e9
      println(f"  command '$mode' exit ${code.code} in $total%.1f s (load $load): " + timings(marks.toList, System.nanoTime()))
      (out.toList ++ err.toList).foreach(line => println(s"    | $line"))
      Ran(code.code, out.toList, err.toList)
    }

    // The source, on a fresh connection each time.
    private def fresh[A](read: PostgresTransferFence => IO[A]): A =
      Using.resource(new Database(cfg, db.profiles))(d => run(read(new PostgresTransferFence(d, authority.bindings))))
    def sourceNow(): SourceStanding = fresh(_.standing)
    def evidenceNow(freeze: FreezeId = id): SourceTerminalEvidence = fresh(_.terminalEvidence(freeze))

    // The target: a fresh importer of the adapter, as the command opens it, for the reads a case makes of it.
    def request(frozen: Option[Frozen]): NativeRequest = new NativeRequest(authority, archive, id, frozen, Bounds.Production)
    def native[A](frozen: Option[Frozen])(use: StoreImport => IO[A]): A =
      run(ClickHouseStoreCommandOpener.opener.open(target, request(frozen)).use(n => use(n.importer)))
    def targetNow(frozen: Option[Frozen]): TargetStanding = native(frozen)(_.standing(Some(id)))

    // The target's own stored form, read by SQL on a connection of the fixture's.
    def tables(of: ClickHouseFixture = f): Vector[String] =
      of.db.rows("SELECT name FROM system.tables WHERE database = currentDatabase() ORDER BY name").map(_.text("name")).toVector
    def head(): Long = if (!tables().contains("control")) 0L else f.db.rows("SELECT max(seq) AS head FROM control WHERE kind = 'commit'").head.whole("head")
    def ledger(): Map[String, Long] = if (!tables().contains("control")) Map.empty else {
      val kinds = Receipts.map(k => s"'$k'").mkString(", ")
      f.db.rows(s"SELECT kind, count() AS n FROM (SELECT kind, key, argMax(deleted, seq) AS gone FROM control WHERE kind IN ($kinds) GROUP BY kind, key HAVING gone = 0) GROUP BY kind")
        .map(row => row.text("kind") -> row.whole("n")).toMap
    }
    def footprint(): (Long, Long) = {
      val row = f.db.rows("SELECT sum(rows) AS rows, sum(bytes_on_disk) AS bytes FROM system.parts WHERE active AND database = currentDatabase()").head
      row.whole("rows") -> row.whole("bytes")
    }
    def report(label: String, frozen: Option[Frozen]): Unit =
      println(s"  $label: source ${show(sourceNow())}; target ${show(targetNow(frozen))}; physical head ${head()}; receipts ${ledger().toList.sorted}")

    /** A history written through the product's own ingest: two sources of four messages each (eight keyed records, the most the
      * importer's census admits), with non-ASCII text. Read back through the source's product before the freeze. */
    def history(): History = {
      val pg = new PostgresArchive(db, cfg, RevisionLayoutPolicy.Epochs)
      def text(n: Int, prefix: String) = List.tabulate(n)(i => message(s"$prefix$i", i, if (i % 2 == 0) s"question $i λ🐎" else s"answer $i é"))
      val receipts = Vector(pg.ingest(owner, ingestion(text(4, "m"))), pg.ingest(owner, ingestion(text(4, "x"))))
      val imported = receipts.map { r =>
        val view = Some(ContentView(r.revision, None))
        Imported(r.sessionId, r.revision, pg.messages(owner, r.sessionId, 0, 100, view).messages, pg.raw(owner, r.sessionId, Some(r.revision)).files)
      }
      assert(imported.forall(i => i.messages.nonEmpty && i.files.nonEmpty), "the source holds no archive data")
      History(owner, imported, pgFacts())
    }
    def pgFacts(): Facts = {
      val read = new PostgresAccountUnits(db).read(r => owners.map(u => (u, r.login(u), r.enabled(u), r.credential(u))))
      val epochs = new PostgresEpochs(db)
      Facts(read, epochs.security(), epochs.indexing())
    }
    def serving(): ClickHouseStorage = f.storage(f.engine(), cfg)
    def chFacts(): Facts = {
      val ordinary = serving()
      Facts(ordinary.accounts.read(r => owners.map(u => (u, r.login(u), r.enabled(u), r.credential(u)))), ordinary.security(), ordinary.indexing())
    }
    /** What the ClickHouse product answers, through a store opened fresh after the command, equals what the source's product answered. */
    def importedEqual(h: History): Unit = {
      val ordinary = serving()
      h.imported.foreach { i =>
        same(ordinary.messages(h.owner, i.session, 0, 100, Some(ContentView(i.revision, None))).messages, i.messages)
        same(ordinary.rawStore(BlockBytes).raw(h.owner, i.session, Some(i.revision)).files, i.files)
      }
      same(chFacts(), h.facts)
    }

    /** An ordinary write to the source: refused by the fence's own state, told by SQLSTATE and never by text. */
    def sourceWriteRefused(): Unit = {
      val error = try { new PostgresArchive(db, cfg).ingest("a", Product.snapshot()); None } catch { case e: Throwable => Some(e) }
      val chain = error.toList.flatMap(e => Iterator.iterate[Throwable](e)(_.getCause).takeWhile(_ != null).toList)
      assert(chain.exists {
        case e: StorageFailure => e.state.contains(PostgresTransferFence.GuardState)
        case s: java.sql.SQLException => s.getSQLState == PostgresTransferFence.GuardState
        case _ => false
      }, s"expected the fence's refusal of a source write, got ${error.map(_.getClass.getName)}")
    }
    def sanitized(ran: Ran*): Unit = ran.foreach { r =>
      assert(!r.text.contains(Product.databasePassword) && !r.text.contains(scratch.toString) && !r.text.contains(f.db.endpoint.uri.toString) &&
        !r.text.contains(f.db.name), "the lines name a secret or a location")
    }
    def refused(ran: Ran, code: Refusal): Unit = { same(ran.code, 1, ran.text); same(ran.refusal, Some(code.toString), ran.text); sanitized(ran) }

    /** The terminal decision as the two databases hold it now: the source's Retired and the target's Complete, read through fresh
      * connections, agreeing on reservation, root and verification, with the heads in the order they were made, and the target's
      * own receipts: one verification, one completion, no negative decision. */
    def decision(): (Retirement, Complete) = {
      val SourceStanding.Retired(r) = sourceNow(): @unchecked
      val evidence = evidenceNow()
      val TargetStanding.Complete(c) = targetNow(Some(r.reservation.frozen)): @unchecked
      same(evidence.standing, SourceStanding.Retired(r))
      same((evidence.cancellation, evidence.handoff), (None, None))
      same(c.retirement, r)
      same(c.verified, r.verified)
      same(c.handoff, None)
      same(r.reservation.frozen.request.id, id)
      assert(r.verified.readHead.generation < r.verified.verifiedHead.generation && r.verified.verifiedHead.generation < c.head.generation,
        "the read, verified and completion heads are not in the order they were made")
      val receipts = ledger()
      same((receipts.contains("ch.transfer.verified"), receipts.contains("ch.transfer.complete"), receipts.contains("ch.transfer.negative")), (true, true, false), receipts)
      println(s"  decision: source Retired, target Complete; root ${r.reservation.root.hex}; target identity ${r.reservation.target.instance}; " +
        s"heads read ${r.verified.readHead.generation}, verified ${r.verified.verifiedHead.generation}, complete ${c.head.generation}; physical head ${head()}")
      (r, c)
    }

    // The planted change: a stored user of the target, in the store's own stored form, written by an independent engine.
    private def userKey: String = UserRow.kind.key(owner)
    def storedUser(): Option[StoredUser] = run(f.engine().read(_.get(UserRow.kind.name, userKey))).map(UserRow.value)
    def plant(change: StoredUser => StoredUser): Unit = {
      val current = storedUser().getOrElse(throw new AssertionError("the target holds no row of the user"))
      run(f.engine().write(_.put(UserRow.row(change(current)))))
    }
    def plantEnabled(enabled: Boolean): Unit = plant(_.copy(enabled = enabled))
    def plantCredential(credential: String): Unit = plant(_.copy(credential = credential))
    def sourceEnabled(): Boolean = new PostgresAccountUnits(db).read(_.enabled(owner))
  }

  def inWorld[A](use: World => A): A = Pair.postgres { cfg => Pair.started(cfg) { db => ClickHouseFixture { f => TransferCommandTestInputs.scratch { dir =>
    try use(new World(cfg, db, f, dir))
    finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.filter(_ != dir).toVector).foreach(Files.delete)
  }}}}
}
