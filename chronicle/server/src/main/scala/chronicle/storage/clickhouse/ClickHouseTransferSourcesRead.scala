package chronicle.storage.clickhouse

import chronicle.{ArchiveProjection, Wire}
import chronicle.api.IngestReceipt
import chronicle.storage.transfer.{Backend, ExportWitness, NativeHead, Refusal, TargetId, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import scala.collection.immutable.SortedMap
import scala.collection.mutable
import chronicle.storage.files.RootBinding
import ponygirls.clickhouse.{ClickHouseFailure, Columns, Parameter, ReadView, Row, RuntimeInventory, SnapshotQuery, SnapshotTable}

/** Source products over the import control's raw `engine.read` view, not the serving adapter's LiveSources
  * projection (which hides producer remnants). No reader holds a runtime unit or uses an import journal. */
private[clickhouse] object ClickHouseTransferSourcesRead {
  import ClickHouseTransferArchiveValues.*
  import ClickHouseTransferSources.*
  import ChronicleKinds.{Source as Mapping, *}
  import chronicle.storage.transfer.Manifest.Kind as Logical

  private val family = Key(Logical.Source, Vector.empty)
  private val ReadLimitCodes = Set(158, 241, 307)
  private[clickhouse] final case class Physical(rows: Long, bytes: Long) {
    require(rows > 0 && bytes > 0)
  }
  // Server execution settings, not admission counters. A whole-kind sample of 48 mappings in three committed
  // versions each reported 167 physical rows / 19,709 bytes; one short of the summary still returned the mappings.
  // The summary includes work beyond the returned keys but does not identify the execution guard's exact edge.
  private val WholeKind = Physical(65536, 16L * 1024 * 1024)
  private val Prefix = Physical(32768, 8L * 1024 * 1024)
  private[clickhouse] def physicalGuard(prefix: String): Physical = if (prefix.isEmpty) WholeKind else Prefix
  private val ScanMemory = 64L * 1024 * 1024
  private val CursorBytes = 1024
  private val Prefixes = ClickHouseTransferArchiveOrder.uuidPrefixes
  private val UuidPattern = "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"

  private def bound(view: ReadView, native: RuntimeInventory, at: ExportWitness.Target, files: Option[RootBinding]): Unit = {
    files match {
      case None => store(at.reservation.placement)
      case Some(root) => check(family, at.reservation.placement == Placement.Files(root), Refusal.Placement)
    }
    // The identity and sequence below must describe the very database that answers the product reads.
    val inView = select(view, family, Prefix,
      "SELECT currentDatabase() AS name, " +
        "(SELECT toString(any(uuid)) FROM system.databases WHERE name=currentDatabase() AND engine='Atomic') AS identity " +
        "FROM (SELECT count() FROM source_origin)", List(SnapshotTable("source_origin", Layout.name, LayoutKey)), Nil) { row =>
      row.text("name") -> row.text("identity")
    }
    val id = TargetId(native.identity(), native.database, Backend.ClickHouse)
    check(family, inView == Vector(id.database -> id.instance.toString), Refusal.TargetChanged)
    val now = native.current().fold(NativeHead(id, 0L, utf8(id.instance.toString)))(c => NativeHead(id, c.sequence, utf8(c.id)))
    check(family, at.reservation.target == id && at.head == now && view.head == now.generation, Refusal.TargetChanged)
  }
  private[clickhouse] def select[A](view: ReadView, key: Key, physical: Physical, sql: String,
    tables: List[SnapshotTable], args: List[(String, Parameter)])(read: ponygirls.clickhouse.Record => A): Vector[A] = {
    val settings = s" SETTINGS max_threads=1, max_rows_to_read=${physical.rows}, max_bytes_to_read=${physical.bytes}, " +
      s"max_memory_usage=$ScanMemory, read_overflow_mode='throw', short_circuit_function_evaluation='force_enable'"
    try view.select(SnapshotQuery(sql + settings, tables, args))(read)
    catch { case e: ClickHouseFailure if e.exception.exists(ReadLimitCodes.contains) => refuse(key, Refusal.Limit) }
  }

  /** A cap+1 probe speaks for the whole prefix only when under its cap. Suppress every variable-width field
    * on an oversized answer; even a malformed key cannot send a payload-sized refusal. */
  private def scan(view: ReadView, key: Key, kind: chronicle.storage.clickhouse.Kind, prefix: String, cap: Int, bytes: Long,
    after: Option[String], exact: Boolean = false, latest: Boolean = false, selected: Vector[(String, Long)] = Vector.empty): Vector[Row] =
    scanBounded(view, key, kind, prefix, physicalGuard(prefix), cap, bytes, after, exact, latest, selected)

  private[clickhouse] def scanBounded(view: ReadView, key: Key, kind: chronicle.storage.clickhouse.Kind, prefix: String,
    physical: Physical, cap: Int, bytes: Long, after: Option[String], exact: Boolean, latest: Boolean,
    selected: Vector[(String, Long)]): Vector[Row] = {
    val room = answerRoom(view.maxAnswerBytes, cap, bytes)
    check(key, room > 0L, Refusal.Limit)
    val predicate = if (exact) "WHERE key = {after:String}" else if (after.nonEmpty) "WHERE key > {after:String}" else ""
    val order = if (latest) "DESC LIMIT 1" else s"ASC LIMIT ${cap + 1}"
    val columns = "length(key)+length(body)+length(s1)+length(s2) AS weight, length(a1)+length(a2) AS arrays"
    val visible = List("key", "body", "s1", "s2").map(n => s"if(admitted,$n,'') AS p_$n").mkString(", ")
    val fields = selected.iterator.map((field, max) => s" AND length(JSONExtractRaw(body,'$field')) <= $max").mkString
    val sql = s"SELECT admitted, $visible, n1, n2, t1, arrays FROM (SELECT *, " +
      s"if(sum(weight) OVER () <= $room AND weight <= $bytes AND count() OVER () <= $cap, toUInt8(1$fields), toUInt8(0)) AS admitted " +
      s"FROM (SELECT *, $columns FROM stored $predicate ORDER BY key $order)) ORDER BY key"
    val rows = select(view, key, physical, sql,
      List(SnapshotTable("stored", kind.name, prefix)), after.toList.map(p => "after" -> Parameter.Text(p))) { r =>
      check(key, r.whole("admitted") == 1, Refusal.Limit)
      check(key, r.whole("arrays") == 0)
      Row(kind.name, r.text("p_key"), r.text("p_body"), Columns.empty.copy(s1 = r.text("p_s1"), s2 = r.text("p_s2"),
        n1 = r.whole("n1"), n2 = r.whole("n2"), t1 = r.whole("t1")))
    }
    rows
  }
  private def point(view: ReadView, key: Key, kind: chronicle.storage.clickhouse.Kind, native: String,
    selected: Vector[(String, Long)] = Vector.empty): Option[Row] =
    scan(view, key, kind, native, 1, PointRow, Some(native), exact = true, selected = selected).headOption
  private def required(view: ReadView, key: Key, kind: chronicle.storage.clickhouse.Kind, native: String,
    selected: Vector[(String, Long)] = Vector.empty): Row =
    point(view, key, kind, native, selected).getOrElse(refuse(key, Refusal.MissingLink))
  private def locate(id: String): UUID = checked(family, Refusal.InvalidRecord)(Stored.id(Src, id))
  private def reanchor[A](key: Key)(work: => A): A = try work catch {
    case e: TransferFailure if e.kind != Some(key.kind) || e.range != Some(rangeOf(key)) => refuse(key, e.code)
  }

  private case class Address(owner: String, digest: String, session: UUID, root: Option[RootBinding]) {
    def key: Key = sourceKey(session)
  }
  private case class Locator(address: Address, dead: Boolean, producerKey: Option[String], pending: Boolean)

  def prepareRead(view: ReadView, native: RuntimeInventory, at: ExportWitness.Target, limits: Limits,
    files: Option[RootBinding] = None): Prepared = {
    bound(view, native, at, files)
    checkAnswer(limits, view.maxAnswerBytes)
    val bySession = mutable.Map.empty[UUID, Address]
    val perOwner = mutable.Map.empty[String, Int]
    var room = limits.locatorBytes
    def retain(key: Key, bytes: Long): Unit = { check(key, bytes <= room, Refusal.Limit); room -= bytes }
    def audited(kind: chronicle.storage.clickhouse.Kind): Vector[Row] = scan(view, family, kind, "", limits.sources, limits.locatorBytes, None)
    audited(Mapping).foreach { row =>
      val id = locate(row.body); val key = sourceKey(id)
      val (owner, digest) = checked(key, Refusal.InvalidRecord) {
        val parts = Stored.parts(Mapping, row.key)
        Keys.textOf(parts(0)) -> Keys.textOf(parts(1))
      }
      identity(key, owner, digest)
      val address = Address(owner, digest, id, files)
      check(key, row == SourceRow.row(owner, digest, id))
      check(key, !bySession.contains(id), Refusal.Duplicate)
      val count = perOwner.getOrElse(owner, 0)
      check(key, count < limits.byOwner, Refusal.Limit)
      retain(key, locatorCost(owner, digest))
      bySession(id) = address; perOwner(owner) = count + 1
    }
    def address(id: UUID): Address = bySession.getOrElse(id, refuse(sourceKey(id), Refusal.MissingLink))
    // Independently audit receipt *parents*, not receipt payloads. A key with an upper-case or out-of-partition
    // session could otherwise disappear before the per-tombstone prefix fold. Kind 27 still validates its own rows.
    val parents = select(view, family, WholeKind,
      s"SELECT if(match(key,'^$UuidPattern/$UuidPattern$$'),substring(key,1,36),'') AS parent " +
        s"FROM receipts GROUP BY parent LIMIT ${limits.sources + 1}",
      List(SnapshotTable("receipts", Receipt.name, "")), Nil)(_.text("parent"))
    parents.foreach(id => address(locate(id)))
    val live = mutable.Set.empty[UUID]
    val dead = mutable.Set.empty[UUID]
    val pending = mutable.Set.empty[UUID]
    val descriptions = mutable.Set.empty[UUID]
    val producers = mutable.Map.empty[UUID, String]
    def auditSessions(kind: chronicle.storage.clickhouse.Kind)(validate: (Address, Row) => Unit): Unit = audited(kind).foreach { row =>
      val found = address(locate(row.key))
      check(found.key, kind.key(found.session) == row.key)
      checked(found.key, Refusal.InvalidRecord)(validate(found, row))
    }
    auditSessions(Src) { (a, row) =>
      val s = SrcRow.value(row)
      check(a.key, (s.owner, s.key, s.id) == ((a.owner, a.digest, a.session)) && !s.tombstone, Refusal.MissingLink)
      check(a.key, SrcRow.row(s) == row)
      live += a.session
    }
    auditSessions(Tombstone) { (a, row) =>
      check(a.key, row == tombstone(a.session, a.owner) && !live(a.session), Refusal.MissingLink)
      dead += a.session
    }
    auditSessions(PurgeQ) { (a, row) =>
      check(a.key, dead(a.session) && row.body == a.owner && (row.columns.s1.isEmpty || row.columns.s1 == a.digest), Refusal.MissingLink)
      pending += a.session
    }
    audited(SrcBy).foreach { row =>
      val description = checked(family, Refusal.InvalidRecord)(SrcByRow.value(row))
      val a = address(description.source)
      check(a.key, row.key == SrcBy.key(a.owner, a.session) && live(a.session), Refusal.MissingLink)
      descriptions += a.session
    }
    audited(Producer).foreach { row =>
      val (owner, producer, id) = checked(family, Refusal.InvalidRecord) {
        val parts = Stored.parts(Producer, row.key)
        (Keys.textOf(parts.head), Keys.textOf(parts(1)), Stored.id(Producer, parts(2)))
      }
      val a = address(id)
      check(a.key, a.owner == owner && (live(id) || pending(id)), Refusal.MissingLink)
      check(a.key, digest(a.key, producer).hex == producer && row.key == Producer.key(owner, producer, id))
      check(a.key, !producers.contains(id), Refusal.Duplicate)
      producers(id) = row.key
    }
    val result = SortedMap.newBuilder[Key, Locator](using keyOrder)
    // Prove both directions, including independent empty-family scans and every owner. No count-only shortcut.
    bySession.valuesIterator.toVector.groupBy(_.owner).toVector.sortBy(_._1).foreach { (owner, local) =>
      val nativeKey = User.key(owner)
      val anchor = local.head.key
      val found = select(view, anchor, Prefix, "SELECT count() AS held FROM users WHERE key = {user:String}",
        List(SnapshotTable("users", User.name, nativeKey)), List("user" -> Parameter.Text(nativeKey)))(_.whole("held"))
      check(anchor, found == Vector(1L), Refusal.MissingLink)
      val ownerMappings = scan(view, anchor, Mapping, Mapping.prefix(owner), limits.byOwner, limits.locatorBytes, None)
      val ownDescriptions = scan(view, anchor, SrcBy, SrcBy.prefix(owner), limits.byOwner, limits.locatorBytes, None)
      val ownProducers = scan(view, anchor, Producer, Producer.prefix(owner), limits.byOwner, limits.locatorBytes, None)
      check(anchor, ownerMappings.map(_.key).toSet == local.map(a => Mapping.key(owner, a.digest)).toSet &&
        ownDescriptions.map(_.key).toSet == local.filter(a => live(a.session)).map(a => SrcBy.key(owner, a.session)).toSet &&
        ownProducers.map(_.key).toSet == local.flatMap(a => producers.get(a.session)).toSet, Refusal.MissingLink)
    }
    bySession.valuesIterator.foreach { a =>
      check(a.key, live(a.session) != dead(a.session) && (!live(a.session) || descriptions(a.session) && producers.contains(a.session)), Refusal.MissingLink)
      result += a.key -> Locator(a, dead(a.session), producers.get(a.session), pending(a.session))
    }
    bound(view, native, at, files)
    new Prepared(native, at, result.result(), limits, view.maxAnswerBytes, limits.locatorBytes - room, files)
  }

  private def revision(view: ReadView, a: Address, n: Int, limits: Limits): StoredRevision = checked(a.key, Refusal.InvalidRecord) {
    val native = required(view, a.key, Rev, RevRow.key(a.session, n), Vector("envelope" -> limits.envelopeBytes))
    val cut = RevRow.value(native)
    check(a.key, cut.extent == RevRow.extent(native.key, native.columns.s1, native.columns.s2, native.columns.n1) &&
      native.columns.n2 == cut.described && n == cut.revision, Refusal.MissingLink)
    val envelope = request(a.session, a.digest, cut, limits, a.root)
    check(a.key, RevRow.described(envelope) == cut.described)
    cut
  }
  private def readPointer(view: ReadView, a: Address, source: StoredSource, limits: Limits): Option[UUID] =
    source.published.map { pointer =>
      val id = pointer.generation
      val genKey = ClickHouseTransferPublicationCoreValues.generationKey(a.session, id)
      val raw = ClickHouseTransferPublicationCoreInventory.point(view, Gen, GenRow.key(a.session, id), genKey,
        ClickHouseTransferPublicationCoreImport.limits.scan, ClickHouseTransferRegistryBlocks.BodyBytes)
        .getOrElse(refuse(a.key, Refusal.MissingLink))
      ClickHouseTransferPublicationCoreValues.checkSyntax(raw.body, genKey)
      val held = GenRow.value(raw)
      check(a.key, held.source == a.session && held.id == id && held.published && !held.retired &&
        (held.flat || held.version.exists(_ >= 0)) && held.pointer == pointer && held.revision > 0 && held.revision <= source.head, Refusal.MissingLink)
      val retired = point(view, a.key, PinRetirement, PinRetirement.key(a.session, id)).exists { row =>
        val marker = PinRetirementRow.value(row)
        check(a.key, marker.prior == id && marker.source == a.session)
        point(view, a.key, Gen, GenRow.key(a.session, marker.witness.root)).map(GenRow.value).exists(_.activates(marker.witness))
      }
      check(a.key, !retired, Refusal.MissingLink)
      if (held.revision != source.head && held.revision != 1) { revision(view, a, held.revision, limits); () }
      id
    }

  private def readMetadata(view: ReadView, a: Address, description: HeadDescription,
    expected: Vector[String], limits: Limits): Unit = {
    check(a.key, description.metadataStage.nonEmpty == expected.nonEmpty, Refusal.InvalidDensity)
    if (expected.nonEmpty) {
      check(a.key, stageName(description.metadataStage))
      val room = answerRoom(view.maxAnswerBytes, limits.fragmentRows, limits.fragmentBytes)
      check(a.key, room > 0, Refusal.Limit)
      val sql = s"SELECT ordinal, admitted, if(admitted,value,'') AS value FROM (SELECT ordinal, value, " +
        s"sum(length(value)) OVER () <= $room AND count() OVER () <= ${limits.fragmentRows} AS admitted FROM (" +
        s"SELECT ordinal,value FROM ${ChronicleTables.Fragments.name} WHERE namespace = {owner:String} AND source = {source:String} " +
        "AND stage = {stage:String} AND stage IN (SELECT s1 FROM naming WHERE key = {name:String}) " +
        s"ORDER BY ordinal LIMIT ${limits.fragmentRows + 1})) ORDER BY ordinal"
      val name = SrcBy.key(a.owner, a.session)
      val checkedRows = select(view, a.key, Prefix, sql, List(SnapshotTable("naming", SrcBy.name, name)), List(
        "owner" -> Parameter.Text(a.owner), "source" -> Parameter.Text(a.session.toString),
        "stage" -> Parameter.Text(description.metadataStage), "name" -> Parameter.Text(name))) { row =>
        check(a.key, row.whole("admitted") == 1, Refusal.Limit)
        row.whole("ordinal") -> row.text("value")
      }
      check(a.key, checkedRows.size == expected.size && checkedRows.zip(expected).zipWithIndex.forall {
        case (((ordinal, value), wanted), i) => ordinal == i.toLong && value == wanted
      }, Refusal.InvalidDensity)
    }
  }

  private def live(view: ReadView, locator: Locator, limits: Limits): Record.Source = {
    val a = locator.address
    val native = required(view, a.key, Src, Src.key(a.session))
    val source = SrcRow.value(native)
    check(a.key, (source.id, source.owner, source.key) == ((a.session, a.owner, a.digest)) && !source.tombstone &&
      native.columns.s1 == a.owner && native.columns.n1 == source.head && source.head > 0, Refusal.MissingLink)
    val first = revision(view, a, 1, limits)
    val head = if (source.head == 1) first else revision(view, a, source.head, limits)
    check(a.key, source.epoch == head.epoch, Refusal.MissingLink)
    val pointer = readPointer(view, a, source, limits)
    val product = new Record.Source(a.session, a.owner, a.digest, head.revision, pointer, false)
    val desc = required(view, a.key, SrcBy, SrcBy.key(a.owner, a.session))
    val held = SrcByRow.value(desc)
    val firstRequest = request(a.session, a.digest, first, limits, a.root)
    val requestAtHead = request(a.session, a.digest, head, limits, a.root)
    val expectedProducer = ProducerRow.row(a.owner, a.session, firstRequest.source)
    check(a.key, locator.producerKey.contains(expectedProducer.key) && required(view, a.key, Producer, expectedProducer.key) == expectedProducer, Refusal.MissingLink)
    val time = head.messageTime.orElse(ArchiveProjection.parsedTime(requestAtHead.metadata.endedAt).map(_.toString))
      .orElse(ArchiveProjection.parsedTime(requestAtHead.metadata.startedAt).map(_.toString))
    check(a.key, desc == SrcByRow.row(HeadDescription(a.owner, a.session, head.revision, head.messages, time, held.metadataStage)), Refusal.MissingLink)
    readMetadata(view, a, held, metadata(a.key, requestAtHead, limits), limits)
    product
  }

  private def dead(view: ReadView, locator: Locator, at: ExportWitness.Target, limits: Limits): Record.Source = {
    val a = locator.address
    check(a.key, required(view, a.key, Tombstone, Tombstone.key(a.session)) == tombstone(a.session, a.owner), Refusal.MissingLink)
    locator.producerKey.foreach { native =>
      check(a.key, locator.pending && ClickHouseTransferArchiveOrder.erasureProof(view, at,
        ClickHouseTransferArchiveOrder.SourceAddress(a.owner, a.digest, a.session)).nonEmpty, Refusal.MissingLink)
      val first = revision(view, a, 1, limits)
      val expected = ProducerRow.row(a.owner, a.session, request(a.session, a.digest, first, limits, a.root).source)
      check(a.key, native == expected.key && required(view, a.key, Producer, native) == expected, Refusal.MissingLink)
    }
    val group = scan(view, a.key, Receipt, Receipt.prefix(a.session), limits.byReceipt, limits.receiptBytes, None,
      selected = Vector("receipt" -> limits.envelopeBytes))
    val maximum = group.iterator.map { row =>
      val request = Stored.id(Receipt, Stored.parts(Receipt, row.key)(1))
      check(a.key, row.key == ReceiptRow.key(a.session, request))
      checkedReceipt(view, a, request, row, limits).revision
    }.maxOption.getOrElse(refuse(a.key, Refusal.MissingLink))
    new Record.Source(a.session, a.owner, a.digest, maximum, None, true)
  }

  /** Use kind 27's binding check for both receipt varieties. The intent's latest row and the committed
    * attempt are found under their own measured prefix and exact key, not by a scan of all uploads. */
  private def checkedReceipt(view: ReadView, a: Address, request: UUID, row: Row, limits: Limits): IngestReceipt = {
    import ClickHouseTransferArchiveProducts.receiptBinding
    val fields = Stored.fields(Receipt, row.body)
    import Stored.*
    val body = fields.json(Receipt, "receipt")
    val native = fields.text(Receipt, "digest")
    checkSelected(a.key, body, limits.envelopeBytes)
    val intentKey = Intent.prefix(a.owner, a.digest, request)
    val last = scan(view, a.key, Intent, intentKey, 1, PointRow, None, latest = true).headOption
    val upload = last.flatMap { intent =>
      val serial = Stored.number(Intent, Stored.parts(Intent, intent.key)(3), 10)
      check(a.key, intent.key == Intent.key(a.owner, a.digest, request, serial))
      val id = Stored.id(Intent, intent.body)
      val native = required(view, a.key, Upload, Upload.key(id), uploadFields(limits))
      val held = checkedUpload(a.key, native, view.stamp, limits)
      val attempt = held.attempt
      check(a.key, (attempt.owner, attempt.key, attempt.requestId, attempt.serial, held.digest) ==
        ((a.owner, a.digest, request, serial, intent.columns.s1)), Refusal.MissingLink)
      held.committed
    }
    val bare = upload.fold(native) { bound =>
      check(a.key, native == ClickHouseUploadRows.receiptDigest(bound.digest), Refusal.MissingLink)
      bound.digest
    }
    val record = new Record.IngestReceipt(a.owner, a.digest, request, bare, semantic(a.key, body, limits.envelopeBytes))
    receiptBinding(record, a.session, body, upload.toVector, limits.envelopeBytes)
    Wire.decode(IngestReceipt.codecJson, body)
  }

  final class Prepared private[ClickHouseTransferSourcesRead] (native: RuntimeInventory, witness: ExportWitness.Target,
    directory: SortedMap[Key, Locator], limits: Limits, answerBytes: Long, val locatorBytes: Long, files: Option[RootBinding]) {
    def addresses: Iterator[ClickHouseTransferArchiveOrder.SourceAddress] = directory.valuesIterator.map { locator =>
      val a = locator.address
      ClickHouseTransferArchiveOrder.SourceAddress(a.owner, a.digest, a.session)
    }

    private def bind(view: ReadView, at: ExportWitness.Target): Unit = {
      check(family, at == witness, Refusal.TargetChanged)
      check(family, view.maxAnswerBytes == answerBytes, Refusal.Limit)
      bound(view, native, at, files)
    }
    private def position(after: Option[Cursor]): Option[Key] = after.map { cur =>
      cur.check(Logical.Source, witness.snapshot)
      val last = cur.position.asInstanceOf[CursorPosition.Keyset].last
      check(last, directory.contains(last), Refusal.InvalidCursor)
      last
    }
    private def scanKeys(view: ReadView, a: Key, prefix: String, after: Option[String], cap: Int, kind: chronicle.storage.clickhouse.Kind): Vector[String] = {
      val predicate = after.fold("")(_ => "WHERE key > {after:String}")
      check(a, view.maxAnswerBytes >= cap.toLong * AnswerFrame, Refusal.Limit)
      select(view, a, Prefix, s"SELECT if(length(key)=36,key,'') AS id FROM source_rows $predicate ORDER BY key LIMIT $cap",
        List(SnapshotTable("source_rows", kind.name, prefix)), after.toList.map(p => "after" -> Parameter.Text(p))) { row =>
        val id = row.text("id")
        check(a, id.length == 36 && kind.key(locate(id)) == id)
        id
      }
    }
    private def ordered(view: ReadView, after: Option[Key], cap: Int): Iterator[(Key, Locator)] = {
      val remaining = after.fold(directory)(directory.rangeFrom).iterator.filter((key, _) => after.forall(keyOrder.lt(_, key)))
      // Skip only buckets proved empty by the independent whole-kind audit at this exact head.
      val wanted = remaining.take(cap).toVector
      val previous = after.map(k => directory(k).address.session.toString)
      val emitted = wanted.groupBy(_._2.address.session.toString.take(1))
      Prefixes.iterator.flatMap(prefix => emitted.get(prefix).iterator.flatMap { group =>
        val lower = previous.filter(_.startsWith(prefix))
        val probe = group.head._1
        val live = scanKeys(view, probe, prefix, lower, cap, Src).map(_ -> false)
        val dead = scanKeys(view, probe, prefix, lower, cap, Tombstone).map(_ -> true)
        val observed = (live ++ dead).sortBy(_._1).take(group.size)
        check(probe, observed == group.map { (_, loc) => loc.address.session.toString -> loc.dead }, Refusal.ManifestMismatch)
        group
      })
    }
    private def product(view: ReadView, at: ExportWitness.Target, l: Locator): Record.Source = reanchor(l.address.key) {
      checked(l.address.key, Refusal.InvalidRecord) {
        val a = l.address
        check(a.key, required(view, a.key, Mapping, SourceRow.key(a.owner, a.digest)) == SourceRow.row(a.owner, a.digest, a.session), Refusal.MissingLink)
        if (l.dead) dead(view, l, at, limits) else live(view, l, limits)
      }
    }
    def page(view: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds): Page = {
      bind(view, at)
      check(family, kind == Logical.Source)
      val prior = position(after)
      val input = ordered(view, prior, bounds.records.min(limits.sources))
      val rows = Vector.newBuilder[Record]
      var left = bounds.bytes
      var last = Option.empty[Key]
      var cut = false
      var count = 0
      while (!cut && input.hasNext) {
        val (key, locator) = input.next()
        val row = product(view, at, locator)
        val size = encode(row).size.toLong
        if (size > left) { check(key, last.nonEmpty, Refusal.Limit); cut = true }
        else { rows += row; left -= size; last = Some(key); count += 1 }
      }
      val next = if (cut || count == bounds.records) last.map(k => Cursor(kind, at.snapshot, CursorPosition.Keyset(k))) else None
      val result = Page(rows.result(), next)
      result.check(kind, after, at.snapshot, bounds)
      bind(view, at)
      result
    }
    def checkProducts(view: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = {
      bind(view, at)
      val cur = after.map { bytes =>
        check(family, bytes.nonEmpty && bytes.size <= CursorBytes, Refusal.InvalidCursor)
        checked(family, Refusal.InvalidCursor)(decodeCursor(UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toArray)).toString))
      }
      val next = ordered(view, position(cur), 1).nextOption().map { (key, locator) =>
        val row = product(view, at, locator)
        check(key, encode(row).size.toLong <= bounds.bytes, Refusal.Limit)
        utf8(encodeCursor(Cursor(Logical.Source, at.snapshot, CursorPosition.Keyset(key))))
      }
      bind(view, at)
      next
    }
  }
}
