package chronicle

import cats.effect.IO
import cats.syntax.all.*
import chronicle.api.*
import ponygirls.runtime.CheckedIO

/** Cats-facing edge for HTTP, MCP and existing callers. The request keeps its fiber; typed failures are raised
  * as the very same instances for the transport's response and telemetry handlers. */
final class Application(private[chronicle] val service: ArchiveApplication[CheckedIO]) {
  def collectorProgress(i: Identity,r: CollectorProgressUpdate): IO[CollectorProgressAck] = service.collectorProgress(i,r).rethrow
  def operationVersion(i: Identity,e: ClientEnvelope,version: String): IO[Result] = service.operationVersion(i,e,version).rethrow
  def operation(i: Identity,e: ClientEnvelope): IO[Result] = service.operation(i,e).rethrow
  def job(i: Identity,e: ClientEnvelope): IO[JobAnswer] = service.job(i,e).rethrow
  def contextReadAccess(expected: Identity,fresh: IO[Identity]): IO[ReadAccess[CheckedIO]] =
    service.contextReadAccess(expected,ArchiveIO.checked(fresh)).rethrow
  def read(access: ReadAccess[CheckedIO],operation: Operation): IO[Result] = service.read(access,operation).rethrow
  def toolAccess(i: Identity,call: ArchiveTool,context: IO[ReadAccess[CheckedIO]]): IO[ReadAccess[CheckedIO]] =
    service.toolAccess(i,call,ArchiveIO.checked(context)).rethrow
  def tool[A](access: ReadAccess[CheckedIO],call: ArchiveTool)(render: (Result,Option[String]) => A): IO[A] =
    service.tool(access,call)(render).rethrow
}

object Application {
  /** What Search answers, with the code `embedding-held`, when the embedding of its query is refused by the hold
    * ([[EmbeddingHeld]]: the embedding service reports another manifest than the bound one, and nothing was sent). The
    * server answers no other mode than the one asked; a client may ask again for the lexical one. Archive search
    * answers every failed query embedding `unavailable`. */
  val embeddingHeld = "semantic and hybrid search are held: the embedding service reports another model than the index was built with; word search is not affected"
  /** What Search answers, `unavailable`, when the answer to the embedding of its query is refused for its stamp
    * (`model-identity` that is no hold): it says what was observed of that answer and nothing of what the service
    * reports. */
  val embeddingStampRefused = "semantic and hybrid search failed: an answer of the embedding service does not carry the stamp of the model the index was built with; word search is not affected"
  /** What a semantic or hybrid Search and an archive search with a text operand in such a mode answer, with the code
    * `embedding-change`, while a session that the reader may read waits to be embedded again as it stands after a
    * change of the embedding model ([[SearchIndex.embeddingProgress]]: `pending` above 0). The two numbers are the
    * progress: of the reader's embedded and pending sessions, `embedded` are done; a waiting session is in neither.
    * The server answers no other mode than the one asked; a client may ask again for the lexical one. */
  def embeddingChange(embedded: Long,pending: Long): String =
    s"semantic and hybrid search are refused while the archive is embedded again after a change of the embedding model: $embedded of ${embedded+pending} sessions that you can read are embedded; word search is not affected"
}
