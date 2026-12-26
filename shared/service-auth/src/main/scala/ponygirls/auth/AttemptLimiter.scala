package ponygirls.auth

import cats.effect.{IO, Ref, Resource}
import cats.effect.std.Semaphore
import cats.syntax.all.*
import distage.ModuleDef
import ponygirls.runtime.{CheckedIO, CheckedModule}
import java.net.{Inet4Address, InetAddress}
import java.time.{Clock, Duration, Instant}
import java.util.concurrent.atomic.AtomicBoolean
import scala.collection.mutable
import scala.concurrent.duration.*

/** Unauthenticated account endpoints that take a per-address request window (design §4.7). Password sign-in has a window
  * of its own, `AttemptLimiter.login`. The two endpoints of provider sign-in, `SsoStart` and `SsoCallback`, have a wider
  * window than the others (`AttemptLimiter.SignInRequestsPerAddress`): the people of an office behind one address sign in
  * within the same minutes, and a request there derives nothing. */
enum CredentialEndpoint {
  case Signup, Recover, Inspect, Redeem, SsoStart, SsoCallback
}

/** An admitted password sign-in attempt (`AttemptLimiter.LoginAttempt`). */
type LoginAttempt = AttemptLimiter.LoginAttempt

/** Counted slots taken before an attempt whose outcome is not known yet; the caller returns them with
  * `AttemptLimiter.refund` unless the attempt is one that the window counts.
  */
final class AttemptReservation private[auth] (private[auth] val release: () => Unit)

/** In-memory fixed windows of design §4.7: password sign-in attempts per client (`loginAttempts` a minute), requests
  * per client and credential endpoint, successful signups per client and globally, and failed admin proofs per
  * declarative actor. A client is its `ClientBucket`. Sign-ins, signups and proofs are counted when they start, so
  * concurrent attempts cannot all pass a check made before any of them finished; the slot of an attempt that turns out
  * not to count is refunded. Every map is bounded: expired windows are dropped when a map is full, and a new key that
  * still does not fit is refused, never admitted. Plain synchronized state, usable from blocking and IO code; the clock
  * is injected.
  */
final class AttemptLimiter(capacity: Int, loginAttempts: Int, clock: Clock) {
  import AttemptLimiter.*
  require(capacity > 0, "limiter capacity must be positive")
  require(loginAttempts > 0, "sign-in attempts per window must be positive")

  private val logins = new FixedWindows(loginAttempts, RequestWindow, capacity)
  private val requests = new FixedWindows(RequestsPerAddress, RequestWindow, capacity)
  private val signInRequests = new FixedWindows(SignInRequestsPerAddress, RequestWindow, capacity)
  private val addressSignups = new FixedWindows(SignupsPerAddress, AddressSignupWindow, capacity)
  private val globalSignups = new FixedWindows(SignupsGlobal, GlobalSignupWindow, 1)
  private val proofs = new FixedWindows(ProofFailuresPerActor, ProofWindow, capacity)

  private val window = CheckedModule.wire[SignInWindow[CheckedIO]](new ModuleDef {
    include(SignInWindow.logic[CheckedIO])
    make[String => Either[Duration, () => Unit]].fromValue(slot)
    make[SignInSlots[CheckedIO]].from[Slots]
  })

  /** One password sign-in attempt of the client in its window: with the window full, the wait until it admits again, and
    * `attempt` does not run; otherwise `attempt` runs with the admission and its slot is given back when, and only when,
    * `attempt` completed and `established` holds for its result. A failure or a cancellation keeps the slot, whenever it
    * happens. */
  def signIn[A](address: String)(attempt: LoginAttempt => IO[A])(established: A => Boolean): IO[Either[Duration, A]] =
    window.run[Nothing, A](address)(run => IO.uncancelable(poll => run(token => poll(attempt(token)).map(Right(_)))))(established)
  /** A slot of the client's sign-in window and the way to give it back, or the wait. */
  private def slot(address: String): Either[Duration, () => Unit] = synchronized {
    val bucket = ClientBucket.of(address)
    logins.take(bucket, clock.instant()).map(window => () => synchronized(logins.refund(bucket, window)))
  }
  /** Counts one request; the wait until the window admits again when it is refused. */
  def request(address: String, endpoint: CredentialEndpoint): Option[Duration] = synchronized {
    val windows = endpoint match {
      case CredentialEndpoint.SsoStart | CredentialEndpoint.SsoCallback => signInRequests
      case CredentialEndpoint.Signup | CredentialEndpoint.Recover | CredentialEndpoint.Inspect | CredentialEndpoint.Redeem => requests
    }
    windows.take(endpoint.toString + "\u0000" + ClientBucket.of(address), clock.instant()).left.toOption
  }
  /** Takes a slot of both successful-signup windows, or neither; kept by a signup that succeeded. */
  def reserveSignup(address: String): Either[Duration, AttemptReservation] = synchronized {
    val bucket = ClientBucket.of(address)
    val now = clock.instant()
    addressSignups.take(bucket, now).flatMap { addressWindow =>
      globalSignups.take(GlobalKey, now) match {
        case Left(wait) => addressSignups.refund(bucket, addressWindow); Left(wait)
        case Right(globalWindow) => Right(new AttemptReservation(() => {
          addressSignups.refund(bucket, addressWindow)
          globalSignups.refund(GlobalKey, globalWindow)
        }))
      }
    }
  }
  /** Takes a slot of the actor's admin-proof window; kept by a proof that failed. */
  def reserveProof(actor: String): Either[Duration, AttemptReservation] = synchronized {
    proofs.take(actor, clock.instant()).map(window => new AttemptReservation(() => proofs.refund(actor, window)))
  }
  def refund(reservation: AttemptReservation): Unit = synchronized(reservation.release())
}
object AttemptLimiter {
  /** Production bound of every per-key map. */
  val Capacity = 16384
  val RequestsPerAddress = 10
  /** Requests a minute for a client at each of the two endpoints of provider sign-in. */
  val SignInRequestsPerAddress = 30
  val RequestWindow: Duration = Duration.ofMinutes(1)
  val SignupsPerAddress = 5
  val AddressSignupWindow: Duration = Duration.ofDays(1)
  val SignupsGlobal = 20
  val GlobalSignupWindow: Duration = Duration.ofHours(1)
  val ProofFailuresPerActor = 5
  val ProofWindow: Duration = Duration.ofMinutes(15)
  private val GlobalKey = "global"

  /** An admitted password sign-in attempt: its slot of the per-client sign-in window, while `AttemptLimiter.signIn` runs it.
    * Only the limiter makes one, and every service-level sign-in entry takes one and uses it once, so no sign-in through
    * them runs outside the window and none verifies twice with one admission; the account core's `login` and the store's
    * `loginReplacing` beneath them take none. It cannot give its slot back: the window does, when the attempt it brackets
    * established a session. */
  final class LoginAttempt private[AttemptLimiter] () {
    private val used = new AtomicBoolean(false)
    /** The verification this admission was made for starts; a second use is a violated invariant. Public, so that a
      * service's own verifying function can consume it; it can only make a later verification fail. */
    def use(): Unit = if (!used.compareAndSet(false, true)) throw new IllegalStateException("a sign-in admission was used twice")
  }
  private def admitted(): LoginAttempt = new LoginAttempt()

  private final class Slots(slot: String => Either[Duration, () => Unit]) extends SignInSlots[CheckedIO] {
    def take(address: String): CheckedIO[Duration, SignInSlot[CheckedIO]] = IO {
      slot(address).map(release => SignInSlot[CheckedIO](admitted(), IO(release()).map(Right(_))))
    }
  }

  private final case class Window(start: Instant, count: Int)

  /** Not thread-safe; the owner synchronizes. */
  private final class FixedWindows(limit: Int, length: Duration, capacity: Int) {
    private val entries = mutable.HashMap.empty[String, Window]
    private def current(key: String, now: Instant): Option[Window] = entries.get(key).filter(window => now.isBefore(window.start.plus(length)))
    private def remaining(window: Window, now: Instant): Duration = Duration.between(now, window.start.plus(length))
    /** Right(start of the counted window), or Left(wait). */
    def take(key: String, now: Instant): Either[Duration, Instant] = current(key, now) match {
      case Some(window) if window.count >= limit => Left(remaining(window, now))
      case Some(window) =>
        entries.update(key, window.copy(count = window.count + 1))
        Right(window.start)
      case None =>
        entries.remove(key)
        if (entries.size >= capacity) entries.filterInPlace((_, window) => now.isBefore(window.start.plus(length)))
        if (entries.size >= capacity) Left(length)
        else {
          entries.update(key, Window(now, 1))
          Right(now)
        }
    }
    def refund(key: String, start: Instant): Unit =
      entries.get(key).filter(window => window.start == start && window.count > 0).foreach(window => entries.update(key, window.copy(count = window.count - 1)))
  }
}

/** The two global bounds on PBKDF2 work (design §4.7; owner decision Q280) and the bound on the operations of provider
  * sign-in that ask a provider. Each has places of its own and takes none of another's: a flood of sign-ins leaves the
  * derivations of signed-in callers their places, and the reverse, and neither waits for a provider.
  *
  *  - [[run]] bounds the account operations of callers without a session (password sign-in in both modes, sign-up,
  *    redemption, recovery): `Concurrency` running operations and at most `QueueLength` waiting. Its bracket is the
  *    whole operation, the units of work and the derivations between them.
  *  - [[signedIn]] bounds the password derivations that callers with a session cause (the proof of the current
  *    password, the hash of a new one): `SignedInConcurrency` derivations at once and at most `SignedInQueueLength`
  *    waiting. Its bracket is one derivation and nothing else: no unit of work of the account storage is open, or
  *    waited for, while a place is held or waited for, so a store that is slow holds no place. Within it each
  *    account has a share (owner decision Q299): one derivation at a time and `SignedInWaitingPerAccount` waiting,
  *    so one account's derivations run one after another and one account holds at most one place and one waiter
  *    of the bound, whatever it sends.
  *
  *  - [[provider]] bounds the operations that ask an identity provider (the address a sign-in starts at, the exchange of
  *    a code with every check of the answer): `ProviderConcurrency` at once and at most `ProviderQueueLength` waiting.
  *    Its bracket is that operation alone: no unit of work of the account storage is open, or waited for, while a place
  *    is held or waited for. An operation is cancelled when it has not ended `ProviderDeadline` after it got its place.
  *
  * Anything beyond a bound is refused, and the caller answers `503` (a callback of provider sign-in: the outcome
  * `unavailable`). A waiting operation has no deadline of its own: cancelling it (a request timeout) frees its place at
  * once. The waiting are served in the order they began to wait.
  */
final class CredentialGate private (signIns: CredentialGate.Bound, signedInCallers: CredentialGate.Bound, shares: CredentialGate.Shares,
    providers: CredentialGate.Bound, providerDeadline: FiniteDuration) {
  /** One operation that asks an identity provider. `None` when the bound refused it, and it was not begun, and when it
    * had not ended `providerDeadline` after it got its place, and was cancelled. A failure of the operation is
    * propagated unchanged. */
  def provider[A](operation: IO[A]): IO[Option[A]] = providers.admitted.use(entered =>
    if (entered) providers.permitted(operation.map(Option(_)).timeoutTo(providerDeadline, IO.pure(None))) else IO.pure(None))
  /** Running plus waiting operations that ask a provider. */
  private[auth] def providerOccupancy: IO[Int] = providers.occupancy
  /** `None` when the gate refused the work; failures of the work itself are propagated unchanged. */
  def run[A](work: IO[A]): IO[Option[A]] = signIns.run(work)
  /** One password derivation that the signed-in caller `account` causes; `derivation` is the derivation alone.
    * `account` is the id of the caller's account as the library has it, a declared user's or an imperative one's: the
    * account that derives, whatever account the operation is about. `None` when the account's share or the bound
    * refused it, and it was not made. A failure of the derivation is propagated unchanged.
    *
    * In this order: the account's share is entered, or the request is refused at once and has taken no place of the
    * bound; then it is counted among the bound's running and waiting, or refused; then it waits for its account's
    * turn, without a place of the bound's `SignedInConcurrency`, which it asks for only when the account's other
    * derivation has ended; then it waits for such a place, in the order it came to ask. So an account has at most one
    * place and, counted among the waiting, one request more. Each of the four is given back when the derivation
    * returned, failed or, cancelled, came to its end, and a request that leaves while it waits gives back what it
    * had; an account without a request has no entry. */
  def signedIn[A](account: String)(derivation: IO[A]): IO[Option[A]] = shares.entered(account).use {
    case None => IO.pure(None)
    case Some(turn) => signedInCallers.admitted.use(entered => if (entered) turn.use(_ => signedInCallers.permitted(derivation)).map(Some(_)) else IO.pure(None))
  }
  /** Running plus waiting operations. */
  private[auth] def occupancy: IO[Int] = signIns.occupancy
  /** Running plus waiting derivations of signed-in callers. */
  private[auth] def signedInOccupancy: IO[Int] = signedInCallers.occupancy
  /** The derivations of signed-in callers that wait in the queue for a place. */
  private[auth] def signedInWaiting: IO[Int] = signedInCallers.waiting
  /** The accounts that have a derivation running or waiting: the entries of the shares. */
  private[auth] def signedInAccounts: IO[Int] = shares.accounts
  /** The requests of `account` in the gate of signed-in callers, and those of them that wait for the account's turn. */
  private[auth] def signedInShare(account: String): IO[(Int, Int)] = shares.of(account)
}
object CredentialGate {
  val Concurrency = 2
  val QueueLength = 16
  /** The derivations of signed-in callers that run at once and that wait: the sign-in gate's numbers, for a unit that
    * is the same, one derivation of about 140 ms on one core. With nothing but derivations inside the bracket, the last
    * of a full queue waits for eight derivations before its own. */
  val SignedInConcurrency = 2
  val SignedInQueueLength = 16
  /** The derivations of one account that wait, in the gate of signed-in callers, for the one the account has running. */
  val SignedInWaitingPerAccount = 1
  /** The operations of provider sign-in that ask a provider at once, and that wait. */
  val ProviderConcurrency = 4
  val ProviderQueueLength = 16
  /** How long such an operation may take once it has its place: one sign-in makes at most a handful of calls, each
    * bounded by the transport. */
  val ProviderDeadline: FiniteDuration = 20.seconds
  /** One bound: `running` has the places, `admitted` counts the running and the waiting, at most `capacity`. */
  private final class Bound(running: Semaphore[IO], counted: Ref[IO, Int], capacity: Int) {
    /** Counted among the running and the waiting until released; false when the bound is full, and then not counted. */
    val admitted: Resource[IO, Boolean] = Resource.make(counted.modify(count => if (count >= capacity) (count, false) else (count + 1, true)))(entered =>
      if (entered) counted.update(_ - 1) else IO.unit)
    /** `work` in a place, waited for in the order of asking. */
    def permitted[A](work: IO[A]): IO[A] = running.permit.use(_ => work)
    def run[A](work: IO[A]): IO[Option[A]] = admitted.use(entered => if (entered) permitted(work).map(Some(_)) else IO.pure(None))
    def occupancy: IO[Int] = counted.get
    /** The semaphore's count is negative by the places waited for. */
    def waiting: IO[Int] = running.count.map(count => math.max(0L, -count).toInt)
  }
  /** The requests an account has in the gate of signed-in callers, and its turn, which one of them has at a time. */
  private final case class Share(requests: Int, turn: Semaphore[IO])
  /** The shares of the accounts in the gate of signed-in callers. An account has an entry exactly while it has a
    * request in the gate, so the state is bounded by the requests in flight, not by the accounts ever seen. */
  private final class Shares(state: Ref[IO, Map[String, Share]]) {
    /** One request of `account` entered into its share until released, with the account's turn for it to take; `None`
      * when the account has a derivation and `SignedInWaitingPerAccount` waiting already, and then nothing was entered. */
    def entered(account: String): Resource[IO, Option[Resource[IO, Unit]]] = Resource.make(Semaphore[IO](1L).flatMap(fresh => state.modify { shares =>
      shares.get(account) match {
        case None => (shares.updated(account, Share(1, fresh)), Some(fresh))
        case Some(share) if share.requests <= SignedInWaitingPerAccount => (shares.updated(account, share.copy(requests = share.requests + 1)), Some(share.turn))
        case Some(_) => (shares, None)
      }
    }))(taken => if (taken.isEmpty) IO.unit else state.update(shares => shares.get(account).fold(shares)(share =>
      if (share.requests <= 1) shares - account else shares.updated(account, share.copy(requests = share.requests - 1))))).map(_.map(_.permit))
    def accounts: IO[Int] = state.get.map(_.size)
    def of(account: String): IO[(Int, Int)] = state.get.flatMap(_.get(account).fold(IO.pure((0, 0)))(share =>
      share.turn.count.map(count => (share.requests, math.max(0L, -count).toInt))))
  }
  private def bound(concurrency: Int, queueLength: Int): IO[Bound] =
    Semaphore[IO](concurrency.toLong).product(Ref.of[IO, Int](0)).map((running, admitted) => new Bound(running, admitted, concurrency + queueLength))
  def resource: Resource[IO, CredentialGate] = resource(Concurrency, QueueLength)
  /** With these bounds for callers without a session, for tests of a saturated gate. */
  private[auth] def resource(concurrency: Int, queueLength: Int): Resource[IO, CredentialGate] =
    resource(concurrency, queueLength, SignedInConcurrency, SignedInQueueLength)
  /** With both bounds given. */
  private[auth] def resource(concurrency: Int, queueLength: Int, signedInConcurrency: Int, signedInQueueLength: Int): Resource[IO, CredentialGate] =
    resource(concurrency, queueLength, signedInConcurrency, signedInQueueLength, ProviderConcurrency, ProviderQueueLength, ProviderDeadline)
  /** With the bound of provider operations and their deadline given too. */
  private[auth] def resource(concurrency: Int, queueLength: Int, signedInConcurrency: Int, signedInQueueLength: Int,
      providerConcurrency: Int, providerQueueLength: Int, providerDeadline: FiniteDuration): Resource[IO, CredentialGate] = {
    require(concurrency > 0 && queueLength >= 0 && signedInConcurrency > 0 && signedInQueueLength >= 0 && providerConcurrency > 0 &&
      providerQueueLength >= 0, "invalid gate bounds")
    Resource.eval((bound(concurrency, queueLength), bound(signedInConcurrency, signedInQueueLength), Ref.of[IO, Map[String, Share]](Map.empty),
      bound(providerConcurrency, providerQueueLength)).tupled)
      .map((signIns, signedIn, shares, providers) => new CredentialGate(signIns, signedIn, new Shares(shares), providers, providerDeadline))
  }
}

/** The client a per-address window counts (fix 1): an IPv4 address, an IPv4-mapped IPv6 address included, is its own
  * bucket; an IPv6 address counts by its /64, the usual smallest assignment to one site; every address that is not an IP
  * literal (a peer the service could not establish) is one bucket of its own. Audit events keep the full address. */
object ClientBucket {
  private val Ipv6NetworkBytes = 8
  private val Ipv6AddressBytes = 16
  private val Ipv6Network = "/64"
  private val Unestablished = "unestablished"
  def of(address: String): String = ClientAddress.literal(address) match {
    case Some(v4: Inet4Address) => v4.getHostAddress
    case Some(v6) => InetAddress.getByAddress(v6.getAddress.take(Ipv6NetworkBytes).padTo(Ipv6AddressBytes, 0.toByte)).getHostAddress + Ipv6Network
    case None => Unestablished
  }
}

/** The address that the per-address windows are keyed by (design §4.7), through `ClientBucket`. */
object ClientAddress {
  private val ForwardedSeparator = ','

  /** The right-most `X-Forwarded-For` element when the socket peer is a trusted proxy and that element is an
    * IP literal; otherwise the socket peer. `xForwardedFor` holds every header value in arrival order. An absent
    * or unusable header behind a proxy puts all its clients into the proxy's bucket: stricter, never weaker.
    * `trusted` receives `socketPeer` as given; the result is the canonical text of the chosen literal.
    */
  def resolve(socketPeer: String, xForwardedFor: Vector[String], trusted: String => Boolean): String = {
    val peer = text(socketPeer).getOrElse(socketPeer)
    val forwarded = xForwardedFor.lastOption.map(_.split(ForwardedSeparator.toString, -1).last.trim)
    if (!trusted(socketPeer)) peer else forwarded.flatMap(text).getOrElse(peer)
  }
  private def text(value: String): Option[String] = literal(value).map(_.getHostAddress)
  /** An IPv4 or IPv6 literal (an IPv4-mapped one as IPv4); never a name lookup. */
  private[auth] def literal(value: String): Option[InetAddress] =
    try Some(InetAddress.ofLiteral(value)) catch { case _: IllegalArgumentException => None }
}
