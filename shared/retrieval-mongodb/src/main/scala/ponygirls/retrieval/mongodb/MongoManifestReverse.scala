package ponygirls.retrieval.mongodb

import ponygirls.mongodb.ReadUnit
import ponygirls.retrieval.{ManifestHead, ReadDeadline, StageToken}

/** Physical evidence for an explicitly bound Manifest namespace, not a verification verdict. */
object MongoManifestReverse {
  final case class RowLimit(value: Int)
  final case class ByteBudget(value: Long)
  final case class FirstSlot(value: Int)
  final case class SlotCount(value: Int)
  final case class PageRequest(rows: RowLimit, bytes: ByteBudget, deadline: ReadDeadline = ReadDeadline.StoreDefault)

  final class HeadPosition private[MongoManifestReverse] (
      private[MongoManifestReverse] val namespace: String,
      private[MongoManifestReverse] val key: String)
  final class RangePosition private[MongoManifestReverse] (
      private[MongoManifestReverse] val token: StageToken,
      private[MongoManifestReverse] val head: ManifestHead,
      private[MongoManifestReverse] val key: String)

  final case class Head(installed: StageToken, head: ManifestHead, position: HeadPosition)
  final case class StoredRange(first: FirstSlot, count: SlotCount, position: RangePosition)

  /** Each call materializes its result in the caller's one read-only snapshot. `after` is exclusive, and
    * only a successful empty result proves exhaustion: follow the last position even after a short page.
    * Positions belong to their namespace (heads) or exact installation (ranges); a mismatch is not EOF.
    * Excess or corrupt evidence fails the entire call with CapacityExceeded or Incomplete, respectively;
    * a timed-out read keeps a typed deadline failure.
    *
    * Positions do not pin a snapshot. On reopen the caller must rebind the occurrence, source,
    * incarnation, head and exact installed token; compare forward and reverse heads including EOF.
    * The caller checks coverage, gaps, overlap and surplus in the physical ranges, through an empty page.
    */
  trait Reader {
    def heads(unit: ReadUnit, namespace: MongoRetrieval, after: Option[HeadPosition], request: PageRequest): Vector[Head]
    def ranges(unit: ReadUnit, namespace: MongoRetrieval, token: StageToken, after: Option[RangePosition],
        request: PageRequest): Vector[StoredRange]
  }
}
