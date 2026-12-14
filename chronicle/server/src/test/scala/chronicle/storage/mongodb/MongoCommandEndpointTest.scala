package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.time.Instant
import java.util.UUID
import ponygirls.mongodb.{MongoInventory, MongoLimits, ServerSuite}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestSource}
import scala.concurrent.duration.*
import scala.util.Using

final class MongoCommandEndpointTest extends ServerSuite {
  import TransferCommandBindings.*
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private val limits = MongoLimits.production

  database.test("genesis opens; an exact reservation reopens read-only, a foreign collection does not") { db =>
    val config = Product.config()
    val adoption = AdoptedManifest(EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding), None), ManifestSource.Declared, Instant.EPOCH)
    val trusted = authority(config, adoption)
    val archive = UUID.randomUUID()
    val id = FreezeId(UUID.randomUUID())
    val bounds = Bounds.Production
    val first = new NativeRequest(trusted, archive, id, None, bounds)
    def seen(request: NativeRequest) = MongoCommandEndpoint.inspect(db.endpoint, 3.seconds, request).use(IO.pure)
    val empty = run(seen(first))
    val genesis = MongoInventory.read(db.endpoint, limits)
    assert(genesis.pristine)
    assert(genesis.objects == genesis.runtime.toVector)
    val header = trusted.bindings.header(PostgresLifecycle.searchFillSchema._2, archive, id, Instant.EPOCH)
    val frozen = Frozen(FreezeRequest(id, empty.identity, Placement.Store), header)
    val resumed = new NativeRequest(trusted, archive, id, Some(frozen), bounds)
    val deployment = MongoTransfer.Deployment(Set(header.sourceLayout), header.deployment, header.accountKeyIdentity,
      header.adoption, header.policy, trusted.declaration.users, trusted.keyId, trusted.defaultIndexing.enabled, trusted.declaration.profiles)
    val rows = Vector(Record.Epochs(1, 1))
    val source = Fixtures.frozenSlice(frozen, Map(Kind.Epochs -> rows), (_, after, _) => IO {
      assert(after.isEmpty)
      Page(rows, None)
    }, IO.unit)
    run(MongoTransfer.open(db.endpoint, limits, deployment, bounds).use { importer => for {
      manifest <- source.exporting(bounds)(ExportView.scan(_, bounds))
      admission <- source.exporting(bounds)(importer.preflight(Reservation(frozen, manifest.root), manifest, _))
      standing <- importer.reserve(admission)
      _ <- IO(assert(standing.isInstanceOf[TargetStanding.Reserved]))
    } yield () })
    // The exact reservation is delivered after a read-only check; nothing was written to see it.
    val reserved = MongoInventory.read(db.endpoint, limits)
    val reopened = run(seen(resumed))
    assertEquals(reopened.identity, empty.identity)
    assert(reopened.standing.isInstanceOf[TargetStanding.Reserved])
    assertEquals(MongoInventory.read(db.endpoint, limits).headRows, reserved.headRows)
    val live = run(MongoCommandEndpoint.open(db.endpoint, 3.seconds, resumed).use { native =>
      val importer = native.importer.asInstanceOf[MongoTransfer]
      native.observed.standing match {
        case TargetStanding.Reserved(r, p) => for {
          again <- importer.checkedReopen(r, p)
          // A saved progress that is not the one the standing has is a changed target, not a reopen.
          moved <- importer.checkedReopen(r, Progress(Sequence(p.sequence.value + 1), p.phase)).attempt
        } yield (native.observed.standing, Some(again), moved)
        case other => IO.raiseError(new AssertionError(s"expected Reserved, got $other"))
      }
    })
    assertEquals[Any, Any](live._2.map(_._1), Some(empty.identity))
    assertEquals[Any, Any](live._2.map(_._2), Some(live._1))
    assert(live._3.swap.exists { case e: TransferFailure => e.code == Refusal.TargetChanged; case _ => false })
    db.create("unrelated", com.mongodb.client.model.Collation.builder().locale("simple").build())
    val before = MongoInventory.read(db.endpoint, limits)
    assertEquals(intercept[TransferFailure](run(seen(resumed))).code, Refusal.TargetOccupied)
    val after = MongoInventory.read(db.endpoint, limits)
    assertEquals(after.headRows, before.headRows)
    assertEquals(after.objects.map(_.name).sorted, before.objects.map(_.name).sorted)
    Using.resource(com.mongodb.client.MongoClients.create(db.endpoint.uri))(_.getDatabase(db.name).drop())
    val replacement = run(seen(first))
    assertNotEquals(replacement.identity, empty.identity)
    assertEquals(intercept[TransferFailure](run(seen(resumed))).code, Refusal.TargetChanged)
    assert(MongoInventory.read(db.endpoint, limits).pristine)
  }

  private def load: String = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"command MongoDB case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }

  /** The configured deployment, a key file whose key the fixture's account rows were sealed with, a seed under the
    * header that deployment produces, and a runner that stops before the source retires. */
  private final class Imported(val trusted: Authority, val archive: UUID, val id: FreezeId, val pair: Fixtures.Pair,
    val importer: MongoTransfer, val asked: FreezeRequest) {
    def request(frozen: Option[Frozen]): NativeRequest = new NativeRequest(trusted, archive, id, frozen, Bounds.Production)
    def runner(notice: StoreMigration.Notice => IO[Unit]): StoreMigration =
      new StoreMigration(pair.source, importer, None, archive, asked, Bounds.Production, IO.pure(false), notice)
    def frozen: IO[Frozen] = pair.source.standing.map {
      case SourceStanding.Frozen(f) => f
      case SourceStanding.Retired(r) => r.reservation.frozen
      case other => throw new AssertionError(s"unexpected source $other")
    }
  }
  private def imported[A](db: ponygirls.mongodb.TestDatabase)(use: Imported => IO[A]): A = {
    val dir = java.nio.file.Files.createTempDirectory("chronicle-command-key-")
    val key = dir.resolve("key")
    try {
      java.nio.file.Files.writeString(key, "A" * 43)
      java.nio.file.Files.setPosixFilePermissions(key, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
      val base = Product.config()
      val config = base.copy(users = base.users.take(1).map(_.copy(admin = true)), accounts = Some(AccountsConfig(true, Some(key.toString), SignupConfig(true, false, AccountsConfig.defaultMaxUsers),
        EnrollmentConfig(false, AccountsConfig.defaultEnrollmentTtlSeconds), None, Nil)))
      val adoption = AdoptedManifest(EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding), None), ManifestSource.Declared, Instant.EPOCH)
      val trusted = authority(config, adoption)
      val archive = UUID.randomUUID()
      val id = FreezeId(UUID.randomUUID())
      val header = trusted.bindings.header(PostgresLifecycle.searchFillSchema._2, archive, id, Instant.EPOCH)
      val admitted = for { namespace <- Vector(SessionProjection.headsNamespace, SessionProjection.piecesNamespace); user <- trusted.declaration.users if user.enabled }
        yield Record.AdmissionAccount(namespace, user.id): Record
      val basic = MongoTransferRegistryImportFixtures.basic(config)
      val seed = basic.copy(header = header, records = basic.records ++ admitted)
      val first = new NativeRequest(trusted, archive, id, None, Bounds.Production)
      run(Fixtures.memory(seed, Fixtures.Options()).use { pair =>
        MongoTransfer.open(db.endpoint, limits, MongoCommandEndpoint.deployment(first), Bounds.Production).use { importer =>
          importer.targetId.flatMap { target =>
            use(new Imported(trusted, archive, id, pair, importer, FreezeRequest(id, target, Placement.Store)))
          }
        }
      })
    } finally { java.nio.file.Files.deleteIfExists(key); java.nio.file.Files.delete(dir) }
  }
  private val atRetire: StoreMigration.Notice => IO[Unit] = {
    case StoreMigration.Notice.At(StoreMigration.Step.Retire) => IO.raiseError(TransferFailure(Refusal.Interrupted))
    case _ => IO.unit
  }
  private def refused(io: IO[?], code: Refusal): IO[Unit] = io.attempt.map {
    case Left(e: TransferFailure) => assertEquals(e.code, code)
    case Left(other) => throw other
    case Right(_) => fail(s"expected $code")
  }

  database.test("a Verified standing reopens only at the head it produced, and a disturbed head retires nothing") { db =>
    timed("verified") {
      imported(db) { x => for {
        stopped <- x.runner(atRetire).run.attempt
        _ <- IO(assert(stopped.swap.exists { case e: TransferFailure => e.code == Refusal.Interrupted; case _ => false }))
        frozen <- x.frozen
        native <- MongoCommandEndpoint.open(db.endpoint, 3.seconds, x.request(Some(frozen))).use(IO.pure)
        v <- IO(native.observed.standing match {
          case TargetStanding.Verified(v) => v
          case other => fail(s"expected Verified, got $other")
        })
        written = db.store().read(_.head)
        _ <- IO.blocking(db.store().write(_.in("after_verified").insert(ponygirls.mongodb.Doc("_id" -> ponygirls.mongodb.Doc.text("serving")))))
        _ <- IO(assert(db.store().read(_.head) != written))
        _ <- refused(MongoCommandEndpoint.inspect(db.endpoint, 3.seconds, x.request(Some(frozen))).use(IO.pure), Refusal.TargetChanged)
        // No retirement follows: the runner's own check of the verified head refuses, and the source stays frozen.
        _ <- refused(x.runner(_ => IO.unit).run, Refusal.TargetChanged)
        after <- x.pair.source.standing
        _ <- IO(assertEquals(after, SourceStanding.Frozen(frozen): SourceStanding))
      } yield () }
    }
  }

  database.test("a Complete standing is reopened against its own decision, however far serving has moved the head") { db =>
    timed("complete") {
      imported(db) { x => for {
        _ <- x.runner(atRetire).run.attempt
        done <- x.runner(_ => IO.unit).run
        c = done match { case StoreMigration.Result.Finished(c) => c; case other => fail(s"expected Finished, got $other") }
        frozen <- x.frozen
        before <- MongoCommandEndpoint.inspect(db.endpoint, 3.seconds, x.request(Some(frozen))).use(IO.pure)
        _ <- IO.blocking(db.store().write(_.in("after_completion").insert(ponygirls.mongodb.Doc("_id" -> ponygirls.mongodb.Doc.text("serving")))))
        after <- MongoCommandEndpoint.inspect(db.endpoint, 3.seconds, x.request(Some(frozen))).use(IO.pure)
        _ <- IO(assertEquals[Any, Any](before.standing, TargetStanding.Complete(c)))
        _ <- IO(assertEquals[Any, Any](after.standing, TargetStanding.Complete(c)))
        // The same decision of another reservation is not this one.
        other = c.copy(retirement = c.retirement.copy(transition = UUID.randomUUID()))
        _ <- refused(x.importer.checkedComplete(other), Refusal.TargetChanged)
      } yield () }
    }
  }
}
