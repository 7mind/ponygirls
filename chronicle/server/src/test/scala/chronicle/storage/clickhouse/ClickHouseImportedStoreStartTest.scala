package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{AccountsConfig, ArchiveDeclaration, Config, EmbeddingLedger, EmbeddingResolution, EmbeddingSpaceDescriptor, EnrollmentConfig,
  IndexProfileCatalog, PostgresLifecycle, SignupConfig, TransferCommandBindings, UserConfig, Fixtures as ChronicleFixtures}
import chronicle.NativeStoreSettings.Placement as StorePlacement
import chronicle.storage.files.{FileLayout, RootBinding}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as LogicalKind, *}
import chronicle.storage.transfer.Fixtures as SourceFixture
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseEngine, Columns, Engines, EngineConfig, Row, RuntimeInventory as Physical, TestDatabase}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestSource}
import ponygirls.retrieval.RetrievalLayout
import ponygirls.retrieval.clickhouse.{ClickHouseManifestLedger, ClickHouseRetrieval}

/** The checked reopen of a completed Store import ([[ClickHouseImportedStoreStart]]) on an owned server. The import is
  * REAL: the product's default composition (`ClickHouseTransfer.resource`) reserves, copies, fills, reads back
  * independently, verifies and completes. Named fixtures, nothing else: the source is a tiny frozen memory source
  * (`Source`: the fixture's `FrozenMemory`, whose header carries the digests of the trusted bindings instead of constant
  * ones, so that the expected binding is the product's own and only the input is adapted), and the retirement is the
  * fixture's (`retire`: no PostgreSQL source is retired). */
final class ClickHouseImportedStoreStartTest extends ClickHouseTransferFixture {
  override val munitTimeout: scala.concurrent.duration.Duration = ClickHouseAdapter.LegBound

  // The independently resolved configuration: the fixture's, with the three users of the transfer fixtures (one enabled,
  // one administrator) and the hash file they share. The adoption is the one its declared embedding makes.
  private val deployed: Config = {
    val made = ChronicleFixtures.config()
    val hash = made.users.head.passwordHashFile
    made.copy(users = List("owner", "reserved", "zz134").map(id => UserConfig(id, id, hash, id == "owner", id == "owner")))
  }
  private val catalogue = IndexProfileCatalog.current(deployed)
  private val declared = ArchiveDeclaration.of(deployed, catalogue)
  private val manifest = EmbeddingManifest(EmbeddingSpaceDescriptor.from(deployed.embedding), None)
  private val adopted = AdoptedManifest(manifest, ManifestSource.Declared, SourceFixture.now)
  private val trusted = TransferCommandBindings.authority(deployed, adopted)
  private val expected = trusted.bindings

  private val owned = catalogue.preferred
  private val space: Record.Space = Record.Space(owned.embedding.id, owned.embedding.dimensions, Value.SemanticJson(owned.embedding.json))
  // The adoption and the registry the source's ledger and registry hold, and both admission namespaces (the default
  // composition's Search family requires one account fact for each enabled user and one member fact for each member).
  private val registry: Vector[Record] = Vector[Record](space,
    Record.Profile(owned.profile, space.id, owned.policy.toString, Value.SemanticJson(owned.descriptor)),
    Record.Adoption(EmbeddingLedger.namespace, 1L, manifest.id, Value.Opaque(utf8(manifest.json.noSpaces)), false, SourceFixture.now)) ++
    declared.users.map(u => Record.OwnerTarget(u.id, owned.profile, 7L))
  private val admission: Vector[Record] = Vector(chronicle.SessionProjection.headsNamespace, chronicle.SessionProjection.piecesNamespace).flatMap { ns =>
    Record.AdmissionAccount(ns, "owner") +: Vector("owner", "reserved").map(user => Record.AdmissionMember(ns, user, group.toString))
  }
  private val people: Vector[Record] = declared.users.toVector.map(u => Record.User(u.id, u.login, u.enabled, u.credential))
  private val records: Vector[Record] = people ++ Vector[Record](Record.Group(group, "owner", "friends"), Record.Member(group, "owner"),
    Record.Member(group, "reserved"), Record.Epochs(53L, 28L)) ++ registry ++ admission

  private final class Source(target: TargetId, records: Vector[Record]) extends ExportView {
    private val limits = batches
    val freeze = FreezeId(UUID.randomUUID())
    val frozen = Frozen(FreezeRequest(freeze, target, Placement.Store), Header(PostgresLifecycle.searchFillSchema._2,
      archive, freeze.value, SourceFixture.now, Placement.Store, expected.deployment, expected.accountKeyIdentity, expected.adoption, expected.policy))
    val witness = ExportWitness.Source(frozen)
    val issuer = UUID.randomUUID()
    def requireUnchanged: IO[Unit] = IO.unit
    def validateClosure: IO[Unit] = IO {
      val keys = records.map(key).toSet
      records.foreach { r => Manifest.links(r).foreach {
        case Link.Exact(required) if keys(required) => ()
        case _ => throw TransferFailure(Refusal.MissingLink, Some(r.kind))
      }}
    }
    def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = IO.raiseError(TransferFailure(Refusal.InvalidBytes))
    def page(kind: LogicalKind, after: Option[Cursor]): IO[Page] = IO {
      val available = records.filter(_.kind == kind)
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
    lazy val manifest: SealedManifest = run(ExportView.scan(this, limits))
    def reservation: Reservation = Reservation(frozen, manifest.root)
    def incoming(at: Progress): ImportUnit = at.phase match {
      case Phase.Copy(kind, after) => ImportUnit.prepare(reservation, at, run(page(kind, after)), limits)
      case _ => fail("not copying")
    }
    def admit(importer: StoreImport): Admission = run(importer.preflight(reservation, manifest, this))
  }

  /** One database of its own and the real import into it, by the product's default composition, in the stages of the
    * transfer command: each stage opens the importer and releases it, so that nothing of it is open between them. */
  private final class World(val f: ClickHouseFixture) {
    val settings: EngineConfig = EngineConfig.production(f.db.endpoint)
    val engine: ClickHouseEngine = f.engine()
    private val physical = new Physical(f.db.direct, f.db.name, Engines.Units)
    val id: TargetId = TargetId(physical.identity(), f.db.name, Backend.ClickHouse)
    val source = new Source(id, records)
    def importer: Resource[IO, StoreImport] = ClickHouseTransfer.resource(settings, trusted.declaration, Placement.Store,
      expected.accountKeyIdentity, expected.adoption, expected.policy, batches, trusted.defaultIndexing.enabled)
    def reserve(): Unit = run(importer.use(t => IO.blocking { run(t.reserve(source.admit(t))); () }))
    def verify(): Verified = run(importer.use(t => IO.blocking {
      var at = run(t.journal(source.reservation))
      while (at.phase.isInstanceOf[Phase.Copy]) at = run(t.commit(source.incoming(at))).next
      while (at.phase != Phase.Ready) at = run(t.fill(source.reservation, at, batches)).next
      val read = run(t.exporting(batches)(view => ReadbackWitness.scan(source.manifest, view, batches)))
      run(t.verifyAt(source.reservation, read))
    }))
    def finish(verified: Verified): Complete = run(importer.use(t => t.complete(verified, retire(verified), None)))
    def complete(): Complete = { reserve(); finish(verify()) }
  }

  private type Probe = ClickHouseImportedStoreStart.Probe
  private type Reason = ClickHouseImportedStoreStart.Reason
  private val Reason = ClickHouseImportedStoreStart.Reason

  private def probe(w: World): Probe = run(ClickHouseImportedStoreStart.probe(w.settings))
  private def reopen(w: World, probed: Probe, config: Config = deployed, bounds: Bounds = batches,
      resolution: Option[EmbeddingResolution] = None): Resource[IO, ClickHouseDeclaredBootstrap.Ready] =
    ClickHouseImportedStoreStart.start(w.settings, config, resolution.getOrElse(EmbeddingResolution.declared(config, Some(probed.adoption))), probed, bounds)
  private def refusal(reason: Reason)(work: => Any): ClickHouseImportedStoreStart.Refused = {
    val failed = intercept[ClickHouseImportedStoreStart.Refused](work)
    assertEquals(failed.reason, reason)
    failed
  }
  private def delivered(ready: ClickHouseDeclaredBootstrap.Ready): IO[Unit] = IO(fail("a handle was delivered"))

  private type Image = (Vector[(String, String)], Vector[(Long, String, String, String, Long, Long, String, String)])
  /** Every table definition and every physical row of `control`, as they are stored. */
  private def image(db: TestDatabase): Image = (
    db.rows("SELECT name, create_table_query FROM system.tables WHERE database = currentDatabase() ORDER BY name")
      .map(row => row.text("name") -> row.text("create_table_query")),
    db.rows("SELECT seq, kind, key, body, deleted, n1, commit_id, s1 FROM control ORDER BY seq, kind, key, commit_id")
      .map(row => (row.whole("seq"), row.text("kind"), row.text("key"), row.text("body"), row.whole("deleted"), row.whole("n1"), row.text("commit_id"), row.text("s1"))))
  /** `work` refuses by `reason` and the database is as it was, table by table and row by row. */
  private def unchanged(db: TestDatabase, reason: Reason)(work: => Any): Unit = {
    val before = image(db)
    refusal(reason)(work)
    assertEquals(image(db), before)
  }
  private def timed[A](what: String)(work: => A): A = {
    val started = System.nanoTime()
    def load = java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
    val before = load
    try work finally println(f"imported store: $what ${(System.nanoTime() - started) / 1e9}%.3f s; load $before%.2f -> $load%.2f")
  }
  private def servingFlag(db: TestDatabase): String = db.rows(
    s"SELECT s1 FROM control WHERE kind = '${ClickHouseTransferRows.State}' AND key = '${ClickHouseTransferRows.Archive}' AND deleted = 0 ORDER BY seq DESC LIMIT 1").head.text("s1")
  private def count(db: TestDatabase, kind: String): Long = db.rows(s"SELECT count() AS n FROM control WHERE kind = '$kind' AND deleted = 0").head.whole("n")
  private def commitOf(db: TestDatabase, kind: String): String =
    db.rows(s"SELECT commit_id FROM control WHERE kind = '$kind' AND key = '${ClickHouseTransferRows.Archive}' AND deleted = 0").head.text("commit_id")

  private val RuleKind = "retrieval.lex-rule"
  private val SourceKind = "retrieval.source"
  private def namespaceKey(namespace: String): String = java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(namespace.getBytes(UTF_8))
  private def newest(db: TestDatabase, kind: String, key: String): Option[(String, Long)] =
    db.rows(s"SELECT body, deleted FROM control WHERE kind = '$kind' AND key = '$key' ORDER BY seq DESC LIMIT 1").headOption.map(row => row.text("body") -> row.whole("deleted"))
  private def bound(w: World): Boolean = run(w.engine.read(view => ClickHouseImportedStoreEvidence.bindings(view, catalogue)))

  private def filesReservation(w: World, root: RootBinding): Reservation = {
    val placement = Placement.Files(root)
    val frozen = w.source.frozen
    Reservation(Frozen(frozen.request.copy(placement = placement), frozen.header.copy(placement = placement)), w.source.manifest.root)
  }

  test("a reserved import, a planted Serving flag and a planted Files reservation are refused by type and change nothing") {
    timed("reserved and planted standings") { ClickHouseFixture { f =>
      val w = new World(f)
      w.reserve()
      unchanged(f.db, Reason.Standing)(probe(w))
      // A Serving flag on the reservation, with no Verified or Complete event at any physical commit: planted, read back.
      run(w.engine.write(_.put(ClickHouseTransferRows.state(w.source.reservation, serving = true))))
      assertEquals(servingFlag(f.db), ClickHouseTransferRows.Serving)
      unchanged(f.db, Reason.Evidence)(probe(w))
      // A Files reservation, not serving and serving: never a Store start, and no disk is named or touched by the probe.
      val files = filesReservation(w, RootBinding(FileLayout.Version, UUID.randomUUID(), UUID.randomUUID(), 1L, 1L))
      List(false, true).foreach { serving =>
        run(w.engine.write(_.put(ClickHouseTransferRows.state(files, serving))))
        assertEquals(servingFlag(f.db) == ClickHouseTransferRows.Serving, serving)
        assertEquals(f.db.rows(s"SELECT body FROM control WHERE kind = '${ClickHouseTransferRows.State}' AND key = '${ClickHouseTransferRows.Archive}' AND deleted = 0 ORDER BY seq DESC LIMIT 1").head.text("body"),
          ClickHouseTransferRows.state(files, serving).body)
        unchanged(f.db, Reason.Placement)(probe(w))
      }
    }}
  }

  test("a verified import is refused; a completed one is probed, started, read, written, released and started again after the newer head") {
    timed("verified and complete") { ClickHouseFixture { f =>
      val w = new World(f)
      w.reserve()
      unchanged(f.db, Reason.Standing)(probe(w))
      val verified = w.verify()
      unchanged(f.db, Reason.Standing)(probe(w))
      val done = w.finish(verified)

      val probed = timed("probe")(probe(w))
      assertEquals(probed.adoption, adopted)
      val completed = head(f)
      val security = 71L
      val (user, epoch) = timed("first start")(run(reopen(w, probed).use(ready => IO.blocking {
        val read = ready.native.reading(view => Users.get(view, "owner"))
        val counter = ready.native.security()
        // One ordinary write, which an imported archive permits: the security counter, as AccessEpochs advances it.
        ready.native.writing(_.put(EpochRow.row(ChronicleKinds.SecurityKey, security)))
        assertEquals(ready.native.security(), security)
        (read, counter)
      })))
      assertEquals(epoch, 53L)
      assertEquals(user.map(u => (u.login, u.enabled, u.admin)), Some(("owner", true, true)))
      assert(head(f) > completed, "an ordinary write follows the completion")

      // The import installed no heads or pieces, so both namespaces were unbound and empty and the start accepted that.
      // The first ordinary start of a native store binds them; through the lent handle: the product's own initialization,
      // then the proof again: both bound and exact, and the collection inventory (which needs both) passes.
      assert(!bound(w), "the import left both namespaces unbound")
      run(reopen(w, probed).use(ready => IO.blocking(ready.native.writing(ready.native.searchUnits.get.initialize))))
      assert(bound(w), "the first start of the lent handle bound both namespaces")
      val census = run(new ClickHouseCollectionInventory(w.engine, w.settings, catalogue, Placement.Store).read)
      assertEquals(census.imported, Some(done.verified.reservation.id))

      // Everything is closed. The completion is the same; only today's head moved.
      val reopened = probe(w)
      assertEquals(reopened.occurrence, probed.occurrence)
      assertEquals(run(w.importer.use(_.standing(None))), TargetStanding.Complete(done))
      val newer = head(f)
      val (again, counter) = run(reopen(w, reopened).use(ready => IO.blocking {
        (ready.native.reading(view => Users.get(view, "owner")), ready.native.security())
      }))
      assertEquals((again, counter), (user, security))
      assertEquals(head(f), newer, "a start writes nothing")
      // The declared start is not the entrance of an imported archive and still refuses it.
      intercept[ClickHouseDeclaredBootstrap.Refused](run(ClickHouseDeclaredBootstrap.start(w.settings, deployed,
        EmbeddingResolution.declared(deployed, None), StorePlacement.InStore).use(_ => IO.unit)))
    }}
  }

  test("changed trusted inputs, a rewritten token, a changed adoption and file residue after a real completion refuse by type and change nothing") {
    timed("real completion and refusals") { ClickHouseFixture { f =>
      val w = new World(f)
      val done = w.complete()
      val probed = probe(w)
      def starting(config: Config = deployed, bounds: Bounds = batches, stale: Probe = probed)(reason: Reason): Unit =
        unchanged(f.db, reason)(run(reopen(w, stale, config, bounds).use(delivered)))

      // Trusted inputs, each different from what the import was made under. None is read from the stored rows.
      val key = Files.createTempDirectory("chronicle-imported-key-").resolve("key")
      try {
        Files.writeString(key, "A" * 43)
        starting(deployed.copy(indexingPolicy = deployed.indexingPolicy.copy(defaultEnabled = !deployed.indexingPolicy.defaultEnabled)))(Reason.Declaration)
        starting(deployed.copy(users = deployed.users.map(u => if (u.id == "zz134") u.copy(enabled = true) else u)))(Reason.Declaration)
        starting(deployed.copy(accounts = Some(AccountsConfig(true, Some(key.toString), SignupConfig(true, false, AccountsConfig.defaultMaxUsers),
          EnrollmentConfig(false, AccountsConfig.defaultEnrollmentTtlSeconds), None, Nil))))(Reason.Declaration)
        starting(deployed.copy(embedding = deployed.embedding.copy(revision = "another revision")))(Reason.Declaration)
      } finally { Files.deleteIfExists(key); Files.delete(key.getParent) }
      starting(bounds = Bounds.Production)(Reason.Declaration)
      unchanged(f.db, Reason.Declaration)(run(reopen(w, probed, resolution = Some(EmbeddingResolution.declared(deployed, None))).use(delivered)))

      // Bindings, per namespace. Both are unbound and empty after the import, and that was accepted (the cases above reached
      // the importer's standing through it). One bound by the product's own operation (`migrate` of the heads index) and
      // the other not: accepted. A rule row with another digest: refused. An unbound namespace that holds one Manifest row: refused.
      val pieces = chronicle.SessionProjection.piecesNamespace
      val headsIndex = new ClickHouseRetrieval(chronicle.SessionProjection.headsNamespace, None, chronicle.SearchPolicy.candidatesPerLeg, None, RetrievalLayout.Manifest)
      run(w.engine.write(view => headsIndex.migrate(view, None)))
      assertEquals(count(f.db, RuleKind), 1L)
      assert(!bound(w))
      run(reopen(w, probed).use(ready => IO.blocking(ready.native.security())))
      val rule = Row(RuleKind, namespaceKey(pieces), "another digest", Columns.empty.copy(n1 = ClickHouseRetrieval.Layout.toLong))
      run(w.engine.write(_.put(rule)))
      assertEquals(newest(f.db, RuleKind, namespaceKey(pieces)).map(_._1), Some("another digest"))
      starting()(Reason.Registry)
      run(w.engine.write(_.delete(RuleKind, namespaceKey(pieces))))
      assertEquals(newest(f.db, RuleKind, namespaceKey(pieces)).map(_._2), Some(1L))
      val planted = Row(SourceKind, namespaceKey(pieces) + "/planted", "", Columns.empty)
      run(w.engine.write(_.put(planted)))
      assertEquals(newest(f.db, SourceKind, planted.key).map(_._2), Some(0L))
      starting()(Reason.Registry)
      run(w.engine.write(_.delete(SourceKind, planted.key)))
      assertEquals(newest(f.db, SourceKind, planted.key).map(_._2), Some(1L))
      run(reopen(w, probed).use(ready => IO.blocking(ready.native.security())))

      // The completion event's commit token rewritten alone, read back, and restored. The serving reservation's commit
      // is the block that Complete wrote: the two disagree, and neither the probe nor a start with the old probe agrees.
      val token = commitOf(f.db, ClickHouseTransferRows.CompleteEvent)
      assertEquals(token, new String(done.head.token.toArray, UTF_8))
      def rewrite(to: String): Unit = {
        f.db.command(s"ALTER TABLE control UPDATE commit_id = '$to' WHERE kind = '${ClickHouseTransferRows.CompleteEvent}' AND key = '${ClickHouseTransferRows.Archive}' AND seq = ${done.head.generation} SETTINGS mutations_sync = 2")
        assertEquals(commitOf(f.db, ClickHouseTransferRows.CompleteEvent), to)
      }
      rewrite(UUID.randomUUID().toString)
      unchanged(f.db, Reason.Evidence)(probe(w))
      starting()(Reason.Evidence)
      rewrite(token)
      assertEquals(probe(w).occurrence, probed.occurrence)

      // A later adoption in the ledger: the old probe is another occurrence, the new probe's adoption is not the declared one.
      val other = manifest.copy(space = manifest.space.copy(revision = "planted"))
      run(w.engine.write(view => new ClickHouseManifestLedger(EmbeddingLedger.namespace).on(view).adopt(other, ManifestSource.Declared, SourceFixture.now)))
      assertEquals(count(f.db, ClickHouseManifestLedger.Kind), 2L)
      starting()(Reason.Moved)
      val changed = probe(w)
      assertEquals(changed.adoption.manifest, other)
      unchanged(f.db, Reason.Declaration)(run(reopen(w, changed).use(delivered)))

      // A file root: a Store import has none, and a Files placement is never started here.
      run(w.engine.write(_.put(ClickHouseFileRows.rootRow(ClickHouseFileRows.Root(
        RootBinding(FileLayout.Version, UUID.randomUUID(), UUID.randomUUID(), 1L, 1L), ready = true)))))
      assertEquals(count(f.db, ChronicleKinds.FileRoot.name), 1L)
      unchanged(f.db, Reason.Placement)(probe(w))
      starting()(Reason.Placement)
    }}
  }

  test("a completed import one layout below the current layout is started, and a layout outside the range is refused by type and changes nothing") {
    timed("source layouts below the current one") { ClickHouseFixture { f =>
      val w = new World(f)
      val done = w.complete()
      val probed = probe(w)
      // The layout the header carries, as the product's reader returns it from the stored rows.
      val stored = probed.occurrence.facts.reservation.frozen.header.sourceLayout
      assertEquals(stored, done.verified.reservation.frozen.header.sourceLayout)
      def start(released: Int, current: Int): Resource[IO, ClickHouseDeclaredBootstrap.Ready] = ClickHouseImportedStoreStart.started(w.settings, deployed,
        EmbeddingResolution.declared(deployed, Some(probed.adoption)), probed, batches, released, current)
      run(start(stored, stored + 1).use(ready => IO.blocking(ready.native.security())))
      unchanged(f.db, Reason.Declaration)(run(start(stored + 1, stored + 2).use(delivered)))
      unchanged(f.db, Reason.Declaration)(run(start(stored - 2, stored - 1).use(delivered)))
    }}
  }
}
