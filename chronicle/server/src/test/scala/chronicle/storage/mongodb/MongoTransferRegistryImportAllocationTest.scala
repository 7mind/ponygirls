package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.EmbeddingSpaceChange
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F}
import ponygirls.mongodb.{MongoInventory, ServerSuite, TestDatabase}

final class MongoTransferRegistryImportAllocationTest extends ServerSuite {
  import MongoTransferProtocolTest.open
  import MongoTransferRegistryImportFixtures.*

  // Compare the actual singleton from a product writer, not a second implementation of the budget.
  // At -Xmx256m the 3 MiB label's native and framing charges fit separately but not together.
  for (mib <- Vector(1, 3)) database.test(s"preflight and singleton SpaceChange readback agree for a $mib MiB label") { db =>
    timed(s"SpaceChange readback allocation ($mib MiB)") {
      println(s"registry import allocation JVM maximum ${Runtime.getRuntime.maxMemory()} bytes")
      val entry = EmbeddingSpaceChange.Record(F.now, "x" * (mib * BlockBytes), profile(config).embedding.id, 2, 1, 3, 5, 7, 11, 13)
      val change: Record.SpaceChange = Record.SpaceChange(123L, entry.at, entry.profile, entry.space, entry.earlierProfiles, entry.owners,
        entry.jobsEnded, entry.jobsQueued, entry.failuresCarried, entry.runsContinued, entry.chainsDropped)
      val seed = F.Seed(F.header(Placement.Store), Vector(Record.Epochs(12, 3), change), Map.empty)
      val limit = TransferFailure(Refusal.Limit, Some(Kind.SpaceChange), Some(rangeOf(key(change))))
      val readback = Resource.fromAutoCloseable(IO.blocking(new TestDatabase(db.server))).use { donor => IO.blocking {
        val store = donor.store()
        val collection = SpaceChanges.collection
        store.direct.ensure(collection.name, collection.indexes)
        store.write(SpaceChanges.insert(_, change.id, entry))
        val identity = MongoInventory.read(donor.endpoint, ServerSuite.Limits).runtime.flatMap(_.uuid).get
        val target = TargetId(identity, donor.name, Backend.MongoDB)
        val r = Reservation(Frozen(FreezeRequest(FreezeId(seed.header.freeze), target, Placement.Store), seed.header), F.hash)
        store.read { unit =>
          val witness: ExportWitness.Target = ExportWitness.Target(r, NativeHead(target, unit.head, F.hash.bytes))
          MongoTransferRegistry.page(unit, witness, Kind.SpaceChange, None, One)
        }
      }}.attempt
      (for {
        rendered <- readback
        _ <- F.memory(seed, F.Options()).use { pair => open(db, seed, bounds = Wide).use { t => for {
          before <- t.standing()
          admitted <- preflight(pair.source, t, seed, Wide).attempt
          after <- t.standing()
          _ <- IO {
            rendered match {
              case Left(e: TransferFailure) =>
                assertEquals(e, limit)
                assertEquals(admitted.left.toOption, Some(limit), "admission accepted an unreadable singleton")
              case Left(other) => throw other
              case Right(page) =>
                assertEquals(page.records.map(encode), Vector(encode(change)))
                assert(admitted.isRight)
            }
            assert(before.isInstanceOf[TargetStanding.Empty])
            assertEquals(after, before)
          }
        } yield () }}
      } yield ()).unsafeRunSync()
    }
  }
}
