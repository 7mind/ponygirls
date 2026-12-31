package chronicle.storage.memory

import chronicle.*
import chronicle.AccountAdmission.Fact

import chronicle.api.{GroupsResult,MassRetryPlan,MassRetryResult,ReindexStatusResult,Result,RetryFailedPlan,RetryFailedResult}
import java.nio.file.Files
import java.time.Clock
import java.util.UUID
import scala.collection.mutable
import ponygirls.auth.{AccountCredential,AccountEffects,AccountFailure,AccountGrant,AccountIssued,AccountLogin,AccountOrigin,AccountReads,AccountSession,AccountSessions,AccountStore,AccountToken,AccountUser,
  DeclaredDirectory,Derived,IdentityHistory,ImperativeAccounts,ImperativePolicy,ImperativeSettings,IndexingChoice,IndexingPolicy,IndexingPreference,IndexingPreferences,IndexingService,LifecycleRecord,ManagedToken,MemoryAccountLifecycle,MemoryAccountRows,
  Secrets,TotpVault}

/** The account units of the in-memory archive ([[AccountUnits]]), and the accounts' part of its start. It holds the
  * rows of the shared account library in memory (`MemoryAccountRows`: the sessions, the tokens, the fingerprints of
  * the declared directory, the imperative accounts) on the archive's clock, and runs every use of them under the
  * archive's one lock. The projection of the directory, the security epoch and the owners' targets are the archive's
  * ([[MemoryAccountUnits.Archive]]): one state for every port of the archive.
  *
  * How the port's guarantees are kept here. It serialises every unit: one unit at a time, under the archive's lock,
  * whatever the unit takes, as every in-memory store of this repository does. So a unit that takes no mutation mutex
  * waits for a unit that holds one, as it waits for any other unit: the port promises that two units which take one
  * owner's mutex never overlap, and nothing of the progress of a unit that does not take it. Beyond the lock there
  * is nothing to share, to take or to wait for, and no unit is refused for another writer. A unit that may write
  * keeps what the library's rows and the archive held before it and puts both back when its work throws. The
  * library's store of a unit is `MemoryAccountRows.store` under Chronicle's rules, told to advance the security
  * epoch for each session the unit removes, as PostgreSQL's triggers do. A user row that a write changes advances it
  * too; a new row does not.
  *
  * An activation that is refused for an id or a login that a row holds ends its unit, whether or not the work
  * catches the refusal, as the failed statement behind it ends PostgreSQL's transaction: a later use of the unit's
  * view by that work is refused ([[MemoryAccountUnits.ended]]), nothing of the unit is kept, and the unit's call
  * throws: what the work threw, or, when the work caught the refusal and returned, the store's failure
  * ([[MemoryAccountUnits.unkept]]), of the class of PostgreSQL's for a unit that the server has marked failed (the
  * owner's decision Q397).
  *
  * No unit inside a unit, which the port does not offer ([[AccountUnits]], ''No unit inside a unit''). A unit that
  * the work of an open unit begins is refused ([[MemoryAccountUnits.nested]]), whichever the two are: a unit that
  * may write, one that only reads, the accounts' part of a start, the count of the imperative accounts or an epoch
  * read. PostgreSQL instead runs the read as a transaction of its own, which reads what ended units wrote.
  * A separate archive call is refused inside a write, so it cannot return unfinished rows. What the library tells
  * of a unit (`installing`, each session's end) runs inside the unit that raised it and begins none.
  *
  * A view of a unit is the unit's ([[AccountUnits]], ''The views of a unit''): once the unit has ended, because its
  * work returned or threw or because an activation of it was refused, every member of the view is refused
  * ([[MemoryAccountUnits.ended]]), and so is the library's store that the view gave while the unit was open, with
  * the sessions that store gave: a store or sessions taken before a refused activation fail after it, as they do on
  * PostgreSQL. The reads of a unit that only reads and the imperative core are the library's own objects and ask
  * nothing: the core reaches the unit through the sessions it is given, which ask.
  *
  * Chronicle's indexing preferences are the archive's own: the unit writes the same rows the claims and reads
  * judge by, with both archive epochs advancing when effective indexing changes.
  *
  * '''The owner's mutations''' ([[OwnerMutations]]) are units of the same kind, over the same rows and under the
  * same lock, so this class is the archive's side of both ports: a unit of an owner's mutations is an account unit
  * with the owner's part (`Owning`), run by the one `unit` that runs every unit that may write, refused inside an
  * open unit and refused after its end as any other. How that port's guarantees are kept here. One unit at a time:
  * two units of one owner never overlap, and the mutex has nothing to take. Like every account write, it saves the
  * archive and the library's rows and puts them back when its work throws. A step that the work attempts keeps the
  * same at its own start, and the library's rows by a
  * unit of the rows inside the unit's: for a refusal that the work named both are put back, and the unit goes on
  * with what it held before the step. Every failure by which a step ended, and which that step's refusal did not
  * take, is remembered for the step directly around that step, however many there are. That step may end by this
  * very failure in turn: as its own named refusal, which forgets the failure (the step is then undone whole, the
  * failed step with it, and the unit goes on, as it does when a savepoint around a savepoint is rolled back to), or
  * without naming it, which remembers it for the step around that one. In every other case no step can take the
  * failure any more: when the step around returns, when it ends by another failure, whether it names that one or
  * not, and when there is no step around. A step is around another while its own work runs: a step that the
  * refusal of a step begins has that step around it no longer, and a step beside the failed one never was around
  * it. A refusal is asked once whether it takes a failure, as PostgreSQL's adapter asks it; one that fails when it
  * is asked has not taken it. A failure that no step can take any more has ended the unit, whether or not the
  * work catches it or names it later, as a refused activation ends it: a later use of the unit's view by that
  * work is refused ([[MemoryAccountUnits.ended]]), the unit's call raises the first failure that is still
  * remembered, by whatever path the work returns, or what the work threw, and nothing of the unit is kept.
  * (PostgreSQL's adapter keeps of such a unit what its transaction held when the work returned: the port promises
  * nothing of it.) The receipts, the groups and the invitations are the archive's rows
  * (MemoryOwnerRows), the operations on an owner's jobs and sources the archive's own. The units that only read
  * are units too: one state for all that one of them reads, as under the lock there is no other. */
final class MemoryAccountUnits(archive: MemoryAccountUnits.Archive,clock: Clock) extends AccountUnits with OwnerMutations {
  import MemoryAccountUnits.*
  private val rows=new MemoryAccountRows(clock)
  private def users: mutable.LinkedHashMap[String,User] = archive.users
  private enum OpenUnit { case Read, Write }
  /** The open unit, if any. Read and written under the archive's lock. */
  private var open=Option.empty[OpenUnit]
  private[memory] def refuseArchiveCallDuringWrite(): Unit =
    if(open.contains(OpenUnit.Write)) throw new IllegalStateException(nested)
  /** One unit at a time, and none inside another: every kind of unit runs through here (a unit that may write, one
    * that only reads, the accounts' part of a start, the count of the imperative accounts). Under the archive's lock
    * a unit of another thread waits for the open one; the lock is reentrant, so a unit that the open unit's own
    * thread begins would run inside it, and is refused instead ([[MemoryAccountUnits.nested]]). The refusal leaves
    * the open unit open; a unit is no longer open once its work returned or threw. */
  private def alone[A](kind: OpenUnit)(unit: => A): A = archive.locked {
    if(open.nonEmpty) throw new IllegalStateException(nested)
    open=Some(kind)
    try unit finally open=None
  }
  private def reading[A](work: => A): A = alone(OpenUnit.Read)(work)
  private def writing[A](work: => A): A = alone(OpenUnit.Write)(work)
  /** What the library is told in a unit: each session the unit removes advances the security epoch. */
  private def effects(installation: () => Unit): AccountEffects = new AccountEffects {
    def installing(): Unit = installation()
    def sessionEnded(owner: String,sessionId: String): Unit = archive.secured()
  }
  private def changed(id: String,written: User): Unit = { users.get(id).foreach(known => if(known!=written) archive.secured()); users(id)=written }
  private class Reading extends AccountReading {
    /** Whether the unit of this view has ended. Every member of the view asks it first: a view of a unit that has
      * ended is refused ([[MemoryAccountUnits.ended]]). */
    private var over=false
    def end(): Unit = over=true
    protected def live(): Unit = if(over) throw new IllegalStateException(ended)
    def accounts: AccountReads = { live(); rows.reads(ChronicleAccounts.rules) }
    def enabled(user: String): Boolean = { live(); users.get(user).exists(_.enabled) }
    def login(user: String): Option[String] = { live(); users.get(user).filter(_.enabled).map(_.login) }
    def credential(user: String): Option[String] = { live(); users.get(user).filter(_.enabled).map(_.credential) }
  }
  private class Writing(preferenceWritten: () => Unit,fact: Fact => Unit) extends Reading with AccountUnit {
    /** Whether an activation of this unit was refused: such a refusal ends the unit, whatever its work then does. */
    var refused=false
    /** The first failure that is remembered of those by which a step of this unit ended and which no step took as
      * its named refusal (OwnerUnit.attempt; `Owning.remembered`): while there is one when the unit's work returns,
      * the unit has failed by it. None in a unit that attempts no step. */
    def unnamed: Option[Throwable] = None
    // A serving unit installs nothing: its library's store tells of the sessions it removes alone.
    private val store: AccountStore = new UnitStore(rows.store(identity,ChronicleAccounts.rules,effects(() => ())),() => archive.indexingPreferences,() => live(),preferenceWritten)
    override def accounts: AccountStore = { live(); store }
    // One unit at a time: a shared row, a taken row and the mutex have nothing to take.
    def shared(user: String): Boolean = enabled(user)
    def mutex(owner: String): Unit = live()
    def sharedActor(user: String): Boolean = enabled(user)
    def taken(user: String): Option[String] = { live(); users.get(user).map(_.credential) }
    def activated(user: String,login: String,credential: String): Unit = {
      live()
      if(users.contains(user) || users.exists(_._2.login==login)) { refused=true; end(); throw AccountFailure("username-unavailable") }
      users(user)=User(login,true,credential)
      archive.targeted(user)
      fact(Fact.Enabled(user,true))
    }
    def updated(user: String,credential: String,enabled: Boolean): Boolean = {
      live()
      users.get(user).exists { known =>
        changed(user,known.copy(credential=credential,enabled=enabled))
        if(known.enabled!=enabled) fact(Fact.Enabled(user,enabled))
        true
      }
    }
    def retained(name: String): Boolean = { live(); users.exists((id,row) => ImperativePolicy.fold(id)==name || ImperativePolicy.fold(row.login)==name) }
  }
  /** The unit of one owner's mutations ([[OwnerUnit]]): the account unit with the owner's part, over the archive's
    * rows of receipts, groups and invitations and its operations on the owner's jobs and sources. Every member asks
    * first whether the unit has ended, as the account unit's do. */
  private final class Owning(owner: String,pending: PiecesPurge.Pending) extends Writing(() => (),pending.add) with OwnerUnit {
    private def owned: MemoryOwnerRows = { live(); archive.owned }
    def receipted(request: UUID,digest: String,token: Option[UUID])(execute: => Result): Receipted = owned.receipt(owner,request) match {
      case Some(stored) => OwnerMutations.bound(stored.digest,digest); Receipted(stored.answered,true,stored.token)
      case None =>
        val response=execute
        owned.record(owner,request,digest,response,token)
        Receipted(response,false,token)
    }
    /** How many steps of this unit are open, one inside another: a step is open while its own work runs, and no
      * longer when its refusal is asked. The depth of a step is their number while it is open: 1 for a step with
      * none around it. */
    private var steps=0
    /** The failures by which steps of this unit ended and which their refusals did not take, each with the depth of
      * the step that may still take it: the open step directly around the step that last ended by it. 0: no step
      * can take it any more, and the unit has ended. In the order in which each last ended a step. */
    private var remembered=Vector.empty[(Throwable,Int)]
    override def unnamed: Option[Throwable] = remembered.headOption.map(_._1)
    /** What the step may change is kept at its start: the archive's own state, and the library's rows by a unit of
      * the rows inside the unit's, which undoes them when the step throws. A step that throws is undone whole: the
      * archive's state is put back too, before its refusal is asked. For a refusal that takes the failure the unit
      * then goes on; any other failure passes on. What is remembered of the failures follows when the step has
      * ended (`closed`). */
    def attempt[A](step: => A)(refusal: PartialFunction[Throwable,A]): A = {
      live()
      steps+=1
      val depth=steps
      val checkpoint=pending.checkpoint
      val outcome=try Right(archive.atomic(rows.unit(step))) catch { case failure: Throwable =>
        pending.rollback(checkpoint)
        Left(failure)
      }
      steps-=1
      outcome match {
        case Right(answer) => closed(depth,None,false); answer
        case Left(failure) =>
          // The refusal is asked once whether it takes the failure: one that fails when it is asked has not taken it.
          val named=try refusal.isDefinedAt(failure) catch { case asking: Throwable => closed(depth,Some(failure),false); throw asking }
          closed(depth,Some(failure),named)
          if(named) refusal(failure) else throw failure
      }
    }
    /** The step at `depth` has ended: by returning, or by `failure`, which its refusal took (`named`) or did not.
      * Of the failures that this step could still take, the one it ended by is remembered no longer as it was: its
      * refusal took it, or it is this step's own failure now. Every other one can be taken by no step any more. A
      * failure that this step ended by and did not name is remembered for the step directly around it, or, where
      * there is none, as one that no step can take. Such a failure has ended the unit. */
    private def closed(depth: Int,failure: Option[Throwable],named: Boolean): Unit = {
      remembered=remembered.flatMap { (known,at) =>
        if(at!=depth) Some((known,at))
        else if(failure.exists(_ eq known)) None
        else Some((known,0))
      }
      if(!named) failure.foreach(own => remembered:+=((own,depth-1)))
      if(remembered.exists(_._2==0)) end()
    }
    def memberships(user: String): Int = owned.memberships(user)
    def created(group: UUID,name: String): Unit = {
      owned.create(group,owner,name)
      pending.add(Fact.Membership(owner,group,true))
    }
    // One unit at a time: a group and an invitation that a unit takes have nothing to take.
    def held(group: UUID): Boolean = owns(group)
    def owns(group: UUID): Boolean = owned.owner(group).contains(owner)
    def members(group: UUID): Int = owned.membersOf(group)
    def invitations(group: UUID): Int = owned.invitationsTo(group)
    def invited(invitation: UUID,group: UUID,target: String): Unit = owned.invite(invitation,group,target)
    def invitation(invitation: UUID): Option[UUID] = owned.invitation(invitation,owner)
    def accepted(invitation: UUID,group: UUID): Unit = {
      if(owned.accept(invitation,group,owner)) pending.add(Fact.Membership(owner,group,true))
    }
    def removed(group: UUID,user: String): Unit = {
      if(owned.remove(group,user)) pending.add(Fact.Membership(user,group,false))
    }
    def deleted(group: UUID): Unit = owned.delete(group).foreach(user => pending.add(Fact.Membership(user,group,false)))
    def retryJob(job: UUID): Unit = { live(); archive.retryJob(owner,job) }
    def retryFailed(request: UUID,targetProfile: String,selectionHash: String,confirm: Boolean): RetryFailedResult = { live(); archive.retryFailed(owner,request,targetProfile,selectionHash,confirm) }
    def massRetry(request: UUID,targetProfile: String,selectionHash: String,confirm: Boolean): MassRetryResult = { live(); archive.massRetry(owner,request,targetProfile,selectionHash,confirm) }
    def reindex(request: UUID,targetProfile: String,selectionHash: String,confirm: Boolean): OwnerReindexOutcome = { live(); archive.reindex(owner,request,targetProfile,selectionHash,confirm) }
    def profileSwitch(request: OwnerProfileSwitch.Apply): Unit = { live(); archive.profileSwitch(owner,request) }
    def purge(source: UUID): Boolean = {
      live()
      archive.purge(owner,source) && { pending.purge(source); true }
    }
  }
  /** The account library saves its rows inside the same archive unit. */
  private def keeping[A](work: => A): A = archive.atomic(rows.unit(work))
  private def complete[U <: Writing,A](view: U)(work: U => A): A =
    try {
      val answer=work(view)
      view.unnamed.foreach(failure => throw failure)
      if(view.refused) throw StorageFailure(StorageFailureClass.Fault,None,new IllegalStateException(unkept))
      answer
    } finally view.end()
  private def serving[A](work: PiecesPurge.Pending => A): A = AccountAdmission.boundary {
    writing(keeping(archive.writeOwner(work)))
  }
  def write[A](work: AccountUnit => A): A = serving(pending => complete(new Writing(() => (),pending.add))(work))
  /** Open the joined scope inside both undo scopes, and check/close the account view before the joined scope exits. */
  private[memory] def joined[S,A](scope: (S => A) => A)(refresh: S => Unit,fact: (S,Fact) => Unit)(work: (AccountUnit,S) => A): A = writing {
    keeping(scope(state => complete(new Writing(() => refresh(state),value => fact(state,value)))(view => work(view,state))))
  }
  def read[A](work: AccountReading => A): A = reading { val view=new Reading; try work(view) finally view.end() }

  // OwnerMutations: a unit of an owner's mutations, and the units that only read beside them.
  def mutate[A](owner: String)(work: OwnerUnit => A): A = serving(pending => complete(new Owning(owner,pending)) { view => view.mutex(owner); work(view) })
  /** A unit that only reads in which the caller's credential is judged first, by the unit's reading of the accounts. */
  private def judging[A](judged: AccountReading => Unit)(read: => A): A = reading { val view=new Reading; try { judged(view); read } finally view.end() }
  def groups(user: String): GroupsResult = reading(archive.owned.listed(user))
  def receipt(owner: String,request: UUID): Result = reading(archive.owned.receipt(owner,request).fold(throw OwnerMutations.noReceipt)(_.answered))
  def retryFailedPlan(owner: String): RetryFailedPlan = reading(archive.retryFailedPlan(owner))
  def massRetryPlan(owner: String)(judged: AccountReading => Unit): MassRetryPlan = judging(judged)(archive.massRetryPlan(owner))
  def reindexPlan(owner: String)(judged: AccountReading => Unit): OwnerReindexPreview = judging(judged)(archive.reindexPlan(owner))
  def profileSwitchPlan(owner: String)(judged: AccountReading => Unit): OwnerProfileSwitch.Preview = judging(judged)(archive.profileSwitchPlan(owner))
  def reindexStatus(owner: String,request: UUID)(judged: AccountReading => Unit): ReindexStatusResult = judging(judged)(archive.reindexStatus(owner,request))

  /** The accounts' part of a start's first phase, inside the phase and under the archive's lock: `phase` as one
    * unit, with the library's rows as it found them when it throws. The archive puts back what is its own. A start
    * that the work of an open unit begins is refused here, before its phase changed anything. */
  def phase[A](work: => A): A = writing(archive.atomic(rows.unit(work)))
  /** A start's installation of the declared users and of the configured tokens, the library's, as
    * PostgresLifecycle makes it: the switch of the imperative accounts and the tokens are read here, before a user
    * is written; the installation refuses what it refuses with the start's one text; in its `installing` the
    * projection is written (every user disabled, then each declared user written, then, while the imperative
    * accounts are on, each active one enabled again with its own credential); each session it removes advances the
    * security epoch. A login that a user no longer declared holds is the store's own refusal, as the table's unique
    * login is PostgreSQL's. */
  def install(declared: List[DeclaredUser],accountsEnabled: => Boolean,tokens: => List[ConfiguredToken]): Unit =
    try {
      val directory=DeclaredUsers.directoryOf(declared)
      val on=accountsEnabled
      val managed=tokens.map(token => ManagedToken(token.id.toString,token.owner,token.hash,token.name,ChronicleAccounts.stored(token.scopes,token.operateJobs))).toVector
      rows.store(identity,ChronicleAccounts.rules,effects(() => project(declared,directory,on))).install(on,directory,directory.users,Some(managed))
    } catch { case failure: AccountFailure => throw DomainError(failure.code,PostgresLifecycle.installationRefused) }
  private def project(declared: List[DeclaredUser],directory: DeclaredDirectory,accountsEnabled: Boolean): Unit = {
    users.keys.toList.foreach(id => if(users(id).enabled) changed(id,users(id).copy(enabled=false)))
    declared.foreach { user =>
      // A login is unique among the users (`ch_users.login`): the store refuses a second one.
      if(users.exists((id,known) => id!=user.id && known.login==user.login)) throw StorageFailure(StorageFailureClass.Fault,None,new IllegalStateException("the in-memory archive holds each login once"))
      changed(user.id,User(user.login,user.enabled,user.credential))
    }
    // Master switch off: the projections stay disabled by the first step (suspended; rows, tokens and data kept).
    if(accountsEnabled) {
      val active=rows.reads(ChronicleAccounts.rules).directory(Some(switchedOn),directory).filter(_.origin==AccountOrigin.Imperative)
      Check(active.forall(user => users.contains(user.id)),"internal","active imperative account without a user row")
      // Update only: a projection is created by the activating unit, never here.
      active.foreach(user => changed(user.id,users(user.id).copy(enabled=true,credential=user.passwordHash.getOrElse(throw AccountFailure("unavailable")))))
    }
  }
  /** The first diagnostic: the library's count, a unit that only reads. */
  def activeImperative(): Int = reading(rows.reads(ChronicleAccounts.rules).activeImperativeUsers())
  def imperativeSealedByAnotherKey(keyId: String): Int = reading(MemoryAccountLifecycle.imperativeAccountsSealedByAnotherKey(rows,keyId))
}
object MemoryAccountUnits {
  /** The store's failure of a unit whose work returned after an activation of it was refused: what the unit's call
    * raises, a [[StorageFailure]] of the class [[StorageFailureClass.Fault]] with this text. */
  val unkept = "the in-memory archive's account unit was ended by a refused activation: nothing of it is kept"
  /** The refusal of a use of a unit's view once the unit has ended. */
  val ended = "the in-memory archive's account unit has ended: a view of it is usable until its unit ends"
  /** The refusal of a unit that the work of an open unit begins. */
  val nested = "the in-memory archive runs one account unit at a time: a unit inside a unit"
  /** A row of the projection (`ch_users`): what the last start declared, what earlier starts left, disabled, and the
    * imperative accounts that have been active. */
  final case class User(login: String,enabled: Boolean,credential: String)
  /** What the account units take of the archive they are of: its lock and its state. Every member but `locked` is
    * called under the lock. */
  trait Archive {
    def locked[A](work: => A): A
    def users: mutable.LinkedHashMap[String,User]
    /** A write unit over the archive's state; a throw restores the state at its entry. */
    def atomic[A](work: => A): A
    private[memory] def writeOwner[A](work: PiecesPurge.Pending => A): A
    /** A change of the security epoch's list took effect. */
    def secured(): Unit
    def indexingPreferences: IndexingPreferences
    /** The owner has a target: the catalog's preferred profile when it had none. */
    def targeted(owner: String): Unit

    // ---- for the owner's mutations (OwnerMutations) ----

    def owned: MemoryOwnerRows
    /** The archive's operations on an owner's jobs and sources, each as [[OwnerUnit]] and [[OwnerMutations]] state
      * the member of the same name. */
    def retryJob(owner: String,job: UUID): Unit
    def retryFailedPlan(owner: String): RetryFailedPlan
    def retryFailed(owner: String,request: UUID,targetProfile: String,selectionHash: String,confirm: Boolean): RetryFailedResult
    def massRetryPlan(owner: String): MassRetryPlan
    def massRetry(owner: String,request: UUID,targetProfile: String,selectionHash: String,confirm: Boolean): MassRetryResult
    def reindexPlan(owner: String): OwnerReindexPreview
    def reindex(owner: String,request: UUID,targetProfile: String,selectionHash: String,confirm: Boolean): OwnerReindexOutcome
    def reindexStatus(owner: String,request: UUID): ReindexStatusResult
    def profileSwitchPlan(owner: String): OwnerProfileSwitch.Preview
    def profileSwitch(owner: String,request: OwnerProfileSwitch.Apply): Unit
    def purge(owner: String,source: UUID): Boolean
  }
  /** Settings for a read of the merged directory by a start, which is given the switch and no settings: the directory
    * asks of them only that they are there (the library reads it by the switch alone inside an installation only).
    * The vault's key is this process's own, sealed nothing and is kept nowhere. */
  private lazy val switchedOn: ImperativeSettings = {
    val key=Files.createTempFile("chronicle-memory-accounts-",".key")
    try {
      Files.setPosixFilePermissions(key,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
      Files.writeString(key,Secrets.generate())
      ImperativeSettings(AccountsConfig.service,false,false,false,1,ImperativePolicy.MinimumEnrollmentTtl,"Chronicle",Set.empty,TotpVault.load(key,AccountsConfig.service))
    } finally Files.delete(key)
  }
  /** The library's store of an in-memory unit: every call asks first whether the unit has ended (`asked`: a store
    * that the unit gave its work is the unit's, and is refused with the unit's view once the unit has ended), and then
    * passes on to the store over the rows, but for the owners' indexing preferences, which this archive keeps itself
    * and not in the library's rows. The sessions it gives ask the same. The imperative core it gives is the library's
    * own object and asks nothing itself: it reaches the unit through the sessions it is given. */
  private final class UnitStore(store: AccountStore,chronicleIndexing: () => IndexingPreferences,asked: () => Unit,preferenceWritten: () => Unit) extends AccountStore {
    def directory(settings: Option[ImperativeSettings],declared: DeclaredDirectory): Vector[AccountUser] = { asked(); store.directory(settings,declared) }
    def activeImperativeUsers(): Int = { asked(); store.activeImperativeUsers() }
    def browser(users: Vector[AccountUser],secret: String): Option[AccountCredential] = { asked(); store.browser(users,secret) }
    def bearer(users: Vector[AccountUser],secret: String): Option[AccountCredential] = { asked(); store.bearer(users,secret) }
    def tokens(owner: String): Vector[AccountToken] = { asked(); store.tokens(owner) }
    def administrator(settings: Option[ImperativeSettings],declared: DeclaredDirectory,userId: String): Boolean = { asked(); store.administrator(settings,declared,userId) }
    override def live(users: Vector[AccountUser],credential: AccountCredential): Boolean = { asked(); store.live(users,credential) }
    override def grant(users: Vector[AccountUser],secret: String): Option[AccountGrant] = { asked(); store.grant(users,secret) }
    override def grant(users: Vector[AccountUser],bearer: AccountCredential): Option[AccountGrant] = { asked(); store.grant(users,bearer) }
    override def live(users: Vector[AccountUser],owner: String,id: String,digest: String): Boolean = { asked(); store.live(users,owner,id,digest) }
    override def reconciled(users: Vector[AccountUser]): Boolean = { asked(); store.reconciled(users) }
    def installDeclared(declared: DeclaredDirectory,users: Vector[AccountUser]): Unit = { asked(); store.installDeclared(declared,users) }
    def loginReplacing(users: Vector[AccountUser],login: String,password: String,derived: Derived,previous: Option[String]): AccountLogin = { asked(); store.loginReplacing(users,login,password,derived,previous) }
    def logout(users: Vector[AccountUser],secret: String): Unit = { asked(); store.logout(users,secret) }
    def issue(users: Vector[AccountUser],session: AccountCredential,name: String): AccountIssued = { asked(); store.issue(users,session,name) }
    override def issue(users: Vector[AccountUser],session: AccountCredential,name: String,scopes: Vector[String]): AccountIssued = { asked(); store.issue(users,session,name,scopes) }
    def revoke(users: Vector[AccountUser],session: AccountCredential,id: String): Unit = { asked(); store.revoke(users,session,id) }
    def imperative(settings: Option[ImperativeSettings],declared: DeclaredDirectory,directory: () => Vector[AccountUser],derived: Derived,clock: Clock,record: LifecycleRecord): ImperativeAccounts =
      { asked(); store.imperative(settings,declared,directory,derived,clock,record) }
    def indexing(service: IndexingService,policy: IndexingPolicy): IndexingPreferences = {
      asked()
      val preferences=if(service==IndexingService.Chronicle) chronicleIndexing() else store.indexing(service,policy)
      new IndexingPreferences {
        def lock(owner: String): Unit = { asked(); preferences.lock(owner) }
        def get(owner: String): IndexingPreference = { asked(); preferences.get(owner) }
        def setChoice(owner: String,choice: IndexingChoice): IndexingPreference = { asked(); val value=preferences.setChoice(owner,choice); preferenceWritten(); value }
        def setOverride(owner: String,choice: IndexingChoice): IndexingPreference = { asked(); val value=preferences.setOverride(owner,choice); preferenceWritten(); value }
      }
    }
    override def install(imperativeAccountsOn: Boolean,declared: DeclaredDirectory,users: Vector[AccountUser],managed: Option[Vector[ManagedToken]]): Unit = { asked(); store.install(imperativeAccountsOn,declared,users,managed) }
    override def lockOwners(declarative: Vector[String],imperative: Vector[String]): Unit = { asked(); store.lockOwners(declarative,imperative) }
    override def pin(users: Vector[AccountUser],credential: AccountCredential): Boolean = { asked(); store.pin(users,credential) }
    override def endSession(users: Vector[AccountUser],session: AccountCredential): Unit = { asked(); store.endSession(users,session) }
    override def sessions(directory: () => Vector[AccountUser]): AccountSessions & IdentityHistory = { asked(); new UnitSessions(store.sessions(directory),asked) }
    override def imperativeOver(settings: Option[ImperativeSettings],declared: DeclaredDirectory,sessions: AccountSessions,history: IdentityHistory,derived: Derived,clock: Clock): ImperativeAccounts =
      { asked(); store.imperativeOver(settings,declared,sessions,history,derived,clock) }
    override def reconcile(users: Vector[AccountUser]): Unit = { asked(); store.reconcile(users) }
    override def sessions(directory: () => Vector[AccountUser],ownerKey: String => String): AccountSessions & IdentityHistory = { asked(); new UnitSessions(store.sessions(directory,ownerKey),asked) }
    override def installDeclared(declared: DeclaredDirectory)(users: => Vector[AccountUser]): Unit = { asked(); store.installDeclared(declared)(users) }
  }
  /** The library's sessions of an in-memory unit, as the unit's store gives them: every call asks first whether the
    * unit has ended. */
  private final class UnitSessions(sessions: AccountSessions & IdentityHistory,asked: () => Unit) extends AccountSessions with IdentityHistory {
    def lockOwners(declarative: Vector[String],imperative: Vector[String]): Unit = { asked(); sessions.lockOwners(declarative,imperative) }
    def sessionOwner(secret: String): Option[String] = { asked(); sessions.sessionOwner(secret) }
    def live(session: AccountCredential): Boolean = { asked(); sessions.live(session) }
    def establish(user: AccountUser,replaced: Option[String]): AccountSession = { asked(); sessions.establish(user,replaced) }
    override def establishEnding(user: AccountUser,replaced: Option[String],lifetime: java.time.Duration): AccountSession = { asked(); sessions.establishEnding(user,replaced,lifetime) }
    def revokeSessions(userId: String,keep: Option[AccountCredential]): Unit = { asked(); sessions.revokeSessions(userId,keep) }
    def revokeTokens(userId: String): Unit = { asked(); sessions.revokeTokens(userId) }
    def activated(user: AccountUser): Unit = { asked(); sessions.activated(user) }
    def updated(user: AccountUser): Unit = { asked(); sessions.updated(user) }
    override def holds(userId: String): Boolean = { asked(); sessions.holds(userId) }
    def retained(username: String): Boolean = { asked(); sessions.retained(username) }
  }
}
