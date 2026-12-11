package blabber.storage.mongodb

import blabber.IndexStartContract
import blabber.IndexStartContract.{Job, Process, Store}
import blabber.retrieval.SearchIndex
import blabber.support.Fixtures.Projection
import blabber.support.NoAccounts
import cats.effect.{IO, Resource}
import java.time.Instant
import org.bson.BsonDocument
import ponygirls.auth.IndexingPolicy
import ponygirls.mongodb.{Doc, ServerSuite}
import ponygirls.runtime.RuntimeFailure
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestLedger, ManifestSource, RetrievalProfile}
import ponygirls.retrieval.mongodb.{MongoManifestLedger, MongoRetrieval}
import scala.concurrent.duration.*

final class MongoIndexStartSuite extends IndexStartContract {
  protected def label = MongoAdapter.label
  private val ledger = new MongoManifestLedger(SearchIndex.Namespace)
  private val IdleWait = 5.seconds
  private val UnknownLayout = MongoRetrieval.Layout + 1

  protected def store: Resource[IO, Store] = MongoAdapter.database.map { db =>
    new Store {
      def process: Resource[IO, Process] = {
        val limits = ServerSuite.Limits
        val exclusive = limits.copy(readers = limits.readers.copy(maxActive = 1, maxQueued = 0), writers = limits.writers.copy(maxQueued = 0))
        MongoAdapter.open(db, exclusive).map { store =>
          def vacant(probe: => Unit): IO[Boolean] = IO.interruptibleMany(probe).as(true).recover {
            case RuntimeFailure("admission-full") => false
          }.timeoutTo(IdleWait, IO.pure(false))
          val idle = vacant(store.read(_ => ())).flatMap(readable => vacant(store.write(_ => ())).map(readable && _))
          Process(MongoBlabberStorage.opening(store, Projection, IndexingPolicy.defaults, NoAccounts), idle)
        }
      }
      def history: IO[List[AdoptedManifest]] = MongoAdapter.open(db).use(store => IO.blocking(store.read(ledger.history(_, ManifestLedger.MaxHistory))))
      private def fields(name: String): Vector[BsonDocument] = db.rows(MongoRetrieval.Sources).flatMap { row =>
        val value = row.get(name)
        if (value.isNull) None else Some(value.asDocument())
      }
      def jobs: IO[Vector[String]] = IO.blocking(fields("job").map(_.toJson))
      def indexing: IO[Vector[Job]] = IO.blocking(fields("job").map { job =>
        Job(job.getString("id").getValue, job.getString("profile").getValue, job.getString("state").getValue, job.getInt32("attempts").getValue)
      })
      val queued = "queued"
      val complete = "complete"
      def published: IO[Vector[String]] = IO.blocking(fields("pub").map(_.toJson))
      def profiles: IO[Int] = IO.pure(0)
      def adopt(manifest: EmbeddingManifest, at: Instant): IO[Unit] =
        MongoAdapter.open(db).use(ledger.units(_).unit(_.adopt(manifest, ManifestSource.Reported, at))).void
      def spoil(profile: RetrievalProfile): IO[Unit] = MongoAdapter.open(db).use { store =>
        IO.blocking(store.write { view =>
          view.admit(1, 1)
          view.in(MongoRetrieval.Layouts).put(Doc("_id" -> Doc.text("layout"), "n" -> Doc.int(UnknownLayout)))
        })
      }
    }
  }
}
