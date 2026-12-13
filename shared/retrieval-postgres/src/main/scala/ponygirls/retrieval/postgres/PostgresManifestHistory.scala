package ponygirls.retrieval.postgres

import java.sql.Connection
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestLedger, RetrievalChecks, RetrievalError}

/** A bounded forward seek over one ledger namespace, on the caller's transaction and snapshot. An offline caller
  * at READ COMMITTED must exclude changes to the rows through both statements. No names resolve by search path. */
object PostgresManifestHistory {
  final case class Row(ordinal: Long, adoption: AdoptedManifest, document: String) {
    override def toString: String = "PostgresManifestHistory.Row(<redacted>)"
  }
  final case class Page(rows: Vector[Row], more: Boolean, candidates: Int, nativeBytes: Long)

  private def ident(name: String): String = "\"" + name.replace("\"", "\"\"") + "\""

  def seek(c: Connection, schema: String, table: String, namespace: String, after: Option[Long],
    rowLimit: Int, nativeBytes: Long): Page = {
    RetrievalChecks(!c.getAutoCommit, "config", "retrieval requires caller transaction")
    RetrievalChecks(rowLimit > 0 && rowLimit <= ManifestLedger.MaxHistory && nativeBytes > 0 && after.forall(_ > 0), "invalid", "invalid ledger seek")
    RetrievalChecks.text(namespace, 128)
    val relation = s"${ident(schema)}.${ident(table)}"
    val where = "WHERE namespace=?" + after.fold("")(_ => " AND ordinal>?")
    val seek: Seq[Jdbc.Value] = Seq(Jdbc.key(namespace)) ++ after
    // octet_length of text takes its uncompressed length from the TOAST header without reading the value.
    val candidates = Jdbc.rows(c, s"""SELECT ordinal,pg_catalog.octet_length(document),
      pg_catalog.pg_column_size(ordinal)::bigint+pg_catalog.pg_column_size(adopted_at)+pg_catalog.octet_length(namespace)
        +pg_catalog.octet_length(id)+pg_catalog.octet_length(document)+pg_catalog.octet_length(source)
      FROM ONLY $relation $where ORDER BY ordinal LIMIT ?""", (seek :+ rowLimit)*) { r =>
      (r.getLong(1), r.getInt(2), r.getLong(3))
    }
    var charged = 0L
    val prefix = candidates.takeWhile { (_, documentBytes, rowBytes) =>
      val fits = documentBytes <= EmbeddingManifest.MaxBytes && rowBytes <= nativeBytes - charged
      if (fits) charged += rowBytes
      fits
    }
    if (prefix.isEmpty && candidates.nonEmpty) {
      if (candidates.head._2 > EmbeddingManifest.MaxBytes) throw new IllegalStateException("retrieval invariant: a row of the manifest ledger holds no valid manifest")
      throw RetrievalError("read-budget", "the first ledger row exceeds the native byte budget")
    }
    val rows = if (prefix.isEmpty) Vector.empty else Jdbc.rows(c, s"""SELECT ordinal,id,document,source,adopted_at
      FROM ONLY $relation $where ORDER BY ordinal LIMIT ?""", (seek :+ prefix.size)*) { r =>
      val (ordinal, adoption) = PostgresManifestLedger.read(r)
      Row(ordinal, adoption, r.getString("document"))
    }.toVector
    if (rows.map(_.ordinal) != prefix.map(_._1).toVector) throw new IllegalStateException("retrieval invariant: the ledger changed within a seek")
    Page(rows, prefix.size < candidates.size || candidates.size == rowLimit, candidates.size, charged)
  }
}
