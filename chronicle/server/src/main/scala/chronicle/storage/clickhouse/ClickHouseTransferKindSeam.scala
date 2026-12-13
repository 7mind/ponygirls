package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.ImportClosure.*
import io.circe.Json
import ponygirls.clickhouse.{ReadView, StagedRow, StagedTable, WriteView}

/** A family owns reversible codecs, bounded product operations and the independent inverse. The control
  * alone opens units, issues INSERTs, owns stage names, receipts and progress. Views are call-scoped.
  * Kind 57 belongs to the control, not to the family that owns the corresponding parent. */
private[clickhouse] trait ClickHouseTransferKindSeam {
  import ClickHouseTransferKindSeam.*
  def family: FamilyOrder
  def kinds: Set[Manifest.Kind]
  /** Physical product tables used for staged INSERTs; each declares its actual collector naming rule. */
  def tables: Vector[StagedTable]
  def groups: Map[Manifest.Kind, GroupLimit]

  /** Scratch-only native frame. Control binds it to the reservation and recomputes the typed primary key,
    * alternate links, native uniqueness claims and block obligations from the restored record. */
  def stage(row: Record): NativeRow
  def restore(kind: Manifest.Kind, native: Json): Record
  /** Worst indivisible step on this source, including co-installed dependencies and their last-use work.
    * Charge a required whole value before assembling it. Reject a distinction the product cannot return. */
  def cost(row: Record, source: FrozenRecord): IO[Cost]

  /** A nonempty continuation retains the focus; it records only bounded logical positions, never content. */
  def validate(stage: StageView, row: Record, position: Option[Bytes]): Option[Bytes]
  /** After per-record validation, for every registered family (even empty). Prove exhaustion of BOTH
    * expected and observed keys. None means done, not that a page contained no matching row. */
  def coverage(stage: StageView, position: Option[Bytes]): Option[Bytes]

  /** Plan from proved scratch and previously installed products. One final control block applies the plan;
    * the planning read and final block must be separated by exactly the control's own intent commits. */
  def promote(unit: ReadView, stage: StageView, row: Record, position: Option[Bytes]): Promotion

  /** At the checked native head enumerate actual products, including extras; no scratch or journal reads.
    * Keyset order is logical; opaque account pages can advance without emitting a row. */
  def page(unit: ReadView, at: ExportWitness.Target, kind: Manifest.Kind, after: Option[Cursor], bounds: Bounds): Page
  def productBlock(unit: ReadView, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes
  def checkProducts(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes]
}

private[clickhouse] object ClickHouseTransferKindSeam {
  /** Primary-prefix grouping only. Count rows and bytes during census and recheck before loading or sorting. */
  final case class GroupLimit(prefixParts: Int, rows: Int, bytes: Long)
  /** Address in the product control key space, including secondary/derived keys (not an untyped digest). */
  final case class NativeIdentity(kind: String, key: String)
  final case class NativeRow(document: Json, identities: Vector[NativeIdentity])
  /** Peak family work of one step, not a sum over a stream. Includes product control rows/names and joint
    * dependencies, largest encoded control row, separate physical INSERTs, and an upper bound on the
    * persisted family cursor. Control adds its intents, headers, claims, deletions, progress and receipt.
    * additionalConsumed bounds erased records beyond the focus and its control-priced windows, including
    * windows of co-consumed siblings; use zero if the promotion consumes nothing else.
    * streamed names fields consumed a grid window at a time rather than together with the parent. */
  final case class Cost(versions: Long, bytes: Long, largestRow: Long, stageRows: Long, characters: Long,
    inserts: Vector[InsertCost], continuationBytes: Int, streamed: Set[ValueField], additionalConsumed: Int)
  /** One indivisible product INSERT in plan order, including its exact private address. Bounds are
    * inclusive: rows, value characters, encoded bytes of all frames and the largest single frame,
    * and bytes of the eventual collector reference (before the receipt encoder). Control bounds the
    * list, prices each intent/name/receipt with its native encoders, and checks the executing plan.
    * No payload, predicted stage id or prospective acknowledgement belongs here. */
  final case class InsertCost(table: StagedTable, namespace: String, source: String, rows: Int, characters: Long,
    encodedBytes: Long, largestFrame: Long, collectorReferenceBytes: Int)

  /** Exactly one physical statement. Control reserves a fresh id via an exact intent before sending it. */
  final case class ProductInsert(table: StagedTable, namespace: String, source: String, rows: Vector[StagedRow])
  final case class Acknowledged(table: StagedTable, namespace: String, source: String, id: String)
  /** Only the control can call install, after recording ALL acknowledged stages in declaration order. The
    * callback uses product codecs to publish their collector-recognized names and control rows; it cannot
    * stage or record another insert. It may read prior product dependencies through this unit. Consumed
    * keys are additional last-use records: control releases shared frames only after the last consumer.
    * None releases the focus too. No callback or view is retained across a commit or reopen. */
  final case class Promotion(inserts: Vector[ProductInsert], install: (WriteView, Vector[Acknowledged]) => Unit,
    more: Option[Bytes], consumed: Vector[Key])

  /** Reservation-bound acknowledged frames only. Restore and check identity on every probe. next seeks a
    * primary prefix strictly after a key; group refuses beyond its measured limit; block is one exact grid
    * window. The supplied bounds also govern family work, including materialization and continuations. */
  trait StageView {
    def binding: Digest
    def bounds: Bounds
    def get(target: Link): Option[Record]
    def next(kind: Manifest.Kind, prefix: Vector[Part], after: Option[Key]): Option[Record]
    def group(kind: Manifest.Kind, prefix: Vector[Part]): Vector[Record]
    def block(parent: Key, field: ValueField, offset: Long): Record.ValueBlock
  }
  /** The control obtains the predecessor of the first window from the independent frozen census, later
    * predecessors from the actual grid. No synthetic before-first key or unauthenticated payload cache. */
  trait FrozenRecord {
    def source: ExportView
    def block(field: ValueField, offset: Long): IO[Record.ValueBlock]
  }
  trait FileWindows {
    def fileWindow(unit: ReadView, at: ExportWitness.Target, file: FileId, offset: Long, length: Int): Bytes
  }
}
