package chronicle.storage.mongodb

import chronicle.{HeldSearchVerify, PublicationPieces, SessionProjection}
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

  private final case class RangeBoundary(before: Option[RangePosition], position: RangePosition)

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
      val cursor = after.map { saved =>
        val boundary = saved.seek match {
          case found: RangeBoundary => found
          case _ => incomplete()
        }
        // Replay just the boundary from its predecessor. An empty exclusive suffix alone says
        // nothing about whether the partition still reaches this boundary.
        val found = reader.ranges(unit, namespace, token, boundary.before, request(BoundaryRows)).headOption
        if (!found.exists(r => r.first.value == saved.first && r.count.value == saved.count)) incomplete()
        boundary.position
      }
      var before = cursor
      // The physical reader rejects overflowing endpoints; the partition walk compares ends widened to Long.
      reader.ranges(unit, namespace, token, cursor, request(limit)).map { r =>
        val observed = StoredRange(r.first.value, r.count.value, RangeBoundary(before, r.position))
        before = Some(r.position)
        observed
      }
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

  /** Neither the borrowed views nor an unverified position survives the page. */
  final class Seek {
    private var predecessor = Option.empty[HeadBoundary]
    private var following = Option.empty[HeadBoundary]

    def reset(): Unit = { predecessor = None; following = None }

    def records(ordinary: RetrievalReads, native: Native, after: Option[String], limit: Int): List[ManifestRecord] = {
      val repeated = after == predecessor.map(_.source)
      val at = if (repeated) predecessor else Some(following.filter(p => after.contains(p.source)).getOrElse(incomplete()))
      // An exclusive seek cannot attest to a boundary that moved behind it.
      at.foreach { saved =>
        if (!native.heads(saved.before, BoundaryRows).headOption.exists(saved.matches)) PublicationPieces.stale()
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
