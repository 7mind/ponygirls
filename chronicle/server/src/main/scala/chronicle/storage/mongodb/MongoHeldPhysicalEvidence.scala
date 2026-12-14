package chronicle.storage.mongodb

import chronicle.{HeldSearchVerify, PublicationPieces, SessionProjection, Wire}
import ponygirls.mongodb.ReadUnit
import ponygirls.retrieval.{Incarnation, ManifestHead, ManifestRecord, RetrievalError, RetrievalReads, StageToken, UnavailableReason}
import ponygirls.retrieval.mongodb.{MongoManifestReverse, MongoRetrieval}

/** Join the neutral verifier's bounds and addresses to the shared adapter's opaque physical witnesses. */
private[mongodb] object MongoHeldPhysicalEvidence {
  import HeldSearchVerify.StoredRange
  import MongoManifestReverse.{ByteBudget, Head, HeadPosition, PageRequest, RangePosition, RowLimit, reader}

  private val PageBytes = ByteBudget(2L * 1024 * 1024)
  private def request(limit: Int): PageRequest = PageRequest(RowLimit(limit), PageBytes)
  private val BoundaryRows = 1

  // Bound the complete replay in one borrow to one standard verifier page's worth of ranges.
  private val MaxRanges = 128
  private val ReplayRows = 64

  private final case class RangePrefix(rows: Int, digest: String) {
    def append(range: MongoManifestReverse.StoredRange): RangePrefix =
      RangePrefix(Math.incrementExact(rows), Wire.hash(s"$digest:${range.first.value}:${range.count.value}"))
  }
  private val EmptyRanges = RangePrefix(0, Wire.hash("chronicle-mongo-held-ranges-v1"))
  private final case class RangeBoundary(prefix: RangePrefix, position: RangePosition)

  def incomplete(): Nothing = throw RetrievalError.unavailable(UnavailableReason.Incomplete)

  def installed(source: String, life: Incarnation, head: ManifestHead): StageToken =
    StageToken(SessionProjection.piecesNamespace, source, life, head.pin.version, head.pin.id)

  final class Native private[MongoHeldPhysicalEvidence] (unit: ReadUnit, namespace: MongoRetrieval) {
    private val thread = Thread.currentThread()
    private var live = true
    private def checked[A](read: => A): A = {
      if (Thread.currentThread() != thread || !live) throw new IllegalStateException("expired Mongo physical evidence borrow")
      read
    }
    private[MongoHeldPhysicalEvidence] def close(): Unit = live = false

    def heads(after: Option[HeadPosition], limit: Int): Vector[Head] = checked {
      reader.heads(unit, namespace, after, request(limit))
    }

    def ranges(token: StageToken, after: Option[StoredRange], limit: Int): Vector[StoredRange] = checked {
      val boundary = after.map(_.seek match {
        case found: RangeBoundary => found
        case _ => incomplete()
      })
      boundary.foreach(saved => verifyPrefix(token, saved.prefix))

      var prefix = boundary.fold(EmptyRanges)(_.prefix)
      val remaining = MaxRanges - prefix.rows
      // The extra row distinguishes a genuine end at the limit from an unprovable suffix.
      val next = reader.ranges(unit, namespace, token, boundary.map(_.position), request(limit.min(remaining + 1)))
      if (next.size > remaining) throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
      // The physical reader rejects overflowing endpoints; the partition walk compares ends widened to Long.
      next.map { r =>
        prefix = prefix.append(r)
        StoredRange(r.first.value, r.count.value, RangeBoundary(prefix, r.position))
      }
    }

    /** The suffix (including EOF) belongs to this snapshot only if the whole preceding prefix still agrees. */
    private def verifyPrefix(token: StageToken, expected: RangePrefix): Unit = {
      var seen = EmptyRanges
      var cursor = Option.empty[RangePosition]
      while (seen.rows < expected.rows) {
        val page = reader.ranges(unit, namespace, token, cursor, request(ReplayRows.min(expected.rows - seen.rows)))
        if (page.isEmpty) incomplete()
        seen = page.foldLeft(seen)((prefix, r) => prefix.append(r))
        cursor = page.lastOption.map(_.position)
      }
      if (seen != expected) incomplete()
    }
  }

  def borrow[A](unit: ReadUnit, namespace: MongoRetrieval)(work: Native => A): A = {
    val native = new Native(unit, namespace)
    try work(native) finally native.close()
  }

  private final case class HeadBoundary(before: Option[HeadPosition], found: Head) {
    def source: String = found.installed.source
    def position: HeadPosition = found.position
    def matches(other: Head): Boolean = found.installed == other.installed && found.head == other.head
  }

  /** Neither the borrowed views nor an unverified position survives the page.
    * The namespace inventory is proved per page and look, so damage after a head's last read is outside the verdict. */
  final class Seek {
    private var predecessor = Option.empty[HeadBoundary]
    private var following = Option.empty[HeadBoundary]
    // Sources whose movement this walk's own reads already raised to the caller.
    private var raised = Set.empty[String]

    def reset(): Unit = { predecessor = None; following = None; raised = Set.empty }
    def raise(source: String): Unit = raised += source

    def records(ordinary: RetrievalReads, native: Native, after: Option[String], limit: Int): List[ManifestRecord] = {
      val repeated = after == predecessor.map(_.source)
      val at = if (repeated) predecessor else Some(following.filter(p => after.contains(p.source)).getOrElse(incomplete()))
      // An exclusive seek cannot attest to a boundary that moved behind it. The boundary is always read (a refusal
      // of that read is its own answer); only the movement of a source this walk's reads already answered
      // `stale-publication` for is not raised a second time: the caller has it, and the walk is not clean.
      at.foreach { saved =>
        if (!native.heads(saved.before, BoundaryRows).headOption.exists(saved.matches) && !raised.contains(saved.source))
          PublicationPieces.stale()
      }
      val physical = native.heads(at.map(_.position), limit)
      val records = ordinary.manifestRecords(after, limit)
      if (records.size != physical.size || records.iterator.zip(physical.iterator).exists { case (record, found) =>
        found.head != record.head || found.installed != installed(record.source, record.incarnation, record.head)
      }) incomplete()
      // Stop before the neutral verifier learns a key from a different second look. If classifying
      // that different head were to fail, it would otherwise resume past the first look's head.
      if (repeated && following.exists(saved => !physical.lastOption.exists(saved.matches))) PublicationPieces.stale()
      predecessor = at
      val before = physical.dropRight(1).lastOption.map(_.position).orElse(at.map(_.position))
      following = physical.lastOption.map(row => HeadBoundary(before, row))
      records
    }
  }
}
