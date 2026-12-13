package chronicle.storage.mongodb

import chronicle.{SearchPolicy, api}
import chronicle.storage.transfer.Refusal
import chronicle.storage.transfer.Manifest.*
import java.util.UUID
import org.bson.BsonDocument

private[mongodb] object MongoTransferPublicationImportScope {
  import MongoTransferPublicationImportValues.*

  /** The live scope points at a specific revision even while the source's content head advances. */
  def versioned(row: Record.Generation, document: BsonDocument, owner: String, request: api.IngestRequest,
    tags: Iterable[String]): PublishedScope = {
    val gen = GenerationDocs.generation(document)
    need(!gen.retired && gen.version.nonEmpty, row, Refusal.InvalidRecord)
    val described = request.metadata
    val (own, metadata) = Published.tagged(tags, described.tags)
    val scope = PublishedScope(gen.source, owner, gen.id, gen.lineage, gen.profile, gen.revision, gen.version.get,
      gen.current, gen.retired, Revisions.described(request), described.startedAt.flatMap(SearchPolicy.microsecond),
      described.project, described.gitBranch, Published.runs(gen.holds.piece, gen.pieces), own, metadata)
    need(Published.tagBytes(scope) <= PublicationLimits.production.tagBytes, row, Refusal.Limit)
    scope
  }
}
