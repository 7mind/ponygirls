package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.TransferCommandBindings.Release
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.TransferPairSupport
import io.circe.Json
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import org.bson.BsonDocument
import ponygirls.mongodb.{MongoInventory, MongoLimits, ServerSuite, TestDatabase}
import ponygirls.retrieval.EmbeddingManifest
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The checked reopen of a completed Store import ([[MongoImportedStoreStart]]) after a REAL transfer: a real owned
  * PostgreSQL archive moved to a real owned MongoDB by `TransferCommand.execute` (the test release registers MongoDB's
  * opener; the shipped entrance stays closed). The independent evidence is the source's own Retired standing in the other
  * database, which names the same reservation, verification and retirement as the target's stored decision. */
final class PostgresToMongoImportedStoreStartTest extends ServerSuite {
  // One case: completed in 54.7 s at a host load of 36 to 53 and in 46.0 s on an earlier run, on 14 December 2026.
  // Three times the larger, rounded up to 15 s (Q626). Set by the coordinator.
  override val munitTimeout = 165.seconds

  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def loadavg: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = loadavg; val started = System.nanoTime()
    try body finally println(f"imported MongoDB store pair case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $loadavg")
  }

  // The default composition over a store, built without the genesis that `MongoTransfer.open` prepares (the required reader).
  private val reader: MongoImportedStoreStart.Reader = (store, endpoint, deployment, bounds) =>
    new MongoTransfer(store, endpoint, deployment, bounds, MongoTransfer.Seam.none, Vector(new MongoTransferRegistryImport(bounds),
      new MongoTransferArchiveImport(bounds), new MongoTransferWorkImport(bounds), new MongoTransferPublicationImport(bounds),
      new MongoTransferSearchAdmission(bounds).configured(deployment)), None)

  private type Image = (Vector[BsonDocument], Vector[(String, String, BsonDocument, Vector[BsonDocument], Option[UUID], Vector[BsonDocument])])
  private def image(db: TestDatabase): Image = {
    val observed = MongoInventory.read(db.endpoint, MongoLimits.production)
    (observed.headRows, observed.objects.map(o => (o.name, o.kind, o.options, o.indexes, o.uuid, db.rows(o.name))).sortBy(_._1))
  }

  private final class World(val mongo: TestDatabase, val config: Config, val db: Database, val dir: Path) {
    val scratch: Path = Files.createDirectory(dir.resolve("transfer"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
    val archive: UUID = run(new PostgresTransferFence(db, TransferPairSupport.inputs(config, db).binding).standing) match {
      case SourceStanding.Active(a) => a
      case other => throw new AssertionError(s"the fresh archive is not Active: $other")
    }
    val id: FreezeId = FreezeId(UUID.randomUUID())
    private val stop = new AtomicBoolean(false)

    private def json: Json = TransferCommandTestInputs.put(TransferCommandTestInputs.settings(config, archive, scratch), "mongodb",
      Json.obj("url" -> Json.fromString(mongo.endpoint.uri), "database" -> Json.fromString(mongo.endpoint.database)))
    private def spec(mode: String): TransferCommandConfig.Spec =
      TransferCommandConfig.parse(TransferCommandConfig.arguments(TransferCommandTestInputs.invocation("config.json", mode, id)), json)
    val authority: TransferCommandBindings.Authority = run(TransferCommandBindings.source(spec("run")).use(s => IO.pure(s.authority)))
    /** The configuration exactly as the command resolved it from its file: the independent input of the start. */
    val resolved: Config = spec("run").source.resolved(EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding), None))

    private val checkScratch: Path => Path = {
      val production = try { TransferCommandBindings.checkedScratch(scratch); true } catch { case TransferCommandConfig.Invalid(_) => false }
      if (production) TransferCommandBindings.checkedScratch else (p: Path) => TransferCommandBindings.checkedScratchWithin(dir, p)
    }

    def invoke(mode: String): Int = {
      val path = dir.resolve("config.json")
      Files.writeString(path, json.noSpaces)
      val lines = ListBuffer.empty[String]
      run(TransferCommand.execute(TransferCommandTestInputs.invocation(path.toString, mode, id), Release(Some(MongoCommandEndpoint.opener), None), IO(stop.get()),
        _ => IO.unit, line => IO { lines.synchronized { lines += line }; () }, checkScratch)).code
    }
    def sourceNow(): SourceStanding =
      Using.resource(new Database(config, IndexProfileCatalog.current(config)))(d => run(new PostgresTransferFence(d, authority.bindings).standing))

    def settings(configured: Config = resolved): MongoSearchReady.Settings =
      MongoSearchReady.Settings(mongo.endpoint, configured, ServerSuite.Limits, Limits.production, MongoSearchReady.Placement.Native)
    def probe(): MongoImportedStoreStart.Probe = run(MongoImportedStoreStart.probe(mongo.endpoint, ServerSuite.Limits))
    def start(probed: MongoImportedStoreStart.Probe, configured: Config = resolved, bounds: Bounds = Bounds.Production) =
      MongoImportedStoreStart.start(settings(configured), EmbeddingResolution.declared(configured, Some(probed.adoption)), probed, bounds, reader)
  }

  private def inWorld[A](mongo: TestDatabase)(use: World => A): A =
    TransferPairSupport.postgres { config =>
      TransferPairSupport.started(config) { db =>
        val parent = Files.createDirectories(TransferCommandTestInputs.path.resolve("m13a").resolve("scratch"))
        val dir = Files.createTempDirectory(parent, "imported-start-", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        try use(new World(mongo, config, db, dir))
        finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.toVector).foreach(Files.delete)
      }
    }

  database.test("a real PostgreSQL archive moved to MongoDB is probed and started; the source's retirement names the same decision") { mongo =>
    timed("real transfer, probe, start, write, start") { inWorld(mongo) { w =>
      assertEquals(w.invoke("run"), 0)
      val retired = w.sourceNow() match {
        case SourceStanding.Retired(r) => r
        case other => throw new AssertionError(s"the source is not Retired: $other")
      }
      val completed = image(mongo)
      val probed = w.probe()
      assertEquals(image(mongo), completed)

      val done = run(w.start(probed).use(ready => IO.blocking {
        assertEquals(ready.installed, None)
        ready.completed
      }))
      // The other database's own evidence: the source retired this very reservation, verification and transition.
      assertEquals(done.retirement, retired)
      assertEquals(done.verified, retired.verified)
      assertEquals(done.handoff, None)
      assertEquals(image(mongo), completed)

      // An independent product write follows the completion; the same completion is started again, at a later head.
      val before = mongo.store().read(_.head)
      mongo.store().write { unit => unit.admit(1L, 1L); Epochs.secure(unit, 1) }
      assert(mongo.store().read(_.head) > before)
      val served = image(mongo)
      assertEquals(w.probe().occurrence, probed.occurrence)
      assertEquals(run(w.start(probed).use(ready => IO.pure(ready.completed))), done)
      assertEquals(image(mongo), served)

      // Trusted inputs that differ from the import's are refused by type, and nothing moves.
      def declared(configured: Config = w.resolved, bounds: Bounds = Bounds.Production): Unit = {
        val failed = intercept[MongoImportedStoreStart.Refused](run(w.start(probed, configured, bounds).use(_ => IO(fail("a handle was delivered")))))
        assertEquals(failed.reason, MongoImportedStoreStart.Reason.Declaration)
        assertEquals(image(mongo), served)
      }
      declared(w.resolved.copy(indexingPolicy = w.resolved.indexingPolicy.copy(defaultEnabled = !w.resolved.indexingPolicy.defaultEnabled)))
      declared(bounds = Bounds(Bounds.Production.records / 2, Bounds.Production.bytes))
    } }
  }
  // The selected launcher over the same real pair: the whole process-side path (observe, resolve, serve) over a completed Store import.
  private def launched(mongo: TestDatabase) = MongoSelectedStore.launch(NativeStoreSettings.Mongo(mongo.endpoint, 30.seconds, NativeStoreSettings.Placement.InStore))

  database.test("the selected launcher delivers a serving graph for a real completed import, and the source's retirement is unchanged") { mongo =>
    timed("selected launcher over the real pair") { inWorld(mongo) { w =>
      assertEquals(w.invoke("run"), 0)
      val retired = w.sourceNow() match {
        case SourceStanding.Retired(r) => r
        case other => throw new AssertionError(s"the source is not Retired: $other")
      }
      val control = mongo.rows(MongoTransferJournal.control.name)
      val occurrence = w.probe().occurrence
      val observed = run(launched(mongo).waited.use(identity))
      val resolution = EmbeddingResolution.declared(w.resolved, observed.saved)
      val open = observed.resolve(resolution)
      val started = run(open.serving(w.resolved, EmbeddingIdentity.declared(resolution, _ => ())).start.use(started => IO.blocking {
        // The one handle serves the imported archive: the counters it reads are the ones the import wrote.
        started.value.asInstanceOf[MongoSelectedStore].storage.security()
        started.lines
      }))
      assert(started.nonEmpty)
      // The first serving installed the joined search: the strict reopen of the database now finds its receipt, for the adoption the import carries.
      val saved = mongo.store().read(MongoSearchStartup.savedOn)
      val chosen = saved.resolve(EmbeddingResolution.declared(w.resolved, saved.adoption))
      assertEquals(mongo.store().read(unit => MongoSearchStartup.reopenOn(unit, chosen, IndexProfileCatalog.current(w.resolved))).adoption, observed.saved.get)
      assertEquals(w.probe().occurrence, occurrence)
      // The completed import is as the transfer left it, and the source is still the retirement of the same decision.
      assertEquals(mongo.rows(MongoTransferJournal.control.name), control)
      assertEquals(w.sourceNow(), SourceStanding.Retired(retired))
    } }
  }
}
