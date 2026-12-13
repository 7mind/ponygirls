package chronicle.storage.mongodb

import chronicle.{Check, PiecesSweep}
import chronicle.PiecesPreparationJournal.{Attempt, Origin}
import chronicle.PiecesSweep.PruneKey
import com.mongodb.client.model.Filters
import java.util.UUID
import logstage.IzLogger
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, Query, ReadUnit, Stored}
import ponygirls.retrieval.Incarnation
import scala.collection.mutable.Queue
import scala.util.control.NonFatal

private[mongodb] object MongoPiecesSweepNotices {
  val collection = Collection("ch_pieces_prune", Vector.empty)
  val PruneUnit = "prunePiecesJournal"
  val AnchorUnit = "prunePiecesAnchor"

  private final case class Receipts(after: Option[String], skipped: Boolean, done: Boolean)
  private object Receipts {
    val start = Receipts(None, skipped = false, done = false)
  }
  private final case class Anchors(epoch: Option[Long], after: Option[String], done: Boolean)
  private object Anchors {
    val start = Anchors(None, None, done = false)
  }
  private final case class Notice(key: PruneKey, receipts: Receipts, anchors: Anchors) {
    def id: String = ordered(key)
    def document: BsonDocument = Doc("_id" -> Doc.text(id), "receiptAfter" -> Doc.optional(receipts.after)(Doc.text),
      "receiptSkipped" -> Doc.flag(receipts.skipped), "receiptDone" -> Doc.flag(receipts.done),
      "anchorEpoch" -> Doc.optional(anchors.epoch)(Doc.long), "anchorAfter" -> Doc.optional(anchors.after)(Doc.text),
      "anchorDone" -> Doc.flag(anchors.done))
  }
  private def ordered(key: PruneKey): String = key.candidate.fold(key.session.toString)(id => Keys.of(Keys.id(key.session), Keys.id(id)))
  private def keyOf(value: String): PruneKey = {
    def uuid(id: String): UUID = ContentRows.uuid(collection, "_id", id)
    value.split(Keys.Separator, -1).toList match {
      case session :: Nil => PruneKey(uuid(session), None)
      case session :: candidate :: Nil => PruneKey(uuid(session), Some(uuid(candidate)))
      case _ => ContentRows.broken(collection, "_id")
    }
  }
  private def notice(key: PruneKey, document: BsonDocument): Notice = {
    val row = Stored(collection.name, document)
    Notice(key, Receipts(row.textOption("receiptAfter"), row.flag("receiptSkipped"), row.flag("receiptDone")),
      Anchors(row.longOption("anchorEpoch"), row.textOption("anchorAfter"), row.flag("anchorDone")))
  }

  def enqueue(unit: SearchNative.Writing, key: PruneKey): Unit = {
    val rows = unit.in(collection.name)
    if (rows.get(ordered(key)).isEmpty) unit.journalMutation {
      unit.admit(1L, collection.entries.toLong)
      rows.insert(Notice(key, Receipts.start, Anchors.start).document)
    }
  }

  /** A fill can leave a late open checkpoint after the switch's notice has been consumed. If retirement leaves a
    * marker, put it back on the walk, even if an existing notice has already passed its position. Pointer
    * inequality proves nothing for an unpublished claimed attempt. */
  def retired(unit: ReadUnit, native: SearchNative.Writing, a: Attempt): Unit = {
    val session = a.key.session
    val candidate = a.key.candidate
    val rows = native.in(collection.name)
    Sources.get(unit, session).foreach { source =>
      val key = PruneKey(session, Some(candidate))
      if (source.tombstone) requeue(PruneKey(session, None))
      else if (!source.published.exists(_.generation == candidate) &&
          (a.binding.origin == Origin.PublishedFill || rows.get(ordered(key)).nonEmpty)) requeue(key)
    }
    def requeue(key: PruneKey): Unit = rows.get(ordered(key)) match {
      case None => enqueue(native, key)
      case Some(doc) =>
        val current = notice(key, doc)
        if (current.receipts != Receipts.start) native.journalMutation {
          native.admit(1L, collection.entries.toLong)
          rows.put(current.copy(receipts = Receipts.start).document)
        }
    }
  }

  private def seek(unit: ReadUnit, after: Option[PruneKey], through: Option[PruneKey], limit: Int,
      excluded: Set[PruneKey]): Vector[PruneKey] = {
    val bounds = after.map(k => Filters.gt("_id", ordered(k))).toVector ++ through.map(k => Filters.lte("_id", ordered(k))) ++
      Option.when(excluded.nonEmpty)(Filters.nin("_id", excluded.toVector.map(ordered)*))
    val range = if (bounds.isEmpty) Filters.empty() else Filters.and(bounds*)
    collection.in(unit).all(Query(range).sorted(ContentRows.ascending).projected(ContentRows.keyAlone).limited(limit))
      .map(row => keyOf(Stored(collection.name, row).id))
  }

  /** A notice proves that a specific UUID was published (and the switch consumed its stage). If legacy cleanup
    * has not removed its generation row, confirm that witness too; a staged generation cannot authorize pruning. */
  private def obsolete(unit: ReadUnit, key: PruneKey, source: StoredSource): Boolean =
    source.tombstone || key.candidate.exists(id => formerPublication(unit, source, id)(true))

  private def formerPublication(unit: ReadUnit, source: StoredSource, candidate: UUID)(absentWitness: => Boolean): Boolean =
    !source.published.exists(_.generation == candidate) &&
      Generations.get(unit, candidate).fold(absentWitness)(g => g.source == source.id && g.published)

  private def actionable(unit: ReadUnit, a: Attempt): Boolean = a.binding.origin match {
    case Origin.Claimed(job, run, _, _) => StagedDocs.get(unit, job, run).exists(s =>
      s.source == a.key.session && s.generation == a.key.candidate && !s.abandoned)
    case Origin.PublishedFill => false // The source pointer was checked in this unit.
  }

  private enum Phase(val unit: String) {
    case Receipt extends Phase(PruneUnit)
    case Anchor extends Phase(AnchorUnit)
  }
  private final case class Step(examined: Int, pruned: Int, acknowledged: Int, busy: Int, epoch: Option[Long])
  private val idle = Step(0, 0, 0, 0, None)
  private final case class AnchorCursor(key: PruneKey, epoch: Option[Long])
  private val lastCandidate = new UUID(-1L, -1L)

  final class Lane(storage: MongoStorage, search: MongoSearchUnits, budget: Int) {
    private var receiptCursor = Option.empty[PruneKey]
    private var anchorCursor = Option.empty[AnchorCursor]

    def receiptPass(logger: IzLogger, refused: (PruneKey, Throwable) => Unit): Unit =
      walk(Phase.Receipt, receiptCursor, (key, _) => receiptCursor = Some(key), Set.empty, logger, refused)

    // Do not change the same notice through the other frontier on its refusing pass. Exclude these bounded keys
    // before applying the page limit so they cannot take another notice's turn in the anchor walk.
    def anchorPass(logger: IzLogger, excluded: Set[PruneKey], refused: (PruneKey, Throwable) => Unit): Unit = {
      val from = anchorCursor.map { cursor =>
        val moved = cursor.epoch.exists(epoch => search.readForFill { (_, _, pieces, _) =>
          pieces.incarnation(cursor.key.session.toString).epoch != epoch
        })
        // If a detach reset this source's proof, start beyond the entire source. Its new notices must not
        // hide a waiting source. The wrap can still reach it, and its durable frontiers are untouched.
        if (moved) PruneKey(cursor.key.session, Some(lastCandidate)) else cursor.key
      }
      walk(Phase.Anchor, from, (key, epoch) => anchorCursor = Some(AnchorCursor(key, epoch)), excluded, logger, refused)
    }

    private def walk(phase: Phase, start: Option[PruneKey], advance: (PruneKey, Option[Long]) => Unit, excluded: Set[PruneKey],
        logger: IzLogger, refused: (PruneKey, Throwable) => Unit): Unit = {
      var remaining = budget
      var selected = 0
      var examined = 0
      var pruned = 0
      var acknowledged = 0
      var busy = 0
      val pending = Queue.empty[PruneKey]
      def visit(key: PruneKey, first: Boolean): Unit = {
        remaining -= 1
        if (first) {
          selected += 1
          // Scheduling advances even on refusal. Only the committing unit can move the notice's durable frontier.
          advance(key, None)
        }
        val result = try step(phase, key) catch {
          case error if MongoPiecesSweep.conflict(error) => idle.copy(busy = 1)
          case NonFatal(error) =>
            refused(key, error)
            val line = s"pieces sweep: ${phase.unit} refused session=${key.session} candidate=${key.candidate}"
            logger.info(s"$line")
            idle
        }
        if (first && result.epoch.nonEmpty) advance(key, result.epoch)
        if (result.examined > 0) pending.enqueue(key)
        examined += result.examined
        pruned += result.pruned
        acknowledged += result.acknowledged
        busy += result.busy
      }
      def scan(after: Option[PruneKey], through: Option[PruneKey]): Boolean = {
        val page = storage.reading(seek(_, after, through, remaining, excluded))
        page.foreach(visit(_, first = true))
        remaining > 0
      }
      try {
        if (scan(start, None) && start.nonEmpty) scan(None, start)
        // Give every selected notice its turn before spending spare turns on its next row. Each turn still
        // admits at most one journal row and the matching frontier change in their own transaction.
        while (remaining > 0 && pending.nonEmpty) visit(pending.dequeue(), first = false)
      } finally if (selected > 0) {
        val turns = budget - remaining
        val line = s"pieces sweep: ${phase.unit} notices=$selected turns=$turns examined=$examined pruned=$pruned acknowledged=$acknowledged busy=$busy"
        logger.info(s"$line")
      }
    }

    private def step(phase: Phase, key: PruneKey): Step = storage.unit(phase.unit) { unit =>
      search.jointOn(unit, MongoSearchUnits.Switches.Facts) { (scope, pieces, _) =>
        SearchNative.writing(unit, scope) { native =>
          val rows = native.in(collection.name)
          val authority = for {
            doc <- rows.get(ordered(key))
            source <- Sources.get(unit, key.session) if obsolete(unit, key, source)
          } yield (doc, source)
          authority.fold(idle) { (doc, source) =>
            val current = notice(key, doc)
            val journal = new MongoPiecesSweepJournal.Writing(native)
            val life = pieces.incarnation(key.session.toString)
            val (next, count, pruned) = phase match {
              case Phase.Receipt => pruneReceipts(unit, journal, current, source)
              case Phase.Anchor => pruneAnchors(unit, rows, journal, current, source, life)
            }
            // No old anchor can be created behind the frontier while this incarnation is unchanged: open
            // retirement keeps only current-life anchors. Newly opened rows must still prevent acknowledgement.
            val finished = next.receipts.done && next.anchors.done && next.anchors.epoch.contains(life.epoch)
            val acknowledge = finished && !journal.hasOpen(key)
            val saved = if (finished && !acknowledge) next.copy(receipts = Receipts.start) else next
            if (acknowledge || saved != current) native.journalMutation {
              native.admit(1L, collection.entries.toLong)
              if (acknowledge) Check(rows.delete(current.id), "internal", "pieces prune notice disappeared")
              else rows.put(saved.document)
            }
            Step(count, pruned, if (acknowledge) 1 else 0, 0, Option.when(phase == Phase.Anchor)(life.epoch))
          }
        }
      }
    }

    private def pruneReceipts(unit: ReadUnit, journal: MongoPiecesSweepJournal.Writing, n: Notice,
        source: StoredSource): (Notice, Int, Int) = {
      val progress = n.receipts
      if (progress.done) (n, 0, 0)
      else journal.next(n.key, progress.after) match {
        case None =>
          val next = if (progress.skipped) Receipts.start else progress.copy(done = true)
          (n.copy(receipts = next), 0, 0)
        case Some(a) =>
          val blocked = a.open || (!source.tombstone && actionable(unit, a))
          val remove = !blocked && (a.receipt.nonEmpty || (a.stage.isEmpty && a.description.isEmpty))
          if (remove) journal.remove(a)
          val next = Receipts(Some(MongoPiecesJournalDocs.id(a.key, a.number)), progress.skipped || blocked, done = false)
          (n.copy(receipts = next), 1, if (remove) 1 else 0)
      }
    }

    private def pruneAnchors(unit: ReadUnit, notices: SearchNative.CollectionWriting, journal: MongoPiecesSweepJournal.Writing,
        n: Notice, source: StoredSource, life: Incarnation): (Notice, Int, Int) = {
      val progress = if (n.anchors.epoch.contains(life.epoch)) n.anchors else Anchors(Some(life.epoch), None, done = false)
      if (progress.done) (n, 0, 0)
      else journal.next(PruneKey(n.key.session, None), progress.after) match {
        case None => (n.copy(anchors = progress.copy(done = true)), 0, 0)
        case Some(a) =>
          val detached = PiecesSweep.detached(a, life)
          if (detached) {
            val candidate = PruneKey(n.key.session, Some(a.key.candidate))
            // Delete an obsolete anchor outright: turning it into a marker could leave it behind another
            // notice's receipt frontier. A tombstone is source-wide even when this notice is candidate-specific.
            val obsoleteOrdinal = source.tombstone || ((candidate == n.key || formerPublication(unit, source, a.key.candidate) {
              a.binding.origin == Origin.PublishedFill || notices.get(ordered(candidate)).nonEmpty
            }) && !actionable(unit, a))
            val keepOrdinal = !obsoleteOrdinal && journal.latest(a.key).number == a.number
            if (keepOrdinal) journal.settle(a, keepLatest = true, keepStage = false) else journal.remove(a)
          }
          (n.copy(anchors = progress.copy(after = Some(MongoPiecesJournalDocs.id(a.key, a.number)))), 1, if (detached) 1 else 0)
      }
    }
  }
}
