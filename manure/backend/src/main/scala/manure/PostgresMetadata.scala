package manure

import cats.effect.IO
import java.sql.{Connection, PreparedStatement, ResultSet, Types}
import scala.util.Using
import manure.storage.RootLease

/** [[Metadata]] on PostgreSQL. A unit of work of either kind is one transaction under the validated root lease that
  * takes the metadata lock first. A unit that only reads is the transaction such reads ran in before the port had
  * the entry, with the statements they sent, over a view that has no call that writes ([[PostgresReads]]): it waits
  * for the unit before it, as every unit here does.
  *
  * The order in which a unit comes to hold what excludes others: the process's gate (an operation of [[Artifacts]]
  * that takes it), the pool's admission and a connection, the root lease's monitor, the metadata lock (one
  * transaction-scoped advisory lock, the first statement of every unit), then artifact rows, then receipts and
  * grants. Every unit takes the same advisory lock first, and each later statement, at read committed, sees the
  * commit of the unit before: that is how its units that may write take effect one after another, in a process and
  * between processes. The row locks of `artifact`, `oneTime` and `content` add nothing to that for units of this
  * port; they make a unit of [[SearchStore]] that touches the same rows wait.
  */
final class PostgresMetadata(database: JdbcTransactions, root: RootLease, search: PostgresSearch) extends Metadata:
  override lazy val background: Metadata = new PostgresMetadata(database.background,root,search)
  private def unit[A](work: Connection => A): IO[A] = database.transaction { connection =>
    root.run {
      // Fixed namespace, never derived from user data; transaction-scoped lock.
      Jdbc.exec(connection, "SELECT pg_advisory_xact_lock(714159263)")
      work(connection)
    }
  }
  override def transaction[A](body: MetadataTxn => A): IO[A] = unit(connection => body(new PostgresTxn(connection,search)))
  override def read[A](body: MetadataReads => A): IO[A] = unit(connection => body(new PostgresReads(connection)))

private[manure] object Jdbc:
  type Param = String | Array[Byte] | Long | Int | Double | Boolean | Null
  def bind(p: PreparedStatement, args: Seq[Param]): Unit = args.zipWithIndex.foreach { (arg, index) =>
    val n = index + 1
    arg match
      case null => p.setNull(n, Types.NULL)
      case b: Array[Byte] => p.setBytes(n, b)
      case s: String => p.setString(n, s)
      case v: Long => p.setLong(n, v)
      case v: Int => p.setInt(n, v)
      case v: Double => p.setDouble(n, v)
      case v: Boolean => p.setBoolean(n, v)
  }
  def exec(c: Connection, sql: String, args: Param*): Unit = Using.resource(c.prepareStatement(sql)) { p =>
    bind(p, args)
    if sql.startsWith("SELECT") then Using.resource(p.executeQuery())(_ => ()) else { p.executeUpdate(); () }
  }
  def rows[A](c: Connection, sql: String, args: Param*)(read: ResultSet => A): Vector[A] =
    Using.resource(c.prepareStatement(sql)) { p =>
      bind(p, args)
      Using.resource(p.executeQuery()) { r =>
        val out = Vector.newBuilder[A]; while r.next() do out += read(r); out.result()
      }
    }
  def text(r: ResultSet, column: String): String = Exact.string(r.getBytes(column))
  def optional(r: ResultSet, column: String): Option[String] = Option(r.getBytes(column)).map(Exact.string)
  def time(r: ResultSet, column: String): Double = Exact.timestamp(r.getBytes(column))
  def optionalTime(r: ResultSet, column: String): Option[Double] = Option(r.getBytes(column)).map(Exact.timestamp)
  def bytes(value: Option[String]): Array[Byte] | Null = value.map(Exact.utf8).orNull
  def bits(value: Option[Double]): Array[Byte] | Null = value.map(Exact.timestamp).orNull
  def double(value: Option[Double]): Double | Null = value match
    case Some(v) => v
    case None => null

/** SQL structure comes only from the generated sort enum and fixed clauses.
  * User strings, cursor positions, timestamp and LIMIT are always bound values.
  */
private[manure] object CatalogueSql:
  def page(s: CataloguePolicy.Selection): (String,Vector[Jdbc.Param]) =
    import CataloguePolicy.Value
    val q = s.query
    val column = q.sort match
      case api.CatalogueSort.Name => "a.name"
      case api.CatalogueSort.CreatedAt => "a.created_at_s_value"
      case api.CatalogueSort.ExpiresAt => "a.expires_at_s_value"
      case api.CatalogueSort.TotalBytes => "COALESCE(a.total_bytes,0)"
      case api.CatalogueSort.FileCount => "COALESCE(a.file_count,0)"
      case api.CatalogueSort.Visibility => "a.visibility"
      case api.CatalogueSort.State => "a.state"
      case api.CatalogueSort.Kind => "a.kind"
      case api.CatalogueSort.CreatedByUser => "a.created_by_user"
    val direction = if q.direction == api.SortDirection.Asc then "ASC" else "DESC"
    val operator = if q.direction == api.SortDirection.Asc then ">" else "<"
    var clauses = Vector.empty[String]
    var params = Vector.empty[Jdbc.Param]
    if !q.includeExpired then
      clauses :+= "(a.expires_at_s_value IS NULL OR a.expires_at_s_value>?)"
      params :+= s.now
    q.visibility.foreach { v => clauses :+= "a.visibility=?"; params :+= Exact.utf8(v.toString.toLowerCase(java.util.Locale.ROOT)) }
    q.state.foreach { v => clauses :+= "a.state=?"; params :+= Exact.utf8(v.toString.toLowerCase(java.util.Locale.ROOT)) }
    q.tags.foreach { tag =>
      clauses :+= "EXISTS(SELECT 1 FROM manure.artifact_tags t WHERE t.artifact_id=a.id AND t.tag=?)"
      params :+= Exact.utf8(tag)
    }
    q.hostname.foreach { value => clauses :+= "a.hostname=?"; params :+= Exact.utf8(value) }
    q.projectPath.foreach { value => clauses :+= "a.project_path=?"; params :+= Exact.utf8(value) }
    if q.query.nonEmpty then
      clauses :+= "(position(?::bytea in a.name_match)>0 OR position(?::bytea in a.id)>0 OR position(?::bytea in a.hostname_match)>0 OR position(?::bytea in a.project_path_match)>0 OR EXISTS(SELECT 1 FROM manure.artifact_tags t WHERE t.artifact_id=a.id AND position(?::bytea in t.tag_match)>0))"
      params ++= Vector.fill(5)(Exact.utf8(s.matching))
    s.boundary.foreach { b =>
      b.value match
        case Value.Never =>
          Require(q.sort == api.CatalogueSort.ExpiresAt,"bad-envelope")
          clauses :+= s"($column IS NULL AND a.id $operator ?)"
          params :+= Exact.utf8(b.id)
        case value =>
          val bound: Jdbc.Param = value match
            case Value.Text(v) => Exact.utf8(v)
            case Value.Time(v) => v
            case Value.Count(v) => v
            case Value.Never => throw DomainError("bad-envelope")
          val comparison = s"($column $operator ? OR ($column=? AND a.id $operator ?))"
          clauses :+= (if q.sort == api.CatalogueSort.ExpiresAt then s"($column IS NULL OR $comparison)" else comparison)
          params ++= Vector(bound,bound,Exact.utf8(b.id))
    }
    val where = if clauses.isEmpty then "" else clauses.mkString(" WHERE "," AND ","")
    // Materialize only IDs and one sort key before hydration. Even an owner
    // sort without a width-limiting btree never loads all manifests into the
    // application or into PostgreSQL's top-N sort tuples.
    val sql = s"""WITH page AS MATERIALIZED (
      SELECT a.id,$column AS sort_value FROM manure.artifacts a$where
      ORDER BY $column $direction NULLS LAST,a.id $direction LIMIT ?
    ) SELECT a.* FROM page JOIN manure.artifacts a ON a.id=page.id
      ORDER BY page.sort_value $direction NULLS LAST,page.id $direction"""
    (sql,params :+ s.fetch)

/** What a unit of work reads on PostgreSQL, on the unit's connection: the statements of [[MetadataReads]], which are
  * those of the transactions these reads ran in before, row locks included. */
private[manure] sealed abstract class PostgresView(c: Connection) extends MetadataReads:
  import Jdbc.*
  private[manure] def readArtifact(r: ResultSet): Artifact = Artifact(
    text(r,"id"),text(r,"name"),ArtifactKind.parse(text(r,"kind")),Visibility.parse(text(r,"visibility")),
    text(r,"created_by_user"),text(r,"created_by_token"),text(r,"created_at"),time(r,"created_at_s"),
    optional(r,"expires_at"),optionalTime(r,"expires_at_s"),UploadState.parse(text(r,"state")),
    r.getLong("total_bytes"),r.getLong("file_count"),r.getLong("reserved_bytes"),optional(r,"ext_pwd_hash"),
    time(r,"last_activity_at"),text(r,"manifest_json"),MetadataRules.decodeTags(text(r,"tags_json")),optional(r,"hostname"),optional(r,"project_path"))
  def artifact(id: String): Option[Artifact] = rows(c,"SELECT * FROM manure.artifacts WHERE id=? FOR UPDATE",Exact.utf8(id))(readArtifact).headOption
  def artifacts(after: Option[String], limit: Int): Vector[Artifact] =
    Require(limit > 0 && limit <= 10000, "bad-envelope")
    after match
      case None => rows(c,"SELECT * FROM manure.artifacts ORDER BY id LIMIT ?",limit)(readArtifact)
      case Some(id) => rows(c,"SELECT * FROM manure.artifacts WHERE id>? ORDER BY id LIMIT ?",Exact.utf8(id),limit)(readArtifact)
  /** The statement of `artifacts`, with its text and parameters, of which the ids are kept. */
  def ids(after: Option[String], limit: Int): Vector[String] = artifacts(after,limit).map(_.id)
  /** Every id of the page, by the statement of `artifacts` with its text and parameters: the caller's unit for each
    * id decides, as it did when the page was `artifacts`. */
  def due(after: Option[String], limit: Int, now: Double): Vector[String] = artifacts(after,limit).map(_.id)
  def catalogue(selection: CataloguePolicy.Selection): Vector[Artifact] =
    val (sql,params) = CatalogueSql.page(selection)
    rows(c,sql,params*)(readArtifact)
  def externalPassword(id: String): Option[ExternalPasswordSecret] =
    rows(c,"SELECT password FROM manure.external_passwords WHERE artifact_id=?",Exact.utf8(id))(r => ExternalPasswordSecret(text(r,"password"))).headOption
  def reservation: Long = rows(c,"SELECT COALESCE(SUM(reserved_bytes),0) FROM manure.artifacts")(_.getLong(1)).head
  def sessions(user: Option[String]): Long =
    val sql = "SELECT COUNT(*) FROM manure.artifacts WHERE state IN (?,?)"
    user match
      case None => rows(c,sql,Exact.utf8("uploading"),Exact.utf8("publishing"))(_.getLong(1)).head
      case Some(u) => rows(c,sql + " AND created_by_user=?",Exact.utf8("uploading"),Exact.utf8("publishing"),Exact.utf8(u))(_.getLong(1)).head
  def receipts(id: String, path: String): Vector[Receipt] = rows(c,"SELECT * FROM manure.receipts WHERE artifact_id=? AND path=? ORDER BY \"offset\"",Exact.utf8(id),Exact.utf8(path)) { r =>
    Receipt(text(r,"artifact_id"),text(r,"path"),r.getLong("offset"),r.getLong("length"),text(r,"sha256"))
  }
  def oneTime(hash: String): Option[OneTimeGrant] = rows(c,"SELECT * FROM manure.one_time_grants WHERE grant_hash=? FOR UPDATE",Exact.utf8(hash))(PostgresView.readOneTime).headOption
  def content(hash: String): Option[ContentGrant] = rows(c,"SELECT * FROM manure.content_grants WHERE grant_hash=? FOR UPDATE",Exact.utf8(hash))(PostgresView.readContent).headOption
  def editing(id: String): Option[Editing] = rows(c,"SELECT editable,revision,history_bytes,updated_at FROM manure.artifact_editing WHERE artifact_id=?",Exact.utf8(id)) { r =>
    Editing(id,r.getBoolean("editable"),r.getLong("revision"),optionalTime(r,"updated_at"),r.getLong("history_bytes"))
  }.headOption
  def values(id: String): Vector[ValueEntry] =
    rows(c,"SELECT key,value FROM manure.artifact_values WHERE artifact_id=? ORDER BY key",Exact.utf8(id))(r => ValueEntry(text(r,"key"),text(r,"value")))
  def edits(id: String, before: Option[Long], limit: Int): Vector[Edit] =
    Require(limit > 0, "bad-envelope")
    def edit(r: ResultSet): Edit = PostgresView.readEdit(id,r)
    before match
      case None => rows(c,"SELECT revision,created_at,author,change FROM manure.artifact_edits WHERE artifact_id=? ORDER BY revision DESC LIMIT ?",Exact.utf8(id),limit)(edit)
      case Some(revision) => rows(c,"SELECT revision,created_at,author,change FROM manure.artifact_edits WHERE artifact_id=? AND revision<? ORDER BY revision DESC LIMIT ?",Exact.utf8(id),revision,limit)(edit)

private[manure] object PostgresView:
  import Jdbc.*
  def readOneTime(r: ResultSet): OneTimeGrant =
    OneTimeGrant(text(r,"grant_hash"),text(r,"artifact_id"),text(r,"principal"),time(r,"expires_at"),r.getLong("used") != 0,optional(r,"user_id"),optional(r,"token_id"),optional(r,"token_digest"))
  def readContent(r: ResultSet): ContentGrant =
    ContentGrant(text(r,"grant_hash"),text(r,"artifact_id"),time(r,"expires_at"),time(r,"created_at"),optional(r,"user_id"),optional(r,"token_id"),optional(r,"token_digest"),optional(r,"pwd_hash"))
  def readEdit(id: String,r: ResultSet): Edit =
    Edit(id,r.getLong("revision"),time(r,"created_at"),optional(r,"author"),EditRules.decode(text(r,"change")))

/** The view of a unit of work that only reads, on PostgreSQL: no call that writes. */
private[manure] final class PostgresReads(c: Connection) extends PostgresView(c):
  val accounts: AuthReads = PostgresAuthReads(c)

private[manure] final class PostgresTxn(c: Connection,search: PostgresSearch) extends PostgresView(c),MetadataTxn:
  val accounts: AuthTxn = PostgresAuthTxn(c)
  import Jdbc.*
  def put(a: Artifact): Unit =
    exec(c,"""INSERT INTO manure.artifacts
    (id,name,kind,visibility,created_by_user,created_by_token,created_at,created_at_s,expires_at,expires_at_s,state,total_bytes,file_count,reserved_bytes,ext_pwd_hash,last_activity_at,manifest_json,tags_json,hostname,project_path,created_at_s_value,expires_at_s_value,last_activity_at_value)
    VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET
    name=excluded.name,kind=excluded.kind,visibility=excluded.visibility,created_by_user=excluded.created_by_user,
    created_by_token=excluded.created_by_token,created_at=excluded.created_at,created_at_s=excluded.created_at_s,
    expires_at=excluded.expires_at,expires_at_s=excluded.expires_at_s,state=excluded.state,total_bytes=excluded.total_bytes,
    file_count=excluded.file_count,reserved_bytes=excluded.reserved_bytes,ext_pwd_hash=excluded.ext_pwd_hash,
    last_activity_at=excluded.last_activity_at,manifest_json=excluded.manifest_json,
    tags_json=excluded.tags_json,hostname=excluded.hostname,project_path=excluded.project_path,
    created_at_s_value=excluded.created_at_s_value,expires_at_s_value=excluded.expires_at_s_value,last_activity_at_value=excluded.last_activity_at_value""",
    Exact.utf8(a.id),Exact.utf8(a.name),Exact.utf8(a.kind.wire),Exact.utf8(a.visibility.wire),Exact.utf8(a.createdByUser),Exact.utf8(a.createdByToken),Exact.utf8(a.createdAt),Exact.timestamp(a.createdAtSeconds),bytes(a.expiresAt),bits(a.expiresAtSeconds),Exact.utf8(a.state.wire),a.totalBytes,a.fileCount,a.reservedBytes,bytes(a.externalPasswordHash),Exact.timestamp(a.lastActivityAt),Exact.utf8(a.manifestJson),Exact.utf8(MetadataRules.encodeTags(a.tags)),bytes(a.hostname),bytes(a.projectPath),a.createdAtSeconds,double(a.expiresAtSeconds),a.lastActivityAt)
    CatalogueProjection.backfill(c,a)
    ArtifactMetadataProjection.backfill(c,a)
    search.put(c,a)
  // Each of the four removes everything by the statements it had and answers that nothing is left: no later unit.
  // The values and the edits of the artifact leave by the cascade of its row, as its recoverable password does.
  def delete(id: String): Boolean =
    search.remove(c,id); revokeArtifact(id); clearReceipts(id); exec(c,"DELETE FROM manure.artifacts WHERE id=?",Exact.utf8(id)); false
  def putExternalPassword(id: String, password: Option[ExternalPasswordSecret]): Unit = password match
    case None => exec(c,"DELETE FROM manure.external_passwords WHERE artifact_id=?",Exact.utf8(id))
    case Some(secret) => exec(c,"INSERT INTO manure.external_passwords(artifact_id,password) VALUES(?,?) ON CONFLICT(artifact_id) DO UPDATE SET password=excluded.password",Exact.utf8(id),Exact.utf8(secret.reveal))
  def putEditing(e: Editing): Unit = exec(c,"""INSERT INTO manure.artifact_editing(artifact_id,editable,revision,history_bytes,updated_at) VALUES(?,?,?,?,?)
    ON CONFLICT(artifact_id) DO UPDATE SET editable=excluded.editable,revision=excluded.revision,history_bytes=excluded.history_bytes,updated_at=excluded.updated_at""",
    Exact.utf8(e.artifactId),e.editable,e.revision,e.historyBytes,bits(e.updatedAt))
  // The primary key refuses a revision the artifact already has.
  def putEdit(e: Edit): Unit =
    exec(c,"INSERT INTO manure.artifact_edits(artifact_id,revision,created_at,author,change) VALUES(?,?,?,?,?)",
      Exact.utf8(e.artifactId),e.revision,Exact.timestamp(e.createdAt),bytes(e.author),Exact.utf8(EditRules.encode(e.change)))
    e.change.remove.foreach(key => exec(c,"DELETE FROM manure.artifact_values WHERE artifact_id=? AND key=?",Exact.utf8(e.artifactId),Exact.utf8(key)))
    e.change.set.foreach { entry =>
      exec(c,"INSERT INTO manure.artifact_values(artifact_id,key,value) VALUES(?,?,?) ON CONFLICT(artifact_id,key) DO UPDATE SET value=excluded.value",
        Exact.utf8(e.artifactId),Exact.utf8(entry.key),Exact.utf8(entry.json))
    }
  def putReceipt(r: Receipt): Unit = exec(c,"INSERT INTO manure.receipts(artifact_id,path,\"offset\",length,sha256) VALUES(?,?,?,?,?)",Exact.utf8(r.artifactId),Exact.utf8(r.path),r.offset,r.length,Exact.utf8(r.sha256))
  def deleteReceipt(id: String,path: String,offset: Long): Unit = exec(c,"DELETE FROM manure.receipts WHERE artifact_id=? AND path=? AND \"offset\"=?",Exact.utf8(id),Exact.utf8(path),offset)
  def clearReceipts(id: String): Unit = exec(c,"DELETE FROM manure.receipts WHERE artifact_id=?",Exact.utf8(id))
  def putOneTime(g: OneTimeGrant): Unit = exec(c,"""INSERT INTO manure.one_time_grants(grant_hash,artifact_id,principal,expires_at,used,user_id,token_id,token_digest,expires_at_value) VALUES(?,?,?,?,?,?,?,?,?) ON CONFLICT(grant_hash) DO UPDATE SET used=excluded.used""",Exact.utf8(g.hash),Exact.utf8(g.artifactId),Exact.utf8(g.principal),Exact.timestamp(g.expiresAt),if g.used then 1L else 0L,bytes(g.userId),bytes(g.tokenId),bytes(g.tokenDigest),g.expiresAt)
  def putContent(g: ContentGrant): Unit = exec(c,"INSERT INTO manure.content_grants(grant_hash,artifact_id,expires_at,created_at,user_id,token_id,token_digest,pwd_hash,expires_at_value,created_at_value) VALUES(?,?,?,?,?,?,?,?,?,?)",Exact.utf8(g.hash),Exact.utf8(g.artifactId),Exact.timestamp(g.expiresAt),Exact.timestamp(g.createdAt),bytes(g.userId),bytes(g.tokenId),bytes(g.tokenDigest),bytes(g.passwordHash),g.expiresAt,g.createdAt)
  def deleteContent(hash: String): Unit = exec(c,"DELETE FROM manure.content_grants WHERE grant_hash=?",Exact.utf8(hash))
  def trimContent(id: String,max: Int,newestHash: String): Unit =
    Require(max > 0, "bad-envelope")
    // Keep the actual newly-issued grant even when the source clock ties and its
    // random hash sorts lower. Retain max-1 deterministic prior grants.
    exec(c,"DELETE FROM manure.content_grants WHERE grant_hash IN (SELECT grant_hash FROM manure.content_grants WHERE artifact_id=? AND grant_hash<>? ORDER BY created_at_value DESC,grant_hash DESC OFFSET ?)",Exact.utf8(id),Exact.utf8(newestHash),max-1)
  def revokeArtifact(id: String): Boolean =
    exec(c,"DELETE FROM manure.one_time_grants WHERE artifact_id=?",Exact.utf8(id))
    exec(c,"DELETE FROM manure.content_grants WHERE artifact_id=?",Exact.utf8(id))
    false
  def revokeCredential(user: String,token: String): Boolean =
    exec(c,"DELETE FROM manure.one_time_grants WHERE user_id=? AND token_id=?",Exact.utf8(user),Exact.utf8(token))
    exec(c,"DELETE FROM manure.content_grants WHERE user_id=? AND token_id=?",Exact.utf8(user),Exact.utf8(token))
    false
  def sweepGrants(now: Double): Boolean =
    exec(c,"DELETE FROM manure.one_time_grants WHERE expires_at_value<=?",now)
    exec(c,"DELETE FROM manure.content_grants WHERE expires_at_value<=?",now)
    false
