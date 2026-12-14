package chronicle

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.nio.file.Path
import java.util.UUID

/** Private to the checked PostgreSQL source. Nothing here is an export view or a transfer wire format. */
private[chronicle] object PostgresTransferBlockSeam {
  /** Reader-owned, typed native lookup coordinates. No SQL, credentials, or bytes of the value. */
  enum Coordinate {
    case Id(value: UUID)
    case Number(value: Long)
    case Text(value: String)
    case Hash(value: Digest)
  }
  final case class Locator(parts: Vector[Coordinate])
  final case class Entry(parent: Key, field: ValueField, form: ValueForm, ref: ValueRef, locator: Locator)

  /** A streamed encoder supplies one position per block, starting at offset zero, with no pending hash tail.
    * Ordinal and intra-element offset are reader-defined coordinates of the same deterministic encoding. */
  final case class ElementPosition(ordinal: Long, intraElement: Long)
  enum Grid {
    case Datum
    case Raw
    case Elements(positions: Vector[ElementPosition])
  }
  final case class PreparedField(entry: Entry, grid: Grid)
  enum Window {
    case Datum(offset: Long)
    case Raw(offset: Long)
    case Element(offset: Long, position: ElementPosition)
  }
  final case class Selection(entry: Entry, window: Window, more: Boolean)

  /** The actual framed prefix, not its candidates. Exactly one descriptor for each blocked reference in
    * its returned records, ordered by typed parent key and field; none for unconsumed candidates. */
  final case class ParentPage(read: PostgresFrozenTransferRead.ReadPage, fields: Vector[PreparedField])

  trait KindReader {
    def kinds: Set[Kind]
    /** Called under the complete Frozen check; do not retain the session, records or payload across units. */
    def parents(session: PostgresTransferFence.ReadSession, frozen: Frozen, kind: Kind,
      after: Option[Cursor], bounds: Bounds): ParentPage
    /** Called on the same checked session as the directory seek. Fetch by the typed locator; an indivisible
      * semantic datum must be admitted, rendered and checked against its whole reference before slicing. */
    def block(session: PostgresTransferFence.ReadSession, entry: Entry, window: Window): Bytes
  }

  enum Coverage {
    case Start
    case After(cursor: Cursor)
    case End
  }
  enum DirectoryState {
    case Checking
    case Building
    case Published
  }

  trait DirectoryFactory {
    /** Exclusive across processes until close, including during preparation and terminal cleanup. The
      * registered kinds are exactly the ordered parent kinds being prepared; composition must register
      * every kind that can emit a blocked reference. Never infer EOF from missing or foreign state. */
    def open(base: Path, frozen: Frozen, kinds: Set[Kind]): Directory
  }
  trait Directory extends AutoCloseable {
    def frozen: Frozen
    /** At most one bounded integrity-check/recovery step; none of Checking is usable for a seek. */
    def prepareStep(): DirectoryState
    def recorded(kind: Kind): Coverage
    def compared(kind: Kind): Coverage
    /** Require the exact predecessor (or exact replay); atomically commit the descriptors and actual
      * frontier, including zero-entry pages and the EOF sentinel, before returning to the seal caller. */
    def record(kind: Kind, after: Option[Cursor], bounds: Bounds, page: ParentPage): Unit
    /** Compare both ways against the page of a separate checked parent walk, never an echo of the index.
      * Its page boundaries need not match recording. */
    def compare(kind: Kind, after: Option[Cursor], bounds: Bounds, page: Page): Unit
    def publish(): Unit
    /** Valid only after publication. Seek after an actual block key, even within a field. The caller must
      * freshly check Frozen under exclusion before lookup, including EOF, and retain it through the read. */
    def seek(after: Option[Cursor]): Option[Selection]
    /** The caller independently observes both terminal standings. Delete only matching owned state; an
      * interruption or either endpoint alone is not terminal. Repeating successful cleanup is harmless. */
    def cleanup(source: SourceStanding, target: TargetStanding): Unit
    /** For the creator of this handle, before it leaves with a failure, while the handle still holds the lock: remove
      * the coverage THIS handle created if it has not been used since. Never anything it found; a no-op otherwise. */
    def abandonCreated(): Unit
  }
}
