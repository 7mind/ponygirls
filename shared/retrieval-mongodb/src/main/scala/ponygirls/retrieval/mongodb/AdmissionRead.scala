package ponygirls.retrieval.mongodb

import ponygirls.mongodb.{Doc, MongoFailure, Query, ReadUnit, Stored}
import ponygirls.retrieval.{AdmissionEdge, AdmissionPage, RetrievalChecks, SourceAdmission}
import scala.util.boundary

/** Admission facts do not check or bind either retrieval layout. */
private[mongodb] object AdmissionRead {
  import MongoRetrieval.{AdmissionAccounts, AdmissionEdges}

  def accounts(unit: ReadUnit, ns: String, after: Option[String], limit: Int): AdmissionPage[String] = {
    AdmissionPage.checkLimit(limit)
    val cursor = after.map { account =>
      SourceAdmission.checkKey(account)
      Keys.source(ns, account)
    }
    page(unit, AdmissionAccounts, ns, cursor, limit) { encoded => decode(AdmissionAccounts, encoded) }
  }

  def memberships(unit: ReadUnit, ns: String, after: Option[AdmissionEdge], limit: Int): AdmissionPage[AdmissionEdge] = {
    AdmissionPage.checkLimit(limit)
    val cursor = after.map { edge =>
      SourceAdmission.checkKey(edge.account)
      SourceAdmission.checkKey(edge.group)
      s"${Keys.source(ns, edge.account)}/${Keys.base64(edge.group)}"
    }
    page(unit, AdmissionEdges, ns, cursor, limit) { encoded =>
      val slash = encoded.indexOf('/')
      if (slash < 0) throw MongoFailure.stored(AdmissionEdges, "_id")
      val (account, accountBytes) = decode(AdmissionEdges, encoded.substring(0, slash))
      val (group, groupBytes) = decode(AdmissionEdges, encoded.substring(slash + 1))
      (AdmissionEdge(account, group), accountBytes + groupBytes)
    }
  }

  private def decode(collection: String, encoded: String): (String, Int) = {
    val key = try Keys.text(encoded) catch { case _: IllegalArgumentException => throw MongoFailure.stored(collection, "_id") }
    val bytes = Encoded.utf8(key)
    if (bytes == 0 || bytes > RetrievalChecks.MaxSourceIdBytes || Keys.base64(key) != encoded)
      throw MongoFailure.stored(collection, "_id")
    (key, bytes)
  }

  private def page[A](unit: ReadUnit, collection: String, ns: String, after: Option[String], limit: Int)(decode: String => (A, Int)): AdmissionPage[A] = boundary {
    val prefix = s"$ns/"
    // The '/' makes the namespace exact. Every suffix starts with a Base64url byte below '~' in simple collation.
    val lower = if (after.isDefined) "$gt" else "$gte"
    val idOnly = Doc("_id" -> Doc.int(1))
    val query = Query(Doc("_id" -> Doc(lower -> Doc.text(after.getOrElse(prefix)), "$lt" -> Doc.text(prefix + "~"))))
      .sorted(idOnly).projected(idOnly).hinted(idOnly).limited(limit + 1).within(unit.statementLimit)
    val rows = Vector.newBuilder[A]
    var count = 0
    var bytes = 0
    def continued(): AdmissionPage[A] = {
      val found = rows.result()
      AdmissionPage(found, Some(found.last))
    }
    unit.in(collection).foreach(query) { document =>
      if (count == limit) boundary.break(continued())
      val (row, size) = decode(Stored(collection, document).id.substring(prefix.length))
      // A single valid fact always fits. Seeing the first excluded fact proves there is a continuation.
      if (bytes + size > AdmissionPage.MaxKeyBytesPerPage) boundary.break(continued())
      rows += row
      count += 1
      bytes += size
    }
    AdmissionPage(rows.result(), None)
  }
}
