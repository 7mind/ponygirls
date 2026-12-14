package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.*
import chronicle.TransferCommandBindings.{Native, NativeRequest, Opener, Release}
import chronicle.plugins.{StoreLaunch, StoreModules}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.LostTargetCancellation.{Closed, Confirmation}
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.TransferPairSupport as Pair
import io.circe.Json
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.concurrent.{CountDownLatch, FutureTask}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicReference}
import ponygirls.clickhouse.EngineConfig
import ponygirls.runtime.StartFailure.unstage
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.{Failure, Success, Try, Using}

/** The abandoned ClickHouse target of `cancel UUID --target-is-lost H`, on a real owned PostgreSQL and a real owned ClickHouse:
  * after the declaration the target can neither complete, nor start, nor serve when it RETURNS. The run is the real
  * `TransferCommand.execute` with a test release whose Store opener delegates to the checked ClickHouse endpoint
  * (`ClickHouseCommandEndpoint.inspected`; the shipped release has none) and can be made unavailable without touching the
  * database. Both databases are read on newly acquired connections before the loss, after the declaration and after
  * every forbidden continuation; the command's lines only tell which invocation ended how. */
private[clickhouse] object LostTargetClickHouse extends munit.Assertions {
  private val privateMode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
  def run[A](io: IO[A]): A = io.unsafeRunSync()
  def same(obtained: Any, expected: Any, clue: => Any = ""): Unit = assertEquals[Any, Any](obtained, expected, clue)
  private def loadavg: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  def timed[A](name: String)(body: => A): A = {
    val before = loadavg; val started = System.nanoTime()
    try body finally println(f"lost-target PostgreSQL+ClickHouse case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $loadavg")
  }

  final class Hooks {
    @volatile var beforeCommit: ImportUnit => Unit = _ => ()
    @volatile var afterCommit: (ImportUnit, JournalEntry) => Unit = (_, _) => ()
    @volatile var afterVerify: Verified => Unit = _ => ()
    def clear(): Unit = { beforeCommit = _ => (); afterCommit = (_, _) => (); afterVerify = _ => () }
  }

  /** The very importer that the opener observed, delegating every method; only the hooks are added. A hook that parks
    * does so on a blocking thread, outside any database transaction of either side. */
  private final class Tap(base: StoreImport, hooks: Hooks) extends StoreImport {
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] = base.preflight(reservation, manifest, source)
    def reserve(admission: Admission): IO[TargetStanding] = base.reserve(admission)
    def journal(reservation: Reservation): IO[Progress] = base.journal(reservation)
    def committed(reservation: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = base.committed(reservation, sequence)
    def commit(unit: ImportUnit): IO[JournalEntry] =
      IO.blocking(hooks.beforeCommit(unit)) *> base.commit(unit).flatTap(entry => IO.blocking(hooks.afterCommit(unit, entry)))
    def fill(reservation: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] = base.fill(reservation, progress, bounds)
    def disable(cancelling: Cancelling): IO[Disabled] = base.disable(cancelling)
    def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = base.negativeDecision(id)
    def verifyAt(reservation: Reservation, witness: ReadbackWitness): IO[Verified] =
      base.verifyAt(reservation, witness).flatTap(verified => IO.blocking(hooks.afterVerify(verified)))
    def complete(verified: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] = base.complete(verified, retirement, root)
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = base.exporting(bounds)(work)
  }

  final case class Ran(code: Int, out: List[String], err: List[String]) {
    def text: String = (out ++ err).mkString("\n")
    def refusal: Option[String] = err.find(_.contains(" refused code=")).flatMap(_.split(" ").find(_.startsWith("code=")).map(_.drop("code=".length)))
    def hint: Option[String] = err.iterator.flatMap(_.split(" ").iterator).find(_.startsWith("confirm-target-lost=")).map(_.stripPrefix("confirm-target-lost="))
  }

  /** PostgreSQL as a fresh connection reads it: the standing, the control singleton, the keyed closed rows, the closed
    * row of the freeze under test, and whether its terminal evidence holds a negative decision or a hand-off. */
  final case class Pg(standing: SourceStanding, control: List[(String, String, Option[String])], receipts: List[(String, String)],
    closed: Option[Closed], evidence: (Boolean, Boolean))
  /** ClickHouse as freshly opened product reads and an independent read of its tables and of every row of `control` (the
    * journal and the heads) read it: the standing, the journal entries of a Reserved target and the negative decision. */
  type Image = (Vector[(String, String)], Vector[(Long, String, String, String, Long)])
  final case class Nat(standing: TargetStanding, entries: Vector[Option[JournalEntry]], negative: Option[NegativeDecision], image: Image)
  final case class State(pg: Pg, nat: Nat)

  final class World(val cfg: Config, val db: Database, val f: ClickHouseFixture, val dir: Path) {
    val scratch: Path = Files.createDirectory(dir.resolve("transfer"), privateMode)
    val archive: UUID = run(new PostgresTransferFence(db, Pair.inputs(cfg, db).binding).standing) match {
      case SourceStanding.Active(a) => a
      case other => throw new AssertionError(s"the fresh archive is not Active: $other")
    }
    val id: FreezeId = FreezeId(UUID.randomUUID())
    val stop = new AtomicBoolean(false)
    /** Every call of the release's opener, whether it was available or not. */
    val opens = new AtomicInteger(0)
    /** Whether the target can be acquired: false makes the opener fail before it touches ClickHouse, which stays untouched. */
    val available = new AtomicBoolean(true)
    val hooks = new Hooks
    private val files = new AtomicInteger(0)

    def json: Json = {
      val endpoint = f.db.endpoint
      val target = Json.obj("url" -> Json.fromString(endpoint.uri.toString), "database" -> Json.fromString(endpoint.database),
        "user" -> Json.fromString(endpoint.user))
      val named = endpoint.passwordFile.fold(target)(p => target.mapObject(_.add("passwordFile", Json.fromString(p.toString))))
      TransferCommandTestInputs.put(TransferCommandTestInputs.without(TransferCommandTestInputs.settings(cfg, archive, scratch), "mongodb"), "clickhouse", named)
    }
    private def spec(mode: String): TransferCommandConfig.Spec =
      TransferCommandConfig.parse(TransferCommandConfig.arguments(TransferCommandTestInputs.invocation("config.json", mode, id)), json)
    val authority: TransferCommandBindings.Authority = run(TransferCommandBindings.source(spec("run")).use(s => IO.pure(s.authority)))
    private val checkScratch: Path => Path = p => TransferCommandBindings.checkedScratchWithin(dir, p)

    /** The Store opener of ClickHouse for a test release: the checked endpoint's observation and its default importer. */
    private def delegate(target: TransferCommandConfig.Target, request: NativeRequest): Resource[IO, Native] = target match {
      case TransferCommandConfig.Target.ClickHouse(endpoint, waitFor) =>
        ClickHouseCommandEndpoint.inspected(new ClickHouseCommandEndpoint.Request(endpoint, waitFor, request, request.authority.defaultIndexing))
          .map((seen, importer) => new Native(seen, new Tap(importer, hooks)))
      case _ => Resource.eval(IO.raiseError[Native](TransferFailure(Refusal.TargetChanged)))
    }
    val release: Release = Release(None, Some(new Opener {
      def open(target: TransferCommandConfig.Target, request: NativeRequest): Resource[IO, Native] =
        Resource.eval(IO(opens.incrementAndGet())).flatMap { _ =>
          if (!available.get) Resource.eval(IO.raiseError[Native](TransferFailure(Refusal.Interrupted))) else delegate(target, request)
        }
    }))

    def invoke(mode: String, freeze: FreezeId = id, lost: Option[String] = None): Ran = {
      val path = dir.resolve(s"config-${files.incrementAndGet()}.json")
      Files.writeString(path, json.noSpaces)
      val out, err = ListBuffer.empty[String]
      val arguments = TransferCommandTestInputs.invocation(path.toString, mode, freeze) ++ lost.toList.flatMap(h => List(TransferCommandConfig.LostFlag, h))
      val code = run(TransferCommand.execute(arguments, release, IO(stop.get()),
        line => IO { out.synchronized { out += line }; () }, line => IO { err.synchronized { err += line }; () }, checkScratch))
      Ran(code.code, out.toList, err.toList)
    }

    def pg(): Pg = Using.resource(new Database(cfg, IndexProfileCatalog.current(cfg))) { d =>
      val fence = new PostgresTransferFence(d, authority.bindings)
      val (standing, closed) = run(fence.closedStanding(id))
      val evidence = run(fence.terminalEvidence(id))
      Pg(standing,
        d.transaction(c => Sql.rows(c, "SELECT archive::text, phase, witness::text FROM ch_transfer_control")(r => (r.getString(1), r.getString(2), Option(r.getString(3))))),
        d.transaction(c => Sql.rows(c, "SELECT freeze_id::text, receipt::text FROM ch_transfer_cancellations ORDER BY 1")(r => (r.getString(1), r.getString(2)))),
        closed, (evidence.cancellation.isEmpty, evidence.handoff.isEmpty))
    }
    def retire(reservation: Reservation, verified: Verified): Retirement =
      Using.resource(new Database(cfg, IndexProfileCatalog.current(cfg)))(d => run(new PostgresTransferFence(d, authority.bindings).retire(reservation, verified)))

    def request(frozen: Option[Frozen]): NativeRequest = new NativeRequest(authority, archive, id, frozen, Bounds.Production)
    /** A freshly opened importer of the target, as the command opens it, for the reads a case makes of it. */
    def native[A](frozen: Option[Frozen])(use: StoreImport => IO[A]): A =
      run(ClickHouseCommandEndpoint.inspected(new ClickHouseCommandEndpoint.Request(f.db.endpoint, 30.seconds, request(frozen), authority.defaultIndexing))
        .use((_, importer) => use(importer)))
    def image(): Image = {
      val tables = f.db.rows("SELECT name, ifNull(toString(total_rows), '-') AS n FROM system.tables WHERE database = currentDatabase() AND engine LIKE '%MergeTree' ORDER BY name")
        .map(row => row.text("name") -> row.text("n"))
      val control = f.db.rows("SELECT seq, kind, key, body, deleted FROM control ORDER BY seq, kind, key")
        .map(row => (row.whole("seq"), row.text("kind"), row.text("key"), row.text("body"), row.whole("deleted")))
      (tables, control)
    }
    def nat(frozen: Frozen): Nat = {
      val (standing, entries, negative) = native(Some(frozen)) { n => for {
        s <- n.standing(Some(id))
        es <- s match {
          case TargetStanding.Reserved(r, p) => (0L until p.sequence.value).toVector.traverse(i => n.committed(r, Sequence(i)))
          case _ => IO.pure(Vector.empty[Option[JournalEntry]])
        }
        decision <- n.negativeDecision(id)
      } yield (s, es, decision) }
      Nat(standing, entries, negative, image())
    }
    def state(frozen: Frozen): State = State(pg(), nat(frozen))

    /** An ordinary write to the source: refused by the fence's own state, told by SQLSTATE and never by text. */
    def sourceWriteRefused(): Unit = {
      val error = try { new PostgresArchive(db, cfg).ingest("a", chronicle.Fixtures.snapshot()); None } catch { case e: Throwable => Some(e) }
      val chain = error.toList.flatMap(e => Iterator.iterate[Throwable](e)(_.getCause).takeWhile(_ != null).toList)
      assert(chain.exists {
        case f: StorageFailure => f.state.contains(PostgresTransferFence.GuardState)
        case s: java.sql.SQLException => s.getSQLState == PostgresTransferFence.GuardState
        case _ => false
      }, s"expected the fence's refusal of a source write, got ${error.map(_.getClass.getName)}")
    }
    /** The first write PostgreSQL admits after the declaration, read back. */
    def sourceWriteAdmitted(): Unit = {
      val written = new PostgresArchive(db, cfg).ingest("a", chronicle.Fixtures.snapshot())
      same(new PostgresArchive(db, cfg).session("a", written.sessionId).id, written.sessionId)
    }
    /** The ordinary start and a writing unit of a handle that never started are refused by the guard of a transfer that is not
      * serving (`NotReady`), each told by its code. */
    def writersRefused(): Unit = {
      val ordinary = f.storage()
      val declaration = ArchiveDeclaration.of(ClickHouseFixture.config, IndexProfileCatalog.current(ClickHouseFixture.config))
      val started = intercept[TransferFailure](ordinary.start(declaration, _ => ()))
      val written = intercept[TransferFailure](ordinary.writing(_.put(EpochRow.row(ChronicleKinds.SecurityKey, 1))))
      same((started.code, written.code), (Refusal.NotReady, Refusal.NotReady))
    }
    /** The selected launch, serving and a strict command alike, is refused at its probe by the transfer standing's code, before
      * it delivers any store, listener or worker. */
    def launchRefused(): Unit = {
      def cause(attempt: => Any): Throwable = Try(attempt) match {
        case Failure(error) => unstage(error)._3
        case Success(delivered) => fail(s"the selected launch delivered $delivered")
      }
      ClickHouseSelectedFixture.file(ClickHouseSelectedFixture.settings(chronicle.Fixtures.config()), f.db.endpoint, None) { path =>
        List(
          cause(ClickHouseSelectedFixture.serve(path).use(_ => IO.unit).unsafeRunSync()),
          cause(DarkStoreProcess.command(path, StoreModules.production, StoreLaunch.Command("search-verify", Nil), EmbeddingIdentity.Watch.production, _ => ()).unsafeRunSync())
        ).foreach {
          case failure: TransferFailure => same(failure.code, Refusal.NotReady)
          case other => fail(s"not the refusal of the transfer standing: $other")
        }
      }
      // The dark start of a completed import reads this standing as a transfer that is not serving.
      val dark = intercept[ClickHouseImportedStoreStart.Refused](run(ClickHouseImportedStoreStart.probe(EngineConfig.production(f.db.endpoint))))
      same(dark.reason, ClickHouseImportedStoreStart.Reason.Standing)
    }
    def sanitized(ran: Ran*): Unit = ran.foreach { r =>
      assert(!r.text.contains(chronicle.Fixtures.databasePassword) && !r.text.contains(scratch.toString) && !r.text.contains(f.db.endpoint.uri.toString), "the lines name a secret or a location")
    }
    def refused(ran: Ran, code: Refusal): Unit = { same((ran.code, ran.refusal), (1, Some(code.toString)), ran.text); sanitized(ran) }
  }

  def inWorld[A](use: World => A): A =
    Pair.postgres { cfg =>
      Pair.started(cfg) { db =>
        ClickHouseFixture { f =>
          val parent = Files.createDirectories(TransferCommandTestInputs.path.resolve("lt2").resolve("scratch"))
          val dir = Files.createTempDirectory(parent, "lost-", privateMode)
          try use(new World(cfg, db, f, dir))
          finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.toVector).foreach(Files.delete)
        }
      }
    }

  private def beside[A](gate: CountDownLatch)(work: => A): FutureTask[A] = {
    val task = new FutureTask[A](() => try work finally gate.countDown())
    Thread.ofPlatform().daemon().start(task)
    task
  }

  private def generation(evidence: CommitEvidence): Long = evidence match {
    case CommitEvidence.Mongo(head, _) => head.generation
    case CommitEvidence.ClickHouse(head, _, _) => head.generation
  }
  /** One line of what both databases hold: nothing is printed that a secret or a location could be in. */
  private def note(name: String, when: String, s: State): Unit = {
    val target = s.nat.standing match {
      case TargetStanding.Reserved(_, p) => s"Reserved sequence=${p.sequence.value} entries=${s.nat.entries.size} lastHead=${s.nat.entries.lastOption.flatten.map(e => generation(e.evidence))}"
      case TargetStanding.Verified(v) => s"Verified readHead=${v.readHead.generation} verifiedHead=${v.verifiedHead.generation}"
      case other => other.toString.takeWhile(_ != '(')
    }
    println(s"  [$name] $when: PostgreSQL ${s.pg.standing.toString.takeWhile(_ != '(')} control=${s.pg.control.map(_._2)} receipts=${s.pg.receipts.size} lost=${s.pg.closed.exists(_.isInstanceOf[Closed.Lost])}; " +
      s"target $target negative=${s.nat.negative.nonEmpty}")
  }

  /** Before the loss: PostgreSQL Frozen with its singleton, no closed row, and the target at the standing under test. */
  private def standingIs(w: World, frozen: Frozen, verified: Boolean, s: State): Unit = {
    same(s.pg.standing, SourceStanding.Frozen(frozen))
    same(s.pg.control.map(c => (c._1, c._2, c._3.nonEmpty)), List((w.archive.toString, "Frozen", true)))
    same((s.pg.receipts, s.pg.closed, s.pg.evidence), (Nil, None, (true, true)))
    s.nat.standing match {
      case TargetStanding.Reserved(r, p) if !verified =>
        same((r.frozen, r.target), (frozen, frozen.request.successor))
        assert(p.sequence.value >= 2L)
        same(s.nat.entries.size.toLong, p.sequence.value)
        assert(s.nat.entries.forall(_.nonEmpty), "a committed unit has no journal entry")
      case TargetStanding.Verified(v) if verified =>
        same(v.reservation.frozen, frozen)
        assert(v.readHead != v.verifiedHead && v.readHead.generation < v.verifiedHead.generation, "both verification heads are expected")
      case other => fail(s"the target is not ${if (verified) "Verified" else "Reserved"}: $other")
    }
    same(s.nat.negative, None)
  }

  /** After the declaration: Active with the null singleton, exactly the keyed lost receipt of this freeze, no negative and no hand-off. */
  private def declaredIs(w: World, frozen: Frozen, p: Pg): Unit = {
    same(p.standing, SourceStanding.Active(w.archive))
    same(p.control, List((w.archive.toString, "Active", None)))
    same(p.receipts.map(_._1), List(w.id.value.toString))
    p.closed match {
      case Some(Closed.Lost(d)) => same((d.frozen, d.prior, d.reclaim, d.placement), (frozen, None, None, Manifest.Placement.Store))
      case other => fail(s"not the lost receipt of the freeze: $other")
    }
    same(p.evidence, (true, true))
  }

  /** Every forbidden continuation after the declaration, with the target reachable again, and what each leaves of both
    * databases. `parked`: the run is not interrupted but held on a latch at the standing (a unit past the runner's source
    * check, or just after the product's verification), and released only after the declaration. */
  def scenario(name: String, verified: Boolean, restoredBefore: Boolean, parked: Boolean): Unit =
    timed(name) { inWorld { w =>
      val reached = new CountDownLatch(1)
      val go = new CountDownLatch(1)
      val held = new AtomicReference[Option[ImportUnit]](None)
      // 1. A small real run, interrupted at the standing: stopped by a signal, or (parked) a unit still in flight.
      val running: Option[FutureTask[Ran]] = if (parked) {
        if (verified) w.hooks.afterVerify = _ => { reached.countDown(); go.await() }
        else w.hooks.beforeCommit = unit => if (unit.expected.sequence.value == 2L) { held.set(Some(unit)); reached.countDown(); go.await() }
        val task = beside(reached)(w.invoke("run"))
        reached.await()
        Some(task)
      } else {
        if (verified) w.hooks.afterVerify = _ => w.stop.set(true)
        else w.hooks.afterCommit = (_, entry) => if (entry.next.sequence.value >= 2L) w.stop.set(true)
        val first = w.invoke("run")
        same(first.code, 1, first.text)
        assert(first.out.isEmpty && first.err.exists(_.contains("status=unknown")), first.text)
        w.stop.set(false); w.hooks.clear()
        None
      }
      try {
        val SourceStanding.Frozen(frozen) = w.pg().standing: @unchecked
        val before = w.state(frozen)
        standingIs(w, frozen, verified, before)
        note(name, "before the loss", before)
        if (parked && !verified) before.nat.standing match {
          case TargetStanding.Reserved(_, p) => same(p.sequence.value, 2L)
          case other => fail(s"not Reserved: $other")
        }
        w.sourceWriteRefused()

        // 2. The target cannot be acquired: the ordinary cancel fails there, changes neither database and offers the declaration.
        w.available.set(false)
        val attempts = w.opens.get
        val failed = w.invoke("cancel")
        same((failed.code, w.opens.get), (1, attempts + 1))
        assert(failed.err.head.contains("status=unknown"), failed.text)
        val h = failed.hint.getOrElse(fail(s"no declaration was offered: ${failed.text}"))
        same(h, Confirmation.of(frozen).hex)
        w.sanitized(failed)
        same(w.state(frozen), before)

        // 3. The declaration: PostgreSQL alone decides, the target is never opened, whether it is back before or after.
        if (restoredBefore) w.available.set(true)
        val opens = w.opens.get
        val declared = w.invoke("cancel", lost = Some(h))
        same((declared.code, declared.err, declared.out.size), (0, Nil, 1), declared.text)
        same(w.opens.get, opens)
        w.sanitized(declared)
        w.available.set(true)
        val loss = w.state(frozen)
        declaredIs(w, frozen, loss.pg)
        same(loss.nat, before.nat)
        w.sourceWriteAdmitted()
        same(w.pg(), loss.pg)
        note(name, "after the declaration (and the first PostgreSQL write)", loss)

        // 4. A unit that was in flight past the runner's source check commits natively and nothing more: the loss
        //    transaction moved nothing of the target (above), the unit moves its own journal by exactly one entry.
        val settled: Nat = running.fold(loss.nat) { task =>
          go.countDown()
          val stale = task.get()
          w.refused(stale, Refusal.SourceChanged)
          val after = w.nat(frozen)
          if (verified) same(after, before.nat)
          else {
            (before.nat.standing, after.standing) match {
              case (TargetStanding.Reserved(r, p), TargetStanding.Reserved(r2, p2)) => same((r2, p2.sequence.value), (r, p.sequence.value + 1))
              case other => fail(s"the in-flight unit did not leave a Reserved target: $other")
            }
            same(after.entries.take(before.nat.entries.size), before.nat.entries)
            same(after.entries.last.map(_.digest), held.get.map(_.digest))
            // Rows were only added: every row of the target before the unit is still there, byte for byte.
            assert(after.image._2.size > before.nat.image._2.size && before.nat.image._2.toSet.subsetOf(after.image._2.toSet), "the delayed unit did not only add rows")
            same(after.negative, None)
          }
          same(w.pg(), loss.pg)
          note(name, s"after the released in-flight unit (${stale.refusal})", w.state(frozen))
          after
        }

        // 5. Every forbidden continuation is attempted, the target reachable, and both databases are read again after each.
        def unchanged(what: String): Unit = {
          val now = w.state(frozen)
          same(now.pg, loss.pg)
          same(now.nat, settled)
          note(name, s"after $what", now)
        }
        val reachable = w.opens.get
        w.refused(w.invoke("run", freeze = FreezeId(UUID.randomUUID())), Refusal.WrongReservation)
        same(w.opens.get, reachable + 1)
        unchanged("a run under a new ID: WrongReservation, refused before any freeze")
        List("run", "resume").foreach { m =>
          w.refused(w.invoke(m), Refusal.SourceChanged)
          unchanged(s"the same-ID $m: SourceChanged")
        }
        same(w.opens.get, reachable + 1)
        val told = w.invoke("cancel")
        same((told.code, told.refusal, told.out), (1, Some(LostTargetCancellation.DeclaredLostCode), declared.out))
        unchanged("an ordinary cancel: TargetDeclaredLost with the durable decision on stdout")
        val replay = w.invoke("cancel", lost = Some(h))
        same((replay.code, replay.out, replay.err), (0, declared.out, Nil))
        unchanged("the exact replay of the declaration")
        same(w.opens.get, reachable + 1)
        w.sanitized(told, replay)
        settled.standing match {
          case TargetStanding.Verified(v) =>
            same(intercept[TransferFailure](w.retire(v.reservation, v)).code, Refusal.WrongRetirement)
            unchanged("a retirement replayed from a fresh PostgreSQL handle: WrongRetirement")
          case _ => ()
        }
        assert(!settled.standing.isInstanceOf[TargetStanding.Complete])

        // 6. The returned target cannot serve: the selected launch and the writers of handles that never started refuse it.
        w.launchRefused()
        w.writersRefused()
        unchanged("the selected launch, the dark imported start and the writers of never-started handles")
      } finally go.countDown()
    } }

  /** The control: with no declaration the same resume reaches the target and moves its journal, and the ordinary cancel is
    * not told a declaration. */
  def control(): Unit =
    timed("control") { inWorld { w =>
      w.hooks.afterCommit = (_, entry) => if (entry.next.sequence.value >= 2L) w.stop.set(true)
      same(w.invoke("run").code, 1)
      w.stop.set(false); w.hooks.clear()
      val SourceStanding.Frozen(frozen) = w.pg().standing: @unchecked
      val before = w.state(frozen)
      standingIs(w, frozen, verified = false, before)

      // The resume that is refused SourceChanged after the declaration opens the target and continues it.
      val opens = w.opens.get
      w.hooks.afterCommit = (_, entry) => if (entry.next.sequence.value >= 4L) w.stop.set(true)
      val resumed = w.invoke("resume")
      assert(w.opens.get > opens, "the resume did not open the target")
      same(resumed.refusal, None, resumed.text)
      assert(resumed.err.exists(_.contains("status=unknown")), resumed.text)
      w.stop.set(false); w.hooks.clear()
      val moved = w.state(frozen)
      moved.nat.standing match {
        case TargetStanding.Reserved(_, p) => assert(p.sequence.value >= 4L, "the resume did not advance the journal")
        case other => fail(s"not Reserved: $other")
      }
      same(moved.pg, before.pg)

      // The ordinary cancel is not told the declaration: it disables the target and thaws the source.
      val cancelled = w.invoke("cancel")
      same((cancelled.code, cancelled.refusal, cancelled.out.size), (0, None, 1), cancelled.text)
      val closed = w.pg()
      same(closed.standing, SourceStanding.Active(w.archive))
      closed.closed match {
        case Some(Closed.Ordinary(_)) => ()
        case other => fail(s"not an ordinary closed cancellation: $other")
      }
      val negative = w.nat(frozen)
      assert(negative.standing.isInstanceOf[TargetStanding.Disabled] && negative.negative.nonEmpty, negative.standing.toString)
      w.sanitized(resumed, cancelled)
    } }
}

final class PostgresToClickHouseLostTargetCancelTest extends munit.FunSuite {
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound

  test("Reserved, partially copied; the target returns after the declaration") {
    LostTargetClickHouse.scenario("reserved, restored after", verified = false, restoredBefore = false, parked = false)
  }
  test("Reserved, partially copied; the target returns just before the declaration") {
    LostTargetClickHouse.scenario("reserved, restored before", verified = false, restoredBefore = true, parked = false)
  }
  test("a unit in flight past its source check commits after the declaration and buys no retirement, completion or serving") {
    LostTargetClickHouse.scenario("in-flight unit", verified = false, restoredBefore = false, parked = true)
  }
  test("control, no declaration: the same resume reaches the target and moves its journal, and the ordinary cancel disables it") {
    LostTargetClickHouse.control()
  }
}

final class PostgresToClickHouseLostTargetVerifiedTest extends munit.FunSuite {
  // Set by the coordinator at the merge (owner's rule Q626: three times the largest completed time, rounded up to
  // 15 s). The one case completed in 125.9 s (14 Dec, host load 35.6 to 35.4).
  override val munitTimeout: Duration = 390.seconds

  test("Verified before the source's retirement, the run parked after verification; the target returns just before the declaration") {
    LostTargetClickHouse.scenario("verified, parked, restored before", verified = true, restoredBefore = true, parked = true)
  }
}
