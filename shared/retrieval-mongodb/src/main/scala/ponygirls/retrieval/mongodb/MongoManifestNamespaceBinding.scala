package ponygirls.retrieval.mongodb

import ponygirls.mongodb.{ReadUnit, WriteUnit}
import ponygirls.retrieval.{RetrievalChecks, RetrievalLayout}

/** An explicit Manifest namespace rule, independent of whether a source has ever been created.
  * Both operations take the caller's snapshot. Neither prepares collections or opens a unit. */
object MongoManifestNamespaceBinding {
  private def bound(unit: ReadUnit, index: MongoRetrieval): Boolean = {
    RetrievalChecks(index.layout == RetrievalLayout.Manifest, "config", "an explicit Manifest namespace is required")
    new StagedView(index, unit).checkRule()
  }

  /** Requires the exact stored Manifest and lexical rule, even in an empty namespace. */
  def requireBound(unit: ReadUnit, indexes: Vector[MongoRetrieval]): Unit = indexes.foreach { index =>
    RetrievalChecks(bound(unit, index), "config", "the Manifest namespace has no explicit lexical rule")
  }

  /** Admits and inserts missing rules only for genuinely empty namespaces. All checks precede any insertion;
    * a compatible existing rule costs no write. The caller must let failures abort its joined writing unit. */
  def checkOrBind(unit: WriteUnit, indexes: Vector[MongoRetrieval]): Unit = {
    val missing = indexes.filterNot(bound(unit, _))
    if (missing.nonEmpty) {
      val documents = missing.distinctBy(_.namespace).map(index => StagedView.layoutRule(index.ns))
      val count = documents.size.toLong
      val bytes = documents.iterator.map(document => Encoded.bytes(document).toLong).sum
      val bound = missing.iterator.map(_.limits.unitBytes.toLong).min
      if (bytes > bound - UnitCounts.bytes(unit)) StagedView.capacity()
      UnitCounts.declare(unit, count, count, (0L, 0L), bytes, bound)
      val rows = unit.in(MongoRetrieval.Layouts)
      documents.foreach(rows.insert)
    }
  }
}
