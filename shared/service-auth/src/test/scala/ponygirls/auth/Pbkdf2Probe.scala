package ponygirls.auth

import java.security.{Provider, Security}
import java.security.spec.KeySpec
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.{SecretKey, SecretKeyFactory, SecretKeyFactorySpi}

/** PBKDF2 itself, observed: while `watching` runs, a security provider registered in front of the JDK's answers
  * `SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")`, which every password derivation of this code base makes
  * (`Password.hash`, `Password.verify`), with a factory that reports each computation just before the JDK's own factory
  * makes it. So a derivation is seen wherever it is made and whoever makes it: by a hasher a suite passed in, by the
  * account logic itself, on any thread. Nothing is slowed, replaced or skipped: the result is the JDK's.
  *
  * One watcher for the JVM at a time; the suites of a module run one after another in one JVM. A computation of another
  * suite's leftover work would be reported too: a case that watches starts none in the background. */
object Pbkdf2Probe {
  private val Algorithm = "PBKDF2WithHmacSHA256"
  private val watcher = new AtomicReference[Option[() => Unit]](None)
  /** Instantiated by the JDK, by name. */
  final class Factory extends SecretKeyFactorySpi {
    private val real = SecretKeyFactory.getInstance(Algorithm, "SunJCE")
    protected def engineGenerateSecret(spec: KeySpec): SecretKey = {
      watcher.get.foreach(_())
      real.generateSecret(spec)
    }
    protected def engineGetKeySpec(key: SecretKey, spec: Class[?]): KeySpec = real.getKeySpec(key, spec)
    protected def engineTranslateKey(key: SecretKey): SecretKey = real.translateKey(key)
  }
  private final class Probe extends Provider("ponygirls-pbkdf2-probe", "1", "reports PBKDF2 computations to a test") {
    put("SecretKeyFactory." + Algorithm, classOf[Factory].getName)
  }
  /** `body` with every PBKDF2 computation of the JVM reported to `seen`, on the computing thread, before it is made. */
  def watching[A](seen: () => Unit)(body: => A): A = synchronized {
    val probe = new Probe
    watcher.set(Some(seen))
    if (Security.insertProviderAt(probe, 1) != 1) throw new IllegalStateException("the PBKDF2 probe was not registered first")
    try body finally {
      Security.removeProvider(probe.getName)
      watcher.set(None)
    }
  }
}
