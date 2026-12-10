package manure.storage.mongodb

import cats.effect.IO
import java.time.Clock
import manure.{Config,Metadata,RootBindingStore,SearchProjection,SearchStore}
import manure.storage.RootLease
import ponygirls.mongodb.{MongoLimits,MongoStore}

/** All serving ports over one MongoDB database and one started root lease. */
final class MongoStorage private[mongodb] (store: MongoStore,root: RootLease,config: Config,clock: Clock,finishDocumentReserve: Int):
  def this(store: MongoStore,root: RootLease,config: Config,clock: Clock) =
    this(store,root,config,clock,MongoStorage.FinishDocumentReserve)
  private val fence = new RootFence
  private val units = new MongoUnits(store,root,fence,clock)
  private val projection = new SearchProjection(config)
  private val searching = new MongoSearch(store,root,units,config.indexingPolicy,projection)
  private val storeReceiptCapacity = MongoStorage.uploadReceiptCapacity(store.limits,finishDocumentReserve)
  private val receiptCapacity = if config.files == ponygirls.storage.Files.InStore then
    storeReceiptCapacity.min(MongoPayloads.receiptCapacity(config.limits))
  else storeReceiptCapacity
  val metadata: Metadata = new MongoMetadata(units,searching.on,projection,receiptCapacity,store.limits)
  val search: SearchStore = searching
  val binding: RootBindingStore = new MongoRootBinding(store,root,fence,config.files == ponygirls.storage.Files.InStore,searching.initialize)
  /** Serving should end when a writing unit discovers that its root binding or migration receipt changed. */
  def fenced: IO[Unit] = fence.refused

object MongoStorage:
  val Namespace = "manure"
  /** Finish deletes one document per receipt in the same unit that writes the artifact, its index projection and
    * its pinned snapshot. Leave room for those writes and the retrieval adapter's admission reserve. */
  private[mongodb] val FinishDocumentReserve = 4096
  private def uploadReceiptCapacity(limits: MongoLimits,reserve: Int): Long =
    val entries = MetadataDocuments.Receipts.entries
    math.max(0L,math.min(limits.unitDocuments.toLong,limits.unitIndexEntries / entries) - reserve)
  val uploadReceiptCapacity: Long = uploadReceiptCapacity(MongoLimits.production,FinishDocumentReserve)
