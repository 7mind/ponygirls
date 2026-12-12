package chronicle

import cats.effect.{IO,Resource}
import cats.effect.std.Semaphore

trait ModelAdmission {
  def annotationSession: Resource[IO,Unit]
  /** True while this lane may take a large job (LargeJobs): at most `indexing.largeLanes` run at once, one unless the
    * deployment sets more. The number is bounded by the lanes (IndexingCapacity.validate) and by no heap figure.
    * Measured on 2026-12-11 on the PostgreSQL storage, with scripted models on a scratch archive made to production's
    * sizes of a window, under the waiting order, with 1, 2, 3, 4 and 6 large lanes: what the server held after a full
    * collection did not grow with a job's windows and was at most 64.3 MiB, with up to four large jobs publishing at
    * once for minutes; five at once were seen for 44 s and six never, and no small work ran beside the large jobs
    * (docs/operations.md, "Large lanes"). */
  def largeJob: Resource[IO,Boolean]
  /** A large-job permit for as long as the resource is in use, waiting for it (each large lane of the waiting claim order
    * holds one for the process lifetime: there are as many permits as large lanes, and no other lane takes one then). */
  def largeJobOwned: Resource[IO,Unit]
  def request(purpose: ModelWorkload): Resource[IO,Unit]
}
object ModelAdmission {
  def make(capacity: IndexingCapacity): IO[ModelAdmission] = for {
    _ <- IO(capacity.validate())
    sessions <- Semaphore[IO](capacity.annotationSessions.toLong)
    annotation <- Semaphore[IO](capacity.annotationSessions.toLong)
    embedding <- Semaphore[IO](capacity.embeddingRequests.toLong)
    large <- Semaphore[IO](capacity.largeLanes.toLong)
  } yield new ModelAdmission {
    def annotationSession: Resource[IO,Unit] = sessions.permit
    def largeJob: Resource[IO,Boolean] = large.tryPermit
    def largeJobOwned: Resource[IO,Unit] = large.permit
    def request(purpose: ModelWorkload): Resource[IO,Unit] = purpose match {
      case ModelWorkload.IndexAnnotation | ModelWorkload.McpTest => annotation.permit
      case ModelWorkload.IndexEmbedding | ModelWorkload.QueryEmbedding => embedding.permit
    }
  }
}
