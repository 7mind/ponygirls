package manure

import cats.effect.IO
import java.sql.{Connection, PreparedStatement, ResultSet, Types}
import scala.util.Using
import manure.storage.RootLease

/** Caller-owned unit of work, including projection/outbox work. No IO effects may escape the callback: `body` is
  * synchronous and runs once, under the validated root lease, which a store's wiring holds as an exclusion of the
  * process or shares among units ([[Gate]], `RootDirectories`).
  *
  * '''Units that may write take effect one after another.''' Each reads, from its first call on, what the ones
  * before it left, so a quota sum and a session count are of the state the unit writes to, and a one-time grant is
  * redeemed once; or one of them fails `conflict-with-writer` and nothing of it exists. How a store brings that about
  * is its own: an order of locks is said of a store that excludes by locks ([[PostgresMetadata]]).
  *
  * The search index of the artifacts is part of the same store: `put` and `delete` keep it in step inside the
  * unit, and [[SearchStore]] is how queries, the indexing worker and start-up reach it.
  *
  * '''Failures of the store.''' A unit of work fails with what `body` threw, and then nothing of it exists. A store
  * may bound how long one unit lasts, the file work inside it included, and how much one unit changes, and it may
  * fail a unit because another writer committed first: `unit-too-long`, `unit-too-large` and `conflict-with-writer`
  * (`ponygirls.storage.StorageFailure`), after each of which nothing of the unit exists. Any other failure of the
  * store leaves the outcome unknown, the whole unit or nothing; `outcome-unknown` is the code of a store that knows
  * it could not tell. No caller makes a failed unit again in place: a request is answered `503`, with `Retry-After`
  * at the routes and at the sign-in route (the other routes of the account plane answer it without, as they did;
  * a file whose second unit fails had its head answered already, and its body ends there); an operation of several
  * units is left in the state its crash window defines, a pass of the sweeper ends, a start ends with one line that
  * carries the failure's code.
  */
trait Metadata:
  /** A unit of work that may write: `body` runs once, over a view that reads and writes. */
  def transaction[A](body: MetadataTxn => A): IO[A]
  /** A unit of work that only reads: `body` runs once, over a view that has no call that writes. It sees what units
    * of work that ended wrote and nothing of any other; each call answers from one state; a store may answer every
    * call of the unit from one state and need not; where the store can, the unit waits for no unit that writes. It
    * leaves nothing behind, so after any failure it may be run again.
    *
    * Every store says what its unit that only reads is. One that ran `body` as a unit that may write would keep
    * every sentence above and put each reader behind the writers, which is the cost this entry exists to remove: so
    * the port gives no body of its own, and a store or a double that has none does not compile.
    */
  def read[A](body: MetadataReads => A): IO[A]
  /** Background work (restart-robustness spec §5: the sweeper) through the background admission; without one, here.
    * Where the store has one capacity for its units that write, a request waits behind no more of the background
    * work than its units in progress: one step of the sweeper. */
  def background: Metadata = this
/** What a unit of work of [[Metadata]] reads: the view of a unit that only reads, and the reading half of
  * [[MetadataTxn]]. No call here writes. */
trait MetadataReads:
  def accounts: AuthReads
  def artifact(id: String): Option[Artifact]
  /** The stored artifacts after `after`, whole, in the order of the ids, at most `limit`; fewer than `limit` only
    * when none follows. */
  def artifacts(after: Option[String], limit: Int): Vector[Artifact]
  /** The ids of the stored artifacts after `after`, in the order of the ids, at most `limit`; fewer than `limit`
    * only when none follows. For a caller that needs the ids and nothing else of the artifacts (the cleaner): a
    * store reads no manifest for it. */
  def ids(after: Option[String], limit: Int): Vector[String]
  /** The ids that may be due: ids in the order of the ids, after `after`, at most `limit`, among them every artifact
    * whose expiry is at or before `now` and every artifact in `uploading`, as the store holds them when the call
    * reads. A store may answer more, up to every id. Fewer than `limit` are answered only when no id that has to be
    * answered follows the last one. The caller judges each artifact again, in a unit of its own and by its own
    * clock: an id answered needlessly costs that unit and nothing else. A pass deletes what was due when its page
    * was read and still is when its unit judges it. The unit judges an upload's idleness by its own clock, also for
    * an upload that received a chunk after its page was read: such an upload is kept while it has not been idle for
    * the idle time since that chunk, and deleted in that pass when it has. What becomes due during a pass (an expiry
    * that passes after the page) is deleted by that pass or by the next, by the store's choice: a store that answers
    * every id has it judged in that pass, one that answers only what may be due answers it at the next. It is
    * refused to every reader from its expiry on either way, whatever the sweeper has done. */
  def due(after: Option[String], limit: Int, now: Double): Vector[String]
  def catalogue(selection: CataloguePolicy.Selection): Vector[Artifact]
  def externalPassword(id: String): Option[ExternalPasswordSecret]
  def reservation: Long
  def sessions(user: Option[String]): Long
  def receipts(id: String, path: String): Vector[Receipt]
  def oneTime(hash: String): Option[OneTimeGrant]
  def content(hash: String): Option[ContentGrant]
/** The view of a unit of work of [[Metadata]] that may write: what [[MetadataReads]] reads, and every call that
  * writes. */
trait MetadataTxn extends MetadataReads:
  def accounts: AuthTxn
  /** Stores the artifact in the place of the one with its id and, in this unit of work, projects it into the search
    * index ([[SearchProjection.put]]): the artifact and its projection take effect together or not at all, and no
    * unit of work of [[SearchStore]] sees one without the other. A ready artifact becomes the head of its source
    * under the version of this content; an artifact in any other state is hidden from every query. */
  def put(artifact: Artifact): Unit
  /** Deletes the artifact with its receipts, grants, recoverable password and search snapshots and, in this unit of
    * work, hides it from every query ([[SearchProjection.remove]]); nothing, and `false`, for an unknown id.
    *
    * '''In parts.''' A store may bound how much one unit of work changes (`unit-too-large`), and the grants and the
    * snapshots of one artifact grow under no limit of the configuration. So a store may remove a part and answer
    * `true`: more is left, something was removed, and the caller asks again in a later unit. A part removes grants
    * of the artifact; or, once it has hidden the artifact from every query, snapshots, which no hit can name any
    * more. The artifact, with all that is left of it, is removed in the unit in which the answer is `false`: until
    * then it is stored and served by its id. PostgreSQL removes everything in one unit and answers `false`. */
  def delete(id: String): Boolean
  def putExternalPassword(id: String, password: Option[ExternalPasswordSecret]): Unit
  def putReceipt(receipt: Receipt): Unit
  def deleteReceipt(id: String, path: String, offset: Long): Unit
  /** Removes the receipts of the artifact. What it removes is bounded by the limits: a receipt for each chunk and
    * each file of one artifact ([[Limits.receiptsPerArtifact]]). */
  def clearReceipts(id: String): Unit
  def putOneTime(grant: OneTimeGrant): Unit
  def putContent(grant: ContentGrant): Unit
  def deleteContent(hash: String): Unit
  def trimContent(id: String, max: Int, newestHash: String): Unit
  /** Removes the grants of the artifact, of both kinds. In parts, as [[delete]] says: `true` when a part was removed
    * and more is left, for the caller to ask again in a later unit. */
  def revokeArtifact(id: String): Boolean
  /** Removes the grants the credential made, of both kinds. In parts, as [[delete]] says. A unit of work that ends a
    * credential ends it whatever this answers: from the end of that unit no grant the credential made is honoured,
    * removed or not, since every use of such a grant asks for the credential again. */
  def revokeCredential(user: String, token: String): Boolean
  /** Removes the grants whose expiry is at or before `now`. In parts, as [[delete]] says; the caller asks again
    * with the `now` of its first call, so that what it removes is what was due then. */
  def sweepGrants(now: Double): Boolean

trait JdbcTransactions:
  def transaction[A](body: Connection => A): IO[A]
  /** The background admission's transactions (restart-robustness spec §5); without one, these. */
  def background: JdbcTransactions = this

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
  private def readArtifact(r: ResultSet): Artifact = Artifact(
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
  def oneTime(hash: String): Option[OneTimeGrant] = rows(c,"SELECT * FROM manure.one_time_grants WHERE grant_hash=? FOR UPDATE",Exact.utf8(hash)) { r =>
    OneTimeGrant(text(r,"grant_hash"),text(r,"artifact_id"),text(r,"principal"),time(r,"expires_at"),r.getLong("used") != 0,optional(r,"user_id"),optional(r,"token_id"),optional(r,"token_digest"))
  }.headOption
  def content(hash: String): Option[ContentGrant] = rows(c,"SELECT * FROM manure.content_grants WHERE grant_hash=? FOR UPDATE",Exact.utf8(hash)) { r =>
    ContentGrant(text(r,"grant_hash"),text(r,"artifact_id"),time(r,"expires_at"),time(r,"created_at"),optional(r,"user_id"),optional(r,"token_id"),optional(r,"token_digest"),optional(r,"pwd_hash"))
  }.headOption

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
  def delete(id: String): Boolean =
    search.remove(c,id); revokeArtifact(id); clearReceipts(id); exec(c,"DELETE FROM manure.artifacts WHERE id=?",Exact.utf8(id)); false
  def putExternalPassword(id: String, password: Option[ExternalPasswordSecret]): Unit = password match
    case None => exec(c,"DELETE FROM manure.external_passwords WHERE artifact_id=?",Exact.utf8(id))
    case Some(secret) => exec(c,"INSERT INTO manure.external_passwords(artifact_id,password) VALUES(?,?) ON CONFLICT(artifact_id) DO UPDATE SET password=excluded.password",Exact.utf8(id),Exact.utf8(secret.reveal))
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
