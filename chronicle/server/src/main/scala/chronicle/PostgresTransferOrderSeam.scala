package chronicle

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.nio.file.Path
import java.util.UUID
import PostgresTransferBlockSeam.{Coordinate, Directory, ElementPosition}

/** Private ordering metadata of the frozen PostgreSQL source, not a transfer record or wire format. */
private[chronicle] object PostgresTransferOrderSeam {
  /** Physical locators are valid only on the captured ordinary heap. Hold the relation read lock from
    * the file identity check through each range read or dereference, even on recovery and at EOF. */
  final case class HeapFile(relation: Long, tablespace: Long, file: Long)
  final case class Heap(identity: HeapFile, horizonBlocks: Long)
  final case class TupleAt(heap: Heap, block: Long, slot: Int)

  /** Reader-defined lookup coordinates supplement the canonical key (which already contains the logical
    * text identities). No text slot in the locator, including for the contributor to an attribute pair. */
  type Component = Coordinate.Id | Coordinate.Number | Coordinate.Hash
  final case class Address(parts: Vector[Component], tuple: Option[TupleAt])

  /** Unlike a transient Manifest.Key, a stored tag-stream identity can contain only the parent ID.
    * The only text-bearing constructors are the named logical search identities, never a generic
    * text component. Fixed parts can contain neither text nor a nested key. */
  type FixedPart = Part.Id | Part.Num | Part.Archive | Part.Hash | Part.OptionalNum | Part.OptionalId
  final case class Slot(ordinal: Int, id: String)
  enum Identity {
    case Fixed(kind: Kind, parts: Vector[FixedPart])
    case Expectation(namespace: String, session: UUID)
    case Installation(id: IndexId)
    case Pieces(id: IndexId, slot: Option[Slot]) // absent slot names the installation prefix
    case Account(namespace: String, account: String)
    case Membership(namespace: String, account: String, group: String)
    case Omission(namespace: String, session: UUID, candidate: UUID, attempt: Int)
  }

  /** The omitted columns of a native child seek, by type only; no fabricated endpoint or tag. */
  enum ChildColumn { case Number, Id, Hash, Text }
  enum Span {
    case One(key: Identity)
    /** Inclusive child endpoints of the SAME emitting parent, possibly sparse between the ends.
      * Compare the canonical parent prefix before committing (InvalidRecord on mismatch). The child
      * suffix is index/digest for record keys, ordinal/ID for passages, pieces and index pieces,
      * and the single final component for the other parent-driven streams. */
    case Closed(first: Identity, last: Identity)
    /** All children of one emitting parent. A proper leading key prefix, not itself a cursor. In
      * particular, a tag stream needs only its parent ID here, never a stored tag as an endpoint. */
    case Parent(prefix: Identity, suffix: Vector[ChildColumn])
  }
  final case class Entry(span: Span, locator: Address)

  /** Offset on the value block grid; position.intraElement is an offset in ENCODED bytes. The locator
    * selects the contributor at position.ordinal without storing its text or rereading the prefix. */
  final case class BlockStart(parent: Identity, field: ValueField, offset: Long)
  final case class Boundary(start: BlockStart, position: ElementPosition, locator: Address)

  enum Frontier {
    case Start, End
    /** Last CONSUMED position. For a tag walk, consumed.tuple identifies the last tag row so that
      * its transient key can be recovered under lock. A logical text identity, if needed to resume
      * a native walk, has the same restricted domain as an entry. For a physical range walk retain
      * the captured heap/horizon, and the block/slot if stopped inside a block. */
    case At(walk: Int, consumed: Address, logical: Option[Identity], heap: Option[Heap])
  }
  /** Physical reads, including rejected rows, empty ranges/EOF and dependencies inherited from other
    * partitions, contribute their captured heaps even if no tuple survives. Heaps named in a frontier
    * or tuple locator are implicit. Commit the dependencies atomically with the unit. */
  final case class Step(before: Frontier, through: Frontier, entries: Vector[Entry], boundaries: Vector[Boundary],
    reads: Set[Heap])
  enum State {
    case Absent
    case Preparing(through: Frontier.At)
    case Complete
  }

  trait Partition {
    def state: State
    def dependencies: Set[Heap]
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
      * witness refuses SourceChanged, an unregistered kind SourceLayout. For every captured dependency,
      * including at reopen and EOF, obtain the CURRENT physical file identity by relation via locked:
      * take its read lock before observing and hold through the unit. Check new dependencies likewise
      * before committing. A missing observation refuses SourceChanged; a changed file also invalidates
      * dependent preparation and comparison. Do not compare current length to the captured horizon.
      * Neither the partition nor the observation callback may outlive this locked read. */
    def partition(observed: Frozen, kind: Kind, locked: Long => Option[HeapFile]): Partition
  }
  /** The inherited prepareStep recovers BOTH indexes; neither is usable while checking. The inherited
    * close and terminal cleanup own both. A different Frozen can never reuse a frontier or completion.
    * Order readiness precedes parent recording; comparisons precede block publication. */
  trait CombinedDirectory extends Directory { def order: Index }
  trait Factory {
    def open(base: Path, frozen: Frozen, blockKinds: Set[Kind], orderKinds: Set[Kind]): CombinedDirectory
  }
}
