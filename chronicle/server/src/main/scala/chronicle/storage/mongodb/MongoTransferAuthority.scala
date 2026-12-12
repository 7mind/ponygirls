package chronicle.storage.mongodb

import chronicle.{DeclaredUser, DomainError, Wire}
import chronicle.api.Result
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import com.mongodb.client.model.Filters
import java.nio.charset.StandardCharsets.UTF_8
import java.util.{HexFormat, UUID}
import org.bson.{BsonDocument, RawBsonDocument}
import org.bson.codecs.BsonDocumentCodec
import ponygirls.auth.{AccountImportRefusal, AccountImportRefused, AccountRecord, IndexingService}
import ponygirls.auth.mongodb.{MongoAccounts, MongoAccountReadBack, MongoAccountTransferData}
import ponygirls.mongodb.{Doc, Index, MongoStore, Query, ReadUnit, Stored, WriteUnit}

private[mongodb] final class MongoTransferAuthority(declared: Map[String, DeclaredUser], accountKey: Option[String]) {
  import MongoTransferAuthority.*

  private def administrator(id: String): Boolean = declared.get(id).exists(_.admin)
  private def storageUser(row: Record.User): StoredUser = {
    declared.get(row.id).foreach { user =>
      requireThat(row.login == user.login && row.enabled == user.enabled && row.credentialIdentity == user.credential,
        Refusal.Deployment, row.kind)
    }
    // Imperative administration belongs to its opaque account row; it is not a declared admin in ch_users.
    StoredUser(row.id, row.login, row.enabled, administrator(row.id), row.credentialIdentity)
  }
  private def receipt(row: Record.Mutation): StoredMutationReceipt = row.result match {
    case Value.SemanticJson(json) =>
      val result = try Wire.decode(Result.codecJson, json)
        catch { case _: DomainError => throw TransferFailure(Refusal.InvalidRecord, Some(row.kind)) }
      result match {
        case Result.Token(token) => requireThat(token.secret.isEmpty, Refusal.InvalidRecord, row.kind)
        case _ => ()
      }
      StoredMutationReceipt(row.digest, result, row.token)
    case _ => throw TransferFailure(Refusal.UnrepresentableStaging, Some(row.kind))
  }

  private def account[A](kind: Kind)(work: => A): A = try work catch {
    case AccountImportRefused(AccountImportRefusal.Duplicate) => throw TransferFailure(Refusal.Duplicate, Some(kind))
    case _: AccountImportRefused => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
  }

  def stageRow(row: Record): BsonDocument = {
    val position = stagingKey(key(row))
    val native = row match {
      case r: Record.User => Users.document(storageUser(r)) -> Vector("login" -> r.login)
      case r: Record.Group => Sharing.groupDocument(r.id, r.owner, r.name) -> Vector.empty
      case r: Record.Member => Sharing.memberDocument(r.group, r.user) -> Vector.empty
      case r: Record.Invite =>
        requireThat(r.expires.getNano % 1000 == 0, Refusal.InvalidRecord, r.kind)
        val document = try Sharing.inviteDocument(r.id, r.group, r.target, r.expires, r.accepted)
          catch { case _: ArithmeticException => throw TransferFailure(Refusal.InvalidRecord, Some(row.kind)) }
        document -> Vector.empty
      case r: Record.Mutation => MutationReceipts.document(r.owner, r.request, receipt(r)) -> Vector.empty
      case r: Record.Epochs =>
        requireThat(r.security >= 0L && r.indexing >= 0L, Refusal.InvalidRecord, row.kind)
        Doc("security" -> Doc.long(r.security), "indexing" -> Doc.long(r.indexing)) -> Vector.empty
      case r: Record.Account =>
        val n = account(row.kind)(MongoAccountTransferData.native(Service, r.account))
        if (row.kind == Kind.ImperativeUser) {
          val key = Stored(n.collection, n.document).nested("totp").text("keyId")
          requireThat(accountKey.contains(key), Refusal.AccountKey, row.kind)
        }
        requireThat(n.cost.bsonBytes <= MongoStore.DocumentBytes, Refusal.Limit, row.kind)
        n.document -> n.identities
      case _ => unsupported(row.kind)
    }
    val unique = position +: native._2.map((field, value) => s"${row.kind.id}:$field:$value")
    val document = Doc("_id" -> Doc.text(position), "kind" -> Doc.int(row.kind.id), "row" -> native._1, "unique" -> Doc.texts(unique),
      "frame" -> Doc.bytes(Digest.hash(encode(row)).bytes.toArray))
    requireThat(size(document) <= Bounds.Production.bytes, Refusal.Limit, row.kind)
    // Do not admit a representation which changed a time, a credential or the semantic wire result.
    requireThat(encode(staged(document)) == encode(row), Refusal.InvalidRecord, row.kind)
    document
  }

  def preflight(row: Record, limits: ponygirls.mongodb.MongoLimits): (Long, Long) = {
    val staged = stageRow(row)
    val stageKeys = 1L + staged.getArray("unique").size()
    val (documents, keys) = row match {
      case _: Record.Epochs => 2L -> 2L
      case a: Record.Account =>
        val cost = account(row.kind)(MongoAccountTransferData.native(Service, a.account)).cost
        cost.documents -> cost.indexEntries
      case _ => 1L -> collectionsByKind(row.kind).entries.toLong
    }
    // One staged row must fit on both copy and link: control, journal and runtime fence each have only `_id`.
    val required = (documents + 4L, keys + stageKeys + 3L)
    requireThat(required._1 <= limits.unitDocuments && required._2 <= limits.unitIndexEntries, Refusal.Limit, row.kind)
    required
  }

  def staged(document: BsonDocument): Record = {
    val row = Stored(stage.name, document)
    val kind = Kind.values.find(_.id == row.int("kind")).getOrElse(throw TransferFailure(Refusal.InvalidRecord))
    val record = decoded(kind, row.nested("row").document)
    requireThat(stagingKey(key(record)) == row.id && Digest.hash(encode(record)).bytes == row.bytes("frame").toVector, Refusal.ManifestMismatch, kind)
    record
  }

  private def decoded(kind: Kind, document: BsonDocument): Record = {
    if (kind.accountKind.nonEmpty) Record.Account(account(kind)(MongoAccountTransferData.rebuild(Service, kind.accountKind.get, document)))
    else {
      val held = Stored(stage.name, document)
      def id(field: String): UUID = {
        val raw = held.text(field)
        val parsed = UUID.fromString(raw)
        requireThat(parsed.toString == raw, Refusal.InvalidRecord, kind)
        parsed
      }
      kind match {
        case Kind.User =>
          val u = Users.user(document)
          requireThat(u.admin == administrator(u.id), Refusal.Deployment, kind)
          Record.User(u.id, u.login, u.enabled, u.credential)
        case Kind.Group => Record.Group(id("_id"), held.text("owner"), held.text("name"))
        case Kind.Member =>
          val group = id("group"); val user = held.text("user")
          requireThat(held.id == Sharing.memberKey(group, user), Refusal.InvalidRecord, kind)
          Record.Member(group, user)
        case Kind.Invite => Record.Invite(id("_id"), id("group"), held.text("target"), held.instant("expires"), held.flag("accepted"))
        case Kind.Mutation =>
          val owner = held.text("owner")
          val request = UUID.fromString(held.id.takeRight(36))
          requireThat(held.id == MutationReceipts.key(owner, request), Refusal.InvalidRecord, kind)
          Record.Mutation(owner, request, held.text("digest"), Value.SemanticJson(Wire.parse(held.text("result"))), held.textOption("token").map(UUID.fromString))
        case Kind.Epochs => Record.Epochs(held.long("security"), held.long("indexing"))
        case _ => unsupported(kind)
      }
    }
  }

  def validate(unit: ReadUnit, row: Record): Unit = {
    links(row).foreach {
      case Link.Exact(link) => requireThat(stage.in(unit).first(Query.id(stagingKey(link)).projected(ContentRows.only("_id"))).nonEmpty,
        Refusal.MissingLink, row.kind)
      case _ => unsupported(row.kind)
    }
    row match {
      case r: Record.User if r.enabled => unsupported(Kind.AdmissionAccount)
      case _: Record.Member => unsupported(Kind.AdmissionMember)
      case r: Record.Epochs => requireThat(r.security >= 0L && r.indexing >= 0L, Refusal.InvalidRecord, r.kind)
      case _ => ()
    }
  }

  def validateProduct(unit: ReadUnit, row: Record): Unit = {
    def user(id: String): Boolean = Users.get(unit, id).nonEmpty
    def group(id: UUID): Boolean = Sharing.group(unit, id).nonEmpty
    val closed = row match {
      case r: Record.User => !r.enabled
      case r: Record.Group => user(r.owner)
      case _: Record.Member => false
      case r: Record.Invite => group(r.group) && user(r.target)
      case r: Record.Mutation => user(r.owner)
      case _ => true
    }
    requireThat(closed, Refusal.MissingLink, row.kind)
  }

  def link(unit: WriteUnit, row: Record): Unit = row match {
    case r: Record.User => Users.insert(unit, storageUser(r))
    case r: Record.Group => Sharing.create(unit, r.id, r.owner, r.name)
    case r: Record.Member => Sharing.add(unit, r.group, r.user)
    case r: Record.Invite => Sharing.invites.in(unit).insert(Sharing.inviteDocument(r.id, r.group, r.target, r.expires, r.accepted))
    case r: Record.Mutation => MutationReceipts.insert(unit, r.owner, r.request, receipt(r))
    case r: Record.Epochs => Epochs.importExact(unit, r.security, r.indexing)
    case r: Record.Account => account(row.kind)(MongoAccounts.imported(unit, Vector(r.account)))
    case _ => unsupported(row.kind)
  }

  def productPage(unit: ReadUnit, target: TargetId, snapshot: Digest, kind: Kind, after: Option[Cursor], bounds: Bounds): Page = {
    after.foreach(_.check(kind, snapshot))
    if (!supported(kind)) return Page(Vector.empty, None)
    if (kind.accountKind.nonEmpty) {
      val number = AccountRecord.Kinds.indexOf(kind.accountKind.get).toString
      val position = after.map(c => new String(c.accountPosition(target.instance).toArray, UTF_8)).getOrElse(number)
      requireThat(position == number || position.startsWith(number + ":"), Refusal.InvalidCursor, kind)
      val piece = MongoAccountReadBack.on(unit, Service).records(Some(position), 1)
      val rows = piece.records.map { row =>
        val native = account(kind)(MongoAccountTransferData.native(Service, row))
        requireThat(native.cost.bsonBytes <= bounds.bytes, Refusal.Limit, kind)
        Record.Account(row)
      }
      val next = piece.next.filter(_.startsWith(number + ":")).map(s => Cursor(kind, snapshot, CursorPosition.Account(target.instance, utf8(s))))
      val page = Page(rows, next)
      page.check(kind, after, snapshot, bounds)
      page
    } else {
      val keyAfter = after.map(_.position match {
        case CursorPosition.Keyset(last) => last.parts
        case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
      })
      def simple(collection: Collection): Option[Record] = {
        val filter = keyAfter.fold(Filters.empty()) { parts =>
          val id = parts.head match {
            case Part.Text(t) => t
            case Part.Id(id) => id.toString
            case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
          }
          Filters.gt("_id", id)
        }
        collection.in(unit).first(Query(filter).sorted(StoredKeys.ascending)).map(decoded(kind, _))
      }
      val record = kind match {
        case Kind.User => simple(Users.collection)
        case Kind.Group => simple(Sharing.groups)
        case Kind.Invite => simple(Sharing.invites)
        case Kind.Member =>
          // No successful G7a manifest has a membership without the two deferred admission projections.
          if (Sharing.members.in(unit).first(Query.all).nonEmpty) unsupported(Kind.AdmissionMember)
          None
        case Kind.Mutation => mutation(unit, keyAfter).map(decoded(kind, _))
        case Kind.Epochs => Option.when(after.isEmpty)(Record.Epochs(Epochs.security(unit), Epochs.indexing(unit)))
        case _ => unsupported(kind)
      }
      val page = Page(record.toVector, record.map(r => Cursor(kind, snapshot, CursorPosition.Keyset(key(r)))))
      page.check(kind, after, snapshot, bounds)
      page
    }
  }

  // Inspect the native id order too: an extra malformed id cannot hide outside the valid owner's key range.
  def validateMutationIds(unit: ReadUnit, after: Option[String]): Option[String] = {
    val query = Query(after.fold(Filters.empty())(id => Filters.gt("_id", id))).sorted(StoredKeys.ascending)
    MutationReceipts.collection.in(unit).first(query).map { doc =>
      validateProduct(unit, decoded(Kind.Mutation, doc))
      Stored(MutationReceipts.collection.name, doc).id
    }
  }

  private def mutation(unit: ReadUnit, after: Option[Vector[Part]]): Option[BsonDocument] = {
    val rows = MutationReceipts.collection.in(unit)
    val previous = after.map {
      case Vector(Part.Text(owner), Part.Id(request)) => owner -> request
      case _ => throw TransferFailure(Refusal.InvalidCursor, Some(Kind.Mutation))
    }
    val inOwner = previous.flatMap { (owner, request) =>
      rows.first(Query(Filters.and(Keys.under(Keys.text(owner)), Filters.gt("_id", MutationReceipts.key(owner, request)))).sorted(StoredKeys.ascending))
    }
    inOwner.orElse {
      val filter = previous.fold(Filters.empty())((owner, _) => Filters.gt("owner", owner))
      rows.first(Query(filter).sorted(Doc("owner" -> Doc.int(1))).projected(ContentRows.only("owner"))).flatMap { doc =>
        val owner = Stored(MutationReceipts.collection.name, doc).text("owner")
        rows.first(Query(Keys.under(Keys.text(owner))).sorted(StoredKeys.ascending))
      }
    }
  }
}

private[mongodb] object MongoTransferAuthority {
  private val collectionsByKind = Map(Kind.User -> Users.collection, Kind.Group -> Sharing.groups, Kind.Member -> Sharing.members,
    Kind.Invite -> Sharing.invites, Kind.Mutation -> MutationReceipts.collection, Kind.Epochs -> Epochs.collection)
  val collections: Vector[Collection] = collectionsByKind.toVector.sortBy(_._1.id).map(_._2)
  val stage: Collection = Collection("ch_transfer_stage", Vector(Index("unique", Doc("unique" -> Doc.int(1)), unique = true)))
  private val Service = IndexingService.Chronicle
  def supported(kind: Kind): Boolean = kind.family == Family.Authority
  def unsupported(kind: Kind): Nothing = throw TransferFailure(Refusal.UnrepresentableStaging, Some(kind))
  def requireThat(ok: Boolean, refusal: Refusal, kind: Kind): Unit = if (!ok) throw TransferFailure(refusal, Some(kind))
  def size(row: BsonDocument): Long = new RawBsonDocument(row, new BsonDocumentCodec()).getByteBuffer.remaining().toLong
  private val hex = HexFormat.of()
  def stagingKey(key: Key): String = (Keys.number(key.kind.id).toString +: key.parts.map {
    case Part.Text(s) => hex.formatHex(utf8(s).toArray)
    case Part.Id(id) => id.toString
    case Part.Hash(digest) => digest.hex
    case _ => unsupported(key.kind)
  }).mkString("/")
}
