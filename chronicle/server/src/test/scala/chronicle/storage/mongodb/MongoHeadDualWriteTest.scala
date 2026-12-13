package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.Metadata
import chronicle.storage.files.{DiskByteFixture, ObservedImmutableBytes}
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import org.bson.BsonDateTime
import ponygirls.mongodb.{Doc, Query, ServerSuite}
import ponygirls.retrieval.mongodb.MongoRetrieval
import scala.util.Using

final class MongoHeadDualWriteTest extends HeadDualWriteContract {
  test("external placement names one revision and head with its extents, or neither") { MongoFixture { fixture =>
    DiskByteFixture.bound { (root, binding) => Using.resource(root.open(binding)) { disk =>
      import UploadFixtures.*
      val config = Fixtures.config().copy(indexingPolicy = indexing)
      val bounds = UnitBounds(64, 256)
      val limits = Limits.production.copy(unit = bounds)
      val bytes = DiskByteFixture.observed(disk)
      val hook = new AfterHeadWrite
      val installations = new AtomicInteger
      val hooks = MongoSearchUnits.Hooks((namespace, operation) => {
        if (namespace == SessionProjection.headsNamespace && operation == "installStage") {
          installations.incrementAndGet()
          hook.run()
        }
      }, () => ())
      val layout = fixture.store()
      layout.direct.prepare()
      MongoRetrieval.initialize(layout)
      fixture.storage(layout, config, Limits.production, UnitSeam.none).start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
      MongoExternalFileRows.collections.foreach(c => layout.direct.ensure(c.name, c.indexes))
      layout.write(w => MongoFilePlacement.bindingRows.in(w).insert(MongoFilePlacement.bindingRow(binding)))
      def reopened(): MongoStorage = {
        val runtime = fixture.db.store(ServerSuite.Limits.copy(unitDocuments = bounds.documents, unitIndexEntries = bounds.indexEntries))
        MongoStorage.withSearchUnits(runtime, config, IndexProfileCatalog.current(config), limits, UnitSeam.none, hooks,
          new MongoFilePlacement.External(binding, bytes, limits))
      }
      val storage = reopened()
      val other = reopened()
      val up = storage.uploads(config, UploadPolicy.production)
      val otherUploads = other.uploads(config, UploadPolicy.production)
      val source = UploadFixtures.source()
      val first = ArchiveStateFixtures.question
      val delta = pi("u2", "u1", "user", "second", 2)
      val next = first ++ delta
      val base = storage.ingest(owner, request(source, 0, first))
      val id = base.sessionId
      def pin = other.searchUnits.get.read((_, _, heads) => heads.manifestHead(id.toString))
      def raw(revision: Int) = other.raws(4096).raw(owner, id, Some(revision)).files.head.content
      def named = fixture.db.rows(MongoExtentRows.Segments.name)
      def receipts = fixture.db.rows(Receipts.collection.name)
      val old = pin
      val attempt = up.open(owner, declaration(source, 1, next, Some(first))).uploadId
      send(up, owner, attempt, part(0, delta))
      assertEquals(pin, old)
      val before = (named, receipts, otherUploads.status(owner, attempt).copy(expiresInSeconds = 0))
      val failure = new IllegalArgumentException("head installed, naming has not committed")
      hook.arm(() => throw failure)
      assert(intercept[IllegalArgumentException](up.commit(owner, attempt)) eq failure)
      assertEquals((named, receipts, otherUploads.status(owner, attempt).copy(expiresInSeconds = 0)), before)
      assertEquals((other.session(owner, id).revision, raw(1), pin), (1, first.raw, old))
      val measuredCollections = Vector(Revisions.collection.name, Sources.collection.name, JobDocs.collection.name,
        Receipts.collection.name, UploadRows.attempts.name, MongoExtentRows.Segments.name, MongoExtentRows.Epochs.name,
        MongoExtentRows.Tails.name, MongoRetrieval.Staged)
      def images = measuredCollections.flatMap(c => fixture.db.rows(c).map(row => (c, row.getString("_id").getValue) -> row)).toMap
      val previous = images
      val at = System.nanoTime()
      val committed = up.commit(owner, attempt)
      val elapsed = (System.nanoTime() - at) / 1000000L
      val changed = images.iterator.collect { case (key, row) if !previous.get(key).contains(row) => row }.toVector
      println(s"joined external upload: ${bounds.documents} document / ${bounds.indexEntries} entry budget, " +
        s"${changed.size} changed surviving images / ${changed.map(row => new org.bson.RawBsonDocument(row, new org.bson.codecs.BsonDocumentCodec()).getByteBuffer.remaining().toLong).sum} BSON bytes, $elapsed ms end-to-end")
      val installed = pin
      assertEquals(installed.map(_.pin.version), Some("2"))
      assertEquals(raw(2), next.raw)
      val count = installations.get()
      assertEquals(otherUploads.commit(owner, attempt), committed)
      assertEquals(installations.get(), count)
      assertEquals(pin, installed)

      // Native archive + extent writes fit alone; adding the many metadata chunks exceeds the
      // shared document meter. The prepared object may exist on disk, but gets no extent name.
      val finalInput = request(source, 2, next ++ pi("u3", "u2", "user", "third", 3))
      val oversized = finalInput.copy(metadata = finalInput.metadata.copy(tags = List.tabulate(26)(i => s"tag-$i")))
      val beforeRefusal = (named, receipts, fixture.db.rows(MongoExtentRows.Objects.name))
      val puts = bytes.operations.count(_.isInstanceOf[ObservedImmutableBytes.Operation.Put])
      val refused = intercept[Throwable](storage.ingest(owner, oversized))
      assertEquals(StorageFailure.classOf(refused), Some(StorageFailureClass.UnitTooLarge))
      assertEquals((named, receipts, fixture.db.rows(MongoExtentRows.Objects.name)), beforeRefusal)
      assertEquals((other.session(owner, id).revision, raw(2), pin), (2, next.raw, installed))
      val unnamed = bytes.operations.count(_.isInstanceOf[ObservedImmutableBytes.Operation.Put]) - puts
      println(s"joined external ingest refusal: $unnamed physical preparations without new named objects")
    }}
  }}

  test("joined naming refuses when changing a superseded job's queue keys exceeds the entry budget") { MongoFixture { fixture =>
    val config = Fixtures.config().copy(indexingPolicy = indexing)
    val prepared = new MongoSearchAdmissionFixture(fixture, (_, _) => ())
    val storage = prepared.handle(config)
    prepared.start(storage, config, _ => ())
    val other = prepared.independent(config)
    val first = UploadFixtures.request(UploadFixtures.source(), 0, ArchiveStateFixtures.question).copy(
      metadata = Metadata("archive", None, None, None, None, None, "pi", None, None, None, Nil))
    val receipt = storage.ingest(owner, first)
    val id = receipt.sessionId
    def state = (
      other.session(owner, id).revision,
      prepared.search(other).read((_, _, heads) => heads.manifestHead(id.toString)),
      fixture.db.rows(JobDocs.collection.name),
      fixture.db.rows(Receipts.collection.name)
    )
    val before = state
    // Four metadata chunks; no transcript changes. The 47 credits cover the old
    // archive estimate and the switch, but not the superseded job's two changed keys.
    val bounds = UnitBounds(64, 47)
    val runtime = fixture.db.store(ServerSuite.Limits.copy(unitDocuments = bounds.documents, unitIndexEntries = bounds.indexEntries))
    val bounded = prepared.handle(runtime, config, Limits.production.copy(unit = bounds), UnitSeam.none)
    val next = first.copy(requestId = UUID.randomUUID(), expectedRevision = receipt.revision)
    val refused = intercept[Throwable](bounded.ingest(owner, next))
    assertEquals(StorageFailure.classOf(refused), Some(StorageFailureClass.UnitTooLarge))
    assertEquals(state, before)
  }}

  protected def fixture(run: (Store, (() => Unit) => Unit) => Unit): Unit = MongoFixture { fixture =>
    val config = Fixtures.config().copy(indexingPolicy = indexing)
    val hook = new AfterHeadWrite
    val prepared = new MongoSearchAdmissionFixture(fixture, (namespace, operation) =>
      if (namespace == SessionProjection.headsNamespace && operation == "installStage") hook.run())
    val storage = prepared.handle(config)
    prepared.start(storage, config, _ => ())
    val other = prepared.independent(config)
    val reader = prepared.search(other)
    run(new Store {
      val archive = storage
      val uploads = storage.uploads(config, UploadPolicy.production)
      val units = prepared.search(storage)
      def revisionAndAttemptCounts: (Long, Long) = other.reading { r =>
        (Revisions.collection.in(r).count(Query.all.filter, None), UploadRows.attempts.in(r).count(Query.all.filter, None))
      }
      def expire(attempt: UUID): Unit = storage.writing { w =>
        assert(UploadRows.attempts.in(w).update(Query.id(attempt.toString).filter,
          Doc("$set" -> Doc("expires" -> new BsonDateTime(w.now.toEpochMilli)))))
      }
      def read[A](work: Reader[A]): A = reader.readJoined { (native, _, pieces, heads) =>
        work(id => Sources.source(native.in(Sources.collection.name).get(id.toString).get).head, pieces, heads)
      }
      def readerAtBoundary(thread: Thread, inSnapshot: CountDownLatch): Unit = await(inSnapshot)
    }, hook.arm)
  }
}
