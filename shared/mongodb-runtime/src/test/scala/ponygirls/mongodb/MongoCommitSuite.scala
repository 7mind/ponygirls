package ponygirls.mongodb

import com.mongodb.ConnectionString
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*

/** A unit whose end the server does not confirm. A commit whose answer is lost: the caller is told `outcome-unknown`
  * once the store has asked for the commit's bound, whether the server committed or never saw the commit, and the
  * unit is whole or absent. An abort that never reached the server: the caller is told what the unit failed with, and
  * the transaction that the server still holds is ended before the store's next writing unit. */
class MongoCommitSuite extends ServerSuite {
  private def row(id: String): org.bson.BsonDocument = row(id, 1)
  private def row(id: String, n: Int): org.bson.BsonDocument = Doc("_id" -> Doc.text(id), "n" -> Doc.int(n))
  /** A proxy before the owned server. */
  private def before(db: TestDatabase): CutProxy = new CutProxy(new ConnectionString(db.server.uri).getHosts.get(0).split(":")(1).toInt)
  /** A store that reaches the owned server through `proxy` alone (a direct connection: the driver does not go round
    * the proxy to the address the server names itself by). */
  private def through(db: TestDatabase, proxy: CutProxy): MongoStore = {
    val set = new ConnectionString(db.server.uri).getRequiredReplicaSetName
    MongoStore.open(MongoEndpoint(s"mongodb://127.0.0.1:${proxy.port}/?replicaSet=$set&directConnection=true", db.name, None), ServerSuite.Limits.copy(commit = 2.seconds), "ponygirls-test")
  }
  private def lost(db: TestDatabase, cut: CutProxy.Cut): Vector[String] = {
    db.store()
    val proxy = before(db)
    val store = through(db, proxy)
    try {
      store.write(_.in("t").insert(row("before")))
      proxy.arm(cut)
      val started = System.nanoTime()
      val failure = intercept[StorageFailure](store.write { unit => unit.in("t").insert(row("a")); unit.in("u").insert(row("b")) })
      assertEquals(failure.failureClass, StorageFailureClass.OutcomeUnknown)
      // The store went on asking for the commit's bound, and no longer than a statement's wait beyond it.
      val took = (System.nanoTime() - started).nanos
      assert(took >= 2.seconds && took < 30.seconds, took.toString)
      // The same store serves again as soon as the deployment is back: the unit's transaction, which the server may
      // still hold open with the head, is ended before the next writing unit, which therefore meets no writer.
      proxy.heal()
      store.write(_.in("t").insert(row("after")))
      assert((System.nanoTime() - started).nanos < 30.seconds)
      db.rows("t").map(Stored("t", _).id) ++ db.rows("u").map(Stored("u", _).id)
    } finally { store.close(); proxy.close() }
  }

  database.test("the server committed and its answer was lost: outcome-unknown, and the unit is there whole") { db =>
    assertEquals(lost(db, CutProxy.Cut.AfterCommit), Vector("a", "after", "before", "b"))
  }

  database.test("the commit never reached the server: outcome-unknown as well, and nothing of the unit is there") { db =>
    assertEquals(lost(db, CutProxy.Cut.BeforeCommit), Vector("after", "before"))
  }

  database.test("an insert-armed cut passes an earlier read-only commit and loses the writing commit's reply") { db =>
    db.store()
    val proxy = before(db)
    val store = through(db, proxy)
    try {
      store.write(_.in("t").insert(row("insert")))
      proxy.armAfter("insert", CutProxy.Cut.AfterCommit)
      // A lookup value equal to the gate command must not arm the cut.
      assertEquals(store.read(_.in("t").get("insert")), Some(row("insert")))
      val failed = intercept[StorageFailure](store.write(_.in("t").insert(row("written"))))
      assertEquals(failed.failureClass, StorageFailureClass.OutcomeUnknown)
      assertEquals(db.rows("t"), Vector(row("insert"), row("written")))
    } finally { proxy.heal(); store.close(); proxy.close() }
  }

  test("the production commit bound is ten seconds") {
    assertEquals(MongoLimits.production.commit, 10.seconds)
  }

  database.test("read-only traffic settles a read whose commit never reached the server") { db =>
    db.store()
    val proxy = before(db)
    val store = through(db, proxy)
    try {
      store.write(_.in("t").insert(row("a")))
      val failed = intercept[MongoFailure] {
        store.read { unit =>
          val found = unit.in("t").get("a")
          assertEquals(found, Some(row("a")))
          proxy.arm(CutProxy.Cut.BeforeCommit)
          found
        }
      }
      assertEquals(failed.kind, MongoFailure.Kind.Unavailable)
      proxy.heal()
      val before = db.ran("killSessions")
      assertEquals(store.read(_.in("t").get("a")), Some(row("a")))
      // The next reader settles the failed session; with none left, a healthy read sends no killSessions.
      assertEquals(db.ran("killSessions") - before, 1L)
      assertEquals(store.read(_.in("t").get("a")), Some(row("a")))
      assertEquals(db.ran("killSessions") - before, 1L)
    } finally { store.close(); proxy.close() }
  }

  database.test("a unit that failed after a write and whose abort never reached the server holds its documents against no later unit of its store") { db =>
    def refusal(work: => Any): Option[StorageFailureClass] = try { work; None } catch { case failure: StorageFailure => Some(failure.failureClass) }
    val beside = db.store()
    val proxy = before(db)
    val store = through(db, proxy)
    try {
      store.write(_.in("t").insert(row("a", 1)))
      proxy.arm(CutProxy.Cut.BeforeAbort)
      val started = System.nanoTime()
      val thrown = intercept[IllegalStateException](store.write { unit => unit.in("t").put(row("a", 2)); throw new IllegalStateException("the work's own") })
      assertEquals(thrown.getMessage, "the work's own")
      // The server did not see the abort and holds the unit's transaction open with its change of the document: a
      // unit of another process that changes the document is refused.
      assertEquals(refusal(beside.write(_.in("t").put(row("a", 3)))), Some(StorageFailureClass.ConflictWithWriter))
      proxy.heal()
      // The store's own next unit changes the document at once: it does not wait for the server to end the
      // transaction at its bound of a transaction's life, 60 s.
      assertEquals(refusal(store.write(_.in("t").put(row("a", 4)))), None)
      assert((System.nanoTime() - started).nanos < 30.seconds)
      assertEquals(db.rows("t").map(found => Stored("t", found).id -> Stored("t", found).int("n")), Vector("a" -> 4))
    } finally { store.close(); proxy.close() }
  }
}
