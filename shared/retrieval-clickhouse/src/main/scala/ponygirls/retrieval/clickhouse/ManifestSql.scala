package ponygirls.retrieval.clickhouse

import ponygirls.clickhouse.SnapshotTable

/** Relational inputs for the existing ClickHouse cuts. Scope selects current metadata independently of
  * payload; only piece-consuming statements declare ranges. All callers use the same ordinal translation. */
private[clickhouse] object ManifestSql {
  val PairPages = "manifest_pair_pages"
  val Ranges = "manifest_ranges"
  def metadata(prefix: String): SnapshotTable = SnapshotTable(PairPages, ManifestRows.PairPage, prefix)
  def ranges(prefix: String): SnapshotTable = SnapshotTable(Ranges, ManifestRows.Range, prefix)
  def heads(from: String, pairs: Boolean): String = if (!pairs) from else
    s"""(SELECT h.key AS key, h.body AS body, h.s1 AS s1, h.s2 AS s2, h.n1 AS n1, h.n2 AS n2,
       |  arrayConcat(h.a1, m.terms) AS a1, h.a2 AS a2 FROM $from AS h
       |  LEFT JOIN (SELECT s1 AS root, arrayFlatten(groupArray(a1)) AS terms FROM $PairPages
       |    WHERE s1 IN (SELECT s1 FROM $from) GROUP BY s1) AS m ON h.s1 = m.root)""".stripMargin
  def payload(table: String, roots: String, vector: Boolean, fields: String): String = {
    val stage = if (vector) "s2" else "s1"
    val columns = fields.split(", ").map(n => s"p.$n AS $n").mkString(", ")
    val resolved = s"""SELECT $stage AS physical, JSONExtractString(body, 'originSource') AS origin,
       |substring(key, {skip:UInt64}, position(substring(key, {skip:UInt64}), '/') - 1) AS logical,
       |n1 AS first_slot, n2 AS slots, JSONExtractInt(body, 'partFirst') AS part_first
       |FROM $Ranges WHERE $stage != '' AND JSONExtractString(body, 'root') IN ($roots)""".stripMargin
    s"""SELECT r.logical AS source, toUInt32(r.first_slot + toInt64(p.ordinal) - r.part_first) AS ordinal, $columns
       |FROM (SELECT source, stage, ordinal, $fields FROM $table WHERE namespace = {namespace:String}
       |  AND (source, stage) IN (SELECT origin, physical FROM ($resolved))) AS p
       |ALL INNER JOIN ($resolved) AS r ON p.source = r.origin AND p.stage = r.physical
       |WHERE toInt64(p.ordinal) >= r.part_first AND toInt64(p.ordinal) < r.part_first + r.slots""".stripMargin
  }
  def components(field: String): String = s"arrayMap(x -> toFloat64(reinterpretAsFloat32(toUInt32(x))), $field)"
}
