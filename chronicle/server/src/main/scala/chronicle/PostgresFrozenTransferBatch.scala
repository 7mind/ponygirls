package chronicle

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import PostgresTransferBlockSeam.{Coverage, PreparedField}
import PostgresTransferFence.ReadSession
import PostgresTransferOrderSeam.{CombinedDirectory, Frontier, Heap, HeapFile, Index}
import java.nio.file.Path
import java.util.UUID

/** Private vocabulary of one bounded, checked PostgreSQL operation. Not a v1 page or a new export port. */
private[chronicle] object PostgresFrozenTransferBatch {
  /** P is the family's native seek identity (e.g. origin, ordinal AND chunk UUID); not the
    * transient manifest key. A suffix is determined by the bounded native seek, BEFORE joins or
    * rejection. The sentinel is examined for ties within its origin but is never admitted or consumed. */
  enum Suffix[+P] {
    case Exhausted
    case Lookahead(next: P)
  }
  final case class NativePrefix[P](positions: Vector[P], suffix: Suffix[P])

  /** At most two point matches need be visited. One carries the ACTUAL identity, not the probe
    * parameter. Optional means zero is legal, not that a duplicate or substitution is legal.
    * These are keyed obligations, not a joined row count or a proof of retention/ownership. */
  enum Matches[+I] {
    case Zero, Multiple
    case One(actual: I)
  }
  final case class Obligation[I](expected: I, mandatory: Boolean, found: Matches[I])

  /** Checked nonnegative upper bounds, in bytes. Native includes live inputs/output retained
    * during materialization; backend includes detoast/expansion and intermediates; scratch includes
    * renderer and framing allocations. Reserve probe storage BEFORE probing; charge each further
    * allocation before making it. Exact v1 length is determined only by the validating encoder. */
  final case class Charge(native: Long, backend: Long, scratch: Long)
  final case class Candidate[P,I](position: P, charge: Charge, obligations: Vector[Obligation[I]])
  enum Admission[P,I] {
    case Prefix(rows: Vector[Candidate[P,I]])
    /** Not an admission to fetch: the family must independently admit this one row or refuse Limit. */
    case Singleton(first: Candidate[P,I])
  }

  /** Only the consumed prefix can have durable effects. Examined includes lookahead and rejected
    * rows; charged includes materialized candidates withheld by framing. A private walk can consume
    * without emitting. `emitted` is the actual last emitted cursor, not a private resume token;
    * public pages use their usual continuation rules (no advancing empty keyset page). An empty
    * native read is EOF only after checked exhaustion; clipping admission or framing is not EOF. */
  final case class Outcome[P](examined: Int, charged: Charge, consumed: Int, through: Option[P],
    exhausted: Boolean, emitted: Option[Cursor], fields: Vector[PreparedField])

  /** The block volume incarnation is the existing stamped volume UUID. Dense uses only real v1
    * coverage. Native uses reader-defined, tag-free order coordinates (including tuple/horizon
    * when needed); its Start/End are NOT interchangeable with a dense Start/End on reopen. */
  final case class Binding(frozen: Frozen, volume: UUID, kind: Kind)
  enum Position {
    case Dense(coverage: Coverage)
    case Native(frontier: Frontier)
  }
  enum Pass { case Recording, Comparison }
  /** Exact authenticated states of the order partitions actually used, plus ALL locked heaps read,
    * including rejected rows, empty ranges/EOF and dependencies inherited through order. */
  final case class Dependencies(order: Map[Kind,Digest], heaps: Set[Heap])
  /** ordered hashes the complete ordered CONSUMED native sequence (including nonemitting rows,
    * not its count or last key). Directory replay identity includes the entire advance, its pass
    * and all submitted fields/obligations. No payload, tag value or fabricated cursor is stored. */
  final case class Advance(binding: Binding, before: Position, through: Position, ordered: Digest,
    dependencies: Dependencies)
  final case class Reference(parent: Key, field: ValueField, form: ValueForm, ref: ValueRef)

  /** Synchronous borrow inside one checked session. Authenticate the current root/stamps and
    * accessed bytes and check physical identities under relation locks through commit/return,
    * including empty seeks. Neither this object, its Index/partitions, any callback nor a JDBC
    * object may escape. No successful observation is reusable in a later operation. */
  trait Borrowed {
    def binding(kind: Kind): Binding
    def order: Index
    /** Capture the authenticated state/dependencies of the partitions named (even for an empty
      * result) together with the reader's directly observed heaps; verify again at advance. */
    def dependencies(partitions: Set[Kind], heaps: Set[Heap]): Dependencies
    /** None means no mode selected for this pass; never translate existing dense coverage. */
    def position(kind: Kind, pass: Pass): Option[Position]
    /** Per proved field only; unknown fields take the dense encoder. Require the exact predecessor
      * or identical replay (otherwise JournalGap / JournalDivergence). Force data, force replacement
      * root, rename, sync directory, THEN acknowledge. Before replacement, recover only the old
      * committed prefix and discard its orphan tail. Descriptors and dependencies commit together. */
    def record(step: Advance, fields: Vector[PreparedField]): Unit
    /** Independent authoritative enumeration and owning-field encoding, not replay of forward
      * predicate, hits or counts. Match both ways, reject unmatched extras at EOF; retain the
      * separate order census. Same predecessor, durability and exact replay rules as record. */
    def compare(step: Advance, obligations: Vector[Reference]): Unit
  }
  trait Handle extends CombinedDirectory {
    /** No second open. Caller holds admission, root authority and the fresh post-lock whole-Frozen
      * check throughout `use`; locked observes on THIS session after taking the relation lock. */
    def borrow[A](session: ReadSession, observed: Frozen, locked: Long => Option[HeapFile])(use: Borrowed => A): A
  }
  /** Covariant result of the one normal open; old dense clients can still take the frozen Factory. */
  trait Factory extends PostgresTransferOrderSeam.Factory {
    override def open(base: Path, frozen: Frozen, blockKinds: Set[Kind], orderKinds: Set[Kind]): Handle
  }
}
