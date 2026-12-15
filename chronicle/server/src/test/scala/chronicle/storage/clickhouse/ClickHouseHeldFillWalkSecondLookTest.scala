package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.HeldFillWalk.Result
import java.util.UUID
import scala.collection.mutable.ArrayBuffer
import scala.util.Try

/** The held fill walk over a native store whose ordinarily installed head has a damaged legacy evidence. The held reading
  * signals damage under an installed head by its own second-look signal; the walk is the neutral one, which answers what
  * its reading returns, so the second look is the reading's own and is taken before the walk sees it. */
final class ClickHouseHeldFillWalkSecondLookTest extends munit.FunSuite {
  import ClickHouseHeldInstallFixture.world
  import ClickHousePiecesFillFixtures.{Owner, World}
  import ClickHouseHeldVerifyFixture.dropPosting
  import ClickHouseSearchFillFixture.load
  import HeldSearchVerify.Step
  import PiecesPreparationJournal.Key

  override val munitTimeout = ClickHouseAdapter.LegBound

  private def check(name: String)(run: ClickHouseFixture => Unit): Unit = test(name) {
    val before = load
    try ClickHouseFixture(run) finally println(s"held fill walk second look: $name (load $before to $load)")
  }

  private def positive(s: String): String = s"'${s.ensuring(_.forall(c => c.isLetterOrDigit || c == '-' || c == '_'))}'"

  private def lane(w: World): ClickHouseHeldFillWalk = new ClickHouseHeldFillWalk(w.storage, w.catalog, ClickHouseHeldReading.observe(w.storage, w.catalog))

  private def attempt(lane: HeldFillWalk.Lane): (Try[Boolean], Vector[(UUID, Result)]) = {
    val seen = ArrayBuffer.empty[(UUID, Result)]
    val answer = Try(HeldFillWalk.run(lane, 128, 40, 0)((id, result) => { seen += id -> result; () }).unsafeRunSync())
    answer -> seen.toVector
  }

  /** The reading as a store would hand it that returns the invalid legacy proof of the publication directly. */
  private def direct(real: ClickHouseHeldFillWalk, reason: HeldPiecesProof.Reason): HeldFillWalk.Lane = new HeldFillWalk.Lane {
    def seek(after: Option[UUID], limit: Int): List[UUID] = real.seek(after, limit)
    def inheritedAdmission(binding: HeldPiecesProof.Binding): Boolean = real.inheritedAdmission(binding)
    val reading: HeldSearchVerify.Lane = new HeldSearchVerify.Lane {
      def read[A](step: Step)(work: HeldSearchVerify.Reading => A): A = real.reading.read(step) { at =>
        work(new HeldSearchVerify.Reading {
          def index = at.index
          override def ranges(token: String, after: Option[HeldSearchVerify.StoredRange], limit: Int) = at.ranges(token, after, limit)
          def sources(after: Option[UUID]) = at.sources(after)
          def source(id: UUID) = at.source(id)
          def publicationOf(row: SearchFill.Source) = at.publicationOf(row)
          def ordinary(key: Key) = at.ordinary(key)
          def borrow[B](id: UUID)(use: (HeldPiecesWork.View, HeldRestoreJournal.Reader) => B): B = throw new HeldPiecesWork.Invalid(reason)
        })
      }
    }
    def switch: HeldRestoreSwitch.Lane = real.switch
    def reconciliation: HeldOmissionReconcile.Lane = real.reconciliation
    def ordinary(id: UUID): PiecesFill.Outcome = real.ordinary(id)
    def cleanup(id: UUID, seen: HeldFillWalk.Seen): Unit = real.cleanup(id, seen)
    def detach(row: SearchFill.Source, point: PiecesSwitch.IndexPoint): Unit = real.detach(row, point)
  }

  /** The first component of the stored legacy vector of the first slot, moved by one half in the store's own form and read back on another connection. */
  private def plantVector(f: ClickHouseFixture, w: World, id: UUID): Unit = {
    val pub = PubRow.value(w.independent.readSnapshot((view, _, _, _) => view.get(ChronicleKinds.Pub.name, PubRow.key(Owner, id))).get)
    val table = ChronicleTables.vectors(w.config.embedding.dimensions).name
    val addr = s"namespace=${positive(Owner)} AND source=${positive(id.toString)} AND stage=${positive(pub.runs.head.vectors)} AND ordinal=0"
    def stored = f.db.rows(s"SELECT embedding FROM $table WHERE $addr").map(_.decimals("embedding").map(_.toDouble))
    val old = stored
    require(old.size == 1)
    f.db.command(s"ALTER TABLE $table UPDATE embedding=arrayMap((x, i) -> if(i = 1, x + 0.5, x), embedding, arrayEnumerate(embedding)) WHERE $addr SETTINGS mutations_sync=2")
    val now = stored
    require(now.size == 1 && math.abs(now.head.head - old.head.head - 0.5) < 1e-4 && now.head.tail == old.head.tail)
  }

  check("damage to the legacy posting under an ordinarily installed head ends the walk as an unproved admission of that publication, not as the reading's own signal") { f =>
    val w = world(f)
    val (key, _) = w.root(2)
    assertEquals(w.fill(key), PiecesFill.Outcome.Installed)
    val id = key.session
    assertEquals(attempt(lane(w)), (scala.util.Success(true), Vector(id -> Result.OrdinaryCurrent)))
    dropPosting(f, w, key)
    val (answer, seen) = attempt(lane(w))
    assertEquals(answer, scala.util.Success(false))
    assertEquals(seen, Vector(id -> Result.UnprovedAdmission(id, HeldPiecesProof.Reason.Posting)))
    // The answer is the neutral walk's own for a reading that returns the invalid proof directly.
    assertEquals(attempt(direct(lane(w), HeldPiecesProof.Reason.Posting)), (answer, seen))
  }

  check("damage to another fact of the legacy evidence under an ordinarily installed head ends the walk as the neutral walk ends for a reading that returns it directly") { f =>
    val w = world(f)
    val (key, _) = w.root(2)
    assertEquals(w.fill(key), PiecesFill.Outcome.Installed)
    plantVector(f, w, key.session)
    val reference = attempt(direct(lane(w), HeldPiecesProof.Reason.Vector))
    val reason = reference._1.failed.get match {
      case invalid: HeldPiecesWork.Invalid => invalid.reason
      case other => fail(s"the neutral walk did not end with the invalid proof: $other")
    }
    assertEquals(reason, HeldPiecesProof.Reason.Vector)
    val (answer, seen) = attempt(lane(w))
    assertEquals(seen, reference._2)
    answer.failed.get match {
      case invalid: HeldPiecesWork.Invalid => assertEquals(invalid.reason, reason)
      case other => fail(s"the walk ended with ${other.getClass.getName}, not the invalid proof")
    }
  }
}
