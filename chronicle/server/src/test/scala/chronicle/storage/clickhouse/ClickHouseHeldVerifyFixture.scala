package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import java.nio.charset.StandardCharsets.UTF_8
import java.util.{Base64, UUID}
import ponygirls.clickhouse.{KeyRange, Row}
import ponygirls.retrieval.*

private[clickhouse] object ClickHouseHeldVerifyFixture {
  import ClickHouseHeldInstallFixture.Earlier
  import ClickHousePiecesFillFixtures.{Owner, World}
  import HeldSearchVerify.*

  val MissingPartition = Result.Unproved(Step.Ranges, Failure.Domain(ClickHouseHeldSearchVerify.Ranges))
  private val Head = "retrieval.stage-head"
  private val Pair = "retrieval.stage-pair-page"
  private val Range = "retrieval.stage-range"
  private val HeldVectors = "retrieval_manifest_held_vectors"
  private def encoded(s: String) = Base64.getUrlEncoder.withoutPadding().encodeToString(s.getBytes(UTF_8))
  private val Namespace = encoded(SessionProjection.piecesNamespace)
  private def base(source: String) = s"$Namespace/${encoded(source)}"
  private def positive(s: String): String = s"'${s.ensuring(_.forall(c => c.isLetterOrDigit || c == '-' || c == '_'))}'"

  def lane(storage: ClickHouseStorage, catalog: IndexProfileCatalog): Lane =
    ClickHouseHeldReading.open(storage, catalog, ClickHouseHeldReading.observe(storage, catalog))

  def run(lane: Lane, second: IO[Unit] = IO.unit): (Boolean, Vector[Finding]) = {
    val findings = Vector.newBuilder[Finding]
    val clean = new ClickHouseHeldSearchVerify(lane, second).run(f => { findings += f; () }).unsafeRunSync()
    clean -> findings.result()
  }

  def named(id: UUID, n: Int, result: Result): Finding = Finding(Address.Publication(id.toString, None, Some(n)), result)
  def start(e: Earlier): IndexProfileCatalog = {
    val catalog = IndexProfileCatalog.current(e.config)
    e.storage.start(ArchiveDeclaration.of(e.config, catalog), _ => ())
    catalog
  }

  /** Independent control and staged evidence. Include native/Manifest contents, not just head counts. */
  def state(f: ClickHouseFixture, w: World): Vector[(Long, Long)] = {
    val deployed = w.catalog.preferred
    val physical = w.units.tables.map(_.name)
    def checksum(table: String, columns: String) = {
      val row = f.db.rows(s"SELECT count() AS n, toString(sum(cityHash64($columns))) AS digest FROM $table").head
      row.whole("n") -> java.lang.Long.parseUnsignedLong(row.text("digest"))
    }
    Vector(checksum("control", "seq,kind,key,deleted,body,s1,s2,n1,n2,t1,a1,a2"),
      checksum(ChronicleTables.Pieces.name, "namespace,source,stage,ordinal,value,words"),
      checksum(ChronicleTables.vectors(deployed.embedding.dimensions).name, "namespace,source,stage,ordinal,embedding")) ++
      physical.toVector.sorted.map { table =>
        val columns = if (table.contains("vectors")) "embedding" else "chunk_id,body,provenance,segments"
        checksum(table, s"namespace,source,stage,ordinal,$columns")
      }
  }

  private def read(w: World, kind: String, key: String): Option[Row] = w.independent.readSnapshot((view, _, _, _) => view.get(kind, key))
  private def put(w: World, row: Row): Unit = {
    w.storage.writing(_.put(row))
    require(read(w, row.kind, row.key).contains(row))
  }
  private def ranges(w: World, t: StageToken): Vector[Row] = {
    val epoch = "%019d".formatLocal(java.util.Locale.ROOT, t.incarnation.epoch)
    val prefix = s"${base(t.source)}/$epoch/${encoded(t.id)}/"
    w.independent.readSnapshot((view, _, _, _) => view.range(KeyRange(Range, prefix, None, 8, reverse = false)))
  }

  def replaceAnchor(w: World, receipt: HeldRestoreJournal.Receipt): () => Unit = {
    val id = receipt.at.session
    val token = receipt.token.stage
    val substituted = token.copy(id = UUID.randomUUID().toString)
    put(w, ClickHouseHeldRestoreRows.anchorEntry(id, substituted))
    require(w.storage.reading(v => ClickHouseHeldRestoreJournal.read(v, id).anchor(token.incarnation, token.version)).contains(substituted))
    () => put(w, ClickHouseHeldRestoreRows.anchorEntry(id, token))
  }

  def substituteHeadToken(w: World, source: UUID): Unit = {
    val head = read(w, Head, base(source.toString)).get
    val body = io.circe.parser.parse(head.body).toOption.get
    val token = body.hcursor.downField("token").focus.get
    val changed = token.mapObject(_.add("id", io.circe.Json.fromString(UUID.randomUUID().toString)))
    put(w, head.copy(body = body.mapObject(_.add("token", changed)).noSpaces))
  }

  def removePublishedTags(w: World, id: UUID): () => Unit = {
    val kind = ChronicleKinds.PubTag
    val key = PubTagRow.key(Owner, id)
    val row = read(w, kind.name, key).get
    w.storage.writing(_.delete(kind.name, key))
    require(read(w, kind.name, key).isEmpty)
    () => put(w, row)
  }

  def installedAttribute(w: World, receipt: HeldRestoreJournal.Receipt): () => Unit = {
    val head = read(w, Head, base(receipt.at.session.toString)).get
    val pair = read(w, Pair, s"${head.columns.s1}/0000000000").get
    val body = io.circe.parser.parse(pair.body).toOption.get
    val pairs = body.hcursor.get[Vector[io.circe.Json]]("pairs").toOption.get
    val changed = pairs.head.mapObject(_.add("value", io.circe.Json.fromString("substituted attribute"))) +: pairs.tail
    put(w, pair.copy(body = body.mapObject(_.add("pairs", io.circe.Json.arr(changed*))).noSpaces))
    val observed = w.independent.readSnapshot((_, _, ix, _) => ix.manifestRecords(None, 1).head)
    require(observed.head == receipt.head && observed.description.attributes.head.value.value == "substituted attribute")
    () => put(w, pair)
  }

  def installedComponent(f: ClickHouseFixture, w: World, receipt: HeldRestoreJournal.Receipt): () => Unit = {
    val range = ranges(w, receipt.token.stage).head
    val addr = s"namespace=${positive(Namespace)} AND source=${positive(encoded(receipt.at.session.toString))} AND stage=${positive(range.columns.s2)} AND ordinal=0"
    def component() = f.db.rows(s"SELECT embedding FROM $HeldVectors WHERE $addr").map(_.wholes("embedding"))
    def write(bits: Vector[Long]): Unit = {
      f.db.command(s"ALTER TABLE $HeldVectors UPDATE embedding=[${bits.mkString(",")}] WHERE $addr SETTINGS mutations_sync=2")
      require(component() == Vector(bits))
    }
    val old = component().head
    write(old.updated(0, Integer.toUnsignedLong(java.lang.Float.floatToRawIntBits(-0.75f))))
    () => write(old)
  }

  def dropPosting(f: ClickHouseFixture, w: World, key: PiecesPreparationJournal.Key): Unit = {
    val id = key.session
    val kind = ChronicleKinds.Pub
    val pub = PubRow.value(read(w, kind.name, PubRow.key(Owner, id)).get)
    val table = ChronicleTables.Pieces.name
    val stage = pub.runs.head.stage
    val addr = s"namespace=${positive(Owner)} AND source=${positive(id.toString)} AND stage=${positive(stage)} AND ordinal=0"
    def count = f.db.rows(s"SELECT count() AS n FROM $table WHERE $addr").head.whole("n")
    require(count == 1)
    f.db.command(s"ALTER TABLE $table DELETE WHERE $addr SETTINGS mutations_sync=2")
    require(count == 0)
  }

  /** An independently readable range strictly inside the count and before the last range. The
    * first range still supplies the same prefix; seeks from the last range do not see this row. */
  def interiorOverlap(w: World, token: StageToken): Unit = {
    val original = ranges(w, token)
    val first = original.head
    require(original.size == 2 && first.columns.n1 == 0L && first.columns.n2 > 1L && original(1).columns.n1 == first.columns.n2)
    val body = io.circe.parser.parse(first.body).toOption.get
    val json = body.mapObject { fields =>
      val shifted = fields.add("partFirst", io.circe.Json.fromInt(1))
      fields("ordinals").fold(shifted)(v => shifted.add("ordinals", io.circe.Json.arr(v.asArray.get(1))))
    }
    val extra = first.copy(key = first.key.dropRight(1) + "1", body = json.noSpaces, columns = first.columns.copy(n1 = 1L, n2 = 1L))
    put(w, extra)
    require(ranges(w, token) == Vector(first, extra, original(1)))
  }
}
