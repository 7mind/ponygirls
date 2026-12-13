package chronicle

import io.circe.Json
import java.sql.Connection
import java.nio.charset.StandardCharsets.UTF_8

enum IndexPolicy { case ContextAwareProblemsV1 }
type EmbeddingSpaceDescriptor = ponygirls.retrieval.EmbeddingSpace
object EmbeddingSpaceDescriptor {
  def from(config: EmbeddingConfig): EmbeddingSpaceDescriptor =
    ponygirls.retrieval.EmbeddingSpace(config.model,config.revision,config.dimensions,config.sendDimensions,config.queryPrefix,config.documentPrefix,"cosine")
}
final case class IndexProfile(profile: String,policy: IndexPolicy,embedding: EmbeddingSpaceDescriptor,descriptor: Json)
final class IndexProfileCatalog private (val profiles: List[IndexProfile],val preferred: IndexProfile) {
  val knownProfiles: Set[String] = profiles.map(_.profile).toSet
  private[chronicle] def find(profile: String): Option[IndexProfile] = profiles.find(_.profile==profile)
  def resolve(profile: String): IndexProfile = find(profile).getOrElse(throw DomainError("unavailable","retained target profile is not executable by this deployment"))
  def register(c: Connection): Unit = profiles.foreach(IndexProfiles.register(c,_))
}
object IndexProfileCatalog {
  private def annotation(config: Config): Json = {
    val a=config.annotation
    Json.arr(List(a.model,a.revision,a.requestPolicy.identity,a.maxResponseBytes.toString).map(Json.fromString)*)
  }
  def current(config: Config): IndexProfileCatalog = {
    val embedding=EmbeddingSpaceDescriptor.from(config.embedding)
    val descriptor=Json.arr(Json.fromString("index-profile-descriptor-v2"),annotation(config),Json.fromString(ProblemPassages.identity))
    val profile=contextAware(embedding,descriptor)
    new IndexProfileCatalog(List(profile),profile)
  }
  private[chronicle] def contextAware(embedding: EmbeddingSpaceDescriptor,descriptor: Json): IndexProfile =
    IndexProfile(Wire.hash(Json.arr(Json.fromString("context-aware-problems-profile-v2"),Json.fromString(embedding.id),descriptor).noSpaces),IndexPolicy.ContextAwareProblemsV1,embedding,descriptor)
}
final case class OwnerTarget(profile: String,epoch: Long)
object OwnerTargets {
  def enabled(c: Connection,owner: String,lock: Boolean): Unit = {
    val suffix=if(lock) " FOR SHARE" else ""
    Check(Sql.one(c,"SELECT 1 FROM ch_users WHERE id=? AND enabled"+suffix,owner)(_ => true).contains(true),"unauthorized","owner disabled")
  }
  def eligible(c: Connection,owner: String): Option[OwnerTarget] = {
    val active=Sql.one(c,"SELECT 1 FROM ch_users WHERE id=? AND enabled FOR SHARE",owner)(_ => true).contains(true)
    if(!active) None else {
      val target=Sql.one(c,"SELECT profile,epoch FROM ch_owner_targets WHERE owner=? FOR SHARE",owner)(r => OwnerTarget(r.getString(1),r.getLong(2)))
        .getOrElse(throw DomainError("internal","missing owner target profile"))
      IndexProfiles.registered(c,target.profile)
      Some(target)
    }
  }
  def read(c: Connection,owner: String,lock: Boolean): OwnerTarget = {
    if(lock) eligible(c,owner).getOrElse(throw DomainError("unauthorized","owner disabled")) else {
      Sql.one(c,"""SELECT t.profile,t.epoch,p.embedding_space,e.descriptor FROM ch_users u
        LEFT JOIN ch_owner_targets t ON t.owner=u.id LEFT JOIN ch_index_profiles p ON p.profile=t.profile
        LEFT JOIN ch_embedding_spaces e ON e.id=p.embedding_space WHERE u.id=? AND u.enabled""",owner) { r =>
        val profile=Option(r.getString("profile")).getOrElse(throw DomainError("internal","missing owner target profile"))
        val space=Option(r.getString("embedding_space")).getOrElse(throw DomainError("unavailable","index profile has no verified descriptor"))
        IndexProfiles.verifiedSpace(space,Sql.json(r,"descriptor"))
        OwnerTarget(profile,r.getLong("epoch"))
      }.getOrElse(throw DomainError("unauthorized","owner disabled"))
    }
  }

}
object IndexProfiles {
  /** Registry rows of retired policies stay in the database as inert labels of tombstones and old jobs; nothing reads them. */
  private[chronicle] val executablePolicies: String = IndexPolicy.values.map(value=>s"'$value'").mkString(",")
  /** The form in which [[register]] records an embedding space that has no row
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R1): `text`, which its statement names. A
    * space that has a row keeps the form of its row, whatever this answers: one that a release before the unit
    * registered is `piece` by the default of the column (migration 044), and a return to a space finds its form
    * (SV.R22). From the commit of the first start that registers a space so, no release before the unit is started
    * on the database (SV.R23). */
  def registers(space: EmbeddingSpaceDescriptor): StoredVector = StoredVector.Text(space.id,space.dimensions)
  def register(c: Connection,profile: IndexProfile): Unit = {
    Sql.exec(c,"INSERT INTO ch_embedding_spaces(id,descriptor,vector_form) VALUES(?,?::jsonb,'text') ON CONFLICT DO NOTHING",profile.embedding.id,profile.embedding.json.noSpaces)
    Check(Sql.one(c,"SELECT descriptor=?::jsonb FROM ch_embedding_spaces WHERE id=?",profile.embedding.json.noSpaces,profile.embedding.id)(_.getBoolean(1)).contains(true),"config","immutable embedding space descriptor mismatch")
    Sql.exec(c,"INSERT INTO ch_index_profiles(profile,embedding_space,policy,descriptor) VALUES(?,?,?,?::jsonb) ON CONFLICT DO NOTHING",profile.profile,profile.embedding.id,profile.policy.toString,profile.descriptor.noSpaces)
    Check(Sql.one(c,"SELECT embedding_space=? AND policy=? AND descriptor=?::jsonb FROM ch_index_profiles WHERE profile=?",profile.embedding.id,profile.policy.toString,profile.descriptor.noSpaces,profile.profile)(_.getBoolean(1)).contains(true),"config","immutable index profile descriptor mismatch")
  }
  private[chronicle] def verifiedSpace(id: String,json: Json): Unit = {
    try { ponygirls.retrieval.EmbeddingSpace.verified(id,json); () }
    catch { case _: ponygirls.retrieval.RetrievalError => throw DomainError("unavailable","embedding space descriptor is unverified") }
  }
  def registered(c: Connection,profile: String): String =
    Sql.one(c,s"SELECT p.embedding_space,e.descriptor FROM ch_index_profiles p JOIN ch_embedding_spaces e ON e.id=p.embedding_space WHERE p.profile=? AND p.policy IN($executablePolicies)",profile) { r =>
      val id=r.getString(1); verifiedSpace(id,Sql.json(r,"descriptor")); id
    }.getOrElse(throw DomainError("unavailable","index profile has no verified descriptor"))
  private def readSpaceSql(profileColumn: String): String =
    s"SELECT compatible.embedding_space FROM ch_index_profiles compatible WHERE compatible.profile=$profileColumn AND compatible.policy IN($executablePolicies)"
  /** What the index shows a reader of a change of the embedding space
    * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, U7.R19): `unknown`, whether one of the
    * sources that it shows the reader has an owner without a target of a registered profile of an executable policy,
    * or is published under a profile that is none; and the three counts of [[SearchIndex.embeddingProgress]]. */
  final case class Visible(unknown: Boolean,progress: EmbeddingProgress)
  /** What makes a session that is published under another embedding space ''pending'' beside the state of its head's
    * job (the owner's decision of 2026-12-09: a session refuses its readers only while it waits to be embedded again
    * as it stands), over the source `s`, its published generation `g` and the job `j` of its head revision:
    *  - the published generation is of the head revision, so nothing of the session is newer than what is published;
    *  - no retry took the job since a start or a rebuild last queued its row. Every retry advances the row's
    *    `annotation_retry_epoch` (Jobs.retry, RetryFailedJobs, MassRetry), and a start that retargets and an
    *    owner's rebuild set it to 0 on a row that they write again (EmbeddingSpaceChange.retarget, ReindexCohort);
    *    nothing else writes it. */
  private val asItStands = "g.revision=s.revision AND j.annotation_retry_epoch=0"
  /** [[Visible]] for `reader` under the deployment's profile `deployment`, whose embedding space is the configured
    * one: one statement over the sources that the index shows the reader (`archive.indexVisible`), which reads every
    * one of them in every state. A source's job is under way when its owner targets the deployment's profile, the
    * job of its head revision under that profile is Queued or Running, and the source waits to be embedded again as
    * it stands ([[asItStands]]). */
  def visible(c: Connection,reader: String,archive: PostgresArchive,deployment: IndexProfile): Visible = {
    val space=deployment.embedding.id
    Sql.one(c,s"""SELECT coalesce(bool_or(tp.profile IS NULL OR (g.id IS NOT NULL AND gp.profile IS NULL)),false),
      count(*) FILTER (WHERE gp.embedding_space=?),
      count(*) FILTER (WHERE gp.embedding_space<>? AND underway.job IS NOT NULL),
      count(*) FILTER (WHERE gp.embedding_space<>? AND underway.job IS NULL)
      FROM ch_sources s LEFT JOIN ch_owner_targets t ON t.owner=s.owner
      LEFT JOIN ch_index_profiles tp ON tp.profile=t.profile AND tp.policy IN($executablePolicies)
      LEFT JOIN ch_generations g ON g.id=s.published
      LEFT JOIN ch_index_profiles gp ON gp.profile=g.profile AND gp.policy IN($executablePolicies)
      LEFT JOIN LATERAL (SELECT j.id AS job FROM ch_jobs j WHERE gp.embedding_space<>? AND t.profile=?
        AND j.session_id=s.id AND j.revision=s.revision AND j.profile=t.profile AND j.state IN('Queued','Running') AND $asItStands) underway ON true
      WHERE ${archive.indexVisible}""",space,space,space,space,deployment.profile,reader,reader,reader)(r => Visible(r.getBoolean(1),EmbeddingProgress(r.getLong(2),r.getLong(3),r.getLong(4)))).get
  }
  /** What the archive's index holds under the deployment's profile, of the sessions that it shows some reader, in
    * the three classes of [[Visible]]'s counts (U7.R19). `sessions`: the sessions of each class, which for a reader
    * of every session are the three counts of [[SearchIndex.embeddingProgress]]. `pieces`: the pieces of their
    * published generations, which is what Chronicle embeds and what the index's readings of the dashboard's Models
    * view count (the owner's decision Q487). */
  final case class Archive(sessions: EmbeddingProgress,pieces: EmbeddingProgress) {
    /** The index's four numbers of a minute, in pieces: `sources` the pieces of the three classes together,
      * `embedded` and `pending` their classes', and `failed` the class `waiting`, which the view shows apart: the
      * pieces of the sessions that are published under another embedding space and not pending, a session whose job
      * failed and one that waits without a failed job (a newer revision than the published one, a job that a retry
      * took, an owner whose target is another profile) alike. */
    def index: ponygirls.retrieval.IndexState = ponygirls.retrieval.IndexState(pieces.embedded+pieces.pending+pieces.waiting,pieces.embedded,pieces.pending,pieces.waiting)
  }
  private val (classEmbedded,classPending,classWaiting) = ("embedded","pending","waiting")
  /** [[Archive]] under the deployment's profile `deployment`: one statement over the sessions that the index shows
    * some reader (not purged, of an enabled owner whose indexing is on: `archive.indexVisible` without its reader)
    * and that are published under a registered profile of an executable policy. Such a session is `embedded` where
    * that profile is of the deployment's embedding space; `pending` where it is of another one, the owner targets the
    * deployment's profile, the job of the head revision under it is Queued or Running and the session waits to be
    * embedded again as it stands ([[asItStands]]), as in [[visible]];
    * `waiting` otherwise. A session that was never published is in no class, and neither is one published under a
    * profile that is not registered. A generation's pieces are the count that its publication recorded, or its own
    * chunks where it recorded none ([[GenerationRows.pieceCount]]). `indexingDefaultEnabled`: the deployment's
    * default of an owner's indexing choice. */
  def archive(c: Connection,indexingDefaultEnabled: Boolean,deployment: IndexProfile): Archive = {
    val space=deployment.embedding.id
    val classes=Sql.rows(c,s"""WITH o AS MATERIALIZED (SELECT u.id,t.profile AS target FROM ch_users u LEFT JOIN ch_owner_targets t ON t.owner=u.id
        WHERE u.enabled AND ${ChronicleIndexing.allowsOwnerSql(indexingDefaultEnabled,"u.id")})
      SELECT x.standing,count(*),coalesce(sum(x.pieces),0)
      FROM (SELECT CASE WHEN gp.embedding_space=? THEN '$classEmbedded' WHEN underway.job IS NOT NULL THEN '$classPending' ELSE '$classWaiting' END AS standing,
          coalesce(l.pieces,(SELECT count(*) FROM ch_chunks ch WHERE ch.generation=g.id)) AS pieces
        FROM ch_sources s JOIN o ON o.id=s.owner JOIN ch_generations g ON g.id=s.published
        JOIN ch_index_profiles gp ON gp.profile=g.profile AND gp.policy IN($executablePolicies)
        LEFT JOIN ch_generation_lineage l ON l.generation=g.id
        LEFT JOIN LATERAL (SELECT j.id AS job FROM ch_jobs j WHERE gp.embedding_space<>? AND o.target=?
          AND j.session_id=s.id AND j.revision=s.revision AND j.profile=o.target AND j.state IN('Queued','Running') AND $asItStands) underway ON true
        WHERE NOT s.tombstone) x GROUP BY x.standing""",space,space,deployment.profile)(r => r.getString(1) -> (r.getLong(2),r.getLong(3))).toMap
    def counted(of: ((Long,Long)) => Long): EmbeddingProgress = {
      def in(name: String): Long = classes.get(name).fold(0L)(of)
      EmbeddingProgress(in(classEmbedded),in(classPending),in(classWaiting))
    }
    Archive(counted(_._1),counted(_._2))
  }
  /** Whether a session of the archive is pending under `deployment` ([[archive]]'s class, U7.R19): the state in which
    * a reader of every session is refused a search by meaning ([[semantic]]), and in which the Models view of a
    * process whose identity is not held says that the archive is being embedded again ([[ServingModels]]). One
    * statement from the unfinished jobs of the deployment's profile, which ends at the first pending session and
    * reads every one of those jobs where no session is pending. A retry does not make it true again: the session of
    * a retried job waits ([[asItStands]]). A start that retargets and an owner's rebuild do, for the sessions whose
    * jobs they queue and that are published at their head under another embedding space. */
  def rebuilding(c: Connection,indexingDefaultEnabled: Boolean,deployment: IndexProfile): Boolean =
    Sql.one(c,s"""SELECT EXISTS(SELECT 1 FROM ch_jobs j JOIN ch_sources s ON s.id=j.session_id AND s.revision=j.revision AND NOT s.tombstone
      JOIN ch_users u ON u.id=s.owner AND u.enabled JOIN ch_owner_targets t ON t.owner=s.owner AND t.profile=j.profile
      JOIN ch_generations g ON g.id=s.published JOIN ch_index_profiles gp ON gp.profile=g.profile AND gp.policy IN($executablePolicies)
      WHERE j.state IN('Queued','Running') AND j.profile=? AND gp.embedding_space<>? AND $asItStands AND ${ChronicleIndexing.allowsOwnerSql(indexingDefaultEnabled,"s.owner")})""",
      deployment.profile,deployment.embedding.id)(_.getBoolean(1)).get
  /** What a semantic leg needs of the reader and of what the index shows it, checked; and the stored form of the
    * vectors of the configured embedding space, read from the space's row by the statement that verifies its
    * descriptor (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, section 17, A1): the leg's statements
    * are built by it. */
  def semantic(c: Connection,reader: String,archive: PostgresArchive,deployment: IndexProfile,materialization: ReadMaterialization=ReadMaterialization.unrestricted): StoredVector = {
    val embedding=deployment.embedding
    // A reader may search someone else's eligible index without having an eligible indexing target of their own.
    val ownIndexing=Sql.one(c,s"SELECT ${archive.ownerIndexingAllowed("u.id")} FROM ch_users u WHERE u.id=? AND u.enabled",reader)(_.getBoolean(1))
      .getOrElse(throw DomainError("unauthorized","owner disabled"))
    if(ownIndexing) {
      val guard=ReadSources.Query("SELECT t.profile,t.epoch,p.embedding_space,e.descriptor FROM ch_owner_targets t LEFT JOIN ch_index_profiles p ON p.profile=t.profile LEFT JOIN ch_embedding_spaces e ON e.id=p.embedding_space WHERE t.owner=?",List(reader))
      materialization.admit(ReadSources.bytes(c,guard))
      OwnerTargets.read(c,reader,false)
    }
    verifiedSpace(embedding.id,embedding.json)
    val stored=StoredVector.ofDescribed(c,embedding.id,embedding.json.noSpaces).getOrElse(throw DomainError("unavailable","configured embedding space descriptor is unavailable"))
    val shown=visible(c,reader,archive,deployment)
    Check(!shown.unknown,"unavailable","visible publications or owner targets have an unknown or incompatible embedding profile")
    Check(shown.progress.pending==0,"embedding-change",Application.embeddingChange(shown.progress.embedded,shown.progress.pending))
    stored
  }
  /** OFFSET 0 keeps this a per-row filter: pulled up into a join, an underestimated number of profiles on the configured
    * space can make a full chunk scan the repeated inner side of a nested loop. */
  def compatibleSql(profileColumn: String): String = s"EXISTS(${readSpaceSql(profileColumn)} AND compatible.embedding_space=? OFFSET 0)"
}
