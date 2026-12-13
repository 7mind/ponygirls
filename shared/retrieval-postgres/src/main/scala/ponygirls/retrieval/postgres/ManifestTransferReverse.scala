package ponygirls.retrieval.postgres

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.{Connection, ResultSet, SQLException}
import java.util.UUID
import scala.util.control.NonFatal
import ponygirls.retrieval.*
import ManifestTransferSearch.{Admission, Charge, Tuple}

/** Census only: stored keys, even for unattached or retired rows. The caller supplies a guarded
  * resolver and holds the exact Frozen witness excluding writes throughout each read and across
  * resumes. These checks do not establish that witness, or determine what must be exported. */
object ManifestTransferReverse {
  import Jdbc.*
  import ManifestEncoding.incomplete
  import ManifestTransferSearch.{Accounts, Descriptions, Heads, Lives, Members, Pairs, Parts, Pieces, Ranges, Stages, Verified, Versions}

  private val CarriedAppends = "pony_retrieval_mf_carried_appends"
  private val PairPages = "pony_retrieval_mf_pair_pages"
  /** Maximum candidates in either census probe (not a limit on any stored population). */
  val MaxPage = 8

  type VersionKey = (String, Long, String)
  type PositionKey = (String, Int)

  private case class Scope(table: String, namespace: String, prefix: Option[String])
  // Keep the stored key, not the decoded source or a derived frontier. Scope also distinguishes a
  // token's nested seek from a whole-namespace seek on the same table.
  final class Cursor[K] private[ManifestTransferReverse] (val key: K, private[ManifestTransferReverse] val scope: Scope)
  final case class Version(at: Cursor[VersionKey], source: UUID, latest: String, installed: Boolean, binding: Vector[Byte]) {
    override def toString: String = "CensusVersion(<redacted>)"
  }
  final case class Stage(at: Cursor[String], source: UUID, epoch: Long, parent: Option[String], sealedVersion: Boolean,
    retired: Boolean, root: String, appended: StageProgress, checked: StageProgress)
  final case class Range[K](at: Cursor[K], count: Int, part: String, partFirst: Int, endDigest: String, carryDigest: Option[String])
  final case class CarriedAppend(at: Cursor[PositionKey], count: Int, parentFirst: Int, endDigest: String)
  final case class RegistryRow(latest: String, installed: Boolean, binding: Vector[Byte])
  final case class Part(at: Cursor[String], count: Int, digest: String)
  final case class Piece(at: Cursor[PositionKey], id: String, legacyTie: Boolean, tieOrdinal: Option[Int]) {
    override def toString: String = "CensusPiece(<redacted>)"
  }
  final case class Verification[K](at: Cursor[K], id: String) {
    override def toString: String = "CensusVerification(<redacted>)"
  }
  final case class Description(at: Cursor[String], source: UUID, epoch: Long, assigned: Option[String], retired: Boolean,
    drained: Boolean, count: Int, appended: Int)
  final case class Pair(at: Cursor[PositionKey], value: ProjectionAttribute) {
    override def toString: String = "CensusPair(<redacted>)"
  }
  final case class PairPage(at: Cursor[PositionKey], count: Int)
  final case class Head(at: Cursor[String], source: UUID, epoch: Long)
  final case class Life(at: Cursor[String], source: UUID, incarnation: Incarnation)

  final case class Heap(oid: Long, tablespace: Long, filenode: Long, blocks: Long, blockBytes: Int)
  final class PhysicalCursor private[ManifestTransferReverse] (val next: Tuple, private[ManifestTransferReverse] val scope: Scope,
    private[ManifestTransferReverse] val heap: Heap)
  final case class PhysicalPage(rows: Vector[Admission], through: PhysicalCursor, eof: Boolean)

  private def check(ok: Boolean): Unit = if (!ok) incomplete
  private def decode[A](work: => A): A = try work catch { case NonFatal(_) => incomplete }
  private def encoded(raw: String): String = decode {
    val out = UTF_8.newDecoder().decode(ByteBuffer.wrap(java.util.Base64.getUrlDecoder.decode(raw))).toString
    check(key(out) == raw)
    out
  }
  private def source(raw: String): UUID = decode {
    val decoded = encoded(raw)
    val id = UUID.fromString(decoded)
    check(id.toString == decoded)
    id
  }

  private case class Column(name: String, pgType: String, variable: Boolean, nullable: Boolean = false)
  private def text(n: String, nullable: Boolean = false): Column = Column(n,"text",true,nullable)
  private def bytesCol(n: String): Column = Column(n,"bytea",true)
  private def int(n: String, nullable: Boolean = false): Column = Column(n,"int4",false,nullable)
  private def bool(n: String): Column = Column(n,"bool",false)
  private val Namespace = text("namespace")
  private val Epoch = Column("epoch","int8",false)
  private val Source = text("source_id")
  private val Token = text("token")
  private val Root = text("root")
  private val PartKey = text("part")
  private val First = int("first")
  private val Ordinal = int("ordinal")
  private val Count = int("count")
  private val Digest = text("digest")
  private val EndDigest = text("end_digest")
  private val Next = int("next")
  private val Retired = bool("retired")
  private val RangeFacts = Vector(Count,PartKey,int("part_first"),EndDigest,text("carry_digest",true))
  private val ChunkId = text("chunk_id")
  private val Account = bytesCol("account")
  private val Group = bytesCol("group_key")

  private case class Order[K](columns: Vector[Column], bind: K => Vector[Value], read: ResultSet => K) {
    val names: String = columns.map(_.name).mkString(",")
    def seek: String = if (columns.size == 1) s"$names>?" else s"($names)>(${columns.map(_ => "?").mkString(",")})"
  }
  private def string(col: Column): Order[String] = Order(Vector(col),x => Vector(x),_.getString(col.name))
  private def number(col: Column): Order[Int] = Order(Vector(col),x => Vector(x),_.getInt(col.name))
  private def position(col: Column, pos: Column): Order[PositionKey] =
    Order(Vector(col,pos),x => Vector(x._1,x._2),r => (r.getString(col.name),r.getInt(pos.name)))
  private val VersionOrder: Order[VersionKey] = Order(Vector(Source,Epoch,text("version_key")),
    x => Vector(x._1,x._2,x._3),r => (r.getString("source_id"),r.getLong("epoch"),r.getString("version_key")))

  // Safely accept the guarded resolver's quoted schema and the exact requested, quoted table name.
  private val Qualified = "\"((?:[^\"\\x00]|\"\")+)\"\\.\"([a-z0-9_]+)\"".r
  private val RowFramingBytes = 1024L
  private val ValueExpansion = 32L
  // ItemIdData is four bytes. Ignoring even the page header gives a safe inclusive offset bound
  // for every supported heap block size, independent of the width or liveness of its tuples.
  private val ItemIdBytes = 4
  private val MaxHeapBlocks = 0xffffffffL
  private val LayoutStates = Set("42P01", "42703", "42804", "3F000", "42809")

  final class Reader(c: Connection, relation: String => String, charge: Charge) {
    private def qualify(name: String): String = relation(name) match {
      case t @ Qualified(_, actual) if actual == name => t
      case _ => incomplete
    }
    private def checkedSql[A](f: => A): A = try f catch {
      case e: SQLException if LayoutStates(e.getSQLState) => incomplete
    }
    private def metadata[A](sql: String,args: Value*)(row: ResultSet => A): A = {
      charge.visit(1)
      charge.allocate(RowFramingBytes)
      checkedSql(Jdbc.one(c,sql,args*)(row)).getOrElse(incomplete)
    }
    private def locked(table: String): Unit = {
      check(!c.getAutoCommit)
      check(metadata("""SELECT pg_catalog.current_setting('transaction_read_only')='on'
        AND pg_catalog.current_setting('server_encoding')='UTF8'
        AND d.datcollversion IS NOT DISTINCT FROM pg_catalog.pg_database_collation_actual_version(d.oid)
        FROM pg_catalog.pg_database d WHERE d.datname=pg_catalog.current_database()""")(_.getBoolean(1)))
      checkedSql(exec(c,s"LOCK TABLE ONLY $table IN ACCESS SHARE MODE"))
    }
    private def tune(): Unit = {
      // A parallel ordered scan could run its workers ahead of the LIMIT.
      exec(c,"SET LOCAL max_parallel_workers_per_gather=0")
      exec(c,"SET LOCAL enable_seqscan=off")
      exec(c,"SET LOCAL enable_bitmapscan=off")
      exec(c,"SET LOCAL enable_sort=off")
      exec(c,"SET LOCAL enable_incremental_sort=off")
      exec(c,"SET LOCAL enable_indexscan=on")
      exec(c,"SET LOCAL enable_indexonlyscan=on")
      exec(c,"SET LOCAL enable_tidscan=on")
    }

    private val HeapFrom = """FROM pg_catalog.pg_class t JOIN pg_catalog.pg_am heap ON heap.oid=t.relam
      WHERE t.oid=pg_catalog.to_regclass(?) AND t.relkind='r' AND t.relpersistence='p' AND heap.amname='heap'
      AND NOT t.relrowsecurity AND NOT t.relispartition
      AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_inherits h WHERE h.inhrelid=t.oid OR h.inhparent=t.oid)"""

    private def fieldSpec(fields: Vector[Column]): String =
      fields.map(f => s"${f.name}:${f.pgType}:${!f.nullable}").mkString(",")
    // The shipped text columns use the database default. Requiring it on reopen keeps a
    // cursor from resuming in a different column order, even after an index rebuild.
    // attnotnull alone also describes NOT VALID constraints on PostgreSQL 18.
    private val FieldsMatch = """NOT EXISTS (SELECT 1 FROM pg_catalog.unnest(pg_catalog.string_to_array(?,',')) AS f(spec)
      LEFT JOIN pg_catalog.pg_attribute a ON a.attrelid=t.oid AND NOT a.attisdropped
        AND a.attname=pg_catalog.split_part(f.spec,':',1)
      LEFT JOIN pg_catalog.pg_type typ ON typ.oid=a.atttypid
      WHERE a.attnum IS NULL OR a.atttypid<>pg_catalog.to_regtype('pg_catalog.'||pg_catalog.split_part(f.spec,':',2))
        OR a.attcollation IS DISTINCT FROM typ.typcollation
        OR a.attgenerated='v'
        OR a.attnotnull<>pg_catalog.split_part(f.spec,':',3)::boolean
        OR (a.attnotnull AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_constraint nn
          WHERE nn.conrelid=t.oid AND nn.contype='n' AND nn.conkey=ARRAY[a.attnum]
            AND nn.convalidated AND nn.conenforced)))"""

    private def logicalLayout(name: String, table: String, keys: Vector[Column], fields: Vector[Column]): Unit = {
      locked(table)
      check(metadata(s"""SELECT true $HeapFrom AND $FieldsMatch AND EXISTS (
        SELECT 1 FROM pg_catalog.pg_index i JOIN pg_catalog.pg_class ix ON ix.oid=i.indexrelid
        JOIN pg_catalog.pg_am am ON am.oid=ix.relam
        WHERE i.indrelid=t.oid AND ix.relname=? AND am.amname='btree'
        AND i.indisprimary AND i.indisunique AND i.indimmediate AND i.indisvalid AND i.indisready AND i.indislive
        AND i.indpred IS NULL AND i.indnkeyatts=?
        AND NOT EXISTS (SELECT 1 FROM pg_catalog.unnest(pg_catalog.string_to_array(?,',')) WITH ORDINALITY AS p(col,n)
          JOIN pg_catalog.pg_attribute a ON a.attrelid=t.oid AND a.attname=p.col AND NOT a.attisdropped
          LEFT JOIN pg_catalog.pg_opclass oc ON oc.oid=i.indclass[p.n::int-1]
          WHERE i.indkey[p.n::int-1]<>a.attnum OR i.indoption[p.n::int-1]<>0 OR i.indcollation[p.n::int-1]<>a.attcollation
             OR NOT coalesce(oc.opcdefault AND oc.opcmethod=am.oid AND oc.opcintype=a.atttypid,false)))""",table,fieldSpec(fields),s"${name}_pkey",
        keys.size,keys.map(_.name).mkString(","))(_.getBoolean(1)))
    }

    private def rowsAt[A](sql: String,args: Seq[Value],max: Int)(read: ResultSet => A): Vector[A] = {
      charge.visit(max)
      val made = checkedSql(Jdbc.rows(c,sql,args*)(read)).toVector
      check(made.size <= max)
      made
    }
    private def page[K,A](ns: String, name: String, order: Order[K], after: Option[Cursor[K]], limit: Int,
      facts: Vector[Column], prefix: Option[(Column,String)])(row: (Cursor[K],ResultSet) => A): Vector[A] = {
      check(limit >= 1 && limit <= MaxPage)
      val table = qualify(name)
      val scope = Scope(table,key(ns),prefix.map(_._2))
      check(after.forall(_.scope == scope))
      val keys = Vector(Namespace) ++ prefix.map(_._1) ++ order.columns
      val fields = (keys ++ facts).distinct
      logicalLayout(name,table,keys,fields)
      tune()
      val fixed = prefix.fold("")((field,_) => s" AND ${field.name}=?")
      val seek = after.fold("")(_ => s" AND ${order.seek}")
      val tail = s"FROM ONLY $table WHERE namespace=?$fixed$seek ORDER BY ${order.names} LIMIT ?"
      val args = Vector[Value](scope.namespace) ++ scope.prefix ++ after.toVector.flatMap(a => order.bind(a.key)) :+ limit
      val projection = (order.columns ++ facts).distinct
      val variable = projection.filter(_.variable).map(f => s"coalesce(pg_catalog.octet_length(${f.name})::bigint,0)")
      val size = (Vector(RowFramingBytes.toString) ++ variable.map(x => s"$x*$ValueExpansion")).mkString("+")
      // Length of a text/bytea datum needs only its TOAST header. Before any payload reaches JDBC,
      // admit all rows, including fixed framing, server detoast/output and client/decoder buffers.
      charge.allocate(limit.toLong * RowFramingBytes)
      val lengths = rowsAt(s"SELECT $size $tail",args,limit)(_.getLong(1))
      lengths.foreach(charge.allocate)
      val made = rowsAt(s"SELECT ${projection.map(_.name).mkString(",")} $tail",args,limit)(r =>
        row(new Cursor(order.read(r),scope),r))
      check(made.size == lengths.size)
      made
    }

    def versions(ns: String, after: Option[Cursor[VersionKey]], limit: Int): Vector[Version] =
      page(ns,Versions,VersionOrder,after,limit,Vector(text("latest"),bool("installed"),bytesCol("binding")),None) { (at,r) =>
        Version(at,source(at.key._1),r.getString("latest"),r.getBoolean("installed"),r.getBytes("binding").toVector)
      }
    def stages(ns: String, after: Option[Cursor[String]], limit: Int): Vector[Stage] =
      page(ns,Stages,string(Token),after,limit,Vector(Source,Epoch,text("parent_pin",true),bool("sealed"),Retired,
        text("description"),Next,Digest,int("checked"),text("checked_digest")),None) { (at,r) =>
        Stage(at,source(r.getString("source_id")),r.getLong("epoch"),Option(r.getString("parent_pin")),r.getBoolean("sealed"),
          r.getBoolean("retired"),r.getString("description"),StageProgress(r.getInt("next"),r.getString("digest")),
          StageProgress(r.getInt("checked"),r.getString("checked_digest")))
      }
    private def range[K](at: Cursor[K],r: ResultSet): Range[K] = Range(at,r.getInt("count"),r.getString("part"),
      r.getInt("part_first"),r.getString("end_digest"),Option(r.getString("carry_digest")))
    def ranges(ns: String, after: Option[Cursor[PositionKey]], limit: Int): Vector[Range[PositionKey]] =
      page(ns,Ranges,position(Token,First),after,limit,RangeFacts,None)(range)
    def rangesForToken(ns: String, token: String, after: Option[Cursor[Int]], limit: Int): Vector[Range[Int]] =
      page(ns,Ranges,number(First),after,limit,RangeFacts,Some(Token -> token))(range)
    /** A bounded backward seek to the stored range covering `ordinal`, including its own commitment.
      * A predecessor that ends before the address is not a match. The full census, not this read,
      * rules out overlaps and gaps. */
    def rangeAt(ns: String, token: String, ordinal: Int): Option[Range[Int]] = {
      check(ordinal >= 0)
      val table = qualify(Ranges)
      val scope = Scope(table,key(ns),Some(token))
      val projection = First +: RangeFacts
      logicalLayout(Ranges,table,Vector(Namespace,Token,First),(Vector(Namespace,Token) ++ projection).distinct)
      tune()
      val tail = s"FROM ONLY $table WHERE namespace=? AND token=? AND first<=? ORDER BY first DESC LIMIT ?"
      val args = List[Value](scope.namespace,token,ordinal,1)
      val variable = projection.filter(_.variable).map(f => s"coalesce(pg_catalog.octet_length(${f.name})::bigint,0)*$ValueExpansion")
      val size = (RowFramingBytes.toString +: variable).mkString("+")
      charge.allocate(RowFramingBytes)
      val lengths = rowsAt(s"SELECT $size $tail",args,1)(_.getLong(1))
      lengths.foreach(charge.allocate)
      val found = rowsAt(s"SELECT ${projection.map(_.name).mkString(",")} $tail",args,1) { r =>
        range(new Cursor(r.getInt("first"),scope),r)
      }
      check(found.size == lengths.size)
      found.headOption.filter { row =>
        check(row.at.key >= 0 && row.count > 0 && row.partFirst >= 0)
        ordinal.toLong < row.at.key.toLong+row.count
      }
    }

    private def point[A](name: String, ns: String, keys: Vector[(Column,Value)], facts: Vector[Column])(read: ResultSet => A): Option[A] = {
      val table = qualify(name); val at = Namespace +: keys.map(_._1)
      logicalLayout(name,table,at,(at ++ facts).distinct)
      tune()
      val tail = s"FROM ONLY $table WHERE ${at.map(c => s"${c.name}=?").mkString(" AND ")}"
      val args = key(ns) +: keys.map(_._2)
      val size = (RowFramingBytes.toString +: facts.filter(_.variable).map(f => s"coalesce(pg_catalog.octet_length(${f.name})::bigint,0)*$ValueExpansion")).mkString("+")
      charge.allocate(RowFramingBytes)
      val lengths = rowsAt(s"SELECT $size $tail",args,1)(_.getLong(1))
      lengths.foreach(charge.allocate)
      val found = rowsAt(s"SELECT ${facts.map(_.name).mkString(",")} $tail",args,1)(read)
      check(found.size == lengths.size)
      found.headOption
    }
    /** The registry row of one exact (source, epoch, version) key, if it is stored. */
    def versionAt(ns: String, source: UUID, epoch: Long, version: String): Option[RegistryRow] =
      point(Versions,ns,Vector(Source -> key(source.toString),Epoch -> epoch,text("version_key") -> RetrievalChecks.hash(version)),
        Vector(text("latest"),bool("installed"),bytesCol("binding")))(r => RegistryRow(r.getString("latest"),r.getBoolean("installed"),r.getBytes("binding").toVector))
    /** Whether the stored stage carries a restore binding; None if no such stage is stored. */
    def restoreBound(ns: String, token: String): Option[Boolean] =
      point(Stages,ns,Vector(Token -> token),Vector(Column("restore_binding","bytea",true,true)))(_.getBytes("restore_binding") != null)
    /** The stored request key of a description root (None: no such root; Some(None): a root without request). */
    def requestKey(ns: String, root: String): Option[Option[String]] =
      point(Descriptions,ns,Vector(Root -> root),Vector(text("request_key",true)))(r => Option(r.getString("request_key")))

    def carriedAppends(ns: String, after: Option[Cursor[PositionKey]], limit: Int): Vector[CarriedAppend] =
      page(ns,CarriedAppends,position(Token,First),after,limit,Vector(Count,int("parent_first"),EndDigest),None) { (at,r) =>
        CarriedAppend(at,r.getInt("count"),r.getInt("parent_first"),r.getString("end_digest"))
      }
    def parts(ns: String, after: Option[Cursor[String]], limit: Int): Vector[Part] =
      page(ns,Parts,string(PartKey),after,limit,Vector(Count,Digest),None) { (at,r) =>
        Part(at,r.getInt("count"),r.getString("digest"))
      }
    def pieces(ns: String, after: Option[Cursor[PositionKey]], limit: Int): Vector[Piece] =
      page(ns,Pieces,position(PartKey,int("slot")),after,limit,Vector(ChunkId,bool("legacy_tie"),int("tie_ordinal",true)),None) { (at,r) =>
        Piece(at,encoded(r.getString("chunk_id")),r.getBoolean("legacy_tie"),
          Option(r.getObject("tie_ordinal",classOf[java.lang.Integer])).map(_.intValue()))
      }
    def verified(ns: String, after: Option[Cursor[PositionKey]], limit: Int): Vector[Verification[PositionKey]] =
      page(ns,Verified,position(Token,Ordinal),after,limit,Vector(ChunkId),None)((at,r) => Verification(at,encoded(r.getString("chunk_id"))))
    def verifiedForToken(ns: String, token: String, after: Option[Cursor[Int]], limit: Int): Vector[Verification[Int]] =
      page(ns,Verified,number(Ordinal),after,limit,Vector(ChunkId),Some(Token -> token))((at,r) => Verification(at,encoded(r.getString("chunk_id"))))
    def descriptions(ns: String, after: Option[Cursor[String]], limit: Int): Vector[Description] =
      page(ns,Descriptions,string(Root),after,limit,Vector(Source,Epoch,text("assigned",true),Retired,bool("drained"),
        int("pair_count"),Next),None) { (at,r) =>
        Description(at,source(r.getString("source_id")),r.getLong("epoch"),Option(r.getString("assigned")),r.getBoolean("retired"),
          r.getBoolean("drained"),r.getInt("pair_count"),r.getInt("next"))
      }
    def pairs(ns: String, after: Option[Cursor[PositionKey]], limit: Int): Vector[Pair] =
      page(ns,Pairs,position(Root,Ordinal),after,limit,Vector(text("key"),bytesCol("value")),None) { (at,r) =>
        Pair(at,decode(ManifestEncoding.pair(r)))
      }
    def pairPages(ns: String, after: Option[Cursor[PositionKey]], limit: Int): Vector[PairPage] =
      page(ns,PairPages,position(Root,First),after,limit,Vector(Count),None)((at,r) => PairPage(at,r.getInt("count")))
    def heads(ns: String, after: Option[Cursor[String]], limit: Int): Vector[Head] =
      page(ns,Heads,string(Source),after,limit,Vector(Epoch),None)((at,r) => Head(at,source(at.key),r.getLong("epoch")))
    def lives(ns: String, after: Option[Cursor[String]], limit: Int): Vector[Life] =
      page(ns,Lives,string(Source),after,limit,Vector(Epoch,bool("live")),None) { (at,r) =>
        Life(at,source(at.key),Incarnation(r.getLong("epoch"),r.getBoolean("live")))
      }

    private def admissionTable(member: Boolean): String = qualify(if (member) Members else Accounts)
    private def admissionHeap(table: String, member: Boolean): Heap = {
      locked(table)
      val fields = Vector(Namespace,Account) ++ Option.when(member)(Group)
      val found = metadata(s"""SELECT t.oid::bigint,
        CASE WHEN t.reltablespace=0 THEN d.dattablespace ELSE t.reltablespace END::bigint,
        pg_catalog.pg_relation_filenode(t.oid)::bigint,pg_catalog.pg_relation_size(t.oid),
        pg_catalog.current_setting('block_size')::int
        FROM pg_catalog.pg_database d CROSS JOIN LATERAL (SELECT t.* $HeapFrom AND $FieldsMatch) t
        WHERE d.datname=pg_catalog.current_database()""",table,fieldSpec(fields)) { r =>
        val blockBytes = r.getInt(5)
        val size = r.getLong(4)
        check(blockBytes >= ItemIdBytes && blockBytes % ItemIdBytes == 0 && size >= 0 && size % blockBytes == 0)
        Heap(r.getLong(1),r.getLong(2),r.getLong(3),size/blockBytes,blockBytes)
      }
      check(found.oid > 0 && found.tablespace > 0 && found.filenode > 0 && found.blocks <= MaxHeapBlocks)
      found
    }
    def captureAdmissionHeap(member: Boolean): Heap = admissionHeap(admissionTable(member),member)

    /** Scan at most one block and at most limit exact offset numbers, holes included. `through`
      * points to the first unattempted offset. An empty rows vector does not imply EOF. */
    def admissions(ns: String, member: Boolean, heap: Heap, after: Option[PhysicalCursor], limit: Int): PhysicalPage = {
      check(limit >= 1 && limit <= MaxPage)
      val table = admissionTable(member)
      val scope = Scope(table,key(ns),None)
      check(after.forall(a => a.scope == scope && a.heap == heap))
      check(admissionHeap(table,member) == heap)
      val from = after.fold(Tuple(0,1))(_.next)
      val slots = heap.blockBytes/ItemIdBytes
      if (from.block == heap.blocks) PhysicalPage(Vector.empty,new PhysicalCursor(from,scope,heap),true)
      else {
        tune()
        val end = math.min(from.slot+limit,slots+1)
        val point = new ManifestTransferSearch.Reader(c,_ => table,charge)
        val rows = (from.slot until end).iterator.flatMap { slot =>
          admission(point,ns,member,Tuple(from.block,slot))
        }.toVector
        val next = if (end > slots) Tuple(from.block+1,1) else Tuple(from.block,end)
        PhysicalPage(rows,new PhysicalCursor(next,scope,heap),false)
      }
    }
    def admissionAt(ns: String, member: Boolean, heap: Heap, at: Tuple): Option[Admission] = {
      val table = admissionTable(member)
      check(admissionHeap(table,member) == heap)
      check(at.block >= 0 && at.block < heap.blocks && at.slot >= 1 && at.slot <= heap.blockBytes/ItemIdBytes)
      tune()
      admission(new ManifestTransferSearch.Reader(c,_ => table,charge),ns,member,at)
    }
    // The existing point reader uses CASE rather than a namespace filter: the exact TID is
    // consumed even when none of its bytes belong to this census.
    private def admission(point: ManifestTransferSearch.Reader, ns: String, member: Boolean, at: Tuple): Option[Admission] = {
      charge.allocate(RowFramingBytes)
      checkedSql(point.admissionAt(ns,member,at)).filter { a =>
        check(a.tuple == at && a.group.isDefined == (member && a.account.isDefined))
        a.account.isDefined
      }
    }
  }
}
