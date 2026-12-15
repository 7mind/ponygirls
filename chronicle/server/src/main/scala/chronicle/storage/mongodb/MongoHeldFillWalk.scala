package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID
import ponygirls.mongodb.ReadUnit
import ponygirls.retrieval.RetrievalUnit

/** Dark earlier-space maintenance. Only the joined writer may act on a walked key. Every deciding snapshot and writer of the walk (the
  * directory's pages, the reading lane, the restore's preparation and switch, the omission settlement, the ordinary fill, the cleanup
  * and the detach) is judged by the acquired check `check` ([[MongoStrictCheck]]); the four-argument constructor is the fixtures'. */
private[mongodb] final class MongoHeldFillWalk(storage: MongoStorage, catalog: IndexProfileCatalog,
    check: MongoStrictCheck, reader: MongoHeldReading) extends HeldFillWalk.Lane {
  def this(storage: MongoStorage, catalog: IndexProfileCatalog, resolution: MongoSearchStartup.Resolved, reader: MongoHeldReading) =
    this(storage, catalog, MongoStrictCheck.direct(storage, catalog, resolution), reader)

  import MongoHeldFillWalk.*
  import MongoSearchUnits.Switches

  private val search = storage.searchUnits.getOrElse(throw new NotBuilt("held fill walk", None))
  private val directory = new MongoHeldFillDirectory(storage, catalog, check)
  private val installer = new MongoHeldRestoreSwitch(storage, catalog, check)
  val reading: HeldSearchVerify.Lane = reader.open(storage, catalog, check)
  val switch: HeldRestoreSwitch.Lane = installer

  def seek(after: Option[UUID], limit: Int): List[UUID] = directory.seek(after, limit)

  // MongoHeldPiecesInventory checks each carried range against its immediate parent's selected ranges.
  // Then it joins every selected slot (including carried ones) to the physical posting, vector and
  // piece, and compares legacy tie order. There is no separate, unproved inherited-posting basis.
  def inheritedAdmission(binding: HeldPiecesProof.Binding): Boolean = false

  private def confirm(unit: ReadUnit): Unit = {
    check(unit)
    ()
  }

  val reconciliation: HeldOmissionReconcile.Lane = new HeldOmissionReconcile.Lane {
    def settle(key: PiecesPreparationJournal.Key): HeldOmissionReconcile.Outcome = search.readForVerify { (unit, native, pieces, _) =>
      confirm(unit)
      HeldOmissionReconcile.settled(key, MongoHeldOmissionReconcile.publication(unit, key.session),
        MongoPiecesJournal.read(native).latest(key), PiecesSwitch.point(pieces, key.session.toString))
    }
  }

  // The ordinary fill judges every unit that decides by this walk's acquired check (MongoPiecesFill.walked),
  // beside its own publication and consent guards and the joined commit fence. The walk confirms again afterward.
  def ordinary(id: UUID): PiecesFill.Outcome =
    PiecesFill.run(id, MongoPiecesFill.walked(storage, catalog, id, check), RetrievalUnit.MaxManifestPieces)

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
