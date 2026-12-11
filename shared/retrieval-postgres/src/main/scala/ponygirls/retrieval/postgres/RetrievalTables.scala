package ponygirls.retrieval.postgres

import java.sql.Connection

/** The relations owned by [[PostgresRetrieval.migrate]], including its migration ledger. The adapter's
  * statements use unqualified names: the service role's PostgreSQL search path determines the schema. */
object RetrievalTables {
  val tables: Set[String] = Set(
    "pony_retrieval_accepted", "pony_retrieval_attributes", "pony_retrieval_audience", "pony_retrieval_chunks",
    "pony_retrieval_enabled_accounts", "pony_retrieval_extra_attributes", "pony_retrieval_generations",
    "pony_retrieval_head_chunks", "pony_retrieval_jobs", "pony_retrieval_lex_rules", "pony_retrieval_manifests",
    "pony_retrieval_memberships", ManifestAnn.Entries, "pony_retrieval_mf_carried_appends", "pony_retrieval_mf_checkpoint", "pony_retrieval_mf_descriptions", "pony_retrieval_mf_heads",
    "pony_retrieval_mf_lives", "pony_retrieval_mf_pair_pages", "pony_retrieval_mf_pairs", "pony_retrieval_mf_parts",
    "pony_retrieval_mf_pieces", "pony_retrieval_mf_queue", "pony_retrieval_mf_ranges", "pony_retrieval_mf_stages",
    "pony_retrieval_mf_verified", "pony_retrieval_mf_versions", "pony_retrieval_migrations", "pony_retrieval_model_adoptions",
    "pony_retrieval_model_hours", "pony_retrieval_model_minutes", "pony_retrieval_parked_chunks", "pony_retrieval_profiles",
    "pony_retrieval_source_admission", "pony_retrieval_sources"
  )
  val views: Set[String] = Set(
    "pony_retrieval_mf_read_chunks", "pony_retrieval_mf_read_generations", "pony_retrieval_mf_read_source_admission",
    "pony_retrieval_mf_read_sources"
  )
  val names: Set[String] = tables ++ views

  /** Standalone functions survive dropping the relations. Used to reset an owned fixture without cascading. */
  val functions: Vector[String] = Vector(
    "pony_retrieval_attribute_fold(bytea)", "pony_retrieval_attribute_json_bytes(bytea)",
    "pony_retrieval_lex_evaluate(bytea[],bigint[],int[],bigint[],int[],bigint[],bytea[],bigint[])",
    "pony_retrieval_lex_phrase(int[],bigint[],int[],int[])", "pony_retrieval_scope_holds(boolean[],int[],int[],int[],int[])"
  )

  /** Which inventory names resolve to the right kind of relation in the caller's transaction. */
  def visible(c: Connection): Set[String] = Jdbc.rows(c, """SELECT names.name FROM (
      SELECT pg_catalog.unnest(pg_catalog.string_to_array(?, ',')) AS name, false AS is_view
      UNION ALL SELECT pg_catalog.unnest(pg_catalog.string_to_array(?, ',')), true
    ) names JOIN pg_catalog.pg_class r ON r.oid=pg_catalog.to_regclass(names.name)
    WHERE CASE WHEN names.is_view THEN r.relkind='v' ELSE r.relkind IN ('r','p') END""",
    tables.toVector.sorted.mkString(","), views.toVector.sorted.mkString(","))(_.getString(1)).toSet
}
