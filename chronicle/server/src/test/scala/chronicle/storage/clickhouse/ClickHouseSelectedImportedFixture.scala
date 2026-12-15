package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import chronicle.{ArchiveDeclaration, Config, EmbeddingLedger, EmbeddingSpaceDescriptor, IndexProfileCatalog, PostgresLifecycle, SessionProjection,
  TransferCommandBindings, UserConfig, Fixtures as ChronicleFixtures}
import chronicle.storage.files.RootBinding
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as LogicalKind, *}
import chronicle.storage.transfer.Fixtures as SourceFixture
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseEngine, Engines, EngineConfig, RuntimeInventory as Physical}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestSource}

/** A REAL completed Store import for the selected launcher's cases: the product's default composition
  * (`ClickHouseTransfer.resource`) reserves, copies, fills, reads back independently, verifies and completes, under the
  * bounds of the transfer command (`Bounds.Production`, passed by the caller) and the authority that the configuration the
  * launcher reads declares: its bindings are `TransferCommandBindings.authority(config, adoption)`, derived from the
  * configuration FILE's resolved value, not from anything the import wrote. Named fixtures, nothing else: the source is
  * a tiny frozen memory source whose header carries those bindings, and the retirement is the fixture's (no PostgreSQL
  * source is retired). Nothing of the namespaces' serving initialization is written: the import installs no search
  * content, which is the state that the launcher's first serving binding finishes. */
private[clickhouse] object ClickHouseSelectedImportedFixture {
  /** The users of the configuration: one enabled administrator who can log in (`a`) and two that cannot. */
  def configuration(): Config = {
    val made = ChronicleFixtures.config()
    val hash = made.users.head.passwordHashFile
    made.copy(users = List("a", "reserved", "zz134").map(id => UserConfig(id, id, hash, id == "a", id == "a")))
  }

  /** `retained`: the width of an earlier space that the source's registry also holds (its tables are made by the import and
    * are not the configured declaration's), or none. */
  final class Import(val f: ClickHouseFixture, val deployed: Config, val bounds: Bounds, retained: Option[Int]) extends ClickHouseTransferFixtureData {
    val catalogue: IndexProfileCatalog = IndexProfileCatalog.current(deployed)
    val declared: ArchiveDeclaration = ArchiveDeclaration.of(deployed, catalogue)
    val manifest: EmbeddingManifest = EmbeddingManifest(EmbeddingSpaceDescriptor.from(deployed.embedding), None)
    val adopted: AdoptedManifest = AdoptedManifest(manifest, ManifestSource.Declared, SourceFixture.now)
    val trusted: TransferCommandBindings.Authority = TransferCommandBindings.authority(deployed, adopted)
    val expected = trusted.bindings

    private val owned = catalogue.preferred
    private val space: Record.Space = Record.Space(owned.embedding.id, owned.embedding.dimensions, Value.SemanticJson(owned.embedding.json))
    private val first: String = declared.users.head.id
    private val records: Vector[Record] = {
      val people = declared.users.toVector.map(u => Record.User(u.id, u.login, u.enabled, u.credential))
      val registry = Vector[Record](space,
        Record.Profile(owned.profile, space.id, owned.policy.toString, Value.SemanticJson(owned.descriptor)),
        Record.Adoption(EmbeddingLedger.namespace, 1L, manifest.id, Value.Opaque(utf8(manifest.json.noSpaces)), false, SourceFixture.now)) ++
        declared.users.map(u => Record.OwnerTarget(u.id, owned.profile, 7L))
      val earlier = retained.toVector.flatMap { width =>
        val other = IndexProfileCatalog.current(deployed.copy(embedding = deployed.embedding.copy(dimensions = width, revision = "retained earlier width"))).preferred
        val kept: Record.Space = Record.Space(other.embedding.id, other.embedding.dimensions, Value.SemanticJson(other.embedding.json))
        // Its own profile: the configured one is keyed by its name, which this space must not share.
        Vector[Record](kept, Record.Profile("retained/earlier", kept.id, "retired policy", Value.SemanticJson(other.descriptor)))
      }
      val members = declared.users.take(2).map(_.id)
      val admission = Vector(SessionProjection.headsNamespace, SessionProjection.piecesNamespace).flatMap { ns =>
        Record.AdmissionAccount(ns, first) +: members.toVector.map(user => Record.AdmissionMember(ns, user, group.toString))
      }
      people ++ Vector[Record](Record.Group(group, first, "friends")) ++ members.map(Record.Member(group, _)) ++ Vector[Record](Record.Epochs(53L, 28L)) ++ registry ++ earlier ++ admission
    }

    private final class Source(target: TargetId) extends ExportView {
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
              val page = available.slice(start, start + bounds.records)
              Page(page, Option.when(start + page.size < available.size)(at(start + page.size)))
          }
        } else {
          val last = after.map(_.position.asInstanceOf[CursorPosition.Keyset].last)
          val found = available.sortBy(key)(using keyOrder).filter(r => last.forall(k => keyOrder.lt(k, key(r))))
          val selected = found.take(bounds.records)
          Page(selected, Option.when(selected.size < found.size)(cursor(CursorPosition.Keyset(key(selected.last)))))
        }
      }
      lazy val manifest: SealedManifest = run(ExportView.scan(this, bounds))
      def reservation: Reservation = Reservation(frozen, manifest.root)
      def incoming(at: Progress): ImportUnit = at.phase match {
        case Phase.Copy(kind, after) => ImportUnit.prepare(reservation, at, run(page(kind, after)), bounds)
        case _ => fail("not copying")
      }
      def admit(importer: StoreImport): Admission = run(importer.preflight(reservation, manifest, this))
    }

    val settings: EngineConfig = EngineConfig.production(f.db.endpoint)
    val engine: ClickHouseEngine = f.engine()
    private val physical = new Physical(f.db.direct, f.db.name, Engines.Units)
    val id: TargetId = TargetId(physical.identity(), f.db.name, Backend.ClickHouse)
    private val source = new Source(id)
    def reservation: Reservation = source.reservation
    /** The same freeze as a reservation of a Files placement: a transferred directory, which is never started here. */
    def filesReservation(root: RootBinding): Reservation = {
      val placement = Placement.Files(root)
      val frozen = source.frozen
      Reservation(Frozen(frozen.request.copy(placement = placement), frozen.header.copy(placement = placement)), source.manifest.root)
    }

    def importer: Resource[IO, StoreImport] = ClickHouseTransfer.resource(settings, trusted.declaration, Placement.Store,
      expected.accountKeyIdentity, expected.adoption, expected.policy, bounds, trusted.defaultIndexing.enabled)
    def reserve(): Unit = run(importer.use(t => IO.blocking { run(t.reserve(source.admit(t))); () }))
    def verify(): Verified = run(importer.use(t => IO.blocking {
      var at = run(t.journal(source.reservation))
      while (at.phase.isInstanceOf[Phase.Copy]) at = run(t.commit(source.incoming(at))).next
      while (at.phase != Phase.Ready) at = run(t.fill(source.reservation, at, bounds)).next
      val read = run(t.exporting(bounds)(view => ReadbackWitness.scan(source.manifest, view, bounds)))
      run(t.verifyAt(source.reservation, read))
    }))
    def finish(verified: Verified): Complete = run(importer.use(t => t.complete(verified, retire(verified), None)))
    def complete(): Complete = { reserve(); finish(verify()) }
    def standing: TargetStanding = run(importer.use(_.standing(None)))
  }
}
