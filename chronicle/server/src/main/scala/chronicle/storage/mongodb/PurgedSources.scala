package chronicle.storage.mongodb

import cats.effect.IO
import com.mongodb.client.model.{Aggregates, Filters}
import java.util.UUID
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, Index, Query, ReadUnit, Stored, WriteUnit}

/** A tombstone removes admission to the source in the receipt's unit. A separate durable queue keeps the source
  * discoverable to maintenance until all its dependent rows have gone. Maintenance retains each job, generation
  * and staging document as a cursor until the rows named by it are gone. */
private[mongodb] final class PurgedSources(storage: StorageUnits) {
  import PurgedSources.*

  def mark(view: WriteUnit, changes: AccountWrites, owner: String, id: UUID): Boolean = Sources.get(view, id).exists { source =>
    if (source.owner != owner) false
    else {
      if (!source.tombstone) {
        val ingest = Ingests.get(view, owner, source.key)
        val scope = Published.get(view, id)
        val upload = UploadRows.open(view, owner, source.key).size
        changes.admit(3L + ingest.size + scope.size + upload, Sources.collection.entries + Epochs.collection.entries + queue.entries +
          ingest.size * Ingests.collection.entries + scope.size * Published.collection.entries + upload * UploadRows.EndedWrite)
        MongoFilePurge.abortUploads(view, source, storage.limits.unit)
        Sources.collection.in(view).put(Sources.document(source.copy(tombstone = true, published = None, producer = "", subagent = None)))
        if (scope.nonEmpty) Published.collection.in(view).delete(id.toString)
        if (ingest.nonEmpty) Ingests.delete(view, owner, source.key)
        queue.in(view).insert(Doc("_id" -> Doc.text(id.toString), "owner" -> Doc.text(owner)))
        Epochs.secure(view, 1)
        changes.purgeIndex(id)
      }
      true
    }
  }

  def complete(): IO[Unit] = {
    val sources = storage.files match {
      case MongoFilePlacement.Native => IO.blocking(storage.unit(Step)(step)).iterateWhile(identity).void
      case external: MongoFilePlacement.External => IO.blocking {
        val cleanup = new MongoExternalFileCleanup(storage, external)
        def advance(): Boolean = storage.reading(view => first(view, queue, Query.all)).exists { marker =>
          val source = ContentRows.uuid(queue, "_id", marker.id)
          if (!cleanup.purge(source)) false
          else {
            // Cleanup authorizes only this marker. A concurrent purge may insert a different first marker,
            // or another maintenance pass may already have removed this one.
            storage.unit(Step)(view => first(view, queue, Query.id(marker.id)).foreach(step(view, _)))
            true
          }
        }
        while (advance()) {}
      }
    }
    sources *> IO.blocking(storage.unit(SharingStep)(view => Sharing.clearDeleted(view, storage.limits.publications.maintenanceRows, storage.limits.unit))).iterateWhile(identity).void
  }

  private def step(view: WriteUnit): Boolean = first(view, queue, Query.all).exists(step(view, _))
  private def step(view: WriteUnit, marker: Stored): Boolean = {
    val source = ContentRows.uuid(queue, "_id", marker.id)
    val range = Keys.under(Keys.id(source))
    val erased = files(view, source) || ContinuedRuns.eraseSource(view, source, storage.limits.publications.maintenanceRows, storage.limits.unit) ||
      Rebuilds.eraseSource(view, source, storage.limits.unit) ||
      first(view, GenerationDocs.collection, Query(Filters.eq("source", source.toString))).exists { generation =>
        val id = ContentRows.uuid(GenerationDocs.collection, "_id", generation.id)
        eraseGeneration(view, id) || remove(view, GenerationDocs.collection, Filters.eq("_id", generation.id))
      } || first(view, JobDocs.collection, Query(Filters.eq("source", source.toString))).exists { job =>
        val jobRange = Keys.under(Keys.id(ContentRows.uuid(JobDocs.collection, "_id", job.id)))
        first(view, StagedDocs.collection, Query(jobRange).projected(ContentRows.only("generation"))).exists { staged =>
          val generation = ContentRows.uuid(StagedDocs.collection, "generation", staged.text("generation"))
          eraseGeneration(view, generation) || remove(view, StagedDocs.collection, Filters.eq("_id", staged.id))
        } || jobRows.exists(remove(view, _, jobRange)) || eraseWindowReferences(view, job.id) ||
          remove(view, JobDocs.collection, Filters.eq("_id", job.id))
      } || Leftovers.of(view, source, None, 1).headOption.exists { left =>
        val rows = left match {
          case Leftover.Staged(_, generation) => eraseGeneration(view, generation)
          case Leftover.Rebuilt(_, generation) => eraseGeneration(view, generation)
          case Leftover.Lineage(_, lineage, _) => eraseGeneration(view, lineage)
          case Leftover.Range(_, origin, _, _, _) => eraseGeneration(view, origin)
        }
        rows || remove(view, Leftovers.collection, Filters.eq("_id", left.key))
      }
    if (!erased) remove(view, queue, Filters.eq("_id", marker.id))
    true
  }

  /** The revision rows, heads, pieces and raw strides of the source and the staging of its uploads: by the byte-capped
    * clean-up of the files' unit, one cap for the unit ([[MongoFilePurge.deleteContent]]), not by the row count of
    * [[remove]]. It is the first work of the unit, and a unit that wrote something in it ends there. */
  private def files(view: WriteUnit, source: UUID): Boolean = storage.files match {
    case MongoFilePlacement.Native =>
      MongoFilePurge.deleteContent(view, source, Sources.get(view, source), storage.limits.unit, storage.limits.content)
    case _: MongoFilePlacement.External =>
      val limits = storage.limits
      val ranges = Vector(Revisions.collection, Pieces.collection, Heads.collection).map(_ -> MongoFileBytes.source(source))
      val left = Ingest.clear(view, ranges, limits.unit.documents.toLong, limits.unit.indexEntries.toLong, limits.content)
      chronicle.Check(!left.exists((collection, range) => !view.wrote && collection.in(view).first(Query(range).projected(ContentRows.keyAlone)).nonEmpty),
        "internal", "external purged transcript cleanup made no progress")
      view.wrote
  }

  private def eraseGeneration(view: WriteUnit, id: UUID): Boolean = {
    val range = Keys.under(Keys.id(id))
    val words = new Removal(view, storage.limits.publications.maintenanceRows, storage.limits.unit, 0L, 0L)
    words.pieces(range, whole = false).nonEmpty || generationRows.exists(remove(view, _, range))
  }

  private def eraseWindowReferences(view: WriteUnit, job: String): Boolean =
    WindowLeftovers.collection.in(view).first(Query(Filters.or(Filters.eq("_id", job), Filters.eq("jobs", job))).sorted(ContentRows.ascending)).exists { doc =>
      val entry = WindowLeftovers.leftover(doc)
      val jobs = entry.jobs.filterNot(_.toString == job)
      val rewritten = if (jobs.isEmpty) WindowLeftovers.removing(entry)
        else if (entry.first.toString == job) WindowLeftovers.removing(entry).and(WindowLeftovers.inserting(StoredLeftover(UUID.randomUUID(), jobs)))
        else WindowLeftovers.putting(entry.copy(jobs = jobs))
      storage.limits.unit.admit(rewritten.documents, rewritten.indexEntries)
      rewritten.write(view)
      true
    }

  private def first(view: ReadUnit, collection: Collection, query: Query): Option[Stored] =
    collection.in(view).first(query.sorted(ContentRows.ascending)).map(Stored(collection.name, _))

  private def remove(view: WriteUnit, collection: Collection, range: Bson): Boolean = {
    val bounds = storage.limits.unit
    val room = math.min(storage.limits.publications.maintenanceRows, math.min(bounds.documents, bounds.indexEntries / collection.entries))
    bounds.admit(1, collection.entries)
    val ids = collection.in(view).all(Query(range).projected(ContentRows.only("_id")).sorted(ContentRows.ascending).limited(room))
      .map(Stored(collection.name, _).id)
    if (ids.nonEmpty) collection.in(view).deleteAll(Filters.in("_id", ids*))
    ids.nonEmpty
  }
}

private[mongodb] object PurgedSources {
  val queue = Collection("ch_purged_sources", Vector(Index("owner", Doc("owner" -> Doc.int(1)), unique = false)))
  private val Marker = "purgeMarker"
  /** Keep only unmarked sources in the unit's snapshot, without bringing marker IDs to the caller. */
  def excludingMarked(sourceField: String): Vector[Bson] = Vector(
    Aggregates.lookup(queue.name, sourceField, "_id", Marker), Aggregates.`match`(Filters.exists(s"$Marker.0", false)), Aggregates.unset(Marker))
  private val Step = "deletePurged"
  private val SharingStep = "deletePurgedGroups"
  // Ingest receipts retain only IDs and the digest and still decide replay after cleanup. The raw files' strides are
  // removed, with the other rows of `sourceRows` and the uploads' staging, by `MongoFilePurge.deleteContent`.
  val sourceRows = Vector(Revisions.collection, Heads.collection, Pieces.collection, RawStrides.collection)
  private val jobRows = Vector(Attempts.collection, Windows.collection, Work.collection, Values.collection, EndedWindows.collection)
  private val generationRows = Vector(SearchDocs.vectors, PieceDocs.collection, PassageDocs.collection, SpanDocs.collection,
    TagCounts.deltas.collection, TagCounts.counts.collection)
}
