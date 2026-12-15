package chronicle.storage.mongodb

import chronicle.{DomainError, StorageFailure, StorageFailureClass}
import chronicle.storage.files.ByteFailure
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

  /** The strict command on an import that no serving start has installed. */
  val Inactive: Answer = Answer("migration-required", "the imported MongoDB archive has not been started; serve it once before a strict command")

  private def typed(of: Answer): DomainError = DomainError(of.code, of.text)
  def inactive: Throwable = typed(Inactive)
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

  /** The answers of the ordinary route that no import has: what the declared start refuses of a database that nothing has started
    * and no import completed. The codes are the ones ClickHouse's launcher gives the same standing (`store-catalogue`,
    * `store-unlaid`, `store-incomplete`, `store-placement`, `migration-required`, `config`, `conflict`); a transfer's reservation
    * keeps MongoDB's `transfer-reserved`. */
  private val Stale = Answer("migration-required", "the MongoDB archive is not laid out or installed as this release reads it")
  private val Unlaid = Answer("store-unlaid", "the MongoDB database holds documents without the archive's layout")
  private val Incomplete = Answer("store-incomplete", "the MongoDB archive lacks a collection or an index that its layout declares")
  private val Located = Answer("store-placement", "the requested placement is not the one of the MongoDB archive")
  private val Rows = Answer("store-evidence", "the transfer rows of the MongoDB database are not a state this release reads")
  private val Identity = Answer("config", "a new MongoDB archive starts only under a declared embedding identity")
  private val Bound = Answer("store-binding", "the directory is not the one this MongoDB archive is bound to")
  private val Held = Answer("store-busy", "the directory of the MongoDB archive is held by another holder")

  /** The answer of a standing that the declared start refused. Total over the standings: one that a start never refuses (the database
    * was started, or became startable, after the observation that chose the route) is a change since, `conflict`. */
  def ordinary(standing: MongoDeclaredBootstrap.Standing): Answer = {
    import MongoDeclaredBootstrap.{Reason as Why, Standing as Found}
    standing match {
      case Found.Transfer(Some(MongoTransferJournal.Mode.Complete)) => answer(Reason.Moved)
      case Found.Transfer(_) => answer(Reason.Standing)
      case Found.Unsafe(why) => why match {
        case Why.LayoutNumber => Stale
        case Why.Placement => Located
        case Why.Foreign => answer(Reason.Catalogue)
        case Why.Unlaid => Unlaid
        case Why.Incomplete => Incomplete
        case Why.Moved => answer(Reason.Moved)
        case Why.TransferRows => Rows
        case Why.Identity => Identity
      }
      case _ => answer(Reason.Moved)
    }
  }

  private def store(code: String): Throwable = DomainError(code, code)

  /** The process answer of a failure that a verb of the dark dispatch raised after its configuration was read, by type and never by
    * text: ONE code for each standing, whichever stage met it. A `file-placement` is a wrong placement at every verb, the fill's
    * included: the strict reopen found another binding, another root or bytes that lie in the store.
    *
    * What is not a standing of the store passes unchanged, and so does every typed code that is already one: an unavailable store, a
    * lost or unknown commit and a writer's conflict keep the store's own code ([[Failures.ofStore]] classifies them), never a layout
    * verdict. A `migration-required` is told in fixed words: its detail may hold the layout number that the store holds. */
  def process(error: Throwable): Throwable = error match {
    case refused: MongoDeclaredBootstrap.Refused => typed(ordinary(refused.standing))
    case MongoImportedStoreStart.Refused(reason, _) => refusal(reason)
    case _: ByteFailure.Binding => typed(Bound)
    case _: ByteFailure.Busy => typed(Held)
    case collection if MongoCollectionControl.known.isDefinedAt(collection) =>
      val (code, text) = MongoCollectionControl.known(collection)
      DomainError(code, text)
    case domain: DomainError => domain.code match {
      case "migration-required" => typed(Stale)
      case "file-placement" => typed(Located)
      case _ => domain
    }
    case failure: MongoFailure => store(failure.code)
    case StorageFailure(StorageFailureClass.Unavailable | StorageFailureClass.Fault, Some(code), _: MongoFailure) => store(code)
    case other => other
  }

  /** The server's number of an authorization failure (`Unauthorized`): the principal lacks a privilege the statement needs, or
    * holds none because it is not logged in. */
  private val Unauthorized = 13
  private val Grants = Answer("store-grants", "the MongoDB server refused the start for a privilege the configured principal lacks")

  /** The process answer of a failure of a serving START (`serve`) under a configuration that names a login (`principal`):
    * `store-grants` where the server refused a statement for authorization ([[MongoFailure]] of kind `Fault` with the server's
    * number 13, by type and number, never by text). Without a login there is no principal to lack a privilege: the server's
    * refusal of a client that did not log in keeps `store-fault`, as every other failure keeps what [[process]] tells. */
  def start(error: Throwable, principal: Boolean): Throwable = error match {
    case failure: MongoFailure if principal && unauthorized(failure) => typed(Grants)
    case StorageFailure(_, _, failure: MongoFailure) if principal && unauthorized(failure) => typed(Grants)
    case other => process(other)
  }
  private def unauthorized(failure: MongoFailure): Boolean = failure.kind == MongoFailure.Kind.Fault && failure.server.contains(Unauthorized)

  /** A start on the ordinary route found a completed import: the database changed after the observation selected that route. */
  def afterObservation(standing: MongoDeclaredBootstrap.Standing): Option[Throwable] = standing match {
    case MongoDeclaredBootstrap.Standing.Transfer(Some(MongoTransferJournal.Mode.Complete)) => Some(refusal(Reason.Moved))
    case _ => None
  }
}
