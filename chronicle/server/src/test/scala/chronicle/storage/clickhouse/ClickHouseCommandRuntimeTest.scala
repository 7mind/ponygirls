package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.IORuntime
import chronicle.{EmbeddingResolution,Fixtures}
import chronicle.NativeStoreSettings.Placement
import ponygirls.clickhouse.EngineConfig
import scala.concurrent.ExecutionContext

final class ClickHouseCommandRuntimeTest extends munit.FunSuite {
  override val munitTimeout = ClickHouseAdapter.LegBound

  test("a declared archive runs synchronous store units on the runtime that acquired it") {
    // Mark work submitted to this runtime, including blocking pool hops; do not rely on thread names.
    val owner = new ThreadLocal[java.lang.Boolean]()
    def marked(pool: ExecutionContext): ExecutionContext = new ExecutionContext {
      def reportFailure(error: Throwable): Unit = pool.reportFailure(error)
      def execute(work: Runnable): Unit = pool.execute(() => {
        val previous = owner.get()
        owner.set(true)
        try work.run() finally owner.set(previous)
      })
    }
    def owned: Boolean = java.lang.Boolean.TRUE == owner.get()
    val runtime = IORuntime.builder().transformCompute(marked).transformBlocking(marked).build()
    try ClickHouseFixture { fixture =>
      val settings = EngineConfig.production(fixture.db.endpoint)
      val observed = Fixtures.scopedConfig.use { config =>
        val resolution = EmbeddingResolution.declared(config,None)
        ClickHouseDeclaredBootstrap.start(settings,config,resolution,Placement.InStore).use { ready =>
          IO.blocking(owned -> ready.native.reading(_ => owned))
        }
      }.unsafeRunSync()(using runtime)
      assert(observed._1, "the caller did not run on the marked runtime")
      assert(observed._2, "the store ran outside the command runtime")
    } finally runtime.shutdown()
  }
}
