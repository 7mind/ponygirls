package chronicle

import cats.effect.{IO,Resource}
import cats.syntax.all.*
import izumi.distage.model.definition.Lifecycle
import ponygirls.runtime.CheckedIO
import scala.concurrent.duration.*

private[chronicle] final class McpTestRunsResource(service: McpRunService[CheckedIO],runtime: McpRunRuntime,clock: McpRunClock)
  extends Lifecycle.FromPair[IO,McpTestRuns] {
  private val maintenanceInterval = 1.second
  def acquire: IO[(McpTestRuns,IO[Unit])] = (for {
    _ <- Resource.make(runtime.supervisor.supervise((clock.sleep(maintenanceInterval) *> service.maintain.void).foreverM))(_.cancel)
    _ <- Resource.onFinalize(service.eraseAll.void)
  } yield new McpTestRuns(service)).allocated
}

final class BrowserControlResource extends Lifecycle.FromPair[IO,BrowserControlAdmission] {
  def acquire: IO[(BrowserControlAdmission,IO[Unit])] = BrowserControlAdmission.resource.allocated
}
