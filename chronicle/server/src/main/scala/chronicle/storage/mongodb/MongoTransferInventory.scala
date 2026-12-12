package chronicle.storage.mongodb

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.Digest
import com.mongodb.MongoClientSettings
import org.bson.{BsonDocument, RawBsonDocument}
import org.bson.codecs.BsonDocumentCodec
import ponygirls.auth.mongodb.{MongoAccounts, MongoAccountTransferData}
import ponygirls.mongodb.{Doc, Index, MongoEndpoint, MongoFailure, MongoInventory, MongoStore, Query, ReadUnit}
import ponygirls.retrieval.mongodb.MongoRetrieval
import scala.jdk.CollectionConverters.*

private[mongodb] final class MongoTransferInventory(store: MongoStore, endpoint: MongoEndpoint, products: Vector[Collection] = Vector.empty) {
  import MongoTransferInventory.*

  private val indexes = CatalogueIndexes ++ products.map(c => c.name -> c.indexes)
  private val data = ImportData ++ products.map(_.name)
  private val owned = OwnedNames ++ products.map(_.name)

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
      else if (indexes.get(obj.name).exists(layout(obj, _))) RuntimeObject.AllowedSchema(obj.name, if (obj.hasDocuments) 1L else 0L)
      else RuntimeObject.Foreign(obj.name, if (obj.hasDocuments) 1L else 0L)
    }
    RuntimeInventory(current, pristine, names)
  }

  /** A reservation fences runtime writes, not another principal's catalogue commands. Detect incompatible DDL
    * whenever returning a reservation and just before verification. Only import-owned data may be present. */
  def requireReserved(observed: MongoInventory.Database, target: TargetId, generation: Long, initial: Boolean = false,
    afterRetirement: Boolean = false): Unit = {
    if (!observed.runtime.flatMap(_.uuid).contains(target.instance) || !observed.generation.contains(generation))
      throw TransferFailure(Refusal.TargetChanged)
    val allowedData = if (initial) ReservationData else data
    if (!observed.exactHead(generation) || !observed.runtime.exists(layout(_, Vector.empty)) || !observed.objects.forall { obj =>
      observed.runtime.contains(obj) || (indexes.get(obj.name).exists(layout(obj, _)) && (!obj.hasDocuments || allowedData(obj.name))) ||
        (afterRetirement && !owned(obj.name) && !obj.hasDocuments)
    }) throw TransferFailure(Refusal.TargetOccupied)
  }

  /** Pins only the collections this importer owns or reads, not unrelated namespaces. Native BSON preserves
    * compound index key order; the outer list and the indexes are ordered by name. */
  def catalogue(observed: MongoInventory.Database): Digest = {
    val objects = observed.objects.map(obj => obj.name -> obj).toMap
    val names = owned ++ observed.runtime.map(_.name)
    if (observed.runtime.isEmpty) throw TransferFailure(Refusal.TargetChanged)
    val shapes = names.toVector.sorted.map { name =>
      val obj = objects.getOrElse(name, throw TransferFailure(Refusal.TargetChanged))
      val declared = indexes.getOrElse(name, Vector.empty)
      if (!layout(obj, declared) || obj.indexes.size != declared.size + 1) throw TransferFailure(Refusal.TargetChanged)
      val id = obj.uuid.getOrElse(throw TransferFailure(Refusal.TargetChanged))
      Doc("name" -> Doc.text(name), "uuid" -> Doc.text(id.toString), "options" -> obj.options,
        "indexes" -> Doc.array(obj.indexes.sortBy(_.getString("name").getValue)))
    }
    val bson = new RawBsonDocument(Doc("catalogue" -> Doc.array(shapes)), new BsonDocumentCodec()).getByteBuffer.asNIO()
    val bytes = new Array[Byte](bson.remaining())
    bson.get(bytes)
    Digest.hash(bytes.toVector)
  }

  def prepareReserved(): Unit = {
    ImportCollections.foreach(c => store.direct.ensure(c.name, c.indexes))
    MongoAccounts.prepareCollections(store)
    (AuthorityCollections ++ products).distinct.foreach(c => store.direct.ensure(c.name, c.indexes))
  }
}

private[mongodb] object MongoTransferInventory {
  private val ImportCollections = Vector(MongoTransferJournal.control, MongoTransferJournal.anchor, MongoTransferJournal.journal, MongoTransferAuthority.stage)
  private val AuthorityCollections = MongoTransferAuthority.collections ++ Vector(Layout.collection, Sharing.deletedGroups)
  private val accountIndexes = MongoAccountTransferData.catalogue
  private lazy val CatalogueIndexes = Catalogue.all.map(c => c.name -> c.indexes).toMap ++
    MongoRetrieval.Collections.map((name, indexes) => name -> indexes.toVector) ++ accountIndexes ++ ImportCollections.map(c => c.name -> c.indexes)
  private val ReservationData = Set(MongoTransferJournal.control.name, MongoTransferJournal.anchor.name)
  private lazy val ImportData = (ImportCollections ++ MongoTransferAuthority.collections).map(_.name).toSet ++ accountIndexes.keySet
  private lazy val OwnedNames = ImportData ++ AuthorityCollections.map(_.name)
  def unlaidData(unit: ReadUnit): Boolean = (ImportData -- ReservationData).toVector.sorted.exists { name =>
    unit.in(name).first(Query.all.projected(ContentRows.only("_id"))).nonEmpty
  }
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
