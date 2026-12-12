package chronicle.storage.mongodb

import chronicle.storage.transfer.*
import com.mongodb.MongoClientSettings
import org.bson.BsonDocument
import ponygirls.auth.mongodb.{MongoAccounts, MongoAccountTransferData}
import ponygirls.mongodb.{Index, MongoEndpoint, MongoFailure, MongoInventory, MongoStore}
import ponygirls.retrieval.mongodb.MongoRetrieval
import scala.jdk.CollectionConverters.*

private[mongodb] final class MongoTransferInventory(store: MongoStore, endpoint: MongoEndpoint) {
  import MongoTransferInventory.*

  def inspect(): MongoInventory.Database = try MongoInventory.read(endpoint, store.limits) catch {
    case error: MongoFailure if error.server.contains(NamespaceNotFound) => throw TransferFailure(Refusal.TargetChanged)
  }

  def identity(observed: MongoInventory.Database): TargetId = {
    val id = observed.runtime.flatMap(_.uuid).getOrElse(throw TransferFailure(Refusal.TargetOccupied))
    TargetId(id, endpoint.database, Backend.MongoDB)
  }

  def empty(observed: MongoInventory.Database): RuntimeInventory = {
    val target = identity(observed)
    val current = NativeHead(target, observed.generation.getOrElse(-1L), Vector.empty)
    val pristine = NativeHead(target, 0L, Vector.empty)
    val names = observed.objects.map { obj =>
      if (observed.runtime.contains(obj) && observed.pristine && layout(obj, Vector.empty)) RuntimeObject.RequiredHead(obj.name, 1L)
      else if (CatalogueIndexes.get(obj.name).exists(layout(obj, _))) RuntimeObject.AllowedSchema(obj.name, if (obj.hasDocuments) 1L else 0L)
      else RuntimeObject.Foreign(obj.name, if (obj.hasDocuments) 1L else 0L)
    }
    RuntimeInventory(current, pristine, names)
  }

  /** A reservation fences runtime writes, not another principal's catalogue commands. Detect incompatible DDL
    * whenever returning a reservation and just before verification. Only import-owned data may be present. */
  def requireReserved(observed: MongoInventory.Database, target: TargetId, generation: Long): Unit = {
    if (identity(observed) != target || !observed.generation.contains(generation)) throw TransferFailure(Refusal.TargetChanged)
    if (!observed.exactHead(generation) || !observed.runtime.exists(layout(_, Vector.empty)) || !observed.objects.forall { obj =>
      observed.runtime.contains(obj) || (CatalogueIndexes.get(obj.name).exists(layout(obj, _)) && (!obj.hasDocuments || ImportData(obj.name)))
    }) throw TransferFailure(Refusal.TargetOccupied)
  }

  def prepareReserved(): Unit = {
    ImportCollections.foreach(c => store.direct.ensure(c.name, c.indexes))
    MongoAccounts.prepareCollections(store)
    MongoTransferAuthority.collections.foreach(c => store.direct.ensure(c.name, c.indexes))
  }
}

private[mongodb] object MongoTransferInventory {
  private val ImportCollections = Vector(MongoTransferJournal.control, MongoTransferJournal.journal, MongoTransferAuthority.stage)
  private val accountIndexes = MongoAccountTransferData.catalogue
  private lazy val CatalogueIndexes = Catalogue.all.map(c => c.name -> c.indexes).toMap ++
    MongoRetrieval.Collections.map((name, indexes) => name -> indexes.toVector) ++ accountIndexes ++ ImportCollections.map(c => c.name -> c.indexes)
  private lazy val ImportData = (ImportCollections ++ MongoTransferAuthority.collections).map(_.name).toSet ++ accountIndexes.keySet
  private val BareIndexFields = Set("v", "key", "name", "unique")
  private val IdKeys = new BsonDocument("_id", new org.bson.BsonInt32(1))
  private val idIndex = "_id_"
  private val NamespaceNotFound = 26

  private def layout(obj: MongoInventory.Object, indexes: Vector[Index]): Boolean = {
    val declared = indexes.map { index =>
      index.name -> (index.keys.toBsonDocument(classOf[BsonDocument], MongoClientSettings.getDefaultCodecRegistry), index.unique)
    }.toMap
    val names = obj.indexes.map(_.getString("name").getValue)
    // `ensure` creates the collection and its secondary indexes in separate commands. An exact subset of
    // declared secondary indexes is permitted when empty; an installed index must match all declared options.
    obj.kind == "collection" && obj.options.isEmpty && names.distinct.size == names.size && names.contains(idIndex) &&
      (!obj.hasDocuments || declared.keySet.subsetOf(names.toSet)) && obj.indexes.forall { spec =>
        val name = spec.getString("name").getValue
        val key = spec.getDocument("key")
        val unique = spec.getBoolean("unique", org.bson.BsonBoolean.FALSE).getValue
        spec.keySet.asScala.forall(BareIndexFields) && (if (name == idIndex) key == IdKeys
          else declared.get(name).exists { (wanted, mustBeUnique) => key.entrySet.asScala.toVector == wanted.entrySet.asScala.toVector && unique == mustBeUnique })
      }
  }
}
