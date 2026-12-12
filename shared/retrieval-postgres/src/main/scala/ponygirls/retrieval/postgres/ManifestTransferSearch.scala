package ponygirls.retrieval.postgres

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.{Connection, ResultSet}
import java.util.UUID
import ponygirls.auth.IndexingPreferenceSql
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.{LexicalRule, RuleId}
import scala.util.control.NonFatal

/** PostgreSQL-only reads for an offline caller holding its own checked exclusion on this connection.
  * There are no lazy JDBC values and no reads of offered vectors, ANN copies, or work queues. */
object ManifestTransferSearch {
  import Jdbc.*
  import ManifestEncoding.{incomplete, readRestore, readStage, storedMode}

  val Heads = "pony_retrieval_mf_heads"
  val Lives = "pony_retrieval_mf_lives"
  val Versions = "pony_retrieval_mf_versions"
  val Stages = "pony_retrieval_mf_stages"
  val Ranges = "pony_retrieval_mf_ranges"
  val Parts = "pony_retrieval_mf_parts"
  val Pieces = "pony_retrieval_mf_pieces"
  val Descriptions = "pony_retrieval_mf_descriptions"
  val Pairs = "pony_retrieval_mf_pairs"
  val Verified = "pony_retrieval_mf_verified"
  val Rules = "pony_retrieval_lex_rules"
  val Accounts = "pony_retrieval_enabled_accounts"
  val Members = "pony_retrieval_memberships"

  /** A unit-wide charge shared with the caller. Each SQL statement debits its maximum executor row demand,
    * each payload probe precedes result materialization, and work buffers debit their proved peak. */
  trait Charge {
    def visit(maxRows: Int): Unit
    def allocate(bytes: Long): Unit
  }
  final case class Tuple(block: Long, slot: Int) {
    private[postgres] def tid: String = s"($block,$slot)"
  }
  final case class Head(source: UUID, incarnation: Incarnation, pin: ManifestPin, root: String,
    ownerKeys: Vector[String], admissionOwner: Option[String], profile: String, space: String, count: Int, digest: String) {
    override def toString: String = "SearchHead(<redacted>)"
  }
  final case class Stage(token: String, spec: StageSpec, mode: ManifestMode, root: String, appended: StageProgress,
    checked: StageProgress, sealedVersion: Boolean, retired: Boolean, parent: Option[String]) {
    override def toString: String = "SearchStage(<redacted>)"
  }
  final case class Description(source: UUID, epoch: Long, root: String, audience: Vector[String], eligible: Boolean,
    archived: Boolean, expiry: Option[BigDecimal], count: Int, next: Int, retired: Boolean, drained: Boolean) {
    override def toString: String = "SearchDescription(<redacted>)"
  }
  final case class Address(part: String, slot: Int, first: Int, count: Int) {
    override def toString: String = "SearchPieceAddress(<redacted>)"
  }
  final case class PieceData(id: String, provenance: ChunkProvenance, segments: Vector[String], ordinal: HeldOrdinal, vector: Option[Vector[Int]], postingMatches: Boolean) {
    override def toString: String = "SearchPiece(<redacted>)"
  }
  final case class RawBody(length: Long, digest: Vector[Byte], inline: Option[Vector[Byte]]) {
    override def toString: String = "SearchRawBody(<redacted>)"
  }
  final case class Admission(tuple: Tuple, account: Option[String], group: Option[String]) {
    override def toString: String = "SearchAdmission(<redacted>)"
  }

  private def check(ok: Boolean): Unit = if (!ok) incomplete
  private def decode[A](work: => A): A = try work catch { case NonFatal(_) => incomplete }
  private def strict(raw: Array[Byte]): String = decode(UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString)
  private def encoded(raw: String): String = decode {
    val out = strict(java.util.Base64.getUrlDecoder.decode(raw))
    check(key(out) == raw)
    out
  }
  private def uuid(raw: String): UUID = decode {
    val id = UUID.fromString(raw)
    check(id.toString == raw)
    id
  }
  private def length(col: String): String = s"coalesce(pg_catalog.octet_length($col)::bigint,0)"
  // Without detoast, pg_column_size includes the compressed size of external data. An LZ4/PGLZ
  // match expands by less than 256 times its byte encoding; those are the only admitted codecs.
  private def packed(col: String): String = s"""coalesce(CASE pg_catalog.pg_column_compression($col)
    WHEN 'lz4' THEN (pg_catalog.pg_column_size($col)::bigint+4)*256
    WHEN 'pglz' THEN (pg_catalog.pg_column_size($col)::bigint+4)*256
    ELSE pg_catalog.pg_column_size($col)::bigint+4 END,0)"""
  private def strings(r: ResultSet, column: String): Vector[String] = {
    val array = r.getArray(column)
    check(array != null)
    try array.getArray.asInstanceOf[Array[AnyRef]].toVector.map {
      case s: String => s
      case _ => incomplete
    } finally array.free()
  }
  private def tuple(r: ResultSet): Tuple = {
    val s = r.getString("tuple")
    val comma = s.indexOf(',')
    Tuple(s.substring(1,comma).toLong,s.substring(comma+1,s.length-1).toInt)
  }

  /** Resolve names through the caller's guarded relation list; this adapter never resolves a bare name. */
  final class Reader(c: Connection, relation: String => String, charge: Charge) {
    RetrievalChecks(!c.getAutoCommit,"config","search transfer requires caller transaction")

    private def rowsAt[A](sql: String,args: Seq[Value],max: Int)(read: ResultSet => A): Vector[A] = {
      charge.visit(max)
      val made = Jdbc.rows(c,sql,args*)(read).toVector
      check(made.size <= max)
      made
    }
    private def oneAt[A](sql: String,args: Seq[Value])(read: ResultSet => A): Option[A] =
      rowsAt(sql,args,1)(read).headOption

    // Reexecute the same bounded range only after admitting its payload. The caller excludes writes
    // across the two statements. The size projection never asks JDBC for keys or data.
    private def admitted[A](tail: String, args: Seq[Value], max: Int, size: String, columns: String,
      sizeArgs: Seq[Value] = Nil, columnArgs: Seq[Value] = Nil)(read: ResultSet => A): Vector[A] = {
      val measured = rowsAt(s"SELECT 256+($size) $tail",sizeArgs ++ args,max)(_.getLong(1))
      measured.foreach(charge.allocate)
      if (measured.isEmpty) Vector.empty
      else {
        val made = rowsAt(s"SELECT $columns $tail",columnArgs ++ args,max)(read)
        check(made.size == measured.size)
        made
      }
    }

    def rule(namespace: String): RuleId = {
      val rule = LexicalRule.id
      val available = oneAt(s"""SELECT ready AND name=? AND revision=? AND spec_sha256=?
        FROM ONLY ${relation(Rules)} WHERE namespace=?""",List(s"manifest/${rule.name}",rule.revision,rule.specSha256,key(namespace)))(_.getBoolean(1))
      RetrievalChecks(available.contains(true),"config","incompatible search transfer rule")
      rule
    }

    def life(namespace: String, id: UUID): Incarnation = oneAt(
      s"SELECT epoch,live FROM ONLY ${relation(Lives)} WHERE namespace=? AND source_id=?",
      List(key(namespace),key(id.toString)))(r => Incarnation(r.getLong(1),r.getBoolean(2))).getOrElse(Incarnation.Initial)

    /** Native life-table enumeration uses its own key, not raw UUID order. */
    def lives(namespace: String, after: Option[UUID], limit: Int): Vector[(UUID, Incarnation)] = {
      val lower = after.fold("")(_ => "AND source_id>?")
      admitted(s"FROM ONLY ${relation(Lives)} WHERE namespace=? $lower ORDER BY source_id LIMIT ?",
        Vector(key(namespace)) ++ after.map(x => key(x.toString)) :+ limit,limit,length("source_id")+"*6","source_id,epoch,live")(r =>
        (uuid(encoded(r.getString(1))),Incarnation(r.getLong(2),r.getBoolean(3))))
    }

    private val headSize = s"(${length("source_id")}+${length("raw_source")}+${length("token")}+${length("version")}+${length("root")}+${packed("owner_keys")}+${length("admission_owner")}+${length("profile")}+${length("space")}+${length("digest")})*24"
    private val headColumns = "source_id,raw_source,epoch,token,version,root,owner_keys,admission_owner,profile,space,chunk_count,digest"
    private def headRow(r: ResultSet): Head = {
      val raw = strict(r.getBytes("raw_source"))
      check(encoded(r.getString("source_id")) == raw)
      val count = r.getInt("chunk_count")
      check(count >= 0 && count <= RetrievalUnit.MaxManifestPieces && r.getLong("epoch") >= 0)
      Head(uuid(raw),Incarnation(r.getLong("epoch"),true),ManifestPin(encoded(r.getString("version")),r.getString("token")),
        r.getString("root"),strings(r,"owner_keys"),Option(r.getBytes("admission_owner")).map(strict),
        r.getString("profile"),r.getString("space"),count,r.getString("digest"))
    }
    def head(namespace: String, id: UUID): Option[Head] = admitted(
      s"FROM ONLY ${relation(Heads)} WHERE namespace=? AND source_id=?",List(key(namespace), key(id.toString)),1,
      headSize,headColumns)(headRow).headOption

    /** The raw index is not unique. Canonical encoding plus agreement with the unique source key
      * makes it injective on the checked corpus. Always inspect the equal-key lookahead. */
    def heads(namespace: String, after: Option[UUID], limit: Int): Vector[Head] = {
      val seek = after.fold("")(_ => "AND raw_source>=?")
      val found = admitted(s"FROM ONLY ${relation(Heads)} WHERE namespace=? $seek ORDER BY raw_source LIMIT ?",
        Vector(key(namespace)) ++ after.map(x => bytes(x.toString)) :+ (limit+2),limit+2,headSize,headColumns)(headRow)
      check(found.sliding(2).forall { pair => pair.size < 2 || pair(0).source != pair(1).source })
      if (after.nonEmpty) check(found.headOption.exists(x => after.contains(x.source)))
      found.drop(after.size).take(limit+1)
    }

    def stage(namespace: String, token: String): Option[Stage] = admitted(
      s"FROM ONLY ${relation(Stages)} WHERE namespace=? AND token=?",List(key(namespace), token),1,
      s"(${length("spec")}+${length("restore_binding")})*64+(${length("description")}+${length("digest")}+${length("checked_digest")}+${length("parent_pin")}+${length("source_id")})*6",
      "spec,restore_binding,description,next,digest,checked,checked_digest,sealed,retired,parent_pin,source_id,epoch") { r =>
      val s = decode(readStage(r.getBytes("spec")))
      val restored = Option(r.getBytes("restore_binding")).map(x => decode(readRestore(x,s)))
      check(encoded(r.getString("source_id")) == s.source && r.getLong("epoch") == s.incarnation.epoch)
      Stage(token,s,storedMode(s,restored),r.getString("description"),StageProgress(r.getInt("next"),r.getString("digest")),
        StageProgress(r.getInt("checked"),r.getString("checked_digest")),r.getBoolean("sealed"),r.getBoolean("retired"),Option(r.getString("parent_pin")))
    }.headOption

    def installed(namespace: String, head: Head, stage: Stage): Boolean = {
      val s = stage.spec
      val (profile,space) = s.mode match {
        case ManifestMode.WordsOnly => ("", "")
        case ManifestMode.Vectors(p,_) => (p.id,p.space.id)
      }
      stage.token == head.pin.id && s.version == head.pin.version && s.source == head.source.toString &&
        s.incarnation == head.incarnation && head.incarnation == life(namespace,head.source) &&
        stage.sealedVersion && !stage.retired && stage.parent.isEmpty &&
        s.owners.map(IndexingPreferenceSql.ownerKey) == head.ownerKeys.toSet && s.owners.size == head.ownerKeys.size &&
        s.admissionOwner == head.admissionOwner && head.profile == profile && head.space == space &&
        s.chunkCount == head.count && s.contentDigest == head.digest &&
        stage.appended == StageProgress(head.count,head.digest) && stage.checked == stage.appended &&
        oneAt(s"""SELECT installed AND latest=? FROM ONLY ${relation(Versions)}
          WHERE namespace=? AND source_id=? AND epoch=? AND version_key=?""",
          List(stage.token,key(namespace),key(s.source),s.incarnation.epoch,RetrievalChecks.hash(s.version)))(_.getBoolean(1)).contains(true)
    }

    def description(namespace: String, root: String): Option[Description] = admitted(
      s"FROM ONLY ${relation(Descriptions)} WHERE namespace=? AND root=?",List(key(namespace),root),1,
      s"(${packed("audience")}+${packed("expires_at")}+${length("source_id")})*24",
      "source_id,epoch,audience,eligible,archived,expires_at,pair_count,next,retired,drained") { r =>
      val audience = strings(r,"audience").map(x => if (x.isEmpty) "" else encoded(x))
      val expiry = Option(r.getBigDecimal("expires_at")).map(BigDecimal(_))
      expiry.foreach(x => decode(EpochSeconds.check(EpochSeconds(x))))
      Description(uuid(encoded(r.getString("source_id"))),r.getLong("epoch"),root,audience,r.getBoolean("eligible"),
        r.getBoolean("archived"),expiry,r.getInt("pair_count"),r.getInt("next"),r.getBoolean("retired"),r.getBoolean("drained"))
    }.headOption

    def pairs(namespace: String, root: String, start: Int, limit: Int): Vector[(Int, ProjectionAttribute)] = admitted(
      s"FROM ONLY ${relation(Pairs)} WHERE namespace=? AND root=? AND ordinal>=? ORDER BY ordinal LIMIT ?",
      List(key(namespace),root,start,limit),limit,s"(${length("key")}+${length("value")})*24", "ordinal,key,value") { r =>
      (r.getInt(1),decode(ProjectionAttribute(AttributeKey.parse(r.getString(2)),AttributeValue(strict(r.getBytes(3))))))
    }

    def address(namespace: String, token: String, slot: Int): Option[Address] = {
      val ns = key(namespace)
      val tail = s"FROM ONLY ${relation(Ranges)} WHERE namespace=? AND token=? AND first<=? ORDER BY first DESC LIMIT 1"
      admitted(tail,List(ns,token,slot),1,length("part")+"*6","first,count,part,part_first") { r =>
        (r.getInt(1),r.getInt(2),r.getString(3),r.getInt(4))
      }.headOption.map { (first,count,part,offset) =>
        val partCount = oneAt(s"SELECT count FROM ONLY ${relation(Parts)} WHERE namespace=? AND part=?",List(ns,part))(_.getInt(1)).getOrElse(incomplete)
        check(first >= 0 && count > 0 && offset >= 0 && slot.toLong-first < count && offset.toLong+count <= partCount)
        Address(part,offset+(slot-first),first,count)
      }
    }

    def nextRange(namespace: String, token: String, first: Int): Option[Int] = oneAt(
      s"SELECT first FROM ONLY ${relation(Ranges)} WHERE namespace=? AND token=? AND first>? ORDER BY first LIMIT 1",
      List(key(namespace),token,first))(_.getInt(1))

    def chunkId(namespace: String, address: Address): Option[String] = admitted(
      s"FROM ONLY ${relation(Pieces)} WHERE namespace=? AND part=? AND slot=?",List(key(namespace),address.part,address.slot),1,
      length("chunk_id")+"*8","chunk_id")(r => encoded(r.getString(1))).headOption

    def verifiedSlot(namespace: String, token: String, slot: Int): Option[String] = admitted(
      s"FROM ONLY ${relation(Verified)} WHERE namespace=? AND token=? AND ordinal=?",List(key(namespace),token,slot),1,
      length("chunk_id")+"*8","chunk_id")(r => encoded(r.getString(1))).headOption

    private lazy val vectorSend = {
      val ns = oneAt("""SELECT n.nspname FROM pg_catalog.pg_extension e
        JOIN pg_catalog.pg_namespace n ON n.oid=e.extnamespace WHERE e.extname='vector'""",Nil)(_.getString(1)).getOrElse(incomplete)
      "\"" + ns.replace("\"", "\"\"") + "\".vector_send"
    }

    def piece(namespace: String, address: Address, mode: ManifestMode): Option[PieceData] = {
      val tail = s"FROM ONLY ${relation(Pieces)} p WHERE p.namespace=? AND p.part=? AND p.slot=?"
      val size = s"""${length("p.provenance")}*64+${length("p.segments")}*192+${length("p.chunk_id")}*8+
        coalesce(pg_catalog.pg_column_size(p.embedding)::bigint,0)*16+
        (${List("terms","frequencies","lex_keys","plain_starts","plain_places","parts_starts","parts_places").map(x => packed(s"p.$x")).mkString("+")})*32"""
      admitted(tail,List(key(namespace),address.part,address.slot),1,size,s"p.chunk_id,p.provenance,p.segments,${ManifestWrite.ReadOrdinal},$vectorSend(p.embedding) AS embedding,${ManifestWrite.ReadAnalysis}") { r =>
        val id = encoded(r.getString("chunk_id"))
        val p = provenance(r.getBytes("provenance"))
        val ss = segments(r.getBytes("segments"))
        val raw = Option(r.getBytes("embedding"))
        val words = raw.map { data =>
          val b = ByteBuffer.wrap(data)
          check(b.remaining() >= ManifestEncoding.VectorFramingBytes)
          val width = b.getShort().toInt
          check(b.getShort() == 0 && width > 0 && b.remaining() == width*4)
          Vector.fill(width)(b.getInt())
        }
        val widened = words.map(_.map(x => java.lang.Float.intBitsToFloat(x).toDouble).toList)
        check(ManifestWrite.validStored(mode,widened))
        // The lexical columns depend only on the segment stream, never the returned body.
        val document = InputChunk.withSegments(id,"",p,ss)
        PieceData(id,p,ss,ManifestEncoding.ordinal(r),words,ManifestWrite.analysisMatches(r,document))
      }.headOption
    }

    def field(namespace: String, address: Address, field: PieceField): Option[Array[Byte]] = {
      val name = field match {
        case PieceField.Provenance => "provenance"
        case PieceField.Segments => "segments"
      }
      admitted(s"FROM ONLY ${relation(Pieces)} WHERE namespace=? AND part=? AND slot=?",
        List(key(namespace),address.part,address.slot),1,s"${length(name)}*${field.factor}",name)(_.getBytes(1)).headOption
    }

    private def rawTail = s"FROM ONLY ${relation(Pieces)} WHERE namespace=? AND part=? AND slot=?"
    private def rawArgs(namespace: String,address: Address): List[Value] = List(key(namespace),address.part,address.slot)
    private def rawExtent(args: List[Value]): Option[(Long,Boolean)] = oneAt(
      s"SELECT octet_length(body)::bigint,pg_catalog.pg_column_compression(body) IS NOT NULL $rawTail",args)(r => (r.getLong(1),r.getBoolean(2)))

    private def rawWindow(args: List[Value], extent: (Long,Boolean), offset: Long, count: Int): Array[Byte] = {
      val (length,compressed) = extent
      check(offset >= 0 && count > 0 && count <= length-offset)
      // PostgreSQL may have to decompress the raw prefix of compressed TOAST. For uncompressed
      // external data the slice reads intersecting TOAST chunks; reserve rounding at each end.
      charge.allocate(if (compressed) length + count.toLong*8 else count.toLong*8 + 16384)
      val bytes = oneAt(s"SELECT substring(body FROM ? FOR ?) $rawTail",List(Math.toIntExact(offset+1),count) ++ args)(_.getBytes(1)).getOrElse(incomplete)
      check(bytes.length == count)
      bytes
    }

    def proveBody(namespace: String,address: Address,grid: Int): Option[RawBody] = {
      check(grid > 0)
      val args = rawArgs(namespace,address)
      rawExtent(args).map { extent =>
        val length = extent._1
        val sha = java.security.MessageDigest.getInstance("SHA-256")
        if (length <= grid) {
          val bytes = if (length == 0) Array.emptyByteArray else rawWindow(args,extent,0L,length.toInt)
          RawBody(length,sha.digest(bytes).toVector,Some(bytes.toVector))
        } else {
          var at = 0L
          while (at < length) {
            val count = math.min(grid,length-at).toInt
            sha.update(rawWindow(args,extent,at,count))
            at += count
          }
          RawBody(length,sha.digest().toVector,None)
        }
      }
    }

    def bodyWindow(namespace: String,address: Address,length: Long,offset: Long,count: Int): Option[Array[Byte]] = {
      val args = rawArgs(namespace,address)
      rawExtent(args).map { extent =>
        check(extent._1 == length)
        rawWindow(args,extent,offset,count)
      }
    }

    def admissionAt(namespace: String, member: Boolean, at: Tuple): Option[Admission] = {
      val table = relation(if (member) Members else Accounts)
      admissions(namespace,member,s"FROM ONLY $table WHERE ctid=?::tid",List(at.tid),1).headOption
    }
    def admissionRange(namespace: String, member: Boolean, lower: Tuple, upper: Tuple, limit: Int): Vector[Admission] = {
      val table = relation(if (member) Members else Accounts)
      // Do not filter by namespace before LIMIT; even rows of another namespace consume work.
      admissions(namespace,member,s"FROM ONLY $table WHERE ctid>?::tid AND ctid<?::tid ORDER BY ctid LIMIT ?",
        List(lower.tid,upper.tid,limit),limit)
    }
    private def admissions(namespace: String, member: Boolean, tail: String, args: List[Value], limit: Int): Vector[Admission] = {
      val group = if (member) "group_key" else "NULL::bytea"
      val ns = key(namespace)
      admitted(tail,args,limit,s"CASE WHEN namespace=? THEN (${length("account")}+${length(group)})*16 ELSE 0 END",
        s"ctid::text AS tuple,CASE WHEN namespace=? THEN account END AS account,CASE WHEN namespace=? THEN $group END AS grp",
        List(ns),List(ns,ns)) { r =>
        Admission(tuple(r),Option(r.getBytes("account")).map(strict),Option(r.getBytes("grp")).map(strict))
      }
    }
  }
  /** Decode only the admitted field. The retained bytea encodings are not canonical JSON on wire. */
  def provenance(raw: Array[Byte]): ChunkProvenance = decode {
    val a = io.circe.parser.parse(strict(raw)).toOption.get.asArray.get
    check(a.size == 4)
    def opt[A](n: Int)(read: io.circe.Json => A): Option[A] = Option.unless(a(n).isNull)(read(a(n)))
    ChunkProvenance(a(0).asString.get,opt(1)(_.asString.get),opt(2)(_.asNumber.flatMap(_.toInt).get),opt(3)(_.asNumber.flatMap(_.toInt).get))
  }
  def segments(raw: Array[Byte]): Vector[String] = decode(LexicalColumns.readSegments(raw))

  enum PieceField(val factor: Int) {
    case Provenance extends PieceField(64)
    case Segments extends PieceField(192)
  }
}
