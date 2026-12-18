package chronicle

import cats.effect.{IO,Resource}
import cats.syntax.all.*
import chronicle.api.{ModelPurpose,Scope,UserInfo}
import chronicle.plugins.ChroniclePlugin
import distage.{Activation,ModuleDef}
import distage.StandardAxis.World
import io.circe.Json
import izumi.distage.testkit.model.TestConfig
import java.time.Instant
import org.http4s.{Response,Status}
import org.http4s.client.Client
import ponygirls.retrieval.{AnnotationCall,AnnotationCallEnd,AnnotationPurpose,CallMeasure,FailureName,ModelPair,ModelRecorder,Series}
import ponygirls.testkit.{BackendSpec,CatsFixture}

private final class ModelAccountingGraph(val http: ModelHttp,val usage: ModelUsageView,val recorder: ModelRecorder,val config: Config,val clock: ModelTelemetryClock)

abstract class ModelTelemetryContract(timing: ModelTelemetryTiming.AxisChoiceDef) extends BackendSpec {
  protected final val anchor=Instant.parse("2026-03-05T12:34:56.123Z")
  private val input=17L
  private val output=9L
  protected final val owner=Identity(UserInfo("owner","synthetic",List(Scope.Read)),false,"synthetic")
  private val callContext=ModelCallContext(owner.user.id,ModelWorkload.McpTest)
  private val refusal=DomainError("model-output/tool","untrusted detail")

  private def graph: Resource[IO,ModelAccountingGraph] = Fixtures.scopedConfig.flatMap { settings =>
    val answer=Json.obj("usage" -> Json.obj("prompt_tokens" -> Json.fromLong(input),"completion_tokens" -> Json.fromLong(output)))
    val client=Client.fromHttpApp[IO](cats.data.Kleisli(_ => IO.pure(Response[IO](Status.Ok).withEntity(answer.noSpaces))))
    val selected=new ModuleDef {
      include(ChroniclePlugin)
      include(ModelTelemetryTiming.controlled(anchor))
      make[Config].fromValue(settings)
      make[Client[IO]].fromValue(client)
      make[ModelAccountingGraph]
    }
    ChronicleInjector().produceGet[ModelAccountingGraph](selected,Activation(ModelTelemetryTiming -> timing)).toCats[IO]
  }
  override protected def config: TestConfig = {
    val base=super.config
    base.copy(moduleOverrides=base.moduleOverrides ++ new ModuleDef {
      make[ModelAccountingGraph].fromResource((fixture: CatsFixture) => fixture.managed(graph))
    })
  }

  private def post(graph: ModelAccountingGraph,call: ModelCall): IO[Unit] = {
    val model=graph.config.annotation
    graph.http.post(call,callContext,model.endpoint,model.credentialFile,model.timeoutSeconds,model.maxResponseBytes,Json.obj()).void
  }
  private def exchange(graph: ModelAccountingGraph)(accept: ModelCall => IO[Unit]): IO[Unit] =
    graph.http.marks.annotation(AnnotationPurpose.McpTest)(call => post(graph,call).flatMap(_ => accept(call)))
  private def readings(graph: ModelAccountingGraph): IO[Map[Series,Long]] = IO(graph.recorder.drain().readings.map(row => row.series -> row.value).toMap)
  private def series(measure: CallMeasure): Series = Series.call(ModelPair.McpTest,measure).get

  "the owner counts every exchange; only an accepted call contributes tokens to the recorder, and a request failure outranks a deferred refusal" in {
    (graph: ModelAccountingGraph,fixture: CatsFixture) => fixture.run {
      val defect=new IllegalStateException(FailureName.Identity.code)
      for {
        _ <- exchange(graph)(_ => IO.unit)
        _ <- exchange(graph)(_.refused(refusal))
        failed <- exchange(graph)(call => call.refused(refusal) *> IO.raiseError(defect)).attempt
        usage <- graph.usage.read(owner)
        recorded <- readings(graph)
      } yield {
        assert(failed.left.exists(_ eq defect))
        val row=usage.samples.find(_.purpose==ModelPurpose.McpTest).get
        assertEquals((row.finishedCalls,row.failedCalls,row.inFlight),(3L,0L,0))
        assertEquals((row.input.knownTokens,row.output.get.knownTokens),(3*input,3*output))
        assertEquals(recorded(series(CallMeasure.Completed)),1L)
        assertEquals(recorded(Series.failed(ModelPair.McpTest,FailureName.Output)),1L)
        assertEquals(recorded(Series.failed(ModelPair.McpTest,FailureName.Other)),1L)
        assertEquals((recorded(series(CallMeasure.InputTokens)),recorded(series(CallMeasure.OutputTokens))),(input,output))
      }
    }
  }

  "a thrown queue mark and a failed release mark do not suppress the intervening start or the final count" in {
    (graph: ModelAccountingGraph,fixture: CatsFixture) => fixture.run {
      val marks=new ModelMarks(graph.recorder.embedding,purpose => graph.recorder.annotation(purpose).map { sink =>
        new AnnotationCall {
          def queued: IO[Unit] = throw new IllegalStateException("lost queue mark")
          def started: IO[Unit] = sink.started
          def left: IO[Unit] = IO.raiseError(new IllegalStateException("lost release mark"))
          def ended(end: AnnotationCallEnd): IO[Unit] = sink.ended(end)
        }
      })
      for {
        _ <- marks.annotation(AnnotationPurpose.McpTest)(call => post(graph,call))
        recorded <- readings(graph)
        next <- readings(graph)
      } yield {
        assertEquals(recorded(series(CallMeasure.InFlightMax)),1L)
        assertEquals(recorded(series(CallMeasure.Completed)),1L)
        assertEquals(recorded(series(CallMeasure.InputTokens)),input)
        assert(!next.contains(series(CallMeasure.InFlightMax)))
      }
    }
  }

  "cancellation after an exchange wins over its deferred refusal without reopening the owner's ticket" in {
    (graph: ModelAccountingGraph,fixture: CatsFixture) => fixture.run {
      for {
        fiber <- exchange(graph)(call => call.refused(refusal) *> IO.canceled).start
        outcome <- fiber.join
        usage <- graph.usage.read(owner)
        recorded <- readings(graph)
      } yield {
        assert(outcome.isCanceled)
        val row=usage.samples.find(_.purpose==ModelPurpose.McpTest).get
        assertEquals((row.inFlight,row.finishedCalls,row.cancelledCalls,row.input.knownTokens),(0,1L,0L,input))
        assertEquals(recorded(series(CallMeasure.Cancelled)),1L)
        assertEquals(recorded(series(CallMeasure.EndedMax)),1L)
        assert(!recorded.contains(series(CallMeasure.UsageCalls)))
      }
    }
  }
}

final class ManualModelTelemetrySpec extends ModelTelemetryContract(ModelTelemetryTiming.Manual) {
  "manual time anchors the owner's window to the controlled scene" in {
    (graph: ModelAccountingGraph,fixture: CatsFixture) => fixture.run {
      for {
        start <- graph.clock.read
        window <- graph.usage.read(owner)
      } yield {
        assertEquals(start.wallClock,anchor)
        assertEquals(window.processStartedAt,anchor.toString)
        assertEquals(window.observedAt,window.processStartedAt)
      }
    }
  }
}
final class JavaModelTelemetrySpec extends ModelTelemetryContract(ModelTelemetryTiming.Java) {
  "the Java choice and the serving plugin without a time activation track the running clock, even with mock providers" in {
    (graph: ModelAccountingGraph,fixture: CatsFixture) => fixture.run {
      def running(clock: ModelTelemetryClock): IO[Unit] = for {
        before <- IO.monotonic
        sample <- clock.read
        after <- IO.monotonic
      } yield assert(sample.monotonicNanos>=before.toNanos && sample.monotonicNanos<=after.toNanos)
      val injector=ChronicleInjector()
      running(graph.clock) *> injector.produceGet[ModelTelemetryClock](ChroniclePlugin).use(running) *>
        injector.produceGet[ModelTelemetryClock](ChroniclePlugin,Activation(World -> World.Mock)).use(running)
    }
  }
}
