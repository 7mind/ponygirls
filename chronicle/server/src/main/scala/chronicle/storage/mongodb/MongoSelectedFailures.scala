package chronicle.storage.mongodb

import chronicle.DomainError
import chronicle.storage.transfer.{Refusal, TransferFailure}
import ponygirls.mongodb.MongoFailure

/** What the selected launcher answers for a completed import it does not serve, and for what its start raises: ONE place,
  * fixed texts, no witness, credential, path or stored text, and never a code or a text taken from an exception's message.
  * The classification is the typed [[MongoImportedStoreStart.Reason]] of what was read.
  *
  * Codes that ClickHouse's launcher (`ClickHouseSelectedFailures`) gives the same standing are shared (`store-catalogue`,
  * `store-placement`, `store-registry`, `store-ledger`, `config`, `conflict`); the others begin with `store-` as well. One code
  * a reason, none generic except [[Unsafe]], which answers a reason this release does not know. An unavailable store or an
  * outcome that is not known is no verdict: it passes ([[Failures.ofStore]] classifies it) and is never one of these codes. */
private[mongodb] object MongoSelectedFailures {
  val Unsafe = "store-unsafe"

  final case class Answer(code: String, text: String)

  import MongoImportedStoreStart.Reason

  def answer(reason: Reason): Answer = reason match {
    case Reason.Catalogue => Answer("store-catalogue", "the MongoDB database holds a collection that is foreign or not as this release declares it")
    case Reason.NotImported | Reason.Moved => Answer("conflict", "the MongoDB archive changed after it was observed")
    case Reason.Standing => Answer("transfer-reserved", "this MongoDB store is reserved for transfer or has no completed import")
    case Reason.Placement => Answer("store-placement", "the requested placement is not the one of the imported MongoDB archive")
    case Reason.Declaration => Answer("config", "the configuration or the declared embedding is not the one the import was made under")
    case Reason.Evidence => Answer("store-evidence", "the evidence of the completed import in the MongoDB database is not whole")
    case Reason.Registry => Answer("store-registry", "the imported MongoDB archive's layout, counters, registry, rules or installation receipt are not as configured")
    case Reason.Adoption => Answer("store-ledger", "the imported MongoDB archive's manifest ledger holds no adoption or a damaged one")
    case Reason.Limit => Answer("store-limit", "reading the imported MongoDB archive exceeded a bound of its unit")
    case Reason.Root => Answer("store-binding", "the directory is not the one the transfer handed to this imported MongoDB archive")
    case Reason.Busy => Answer("store-busy", "the directory of the imported MongoDB archive is held by another holder")
  }

  /** A command (a strict verb, the collection control) given to the entrance that serves an imported Files archive and nothing else. */
  val ServingOnly: Answer = Answer("store-serving-only", "an imported Files archive is served only: it takes no strict command")

  /** The strict command on an import that no serving start has installed. */
  val Inactive: Answer = Answer("migration-required", "the imported MongoDB archive has not been started; serve it once before a strict command")

  private def typed(of: Answer): DomainError = DomainError(of.code, of.text)
  def inactive: Throwable = typed(Inactive)
  def servingOnly: Throwable = typed(ServingOnly)
  def refusal(reason: Reason): Throwable = typed(answer(reason))

  /** The failure of the observation or of a start over a completed import, as the callers of the launcher see it. Types only. */
  def started(error: Throwable): Throwable = error match {
    case MongoImportedStoreStart.Refused(reason, _) => refusal(reason)
    case other => Failures.ofStore(other)
  }

  /** What the decoding of the control document says of damage (a value that no release writes), told as evidence. */
  val damaged: PartialFunction[Throwable, Throwable] = {
    case failure: MongoFailure if failure.kind == MongoFailure.Kind.StoredRow => refusal(Reason.Evidence)
    case failure: TransferFailure if failure.code != Refusal.Interrupted => refusal(Reason.Evidence)
    case _: IllegalArgumentException | _: NoSuchElementException => refusal(Reason.Evidence)
  }

  /** The process mapping of a verb's failure (the dispatch's): not built yet. */
  def process(diskFill: Boolean, error: Throwable): Throwable = error

  /** A start on the ordinary route found a completed import: the database changed after the observation selected that route. */
  def afterObservation(standing: MongoDeclaredBootstrap.Standing): Option[Throwable] = standing match {
    case MongoDeclaredBootstrap.Standing.Transfer(Some(MongoTransferJournal.Mode.Complete)) => Some(refusal(Reason.Moved))
    case _ => None
  }
}
