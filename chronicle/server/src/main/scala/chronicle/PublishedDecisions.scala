package chronicle

import io.circe.Json
import java.sql.Connection
import java.util.UUID

/** Which stored decision is a decision for a window's input, where a run reads the accepted work of another run
  * across the profiles of its annotation identity
  * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, U7.R10 to U7.R12). A profile's ''annotation
  * identity'' is its policy and its descriptor: two registered profiles of one annotation identity differ in the
  * embedding space and in nothing else, so they ask the same annotation model the same request for the same window.
  *
  * The rule is apart from [[IndexCheckpoints]]'s own reads on purpose. Where no second embedding space of a claim's
  * annotation identity is registered ([[secondSpace]]), a run reads and records accepted work as the release before
  * this rule did (`IndexCheckpoints.read`, `reuse`), and of this module that one question alone is asked. Where one
  * is registered, phase W's read of a window's decision is this module's ([[read]]): the published generation's
  * chain, what a run holds for an input, the runs that a run continues, the lookup by content hash over the
  * profiles of the annotation identity, and their order. */
private[chronicle] object PublishedDecisions {
  /** Whether a profile of `profile`'s policy and descriptor is registered on another embedding space than `profile`'s:
    * a second distinct space of its annotation identity. A second profile of the same policy and descriptor on the
    * same space is none. A profile that is not registered has none. */
  def secondSpace(c: Connection,profile: String): Boolean =
    Sql.one(c,"""SELECT 1 FROM ch_index_profiles own JOIN ch_index_profiles other ON other.policy=own.policy AND other.descriptor=own.descriptor
      AND other.embedding_space<>own.embedding_space WHERE own.profile=? LIMIT 1""",profile)(_ => true).nonEmpty
  /** A stored decision as a read names it: the row of ch_index_checkpoints of stage Annotation and part 0 at the
    * window `window` of the run `run` of the job `job`, with the input hash it was stored with. A read that follows a
    * reference makes one through [[decision]], from the coordinates that the reference names. */
  final case class Stored(job: UUID,run: UUID,window: Int,inputHash: String)
  /** The decision at the coordinates that a reference names, when they are a decision's: of stage Annotation and at
    * part 0. Accepted work at any other coordinates is no decision, whatever input hash it was stored with: the input
    * hash holds the run, the profile, the revision, the algorithm and the input, and neither the stage nor the part
    * (`IndexCheckpoints.key`), so the hash alone does not tell a decision from other work that was stored for the same
    * input. The schema lets a reference name any part of its own stage (migration 027); no run stores annotation work
    * at another part than 0 (`IndexCheckpoints.annotation`). */
  def decision(job: UUID,run: UUID,stage: String,window: Int,part: Int,inputHash: String): Option[Stored] =
    Option.when(stage==IndexingStage.Annotation.toString && part==0)(Stored(job,run,window,inputHash))
  /** The input hash that the run `run` of a job of `profile`, whose revision has the binding id `binding` and the
    * snapshot digest `digest`, computed for a window's `input`, if it ever met it: `IndexCheckpoints.annotation`'s
    * input hash with these values in the place of a claim's. */
  def inputHash(run: UUID,profile: String,binding: UUID,digest: String,window: Int,input: Json): String =
    IndexCheckpoints.key(run,profile,binding,digest,IndexingStage.Annotation,window,0,ProblemPassages.identity,input).inputHash
  /** What the rule reads of a decision's job ([[verified]]): the job's profile, and of the job's revision the binding
    * id and the digest of its snapshot (none: a revision without a digest, which verifies nothing). */
  final case class JobValues(profile: String,binding: UUID,digest: Option[String])
  /** The stored rows that the rule decides from and that are the same at every window of one read of a source: the
    * chain of a published generation, and the values of a decision's job. How a caller comes by them is the
    * caller's, and what is decided from them is this module's alone ([[whole]], the governing version, [[verified]],
    * [[held]]). A job's reader asks the database at each call ([[asking]]), so a job sends the statements that it
    * sent before the reading was apart from the deciding. A reader of many windows on one snapshot may keep what it
    * read ([[EmbeddingChangeCount]]): every statement of such a read sees the same rows, so what was read once is
    * what a read at each window returns. */
  trait Reader {
    /** The chain of the published generation `generation` ([[chained]]). */
    def chain(generation: UUID): List[Version]
    /** The values of the job `job`, when it is a job of `session` under a registered profile of the policy and the
      * descriptor of `profile` ([[jobValues]]). */
    def values(profile: String,job: UUID,session: UUID): Option[JobValues]
  }
  /** The reader that asks the database on `c` at each call. */
  def asking(c: Connection): Reader = new Reader {
    def chain(generation: UUID): List[Version] = chained(c,generation)
    def values(profile: String,job: UUID,session: UUID): Option[JobValues] = jobValues(c,profile,job,session)
  }
  /** The values of the job `job` for [[verified]], read and nothing else: none unless the job exists, is of
    * `session`, and its profile is a registered profile of the policy and descriptor of the registered profile
    * `profile`. */
  def jobValues(c: Connection,profile: String,job: UUID,session: UUID): Option[JobValues] =
    Sql.one(c,"""SELECT j.profile,r.binding_id,coalesce(r.envelope->>'digest',r.snapshot->>'digest') FROM ch_jobs j
      JOIN ch_revisions r ON r.session_id=j.session_id AND r.revision=j.revision
      JOIN ch_index_profiles held ON held.profile=j.profile
      JOIN ch_index_profiles claimed ON claimed.profile=? AND claimed.policy=held.policy AND claimed.descriptor=held.descriptor
      WHERE j.id=? AND j.session_id=?""",profile,job,session)(row => JobValues(row.getString(1),row.getObject(2,classOf[UUID]),Option(row.getString(3))))
  /** The candidates of a job: none. A job verifies a decision under its job's own profile and no other
    * (docs/drafts/20261206-0100-chronicle-embedding-change-count-spec.md, CC.R17). */
  val noCandidates: List[String] = Nil
  /** Under which profile id `decision` is verified for `input`, for a reader of `session` under the annotation
    * identity of the registered profile `profile`: 0, the profile of the decision's job; n, the n-th of `candidates`,
    * profile ids that the reader names beside it and that are tried in their order after the job's own; none, the
    * decision is not verified. The conditions are [[verified]]'s. */
  private def place(reader: Reader,session: UUID,profile: String,candidates: List[String],decision: Stored,input: Json): Option[Int] =
    reader.values(profile,decision.job,session).flatMap(of => of.digest.flatMap { digest =>
      (of.profile::candidates).iterator.zipWithIndex.collectFirst { case (tried,at) if decision.inputHash==inputHash(decision.run,tried,of.binding,digest,decision.window,input) => at }
    })
  /** Whether `decision` is verified for `input`, for a reader of `session` under the annotation identity of the
    * registered profile `profile` (of a claim: its session and its profile): its job exists and is of that session;
    * that job's profile is a registered profile of the policy and descriptor of `profile`; and its stored input hash
    * is the one computed again for the run that holds it, from stored rows: that run, its job's profile, its job's
    * revision's binding id and digest, and `input`. The hash is over the canonical text of those values in fixed
    * places, so an equal hash means that the run stored the decision for this input: an error in the computation can
    * make a stored decision fail to match, never match another input. A revision without a digest verifies nothing.
    * Reads no content hash: the rule is the same for a decision with one and for one without.
    *
    * With `candidates`, the stored input hash may also be the one computed with a candidate in the place of the
    * job's profile, every other value and both other conditions as they are (the same specification, CC.R7): a hash
    * that equals the stored one proves the input whatever profile id it was computed with, so a candidate that the
    * run never used matches nothing. A job passes [[noCandidates]]. */
  def verified(reader: Reader,session: UUID,profile: String,candidates: List[String],decision: Stored,input: Json): Boolean =
    place(reader,session,profile,candidates,decision,input).nonEmpty
  /** The third check of a reference's read (U7.R12): the checkpoint that the reference names, whose content hash is
    * `named`, is accepted work for the key's input. Shown by the key's content hash, when the key has one and the
    * named checkpoint's is equal: a content hash is a hash over the profile and the input, and the server's writers
    * compute it and the input hash from one input. Else, for a decision where a second embedding space of the claim's
    * annotation identity is registered (`secondSpace`), shown when the named decision is `verified` for the key's
    * input: the one way in which a reference to a decision of a job of another profile, whose content hash holds
    * that other profile, and a reference to a decision without a content hash can be read. Where none is registered,
    * and for an embedding part, the check is the one of the release before and `verified` is not evaluated: a key
    * that has a content hash names a checkpoint of that content hash and no other, and a key without one names
    * whatever its reference does. */
  def names(key: CheckpointKey,named: Option[String],secondSpace: => Boolean,verified: => Boolean): Boolean =
    key.contentHash.exists(named.contains) || (if(key.stage==IndexingStage.Annotation && secondSpace) verified else key.contentHash.isEmpty)
  /** The published generation of the claim's source, when it is of a registered profile of the claim's policy and
    * descriptor: its id, and whether that profile is on another embedding space than the claim's. With one that is,
    * the claim's job is a job ''of another space'' and the generation is its earlier publication. */
  private def publication(c: Connection,claim: Claim): Option[(UUID,Boolean)] =
    Sql.one(c,s"SELECT p.id,held.embedding_space<>claimed.embedding_space $publicationJoins",claim.profile,claim.sessionId)(row => (row.getObject(1,classOf[UUID]),row.getBoolean(2)))
  /** The published generation `p` of the source that the second parameter names, with the registry's row `held` of
    * its profile, where that is a profile of the policy and descriptor of the registered profile `claimed` that the
    * first parameter names. What [[publication]] selects from, and a reader that compares the generation's embedding
    * space with a space which no row registers ([[EmbeddingChangeCount]]). */
  val publicationJoins: String = """FROM ch_sources s JOIN ch_generations p ON p.id=s.published
      JOIN ch_index_profiles held ON held.profile=p.profile
      JOIN ch_index_profiles claimed ON claimed.profile=? AND claimed.policy=held.policy AND claimed.descriptor=held.descriptor
      WHERE s.id=?"""
  /** What a job reads of its source's publication at the beginning of phase W (the port's `publishedContent`; U7.R13),
    * by the six values that it reads of its claim: the job's registered profile `profile`, its source `session`, its
    * revision `revision` with the number `messages` of that revision's messages, and the job `job` with its run
    * `run`. The published generation of the source, of a registered profile of the policy and descriptor of
    * `profile`, whose revision the job's revision continues (the same revision, or revisions of one epoch of which
    * the published one holds no more messages), with the number of the published revision's messages. Of the job's
    * own revision that number is `messages`; of an earlier one it is the epoch's count, which every revision of an
    * epoch has. None for a run of a confirmed owner rebuild. A reader that asks for a job which a start has not made
    * yet gives a job and a run that no row names ([[EmbeddingChangeCount]]): a start gives a new job a new run. */
  def published(c: Connection,profile: String,session: UUID,revision: Int,messages: Int,job: UUID,run: UUID): Option[PublishedContent] =
    Sql.one(c,"""SELECT p.id,p.revision,pr.message_count FROM ch_sources s JOIN ch_generations p ON p.id=s.published
      JOIN ch_index_profiles held ON held.profile=p.profile
      JOIN ch_index_profiles claimed ON claimed.profile=? AND claimed.policy=held.policy AND claimed.descriptor=held.descriptor
      JOIN ch_revisions pr ON pr.session_id=s.id AND pr.revision=p.revision JOIN ch_revisions cr ON cr.session_id=s.id AND cr.revision=?
      WHERE s.id=? AND (p.revision=cr.revision OR (pr.epoch IS NOT NULL AND pr.epoch=cr.epoch AND pr.message_count<=cr.message_count))
        AND NOT EXISTS(SELECT 1 FROM ch_reindex_members m WHERE m.job_id=? AND m.run_id=?)""",profile,revision,session,job,run) { row =>
      val of=row.getInt(2)
      PublishedContent(row.getObject(1,classOf[UUID]),of,if(of==revision) messages else row.getInt(3))
    }
  /** A version of a published generation's chain (U7.R9): the generation, its version (0 for a generation without a
    * lineage version), its lineage row's parent, the window at which its run's decisions begin (`first`: 0 without a
    * lineage row or without a parent, and otherwise the last window of the parent's lineage row, None when that is
    * not stored), the job of its source, revision and profile and the run that published it, where they are stored,
    * whether it is of the published generation's source and profile (`own`), and whether its revision has a binding
    * and a digest (`keyed`). */
  final case class Version(generation: UUID,version: Int,parent: Option[UUID],first: Option[Int],job: Option[UUID],run: Option[UUID],own: Boolean,keyed: Boolean)
  /** The chain of the published generation `generation`, read and nothing else: the generation itself when it has no
    * lineage version, and otherwise the generations of its lineage up to its version, in the order of the versions. */
  def chained(c: Connection,generation: UUID): List[Version] =
    Sql.rows(c,"""SELECT g.id,coalesce(g.lineage_version,0),l.parent,pl.last_window,j.id,g.run_id,g.session_id=p.session_id AND g.profile=p.profile,
        r.binding_id IS NOT NULL AND coalesce(r.envelope->>'digest',r.snapshot->>'digest') IS NOT NULL
      FROM ch_generations p JOIN ch_generations g ON g.id=p.id OR (p.lineage_version IS NOT NULL AND g.lineage=p.lineage AND g.lineage_version<=p.lineage_version)
        LEFT JOIN ch_generation_lineage l ON l.generation=g.id LEFT JOIN ch_generation_lineage pl ON pl.generation=l.parent
        LEFT JOIN ch_jobs j ON j.session_id=g.session_id AND j.revision=g.revision AND j.profile=g.profile
        LEFT JOIN ch_revisions r ON r.session_id=g.session_id AND r.revision=g.revision
      WHERE p.id=? ORDER BY 2""",generation) { row =>
      val parent=Option(row.getObject(3,classOf[UUID]))
      Version(row.getObject(1,classOf[UUID]),row.getInt(2),parent,if(parent.isEmpty) Some(0) else Option(row.getObject(4,classOf[Integer])).map(_.intValue),
        Option(row.getObject(5,classOf[UUID])),Option(row.getObject(6,classOf[UUID])),row.getBoolean(7),row.getBoolean(8))
    }
  /** Whether a chain is whole (U7.R9): its versions are 0 to the published one without a gap; each is of the published
    * generation's source and profile and has a run, a job, a binding, a digest and a first window; each above 0 has
    * the version below as its parent, and begins no earlier than that one. A chain that is not whole names no run
    * for a window: which version governs it would be a guess. */
  private def whole(chain: List[Version]): Boolean =
    chain.map(_.version)==chain.indices.toList && chain.forall(version => version.own && version.keyed && version.job.nonEmpty && version.run.nonEmpty && version.first.nonEmpty) &&
      chain.zip(chain.drop(1)).forall((below,above) => above.parent.contains(below.generation) && below.first.get<=above.first.get)
  /** What a run that holds no decision for an input at a window has there instead (`UnmatchedDecision`). */
  private final case class Missed(stored: UnmatchedDecision.Held,verified: UnmatchedDecision.Matched,contentKey: Boolean)
  /** A decision that a read takes, with the place of the profile id under which it is verified ([[place]]): 0, the
    * profile of its job; n, the n-th candidate of the reader. */
  final case class Taken(decision: IndexCheckpoints.Reusable,place: Int)
  /** The decision that the run `run` of the job `job` holds for `input` at `window` (U7.R10), or what it has there
    * instead, for a reader of `session` under the annotation identity of `profile` with `candidates` ([[verified]]).
    * Way (a): its own decision there, when that is verified for the input. Way (b), only when it has no
    * decision of its own there: its reference there, when the reference's input hash is the one computed for the
    * holding run (from its job's profile and its job's revision) and the input, and what the reference names is a
    * decision (`decision`) that holds the output which the reference recorded and is verified for the input; the
    * decision held is the named one. A decision that is taken must hash to its output hash (`internal` otherwise, as
    * for every checkpoint that is read). The row of a decision and the row of a reference, which returns the holding
    * job's values with it, are read on `c` at every call, whatever `reader` keeps: of a reference the holder's values
    * are read again at each reference. */
  private def held(c: Connection,reader: Reader,session: UUID,profile: String,candidates: List[String],job: UUID,run: UUID,window: Int,input: Json): Either[Missed,Taken] = {
    import UnmatchedDecision.{Held,Matched}
    Sql.one(c,"SELECT input_hash,output_hash,value,content_hash IS NOT NULL AS keyed FROM ch_index_checkpoints WHERE job_id=? AND run_id=? AND stage='Annotation' AND window_ordinal=? AND part=0",job,run,window) { row =>
      place(reader,session,profile,candidates,Stored(job,run,window,row.getString("input_hash")),input) match {
        case Some(at) => Right(Taken(IndexCheckpoints.Reusable(job,run,IndexingStage.Annotation,window,0,row.getString("output_hash"),IndexCheckpoints.verified(row)),at))
        case None => Left(Missed(Held.Own,Matched.Nothing,row.getBoolean("keyed")))
      }
    }.orElse(Sql.one(c,"""SELECT r.input_hash,r.output_hash AS accepted,r.source_job,r.source_run,r.source_stage,r.source_window,r.source_part,
        hj.profile,hr.binding_id,coalesce(hr.envelope->>'digest',hr.snapshot->>'digest') AS digest,
        k.input_hash AS named_input,k.output_hash,k.content_hash IS NOT NULL AS keyed,k.value
      FROM ch_index_checkpoint_refs r JOIN ch_jobs hj ON hj.id=r.job_id JOIN ch_revisions hr ON hr.session_id=hj.session_id AND hr.revision=hj.revision
        LEFT JOIN ch_index_checkpoints k ON k.job_id=r.source_job AND k.run_id=r.source_run AND k.stage=r.source_stage AND k.window_ordinal=r.source_window AND k.part=r.source_part
      WHERE r.job_id=? AND r.run_id=? AND r.stage='Annotation' AND r.window_ordinal=? AND r.part=0""",job,run,window) { row =>
      val recorded=Option(row.getString("digest")).exists(digest => row.getString("input_hash")==inputHash(run,row.getString("profile"),row.getObject("binding_id",classOf[UUID]),digest,window,input))
      val named=Option(row.getString("named_input")).flatMap(stored => decision(row.getObject("source_job",classOf[UUID]),row.getObject("source_run",classOf[UUID]),row.getString("source_stage"),
        row.getInt("source_window"),row.getInt("source_part"),stored)).filter(_ => recorded).flatMap(found => place(reader,session,profile,candidates,found,input).map(found -> _))
      named.filter(_ => row.getString("output_hash")==row.getString("accepted")) match {
        case Some((taken,at)) => Right(Taken(IndexCheckpoints.Reusable(taken.job,taken.run,IndexingStage.Annotation,taken.window,0,row.getString("output_hash"),IndexCheckpoints.verified(row)),at))
        case None => Left(Missed(Held.Reference,if(!recorded) Matched.Nothing else if(named.isEmpty) Matched.Input else Matched.Named,row.getBoolean("keyed")))
      }
    }).getOrElse(Left(Missed(Held.Nothing,Matched.Nothing,false)))
  }
  /** The published decision for `input` at `window` (U7.R10), or what stood in its place: the decision that the run
    * of the version of `generation`'s chain that governs the window holds, for a reader of `session` under the
    * annotation identity of `profile` with `candidates` ([[verified]]). Nothing is compared for a chain that is not
    * whole. The chain is `reader`'s. */
  def publishedDecision(c: Connection,reader: Reader,session: UUID,profile: String,candidates: List[String],generation: UUID,window: Int,input: Json): Either[UnmatchedDecision,Taken] = {
    val versions=reader.chain(generation)
    Option.when(whole(versions))(versions).flatMap(_.findLast(_.first.get<=window)) match {
      case None => Left(UnmatchedDecision(generation,None,UnmatchedDecision.Held.Nothing,UnmatchedDecision.Matched.Nothing,false))
      case Some(governing) => held(c,reader,session,profile,candidates,governing.job.get,governing.run.get,window,input).left.map(missed =>
        UnmatchedDecision(generation,Some(governing.version),missed.stored,missed.verified,missed.contentKey))
    }
  }
  /** The runs that the run `run` of the job `job` continues (U7.R30), the nearest first: the row of
    * ch_run_continuations whose key is that job and run names the first, and from each run named the row of that key
    * names the next. Read link by link as the caller asks for them, each by its primary key; no run is followed
    * twice, and nothing else ends the walk. A named run whose job is gone names nothing that a read finds. */
  private def continued(c: Connection,job: UUID,run: UUID): LazyList[(UUID,UUID)] = {
    def from(link: (UUID,UUID),followed: Set[(UUID,UUID)]): LazyList[(UUID,UUID)] =
      Sql.one(c,"SELECT ended_job,ended_run FROM ch_run_continuations WHERE job_id=? AND run_id=?",link._1,link._2)(row => (row.getObject(1,classOf[UUID]),row.getObject(2,classOf[UUID])))
        .filterNot(followed).fold(LazyList.empty)(next => next #:: from(next,followed+next))
    from((job,run),Set((job,run)))
  }
  /** The lookup by content hash of `IndexCheckpoints.reusable`, over the jobs of the claim's source under every
    * registered profile of the claim's policy and descriptor (U7.R11, step 4); nothing for a key without a content
    * hash. A candidate is a decision (accepted work of the stage Annotation at part 0), other than the run's own,
    * whose content hash is the key's for a job of the claim's profile and, for a job of another profile, the one of
    * the key's input under that job's profile: a content hash holds the profile, so a decision stored under the
    * content hash that the input has under another profile than its job's is no candidate. The candidates are asked
    * in that lookup's order: first one that the published lineage accepted, then the newest revision's. One of the
    * claim's profile is taken as that lookup takes it. One of another profile is taken only when it is verified for
    * the input, and is passed over for the next one otherwise. The candidates are read without their values: a
    * source holds one for each run that decided the input, and the value is read of the one that is taken alone
    * ([[valued]]). */
  private def byContent(c: Connection,reader: Reader,claim: Claim,candidates: List[String],key: CheckpointKey): Option[IndexCheckpoints.Reusable] = key.contentHash.flatMap { own =>
    val contents=Sql.rows(c,"""SELECT other.profile FROM ch_index_profiles own JOIN ch_index_profiles other ON other.policy=own.policy AND other.descriptor=own.descriptor
      WHERE own.profile=?""",claim.profile)(_.getString(1)).map(profile => profile -> (if(profile==claim.profile) own else IndexCheckpoints.content(profile,key.input))).toMap
    Sql.rows(c,"""WITH published AS (SELECT p.id,p.lineage,p.lineage_version,root.run_id AS root_run FROM ch_sources s JOIN ch_generations p ON p.id=s.published
        JOIN ch_generations root ON root.id=CASE WHEN p.lineage_version IS NULL THEN p.id ELSE p.lineage END WHERE s.id=?)
      SELECT k.job_id,k.run_id,k.window_ordinal,k.input_hash,k.content_hash,j.profile FROM ch_index_checkpoints k JOIN ch_jobs j ON j.id=k.job_id
      WHERE k.content_hash=ANY(?::text[]) AND k.stage='Annotation' AND k.part=0 AND j.session_id=? AND (k.job_id,k.run_id)<>(?,?)
      ORDER BY (EXISTS(SELECT 1 FROM published p JOIN ch_generations g ON g.run_id=k.run_id AND (g.id=p.id OR (p.lineage_version IS NOT NULL AND g.lineage=p.lineage AND g.lineage_version<=p.lineage_version)))
        OR EXISTS(SELECT 1 FROM published p JOIN ch_index_checkpoint_refs r ON r.run_id=p.root_run AND r.source_job=k.job_id AND r.source_run=k.run_id AND r.source_stage=k.stage
          AND r.source_window=k.window_ordinal AND r.source_part=k.part)) DESC,
        j.revision DESC,k.job_id,k.run_id,k.window_ordinal,k.part""",claim.sessionId,contents.values.toList.distinct.mkString("{",",","}"),claim.sessionId,claim.jobId,claim.runId) { row =>
      (Stored(row.getObject("job_id",classOf[UUID]),row.getObject("run_id",classOf[UUID]),row.getInt("window_ordinal"),row.getString("input_hash")),row.getString("content_hash"),row.getString("profile"))
    }.collectFirst { case (candidate,content,profile) if contents.get(profile).contains(content) && (profile==claim.profile || verified(reader,claim.sessionId,claim.profile,candidates,candidate,key.input)) => valued(c,candidate) }
  }
  /** The decision `found`, which a statement of the caller's transaction selected, with its value, read by its
    * key. A decision of a job of the claim's source is neither changed nor removed while that transaction holds the
    * source's row, as a unit under a claim's authority does: one that is not there is an `internal` fault. */
  private def valued(c: Connection,found: Stored): IndexCheckpoints.Reusable =
    Sql.one(c,"SELECT output_hash,value FROM ch_index_checkpoints WHERE job_id=? AND run_id=? AND stage='Annotation' AND window_ordinal=? AND part=0",found.job,found.run,found.window) { row =>
      IndexCheckpoints.Reusable(found.job,found.run,IndexingStage.Annotation,found.window,0,row.getString("output_hash"),IndexCheckpoints.verified(row))
    }.getOrElse(throw DomainError("internal","a decision that the lookup by content hash selected is not stored"))
  /** Records `found` as the claim's run's reference at the key's coordinates and answers its value: the row that
    * `IndexCheckpoints.reuse` writes, with the claim's own input hash and the coordinates and the output hash of the
    * decision itself. The caller found nothing at those coordinates in the same transaction. */
  private def record(c: Connection,claim: Claim,key: CheckpointKey,found: IndexCheckpoints.Reusable): Json = {
    Sql.exec(c,"INSERT INTO ch_index_checkpoint_refs(job_id,run_id,stage,window_ordinal,part,input_hash,source_job,source_run,source_stage,source_window,source_part,output_hash) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
      claim.jobId,claim.runId,key.stage.toString,key.window,key.part,key.inputHash,found.job,found.run,found.stage.toString,found.window,found.part,found.outputHash)
    found.value
  }
  /** The read of a window's decision where a second embedding space of the claim's annotation identity is registered
    * (U7.R11; the port's `windowDecision` states it): the run's own accepted work; then, unless the run is a confirmed
    * owner rebuild's, the first of the published decision (a job of another space, at every window), the decision of
    * a run that the run continues (a window that is not of published content) and the lookup by content hash (a
    * window that is not expected), recorded as the run's reference. `published`: the window is of published
    * content. A window of published content of a job of another space is expected, and one that takes nothing answers
    * what the published chain held in the decision's place. `candidates`: the profile ids beside its job's own under
    * which a decision of another run may be verified ([[verified]]); a job passes [[noCandidates]]. The chain and a
    * job's values are asked of the database at each use ([[asking]]). */
  def read(c: Connection,claim: Claim,key: CheckpointKey,published: Boolean,candidates: List[String]): WindowDecision = IndexCheckpoints.read(c,claim,key) match {
    case Some(value) => WindowDecision.Accepted(value)
    case None if IndexCheckpoints.rebuilding(c,claim) => WindowDecision.Undecided
    case None =>
      val reader=asking(c)
      val compared=publication(c,claim).collect { case (generation,true) => publishedDecision(c,reader,claim.sessionId,claim.profile,candidates,generation,key.window,key.input) }
      val expected=published && compared.nonEmpty
      compared.flatMap(_.toOption).map(_.decision)
        .orElse(if(published) None else continued(c,claim.jobId,claim.runId).map((job,run) => held(c,reader,claim.sessionId,claim.profile,candidates,job,run,key.window,key.input)).collectFirst { case Right(found) => found.decision })
        .orElse(if(expected) None else byContent(c,reader,claim,candidates,key))
        .map(found => WindowDecision.Reused(record(c,claim,key,found)))
        .getOrElse(compared.flatMap(_.left.toOption).filter(_ => expected).fold(WindowDecision.Undecided)(WindowDecision.Unmatched(_)))
  }
}
