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
import chronicle.storage.files.{FileLayout, RootBinding}
import ponygirls.clickhouse.Endpoint
import ponygirls.mongodb.MongoEndpoint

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

  store.test("the Store opener lends the importer that made its observation and refuses another store, placement or replacement") { db =>
    val base = Product.config()
    val config = base.copy(indexingPolicy = base.indexingPolicy.copy(defaultEnabled = false))
    val adoption = AdoptedManifest(EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding), None), ManifestSource.Declared, Instant.EPOCH)
    val trusted = authority(config, adoption)
    val archive = UUID.randomUUID()
    val freeze = FreezeId(UUID.randomUUID())
    val opener = ClickHouseStoreCommandOpener.opener
    val target = TransferCommandConfig.Target.ClickHouse(db.endpoint, 3.seconds)
    // An address that nothing answers: a refusal that comes from the request alone is typed, where any contact would end otherwise.
    val unreachable = TransferCommandConfig.Target.ClickHouse(Endpoint(java.net.URI.create("http://127.0.0.1:1"), "unreached", "default", None), 3.seconds)
    def refusal(selected: TransferCommandConfig.Target, native: NativeRequest): Refusal =
      intercept[TransferFailure](opener.open(selected, native).use(IO.pure).unsafeRunSync()).code
    val fresh = new NativeRequest(trusted, archive, freeze, None, Bounds.Production)
    val before = db.rows("SHOW TABLES")

    // The importer that made the observation is the one lent: it answers the standing that the observation holds.
    val identity = opener.open(target, fresh).use { native =>
      native.importer.standing(Some(freeze)).map { standing =>
        assertEquals(standing, native.observed.standing)
        assert(standing.isInstanceOf[TargetStanding.Empty])
        native.observed.identity
      }
    }.unsafeRunSync()
    assertEquals(db.rows("SHOW TABLES"), before)

    // Another store, and a Files placement (of the request's authority, and of a frozen request's header): refused by type before contact.
    assertEquals(refusal(TransferCommandConfig.Target.Mongo(MongoEndpoint("mongodb://127.0.0.1:1/?replicaSet=fixture", "fixture", None), 3.seconds), fresh), Refusal.TargetChanged)
    val pin = RootBinding(FileLayout.Version, archive, UUID.randomUUID(), 1L, 2L)
    assertEquals(refusal(unreachable, new NativeRequest(authority(config, adoption, Placement.Files(pin)), archive, freeze, None, Bounds.Production)), Refusal.Placement)
    val header = trusted.bindings.header(PostgresLifecycle.searchFillSchema._2, archive, freeze, Instant.EPOCH)
    val named = Frozen(FreezeRequest(freeze, identity, Placement.Files(pin)), header.copy(placement = Placement.Files(pin)))
    assertEquals(refusal(unreachable, new NativeRequest(trusted, archive, freeze, Some(named), Bounds.Production)), Refusal.Placement)

    // A replaced database at the same address is another target: refused, and nothing is installed in it.
    val exact = Frozen(FreezeRequest(freeze, identity, Placement.Store), header)
    val system = new ClickHouseClient(db.wire(), "default", ServerSuite.Statements, ServerSuite.queryIds)
    ServerSuite.done(system.execute(Statement(s"DROP DATABASE ${db.name} SYNC", Nil, Nil, Payload.Alone)))
    ServerSuite.done(system.execute(Statement(s"CREATE DATABASE ${db.name}", Nil, Nil, Payload.Alone)))
    assertEquals(refusal(target, new NativeRequest(trusted, archive, freeze, Some(exact), Bounds.Production)), Refusal.TargetChanged)
    assertEquals(db.rows("SHOW TABLES"), before)
  }
}
