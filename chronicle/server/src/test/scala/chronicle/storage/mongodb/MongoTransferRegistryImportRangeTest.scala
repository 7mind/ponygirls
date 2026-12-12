package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F}
import ponygirls.mongodb.ServerSuite

final class MongoTransferRegistryImportRangeTest extends ServerSuite {
  import MongoTransferRegistryImportFixtures.*
  import MongoTransferProtocolTest.open

  database.test("a delivered opaque blocked reference behind a genuine seal gets a row-local preflight refusal") { db =>
    timed("blocked descriptor form") {
      val base = config
      val large = profile(base.copy(annotation = base.annotation.copy(model = "x" * BlockBytes)))
      val expected = blocked(large, ValueForm.SemanticJson)
      val valid = basic(base)
      val seed = valid.copy(records = valid.records ++ expected)
      F.memory(seed, F.Options()).use { pair => open(db, seed, bounds = Wide).use { t => for {
        state <- t.standing()
        rm <- MongoTransferProtocolTest.prepare(pair.source, t, seed)
        (r, seal) = rm
        failed <- pair.source.exporting(Wide) { view =>
          val altered = delivering(view) {
            case p: Record.Profile if key(p) == key(expected.head) => p.descriptor match {
              case Value.Blocked(_, ref) => p.copy(descriptor = Value.Blocked(ValueForm.Opaque, ref))
              case _ => fail("fixture lacks a blocked descriptor")
            }
          }
          t.preflight(r, seal, altered)
        }.attempt
        after <- t.standing()
        _ <- IO {
          assertEquals(failed, Left(TransferFailure(Refusal.InvalidBytes, Some(Kind.Profile), Some(rangeOf(key(expected.head))))))
          assert(state.isInstanceOf[TargetStanding.Empty])
          assertEquals(after, state)
        }
      } yield () }}.unsafeRunSync()
    }
  }
}
