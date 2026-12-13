package ponygirls.auth.clickhouse

import cats.effect.unsafe.implicits.global
import java.time.Instant
import ponygirls.auth.{AccountStatus, CreatedVia, FailureCounter, SealedTotp, StoredImperativeUser}

final class ClickHouseAccountLifecycleSuite extends munit.FunSuite {
  test("startup sees active projections and counts every imperative account sealed by a different key") {
    TestStores.engine { (_, engine) =>
      val stamp = Instant.EPOCH
      val hash = "synthetic-password-hash"
      val key = SealedTotp("current", new Array[Byte](12), new Array[Byte](36))
      val active = StoredImperativeUser("ivy", AccountStatus.Active, "ivy@example.test", hash, key, 0L, false, false,
        FailureCounter.Clear, FailureCounter.Clear, FailureCounter.Clear, stamp, CreatedVia.Signup, None, None, None, stamp, stamp)
      engine.write { view =>
        val users = new ImperativeRows(new UnitRows(view, Some(view)))
        users.insertUser(active)
        users.insertUser(active.copy(id = "jane", email = "jane@example.test", status = AccountStatus.Pending, totp = key.copy(keyId = "previous")))
        assertEquals(ClickHouseAccountLifecycle.activeProjections(view), Vector(ClickHouseAccountLifecycle.ActiveProjection("ivy", hash)))
        assertEquals(ClickHouseAccountLifecycle.imperativeAccountsSealedByAnotherKey(view, "current"), 1)
      }.unsafeRunSync()
      assertEquals(engine.read(ClickHouseAccountLifecycle.imperativeAccountsSealedByAnotherKey(_, "unknown")).unsafeRunSync(), 2)
    }
  }
}
