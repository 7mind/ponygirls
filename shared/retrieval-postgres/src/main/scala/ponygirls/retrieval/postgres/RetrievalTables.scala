package ponygirls.retrieval.postgres

import java.sql.Connection
import ponygirls.retrieval.RetrievalChecks

/** The relations owned by [[PostgresRetrieval.migrate]], including its migration ledger. The adapter's
  * statements use unqualified names: the service role's PostgreSQL search path determines the schema. */
object RetrievalTables {
  final case class Inventory(tables: Set[String], views: Set[String]) {
    def names: Set[String] = tables ++ views
  }
  enum TransferLayout {
    case Uninstalled, Unsupported
    case Installed(inventory: Inventory)
  }

  private val Ledger = "pony_retrieval_migrations"
  private val BaseTables = Set(
    "pony_retrieval_accepted", "pony_retrieval_attributes", "pony_retrieval_audience", "pony_retrieval_chunks",
    "pony_retrieval_enabled_accounts", "pony_retrieval_extra_attributes", "pony_retrieval_generations",
    "pony_retrieval_head_chunks", "pony_retrieval_jobs", "pony_retrieval_lex_rules", "pony_retrieval_manifests",
    "pony_retrieval_memberships", "pony_retrieval_mf_carried_appends", "pony_retrieval_mf_checkpoint", "pony_retrieval_mf_descriptions", "pony_retrieval_mf_heads",
    "pony_retrieval_mf_lives", "pony_retrieval_mf_pair_pages", "pony_retrieval_mf_pairs", "pony_retrieval_mf_parts",
    "pony_retrieval_mf_pieces", "pony_retrieval_mf_queue", "pony_retrieval_mf_ranges", "pony_retrieval_mf_stages",
    "pony_retrieval_mf_verified", "pony_retrieval_mf_versions", Ledger, "pony_retrieval_model_adoptions",
    "pony_retrieval_model_hours", "pony_retrieval_model_minutes", "pony_retrieval_parked_chunks", "pony_retrieval_profiles",
    "pony_retrieval_source_admission", "pony_retrieval_sources"
  )
  private val BaseViews = Set(
    "pony_retrieval_mf_read_chunks", "pony_retrieval_mf_read_generations", "pony_retrieval_mf_read_source_admission",
    "pony_retrieval_mf_read_sources"
  )
  // Anchor additions to their registered DDL, not to whichever migration happens to be newest.
  private val Additions = Map(ManifestSchema.annDdl -> Inventory(Set(ManifestAnn.Entries), Set.empty),
    DirectAnnMigration.step._2 -> Inventory(Set(DirectAnnMutation.FenceTable), Set.empty))
  private def inventory(migrations: List[(Int, String)]): Inventory = {
    val added = migrations.flatMap((_, ddl) => Additions.get(ddl))
    Inventory(BaseTables ++ added.flatMap(_.tables), BaseViews ++ added.flatMap(_.views))
  }
  val current: Inventory = inventory(Schema.migrations)
  val tables: Set[String] = current.tables
  val views: Set[String] = current.views
  val names: Set[String] = current.names

  private val Table = "r"
  private val View = "v"
  private def kinds(layout: Inventory): Map[String, String] =
    (layout.tables.iterator.map(_ -> Table) ++ layout.views.iterator.map(_ -> View)).toMap
  private val CurrentKinds = kinds(current)
  // An offline source can be retired under any of these histories. Neither serving it to upgrade it nor
  // guessing "one behind latest" is safe for a resumed transfer. Include the explicitly converted layout.
  private lazy val Supported = {
    val steps = Schema.migrations.takeWhile(_._1 < DirectAnnMigration.step._1) :+ DirectAnnMigration.step
    val ends = Set(ManifestSchema.backlogDdl, ManifestSchema.annDdl, DirectAnnMigration.step._2)
    steps.inits.filter(_.lastOption.exists((_, ddl) => ends(ddl)))
  }.map { migrations =>
    val ledger = migrations.map((version, ddl) => version -> RetrievalChecks.hash(ddl))
    val layout = inventory(migrations)
    ledger -> (layout, kinds(layout))
  }.toMap

  /** Standalone functions survive dropping the relations. Used to reset an owned fixture without cascading. */
  val functions: Vector[String] = Vector(
    "pony_retrieval_attribute_fold(bytea)", "pony_retrieval_attribute_json_bytes(bytea)",
    "pony_retrieval_lex_evaluate(bytea[],bigint[],int[],bigint[],int[],bigint[],bytea[],bigint[])",
    "pony_retrieval_lex_phrase(int[],bigint[],int[],int[])", "pony_retrieval_scope_holds(boolean[],int[],int[],int[],int[])"
  )

  private def resolved(c: Connection): Map[String, String] = Jdbc.rows(c, """SELECT names.name,
      CASE WHEN r.relkind='p' THEN 'r' ELSE r.relkind END
    FROM pg_catalog.unnest(pg_catalog.string_to_array(?, ',')) names(name)
    JOIN pg_catalog.pg_class r ON r.oid=pg_catalog.to_regclass(names.name)""",
    names.toVector.sorted.mkString(","))(r => r.getString(1) -> r.getString(2)).toMap

  /** Which current inventory names resolve to the right kind of relation in the caller's transaction. */
  def visible(c: Connection): Set[String] = resolved(c).collect {
    case (name, kind) if CurrentKinds.get(name).contains(kind) => name
  }.toSet

  /** Select the offline inventory from the exact recorded checksummed history, and require its complete relations.
    * With no adapter relations at all a caller can distinguish a store that has never installed retrieval. */
  def transferLayout(c: Connection): TransferLayout = {
    import TransferLayout.*
    val relations = resolved(c)
    if (relations.isEmpty) Uninstalled
    else if (!relations.get(Ledger).contains(Table)) Unsupported
    else {
      // Decode only the adapter's integer column: JDBC can truncate a fractional numeric version.
      val applied = Jdbc.rows(c, s"""SELECT version,digest FROM $Ledger
        WHERE pg_catalog.pg_typeof(version)='pg_catalog.int4'::pg_catalog.regtype ORDER BY version""")(r => r.getInt(1) -> r.getString(2))
      Supported.get(applied) match {
        case Some((layout, expected)) if relations == expected => Installed(layout)
        case _ => Unsupported
      }
    }
  }
}
