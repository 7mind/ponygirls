package ponygirls.retrieval.mongodb

import java.time.{Duration, Instant}
import java.util.UUID
import org.bson.BsonNull
import ponygirls.mongodb.{Doc, MongoStore, Query, Stored, WriteUnit}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.{ManifestCaller, ManifestCallerRows, ManifestFixture}

private[mongodb] final class MongoStagedFixture(store: MongoStore, profile: RetrievalProfile, window: Int, initial: ManifestCallerRows) extends ManifestFixture {
  import StagedDocuments.*
  import MongoRetrieval.Staged
  private val fixture = UUID.randomUUID().toString
  private val collection = s"test_staged_$fixture"
  private val Root = "caller"
  private val Prefix = "policy/"
  private val Owner = "owner"
  private val documents = PreferenceDocuments(collection, Prefix, TestPreferences.key, initial.allowed)
  private val left = index("left", profile)
  private val right = index("right", profile)
  private def index(side: String, serving: RetrievalProfile): MongoRetrieval = new MongoRetrieval(s"$fixture-$side", Some(serving), window, Some(documents), RetrievalLimits.production, RetrievalLayout.Manifest)
  private def keys(index: MongoRetrieval): StagedKeys = new StagedKeys(index.ns)
  store.direct.ensure(collection, Nil)
  store.write { unit => caller(unit).set(initial) }
  private def caller(unit: WriteUnit): ManifestCaller = new ManifestCaller {
    private val rows = unit.in(collection)
    private def root: Option[Stored] = rows.get(Root).map(Stored(collection, _))
    def get: ManifestCallerRows = root.fold(throw new IllegalStateException("missing fixture authority")) { r =>
      ManifestCallerRows(Fields.nested(r, "authority").map(authority), r.flag("allowed"), r.long("epoch"),
        Fields.documents(r, "rows").map(d => life(d.nested("incarnation")) -> d.text("row")).toMap,
        Fields.documents(r, "detached").map(life).toSet)
    }
    def set(value: ManifestCallerRows): Unit = {
      val policyChanged = !root.exists(r => r.flag("allowed") == value.allowed && r.long("epoch") == value.policyEpoch)
      val docs = if (policyChanged) 2L else 1L
      unit.admit(docs, docs)
      rows.put(row(Root, "authority" -> Doc.optional(value.authority)(authority), "allowed" -> Doc.flag(value.allowed), "epoch" -> Doc.long(value.policyEpoch),
        "rows" -> Doc.array(value.rows.toVector.map((i, text) => Doc("incarnation" -> life(i), "row" -> Doc.text(text)))),
        "detached" -> Doc.array(value.detached.map(life))))
      if (policyChanged) rows.put(row(Prefix + TestPreferences.key(Owner), "choice" -> Doc.flag(value.allowed), "override" -> BsonNull.VALUE,
        "epoch" -> Doc.long(value.policyEpoch)))
    }
  }
  // A range can disappear before its origin. Remember the address while the range is still there
  // so hasPart observes the physical part rather than the parent manifest's reachability.
  private val origins = scala.collection.concurrent.TrieMap.empty[String, String]
  def unit[A](work: (RetrievalUnit, RetrievalUnit, ManifestCaller) => A): A = jointly(right)(work)
  override def withTargetProfile[A](serving: RetrievalProfile)(work: (RetrievalUnit, RetrievalUnit, ManifestCaller) => A): A =
    jointly(index("right", serving))(work)
  private def jointly[A](target: MongoRetrieval)(work: (RetrievalUnit, RetrievalUnit, ManifestCaller) => A): A = store.write { unit =>
    MongoRetrieval.joint(unit, Vector(left, target)) { views =>
      val result = work(views(0), views(1), caller(unit))
      if (unit.wrote) Vector(left, right).foreach { index =>
        val query = StagedKeys.prefix(s"r/${index.ns}/").projected(Doc("origin" -> Doc.int(1)))
        unit.in(Staged).foreach(query) { raw =>
          val range = Stored(Staged, raw)
          origins.put(range.id, range.text("origin"))
        }
      }
      result
    }
  }
  def maxSealSteps(logicalPieces: Int): Int = logicalPieces + 128
  def maxCollectionSteps: Int = 128
  override def storeTime(): Instant = MongoStagedFixture.storeTime(store)
  def descriptionPagePairs: Int = StagedView.PageRows
  override def publishedVectorPagePieces: Int = StagedView.PageRows
  def hasDescriptionPage(token: DescriptionToken, first: Int): Boolean = store.read { unit =>
    val key = new StagedKeys(Keys.base64(token.namespace))
    val rows = unit.in(Staged)
    rows.get(key.description(token)).map(Stored(Staged, _)).exists(m => rows.get(key.page(m.text("root"), first)).nonEmpty)
  }
  def hasPart(token: StageToken, first: Int): Boolean = store.read { unit =>
    val key = new StagedKeys(Keys.base64(token.namespace))
    val rows = unit.in(Staged)
    origins.get(key.range(token.id, first)).exists(origin => rows.get(key.part(origin)).nonEmpty)
  }
  def omitPiece(source: String, ordinal: Int, wholePart: Boolean): Unit = store.write { unit =>
    val k = keys(left)
    val rows = unit.in(Staged)
    val h = rows.get(k.head(source)).map(Stored(Staged, _)).get
    val root = h.text("root")
    val r = rows.first(Query(Doc("_id" -> Doc("$gte" -> Doc.text(k.ranges(root)), "$lte" -> Doc.text(k.range(root, ordinal))))).sorted(Doc("_id" -> Doc.int(-1))))
      .map(Stored(Staged, _)).get
    val origin = r.text("origin")
    val slot = r.int("offset") + ordinal - r.int("first")
    unit.admit(1L, 1L)
    munit.Assertions.assert(rows.delete(if (wholePart) k.part(origin) else k.piece(origin, slot)))
  }
  def purge(source: String, expected: Incarnation, both: Boolean): Unit = unit { (l, r, c) =>
    l.purgeManifest(source, expected)
    if (both) r.purgeManifest(source, expected)
    c.set(c.get.copy(detached = c.get.detached + expected))
  }
  def collectServiceRow(): Boolean = store.write { unit =>
    val c = caller(unit)
    val before = c.get
    before.detached.minByOption(_.epoch).exists { retired =>
      c.set(before.copy(rows = before.rows - retired, detached = before.detached - retired))
      true
    }
  }
  def heldServiceRow(i: Incarnation): Option[String] = store.write(unit => caller(unit).get.rows.get(i))
  def visibleServiceRow(i: Incarnation): Option[String] = store.write { unit =>
    val state = caller(unit).get
    state.rows.get(i).filterNot(_ => state.detached(i))
  }
}

private[mongodb] object MongoStagedFixture {
  def storeTime(store: MongoStore): Instant = {
    def sample() = store.read(_.now)
    val before = sample()
    // Leave the returned millisecond before the case starts its next clock-bracketed write.
    val deadline = System.nanoTime() + Duration.ofSeconds(1L).toNanos
    var after = sample()
    while (after == before && System.nanoTime() - deadline < 0L) after = sample()
    assert(after.isAfter(before), "the store clock did not advance")
    before
  }
}
