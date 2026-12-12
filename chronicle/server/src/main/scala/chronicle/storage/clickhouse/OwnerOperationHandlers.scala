package chronicle.storage.clickhouse

import chronicle.{OwnerProfileSwitch, OwnerReindexOutcome, OwnerReindexPreview}
import chronicle.api.{MassRetryPlan, MassRetryResult, ReindexStatusResult}
import java.util.UUID
import ponygirls.clickhouse.{ReadView, UnitLimits, WriteView}

/** Read-only, on the caller's snapshot. For each prospective member, reserve against all earlier live pins and all
  * applicable waiting members of that source at the target. Refuse UnitTooLarge before accepting any jobs. */
private[clickhouse] trait RetirementReservation {
  def reserve(view: ReadView, limits: UnitLimits, prospective: Iterator[CohortMember]): Unit
}

// The caller owns credential judgment, mutex, rollback and receipts, joined to these same views.
private[clickhouse] trait OwnerReindexHandler {
  def plan(view: ReadView, owner: String): OwnerReindexPreview
  def status(view: ReadView, owner: String, request: UUID): ReindexStatusResult
  def completed(view: ReadView, owner: String): Boolean
  def apply(view: WriteView, owner: String, request: UUID, profile: String, selectionHash: String, confirm: Boolean): OwnerReindexOutcome
}

private[clickhouse] trait OwnerProfileSwitchHandler {
  def plan(view: ReadView, owner: String): OwnerProfileSwitch.Preview
  def apply(view: WriteView, owner: String, request: OwnerProfileSwitch.Apply): Unit
}

private[clickhouse] trait MassRetryHandler {
  def plan(view: ReadView, owner: String): MassRetryPlan
  def apply(view: WriteView, owner: String, request: UUID, profile: String, selectionHash: String, confirm: Boolean): MassRetryResult
}
