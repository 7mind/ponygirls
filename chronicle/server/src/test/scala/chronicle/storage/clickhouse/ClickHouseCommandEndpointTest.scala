package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseClient, Payload, ServerSuite, Statement, execute}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestSource}
import scala.concurrent.duration.*

final class ClickHouseCommandEndpointTest extends ServerSuite {
  import TransferCommandBindings.*

  store.test("dark inspection leaves a pristine database unchanged and refuses occupancy and replacement") { db =>
    val base = Product.config()
    val config = base.copy(indexingPolicy = base.indexingPolicy.copy(defaultEnabled = false))
    val adoption = AdoptedManifest(EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding), None), ManifestSource.Declared, Instant.EPOCH)
    val trusted = authority(config, adoption)
    val archive = UUID.randomUUID()
    val freeze = FreezeId(UUID.randomUUID())
    def see(native: NativeRequest): ObservedTarget = ClickHouseCommandEndpoint.inspect(
      new ClickHouseCommandEndpoint.Request(db.endpoint, 3.seconds, native, trusted.defaultIndexing)).use(IO.pure).unsafeRunSync()
    val fresh = new NativeRequest(trusted, archive, freeze, None, Bounds.Production)
    val before = db.rows("SHOW TABLES")
    val observed = see(fresh)
    assert(observed.standing.isInstanceOf[TargetStanding.Empty])
    // The scoped form hands out the importer that made the observation; the observation-only form is its projection.
    val seen = ClickHouseCommandEndpoint.inspected(
      new ClickHouseCommandEndpoint.Request(db.endpoint, 3.seconds, fresh, trusted.defaultIndexing)).use { (seen, importer) =>
      importer.standing(Some(freeze)).map(standing => assertEquals(standing, seen.standing)).as(seen)
    }.unsafeRunSync()
    assertEquals((seen.identity, seen.standing), (observed.identity, observed.standing))
    assertEquals(db.rows("SHOW TABLES"), before)
    assertEquals(see(fresh).identity, observed.identity)
    assertEquals(db.rows("SHOW TABLES"), before)
    val header = trusted.bindings.header(PostgresLifecycle.searchFillSchema._2, archive, freeze, Instant.EPOCH)
    val exact = Frozen(FreezeRequest(freeze, observed.identity, Placement.Store), header)
    val resumed = new NativeRequest(trusted, archive, freeze, Some(exact), Bounds.Production)
    db.command("CREATE TABLE unrelated (n UInt8) ENGINE=MergeTree ORDER BY n")
    assertEquals(intercept[TransferFailure](see(fresh)).code, Refusal.TargetOccupied)
    val system = new ClickHouseClient(db.wire(), "default", ServerSuite.Statements, ServerSuite.queryIds)
    ServerSuite.done(system.execute(Statement(s"DROP DATABASE ${db.name} SYNC", Nil, Nil, Payload.Alone)))
    ServerSuite.done(system.execute(Statement(s"CREATE DATABASE ${db.name}", Nil, Nil, Payload.Alone)))
    assertNotEquals(see(fresh).identity, observed.identity)
    assertEquals(intercept[TransferFailure](see(resumed)).code, Refusal.TargetChanged)
    assertEquals(db.rows("SHOW TABLES"), before)
  }
}
