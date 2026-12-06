package chronicle

import ponygirls.retrieval.postgres.PostgresModelReadings

/** Where Chronicle keeps the readings of its models (docs/drafts/20261205-0030-embedding-models/v1-models-measurements-design.md,
  * section 3): the shared store on PostgreSQL (`PostgresModelReadings`) in three tables of Chronicle's own schema,
  * which migration 041 creates from that store's definition, under the namespace of the ledger of adopted manifests
  * ([[EmbeddingLedger]]): an archive is one index, and the adoptions the readings name are that ledger's. */
object ModelMeasurements {
  val tables: PostgresModelReadings.Tables = PostgresModelReadings.Tables("ch_model_minutes","ch_model_hours","ch_model_adoptions")
  val namespace: String = EmbeddingLedger.namespace
}
