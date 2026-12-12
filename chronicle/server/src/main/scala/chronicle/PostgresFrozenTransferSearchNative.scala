package chronicle

import chronicle.api.{Completion, ContentView, Metadata, SessionInfo, SourceIdentity}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import PostgresFrozenTransferRead.{Ordered, Query, requireOrders, requireRead}
import PostgresTransferFence.ReadSession
import PostgresTransferOrderSeam.{Heap, HeapFile}
import PostgresTransferRenderSeam.Renderer
import java.sql.{ResultSet, SQLException}
import java.util.UUID
import ponygirls.auth.{IndexingPreferenceSql, IndexingService}
import ponygirls.retrieval.{RetrievalError, UnavailableReason}
import ponygirls.retrieval.postgres.ManifestTransferSearch as Library
import scala.util.control.NonFatal

private[chronicle] object PostgresFrozenTransferSearchNative {
  val Sources = "ch_sources"
  val Revisions = "ch_revisions"
  val RevisionInfo = "ch_revision_info"
  val Generations = "ch_generations"
  val Lineage = "ch_generation_lineage"
  val Segments = "ch_lineage_segments"
  val Chunks = "ch_chunks"
  val Tags = "ch_generation_tags"
  val LineageTags = "ch_lineage_tags"
  val Users = "ch_users"
  val Members = "ch_members"
  val Attempts = "ch_pieces_preparation"
  val Preferences = "ponygirls_indexing_preferences"
  val Targets = "ch_owner_targets"

  final case class Source(id: UUID, owner: String, revision: Int, published: Option[UUID], tombstone: Boolean) {
    override def toString: String = "SearchSource(<redacted>)"
  }
  final case class Generation(id: UUID, session: UUID, revision: Int, profile: String, retired: Boolean, currentFormat: Boolean,
    lineage: Option[(UUID,Int)]) {
    override def toString: String = "SearchGeneration(<redacted>)"
  }
  final case class Tag(at: Library.Tuple, value: String) {
    override def toString: String = "SearchTag(<redacted>)"
  }
  val heads = SessionProjection.headsNamespace
  val pieces = SessionProjection.piecesNamespace
  val namespaces = Vector(heads,pieces)

  def boundary[A](kind: Kind)(read: => A): A = try read catch {
    case e: TransferFailure => throw e
    case e: SQLException =>
      val code = e.getSQLState match {
        case "55P03" | "57014" | "40P01" | "25P04" => Refusal.SourceBusy
        case "54000" | "54001" => Refusal.Limit
        case _ => Refusal.SourceLayout
      }
      throw TransferFailure(code,Some(kind))
    case _: RetrievalError => throw TransferFailure(Refusal.InvalidRecord,Some(kind))
    case NonFatal(_) => throw TransferFailure(Refusal.InvalidRecord,Some(kind))
  }

  // Bound materialization separately from output framing. There is one meter per checked read,
  // including its rejected candidates, repeat probes and retained descriptors.
  final class Budget(kind: Kind) extends Library.Charge {
    private val byteCap = (256L * BlockBytes).min(Runtime.getRuntime.maxMemory()/4)
    private val rowCap = 32768
    private var bytes = 0L
    private var rows = 0
    def nativeBytes: Long = bytes
    def visits: Int = rows
    def visit(maxRows: Int): Unit = {
      requireRead(maxRows >= 0 && maxRows <= rowCap-rows,Refusal.Limit,kind)
      rows += maxRows
    }
    def allocate(n: Long): Unit = {
      requireRead(n >= 0 && n <= byteCap-bytes,Refusal.Limit,kind)
      bytes += n
    }
  }

  final class Read(val s: ReadSession, val kind: Kind, renderer: Renderer) {
    val budget = new Budget(kind)
    val lib = new Library.Reader(s.connection,s.table,budget)
    private def t(name: String): String = s.table(name)
    def check(ok: Boolean, code: Refusal = Refusal.InvalidRecord): Unit = requireRead(ok,code,kind)
    def need[A](x: Option[A], code: Refusal = Refusal.MissingLink): A = x.getOrElse(throw TransferFailure(code,Some(kind)))
    private def uuid(r: ResultSet, column: Int): UUID = r.getObject(column,classOf[UUID])
    private def uid(r: ResultSet, column: String): UUID = r.getObject(column,classOf[UUID])
    def rows[A](sql: String,args: Seq[Sql.Param],max: Int)(decode: ResultSet => A): Vector[A] = {
      budget.visit(max)
      val result = Sql.rows(s.connection,sql,args*)(decode).toVector
      check(result.size <= max,Refusal.SourceLayout)
      result
    }
    def one[A](sql: String,args: Sql.Param*)(decode: ResultSet => A): Option[A] = rows(sql,args,1)(decode).headOption
    def sized[A](tail: String,args: Seq[Sql.Param],max: Int,size: String,columns: String)(decode: ResultSet => A): Vector[A] = {
      val lengths = rows(s"SELECT 256+($size) $tail",args,max)(_.getLong(1))
      lengths.foreach(budget.allocate)
      val got = if (lengths.isEmpty) Vector.empty else rows(s"SELECT $columns $tail",args,max)(decode)
      check(lengths.size == got.size,Refusal.SourceChanged)
      got
    }
    def len(name: String): String = s"coalesce(pg_catalog.octet_length($name)::bigint,0)"
    private var checkedOrders = Set.empty[(String,Vector[String])]
    def orders(os: (String,Vector[String])*): Unit = {
      val next = os.filterNot(checkedOrders)
      if (next.nonEmpty) {
        budget.visit(next.size)
        requireOrders(s,next.toVector.map(Ordered.apply))
        checkedOrders ++= next
      }
    }
    private var heaps = Map.empty[HeapFile,Heap]
    def dependOn(prior: Set[Heap]): Unit = { heaps ++= prior.iterator.map(h => h.identity -> h) }
    def physicalOrder(): Unit = {
      Sql.exec(s.connection,"SET LOCAL enable_seqscan=off")
      Sql.exec(s.connection,"SET LOCAL enable_bitmapscan=off")
    }
    private var checkedNative = Set.empty[String]
    /** Require the product's exact key directions, not an independent choice of direction per column. */
    def nativeIndex(table: String,index: String,columns: Vector[String],predicate: Option[String],descendingLast: Boolean = false): Unit = {
      if (!checkedNative(index)) {
        t(table)
        val present = one("""SELECT EXISTS(
          SELECT 1 FROM pg_catalog.pg_class t JOIN pg_catalog.pg_namespace n ON n.oid=t.relnamespace
          JOIN pg_catalog.pg_index i ON i.indrelid=t.oid JOIN pg_catalog.pg_class ix ON ix.oid=i.indexrelid
          JOIN pg_catalog.pg_am am ON am.oid=ix.relam WHERE n.nspname=? AND t.relname=? AND ix.relname=?
          AND t.relkind='r' AND t.relpersistence='p' AND NOT t.relrowsecurity
          AND i.indisvalid AND i.indisready AND i.indislive AND i.indnkeyatts=? AND am.amname='btree'
          AND coalesce(pg_catalog.pg_get_expr(i.indpred,i.indrelid),'')=?
          AND NOT EXISTS (SELECT 1 FROM pg_catalog.unnest(string_to_array(?,',')) WITH ORDINALITY AS p(col,n)
            LEFT JOIN pg_catalog.pg_attribute a ON a.attrelid=t.oid AND a.attname=p.col
            WHERE a.attnum IS NULL OR i.indkey[p.n::int-1]<>a.attnum
              OR i.indoption[p.n::int-1]<>CASE WHEN ? AND p.n=i.indnkeyatts THEN 3 ELSE 0 END
              OR i.indcollation[p.n::int-1]<>a.attcollation
              OR NOT EXISTS (SELECT 1 FROM pg_catalog.pg_opclass oc WHERE oc.oid=i.indclass[p.n::int-1] AND oc.opcdefault)))""",
          s.schema,table,index,columns.size,predicate.getOrElse(""),columns.mkString(","),descendingLast)(_.getBoolean(1))
        check(present.contains(true),Refusal.SourceLayout)
        checkedNative += index
      }
    }
    def nativeHeadOrder(): Unit = {
      orders(Library.Heads -> Vector("namespace","source_id"))
      val seek = one("""SELECT EXISTS(
        SELECT 1 FROM pg_catalog.pg_class t JOIN pg_catalog.pg_namespace n ON n.oid=t.relnamespace
        JOIN pg_catalog.pg_index i ON i.indrelid=t.oid JOIN pg_catalog.pg_class ix ON ix.oid=i.indexrelid
        JOIN pg_catalog.pg_am am ON am.oid=ix.relam
        JOIN pg_catalog.pg_attribute a ON a.attrelid=t.oid AND a.attname='namespace'
        JOIN pg_catalog.pg_attribute b ON b.attrelid=t.oid AND b.attname='raw_source' AND b.atttypid='pg_catalog.bytea'::regtype
        WHERE n.nspname=? AND t.relname=? AND t.relkind='r' AND t.relpersistence='p' AND NOT t.relrowsecurity
          AND i.indisvalid AND i.indisready AND i.indislive AND i.indpred IS NULL AND am.amname='btree'
          AND i.indnkeyatts=2 AND i.indkey[0]=a.attnum AND i.indkey[1]=b.attnum
          AND i.indcollation[0]=a.attcollation AND i.indcollation[1]=0 AND i.indoption[0]=0 AND i.indoption[1]=0
          AND EXISTS (SELECT 1 FROM pg_catalog.pg_opclass oc WHERE oc.oid=i.indclass[0] AND oc.opcdefault)
          AND EXISTS (SELECT 1 FROM pg_catalog.pg_opclass oc WHERE oc.oid=i.indclass[1] AND oc.opcdefault))""",s.schema,Library.Heads)(_.getBoolean(1))
      check(seek.contains(true),Refusal.SourceLayout)
    }
    private val sourceColumns = "id,owner,revision,published,tombstone"
    private def sourceRow(r: ResultSet): Source = Source(uuid(r,1),r.getString(2),r.getInt(3),Option(uuid(r,4)),r.getBoolean(5))
    def sources(after: Option[UUID],limit: Int): Vector[Source] = {
      val seek = after.fold("")(_ => "WHERE id>?")
      sized(s"FROM ONLY ${t(Sources)} $seek ORDER BY id LIMIT ?",after.toVector :+ limit,limit,s"${len("owner")}*8",sourceColumns)(sourceRow)
    }
    def source(id: UUID): Option[Source] = {
      orders(Sources -> Vector("id"))
      sized(s"FROM ONLY ${t(Sources)} WHERE id=?",List(id),1,s"${len("owner")}*8",sourceColumns)(sourceRow).headOption
    }
    def head(namespace: String,id: UUID): Option[Library.Head] = {
      orders(Library.Heads -> Vector("namespace","source_id"))
      lib.head(namespace,id)
    }
    def generation(id: UUID): Option[Generation] = {
      orders(Generations -> Vector("id"))
      sized(s"FROM ONLY ${t(Generations)} WHERE id=?",List(id),1,
      s"${len("profile")}*8",s"id,session_id,revision,profile,retired,passage_format IN ${GenerationRows.formatsSql},lineage,lineage_version") { r =>
      val version = Option(r.getObject(8,classOf[java.lang.Integer])).map(_.intValue())
      Generation(uuid(r,1),uuid(r,2),r.getInt(3),r.getString(4),r.getBoolean(5),r.getBoolean(6),version.map(v => uuid(r,7) -> v))
      }.headOption
    }
    def generationKeys(after: Option[UUID],limit: Int): Vector[(UUID,UUID)] = {
      val seek = after.fold("")(_ => "WHERE id>?")
      rows(s"SELECT id,session_id FROM ONLY ${t(Generations)} $seek ORDER BY id LIMIT ?",after.toVector :+ limit,limit)(r => (uuid(r,1),uuid(r,2)))
    }
    def revisionSession(after: Option[UUID]): Option[UUID] = {
      val seek = after.fold("")(_ => "WHERE session_id>?")
      one(s"SELECT session_id FROM ONLY ${t(Revisions)} $seek ORDER BY session_id,revision LIMIT 1",after.toSeq*)(uuid(_,1))
    }
    def revisionBinding(id: RevisionId): UUID = {
      orders(Revisions -> Vector("session_id","revision"))
      need(one(s"SELECT binding_id FROM ONLY ${t(Revisions)} WHERE session_id=? AND revision=?",id.session,id.revision)(uuid(_,1)))
    }
    def revisionExists(source: Source): Boolean = {
      orders(Revisions -> Vector("session_id","revision"))
      one(s"SELECT true FROM ONLY ${t(Revisions)} WHERE session_id=? AND revision=?",source.id,source.revision)(_.getBoolean(1)).contains(true)
    }
    private def json(id: UUID, revision: Int, col: String): io.circe.Json = {
      orders(RevisionInfo -> Vector("session_id","revision"))
      budget.visit(3)
      val plan = Query(s"SELECT $col FROM ONLY ${t(RevisionInfo)} WHERE session_id=? AND revision=?",List(id,revision))
      val datum = renderer.admit(s,kind,plan)
      val n = datum.nativeCharge
      budget.allocate(n.storedBytes + n.expandedBytes * 24 + n.textBytes * 8)
      datum.prove().json
    }
    def metadata(id: UUID,revision: Int): Metadata = Wire.decode(Metadata.codecJson,json(id,revision,"metadata"))
    def headProjection(source: Source): ponygirls.retrieval.SourceProjection = {
      orders(RevisionInfo -> Vector("session_id","revision"))
      val (completion,redacted,stamp) = need(sized(s"FROM ONLY ${t(RevisionInfo)} WHERE session_id=? AND revision=?",
        List(source.id,source.revision),1,s"(${len("last_timestamp")}+${len("completion")})*8","completion,redacted,last_timestamp") { r =>
        (need(Completion.parse(r.getString(1)),Refusal.InvalidRecord),r.getBoolean(2),Option(r.getString(3)).map(java.time.Instant.parse))
      }.headOption)
      val identity = Wire.decode(SourceIdentity.codecJson,json(source.id,source.revision,"source"))
      val info = SessionInfo(ContentView(source.revision,None),source.id,source.owner,source.revision,None,
        metadata(source.id,source.revision),identity,completion,redacted)
      SessionProjection.liveHead(info,stamp)
    }
    def ownerEnabled(owner: String): Boolean = {
      orders(Users -> Vector("id"))
      one(s"SELECT enabled FROM ONLY ${t(Users)} WHERE id=?",owner)(_.getBoolean(1)).contains(true)
    }
    def target(owner: String): Option[Long] = Option.when(ownerEnabled(owner)) {
      orders(Targets -> Vector("owner"))
      need(one(s"SELECT epoch FROM ONLY ${t(Targets)} WHERE owner=?",owner)(_.getLong(1)))
    }
    def allows(owner: String,default: Boolean): Boolean = {
      orders(Preferences -> Vector("service","owner_key"))
      val pred = IndexingPreferenceSql.allowsAllSql(IndexingService.Chronicle,default,"ARRAY[owner.key]")
        .replace(s"LEFT JOIN $Preferences AS",s"LEFT JOIN ONLY ${t(Preferences)} AS")
      one(s"SELECT $pred FROM (VALUES (?::text)) owner(key)",IndexingPreferenceSql.ownerKey(owner))(_.getBoolean(1)).get
    }
    def groupMember(account: String, group: UUID): Boolean = {
      orders(Members -> Vector("group_id","user_id"))
      one(s"SELECT true FROM ONLY ${t(Members)} WHERE group_id=? AND user_id=?",group,account)(_.getBoolean(1)).contains(true)
    }
    def directoryAccounts(after: Option[String],limit: Int): Vector[(String,Boolean)] = {
      val seek = after.fold("")(_ => "WHERE id>?")
      sized(s"FROM ONLY ${t(Users)} $seek ORDER BY id LIMIT ?",after.toVector :+ limit,limit,s"${len("id")}*8","id,enabled") { r =>
        (r.getString(1),r.getBoolean(2))
      }
    }
    def directoryMembers(after: Option[(UUID,String)],limit: Int): Vector[(UUID,String)] = {
      val seek = after.fold("")(_ => "WHERE (group_id,user_id)>(?,?)")
      sized(s"FROM ONLY ${t(Members)} $seek ORDER BY group_id,user_id LIMIT ?",after.toVector.flatMap((id,u) => Vector[Sql.Param](id,u)) :+ limit,
        limit,s"${len("user_id")}*8","group_id,user_id")(r => (uuid(r,1),r.getString(2)))
    }
    private def lineageCount(g: Generation): Option[Long] = {
      orders(Lineage -> Vector("generation"))
      one(s"SELECT pieces FROM ONLY ${t(Lineage)} WHERE generation=?",g.id)(_.getLong(1))
    }
    def publicationCount(g: Generation): Long = lineageCount(g)
      .getOrElse {
        nativeIndex(Chunks,"ch_chunks_order",Vector("generation","ordinal"),None)
        one(s"SELECT ordinal FROM ONLY ${t(Chunks)} WHERE generation=? ORDER BY ordinal DESC LIMIT 1",g.id)(_.getLong(1)+1).getOrElse(0L)
      }
    /** Same bounded entrance facts as the product Fill plan, never the many-row coverage walk. */
    def fillCount(g: Generation): Option[Long] = {
      val held = lineageCount(g)
      nativeIndex(Chunks,"ch_chunks_order",Vector("generation","ordinal"),None)
      val lowest = one(s"SELECT ordinal FROM ONLY ${t(Chunks)} WHERE generation=? ORDER BY ordinal LIMIT 1",g.id)(_.getLong(1))
      if (held.isEmpty && lowest.exists(_ != 0)) return None
      val count = held.getOrElse(publicationCount(g))
      val tail = g.lineage.filter(_._2 > 0) match {
        case None => Option.when(!lowest.exists(_ < 0))(g.id)
        case Some((lineage,_)) =>
          openSegments()
          rows(s"""SELECT lo_major,lo,hi_major,hi,origin FROM ONLY ${t(Segments)} WHERE lineage=? AND kind='piece'
            AND since IS NOT NULL AND until IS NULL AND (hi_major,hi)>(0,?::bigint) ORDER BY hi_major,hi LIMIT 2""",
            List(lineage,count),2)(r => (r.getInt(1),r.getLong(2),r.getInt(3),r.getLong(4),uuid(r,5))) match {
            case Vector((0,lo,GenerationRows.openMajor,GenerationRows.openEnd,origin)) if lo <= count => Some(origin)
            case _ => None
          }
      }
      tail.filterNot(id => one(s"SELECT true FROM ONLY ${t(Chunks)} WHERE generation=? AND ordinal>=? LIMIT 1",id,count)(_.getBoolean(1)).nonEmpty).map(_ => count)
    }
    private def openSegments(): Unit = nativeIndex(Segments,"ch_lineage_segments_open",Vector("lineage","kind","hi_major","hi"),
      Some("((since IS NOT NULL) AND (until IS NULL))"))

    /** Source-side comparison of the logical piece without copying the archive body's full text
      * to JDBC. Both JSONB selections are charged against the containing datum before detoast. */
    def archiveEvidence(id: UUID): (UUID,UUID,String,List[String],ValueRef) = {
      orders(Chunks -> Vector("id"))
      val tail = s"FROM ONLY ${t(Chunks)} WHERE id=?"
      val charged = need(one(s"SELECT ${PostgresFrozenTransferRead.packedJsonbBytes("value")} $tail",id)(_.getLong(1)))
      budget.allocate(Math.multiplyExact(charged,2))
      val ref = need(one(s"""WITH chosen(raw) AS MATERIALIZED(SELECT pg_catalog.convert_to(value->>'text','UTF8') $tail)
        SELECT octet_length(raw)::bigint,pg_catalog.sha256(raw) FROM chosen WHERE raw IS NOT NULL""",id) { r =>
        ValueRef(r.getLong(1),Digest(r.getBytes(2).toVector))
      },Refusal.InvalidRecord)
      budget.visit(3)
      val plan = Query(s"""SELECT pg_catalog.jsonb_build_object('id',value->'id','session',value->'sessionId',
        'summary',value->'summary','tags',value->'tags') $tail""",List(id))
      val admitted = renderer.admit(s,kind,plan)
      val n = admitted.nativeCharge
      budget.allocate(n.storedBytes + n.expandedBytes * 24 + n.textBytes * 8)
      val data = admitted.prove().json.hcursor
      (UUID.fromString(data.get[String]("id").toOption.get),UUID.fromString(data.get[String]("session").toOption.get),
        data.get[String]("summary").toOption.get,data.get[List[String]]("tags").toOption.get,ref)
    }
    def archivePiece(g: Generation, id: UUID, slot: Int): PieceId = {
      orders(Chunks -> Vector("id"))
      val (origin,ordinal) = need(one(s"SELECT generation,ordinal FROM ONLY ${t(Chunks)} WHERE id=?",id)(r => (uuid(r,1),r.getInt(2))))
      check(ordinal == slot,Refusal.InvalidDensity)
      g.lineage match {
        case None => check(origin == g.id,Refusal.MissingLink)
        case Some((lineage,version)) =>
          openSegments()
          val ranges = rows(s"""SELECT origin,since,lo_major,lo FROM ONLY ${t(Segments)} WHERE lineage=? AND kind='piece'
            AND since IS NOT NULL AND until IS NULL AND (hi_major,hi)>(0,?::bigint) ORDER BY hi_major,hi LIMIT 2""",List(lineage,slot),2) { r =>
            (uuid(r,1),r.getInt(2),r.getInt(3),r.getLong(4))
          }
          check(ranges.headOption.exists { case (member,since,major,low) => member == origin && since <= version && major == 0 && low <= slot },Refusal.MissingLink)
      }
      PieceId(origin,ordinal,id)
    }
    def tagRelation(g: Generation): (String,String,UUID) = g.lineage match {
      case Some((lineage,_)) => (LineageTags,"lineage",lineage)
      case None => (Tags,"generation",g.id)
    }
    private def tid(r: ResultSet,block: Int,slot: Int): Library.Tuple = Library.Tuple(r.getLong(block),r.getInt(slot))
    private val tidColumns = "split_part(trim(both '()' from ctid::text),',',1)::bigint,split_part(trim(both '()' from ctid::text),',',2)::int"
    def tags(g: Generation, after: Option[String], limit: Int): Vector[Tag] = {
      val (table,parent,id) = tagRelation(g)
      val seek = after.fold("")(_ => "AND tag>?")
      sized(s"FROM ONLY ${t(table)} WHERE $parent=? $seek ORDER BY tag LIMIT ?",Vector[Sql.Param](id) ++ after :+ limit,
        limit,s"${len("tag")}*16",s"$tidColumns,tag")(r => Tag(tid(r,1,2),r.getString(3)))
    }
    def tagAt(g: Generation, at: Library.Tuple): Tag = {
      val (table,parent,id) = tagRelation(g)
      need(sized(s"FROM ONLY ${t(table)} WHERE ctid=?::tid AND $parent=?",List(s"(${at.block},${at.slot})",id),1,
        s"${len("tag")}*16",s"$tidColumns,tag")(r => Tag(tid(r,1,2),r.getString(3))).headOption,Refusal.SourceChanged)
    }
    private val heapRelations = Set(Tags,LineageTags,Library.Accounts,Library.Members)
    def capture(name: String): Heap = {
      check(heapRelations(name),Refusal.SourceLayout)
      Sql.exec(s.connection,s"LOCK TABLE ONLY ${t(name)} IN ACCESS SHARE MODE")
      val q = s"""SELECT c.oid::bigint,CASE WHEN c.reltablespace=0 THEN d.dattablespace ELSE c.reltablespace END::bigint,
        pg_catalog.pg_relation_filenode(c.oid)::bigint,pg_catalog.pg_relation_size(c.oid)/current_setting('block_size')::bigint
        FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid=c.relnamespace
        CROSS JOIN pg_catalog.pg_database d WHERE d.datname=current_database() AND n.nspname=? AND c.relname=?
          AND c.relkind='r' AND c.relpersistence='p' AND NOT c.relrowsecurity AND NOT c.relispartition
          AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_inherits i WHERE i.inhrelid=c.oid OR i.inhparent=c.oid)"""
      val found = need(one(q,s.schema,name)(r => Heap(HeapFile(r.getLong(1),r.getLong(2),r.getLong(3)),r.getLong(4))),Refusal.SourceLayout)
      heaps.getOrElse(found.identity,found)
    }
    def locked(oid: Long): Option[HeapFile] = {
      val name = one(s"""SELECT c.relname FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid=c.relnamespace
        WHERE n.nspname=? AND c.oid=?::bigint::oid""",s.schema,oid)(_.getString(1)).filter(heapRelations)
      name.map(capture).map(_.identity).filter(_.relation == oid)
    }
  }
}
