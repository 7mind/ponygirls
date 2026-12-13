package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.ImportClosure.*
import org.bson.BsonDocument
import ponygirls.mongodb.{ReadUnit, WriteUnit}

/** One family's codecs and bounded steps. The control owns units, stage envelopes, deletion and journal.
  * Do not retain a unit or stage handle. Every continuation names logical progress and contains no payload. */
private[mongodb] trait MongoTransferKindSeam {
  import MongoTransferKindSeam.*
  def family: FamilyOrder
  def kinds: Set[Kind]
  def collections: Vector[Collection]
  /** Optional bounded group within a primary key prefix. Charged in the frozen census and rechecked
    * on the native selection before allocating it. No alternate order or payload index. */
  def groups: Map[Kind, GroupLimit] = Map.empty

  /** Product layout initialized on the first journaled copy, before any product data exists. */
  def firstCopy: Option[FirstCopy] = None

  /** Reversible, native, scratch-only representation. Control recomputes key, links and blocked fields from
    * the restored record and supplies the binding. Additional native uniqueness identities are kind-local. */
  def stage(row: Record): NativeRow
  def restore(kind: Kind, native: BsonDocument): Record

  /** Worst indivisible product unit for this actual record (including declarations and combined documents).
    * Use bounded seeks in source for joins/blocked fields; reject unrepresentable state here, before reserve. */
  def cost(row: Record, source: FrozenRecord): IO[Cost]

  /** The focus stays staged on More. Other rows/aliases and their bounded byte windows are available for
    * cross-kind joins and ordered reverse-coverage sweeps. None finishes validation of this focus. */
  def validate(stage: StageView, row: Record, position: Option[Bytes]): Option[Bytes]

  /** Reverse obligations, including those announced by another family. Called even for a family with no
    * staged rows. Cursor is the position of an ordered sweep, never a set of all parents or children. */
  def coverage(stage: StageView, position: Option[Bytes]): Option[Bytes]

  /** Inside the control's measured transaction. Use live product codecs, including earlier products for
    * dependencies already promoted. Return any additionally consumed keys; control deletes them atomically
    * with the product writes, progress and receipt. Partial steps retain the focus until its last use. */
  def promote(unit: WriteUnit, stage: StageView, row: Record, position: Option[Bytes]): Promotion

  /** Reads product data only, within the control's short majority snapshot checked at the witnessed head.
    * block reads by typed parent from actual products; control orders these by the independent product census.
    * Empty advancing keyset pages are not legal. A file family also supplies bounded file windows. */
  /** Optional ordered-page preparation. Each slice must use the caller's checked snapshot. */
  def preparePage(at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds)(
    held: (ReadUnit => Boolean) => IO[Boolean]): IO[Unit] = IO.unit
  def page(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): Page
  def productBlock(unit: ReadUnit, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes
  def checkProducts(unit: ReadUnit, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes]
}

private[mongodb] object MongoTransferKindSeam {
  final case class GroupLimit(prefixParts: Int, rows: Int, bytes: Long) {
    require(prefixParts > 0 && rows > 0 && rows <= ponygirls.mongodb.MongoStore.UnitDocuments && bytes > 0 && bytes <= Bounds.Production.bytes)
  }
  final case class FirstCopy(documents: Long, indexEntries: Long, bsonBytes: Long, initialize: WriteUnit => Unit)
  final case class NativeRow(document: BsonDocument, identities: Vector[(String, String)]) { override def toString = "NativeRow(<redacted>)" }
  /** Peak product work, including any sibling stage rows consumed by that step. By default the control
    * charges all of the focus's blocks on deletion. A streaming codec may name fields it consumes one
    * grid window per substep; it includes additional windows/siblings in its own cost if consumed together. */
  final case class Cost(documents: Long, indexEntries: Long, bsonBytes: Long, largestDocument: Long,
    streamed: Set[ValueField] = Set.empty, continuationBytes: Int = 0)
  final case class Promotion(more: Option[Bytes], consumed: Vector[Key])

  /** Reservation-scoped indexed reads, bounded also by the current maintenance budget. next seeks a prefix
    * of a contract key strictly after the last consumed key. block addresses a single exact wire window. */
  trait StageView {
    def binding: Digest
    def bounds: Bounds
    def get(target: Link): Option[Record]
    def next(kind: Kind, prefix: Vector[Part], after: Option[Key]): Option[Record]
    def group(kind: Kind, prefix: Vector[Part]): Vector[Record]
    def block(parent: Key, field: ValueField, offset: Long): Record.ValueBlock
  }
  /** This row's independently seekable windows. The first-block predecessor comes from the ordered parent
    * census, not a forged before-first key; later windows have a real block predecessor on the exact grid. */
  trait FrozenRecord {
    def source: ExportView
    def block(field: ValueField, offset: Long): IO[Record.ValueBlock]
  }
  trait FileWindows {
    def fileWindow(unit: ReadUnit, at: ExportWitness.Target, file: FileId, offset: Long, length: Int): Bytes
  }
}
