package chronicle.storage.mongodb

import chronicle.{AccessEpochs, AccountAdmission, ArchiveDeclaration, ArchiveLifecycle, ChronicleAccounts, DeclaredDirectoryRule, DeclaredUsers, DomainError, EmbeddingSpaceChange, OwnerTarget,
  PostgresLifecycle, StorageFailure, StorageFailureClass}
import java.time.{Clock, Instant}
import ponygirls.auth.{AccountFailure, ManagedToken}
import ponygirls.auth.mongodb.{MongoAccountLifecycle, MongoAccounts}
import ponygirls.mongodb.{ReadUnit, WriteUnit}
import scala.collection.mutable

/** Archive startup, the imperative account counts, and the archive epochs. Claim order renewal belongs to [[JobPorts]].
  *
  * Account installation is atomic; the independent queue repair resumes in batches. */
private[mongodb] trait LifecyclePorts(installation: UnitSeam) extends ArchiveLifecycle with AccessEpochs with StorageUnits { this: JobPorts =>
  // AccessEpochs. Each reading is a unit that only reads: it waits for no unit that writes.
  def security(): Long = reading(Epochs.security)
  def indexing(): Long = reading(Epochs.indexing)

  def activeImperativeAccounts(): Int = reading(view => MongoAccounts.reading(view, Clock.systemUTC(), ChronicleAccounts.rules)(_.activeImperativeUsers()))
  def imperativeAccountsSealedByAnotherKey(keyId: String): Int = reading(MongoAccountLifecycle.imperativeAccountsSealedByAnotherKey(_, keyId))

  /** Prepare the catalogue, install and retarget in one ordinary, unnamed writer, then repair the queue. Layout
    * preparation is idempotent. Queue repair only writes missing values and ends obsolete jobs with their cleanup
    * cursor; an interrupted start runs the scan again and leaves repaired jobs alone. */
  def start(declaration: ArchiveDeclaration, report: String => Unit): Unit = {
    reading(MongoTransferJournal.guard)
    direct(_.prepare())
    reading(unit => Layout.held(unit).foreach(Layout.admit))
    direct(Catalogue.ensure)
    prepareAccounts()
    val (at, changed) = searchAdmission match {
      case None => writing(installation.archiveInstallation(install(_, declaration)))
      case Some(admission) => AccountAdmission.boundary {
        writing(installation.archiveInstallation(unit => admission.installing(unit)(install(unit, declaration))))
      }
    }
    finishStart(at, changed, report)
  }

  /** The bare archive must already make this a non-pristine target; a reservation cannot win while its nonempty
    * layout and committed head remain. The joined DDL is never the operation that takes a pristine target. */
  private[mongodb] def startJoined(resolution: MongoSearchStartup.Resolved, placed: ReadUnit => Unit, verifyBare: () => Unit,
      prepareRetrieval: () => Unit, report: String => Unit): MongoSearchStartup.Witness = {
    val admission = searchAdmission.getOrElse(throw DomainError("config", "joined MongoDB search is not attached"))
    val declaration = ArchiveDeclaration.of(deployment, executable)
    val root = MongoFilePlacement.rootOf(files)
    reading { unit =>
      MongoSearchStartup.requireBareOn(unit)
      placed(unit)
      val _ = MongoSearchStartup.installed(unit, root)
    }
    // The archive is laid out: what an earlier release's bare start could not make is made before the strict check.
    direct(Catalogue.ensureAdded)
    direct(_ => verifyBare())
    direct(Catalogue.ensureJoined)
    direct(_ => prepareRetrieval())
    val ((at, changed), witness) = writing(installation.archiveInstallation { unit =>
      MongoSearchStartup.installing(unit, resolution, executable.preferred, root, placed) {
        AccountAdmission.boundary(admission.installing(unit)(install(unit, declaration)))
      }
    })
    finishStart(at, changed, report)
    witness
  }

  /** The first serving of a completed import: `startJoined` requires the whole bare catalogue, which an import leaves incomplete
    * (it wrote no search content and not every collection of the release). The caller reads the occurrence again; then the
    * collections that are absent are made (statements that leave what exists as it is), the occurrence is read again, and the
    * joined start follows with its own guard, ledger and receipt checks inside its unit. Nothing is made by the caller's
    * strict entrances. An interruption leaves collections that the next call finds and keeps. */
  private[mongodb] def activateImported(resolution: MongoSearchStartup.Resolved, placed: ReadUnit => Unit, reconfirm: () => Unit,
      catalogue: ponygirls.mongodb.Direct => Unit, verifyBare: () => Unit, prepareRetrieval: () => Unit, report: String => Unit): MongoSearchStartup.Witness = {
    reconfirm()
    reading(MongoTransferJournal.guard)
    direct(catalogue)
    prepareAccounts()
    reconfirm()
    startJoined(resolution, placed, verifyBare, prepareRetrieval, report)
  }

  private def finishStart(at: Instant, changed: Option[EmbeddingSpaceChange.Record], report: String => Unit): Unit = {
    installation.archiveInstalled()
    report(ArchiveLifecycle.startFillLine(startJobs(at)))
    changed.foreach(record => report(record.line))
  }

  /** The shared installation and the projection must agree in every snapshot: an older process reads `ch_users`
    * to authorize sharing and to gate tokens, even when its own declaration still enables a removed owner. The
    * projection must therefore enable/disable its owners in the installation transaction and create targets for new
    * owners before readers can see them enabled. The registry and any owner retarget are in that same commit. */
  private def install(unit: WriteUnit, declaration: ArchiveDeclaration): (Instant, Option[EmbeddingSpaceChange.Record]) = {
    // 1. The layout, before anything else of the store is read.
    val held = Layout.held(unit)
    held.foreach(Layout.admit)
    val laidOut = held.nonEmpty
    if (laidOut) { Epochs.security(unit); () }

    // 2. The registry.
    val profiles = declaration.profiles
    val registered = Registry.registering(unit, profiles.profiles)

    val declared = declaration.users
    DeclaredDirectoryRule(declared.map(user => user.id -> user.login))
    val accountsEnabled = declaration.accountsEnabled
    val directory = DeclaredUsers.directoryOf(declared)
    val managed = declaration.tokens.map(token => ManagedToken(token.id.toString, token.owner, token.hash, token.name,
      ChronicleAccounts.stored(token.scopes, token.operateJobs))).toVector
    val writes = new AccountWrites(unit, limits.unit)

    var projection = Option.empty[(Map[String, OwnerTarget], JobWrites)]
    def project(): Unit = {
      // The shared installation has ruled out imperative name collisions before judging retained projection logins.
      val known = Users.all(unit).map(user => user.id -> user).toMap
      val holders = mutable.Map.from(known.valuesIterator.map(user => user.login -> user.id))
      val stated = declared.map { user =>
        if (holders.get(user.login).exists(_ != user.id))
          throw StorageFailure(StorageFailureClass.Fault, Some(LifecyclePorts.LoginHeld), new IllegalStateException("a login is held by one user of the store"))
        known.get(user.id).foreach(was => holders.remove(was.login))
        holders(user.login) = user.id
        StoredUser(user.id, user.login, user.enabled, user.admin, user.credential)
      }
      val active = if (accountsEnabled) MongoAccountLifecycle.activeProjections(unit).map { projection =>
        val previous = known.getOrElse(projection.id, throw DomainError("internal", "active imperative account without a user row"))
        previous.copy(enabled = true, credential = projection.passwordHash)
      } else Vector.empty
      val named = (stated.iterator ++ active.iterator).map(_.id).toSet
      val users = stated ++ active ++ known.valuesIterator.filterNot(user => named(user.id)).map(_.copy(enabled = false))
      val differing = users.filterNot(user => known.get(user.id).contains(user))
      val changes = differing.count(user => known.get(user.id).exists(user.changes))
      val targets = Targets.all(unit)
      val preferred = OwnerTarget(profiles.preferred.profile, 0L)
      val untargeted = users.map(_.id).filterNot(targets.contains)
      val written = (if (laidOut) Vector.empty else LifecyclePorts.laying) ++ differing.map(_ => Users.collection) ++
        (if (changes > 0) Vector(Epochs.collection) else Vector.empty)
      val changingLogins = differing.count(user => known.get(user.id).exists(_.login != user.login))
      writes.admit(written.size, written.map(_.entries.toLong).sum + changingLogins)
      // Account installation may end sessions after this hook. The Chronicle layout, projection and security counter
      // must be present for those effects, but target/job writes wait for every admission in this unit.
      if (!laidOut) {
        Layout.write(unit)
        Epochs.lay(unit)
      }
      differing.foreach(user => Users.put(unit, known.get(user.id), user))
      Epochs.secure(unit, changes)
      val deferred = registered.map(_._1) ++ untargeted.map(_ => Targets.collection)
      val planned = JobWrites(deferred.size, deferred.iterator.map(_.entries.toLong).sum, write => {
        registered.foreach((collection, document) => collection.in(write).insert(document))
        untargeted.foreach(owner => Targets.put(write, owner, preferred))
      })
      projection = Some((targets ++ untargeted.map(_ -> preferred)) -> planned)
    }
    try {
      MongoAccounts.initializeLayout(unit)
      def accounts(): Unit = MongoAccounts.writing(unit, Clock.systemUTC(), identity, ChronicleAccounts.rules, writes.effects(() => project()))(
        _.install(accountsEnabled, directory, directory.users, Some(managed)))
      // A token's declared entries cover its new keys. The journal charges the actual union, including the
      // removed digest on a rotation. Admit deferred writes outside that scope so their credit cannot mask it.
      if (managed.nonEmpty) unit.attempt(accounts())(PartialFunction.empty)
      else accounts()
    } catch { case failure: AccountFailure => throw DomainError(failure.code, PostgresLifecycle.installationRefused) }
    val (targets, writeProjection) = projection.getOrElse(throw DomainError("internal", "account installation did not project the directory"))
    writes.admit(writeProjection.documents, writeProjection.indexEntries)
    val changed = EmbeddingSpaceRetarget.plan(unit, writes, profiles, targets, limits.jobs.checkpoints.superseded)
    writeProjection.write(unit)
    changed.foreach((_, write) => write(unit))
    unit.now -> changed.map(_._1).orElse(SpaceChanges.latest(unit))
  }
}
private[mongodb] object LifecyclePorts {
  /** The collections of the start and the epochs. */
  val collections: Vector[Collection] = Vector(Layout.collection, Epochs.collection, Users.collection, Targets.collection, Registry.profiles, Registry.spaces,
    ContinuedRuns.collection, SpaceChanges.collection)
  /** The collections of the documents that laying a store out writes: the layout's and the two counters. */
  private val laying: Vector[Collection] = Vector(Layout.collection, Epochs.collection, Epochs.collection)
  /** The state of the store's refusal of a login that another user holds. */
  val LoginHeld = "login-held"
}
