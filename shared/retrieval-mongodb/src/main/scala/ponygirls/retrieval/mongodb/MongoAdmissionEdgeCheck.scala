package ponygirls.retrieval.mongodb

import org.bson.{BsonDocument, BsonString}
import ponygirls.mongodb.{Doc, MongoFailure, Stored}
import ponygirls.retrieval.{AdmissionEdge, RetrievalChecks}

/** What an admission edge states, in one place for the inventory, Manifest serving and the Direct plan
  * ([[AdmissionWrites]] writes it): `account` is the namespace-qualified encoded account key (`<namespace>/<base64url>`),
  * `group` the encoded group, and `_id` their concatenation with `/`. An edge authorizes a read only where its
  * fields and its key say the same account and group, and where each is the canonical encoding of a key. */
private[mongodb] object MongoAdmissionEdgeCheck {
  import MongoRetrieval.AdmissionEdges

  private def malformed(field: String): Nothing = throw MongoFailure.stored(AdmissionEdges, field)

  /** The key and the byte size of an encoded part, which must be the canonical encoding of a bounded, non-empty key. */
  def decode(collection: String, encoded: String): (String, Int) = {
    val key = try Keys.text(encoded) catch { case _: IllegalArgumentException => throw MongoFailure.stored(collection, "_id") }
    val bytes = Encoded.utf8(key)
    if (bytes == 0 || bytes > RetrievalChecks.MaxSourceIdBytes || Keys.base64(key) != encoded)
      throw MongoFailure.stored(collection, "_id")
    (key, bytes)
  }

  /** The inventory's row: the stored fields are strings, name the canonical account of `ns` and a canonical group,
    * and the key is exactly their delimited concatenation. The size is that of the decoded account and group. */
  def edge(ns: String, row: Stored): (AdmissionEdge, Int) = {
    val (id, account, group) = (row.id, row.text("account"), row.text("group"))
    val prefix = ns + "/"
    if (!account.startsWith(prefix)) malformed("account")
    val (accountKey, accountBytes) = try decode(AdmissionEdges, account.substring(prefix.length)) catch { case _: MongoFailure => malformed("account") }
    val (groupKey, groupBytes) = try decode(AdmissionEdges, group) catch { case _: MongoFailure => malformed("group") }
    if (id != account + "/" + group) malformed("_id")
    (AdmissionEdge(accountKey, groupKey), accountBytes + groupBytes)
  }

  /** What a serving read asks of a stored edge: its `group` (as the read would use it) and whether its `account` is
    * exactly `account`, decided by the server, so that the account's bytes do not travel. */
  def bound(account: String): BsonDocument =
    Doc("group" -> Doc.int(1), "bound" -> Doc("$eq" -> Doc.array(Vector(Doc.text("$account"), Doc("$literal" -> Doc.text(account))))))

  /** The group of an owner's edge that a read examines: it must be able to name a group, that is text that is the
    * canonical encoding of a bounded key. Any other `group` is malformed contributing evidence: the read cannot know
    * that the edge is unrelated, so it ends `stored-row`. */
  def group(row: BsonDocument): String = {
    val named = Stored(AdmissionEdges, row).text("group")
    try decode(AdmissionEdges, named) catch { case _: MongoFailure => malformed("group") }
    named
  }

  /** The owner's edge that is about to contribute to a grant: `account` is the owner's key and the key is exactly
    * `<account>/<group>`. */
  def contributing(row: BsonDocument, account: String, group: String): Unit = {
    val stored = Stored(AdmissionEdges, row)
    if (!stored.flag("bound")) malformed("account")
    if (stored.id != account + "/" + group) malformed("_id")
  }

  /** The reader's edge matched by the owner's group: its key is the reader's and the group's, and its `account`
    * and `group` fields say the same. */
  def matched(row: BsonDocument, group: String): Unit = {
    val stored = Stored(AdmissionEdges, row)
    if (!stored.flag("bound")) malformed("account")
    if (stored.text("group") != group) malformed("group")
  }

  /** The shape of the encoded group that the server can check: url-safe base64 without padding whose last symbol
    * carries no bits beyond the bytes. Its decoding as UTF-8 text is checked where rows are read by the client. */
  val CanonicalGroup = "^(?:[A-Za-z0-9_-]{4})*(?:[A-Za-z0-9_-][AQgw]|[A-Za-z0-9_-]{2}[AEIMQUYcgkosw048])?\\z"
  val MaxEncodedGroup: Int = Keys.base64("x" * RetrievalChecks.MaxSourceIdBytes).length
}
