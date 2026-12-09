package chronicle.storage.mongodb

import com.mongodb.client.model.Filters
import ponygirls.mongodb.{Doc, Index, Query, ReadUnit, Stored}
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*

private[mongodb] object Sharing {
  val members: Collection = Collection("ch_members", Vector(
    Index("user", Doc("user" -> Doc.int(1)), unique = false),
    Index("group", Doc("group" -> Doc.int(1)), unique = false)))

  def peers(unit: ReadUnit, reader: String, within: Option[FiniteDuration]): Vector[String] = {
    val rows = members.in(unit)
    val groups = rows.all(ContentRows.bounded(Query(Filters.eq("user", reader)), within)).map(doc => Stored(members.name, doc).text("group"))
    if (groups.isEmpty) Vector.empty
    else rows.all(ContentRows.bounded(Query(Filters.in("group", groups.asJava)), within)).map(doc => Stored(members.name, doc).text("user")).distinct
  }
}
