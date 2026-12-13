package chronicle.storage.mongodb

import chronicle.Wire
import chronicle.api.Result
import com.mongodb.client.model.Filters
import java.util.UUID
import ponygirls.mongodb.{Doc, Index, ReadUnit, Stored, WriteUnit}

private[mongodb] final case class StoredMutationReceipt(digest: String, result: Result, token: Option[UUID])

private[mongodb] object MutationReceipts {
  val collection = Collection("ch_mutations", Vector(Index("owner", Doc("owner" -> Doc.int(1)), unique = false)))
  def key(owner: String, request: UUID): String = Keys.of(Keys.text(owner), Keys.id(request))
  def count(view: ReadUnit, owner: String): Long = collection.in(view).count(Filters.eq("owner", owner), None)
  def get(view: ReadUnit, owner: String, request: UUID): Option[StoredMutationReceipt] = collection.in(view).get(key(owner, request)).map { doc =>
    val stored = Stored(collection.name, doc)
    StoredMutationReceipt(stored.text("digest"), PublicationRows.value(collection, Result.codecJson, stored.text("result")),
      stored.textOption("token").map(StoredKeys.id(collection, "token", _)))
  }
  def document(owner: String, request: UUID, receipt: StoredMutationReceipt): org.bson.BsonDocument = Doc(
    "_id" -> Doc.text(key(owner, request)), "owner" -> Doc.text(owner), "digest" -> Doc.text(receipt.digest),
    "result" -> Doc.text(Wire.encode(Result.codecJson, receipt.result).noSpaces), "token" -> Doc.optional(receipt.token)(id => Doc.text(id.toString)))
  def insert(view: WriteUnit, owner: String, request: UUID, receipt: StoredMutationReceipt): Unit =
    collection.in(view).insert(document(owner, request, receipt))
}
