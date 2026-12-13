package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import com.mongodb.client.model.{Accumulators, Aggregates, Filters}
import io.circe.Json
import java.nio.file.{Files, Path}
import java.util.UUID
import org.bson.BsonNull
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, MongoLimits, ReadUnit}

/** Run with Test/runMain under nix/tests/with-owned-mongodb.py, not in the suite lane. */
object MongoPartRetirementMeasurement {
  private val SeedBatch = 1000
  private val LeaseSeconds = 300
  private val SmallValue = Json.arr(Json.fromInt(1), Json.fromInt(0), Json.fromInt(0))
  private val bounds = UnitBounds.production

  private def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed(work: => Unit): (Either[StorageFailure, Unit], Double, String) = {
    val before = load
    val from = System.nanoTime()
    val result = try Right(work) catch { case failure: StorageFailure => Left(failure) }
    val elapsed = (System.nanoTime() - from) / 1000000.0
    (result, elapsed, s"$before–$load")
  }
  private final case class Rows(count: Long, bytes: Long)
  private def rows(unit: ReadUnit, collection: Collection, filter: Bson): Rows =
    collection.in(unit).aggregate(Seq(Aggregates.`match`(filter), Aggregates.group(BsonNull.VALUE,
      Accumulators.sum("documents", 1), Accumulators.sum("bytes", Doc("$bsonSize" -> Doc.text("$$ROOT"))))), None)
      .headOption.fold(Rows(0, 0))(doc => Rows(doc.getNumber("documents").longValue, doc.getNumber("bytes").longValue))

  private final case class Group(own: Rows, chunks: Rows, edges: Rows) {
    def documents: Long = own.count + chunks.count + edges.count
    def bytes: Long = own.bytes + chunks.bytes + edges.bytes
  }
  private def observe(storage: MongoStorage, own: StoredCheckpoint): Group = storage.reading { unit =>
    Group(rows(unit, Work.collection, Filters.eq("_id", own.at.key)), rows(unit, Values.collection, own.place.all),
      rows(unit, Work.collection, Work.inbound(own.at, 1).filter))
  }

  private def measure(value: Json, chunks: Int, references: Int, expectFit: Boolean): Unit = MongoFixture { fixture =>
    val config = Fixtures.config()
    val store = fixture.db.store(MongoLimits.production)
    val storage = fixture.storage(store, config, Limits.production, UnitSeam.none)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    storage.ingest("a", PublicationFixtures.request(PublicationFixtures.dense(3)))
    val claim = storage.claim(storage.knownProfiles, ClaimScope.Owner("a"), LeaseSeconds).get
    def checkpoint(part: Int, value: Json): StoredCheckpoint = {
      val key = IndexCheckpoints.key(claim, IndexingStage.Embedding, 0, part, "part-retirement-measurement", Json.fromInt(part))
      storage.checkpoint(claim, key, value)
      storage.reading(Work.get(_, Coordinates.of(claim, key))).get match {
        case own: StoredCheckpoint => own
        case _ => throw new IllegalStateException("expected a measured own checkpoint")
      }
    }
    val own = checkpoint(0, value)
    val later = Option.when(!expectFit)(checkpoint(1, SmallValue))
    // All legacy references are in one earlier run of the same job. Neither a dangling job nor a live holder would suffice.
    val earlier = UUID.randomUUID()
    (0 until references).grouped(SeedBatch).foreach { batch =>
      val edges = batch.map { ordinal =>
        Work.document(StoredReference(own.at.copy(run = earlier, part = ordinal), own.input, own.output,
          own.source, own.profile, own.revision, own.at))
      }.toVector
      bounds.admit(edges.size, edges.size.toLong * Work.collection.entries)
      storage.writing(unit => Work.collection.in(unit).insertAll(edges))
    }
    val outline = Outline.root(claim.sessionId, 3, 3, 3, "root")
    require(storage.publishProblems(claim, new OutlinedRows(outline, claim.runId, config.embedding.dimensions,
      config.indexing.metadataHorizonWindows, None, None)))
    val before = observe(storage, own)
    val indexEntries = (before.own.count + before.edges.count) * fixture.db.indexes(Work.collection.name).size +
      before.chunks.count * fixture.db.indexes(Values.collection.name).size
    require((before.own.count, before.chunks.count, before.edges.count) == (1L, chunks.toLong, references.toLong))
    require(before.documents == 1L + chunks + references && indexEntries == 4L * (1 + references) + chunks)
    def head: Long = storage.reading(_.head)
    def cursorRows: Int = fixture.db.rows(PartRetiring.cursorRows.name).size
    val at = head
    val (result, ms, underLoad) = timed(storage.retire(claim))
    val answer = result.fold(failure => s"${failure.failureClass}/${failure.state.getOrElse("-")}: ${failure.origin}", _ => "committed")
    println(f"retirement: c=$chunks r=$references docs=${before.documents} entries=$indexEntries bytes=${before.bytes} $ms%.1f ms load=$underLoad $answer")
    if (expectFit) {
      require(result == Right(()) && observe(storage, own).documents == 0 && head == at + 1 && cursorRows == 0,
        "predicted fitting group did not disappear in one committed unit")
    } else {
      def oversized(result: Either[StorageFailure, Unit]): Boolean = result match {
        case Left(failure) => failure.failureClass == StorageFailureClass.UnitTooLarge && failure.state.contains(UnitBounds.State)
        case Right(()) => false
      }
      val following = later.get
      val intact = observe(storage, following)
      require(oversized(result) && observe(storage, own) == before && head == at && cursorRows == 0)
      val (refused, firstMs, firstLoad) = timed(storage.maintenance.retire.unsafeRunSync())
      val afterRefusal = cursorRows
      require(oversized(refused) && observe(storage, own) == before && observe(storage, following) == intact && head == at + 1 && afterRefusal == 1)
      val (passed, nextMs, nextLoad) = timed(storage.maintenance.retire.unsafeRunSync())
      require(passed == Right(()) && observe(storage, own) == before && observe(storage, following).documents == 0 && cursorRows == 0)
      println(f"maintenance: c=$chunks r=$references typed refusal, cursor committed $firstMs%.1f ms load=$firstLoad; next pass removed following group and wrapped $nextMs%.1f ms load=$nextLoad")
    }
  }

  def main(arguments: Array[String]): Unit = {
    val limits = CheckpointLimits.production
    val shapes = Vector(1 -> SmallValue, limits.valueChunks -> Json.fromString("界" * (limits.valueChunks * limits.chunkChars - 2)))
    for ((chunks, value) <- shapes) {
      val predicted = math.min(bounds.documents - 1 - chunks, (bounds.indexEntries - 4 - chunks) / 4)
      measure(value, chunks, predicted, expectFit = true)
      measure(value, chunks, predicted + 1, expectFit = false)
    }
  }
}
