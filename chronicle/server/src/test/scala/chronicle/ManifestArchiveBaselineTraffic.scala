package chronicle

import chronicle.api.Metadata
import chronicle.storage.memory.MemoryReading
import io.circe.Json
import java.lang.reflect.{InvocationTargetException,Method,Proxy}
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.{Connection,DriverManager,PreparedStatement,ResultSet,Statement}
import java.util.{Properties,UUID}
import ponygirls.runtime.JdbcConnectionFactory
import scala.collection.mutable

/** Counts JDBC executions (including failed attempts) and values the application actually gets. No extra getters,
  * no metadata/plan queries, no binds. Encoding is UTF-8 of returned strings (JSON stays JSON), lexical decimal
  * primitives/numbers, true/false and canonical UUID text, plus raw binary getter lengths. Null references are zero
  * bytes; primitive getter defaults are counted as returned. Repeated getters are separate reads. Neither this nor
  * the memory projection measures protocol traffic, buffering, copies, server work or in-process field accesses. */
private[chronicle] final class ManifestArchiveBaselineTraffic(jdbc: Boolean) extends JdbcConnectionFactory {
  import ManifestArchiveBaselineTraffic.*

  private final class Row {
    var idRead = false
    var id: Option[UUID] = None
    var indexSource: Option[Boolean] = None
    var windowRows: Option[Long] = None
    val bytes = mutable.Map.empty[String,Long]
    var unmeasured = 0
  }
  private final class Execution(val phase: String,val tagConstruction: Option[String]) {
    val rows = mutable.ArrayBuffer.empty[Row]
    var failed = false
  }
  private final class Reading {
    val executions = mutable.ArrayBuffer.empty[Execution]
    var snapshots = 0
    var heads = 0
    var metadata = 0L
    var generatedTags = 0L
    var fieldStatements = 0
    var fieldHeads = 0
    var fieldMetadata = 0L
    var tagProjections = 0
    var fieldTags = 0L
    var sharedPageCursor = false
    val retrievalCursors = mutable.Map.empty[String,String]
  }
  private var active: Option[Reading] = None

  def measured[A](shared: Boolean)(work: => A)(delivery: A => Option[Set[UUID]]): (A,Json) = {
    require(active.isEmpty,"nested archive baseline observation")
    val reading = new Reading
    active = Some(reading)
    val answer = try work finally active = None
    (answer,report(reading,delivery(answer),shared))
  }

  def presented(snapshot: MemoryReading): Unit = active.foreach { a =>
    a.snapshots += 1
    a.heads += snapshot.heads.size
    snapshot.heads.foreach { h =>
      a.metadata += bytes(Wire.encode(Metadata.codecJson,h.request.metadata).noSpaces)
      a.generatedTags += h.indexed.iterator.flatMap(_.tags).map(bytes).sum
    }
  }

  def fieldStatement(): Unit = active.foreach(_.fieldStatements += 1)
  def fieldHead(metadata: Metadata): Unit = active.foreach { a =>
    a.fieldHeads += 1
    a.fieldMetadata += bytes(Wire.encode(Metadata.codecJson,metadata).noSpaces)
  }
  def fieldTags(tags: List[String]): Unit = active.foreach { a =>
    a.tagProjections += 1
    a.fieldTags += tags.map(bytes).sum
  }

  private def report(read: Reading,delivery: Option[Set[UUID]],shared: Boolean): Json = if(!jdbc)
    Json.obj("jdbc" -> Json.Null,"legacySnapshotCalls" -> number(read.snapshots),
      "snapshotHeadsPresented" -> number(read.heads),"snapshotHeadMetadataJsonUtf8" -> number(read.metadata),
      "snapshotGeneratedTagUtf8Presented" -> number(read.generatedTags),"joinedSnapshots" -> Json.Null,
      "joinedFieldStatements" -> (if(shared) number(read.fieldStatements) else Json.Null),
      "joinedFieldHeads" -> (if(shared) number(read.fieldHeads) else Json.Null),
      "joinedFieldMetadataJsonUtf8" -> (if(shared) number(read.fieldMetadata) else Json.Null),
      "joinedTagProjections" -> (if(shared) number(read.tagProjections) else Json.Null),
      "joinedMergedTagUtf8" -> (if(shared) number(read.fieldTags) else Json.Null),
      "snapshotMessageHistoryPieceBytes" -> Json.Null,"internalTouches" -> Json.Null)
  else {
    val count = read.executions.groupBy(_.phase).toList.sortBy(_._1).map { (phase,sent) =>
      phase -> Json.obj("executions" -> number(sent.size),"failed" -> number(sent.count(_.failed)))
    }
    val lastList = read.executions.findLast(e => e.phase=="list-rows" && e.rows.nonEmpty)
    val materialized = read.executions.flatMap(e => e.rows.map { row =>
      val kind = e.phase match {
        case "shared-candidate-refs" | "shared-word-members" if row.indexSource.contains(false) => s"${e.phase}-empty-frame"
        case "shared-page-fetch" if !row.idRead => "shared-page-frame"
        case "shared-page-fetch" if row.id.isEmpty => "shared-empty-count-frame"
        case "shared-page-fetch" => delivery match {
          case Some(ids) if ids(row.id.get) => "shared-page-delivered"
          case Some(_) => "shared-page-lookahead"
          case None => "shared-page-undelivered"
        }
        case "list-rows" if row.idRead && row.id.isEmpty => "list-empty-count-frame"
        case "list-rows" if !lastList.contains(e) => "list-intermediate"
        case "clause-page-fetch" if !row.idRead && row.bytes.contains("framing") => "clause-page-frame"
        case "witness-fetch" if row.bytes.contains("witness-fields") => "witness-values"
        case "witness-fetch" => "witness-frame"
        case "list-rows" | "clause-page-fetch" if row.id.nonEmpty => delivery match {
          case Some(ids) if ids(row.id.get) => s"${e.phase}-delivered"
          case Some(_) if e.phase=="list-rows" => "list-lookahead"
          case _ => s"${e.phase}-undelivered"
        }
        case phase => phase
      }
      kind -> row
    }).groupMap(_._1)(_._2).toList.sortBy(_._1).map { (phase,rows) =>
      val fields = rows.flatMap(_.bytes).groupMapReduce(_._1)(_._2)(_+_).toList.sortBy(_._1).map((field,count) => field -> number(count))
      phase -> Json.obj("consumedRows" -> number(rows.size),"getterBytes" -> Json.obj(fields*),
        "unmeasuredGetters" -> number(rows.map(_.unmeasured).sum))
    }
    val tags = read.executions.flatMap(_.tagConstruction).groupMapReduce(identity)(_ => 1)(_+_).toList.sortBy(_._1)
    Json.obj("sql" -> Json.obj(count*),"rows" -> Json.obj(materialized*),
      "tagConstructionStatementShapes" -> Json.obj(tags.map((kind,n) => kind -> number(n))*),
      "sharedWindowRowsReported" -> Json.fromValues(read.executions.iterator.flatMap(_.rows).flatMap(_.windowRows).map(number).toList),
      "snapshotCalls" -> Json.Null,"serverRowsVisited" -> Json.Null,"wireBytes" -> Json.Null)
  }

  // Observed statement shapes, not a plan oracle. New shapes remain visible as other.
  private def phase(sql: String,reading: Reading): String = {
    val sharedPage = sql.contains("positions AS (SELECT *,row_number()") && sql.contains("selected AS MATERIALIZED(SELECT p.page_no")
    val selectedCursor = sql.startsWith("DECLARE ch_mcp_selected_sources")
    if(selectedCursor) reading.sharedPageCursor = sharedPage
    val rankDeclare = "DECLARE pony_rank_"
    val rankFetch = "FETCH FORWARD 1 FROM pony_rank_"
    val rankClose = "CLOSE pony_rank_"
    if(sql.startsWith(rankDeclare)) {
      val cursor = sql.stripPrefix("DECLARE ").takeWhile(_!=' ')
      val kind = if(sql.endsWith("ORDER BY page.page_order,page.place")) "shared-candidate-refs"
        else if(sql.endsWith("ORDER BY page.source_key,page.clause")) "shared-word-members"
        else "shared-other-index-stream"
      reading.retrievalCursors(cursor) = kind
      s"$kind-control"
    }
    else if(sql.startsWith(rankFetch)) reading.retrievalCursors.getOrElse(sql.stripPrefix("FETCH FORWARD 1 FROM "),"other")
    else if(sql.startsWith(rankClose)) reading.retrievalCursors.remove(sql.stripPrefix("CLOSE ")).fold("other")(k => s"$k-control")
    else if(sql==Fixtures.runtimeSetupSql) "pool-setup"
    else if(sql.startsWith("SELECT indexing_revision FROM ch_security_epoch")) "epoch"
    else if(sql.startsWith("SET ") || sql.startsWith("LOCK TABLE") || sql.contains("set_config(")) "settings-locks"
    else if(sql.startsWith("DROP TABLE IF EXISTS pg_temp.ch_archive_search_page") ||
        sql.contains(" FROM ch_archive_search_page LIMIT 1") ||
        (sql.contains("sum(octet_length") && sql.contains("FROM ch_archive_search_page p"))) "list-control"
    else if(sql.startsWith("CREATE TEMP TABLE ch_archive_search_page")) "list-build"
    else if(sql.contains("counted.total,page.*") || sql.startsWith("SELECT * FROM ch_archive_search_page")) "list-rows"
    else if(sql.startsWith("FETCH FORWARD") && sql.endsWith("FROM ch_archive_search_rows")) "clause-page-fetch"
    else if(sql.startsWith("DECLARE ch_archive_search_rows") || sql.startsWith("CLOSE ch_archive_search_rows")) "clause-page-control"
    else if((sharedPage && selectedCursor) || (reading.sharedPageCursor && sql.startsWith("CLOSE ch_mcp_selected_sources"))) "shared-page-control"
    else if(sharedPage || (reading.sharedPageCursor && sql.startsWith("FETCH FORWARD") && sql.endsWith("FROM ch_mcp_selected_sources"))) "shared-page-fetch"
    else if(sql.contains("posting.ordinal AS tie_ordinal,w.slot")) "shared-piece-bind"
    else if(sql.startsWith("SELECT ch.value,posting.ordinal")) "shared-witness-fetch"
    else if(sql.contains(" AS source_bytes FROM (")) "materialization-measure"
    else if(sql.contains("SELECT c.id FROM corpus c WHERE")) "shared-field-ids"
    else if(sql.contains("pony_retrieval_")) "shared-retrieval-control"
    else if(sql.startsWith("FETCH FORWARD") && sql.endsWith("FROM ch_mcp_selected_sources")) "witness-fetch"
    else if(sql.startsWith("DECLARE ch_mcp_selected_sources") || sql.startsWith("CLOSE ch_mcp_selected_sources")) "witness-control"
    else if(sql.contains("r.last_timestamp_order::text AS last_timestamp") || sql.startsWith("SELECT s.id,i.last_timestamp_order::text AS last_timestamp")) "clause-heads"
    else if(sql.contains("ann_rows,p.session_id,p.id,p.ordinal")) "clause-candidates"
    else if(sql.contains("SELECT count(*) FROM (SELECT 1") && sql.contains("gate AS MATERIALIZED(")) "clause-count-and-estimate"
    else if(sql.contains("SELECT count(*) FROM (SELECT 1")) "completion-count"
    else if(sql.contains("SELECT s.owner,i.metadata FROM ch_sources s") && sql.contains("AS sort_value")) "column-anchor"
    else if(sql.contains(" AS source_value FROM (")) "witness-values"
    else "other"
  }

  private def tagShape(sql: String): Option[String] = Option.when(sql.contains("jsonb_array_elements_text") && sql.contains("generated.tag")) {
    if(sql.contains(" AS tags") && (sql.contains("tag_values ORDER BY lower") || sql.contains("values_at_head"))) "whole-tag-relation"
    else "page-or-anchor-tag-projection"
  }

  private def proxy[A](of: Class[A])(call: (Method,Array[AnyRef]) => AnyRef): A =
    Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](of),(_,method,args) => call(method,Option(args).getOrElse(Array.empty[AnyRef]))).asInstanceOf[A]
  private def forward(target: AnyRef,method: Method,args: Array[AnyRef]): AnyRef =
    try method.invoke(target,args*) catch { case e: InvocationTargetException => throw e.getCause }

  def open(url: String,properties: Properties): Connection = {
    val c = DriverManager.getConnection(url,properties)
    proxy(classOf[Connection]) { (method,args) =>
      (method.getName,forward(c,method,args)) match {
        case ("prepareStatement",s: PreparedStatement) => statement(classOf[PreparedStatement],s,Some(args(0).asInstanceOf[String]))
        case ("createStatement",s: Statement) => statement(classOf[Statement],s,None)
        case (_,answer) => answer
      }
    }
  }

  private val execute = Set("execute","executeQuery","executeUpdate","executeLargeUpdate","executeBatch","executeLargeBatch")
  private def statement[A <: Statement](of: Class[A],s: A,prepared: Option[String]): A = {
    var last: Option[Execution] = None
    proxy(of) { (method,args) =>
      val name = method.getName
      if(execute(name)) last = active.map { read =>
        val sql = prepared.orElse(args.headOption.collect { case text: String => text }).getOrElse("")
        val sent = new Execution(phase(sql,read),tagShape(sql)); read.executions += sent; sent
      }
      val answer = try forward(s,method,args) catch {
        case scala.util.control.NonFatal(error) =>
          if(execute(name)) last.foreach(_.failed = true)
          throw error
      }
      answer match {
        case r: ResultSet if last.isDefined && (execute(name) || name=="getResultSet") => result(r,last.get)
        case other => other
      }
    }
  }

  private def result(r: ResultSet,sent: Execution): ResultSet = {
    var current: Option[Row] = None
    proxy(classOf[ResultSet]) { (method,args) =>
      val name = method.getName
      val value = forward(r,method,args)
      if(name=="next") {
        current = Option.when(value==java.lang.Boolean.TRUE) { val row = new Row; sent.rows += row; row }
      } else if(name.startsWith("get") && args.nonEmpty) current.foreach { row =>
        val column = args(0).toString
        if(column=="id" && name=="getObject") { row.idRead = true; row.id = Option(value).collect { case id: UUID => id } }
        if((sent.phase=="shared-candidate-refs" || sent.phase=="shared-word-members") && column=="source_id")
          row.indexSource = Some(value!=null)
        if(sent.phase=="shared-candidate-refs" && column=="leg_rows" && name=="getLong")
          row.windowRows = Some(value.asInstanceOf[java.lang.Long].longValue)
        if(sent.phase=="shared-page-fetch" && column=="source_value" && value.isInstanceOf[String]) {
          row.idRead = true
          row.id = Wire.parse(value.asInstanceOf[String]).hcursor.get[Option[String]]("id").toOption.flatten.map(UUID.fromString)
        }
        val field = if(column=="tag_values") "tags"
          else if(column=="witnesses" || column.startsWith("literal_") || column.startsWith("word_")) "evidence-references"
          else sent.phase match {
            case "clause-heads" => "head-id-order-flags"
            case "clause-candidates" if column!="ann_rows" && !(column=="session_id" && value==null) => "piece-references"
            case "clause-page-fetch" if column=="page_bytes" => "framing"
            case "clause-page-fetch" | "list-rows" if column!="total" && !column.startsWith("ann_rows") => "page-fields"
            case "witness-fetch" if column=="source_value" => "witness-fields"
            case "shared-witness-fetch" if column=="value" => "witness-fields"
            case "shared-page-fetch" if column=="source_value" => "page-fields-json"
            case "shared-field-ids" => "head-ids"
            case "shared-candidate-refs" | "shared-word-members" => "index-references"
            case "shared-piece-bind" => "publication-posting-fields"
            case _ => "framing-or-control"
          }
        logical(value) match {
          case Some(size) => row.bytes(field) = row.bytes.getOrElse(field,0L)+size
          case None => row.unmeasured += 1
        }
      }
      value
    }
  }
}

private[chronicle] object ManifestArchiveBaselineTraffic {
  def bytes(text: String): Long = text.getBytes(UTF_8).length.toLong
  def number(n: Long): Json = Json.fromLong(n)
  private def logical(value: AnyRef): Option[Long] = value match {
    case null => Some(0L)
    case text: String => Some(bytes(text))
    case raw: Array[Byte] => Some(raw.length.toLong)
    case scalar: (java.lang.Number | java.lang.Boolean | UUID) => Some(bytes(scalar.toString))
    case _ => None
  }
}
