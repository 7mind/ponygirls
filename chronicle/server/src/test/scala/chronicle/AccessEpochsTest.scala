package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.*
import java.util.UUID
import ponygirls.auth.{AccountFailure,AccountJson}

/** The archive's epochs on both stores (AccessEpochs; slice F4 of the storage ports): both only grow; the security epoch
  * advances with a membership, a user, a purge, a deleted generation and an owner's indexing choice; the indexing epoch
  * with that choice alone; a choice that switches nothing, a read and new content advance neither. Those changes are
  * made through the stores' hooks. Since the credentials have their port (slice C3a), through a process's `Auth`
  * (ContractStore.auth): each way a session ends advances the security epoch in its unit (a sign-out by either route,
  * an imperative account's sign-in that replaces the presented session, the imperative core's revocation of an
  * account's sessions at a password change, when the account begins to require its second factor and at an
  * administrator's disabling, a start that ends sessions, also one that changes no user's row), and a
  * sign-in, a resolution, a re-check, a renewal and a token list advance neither. Not here: a session's update (an
  * end set, moved earlier or passed), because no port writes a session's end and so only rows written by SQL have
  * one, which PostgresRunAuthorizationTest and PersistentBrowserSessionTest hold on PostgreSQL; that a mint and a
  * revocation of a token advance neither epoch, which is a case of the owner's mutations (OwnerMutationsContract,
  * with what a membership and the WebSocket's sign-out advance). What a start does to the users, the sessions and
  * the tokens is ArchiveLifecycleContract's. By how much a change advances an epoch is each store's own and no
  * case's. A third store, on ClickHouse, runs the cases whose parts it has (StorePart). */
abstract class AccessEpochsContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  import ArchiveStateFixtures.*
  import AccountFixtures.{Dispatcher,configured,imperativePassword,refusal,session,sessionRefused,signIn,switchedOn,username}
  private def store(run: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(run)
  private def epochs(s: ContractStore): (Long,Long) = (s.epochs.security(),s.epochs.indexing())
  /** `change` advances the security epoch and leaves the indexing epoch. */
  private def secures(s: ContractStore,what: String)(change: => Unit): Unit = {
    val (security,indexing)=epochs(s); change; val (after,index)=epochs(s)
    assert(after>security,s"$what advances the security epoch: $security, then $after"); assertEquals(index,indexing,s"$what leaves the indexing epoch")
  }
  /** `change` advances both epochs. */
  private def switches(s: ContractStore,what: String)(change: => Unit): Unit = {
    val (security,indexing)=epochs(s); change; val (after,index)=epochs(s)
    assert(after>security && index>indexing,s"$what advances both epochs: ($security,$indexing), then ($after,$index)")
  }
  private def leaves(s: ContractStore,what: String)(work: => Unit): Unit = { val before=epochs(s); work; assertEquals(epochs(s),before,s"$what advances neither epoch") }
  /** A case that needs these parts of its store beside its users and its epochs: a case of the stores that have them
    * (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)

  on(StorePart.Accounts)("epochs cannot report an uncommitted group membership to an owner unit callback") { store { s =>
    val before=epochs(s)
    final class Rollback extends RuntimeException
    intercept[Rollback] {
      s.mutations.mutate("a") { unit =>
        unit.created(UUID.randomUUID(),"uncommitted group")
        def committedOrRefused(read: () => Long,expected: Long): Unit = {
          val got=try Some(read()) catch { case _: IllegalStateException => None }
          got.foreach(n => assertEquals(n,expected))
        }
        committedOrRefused(s.epochs.security,before._1)
        committedOrRefused(s.epochs.indexing,before._2)
        throw new Rollback
      }
    }
    assertEquals(epochs(s),before)
  }}

  on(StorePart.Accounts)("sharing, its revocation and sharing restored each advance the security epoch; a share that is there and a revocation of none advance neither") { store { s =>
    secures(s,"a share")(s.share("a","b"))
    leaves(s,"a share that is there")(s.share("a","b"))
    val shared=s.epochs.security()
    secures(s,"a revocation")(s.revokeSharing("a","b"))
    leaves(s,"a revocation of none")(s.revokeSharing("a","b"))
    secures(s,"sharing restored")(s.share("a","b"))
    assert(s.epochs.security()>shared,"restored sharing does not return the epoch to what it was while shared before")
  }}
  on()("a user disabled and enabled again each advance the security epoch; disabling a disabled user advances neither") { store { s =>
    secures(s,"disabling")(s.disable("b"))
    leaves(s,"disabling again")(s.disable("b"))
    secures(s,"enabling")(s.enable("b"))
    leaves(s,"enabling again")(s.enable("b"))
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts)("the purge of a source advances the security epoch: of one without a publication and of a published one") { store { s =>
    val archive=s.archive
    val unpublished=archive.ingest("a",revision(source(),0,question)).sessionId
    val published=archive.ingest("b",revision(source(),0,question)).sessionId
    ArchiveStateFixtures.published(s,claim(s,"b"))
    secures(s,"the purge of an unpublished source")(s.purge(unpublished))
    secures(s,"the purge of a published source")(s.purge(published))
    assertEquals(intercept[DomainError](archive.session("b",published)).code,"not-found")
  }}
  on(StorePart.Accounts)("an owner's indexing switched off and on advances both epochs each time; a choice that leaves it as it was advances neither") { store { s =>
    leaves(s,"on while it is on")(s.chooseIndexing("a",true))
    switches(s,"off")(s.chooseIndexing("a",false))
    leaves(s,"off while it is off")(s.chooseIndexing("a",false))
    switches(s,"on again")(s.chooseIndexing("a",true))
    leaves(s,"on while it is on, after a switch")(s.chooseIndexing("a",true))
    switches(s,"another owner's choice")(s.chooseIndexing("b",false))
  }}
  on(StorePart.Accounts)("the live indexing account unit commits both choices and their effective epochs, and rolls them all back on failure") {
    import ponygirls.auth.{Derived,IndexingChoice,IndexingPolicy,IndexingPreference,IndexingPreferences}
    import IndexingChoice.*
    val config=Fixtures.config().copy(indexingPolicy=IndexingPolicy(defaultEnabled=false,allowOptIn=true,allowOptOut=true))
    adapter.store(config) { s =>
      val auth=s.auth(config)
      AccountPlane.resource(auth.accounts,auth.declared,auth.clock).use { plane =>
        cats.effect.IO {
          def preferences[A](work: IndexingPreferences => A): A = auth.indexing(plane).run(Derived.none)((_,prefs) => work(prefs)).unsafeRunSync()
          def eligibility = { val owner=s.queue.owners("a"); (owner.allowed,owner.indexingEpoch) }
          assertEquals(preferences(_.get("a")),IndexingPreference.inherited)
          assertEquals(eligibility,(false,0L))
          switches(s,"a choice that overrides the default")(preferences(_.setChoice("a",Enable)))
          leaves(s,"an override that keeps the choice effective")(preferences(_.setOverride("a",Enable)))
          leaves(s,"a choice masked by the override")(preferences(_.setChoice("a",Disable)))
          val masked=IndexingPreference(Disable,Enable,1L)
          final class Abandoned extends RuntimeException
          leaves(s,"a rolled-back override") {
            intercept[Abandoned] {
              preferences { prefs =>
                assertEquals(prefs.setOverride("a",Inherit),IndexingPreference(Disable,Inherit,2L))
                assertEquals(prefs.get("a"),IndexingPreference(Disable,Inherit,2L))
                throw new Abandoned
              }
            }
          }
          assertEquals(preferences(_.get("a")),masked)
          assertEquals(eligibility,(true,1L))
          switches(s,"clearing the override")(preferences(_.setOverride("a",Inherit)))
          assertEquals(eligibility,(false,2L))
        }
      }.unsafeRunSync()
    }
  }
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs,StorePart.Publications)("separate archive reads and claims do not see an indexing change inside an account write that rolls back") { store { s =>
    import ponygirls.auth.{IndexingChoice,IndexingService}
    val archive=s.archive
    val published=archive.ingest("a",revision(source(),0,question))
    val indexed=ArchiveStateFixtures.published(s,claim(s,"a"))
    assert(indexed.generationId.nonEmpty)
    val queued=archive.ingest("a",revision(source(),0,question))
    s.chooseIndexing("a",false)
    val plain=ContentView(indexed.revision,None)
    val before=(epochs(s),s.queueRow(queued.jobId))
    def seen[A](work: => A): Option[A] = try Some(work) catch { case _: IllegalStateException => None }
    def take() = archive.claim(s.catalog.knownProfiles,ClaimScope.Owner("a"),300)
    assertEquals((archive.session("a",published.sessionId).view,take()),(plain,None))
    final class Abandoned extends RuntimeException
    intercept[Abandoned] {
      s.accounts.write { unit =>
        unit.accounts.indexing(IndexingService.Chronicle,s.config.indexingPolicy).setChoice("a",IndexingChoice.Enable)
        val read=seen(archive.session("a",published.sessionId).view)
        val selected=seen(archive.readSession("a",published.sessionId,None).session.view)
        val taken=seen(take().map(_.jobId))
        assert(read.forall(_==plain) && selected.forall(_==plain) && taken.forall(_.isEmpty),s"observed pending writes: $read, $selected, $taken")
        throw new Abandoned
      }
    }
    assertEquals((epochs(s),s.queueRow(queued.jobId)),before)
    assertEquals((archive.session("a",published.sessionId).view,take()),(plain,None))
  }}
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs,StorePart.Publications)("after deploying a new default, indexing writes and claims agree with that default and its preference epochs") { store { seed =>
    val published=seed.archive.ingest("a",revision(source(),0,question))
    val indexed=ArchiveStateFixtures.published(seed,claim(seed,"a"))
    assert(indexed.generationId.nonEmpty)
    val queued=seed.archive.ingest("a",revision(source(),0,question))
    val next=seed.config.copy(indexingPolicy=seed.config.indexingPolicy.copy(defaultEnabled=false))
    val s=seed.under(next)
    def eligibility = { val owner=s.queue.owners("a"); (owner.allowed,owner.indexingEpoch) }
    def take() = s.archive.claim(s.catalog.knownProfiles,ClaimScope.Owner("a"),300)
    assertEquals(eligibility,(false,0L))
    assertEquals(take(),None)
    assertEquals(s.archive.session("a",published.sessionId).view,ContentView(indexed.revision,None))
    leaves(s,"an explicit choice identical to the new default")(s.chooseIndexing("a",false))
    assertEquals(eligibility,(false,0L))
    switches(s,"a choice that changes the new default")(s.chooseIndexing("a",true))
    assertEquals(eligibility,(true,1L))
    assertEquals(s.archive.session("a",published.sessionId).view,indexed)
    assertEquals(take().map(c => (c.jobId,c.indexingEpoch)),Some((queued.jobId,1L)))
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("a staged generation that the maintenance removes advances the security epoch and leaves the indexing epoch") { store { s =>
    val archive=s.archive
    val receipt=archive.ingest("a",revision(source(),0,question))
    val attempt=claim(s,"a")
    leaves(s,"a publication's parts")(stopped(s,attempt))
    leaves(s,"a terminal failure")(archive.fail(attempt,IndexingBudget.exceededCode))
    secures(s,"the removal of the staged generation")(s.maintenance.sweepStaged.unsafeRunSync())
    assertEquals(s.staged(receipt.jobId),None)
    leaves(s,"a sweep without work")(s.maintenance.sweepStaged.unsafeRunSync())
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts)("reads advance neither epoch") { store { s =>
    val archive=s.archive
    val receipt=archive.ingest("a",revision(source(),0,question))
    val view=ArchiveStateFixtures.published(s,claim(s,"a"))
    s.share("a","b")
    leaves(s,"the reads of the owner, of a reader and of a stranger, and readings of the epochs") {
      List("a","b","c").foreach(reader => reads(s,reader,receipt.sessionId,List(view,ContentView(1,None))))
      (1 to 3).foreach(_ => epochs(s))
      s.queue; s.job(receipt.jobId)
    }
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("new content advances neither epoch: a source, a revision, a claim, accepted work, a publication and its retirement") { store { s =>
    val archive=s.archive
    val identity=source()
    leaves(s,"new content") {
      val receipt=archive.ingest("a",revision(identity,0,question))
      val first=claim(s,"a")
      archive.checkpoint(first,IndexCheckpoints.key(first,IndexingStage.Embedding,0,0,"synthetic",io.circe.Json.obj()),CheckpointJson.vectors(List(List(1.0,0.0,0.0))))
      assert(archive.renew(first,300)); assert(archive.progress(first,0,1))
      ArchiveStateFixtures.published(s,first)
      archive.ingest("a",revision(identity,1,answered))
      ArchiveStateFixtures.published(s,claim(s,"a"))
      archive.ingest("a",revision(identity,2,rewritten))
      ArchiveStateFixtures.published(s,claim(s,"a"))
      assertEquals(archive.session("a",receipt.sessionId).indexedRevision,Some(3))
    }
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts)("neither epoch ever returns to an earlier value over changes of every kind") { store { s =>
    val archive=s.archive
    val id=archive.ingest("a",revision(source(),0,question)).sessionId
    val changes=List[() => Unit](() => s.share("a","b"),() => s.chooseIndexing("a",false),() => s.revokeSharing("a","b"),() => s.disable("c"),() => s.chooseIndexing("a",true),
      () => s.share("a","b"),() => s.enable("c"),() => s.purge(id),() => ArchiveStateFixtures.pass(s),() => s.chooseIndexing("b",false))
    val readings=epochs(s)::changes.map { change => change(); epochs(s) }
    readings.zip(readings.tail).foreach { case ((security,indexing),(nextSecurity,nextIndexing)) => assert(nextSecurity>=security && nextIndexing>=indexing,s"an epoch went back: $readings") }
    assert(readings.last._1>readings.head._1 && readings.last._2>readings.head._2,s"the changes advanced both epochs: $readings")
  }}

  // The sessions (slice C3a). A session's end advances the security epoch in the unit that ends it, whichever
  // operation ends it; what ends no session and changes no user advances nothing.
  on(StorePart.Accounts)("a sign-out advances the security epoch, by the legacy route and by the account route; a sign-out that is refused, for a session that has ended or for its actor, advances neither epoch") { store { s =>
    val auth=s.auth(s.config)
    val (_,first)=session(auth,"a"); val (_,second)=session(auth,"a"); val (kept,third)=session(auth,"b")
    secures(s,"a sign-out")(auth.logout(first))
    secures(s,"an account sign-out")(auth.accountLogout(second,Vector(AccountJson.actor("a"))))
    leaves(s,"a sign-out of a session that has ended")(assertEquals(refusal(auth.logout(first)),sessionRefused))
    leaves(s,"an account sign-out refused for its actor")(assertEquals(intercept[AccountFailure](auth.accountLogout(third,Vector(AccountJson.actor("a")))).code,"conflict"))
    assertEquals(auth.browser(kept),third)
  }}
  on(StorePart.Accounts)("a sign-in, a refused sign-in, a resolution of a session and of a token, a re-check, a renewal, a token list and an account view advance neither epoch") { store { s =>
    val (token,tokenSecret)=configured("a")
    val declared=s.config.copy(staticTokens=List(token))
    s.lifecycle.start(s.declaration(declared),_ => ())
    val auth=s.auth(declared)
    leaves(s,"what ends no session") {
      val (cookie,identity)=session(auth,"a")
      assertEquals(refusal(signIn(auth,"a","another synthetic")),Some(DomainError("unauthorized","invalid credentials")))
      assertEquals(auth.browser(cookie),identity); assert(auth.accountSession(cookie).nonEmpty)
      assertEquals(auth.bearer(tokenSecret).token.map(_.id),Some(token.id))
      assertEquals(auth.refreshBrowser(cookie),identity.user)
      assertEquals(auth.tokens(identity).tokens.map(_.info.id),List(token.id))
      assertEquals(auth.account(identity,false)._2.map(_.id),Vector(token.id.toString))
      // A second session of the user ends none.
      assertEquals(auth.browser(signIn(auth,"a")).user,identity.user)
      assertEquals(auth.browser(cookie),identity)
    }
  }}
  // A password change and an administrator's disabling also write the account's user row, which advances the epoch
  // by itself. An account that begins to require its second factor writes no user's row: there the advance is the
  // core's revocation alone, of the sessions it removes.
  on(StorePart.Accounts)("an imperative account: its sign-up and a sign-in that presents no session advance neither epoch; a sign-in that replaces the presented session advances the security epoch, and so does the core's revocation of the account's sessions, at its password change, when the account begins to require its second factor, which writes no user's row, and at an administrator's disabling") { store { s =>
    val declared=switchedOn(s.config)
    s.lifecycle.start(s.declaration(declared),_ => ())
    val auth=s.auth(declared); val accounts=new Dispatcher(auth)
    val name=username()
    var (first,second,third,fourth)=("","","","")
    leaves(s,"a sign-up") { first=accounts.signUp(name) }
    leaves(s,"a sign-in that presents no session") { second=signIn(auth,name,imperativePassword) }
    assertEquals(List(first,second).map(auth.browser(_).user.id),List(name,name))
    secures(s,"a sign-in that replaces the presented session") { third=signIn(auth,name,imperativePassword,Some(first)) }
    assertEquals(refusal(auth.browser(first)),sessionRefused,"the presented session is ended")
    assertEquals(List(second,third).map(auth.browser(_).user.id),List(name,name))
    // A password change ends every session of the account and answers with a new one.
    secures(s,"a password change") { fourth=accounts.changePassword(name,third,imperativePassword,"another synthetic imperative") }
    assertEquals(List(second,third).map(cookie => refusal(auth.browser(cookie))),List(sessionRefused,sessionRefused))
    assertEquals(auth.browser(fourth).user.id,name)
    // The account requires its second factor from now on: every other session of it is ended, the caller's is kept.
    val fifth=signIn(auth,name,"another synthetic imperative")
    assertEquals(List(fourth,fifth).map(auth.browser(_).user.id),List(name,name))
    secures(s,"an account that begins to require its second factor")(accounts.requireTotp(name,fourth))
    assertEquals((refusal(auth.browser(fifth)),auth.browser(fourth).user.id),(sessionRefused,name))
    val administrator=signIn(auth,"a")
    secures(s,"an administrator's disabling")(accounts.setEnabled("a",administrator,name,false))
    assertEquals(refusal(auth.browser(fourth)),sessionRefused)
    assertEquals(auth.browser(administrator).user.id,"a")
  }}
  // Each of these starts also writes a user's row, which advances the epoch by itself: that a session's end alone
  // advances it is the sign-outs' case above and, for a start, the case after this one. Which sessions a start ends
  // is ArchiveLifecycleContract's.
  on(StorePart.Accounts)("a start that ends sessions advances the security epoch and leaves the indexing epoch: of a user it disables, of one it no longer declares, of one whose credential it replaces, and of an imperative account when it runs with the master switch off") { store { s =>
    val base=switchedOn(s.config)
    def start(declared: Config): Auth = { s.lifecycle.start(s.declaration(declared),_ => ()); s.auth(declared) }
    val auth=start(base)
    val imperative=new Dispatcher(auth).signUp(username())
    val cookies=List("a","b","c").map(user => user -> signIn(auth,user)).toMap
    val disabled=base.copy(users=base.users.map(user => if(user.id=="b") user.copy(enabled=false) else user))
    val removed=disabled.copy(users=disabled.users.filterNot(_.id=="c"))
    val replaced=removed.copy(users=removed.users.map(user => if(user.id=="a") user.copy(passwordHashFile=AccountFixtures.anotherPassword()) else user))
    val off=replaced.copy(accounts=None)
    var current=auth
    secures(s,"a start that disables a user that has a session") { current=start(disabled) }
    assertEquals(List("a","b","c").map(user => refusal(current.browser(cookies(user)))),List(None,sessionRefused,None))
    secures(s,"a start that no longer declares a user that has a session") { current=start(removed) }
    assertEquals(List("a","c").map(user => refusal(current.browser(cookies(user)))),List(None,sessionRefused))
    secures(s,"a start that replaces the credential of a user that has a session") { current=start(replaced) }
    assertEquals((refusal(current.browser(cookies("a"))),refusal(current.browser(imperative))),(sessionRefused,None))
    secures(s,"a start with the master switch off while an imperative account has a session") { current=start(off) }
    assertEquals(refusal(current.browser(imperative)),sessionRefused)
  }}
  // No user's row changes at the measured start: every row is disabled before it and declared disabled by it, and a
  // declared row is written as it stands. Its installation removes the one stored session, whose owner it declares
  // disabled: the epoch's advance is that removal's alone.
  on(StorePart.Accounts)("a start that changes no user's row and whose installation removes a stored session advances the security epoch, by the session's end alone, and leaves the indexing epoch; the session is deleted, not held back: declared enabled again its user signs in anew and the earlier session stays refused") { store { s =>
    def start(declared: Config): Unit = s.lifecycle.start(s.declaration(declared),_ => ())
    def declaring(enabled: UserConfig => Boolean): Config = s.config.copy(users=s.config.users.map(user => user.copy(enabled=enabled(user))))
    val only=declaring(_.id=="a"); val none=declaring(_ => false)
    start(only)
    val auth=s.auth(only)
    val (cookie,identity)=session(auth,"a")
    // Any writer disables the user's row. The session is refused and stays stored: the row enabled again lets it
    // resolve.
    s.disable("a")
    assertEquals(refusal(auth.browser(cookie)),sessionRefused)
    s.enable("a"); assertEquals(auth.browser(cookie),identity); s.disable("a")
    def rows: List[Boolean] = List("a","b","c").map(s.queue.owners(_).enabled)
    assertEquals(rows,List(false,false,false),"every user's row is disabled before the start")
    secures(s,"a start that removes a session and changes no user's row")(start(none))
    assertEquals(rows,List(false,false,false))
    start(only)
    assertEquals(refusal(auth.browser(cookie)),sessionRefused,"the session the start removed stays refused")
    assertEquals(auth.browser(signIn(auth,"a")).user,identity.user)
  }}
}
final class AccessEpochsDummyTest extends AccessEpochsContract(MemoryAdapter) {
  test("both epoch reads refuse a nested memory account unit") {
    MemoryAdapter.store(Fixtures.config()) { s =>
      s.accounts.read { _ =>
        intercept[IllegalStateException](s.epochs.security())
        intercept[IllegalStateException](s.epochs.indexing())
      }
    }
  }
}
final class AccessEpochsPostgresTest extends AccessEpochsContract(PostgresAdapter)
final class AccessEpochsClickHouseTest extends AccessEpochsContract(chronicle.storage.clickhouse.ClickHouseAdapter)
