package ponygirls.retrieval.postgres

import java.sql.Connection

private[postgres] object ManifestAnnCollection {
  import Jdbc.*
  import ManifestAnn.{Entries,EntryId}

  final case class DeletedPart(entryIds: Option[String])

  def deleteUnpinnedPart(c: Connection,ns: String,part: String): Option[DeletedPart] =
    // Materialize the whole origin's distinct IDs (as bigint[] text) before deleting the row that cascades to its pieces.
    one(c,s"""WITH unpinned AS MATERIALIZED (
        SELECT p.namespace,p.part,(SELECT array_agg(DISTINCT b.$EntryId)::text FROM pony_retrieval_mf_pieces b
          WHERE b.namespace=p.namespace AND b.part=p.part AND b.$EntryId IS NOT NULL) AS entry_ids
        FROM pony_retrieval_mf_parts p WHERE p.namespace=? AND p.part=? AND NOT EXISTS (
          SELECT 1 FROM pony_retrieval_mf_ranges r WHERE r.namespace=p.namespace AND r.part=p.part))
      DELETE FROM pony_retrieval_mf_parts p USING unpinned u
      WHERE p.namespace=u.namespace AND p.part=u.part RETURNING u.entry_ids""",ns,part)(r => DeletedPart(Option(r.getString(1))))

  def sweepIfAvailable(c: Connection,ns: String,entryIds: String): Boolean = {
    if(!ManifestAnn.trySweepGate(c,ns)) false
    else {
      // A new READ COMMITTED statement sees any references committed by the previous gate holders.
      val dead=DirectAnnContracts.deletable(RetrievalPlan(
        s"SELECT ?::text AS namespace,$EntryId FROM unnest(?::bigint[]) AS ids($EntryId)",List(ns,entryIds)))
      exec(c,s"DELETE FROM $Entries e USING (${dead.sql}) d WHERE e.namespace=d.namespace AND e.id=d.$EntryId",dead.args*)
      true
    }
  }
}
