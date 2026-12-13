package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.{DomainError, StorageMaintenance}
import com.mongodb.client.model.{Aggregates, Filters}
import java.util.UUID
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, Query, Stored, WriteUnit}

/** What one unit removes of what publications left: documents taken in the order of their keys, at most `keys` of
  * them and no more than `bounds` admit of documents and index entries, counted as they are taken. The document of a
  * piece's words has an index entry for each of its words, so the words are counted before a document is taken, by a
  * statement that fetches none of them. A unit that is asked for more than it may take leaves the rest ([[more]]).
  * Where the first thing asked of a unit does not fit a unit by itself, the unit is refused, `UnitTooLarge`, before
  * it has written: a removal either goes on or says that it cannot.
  *
  * @param beside the documents that the unit writes beside what it removes, and `besideEntries` their index
  *               entries: its own record of how far it came */
private[mongodb] final class Removal(unit: WriteUnit, keys: Int, bounds: UnitBounds, beside: Long, besideEntries: Long) {
  private var taken = 0
  private var documents = beside
  private var entries = besideEntries
  private var left = false
  /** Whether something that the unit was asked to remove is left for a later unit. */
  def more: Boolean = left
  private def span(first: String, last: String): Bson = Filters.and(Filters.gte("_id", first), Filters.lte("_id", last))
  private val keyAlone: Bson = Doc("_id" -> Doc.int(1))

  /** Removes the documents of `collection` in `range`, a collection without an index over an array, as many as the
    * unit may still take. */
  def rows(collection: Collection, range: Bson): Unit = {
    val room = math.min((keys - taken).toLong, math.min(bounds.documents - documents, (bounds.indexEntries - entries) / collection.entries))
    if (room <= 0L && taken == 0) bounds.admit(documents + 1L, entries + collection.entries)
    if (room <= 0L) left = true else {
      val found = collection.in(unit).all(Query(range).sorted(ContentRows.ascending).projected(keyAlone).limited(Math.toIntExact(room) + 1)).map(document => Stored(collection.name, document).id)
      val removed = found.take(Math.toIntExact(room))
      if (removed.nonEmpty) {
        collection.in(unit).deleteAll(span(removed.head, removed.last))
        taken += removed.size
        documents += removed.size
        entries += removed.size.toLong * collection.entries
      }
      if (found.size > removed.size) left = true
    }
  }

  private var selectedPieces = Vector.empty[String]
  def consumedSlice(origin: UUID, lo: Long, until: Long): Boolean =
    selectedPieces.iterator.sameElements((lo until until).iterator.map(n => PieceDocs.key(origin, Math.toIntExact(n))))

  /** Removes what makes the pieces in `range` searchable, their documents of words and of vectors, and with `whole`
    * the pieces themselves, piece by piece in the order of their keys, as many as the unit may still take. Answers
    * the key of the last piece it removed. */
  def pieces(range: Bson, whole: Boolean): Option[String] = {
    val others = List(SearchDocs.vectors) ++ Option.when(whole)(PieceDocs.collection)
    val room = keys - taken
    val found = if (room <= 0) Vector.empty else SearchDocs.words.in(unit).aggregate(Seq(Aggregates.`match`(range), Aggregates.sort(ContentRows.ascending), Aggregates.limit(room + 1),
      Aggregates.project(Doc(Removal.Words -> Doc("$size" -> Doc.text("$" + SearchEntry.Words))))), None).map { document =>
      val stored = Stored(SearchDocs.words.name, document)
      stored.id -> (SearchDocs.wordEntries(stored.int(Removal.Words)).toLong + others.map(_.entries).sum)
    }
    var count = 0
    def fits: Boolean = count < math.min(found.size, room) && documents + 1L + others.size <= bounds.documents && entries + found(count)._2 <= bounds.indexEntries
    while (fits) {
      documents += 1L + others.size
      entries += found(count)._2
      count += 1
    }
    if (count == 0 && taken == 0 && found.nonEmpty) bounds.admit(documents + 1L + others.size, entries + found.head._2)
    selectedPieces = found.iterator.take(count).map(_._1).toVector
    if (count > 0) {
      import scala.jdk.CollectionConverters.*
      // A wordless piece between two word rows was not charged. Its native rows go through the bounded
      // single-key sweeps, not the span between those two rows.
      val selected = Filters.in("_id", selectedPieces.asJava)
      (SearchDocs.words :: others).foreach(_.in(unit).deleteAll(selected))
      taken += count
    }
    if (room <= 0 || count < found.size) left = true
    found.lift(count - 1).map(_._1)
  }
}
private[mongodb] object Removal {
  /** The name under which a statement answers the count of a document's words. */
  private val Words = "n"
}

/** What publications leave to remove, removed in bounded units (`SessionArchive.retire`; `sweepStaged` and `retire`
  * of `StorageMaintenance`). A unit that deletes the names by which readers select (a staged generation's document,
  * a source's published generation) records what is left to remove as an entry ([[Leftover]]); the units here
  * complete the entries.
  *
  * '''Bounded.''' A unit takes at most `PublicationLimits.maintenanceRows` keys and what the bounds of every unit
  * admit ([[Removal]]), and writes its entry: so it holds the writers' queue of its process for a fraction of a
  * second. A pass makes as many units as its work needs, each a unit of its own. A unit decides in its own state: it
  * reads its entry again, and a sweep reads the staged generation and its job again, so that it and a writer of the
  * same job take effect one after the other.
  *
  * '''Idempotent and resumable.''' An entry is its own cursor: the unit that removes a part of what it names moves
  * it on, and the unit that finds nothing more deletes it in the same unit. A pass may fail between any two units:
  * the units before stay, and a later pass does the rest. Of two passes at once in two processes one may be refused
  * for the other (`conflict-with-writer`), with the units that it ended in effect.
  *
  * '''What is removed.'''
  *  - Of a staged generation that was deleted ([[Leftover.Staged]]): its pieces with what makes them searchable, its
  *    passages, its spans and its changes of its lineage's tag counts. No reader could select any of them: a view of
  *    a staged generation is not found, and no scope document names one.
  *  - Of a lineage that a root's switch replaced ([[Leftover.Lineage]]): the words and the vectors of the pieces
  *    that its versions wrote, version by version, and then its tag counts. Only in a unit that reads the source's
  *    published generation off that lineage: so a state that shows the vectors gone shows the moved pointer too,
  *    which a publication's read of its parent asks before it reads a vector. A lineage whose version is the source's
  *    published generation again keeps everything, and its entry goes.
  *  - Of the pieces that a later version of a lineage put pieces of its own in the place of ([[Leftover.Range]]):
  *    their words and their vectors.
  *  - Of generations retired by a rebuild: their search entries and published payload. Their generation documents
  *    remain as retired pins. Ordinary replacement does not retire pins or remove the payload of their views.
  * No search changes a hit: a search selects by the runs of the scope documents, which name
  * nothing that a step removes. */
private[mongodb] final class Retiring(storage: StorageUnits) {
  /** The entries and the staged generations that one statement reads. */
  private val Page = 1000
  private def paged[A](read: Option[A] => Vector[A]): Vector[A] = {
    val found = Vector.newBuilder[A]
    var last = read(None)
    found ++= last
    while (last.size == Page) { last = read(last.lastOption); found ++= last }
    found.result()
  }
  private def complete(entry: Leftover): Unit = while (storage.unit(Units.Retire)(step(_, entry))) {}
  /** The entries of the source `source` that `selected` selects, each completed. */
  def left(source: UUID, selected: Leftover => Boolean): Unit =
    storage.reading(unit => paged[Leftover](last => Leftovers.of(unit, source, last.map(_.key), Page))).filter(selected).foreach(complete)
  /** The entries of every source that `selected` selects, each completed. */
  def all(selected: Leftover => Boolean): Unit = storage.reading(unit => paged[Leftover](last => Leftovers.all(unit, last.map(_.key), Page))).filter(selected).foreach(complete)

  /** One unit of the entry that `named` names, as the unit's state holds it: whether another is to follow. An entry
    * that is gone has no work. */
  def step(unit: WriteUnit, named: Leftover): Boolean = Leftovers.get(unit, named.key).exists { entry =>
    val rows = storage.limits.publications.maintenanceRows
    val removal = new Removal(unit, rows, storage.limits.unit, 1L, Leftovers.collection.entries.toLong)
    val more = entry match {
      case Leftover.Staged(_, generation) =>
        val under = Keys.under(Keys.id(generation))
        removal.pieces(under, whole = true)
        List(SearchDocs.vectors, PieceDocs.collection, PassageDocs.collection, SpanDocs.collection, TagCounts.deltas.collection).foreach(removal.rows(_, under))
        removal.more
      case Leftover.Rebuilt(_, generation) =>
        val under = Keys.under(Keys.id(generation))
        removal.pieces(under, whole = true)
        List(SearchDocs.vectors, PieceDocs.collection, PassageDocs.collection, SpanDocs.collection, TagCounts.counts.collection).foreach(removal.rows(_, under))
        removal.more
      case Leftover.Lineage(source, lineage, next) =>
        !Sources.get(unit, source).flatMap(_.published).exists {
          case PublishedGeneration.Lineage(_, _, id, _) => id == lineage
          case _: PublishedGeneration.Flat => false
        } && (GenerationDocs.versionOf(unit, lineage, next) match {
          case Some(generation) =>
            val under = Keys.under(Keys.id(generation))
            removal.pieces(under, whole = false)
            removal.rows(SearchDocs.vectors, under)
            if (!removal.more) Leftovers.put(unit, Leftover.Lineage(source, lineage, next + 1))
            true
          case None =>
            removal.rows(TagCounts.counts.collection, Keys.under(Keys.id(lineage)))
            removal.more
        })
      case range @ Leftover.Range(_, origin, _, lo, hi) =>
        val until = math.min(hi, lo + rows)
        val keys = ContentRows.between(PieceDocs.key(origin, Math.toIntExact(lo)), PieceDocs.key(origin, Math.toIntExact(until)))
        removal.pieces(keys, whole = false)
        if (!removal.more) removal.rows(SearchDocs.vectors, keys)
        // A word frontier cannot pass a vector-only key. On an incomplete slice the deletes themselves
        // are progress: its indexed seeks start at the same lower bound but never revisit deleted keys.
        val reached = if (removal.more && !removal.consumedSlice(origin, lo, until)) lo else until
        if (reached < hi && reached != lo) Leftovers.put(unit, range.copy(lo = reached))
        reached < hi
    }
    if (!more) Leftovers.delete(unit, entry)
    more
  }

  /** No run continues it: it is abandoned, or its job is not Queued or Running with the run that staged it. */
  private def gone(staging: StoredStaging, job: Option[StoredJob]): Boolean = staging.abandoned || !job.exists(of => of.unfinished && of.run == staging.run)
  /** `sweepStaged`: delete staged generations of unpurged sources that no run continues, each in a unit that reads
    * it and its job again and advances the security epoch by one; then remove what those generations left.
    * The scan leaves purged cursors to `deletePurged` before reading any jobs. A unit of the sweep writes four
    * documents at the most. */
  def sweep(): Unit = {
    val stale = storage.reading { unit =>
      val staged = paged[StoredStaging](last => StagedDocs.sweepPage(unit, last.map(found => StagedDocs.key(found.job, found.run)), Page))
      val jobs = JobDocs.all(unit, staged.map(_.job).distinct).map(job => job.id -> job).toMap
      staged.filter(staging => gone(staging, jobs.get(staging.job)))
    }
    // Recheck the tombstone in case the source was purged after the sweep snapshot.
    stale.foreach(staging => storage.unit(Units.SweepStaged) { unit =>
      StagedDocs.get(unit, staging.job, staging.run).filter(current => current.generation == staging.generation && gone(current, JobDocs.get(unit, staging.job)) && !Sources.get(unit, current.source).exists(_.tombstone)).foreach { current =>
        storage.limits.unit.admit(Publication.DeletedDocuments + 1L, Publication.DeletedEntries + Epochs.collection.entries)
        Publication.deleted(unit, current)
        Epochs.secure(unit, 1)
      }
    })
    all(Retiring.staged)
  }
}
private[mongodb] object Retiring {
  /** What the switches left: the entries of replaced lineages and of superseded pieces. */
  def switched(entry: Leftover): Boolean = entry match {
    case _: Leftover.Lineage | _: Leftover.Range | _: Leftover.Rebuilt => true
    case _: Leftover.Staged => false
  }
  /** What deleted staged generations left. */
  def staged(entry: Leftover): Boolean = !switched(entry)
}

/** [[StorageMaintenance]] on this store. `sweepStaged` is [[Retiring]]'s. `retire` completes what the switches of
  * every source left ([[Retiring]]) and then removes what ended jobs kept for their windows and the units that ended
  * them left to remove (`ended`: `CheckpointPorts.clearEnded`, step by step until nothing is left). The final
  * phase is [[PartRetiring]]'s bounded pass over ended-run embedding parts. A pass that fails between two units
  * has done the units before. `deletePurged` removes what the purge left in bounded, resumable units ([[PurgedSources]]).
  * [[UploadSweep]] expires and cleans uploads. There is no candidate mask to prune (Find reads the folds that
  * the pieces of the messages hold) and no store tuning step; those steps
  * succeed and change nothing. The joined store supplies its own index upkeep; unjoined storage has no manifest queues. */
private[mongodb] final class MongoMaintenance(retiring: Retiring, partRetiring: PartRetiring, purged: PurgedSources,
    ended: () => Boolean, uploads: UploadSweep, indexUpkeep: IO[Unit]) extends StorageMaintenance {
  def pruneCandidates: IO[Unit] = IO.unit
  def deletePurged: IO[Unit] = purged.complete()
  def sweepUploads: IO[Unit] = IO.blocking(uploads.run())
  def tune: IO[Unit] = IO.unit
  def sweepStaged: IO[Unit] = IO.blocking(retiring.sweep())
  def retire: IO[Unit] = IO.blocking {
    retiring.all(Retiring.switched)
    while (ended()) {}
    partRetiring.pass()
  }
  def collectIndex: IO[Unit] = indexUpkeep
}
