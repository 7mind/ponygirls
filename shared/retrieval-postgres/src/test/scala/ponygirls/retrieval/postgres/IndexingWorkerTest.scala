package ponygirls.retrieval.postgres

import ponygirls.retrieval.*
import ponygirls.retrieval.contract.*
import ponygirls.runtime.{JdbcFailure,RuntimeFailure}
import cats.effect.IO
import cats.syntax.all.*
import distage.ModuleDef
import distage.StandardAxis.Repo
import izumi.distage.testkit.model.TestConfig
import ponygirls.testkit.CatsFixture
import java.sql.Connection
import java.util.concurrent.ConcurrentLinkedQueue
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

final class MemoryIndexingWorkerTest extends IndexingWorkerTest {
  protected def repo = Repo.Dummy
}
final class PostgresIndexingWorkerTest extends IndexingWorkerTest {
  protected def repo = Repo.Prod
  override protected def config: TestConfig = {
    val base=super.config
    base.copy(moduleOverrides=base.moduleOverrides ++ new ModuleDef {
      make[WorkerBackend].tagged(Repo.Prod).from(() => WorkerBackend(PostgresBackend,() => ()))
      make[PostgresRetrieval].tagged(Repo.Prod).from(() => new PostgresRetrieval("controlled-failures",Some(ControlledFixtures.profile)))
    })
  }
  // PostgreSQL only: the failure types of the JDBC runtime, which the PostgreSQL store names for the worker's log.
  "Blackbox-GoodCommunication: a claim the store cannot run is logged by the store's code, a JdbcFailure's or a RuntimeFailure's, and anything else as internal" in {
    (index: PostgresRetrieval,cats: CatsFixture) =>
    val idle=new EmbeddingClient {
      def documents(text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("nothing was claimed"))
      def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("not a query"))
    }
    cats.run(List[(Throwable,String)](JdbcFailure("database-unavailable",Some("08006")) -> "database-unavailable",RuntimeFailure("admission-timeout") -> "admission-timeout",
      new IllegalStateException("controlled failure") -> "internal").traverse_ { (failure,code) =>
      val events=new ConcurrentLinkedQueue[IndexingEvent]()
      val store=index.units(new RetrievalTransactions { def transaction[A](run: Connection => A): IO[A] = IO.raiseError(failure) })
      val worker=new IndexingWorker(store,idle,1,30,100.millis,IO.realTimeInstant,recorded(events))
      worker.once.attempt.map { answer =>
        assertEquals(answer,Left(failure))
        assertEquals(events.asScala.toList,List(IndexingEvent.ClaimFailed(index.namespace,code)))
      }
    }.timeout(30.seconds))
  }
}
