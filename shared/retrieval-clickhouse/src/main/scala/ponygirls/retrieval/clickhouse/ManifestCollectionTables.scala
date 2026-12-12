package ponygirls.retrieval.clickhouse

import ponygirls.clickhouse.{ClickHouseFailure, Parameter, ReadView, SnapshotQuery, SnapshotTable, StagedTable}
import ponygirls.retrieval.{RetrievalChecks, Vectors}

/** The database-wide physical targets of a laid-out Manifest index. Inventory is read-only; the serving engine
  * checks the target definitions and grants and performs one collection pass for all namespaces. */
object ManifestCollectionTables {
  private val Fixed = List(Names.ManifestChunks, Names.HeldVectors)
  private val FixedNames = Fixed.map(_.name).toSet
  private val VectorPrefix = Names.manifestVectors(Vectors.maxDimensions).name.stripSuffix(Vectors.maxDimensions.toString)
  private val Catalog = s"SELECT name, toInt32OrZero(substring(name, ${VectorPrefix.length + 1})) AS width FROM system.tables " +
    s"WHERE database = currentDatabase() AND (name IN ('${Names.ManifestChunks.name}', '${Names.HeldVectors.name}') OR " +
    s"(startsWith(name, '$VectorPrefix') AND width BETWEEN 1 AND ${Vectors.maxDimensions} AND name = concat('$VectorPrefix', toString(width))))"

  /** Supply all the service's Manifest bindings, including profileless bindings, at one caller-owned snapshot.
    * Historical and pre-created dimensions come from this database's catalog, not from its live heads. */
  def in(view: ReadView, bindings: List[ClickHouseRetrieval]): List[StagedTable] = {
    RetrievalChecks(bindings.nonEmpty && bindings.forall(_.manifest), "config", "collection requires Manifest bindings")
    bindings.foreach { index =>
      RetrievalChecks(view.get(Names.Rule, index.namespaceKey).exists(row =>
        row.body == index.statements.ruleDigest && row.columns.n1 == ClickHouseRetrieval.Layout), "config",
        s"collection requires a laid-out Manifest binding in ${index.namespace}")
    }
    val key = bindings.head.namespaceKey
    // The exact name round trip bounds the aggregate without truncation. An empty set of widths still answers one
    // row anchored in the admitted snapshot; no row (or more than one) is not an inventory.
    val inventory = SnapshotQuery(
      s"SELECT (SELECT groupUniqArray(name) FROM ($Catalog)) AS manifest_tables FROM manifest_rule WHERE key = {rule_key:String}",
      List(SnapshotTable("manifest_rule", Names.Rule, key)), List("rule_key" -> Parameter.Text(key)))
    val names = view.select(inventory)(_.texts("manifest_tables")) match {
      case Vector(names) if names.size <= Vectors.maxDimensions + Fixed.size && names.distinct.size == names.size => names
      case _ => unavailable()
    }
    val present = names.toSet
    // Do not defer a missing required table to the engine: a table verified at startup may be in its definition cache.
    if (!bindings.iterator.flatMap(_.tables).forall(table => present(table.name))) unavailable()
    val vectors = names.filterNot(FixedNames)
    val widths = vectors.flatMap { name =>
      name.stripPrefix(VectorPrefix).toIntOption.filter(width =>
        width >= 1 && width <= Vectors.maxDimensions && name == VectorPrefix + width.toString)
    }
    if (widths.size != vectors.size) unavailable()
    Fixed ++ widths.sorted.map(Names.manifestVectors)
  }

  private def unavailable(): Nothing = throw ClickHouseFailure(ClickHouseFailure.Kind.Unavailable)
}
