package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{Fixtures as Product, *}
import chronicle.TransferCommandBindings.{Native, NativeRequest, Opener, Release}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.LostTargetCancellation.{Closed, Confirmation}
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.TransferPairSupport
import io.circe.Json
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.concurrent.{CountDownLatch, FutureTask}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicReference}
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoInventory, MongoLimits, ServerSuite, TestDatabase}
import ponygirls.runtime.DatabaseWait
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The abandoned MongoDB target of `cancel UUID --target-is-lost H`, on a real owned PostgreSQL and a real owned MongoDB:
  * after the declaration the target can neither complete, nor start, nor serve when it RETURNS. The run is the real
  * `TransferCommand.execute` with a test release whose opener delegates to MongoDB's own and can be made unavailable
  * (without touching the database). Both databases are read on newly acquired connections before the loss, after the
  * declaration and after every forbidden continuation; the command's lines only tell which invocation ended how. */
final class PostgresToMongoLostTargetCancelTest extends ServerSuite {
  // Set by the coordinator at the merge (owner's rule Q626: three times the largest completed time, rounded up to
  // 15 s). The seven cases completed in 20.5 to 36.2 s (14 Dec, host load 28 to 44).
  override val munitTimeout: Duration = 120.seconds

  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def same(obtained: Any, expected: Any, clue: => Any = ""): Unit = assertEquals[Any, Any](obtained, expected, clue)
  private def loadavg: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = loadavg; val started = System.nanoTime()
    try body finally println(f"lost-target PostgreSQL+MongoDB case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $loadavg")
  }

  private final class Hooks {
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

  private final case class Ran(code: Int, out: List[String], err: List[String]) {
    def text: String = (out ++ err).mkString("\n")
    def refusal: Option[String] = err.find(_.contains(" refused code=")).flatMap(_.split(" ").find(_.startsWith("code=")).map(_.drop("code=".length)))
    def hint: Option[String] = err.iterator.flatMap(_.split(" ").iterator).find(_.startsWith("confirm-target-lost=")).map(_.stripPrefix("confirm-target-lost="))
  }

  /** PostgreSQL as a fresh connection reads it: the standing, the control singleton, the keyed closed rows, the closed
    * row of the freeze under test, and whether its terminal evidence holds a negative decision or a hand-off. */
  private final case class Pg(standing: SourceStanding, control: List[(String, String, Option[String])], receipts: List[(String, String)],
    closed: Option[Closed], evidence: (Boolean, Boolean))
  /** MongoDB as freshly opened product reads and an independent inventory read it: the standing, the journal entries
    * of a Reserved target, the negative decision, the head, and every collection with its documents. */
  private type Image = (Vector[BsonDocument], Vector[(String, String, BsonDocument, Vector[BsonDocument], Option[UUID], Vector[BsonDocument])])
  private final case class Nat(standing: TargetStanding, entries: Vector[Option[JournalEntry]], negative: Option[NegativeDecision], head: Long, image: Image)
  private final case class State(pg: Pg, nat: Nat)

  private def image(db: TestDatabase): Image = {
    val observed = MongoInventory.read(db.endpoint, MongoLimits.production)
    (observed.headRows, observed.objects.map(o => (o.name, o.kind, o.options, o.indexes, o.uuid, db.rows(o.name))).sortBy(_._1))
  }

  private final class World(val mongo: TestDatabase, val config: Config, val db: Database, val dir: Path) {
    val scratch: Path = Files.createDirectory(dir.resolve("transfer"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
    val archive: UUID = run(new PostgresTransferFence(db, TransferPairSupport.inputs(config, db).binding).standing) match {
      case SourceStanding.Active(a) => a
      case other => throw new AssertionError(s"the fresh archive is not Active: $other")
    }
    val id: FreezeId = FreezeId(UUID.randomUUID())
    val stop = new AtomicBoolean(false)
    /** Every call of the release's opener, whether it was available or not. */
    val opens = new AtomicInteger(0)
    /** Whether the target can be acquired: false makes the opener fail before it touches MongoDB, which stays untouched. */
    val available = new AtomicBoolean(true)
    val hooks = new Hooks
    private val files = new AtomicInteger(0)

    def json: Json = TransferCommandTestInputs.put(TransferCommandTestInputs.settings(config, archive, scratch), "mongodb",
      Json.obj("url" -> Json.fromString(mongo.endpoint.uri), "database" -> Json.fromString(mongo.endpoint.database)))
    private def spec(mode: String): TransferCommandConfig.Spec =
      TransferCommandConfig.parse(TransferCommandConfig.arguments(TransferCommandTestInputs.invocation("config.json", mode, id)), json)
    val authority: TransferCommandBindings.Authority = run(TransferCommandBindings.source(spec("run")).use(s => IO.pure(s.authority)))
    private val checkScratch: Path => Path = p => TransferCommandBindings.checkedScratchWithin(dir, p)

    val release: Release = Release(Some(new Opener {
      def open(target: TransferCommandConfig.Target, request: NativeRequest): Resource[IO, Native] =
        Resource.eval(IO(opens.incrementAndGet())).flatMap { _ =>
          if (!available.get) Resource.eval(IO.raiseError[Native](TransferFailure(Refusal.Interrupted)))
          else MongoCommandEndpoint.opener.open(target, request).map(native => new Native(native.observed, new Tap(native.importer, hooks)))
        }
    }), None)

    def invoke(mode: String, freeze: FreezeId = id, lost: Option[String] = None): Ran = {
      val path = dir.resolve(s"config-${files.incrementAndGet()}.json")
      Files.writeString(path, json.noSpaces)
      val out, err = ListBuffer.empty[String]
      val arguments = TransferCommandTestInputs.invocation(path.toString, mode, freeze) ++ lost.toList.flatMap(h => List(TransferCommandConfig.LostFlag, h))
      val code = run(TransferCommand.execute(arguments, release, IO(stop.get()),
        line => IO { out.synchronized { out += line }; () }, line => IO { err.synchronized { err += line }; () }, checkScratch))
      Ran(code.code, out.toList, err.toList)
    }

    def pg(): Pg = Using.resource(new Database(config, IndexProfileCatalog.current(config))) { d =>
      val fence = new PostgresTransferFence(d, authority.bindings)
      val (standing, closed) = run(fence.closedStanding(id))
      val evidence = run(fence.terminalEvidence(id))
      Pg(standing,
        d.transaction(c => Sql.rows(c, "SELECT archive::text, phase, witness::text FROM ch_transfer_control")(r => (r.getString(1), r.getString(2), Option(r.getString(3))))),
        d.transaction(c => Sql.rows(c, "SELECT freeze_id::text, receipt::text FROM ch_transfer_cancellations ORDER BY 1")(r => (r.getString(1), r.getString(2)))),
        closed, (evidence.cancellation.isEmpty, evidence.handoff.isEmpty))
    }
    def retire(reservation: Reservation, verified: Verified): Retirement =
      Using.resource(new Database(config, IndexProfileCatalog.current(config)))(d => run(new PostgresTransferFence(d, authority.bindings).retire(reservation, verified)))

    def request(frozen: Option[Frozen]): NativeRequest = new NativeRequest(authority, archive, id, frozen, Bounds.Production)
    /** A freshly opened importer of the target, as the command opens it, for the reads a case makes of it. */
    def native[A](frozen: Option[Frozen])(use: StoreImport => IO[A]): A =
      run(MongoCommandEndpoint.open(mongo.endpoint, DatabaseWait.defaultBound, request(frozen)).use(n => use(n.importer)))
    def head: Long = mongo.store(ServerSuite.Limits).read(_.head)
    def nat(frozen: Frozen): Nat = {
      val (standing, entries, negative) = native(Some(frozen)) { n => for {
        s <- n.standing(Some(id))
        es <- s match {
          case TargetStanding.Reserved(r, p) => (0L until p.sequence.value).toVector.traverse(i => n.committed(r, Sequence(i)))
          case _ => IO.pure(Vector.empty[Option[JournalEntry]])
        }
        decision <- n.negativeDecision(id)
      } yield (s, es, decision) }
      Nat(standing, entries, negative, head, image(mongo))
    }
    def state(frozen: Frozen): State = State(pg(), nat(frozen))

    def storage(): MongoStorage = new MongoStorage(mongo.store(ServerSuite.Limits), config, IndexProfileCatalog.current(config), Limits.production, UnitSeam.none)

    /** An ordinary write to the source: refused by the fence's own state, told by SQLSTATE and never by text. */
    def sourceWriteRefused(): Unit = {
      val error = try { new PostgresArchive(db, config).ingest("a", Product.snapshot()); None } catch { case e: Throwable => Some(e) }
      val chain = error.toList.flatMap(e => Iterator.iterate[Throwable](e)(_.getCause).takeWhile(_ != null).toList)
      assert(chain.exists {
        case f: StorageFailure => f.state.contains(PostgresTransferFence.GuardState)
        case s: java.sql.SQLException => s.getSQLState == PostgresTransferFence.GuardState
        case _ => false
      }, s"expected the fence's refusal of a source write, got ${error.map(_.getClass.getName)}")
    }
    /** The first write PostgreSQL admits after the declaration, read back. */
    def sourceWriteAdmitted(): Unit = {
      val written = new PostgresArchive(db, config).ingest("a", Product.snapshot())
      same(new PostgresArchive(db, config).session("a", written.sessionId).id, written.sessionId)
    }
    private def refusalCode(attempt: => Any): Option[String] = try { attempt; None } catch { case e: DomainError => Some(e.code) }
    /** The ordinary start and a writing unit of handles that never started are refused by the guard of the reserved
      * target (`transfer-reserved`), each told by its code; the inventory and the head do not move. */
    def ordinaryWritingRefused(): Unit = {
      val before = (image(mongo), head)
      val started = refusalCode(storage().start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ()))
      val unit = refusalCode(storage().writing(_.in("ordinary").put(Doc("_id" -> Doc.text("refused")))))
      same((started, unit), (Some("transfer-reserved"), Some("transfer-reserved")))
      same((image(mongo), head), before)
    }
    /** The selected launcher's observation refuses the transfer standing by its code, before it delivers any store, the
      * declared bootstrap classifies the very standing the importer left, and the dark imported start refuses it as no completed import. */
    def launchRefused(mode: MongoTransferJournal.Mode): Unit = {
      val selected = NativeStoreSettings.Mongo(mongo.endpoint, 30.seconds, NativeStoreSettings.Placement.InStore)
      run(MongoSelectedStore.launch(selected).waited.use(identity).attempt) match {
        case Left(e: DomainError) => same(e.code, "transfer-reserved")
        case other => fail(s"the selected launch was not refused by the transfer standing: $other")
      }
      same(run(MongoDeclaredBootstrap.observe(mongo.endpoint, MongoLimits.production)), MongoDeclaredBootstrap.Standing.Transfer(Some(mode)))
      // The dark start of a completed import reads this standing as a transfer that is not complete.
      same(intercept[MongoImportedStoreStart.Refused](run(MongoImportedStoreStart.probe(mongo.endpoint, ServerSuite.Limits))).reason, MongoImportedStoreStart.Reason.Standing)
    }
    def sanitized(ran: Ran*): Unit = ran.foreach { r =>
      assert(!r.text.contains(Product.databasePassword) && !r.text.contains(scratch.toString) && !r.text.contains(mongo.endpoint.uri), "the lines name a secret or a location")
    }
    def refused(ran: Ran, code: Refusal): Unit = { same((ran.code, ran.refusal), (1, Some(code.toString)), ran.text); sanitized(ran) }
  }

  private def inWorld[A](mongo: TestDatabase)(use: World => A): A =
    TransferPairSupport.postgres { config =>
      TransferPairSupport.started(config) { db =>
        val parent = Files.createDirectories(TransferCommandTestInputs.path.resolve("lt2").resolve("scratch"))
        val dir = Files.createTempDirectory(parent, "lost-", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        try use(new World(mongo, config, db, dir))
        finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.toVector).foreach(Files.delete)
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
      s"target $target negative=${s.nat.negative.nonEmpty} head=${s.nat.head}")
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

  /** Every forbidden continuation after the declaration, with the target reachable again, and what each leaves of both databases. */
  private def scenario(mongo: TestDatabase, name: String, verified: Boolean, restoredBefore: Boolean, parked: Boolean): Unit =
    timed(name) { inWorld(mongo) { w =>
      val mode = if (verified) MongoTransferJournal.Mode.Verified else MongoTransferJournal.Mode.Reserved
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
            assert(after.head > before.nat.head, "the delayed unit did not advance the native head")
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
        w.launchRefused(mode)
        w.ordinaryWritingRefused()
        unchanged("the selected launch, the dark imported start and the writers of never-started handles")
      } finally go.countDown()
    } }

  database.test("Reserved, partially copied; the target returns after the declaration") { mongo =>
    scenario(mongo, "reserved, restored after", verified = false, restoredBefore = false, parked = false)
  }
  database.test("Reserved, partially copied; the target returns just before the declaration") { mongo =>
    scenario(mongo, "reserved, restored before", verified = false, restoredBefore = true, parked = false)
  }
  database.test("Verified before the source's retirement; the target returns after the declaration") { mongo =>
    scenario(mongo, "verified, restored after", verified = true, restoredBefore = false, parked = false)
  }
  database.test("Verified before the source's retirement; the target returns just before the declaration") { mongo =>
    scenario(mongo, "verified, restored before", verified = true, restoredBefore = true, parked = false)
  }
  database.test("a unit in flight past its source check commits after the declaration and buys no retirement, completion or serving") { mongo =>
    scenario(mongo, "in-flight unit", verified = false, restoredBefore = false, parked = true)
  }
  database.test("a run parked after the product's verification is refused its retirement after the declaration") { mongo =>
    scenario(mongo, "in-flight verification", verified = true, restoredBefore = true, parked = true)
  }

  database.test("control, no declaration: the same resume reaches the target and moves its journal, and the ordinary cancel disables it") { mongo =>
    timed("control") { inWorld(mongo) { w =>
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
}
