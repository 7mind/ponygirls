package ponygirls.auth

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import scala.collection.mutable

/** `PasswordDerivations` and `Derived` by themselves, without a store: what a result is bound to, when a derivation is
  * made, the bound, and what the texts show. A "unit" here is the function the loop calls. */
final class PasswordDerivationsSuite extends munit.FunSuite {
  private val Secret = "synthetic derivation password"
  /** The test hasher, recording what it is asked and whether a unit was running then. */
  private final class Recording {
    var inUnit = false
    val checks = mutable.ArrayBuffer.empty[(String, String, Boolean)]
    val hashes = mutable.ArrayBuffer.empty[(String, Boolean)]
    val hasher: PasswordHasher = new PasswordHasher {
      def hash(chars: Array[Char]): String = { hashes += ((new String(chars), inUnit)); FastPasswordHasher.hash(chars) }
      def verify(chars: Array[Char], encoded: String): Boolean = { checks += ((new String(chars), encoded, inUnit)); FastPasswordHasher.verify(chars, encoded) }
    }
    val derivations = new PasswordDerivations(hasher, hasher)
    /** `work` as one unit of work of a loop. */
    def unit[A](work: Derived => A): Derived => A = derived => {
      inUnit = true
      try work(derived) finally inUnit = false
    }
  }
  private def hashOf(password: String): String = FastPasswordHasher.hash(password.toCharArray)

  test("a result answers only the question it was computed for: another hash, another rule or a refusal of the password is another derivation") {
    val recording = new Recording
    val (first, second) = (hashOf(Secret), hashOf("synthetic other password"))
    var units = 0
    val answers = recording.derivations.blocking(recording.unit { derived =>
      units += 1
      (derived.verified(Secret, first), derived.verified(Secret, second), derived.signIn(Secret, first),
        derived.refusing(_ == Secret).verified(Secret, first))
    })
    assertEquals(answers, (true, false, true, false))
    // One unit for each derivation that was missing, and the one that lacked none; each derivation made once.
    assertEquals((units, recording.checks.map(_._2).toVector), (5, Vector(first, second, first, first)))
    assert(recording.checks.forall(!_._3), "a derivation was made while a unit ran")
    // The refused password never reached the hasher: a random secret was checked in its place.
    assertEquals(recording.checks.map(_._1 == Secret).toVector, Vector(true, true, true, false))
  }
  test("a hash is made once for an operation, outside its units, and a refused password offered as a new one is reported and hashed") {
    val recording = new Recording
    var offered = 0
    val (plain, marked) = recording.derivations.blocking(recording.unit { derived =>
      (derived.hashed(Secret), derived.refusing(_ == Secret, () => offered += 1).hashed(Secret))
    })
    assertEquals((plain, recording.hashes.toVector), (marked, Vector((Secret, false))))
    assert(FastPasswordHasher.verify(Secret.toCharArray, plain))
    // Reported in the unit that lacked the hash and in the one that had it.
    assertEquals(offered, 1)
  }
  test("an operation is given the bound's derivations; one that asks for another fails unavailable, with effects and blocking alike") {
    /** A unit whose material is another one each time it runs, more often than the bound allows; then it needs nothing. */
    def changing(recording: Recording): Derived => Boolean = {
      var asked = 0
      recording.unit { derived =>
        asked += 1
        asked > PasswordDerivations.Maximum + 3 || derived.verified(Secret, hashOf(s"synthetic material $asked"))
      }
    }
    val blocking = new Recording
    assertEquals(intercept[AccountFailure](blocking.derivations.blocking(changing(blocking))).code, "unavailable")
    assertEquals(blocking.checks.size, PasswordDerivations.Maximum)
    val effects = new Recording
    val unit = changing(effects)
    assertEquals(intercept[AccountFailure](effects.derivations.deriving(derived => IO(unit(derived))).unsafeRunSync()).code, "unavailable")
    assertEquals(effects.checks.size, PasswordDerivations.Maximum)
    // A password change's two derivations and two changes of the material under it fit.
    val fitting = new Recording
    val hashes = Vector.tabulate(PasswordDerivations.Maximum)(n => hashOf(s"synthetic fitting $n"))
    assertEquals(fitting.derivations.blocking(fitting.unit(derived => hashes.map(derived.verified(Secret, _)))), Vector.fill(PasswordDerivations.Maximum)(false))
  }
  test("a unit that needs no derivation runs once; any other failure of a unit passes unchanged, and a unit outside the loop that needs one fails as such") {
    val recording = new Recording
    var units = 0
    assertEquals(recording.derivations.deriving(_ => IO { units += 1; "done" }).unsafeRunSync(), "done")
    val failure = new IllegalStateException("synthetic")
    assert(intercept[IllegalStateException](recording.derivations.blocking(_ => throw failure)) eq failure)
    assert(recording.derivations.deriving(_ => IO.raiseError[Unit](failure)).attempt.unsafeRunSync().left.exists(_ eq failure))
    assertEquals((units, recording.checks.size, recording.hashes.size), (1, 0, 0))
    intercept[DerivationRequired](Derived.none.verified(Secret, hashOf(Secret)))
    intercept[DerivationRequired](Derived.none.hashed(Secret))
  }
  test("neither a derivation, nor the results, nor the failure that asks for one shows a password or a hash") {
    val encoded = hashOf(Secret)
    val required = intercept[DerivationRequired](Derived.none.signIn(Secret, encoded))
    val derived = new PasswordDerivations(FastPasswordHasher).blocking { derived => derived.verified(Secret, encoded); derived.hashed(Secret); derived }
    val texts = Vector(required.getMessage, required.toString, required.derivation.toString, Derivation.Hash(Secret).toString,
      Derivation.Check(Secret, encoded, false).toString, derived.toString, Derived.none.toString)
    texts.foreach(text => Vector(Secret, encoded, derived.hashed(Secret)).foreach(value => assert(!text.contains(value), "a text shows a password or a hash")))
  }
}
