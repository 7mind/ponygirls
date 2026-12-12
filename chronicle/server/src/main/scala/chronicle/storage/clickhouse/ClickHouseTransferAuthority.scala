package chronicle.storage.clickhouse

import chronicle.{ArchiveDeclaration, DeclaredUsers, Wire}
import chronicle.api.Result
import chronicle.storage.transfer.{Manifest, Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Digest, Part, Record, Value}
import io.circe.{Codec, Json}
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
        check(directory.contains(r.id), Refusal.Deployment, Some(r.kind))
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
  def ordered(view: ReadView, kind: Logical, after: Option[Manifest.Cursor], limit: Int): Vector[Record] = {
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
    val query = SnapshotQuery(s"SELECT key, $select FROM authority$condition ORDER BY $tuple LIMIT $limit",
      List(SnapshotTable("authority", native.name, "")), args.toList)
    val keys = view.select(query)(_.text("key"))
    keys.grouped(ReadLimits.MaxKeys).flatMap { page =>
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

  val reverseKinds: Vector[Kind] = Vector(Login, MemberOf, InviteByGroup, InviteByUser)
  def validateReverse(view: ReadView, kind: Kind, rows: Vector[Row]): Unit = rows.foreach { row =>
    if (kind == Login) {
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
