package manure.storage.clickhouse

import cats.effect.IO
import manure.*
import ponygirls.clickhouse.{KeyRange,Parameter,Row,SnapshotQuery,SnapshotTable}

private[clickhouse] final class ClickHouseMetadata(units: ClickHouseUnits,project: SearchProjection,search: WritingUnit => SearchTxn) extends Metadata:
  override val uploadReceiptCapacity: Option[Long] = Some(UnitBound.Engine.receiptsPerArtifact)
  def transaction[A](body: MetadataTxn => A): IO[A] = units.transaction(unit => body(new MetadataWriting(unit,project,() => search(unit))))
  def read[A](body: MetadataReads => A): IO[A] = units.read(unit => body(new MetadataReading(unit.rows,unit.accounts)))

private[clickhouse] class MetadataReading(protected val rows: UnitRows,held: => AuthReads) extends MetadataReads:
  import ManureKinds.{Artifact as Artifacts,Manifest as Manifests,Receipt as Receipts,Editing as EditState,Edit as Edits,*}
  import MetadataRows.{given,*}

  def accounts: AuthReads = held
  protected val ScanPage = 256
  private val KeyPage = 8192
  protected def range(kind: String,prefix: String,after: Option[String],limit: Int,reverse: Boolean): Vector[Row] =
    if limit <= 0 then Vector.empty else rows.range(KeyRange(kind,prefix,after,limit,reverse))
  protected def scan(kind: String,prefix: String): Iterator[Row] =
    Iterator.unfold(Option(Option.empty[String])) { cursor => cursor.flatMap { after =>
      val page = range(kind,prefix,after,ScanPage,false)
      Option.when(page.nonEmpty)(page -> Option.when(page.size == ScanPage)(page.lastOption.map(_.key)))
    }}.flatten
  protected def select[A](kind: String,start: String,sql: String,parameters: List[(String,Parameter)])(decode: ponygirls.clickhouse.Record => A): Vector[A] =
    rows.select(SnapshotQuery(sql,List(SnapshotTable("current_rows",kind,start)),parameters))(decode)
  // Key-only reads for cleanup; edit bodies and manifests may be much bigger than their keys.
  protected def keys(kind: String,start: String,after: Option[String],limit: Int): Vector[String] =
    if limit <= 0 then Vector.empty
    else
      val bound = after.toList.map(key => "after" -> Parameter.Text(key))
      val where = if after.isDefined then " WHERE key > {after:String}" else ""
      select(kind,start,s"SELECT key FROM current_rows$where ORDER BY key LIMIT {limit:UInt64}",
        ("limit" -> Parameter.Whole(limit.toLong)) :: bound)(_.text("key"))
  protected def allKeys(kind: String,start: String): Iterator[String] =
    Iterator.unfold(Option(Option.empty[String])) { cursor => cursor.flatMap { after =>
      val page = keys(kind,start,after,KeyPage)
      Option.when(page.nonEmpty)(page -> Option.when(page.size == KeyPage)(page.lastOption))
    }}.flatten
  private def artifactsFor(ids: Vector[String]): Vector[Artifact] =
    val headings = rows.all(ids.map(Artifacts -> _))
    val manifests = rows.all(ids.map(Manifests -> _))
    ids.indices.map { i =>
      val a = headings(i).map(decode[Artifact]).getOrElse(throw new IllegalStateException("missing ClickHouse artifact header"))
      a.copy(manifestJson = manifestBody(manifests(i)))
    }.toVector
  private def manifestBody(row: Option[Row]): String = row.map(_.body).getOrElse(throw new IllegalStateException("missing ClickHouse artifact manifest"))
  def artifact(id: String): Option[Artifact] =
    val found = rows.all(Vector(Artifacts -> id,Manifests -> id))
    found.head.map(decode[Artifact]).map(a => a.copy(manifestJson = manifestBody(found(1))))
  def artifacts(after: Option[String],limit: Int): Vector[Artifact] = artifactsFor(ids(after,limit))
  def ids(after: Option[String],limit: Int): Vector[String] = keys(Artifacts,"",after,limit)
  def due(after: Option[String],limit: Int,now: Double): Vector[String] = ids(after,limit)
  def catalogue(selection: CataloguePolicy.Selection): Vector[Artifact] =
    val listings = scan(Listed,"").map(decode[Artifact]).toVector
    artifactsFor(CataloguePolicy.select(listings,selection).map(_.id))
  def externalPassword(id: String): Option[ExternalPasswordSecret] = rows.get(Password,id).map(row => ExternalPasswordSecret(row.body))
  def reservation: Long = select(Listed,"","SELECT sum(n1) AS bytes FROM current_rows",Nil)(_.whole("bytes")).head
  def sessions(user: Option[String]): Long =
    val ready = "ready" -> Parameter.Text(UploadState.Ready.wire)
    user match
      case None => select(Listed,"","SELECT count() AS sessions FROM current_rows WHERE s1 != {ready:String}",List(ready))(_.whole("sessions")).head
      case Some(owner) =>
        val query = s"SELECT a1[${CreatorCheck.Creator}] AS owner, count() AS sessions FROM current_rows WHERE s1 != {ready:String} AND s2 = {digest:String} GROUP BY owner"
        select(Listed,"",query,List(ready,"digest" -> Parameter.Text(digest(owner))))(r => (r.text("owner"),r.whole("sessions")))
          .collectFirst { case (`owner`,count) => count }.getOrElse(0L)
  def receipts(id: String,path: String): Vector[Receipt] =
    scan(Receipts,receiptPathPrefix(id,path)).map(decode[Receipt]).filter(r => r.artifactId == id && r.path == path).toVector
  override def uploadReceipts(a: Artifact): Vector[Receipt] =
    scan(Receipts,receiptArtifactPrefix(a.id)).map(decode[Receipt]).toVector
  override def receiptCount(a: Artifact): Long = countReceipts(a.id)
  protected def countReceipts(id: String): Long =
    select(Receipts,receiptArtifactPrefix(id),"SELECT count() AS receipts FROM current_rows",Nil)(_.whole("receipts")).head
  def oneTime(hash: String): Option[OneTimeGrant] = rows.get(Onetime,hash).map(decode[OneTimeGrant])
  def content(hash: String): Option[ContentGrant] = rows.get(Content,hash).map(decode[ContentGrant])
  def editing(id: String): Option[Editing] = rows.get(EditState,id).map(decode[Editing])
  def values(id: String): Vector[ValueEntry] = scan(Value,prefix(id)).map(decode[ValueEntry]).toVector
  def edits(id: String,before: Option[Long],limit: Int): Vector[Edit] =
    Require(limit > 0,"bad-envelope")
    val start = prefix(id)
    Iterator.unfold((before.map(editKey(id,_)),limit)) { (after,left) =>
      val n = left.min(ScanPage)
      val page = range(Edits,start,after,n,true)
      Option.when(page.nonEmpty)(page -> (page.lastOption.map(_.key),if page.size < n then 0 else left - page.size))
    }.flatten.map(decode[Edit]).toVector

private[clickhouse] final class MetadataWriting(unit: WritingUnit,projection: SearchProjection,search: () => SearchTxn)
  extends MetadataReading(unit.rows,unit.accounts), MetadataTxn:
  import ManureKinds.{Artifact as Artifacts,Manifest as Manifests,Receipt as Receipts,Editing as EditState,Edit as Edits,*}
  import MetadataRows.{given,*}

  override def accounts: AuthTxn = unit.accounts
  private lazy val projected = search()
  private val DeletePage = 1000
  private def exists(id: String): Boolean = rows.get(Artifacts,id).nonEmpty
  private def store(row: Row): Unit = if !rows.get(row.kind,row.key).contains(row) then rows.put(row)
  private def clear(kind: String,start: String): Unit = allKeys(kind,start).toVector.foreach(rows.delete(kind,_))
  def put(a: Artifact): Unit =
    store(header(a))
    store(listed(a))
    store(text(Manifests,a.id,a.manifestJson))
    rows.kept(projection.put(projected,a))
  def delete(id: String): Boolean =
    if !exists(id) then false
    else if revokeArtifact(id) then true
    else
      rows.kept(projection.remove(projected,id))
      val versions = keys(SearchVersion,prefix(id),None,DeletePage + 1)
      versions.take(DeletePage).foreach(rows.delete(SearchVersion,_))
      if versions.size > DeletePage then true
      else if countReceipts(id) > UnitBound.Engine.receiptsPerArtifact then
        keys(Receipts,receiptArtifactPrefix(id),None,DeletePage).foreach(rows.delete(Receipts,_))
        true
      else
        clearReceipts(id)
        clear(Value,prefix(id))
        clear(Edits,prefix(id))
        Vector(Artifacts,Manifests,Listed,Password,EditState).foreach(rows.delete(_,id))
        false
  def putExternalPassword(id: String,password: Option[ExternalPasswordSecret]): Unit = password match
    case Some(value) =>
      Require(exists(id),"not-found")
      rows.put(text(Password,id,value.reveal))
    case None => rows.delete(Password,id)
  def putEditing(value: Editing): Unit =
    Require(exists(value.artifactId),"not-found")
    rows.put(encode(EditState,value.artifactId,value))
  def putEdit(edit: Edit): Unit =
    val id = edit.artifactId
    Require(exists(id),"not-found")
    val key = editKey(id,edit.revision)
    Require(rows.get(Edits,key).isEmpty,"unavailable")
    rows.put(encode(Edits,key,edit))
    edit.change.remove.foreach(k => rows.delete(Value,prefix(id) + prefix(k)))
    edit.change.set.foreach(entry => rows.put(encode(Value,prefix(id) + prefix(entry.key),entry)))
  def putReceipt(receipt: Receipt): Unit =
    val key = receiptKey(receipt.artifactId,receipt.path,receipt.offset)
    Require(exists(receipt.artifactId) && rows.get(Receipts,key).isEmpty,"chunk-conflict")
    rows.put(encode(Receipts,key,receipt))
  def deleteReceipt(id: String,path: String,offset: Long): Unit =
    val key = receiptKey(id,path,offset)
    if rows.get(Receipts,key).map(decode[Receipt]).exists(r => r.artifactId == id && r.path == path) then rows.delete(Receipts,key)
  def clearReceipts(id: String): Unit = clear(Receipts,receiptArtifactPrefix(id))

  private case class GrantKeys(kind: String,of: String,by: String):
    def artifact(id: String,hash: String): String = prefix(id) + hash
    def credential(user: Option[String],token: Option[String],hash: String): Option[String] =
      for u <- user; t <- token yield credentialPrefix(u,t) + hash
    def put(row: Row,id: String,user: Option[String],token: Option[String]): Unit =
      rows.put(row)
      rows.put(text(of,artifact(id,row.key),row.key))
      credential(user,token,row.key).foreach(key => rows.put(text(by,key,row.key)))
    def remove(hash: String,id: String,user: Option[String],token: Option[String]): Unit =
      rows.delete(kind,hash)
      rows.delete(of,artifact(id,hash))
      credential(user,token,hash).foreach(rows.delete(by,_))
    def belongs(hash: String,user: String,token: String): Boolean =
      if kind == Onetime then oneTime(hash).exists(g => g.userId.contains(user) && g.tokenId.contains(token))
      else content(hash).exists(g => g.userId.contains(user) && g.tokenId.contains(token))
    def remove(hash: String): Unit =
      if kind == Onetime then oneTime(hash).foreach(g => remove(hash,g.artifactId,g.userId,g.tokenId))
      else content(hash).foreach(g => remove(hash,g.artifactId,g.userId,g.tokenId))
  private val Once = GrantKeys(Onetime,OnetimeOf,OnetimeBy)
  private val Reusable = GrantKeys(Content,ContentOf,ContentBy)
  private val Grants = Vector(Once,Reusable)
  def putOneTime(g: OneTimeGrant): Unit =
    Require(exists(g.artifactId),"not-found")
    Once.remove(g.hash)
    Once.put(encode(Onetime,g.hash,g).copy(columns = expiry(g.expiresAt)),g.artifactId,g.userId,g.tokenId)
  def putContent(g: ContentGrant): Unit =
    Require(exists(g.artifactId) && content(g.hash).isEmpty,"grant-invalid")
    Reusable.put(encode(Content,g.hash,g).copy(columns = expiry(g.expiresAt)),g.artifactId,g.userId,g.tokenId)
  def deleteContent(hash: String): Unit = Reusable.remove(hash)
  def trimContent(id: String,max: Int,newestHash: String): Unit =
    Require(max > 0,"bad-envelope")
    val hashes = scan(ContentOf,prefix(id)).map(_.body).filterNot(_ == newestHash).toVector
    val found = rows.all(hashes.map(Content -> _)).map(_.map(decode[ContentGrant]).getOrElse(throw new IllegalStateException("missing ClickHouse content grant")))
    found.sortWith((a,b) => if a.createdAt == b.createdAt then Exact.compare(a.hash,b.hash) > 0 else a.createdAt > b.createdAt)
      .drop(max - 1).foreach(g => Reusable.remove(g.hash,g.artifactId,g.userId,g.tokenId))
  private def revoke(found: GrantKeys => Vector[String]): Boolean =
    val candidates = Grants.flatMap(grants => found(grants).map(hash => (hash,grants)))
      .sortWith((a,b) => Exact.compare(a._1,b._1) < 0)
    rows.all(candidates.take(DeletePage).map((hash,grants) => grants.kind -> hash))
    candidates.take(DeletePage).foreach((hash,grants) => grants.remove(hash))
    candidates.size > DeletePage
  def revokeArtifact(id: String): Boolean = revoke(g => range(g.of,prefix(id),None,DeletePage + 1,false).map(_.body))
  def revokeCredential(user: String,token: String): Boolean = revoke { g =>
    scan(g.by,credentialPrefix(user,token)).grouped(ScanPage).flatMap { page =>
      val hashes = page.map(_.body).toVector
      rows.all(hashes.map(g.kind -> _))
      hashes.filter(g.belongs(_,user,token))
    }.take(DeletePage + 1).toVector
  }
  def sweepGrants(now: Double): Boolean = revoke { grants =>
    select(grants.kind,"","SELECT key FROM current_rows WHERE reinterpretAsFloat64(n1) <= reinterpretAsFloat64({now:Int64}) ORDER BY key LIMIT {limit:UInt64}",
      List("now" -> Parameter.Whole(java.lang.Double.doubleToRawLongBits(now)),"limit" -> Parameter.Whole(DeletePage.toLong + 1L)))(_.text("key"))
  }
