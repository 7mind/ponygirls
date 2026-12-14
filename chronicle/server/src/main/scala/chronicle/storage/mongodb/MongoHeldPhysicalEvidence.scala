package chronicle.storage.mongodb

import chronicle.{HeldSearchVerify, SessionProjection}
import ponygirls.mongodb.ReadUnit
import ponygirls.retrieval.{Incarnation, ManifestHead, ManifestRecord, RetrievalError, RetrievalReads, StageToken, UnavailableReason}
import ponygirls.retrieval.mongodb.{MongoManifestReverse, MongoRetrieval}

/** Join the neutral verifier's bounds and addresses to the shared adapter's opaque physical witnesses. */
private[mongodb] object MongoHeldPhysicalEvidence {
  import HeldSearchVerify.StoredRange
  import MongoManifestReverse.{ByteBudget, Head, HeadPosition, PageRequest, RangePosition, RowLimit, reader}

  private val PageBytes = ByteBudget(2L * 1024 * 1024)
  private def request(limit: Int): PageRequest = PageRequest(RowLimit(limit), PageBytes)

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
      val cursor = after.map(_.seek match {
        case found: RangePosition => found
        case _ => incomplete()
      })
      // The physical reader rejects overflowing endpoints; the partition walk compares ends widened to Long.
      reader.ranges(unit, namespace, token, cursor, request(limit)).map { r =>
        StoredRange(r.first.value, r.count.value, r.position)
      }
    }
  }

  def borrow[A](unit: ReadUnit, namespace: MongoRetrieval)(work: Native => A): A = {
    val native = new Native(unit, namespace)
    try work(native) finally native.close()
  }

  private final case class Position(source: String, physical: HeadPosition)

  /** The verifier can re-seek the same predecessor for its second look, then advance after the first
    * observed head even if the second look returned a different head. Keep that first continuation.
    * Neither the borrowed views nor an unverified position survives the page. */
  final class Seek {
    private var predecessor = Option.empty[Position]
    private var following = Option.empty[Position]

    def reset(): Unit = { predecessor = None; following = None }

    def records(ordinary: RetrievalReads, native: Native, after: Option[String], limit: Int): List[ManifestRecord] = {
      val repeated = after == predecessor.map(_.source)
      val at = if (repeated) predecessor else Some(following.filter(p => after.contains(p.source)).getOrElse(incomplete()))
      val physical = native.heads(at.map(_.physical), limit)
      val records = ordinary.manifestRecords(after, limit)
      if (records.size != physical.size || records.iterator.zip(physical.iterator).exists { case (record, found) =>
        found.head != record.head || found.installed != installed(record.source, record.incarnation, record.head)
      }) incomplete()
      if (!repeated || following.isEmpty) {
        predecessor = at
        following = physical.lastOption.map(row => Position(row.installed.source, row.position))
      }
      records
    }
  }
}
