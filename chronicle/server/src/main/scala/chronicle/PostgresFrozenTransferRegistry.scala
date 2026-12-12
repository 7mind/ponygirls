package chronicle

import cats.effect.IO
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.ResultSet
import java.time.{Instant, OffsetDateTime}
import java.util.UUID
import ponygirls.auth.{AccountExportSql, AccountFailure, AccountRecord, IndexingPreferenceSql, IndexingService}
import ponygirls.retrieval.{EmbeddingSpace, ManifestSource, RetrievalError}
import ponygirls.retrieval.postgres.PostgresManifestHistory
import scala.util.control.NonFatal

/** Authority and registry only. The remaining families are not addressable through this reader. */
private[chronicle] final class PostgresFrozenTransferRegistry(fence: PostgresTransferFence, frozen: Frozen) {
  import PostgresFrozenTransferRegistry.*
  import PostgresFrozenTransferRead.*
  private val read = new PostgresFrozenTransferRead(fence,frozen)
  private val issuer = UUID.nameUUIDFromBytes(s"chronicle-postgres-source-account-v1:${frozen.header.archive}".getBytes(UTF_8))

  def page(kind: Kind, after: Option[Cursor], bounds: Bounds): IO[ReadPage] = read.unit { s =>
    requireOrders(s,orders)
    if (kind == Kind.Adoption) adoptions(s,after,bounds)
    else if (accounts.contains(kind)) account(s,kind,after,bounds)
    else {
      val plan = plans.getOrElse(kind,throw TransferFailure(Refusal.InvalidRecord,Some(kind)))
      val cursor = read.cursor(kind,after)
      val table = s"FROM ONLY ${s.table(plan.order.relation)}"
      if (kind == Kind.Epochs && cursor.nonEmpty) read.result(kind,after,bounds,Vector.empty,false,0,0)
      else {
        val range = table + cursor.fold("")(_ => s" WHERE ${plan.order.after}")
        val (rows,more,examined,charged) = rowRange(s.connection,kind,range,cursor.toVector.flatMap(params),plan.order.orderBy,
          plan.size,plan.columns,bounds.records)(plan.decode)
        if (kind == Kind.Epochs) requireRead(rows.size == 1,Refusal.SourceLayout,kind)
        read.result(kind,after,bounds,rows,kind != Kind.Epochs && more,examined,charged)
      }
    }
  }

  /** A child stream of a single parent/field. Compose the all-kind ValueBlock walk from blocked references in the
    * parent streams; searching for the next non-inline value can otherwise traverse an unbounded inline gap. */
  def blocks(parent: Key, field: ValueField, after: Option[Cursor], bounds: Bounds): IO[BlockPage] = read.unit { s =>
    requireOrders(s,orders)
    Cursor(parent.kind,read.snapshot,CursorPosition.Keyset(parent)).check(parent.kind,read.snapshot)
    val last = read.cursor(Kind.ValueBlock,after).map { k => k.parts match {
      case Vector(Part.Parent(p),Part.Num(f),Part.Num(at)) if p == parent && f == field.ordinal => at
      case _ => throw TransferFailure(Refusal.InvalidCursor,Some(Kind.ValueBlock))
    }}
    val (value,charged) = parent.kind match {
      case Kind.Adoption if field == ValueField.Document =>
        val position = adoptionPosition(parent)
        val seek = adoptionSeek(s,Option.when(position > 1)(position-1),1)
        val held = seek.rows.headOption.filter(_.ordinal == position).getOrElse(throw TransferFailure(Refusal.MissingLink,Some(parent.kind)))
        (utf8(held.document),seek.nativeBytes)
      case kind =>
        val plan = plans.getOrElse(kind,throw TransferFailure(Refusal.InvalidRecord,Some(kind)))
        val column = plan.valueColumn.filter(_._1 == field).map(_._2).getOrElse(throw TransferFailure(Refusal.InvalidRecord,Some(kind)))
        val predicate = plan.order.columns.map(k => s"$k=?").mkString(" AND ")
        val from = s"FROM ONLY ${s.table(plan.order.relation)} WHERE $predicate"
        val args = params(parent)
        val size = Sql.one(s.connection,s"SELECT ${plan.size} $from",args*)(_.getLong(1))
          .getOrElse(throw TransferFailure(Refusal.MissingLink,Some(parent.kind)))
        requireRead(size <= NativeBytes,Refusal.Limit,kind)
        val bytes = Sql.one(s.connection,s"SELECT $column::text $from",args*) { r =>
          val json = parseJson(r.getString(1),kind)
          if (kind == Kind.Space) verifiedSpace(args.head.asInstanceOf[String],json)
          canonicalJson(json)
        }.getOrElse(throw TransferFailure(Refusal.SourceChanged,Some(kind)))
        requireRead(bytes.size.toLong <= NativeBytes,Refusal.Limit,kind)
        (bytes,size)
    }
    val blocked = value.size > BlockBytes
    last.foreach(at => requireRead(blocked && at >= 0 && at < value.size && at % BlockBytes == 0,Refusal.InvalidCursor,Kind.ValueBlock))
    val from = last.fold(0L)(_ + BlockBytes)
    var framed = 0L
    var offset = from
    var done = 0
    val records = Vector.newBuilder[Record]
    var full = false
    while (blocked && offset < value.size && done < bounds.records && !full) {
      val until = math.min(value.size.toLong,offset+BlockBytes)
      val row = Record.ValueBlock(parent,field,offset,value.slice(offset.toInt,until.toInt))
      val length = encode(row).size.toLong
      if (length > bounds.bytes-framed) full = true
      else { records += row; offset = until; done += 1; framed += length }
    }
    requireRead(!full || done > 0,Refusal.Limit,Kind.ValueBlock)
    BlockPage(read.result(Kind.ValueBlock,after,bounds,records.result(),blocked && offset < value.size,1,charged),value.size.toLong)
  }

  private def adoptionSeek(s: PostgresTransferFence.ReadSession, after: Option[Long], count: Int): PostgresManifestHistory.Page =
    try PostgresManifestHistory.seek(s.connection,s.schema,EmbeddingLedger.table,EmbeddingLedger.namespace,after,count,NativeBytes)
    catch {
      case e: RetrievalError if e.code == "read-budget" => throw TransferFailure(Refusal.Limit,Some(Kind.Adoption))
      case _: RetrievalError | _: IllegalStateException => throw TransferFailure(Refusal.InvalidRecord,Some(Kind.Adoption))
    }

  private def adoptions(s: PostgresTransferFence.ReadSession, after: Option[Cursor], bounds: Bounds): ReadPage = {
    val got = adoptionSeek(s,read.cursor(Kind.Adoption,after).map(adoptionPosition),bounds.records)
    val rows = got.rows.map { row =>
      val document = utf8(row.document)
      val value = if (document.size <= BlockBytes) Value.Opaque(document) else Value.Blocked(ValueForm.Opaque,ValueRef(document.size.toLong,Digest.hash(document)))
      Record.Adoption(EmbeddingLedger.namespace,row.ordinal,row.adoption.manifest.id,value,row.adoption.source == ManifestSource.Reported,row.adoption.adoptedAt)
    }
    read.result(Kind.Adoption,after,bounds,rows,got.more,got.candidates,got.nativeBytes)
  }

  private def account(s: PostgresTransferFence.ReadSession, kind: Kind, after: Option[Cursor], bounds: Bounds): ReadPage = {
    val plan = accounts(kind)
    val accountKind = kind.accountKind.get
    val index = AccountRecord.Kinds.indexOf(accountKind)
    val c = s.connection
    val start = s"$index:"
    val raw = after.map { cur =>
      cur.check(kind,read.snapshot)
      val bytes = cur.accountPosition(issuer)
      requireRead(bytes.size <= MaxKeyBytes,Refusal.InvalidCursor,kind)
      val pos = try UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toArray)).toString
      catch { case NonFatal(_) => throw TransferFailure(Refusal.InvalidCursor,Some(kind)) }
      requireRead(pos.startsWith(start) && pos.length > start.length && !pos.contains('\u0000'),Refusal.InvalidCursor,kind)
      pos
    }
    AccountLayout.foreach(s.table)
    requireRead(AccountExportSql.current(c),Refusal.SourceLayout,kind)
    val columns = Sql.rows(c,"""SELECT a.attname,CASE WHEN t.typnamespace='pg_catalog'::pg_catalog.regnamespace THEN t.typname ELSE '' END
      FROM pg_catalog.pg_attribute a JOIN pg_catalog.pg_type t ON t.oid=a.atttypid
      WHERE a.attrelid=pg_catalog.to_regclass(?) AND a.attnum>0 AND NOT a.attisdropped""",s.table(plan.order.relation))(r => r.getString(1) -> r.getString(2))
    // The library selects the whole native row. Do not fetch a new column the byte probe and the library do not carry.
    requireRead(columns.toMap == plan.columns,Refusal.SourceLayout,kind)
    val library = AccountExportSql.on(c,IndexingService.Chronicle)
    def load(count: Int): ponygirls.auth.AccountPiece = {
      val piece = try library.records(Some(raw.getOrElse(start)),count)
      catch { case _: AccountFailure | _: IllegalArgumentException | _: IllegalStateException => throw TransferFailure(Refusal.InvalidRecord,Some(kind)) }
      requireRead(piece.records.size <= count && piece.records.forall(_.kind == accountKind),Refusal.SourceChanged,kind)
      piece
    }
    def done(rows: Vector[Record], position: Option[String], examined: Int, charged: Long, framed: Long): ReadPage = {
      val next = position.map(pos => Cursor(kind,read.snapshot,CursorPosition.Account(issuer,utf8(pos))))
      val page = Page(rows,next)
      page.check(kind,after,read.snapshot,bounds)
      ReadPage(page,examined,charged,framed)
    }
    def withinBytes(records: Vector[AccountRecord]): (Vector[Record], Long) = {
      var framed = 0L
      val prefix = records.map(Record.Account.apply).takeWhile { row =>
        val length = encode(row).size.toLong
        val fits = length <= bounds.bytes-framed
        if (fits) framed += length
        fits
      }
      requireRead(prefix.nonEmpty || records.isEmpty,Refusal.Limit,kind)
      (prefix,framed)
    }
    if (kind == Kind.Preference) {
      val nativeRow = preferenceRow(s)
      val cap = math.min(bounds.records,(NativeBytes/(2*nativeRow)).toInt)
      val got = load(cap)
      def position(piece: ponygirls.auth.AccountPiece, asked: Int): Option[String] = {
        val withinKind = piece.next.filter(p => p.startsWith(start) && p.length > start.length)
        requireRead(withinKind.nonEmpty == (piece.records.size == asked),Refusal.SourceChanged,kind)
        withinKind
      }
      val original = position(got,cap)
      val (rows,framed) = withinBytes(got.records)
      if (rows.size == got.records.size) done(rows,original,got.records.size,nativeRow*got.records.size,framed)
      else {
        val cut = load(rows.size)
        requireRead(cut.records == got.records.take(rows.size),Refusal.SourceChanged,kind)
        val count = got.records.size+cut.records.size
        done(rows,position(cut,rows.size),count,nativeRow*count,framed)
      }
    } else {
      val last = raw.map(_.drop(start.length))
      val key = plan.order.columns.head
      val where = last.fold("")(_ => s"WHERE $key>?")
      val candidates = Sql.rows(c,s"SELECT $key,${plan.size} FROM ONLY ${s.table(plan.order.relation)} $where ORDER BY $key LIMIT ?",
        (last.toList :+ bounds.records)*)(r => r.getString(1) -> r.getLong(2))
      val (keys,charged) = admit(kind,candidates,NativeBytes)
      if (keys.isEmpty) done(Vector.empty,None,0,0,0)
      else {
        val piece = load(keys.size)
        requireRead(piece.records.size == keys.size && piece.next.contains(start+keys.last),Refusal.SourceChanged,kind)
        val (records,framed) = withinBytes(piece.records)
        val more = records.size < candidates.size || candidates.size == bounds.records
        done(records,Option.when(more)(start+keys(records.size-1)),candidates.size,charged,framed)
      }
    }
  }
}

private[chronicle] object PostgresFrozenTransferRegistry {
  import PostgresFrozenTransferRead.*

  final case class BlockPage(read: ReadPage, valueBytes: Long)

  private val MaxKeyBytes = 8192
  private val Preferences = "ponygirls_indexing_preferences"
  private val AccountLayout = Vector("ponygirls_account_schema","ponygirls_imperative_schema",Preferences)
  // In addition to the owner key: the library's fixed service selector, two booleans, bigint and row framing.
  private val PreferenceFixedCharge = 128L
  private def preferenceRow(s: PostgresTransferFence.ReadSession): Long = {
    val ownerKeyBytes = IndexingPreferenceSql.ownerKey("").length
    val constraint = s"(owner_key ~ '^[0-9a-f]{$ownerKeyBytes}$$'::text)"
    val hasBound = Sql.one(s.connection,"""SELECT EXISTS(SELECT 1 FROM pg_catalog.pg_constraint k
      WHERE k.conrelid=pg_catalog.to_regclass(?) AND k.contype='c' AND k.convalidated
        AND pg_catalog.pg_get_expr(k.conbin,k.conrelid)=?)""",s.table(Preferences),constraint)(_.getBoolean(1)).contains(true)
    requireRead(hasBound,Refusal.SourceLayout,Kind.Preference)
    PreferenceFixedCharge+ownerKeyBytes
  }
  private case class Plan(order: Ordered, columns: String, size: String, valueColumn: Option[(ValueField,String)], decode: ResultSet => Record)
  private case class AccountPlan(order: Ordered, columns: Map[String,String]) {
    def size: String = charge(columns.toVector.sortBy(_._1).flatMap {
      case (name,"text" | "bytea") => Some(accountFieldBytes(name))
      case (name,"_text") => Some(packedBytes(name))
      case _ => None
    }*)
  }
  private def row(table: String, keys: String*)(columns: String, size: String, value: Option[(ValueField,String)])(decode: ResultSet => Record): Plan =
    Plan(Ordered(table,keys.toVector),columns,size,value,decode)
  private def account(table: String, keys: String*)(types: (String,String)*): AccountPlan =
    AccountPlan(Ordered(table,keys.toVector),types.flatMap((t,ns) => ns.split(' ').map(_ -> t)).toMap)
  private def texts(columns: String*): Seq[String] = columns.map(textBytes)
  private def id(r: ResultSet,col: Int): UUID = r.getObject(col,classOf[UUID])
  private def at(r: ResultSet,col: Int): Instant = r.getObject(col,classOf[OffsetDateTime]).toInstant

  private val plans: Map[Kind,Plan] = Map(
    Kind.User -> row("ch_users","id")("id,login,enabled,credential",charge(texts("id","login","credential")*),None)(r =>
      Record.User(r.getString(1),r.getString(2),r.getBoolean(3),r.getString(4))),
    Kind.Group -> row("ch_groups","id")("id,owner,name",charge(texts("owner","name")*),None)(r =>
      Record.Group(id(r,1),r.getString(2),r.getString(3))),
    Kind.Member -> row("ch_members","group_id","user_id")("group_id,user_id",charge(textBytes("user_id")),None)(r =>
      Record.Member(id(r,1),r.getString(2))),
    Kind.Invite -> row("ch_invites","id")("id,group_id,target,expires,accepted",charge(textBytes("target")),None)(r =>
      Record.Invite(id(r,1),id(r,2),r.getString(3),at(r,4),r.getBoolean(5))),
    Kind.Mutation -> row("ch_mutations","owner","request_id")("owner,request_id,digest,result::text,token",
      charge(texts("owner","digest") :+ packedBytes("result")*),Some(ValueField.Result -> "result"))(r =>
      Record.Mutation(r.getString(1),id(r,2),r.getString(3),semantic(parseJson(r.getString(4),Kind.Mutation),Kind.Mutation),Option(id(r,5)))),
    Kind.Epochs -> row("ch_security_epoch","singleton")("revision,indexing_revision",charge(),None)(r =>
      Record.Epochs(r.getLong(1),r.getLong(2))),
    Kind.Space -> row("ch_embedding_spaces","id")("id,descriptor::text",charge(textBytes("id"),packedBytes("descriptor")),Some(ValueField.Descriptor -> "descriptor"))(r => {
      val name = r.getString(1); val json = parseJson(r.getString(2),Kind.Space)
      Record.Space(name,verifiedSpace(name,json).dimensions,semantic(json,Kind.Space))
    }),
    Kind.Profile -> row("ch_index_profiles","profile")("profile,embedding_space,policy,descriptor::text",
      charge(texts("profile","embedding_space","policy") :+ packedBytes("descriptor")*),Some(ValueField.Descriptor -> "descriptor"))(r =>
      Record.Profile(r.getString(1),r.getString(2),r.getString(3),semantic(parseJson(r.getString(4),Kind.Profile),Kind.Profile))),
    Kind.OwnerTarget -> row("ch_owner_targets","owner")("owner,profile,epoch",charge(texts("owner","profile")*),None)(r =>
      Record.OwnerTarget(r.getString(1),r.getString(2),r.getLong(3))),
    Kind.SpaceChange -> row("ch_embedding_space_changes","id")("id,changed_at,profile,embedding_space,earlier_profiles,owners,jobs_ended,jobs_queued,failures_carried,runs_continued,chains_dropped",
      charge(texts("profile","embedding_space")*),None)(r =>
      Record.SpaceChange(r.getLong(1),at(r,2),r.getString(3),r.getString(4),r.getInt(5),r.getInt(6),r.getInt(7),r.getInt(8),r.getInt(9),r.getInt(10),r.getInt(11)))
  )
  private val accounts: Map[Kind,AccountPlan] = Map(
    Kind.Fingerprint -> account("ponygirls_account_users","id")("text" -> "id identity","bool" -> "enabled"),
    Kind.BrowserSession -> account("ponygirls_account_sessions","digest")("text" -> "id owner digest password_identity","timestamptz" -> "expires_at"),
    Kind.Token -> account("ponygirls_account_tokens","id")("text" -> "id owner digest name","_text" -> "scopes","bool" -> "revoked managed","timestamptz" -> "created_at"),
    Kind.ImperativeUser -> account("ponygirls_imperative_users","id")(
      "text" -> "id status email password_hash totp_key_id created_via created_by approved_by","bytea" -> "totp_nonce totp_secret",
      "bool" -> "totp_required admin","int8" -> "totp_last_step","int4" -> "password_failures totp_failures recovery_failures",
      "timestamptz" -> "password_failed_at totp_failed_at recovery_failed_at created_at approved_at credentials_at updated_at"),
    Kind.Enrollment -> account("ponygirls_imperative_enrollments","id")("text" -> "id digest username kind created_by","timestamptz" -> "created_at expires_at"),
    Kind.Preference -> account(Preferences,"service","owner_key")("text" -> "service owner_key","bool" -> "user_choice admin_override","int8" -> "epoch")
  )
  private val orders = (plans.values.map(_.order).toVector ++ accounts.values.map(_.order) :+ Ordered(EmbeddingLedger.table,Vector("namespace","ordinal"))).sortBy(_.relation)

  private def params(key: Key): Vector[Sql.Param] = key.parts.map {
    case Part.Text(t) if t.length <= MaxKeyBytes && !t.contains('\u0000') && utf8(t).size <= MaxKeyBytes => t
    case Part.Id(id) => id
    case Part.Num(n) => n
    case _ => throw TransferFailure(Refusal.InvalidCursor,Some(key.kind))
  }
  private def adoptionPosition(key: Key): Long = key.parts match {
    case Vector(Part.Text(ns),Part.Num(n)) if ns == EmbeddingLedger.namespace && n > 0 => n
    case _ => throw TransferFailure(Refusal.InvalidCursor,Some(Kind.Adoption))
  }
  private def parseJson(text: String, kind: Kind): Json = io.circe.parser.parse(text).fold(_ => throw TransferFailure(Refusal.InvalidRecord,Some(kind)),identity)
  private def verifiedSpace(id: String,json: Json): EmbeddingSpace =
    try EmbeddingSpace.verified(id,json) catch { case _: RetrievalError => throw TransferFailure(Refusal.InvalidRecord,Some(Kind.Space)) }
  private def semantic(json: Json, kind: Kind): Value = {
    val bytes = canonicalJson(json)
    requireRead(bytes.size.toLong <= NativeBytes,Refusal.Limit,kind)
    if (bytes.size <= BlockBytes) Value.SemanticJson(json)
    else Value.Blocked(ValueForm.SemanticJson,ValueRef(bytes.size.toLong,Digest.hash(bytes)))
  }
}
