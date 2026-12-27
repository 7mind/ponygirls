package chronicle.storage.mongodb

import chronicle.{Check, DomainError}
import com.mongodb.MongoClientSettings
import org.bson.{BsonDocument, BsonInt32}
import ponygirls.auth.mongodb.MongoAccountTransferData
import ponygirls.mongodb.{Direct, Doc, Index, MongoInventory, ReadUnit, Reads, WriteUnit, Writes}
import scala.jdk.CollectionConverters.*

/** A collection of the store as its concern declares it: its name, and its indexes beside the one of `_id`. Every
  * collection of Chronicle's begins with `ch_`. A unit reaches a collection through its declaration ([[in]]), so that
  * no document is kept in a collection that a start does not make, and every read by something else than `_id` goes
  * through an index declared here. */
private[mongodb] final case class Collection(name: String, indexes: Vector[Index]) {
  def in(unit: ReadUnit): Reads = unit.in(name)
  def in(unit: WriteUnit): Writes = unit.in(name)
  /** The index entries of one document of the collection where none of its indexes is over an array: its `_id` and
    * one for each index ([[UnitBounds]]). */
  def entries: Int = 1 + indexes.size
}

/** The one catalogue of the store's collections: those of the start and the epochs, and each concern's as its file
  * declares them. A start makes them all, with their indexes, by statements that leave what exists as it is: an index
  * that exists under its name with other keys is refused by the server, never replaced, and no upgrade of a layout is
  * built ([[Layout]]). */
private[mongodb] object Catalogue {
  val all: Vector[Collection] = LifecyclePorts.collections ++ ContentPorts.collections ++ FindPorts.collections ++ JobPorts.collections ++
    PublicationPorts.collections ++ SearchPorts.collections ++ ActivityPorts.collections ++ UploadRows.collections ++ Vector(MongoAccountUnits.exclusion, MutationReceipts.collection, PurgedSources.queue, Rebuilds.requests, Rebuilds.members, PartRetiring.cursorRows) ++ Sharing.collections
  require(all.map(_.name).distinct.size == all.size, "two concerns declare a collection of one name")
  /** Makes the collections and the indexes that are missing. Several statements, not atomic: what a failed call made
    * stays, and the next call uses it. */
  def ensure(direct: Direct): Unit = all.foreach(collection => direct.ensure(collection.name, collection.indexes))

  /** Dark joined startup owns the preparation journal, its notice queue and the two held journals; bare startup
    * creates none of them, and neither does a command or a strict reopen. */
  def ensureJoined(direct: Direct): Unit = Vector(MongoPiecesJournalDocs.collection, MongoPiecesSweepNotices.collection,
    MongoHeldPiecesJournal.collection, MongoHeldRestoreJournal.collection).foreach(c => direct.ensure(c.name, c.indexes))

  def ensureExternal(direct: Direct): Unit =
    MongoExternalFileRows.collections.foreach(c => direct.ensure(c.name, c.indexes))

  def requireExternal(observed: MongoInventory.Database): Unit = {
    val existing = observed.objects.filter(obj => obj.kind == "collection" && obj.uuid.nonEmpty && !obj.options.containsKey("collation"))
    val names = existing.map(_.name).toSet
    Check(MongoExternalFileRows.collections.forall(c => names(c.name)), "migration-required", "MongoDB file extent catalogue is incomplete")
  }

  /** The account library's collection of the identities of provider sign-in, whose name the library keeps to itself. */
  val Identities = "ponygirls_account_identities"
  /** The collections that the account library added to the bare catalogue of layout 1 after archives had been laid
    * out under it, each with its indexes: the identities of provider sign-in. An archive that an earlier release laid
    * out lacks them and holds nothing that would be in them; a bare start makes them with the account collections, and
    * a joined start, which runs no bare start on an archive that is laid out, makes them itself ([[ensureAdded]]). */
  private val added: Map[String, Vector[Index]] = MongoAccountTransferData.catalogue.filter((name, _) => name == Identities)
  require(added.nonEmpty, "the account catalogue does not name the collection of the identities")
  /** Makes the added collections that are missing. For a start of an archive that is laid out, before its strict check. */
  def ensureAdded(direct: Direct): Unit = added.foreach((name, indexes) => direct.ensure(name, indexes))

  /** Compare physical facts without ensuring anything. A layout row alone is not a complete bare catalogue. */
  def requireBare(observed: MongoInventory.Database): Unit = requireBare(observed, Set.empty)
  /** [[requireBare]] for an observation that makes nothing and that a joined start may follow: an added collection
    * that is absent is not asked for, since that start makes it; one that exists is judged as every other. */
  def requireLaid(observed: MongoInventory.Database): Unit = requireBare(observed, added.keySet.filterNot(name => observed.objects.exists(_.name == name)))
  private def requireBare(observed: MongoInventory.Database, absent: Set[String]): Unit = {
    def keys(document: BsonDocument) = document.entrySet().asScala.toVector
    val codecs = MongoClientSettings.getDefaultCodecRegistry
    val bare = all.map(c => c.name -> c.indexes).toMap ++ MongoAccountTransferData.catalogue -- absent
    val objects = observed.objects.iterator.map(obj => obj.name -> obj).toMap
    val idKeys = Doc("_id" -> Doc.int(1))
    def matches(listed: BsonDocument, name: String, key: BsonDocument, unique: Boolean): Boolean = {
      val expected = Doc("name" -> Doc.text(name), "key" -> key)
      if (unique) expected.append("unique", Doc.flag(true))
      // Ignore only the server-added version. BSON document equality does not check compound key order.
      val options = listed.clone()
      options.remove("v")
      options == expected && keys(options.getDocument("key")) == keys(key)
    }
    val complete = observed.generation.exists(n => n > 0L && observed.exactHead(n)) && bare.forall { (name, declared) =>
      objects.get(name).exists { obj =>
        val indexes = obj.indexes.iterator.map(index => index.getString("name").getValue -> index).toMap
        obj.kind == "collection" && obj.uuid.nonEmpty && !obj.options.containsKey("collation") &&
          // MongoDB does not list a unique option for the implicit _id index.
          indexes.get("_id_").exists(matches(_, "_id_", idKeys, false)) && declared.forall { index =>
            indexes.get(index.name).exists(matches(_, index.name, index.keys.toBsonDocument(classOf[BsonDocument], codecs), index.unique))
          }
      }
    }
    Check(complete, MongoSearchStartup.BareLayoutRequired, MongoSearchStartup.StartBareFirst)
  }
}

/** The layout of the store: one document that holds the number of the release's layout, written by the start that
  * lays the store out. A release reads and writes one layout: a store of another number is refused where it is
  * started, `migration-required`, and nothing of it is made, read or written. The number is raised by a change of
  * what a stored document holds, of a collection's name or of an index, once a release has written a store that is
  * kept. None has: the storage is being built, and a concern adds its collections under this number. */
private[mongodb] object Layout {
  val Number = 1
  val collection: Collection = Collection("ch_layout", Vector.empty)
  private val Id = "chronicle"
  private val Field = "number"
  /** What the layout's document says of the store, as a text: the digits of its number, or what the document holds
    * in the number's place, which is a layout this code does not know. None on a store that no start laid out. */
  def held(unit: ReadUnit): Option[String] = collection.in(unit).get(Id).map { document =>
    document.get(Field) match {
      case number: BsonInt32 => number.getValue.toString
      case null => "without a number"
      case other => other.toString
    }
  }
  /** Refuses the store of another layout than this release's. */
  def admit(held: String): Unit = if (held != Number.toString) throw DomainError("migration-required",
    s"this MongoDB store is of layout $held, and this release reads and writes layout $Number: start the release that wrote it")
  /** Refuses, `migration-required`, a store that no start of this release laid out: what a unit asks first that is
    * no start and works only on a store of this release's layout. */
  def require(unit: ReadUnit): Unit = if (!held(unit).contains(Number.toString)) throw DomainError("migration-required",
    "this MongoDB store is not laid out for this release; start this release first")
  /** The layout's document of a store that the unit lays out. */
  def write(unit: WriteUnit): Unit = collection.in(unit).insert(Doc("_id" -> Doc.text(Id), Field -> Doc.int(Number)))
}
