package chronicle

import cats.effect.IO
import cats.syntax.all.*
import chronicle.api.*
import distage.{ModuleDef,TagKK}
import izumi.functional.bio.{Error2,F}
import ponygirls.runtime.{CheckedIO,CheckedModule}

final class ModelUsageView(telemetry: ModelTelemetry,settings: IndexingSettings) {
  import ModelUsageView.*
  private val usage=CheckedModule.wire[Usage[CheckedIO]](new ModuleDef {
    include(logic[CheckedIO])
    make[IndexingSettings].fromValue(settings)
    make[Snapshots[CheckedIO]].fromValue(owner => IO.defer(telemetry.snapshot(owner)).attemptNarrow[DomainError])
  })
  def read(identity: Identity): IO[ModelUsageResult] = usage.read(identity).rethrow
}
object ModelUsageView {
  private trait Snapshots[F[+_,+_]] { def snapshot(ownerId: String): F[DomainError,ModelUsageSnapshot] }
  private trait Usage[F[+_,+_]] { def read(identity: Identity): F[DomainError,ModelUsageResult] }
  private def logic[F[+_,+_]: TagKK]: ModuleDef = new ModuleDef {
    make[Usage[F]].from[Impl[F]]
  }
  private final class Impl[F[+_,+_]: Error2](telemetry: Snapshots[F],settings: IndexingSettings) extends Usage[F] {
    private def checked[A](value: => A): F[DomainError,A] = F.fromEither {
      try Right(value) catch { case refused: DomainError => Left(refused) }
    }
    def read(identity: Identity): F[DomainError,ModelUsageResult] = for {
      _ <- checked(identity.requireScope(Scope.Read))
      snapshot <- telemetry.snapshot(identity.user.id)
      result <- checked(project(snapshot))
    } yield result

    private def project(snapshot: ModelUsageSnapshot): ModelUsageResult = {
      val purposes=ModelWorkload.values.toList
      Check(snapshot.samples.map(_.purpose)==purposes,"model-telemetry-invariant","usage purposes are incomplete or unordered")
      Check(snapshot.coveredMillis>=0L && snapshot.coveredMillis<=ModelTelemetry.bucketMillis*ModelTelemetry.bucketCount,"model-telemetry-invariant","invalid usage window")
      def counter(value: ModelTokenWindow): TokenRateWindow =
        TokenRateWindow(value.knownTokens,value.reportedCalls,value.unknownCalls,value.tokensPerSecond,value.sampleAgeMillis)
      val samples=snapshot.samples.map { sample =>
        Check(sample.output.isDefined==sample.purpose.hasOutput && sample.reasoningSubset.isDefined==sample.purpose.hasOutput,"model-telemetry-invariant","invalid usage applicability")
        val purpose=sample.purpose match {
          case ModelWorkload.IndexAnnotation => ModelPurpose.Annotation
          case ModelWorkload.IndexEmbedding => ModelPurpose.DocumentEmbedding
          case ModelWorkload.QueryEmbedding => ModelPurpose.QueryEmbedding
          case ModelWorkload.McpTest => ModelPurpose.McpTest
        }
        ModelUsageSlice(purpose,sample.inFlight,sample.finishedCalls,sample.failedCalls,sample.cancelledCalls,sample.invalidUsageCalls,counter(sample.input),sample.output.map(counter),sample.reasoningSubset.map(counter))
      }
      ModelUsageResult(snapshot.observedAt.toString,snapshot.processStartedAt.toString,snapshot.windowStartAt.toString,snapshot.windowEndAt.toString,snapshot.coveredMillis.toInt,ModelRateBasis.ProviderReportedCompletedCalls,settings,samples)
    }
  }
}
