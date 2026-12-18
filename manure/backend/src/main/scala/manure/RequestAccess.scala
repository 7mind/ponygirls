package manure

import izumi.functional.bio.{Error2,F}

/** A credential selected by the transport, before a lookup. Neither it nor a captured caller renders the secret. */
private[manure] final class RequestSecret(val value: String,val cookie: Boolean)
private[manure] final class RequestCaller(val secret: RequestSecret,val identity: Identity)

/** Header extraction may refuse a duplicate. Read only the fields needed at the current admission step. */
private[manure] trait RequestHead[F[+_,+_]]:
  def origin: ApiOrigin
  def offered: F[DomainError,Option[String]]
  def credential: F[DomainError,Option[RequestSecret]]
  def client: String
  final def checkOrigin(expected: String,optional: Boolean)(using Error2[F]): F[DomainError,Unit] =
    offered.flatMap(value => F.unless(if optional then value.forall(_ == expected) else value.contains(expected))(F.fail(DomainError("forbidden"))))

/** One bounded set of fixed windows per serving process, shared across the account, command and content routes. */
private[manure] trait RequestWindows[F[+_,+_]]:
  def take(key: String,limit: Int): F[DomainError,Unit]

private[manure] trait RequestAccess[F[+_,+_]]:
  def caller(r: RequestHead[F],dashboard: Boolean): F[AccountProblem,Option[RequestCaller]]
  def browser(r: RequestHead[F]): F[AccountProblem,RequestCaller]
  def recheck(caller: RequestCaller): F[AccountProblem,Unit]
  def mutation(r: RequestHead[F],caller: RequestCaller): F[DomainError,Unit]
  def navigation(caller: RequestCaller): F[DomainError,Unit]
  def models[A](r: RequestHead[F])(read: => F[Nothing,A]): F[AccountProblem,(A,RequestSecret)]

private[manure] object RequestAccess:
  final class Impl[F[+_,+_]: Error2](accounts: AccountService[F],config: Config,windows: RequestWindows[F],
    human: Identity => Either[DomainError,Unit]) extends RequestAccess[F]:
    private def resolve(secret: RequestSecret): F[AccountProblem,Identity] =
      val current = if secret.cookie then accounts.browser(secret.value) else accounts.bearer(secret.value)
      current.fromOption(DomainError("unauthorized"))

    def caller(r: RequestHead[F],dashboard: Boolean): F[AccountProblem,Option[RequestCaller]] = r.credential.flatMap {
      case None => F.pure(None)
      case Some(secret) if dashboard && secret.cookie => F.pure(None)
      case Some(secret) => resolve(secret).flatMap { identity =>
        F.when(dashboard)(F.fromEither(human(identity))).as(Some(new RequestCaller(secret,identity)))
      }
    }
    def browser(r: RequestHead[F]): F[AccountProblem,RequestCaller] = caller(r,false).flatMap {
      case Some(c) if c.secret.cookie => F.pure(c)
      case _ => F.fail(DomainError("unauthorized"))
    }
    def recheck(caller: RequestCaller): F[AccountProblem,Unit] = resolve(caller.secret).flatMap { current =>
      F.unless(current == caller.identity)(F.fail(DomainError("unauthorized")))
    }
    def mutation(r: RequestHead[F],caller: RequestCaller): F[DomainError,Unit] =
      r.checkOrigin(r.origin.value,optional = !caller.secret.cookie) *> windows.take("mutation:" + caller.identity.userId,config.rateLimitPerMinute)
    def navigation(caller: RequestCaller): F[DomainError,Unit] =
      F.fromEither(human(caller.identity)) *> windows.take("navigation:" + caller.identity.userId,config.rateLimitPerMinute)

    /** The plane returns refusals as answers. Even a failed reading must not be delivered to a revoked session. */
    def models[A](r: RequestHead[F])(read: => F[Nothing,A]): F[AccountProblem,(A,RequestSecret)] = for
      _ <- r.checkOrigin(r.origin.value,optional = true)
      c <- browser(r)
      answer <- read
      _ <- recheck(c)
    yield (answer,c.secret)
