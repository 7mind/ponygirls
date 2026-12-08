package ponygirls.mongodb

import com.mongodb.ConnectionString
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*

/** A commit whose answer is lost: the caller is told `outcome-unknown` once the store has asked for the commit's
  * bound, whether the server committed or never saw the commit, and the unit is whole or absent. */
class MongoCommitSuite extends ServerSuite {
  private def row(id: String): org.bson.BsonDocument = Doc("_id" -> Doc.text(id), "n" -> Doc.int(1))
  /** A store that reaches the owned server through `proxy` alone (a direct connection: the driver does not go round
    * the proxy to the address the server names itself by). */
  private def through(db: TestDatabase, proxy: CutProxy): MongoStore = {
    val set = new ConnectionString(db.server.uri).getRequiredReplicaSetName
    MongoStore.open(MongoEndpoint(s"mongodb://127.0.0.1:${proxy.port}/?replicaSet=$set&directConnection=true", db.name, None), ServerSuite.Limits.copy(commit = 2.seconds), "ponygirls-test")
  }
  private def lost(db: TestDatabase, cut: CutProxy.Cut): Vector[String] = {
    db.store()
    val proxy = new CutProxy(new ConnectionString(db.server.uri).getHosts.get(0).split(":")(1).toInt)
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
}
