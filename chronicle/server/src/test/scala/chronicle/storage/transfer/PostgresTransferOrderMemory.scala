package chronicle.storage.transfer

import chronicle.PostgresTransferOrderSeam.*
import Manifest.*

/** A test volume, not a directory implementation. Each open replaces the preceding test handle. */
private[chronicle] final class PostgresTransferOrderMemory {
  private final class Rows {
    var heaps = Set.empty[Heap]
    var built = Vector.empty[Step]
    var compared = Vector.empty[Step]
  }
  private var witness = Option.empty[Frozen]
  private var rows = Map.empty[Kind, Rows]
  private var lease = new Object

  def open(frozen: Frozen, kinds: Set[Kind]): Index = synchronized {
    demand(witness.forall(_ == frozen), Refusal.SourceChanged)
    if (witness.isEmpty) {
      rows = kinds.iterator.map(_ -> new Rows).toMap
      witness = Some(frozen)
    } else demand(kinds == rows.keySet, Refusal.SourceLayout)
    val owner = new Object
    lease = owner
    new Index {
      def partition(observed: Frozen, kind: Kind, locked: Long => Option[HeapFile]): Partition = PostgresTransferOrderMemory.this.synchronized {
        def witnessCheck(): Unit = demand((lease eq owner) && observed == frozen, Refusal.SourceChanged, Some(kind))
        witnessCheck()
        val data = rows.getOrElse(kind, throw TransferFailure(Refusal.SourceLayout, Some(kind)))
        def checkFiles(heaps: Set[Heap]): Unit = heaps.iterator.map(_.identity).toSet.foreach { expected =>
          locked(expected.relation) match {
            case Some(actual) if expected == actual => ()
            case Some(_) =>
              rows = rows.map { (k, r) => k -> (if (r.heaps.exists(_.identity == expected)) new Rows else r) }
              throw TransferFailure(Refusal.SourceChanged, Some(kind))
            case None => throw TransferFailure(Refusal.SourceChanged, Some(kind))
          }
        }
        def live(): Unit = {
          witnessCheck()
          demand(rows(kind) eq data, Refusal.SourceChanged, Some(kind))
          checkFiles(data.heaps)
        }
        live()
        new MemoryPartition(kind, data, () => live(), checkFiles)
      }
    }
  }

  private final class MemoryPartition(kind: Kind, rows: Rows, live: () => Unit, checkFiles: Set[Heap] => Unit) extends Partition {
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
    def dependencies: Set[Heap] = checked { rows.heaps }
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
    private def captured(step: Step): Set[Heap] = {
      def at(f: Frontier): Set[Heap] = f match {
        case Frontier.At(_, address, _, heap) => heap.toSet ++ address.tuple.map(_.heap)
        case _ => Set.empty
      }
      step.reads ++ at(step.before) ++ at(step.through) ++
        (step.entries.map(_.locator) ++ step.boundaries.map(_.locator)).flatMap(_.tuple.map(_.heap))
    }
    private def key(id: Identity): Key = {
      def index(i: IndexId) = Vector(Part.Text(i.namespace), Part.Id(i.session), Part.Subject(i.subject), Part.Text(i.version))
      id match {
        case Identity.Fixed(k, ps) => Key(k, ps)
        case Identity.Expectation(ns, session) => Key(Kind.IndexExpectation, Vector(Part.Text(ns), Part.Id(session)))
        case Identity.Installation(i) => Key(Kind.IndexInstallation, index(i))
        case Identity.Pieces(i, slot) => Key(Kind.IndexPiece, index(i) ++ slot.toVector.flatMap(s => Vector(Part.Num(s.ordinal), Part.Text(s.id))))
        case Identity.Account(ns, account) => Key(Kind.AdmissionAccount, Vector(Part.Text(ns), Part.Text(account)))
        case Identity.Membership(ns, account, group) => Key(Kind.AdmissionMember, Vector(Part.Text(ns), Part.Text(account), Part.Text(group)))
        case Identity.Omission(ns, session, candidate, attempt) => Key(Kind.IndexOmission,
          Vector(Part.Text(ns), Part.Id(session), Part.Id(candidate), Part.Num(attempt)))
      }
    }
    private def start(span: Span): Key = key(span match {
      case Span.One(k) => k
      case Span.Closed(k, _) => k
      case Span.Parent(k, _) => k
    })
    private def contains(span: Span, child: Key): Boolean = span match {
      case Span.One(k) => key(k) == child
      case Span.Closed(lo, hi) => keyOrder.lteq(key(lo), child) && keyOrder.lteq(child, key(hi))
      case Span.Parent(k, _) => child.kind == kind && child.parts.startsWith(key(k).parts)
    }
    private def parent(child: Key): Vector[Part] = {
      val count = kind match {
        case Kind.RecordKey | Kind.Passage | Kind.Piece | Kind.IndexPiece => 2
        case Kind.Message | Kind.RevisionFile | Kind.File | Kind.FileBlock | Kind.FileExtent | Kind.Span |
            Kind.Context | Kind.PieceLink | Kind.PublicationTag | Kind.LineageTag | Kind.TagDelta => 1
        case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
      }
      child.parts.dropRight(count)
    }
    private def validateKey(id: Identity, suffix: Vector[ChildColumn] = Vector.empty): Key = {
      val k = key(id)
      requireThat(k.kind == kind && k.parts.nonEmpty, Refusal.InvalidRecord)
      val child = k.copy(parts = k.parts ++ suffix.map {
        case ChildColumn.Number => Part.Num(0)
        case ChildColumn.Id => Part.Id(new java.util.UUID(0, 0))
        case ChildColumn.Hash => Part.Hash(Digest.hash(Vector.empty))
        case ChildColumn.Text => Part.Text("")
      })
      val _ = encodeKey(child)
      if (suffix.nonEmpty) requireThat(parent(child) == k.parts, Refusal.InvalidRecord)
      k
    }
    def prepare(step: Step): Unit = checked {
      val heaps = captured(step)
      checkFiles(heaps)
      rows.built = advance(rows.built, step) {
        val ordered = (entries ++ step.entries).sortBy(e => start(e.span))(using keyOrder)
        step.entries.foreach(_.span match {
          case Span.One(k) => validateKey(k)
          case Span.Closed(lo, hi) =>
            val first = validateKey(lo); val last = validateKey(hi)
            requireThat(parent(first) == parent(last) && keyOrder.lteq(first, last), Refusal.InvalidRecord)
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
      rows.heaps ++= heaps
    }

    private def cursor(k: Key): Unit = requireThat(k.kind == kind, Refusal.InvalidCursor)
    def seek(after: Option[Key], limit: Int): Vector[Entry] = checked {
      ready(); after.foreach(cursor); requireThat(limit > 0, Refusal.Limit)
      entries.filter(e => after.forall(keyOrder.lt(_, start(e.span)))).sortBy(e => start(e.span))(using keyOrder).take(limit)
    }
    def exact(key: Key): Option[Entry] = checked { ready(); cursor(key); entries.find(e => start(e.span) == key) }
    def covering(key: Key): Option[Entry] = checked { ready(); cursor(key); entries.find(e => contains(e.span, key)) }
    def boundary(start: BlockStart): Option[Boundary] = checked { ready(); cursor(key(start.parent)); boundaries.find(_.start == start) }

    private def matchOnce[A](stored: Vector[A], obligations: Vector[A], end: Boolean): Unit = {
      val matched = obligations.toSet
      requireThat(matched.size == obligations.size && matched.subsetOf(stored.toSet) && (!end || matched.size == stored.size),
        Refusal.ManifestMismatch)
    }
    def compare(obligations: Step): Unit = checked {
      ready()
      val heaps = captured(obligations)
      checkFiles(heaps)
      rows.compared = advance(rows.compared, obligations) {
        val seen = rows.compared :+ obligations
        val end = obligations.through == Frontier.End
        matchOnce(entries, seen.flatMap(_.entries), end)
        matchOnce(boundaries, seen.flatMap(_.boundaries), end)
      }
      rows.heaps ++= heaps
    }
  }
}
