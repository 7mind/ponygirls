package chronicle.storage.clickhouse

import chronicle.*
import java.util.UUID
import ponygirls.retrieval.RetrievalUnit

/** Dark earlier-space maintenance, restartable from the journals. A key is classified through the real held reading
  * under the occurrence the caller witnessed; only the walk's own units act on it, and each of them compares that same
  * occurrence on its snapshot or writer before it decides: the ordinary fill of a current-space publication, the
  * preparation and installation of an earlier-space one (the owner's indexing is left as it is), the retirement of
  * stale work, the detachment under a tombstone and the read-only settlement of recorded omissions. */
private[clickhouse] final class ClickHouseHeldFillWalk(storage: ClickHouseStorage, catalog: IndexProfileCatalog,
    kept: ClickHouseHeldReading.Witness) extends HeldFillWalk.Lane {
  import ClickHouseHeldFillWalk.*

  private val deployed = catalog.preferred
  private val units = ClickHouseSearchUnits.witnessed(storage, deployed, kept)
  private val directory = new ClickHouseHeldFillDirectory(storage, units)
  private val installer = new ClickHouseHeldRestoreSwitch(storage, units, deployed)
  require(catalog.knownProfiles == storage.knownProfiles && units.publicationProfile == SearchUnits.profile(deployed))

  val reading: HeldSearchVerify.Lane = ClickHouseHeldSearchVerify.secondLook(ClickHouseHeldReading.open(storage, catalog, kept))
  val switch: HeldRestoreSwitch.Lane = installer
  val reconciliation: HeldOmissionReconcile.Lane = new ClickHouseHeldOmissionReconcile(storage, units)

  def seek(after: Option[UUID], limit: Int): List[UUID] = directory.seek(after, limit)

  // ClickHouseHeldPiecesInventory joins every selected slot (inherited ones too) to its lexical and vector posting
  // and to the piece, as bags, and compares the run directory with the publication; there is no inherited posting
  // that a later step would have to take on trust.
  def inheritedAdmission(binding: HeldPiecesProof.Binding): Boolean = false

  def ordinary(id: UUID): PiecesFill.Outcome =
    PiecesFill.run(id, new ClickHousePiecesFill(storage, units, catalog, id), RetrievalUnit.MaxManifestPieces)

  /** The seen state is rechecked on this writer, beside the block's own inventory; the erase of a checkpoint and the
    * retirement of a restore row commit together or not at all. */
  def cleanup(id: UUID, seen: HeldFillWalk.Seen): Unit = storage.unit(Retire) { raw =>
    units.writeJoinedOn(raw) { (view, pieces) =>
      installer.preparation.retiring(view, pieces, id) { joined =>
        HeldFillWalk.retire(id, seen, ClickHouseSearchVerifyRows.source(view, id), joined)
      }
    }
  }

  /** Both indexes are detached under the walked tombstone and the walked point of the pieces index, or neither is. */
  def detach(row: SearchFill.Source, point: PiecesSwitch.IndexPoint): Unit = storage.unit(Detach) { raw =>
    units.writeIndexesOn(raw) { (pieces, heads) =>
      val source = row.id.toString
      if (!row.tombstone || !point.life.live || !ClickHouseSearchVerifyRows.source(raw, row.id).contains(row) ||
        PiecesSwitch.point(pieces, source) != point) PublicationPieces.stale()
      val _ = PiecesPurge.detach(pieces, source)
      val _ = PiecesPurge.detach(heads, source)
    }
  }
}

private[clickhouse] object ClickHouseHeldFillWalk {
  val Retire = "heldFillRetire"
  val Detach = "heldFillDetach"
}
