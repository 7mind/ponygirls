package ponygirls.auth.mongodb

import java.time.Instant
import ponygirls.auth.*
import ponygirls.mongodb.ServerSuite

final class MongoAccountLifecycleSuite extends ServerSuite {
  private val At = Instant.parse("2026-01-01T00:00:00Z")
  private def user(id: String, status: AccountStatus, keyId: String): StoredImperativeUser =
    StoredImperativeUser(id, status, s"$id@example.test", s"synthetic-$id",
      SealedTotp(keyId, new Array[Byte](12), new Array[Byte](36)), 0L, false, false,
      FailureCounter.Clear, FailureCounter.Clear, FailureCounter.Clear, At, CreatedVia.Signup, None, None, None, At, At)

  database.test("the active projection contains only active identities and their password hashes") { db =>
    val store = db.store()
    MongoAccounts.initialize(store)
    store.write { view =>
      val users = new ImperativeRows(new UnitRows(view, Some(view)))
      users.insertUser(user("ivy", AccountStatus.Active, "key-one"))
      users.insertUser(user("joe", AccountStatus.Pending, "key-two"))
      users.insertUser(user("sue", AccountStatus.Disabled, "key-two"))
      assertEquals(MongoAccountLifecycle.activeProjections(view), Vector(MongoAccountLifecycle.ActiveProjection("ivy", "synthetic-ivy")))
    }
  }

  database.test("the wrong-key count includes pending and disabled accounts") { db =>
    val store = db.store()
    MongoAccounts.initialize(store)
    store.write { view =>
      val users = new ImperativeRows(new UnitRows(view, Some(view)))
      users.insertUser(user("ivy", AccountStatus.Active, "key-one"))
      users.insertUser(user("joe", AccountStatus.Pending, "key-two"))
      users.insertUser(user("sue", AccountStatus.Disabled, "key-two"))
    }
    assertEquals(store.read(MongoAccountLifecycle.imperativeAccountsSealedByAnotherKey(_, "key-one")), 2)
  }
}
