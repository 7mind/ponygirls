package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PublicationFixtures.{Scripted, Vectors, dense, request as publication}
import chronicle.TransferCommandBindings.{FilesOpener, FilesPlacement, Native, NativeRequest, Release}
import chronicle.api.{ContentView, MessagesResult, PassageSpansResult, PassagesResult, RawFileInfo, RawManifest, RawResult, SessionInfo, StatusResult, UploadPhase}
import chronicle.storage.clickhouse.ImportedFilesObservations as Observations
import chronicle.storage.files.{DiskByteFixture, FileLayout, ObjectId, RootBinding}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.Manifest.{Kind as Logical, Wire as _, *}
import chronicle.storage.transfer.TransferPairSupport as Pair
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, LinkOption, Path}
import java.nio.file.attribute.{PosixFileAttributes, PosixFilePermissions}
import java.security.MessageDigest
import java.util.UUID
import ponygirls.clickhouse.{EngineConfig, Endpoint, Fault, FaultProxy, Row}
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal
import scala.util.{Failure, Success, Try, Using}

/** Rehearsals of the REAL `migrate-store` command (`TransferCommand.executeWith`, `Bounds.Production`, the endpoint's own
  * `filesOpener` and the command's own loan of the directory) for an archive whose upload bytes lie in a real directory,
  * from an owned PostgreSQL to an owned ClickHouse (a dark store). Nothing positive is planted where a product writer
  * exists: the sources are written through the source's own serving door (`PostgresFileWrites.openSource`), a damage is
  * planted in the target's own stored form (or as a real file) and read back independently before the product reads it.
  *
  * Every boundary is accounted for by this file's own no-follow listing of the directory (names, types, device and inode,
  * link counts, modes, lengths, digests of regular files, symlink targets; a lock file is only stat-ed, never opened) and by
  * fresh database observations, never by the command's output alone. A class runs ONE real transfer; its cases are steps
  * that each stand or fall by themselves (a failed step is listed at the end, and the steps that need it are skipped). */
private[clickhouse] object FilesTransferRehearsal extends munit.Assertions {
  def run[A](io: IO[A]): A = io.unsafeRunSync()
  def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  def timed[A](name: String)(body: => A): A = {
    val before = load
    val started = System.nanoTime()
    try body finally println(f"files transfer command PostgreSQL+ClickHouse case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }
  val privateMode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))

  // ---- the directory, by an independent no-follow listing -------------------------------------------------------------

  final case class Entry(kind: String, device: Long, inode: Long, links: Long, mode: String, length: Long, digest: String, target: String)
  type Dir = Map[String, Entry]
  def listing(dir: Path): Dir = Using.resource(Files.walk(dir)) { walk =>
    walk.iterator().asScala.map { p =>
      val basic = Files.readAttributes(p, classOf[PosixFileAttributes], LinkOption.NOFOLLOW_LINKS)
      val unix = Files.readAttributes(p, "unix:dev,ino,nlink", LinkOption.NOFOLLOW_LINKS)
      def number(n: String): Long = unix.get(n).asInstanceOf[java.lang.Number].longValue()
      val kind = if (basic.isSymbolicLink) "link" else if (basic.isDirectory) "dir" else if (basic.isRegularFile) "file" else "other"
      // A lock file is never opened (closing a descriptor of it would release the lock this process may hold): only stat-ed.
      val locked = p.getFileName != null && p.getFileName.toString.endsWith(".lock")
      val digest = if (kind != "file" || locked) "" else java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)))
      dir.relativize(p).toString -> Entry(kind, number("dev"), number("ino"), number("nlink"), PosixFilePermissions.toString(basic.permissions()),
        if (basic.isRegularFile) basic.size() else 0L, digest, if (basic.isSymbolicLink) Files.readSymbolicLink(p).toString else "")
    }.toMap
  }
  val ObjectName = FileLayout.Objects + "/[0-9a-f]{2}/[0-9a-f]{32}"
  def objectsOf(d: Dir): Vector[String] = d.collect { case (n, e) if e.kind == "file" && n.matches(ObjectName) => n }.toVector.sorted
  def stampsOf(d: Dir): Vector[String] = d.keys.filter(_.startsWith(".handoff-v1-")).toVector.sorted
  /** Nothing of `before` changed or went; what is new is told by `fresh`. The marker may differ in its link count only when the
    * hand-off hard-linked it (`relinked`). */
  def grew(before: Dir, after: Dir, what: String, relinked: Boolean = false)(fresh: String => Boolean): Set[String] = {
    val gone = before.keySet -- after.keySet
    // A directory's link count follows its subdirectories (a new shard); that is no change of the directory itself.
    def same(n: String, a: Entry, b: Entry): Boolean =
      if (a.kind == "dir" || (relinked && n == FileLayout.Marker)) a.copy(links = 0) == b.copy(links = 0) else a == b
    val changed = before.collect { case (n, e) if after.get(n).exists(now => !same(n, e, now)) => n }.toSet
    assertEquals((gone, changed), (Set.empty[String], Set.empty[String]), s"$what: entries went or changed")
    val added = after.keySet -- before.keySet
    assert(added.forall(fresh), s"$what: unexplained entries ${added.filterNot(fresh)}")
    added
  }
  /** The retirement's one addition: the hard link of the marker under the full hand-off digest's name. */
  def isStamp(n: String): Boolean = n.matches("\\.handoff-v1-[0-9a-f]{64}")
  /** What a writer through the directory may add: a shard, an object under it, and the shard's lock file (stat-ed, never opened). */
  def isFresh(n: String): Boolean = n.matches(FileLayout.Objects + "/[0-9a-f]{2}") || n.matches(ObjectName) || n.matches("\\.shard-[0-9a-f]{2}\\.lock")

  // ---- hooks into the real importer; the importer itself is the one the endpoint's opener made --------------------------

  final class Hooks {
    @volatile var afterCommit: (ImportUnit, JournalEntry) => Unit = (_, _) => ()
    @volatile var afterFill: JournalEntry => Unit = _ => ()
    @volatile var afterPage: Logical => Unit = _ => ()
    @volatile var beforeVerify: () => Unit = () => ()
    @volatile var afterVerify: () => Unit = () => ()
    @volatile var beforeComplete: () => Unit = () => ()
    /** The importer of the invocation in progress: the one the command's own opener made (it holds the command's loan). */
    @volatile var current: StoreImport = null
    /** The longest each kind of call of the importer took in the invocation, in milliseconds. */
    val longest = new java.util.concurrent.ConcurrentHashMap[String, java.lang.Long]()
    def note(name: String, took: Long): Unit = { longest.merge(name, took, (a, b) => java.lang.Long.valueOf(a.longValue.max(b.longValue))); () }
    def clear(): Unit = { afterCommit = (_, _) => (); afterFill = _ => (); afterPage = _ => (); beforeVerify = () => (); afterVerify = () => (); beforeComplete = () => () }
  }
  /** Delegates every call; a hook runs where the case asks, never in place of the product. */
  final class Tap(base: StoreImport, hooks: Hooks) extends StoreImport {
    hooks.current = base
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] = base.preflight(reservation, manifest, source)
    def reserve(admission: Admission): IO[TargetStanding] = base.reserve(admission)
    def journal(reservation: Reservation): IO[Progress] = base.journal(reservation)
    def committed(reservation: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = base.committed(reservation, sequence)
    private def measured[A](name: String)(work: IO[A]): IO[A] = work.timed.map { (took, result) => hooks.note(name, took.toMillis); result }
    def commit(unit: ImportUnit): IO[JournalEntry] = measured("commit")(base.commit(unit)).flatTap(entry => IO.blocking(hooks.afterCommit(unit, entry)))
    def fill(reservation: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] =
      measured("fill")(base.fill(reservation, progress, bounds)).flatTap(entry => IO.blocking(hooks.afterFill(entry)))
    def disable(cancelling: Cancelling): IO[Disabled] = base.disable(cancelling)
    def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = base.negativeDecision(id)
    def verifyAt(reservation: Reservation, witness: ReadbackWitness): IO[Verified] =
      IO.blocking(hooks.beforeVerify()) *> measured("verifyAt")(base.verifyAt(reservation, witness)).flatTap(_ => IO.blocking(hooks.afterVerify()))
    def complete(verified: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] =
      IO.blocking(hooks.beforeComplete()) *> base.complete(verified, retirement, root)
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = measured("readback")(base.exporting(bounds)(view => work(new ExportView {
      def witness = view.witness
      def requireUnchanged = view.requireUnchanged
      def validateClosure = view.validateClosure
      def fileWindow(file: FileId, offset: Long, length: Int) = view.fileWindow(file, offset, length)
      def page(kind: Logical, after: Option[Cursor]) = view.page(kind, after).flatTap(_ => IO.blocking(hooks.afterPage(kind)))
    })))
  }

  final case class Ran(code: Int, out: List[String], err: List[String]) {
    private def refusedLine: List[String] = err.find(_.contains(" refused code=")).toList.flatMap(_.split(" ").toList)
    private def token(name: String): Option[String] = refusedLine.find(_.startsWith(name + "=")).map(_.drop(name.length + 1))
    def refusal: Option[String] = token("code")
    def kind: Option[String] = token("kind")
    def phase: Option[String] = token("phase").map(_.takeWhile(_ != '('))
    def unknown: Boolean = err.exists(_.contains("interrupted status=unknown"))
    def completed: Boolean = out.exists(_.contains(" completed source=retired target=complete"))
    def cancelled: Boolean = out.exists(_.contains(" cancelled source=active target=disabled"))
    def phases: List[String] = err.filterNot(_.contains(" refused ")).flatMap(_.split(" phase=").lift(1)).map(_.takeWhile(_ != '(')).distinct
    def text: String = (out ++ err).mkString("\n")
  }
  def inOrder(seen: List[String], wanted: List[String]): Boolean = {
    var rest = seen
    wanted.forall { w => val i = rest.indexOf(w); i >= 0 && { rest = rest.drop(i + 1); true } }
  }

  /** Cases that stand or fall by themselves, inside one world. */
  final class Steps {
    private val failed = ListBuffer.empty[(String, Throwable)]
    def failures: Vector[String] = failed.map(_._1).toVector
    def apply(name: String)(body: => Unit): Boolean = try { body; println(s"  step held: $name"); true } catch {
      case NonFatal(e) => failed += name -> e; println(s"  STEP FAILED: $name: ${e.getMessage}"); false
    }
    /** A step that later steps need: its failure ends the case at once, with every failure so far. */
    def gate(name: String)(body: => Unit): Unit = if (!apply(name)(body)) finish()
    def finish(): Unit = if (failed.nonEmpty) {
      val error = new AssertionError(failed.map((n, e) => s"[$n] ${e.getMessage}").mkString("\n"))
      failed.foreach((_, e) => error.addSuppressed(e))
      throw error
    }
  }

  // ---- what a reader is answered, by the doors the two stores share --------------------------------------------------------

  final case class Seen(info: Option[SessionInfo], messages: MessagesResult, raw: RawResult, manifest: RawManifest, pin: (UUID, Int, RawFileInfo),
    windows: Vector[(Long, Long, Vector[Byte])])
  def windows(content: String): Vector[(Long, Long)] = {
    val bytes = content.getBytes(UTF_8)
    val n = bytes.length.toLong
    val lead = bytes.indexWhere(b => (b & 0x80) != 0).toLong
    // A window may begin and end inside a character: one starts on the continuation byte of the first multibyte character.
    Vector((0L, 13L.min(n)), (lead + 1L, (lead + 6L).min(n)), ((n - 7L).max(0L), n), ((n - 64L).max(0L), n)).filter((a, b) => a < b).distinct
  }
  def seen(reads: SessionReads, raws: RawStore, reader: String, id: UUID, revision: Int, spans: Vector[(Long, Long)], head: Boolean): Either[String, Seen] =
    try {
      val raw = raws.raw(reader, id, Some(revision))
      val pin = raws.pin(reader, _ => (), id, revision, 0)
      Right(Seen(Option.when(head)(reads.session(reader, id)), reads.messages(reader, id, 0, 100, Some(ContentView(revision, None)), ReadBudget.unrestricted), raw,
        raws.manifest(reader, _ => (), id, Some(revision)), (pin.id, pin.revision, pin.file),
        spans.map((from, until) => (from, until, raws.window(reader, _ => (), pin, from, until).toVector))))
    } catch { case e: DomainError => Left(e.code) }

  /** What the Archive's reading doors answer for a source with a published older revision beside a newer head. */
  final case class Doors(session: SessionInfo, raws: Vector[RawResult], messages: Vector[MessagesResult], passages: PassagesResult,
    spans: Vector[PassageSpansResult], statuses: StatusResult)
  def doors(reads: SessionReads, raws: RawStore, reader: String, id: UUID, published: ContentView): Either[String, Doors] =
    try {
      val passages = reads.passages(reader, id, 0, 100, Some(published))
      Right(Doors(reads.session(reader, id), Vector(1, 2).map(r => raws.raw(reader, id, Some(r))),
        Vector(1, 2).map(r => reads.messages(reader, id, 0, 100, Some(ContentView(r, None)), ReadBudget.unrestricted)), passages,
        passages.passages.map(p => reads.passageSpans(reader, id, p.id, 0, 100, Some(published))).toVector, reads.statuses(reader, 0, 100, ReadBudget.unrestricted)))
    } catch { case e: DomainError => Left(e.code) }

  final class Serving(val archive: PostgresArchive, val uploads: UploadStore)

  /** The one world of a class: PostgreSQL, ClickHouse, a private directory under a private scratch and the operator's pin. */
  final class World(val cfg: Config, val db: Database, val f: ClickHouseFixture, val dir: Path, val root: DiskByteFixture.Root) {
    val scratch: Path = Files.createDirectory(dir.resolve("transfer"), privateMode)
    val inputs: Pair.Inputs = Pair.inputs(cfg, db)
    val archive: UUID = run(new PostgresTransferFence(db, inputs.binding).standing) match {
      case SourceStanding.Active(a) => a
      case other => throw new AssertionError(s"the fresh archive is not Active: $other")
    }
    val pin: RootBinding = { val b = root.reserve(archive); root.adopt(b); b }
    val id: FreezeId = FreezeId(UUID.randomUUID())
    val hooks = new Hooks
    val opens = new java.util.concurrent.atomic.AtomicInteger(0)
    @volatile var endpoint: Endpoint = f.db.endpoint

    private def pinJson(p: RootBinding): Json = Json.obj("version" -> Json.fromInt(p.version), "archive" -> Json.fromString(p.archive.toString),
      "nonce" -> Json.fromString(p.nonce.toString), "device" -> Json.fromLong(p.device), "inode" -> Json.fromLong(p.inode))
    /** The operator's configuration: the same selected directory and the same whole pin in both placements. */
    def json: Json = jsonFor(endpoint, pin)
    def jsonFor(target: Endpoint, selected: RootBinding): Json = {
      val place = Json.obj("files" -> Json.obj("directory" -> Json.fromString(root.path.toString), "pin" -> pinJson(selected)))
      val transfer = Json.obj("sourceArchive" -> Json.fromString(archive.toString), "scratchDirectory" -> Json.fromString(scratch.toString),
        "sourcePlacement" -> place, "targetPlacement" -> place)
      val named = Json.obj("url" -> Json.fromString(target.uri.toString), "database" -> Json.fromString(target.database), "user" -> Json.fromString(target.user))
      val withPassword = target.passwordFile.fold(named)(p => named.mapObject(_.add("passwordFile", Json.fromString(p.toString))))
      val base = TransferCommandTestInputs.without(TransferCommandTestInputs.settings(cfg, archive, scratch), "mongodb")
      TransferCommandTestInputs.put(TransferCommandTestInputs.put(base, "transfer", transfer), "clickhouse", withPassword)
    }
    def spec(mode: String): TransferCommandConfig.Spec =
      TransferCommandConfig.parse(TransferCommandConfig.arguments(TransferCommandTestInputs.invocation("config.json", mode, id)), json)
    /** The command's own authority over this deployment, derived while the source is Active (it is what the run freezes with). */
    val authority: TransferCommandBindings.Authority =
      run(TransferCommandBindings.source(spec("run"), TransferCommandBindings.select(spec("run"))).use(s => IO.pure(s.authority)))
    val resolved: Config = spec("run").source.embedding match {
      case EmbeddingBlock.Declared(embedding) => spec("run").source.resolved(ponygirls.retrieval.EmbeddingManifest(EmbeddingSpaceDescriptor.from(embedding), None))
      case _ => cfg
    }
    val checkScratch: Path => Path = p => TransferCommandBindings.checkedScratchWithin(dir, p)
    val settings: EngineConfig = EngineConfig.production(f.db.endpoint)

    /** The release of the brief: only the endpoint's own Files opener, wrapped to hand the importer to the hooks. */
    val release: Release = Release(None, None, clickhouseFiles = Some(new FilesOpener {
      def open(target: TransferCommandConfig.Target, request: NativeRequest, files: FilesPlacement): Resource[IO, Native] =
        ClickHouseCommandEndpoint.filesOpener.open(target, request, files).map { native =>
          opens.incrementAndGet()
          new Native(native.observed, new Tap(native.importer, hooks))
        }
    }))

    def invoke(mode: String, configuration: Json = json): Ran = {
      val path = dir.resolve("config.json")
      Files.writeString(path, configuration.noSpaces)
      val out, err = ListBuffer.empty[String]
      val marks = ListBuffer.empty[(String, Long)]
      val started = System.nanoTime()
      val code = run(TransferCommand.executeWith(TransferCommandTestInputs.invocation(path.toString, mode, id), release, IO.pure(false),
        line => IO { out.synchronized { out += line }; () },
        line => IO { err.synchronized { err += line; line.split(" phase=").lift(1).foreach(p => marks += (p.takeWhile(_ != '(') -> System.nanoTime())) }; () },
        checkScratch, _ => root.location))
      val ended = System.nanoTime()
      val spans = marks.toList.zip(marks.toList.drop(1).map(_._2) :+ ended).map { (m, next) => m._1 -> (next - m._2) / 1e9 }
      val totals = spans.groupMapReduce(_._1)(_._2)(_ + _)
      println(f"  command '$mode' exit ${code.code} in ${(ended - started) / 1e9}%.1f s (load $load): " + spans.map(_._1).distinct.map(p => f"$p ${totals(p)}%.1f").mkString(", "))
      println(s"    longest call of the importer (ms): ${hooks.longest.asScala.toList.sortBy(_._1).mkString(", ")}")
      hooks.longest.clear()
      Ran(code.code, out.toList, err.toList)
    }

    // ---- PostgreSQL, read on newly acquired connections ----
    private def fresh[A](read: PostgresTransferFence => IO[A]): A = Using.resource(new Database(cfg, db.profiles))(d => run(read(new PostgresTransferFence(d, authority.bindings))))
    def sourceNow(): SourceStanding = fresh(_.standing)
    def rootNow(): (SourceStanding, Option[RootReceipt]) = fresh(_.rootStanding)
    def closed(): Option[LostTargetCancellation.Closed] = fresh(_.closedStanding(id))._2
    def pgCount(sql: String): Long = Using.resource(new Database(cfg, db.profiles))(d => d.transaction(c => Sql.one(c, sql)(_.getLong(1)).get))
    /** The source's own serving door: the checked lease and the ordinary archive and uploads over it. */
    def serving[A](use: Serving => A): A = {
      val bindings = inputs.binding.copy(placement = Placement.Files(pin))
      run(PostgresFileWrites.openSource(root.location, pin, db, bindings).use(external => IO.blocking {
        Using.resource(new Database(cfg, db.profiles)) { sessions =>
          val gate = new PostgresFilePlacement.Gate(sessions)
          use(new Serving(external.archive(db, cfg, RevisionLayoutPolicy.Epochs, RawStream.Policy.production, logstage.IzLogger(), gate),
            external.uploads(db, cfg, UploadPolicy.production, gate)))
        }
      }))
    }
    /** A write at the source is refused by type while it is Frozen or Retired: the door does not open, or the fence refuses the write. */
    def sourceWriteRefused(): Unit = {
      val before = listing(root.path)
      val error = Try(serving(s => s.archive.ingest("a", UploadFixtures.request(UploadFixtures.source(), 0, UploadFixtures.header(9) ++ UploadFixtures.pi("w", "s", "user", "refused", 1)))))
      val chain = error.failed.toOption.toList.flatMap(e => Iterator.iterate[Throwable](e)(_.getCause).takeWhile(_ != null).toList)
      assert(chain.exists {
        case _: TransferFailure => true
        case e: StorageFailure => e.state.contains(PostgresTransferFence.GuardState)
        case s: java.sql.SQLException => s.getSQLState == PostgresTransferFence.GuardState
        case _ => false
      }, s"expected a typed refusal of a source write, got $error")
      assertEquals(listing(root.path), before, "a refused source write changed the directory")
    }

    // ---- ClickHouse, read on newly acquired connections (the fixture's own statements, never the product's) ----
    type Image = (Vector[(String, String)], Vector[(String, Long)], Vector[(Long, String, String, String, Long)])
    def image(): Image = {
      val tables = f.db.rows("SELECT name, create_table_query FROM system.tables WHERE database = currentDatabase() ORDER BY name").map(r => r.text("name") -> r.text("create_table_query"))
      val counts = tables.map(_._1).map(name => name -> f.db.rows(s"SELECT count() AS n FROM `$name`").head.whole("n"))
      val control = if (!tables.exists(_._1 == "control")) Vector.empty else f.db.rows("SELECT seq, kind, key, body, deleted FROM control ORDER BY seq, kind, key, commit_id")
        .map(r => (r.whole("seq"), r.text("kind"), r.text("key"), r.text("body"), r.whole("deleted")))
      (tables, counts, control)
    }
    def hasControl(): Boolean = f.db.rows("SELECT name FROM system.tables WHERE database = currentDatabase() AND name = 'control'").nonEmpty
    def rows(kinds: String*): Vector[(Long, String, String, Long, String)] =
      if (!hasControl()) Vector.empty else f.db.rows(s"SELECT seq, kind, key, deleted, commit_id FROM control WHERE kind IN (${kinds.map(k => s"'$k'").mkString(",")}) ORDER BY seq, kind, key, commit_id")
        .map(r => (r.whole("seq"), r.text("kind"), r.text("key"), r.whole("deleted"), r.text("commit_id")))
    def versions(kinds: String*): Vector[(Long, String, String, String, Long, String)] =
      if (!hasControl()) Vector.empty else Observations.versions(f.db, kinds.toSet)
    def live(kind: String): Vector[(Long, String, String, Long, String)] = rows(kind).filter(_._4 == 0L)
    def recoveryRows(): Long = rows(ChronicleKinds.FileObserved.name, ChronicleKinds.FileOrphan.name).count(_._4 == 0L).toLong
    def targetNow(): TargetStanding = native(_.standing(Some(id)))
    /** A fresh importer of the entrance that observes (it holds no loan). */
    def native[A](use: StoreImport => IO[A]): A = {
      val b = authority.bindings
      run(ClickHouseTransfer.resource(EngineConfig.production(f.db.endpoint), authority.declaration, Placement.Files(pin), b.accountKeyIdentity, b.adoption, b.policy,
        Bounds.Production, authority.defaultIndexing.enabled).use(use))
    }
    def successor(): Resource[IO, ClickHouseFilePlacement] = {
      val b = authority.bindings
      ClickHouseSuccessorRoot.resource(EngineConfig.production(f.db.endpoint), authority.declaration, b.accountKeyIdentity, b.adoption, b.policy,
        Bounds.Production, authority.defaultIndexing.enabled, root.location, pin)
    }
    def probe(): ClickHouseImportedFilesStart.Probe = run(ClickHouseImportedFilesStart.probe(settings))
    /** The dark entrance, as the operator starts it: the probe, then the start with the operator's own pin and directory. */
    def serve[A](use: ClickHouseDeclaredBootstrap.Ready => A): A = {
      val current = probe()
      run(ClickHouseImportedFilesStart.start(settings, resolved, EmbeddingResolution.declared(resolved, Some(current.adoption)), current, Bounds.Production, pin,
        root.location).use(ready => IO.blocking(use(ready))))
    }
    def observed: (Dir, Image) = (listing(root.path), image())
    /** What the entrances that need a Complete answer before it, by type, from what the DATABASE says; nothing moves. */
    def refusedBeforeComplete(): Unit = {
      val before = observed
      assertEquals(Try(run(successor().use(_ => IO.unit))).failed.toOption.collect { case t: TransferFailure => t.code }, Some(Refusal.RootAuthority))
      assertEquals(Try(probe()).failed.toOption.collect { case d: DomainError => d.code },
        Some(ClickHouseSelectedFailures.importedAnswer(ClickHouseImportedStoreStart.Reason.Standing).code))
      assertEquals(observed, before)
      assertEquals(recoveryRows(), 0L)
    }

    /** Whether the retirement, the hand-off and the stamp are exactly what `RootAuthority` derives from the pin and the retirement. */
    def checkedHandoff(before: Dir): Complete = {
      val retired = rootNow() match {
        case (SourceStanding.Retired(r), Some(RootReceipt.Handoff(h))) =>
          assertEquals(h, RootAuthority.handoff(pin, r))
          r
        case other => throw new AssertionError(s"expected a retired source with its hand-off, got $other")
      }
      val complete = targetNow() match {
        case TargetStanding.Complete(c) => c
        case other => throw new AssertionError(s"expected Complete, got $other")
      }
      assertEquals(complete.retirement, retired)
      assertEquals(complete.handoff, Some(RootAuthority.handoff(pin, retired)))
      assertEquals(complete.verified, retired.verified)
      val now = listing(root.path)
      val added = grew(before, now, "the hand-over", relinked = true)(isStamp)
      assertEquals(added, Set(".handoff-v1-" + RootAuthority.handoffDigest(pin, retired).hex))
      val stamp = now(added.head)
      assertEquals((stamp.device, stamp.inode), (before(FileLayout.Marker).device, before(FileLayout.Marker).inode))
      assertEquals((now(FileLayout.Marker).links, stamp.links), (before(FileLayout.Marker).links + 1L, before(FileLayout.Marker).links + 1L))
      assertEquals(recoveryRows(), 0L)
      complete
    }
  }

  def inWorld[A](change: Config => Config = identity)(use: World => A): A = Pair.postgres { base => val cfg = change(base); Pair.started(cfg) { db => ClickHouseFixture { f => TransferCommandTestInputs.scratch { dir =>
    try DiskByteFixture.unbound { root => use(new World(cfg, db, f, dir, root)) }
    finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.filter(_ != dir).foreach(Files.delete))
  }}}}

  /** The first history, the one MongoDB's importer refused: ONE part upload whose raw is 233 bytes (not a multiple of 64). */
  val Unaligned: UploadFixtures.Content = UploadFixtures.header(1) ++ UploadFixtures.pi("u1", "s", "user", "question λ🐎", 1)
  /** `n` parts of one upload: the first holds the header alone, each other one record (eight records at the most in one origin). */
  def chunks(n: Int): Vector[UploadFixtures.Content] = UploadFixtures.header(1) +: (1 until n).toVector.map { i =>
    UploadFixtures.pi(s"m$i", if (i == 1) "s" else s"m${i - 1}", if (i % 2 == 1) "user" else "assistant", s"part $i é", i)
  }
  /** One committed upload of `parts` parts, then `aborted` replacements opened and aborted with no part (a terminal header each). */
  def uploads(w: World, parts: Int, aborted: Int): (UUID, UploadFixtures.Content) = w.serving { s =>
    val identity = UploadFixtures.source()
    val pieces = chunks(parts)
    val whole = pieces.reduce(_ ++ _)
    val opened = s.uploads.open("a", UploadFixtures.declaration(identity, 0, whole, None))
    pieces.zipWithIndex.foreach((c, i) => UploadFixtures.send(s.uploads, "a", opened.uploadId, UploadFixtures.part(i, c)))
    val receipt = s.uploads.commit("a", opened.uploadId)
    assertEquals(receipt.revision, 1)
    (1 to aborted).foreach { i =>
      val replacement = UploadFixtures.header(2) ++ UploadFixtures.pi(s"r$i", "s", "user", s"replacement $i", 1)
      val attempt = s.uploads.open("a", UploadFixtures.declaration(identity, 1, replacement, None))
      assertEquals(s.uploads.abort("a", attempt.uploadId).phase, UploadPhase.Aborted)
    }
    assertEquals(s.archive.raw("a", receipt.sessionId, Some(1)).files.map(_.content), List(whole.raw))
    receipt.sessionId -> whole
  }
  /** What the source holds, counted by PostgreSQL itself and by the directory, before the freeze. */
  def counted(w: World, parts: Int, headers: Int): Unit = {
    assertEquals(w.pgCount("SELECT count(*) FROM ch_file_objects WHERE NOT erased"), parts.toLong)
    assertEquals(w.pgCount("SELECT count(*) FROM ch_uploads WHERE phase <> 'Open'"), headers.toLong)
    assertEquals(objectsOf(listing(w.root.path)).size, parts)
  }

  /** The refusal beyond a limit, whole: at Preflight, localized, the source Frozen, nothing of the target, the directory as it was. */
  def refusedWhole(w: World, steps: Steps, kind: String): Unit = {
    val untouched = listing(w.root.path)
    val refused = w.invoke("run")
    steps(s"Limit on $kind at Preflight") {
      assertEquals((refused.code, refused.refusal, refused.kind, refused.phase), (1, Some(Refusal.Limit.toString), Some(kind), Some("Preflight")), refused.text)
    }
    steps("the source stays Frozen with no root receipt; the target holds nothing; the directory is as it was") {
      assert(w.sourceNow().isInstanceOf[SourceStanding.Frozen])
      assertEquals(w.rootNow()._2, None)
      w.targetNow() match {
        case TargetStanding.Empty(inventory) => inventory.requireEmpty()
        case other => fail(s"not Empty: $other")
      }
      assertEquals(w.versions(ClickHouseTransferRows.State, ClickHouseTransferRows.Journal, ClickHouseTransferRows.VerifiedEvent, ClickHouseTransferRows.CompleteEvent,
        ChronicleKinds.FileRoot.name, ChronicleKinds.FileObject.name, ChronicleKinds.FileOwned.name, ChronicleKinds.FileSpan.name), Vector.empty)
      assertEquals(listing(w.root.path), untouched)
      assertEquals(stampsOf(untouched), Vector.empty[String])
    }
  }
}

import FilesTransferRehearsal.{ObjectName, Ran, Seen, Steps, Unaligned, World, counted, doors, grew, inOrder, inWorld, isFresh, listing, objectsOf, refusedWhole, run, seen, stampsOf, timed, uploads, windows}

/** FIRST history: one committed part upload of 233 raw bytes. Real command to Complete, then served by the dark entrance
  * under the operator's own binding, twice: inherited bytes read as PostgreSQL answered them before the freeze; a new upload
  * (appending to the unaligned inherited head, and a new source); release; the second handle rereads both and writes again;
  * the terminal replay is the historical Complete and acquires no directory. */
final class PostgresToClickHouseFilesTransferCommandTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time: 786.0 s; other runs 733.6 s and 703.8 s (host load 14 to 50). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 2370.seconds

  test("an archive whose one committed part upload is 233 bytes crosses by the real command: admitted, verified, retired, complete and served, twice") {
    timed("command") { inWorld() { w =>
      val steps = new Steps
      val identity = UploadFixtures.source()
      val length = Unaligned.raw.getBytes(UTF_8).length
      assert(length % 64 != 0, s"the first history is not unaligned: $length")
      // 1. The history through the source's own door: open at revision zero, part zero, commit revision one; read before the lease is released.
      var session = new UUID(0, 0)
      var before: Vector[(String, Either[String, Seen])] = Vector.empty
      val spans = windows(Unaligned.raw)
      steps.gate("the source answers what it committed") {
        w.serving { s =>
          val opened = s.uploads.open("a", UploadFixtures.declaration(identity, 0, Unaligned, None))
          assertEquals((opened.phase, opened.receivedParts), (UploadPhase.Open, 0))
          val sent = UploadFixtures.send(s.uploads, "a", opened.uploadId, UploadFixtures.part(0, Unaligned))
          assertEquals((sent.receivedParts, sent.receivedRawBytes, sent.receivedMessages), (1, length.toLong, 1))
          val receipt = s.uploads.commit("a", opened.uploadId)
          assertEquals(receipt.revision, 1)
          val status = s.uploads.status("a", opened.uploadId)
          assertEquals((status.phase, status.receipt, status.receivedParts), (UploadPhase.Committed, Some(receipt), 1))
          session = receipt.sessionId
          before = Vector("a", "b").map(r => r -> seen(s.archive, s.archive, r, session, 1, spans, head = true))
        }
        assertEquals(before(0)._2.map(_.raw.files.map(_.content)), Right(List(Unaligned.raw)))
        assertEquals(before(1)._2, Left("not-found"))
        assertEquals(w.pgCount("SELECT count(*) FROM ch_uploads WHERE phase = 'Committed'"), 1L)
        assertEquals(w.pgCount("SELECT count(*) FROM ch_file_objects WHERE NOT erased") >= 1L, true)
      }
      val untouched = listing(w.root.path)
      assertEquals(w.sourceNow(), SourceStanding.Active(w.archive): SourceStanding)
      assertEquals(stampsOf(untouched), Vector.empty[String])
      val originals = objectsOf(untouched)
      assert(originals.nonEmpty)

      // 2. The real, unsliced command.
      val done = w.invoke("run")
      steps.gate("the command ran to Complete") {
        assertEquals((done.code, done.completed, done.refusal), (0, true, None), done.text)
      }
      steps("every phase of the run was reported, in order") {
        assert(inOrder(done.phases, List("Freeze", "Seal", "Preflight", "Reserve", "Copy", "Link", "Fill", "Readback", "Verify", "Retire", "Handoff", "Complete")), done.phases.toString)
      }
      val completed = steps("source Retired with the hand-off, target Complete with it, the directory only added the stamp") {
        w.checkedHandoff(untouched)
        w.sourceWriteRefused()
      }
      val handed = listing(w.root.path)
      if (completed) {
        val complete = w.targetNow() match {
          case TargetStanding.Complete(c) => c
          case other => fail(s"not Complete: $other")
        }
        val imported = w.image()
        steps("a probe is read-only; the directory is not named") {
          val probed = w.probe()
          assertEquals(w.probe().occurrence, probed.occurrence)
          assertEquals((listing(w.root.path), w.image()), (handed, imported))
        }

        // 3. The first serving: PostgreSQL's answers, byte for byte; then a new upload that appends to the unaligned head, and a new source.
        val second = UploadFixtures.pi("a2", "u1", "assistant", "answer é 終", 2)
        val appended = Unaligned ++ second
        val fresh = UploadFixtures.header(1) ++ UploadFixtures.pi("n1", "s", "user", "a new source 🐎", 1)
        val freshIdentity = UploadFixtures.source()
        var freshSession = new UUID(0, 0)
        steps("the first handle answers as PostgreSQL did, writes a new upload and a new source, reads them back") {
          w.serve { ready =>
            val native = ready.native
            assertEquals(listing(w.root.path), handed)
            val now = Vector("a", "b").map(r => r -> seen(native, native.rawStore(64), r, session, 1, spans, head = true))
            // The same readers, ids, revisions, UTF-8 bytes and clipped windows; the outsider is denied by the same code.
            assertEquals(now.map(_._2.map(s => s.copy(info = None))), before.map(_._2.map(s => s.copy(info = None))))
            assertEquals(now.map(_._2.map(_.info)), before.map(_._2.map(_.info)))
            assert(w.recoveryRows() == 0L)
            val uploadsOf = native.uploadStore(UploadPolicy.production)
            val open = uploadsOf.open("a", UploadFixtures.declaration(identity, 1, appended, Some(Unaligned)))
            assert(open.append)
            UploadFixtures.send(uploadsOf, "a", open.uploadId, UploadFixtures.part(0, second))
            assertEquals(uploadsOf.commit("a", open.uploadId).revision, 2)
            val newOpen = uploadsOf.open("a", UploadFixtures.declaration(freshIdentity, 0, fresh, None))
            UploadFixtures.send(uploadsOf, "a", newOpen.uploadId, UploadFixtures.part(0, fresh))
            freshSession = uploadsOf.commit("a", newOpen.uploadId).sessionId
            assertEquals(native.rawStore(64).raw("a", session, Some(2)).files.map(_.content), List(appended.raw))
            assertEquals(native.rawStore(64).raw("a", freshSession, Some(1)).files.map(_.content), List(fresh.raw))
            assertEquals(native.rawStore(64).raw("a", session, Some(1)).files.map(_.content), List(Unaligned.raw))
          }
        }
        steps("after the first handle: nothing inherited changed; what was added is the new objects only; the stamp and the lock files are as they were") {
          val now = listing(w.root.path)
          val added = grew(handed, now, "after the first handle")(isFresh)
          val news = added.filter(_.matches(ObjectName))
          // One part upload and one new source: exactly two new objects, each of a fresh identity.
          assertEquals(news.size, 2)
          assert(news.forall(n => !originals.contains(n)), s"new objects of a new identity: $news")
          assertEquals(stampsOf(now), stampsOf(handed))
          assertEquals(w.targetNow(), TargetStanding.Complete(complete): TargetStanding)
        }
        val afterFirst = listing(w.root.path)

        // 4. Everything is closed: the second handle rereads inherited AND new bytes, writes again, and the terminal replay holds the directory.
        steps("the second handle rereads the inherited and the new bytes, writes and reads again; the terminal resume is the historical Complete") {
          w.serve { ready =>
            val native = ready.native
            val raws = native.rawStore(64)
            assertEquals(listing(w.root.path), afterFirst, "the second acquisition changed the directory")
            assertEquals(Vector("a", "b").map(r => r -> seen(native, raws, r, session, 1, spans, head = false).map(_.copy(info = None))),
              before.map((r, s) => r -> s.map(_.copy(info = None))))
            assertEquals(raws.raw("a", session, Some(2)).files.map(_.content), List(appended.raw))
            assertEquals(raws.raw("a", freshSession, Some(1)).files.map(_.content), List(fresh.raw))
            assertEquals(listing(w.root.path), afterFirst, "the reads of the second handle changed the directory")
            val third = appended ++ UploadFixtures.pi("a3", "a2", "user", "third é", 3)
            val uploadsOf = native.uploadStore(UploadPolicy.production)
            val open = uploadsOf.open("a", UploadFixtures.declaration(identity, 2, third, Some(appended)))
            UploadFixtures.send(uploadsOf, "a", open.uploadId, UploadFixtures.part(0, UploadFixtures.pi("a3", "a2", "user", "third é", 3)))
            assertEquals(uploadsOf.commit("a", open.uploadId).revision, 3)
            assertEquals(raws.raw("a", session, Some(3)).files.map(_.content), List(third.raw))
            val another = UploadFixtures.request(UploadFixtures.source(), 0, UploadFixtures.header(1) ++ UploadFixtures.pi("z1", "s", "user", "written by the second handle", 1))
            val receipt = native.ingest("a", another)
            assertEquals(raws.raw("a", receipt.sessionId, Some(1)).files, another.files)
            // While this handle holds the directory, the terminal resume is the historical Complete: it opens no upload root.
            val held = listing(w.root.path)
            val replay = w.invoke("resume")
            assertEquals((replay.code, replay.completed, replay.refusal), (0, true, None), replay.text)
            assertEquals(listing(w.root.path), held)
            assertEquals(w.targetNow(), TargetStanding.Complete(complete): TargetStanding)
          }
          val last = listing(w.root.path)
          val added = grew(afterFirst, last, "after the second handle")(isFresh)
          // One part upload and one ingest: exactly two new objects, none of an earlier identity.
          assertEquals(added.count(_.matches(ObjectName)), 2)
          assertEquals(stampsOf(last), stampsOf(handed))
          assert(w.rootNow()._1.isInstanceOf[SourceStanding.Retired])
        }
      }
      steps.finish()
    }}
  }
}

/** A rich archive, resumed: an older published revision beside a newer head (a real job retained) and a two-part upload; a
  * stage reply lost, a copy reply lost after the durable revision unit, an interruption in the readback before `verifyAt`,
  * wrong deployment / target / pin, and the exact resume to Complete. */
final class PostgresToClickHouseFilesTransferResumeTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time: 1,993.5 s; another run 1,907.1 s (host load 14 to 50). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 5985.seconds

  /** Source S: revision 1 published by the PostgreSQL worker, revision 2 the head (ingested only; its job retained). Source T: one
    * upload of two parts that ends inside a block. Three revisions, four objects. Returns S's id. */
  private def rich(w: World): (UUID, ContentView) = w.serving { s =>
    val worker = ModelFixtures.worker(s.archive, new Scripted, new Vectors, w.cfg, new WorkerLog().logger)
    val one = publication(dense(3))
    val first = s.archive.ingest("a", one)
    assert(worker.once.unsafeRunSync(), "the worker published nothing")
    val published = s.archive.session("a", first.sessionId).view
    assert(published.generationId.nonEmpty, "the first revision is not published")
    s.archive.ingest("a", publication(dense(4), Some(one.source), 1))
    val identity = UploadFixtures.source()
    val twoParts = Vector(UploadFixtures.header(1) ++ UploadFixtures.pi("u1", "s", "user", "question λ🐎", 1), UploadFixtures.pi("a1", "u1", "assistant", "answer é", 2))
    val opened = s.uploads.open("a", UploadFixtures.declaration(identity, 0, twoParts.reduce(_ ++ _), None))
    twoParts.zipWithIndex.foreach((c, i) => UploadFixtures.send(s.uploads, "a", opened.uploadId, UploadFixtures.part(i, c)))
    assertEquals(s.uploads.commit("a", opened.uploadId).revision, 1)
    first.sessionId -> published
  }

  test("a stage reply and a copy reply are lost, the readback is interrupted before verification, a wrong deployment, target and pin advance nothing; the exact resume completes") {
    timed("resume") { inWorld() { w =>
      val steps = new Steps
      val (sourceId, published) = rich(w)
      // The Archive's doors as PostgreSQL answers them before the freeze: the owner, and an outsider who is denied.
      val pgDoors = w.serving(s => Vector("a", "b").map(r => r -> doors(s.archive, s.archive, r, sourceId, published)))
      assertEquals(pgDoors(0)._2.map(_.passages.passages.nonEmpty), Right(true))
      assertEquals(pgDoors(1)._2, Left("not-found"))
      val untouched = listing(w.root.path)
      assertEquals(w.sourceNow(), SourceStanding.Active(w.archive): SourceStanding)
      val originals = objectsOf(untouched)
      assert(originals.size >= 3 && originals.size <= 7, s"the rich history holds ${originals.size} objects")
      val journalRows = () => w.live(ClickHouseTransferRows.Journal).size.toLong

      // 1. ONE lost reply of a stage INSERT (the real statement; the real command; only the endpoint is a proxy). The run is also cut at
      //    the first unit that copies revisions (the safety of step 2): whichever comes first stops the invocation.
      var lostEntry = Option.empty[JournalEntry]
      val revisionCut: (ImportUnit, JournalEntry) => Unit = (unit, entry) => unit.expected.phase match {
        case Phase.Copy(Logical.Revision, _) if lostEntry.isEmpty => lostEntry = Some(entry); throw TransferFailure(Refusal.Interrupted)
        case _ => ()
      }
      val proxy = new FaultProxy(w.f.db.server.uri)
      try {
        w.endpoint = w.endpoint.copy(uri = proxy.uri)
        proxy.arm(call => call.parameter("query").orElse(Some(call.text)).exists(_.startsWith("INSERT INTO ch_")), Fault.DropAnswer(() => ()))
        w.hooks.afterCommit = revisionCut
        val lost = w.invoke("run")
        println(s"  STORE'S OWN ANSWER (a stage INSERT reply lost): exit ${lost.code}, refusal ${lost.refusal}, kind ${lost.kind}, unknown ${lost.unknown}, unused faults ${proxy.unused}, cut at the revision unit ${lostEntry.nonEmpty}")
        steps("a lost stage INSERT reply is reached and answered as unknown: no verdict, nothing resubmitted, no revision unit; the journal holds exactly the committed receipts") {
          assertEquals(proxy.unused, 0, "no stage INSERT statement was seen by the proxy: unreachable")
          // The invocation ended at the lost reply: unknown outcome (exit 1, no refusal code), before any revision unit committed.
          assertEquals((lost.code, lost.unknown, lost.refusal), (1, true, None), lost.text)
          assertEquals(lostEntry, None)
          assert(w.sourceNow().isInstanceOf[SourceStanding.Frozen])
          w.targetNow() match {
            case TargetStanding.Reserved(_, progress) => assertEquals(journalRows(), progress.sequence.value)
            case other => fail(s"not Reserved: $other")
          }
          assertEquals(listing(w.root.path), untouched)
          assertEquals(w.recoveryRows(), 0L)
        }
      } finally { w.endpoint = w.f.db.endpoint; proxy.close() }

      // 2. Lose the reply of the first unit that copied revisions (committed and durable); compare the receipt independently.
      w.hooks.afterCommit = revisionCut
      val cut = w.invoke("resume")
      steps("the lost copy reply is the committed receipt: reservation, sequence, digest, named stages, physical commit, next cursor") {
        assertEquals((cut.code, cut.unknown, cut.refusal), (1, true, None), cut.text)
        val entry = lostEntry.getOrElse(fail("the revision unit never committed"))
        val reservation = entry.reservation
        val journal = w.live(ClickHouseTransferRows.Journal).map(_._3).toSet
        assert(journal.contains(ClickHouseTransferRows.slot(entry.expected.sequence)) && !journal.contains(ClickHouseTransferRows.slot(entry.next.sequence)))
        val named = w.live(ClickHouseTransferRows.Named).map(_._3).toSet
        entry.evidence match {
          case CommitEvidence.ClickHouse(_, _, stages) => assert(stages.nonEmpty && stages.forall(s => named.contains(new String(s.collectorReference.toArray, UTF_8))), "the named stages are in the control")
          case other => fail(s"not a ClickHouse evidence: $other")
        }
        w.targetNow() match {
          case TargetStanding.Reserved(r, progress) => assertEquals((r, progress), (reservation, entry.next))
          case other => fail(s"not Reserved at the next cursor: $other")
        }
        assertEquals(journalRows(), entry.next.sequence.value)
        assert(w.sourceNow().isInstanceOf[SourceStanding.Frozen])
        w.sourceWriteRefused()
        assertEquals(listing(w.root.path), untouched)
      }
      val reserved = w.targetNow()
      val seal = w.versions(ClickHouseTransferRows.State).filter(_._3 == ClickHouseTransferRows.SourceSeal)

      // 3. The first resumed unit is exactly the next one; the readback is interrupted after a real page, before `verifyAt`.
      var first = Option.empty[(ImportUnit, JournalEntry)]
      // The lost unit's receipt, read through the command's own importer (a Files importer without a loan reads no journal entry).
      var peeked = Option.empty[Option[JournalEntry]]
      var paged = 0
      w.hooks.clear()
      w.hooks.afterCommit = (unit, entry) => if (first.isEmpty) {
        first = Some(unit -> entry)
        peeked = Some(run(w.hooks.current.committed(lostEntry.get.reservation, lostEntry.get.expected.sequence)))
      }
      w.hooks.afterPage = _ => { paged += 1; if (paged == 1) throw TransferFailure(Refusal.Interrupted) }
      val reading = w.invoke("resume")
      steps("the first resumed unit is the lost unit's next cursor; an interrupted readback leaves Ready, Frozen and no Verified") {
        assertEquals((reading.code, reading.unknown, reading.refusal), (1, true, None), reading.text)
        val (unit, entry) = first.getOrElse(fail("no unit was resumed"))
        assertEquals((unit.expected, entry.expected), (lostEntry.get.next, lostEntry.get.next))
        assertEquals(peeked, Some(lostEntry))
        assertEquals(paged, 1)
        assert(inOrder(reading.phases, List("Inspect", "Seal", "Copy", "Link", "Fill", "Readback")) && !reading.phases.exists(Set("Freeze", "Preflight", "Reserve", "Verify", "Retire", "Complete")), reading.phases.toString)
        w.targetNow() match {
          case TargetStanding.Reserved(r, progress) => assertEquals((r, progress.phase), (lostEntry.get.reservation, Phase.Ready))
          case other => fail(s"not Ready: $other")
        }
        assert(w.sourceNow().isInstanceOf[SourceStanding.Frozen])
        assertEquals(w.versions(ClickHouseTransferRows.VerifiedEvent, ClickHouseTransferRows.CompleteEvent), Vector.empty)
        assertEquals(w.versions(ClickHouseTransferRows.State).filter(_._3 == ClickHouseTransferRows.SourceSeal), seal)
        assertEquals(listing(w.root.path), untouched)
        w.refusedBeforeComplete()
      }
      w.hooks.clear()

      // 4. A wrong deployment, target and pin each refuse and advance neither side.
      val frozen = w.sourceNow()
      val ready = w.targetNow()
      val state = w.observed
      def unmoved(what: String): Unit = { assertEquals(w.sourceNow(), frozen, what); assertEquals(w.targetNow(), ready, what); assertEquals(w.observed, state, what) }
      steps("another deployment is refused Deployment and nothing moves") {
        val policy = w.invoke("resume", TransferCommandTestInputs.put(w.json, "indexing", Json.obj("defaultEnabled" -> Json.fromBoolean(!w.cfg.indexingPolicy.defaultEnabled))))
        assertEquals((policy.code, policy.refusal), (1, Some(Refusal.Deployment.toString)), policy.text)
        unmoved("deployment")
      }
      steps("another target database is refused TargetChanged, only looked at") {
        ClickHouseFixture { other =>
          def tables = other.db.rows("SELECT name, create_table_query FROM system.tables WHERE database = currentDatabase() ORDER BY name").map(r => r.text("name") -> r.text("create_table_query"))
          val untouchedOther = tables
          val elsewhere = w.invoke("resume", w.jsonFor(other.db.endpoint, w.pin))
          assertEquals((elsewhere.code, elsewhere.refusal), (1, Some(Refusal.TargetChanged.toString)), elsewhere.text)
          assertEquals(tables, untouchedOther)
        }
        unmoved("target")
      }
      steps("another pin (a nonce that is not the directory's) is refused by type and nothing moves") {
        val wrong = w.pin.copy(nonce = UUID.randomUUID())
        val pinned = w.invoke("resume", w.jsonFor(w.endpoint, wrong))
        println(s"  STORE'S OWN ANSWER (a wrong pin): code ${pinned.refusal}, kind ${pinned.kind}, phase ${pinned.phase}")
        assertEquals(pinned.code, 1, pinned.text)
        assertEquals(pinned.refusal, Some(Refusal.Placement.toString), pinned.text)
        unmoved("pin")
      }

      // 5. The exact resume: verification is repeated (there is no verification cursor), the decision is taken, the directory only gains the stamp.
      val finished = w.invoke("resume")
      steps("the exact resume completes: Retired with the hand-off, Complete, the directory gained only the stamp") {
        assertEquals((finished.code, finished.completed, finished.refusal), (0, true, None), finished.text)
        assert(inOrder(finished.phases, List("Inspect", "Seal", "Readback", "Verify", "Retire", "Handoff", "Complete")) && !finished.phases.exists(Set("Freeze", "Preflight", "Reserve")), finished.phases.toString)
        val complete = w.checkedHandoff(untouched)
        assertEquals(complete.verified.reservation, lostEntry.get.reservation)
        assert(complete.verified.readHead.generation < complete.verified.verifiedHead.generation)
        assertEquals(w.versions(ClickHouseTransferRows.State).filter(_._3 == ClickHouseTransferRows.SourceSeal), seal)
        val verifiedRows = w.live(ClickHouseTransferRows.VerifiedEvent)
        val completeRows = w.live(ClickHouseTransferRows.CompleteEvent)
        assertEquals((verifiedRows.size, completeRows.size), (1, 1))
        w.sourceWriteRefused()
      }
      steps("the dark entrance serves the older published revision and the newer head as PostgreSQL answered: raw, messages, passages, spans, statuses") {
        val atServe = listing(w.root.path)
        w.serve { ready =>
          assertEquals(listing(w.root.path), atServe, "the acquisition changed the directory")
          assertEquals(Vector("a", "b").map(r => r -> doors(ready.native, ready.native.rawStore(64), r, sourceId, published)), pgDoors)
          assertEquals(listing(w.root.path), atServe, "the reads changed the directory")
        }
        assertEquals(listing(w.root.path), atServe)
      }
      steps("a terminal resume is the historical Complete and changes nothing") {
        val done = w.targetNow()
        val state = w.observed
        val again = w.invoke("resume")
        assertEquals((again.code, again.completed, again.refusal), (0, true, None), again.text)
        assertEquals(w.targetNow(), done)
        assertEquals(w.observed, state)
      }
      println(s"  the published revision of $sourceId and the head crossed; first reservation was ${reserved.getClass.getSimpleName}")
      steps.finish()
    }}
  }
}

/** The ordinary `cancel` of a reachable target before retirement: PostgreSQL wins and the directory stays its. */
final class PostgresToClickHouseFilesTransferCancelTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time: 156.8 s; another run 155.7 s (host load 14 to 50). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 480.seconds

  test("an ordinary cancel before retirement: Disabled and the archived reclaim, PostgreSQL Active, the directory its own, no stamp; the successor delivers no writer") {
    timed("cancel") { inWorld() { w =>
      val steps = new Steps
      val (session, whole) = uploads(w, 2, 0)
      val originalBytes = w.serving(s => s.archive.raw("a", session, Some(1)).files.map(_.content))
      assertEquals(originalBytes, List(whole.raw))
      val untouched = listing(w.root.path)
      // 1. A real cut after the third unit: Reserved, with its root and its first receipt.
      w.hooks.afterCommit = (unit, _) => if (unit.expected.sequence.value == 2L) throw TransferFailure(Refusal.Interrupted)
      val cut = w.invoke("run")
      assertEquals((cut.code, cut.unknown, cut.refusal), (1, true, None), cut.text)
      val frozen = w.sourceNow() match { case SourceStanding.Frozen(x) => x; case other => fail(s"not Frozen: $other") }
      assert(w.targetNow().isInstanceOf[TargetStanding.Reserved])
      assertEquals(listing(w.root.path), untouched)
      w.hooks.clear()
      // 2. The ordinary cancel of a reachable target.
      val cancelled = w.invoke("cancel")
      steps("the ordinary cancel: exit 0, PostgreSQL Active again, the target Disabled with the negative, the archived reclaim matches") {
        assertEquals((cancelled.code, cancelled.cancelled, cancelled.refusal), (0, true, None), cancelled.text)
        assertEquals(w.sourceNow(), SourceStanding.Active(w.archive): SourceStanding)
        assertEquals(w.rootNow(), (SourceStanding.Active(w.archive), None): (SourceStanding, Option[RootReceipt]))
        w.targetNow() match {
          case TargetStanding.Disabled(d) => assertEquals((d.id, d.target), (w.id, frozen.request.successor))
          case other => fail(s"not Disabled: $other")
        }
        w.closed() match {
          case Some(LostTargetCancellation.Closed.Ordinary(ClosedCancellation(negative, Some(reclaim)))) =>
            assertEquals((negative.cancelling.frozen, reclaim.root, reclaim.cancelling, reclaim.disabled), (frozen, w.pin, negative.cancelling, negative.disabled))
          case other => fail(s"not an ordinary closed cancellation with its reclaim: $other")
        }
        assertEquals(w.native(_.negativeDecision(w.id)).map(_.disabled.id), Some(w.id))
        assertEquals(stampsOf(listing(w.root.path)), Vector.empty[String])
        assertEquals(w.recoveryRows(), 0L)
        assertEquals(grew(untouched, listing(w.root.path), "after the cancel")(_ => false), Set.empty[String])
      }
      // 3. The same request again changes nothing.
      val state = w.observed
      val pg = (w.sourceNow(), w.closed())
      steps("the replay of the cancel is the same decision and moves nothing") {
        val again = w.invoke("cancel")
        assertEquals((again.code, again.cancelled, again.refusal), (0, true, None), again.text)
        assertEquals(w.observed, state)
        assertEquals((w.sourceNow(), w.closed()), pg)
      }
      // 4. PostgreSQL reads and writes through a fresh serving resource; the directory is its own again.
      steps("PostgreSQL rereads its bytes and writes and reads a new one") {
        w.serving { s =>
          assertEquals(s.archive.raw("a", session, Some(1)).files.map(_.content), List(whole.raw))
          val written = UploadFixtures.request(UploadFixtures.source(), 0, UploadFixtures.header(1) ++ UploadFixtures.pi("w1", "s", "user", "written after the cancel 🐎", 1))
          val receipt = s.archive.ingest("a", written)
          assertEquals(s.archive.raw("a", receipt.sessionId, Some(1)).files, written.files)
        }
        val now = listing(w.root.path)
        assert(grew(untouched, now, "after PostgreSQL served")(isFresh).exists(_.matches(ObjectName)))
        assertEquals(stampsOf(now), Vector.empty[String])
      }
      // 5. With the lease released: the successor cannot deliver a writer, by type, and nothing moves.
      steps("the successor and the dark entrance are refused, deliver nothing and move nothing") {
        val before = w.observed
        val delivered = new java.util.concurrent.atomic.AtomicBoolean(false)
        assertEquals(Try(run(w.successor().use(_ => IO(delivered.set(true))))).failed.toOption.collect { case t: TransferFailure => t.code }, Some(Refusal.RootAuthority))
        assertEquals(Try(w.probe()).failed.toOption.collect { case d: DomainError => d.code },
          Some(ClickHouseSelectedFailures.importedAnswer(ClickHouseImportedStoreStart.Reason.Standing).code))
        assert(!delivered.get)
        assertEquals(w.observed, before)
        assertEquals(w.sourceNow(), SourceStanding.Active(w.archive): SourceStanding)
      }
      steps("PostgreSQL serves again and reads everything it wrote") {
        w.serving(s => assertEquals(s.archive.raw("a", session, Some(1)).files.map(_.content), List(whole.raw)))
      }
      steps.finish()
    }}
  }
}

/** A genuine empty first page: the deployment declares no user, so the first copy unit holds nothing. */
final class PostgresToClickHouseFilesTransferEmptyFirstTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time: 667.3 s; another run 665.6 s (host load 14 to 50). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 2010.seconds

  test("an empty first User page installs the root and the sequence-zero receipt in one physical commit; a resume writes no second root") {
    timed("empty first") { inWorld(_.copy(users = Nil)) { w =>
      val steps = new Steps
      val untouched = listing(w.root.path)
      assertEquals(w.pgCount("SELECT count(*) FROM ch_users"), 0L)
      assertEquals(objectsOf(untouched), Vector.empty[String])
      var firstUnit = Option.empty[ImportUnit]
      w.hooks.afterCommit = (unit, _) => if (unit.expected.sequence.value == 0L) { firstUnit = Some(unit); throw TransferFailure(Refusal.Interrupted) }
      val cut = w.invoke("run")
      steps.gate("the first unit is committed with the root, then the reply is lost") {
        // The unit that was cut is the first copy unit, of the User kind, and its page holds no record.
        assertEquals(firstUnit.map(u => (u.expected.phase, u.page.records.isEmpty)), Some((Phase.Copy(Logical.User, None), true)))
        assertEquals((cut.code, cut.unknown, cut.refusal), (1, true, None), cut.text)
        val roots = w.rows(ChronicleKinds.FileRoot.name).filter(_._4 == 0L)
        val receipts = w.rows(ClickHouseTransferRows.Journal).filter(r => r._4 == 0L && r._3 == ClickHouseTransferRows.slot(Sequence(0)))
        assertEquals((roots.size, receipts.size), (1, 1))
        // ONE physical commit: the root row and the receipt of the first unit carry the same commit token.
        assertEquals(roots.head._5, receipts.head._5)
        w.targetNow() match {
          case TargetStanding.Reserved(r, progress) => assertEquals((r.placement, progress.sequence.value), (Placement.Files(w.pin): Placement, 1L))
          case other => fail(s"not Reserved: $other")
        }
        assertEquals(listing(w.root.path), untouched)
      }
      val rootBefore = w.versions(ChronicleKinds.FileRoot.name)
      w.hooks.clear()
      val done = w.invoke("resume")
      steps("the resume completes and no second root is written") {
        assertEquals((done.code, done.completed, done.refusal), (0, true, None), done.text)
        assertEquals(w.versions(ChronicleKinds.FileRoot.name), rootBefore)
        w.checkedHandoff(untouched)
      }
      steps.finish()
    }}
  }
}

/** A published revision whose parent is wrong in the target's stored form: the older revision's row is replaced by the head's. */
final class PostgresToClickHouseFilesTransferWrongParentTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time: 1,246.8 s; another run 1,094.7 s (host load 14 to 50). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 3750.seconds

  test("a substituted parent of the published revision is refused where it is read, nothing is retired, and the refusal stays") {
    timed("wrong parent") { inWorld() { w =>
      val steps = new Steps
      val session = w.serving { s =>
        val worker = ModelFixtures.worker(s.archive, new Scripted, new Vectors, w.cfg, new WorkerLog().logger)
        val one = publication(dense(3))
        val first = s.archive.ingest("a", one)
        assert(worker.once.unsafeRunSync(), "the worker published nothing")
        s.archive.ingest("a", publication(dense(4), Some(one.source), 1))
        first.sessionId
      }
      val untouched = listing(w.root.path)
      // The command is cut where the fill reaches Ready: the damage is planted between invocations, so the readback of the same
      // product reads it, with no concurrent writer and no earlier head-moved veto of the plant itself.
      w.hooks.afterFill = entry => if (entry.next.phase == Phase.Ready) throw TransferFailure(Refusal.Interrupted)
      val cut = w.invoke("run")
      assertEquals((cut.code, cut.unknown), (1, true), cut.text)
      w.hooks.clear()
      val engine = w.f.engine()
      val one = run(engine.read(_.get(RevRow.kind.name, RevRow.key(session, 1)))).getOrElse(fail("no revision one on the target"))
      val two = run(engine.read(_.get(RevRow.kind.name, RevRow.key(session, 2)))).getOrElse(fail("no revision two on the target"))
      assertNotEquals(one.body, two.body)
      run(engine.write(_.put(Row(one.kind, one.key, two.body, one.columns))))
      steps.gate("the plant is read back before the product reads it") {
        assertEquals(run(engine.read(_.get(one.kind, one.key))).map(_.body), Some(two.body))
      }
      val planted = w.observed
      val refused = w.invoke("resume")
      println(s"  STORE'S OWN ANSWER (a substituted published parent): code ${refused.refusal}, kind ${refused.kind}, phase ${refused.phase}")
      steps("the substituted parent is refused, localized and typed; the source stays Frozen, nothing is verified, retired or stamped") {
        assertEquals((refused.code, refused.unknown), (1, false), refused.text)
        assertEquals((refused.refusal, refused.kind, refused.phase), (Some(Refusal.MissingLink.toString), Some(Logical.Source.toString), Some("Readback")), refused.text)
        assert(w.sourceNow().isInstanceOf[SourceStanding.Frozen])
        assertEquals(w.rootNow()._2, None)
        assertEquals(w.versions(ClickHouseTransferRows.VerifiedEvent, ClickHouseTransferRows.CompleteEvent), Vector.empty)
        assertEquals(stampsOf(listing(w.root.path)), Vector.empty[String])
        assertEquals(listing(w.root.path), untouched)
        assertEquals(w.observed, planted)
      }
      // The control of this world is the resume case: the same shape (an older published revision beside a newer head) completes there.
      // The plant itself is a foreign write into the target's database, so restoring the row cannot repair this world (the target is
      // then refused `TargetOccupied` at Verify): the veto stays, and stays the same.
      steps("a second resume meets the same refusal and moves nothing") {
        val again = w.invoke("resume")
        assertEquals((again.code, again.refusal, again.kind), (1, refused.refusal, refused.kind), again.text)
        assert(w.sourceNow().isInstanceOf[SourceStanding.Frozen])
        assertEquals(w.rootNow()._2, None)
        assertEquals(listing(w.root.path), untouched)
        assertEquals(w.observed, planted)
      }
      steps.finish()
    }}
  }
}

/** Two sources of equal content: the object ids of their spans swapped in the target's stored form. */
final class PostgresToClickHouseFilesTransferExtentSwapTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time: 1,212.1 s; another run 1,101.7 s (host load 14 to 50). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 3645.seconds

  test("equal-content objects of two sources, their ids swapped in the spans, are refused at the extents, nothing is retired, and the refusal stays") {
    timed("extent swap") { inWorld() { w =>
      val steps = new Steps
      val content = UploadFixtures.header(1) ++ UploadFixtures.pi("u1", "s", "user", "equal bytes λ🐎", 1)
      val sessions = w.serving { s =>
        Vector.fill(2)(UploadFixtures.source()).map(identity => s.archive.ingest("a", UploadFixtures.request(identity, 0, content)).sessionId)
      }
      val untouched = listing(w.root.path)
      assertEquals(objectsOf(untouched).size, 2)
      assertEquals(objectsOf(untouched).map(n => Files.readAllBytes(w.root.path.resolve(n)).toVector).distinct.size, 1, "the two objects differ in bytes")
      w.hooks.afterFill = entry => if (entry.next.phase == Phase.Ready) throw TransferFailure(Refusal.Interrupted)
      val cut = w.invoke("run")
      assertEquals((cut.code, cut.unknown), (1, true), cut.text)
      w.hooks.clear()
      val engine = w.f.engine()
      val spans = run(engine.read(_.range(ChronicleKinds.FileSpan.page()(None, 100)))).toVector
      assertEquals(spans.size, 2)
      val Vector(a, b) = spans.sortBy(_.key): @unchecked
      assertNotEquals(a.columns.s1, b.columns.s1)
      run(engine.write { view =>
        view.put(Row(a.kind, a.key, a.body, a.columns.copy(s1 = b.columns.s1)))
        view.put(Row(b.kind, b.key, b.body, b.columns.copy(s1 = a.columns.s1)))
      })
      steps.gate("the swap is read back before the product reads it") {
        val now = run(engine.read(_.range(ChronicleKinds.FileSpan.page()(None, 100)))).toVector.sortBy(_.key)
        assertEquals(now.map(r => r.key -> r.columns.s1), Vector(a.key -> b.columns.s1, b.key -> a.columns.s1))
      }
      val planted = w.observed
      val refused = w.invoke("resume")
      println(s"  STORE'S OWN ANSWER (swapped extent ids): code ${refused.refusal}, kind ${refused.kind}, phase ${refused.phase}")
      steps("the swap is refused, localized and typed; the source stays Frozen, nothing is verified, retired or stamped") {
        assertEquals((refused.code, refused.unknown), (1, false), refused.text)
        assertEquals((refused.refusal, refused.kind, refused.phase), (Some(Refusal.InvalidDensity.toString), Some(Logical.FileExtent.toString), Some("Readback")), refused.text)
        assert(w.sourceNow().isInstanceOf[SourceStanding.Frozen])
        assertEquals(w.rootNow()._2, None)
        assertEquals(w.versions(ClickHouseTransferRows.VerifiedEvent, ClickHouseTransferRows.CompleteEvent), Vector.empty)
        assertEquals(listing(w.root.path), untouched)
        assertEquals(w.observed, planted)
      }
      // As for the parent: the plant is a foreign write, the veto stays, and stays the same.
      steps("a second resume meets the same refusal and moves nothing") {
        val again = w.invoke("resume")
        assertEquals((again.code, again.refusal, again.kind), (1, refused.refusal, refused.kind), again.text)
        assert(w.sourceNow().isInstanceOf[SourceStanding.Frozen])
        assertEquals(w.rootNow()._2, None)
        assertEquals(listing(w.root.path), untouched)
        assertEquals(w.observed, planted)
      }
      steps.finish()
    }}
  }
}

/** The capacity of this store's Files route, measured with the real command: seven objects and eight terminal headers fit
  * together, one more of either is refused `Limit` at Preflight, localized, with the source Frozen and nothing of the target. */
final class PostgresToClickHouseFilesTransferFitTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time: 1,091.1 s; another run 820.9 s (host load 14 to 50). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 3285.seconds

  test("seven objects and eight terminal headers fit together: complete, and served byte for byte") {
    timed("fit") { inWorld() { w =>
      val steps = new Steps
      val (session, whole) = uploads(w, 7, 7)
      counted(w, 7, 8)
      val spans = windows(whole.raw)
      val before = w.serving(s => Vector("a", "b").map(r => r -> seen(s.archive, s.archive, r, session, 1, spans, head = true)))
      val untouched = listing(w.root.path)
      val done = w.invoke("run")
      steps.gate("the command completes") {
        assertEquals((done.code, done.completed, done.refusal), (0, true, None), done.text)
        w.checkedHandoff(untouched)
      }
      steps("the dark entrance serves the seven objects as PostgreSQL answered, and the directory is as it was") {
        val handed = listing(w.root.path)
        w.serve { ready =>
          val now = Vector("a", "b").map(r => r -> seen(ready.native, ready.native.rawStore(64), r, session, 1, spans, head = true))
          assertEquals(now, before)
          assertEquals(listing(w.root.path), handed)
        }
        assertEquals(listing(w.root.path), handed)
      }
      steps.finish()
    }}
  }
}

final class PostgresToClickHouseFilesTransferObjectLimitTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time: 84.9 s; another run 78.4 s (host load 14 to 50). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 255.seconds

  test("eight objects (and eight headers, as the fit) are refused Limit on FileExtent at Preflight: Frozen, no reservation, no product, no stamp") {
    timed("eight objects") { inWorld() { w =>
      val steps = new Steps
      uploads(w, 8, 7)
      counted(w, 8, 8)
      refusedWhole(w, steps, "FileExtent")
      steps.finish()
    }}
  }
}

final class PostgresToClickHouseFilesTransferHeaderLimitTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time: 78.0 s; another run 77.3 s (host load 14 to 50). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 240.seconds

  test("nine terminal headers (and seven objects, as the fit) are refused Limit on TerminalUpload at Preflight: Frozen, no reservation, no product, no stamp") {
    timed("nine headers") { inWorld() { w =>
      val steps = new Steps
      uploads(w, 7, 8)
      counted(w, 7, 9)
      refusedWhole(w, steps, "TerminalUpload")
      steps.finish()
    }}
  }
}
