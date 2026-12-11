package manure.storage.mongodb

import cats.effect.IO
import manure.*
import manure.storage.*
import org.bson.{BsonDocument,RawBsonDocument}
import org.bson.codecs.BsonDocumentCodec
import ponygirls.mongodb.MongoStore
import scala.collection.mutable

private[mongodb] object MongoPayloadAdmission:
  import MetadataDocuments.*

  def limits(config: Limits): Limits = config.copy(
    maxFileBytes=config.maxFileBytes.min(MongoPayloads.MaximumFileBytes),
    maxFilesPerArtifact=config.maxFilesPerArtifact.min(MongoPayloads.MaximumManifestEntries),
    maxRequestBodyBytes=config.maxRequestBodyBytes.min(MongoPayloadRows.ManifestBytes))

  def artifact(a: Artifact,config: Limits,receiptCapacity: Long,valueCount: Long,shape: PayloadMetadataShape): Set[PayloadLimit] =
    val entries = a.manifest
    val stageCapacity = MongoPayloads.receiptCapacity(config)
    val receiptName = if stageCapacity == receiptCapacity then "receipt count" else "manifest receipt slots"
    val extras = Vector(Values -> valueCount,Passwords -> (if shape.password then 1L else 0L),EditingRows -> (if shape.editing then 1L else 0L))
    val extraDocuments = extras.iterator.map(_._2).sum
    val extraEntries = extras.iterator.map((docs,n) => docs.entries * n).sum
    // Receipts, grants and snapshots can leave in earlier bounded units. Once they are gone, deleteTail must
    // still remove the artifact and every value, edit, password and editing row in one unit.
    val tailDocuments = extraDocuments + 1 + shape.edits
    val tailEntries = extraEntries + Artifacts.entries + shape.edits * Edits.entries
    Vector(
      Option.when(MongoPayloads.manifestReceipts(entries) > stageCapacity)(PayloadLimit(receiptName,stageCapacity,"receipts")),
      Option.when(MongoPayloads.manifestPathCost(entries) > MongoPayloads.MaximumProjectionPathBytes)(
        PayloadLimit("search projection paths",MongoPayloads.MaximumProjectionPathBytes,"bytes")),
      Option.when(extraDocuments+1 > MongoStore.UnitDocuments)(UnitDocuments), // the copy cursor
      Option.when(extraEntries+1 > MongoStore.UnitIndexEntries)(UnitEntries),
      Option.when(tailDocuments > MongoStore.UnitDocuments)(TailDocuments),
      Option.when(tailEntries > MongoStore.UnitIndexEntries)(TailEntries)
    ).flatten.toSet

  private val DocumentSize = PayloadLimit("metadata document size",MongoStore.DocumentBytes,"BSON bytes")
  private val UnitDocuments = PayloadLimit("metadata page documents",MongoStore.UnitDocuments,"documents")
  private val UnitEntries = PayloadLimit("metadata page index entries",MongoStore.UnitIndexEntries,"index entries")
  private val TailDocuments = PayloadLimit("deletion tail documents",MongoStore.UnitDocuments,"documents")
  private val TailEntries = PayloadLimit("deletion tail index entries",MongoStore.UnitIndexEntries,"index entries")

  /** Use the serving BSON encoders on the same primary-key pages that contribute to the digest, without opening
    * a target writing unit. The payload envelope bounds the projection and leaves room for its finish receipts. */
  def digest(source: ExportView): IO[TransferDigest.Content] = IO.defer {
    val counts = mutable.Map.empty[PayloadLimit,mutable.Set[String]]
    val codec = new BsonDocumentCodec()
    def add(limit: PayloadLimit,id: String): Unit = { counts.getOrElseUpdate(limit,mutable.Set.empty).add(id); () }
    def check(id: String,row: BsonDocument): Unit =
      if new RawBsonDocument(row,codec).getByteBuffer.remaining() > MongoStore.DocumentBytes then add(DocumentSize,id)
    TransferDigest.read(source,{
      case TransferRow.ArtifactRow(a) => check(a.id,MetadataDocuments.artifact(a))
      case TransferRow.Extras(id,secret,state,values) =>
        secret.foreach(s => check(id,password(id,s)))
        state.foreach(e => check(id,editing(e)))
        values.foreach(v => check(id,value(id,v)))
      case TransferRow.EditRow(e) => check(e.artifactId,edit(e))
      case TransferRow.ReceiptRow(r) => check(r.artifactId,receipt(r))
      case TransferRow.SingleUse(g) => check(g.artifactId,oneTime(g))
      case TransferRow.Reusable(g) => check(g.artifactId,content(g))
      case _ => ()
    }).flatMap { result =>
      IO.raiseWhen(counts.nonEmpty)(PayloadLimit.refusal(counts.iterator.map((limit,ids) => (limit,ids.size.toLong)).toVector)).as(result)
    }
  }
