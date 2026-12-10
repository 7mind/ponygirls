package ponygirls.retrieval.postgres

import java.sql.Connection

/** The tables owned by [[PostgresRetrieval.migrate]], including its migration ledger. The adapter's
  * statements use unqualified names: the service role's PostgreSQL search path determines the schema. */
object RetrievalTables {
  val names: Set[String] = Set(
    "pony_retrieval_accepted", "pony_retrieval_attributes", "pony_retrieval_audience", "pony_retrieval_chunks",
    "pony_retrieval_enabled_accounts", "pony_retrieval_extra_attributes", "pony_retrieval_generations",
    "pony_retrieval_head_chunks", "pony_retrieval_jobs", "pony_retrieval_lex_rules", "pony_retrieval_manifests",
    "pony_retrieval_memberships", "pony_retrieval_migrations", "pony_retrieval_model_adoptions", "pony_retrieval_model_hours",
    "pony_retrieval_model_minutes", "pony_retrieval_parked_chunks", "pony_retrieval_profiles", "pony_retrieval_source_admission",
    "pony_retrieval_sources"
  )

  /** Which inventory names resolve to local tables in the caller's transaction, not to views or foreign tables. */
  def visible(c: Connection): Set[String] = Jdbc.rows(c, """SELECT r.relname FROM pg_catalog.pg_class r
    WHERE r.relkind IN ('r','p') AND r.oid IN (
      SELECT pg_catalog.to_regclass(name) FROM pg_catalog.unnest(pg_catalog.string_to_array(?, ',')) AS names(name)
    )""", names.toVector.sorted.mkString(","))(_.getString(1)).toSet
}
