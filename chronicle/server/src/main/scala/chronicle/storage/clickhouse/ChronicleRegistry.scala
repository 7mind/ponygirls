package chronicle.storage.clickhouse

import chronicle.{Check, IndexProfile}
import ponygirls.clickhouse.{Row, WriteView}
import scala.collection.mutable

/** Shared by start and register-only, each on its writer's snapshot. */
private[clickhouse] object ChronicleRegistry {
  type Key = (String, String)

  private def space(profile: IndexProfile): Key = SpaceRow.kind.name -> SpaceRow.kind.key(profile.embedding.id)
  private def index(profile: IndexProfile): Key = ProfileRow.kind.name -> ProfileRow.kind.key(profile.profile)

  def keys(profiles: List[IndexProfile]): Vector[Key] = {
    profiles.foreach(profile => Check(Keys.fits(profile.profile) && Keys.fits(profile.embedding.id), "config",
      "the name of an index profile or of an embedding space is too long for a key of this store"))
    (profiles.map(space) ++ profiles.map(index)).distinct.toVector
  }

  // Compare pending declarations too. Nothing is buffered unless the entire declaration agrees.
  def install(view: WriteView, profiles: List[IndexProfile], stored: Map[Key, Row]): Unit = {
    val pending = mutable.LinkedHashMap.empty[Key, Row]
    def register(key: Key, agrees: Row => Boolean, row: => Row, conflict: String): Unit =
      stored.get(key).orElse(pending.get(key)) match {
        case Some(found) => Check(agrees(found), "config", conflict)
        case None => pending(key) = row
      }
    profiles.foreach { profile =>
      register(space(profile), SpaceRow.same(_, profile), SpaceRow.row(profile), "immutable embedding space descriptor mismatch")
      register(index(profile), ProfileRow.same(_, profile), ProfileRow.row(profile), "immutable index profile descriptor mismatch")
    }
    // The engine charges the final distinct versions and header, including the actual escaped JSON lines.
    pending.valuesIterator.foreach(view.put)
  }
}
