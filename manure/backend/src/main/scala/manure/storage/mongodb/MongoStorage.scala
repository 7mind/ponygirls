package manure.storage.mongodb

import cats.effect.IO
import java.time.Clock
import manure.{Config,Metadata,RootBindingStore,SearchProjection,SearchStore}
import manure.storage.RootLease
import ponygirls.mongodb.MongoStore

/** All serving ports over one MongoDB database and one started root lease. */
final class MongoStorage(store: MongoStore,root: RootLease,config: Config,clock: Clock):
  private val fence = new RootFence
  private val units = new MongoUnits(store,root,fence,clock)
  private val projection = new SearchProjection(config)
  private val searching = new MongoSearch(store,root,units,config.indexingPolicy,projection)
  val metadata: Metadata = new MongoMetadata(units,searching.on,projection)
  val search: SearchStore = searching
  val binding: RootBindingStore = new MongoRootBinding(store,root,fence,() => MetadataDocuments.prepare(store),searching.initialize)
  /** Serving should end when a writing unit discovers that its root binding or migration receipt changed. */
  def fenced: IO[Unit] = fence.refused

object MongoStorage:
  val Namespace = "manure"
  /** Finish deletes one document per receipt in the same unit that writes the artifact, its index projection and
    * its pinned snapshot. Leave room for those writes and the retrieval adapter's admission reserve. */
  private val FinishDocumentReserve = 4096
  val MaxUploadReceipts: Long = MongoStore.UnitDocuments.toLong - FinishDocumentReserve
