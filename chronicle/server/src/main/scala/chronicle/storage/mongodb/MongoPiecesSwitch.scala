package chronicle.storage.mongodb

import chronicle.{Claim, PiecesPreparationJournal, PiecesSwitch, PublicationParent, PublicationPieces}
import chronicle.PiecesSweep.PruneKey
import chronicle.api.JobState
import ponygirls.mongodb.WriteUnit

private[mongodb] final class MongoPiecesSwitch(storage: ClaimUnits, search: MongoSearchUnits, hooks: MongoPiecesSwitch.Hooks) {
  import PiecesPreparationJournal.{Attempt, Key}

  def apply(claim: Claim, call: StoredStaging, parent: Option[PublicationParent], prepared: Option[Attempt])
      (supersede: (WriteUnit, StoredJob) => Unit): Boolean = PiecesSwitch.run { switching =>
    storage.unit(Units.PublishSwitch) { unit =>
      val held = storage.standing(unit, claim)
      val staged = StagedDocs.get(unit, claim.jobId, claim.runId)
      search.jointOn(unit, MongoSearchUnits.Switches(1, 0)) { (scope, pieces, _) =>
        Publication.switch(unit, held, staged, call, parent, storage.limits.publications, storage.limits.unit,
          job => supersede(unit, job), Some { (source, generation) =>
            // Legacy complete is the only branch that may invoke this callback. It has not yet changed any of
            // the witnesses, and `putLeased` is still the last conditional product write.
            if (!MongoPiecesPreparation.live(storage, unit, claim, call)) PiecesSwitch.race("publication stage or revision changed")
            val key = Key(claim.sessionId, call.generation)
            val basis = PublicationPieces.Basis(source.published.map(_.generation), Some(MongoPublicationPieces.stageIdentity(call)))
            SearchNative.writing(unit, scope) { native =>
              // Enlist before install can poison the scope. A caught refusal still reaches the final lease check
              // and the enclosing scope aborts both the switch and its notice.
              source.published.foreach { old =>
                MongoPiecesSweepNotices.enqueue(native, PruneKey(source.id, Some(old.generation)))
              }
              hooks.install(() => scope.mutate {
                switching.install(claim, key, basis, generation.pieces, prepared, MongoPiecesJournal.write(native), pieces, MongoHeldOmissionReconcile.reader(unit, claim.sessionId)) {
                  MongoPiecesPreparation.live(storage, unit, claim, call)
                }
              })
            }
          }, () => hooks.beforeComplete(unit))
      }
    }
  } { (key, attempt, restored, _) =>
    // A snapshot can still show the old state while an unacknowledged commit is finishing. Observe through
    // a majority-committed fence, after the runtime has attempted to settle the prior writer session.
    storage.writing { unit =>
      search.jointOn(unit, MongoSearchUnits.Switches.Facts) { (scope, pieces, _) =>
        SearchNative.writing(unit, scope) { native =>
          val journal = MongoPiecesJournal.write(native)
          val held = storage.standing(unit, claim)
          val job = held.standing.filter(j => j.state != JobState.Running || MongoPiecesPreparation.live(storage, unit, claim, call)).map(_.state)
          val pointer = Sources.get(unit, key.session).filterNot(_.tombstone).flatMap(_.published).map(_.generation)
          val observation = PiecesSwitch.switchObservation(key, attempt, journal, job, pointer, pieces, restored.nonEmpty)
          // A restored predecessor is withdrawn only if its installation is still the exact one this attempt bound.
          restored.foreach(row => MongoHeldOmissionReconcile.reader(unit, key.session).confirm(row, observation, pieces)(MongoPiecesPreparation.live(storage, unit, claim, call)))
          unit.admit(1, MongoAccountUnits.exclusion.entries)
          MongoAccountUnits.touchExclusion(unit)
          PiecesSwitch.Observed(observation, PiecesSwitch.RollbackEvidence.ExcludesPendingWriter)
        }
      }
    }
  }
}

private[mongodb] object MongoPiecesSwitch {
  final case class Hooks(install: (() => Unit) => Unit = _(), beforeComplete: WriteUnit => Unit = _ => ())
}
