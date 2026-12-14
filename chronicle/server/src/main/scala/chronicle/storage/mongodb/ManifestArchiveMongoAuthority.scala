package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID
import ponygirls.mongodb.{Doc, Query, ReadUnit, Stored}
import ponygirls.retrieval.{Incarnation, ManifestHead, ManifestVectorForm, RetrievalReads, StageToken}

private[mongodb] object ManifestArchiveMongoAuthority {
  import MongoRestoredPublicationRead.Installation
  final case class Publication(source: StoredSource, policy: Indexing, generation: StoredGeneration, life: Incarnation,
    head: ManifestHead, installation: Installation)
}

/** An index head is not installation authority. Authenticate the selected installation, independently of
  * the queried rank and of any selected physical piece, in the same archive snapshot. */
private[mongodb] final class ManifestArchiveMongoAuthority(unit: ReadUnit, statements: ManifestArchiveMongoStatements,
    pieces: RetrievalReads) {
  import ManifestArchiveMongoAuthority.Publication
  import MongoRestoredPublicationRead.{Installation, stored}
  import ManifestArchiveMongoStatements.mismatch
  import PiecesPreparationJournal.{Key, Origin, Receipt, State}

  private val sources = scala.collection.mutable.Map.empty[UUID, (StoredSource, Indexing)]
  private val publications = scala.collection.mutable.Map.empty[UUID, Publication]
  def source(id: UUID): (StoredSource, Indexing) = sources.getOrElseUpdate(id, {
    val source = statements.readable(id).getOrElse(mismatch())
    val policy = statements.indexing(source.owner)
    if (!policy.allowed) mismatch()
    source -> policy
  })
  def publication(id: UUID): Publication = publications.getOrElseUpdate(id, stored {
    val (sourceRow, policy) = source(id)
    val pointer = sourceRow.published.getOrElse(mismatch())
    val generation = GenerationDocs.get(unit, pointer.generation, statements.within).filter(g =>
      g.source == id && g.revision == pointer.revision && g.published && g.current).getOrElse(mismatch())
    val life = pieces.incarnation(id.toString)
    val head = pieces.manifestHead(id.toString).getOrElse(mismatch())
    statements.check()
    val attemptKey = Key(id, pointer.generation)
    val collection = MongoPiecesJournalDocs.collection
    val candidate = Keys.under(Keys.id(id), Keys.id(pointer.generation))
    val latest = collection.in(unit).first(ContentRows.bounded(Query(candidate).sorted(Doc("_id" -> Doc.int(-1))), statements.within))
      .map(MongoPiecesJournalDocs.attempt)
    val installation = MongoRestoredPublicationRead.ordinary(attemptKey, latest, life, head) match {
      case Some(attempt) =>
        pointer match {
          case PublishedGeneration.Lineage(_, _, lineage, version) if generation.lineageId.contains(lineage) && generation.version.contains(version) => ()
          case _ => mismatch()
        }
        val bindingRow = Revisions.collection.in(unit).first(ContentRows.bounded(Query.id(Revisions.key(id, pointer.revision))
          .projected(ContentRows.only("binding")), statements.within)).getOrElse(mismatch())
        val binding = ContentRows.uuid(Revisions.collection, "binding", Stored(Revisions.collection.name, bindingRow).text("binding"))
        val origin = attempt.binding.origin match {
          case Origin.Claimed(job, run, _, _) => generation.publishingJob.contains(job) && generation.publishingRun.contains(run)
          case Origin.PublishedFill =>
            // A jobless fill starts without an installed head and names this publication, not its predecessor.
            attempt.binding.pointer.contains(generation.id) && attempt.reason.isEmpty &&
              attempt.binding.indexed.exists(i => i.expected.isEmpty && i.form == ManifestVectorForm.Float32) &&
              attempt.stage.contains(StageToken(SessionProjection.piecesNamespace, id.toString, life, head.pin.version, head.pin.id))
        }
        if (!life.live || !origin || attempt.key != attemptKey || attempt.state != State.Sealed || attempt.binding.owner != sourceRow.owner ||
          attempt.binding.revision != generation.revision || attempt.binding.revisionBinding != binding || attempt.binding.profile != generation.profile ||
          attempt.binding.count != generation.pieces || !attempt.binding.indexed.exists(_.incarnation == life) ||
          !attempt.version.contains(head.pin.version) || !attempt.receipt.contains(Receipt.Installed(head.pin))) mismatch()
        Installation.Ordinary
      case None =>
        val _ = MongoRestoredPublicationRead.authenticate(unit, sourceRow, generation, life, head, pieces, () => statements.within,
          () => { statements.check(); () => statements.check() })
        Installation.Restored
    }
    Publication(sourceRow, policy, generation, life, head, installation)
  })
}
