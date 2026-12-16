package ponygirls.retrieval.postgres

import java.sql.Connection

private[postgres] object ManifestAnnIntern {
  import Jdbc.*
  import ManifestAnn.Entries

  private def distinctVectors(vectors: Vector[VectorText]): String = {
    val tuples=Vector.fill(vectors.size)("(?::vector)").mkString(",")
    s"""SELECT DISTINCT ON (wire) embedding,sha256(wire) AS digest
      FROM (SELECT embedding,vector_send(embedding) AS wire FROM (VALUES $tuples) v(embedding)) encoded"""
  }

  /** A collecting unit can probe committed keys under the shared gate without waiting for in-flight creators. */
  def hasAllEntries(c: Connection,ns: String,profile: String,space: String,vectors: Vector[VectorText]): Boolean =
    !one(c,s"""SELECT EXISTS (SELECT 1 FROM (${distinctVectors(vectors)}) v WHERE NOT EXISTS (
      SELECT 1 FROM $Entries e WHERE e.namespace=? AND e.profile=? AND e.space=? AND e.digest=v.digest))""",
      (vectors++List[Value](ns,profile,space))*)(_.getBoolean(1)).get

  def stored(ns: String,profile: String,space: String,slots: RetrievalPlan): RetrievalPlan =
    RetrievalPlan(s"""SELECT ?::text AS namespace,slot AS ref_key,?::text AS profile,?::text AS space,embedding
      FROM (${slots.sql}) v WHERE embedding IS NOT NULL""",List(ns,profile,space)++slots.args)

  def slots(vectors: Vector[(VectorText,Int)]): RetrievalPlan = {
    val tuples=Vector.fill(vectors.size)("(?::int,?::vector)").mkString(",")
    RetrievalPlan(s"SELECT slot,embedding FROM (VALUES $tuples) v(slot,embedding)",vectors.flatMap((v,slot) => List[Value](slot,v)).toList)
  }

  def ensureEntries(c: Connection,ns: String,profile: String,space: String,vectors: Vector[VectorText]): Unit =
    DirectAnnContracts.intern(c,stored(ns,profile,space,slots(vectors.zipWithIndex)))
}
