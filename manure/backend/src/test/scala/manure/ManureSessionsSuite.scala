package manure

import java.lang.reflect.Modifier
import java.time.Duration
import ponygirls.auth.{AccountCredential,AccountOrigin,AccountSession,AccountSessions,AccountUser}

/** [[ManureSessions]] in front of sessions that record what they are asked. A member that it left out would be
  * answered by the port's own body, and the library's sessions of the unit would not hear of it. */
final class ManureSessionsSuite extends munit.FunSuite:
  private val user = AccountUser("alice-2","human","alice-2",Some("alice-2"),None,true,AccountOrigin.Imperative)
  private val credential = AccountCredential("alice-2","human","a session","a digest",true)
  private val session = AccountSession(credential,"a secret")

  test("Manure's sessions pass every call of the sessions' port on to the library's, the calls that the port has a body for too, except holds: they answer that the store holds something of every owner, and do not ask") {
    val asked = Vector.newBuilder[String]
    def noted[A](member: String,answer: A): A = { asked += member; answer }
    val library = new AccountSessions:
      def lockOwners(declarative: Vector[String],imperative: Vector[String]): Unit = noted("lockOwners",())
      def sessionOwner(secret: String): Option[String] = noted("sessionOwner",None)
      def live(session: AccountCredential): Boolean = noted("live",false)
      def establish(user: AccountUser,replaced: Option[String]): AccountSession = noted("establish",session)
      override def establishEnding(user: AccountUser,replaced: Option[String],lifetime: Duration): AccountSession = noted("establishEnding",session)
      def revokeSessions(userId: String,keep: Option[AccountCredential]): Unit = noted("revokeSessions",())
      def revokeTokens(userId: String): Unit = noted("revokeTokens",())
      def activated(user: AccountUser): Unit = noted("activated",())
      def updated(user: AccountUser): Unit = noted("updated",())
      override def adminChanged(userId: String): Unit = noted("adminChanged",())
      override def holds(userId: String): Boolean = noted("holds",false)
    val sessions = new ManureSessions(library)
    sessions.lockOwners(Vector.empty,Vector(user.id))
    val answers = (sessions.sessionOwner(session.secret),sessions.live(credential),sessions.establish(user,None),sessions.establishEnding(user,None,Duration.ofDays(7)))
    sessions.revokeSessions(user.id,None)
    sessions.revokeTokens(user.id)
    sessions.activated(user)
    sessions.updated(user)
    sessions.adminChanged(user.id)
    val passed = asked.result()
    assertEquals(answers,(None,false,session,session))
    assertEquals(passed,Vector("lockOwners","sessionOwner","live","establish","establishEnding","revokeSessions","revokeTokens","activated","updated","adminChanged"))
    assertEquals((sessions.holds(user.id),asked.result()),(true,passed),"what the store holds of an owner, and the calls the library's sessions were given")
    // The port's members, which the calls above are, and `holds`: one more is one that Manure's sessions do not state.
    val port = classOf[AccountSessions].getMethods.toVector.filterNot(member => Modifier.isStatic(member.getModifiers) || member.isSynthetic).map(_.getName).toSet
    assertEquals(port,passed.toSet + "holds")
  }
