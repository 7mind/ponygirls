package chronicle

import chronicle.api.*
import izumi.functional.bio.{Error2,F}
import java.util.UUID

final case class McpReadHandle(requestId: UUID,instanceId: UUID,runId: UUID,afterSequence: Long,limit: Int)

enum BrowserReply {
  case Ordinary(envelope: ServerEnvelope,authority: Identity)
  case CommittedLogout(envelope: ServerEnvelope)
  case Control(envelope: ServerEnvelope)
  case McpRead(handle: McpReadHandle)
  case McpCatalog(requestId: UUID)
}

/** A handle is materialized only at delivery, after reauthorization. No payload from the registry is queued. */
private[chronicle] enum BrowserFrame {
  case Envelope(value: ServerEnvelope)
  case Catalog(id: UUID,value: McpRunCatalog)
  case Snapshot(id: UUID,value: McpRunSnapshot)
}

private[chronicle] trait BrowserTests[F[+_,+_]] {
  def supported(version: String): Boolean
  def versionRequirement: String
  def catalog(i: Identity): F[ArchiveFailure,McpRunCatalog]
  def start(i: Identity,connection: McpRunConnection,instance: UUID,run: UUID,prompt: String): F[ArchiveFailure,Unit]
  def cancel(i: Identity,instance: UUID,run: UUID): F[ArchiveFailure,Unit]
  def read(i: Identity,handle: McpReadHandle): F[ArchiveFailure,McpRunSnapshot]
}

private[chronicle] trait BrowserDispatch[F[+_,+_]] {
  def ordinary(identity: Identity,envelope: ClientEnvelope,version: String): F[ArchiveCommandFailure,Result]
  def execute(identity: Identity,envelope: ClientEnvelope,version: String,connection: McpRunConnection): F[ArchiveCommandFailure,BrowserReply]
  def materialize(reply: BrowserReply,current: F[ArchiveFailure,Identity],version: String): F[ArchiveFailure,BrowserFrame]
}

private[chronicle] object BrowserDispatch {
  final class Impl[F[+_,+_]: Error2](app: ArchiveApplication[F],runs: BrowserTests[F]) extends BrowserDispatch[F] {
    private val initialReadLimit=1
    private def supported(version: String): F[DomainError,Unit] =
      F.fromEither(ArchiveCheck(Check(runs.supported(version),"version-mismatch",runs.versionRequirement)))

    def ordinary(identity: Identity,envelope: ClientEnvelope,version: String): F[ArchiveCommandFailure,Result] =
      app.operationVersion(identity,envelope,version)

    def execute(identity: Identity,envelope: ClientEnvelope,version: String,connection: McpRunConnection): F[ArchiveCommandFailure,BrowserReply] = {
      def tester: F[DomainError,Unit] = supported(version).flatMap { _ => F.fromEither(ArchiveCheck {
        identity.requireBrowser()
        identity.requireScope(Scope.Read)
      }) }
      def read(instance: UUID,run: UUID,after: Long,limit: Int): BrowserReply =
        BrowserReply.McpRead(McpReadHandle(envelope.requestId,instance,run,after,limit))
      envelope.operation match {
        case _: Operation.McpTestTools => tester.as(BrowserReply.McpCatalog(envelope.requestId))
        case Operation.StartMcpTest(instance,run,prompt) =>
          tester.flatMap(_ => runs.start(identity,connection,instance,run,prompt)).as(read(instance,run,0L,initialReadLimit))
        case Operation.ReadMcpTest(instance,run,after,limit) =>
          tester.flatMap(_ => F.fromEither(ArchiveCheck(Check(after>=0 && limit>=1 && limit<=McpRunLimits.maximumReadEvents,"invalid","invalid event page bounds"))))
            .as(read(instance,run,after,limit))
        case Operation.CancelMcpTest(instance,run) =>
          tester.flatMap(_ => runs.cancel(identity,instance,run)).as(read(instance,run,0L,initialReadLimit))
        case _: Operation.Logout => ordinary(identity,envelope,version).map(result => BrowserReply.CommittedLogout(ServerEnvelope(envelope.requestId,result)))
        case _ => ordinary(identity,envelope,version).map(result => BrowserReply.Ordinary(ServerEnvelope(envelope.requestId,result),identity))
      }
    }

    def materialize(reply: BrowserReply,current: F[ArchiveFailure,Identity],version: String): F[ArchiveFailure,BrowserFrame] = reply match {
      case BrowserReply.Ordinary(envelope,authority) => current.flatMap { i => F.fromEither(ArchiveCheck {
        i.requireBrowser()
        Check(i.user.id==authority.user.id && i.credentialHash==authority.credentialHash,"unauthorized","session expired or revoked")
        BrowserFrame.Envelope(envelope)
      }) }
      // Only execute's committed Logout can acknowledge its own session revocation.
      case BrowserReply.CommittedLogout(envelope) => F.pure(BrowserFrame.Envelope(envelope))
      case BrowserReply.Control(envelope) => F.pure(BrowserFrame.Envelope(envelope))
      case BrowserReply.McpCatalog(id) => supported(version).flatMap(_ => current).flatMap(runs.catalog).map(BrowserFrame.Catalog(id,_))
      case BrowserReply.McpRead(handle) => supported(version).flatMap(_ => current).flatMap(runs.read(_,handle)).map(BrowserFrame.Snapshot(handle.requestId,_))
    }
  }
}
