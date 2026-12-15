package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{ArchiveDeclaration, Config, DomainError, EmbeddingLedger, EmbeddingResolution, EmbeddingSpaceDescriptor, IndexProfileCatalog,
  PostgresLifecycle, TransferCommandBindings, UserConfig, Fixtures as ChronicleFixtures, Wire as ChronicleWire}
import chronicle.api.{IngestRequest, RawFile}
import chronicle.PostgresFrozenTransferArchiveFiles.RootBytes
import chronicle.PostgresTransferPreparation.RootBorrow
import chronicle.TransferCommandBindings.RootLoan
import chronicle.storage.files.{BoundedBlocks, ByteFailure, CandidatePage, DiskByteFixture, FileLayout, ImmutableBytes, ObjectId, ObservedImmutableBytes,
  OwnerIdentity, OwnerScope, Prepared, RootBinding, Sha256, Shard, WriterGeneration, WriterToken}
import chronicle.storage.files.{Cursor as DiskCursor}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as LogicalKind, *}
import chronicle.storage.transfer.Fixtures as SourceFixture
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, LinkOption, Path}
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.clickhouse.{ClickHouseEngine, EngineConfig, Engines, RuntimeInventory as Physical, TestDatabase}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestSource, RetrievalLayout, RetrievalProfile}
import ponygirls.retrieval.clickhouse.{ClickHouseManifestLedger, ClickHouseRetrieval}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.{Failure, Success, Try, Using}
import ponygirls.clickhouse.{Fault, FaultProxy}
import java.util.concurrent.CountDownLatch

/** What a case reads of a directory and of a database independently of the product (shared with the pair of the Files control). */
private[clickhouse] object ImportedFilesObservations {
  type Entries = Map[String, (String, Long, Long, Long, Option[(Long, String)])]
  def number(found: java.util.Map[String, AnyRef], name: String): Long = found.get(name).asInstanceOf[java.lang.Number].longValue()
  /** Every entry under `dir`, without following a link: its name, its type, device and inode, and of a regular file its link
    * count, length and SHA-256. */
  def listing(dir: Path): Entries = Using.resource(Files.walk(dir)) { walk =>
    walk.iterator().asScala.map { p =>
      val attributes = Files.readAttributes(p, classOf[BasicFileAttributes], LinkOption.NOFOLLOW_LINKS)
      val unix = Files.readAttributes(p, "unix:dev,ino,nlink", LinkOption.NOFOLLOW_LINKS)
      val kind = if (attributes.isSymbolicLink) "link" else if (attributes.isDirectory) "directory" else if (attributes.isRegularFile) "file" else "other"
      val content = Option.when(attributes.isRegularFile)(attributes.size -> java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p))))
      dir.relativize(p).toString -> ((kind, number(unix, "dev"), number(unix, "ino"), if (attributes.isRegularFile) number(unix, "nlink") else 0L, content))
    }.toMap
  }
  type Image = (Vector[(String, String)], Vector[(Long, String, String, String, Long, Long, String, String)])
  /** Every table definition and every physical row of `control`, as they are stored. */
  def image(db: TestDatabase): Image = (
    db.rows("SELECT name, create_table_query FROM system.tables WHERE database = currentDatabase() ORDER BY name")
      .map(row => row.text("name") -> row.text("create_table_query")),
    db.rows("SELECT seq, kind, key, body, deleted, n1, commit_id, s1 FROM control ORDER BY seq, kind, key, commit_id")
      .map(row => (row.whole("seq"), row.text("kind"), row.text("key"), row.text("body"), row.whole("deleted"), row.whole("n1"), row.text("commit_id"), row.text("s1"))))
  /** Every version of every row of the given kinds. */
  def versions(db: TestDatabase, kinds: Set[String]): Vector[(Long, String, String, String, Long, String)] =
    db.rows(s"SELECT seq, kind, key, body, deleted, commit_id FROM control WHERE kind IN (${kinds.toList.sorted.map(k => s"'$k'").mkString(",")}) ORDER BY seq, kind, key, commit_id")
      .map(row => (row.whole("seq"), row.text("kind"), row.text("key"), row.text("body"), row.whole("deleted"), row.text("commit_id")))
  /** What a file placement keeps in `control`: the ownership and the recovery rows of its objects (never the spans). */
  val Ownership: Set[String] = Set(ChronicleKinds.FileRoot, ChronicleKinds.FileObject, ChronicleKinds.FileOwned, ChronicleKinds.FileObserved,
    ChronicleKinds.FileOrphan, ChronicleKinds.UploadFileProof).map(_.name)
}

/** The start of a completed import whose upload bytes lie in a directory that the target inherited
  * ([[ClickHouseImportedFilesStart]]) on an owned server and a real directory. The import is REAL: the importer of the Files
  * placement reserves, copies, fills, reads back through the lent directory, verifies on its inventory, retires, hands the
  * directory off by the stamp and completes. Named fixtures, nothing else: the source is a tiny frozen memory source whose
  * header carries the trusted bindings, and the retirement is the fixture's (no PostgreSQL source is retired). The pair with a
  * real PostgreSQL source and real inherited objects is `PostgresToClickHouseFilesControlTest`.
  *
  * The directory is compared through an independent recursive listing that follows no link (names, types, device and inode,
  * lengths, digests, link counts of regular files) and the database through an independent image, before and after every
  * probe, refusal, admission and scan. A refusal is told by its code. Plants are made in the stored form and read back. */
sealed abstract class ClickHouseImportedFilesStartCases(takes: String => Boolean) extends ClickHouseTransferFixture {
  import ImportedFilesObservations.*

  // The suite is registered as two classes: the case at the importer's limit of retained widths imports 519 tables.
  override def munitTests() = super.munitTests().filter(test => takes(test.name))
  override val munitTimeout: scala.concurrent.duration.Duration = ClickHouseAdapter.LegBound

  private val deployed: Config = {
    val made = ChronicleFixtures.config()
    val hash = made.users.head.passwordHashFile
    made.copy(users = List("owner", "reserved", "zz134").map(id => UserConfig(id, id, hash, id == "owner", id == "owner")))
  }
  private val catalogue = IndexProfileCatalog.current(deployed)
  private val declared = ArchiveDeclaration.of(deployed, catalogue)
  private val manifest = EmbeddingManifest(EmbeddingSpaceDescriptor.from(deployed.embedding), None)
  private val adopted = AdoptedManifest(manifest, ManifestSource.Declared, SourceFixture.now)
  private val owned = catalogue.preferred
  private val space: Record.Space = Record.Space(owned.embedding.id, owned.embedding.dimensions, Value.SemanticJson(owned.embedding.json))
  private val registry: Vector[Record] = Vector[Record](space,
    Record.Profile(owned.profile, space.id, owned.policy.toString, Value.SemanticJson(owned.descriptor)),
    Record.Adoption(EmbeddingLedger.namespace, 1L, manifest.id, Value.Opaque(utf8(manifest.json.noSpaces)), false, SourceFixture.now)) ++
    declared.users.map(u => Record.OwnerTarget(u.id, owned.profile, 7L))
  private val admission: Vector[Record] = Vector(chronicle.SessionProjection.headsNamespace, chronicle.SessionProjection.piecesNamespace).flatMap { ns =>
    Record.AdmissionAccount(ns, "owner") +: Vector("owner", "reserved").map(user => Record.AdmissionMember(ns, user, group.toString))
  }
  private val people: Vector[Record] = declared.users.toVector.map(u => Record.User(u.id, u.login, u.enabled, u.credential))
  private def earlier(width: Int): Vector[Record] = {
    val other = IndexProfileCatalog.current(deployed.copy(embedding = deployed.embedding.copy(dimensions = width, revision = "retained earlier width"))).preferred
    val kept: Record.Space = Record.Space(other.embedding.id, other.embedding.dimensions, Value.SemanticJson(other.embedding.json))
    Vector[Record](kept, Record.Profile(s"retained/earlier-$width", kept.id, "retired policy", Value.SemanticJson(other.descriptor)))
  }
  private def records(retained: Seq[Int]): Vector[Record] = people ++ Vector[Record](Record.Group(group, "owner", "friends"), Record.Member(group, "owner"),
    Record.Member(group, "reserved"), Record.Epochs(53L, 28L)) ++ registry ++ retained.toVector.flatMap(earlier) ++ admission

  // ---- what a case reads of the directory and of the database, independently of the product ----

  private def count(db: TestDatabase, kind: String): Long = db.rows(s"SELECT count() AS n FROM control WHERE kind = '$kind' AND deleted = 0").head.whole("n")
  private def commitOf(db: TestDatabase, kind: String): String =
    db.rows(s"SELECT commit_id FROM control WHERE kind = '$kind' AND key = '${ClickHouseTransferRows.Archive}' AND deleted = 0").head.text("commit_id")
  private def timed[A](what: String)(work: => A): A = {
    val started = System.nanoTime()
    def load = java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
    val before = load
    try work finally println(f"imported files start: $what ${(System.nanoTime() - started) / 1e9}%.3f s; load $before%.2f -> $load%.2f")
  }

  // ---- the frozen source and the lender of the directory (as the importer's Files control test lends it) ----

  private final class Source(target: TargetId, root: RootBinding, trusted: TransferCommandBindings.Authority, all: Vector[Record]) extends ExportView {
    private val limits = batches
    private val expected = trusted.bindings
    val freeze = FreezeId(UUID.randomUUID())
    val frozen = Frozen(FreezeRequest(freeze, target, Placement.Files(root)), Header(PostgresLifecycle.searchFillSchema._2,
      archive, freeze.value, SourceFixture.now, Placement.Files(root), expected.deployment, expected.accountKeyIdentity, expected.adoption, expected.policy))
    val witness = ExportWitness.Source(frozen)
    val issuer = UUID.randomUUID()
    def requireUnchanged: IO[Unit] = IO.unit
    def validateClosure: IO[Unit] = IO {
      val keys = all.map(key).toSet
      all.foreach { r => Manifest.links(r).foreach {
        case Link.Exact(required) if keys(required) => ()
        case _ => throw TransferFailure(Refusal.MissingLink, Some(r.kind))
      }}
    }
    def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = IO.raiseError(TransferFailure(Refusal.InvalidBytes))
    def page(kind: LogicalKind, after: Option[Cursor]): IO[Page] = IO {
      val available = all.filter(_.kind == kind)
      def cursor(position: CursorPosition): Cursor = Cursor(kind, witness.snapshot, position)
      if (kind.accountKind.nonEmpty) {
        val from = after.map(_.position match {
          case CursorPosition.Account(id, bytes) if id == issuer => new String(bytes.toArray, UTF_8).toInt
          case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
        })
        def at(index: Int): Cursor = cursor(CursorPosition.Account(issuer, utf8(index.toString)))
        from match {
          case None if available.nonEmpty => Page(Vector.empty, Some(at(0)))
          case _ =>
            val start = from.getOrElse(0)
            val page = available.slice(start, start + limits.records)
            Page(page, Option.when(start + page.size < available.size)(at(start + page.size)))
        }
      } else {
        val last = after.map(_.position.asInstanceOf[CursorPosition.Keyset].last)
        val found = available.sortBy(key)(using keyOrder).filter(r => last.forall(k => keyOrder.lt(k, key(r))))
        val selected = found.take(limits.records)
        Page(selected, Option.when(selected.size < found.size)(cursor(CursorPosition.Keyset(key(selected.last)))))
      }
    }
    lazy val sealedManifest: SealedManifest = run(ExportView.scan(this, limits))
    def reservation: Reservation = Reservation(frozen, sealedManifest.root)
    def incoming(at: Progress): ImportUnit = at.phase match {
      case Phase.Copy(kind, after) => ImportUnit.prepare(reservation, at, run(page(kind, after)), limits)
      case _ => fail("not copying")
    }
    def admit(importer: StoreImport): Admission = run(importer.preflight(reservation, sealedManifest, this))
  }

  /** The directory lent to the importer for the duration of one callback: read-only, and a write is a failure of the case. */
  private final class Loan(dir: DiskByteFixture.Root, root: RootBinding, source: ExportView) extends RootLoan {
    private def shards: Vector[Shard] = {
      val at = dir.path.resolve(FileLayout.Objects)
      if (!Files.isDirectory(at)) Vector.empty
      else Using.resource(Files.list(at))(_.iterator().asScala.map(p => Shard(Integer.parseInt(p.getFileName.toString, 16))).toVector.sortBy(_.value))
    }
    def borrowing[A](use: (RootBorrow, PostgresTransferRoot.RootInventory) => IO[A]): IO[A] = IO.defer {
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
          def page(shard: Shard, after: Option[DiskCursor], limit: Int): CandidatePage = { check(); disk.candidates(shard, after, limit) }
        }
        val standing = IO(check())
        use(RootBorrow(RootBytes(root, bytes), standing), listed).guarantee(IO(live.set(false)))
      }
    }
    def reading[A](bounds: Bounds)(use: ExportView => IO[A]): IO[A] = IO.defer(use(source))
  }

  /** One database and one directory of their own, and the real import into them by the importer of the Files placement. */
  private final class World(val f: ClickHouseFixture, val dir: DiskByteFixture.Root, val root: RootBinding, retained: Seq[Int] = Nil) {
    val trusted: TransferCommandBindings.Authority = TransferCommandBindings.authority(deployed, adopted, Placement.Files(root))
    val expected = trusted.bindings
    val settings: EngineConfig = EngineConfig.production(f.db.endpoint)
    val engine: ClickHouseEngine = f.engine()
    private val physical = new Physical(f.db.direct, f.db.name, Engines.Units)
    val id: TargetId = TargetId(physical.identity(), f.db.name, Backend.ClickHouse)
    val source = new Source(id, root, trusted, records(retained))
    val loan = new Loan(dir, root, source)
    def importer: Resource[IO, StoreImport] = ClickHouseTransfer.filesResource(settings, trusted.declaration, root, expected.accountKeyIdentity,
      expected.adoption, expected.policy, batches, trusted.defaultIndexing.enabled, loan)
    private var retirement: Option[Retirement] = None
    def stampPath: Path = dir.path.resolve(".handoff-v1-" + RootAuthority.handoffDigest(root, retirement.getOrElse(fail("not retired"))).hex)
    def stamp(): Unit = dir.publishHandoff(root, Sha256(RootAuthority.handoffDigest(root, retirement.getOrElse(fail("not retired"))).hex))

    def reserve(t: StoreImport): Unit = { run(t.reserve(source.admit(t))); () }
    def readied(t: StoreImport): ReadbackWitness = {
      var at = run(t.journal(source.reservation))
      while (at.phase.isInstanceOf[Phase.Copy]) at = run(t.commit(source.incoming(at))).next
      while (at.phase != Phase.Ready) at = run(t.fill(source.reservation, at, batches)).next
      run(t.exporting(batches)(view => ReadbackWitness.scan(source.sealedManifest, view, batches)))
    }
    def finished(t: StoreImport, verified: Verified): Complete = {
      val retired = retire(verified)
      retirement = Some(retired)
      stamp()
      run(t.complete(verified, retired, Some(RootAuthority.handoff(root, retired))))
    }
    /** The whole import, in one importer. */
    def complete(): Complete = run(importer.use(t => IO.blocking {
      reserve(t)
      finished(t, run(t.verifyAt(source.reservation, readied(t))))
    }))
  }

  private type Probe = ClickHouseImportedFilesStart.Probe
  private val Why = ClickHouseImportedStoreStart.Reason

  private def probe(w: World): Probe = run(ClickHouseImportedFilesStart.probe(w.settings))
  private def reopen(w: World, probed: Probe, config: Config = deployed, bounds: Bounds = batches, resolution: Option[EmbeddingResolution] = None,
      selected: Option[RootBinding] = None, location: Option[chronicle.storage.files.DiskImmutableBytes.Location] = None): Resource[IO, ClickHouseDeclaredBootstrap.Ready] =
    ClickHouseImportedFilesStart.start(w.settings, config, resolution.getOrElse(EmbeddingResolution.declared(config, Some(probed.adoption))), probed,
      bounds, selected.getOrElse(w.root), location.getOrElse(w.dir.location))
  private def delivered(ready: ClickHouseDeclaredBootstrap.Ready): IO[Unit] = IO(fail("a handle was delivered"))
  private def standing: String = ClickHouseSelectedFailures.importedAnswer(Why.Standing).code
  private def placement: String = ClickHouseSelectedFailures.importedAnswer(Why.Placement).code
  private def declaration: String = ClickHouseSelectedFailures.importedAnswer(Why.Declaration).code
  private def evidence: String = ClickHouseSelectedFailures.importedAnswer(Why.Evidence).code
  private def moved: String = ClickHouseSelectedFailures.importedAnswer(Why.Moved).code
  private def widths: String = intercept[DomainError](throw ClickHouseSelectedFailures.widths).code
  private def rootCode: String = ClickHouseSelectedFailures.filesImporting(TransferFailure(Refusal.RootAuthority)) match {
    case failure: DomainError => failure.code
    case other => fail(s"not a typed refusal: $other")
  }
  private def code(work: => Any): String = intercept[DomainError](work).code

  /** `work` is refused by `expected`; the database and the directory are as they were, table by table, row by row and entry by
    * entry, and the directory's service lock is free again. */
  private def refuses(w: World, expected: String)(work: => Any): Unit = {
    val before = (image(w.f.db), listing(w.dir.path))
    assertEquals(code(work), expected)
    assertEquals((image(w.f.db), listing(w.dir.path)), before)
    SuccessorRootLockProbe.on(w.dir.path).assertAvailable(shared = false, available = true)
  }

  // ---- ordinary writes through an admitted handle ----

  private val header = """{"type":"session","id":"s","version":3}"""
  private def line(id: String, text: String): String = Json.obj("type" -> Json.fromString("message"), "id" -> Json.fromString(id), "text" -> Json.fromString(text)).noSpaces
  private def raw(text: String): RawFile = {
    val body = List(header, line("record", text)).mkString("\n") + "\n"
    RawFile("raw.jsonl", ChronicleWire.hash(body), body)
  }
  private def input(file: RawFile): IngestRequest = ChronicleFixtures.snapshot().copy(digest = file.sha256, files = List(file), messages = Nil)
  private def appended(previous: IngestRequest, text: String): IngestRequest = {
    val body = previous.files.head.content + line("next", text) + "\n"
    previous.copy(requestId = UUID.randomUUID(), expectedRevision = 1, digest = ChronicleWire.hash(body), files = List(RawFile("raw.jsonl", ChronicleWire.hash(body), body)))
  }
  private def contents(ready: ClickHouseDeclaredBootstrap.Ready, id: UUID, revision: Int): List[RawFile] =
    ready.native.rawStore(64).raw("owner", id, Some(revision)).files

  test("a completed Files import is probed, started under the directory's lease, read, written, released and started again, also after a later write") {
    timed("started and restarted") { ClickHouseFixture { f => DiskByteFixture.unbound { dir =>
      val root = dir.reserve(archive)
      dir.adopt(root)
      val w = new World(f, dir, root)
      val done = w.complete()
      assertEquals(run(w.importer.use(_.standing(None))), TargetStanding.Complete(done))
      val untouched = listing(dir.path)
      assert(untouched.contains(w.stampPath.getFileName.toString), "the hand-off stamp is in the directory")
      val imported = image(f.db)

      // The probe is read-only and needs no directory.
      val probed = probe(w)
      assertEquals(probed.adoption, adopted)
      assertEquals((image(f.db), listing(dir.path)), (imported, untouched))

      // The first serving. The directory is only read; the database gains the first serving binding of the namespaces that
      // the import left unbound, and nothing of the transfer or of the file ownership changes.
      val transfer = Set(ClickHouseTransferRows.State, ClickHouseTransferRows.CompleteEvent, ClickHouseTransferRows.VerifiedEvent, ChronicleKinds.FileRoot.name)
      val recorded = versions(f.db, transfer)
      assert(recorded.nonEmpty)
      val first = input(raw("first 🐎"))
      assert(!run(w.engine.read(view => ClickHouseImportedStoreEvidence.bindings(view, catalogue))), "the import left both namespaces unbound")
      val saved = timed("first start")(run(reopen(w, probed).use(ready => IO.blocking {
        assertEquals(ready.native.filePlacement.map(_.binding), Some(root))
        assertEquals(ready.native.reading(view => Users.get(view, "owner")).map(u => (u.login, u.enabled, u.admin)), Some(("owner", true, true)))
        assertEquals(listing(dir.path), untouched)
        ready.native.ingest("owner", first)
      })))
      assertEquals(versions(f.db, transfer), recorded)
      assert(run(w.engine.read(view => ClickHouseImportedStoreEvidence.bindings(view, catalogue))), "the first serving bound both namespaces")
      val afterFirst = listing(dir.path)
      assert(untouched.forall((name, entry) => afterFirst.get(name).contains(entry)), "nothing the import left in the directory changed")
      assertEquals(afterFirst.keySet.count(_.matches("objects/[0-9a-f]{2}/[0-9a-f]{32}")), 1)

      // Everything is closed. The completion is the same occurrence; only today's head moved.
      val reprobed = probe(w)
      assertEquals(reprobed.occurrence, probed.occurrence)
      assertEquals(run(w.importer.use(_.standing(None))), TargetStanding.Complete(done))
      val newer = head(f)
      val second = appended(first, "second 終")
      val receipt = run(reopen(w, reprobed).use(ready => IO.blocking {
        assertEquals(contents(ready, saved.sessionId, 1), first.files)
        assertEquals(head(f), newer, "a start of a bound store writes nothing")
        val next = ready.native.ingest("owner", second)
        assertEquals(contents(ready, saved.sessionId, 2), second.files)
        next
      }))
      assertEquals(receipt.revision, 2)

      // After an ordinary later write the head is not the completion's, and the store starts a third time.
      val third = probe(w)
      assertEquals(third.occurrence, probed.occurrence)
      run(reopen(w, third).use(ready => IO.blocking {
        assertEquals(contents(ready, saved.sessionId, 1), first.files)
        assertEquals(contents(ready, saved.sessionId, 2), second.files)
        // The directory's bytes are the placement's own and cannot reclaim: nothing is entered, listed or erased.
        val bytes = ready.native.filePlacement.get.bytes
        assertEquals(bytes.tryReclaim(Shard(0))(fail("a reclaim scope was entered")), None)
        intercept[ByteFailure.Invalid](bytes.erase(ObjectId(0L, 0L)))
        intercept[ByteFailure.Invalid](bytes.candidates(Shard(0), None, 1))
      }))
      val last = listing(dir.path)
      assert(afterFirst.filter(_._2._1 == "file").forall((name, entry) => last.get(name).contains(entry)), "no regular file of the directory changed")
      assertEquals(w.stampPath.toFile.exists(), true)
    }}}
  }

  private def newest(db: TestDatabase, kind: String, key: String): Option[(String, Long)] =
    db.rows(s"SELECT body, deleted FROM control WHERE kind = '$kind' AND key = '$key' ORDER BY seq DESC LIMIT 1").headOption.map(row => row.text("body") -> row.whole("deleted"))
  private def rootRowPlanted(w: World, row: ClickHouseFileRows.Root): Unit = {
    run(w.engine.write(_.put(ClickHouseFileRows.rootRow(row))))
    assertEquals(newest(w.f.db, ChronicleKinds.FileRoot.name, ClickHouseFileRows.RootKey), Some(ClickHouseFileRows.rootRow(row).body -> 0L))
  }

  test("a reserved, a ready and a verified import are refused by their standing before a directory is named") {
    timed("standings and presented archives") { ClickHouseFixture { f => DiskByteFixture.unbound { dir =>
      val root = dir.reserve(archive)
      dir.adopt(root)
      val w = new World(f, dir, root)
      def refusedBy(expected: String): Unit = {
        val before = (image(f.db), listing(dir.path))
        assertEquals(code(probe(w)), expected)
        assertEquals((image(f.db), listing(dir.path)), before)
      }
      run(w.importer.use(t => IO.blocking(w.reserve(t))))
      refusedBy(standing)
      run(w.importer.use(t => IO.blocking { w.readied(t); () }))
      refusedBy(standing)
      val verified = run(w.importer.use(t => IO.blocking(run(t.verifyAt(w.source.reservation, w.readied(t))))))
      refusedBy(standing)
      // Verified is not Complete: the successor's own entrance refuses too, and a probe of it is no lease.
      run(w.importer.use(t => IO.blocking(w.finished(t, verified))))
      val probed = probe(w)
      assertEquals(probed.adoption, adopted)
    }}}
  }

  test("a completed Store import and an ordinary archive on a disk are refused by their standings, and neither refusal opens or activates a directory") {
    timed("presented archives") {
      ClickHouseFixture { s =>
        // A completed STORE import: the entrance of the Store route, not this one.
        val store = new ClickHouseSelectedImportedFixture.Import(s, ClickHouseSelectedImportedFixture.configuration(), Bounds.Production, None)
        store.complete()
        val before = image(s.db)
        assertEquals(code(run(ClickHouseImportedFilesStart.probe(store.settings))), placement)
        assertEquals(image(s.db), before)
      }
      ClickHouseFilesystemAdapter.withDisk { (o, diskRoot) =>
        // An ordinary archive on a disk that no transfer ever touched, started and released.
        Using.resource(ClickHouseFilesystemAdapter.diskSelection(diskRoot)) { selection =>
          ClickHouseFilesystemAdapter.open(o.engine(), o.limits, plain, selection, UnitSeam.none)
          ()
        }
        val before = (image(o.db), listing(diskRoot.path))
        assertEquals(code(run(ClickHouseImportedFilesStart.probe(EngineConfig.production(o.db.endpoint)))), moved)
        assertEquals((image(o.db), listing(diskRoot.path)), before)
      }
    }
  }

  test("changed trusted inputs, a wrong pin, a damaged root row, a rewritten completion, an absent, copied or other directory and a held lock refuse by code and change nothing; a later adoption makes a probe stale") {
    timed("refusals after a real completion") { ClickHouseFixture { f => DiskByteFixture.unbound { dir =>
      val root = dir.reserve(archive)
      dir.adopt(root)
      val w = new World(f, dir, root)
      val done = w.complete()
      val probed = probe(w)
      def starting(expected: String, config: Config = deployed, bounds: Bounds = batches, resolution: Option[EmbeddingResolution] = None,
          selected: Option[RootBinding] = None, stale: Probe = probed): Unit =
        refuses(w, expected)(run(reopen(w, stale, config, bounds, resolution, selected).use(delivered)))

      // Trusted inputs, each different from what the import was made under; none is read from the rows.
      starting(declaration, deployed.copy(indexingPolicy = deployed.indexingPolicy.copy(defaultEnabled = !deployed.indexingPolicy.defaultEnabled)))
      starting(declaration, deployed.copy(users = deployed.users.map(u => if (u.id == "zz134") u.copy(enabled = true) else u)))
      starting(declaration, deployed.copy(embedding = deployed.embedding.copy(revision = "another revision")))
      starting(declaration, bounds = Bounds.Production)
      starting(declaration, resolution = Some(EmbeddingResolution.declared(deployed, None)))
      // The pin is the operator's own: a pin of another nonce or another archive is no pin of this import.
      starting(declaration, selected = Some(root.copy(nonce = UUID.randomUUID())))
      starting(declaration, selected = Some(root.copy(archive = UUID.randomUUID())))

      // The ready root row, damaged in its stored form and read back: not ready, another pin, absent.
      rootRowPlanted(w, ClickHouseFileRows.Root(root, ready = false))
      refuses(w, evidence)(probe(w))
      starting(evidence)
      rootRowPlanted(w, ClickHouseFileRows.Root(root.copy(archive = UUID.randomUUID()), ready = true))
      refuses(w, evidence)(probe(w))
      run(w.engine.write(_.delete(ChronicleKinds.FileRoot.name, ClickHouseFileRows.RootKey)))
      assertEquals(newest(f.db, ChronicleKinds.FileRoot.name, ClickHouseFileRows.RootKey).map(_._2), Some(1L))
      refuses(w, evidence)(probe(w))
      rootRowPlanted(w, ClickHouseFileRows.Root(root, ready = true))
      assertEquals(probe(w).occurrence, probed.occurrence)

      // The completion event's commit token rewritten alone, read back, and restored: the physical completion changed.
      val token = commitOf(f.db, ClickHouseTransferRows.CompleteEvent)
      assertEquals(token, new String(done.head.token.toArray, UTF_8))
      def rewrite(to: String): Unit = {
        f.db.command(s"ALTER TABLE control UPDATE commit_id = '$to' WHERE kind = '${ClickHouseTransferRows.CompleteEvent}' AND key = '${ClickHouseTransferRows.Archive}' AND seq = ${done.head.generation} SETTINGS mutations_sync = 2")
        assertEquals(commitOf(f.db, ClickHouseTransferRows.CompleteEvent), to)
      }
      rewrite(UUID.randomUUID().toString)
      refuses(w, evidence)(probe(w))
      starting(evidence)
      rewrite(token)
      assertEquals(probe(w).occurrence, probed.occurrence)

      // The directory. An absent stamp: refused, and a refusal never recreates it. Then restored.
      val stampName = w.stampPath
      assert(Files.isRegularFile(stampName))
      Files.delete(stampName)
      starting(rootCode)
      assert(!Files.exists(stampName), "a refused start recreated the hand-off stamp")
      // A copy of the marker under the stamp's name is another inode: no stamp.
      Files.copy(dir.path.resolve(FileLayout.Marker), stampName)
      starting(rootCode)
      Files.delete(stampName)
      assert(!Files.exists(stampName))
      w.stamp()
      assert(Files.isRegularFile(stampName))
      // Another directory, empty: neither the pin's inode nor its marker.
      DiskByteFixture.unbound { other =>
        val untouched = listing(other.path)
        refuses(w, rootCode)(run(reopen(w, probed, location = Some(other.location)).use(delivered)))
        assertEquals(listing(other.path), untouched)
      }
      // Another process holds the directory: not a verdict about it, the root's own typed answer.
      run(reopen(w, probed).use(_ => IO.blocking {
        val before = (image(f.db), listing(dir.path))
        intercept[ByteFailure.Busy](run(reopen(w, probed).use(delivered)))
        assertEquals((image(f.db), listing(dir.path)), before)
      }))
      SuccessorRootLockProbe.on(dir.path).assertAvailable(shared = false, available = true)
      assertEquals(probe(w).occurrence, probed.occurrence)

      // A later adoption in the ledger: the old probe is another occurrence, and the new probe's adoption is not the declared one.
      val later = manifest.copy(space = manifest.space.copy(revision = "planted"))
      run(w.engine.write(view => new ClickHouseManifestLedger(EmbeddingLedger.namespace).on(view).adopt(later, ManifestSource.Declared, SourceFixture.now)))
      assertEquals(count(f.db, ClickHouseManifestLedger.Kind), 2L)
      starting(moved)
      val changed = probe(w)
      assertEquals(changed.adoption.manifest, later)
      refuses(w, declaration)(run(reopen(w, changed).use(delivered)))
    }}}
  }

  test("a completed import that retains an earlier width is served, released, served again, read and written through the second handle, as the Store route serves it") {
    timed("retained width") { ClickHouseFixture { f => DiskByteFixture.unbound { dir =>
      val root = dir.reserve(archive)
      dir.adopt(root)
      val w = new World(f, dir, root, Seq(5))
      val done = w.complete()
      val first = input(raw("first 🐎"))
      val saved = run(reopen(w, probe(w)).use(ready => IO.blocking(ready.native.ingest("owner", first))))
      assert(run(w.engine.read(view => ClickHouseImportedStoreEvidence.bindings(view, catalogue))), "the first serving bound both namespaces")
      // Released whole. The second acquisition rebinds nothing and runs no DDL: the database is as the first handle left it.
      val settled = image(f.db)
      val second = appended(first, "second 終")
      run(reopen(w, probe(w)).use(ready => IO.blocking {
        assertEquals(contents(ready, saved.sessionId, 1), first.files)
        assertEquals(image(f.db), settled, "the second acquisition changed the database")
        ready.native.ingest("owner", second)
        assertEquals(contents(ready, saved.sessionId, 2), second.files)
      }))
      assertEquals(run(w.importer.use(_.standing(None))), TargetStanding.Complete(done))
    }}}
  }

  private def tableNames(db: TestDatabase): Set[String] = db.rows("SELECT name FROM system.tables WHERE database = currentDatabase()").map(_.text("name")).toSet
  /** The tables of the pieces index of a space of `width` dimensions, as its adapter declares them, that no other width shares. */
  private def widthTables(width: Int): Set[String] = {
    def declaredBy(dimensions: Int): Set[String] = new ClickHouseRetrieval(chronicle.SessionProjection.piecesNamespace,
      Some(RetrievalProfile(owned.embedding.copy(dimensions = dimensions), chronicle.SessionProjection.retrievalPolicy)), chronicle.SearchPolicy.candidatesPerLeg, None,
      RetrievalLayout.Manifest).tables.map(_.name).toSet
    declaredBy(width) -- declaredBy(owned.embedding.dimensions)
  }

  test("a Manifest table of a retained width that is missing from a completed import is refused by the width before any write, and nothing is repaired") {
    timed("retained width, a table missing") { ClickHouseFixture { f => DiskByteFixture.unbound { dir =>
      val root = dir.reserve(archive)
      dir.adopt(root)
      val w = new World(f, dir, root, Seq(5))
      w.complete()
      val missing = widthTables(5)
      assertEquals(missing.size, 1)
      assert(missing.subsetOf(tableNames(f.db)), "the import made the retained width's Manifest table")
      f.db.command(s"DROP TABLE ${missing.head} SYNC")
      assert(missing.intersect(tableNames(f.db)).isEmpty, "the table is gone")
      refuses(w, widths)(run(reopen(w, probe(w)).use(delivered)))
      assert(missing.intersect(tableNames(f.db)).isEmpty, "a refusal repaired the table")
      assert(!run(w.engine.read(view => ClickHouseImportedStoreEvidence.bindings(view, catalogue))), "a refusal bound a namespace")
    }}}
  }

  /** The stated limit of retained widths. The registry's census (`ClickHouseTransferRegistry`) bounds the spaces of a plan long
    * before the physical catalogue's table limit could matter; the case measures it once: the largest plan that the importer admits
    * is imported, probed, served and written, and one more is refused whole by its code before any reservation. */
  test("the largest number of retained widths that the importer admits is imported and served; one more is refused whole before any reservation") {
    timed("catalogue limit") { ClickHouseFixture { f => DiskByteFixture.unbound { dir =>
      val root = dir.reserve(archive)
      dir.adopt(root)
      def widthsOf(count: Int): Seq[Int] = (1 to count).map(owned.embedding.dimensions + _)
      def preflight(on: ClickHouseFixture, count: Int): Try[Admission] = {
        val w = new World(on, dir, root, widthsOf(count))
        Try(run(w.importer.use(t => IO.blocking(w.source.admit(t)))))
      }
      def refusedAsLimit(answer: Try[Admission]): Boolean = answer match {
        case Failure(failure: TransferFailure) if failure.code == Refusal.Limit => true
        case Failure(other) => throw other
        case Success(_) => false
      }
      // The registry's census bounds a plan well below 512 spaces; the search needs a width that is refused and one that is not.
      var (admitted, refused) = (1, 511)
      assert(!refusedAsLimit(preflight(f, admitted)) && refusedAsLimit(preflight(f, refused)), "the bounds of the search")
      while (refused - admitted > 1) {
        val middle = (admitted + refused) / 2
        if (refusedAsLimit(preflight(f, middle))) refused = middle else admitted = middle
      }
      println(s"imported files start: the largest plan admitted retains $admitted widths; $refused are refused")

      // One more: refused whole before a reservation, the target as it was and still empty.
      ClickHouseFixture { g =>
        assertEquals(tableNames(g.db), Set.empty[String])
        val w = new World(g, dir, root, widthsOf(refused))
        assertEquals(intercept[TransferFailure](run(w.importer.use(t => IO.blocking(w.source.admit(t))))).code, Refusal.Limit)
        assertEquals(tableNames(g.db), Set.empty[String], "a refused plan made a table")
        run(w.importer.use(_.standing(None))) match {
          case TargetStanding.Empty(_) => ()
          case other => fail(s"expected an empty target, got $other")
        }
      }

      // The largest: imported, probed, served and written, within the catalogue.
      val w = new World(f, dir, root, widthsOf(admitted))
      val done = timed(s"the whole import of $admitted retained widths")(w.complete())
      val tables = tableNames(f.db)
      println(s"imported files start: a database of ${tables.size} tables")
      assertEquals(widthsOf(admitted).map(widthTables).foldLeft(Set.empty[String])(_ ++ _).diff(tables), Set.empty[String])
      timed("the first serving at the limit")(run(reopen(w, probe(w)).use(ready => IO.blocking(ready.native.ingest("owner", input(raw("at the limit")))))))
      assertEquals(run(w.importer.use(_.standing(None))), TargetStanding.Complete(done))
      println("imported files start: the largest plan was carried to its end")
    }}}
  }

  test("an admitted handle cannot claim, unlink or move a file that no ticket names: the scan of every populated shard leaves the directory and the ownership rows as they were, and the purge of its source finishes and unlinks exactly the files that its postings name") {
    timed("sealed recovery") { ClickHouseFixture { f => DiskByteFixture.unbound { dir =>
      val root = dir.reserve(archive)
      dir.adopt(root)
      val w = new World(f, dir, root)
      w.complete()
      val probed = probe(w)
      val first = input(raw("kept 🐎"))
      run(reopen(w, probed).use(ready => IO.blocking {
        val saved = ready.native.ingest("owner", first)
        ready.native.ingest("owner", appended(first, "also kept"))
        val placement = ready.native.filePlacement.get
        val objects = listing(dir.path).keys.filter(_.matches("objects/[0-9a-f]{2}/[0-9a-f]{32}")).toVector
        assertEquals(objects.size, 2)
        // An object that no row names, whose first observation is older than a week: what the scan would claim and unlink.
        val unknown = ObjectId(ObjectId.fromHex(objects.head.split('/').last).high ^ 1L, 77L)
        val planted = dir.path.resolve(objects.head).resolveSibling(unknown.hex)
        Files.write(planted, "unknown".getBytes(UTF_8))
        ready.native.writing(view => view.put(ClickHouseFileRows.observation(placement.binding, unknown, view.stamp - (ClickHouseFileRecovery.OrphanAge + 1.hour).toMillis)))
        val directory = listing(dir.path)
        val owners = versions(f.db, Ownership)
        assert(owners.exists(_._2 == ChronicleKinds.FileObserved.name), "the observation was planted and read back")
        val shards = directory.keys.filter(_.matches("objects/[0-9a-f]{2}")).map(n => Shard(Integer.parseInt(n.split('/').last, 16))).toVector
        assert(shards.nonEmpty)

        // The explicit scan of every populated shard, from the admitted storage: no scope is entered.
        val recovery = new ClickHouseFileRecovery(ready.native, placement)
        shards.foreach(shard => assertEquals(recovery.scan(shard, None), None))
        // The purge of the source whose files these are, and the sweep, however often maintenance runs them: the purge FINISHES.
        // The files it removes are the ones that the source's postings name, read before it; the unknown object stays.
        val named = ready.native.reading(view => view.range(ChronicleKinds.FileOwned.page(saved.sessionId)(None, 100)).map(ClickHouseFileRows.ownedId(saved.sessionId, _)))
        val predicted = named.map(id => dir.path.relativize(DiskByteFixture.finalPath(dir.path, id)).toString).toSet
        assertEquals(predicted, objects.toSet)
        assert(ready.native.mutations.mutate("owner")(_.purge(saved.sessionId)))
        (1 to 3).foreach { _ =>
          run(ready.native.maintenance.deletePurged)
          run(ready.native.maintenance.sweepUploads)
        }
        assertEquals(listing(dir.path), directory -- predicted)
        assertEquals(ready.native.reading(view => view.range(ChronicleKinds.PurgeQ.page()(None, 100)).size), 0)
        assertEquals(ready.native.reading(view => view.range(ChronicleKinds.FileOwned.page()(None, 100)).size), 0)
        assertEquals(count(f.db, ChronicleKinds.FileOrphan.name), 0L)
        assertEquals(versions(f.db, Set(ChronicleKinds.FileObserved.name)), owners.filter(_._2 == ChronicleKinds.FileObserved.name))
        named.foreach(id => intercept[ByteFailure.Missing](placement.bytes.read(id, 0L, 1)))
        // The scan, after the purge as before it, still enters no scope and the unknown object stays.
        shards.foreach(shard => assertEquals(recovery.scan(shard, None), None))
        assertEquals(listing(dir.path), directory -- predicted)
      }))
      // The head is later than the completion's, the source is purged, and the import still reopens.
      assertEquals(probe(w).occurrence, probed.occurrence)
      run(reopen(w, probe(w)).use(_ => IO.unit))
    }}}
  }

  private val plain: Config = ChronicleFixtures.config()

  test("the same recovery over memory bytes: unsealed it unlinks the unknown object and the purged file, behind the seal only the purged file, which its ticket names") {
    timed("sealed against unsealed") {
      def lifecycle(sealing: Boolean): (Set[ObjectId], Set[ObjectId], ObjectId, Set[ObjectId]) = ClickHouseFixture { f =>
        val bytes = ObservedImmutableBytes.memory()
        val binding = RootBinding(FileLayout.Version, UUID.randomUUID(), UUID.randomUUID(), 0L, 0L)
        Using.resource(ClickHouseFilePlacement.withBytes(binding, if (sealing) ClickHouseImportedFilesStart.sealedBytes(bytes) else bytes)) { selection =>
          val storage = ClickHouseFilesystemAdapter.open(f.engine(), f.limits, plain, selection, UnitSeam.none)
          val saved = storage.ingest("a", input(raw("named")))
          val placement = storage.filePlacement.get
          val named = storage.reading(view => view.range(ChronicleKinds.FileObject.page()(None, 64)).map(ClickHouseFileRows.entry(placement.binding, _))).map(_.id).toSet
          assert(named.nonEmpty)
          val token = RawFiles.token(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
          val unknown = bytes.withStaging(token)(bytes.put(token, BoundedBlocks(1L, None, Iterator(Array(42.toByte))))).id
          storage.writing(view => view.put(ClickHouseFileRows.observation(placement.binding, unknown, view.stamp - (ClickHouseFileRecovery.OrphanAge + 1.hour).toMillis)))
          val recovery = new ClickHouseFileRecovery(storage, placement)
          (named + unknown).map(_.shard).foreach(shard => recovery.scan(shard, None))
          assert(storage.mutations.mutate("a")(_.purge(saved.sessionId)))
          (1 to 3).foreach { _ =>
            run(storage.maintenance.deletePurged)
            run(storage.maintenance.sweepUploads)
          }
          val erased = bytes.operations.collect { case ObservedImmutableBytes.Operation.Erase(id) => id }.toSet
          val kept = (named + unknown).filter(id => scala.util.Try(bytes.read(id, 0L, 1)).isSuccess)
          (erased, named, unknown, kept)
        }
      }
      val (open, openNamed, openUnknown, openKept) = lifecycle(sealing = false)
      assertEquals(open, openNamed + openUnknown)
      assertEquals(openKept, Set.empty[ObjectId])
      val (closed, closedNamed, closedUnknown, closedKept) = lifecycle(sealing = true)
      assertEquals(closed, closedNamed)
      assertEquals(closedKept, Set(closedUnknown))
    }
  }

  // ---- the job queue of a serving: the same history on the inherited directory and on an ordinary disk store ----

  /** A lease that outlasts every case by far. */
  private val QueueLease = 3600
  private type RowVersion = (Long, String, String, String, Long, String)
  /** The physical rows of `control` that `where` selects, read back independently of the product. */
  private def rowVersions(db: TestDatabase, where: String): Vector[RowVersion] =
    db.rows(s"SELECT seq, kind, key, body, deleted, commit_id FROM control WHERE $where ORDER BY seq, kind, key, commit_id")
      .map(row => (row.whole("seq"), row.text("kind"), row.text("key"), row.text("body"), row.whole("deleted"), row.text("commit_id")))
  private def storeClock(db: TestDatabase): Long = db.rows("SELECT toUnixTimestamp64Milli(now64(3)) AS stamp").head.whole("stamp")

  /** Every entry under `dir`, without following a link: name, type, device and inode, and of a regular file its link count,
    * length and digest. A regular file of no bytes (a lock, possibly live) is statted and never opened. */
  private def statted(dir: Path): Map[String, (String, Long, Long, Long, Long, String)] = Using.resource(Files.walk(dir)) { walk =>
    walk.iterator().asScala.map { p =>
      val a = Files.readAttributes(p, classOf[BasicFileAttributes], LinkOption.NOFOLLOW_LINKS)
      val u = Files.readAttributes(p, "unix:dev,ino,nlink", LinkOption.NOFOLLOW_LINKS)
      val kind = if (a.isSymbolicLink) "link" else if (a.isDirectory) "directory" else if (a.isRegularFile) "file" else "other"
      val digest = if (!a.isRegularFile) "" else if (a.size == 0L) "empty"
        else java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)))
      dir.relativize(p).toString -> ((kind, number(u, "dev"), number(u, "ino"), if (a.isRegularFile) number(u, "nlink") else 0L,
        if (a.isRegularFile) a.size else 0L, digest))
    }.toMap
  }

  /** A job as the store keeps it, its source's head and its row of the queue, read by an engine that is not the product's. */
  private final case class JobSeen(job: StoredJob, head: Int, queued: Boolean)
  private def jobOf(reader: ClickHouseEngine, id: UUID): JobSeen = run(reader.read { view =>
    val job = JobRows.value(JobRows.kind, view.get(JobRows.kind.name, JobRows.kind.key(id)).getOrElse(fail(s"no job $id")).body)
    val source = SrcRow.value(view.get(SrcRow.kind.name, SrcRow.kind.key(job.source)).getOrElse(fail(s"no head of $id")))
    JobSeen(job, source.head, view.get(ChronicleKinds.JobQ.name, ChronicleKinds.JobQ.key(id)).nonEmpty)
  })
  /** What two stores must agree on after the same history: a job's revision is its name's. */
  private final case class QueueStanding(name: String, state: chronicle.api.JobState, error: Option[String], fence: Long, leased: Boolean, waiting: Boolean,
      bulk: Option[Boolean], queued: Boolean)
  private def queueStanding(reader: ClickHouseEngine, named: Vector[(String, UUID)]): Vector[QueueStanding] = named.map { (name, id) =>
    val found = jobOf(reader, id)
    QueueStanding(name, found.job.state, found.job.error, found.job.fence, found.job.until.isDefined, found.job.waitingSince.isDefined, found.job.bulk, found.queued)
  }
  private final case class StaleAnswers(progress: Boolean, renew: Boolean, defer: Boolean)
  private def staleAnswers(archive: chronicle.SessionArchive, claim: chronicle.Claim): StaleAnswers =
    StaleAnswers(archive.progress(claim, 0, 1), archive.renew(claim, QueueLease), archive.defer(claim, 1))
  private def ended(reader: ClickHouseEngine, id: UUID): Boolean = {
    val found = jobOf(reader, id)
    (found.job.state, found.job.error, found.queued) == ((chronicle.api.JobState.Failed, Some(chronicle.Jobs.supersededRevision), false))
  }
  private def inFlight(reader: ClickHouseEngine, id: UUID): Boolean = {
    val found = jobOf(reader, id)
    (found.job.state, found.job.until.isDefined, found.queued) == ((chronicle.api.JobState.Running, true, true))
  }

  /** Takes a job's waiting time and class away, as an owned writer can: the two fields an ordinary start fills. */
  private def queueUnfill(native: ClickHouseStorage, id: UUID): Unit = native.writing { view =>
    val job = JobRows.value(JobRows.kind, view.get(JobRows.kind.name, JobRows.kind.key(id)).getOrElse(fail("no job to plant")).body)
    JobRows.put(view, job.copy(waitingSince = None, bulk = None))
  }
  /** The same history on any store: a session's first revision, claimed with a live lease; its second revision, whose job
    * waits behind the claimed one; a head job whose waiting time and class are then taken away; and a head job in order. */
  private final case class QueueHistory(old: UUID, head: UUID, unfilled: UUID, control: UUID, claim: chronicle.Claim) {
    def named: Vector[(String, UUID)] = Vector("old" -> old, "head" -> head, "unfilled" -> unfilled, "control" -> control)
  }
  private def queueHistory(archive: chronicle.SessionArchive, native: ClickHouseStorage): QueueHistory = {
    val first = input(raw("a claimed first revision 🐎"))
    val saved = archive.ingest("owner", first)
    val claim = archive.claim(archive.knownProfiles, chronicle.ClaimScope.Owner("owner"), QueueLease).getOrElse(fail("the first job was not claimed"))
    assertEquals(claim.jobId, saved.jobId)
    val second = archive.ingest("owner", appended(first, "the revision that supersedes it"))
    val bare = archive.ingest("owner", input(raw("a head that loses its wait")))
    val control = archive.ingest("owner", input(raw("a head in order")))
    queueUnfill(native, bare.jobId)
    QueueHistory(saved.jobId, second.jobId, bare.jobId, control.jobId, claim)
  }
  /** What the history leaves, read independently before any restart. */
  private def queueChecked(db: TestDatabase, reader: ClickHouseEngine, made: QueueHistory): Unit = {
    val old = jobOf(reader, made.old)
    assertEquals((old.job.state, old.queued), (chronicle.api.JobState.Running, true))
    assert(old.job.until.exists(_ > ClickHouseJobTimes.fromMillis(storeClock(db))), "the claim's lease is live at the store's clock")
    assert(old.head > old.job.revision, "a newer revision of the claimed job's source is the head")
    val head = jobOf(reader, made.head)
    assertEquals((head.job.state, head.job.revision, head.queued), (chronicle.api.JobState.Queued, old.head, true))
    val unfilled = jobOf(reader, made.unfilled).job
    assertEquals((unfilled.state, unfilled.waitingSince, unfilled.bulk), (chronicle.api.JobState.Queued, None, None))
    val control = jobOf(reader, made.control).job
    assertEquals((control.state, control.waitingSince.isDefined, control.bulk.isDefined), (chronicle.api.JobState.Queued, true, true))
  }

  test("a second serving of a completed Files import repairs its job queue as the restart of an ordinary disk store does: the same jobs and the same answers to the stale claim, the directory and the evidence as they were; a quiet serving writes nothing") {
    timed("queue repair, imported against ordinary") { ClickHouseFixture { f => DiskByteFixture.unbound { dir =>
      val root = dir.reserve(archive)
      dir.adopt(root)
      val w = new World(f, dir, root)
      val done = w.complete()
      val completed = head(f)
      val original = rowVersions(f.db, s"seq <= $completed")
      val reader = w.engine

      // The first serving binds the namespaces; the history is made through its ports, and everything is released.
      val made = run(reopen(w, probe(w)).use(ready => IO.blocking(queueHistory(ready.native, ready.native))))
      queueChecked(f.db, reader, made)
      val unrepaired = queueStanding(reader, made.named)
      val orderBefore = jobOf(reader, made.control).job

      // What the second serving must leave as it is, read independently of the product.
      val probed = probe(w)
      val directory = statted(dir.path)
      assert(directory.contains(w.stampPath.getFileName.toString), "the hand-off stamp is in the directory")
      val before = head(f)
      val prefix = rowVersions(f.db, s"seq <= $before")
      val owners = versions(f.db, Ownership)
      val rootRow = newest(f.db, ChronicleKinds.FileRoot.name, ClickHouseFileRows.RootKey)

      val (imported, stale, claimable, order) = timed("the second serving")(run(reopen(w, probed).use(ready => IO.blocking {
        val repaired = head(f)
        val block = f.db.rows(s"SELECT count() AS versions, sum(length(key) + length(body)) AS bytes FROM control WHERE seq > $before AND seq <= $repaired").head
        println(s"cq2 repair of the second serving: ${repaired - before} slots, ${block.whole("versions")} rows, ${block.whole("bytes")} bytes")
        val state = queueStanding(reader, made.named)
        val order = jobOf(reader, made.control).job
        val told = staleAnswers(ready.native, made.claim)
        val taken = (0 until 3).flatMap(_ => ready.native.claim(ready.native.knownProfiles, chronicle.ClaimScope.Owner("owner"), QueueLease)).map(_.jobId).toSet
        (state, told, taken, order)
      })))
      val settled = head(f)

      // The directory, the root row, the stamp and the transfer's evidence are what they were.
      assertEquals(statted(dir.path), directory)
      assertEquals(rowVersions(f.db, s"seq <= $before"), prefix)
      assertEquals(rowVersions(f.db, s"seq <= $completed"), original)
      assertEquals(versions(f.db, Ownership), owners)
      assertEquals(newest(f.db, ChronicleKinds.FileRoot.name, ClickHouseFileRows.RootKey), rootRow)

      // An ordinary store on a disk, the same history, restarted.
      val (native, nativeStale) = ClickHouseFilesystemAdapter.withDisk { (o, diskRoot) =>
        Using.resource(ClickHouseFilesystemAdapter.diskSelection(diskRoot)) { selection =>
          val first = ClickHouseFilesystemAdapter.open(o.engine(), o.limits, deployed, selection, UnitSeam.none)
          val twin = queueHistory(first, first)
          queueChecked(o.db, o.engine(), twin)
          val restarted = ClickHouseFilesystemAdapter.unopened(o.engine(), o.limits, deployed, selection, UnitSeam.none)
          restarted.start(declared, _ => ())
          queueStanding(o.engine(), twin.named) -> staleAnswers(restarted, twin.claim)
        }
      }
      println(s"cq2 imported: $imported\ncq2 native:   $native\ncq2 answers imported: $stale; native: $nativeStale")
      assertEquals(imported, native, "the second serving of the imported directory and the restart of an ordinary store show the same jobs")
      assertEquals(stale, nativeStale, "and the same answers to the stale claim")
      assertEquals(stale, StaleAnswers(progress = false, renew = false, defer = false))

      // The consequences, read back: the superseded job ended and left the queue under a new fence, the unfilled head has its values,
      // the head that was in order is as it was, and the newer revision's job is claimable.
      val old = imported.find(_.name == "old").getOrElse(fail("no old job"))
      assertEquals((old.state, old.error, old.fence, old.leased, old.queued),
        (chronicle.api.JobState.Failed, Some(chronicle.Jobs.supersededRevision), unrepaired.find(_.name == "old").get.fence + 1, false, false))
      assert(imported.exists(s => s.name == "unfilled" && s.waiting && s.bulk.isDefined), "the head got its missing waiting time and class")
      assertEquals((order.waitingSince, order.bulk), (orderBefore.waitingSince, orderBefore.bulk), "a value that was filled changed")
      assert(claimable(made.head), "the newer revision's job is claimable")

      // A third serving finds the queue in order and sends no block. After a later ordinary write through a serving, the head
      // is no longer the completion's, and the next serving is quiet again.
      run(reopen(w, probe(w)).use(_ => IO.unit))
      assertEquals(head(f), settled, "a quiet serving sent a block")
      run(reopen(w, probe(w)).use(ready => IO.blocking { ready.native.ingest("owner", input(raw("a later write"))); () }))
      val written = head(f)
      assert(written > settled, "the later write was committed")
      run(reopen(w, probe(w)).use(_ => IO.unit))
      assertEquals(head(f), written, "a quiet serving after a later write sent a block")
      assertEquals(rowVersions(f.db, s"seq <= $completed"), original)
      assertEquals(run(w.importer.use(_.standing(None))), TargetStanding.Complete(done))
    }}}
  }

  /** A checked start on `settings` (a unit's bounds, or the wire of a case's own), as `reopen` makes it on the world's own. */
  private def reopenOn(w: World, settings: EngineConfig, probed: Probe): Resource[IO, ClickHouseDeclaredBootstrap.Ready] =
    ClickHouseImportedFilesStart.start(settings, deployed, EmbeddingResolution.declared(deployed, Some(probed.adoption)), probed, batches, w.root, w.dir.location)
  /** A session whose first revision is claimed with a live lease and whose second revision is then its head: the claimed job is
    * superseded and in flight. Older jobs that stand before it in the queue are claimed first and stay as they are. */
  private def queueSuperseded(archive: chronicle.SessionArchive): UUID = {
    val first = input(raw(s"claimed first ${UUID.randomUUID()}"))
    val saved = archive.ingest("owner", first)
    val claimed = Iterator.continually(archive.claim(archive.knownProfiles, chronicle.ClaimScope.Owner("owner"), QueueLease)).take(8).flatten.exists(_.jobId == saved.jobId)
    assert(claimed, "the new job was not claimed")
    archive.ingest("owner", appended(first, "the newer revision"))
    saved.jobId
  }

  test("a refused start of a completed Files import repairs nothing: a busy, a wrong or a changed directory, a wrong pin and a changed completion write no job row and leave no handle; the exact directory then repairs") {
    timed("queue repair, refusals") { ClickHouseFixture { f => DiskByteFixture.unbound { dir =>
      val root = dir.reserve(archive)
      dir.adopt(root)
      val w = new World(f, dir, root)
      val done = w.complete()
      val reader = w.engine
      val probed = probe(w)

      // Another process holds the directory while a superseded claim is in flight: the busy refusal touches nothing.
      val made = run(reopen(w, probed).use(held => IO.blocking {
        val made = queueHistory(held.native, held.native)
        queueChecked(f.db, reader, made)
        val before = (image(f.db), statted(dir.path))
        intercept[ByteFailure.Busy](run(reopen(w, probed).use(delivered)))
        assertEquals((image(f.db), statted(dir.path)), before)
        assert(inFlight(reader, made.old), "a busy start ended the job")
        made
      }))

      // Released. The directory is free, and the repair is still owed: each refusal below leaves it so.
      def refusedAs(expected: String)(work: => Any): Unit = {
        val before = (image(f.db), statted(dir.path))
        assertEquals(code(work), expected)
        assertEquals((image(f.db), statted(dir.path)), before)
        assert(inFlight(reader, made.old), "a refused start ended the job")
        assertEquals((jobOf(reader, made.unfilled).job.waitingSince, jobOf(reader, made.unfilled).job.bulk), (None, None), "a refused start filled a job")
      }
      // A pin that is not the import's.
      refusedAs(declaration)(run(reopen(w, probed, selected = Some(root.copy(nonce = UUID.randomUUID()))).use(delivered)))
      // A directory without its hand-off stamp, and then another directory.
      val stamp = w.stampPath
      Files.delete(stamp)
      refusedAs(rootCode)(run(reopen(w, probed).use(delivered)))
      assert(!Files.exists(stamp), "a refused start recreated the hand-off stamp")
      w.stamp()
      DiskByteFixture.unbound { other =>
        val untouched = statted(other.path)
        refusedAs(rootCode)(run(reopen(w, probed, location = Some(other.location)).use(delivered)))
        assertEquals(statted(other.path), untouched)
      }
      // A completion whose commit token was rewritten after the probe, and restored.
      val token = commitOf(f.db, ClickHouseTransferRows.CompleteEvent)
      assertEquals(token, new String(done.head.token.toArray, UTF_8))
      def rewrite(to: String): Unit = {
        f.db.command(s"ALTER TABLE control UPDATE commit_id = '$to' WHERE kind = '${ClickHouseTransferRows.CompleteEvent}' AND key = '${ClickHouseTransferRows.Archive}' AND seq = ${done.head.generation} SETTINGS mutations_sync = 2")
        assertEquals(commitOf(f.db, ClickHouseTransferRows.CompleteEvent), to)
      }
      rewrite(UUID.randomUUID().toString)
      val rewritten = (image(f.db), statted(dir.path))
      assertEquals(code(run(reopen(w, probed).use(delivered))), evidence)
      assertEquals((image(f.db), statted(dir.path)), rewritten)
      rewrite(token)
      assertEquals(probe(w).occurrence, probed.occurrence)
      assert(inFlight(reader, made.old), "a refused start ended the job")

      // The exact directory: the genuine start repairs, and every refusal above has left the lock free for it.
      run(reopen(w, probed).use(ready => IO.blocking {
        assert(ended(reader, made.old), "the exact directory was not repaired")
        assert(jobOf(reader, made.unfilled).job.waitingSince.isDefined && jobOf(reader, made.unfilled).job.bulk.isDefined, "the head was not filled")
        assert(ready.native.claim(ready.native.knownProfiles, chronicle.ClaimScope.Owner("owner"), QueueLease).nonEmpty, "nothing is claimable")
      }))
    }}}
  }

  test("a repair beyond one unit of the engine is refused whole on the Files route: nothing repaired, nothing written, no handle, the directory as it was; the next serving repairs it") {
    timed("queue repair, a tight unit") { ClickHouseFixture { f => DiskByteFixture.unbound { dir =>
      val root = dir.reserve(archive)
      dir.adopt(root)
      val w = new World(f, dir, root)
      w.complete()
      val reader = w.engine
      def within(rows: Int): EngineConfig = w.settings.copy(units = w.settings.units.copy(rows = rows))

      // One superseded job, repaired under the production unit in ONE block, which is measured; the next is seeded in that serving.
      val first = run(reopen(w, probe(w)).use(ready => IO.blocking(queueSuperseded(ready.native))))
      assert(inFlight(reader, first))
      val atFirst = head(f)
      val (rowsOne, bytesOne, second) = run(reopen(w, probe(w)).use(ready => IO.blocking {
        val repaired = head(f)
        assertEquals(repaired - atFirst, 1L, "one repair is one block")
        assert(ended(reader, first))
        val block = f.db.rows(s"SELECT count() AS rows, sum(length(key) + length(body)) AS bytes FROM control WHERE seq = $repaired").head
        (block.whole("rows"), block.whole("bytes"), queueSuperseded(ready.native))
      }))

      // The same repair under a unit of exactly that many rows is carried to its end ...
      val atSecond = head(f)
      timed("the largest repair that fits")(run(reopenOn(w, within(rowsOne.toInt), probe(w)).use(_ => IO.blocking {
        assertEquals(head(f) - atSecond, 1L, "one repair is one block")
        assert(ended(reader, second))
      })))

      // ... and under a unit one row short it is refused whole: the same repair, and beside the superseded job a head that has lost
      // its waiting time and its class.
      val (third, bare) = run(reopen(w, probe(w)).use(ready => IO.blocking {
        val job = queueSuperseded(ready.native)
        val unfilled = ready.native.ingest("owner", input(raw("a head that loses its wait"))).jobId
        queueUnfill(ready.native, unfilled)
        job -> unfilled
      }))
      assertEquals((jobOf(reader, bare).job.waitingSince, jobOf(reader, bare).job.bulk), (None, None))
      val stored = rowVersions(f.db, "true")
      val directory = statted(dir.path)
      val refusal = timed("whole refusal beyond the unit")(Try(run(reopenOn(w, within(rowsOne.toInt - 1), probe(w)).use(delivered))))
      refusal match {
        case Failure(error) => assertEquals(chronicle.StorageFailure.classOf(error), Some(chronicle.StorageFailureClass.UnitTooLarge))
        case Success(_) => fail("a repair beyond one unit was served")
      }
      assertEquals(rowVersions(f.db, "true"), stored, "a refused repair changed the database")
      assertEquals(statted(dir.path), directory)
      assert(inFlight(reader, third), "a refused repair ended a job")
      assertEquals((jobOf(reader, bare).job.waitingSince, jobOf(reader, bare).job.bulk), (None, None), "a refused repair filled a job")

      // A later serving acts on what it finds.
      run(reopen(w, probe(w)).use(_ => IO.unit))
      assert(ended(reader, third))
      assert(jobOf(reader, bare).job.waitingSince.isDefined && jobOf(reader, bare).job.bulk.isDefined, "the later serving left the head unfilled")
      println(s"cq2 limit: a superseded job is repaired by $rowsOne rows in one block ($bytesOne bytes); one row short is refused whole")
    }}}
  }

  test("a serving whose repair reply was lost is told an unknown outcome and delivers no handle and no count; the repair is whole in the store, the directory is as it was, and the next serving finds it and writes nothing") {
    timed("queue repair, a lost reply") { ClickHouseFixture { f => DiskByteFixture.unbound { dir =>
      val root = dir.reserve(archive)
      dir.adopt(root)
      val w = new World(f, dir, root)
      w.complete()
      val reader = w.engine
      val job = run(reopen(w, probe(w)).use(ready => IO.blocking(queueSuperseded(ready.native))))
      assert(inFlight(reader, job))
      val (_, proxy) = f.proxied()
      val faulty = Engines.config(f.db, Engines.Units.copy(duration = 10.seconds)).copy(endpoint = f.db.endpoint.copy(uri = proxy.uri))
      val probed = probe(w)
      val before = head(f)
      val directory = statted(dir.path)
      val killed = new CountDownLatch(1)
      proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => { f.db.server.kill(); killed.countDown() }))
      val told = Try(run(reopenOn(w, faulty, probed).use(delivered)))
      Engines.await(killed)
      f.db.server.start()
      told match {
        case Failure(error) => assertEquals(chronicle.StorageFailure.classOf(error), Some(chronicle.StorageFailureClass.OutcomeUnknown))
        case Success(_) => fail("a repair whose answer was lost delivered a handle")
      }
      assertEquals(proxy.unused, 0)
      // The block landed whole: the job ended, and the one block is the repair's; the directory was not touched.
      assert(ended(reader, job))
      assertEquals(head(f) - before, 1L)
      assertEquals(statted(dir.path), directory)
      // The next serving reads that state: nothing to repair, no block, and nothing counted of the earlier unit.
      val settled = head(f)
      run(reopen(w, probe(w)).use(_ => IO.unit))
      assertEquals(head(f), settled, "a later serving wrote")
    }}}
  }
}

private[clickhouse] object ClickHouseImportedFilesStartCases {
  val AtTheLimit = "the largest number of retained widths"
  /** The cases of the job queue's repair at a serving: a class of their own, the suite would run about thirteen minutes otherwise. */
  val Queue: List[String] = List("a second serving of a completed Files import repairs its job queue", "a refused start of a completed Files import repairs nothing",
    "a repair beyond one unit of the engine", "a serving whose repair reply was lost")
  def ofQueue(name: String): Boolean = Queue.exists(name.startsWith)
}
final class ClickHouseImportedFilesStartTest
    extends ClickHouseImportedFilesStartCases(name => !name.startsWith(ClickHouseImportedFilesStartCases.AtTheLimit) && !ClickHouseImportedFilesStartCases.ofQueue(name))
final class ClickHouseImportedFilesStartQueueTest extends ClickHouseImportedFilesStartCases(ClickHouseImportedFilesStartCases.ofQueue)
final class ClickHouseImportedFilesStartLimitTest extends ClickHouseImportedFilesStartCases(_.startsWith(ClickHouseImportedFilesStartCases.AtTheLimit)) {
  // Measured on 15 Dec 2026: the case ran 564.5 s and 749.6 s to its end in the unit's runs (host load 40 to 60) and
  // 553.8 s on the merged tree (host load 28 to 47). The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.FiniteDuration(2250, java.util.concurrent.TimeUnit.SECONDS)
}
