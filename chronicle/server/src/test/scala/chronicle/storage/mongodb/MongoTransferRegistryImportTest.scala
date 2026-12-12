package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{ArchiveDeclaration, IndexProfileCatalog, OwnerTarget}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F}
import ponygirls.mongodb.ServerSuite
import ponygirls.retrieval.mongodb.MongoRetrieval

final class MongoTransferRegistryImportTest extends ServerSuite {
  import MongoTransferRegistryImportFixtures.*
  import MongoTransferProtocolTest.open

  database.test("the default importer writes a closed registry and completes after matching retirement") { db =>
    timed("closed registry") {
      val base = config
      val seed = history(base, BlockBytes)
      val restoreBounds = Bounds(4, Wide.bytes)
      val accountKinds = Kind.values.toVector.filter(_.accountKind.nonEmpty)
      val oldChanges = seed.records.collect { case c: Record.SpaceChange => c }
      val wants = seed.records.filter(r => r.kind.family == Manifest.Family.Registry || r.kind == Kind.ValueBlock)
      val scanKinds = wants.map(_.kind).distinct
      val result = F.memory(seed, F.Options()).use { pair =>
        open(db, seed, bounds = restoreBounds).use { t => for {
          _ <- MongoTransferProtocolTest.prepare(pair.source, t, seed)
          accountFrames <- pair.source.exporting(Wide)(source => accountKinds.traverse(k => pages(source, k).map(frames)))
          migrated <- run(pair.source, t, seed, restoreBounds, _ => IO.unit)
        } yield (migrated, accountFrames) }.flatMap {
          case (StoreMigration.Result.Finished(complete), accountFrames) => for {
            standing <- pair.source.standing
            _ <- IO {
              assertEquals(standing, SourceStanding.Retired(complete.retirement))
              assertNotEquals(complete.verified.readHead, complete.verified.verifiedHead)
            }
            _ <- Vector(One, Wide).traverse_ { cut =>
              open(db, seed, bounds = restoreBounds).use(_.exporting(cut) { view => for {
                _ <- view.validateClosure
                seen <- scanKinds.traverse(k => measured(db, s"readback $k cut=${cut.records}", wants.count(_.kind == k))(pages(view, k))).map(_.flatten)
                accounts <- accountKinds.traverse(k => pages(view, k).map(frames))
                _ <- IO { assertEquals(frames(seen), frames(wants)); assertEquals(accounts, accountFrames) }
              } yield () })
            }
            _ <- open(db, seed, bounds = restoreBounds).use { t =>
              val different = seed.copy(header = seed.header.copy(archive = java.util.UUID.randomUUID(), freeze = java.util.UUID.randomUUID()))
              F.memory(different, F.Options()).use { other => for {
                exact <- run(pair.source, t, seed, restoreBounds, _ => IO.unit)
                _ <- refused(run(other.source, t, different, restoreBounds, _ => IO.unit), Refusal.WrongReservation)
                s <- t.standing()
                _ <- IO { assertEquals(exact, StoreMigration.Result.Finished(complete)); assertEquals(s, TargetStanding.Complete(complete)) }
              } yield () }
            }
            _ <- IO.blocking {
              val store = db.store()
              val before = store.read(_.head)
              assert(before < oldChanges.map(_.id).max)
              val second = shifted(base)
              val catalog = IndexProfileCatalog.current(second)
              val ordinary = new MongoStorage(store, second, catalog, Limits.production, UnitSeam.none)
              ordinary.start(ArchiveDeclaration.of(second, catalog), _ => ())
              val (targets, changes) = store.read(unit => Targets.all(unit) -> db.rows(SpaceChanges.collection.name).map(SpaceChanges.decode))
              assertEquals(changes.take(oldChanges.size).map((id, change) => Record.SpaceChange(id, change.at, change.profile, change.space,
                change.earlierProfiles, change.owners, change.jobsEnded, change.jobsQueued, change.failuresCarried, change.runsContinued, change.chainsDropped)), oldChanges)
              val (id, changed) = changes.last
              assert(id > oldChanges.map(_.id).max)
              assertEquals(changed.owners, targets.size)
              assertEquals(changed.earlierProfiles, 1)
              assertEquals((changed.jobsEnded, changed.jobsQueued, changed.failuresCarried, changed.runsContinued, changed.chainsDropped), (0, 0, 0, 0, 0))
              val earlierEpoch = seed.records.collectFirst { case r: Record.OwnerTarget => r.epoch }.get
              assertEquals(targets, second.users.map(u => u.id -> OwnerTarget(catalog.preferred.profile, earlierEpoch + 1L)).toMap)
              val adoptions = db.rows(MongoRetrieval.Manifests)
              println(s"registry import adoption BSON ${adoptions.map(ContentRows.size).mkString(",")}; descriptor bytes ${wants.collect { case p: Record.ValueBlock => p.bytes.size }.sum}")
            }
          } yield ()
          case _ => IO.raiseError(new AssertionError("the migration did not complete"))
        }
      }
      result.unsafeRunSync()
    }
  }

  private def complete(seed: F.Seed, db: ponygirls.mongodb.TestDatabase): IO[StoreMigration.Result] =
    F.memory(seed, F.Options()).use { pair => open(db, seed, bounds = One).use(run(pair.source, _, seed, One, _ => IO.unit)) }

  database.test("an empty change history completes with the other registry state present") { db =>
    timed("empty change history") { assert(complete(basic(config), db).unsafeRunSync().isInstanceOf[StoreMigration.Result.Finished]) }
  }
  database.test("an entirely empty registry with no user obligation exhausts its sweep") { db =>
    timed("empty registry") {
      val seed = F.Seed(F.header(Placement.Store), Vector(Record.Epochs(12, 3)), Map.empty)
      assert(complete(seed, db).unsafeRunSync().isInstanceOf[StoreMigration.Result.Finished])
    }
  }
  database.test("an empty registry cannot satisfy one disabled user") { db =>
    timed("disabled user with empty registry") {
      val live = basic(config)
      val seed = live.copy(records = live.records.filter(_.kind.family == Manifest.Family.Authority))
      refused(complete(seed, db), Refusal.InvalidDensity).map { e =>
        val expected = live.records.collectFirst { case t: Record.OwnerTarget => rangeOf(key(t)) }.get
        assertEquals((e.kind, e.range), (Some(Kind.OwnerTarget), Some(expected)))
        assertEquals(db.rows(Users.collection.name), Vector.empty)
      }.unsafeRunSync()
    }
  }
}
