package ponygirls.retrieval.postgres

import java.nio.charset.StandardCharsets.UTF_8
import java.sql.{Connection,ResultSet,SQLException}
import ponygirls.retrieval.*

private[postgres] final class ManifestRead(c: Connection,index: PostgresRetrieval,ns: String,allowed: String => String) {
  import Jdbc.*
  import ManifestEncoding.*
  import ManifestWrite.{ReadAnalysis,ReadPiece,analysisMatches,validStored}

  private def read[A](plan: RetrievalPlan,order: String)(next: ResultSet => Option[A]): List[A] = {
    check(!c.getAutoCommit,"config","retrieval requires caller transaction")
    val query=index.guardedPage(plan)
    try rows(c,query.sql+order,query.args*) { r =>
      check(r.getBoolean("rule_ok"),"config","manifest layout or lexical rule differs; rebuild required")
      next(r)
    }.flatten
    catch { case e: SQLException if e.getSQLState=="54000" => throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded) }
  }
  private def pinOf(r: ResultSet): ManifestPin = ManifestPin(unkey(r.getString("version")),r.getString("token"))
  private def decode(r: ResultSet): ManifestRecord = {
    val raw=io.circe.parser.parse(r.getString("pairs")).toOption.get.asArray.get
    val hex=java.util.HexFormat.of()
    val attributes=raw.map { row =>
      val p=row.asArray.get
      ProjectionAttribute(AttributeKey.parse(p(0).asString.get),AttributeValue(new String(hex.parseHex(p(1).asString.get),UTF_8)))
    }
    val header=ManifestDescription(attributes,r.getString("labels").split(',').iterator.filter(_.nonEmpty).map(unkey).toSet ++
      Option.when(r.getBoolean("empty_label"))(""),r.getBoolean("eligible"),r.getBoolean("archived"),
      Option(r.getBigDecimal("expires_at")).map(x => EpochSeconds(BigDecimal(x))))
    val stage=readStage(r.getBytes("spec"))
    ManifestRecord(unkey(r.getString("source_id")),Incarnation(r.getLong("epoch"),true),ManifestHead(pinOf(r),r.getString("root")),
      stage.mode,header,stage.owners,Option(r.getBytes("admission_owner")).map(x => new String(x,UTF_8)),r.getInt("chunk_count"),r.getString("digest"))
  }
  private def selectedRecords(select: String,args: List[Value]): List[ManifestRecord] = read(RetrievalPlan(s"""WITH chosen AS MATERIALIZED($select)
    SELECT h.*,d.eligible,d.archived,d.expires_at,array_to_string(d.audience,',') AS labels,''=ANY(d.audience) AS empty_label,
    t.spec,attrs.pairs,attrs.actual,d.pair_count FROM chosen h
    LEFT JOIN pony_retrieval_mf_descriptions d ON d.namespace=h.namespace AND d.root=h.root
    LEFT JOIN pony_retrieval_mf_stages t ON t.namespace=h.namespace AND t.token=h.token
    CROSS JOIN LATERAL(SELECT coalesce(json_agg(json_build_array(p.key,encode(p.value,'hex')) ORDER BY p.ordinal),'[]')::text AS pairs,count(*) AS actual
      FROM pony_retrieval_mf_pairs p WHERE p.namespace=h.namespace AND p.root=h.root) attrs
    """,args)," ORDER BY page.raw_source") { r =>
    Option(r.getString("source_id")).map { _ =>
      if(r.getString("labels")==null || r.getBytes("spec")==null || r.getLong("actual")!=r.getLong("pair_count")) incomplete
      decode(r)
    }
  }
  def records(after: Option[String],limit: Int): List[ManifestRecord] = {
    after.foreach(source); check(limit>0,"invalid","invalid manifest records limit"); capacity(limit<=PageRows)
    val seek=if(after.nonEmpty) " AND raw_source>?" else ""
    selectedRecords(s"SELECT * FROM pony_retrieval_mf_heads WHERE namespace=?$seek ORDER BY raw_source LIMIT ?",List[Value](ns)++after.toList.map(bytes)++List(limit))
  }

  /** A point resolver for delivery and maintenance; the predecessor seek does not scan the named manifest. */
  private def addresses(head: String,ordinal: String): String = s"""LEFT JOIN LATERAL(
      SELECT * FROM pony_retrieval_mf_ranges r WHERE r.namespace=$head.namespace AND r.token=$head.token AND r.first<=$ordinal
      ORDER BY r.first DESC LIMIT 1) r ON $ordinal-r.first<r.count
    LEFT JOIN pony_retrieval_mf_pieces p ON p.namespace=r.namespace AND p.part=r.part AND p.slot=r.part_first+($ordinal-r.first)"""

  def visible(query: RetrievalQuery,id: String,hit: Option[RetrievalHit]): Boolean = {
    val encoded=source(id)
    val scope=ScopeSql.sources(ns,query.scope,true,manifest=true)
    val consent=s" AND ${allowed("s.owner_keys")}"
    val (binding,bindingArgs)=query.mode match {
      case RetrievalMode.Lexical => ("true",Nil)
      case _ => index.profile match {
        case None => ("false",Nil)
        case Some(p) => ("s.profile=? AND s.space=?",List[Value](p.id,p.space.id))
      }
    }
    val select=s"SELECT * FROM (${scope.sql}) s WHERE s.id=? AND $binding$consent"
    val args=scope.args++List(encoded)++bindingArgs
    hit match {
      case None => read(RetrievalPlan(s"SELECT 1 AS admitted FROM ($select) src",args),"")(r => Option.when(r.getInt("admitted")==1)(true)).nonEmpty
      case Some(h) =>
        val selectedProfile=index.profile.filter(_ => query.mode!=RetrievalMode.Lexical)
        if(h.profile!=selectedProfile.map(_.id) || h.embeddingSpace!=selectedProfile.map(_.space.id)) {
          index.checkManifest(c,false); false
        } else {
          val tokenized=s"SELECT s.*,s.head_generation AS token FROM ($select) s WHERE s.version=? AND s.head_generation=?"
          read(RetrievalPlan(s"""WITH pinned AS MATERIALIZED($tokenized)
            SELECT p.chunk_id,p.body,p.provenance,p.segments FROM pinned h JOIN pony_retrieval_mf_verified i
              ON i.namespace=h.namespace AND i.token=h.token AND i.chunk_id=?
            ${addresses("h","i.ordinal")} WHERE p.chunk_id=i.chunk_id${selectedProfile.fold("")(_ => " AND vector_dims(p.embedding)=?")}""",
            args++List(key(h.version),lookupId(h.generation),key(h.chunk.id))++selectedProfile.toList.map(_.space.dimensions)),"")(
            r => Option(r.getString("chunk_id")).map(_ => chunk(r)==h.chunk)).contains(true)
        }
    }
  }

  def pieces(id: String,pin: ManifestPin,first: Int,count: Int): Vector[ManifestPiece] = {
    val encoded=source(id); validatePin(pin)
    check(first>=0 && count>0 && first.toLong+count<=Int.MaxValue,"invalid","invalid manifest sample range")
    capacity(count<=PageRows)
    var mode=Option.empty[ManifestMode]
    val selected=read(RetrievalPlan(s"""WITH pinned AS MATERIALIZED(SELECT h.*,t.spec FROM pony_retrieval_mf_heads h
      LEFT JOIN pony_retrieval_mf_stages t ON t.namespace=h.namespace AND t.token=h.token
      WHERE h.namespace=? AND h.source_id=? AND h.token=? AND h.version=?),
    addressed AS MATERIALIZED(SELECT i.n,r.part,p.slot,
      octet_length(p.body)::bigint+octet_length(p.provenance)+octet_length(p.segments)+octet_length(p.chunk_id)+
      octet_length(p.offered)+coalesce(pg_column_size(p.embedding),0) AS charged
      FROM pinned h CROSS JOIN generate_series(?,?) i(n) ${addresses("h","i.n")} WHERE i.n<h.chunk_count),
    budget AS MATERIALIZED(SELECT coalesce(sum(charged),0)<=$PageBytes AS fits FROM addressed)
    SELECT h.token,CASE WHEN a.n=? THEN h.spec END AS spec,h.chunk_count,a.n,b.fits,$ReadPiece,$ReadAnalysis FROM pinned h CROSS JOIN budget b
    LEFT JOIN addressed a ON b.fits LEFT JOIN pony_retrieval_mf_pieces p ON p.namespace=h.namespace AND p.part=a.part AND p.slot=a.slot
    """,List(ns,encoded,lookupId(pin.id),key(pin.version),first,first+count-1,first))," ORDER BY page.n") { r =>
      Option(r.getString("token")).map { _ =>
        check(first.toLong+count<=r.getInt("chunk_count"),"invalid","manifest sample lies outside the version")
        capacity(r.getBoolean("fits"))
        if(r.getString("chunk_id")==null) incomplete
        mode=mode.orElse(Option(r.getBytes("spec")).map(readStage(_).mode))
        val input=chunk(r); val v=readVector(r)
        if(!analysisMatches(r,input) || !validStored(mode.getOrElse(incomplete),v)) incomplete
        ManifestPiece(r.getInt("n"),input.id,StageProgress.pieceDigest(input,v),v.nonEmpty)
      }
    }.toVector
    if(selected.isEmpty) conflict
    if(selected.size!=count) incomplete
    selected
  }
  // Compare exact raw fields in the store rather than hydrating a potentially larger retained piece.
  private def samePieces(id: String,pin: ManifestPin,chunks: List[InputChunk]): Boolean = {
    val pending=chunks.iterator.zipWithIndex.map { (input,ordinal) =>
      val p=input.provenance
      RetrievalChecks.encodable(p.field); p.pointer.foreach(RetrievalChecks.encodable)
      val fields=List[Value](ordinal,key(input.id),bytes(input.text),provenance(p),LexicalColumns.segmentBytes(input.segments))
      val charge=RowFramingBytes+fields.iterator.map(rowBytes).sum
      capacity(charge<=PageBytes)
      (charge,fields)
    }.buffered
    var same=true
    while(same && pending.hasNext) {
      val args=List.newBuilder[Value]
      var used=0L
      var size=0
      while(size<PageRows && pending.hasNext && used+pending.head._1<=PageBytes) {
        val (charge,fields)=pending.next()
        used+=charge; size+=1; args++=fields
      }
      val values=List.fill(size)("(?::int,?::text,?::bytea,?::bytea,?::bytea)").mkString(",")
      same=read(RetrievalPlan(s"""WITH pinned AS MATERIALIZED(SELECT h.namespace,h.token FROM pony_retrieval_mf_heads h
          WHERE h.namespace=? AND h.source_id=? AND h.token=? AND h.version=?),
        wanted(n,chunk_id,body,provenance,segments) AS (VALUES $values)
        SELECT coalesce(bool_and(coalesce((p.chunk_id,p.body,p.provenance,p.segments)=
          (i.chunk_id,i.body,i.provenance,i.segments),false)),false) AS same
        FROM pinned h CROSS JOIN wanted i ${addresses("h","i.n")}""",
        List[Value](ns,id,pin.id,key(pin.version))++args.result()),"")(r => Some(r.getBoolean("same"))).contains(true)
    }
    same
  }
  def outstanding(sources: Seq[SourceProjection]): Outstanding = {
    check(sources.map(_.id).distinct.size==sources.size,"invalid","a source is asked for once")
    index.checkManifest(c,false)
    Outstanding(sources.iterator.filter { input =>
      try {
        val id=source(input.id); opaque(input.version)
        val metadata=validateDescription(ManifestDescription(input.attributes,input.audience,input.eligible,input.archived,input.expiresAt))
        !selectedRecords("SELECT * FROM pony_retrieval_mf_heads WHERE namespace=? AND source_id=?",List(ns,id)).headOption.exists { h =>
          val compatible=h.mode match { case ManifestMode.WordsOnly => true; case ManifestMode.Vectors(p,_) => index.profile.contains(p) }
          h.head.pin.version==input.version && h.description==metadata && h.owners==input.owners && h.admissionOwner==input.admissionOwner &&
            h.chunkCount==input.chunks.size && compatible && samePieces(id,h.head.pin,input.chunks)
        }
      } catch { case e: RetrievalError if e.code=="invalid" || e.reason.contains(UnavailableReason.Incomplete) => true }
    }.map(_.id).toSet,Set.empty)
  }
}
