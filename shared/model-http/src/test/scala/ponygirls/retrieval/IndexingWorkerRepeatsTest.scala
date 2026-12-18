package ponygirls.retrieval

import cats.effect.IO
import distage.{Activation,ModuleDef}
import distage.StandardAxis.{Repo,World}
import izumi.distage.testkit.model.TestConfig
import ponygirls.testkit.{BackendSpec,CatsFixture}
import java.time.Instant
import scala.concurrent.duration.*

/** The production pacing of the repeats of a unit that the store refused because another writer committed first. The
  * cases that exercise the pacing give a worker a short pause through its constructor (`IndexingWorkerTest` of the
  * contract suites); this one holds the default they replace. */
final class IndexingWorkerRepeatsTest extends BackendSpec {
  override protected def config: TestConfig = {
    val base=super.config
    base.copy(activation=base.activation ++ Activation(Repo -> Repo.Dummy,World -> World.Mock),moduleOverrides=base.moduleOverrides ++ new ModuleDef {
      make[RetrievalStore].tagged(Repo.Dummy).from(() => RetrievalStore.memory(new MemoryRetrieval("repeats",None,CandidatePolicy.candidatesPerLeg,None,new MemoryRetrieval.Rows,() => Instant.EPOCH)))
      make[EmbeddingClient].tagged(World.Mock).from(() => new EmbeddingClient {
        def documents(text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("nothing is claimed"))
        def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("not a query"))
      })
    })
  }
  private def worker(store: RetrievalStore,idle: EmbeddingClient,repeats: IndexingWorker.Repeats): IndexingWorker =
    new IndexingWorker(store,idle,1,30,1.second,IO.realTimeInstant,_ => IO.unit,repeats)

  "Contract: a refused unit is made again after 50 ms and at most 20 times, unless a worker is given another pacing" in {
    (store: RetrievalStore,idle: EmbeddingClient,cats: CatsFixture) => cats.run(IO {
      assertEquals(IndexingWorker.Repeats.production,IndexingWorker.Repeats(50.millis,20))
      assertEquals(new IndexingWorker(store,idle,1,30,1.second,IO.realTimeInstant,_ => IO.unit).repeats,IndexingWorker.Repeats.production)
      assertEquals(worker(store,idle,IndexingWorker.Repeats(1.milli,1)).repeats,IndexingWorker.Repeats(1.milli,1))
    }.timeout(30.seconds))
  }
  "Contract: a pacing without a pause or without a repeat is no configuration of a worker" in {
    (store: RetrievalStore,idle: EmbeddingClient,cats: CatsFixture) => cats.run(IO {
      List(IndexingWorker.Repeats(Duration.Zero,20),IndexingWorker.Repeats(50.millis,0),IndexingWorker.Repeats(-1.milli,1)).foreach { refused =>
        assertEquals(intercept[RetrievalError](worker(store,idle,refused)).code,"config")
      }
    }.timeout(30.seconds))
  }
}
