package chronicle.storage.mongodb

import chronicle.{SearchPolicy, api}
import chronicle.storage.transfer.Refusal
import chronicle.storage.transfer.Manifest.*
import org.bson.BsonDocument

private[mongodb] object MongoTransferPublicationImportScope {
  import MongoTransferPublicationImportValues.*

  def pointer(r: Record.Generation): PublishedGeneration = r.lineage.fold[PublishedGeneration](
    PublishedGeneration.Flat(r.id.id, r.revision))(l => PublishedGeneration.Lineage(r.id.id, r.revision, l.id, l.version))

  def apply(row: Record.Generation, document: BsonDocument, owner: String, revision: DescribedRevision,
    tags: Iterable[String]): PublishedScope =
    if (row.lineage.isEmpty) Published.ofFlat(owner, document, revision, fail(row, Refusal.ManifestMismatch), PublicationLimits.production)
    else versioned(row, document, owner, revision.request, tags)

  /** The live scope points at a specific revision even while the source's content head advances. */
  private def versioned(row: Record.Generation, document: BsonDocument, owner: String, request: api.IngestRequest,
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
