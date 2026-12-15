package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.TransferCommandBindings.{FilesOpener, FilesPlacement, Native, NativeRequest, Release}
import chronicle.storage.files.{DiskByteFixture, DiskImmutableBytes, FileLayout, ObjectId, RootBinding}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.TransferPairSupport as Pair
import io.circe.Json
import java.nio.file.{Files, LinkOption, Path, StandardCopyOption}
import java.nio.file.attribute.{BasicFileAttributes, PosixFilePermissions}
import java.security.MessageDigest
import java.util.UUID
import ponygirls.clickhouse.{EngineConfig, Engines}
import ponygirls.retrieval.EmbeddingManifest
import chronicle.storage.clickhouse.ImportedFilesObservations as Observations
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The operator command of the store transfer for a file-placed archive, from a real owned PostgreSQL whose upload bytes lie
  * in a real directory to a real owned ClickHouse: `TransferCommand.executeWith` with a test release that registers the
  * ClickHouse Files opener (the shipped release stays empty). Every claim is read back freshly after the command ended; the
  * directory is compared through an independent recursive listing that follows no link (names, device and inode, lengths and
  * digests), before the first failure, after each resume and after success. */
final class PostgresToClickHouseFilesControlTest extends munit.FunSuite {
  // Set by the coordinator at the merge (owner's rule Q626: three times the largest completed time, rounded up to
  // 15 s). The one case completed in 1,553 s, 1,378 s and 1,365 s (14 Dec, host load 42 to 48, 44 to 32, 34 to 33);
  // each resumed invocation seals the frozen source in the runner (109 to 143 s) and once more in the control's
  // replan, inside the first commit (105 s) or the readback (174 s) of that invocation.
  override val munitTimeout = 4665.seconds

  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = load
    val started = System.nanoTime()
    try body finally println(f"files command PostgreSQL+ClickHouse case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }
  private val privateMode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))

  private type Entries = Map[String, (String, Option[(Long, String)])]
  private def listing(dir: Path): Entries = Using.resource(Files.walk(dir)) { walk =>
    walk.iterator().asScala.map { p =>
      val attributes = Files.readAttributes(p, classOf[BasicFileAttributes], LinkOption.NOFOLLOW_LINKS)
      val content = Option.when(attributes.isRegularFile)(attributes.size -> java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p))))
      dir.relativize(p).toString -> (String.valueOf(attributes.fileKey()) -> content)
    }.toMap
  }

  /** What a case wants the real importer to do at a step of the run; the importer itself is the one the opener made. */
  /** The longest each kind of unit took, in milliseconds: what a unit of the control costs on this host. */
  private val longest = scala.collection.mutable.Map.empty[String, Long]
  private final class Hooks {
    @volatile var afterCommit: (ImportUnit, JournalEntry) => Unit = (_, _) => ()
    @volatile var beforeVerify: () => Unit = () => ()
    @volatile var afterVerify: () => Unit = () => ()
    @volatile var beforeComplete: () => Unit = () => ()
  }
  private final class Tap(base: StoreImport, hooks: Hooks) extends StoreImport {
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] = base.preflight(reservation, manifest, source)
    def reserve(admission: Admission): IO[TargetStanding] = base.reserve(admission)
    def journal(reservation: Reservation): IO[Progress] = base.journal(reservation)
    def committed(reservation: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = base.committed(reservation, sequence)
    private def measured[A](name: String)(work: IO[A]): IO[A] = work.timed.map { (took, result) =>
      longest.synchronized { longest(name) = longest.getOrElse(name, 0L).max(took.toMillis) }
      result
    }
    def commit(unit: ImportUnit): IO[JournalEntry] = measured("commit")(base.commit(unit)).flatTap(entry => IO(hooks.afterCommit(unit, entry)))
    def fill(reservation: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] = measured("fill")(base.fill(reservation, progress, bounds))
    def disable(cancelling: Cancelling): IO[Disabled] = base.disable(cancelling)
    def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = base.negativeDecision(id)
    def verifyAt(reservation: Reservation, witness: ReadbackWitness): IO[Verified] =
      IO.blocking(hooks.beforeVerify()) *> measured("verifyAt")(base.verifyAt(reservation, witness)).flatTap(_ => IO.blocking(hooks.afterVerify()))
    def complete(verified: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] =
      IO.blocking(hooks.beforeComplete()) *> base.complete(verified, retirement, root)
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = measured("readback")(base.exporting(bounds)(work))
  }

  private final case class Ran(code: Int, out: List[String], err: List[String]) {
    private def refusedLine: List[String] = err.find(_.contains(" refused code=")).toList.flatMap(_.split(" ").toList)
    private def token(name: String): Option[String] = refusedLine.find(_.startsWith(name + "=")).map(_.drop(name.length + 1))
    def refusal: Option[String] = token("code")
    def kind: Option[String] = token("kind")
    def text: String = (out ++ err).mkString("\n")
  }

  private final class World(val cfg: Config, val db: Database, val f: ClickHouseFixture, val dir: Path, val root: DiskByteFixture.Root) {
    val scratch: Path = Files.createDirectory(dir.resolve("transfer"), privateMode)
    val inputs = Pair.inputs(cfg, db)
    val archive: UUID = run(new PostgresTransferFence(db, inputs.binding).standing) match {
      case SourceStanding.Active(a) => a
      case other => throw new AssertionError(s"the fresh archive is not Active: $other")
    }
    val pin: RootBinding = { val b = root.reserve(archive); root.adopt(b); b }
    val id: FreezeId = FreezeId(UUID.randomUUID())
    val hooks = new Hooks
    val opens = new java.util.concurrent.atomic.AtomicInteger(0)

    private def pinJson: Json = Json.obj("version" -> Json.fromInt(pin.version), "archive" -> Json.fromString(pin.archive.toString),
      "nonce" -> Json.fromString(pin.nonce.toString), "device" -> Json.fromLong(pin.device), "inode" -> Json.fromLong(pin.inode))
    def json: Json = {
      val place = Json.obj("files" -> Json.obj("directory" -> Json.fromString(root.path.toString), "pin" -> pinJson))
      val transfer = Json.obj("sourceArchive" -> Json.fromString(archive.toString), "scratchDirectory" -> Json.fromString(scratch.toString),
        "sourcePlacement" -> place, "targetPlacement" -> place)
      val endpoint = f.db.endpoint
      val target = Json.obj("url" -> Json.fromString(endpoint.uri.toString), "database" -> Json.fromString(endpoint.database),
        "user" -> Json.fromString(endpoint.user))
      val named = endpoint.passwordFile.fold(target)(p => target.mapObject(_.add("passwordFile", Json.fromString(p.toString))))
      val base = TransferCommandTestInputs.without(TransferCommandTestInputs.settings(cfg, archive, scratch), "mongodb")
      TransferCommandTestInputs.put(TransferCommandTestInputs.put(base, "transfer", transfer), "clickhouse", named)
    }
    def spec(mode: String): TransferCommandConfig.Spec =
      TransferCommandConfig.parse(TransferCommandConfig.arguments(TransferCommandTestInputs.invocation("config.json", mode, id)), json)
    /** The command's own authority over this deployment: what it freezes with, and what the target's run is bound to. */
    lazy val authority: TransferCommandBindings.Authority =
      run(TransferCommandBindings.source(spec("run"), TransferCommandBindings.select(spec("run"))).use(s => IO.pure(s.authority)))
    val checkScratch: Path => Path = p => TransferCommandBindings.checkedScratchWithin(dir, p)

    val opener: FilesOpener = new FilesOpener {
      def open(target: TransferCommandConfig.Target, request: NativeRequest, files: FilesPlacement): Resource[IO, Native] =
        ClickHouseCommandEndpoint.filesOpener.open(target, request, files).map { native =>
          opens.incrementAndGet()
          new Native(native.observed, new Tap(native.importer, hooks))
        }
    }
    val release: Release = Release(None, None, clickhouseFiles = Some(opener))

    def invoke(mode: String): Ran = {
      val path = dir.resolve("config.json")
      Files.writeString(path, json.noSpaces)
      val out, err = ListBuffer.empty[String]
      val marks = ListBuffer.empty[(String, Long)]
      val started = System.nanoTime()
      val code = run(TransferCommand.executeWith(TransferCommandTestInputs.invocation(path.toString, mode, id), release, IO.pure(false),
        line => IO { out.synchronized { out += line }; () },
        line => IO { err.synchronized { err += line; line.split(" phase=").lift(1).foreach(p => marks += (p.takeWhile(_ != '(') -> System.nanoTime())) }; () },
        checkScratch, _ => root.location))
      val ended = System.nanoTime()
      // The seconds from each reported phase to the next, summed by phase name, in the order of first appearance.
      val spans = marks.toList.zip(marks.toList.drop(1).map(_._2) :+ ended).map { case ((phase, at), next) => phase -> (next - at) / 1e9 }
      val totals = spans.groupMapReduce(_._1)(_._2)(_ + _)
      println(f"  command '$mode' exit ${code.code} in ${(ended - started) / 1e9}%.1f s (load $load): " +
        spans.map(_._1).distinct.map(phase => f"$phase ${totals(phase)}%.1f").mkString(", "))
      longest.synchronized { println(s"    longest unit so far (ms): ${longest.toList.sorted.mkString(", ")}") }
      Ran(code.code, out.toList, err.toList)
    }

    /** Whole and part-wise content, written through the checked source lease as a serving process would. */
    def ingest(): Unit = {
      val bindings = inputs.binding.copy(placement = Placement.Files(pin))
      val first = UploadFixtures.header(1) ++ UploadFixtures.pi("u1", "s", "user", "question λ🐎", 1)
      val second = UploadFixtures.pi("a1", "u1", "assistant", "answer 🐎", 2)
      val third = UploadFixtures.pi("u2", "a1", "user", "continue é", 3)
      run(PostgresFileWrites.openSource(root.location, pin, db, bindings).use(external => IO.blocking {
        Using.resource(new Database(cfg, db.profiles)) { sessions =>
          val gate = new PostgresFilePlacement.Gate(sessions)
          val archive = external.archive(db, cfg, RevisionLayoutPolicy.Epochs, RawStream.Policy.production, logstage.IzLogger(), gate)
          val uploads = external.uploads(db, cfg, UploadPolicy.production, gate)
          val identity = UploadFixtures.source()
          archive.ingest("a", UploadFixtures.request(identity, 0, first))
          val upload = uploads.open("a", UploadFixtures.declaration(identity, 1, first ++ second ++ third, Some(first))).uploadId
          UploadFixtures.send(uploads, "a", upload, UploadFixtures.part(0, second))
          UploadFixtures.send(uploads, "a", upload, UploadFixtures.part(1, third))
          uploads.commit("a", upload)
        }
      }))
    }

    def sourceNow(): SourceStanding =
      Using.resource(new Database(cfg, db.profiles))(d => run(new PostgresTransferFence(d, authority.bindings).standing))
    /** The target's standing, read by a fresh importer of the entrance that observes (it holds no loan). */
    def targetNow(): TargetStanding = {
      val b = authority.bindings
      run(ClickHouseTransfer.resource(EngineConfig.production(f.db.endpoint), authority.declaration, Placement.Files(pin), b.accountKeyIdentity,
        b.adoption, b.policy, Bounds.Production, authority.defaultIndexing.enabled).use(_.standing(Some(id))))
    }
    def successor(): Resource[IO, ClickHouseFilePlacement] = {
      val b = authority.bindings
      ClickHouseSuccessorRoot.resource(EngineConfig.production(f.db.endpoint), authority.declaration, b.accountKeyIdentity, b.adoption, b.policy,
        Bounds.Production, authority.defaultIndexing.enabled, root.location, pin)
    }
    /** The config as the command resolved it from the file it was given: what its authority was derived from. */
    lazy val resolved: Config = spec("run").source.embedding match {
      case EmbeddingBlock.Declared(embedding) => spec("run").source.resolved(EmbeddingManifest(EmbeddingSpaceDescriptor.from(embedding), None))
      case _ => cfg
    }
    private def settings: EngineConfig = EngineConfig.production(f.db.endpoint)
    private def observed = (Observations.listing(root.path), Observations.image(f.db))
    /** Before the completion neither the successor's resource nor the dark entrance of the Files import (its probe, which every
      * start needs first) admits anything, whatever the directory holds (a surplus object, the hand-off stamp): each refuses
      * by its type from what the DATABASE says, before a directory is opened (the command may hold the directory's lock at the
      * very moment: it is not what refuses), and the directory and the database are as they were. */
    def refusedBeforeComplete(): Unit = {
      val before = observed
      assertEquals(intercept[TransferFailure](run(successor().use(_ => IO.unit))).code, Refusal.RootAuthority)
      assertEquals(intercept[DomainError](run(ClickHouseImportedFilesStart.probe(settings))).code,
        ClickHouseSelectedFailures.importedAnswer(ClickHouseImportedStoreStart.Reason.Standing).code)
      assertEquals(observed, before)
      assertEquals(recoveryRows, 0L)
    }
    /** After the completion: the dark entrance starts the import on the directory it inherited, twice; the recovery scan of the
      * admitted storage claims, unlinks and moves nothing, and a purge of the inherited sources finishes and unlinks exactly the
      * files that their postings name. */
    def admitted(inherited: Map[String, Long]): Unit = {
      val config = resolved
      val before = observed
      val owners = Observations.versions(f.db, Observations.Ownership)
      val probed = run(ClickHouseImportedFilesStart.probe(settings))
      assertEquals(observed, before)
      def serve[A](use: ClickHouseDeclaredBootstrap.Ready => A): A = {
        val current = run(ClickHouseImportedFilesStart.probe(settings))
        assertEquals(current.occurrence, probed.occurrence)
        run(ClickHouseImportedFilesStart.start(settings, config, EmbeddingResolution.declared(config, Some(current.adoption)), current, Bounds.Production,
          pin, root.location).use(ready => IO.blocking(use(ready))))
      }
      var sources = Set.empty[UUID]
      serve { ready =>
        val placement = ready.native.filePlacement.get
        // Admission reads the directory and writes none of it.
        assertEquals(Observations.listing(root.path), before._1)
        val entries = ready.native.reading(view => view.range(ChronicleKinds.FileObject.page()(None, 1000)).map(ClickHouseFileRows.entry(placement.binding, _)))
        assertEquals(entries.map(_.id).toSet, inherited.keySet.map(name => ObjectId.fromHex(name.split('/').last)))
        assert(entries.forall(_.disposition == ClickHouseFileRows.Disposition.Named), "every inherited object is named by the import")
        sources = entries.flatMap(_.owner.map(_.source)).toSet
        inherited.foreach { (name, length) =>
          val id = ObjectId.fromHex(name.split('/').last)
          assertEquals(placement.bytes.read(id, 0, length.toInt).toVector, Files.readAllBytes(root.path.resolve(name)).toVector)
        }
        // The head's own read of a session that the import named: the first revision is a prefix of the second.
        sources.foreach { source =>
          val first = ready.native.rawStore(64).raw("a", source, Some(1)).files
          val last = ready.native.rawStore(64).raw("a", source, None).files
          assert(first.nonEmpty && last.nonEmpty && last.head.content.startsWith(first.head.content), "the inherited files are read through their revisions")
        }
        // Every populated shard, walked by the real scan of the admitted storage: no scope is entered.
        val recovery = new ClickHouseFileRecovery(ready.native, placement)
        before._1.keys.filter(_.matches(FileLayout.Objects + "/[0-9a-f]{2}")).foreach(shard => assertEquals(recovery.scan(chronicle.storage.files.Shard(Integer.parseInt(shard.split('/').last, 16)), None), None))
        assertEquals(observed._1, before._1)
        assertEquals(Observations.versions(f.db, Observations.Ownership), owners)
        assertEquals(recoveryRows, 0L)
      }
      assertEquals(observed._1, before._1)
      // A second admission, which purges every inherited source, and maintenance, which sweeps uploads: the purges finish, and
      // exactly the files that the sources' postings name (read before) leave the directory; the rows are an ordinary store's.
      assert(sources.nonEmpty)
      var named = Set.empty[String]
      serve { ready =>
        named = sources.flatMap(source => ready.native.reading(view => view.range(ChronicleKinds.FileOwned.page(source)(None, 1000)).map(ClickHouseFileRows.ownedId(source, _))))
          .map(id => root.path.relativize(DiskByteFixture.finalPath(root.path, id)).toString).toSet
        assertEquals(named, inherited.keySet)
        sources.foreach(source => assert(ready.native.mutations.mutate("a")(_.purge(source))))
        (1 to 3).foreach { _ =>
          run(ready.native.maintenance.deletePurged)
          run(ready.native.maintenance.sweepUploads)
        }
        val binding = ready.native.filePlacement.get.binding
        val finished = ready.native.reading(view => view.range(ChronicleKinds.FileObject.page()(None, 1000)).map(ClickHouseFileRows.entry(binding, _)))
        assertEquals(finished.map(_.id).toSet, named.map(name => ObjectId.fromHex(name.split('/').last)))
        assert(finished.forall(_.disposition == ClickHouseFileRows.Disposition.Erased), "every inherited object is an erased fence")
        assertEquals(ready.native.reading(view => (view.range(ChronicleKinds.FileOwned.page()(None, 1000)).size, view.range(ChronicleKinds.PurgeQ.page()(None, 1000)).size)), (0, 0))
      }
      assertEquals(observed._1, before._1 -- named)
      assertEquals(recoveryRows, 0L)
      // The head is later than the completion's and the import starts a third time.
      serve(_ => ())
      assertEquals(observed._1, before._1 -- named)
    }
    def recoveryRows: Long = f.db.rows(s"SELECT count() AS n FROM control WHERE deleted = 0 AND kind IN ('${ChronicleKinds.FileObserved.name}', '${ChronicleKinds.FileOrphan.name}')")
      .head.whole("n")
  }

  test("the real command carries a file-placed archive over: a cut, a refused verification on an unnamed object, a fresh resume and the hand-off; the directory is only ever added the hand-off") {
    timed("command") { Pair.postgres { cfg => Pair.started(cfg) { db => ClickHouseFixture { f => TransferCommandTestInputs.scratch { dir =>
      try DiskByteFixture.unbound { root =>
        val w = new World(cfg, db, f, dir, root)
        w.ingest()
        val untouched = listing(root.path)
        val objects = untouched.collect { case (name, (_, Some((length, _)))) if name.startsWith(FileLayout.Objects + "/") && name.split('/').last.matches("[0-9a-f]{32}") => name -> length }
        assert(objects.size >= 3, s"the writers put their bytes in the directory: $objects")
        assert(w.sourceNow() == SourceStanding.Active(w.archive))

        // 1. A cut after the third unit: the first copy carried the root with its receipt; nothing of the directory changed.
        w.hooks.afterCommit = (unit, _) => if (unit.expected.sequence.value == 2L) throw TransferFailure(Refusal.Interrupted)
        val cut = w.invoke("run")
        // The cut is an unknown outcome of the unit in progress, and is said so: neither a refusal nor a success.
        assertEquals((cut.code, cut.err.exists(_.contains("interrupted status=unknown")), cut.refusal), (1, true, None), cut.text)
        assertEquals(listing(root.path), untouched)
        assert(w.sourceNow().isInstanceOf[SourceStanding.Frozen])
        w.targetNow() match {
          case TargetStanding.Reserved(r, progress) => assertEquals((r.placement, progress.sequence.value), (Placement.Files(w.pin): Placement, 3L))
          case other => fail(s"not Reserved: $other")
        }
        assertEquals(f.db.rows(s"SELECT count() AS n FROM control WHERE deleted = 0 AND kind = '${ChronicleKinds.FileRoot.name}'").head.whole("n"), 1L)
        println("  step 1 held: the cut left the directory as it was, the source Frozen and one root with the first receipt")

        // 2. A fresh resume carries the copy, the link and the fill, and reads back; a surplus object that no extent names
        //    is put in the directory as verification begins. Nothing is verified, retired, stamped, ticketed or erased.
        w.hooks.afterCommit = (_, _) => ()
        val existing = objects.keys.head
        val original = root.path.resolve(existing)
        val twin = ObjectId.fromHex(original.getFileName.toString)
        val surplus = original.resolveSibling(ObjectId(twin.high ^ 1L, twin.low ^ 0x5a5aL).hex)
        w.hooks.beforeVerify = () => { Files.copy(original, surplus, StandardCopyOption.COPY_ATTRIBUTES); w.refusedBeforeComplete() }
        val held = w.invoke("resume")
        assertEquals((held.code, held.refusal, held.kind), (1, Some("UnnamedErasePending"), Some("FileExtent")), held.text)
        val planted = listing(root.path)
        assertEquals(planted.keySet, untouched.keySet + root.path.relativize(surplus).toString)
        assertEquals(planted - root.path.relativize(surplus).toString, untouched)
        assert(w.sourceNow().isInstanceOf[SourceStanding.Frozen])
        w.targetNow() match {
          case TargetStanding.Reserved(_, progress) => assertEquals(progress.phase, Phase.Ready)
          case other => fail(s"not Ready: $other")
        }
        assertEquals(w.recoveryRows, 0L)
        w.refusedBeforeComplete()
        println("  step 2 held: a surplus object refused the verification typed; nothing was verified, retired, stamped, ticketed or erased")

        // 3. The unnamed object goes (this test's own file); a fresh resume verifies on the real inventory and completes.
        Files.delete(surplus)
        w.hooks.beforeVerify = () => ()
        w.hooks.afterVerify = () => w.refusedBeforeComplete()
        w.hooks.beforeComplete = () => w.refusedBeforeComplete()
        assertEquals(listing(root.path), untouched)
        val done = w.invoke("resume")
        assertEquals((done.code, done.out.exists(_.contains(" completed ")), done.refusal), (0, true, None), done.text)
        val finished = listing(root.path)
        val added = finished.keySet -- untouched.keySet
        assertEquals(added.size, 1)
        assert(added.head.startsWith(".handoff-"), added.head)
        // The only addition is the exact hard link to the marker: the same device and inode.
        assertEquals(finished(added.head)._1, untouched(FileLayout.Marker)._1)
        assertEquals(finished - added.head, untouched)
        println("  step 3 held: completed; the only addition to the directory is the hard link of the hand-off")

        // 4. Read back freshly: the source retired, the target Complete with this directory's hand-off, and the successor
        //    recognizes the run that was imported and reads what it inherited.
        assert(w.sourceNow().isInstanceOf[SourceStanding.Retired])
        w.targetNow() match {
          case TargetStanding.Complete(c) => assertEquals(c.handoff.map(_.root), Some(w.pin))
          case other => fail(s"not Complete: $other")
        }
        assertEquals(w.recoveryRows, 0L)
        run(w.successor().use(placement => IO.blocking {
          objects.foreach { (name, length) =>
            val id = ObjectId.fromHex(name.split('/').last)
            assertEquals(placement.bytes.read(id, 0, length.toInt).toVector, Files.readAllBytes(root.path.resolve(name)).toVector)
          }
        }))
        w.admitted(objects)
        println("  step 4 (admission) held: the dark entrance started the import twice and a third time after a purge; no scan claimed or unlinked an inherited file, and the purges finished and unlinked exactly the files that their postings name")
        println("  step 4 held: the source Retired, the target Complete with this hand-off, no recovery row, the successor reads what it inherited")
      } finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.filter(_ != dir).foreach(Files.delete))
    }}}}}
  }
}
