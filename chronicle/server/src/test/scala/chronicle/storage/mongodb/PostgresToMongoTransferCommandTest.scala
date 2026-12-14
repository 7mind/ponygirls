package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, Wire as ProductWire, *}
import chronicle.TransferCommandBindings.{Native, NativeRequest, Opener, Release}
import chronicle.api.{ContentView, PassageFormat, SearchFilter, SearchMode, SearchQuery, SearchResult}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.TransferPairSupport
import io.circe.Json
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import ponygirls.mongodb.{Doc, MongoInventory, MongoLimits, ServerSuite, TestDatabase}
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The operator command of the store transfer, rehearsed end to end from a real owned PostgreSQL to a real owned
  * MongoDB: `TransferCommand.execute` with a test release that registers MongoDB's opener (the shipped entrance stays
  * closed). Every positive claim is read back through the target's product reads, freshly opened after the command
  * ended, and the source's fresh standing; the command's own lines only tell which invocation ended how. Success of a
  * case means that the history happened on this fixture, not that MongoDB is ready to release. */
final class PostgresToMongoTransferCommandTest extends ServerSuite {
  // PROVISIONAL (ruling E, 14 Dec): replaced by the coordinator at the merge from the measured times.
  override val munitTimeout = 5.minutes

  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def same(obtained: Any, expected: Any, clue: => Any = ""): Unit = assertEquals[Any, Any](obtained, expected, clue)
  private def loadavg: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = loadavg; val started = System.nanoTime()
    try body finally println(f"command PostgreSQL+MongoDB case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $loadavg")
  }
  private def names(dir: Path): Set[String] = Using.resource(Files.list(dir))(_.iterator().asScala.map(_.getFileName.toString).toSet)

  /** What the target's native units cost, by phase: the evidence each committed unit returned. */
  private final class Measure {
    private val rows = ListBuffer.empty[(String, Double, NativeCost.Mongo)]
    def add(label: String, seconds: Double, cost: NativeCost.Mongo): Unit = synchronized { rows += ((label, seconds, cost)); () }
    def summary: String = synchronized {
      val limits = MongoLimits.production
      rows.toList.groupBy(_._1).toList.sortBy(_._1).map { (label, all) =>
        val costs = all.map(_._3)
        f"$label: units=${all.size} total=${all.map(_._2).sum}%.1f s longest=${all.map(_._2).max}%.2f s documents=${costs.map(_.documents).sum} (largest unit ${costs.map(_.documents).max} of ${limits.unitDocuments}) " +
          f"indexEntries=${costs.map(_.indexEntries).sum} (largest unit ${costs.map(_.indexEntries).max} of ${limits.unitIndexEntries}) bson=${costs.map(_.bsonBytes).sum} (largest unit ${costs.map(_.bsonBytes).max})"
      }.mkString("\n    ")
    }
  }

  /** Where a case stops the runner or loses a reply, after the real native call returned. */
  private final class Hooks {
    @volatile var afterCommit: (ImportUnit, JournalEntry) => Unit = (_, _) => ()
    @volatile var afterComplete: () => Unit = () => ()
  }

  /** The very importer that the opener observed, delegating every method; only the hooks and the measurement are added. */
  private final class Tap(base: StoreImport, hooks: Hooks, measure: Measure) extends StoreImport {
    private def measured(label: String)(work: IO[JournalEntry]): IO[JournalEntry] = work.timed.map { (took, entry) =>
      entry.evidence match {
        case CommitEvidence.Mongo(_, cost) => measure.add(label, took.toNanos / 1e9, cost)
        case _ => ()
      }
      entry
    }
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] = base.preflight(reservation, manifest, source)
    def reserve(admission: Admission): IO[TargetStanding] = base.reserve(admission)
    def journal(reservation: Reservation): IO[Progress] = base.journal(reservation)
    def committed(reservation: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = base.committed(reservation, sequence)
    def commit(unit: ImportUnit): IO[JournalEntry] = measured("Copy")(base.commit(unit)).flatTap(entry => IO(hooks.afterCommit(unit, entry)))
    def fill(reservation: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] =
      measured(progress.phase match { case _: Phase.Link => "Link"; case _ => "Fill" })(base.fill(reservation, progress, bounds))
    def disable(cancelling: Cancelling): IO[Disabled] = base.disable(cancelling)
    def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = base.negativeDecision(id)
    def verifyAt(reservation: Reservation, witness: ReadbackWitness): IO[Verified] = base.verifyAt(reservation, witness)
    def complete(verified: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] =
      base.complete(verified, retirement, root).flatTap(_ => IO(hooks.afterComplete()))
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = base.exporting(bounds)(work)
  }

  private final case class Ran(code: Int, out: List[String], err: List[String]) {
    def text: String = (out ++ err).mkString("\n")
    private def refusedLine: List[String] = err.find(_.contains(" refused code=")).toList.flatMap(_.split(" ").toList)
    private def token(name: String): Option[String] = refusedLine.find(_.startsWith(name + "=")).map(_.drop(name.length + 1))
    def refusal: Option[String] = token("code")
    def kind: Option[String] = token("kind")
    def range: Option[String] = token("range")
    def phase: Option[String] = token("phase")
  }
  private val Steps = List("Inspect", "Freeze", "Seal", "Preflight", "Reserve", "Copy", "Link", "Fill", "Readback", "Verify", "Retire", "Complete")
  private def phasesOf(ran: Ran): List[String] = ran.err.flatMap(_.split(" phase=").lift(1)).map(_.takeWhile(_ != '(')).foldRight(List.empty[String]) {
    (phase, rest) => if (rest.headOption.contains(phase)) rest else phase :: rest
  }
  /** The seconds from each reported phase to the next, summed by phase name, in the order of first appearance. */
  private def timings(marks: List[(String, Long)], end: Long): String = {
    val spans = marks.zip(marks.drop(1).map(_._2) :+ end).map { case ((phase, at), next) => phase.takeWhile(_ != '(') -> (next - at) / 1e9 }
    val totals = spans.groupMapReduce(_._1)(_._2)(_ + _)
    spans.map(_._1).distinct.map(phase => f"$phase ${totals(phase)}%.1f").mkString(", ")
  }

  /** What the product answers about users, owner targets and epochs: PostgreSQL's before the freeze, MongoDB's after. */
  private final case class Facts(users: Vector[(String, Option[String], Boolean, Option[String])], targets: Vector[(String, String, Long)],
    security: Long, indexing: Long)

  private final class World(val mongo: TestDatabase, val config: Config, val db: Database, val dir: Path) {
    val scratch: Path = Files.createDirectory(dir.resolve("transfer"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
    val archive: UUID = run(new PostgresTransferFence(db, TransferPairSupport.inputs(config, db).binding).standing) match {
      case SourceStanding.Active(a) => a
      case other => throw new AssertionError(s"the fresh archive is not Active: $other")
    }
    val id: FreezeId = FreezeId(UUID.randomUUID())
    val stop = new AtomicBoolean(false)
    val opened = new AtomicInteger(0)
    val hooks = new Hooks
    val measure = new Measure

    def mongoJson(database: String): Json = Json.obj("url" -> Json.fromString(mongo.endpoint.uri), "database" -> Json.fromString(database))
    def json: Json = TransferCommandTestInputs.put(TransferCommandTestInputs.settings(config, archive, scratch), "mongodb", mongoJson(mongo.endpoint.database))
    def spec(file: Json, freeze: FreezeId, mode: String): TransferCommandConfig.Spec =
      TransferCommandConfig.parse(TransferCommandConfig.arguments(TransferCommandTestInputs.invocation("config.json", mode, freeze)), file)
    val authority: TransferCommandBindings.Authority = run(TransferCommandBindings.source(spec(json, id, "run")).use(s => IO.pure(s.authority)))
    val fence: PostgresTransferFence = new PostgresTransferFence(db, authority.bindings)

    /** The production check of the scratch path from the filesystem root, where this fixture's ancestry passes it; where
      * it does not (an ancestor of the worktree that others can write), the private directory of this case is the pinned
      * ancestor and the check descends from it. */
    val checkScratch: Path => Path = {
      val production = try { TransferCommandBindings.checkedScratch(scratch); true } catch { case TransferCommandConfig.Invalid(_) => false }
      println(if (production) "scratch: the production check from the filesystem root passed"
        else "scratch: the production check from the filesystem root refused this ancestry; pinned at the private fixture directory of the case")
      if (production) TransferCommandBindings.checkedScratch else (p: Path) => TransferCommandBindings.checkedScratchWithin(dir, p)
    }

    val release: Release = Release(Some(new Opener {
      def open(target: TransferCommandConfig.Target, request: NativeRequest): Resource[IO, Native] =
        MongoCommandEndpoint.opener.open(target, request).map { native =>
          opened.incrementAndGet()
          new Native(native.observed, new Tap(native.importer, hooks, measure))
        }
    }), None)

    def invoke(mode: String, file: Json = json, freeze: FreezeId = id, via: Release = release): Ran = {
      val path = dir.resolve("config.json")
      Files.writeString(path, file.noSpaces)
      val out, err = ListBuffer.empty[String]
      val marks = ListBuffer.empty[(String, Long)]
      val started = System.nanoTime()
      val code = run(TransferCommand.execute(TransferCommandTestInputs.invocation(path.toString, mode, freeze), via, IO(stop.get()),
        line => IO { out.synchronized { out += line }; () },
        line => IO { err.synchronized { err += line; line.split(" phase=").lift(1).foreach(p => marks += (p -> System.nanoTime())) }; () }, checkScratch))
      val total = (System.nanoTime() - started) / 1e9
      println(f"  command '$mode' exit ${code.code} in $total%.1f s (load $loadavg): " + timings(marks.toList, System.nanoTime()))
      Ran(code.code, out.toList, err.toList)
    }

    private def fresh[A](read: PostgresTransferFence => IO[A]): A =
      Using.resource(new Database(config, IndexProfileCatalog.current(config)))(d => run(read(new PostgresTransferFence(d, authority.bindings))))
    def sourceNow(): SourceStanding = fresh(_.standing)
    def evidenceNow(freeze: FreezeId = id): SourceTerminalEvidence = fresh(_.terminalEvidence(freeze))

    def request(frozen: Option[Frozen]): NativeRequest = new NativeRequest(authority, archive, id, frozen, Bounds.Production)
    def targetNow(frozen: Option[Frozen]): TransferCommandBindings.ObservedTarget =
      run(MongoCommandEndpoint.inspect(mongo.endpoint, 3.seconds, request(frozen)).use(IO.pure))
    /** A freshly opened importer of the target, as the command opens it, for the reads a case makes of it. */
    def native[A](frozen: Option[Frozen])(use: StoreImport => IO[A]): A =
      run(MongoCommandEndpoint.open(mongo.endpoint, 3.seconds, request(frozen)).use(n => use(n.importer)))

    def inventory: MongoInventory.Database = MongoInventory.read(mongo.endpoint, MongoLimits.production)
    def head: Long = mongo.store(ServerSuite.Limits).read(_.head)
    def storage(): MongoStorage = new MongoStorage(mongo.store(ServerSuite.Limits), config, IndexProfileCatalog.current(config), Limits.production, UnitSeam.none)
    def start(ordinary: MongoStorage): Unit = ordinary.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    /** MongoDB's ordinary search door over the target, as the product opens it: the shared door (`SearchDoor.Shared`) that the
      * selected store serves through, over a storage that the joined startup (the one `MongoSearchReady.start` makes, as
      * `MongoHeldServingFixture` opens its own) started after the bare start. Closed when `use` ends. */
    def mongoSearch[A](use: SearchIndex => A): A = Using.Manager { manager =>
      val startup = manager(MongoSearchStartup.open(mongo.endpoint, config, ServerSuite.Limits))
      val saved = startup.saved()
      val _ = startup.start(saved.resolve(EmbeddingResolution.declared(config, saved.adoption)), _ => ())
      use(startup.storage.manifestSearch(ManifestSearchAdapter.contractDeadline, ManifestSearchAdapter.clock))
    }.get

    private val owners: Vector[String] = config.users.map(_.id).sorted.toVector
    def pgFacts(): Facts = {
      val read = new PostgresAccountUnits(db).read(r => owners.map(u => (u, r.login(u), r.enabled(u), r.credential(u))))
      val targets = db.transaction(c => Sql.rows(c, "SELECT owner,profile,epoch FROM ch_owner_targets")(r => (r.getString(1), r.getString(2), r.getLong(3)))).toVector.sorted
      val epochs = new PostgresEpochs(db)
      Facts(read, targets, epochs.security(), epochs.indexing())
    }
    def mongoFacts(): Facts = {
      val ordinary = storage()
      val read = ordinary.accounts.read(r => owners.map(u => (u, r.login(u), r.enabled(u), r.credential(u))))
      val targets = mongo.store(ServerSuite.Limits).read(Targets.all).toVector.map((owner, t) => (owner, t.profile, t.epoch)).sorted
      Facts(read, targets, ordinary.security(), ordinary.indexing())
    }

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
    private def refusalCode(attempt: => Any): Option[String] = try { attempt; None } catch { case e: DomainError => Some(e.code) }
    /** What the target's inventory holds, without what a read cannot keep still: the head rows and, of every object, its
      * kind, options, indexes, whether it holds a document and its identity. */
    private def shape(i: MongoInventory.Database) = (i.headRows, i.objects.map(o => (o.name, o.kind, o.options, o.indexes, o.hasDocuments, o.uuid)).sortBy(_._1))
    /** Ordinary writing on a target that is Reserved or Disabled (not Complete) is refused at each entrance it has, each told by
      * its code, and nothing of the target moves: the ordinary start (`LifecyclePorts.start`: the read-time guard), a writing
      * unit of a handle that never started (`MongoStorage.admitted`: the guard of every writing unit, as `MongoStartTest`
      * has it), and an ingest through such a handle, which is refused too; it can be refused before its first writing unit
      * (the owner's rows are not served yet), so only its refusal and its code as observed are stated, not which guard. */
    def ordinaryWritingRefused(): Unit = {
      val before = (shape(inventory), head)
      val started = refusalCode(start(storage()))
      val unit = refusalCode(storage().writing(_.in("ordinary").put(Doc("_id" -> Doc.text("refused")))))
      val ingest = refusalCode(storage().ingest("a", Product.snapshot()))
      println(s"  ordinary writing refused: start $started, writing unit $unit, ingest $ingest")
      same(started, Some("transfer-reserved"))
      same(unit, Some("transfer-reserved"))
      assert(ingest.nonEmpty, "an ingest through a handle that did not start was not refused")
      same((shape(inventory), head), before)
    }
    def sanitized(ran: Ran*): Unit = ran.foreach { r =>
      assert(!r.text.contains(Product.databasePassword) && !r.text.contains(scratch.toString) && !r.text.contains(mongo.endpoint.uri), "the lines name a secret or a location")
    }
    def refused(ran: Ran, code: Refusal): Unit = { same(ran.code, 1); same(ran.refusal, Some(code.toString)); sanitized(ran) }

    /** The terminal decision as the two databases hold it now: the source's Retired and the target's Complete, read
      * through fresh handles, agreeing on reservation, root and verification, with the heads in the order they were made. */
    def decision(): (Retirement, Complete) = {
      val SourceStanding.Retired(r) = sourceNow(): @unchecked
      val evidence = evidenceNow()
      val TargetStanding.Complete(c) = targetNow(Some(r.reservation.frozen)).standing: @unchecked
      same(evidence.standing, SourceStanding.Retired(r))
      same((evidence.cancellation, evidence.handoff), (None, None))
      same(c.retirement, r)
      same(c.verified, r.verified)
      same(c.handoff, None)
      same(r.reservation.frozen.request.id, id)
      assert(r.verified.readHead.generation < r.verified.verifiedHead.generation && r.verified.verifiedHead.generation < c.head.generation,
        "the read, verified and completion heads are not in the order they were made")
      (r, c)
    }
  }

  /** The embedding space of `config` in the form `piece`, in place of the form `text` in which a start registers a fresh
    * space: the space's row as the release before the form wrote it (it names no form, so that the column's default
    * `piece` stands), where nothing has been written yet, then the start that follows builds what that form has (the index
    * over the search rows). `PostgresAdapter.formed` does the same for the runner's own database, which the owned fence
    * database of this fixture is not (its marker names only the runner's). */
  private def pieceSpace(db: Database, config: Config): Unit = {
    val space = EmbeddingSpaceDescriptor.from(config.embedding)
    db.transaction { c =>
      TextVectorInvariant.registered(c).filter(_.space == space.id).foreach { text =>
        Sql.exec(c, s"DROP TABLE IF EXISTS ${text.pieces}")
        Sql.exec(c, s"DROP TABLE IF EXISTS ${text.vectors}")
      }
      Sql.exec(c, "DELETE FROM ch_index_profiles WHERE embedding_space=?", space.id)
      Sql.exec(c, "DELETE FROM ch_embedding_spaces WHERE id=?", space.id)
      Sql.exec(c, "INSERT INTO ch_embedding_spaces(id,descriptor) VALUES(?,?::jsonb)", space.id, space.json.noSpaces)
    }
    db.initialize()
  }

  private def inWorld[A](mongo: TestDatabase, tweak: Config => Config = identity, piece: Boolean = false)(use: World => A): A =
    TransferPairSupport.postgres { base =>
      val config = tweak(base)
      TransferPairSupport.started(config) { db =>
        if (piece) pieceSpace(db, config)
        val parent = Files.createDirectories(TransferCommandTestInputs.path.resolve("tr1").resolve("scratch"))
        val dir = Files.createTempDirectory(parent, "rehearsal-", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        try use(new World(mongo, config, db, dir))
        finally {
          Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.toVector).foreach(Files.delete)
        }
      }
    }

  /** The counts of what the target holds, by kind, from its own scan: only the non-empty kinds. */
  private def kindsOf(manifest: SealedManifest): String =
    manifest.kinds.filter(_.count > 0).map(k => s"${k.kind}=${k.count}").mkString(" ")

  database.test("an undisturbed run moves a real PostgreSQL archive to a real MongoDB; the shipped entrance refuses the same configuration") { mongo =>
    timed("run") { inWorld(mongo) { w =>
      val expected = w.pgFacts()
      // What makes the equality with MongoDB's answer distinguishing: an empty target answers no login and no credential
      // for every user, so some user of PostgreSQL's answer must have one, and the targets must not be empty either.
      assert(expected.users.exists((_, login, _, credential) => login.nonEmpty || credential.nonEmpty), "no user of the source has a login or a credential")
      assert(expected.targets.nonEmpty, "the source has no owner target")
      // The shipped entrance, for the very configuration that succeeds below: refused before anything is frozen or opened.
      assert(w.inventory.objects.isEmpty, "the database of the case is not empty before the command")
      w.refused(w.invoke("run", via = TransferCommand.shipped), Refusal.NotReady)
      same(w.sourceNow(), SourceStanding.Active(w.archive))
      assert(w.inventory.objects.isEmpty && w.inventory.headRows.isEmpty, "the shipped entrance touched the target")
      same(w.opened.get(), 0)

      val done = w.invoke("run")
      same(done.code, 0)
      same(done.out.size, 1)
      same(phasesOf(done), Steps)
      val (r, c) = w.decision()
      assert(done.out.head.contains(r.reservation.root.hex))
      w.sanitized(done)
      println(s"  native units:\n    ${w.measure.summary}")

      // The target's own scan, through a freshly opened importer, reproduces the root that the source sealed.
      val scanned = w.native(Some(r.reservation.frozen))(_.exporting(Bounds.Production)(ExportView.scan(_, Bounds.Production)))
      same(scanned.root, r.reservation.root)
      println(s"  the target holds: ${kindsOf(scanned)}")
      // The distinguishing values, read through MongoDB's product reads and compared with what PostgreSQL answered before the freeze.
      same(w.mongoFacts(), expected)
      same(w.pgFacts(), expected)
      // The source cannot be written to after its retirement.
      w.sourceWriteRefused()
      same(w.sourceNow(), SourceStanding.Retired(r))

      // The same decision is told again by resume; a cancel after it and a reused identifier are refused.
      val again = w.invoke("resume")
      same((again.code, again.out.size), (0, 1))
      assert(again.out.head.contains(r.reservation.root.hex))
      same(w.decision(), (r, c))
      w.refused(w.invoke("cancel"), Refusal.WrongRetirement)
      w.refused(w.invoke("run"), Refusal.SourceChanged)
      same(w.decision(), (r, c))
      assert(names(w.scratch).subsetOf(Set("lock")))
      w.sanitized(again)
    } }
  }

  database.test("an interrupted run is refused a wrong policy and a wrong target, and the exact resume continues the saved progress to Complete") { mongo =>
    timed("interrupted run and resume") { inWorld(mongo) { w =>
      val expected = w.pgFacts()
      w.hooks.afterCommit = (_, entry) => if (entry.next.sequence.value >= 2) w.stop.set(true)
      val first = w.invoke("run")
      same(first.code, 1)
      assert(first.out.isEmpty && first.err.exists(_.contains("status=unknown")))
      w.stop.set(false); w.hooks.afterCommit = (_, _) => ()
      w.sanitized(first)

      // After the interruption: the source is Frozen under this request, the target Reserved at the saved progress,
      // and ordinary MongoDB writing is refused.
      val SourceStanding.Frozen(frozen) = w.sourceNow(): @unchecked
      same(frozen.request.id, w.id)
      val TargetStanding.Reserved(reservation, progress) = w.targetNow(Some(frozen)).standing: @unchecked
      same(reservation.frozen, frozen)
      same(progress.sequence.value, 2L)
      println(s"  saved progress: sequence ${progress.sequence.value}")
      w.ordinaryWritingRefused()
      def entries(): (Option[JournalEntry], Option[JournalEntry]) = w.native(Some(frozen))(n => for {
        zero <- n.committed(reservation, Sequence(0))
        one <- n.committed(reservation, Sequence(1))
      } yield (zero, one))
      val journal = entries()
      assert(journal._1.nonEmpty && journal._2.nonEmpty)
      val head = w.head
      val opens = w.opened.get()

      // Another policy, then another target: each refused before the store is opened, nothing reserved, retired or advanced.
      val policy = w.invoke("resume", TransferCommandTestInputs.put(w.json, "indexing", Json.obj("defaultEnabled" -> Json.fromBoolean(!w.config.indexingPolicy.defaultEnabled))))
      w.refused(policy, Refusal.Deployment)
      val elsewhere = w.invoke("resume", TransferCommandTestInputs.put(w.json, "mongodb", w.mongoJson("replacement")))
      w.refused(elsewhere, Refusal.TargetChanged)
      same(w.opened.get(), opens)
      same(w.head, head)
      same(w.sourceNow(), SourceStanding.Frozen(frozen))
      same(w.targetNow(Some(frozen)).standing, TargetStanding.Reserved(reservation, progress))

      val done = w.invoke("resume")
      same((done.code, done.out.size), (0, 1))
      // A resume does not freeze again and does not reserve again.
      same(phasesOf(done), List("Inspect", "Seal", "Copy", "Link", "Fill", "Readback", "Verify", "Retire", "Complete"))
      val (r, c) = w.decision()
      same(r.reservation, reservation)
      same(c.retirement.reservation, reservation)
      assert(done.out.head.contains(reservation.root.hex))
      // The committed units that the interruption left are the ones the decision rests on.
      same(entries(), journal)
      println(s"  native units after the resume:\n    ${w.measure.summary}")
      val scanned = w.native(Some(frozen))(_.exporting(Bounds.Production)(ExportView.scan(_, Bounds.Production)))
      same(scanned.root, reservation.root)
      same(w.mongoFacts(), expected)
      w.sourceWriteRefused()
      assert(names(w.scratch).subsetOf(Set("lock")))
      w.sanitized(policy, elsewhere, done)
    } }
  }

  database.test("a cancel after a reservation establishes the native negative and the active source; its replay and a stale import change nothing") { mongo =>
    timed("cancel after reservation") { inWorld(mongo) { w =>
      var stale: Option[ImportUnit] = None
      w.hooks.afterCommit = (unit, entry) => { stale = Some(unit); if (entry.next.sequence.value >= 1) w.stop.set(true) }
      val first = w.invoke("run")
      same(first.code, 1)
      assert(first.out.isEmpty && first.err.exists(_.contains("status=unknown")))
      w.stop.set(false); w.hooks.afterCommit = (_, _) => ()
      val SourceStanding.Frozen(frozen) = w.sourceNow(): @unchecked
      val TargetStanding.Reserved(reservation, progress) = w.targetNow(Some(frozen)).standing: @unchecked
      same(progress.sequence.value, 1L)
      val unit = stale.getOrElse(throw new AssertionError("no unit was committed"))

      val cancelled = w.invoke("cancel")
      same((cancelled.code, cancelled.out.size), (0, 1))
      w.sanitized(first, cancelled)
      // The source: Active again, with the closed cancellation that names this frozen request.
      same(w.sourceNow(), SourceStanding.Active(w.archive))
      val evidence = w.evidenceNow()
      same(evidence.standing, SourceStanding.Active(w.archive))
      val closed = evidence.cancellation.getOrElse(throw new AssertionError("no closed cancellation"))
      same(closed.negative.cancelling.frozen, frozen)
      same(evidence.handoff, None)
      // The target: the negative, which is the same decision, and no ordinary writing.
      val (standing, negative) = w.native(Some(frozen))(n => for {
        s <- n.standing(Some(w.id))
        d <- n.negativeDecision(w.id)
      } yield (s, d))
      same(negative, Some(closed.negative))
      same(standing, TargetStanding.Disabled(closed.negative.disabled))
      w.ordinaryWritingRefused()
      val head = w.head

      // Replay after every resource closed: the same terminal decision, no new write anywhere.
      val replay = w.invoke("cancel")
      same((replay.code, replay.out.size), (0, 1))
      same(w.evidenceNow(), evidence)
      same(w.head, head)
      // The old request, its freeze identifier and the stale unit of the reservation win nothing.
      w.refused(w.invoke("run"), Refusal.SourceChanged)
      w.refused(w.invoke("resume"), Refusal.SourceChanged)
      val late = w.native(Some(frozen))(n => n.commit(unit).attempt)
      assert(late.swap.exists { case e: TransferFailure => e.code == Refusal.Disabled; case _ => false }, s"the stale unit was not refused as Disabled: $late")
      same(w.head, head)
      same(w.evidenceNow(), evidence)
      // Only PostgreSQL admits a new ordinary write on this branch.
      val written = new PostgresArchive(w.db, w.config).ingest("a", Product.snapshot())
      same(new PostgresArchive(w.db, w.config).session("a", written.sessionId).id, written.sessionId)
      same(w.sourceNow(), SourceStanding.Active(w.archive))
      same(w.head, head)
      assert(names(w.scratch).subsetOf(Set("lock")))
      w.sanitized(replay)
      same(reservation.frozen, frozen)
    } }
  }

  database.test("a lost Complete reply is an unknown outcome; after a serving write the resume tells the original decision, and cancel cannot thaw the retired source") { mongo =>
    timed("lost Complete") { inWorld(mongo) { w =>
      val expected = w.pgFacts()
      w.hooks.afterComplete = () => throw TransferFailure(Refusal.Interrupted)
      val lost = w.invoke("run")
      same(lost.code, 1)
      assert(lost.out.isEmpty && lost.err.exists(_.contains("status=unknown")))
      w.hooks.afterComplete = () => ()
      w.sanitized(lost)

      // Independently: the source is Retired and the target Complete, though the command reported neither.
      val (r, c) = w.decision()
      same(w.mongoFacts(), expected)
      val completed = w.head
      w.sourceWriteRefused()
      // Serving on the target: an admitted write advances the head.
      val ordinary = w.storage()
      w.start(ordinary)
      val written = ordinary.ingest("a", Product.snapshot())
      val serving = w.head
      assert(serving != completed, "the serving write did not advance the head")
      val info = w.storage().session("a", written.sessionId)
      same(info.id, written.sessionId)

      val again = w.invoke("resume")
      same((again.code, again.out.size), (0, 1))
      assert(again.out.head.contains(r.reservation.root.hex))
      // The decision is the original event: the same Complete, whatever the rows say today; and the serving write is intact.
      same(w.decision(), (r, c))
      same(w.head, serving)
      same(w.storage().session("a", written.sessionId), info)
      w.refused(w.invoke("cancel"), Refusal.WrongRetirement)
      w.refused(w.invoke("run"), Refusal.SourceChanged)
      same(w.sourceNow(), SourceStanding.Retired(r))
      same(w.head, serving)
      assert(names(w.scratch).subsetOf(Set("lock")))
      w.sanitized(again)
    } }
  }

  private val summary = "stems running run repeated"
  private val annotator: ScriptedAnnotator = new ScriptedAnnotator {
    def annotate(owner: String, window: ProblemPassages.Window, previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO {
      import ProblemPassages.*
      Decision(window.fragments.zipWithIndex.map { (f, i) => Part(Point(i, 0), Point(i + 1, 0), false, summary, List("running")) })
    }
  }
  private val embedder: Embedder = new Embedder {
    def documents(owner: String, text: List[String]): IO[List[List[Double]]] = IO(text.map(_ => List(1.0, 0.0, 0.0)))
    def query(owner: String, text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
  }

  database.test("an unsupported archive is refused by type at the target's preflight, before any reservation, and leaves the frozen source and the empty target as they were") { mongo =>
    timed("unsupported archive") { inWorld(mongo) { w =>
      val stageId = UUID.randomUUID()
      // The predecessor's statements (PassageStorage.stage of 964db53e4): a generation row without lineage or version and a
      // staged row without parent, lineage flag or horizon, of a job that stays Queued.
      val archive = new PostgresArchive(w.db, w.config, RevisionLayoutPolicy.Epochs) {
        override def publishProblems(claim: Claim, logical: ProblemRows): Boolean = {
          w.db.transaction { c =>
            Sql.exec(c, "INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id) VALUES(?,?,?,?,?,0,?)",
              stageId, claim.sessionId, claim.revision, claim.profile, PassageFormat.ContextAwareProblems.toString, claim.runId)
            Sql.exec(c, "INSERT INTO ch_staged_generations(generation,job_id,run_id,phase,resume) VALUES(?,?,?,'Passages',?::jsonb)",
              stageId, claim.jobId, claim.runId, Json.obj("step" -> Json.fromInt(0)).noSpaces)
          }
          val replayed = logical.passages(0)((_, row) => w.db.transaction(c => PassageStorage.writePassages(c, stageId, Vector(row))))
          Check(w.db.transaction(c => PassageStorage.resume(c, claim, chronicle.StagedGeneration(stageId, StagedPhase.Pieces, 0, Some(replayed.counts)))),
            "fixture", "the flat stage did not record its passage frontier")
          throw DomainError("fixture-stop", "the rest of the publication is not committed")
        }
      }
      archive.ingest(w.config.users.head.id, Product.snapshot())
      assert(ModelFixtures.worker(archive, annotator, embedder, w.config, logstage.IzLogger()).once.unsafeRunSync())
      val state = w.db.transaction(c => Sql.one(c, "SELECT j.state FROM ch_staged_generations st JOIN ch_jobs j ON j.id=st.job_id AND j.run_id=st.run_id WHERE st.generation=?", stageId)(_.getString(1))).get
      same(state, "Queued")

      // Opening the target installs its genesis (and nothing else): the inventory before the command is that of a pristine target.
      assert(w.targetNow(None).standing.isInstanceOf[TargetStanding.Empty])
      val before = w.inventory
      assert(before.pristine)
      val ran = w.invoke("run")
      same(ran.code, 1)
      same(ran.refusal, Some(Refusal.UnrepresentableStaging.toString))
      same(ran.kind, Some(Kind.StagedGeneration.toString))
      assert(ran.range.nonEmpty)
      // It was the importer's preflight that refused, not the source's freeze or seal: those had passed.
      same(ran.phase, Some("Preflight"))
      same(phasesOf(ran), List("Inspect", "Freeze", "Seal", "Preflight"))
      w.sanitized(ran)
      // Nothing was reserved or written on the target; the source stays frozen under this request.
      val after = w.inventory
      assert(after.pristine)
      same(after.headRows, before.headRows)
      same(after.objects.map(_.name).sorted, before.objects.map(_.name).sorted)
      val SourceStanding.Frozen(frozen) = w.sourceNow(): @unchecked
      same(frozen.request.id, w.id)
      assert(w.targetNow(Some(frozen)).standing.isInstanceOf[TargetStanding.Empty])
      same(w.sourceNow(), SourceStanding.Frozen(frozen))
      same(w.measure.summary, "")
    } }
  }

  /** An undisturbed run that must complete: the phases in their order, the decision as both databases hold it, the
    * target's own scan reproducing the sealed root, and the facts that PostgreSQL answered before the freeze. */
  private def completedRun(w: World, expected: Facts): (Ran, Retirement) = {
    val done = w.invoke("run")
    same(done.code, 0, done.text)
    same(phasesOf(done), Steps)
    val (r, _) = w.decision()
    assert(done.out.head.contains(r.reservation.root.hex))
    println(s"  native units:\n    ${w.measure.summary}")
    val scanned = w.native(Some(r.reservation.frozen))(_.exporting(Bounds.Production)(ExportView.scan(_, Bounds.Production)))
    same(scanned.root, r.reservation.root)
    println(s"  the target holds: ${kindsOf(scanned)}")
    same(w.mongoFacts(), expected)
    (done, r)
  }

  private def ingested(name: String, tweak: Config => Config): Unit = database.test(name) { mongo =>
    timed(name) { inWorld(mongo, tweak) { w =>
      println(s"  indexing default enabled: ${w.config.indexingPolicy.defaultEnabled}")
      val identity = UploadFixtures.source()
      val first = UploadFixtures.header(1) ++ UploadFixtures.pi("first", "s", "user", "base α", 1)
      val second = first ++ UploadFixtures.pi("second", "first", "assistant", "extension β", 2)
      val third = second ++ UploadFixtures.pi("third", "second", "user", "later γ", 3)
      val pg = new PostgresArchive(w.db, w.config)
      val a = pg.ingest("a", UploadFixtures.request(identity, 0, first))
      val b = pg.ingest("a", UploadFixtures.request(identity, 1, second))
      same(a.sessionId, b.sessionId)
      val history = Vector(a, b).map(r => (r.revision, pg.messages("a", r.sessionId, 0, 100, Some(ContentView(r.revision, None))), pg.raw("a", r.sessionId, Some(r.revision))))
      val info = pg.session("a", b.sessionId)
      val expected = w.pgFacts()

      val (done, r) = completedRun(w, expected)
      // The history the product wrote, read back through the target's product reads.
      val reader = w.storage()
      same(reader.session("a", b.sessionId), info)
      history.foreach { (revision, messages, raw) =>
        same(reader.messages("a", b.sessionId, 0, 100, Some(ContentView(revision, None))), messages)
        same(reader.raws(4096).raw("a", b.sessionId, Some(revision)), raw)
      }
      w.sourceWriteRefused()
      // An ordinary writer of the target extends the imported history.
      val ordinary = w.storage()
      w.start(ordinary)
      val appended = ordinary.ingest("a", UploadFixtures.request(identity, 2, third))
      same((appended.sessionId, appended.revision), (b.sessionId, 3))
      same(ordinary.raws(4096).raw("a", b.sessionId, None).files.map(_.content), List(third.raw))
      same(w.decision()._1, r)
      assert(names(w.scratch).subsetOf(Set("lock")))
      w.sanitized(done)
    } }
  }

  ingested("a small product-written ingest history (two revisions of one session) moves through the command with the default configuration", identity)
  ingested("the same ingest history with indexing off by default", c => c.copy(indexingPolicy = c.indexingPolicy.copy(defaultEnabled = false)))

  /** One hit of a search: the session and the pieces that the answer names, in the order of the answer. */
  private final case class Hit(session: UUID, pieces: List[UUID])
  private val east = List(1.0, 0.0, 0.0)
  private val unfiltered = SearchFilter(None, None, None, None, Nil)
  private def lexicalQuery(word: String): SearchQuery = SearchQuery(word, SearchMode.Lexical, unfiltered, 10, 0)
  private val semanticQuery: SearchQuery = SearchQuery("", SearchMode.Semantic, unfiltered, 10, 0)
  private def hitsOf(result: SearchResult): List[Hit] = result.hits.map(h => Hit(h.session.id, h.chunks.map(_.id)))
  /** What a search door answers `reader` to the three queries of the published history, each in its own list of hits: the
    * lexical query of a word of the worker-published session's text, the lexical query of the word of the first of the two
    * sessions that the case publishes with chosen vectors, and the semantic query toward the first axis. */
  private def answers(index: SearchIndex, reader: String): Vector[List[Hit]] = Vector(
    hitsOf(index.search(reader, lexicalQuery("archive"), None)),
    hitsOf(index.search(reader, lexicalQuery("quartz"), None)),
    hitsOf(index.search(reader, semanticQuery, Some(east))))

  /** A session that the worker published (a pointed generation with its pieces and vectors) and two that the case publishes
    * with chosen vectors, as the search-index contract's legs publish theirs, so that the order of a semantic answer is
    * decided by the vectors alone. Before the freeze PostgreSQL's two search doors answer three queries and the source is
    * asserted to hold the pieces and their vectors; after the transfer and an ordinary start of the target MongoDB's search
    * door must answer the same hits in the same order, and a reader that may read nothing gets nothing from either. In the
    * space's default stored form (`piece`: false) or in the form `piece`. */
  private def published(name: String, piece: Boolean): Unit = database.test(name) { mongo =>
    timed(name) { inWorld(mongo, piece = piece) { w =>
      val stored = PostgresAdapter.stored(w.db, w.config)
      if (piece) same(stored, StoredVector.Piece) else assert(stored.isInstanceOf[StoredVector.Text], s"a fresh space is not in the form text: $stored")
      println(s"  the source's embedding space is of the form ${stored.form}; its pieces are installed as ${PublicationPieces.vectorForm(stored)}")
      val pg = new PostgresArchive(w.db, w.config)
      val receipt = pg.ingest("a", Product.snapshot())
      assert(ModelFixtures.worker(pg, annotator, embedder, w.config, logstage.IzLogger()).once.unsafeRunSync())
      val info = pg.session("a", receipt.sessionId)
      println(s"  published revision: ${info.indexedRevision}")
      assert(info.indexedRevision.contains(receipt.revision), "the worker did not publish the revision")
      val view = Some(ContentView(receipt.revision, None))
      val messages = pg.messages("a", receipt.sessionId, 0, 100, view)
      val raw = pg.raw("a", receipt.sessionId, Some(receipt.revision))

      def publish(text: String, vector: List[Double]): UUID = {
        val ingested = pg.ingest("a", ManifestSearchAdapter.namedPieces(Product.snapshot(), List(text)))
        val taken = pg.claim(Set(w.config.profile), ClaimScope.Owner("a"), 300).getOrElse(throw new AssertionError("no claim for the session"))
        same(taken.sessionId, ingested.sessionId)
        assert(pg.publish(taken, ManifestSearchAdapter.chunks(taken, List(ManifestSearchAdapter.Piece(text, Nil, vector)))), "the publication did not install")
        ingested.sessionId
      }
      val near = publish("quartz lantern", List(1.0, 1.0, 0.0))
      val far = publish("marble harbour", List(1.0, 3.0, 0.0))

      // The source holds published pieces and their vectors, where its form stores them (not merely a published revision).
      val generation = info.view.generationId.getOrElse(throw new AssertionError("the session has no published generation"))
      val pieces = pg.pageChunks("a", receipt.sessionId, 0, 100, Some(info.view)).chunks
      assert(pieces.nonEmpty, "the published generation holds no piece")
      val vectors = w.db.transaction(c => PostgresAdapter.vectors(c, w.config, generation))
      same(vectors.size, pieces.size)
      assert(vectors.forall(_.exists(v => v.count(_ == ',') + 1 == w.config.embedding.dimensions)), s"a piece has no stored vector of the space's width: $vectors")

      // PostgreSQL's two doors, the legacy one and the shared one: the same hits, from the source before it is frozen.
      val legacy = new PostgresSearch(w.db, pg, w.config)
      val shared = new PostgresManifestSearch(pg, SearchDoor.SharedIndex(ManifestSearchAdapter.contractDeadline, SearchDoor.Scan.Exact), ManifestSearchAdapter.clock)
      val baseline = answers(legacy, "a")
      same(answers(shared, "a"), baseline)
      val Vector(byWord, byQuartz, bySimilarity) = baseline: @unchecked
      same(byWord.map(_.session), List(receipt.sessionId))
      assert(byWord.head.pieces.forall(id => pieces.exists(_.id == id)) && byWord.head.pieces.nonEmpty, "the hit names a piece that is not the session's")
      same(byQuartz.map(_.session), List(near))
      same(bySimilarity.map(_.session), List(receipt.sessionId, near, far))
      assert(baseline.forall(_.forall(_.pieces.nonEmpty)), "a hit names no piece")
      val denied = Vector.fill(3)(List.empty[Hit])
      same(answers(legacy, "b"), denied)
      same(answers(shared, "b"), denied)
      val expected = w.pgFacts()

      val (done, r) = completedRun(w, expected)
      val reader = w.storage()
      same(reader.session("a", receipt.sessionId), info)
      same(reader.messages("a", receipt.sessionId, 0, 100, view), messages)
      same(reader.raws(4096).raw("a", receipt.sessionId, Some(receipt.revision)), raw)
      w.sourceWriteRefused()
      same(w.decision()._1, r)

      // An ordinary start of the target, then MongoDB's search door: the pieces and vectors the transfer imported are served.
      w.start(w.storage())
      val (served, refused) = w.mongoSearch(index => (answers(index, "a"), answers(index, "b")))
      same(served, baseline)
      same(refused, denied)
      same(w.decision()._1, r)
      assert(names(w.scratch).subsetOf(Set("lock")))
      w.sanitized(done)
    } }
  }

  published("a session that the worker published (a pointed generation with its pieces and vectors) moves through the command", piece = false)
  published("a session that the worker published in an embedding space of the form piece moves through the command, and MongoDB's search serves it", piece = true)

  database.test("a target replaced under the same name is refused as changed, and no genesis is installed over the missing one") { mongo =>
    timed("replaced target") { inWorld(mongo) { w =>
      w.hooks.afterCommit = (_, entry) => if (entry.next.sequence.value >= 1) w.stop.set(true)
      same(w.invoke("run").code, 1)
      w.stop.set(false); w.hooks.afterCommit = (_, _) => ()
      val SourceStanding.Frozen(frozen) = w.sourceNow(): @unchecked
      assert(w.targetNow(Some(frozen)).standing.isInstanceOf[TargetStanding.Reserved])
      val opens = w.opened.get()
      Using.resource(com.mongodb.client.MongoClients.create(mongo.endpoint.uri))(_.getDatabase(mongo.endpoint.database).drop())
      // The database is gone: neither mode opens anything, and neither installs a genesis where the target was.
      w.refused(w.invoke("resume"), Refusal.TargetChanged)
      w.refused(w.invoke("cancel"), Refusal.TargetChanged)
      assert(w.inventory.objects.isEmpty, "a refused command installed something over the missing target")
      // A replacement with a genesis of its own is another target.
      assert(w.targetNow(None).standing.isInstanceOf[TargetStanding.Empty])
      val replaced = w.inventory.headRows
      w.refused(w.invoke("resume"), Refusal.TargetChanged)
      w.refused(w.invoke("cancel"), Refusal.TargetChanged)
      same(w.inventory.headRows, replaced)
      same(w.opened.get(), opens)
      same(w.sourceNow(), SourceStanding.Frozen(frozen))
    } }
  }
}
