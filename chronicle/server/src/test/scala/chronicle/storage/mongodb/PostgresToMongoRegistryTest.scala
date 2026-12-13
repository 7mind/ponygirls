package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{ArchiveDeclaration, Config, Database, EmbeddingSpaceChange, IndexProfileCatalog, OwnerTarget, PostgresLifecycle}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.TransferPairSupport.*
import java.util.UUID
import ponygirls.mongodb.{Query, ServerSuite, TestDatabase}

final class PostgresToMongoRegistryTest extends ServerSuite {
  private def latest(db: Database): EmbeddingSpaceChange.Record =
    db.transaction(EmbeddingSpaceChange.latest).getOrElse(fail("the PostgreSQL start did not retarget"))

  private def payload(row: Record.SpaceChange): EmbeddingSpaceChange.Record =
    EmbeddingSpaceChange.Record(row.changedAt, row.profile, row.space, row.earlierProfiles, row.owners,
      row.jobsEnded, row.jobsQueued, row.failuresCarried, row.runsContinued, row.chainsDropped)

  private def continueHistory(mongo: TestDatabase, config: Config,
    imported: Vector[(Long, EmbeddingSpaceChange.Record)], priorTargets: Map[String, OwnerTarget]): Unit = {
    val catalog = IndexProfileCatalog.current(config)
    val preferred = catalog.preferred
    def start(): Unit = {
      val storage = new MongoStorage(mongo.store(ServerSuite.Limits), config, catalog, Limits.production, UnitSeam.none)
      storage.start(ArchiveDeclaration.of(config, catalog), _ => ())
    }
    def read() = mongo.store(ServerSuite.Limits).read { unit =>
      val changes = SpaceChanges.collection.in(unit).all(Query.all.sorted(StoredKeys.ascending)).map(SpaceChanges.decode)
      changes -> Targets.all(unit)
    }

    assertEquals(read(), imported -> priorTargets)
    start()
    val (history, moved) = read()
    assertEquals(history.init, imported)
    val (id, changed) = history.last
    assert(id > imported.map(_._1).max)
    assertEquals((changed.profile, changed.space, changed.owners), (preferred.profile, preferred.embedding.id, priorTargets.size))
    assertEquals(moved, priorTargets.map { (owner, before) => owner -> OwnerTarget(preferred.profile, before.epoch + 1L) })
    start()
    assertEquals(read(), history -> moved)
  }

  database.test("real PostgreSQL retarget history survives MongoDB transfer and continues on ordinary start") { mongo =>
    postgres { original =>
      // Retargeting selects stored targets, not search admission. Keep the directory out of the Search slice.
      val base = original.copy(users = original.users.map(_.copy(enabled = false)))
      val away = base.copy(embedding = base.embedding.copy(revision = "registry pair away"))
      val onward = base.copy(embedding = base.embedding.copy(revision = "registry pair onward"))
      started(base)(db => assertEquals(db.transaction(EmbeddingSpaceChange.latest), None))
      val first = started(away)(latest)
      started(base) { db =>
        val observed = Vector(first, latest(db))
        val profiles = Vector(IndexProfileCatalog.current(away).preferred, db.profiles.preferred)
        assertNotEquals(first.space, observed.last.space)
        assertEquals(observed.map(c => c.profile -> c.space), profiles.map(p => p.profile -> p.embedding.id))
        assertEquals(observed.map(_.owners), Vector.fill(observed.size)(base.users.size))

        val source = inputs(base, db)
        val binding = source.binding
        val deployment = MongoTransfer.Deployment(Set(PostgresLifecycle.searchFillSchema._2), binding.deployment,
          binding.accountKeyIdentity, binding.adoption, binding.policy, source.declaration.users, source.keyId, base.indexingPolicy.defaultEnabled, source.declaration.profiles)
        val open = MongoTransfer.open(mongo.endpoint, ServerSuite.Limits, deployment, Wide)
        val kinds = Authority ++ Kind.values.filter(_.family == Family.Registry)
        val copied = open.use { target => for {
          empty <- pristine(target)
          slice <- capture(db, binding, empty.head.target, kinds)
          facts <- IO {
            val changes = slice.rows(Kind.SpaceChange).map {
              case row: Record.SpaceChange => row
              case other => fail(s"unexpected ${other.kind} in space change history")
            }
            val ids = changes.map(_.id)
            assertEquals(ids, ids.distinct.sorted)
            assertEquals(changes.map(payload), observed)
            val targets = slice.rows(Kind.OwnerTarget).map {
              case row: Record.OwnerTarget => row.owner -> OwnerTarget(row.profile, row.epoch)
              case other => fail(s"unexpected ${other.kind} in owner targets")
            }.toMap
            assertEquals(targets.keySet, base.users.map(_.id).toSet)
            assert(targets.values.forall(_.profile == db.profiles.preferred.profile))
            (ids.zip(observed), targets)
          }
          staged <- copy(target, slice, Wide)
          _ <- fill(target, slice.reservation, Wide, staged)
        } yield (slice, facts) }
        copied.flatMap { case (slice, (history, targets)) =>
          open.use { fresh => for {
            verified <- verify(fresh, slice, Single)
            // A matching witness for this fixture only. Do not retire the frozen PostgreSQL source.
            _ <- fresh.complete(verified, Retirement(slice.reservation, verified, UUID.randomUUID()), None)
          } yield () } *> IO.blocking(continueHistory(mongo, onward, history, targets)) *>
            slice.source.exporting(Single)(_.requireUnchanged)
        }.unsafeRunSync()
      }
    }
  }
}
