package ponygirls.retrieval.clickhouse

import ponygirls.clickhouse.{Parameter, SnapshotQuery, SnapshotTable, StagedTable}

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
  def payload(table: String, roots: String, vector: Boolean, fields: String, ties: Boolean = false): String =
    resolvedPayload(table, roots, vector, fields, ties, "")

  def vectorPayload(table: String, roots: String): String = {
    val bit = "JSONExtractBool(body, 'heldVectors')"
    resolvedPayload(table, roots, true, "embedding", false, s" AND NOT $bit") + " UNION ALL " +
      resolvedPayload(Names.HeldVectors.name, roots, true, "embedding", false, s" AND $bit")
  }

  private def resolvedPayload(table: String, roots: String, vector: Boolean, fields: String, ties: Boolean, branch: String): String = {
    val stage = if (vector) "s2" else "s1"
    val columns = fields.split(", ").map(n => s"p.$n AS $n").mkString(", ")
    val ordinals = if (ties) ", JSONExtract(body, 'ordinals', 'Array(Int64)') AS ordinals" else ""
    val slot = "r.first_slot + toInt64(p.ordinal) - r.part_first"
    val ordinalCode = "r.ordinals[toInt64(p.ordinal) - r.part_first + 1]"
    val tie = if (ties) s", if(empty(r.ordinals) OR $ordinalCode = ${ManifestWire.DenseOrdinal}, $slot, $ordinalCode) AS tie_ordinal" else ""
    val resolved = s"""SELECT $stage AS physical, JSONExtractString(body, 'originSource') AS origin,
       |substring(key, {skip:UInt64}, position(substring(key, {skip:UInt64}), '/') - 1) AS logical,
       |n1 AS first_slot, n2 AS slots, JSONExtractInt(body, 'partFirst') AS part_first$ordinals
       |FROM $Ranges WHERE $stage != '' AND JSONExtractString(body, 'root') IN ($roots)$branch""".stripMargin
    s"""SELECT r.logical AS source, toUInt32($slot) AS ordinal, $columns$tie
       |FROM (SELECT source, stage, ordinal, $fields FROM $table WHERE namespace = {namespace:String}
       |  AND (source, stage) IN (SELECT origin, physical FROM ($resolved))) AS p
       |ALL INNER JOIN ($resolved) AS r ON p.source = r.origin AND p.stage = r.physical
       |WHERE toInt64(p.ordinal) >= r.part_first AND toInt64(p.ordinal) < r.part_first + r.slots""".stripMargin
  }
  // Byte sorting UTF-16BE is JVM String ordering, including astral IDs next to high BMP IDs.
  def chunkIdTie(field: String): String = s"convertCharset($field, 'UTF-8', 'UTF-16BE')"

  /** One snapshot metadata row, with the packed reply admitted before serialization. */
  def heldLookup(kind: String, prefix: String, key: String, reverse: Boolean, bytes: Long): SnapshotQuery = {
    val filter = if (reverse) "key < {lookup:String} ORDER BY key DESC LIMIT 1" else "key = {lookup:String}"
    // Four String prefixes (up to five bytes each), two Int64s, and the actual String bytes.
    val width = "(36 + length(key) + length(body) + length(s1) + length(s2))"
    val sql = s"""SELECT toUInt8(intDiv(4 * $width + 2, 3) > {bytes:UInt64}) AS clipped,
       |if(clipped, '', base64URLEncode(formatRow('RowBinary', tuple(key, body, s1, s2, n1, n2)))) AS payload
       |FROM (SELECT key, body, s1, s2, n1, n2 FROM held_lookup WHERE $filter)
       |SETTINGS short_circuit_function_evaluation = 'enable'""".stripMargin
    SnapshotQuery(sql, List(SnapshotTable("held_lookup", kind, prefix)), List("lookup" -> Parameter.Text(key), "bytes" -> Parameter.Whole(bytes)))
  }

  /** Verify actual staged widths rather than trusting a stored size witness. A reply that cannot fit contains only
    * its measured charge and an empty payload, not a truncated row or an oversized exchange. */
  def stagedFrame(table: StagedTable, namespace: String, source: String, range: String, stage: String, vector: Boolean,
    offset: Long, count: Int, bytes: Long): SnapshotQuery = {
    val names = table.columns.map(_.name).mkString(", ")
    val registration = if (vector) "s2" else "s1"
    val sql = s"""SELECT * FROM (WITH staged_page AS (
      | SELECT ordinal AS slot, formatRow('RowBinary', tuple(ordinal, $names)) AS packed FROM ${table.name}
      | WHERE namespace = {namespace:String} AND source = {source:String} AND stage = {stage:String}
      | AND ordinal >= {first:UInt32} AND ordinal < {end:UInt32}
      | AND (SELECT count() FROM addressed WHERE key = {range:String} AND $registration = {stage:String}) = 1
      | LIMIT {rows:UInt64}
      |), (SELECT sum(intDiv(4 * length(packed) + 2, 3) + 3) FROM staged_page) AS measured
      | SELECT measured, (SELECT arrayMap(t -> base64URLEncode(t.2), arraySort(t -> t.1, groupArray(tuple(slot, packed))))
      | FROM staged_page WHERE measured <= {bytes:UInt64}) AS payload)""".stripMargin
    SnapshotQuery(sql, List(SnapshotTable("addressed", ManifestRows.Range, range)), List("namespace" -> Parameter.Text(namespace),
      "source" -> Parameter.Text(source), "range" -> Parameter.Text(range), "stage" -> Parameter.Text(stage),
      "first" -> Parameter.Whole(offset), "end" -> Parameter.Whole(offset + count), "rows" -> Parameter.Whole(count.toLong + 1L),
      "bytes" -> Parameter.Whole(bytes)))
  }

  /** Measure a flat slice without returning components, or send its admitted frame. */
  def heldPage(table: String, namespace: String, source: String, chunks: String, vectors: String,
    range: String, offset: Long, count: Int, bytes: Long, measureOnly: Boolean): SnapshotQuery = {
    val where = "namespace = {namespace:String} AND source = {source:String} AND ordinal >= {first:UInt32} AND ordinal < {end:UInt32}"
    val width = s"(${ManifestWire.HeldPieceFraming} + length(id) + length(bits) * ${java.lang.Long.BYTES})"
    val joined = s"""SELECT c.ordinal AS slot, c.chunk_id AS id, v.embedding AS bits
      | FROM (SELECT ordinal, chunk_id FROM ${Names.ManifestChunks.name} WHERE $where AND stage = {chunks:String}) AS c
      | ALL INNER JOIN (SELECT ordinal, embedding FROM $table WHERE $where AND stage = {vectors:String}) AS v USING ordinal
      | WHERE (SELECT count() FROM addressed WHERE key = {range:String} AND s1 = {chunks:String} AND s2 = {vectors:String}) = 1""".stripMargin
    val charge = s"sum(intDiv(4 * $width + 2, 3) + 3)"
    val sql = if (measureOnly) s"SELECT $charge AS measured FROM ($joined)"
      else s"""SELECT * FROM (WITH joined AS ($joined), (SELECT $charge FROM joined) AS measured
        |SELECT measured, (SELECT arrayMap(t -> base64URLEncode(formatRow('RowBinary', t)), arraySort(t -> t.1, groupArray(tuple(slot, id, bits))))
        | FROM joined WHERE measured <= {bytes:UInt64}) AS payload)""".stripMargin
    SnapshotQuery(sql, List(SnapshotTable("addressed", ManifestRows.Range, range)), List("namespace" -> Parameter.Text(namespace), "source" -> Parameter.Text(source),
      "chunks" -> Parameter.Text(chunks), "vectors" -> Parameter.Text(vectors), "range" -> Parameter.Text(range), "first" -> Parameter.Whole(offset),
      "end" -> Parameter.Whole(offset + count)) ++ Option.unless(measureOnly)("bytes" -> Parameter.Whole(bytes)))
  }
  def components(field: String): String = s"arrayMap(x -> toFloat64(reinterpretAsFloat32(toUInt32(x))), $field)"
}
