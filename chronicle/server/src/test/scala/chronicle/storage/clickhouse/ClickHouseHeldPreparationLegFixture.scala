package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesPreparationContract.Owner
import java.util.{Collections, UUID, WeakHashMap}

/** The held restore preparation contract over the proof leg's joined Archive and its fixture operations, on one owned
  * database. Logical upkeep is the maintenance's `sweepStaged` and `collectIndex`; there is no physical collection
  * (owner decision Q639), so the contract's reclaiming cases are not registered here. All damage is typed, scoped to
  * the named row of this case and read back independently of the product before the readers are called. */
private[clickhouse] object ClickHouseHeldPreparationLegFixture extends PiecesPreparationContract.Backend {
  import munit.Assertions.*
  import ChronicleKinds.Target

  private val proof = ClickHouseHeldProofLegFixture
  val forms = proof.forms
  val pieceCountSealCursor = proof.pieceCountSealCursor

  def use(settings: Config, form: SpaceForm)(work: PiecesPreparationContract.Fixture => Unit): Unit = proof.use(settings, form)(work)
  def withAlternate(settings: Config, catalog: IndexProfileCatalog)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    proof.withAlternate(settings, catalog)(work)

  private val lanes = Collections.synchronizedMap(new WeakHashMap[SessionArchive, ClickHouseHeldRestorePreparation])
  /** Each Archive's own lane, over its own storage and joined units, deployed on its own preferred profile. */
  def lane(a: SessionArchive): ClickHouseHeldRestorePreparation = {
    val h = proof.archive(a)
    lanes.synchronized {
      Option(lanes.get(h)).getOrElse {
        val made = new ClickHouseHeldRestorePreparation(h.native, h.units, h.catalog.preferred)
        lanes.put(h, made)
        made
      }
    }
  }

  def maintenance(a: SessionArchive): Unit = {
    val upkeep = proof.archive(a).native.maintenance
    (upkeep.sweepStaged *> upkeep.collectIndex).unsafeRunSync()
  }

  def ordinals(a: SessionArchive, generation: UUID, count: Int): Vector[Option[Int]] = {
    val stored = proof.ties(a, generation)
    assertEquals(stored.size, count)
    stored
  }

  private def sql(s: String): String = "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'"

  /** Locate the one stored posting of this piece, delete exactly that physical row, and read the table back. */
  def damagePosting(a: SessionArchive, chunk: UUID): Unit = {
    val db = proof.archive(a).db.db
    val pieces = ChronicleTables.Pieces.name
    // The owner is the key prefix of the posting table; the piece id is the stored body's own id.
    def located() = db.rows(s"SELECT source, stage, ordinal FROM $pieces WHERE namespace=${sql(Owner)} " +
      s"AND JSONExtractString(value,'id')=${sql(chunk.toString)}").map(r => (r.text("source"), r.text("stage"), r.whole("ordinal")))
    val found = located()
    assertEquals(found.size, 1)
    val (source, stage, ordinal) = found.head
    val slot = s"namespace=${sql(Owner)} AND source=${sql(source)} AND stage=${sql(stage)} AND ordinal=$ordinal"
    def count() = db.rows(s"SELECT count() AS n FROM $pieces WHERE $slot").head.whole("n")
    assertEquals(count(), 1L)
    db.command(s"ALTER TABLE $pieces DELETE WHERE $slot SETTINGS mutations_sync=2")
    assertEquals(count(), 0L)
    assertEquals(located(), Vector.empty)
  }

  /** Remove the disabled owner's stored target row only, and read that very row back. */
  def clearDisabledTarget(a: SessionArchive): Unit = {
    val h = proof.archive(a)
    assert(h.native.writing { view =>
      val row = view.get(Target.name, Target.key(Owner))
      row.foreach(r => view.delete(r.kind, r.key))
      row.nonEmpty
    })
    assertEquals(h.native.reading(_.get(Target.name, Target.key(Owner))), None)
  }

  private final class Unsubmitted extends RuntimeException(null, null, false, false)

  /** Finish the real step in the unit's overlay, leave the callback by a sentinel that can only leave before
    * submission, and propagate the supplied failure outside the unit. A native unknown outcome is not this arrangement. */
  def abort[A](a: SessionArchive, real: HeldRestoreWork.Lane, id: UUID, proofWrite: Boolean)
      (action: HeldRestoreWork.Scope => A)(supplied: => StorageFailure): Nothing = {
    val h = proof.archive(a)
    require(real eq lane(a))
    val stopped = new Unsubmitted
    val head = h.native.reading(_.head)
    var failure = Option.empty[StorageFailure]
    try real.unit[Nothing](id, proofWrite) { scope =>
      action(scope)
      failure = Some(supplied)
      throw stopped
    } catch { case e: Unsubmitted if e eq stopped =>
      assertEquals(h.native.reading(_.head), head)
      throw failure.get
    }
  }
}
