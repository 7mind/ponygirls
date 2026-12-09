package chronicle.storage.mongodb

import ponygirls.mongodb.{MongoFailure, Query, ReadUnit, Stored}
import ponygirls.retrieval.mongodb.PreferenceDocuments
import scala.concurrent.duration.FiniteDuration

/** The shared preference-document format, queried under the same statement bound as the archive read. */
private[mongodb] object IndexingDocuments {
  def read(unit: ReadUnit, documents: PreferenceDocuments, owner: String, within: Option[FiniteDuration]): Indexing = {
    val query = ContentRows.bounded(Query.id(documents.prefix + documents.key(owner)), within)
    unit.in(documents.collection).first(query).fold(Indexing(documents.defaultEnabled, 0L)) { document =>
      val row = Stored(documents.collection, document)
      def choice(field: String): Option[Boolean] = Option(document.get(field)) match {
        case Some(value) if value.isNull => None
        case Some(value) if value.isBoolean => Some(value.asBoolean().getValue)
        case _ => throw MongoFailure.stored(documents.collection, field)
      }
      val epoch = row.long("epoch")
      if (epoch < 0L) throw MongoFailure.stored(documents.collection, "epoch")
      val selected = choice("choice")
      Indexing(choice("override").orElse(selected).getOrElse(documents.defaultEnabled), epoch)
    }
  }
}
