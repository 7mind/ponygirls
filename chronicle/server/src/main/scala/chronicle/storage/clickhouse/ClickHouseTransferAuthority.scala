package chronicle.storage.clickhouse

import chronicle.{ArchiveDeclaration, DeclaredUsers, Wire}
import chronicle.api.Result
import cats.effect.IO
import cats.syntax.all.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.*
import java.nio.charset.StandardCharsets.UTF_8
import chronicle.storage.transfer.Manifest.{Digest, Part, Record, Value}
import io.circe.{Codec, Json}
import ponygirls.clickhouse.EngineConfig
import java.time.Instant
import java.util.UUID
import ponygirls.auth.{AccountImportRefusal, AccountImportRefused, AccountRecord, DeclaredDirectory, IndexingService}
import ponygirls.auth.clickhouse.ClickHouseAccounts
import ponygirls.clickhouse.{Columns, Found, KeyRange, Parameter, ReadLimits, ReadView, Row, SnapshotQuery, SnapshotTable, StagedRow, StagedTable, Staging, UnitLimits, WriteView}
import scala.util.control.NonFatal

private[clickhouse] object ClickHouseTransferAuthority {
  import ClickHouseTransferRows.{check, refuse}
  import Manifest.{Kind as Logical}
  import ChronicleKinds.{Epoch, Group, IndexingKey, Invite, InviteByGroup, InviteByUser, Login, Member, MemberOf, Mutation, SecurityKey, User}
  private val Service = IndexingService.Chronicle
  private val LastExpiry = Instant.parse("2286-11-20T17:46:39.999999Z") // runtime's ten epoch-second digits

  final class Deployment private[ClickHouseTransferAuthority] (val identity: Digest, val directory: DeclaredDirectory, val dimensions: List[Int])
  /** Both endpoints must bind this declaration, not just a caller-supplied digest unrelated to the roles. */
  def deployment(declaration: ArchiveDeclaration): Deployment = {
    def texts(values: String*): Json = Json.arr(values.map(Json.fromString)*)
    val users = declaration.users
    val profiles = declaration.profiles
    val witness = Json.obj(
      "domain" -> Json.fromString("chronicle-transfer-declaration-v1"),
      "users" -> Json.arr(users.sortBy(_.id).map(u => Json.arr(texts(u.id, u.login, u.credential), Json.fromBoolean(u.enabled), Json.fromBoolean(u.admin)))*),
      "accountsEnabled" -> Json.fromBoolean(declaration.accountsEnabled),
      "tokens" -> Json.arr(declaration.tokens.sortBy(_.id.toString).map(t =>
        Json.arr(texts(t.id.toString, t.owner, t.name, t.hash), texts(t.scopes.map(_.toString)*), Json.fromBoolean(t.operateJobs)))*),
      "profiles" -> texts(profiles.profiles.map(_.profile).sorted*), "preferred" -> Json.fromString(profiles.preferred.profile))
    new Deployment(Digest.hash(Manifest.canonicalJson(witness)), DeclaredUsers.directoryOf(users), profiles.profiles.map(_.embedding.dimensions))
  }

  def supported(kind: Logical): Boolean = kind.family == Manifest.Family.Authority
  def requireSupported(kind: Logical): Unit = check(supported(kind), Refusal.InvalidRecord, Some(kind))

  // Stage native row values via the account library's own encoders, in a private view. No account field is decoded
  // by Chronicle, and a product account row is not written until link calls that same library with the real view.
  final case class Item(rows: Vector[Row], dependencies: Vector[String])
  given Codec[Columns] = Codec.forProduct7("s1", "s2", "n1", "n2", "t1", "a1", "a2")(Columns.apply)(c => (c.s1, c.s2, c.n1, c.n2, c.t1, c.a1, c.a2))
  given Codec[Row] = Codec.forProduct4("kind", "key", "body", "columns")(Row.apply)(r => (r.kind, r.key, r.body, r.columns))
  given Codec[Item] = Codec.forProduct2("rows", "dependencies")(Item.apply)(i => (i.rows, i.dependencies))

  def claim(kind: String, key: String): String = Digest.hash(Manifest.canonicalJson(Json.arr(Json.fromString(kind), Json.fromString(key)))).hex
  private def reference(link: Manifest.Link): String = link match {
    case Manifest.Link.Exact(key) =>
      val (kind, nativeKey) = orderedKey(key)
      claim(kind.name, nativeKey)
    case _ => refuse(Refusal.InvalidRecord)
  }

  def item(record: Record, directory: DeclaredDirectory, limits: UnitLimits, answerBytes: Long): Item = {
    requireSupported(record.kind)
    val rows = try record match {
      case r: Record.User =>
        // A user that no declaration holds (an imperative account that an administrator approved, or a declared user since
        // removed) is stored as it is recorded and is never an administrator: `admins` holds declared ids only. Its login,
        // flag and credential identity are bound by the manifest and, on readback, by this same projection.
        Vector(UserRow.row(StoredUser(r.id, r.login, r.enabled, directory.admins(r.id), r.credentialIdentity)), LoginRow.row(r.login -> r.id))
      case r: Record.Group => Vector(Sharing.groupRow(r.id, r.owner, r.name))
      case r: Record.Member => Sharing.transferredMember(r.group, r.user)
      case r: Record.Invite =>
        check(!r.expires.isBefore(Instant.EPOCH) && !r.expires.isAfter(LastExpiry), Refusal.Limit, Some(r.kind))
        check(r.expires.getNano % 1000 == 0, Refusal.InvalidRecord, Some(r.kind))
        Sharing.transferredInvitation(r.id, r.group, r.target, r.expires, r.accepted)
      case r: Record.Mutation => r.result match {
        case Value.SemanticJson(json) =>
          val result = Wire.decode(Result.codecJson, json)
          check(Manifest.canonicalJson(json) == Manifest.canonicalJson(Wire.encode(Result.codecJson, result)), Refusal.InvalidRecord, Some(r.kind))
          Vector(MutationRow.row(r.owner, r.request, StoredMutation(r.digest, result, r.token)))
        case _: Value.Blocked => throw TransferFailure(Refusal.InvalidRecord, Some(Logical.ValueBlock))
        case _ => throw TransferFailure(Refusal.InvalidRecord, Some(r.kind))
      }
      case r: Record.Epochs =>
        check(r.security >= 0L && r.indexing >= 0L, Refusal.InvalidRecord, Some(r.kind))
        Vector(EpochRow.row(SecurityKey, r.security), EpochRow.row(IndexingKey, r.indexing))
      case r: Record.Account =>
        val buffer = new Scratch(limits, answerBytes, Vector.empty)
        accountImport(buffer, Vector(r.account), r.kind)
        val encoded = buffer.values
        check(accountOf(encoded, r.kind, limits, answerBytes) == r.account, Refusal.InvalidRecord, Some(r.kind))
        encoded
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(record.kind))
    } catch {
      case e: TransferFailure => throw e
      case NonFatal(_) => throw TransferFailure(Refusal.InvalidRecord, Some(record.kind))
    }
    check(rows.forall(row => Keys.fits(row.key) && RawFiles.maxControlLine(row) <= limits.rowJson &&
      Measure.of(row) <= ReadLimits.of(answerBytes).answerBytes), Refusal.Limit, Some(record.kind))
    Item(rows, Manifest.links(record).map(reference))
  }

  /** Read the staged product values through their native codecs and require the exact projection, including the
    * role supplied by the bound declaration and the derived keys not carried by the logical record. */
  def logical(staged: Item, kind: Logical, directory: DeclaredDirectory, limits: UnitLimits, answerBytes: Long): Record = {
    val view = new Scratch(limits, answerBytes, staged.rows)
    val record = if (kind.accountKind.nonEmpty) Record.Account(accountOf(staged.rows, kind, limits, answerBytes))
    else if (kind == Logical.Epochs) epochs(view).headOption.getOrElse(throw TransferFailure(Refusal.MissingLink, Some(kind)))
    else {
      val primary = kind match {
        case Logical.User => User
        case Logical.Group => Group
        case Logical.Member => Member
        case Logical.Invite => Invite
        case Logical.Mutation => Mutation
        case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
      }
      val row = staged.rows.find(_.kind == primary.name).getOrElse(throw TransferFailure(Refusal.MissingLink, Some(kind)))
      read(view, kind, row)
    }
    check(item(record, directory, limits, answerBytes) == staged, Refusal.InvalidBytes, Some(kind))
    record
  }

  def accountImport(view: WriteView, records: Vector[AccountRecord], kind: Logical): Unit =
    try ClickHouseAccounts.imported(view, records) catch {
      case e: AccountImportRefused => throw TransferFailure(if (e.refusal == AccountImportRefusal.Duplicate) Refusal.Duplicate else Refusal.InvalidRecord, Some(kind))
    }

  def accountOf(rows: Vector[Row], kind: Logical, limits: UnitLimits, answerBytes: Long): AccountRecord = {
    val records = ClickHouseAccounts.exported(new Scratch(limits, answerBytes, rows), Service)
    var next = Option.empty[String]
    var observed = Vector.empty[AccountRecord]
    var more = true
    while (more) {
      val piece = records.records(next, 2)
      observed ++= piece.records
      next = piece.next
      more = next.nonEmpty
    }
    check(observed.size == 1 && kind.accountKind.contains(observed.head.kind), Refusal.InvalidRecord, Some(kind))
    observed.head
  }

  /** A bounded in-unit projection of the library, for one opaque record (or the bounded enrollment uniqueness
    * check). It has no SQL, stage or clock authority. */
  final class Scratch(val unitLimits: UnitLimits, val maxAnswerBytes: Long, initial: Vector[Row]) extends WriteView {
    private var held = initial.map(r => (r.kind, r.key) -> r).toMap
    def values: Vector[Row] = held.valuesIterator.toVector.sortBy(r => (r.kind, r.key))
    def get(kind: String, key: String): Option[Row] = held.get(kind -> key)
    def range(r: KeyRange): Vector[Row] = {
      val order = new Ordering[String] {
        def compare(a: String, b: String): Int = java.util.Arrays.compareUnsigned(Manifest.utf8(a).toArray, Manifest.utf8(b).toArray)
      }
      val direction = if (r.reverse) order.reverse else order
      values.filter(row => row.kind == r.kind && row.key.startsWith(r.prefix) && r.beyond.forall(direction.lt(_, row.key)))
        .sortBy(_.key)(using direction).take(r.limit)
    }
    def getAll(keys: Seq[(String, String)], ranges: Seq[KeyRange]): Found = Found(keys.iterator.map(get).toVector, ranges.iterator.map(range).toVector)
    def put(row: Row): Unit = held = held.updated(row.kind -> row.key, row)
    def delete(kind: String, key: String): Unit = held = held.removed(kind -> key)
    def attempt[A](work: => A): A = { val before = held; try work catch { case NonFatal(e) => held = before; throw e } }
    private def unavailable: Nothing = throw new IllegalStateException("no engine authority in an account projection")
    def head: Long = unavailable
    def stamp: Long = unavailable
    def relyOnLease(until: Long): Unit = unavailable
    def record(stage: ponygirls.clickhouse.Stage): String = unavailable
    def staging: Staging = unavailable
    def select[A](query: SnapshotQuery)(decode: ponygirls.clickhouse.Record => A): Vector[A] = unavailable
    def staged(table: StagedTable, namespace: String, source: String, stage: String, from: Long, limit: Int): Vector[StagedRow] = unavailable
  }

  def orderedKey(key: Manifest.Key): (Kind, String) = (key.kind, key.parts) match {
    case (Logical.User, Vector(Part.Text(id))) => User -> User.key(id)
    case (Logical.Group, Vector(Part.Id(id))) => Group -> Group.key(id)
    case (Logical.Member, Vector(Part.Id(group), Part.Text(user))) => Member -> Member.key(group, user)
    case (Logical.Invite, Vector(Part.Id(id))) => Invite -> Invite.key(id)
    case (Logical.Mutation, Vector(Part.Text(owner), Part.Id(id))) => Mutation -> Mutation.key(owner, id)
    case _ => throw TransferFailure(Refusal.InvalidCursor, Some(key.kind))
  }

  /** The product key escapes '%' and '/', which does not preserve the manifest's UTF-8 order. Order and seek in
    * logical components, then decode the selected native rows. No sorted copy of the authority set is retained. */
  def ordered(view: ReadView, head: NativeHead, prefixes: ClickHouseTransferControlPrefixes, kind: Logical, after: Option[Manifest.Cursor], limit: Int): Vector[Record] = {
    val native = kind match {
      case Logical.User => User
      case Logical.Group => Group
      case Logical.Member => Member
      case Logical.Invite => Invite
      case Logical.Mutation => Mutation
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
    }
    def component(index: Int): String = if (native.parts.size == 1) "key" else s"splitByChar('/', key)[$index]"
    def text(index: Int): String = {
      val held = component(index)
      s"if($held = '%', '', replaceAll(replaceAll($held, '%2F', '/'), '%25', '%'))"
    }
    val fields = kind match {
      case Logical.User => List(text(1))
      case Logical.Member => List(component(1), text(2))
      case Logical.Mutation => List(text(1), component(2))
      case _ => List("key")
    }
    val names = fields.indices.map(i => s"k$i").toList
    val parts = after.toVector.flatMap(_.position match {
      case Manifest.CursorPosition.Keyset(key) if key.kind == kind => key.parts
      case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
    })
    val args = parts.zipWithIndex.map {
      case (Part.Id(id), i) => s"a$i" -> Parameter.Text(id.toString)
      case (Part.Text(id), i) => s"a$i" -> Parameter.Text(id)
      case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
    }
    val tuple = names.mkString("tuple(", ", ", ")")
    val condition = if (after.isEmpty) "" else {
      check(args.size == fields.size, Refusal.InvalidCursor, Some(kind))
      val beyond = args.map((name, _) => s"{$name:String}").mkString("tuple(", ", ", ")")
      s" WHERE $tuple > $beyond"
    }
    val select = fields.zip(names).map((field, name) => s"$field AS $name").mkString(", ")
    val textFirst = kind == Logical.User || kind == Logical.Mutation
    val prefixExpr = s"substringUTF8(${fields.head},1,2)"
    def canonicalText(i: Int): String = {
      val decoded = text(i)
      s"${component(i)} = if($decoded = '', '%', replaceAll(replaceAll($decoded, '%', '%25'), '/', '%2F'))"
    }
    def canonicalId(i: Int) = s"${component(i)} = toString(toUUIDOrZero(${component(i)}))"
    val canonical = kind match {
      case Logical.User => canonicalText(1)
      case Logical.Member => s"${canonicalId(1)} AND ${canonicalText(2)}"
      case Logical.Mutation => s"${canonicalText(1)} AND ${canonicalId(2)}"
      case _ => canonicalId(1)
    }
    val valid = s"length(splitByChar('/',key)) = ${fields.size} AND $canonical"
    val (partitions,answerRows) = prefixes.ordered(view,head,native.name,kind,prefixExpr,valid)
    val out = Vector.newBuilder[String]; var left = limit
    val first = parts.headOption.map { case Part.Text(t) => t; case Part.Id(id) => id.toString; case _ => throw TransferFailure(Refusal.InvalidCursor,Some(kind)) }
    val it = partitions.iterator.filter(p => first.forall(k => k.startsWith(p) || Manifest.textOrder.gt(p,k)))
    while (left > 0 && it.hasNext) {
      val part = it.next(); val prefix = if (textFirst) Keys.text(part) else part
      val where = if (condition.isEmpty) " WHERE" else condition + " AND"
      val query = SnapshotQuery(s"SELECT key, $select FROM authority$where $prefixExpr = {part:String} ORDER BY $tuple LIMIT $left",
        List(SnapshotTable("authority",native.name,prefix)),("part" -> Parameter.Text(part)) :: args.toList)
      val got = view.select(query)(_.text("key")); out ++= got; left -= got.size
    }
    val keys = out.result()
    ClickHouseTransferStage.keyPages(keys)(k => native.name -> k).iterator.flatMap(_.grouped(answerRows)).flatMap { page =>
      view.getAll(page.map(key => native.name -> key), Vector.empty).rows.map { row =>
        val observed = read(view, kind, kept(row, kind))
        Manifest.links(observed).foreach {
          case Manifest.Link.Exact(key) =>
            val (table, id) = orderedKey(key)
            check(view.get(table.name, id).nonEmpty, Refusal.MissingLink, Some(kind))
          case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
        }
        observed
      }
    }.toVector
  }

  private def id(row: Row, kind: Kind): UUID = Stored.id(kind, row.key)
  private def kept[A](value: Option[A], kind: Logical): A = value.getOrElse(throw TransferFailure(Refusal.MissingLink, Some(kind)))
  def read(view: ReadView, kind: Logical, row: Row): Record = kind match {
    case Logical.User =>
      val user = UserRow.value(row)
      check(view.get(Login.name, Login.key(user.login)).contains(LoginRow.row(user.login -> user.id)), Refusal.MissingLink, Some(kind))
      Record.User(user.id, user.login, user.enabled, user.credential)
    case Logical.Group =>
      val group = id(row, Group)
      val (owner, name) = kept(Sharing.group(view, group), kind)
      Record.Group(group, owner, name)
    case Logical.Member =>
      val Vector(g, u) = (Stored.parts(Member, row.key): @unchecked)
      val group = Stored.id(Member, g); val user = Stored.text(Member, u)
      check(Sharing.transferredMember(group, user).forall(r => view.get(r.kind, r.key).contains(r)), Refusal.MissingLink, Some(kind))
      Record.Member(group, user)
    case Logical.Invite =>
      val invite = kept(Sharing.invitation(view, id(row, Invite)), kind)
      check(Sharing.transferredInvitation(invite.id, invite.group, invite.target, invite.expires, invite.accepted)
        .forall(r => view.get(r.kind, r.key).contains(r)), Refusal.MissingLink, Some(kind))
      Record.Invite(invite.id, invite.group, invite.target, invite.expires, invite.accepted)
    case Logical.Mutation =>
      val Vector(o, i) = (Stored.parts(Mutation, row.key): @unchecked)
      val owner = Stored.text(Mutation, o); val request = Stored.id(Mutation, i)
      val stored = kept(MutationRow.get(view, owner, request), kind)
      Record.Mutation(owner, request, stored.digest, Value.SemanticJson(Wire.encode(Result.codecJson, stored.result)), stored.token)
    case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
  }

  def epochs(view: ReadView): Vector[Record] = {
    val keys = Vector(SecurityKey, IndexingKey)
    val values = view.getAll(keys.map(Epoch.name -> _), Vector.empty).rows
    if (values.forall(_.isEmpty)) Vector.empty
    else Vector(Record.Epochs(EpochRow.value(kept(values(0), Logical.Epochs)), EpochRow.value(kept(values(1), Logical.Epochs))))
  }

  val reverseKinds: Vector[Kind] = Vector(Login, MemberOf, InviteByGroup, InviteByUser, Epoch)
  def validateReverse(view: ReadView, kind: Kind, rows: Vector[Row]): Unit = rows.foreach { row =>
    if (kind == Epoch) {
      check(row.key == SecurityKey || row.key == IndexingKey,Refusal.InvalidDensity,Some(Logical.Epochs)); EpochRow.value(row); ()
    } else if (kind == Login) {
      val (login, user) = LoginRow.value(row)
      check(Users.get(view, user).exists(_.login == login), Refusal.MissingLink, Some(Logical.User))
    } else if (kind == MemberOf) {
      val Vector(u, g) = (Stored.parts(MemberOf, row.key): @unchecked)
      val user = Stored.text(MemberOf, u); val group = Stored.id(MemberOf, g)
      check(Sharing.transferredMember(group, user).forall(r => view.get(r.kind, r.key).contains(r)), Refusal.MissingLink, Some(Logical.Member))
    } else {
      val Vector(_, i) = (Stored.parts(kind, row.key): @unchecked)
      val invite = kept(Sharing.invitation(view, Stored.id(kind, i)), Logical.Invite)
      check(Sharing.transferredInvitation(invite.id, invite.group, invite.target, invite.expires, invite.accepted).contains(row),
        Refusal.MissingLink, Some(Logical.Invite))
    }
  }

  def exported(view: ReadView, after: Option[String], limit: Int): ponygirls.auth.AccountPiece =
    ClickHouseAccounts.exported(view, Service).records(after, limit)
}

/** Product codecs of the merged authority importer. Blocked mutation metadata is reversible scratch;
  * only MutationRow's actual typed result is installed and supplies bytes on readback. */
private[clickhouse] final class ClickHouseTransferAuthority(deployment: ClickHouseTransferAuthority.Deployment,
  config: EngineConfig, runBounds: Manifest.Bounds) extends ClickHouseTransferKindSeam {
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferAuthority.{given, *}
  import ClickHouseTransferRows.{check, refuse}
  import Manifest.{Kind as LogicalKind, *}
  private val prefixes = new ClickHouseTransferControlPrefixes(config.maxAnswerBytes.min(Bounds.Production.bytes),runBounds.bytes)
  val family = FamilyOrder.Authority
  val kinds = LogicalKind.values.filter(supported).toSet
  val tables = Vector.empty[StagedTable]
  val groups = Map.empty[LogicalKind, GroupLimit]

  private final case class Blocked(owner: String, request: UUID, digest: String, token: Option[UUID], length: Long, hash: String)
  private given Codec[Blocked] = Codec.forProduct6("owner", "request", "digest", "token", "length", "hash")(Blocked.apply)(b =>
    (b.owner, b.request, b.digest, b.token, b.length, b.hash))
  private def projected(r: Record) = item(r, deployment.directory, config.units, config.maxAnswerBytes)
  def stage(row: Record): NativeRow = row match {
    case r: Record.Mutation if r.result.isInstanceOf[Value.Blocked] =>
      val o = ClickHouseTransferStage.obligationsAt(deployment.identity, r).head
      val doc = summon[Codec[Blocked]].apply(Blocked(r.owner,r.request,r.digest,r.token,o.ref.length,o.ref.sha256.hex))
      NativeRow(doc,Vector(NativeIdentity(ChronicleKinds.Mutation.name,ChronicleKinds.Mutation.key(r.owner,r.request))))
    case _ => val p = projected(row); NativeRow(summon[Codec[Item]].apply(p),p.rows.map(r => NativeIdentity(r.kind,r.key)))
  }
  def restore(kind: LogicalKind, native: Json): Record = {
    if (kind == LogicalKind.Mutation && native.hcursor.downField("length").succeeded) {
      val b = native.as[Blocked].getOrElse(throw TransferFailure(Refusal.InvalidBytes,Some(kind)))
      Record.Mutation(b.owner,b.request,b.digest,Value.Blocked(ValueForm.SemanticJson,ValueRef(b.length,Digest.parse(b.hash))),b.token)
    } else logical(native.as[Item].getOrElse(throw TransferFailure(Refusal.InvalidBytes,Some(kind))),kind,deployment.directory,config.units,config.maxAnswerBytes)
  }
  private def charged(o: BlockObligation, bounds: Bounds): Unit =
    check(o.ref.length <= bounds.bytes / 3 && o.ref.length <= ponygirls.clickhouse.ReadLimits.of(config.maxAnswerBytes).answerBytes,
      Refusal.Limit,Some(o.parent.kind))
  private def expand(r: Record.Mutation, o: BlockObligation, windows: Vector[Bytes]): Record.Mutation = {
    semantic(o,windows.iterator,o.ref.length)
    val json = io.circe.parser.parse(new String(windows.flatten.toArray,UTF_8)).getOrElse(throw TransferFailure(Refusal.InvalidBytes,Some(r.kind)))
    r.copy(result = Value.SemanticJson(json))
  }
  private def offsets(o: BlockObligation) = (0L until o.ref.length by BlockBytes.toLong).toVector
  private def price(r: Record): Cost = {
    val rows = projected(r).rows
    Cost(rows.size, rows.iterator.map(Measure.of).sum, rows.iterator.map(RawFiles.maxControlLine).maxOption.getOrElse(0L),0,0,Vector.empty,0,Set.empty,0)
  }
  def cost(row: Record, source: FrozenRecord): IO[Cost] = row match {
    case r: Record.Mutation if r.result.isInstanceOf[Value.Blocked] => IO.defer {
      val o = ClickHouseTransferStage.obligationsAt(source.source.witness.snapshot,r).head; charged(o,runBounds)
      offsets(o).traverse(source.block(ValueField.Result,_)).map(ws => price(expand(r,o,ws.map(_.bytes))))
    }
    case r => IO(price(r))
  }
  def validate(stage: StageView,row: Record,position: Option[Bytes]): Option[Bytes] = None
  def coverage(stage: StageView,position: Option[Bytes]): Option[Bytes] = None
  def promote(unit: ReadView, stage: StageView, row: Record, position: Option[Bytes]): Promotion = {
    val actual = row match {
      case r: Record.Mutation if r.result.isInstanceOf[Value.Blocked] =>
        val o = ClickHouseTransferStage.obligationsAt(stage.binding,r).head; charged(o,stage.bounds)
        expand(r,o,offsets(o).map(n => stage.block(o.parent,o.field,n).bytes))
      case other => other
    }
    val put = actual match {
      case a: Record.Account => (v: WriteView) => accountImport(v,Vector(a.account),a.kind)
      case r => val rows = projected(r).rows; (v: WriteView) => rows.foreach(v.put)
    }
    Promotion(Vector.empty,(v,_) => put(v),None,Vector.empty)
  }
  private def reblock(r: Record): Record = r match {
    case m @ Record.Mutation(_,_,_,Value.SemanticJson(j),_) =>
      val b = canonicalJson(j); if (b.size <= BlockBytes) m else m.copy(result = Value.Blocked(ValueForm.SemanticJson,ValueRef(b.size,Digest.hash(b))))
    case other => other
  }
  def productBlock(unit: ReadView, at: ExportWitness.Target, o: BlockObligation, offset: Long): Bytes = o.parent.parts match {
    case Vector(Part.Text(owner),Part.Id(request)) if o.parent.kind == LogicalKind.Mutation && o.field == ValueField.Result =>
      charged(o,runBounds)
      val result = MutationRow.get(unit,owner,request).getOrElse(throw TransferFailure(Refusal.MissingLink,Some(o.parent.kind))).result
      val bytes = canonicalJson(chronicle.Wire.encode(Result.codecJson,result)); check(bytes.size == o.ref.length && Digest.hash(bytes) == o.ref.sha256,Refusal.InvalidBytes,Some(o.parent.kind))
      bytes.slice(offset.toInt,offset.toInt + BlockBytes)
    case _ => throw TransferFailure(Refusal.InvalidBytes,Some(o.parent.kind))
  }
  def checkProducts(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = {
    // No kind of the manifest carries the identities of provider sign-in, and a page of the accounts keeps the records
    // of its own kind alone: a store that holds one is refused before a page of it is read.
    if (after.isEmpty) check(prefixes.nativeCount(unit,at.head,ponygirls.auth.clickhouse.AccountKinds.Identity) == 0L,Refusal.SourceLayout)
    val (i,key) = after.fold(0 -> Option.empty[String]) { p =>
      val s = new String(p.toArray,UTF_8); val cut = s.indexOf(':'); s.take(cut).toInt -> Option.when(s.length > cut+1)(s.drop(cut+1))
    }
    if (i == reverseKinds.size) {
      // The primary pages check their complete shared-codec projections at this same head. Its id posting points
      // to that primary's digest; its owner posting binds the same record. With that injective inclusion,
      // independent native cardinalities also detect secondary-only extras (including an empty primary).
      import ponygirls.auth.clickhouse.AccountKinds as A
      for ((logical,primary,secondaries) <- Vector((LogicalKind.BrowserSession,A.Session,Vector(A.SessionId,A.SessionOwner)),
        (LogicalKind.Token,A.Token,Vector(A.TokenId,A.TokenOwner)))) {
        val n = prefixes.nativeCount(unit,at.head,primary)
        check(secondaries.forall(k => prefixes.nativeCount(unit,at.head,k) == n),Refusal.MissingLink,Some(logical))
      }; None
    } else {
      check(i >= 0 && i < reverseKinds.size,Refusal.InvalidCursor)
      val kind = reverseKinds(i); val rows = prefixes.narrowed(unit,at.head).range(kind.page()(key,bounds.records)); validateReverse(unit,kind,rows)
      if (rows.size == bounds.records) Some(utf8(s"$i:${rows.last.key}")) else Some(utf8(s"${i+1}:"))
    }
  }
  def page(view: ReadView, fixed: ExportWitness.Target, kind: LogicalKind, after: Option[Cursor], bounds: Bounds): Page = {
    after.foreach(_.check(kind, fixed.snapshot))
    val page = if (!supported(kind)) Page(Vector.empty, None)
    else if (kind == LogicalKind.Epochs) {
      check(after.isEmpty, Refusal.InvalidCursor, Some(kind))
      Page(ClickHouseTransferAuthority.epochs(view), None)
    } else if (kind.accountKind.nonEmpty) {
      val position = after.map(_.position match {
        case CursorPosition.Account(issuer, bytes) if issuer == fixed.head.target.instance => new String(bytes.toArray, UTF_8)
        case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
      })
      val piece = ClickHouseTransferAuthority.exported(prefixes.narrowed(view,fixed.head), position, bounds.records)
      val wanted = kind.accountKind.get
      val found = piece.records.filter(_.kind == wanted).map(Record.Account.apply)
      found.foreach { account =>
        check(item(account, deployment.directory, config.units, config.maxAnswerBytes).rows.forall(row =>
          view.get(row.kind, row.key).contains(row)), Refusal.MissingLink, Some(kind))
      }
      val beyond = piece.records.exists(r => AccountRecord.Kinds.indexOf(r.kind) > AccountRecord.Kinds.indexOf(wanted))
      val next = if (beyond) None else piece.next.map(p => Cursor(kind, fixed.snapshot, CursorPosition.Account(fixed.head.target.instance, utf8(p))))
      Page(found, next)
    } else {
      val found = ClickHouseTransferAuthority.ordered(view,fixed.head,prefixes,kind,after,bounds.records + 1).map { r =>
        val rows = projected(r).rows
        check(rows.forall(p => view.get(p.kind,p.key).contains(p)), Refusal.InvalidRecord,Some(kind))
        reblock(r)
      }
      var left = bounds.bytes
      val records = found.take(bounds.records).takeWhile { row =>
        val size = encode(row).size.toLong
        val fits = size <= left
        if (fits) left -= size
        fits
      }
      check(records.nonEmpty || found.isEmpty, Refusal.Limit, Some(kind))
      val next = Option.when(records.size < found.size)(Cursor(kind, fixed.snapshot, CursorPosition.Keyset(key(records.last))))
      Page(records, next)
    }
    page.check(kind, after, fixed.snapshot, bounds)
    page
  }
}
