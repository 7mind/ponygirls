package manure.storage.mongodb

import cats.effect.IO
import com.mongodb.client.model.{Filters,Projections,Sorts}
import manure.*
import org.bson.conversions.Bson
import ponygirls.mongodb.{MongoLimits,Query,ReadUnit,Stored}
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import scala.util.control.NonFatal

private[mongodb] final class MongoMetadata(units: MongoUnits,search: WritingUnit => SearchTxn,projection: SearchProjection,
    capacity: Long,limits: MongoLimits,fileReceiptCapacity: Option[Long]) extends Metadata:
  override val uploadReceiptCapacity: Option[Long] = Some(capacity)
  def transaction[A](body: MetadataTxn => A): IO[A] = units.transaction { unit =>
    val tx = new MongoMetadataTxn(unit,search(unit),projection,limits,fileReceiptCapacity)
    val result = body(tx)
    tx.verify()
    result
  }
  def read[A](body: MetadataReads => A): IO[A] = units.read(unit => body(new MongoMetadataReads(unit.view,unit.accounts)))

private[mongodb] class MongoMetadataReads(view: ReadUnit,auth: AuthReads) extends MetadataReads:
  import MetadataDocuments.*
  def accounts: AuthReads = auth
  private val CatalogueBatch = 256
  protected def find[A](docs: Documents,id: String)(decode: Stored => A): Option[A] =
    view.in(docs.collection).get(exact(id)).map(row => decode(docs.stored(row)))
  protected def all[A](docs: Documents,query: Query)(decode: Stored => A): Vector[A] =
    view.in(docs.collection).all(query).map(row => decode(docs.stored(row)))
  def artifact(id: String): Option[Artifact] = find(Artifacts,id)(MetadataDocuments.artifact)
  private def following(after: Option[String],limit: Int): Query =
    after.fold(Query.all)(id => Query(Filters.gt("_id",exact(id)))).sorted(Sorts.ascending("_id")).limited(limit)
  def artifacts(after: Option[String],limit: Int): Vector[Artifact] =
    if limit <= 0 then Vector.empty else all(Artifacts,following(after,limit))(MetadataDocuments.artifact)
  def ids(after: Option[String],limit: Int): Vector[String] =
    if limit <= 0 then Vector.empty else all(Artifacts,following(after,limit).projected(Projections.include("_id")))(_.id)
  def due(after: Option[String],limit: Int,now: Double): Vector[String] = ids(after,limit)
  def catalogue(selection: CataloguePolicy.Selection): Vector[Artifact] =
    // The full manifests travel only for the chosen page. Keep one bounded batch plus the current top page.
    val batch = scala.collection.mutable.ArrayBuffer.empty[Artifact]
    var page = Vector.empty[Artifact]
    def select(): Unit =
      page = CataloguePolicy.select(page ++ batch,selection)
      batch.clear()
    view.in(Artifacts.collection).foreach(Query.all.projected(Projections.exclude(Manifest))) { row =>
      batch += MetadataDocuments.artifact(Artifacts.stored(row),"[]")
      if batch.size >= CatalogueBatch then select()
    }
    if batch.nonEmpty then select()
    page.map(a => artifact(a.id).getOrElse(throw new IllegalStateException("manure invariant: catalogue item disappeared inside its snapshot")))
  def externalPassword(id: String): Option[ExternalPasswordSecret] = find(Passwords,id)(password)
  def reservation: Long =
    var total = 0L
    view.in(Artifacts.collection).foreach(Query.all.projected(Projections.include(Reserved))) { row =>
      total = Math.addExact(total,Artifacts.stored(row).long(Reserved))
    }
    total
  def sessions(user: Option[String]): Long =
    val active = Filters.in(State,UploadState.Uploading.wire,UploadState.Publishing.wire)
    val filter = user.fold[Bson](active)(u => Filters.and(active,Filters.eq(Collections.Creator,exact(u))))
    view.in(Artifacts.collection).count(filter,None)
  protected def receiptsOf(id: String,path: String): Bson = Filters.and(forArtifact(id),Filters.eq(Path,exact(path)))
  def receipts(id: String,path: String): Vector[Receipt] =
    all(Receipts,Query(receiptsOf(id,path)).sorted(Sorts.ascending(Offset)))(receipt)
  override def receiptCount(a: Artifact): Long = countReceipts(a.id)
  protected def countReceipts(id: String): Long = view.in(Receipts.collection).count(forArtifact(id),None)
  def oneTime(hash: String): Option[OneTimeGrant] = find(OneTime,hash)(MetadataDocuments.oneTime)
  def content(hash: String): Option[ContentGrant] = find(Content,hash)(MetadataDocuments.content)
  def editing(id: String): Option[Editing] = find(EditingRows,id)(MetadataDocuments.editing)
  def values(id: String): Vector[ValueEntry] = all(Values,Query(forArtifact(id)).sorted(Sorts.ascending(Key)))(value)
  def edits(id: String,before: Option[Long],limit: Int): Vector[Edit] =
    Require(limit > 0,"bad-envelope")
    val filter = before.fold(forArtifact(id))(revision => Filters.and(forArtifact(id),Filters.lt(Revision,revision)))
    all(Edits,Query(filter).sorted(Sorts.descending(Revision)).limited(limit))(edit)

private final class MongoMetadataTxn(unit: WritingUnit,search: => SearchTxn,projection: SearchProjection,limits: MongoLimits,
    fileReceiptCapacity: Option[Long])
    extends MongoMetadataReads(unit.view,unit.accounts),MetadataTxn:
  import MetadataDocuments.*
  override val accounts: AuthTxn = unit.accounts
  private val writer = unit.view
  private val Part = 256
  private lazy val searchTxn = search
  private var failed = Option.empty[Throwable]
  def verify(): Unit = failed.foreach(throw _)
  // Admission can refuse a later write locally without aborting at the server. Keep that refusal even if
  // the callback catches it, so no successful prefix of a compound change can commit.
  private def compound[A](work: => A): A =
    verify()
    try work
    catch case NonFatal(error) =>
      failed = Some(error)
      throw error
  private def hasArtifact(id: String): Boolean =
    writer.in(Artifacts.collection).first(Query.id(exact(id)).projected(Projections.include("_id"))).nonEmpty
  private def requireArtifact(id: String): Unit = Require(hasArtifact(id),"not-found")
  def put(a: Artifact): Unit = compound {
    Artifacts.put(writer,MetadataDocuments.artifact(a))
    projection.put(searchTxn,a)
  }
  def delete(id: String): Boolean =
    if !hasArtifact(id) then false
    else compound {
      if revoke(forArtifact(id)) then true
      else
        projection.remove(searchTxn,id)
        if Snapshots.removePart(writer,Query(forArtifact(id)),Part) then true
        else deleteTail(id)
    }
  private def deleteTail(id: String): Boolean =
    val filter = forArtifact(id)
    val receipts = countReceipts(id)
    val children = Vector(Receipts -> receipts) ++ Vector(Values,Edits).map(d => d -> writer.in(d.collection).count(filter,None))
    val key = exact(id)
    val singles = Artifacts +: Vector(Passwords,EditingRows).filter(d => writer.in(d.collection).get(key).nonEmpty)
    val documents = children.iterator.map(_._2).sum + singles.size
    val entries = children.iterator.map((d,count) => d.entries * count).sum + singles.iterator.map(_.entries).sum
    val earlierWrites = writer.wrote
    val page = math.min(Part.toLong,math.min(limits.unitDocuments.toLong,limits.unitIndexEntries / Receipts.entries)).toInt
    // Reserve the entire tail in the runtime's remaining budget, including earlier grant, search and snapshot work.
    // Without receipts, 20,000 edits, 256 values and three single documents account for at most 20,259 documents
    // and 40,516 index entries: below MongoLimits.production (25,000 and 100,000).
    val fits = try
      writer.admit(documents,entries)
      true
    catch
      case e: StorageFailure if e.failureClass == StorageFailureClass.UnitTooLarge && (earlierWrites || receipts > 0 && page > 0) => false
    if fits then
      children.foreach { (d,count) => if count > 0 then writer.in(d.collection).deleteAll(filter) }
      singles.foreach(d => writer.in(d.collection).delete(key))
      false
    else
      // End earlier cleanup before paging receipts in a unit of their own. Even the last page leaves the
      // artifact in place; a repeated delete after interruption still removes the remaining rows.
      if !earlierWrites then Receipts.removePart(writer,Query(filter),page)
      true
  def putExternalPassword(id: String,secret: Option[ExternalPasswordSecret]): Unit = secret match
    case Some(found) => requireArtifact(id); Passwords.put(writer,password(id,found))
    case None => Passwords.delete(writer,exact(id))
  def putEditing(e: Editing): Unit =
    requireArtifact(e.artifactId)
    EditingRows.put(writer,MetadataDocuments.editing(e))
  def putEdit(e: Edit): Unit =
    requireArtifact(e.artifactId)
    Require(writer.in(Edits.collection).get(key(e.artifactId,e.revision.toString)).isEmpty,"unavailable")
    compound {
      Edits.insert(writer,edit(e))
      e.change.remove.foreach(k => Values.delete(writer,key(e.artifactId,k)))
      e.change.set.foreach(entry => Values.put(writer,value(e.artifactId,entry)))
    }
  def putReceipt(r: Receipt): Unit =
    val rows = writer.in(Receipts.collection)
    Require(hasArtifact(r.artifactId) && rows.get(receiptKey(r.artifactId,r.path,r.offset)).isEmpty,"chunk-conflict")
    // Several chunk sizes may have been used across restarts. The file size alone then does not bound its receipts.
    fileReceiptCapacity.foreach { capacity =>
      Require(rows.count(receiptsOf(r.artifactId,r.path),None) < capacity,manure.Artifacts.RestartUploadRequired)
    }
    Receipts.insert(writer,receipt(r))
  def deleteReceipt(id: String,path: String,offset: Long): Unit = Receipts.delete(writer,receiptKey(id,path,offset))
  def clearReceipts(id: String): Unit = Receipts.clear(writer,forArtifact(id))
  def putOneTime(g: OneTimeGrant): Unit =
    requireArtifact(g.artifactId)
    OneTime.put(writer,MetadataDocuments.oneTime(g))
  def putContent(g: ContentGrant): Unit =
    Require(hasArtifact(g.artifactId) && writer.in(Content.collection).get(exact(g.hash)).isEmpty,"grant-invalid")
    Content.insert(writer,MetadataDocuments.content(g))
  def deleteContent(hash: String): Unit = Content.delete(writer,exact(hash))
  def trimContent(id: String,max: Int,newestHash: String): Unit =
    Require(max > 0,"bad-envelope")
    val filter = Filters.and(forArtifact(id),Filters.ne("_id",exact(newestHash)))
    val query = Query(filter).sorted(Sorts.descending(Created,"_id")).skipping(max - 1).projected(Projections.include("_id"))
    val rows = writer.in(Content.collection)
    val n = rows.count(filter,None) - (max - 1).toLong
    if n > 0 then
      writer.admit(n,Math.multiplyExact(n,Content.entries))
      val hashes = rows.all(query).map(Content.stored(_).id)
      rows.deleteAll(Filters.in("_id",hashes*))
  private def revoke(filter: Bson): Boolean =
    val query = Query(filter)
    OneTime.removePart(writer,query,Part) || Content.removePart(writer,query,Part)
  def revokeArtifact(id: String): Boolean = compound(revoke(forArtifact(id)))
  def revokeCredential(user: String,token: String): Boolean = compound(revoke(Filters.and(Filters.eq(User,exact(user)),Filters.eq(Token,exact(token)))))
  def sweepGrants(now: Double): Boolean = compound(revoke(Filters.lte(Expires,now)))
