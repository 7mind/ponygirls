package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import chronicle.{EmbeddingSpaceDescriptor, Fixtures as Product, TransferCommandBindings}
import chronicle.PostgresFrozenTransferArchiveFiles.RootBytes
import chronicle.PostgresTransferPreparation.RootBorrow
import chronicle.TransferCommandBindings.{FilesPlacement, NativeRequest, RootLoan}
import chronicle.storage.files.{BoundedBlocks, CandidatePage, DiskByteFixture, FileLayout, ImmutableBytes, ObjectId, OwnerIdentity, OwnerScope,
  Prepared, RootBinding, Sha256, Shard, WriterGeneration, WriterToken}
import chronicle.storage.files.{Cursor as DiskCursor}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as LogicalKind, *}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, LinkOption, Path}
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import ponygirls.clickhouse.{ClickHouseEngine, Columns, EngineConfig, Engines, Row, WireLost}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestSource}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The control join of a file-placed transfer on the real ClickHouse importer: its Files entrance, with the loan of a real
  * directory (a loan of this test that stands for the command's, and counts what it lends), over a sealed archive that holds
  * no source. The joined pair with PostgreSQL, the real command, the owned directory and every source record is
  * `PostgresToClickHouseFilesControlTest`; what a case here is about is what the control does and in what order. */
final class ClickHouseTransferFilesControlTest extends ClickHouseTransferFixture {
  import ClickHouseTransferRows.{given, *}

  private val base = profile.preferred
  private val space: Record.Space = Record.Space(base.embedding.id, base.embedding.dimensions, Value.SemanticJson(base.embedding.json))
  private val registry = Vector(space, Record.Profile(base.profile, space.id, base.policy.toString, Value.SemanticJson(base.descriptor))) ++
    deployment.users.map(u => Record.OwnerTarget(u.id, base.profile, 7L))
  // The default composition registers the Search family, whose admission needs one account fact for each enabled user and one
  // member fact for each member, in both namespaces.
  private val admission = Vector(chronicle.SessionProjection.headsNamespace, chronicle.SessionProjection.piecesNamespace).flatMap { ns =>
    Record.AdmissionAccount(ns, "owner") +: Vector("owner", "reserved").map(user => Record.AdmissionMember(ns, user, group.toString))
  }

  private def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(work: => A): A = {
    val before = load
    val from = System.nanoTime()
    try work finally println(f"files control '$name' completed in ${(System.nanoTime() - from) / 1e9}%.1f s, load $before -> $load")
  }

  /** The directory as an independent recursive listing sees it, without following a link: each entry's name, device and inode,
    * and, of a regular file, its length and digest. */
  private def listing(dir: Path): Map[String, (String, Option[(Long, String)])] = Using.resource(Files.walk(dir)) { walk =>
    walk.iterator().asScala.map { p =>
      val attributes = Files.readAttributes(p, classOf[BasicFileAttributes], LinkOption.NOFOLLOW_LINKS)
      val content = Option.when(attributes.isRegularFile)(attributes.size -> java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p))))
      dir.relativize(p).toString -> (String.valueOf(attributes.fileKey()) -> content)
    }.toMap
  }

  /** The loan of the held directory, as the command lends it: scoped to its callback and revoked at its end, read-only, and
    * counted. `lost` makes the standing check (the effectful one) refuse from then on; `afterLast` runs when the inventory's
    * last page of the last shard has been listed, the end of a walk. */
  private final class Loan(dir: DiskByteFixture.Root, root: RootBinding, source: ExportView) extends RootLoan {
    val borrows = new AtomicInteger(0)
    val readings = new AtomicInteger(0)
    val standings = new AtomicInteger(0)
    @volatile var lost = false
    @volatile var afterLast: () => Unit = () => ()
    private def shards: Vector[Shard] = {
      val at = dir.path.resolve(FileLayout.Objects)
      if (!Files.isDirectory(at)) Vector.empty
      else Using.resource(Files.list(at))(_.iterator().asScala.map(p => Shard(Integer.parseInt(p.getFileName.toString, 16))).toVector.sortBy(_.value))
    }
    def borrowing[A](use: (RootBorrow, PostgresTransferRoot.RootInventory) => IO[A]): IO[A] = IO.defer {
      borrows.incrementAndGet()
      Resource.fromAutoCloseable(IO.blocking(dir.open(root))).use { disk =>
        val live = new AtomicBoolean(true)
        def written(): Nothing = throw new AssertionError("the importer wrote the directory")
        def check(): Unit = if (!live.get()) throw TransferFailure(Refusal.RootAuthority)
        val bytes = new ImmutableBytes {
          def read(id: ObjectId, offset: Long, count: Int): Array[Byte] = { check(); disk.read(id, offset, count) }
          def withStaging[B](token: WriterToken)(body: => B): B = written()
          def tryReclaim[B](shard: Shard)(body: => B): Option[B] = written()
          def put(token: WriterToken, blocks: BoundedBlocks): Prepared = written()
          def erase(id: ObjectId): Unit = written()
          def candidates(shard: Shard, after: Option[DiskCursor], limit: Int): CandidatePage = written()
        }
        val listed = new PostgresTransferRoot.RootInventory {
          def shards(): Vector[Shard] = { check(); Loan.this.shards }
          def page(shard: Shard, after: Option[DiskCursor], limit: Int): CandidatePage = {
            check()
            val found = disk.candidates(shard, after, limit)
            if (found.next.isEmpty && Loan.this.shards.lastOption.contains(shard)) afterLast()
            found
          }
        }
        val standing = IO { standings.incrementAndGet(); check(); if (lost) throw TransferFailure(Refusal.RootAuthority) }
        use(RootBorrow(RootBytes(root, bytes), standing), listed).guarantee(IO(live.set(false)))
      }
    }
    def reading[A](bounds: Bounds)(use: ExportView => IO[A]): IO[A] = IO.defer { readings.incrementAndGet(); use(source) }
  }

  private final class World(val f: ClickHouseFixture, val dir: DiskByteFixture.Root, val root: RootBinding) {
    val cfg: EngineConfig = Engines.config(f.db, Engines.Units)
    val physical = new ponygirls.clickhouse.RuntimeInventory(f.db.direct, f.db.name, Engines.Units)
    val id = TargetId(physical.identity(), f.db.name, Backend.ClickHouse)
    val source = new FrozenMemory(id, authority ++ registry ++ admission, placement = Placement.Files(root))
    val loan = new Loan(dir, root, source)
    def importer(engine: ClickHouseEngine = f.engine(), config: EngineConfig = cfg): ClickHouseTransfer =
      run(ClickHouseTransfer.filesOver(engine, physical, config, deployment, root, digest, digest, digest, batches, false, loan))
    def readHead: Long = physical.current().getOrElse(fail("no native commit")).sequence
    def head: NativeHead = physical.current().map(h => NativeHead(id, h.sequence, utf8(h.id))).getOrElse(fail("no native commit"))
    def image = f.db.rows("SELECT seq, kind, key, commit_id, deleted, body, s1 FROM control ORDER BY seq, kind, key, commit_id")
      .map(r => (r.whole("seq"), r.text("kind"), r.text("key"), r.text("commit_id"), r.whole("deleted"), r.text("body"), r.text("s1")))
    def count(kinds: String*): Long =
      f.db.rows(s"SELECT count() AS n FROM control WHERE deleted = 0 AND kind IN (${kinds.map(k => s"'$k'").mkString(",")})").head.whole("n")
    /** The rows of the block of one committed receipt, read back raw. */
    def block(entry: JournalEntry): Vector[Row] = entry.evidence match {
      case CommitEvidence.ClickHouse(at, _, _) =>
        f.db.rows(s"SELECT kind, key, body, s1, s2, n1, n2, toUnixTimestamp64Micro(t1) AS t1, a1, a2 FROM control WHERE seq = ${at.generation} AND kind != 'commit'")
          .map(r => Row(r.text("kind"), r.text("key"), r.text("body"),
            Columns(r.text("s1"), r.text("s2"), r.whole("n1"), r.whole("n2"), r.whole("t1"), r.texts("a1"), r.texts("a2"))))
      case other => fail(s"unexpected evidence $other")
    }
    def reserved(t: StoreImport): Reservation = { run(t.reserve(source.admit(t))); source.reservation }
  }

  private def worldOf[A](work: World => A): A = ClickHouseFixture { f => DiskByteFixture.unbound { dir =>
    val root = dir.reserve(archive)
    dir.adopt(root)
    work(new World(f, dir, root))
  }}

  /** An object that no extent names, put in the directory by a writer that is not the transfer's. */
  private def surplus(w: World): ObjectId = {
    val token = WriterToken(OwnerIdentity(UUID.randomUUID(), OwnerScope.Writer, UUID.randomUUID()), WriterGeneration(UUID.randomUUID()), Shard(83))
    val data = "surplus".getBytes(UTF_8)
    Using.resource(w.dir.open(w.root)) { disk =>
      disk.withStaging(token)(disk.put(token, BoundedBlocks(data.length.toLong, None, Iterator.single(data))).id)
    }
  }
  /** The source itself, shown as the readback of the target at `at`: an export path that is not the importer's. */
  private def otherPath(w: World, at: ExportWitness.Target): ExportView = new ExportView {
    val witness: ExportWitness = at
    def requireUnchanged: IO[Unit] = IO.unit
    def validateClosure: IO[Unit] = w.source.validateClosure
    def page(kind: LogicalKind, after: Option[Cursor]): IO[Page] = w.source.page(kind, after)
    def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = w.source.fileWindow(file, offset, length)
  }
  private def committed(entry: JournalEntry): (Long, Long) = entry.evidence match {
    case CommitEvidence.ClickHouse(_, cost, _) => (cost.rowVersions, cost.chargedBytes)
    case other => fail(s"unexpected evidence $other")
  }

  test("the first copy installs the ready root with its receipt and is priced with it: one short refuses whole, the fit commits, a lost reply is found only as the committed receipt") {
    timed("first copy") {
      val (versions, bytes) = worldOf { w =>
        val t = w.importer()
        w.reserved(t)
        val from = System.nanoTime()
        val entry = run(t.commit(w.source.incoming(Progress.Initial)))
        val rows = w.block(entry)
        val charged = committed(entry)
        println(f"  first copy unit: ${(System.nanoTime() - from) / 1e9}%.2f s, ${charged._1} row versions, ${charged._2} bytes charged (limit: ${Engines.Units.rows} rows, ${Engines.Units.bytes} bytes), ${rows.size} rows read back; one version or one byte less is refused whole")
        assertEquals(rows.count(_.kind == ChronicleKinds.FileRoot.name), 1)
        // The receipt charges exactly what the block holds, the root included.
        assertEquals((rows.size + 1L, rows.iterator.map(Measure.of).sum + Measure.HeaderBytes), charged)
        charged
      }
      worldOf { w =>
        // One version short of the first copy refuses the whole archive before it is reserved: the root is in the price.
        val tables = w.f.db.rows("SHOW TABLES")
        val tightest = Engines.Units.copy(rows = versions.toInt - 1)
        val unreserved = w.importer(w.f.engine(tightest), Engines.config(w.f.db, tightest))
        refused(Refusal.Limit, Some(LogicalKind.User))(run(unreserved.preflight(w.source.reservation, w.source.manifest, w.source)))
        assertEquals(w.f.db.rows("SHOW TABLES"), tables)
        assert(run(unreserved.standing(None)).isInstanceOf[TargetStanding.Empty])
        val t = w.importer()
        val r = w.reserved(t)
        val unit = w.source.incoming(Progress.Initial)
        val before = (w.readHead, w.image)
        List(Engines.Units.copy(rows = versions.toInt - 1), Engines.Units.copy(bytes = bytes - 1)).foreach { tight =>
          val short = w.importer(w.f.engine(tight), Engines.config(w.f.db, tight))
          refused(Refusal.Limit, Some(LogicalKind.User))(run(short.commit(unit)))
          assertEquals((w.readHead, w.image), before)
          assertEquals(w.count(ChronicleKinds.FileRoot.name), 0L)
        }
        // The fit installs one root, and the first reply is lost: the failing call counts nothing.
        val fit = Engines.Units.copy(rows = versions.toInt, bytes = bytes)
        val attempted = new AtomicBoolean(false)
        val lossy = w.f.over(inner => request => {
          val selected = ClickHouseFixture.text(request).startsWith("INSERT INTO control ") &&
            new String(request.body, UTF_8).contains("\"kind\":\"" + ChronicleKinds.FileRoot.name + "\"")
          val answer = inner.send(request)
          if (selected && attempted.compareAndSet(false, true)) throw WireLost(WireLost.Reason.Connection)
          answer
        }, fit)
        val first = run(ClickHouseTransfer.filesOver(lossy, w.physical, Engines.config(w.f.db, fit), deployment, w.root, digest, digest, digest, batches, false, w.loan)
          .flatMap(_.commit(unit)).attempt)
        assert(attempted.get())
        first.left.foreach { case failure: TransferFailure => assertEquals(failure.code, Refusal.Interrupted); case other => throw other }
        val reopened = w.importer()
        val found = run(reopened.committed(r, Sequence(0L))).getOrElse(fail("the block did not commit"))
        first.foreach(assertEquals(_, found))
        assertEquals(committed(found), (versions, bytes))
        assertEquals(run(reopened.commit(unit)), found)
        assertEquals(w.count(ChronicleKinds.FileRoot.name), 1L)
        assertEquals(w.block(found).count(_.kind == ChronicleKinds.FileRoot.name), 1)
      }
    }
  }

  test("a process that resumes mid-copy plans from a fresh reading of the frozen source before it stages a frame, and never against another cut") {
    timed("fresh plan") { worldOf { w =>
      val t = w.importer()
      w.reserved(t)
      val at = copyTo(t, w.source, _.sequence.value == 2L)
      assertEquals(w.loan.readings.get(), 0) // the preflight's own view planned it
      val fresh = w.importer()
      run(fresh.commit(w.source.incoming(at)))
      assertEquals(w.loan.readings.get(), 1)
      // Another cut of the archive (another freeze of it) is no source for this reservation: nothing is staged.
      val other = new FrozenMemory(w.id, authority ++ registry ++ admission, placement = Placement.Files(w.root))
      val stranger = run(ClickHouseTransfer.filesOver(w.f.engine(), w.physical, w.cfg, deployment, w.root, digest, digest, digest, batches, false,
        new Loan(w.dir, w.root, other)))
      val next = run(fresh.journal(w.source.reservation))
      val before = (w.head, w.image)
      refused(Refusal.WrongReservation)(run(stranger.commit(w.source.incoming(next))))
      assertEquals((w.head, w.image), before)
    }}
  }

  test("a Ready target is Verified only on the real directory inventory, freshly at every call and before anything else is decided; nothing is erased, ticketed or scanned") {
    timed("verify") { worldOf { w =>
      val t = w.importer()
      val r = w.reserved(t)
      val read = ready(t, w.source)
      assertEquals(w.loan.readings.get(), 0) // the preflight's own view planned it: nothing was read twice
      val planned = w.loan.borrows.get()
      assert(planned > 0, "the copy, the fill and the readback read the directory through the loan")
      val at = w.head
      val plant = surplus(w)
      val planted = DiskByteFixture.finalPath(w.dir.path, plant)
      assert(Files.isRegularFile(planted))
      val listed = listing(w.dir.path)
      def stillReady(): Unit = {
        assertEquals(w.head, at)
        assertEquals(listing(w.dir.path), listed)
        // Neither a ticket, an observation nor an orphan erase exists: no recovery of the directory ran.
        assertEquals(w.count(ChronicleKinds.FileObserved.name, ChronicleKinds.FileOrphan.name), 0L)
        run(t.standing(Some(r.id))) match {
          case TargetStanding.Reserved(saved, progress) => assertEquals((saved, progress.phase), (r, Phase.Ready))
          case other => fail(s"not Ready: $other")
        }
      }
      // The surplus object is not in the readback (the export lists no directory): the inventory is what finds it.
      refused(Refusal.UnnamedErasePending, Some(LogicalKind.FileExtent))(run(t.verifyAt(r, read)))
      stillReady()
      // A witness of another export path (the source itself, shown as the target's readback) stands in for nothing.
      val other = run(ReadbackWitness.scan(w.source.manifest, otherPath(w, ExportWitness.Target(r, read.readHead)), batches))
      assertEquals((other.reservation, other.readHead), (read.reservation, read.readHead))
      refused(Refusal.UnnamedErasePending, Some(LogicalKind.FileExtent))(run(t.verifyAt(r, other)))
      stillReady()
      // A temporary file in the directory is a private tail, whatever else stands beside it.
      val temporary = planted.resolveSibling(FileLayout.temporaryName(ObjectId(plant.high ^ 2L, plant.low)))
      Files.write(temporary, "tail".getBytes(UTF_8))
      val withTemporary = listing(w.dir.path)
      refused(Refusal.PrivateFileTail, Some(LogicalKind.FileExtent))(run(t.verifyAt(r, read)))
      assertEquals(listing(w.dir.path), withTemporary)
      Files.delete(temporary)
      assertEquals(listing(w.dir.path), listed)
      // The plant goes (this test's own file); a walk whose end finds the standing changed verifies nothing.
      Files.delete(planted)
      w.loan.afterLast = () => w.loan.lost = true
      refused(Refusal.RootAuthority)(run(t.verifyAt(r, read)))
      w.loan.afterLast = () => ()
      w.loan.lost = false
      assertEquals(w.head, at)
      // The same head, a fresh process: the plan is made again, from a fresh reading of the frozen source, and the call verifies.
      val resumed = w.importer()
      val standings = w.loan.standings.get()
      val verified = run(resumed.verifyAt(r, read))
      assertEquals(w.loan.readings.get(), 1)
      assert(w.loan.standings.get() > standings)
      assertEquals(verified.readHead, read.readHead)
      assertNotEquals(verified.verifiedHead, read.readHead)
      assertEquals(run(t.standing(Some(r.id))), TargetStanding.Verified(verified))
      // An exact retry reads nothing; the observation of the head after Verified opens no borrow at all.
      val borrows = w.loan.borrows.get()
      assertEquals(run(resumed.verifyAt(r, read)), verified)
      assertEquals(run(resumed.exporting(batches)(view => view.requireUnchanged.as(view.witness))), ExportWitness.Target(r, verified.verifiedHead))
      assertEquals((w.loan.borrows.get(), w.loan.readings.get()), (borrows, 1))
      // Outside a borrow the importer holds no reader: the same view cannot read a page of the Archive.
      refused(Refusal.RootAuthority)(run(resumed.exporting(batches)(view => view.page(LogicalKind.Source, None))))
      assertEquals(w.loan.borrows.get(), borrows)
    }}
  }

  test("the decision after Verified takes the exact hand-off and no directory; a later write changes nothing of its replay; the successor recognizes the genuine Files run") {
    timed("completion") { worldOf { w =>
      val t = w.importer()
      w.reserved(t)
      val verified = verify(t, w.source)
      val retired = retire(verified)
      val exact = RootAuthority.handoff(w.root, retired)
      val borrows = w.loan.borrows.get()
      val untouched = (w.head, w.image)
      // The wrong retirement first, then a hand-off that is not exactly this retirement's.
      refused(Refusal.WrongRetirement)(run(t.complete(verified, retired.copy(reservation = verified.reservation.copy(root = digest)), Some(exact))))
      refused(Refusal.RootAuthority)(run(t.complete(verified, retired, Some(exact.copy(transition = UUID.randomUUID())))))
      refused(Refusal.RootAuthority)(run(t.complete(verified, retired, None)))
      assertEquals((w.head, w.image), untouched)
      val done = run(t.complete(verified, retired, Some(exact)))
      assertEquals((done.verified, done.retirement, done.handoff), (verified, retired, Some(exact)))
      assertEquals(w.loan.borrows.get(), borrows)
      // A later ordinary write; the replay is the stored decision with its own head, and writes nothing.
      w.f.storage(w.f.engine()).writing(_.put(EpochRow.row(ChronicleKinds.SecurityKey, 71L)))
      val (moved, written) = (w.head, w.image)
      assert(moved.generation > done.head.generation)
      assertEquals(run(w.importer().complete(verified, retired, Some(exact))), done)
      assertEquals((w.head, w.image), (moved, written))
      // The observation entrance (no loan) reads the same standing and refuses every step that reads the directory.
      val seen = ClickHouseTransfer.resource(w.cfg, deployment, Placement.Files(w.root), digest, digest, digest, batches, false)
      assertEquals(run(seen.use(_.standing(None))), TargetStanding.Complete(done))
      val shown = run(ReadbackWitness.scan(w.source.manifest, otherPath(w, ExportWitness.Target(verified.reservation, verified.readHead)), batches))
      refused(Refusal.Placement)(run(seen.use(_.verifyAt(verified.reservation, shown)).void))
      // The hand-off stamp is published by the directory's own authority; the successor then recognizes the run that was imported.
      w.dir.publishHandoff(w.root, Sha256(RootAuthority.handoffDigest(w.root, retired).hex))
      run(ClickHouseSuccessorRoot.resource(w.cfg, deployment, digest, digest, digest, batches, false, w.dir.location, w.root)
        .use(placement => IO(assertEquals(placement.binding, w.root))))
    }}
  }

  test("the endpoints: the ordinary one refuses a file-placed request, the Files one a request of another pin or archive, each before anything is opened") {
    timed("endpoints") { ClickHouseFixture { f => DiskByteFixture.unbound { dir =>
      val root = dir.reserve(archive)
      dir.adopt(root)
      val config = Product.config()
      val adoption = AdoptedManifest(EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding), None), ManifestSource.Declared, Instant.EPOCH)
      val freeze = FreezeId(UUID.randomUUID())
      val loan = new Loan(dir, root, new FrozenMemory(TargetId(UUID.randomUUID(), f.db.name, Backend.ClickHouse), authority))
      def request(placement: Placement, of: UUID = archive): ClickHouseCommandEndpoint.Request = {
        val trusted = TransferCommandBindings.authority(config, adoption, placement)
        new ClickHouseCommandEndpoint.Request(f.db.endpoint, 3.seconds, new NativeRequest(trusted, of, freeze, None, Bounds.Production), trusted.defaultIndexing)
      }
      val tables = f.db.rows("SHOW TABLES")
      // The ordinary endpoint is no Files opener, whatever the request's selection.
      refused(Refusal.Placement)(run(ClickHouseCommandEndpoint.inspect(request(Placement.Files(root))).use(IO.pure)))
      // The pin the opener is given is the one the authority was selected with, and the archive's own.
      refused(Refusal.Placement)(run(ClickHouseCommandEndpoint.inspectedFiles(request(Placement.Files(root)),
        new FilesPlacement(root.copy(nonce = UUID.randomUUID()), loan)).use(IO.pure)))
      refused(Refusal.Placement)(run(ClickHouseCommandEndpoint.inspectedFiles(request(Placement.Store), new FilesPlacement(root, loan)).use(IO.pure)))
      val alien = root.copy(archive = UUID.randomUUID())
      refused(Refusal.Placement)(run(ClickHouseCommandEndpoint.inspectedFiles(request(Placement.Files(alien)), new FilesPlacement(alien, loan)).use(IO.pure)))
      assertEquals(f.db.rows("SHOW TABLES"), tables)
      // The exact one observes the pristine target, and hands out the importer that made the observation.
      val seen = run(ClickHouseCommandEndpoint.inspectedFiles(request(Placement.Files(root)), new FilesPlacement(root, loan)).use { (observed, importer) =>
        importer.standing(Some(freeze)).map(standing => assertEquals(standing, observed.standing)).as(observed)
      })
      assert(seen.standing.isInstanceOf[TargetStanding.Empty])
      assertEquals((loan.borrows.get(), loan.readings.get()), (0, 0))
      assertEquals(f.db.rows("SHOW TABLES"), tables)
    }}}
  }
}
