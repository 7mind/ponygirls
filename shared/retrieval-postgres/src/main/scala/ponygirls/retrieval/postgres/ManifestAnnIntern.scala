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

  def ensureEntries(c: Connection,ns: String,profile: String,space: String,vectors: Vector[VectorText]): Unit = {
    exec(c,s"""INSERT INTO $Entries(namespace,profile,space,digest,embedding)
      SELECT ?,?,?,v.digest,v.embedding FROM (${distinctVectors(vectors)}) v ORDER BY v.digest
      ON CONFLICT(namespace,profile,space,digest) DO NOTHING""",(Vector[Value](ns,profile,space)++vectors)*)
    ()
  }
}
