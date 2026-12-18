package chronicle

import cats.effect.{IO,Resource}
import distage.ModuleDef
import io.circe.Json
import java.time.Instant
import java.util.UUID
import ponygirls.runtime.CheckedIO
import scala.concurrent.duration.*

trait McpRunAccess {
  /** Invoke after each asynchronous boundary, immediately before authorized source reads. */
  def fresh: IO[Identity]
}
trait McpRunTools {
  def definitions: List[McpRunToolDefinition]
  def invoke(access: McpRunAccess,name: String,arguments: Json,admission: ReadAdmission): IO[Json]
}
trait McpRunClock {
  def now: IO[Instant]
  def monotonic: IO[FiniteDuration]
  def sleep(duration: FiniteDuration): IO[Unit]
}
final class SystemMcpRunClock(wall: java.time.Clock,clock: cats.effect.kernel.Clock[IO]) extends McpRunClock {
  def now: IO[Instant] = IO(wall.instant())
  def monotonic: IO[FiniteDuration] = clock.monotonic
  def sleep(duration: FiniteDuration): IO[Unit] = IO.sleep(duration)
}

enum McpRunState {
  case Queued,Running,Complete,Failed,Cancelled,AuthorizationLost,Expired
  def active: Boolean = this==Queued || this==Running
}
enum McpRunItem {
  case ToolCall(callId: String,tool: String,partIndex: Int,partCount: Int,argumentsJsonPart: String)
  case ToolResult(callId: String,partIndex: Int,partCount: Int,resultJsonPart: String)
  case Response(partIndex: Int,partCount: Int,textPart: String)
  override def toString: String = "McpRunItem(redacted)"
}
final case class McpRunEvent(sequence: Long,observedAt: Instant,item: McpRunItem) {
  override def toString: String = s"McpRunEvent($sequence,redacted)"
}
final case class McpRunFailure(code: String,message: String)
final case class McpRunSnapshot(instanceId: UUID,runId: UUID,state: McpRunState,observedAt: Instant,events: List[McpRunEvent],lastSequence: Long,hasMore: Boolean,failure: Option[McpRunFailure]) {
  override def toString: String = s"McpRunSnapshot($instanceId,$runId,$state,redacted)"
}
final case class McpRunCatalog(instanceId: UUID,model: McpRunModel,tools: List[McpRunToolDefinition])
final case class McpRunKey(instanceId: UUID,runId: UUID)

/** Must measure the complete encoded protocol frame, including Result and ServerEnvelope wrappers. */
trait McpRunPageEncoding {
  def bytes(snapshot: McpRunSnapshot): Long
}

final class McpRunConnection private[chronicle] (private[chronicle] val instanceId: UUID,val connectionId: UUID,private[chronicle] val token: UUID)

object McpTestRuns {
  /** The standalone entrypoint reports invalid catalogs directly, not as distage provisioning failures. */
  def resource(tools: McpRunTools,model: McpTestModel,authorization: RunAuthorization,clock: McpRunClock,encoding: McpRunPageEncoding,newInstanceId: IO[UUID]): Resource[IO,McpTestRuns] =
    Resource.eval(McpRunInstanceIds.prepare(tools,newInstanceId)).flatMap { ids =>
      val graph=McpRunModule.overriddenBy(new ModuleDef {
        make[McpRunTools].fromValue(tools)
        make[McpTestModel].fromValue(model)
        make[RunAuthorization].fromValue(authorization)
        make[McpRunClock].fromValue(clock)
        make[McpRunPageEncoding].fromValue(encoding)
        make[McpRunInstanceIds].fromValue(ids)
      })
      ChronicleInjector().produceGet[McpTestRuns](graph).toCats[IO]
    }
}

/** Browser RPC and connection-resource boundary. */
final class McpTestRuns private[chronicle] (runs: McpRunService[CheckedIO]) {
  def catalog(identity: Identity): IO[McpRunCatalog] = runs.catalog(identity).flatMap(IO.fromEither)
  def connection(connectionId: UUID): Resource[IO,McpRunConnection] =
    Resource.make(runs.connect(connectionId).flatMap(IO.fromEither))(connection => runs.disconnect(connection).void)
  def start(identity: Identity,connection: McpRunConnection,instance: UUID,runId: UUID,prompt: String): IO[McpRunSnapshot] =
    runs.start(identity,connection,instance,runId,prompt).flatMap(IO.fromEither)
  def read(identity: Identity,instance: UUID,runId: UUID,afterSequence: Long,limit: Int): IO[McpRunSnapshot] =
    runs.read(identity,instance,runId,afterSequence,limit).flatMap(IO.fromEither)
  def cancel(identity: Identity,instance: UUID,runId: UUID): IO[McpRunSnapshot] =
    runs.cancel(identity,instance,runId).flatMap(IO.fromEither)
  /** Also exposed for deterministic maintenance/clock tests; no provider requests are issued. */
  def maintain: IO[Unit] = runs.maintain.void
}
