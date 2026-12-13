package chronicle

import chronicle.api.*
import java.util.UUID

/** An owner's mutations as units of work: the requests by which a user changes what is its own in the archive and
  * who reads it (its tokens, its groups with their invitations, its jobs and sources, its target profile; its
  * WebSocket's sign-out is one of them). A unit is Chronicle's account unit of one owner ([[AccountUnit]], the view
  * of [[AccountUnits]]), with the receipts of the owner's requests, the groups through which the owner shares its
  * sessions, their members and their invitations, and the operations on the owner's jobs and sources that take
  * effect with their receipt ([[OwnerUnit]]). The rules of an operation are the logic's ([[Auth]]): who may ask it,
  * its limits, the refusal it answers, what it is charged. The port keeps what the rules are judged by, and makes
  * the unit.
  *
  *  - '''One owner's units never overlap.''' Two units of [[mutate]] for one owner never overlap: one takes effect
  *    after the other, and reads from its first call what the earlier one left; or one fails with the store's
  *    `conflict-with-writer` and nothing of it exists. The same holds of a unit of [[mutate]] and a unit of the
  *    account units that takes the owner's mutation mutex ([[AccountUnit.mutex]]), as a unit of the imperative
  *    account core does for each owner it excludes: the exclusion of [[mutate]] is that mutex, taken before its
  *    work begins. Of units of two owners the port promises nothing. Here and wherever the port says that of two
  *    units one takes effect after the other, a store that makes the later one wait may bound the wait: a unit
  *    that waits longer fails with the store's own failure for that bound, which is not `conflict-with-writer`
  *    (on PostgreSQL its lock timeout, [[StorageFailureClass.LockTimeout]]), and nothing of it exists.
  *  - '''Atomic.''' What a unit changes takes effect together when its work returns, for every reader at once: a
  *    receipt, a group, a membership, an invitation, a job, a source, through its `accounts` a token or a session,
  *    and the epochs these advance. Nothing of it exists when its work throws, and what the work threw is thrown;
  *    nothing of it exists when the store refuses the unit ([[AccountUnits]], ''A unit that may write'').
  *  - '''The library's store''' of a unit ([[AccountUnit.accounts]]) is the shared account library's `AccountStore`
  *    of this same unit under Chronicle's rules: a token that the work issues or revokes through it, and a session
  *    that the work ends through it, are written with the unit or not at all. A session it ends advances the
  *    security epoch in the unit; a token advances no epoch.
  *  - '''A credential that was checked in the unit stays valid to its end.''' The unit is an [[AccountUnit]]: once
  *    its work has shared the user's projection row ([[AccountUnit.shared]]) and pinned the credential (the
  *    library's `pin`), no unit that disables or rewrites the user and none that ends, revokes, rewrites or removes
  *    the credential takes effect before this one ends; such a unit takes effect after it, or one of the two fails
  *    with the store's `conflict-with-writer`. That is so of a row shared and a credential pinned outside a step
  *    that the work attempts ([[OwnerUnit.attempt]]): a hold taken inside a step ends with the step when the step
  *    is undone, so work that needs a hold until the unit's end takes it outside such a step. The port judges no
  *    credential by itself.
  *  - '''A request id is bound to the digest of its operation''' ([[OwnerUnit.receipted]]). The first unit of an
  *    owner that takes effect with a result under a request id binds the id to the digest it was given. A later
  *    unit of the owner that asks under the id with that digest is answered the stored result, and what it was to
  *    execute is not run; one that asks with another digest is refused `conflict`, and nothing is run. No stored
  *    result holds a secret: a mint's is stored, and answered again, without the token's secret, which the first
  *    answer alone carries. A receipt exists with its unit: of a unit whose work throws none is kept, and the id is
  *    as free as before. A request id is an owner's: the ids of two owners have nothing to do with each other.
  *  - '''A refused step is undone, and its refusal is recorded in the same unit''' ([[OwnerUnit.attempt]]). Of a
  *    step that the work attempts and that ends with a refusal the work named, nothing that the step wrote exists,
  *    everything the unit wrote before it stays, and the unit goes on: its work records the refusal as the request's
  *    result, so that the request id is bound and what was refused once is never executed under it. A step that
  *    ends by a failure the work did not name ends the unit, and the work lets it: the failure passes out of the
  *    work, and nothing of the unit exists. A work that catches such a failure and goes on is outside the port's
  *    use, and the port promises nothing of what a store then keeps or answers.
  *
  * '''What the logic does with the port''', said here of `Auth` as it is, because a caller reads the port for it:
  *  - Nine operations judge no browser's session in their unit: `CreateGroup`, `Invite`, `AcceptInvite`,
  *    `RemoveMember`, `LeaveGroup`, `DeleteGroup`, `ApplyRetryFailed`, `RetryJob` and `Purge` run, for a browser, on
  *    the identity that their request was resolved to before the unit began. A mint, a revocation,
  *    `ApplyOwnerReindex`, `ApplyMassRetry`, `Logout` and the profile switch judge the browser's session in the
  *    unit. A token's job mutation judges its token in the unit, whichever of its operations it is.
  *  - The mint and the revocation of the account plane (HTTP: `Auth.issueAccountToken`, `Auth.revokeAccountToken`)
  *    keep no receipt: they are units of [[mutate]] that never ask for one, so a repeat of such a request is a
  *    request of its own, which mints another token or is judged against the token as it then is. The same two by
  *    the WebSocket (`MintToken`, `RevokeToken`) keep theirs.
  *  - Every fresh attempt of a token's job mutation is charged to its owner's budget (JobBudget): in the unit, after
  *    the receipt's lookup found nothing and before the operation, whatever becomes of the attempt afterwards. A
  *    request that is answered a stored result, and one whose id is bound to another digest, are not charged. The
  *    budget is the process's memory and no part of the unit: a unit that fails after its charge keeps the charge.
  *
  * '''Units that only read''' ([[groups]], [[receipt]], the four plans and [[reindexStatus]]) write nothing and take
  * no exclusion; each reads what units that ended wrote and nothing of any other. Where the store can, they wait for
  * no unit that writes, nor it for them. A plan and a rebuild's status are read from one state of the store: the
  * selection a plan names is the one its counts are of, and where the caller's credential is judged in the unit
  * (`judged`, which is given the unit's reading of the accounts and runs before anything else is read), the
  * credential and the plan are of that one state too.
  *
  * '''The views of a unit''', '''no unit inside a unit''', '''the order of what a unit takes''' and '''the failures
  * of the store''' are as [[AccountUnits]] states them: a unit of this port is a unit of those.
  *
  * '''The stores.''' The two members of the owner's mass retry, its plan ([[massRetryPlan]]) and its apply
  * ([[OwnerUnit.massRetry]]), are built on PostgreSQL ([[PostgresOwnerMutations]]), in the in-memory archive, which
  * the contract suites run on and which `storage: memory` selects, and on Chronicle's storage on MongoDB
  * (`storage.mongodb.MongoOwnerMutations`), with their contract cases on the three.
  *  - The storage on MongoDB keeps the cohort of a mass retry in the documents of a rebuild's cohort, a request
  *    and a member for each renewed job at the owner's target profile and epoch as they stand
  *    (`storage.mongodb.Rebuilds.renewed`). Its worker and its publication ask for a cohort's member at every
  *    target epoch, 0 too, where an owner stands whose target nothing has moved, and they read every member of a
  *    session at the claim's target, where a session has at most one of a rebuild and one more for each mass
  *    retry that renewed a job of it (`Rebuilds.exact`, `Rebuilds.requiresRoot`, `Rebuilds.published`). That
  *    storage bounds the apply as it bounds the owner's other operations ([[OwnerUnit.massRetry]]). What a store
  *    does where a second embedding space is registered is not built there (`StorePart.SecondSpace` of the
  *    contract suites), so the three cases of the mass retry that need it are no cases of that storage, the case
  *    of the whole order of the apply's refusals among them.
  *  - Chronicle's storage on ClickHouse (`storage.clickhouse.ClickHouseOwnerMutations`) has the port and answers
  *    its `NotBuilt` for the two members. It has neither of the two operations that the mass retry is made of: the
  *    plan and the apply of the retry of failed jobs and of the rebuild answer `NotBuilt` there (slice A5 of that
  *    storage's design), and so do the two members of the mass retry.
  * Of the contract cases of the mass retry, those of the contract suites that have a leg on MongoDB or on
  * ClickHouse, and that reach one of the two members, name what they need of a store
  * (`StorePart.UnchangedEpochCohort` of the contract suites): they are cases of the stores that have it, the
  * in-memory archive, PostgreSQL and MongoDB, and are not defined on ClickHouse, as every case is that needs a part
  * which its store does not have. The part gates no other case of the mass retry: not those of the contract suites
  * that have a leg in memory and on PostgreSQL alone, not those of the contract of the bounds of an owner's
  * operations, whose one leg is MongoDB's, and not the case of an apply that `Auth` refuses by its credential
  * before the operation is dispatched, which reaches neither member. */
trait OwnerMutations {
  /** One unit of work of `owner` that may write. It has taken the owner's mutation mutex when `work` begins. */
  def mutate[A](owner: String)(work: OwnerUnit => A): A

  /** The groups that `user` is a member of, each with its members, and the open invitations to `user`: the first
    * hundred groups by id, of each the first hundred members by id, and the first hundred invitations by id. An
    * invitation is open until it is accepted or its end has passed by the store's clock. */
  def groups(user: String): GroupsResult
  /** The result stored under the owner's request id, without a secret; `not-found` when no unit took effect with a
    * result under it. */
  def receipt(owner: String,request: UUID): Result
  /** The plan of a retry of the owner's failed jobs: the owner's target profile, the jobs' counts, and the hash of
    * the selection that [[OwnerUnit.retryFailed]] applies. Refused `unauthorized` for an owner that is not enabled,
    * `unavailable` for an owner whose target profile this deployment does not execute, and `forbidden` while the
    * owner's indexing is off. */
  def retryFailedPlan(owner: String): RetryFailedPlan
  /** The plan of a mass retry of the owner's failed jobs, which [[OwnerUnit.massRetry]] applies: the owner's target
    * profile, the counts, and the hash of the selection. The selection is [[retryFailedPlan]]'s: the owner's failed
    * jobs of a current revision (the head of a source of the owner's that is not purged) at the owner's target
    * profile, whatever their sources publish. Each selected job has one of two treatments, by the code of its
    * recorded failure: ''renewed'' where that is `annotation-decision-unmatched` ([[UnmatchedDecision.code]]),
    * ''re-queued'' for every other. The counts: `retry`, the counts of [[retryFailedPlan]], whose
    * `eligibleCurrentFailed` is the selection's size; `requeued` and `renewed`, the selected jobs of each treatment,
    * which add up to it; `renewedWindows`, the window counts that the renewed jobs recorded at their failed
    * attempts, added up over those that recorded one (0 where none did); and `renewedWithoutWindowCount`, the
    * renewed jobs that recorded none. The hash binds the owner, the target profile with its epoch, the owner's
    * indexing epoch, and each selected job with its fence and its treatment: a plan made before one of them changed
    * is no longer the selection. The plan is read from one state of the store, the caller's credential among it
    * (`judged`), and writes nothing. Refused as [[retryFailedPlan]] is, for the same causes in the same order. */
  def massRetryPlan(owner: String)(judged: AccountReading => Unit): MassRetryPlan
  /** The plan of a rebuild of the owner's sources at the deployment's preferred profile, which [[OwnerUnit.reindex]]
    * applies. Its selection is of the owner's sources and jobs as they are and of the owner's indexing epoch: a
    * plan made before the owner's indexing was turned off or on is no longer the selection. Refused `unauthorized`
    * for an owner that is not enabled and `forbidden` while the owner's indexing is off. */
  def reindexPlan(owner: String)(judged: AccountReading => Unit): OwnerReindexPreview
  /** The plan of a switch of the owner's target to the deployment's preferred profile, which
    * [[OwnerUnit.profileSwitch]] applies. A store that has no model of the profile switch refuses the call, and
    * answers no plan. */
  def profileSwitchPlan(owner: String)(judged: AccountReading => Unit): OwnerProfileSwitch.Preview
  /** How far the rebuild that the owner's request `request` began has come; `not-found` for a request that began
    * none. */
  def reindexStatus(owner: String,request: UUID)(judged: AccountReading => Unit): ReindexStatusResult
}
object OwnerMutations {
  /** For how long an invitation is open, by the clock of the store that keeps it. */
  val invitationHours = 24
  /** The refusal of a request id that is bound to another digest than the one it is asked with. */
  def bound(stored: String,asked: String): Unit = Check(stored==asked,"conflict","request ID bound to different payload")
  /** The refusal of a read of a receipt that no unit took effect with. */
  def noReceipt: DomainError = DomainError("not-found","receipt not found")
  /** A result as a receipt keeps it: a mint's without the secret of its token. */
  def kept(result: Result): Result = result match {
    case Result.Token(minted) => Result.Token(minted.copy(secret=None))
    case other => other
  }
}

/** A unit of work of one owner that may write ([[OwnerMutations.mutate]]): the account unit of the owner's
  * mutations. Every member takes effect with the unit or not at all. "The owner" is the owner the unit was made for.
  *
  * A membership that a unit adds or removes advances the security epoch in the unit, once for each; a group and an
  * invitation advance none by themselves. The members of one group read each other's sessions. */
trait OwnerUnit extends AccountUnit {
  /** The result of the owner's request `request`, under its receipt ([[OwnerMutations]], ''A request id is bound'').
    * When a result is stored under the id: with `digest`, that result, `replayed`, with the token that the first
    * execution recorded, and `execute` is not run; with another digest the refusal `conflict`. When none is stored:
    * `execute` is run, and its result is stored under the id with `digest` and `token` (the token that executes it;
    * none for a browser's session), without a secret, and answered as `execute` gave it. What `execute` throws is
    * thrown, and nothing is stored. */
  def receipted(request: UUID,digest: String,token: Option[UUID])(execute: => Result): Receipted
  /** Runs `step`, one part of the unit's work, and answers what it returned. When the step throws a failure that
    * `refusal` takes, everything the step wrote in the unit is undone, the unit stays as it was before the step
    * and goes on, and the answer is `refusal`'s for that failure. A step that ends by any other failure ends the
    * unit, and the work lets it: the failure passes out of the work as a failure of the work itself, and nothing of
    * the unit exists. A work that catches such a failure and goes on is outside the port's use: the port promises
    * nothing of what a store then keeps of the step or of the unit, nor that the unit's call answers what that
    * work returned. A step inside a step is a step, and the step around it is part of the work that may name its
    * failure: a failure that a step inside a step did not name passes to the step around it, whose `refusal` may
    * take it; the step around is then undone whole, the step inside with it, and the unit goes on. `refusal`
    * takes what the step's own judgement of the values it read raised; a failure of the store in the step is
    * none, and is not to be taken. What a step took for the unit (a row it shared, a credential it pinned, a
    * group it took by [[held]], an invitation it took by [[invitation]]) is held until the step is undone, and
    * until the unit ends when it is not: a caller that needs such a hold until the unit's end takes it outside
    * a step that can be undone. */
  def attempt[A](step: => A)(refusal: PartialFunction[Throwable,A]): A

  // ---- groups and invitations ----

  /** In how many groups `user` is a member. */
  def memberships(user: String): Int
  /** A new group of the owner with this id and name, the owner its first member. */
  def created(group: UUID,name: String): Unit
  /** Whether the group is the owner's, and the group taken until the unit ends: of this unit and a unit that deletes
    * the group or makes a user a member of it, one takes effect after the other, or one fails with the store's
    * `conflict-with-writer`. Taken inside a step that is undone, it is held until then ([[attempt]]). */
  def held(group: UUID): Boolean
  /** Whether the group is the owner's: a plain check, which holds nothing. */
  def owns(group: UUID): Boolean
  /** How many members the group has. */
  def members(group: UUID): Int
  /** How many invitations to the group are open: not accepted, and their end not passed by the store's clock. */
  def invitations(group: UUID): Int
  /** A new invitation to the group for `target`, open for [[OwnerMutations.invitationHours]] hours from now by the
    * store's clock. */
  def invited(invitation: UUID,group: UUID,target: String): Unit
  /** The group of the invitation `invitation` when it is to the owner and open, and the invitation taken until the
    * unit ends: of two units that take one invitation, one takes effect after the other, or one fails with the
    * store's `conflict-with-writer`. Taken inside a step that is undone, it is held until then ([[attempt]]). None
    * for any other invitation, and for none. */
  def invitation(invitation: UUID): Option[UUID]
  /** The owner a member of the group, as it was when it is one already, and the invitation accepted: no longer
    * open. */
  def accepted(invitation: UUID,group: UUID): Unit
  /** `user` no member of the group; nothing when it was none. */
  def removed(group: UUID,user: String): Unit
  /** The group gone, with its memberships and its invitations. A store may bound this operation by what
    * one unit of its work holds (for MongoDB, documents and index entries); beyond that bound it is refused
    * `unit-too-large` and nothing is written. */
  def deleted(group: UUID): Unit

  // ---- the owner's jobs and sources: each one operation of the archive, in the unit of its receipt ----

  /** The owner's retry of one job: queued again under a new fence, with no attempt charged and a new annotation
    * budget, a completed one as a new run. Refused `unauthorized` for an owner that is not enabled, `unavailable`
    * for an owner whose target profile this deployment does not execute, `forbidden` while the owner's indexing is
    * off, `not-found` for a job that is not of a source of the owner's or whose source is purged, and `conflict` for
    * a job of an older revision than its source's head or of another profile than the owner's target.
    * A store may bound this operation by what one unit of its work holds (for MongoDB, documents and index entries);
    * beyond that bound it is refused `unit-too-large` and nothing is written. */
  def retryJob(job: UUID): Unit
  /** The owner's retry of every failed job of a current revision at the owner's target profile, when `selectionHash`
    * is the hash of that selection now and `targetProfile` the target, as [[OwnerMutations.retryFailedPlan]] names
    * them: the jobs queued again as [[retryJob]] queues one, and the counts the plan would have. Refused `invalid`
    * without `confirm` or with a text that is no hash; as [[retryJob]] for the owner, its target and its indexing;
    * and `conflict` when the selection is another, which is the refusal to [[attempt]]. A store may bound this operation
    * by what one unit of its work holds (for MongoDB, documents and index entries); beyond that bound it is refused
    * `unit-too-large` and nothing is written. */
  def retryFailed(request: UUID,targetProfile: String,selectionHash: String,confirm: Boolean): RetryFailedResult
  /** The owner's mass retry of its failed jobs, when `selectionHash` is the hash of [[OwnerMutations.massRetryPlan]]'s
    * selection now and `targetProfile` the owner's target. Every selected job is queued again as [[retryFailed]]
    * queues one: under a new fence, with no attempt charged and its counts cleared, its retry number advanced, as
    * bulk work that waits from the unit's time. A ''re-queued'' job is otherwise as it was: its run, and the code
    * and the stage of its last failure, stay. A ''renewed'' job has another run and no recorded failure, and is a
    * member of the request's cohort: the cohort of a rebuild ([[reindex]]) that holds the renewed jobs alone, at the
    * owner's target profile and target epoch as they are, neither of which the unit moves. So a renewed job's run
    * takes nothing of another run and nothing of its source's publication: the annotation model decides every
    * window of its revision again. The cohort's progress is [[OwnerMutations.reindexStatus]]'s under `request`,
    * which is `not-found` where no job was renewed. The first publication of a renewed job's source under that
    * target profile and epoch, at the job's revision or a later one, by that job or by another, retires every other
    * generation of the source, once, as the publication of a rebuild's member does; until then nothing of what the
    * source publishes changes. No other job of the owner's is written, and no source. Answers the counts that the
    * plan would have. Refused, in this order: `unauthorized` for an owner that is not enabled; `unavailable` for an
    * owner whose target profile this deployment does not execute; `invalid` without `confirm` or with a text that
    * is no hash; `forbidden` while the owner's indexing is off; and `conflict` when the selection is another, which
    * is the refusal to [[attempt]]. A store may bound this operation by what one unit of its work holds (for MongoDB,
    * documents and index entries), and by the retirement that a renewed job's first publication makes: the earlier
    * publications of the job's source, and the members of the source that wait for that publication beside the
    * job's own. Beyond either bound it is refused `unit-too-large` and nothing is written. Where that publication
    * retires nothing and writes the job's own member alone, it is an ordinary publication's unit with one document
    * more: nothing is reserved for it, and it is checked at its switch as every publication is. */
  def massRetry(request: UUID,targetProfile: String,selectionHash: String,confirm: Boolean): MassRetryResult
  /** The owner's rebuild of its sources at `targetProfile`, when `selectionHash` is the hash of
    * [[OwnerMutations.reindexPlan]]'s selection now: the owner's target moves to the profile at its next epoch,
    * every unfinished job of the owner ends, and a job of each head is queued as the request's cohort. On
    * PostgreSQL and in the in-memory archive a job's row that exists already is written again under another run
    * with its retry number 0, so that a retry that took the job before does not count for its session's class
    * ([[SearchIndex.embeddingProgress]], `pending`); the storages on ClickHouse and on MongoDB answer no such
    * progress, so no reader there is classed by that number. The rebuild of the storage on MongoDB writes such a
    * job again under another run too and keeps its retry number (MongoOwnerReindex.rebuild): no reader can tell
    * today, for that reason and because no configuration selects that storage. Judged in
    * this order: refused `invalid` without `confirm` or with a text that is no hash; `unauthorized` for an owner
    * that is not enabled; a request id that began a rebuild answers that rebuild's outcome again and changes
    * nothing, whatever the owner's indexing is by then, and is refused `conflict` when that rebuild was of another
    * selection; then, for a request id that began none, `forbidden` while the owner's indexing is off, and
    * `conflict` when the selection is another. Either `conflict` is the refusal to [[attempt]]. A store may bound this
    * operation by what one unit of its work holds (for MongoDB, documents and index entries); beyond that bound it is
    * refused `unit-too-large` and nothing is written. */
  def reindex(request: UUID,targetProfile: String,selectionHash: String,confirm: Boolean): OwnerReindexOutcome
  /** The owner's target moved to the profile that `request` names, at its next epoch, when the request's selection
    * is [[OwnerMutations.profileSwitchPlan]]'s now; the owner's unfinished jobs of other profiles end. Refused
    * `conflict` when the selection is another or the target is that profile already, `unavailable` when the two
    * profiles are not of one embedding space. A store that has no model of the profile switch refuses the call,
    * and changes nothing. A store may bound this operation by what one unit of its work holds (for MongoDB, documents
    * and index entries); beyond that bound it is refused `unit-too-large` and nothing is written. */
  def profileSwitch(request: OwnerProfileSwitch.Apply): Unit
  /** The owner's purge of a source: whether `source` is a source of the owner's. If it is, it is purged in the unit:
    * unreadable for every reader and claim, its live upload ended, its revisions, generations and jobs gone
    * ([[StorageMaintenance]] removes afterwards what the store still keeps of their content). If it is none, nothing
    * is written. */
  def purge(source: UUID): Boolean
}
