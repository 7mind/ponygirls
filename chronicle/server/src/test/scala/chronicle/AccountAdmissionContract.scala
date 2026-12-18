package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.api.*
import io.circe.Json
import java.lang.reflect.{InvocationTargetException,Proxy}
import java.time.Clock
import java.util.UUID
import java.util.concurrent.{CountDownLatch,TimeUnit}
import java.util.concurrent.atomic.AtomicReference
import ponygirls.auth.{AccountFailure,AccountJson,AccountRequest,AttemptLimiter,CookieEffect,IndexingPolicy,IndexingPreference,IndexingService,Totp}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.*

abstract class AccountAdmissionContract extends munit.FunSuite {
  override val munitTimeout = 90.seconds
  protected val indexing = IndexingPolicy(defaultEnabled=true,allowOptIn=true,allowOptOut=true)
  protected val administrator = "a"
  protected val displayPage = 100
  protected val bulk = List.tabulate(displayPage-1)(i => f"batch$i%03d")
  private val word = "plum"
  private val authority = ManifestAuthority("account-admission-contract",None)
  private val field = SessionProjection.Keys.project
  private val namespaces = Vector(SessionProjection.piecesNamespace,SessionProjection.headsNamespace)

  protected def config(extra: List[String]): Config = {
    val base=AccountFixtures.switchedOn(Fixtures.config()).copy(indexingPolicy=indexing)
    val template=base.users.head.copy(admin=false)
    base.copy(users=base.users ++ extra.map(id => template.copy(id=id,login=id)))
  }
  protected def next(config: Config): Config = config.copy(annotation=config.annotation.copy(model="admission-next"))
  protected final class Writes {
    private val events=new AtomicReference(Vector.empty[(String,String)])
    private val callback=new AtomicReference[(String,String) => Unit]((_,_) => ())
    def seen(namespace: String,op: String): Unit = {
      events.updateAndGet(_ :+ (namespace -> op))
      callback.get()(namespace,op)
    }
    def during[A](listen: (String,String) => Unit)(run: => A): A = {
      callback.set(listen)
      try run finally callback.set((_,_) => ())
    }
    def clear(): Unit = events.set(Vector.empty)
    def calls: Vector[(String,String)] = events.get()
  }
  protected enum LegacyStep { case GroupHeld, InvitationHeld, MemberAdded, GroupDeleted }

  /** Observe the real owner view between statements, before the receipt and admission flush. */
  private def observing(f: Store)(passed: (String,LegacyStep) => Unit): Auth = {
    val mutations=new OwnerMutations {
      private val actual=f.mutations
      def mutate[A](owner: String)(work: OwnerUnit => A): A = actual.mutate(owner) { real =>
        val view=Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](classOf[OwnerUnit]),(_,method,raw) => {
          val args=Option(raw).getOrElse(Array.empty[AnyRef])
          val result=try method.invoke(real,args*) catch { case error: InvocationTargetException => throw error.getCause }
          method.getName match {
            case "held" if result==java.lang.Boolean.TRUE => passed(owner,LegacyStep.GroupHeld)
            case "invitation" if result.asInstanceOf[Option[UUID]].nonEmpty => passed(owner,LegacyStep.InvitationHeld)
            case "accepted" => passed(owner,LegacyStep.MemberAdded)
            case "deleted" => passed(owner,LegacyStep.GroupDeleted)
            case _ => ()
          }
          result
        }).asInstanceOf[OwnerUnit]
        work(view)
      }
      def groups(owner: String): GroupsResult = actual.groups(owner)
      def receipt(owner: String,request: UUID): Result = actual.receipt(owner,request)
      def retryFailedPlan(owner: String): RetryFailedPlan = actual.retryFailedPlan(owner)
      def massRetryPlan(owner: String)(judged: AccountReading => Unit): MassRetryPlan = actual.massRetryPlan(owner)(judged)
      def reindexPlan(owner: String)(judge: AccountReading => Unit): OwnerReindexPreview = actual.reindexPlan(owner)(judge)
      def profileSwitchPlan(owner: String)(judge: AccountReading => Unit): OwnerProfileSwitch.Preview = actual.profileSwitchPlan(owner)(judge)
      def reindexStatus(owner: String,request: UUID)(judge: AccountReading => Unit): ReindexStatusResult = actual.reindexStatus(owner,request)(judge)
    }
    Auth.over(f.accounts,mutations,f.setup,f.auth.jobs,f.clock)
  }

  protected type Reading[A] = (AccountReading,Set[String],RetrievalReads,RetrievalReads) => A
  protected trait Store {
    def setup: Config
    def clock: Clock
    def authFor(config: Config): Auth
    def auth: Auth
    def mutations: OwnerMutations
    def accounts: AccountUnits
    def archive: SessionArchive
    def port: SearchUnits
    def profile: RetrievalProfile
    def writes: Writes
    def read[A](group: Option[UUID])(work: Reading[A]): A
    def readerAtSnapshot(thread: Thread,snapshot: CountDownLatch): Unit
    def firstLegacyHold(group: UUID,invitation: UUID,step: LegacyStep): Unit
    def waitingForWriter(thread: Thread,winner: Thread,step: LegacyStep): Unit
    def beforeFence[A](run: => A)(pause: () => Unit): A
    def expireInvitations(): Unit
    def epoch: Long
    def deployNext(): Auth
    def underDefault[A](enabled: Boolean)(work: SearchUnits => A): A
  }
  protected def fixture(extra: List[String])(run: Store => Unit): Unit
  protected def await(latch: CountDownLatch): Unit =
    Check(latch.await(UploadHooks.patience.toNanos,TimeUnit.NANOSECONDS),"test","admission barrier not reached")

  private def checkWrites[A](f: Store,op: String,count: Int)(work: => A): A = {
    f.writes.clear()
    val result=work
    assertEquals(f.writes.calls,Vector.fill(count)(namespaces.map(_ -> op)).flatten)
    result
  }
  private def enabled[A](f: Store,count: Int)(work: => A): A = checkWrites(f,"setAdmissionEnabled",count)(work)
  private def edges[A](f: Store,count: Int)(work: => A): A = checkWrites(f,"setAdmissionMembership",count)(work)
  private def silent[A](f: Store)(work: => A): A = checkWrites(f,"",0)(work)
  private def withPlane[A](f: Store)(run: AccountPlane => IO[A]): A = AccountPlane.resource(f.auth).use(run).unsafeRunSync()
  private def dispatcher(f: Store) = new AccountFixtures.Dispatcher(f.auth)
  private def signup(f: Store,name: String): String = enabled(f,1)(dispatcher(f).signUp(name))
  private def admin(f: Store): String = AccountFixtures.signIn(f.auth,administrator)
  private def identityOf(f: Store,session: String): Identity = f.auth.browser(session)
  private def adminRequest(d: AccountFixtures.Dispatcher,session: String,path: String,body: Json) =
    d.request("POST",path,Some(body),Some(session),Some(administrator))
  private def empty = Json.obj()
  private def envelope(op: Operation): ClientEnvelope = ClientEnvelope(UUID.randomUUID(),op)
  private def mutation(f: Store,actor: Identity,op: Operation): UUID =
    f.auth.mutate(actor,envelope(op)).asInstanceOf[Result.Mutation].receipt.entityId.get
  private def group(f: Store,owner: Identity): UUID = edges(f,1)(mutation(f,owner,Operation.CreateGroup("admission")))
  private def invite(f: Store,owner: Identity,group: UUID,target: String): UUID = silent(f)(mutation(f,owner,Operation.Invite(group,target)))
  private def accept(f: Store,member: Identity,invite: UUID): Unit = edges(f,1) { mutation(f,member,Operation.AcceptInvite(invite,true)); () }
  private def joined(f: Store,owner: Identity,member: Identity): UUID = {
    val id=group(f,owner)
    accept(f,member,invite(f,owner,id,member.user.id))
    id
  }
  private def install(f: Store,owner: String): String = {
    val id=UUID.randomUUID().toString
    f.port.write { (_,pieces,heads) =>
      val vector=List.tabulate(f.profile.space.dimensions)(i => if(i==0) 1d else 0d)
      def in(unit: RetrievalUnit,mode: ManifestMode,components: Option[List[Double]]): Unit = {
        val incarnation=unit.createIncarnation(id,Incarnation.Initial)(true)
        val owners=Set(owner)
        val desc=unit.beginDescription(DescriptionSpec(id,incarnation,DescriptionTarget.Install("1",None,owners),id,
          ManifestDescription(Vector.empty,Set.empty,true,false,None),1))
        assertEquals(unit.appendDescription(desc,0,Vector(field.pair(id))),1)
        val chunk=InputChunk("one",word,ChunkProvenance("text",None,None,None))
        val progress=StageProgress.append(StageProgress.Empty,chunk,components)
        val token=unit.beginStage(StageSpec(id,incarnation,"1",None,authority,LexicalRule.id,mode,1,desc,owners,Some(owner),None,progress.digest,None))(Some(authority))
        assertEquals(unit.stagePart(token,StagePart.Chunks(0,Vector(chunk),Vector(components)))(Some(authority)),progress)
        StageSeals.finish(unit,token,progress)(Some(authority))
        unit.installStage(token)(Some(authority))
        ()
      }
      in(pieces,ManifestMode.Vectors(f.profile,ManifestVectorForm.Float32),Some(vector))
      in(heads,ManifestMode.WordsOnly,None)
    }
    id
  }
  private def query(reader: String,ids: Set[String]): RetrievalQuery =
    RetrievalQuery(SourceAdmission.Reader(reader),word,RetrievalMode.Lexical,Vector.empty,false,0,50,EpochSeconds(BigDecimal(0)),None,Some(SourceIds.of(ids)))
  private def hits(unit: RetrievalReads,reader: String,ids: Set[String]): Set[String] = unit.search(query(reader,ids),None).hits.map(_.id).toSet
  private def sees(f: Store,reader: String,ids: Set[String],expected: Set[String]): Unit = f.port.read { (_,pieces,heads) =>
    assertEquals(hits(pieces,reader,ids),expected,"pieces")
    assertEquals(hits(heads,reader,ids),expected,"heads")
  }
  private def installations(port: SearchUnits,ids: Set[String]) = port.read { (_,pieces,heads) =>
    Vector(pieces,heads).map { unit =>
      val records=unit.manifestRecords(None,50).filter(record => ids(record.source))
      assertEquals(records.map(_.source).toSet,ids)
      records.map(record => (record,unit.manifestPieces(record.source,record.head.pin,0,record.chunkCount)))
    }
  }
  private case class Snapshot(enabled: Boolean,members: Set[String],pieces: Set[String],heads: Set[String])
  private def snapshot(f: Store,account: String,reader: String,source: String,group: Option[UUID]): Snapshot =
    f.read(group)((accounts,members,pieces,heads) =>
      Snapshot(accounts.enabled(account),members,hits(pieces,reader,Set(source)),hits(heads,reader,Set(source))))

  test("real enablement and overlapping memberships control both reader scopes without changing installations") { fixture(Nil) { f =>
    val a="alder"; val b="birch"; val c="cedar"
    val as=signup(f,a); val bs=signup(f,b); val cs=signup(f,c)
    val ai=identityOf(f,as); val bi=identityOf(f,bs); val ci=identityOf(f,cs)
    val x=install(f,a); val y=install(f,b); val z=install(f,c); val ids=Set(x,y,z)
    val original=installations(f.port,ids)
    sees(f,a,ids,Set(x)); sees(f,b,ids,Set(y)); sees(f,c,ids,Set(z))
    val g1=joined(f,ai,bi); val g2=joined(f,ai,bi)
    val existing=invite(f,ai,g1,b)
    val replay=envelope(Operation.AcceptInvite(existing,true))
    val receipt=silent(f)(f.auth.mutate(bi,replay))
    assertEquals(silent(f)(f.auth.mutate(bi,replay)),receipt)
    sees(f,a,ids,Set(x,y)); sees(f,b,ids,Set(x,y)); sees(f,c,ids,Set(z))
    val root=admin(f); val d=dispatcher(f)
    enabled(f,1)(d.setEnabled(administrator,root,b,false))
    silent(f)(d.setEnabled(administrator,root,b,false))
    sees(f,a,ids,Set(x)); sees(f,b,ids,Set.empty)
    enabled(f,1)(d.setEnabled(administrator,root,b,true))
    sees(f,b,ids,Set(x,y)); sees(f,c,ids,Set(z))
    val newBs=d.signIn(b,AccountFixtures.imperativePassword)
    silent(f)(d.changePassword(b,newBs,AccountFixtures.imperativePassword,"a different synthetic password"))
    edges(f,1)(mutation(f,ai,Operation.RemoveMember(g1,b)))
    silent(f)(mutation(f,ai,Operation.RemoveMember(g1,b)))
    sees(f,b,ids,Set(x,y))
    edges(f,1)(mutation(f,bi,Operation.LeaveGroup(g2)))
    sees(f,b,ids,Set(y))
    accept(f,ci,invite(f,ai,g1,c))
    enabled(f,1)(d.setEnabled(administrator,root,c,false))
    edges(f,2)(mutation(f,ai,Operation.DeleteGroup(g1)))
    enabled(f,1)(d.setEnabled(administrator,root,c,true))
    sees(f,c,ids,Set(z)); sees(f,a,ids,Set(x))
    assertEquals(installations(f.port,ids),original)
  }}

  test("after the session commits, only completed delivery refunds the sign-in; failure and cancellation keep their slots") { fixture(Nil) { f =>
    withPlane(f) { plane =>
      val body=Json.obj("login" -> Json.fromString(administrator),"password" -> Json.fromString(AccountFixtures.password))
      def signIn(client: String,finish: IO[Unit]): IO[Unit] = plane.browser.accountLogin[Unit](client,IO.pure(Right(body)))(
        raw => AccountRequest("POST","/login",Some(raw),Vector.empty,None,None,client),
        raw => IO(AccountJson.decodeLogin(raw)).attemptNarrow[AccountFailure])(
        reply => reply.cookie match {
          case CookieEffect.Set(secret) => IO.uncancelable { _ =>
            IO.blocking(assertEquals(f.auth.browser(secret).user.id,administrator)) *> finish
          }.map(Right(_))
          case CookieEffect.Keep => fail("the dispatched sign-in did not establish a session")
        },_ => fail("imperative accounts must use the dispatcher")).rethrow.map(answer => assert(answer.isRight))
      def remaining(client: String): IO[Int] = (1 to AttemptLimiter.RequestsPerAddress).toList.traverse { _ =>
        plane.limiter.signIn(client)(_ => IO.unit)(_ => false)
      }.map(_.count(_.isRight))
      val (completed,failed,cancelled)=("192.0.2.31","192.0.2.32","192.0.2.33")
      val stopped=new IllegalStateException("synthetic response writer stopped")
      for {
        _ <- signIn(completed,IO.unit)
        available <- remaining(completed)
        error <- signIn(failed,IO.raiseError(stopped)).attempt
        afterFailure <- remaining(failed)
        outcome <- signIn(cancelled,IO.canceled).start.flatMap(_.join)
        afterCancel <- remaining(cancelled)
      } yield {
        assert(error.left.exists(_ eq stopped))
        assert(outcome.isCanceled)
        assertEquals(available,AttemptLimiter.RequestsPerAddress)
        assertEquals(afterFailure,available-1)
        assertEquals(afterCancel,available-1)
      }
    }
  }}

  test("pending rejection, approval and enrollment go through the account API") { fixture(Nil) { f =>
    val root=admin(f)
    val pending=f.setup.copy(accounts=f.setup.accounts.map(c => c.copy(signup=c.signup.copy(requireApproval=true),enrollment=c.enrollment.copy(enabled=true))))
    val d=new AccountFixtures.Dispatcher(f.authFor(pending))
    val approved="approved"; val rejected="rejected"; val enrolled="enrolled"
    for (name <- List(approved,rejected)) assertEquals(silent(f)(d.signUpReply(name)).status,202)
    val x=install(f,approved); val y=install(f,rejected); val z=install(f,enrolled); val ids=Set(x,y,z)
    sees(f,approved,ids,Set.empty); sees(f,rejected,ids,Set.empty); sees(f,enrolled,ids,Set.empty)
    assertEquals(silent(f)(adminRequest(d,root,s"/admin/users/$rejected/reject",empty)).status,200)
    assertEquals(enabled(f,1)(adminRequest(d,root,s"/admin/users/$approved/approve",empty)).status,200)
    val issued=silent(f)(adminRequest(d,root,"/admin/enrollments",Json.obj("username" -> Json.fromString(enrolled))))
    assertEquals(issued.status,200)
    val code=issued.body.hcursor.get[String]("code").toOption.get
    val secret="GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    val totp=Totp.code(Totp.decodeSecret(secret).get,Totp.stepAt(f.clock.instant()))
    val body=Json.obj("code" -> Json.fromString(code),"email" -> Json.fromString("enrolled@example.test"),
      "password" -> Json.fromString(AccountFixtures.imperativePassword),"totpSecret" -> Json.fromString(secret),
      "totpCode" -> Json.fromString(totp),"requireTotp" -> Json.False)
    assertEquals(enabled(f,1)(d.request("POST","/enrollments/redeem",Some(body),None,None)).status,200)
    sees(f,approved,ids,Set(x)); sees(f,rejected,ids,Set.empty); sees(f,enrolled,ids,Set(z))
  }}

  test("delete drains the real member set, not the group display page; full and expired invites write nothing") { fixture(bulk) { f =>
    val ai=identityOf(f,signup(f,"alder")); val zi=identityOf(f,signup(f,"zinnia"))
    val x=install(f,ai.user.id)
    val g=group(f,ai)
    val reserved=invite(f,ai,g,zi.user.id)
    // These users were declared at start. The invitation and acceptance for each still run through Auth.
    bulk.foreach { id =>
      val member=Identity(UserInfo(id,id,AccountFixtures.everyScope),true,"",None,None)
      accept(f,member,invite(f,ai,g,id))
    }
    assertEquals(silent(f)(intercept[DomainError](mutation(f,ai,Operation.Invite(g,administrator)))).code,"invalid")
    accept(f,zi,reserved)
    assertEquals(f.auth.groups(ai).groups.head.members.size,displayPage)
    assert(!f.auth.groups(ai).groups.head.members.contains(zi.user.id))
    sees(f,zi.user.id,Set(x),Set(x))
    val root=admin(f); val d=dispatcher(f)
    enabled(f,1)(d.setEnabled(administrator,root,zi.user.id,false))
    edges(f,displayPage+1)(mutation(f,ai,Operation.DeleteGroup(g)))
    enabled(f,1)(d.setEnabled(administrator,root,zi.user.id,true))
    sees(f,zi.user.id,Set(x),Set.empty)
    val other=group(f,ai); val expiring=invite(f,ai,other,zi.user.id)
    assert(f.auth.groups(zi).invitations.exists(_.id==expiring))
    f.expireInvitations()
    assertEquals(silent(f)(intercept[DomainError](mutation(f,zi,Operation.AcceptInvite(expiring,true)))).code,"not-found")
  }}

  private def failureAfter(f: Store,namespace: String,method: String)(run: => Any): Unit = {
    val stopped=RetrievalError("invalid","injected refusal after admission write")
    f.writes.clear()
    val failure=f.writes.during((ns,op) => if(ns==namespace && op==method) throw stopped) {
      intercept[StorageFailure](run)
    }
    assertEquals(failure.origin,stopped)
    assertEquals(f.writes.calls,namespaces.take(namespaces.indexOf(namespace)+1).map(_ -> method))
  }
  test("catching a refusal between the joint projection's fact writes still aborts the scope") { fixture(Nil) { f =>
    val owner="joint-activation"; val source=install(f,owner)
    val before=snapshot(f,owner,owner,source,None)
    assertEquals(before,Snapshot(false,Set.empty,Set.empty,Set.empty))
    val stopped=RetrievalError("invalid","injected refusal after pieces activation")
    f.writes.clear()
    var caughtInCallback=false
    val result=f.writes.during((ns,op) => if(ns==namespaces.head && op=="setAdmissionEnabled") throw stopped) {
      scala.util.Try(f.port.write { (account,_,_) =>
        try account.activated(owner,owner,"synthetic projection credential")
        catch { case `stopped` => caughtInCallback=true }
      })
    }
    assert(caughtInCallback)
    assertEquals(f.writes.calls,Vector(namespaces.head -> "setAdmissionEnabled"))
    assertEquals((snapshot(f,owner,owner,source,None),result.failed.toOption),(before,Some(stopped)))
    enabled(f,1)(f.port.write((account,_,_) => account.activated(owner,owner,"synthetic projection credential")))
    sees(f,owner,Set(source),Set(source))
  }}

  test("account rollback after either namespace restores directory, session, epoch and reader scope") { fixture(Nil) { f =>
    val as=signup(f,"alder"); val bs=signup(f,"birch")
    val g=joined(f,identityOf(f,as),identityOf(f,bs))
    val x=install(f,"alder"); val root=admin(f); val d=dispatcher(f)
    val before=snapshot(f,"birch","birch",x,Some(g)); val epoch=f.epoch
    assertEquals(before,Snapshot(true,Set("alder","birch"),Set(x),Set(x)))
    namespaces.foreach { ns =>
      failureAfter(f,ns,"setAdmissionEnabled")(d.setEnabled(administrator,root,"birch",false))
      assertEquals(snapshot(f,"birch","birch",x,Some(g)),before)
      assertEquals(f.epoch,epoch)
      assert(f.auth.accountSession(bs).nonEmpty)
    }
    enabled(f,1)(d.setEnabled(administrator,root,"birch",false))
    assert(f.auth.accountSession(bs).isEmpty)
    sees(f,"birch",Set(x),Set.empty)
  }}

  test("owner rollback after either namespace restores invite, receipt, epoch and reader scope; a named attempt queues nothing") { fixture(Nil) { f =>
    val ai=identityOf(f,signup(f,"alder")); val bi=identityOf(f,signup(f,"birch"))
    val g=group(f,ai); val invitation=invite(f,ai,g,bi.user.id); val x=install(f,ai.user.id)
    val request=envelope(Operation.AcceptInvite(invitation,true))
    val before=snapshot(f,bi.user.id,bi.user.id,x,Some(g)); val epoch=f.epoch
    assertEquals(before,Snapshot(true,Set(ai.user.id),Set.empty,Set.empty))
    namespaces.foreach { ns =>
      failureAfter(f,ns,"setAdmissionMembership")(f.auth.mutate(bi,request))
      assertEquals(snapshot(f,bi.user.id,bi.user.id,x,Some(g)),before)
      assertEquals(f.epoch,epoch)
      assert(f.auth.groups(bi).invitations.exists(_.id==invitation))
      assertEquals(intercept[DomainError](f.auth.receipt(bi,request.requestId)).code,"not-found")
    }
    val newGroup=UUID.randomUUID()
    val named=DomainError("conflict","named attempt")
    silent(f) { f.mutations.mutate(ai.user.id) { unit =>
      unit.attempt { unit.created(newGroup,"rolled back"); throw named } { case `named` => () }
    }}
    assertEquals(f.auth.groups(ai).groups.map(_.id),List(g))
    assertEquals(f.epoch,epoch)
    val committed=edges(f,1)(f.auth.mutate(bi,request))
    assertEquals(silent(f)(f.auth.mutate(bi,request)),committed)
    assertEquals(f.auth.receipt(bi,request.requestId),committed)
    assert(!f.auth.groups(bi).invitations.exists(_.id==invitation))
    sees(f,bi.user.id,Set(x),Set(x))
  }}

  test("an observer next to an account writer sees legacy and both admissions together") { fixture(Nil) { f =>
    val ai=identityOf(f,signup(f,"alder")); val bi=identityOf(f,signup(f,"birch")); val g=joined(f,ai,bi)
    val x=install(f,ai.user.id); val root=admin(f); val d=dispatcher(f)
    def inspect() = snapshot(f,bi.user.id,bi.user.id,x,Some(g))
    val before=inspect()
    val part=new CountDownLatch(1); val release=new CountDownLatch(1); val snap=new CountDownLatch(1)
    val completed=new CountDownLatch(1)
    f.writes.during((ns,op) => if(ns==namespaces.head && op=="setAdmissionEnabled") { part.countDown(); await(release) }) {
      val (_,writer)=UploadHooks.started("admission-account-writer") {
        try d.setEnabled(administrator,root,bi.user.id,false) finally completed.countDown()
      }
      val read=try {
        await(part)
        val (thread,reader)=UploadHooks.started("admission-reader") {
          f.read(Some(g)) { (account,members,pieces,heads) =>
            val projected=account.enabled(bi.user.id)
            snap.countDown(); await(completed)
            Snapshot(projected,members,hits(pieces,bi.user.id,Set(x)),hits(heads,bi.user.id,Set(x)))
          }
        }
        f.readerAtSnapshot(thread,snap)
        (reader,snap.getCount==0L)
      } finally release.countDown()
      UploadHooks.outcome(writer)
      val after=inspect()
      assertEquals(after,before.copy(enabled=false,pieces=Set.empty,heads=Set.empty))
      assertEquals(UploadHooks.outcome(read._1),if(read._2) before else after)
    }
  }}

  test("accept and delete serialize at the existing locks whichever mutation wins") { fixture(Nil) { f =>
    val ai=identityOf(f,signup(f,"alder")); val bi=identityOf(f,signup(f,"birch")); val x=install(f,ai.user.id)
    for (acceptWins <- List(true,false)) {
      val g=group(f,ai); val invitation=invite(f,ai,g,bi.user.id)
      val accepting=envelope(Operation.AcceptInvite(invitation,true))
      val deleting=envelope(Operation.DeleteGroup(g))
      import LegacyStep.*
      val (winnerId,firstHold,lastHold,waitAt)=
        if(acceptWins) (bi.user.id,InvitationHeld,MemberAdded,GroupHeld)
        else (ai.user.id,GroupHeld,GroupDeleted,InvitationHeld)
      val firstLocked=new CountDownLatch(1); val proceed=new CountDownLatch(1)
      val lastLocked=new CountDownLatch(1); val release=new CountDownLatch(1)
      val auth=observing(f) { (owner,step) =>
        if(owner==winnerId && step==firstHold) { firstLocked.countDown(); await(proceed) }
        if(owner==winnerId && step==lastHold) { lastLocked.countDown(); await(release) }
      }
      def acceptNow()=auth.mutate(bi,accepting)
      def deleteNow()=auth.mutate(ai,deleting)
      val (winner,first)=UploadHooks.started("admission-race-winner")(if(acceptWins) acceptNow() else deleteNow())
      val second=try {
        await(firstLocked)
        f.firstLegacyHold(g,invitation,firstHold)
        proceed.countDown()
        await(lastLocked)
        val (thread,task)=UploadHooks.started("admission-race-contender") {
          scala.util.Try(if(acceptWins) deleteNow() else acceptNow())
        }
        // Delete waits at the owned-group SELECT on the new member's FK hold; accept waits at
        // the invitation SELECT on the legacy cascade. Memory excludes at the archive lock.
        f.waitingForWriter(thread,winner,waitAt)
        task
      } finally { proceed.countDown(); release.countDown() }
      UploadHooks.outcome(first)
      val losing=UploadHooks.outcome(second)
      if(acceptWins) assert(losing.isSuccess) else assertEquals(losing.failed.get.asInstanceOf[DomainError].code,"not-found")
      assertEquals(f.writes.calls.size,if(acceptWins) 6 else 2)
      assertEquals(snapshot(f,bi.user.id,bi.user.id,x,Some(g)),Snapshot(true,Set.empty,Set.empty,Set.empty))
      assertEquals(f.auth.groups(bi).invitations,Nil)
    }
  }}

  private def fields(port: SearchUnits,reader: String,ids: Set[String]): Vector[List[ValueCount]] = port.read { (_,pieces,heads) =>
    val request=ValuesQuery(query(reader,ids).scope,ValueCorpus.Heads,field.key,ValueOrder.ByValue,None,None,10,ValuesBudget.Unrestricted)
    Vector(pieces.values(request),heads.values(request))
  }
  private def semantic(port: SearchUnits,profile: RetrievalProfile,reader: String,ids: Set[String]): List[String] = port.read { (_,pieces,_) =>
    val vector=List.tabulate(profile.space.dimensions)(i => if(i==0) 1d else 0d)
    pieces.search(query(reader,ids).copy(mode=RetrievalMode.Semantic),Some(vector)).hits.map(_.id)
  }

  test("a deployed default changes inherited consent without writing either namespace") { fixture(Nil) { f =>
    val owner="inherits-default"
    signup(f,owner)
    val id=install(f,owner); val ids=Set(id)
    val original=installations(f.port,ids)
    val storedFields=fields(f.port,owner,ids)
    assert(storedFields.forall(_.size==1))
    val preference=f.port.write((account,_,_) => account.accounts.indexing(IndexingService.Chronicle,indexing).get(owner))
    assertEquals(preference,IndexingPreference.inherited)
    def inspect(port: SearchUnits,enabled: Boolean): Unit = {
      assertEquals(installations(port,ids),original)
      assertEquals(fields(port,owner,ids),storedFields)
      assertEquals(semantic(port,f.profile,owner,ids),if(enabled) List(id) else Nil)
      port.read { (_,pieces,heads) =>
        val expected=if(enabled) ids else Set.empty[String]
        assertEquals(hits(pieces,owner,ids),expected)
        assertEquals(hits(heads,owner,ids),expected)
      }
    }
    inspect(f.port,true)
    for (enabled <- List(false,true)) silent(f)(f.underDefault(enabled)(port => inspect(port,enabled)))
  }}

  test("consent, override, target switch and rebuild make no index writes") { fixture(Nil) { f =>
    val as=signup(f,"alder"); val ai=identityOf(f,as); val root=admin(f)
    val x=install(f,ai.user.id); val ids=Set(x)
    val installed=installations(f.port,ids)
    def currentFields()=fields(f.port,ai.user.id,ids)
    def currentSemantic()=semantic(f.port,f.profile,ai.user.id,ids)
    val storedFields=currentFields()
    assert(storedFields.forall(_.size==1)); assertEquals(currentSemantic(),List(x))
    def indexingRequest(path: String,session: String,actor: String,body: Json): Unit = silent(f) {
      val reply=withPlane(f) { plane =>
        plane.api.handleIndexing(indexing,plane.declared,f.auth.indexing(plane),AccountRequest("POST",path,Some(body),
          Vector(AccountJson.actor(actor)),f.auth.accountSession(session),Some(session),"192.0.2.251"))
      }
      assertEquals(reply.status,200,reply.body.noSpaces)
    }
    def choice(value: String): Unit = indexingRequest("/indexing",as,ai.user.id,Json.obj("choice" -> Json.fromString(value)))
    def overrideChoice(value: String): Unit = indexingRequest("/admin/indexing",root,administrator,Json.obj(
      "userId" -> Json.fromString(ai.user.id),"override" -> Json.fromString(value),"currentPassword" -> Json.fromString(AccountFixtures.password)))
    choice("disabled")
    assertEquals(currentFields(),storedFields); sees(f,ai.user.id,ids,Set.empty); assertEquals(currentSemantic(),Nil)
    choice("enabled")
    assertEquals(currentSemantic(),List(x)); sees(f,ai.user.id,ids,ids)
    val stale=intercept[DomainError] {
      f.beforeFence(sees(f,ai.user.id,ids,ids))(() => { choice("disabled"); choice("enabled") })
    }
    assertEquals(stale.code,"unavailable")
    overrideChoice("disabled")
    assertEquals(currentFields(),storedFields); sees(f,ai.user.id,ids,Set.empty); assertEquals(currentSemantic(),Nil)
    overrideChoice("inherit")
    // Create a legacy source so that rebuild must also change real job authority.
    f.archive.ingest(ai.user.id,Fixtures.snapshot())
    val deployed=f.deployNext()
    val switch=deployed.previewOwnerProfileSwitch(ai)
    assertNotEquals(switch.currentProfile,switch.targetProfile)
    silent(f)(deployed.applyOwnerProfileSwitch(ai,OwnerProfileSwitch.Apply(UUID.randomUUID(),switch.targetProfile,switch.selectionHash),Vector(AccountJson.actor(ai.user.id))))
    val plan=deployed.previewOwnerReindex(ai)
    assertEquals(plan.currentTargetProfile,switch.targetProfile)
    val rebuilt=silent(f)(deployed.mutate(ai,envelope(Operation.ApplyOwnerReindex(plan.targetProfile,plan.selectionHash,true))))
    assertEquals(rebuilt.asInstanceOf[Result.OwnerReindexed].result.heads,1L)
    assertEquals(installations(f.port,ids),installed); assertEquals(currentFields(),storedFields)
    assertEquals(currentSemantic(),List(x)); sees(f,ai.user.id,ids,ids)
  }}
}
