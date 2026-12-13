package chronicle.storage.mongodb

import chronicle.{ProducerSession, ReadBudget, SessionScopePolicy, StorageFailure, StorageFailureClass}
import com.mongodb.client.model.Filters
import java.util.concurrent.TimeoutException
import ponygirls.mongodb.{Query, Stored}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** A directory read, not a scope or a retrieval query. The same snapshot admits the reader and the returned owners. */
private[mongodb] final class ManifestArchiveMongoProducerLookup(storage: MongoStorage) {
  def read(reader: String, producer: String, budget: ReadBudget): List[ProducerSession] = {
    SessionScopePolicy.validateProducerId(producer)
    val started = System.nanoTime()
    def remaining(limit: FiniteDuration): FiniteDuration = {
      val left = (limit.toNanos - (System.nanoTime() - started)).nanos.toMillis
      if (left < 1L) throw StorageFailure(StorageFailureClass.DeadlineExceeded, None,
        new TimeoutException("MongoDB producer session lookup deadline exceeded"))
      left.millis
    }
    val (answer, limit) = storage.reading { unit =>
      val limit = Reads.bound(storage, budget).fold(unit.statementLimit)(_.min(unit.statementLimit))
      def within = remaining(limit)
      def enabled(owner: String): Boolean = Users.get(unit, owner, Some(within)).exists(_.enabled)
      def carrying(owners: Seq[String], most: Int): Vector[ProducerSession] = {
        val matching = Filters.and(Filters.in("owner", owners.asJava), Filters.eq("producer", producer), Filters.eq("tombstone", false))
        Sources.collection.in(unit).all(Query(matching).projected(ContentRows.only("owner", "subagent")).limited(most).within(within))
          .map { doc =>
            val row = Stored(Sources.collection.name, doc)
            ProducerSession(ContentRows.uuid(Sources.collection, "_id", row.id), row.text("owner"), row.textOption("subagent"))
          }
      }
      val selected = if (!enabled(reader)) Nil else {
        val own = carrying(Seq(reader), SessionScopePolicy.resolutionRows)
        SessionScopePolicy.lookupBounded(own.size)
        if (own.nonEmpty) own.toList else {
          val shared = Sharing.peers(unit, reader, Some(within)).iterator.filterNot(_ == reader).filter(enabled)
          val selected = List.newBuilder[ProducerSession]
          var found = 0
          // Chunk the owner predicate, not the result: the bound is on the sum across all admitted owners.
          shared.grouped(ManifestArchiveMongoStatements.Batch).foreach { owners =>
            val rows = carrying(owners.toVector, SessionScopePolicy.resolutionRows - found)
            found += rows.size
            SessionScopePolicy.lookupBounded(found)
            selected ++= rows
          }
          selected.result()
        }
      }
      selected.sortBy(_.id.toString) -> limit
    }
    remaining(limit)
    answer
  }
}
