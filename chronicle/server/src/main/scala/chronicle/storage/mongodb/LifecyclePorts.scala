package chronicle.storage.mongodb

import chronicle.{AccessEpochs, ArchiveDeclaration, ArchiveLifecycle, ChronicleAccounts, DeclaredDirectoryRule, DeclaredUsers, DomainError, OwnerTarget,
  PostgresLifecycle, StorageFailure, StorageFailureClass}
import java.time.Clock
import ponygirls.auth.{AccountFailure, ManagedToken}
import ponygirls.auth.mongodb.{MongoAccountLifecycle, MongoAccounts}
import ponygirls.mongodb.WriteUnit
import scala.collection.mutable

/** Archive startup, the imperative account counts, and the archive epochs. Claim order renewal belongs to [[JobPorts]].
  *
  * A start has one phase here, as on ClickHouse: no earlier release wrote this store, so there is nothing for a later
  * phase to complete. */
private[mongodb] trait LifecyclePorts extends ArchiveLifecycle with AccessEpochs with StorageUnits { this: JobPorts =>
  // AccessEpochs. Each reading is a unit that only reads: it waits for no unit that writes.
  def security(): Long = reading(Epochs.security)
  def indexing(): Long = reading(Epochs.indexing)

  def activeImperativeAccounts(): Int = reading(view => MongoAccounts.reading(view, Clock.systemUTC(), ChronicleAccounts.rules)(_.activeImperativeUsers()))
  def imperativeAccountsSealedByAnotherKey(keyId: String): Int = reading(MongoAccountLifecycle.imperativeAccountsSealedByAnotherKey(_, keyId))

  /** The database is laid out as a store of units, a store of another layout is refused before anything of it is
    * made, the collections and their indexes are made where they are missing (several statements, not atomic: what a
    * failed call made stays and the next call uses it), and then the first phase runs, one unit ([[firstPhase]]). Of
    * that unit and a writing unit of another process that are open at once, the one that ends first commits; where
    * that is the other and this one writes too, this one fails `conflict-with-writer`, nothing of it exists, and the
    * start made again reads what the other wrote. `report` gets the fill's line once the unit has committed. */
  def start(declaration: ArchiveDeclaration, report: String => Unit): Unit = {
    direct(_.prepare())
    reading(unit => Layout.held(unit).foreach(Layout.admit))
    direct(Catalogue.ensure)
    prepareAccounts()
    val filled = writing(firstPhase(_, declaration))
    report(ArchiveLifecycle.startFillLine(filled))
  }

  /** The first phase of a start, as far as this storage keeps what the phase works on; it returns the number of jobs
    * whose claim-order values it filled.
    *
    * The shared account installation calls the archive projection after its checks, before changing fingerprints,
    * sessions or tokens. The projection writes only documents that differ. A refusal rolls back the entire phase,
    * including any layout it made; an unchanged declaration with no sessions to sweep moves no head.
    *
    *  1. The layout. A store without the layout's document is laid out: the document with [[Layout.Number]] and both
    *     counters at 0. A store of another number is refused, `migration-required`. A laid-out store that holds no
    *     security counter is refused, `security-state`.
    *  1. The declaration's profiles are registered ([[Registry.registering]]): a space and a profile that the store
    *     does not know are written; one it knows must be described the same, or the start is refused, `config`.
    *  1. The users. The declaration is held to the directory's rule (`config`). Every user the store knows is
    *     disabled, then each declared user is written, in the declaration's order. A declared login that another user
    *     holds at that point, declared or not, is the store's own refusal: a storage failure of the class `Fault`
    *     (state [[LifecyclePorts.LoginHeld]]). Each user whose login, credential or `enabled` differs in the end from
    *     what the store held advances the security epoch by one; a new user and a user written as it was advance
    *     nothing.
    *  1. Active imperative accounts are projected as enabled only while the master switch is on. The shared store
    *     installs configured credentials and sweeps sessions; each session removed advances the security epoch.
    *  1. Every user without a target gets the declaration's preferred profile at epoch 0. No owner is retargeted: a
    *     start under another embedding space is the rule of a second registered space, which is not built on MongoDB.
    *  1. The unit's bound ([[UnitBounds]]). The phase is one unit, which grows with the users of the store and with
    *     its unfinished jobs: it writes two documents and three index entries for a user it did not know (the user,
    *     held by its id and by its login, and the target), one document and two entries for a user that differs, the
    *     counter where a user changed, a document for each profile and each space it registers, three where it lays
    *     the store out, and what the jobs' step writes. A phase beyond a bound is refused here, a storage failure of
    *     the class `UnitTooLarge`. The runtime also counts the account adapter's writes in the same unit. */
  private def firstPhase(unit: WriteUnit, declaration: ArchiveDeclaration): Int = {
    // 1. The layout, before anything else of the store is read.
    val held = Layout.held(unit)
    held.foreach(Layout.admit)
    val laidOut = held.nonEmpty
    if (laidOut) { Epochs.security(unit); () }

    // 2. The registry.
    val profiles = declaration.profiles
    val registered = Registry.registering(unit, profiles.profiles)

    // 3. The users: all disabled, then the declared ones written in their order, over the users as the unit read them.
    val known = Users.all(unit).map(user => user.id -> user).toMap
    val declared = declaration.users
    DeclaredDirectoryRule(declared.map(user => user.id -> user.login))
    val holders = mutable.Map.from(known.valuesIterator.map(user => user.login -> user.id))
    val stated = declared.map { user =>
      if (holders.get(user.login).exists(_ != user.id))
        throw StorageFailure(StorageFailureClass.Fault, Some(LifecyclePorts.LoginHeld), new IllegalStateException("a login is held by one user of the store"))
      known.get(user.id).foreach(was => holders.remove(was.login))
      holders(user.login) = user.id
      StoredUser(user.id, user.login, user.enabled, user.admin, user.credential)
    }
    val accountsEnabled = declaration.accountsEnabled
    val active = if (accountsEnabled) MongoAccountLifecycle.activeProjections(unit).map { projection =>
      val previous = known.getOrElse(projection.id, throw DomainError("internal", "active imperative account without a user row"))
      previous.copy(enabled = true, credential = projection.passwordHash)
    } else Vector.empty
    val named = (stated.iterator ++ active.iterator).map(_.id).toSet
    // The declared users first and in their order: the order in which each login was found free.
    val users = stated ++ active ++ known.valuesIterator.filterNot(user => named(user.id)).map(_.copy(enabled = false))
    val differing = users.filterNot(user => known.get(user.id).contains(user))
    val changes = differing.count(user => known.get(user.id).exists(user.changes))

    val directory = DeclaredUsers.directoryOf(declared)
    val managed = declaration.tokens.map(token => ManagedToken(token.id.toString, token.owner, token.hash, token.name,
      ChronicleAccounts.stored(token.scopes, token.operateJobs))).toVector

    // 5. The targets.
    val targets = Targets.all(unit)
    val preferred = OwnerTarget(profiles.preferred.profile, 0L)
    val untargeted = users.map(_.id).filterNot(targets.contains)

    // 6. The jobs' step as it is decided, and the unit's bound over every document that the phase writes.
    val jobs = startJobs(unit)
    val written = (if (laidOut) Vector.empty else LifecyclePorts.laying) ++ registered.map(_._1) ++ differing.map(_ => Users.collection) ++
      (if (changes > 0) Vector(Epochs.collection) else Vector.empty) ++ untargeted.map(_ => Targets.collection)
    limits.unit.admit(jobs.documents + written.size, jobs.indexEntries + written.map(_.entries.toLong).sum)

    unit.admit(jobs.documents + written.size, jobs.indexEntries + written.map(_.entries.toLong).sum)
    def project(): Unit = {
      jobs.write(unit)
      if (!laidOut) {
        Layout.write(unit)
        Epochs.lay(unit)
      }
      registered.foreach((collection, document) => collection.in(unit).insert(document))
      differing.foreach(user => Users.put(unit, known.get(user.id), user))
      Epochs.secure(unit, changes)
      untargeted.foreach(owner => Targets.put(unit, owner, preferred))
    }
    try {
      MongoAccounts.initializeLayout(unit)
      MongoAccounts.writing(unit, Clock.systemUTC(), identity, ChronicleAccounts.rules, MongoAccountUnits.effects(unit, () => project()))(
        _.install(accountsEnabled, directory, directory.users, Some(managed)))
    } catch { case failure: AccountFailure => throw DomainError(failure.code, PostgresLifecycle.installationRefused) }
    jobs.filled
  }
}
private[mongodb] object LifecyclePorts {
  /** The collections of the start and the epochs. */
  val collections: Vector[Collection] = Vector(Layout.collection, Epochs.collection, Users.collection, Targets.collection, Registry.profiles, Registry.spaces)
  /** The collections of the documents that laying a store out writes: the layout's and the two counters. */
  private val laying: Vector[Collection] = Vector(Layout.collection, Epochs.collection, Epochs.collection)
  /** The state of the store's refusal of a login that another user holds. */
  val LoginHeld = "login-held"
}
