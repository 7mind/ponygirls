package ponygirls.retrieval.clickhouse

import ponygirls.clickhouse.{ReadView, SnapshotQuery, SnapshotTable, StagedTable}
import ponygirls.retrieval.Vectors

/** Physical tables of a laid-out index, including vector dimensions no longer in use by its serving profile.
  * A table can have been created before its profile was adopted, so the manifest ledger alone is not an inventory. */
object CollectionTables {
  private val VectorPrefix = "retrieval_vectors_"

  def in(view: ReadView, namespace: String): List[StagedTable] = {
    val key = Names.base64(namespace)
    if (!view.get(Names.Layout, key).exists(_.body == ClickHouseRetrieval.Layout.toString))
      throw new IllegalStateException("collection requires a laid-out retrieval index")
    // Only canonical names from the adapter can become table declarations. The engine verifies their definitions
    // before moving either floor. The names come from this database's catalog, not from row or manifest data.
    val dimensions = view.select(SnapshotQuery(
      s"SELECT toInt32OrZero(substring(name, ${VectorPrefix.length + 1})) AS dimension FROM system.tables " +
        s"WHERE database = currentDatabase() AND startsWith(name, '$VectorPrefix') AND dimension BETWEEN 1 AND ${Vectors.maxDimensions} " +
        s"AND name = concat('$VectorPrefix', toString(dimension)) AND exists(SELECT 1 FROM index_layout) ORDER BY dimension LIMIT ${Vectors.maxDimensions}",
      List(SnapshotTable("index_layout", Names.Layout, key)), Nil))(_.whole("dimension").toInt)
    List(Names.Chunks, Names.Parked) ++ dimensions.map(Names.vectors)
  }
}
