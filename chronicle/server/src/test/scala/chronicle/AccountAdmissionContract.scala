package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.*
import io.circe.Json
import java.time.Clock
import java.util.UUID
import java.util.concurrent.{CountDownLatch,TimeUnit}
import java.util.concurrent.atomic.AtomicReference
import ponygirls.auth.{AccountJson,AccountRequest,IndexingPolicy,Totp}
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
  protected type Reading[A] = (AccountReading,Set[String],RetrievalReads,RetrievalReads) => A
  protected trait Store {
    def setup: Config
    def clock: Clock
    def authFor(config: Config): Auth
    def auth: Auth
    def mutations: OwnerMutations
    def archive: SessionArchive
    def port: SearchUnits
    def profile: RetrievalProfile
    def writes: Writes
    def read[A](group: Option[UUID])(work: Reading[A]): A
    def readerAtSnapshot(thread: Thread,snapshot: CountDownLatch): Unit
    def waitingForWriter(thread: Thread): Unit
    def beforeFence[A](run: => A)(pause: () => Unit): A
    def expireInvitations(): Unit
    def epoch: Long
    def deployNext(): Auth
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
        assert(unit.sealStage(token,progress,0)(Some(authority)).sealedVersion)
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
  private def installations(f: Store,ids: Set[String]) = f.port.read { (_,pieces,heads) =>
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
    val original=installations(f,ids)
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
    assertEquals(installations(f,ids),original)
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
      def acceptNow()=f.auth.mutate(bi,accepting)
      def deleteNow()=f.auth.mutate(ai,deleting)
      val locked=new CountDownLatch(1); val release=new CountDownLatch(1)
      val writer=new AtomicReference[Thread]()
      f.writes.during((ns,op) => if(ns==namespaces.head && op=="setAdmissionMembership" && (Thread.currentThread() eq writer.get())) {
        locked.countDown(); await(release)
      }) {
        val (_,first)=UploadHooks.started("admission-race-winner") {
          writer.set(Thread.currentThread())
          if(acceptWins) acceptNow() else deleteNow()
        }
        val second=try {
          await(locked)
          val (thread,task)=UploadHooks.started("admission-race-contender") {
            scala.util.Try(if(acceptWins) deleteNow() else acceptNow())
          }
          // PostgreSQL: delete waits for the accepting row's group FK lock; accept waits for the
          // deleted invitation. Memory: whichever starts second waits for the common archive lock.
          f.waitingForWriter(thread)
          task
        } finally release.countDown()
        UploadHooks.outcome(first)
        val losing=UploadHooks.outcome(second)
        if(acceptWins) assert(losing.isSuccess) else assertEquals(losing.failed.get.asInstanceOf[DomainError].code,"not-found")
      }
      assertEquals(f.writes.calls.size,if(acceptWins) 6 else 2)
      assertEquals(snapshot(f,bi.user.id,bi.user.id,x,Some(g)),Snapshot(true,Set.empty,Set.empty,Set.empty))
      assertEquals(f.auth.groups(bi).invitations,Nil)
    }
  }}

  test("consent, override, target switch and rebuild make no index writes") { fixture(Nil) { f =>
    val as=signup(f,"alder"); val ai=identityOf(f,as); val root=admin(f)
    val x=install(f,ai.user.id); val ids=Set(x)
    val installed=installations(f,ids)
    def fields(): Vector[List[ValueCount]] = f.port.read { (_,pieces,heads) =>
      val request=ValuesQuery(query(ai.user.id,ids).scope,ValueCorpus.Heads,field.key,ValueOrder.ByValue,None,None,10,ValuesBudget.Unrestricted)
      Vector(pieces.values(request),heads.values(request))
    }
    def semantic() = f.port.read { (_,pieces,_) =>
      val vector=List.tabulate(f.profile.space.dimensions)(i => if(i==0) 1d else 0d)
      pieces.search(query(ai.user.id,ids).copy(mode=RetrievalMode.Semantic),Some(vector)).hits.map(_.id)
    }
    val storedFields=fields()
    assert(storedFields.forall(_.size==1)); assertEquals(semantic(),List(x))
    def indexingRequest(path: String,session: String,actor: String,body: Json): Unit = silent(f) {
      val reply=AccountPlane.resource(f.auth.accounts,f.auth.declared,f.clock).use { plane =>
        plane.api.handleIndexing(indexing,plane.declared,f.auth.indexing(plane),AccountRequest("POST",path,Some(body),
          Vector(AccountJson.actor(actor)),f.auth.accountSession(session),Some(session),"192.0.2.251"))
      }.unsafeRunSync()
      assertEquals(reply.status,200,reply.body.noSpaces)
    }
    def choice(value: String): Unit = indexingRequest("/indexing",as,ai.user.id,Json.obj("choice" -> Json.fromString(value)))
    def overrideChoice(value: String): Unit = indexingRequest("/admin/indexing",root,administrator,Json.obj(
      "userId" -> Json.fromString(ai.user.id),"override" -> Json.fromString(value),"currentPassword" -> Json.fromString(AccountFixtures.password)))
    choice("disabled")
    assertEquals(fields(),storedFields); sees(f,ai.user.id,ids,Set.empty); assertEquals(semantic(),Nil)
    choice("enabled")
    assertEquals(semantic(),List(x)); sees(f,ai.user.id,ids,ids)
    val stale=intercept[DomainError] {
      f.beforeFence(sees(f,ai.user.id,ids,ids))(() => { choice("disabled"); choice("enabled") })
    }
    assertEquals(stale.code,"unavailable")
    overrideChoice("disabled")
    assertEquals(fields(),storedFields); sees(f,ai.user.id,ids,Set.empty); assertEquals(semantic(),Nil)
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
    assertEquals(installations(f,ids),installed); assertEquals(fields(),storedFields)
    assertEquals(semantic(),List(x)); sees(f,ai.user.id,ids,ids)
  }}
}
