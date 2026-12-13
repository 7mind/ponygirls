package chronicle.storage.clickhouse

import chronicle.{StorageFailure, StorageFailureClass}
import ponygirls.clickhouse.{Parameter, ReadView, SnapshotQuery, SnapshotTable, StagedTable}
import ponygirls.retrieval.Vectors

/** Startup creates vector tables before registering spaces; either inventory alone can omit a required table. */
private[clickhouse] object ChronicleCollectionTables {
  import ChronicleKinds.{Layout, LayoutKey}

  private val VectorPrefix = ChronicleTables.vectors(Vectors.maxDimensions).name.stripSuffix(Vectors.maxDimensions.toString)
  private val CatalogWidths = s"SELECT toInt32OrZero(substring(name, ${VectorPrefix.length + 1})) AS width FROM system.tables " +
    s"WHERE database = currentDatabase() AND startsWith(name, '$VectorPrefix') AND width BETWEEN 1 AND ${Vectors.maxDimensions} " +
    s"AND name = concat('$VectorPrefix', toString(width))"

  // Require one answer tied to the admitted layout snapshot, even for an empty catalog inventory. The width domain
  // bounds the aggregate without a LIMIT; the engine refuses an unreadable or oversized answer.
  private val Inventory = SnapshotQuery(
    s"SELECT (SELECT groupUniqArray(width) FROM ($CatalogWidths)) AS widths FROM collection_layout WHERE key = {layout_key:String}",
    List(SnapshotTable("collection_layout", Layout.name, LayoutKey)), List("layout_key" -> Parameter.Text(LayoutKey)))

  def in(view: ReadView, registered: Seq[Int]): List[StagedTable] = view.select(Inventory)(_.wholes("widths")) match {
    case Vector(widths) if widths.size <= Vectors.maxDimensions && widths.distinct.size == widths.size &&
      widths.forall(width => width >= 1 && width <= Vectors.maxDimensions) =>
      ChronicleTables.all(registered ++ widths.map(_.toInt))
    case _ => throw StorageFailure(StorageFailureClass.Unavailable, Some("collection-inventory"), new IllegalStateException("invalid ClickHouse collection inventory"))
  }
}
