package chronicle.storage.transfer

import chronicle.PostgresTransferOrderSeam.*
import Manifest.*

/** A test volume, not a directory implementation. Each open replaces the preceding test handle. */
private[chronicle] final class PostgresTransferOrderMemory {
  private final class Rows {
    var built = Vector.empty[Step]
    var compared = Vector.empty[Step]
  }
  private var witness = Option.empty[Frozen]
  private var rows = Map.empty[Kind, Rows]
  private var lease = new Object

  def open(frozen: Frozen, kinds: Set[Kind]): Index = synchronized {
    if (!witness.contains(frozen)) {
      rows = kinds.iterator.map(_ -> new Rows).toMap
      witness = Some(frozen)
    } else demand(kinds == rows.keySet, Refusal.SourceLayout)
    val owner = new Object
    lease = owner
    new Index {
      def partition(observed: Frozen, kind: Kind): Partition = PostgresTransferOrderMemory.this.synchronized {
        def live(): Unit = demand((lease eq owner) && observed == frozen, Refusal.SourceChanged, Some(kind))
        live()
        val data = rows.getOrElse(kind, throw TransferFailure(Refusal.SourceLayout, Some(kind)))
        new MemoryPartition(kind, data, () => live())
      }
    }
  }

  private final class MemoryPartition(kind: Kind, rows: Rows, live: () => Unit) extends Partition {
    private def checked[A](body: => A): A = PostgresTransferOrderMemory.this.synchronized { live(); body }
    private def requireThat(ok: Boolean, code: Refusal): Unit = demand(ok, code, Some(kind))
    private def frontier(steps: Vector[Step]): Frontier = steps.lastOption.fold(Frontier.Start)(_.through)
    private def ready(): Unit = requireThat(frontier(rows.built) == Frontier.End, Refusal.NotReady)
    private def entries = rows.built.flatMap(_.entries)
    private def boundaries = rows.built.flatMap(_.boundaries)

    def state: State = checked { frontier(rows.built) match {
      case Frontier.Start => State.Absent
      case f: Frontier.At => State.Preparing(f)
      case Frontier.End => State.Complete
    } }
    def compared: Frontier = checked { frontier(rows.compared) }

    /** Keep the submitted unit itself: no simulated disk or independently mutable frontier. */
    private def advance(past: Vector[Step], step: Step)(validate: => Unit): Vector[Step] = {
      past.find(_.before == step.before) match {
        case Some(old) => requireThat(old == step, Refusal.JournalDivergence); past
        case None =>
          requireThat(frontier(past) == step.before && step.before != Frontier.End && step.through != step.before &&
            step.through != Frontier.Start && !past.exists(_.before == step.through), Refusal.JournalGap)
          validate
          past :+ step
      }
    }
    private def start(span: Span): Key = span match {
      case Span.One(k) => k
      case Span.Closed(k, _) => k
      case Span.Parent(k, _) => k
    }
    private def contains(span: Span, key: Key): Boolean = span match {
      case Span.One(k) => k == key
      case Span.Closed(lo, hi) => keyOrder.lteq(lo, key) && keyOrder.lteq(key, hi)
      case Span.Parent(k, _) => key.kind == k.kind && key.parts.startsWith(k.parts)
    }
    private def validateKey(k: Key, suffix: Vector[ChildColumn] = Vector.empty): Unit = {
      requireThat(k.kind == kind && k.parts.nonEmpty && !k.parts.exists(_.isInstanceOf[Part.Parent]), Refusal.InvalidRecord)
      if (Set(Kind.PublicationTag, Kind.LineageTag, Kind.TagDelta).contains(kind))
        requireThat(suffix.nonEmpty, Refusal.InvalidRecord)
      // Validate even a projected key with Manifest. Neutral representatives of omitted column
      // types never enter the index; the reader need not supply an actual child (in particular a tag).
      val child = suffix.map {
        case ChildColumn.Number => Part.Num(0)
        case ChildColumn.Id => Part.Id(new java.util.UUID(0, 0))
        case ChildColumn.Hash => Part.Hash(Digest.hash(Vector.empty))
        case ChildColumn.Text => Part.Text("")
      }
      val _ = encodeKey(Key(kind, k.parts ++ child))
    }
    def prepare(step: Step): Unit = checked {
      rows.built = advance(rows.built, step) {
        val ordered = (entries ++ step.entries).sortBy(e => start(e.span))(using keyOrder)
        step.entries.foreach(_.span match {
          case Span.One(k) => validateKey(k)
          case Span.Closed(lo, hi) =>
            validateKey(lo); validateKey(hi); requireThat(keyOrder.lteq(lo, hi), Refusal.InvalidRecord)
          case Span.Parent(k, suffix) => requireThat(suffix.nonEmpty, Refusal.InvalidRecord); validateKey(k, suffix)
        })
        ordered.zip(ordered.drop(1)).foreach { (left, right) =>
          requireThat(!contains(left.span, start(right.span)), Refusal.Duplicate)
        }
        step.boundaries.foreach { b =>
          validateKey(b.start.parent)
          requireThat(b.start.offset >= 0 && b.start.offset % BlockBytes == 0 && b.position.ordinal >= 0 &&
            b.position.intraElement >= 0, Refusal.InvalidRecord)
        }
        val starts = (boundaries ++ step.boundaries).map(_.start)
        requireThat(starts.distinct.size == starts.size, Refusal.Duplicate)
      }
    }

    private def cursor(k: Key): Unit = requireThat(k.kind == kind, Refusal.InvalidCursor)
    def seek(after: Option[Key], limit: Int): Vector[Entry] = checked {
      ready(); after.foreach(cursor); requireThat(limit > 0, Refusal.Limit)
      entries.filter(e => after.forall(keyOrder.lt(_, start(e.span)))).sortBy(e => start(e.span))(using keyOrder).take(limit)
    }
    def exact(key: Key): Option[Entry] = checked { ready(); cursor(key); entries.find(e => start(e.span) == key) }
    def covering(key: Key): Option[Entry] = checked { ready(); cursor(key); entries.find(e => contains(e.span, key)) }
    def boundary(key: BlockStart): Option[Boundary] = checked { ready(); cursor(key.parent); boundaries.find(_.start == key) }

    private def matchOnce[A](stored: Vector[A], obligations: Vector[A], end: Boolean): Unit = {
      val matched = obligations.toSet
      requireThat(matched.size == obligations.size && matched.subsetOf(stored.toSet) && (!end || matched.size == stored.size),
        Refusal.ManifestMismatch)
    }
    def compare(obligations: Step): Unit = checked {
      ready()
      rows.compared = advance(rows.compared, obligations) {
        val seen = rows.compared :+ obligations
        val end = obligations.through == Frontier.End
        matchOnce(entries, seen.flatMap(_.entries), end)
        matchOnce(boundaries, seen.flatMap(_.boundaries), end)
      }
    }
  }
}
