package manure

import ponygirls.runtime.Migration
import scala.util.Using

/** The tables of an artifact's values and of their edits ([[Editing]], [[ValueEntry]], [[Edit]]). They reference the
  * artifact and leave with it; nothing of them is in the artifact's row.
  */
object ArtifactValuesSchema:
  lazy val migration: Migration =
    val input = getClass.getResourceAsStream("/006_artifact_values.sql")
    Require(input != null,"unavailable")
    val sql = Using.resource(scala.io.Source.fromInputStream(input,"UTF-8"))(_.mkString)
    Migration(6,"artifact-values-and-edits",sql)
