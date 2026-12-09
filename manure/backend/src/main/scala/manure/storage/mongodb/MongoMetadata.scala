package manure.storage.mongodb

import cats.effect.IO
import com.mongodb.client.model.{Filters,Projections,Sorts}
import manure.*
import org.bson.conversions.Bson
import ponygirls.mongodb.{Query,ReadUnit,Stored}

private[mongodb] final class MongoMetadata(units: MongoUnits,search: WritingUnit => SearchTxn,projection: SearchProjection) extends Metadata:
  def transaction[A](body: MetadataTxn => A): IO[A] = units.transaction(unit => body(new MongoMetadataTxn(unit,search(unit),projection)))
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
    Require(limit > 0 && limit <= 10000,"bad-envelope")
    after.fold(Query.all)(id => Query(Filters.gt("_id",exact(id)))).sorted(Sorts.ascending("_id")).limited(limit)
  def artifacts(after: Option[String],limit: Int): Vector[Artifact] = all(Artifacts,following(after,limit))(MetadataDocuments.artifact)
  def ids(after: Option[String],limit: Int): Vector[String] = all(Artifacts,following(after,limit).projected(Projections.include("_id")))(_.id)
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
  def receipts(id: String,path: String): Vector[Receipt] =
    all(Receipts,Query(Filters.and(forArtifact(id),Filters.eq(Path,exact(path)))).sorted(Sorts.ascending(Offset)))(receipt)
  def oneTime(hash: String): Option[OneTimeGrant] = find(OneTime,hash)(MetadataDocuments.oneTime)
  def content(hash: String): Option[ContentGrant] = find(Content,hash)(MetadataDocuments.content)
  def editing(id: String): Option[Editing] = find(EditingRows,id)(MetadataDocuments.editing)
  def values(id: String): Vector[ValueEntry] = all(Values,Query(forArtifact(id)).sorted(Sorts.ascending(Key)))(value)
  def edits(id: String,before: Option[Long],limit: Int): Vector[Edit] =
    Require(limit > 0,"bad-envelope")
    val filter = before.fold(forArtifact(id))(revision => Filters.and(forArtifact(id),Filters.lt(Revision,revision)))
    all(Edits,Query(filter).sorted(Sorts.descending(Revision)).limited(limit))(edit)

private final class MongoMetadataTxn(unit: WritingUnit,search: SearchTxn,projection: SearchProjection)
    extends MongoMetadataReads(unit.view,unit.accounts),MetadataTxn:
  import MetadataDocuments.*
  override val accounts: AuthTxn = unit.accounts
  private val writer = unit.view
  private val Part = 256
  private def requireArtifact(id: String): Unit =
    Require(writer.in(Artifacts.collection).first(Query.id(exact(id)).projected(Projections.include("_id"))).nonEmpty,"not-found")
  def put(a: Artifact): Unit =
    Artifacts.put(writer,MetadataDocuments.artifact(a))
    projection.put(search,a)
  def delete(id: String): Boolean =
    if revokeArtifact(id) then true
    else
      projection.remove(search,id)
      if Snapshots.removePart(writer,Query(forArtifact(id)),Part) then true
      else
        clearReceipts(id)
        Passwords.delete(writer,exact(id))
        EditingRows.delete(writer,exact(id))
        Values.clear(writer,forArtifact(id))
        Edits.clear(writer,forArtifact(id))
        Artifacts.delete(writer,exact(id))
        false
  def putExternalPassword(id: String,secret: Option[ExternalPasswordSecret]): Unit = secret match
    case Some(found) => requireArtifact(id); Passwords.put(writer,password(id,found))
    case None => Passwords.delete(writer,exact(id))
  def putEditing(e: Editing): Unit =
    requireArtifact(e.artifactId)
    EditingRows.put(writer,MetadataDocuments.editing(e))
  def putEdit(e: Edit): Unit =
    requireArtifact(e.artifactId)
    Require(writer.in(Edits.collection).get(key(e.artifactId,e.revision.toString)).isEmpty,"unavailable")
    Edits.insert(writer,edit(e))
    e.change.remove.foreach(k => Values.delete(writer,key(e.artifactId,k)))
    e.change.set.foreach(entry => Values.put(writer,value(e.artifactId,entry)))
  def putReceipt(r: Receipt): Unit =
    Require(writer.in(Artifacts.collection).first(Query.id(exact(r.artifactId)).projected(Projections.include("_id"))).nonEmpty &&
      writer.in(Receipts.collection).get(receiptKey(r.artifactId,r.path,r.offset)).isEmpty,"chunk-conflict")
    Receipts.insert(writer,receipt(r))
  def deleteReceipt(id: String,path: String,offset: Long): Unit = Receipts.delete(writer,receiptKey(id,path,offset))
  def clearReceipts(id: String): Unit = Receipts.clear(writer,forArtifact(id))
  def putOneTime(g: OneTimeGrant): Unit =
    requireArtifact(g.artifactId)
    OneTime.put(writer,MetadataDocuments.oneTime(g))
  def putContent(g: ContentGrant): Unit =
    requireArtifact(g.artifactId)
    Require(writer.in(Content.collection).get(exact(g.hash)).isEmpty,"grant-invalid")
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
  def revokeArtifact(id: String): Boolean = revoke(forArtifact(id))
  def revokeCredential(user: String,token: String): Boolean = revoke(Filters.and(Filters.eq(User,exact(user)),Filters.eq(Token,exact(token))))
  def sweepGrants(now: Double): Boolean = revoke(Filters.lte(Expires,now))
