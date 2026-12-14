package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID
import ponygirls.mongodb.ReadUnit
import ponygirls.retrieval.RetrievalUnit

/** Dark earlier-space maintenance. Only the joined writer may act on a walked key. */
private[mongodb] final class MongoHeldFillWalk(storage: MongoStorage, catalog: IndexProfileCatalog,
    resolution: MongoSearchStartup.Resolved, reader: MongoHeldReading) extends HeldFillWalk.Lane {
  import MongoHeldFillWalk.*
  import MongoSearchUnits.Switches

  private val search = storage.searchUnits.getOrElse(throw new NotBuilt("held fill walk", None))
  private val directory = new MongoHeldFillDirectory(storage, catalog, resolution)
  private val installer = new MongoHeldRestoreSwitch(storage, catalog, resolution)
  val reading: HeldSearchVerify.Lane = reader.open(storage, catalog, resolution)
  val switch: HeldRestoreSwitch.Lane = installer

  def seek(after: Option[UUID], limit: Int): List[UUID] = directory.seek(after, limit)

  // MongoHeldPiecesInventory checks each carried range against its immediate parent's selected ranges.
  // Then it joins every selected slot (including carried ones) to the physical posting, vector and
  // piece, and compares legacy tie order. There is no separate, unproved inherited-posting basis.
  def inheritedAdmission(binding: HeldPiecesProof.Binding): Boolean = false

  private def confirm(unit: ReadUnit): Unit = {
    MongoSearchStartup.reopenOn(unit, resolution, catalog)
    ()
  }

  val reconciliation: HeldOmissionReconcile.Lane = new HeldOmissionReconcile.Lane {
    def settle(key: PiecesPreparationJournal.Key): HeldOmissionReconcile.Outcome = search.readForVerify { (unit, native, pieces, _) =>
      confirm(unit)
      HeldOmissionReconcile.settled(key, MongoHeldOmissionReconcile.publication(unit, key.session),
        MongoPiecesJournal.read(native).latest(key), PiecesSwitch.point(pieces, key.session.toString))
    }
  }

  // Like the ordinary walk, this relies on MongoPiecesFill's own publication/consent guards and
  // the joined commit fence. The walk confirms again afterward; MongoPiecesFill cannot borrow
  // the walk's exact ledger-occurrence check inside its deciding units yet.
  def ordinary(id: UUID): PiecesFill.Outcome =
    PiecesFill.run(id, new MongoPiecesFill(storage, catalog, id), RetrievalUnit.MaxManifestPieces)

  def cleanup(id: UUID, seen: HeldFillWalk.Seen): Unit = storage.unit(Retire) { unit =>
    search.jointOn(unit, Switches.Facts) { (scope, pieces, _) =>
      installer.preparation.joined(unit, id, pieces, scope, true) { joined =>
        HeldFillWalk.retire(id, seen, Sources.get(unit, id).map(walked), joined)
      }
    }
  }

  def detach(row: SearchFill.Source, point: PiecesSwitch.IndexPoint): Unit = storage.unit(Detach) { unit =>
    confirm(unit)
    val source = row.id.toString
    if (!row.tombstone || !point.life.live || !Sources.get(unit, row.id).map(walked).contains(row)) PublicationPieces.stale()
    val headsLive = search.jointOn(unit, Switches.Facts) { (_, pieces, heads) =>
      if (PiecesSwitch.point(pieces, source) != point) PublicationPieces.stale()
      heads.incarnation(source).live
    }
    search.jointOn(unit, Switches(1, if (headsLive) 1 else 0)) { (_, pieces, heads) =>
      val _ = PiecesPurge.detach(pieces, source)
      if (headsLive) { val _ = PiecesPurge.detach(heads, source) }
    }
  }
}

private[mongodb] object MongoHeldFillWalk {
  val Retire = "heldFillRetire"
  val Detach = "heldFillDetach"

  def walked(source: StoredSource): SearchFill.Source =
    SearchFill.Source(source.id, source.owner, source.key, source.head, source.tombstone, source.published.map(_.generation))
}
