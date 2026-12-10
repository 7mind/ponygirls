package manure.storage.postgres

import cats.effect.IO
import java.security.MessageDigest
import java.sql.{Connection,ResultSet}
import manure.*
import manure.storage.*
import ponygirls.retrieval.RetrievalUnit
import scala.collection.mutable

private[postgres] object PostgresPayloadExport:
  import PostgresPayloads.{Live,Staged,fill}

  def requireStore(c: Connection): Unit =
    val root = PostgresRootSql.observe(c)
    if root.binding.nonEmpty || root.destination.nonEmpty || root.migration.nonEmpty then throw TransferFailure.StorePlacement

  def tree(run: JdbcTransactions,a: Artifact): IO[PayloadTree] = run.transaction { c =>
    if a.state == UploadState.Publishing then throw TransferFailure.PayloadState
    val states = versions(c,a.id)
    val expected = if a.state == UploadState.Ready then Live else Staged
    states match
      case Vector((version,`expected`)) => new PayloadTree:
        def entries(after: Option[PayloadNode]): IO[Vector[PayloadNode]] = run.transaction { c =>
          val cursor = after.toVector.map(_.ref.toLong)
          val condition = if cursor.isEmpty then "" else " AND entry>?"
          Jdbc.rows(c,s"SELECT entry,path,directory,size,path_key FROM manure.payload_entries WHERE version=?$condition ORDER BY entry LIMIT ?",
            (Vector[Jdbc.Param](version) ++ cursor :+ PayloadTransfer.EntryPage)*)(node)
        }
        def entry(path: String): IO[PayloadNode] = run.transaction { c =>
          Jdbc.rows(c,"SELECT entry,path,directory,size,path_key FROM manure.payload_entries WHERE version=? AND path_key=? AND path=?",
            version,PostgresPayloads.key(Exact.utf8(path)),Exact.utf8(path))(node).headOption.getOrElse(throw TransferFailure.PayloadState)
        }
        def read(node: PayloadNode,offset: Long,length: Int): IO[Array[Byte]] = run.transaction { c =>
          val bytes = new Array[Byte](length)
          fill(c,node.ref.toLong,offset,bytes,0,length)
          bytes
        }
      case _ => throw TransferFailure.PayloadState
  }
  private def versions(c: Connection,id: String): Vector[(Long,Int)] = Jdbc.rows(c,
    "SELECT version,state FROM manure.payload_versions WHERE artifact=? AND state<2",id)(r => (r.getLong(1),r.getInt(2)))
  private def node(r: ResultSet): PayloadNode =
    val path = r.getBytes("path")
    if !java.util.Arrays.equals(r.getBytes("path_key"),PostgresPayloads.key(path)) then throw TransferFailure.PayloadState
    val bytes = r.getLong("size")
    val size = Option.unless(r.wasNull())(bytes)
    PayloadNode(Exact.string(path),r.getBoolean("directory"),size,r.getLong("entry").toString)

  def admission(c: Connection,a: Artifact,limits: Limits): PayloadAdmission =
    if a.state == UploadState.Publishing then throw TransferFailure.PayloadState
    val files = a.manifest.filterNot(_.directory)
    val id = Exact.utf8(a.id)
    val versionState = if a.state == UploadState.Ready then Live else Staged
    val (actualMax,actualTotal) = Jdbc.rows(c,"""SELECT coalesce(max(e.size),0),coalesce(sum(e.size),0) FROM manure.payload_entries e
      JOIN manure.payload_versions v ON v.version=e.version WHERE v.artifact=? AND v.state=?""",a.id,versionState) { r =>
      (r.getLong(1),BigInt(r.getBigDecimal(2).toBigIntegerExact))
    }.head
    val budget = PostgresTransfer.uploadBudget(c,a,limits.chunkBytes)
    val (valueCount,valueMax,valueTotal) = Jdbc.rows(c,"""SELECT count(*),coalesce(max(octet_length(value)),0),
      coalesce(sum(octet_length(key)::bigint+octet_length(value)),0) FROM manure.artifact_values WHERE artifact_id=?""",id) { r =>
      (r.getLong(1),r.getLong(2),r.getLong(3))
    }.head
    val (edits,historyBytes) = Jdbc.rows(c,"SELECT revision,history_bytes FROM manure.artifact_editing WHERE artifact_id=?",id) { r =>
      (r.getLong(1),r.getLong(2))
    }.headOption.getOrElse((0L,0L))
    val declared = files.foldLeft(BigInt(0))((n,e) => n + e.size)
    val chunks = a.manifest.size.toLong + a.tags.size + 1 + a.hostname.size + a.projectPath.size
    val violations = Vector(
      ("file size",limits.maxFileBytes,"bytes",actualMax > limits.maxFileBytes || files.exists(_.size > limits.maxFileBytes)),
      ("artifact size",limits.maxArtifactBytes,"bytes",actualTotal.max(declared).max(BigInt(a.reservedBytes)).max(BigInt(a.totalBytes)) > limits.maxArtifactBytes),
      ("manifest entries",limits.maxFilesPerArtifact.toLong,"entries",a.manifest.size.toLong.max(a.fileCount) > limits.maxFilesPerArtifact),
      ("manifest size",limits.maxRequestBodyBytes.toLong,"bytes",Exact.utf8(a.manifestJson).length > limits.maxRequestBodyBytes),
      ("receipt count",limits.receiptsPerArtifact,"receipts",budget.required > limits.receiptsPerArtifact),
      ("receipt length",limits.chunkBytes.toLong,"bytes",budget.maxReceiptBytes > limits.chunkBytes),
      ("value count",limits.maxValueKeys.toLong,"keys",valueCount > limits.maxValueKeys),
      ("value size",limits.maxValueBytes.toLong,"bytes",valueMax > limits.maxValueBytes),
      ("values size",limits.maxValuesBytes.toLong,"bytes",valueTotal > limits.maxValuesBytes),
      ("edit history count",limits.maxEdits.toLong,"edits",edits > limits.maxEdits),
      ("edit history size",limits.maxEditHistoryBytes,"bytes",historyBytes > limits.maxEditHistoryBytes),
      ("search projection",RetrievalUnit.MaxSourceChunks.toLong,"chunks",chunks > RetrievalUnit.MaxSourceChunks)
    ).collect { case (name,max,unit,true) => PayloadLimit(name,max,unit) }.toSet
    if violations.isEmpty then
      try Manifest.validate(a.manifest,a.kind,limits)
      catch case _: DomainError => throw TransferFailure.PayloadState
    PayloadAdmission(violations,budget.compatible)

  private val AdmissionPage = 1024
  // Both key columns are primary keys. Fold only the narrow columns at the frozen source, with no global sort,
  // OFFSET scan, temporary table, or scan of the grants heap for each artifact.
  private def scan(c: Connection,table: String,key: String,columns: String)(visit: ResultSet => Unit): Unit =
    var after = Option.empty[Array[Byte]]
    var more = true
    while more do
      val condition = if after.isEmpty then "" else s" WHERE $key>?"
      val params: Vector[Jdbc.Param] = after.toVector :+ AdmissionPage
      val keys = Jdbc.rows(c,s"SELECT $key,$columns FROM manure.$table$condition ORDER BY $key LIMIT ?",params*) { r =>
        visit(r)
        r.getBytes(1)
      }
      after = keys.lastOption
      more = keys.size == AdmissionPage

  def storeAdmission(c: Connection,limits: Limits): Vector[(PayloadLimit,Long)] =
    var bytes = BigInt(0)
    var charged = 0L
    var uploads = 0L
    val uploading = Exact.utf8("uploading")
    val perUser = mutable.Map.empty[String,Long]
    val grants = mutable.Map.empty[String,Long]
    def increment(counts: mutable.Map[String,Long],key: String): Unit =
      counts.updateWith(key)(previous => Some(Math.incrementExact(previous.getOrElse(0L))))
    scan(c,"artifacts","id","reserved_bytes,state,created_by_user") { r =>
      val reserved = r.getLong("reserved_bytes")
      bytes += reserved
      if reserved > 0 then charged = Math.incrementExact(charged)
      if java.util.Arrays.equals(r.getBytes("state"),uploading) then
        uploads = Math.incrementExact(uploads)
        increment(perUser,Jdbc.text(r,"created_by_user"))
    }
    scan(c,"content_grants","grant_hash","artifact_id")(r => increment(grants,Jdbc.text(r,"artifact_id")))
    val overUser = perUser.valuesIterator.filter(_ > limits.maxSessionsPerUser).foldLeft(0L)(Math.addExact)
    val overGrants = grants.valuesIterator.count(_ > limits.maxGrantsPerArtifact).toLong
    Vector(
      Option.when(bytes > limits.storageQuotaBytes)(PayloadLimit("storage quota",limits.storageQuotaBytes,"bytes") -> charged),
      Option.when(uploads > limits.maxSessionsGlobal)(PayloadLimit("unfinished uploads",limits.maxSessionsGlobal,"uploads") -> uploads),
      Option.when(overUser > 0)(PayloadLimit("unfinished uploads per user",limits.maxSessionsPerUser,"uploads") -> overUser),
      Option.when(overGrants > 0)(PayloadLimit("content grants",limits.maxGrantsPerArtifact,"grants") -> overGrants)
    ).flatten

  def validateReceipt(c: Connection,r: Receipt): Unit =
    val path = Exact.utf8(r.path)
    val file = Jdbc.rows(c,"""SELECT e.entry,e.size FROM manure.payload_entries e JOIN manure.payload_versions v ON v.version=e.version
      WHERE v.artifact=? AND v.state=? AND e.path_key=? AND e.path=? AND NOT e.directory AND e.size IS NOT NULL""",
      r.artifactId,Staged,PostgresPayloads.key(path),path)(row => (row.getLong(1),row.getLong(2))).headOption
    val (entry,size) = file.getOrElse(throw TransferFailure.PayloadState)
    if r.length <= 0 || r.offset < 0 || r.length > size-r.offset then throw TransferFailure.PayloadState
    val digest = MessageDigest.getInstance("SHA-256")
    var done = 0L
    while done < r.length do
      val bytes = new Array[Byte]((r.length-done).min(PayloadTransfer.PageBytes.toLong).toInt)
      fill(c,entry,r.offset+done,bytes,0,bytes.length)
      digest.update(bytes)
      done += bytes.length
    if SecretCodec.hex(digest.digest()) != r.sha256 then throw TransferFailure.PayloadState
