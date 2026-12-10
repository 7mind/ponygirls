package chronicle.storage.memory

import chronicle.*
import java.time.Clock
import ponygirls.retrieval.{MemoryRetrieval,RetrievalReads,RetrievalUnit}

private[chronicle] final class MemorySearchUnits(archive: MemoryArchive,profile: IndexProfile,clock: Clock) extends SearchUnits {
  import MemoryRetrieval.{Joint,ManifestPolicy,OwnerPolicy}
  private val rows=new MemoryRetrieval.Rows
  // Derived allowance, not account state. The archive owns the only preference rows; refresh under its lock
  // at entry and on preference writes, including writes made before preparing a stage in the same unit.
  // Enablement and groups are admission facts, not inputs to Manifest's consent check.
  private val policy=rows.cell(ManifestPolicy(OwnerPolicy(false,0L),Map.empty))
  private val pieces=MemoryRetrieval.manifest(SessionProjection.piecesNamespace,Some(SearchUnits.profile(profile)),SearchPolicy.candidatesPerLeg,rows,() => clock.instant(),Some(policy))
  private val heads=MemoryRetrieval.manifest(SessionProjection.headsNamespace,None,SearchPolicy.candidatesPerLeg,rows,() => clock.instant(),Some(policy))
  private def refresh(joint: Joint): Unit = joint.set(policy,archive.searchManifestPolicy)

  def read[A](work: (AccountReading,RetrievalReads,RetrievalReads) => A): A =
    readJoined((_,account,pieces,heads) => work(account,pieces,heads))
  private[chronicle] def readJoined[A](work: (MemoryArchive,AccountReading,RetrievalReads,RetrievalReads) => A): A = {
    val (answer,observed)=archive.committed {
      archive.accounts.read { account =>
        val observed=archive.searchIndexingEpoch
        val answer=rows.unit { joint =>
          refresh(joint)
          SearchUnitsViews.scoped(scope => work(archive,account,scope.reads(joint.view(pieces)),scope.reads(joint.view(heads))))
        }
        (answer,observed)
      }
    }
    Check(archive.indexing()==observed,"unavailable",AccessEpochs.indexingChanged)
    answer
  }

  def write[A](work: (AccountUnit,RetrievalUnit,RetrievalUnit) => A): A =
    writeJoined((_,account,pieces,heads) => work(account,pieces,heads))
  private[chronicle] def writeJoined[A](work: (MemoryArchive,AccountUnit,RetrievalUnit,RetrievalUnit) => A): A = archive.committed {
    // The account row undo and the archive undo enclose Rows.unit. The joint exit (which can refuse even if
    // work returned) is their last action; nothing can refuse after the retrieval root has switched.
    archive.accounts.joined[Joint,A](rows.unit)(refresh) { (account,joint) =>
      refresh(joint)
      SearchUnitsViews.scoped(scope => work(archive,account,scope.writes(joint.view(pieces)),scope.writes(joint.view(heads))))
    }
  }
}
