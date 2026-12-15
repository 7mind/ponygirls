package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{ArchiveDeclaration, Config, DomainError, EmbeddingLedger, EmbeddingResolution, EmbeddingSpaceDescriptor, EpochWriter, IndexProfileCatalog,
  MessageChain, PostgresLifecycle, ResumableSha256, TransferCommandBindings, Uploads, UserConfig, Fixtures as ChronicleFixtures, Wire as ChronicleWire}
import chronicle.api.{IngestReceipt, SourceFormat, SourceIdentity}
import chronicle.PostgresFrozenTransferArchiveFiles.RootBytes
import chronicle.PostgresTransferPreparation.RootBorrow
import chronicle.TransferCommandBindings.RootLoan
import chronicle.storage.files.{BoundedBlocks, CandidatePage, DiskByteFixture, DiskImmutableBytes, FileLayout, ImmutableBytes, ObjectId, OwnerIdentity,
  OwnerScope, Prepared, RootBinding, Shard, WriterGeneration, WriterToken}
import chronicle.storage.files.{Cursor as DiskCursor}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as LogicalKind, *}
import chronicle.storage.transfer.Fixtures as SourceFixture
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, LinkOption, Path}
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.clickhouse.{ClickHouseEngine, EngineConfig, Engines, RuntimeInventory as Physical, TestDatabase}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestSource}
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The cleanup that a completed Files import's own service work finishes on the directory it inherited
  * ([[ClickHouseImportedFilesStart]]): the purge of a source whose files the import named, and the sweep of an upload
  * attempt that ended with a private part. The import is the real one: the importer of the Files placement reserves,
  * copies, fills, reads back through the lent directory, verifies on its inventory, hands the directory off and completes,
  * over a frozen source that holds sessions whose bytes were put into the directory beforehand (what a PostgreSQL archive's
  * upload directory is to a transfer). Those sessions are read through the entrance's own probe and start before anything
  * is purged.
  *
  * The directory is compared through an independent recursive listing that follows no link and opens no empty file (the
  * locks): name, type, device and inode, link count, length and digest. The names a call is expected to remove are
  * captured from the database BEFORE it, and the listing after equals the listing before minus exactly those names. */
final class ClickHouseImportedFilesMaintenanceTest extends ClickHouseTransferFixture {
  import ImportedFilesObservations.*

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
  private val chosen = catalogue.preferred
  private val space: Record.Space = Record.Space(chosen.embedding.id, chosen.embedding.dimensions, Value.SemanticJson(chosen.embedding.json))
  private val registry: Vector[Record] = Vector[Record](space,
    Record.Profile(chosen.profile, space.id, chosen.policy.toString, Value.SemanticJson(chosen.descriptor)),
    Record.Adoption(EmbeddingLedger.namespace, 1L, manifest.id, Value.Opaque(utf8(manifest.json.noSpaces)), false, SourceFixture.now)) ++
    declared.users.map(u => Record.OwnerTarget(u.id, chosen.profile, 7L))
  private val admission: Vector[Record] = Vector(chronicle.SessionProjection.headsNamespace, chronicle.SessionProjection.piecesNamespace).flatMap { ns =>
    Record.AdmissionAccount(ns, "owner") +: Vector("owner", "reserved").map(user => Record.AdmissionMember(ns, user, group.toString))
  }
  private val people: Vector[Record] = declared.users.toVector.map(u => Record.User(u.id, u.login, u.enabled, u.credential))
  private val base: Vector[Record] = people ++ Vector[Record](Record.Group(group, "owner", "friends"), Record.Member(group, "owner"),
    Record.Member(group, "reserved"), Record.Epochs(53L, 28L)) ++ registry ++ admission

  private val owner = "owner"
  private val path = "raw.jsonl"
  private def timed[A](what: String)(work: => A): A = {
    val started = System.nanoTime()
    def load = java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
    val before = load
    try work finally println(f"imported files maintenance: $what ${(System.nanoTime() - started) / 1e9}%.3f s; load $before%.2f -> $load%.2f")
  }

  // ---- what a case reads of the directory, independently of the product ----

  private type Listing = Map[String, (String, Long, Long, Long, Long, String)]
  /** Every entry under `dir`, without following a link: name, type, device and inode, and of a regular file its link count,
    * length and digest. A regular file of no bytes (a lock, possibly live) is statted and never opened. */
  private def exact(dir: Path): Listing = Using.resource(Files.walk(dir)) { walk =>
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
  private def names(dir: Path, ids: Iterable[ObjectId]): Set[String] = ids.map(id => dir.relativize(DiskByteFixture.finalPath(dir, id)).toString).toSet

  // ---- the frozen source and the lender of the directory (as the Files start's own test makes them) ----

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

  // ---- the sessions that the directory already holds when the import begins ----

  /** One session of `owner` whose revisions are the cumulative contents of `parts`: its objects are in the directory, and its
    * archive records, as a frozen source exports them, name them by extents. */
  private final case class Inherited(session: UUID, records: Vector[Record], extents: Vector[Record.FileExtent], revisions: Vector[String])
  private def ref(b: Bytes): ValueRef = ValueRef(b.size.toLong, Digest.hash(b))

  private def inherit(disk: DiskImmutableBytes, root: RootBinding, parts: Vector[Bytes], shardAt: Int => Shard): Inherited = {
    val epoch = UUID.randomUUID()
    val file = FileId(ArchiveOrigin.Epoch(epoch), 0)
    var at = 0L
    val extents = parts.zipWithIndex.map { (part, i) =>
      val writer = UUID.randomUUID()
      val token = WriterToken(OwnerIdentity(epoch, OwnerScope.Writer, writer), WriterGeneration(writer), shardAt(i))
      val prepared = disk.withStaging(token)(disk.put(token, BoundedBlocks(part.size.toLong, None, Iterator(part.toArray))))
      val extent = new Record.FileExtent(file, at, prepared.id, 0L, prepared.length, Digest.hash(part), root)
      at += prepared.length
      extent
    }
    val session = UUID.randomUUID()
    val identity = SourceIdentity(UUID.randomUUID().toString, "native", SourceFormat.Pi, "session", None)
    val request = ChronicleFixtures.snapshot().copy(source = identity, messages = Nil, files = Nil)
    val source = new Record.Source(session, owner, Uploads.sourceKey(identity), parts.size, None, false)
    var raw = Vector.empty[Byte]
    var parsed = 0
    val keyed = Vector.newBuilder[Record]
    val revisionFiles = Vector.newBuilder[Record]
    val receipts = Vector.newBuilder[Record]
    val rows = parts.zipWithIndex.map { (part, i) =>
      raw ++= part
      val json = io.circe.parser.parse(new String(part.toArray, UTF_8)).toOption.get
      json.hcursor.get[String]("id").toOption.foreach(value => keyed += Record.RecordKey(file.origin, parsed, Digest.hash(utf8(value))))
      parsed += 1
      val chain = MessageChain.extend(MessageChain.initial, Nil)
      val prefix = Prefix(0, parsed, raw.size.toLong, 0L, 0L, ResumableSha256().update(raw.toArray).state.toVector, Digest(chain.toVector), None)
      val revision = RevisionId(session, i + 1)
      revisionFiles += Record.RevisionFile(revision, 0, file, path, ref(raw))
      val ask = request.copy(requestId = UUID.randomUUID(), expectedRevision = i).copy(digest = Digest.hash(raw).hex, messages = Nil)
      receipts += Record.IngestReceipt(owner, source.sourceKey, ask.requestId, Digest.hash(utf8(ask.requestId.toString)).hex,
        Value.SemanticJson(ChronicleWire.encode(IngestReceipt.codecJson, IngestReceipt(ask.requestId, session, i + 1, UUID.randomUUID()))))
      new Record.Revision(revision, UUID.randomUUID(), file.origin, Some(ask.digest),
        Value.SemanticJson(ChronicleWire.parse(EpochWriter.envelope(ask))), Some(prefix), 0, 1)
    }
    val origin = Record.Origin(file.origin, session, Some(path), rows.last.messages, parsed)
    val records = Vector[Record](source, origin, Record.File(file, ref(raw))) ++ rows ++ revisionFiles.result() ++ keyed.result() ++ receipts.result()
    val contents = parts.scanLeft(Vector.empty[Byte])(_ ++ _).drop(1).map(bytes => new String(bytes.toArray, UTF_8))
    Inherited(session, records, extents, contents)
  }

  /** One database and one directory of their own, and the real import into them by the importer of the Files placement. */
  private final class World(val f: ClickHouseFixture, val dir: DiskByteFixture.Root, val root: RootBinding, val inherited: Vector[Inherited]) {
    val trusted: TransferCommandBindings.Authority = TransferCommandBindings.authority(deployed, adopted, Placement.Files(root))
    val expected = trusted.bindings
    val settings: EngineConfig = EngineConfig.production(f.db.endpoint)
    val engine: ClickHouseEngine = f.engine()
    private val physical = new Physical(f.db.direct, f.db.name, Engines.Units)
    val id: TargetId = TargetId(physical.identity(), f.db.name, Backend.ClickHouse)
    val source = new Source(id, root, trusted, base ++ inherited.flatMap(i => i.records ++ i.extents))
    val loan = new Loan(dir, root, source)
    def importer: Resource[IO, StoreImport] = ClickHouseTransfer.filesResource(settings, trusted.declaration, root, expected.accountKeyIdentity,
      expected.adoption, expected.policy, batches, trusted.defaultIndexing.enabled, loan)
    private var retirement: Option[Retirement] = None
    def stamp(): Unit = dir.publishHandoff(root, chronicle.storage.files.Sha256(RootAuthority.handoffDigest(root, retirement.getOrElse(fail("not retired"))).hex))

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

  /** The directory with its inherited sessions (each `parts` is one session, a revision for each part, an object for each
    * part), and the completed import of them. */
  private def imported(f: ClickHouseFixture, dir: DiskByteFixture.Root, sessions: Vector[Vector[String]]): World = {
    val root = dir.reserve(archive)
    dir.adopt(root)
    val held = Using.resource(dir.open(root)) { disk =>
      sessions.zipWithIndex.map { (texts, n) =>
        inherit(disk, root, texts.map(text => utf8("{\"id\":\"" + text + "\"}\n")), i => Shard(16 * (n + 1) + i))
      }
    }
    val w = new World(f, dir, root, held)
    w.complete()
    w
  }

  private type Probe = ClickHouseImportedFilesStart.Probe
  private def probe(w: World): Probe = run(ClickHouseImportedFilesStart.probe(w.settings))
  private def serving(w: World): Resource[IO, ClickHouseDeclaredBootstrap.Ready] = {
    val probed = probe(w)
    ClickHouseImportedFilesStart.start(w.settings, deployed, EmbeddingResolution.declared(deployed, Some(probed.adoption)), probed, batches, w.root, w.dir.location)
  }

  // ---- what a case reads of the storage ----

  private def entries(storage: ClickHouseStorage): Vector[ClickHouseFileRows.Entry] = storage.reading { view =>
    val binding = storage.filePlacement.get.binding
    view.range(ChronicleKinds.FileObject.page()(None, 1000)).map(ClickHouseFileRows.entry(binding, _))
  }
  private def ownedBy(storage: ClickHouseStorage, source: UUID): Vector[ObjectId] = storage.reading { view =>
    view.range(ChronicleKinds.FileOwned.page(source)(None, 1000)).map(ClickHouseFileRows.ownedId(source, _))
  }
  private def queue(storage: ClickHouseStorage): Vector[UUID] = storage.reading { view =>
    view.range(ChronicleKinds.PurgeQ.page()(None, 1000)).map(row => Stored.id(ChronicleKinds.PurgeQ, row.key))
  }
  private def raw(storage: ClickHouseStorage, session: UUID, revision: Int): String =
    storage.rawStore(64).raw(owner, session, Some(revision)).files.map(_.content).mkString

  /** The import named exactly the inherited objects, to their sources, and the very sessions that were read from the
    * directory read back through the store, revision by revision. */
  private def confirmed(w: World, storage: ClickHouseStorage): Unit = {
    val named = entries(storage)
    assertEquals(named.map(_.id).toSet, w.inherited.flatMap(_.extents.map(_.objectId)).toSet)
    assert(named.forall(_.disposition == ClickHouseFileRows.Disposition.Named), "every inherited object is named by the import")
    w.inherited.foreach { held =>
      assertEquals(ownedBy(storage, held.session).toSet, held.extents.map(_.objectId).toSet)
      assertEquals(named.filter(e => held.extents.exists(_.objectId == e.id)).flatMap(_.owner.map(_.source)).toSet, Set(held.session))
      held.revisions.zipWithIndex.foreach((content, n) => assertEquals(raw(storage, held.session, n + 1), content))
    }
  }

  test("the purge of a session whose files the import inherited finishes: the queue drains and exactly the files that its postings name leave the directory") {
    timed("purge of inherited sessions") { ClickHouseFixture { f => DiskByteFixture.unbound { dir =>
      val w = imported(f, dir, Vector(Vector("alpha one", "alpha two"), Vector("beta one", "beta two")))
      run(serving(w).use(ready => IO.blocking {
        val storage = ready.native
        confirmed(w, storage)
        val sources = w.inherited.map(_.session)
        sources.foreach(source => assert(storage.mutations.mutate(owner)(_.purge(source))))
        assertEquals(queue(storage).toSet, sources.toSet)
        // Captured before the call, from the postings; never from the difference of the listings.
        val expected = names(dir.path, sources.flatMap(ownedBy(storage, _)))
        assertEquals(expected, names(dir.path, w.inherited.flatMap(_.extents.map(_.objectId))))
        val before = exact(dir.path)
        assert(expected.forall(before.contains), "every predicted file is in the directory")
        run(storage.maintenance.deletePurged)
        run(storage.maintenance.sweepUploads)
        assertEquals(queue(storage), Vector.empty[UUID])
        assertEquals(exact(dir.path), before -- expected)
      }))
    }}}
  }
}
