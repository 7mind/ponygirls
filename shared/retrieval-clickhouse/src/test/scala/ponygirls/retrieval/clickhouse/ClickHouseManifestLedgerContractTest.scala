package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.util.concurrent.atomic.AtomicInteger
import ponygirls.clickhouse.{ClickHouseEngine, Engines, OwnedServer, TestDatabase}
import ponygirls.retrieval.ManifestLedgerStore
import ponygirls.retrieval.contract.{LedgerBackend, ManifestLedgerContractTest}

/** ClickHouse through `ClickHouseManifestLedger`: a database of the owned server with the engine's tables and none of
  * an index, and two engines over it, as two processes of a service are. The ledger stores of the backend are over one
  * engine and the other in turn. So the units of a case that run at the same time are of two writers: those of one
  * engine run one after another, and of two that read the same head through the two engines one fails
  * `conflict-with-writer`, as the contract's cases of such units allow. */
private[clickhouse] final class ClickHouseLedgerBackend(val db: TestDatabase, engines: Vector[ClickHouseEngine]) extends LedgerBackend {
  private val handed = new AtomicInteger
  def ledger(namespace: String): ManifestLedgerStore = new ClickHouseManifestLedger(namespace).units(engines(handed.getAndIncrement() % engines.size))
}

/** The contract of the ledger of adopted manifests (`ponygirls.retrieval.contract`, the test sources of
  * `shared/model-http`) on ClickHouse: one database and its two engines for the suite, a namespace of its own for each
  * fixture. Without the owned server's environment every case fails. */
class ClickHouseManifestLedgerContractTest extends ManifestLedgerContractTest {
  private var opened = Option.empty[(ClickHouseLedgerBackend, IO[Unit])]
  protected def backend(): LedgerBackend = synchronized {
    opened.getOrElse {
      val db = new TestDatabase(OwnedServer.required)
      val (engines, release) = (Engines.engine(db, Engines.Units), Engines.engine(db, Engines.Units)).tupled.allocated.unsafeRunSync()
      val started = (new ClickHouseLedgerBackend(db, Vector(engines._1, engines._2)), release)
      opened = Some(started)
      started
    }._1
  }
  override def afterAll(): Unit = {
    synchronized(opened).foreach { (backend, release) =>
      try release.unsafeRunSync() finally backend.db.close()
    }
    super.afterAll()
  }
}
