package chronicle

import chronicle.api.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID

/** PostgreSQL through the production adapters, on the database the runner owns (CHRONICLE_TEST_JDBC). The SQL a case needs
  * beside the ports to arrange or observe state is in this file, not in the suites. */
object PostgresAdapter extends StoreAdapter {
  /** Chronicle's convention for a missing database: outside the runners a PostgreSQL case is skipped, explicitly; the
    * runners set CHRONICLE_REQUIRE_POSTGRES, under which it fails. */
  def required(): Unit = if(!sys.env.contains("CHRONICLE_TEST_JDBC")) {
    Check(!sys.env.contains("CHRONICLE_REQUIRE_POSTGRES"),"test","PostgreSQL required")
    munit.Assertions.assume(false,"PostgreSQL explicitly skipped: use scripts/test-postgres.sh")
  }
  /** Empties a started database of what earlier cases and suites left, so that no suite depends on the one before it:
    * sources, epochs, uploads, ingest receipts, rebuild requests, sharing groups, sessions, tokens, mutation receipts and
    * collector reports, with every table that references one of them (CASCADE: revisions, jobs and their checkpoints and
    * annotation ledger, generations and what they publish, members and invitations); the owners' indexing choices; and
    * every owner target, set to `config`'s profile at epoch 0. What a start writes alike for every case stays: users,
    * profiles and spaces, the schema ledger, and the security epoch, which only grows. A configured static token goes
    * with the tokens; a case that needs one starts the database again. */
  def empty(db: Database,config: Config): Unit = db.transaction { c =>
    Sql.exec(c,"TRUNCATE ch_sources,ch_epochs,ch_uploads,ch_ingest_receipts,ch_reindex_requests,ch_groups,ch_sessions,ch_tokens,ch_mutations,ch_collector_progress CASCADE")
    Sql.exec(c,"DELETE FROM ponygirls_indexing_preferences WHERE service='chronicle'")
    Sql.exec(c,"UPDATE ch_owner_targets SET profile=?,epoch=0",config.profile); ()
  }
  /** The database started with `config` and emptied, for one case; its pool is closed afterwards. */
  def database(config: Config)(run: PostgresStore => Unit): Unit = {
    required()
    val catalog=IndexProfileCatalog.current(config); val db=new Database(config,catalog)
    try { db.initialize(); empty(db,config); run(new PostgresStore(config,catalog,db)) } finally db.close()
  }
  def store(config: Config)(run: ContractStore => Unit): Unit = database(config)(run)
  /** The stored head revision, through the archive's authorization. */
  def headSnapshot(archive: PostgresArchive,reader: String,id: UUID): IngestRequest = archive.db.transaction { c =>
    archive.authorized(c,reader,id)
    val revision=Sql.one(c,"SELECT revision FROM ch_sources WHERE id=?",id)(_.getInt(1)).get
    RevisionContent.request(c,RevisionContent.resolve(c,id,revision).get)
  }
}
extension (archive: PostgresArchive) {
  /** The head revision as it was stored (no production read materializes a whole revision). */
  def headSnapshot(reader: String,id: UUID): IngestRequest = PostgresAdapter.headSnapshot(archive,reader,id)
}
/** One emptied database for one case. `db` and `postgres` are for the cases that only PostgreSQL has. */
final class PostgresStore(val config: Config,val catalog: IndexProfileCatalog,val db: Database) extends ContractStore {
  val postgres: PostgresArchive = new PostgresArchive(db,config)
  def archive: SessionArchive & PassageReader & MessageSearchReader & ContextReader = postgres
  def opened(): SessionArchive = new PostgresArchive(db,config)
  val reindex: OwnerReindex = new PostgresOwnerReindex(db)
  val collectors: CollectorProgressStore = new PostgresCollectorProgressStore(db)
  /** Sharing is membership of one group: a group of its own for each pair. */
  private def group(owner: String,reader: String): UUID = UUID.nameUUIDFromBytes(Json.arr(Json.fromString(owner),Json.fromString(reader)).noSpaces.getBytes(UTF_8))
  def share(owner: String,reader: String): Unit = db.transaction { c =>
    Sql.exec(c,"INSERT INTO ch_groups VALUES(?,?,'synthetic') ON CONFLICT DO NOTHING",group(owner,reader),owner)
    Sql.exec(c,"INSERT INTO ch_members VALUES(?,?),(?,?) ON CONFLICT DO NOTHING",group(owner,reader),owner,group(owner,reader),reader); ()
  }
  def revokeSharing(owner: String,reader: String): Unit = db.transaction { c => Sql.exec(c,"DELETE FROM ch_members WHERE group_id=? AND user_id=?",group(owner,reader),reader); () }
  def disable(user: String): Unit = db.transaction { c => Sql.exec(c,"UPDATE ch_users SET enabled=false WHERE id=?",user); () }
  def expire(claim: Claim): Unit = db.transaction { c => Sql.exec(c,"UPDATE ch_jobs SET lease_until=clock_timestamp()-interval '1 second' WHERE id=?",claim.jobId); () }
  def retry(job: UUID): Unit = db.transaction { c =>
    Jobs.retry(c,Sql.one(c,"SELECT s.owner FROM ch_jobs j JOIN ch_sources s ON s.id=j.session_id WHERE j.id=?",job)(_.getString(1)).get,job)
  }
  def retarget(owner: String,profile: String): Unit = db.transaction { c => Sql.exec(c,"UPDATE ch_owner_targets SET profile=?,epoch=epoch+1 WHERE owner=?",profile,owner); () }
  /** The mutation the dashboard sends, in a browser session of the source's owner (the password of Fixtures.config's users). */
  def purge(id: UUID): Unit = {
    val owner=db.transaction(c => Sql.one(c,"SELECT owner FROM ch_sources WHERE id=?",id)(_.getString(1)).get)
    val auth=new Auth(db,config); val identity=auth.browser(Fixtures.signIn(auth,LoginRequest(config.users.find(_.id==owner).get.login,"synthetic"))._2)
    auth.mutate(identity,ClientEnvelope(UUID.randomUUID(),Operation.Purge(id))); ()
  }
  def retire(generation: UUID): Unit = db.transaction { c => Sql.exec(c,"UPDATE ch_generations SET retired=true WHERE id=?",generation); () }
  def leftover(generation: UUID)(body: => Unit): Unit = Fixtures.leftover(db,generation)(body)
  def headSnapshot(reader: String,id: UUID): IngestRequest = PostgresAdapter.headSnapshot(postgres,reader,id)
  def chunks(reader: String,id: UUID,view: ContentView): ChunksResult = postgres.pageChunks(reader,id,0,100,Some(view))
  def raw(reader: String,id: UUID,revision: Int): RawResult = postgres.raw(reader,id,Some(revision))
  def failureStage(job: UUID): Option[IndexingStage] = db.transaction(c => Sql.one(c,"SELECT failure_stage FROM ch_jobs WHERE id=?",job)(r => Option(r.getString(1)).map(IndexingStage.valueOf)).flatten)
  def acceptedParts(job: UUID,stage: IndexingStage): Int = db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_index_checkpoints WHERE job_id=? AND stage=?",job,stage.toString)(_.getInt(1)).get)
  def evidence(job: UUID): WorkerEvidence = db.transaction { c =>
    val claims=Sql.one(c,"SELECT attempts FROM ch_jobs WHERE id=?",job)(_.getInt(1)).get
    Sql.one(c,"SELECT count(*),count(rejection_reason) FROM ch_annotation_attempts WHERE job_id=?",job)(r => WorkerEvidence(claims,r.getInt(1),r.getInt(2))).get
  }
}
