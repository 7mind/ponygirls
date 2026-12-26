package ponygirls.auth

import cats.effect.IO
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import ponygirls.auth.sso.MemoryProviderTransport
import scala.concurrent.Future
import scala.jdk.CollectionConverters.*

/** The guard of owner decision Q266 (no password is verified or hashed while a unit of work of the account storage is
  * open) for the suites of a service, on whatever store and behind whatever wrapper a suite runs: the units of work a
  * fixture counts here, and the password derivations observed against them.
  *
  * '''Units.''' A fixture passes the account storage its service uses through [[counted]], outermost, so that a unit is
  * counted whatever wrappers and store lie beneath; a service whose account work runs in a unit of its own (a metadata
  * transaction, a connection) wraps that unit's work in [[unit]]. A unit is open from the first call of its work to its
  * return or throw, on whatever thread the store runs it.
  *
  * '''Derivations.''' PBKDF2 itself is observed ([[Pbkdf2Probe]]), where the account module computes it
  * (`Password.hash`, `Password.verify`: a computation without them on its stack is none of the accounts', for example
  * the SCRAM exchange of a database connection that opens meanwhile). A hasher that is not PBKDF2 (a suite's test
  * hasher) reports its calls when the fixture passes it through [[hasher]].
  *
  * '''Provider calls.''' By the same reasoning no call to an identity provider is made while a unit is open (sso design
  * R15, R92). The in-memory transport of a mock world reports each request on the thread that makes it, once a fixture
  * has passed the transport through [[providerCalls]]; [[callsOutside]] and the guard of a suite ask of them what
  * [[outside]] and the guard ask of derivations.
  *
  * Two questions are asked of them. [[outside]]: an operation that runs alone made exactly so many derivations, each
  * while no counted unit was open anywhere in the JVM: what the account plane's contract asserts of every operation
  * that derives (`AccountPlaneContract`). [[DerivationsOutsideUnits]]: no case of a suite, whatever runs beside it,
  * made a derivation on a thread that was running the work of a unit. */
object UnitsOpen {
  private val open = new AtomicInteger
  private val depth = new ThreadLocal[Int] { override def initialValue(): Int = 0 }
  /** The observers of derivations: each is told, on the deriving thread, before the derivation is made. */
  private val observers = new java.util.concurrent.CopyOnWriteArrayList[() => Unit]
  private def derived(): Unit = observers.forEach(_.apply())

  /** The counted units of work whose work is running now, on any thread. */
  def now: Int = open.get
  /** Whether the calling thread is running the work of a counted unit. */
  def here: Boolean = depth.get > 0
  /** `work` as the work of one unit. */
  def unit[V, A](work: V => A): V => A = view => {
    open.incrementAndGet()
    depth.set(depth.get + 1)
    try work(view) finally {
      depth.set(depth.get - 1)
      open.decrementAndGet()
      ()
    }
  }
  private final class Counted(val underlying: AccountStorage) extends AccountStorage {
    def transaction[A](work: AccountStore => A): IO[A] = underlying.transaction(unit(work))
    def read[A](work: AccountReads => A): IO[A] = underlying.read(unit(work))
    def afterCommit(failure: Throwable): Boolean = underlying.afterCommit(failure)
  }
  /** `storage` with every unit of work counted; one that is counted already is returned as it is. */
  def counted(storage: AccountStorage): AccountStorage = storage match {
    case counted: Counted => counted
    case plain => new Counted(plain)
  }
  /** Whether the calling thread is inside a hash or a check of a hasher passed through [[hasher]]: that call was
    * reported, and a PBKDF2 computation it makes itself is the same derivation. */
  private val reported = new ThreadLocal[Boolean] { override def initialValue(): Boolean = false }
  /** `underlying`, each of whose hashes and checks is reported as a derivation before it is made: for a hasher that is
    * not PBKDF2, or not always (a suite's hasher that keeps PBKDF2 for one stored hash): a call is one derivation,
    * whatever it computes. PBKDF2 is observed where it is computed, so `PasswordHasher.Pbkdf2` is returned as it is.
    * A fixture whose runtime has such a hasher passes it through here; without that, the guard sees none of the
    * derivations the hasher makes. */
  def hasher(underlying: PasswordHasher): PasswordHasher = if (underlying eq PasswordHasher.Pbkdf2) underlying else new PasswordHasher {
    private def once[A](derive: => A): A = {
      derived()
      val nested = reported.get
      reported.set(true)
      try derive finally reported.set(nested)
    }
    def hash(chars: Array[Char]): String = once(underlying.hash(chars))
    def verify(chars: Array[Char], encoded: String): Boolean = once(underlying.verify(chars, encoded))
  }

  private val Module = Password.getClass.getName
  private def ofTheAccounts: Boolean = StackWalker.getInstance().walk(_.anyMatch(frame => frame.getClassName == Module))
  /** Whether the probe of PBKDF2 is registered by a watch that is running. */
  private val probing = new java.util.concurrent.atomic.AtomicBoolean(false)
  /** `body` with every password derivation of the JVM reported to `seen`, on the deriving thread, before it is made:
    * the PBKDF2 computations of the account module and the calls of the hashers passed through [[hasher]]. A watch
    * inside a watch (an assertion of [[outside]] in a case of a suite that is watched as a whole) shares the outer
    * one's probe; watches that do not enclose each other run one at a time (`Pbkdf2Probe`). */
  def observing[A](seen: () => Unit)(body: => A): A = {
    observers.add(seen)
    try {
      if (probing.get) body
      else Pbkdf2Probe.watching(() => if (!reported.get && ofTheAccounts) derived()) {
        probing.set(true)
        try body finally probing.set(false)
      }
    } finally { observers.remove(seen); () }
  }
  /** `operation`, and the counted units of work that were open at each password derivation made while it ran, in the
    * order of the derivations. */
  def watching[A](operation: => A): (A, Vector[Int]) = {
    val seen = new ConcurrentLinkedQueue[Int]
    val result = observing(() => { seen.add(open.get); () })(operation)
    (result, seen.asScala.toVector)
  }
  /** `operation`, which runs alone, makes exactly `derivations` password derivations, each while no counted unit of
    * work is open; otherwise an `AssertionError` that says what was open at each. */
  def outside[A](what: String, derivations: Int)(operation: => A): A = {
    val (result, seen) = watching(operation)
    if (seen != Vector.fill(derivations)(0))
      throw new AssertionError(s"$what: the units of work open at each of its password derivations were ${seen.mkString("[", ", ", "]")}, expected $derivations derivations with none open")
    result
  }
  /** [[outside]] for an effect, which runs to its end on a thread of the blocking pool. */
  def outsideIO[A](what: String, derivations: Int)(operation: IO[A])(using runtime: cats.effect.unsafe.IORuntime): IO[A] =
    IO.blocking(outside(what, derivations)(operation.unsafeRunSync()))

  /** The observers of provider calls: each is told, on the calling thread, before the request is answered. */
  private val callObservers = new java.util.concurrent.CopyOnWriteArrayList[() => Unit]
  /** `transport`, whose every request from now on is reported as a provider call, on the thread that makes it. */
  def providerCalls[F[+_, +_]](transport: MemoryProviderTransport[F]): MemoryProviderTransport[F] = {
    transport.observe(_ => callObservers.forEach(_.apply()))
    transport
  }
  private def observingCalls[A](seen: () => Unit)(body: => A): A = {
    callObservers.add(seen)
    try body finally { callObservers.remove(seen); () }
  }
  /** `operation`, which runs alone, makes exactly `calls` provider calls through the transports passed through
    * [[providerCalls]], each while no counted unit of work is open; otherwise an `AssertionError` that says what was
    * open at each. */
  def callsOutside[A](what: String, calls: Int)(operation: => A): A = {
    val seen = new ConcurrentLinkedQueue[Int]
    val result = observingCalls(() => { seen.add(open.get); () })(operation)
    if (seen.asScala.toVector != Vector.fill(calls)(0))
      throw new AssertionError(s"$what: the units of work open at each of its provider calls were ${seen.asScala.mkString("[", ", ", "]")}, expected $calls calls with none open")
    result
  }

  /** The frames between a derivation or a provider call and the store: who made it, and in whose unit. */
  private def place(): String = Thread.currentThread.getStackTrace.toVector.drop(1)
    .filterNot(frame => frame.getClassName.startsWith("java.") || frame.getClassName.startsWith("javax.")).take(12).mkString("\n    at ", "\n    at ", "")
  /** Both suite runners keep the observers installed until the whole operation has finished. */
  def guarded[A](operation: => A): A = {
    val inside = new ConcurrentLinkedQueue[String]
    val called = new ConcurrentLinkedQueue[String]
    val result = observingCalls(() => if (UnitsOpen.here) { called.add(place()); () })(UnitsOpen.observing { () =>
      if (UnitsOpen.here) inside.add(place())
      ()
    }(scala.util.Try(operation)))
    if (!inside.isEmpty)
      throw new AssertionError(s"${inside.size} password derivation(s) inside the work of a unit of work of the account storage (owner decision Q266), the first:${inside.peek}")
    if (!called.isEmpty)
      throw new AssertionError(s"${called.size} call(s) to an identity provider inside the work of a unit of work of the account storage, the first:${called.peek}")
    result.get
  }

  /** The writes of imperative user rows an in-memory account storage has made so far, for a leg of the account plane's
    * contract that a service runs on its own composition of that storage (`AccountPlaneContract.withStorage`). */
  def imperativeUserWrites(storage: MemoryAccountStorage): Long = storage.imperativeUserWrites
}

/** Every case of the suite runs under the guard of [[UnitsOpen]]: a case in which a password derivation, or a call to an
  * identity provider through a transport passed through [[UnitsOpen.providerCalls]], is made on a
  * thread that is running the work of a counted unit of work fails, whatever it asserts itself, with the place of the
  * derivation. A case's body is watched to its end (a body that answers later is awaited here), so the suites that mix
  * this in run one at a time in their JVM, as the service modules run them. A case that passes made every one of its
  * derivations, on whatever store and wrapper its fixture counts, outside the units' work. */
trait DerivationsOutsideUnits extends munit.FunSuite {
  private def guarded(body: () => Future[Any]): Future[Any] = Future.fromTry(scala.util.Try {
    UnitsOpen.guarded(scala.concurrent.Await.result(body(), scala.concurrent.duration.Duration.Inf))
  })
  override def munitTestTransforms: List[TestTransform] = super.munitTestTransforms :+
    new TestTransform("password derivations outside units of work", test => test.withBody(() => guarded(test.body)))
}
