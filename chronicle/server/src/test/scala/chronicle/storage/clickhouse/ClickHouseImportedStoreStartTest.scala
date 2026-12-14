package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{ArchiveDeclaration, Config, EmbeddingLedger, EmbeddingResolution, EmbeddingSpaceDescriptor, IndexProfileCatalog, PostgresLifecycle,
  TransferCommandBindings, UserConfig, Fixtures as ChronicleFixtures}
import chronicle.NativeStoreSettings.Placement as StorePlacement
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as LogicalKind, *}
import chronicle.storage.transfer.Fixtures as SourceFixture
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseEngine, Engines, EngineConfig, RuntimeInventory as Physical, TestDatabase}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestSource}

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
    def importer: Resource[IO, StoreImport] = ClickHouseTransfer.resource(Engines.config(f.db, Engines.Units), trusted.declaration, Placement.Store,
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

  test("RED: the declared start delivers a handle over a completed real Store import") {
    ClickHouseFixture { f =>
      val w = new World(f)
      w.complete()
      val standing = ClickHouseDeclaredBootstrap.observe(w.settings, deployed, StorePlacement.InStore).unsafeRunSync()
      val resolution = EmbeddingResolution.declared(deployed, standing.saved)
      val security = ClickHouseDeclaredBootstrap.start(w.settings, deployed, resolution, StorePlacement.InStore)
        .use(ready => IO.blocking(ready.native.security())).unsafeRunSync()
      assertEquals(security, 53L)
    }
  }
}
