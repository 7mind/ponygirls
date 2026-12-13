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

  database.test("genesis opens; a saved reservation with a foreign collection is not a checked reopen") { db =>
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
    val seed = Fixtures.Seed(header, Vector(Record.Epochs(1, 1)), Map.empty)
    run(Fixtures.memory(seed, Fixtures.Options()).use { pair =>
      MongoTransfer.open(db.endpoint, limits, deployment, bounds).use { importer => for {
        _ <- pair.source.freeze(frozen.request)
        manifest <- pair.source.exporting(bounds)(ExportView.scan(_, bounds))
        admission <- pair.source.exporting(bounds)(importer.preflight(Reservation(frozen, manifest.root), manifest, _))
        standing <- importer.reserve(admission)
        _ <- IO(assert(standing.isInstanceOf[TargetStanding.Reserved]))
      } yield () }
    })
    assertEquals(intercept[TransferFailure](run(seen(resumed))).code, Refusal.NotReady)
    db.create("unrelated", com.mongodb.client.model.Collation.builder().locale("simple").build())
    val before = MongoInventory.read(db.endpoint, limits)
    assertEquals(intercept[TransferFailure](run(seen(resumed))).code, Refusal.NotReady)
    val after = MongoInventory.read(db.endpoint, limits)
    assertEquals(after.headRows, before.headRows)
    assertEquals(after.objects.map(_.name).sorted, before.objects.map(_.name).sorted)
    Using.resource(com.mongodb.client.MongoClients.create(db.endpoint.uri))(_.getDatabase(db.name).drop())
    val replacement = run(seen(first))
    assertNotEquals(replacement.identity, empty.identity)
    assertEquals(intercept[TransferFailure](run(seen(resumed))).code, Refusal.TargetChanged)
    assert(MongoInventory.read(db.endpoint, limits).pristine)
  }
}
