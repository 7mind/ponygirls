package chronicle.storage.mongodb

import cats.effect.IO
import cats.syntax.all.*
import chronicle.{SearchPolicy, SessionProjection}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.ImportClosure.*
import com.mongodb.client.model.Filters
import java.nio.charset.StandardCharsets.UTF_8
import java.util.{Base64, UUID}
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoFailure, Query, ReadUnit, Stored, WriteUnit}
import ponygirls.retrieval.{AdmissionEdge, AdmissionPage, RetrievalChecks, RetrievalError, RetrievalLayout}
import ponygirls.retrieval.mongodb.{MongoRetrieval, RetrievalLimits}

/** One Search owner for metadata, publication evidence and the admission directory in both namespaces. */
private[mongodb] final class MongoTransferSearchAdmission private (bounds: Bounds, val deployment: Option[MongoTransfer.Deployment]) extends MongoTransferKindSeam {
  import MongoTransferKindSeam.*
  import MongoTransferSearchAdmission.*

  def this(bounds: Bounds) = this(bounds, None)
  def configured(config: MongoTransfer.Deployment): MongoTransferSearchAdmission = new MongoTransferSearchAdmission(bounds, Some(config))

  val family = FamilyOrder.Search
  private val admissionKinds = Set(Kind.AdmissionAccount, Kind.AdmissionMember)
  val kinds = admissionKinds ++ MongoTransferSearchHeadsRows.kinds + Kind.IndexOmission
  val collections = Vector(Accounts, Edges, Layouts) ++ MongoTransferSearchHeads.collections ++ MongoTransferSearchPieces.collections
  private val heads = new MongoTransferSearchHeads(bounds)
  private val readHeads = new MongoTransferSearchHeadsRead
  private val pieces = deployment.map(new MongoTransferSearchPieces(_, bounds))
  private val readPieces = pieces.map(new MongoTransferSearchPiecesRead(_))
  // The physical readback of both namespaces, in the order the evidence is swept.
  private val physical = new MongoTransferSearchPhysicalEvidence(
    MongoTransferSearchPhysicalEvidence.Space(MongoTransferSearchHeads.retrieval, readHeads.rootExpectation) +:
      pieces.zip(readPieces).map((p, r) => MongoTransferSearchPhysicalEvidence.Space(p.retrieval, r.rootExpectation)).toVector)
  private def evidence(kind: Kind): Boolean = MongoTransferSearchHeadsRows.kinds(kind)
  private def optionalPieces(row: Record): Boolean = row.kind == Kind.IndexOmission || MongoTransferSearchPiecesRows.owns(row)
  private def publication(row: Record): MongoTransferSearchPieces = pieces.getOrElse(throw failure(row, Refusal.UnrepresentableStaging))
  // One fixed _id and an int32, including BSON framing. The adapter declares the document and its primary key.
  override val firstCopy = Some(FirstCopy(1, 1, 64, MongoRetrieval.initialize(_: WriteUnit)))
  /** One census of a namespace's keys is held in memory at readback, ordered by the manifest. */
  private val census = GroupLimit(1, bounds.records, bounds.bytes / 3)
  override val groups = admissionKinds.map(_ -> census).toMap

  def stage(row: Record): NativeRow = row match {
    case o: Record.IndexOmission => NativeRow(MongoTransferSearchOmissions.stage(o), Vector.empty)
    case r if MongoTransferSearchPiecesRows.owns(r) => NativeRow(MongoTransferSearchPiecesRows.stage(r), Vector.empty)
    case r if evidence(r.kind) => NativeRow(MongoTransferSearchHeadsRows.stage(r), Vector.empty)
    case r => stageFact(r)
  }
  private def stageFact(row: Record): NativeRow = checked(row) {
    admissible(row)
    NativeRow(row match {
      case r: Record.AdmissionAccount => Doc("namespace" -> Doc.text(r.namespace), "account" -> Doc.text(r.account))
      case r: Record.AdmissionMember => Doc("namespace" -> Doc.text(r.namespace), "account" -> Doc.text(r.account), "group" -> Doc.text(r.group))
      case _ => throw failure(row, Refusal.UnrepresentableStaging)
    }, Vector.empty)
  }
  def restore(kind: Kind, native: BsonDocument): Record = if (kind == Kind.IndexOmission) MongoTransferSearchOmissions.restore(native)
  else if (evidence(kind)) {
    if (native.containsKey(MongoTransferSearchPiecesRows.Namespace)) MongoTransferSearchPiecesRows.restore(kind, native)
    else MongoTransferSearchHeadsRows.restore(kind, native)
  } else {
    val held = Stored(MongoTransferStage.collection.name, native)
    val row = kind match {
      case Kind.AdmissionAccount => Record.AdmissionAccount(held.text("namespace"), held.text("account"))
      case Kind.AdmissionMember => Record.AdmissionMember(held.text("namespace"), held.text("account"), held.text("group"))
      case _ => throw TransferFailure(Refusal.UnrepresentableStaging, Some(kind))
    }
    checked(row)(admissible(row))
    row
  }

  def cost(row: Record, source: FrozenRecord): IO[Cost] = if (optionalPieces(row)) IO.defer(publication(row).cost(row, source))
  else if (evidence(row.kind)) heads.cost(row, source)
  else IO(checked(row) {
    admissible(row)
    val (collection, document) = native(row)
    val bytes = MongoTransferAuthority.size(document)
    // The coverage sweep keeps the position of the directory parent that owns this fact.
    val parent = row match {
      case r: Record.AdmissionMember => cursor(Shape, key(Record.Member(UUID.fromString(r.group), r.account))).size
      case _ => 0
    }
    Cost(1L, collection.entries.toLong, bytes, bytes, continuationBytes = parent)
  })

  def validate(view: StageView, row: Record, position: Option[Bytes]): Option[Bytes] =
    if (optionalPieces(row)) publication(row).validate(view, row, position)
    else if (evidence(row.kind)) heads.validate(view, row, position) else validateFact(view, row, position)

  private def validateFact(view: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = checked(row) {
    need(position.isEmpty, Refusal.InvalidCursor, row)
    admissible(row)
    row match {
      case r: Record.AdmissionAccount =>
        need(view.get(Link.Exact(userKey(r.account))).exists { case u: Record.User => u.enabled; case _ => false }, Refusal.MissingLink, row)
      case r: Record.AdmissionMember => need(view.get(Link.Exact(memberKey(r))).nonEmpty, Refusal.MissingLink, row)
      case _ => throw failure(row, Refusal.UnrepresentableStaging)
    }
    None
  }

  /** Reverse obligations: every enabled user has an account fact and every directory membership an edge, in each
    * namespace. Users, then members, a few parents at a time with the last one as the position. */
  def coverage(view: StageView, position: Option[Bytes]): Option[Bytes] = {
    val at = position.map { bytes =>
      val c = decodeCursor(new String(bytes.toArray, UTF_8))
      c.check(c.kind, view.binding)
      c.position match {
        case CursorPosition.Keyset(last) if Set(Kind.Source, Kind.User, Kind.Member)(last.kind) => last
        case _ => throw TransferFailure(Refusal.InvalidCursor, Some(c.kind))
      }
    }
    def present(expected: Vector[Record]): Unit = expected.foreach { fact =>
      if (view.get(Link.Exact(key(fact))).isEmpty) throw failure(fact, Refusal.MissingLink)
    }
    def members(after: Option[Key], left: Int): Option[Bytes] =
      if (left == 0) after.map(cursor(view.binding, _))
      else view.next(Kind.Member, Vector.empty, after) match {
        case Some(m: Record.Member) =>
          present(Namespaces.map(Record.AdmissionMember(_, m.user, m.group.toString)))
          members(Some(key(m)), left - 1)
        case Some(other) => throw failure(other, Refusal.InvalidRecord)
        case None => None
      }
    def users(after: Option[Key], left: Int): Option[Bytes] =
      if (left == 0) after.map(cursor(view.binding, _))
      else view.next(Kind.User, Vector.empty, after) match {
        case Some(u: Record.User) =>
          if (u.enabled) present(Namespaces.map(Record.AdmissionAccount(_, u.id)))
          users(Some(key(u)), left - 1)
        case Some(other) => throw failure(other, Refusal.InvalidRecord)
        case None => members(None, left)
      }
    at match {
      case Some(last) if last.kind == Kind.Member => members(Some(last), CoverageParents)
      case Some(last) if last.kind == Kind.User => users(Some(last), CoverageParents)
      case other => heads.coverage(view, other).map { next =>
        val c = decodeCursor(new String(next.toArray, UTF_8))
        c.position match {
          case CursorPosition.Keyset(k) => view.get(Link.Exact(k)) match {
            case Some(s: Record.Source) => pieces.foreach(_.requireExpected(view, s))
            case _ => throw TransferFailure(Refusal.MissingLink, Some(Kind.Source), Some(rangeOf(k)))
          }
          case _ => throw TransferFailure(Refusal.InvalidCursor, Some(Kind.Source))
        }
        next
      }.orElse(users(None, CoverageParents))
    }
  }

  def promote(unit: WriteUnit, view: StageView, row: Record, position: Option[Bytes]): Promotion =
    if (optionalPieces(row)) publication(row).promote(unit, view, row, position)
    else if (evidence(row.kind)) heads.promote(unit, row, position) else promoteFact(unit, row, position)

  private def promoteFact(unit: WriteUnit, row: Record, position: Option[Bytes]): Promotion = checked(row) {
    need(position.isEmpty, Refusal.InvalidCursor, row)
    admissible(row)
    row match {
      case r: Record.AdmissionAccount => retrieval(r.namespace).on(unit).setAdmissionEnabled(r.account, true)
      case r: Record.AdmissionMember => retrieval(r.namespace).on(unit).setAdmissionMembership(r.account, r.group, true)
      case _ => throw failure(row, Refusal.UnrepresentableStaging)
    }
    Promotion(None, Vector.empty)
  }

  private def inPieces(after: Option[Cursor]): Boolean = after.exists(_.position match {
    case CursorPosition.Keyset(k) => k.parts.headOption.contains(Part.Text(SessionProjection.piecesNamespace))
    case _ => false
  })
  override def preparePage(at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds)(
    held: (ReadUnit => Boolean) => IO[Boolean]): IO[Unit] = {
    def next(cursor: Option[Cursor]): IO[Unit] = readPieces.fold(IO.unit)(_.prepare(at, kind, cursor)(held))
    if (kind == Kind.IndexOmission || evidence(kind) && inPieces(after)) next(after)
    else if (evidence(kind)) {
      val prepareHead = if (kind == Kind.IndexExpectation) readHeads.prepare(at, after)(held) else IO.unit
      prepareHead *> readPieces.fold(IO.unit)(_ => held(u => readHeads.page(u, at, kind, after, bounds).records.isEmpty)
        .flatMap(empty => if (empty) next(None) else IO.unit))
    } else IO.unit
  }

  def page(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], limits: Bounds): Page = {
    def next(cursor: Option[Cursor]): Page = readPieces.fold(Page(Vector.empty, None))(_.page(unit, at, kind, cursor, limits))
    if (kind == Kind.IndexOmission || evidence(kind) && inPieces(after)) next(after)
    else if (evidence(kind)) {
      val h = readHeads.page(unit, at, kind, after, limits)
      if (h.records.nonEmpty) h else next(None)
    } else factsPage(unit, at, kind, after, limits)
  }

  /** The facts the adapter reports, in the manifest's order (the adapter's own order is that of its encoded keys). */
  private def factsPage(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], limits: Bounds): Page = {
    val last = after.map(_.position match {
      case CursorPosition.Keyset(k) if k.kind == kind => k
      case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
    })
    val rest = enumerate(unit, kind).dropWhile(r => last.exists(k => keyOrder.lteq(key(r), k)))
    var bytes = 0L
    val taken = rest.takeWhile { r =>
      val framed = encode(r).size.toLong
      val fits = bytes == 0L || bytes + framed <= limits.bytes
      bytes += framed
      fits
    }.take(limits.records)
    taken.foreach(validateProduct(unit, _))
    Page(taken, Option.when(rest.size > taken.size)(Cursor(kind, at.snapshot, CursorPosition.Keyset(key(taken.last)))))
  }
  def productBlock(unit: ReadUnit, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes =
    throw TransferFailure(Refusal.UnrepresentableStaging, Some(obligation.parent.kind))

  /** The native directory in the other direction: each enabled user has its account fact and each membership its
    * edge in both namespaces. The facts themselves are checked against the directory by `page`. */
  def checkProducts(unit: ReadUnit, at: ExportWitness.Target, after: Option[Bytes], limits: Bounds): Option[Bytes] = {
    def batch(collection: Collection, fields: Seq[String], last: Option[String]): Vector[BsonDocument] = collection.in(unit).all(
      Query(last.fold(Filters.empty())(id => Filters.gt("_id", id))).sorted(StoredKeys.ascending).projected(ContentRows.only(fields*)).limited(limits.records))
    def members(last: Option[String]): Option[Bytes] = {
      val rows = batch(Sharing.members, Seq("_id", "group", "user"), last)
      lazy val edges = enumerate(unit, Kind.AdmissionMember).iterator.map(key).toSet
      rows.foreach { doc =>
        val m = MongoTransferAuthorityReadback.decode(doc)
        Namespaces.foreach { ns =>
          val expected = Record.AdmissionMember(ns, m.user, m.group.toString)
          if (!edges(key(expected))) throw failure(expected, Refusal.MissingLink)
        }
      }
      rows.lastOption.map(doc => utf8(MemberPosition + Stored(Sharing.members.name, doc).id)).orElse(sweep(None))
    }
    // The physical readback follows the directory: lives, ranges and addresses of what the namespaces hold.
    def sweep(token: Option[String]): Option[Bytes] = physical.step(unit, at, token, limits).map(next => utf8(PhysicalPosition + next))
    def users(last: Option[String]): Option[Bytes] = {
      val rows = batch(Users.collection, Seq("_id", "enabled"), last)
      if (rows.isEmpty) members(None)
      else {
        lazy val accounts = enumerate(unit, Kind.AdmissionAccount).iterator.map(key).toSet
        rows.map(Stored(Users.collection.name, _)).filter(_.flag("enabled")).foreach { user =>
          Namespaces.foreach { ns =>
            val expected = Record.AdmissionAccount(ns, user.id)
            if (!accounts(key(expected))) throw failure(expected, Refusal.MissingLink)
          }
        }
        Some(utf8(UserPosition + Stored(Users.collection.name, rows.last).id))
      }
    }
    try {
      after.map(b => new String(b.toArray, UTF_8)) match {
        case None => users(None)
        case Some(s) if s.startsWith(UserPosition) => users(Some(s.stripPrefix(UserPosition)))
        case Some(s) if s.startsWith(MemberPosition) => members(Some(s.stripPrefix(MemberPosition)))
        case Some(s) if s.startsWith(PhysicalPosition) => sweep(Some(s.stripPrefix(PhysicalPosition)))
        case _ => throw TransferFailure(Refusal.InvalidCursor)
      }
    } catch { case e if locate(None).isDefinedAt(e) => throw locate(None)(e) }
  }

  /** Every fact of one kind in both namespaces, ordered by the manifest: the one bounded census of a namespace. */
  private def enumerate(unit: ReadUnit, kind: Kind): Vector[Record] = try {
    Namespaces.flatMap { ns =>
      val reads = retrieval(ns).reads(unit)
      def refuse(): Nothing = throw TransferFailure(Refusal.Limit, Some(kind), Some(rangeOf(Key(kind, Vector(Part.Text(ns))))))
      def walk[A](size: A => Long)(read: Option[A] => AdmissionPage[A]): Vector[A] = {
        def loop(after: Option[A], found: Vector[A], held: Long): Vector[A] = {
          val page = read(after)
          val all = found ++ page.rows
          val bytes = held + page.rows.iterator.map(size).sum
          if (all.size > census.rows || bytes > census.bytes) refuse()
          page.next.fold(all)(next => loop(Some(next), all, bytes))
        }
        loop(None, Vector.empty, 0L)
      }
      val limit = (census.rows + 1).min(AdmissionPage.MaxLimit)
      kind match {
        case Kind.AdmissionAccount =>
          walk[String](a => utf8(a).size.toLong)(reads.admissionAccounts(_, limit)).map(Record.AdmissionAccount(ns, _))
        case Kind.AdmissionMember =>
          walk[AdmissionEdge](e => utf8(e.account).size.toLong + utf8(e.group).size)(reads.admissionMemberships(_, limit))
            .map(e => Record.AdmissionMember(ns, e.account, e.group))
        case _ => throw TransferFailure(Refusal.UnrepresentableStaging, Some(kind))
      }
    }.tapEach(row => checked(row)(admissible(row))).sortBy(key)(using keyOrder)
  } catch { case e if locate(None).isDefinedAt(e) => throw locate(None)(e) }

  private def validateProduct(unit: ReadUnit, row: Record): Unit = checked(row) {
    val closed = row match {
      case r: Record.AdmissionAccount => Users.get(unit, r.account).exists(_.enabled)
      case r: Record.AdmissionMember =>
        val group = UUID.fromString(r.group)
        Sharing.group(unit, group).nonEmpty && Sharing.isMember(unit, group, r.account)
      case _ => false
    }
    need(closed, Refusal.MissingLink, row)
  }
}

private[mongodb] object MongoTransferSearchAdmission {
  private val Layouts = Collection(MongoRetrieval.Layouts, MongoRetrieval.Collections.toMap.apply(MongoRetrieval.Layouts).toVector)
  private val Accounts = Collection(MongoRetrieval.AdmissionAccounts, MongoRetrieval.Collections.toMap.apply(MongoRetrieval.AdmissionAccounts).toVector)
  private val Edges = Collection(MongoRetrieval.AdmissionEdges, MongoRetrieval.Collections.toMap.apply(MongoRetrieval.AdmissionEdges).toVector)
  private val Namespaces = Vector(SessionProjection.headsNamespace, SessionProjection.piecesNamespace).sorted(using textOrder)
  /** Directory parents swept in one bounded step, with at most two staged fact probes for each. */
  private val CoverageParents = 16
  private val Shape = Digest.hash(Vector.empty)
  private val UserPosition = "user:"
  private val MemberPosition = "member:"
  private val PhysicalPosition = "physical:"
  private def retrieval(namespace: String): MongoRetrieval =
    new MongoRetrieval(namespace, None, SearchPolicy.candidatesPerLeg, None, RetrievalLimits.production, RetrievalLayout.Manifest)

  private def failure(row: Record, code: Refusal): TransferFailure = TransferFailure(code, Some(row.kind), Some(rangeOf(key(row))))
  private def need(ok: Boolean, code: Refusal, row: Record): Unit = if (!ok) throw failure(row, code)
  private def locate(row: Option[Record]): PartialFunction[Throwable, Throwable] = {
    case e: TransferFailure if e.range.isEmpty && row.nonEmpty => failure(row.get, e.code)
    case e: MongoFailure if e.kind == MongoFailure.Kind.StoredRow => row.fold(TransferFailure(Refusal.InvalidRecord))(failure(_, Refusal.InvalidRecord))
    case _: RetrievalError | _: IllegalArgumentException => row.fold(TransferFailure(Refusal.InvalidRecord))(failure(_, Refusal.InvalidRecord))
  }
  private def checked[A](row: Record)(work: => A): A = try work catch { case e if locate(Some(row)).isDefinedAt(e) => throw locate(Some(row))(e) }
  private def cursor(binding: Digest, last: Key): Bytes = utf8(encodeCursor(Cursor(last.kind, binding, CursorPosition.Keyset(last))))
  private def userKey(id: String): Key = key(Record.User(id, id, true, ""))
  private def memberKey(row: Record.AdmissionMember): Key = key(Record.Member(UUID.fromString(row.group), row.account))

  /** What the adapter accepts and what the directory can hold: a namespace of Chronicle's two, a key the shared
    * adapter admits (non-empty, within its bound, encodable) and a canonical group UUID. */
  private def admissible(row: Record): Unit = {
    def key(value: String): Boolean = value.nonEmpty && RetrievalChecks.idWithinBound(value) && UTF_8.newEncoder().canEncode(value)
    row match {
      case r: Record.AdmissionAccount => need(Namespaces.contains(r.namespace) && key(r.account), Refusal.InvalidRecord, row)
      case r: Record.AdmissionMember =>
        need(Namespaces.contains(r.namespace) && key(r.account) && key(r.group), Refusal.InvalidRecord, row)
        need(UUID.fromString(r.group).toString == r.group, Refusal.InvalidRecord, row)
      case _ => throw failure(row, Refusal.UnrepresentableStaging)
    }
  }

  /** The adapter's two documents, for their size and index entries only; the adapter writes them. */
  private def native(row: Record): (Collection, BsonDocument) = {
    def b64(text: String): String = Base64.getUrlEncoder.withoutPadding.encodeToString(text.getBytes(UTF_8))
    row match {
      case r: Record.AdmissionAccount => Accounts -> Doc("_id" -> Doc.text(s"${b64(r.namespace)}/${b64(r.account)}"))
      case r: Record.AdmissionMember =>
        val owner = s"${b64(r.namespace)}/${b64(r.account)}"
        Edges -> Doc("_id" -> Doc.text(s"$owner/${b64(r.group)}"), "account" -> Doc.text(owner), "group" -> Doc.text(b64(r.group)))
      case _ => throw failure(row, Refusal.UnrepresentableStaging)
    }
  }
}
