package chronicle.storage.mongodb

import chronicle.{Check, Config, DomainError, EmbeddingLedger, EmbeddingResolution, IndexProfile, IndexProfileCatalog, SearchPolicy, SearchUnits, SessionProjection, Wire}
import chronicle.storage.files.RootBinding
import ponygirls.mongodb.{Doc, MongoEndpoint, MongoInventory, MongoLimits, MongoStore, ReadUnit, WriteUnit}
import ponygirls.retrieval.{AdoptedManifest, Adoption, RetrievalError, RetrievalLayout}
import ponygirls.retrieval.mongodb.{MongoManifestHistory, MongoManifestLedger, MongoManifestNamespaceBinding, MongoRetrieval, RetrievalLimits}
import scala.annotation.tailrec
import scala.util.control.NonFatal

/** Dark entry on database placement: both adapters use the same runtime and the declaration uses the same
  * catalog as the joined storage. Bare startup must already have laid out the database. The caller closes this
  * handle and resolves the identity before calling `start`. This is not a selector or a proof of process readiness. */
private[chronicle] final class MongoSearchStartup private (store: MongoStore, endpoint: MongoEndpoint, config: Config,
    limits: Limits, seam: UnitSeam, files: MongoFilePlacement,
    successor: Option[MongoSuccessorSearchPlacement.Authority]) extends AutoCloseable {
  private[mongodb] val catalog = IndexProfileCatalog.current(config)
  val storage: MongoStorage = MongoStorage.withSearchUnits(store, config, catalog, limits, seam,
    MongoSearchUnits.Hooks.none, files)

  def saved(): MongoSearchStartup.Saved = MongoSearchStartup.saved(store)

  /** How a unit is judged to hold the placement this handle serves: the ordinary check for the root it was opened with (or for the
    * database's own bytes), and, for the handle of a checked successor, only that checked successor's own (never the ordinary check's
    * weaker or other reading of it). */
  private val placed: ReadUnit => Unit = successor match {
    case Some(authority) => authority.requirePlacement
    case None => unit => MongoFilePlacement.requirePlacement(unit, MongoFilePlacement.rootOf(files))
  }

  /** What the first serving of a completed import makes of the catalogue where it is absent: the release's, and, for a directory-placed
    * import, the file rows that its placement declares (the Store route's database holds no such collection and is not given one). */
  private val completing: ponygirls.mongodb.Direct => Unit = successor match {
    case Some(_) => direct => { Catalogue.ensure(direct); Catalogue.ensureExternal(direct) }
    case None => Catalogue.ensure
  }

  private def verifyBare(): Unit = {
    val observed = MongoInventory.read(endpoint, store.limits)
    Catalogue.requireBare(observed)
    MongoFilePlacement.rootOf(files).foreach { binding =>
      Catalogue.requireExternal(observed)
      successor match {
        case Some(authority) => authority.requireIncarnation(observed, endpoint)
        case None => MongoFilePlacement.requireSelection(observed.runtime.flatMap(_.uuid).contains(binding.archive))
      }
    }
  }

  def start(resolution: MongoSearchStartup.Resolved, report: String => Unit): MongoSearchStartup.Witness =
    storage.startJoined(resolution, placed, () => verifyBare(), () => MongoRetrieval.prepareCollections(store), report)

  /** The same handle, over the same store and the same bytes, judged as the successor of the transfer that `authority` was derived
    * from (it must name the root this handle serves). The first handle is left to its caller: it holds nothing of its own. */
  private[mongodb] def successorOf(authority: MongoSuccessorSearchPlacement.Authority): MongoSearchStartup = {
    MongoFilePlacement.requireSelection(MongoFilePlacement.rootOf(files).contains(authority.root) && successor.isEmpty)
    new MongoSearchStartup(store, endpoint, config, limits, seam, files, Some(authority))
  }

  /** The store this handle owns: the checked start of an imported archive reads it again before it decides a write. */
  private[mongodb] def held: MongoStore = store

  /** The first serving of a completed import (`MongoSelectedImported`): the joined start for a database whose catalogue is not
    * bare yet. `reconfirm` is the caller's reading of the occurrence, called before the catalogue is completed and again before
    * the installation unit. */
  private[mongodb] def activate(resolution: MongoSearchStartup.Resolved, reconfirm: () => Unit, report: String => Unit): MongoSearchStartup.Witness =
    storage.activateImported(resolution, placed, reconfirm, completing, () => verifyBare(), () => MongoRetrieval.prepareCollections(store), report)

  def reopen(resolution: MongoSearchStartup.Resolved): MongoSearchStartup.Witness =
    storage.reading(confirm(_, resolution))

  private[mongodb] def confirm(unit: ReadUnit, resolution: MongoSearchStartup.Resolved): MongoSearchStartup.Witness =
    MongoSearchStartup.reopenOn(unit, resolution, catalog, MongoFilePlacement.rootOf(files), placed)

  def close(): Unit = store.close()
}

private[chronicle] object MongoSearchStartup {
  final case class Witness(adoption: AdoptedManifest, profile: String, ordinal: Long)

  val BareLayoutRequired = "bare-layout-required"
  val StartBareFirst = "run bare MongoDB startup to lay out Chronicle before joined search startup"

  /** A single endpoint supplies both the runtime and physical catalogue observation. They cannot name different
    * targets. No units are opened here. */
  private[mongodb] def open(endpoint: MongoEndpoint, config: Config, runtime: MongoLimits, limits: Limits = Limits.production,
      seam: UnitSeam = UnitSeam.none): MongoSearchStartup = {
    val store = MongoStore.open(endpoint, runtime, "chronicle-search-startup")
    try on(store, endpoint, config, limits, seam, MongoFilePlacement.Native) catch {
      case NonFatal(error) =>
        try store.close() catch { case NonFatal(close) => error.addSuppressed(close) }
        throw error
    }
  }

  private[mongodb] def on(store: MongoStore, endpoint: MongoEndpoint, config: Config, limits: Limits,
      seam: UnitSeam, files: MongoFilePlacement): MongoSearchStartup =
    new MongoSearchStartup(store, endpoint, config, limits, seam, files, None)

  private final case class Entry(ordinal: Long, adoption: AdoptedManifest)

  /** Carry the native occurrence across the provider call. `EmbeddingResolution` alone contains only its value. */
  final class Saved private[MongoSearchStartup] (private val entry: Option[Entry]) {
    def adoption: Option[AdoptedManifest] = entry.map(_.adoption)
    def resolve(resolution: EmbeddingResolution): Resolved = {
      Check(resolution.saved == adoption, "config", "the embedding resolution is not based on this saved adoption")
      new Resolved(entry, resolution)
    }
  }
  final class Resolved private[MongoSearchStartup] (
      private[MongoSearchStartup] val entry: Option[Entry], private[MongoSearchStartup] val choice: EmbeddingResolution)

  private val ledger = new MongoManifestLedger(EmbeddingLedger.namespace)
  // One receipt in the Chronicle layout collection, separate from the layout number and from the shared ledger.
  // An adoption by itself, or a historical registry row, is not evidence that joined installation committed.
  private val Receipt = "chronicle-search-installation"
  private val FileRoot = "fileRoot"
  private val StartFirst = "run joined MongoDB search startup under this embedding identity first"

  /** Snapshot before asking the embedding identity provider. No collections are created, even on a fresh store. */
  def saved(store: MongoStore): Saved = store.read { unit =>
    MongoTransferJournal.guard(unit)
    Layout.held(unit).foreach(Layout.admit)
    new Saved(latest(unit))
  }

  /** The public history adapter supplies checked occurrences, but only seeks forward. Bracket the last ordinal
    * exponentially, then bisect. Each probe materializes at most one ledger document, and neither phase makes
    * more probes than there are bits in a positive Long. No scan of the history or duplicated namespace codec. */
  private def latest(unit: ReadUnit): Option[Entry] = {
    def next(after: Option[Long]): Option[Entry] = {
      val batch = MongoManifestHistory.seek(unit, ledger, after, 1, MongoStore.DocumentBytes.toLong)
      Check(batch.rows.nonEmpty || !batch.more, "internal", "a manifest adoption could not be read")
      batch.rows.headOption.map(row => Entry(row.ordinal, row.adoption))
    }
    @tailrec def bisect(low: Entry, high: Long): Entry = {
      if (low.ordinal == high) low
      else {
        val probe = low.ordinal + (high - low.ordinal) / 2L
        next(Some(probe)) match {
          case Some(found) => bisect(found, high)
          case None => bisect(low, probe)
        }
      }
    }
    @tailrec def bracket(low: Entry, skip: Long): Entry = {
      val probe = low.ordinal + math.min(skip, Long.MaxValue - low.ordinal)
      next(Some(probe)) match {
        case Some(found) => bracket(found, if (skip == 0L) 1L else skip + math.min(skip, Long.MaxValue - skip))
        case None => bisect(low, probe)
      }
    }
    next(None).map(bracket(_, 0L))
  }

  private[mongodb] def requireBareOn(unit: ReadUnit): Unit = {
    MongoTransferJournal.guard(unit)
    Check(Layout.held(unit).contains(Layout.Number.toString), BareLayoutRequired, StartBareFirst)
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
  private def layouts(profile: IndexProfile): Vector[MongoRetrieval] = {
    def manifest(namespace: String, embedding: Option[ponygirls.retrieval.RetrievalProfile]): MongoRetrieval =
      new MongoRetrieval(namespace, embedding, SearchPolicy.candidatesPerLeg, None, RetrievalLimits.production, RetrievalLayout.Manifest)
    Vector(manifest(SessionProjection.piecesNamespace, Some(SearchUnits.profile(profile))),
      manifest(SessionProjection.headsNamespace, None))
  }

  private def receipt(entry: Entry, profile: IndexProfile, root: Option[RootBinding]) = {
    val row = Doc("_id" -> Doc.text(Receipt), "ordinal" -> Doc.long(entry.ordinal),
      "manifest" -> Doc.text(Wire.hash(entry.adoption.manifest.json.noSpaces)), "at" -> Doc.instant(entry.adoption.adoptedAt),
      "source" -> Doc.text(entry.adoption.source.toString), "profile" -> Doc.text(profile.profile))
    root.fold(row)(binding => row.append(FileRoot, Doc.bytes(binding.encode)))
  }

  // A legacy receipt was written by the native-only entrance. In particular deleting the external binding
  // row cannot turn a zero-session file archive into a native one.
  private[mongodb] def installed(unit: ReadUnit, root: Option[RootBinding]): Boolean =
    Layout.collection.in(unit).get(Receipt).exists { row =>
      MongoFilePlacement.requireSelection(Option(row.get(FileRoot)) == root.map(binding => Doc.bytes(binding.encode)))
      true
    }

  private def deciding(unit: ReadUnit, resolved: Resolved, profile: IndexProfile): Option[Entry] = {
    val resolution = resolved.choice
    checkProfile(resolution, profile)
    val saved = latest(unit)
    Check(saved == resolved.entry, "conflict", "the manifest ledger changed after identity resolution")
    val decision = resolution.decision
    Check(keeps(resolution) || (decision match {
      case Adoption.Adopted(manifest, replaced) => replaced == resolution.saved.map(_.manifest) && !replaced.exists(_.id == manifest.id)
      case _ => false
    }), "config", "the embedding decision does not follow from the saved adoption")
    saved
  }

  private[mongodb] def requireCurrentDecision(unit: ReadUnit, resolved: Resolved, profile: IndexProfile): Unit = {
    deciding(unit, resolved, profile); ()
  }

  /** Every search change, including the rules, adoption and receipt, commits with the registry, owner targets
    * and joined admission. The disk reservation, if selected, must already match this same archive. */
  private[mongodb] def installing[A](unit: WriteUnit, resolved: Resolved, profile: IndexProfile,
      root: Option[RootBinding])(install: => A): (A, Witness) =
    installing(unit, resolved, profile, root, MongoFilePlacement.requirePlacement(_, root))(install)

  /** [[installing]] where the caller names how the unit is judged to hold the placement (a checked successor's own). */
  private[mongodb] def installing[A](unit: WriteUnit, resolved: Resolved, profile: IndexProfile,
      root: Option[RootBinding], placed: ReadUnit => Unit)(install: => A): (A, Witness) = {
    MongoTransferJournal.guard(unit)
    Layout.require(unit)
    placed(unit)
    val _ = installed(unit, root)
    val saved = deciding(unit, resolved, profile)
    val resolution = resolved.choice
    compatible {
      MongoRetrieval.initialize(unit)
      MongoManifestNamespaceBinding.checkOrBind(unit, layouts(profile))
    }
    val entry = resolution.decision match {
      case Adoption.Adopted(manifest, _) =>
        val adopted = try ledger.on(unit).adopt(manifest, resolution.source, unit.now)
        catch { case error: RetrievalError => throw DomainError(error.code, error.detail) }
        // Read the occurrence the shared writer actually appended, not a reconstruction from its payload.
        latest(unit).filter(row => row.adoption == adopted && !saved.contains(row))
          .getOrElse(throw DomainError("internal", "joined startup did not append its embedding adoption"))
      case _ => saved.getOrElse(throw DomainError("internal", "joined startup has no saved adoption to keep"))
    }
    val result = install
    val rows = Layout.collection.in(unit)
    val expected = receipt(entry, profile, root)
    if (!rows.get(Receipt).contains(expected)) {
      unit.admit(1L, Layout.collection.entries.toLong)
      rows.put(expected)
    }
    result -> Witness(entry.adoption, profile.profile, entry.ordinal)
  }

  /** Read-only handoff for a caller's own snapshot, not a lease for later work or an exhaustive health check. */
  private[mongodb] def reopenOn(unit: ReadUnit, resolved: Resolved, catalog: IndexProfileCatalog): Witness =
    reopenOn(unit, resolved, catalog, None)

  private[mongodb] def reopenOn(unit: ReadUnit, resolved: Resolved, catalog: IndexProfileCatalog,
      root: Option[RootBinding]): Witness =
    reopenOn(unit, resolved, catalog, root, MongoFilePlacement.requirePlacement(_, root))

  /** [[reopenOn]] where the caller names how the unit is judged to hold the placement (a checked successor's own). */
  private[mongodb] def reopenOn(unit: ReadUnit, resolved: Resolved, catalog: IndexProfileCatalog,
      root: Option[RootBinding], placed: ReadUnit => Unit): Witness = {
    val profile = catalog.preferred
    MongoTransferJournal.guard(unit)
    Layout.require(unit)
    placed(unit)
    val _ = installed(unit, root)
    compatible(MongoManifestNamespaceBinding.requireBound(unit, layouts(profile)))
    checkProfile(resolved.choice, profile)
    val entry = resolved.entry.filter(_ => keeps(resolved.choice)).filter(latest(unit).contains)
      .getOrElse(throw DomainError("config", StartFirst))
    Check(Layout.collection.in(unit).get(Receipt).contains(receipt(entry, profile, root)) &&
      Registry.registering(unit, catalog.profiles).isEmpty, "config", StartFirst)
    Witness(entry.adoption, profile.profile, entry.ordinal)
  }

  // Read-only observations on the caller's snapshot, for the checked start of a completed Store import
  // (`MongoImportedStoreStart`). None binds, writes, adopts or installs; none replaces what `reopenOn` decides.

  /** The newest adoption of the ledger and its ordinal, as `saved` reads it, in the caller's snapshot. */
  private[mongodb] def newestOn(unit: ReadUnit): Option[(Long, AdoptedManifest)] = latest(unit).map(entry => entry.ordinal -> entry.adoption)

  /** What `saved` answers, in the caller's snapshot, with no layout or guard decision of its own. */
  private[mongodb] def savedOn(unit: ReadUnit): Saved = new Saved(latest(unit))

  /** The joined installation receipt, when this snapshot holds one: the witness it names for `resolved`'s occurrence,
    * or `config` where the receipt is another one. None where no receipt was ever written. Nothing is written. */
  private[mongodb] def installationOn(unit: ReadUnit, resolved: Resolved, profile: IndexProfile): Option[Witness] =
    installationOn(unit, resolved, profile, None)

  /** The same, for the placement the caller selected: a receipt must bind exactly this root (`Some`), or none (`None`). */
  private[mongodb] def installationOn(unit: ReadUnit, resolved: Resolved, profile: IndexProfile, root: Option[RootBinding]): Option[Witness] =
    Layout.collection.in(unit).get(Receipt).map { row =>
      val _ = installed(unit, root)
      val entry = resolved.entry.getOrElse(throw DomainError("config", StartFirst))
      Check(row == receipt(entry, profile, root), "config", StartFirst)
      Witness(entry.adoption, profile.profile, entry.ordinal)
    }

  /** Per namespace of the joined search (the pieces', then the heads'), whether its explicit rule is bound. True: the
    * rule is present and exact (`MongoManifestNamespaceBinding.requireBound`). False: the rule is absent AND the library's
    * own bounded check finds nothing in the namespace that needs one (`collectionCheckpoint` runs it: the layout marker,
    * the sources of the namespace and its staged key families). A rule that is present and different, another layout or an
    * unbound namespace that holds rows is the library's `config` refusal, never an absence. */
  private[mongodb] def rulesOn(unit: ReadUnit, profile: IndexProfile): Vector[(String, Boolean)] = layouts(profile).map { index =>
    val bound = try { MongoManifestNamespaceBinding.requireBound(unit, Vector(index)); true } catch {
      case error: RetrievalError if error.code == "config" =>
        val _ = index.reads(unit).collectionCheckpoint
        false
    }
    index.namespace -> bound
  }
}
