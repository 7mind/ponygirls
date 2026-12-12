package chronicle.storage.mongodb

import chronicle.{DomainError, IndexProfile}
import io.circe.Json
import io.circe.parser.parse
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoFailure, Query, ReadUnit, Stored}
import scala.collection.mutable

/** A registered profile as the store keeps it: its name, the id of its embedding space, its policy and its
  * descriptor. A profile's ''annotation identity'' is its policy and its descriptor: registered profiles of one
  * annotation identity differ in the embedding space alone (`IndexCheckpoints.windowDecision`). */
private[mongodb] final case class StoredProfile(profile: String, space: String, policy: String, descriptor: Json)

/** The registry of the store: every profile and every embedding space that a start registered on it, of this
  * deployment or of another, a document each under its name. A start writes what the store does not know and nothing
  * ever removes one, so the registry grows with what deployments declare and never with the archive. A registered
  * profile or space is immutable. A descriptor is kept as its JSON text and compared as a JSON value. */
private[mongodb] object Registry {
  val profiles: Collection = Collection("ch_profiles", Vector.empty)
  val spaces: Collection = Collection("ch_spaces", Vector.empty)
  private val Descriptor = "descriptor"
  private def descriptor(collection: Collection, document: BsonDocument): Json =
    parse(Stored(collection.name, document).text(Descriptor)).getOrElse(throw MongoFailure.stored(collection.name, Descriptor))
  private def profile(document: BsonDocument): StoredProfile = {
    val stored = Stored(profiles.name, document)
    StoredProfile(stored.id, stored.text("space"), stored.text("policy"), descriptor(profiles, document))
  }
  private def document(profile: IndexProfile): BsonDocument = Doc("_id" -> Doc.text(profile.profile), "space" -> Doc.text(profile.embedding.id),
    "policy" -> Doc.text(profile.policy.toString), Descriptor -> Doc.text(profile.descriptor.noSpaces))
  private def space(profile: IndexProfile): BsonDocument = Doc("_id" -> Doc.text(profile.embedding.id), Descriptor -> Doc.text(profile.embedding.json.noSpaces))
  /** Every registered profile in the unit's state. */
  def all(unit: ReadUnit): Vector[StoredProfile] = profiles.in(unit).all(Query.all).map(profile)
  /** The registered profile of that name in the unit's state. */
  def get(unit: ReadUnit, name: String): Option[StoredProfile] = profiles.in(unit).get(name).map(profile)
  /** The same under the statement's own time bound (`within`; None: the store's bound of a statement). */
  def get(unit: ReadUnit, name: String, within: Option[scala.concurrent.duration.FiniteDuration]): Option[StoredProfile] =
    profiles.in(unit).first(within.fold(Query.id(name))(Query.id(name).within)).map(profile)
  /** Profiles identify one annotation policy regardless of their embedding space or width. */
  def identifies(one: StoredProfile, other: StoredProfile): Boolean = one.policy == other.policy && one.descriptor == other.descriptor

  /** A register-only writer. It admits the whole registry delta, without changing targets, jobs or epochs. */
  def register(storage: StorageUnits, declared: List[IndexProfile]): Unit = storage.writing { unit =>
    val planned = registering(unit, declared)
    storage.limits.unit.admit(planned.size, planned.iterator.map(_._1.entries.toLong).sum)
    planned.groupMap(_._1)(_._2).foreach((collection, documents) => collection.in(unit).insertAll(documents))
  }

  /** What registering `declared` writes, decided of the unit's state and before anything is written: the documents of
    * the profiles and of their spaces that the store does not hold, each with its collection. One that the store
    * holds, or that an earlier profile of `declared` brings, must be described the same: otherwise the registration
    * is refused, `config`. */
  def registering(unit: ReadUnit, declared: List[IndexProfile]): Vector[(Collection, BsonDocument)] = {
    val planned = mutable.LinkedHashMap.empty[(String, String), (Collection, BsonDocument)]
    def plan(collection: Collection, id: String, written: BsonDocument, mismatch: String)(same: BsonDocument => Boolean): Unit =
      planned.get(collection.name -> id).map(_._2).orElse(collection.in(unit).get(id)) match {
        case None => planned(collection.name -> id) = collection -> written
        case Some(held) => if (!same(held)) throw DomainError("config", mismatch)
      }
    declared.foreach { declaring =>
      plan(spaces, declaring.embedding.id, space(declaring), "immutable embedding space descriptor mismatch")(held => descriptor(spaces, held) == declaring.embedding.json)
      plan(profiles, declaring.profile, document(declaring), "immutable index profile descriptor mismatch") { held =>
        val stored = profile(held)
        stored.space == declaring.embedding.id && stored.policy == declaring.policy.toString && stored.descriptor == declaring.descriptor
      }
    }
    planned.values.toVector
  }
}
