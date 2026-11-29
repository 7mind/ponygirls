package ponygirls.auth

import cats.effect.IO

/** A declared user's sign-in with imperative accounts off, as the account plane makes it: a slot of the service's sign-in
  * window for one fixed test client, then the login in the credential gate. A refusal of the window or the gate fails. */
object DeclaredSignIn {
  val Client = "192.0.2.250"
  def apply[S <: AccountSnapshot[S]](service: DeclarativeAccountService[S], login: String, password: String, previous: Option[String]): IO[SignedIn] =
    within(service)(service.login(_, login, password, previous))(_.nonEmpty)
      .flatMap(_.fold(IO.raiseError[SignedIn](new IllegalStateException("the credential gate refused the test sign-in")))(IO.pure))
  /** `signIn` in the service's sign-in window for the test client, settled by `established`; a full window fails. */
  def within[S <: AccountSnapshot[S], A](service: DeclarativeAccountService[S])(signIn: LoginAttempt => IO[A])(established: A => Boolean): IO[A] =
    service.admitting(Client)(signIn)(established)
      .flatMap(_.fold(_ => IO.raiseError(new IllegalStateException("the sign-in window refused the test client")), IO.pure))
}
