package ponygirls.retrieval

import java.time.Instant
import ponygirls.retrieval.lexical.LexDoc

/** An immutable snapshot of the Direct jobs and publications held by one memory namespace.
  * There are no registered profile rows: a profile belongs to an index handle. */
final case class MemoryRetrievalInspection(
  jobs: Vector[MemoryRetrievalInspection.Job],
  generations: Vector[MemoryRetrievalInspection.Generation],
  publications: Vector[MemoryRetrievalInspection.Publication]
)

object MemoryRetrievalInspection {
  final case class Job(id: String, source: String, epoch: Long, profile: String, run: String, state: String, fence: Long,
    attempts: Int, leaseUntil: Option[Instant], notBefore: Option[Instant], preferenceEpoch: Option[Long],
    accepted: Map[Int, Accepted])
  final case class Accepted(vector: List[Double], digest: String)
  final case class Generation(id: String, source: String, version: String, profile: String, space: String, owners: Set[String], chunkCount: Int)
  final case class Publication(source: String, generation: String, profile: String, chunks: List[Embedded])
  final case class Embedded(chunk: InputChunk, terms: LexDoc, vector: List[Double])

  def read(rows: MemoryRetrieval.Rows, namespace: String): MemoryRetrievalInspection = rows.inspection(namespace)
}
