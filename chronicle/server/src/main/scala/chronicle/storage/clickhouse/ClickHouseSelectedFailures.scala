package chronicle.storage.clickhouse

import chronicle.DomainError
import chronicle.storage.clickhouse.ClickHouseDeclaredBootstrap.{Mode, Reason, Refused, Standing}
import chronicle.storage.files.ByteFailure
import chronicle.storage.transfer.{Refusal, TransferFailure}
import ponygirls.clickhouse.ClickHouseStart
import ponygirls.retrieval.RetrievalError
import ponygirls.runtime.StartFailure

/** What the selected launcher answers for a standing it does not start and for what a start raises: ONE place, fixed
  * texts, no witness, credential, path or stored text, and never a code or a text taken from an exception's message.
  *
  * The classification is one: a standing that the probe refused is answered at once ([[probed]]) and is never retried on
  * a more permissive route. A refusal that the START raises (after a probe that routed) is the answer for what changed
  * after the probe ([[started]]), never fresh damage: `conflict`, except what the declaration itself contradicts. */
private[chronicle] object ClickHouseSelectedFailures {
  /** The generic answer: a standing or a reason this release does not know is refused, never routed. */
  val Unsafe = "store-unsafe"

  final case class Answer(code: String, text: String)

  /** The answer of each reason of a refused layout: one code of its own each (rule: pairwise distinct, none generic). */
  def answer(reason: Reason): Answer = reason match {
    case Reason.Grants => Answer("store-grants", "the ClickHouse user lacks a grant or has a row policy that this archive cannot work with")
    case Reason.Catalogue => Answer("store-catalogue", "the ClickHouse database holds a foreign, altered or detached table, a pending mutation or is not Atomic")
    case Reason.Unlaid => Answer("store-unlaid", "the ClickHouse database holds rows without the archive's layout")
    case Reason.Incomplete => Answer("store-incomplete", "the ClickHouse archive lacks a table that its layout declares")
    case Reason.LayoutNumber => Answer("migration-required", "the ClickHouse archive has another layout number than this release")
    case Reason.Counters => Answer("store-counters", "the ClickHouse archive's security or indexing counter is missing or invalid")
    case Reason.Rules => Answer("store-rules", "the ClickHouse archive's lexical rules are missing or invalid")
    case Reason.Registry => Answer("store-registry", "the ClickHouse archive's registry of profiles and spaces is missing or invalid")
    case Reason.Ledger => Answer("store-ledger", "the ClickHouse archive's manifest ledger holds a row it did not write")
    case Reason.Unadopted => Answer("store-unadopted", "the ClickHouse archive holds no adopted embedding manifest")
    case Reason.Identity => Answer("config", "the declared embedding identity or the database is not the archive's adoption")
    case Reason.Placement => Answer("store-placement", "the requested placement is not the one of the ClickHouse archive")
    case Reason.Occupied => Answer("store-occupied", "a stage table or registration of the ClickHouse database holds rows where the log holds none")
    case Reason.Moved => Answer("conflict", "the ClickHouse archive changed after it was observed")
    case _ => Answer(Unsafe, "the ClickHouse archive is in a state this release does not start")
  }

  /** The answer of each reason that a completed Store import is not started, by reason and never by a message. A grant, a
    * catalogue and a registry that cannot be proved are the answers they are for an ordinary archive; a change after the
    * observation is the same change. The others are the import's own, each a code of its own. */
  def importedAnswer(reason: ClickHouseImportedStoreStart.Reason): Answer = {
    import ClickHouseImportedStoreStart.Reason as Why
    reason match {
      case Why.Grants => answer(Reason.Grants)
      case Why.Catalogue => answer(Reason.Catalogue)
      case Why.Registry => answer(Reason.Registry)
      case Why.NotImported | Why.Moved => Moved
      case Why.Standing => Answer("store-import-standing", "the transfer that completed into the ClickHouse database is not in a standing that is started: its reservation is not serving, or it was disabled")
      case Why.Placement => Answer("store-import-placement", "the transfer that completed into the ClickHouse database is not a Store import: a transferred directory is not started by this entrance")
      case Why.Declaration => Answer("store-import-declaration", "the configuration or the limits are not those that the ClickHouse import was made under")
      case Why.Evidence => Answer("store-import-evidence", "the evidence of the ClickHouse import's completion is missing or damaged")
      case Why.Adoption => Answer("store-import-adoption", "the adoption of the ClickHouse import is missing, damaged or not the declared one")
      case Why.Limit => Answer("store-import-limit", "the evidence of the ClickHouse import is beyond what this entrance reads")
    }
  }

  /** A completed import that registers a width whose Manifest tables the first serving binding would not cover: the next start
    * would refuse it (`ClickHouseCollectionInventory`), so it is refused here, before any write, and stays as imported. */
  private val Widths = Answer("store-import-widths", "the ClickHouse import registers a width whose Manifest tables are not made: it is not started, and nothing was written")
  def widths: Throwable = typed(Widths)

  /** The failure of a start, a reopen or an observation of a completed import, as the callers see it: a refusal by its
    * reason; what is not one is what [[started]] tells. */
  def importing(error: Throwable): Throwable = error match {
    case ClickHouseImportedStoreStart.Refused(reason, _) => typed(importedAnswer(reason))
    case other => started(other)
  }

  /** The one standing of a completed Files import that a Store import has not: the inherited directory is not exactly the one
    * the import handed off (another inode, a copied marker, a missing, wrong or aliased hand-off stamp, a root that is not the
    * selected one), or the hand-off that the completion recorded is not the selected pin's. Nothing was written or unlinked. */
  private val Root = Answer("store-import-root", "the directory is not exactly the one that the ClickHouse import handed off: it is not started, and nothing was written")

  /** [[importing]] for the entrance of an import whose upload bytes lie in a directory ([[ClickHouseImportedFilesStart]]): the
    * directory's own standing is [[Root]]; every other reason is the same standing as for a Store import and has its code. */
  def filesImporting(error: Throwable): Throwable = error match {
    case TransferFailure(Refusal.RootAuthority, _, _) | _: ByteFailure.Binding => typed(Root)
    case other => importing(other)
  }

  private val Imported = Answer("store-imported", "a completed import is not started by this entrance")
  /** A directory that a completed file-placed import inherited serves, and nothing else (owner's rule, Q660): no stopped
    * search command runs on it, and it is refused before the directory or the database is touched. */
  private val ServingOnly = Answer("store-serving-only", "a directory that a ClickHouse import inherited serves; it runs no stopped search command")
  def servingOnly: Throwable = typed(ServingOnly)
  private val Unknown = Answer(Unsafe, "the ClickHouse archive is in a state this release does not start")
  private val Moved = answer(Reason.Moved)
  private def typed(of: Answer): DomainError = DomainError(of.code, of.text)
  /** A completed import (the imported start is another unit's), and the declaration that contradicts the adoption. */
  def imported: Throwable = typed(Imported)
  def declaration: Throwable = typed(answer(Reason.Identity))
  /** The typed refusal of one reason. */
  def refusal(reason: Reason): Throwable = typed(answer(reason))

  /** The refusal of a standing at the probe. Only a bare, a prepared, a kept ordinary and a changed archive are routed (the
    * caller asks [[routed]] first); everything else, a standing this release does not know included, is refused here. */
  def probed(standing: Standing): Throwable = standing match {
    case Standing.Transfer(_, Mode.Reserved) => TransferFailure(Refusal.NotReady)
    case Standing.Transfer(_, Mode.Complete) => typed(Imported)
    case Standing.Unsafe(reason, _) => typed(answer(reason))
    case _ => typed(Unknown)
  }

  def routed(standing: Standing): Boolean = standing match {
    case _: Standing.New | _: Standing.Prepared | _: Standing.Archive | _: Standing.Changed => true
    case _ => false
  }

  /** What a start's own refusal means after a probe that routed: a reservation is still a reservation, a declaration that
    * contradicts the adoption is that, and anything else is a change after the probe. */
  def afterProbe(standing: Standing): Throwable = standing match {
    case Standing.Transfer(_, Mode.Reserved) => TransferFailure(Refusal.NotReady)
    case Standing.Transfer(_, Mode.Complete) => typed(Imported)
    case Standing.Unsafe(Reason.Identity, _) => typed(answer(Reason.Identity))
    case _ => typed(Moved)
  }

  /** The failure of a start or a reopen as the callers of the launcher see it. Types only. */
  def started(error: Throwable): Throwable = error match {
    case Refused(standing) => afterProbe(standing)
    case failure: RetrievalError => DomainError(failure.code, failure.detail)
    case other => Failures.ofStore(other)
  }

  /** For the release unit's classification of a failed start or command (`StartFailure.classify`). */
  val known: StartFailure.Known = {
    case _: Refused => Unsafe -> "the ClickHouse archive is in a state this release does not start"
    case TransferFailure(Refusal.NotReady, _, _) => "store-transfer" -> "a transfer owns the ClickHouse archive"
    case _: ByteFailure.Binding => "store-binding" -> "the file root is not the one of the archive"
    case _: ByteFailure.Busy => "store-busy" -> "the file root is held by another process"
  }
  /** A refusal of the search index's adapter that reaches a strict command (a binding that is not laid out: an imported store
    * before its first serving): its own code, and fixed words, never its detail. */
  private val index: StartFailure.Known = {
    case refused: RetrievalError => refused.code -> "the ClickHouse search index is not bound as this command needs; an imported store is bound by its first serving"
  }
  val launcher: StartFailure.Known = known.orElse(ClickHouseStart.known).orElse(ClickHouseCollectionReport.known).orElse(index)
}
