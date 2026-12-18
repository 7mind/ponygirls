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
  test("with a bound given, each derivation is made inside it and no unit is; a derivation the bound turns away is not made and fails the " +
      "operation unavailable; an operation that used up its derivations asks the bound for no place") {
    /** A bound that records what was inside it: whether a unit ran when it was entered, and the derivations made in it. */
    final class Bound(recording: Recording, admit: Int => Boolean) {
      var entered = 0
      val inside = mutable.ArrayBuffer.empty[(Boolean, Int)]
      val around: IO[Derived] => IO[Option[Derived]] = derivation => IO.defer {
        entered += 1
        if (!admit(entered)) IO.pure(None)
        else {
          val (inUnit, before) = (recording.inUnit, recording.checks.size + recording.hashes.size)
          derivation.map { derived =>
            inside += ((inUnit, recording.checks.size + recording.hashes.size - before))
            Some(derived)
          }
        }
      }
    }
    val first = hashOf(Secret)
    // A password change's shape: a proof, then a hash, each asked for by a unit of its own.
    def change(recording: Recording, units: mutable.ArrayBuffer[Int]): Derived => IO[(Boolean, Boolean)] = derived => IO(recording.unit { (held: Derived) =>
      units += held.made
      (held.verified(Secret, first), FastPasswordHasher.verify(Secret.toCharArray, held.hashed(Secret)))
    }(derived))
    val served = new Recording
    val (bound, units) = (new Bound(served, _ => true), mutable.ArrayBuffer.empty[Int])
    assertEquals(served.derivations.derivingWithin(bound.around)(change(served, units)).unsafeRunSync(), (true, true))
    // Three units, holding no, one and two derivations; the bound entered twice, each time for one derivation, with no unit running.
    assertEquals((units.toVector, bound.inside.toVector), (Vector(0, 1, 2), Vector((false, 1), (false, 1))))
    assert(served.checks.forall(!_._3) && served.hashes.forall(!_._2), "a derivation was made while a unit ran")
    // The second derivation is turned away: the operation fails, the hash was not made, and no unit ran after the refusal.
    val refused = new Recording
    val (full, entered) = (new Bound(refused, _ < 2), mutable.ArrayBuffer.empty[Int])
    assertEquals(intercept[AccountFailure](refused.derivations.derivingWithin(full.around)(change(refused, entered)).unsafeRunSync()).code, "unavailable")
    assertEquals((entered.toVector, full.entered, refused.checks.size, refused.hashes.size), (Vector(0, 1), 2, 1, 0))
    // An operation whose material changes each time is given the bound's derivations, and its next request does not reach the bound.
    val exhausted = new Recording
    val counted = new Bound(exhausted, _ => true)
    var asked = 0
    val changing: Derived => IO[Boolean] = derived => IO(exhausted.unit { (held: Derived) =>
      asked += 1
      held.verified(Secret, hashOf(s"synthetic material $asked"))
    }(derived))
    assertEquals(intercept[AccountFailure](exhausted.derivations.derivingWithin(counted.around)(changing).unsafeRunSync()).code, "unavailable")
    assertEquals((counted.entered, exhausted.checks.size), (PasswordDerivations.Maximum, PasswordDerivations.Maximum))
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
    val refused = AccountFailure("unavailable")
    assert(intercept[AccountFailure](recording.derivations.blocking(_ => throw refused)) eq refused)
    assert(recording.derivations.deriving(_ => IO.raiseError[Unit](refused)).attempt.unsafeRunSync().left.exists(_ eq refused))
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

  // ---- a sign-in's questions: what stands for a discarded result, what is refused without a second derivation ----

  private val Other = "synthetic other derivation password"
  private val refusal: String => Boolean = _ == Secret
  /** The results an operation holds once it asked `asks` in the loop: each derivation made by the test hasher, the
    * service's and the declared rule's alike, with no unit running. */
  private def holding(asks: Derived => Any): Derived = new PasswordDerivations(FastPasswordHasher, FastPasswordHasher).blocking { derived => asks(derived); derived }
  /** The derivation `question` lacks. */
  private def required(question: => Any): Derivation = intercept[DerivationRequired](question).derivation

  test("where the result is discarded, an operation that made no check of the password is asked for the dummy hash, and any check it made stands " +
      "for it, whatever its hash and its refusal; a check by the other rule, of another password, or a hash does not") {
    val (first, second) = (hashOf(Secret), hashOf(Other))
    // No check made: the dummy hash, by the rule that asks and under the refusal that holds then.
    assertEquals(required(Derived.none.discarded(Secret)), Derivation.Check(Secret, Password.dummyHash, false))
    assertEquals(required(Derived.none.signInDiscarded(Secret)), Derivation.SignIn(Secret, Password.dummyHash, false))
    assertEquals(required(Derived.none.refusing(refusal).discarded(Secret)), Derivation.Check(Secret, Password.dummyHash, true))
    assertEquals(required(Derived.none.refusing(refusal).signInDiscarded(Secret)), Derivation.SignIn(Secret, Password.dummyHash, true))
    // A check that was made stands: against the password's own hash, against another, against the dummy hash, made under
    // the refusal and asked without it, made without it and asked under it.
    Vector[Derived => Any](_.attempted(Secret, first), _.attempted(Secret, second), _.verified(Secret, first), _.discarded(Secret),
        _.refusing(refusal).attempted(Secret, first)).foreach { made =>
      holding(made).discarded(Secret)
      holding(made).refusing(refusal).discarded(Secret)
    }
    Vector[Derived => Any](_.signInAttempted(Secret, first), _.signInAttempted(Secret, second), _.signIn(Secret, first), _.signInDiscarded(Secret),
        _.refusing(refusal).signInAttempted(Secret, first)).foreach { made =>
      holding(made).signInDiscarded(Secret)
      holding(made).refusing(refusal).signInDiscarded(Secret)
    }
    // What does not stand: a check by the other rule, a check of another password, the hash of the password.
    assertEquals(required(holding(_.signInAttempted(Secret, first)).discarded(Secret)), Derivation.Check(Secret, Password.dummyHash, false))
    assertEquals(required(holding(_.attempted(Secret, first)).signInDiscarded(Secret)), Derivation.SignIn(Secret, Password.dummyHash, false))
    assertEquals(required(holding(_.attempted(Other, first)).discarded(Secret)), Derivation.Check(Secret, Password.dummyHash, false))
    assertEquals(required(holding(_.signInAttempted(Other, first)).signInDiscarded(Secret)), Derivation.SignIn(Secret, Password.dummyHash, false))
    assertEquals(required(holding(_.hashed(Secret)).discarded(Secret)), Derivation.Check(Secret, Password.dummyHash, false))
    // In the loop: an attempt verified against its account's hash that is then refused whatever its password (its lock
    // started) makes no second derivation, by either rule.
    Vector[(Derived => Any, Derived => Any)]((_.attempted(Secret, first), _.discarded(Secret)), (_.signInAttempted(Secret, first), _.signInDiscarded(Secret))).foreach { (verified, refused) =>
      val recording = new Recording
      var units = 0
      recording.derivations.blocking(recording.unit { derived =>
        units += 1
        if (units == 1) verified(derived) else refused(derived)
      })
      assertEquals((units, recording.checks.map(_._2).toVector), (2, Vector(first)))
    }
  }
  test("where the result decides, an operation that holds a check against the dummy hash and none against the hash asked is answered None, never " +
      "Some and without a second derivation, whatever the refusal; a dummy check by the other rule or of another password does not answer, and " +
      "a signed-in caller's proof is never answered so") {
    val (right, wrong) = (hashOf(Secret), hashOf(Other))
    // The dummy hash's result answers for no account's hash, the password's own included: the attempt is one to be refused.
    Vector[Derived => Any](_.discarded(Secret), _.refusing(refusal).discarded(Secret)).foreach { made =>
      Vector(right, wrong).foreach { encoded =>
        assertEquals(holding(made).attempted(Secret, encoded), None)
        assertEquals(holding(made).refusing(refusal).attempted(Secret, encoded), None)
      }
    }
    Vector[Derived => Any](_.signInDiscarded(Secret), _.refusing(refusal).signInDiscarded(Secret)).foreach { made =>
      Vector(right, wrong).foreach { encoded =>
        assertEquals(holding(made).signInAttempted(Secret, encoded), None)
        assertEquals(holding(made).refusing(refusal).signInAttempted(Secret, encoded), None)
      }
    }
    // So also for an operation that holds a check against another hash beside the one against the dummy hash.
    assertEquals(holding { derived => derived.attempted(Secret, wrong); derived.verified(Secret, Password.dummyHash) }.attempted(Secret, right), None)
    // A dummy check by the other rule, or of another password, is none of this password by this rule.
    assertEquals(required(holding(_.signInDiscarded(Secret)).attempted(Secret, right)), Derivation.Check(Secret, right, false))
    assertEquals(required(holding(_.discarded(Secret)).signInAttempted(Secret, right)), Derivation.SignIn(Secret, right, false))
    assertEquals(required(holding(_.discarded(Other)).attempted(Secret, right)), Derivation.Check(Secret, right, false))
    assertEquals(required(holding(_.signInDiscarded(Other)).signInAttempted(Secret, right)), Derivation.SignIn(Secret, right, false))
    // A proof of a signed-in caller asks for exactly its material.
    assertEquals(required(holding(_.discarded(Secret)).verified(Secret, right)), Derivation.Check(Secret, right, false))
    assertEquals(required(holding(_.signInDiscarded(Secret)).signIn(Secret, right)), Derivation.SignIn(Secret, right, false))
    // In the loop: an attempt verified as one to be refused (its lock held) that then finds its account's hash asked
    // for (the lock ended) is given no second derivation, by either rule, although its password is the right one.
    Vector[(Derived => Any, Derived => Option[Boolean])]((_.discarded(Secret), _.attempted(Secret, right)),
        (_.signInDiscarded(Secret), _.signInAttempted(Secret, right))).foreach { (refused, judged) =>
      val recording = new Recording
      var units = 0
      val answer = recording.derivations.blocking(recording.unit { derived =>
        units += 1
        if (units == 1) { refused(derived); None } else judged(derived)
      })
      assertEquals((answer, units, recording.checks.map(_._2).toVector), (None, 2, Vector(Password.dummyHash)))
    }
  }
  test("where the result decides, an operation that holds a check against exactly the hash asked under the other refusal, and none under the refusal " +
      "asked, is answered None, never Some and without a second derivation, whichever way the refusal changed; a check against another hash, by " +
      "the other rule or of another password does not answer so, and a signed-in caller's proof is never answered so") {
    val (right, wrong) = (hashOf(Secret), hashOf(Other))
    // The password ceased to be refused after the check (which was of a random secret in its place), or came to be
    // refused after it (the check was of the password itself, and found it right): neither result is the answer.
    assertEquals(holding(_.refusing(refusal).attempted(Secret, right)).attempted(Secret, right), None)
    assertEquals(holding(_.attempted(Secret, right)).refusing(refusal).attempted(Secret, right), None)
    assertEquals(holding(_.refusing(refusal).signInAttempted(Secret, right)).signInAttempted(Secret, right), None)
    assertEquals(holding(_.signInAttempted(Secret, right)).refusing(refusal).signInAttempted(Secret, right), None)
    // A check under the other refusal against another hash (the hash was replaced as well), by the other rule, or of
    // another password is none of this password against this hash by this rule.
    assertEquals(required(holding(_.refusing(refusal).attempted(Secret, wrong)).attempted(Secret, right)), Derivation.Check(Secret, right, false))
    assertEquals(required(holding(_.signInAttempted(Secret, wrong)).refusing(refusal).signInAttempted(Secret, right)), Derivation.SignIn(Secret, right, true))
    assertEquals(required(holding(_.refusing(refusal).signInAttempted(Secret, right)).attempted(Secret, right)), Derivation.Check(Secret, right, false))
    assertEquals(required(holding(_.attempted(Secret, right)).refusing(refusal).signInAttempted(Secret, right)), Derivation.SignIn(Secret, right, true))
    assertEquals(required(holding(_.refusing(_ => true).attempted(Other, right)).attempted(Secret, right)), Derivation.Check(Secret, right, false))
    assertEquals(required(holding(_.signInAttempted(Other, right)).refusing(refusal).signInAttempted(Secret, right)), Derivation.SignIn(Secret, right, true))
    // A proof of a signed-in caller asks for exactly its material, the refusal included.
    assertEquals(required(holding(_.refusing(refusal).attempted(Secret, right)).verified(Secret, right)), Derivation.Check(Secret, right, false))
    assertEquals(required(holding(_.signInAttempted(Secret, right)).refusing(refusal).signIn(Secret, right)), Derivation.SignIn(Secret, right, true))
    // In the loop: an attempt verified as a refused password and decided when its password is refused no longer, and
    // one verified before its password came to be refused, is given no second derivation, by either rule.
    Vector[(Derived => Option[Boolean], Derived => Option[Boolean])](
        (_.refusing(refusal).attempted(Secret, right), _.attempted(Secret, right)), (_.attempted(Secret, right), _.refusing(refusal).attempted(Secret, right)),
        (_.refusing(refusal).signInAttempted(Secret, right), _.signInAttempted(Secret, right)),
        (_.signInAttempted(Secret, right), _.refusing(refusal).signInAttempted(Secret, right))).foreach { (verified, decided) =>
      val recording = new Recording
      var units = 0
      val answer = recording.derivations.blocking(recording.unit { derived =>
        units += 1
        if (units == 1) verified(derived) else decided(derived)
      })
      assertEquals((answer, units, recording.checks.map(_._2).toVector), (None, 2, Vector(right)))
    }
  }
  test("where the result decides, a check against exactly the hash asked answers, under exactly the refusal asked; an operation that holds checks " +
      "against other hashes only is asked for the derivation against this one: a replaced hash is still derived again") {
    val (first, second) = (hashOf(Secret), hashOf(Other))
    assertEquals((holding(_.attempted(Secret, first)).attempted(Secret, first), holding(_.attempted(Secret, second)).attempted(Secret, second)), (Some(true), Some(false)))
    assertEquals((holding(_.signInAttempted(Secret, first)).signInAttempted(Secret, first), holding(_.signInAttempted(Secret, second)).signInAttempted(Secret, second)),
      (Some(true), Some(false)))
    // Another hash, another rule: not found, and no check against the dummy hash is held.
    assertEquals(required(holding(_.attempted(Secret, first)).attempted(Secret, second)), Derivation.Check(Secret, second, false))
    assertEquals(required(holding(_.signInAttempted(Secret, first)).signInAttempted(Secret, second)), Derivation.SignIn(Secret, second, false))
    assertEquals(required(holding(_.attempted(Secret, first)).signInAttempted(Secret, first)), Derivation.SignIn(Secret, first, false))
    assertEquals(required(holding(_.signInAttempted(Secret, first)).attempted(Secret, first)), Derivation.Check(Secret, first, false))
    // A refused password is checked as a random secret: its own hash does not verify it.
    assertEquals(holding(_.refusing(refusal).attempted(Secret, first)).refusing(refusal).attempted(Secret, first), Some(false))
    // In the loop: a hash replaced after the attempt's derivation costs a second one, and the answer is the new hash's.
    Vector[(Derived, String) => Option[Boolean]](_.attempted(Secret, _), _.signInAttempted(Secret, _)).foreach { judged =>
      val recording = new Recording
      var units = 0
      val answer = recording.derivations.blocking(recording.unit { derived =>
        units += 1
        // The account's hash is `second` in the first unit and `first`, the password's own, from then on.
        judged(derived, if (units == 1) second else first)
      })
      assertEquals((answer, units, recording.checks.map(_._2).toVector), (Some(true), 3, Vector(second, first)))
    }
  }
}
