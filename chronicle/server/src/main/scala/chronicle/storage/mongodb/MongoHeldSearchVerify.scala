package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.HeldSearchVerify

/** The shared verifier on MongoDB's joined port. That port resolves the prefix [0,N) of a publication, but no
  * bounded read of the stored ranges of a token, nor of the stored seek key of a head, exists yet. The shared
  * verifier takes a reading without ranges as a partition that holds by construction (the memory store's case),
  * which on MongoDB nobody has shown: a range that starts at the count, a gap or an overlap would be called clean.
  * So each publication it resolves (`HeldResolvedPrefix`, `OrdinaryInstalled`) is reported together with a typed
  * `Unproved` at the same address, and the run is never clean while one exists. The unproved facts are listed
  * in `MongoHeldSearchVerify.Unproved`. */
private[mongodb] final class MongoHeldSearchVerify(lane: HeldSearchVerify.Lane, beforeSecondLook: IO[Unit]) {
  import HeldSearchVerify.{Address, Failure, Finding, Result, Step}
  import MongoHeldSearchVerify.*

  def run(report: Finding => Unit): IO[Boolean] = IO.defer {
    var unproved = false
    def resolved(finding: Finding): Unit = {
      finding.result match {
        case Result.HeldResolvedPrefix | Result.OrdinaryInstalled =>
          unproved = true
          report(Finding(finding.address, Result.Unproved(Step.Ranges, Failure.Domain(Unproved.Ranges))))
        case _ => ()
      }
    }
    new HeldSearchVerify(lane, beforeSecondLook).run { finding => report(finding); resolved(finding) }.map { clean =>
      if (unproved) report(Finding(Address.Manifest(None), Result.Unproved(Step.ManifestSeek, Failure.Domain(Unproved.SeekKeys))))
      clean && !unproved
    }
  }
}

private[mongodb] object MongoHeldSearchVerify {
  /** Domain codes of the facts that stay unproved until the shared adapter offers bounded evidence of them. */
  object Unproved {
    /** The stored ranges of a token: that they begin at slot 0, meet, and end at the count. */
    val Ranges = "mongodb-ranges-not-inspectable"
    /** That each head's stored seek key is the key of its own source. */
    val SeekKeys = "mongodb-seek-keys-not-inspectable"
  }
}
