package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.Wire
import chronicle.api.{IngestRequest, Message, RawFile, UploadPhase}
import chronicle.plugins.StoreLaunch
import chronicle.storage.files.{BoundedBlocks, CandidatePage, Cursor as DiskCursor, DiskByteFixture, DiskImmutableBytes, ImmutableBytes, ObjectId,
  OwnerIdentity, OwnerScope, RootBinding, Sha256, Shard}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.Manifest.IndexPolicy
import chronicle.storage.transfer.Fixtures as F
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import org.bson.BsonDocument
import ponygirls.mongodb.{ServerSuite, Stored, TestDatabase}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestSource}
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The physical erase of an inherited directory, by runs on a real private directory.
  *
  * A completed Files import (the product importer, over a real directory) is served through the dark entrance
  * `MongoSelectedStore.launchImportedFiles` with the operator's own binding, which lends the REAL bytes. An explicit
  * `deletePurged` and an upload `sweepUploads` on that handle therefore unlink files of the inherited directory. Here each
  * destructive call is judged by two independent no-follow listings of the directory taken immediately around it, with the
  * expected names captured from the stored ownership rows BEFORE the call (and, for the inherited objects, from the importer's
  * own list of what it put): the directory must lose exactly those names and every other entry must be equal in type, device,
  * inode, link count, length and digest. An unrelated final that the test creates after the transfer must stay, and no
  * ownership row may name it. The same workflow is run on an ordinary MongoDB store over a real directory and the two are
  * compared by role, with generated identities normalized. A release and a second serving close each run. */
final class MongoImportedFilesMaintenanceTest extends ServerSuite {
  import TransferCommandBindings.{FilesPlacement, NativeRequest, RootLoan}
  import ImportedFilesObservations.*

  // PROVISIONAL (ruling F, 15 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout: Duration = 5.minutes

  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private val production = Bounds.Production
  private def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"imported Files maintenance case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }
  private val privateDirectory = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))

  // ---- the deployment and the import (the importer's own composition over a real directory) ----------------------------------

  /** One deployment: its key file, its trusted authority and its owner. */
  private final class Deployment(val key: Path) {
    Files.writeString(key, "A" * 43)
    Files.setPosixFilePermissions(key, PosixFilePermissions.fromString("rw-------"))
    private val base = Product.config()
    val config: Config = base.copy(users = base.users.take(1).map(_.copy(admin = true)), accounts = Some(AccountsConfig(true, Some(key.toString),
      SignupConfig(true, false, AccountsConfig.defaultMaxUsers), EnrollmentConfig(false, AccountsConfig.defaultEnrollmentTtlSeconds), None, Nil)))
    val manifest: EmbeddingManifest = EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding), None)
    val adopted: AdoptedManifest = AdoptedManifest(manifest, ManifestSource.Declared, F.now)
    val trusted: TransferCommandBindings.Authority = TransferCommandBindings.authority(config, adopted)
    val owner: String = trusted.declaration.users.head.id
  }

  /** The directory, as the family's own fixtures have it: a bound root, its objects, its paged inventory. */
  private final class Disk(val dir: DiskByteFixture.Root, val root: RootBinding, val disk: DiskImmutableBytes) {
    val inventory: PostgresTransferRoot.RootInventory = new PostgresTransferRoot.RootInventory {
      def shards(): Vector[Shard] = if (!Files.exists(dir.path.resolve("objects"))) Vector.empty else Using.resource(Files.list(dir.path.resolve("objects"))) { list =>
        list.iterator().asScala.map(p => Shard(Integer.parseInt(p.getFileName.toString, 16))).toVector
      }
      def page(shard: Shard, after: Option[DiskCursor], limit: Int): CandidatePage = disk.candidates(shard, after, limit)
    }
    def put(data: Array[Byte]): ObjectId = {
      val token = MongoFilePlacement.fresh(OwnerIdentity(UUID.randomUUID(), OwnerScope.Writer, UUID.randomUUID()))
      disk.withStaging(token)(disk.put(token, BoundedBlocks(data.length.toLong, None, data.grouped(ImmutableBytes.MaxBlockBytes)))).id
    }
  }

  /** The command's loan: it works only while the runner holds its exclusion. */
  private final class Loan(disk: Disk, source: StoreRetirement) extends RootLoan {
    @volatile var held = false
    private def denied[A]: IO[A] = IO.raiseError(TransferFailure(Refusal.RootAuthority))
    def borrowing[A](use: (PostgresTransferPreparation.RootBorrow, PostgresTransferRoot.RootInventory) => IO[A]): IO[A] = IO.defer {
      if (!held) denied
      else {
        val live = new AtomicBoolean(true)
        val check = IO(if (!held || !live.get()) throw TransferFailure(Refusal.RootAuthority))
        val lent = PostgresTransferPreparation.RootBorrow(PostgresFrozenTransferArchiveFiles.RootBytes(disk.root, disk.disk), check)
        (check *> use(lent, disk.inventory) <* check).guarantee(IO(live.set(false)))
      }
    }
    def reading[A](bounds: Bounds)(use: ExportView => IO[A]): IO[A] = IO.defer(if (!held) denied else source.exporting(bounds)(use))
    def holding[A](work: IO[A]): IO[A] = IO { held = true } *> work.guarantee(IO { held = false })
  }

  /** The in-memory source, with the hand-off that a Files completion requires: the one derived from the binding and the retirement. */
  private final class Derived(base: StoreRetirement, pin: RootBinding) extends StoreRetirement {
    def terminalEvidence(id: FreezeId): IO[SourceTerminalEvidence] = base.terminalEvidence(id).map { seen =>
      seen.standing match {
        case SourceStanding.Retired(r) => seen.copy(handoff = Some(RootAuthority.handoff(pin, r)))
        case _ => seen
      }
    }
    def finishPreparation(decision: TransferTerminal): IO[Unit] = base.finishPreparation(decision)
    def standing: IO[SourceStanding] = base.standing
    def freeze(request: FreezeRequest): IO[Frozen] = base.freeze(request)
    def beginCancel(id: FreezeId): IO[Cancelling] = base.beginCancel(id)
    def thaw(cancelling: Cancelling, disabled: Disabled, reclaim: Option[RootReclaim]): IO[SourceStanding] = base.thaw(cancelling, disabled, reclaim)
    def retire(reservation: Reservation, verified: Verified): IO[Retirement] = base.retire(reservation, verified)
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = base.exporting(bounds)(work)
  }

  private def datum(json: io.circe.Json): Value = Value.SemanticJson(json)
  private def ref(bytes: Bytes): ValueRef = ValueRef(bytes.size.toLong, Digest.hash(bytes))

  /** One legacy session whose single file is the given objects in order, written by hand from what the directory holds, with its
    * search head. The objects are put on the real directory by the directory's own writer. */
  private def archive(disk: Disk, owner: String, tag: String, objects: Vector[Array[Byte]]): (Vector[Record], Map[ObjectId, Bytes], UUID) = {
    val rows = Vector.newBuilder[Record]
    val held = Map.newBuilder[ObjectId, Bytes]
    val source = UploadFixtures.source()
    val id = RevisionId(UUID.randomUUID(), 1)
    val old = ArchiveOrigin.Legacy(id)
    val message = Message(s"old-$tag", None, "user", s"legacy body $tag", None, 0)
    val data: Bytes = objects.flatMap(_.toVector)
    val text = new String(data.toArray, UTF_8)
    val request = UploadFixtures.request(source, 0, UploadFixtures.Content(List("{}"), List(message)))
      .copy(files = List(RawFile(s"file-$tag.txt", Wire.hash(text), text)))
    val json = Wire.encode(IngestRequest.codecJson, request).mapObject(_.remove("messages").remove("files"))
    rows ++= Vector(Record.Source(id.session, owner, Uploads.sourceKey(source), 1, None, false), Record.Origin(old, id.session, None, 1, 0),
      Record.Revision(id, UUID.randomUUID(), old, Some(request.digest), datum(json), None, 1, 1),
      Record.Message(old, 0, message.id, datum(Wire.encode(Message.codecJson, message))))
    val file = FileId(old, 0)
    rows += Record.RevisionFile(id, 0, file, s"file-$tag.txt", ref(data))
    rows += Record.File(file, ref(data))
    var at = 0L
    objects.foreach { chunk =>
      val part: Bytes = chunk.toVector
      val stored = disk.put(chunk)
      held += stored -> part
      rows += Record.FileExtent(file, at, stored, 0L, part.size.toLong, Digest.hash(part), disk.root)
      at += part.size
    }
    val projected = MongoTransferSearchHeadsRows.projection(id.session, 1, owner, request, None)
    val searchId = MongoTransferSearchHeadsRows.index(id.session, 1)
    val described = MongoTransferSearchHeadsRows.description(projected)
    rows ++= Vector(
      Record.IndexExpectation(MongoTransferSearchHeadsRows.namespace, id.session, 0L, true, Some(owner), None, None, IndexPolicy.Install, Some(searchId), Some(described)),
      Record.IndexInstallation(searchId, 0L, None, None, projected.owners.toVector, projected.admissionOwner, InstallationState.Installed,
        projected.chunks.size, Digest.parse(MongoTransferSearchHeadsRows.progress(projected).digest), described, None, LexicalRule.id, None)) ++
      projected.chunks.zipWithIndex.map((c, slot) => MongoTransferSearchHeadsRows.piece(searchId, slot, c, owner))
    (rows.result(), held.result(), id.session)
  }

  /** The inherited sessions and the names the importer put for each: what the import hands over. */
  private final case class Inherited(session: UUID, content: String, names: Set[String])

  /** The real import of a file-placed archive of two sessions into the database, completed and stamped. The exclusive handle the
    * import needs is closed before `complete` returns: nothing of this import holds the directory afterwards. */
  private final class Import(val db: TestDatabase, val dir: DiskByteFixture.Root, val d: Deployment) {
    val archiveId: UUID = UUID.randomUUID()
    val id: FreezeId = FreezeId(UUID.randomUUID())
    val pin: RootBinding = { val reserved = dir.reserve(archiveId); dir.adopt(reserved); reserved }
    val target: TransferCommandConfig.Target = TransferCommandConfig.Target.Mongo(db.endpoint, 3.seconds)

    def complete(sessions: Vector[(String, Vector[Array[Byte]])]): Vector[Inherited] = {
      val opened = dir.openExclusive(pin)
      var inherited = Vector.empty[Inherited]
      val done = try {
        val disk = new Disk(dir, pin, opened)
        val header = d.trusted.bindings.header(PostgresLifecycle.searchFillSchema._2, archiveId, id, Instant.EPOCH).copy(placement = Placement.Files(pin))
        val admitted = for { namespace <- Vector(SessionProjection.headsNamespace, SessionProjection.piecesNamespace); user <- d.trusted.declaration.users if user.enabled }
          yield Record.AdmissionAccount(namespace, user.id): Record
        val seeded = MongoTransferRegistryImportFixtures.basic(d.config)
        val built = sessions.map((tag, objects) => (tag, objects, archive(disk, d.owner, tag, objects)))
        inherited = built.map { (_, objects, made) =>
          Inherited(made._3, new String(objects.flatMap(_.toVector).toArray, UTF_8), made._2.keySet.map(_.hex))
        }
        val seed = seeded.copy(header = header, records = seeded.records ++ admitted ++ built.flatMap(_._3._1) ++
          Vector(MongoTransferRegistryImportFixtures.adoption(d.manifest, ManifestSource.Declared, 1L, F.now)), objects = built.map(_._3._2).foldLeft(Map.empty[ObjectId, Bytes])(_ ++ _))
        run(F.memory(seed, F.Options()).use { pair =>
          val source: StoreRetirement = new Derived(pair.source, pin)
          val loan = new Loan(disk, source)
          val roots: StoreRootTransfer = new StoreRootTransfer {
            def exclusively[B](asked: FreezeRequest)(work: RootTransferView => IO[B]): IO[B] =
              pair.roots.exclusively(asked) { view =>
                loan.holding(work(new RootTransferView {
                  def root: RootBinding = view.root
                  def requireUnchanged: IO[Unit] = view.requireUnchanged
                  def reclaim(cancelling: Cancelling, disabled: Disabled): IO[RootReclaim] = view.reclaim(cancelling, disabled)
                  def handoff(retirement: Retirement): IO[RootHandoff] = view.handoff(retirement).as(RootAuthority.handoff(view.root, retirement))
                }))
              }
          }
          MongoCommandEndpoint.filesOpener.open(target, new NativeRequest(d.trusted, archiveId, id, None, production), new FilesPlacement(pin, loan)).use { native =>
            val asked = FreezeRequest(id, native.observed.identity, Placement.Files(pin))
            new StoreMigration(source, native.importer, Some(roots), archiveId, asked, production, IO.pure(false), _ => IO.unit).run.attempt
          }
        }) match {
          case Right(StoreMigration.Result.Finished(complete)) => complete
          case other => throw new AssertionError(s"expected Finished, got $other")
        }
      } finally opened.close()
      dir.publishHandoff(pin, Sha256(RootAuthority.handoffDigest(pin, done.retirement).hex))
      inherited
    }
  }

  // ---- serving ---------------------------------------------------------------------------------------------------------------

  /** One store under test: a database, its directory and the entrance that serves it. */
  private final case class Arena(label: String, db: TestDatabase, dir: Path, d: Deployment, launch: () => StoreLaunch)

  private def observe(launch: StoreLaunch): StoreLaunch.Observation = run(launch.waited.use(identity))
  /** One serving: observe, resolve on the declaration, start, hand the served store to `body`, release. */
  private def serving[A](a: Arena)(body: MongoSelectedStore => A): A = {
    val observed = observe(a.launch())
    val resolution = EmbeddingResolution.declared(a.d.config, observed.saved)
    run(observed.resolve(resolution).serving(a.d.config, EmbeddingIdentity.declared(resolution, _ => ())).start
      .use(started => IO.blocking(body(started.value.asInstanceOf[MongoSelectedStore]))))
  }

  private val question = UploadFixtures.header(1) ++ UploadFixtures.pi("u1", "s", "user", "a question", 1)
  private val delta = UploadFixtures.pi("a1", "u1", "assistant", "an answer", 2)
  private val answered = question ++ delta
  private val endedContent = UploadFixtures.header(1) ++ UploadFixtures.pi("b1", "s", "user", "an ended question", 1)
  private val liveContent = UploadFixtures.header(1) ++ UploadFixtures.pi("l1", "s", "user", "a live question", 1)

  /** A session read through the handle: its files' contents, or the code that refuses it. */
  private def read(served: MongoSelectedStore, owner: String, session: UUID): Either[String, List[String]] =
    try Right(served.storage.raws(1 << 20).raw(owner, session, None).files.map(_.content))
    catch { case refused: DomainError => Left(refused.code) }

  // ---- what the database holds (read by the fixture's own client, never by the product) ------------------------------------

  private val extentCollections = MongoExtentRows.collections.map(_.name)
  private val attemptsName = chronicle.storage.mongodb.UploadRows.attempts.name
  private val queueName = chronicle.storage.mongodb.PurgedSources.queue.name
  private val cursorsName = chronicle.storage.mongodb.MongoExternalFileRows.purges.name
  private val sourcesName = chronicle.storage.mongodb.Sources.collection.name
  /** The collections that carry the ownership and the debt of the directory's files. */
  private val debtCollections: Vector[String] =
    (extentCollections ++ Vector(attemptsName, chronicle.storage.mongodb.UploadRows.parts.name, queueName, cursorsName, sourcesName)).distinct
  private def debt(db: TestDatabase): Map[String, Vector[BsonDocument]] = debtCollections.map(name => name -> db.rows(name)).toMap
  /** The rows of the debt collections that mention one of `ids`, for the neighbours that no call may touch. */
  private def mentioning(db: TestDatabase, ids: Set[String]): Map[String, Vector[BsonDocument]] =
    debtCollections.map(name => name -> db.rows(name).filter(row => { val json = row.toJson; ids.exists(json.contains) })).toMap

  private final case class Obj(hex: String, source: String, tail: String, state: String, proof: Int, claim: Option[String])
  private def objectRows(db: TestDatabase): Vector[Obj] = db.rows(MongoExtentRows.Objects.name).map { row =>
    val s = Stored(MongoExtentRows.Objects.name, row)
    Obj(s.id, s.text("source"), s.text("tail"), s.text("state"), s.bytes("proof").length, s.textOption("claim"))
  }
  private final case class TailRow(id: String, source: String, scope: String, owner: String, state: String, clean: Long, end: Long)
  private def tailRows(db: TestDatabase): Vector[TailRow] = db.rows(MongoExtentRows.Tails.name).map { row =>
    val s = Stored(MongoExtentRows.Tails.name, row)
    TailRow(s.id, s.text("source"), s.text("scope"), s.text("owner"), s.text("state"), s.long("clean"), s.long("end"))
  }
  private final case class AttemptRow(id: String, source: String, phase: String, cleaned: Boolean)
  private def attemptRows(db: TestDatabase): Vector[AttemptRow] = db.rows(attemptsName).map { row =>
    val s = Stored(attemptsName, row)
    AttemptRow(s.id, s.text("source"), s.text("phase"), s.flag("cleaned"))
  }
  private def markedSources(db: TestDatabase): Set[String] = db.rows(queueName).map(row => Stored(queueName, row).id).toSet

  /** The finals that a `deletePurged` pass is entitled to remove: those of the objects of a source that is in the purge queue. */
  private def purgedNames(db: TestDatabase): Set[String] = {
    val marked = markedSources(db)
    objectRows(db).filter(o => o.state != "Erased" && marked(o.source)).map(_.hex).toSet
  }
  /** The finals that a `sweepUploads` pass is entitled to remove: the objects of the private tail of an attempt that ended and was not cleaned. */
  private def endedNames(db: TestDatabase): Set[String] = {
    val dead = attemptRows(db).filter(a => a.phase != UploadPhase.Open.toString && !a.cleaned).map(_.id).toSet
    val tails = tailRows(db).filter(t => t.scope == OwnerScope.Attempt.toString && dead(t.owner)).map(_.id).toSet
    objectRows(db).filter(o => o.state != "Erased" && tails(o.tail)).map(_.hex).toSet
  }

  /** The live logical projection of the file rows by role, with generated identities normalized away: for each role and kind of
    * row, the set of normalized states the rows are in. */
  private def shape(db: TestDatabase, roles: Map[String, String]): Map[String, Set[String]] = {
    val facts = Vector.newBuilder[(String, String)]
    def note(source: String, kind: String, tuple: String): Unit = roles.get(source).foreach(role => facts += ((s"$role/$kind", tuple)))
    db.rows(sourcesName).foreach { row => val s = Stored(sourcesName, row); note(s.id, "source", s"tombstone=${s.flag("tombstone")}") }
    db.rows(queueName).foreach(row => note(Stored(queueName, row).id, "queue", "marked"))
    db.rows(cursorsName).foreach { row => val s = Stored(cursorsName, row); note(s.id, "cursor", s"epochsDone=${s.flag("epochsDone")} done=${s.flag("done")}") }
    db.rows(MongoExtentRows.Epochs.name).foreach { row =>
      val s = Stored(MongoExtentRows.Epochs.name, row)
      note(s.text("source"), "epoch", s"published=${s.flag("published")} retired=${s.flag("retired")}")
    }
    tailRows(db).foreach(t => note(t.source, "tail", s"scope=${t.scope} state=${t.state} cleaned=${t.clean == t.end}"))
    objectRows(db).foreach(o => note(o.source, "object", s"state=${o.state} proofEmpty=${o.proof == 0} claimed=${o.claim.nonEmpty}"))
    attemptRows(db).foreach(a => note(a.source, "attempt", s"phase=${a.phase} cleaned=${a.cleaned}"))
    Vector(MongoExtentRows.Segments, MongoExtentRows.Slots, MongoExtentRows.Generations).foreach { collection =>
      db.rows(collection.name).foreach(row => note(Stored(collection.name, row).id.take(36), collection.name, "present"))
    }
    facts.result().groupMap(_._1)(_._2).view.mapValues(_.toSet).toMap
  }

  // ---- the destructive call and its two listings -----------------------------------------------------------------------------

  /** What one step did: the names it removed, by role, and the projection after it. */
  private final case class CallRecord(name: String, removed: Map[String, Int], shape: Map[String, Set[String]])
  /** The unrelated final the test made after the transfer, and its entry as the first listing saw it. */
  private final case class Unowned(hex: String, entry: Entry)

  private def path(hex: String): String = s"objects/${hex.take(2)}/$hex"
  private val finals = "objects/[0-9a-f]{2}/[0-9a-f]{32}"

  private final class Watch(a: Arena, val roles: Map[String, String], unowned: Unowned, var safe: Set[String]) {
    val records = Vector.newBuilder[CallRecord]

    /** The directory holds exactly the finals that the ownership rows name and the one unowned final, each a regular file of one link. */
    def ledger(listed: Vector[Entry], rows: Vector[Obj], context: String): Unit = {
      val named = rows.filter(_.state != "Erased").map(_.hex).toSet
      val files = listed.filter(e => e._1.matches(finals)).map(e => (e._1.split('/').last, e._2, e._5)).toSet
      assertEquals(files, (named + unowned.hex).map(hex => (hex, "file", 1L)), s"$context: the finals of the directory are the ticketed ones and the unowned one")
      assertEquals(rows.filter(_.state == "Claimed"), Vector.empty[Obj], s"$context: no ticket is left claimed")
    }

    /** One destructive call. The expected names are captured from the rows BEFORE the first listing and the call; `oracle`, where the
      * names are known by another way, must be the same set. */
    def call(name: String, oracle: Option[Set[String]] = None)(predict: => Set[String])(act: => Unit): Unit = {
      val expected = predict
      oracle.foreach(known => assertEquals(expected, known, s"$name: the rows' prediction and the importer's own names"))
      val before = listing(a.dir)
      val rowsBefore = objectRows(a.db)
      val keptBefore = mentioning(a.db, safe)
      ledger(before, rowsBefore, s"$name (before)")
      val names = expected.map(path)
      names.foreach { n =>
        assertEquals(before.find(_._1 == n).map(e => (e._2, e._5)), Some(("file", 1L)), s"$name: $n is a regular final of one link when the call begins")
      }
      act
      val after = listing(a.dir)
      assertEquals(after, before.filterNot(e => names(e._1)), s"$name: the directory lost exactly the expected names and every other entry is equal")
      assertEquals(after.find(_._1 == path(unowned.hex)), Some(unowned.entry), s"$name: the unowned final stays as it was")
      val rowsAfter = objectRows(a.db)
      val byHex = rowsAfter.map(o => o.hex -> o).toMap
      assertEquals(rowsAfter.map(_.hex).toSet.diff(rowsBefore.map(_.hex).toSet), Set.empty[String], s"$name: no ownership row was made")
      rowsBefore.foreach { o =>
        if (expected(o.hex)) byHex.get(o.hex).foreach(n => assertEquals((n.state, n.proof), ("Erased", 0), s"$name: ${o.hex} is erased with an empty proof"))
        else if (o.state != "Erased") assertEquals(byHex.get(o.hex), Some(o), s"$name: the row of an untouched final is as it was")
      }
      ledger(after, rowsAfter, s"$name (after)")
      assert(!debtCollections.exists(c => a.db.rows(c).exists(_.toJson.contains(unowned.hex))), s"$name: a row names the unowned final")
      assertEquals(mentioning(a.db, safe), keptBefore, s"$name: the rows of the neighbours are as they were")
      val removed = expected.toVector.map(h => roles.getOrElse(rowsBefore.find(_.hex == h).get.source, "?")).groupBy(identity).view.mapValues(_.size).toMap
      println(s"  ${a.label} '$name': removed ${expected.size} names by role $removed")
      records += CallRecord(name, removed, shape(a.db, roles))
    }
  }

  // ---- the rehearsal on one handle ----------------------------------------------------------------------------------------------

  /** What is inherited (or, on the ordinary store, written first): the session the workflow purges first, the survivor, their contents,
    * and the importer's own names of the first's objects where there is an importer. */
  private final case class Cast(first: UUID, firstContent: List[String], survivor: UUID, survivorContent: List[String], oracle: Option[Set[String]])
  private final case class Outcome(watch: Watch, dirAtEnd: Vector[Entry], debtAtEnd: Map[String, Vector[BsonDocument]], ended: UUID, live: UUID, neighbor: UUID, later: UUID, firstRefusal: Left[String, List[String]], laterRefusal: Left[String, List[String]],
      endedState: (UploadPhase, Int))

  private def refused(found: Either[String, List[String]], what: String): Left[String, List[String]] = found match {
    case Left(code) => Left(code)
    case Right(contents) => throw new AssertionError(s"$what is still served: $contents")
  }

  private final class Rehearsal(a: Arena, cast: Cast, served: MongoSelectedStore) {
    private val owner = a.d.owner
    private val uploads = served.storage.uploads(a.d.config, UploadPolicy.production)
    private def state(id: UUID): (UploadPhase, Int) = { val s = uploads.status(owner, id); (s.phase, s.receivedParts) }
    private def attempted(content: UploadFixtures.Content): UUID = {
      val id = uploads.open(owner, UploadFixtures.declaration(UploadFixtures.source(), 0, content, None)).uploadId
      UploadFixtures.send(uploads, owner, id, UploadFixtures.part(0, content))
      id
    }
    private def attemptSource(id: UUID): String = attemptRows(a.db).find(_.id == id.toString).getOrElse(throw new AssertionError(s"no attempt row for $id")).source

    // Written through this handle: a neighbour that no call may touch; a source that is purged later and whose upload attempt holds
    // a private part; an attempt that ends with an accepted private part; an attempt that stays live with one.
    private val neighbor = served.storage.ingest(owner, UploadFixtures.request(UploadFixtures.source(), 0, answered)).sessionId
    private val identityX = UploadFixtures.source()
    private val later = served.storage.ingest(owner, UploadFixtures.request(identityX, 0, question)).sessionId
    private val partial = uploads.open(owner, UploadFixtures.declaration(identityX, 1, answered, Some(question))).uploadId
    UploadFixtures.send(uploads, owner, partial, UploadFixtures.part(0, delta))
    private val ended = attempted(endedContent)
    private val live = attempted(liveContent)

    def rehearse(): Outcome = {
      assertEquals(attemptSource(partial), later.toString, "the attempt on the later source is the source's own")
      val roles = Map(cast.first.toString -> "first", later.toString -> "later", attemptSource(ended) -> "ended", neighbor.toString -> "neighbor",
        attemptSource(live) -> "live", cast.survivor.toString -> "survivor")
      assertEquals(roles.size, 6, "six distinct sources")
      // The neighbours' rows are frozen for every call; the first session's too, until its purge is marked.
      val safe = Set(neighbor.toString, cast.survivor.toString, attemptSource(live), live.toString, cast.first.toString)
      def rowsOf(role: String, kind: String): Set[String] = shape(a.db, roles).getOrElse(s"$role/$kind", Set.empty[String])
      val erased = "state=Erased proofEmpty=true claimed=true"
      val named = "state=Named proofEmpty=false claimed=false"
      /** The durable shape of a finished erase of `role`: its objects Erased with an empty proof, its source still a tombstone, its purge cursor
        * (if it is kept) finished, and no marker left in the queue. */
      def finishedPurge(role: String): Unit = {
        assertEquals(rowsOf(role, "object"), Set(erased), s"the objects of the $role role are erased")
        assertEquals(rowsOf(role, "source"), Set("tombstone=true"), s"the $role source stays a tombstone")
        assertEquals(rowsOf(role, "cursor"), Set("epochsDone=true done=true"), s"the purge cursor of the $role role is finished")
        assert(rowsOf(role, "tail").forall(_.endsWith("cleaned=true")), s"every tail of the $role role is cleaned to its end: ${rowsOf(role, "tail")}")
        assertEquals(markedSources(a.db), Set.empty[String], s"the $role marker is completed")
      }
      def holds(step: String): Unit = {
        Vector("survivor", "neighbor", "live").foreach(role => assertEquals(rowsOf(role, "object"), Set(named), s"$step: the $role objects are named"))
        assertEquals(read(served, owner, cast.survivor), Right(cast.survivorContent), s"$step: the survivor is served byte for byte")
        assertEquals(read(served, owner, neighbor), Right(List(answered.raw)), s"$step: the neighbour is served")
        assertEquals(state(live), (UploadPhase.Open, 1), s"$step: the live attempt keeps its part")
      }
      assertEquals(read(served, owner, cast.first), Right(cast.firstContent), "the first session is served before any call")
      holds("before any call")

      // The unrelated final: a real regular file of the service's mode in an existing shard of the first session's objects, made after the
      // transfer, and read back.
      val firstObjects = objectRows(a.db).filter(o => roles.get(o.source).contains("first"))
      assert(firstObjects.nonEmpty, "the first session has object rows")
      val shard = firstObjects.head.hex.take(2)
      val hex = shard + UUID.randomUUID().toString.replace("-", "").take(30)
      val bytes = s"unowned ${UUID.randomUUID()}".getBytes(UTF_8)
      val unownedPath = a.dir.resolve("objects").resolve(shard).resolve(hex)
      Files.createFile(unownedPath, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
      Files.write(unownedPath, bytes)
      assertEquals(Files.readAllBytes(unownedPath).toVector, bytes.toVector, "the unowned final reads back")
      val entry = listing(a.dir).find(_._1 == path(hex)).getOrElse(throw new AssertionError("the unowned final is not listed"))
      assertEquals((entry._2, entry._5, entry._6), ("file", 1L, bytes.length.toLong))
      val watch = new Watch(a, roles, Unowned(hex, entry), safe)
      assert(objectRows(a.db).forall(_.hex != hex), "no ownership row names the unowned final")

      def deletePurged(): Unit = run(served.storage.maintenance.deletePurged)
      def sweep(): Unit = run(served.storage.maintenance.sweepUploads)
      def purge(id: UUID): Unit = assert(served.storage.mutations.mutate(owner)(_.purge(id)), s"purge of $id")

      // An abort, and the marks of a purge, are row changes: nothing is unlinked.
      watch.call("abort of an attempt with an accepted private part")(Set.empty)(uploads.abort(owner, ended))
      assertEquals(state(ended)._1, UploadPhase.Aborted)
      // The sweep alone: the one due part goes; no committed revision (the inherited first session included) loses a name.
      assertEquals(purgedNames(a.db), Set.empty[String], "nothing is marked purged when the sweep runs")
      watch.call("sweepUploads: the ended private part")(endedNames(a.db))(sweep())
      assertEquals(rowsOf("ended", "object"), Set(erased), "the ended part's object is erased")
      assertEquals(rowsOf("ended", "attempt"), Set("phase=Aborted cleaned=true"), "the ended attempt is cleaned and its history retained")
      holds("after the sweep"); assertEquals(read(served, owner, cast.first), Right(cast.firstContent), "the sweep left the first session served")
      val endedState = state(ended)

      watch.safe = watch.safe - cast.first.toString
      watch.call("purge of the first session: the mark")(Set.empty)(purge(cast.first))
      watch.call("deletePurged: the first session", cast.oracle)(purgedNames(a.db))(deletePurged())
      finishedPurge("first")
      val firstRefusal = refused(read(served, owner, cast.first), "the purged first session")
      holds("after the first purge")

      watch.call("purge of the later source: the mark, which aborts its attempt")(Set.empty)(purge(later))
      watch.call("deletePurged: the later source and its aborted part")(purgedNames(a.db))(deletePurged())
      val laterRefusal = refused(read(served, owner, later), "the purged later source")
      finishedPurge("later")
      assertEquals(rowsOf("later", "attempt"), Set("phase=Aborted cleaned=true"), "the later source's attempt is aborted and cleaned")
      holds("after the later purge")

      watch.call("sweepUploads again: nothing is due")(endedNames(a.db))(sweep())
      watch.call("deletePurged again: nothing is queued")(purgedNames(a.db))(deletePurged())
      holds("after the repeated passes")
      assertEquals(state(ended), endedState, "the ended attempt answers as it did after its sweep")
      Outcome(watch, listing(a.dir), debt(a.db), ended, live, neighbor, later, firstRefusal, laterRefusal, endedState)
    }
  }

  /** Release was done: serve AGAIN and read through the second handle. Still purged, the survivor and the neighbour served, the listing and the
    * rows of the debt equal to what the first handle left, nothing resurrected by the maintenance passes, and the live attempt commits. */
  private def afterRestart(a: Arena, cast: Cast, out: Outcome): Unit = {
    // Across the release itself: what the first handle left at its end is what the directory and the rows hold after it.
    val dirAfter = listing(a.dir)
    val debtAfter = debt(a.db)
    assertEquals(dirAfter, out.dirAtEnd, "the release changed the directory")
    assertEquals(debtAfter, out.debtAtEnd, "the release changed the ownership and debt rows")
    val owner = a.d.owner
    serving(a) { served =>
      assertEquals(listing(a.dir), dirAfter, "the second serving left the directory as it was")
      assertEquals(debt(a.db), debtAfter, "the second serving left the ownership and the debt rows as they were")
      assertEquals(read(served, owner, cast.first), out.firstRefusal, "after the restart the first session is still purged")
      assertEquals(read(served, owner, out.later), out.laterRefusal, "after the restart the later source is still purged")
      assertEquals(read(served, owner, cast.survivor), Right(cast.survivorContent), "after the restart the survivor is served byte for byte")
      assertEquals(read(served, owner, out.neighbor), Right(List(answered.raw)), "after the restart the neighbour is served")
      val uploads = served.storage.uploads(a.d.config, UploadPolicy.production)
      def state(id: UUID): (UploadPhase, Int) = { val s = uploads.status(owner, id); (s.phase, s.receivedParts) }
      assertEquals(state(out.live), (UploadPhase.Open, 1), "after the restart the live attempt keeps its part")
      assertEquals(state(out.ended), out.endedState, "after the restart the ended attempt answers as before")
      assertEquals(markedSources(a.db), Set.empty[String], "no purge debt is resurrected")
      out.watch.call("restart: deletePurged")(purgedNames(a.db))(run(served.storage.maintenance.deletePurged))
      out.watch.call("restart: sweepUploads")(endedNames(a.db))(run(served.storage.maintenance.sweepUploads))
      assertEquals(debt(a.db), debtAfter, "the passes of the second handle changed no row of the debt")
      // The live attempt commits through the second handle, and its bytes are served from the directory; a sweep leaves the committed part.
      val receipt = uploads.commit(owner, out.live)
      assertEquals(read(served, owner, receipt.sessionId), Right(List(liveContent.raw)), "the live attempt's part, committed after the restart, is served")
      out.watch.call("restart: sweepUploads after a commit")(endedNames(a.db))(run(served.storage.maintenance.sweepUploads))
      assertEquals(read(served, owner, receipt.sessionId), Right(List(liveContent.raw)), "a sweep left the committed upload served")
      assertEquals(read(served, owner, cast.survivor), Right(cast.survivorContent), "the survivor is served at the end")
    }
  }

  private def exercise(a: Arena)(casting: MongoSelectedStore => Cast): Vector[CallRecord] = {
    val (cast, out) = serving(a) { served =>
      val made = casting(served)
      (made, new Rehearsal(a, made, served).rehearse())
    }
    afterRestart(a, cast, out)
    out.watch.records.result()
  }

  private var imported: Option[Vector[CallRecord]] = None
  private var ordinary: Option[Vector[CallRecord]] = None

  database.test("an imported directory: a purge and a sweep unlink exactly the ticketed finals, an unowned final stays, and a second serving finds nothing resurrected") { db =>
    timed("import") { MongoSelectedFixture.directory { base =>
      val deployment = new Deployment(base.resolve("key"))
      val dir = DiskByteFixture.Root(base, Files.createDirectory(base.resolve("root"), privateDirectory))
      val world = new Import(db, dir, deployment)
      val made = world.complete(Vector(
        "first" -> Vector("first-object-0001".getBytes(UTF_8), "first-object-0002".getBytes(UTF_8)),
        "survivor" -> Vector("survivor-object-1".getBytes(UTF_8), "survivor-object-2".getBytes(UTF_8))))
      val settings = NativeStoreSettings.Mongo(db.endpoint, 30.seconds, NativeStoreSettings.Placement.OnDisk(dir.path))
      val arena = Arena("import", db, dir.path, deployment, () => MongoSelectedStore.launchImportedFiles(settings, world.pin, production))
      val cast = Cast(made(0).session, List(made(0).content), made(1).session, List(made(1).content), Some(made(0).names))
      imported = Some(exercise(arena)(_ => cast))
    } }
  }

  database.test("an ordinary MongoDB store over a real directory: the same workflow removes the same names and leaves the same rows") { db =>
    timed("ordinary") { MongoSelectedFixture.directory { base =>
      val deployment = new Deployment(base.resolve("key"))
      val path = MongoSelectedFixture.disk(base, "root")
      val settings = NativeStoreSettings.Mongo(db.endpoint, 30.seconds, NativeStoreSettings.Placement.OnDisk(path))
      val arena = Arena("ordinary", db, path, deployment, () => MongoSelectedStore.launch(settings))
      ordinary = Some(exercise(arena) { served =>
        val owner = deployment.owner
        val identity = UploadFixtures.source()
        served.storage.ingest(owner, UploadFixtures.request(identity, 0, question))
        val first = served.storage.ingest(owner, UploadFixtures.request(identity, 1, answered)).sessionId
        val surviving = UploadFixtures.header(1) ++ UploadFixtures.pi("s1", "s", "user", "a survivor question", 1)
        val survivor = served.storage.ingest(owner, UploadFixtures.request(UploadFixtures.source(), 0, surviving)).sessionId
        Cast(first, List(answered.raw), survivor, List(surviving.raw), None)
      })
    } }
  }

  database.test("the imported directory and the ordinary store remove the same names by role and leave the same live rows, identities normalized") { _ =>
    val ours = imported.getOrElse(fail("the imported run did not finish"))
    val theirs = ordinary.getOrElse(fail("the ordinary run did not finish"))
    assertEquals(ours.map(_.name), theirs.map(_.name))
    ours.zip(theirs).foreach { (i, o) =>
      assertEquals(i.removed, o.removed, s"${i.name}: the names removed, by role")
      assertEquals(i.shape, o.shape, s"${i.name}: the live rows, by role and kind (the inherited roles included)")
    }
    // What was compared is not empty: every role that the workflow touched has rows of the kinds that carry the debt.
    val last = ours.last.shape
    Vector("first", "later", "ended", "neighbor", "live").foreach(role => assert(last.contains(s"$role/object"), s"the $role role has object rows"))
    Vector("neighbor/tail", "neighbor/epoch", "live/tail", "live/attempt").foreach(key => assert(last.contains(key), s"the compared rows include $key"))
    println(s"  rows compared at the end, by role and kind: ${last.toVector.sortBy(_._1).mkString("; ")}")
  }
}
