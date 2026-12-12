package chronicle

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.nio.file.Path
import PostgresTransferBlockSeam.{Coordinate, Directory, ElementPosition, Locator}

/** Private ordering metadata of the frozen PostgreSQL source, not a transfer record or wire format. */
private[chronicle] object PostgresTransferOrderSeam {
  /** Physical locators are valid only on the captured ordinary heap. Hold the relation read lock from
    * the file identity check through each range read or dereference, even on recovery and at EOF. */
  final case class Heap(relation: Long, tablespace: Long, file: Long, horizonBlocks: Long)
  final case class TupleAt(heap: Heap, block: Long, slot: Int)

  /** Reader-defined lookup coordinates supplement the canonical key (which already contains the logical
    * text identities). No text slot in the locator, including for the contributor to an attribute pair. */
  type Component = Coordinate.Id | Coordinate.Number | Coordinate.Hash
  final case class Address(parts: Vector[Component], tuple: Option[TupleAt])

  /** The omitted columns of a native child seek, by type only; no fabricated endpoint or tag. */
  enum ChildColumn { case Number, Id, Hash, Text }
  enum Span {
    case One(key: Key)
    /** Inclusive first and last emitted child keys of one parent. May be sparse between the ends. */
    case Closed(first: Key, last: Key)
    /** All children of one emitting parent. A proper leading key prefix, not itself a cursor. In
      * particular, a tag stream needs only its parent ID here, never a stored tag as an endpoint. */
    case Parent(prefix: Key, suffix: Vector[ChildColumn])
  }
  final case class Entry(span: Span, locator: Address)

  /** Offset on the value block grid; position.intraElement is an offset in ENCODED bytes. The locator
    * selects the contributor at position.ordinal without storing its text or rereading the prefix. */
  final case class BlockStart(parent: Key, field: ValueField, offset: Long)
  final case class Boundary(start: BlockStart, position: ElementPosition, locator: Address)

  enum Frontier {
    case Start, End
    /** The reader's walk/arm and last consumed native coordinates (not the last emitted key). For a
      * physical scan include the captured heap, and a block/slot when stopped inside a block. Text in
      * a logical walk is a native identity only: recover a transient tag by tuple, never save its text. */
    case At(walk: Int, consumed: Locator, heap: Option[Heap])
  }
  final case class Step(before: Frontier, through: Frontier, entries: Vector[Entry], boundaries: Vector[Boundary])
  enum State {
    case Absent
    case Preparing(through: Frontier.At)
    case Complete
  }

  trait Partition {
    def state: State
    /** Inside the checked native read, submit only its consumed bounded unit. Advance from exactly
      * `before` to a new frontier, including for no emissions and EOF. Commit everything or nothing.
      * Exact replay is a no-op; a gap is JournalGap, a divergent replay JournalDivergence. Spans are
      * disjoint and block starts unique across steps (Duplicate). Keys are canonical identities of this
      * kind; tag values may not occur in stored keys. Ranges locate candidates, not proof of eligibility. */
    def prepare(step: Step): Unit

    /** All reads require Complete (otherwise NotReady). Entry starts (key, first or prefix) strictly
      * AFTER the supplied key, in Manifest.keyOrder, at most limit (positive). For a cut inside a
      * range first use covering and a strict native child seek, then seek subsequent starts here. */
    def seek(after: Option[Key], limit: Int): Vector[Entry]
    def exact(start: Key): Option[Entry]
    def covering(child: Key): Option[Entry]
    def boundary(start: BlockStart): Option[Boundary]

    def compared: Frontier
    /** Same atomic predecessor/replay rule, but an INDEPENDENT bounded base walk after preparation:
      * derive obligations at the same grain from authoritative cuts/roots, recheck eligibility and
      * dereference locators in the checked read. Match each obligation exactly once, including its
      * range/selector/locator. End requires every stored item matched; omissions, extras or substitutions
      * refuse ManifestMismatch. Native order and page boundaries need not match preparation. */
    def compare(obligations: Step): Unit
  }

  trait Index {
    /** Borrow only within the fresh checked read of observed, through EOF; mismatch of the WHOLE
      * witness refuses SourceChanged, an unregistered kind SourceLayout. Do not retain across units. */
    def partition(observed: Frozen, kind: Kind): Partition
  }
  /** The inherited prepareStep recovers BOTH indexes; neither is usable while checking. The inherited
    * close and terminal cleanup own both. A different Frozen can never reuse a frontier or completion.
    * Order readiness precedes parent recording; comparisons precede block publication. */
  trait CombinedDirectory extends Directory { def order: Index }
  trait Factory {
    def open(base: Path, frozen: Frozen, blockKinds: Set[Kind], orderKinds: Set[Kind]): CombinedDirectory
  }
}
