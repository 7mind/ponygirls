package ponygirls.retrieval.postgres

import ponygirls.retrieval.*
import ponygirls.retrieval.contract.*
import ponygirls.runtime.{JdbcFailure,RuntimeFailure}
import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.sql.Connection
import java.util.concurrent.ConcurrentLinkedQueue
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

class MemoryIndexingWorkerTest extends IndexingWorkerTest with OnMemory
class PostgresIndexingWorkerTest extends IndexingWorkerTest with OnPostgres {
  // PostgreSQL only: the failure types of the JDBC runtime, which the PostgreSQL store names for the worker's log.
  test("Blackbox-GoodCommunication: a claim the store cannot run is logged by the store's code, a JdbcFailure's or a RuntimeFailure's, and anything else as internal") {
    val index=new PostgresRetrieval("controlled-failures",Some(ControlledFixtures.profile))
    val idle=new EmbeddingClient {
      def documents(text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("nothing was claimed"))
      def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("not a query"))
    }
    List[(Throwable,String)](JdbcFailure("database-unavailable",Some("08006")) -> "database-unavailable",RuntimeFailure("admission-timeout") -> "admission-timeout",
      new IllegalStateException("controlled failure") -> "internal").foreach { (failure,code) =>
      val events=new ConcurrentLinkedQueue[IndexingEvent]()
      val store=index.units(new RetrievalTransactions { def transaction[A](run: Connection => A): IO[A] = IO.raiseError(failure) })
      val worker=new IndexingWorker(store,idle,1,30,100.millis,IO.realTimeInstant,recorded(events))
      assertEquals(worker.once.attempt.unsafeRunSync(),Left(failure))
      assertEquals(events.asScala.toList,List(IndexingEvent.ClaimFailed(index.namespace,code)))
    }
  }
}
