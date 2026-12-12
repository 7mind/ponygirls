package chronicle

import chronicle.api.*
import java.util.UUID
import java.time.Instant
import chronicle.storage.memory.*
import scala.collection.mutable
import ponygirls.auth.{IndexingChoice,IndexingPreference}

enum UploadPoint {
  /** An `open` that starts an attempt: after its checks and the count of its owner's live attempts. */
  case Open
  /** A part that the attempt accepts: after the attempt was read with its lease and the part's checks, before the
    * part renews the lease. */
  case Part
  /** A commit whose content is the declared one: after its compare-and-set of the head, before the head moves. */
  case Commit
}

final class DummyArchive(config: Config,built: IndexProfileCatalog,clock: java.time.Clock,val form: SpaceForm,placement: MemoryFilePlacement.Selection)
    extends MemoryArchive(config,built,clock,form match {
      case SpaceForm.Piece => MemoryVectorForm.Piece
      case SpaceForm.Text => MemoryVectorForm.Text
    },placement) {
  def this(config: Config,built: IndexProfileCatalog,clock: java.time.Clock,form: SpaceForm) =
    this(config,built,clock,form,MemoryFilePlacement.Native)
  private var manifestPiecesLimit: Option[Int] = None
  override protected def piecesCountLimit: Int = manifestPiecesLimit.getOrElse(super.piecesCountLimit)
  def withManifestPiecesLimit[A](limit: Int)(work: => A): A = {
    manifestPiecesLimit=Some(limit)
    try work finally manifestPiecesLimit=None
  }
  /** The description rows a metadata-only fixture plants, with no raw or passage payload. */
  def plantHead(id: UUID,owner: String,rows: List[(Int,IngestRequest)],tombstone: Boolean): Unit = locked {
    rows.foreach { case (revision,request) => revisions((id,revision))=request }
    val (revision,request)=rows.maxBy(_._1)
    sources((owner,id.toString))=Head(id,owner,request,revision,None)
    if(tombstone) { removed+=id; () }
  }
  def appendDescription(id: UUID,project: String): Unit = locked {
    val head=sources.values.find(_.id==id).get
    val request=head.request.copy(metadata=head.request.metadata.copy(project=Some(project)))
    head.revision+=1; head.request=request; revisions((id,head.revision))=request
  }
  def plantJob(info: JobInfo,owner: String,profile: String,lease: Option[Instant]): Unit = locked {
    val request=revisions((info.sessionId,info.revision))
    val messages=ClaimedMessages.decoded(request.messages)
    val binding=RevisionBinding.captured(UUID.randomUUID(),info.sessionId,info.revision,request,messages)
    val claim=Claim(info.id,info.sessionId,info.revision,1,profile,request,owner,target(owner).epoch,UUID.randomUUID(),binding,messages)
    jobs(info.id)=Job(claim,info.state,info.attempts,lease,info.completedWindows,info.totalWindows,info.error,0)
    waiting(info.id)=(None,None)
    info.failureStage.foreach(stage => failedStages(info.id)=IndexingStage.valueOf(stage.toString))
  }
  def plantPublishedTags(id: UUID,revision: Int,profile: String,tags: List[String]): Unit = locked {
    val head=sources.values.find(_.id==id).get
    val request=revisions((id,revision))
    val generation=UUID.randomUUID(); val view=ContentView(revision,Some(generation))
    generations(generation)=Publication(id,view,Some(PassageFormat.ContextAwareProblems),Nil,None)
    published(id)=(view,request,profile); head.indexed=Some(revision)
    plantedTags(generation)=tags.distinct
  }
  /** The owner's bulk retry (ContractStore.retryFailed; RetryFailedJobs): the same jobs, the same writes. */
  def retryFailed(owner: String): Long = locked {
    Check(enabled(owner),"unauthorized","owner disabled"); Check(eligibility(owner)._1,"forbidden","indexing is disabled for this account")
    val failed=retrySelection(owner).failed
    requeue(failed,now)
    failed.size.toLong
  }
  /** The preference row written as given (QueueHooks.indexing): the counters advance when its epoch is another than the
    * row's before, or than 0 for a first row. */
  def setIndexing(owner: String,allowed: Boolean,epoch: Long): Unit = locked {
    if(indexingChoices.get(owner).fold(0L)(_.epoch)!=epoch) switched()
    indexingChoices(owner)=IndexingPreference(if(allowed) IndexingChoice.Enable else IndexingChoice.Disable,IndexingChoice.Inherit,epoch)
  }
  def retireGeneration(id: UUID): Unit = locked { retired+=id; () }
  def queueRow(jobId: UUID): QueueRow = locked {
    val j=jobs(jobId); val (since,bulk)=waiting(jobId)
    QueueRow(j.state,j.attempts,j.claim.fence,j.until,j.claim.indexingEpoch,since,bulk,j.total,j.completed,j.error,j.consecutive)
  }
  def plant(jobId: UUID,row: QueueRow): Unit = locked {
    val j=jobs(jobId)
    j.state=row.state; j.attempts=row.attempts; j.claim=j.claim.copy(fence=row.fence,indexingEpoch=row.indexingEpoch); j.until=row.until; j.total=row.total; j.completed=row.completed
    j.error=row.error; j.consecutive=row.consecutive; waiting(jobId)=(row.waitingSince,row.bulk)
  }
  def setTargetEpoch(owner: String,epoch: Long): Unit = locked { targets(owner)=target(owner).copy(epoch=epoch) }
  /** The fault a case asked for (ContractStore.failing) and how many of its failures are still to come. */
  private var fault=Option.empty[StoreFault]
  private var faultsLeft=0
  def failing(value: StoreFault): Unit = locked {
    // A part of a publication is refused whole: its reply is not lost (PostgresFaults.state refuses the same).
    Check(value.effect==FaultEffect.Refused || !StoreOperation.staged(value.operation),"test",s"the in-memory archive fails no ${value.operation} ${value.effect}")
    fault=Some(value); faultsLeft=value.times
  }
  /** What the operations a fault can fail write. */
  private def written = (jobs.toList.map((id,job) => id -> job.copy()),failedStages.toMap,annotationAttempts.toMap,activeChains.toMap,partials.toMap)
  /** `run` as the store's `operation` under the armed fault: when it wrote (`took`: by its result, else by what it
    * changed), it is failed with the fault's class, a refused one undone first. One that wrote nothing fails nothing, as a
    * statement that changes no row. */
  override protected def write[A](operation: MemoryWrite,took: A => Option[Boolean])(run: => A): A = fault.filter(value => value.operation==operation && faultsLeft>0) match {
    case None => run
    case Some(value) =>
      val before=written
      val result=run
      if(!took(result).getOrElse(written!=before)) result else {
        if(value.effect==FaultEffect.Refused) {
          before._1.foreach { (id,was) => val job=jobs(id); job.claim=was.claim; job.state=was.state; job.attempts=was.attempts; job.until=was.until; job.completed=was.completed; job.total=was.total; job.error=was.error; job.consecutive=was.consecutive; job.range=was.range }
          failedStages.clear(); failedStages++=before._2; annotationAttempts.clear(); annotationAttempts++=before._3; activeChains.clear(); activeChains++=before._4
          partials.clear(); partials++=before._5
        }
        faultsLeft-=1; throw StorageFailure(value.failureClass,None,new MemoryFault(operation))
      }
  }
  /** The rows the ledger keeps of a job's window, by budget epoch and authorization (ContractStore.ledger). */
  def ledgerRecords(jobId: UUID,window: Int): List[LedgerRecord] = locked {
    annotationAttempts.iterator.collect { case ((job,_,epoch,ordinal,attempt),value) if job==jobId && ordinal==window => (epoch,attempt) -> LedgerRecord(value.reason,value.keptHash.nonEmpty,value.accepted) }
      .toList.sortBy(_._1).map(_._2)
  }
  def partialRecords(jobId: UUID): List[PartialRecord] = locked {
    partials.iterator.collect { case ((job,run,epoch,window),(attempt,partial)) if job==jobId =>
      (run.toString,epoch,window) -> PartialRecord(window,partial.covered,partial.continuations,partial.stops.toList,partial.chain,attempt)
    }.toList.sortBy(_._1).map(_._2)
  }
  def chainMarkers(jobId: UUID): List[Option[UUID]] = locked(activeChains.iterator.collect { case ((job,_,_,window),chain) if job==jobId => window -> chain }.toList.sortBy(_._1).map(_._2))
  /** Everything kept of a job: the job as it is queued, then its ledger, partials, chain markers and accepted parts (ContractStore.written). */
  def writtenOf(jobId: UUID): List[String] = locked {
    val job=jobs(jobId)
    def rows[K](kept: Iterator[(K,Any)])(of: K => UUID): List[String] = kept.collect { case (slot,value) if of(slot)==jobId => s"$slot|$value" }.toList.sorted
    s"${job.state}|${job.attempts}|${job.claim.fence}|${job.claim.runId}|${job.error}|${failedStages.get(jobId)}|${job.consecutive}|${job.range}|${job.until}|${job.completed}|${job.total}"::
      rows(annotationAttempts.iterator)(_._1):::rows(partials.iterator)(_._1):::rows(activeChains.iterator)(_._1):::
      rows(acceptedWork.iterator.map((slot,work) => slot -> (work._1,IndexCheckpoints.hash(work._2))))(_._1)
  }
  def failureStage(jobId: UUID): Option[IndexingStage] = locked(failedStages.get(jobId))
  def acceptedParts(jobId: UUID,stage: IndexingStage): Int = locked(acceptedWork.keys.count(slot => slot._1==jobId && slot._3==stage))
  def workerEvidence(jobId: UUID): WorkerEvidence = locked {
    val rows=annotationAttempts.iterator.collect { case ((id,_,_,_,_),value) if id==jobId => value }.toList
    WorkerEvidence(jobs(jobId).attempts,rows.size,rows.count(_.reason.nonEmpty))
  }
  def jobRecord(jobId: UUID): JobRecord = locked { val job=jobs(jobId); JobRecord(job.state,job.attempts,job.error,failedStages.get(jobId),job.consecutive,job.until) }
  /** The receipts the archive keeps of the owner's requests (ContractStore.receipts). */
  def receiptsOf(owner: String): Int = locked(owned.receipts.keysIterator.count(_._1==owner))
  /** The end of an invitation the archive keeps (ContractStore.endInvitation). */
  def invitationEnd(invitation: UUID): Instant = locked(owned.invites.getOrElse(invitation,owned.refused("holds no such invitation")).expires)
  def leftover(generation: UUID)(body: => Unit): Unit = {
    def label(format: PassageFormat): Unit = locked { generations(generation)=generations(generation).copy(format=Some(format)) }
    label(PassageFormat.LegacyAnnotations)
    try body finally label(PassageFormat.ContextAwareProblems)
  }
  private val sharing=mutable.Set.empty[(String,String)]
  override protected def additionalSharing(owner: String,reader: String): Boolean = sharing((owner,reader))
  override protected def keepAdditionalSharing(): () => Unit = {
    val held=sharing.toSet
    () => { sharing.clear(); sharing++=held; () }
  }
  def share(owner: String,reader: String): Unit = locked { if(sharing.add((owner,reader))) secured() }
  def revokeSharing(owner: String,reader: String): Unit = locked { if(sharing.remove((owner,reader))) secured() }
  /** Every membership removed at once: what `share` gave, and the members of every group of the owners' mutations
    * (MemoryOwnerRows.dissolve), whose groups and invitations stay. Each one removed advances the security epoch, as
    * its revocation does; where there is none, nothing advances. (PostgreSQL's leg of the run authority empties its
    * table of members by one TRUNCATE, whose trigger advances the epoch once for the statement, whatever the table
    * held.) */
  def revokeAllSharing(): Unit = locked { val held=sharing.size+owned.members.size; sharing.clear(); owned.members=Set.empty; secured(held) }
  def setEnabled(owner: String,value: Boolean): Unit = locked { users.get(owner).filter(_.enabled!=value).foreach { user => users(owner)=user.copy(enabled=value); secured() } }
  def leftBehind(id: UUID): Int = locked(purgedContent.getOrElse(id,0))
  /** TestPublications.stored in memory (ContractStore.storePublication): `chunks` as the claim's current-format
    * publication, without the publication's validation and without a lineage, the claim's job Complete. */
  def storePublication(c: Claim,chunks: List[IndexedChunk]): Unit = locked {
    Check(jobs.get(c.jobId).exists(j => j.state==JobState.Running && j.claim.runId==c.runId),"test","stored publication fixture job missing")
    val h=sources.values.find(_.id==c.sessionId).getOrElse(throw DomainError("test","stored publication fixture source missing"))
    val generation=UUID.randomUUID(); val view=ContentView(c.revision,Some(generation))
    // In a space of the form `text` a chunk has its owner's vector of its text: the first that was stored for it.
    val kept=storedForm(registry._2(c.profile)._1) match {
      case StoredVector.Piece => chunks
      case text: StoredVector.Text => chunks.map(indexed => indexed.copy(vector=publications.kept(text,c.owner,indexed.chunk.id,indexed.chunk.text,indexed.vector)))
    }
    planted(generation,generations.collect { case (id,value) if value.sessionId==c.sessionId => id }.toSet,kept,c.jobId,c.runId)
    h.indexed=Some(c.revision); published(h.id)=(view,c.snapshot,c.profile)
    generations(generation)=Publication(c.sessionId,view,Some(PassageFormat.ContextAwareProblems),kept,None)
    val j=jobs(c.jobId); j.state=JobState.Complete; j.error=None; j.until=None; failedStages.remove(c.jobId); ()
  }
  /** ContractStore.textVectors: of the configured space. */
  def textVectors: Set[(String,String)] = locked {
    val id=space.id
    publications.textVectors.keysIterator.collect { case (`id`,owner,key) => (owner,key) }.toSet
  }
  /** ContractStore.register: the profiles of `declared` registered, and nothing else of a start. */
  def register(declared: IndexProfileCatalog): Unit = locked { registry=declared.profiles.foldLeft(registry)(registered) }
  def continuationRecords: Map[(UUID,UUID),(UUID,UUID)] = locked(continuations.toMap)
  def spaceChangeRecords: List[EmbeddingSpaceChange.Record] = locked(spaceChanges.toList)
  def runOf(job: UUID): UUID = locked(jobs(job).claim.runId)
  def retainTarget(owner: String,profile: String): Unit = locked {
    Check.text(profile,256)
    targets(owner)=OwnerTarget(profile,if(sources.values.exists(_.owner==owner)) target(owner).epoch+1 else 0)
  }
  /** ContractStore.ingestLegacy: `r` stored, the rules of an ingest judged of `r` with a start of the domain. */
  def ingestLegacy(owner: String,r: IngestRequest): IngestReceipt = ingest(owner,r,LegacyStart.judged(r))
  def headSnapshot(reader: String,id: UUID): IngestRequest = locked {
    val h=head(reader,id)
    externalFileSnapshot(h.request,id,h.revision)
  }
  def revisionKeepsRaw(reader: String,id: UUID): Boolean = locked {
    head(reader,id).request.files.nonEmpty || revisions.iterator.exists { case ((source,_),request) => source==id && request.files.nonEmpty }
  }
  def attemptKeepsRaw(id: UUID): Boolean = locked(memoryUploads.attempts(id).storesNativeRaw)
  def storedAttemptHash(id: UUID): Array[Byte] = locked(memoryUploads.attempts(id).extents.get.sha.clone())
  def publish(c: Claim,chunks: List[IndexedChunk]): Boolean = publishProblems(c,ProblemsPublication.rows(TestPublications.from(c,chunks)))
  /** What is left for retirement (ContractStore.retirements): the queued generations and the search entries a
    * retirement would remove. */
  def pendingRetirements: Int = locked(retirementQueue.size+sources.values.iterator.map { h => val (origins,kept)=held(h.id); publications.superseded(origins,kept).size }.sum)
  def searchRows: SearchRows = locked(publicationSearchRows)
  /** ContractStore.vectorWidths: of the session's generations that a publication switched to, the pieces that have a
    * search entry. */
  def vectorWidths(session: UUID): Set[Int] = locked(generations.valuesIterator.filter(_.sessionId==session).flatMap(_.chunks).collect { case indexed if publications.searchable(indexed.chunk.id) => indexed.vector.size }.toSet)
  /** The generation the job's current run has staged (ContractStore.staged) and the references of that run
    * (ContractStore.references). */
  def stagedGeneration(job: UUID): Option[UUID] = locked {
    jobs.get(job).flatMap(current => publications.stagingPoints.collectFirst { case (`job`,Some(run),point) if run==current.claim.runId => point.generation })
  }
  def resumeHint(job: UUID): Option[String] = locked(jobs(job).range.map(_.toString))
  def referenceRecords(job: UUID): Map[(IndexingStage,Int,Int),(UUID,Int,Int)] = locked(jobs.get(job).fold(Map.empty)(current => referenceRecords(job,current.claim.runId)))
  def referenceRecords(job: UUID,run: UUID): Map[(IndexingStage,Int,Int),(UUID,Int,Int)] = locked {
    publications.references.iterator.collect { case (referrer,reference) if referrer._1==job && referrer._2==run =>
      (referrer._3,referrer._4,referrer._5) -> (reference.source._1,reference.source._4,reference.source._5)
    }.toMap
  }
  def uploadRecord(id: UUID): Option[UploadRecord] = locked(memoryUploads.attempts.get(id).map(a => UploadRecord(a.number,a.phase,a.cleaned)))
  def stagedMessages(id: UUID): Int = locked(memoryUploads.attempts.get(id).filter(_.owns).fold(0)(_.received.map(_.messages.size).sum))
  def uploadPayloadHeld(id: UUID): Boolean = locked(memoryUploads.attempts.get(id).exists { a =>
    val stored=a.revision
    stored.messages.nonEmpty || stored.files.exists(_.content.nonEmpty) || a.hasDigestState || a.chain.nonEmpty
  })
  def headPayloadHeld(id: UUID): Boolean = locked(sources.values.exists(h => h.id==id && (h.request.messages.nonEmpty || h.request.files.nonEmpty)))
  def liveUploads(owner: String): Int = locked(memoryUploads.attempts.valuesIterator.count(a => a.owner==owner && memoryUploads.live(a)))
  /** A publication stored without its validation, as a generation without a lineage (ContractStore.storePublication):
    * its pieces' entries in the place of every entry of the session, and its tags; `job` and `run` published it. */
  private def planted(generation: UUID,replaced: Set[UUID],chunks: List[IndexedChunk],job: UUID,run: UUID): Unit = {
    publishers(generation)=(job,run)
    publications.entries.filterInPlace((_,posting) => !replaced(posting.origin))
    chunks.zipWithIndex.foreach((indexed,ordinal) => publications.entries(indexed.chunk.id)=MemoryPublications.Posting(generation,Some(ordinal)))
    plantedTags(generation)=chunks.flatMap(_.chunk.tags).distinct
  }
  /** What the store keeps to answer searches from (ContractStore.searchRows): its search entries, and the generated
    * tags it reads for published generations, one for each distinct tag of a lineage and of a generation without one. */
  private def publicationSearchRows: SearchRows = SearchRows(publications.entries.size,publications.tagCounts.valuesIterator.map(_.size).sum+plantedTags.valuesIterator.map(_.size).sum)
  private val publishers=mutable.Map.empty[UUID,(UUID,UUID)]
  private val plantedTags=mutable.Map.empty[UUID,List[String]]
  override protected def makePublications(archive: MemoryPublications.Archive): MemoryPublications =
    new MemoryPublications(config,archive) {
      override protected def beforePart(selects: MemoryWrite => Boolean): Unit =
        fault.filter(value => selects(value.operation) && faultsLeft>0).foreach { value => faultsLeft-=1; throw StorageFailure(value.failureClass,None,new MemoryFault(value.operation)) }
      override protected def missingLineage(generation: UUID): List[(Int,Int,UUID,UUID)] = publishers.get(generation) match {
        case Some((job,run)) => List((0,0,job,run))
        case None => super.missingLineage(generation)
      }
      override def generatedTags(generation: UUID): List[String] = plantedTags.getOrElse(generation,super.generatedTags(generation))
      override def dropped(generation: UUID): Unit = { super.dropped(generation); plantedTags.remove(generation); () }
      override def kept(): () => Unit = {
        val restore=super.kept(); val tags=plantedTags.toMap; val lineage=publishers.toMap
        () => { restore(); plantedTags.clear(); plantedTags++=tags; publishers.clear(); publishers++=lineage; () }
      }
      override def purged(session: UUID,jobs: Set[UUID]): MemoryPublications.Purged = {
        val gone=super.purged(session,jobs)
        publishers.filterInPlace((_,publisher) => !jobs(publisher._1))
        gone
      }
    }

  var headWrite: () => Unit = () => ()
  var rawEraseAck: () => Unit = () => ()
  var searchMutation: (String,String) => Unit = (_,_) => ()
  var partLease: () => Unit = () => ()
  override protected def afterHeadWrite(): Unit = headWrite()
  override protected def afterRawEraseAck(): Unit = rawEraseAck()
  override protected def afterSearchMutation(namespace: String,operation: String): Unit = searchMutation(namespace,operation)
  @volatile private var holding=Option.empty[(UploadPoint,() => Unit)]
  def holdAt(point: UploadPoint,hold: () => Unit): Unit = holding=Some((point,hold))
  private def at(point: UploadPoint): Unit = holding.filter(_._1==point).foreach { (_,hold) => holding=None; hold() }
  private val leases=new java.util.concurrent.ConcurrentHashMap[UUID,Instant]
  def leaseEnd(id: UUID): Option[Instant] = Option(leases.get(id))
  override protected def makeUploads(archive: MemoryUploads.Archive): MemoryUploads = new MemoryUploads(archive) {
    override protected def opening(): Unit = at(UploadPoint.Open)
    override protected def appending(): Unit = at(UploadPoint.Part)
    override protected def committing(): Unit = at(UploadPoint.Commit)
    override protected def leaseChanged(id: UUID,until: Option[Instant]): Unit = {
      partLease()
      until.fold(leases.remove(id))(end => leases.put(id,end)); ()
    }
  }
  // The contract fixture begins as a deployment already started under its configuration.
  start(ArchiveDeclaration.of(config,built),_ => ())
}
