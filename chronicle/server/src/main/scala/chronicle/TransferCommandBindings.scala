package chronicle

import cats.effect.{IO, Resource}
import chronicle.storage.clickhouse.{ClickHouseCommandEndpoint, ClickHouseTransfer}
import chronicle.storage.mongodb.MongoCommandEndpoint
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import java.nio.file.{Files, LinkOption, Path, SecureDirectoryStream}
import java.nio.file.attribute.BasicFileAttributeView
import java.sql.Connection
import java.util.UUID
import ponygirls.auth.TotpVault
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestSource}
import ponygirls.runtime.DatabaseWait
import scala.jdk.CollectionConverters.*
import scala.util.Using
import scala.util.control.NonFatal

/** Checked observations only. This resource cannot freeze, reserve, run a transfer, or start a service. */
private[chronicle] object TransferCommandBindings {
  import TransferCommandConfig.{Invalid, Mode, Spec, Target}

  final case class IndexingDefault(enabled: Boolean)
  final class Authority private[TransferCommandBindings] (val declaration: ArchiveDeclaration, val keyId: Option[String],
    val defaultIndexing: IndexingDefault, val adoption: AdoptedManifest) {
    def bindings: PostgresTransferFence.Bindings = PostgresTransferFence.Bindings(Placement.Store,
      ClickHouseTransfer.deploymentWitness(declaration), Digest.hash(canonicalJson(keyId.fold(Json.Null)(Json.fromString))),
      Digest.hash(canonicalJson(Json.arr(Json.fromString("chronicle-transfer-adoption-v1"), adoption.manifest.json,
        Json.fromString(adoption.source.toString), Json.fromString(adoption.adoptedAt.toString)))), policy(defaultIndexing, declaration.profiles))
  }
  final class NativeRequest(val authority: Authority, val archive: UUID, val freeze: FreezeId,
    val frozen: Option[Frozen], val bounds: Bounds)
  final class ObservedTarget(val identity: TargetId, val standing: TargetStanding)

  final class Source private[TransferCommandBindings] (val archive: UUID, val observed: SourceStanding,
    val authority: Authority, private val fence: PostgresTransferFence, private[TransferCommandBindings] val recheckActiveRun: IO[Unit]) {
    /** D must call this after the freeze and before trusting observations used to open the resources. The
      * comparison and the reads are under the fence's checked frozen read, not under a pre-freeze snapshot. */
    def recheckFrozen(frozen: Frozen, request: FreezeRequest): IO[Unit] = IO {
      check(frozen.request == request, Refusal.WrongReservation)
      requireHeader(frozen.header, archive, request.id, authority.bindings)
    } *> sanitized(fence.readFrozen(frozen) { session =>
      isolate(session.connection, session.schema)
      verifyStored(session.connection, session.table, authority)
    })

    private[chronicle] def reader(scratch: Path, bounds: Bounds, request: FreezeRequest): StoreExport = {
      val source = new PostgresTransferExport(fence, scratch, authority.declaration.profiles,
        authority.defaultIndexing.enabled, bounds, bounds, None)
      new StoreExport {
        def exporting[A](requested: Bounds)(work: ExportView => IO[A]): IO[A] = source.exporting(requested) { view =>
          IO {
            view.witness match {
              case ExportWitness.Source(frozen) =>
                check(frozen.request == request, Refusal.WrongReservation)
                requireHeader(frozen.header, archive, request.id, authority.bindings)
              case _ => throw TransferFailure(Refusal.SourceChanged)
            }
          }.flatMap(_ => work(view))
        }
      }
    }
  }
  final class Opened private[TransferCommandBindings] (val source: Source, val target: ObservedTarget,
    val request: FreezeRequest, val scratch: Path, val mode: Mode, val sourceReader: StoreExport) {
    def recheckFrozen(frozen: Frozen): IO[Unit] = source.recheckFrozen(frozen, request)
  }

  private val LayoutStates = Set("42P01", "42703", "42804", "3F000")
  private val Layout = PostgresLifecycle.searchFillSchema._2
  private def check(ok: Boolean, code: Refusal): Unit = if (!ok) throw TransferFailure(code)
  private[chronicle] def sanitized[A](io: IO[A]): IO[A] = io.adaptError {
    case e: Invalid => e
    case e: TransferFailure => TransferFailure(e.code, e.kind, e.range)
    case e: StorageFailure if e.state.exists(LayoutStates) => TransferFailure(Refusal.SourceLayout)
    case e: java.sql.SQLException if LayoutStates(e.getSQLState) => TransferFailure(Refusal.SourceLayout)
    case e: StorageFailure if e.state.exists(Set("55P03", "57014", "40P01")) => TransferFailure(Refusal.SourceBusy)
    case NonFatal(_) => TransferFailure(Refusal.Interrupted)
  }

  // The SQL exporter reads owner admission using this default; profile selection and descriptors give the
  // same rows their meaning. Serving deadlines, transports and preference-edit permissions do not interpret rows.
  private[chronicle] def policy(default: IndexingDefault, catalog: IndexProfileCatalog): Digest = {
    val profiles = catalog.profiles.sortBy(_.profile).map { profile =>
      Json.arr(Json.fromString(profile.profile), Json.fromString(profile.policy.toString), profile.embedding.json, profile.descriptor)
    }
    Digest.hash(canonicalJson(Json.arr(Json.fromString("chronicle-transfer-policy-v1"), Json.fromBoolean(default.enabled),
      Json.fromString(catalog.preferred.profile), Json.arr(profiles*))))
  }

  private def configured[A](member: String)(read: => A): A = try read catch {
    case NonFatal(_) => throw Invalid(member)
  }
  private[chronicle] def authority(config: Config, adopted: AdoptedManifest): Authority = {
    val read = ArchiveDeclaration.of(config, IndexProfileCatalog.current(config))
    val snapshot = new ArchiveDeclaration {
      val profiles = read.profiles
      val users = configured("users.passwordHashFile")(read.users)
      val tokens = configured("staticTokens.tokenFile")(read.tokens)
      val accountsEnabled = read.accountsEnabled
    }
    val key = config.accounts.filter(_.enabled).map(a => configured("accounts.keyFile") {
      TotpVault.load(Path.of(a.keyFile.get), AccountsConfig.service).keyId
    })
    new Authority(snapshot, key, IndexingDefault(config.indexingPolicy.defaultEnabled), adopted)
  }

  private def requireHeader(header: Header, archive: UUID, id: FreezeId, expected: PostgresTransferFence.Bindings): Unit = {
    check(header.sourceLayout == Layout, Refusal.SourceLayout)
    check(header.archive == archive && header.freeze == id.value, Refusal.SourceChanged)
    check(header.placement == Placement.Store, Refusal.Placement)
    check(header.accountKeyIdentity == expected.accountKeyIdentity, Refusal.AccountKey)
    check(header.deployment == expected.deployment && header.adoption == expected.adoption && header.policy == expected.policy, Refusal.Deployment)
  }

  def observedTarget(request: NativeRequest, observed: TargetId, backend: Backend, database: String, standing: TargetStanding): ObservedTarget = {
    check(observed.backend == backend && observed.database == database && request.frozen.forall(_.request.successor == observed), Refusal.TargetChanged)
    def reservation(r: Reservation): Unit = {
      check(r.target == observed && r.id == request.freeze && request.frozen.forall(_ == r.frozen), Refusal.WrongReservation)
      requireHeader(r.frozen.header, request.archive, request.freeze, request.authority.bindings)
    }
    standing match {
      case TargetStanding.Empty(inventory) => check(inventory.head.target == observed, Refusal.TargetChanged); inventory.requireEmpty()
      case TargetStanding.Occupied => throw TransferFailure(Refusal.TargetOccupied)
      case TargetStanding.Reserved(r, _) => reservation(r)
      case TargetStanding.Disabled(w) => check(w.target == observed && w.id == request.freeze, Refusal.WrongReservation)
      case TargetStanding.Verified(w) => reservation(w.reservation)
      case TargetStanding.Complete(w) => reservation(w.retirement.reservation); check(w.head.target == observed, Refusal.TargetChanged)
    }
    new ObservedTarget(observed, standing)
  }

  def resource(spec: Spec): Resource[IO, Opened] = (for {
    scratch <- Resource.eval(IO.blocking(checkedScratch(spec.scratch)))
    from <- source(spec)
    frozen = frozenOf(from.observed)
    native = new NativeRequest(from.authority, from.archive, spec.invocation.id, frozen, Bounds.Production)
    to <- spec.target match {
      case Target.Mongo(endpoint, wait) => MongoCommandEndpoint.inspect(endpoint, wait, native)
      case Target.ClickHouse(endpoint, wait) => ClickHouseCommandEndpoint.inspect(
        new ClickHouseCommandEndpoint.Request(endpoint, wait, native, from.authority.defaultIndexing))
    }
    _ <- Resource.eval(IO(checkPair(spec.invocation.mode, from.observed, to.standing)))
    _ <- Resource.eval(IO.whenA(spec.invocation.mode == Mode.Run)(from.recheckActiveRun))
    request = FreezeRequest(spec.invocation.id, to.identity, Placement.Store)
  } yield new Opened(from, to, request, scratch, spec.invocation.mode, from.reader(scratch, native.bounds, request)))
    .handleErrorWith(error => Resource.eval(sanitized(IO.raiseError[Opened](error))))

  private def checkPair(mode: Mode, source: SourceStanding, target: TargetStanding): Unit = (mode, source, target) match {
    case (Mode.Run, _: SourceStanding.Active, _: TargetStanding.Empty) => ()
    case (Mode.Resume, _: SourceStanding.Frozen, _: TargetStanding.Empty | _: TargetStanding.Reserved | _: TargetStanding.Verified) => ()
    case (Mode.Cancel, _: SourceStanding.Frozen, _: TargetStanding.Empty | _: TargetStanding.Reserved | _: TargetStanding.Verified) => ()
    case (Mode.Cancel, _: SourceStanding.Cancelling, _: TargetStanding.Empty | _: TargetStanding.Reserved | _: TargetStanding.Verified | _: TargetStanding.Disabled) => ()
    case (Mode.Resume, SourceStanding.Retired(r), TargetStanding.Verified(v)) if r.verified == v => ()
    case (Mode.Resume, SourceStanding.Retired(r), TargetStanding.Complete(c)) if c.retirement == r && c.verified == r.verified => ()
    case (_, _: SourceStanding.Retired, _) => throw TransferFailure(Refusal.WrongRetirement)
    case _ => throw TransferFailure(Refusal.WrongReservation)
  }

  private def frozenOf(standing: SourceStanding): Option[Frozen] = standing match {
    case _: SourceStanding.Active => None
    case SourceStanding.Frozen(frozen) => Some(frozen)
    case SourceStanding.Cancelling(cancelling) => Some(cancelling.frozen)
    case SourceStanding.Retired(retired) => Some(retired.reservation.frozen)
  }

  private[chronicle] def source(spec: Spec): Resource[IO, Source] = (for {
    saved <- Resource.eval(sanitized(bootstrap(spec)))
    config <- Resource.eval(IO {
      val manifest = spec.source.embedding match {
        case EmbeddingBlock.Declared(embedding) =>
          val declared = EmbeddingManifest(EmbeddingSpaceDescriptor.from(embedding), None)
          check(declared.id == saved.manifest.id, Refusal.Deployment)
          declared
        case _: EmbeddingBlock.Reported =>
          check(saved.source == ManifestSource.Reported, Refusal.Deployment)
          saved.manifest
      }
      configured("embedding")(spec.source.resolved(manifest))
    })
    trusted <- Resource.eval(IO.blocking(authority(config, saved)))
    db <- Resource.fromAutoCloseable(IO.blocking(new Database(config, trusted.declaration.profiles)))
    fence = new PostgresTransferFence(db, trusted.bindings)
    standing <- Resource.eval(sanitized(fence.standing))
    _ <- Resource.eval(sanitized(IO.blocking(db.transaction { c =>
      val table = checkedSession(c, spec.sourceArchive)
      standing match {
        case _: SourceStanding.Active => checkActiveHistory(c, table, spec.invocation)
        case _ => ()
      }
      verifyStored(c, table, trusted)
    })))
    _ <- Resource.eval(sanitized(fence.standing.flatMap(s => IO(check(s == standing, Refusal.SourceChanged)))))
    _ <- Resource.eval(IO {
      val frozen = frozenOf(standing)
      frozen.foreach { f =>
        requireHeader(f.header, spec.sourceArchive, spec.invocation.id, trusted.bindings)
        val backend = spec.target match {
          case Target.Mongo(endpoint, _) => Backend.MongoDB -> endpoint.database
          case Target.ClickHouse(endpoint, _) => Backend.ClickHouse -> endpoint.database
        }
        check((f.request.successor.backend, f.request.successor.database) == backend, Refusal.TargetChanged)
      }
      spec.invocation.mode match {
        case Mode.Run => check(standing == SourceStanding.Active(spec.sourceArchive), Refusal.SourceChanged)
        case Mode.Resume => check(frozen.nonEmpty, Refusal.SourceChanged)
        case Mode.Cancel => check(!standing.isInstanceOf[SourceStanding.Retired], Refusal.WrongRetirement)
      }
    })
    recheck = sanitized(IO.blocking(db.transaction { c =>
      checkActiveHistory(c, checkedSession(c, spec.sourceArchive), spec.invocation)
    }))
    from = new Source(spec.sourceArchive, standing, trusted, fence, recheck)
    _ <- Resource.eval(standing match {
      case SourceStanding.Frozen(f) => from.recheckFrozen(f, f.request)
      case _ => IO.unit
    })
  } yield from)

  private def bootstrap(spec: Spec): IO[AdoptedManifest] = Resource.fromAutoCloseable(IO.interruptibleMany(
    DatabaseWait.connection(spec.source.jdbcConfig, spec.source.databaseStartWait, _ => ()))).use { c => IO.blocking {
    DatabaseWait.reset(c, spec.source.databaseLimits)
    c.setAutoCommit(false)
    checkedSession(c, spec.sourceArchive)
    val adoption = saved(c)
    c.commit()
    adoption
  } }

  private def saved(c: Connection): AdoptedManifest = try EmbeddingLedger.saved(c).getOrElse(throw TransferFailure(Refusal.Deployment)) catch {
    case _: DomainError | _: IllegalStateException => throw TransferFailure(Refusal.Deployment)
  }

  // No serving entrance or layout repair. Never resolve a table through a trailing schema on the search path.
  private def checkedSession(c: Connection, archive: UUID): String => String = {
    Sql.exec(c, "SET TRANSACTION ISOLATION LEVEL READ COMMITTED, READ ONLY")
    Sql.exec(c, PostgresTransferFence.StartLock)
    val schema = Sql.one(c, "SELECT pg_catalog.current_schema()")(_.getString(1)).flatMap(Option(_))
      .getOrElse(throw TransferFailure(Refusal.SourceLayout))
    isolate(c, schema)
    val table = (name: String) => s"${quote(schema)}.${quote(name)}"
    val (_, layout, required) = PostgresLifecycle.searchFillSchema
    val ledger = table("ch_schema_migrations")
    val numbers = Sql.rows(c, s"SELECT version FROM ONLY $ledger WHERE version BETWEEN ? AND ?", required.min, layout)(_.getInt(1)).toSet
    check(required.subsetOf(numbers) && Sql.one(c, s"SELECT max(version) FROM ONLY $ledger")(_.getInt(1)).contains(layout), Refusal.SourceLayout)
    val controls = Sql.rows(c, s"SELECT archive FROM ONLY ${table("ch_transfer_control")} LIMIT 2")(_.getObject(1, classOf[UUID]))
    check(controls.size == 1, Refusal.SourceLayout)
    check(controls.head == archive, Refusal.SourceChanged)
    table
  }

  // The caller holds StartLock in the same read-only transaction. Both the fence decisions and the
  // archive's durable cancellation history are serialized by it.
  private def checkActiveHistory(c: Connection, table: String => String, invocation: TransferCommandConfig.Invocation): Unit = {
    val control = table("ch_transfer_control")
    check(Sql.one(c, s"SELECT phase='Active' FROM ONLY $control WHERE singleton")(_.getBoolean(1)).contains(true), Refusal.SourceChanged)
    val past = table("ch_transfer_cancellations")
    val closed = Sql.one(c, s"SELECT 1 FROM ONLY $past WHERE freeze_id=?", invocation.id.value)(_ => true).nonEmpty
    invocation.mode match {
      case Mode.Run => check(!closed, Refusal.SourceChanged)
      // A receipt's existence consumes the ID, but cannot prove it matches the native Disabled receipt.
      // D owns that comparison using the fence's private cancellation codec and the terminal witness.
      case Mode.Cancel => throw TransferFailure(if (closed) Refusal.NotReady else Refusal.WrongReservation)
      case Mode.Resume => throw TransferFailure(Refusal.SourceChanged)
    }
  }

  private def quote(s: String): String = "\"" + s.replace("\"", "\"\"") + "\""
  private def isolate(c: Connection, schema: String): Unit = {
    // Implicit pg_catalog precedes name resolution without becoming current_schema() for EmbeddingLedger.
    Sql.exec(c, "SELECT pg_catalog.set_config('search_path',?,true)", quote(schema) + ",pg_temp")
    ()
  }

  private def verifyStored(c: Connection, table: String => String, trusted: Authority): Unit = {
    def exists(query: String, args: Sql.Param*): Boolean = Sql.one(c, s"SELECT EXISTS($query)", args*)(_.getBoolean(1)).contains(true)
    // These are the external placement's authority roots, including reservations without a live source.
    val external = exists(s"SELECT 1 FROM ONLY ${table("ch_file_sources")}") || exists(s"SELECT 1 FROM ONLY ${table("ch_file_objects")}") ||
      exists(s"SELECT 1 FROM ONLY ${table("ch_revisions")} WHERE files_binding IS NOT NULL") ||
      exists(s"SELECT 1 FROM ONLY ${table("ch_uploads")} WHERE files_binding IS NOT NULL")
    check(!external, Refusal.Placement)
    val users = table("ponygirls_imperative_users")
    val wrongKey = trusted.keyId match {
      case None => exists(s"SELECT 1 FROM ONLY $users")
      case Some(key) => exists(s"SELECT 1 FROM ONLY $users WHERE totp_key_id IS DISTINCT FROM ?", key)
    }
    check(!wrongKey, Refusal.AccountKey)
    check(saved(c) == trusted.adoption, Refusal.Deployment)
    trusted.declaration.profiles.profiles.foreach { p =>
      check(exists(s"""SELECT 1 FROM ONLY ${table("ch_index_profiles")} p JOIN ONLY ${table("ch_embedding_spaces")} s ON s.id=p.embedding_space
        WHERE p.profile=? AND p.policy=? AND p.descriptor=?::jsonb AND s.id=? AND s.descriptor=?::jsonb""",
        p.profile, p.policy.toString, p.descriptor.noSpaces, p.embedding.id, p.embedding.json.noSpaces), Refusal.Deployment)
    }
    val declared = table("ch_users")
    trusted.declaration.users.foreach { u =>
      check(exists(s"SELECT 1 FROM ONLY $declared WHERE id=? AND login=? AND enabled=? AND credential=?",
        u.id, u.login, u.enabled, u.credential) && !exists(s"SELECT 1 FROM ONLY $users WHERE id=?", u.id), Refusal.Deployment)
    }
    // Removed declared users may be retained disabled, but an enabled unconfigured user must be imperative.
    val ids = Json.arr(trusted.declaration.users.map(u => Json.fromString(u.id))*).noSpaces
    check(!exists(s"SELECT 1 FROM ONLY $declared d WHERE d.enabled AND NOT (?::jsonb ?? d.id) AND NOT EXISTS(SELECT 1 FROM ONLY $users i WHERE i.id=d.id)", ids), Refusal.Deployment)
    val tokens = table("ponygirls_account_tokens")
    trusted.declaration.tokens.foreach { t =>
      val scopes = Json.arr(ChronicleAccounts.stored(t.scopes, t.operateJobs).map(Json.fromString)*).noSpaces
      check(exists(s"""SELECT 1 FROM ONLY $tokens WHERE id=? AND managed AND NOT revoked AND owner=? AND name=? AND digest=?
        AND to_jsonb(scopes) = ?::jsonb""", t.id.toString, t.owner, t.name, t.hash, scopes), Refusal.Deployment)
    }
    val tokenIds = Json.arr(trusted.declaration.tokens.map(t => Json.fromString(t.id.toString))*).noSpaces
    check(!exists(s"SELECT 1 FROM ONLY $tokens WHERE managed AND NOT revoked AND NOT (?::jsonb ?? id)", tokenIds), Refusal.Deployment)
  }

  private val UnixModeBits = Integer.parseInt("7777", 8)
  private val PrivateDirectoryMode = Integer.parseInt("700", 8)
  private val SharedWrite = Integer.parseInt("22", 8)
  private val Sticky = Integer.parseInt("1000", 8)
  private val Superuser = 0
  private val ScratchMember = "transfer.scratchDirectory"
  private val UnsafeMounts = Set("tmpfs", "ramfs", "nfs", "nfs4", "cifs", "smb", "smb2", "smb3", "9p", "ceph", "lustre", "glusterfs", "virtiofs")

  /** This checks ownership, exact mode bits, a symlink-free path, protected parents, the mount and effective write
    * access at inspection time; the exporter's exclusive lock acquisition is authoritative, and failure there calls
    * for cancelling the transfer rather than proceeding with unusable scratch. */
  private[chronicle] def checkedScratch(path: Path): Path = {
    if (!path.isAbsolute || path.normalize() != path || path == path.getRoot) throw Invalid(ScratchMember)
    checkedScratchWithin(path.getRoot, path)
  }

  /** Verify each name from an already trusted ancestor (the filesystem root at the command boundary). */
  private[chronicle] def checkedScratchWithin(base: Path, path: Path): Path = configured(ScratchMember) {
    val proc = Path.of("/proc")
    def need(ok: Boolean): Unit = if (!ok) throw Invalid(ScratchMember)
    need(base.isAbsolute && base.normalize() == base && path.startsWith(base) && path.normalize() == path)
    need(Files.getFileStore(proc).`type`() == "proc")
    val uid = Files.getAttribute(proc.resolve("self"), "unix:uid").asInstanceOf[java.lang.Number].intValue()

    def descend(dir: SecureDirectoryStream[Path], name: Path, rest: List[Path]): Unit = {
      val held = dir.getFileAttributeView(classOf[BasicFileAttributeView]).readAttributes()
      val named = Files.readAttributes(name, "unix:fileKey,uid,mode,isDirectory", LinkOption.NOFOLLOW_LINKS)
      def number(key: String): Int = named.get(key).asInstanceOf[java.lang.Number].intValue()
      val owner = number("uid")
      val mode = number("mode")
      need(held.isDirectory && named.get("isDirectory") == java.lang.Boolean.TRUE && held.fileKey() != null && held.fileKey() == named.get("fileKey"))
      rest match {
        case segment :: tail =>
          // A sticky directory protects the next entry only if both owners are trusted.
          need((owner == Superuser || owner == uid) && ((mode & SharedWrite) == 0 || (mode & Sticky) != 0))
          Using.resource(dir.newDirectoryStream(segment, LinkOption.NOFOLLOW_LINKS))(descend(_, name.resolve(segment), tail))
        case Nil =>
          need(owner == uid && (mode & UnixModeBits) == PrivateDirectoryMode)
          checkScratchLeafAccess(name)
      }
    }
    val rest = if (base == path) Nil else base.relativize(path).iterator().asScala.toList
    Using.resource(Files.newDirectoryStream(base)) {
      case dir: SecureDirectoryStream[Path] => descend(dir, base, rest)
      case _ => need(false)
    }
    path
  }

  private[chronicle] def checkScratchLeafAccess(leaf: Path): Unit = configured(ScratchMember) {
    val fs = Files.getFileStore(leaf)
    val mount = fs.`type`().toLowerCase(java.util.Locale.ROOT)
    if (fs.isReadOnly || UnsafeMounts(mount) || mount.startsWith("fuse") || !Files.isWritable(leaf)) throw Invalid(ScratchMember)
  }
}
