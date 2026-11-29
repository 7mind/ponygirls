package ponygirls.auth

import cats.effect.{IO, Ref, Resource}
import cats.effect.std.Semaphore
import java.net.{Inet4Address, InetAddress}
import java.time.{Clock, Duration, Instant}
import java.util.concurrent.atomic.AtomicBoolean
import scala.collection.mutable

/** Unauthenticated account endpoints that take a per-address request window (design §4.7). Password sign-in has a window
  * of its own, `AttemptLimiter.login`. */
enum CredentialEndpoint {
  case Signup, Recover, Inspect, Redeem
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
  private val addressSignups = new FixedWindows(SignupsPerAddress, AddressSignupWindow, capacity)
  private val globalSignups = new FixedWindows(SignupsGlobal, GlobalSignupWindow, 1)
  private val proofs = new FixedWindows(ProofFailuresPerActor, ProofWindow, capacity)

  /** One password sign-in attempt of the client in its window: with the window full, the wait until it admits again, and
    * `attempt` does not run; otherwise `attempt` runs with the admission and its slot is given back when, and only when,
    * `attempt` completed and `established` holds for its result. A failure or a cancellation keeps the slot, whenever it
    * happens. */
  def signIn[A](address: String)(attempt: LoginAttempt => IO[A])(established: A => Boolean): IO[Either[Duration, A]] =
    IO.uncancelable { poll =>
      IO(slot(address)).flatMap {
        case Left(wait) => IO.pure(Left(wait))
        case Right(release) => poll(attempt(AttemptLimiter.admitted())).flatMap(result => IO(if (established(result)) release()).as(Right(result)))
      }
    }
  /** A slot of the client's sign-in window and the way to give it back, or the wait. */
  private def slot(address: String): Either[Duration, () => Unit] = synchronized {
    val bucket = ClientBucket.of(address)
    logins.take(bucket, clock.instant()).map(window => () => synchronized(logins.refund(bucket, window)))
  }
  /** Counts one request; the wait until the window admits again when it is refused. */
  def request(address: String, endpoint: CredentialEndpoint): Option[Duration] = synchronized {
    requests.take(endpoint.toString + "\u0000" + ClientBucket.of(address), clock.instant()).left.toOption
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

/** Global bound on PBKDF2 work of unauthenticated account endpoints (design §4.7): `concurrency` running
  * operations and at most `queueLength` waiting; anything beyond is refused, and the caller answers `503`.
  * A waiting operation has no deadline of its own: cancelling it (a request timeout) frees its place at once.
  */
final class CredentialGate private (running: Semaphore[IO], admitted: Ref[IO, Int], capacity: Int) {
  /** `None` when the gate refused the work; failures of the work itself are propagated unchanged. */
  def run[A](work: IO[A]): IO[Option[A]] =
    Resource.make(admitted.modify(count => if (count >= capacity) (count, false) else (count + 1, true)))(entered =>
      if (entered) admitted.update(_ - 1) else IO.unit).use(entered => if (entered) running.permit.use(_ => work.map(Some(_))) else IO.pure(None))
  /** Running plus waiting operations. */
  private[auth] def occupancy: IO[Int] = admitted.get
}
object CredentialGate {
  val Concurrency = 2
  val QueueLength = 16
  def resource: Resource[IO, CredentialGate] = resource(Concurrency, QueueLength)
  private[auth] def resource(concurrency: Int, queueLength: Int): Resource[IO, CredentialGate] = {
    require(concurrency > 0 && queueLength >= 0, "invalid gate bounds")
    Resource.eval(Semaphore[IO](concurrency.toLong).product(Ref.of[IO, Int](0))).map { (running, admitted) =>
      new CredentialGate(running, admitted, concurrency + queueLength)
    }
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
