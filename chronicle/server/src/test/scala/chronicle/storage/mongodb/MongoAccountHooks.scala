package chronicle.storage.mongodb

import chronicle.*
import com.mongodb.client.model.Filters
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.{Doc, Query, Stored}

trait MongoAccountHooks {
  protected def storage: MongoStorage
  // Budget callbacks run a change beside an open snapshot, not inside that snapshot's runtime unit.
  protected def besideRead: MongoStorage
  def config: Config
  def accounts: AccountUnits = storage.accounts
  def mutations: OwnerMutations = storage.mutations
  def reindex: OwnerReindex = storage.reindex
  def auth(declared: Config): Auth = auth(declared, new JobBudget(JobLimits.production, storage.accountClock))
  def auth(declared: Config, jobs: JobBudget): Auth = Auth.over(accounts, mutations, declared, jobs, storage.accountClock)
  def receipts(owner: String): Int = storage.reading(view => Math.toIntExact(MutationReceipts.count(view, owner)))
  def share(owner: String, reader: String): Unit = MongoAccountHooks.sharing(storage, owner, reader, enabled = true)
  def revokeSharing(owner: String, reader: String): Unit = MongoAccountHooks.sharing(besideRead, owner, reader, enabled = false)
  def revokeAllSharing(): Unit = storage.writing { view =>
    val removed = Sharing.members.in(view).deleteAll(Doc())
    Epochs.secure(view, Math.toIntExact(removed))
  }
  def endInvitation(invitation: UUID): Unit = storage.writing { view =>
    Check(Sharing.invites.in(view).update(Filters.eq("_id", invitation.toString), Doc("$set" -> Doc("expires" -> Doc.instant(view.now)))), "test", "no such invitation")
  }
  def chooseIndexing(owner: String, on: Boolean): Unit = besideRead.accounts.write { unit =>
    unit.accounts.indexing(IndexingService.Chronicle, config.indexingPolicy).setChoice(owner, if (on) IndexingChoice.Enable else IndexingChoice.Disable)
    ()
  }
  def indexing(owner: String, allowed: Boolean, epoch: Long): Unit = storage.writing { unit =>
    val preferences = MongoAccounts.preferenceDocuments(IndexingService.Chronicle, config.indexingPolicy)
    unit.in(preferences.collection).put(Doc("_id" -> Doc.text(preferences.prefix + preferences.key(owner)), "choice" -> Doc.flag(allowed),
      "override" -> Doc.optional(Option.empty[Boolean])(Doc.flag), "epoch" -> Doc.long(epoch)))
  }
  def retry(job: UUID): Unit = {
    val owner = storage.reading(view => JobDocs.get(view, job).getOrElse(throw DomainError("test", "no such job")).owner)
    mutations.mutate(owner)(_.retryJob(job))
  }
  def retryFailed(owner: String): Long = {
    val plan = mutations.retryFailedPlan(owner)
    mutations.mutate(owner)(_.retryFailed(UUID.randomUUID(), plan.targetProfile, plan.selectionHash, true)).retried
  }
  def purge(id: UUID): Unit = MongoAccountHooks.purge(storage, id)
  /** The epochs that the store still keeps content of: those of the revisions that remain and those of the heads, pieces
    * and raw strides that remain, whatever has gone of the revisions that named them. */
  def leftBehind(source: UUID): Int = storage.reading { view =>
    val range = Query(Keys.under(Keys.id(source)))
    val named = Revisions.collection.in(view).all(range.projected(ContentRows.only("base")))
      .map(row => Keys.number(Stored(Revisions.collection.name, row).int("base")))
    val kept = Vector(Heads.collection, Pieces.collection, RawStrides.collection).flatMap { collection =>
      collection.in(view).all(range.projected(ContentRows.keyAlone)).map(row => Stored(collection.name, row).id.split(Keys.Separator)(1))
    }
    (named ++ kept).distinct.size
  }
  def arriving[A](unit: => A): Arrival[A] = {
    val (thread, task) = UploadHooks.started("mongo-store-arriving")(unit)
    def waiting: Boolean = thread.getStackTrace.exists(frame =>
      frame.getClassName == "ponygirls.mongodb.Gate" && frame.getMethodName == "run") &&
      thread.getState == Thread.State.TIMED_WAITING
    Check(UploadHooks.await(waiting || task.isDone) && waiting, "test", "the arriving unit does not wait for the unit in flight")
    new Arrival(task)
  }
}

private[mongodb] object MongoAccountHooks {
  def sharing(storage: MongoStorage, owner: String, reader: String, enabled: Boolean): Unit = {
    val group = UUID.nameUUIDFromBytes(Json.arr(Json.fromString(owner), Json.fromString(reader)).noSpaces.getBytes(UTF_8))
    if (enabled) storage.writing { unit =>
      var memberships = 0
      if (Sharing.group(unit, group).isEmpty) Sharing.create(unit, group, owner, "synthetic")
      Vector(owner, reader).distinct.filterNot(Sharing.isMember(unit, group, _)).foreach { member =>
        Sharing.add(unit, group, member)
        memberships += 1
      }
      Epochs.secure(unit, memberships)
    } else storage.mutations.mutate(owner)(_.removed(group, reader))
  }
  def purge(storage: MongoStorage, id: UUID): Unit = {
    val owner = storage.reading(view => Sources.get(view, id).getOrElse(throw DomainError("test", "no such source")).owner)
    Check(storage.mutations.mutate(owner)(_.purge(id)), "test", "no such source")
  }
}
