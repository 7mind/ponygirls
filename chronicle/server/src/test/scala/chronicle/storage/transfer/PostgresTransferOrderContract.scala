package chronicle.storage.transfer

import chronicle.PostgresTransferBlockSeam.{Coordinate, ElementPosition, Locator}
import chronicle.PostgresTransferOrderSeam.*
import java.util.UUID
import Manifest.*

private[chronicle] abstract class PostgresTransferOrderContract extends munit.FunSuite {
  /** One fresh volume per case. Reopen closes the prior handle, opens the same volume and finishes
    * its bounded recovery. A durable leg supplies the order side of the combined handle here. */
  protected type Open = (Frozen, Set[Kind]) => Index
  protected def withVolume(run: Open => Unit): Unit

  private val header = Fixtures.header(Placement.Store)
  private val frozen = Frozen(FreezeRequest(FreezeId(header.freeze), TargetId(Fixtures.id(73), "target", Backend.MongoDB), header.placement), header)
  private def at(n: Long): Frontier.At = Frontier.At(0, Locator(Vector(Coordinate.Number(n))), None)
  private def addr(n: Long) = Address(Vector(Coordinate.Number(n)), None)
  private def unit(before: Frontier, through: Frontier, entries: Entry*) = Step(before, through, entries.toVector, Vector.empty)
  private def whole(key: Key, location: Long) = Entry(Span.One(key), addr(location))
  private def stage(n: Long) = Key(Kind.StagedGeneration, Vector(Part.Id(Fixtures.id(n))))
  private def refused(code: Refusal)(body: => Any): Unit = assertEquals(intercept[TransferFailure](body).code, code)

  test("bounded keysets follow the manifest comparator, not insertion, frame or native locator order") {
    withVolume { open =>
      val high = new UUID(Long.MinValue, 0)
      def install(s: UUID, subject: IndexSubject, v: String) = Key(Kind.IndexInstallation,
        Vector(Part.Text("pieces"), Part.Id(s), Part.Subject(subject), Part.Text(v)))
      val s = Fixtures.session
      val keys = Vector(install(high, IndexSubject.Head(2), "a"), install(s, IndexSubject.Publication(high), "a"),
        install(s, IndexSubject.Head(2), "z"), install(s, IndexSubject.Head(2), "aa"),
        install(s, IndexSubject.Head(2), "😀"), install(s, IndexSubject.Head(2), "\ue000"), install(s, IndexSubject.Head(12), "a"))
      val pairs = keys.zipWithIndex.map((k, i) => k -> whole(k, i))
      val kind = Kind.IndexInstallation
      val p = open(frozen, Set(kind)).partition(frozen, kind)
      p.prepare(unit(Frontier.Start, Frontier.End, pairs.map(_._2)*))
      val expected = pairs.sortBy(_._1)(using keyOrder)
      val cuts = None +: expected.map(pair => Some(pair._1))
      cuts.zipWithIndex.foreach { (cut, i) => assertEquals(p.seek(cut, 2), expected.slice(i, i + 2).map(_._2)) }
      refused(Refusal.InvalidCursor)(p.seek(Some(stage(2)), 1))
      refused(Refusal.Limit)(p.seek(None, 0))
    }
  }

  test("reopen at the consumed frontier; only an exact predecessor or an identical replay advances") {
    withVolume { open =>
      val kind = Kind.StagedGeneration
      def reopen() = open(frozen, Set(kind)).partition(frozen, kind)
      val first = reopen()
      val a = whole(stage(3), 9); val b = whole(stage(7), 12)
      val start = unit(Frontier.Start, at(21), a)
      assertEquals(first.state, State.Absent)
      refused(Refusal.NotReady)(first.seek(None, 1))
      refused(Refusal.JournalGap)(first.prepare(unit(at(14), at(21), b)))
      first.prepare(start)
      val p = reopen()
      assertEquals(p.state, State.Preparing(at(21)))
      refused(Refusal.NotReady)(p.exact(stage(3)))
      refused(Refusal.JournalGap)(p.prepare(unit(at(20), Frontier.End)))
      refused(Refusal.JournalDivergence)(p.prepare(start.copy(entries = Vector(b))))
      p.prepare(start)
      val empty = unit(at(21), at(38))
      p.prepare(empty); p.prepare(empty)
      // A failure late in this unit must commit neither b nor the frontier.
      refused(Refusal.Duplicate)(p.prepare(unit(at(38), Frontier.End, b, whole(stage(3), 97))))
      val last = reopen()
      assertEquals(last.state, State.Preparing(at(38)))
      val end = unit(at(38), Frontier.End, b)
      last.prepare(end); last.prepare(end); last.prepare(start)
      assertEquals(last.state, State.Complete)
      assertEquals(last.seek(None, 4), Vector(stage(3) -> a, stage(7) -> b).sortBy(_._1)(using keyOrder).map(_._2))
    }
  }

  test("a cut inside an emitting range resumes the native child; ordered starts never repeat the range") {
    withVolume { open =>
      val kind = Kind.Message
      def message(epoch: Long, n: Int) = Key(kind, Vector(Part.Archive(ArchiveOrigin.Epoch(Fixtures.id(epoch))), Part.Num(n)))
      val p = open(frozen, Set(kind)).partition(frozen, kind)
      val range = Entry(Span.Closed(message(4, 0), message(4, 8)), addr(11))
      val next = whole(message(8, 0), 2)
      val prefix = message(9, 0).copy(parts = message(9, 0).parts.init)
      val parent = Entry(Span.Parent(prefix, Vector(ChildColumn.Number)), addr(14))
      p.prepare(unit(Frontier.Start, at(12), parent, range))
      refused(Refusal.Duplicate)(p.prepare(unit(at(12), Frontier.End, whole(message(4, 6), 13))))
      p.prepare(unit(at(12), Frontier.End, next))
      val starts = Vector(message(4, 0) -> range, message(8, 0) -> next, prefix -> parent)
      assertEquals(p.seek(None, 3), starts.sortBy(_._1)(using keyOrder).map(_._2))
      assertEquals(p.exact(message(4, 0)), Some(range))
      assertEquals(p.exact(message(4, 5)), None)
      assertEquals(p.covering(message(4, 5)), Some(range))
      assertEquals(p.covering(message(4, 8)), Some(range))
      assertEquals(p.covering(message(4, 9)), None)
      assertEquals(p.seek(Some(message(4, 5)), 1), Vector(next))
      assertEquals(p.covering(message(9, 17)), Some(parent))
      assertEquals(p.seek(Some(message(9, 17)), 1), Vector.empty[Entry])
    }
  }

  test("an emitting tag parent is locatable without persisting its tag") {
    withVolume { open =>
      val kind = Kind.PublicationTag
      val p = open(frozen, Set(kind)).partition(frozen, kind)
      val prefix = Key(kind, Vector(Part.Id(Fixtures.gen)))
      val child = prefix.copy(parts = prefix.parts :+ Part.Text("tag"))
      val parent = Entry(Span.Parent(prefix, Vector(ChildColumn.Text)), addr(11))
      refused(Refusal.InvalidRecord)(p.prepare(unit(Frontier.Start, Frontier.End, whole(child, 91))))
      val bad = parent.copy(span = Span.Parent(Key(kind, Vector(Part.Text("tag"))), Vector(ChildColumn.Text)))
      refused(Refusal.InvalidRecord)(p.prepare(unit(Frontier.Start, Frontier.End, bad)))
      p.prepare(unit(Frontier.Start, Frontier.End, parent))
      assertEquals(p.covering(child), Some(parent))
    }
  }

  test("independent census rejects missing, extra, repeated and same-count substituted obligations") {
    withVolume { open =>
      val kind = Kind.StagedGeneration
      val p = open(frozen, Set(kind)).partition(frozen, kind)
      val a = whole(stage(4), 17); val b = whole(stage(9), 23)
      refused(Refusal.NotReady)(p.compare(unit(Frontier.Start, Frontier.End)))
      p.prepare(unit(Frontier.Start, Frontier.End, a, b))
      val observed = unit(Frontier.Start, at(15), b)
      p.compare(observed); p.compare(observed)
      refused(Refusal.ManifestMismatch)(p.compare(unit(at(15), Frontier.End)))
      refused(Refusal.ManifestMismatch)(p.compare(unit(at(15), Frontier.End, a, whole(stage(16), 27))))
      refused(Refusal.ManifestMismatch)(p.compare(unit(at(15), Frontier.End, b)))
      refused(Refusal.ManifestMismatch)(p.compare(unit(at(15), Frontier.End, a.copy(locator = addr(23)))))
      assertEquals(p.compared, at(15))
      p.compare(unit(at(15), Frontier.End, a))
      assertEquals(p.compared, Frontier.End)
    }
  }

  test("a streamed block selects its contributor, logical pair ordinal and encoded byte offset") {
    withVolume { open =>
      val kind = Kind.IndexExpectation
      val key = Key(kind, Vector(Part.Text("pieces"), Part.Id(Fixtures.session)))
      val p = open(frozen, Set(kind)).partition(frozen, kind)
      val start = BlockStart(key, ValueField.Attributes, 0L)
      val first = Boundary(start, ElementPosition(0, 0), addr(3))
      val tuple = TupleAt(Heap(19, 51, 172, 420), 67, 3)
      val second = Boundary(start.copy(offset = BlockBytes), ElementPosition(53, 237), Address(Vector.empty, Some(tuple)))
      val third = second.copy(start = start.copy(offset = 2L * BlockBytes), position = ElementPosition(53, 237L + BlockBytes))
      val marks = Vector(first, second, third)
      val entry = whole(key, 5)
      p.prepare(unit(Frontier.Start, at(25), entry).copy(boundaries = Vector(first)))
      refused(Refusal.NotReady)(p.boundary(start))
      p.prepare(unit(at(25), Frontier.End).copy(boundaries = Vector(second, third)))
      val read = open(frozen, Set(kind)).partition(frozen, kind)
      marks.foreach(b => assertEquals(read.boundary(b.start), Some(b)))
      assertEquals(read.boundary(start.copy(offset = 3L * BlockBytes)), None)
      val census = unit(Frontier.Start, Frontier.End, entry).copy(boundaries = marks.reverse)
      refused(Refusal.ManifestMismatch)(read.compare(census.copy(boundaries = marks.init)))
      refused(Refusal.ManifestMismatch)(read.compare(census.copy(boundaries = marks.updated(1, second.copy(locator = addr(53))))))
      read.compare(census)
    }
  }

  test("a different whole witness cannot inherit preparation or even a completed empty EOF") {
    withVolume { open =>
      val k = Kind.StagedGeneration; val other = Kind.Generation; val kinds = Set(k, other)
      val ix = open(frozen, kinds)
      ix.partition(frozen, k).prepare(unit(Frontier.Start, Frontier.End))
      ix.partition(frozen, other).prepare(unit(Frontier.Start, at(7)))
      assertEquals(ix.partition(frozen, k).seek(None, 1), Vector.empty[Entry])
      refused(Refusal.SourceLayout)(ix.partition(frozen, Kind.Message))
      val changed = frozen.copy(request = frozen.request.copy(successor = frozen.request.successor.copy(database = "other")))
      refused(Refusal.SourceChanged)(ix.partition(changed, k).seek(None, 1))
      val replacement = open(changed, kinds)
      refused(Refusal.SourceChanged)(replacement.partition(frozen, k))
      val fresh = replacement.partition(changed, k)
      assertEquals(fresh.state, State.Absent)
      assertEquals(replacement.partition(changed, other).state, State.Absent)
      refused(Refusal.NotReady)(fresh.seek(None, 1))
    }
  }
}
