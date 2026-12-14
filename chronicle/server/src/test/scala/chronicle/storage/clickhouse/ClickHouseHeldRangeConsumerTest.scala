package chronicle.storage.clickhouse

import chronicle.*
import java.nio.charset.StandardCharsets.UTF_8
import java.util.{Base64, UUID}
import ponygirls.clickhouse.{KeyRange, Row}
import ponygirls.retrieval.StageToken
import scala.collection.mutable.ArrayBuffer
import scala.concurrent.duration.*

/** The verifier consumes the stored ranges of an installed publication: a healthy one is clean after a successful empty
  * end read, and an overlap, a gap and a surplus are named. Planted in the store's own stored form, read back independently. */
final class ClickHouseHeldRangeConsumerTest extends munit.FunSuite {
  import ClickHouseHeldInstallFixture.{Earlier, world}
  import ClickHouseHeldVerifyFixture.*
  import ClickHousePiecesFillFixtures.World
  import ClickHouseSearchFillFixture.load
  import HeldSearchVerify.*
  import Result.*

  // Four cases; the slowest, the held plant of an overlap, a gap and a surplus, completed in 102.2 s at load 25 to 26
  // and 92.8 s at load 20 to 21 on 14 December 2026. Three times the largest, rounded up to 15 s (Q626). Set by the
  // coordinator.
  override val munitTimeout = 315.seconds

  private def check(name: String)(run: ClickHouseFixture => Unit): Unit = test(name) {
    val before = load
    val at = System.nanoTime()
    try ClickHouseFixture(run) finally println(f"held range consumer: $name (${(System.nanoTime() - at) / 1e9}%.1f s, load $before to $load)")
  }

  private val Range = "retrieval.stage-range"
  private def encoded(s: String) = Base64.getUrlEncoder.withoutPadding().encodeToString(s.getBytes(UTF_8))

  /** The stored range rows of a stage, read by the test's own range, not by the reader under test. */
  private def stored(w: World, t: StageToken): Vector[Row] = {
    val epoch = "%019d".formatLocal(java.util.Locale.ROOT, t.incarnation.epoch)
    val prefix = s"${encoded(SessionProjection.piecesNamespace)}/${encoded(t.source)}/$epoch/${encoded(t.id)}/"
    w.independent.readSnapshot((view, _, _, _) => view.range(KeyRange(Range, prefix, None, 16, reverse = false)))
  }
  private def put(w: World, t: StageToken, row: Row, expected: Vector[Row]): () => Unit = {
    w.storage.writing(_.put(row))
    assertEquals(stored(w, t), expected)
    () => { w.storage.writing(_.delete(row.kind, row.key)); () }
  }
  private def remove(w: World, t: StageToken, row: Row, expected: Vector[Row]): () => Unit = {
    w.storage.writing(_.delete(row.kind, row.key))
    assertEquals(stored(w, t), expected)
    () => { w.storage.writing(_.put(row)); () }
  }
  private def asRange(row: Row, first: Int, count: Int, partFirst: Int): Row = {
    val body = io.circe.parser.parse(row.body).toOption.get
    val json = body.mapObject { fields =>
      val shifted = fields.add("partFirst", io.circe.Json.fromInt(partFirst))
      fields("ordinals").fold(shifted)(v => shifted.add("ordinals", io.circe.Json.arr(v.asArray.get.take(count)*)))
    }
    row.copy(key = row.key.dropRight(10) + "%010d".formatLocal(java.util.Locale.ROOT, first), body = json.noSpaces,
      columns = row.columns.copy(n1 = first.toLong, n2 = count.toLong))
  }

  /** The same lane, recording every page of ranges it returns by its token, and optionally failing the empty end read. */
  private final class Recorded(lane: Lane, failEnd: Boolean = false) extends Lane {
    val pages = ArrayBuffer.empty[(String, Int)]
    def read[A](step: Step)(work: Reading => A): A = lane.read(step) { at =>
      work(new Reading {
        def index = at.index
        override def ranges(token: String, after: Option[StoredRange], limit: Int) = {
          val found = at.ranges(token, after, limit)
          pages += token -> found.fold(-1)(_.size)
          if (failEnd && found.exists(_.isEmpty)) throw DomainError("test-end-read", "the end read failed")
          found
        }
        def sources(after: Option[UUID]) = at.sources(after)
        def source(id: UUID) = at.source(id)
        def publicationOf(row: SearchFill.Source) = at.publicationOf(row)
        def ordinary(key: PiecesPreparationJournal.Key) = at.ordinary(key)
        def borrow[A](id: UUID)(use: (HeldPiecesWork.View, HeldRestoreJournal.Reader) => A): A = at.borrow(id)(use)
      })
    }
  }

  private def token(w: World, key: PiecesPreparationJournal.Key): StageToken =
    w.seen(key).history.reverseIterator.find(_.receipt.nonEmpty).flatMap(_.stage).get

  /** Every plant is verified on its own, then undone: the healthy publication is clean again after each. */
  private def plants(f: ClickHouseFixture, w: World, id: UUID, n: Int, t: StageToken, reading: Lane, surplus: Vector[Finding]): Unit = {
    val original = stored(w, t)
    assert(original.nonEmpty && original.head.columns.n1 == 0L && original.head.columns.n2 > 1L, original.toString)
    def expect(result: Result): Unit = {
      val before = state(f, w)
      assertEquals(run(reading), (false, if (result == RangeSurplus) surplus else Vector(named(id, n, result))))
      assertEquals(state(f, w), before)
    }
    def clean(): Unit = {
      val before = state(f, w)
      assertEquals(run(reading)._1, true)
      assertEquals(state(f, w), before)
    }
    clean()
    val first = original.head
    val overlap = asRange(first, 1, 1, 1)
    val undoOverlap = put(w, t, overlap, Vector(first, overlap) ++ original.tail)
    expect(RangeOverlap); undoOverlap(); assertEquals(stored(w, t), original)
    val undoFirst = remove(w, t, first, original.tail)
    expect(RangeGap); undoFirst(); assertEquals(stored(w, t), original)
    // A stage of one range has no separate last one: its removal above leaves no range at all.
    if (original.size > 1) {
      val undoLast = remove(w, t, original.last, original.dropRight(1))
      expect(RangeGap); undoLast(); assertEquals(stored(w, t), original)
    }
    val beyond = asRange(original.last, n, 1, 0)
    val undoBeyond = put(w, t, beyond, original :+ beyond)
    expect(RangeSurplus); undoBeyond(); assertEquals(stored(w, t), original)
    clean()
  }

  check("an empty restored installation and an ordinary one are clean only after a successful empty end read") { f =>
    val w = world(f)
    val (ordinary, _) = w.root(2)
    assertEquals(w.fill(ordinary), PiecesFill.Outcome.Installed)
    val (empty, _) = w.root(0)
    val e = new Earlier(f, w)
    val catalog = start(e)
    val receipt = new HeldRestoreSwitch(e.lane()).install(e.seal(empty.session))
    val before = state(f, w)
    val reading = new Recorded(lane(e.storage, catalog))
    val (clean, findings) = run(reading)
    assert(clean, findings.toString)
    assertEquals(findings.toSet, Set(named(ordinary.session, 2, OrdinaryInstalled), named(empty.session, 0, HeldResolvedPrefix)))
    val byToken = reading.pages.groupMap(_._1)(_._2)
    // The empty installation has an empty FIRST page; the nonempty one a short page and then an empty one, on each look.
    assertEquals(byToken(receipt.token.stage.id).toVector, Vector(0, 0))
    val shorter = byToken(token(w, ordinary).id)
    assertEquals(shorter.size, 4)
    assert(shorter.grouped(2).forall(p => p.head > 0 && p.last == 0), shorter.toString)
    assertEquals(state(f, w), before)

    val failing = run(new Recorded(lane(e.storage, catalog), failEnd = true))
    assert(!failing._1)
    assert(failing._2.contains(Finding(Address.Publication(ordinary.session.toString, None, Some(2)),
      Unproved(Step.Ranges, Failure.Domain("test-end-read")))), failing._2.toString)
    assert(!failing._2.exists(r => r.result == OrdinaryInstalled || r.result == HeldResolvedPrefix))
    assertEquals(state(f, w), before)
  }

  check("a restored installation's overlap, gap and surplus are named, not a digest mismatch") { f =>
    val w = world(f)
    val n = 129 // Crosses the restore's append page, leaving a separate tail range.
    val (key, _) = w.root(n)
    val e = new Earlier(f, w)
    val catalog = start(e)
    val receipt = new HeldRestoreSwitch(e.lane()).install(e.seal(key.session))
    plants(f, w, key.session, n, receipt.token.stage, lane(e.storage, catalog), Vector(named(key.session, n, RangeSurplus)))
  }

  check("an ordinary installation's overlap, gap and surplus are named") { f =>
    val w = world(f)
    val n = 129
    val (key, _) = w.root(n)
    assertEquals(w.fill(key), PiecesFill.Outcome.Installed)
    val e = new Earlier(f, w)
    val catalog = start(e)
    plants(f, w, key.session, n, token(w, key), lane(e.storage, catalog),
      // The ordinary installation's tail probe meets the surplus at the source walk and at the seek, before any count is read;
      // the two walks raise it identically and the verifier reports it once.
      Vector(Finding(Address.Publication(key.session.toString, None, None), RangeSurplus)))
  }

  check("an escaped reading, another thread and another publication's position certify nothing") { f =>
    val w = world(f)
    val (a, _) = w.root(129)
    assertEquals(w.fill(a), PiecesFill.Outcome.Installed)
    val (b, _) = w.root(129)
    assertEquals(w.fill(b), PiecesFill.Outcome.Installed)
    val e = new Earlier(f, w)
    val catalog = start(e)
    val reading = lane(e.storage, catalog)
    val ta = token(w, a); val tb = token(w, b)
    val (escaped, firstPage) = reading.read(Step.Ranges) { at =>
      // Outside a borrow of the publication, nothing is bound to read.
      intercept[IllegalStateException](at.ranges(ta.id, None, 8))
      at.borrow(a.session) { (_, _) =>
        val (_, foreign) = UploadHooks.started("foreign-range-reading")(scala.util.Try(at.ranges(ta.id, None, 8)).failed.get)
        assert(UploadHooks.outcome(foreign).isInstanceOf[IllegalStateException])
        // A pin that is not this installation's is no evidence of it.
        intercept[ponygirls.retrieval.RetrievalError](at.ranges(tb.id, None, 8))
        (at, at.ranges(ta.id, None, 1).get)
      }
    }
    assertEquals(firstPage.size, 1)
    intercept[IllegalStateException](escaped.ranges(ta.id, firstPage.lastOption, 8))
    // The position of A's page is no continuation of B's: the store refuses it by type.
    val refusal = intercept[ponygirls.retrieval.RetrievalError] {
      reading.read(Step.Ranges)(at => at.borrow(b.session)((_, _) => at.ranges(tb.id, firstPage.lastOption, 8)))
    }
    assertEquals(refusal.code, "invalid")
  }
}
