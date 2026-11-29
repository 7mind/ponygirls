package ponygirls.auth

import cats.effect.IO

/** A declared user's sign-in with imperative accounts off, as the account plane makes it: a slot of the service's sign-in
  * window for one fixed test client, then the login in the credential gate. A refusal of the window or the gate fails. */
object DeclaredSignIn {
  val Client = "192.0.2.250"
  def apply[S <: AccountSnapshot[S]](service: DeclarativeAccountService[S], login: String, password: String, previous: Option[String]): IO[SignedIn] =
    IO(service.admitLogin(Client)).flatMap {
      case Left(_) => IO.raiseError(new IllegalStateException("the sign-in window refused the test client"))
      case Right(attempt) => service.login(attempt, login, password, previous)
        .flatMap(_.fold(IO.raiseError[SignedIn](new IllegalStateException("the credential gate refused the test sign-in")))(IO.pure))
    }
  /** A slot of the service's sign-in window for the test client. */
  def attempt[S <: AccountSnapshot[S]](service: DeclarativeAccountService[S]): LoginAttempt =
    service.admitLogin(Client).fold(_ => throw new IllegalStateException("the sign-in window refused the test client"), identity)
}
