package ponygirls.retrieval.mongodb

import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoFailure, WriteUnit}
import ponygirls.retrieval.SourceAdmission

/** Admission facts are shared by both layouts and neither check nor bind the namespace. */
private[mongodb] object AdmissionWrites {
  def enabled(index: MongoRetrieval, unit: WriteUnit, account: String, present: Boolean): Unit = {
    SourceAdmission.checkKey(account)
    val key = Keys.source(index.ns, account)
    fact(index, unit, MongoRetrieval.AdmissionAccounts, Doc("_id" -> Doc.text(key)), key, present, 1L)
  }
  def membership(index: MongoRetrieval, unit: WriteUnit, account: String, group: String, present: Boolean): Unit = {
    SourceAdmission.checkKey(account)
    SourceAdmission.checkKey(group)
    val owner = Keys.source(index.ns, account)
    val encodedGroup = Keys.base64(group)
    val key = s"$owner/$encodedGroup"
    val edge = Doc("_id" -> Doc.text(key), "account" -> Doc.text(owner), "group" -> Doc.text(encodedGroup))
    fact(index, unit, MongoRetrieval.AdmissionEdges, edge, key, present, 2L)
  }
  private def fact(index: MongoRetrieval, unit: WriteUnit, collection: String, document: BsonDocument, key: String, present: Boolean, entries: Long): Unit = {
    val facts = unit.in(collection)
    val held = facts.get(key)
    if (held.nonEmpty != present) {
      UnitCounts.declare(unit, 1L, entries, (0L, 0L), if (present) Encoded.bytes(document).toLong else 0L, index.limits.unitBytes)
      if (present) facts.insert(document)
      else if (!facts.delete(key)) throw MongoFailure.stored(collection, "_id")
    }
  }
}
