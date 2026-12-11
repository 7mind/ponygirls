package chronicle

import chronicle.api.*
import java.util.UUID

/** What the cases of the owner's mass retry share (OwnerMutations.massRetryPlan, OwnerUnit.massRetry): a session of
  * the class that the mass retry renews, made through the ports; the refusals' values; and what a reader is answered
  * of a store in which no session that it reads is pending. A case applies a mass retry by the store's hook
  * (ContractStore.massRetry) or through a process's `Auth`. */
object MassRetryCases extends munit.Assertions {
  import PublishedDecisionCases.{decisionOf,inputs,lease,plain}
  import WindowReuseFixtures.{messages,request}
  /** The code of the recorded failure by which a selected job is renewed. */
  val unmatched: String = UnmatchedDecision.code
  /** The refusal of a plan that is no longer the selection, as the port raises it and as `Auth` stores it. */
  val changed: DomainError = DomainError("conflict","mass retry selection changed; preview again")
  val stored: Result = Result.Error(Failure(changed.code,changed.detail))
  /** The refusal of a status read under a request id that began no cohort: a mass retry that renewed nothing. */
  val noCohort: Option[DomainError] = Some(DomainError("not-found","rebuild request not found"))
  /** The profile id under which the stale decision of [[relabelled]] was hashed: the id of no registered profile. */
  val formerProfile = "another-profile-id"
  /** A session that [[relabelled]] made: its job and run under the profile that published it, its published
    * generation with the exact view of it, the exact views of the generations that it replaced before, in their
    * order, and the number of its windows. */
  final case class Relabelled(session: UUID,job: UUID,run: UUID,generation: UUID,view: ContentView,replaced: List[ContentView],windows: Int)
  /** A session of `owner` of `windows` full windows of 64 messages, published at its head by the port under the
    * profile of the process of `s`, one piece a message, each with `vector`. Its publishing run holds a decision for
    * the input of every window, none under a content hash, as a release before content hashes stored them, and
    * these verify for a job of another embedding space but the one of window `stale`: that one is stored under the
    * input hash that the profile id [[formerProfile]] gives, as the decisions of a job are whose profile id was
    * written anew after they were accepted. So a job that embeds the session again under another space takes the
    * windows before `stale`, embeds their pieces, and fails at `stale` with [[unmatched]], at every attempt.
    * `replaced`: how many generations the session's job published before that one, each by a run of its own that
    * the owner's retry of the Complete job began: generations that the published one replaced, whose pins read. */
  def relabelled(s: ContractStore,owner: String,windows: Int,stale: Int,vector: List[Double],replaced: Int): Relabelled = {
    val values=messages(0,64*windows)
    val receipt=s.archive.ingest(owner,request(values))
    def claimed(): Claim = { val taken=ArchiveStateFixtures.claim(s,owner,lease); assertEquals(taken.jobId,receipt.jobId,"the owner's one claimable job"); taken }
    def publish(taken: Claim): ContentView = {
      assert(s.archive.publish(taken,Fragments.split(taken.messages.decoded).map(chunk => IndexedChunk(chunk.copy(sessionId=taken.sessionId),vector))),s"the job of ${receipt.sessionId} publishes")
      s.archive.session(owner,receipt.sessionId).view
    }
    val earlier=List.fill(replaced) { val view=publish(claimed()); s.retry(receipt.jobId); view }
    val taken=claimed()
    val decided=inputs(values,"goal")
    assertEquals((decided.size,decided.indices.contains(stale)),(windows,true))
    decided.zipWithIndex.foreach { case ((window,input),index) =>
      val own=plain(taken,index,input)
      val key=if(index!=stale) own else IndexCheckpoints.key(taken.runId,formerProfile,taken.revisionBinding.id,taken.snapshot.digest,IndexingStage.Annotation,index,0,ProblemPassages.identity,input)
      assert(index!=stale || key.inputHash!=own.inputHash)
      s.archive.checkpoint(taken,key,decisionOf(window,"goal"))
    }
    val view=publish(taken)
    assertEquals((earlier:+view).distinct.size,replaced+1)
    Relabelled(receipt.sessionId,receipt.jobId,taken.runId,view.generationId.getOrElse(fail("the session is not published")),view,earlier,windows)
  }
  /** What the worker says of a window of [[relabelled]] whose decision does not verify, from the published generation
    * on (EmbeddingSpaceJobCases.failedUnmatched). */
  def compared(generation: UUID): String = s"publishedGeneration=$generation governingVersion=0 stored=own verified=none contentKey=false"
  /** What `reader` is answered at a moment at which no session that it reads is pending: the three counts, of which
    * none is pending, and by the search in its semantic and its hybrid mode the sessions `embedded`, with no
    * refusal; by word search those and the `waiting` ones. */
  def answered(s: ContractStore,reader: String,embedded: Set[UUID],waiting: Set[UUID],clue: String)(using munit.Location): Unit = {
    import EmbeddingSpaceSearchCases.{asking,hits,near}
    assertEquals(s.search.embeddingProgress(reader),EmbeddingProgress(embedded.size,0,waiting.size),s"$clue: the three counts of $reader")
    List(SearchMode.Semantic,SearchMode.Hybrid).foreach { mode =>
      assertEquals(EmbeddingSpaceSearchCases.answered(hits(s.search.search(reader,asking(mode),Some(near)))),Right(embedded),s"$clue: the search of $reader, $mode")
    }
    assertEquals(EmbeddingSpaceSearchCases.answered(hits(s.search.search(reader,asking(SearchMode.Lexical),None))),Right(embedded++waiting),s"$clue: the word search of $reader")
  }
  /** The refusal of `read`, by its code, or none when it answered. */
  def refused(read: => Any): Option[String] = try { read; None } catch { case refusal: DomainError => Some(refusal.code) }
  /** A cohort's status under `request` as the owner's rebuild port reads it: total, complete, superseded, failed and
    * pending, of the target profile `profile`. */
  def status(request: UUID,profile: String,total: Long,complete: Long,superseded: Long,failed: Long,pending: Long): ReindexStatusResult =
    ReindexStatusResult(request,profile,total,complete,superseded,failed,pending)
}
