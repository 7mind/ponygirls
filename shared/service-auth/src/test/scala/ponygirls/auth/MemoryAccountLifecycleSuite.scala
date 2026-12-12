package ponygirls.auth

import java.time.{Clock, Instant, ZoneOffset}

final class MemoryAccountLifecycleSuite extends munit.FunSuite {
  private val at = Instant.parse("2026-01-01T00:00:00Z")
  private def user(id: String, status: AccountStatus, keyId: String): StoredImperativeUser =
    StoredImperativeUser(id, status, s"$id@example.test", s"synthetic-$id",
      SealedTotp(keyId, new Array[Byte](12), new Array[Byte](36)), 0L, false, false,
      FailureCounter.Clear, FailureCounter.Clear, FailureCounter.Clear, at, CreatedVia.Signup, None, None, None, at, at)

  test("the wrong-key count includes active, pending and disabled rows") {
    val rows = new MemoryAccountRows(Clock.fixed(at, ZoneOffset.UTC))
    rows.unit {
      rows.imperativeUsers.insertUser(user("ivy", AccountStatus.Active, "key-one"))
      rows.imperativeUsers.insertUser(user("joe", AccountStatus.Pending, "key-two"))
      rows.imperativeUsers.insertUser(user("sue", AccountStatus.Disabled, "key-two"))
      assertEquals(MemoryAccountLifecycle.imperativeAccountsSealedByAnotherKey(rows, "key-one"), 2)
      assertEquals(MemoryAccountLifecycle.imperativeAccountsSealedByAnotherKey(rows, "key-two"), 1)
      assertEquals(MemoryAccountLifecycle.imperativeAccountsSealedByAnotherKey(rows, "unknown"), 3)
    }
  }
}
