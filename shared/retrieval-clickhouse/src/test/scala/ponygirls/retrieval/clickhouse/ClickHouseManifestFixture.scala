package ponygirls.retrieval.clickhouse

import cats.effect.unsafe.implicits.global
import io.circe.syntax.*
import java.time.{Duration, Instant}
import java.util.UUID
import ponygirls.clickhouse.*
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.{ManifestCaller, ManifestCallerRows, ManifestFixture}

private[clickhouse] final class ClickHouseManifestFixture(db: TestDatabase, engine: ClickHouseEngine, profile: RetrievalProfile,
  window: Int, initial: ManifestCallerRows) extends ManifestFixture {
  import ManifestWire.{get, given}
  private val owner = "owner"
  private val kind = "test.manifest-caller"
  private val callerKey = UUID.randomUUID().toString
  private val preferencePrefix = callerKey + "/"
  private val pref = PreferenceRows(kind, preferencePrefix, Names.digest, "n1", "n2", defaultEnabled = true)
  private def index(): ClickHouseRetrieval = new ClickHouseRetrieval(UUID.randomUUID().toString, Some(profile), window, Some(pref), RetrievalLayout.Manifest)
  val left = index()
  val right = index()
  engine.createTables(left.tables).unsafeRunSync()
  engine.write(set(_, initial)).unsafeRunSync()

  private def getCaller(view: ReadView): ManifestCallerRows = {
    val r = view.get(kind, callerKey).get
    ManifestCallerRows(get[Option[ManifestAuthority]](r, "authority"), r.columns.n1 == 1L, r.columns.n2,
      get[Vector[(Incarnation,String)]](r, "rows").toMap, get[Set[Incarnation]](r, "detached"))
  }
  private def set(view: WriteView, value: ManifestCallerRows): Unit = {
    val columns = Columns.empty.copy(n1 = if (value.allowed) 1L else 0L, n2 = value.policyEpoch)
    view.put(ManifestWire.row(kind, callerKey, "authority" -> value.authority.asJson, "rows" -> value.rows.toVector.asJson,
      "detached" -> value.detached.asJson).copy(columns = columns))
    view.put(Row(kind, preferencePrefix + pref.key(owner), "", columns))
  }
  def unit[A](work: (RetrievalUnit, RetrievalUnit, ManifestCaller) => A): A = unitOn(right)(work)
  override def withTargetProfile[A](serving: RetrievalProfile)(work: (RetrievalUnit, RetrievalUnit, ManifestCaller) => A): A = {
    val target = new ClickHouseRetrieval(right.namespace, Some(serving), window, Some(pref), RetrievalLayout.Manifest)
    val missing = target.tables.filterNot(right.tables.contains)
    if (missing.nonEmpty) engine.createTables(missing).unsafeRunSync()
    unitOn(target)(work)
  }
  private def unitOn[A](target: ClickHouseRetrieval)(work: (RetrievalUnit, RetrievalUnit, ManifestCaller) => A): A = engine.write { view =>
    ClickHouseRetrieval.joint(view) { joint =>
      val caller = new ManifestCaller {
        def get: ManifestCallerRows = getCaller(view)
        def set(value: ManifestCallerRows): Unit = ClickHouseManifestFixture.this.set(view, value)
      }
      work(joint.view(left), joint.view(target), caller)
    }
  }.unsafeRunSync()

  def maxSealSteps(logicalPieces: Int): Int = logicalPieces + 1
  def maxCollectionSteps: Int = 128
  override def storeTime(): Instant = ClickHouseManifestFixture.storeTime(engine)
  def descriptionPagePairs: Int = ManifestWire.PairPagePairs
  override def publishedVectorPagePieces: Int = ManifestWire.PublishedVectorPieces
  private def subject(source: String, life: Incarnation): String = s"${left.statements.key(Names.base64(source))}/${ManifestWire.number(life.epoch)}/"
  def hasDescriptionPage(token: DescriptionToken, first: Int): Boolean = engine.read(_.get(ManifestRows.PairPage,
    subject(token.source, token.incarnation) + ManifestWire.indexed(token.request) + "/" + ManifestWire.digit(first)).nonEmpty).unsafeRunSync()
  def hasPart(token: StageToken, first: Int): Boolean = {
    val key = subject(token.source, token.incarnation) + ManifestWire.indexed(token.id) + "/" + ManifestWire.digit(first)
    // The logical collector does not remove history in this fixture. Use it only to discover the original
    // stage id: an origin may still be named even when its original range is no longer live.
    val rawKey = java.util.HexFormat.of().formatHex(key.getBytes(java.nio.charset.StandardCharsets.UTF_8))
    val stage = db.rows(s"SELECT argMaxIf(s1, seq, deleted = 0) AS stage FROM control WHERE kind = '${ManifestRows.Range}' AND key = unhex('$rawKey')")
      .head.text("stage")
    stage.nonEmpty && engine.read(view => new ManifestState(left, view).originNamed(token.source, token.incarnation, stage, "")).unsafeRunSync()
  }
  def omitPiece(source: String, ordinal: Int, wholePart: Boolean): Unit = {
    val range = engine.read { view =>
      val head = view.get(ManifestRows.Head, left.statements.key(Names.base64(source))).get
      val t = get[StageToken](head, "token")
      val prefix = subject(source, t.incarnation) + ManifestWire.indexed(t.id) + "/"
      view.range(KeyRange(ManifestRows.Range, prefix, Some(prefix + ManifestWire.digit(ordinal + 1)), 1, reverse = true)).head
    }.unsafeRunSync()
    val at = ordinal - range.columns.n1 + get[Int](range, "partFirst")
    val raw = get[String](range, "originSource")
    val limit = if (wholePart) "" else s" AND ordinal = $at"
    val table = Names.ManifestChunks.name
    db.command(s"ALTER TABLE $table DELETE WHERE namespace = '${left.namespaceKey}' AND source = '$raw' AND stage = '${range.columns.s1}'$limit SETTINGS mutations_sync = 1")
  }
  def purge(source: String, expected: Incarnation, both: Boolean): Unit = unit { (l, r, service) =>
    l.purgeManifest(source, expected)
    if (both) r.purgeManifest(source, expected)
    val current = service.get
    val next = current.copy(detached = current.detached + expected)
    if (current != next) service.set(next)
  }
  def collectServiceRow(): Boolean = engine.write { view =>
    val state = getCaller(view)
    state.detached.minByOption(_.epoch).exists { retired =>
      set(view, state.copy(rows = state.rows - retired, detached = state.detached - retired))
      true
    }
  }.unsafeRunSync()
  def heldServiceRow(life: Incarnation): Option[String] = engine.read(view => getCaller(view).rows.get(life)).unsafeRunSync()
  def visibleServiceRow(life: Incarnation): Option[String] = engine.read { view =>
    val state = getCaller(view)
    state.rows.get(life).filterNot(_ => state.detached(life))
  }.unsafeRunSync()
}

private[clickhouse] object ClickHouseManifestFixture {
  def storeTime(engine: ClickHouseEngine): Instant = {
    def sample() = engine.read(v => Instant.ofEpochMilli(v.stamp)).unsafeRunSync()
    val before = sample()
    // Leave the returned millisecond before the case starts its next clock-bracketed write.
    val deadline = System.nanoTime() + Duration.ofSeconds(1L).toNanos
    var after = sample()
    while (after == before && System.nanoTime() - deadline < 0L) after = sample()
    assert(after.isAfter(before), "the store clock did not advance")
    before
  }
}
