package manure.storage.mongodb

import com.mongodb.client.model.{Filters,Indexes,Projections,Sorts}
import java.util.Base64
import manure.*
import org.bson.{BsonDocument,BsonValue}
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc,Index,MongoStore,Query,Stored,WriteUnit}

private[mongodb] final class Documents(val collection: String,indexes: Vector[Index]):
  val entries: Long = indexes.size.toLong + 1
  def prepare(store: MongoStore): Unit = store.direct.ensure(collection,indexes)
  def stored(row: BsonDocument): Stored = Stored(collection,row)
  def put(unit: WriteUnit,row: BsonDocument): Unit =
    unit.admit(1,entries)
    unit.in(collection).put(row)
  def insert(unit: WriteUnit,row: BsonDocument): Unit =
    unit.admit(1,entries)
    unit.in(collection).insert(row)
  def delete(unit: WriteUnit,id: String): Unit =
    if unit.in(collection).get(id).nonEmpty then
      unit.admit(1,entries)
      unit.in(collection).delete(id)
  def clear(unit: WriteUnit,filter: Bson): Unit =
    val rows = unit.in(collection)
    val count = rows.count(filter,None)
    if count > 0 then
      unit.admit(count,Math.multiplyExact(count,entries))
      rows.deleteAll(filter)
  def removePart(unit: WriteUnit,query: Query,limit: Int): Boolean =
    val rows = unit.in(collection)
    val chosen = rows.all(query.sorted(Sorts.ascending("_id")).projected(Projections.include("_id")).limited(limit + 1))
    val ids = chosen.take(limit).map(stored(_).id)
    if ids.nonEmpty then
      unit.admit(ids.size,ids.size * entries)
      rows.deleteAll(Filters.in("_id",ids*))
    chosen.size > limit

private[mongodb] object MetadataDocuments:
  val ArtifactId = "artifact"
  val Manifest = "manifest"
  val State = "state"
  val Reserved = "reserved"
  val Expires = "expires"
  val Created = "created"
  val User = "user"
  val Token = "token"
  val Path = "path"
  val Offset = "offset"
  val Revision = "revision"
  val Key = "key"
  val Version = "version"
  val Metadata = "metadata"

  private def index(name: String,fields: String*): Index = Index(name,Indexes.ascending(fields*),false)
  val Artifacts = new Documents(Collections.Artifacts,Vector(index(Collections.Creator,Collections.Creator)))
  val Receipts = new Documents("manure_receipts",Vector(index("artifact_path_offset",ArtifactId,Path,Offset)))
  val Passwords = new Documents("manure_external_passwords",Vector.empty)
  val EditingRows = new Documents("manure_editing",Vector.empty)
  val Values = new Documents("manure_values",Vector(index("artifact_key",ArtifactId,Key)))
  val Edits = new Documents(Collections.Edits,Vector(index("artifact_revision",ArtifactId,Revision)))
  val OneTime = new Documents("manure_one_time_grants",Vector(index(ArtifactId,ArtifactId),index("credential",User,Token),index(Expires,Expires)))
  val Content = new Documents("manure_content_grants",Vector(Index("artifact_created",Indexes.compoundIndex(
    Indexes.ascending(ArtifactId),Indexes.descending(Created,"_id")),false),index("credential",User,Token),index(Expires,Expires)))
  val Snapshots = new Documents("manure_search_versions",Vector(index(ArtifactId,ArtifactId)))
  val All = Vector(Artifacts,Receipts,Passwords,EditingRows,Values,Edits,OneTime,Content,Snapshots)
  def prepare(store: MongoStore): Unit = All.foreach(_.prepare(store))

  def exact(value: String): String = { Exact.utf8(value); value }
  def text(value: String): BsonValue = Doc.text(exact(value))
  def optional(value: Option[String]): BsonValue = Doc.optional(value)(text)
  def bits(value: Double): BsonValue = Doc.long(java.lang.Double.doubleToRawLongBits(value))
  def time(value: Long): Double = java.lang.Double.longBitsToDouble(value)
  def key(parts: String*): String = parts.iterator.map(p => Base64.getUrlEncoder.withoutPadding().encodeToString(Exact.utf8(p))).mkString("/")
  def forArtifact(id: String): Bson = Filters.eq(ArtifactId,exact(id))
  private def child(id: String,row: String,fields: (String,BsonValue)*): BsonDocument =
    Doc((Vector("_id" -> text(row),ArtifactId -> text(id)) ++ fields)*)

  def artifact(a: Artifact): BsonDocument = Doc(
    "_id" -> text(a.id),"name" -> text(a.name),"kind" -> text(a.kind.wire),"visibility" -> text(a.visibility.wire),
    Collections.Creator -> text(a.createdByUser),"creatorToken" -> text(a.createdByToken),"createdAt" -> text(a.createdAt),Created -> bits(a.createdAtSeconds),
    "expiresAt" -> optional(a.expiresAt),Expires -> Doc.optional(a.expiresAtSeconds)(bits),State -> text(a.state.wire),"total" -> Doc.long(a.totalBytes),
    "files" -> Doc.long(a.fileCount),Reserved -> Doc.long(a.reservedBytes),"passwordHash" -> optional(a.externalPasswordHash),
    "activity" -> bits(a.lastActivityAt),Manifest -> text(a.manifestJson),"tags" -> Doc.array(a.tags.map(text)),
    "hostname" -> optional(a.hostname),"project" -> optional(a.projectPath))
  def artifact(a: Stored,manifest: String): Artifact = Artifact(a.id,a.text("name"),ArtifactKind.parse(a.text("kind")),Visibility.parse(a.text("visibility")),
    a.text(Collections.Creator),a.text("creatorToken"),a.text("createdAt"),time(a.long(Created)),a.textOption("expiresAt"),a.longOption(Expires).map(time),
    UploadState.parse(a.text(State)),a.long("total"),a.long("files"),a.long(Reserved),a.textOption("passwordHash"),time(a.long("activity")),manifest,
    a.texts("tags"),a.textOption("hostname"),a.textOption("project"))
  def artifact(a: Stored): Artifact = artifact(a,a.text(Manifest))

  def receiptKey(id: String,path: String,offset: Long): String = key(id,path,offset.toString)
  def receipt(r: Receipt): BsonDocument = child(r.artifactId,receiptKey(r.artifactId,r.path,r.offset),Path -> text(r.path),
    Offset -> Doc.long(r.offset),"length" -> Doc.long(r.length),"digest" -> text(r.sha256))
  def receipt(r: Stored): Receipt = Receipt(r.text(ArtifactId),r.text(Path),r.long(Offset),r.long("length"),r.text("digest"))

  def oneTime(g: OneTimeGrant): BsonDocument = child(g.artifactId,g.hash,"principal" -> text(g.principal),Expires -> Doc.double(g.expiresAt),
    "used" -> Doc.flag(g.used),User -> optional(g.userId),Token -> optional(g.tokenId),"tokenDigest" -> optional(g.tokenDigest))
  def oneTime(g: Stored): OneTimeGrant = OneTimeGrant(g.id,g.text(ArtifactId),g.text("principal"),g.double(Expires),g.flag("used"),
    g.textOption(User),g.textOption(Token),g.textOption("tokenDigest"))
  def content(g: ContentGrant): BsonDocument = child(g.artifactId,g.hash,Expires -> Doc.double(g.expiresAt),Created -> Doc.double(g.createdAt),
    User -> optional(g.userId),Token -> optional(g.tokenId),"tokenDigest" -> optional(g.tokenDigest),"passwordHash" -> optional(g.passwordHash))
  def content(g: Stored): ContentGrant = ContentGrant(g.id,g.text(ArtifactId),g.double(Expires),g.double(Created),g.textOption(User),g.textOption(Token),
    g.textOption("tokenDigest"),g.textOption("passwordHash"))

  def password(id: String,secret: ExternalPasswordSecret): BsonDocument = Doc("_id" -> text(id),"password" -> text(secret.reveal))
  def password(r: Stored): ExternalPasswordSecret = ExternalPasswordSecret(r.text("password"))
  def editing(e: Editing): BsonDocument = Doc("_id" -> text(e.artifactId),"editable" -> Doc.flag(e.editable),Revision -> Doc.long(e.revision),
    "updated" -> Doc.optional(e.updatedAt)(bits),"history" -> Doc.long(e.historyBytes))
  def editing(e: Stored): Editing = Editing(e.id,e.flag("editable"),e.long(Revision),e.longOption("updated").map(time),e.long("history"))
  def edit(e: Edit): BsonDocument = child(e.artifactId,key(e.artifactId,e.revision.toString),Revision -> Doc.long(e.revision),Created -> bits(e.createdAt),
    Collections.Author -> optional(e.author),"change" -> text(EditRules.encode(e.change)))
  def edit(e: Stored): Edit = Edit(e.text(ArtifactId),e.long(Revision),time(e.long(Created)),e.textOption(Collections.Author),EditRules.decode(e.text("change")))
  def value(id: String,e: ValueEntry): BsonDocument = child(id,key(id,e.key),Key -> text(e.key),"json" -> text(e.json))
  def value(e: Stored): ValueEntry = ValueEntry(e.text(Key),e.text("json"))
  def snapshot(id: String,version: String,metadata: String): BsonDocument = child(id,key(id,version),Version -> text(version),Metadata -> text(metadata))
