package chronicle

import java.time.Clock
import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.{Ranked,RankRequest,RankRestriction,RetrievalReads}
import chronicle.storage.memory.{ManifestArchiveJoined,MemoryStorage}
import ManifestArchiveInterfaces.{Joined,QualifyingIds}

/** Joins the live store to the Archive consumers without binding either to the selector. */
private[chronicle] object ManifestArchiveRanks {
  def postgres(archive: PostgresArchive,indexing: IndexingPolicy,settings: SearchDoor.SharedIndex,clock: Clock): Joined =
    new PostgresManifestArchiveRead(archive,indexing,settings,clock,rank)

  def memory(storage: MemoryStorage,settings: SearchDoor.SharedIndex,clock: Clock): Joined = {
    Check(settings.scan==SearchDoor.Scan.Exact,"config","the in-memory Archive index ranks exactly")
    new ManifestArchiveJoined(storage.searchUnits,clock,() => System.nanoTime(),rank,settings.within)
  }

  def rank(reads: RetrievalReads,request: RankRequest,ids: Option[QualifyingIds],vector: List[Double]): Ranked =
    reads.rank(request.copy(restriction=ids.map(RankRestriction.of)),Some(vector))
}
