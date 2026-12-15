package chronicle.storage.mongodb

import chronicle.storage.files.RootBinding
import chronicle.DomainError
import chronicle.storage.transfer.{Backend, Sequence, TargetId, TransferFailure}
import chronicle.storage.transfer.Manifest.Placement
import ponygirls.mongodb.{MongoEndpoint, MongoInventory, ReadUnit}

/** The placement check of the SUCCESSOR of a transfer that handed its upload directory to this MongoDB store, scoped to one checked
  * acquisition (dark: nothing outside the directory route of the imported Files start derives it).
  *
  * The ordinary check ([[MongoFilePlacement.requirePlacement]]) refuses a directory-placed store that holds a transfer's control, as it
  * must: an ordinary store holds none. And the joined start compares the runtime's identity with the archive of the root, which for a
  * successor is the SOURCE's. Neither rule is changed. This is a different rule for a different, narrower standing: the one completed
  * import that [[MongoImportedStoreStart]] has just proved against the operator's independently selected root, the trusted bindings and the
  * default importer's own reader, under the directory's service lease. It cannot be built from a path, a marker, a control document or a
  * binding row: [[derive]] takes the probe whose occurrence was proved and the lent handle of that proof, and refuses when they disagree.
  *
  * What it requires of every unit it judges, reading the database's own rows again: the control document is EXACTLY the proved one (its
  * mode Complete, the reservation, the hand-off, the heads, the certificate), the anchor names that reservation, the freeze has no negative
  * decision, the journal's last receipt is the proved one, the binding row is the selected root, no native bytes lie beside the
  * directory's, and the ledger's newest adoption and ordinal are the proved ones. Pure reads: it writes nothing and opens no directory. */
private[mongodb] object MongoSuccessorSearchPlacement {
  import MongoImportedStoreStart.{Probe, Reason, Ready, Refused}

  final class Authority private[MongoSuccessorSearchPlacement] (val root: RootBinding, checked: MongoImportedStoreEvidence.Completion) {
    /** The database holds, in `unit`, the very import this authority was derived from. */
    def requirePlacement(unit: ReadUnit): Unit = {
      val state = MongoTransferJournal.current(unit).getOrElse(throw Refused(Reason.Moved, "the transfer's control document is gone"))
      if (state != checked.state) throw Refused(Reason.Moved, "the transfer's control document is not the proved one")
      try MongoTransferJournal.checkAnchor(unit, state.reservation) catch {
        case _: TransferFailure => throw Refused(Reason.Evidence, "the anchor does not name the proved reservation")
      }
      if (MongoTransferJournal.negative(unit, state.reservation.id).nonEmpty) throw Refused(Reason.Standing, "a negative decision of the freeze")
      val previous = Sequence(state.progress.sequence.value - 1L)
      if (!MongoTransferJournal.entry(unit, state.reservation, previous).contains(checked.last))
        throw Refused(Reason.Evidence, "the journal's last receipt is not the proved one")
      try MongoFilePlacement.requireImported(unit, root) catch {
        case _: DomainError => throw Refused(Reason.Placement, "the binding row or the native bytes are not the selected root's")
      }
      if (!MongoSearchStartup.newestOn(unit).contains(checked.ordinal -> checked.adoption))
        throw Refused(Reason.Moved, "the ledger's newest adoption is not the proved one")
    }

    /** The runtime's identity is the reservation's target (the incarnation), not the archive the root was reserved for: for a successor
      * that archive is the source's. */
    def requireIncarnation(observed: MongoInventory.Database, endpoint: MongoEndpoint): Unit = {
      val actual = observed.runtime.flatMap(_.uuid).map(TargetId(_, endpoint.database, Backend.MongoDB)).filter(_ => observed.generation.nonEmpty)
      if (!actual.contains(checked.target)) throw Refused(Reason.Moved, "the database is not the incarnation the import was proved on")
    }

    override def toString: String = "Authority(<opaque>)"
  }

  /** The authority of the acquisition `ready` of the probe `probed`, over the root `pin` that the operator selected. */
  def derive(probed: Probe, ready: Ready, pin: RootBinding): Authority = {
    val facts = probed.occurrence.facts
    facts.state.reservation.placement match {
      case Placement.Files(held) if held == pin => ()
      case _ => throw Refused(Reason.Placement, "the proved import is not a Files import over the selected root")
    }
    if (ready.completed != facts.state.completed) throw Refused(Reason.Moved, "the lent handle is not that of the probed occurrence")
    new Authority(pin, facts)
  }
}
