package chronicle.storage.clickhouse

import ponygirls.clickhouse.{ReadView, Record, SnapshotQuery, SnapshotTable, WriteView}

/** A source's admission is its live head: Src by id, SrcBy by owner. Ingest and purge change the two in one
  * block. Direct content/claim access already starts at Src. At the unit boundary, every statement over a
  * dependent index sees only rows with a live head, before its predicates, ordering, counts and limits. Neither
  * the permanent ingest tombstones nor the erasure queue participate in this relation. */
private[clickhouse] object LiveSources {
  import ChronicleKinds.*

  def reading(view: ReadView): ReadView = new Reading(view)
  def writing(view: WriteView): WriteView = new Writing(view)

  private def sourceColumn(table: SnapshotTable): Option[String] = table.kind match {
    case JobQ.name => Some("a1[1]")
    case JobBy.name => Some("s2")
    case Pub.name | PubTag.name | Producer.name => Some("substring(key, -36)")
    case SGen.name => Some("s1")
    case Retire.name => Some("substring(key, 1, 36)")
    case _ => None
  }

  private def admitted(query: SnapshotQuery): SnapshotQuery = {
    val guarded = query.tables.zipWithIndex.flatMap { (table, index) => sourceColumn(table).map { source =>
      val raw = s"ch_purge_index_$index"
      val heads = s"ch_purge_heads_$index"
      val prefixes = table.prefix :: table.also
      val (live, ids) = table.kind match {
        case SGen.name => SnapshotTable(heads, Src.name, "") -> "key"
        case Retire.name => SnapshotTable.under(heads, Src.name, prefixes.map(_.takeWhile(_ != '/')).distinct) -> "key"
        case _ =>
          val owners = prefixes.map(key => if (key.isEmpty) "" else key.takeWhile(_ != '/') + "/").distinct
          SnapshotTable.under(heads, SrcBy.name, if (table.kind == JobQ.name || owners.contains("")) List("") else owners) -> "substring(key, -36)"
      }
      val expression = s"${table.name} AS (SELECT * FROM $raw WHERE $source IN (SELECT $ids FROM $heads))"
      (table.name, table.copy(name = raw), live, expression)
    }}
    if (guarded.isEmpty) query else {
      val tables = query.tables.filterNot(table => guarded.exists(_._1 == table.name)) ++ guarded.flatMap(item => List(item._2, item._3))
      query.copy(text = s"SELECT * FROM (WITH ${guarded.map(_._4).mkString(", ")} ${query.text})", tables = tables)
    }
  }

  private class Reading(inner: ReadView) extends ReadView {
    export inner.{get, getAll, head, maxAnswerBytes, range, staged, stamp}
    def select[A](query: SnapshotQuery)(decode: Record => A): Vector[A] = inner.select(admitted(query))(decode)
  }
  private final class Writing(inner: WriteView) extends Reading(inner) with WriteView {
    export inner.{attempt, delete, put, record, relyOnLease, staging, unitLimits}
  }
}
