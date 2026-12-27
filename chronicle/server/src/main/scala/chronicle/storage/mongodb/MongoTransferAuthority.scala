package chronicle.storage.mongodb

import cats.effect.IO
import cats.syntax.all.*
import chronicle.storage.transfer.ImportClosure.*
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

private[mongodb] final class MongoTransferAuthority(declared: Map[String, DeclaredUser], accountKey: Option[String]) extends MongoTransferKindSeam {
  import MongoTransferKindSeam.*
  val family = FamilyOrder.Authority
  val kinds = Kind.values.filter(MongoTransferAuthority.supported).toSet
  def collections = MongoTransferAuthority.collections
  override val groups = Map(Kind.Member -> MongoTransferAuthorityReadback.groupLimit)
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

  def stage(row: Record): NativeRow = {
    val native = row match {
      case r: Record.User => Users.document(storageUser(r)) -> Vector("login" -> r.login)
      case r: Record.Group => Sharing.groupDocument(r.id, r.owner, r.name) -> Vector.empty
      case r: Record.Member => Sharing.memberDocument(r.group, r.user) -> Vector.empty
      case r: Record.Invite =>
        requireThat(r.expires.getNano % 1000 == 0, Refusal.InvalidRecord, r.kind)
        val document = try Sharing.inviteDocument(r.id, r.group, r.target, r.expires, r.accepted)
          catch { case _: ArithmeticException => throw TransferFailure(Refusal.InvalidRecord, Some(row.kind)) }
        document -> Vector.empty
      case r: Record.Mutation if r.result.isInstanceOf[Value.Blocked] =>
        val ref = r.result.asInstanceOf[Value.Blocked].ref
        Doc("owner" -> Doc.text(r.owner), "request" -> Doc.text(r.request.toString), "digest" -> Doc.text(r.digest),
          "token" -> Doc.optional(r.token)(v => Doc.text(v.toString)), "length" -> Doc.long(ref.length),
          "sha" -> Doc.bytes(ref.sha256.bytes.toArray)) -> Vector.empty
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
    NativeRow(native._1, native._2)
  }
  // Package-local entry points used by the direct native codec/charge suite. The importer always supplies its real binding.
  private val standalone = Digest.hash(Vector.empty)
  def stageRow(row: Record): BsonDocument = new MongoTransferStage(standalone, _ => this).document(row)
  def staged(document: BsonDocument): Record = new MongoTransferStage(standalone, _ => this).restore(document)
  def restore(kind: Kind, native: BsonDocument): Record = decoded(kind, native)

  private def measured(row: Record): Cost = {
    val doc = stage(row).document
    val (docs, keys) = row match {
      case _: Record.Epochs => 2L -> 2L
      case a: Record.Account =>
        val c = account(row.kind)(MongoAccountTransferData.native(Service, a.account)).cost
        c.documents -> c.indexEntries
      case _ => 1L -> collectionsByKind(row.kind).entries.toLong
    }
    val bytes = size(doc)
    Cost(docs, keys, if (row.kind == Kind.Epochs) 2 * bytes else bytes, bytes)
  }
  private def result(r: Record.Mutation, bytes: Bytes): Record.Mutation = {
    val ref = r.result.asInstanceOf[Value.Blocked].ref
    requireThat(bytes.size == ref.length && Digest.hash(bytes) == ref.sha256, Refusal.InvalidBytes, r.kind)
    val json = io.circe.parser.parse(new String(bytes.toArray, UTF_8)).toOption.getOrElse(throw TransferFailure(Refusal.InvalidBytes, Some(r.kind)))
    requireThat(canonicalJson(json) == bytes, Refusal.InvalidBytes, r.kind)
    val full: Record.Mutation = r.copy(result = Value.SemanticJson(json))
    val native = MutationReceipts.document(r.owner, r.request, receipt(full))
    requireThat(canonicalJson(Wire.parse(Stored(MutationReceipts.collection.name, native).text("result"))) == bytes, Refusal.InvalidRecord, r.kind)
    full
  }
  // A mutation result is one codec datum; precharge the full BSON write and removal of its block bytes.
  private def mutationLength(r: Record.Mutation): Long = {
    val n = r.result.asInstanceOf[Value.Blocked].ref.length
    MongoTransferStage.limited(n <= Bounds.Production.bytes / 3, key(r)); n
  }
  def cost(row: Record, source: FrozenRecord): IO[Cost] = row match {
    case r: Record.Mutation if r.result.isInstanceOf[Value.Blocked] => IO.defer {
      val length = mutationLength(r)
      (0L until length by BlockBytes.toLong).toVector.traverse(source.block(ValueField.Result, _)).map { blocks =>
        val o = obligations(source.source.witness.snapshot,r).head
        semantic(o, blocks.iterator.map(_.bytes), length)
        val full = result(r, blocks.flatMap(_.bytes)); measured(full)
      }
    }
    case r => IO(measured(r))
  }
  private def decoded(kind: Kind, document: BsonDocument): Record = {
    if (kind.accountKind.nonEmpty) Record.Account(account(kind)(MongoAccountTransferData.rebuild(Service, kind.accountKind.get, document)))
    else {
      val held = Stored(MongoTransferStage.collection.name, document)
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
        case Kind.Member => MongoTransferAuthorityReadback.decode(document)
        case Kind.Invite => Record.Invite(id("_id"), id("group"), held.text("target"), held.instant("expires"), held.flag("accepted"))
        case Kind.Mutation if document.containsKey("length") =>
          Record.Mutation(held.text("owner"), id("request"), held.text("digest"), Value.Blocked(ValueForm.SemanticJson,
            ValueRef(held.long("length"), Digest(held.bytes("sha").toVector))), held.textOption("token").map(UUID.fromString))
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

  def validate(view: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = {
    row match {
      case r: Record.Epochs => requireThat(r.security >= 0L && r.indexing >= 0L, Refusal.InvalidRecord, r.kind)
      case _ => ()
    }
    None
  }

  def coverage(view: StageView, position: Option[Bytes]): Option[Bytes] = None

  def validateProduct(unit: ReadUnit, row: Record): Unit = {
    def user(id: String): Boolean = Users.get(unit, id).nonEmpty
    def group(id: UUID): Boolean = Sharing.group(unit, id).nonEmpty
    val closed = row match {
      case r: Record.Group => user(r.owner)
      case r: Record.Member => MongoTransferAuthorityReadback.links(unit, r); true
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

  def promote(unit: WriteUnit, view: StageView, row: Record, position: Option[Bytes]): Promotion = {
    row match {
      case r: Record.Mutation if r.result.isInstanceOf[Value.Blocked] =>
        mutationLength(r)
        val o = obligations(view.binding, row).head
        link(unit, result(r, MongoTransferBlocks.windows(o, view).flatten.toVector))
      case r => link(unit, r)
    }
    Promotion(None, Vector.empty)
  }

  def productBlock(unit: ReadUnit, at: ExportWitness.Target, o: BlockObligation, offset: Long): Bytes = o.parent.parts match {
    case Vector(Part.Text(owner), Part.Id(request)) if o.parent.kind == Kind.Mutation && o.field == ValueField.Result =>
      val native = MutationReceipts.get(unit, owner, request).getOrElse(throw TransferFailure(Refusal.MissingLink, Some(Kind.Mutation)))
      val data = canonicalJson(Wire.encode(Result.codecJson, native.result))
      requireThat(data.size == o.ref.length && Digest.hash(data) == o.ref.sha256, Refusal.InvalidBytes, Kind.Mutation)
      data.slice(offset.toInt, (offset + BlockBytes).min(data.size).toInt)
    case _ => unsupported(o.parent.kind)
  }
  def checkProducts(unit: ReadUnit, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = {
    def members(last: Option[String]): Option[Bytes] =
      MongoTransferAuthorityReadback.checkNext(unit, last).map(id => utf8("member:" + id))
    def mutations(last: Option[String]): Option[Bytes] =
      validateMutationIds(unit, last).map(id => utf8("mutation:" + id)).orElse(members(None))
    after.map(b => new String(b.toArray, UTF_8)) match {
      case None =>
        // No kind of the manifest carries the identities of provider sign-in, and a page of the accounts ends at the
        // next kind's position: a store that holds one is refused before a page of it is read.
        if (unit.in(Catalogue.Identities).first(Query.all).nonEmpty) throw TransferFailure(Refusal.SourceLayout)
        mutations(None)
      case Some(s) if s.startsWith("mutation:") => mutations(Some(s.stripPrefix("mutation:")))
      case Some(s) if s.startsWith("member:") => members(Some(s.stripPrefix("member:")))
      case _ => throw TransferFailure(Refusal.InvalidCursor)
    }
  }
  def page(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): Page = {
    val p = productPage(unit, at.head.target, at.snapshot, kind, after, bounds)
    p.records.foreach(validateProduct(unit, _)); p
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
        case Kind.Member => MongoTransferAuthorityReadback.next(unit, keyAfter, bounds)
        case Kind.Mutation => mutation(unit, keyAfter).map(decoded(kind, _)).map {
          case r: Record.Mutation =>
            val bytes = canonicalJson(r.result.asInstanceOf[Value.SemanticJson].json)
            if (bytes.size <= BlockBytes) r else r.copy(result = Value.Blocked(ValueForm.SemanticJson, ValueRef(bytes.size, Digest.hash(bytes))))
          case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
        }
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
  val stage: Collection = MongoTransferStage.collection
  private val Service = IndexingService.Chronicle
  def supported(kind: Kind): Boolean = kind.family == Family.Authority
  def unsupported(kind: Kind): Nothing = throw TransferFailure(Refusal.UnrepresentableStaging, Some(kind))
  def requireThat(ok: Boolean, refusal: Refusal, kind: Kind): Unit = if (!ok) throw TransferFailure(refusal, Some(kind))
  def size(row: BsonDocument): Long = new RawBsonDocument(row, new BsonDocumentCodec()).getByteBuffer.remaining().toLong
}
