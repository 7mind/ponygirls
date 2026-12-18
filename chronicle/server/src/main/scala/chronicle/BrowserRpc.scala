package chronicle

import cats.effect.{IO,Resource}
import cats.syntax.all.*
import chronicle.api.*
import io.circe.Json
import java.util.UUID
import ponygirls.runtime.CheckedIO

/** The registry owns connection leases, cancellation and retention. Its individual calls run on the socket fiber. */
private[chronicle] final class BrowserRunRegistry(runs: McpTestRuns,wire: McpTestWire) extends BrowserTests[CheckedIO] {
  def supported(version: String): Boolean = wire.supportedVersions.contains(version)
  def versionRequirement: String = wire.versionRequirement
  def catalog(i: Identity): CheckedIO[ArchiveFailure,McpRunCatalog] = ArchiveIO.checked(runs.catalog(i))
  def start(i: Identity,connection: McpRunConnection,instance: UUID,run: UUID,prompt: String): CheckedIO[ArchiveFailure,Unit] =
    ArchiveIO.checked(runs.start(i,connection,instance,run,prompt).void)
  def cancel(i: Identity,instance: UUID,run: UUID): CheckedIO[ArchiveFailure,Unit] = ArchiveIO.checked(runs.cancel(i,instance,run).void)
  def read(i: Identity,handle: McpReadHandle): CheckedIO[ArchiveFailure,McpRunSnapshot] =
    ArchiveIO.checked(runs.read(i,handle.instanceId,handle.runId,handle.afterSequence,handle.limit))
}

final class BrowserRpc(dispatch: BrowserDispatch[CheckedIO],runs: McpTestRuns,wire: McpTestWire) {
  def connection(id: UUID): Resource[IO,McpRunConnection] = runs.connection(id)

  /** The MCP-test operations: `execute` answers them with a handle that the socket's outgoing stream reads later
    * (`materialize`), so how they end is not known when `execute` returns. */
  def answersWithHandle(operation: Operation): Boolean = operation match {
    case _: Operation.McpTestTools | _: Operation.StartMcpTest | _: Operation.ReadMcpTest | _: Operation.CancelMcpTest => true
    case _ => false
  }
  def isControl(operation: Operation): Boolean = answersWithHandle(operation) || (operation match {
    case _: Operation.Logout | _: Operation.ExpressionHints | _: Operation.ModelUsage => true
    case _ => false
  })

  def ordinary(identity: Identity,envelope: ClientEnvelope,version: String): IO[Result] = dispatch.ordinary(identity,envelope,version).rethrow
  def execute(identity: Identity,envelope: ClientEnvelope,version: String,connection: McpRunConnection): IO[BrowserReply] =
    dispatch.execute(identity,envelope,version,connection).rethrow

  /** Called only when the socket's outgoing stream pulls a queued handle. */
  def materialize(reply: BrowserReply,currentIdentity: IO[Identity],version: String,protocol: VersionedWire): IO[Json] =
    dispatch.materialize(reply,ArchiveIO.checked(currentIdentity),version).rethrow.map {
      case BrowserFrame.Envelope(envelope) => protocol.encodeServer(version,envelope)
      case BrowserFrame.Catalog(id,value) => wire.encode(ServerEnvelope(id,wire.catalog(value)),version)
      case BrowserFrame.Snapshot(id,value) => wire.encode(ServerEnvelope(id,wire.snapshot(value)),version)
    }
}
