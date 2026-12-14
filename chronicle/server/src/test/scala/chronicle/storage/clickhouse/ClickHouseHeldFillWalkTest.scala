package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.HeldFillWalk.{MissingAuthority, Result}
import java.util.UUID
import ponygirls.auth.IndexingChoice
import ponygirls.clickhouse.Row
import ponygirls.retrieval.RetrievalError
import scala.collection.mutable.ArrayBuffer
import scala.concurrent.duration.*
import scala.util.Try

/** The held fill walk on the real held reading, the real restore lanes and the real ordinary fill. */
final class ClickHouseHeldFillWalkTest extends munit.FunSuite {
  import ClickHouseHeldInstallFixture.{Earlier, world}
  import ClickHouseHeldVerifyFixture.{MissingPartition, named, start, state, run as verify, lane as verifier}
  import ClickHousePiecesFillFixtures.{EnvelopePieces, Owner, World, choice}
  import ClickHouseSearchFillFixture.{load, markPurged, readIndex, slots}
  import HeldSearchVerify.Step
  import PiecesPreparationJournal.{Key, Reason, Receipt}
  // Eight cases; the slowest, the carried install, completed in 106.1 s at load 44 to 34, 109.5 s at 45 to 57 and 70 s
  // at 25 to 27 on 14 December 2026. Three times the largest, rounded up to 15 s (Q626). Set by the coordinator.
  override val munitTimeout = 330.seconds

  private def check(name: String)(run: ClickHouseFixture => Unit): Unit = test(name) {
    val begin = System.nanoTime()
    val before = load
    try ClickHouseFixture(run)
    finally println(f"held fill walk: $name ${(System.nanoTime() - begin) / 1e9}%.3f s, load $before to $load")
  }

  private def lane(on: ClickHouseStorage, catalog: IndexProfileCatalog): ClickHouseHeldFillWalk =
    new ClickHouseHeldFillWalk(on, catalog, ClickHouseHeldReading.observe(on, catalog))
  /** The answer of one pass and every key it reported before it ended. */
  private def attempt(lane: HeldFillWalk.Lane, steps: Int, revisits: Int): (Try[Boolean], Vector[(UUID, Result)]) = {
    val seen = ArrayBuffer.empty[(UUID, Result)]
    val answer = Try(HeldFillWalk.run(lane, 128, steps, revisits)((id, result) => { seen += id -> result; () }).unsafeRunSync())
    answer -> seen.toVector
  }
  private def walk(lane: HeldFillWalk.Lane, steps: Int = 40, revisits: Int = 0): (Boolean, Vector[(UUID, Result)]) = {
    val (answer, seen) = attempt(lane, steps, revisits)
    answer.get -> seen
  }
  private def preference(w: World): Option[Row] = {
    val (kind, key) = OwnerAccess.preference(Owner)
    w.independent.readSnapshot((view, _, _, _) => view.get(kind, key))
  }
  /** The generation the source's pointer names, read independently (the owner's choice hides the session's view of it). */
  private def published(w: World, id: UUID): Option[UUID] = w.independent.readSnapshot { (view, _, _, _) =>
    view.get(ChronicleKinds.Src.name, ChronicleKinds.Src.key(id)).map(SrcRow.value).flatMap(_.published).map(_.generation)
  }
  private def publish(w: World, claim: Claim, pieces: Int): Unit =
    require(w.storage.publishProblems(claim, new SyntheticRows(claim, 1, pieces, w.config.embedding.dimensions)))

  /** The walk's lane, with the points where a case moves the store between two of the walk's own steps. */
  private final class Hooked(real: HeldFillWalk.Lane, header: HeldSearchVerify.Reading => Unit, delegating: UUID => Unit,
      detaching: SearchFill.Source => Unit) extends HeldFillWalk.Lane {
    def seek(after: Option[UUID], limit: Int): List[UUID] = real.seek(after, limit)
    def inheritedAdmission(binding: HeldPiecesProof.Binding): Boolean = real.inheritedAdmission(binding)
    val reading: HeldSearchVerify.Lane = new HeldSearchVerify.Lane {
      def read[A](step: Step)(work: HeldSearchVerify.Reading => A): A =
        real.reading.read(step)(at => { if (step == Step.Header) header(at); work(at) })
    }
    def switch: HeldRestoreSwitch.Lane = real.switch
    def reconciliation: HeldOmissionReconcile.Lane = real.reconciliation
    def ordinary(id: UUID): PiecesFill.Outcome = { delegating(id); real.ordinary(id) }
    def cleanup(id: UUID, seen: HeldFillWalk.Seen): Unit = real.cleanup(id, seen)
    def detach(row: SearchFill.Source, point: PiecesSwitch.IndexPoint): Unit = { detaching(row); real.detach(row, point) }
  }
  private val nothing: Any => Unit = _ => ()

  check("an earlier-space carried publication installs with indexing off, replays without a block, and only the verifier adds the ranges disclaimer") { f =>
    val w = world(f)
    val shape = w.carried()
    val id = shape.key.session
    choice(w.storage, IndexingChoice.Disable)
    val e = new Earlier(f, w)
    val catalog = start(e)
    val consent = preference(w)
    assert(consent.nonEmpty)
    // The ten inherited slots are joined to their own posting by the inventory: no step takes them on trust.
    assertEquals(walk(lane(e.storage, catalog)), (true, Vector(id -> Result.Installed)))
    val receipt = e.row(id).flatMap(_.receipt).get
    assertEquals(receipt.binding.count, EnvelopePieces)
    assertEquals(e.point(id), PiecesSwitch.IndexPoint(receipt.life, Some(receipt.head)))
    assertEquals(preference(w), consent)
    val landed = slots(f)
    assertEquals(walk(lane(e.handle(f.engine()), catalog)), (true, Vector(id -> Result.RestoredCurrent)))
    assertEquals(slots(f), landed)
    assertEquals(verify(verifier(e.storage, catalog)),
      (false, Vector(named(id, EnvelopePieces, HeldSearchVerify.Result.HeldResolvedPrefix), named(id, EnvelopePieces, MissingPartition))))
  }

  check("bounded turns on cold handles resume one attempt; the replay of the installation writes nothing") { f =>
    val w = world(f)
    val (key, _) = w.root(2)
    val id = key.session
    choice(w.storage, IndexingChoice.Disable)
    val e = new Earlier(f, w)
    val catalog = start(e)
    // One advance a turn: the proof's turns leave a checkpoint, then the restore's turns leave its journal row.
    var turns = 0
    while (e.row(id).isEmpty) {
      assertEquals(walk(lane(e.handle(f.engine()), catalog), steps = 1), (false, Vector(id -> Result.MoreWork)))
      turns += 1
      assert(turns < 40, "the restore never reached its journal")
    }
    val pending = e.row(id).get
    assert(pending.receipt.isEmpty && !pending.ended)
    assertEquals(e.point(id).head, None)
    val cold = e.handle(f.engine())
    assertEquals(walk(lane(cold, catalog)), (true, Vector(id -> Result.Installed)))
    val installed = e.row(id).get
    assertEquals(installed.cursor.attempt, pending.cursor.attempt)
    val receipt = installed.receipt.get
    assertEquals(e.point(id), PiecesSwitch.IndexPoint(receipt.life, Some(receipt.head)))
    val landed = slots(f)
    assertEquals(walk(lane(e.handle(f.engine()), catalog)), (true, Vector(id -> Result.RestoredCurrent)))
    assertEquals(slots(f), landed)
    assertEquals(verify(verifier(cold, catalog)),
      (false, Vector(named(id, 2, HeldSearchVerify.Result.HeldResolvedPrefix), named(id, 2, MissingPartition))))
  }

  for (confirming <- List(false, true)) {
    check(s"a same-space publication that moved before the delegation is reported only after a confirming read; confirmation ${if (confirming) "allowed" else "refused"}") { f =>
      val w = world(f)
      val root = w.request(2, None, 0, "predecessor")
      val first = w.claim(root)
      publish(w, first, 2)
      val id = first.sessionId
      val g1 = w.key(id).candidate
      val generations = ArrayBuffer.empty[Option[UUID]]
      val moved = Hooked(lane(w.storage, w.catalog), at => {
        generations += at.source(id).flatMap(_.published)
        if (generations.size == 2 && !confirming) throw DomainError("test-refused", "the confirming read is refused")
      }, _ => {
        val next = w.claim(w.request(3, Some(root.source), first.revision, "successor"))
        publish(w, next, 3)
      }, nothing)
      val (answer, seen) = attempt(moved, 40, 0)
      val g2 = w.key(id).candidate
      assertNotEquals(g1, g2)
      assertEquals(w.seen(Key(id, g1)).history, Vector.empty)
      val current = w.seen(Key(id, g2))
      // The fill that the walk delegated served the publication that is current when it decided.
      assertEquals(current.history.lastOption.flatMap(_.receipt), current.point.head.map(h => Receipt.Installed(h.pin)))
      if (confirming) {
        assertEquals((answer.get, seen), (true, Vector(id -> Result.Installed)))
        assertEquals(generations.toVector, Vector(Some(g1), Some(g2)))
      } else {
        assertEquals(answer.failed.get.asInstanceOf[DomainError].code, "test-refused")
        assertEquals(seen, Vector.empty)
      }
    }
  }

  check("recorded omissions settle read-only beside an ordinary installation") { f =>
    val w = world(f)
    val (ordinary, _) = w.root(2)
    assertEquals(w.fill(ordinary), PiecesFill.Outcome.Installed)
    val (omitted, _) = w.root(2)
    assertEquals(w.fill(omitted, limit = 1), PiecesFill.Outcome.NotIndexed(Reason.Count))
    val before = state(f, w)
    val written = slots(f)
    val (complete, seen) = walk(lane(w.storage, w.catalog))
    assert(complete)
    assertEquals(seen.toMap, Map(ordinary.session -> Result.OrdinaryCurrent, omitted.session -> Result.OrdinaryOmission(Reason.Count)))
    assertEquals(slots(f), written)
    assertEquals(state(f, w), before)
  }

  check("an ended source with a live index is detached under its tombstone; a recreated life and the other index are left alone") { f =>
    val w = world(f)
    val ended = w.storage.ingest(Owner, w.request(1, None, 0, "ended")).sessionId
    val recreated = w.storage.ingest(Owner, w.request(1, None, 0, "recreated")).sessionId
    for (id <- List(ended, recreated)) {
      w.units.write { (_, pieces, heads) =>
        for (index <- List(pieces, heads)) index.createIncarnation(id.toString, index.incarnation(id.toString))(true)
        ()
      }
      markPurged(w, id)
    }
    val before = (readIndex(w, ended), readIndex(w, recreated))
    assert(List(before._1, before._2).forall((pieces, heads) => pieces.life.live && heads.life.live))
    var successor = Option.empty[PiecesSwitch.IndexPoint]
    val moved = Hooked(lane(w.storage, w.catalog), nothing, _ => (), row => if (row.id == recreated) {
      val source = row.id.toString
      w.units.write { (_, pieces, _) => require(PiecesPurge.detach(pieces, source)) }
      w.units.write { (_, pieces, _) => pieces.createIncarnation(source, pieces.incarnation(source))(true); () }
      successor = Some(readIndex(w, recreated)._1)
    })
    val (complete, seen) = walk(moved)
    assert(!complete)
    assertEquals(seen.toMap, Map(ended -> Result.Detached, recreated -> Result.Moved))
    for (point <- List(readIndex(w, ended)._1, readIndex(w, ended)._2)) assert(!point.life.live && point.head.isEmpty)
    assert(readIndex(w, ended)._1.life.epoch > before._1._1.life.epoch)
    // The life that another writer made is untouched, and so is the index that the refused unit would have detached.
    assert(successor.exists(_.life.live))
    assertEquals(readIndex(w, recreated)._1, successor.get)
    assertEquals(readIndex(w, recreated)._2, before._2._2)
  }

  check("an unfenced orphan is reported and left alone, and the key after it is still installed") { f =>
    val w = world(f)
    val (good, _) = w.root(2)
    val orphan = new UUID(0L, 1L)
    w.units.write { (_, pieces, _) =>
      pieces.createIncarnation(orphan.toString, pieces.incarnation(orphan.toString))(true)
      ()
    }
    val planted = ClickHouseHeldFillPlants.checkpoint(orphan)
    w.storage.writing(_.put(planted))
    assertEquals(w.independent.readSnapshot((view, _, _, _) => view.get(planted.kind, planted.key)), Some(planted))
    assert(ClickHouseHeldPiecesRows.checkpoint(orphan, planted).nonEmpty)
    val life = readIndex(w, orphan)._1
    assert(life.life.live)
    val (complete, seen) = walk(lane(w.storage, w.catalog))
    assert(!complete)
    assertEquals(seen, Vector(orphan -> Result.UnfencedWork(orphan, MissingAuthority.SourceRow), good.session -> Result.Installed))
    assertEquals(w.independent.readSnapshot((view, _, _, _) => view.get(planted.kind, planted.key)), Some(planted))
    assertEquals(readIndex(w, orphan)._1, life)
  }

  check("a sealed restore left behind a replaced publication is retired in the writer's own block and the successor installs") { f =>
    val w = world(f)
    val root = w.request(2, None, 0, "predecessor")
    val first = w.claim(root)
    publish(w, first, 2)
    val id = first.sessionId
    choice(w.storage, IndexingChoice.Disable)
    val e = new Earlier(f, w)
    val catalog = start(e)
    val handoff = e.seal(id)
    val g1 = published(w, id)
    // The successor is published by the later deployment, whose job is claimed only while the owner's indexing is on.
    choice(w.storage, IndexingChoice.Enable)
    e.storage.ingest(Owner, w.request(3, Some(root.source), first.revision, "successor"))
    val next = e.storage.claim(e.storage.knownProfiles, ClaimScope.Owner(Owner), 300).get
    require(next.sessionId == id && e.storage.publishProblems(next, new SyntheticRows(next, 1, 3, w.config.embedding.dimensions)))
    val g2 = published(w, id)
    assertNotEquals(g1, g2)
    val proof = ChronicleKinds.HeldPieces
    def checkpoint = e.storage.reading(view => view.get(proof.name, proof.key(id)).flatMap(ClickHouseHeldPiecesRows.checkpoint(id, _)))
    assert(checkpoint.nonEmpty)
    assertEquals(walk(lane(e.storage, catalog)), (true, Vector(id -> Result.Installed)))
    // The row of the replaced attempt is retired and keeps its stage's anchor; its stage and its obsolete proof are gone.
    val retired = e.row(id).get
    assertEquals(retired.cursor.attempt, handoff.row.cursor.attempt)
    assert(retired.ended && retired.receipt.isEmpty)
    assertEquals(intercept[RetrievalError](e.status(handoff.token.stage)).code, "stale-claim")
    assertEquals(checkpoint, None)
    // What is current is the ordinary installation of the successor, not a restore.
    val ordinary = w.seen(Key(id, g2.get))
    val head = e.point(id).head
    assert(head.nonEmpty)
    assertEquals(ordinary.history.lastOption.flatMap(_.receipt), head.map(h => Receipt.Installed(h.pin)))
    val landed = slots(f)
    assertEquals(walk(lane(e.handle(f.engine()), catalog)), (true, Vector(id -> Result.OrdinaryCurrent)))
    assertEquals(slots(f), landed)
  }
}
