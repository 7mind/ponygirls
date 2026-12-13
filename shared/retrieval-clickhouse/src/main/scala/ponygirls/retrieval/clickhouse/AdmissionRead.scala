package ponygirls.retrieval.clickhouse

import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.clickhouse.{KeyRange, Parameter, ReadView, SnapshotQuery, SnapshotTable}
import ponygirls.retrieval.*

private[clickhouse] object AdmissionRead {
  private val MaxEncodedKeyBytes = (RetrievalChecks.MaxSourceIdBytes * 4 + 2) / 3
  // JSONEachRow's field names, quotes, empty fields, zeroes, timestamp, and newline.
  private val RangeFramingBytes = 128L
  private val CompactFramingBytes = """{"a":"","g":"","n":2}""".length + 1L // JSONEachRow newline

  def accounts(view: ReadView, prefix: String, after: Option[String], limit: Int): AdmissionPage[String] = {
    AdmissionPage.checkLimit(limit)
    val beyond = after.map { account => SourceAdmission.checkKey(account); prefix + Names.base64(account) }
    page(view, Names.AdmissionEnabled, prefix, beyond, limit, components = 1) { (account, _) =>
      val raw = Names.text(account)
      (raw, bytes(raw))
    }
  }

  def memberships(view: ReadView, prefix: String, after: Option[AdmissionEdge], limit: Int): AdmissionPage[AdmissionEdge] = {
    AdmissionPage.checkLimit(limit)
    val beyond = after.map { edge =>
      SourceAdmission.checkKey(edge.account)
      SourceAdmission.checkKey(edge.group)
      prefix + Names.base64(edge.account) + "/" + Names.base64(edge.group)
    }
    page(view, Names.AdmissionMembership, prefix, beyond, limit, components = 2) { (account, group) =>
      val (a, g) = (Names.text(account), Names.text(group))
      (AdmissionEdge(a, g), bytes(a) + bytes(g))
    }
  }

  private def bytes(key: String): Int = key.getBytes(UTF_8).length

  private def page[A](view: ReadView, kind: String, prefix: String, beyond: Option[String], limit: Int,
    components: Int)(decode: (String, String) => (A, Int)): AdmissionPage[A] = {
    // Each encoded component appears twice, in key and in s1/s2. Only the namespace and edge separators
    // can need JSON escaping. Unlike getAll (ReadLimits), range has no aggregate-row envelope.
    val rowBytes = RangeFramingBytes + prefix.length + components * (2L * MaxEncodedKeyBytes + 2)
    val candidates = (view.maxAnswerBytes / rowBytes).min(limit + 1L).toInt
    if (candidates < 2) compact(view, kind, prefix, beyond)(decode)
    else {
      val found = view.range(KeyRange(kind, prefix, beyond, candidates, reverse = false))
      // Reserve a lookahead when the transport, rather than the port's row limit, caps the range.
      AdmissionPage.bounded(found.iterator.map(row => decode(row.columns.s1, row.columns.s2)), limit.min(candidates - 1))
    }
  }

  /** A nonproduction answer budget may not fit two maximum-width range rows. In that case send only the first
    * fact and a continuation bit, without serializing an unanswerable key or the lookahead row. */
  private def compact[A](view: ReadView, kind: String, prefix: String, beyond: Option[String])(
    decode: (String, String) => (A, Int)): AdmissionPage[A] = {
    val seek = beyond.fold("")(_ => "WHERE key > {beyond:String}")
    val fits = "length(s1) + length(s2) <= {bytes:Int64}"
    // The count is at most two. UInt8 keeps the one-digit JSON number regardless of the profile's 64-bit quoting.
    val sql = s"""SELECT if($fits, s1, '') AS a, if($fits, s2, '') AS g, toUInt8(count() OVER ()) AS n
      |FROM (SELECT key, s1, s2 FROM facts $seek ORDER BY key LIMIT 2) ORDER BY key LIMIT 1""".stripMargin
    val args = List("bytes" -> Parameter.Whole(view.maxAnswerBytes - CompactFramingBytes)) ++ beyond.map("beyond" -> Parameter.Text(_))
    val found = view.select(SnapshotQuery(sql, List(SnapshotTable("facts", kind, prefix)), args)) { row =>
      (row.text("a"), row.text("g"), row.whole("n"))
    }
    found.headOption match {
      case None => AdmissionPage(Vector.empty, None)
      case Some((account, group, count)) =>
        if (account.isEmpty) throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
        val (fact, _) = decode(account, group)
        AdmissionPage(Vector(fact), Option.when(count == 2)(fact))
    }
  }
}
