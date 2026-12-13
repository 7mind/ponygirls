package chronicle

import chronicle.api.*
import AccountAdmission.Fact
import java.sql.Connection
import java.util.UUID

/** [[OwnerMutations]] on PostgreSQL, over the account units of the same database ([[PostgresAccountUnits]]): a unit
  * is one transaction of `db`, and its view is the account unit of that transaction with the owner's part. The
  * receipts are `ch_mutations`, the groups `ch_groups` with `ch_members` and `ch_invites`; the operations on the
  * owner's jobs and sources are those of RetryFailedJobs, MassRetry, OwnerReindex (ReindexCohort), OwnerProfileSwitch
  * and Jobs.retry on the unit's connection, and the purge's statements.
  *
  * How the port's guarantees are kept here. [[mutate]] takes the owner's mutation mutex as the first lock of
  * its transaction: the advisory lock of the transaction under the key `mutation:<owner>`, the one
  * [[AccountUnit.mutex]] takes, so the later of two units of one owner waits for the earlier one's end. A
  * transaction commits or leaves nothing. A step that the work attempts runs behind a savepoint of the transaction:
  * a refusal that the work named rolls back to it, which undoes what the step wrote and leaves the transaction open,
  * and the savepoint is released either way. A group taken for the unit is `FOR UPDATE` on its row, an invitation
  * taken `FOR UPDATE` on its own. The security epoch is advanced by the triggers of migration 009 on `ch_members`,
  * for each row a unit inserts or deletes, the rows that go with their group among them. An invitation's end is the
  * database's `now()`, the time its transaction began, plus 24 hours ([[OwnerMutations.invitationHours]]), and it
  * is open while that end is later than the `now()` of the transaction that asks. A wait that outlasts the pool's
  * lock timeout fails the transaction, which then leaves nothing; PostgreSQL refuses no unit for another writer.
  *
  * The units that only read are transactions too. [[groups]] and [[receipt]] run under read committed: each of
  * their statements reads the state at its own start. The four plans and the status run under REPEATABLE READ, so
  * that every statement of one reads the state at its first, the caller's re-check among them; the mass retry's
  * plan and the profile switch's in a transaction that is read only as well.
  *
  * Membership and purge intents are flushed to both search namespaces after the legacy locks and receipt,
  * in the same transaction. A rolled-back savepoint drops the intents it queued. */
final class PostgresOwnerMutations private[chronicle](units: PostgresAccountUnits,files: Option[PostgresFileWrites.External]) extends OwnerMutations {
  def this(units: PostgresAccountUnits) = this(units,None)
  private val db=units.db
  def mutate[A](owner: String)(work: OwnerUnit => A): A = units.writeOwner { (c,pending) =>
    val unit=new PostgresOwnerMutations.Owning(c,owner,db,pending,files)
    unit.mutex(owner)
    work(unit)
  }
  def groups(user: String): GroupsResult = db.transaction { c =>
    val gs = Sql.rows(c,"SELECT g.* FROM ch_groups g JOIN ch_members m ON m.group_id=g.id WHERE m.user_id=? ORDER BY g.id LIMIT 100",user) { r => val id = r.getObject("id",classOf[UUID]); GroupInfo(id,r.getString("name"),r.getString("owner"),Sql.rows(c,"SELECT user_id FROM ch_members WHERE group_id=? ORDER BY user_id LIMIT 100",id)(_.getString(1))) }
    val invites = Sql.rows(c,"SELECT id,group_id,target,expires FROM ch_invites WHERE target=? AND NOT accepted AND expires>now() ORDER BY id LIMIT 100",user)(r => InviteInfo(r.getObject(1,classOf[UUID]),r.getObject(2,classOf[UUID]),r.getString(3),r.getTimestamp(4).toInstant.toString))
    GroupsResult(gs,invites)
  }
  def receipt(owner: String,request: UUID): Result =
    db.transaction(c => Sql.one(c,"SELECT result FROM ch_mutations WHERE owner=? AND request_id=?",owner,request)(r => Wire.decode(Result.codecJson,Sql.json(r,"result"))).getOrElse(throw OwnerMutations.noReceipt))
  def retryFailedPlan(owner: String): RetryFailedPlan = db.transaction { c =>
    c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
    db.profiles.resolve(OwnerTargets.read(c,owner,false).profile)
    RetryFailedJobs.preview(c,owner,db.indexingDefaultEnabled)
  }
  def massRetryPlan(owner: String)(judged: AccountReading => Unit): MassRetryPlan = db.transaction { c =>
    c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
    c.setReadOnly(true)
    judged(units.reading(c))
    db.profiles.resolve(OwnerTargets.read(c,owner,false).profile)
    MassRetry.preview(c,owner,db.indexingDefaultEnabled)
  }
  def reindexPlan(owner: String)(judged: AccountReading => Unit): OwnerReindexPreview = db.transaction { c =>
    c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
    judged(units.reading(c))
    OwnerReindex.preview(c,owner,db.profiles,db.indexingDefaultEnabled)
  }
  def profileSwitchPlan(owner: String)(judged: AccountReading => Unit): OwnerProfileSwitch.Preview = db.transaction { c =>
    c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
    c.setReadOnly(true)
    judged(units.reading(c))
    OwnerProfileSwitch.preview(c,owner,db.profiles)
  }
  def reindexStatus(owner: String,request: UUID)(judged: AccountReading => Unit): ReindexStatusResult = db.transaction { c =>
    c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
    judged(units.reading(c))
    ReindexCohort.status(c,owner,request)
  }
}
private object PostgresOwnerMutations {
  /** The unit of a transaction of one owner's mutations: the account unit of the transaction
    * (PostgresAccountUnits.Joined) with the owner's part. */
  final class Owning(c: Connection,owner: String,db: Database,pending: PiecesPurge.Pending,files: Option[PostgresFileWrites.External])
    extends PostgresAccountUnits.Joined(c,db.profiles.preferred.profile,pending.add) with OwnerUnit {
    def this(c: Connection,owner: String,db: Database,pending: PiecesPurge.Pending) = this(c,owner,db,pending,None)
    /** The caller has the owner's mutation mutex: a request id cannot be bound by two units at once. */
    def receipted(request: UUID,digest: String,token: Option[UUID])(execute: => Result): Receipted =
      Sql.one(c,"SELECT digest,result,token FROM ch_mutations WHERE owner=? AND request_id=?",owner,request) { r => OwnerMutations.bound(r.getString(1),digest); Receipted(Wire.decode(Result.codecJson,Sql.json(r,"result")),true,Option(r.getObject("token",classOf[UUID]))) } match {
        case Some(replayed) => replayed
        case None =>
          val response = execute
          val stored = Wire.encode(Result.codecJson,OwnerMutations.kept(response)).noSpaces
          token match {
            case Some(actor) => Sql.exec(c,"INSERT INTO ch_mutations(owner,request_id,digest,result,token) VALUES(?,?,?,?::jsonb,?)",owner,request,digest,stored,actor)
            case None => Sql.exec(c,"INSERT INTO ch_mutations VALUES(?,?,?,?::jsonb)",owner,request,digest,stored)
          }
          Receipted(response,false,token)
      }
    /** A savepoint of the transaction around the step: rolled back to for a refusal the work named, released either
      * way. Any other failure leaves it as it is, with the transaction that then ends. */
    def attempt[A](step: => A)(refusal: PartialFunction[Throwable,A]): A = {
      val checkpoint=pending.checkpoint
      val savepoint=c.setSavepoint()
      val result=try step catch {
        case failure: Throwable if refusal.isDefinedAt(failure) =>
          c.rollback(savepoint)
          pending.rollback(checkpoint)
          refusal(failure)
      }
      c.releaseSavepoint(savepoint)
      result
    }
    def memberships(user: String): Int = Sql.one(c,"SELECT count(*) FROM ch_members WHERE user_id=?",user)(_.getInt(1)).get
    def created(group: UUID,name: String): Unit = {
      Sql.exec(c,"INSERT INTO ch_groups VALUES(?,?,?)",group,owner,name)
      Sql.exec(c,"INSERT INTO ch_members VALUES(?,?)",group,owner)
      pending.add(Fact.Membership(owner,group,true))
    }
    def held(group: UUID): Boolean = Sql.one(c,"SELECT 1 FROM ch_groups WHERE id=? AND owner=? FOR UPDATE",group,owner)(_ => true).contains(true)
    def owns(group: UUID): Boolean = Sql.one(c,"SELECT 1 FROM ch_groups WHERE id=? AND owner=?",group,owner)(_ => true).contains(true)
    def members(group: UUID): Int = Sql.one(c,"SELECT count(*) FROM ch_members WHERE group_id=?",group)(_.getInt(1)).get
    def invitations(group: UUID): Int = Sql.one(c,"SELECT count(*) FROM ch_invites WHERE group_id=? AND NOT accepted AND expires>now()",group)(_.getInt(1)).get
    def invited(invitation: UUID,group: UUID,target: String): Unit = { Sql.exec(c,"INSERT INTO ch_invites(id,group_id,target,expires) VALUES(?,?,?,now()+interval '24 hours')",invitation,group,target); () }
    def invitation(invitation: UUID): Option[UUID] =
      Sql.one(c,"SELECT group_id FROM ch_invites WHERE id=? AND target=? AND NOT accepted AND expires>now() FOR UPDATE",invitation,owner)(_.getObject(1,classOf[UUID]))
    def accepted(invitation: UUID,group: UUID): Unit = {
      val added=Sql.exec(c,"INSERT INTO ch_members VALUES(?,?) ON CONFLICT DO NOTHING",group,owner)==1
      Sql.exec(c,"UPDATE ch_invites SET accepted=true WHERE id=?",invitation)
      if(added) pending.add(Fact.Membership(owner,group,true))
    }
    def removed(group: UUID,user: String): Unit = {
      if(Sql.exec(c,"DELETE FROM ch_members WHERE group_id=? AND user_id=?",group,user)==1)
        pending.add(Fact.Membership(user,group,false))
    }
    def deleted(group: UUID): Unit = {
      // Auth already holds the group; take the same exclusion for callers of the bare owner view too.
      // New FK memberships cannot enter under this hold. Keep the existing cascade and its lock order;
      // a leave that wins a member row after this read can only repeat the same idempotent removal.
      if(Sql.one(c,"SELECT 1 FROM ch_groups WHERE id=? FOR UPDATE",group)(_ => true).nonEmpty) {
        val gone=Sql.rows(c,"SELECT user_id FROM ch_members WHERE group_id=?",group)(_.getString(1))
        Sql.exec(c,"DELETE FROM ch_groups WHERE id=?",group)
        gone.foreach(user => pending.add(Fact.Membership(user,group,false)))
      }
    }
    def retryJob(job: UUID): Unit = {
      db.profiles.resolve(OwnerTargets.read(c,owner,true).profile)
      Jobs.retry(c,owner,job,db.indexingDefaultEnabled)
    }
    def retryFailed(request: UUID,targetProfile: String,selectionHash: String,confirm: Boolean): RetryFailedResult = {
      db.profiles.resolve(OwnerTargets.read(c,owner,true).profile)
      RetryFailedJobs(c,owner,request,targetProfile,selectionHash,confirm,db.indexingDefaultEnabled)
    }
    def massRetry(request: UUID,targetProfile: String,selectionHash: String,confirm: Boolean): MassRetryResult = {
      db.profiles.resolve(OwnerTargets.read(c,owner,true).profile)
      MassRetry(c,owner,request,targetProfile,selectionHash,confirm,db.indexingDefaultEnabled)
    }
    def reindex(request: UUID,targetProfile: String,selectionHash: String,confirm: Boolean): OwnerReindexOutcome =
      OwnerReindex(c,owner,request,targetProfile,selectionHash,confirm,db.profiles,db.indexingDefaultEnabled)
    def profileSwitch(request: OwnerProfileSwitch.Apply): Unit = OwnerProfileSwitch(c,owner,request,db.profiles)
    def purge(source: UUID): Boolean = {
      val selected=PostgresFileWrites.binding(files)
      val rootArg=files.map(_.tag).toList
      def matches(column: String): String = files.fold(s"$column IS NULL")(_ => s"$column IS NOT DISTINCT FROM decode(?,'hex')")
      // Keep the first locks in the original order: attempt (wait for any part or commit), then source.
      // The independent inventory binds a published source even after its revisions are deleted. The abort
      // itself selects only the authorized source and attempt of that binding; no prior revision lock is needed.
      Sql.exec(c,s"""UPDATE ch_uploads SET phase='Aborted',failure=?,terminal_at=clock_timestamp() WHERE owner=? AND source_key=(
        SELECT s.source_key FROM ch_sources s LEFT JOIN ch_file_sources f ON f.source=s.id
        WHERE s.id=? AND s.owner=? AND ${matches("f.binding")}) AND phase='Open' AND ${matches("files_binding")}""",
        (Seq[Sql.Param](Uploads.purged,owner,source,owner) ++ rootArg ++ rootArg)*)
      val authorized=Sql.one(c,"""SELECT f.binding,u.id,u.files_binding FROM ch_sources s
        LEFT JOIN ch_file_sources f ON f.source=s.id
        LEFT JOIN ch_uploads u ON u.owner=s.owner AND u.source_key=s.source_key AND u.phase='Open'
        WHERE s.id=? AND s.owner=?""",source,owner) { r =>
        PostgresFileRows.requireBinding(PostgresFileRows.decodeBinding(r.getBytes(1)),selected)
        if(r.getObject(2)!=null) PostgresFileRows.requireBinding(PostgresFileRows.decodeBinding(r.getBytes(3)),selected)
      }.nonEmpty
      authorized && Sql.exec(c,"UPDATE ch_sources SET tombstone=true,published=NULL WHERE id=? AND owner=?",source,owner)==1 && {
        Sql.exec(c,"DELETE FROM ch_chunks WHERE generation IN(SELECT id FROM ch_generations WHERE session_id=?)",source); Sql.exec(c,"DELETE FROM ch_generations WHERE session_id=?",source); Sql.exec(c,"DELETE FROM ch_jobs WHERE session_id=?",source); Sql.exec(c,"DELETE FROM ch_revisions WHERE session_id=?",source)
        pending.purge(source)
        true
      }
    }
  }
}
