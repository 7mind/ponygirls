package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.HeldMixedInstallFixture.{HeadOnly, ReceiptOnly}
import chronicle.HeldRestoreJournal.{Receipt, Row}
import java.util.UUID
import ponygirls.clickhouse.{ReadView, Row as NativeRow}
import ponygirls.retrieval.*

/** The neutral held-switch contract's own seams over the actual joined Archive of [[ClickHouseHeldProofLegFixture]]: the
  * product's lane bound to the archive and catalog the case supplies, the native ranking ties, a second real writer for the
  * ordinary publication, and the two mixed images in ClickHouse's stored form.
  *
  * The mixed images are planted by [[Mixed]]. Each is a single typed edit of the current held-restore row, written under
  * the row's own key and nonce by [[ClickHouseHeldRestoreRows.entry]] and never through the journal's `save`:
  *  - receipt only: the sealed row gains exactly the receipt of an install that aborted before its block was submitted;
  *    the pieces head and the installed-version mark of the stage stay absent;
  *  - head only: the row of a committed install loses exactly its receipt; the head, the installed-version mark and the
  *    life stay.
  * Before the edit the stored row is read and compared with the row the caller names, key and nonce included; after it
  * the stored entry, its nonce, the anchor, the life, the head and the stage status are read again in one fresh snapshot
  * of the store, not through the product's lane, and compared with what the plant must leave. The anchor row is never
  * written. A later walk leg reuses [[Mixed]] and [[lane]] as they are (`private[clickhouse]`). */
private[clickhouse] object ClickHouseHeldSwitchLegFixture {
  import ChronicleKinds.{HeldRestore, HeldRestoreAnchor}
  import munit.Assertions.*

  val backend: PiecesPreparationContract.Backend = ClickHouseHeldProofLegFixture

  /** The product's lane over the archive that the case supplies, never over a rebuilt one. */
  def lane(a: SessionArchive): HeldRestoreSwitch.Lane = {
    val h = ClickHouseHeldProofLegFixture.archive(a)
    new ClickHouseHeldRestoreSwitch(h.native, h.units, h.catalog.preferred)
  }

  /** The native ranking ordinals of the published pieces. A publication of no piece has none to read: the native read
    * refuses an empty page, and the answer for a count of zero is the empty vector. */
  def ties(a: SessionArchive, generation: UUID, count: Int): Vector[Option[Int]] =
    if (count == 0) Vector.empty
    else ClickHouseHeldProofLegFixture.ties(a, generation).ensuring(_.size == count, "the native ties are not one for each piece")

  /** A second storage handle, on an engine of its own, publishes the ordinary candidate; the trace wraps that
    * publication's own preparation (its candidate lane), so that its sealed-version commit is the trace's. */
  def contest(a: SessionArchive, settings: Config, trace: PiecesCarryFixture.Trace, claim: Claim, rows: ProblemRows): Boolean = {
    val active = ClickHouseHeldProofLegFixture.archive(a)
    val store = ClickHouseStorage.withHeadWrites(active.db.engine(), settings, active.catalog, global, active.db.limits, UnitSeam.none, None, () => ())
    val units = store.searchUnits.get
    val preparation = new ClickHousePiecesPreparation(store, units, active.catalog, lane => trace.lane(lane))
    new ClickHousePiecesSwitch(store, units).publish(claim, rows)(staged => preparation.prepare(claim, staged))
  }

  def mixed(a: SessionArchive): HeldMixedInstallFixture = new Mixed(ClickHouseHeldProofLegFixture.archive(a))

  /** What one fresh snapshot of the store says about the sealed attempt's five components, with the stored entries. */
  private final case class Seen(entry: Option[NativeRow], anchor: Option[NativeRow], row: Option[Row], nonce: Option[UUID],
      life: Incarnation, head: Option[ManifestHead], status: StageStatus)

  private[clickhouse] final class Mixed(a: ClickHouseHeldProofLegFixture.Archive) extends HeldMixedInstallFixture {
    private def seen(id: UUID, t: StageToken): Seen = a.units.readSnapshot { (view: ReadView, _, index, _) =>
      val entry = view.get(HeldRestore.name, HeldRestore.key(id))
      Seen(entry, view.get(HeldRestoreAnchor.name, ClickHouseHeldRestoreRows.anchorKey(id, t.incarnation, t.version)),
        entry.map(ClickHouseHeldRestoreRows.current(id, _)), entry.map(e => UUID.fromString(e.columns.s1)),
        index.incarnation(t.source), index.manifestHead(t.source), index.stageStatus(t))
    }

    /** The one edit: the row stored under the key must be exactly `expected` in its canonical stored form. */
    private def replace(id: UUID, token: StageToken, expected: Row, changed: Row): (Seen, Seen) = {
      val before = seen(id, token)
      val nonce = before.nonce.getOrElse(fail("the held-restore row is absent"))
      assertEquals(before.row, Some(expected), "the stored row is not the one the plant names")
      assertEquals(before.entry, Some(ClickHouseHeldRestoreRows.entry(id, nonce, expected)), "the stored row is not canonical")
      assertEquals(before.anchor, Some(ClickHouseHeldRestoreRows.anchorEntry(id, token)), "the sealed token's anchor")
      a.native.writing { view =>
        assertEquals(view.get(HeldRestore.name, HeldRestore.key(id)), before.entry, "the row changed before the plant")
        view.put(ClickHouseHeldRestoreRows.entry(id, nonce, changed))
      }
      val after = seen(id, token)
      assertEquals(after.entry, Some(ClickHouseHeldRestoreRows.entry(id, nonce, changed)), "stored form after the plant")
      assertEquals(after.row, Some(changed))
      assertEquals(after.nonce, Some(nonce), "the plant keeps the row's nonce")
      assertEquals(after, before.copy(entry = after.entry, row = Some(changed)), "the plant changes the row alone")
      (before, after)
    }

    def plantReceipt(plant: ReceiptOnly): Unit = {
      val token = plant.sealedRow.stage.get.stage; val receipt = plant.receipt
      val (before, after) = replace(plant.source, token, plant.sealedRow, plant.sealedRow.copy(receipt = Some(receipt)))
      assertEquals(after.row.flatMap(_.receipt), Some(receipt))
      assertEquals(after.head, None, "receipt only: no head")
      assertEquals(after.status.installed, None, "receipt only: no installed-version mark")
      assertEquals(after.life, token.incarnation, "receipt only: the original life")
      assertEquals(after.anchor.map(ClickHouseHeldRestoreRows.anchor(plant.source, token.incarnation, token.version, _)), Some(token))
      assertEquals(before.row.flatMap(_.receipt), None)
    }

    def eraseReceipt(plant: HeadOnly): Unit = {
      val receipt = plant.receipt; val token = plant.installedRow.stage.get.stage
      val (before, after) = replace(plant.source, token, plant.installedRow, plant.installedRow.copy(receipt = None))
      assertEquals(before.row.flatMap(_.receipt), Some(receipt))
      assertEquals(after.row.flatMap(_.receipt), None)
      assertEquals(after.head, Some(receipt.head), "head only: the committed head")
      assertEquals(after.status.installed, Some(receipt.head.pin), "head only: the installed-version mark")
      assertEquals(after.life, receipt.life, "head only: the installed life")
      assertEquals(after.anchor.map(ClickHouseHeldRestoreRows.anchor(plant.source, token.incarnation, token.version, _)), Some(token))
    }
  }
}
