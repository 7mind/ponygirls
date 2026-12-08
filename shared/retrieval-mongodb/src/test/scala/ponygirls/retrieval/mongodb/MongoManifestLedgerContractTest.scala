package ponygirls.retrieval.mongodb

import ponygirls.mongodb.{OwnedMongo, TestDatabase}
import ponygirls.retrieval.contract.{LedgerBackend, ManifestLedgerContractTest}

/** The contract of the ledger of adopted manifests (`ponygirls.retrieval.contract`, the test sources of
  * `shared/model-http`) on MongoDB: one database and its two stores for the suite ([[MongoLedgerBackend]]), a
  * namespace of its own for each fixture. Without the owned server's environment every case fails. */
class MongoManifestLedgerContractTest extends ManifestLedgerContractTest {
  private var opened = Option.empty[MongoLedgerBackend]
  protected def backend(): LedgerBackend = synchronized {
    opened.getOrElse {
      val db = new TestDatabase(OwnedMongo.required)
      val started = new MongoLedgerBackend(db, Vector(db.store(), db.store()))
      opened = Some(started)
      started
    }
  }
  override def afterAll(): Unit = {
    synchronized(opened).foreach(_.db.close())
    super.afterAll()
  }
}
