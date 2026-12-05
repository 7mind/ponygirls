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
  * this rule did (`IndexCheckpoints.read`, `reuse`), and of this module that one question alone is asked. */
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
  /** Whether `decision` is verified for `input` and the claim: its job exists and is of the claim's session; that job's
    * profile is a registered profile of the policy and descriptor of the claim's profile; and its stored input hash
    * is the one computed again for the run that holds it, from stored rows: that run, its job's profile, its job's
    * revision's binding id and digest, and `input`. The hash is over the canonical text of those values in fixed
    * places, so an equal hash means that the run stored the decision for this input: an error in the computation can
    * make a stored decision fail to match, never match another input. A revision without a digest verifies nothing.
    * Reads no content hash: the rule is the same for a decision with one and for one without. */
  def verified(c: Connection,claim: Claim,decision: Stored,input: Json): Boolean =
    Sql.one(c,"""SELECT j.profile,r.binding_id,coalesce(r.envelope->>'digest',r.snapshot->>'digest') FROM ch_jobs j
      JOIN ch_revisions r ON r.session_id=j.session_id AND r.revision=j.revision
      JOIN ch_index_profiles held ON held.profile=j.profile
      JOIN ch_index_profiles claimed ON claimed.profile=? AND claimed.policy=held.policy AND claimed.descriptor=held.descriptor
      WHERE j.id=? AND j.session_id=?""",claim.profile,decision.job,claim.sessionId) { row =>
      Option(row.getString(3)).exists(digest => decision.inputHash==inputHash(decision.run,row.getString(1),row.getObject(2,classOf[UUID]),digest,decision.window,input))
    }.contains(true)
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
}
