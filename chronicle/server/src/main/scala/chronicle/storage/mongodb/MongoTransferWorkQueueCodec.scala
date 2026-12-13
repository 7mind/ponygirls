package chronicle.storage.mongodb

import chronicle.{DomainError, IndexingStage, Wire}
import chronicle.api.{CollectorProgressUpdate, JobState as ProductState}
import chronicle.storage.transfer.{Manifest, Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import java.time.Instant
import org.bson.{BsonDocument, RawBsonDocument}
import org.bson.codecs.BsonDocumentCodec
import ponygirls.mongodb.{Doc, WriteUnit}

/** Admission and insertion share the product encoders; no source field is kept separately for readback. */
private[mongodb] object MongoTransferWorkQueueCodec {
  // The route limits the body to 64 KiB and validates the only variable strings: the ASCII collector id and error
  // code, and an ISO instant. Re-encoding drops unknown members and uses bounded decimal/string forms for numbers
  // and a fixed set of fields; its canonical form is well below the body limit. Leave room also for direct store
  // callers while keeping a whole report inside the 24 MiB decode budget. No blocked reports are admitted.
  val JobBytes = 32 * 1024
  val ReportCanonicalBytes = 128 * 1024
  val ReportBytes = ReportCanonicalBytes + 8 * 1024
  val LocatorBytes = 4096
  // BSON of one string `_id`: length/terminator, element tag, cstring key, string length/terminator.
  val LocatorBsonOverhead = 15
  /** BSON is charged before the point read. The separate collector charge includes parsing, re-encoding, both
    * canonical byte vectors and framing: a 1,048,646-byte BSON fixture allocated about 103 MB cumulatively on the
    * read thread, not 16 MiB. Use 160 times BSON with margin, and admit a smaller inline value. */
  def decodeCharge(kind: Kind, bsonBytes: Long): Long = 4096L + (if (kind == Kind.Collector) 160L else 16L) * bsonBytes

  final class Insertion private[MongoTransferWorkQueueCodec] (collection: Collection, document: BsonDocument, val bsonBytes: Int) {
    def documents: Long = 1L
    def indexEntries: Long = collection.entries.toLong
    def largestDocument: Long = bsonBytes.toLong
    /** Unit admission (including this cost, scratch deletes, journal and fence) belongs to the caller. */
    def write(unit: WriteUnit): Unit = collection.in(unit).insert(document)
  }

  def refuse(code: Refusal, key: Key): Nothing = throw TransferFailure(code, Some(key.kind), Some(rangeOf(key)))
  private def check(ok: Boolean, code: Refusal, key: Key): Unit = if (!ok) refuse(code, key)
  private def exact(at: Instant, code: Refusal, key: Key): Long = {
    val micros = try Doc.micros(at) catch { case _: ArithmeticException => refuse(code, key) }
    check(Doc.ofMicros(micros) == at, code, key)
    micros
  }
  private def insertion(collection: Collection, doc: BsonDocument, max: Int, key: Key): Insertion = {
    val bytes = new RawBsonDocument(doc, new BsonDocumentCodec()).getByteBuffer.remaining()
    check(bytes <= max, Refusal.Limit, key)
    new Insertion(collection, doc, bytes)
  }

  def job(held: StoredJob): Record.Job = {
    val k = Key(Kind.Job, Vector(Part.Id(held.id)))
    val state = held.state match {
      case ProductState.Queued => JobState.Queued
      case ProductState.Failed => JobState.Failed
      case ProductState.Complete => JobState.Complete
      case ProductState.Running => refuse(Refusal.LiveWork, k)
    }
    check(state == JobState.Queued || held.until.isEmpty, Refusal.InvalidRecord, k)
    Record.Job(held.id, RevisionId(held.source, held.revision), held.profile, held.run, state, held.attempts,
      held.fence, held.until, held.error, held.failureStage.map(_.toString), held.completed, held.total, held.retryEpoch,
      held.consecutive, None, held.indexingEpoch, held.waitingSince, held.bulk)
  }

  /** `source` must be the closed kind-18 link of `row.revision`, not a current claim or target lookup. */
  def prepareJob(row: Record.Job, source: Record.Source): Insertion = {
    check(source.session == row.revision.session, Refusal.MissingLink, key(row))
    prepareJob(row, source.owner, source.tombstone)
  }
  /** Promotion has already consumed the source row; project its immutable owner from the native source. */
  def prepareJob(row: Record.Job, owner: String, tombstone: Boolean): Insertion = {
    val k = key(row)
    check(!tombstone, Refusal.MissingLink, k)
    check(row.transientRange.isEmpty, Refusal.UnrepresentableStaging, k)
    check(row.state == JobState.Queued || row.holdUntil.isEmpty, Refusal.InvalidRecord, k)
    row.holdUntil.foreach { at =>
      // Both claim orders judge a hold inclusively at the server's whole-millisecond reading plus one µs.
      // Only a hold ending exactly there could enter either order before its absolute end.
      check(Math.floorMod(exact(at, Refusal.QueuePrecision, k), 1000L) != 1L, Refusal.QueuePrecision, k)
    }
    row.waitingSince.foreach(at => check(exact(at, Refusal.QueuePrecision, k) != Long.MaxValue, Refusal.QueuePrecision, k))
    check(row.error.forall(_.length <= JobDocs.ErrorChars), Refusal.Limit, k)
    check(utf8(owner).size <= LocatorBytes && utf8(row.profile).size <= LocatorBytes, Refusal.Limit, k)
    val stage = row.failureStage.map(name => IndexingStage.values.find(_.toString == name).getOrElse(refuse(Refusal.UnrepresentableStaging, k)))
    // targetEpoch is only copied out of a fresh take (which overwrites it); a non-Running document has no claim authority.
    val state = row.state match {
      case JobState.Queued => ProductState.Queued
      case JobState.Failed => ProductState.Failed
      case JobState.Complete => ProductState.Complete
    }
    val doc = JobDocs.insertionDocument(StoredJob(row.job, row.revision.session, owner, row.revision.revision,
      row.profile, state, row.fence, row.run, row.attempts, row.holdUntil, row.error, stage, row.completedWindows,
      row.totalWindows, row.indexingEpoch, 0L, row.waitingSince, row.bulk, row.transientFailures, row.retryEpoch))
    check(encode(job(JobDocs.job(doc))) == encode(row), Refusal.InvalidRecord, k)
    insertion(JobDocs.collection, doc, JobBytes, k)
  }

  private def canonicalReport(json: Json, decoded: CollectorProgressUpdate, k: Key): Json = {
    // These are the only unbounded strings in the codec. UTF-16 units give a lower bound before rendering.
    val text = decoded.collectorId.length.toLong + decoded.startedAt.length + decoded.error.fold(0)(_.length)
    check(text <= ReportCanonicalBytes, Refusal.Limit, k)
    val product = Collectors.reportJson(decoded)
    // Check structure before canonicalizing untrusted numbers: for example `1e1000000000` must not expand.
    check(json == product, Refusal.UnrepresentableStaging, k)
    val rendered = canonicalJson(product)
    check(rendered.size <= ReportCanonicalBytes, Refusal.Limit, k)
    check(canonicalJson(json) == rendered, Refusal.UnrepresentableStaging, k)
    product
  }

  def collector(owner: String, collectorId: String, document: BsonDocument): Record.Collector = {
    val k = Key(Kind.Collector, Vector(Part.Text(owner), Part.Text(collectorId)))
    val ((report, received), raw) = Collectors.checked(owner, document)
    check(report.collectorId == collectorId, Refusal.InvalidRecord, k)
    Record.Collector(owner, collectorId, report.sequence, Value.SemanticJson(canonicalReport(raw, report, k)), received)
  }

  def collectorLocator(row: Record.Collector): String = {
    val id = Collectors.id(row.owner, row.collector)
    check(utf8(id).size + LocatorBsonOverhead <= LocatorBytes, Refusal.Limit, key(row))
    id
  }

  def prepareCollector(row: Record.Collector): Insertion = {
    val k = key(row)
    collectorLocator(row)
    exact(row.receivedAt, Refusal.UnrepresentableStaging, k)
    val json = row.report match {
      case Value.SemanticJson(json) => json
      case Value.Blocked(ValueForm.SemanticJson, _) => refuse(Refusal.Limit, k)
      case _ => refuse(Refusal.InvalidRecord, k)
    }
    val decoded = try Wire.decode(CollectorProgressUpdate.codecJson, json)
      catch { case _: DomainError => refuse(Refusal.UnrepresentableStaging, k) }
    check(decoded.collectorId == row.collector && decoded.sequence == row.sequence, Refusal.InvalidRecord, k)
    canonicalReport(json, decoded, k)
    val doc = Collectors.insertionDocument(row.owner, decoded, row.receivedAt)
    val result = insertion(Collectors.collection, doc, ReportBytes, k)
    check(encode(collector(row.owner, row.collector, doc)) == encode(row), Refusal.InvalidRecord, k)
    result
  }
}
