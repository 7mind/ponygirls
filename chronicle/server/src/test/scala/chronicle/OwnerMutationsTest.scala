package chronicle

import chronicle.api.*
import chronicle.storage.memory.MemoryAccountUnits
import java.time.{Clock,Duration,Instant,ZoneId,ZoneOffset}
import java.util.UUID
import java.util.concurrent.{CountDownLatch,TimeUnit}
import ponygirls.auth.{AccountFailure,AccountJson}

/** The owner's mutations on every store that has the accounts ([[OwnerMutations]], and `Auth`'s rules over its units;
  * slice C3c of the storage ports). Of the port, each of its sentences: two units of one owner never overlap, nor
  * does one overlap a unit of the account units that took the owner's mutation mutex; a unit is atomic, the
  * library's rows of its store among what it writes; a credential that a unit checked stays valid to the unit's
  * end; a request id is bound to the digest of its operation, a repeat is answered the stored result and no stored
  * result holds a secret; a step that is refused is undone and its refusal recorded in the same unit. Of the logic,
  * through a process's `Auth` (ContractStore.auth): receipts; groups, invitations and the sharing they give, with
  * their refusals and limits, and an invitation's end by the store's clock (ContractStore.endInvitation makes it
  * pass); a mint and a revocation by the WebSocket's mutation and by the account plane, neither of which advances
  * an epoch and of which the account plane's keep no receipt; the WebSocket's sign-out; that nine operations judge
  * no browser's session in their unit and five do; a token's job mutation, which is refused for a process whose
  * declaration is older than the last start's (design amendment A4) and holds its owner's projection row to its
  * end; the charge of such a mutation, for every fresh attempt whatever its outcome and for no repeat; the retry
  * of an owner's failed jobs and an owner's rebuild, each applied by the plan it was previewed with and
  * refused, with the refusal recorded, for another; of the rebuild also the refusal of an apply that is not valid,
  * the repeat under a request id that began one, whatever the owner's indexing is by then, and the plan that the
  * owner's indexing, turned off and on, made stale; the profile switch, including rollback, supersession and replay;
  * the owner's purge.
  *
  * The in-memory leg has cases of its own (OwnerMutationsDummyTest): what that store refuses of a unit of the
  * owner's mutations as of every unit of its own; that a step which ends by a failure its work did not name ends
  * the unit there, whatever the work then does; and its hook that
  * empties the store's sharing whole, which removes the members of the owners' groups as well. PostgreSQL's leg
  * has one (OwnerMutationsPostgresTest): a hold that the work takes inside a step ends with the step when the step
  * is undone, as a savepoint gives back what was taken after it. Not here, PostgreSQL's alone: the profile switch via HTTP
  * (OwnerProfileSwitchHttpTest); the rows a mutation holds, shown by a lock that does not wait
  * (JobOperationsHttpTest); the replies of the routes (JobOperationsHttpTest, AccountHttpCharacterisationTest,
  * DashboardOperationsTest). Held by no suite, on either store: the limit of a group's members, which takes a
  * hundred users. */
abstract class OwnerMutationsContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  import AccountFixtures.*
  import ArchiveStateFixtures.{answered,question,revision,source}
  import OwnerMutationsContract.*
  private def store(run: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(run)
  private def started(s: ContractStore,declared: Config): Unit = s.lifecycle.start(s.declaration(declared),_ => ())
  /** A case that needs these parts of its store: a case of the stores that have them (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  /** `operation` under a request id of its own. */
  private def asked(operation: Operation): ClientEnvelope = ClientEnvelope(UUID.randomUUID(),operation)
  private def done(result: Result)(using munit.Location): MutationReceipt = result match {
    case Result.Mutation(receipt) => receipt
    case other => fail(s"a mutation's receipt was to be answered: $other")
  }
  /** What a mutation that names what it made answers: its receipt under the request's id, and the id of what it made. */
  private def made(auth: Auth,i: Identity,operation: Operation)(using munit.Location): UUID = {
    val request=asked(operation)
    val receipt=done(auth.mutate(i,request))
    assertEquals((receipt.requestId,receipt.operation),(request.requestId,operation.getClass.getSimpleName))
    receipt.entityId.getOrElse(fail(s"${receipt.operation} was to name what it made"))
  }
  private def minted(result: Result)(using munit.Location): TokenResult = result match {
    case Result.Token(token) => token
    case other => fail(s"a mint was to answer its token: $other")
  }
  private def actor(user: String): Vector[String] = Vector(AccountJson.actor(user))
  /** A token of the session's user with the job-operation right, issued by the account plane: its identity, its id. */
  private def operator(auth: Auth,session: Identity): (Identity,UUID) = {
    val issued=auth.issueAccountToken(session,"operator",Vector(Scope.Read.toString,JobOperations.scope),actor(session.user.id),true)
    (auth.bearer(issued.secret),UUID.fromString(issued.token.id))
  }
  /** A source of the owner's with one revision: its session and its job. */
  protected def ingested(s: ContractStore,owner: String): IngestReceipt = s.archive.ingest(owner,revision(source(),0,question))
  /** A job of a new source of the owner's, Failed after its last attempt. */
  protected def failedJob(s: ContractStore,owner: String): UUID = {
    val job=ingested(s,owner).jobId
    s.plant(job)(_.copy(state=JobState.Failed,attempts=Jobs.attemptLimit,until=None,error=Some("model-http")))
    job
  }
  private def reads(s: ContractStore,reader: String,session: UUID): Boolean = refusal(s.archive.session(reader,session)).isEmpty
  private val boundElsewhere=Some(DomainError("conflict","request ID bound to different payload"))
  private val retryRefused=Result.Error(Failure("conflict","retry selection changed; preview again"))
  private val jobLimits=JobLimits(Duration.ofMinutes(10),2,2,2,2,2)

  on(StorePart.Accounts)("a request id is bound to the digest of its operation: a repeat is answered the stored result and executes nothing, another operation under the id is refused conflict and executes nothing, and an owner's ids are its own; a mint's stored result has no secret, and the receipt that is read back is the stored result") { store { s =>
    val auth=s.auth(s.config)
    val (cookie,a)=session(auth,"a"); val (_,b)=session(auth,"b")
    val create=asked(Operation.CreateGroup("first"))
    val created=auth.mutate(a,create)
    val group=done(created).entityId.getOrElse(fail("a created group is named"))
    assertEquals((created,s.receipts("a")),(Result.Mutation(MutationReceipt(create.requestId,"CreateGroup",Some(group))),1))
    // A repeat: the stored result, by either entry, and no second group or receipt.
    assertEquals((auth.mutate(a,create),auth.operateJob(a,create)),(created,Receipted(created,true,None)))
    assertEquals((auth.groups(a).groups.map(group => (group.id,group.name)),s.receipts("a")),(List((group,"first")),1))
    // Another operation under the id: refused, and nothing of it is executed.
    List(Operation.CreateGroup("second"),Operation.DeleteGroup(group),Operation.Logout()).foreach(other => assertEquals(refusal(auth.mutate(a,create.copy(operation=other))),boundElsewhere,other.toString))
    assertEquals((auth.groups(a).groups.map(group => (group.id,group.name)),s.receipts("a"),auth.browser(cookie)),(List((group,"first")),1,a))
    // The id is the owner's: another owner executes under it, and each reads its own receipt.
    val theirs=auth.mutate(b,create.copy(operation=Operation.CreateGroup("another owner's")))
    assert(done(theirs).entityId.exists(_!=group))
    assertEquals((auth.receipt(a,create.requestId),auth.receipt(b,create.requestId),s.receipts("a"),s.receipts("b")),(created,theirs,1,1))
    assertEquals(refusal(auth.receipt(a,UUID.randomUUID())),Some(DomainError("not-found","receipt not found")))
    // A mint: the first answer alone carries the secret.
    val mint=asked(Operation.MintToken("agent",List(Scope.Read)))
    val token=minted(auth.mutate(a,mint))
    assertEquals(token.secret.map(auth.bearer(_).user),Some(UserInfo("a","a",List(Scope.Read))))
    val stored=Result.Token(token.copy(secret=None))
    assertEquals((auth.mutate(a,mint),auth.receipt(a,mint.requestId),auth.tokens(a).tokens.map(_.info.id)),(stored,stored,List(token.token.id)))
  }}
  on(StorePart.Accounts,StorePart.Content)("a group shares its members' sessions with each other: an invitation gives nothing until its target accepts it, with the confirmation and once, and a member that accepts another stays the member it was; a member that leaves or is removed, and a group that is deleted, end the sharing; each membership added or removed advances the security epoch, a group and an invitation advance none; only the owner invites, removes and deletes, and the owner neither leaves nor is removed") { store { s =>
    val auth=s.auth(s.config)
    val (_,a)=session(auth,"a"); val (_,b)=session(auth,"b"); val (_,c)=session(auth,"c")
    val (ofA,ofB)=(ingested(s,"a").sessionId,ingested(s,"b").sessionId)
    def shared: (Boolean,Boolean) = (reads(s,"b",ofA),reads(s,"a",ofB))
    def secures(what: String)(change: => Unit): Unit = { val before=s.epochs.security(); change; assert(s.epochs.security()>before,s"$what advances the security epoch") }
    def leaves(what: String)(change: => Unit): Unit = { val before=(s.epochs.security(),s.epochs.indexing()); change; assertEquals((s.epochs.security(),s.epochs.indexing()),before,s"$what advances neither epoch") }
    var group=UUID.randomUUID()
    secures("a group, by its owner's membership") { group=made(auth,a,Operation.CreateGroup("readers")) }
    assertEquals((auth.groups(a),auth.groups(b)),(GroupsResult(List(GroupInfo(group,"readers","a",List("a"))),Nil),GroupsResult(Nil,Nil)))
    var invitation=UUID.randomUUID()
    leaves("an invitation") { invitation=made(auth,a,Operation.Invite(group,"b")) }
    val open=auth.groups(b).invitations
    assertEquals(open.map(invite => (invite.id,invite.groupId,invite.targetId)),List((invitation,group,"b")))
    val end=Instant.parse(open.head.expiresAt); val day=Duration.ofHours(OwnerMutations.invitationHours.toLong)
    assert(end.isAfter(s.now.plus(day).minusSeconds(300)) && end.isBefore(s.now.plus(day).plusSeconds(300)),s"an invitation is open for a day: $end, at ${s.now}")
    assertEquals((shared,reads(s,"c",ofA)),((false,false),false))
    // Accepted by its target alone, with the confirmation, once.
    leaves("an invitation that is not accepted") {
      assertEquals(refusal(auth.mutate(b,asked(Operation.AcceptInvite(invitation,false)))),Some(DomainError("invalid","explicit sharing confirmation required")))
      assertEquals(refusal(auth.mutate(c,asked(Operation.AcceptInvite(invitation,true)))),Some(DomainError("not-found","invitation not found")))
      assertEquals(refusal(auth.mutate(b,asked(Operation.AcceptInvite(UUID.randomUUID(),true)))),Some(DomainError("not-found","invitation not found")))
    }
    assertEquals(shared,(false,false))
    secures("an accepted invitation")(assertEquals(made(auth,b,Operation.AcceptInvite(invitation,true)),group))
    assertEquals((shared,reads(s,"c",ofA)),((true,true),false))
    assertEquals((auth.groups(b),auth.groups(a)),(GroupsResult(List(GroupInfo(group,"readers","a",List("a","b"))),Nil),GroupsResult(List(GroupInfo(group,"readers","a",List("a","b"))),Nil)))
    assertEquals(refusal(auth.mutate(b,asked(Operation.AcceptInvite(invitation,true)))),Some(DomainError("not-found","invitation not found")))
    // A member that accepts another invitation to its group is the member it was, and the invitation is open no longer.
    val again=made(auth,a,Operation.Invite(group,"b"))
    leaves("an invitation that a member of its group accepts")(assertEquals(made(auth,b,Operation.AcceptInvite(again,true)),group))
    assertEquals((auth.groups(b),shared),(GroupsResult(List(GroupInfo(group,"readers","a",List("a","b"))),Nil),(true,true)))
    // The owner's alone, and what the owner may not do.
    leaves("what a group's rules refuse") {
      List[(Identity,Operation,DomainError)]((b,Operation.Invite(group,"c"),DomainError("not-found","group not found")),(b,Operation.RemoveMember(group,"a"),DomainError("not-found","group not found")),
        (b,Operation.DeleteGroup(group),DomainError("not-found","group not found")),(a,Operation.Invite(group,"nobody"),DomainError("not-found","user not found")),
        (a,Operation.Invite(UUID.randomUUID(),"b"),DomainError("not-found","group not found")),(a,Operation.RemoveMember(group,"a"),DomainError("invalid","owner cannot be removed")),
        (a,Operation.LeaveGroup(group),DomainError("invalid","owner must delete group")),(a,Operation.CreateGroup(""),DomainError("invalid","invalid text length")),
        (a,Operation.CreateGroup("x"*129),DomainError("invalid","invalid text length"))).foreach { (who,operation,refused) =>
        assertEquals(refusal(auth.mutate(who,asked(operation))),Some(refused),s"${who.user.id}: $operation")
      }
    }
    s.disable("c")
    assertEquals(refusal(auth.mutate(a,asked(Operation.Invite(group,"c")))),Some(DomainError("not-found","user not found")),"a user that is not enabled is not invited")
    s.enable("c")
    assertEquals((shared,auth.groups(c)),((true,true),GroupsResult(Nil,Nil)))
    // A member leaves; invited again and accepted, it is removed by the owner.
    secures("a member that leaves")(assertEquals(made(auth,b,Operation.LeaveGroup(group)),group))
    assertEquals((shared,auth.groups(b)),((false,false),GroupsResult(Nil,Nil)))
    leaves("a leave and a removal of one that is no member") { made(auth,b,Operation.LeaveGroup(group)); made(auth,a,Operation.RemoveMember(group,"b")) }
    made(auth,b,Operation.AcceptInvite(made(auth,a,Operation.Invite(group,"b")),true))
    assertEquals(shared,(true,true))
    secures("a member that the owner removes")(assertEquals(made(auth,a,Operation.RemoveMember(group,"b")),group))
    assertEquals(shared,(false,false))
    // The group deleted: its memberships and its invitations go with it.
    made(auth,b,Operation.AcceptInvite(made(auth,a,Operation.Invite(group,"b")),true))
    val pending=made(auth,a,Operation.Invite(group,"c"))
    assertEquals((shared,auth.groups(c).invitations.map(_.id)),((true,true),List(pending)))
    secures("a deleted group, by its memberships")(assertEquals(made(auth,a,Operation.DeleteGroup(group)),group))
    assertEquals((shared,auth.groups(a),auth.groups(b),auth.groups(c)),((false,false),GroupsResult(Nil,Nil),GroupsResult(Nil,Nil),GroupsResult(Nil,Nil)))
    assertEquals(refusal(auth.mutate(c,asked(Operation.AcceptInvite(pending,true)))),Some(DomainError("not-found","invitation not found")))
  }}
  on(StorePart.Accounts)("an invitation is open until its end has passed by the store's clock: after its end it is no longer listed to its target, is refused not-found when its target accepts it, which gives no membership and keeps no receipt, and is not counted among its group's open invitations; an invitation made after that end is open, and is accepted") { store { s =>
    val auth=s.auth(s.config)
    val (_,a)=session(auth,"a"); val (_,b)=session(auth,"b")
    val group=made(auth,a,Operation.CreateGroup("readers"))
    val ended=made(auth,a,Operation.Invite(group,"b"))
    /** The open invitations to the group as a unit of its owner counts them, and those listed to `b`. */
    def open=(s.mutations.mutate("a")(_.invitations(group)),auth.groups(b).invitations.map(_.id))
    assertEquals(open,(1,List(ended)))
    s.endInvitation(ended)
    assertEquals((open,s.mutations.mutate("b")(_.invitation(ended))),((0,Nil),None))
    assertEquals(refusal(auth.mutate(b,asked(Operation.AcceptInvite(ended,true)))),Some(DomainError("not-found","invitation not found")))
    assertEquals((auth.groups(b),auth.groups(a).groups.map(_.members),s.receipts("b")),(GroupsResult(Nil,Nil),List(List("a")),0))
    // An invitation that is made after that end is open.
    val fresh=made(auth,a,Operation.Invite(group,"b"))
    assertEquals(open,(1,List(fresh)))
    assertEquals((made(auth,b,Operation.AcceptInvite(fresh,true)),auth.groups(b).groups.map(_.members),open),(group,List(List("a","b")),(0,Nil)))
  }}
  on(StorePart.Accounts)("a user is a member of at most a hundred groups, by a group of its own and by an invitation it accepts, and a group has at most a hundred open invitations; the list of a user's groups and of the invitations to it is in the order of their ids, and cut at a hundred") { store { s =>
    val auth=s.auth(s.config)
    val (_,a)=session(auth,"a"); val (_,b)=session(auth,"b"); val (_,c)=session(auth,"c")
    val groups=List.tabulate(100)(n => made(auth,a,Operation.CreateGroup(s"group $n")))
    assertEquals(refusal(auth.mutate(a,asked(Operation.CreateGroup("one too many")))),Some(DomainError("invalid","group limit")))
    assertEquals(auth.groups(a).groups.map(_.id),groups.sortBy(_.toString))
    val (first,second)=(made(auth,b,Operation.CreateGroup("b's first")),made(auth,b,Operation.CreateGroup("b's second")))
    assertEquals(refusal(auth.mutate(a,asked(Operation.AcceptInvite(made(auth,b,Operation.Invite(first,"a")),true)))),Some(DomainError("invalid","group limit")))
    assertEquals(auth.groups(b).groups.map(group => (group.id,group.members)).toSet,Set((first,List("b")),(second,List("b"))))
    val invitations=List.tabulate(100)(_ => made(auth,b,Operation.Invite(second,"c")))
    assertEquals(refusal(auth.mutate(b,asked(Operation.Invite(second,"c")))),Some(DomainError("invalid","invitation limit")))
    val another=made(auth,b,Operation.Invite(first,"c"))
    assertEquals(auth.groups(c).invitations.map(_.id),(another::invitations).sortBy(_.toString).take(100))
    // An invitation that is accepted is open no longer: the group takes another.
    made(auth,c,Operation.AcceptInvite(invitations.head,true))
    made(auth,b,Operation.Invite(second,"c"))
  }}
  on(StorePart.Accounts)("a mint and a revocation, by the WebSocket's mutation and by the account plane, advance neither epoch; the token works from its mint to its revocation, with the scopes it was given; the WebSocket's two keep their receipts and the account plane's keep none; a mint's and a revocation's refusals leave nothing") { store { s =>
    val auth=s.auth(s.config)
    val (_,a)=session(auth,"a"); val (_,b)=session(auth,"b")
    val before=(s.epochs.security(),s.epochs.indexing())
    val socket=minted(auth.mutate(a,asked(Operation.MintToken("by the socket",List(Scope.Read,Scope.Raw)))))
    val plane=auth.issueAccountToken(a,"by the account plane",Vector("Read",JobOperations.scope),actor("a"),true)
    assertEquals(s.receipts("a"),1,"the WebSocket's mint keeps its receipt, the account plane's none")
    val (bySocket,byPlane)=(auth.bearer(socket.secret.getOrElse(fail("a mint answers its secret"))),auth.bearer(plane.secret))
    assertEquals((bySocket.user,bySocket.browser,bySocket.token),(UserInfo("a","a",List(Scope.Read,Scope.Raw)),false,Some(TokenAuthority(socket.token.id,false))))
    assertEquals((byPlane.user,byPlane.token,plane.token.scopes,plane.token.source),(UserInfo("a","a",List(Scope.Read)),Some(TokenAuthority(UUID.fromString(plane.token.id),true)),Vector("Read",JobOperations.scope),"issued"))
    assertEquals(auth.tokens(a).tokens.map(listed => (listed.info.id.toString,listed.source==TokenSource.Issued,listed.info.revoked)).toSet,Set((socket.token.id.toString,true,false),(plane.token.id,true,false)))
    // What a mint refuses, on each plane: nothing is minted, no receipt is kept.
    assertEquals(intercept[AccountFailure](auth.issueAccountToken(a,"refused",Vector("Read"),actor("b"),false)).code,"conflict")
    List[() => Any](() => auth.issueAccountToken(a,"refused",Vector("Read",JobOperations.scope),actor("a"),false),() => auth.issueAccountToken(a,"refused",Vector("Raw"),actor("a"),true),
      () => auth.mutate(a,asked(Operation.MintToken("refused",List(Scope.Raw)))),() => auth.mutate(a,asked(Operation.MintToken("refused",Nil)))).foreach(mint => assertEquals(refusal(mint()),Some(DomainError("invalid","invalid scopes"))))
    assertEquals(refusal(auth.mutate(a,asked(Operation.MintToken("",List(Scope.Read))))),Some(DomainError("invalid","invalid text length")))
    assertEquals(refusal(auth.mutate(bySocket,asked(Operation.MintToken("by a token",List(Scope.Read))))),Some(DomainError("forbidden","browser session required")))
    assertEquals((auth.tokens(a).tokens.size,s.receipts("a")),(2,1))
    // What a revocation refuses: another owner's token and one that is none, by each plane.
    List[() => Any](() => auth.mutate(b,asked(Operation.RevokeToken(socket.token.id))),() => auth.mutate(a,asked(Operation.RevokeToken(UUID.randomUUID()))),
      () => auth.revokeAccountToken(b,plane.token.id,actor("b")),() => auth.revokeAccountToken(a,"no id of a token",actor("a"))).foreach(revocation => assertEquals(refusal(revocation()),Some(DomainError("not-found","token not found"))))
    assertEquals(intercept[AccountFailure](auth.revokeAccountToken(a,plane.token.id,actor("b"))).code,"conflict")
    assertEquals((auth.bearer(socket.secret.get),auth.bearer(plane.secret),s.receipts("a"),s.receipts("b")),(bySocket,byPlane,1,0))
    // Each plane revokes the other's token: the account plane by the id in any case of its letters.
    auth.revokeAccountToken(a,socket.token.id.toString.toUpperCase,actor("a"))
    val revoke=asked(Operation.RevokeToken(UUID.fromString(plane.token.id)))
    assertEquals(auth.mutate(a,revoke),Result.Mutation(MutationReceipt(revoke.requestId,"RevokeToken",Some(UUID.fromString(plane.token.id)))))
    assertEquals((refusal(auth.bearer(socket.secret.get)),refusal(auth.bearer(plane.secret)),s.receipts("a")),(bearerRefused,bearerRefused,2))
    assertEquals(auth.tokens(a).tokens.map(_.info.revoked),List(true,true))
    assertEquals((s.epochs.security(),s.epochs.indexing()),before,"a mint and a revocation advance neither epoch")
  }}
  on(StorePart.Accounts)("the WebSocket's sign-out ends its session and no other, in the unit of its receipt, and advances the security epoch; its repeat is answered the stored result; a sign-out of a session that is not live, of a user that is not enabled and by a token is refused, ends nothing and keeps no receipt") { store { s =>
    val auth=s.auth(s.config)
    val (first,ended)=session(auth,"a"); val (second,kept)=session(auth,"a"); val (other,another)=session(auth,"b")
    val security=s.epochs.security()
    val logout=asked(Operation.Logout())
    val answered=Result.Mutation(MutationReceipt(logout.requestId,"Logout",None))
    assertEquals(auth.mutate(ended,logout),answered)
    assert(s.epochs.security()>security,"a sign-out advances the security epoch")
    assertEquals((refusal(auth.browser(first)),auth.browser(second),auth.browser(other),s.receipts("a")),(sessionRefused,kept,another,1))
    val after=(s.epochs.security(),s.receipts("a"),s.receipts("b"))
    assertEquals((auth.mutate(ended,logout),auth.receipt(kept,logout.requestId)),(answered,answered))
    assertEquals(refusal(auth.mutate(ended,asked(Operation.Logout()))),sessionRefused)
    s.disable("b")
    assertEquals(refusal(auth.mutate(another,asked(Operation.Logout()))),Some(DomainError("unauthorized","session revoked")))
    s.enable("b")
    val token=minted(auth.mutate(kept,asked(Operation.MintToken("agent",List(Scope.Read)))))
    assertEquals(refusal(auth.mutate(auth.bearer(token.secret.get),asked(Operation.Logout()))),Some(DomainError("forbidden","browser session required")))
    assertEquals((auth.browser(second),auth.browser(other),s.receipts("a"),s.receipts("b")),(kept,another,after._2+1,after._3))
  }}
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs,StorePart.OwnerProfileSwitch)("a profile switch binds the owner target epoch and commits the target, supersession and receipt without backfill") { store { seed =>
    val running=ingested(seed,"a")
    val claim=seed.archive.claim(seed.catalog.knownProfiles,ClaimScope.Owner("a"),300).get
    assertEquals(claim.jobId,running.jobId)
    val queued=ingested(seed,"a")
    val other=ingested(seed,"b")
    val next=seed.config.copy(annotation=seed.config.annotation.copy(model="owner-profile-switch-next"))
    val s=seed.under(next)
    val auth=s.auth(next)
    val a=session(auth,"a")._2
    def plan = auth.previewOwnerProfileSwitch(a)
    def apply(request: OwnerProfileSwitch.Apply): Unit = auth.applyOwnerProfileSwitch(a,request,actor("a"))
    def request(preview: OwnerProfileSwitch.Preview): OwnerProfileSwitch.Apply = OwnerProfileSwitch.Apply(UUID.randomUUID(),preview.targetProfile,preview.selectionHash)
    val stale=plan
    assertEquals((stale.currentProfile,stale.targetProfile),(seed.config.profile,next.profile))
    val advanced=s.queue.owners("a").targetEpoch+1
    s.targetEpoch("a",advanced)
    val fresh=plan
    assertNotEquals(fresh.selectionHash,stale.selectionHash)
    val before=(s.queue.owners,s.queueRow(running.jobId),s.queueRow(queued.jobId),s.queueRow(other.jobId),s.receipts("a"))
    def state = (s.queue.owners,s.queueRow(running.jobId),s.queueRow(queued.jobId),s.queueRow(other.jobId),s.receipts("a"))
    assertEquals(intercept[DomainError](apply(request(stale))).code,"conflict")
    assertEquals(state,before)
    val chosen=request(fresh)
    val receipt=Result.Mutation(MutationReceipt(chosen.requestId,OwnerProfileSwitch.operation,None))
    intercept[Abandoned] {
      s.mutations.mutate("a") { unit =>
        unit.receipted(chosen.requestId,chosen.digest,None) { unit.profileSwitch(chosen); receipt }
        throw new Abandoned
      }
    }
    assertEquals(state,before)
    assertEquals(refusal(auth.receipt(a,chosen.requestId)),Some(DomainError("not-found","receipt not found")))
    apply(chosen)
    assertEquals(s.queue.owners("a"),before._1("a").copy(profile=next.profile,targetEpoch=advanced+1))
    assertEquals(s.queueRow(other.jobId),before._4)
    List((running.jobId,before._2),(queued.jobId,before._3)).foreach { (id,old) =>
      assertEquals(s.queueRow(id),old.copy(state=JobState.Failed,error=Some(OwnerProfileSwitch.superseded),fence=old.fence+1,until=None))
    }
    assertEquals(s.queue.rows.map(_.job.id).toSet,Set(running.jobId,queued.jobId,other.jobId))
    assertEquals(auth.receipt(a,chosen.requestId),receipt)
    val committed=state
    apply(chosen)
    assertEquals(intercept[DomainError](apply(request(plan))).code,"conflict")
    assertEquals(state,committed)
  }}
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs,StorePart.BulkRetry)("nine operations judge no browser's session in their unit: for a session that was signed out after its request was resolved each of them is executed, or refused by its own rule; a mint, a revocation, a rebuild, a mass retry, a sign-out and the profile switch judge the session in their unit, and are refused") { store { s =>
    val auth=s.auth(s.config)
    val (cookie,gone)=session(auth,"a"); val (_,live)=session(auth,"a"); val (_,b)=session(auth,"b")
    val own=made(auth,live,Operation.CreateGroup("a's"))
    val theirs=made(auth,b,Operation.CreateGroup("b's"))
    val invitation=made(auth,b,Operation.Invite(theirs,"a"))
    val (job,doomed)=(failedJob(s,"a"),ingested(s,"a").sessionId)
    auth.logout(gone)
    assertEquals(refusal(auth.browser(cookie)),sessionRefused)
    // The six.
    List(Operation.MintToken("refused",List(Scope.Read)),Operation.RevokeToken(UUID.randomUUID()),Operation.ApplyOwnerReindex(s.config.profile,"0"*64,true),Operation.ApplyMassRetry(s.config.profile,"0"*64,true),Operation.Logout())
      .foreach(operation => assertEquals(refusal(auth.mutate(gone,asked(operation))),sessionRefused,operation.toString))
    assertEquals(refusal(auth.applyOwnerProfileSwitch(gone,OwnerProfileSwitch.Apply(UUID.randomUUID(),"0"*64,"0"*64),actor("a"))),sessionRefused)
    assertEquals(s.receipts("a"),1)
    // The nine.
    val made0=made(auth,gone,Operation.CreateGroup("by a session that is gone"))
    assertEquals(auth.groups(live).groups.map(_.id).toSet,Set(own,made0))
    val invited=made(auth,gone,Operation.Invite(own,"b"))
    assertEquals(auth.groups(b).invitations.map(_.id),List(invited))
    assertEquals(made(auth,gone,Operation.AcceptInvite(invitation,true)),theirs)
    assertEquals(auth.groups(b).groups.map(group => (group.id,group.members)),List((theirs,List("a","b"))))
    assertEquals(made(auth,gone,Operation.LeaveGroup(theirs)),theirs)
    assertEquals(auth.groups(b).groups.map(group => (group.id,group.members)),List((theirs,List("b"))))
    made(auth,b,Operation.AcceptInvite(invited,true))
    assertEquals(made(auth,gone,Operation.RemoveMember(own,"b")),own)
    assertEquals(auth.groups(b).groups.map(_.id),List(theirs))
    assertEquals(made(auth,gone,Operation.DeleteGroup(own)),own)
    assertEquals(auth.groups(live).groups.map(_.id),List(made0))
    val fence=s.queueRow(job).fence
    assertEquals(made(auth,gone,Operation.RetryJob(job)),job)
    assertEquals((s.queueRow(job).state,s.queueRow(job).fence),(JobState.Queued,fence+1))
    assertEquals(auth.mutate(gone,asked(Operation.ApplyRetryFailed(s.config.profile,"0"*64,true))),retryRefused)
    assertEquals(made(auth,gone,Operation.Purge(doomed)),doomed)
    assert(!reads(s,"a",doomed))
    assertEquals(refusal(auth.browser(cookie)),sessionRefused)
  }}
  // Design amendment A4 of the credential store's move, at a job mutation (at a resolution: CredentialsContract).
  // Nothing revokes a token for its owner's state, and the shared account library judges a token's owner by the
  // directory of the process that checks: a process whose declaration is older than the last start's, and still has
  // the owner enabled, is not fenced by the library. The owner's projection row fences it, which the installing
  // start writes for every process and a token's job mutation shares in its unit (Auth.currentToken).
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs)("after a start with another declaration disabled the owner, a process that still declares the owner enabled refuses a job mutation of the owner's token that was authenticated before that start: nothing is retried, recorded, charged or revoked; after a start that declares the owner enabled again the same identity operates") { store { s =>
    val declared=s.config
    val auth=s.auth(declared,new JobBudget(jobLimits.copy(retryJob=1),Clock.systemUTC()))
    val (authenticated,token)=operator(auth,session(auth,"a")._2)
    val job=failedJob(s,"a")
    val before=s.queueRow(job)
    // Another process's start, whose declaration has `a` disabled. `auth` keeps the declaration it began with.
    started(s,declared.copy(users=declared.users.map(user => if(user.id=="a") user.copy(enabled=false) else user)))
    assert(auth.declared.user("a").exists(_.enabled),"the process still declares the owner enabled")
    val retry=asked(Operation.RetryJob(job))
    assertEquals((refusal(auth.mutate(authenticated,retry)),refusal(auth.operateJob(authenticated,retry)),refusal(auth.mutate(authenticated,asked(Operation.ApplyRetryFailed(declared.profile,"0"*64,true))))),(bearerRefused,bearerRefused,bearerRefused))
    assertEquals((s.queueRow(job),s.receipts("a"),s.accounts.read(_.accounts.tokens("a")).map(stored => (stored.id,stored.revoked))),(before,0,Vector((token.toString,false))))
    started(s,declared)
    assertEquals(auth.operateJob(authenticated,retry),Receipted(Result.Mutation(MutationReceipt(retry.requestId,"RetryJob",Some(job))),false,Some(token)))
    assertEquals((s.queueRow(job).state,s.queueRow(job).fence,s.receipts("a")),(JobState.Queued,before.fence+1,1))
    // The refused attempts were not charged: the budget's one retry was the one that operated.
    intercept[JobLimitReached](auth.mutate(authenticated,asked(Operation.RetryJob(job))))
  }}
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs,StorePart.BulkRetry)("every fresh attempt of a token's job mutation is charged to its owner's budget of the operation, whatever its outcome: one that is refused by the operation's rule, and one whose refusal is recorded; a repeat that is answered its stored result, by the token or by another of the owner's, and a request id bound to another operation are not charged; a budget that is spent refuses before any effect; a browser's mutation is never charged") { store { s =>
    val auth=s.auth(s.config,new JobBudget(jobLimits,Clock.systemUTC()))
    val (_,a)=session(auth,"a")
    val (first,firstToken)=operator(auth,a); val (second,_)=operator(auth,a)
    val job=failedJob(s,"a")
    (1 to 3).foreach(_ => made(auth,a,Operation.RetryJob(job)))
    // The first fresh attempt of the budget's two.
    val request=asked(Operation.RetryJob(job))
    val stored=auth.operateJob(first,request)
    assertEquals(stored,Receipted(Result.Mutation(MutationReceipt(request.requestId,"RetryJob",Some(job))),false,Some(firstToken)))
    // Repeats and bound ids, as many as there are: none is charged, and the first executor stays the receipt's.
    val replayed=stored.copy(replayed=true)
    (1 to 3).foreach { _ =>
      assertEquals((auth.operateJob(first,request),auth.operateJob(second,request)),(replayed,replayed))
      assertEquals(refusal(auth.mutate(second,request.copy(operation=Operation.ApplyRetryFailed(s.config.profile,"0"*64,true)))),boundElsewhere)
    }
    // The second: refused by the operation's rule, and counted.
    assertEquals(refusal(auth.mutate(second,asked(Operation.RetryJob(UUID.randomUUID())))),Some(DomainError("not-found","job not found")))
    // The budget is spent: a third is refused before any effect, by either token, and keeps no receipt.
    val spent=(s.queueRow(job),s.receipts("a"))
    List(first,second).foreach(token => intercept[JobLimitReached](auth.mutate(token,asked(Operation.RetryJob(job)))))
    assertEquals(((s.queueRow(job),s.receipts("a")),auth.operateJob(second,request)),(spent,replayed))
    // Each operation has its own budget, and a recorded refusal counts.
    val stale=Operation.ApplyRetryFailed(s.config.profile,"0"*64,true)
    (1 to 2).foreach(_ => assertEquals(auth.mutate(first,asked(stale)),retryRefused))
    intercept[JobLimitReached](auth.mutate(second,asked(stale)))
    assertEquals(s.receipts("a"),spent._2+2)
    // A browser's mutation is not counted.
    made(auth,a,Operation.RetryJob(job))
  }}
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs)("a token's job mutation holds its owner's projection row from its check to its end: a disabling of the owner beside it takes effect after the mutation, which is executed and recorded") { store { s =>
    val clock=new HeldClock
    val auth=s.auth(s.config,new JobBudget(jobLimits,clock))
    val (operating,token)=operator(auth,session(auth,"a")._2)
    val job=failedJob(s,"a")
    val retry=asked(Operation.RetryJob(job))
    // The mutation is held at its charge: inside its unit, after its token was judged.
    clock.hold()
    val (_,mutation)=UploadHooks.started("owner-mutations-held-charge")(auth.operateJob(operating,retry))
    val disabling=try {
      assert(clock.reached(mutation),"the mutation came to its charge")
      s.arriving(s.disable("a"))
    } catch { case failure: Throwable =>
      // Both participants are let go and observed: the mutation's own outcome is kept beside the failure.
      clock.release()
      scala.util.Try(UploadHooks.outcome(mutation)).failed.filter(_ ne failure).foreach(failure.addSuppressed)
      throw failure
    }
    clock.release()
    // Both participants are observed before either failure is raised: the disable's outcome is kept beside the mutation's.
    val mutated=scala.util.Try(UploadHooks.outcome(mutation))
    val disabled=scala.util.Try(disabling.outcome)
    try assertEquals(mutated.get,Receipted(Result.Mutation(MutationReceipt(retry.requestId,"RetryJob",Some(job))),false,Some(token)))
    catch { case failure: Throwable =>
      disabled.failed.filter(_ ne failure).foreach(failure.addSuppressed)
      throw failure
    }
    disabled.get
    assertEquals((s.queue.owners("a").enabled,s.queueRow(job).state,s.receipts("a")),(false,JobState.Queued,1))
    assertEquals(refusal(auth.mutate(operating,asked(Operation.RetryJob(job)))),bearerRefused)
  }}
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs,StorePart.BulkRetry)("the retry of an owner's failed jobs applies the plan it was previewed with, once: the failed jobs of the owner's current revisions are queued again and no other; its repeat is answered the stored result; an apply by a plan that is no longer the selection is refused, the refusal is recorded as the request's result and answered again; one without the confirmation is refused and records nothing") { store { s =>
    val auth=s.auth(s.config)
    val (_,a)=session(auth,"a")
    val failed=List(failedJob(s,"a"),failedJob(s,"a")); val (waiting,foreign)=(ingested(s,"a").jobId,failedJob(s,"b"))
    // A failed job of a revision that is no longer its source's head: the plan counts it apart, and no retry is its.
    val moved=source()
    val superseded=s.archive.ingest("a",revision(moved,0,question)).jobId
    s.plant(superseded)(_.copy(state=JobState.Failed,attempts=Jobs.attemptLimit,until=None,error=Some("model-http")))
    val head=s.archive.ingest("a",revision(moved,1,answered)).jobId
    val older=s.queueRow(superseded)
    val fences=failed.map(s.queueRow(_).fence)
    val plan=auth.previewRetryFailed(a)
    assertEquals((plan.targetProfile,plan.counts,older.state),(s.config.profile,RetryFailedCounts(2L,1L,0L,0L,2L,0L,0L),JobState.Failed))
    assertEquals(auth.previewRetryFailed(a),plan,"a plan is the same while nothing changed")
    assertEquals(refusal(auth.mutate(a,asked(Operation.ApplyRetryFailed(plan.targetProfile,plan.selectionHash,false)))),Some(DomainError("invalid","valid retry hash and explicit confirmation required")))
    assertEquals((failed.map(s.queueRow(_).state),s.receipts("a")),(List(JobState.Failed,JobState.Failed),0))
    val apply=asked(Operation.ApplyRetryFailed(plan.targetProfile,plan.selectionHash,true))
    val applied=Result.RetryFailed(RetryFailedResult(apply.requestId,plan.targetProfile,2L,plan.counts))
    assertEquals(auth.mutate(a,apply),applied)
    assertEquals(failed.map(job => (s.queueRow(job).state,s.queueRow(job).attempts,s.queueRow(job).bulk)),List((JobState.Queued,0,Some(true)),(JobState.Queued,0,Some(true))))
    assertEquals((failed.map(s.queueRow(_).fence),s.queueRow(waiting).state,s.queueRow(foreign).state),(fences.map(_+1),JobState.Queued,JobState.Failed))
    assertEquals((s.queueRow(superseded),s.queueRow(head).state),(older,JobState.Queued),"the failed job of the older revision is as it was")
    assertEquals((auth.mutate(a,apply),auth.receipt(a,apply.requestId),failed.map(s.queueRow(_).fence),s.receipts("a")),(applied,applied,fences.map(_+1),1))
    assertEquals(auth.previewRetryFailed(a).counts,RetryFailedCounts(0L,1L,0L,0L,4L,0L,0L))
    // The plan is no longer the selection: refused, recorded, and the request's result from then on.
    val stale=asked(Operation.ApplyRetryFailed(plan.targetProfile,plan.selectionHash,true))
    assertEquals((auth.mutate(a,stale),auth.mutate(a,stale),auth.receipt(a,stale.requestId),s.receipts("a")),(retryRefused,retryRefused,retryRefused,2))
    assertEquals(failed.map(s.queueRow(_).fence),fences.map(_+1))
  }}
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs,StorePart.OwnerRebuild)("an owner's rebuild applies the plan it was previewed with, once, and its status is read under the request's id; its repeat is answered the stored result; an apply by a plan that is no longer the selection is refused and the refusal recorded; the plan, the apply and the status judge the browser's session in their unit") { store { s =>
    val auth=s.auth(s.config)
    val (_,a)=session(auth,"a")
    val head=ingested(s,"a")
    val plan=auth.previewOwnerReindex(a)
    assertEquals((plan.currentTargetProfile,plan.targetProfile,plan.heads,plan.replacements),(s.config.profile,s.config.profile,1L,1L))
    val apply=asked(Operation.ApplyOwnerReindex(plan.targetProfile,plan.selectionHash,true))
    val applied=auth.mutate(a,apply)
    assertEquals(applied,Result.OwnerReindexed(OwnerReindexResult(apply.requestId,plan.targetProfile,1L,1L,0L,0L)))
    val status=auth.reindexStatus(a,apply.requestId)
    assertEquals((status.requestId,status.targetProfile,status.total,status.complete,status.pending),(apply.requestId,plan.targetProfile,1L,0L,1L))
    assertEquals((auth.mutate(a,apply),auth.receipt(a,apply.requestId),auth.reindexStatus(a,apply.requestId),s.receipts("a")),(applied,applied,status,1))
    val stale=asked(Operation.ApplyOwnerReindex(plan.targetProfile,plan.selectionHash,true))
    val refused=Result.Error(Failure("conflict","owner reindex selection changed; preview again"))
    assertEquals((auth.mutate(a,stale),auth.mutate(a,stale),auth.receipt(a,stale.requestId),s.receipts("a")),(refused,refused,refused,2))
    assertEquals((refusal(auth.reindexStatus(a,stale.requestId)),auth.reindexStatus(a,apply.requestId)),(Some(DomainError("not-found","rebuild request not found")),status))
    assertEquals(s.queueRow(head.jobId).state,JobState.Queued)
    auth.logout(a)
    List[() => Any](() => auth.previewOwnerReindex(a),() => auth.reindexStatus(a,apply.requestId),() => auth.mutate(a,asked(Operation.ApplyOwnerReindex(plan.targetProfile,plan.selectionHash,true))))
      .foreach(read => assertEquals(refusal(read()),sessionRefused))
  }}
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs,StorePart.OwnerRebuild)("an owner's rebuild that is applied without the confirmation, or with a text that is no hash, is refused invalid with the one text of every store: nothing is rebuilt and no receipt is kept, and the request's id is free for the same plan with the confirmation") { store { s =>
    val auth=s.auth(s.config)
    val (_,a)=session(auth,"a")
    val head=ingested(s,"a")
    val plan=auth.previewOwnerReindex(a)
    val before=(s.queue.owners("a"),s.queueRow(head.jobId))
    val invalid=Some(DomainError("invalid","valid rebuild selection and explicit confirmation required"))
    val unconfirmed=asked(Operation.ApplyOwnerReindex(plan.targetProfile,plan.selectionHash,false))
    assertEquals((refusal(auth.mutate(a,unconfirmed)),refusal(auth.mutate(a,asked(Operation.ApplyOwnerReindex(plan.targetProfile,"no hash of a selection",true))))),(invalid,invalid))
    assertEquals(((s.queue.owners("a"),s.queueRow(head.jobId)),s.receipts("a"),refusal(auth.receipt(a,unconfirmed.requestId)),auth.previewOwnerReindex(a)),(before,0,Some(DomainError("not-found","receipt not found")),plan))
    val confirmed=unconfirmed.copy(operation=Operation.ApplyOwnerReindex(plan.targetProfile,plan.selectionHash,true))
    assertEquals((auth.mutate(a,confirmed),s.receipts("a")),(Result.OwnerReindexed(OwnerReindexResult(confirmed.requestId,plan.targetProfile,1L,1L,0L,0L)),1))
  }}
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs,StorePart.OwnerRebuild)("a refused first ingest cannot change rebuild selection or jobs") { store { s =>
    val owner="a"
    val before=s.reindex.preview(owner)
    val request=Fixtures.snapshot().copy(expectedRevision=1)
    assertEquals(intercept[DomainError](s.archive.ingest(owner,request)).code,"conflict")
    val queue=s.queue
    assertEquals(s.reindex.preview(owner),before)
    assertEquals(s.reindex.apply(owner,UUID.randomUUID(),before.targetProfile,before.selectionHash,true).heads,0L)
    assertEquals(s.queue.rows,queue.rows)
  }}

  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs,StorePart.OwnerRebuild)("a request id that began a rebuild answers that rebuild's outcome again and changes nothing, whatever the owner's indexing is by then: asked again in a unit of its own while the indexing is off it is answered as at first, and for another selection it is refused conflict; a request under an id that began none is refused forbidden then, and so is a plan; an owner that is not enabled is refused unauthorized before its request id is looked up, the repeat and a plan") { store { s =>
    val auth=s.auth(s.config)
    val (_,a)=session(auth,"a")
    val head=ingested(s,"a")
    val plan=auth.previewOwnerReindex(a)
    val request=UUID.randomUUID()
    def rebuilt(id: UUID,selection: String): OwnerReindexOutcome = s.mutations.mutate("a")(_.reindex(id,plan.targetProfile,selection,true))
    val outcome=rebuilt(request,plan.selectionHash)
    assertEquals(outcome,OwnerReindexOutcome(request,plan.targetProfile,1L,1L,0L,0L))
    s.chooseIndexing("a",false)
    def state()=(s.queue.owners("a"),s.queueRow(head.jobId),auth.reindexStatus(a,request),s.epochs.security(),s.epochs.indexing())
    val before=state()
    assertEquals((before._1.allowed,before._3.total),(false,1L))
    val off=Some(DomainError("forbidden","indexing is disabled for this account"))
    assertEquals(rebuilt(request,plan.selectionHash),outcome)
    assertEquals(refusal(rebuilt(request,"0"*64)),Some(DomainError("conflict","rebuild request ID bound to another selection")))
    assertEquals((refusal(rebuilt(UUID.randomUUID(),plan.selectionHash)),refusal(auth.previewOwnerReindex(a))),(off,off))
    assertEquals(state(),before)
    // The owner's enabling is judged before its request id is looked up: while the owner is not enabled, the repeat
    // is refused, and so is a plan, each by the store's own judgement (a unit and a plan that judge no credential).
    s.disable("a")
    val disabled=Some(DomainError("unauthorized","owner disabled"))
    assertEquals((refusal(rebuilt(request,plan.selectionHash)),refusal(s.mutations.reindexPlan("a")(_ => ()))),(disabled,disabled))
    s.enable("a")
    assertEquals(rebuilt(request,plan.selectionHash),outcome,"enabled again, the owner's repeat is answered as before")
  }}
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs,StorePart.OwnerRebuild)("the plan of a rebuild is bound to the owner's indexing epoch: the apply of a plan that was made before the owner's indexing was turned off and on again is refused, the refusal recorded and answered again, and the owner's target and jobs are as they were; the plan made afterwards names another selection, and is applied") { store { s =>
    val auth=s.auth(s.config)
    val (_,a)=session(auth,"a")
    val head=ingested(s,"a")
    val plan=auth.previewOwnerReindex(a)
    s.chooseIndexing("a",false); s.chooseIndexing("a",true)
    val before=(s.queue.owners("a"),s.queueRow(head.jobId))
    val stale=asked(Operation.ApplyOwnerReindex(plan.targetProfile,plan.selectionHash,true))
    val refused=Result.Error(Failure("conflict","owner reindex selection changed; preview again"))
    assertEquals((auth.mutate(a,stale),auth.mutate(a,stale),auth.receipt(a,stale.requestId),s.receipts("a")),(refused,refused,refused,1))
    assertEquals(((s.queue.owners("a"),s.queueRow(head.jobId)),refusal(auth.reindexStatus(a,stale.requestId))),(before,Some(DomainError("not-found","rebuild request not found"))))
    val current=auth.previewOwnerReindex(a)
    assertEquals((current.selectionHash==plan.selectionHash,current.copy(selectionHash=plan.selectionHash)),(false,plan))
    val apply=asked(Operation.ApplyOwnerReindex(current.targetProfile,current.selectionHash,true))
    assertEquals(auth.mutate(a,apply),Result.OwnerReindexed(OwnerReindexResult(apply.requestId,current.targetProfile,1L,1L,0L,0L)))
    assertEquals((s.queue.owners("a").targetEpoch,s.queueRow(head.jobId).state),(before._1.targetEpoch+1,JobState.Queued))
  }}
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs)("the owner's purge makes its source unreadable, removes its job and advances the security epoch, in the unit of its receipt; a source of another owner and one that is none are refused, purge nothing and keep no receipt; the purge of a purged source is recorded and advances nothing") { store { s =>
    val auth=s.auth(s.config)
    val (_,a)=session(auth,"a")
    val (mine,theirs)=(ingested(s,"a"),ingested(s,"b"))
    val untouched=(s.epochs.security(),s.epochs.indexing())
    List(theirs.sessionId,UUID.randomUUID()).foreach(source => assertEquals(refusal(auth.mutate(a,asked(Operation.Purge(source)))),Some(DomainError("not-found","session not found"))))
    assertEquals((reads(s,"a",mine.sessionId),reads(s,"b",theirs.sessionId),s.receipts("a"),(s.epochs.security(),s.epochs.indexing())),(true,true,0,untouched))
    assertEquals(made(auth,a,Operation.Purge(mine.sessionId)),mine.sessionId)
    assert(s.epochs.security()>untouched._1,"a purge advances the security epoch")
    assertEquals((reads(s,"a",mine.sessionId),reads(s,"b",theirs.sessionId),s.receipts("a")),(false,true,1))
    assertEquals(refusal(auth.mutate(a,asked(Operation.RetryJob(mine.jobId)))),Some(DomainError("not-found","job not found")))
    assertEquals(s.archive.claim(Set(s.config.profile),ClaimScope.Owner("a"),300),None)
    val purged=(s.epochs.security(),s.epochs.indexing())
    assertEquals(made(auth,a,Operation.Purge(mine.sessionId)),mine.sessionId)
    assertEquals(((s.epochs.security(),s.epochs.indexing()),s.receipts("a")),(purged,2))
  }}
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs,StorePart.Uploads)("a unit of an owner's mutations is atomic: of work that recorded a receipt, made a group, made an invitation to a group that was there before, accepted an invitation, issued a token and ended a session through the library's store of the unit, retried a job, purged a source that had an open upload and then threw, nothing exists; of the same work that returned, all of it exists") { store { s =>
    val auth=s.auth(s.config)
    val (cookie,ending)=session(auth,"a"); val (_,kept)=session(auth,"a"); val (_,b)=session(auth,"b"); val (_,c)=session(auth,"c")
    val (own,request,group,inviting)=(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID())
    // Before the unit: a group of the owner's; a group of `b` with an invitation to the owner; a source of `b`; a
    // failed job; and a source of the owner's with an open upload that has received a part.
    s.mutations.mutate("a")(_.created(own,"before the unit"))
    val theirs=made(auth,b,Operation.CreateGroup("b's"))
    val invitation=made(auth,b,Operation.Invite(theirs,"a"))
    val (ofB,job)=(ingested(s,"b").sessionId,failedJob(s,"a"))
    val uploads=s.uploads(s.config,UploadPolicy.production)
    val (identity,head,more)=(UploadFixtures.source(),UploadFixtures.header(3)++UploadFixtures.pi("u1","s","user","question",1),UploadFixtures.pi("a1","u1","assistant","answer",2))
    val doomed=s.archive.ingest("a",UploadFixtures.request(identity,0,head))
    val upload=uploads.open("a",UploadFixtures.declaration(identity,1,head++more,Some(head))).uploadId
    UploadFixtures.send(uploads,"a",upload,UploadFixtures.part(0,more))
    val recorded=Result.Mutation(MutationReceipt(request,"made in the unit",Some(group)))
    /** The work of the unit: the secret of the token it issued. */
    def work(unit: OwnerUnit): String = {
      val users=unit.accounts.directory(None,auth.declared)
      assertEquals(unit.receipted(request,"a digest",None) { unit.created(group,"made in the unit"); recorded },Receipted(recorded,false,None))
      unit.invited(inviting,own,"c")
      assertEquals(unit.invitation(invitation),Some(theirs))
      unit.accepted(invitation,theirs)
      val issued=unit.accounts.issue(users,Credentials.credential(kept),"made in the unit",ChronicleAccounts.stored(List(Scope.Read),false))
      unit.accounts.endSession(users,Credentials.credential(ending))
      unit.retryJob(job)
      assert(unit.purge(doomed.sessionId))
      // The unit reads what it wrote, of its own rows and of the library's.
      assertEquals((unit.owns(group),unit.memberships("a"),unit.invitations(own),unit.invitation(invitation),unit.accounts.browser(users,cookie),unit.accounts.tokens("a").map(_.id)),(true,3,1,None,None,Vector(issued.token.id)))
      issued.secret
    }
    /** The upload of the purged source, as its owner reads it. */
    def attempt()={ val status=uploads.status("a",upload); (status.phase,status.failure,status.receivedParts) }
    // The epochs; the owner's receipts; the groups and the open invitations of the three users; whether the owner
    // reads the source of `b`; the owner's tokens; the two jobs; the purged source and its upload; the ended session.
    def state()=((s.epochs.security(),s.epochs.indexing()),s.receipts("a"),(auth.groups(kept),auth.groups(b),auth.groups(c)),reads(s,"a",ofB),auth.tokens(kept).tokens,
      (s.queueRow(job),scala.util.Try(s.queueRow(doomed.jobId)).toOption),(reads(s,"a",doomed.sessionId),attempt()),refusal(auth.browser(cookie)))
    def groups(listed: GroupsResult)=(listed.groups.map(group => (group.id,group.members)).toSet,listed.invitations.map(invite => (invite.id,invite.groupId)))
    val before=state()
    assertEquals((before._2,groups(before._3._1),groups(before._3._2),before._3._3,before._4,before._5),(0,(Set((own,List("a"))),List((invitation,theirs))),(Set((theirs,List("b"))),Nil),GroupsResult(Nil,Nil),false,Nil))
    assertEquals((before._6._1.state,before._6._2.map(_.state),before._7,before._8),(JobState.Failed,Some(JobState.Queued),(true,(UploadPhase.Open,None,1)),None))
    intercept[Abandoned](s.mutations.mutate("a") { unit => work(unit); throw new Abandoned })
    assertEquals(state(),before,"nothing exists of a unit whose work threw")
    val secret=s.mutations.mutate("a")(work)
    val after=state()
    assert(after._1._1>before._1._1,"the security epoch after the unit that returned")
    assertEquals((after._2,groups(after._3._1),groups(after._3._2),groups(after._3._3),after._4,after._5.map(_.info.name)),
      (1,(Set((own,List("a")),(group,List("a")),(theirs,List("a","b"))),Nil),(Set((theirs,List("a","b"))),Nil),(Set.empty,List((inviting,own))),true,List("made in the unit")))
    assertEquals((after._6._1.state,after._6._2,after._7,after._8),(JobState.Queued,None,(false,(UploadPhase.Aborted,Some(Uploads.purged),1)),sessionRefused))
    assertEquals((auth.bearer(secret).user,auth.receipt(kept,request)),(UserInfo("a","a",List(Scope.Read)),recorded))
  }}
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs)("a step that the work attempts and that ends with a refusal the work named is undone, its group, its token and its retry, and the unit goes on with what it wrote before, reads nothing of the step and records the refusal, under a request id that is bound from then on; a failure that the work did not name ends the unit, and nothing of it exists") { store { s =>
    val auth=s.auth(s.config)
    val (_,a)=session(auth,"a")
    val job=failedJob(s,"a")
    val (earlier,inStep,later,request)=(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID())
    val refused=Result.Error(Failure("conflict","the step was refused"))
    def work(failure: Throwable)(unit: OwnerUnit): Receipted = unit.receipted(request,"a digest",None) {
      val users=unit.accounts.directory(None,auth.declared)
      unit.created(earlier,"before the step")
      val answer=unit.attempt[Result] {
        unit.created(inStep,"in the step")
        unit.accounts.issue(users,Credentials.credential(a),"in the step",ChronicleAccounts.stored(List(Scope.Read),false))
        unit.retryJob(job)
        assertEquals((unit.owns(inStep),unit.memberships("a"),unit.accounts.tokens("a").size),(true,2,1))
        throw failure
      } { case _: Refused => refused }
      assertEquals((unit.owns(earlier),unit.owns(inStep),unit.memberships("a"),unit.accounts.tokens("a")),(true,false,1,Vector.empty))
      unit.created(later,"after the step")
      answer
    }
    def state()=(s.epochs.security(),s.receipts("a"),auth.groups(a).groups.map(_.name).toSet,auth.tokens(a).tokens,s.queueRow(job))
    val before=state()
    intercept[Abandoned](s.mutations.mutate("a")(work(new Abandoned)))
    assertEquals(state(),before,"nothing exists of a unit whose step failed with what the work did not name")
    assertEquals(s.mutations.mutate("a")(work(new Refused)),Receipted(refused,false,None))
    val after=state()
    assert(after._1>before._1)
    assertEquals((after._2,after._3,after._4,after._5),(1,Set("before the step","after the step"),Nil,before._5))
    assertEquals(auth.receipt(a,request),refused)
    assertEquals(s.mutations.mutate("a")(_.receipted(request,"a digest",None)(fail("a bound request id executes nothing"))),Receipted(refused,true,None))
    assertEquals(refusal(s.mutations.mutate("a")(_.receipted(request,"another digest",None)(fail("a bound request id executes nothing")))),boundElsewhere)
  }}
  on(StorePart.Accounts)("two units of one owner's mutations never overlap, and neither does one with a unit of the account units that took the owner's mutation mutex: the later one begins once the earlier has ended, and finds what it left") { store { s =>
    val order=new java.util.concurrent.ConcurrentLinkedQueue[String]()
    val (first,second)=(UUID.randomUUID(),UUID.randomUUID())
    var arrivals=List.empty[Arrival[Boolean]]
    s.mutations.mutate("a") { unit =>
      arrivals=List(s.arriving(s.mutations.mutate("a") { later => order.add("a second unit of the owner's mutations began"); later.created(second,"made by the second"); later.owns(first) }))
      unit.created(first,"made by the first")
      order.add("the first unit ends")
    }
    assertEquals(arrivals.map(_.outcome),List(true),"the later unit reads what the earlier left")
    s.mutations.mutate("a") { unit =>
      arrivals=List(s.arriving(s.accounts.write { later => later.mutex("a"); order.add("an account unit took the owner's mutex"); later.enabled("a") }))
      assert(unit.owns(second))
      order.add("the third unit ends")
    }
    assertEquals(arrivals.map(_.outcome),List(true))
    s.accounts.write { unit =>
      unit.mutex("a")
      arrivals=List(s.arriving(s.mutations.mutate("a") { later => order.add("a unit of the owner's mutations began"); later.owns(first) && later.owns(second) }))
      order.add("the account unit ends")
    }
    assertEquals(arrivals.map(_.outcome),List(true))
    assertEquals(order.toArray.toList,List[AnyRef]("the first unit ends","a second unit of the owner's mutations began","the third unit ends","an account unit took the owner's mutex","the account unit ends","a unit of the owner's mutations began"))
  }}
  on(StorePart.Accounts)("a credential that a unit of an owner's mutations checked stays valid to the unit's end: a sign-out of the session it pinned and a disabling of the user whose row it shared wait for the unit, which reads both as it checked them to its end, and take effect once it has ended") { store { s =>
    val auth=s.auth(s.config)
    val (cookie,a)=session(auth,"a"); val (other,b)=session(auth,"b")
    var signOut=Option.empty[Arrival[Unit]]; var disabling=Option.empty[Arrival[Unit]]
    s.mutations.mutate("a") { unit =>
      val users=unit.accounts.directory(None,auth.declared)
      assert(unit.shared("a") && unit.accounts.pin(users,Credentials.credential(a)))
      signOut=Some(s.arriving(auth.logout(a)))
      assert(unit.accounts.live(users,Credentials.credential(a)) && unit.enabled("a"),"the session is as the unit pinned it while the unit lasts")
    }
    signOut.get.outcome
    assertEquals((refusal(auth.browser(cookie)),auth.browser(other)),(sessionRefused,b))
    s.mutations.mutate("b") { unit =>
      val users=unit.accounts.directory(None,auth.declared)
      assert(unit.shared("b") && unit.accounts.pin(users,Credentials.credential(b)))
      disabling=Some(s.arriving(s.disable("b")))
      assert(unit.accounts.live(users,Credentials.credential(b)) && unit.enabled("b"),"the user's row is as the unit shared it while the unit lasts")
    }
    disabling.get.outcome
    assertEquals((refusal(auth.browser(other)),s.queue.owners("b").enabled),(sessionRefused,false))
  }}

  // ---- The owner's mass retry (OwnerMutations.massRetryPlan, OwnerUnit.massRetry; Auth's rules over them) ----
  // A selected job is renewed where its recorded failure is annotation-decision-unmatched and re-queued otherwise.
  // What a worker then does of either is EmbeddingSpaceJobContract's; what a reader is answered meanwhile is
  // EmbeddingSpaceSearchContract's.
  private val unmatched=MassRetryCases.unmatched
  private val massRefused=MassRetryCases.stored
  private val noCohort=MassRetryCases.noCohort
  private val ownerDisabled=Some(DomainError("unauthorized","owner disabled"))
  private val indexingOff=Some(DomainError("forbidden","indexing is disabled for this account"))
  private val notConfirmed=Some(DomainError("invalid","valid retry hash and explicit confirmation required"))
  /** A job of a new source of the owner's, Failed with the code by which a mass retry renews a job, at an attempt
    * that recorded `total` windows (None: it recorded no count). */
  protected def unmatchedJob(s: ContractStore,owner: String,total: Option[Int]): UUID = {
    val job=ingested(s,owner).jobId
    s.plant(job)(_.copy(state=JobState.Failed,attempts=1,until=None,error=Some(unmatched),total=total,completed=0))
    job
  }
  private def massRetry(plan: MassRetryPlan): ClientEnvelope = asked(Operation.ApplyMassRetry(plan.targetProfile,plan.selectionHash,true))
  /** A job as a case compares it at two moments: its row of the queue, and its run. */
  private def row(s: ContractStore,job: UUID): (QueueRow,UUID) = (s.queueRow(job),s.run(job))
  /** The selected job as a mass retry leaves it, of the row `was` that it had before: queued under the next fence,
    * with no attempt charged and its counts cleared, as bulk work; with its recorded failure where it is re-queued
    * and without one where it is renewed. Since when it waits is the apply's time, which a case reads apart. */
  private def queuedAgain(was: QueueRow,renewed: Boolean): QueueRow =
    was.copy(state=JobState.Queued,attempts=0,fence=was.fence+1,until=None,waitingSince=None,bulk=Some(true),total=None,completed=0,error=if(renewed) None else was.error,consecutive=0)

  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs,StorePart.UnchangedEpochCohort,StorePart.BulkRetry,StorePart.OwnerRebuild)("K10, MR.R1, MR.R3, MR.R11 to MR.R13 (A3.5): the mass retry of an owner's failed jobs applies the plan it was previewed with, once: the plan counts the selected jobs by their treatment, the windows that the renewed ones recorded and the renewed ones that recorded none, with the populations of Retry failed, and writes nothing; the apply answers the plan's counts, queues every selected job again under a new fence as bulk work that waits from one time, gives each renewed job another run and no recorded failure and leaves each re-queued job its run and its failure, makes the renewed jobs the request's cohort, and writes no other job; its repeat is answered the stored result and queues nothing; an apply by a plan that is no longer the selection is refused, the refusal recorded and answered again, and begins no cohort; one without the confirmation is refused and records nothing; another payload under the request's id is refused") { store { s =>
    val auth=s.auth(s.config)
    val (_,a)=session(auth,"a")
    val renewed=List(unmatchedJob(s,"a",Some(3)),unmatchedJob(s,"a",Some(5)),unmatchedJob(s,"a",None))
    val requeued=List(failedJob(s,"a"),failedJob(s,"a"))
    // A re-queued job's recorded windows are no part of the plan's windows.
    s.plant(requeued.head)(_.copy(total=Some(7),completed=2))
    val (waiting,foreign)=(ingested(s,"a").jobId,unmatchedJob(s,"b",Some(11)))
    // A failed job of a revision that is no longer its source's head: the plan counts it apart, and no retry is its.
    val moved=source()
    val superseded=s.archive.ingest("a",revision(moved,0,question)).jobId
    s.plant(superseded)(_.copy(state=JobState.Failed,attempts=1,until=None,error=Some(unmatched),total=Some(13)))
    val head=s.archive.ingest("a",revision(moved,1,answered)).jobId
    val selected=renewed++requeued; val others=List(waiting,foreign,superseded,head)
    val before=(selected++others).map(job => job -> row(s,job)).toMap
    def rows: Map[UUID,(QueueRow,UUID)] = before.map((job,_) => job -> row(s,job))
    val counts=MassRetryCounts(2L,3L,8L,1L,RetryFailedCounts(5L,1L,0L,0L,2L,0L,0L))
    val plan=auth.previewMassRetry(a)
    assertEquals((plan.targetProfile,plan.counts,plan.counts.retry),(s.config.profile,counts,auth.previewRetryFailed(a).counts))
    assertEquals((auth.previewMassRetry(a),rows,s.receipts("a")),(plan,before,0),"a plan is the same while nothing changed, and writes nothing")
    assertEquals((refusal(auth.mutate(a,asked(Operation.ApplyMassRetry(plan.targetProfile,plan.selectionHash,false)))),refusal(auth.mutate(a,asked(Operation.ApplyMassRetry(plan.targetProfile,"no hash of a selection",true))))),(notConfirmed,notConfirmed))
    assertEquals((rows,s.receipts("a")),(before,0))
    val at=s.now
    val apply=massRetry(plan)
    val applied=Result.MassRetried(MassRetryResult(apply.requestId,plan.targetProfile,counts))
    assertEquals(auth.mutate(a,apply),applied)
    selected.foreach { job =>
      val (was,ran)=before(job); val (now,runs)=row(s,job)
      assertEquals((now.copy(waitingSince=None),runs==ran),(queuedAgain(was,renewed.contains(job)),!renewed.contains(job)),s"the selected job $job, renewed: ${renewed.contains(job)}")
    }
    val since=selected.map(s.queueRow(_).waitingSince).distinct
    assert(since.size==1 && since.head.exists(!_.isBefore(at)),s"every selected job waits from the apply's one time: $since, applied after $at")
    assertEquals(others.map(job => job -> row(s,job)),others.map(job => job -> before(job)),"no other job is written")
    assertEquals(auth.reindexStatus(a,apply.requestId),ReindexStatusResult(apply.requestId,plan.targetProfile,3L,0L,0L,0L,3L),"the cohort is of the renewed jobs alone")
    val written=rows
    assertEquals((auth.mutate(a,apply),auth.receipt(a,apply.requestId),rows,s.receipts("a")),(applied,applied,written,1))
    assertEquals(auth.previewMassRetry(a).counts,MassRetryCounts(0L,0L,0L,0L,RetryFailedCounts(0L,1L,0L,0L,7L,0L,0L)))
    // The plan is no longer the selection: refused, recorded, and the request's result from then on.
    val stale=massRetry(plan)
    assertEquals((auth.mutate(a,stale),auth.mutate(a,stale),auth.receipt(a,stale.requestId),s.receipts("a")),(massRefused,massRefused,massRefused,2))
    assertEquals((rows,refusal(auth.reindexStatus(a,stale.requestId)),auth.reindexStatus(a,apply.requestId).total),(written,noCohort,3L))
    assertEquals(refusal(auth.mutate(a,apply.copy(operation=Operation.ApplyMassRetry(plan.targetProfile,"0"*64,true)))),boundElsewhere)
    assertEquals((rows,s.receipts("a")),(written,2))
  }}
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs,StorePart.UnchangedEpochCohort,StorePart.OwnerRebuild)("MR.R3, MR.R11 (A3.5): a mass retry whose renewed jobs recorded no window count answers 0 windows and counts each of them; one that renews no job re-queues its selection and begins no cohort: the status under its request's id is not-found") { store { s =>
    val auth=s.auth(s.config)
    val (_,a)=session(auth,"a"); val (_,b)=session(auth,"b")
    val unknown=List(unmatchedJob(s,"a",None),unmatchedJob(s,"a",None))
    val plain=List(failedJob(s,"b"),failedJob(s,"b"))
    val runs=(unknown++plain).map(job => job -> s.run(job)).toMap
    val ofA=auth.previewMassRetry(a)
    assertEquals(ofA.counts,MassRetryCounts(0L,2L,0L,2L,RetryFailedCounts(2L,0L,0L,0L,0L,0L,0L)))
    val renewing=massRetry(ofA)
    assertEquals(auth.mutate(a,renewing),Result.MassRetried(MassRetryResult(renewing.requestId,ofA.targetProfile,ofA.counts)))
    assertEquals((auth.reindexStatus(a,renewing.requestId).total,unknown.map(job => s.run(job)==runs(job))),(2L,List(false,false)))
    val ofB=auth.previewMassRetry(b)
    assertEquals(ofB.counts,MassRetryCounts(2L,0L,0L,0L,RetryFailedCounts(2L,0L,0L,0L,0L,0L,0L)))
    val requeueing=massRetry(ofB)
    assertEquals(auth.mutate(b,requeueing),Result.MassRetried(MassRetryResult(requeueing.requestId,ofB.targetProfile,ofB.counts)))
    assertEquals((refusal(auth.reindexStatus(b,requeueing.requestId)),plain.map(job => (s.queueRow(job).state,s.queueRow(job).error,s.run(job)==runs(job))),auth.receipt(b,requeueing.requestId)),
      (noCohort,List.fill(2)((JobState.Queued,Some("model-http"),true)),Result.MassRetried(MassRetryResult(requeueing.requestId,ofB.targetProfile,ofB.counts))))
  }}
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs,StorePart.SecondSpace,StorePart.UnchangedEpochCohort)("K9, MR.R1: a mass retry writes the owner's failed jobs of a current revision at its target and nothing else: a job that is queued, one that runs and one that is complete, a failed job of a revision below its source's head, a failed job of another profile than the owner's target, the failed job of an owner whose sessions the owner reads through a group and of an owner apart, are as they were, each with its run, and a purged source stays purged; the plan counts the populations so") { store { first =>
    val other=EmbeddingSpaceCases.annotated(first.config,"another-annotation-model")
    // A failed job of the head of a source of a's, under another profile than a's target: made while a targets the
    // profile of another annotation identity, which a process of that configuration executes.
    val foreign=first.under(other)
    foreign.retarget("a",other.profile)
    val obsolete=failedJob(foreign,"a")
    val s=first.under(first.config)
    s.retarget("a",first.config.profile)
    val auth=s.auth(s.config)
    val (_,a)=session(auth,"a"); val (_,b)=session(auth,"b")
    s.share("a","b")
    val selected=unmatchedJob(s,"a",Some(2))
    val (theirs,apart)=(unmatchedJob(s,"b",Some(4)),unmatchedJob(s,"c",None))
    val queued=ingested(s,"a").jobId
    val running=ingested(s,"a").jobId
    s.plant(running)(_.copy(state=JobState.Running,attempts=1,until=Some(s.now.plusSeconds(600))))
    val complete=ingested(s,"a").jobId
    s.plant(complete)(_.copy(state=JobState.Complete,attempts=1,until=None))
    val moved=source()
    val below=s.archive.ingest("a",revision(moved,0,question)).jobId
    s.plant(below)(_.copy(state=JobState.Failed,attempts=1,until=None,error=Some(unmatched)))
    val head=s.archive.ingest("a",revision(moved,1,answered)).jobId
    val gone=ingested(s,"a")
    s.plant(gone.jobId)(_.copy(state=JobState.Failed,attempts=1,until=None,error=Some(unmatched)))
    s.purge(gone.sessionId)
    val untouched=List(obsolete,theirs,apart,queued,running,complete,below,head)
    def kept: List[(List[String],UUID)] = untouched.map(EmbeddingSpaceCases.kept(s,_))
    val before=kept
    val plan=auth.previewMassRetry(a)
    assertEquals(plan.counts,MassRetryCounts(0L,1L,2L,0L,RetryFailedCounts(1L,1L,1L,0L,2L,1L,1L)))
    assertEquals(auth.previewMassRetry(b).counts,MassRetryCounts(0L,1L,4L,0L,RetryFailedCounts(1L,0L,0L,0L,0L,0L,0L)),"a reader of the owner's sessions has a plan of its own jobs alone")
    val was=row(s,selected)
    val apply=massRetry(plan)
    assertEquals(auth.mutate(a,apply),Result.MassRetried(MassRetryResult(apply.requestId,plan.targetProfile,plan.counts)))
    assertEquals((s.queueRow(selected).copy(waitingSince=None),s.run(selected)==was._2),(queuedAgain(was._1,true),false))
    assertEquals(kept,before,"every job outside the selection is as it was")
    assertEquals((s.queue.rows.exists(_.job.source==gone.sessionId),reads(s,"a",gone.sessionId)),(false,false),"the purged source stays purged")
  }}
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs,StorePart.UnchangedEpochCohort,StorePart.OwnerRebuild)("K9 (A3.8): a request id is its owner's: two owners that apply a mass retry under one id each read their own receipt and the status of their own cohort; a plan of another owner is the selection of nobody else: applied by a third owner with its profile and hash it is refused, the refusal recorded, and nobody's job is written; a session that was signed out is refused the plan, the apply and the status, and nothing is written or recorded") { store { s =>
    val auth=s.auth(s.config)
    val (_,a)=session(auth,"a"); val (_,b)=session(auth,"b"); val (_,c)=session(auth,"c")
    s.share("a","b")
    val ofA=List(unmatchedJob(s,"a",Some(2))); val ofB=List(unmatchedJob(s,"b",Some(3)),unmatchedJob(s,"b",Some(4)),failedJob(s,"b")); val ofC=List(unmatchedJob(s,"c",Some(5)))
    val all=ofA++ofB++ofC
    def rows: List[(QueueRow,UUID)] = all.map(row(s,_))
    val before=rows
    val (planA,planB)=(auth.previewMassRetry(a),auth.previewMassRetry(b))
    assertEquals((planA.counts,planB.counts),(MassRetryCounts(0L,1L,2L,0L,RetryFailedCounts(1L,0L,0L,0L,0L,0L,0L)),MassRetryCounts(1L,2L,7L,0L,RetryFailedCounts(3L,0L,0L,0L,0L,0L,0L))))
    // Another owner's plan, presented by c: c's own selection alone is compared with it.
    val presented=massRetry(planA)
    assertEquals((auth.mutate(c,presented),auth.receipt(c,presented.requestId),rows,s.receipts("a"),s.receipts("c")),(massRefused,massRefused,before,0,1))
    // One request id, two owners.
    val applyA=massRetry(planA); val applyB=applyA.copy(operation=Operation.ApplyMassRetry(planB.targetProfile,planB.selectionHash,true))
    val (appliedA,appliedB)=(Result.MassRetried(MassRetryResult(applyA.requestId,planA.targetProfile,planA.counts)),Result.MassRetried(MassRetryResult(applyA.requestId,planB.targetProfile,planB.counts)))
    assertEquals((auth.mutate(a,applyA),auth.mutate(b,applyB)),(appliedA,appliedB))
    assertEquals((auth.receipt(a,applyA.requestId),auth.receipt(b,applyA.requestId),refusal(auth.receipt(c,applyA.requestId))),(appliedA,appliedB,Some(DomainError("not-found","receipt not found"))))
    assertEquals((auth.reindexStatus(a,applyA.requestId),auth.reindexStatus(b,applyA.requestId),refusal(auth.reindexStatus(c,applyA.requestId))),
      (ReindexStatusResult(applyA.requestId,planA.targetProfile,1L,0L,0L,0L,1L),ReindexStatusResult(applyA.requestId,planB.targetProfile,2L,0L,0L,0L,2L),noCohort))
    assertEquals(((ofA++ofB).map(s.queueRow(_).state),ofC.map(row(s,_))),(List.fill(4)(JobState.Queued),ofC.map(job => before(all.indexOf(job)))),"each owner's apply queued its own jobs alone")
    // A session that is not live.
    val written=rows
    auth.logout(c)
    val asC=massRetry(auth.previewMassRetry(session(auth,"c")._2))
    List[() => Any](() => auth.previewMassRetry(c),() => auth.mutate(c,asC),() => auth.reindexStatus(c,applyA.requestId)).foreach(read => assertEquals(refusal(read()),sessionRefused))
    assertEquals((rows,s.receipts("c"),refusal(auth.receipt(session(auth,"c")._2,asC.requestId))),(written,1,Some(DomainError("not-found","receipt not found"))))
  }}
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs,StorePart.UnchangedEpochCohort)("K9 (A3.8): an administrator's mass retry is of its own jobs: with the imperative accounts on and the owner the declared administrator, its plan counts no job of another account and its apply writes none") { store { s =>
    val declared=switchedOn(s.config)
    started(s,declared)
    val auth=s.auth(declared)
    val (_,administrator)=session(auth,"a")
    val (own,theirs)=(unmatchedJob(s,"a",Some(2)),List(unmatchedJob(s,"b",Some(3)),failedJob(s,"c")))
    val before=theirs.map(row(s,_))
    val plan=auth.previewMassRetry(administrator)
    assertEquals(plan.counts,MassRetryCounts(0L,1L,2L,0L,RetryFailedCounts(1L,0L,0L,0L,0L,0L,0L)))
    val apply=massRetry(plan)
    assertEquals(auth.mutate(administrator,apply),Result.MassRetried(MassRetryResult(apply.requestId,plan.targetProfile,plan.counts)))
    assertEquals((s.queueRow(own).state,theirs.map(row(s,_)),s.receipts("b"),s.receipts("c")),(JobState.Queued,before,0,0))
  }}
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.UnchangedEpochCohort)("MR.R4, MR.R9: a mass retry leaves the owner's target and every job outside its selection as they were, and changes nothing of who reads what: a claim that is held on another session of the owner renews, reports and publishes after the apply; the plan and the apply advance neither the security epoch nor the indexing epoch; every reader reads the sessions that it read before") { store { s =>
    val auth=s.auth(s.config)
    val (_,a)=session(auth,"a")
    val worked=ingested(s,"a")
    val held=ArchiveStateFixtures.claim(s,"a")
    assertEquals(held.jobId,worked.jobId)
    val selected=List(unmatchedJob(s,"a",Some(2)),failedJob(s,"a"))
    val (ofB,ofC)=(ingested(s,"b"),ingested(s,"c"))
    s.share("a","b")
    val sessions=s.queue.rows.map(_.job.source).distinct
    def readable: Map[String,Set[UUID]] = List("a","b","c").map(reader => reader -> sessions.filter(reads(s,reader,_)).toSet).toMap
    def epochs: (Long,Long) = (s.epochs.security(),s.epochs.indexing())
    val before=(s.queue.owners("a"),readable,epochs,row(s,ofB.jobId),row(s,ofC.jobId))
    assertEquals((before._2("b").size>before._2("c").size,before._2("c")),(true,Set(ofC.sessionId)))
    val plan=auth.previewMassRetry(a)
    val apply=massRetry(plan)
    assertEquals((plan.counts.renewed,plan.counts.requeued,auth.mutate(a,apply)),(1L,1L,Result.MassRetried(MassRetryResult(apply.requestId,plan.targetProfile,plan.counts))))
    assertEquals((s.queue.owners("a"),readable,epochs,row(s,ofB.jobId),row(s,ofC.jobId)),before)
    assertEquals(selected.map(s.queueRow(_).state),List.fill(2)(JobState.Queued))
    // The claim that was held before the apply is the job's claim still.
    assert(s.archive.renew(held,300),"the held claim renews")
    assert(s.archive.progress(held,0,1),"the held claim reports")
    assert(ArchiveStateFixtures.switched(s,held),"the held claim publishes")
    assertEquals((s.queueRow(worked.jobId).state,s.archive.session("a",worked.sessionId).indexedRevision),(JobState.Complete,Some(1)))
  }}
  // One case a change: each needs a store of its own, and the seven in one case ran close to the time limit of a case.
  private val massRetryPlanChanges=List[(String,(ContractStore,UUID,UUID) => Unit)](
      "one more failed job" -> ((s,_,_) => { failedJob(s,"a"); () }),
      "the owner's retry of a selected job" -> ((s,first,_) => s.retry(first)),
      "a selected job under another fence" -> ((s,first,_) => s.plant(first)(was => was.copy(fence=was.fence+1))),
      "a selected job that the owner retried and a worker claimed" -> ((s,_,second) => { s.retry(second); assertEquals(ArchiveStateFixtures.claim(s,"a",300).jobId,second) }),
      "a selected job whose recorded failure became the renewed kind" -> ((s,_,second) => s.plant(second)(_.copy(error=Some(unmatched)))),
      "the owner's target at another epoch" -> ((s,_,_) => s.targetEpoch("a",s.queue.owners("a").targetEpoch+1)),
      "the owner's indexing turned off and on" -> ((s,_,_) => { s.chooseIndexing("a",false); s.chooseIndexing("a",true) }))
  massRetryPlanChanges.foreach { (name,change) => on(StorePart.Accounts,StorePart.Content,StorePart.Jobs,StorePart.UnchangedEpochCohort,StorePart.OwnerRebuild)(s"MR.R11, MR.R12: the hash of a mass retry's plan binds the selection, each selected job's fence and treatment, the owner's target epoch and its indexing epoch: after $name, the apply of the plan made before is refused conflict, the refusal recorded and answered again, and no job is written; the plan made afterwards has another hash") { store { s =>
      val auth=s.auth(s.config)
      val (_,a)=session(auth,"a")
      val (first,second)=(unmatchedJob(s,"a",Some(2)),failedJob(s,"a"))
      val plan=auth.previewMassRetry(a)
      assertEquals((plan.counts.renewed,plan.counts.requeued),(1L,1L),name)
      change(s,first,second)
      val before=List(first,second).map(row(s,_))
      val stale=massRetry(plan)
      assertEquals((auth.mutate(a,stale),auth.mutate(a,stale),auth.receipt(a,stale.requestId),s.receipts("a")),(massRefused,massRefused,massRefused,1),name)
      assertEquals((List(first,second).map(row(s,_)),refusal(auth.reindexStatus(a,stale.requestId))),(before,noCohort),name)
      val current=auth.previewMassRetry(a)
      assertEquals((current.targetProfile,current.selectionHash==plan.selectionHash),(plan.targetProfile,false),name)
      val apply=massRetry(current)
      assertEquals(auth.mutate(a,apply),Result.MassRetried(MassRetryResult(apply.requestId,current.targetProfile,current.counts)),name)
    }}
  }
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs,StorePart.SecondSpace,StorePart.UnchangedEpochCohort,StorePart.OwnerRebuild)("MR.R12 (A4.4): the refusals of a mass retry below the credential, in the order of the retry of failed jobs: an owner that is not enabled is refused unauthorized, whatever else holds; then an owner whose target profile the deployment does not execute, unavailable; then a request without the confirmation, with a text that is no hash or with a target that is no text, invalid; then an owner whose indexing is off, forbidden; and only then a plan that is no longer the selection, conflict; the plan is refused for the first, the second and the fourth; no refusal writes a job, moves an epoch or begins a cohort") { store { s =>
    val first=s.config; val other=EmbeddingSpaceCases.annotated(first,"another-annotation-model")
    s.register(other)
    val job=unmatchedJob(s,"a",Some(2))
    val plan=s.mutations.massRetryPlan("a")(_ => ())
    val request=UUID.randomUUID()
    def applied(profile: String,hash: String,confirm: Boolean): Option[DomainError] = refusal(s.mutations.mutate("a")(_.massRetry(request,profile,hash,confirm)))
    def planned: Option[DomainError] = refusal(s.mutations.massRetryPlan("a")(_ => ()))
    val unserved=Some(DomainError("unavailable","retained target profile is not executable by this deployment"))
    // Every cause at once: the owner disabled, its target a profile that this process does not execute, its indexing
    // off, and a request that is not valid.
    s.chooseIndexing("a",false); s.retarget("a",other.profile); s.disable("a")
    val before=(row(s,job),s.epochs.indexing())
    assertEquals((applied("","no hash",false),planned),(ownerDisabled,ownerDisabled))
    s.enable("a")
    assertEquals((applied("","no hash",false),planned),(unserved,unserved))
    s.retarget("a",first.profile)
    assertEquals(List(applied("",plan.selectionHash,true),applied("nul\u0000",plan.selectionHash,true)),List.fill(2)(Some(DomainError("invalid","invalid retry identifier"))))
    assertEquals((applied(plan.targetProfile,"no hash",true),applied(plan.targetProfile,plan.selectionHash,false),planned),(notConfirmed,notConfirmed,indexingOff))
    assertEquals(applied(plan.targetProfile,plan.selectionHash,true),indexingOff)
    assertEquals(((row(s,job),s.epochs.indexing()),refusal(s.mutations.reindexStatus("a",request)(_ => ()))),(before,noCohort))
    s.chooseIndexing("a",true)
    // The plan from before: the owner's target moved twice and its indexing epoch too.
    assertEquals((applied(plan.targetProfile,plan.selectionHash,true),row(s,job)),(Some(MassRetryCases.changed),before._1))
    val current=s.mutations.massRetryPlan("a")(_ => ())
    assertEquals(s.mutations.mutate("a")(_.massRetry(request,current.targetProfile,current.selectionHash,true)),MassRetryResult(request,first.profile,current.counts))
  }}
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs,StorePart.UnchangedEpochCohort)("MR.R12 (A3.4): no refusal of a mass retry but the stale selection's is recorded: after the owner's indexing was turned off, the apply of a plan made before is refused forbidden and so is a plan, nothing is queued and no receipt is kept, so the request's id is free; asked again under that id once the indexing is on, the request is judged anew, and its plan, made in an earlier indexing epoch, is refused conflict and recorded") { store { s =>
    val auth=s.auth(s.config)
    val (_,a)=session(auth,"a")
    val job=unmatchedJob(s,"a",Some(2))
    val plan=auth.previewMassRetry(a)
    val request=massRetry(plan)
    val before=row(s,job)
    s.chooseIndexing("a",false)
    assertEquals((refusal(auth.mutate(a,request)),refusal(auth.previewMassRetry(a)),row(s,job),s.receipts("a"),refusal(auth.receipt(a,request.requestId))),
      (indexingOff,indexingOff,before,0,Some(DomainError("not-found","receipt not found"))))
    s.chooseIndexing("a",true)
    assertEquals((auth.mutate(a,request),auth.receipt(a,request.requestId),row(s,job),s.receipts("a")),(massRefused,massRefused,before,1))
  }}
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs,StorePart.SecondSpace,StorePart.UnchangedEpochCohort,StorePart.OwnerRebuild)("MR.R12, MR.R16 (A3.4, A3.5): after a start under another embedding space moved the owner's target, the apply of a plan that was made before, through the process that started, is refused conflict, the refusal recorded and answered again; the failure that the start carried under the new profile, annotation-decision-unmatched with no recorded window count, is the new plan's one renewed job, and that plan is applied") { store { s =>
    val first=s.config; val next=EmbeddingSpaceCases.space(first,"space-2")
    val earlier=s.auth(first)
    val job=unmatchedJob(s,"a",Some(2))
    val plan=earlier.previewMassRetry(session(earlier,"a")._2)
    assertEquals(plan.counts,MassRetryCounts(0L,1L,2L,0L,RetryFailedCounts(1L,0L,0L,0L,0L,0L,0L)))
    val changed=s.under(next)
    val auth=changed.auth(next)
    val (_,a)=session(auth,"a")
    val carried=EmbeddingSpaceCases.headJob(changed,changed.queue.rows.find(_.job.id==job).map(_.job.source).getOrElse(fail("the failed job has its source")),next.profile).getOrElse(fail("the start carried no failure"))
    assertEquals((changed.queueRow(carried).state,changed.queueRow(carried).error,changed.queueRow(carried).total),(JobState.Failed,Some(unmatched),None))
    val before=List(job,carried).map(row(changed,_))
    val stale=massRetry(plan)
    assertEquals((auth.mutate(a,stale),auth.mutate(a,stale),auth.receipt(a,stale.requestId),List(job,carried).map(row(changed,_))),(massRefused,massRefused,massRefused,before))
    val current=auth.previewMassRetry(a)
    assertEquals((current.targetProfile,current.counts),(next.profile,MassRetryCounts(0L,1L,0L,1L,RetryFailedCounts(1L,0L,1L,0L,0L,0L,0L))),"the carried failure has no recorded window count; the failed job of the earlier profile is no job of the target")
    val apply=massRetry(current)
    assertEquals(auth.mutate(a,apply),Result.MassRetried(MassRetryResult(apply.requestId,next.profile,current.counts)))
    assertEquals((changed.queueRow(carried).state,changed.queueRow(job).state,auth.reindexStatus(a,apply.requestId).total),(JobState.Queued,JobState.Failed,1L))
  }}
  on(StorePart.Accounts,StorePart.Content,StorePart.Jobs,StorePart.UnchangedEpochCohort,StorePart.OwnerRebuild)("MR.R16: an owner's rebuild after a mass retry ends the renewed jobs and makes every head a member of its own cohort: the mass retry's request counts its members superseded, and the rebuild's counts them pending; a mass retry under the request id of a cohort that stands is the store's failure, and nothing of it is kept") { store { s =>
    val auth=s.auth(s.config)
    val (_,a)=session(auth,"a")
    val renewed=List(unmatchedJob(s,"a",Some(2)),unmatchedJob(s,"a",None))
    val plan=auth.previewMassRetry(a)
    val apply=massRetry(plan)
    assertEquals(auth.mutate(a,apply),Result.MassRetried(MassRetryResult(apply.requestId,plan.targetProfile,plan.counts)))
    val runs=renewed.map(s.run)
    val rebuilt=s.rebuild("a")
    assertEquals((auth.reindexStatus(a,apply.requestId),auth.reindexStatus(a,rebuilt.requestId),renewed.map(s.run).zip(runs).map(_!=_)),
      (ReindexStatusResult(apply.requestId,plan.targetProfile,2L,0L,2L,0L,0L),ReindexStatusResult(rebuilt.requestId,plan.targetProfile,2L,0L,0L,0L,2L),List(true,true)))
    // A cohort stands under the rebuild's id. The logic never asks a mass retry under it: its receipt binds the id.
    s.plant(renewed.head)(_.copy(state=JobState.Failed,attempts=1,until=None,error=Some(unmatched)))
    val again=s.mutations.massRetryPlan("a")(_ => ())
    val before=renewed.map(row(s,_))
    val failure=intercept[StorageFailure](s.mutations.mutate("a")(_.massRetry(rebuilt.requestId,again.targetProfile,again.selectionHash,true)))
    assertEquals((failure.failureClass,renewed.map(row(s,_)),auth.reindexStatus(a,rebuilt.requestId).total),(StorageFailureClass.Fault,before,2L))
  }}
}
object OwnerMutationsContract {
  /** What the work of a unit gives up with. */
  final class Abandoned extends RuntimeException("the unit's work gives up")
  /** The refusal that the work of a unit names for a step it attempts. */
  final class Refused extends RuntimeException("the step is refused")
  /** The clock of a budget of job operations that a case holds: the budget reads it once for each charge, inside the
    * unit of a token's job mutation and after the token was judged. Once `hold` is called the next reading stops
    * there until the case lets it go. */
  final class HeldClock extends Clock {
    private val arrived=new CountDownLatch(1)
    private val let=new CountDownLatch(1)
    @volatile private var holding=false
    def hold(): Unit = holding=true
    /** Whether a reading came to wait, within the patience of the stores' hooks: it returns as soon as the reading waits
      * or `mutation` has ended. A mutation that ended without a reading raised or answered: its refusal is raised
      * here, and an answer is a failure of the case, never an arrival. */
    def reached(mutation: java.util.concurrent.Future[?]): Boolean = {
      UploadHooks.await(arrived.getCount==0 || mutation.isDone)
      if(arrived.getCount>0 && mutation.isDone) { UploadHooks.outcome(mutation); false } else arrived.getCount==0
    }
    def release(): Unit = let.countDown()
    def getZone: ZoneId = ZoneOffset.UTC
    override def withZone(zone: ZoneId): Clock = this
    override def instant(): Instant = {
      if(holding) { arrived.countDown(); if(!let.await(6*UploadHooks.patience.toSeconds,TimeUnit.SECONDS)) throw DomainError("test","the held charge was never let go") }
      Instant.now()
    }
  }
}
/** The in-memory leg, and what only the in-memory store has of the owner's mutations (MemoryAccountUnits): it refuses
  * a unit of them inside an open unit and a use of its view after its end, as it refuses both of every unit of its
  * own; it keeps nothing of a unit one of whose steps ended by a failure that the work did not name, and raises
  * that failure whatever the work returns; and its hook that empties the store's sharing whole
  * (MemoryStore.revokeAllSharing) removes the members of the owners' groups as well. */
final class OwnerMutationsDummyTest extends OwnerMutationsContract(MemoryAdapter) {
  test("a rebuild failure after advancing the target restores the target and running job") {
    import java.time.{Clock,Instant,ZoneId,ZoneOffset}
    val config=Fixtures.config(); val catalog=IndexProfileCatalog.current(config)
    final class ClockFailed extends RuntimeException
    var refused=false
    val clock=new Clock {
      def getZone(): ZoneId = ZoneOffset.UTC
      override def withZone(zone: ZoneId): Clock = Clock.fixed(MemoryStore.start,zone)
      def instant(): Instant = if(refused) throw new ClockFailed else MemoryStore.start
    }
    val archive=new DummyArchive(config,catalog,clock,SpaceForm.registered(config))
    val receipt=archive.ingest("a",Fixtures.snapshot())
    val running=archive.claim(Set(config.profile),ClaimScope.Owner("a"),300).get
    assertEquals(running.jobId,receipt.jobId)
    val plan=archive.preview("a"); val before=archive.queueSnapshot
    val request=UUID.randomUUID()
    refused=true
    intercept[ClockFailed](archive.apply("a",request,plan.targetProfile,plan.selectionHash,true))
    refused=false
    assertEquals(archive.queueSnapshot,before)
    assertEquals(archive.preview("a"),plan)
    assertEquals(intercept[DomainError](archive.status("a",request)).code,"not-found")
  }

  import AccountFixtures.{refusal,session}
  import ArchiveStateFixtures.{question,revision,source}
  import OwnerMutationsContract.{Abandoned,Refused}
  private def memory(run: ContractStore => Unit): Unit = MemoryAdapter.store(Fixtures.config())(run)
  private def refused(message: String)(use: => Any)(using munit.Location): Unit = assertEquals(intercept[IllegalStateException](use).getMessage,message)

  test("in memory a unit of an owner's mutations and a unit that only reads beside them, begun inside an open unit, are refused and answer nothing, and so is a unit begun inside one of them; a use of the unit's view after its unit has ended is refused and changes nothing, whether its work returned or threw") { memory { s =>
    val auth=s.auth(s.config)
    val a=session(auth,"a")._2
    val group=UUID.randomUUID()
    def inside(unit: => Any)(using munit.Location): Unit = refused(MemoryAccountUnits.nested)(unit)
    val units=List[() => Any](() => s.mutations.mutate("a")(_.owns(group)),() => s.mutations.groups("a"),() => s.mutations.receipt("a",UUID.randomUUID()),() => s.mutations.retryFailedPlan("a"),
      () => s.mutations.massRetryPlan("a")(_ => ()),() => s.mutations.reindexPlan("a")(_ => ()),() => s.mutations.reindexStatus("a",UUID.randomUUID())(_ => ()),() => auth.mutate(a,ClientEnvelope(UUID.randomUUID(),Operation.CreateGroup("inside"))))
    s.accounts.write(_ => units.foreach(unit => inside(unit())))
    s.accounts.read(_ => units.foreach(unit => inside(unit())))
    val returned=s.mutations.mutate("a") { unit =>
      units.foreach(begun => inside(begun()))
      inside(s.accounts.read(_.enabled("a"))); inside(s.accounts.write(_.enabled("a")))
      unit.created(group,"made by the open unit")
      unit
    }
    var thrown=Option.empty[OwnerUnit]
    intercept[Abandoned](s.mutations.mutate("a") { unit => thrown=Some(unit); throw new Abandoned })
    val before=(s.epochs.security(),auth.groups(a),s.receipts("a"))
    assertEquals(before._2,GroupsResult(List(GroupInfo(group,"made by the open unit","a",List("a"))),Nil))
    List(returned,thrown.getOrElse(fail("the unit's work ran"))).foreach { unit =>
      List[() => Any](() => unit.receipted(UUID.randomUUID(),"a digest",None)(Result.Pong("late")),() => unit.attempt(())(PartialFunction.empty),() => unit.memberships("a"),() => unit.created(UUID.randomUUID(),"late"),
        () => unit.held(group),() => unit.owns(group),() => unit.members(group),() => unit.invitations(group),() => unit.invited(UUID.randomUUID(),group,"b"),() => unit.invitation(UUID.randomUUID()),
        () => unit.accepted(UUID.randomUUID(),group),() => unit.removed(group,"a"),() => unit.deleted(group),() => unit.retryJob(UUID.randomUUID()),() => unit.retryFailed(UUID.randomUUID(),s.config.profile,"0"*64,true),
        () => unit.massRetry(UUID.randomUUID(),s.config.profile,"0"*64,true),() => unit.reindex(UUID.randomUUID(),s.config.profile,"0"*64,true),() => unit.profileSwitch(OwnerProfileSwitch.Apply(UUID.randomUUID(),"0"*64,"0"*64)),() => unit.purge(UUID.randomUUID()),
        () => unit.enabled("a"),() => unit.mutex("a"),() => unit.accounts).foreach(use => refused(MemoryAccountUnits.ended)(use()))
    }
    assertEquals((s.epochs.security(),auth.groups(a),s.receipts("a")),before)
  }}
  test("in memory a step that ends by a failure its work did not name ends the unit, whatever the work then does: when the work catches the failure and returns, the unit's call raises that failure and nothing of the unit is kept, neither what it wrote before the step nor the step's group, token and retry, and a use of the unit's view after the step is refused; a failure that the step around a step named is that step's refusal, with which the unit goes on") { memory { s =>
    val auth=s.auth(s.config)
    val a=session(auth,"a")._2
    val job=failedJob(s,"a")
    val (earlier,inStep,inside)=(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID())
    def state()=(s.epochs.security(),s.epochs.indexing(),s.receipts("a"),auth.groups(a),auth.tokens(a).tokens,s.queueRow(job))
    val before=state()
    val failure=new Abandoned
    var caught=Option.empty[Throwable]
    val raised=intercept[Abandoned](s.mutations.mutate("a") { unit =>
      val users=unit.accounts.directory(None,auth.declared)
      unit.created(earlier,"before the step")
      try unit.attempt[Unit] {
        unit.created(inStep,"in the step")
        unit.accounts.issue(users,Credentials.credential(a),"in the step",ChronicleAccounts.stored(List(Scope.Read),false))
        unit.retryJob(job)
        throw failure
      } { case _: Refused => () } catch { case unnamed: Abandoned => caught=Some(unnamed) }
      // The work goes on, which is outside the port's use: its unit has ended.
      List[() => Any](() => unit.owns(earlier),() => unit.created(UUID.randomUUID(),"after the step"),() => unit.attempt(())(PartialFunction.empty),() => unit.enabled("a"),() => unit.accounts)
        .foreach(use => refused(MemoryAccountUnits.ended)(use()))
      "the work returned"
    })
    assert((raised eq failure) && caught.exists(_ eq failure),"the unit's call raises the failure by which the step ended")
    assertEquals(state(),before,"nothing is kept of a unit whose step ended by a failure the work did not name")
    // A failure that a step did not name passes to the step around it: named there, it is that step's refusal, both
    // steps are undone and the unit goes on.
    val answered=s.mutations.mutate("a") { unit =>
      unit.created(earlier,"before the steps")
      val answer=unit.attempt[String] {
        unit.created(inStep,"in the step around")
        unit.attempt[String] { unit.created(inside,"in the step inside"); throw new Refused } { case _: Abandoned => "the refusal of the step inside" }
      } { case _: Refused => "the refusal of the step around" }
      (answer,unit.owns(earlier),unit.owns(inStep),unit.owns(inside))
    }
    assertEquals((answered,auth.groups(a).groups.map(_.name)),(("the refusal of the step around",true,false,false),List("before the steps")))
  }}
  test("in memory a failure by which a step ended unnamed is remembered until a step around that step takes it as its named refusal, and ends the unit otherwise, though the work catches it and returns: a step that the refusal of another step begins; a step inside a step whose failure the step around catches and returns from; one whose failure the step around catches and ends by another failure, which it names; one whose failure a later step beside it ends by and names; the second of two failures of which the step around names the first; a failure that the step around its step did not take and a step further out names; a failure whose refusal fails when it is asked; of each the unit's call raises that failure, a use of the unit's view afterwards is refused, and the group made before the steps does not exist; a failure that passes two steps unnamed and is named by the third around them is taken there, and the unit goes on") { memory { s =>
    val auth=s.auth(s.config)
    val a=session(auth,"a")._2
    def state()=(s.epochs.security(),s.epochs.indexing(),s.receipts("a"),auth.groups(a))
    val before=state()
    assertEquals(before._4,GroupsResult(Nil,Nil))
    /** A unit whose work makes a group, runs `steps`, catches what they throw and returns: what its work caught.
      * The unit's call is to raise `failure`, and nothing of the unit is to be kept. */
    def ended(failure: Abandoned)(steps: OwnerUnit => Any)(using munit.Location): Option[Throwable] = {
      var caught=Option.empty[Throwable]
      val raised=intercept[Abandoned](s.mutations.mutate("a") { unit =>
        unit.created(UUID.randomUUID(),"before the steps")
        try steps(unit) catch { case unnamed: Abandoned => caught=Some(unnamed) }
        // The work goes on, which is outside the port's use: its unit has ended.
        List[() => Any](() => unit.memberships("a"),() => unit.attempt(())(PartialFunction.empty)).foreach(use => refused(MemoryAccountUnits.ended)(use()))
        "the work returned"
      })
      assert(raised eq failure,"the unit's call raises the failure that no step named")
      assertEquals(state(),before,"nothing is kept of the unit: the group made before the steps does not exist")
      caught
    }
    val (first,second,third,fourth)=(new Abandoned,new Abandoned,new Abandoned,new Abandoned)
    // A step that the refusal of another step begins: the refused step is over, and no step is around this one.
    val caught=ended(first) { unit =>
      unit.attempt[Any] { unit.created(UUID.randomUUID(),"in the step that is refused"); throw new Refused } { case _: Refused =>
        unit.attempt[Any] { unit.created(UUID.randomUUID(),"in the step that the refusal began"); throw first } { case _: Refused => () }
      }
    }
    assert(caught.exists(_ eq first),"the work caught the failure of the step that the refusal began")
    // A step inside a step: the step around catches the failure, does not name it, and returns.
    val swallowed=ended(second) { unit =>
      unit.attempt[Any] {
        unit.created(UUID.randomUUID(),"in the step around")
        try unit.attempt[Any] { unit.created(UUID.randomUUID(),"in the step inside"); throw second } { case _: Refused => () } catch { case _: Abandoned => () }
        "the step around returned"
      } { case _: Refused => () }
    }
    assertEquals(swallowed,None,"the step around returned, and the work caught nothing")
    // A step inside a step: the step around catches the failure and ends by another, which it names. It took
    // another failure than the remembered one as its refusal, and forgives nothing.
    val renamed=ended(third) { unit =>
      unit.attempt[Any] {
        unit.created(UUID.randomUUID(),"in the step around")
        try unit.attempt[Any] { unit.created(UUID.randomUUID(),"in the step inside"); throw third } { case _: Refused => () } catch { case _: Abandoned => throw new Refused }
      } { case _: Refused => "the step around was refused" }
    }
    // Two steps inside a step, one after the other: the step around catches the failure of the first, and the
    // second ends by that same failure and names it. The second began when the failure was remembered already:
    // it is not around the step that failed, and forgives nothing.
    val beside=ended(fourth) { unit =>
      unit.attempt[Any] {
        try unit.attempt[Any] { unit.created(UUID.randomUUID(),"in the step that fails"); throw fourth } { case _: Refused => () } catch { case _: Abandoned => () }
        unit.attempt[Any] { unit.created(UUID.randomUUID(),"in the step beside it"); throw fourth } { case _: Abandoned => "the step beside it named the same failure" }
      } { case _: Refused => () }
    }
    assertEquals((renamed,beside),(None,None),"each step around returned, and the work caught nothing")
    // Two steps inside a step end by two failures. The step around catches both, ends by the first and names it:
    // nothing took the second.
    val (fifth,named)=(new Abandoned,new Abandoned)
    val second2=ended(fifth) { unit =>
      unit.attempt[Any] {
        try unit.attempt[Any] { unit.created(UUID.randomUUID(),"in the first step inside"); throw named } { case _: Refused => () } catch { case _: Abandoned => () }
        try unit.attempt[Any] { unit.created(UUID.randomUUID(),"in the second step inside"); throw fifth } { case _: Refused => () } catch { case _: Abandoned => () }
        throw named
      } { case _: Abandoned => "the step around named the first failure" }
    }
    // The other order, over three steps: the innermost ends by a failure that the step around it catches; that step
    // ends by another, which the outermost catches; the outermost ends by the innermost's failure and names it.
    // The step directly around the innermost did not take that failure, and a step further out cannot.
    val (sixth,between)=(new Abandoned,new Abandoned)
    val further=ended(sixth) { unit =>
      unit.attempt[Any] {
        try unit.attempt[Any] {
          try unit.attempt[Any] { unit.created(UUID.randomUUID(),"in the innermost step"); throw sixth } { case _: Refused => () } catch { case _: Abandoned => () }
          throw between
        } { case _: Refused => () } catch { case _: Abandoned => throw sixth }
      } { case _: Abandoned => "the outermost step named the innermost's failure" }
    }
    assertEquals((second2,further),(None,None),"each step around answered its refusal, and the work caught nothing")
    // A refusal that fails when it is asked whether it takes the failure has not taken it: the work catches what
    // the refusal threw.
    val (seventh,asking)=(new Abandoned,new Abandoned)
    def asked(failure: Throwable): Boolean = throw asking
    val guarded=ended(seventh) { unit =>
      unit.attempt[Any] { unit.created(UUID.randomUUID(),"in the step whose refusal fails"); throw seventh } { case failure: Abandoned if asked(failure) => "the refusal took the failure" }
    }
    assert(guarded.exists(_ eq asking),"the work caught what the refusal threw when it was asked")
    // A failure that two steps, one inside the other, did not name passes to the third around them, which names
    // it: the three steps are undone, and the unit goes on and is kept.
    val (kept,passing)=(UUID.randomUUID(),new Refused)
    val answered=s.mutations.mutate("a") { unit =>
      unit.created(kept,"before the three steps")
      val answer=unit.attempt[String] {
        unit.created(UUID.randomUUID(),"in the outermost step")
        unit.attempt[String] {
          unit.created(UUID.randomUUID(),"in the step between")
          unit.attempt[String] { unit.created(UUID.randomUUID(),"in the innermost step"); throw passing } { case _: Abandoned => "the refusal of the innermost step" }
        } { case _: Abandoned => "the refusal of the step between" }
      } { case _: Refused => "the refusal of the outermost step" }
      (answer,unit.owns(kept),unit.memberships("a"))
    }
    assertEquals((answered,auth.groups(a).groups.map(group => (group.id,group.name))),(("the refusal of the outermost step",true,1),List((kept,"before the three steps"))))
  }}
  test("profile switch refuses a superseded job fence overflow without changing the owner, jobs, continuation or receipt") { memory { initial =>
    val old=ingested(initial,"a")
    val seed=initial.under(EmbeddingSpaceCases.space(initial.config,"switch-overflow-space"))
    val running=ArchiveStateFixtures.claim(seed,"a")
    assertEquals(seed.continuations((running.jobId,running.runId))._1,old.jobId)
    val queued=ingested(seed,"a")
    seed.plant(queued.jobId)(_.copy(fence=Long.MaxValue))
    val next=seed.config.copy(annotation=seed.config.annotation.copy(model="owner-profile-switch-overflow"))
    val s=seed.under(next)
    val auth=s.auth(next)
    val a=session(auth,"a")._2
    val plan=auth.previewOwnerProfileSwitch(a)
    val request=OwnerProfileSwitch.Apply(UUID.randomUUID(),plan.targetProfile,plan.selectionHash)
    def state = (s.queue.owners("a"),List(old.jobId,running.jobId,queued.jobId).map(id => (s.queueRow(id),s.run(id))),s.continuations,s.receipts("a"))
    val before=state
    val failure=intercept[StorageFailure](auth.applyOwnerProfileSwitch(a,request,Vector(AccountJson.actor("a"))))
    assertEquals(StorageFailure.classOf(failure),Some(StorageFailureClass.Fault))
    assertEquals(state,before)
    assertEquals(refusal(auth.receipt(a,request.requestId)),Some(DomainError("not-found","receipt not found")))
  }}
  test("in memory the hook that empties the store's sharing whole removes every member of every group of the owners' mutations with what the sharing hook gave, and each one removed advances the security epoch: nobody reads another's sessions any more; the groups and their open invitations stay; emptied again, when nothing is shared, it advances nothing") {
    val s=new MemoryStore(Fixtures.config())
    val (group,accepted,pending)=(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID())
    s.mutations.mutate("a") { unit => unit.created(group,"readers"); unit.invited(accepted,group,"b"); unit.invited(pending,group,"c") }
    s.mutations.mutate("b")(_.accepted(accepted,group))
    s.share("b","c")
    val (ofA,ofB)=(s.archive.ingest("a",revision(source(),0,question)).sessionId,s.archive.ingest("b",revision(source(),0,question)).sessionId)
    def read: List[Boolean] = List(("b",ofA),("a",ofB),("c",ofB)).map((who,what) => refusal(s.archive.session(who,what)).isEmpty)
    def kept=(s.mutations.mutate("a")(unit => (unit.owns(group),unit.members(group),unit.invitations(group))),s.mutations.groups("a"),s.mutations.groups("b").groups,s.mutations.groups("c").invitations.map(_.id))
    assertEquals((read,kept._1),(List(true,true,true),(true,2,1)))
    val before=s.epochs.security()
    s.revokeAllSharing()
    assertEquals((read,s.epochs.security()),(List(false,false,false),before+3),"the group's two members and the one sharing of the hook, each removed")
    assertEquals(kept,((true,0,1),GroupsResult(Nil,Nil),Nil,List(pending)))
    s.revokeAllSharing()
    assertEquals((read,s.epochs.security(),kept._1),(List(false,false,false),before+3,(true,0,1)))
  }
}
/** PostgreSQL's leg, and what only PostgreSQL has of the owner's mutations (PostgresOwnerMutations): a step is a
  * savepoint of the unit's transaction, so what the step took is given back when the step is undone. */
final class OwnerMutationsPostgresTest extends OwnerMutationsContract(PostgresAdapter) {
  import AccountFixtures.{refusal,session,sessionRefused}
  import OwnerMutationsContract.Refused
  test("on PostgreSQL a hold that the work takes inside a step ends with the step when the step is undone: after a refused step in which the unit shared its user's row and pinned its session, a sign-out of that session takes effect while the unit is still open, and the unit reads the session ended") { PostgresAdapter.store(Fixtures.config()) { s =>
    val auth=s.auth(s.config)
    val (cookie,a)=session(auth,"a")
    val (signedOut,live)=s.mutations.mutate("a") { unit =>
      val users=unit.accounts.directory(None,auth.declared)
      unit.attempt[Unit] {
        assert(unit.shared("a") && unit.accounts.pin(users,Credentials.credential(a)),"the step shares the row and pins the session")
        throw new Refused
      } { case _: Refused => () }
      // The savepoint of the step was rolled back to. The sign-out is a unit of the account units, on a thread of
      // its own: it is waited for here, inside the open unit, and no longer than the hooks' patience.
      val (_,signOut)=UploadHooks.started("owner-mutations-step-hold")(auth.logout(a))
      (scala.util.Try(UploadHooks.outcome(signOut)),unit.accounts.live(users,Credentials.credential(a)))
    }
    assert(signedOut.isSuccess,s"the sign-out took effect while the unit was open: $signedOut")
    assertEquals((live,refusal(auth.browser(cookie))),(false,sessionRefused))
  }}
}
