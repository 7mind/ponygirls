package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.*
import com.mongodb.client.model.Filters
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Clock
import java.util.{Base64, UUID}
import ponygirls.retrieval.CollectionBacklog
import ponygirls.retrieval.mongodb.MongoRetrieval

private[mongodb] object MongoSweepContractFixture extends PiecesSweepContract.Backend {
  def use(config: Config, budget: Int)(work: PiecesSweepContract.Store => Unit): Unit =
    MongoFixture(database => work(new Case(new MongoPiecesFixture.Case(database, config, IndexProfileCatalog.current(config)), budget)))

  private final class Case(val preparation: MongoPiecesFixture.Case, budget: Int) extends PiecesSweepContract.Store {
    private val storage = preparation.archive
    private val search = storage.searchUnits.get
    private val log = new WorkerLog
    private val clock = Clock.systemUTC()
    private var sweep = new MongoPiecesSweep(storage, budget)
    private val other = storage.maintenance

    val maintenance: StorageMaintenance = new StorageMaintenance {
      def pruneCandidates: IO[Unit] = other.pruneCandidates
      def deletePurged: IO[Unit] = other.deletePurged
      def sweepUploads: IO[Unit] = other.sweepUploads
      def tune: IO[Unit] = other.tune
      def sweepStaged: IO[Unit] = other.sweepStaged
      def retire: IO[Unit] = other.retire
      def collectIndex: IO[Unit] = IO.defer(PiecesSweep.beforeCollection(sweep.run(log.logger), search.piecesCollection.run(log.logger, clock)))
    }

    def sweepOnly: Unit = sweep.pass(log.logger)
    def restartSweep(): Unit = sweep = new MongoPiecesSweep(storage, budget)
    def logs: List[String] = log.lines
    def purge(id: UUID): Unit = preparation.purgeFilled(id)
    def backlog(namespace: PiecesCollection.Namespace): CollectionBacklog = search.collectionBacklogs(namespace)

    def storedRows: Option[(Int, Int)] = Some(search.readForFill { (native, _, _, _) =>
      def count(namespace: PiecesCollection.Namespace): Int = {
        val encoded = Base64.getUrlEncoder.withoutPadding().encodeToString(namespace.label.getBytes(UTF_8))
        val prefix = s"b/$encoded/"
        Math.toIntExact(native.in(MongoRetrieval.Staged).count(Filters.and(Filters.gte("_id", prefix), Filters.lt("_id", prefix + "~")), None))
      }
      count(PiecesCollection.Namespace.Pieces) -> count(PiecesCollection.Namespace.Heads)
    })

    def observeSweep[A](observe: String => Unit)(run: => A): A =
      preparation.observeTransitionWrites((ns, op) => if (ns == SessionProjection.piecesNamespace) observe(op))(run)
  }
}
