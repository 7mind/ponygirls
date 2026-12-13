package chronicle.storage.mongodb

import chronicle.{Check, Config, DomainError, EmbeddingLedger, EmbeddingResolution, IndexProfile, IndexProfileCatalog, SessionProjection, Wire}
import ponygirls.mongodb.{Doc, MongoStore, ReadUnit, WriteUnit}
import ponygirls.retrieval.{AdoptedManifest, Adoption, RetrievalError, RetrievalLayout}
import ponygirls.retrieval.mongodb.{MongoManifestLedger, MongoRetrieval, RetrievalLimits}

/** Dark entry on database placement: both adapters use the same runtime and the declaration uses the same
  * catalog as the joined storage. The caller owns `store` and resolves the identity before calling `start`.
  * Neither this entry nor its witness is a serving selector or a proof of process readiness. */
private[mongodb] final class MongoSearchStartup(store: MongoStore, config: Config,
    limits: Limits = Limits.production, seam: UnitSeam = UnitSeam.none) {
  private val catalog = IndexProfileCatalog.current(config)
  val storage: MongoStorage = MongoStorage.withSearchUnits(store, config, catalog, limits, seam,
    MongoSearchUnits.Hooks.none, MongoFilePlacement.Native)

  def start(resolution: EmbeddingResolution, report: String => Unit): MongoSearchStartup.Witness =
    storage.startJoined(resolution, () => MongoRetrieval.prepareCollections(store), report)

  def reopen(resolution: EmbeddingResolution): MongoSearchStartup.Witness =
    storage.reading(MongoSearchStartup.reopenOn(_, resolution, catalog.preferred))
}

private[mongodb] object MongoSearchStartup {
  final case class Witness(adoption: AdoptedManifest, profile: String)

  private val ledger = new MongoManifestLedger(EmbeddingLedger.namespace)
  // One receipt in the Chronicle layout collection, separate from the layout number and from the shared ledger.
  // An adoption by itself, or a historical registry row, is not evidence that joined installation committed.
  private val Receipt = "chronicle-search-installation"
  private val StartFirst = "run joined MongoDB search startup under this embedding identity first"

  /** Snapshot before asking the embedding identity provider. No collections are created, even on a fresh store. */
  def saved(store: MongoStore): Option[AdoptedManifest] = store.read { unit =>
    MongoTransferJournal.guard(unit)
    Layout.held(unit).foreach(Layout.admit)
    ledger.current(unit)
  }

  private def checkProfile(resolution: EmbeddingResolution, profile: IndexProfile): Unit =
    Check(resolution.manifest.space == profile.embedding, "config", "the resolved embedding identity does not match the preferred profile")

  private def keeps(resolution: EmbeddingResolution): Boolean = resolution.decision match {
    case Adoption.Kept(m) => resolution.saved.exists(_.manifest.id == m.id)
    case Adoption.Unverified(m, _) => resolution.saved.exists(_.manifest == m)
    case _: Adoption.Adopted => false
  }

  private def compatible[A](work: => A): A = try work catch {
    case error: RetrievalError if error.code == "config" => throw DomainError("migration-required", error.detail)
  }
  // Use only the adapter's compatibility checks. A successful read does NOT establish that an empty namespace
  // has an explicit rule row; there is no public operation to install or attest that row without a real source.
  private val layouts = Vector(SessionProjection.piecesNamespace, SessionProjection.headsNamespace).map(namespace =>
    new MongoRetrieval(namespace, None, MongoRetrieval.CandidatesPerLeg, None, RetrievalLimits.production, RetrievalLayout.Manifest))
  private def checkLayouts(unit: ReadUnit): Unit = compatible {
    layouts.foreach(index => { index.reads(unit).collectionCheckpoint; () })
  }

  private def receipt(adoption: AdoptedManifest, profile: IndexProfile) = Doc("_id" -> Doc.text(Receipt),
    "manifest" -> Doc.text(Wire.hash(adoption.manifest.json.noSpaces)), "at" -> Doc.instant(adoption.adoptedAt),
    "source" -> Doc.text(adoption.source.toString), "profile" -> Doc.text(profile.profile))

  /** The sole authoritative phase, after guarded idempotent collection preparation. Every change, including the
    * retrieval layout, adoption and receipt, commits with the registry, owner targets and joined admission. */
  def installing[A](unit: WriteUnit, resolution: EmbeddingResolution, profile: IndexProfile)(install: => A): (A, Witness) = {
    MongoTransferJournal.guard(unit)
    Layout.held(unit).foreach(Layout.admit)
    checkProfile(resolution, profile)
    val held = ledger.on(unit)
    Check(held.current == resolution.saved, "conflict", "the manifest ledger changed after identity resolution")
    val decision = resolution.decision
    Check(keeps(resolution) || (decision match {
      case Adoption.Adopted(manifest, replaced) => replaced == resolution.saved.map(_.manifest) && !replaced.exists(_.id == manifest.id)
      case _ => false
    }), "config", "the embedding decision does not follow from the saved adoption")
    compatible(MongoRetrieval.initialize(unit))
    checkLayouts(unit)
    try Adoption.record(held, resolution.saved, decision, resolution.source, unit.now)
    catch { case error: RetrievalError => throw DomainError(error.code, error.detail) }
    val adoption = held.current.filter(_.manifest.id == resolution.manifest.id)
      .getOrElse(throw DomainError("internal", "joined startup did not bind its embedding adoption"))
    val result = install
    val rows = Layout.collection.in(unit)
    val expected = receipt(adoption, profile)
    if (!rows.get(Receipt).contains(expected)) {
      unit.admit(1L, Layout.collection.entries.toLong)
      rows.put(expected)
    }
    result -> Witness(adoption, profile.profile)
  }

  /** Read-only handoff for a caller's own snapshot. No DDL, adoption, queue repair or admission reconciliation.
    * The receipt is historical; a returned witness is not a lease for later work, an exhaustive health check, or
    * evidence of explicit rule binding for either empty namespace. */
  def reopenOn(unit: ReadUnit, resolution: EmbeddingResolution, profile: IndexProfile): Witness = {
    MongoTransferJournal.guard(unit)
    Layout.require(unit)
    checkLayouts(unit)
    checkProfile(resolution, profile)
    val adoption = resolution.saved.filter(_ => keeps(resolution)).filter(ledger.current(unit).contains)
      .getOrElse(throw DomainError("config", StartFirst))
    Check(Layout.collection.in(unit).get(Receipt).contains(receipt(adoption, profile)) &&
      Registry.registering(unit, List(profile)).isEmpty, "config", StartFirst)
    Witness(adoption, profile.profile)
  }
}
