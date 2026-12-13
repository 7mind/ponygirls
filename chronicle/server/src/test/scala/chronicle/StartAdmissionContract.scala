package chronicle

import chronicle.api.*
import java.util.UUID
import ponygirls.retrieval.{AdmissionEdge,AdmissionPage,RetrievalError}

abstract class StartAdmissionContract extends munit.FunSuite {
  protected val namespaces = Vector(SessionProjection.piecesNamespace,SessionProjection.headsNamespace)
  protected val enabledWrite = "setAdmissionEnabled"
  protected val membershipWrite = "setAdmissionMembership"
  private val pageSize = 1024
  private val largeSize = 3000
  private val imperative = "cedar"

  protected final class Writes {
    private var calls = Vector.empty[(String,String)]
    private var after: (String,String) => Unit = (_,_) => ()
    def recorded: Vector[(String,String)] = calls
    def clear(): Unit = calls=Vector.empty
    def seen(namespace: String,op: String): Unit = {
      calls :+= namespace -> op
      after(namespace,op)
    }
    def during[A](listen: (String,String) => Unit)(run: => A): A = {
      after=listen
      try run finally after=(_,_) => ()
    }
  }
  protected trait Store {
    def start(config: Config,report: String => Unit): Unit
    def auth: Auth
    def accounts: AccountUnits
    def port: SearchUnits
    def epoch: Long
    def writes: Writes
    def legacyGroups(owners: Set[String]): Set[AdmissionEdge]
    def countedStart(config: Config,condition: String): Unit = start(config,_ => ())
  }
  protected def fixture(initial: Config)(run: Store => Unit): Unit

  private case class Facts(enabled: Set[String],edges: Set[AdmissionEdge])
  private def readAll[A](page: Option[A] => AdmissionPage[A]): Set[A] = {
    val out=Set.newBuilder[A]
    var next=Option.empty[A]
    var more=true
    while(more) {
      val current=page(next)
      out++=current.rows
      next=current.next
      more=next.nonEmpty
    }
    out.result()
  }
  private def admission(f: Store): Vector[Facts] = f.port.read { (_,pieces,heads) =>
    Vector(pieces,heads).map { unit =>
      Facts(readAll(unit.admissionAccounts(_,pageSize)),readAll(unit.admissionMemberships(_,pageSize)))
    }
  }
  private def equal(f: Store,enabled: Set[String],edges: Set[AdmissionEdge]): Unit =
    assertEquals(admission(f),Vector.fill(namespaces.size)(Facts(enabled,edges)))
  private def users(f: Store,ids: String*): Map[String,Option[String]] =
    f.accounts.read(account => ids.map(id => id -> account.login(id)).toMap)
  private def mutation(f: Store,actor: Identity,op: Operation): UUID =
    f.auth.mutate(actor,ClientEnvelope(UUID.randomUUID(),op)).asInstanceOf[Result.Mutation].receipt.entityId.get
  private def joined(f: Store,owner: Identity,member: Identity): Set[AdmissionEdge] = {
    val group=mutation(f,owner,Operation.CreateGroup("start admission"))
    val invite=mutation(f,owner,Operation.Invite(group,member.user.id))
    mutation(f,member,Operation.AcceptInvite(invite,true))
    Set(AdmissionEdge(owner.user.id,group.toString),AdmissionEdge(member.user.id,group.toString))
  }
  private def switchedOff(initial: Config): Config = initial.copy(accounts=initial.accounts.map { accounts =>
    accounts.copy(enabled=false,signup=accounts.signup.copy(enabled=false),enrollment=accounts.enrollment.copy(enabled=false))
  })
  private def redeclared(initial: Config): Config = {
    val revised=initial.users.collect {
      case u if u.id=="a" => u.copy(login="renamed")
      case u if u.id=="b" => u.copy(enabled=false)
    }
    initial.copy(users=revised :+ initial.users.head.copy(id="d",login="d",admin=false))
  }
  private def expectWrites(f: Store,enabled: Int,edges: Int): Unit = {
    val counts=f.writes.recorded.groupMapReduce(identity)(_ => 1)(_ + _)
    val expected=namespaces.flatMap { ns =>
      Vector((ns -> enabledWrite) -> enabled,(ns -> membershipWrite) -> edges).filter(_._2>0)
    }.toMap
    assertEquals(counts,expected)
  }

  test("cold start and redeclaration mirror final enablement, keeping memberships while accounts are disabled") {
    val initial=AccountFixtures.switchedOn(Fixtures.config())
    fixture(initial) { f =>
      f.start(initial,_ => ())
      expectWrites(f,enabled=3,edges=0)
      equal(f,Set("a","b","c"),Set.empty)
      val (_,a)=AccountFixtures.session(f.auth,"a")
      val (_,b)=AccountFixtures.session(f.auth,"b")
      val session=new AccountFixtures.Dispatcher(f.auth).signUp(imperative)
      val edges=joined(f,a,b) ++ joined(f,a,f.auth.browser(session))
      equal(f,Set("a","b","c",imperative),edges)
      val on=redeclared(initial)
      val off=switchedOff(on)
      f.writes.clear()
      f.start(off,_ => ())
      expectWrites(f,enabled=4,edges=0)
      assertEquals(users(f,"a","b","c","d",imperative),Map("a" -> Some("renamed"),"b" -> None,"c" -> None,
        "d" -> Some("d"),imperative -> None))
      equal(f,Set("a","d"),edges)
      f.writes.clear()
      f.start(on,_ => ())
      expectWrites(f,enabled=1,edges=0)
      assertEquals(users(f,imperative),Map(imperative -> Some(imperative)))
      equal(f,Set("a","d",imperative),edges)
    }
  }

  test("start removes extra facts, restores missing ones per namespace and writes nothing on a warm repeat") {
    val initial=Fixtures.config()
    fixture(initial) { f =>
      f.start(initial,_ => ())
      val edges=joined(f,AccountFixtures.session(f.auth,"a")._2,AccountFixtures.session(f.auth,"b")._2)
      f.port.write { (_,pieces,heads) =>
        Vector(pieces,heads).zip(Vector("a","b")).foreach { (unit,missing) =>
          val lost=edges.find(_.account==missing).get
          unit.setAdmissionEnabled(missing,false)
          unit.setAdmissionEnabled(s"extra-$missing",true)
          unit.setAdmissionMembership(lost.account,lost.group,false)
          unit.setAdmissionMembership("extra","not-a-chronicle-group",true)
        }
      }
      assert(admission(f).forall(facts => facts.enabled.exists(_.startsWith("extra-")) && facts.edges.size==edges.size))
      f.writes.clear()
      f.start(initial,_ => ())
      expectWrites(f,enabled=2,edges=2)
      equal(f,Set("a","b","c"),edges)
      f.writes.clear()
      f.start(initial,_ => ())
      expectWrites(f,enabled=0,edges=0)
      equal(f,Set("a","b","c"),edges)
    }
  }

  test("failure after one or both namespaces rolls back both alongside the installed directory and sessions") {
    val initial=Fixtures.config()
    fixture(initial) { f =>
      f.start(initial,_ => ())
      val (session,_)=AccountFixtures.session(f.auth,"b")
      val edges=f.legacyGroups(Set("a"))
      val before=admission(f)
      val directory=users(f,"a","b","c","d")
      val epoch=f.epoch
      val changed=redeclared(initial)
      for ((namespace,index) <- namespaces.zipWithIndex) {
        f.writes.clear()
        val stopped=RetrievalError("invalid","injected failure after admission writes")
        val reported=Vector.newBuilder[String]
        // One edge and three enabled facts per namespace; fail after that namespace has applied its entire diff.
        val perNamespace=4
        val failure=f.writes.during((ns,_) =>
          if(ns==namespace && f.writes.recorded.count(_._1==ns)==perNamespace) throw stopped) {
          intercept[StorageFailure](f.start(changed,line => { reported+=line; () }))
        }
        assertEquals(f.writes.recorded.map(_._1),namespaces.take(index+1).flatMap(ns => Vector.fill(perNamespace)(ns)))
        assertEquals(failure.origin,stopped)
        assertEquals(reported.result(),Vector.empty[String])
        assertEquals(users(f,"a","b","c","d"),directory)
        assertEquals(f.epoch,epoch)
        assert(f.auth.accountSession(session).nonEmpty)
        assertEquals(admission(f),before)
      }
      f.start(changed,_ => ())
      equal(f,Set("a","d"),edges)
      assert(f.auth.accountSession(session).isEmpty)
    }
  }

  test("a refused declaration publishes neither its projection nor admission facts") {
    val initial=AccountFixtures.switchedOn(Fixtures.config())
    fixture(initial) { f =>
      f.start(initial,_ => ())
      new AccountFixtures.Dispatcher(f.auth).signUp(imperative)
      val epoch=f.epoch
      val directory=users(f,"a","b","c","d",imperative)
      val before=admission(f)
      val changed=redeclared(initial)
      val colliding=changed.copy(users=changed.users :+ changed.users.last.copy(id=imperative,login="collision"))
      f.writes.clear()
      val reported=Vector.newBuilder[String]
      assertEquals(intercept[DomainError](f.start(colliding,line => { reported+=line; () })).detail,PostgresLifecycle.installationRefused)
      assertEquals(reported.result(),Vector.empty[String])
      expectWrites(f,enabled=0,edges=0)
      assertEquals(f.epoch,epoch)
      assertEquals(users(f,"a","b","c","d",imperative),directory)
      assertEquals(admission(f),before)
    }
  }

  test("3,000 accounts and 3,000 edges reconcile across multiple pages") {
    val config=Fixtures.config()
    val all=List.tabulate(largeSize)(i => config.users.head.copy(id=s"legacy-$i",login=s"legacy-$i"))
    val initial=config.copy(users=all)
    fixture(initial) { f =>
      f.start(initial.copy(users=all.map(_.copy(enabled=false))),_ => ())
      val enabled=all.iterator.map(_.id).toSet
      val edges=f.legacyGroups(enabled)
      assertEquals(edges.size,largeSize)
      equal(f,Set.empty,Set.empty)
      f.writes.clear()
      f.countedStart(initial,"cold")
      expectWrites(f,largeSize,largeSize)
      equal(f,enabled,edges)
      f.writes.clear()
      f.countedStart(initial,"warm")
      expectWrites(f,enabled=0,edges=0)
      equal(f,enabled,edges)
    }
  }
}
