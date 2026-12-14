package chronicle.storage.memory

import chronicle.*

import chronicle.api.*
import io.circe.Json
import java.util.UUID
import scala.collection.mutable
import scala.math.Ordering.Implicits.*

/** What the in-memory archive ([[MemoryArchive]]) keeps of publications beside the generations its readers select, and of
  * the accepted work its runs share (slice F9 of the storage ports): staged generations with the step they resume at,
  * the lineage and version of every published generation with the cut its next version continues from, the revisions'
  * epochs, and the references of runs to other runs' accepted work. Its rules are the PostgreSQL archive's: where that
  * one decides between its statements the two apply one function ([[PublicationRules]]); where its SQL decides, the rule
  * is stated again here and the contract suites hold the two together (PublicationContract, WindowReuseContract). Every
  * member is called under the archive's monitor.
  *
  * Since slice F8 it also keeps the search entries of the pieces (written by a publication's last phase, part by part,
  * read by MemorySearch) and the tag counts of every lineage. Since slice F4: the maintenance's sweep of the staged
  * generations no run continues (`sweep`), a purge's removal of a source's staged generations, versions, references and
  * revisions (`purged`), the owner's indexing choice at every part (`owned`), and the retirement a root's switch queues
  * for the generation it replaces. The two meet where a generation or its rows go: its search entries and its own
  * tags go with it (`dropped`: a staged generation deleted by a publication's start or by the sweep, a purge, the
  * retirement an explicit rebuild's publication makes), a purged source's lineages take their tag counts with them, and
  * a source's retirement removes the search entries its published generation does not hold and the tag counts of the
  * lineages it replaced (`retire`). */
private[chronicle] class MemoryPublications(config: Config,archive: MemoryPublications.Archive) {
  import MemoryPublications.*
  protected def beforePart(selects: MemoryWrite => Boolean): Unit = ()

  /** Open under the same archive lock as these rows. */
  def publicationPieces: PublicationPieces = new MemoryPublicationPieces(this,archive)

  // Accepted work shared between runs (IndexCheckpoints).
  /** The content hash of each own checkpoint that has one (`content_hash`). */
  private val contents=mutable.Map.empty[Slot,String]
  private[chronicle] final case class Reference(inputHash: String,source: Slot,outputHash: String)
  private[chronicle] val references=mutable.Map.empty[Slot,Reference]
  private def slot(claim: Claim,key: CheckpointKey): Slot = (claim.jobId,claim.runId,key.stage,key.window,key.part)
  /** Before the archive stores the claim's own checkpoint at the key's coordinates (IndexCheckpoints.write). The first
    * write of a checkpoint decides its content hash with its other columns (ON CONFLICT DO NOTHING): one first stored
    * without a hash has none, whatever a later write of the same coordinates names, and is never reused. */
  def accepting(claim: Claim,key: CheckpointKey): Unit = {
    Check(!references.contains(slot(claim,key)),"internal","checkpoint coordinates hold a reference")
    if(archive.accepted(slot(claim,key)).isEmpty) key.contentHash.foreach(content => contents(slot(claim,key))=content)
  }
  def keepCheckpointHashes(): () => Unit = MemoryUnit.map(contents)
  /** The checkpoint the run's reference at the key's coordinates names, with the output it accepted
    * (IndexCheckpoints.referenced), under its three checks: the third is PublishedDecisions.names, asked with this
    * archive's own answers. */
  def referenced(claim: Claim,key: CheckpointKey): Option[Json] = references.get(slot(claim,key)).map { reference =>
    if(reference.inputHash!=key.inputHash) throw new CheckpointInputMismatch
    val stored=archive.accepted(reference.source)
    Check(stored.exists(value => IndexCheckpoints.hash(value)==reference.outputHash) &&
      PublishedDecisions.names(key,contents.get(reference.source),archive.secondSpace(claim.profile),verified(reference.source,key.input)),"internal","checkpoint reference does not name its accepted output")
    stored.get
  }
  /** PublishedDecisions.verified of the accepted work at `named` for `input`, when that is a decision
    * (PublishedDecisions.decision: of stage Annotation, at part 0; the lookup takes work of any part): its stored
    * input hash is the one computed again for the run that holds it, from its job's profile and its job's revision.
    * Of that rule's three conditions this archive decides the third alone: every reference here names work of a job
    * of the claim's session and annotation identity, since only the lookup records one (`reuse`). A named decision
    * without its job, of another session or of another annotation identity is a state that this archive does not
    * have, and nothing is decided of it here. */
  private def verified(named: Slot,input: Json): Boolean = named._3==IndexingStage.Annotation && named._5==0 && {
    val job=archive.job(named._1).getOrElse(throw new IllegalStateException("the in-memory archive holds no reference to a decision without its job"))
    archive.acceptedInput(named).contains(PublishedDecisions.inputHash(named._2,job.profile,job.binding,job.digest,named._4,input))
  }
  /** The run of the lineage's root for a published generation, and whether `run` published a version of that lineage up
    * to the published one (IndexCheckpoints.reusableQuery's `published`). */
  private def publishedLineage(session: UUID): Option[(Version,UUID)] = for {
    published <- archive.published(session); version <- versions.get(published.generation); root <- versions.get(version.lineage)
  } yield (version,root.run)
  /** The own checkpoints of `stage` that carry a content hash, of jobs of `session` and of runs other than `excluded`,
    * that `matching` admits by their job and that hash, in the order of IndexCheckpoints.reusableQuery: first what the
    * published lineage accepted (a run of one of its versions up to the published one, or a checkpoint its root's run
    * took by reference), then the newest revision's, then by job, run, window and part. */
  private def candidates(session: UUID,excluded: (UUID,UUID),stage: IndexingStage)(matching: (Queued,String) => Boolean): List[Slot] = {
    val lineage=publishedLineage(session)
    def accepted(candidate: Slot): Boolean = lineage.exists { (published,root) =>
      versions.values.exists(version => version.run==candidate._2 && version.lineage==published.lineage && version.version<=published.version) ||
        references.exists((referrer,reference) => referrer._2==root && reference.source==candidate)
    }
    val found=contents.iterator.collect { case (candidate,hash) if candidate._3==stage && (candidate._1,candidate._2)!=excluded => (candidate,hash) }
      .flatMap((candidate,hash) => archive.job(candidate._1).filter(job => job.session==session && matching(job,hash)).map(candidate -> _.revision)).toList
    // PostgreSQL orders uuids by their bytes, as their texts order.
    found.sortBy { case (candidate,revision) => (!accepted(candidate),-revision,candidate._1.toString,candidate._2.toString,candidate._4,candidate._5) }.map(_._1)
  }
  /** Phase W on a miss (IndexCheckpoints.reuse): the own checkpoint that another run of the claim's source and profile
    * accepted for the key's content hash and stage, the published lineage's first (a run of one of its versions up to the
    * published one, or a checkpoint its root's run took by reference), then the newest revision's, then by job, run,
    * window and part; recorded as the run's reference at the key's coordinates. A confirmed owner rebuild's run takes none. */
  def reuse(claim: Claim,key: CheckpointKey): Option[Json] = key.contentHash.filterNot(_ => archive.rebuilding(claim)).flatMap { content =>
    candidates(claim.sessionId,(claim.jobId,claim.runId),key.stage)((job,hash) => job.profile==claim.profile && hash==content).headOption
      .flatMap(found => archive.accepted(found).map(recorded(claim,key,found,_)))
  }
  /** The run's reference at the key's coordinates to the checkpoint `found`, which holds `value`. */
  private def recorded(claim: Claim,key: CheckpointKey,found: Slot,value: Json): Json = {
    val at=slot(claim,key)
    MemoryUnit.run(MemoryUnit.entries(references,List(at))) {
      references(at)=Reference(key.inputHash,found,IndexCheckpoints.hash(value))
      value
    }
  }
  /** PublishedDecisions.published: what a job reads of its source's publication at the beginning of phase W. */
  def content(claim: Claim): Option[PublishedContent] = for {
    published <- archive.published(claim.sessionId)
    if !archive.rebuilding(claim) && archive.identity(claim.profile).contains(published.profile)
    (epoch,count) <- revisions.get((claim.sessionId,published.revision)); (claimed,messages) <- revisions.get((claim.sessionId,claim.revision))
    if published.revision==claim.revision || (epoch.nonEmpty && epoch==claimed && count<=messages)
  } yield PublishedContent(published.generation,published.revision,count)
  /** PublishedDecisions.chain of a published generation: its versions in their order, each with its number, the
    * window at which its run's decisions begin, its job and its run. Every chain here is whole: a publication's switch writes a version with its job, its run and its
    * parent, and nothing takes one away but a purge of the source. So the rule's refusal of a chain that is not whole
    * is not stated here, and a published generation that this archive holds without its publisher is no state of it. */
  private def chain(generation: UUID): List[(Int,Int,UUID,UUID)] = versions.get(generation) match {
    case Some(published) => versions.values.filter(version => version.lineage==published.lineage && version.version<=published.version).toList.sortBy(_.version)
      .map(version => (version.version,version.first,version.job,version.run))
    case None => missingLineage(generation)
  }
  protected def missingLineage(generation: UUID): List[(Int,Int,UUID,UUID)] =
    throw new IllegalStateException("the in-memory archive holds no published generation without the run that published it")
  /** PublishedDecisions.held: the decision that the run `run` of the job `job` holds for the key's input at the key's
    * window, or what it has there instead. Its own decision, when that is verified for the input; else, having none,
    * its reference there, when the reference's input hash is the one computed for the holding run and the input and
    * the work that it names is a decision verified for the input. That the named work holds the output which the
    * reference recorded is not compared: a checkpoint here is never changed, and one that differs is no state of this
    * archive. */
  private def held(job: UUID,run: UUID,key: CheckpointKey): Either[(UnmatchedDecision.Held,UnmatchedDecision.Matched,Boolean),Slot] = {
    import UnmatchedDecision.{Held,Matched}
    val at: Slot=(job,run,IndexingStage.Annotation,key.window,0)
    if(archive.accepted(at).nonEmpty) { if(verified(at,key.input)) Right(at) else Left((Held.Own,Matched.Nothing,contents.contains(at))) }
    else references.get(at) match {
      case None => Left((Held.Nothing,Matched.Nothing,false))
      case Some(reference) =>
        val holder=archive.job(job).getOrElse(throw new IllegalStateException("the in-memory archive holds no reference without its job"))
        val stored=archive.accepted(reference.source).getOrElse(throw new IllegalStateException("the in-memory archive holds no reference without the work it names"))
        if(IndexCheckpoints.hash(stored)!=reference.outputHash) throw new IllegalStateException("the in-memory archive holds no reference to work of another output")
        if(reference.inputHash!=PublishedDecisions.inputHash(run,holder.profile,holder.binding,holder.digest,key.window,key.input)) Left((Held.Reference,Matched.Nothing,contents.contains(reference.source)))
        else if(verified(reference.source,key.input)) Right(reference.source) else Left((Held.Reference,Matched.Input,contents.contains(reference.source)))
    }
  }
  /** IndexCheckpoints.decision after the run's own accepted work held nothing (MemoryArchive.windowDecision): where no
    * second embedding space of the claim's annotation identity is registered, `reuse` and nothing else; where one is,
    * PublishedDecisions.read. Nothing for a confirmed owner rebuild's run; else the first of the published
    * decision (a job of another space: the published generation's profile is a registered profile of the claim's
    * annotation identity on another embedding space; at every window), the decision of a run that the run continues,
    * the nearest first, each asked once (a window that is not of published content), and the lookup by content hash
    * over the registered profiles of the claim's annotation identity (a window that is not expected): a candidate
    * is a decision (at part 0, where `reuse` takes work of any part), its content hash is the key's for a job of the
    * claim's profile and the one of the key's input under its own profile for another job, and one of another
    * profile is taken only when it is verified for the input. What is taken is recorded as the run's reference to
    * the decision itself. */
  def decision(claim: Claim,key: CheckpointKey,published: Boolean): WindowDecision =
    if(!archive.secondSpace(claim.profile)) reuse(claim,key).fold(WindowDecision.Undecided)(WindowDecision.Reused(_))
    else if(archive.rebuilding(claim)) WindowDecision.Undecided
    else {
      val profiles=archive.identity(claim.profile)
      val compared=archive.published(claim.sessionId).filter(publication => profiles.get(publication.profile).exists(_!=profiles(claim.profile))).map { publication =>
        val (version,_,job,run)=chain(publication.generation).findLast(_._2<=key.window).getOrElse(throw new IllegalStateException("the in-memory archive holds no chain without a version from window 0"))
        held(job,run,key).left.map((stored,matched,content) => UnmatchedDecision(publication.generation,Some(version),stored,matched,content))
      }
      val expected=published && compared.nonEmpty
      def continued(from: (UUID,UUID),followed: Set[(UUID,UUID)]): LazyList[(UUID,UUID)] =
        archive.continued(from._1,from._2).filterNot(followed).fold(LazyList.empty)(next => next #:: continued(next,followed+next))
      def byContent: Option[Slot] = key.contentHash.flatMap { own =>
        candidates(claim.sessionId,(claim.jobId,claim.runId),IndexingStage.Annotation)((job,hash) => profiles.contains(job.profile) && hash==(if(job.profile==claim.profile) own else IndexCheckpoints.content(job.profile,key.input)))
          .find(candidate => candidate._5==0 && (archive.job(candidate._1).exists(_.profile==claim.profile) || verified(candidate,key.input)))
      }
      compared.flatMap(_.toOption)
        .orElse(if(published) None else continued((claim.jobId,claim.runId),Set((claim.jobId,claim.runId))).map((job,run) => held(job,run,key)).collectFirst { case Right(found) => found })
        .orElse(if(expected) None else byContent)
        .map(found => WindowDecision.Reused(recorded(claim,key,found,archive.accepted(found).getOrElse(throw new IllegalStateException("the in-memory archive took a decision that it does not hold")))))
        .getOrElse(compared.flatMap(_.left.toOption).filter(_ => expected).fold(WindowDecision.Undecided)(WindowDecision.Unmatched(_)))
    }
  /** The run's references of one window and stage removed, and the content hashes of its own checkpoints there
    * (IndexCheckpoints.discard); discarded embedding parts may be what the run's staged pieces were written from, which
    * are then written again (PassageStorage.invalidatePieces). Returns the references removed. */
  def discarded(claim: Claim,stage: IndexingStage,window: Int): Int = {
    def own(candidate: Slot): Boolean = candidate._1==claim.jobId && candidate._2==claim.runId && candidate._3==stage && candidate._4==window
    val removed=references.keys.filter(own).toList
    references--=removed; contents--=contents.keys.filter(own).toList
    if(stage==IndexingStage.Embedding) staged(claim.jobId,claim.runId).filter(_.point.phase==StagedPhase.Pieces).foreach { staging => staging.point=staging.point.copy(step=0,invalid=true); staging.stamp=UUID.randomUUID() }
    removed.size
  }
  /** The own checkpoints that the references of the runs `by` selects name: what such a run reads by reference. */
  def named(by: Slot => Boolean): Set[Slot] = references.iterator.collect { case (referrer,reference) if by(referrer) => reference.source }.toSet
  /** The archive removed the own checkpoints `removed` (embedding parts of ended runs): the references that name them
    * go with them, as in the one statement of IndexCheckpoints.removeEnded, and their content hashes. */
  def unnamed(removed: Set[Slot]): Unit = { references.filterInPlace((_,reference) => !removed(reference.source)); contents--=removed }
  // Search entries (ch_search_chunks) and the tags of what is published (ch_lineage_tags, ch_generation_tags).
  /** Presence and the writer's provenance and ranking key are one fact. A missing entry is not an unknown ordinal. */
  private[chronicle] val entries=mutable.Map.empty[UUID,Posting]
  /** A lineage's pieces per tag at its latest version. */
  private[chronicle] val tagCounts=mutable.Map.empty[UUID,scala.collection.immutable.TreeMap[String,Long]]
  private def counts(pieces: Iterable[IndexedChunk]): Map[String,Long] = pieces.toList.flatMap(_.chunk.tags.distinct).groupMapReduce(identity)(_ => 1L)(_+_)
  def searchable(chunk: UUID): Boolean = entries.contains(chunk)
  /** The generated tags of a published generation (GenerationRows.tags): its lineage's tags that a piece carries. */
  def generatedTags(generation: UUID): List[String] = versions.get(generation).toList.flatMap(version => tagCounts.get(version.lineage).toList.flatMap(_.keys))
  /** The search entries a retirement of a source is to remove (PassageStorage.retire, retireRange): those of its
    * generations `origins` that are no piece in `kept`, the pieces its published generation holds. */
  private[chronicle] def superseded(origins: Set[UUID],kept: Set[UUID]): Set[UUID] = entries.collect { case (chunk,posting) if origins(posting.origin) && !kept(chunk) => chunk }.toSet
  /** A source's retirement (PostgresArchive.retire): the superseded search entries of its generations go, and the tag
    * counts of the lineages of `replaced`, the generations whose queued retirement this completes, unless `published`,
    * the source's published generation, is a version of the lineage (PassageStorage.retireLineage). */
  def retire(origins: Set[UUID],kept: Set[UUID],replaced: Set[UUID],published: Option[UUID]): Unit = {
    entries--=superseded(origins,kept)
    val current=published.flatMap(versions.get).map(_.lineage)
    tagCounts--=replaced.flatMap(versions.get).map(_.lineage).filterNot(current.contains)
  }
  /** What goes with a generation, or with its rows: every search entry it wrote and its own tags (a staged generation
    * deleted, a purge, the retirement an explicit rebuild's publication makes). */
  def dropped(generation: UUID): Unit = { entries.filterInPlace((_,posting) => posting.origin!=generation); () }

  // Revisions and their epochs (EpochWriter).
  /** A revision's epoch (None: no line-aligned layout, as a legacy revision) and its message count. */
  private val revisions=mutable.Map.empty[(UUID,Int),(Option[UUID],Int)]
  /** Ingest's layout decision, stated again from EpochWriter (`epochSafe`, `prefixEnd`): a revision of one file whose raw
    * is empty or ends with a newline has an epoch; it continues its predecessor's when that one has one, the file is the
    * same path, the predecessor's messages are its first ones and the predecessor's raw is the start of its raw. */
  def ingested(session: UUID,revision: Int,previous: Option[IngestRequest],request: IngestRequest): Unit = {
    def safe(value: IngestRequest): Boolean = value.files.size==1 && (value.files.head.content.isEmpty || value.files.head.content.endsWith("\n"))
    def chain(messages: Iterator[Message]): Seq[Byte] = MessageChain.extend(MessageChain.initial,messages).toSeq
    val epoch=Option.when(safe(request)) {
      val continued=for {
        head <- previous; (epoch,count) <- revisions.get((session,revision-1)); headEpoch <- epoch
        if request.files.head.path==head.files.head.path && request.messages.size>=count && chain(request.messages.iterator.take(count))==chain(head.messages.iterator) &&
          request.files.head.content.startsWith(head.files.head.content)
      } yield headEpoch
      continued.getOrElse(UUID.randomUUID())
    }
    revisions((session,revision))=(epoch,request.messages.size)
  }
  /** Message and layout checks for an external continuation. The placement checks the file's path and raw prefix. */
  def continuing(session: UUID,revision: Int,previous: Option[IngestRequest],request: IngestRequest): Option[UUID] = {
    def chain(messages: Iterator[Message]): Seq[Byte] = MessageChain.extend(MessageChain.initial,messages).toSeq
    for {
      head <- previous; (epoch,count) <- revisions.get((session,revision)); headEpoch <- epoch
      if request.messages.size>=count && chain(request.messages.iterator.take(count))==chain(head.messages.iterator)
    } yield headEpoch
  }
  def storedLayout(session: UUID,revision: Int,epoch: Option[UUID],messages: Int): Unit = revisions((session,revision))=(epoch,messages)
  /** A revision that an upload committed (PostgresUploads.commit): stored in the epoch its attempt wrote, the head's for
    * an append and one of its own for a replacement, whatever its content. */
  def stored(session: UUID,revision: Int,epoch: UUID,messages: Int): Unit = revisions((session,revision))=(Some(epoch),messages)
  /** The epoch that holds the revision, when it is stored as the lines of one raw file. */
  def epochOf(session: UUID,revision: Int): Option[UUID] = revisions.get((session,revision)).flatMap(_._1)

  // Published generations: lineage, version and cut (ch_generations.lineage, lineage_version; ch_generation_lineage).
  /** `job` and `run` published it; `first`: the window at which its run's decisions begin (0 for a root, its parent's
    * last window for a later version). */
  private[memory] final case class Version(session: UUID,job: UUID,run: UUID,lineage: UUID,version: Int,first: Int,cut: Option[Json],pieces: Int,parent: Option[UUID])
  private val versions=mutable.Map.empty[UUID,Version]
  private[memory] def pieceVersion(generation: UUID): Option[Version] = versions.get(generation)
  private[memory] def previousPieceVersion(pin: SessionProjection.LineagePin): Option[(UUID,Version)] =
    versions.iterator.find((_,value) => value.lineage==pin.id && value.version==pin.version-1)
  /** The latest version of the parent's lineage must be the parent (PassageStorage.latest). */
  private def latest(parent: PublicationParent): Unit =
    Check(versions.get(parent.generation).exists(value => value.lineage==parent.lineage && value.version==versions.values.filter(_.lineage==value.lineage).map(_.version).max),"stale-claim","the parent is no longer its lineage's latest version")
  /** PostgresArchive.publicationParent's statement, stated again: incremental publication is on; the source's published
    * generation is a version of a lineage with a cut, of the claim's profile, not retired, in a current format; its
    * revision is not above the claim's, both are revisions of one epoch and the claim's holds at least its messages; the
    * claim's run is no confirmed rebuild's and no explicit rebuild would retire the history at this publication; and the
    * cut follows the configured metadata horizon. The cut is continued by the claim's run. */
  def parent(claim: Claim): Option[PublicationParent] = if(!config.indexing.incrementalPublication) None else for {
    published <- archive.published(claim.sessionId); version <- versions.get(published.generation); cut <- version.cut
    if published.profile==claim.profile && !published.retired && published.current && published.revision<=claim.revision
    (epoch,count) <- revisions.get((claim.sessionId,published.revision)); (claimed,messages) <- revisions.get((claim.sessionId,claim.revision))
    if epoch.nonEmpty && epoch==claimed && count<=messages && !archive.rebuilding(claim) && !archive.retiring(claim)
    restored=ProblemRows.Cut.decode(cut,claim.sessionId,claim.runId)
    if restored.horizon==config.indexing.metadataHorizonWindows
  } yield PublicationParent(published.generation,version.lineage,version.version,restored)

  // Staged generations (ch_staged_generations and the rows staged under them).
  /** One staged generation: where its run continues (`point`), the run that owns it (None once abandoned: no run resumes
    * it) and the rows written so far, each kept as its first write, a closed passage's final values over it. */
  private final class Staging(var point: StagedGeneration,val job: UUID,var run: Option[UUID]) {
    var stamp=UUID.randomUUID()
    val passages=mutable.Map.empty[UUID,ProblemPassages.Passage]
    val spans=mutable.Map.empty[(UUID,Long),ProblemPassages.SpanUpdate]
    val context=mutable.Map.empty[Long,ProblemPassages.SourceSpan]
    val pieces=mutable.Map.empty[Int,ProblemRows.Piece]
    /** Written with the last part of the passages: the cut its lineage's next version continues from. */
    var cut=Option.empty[Json]
  }
  private val stagings=mutable.Map.empty[UUID,Staging]
  def kept(): () => Unit = {
    import MemoryUnit.{map,together}
    val points=stagings.valuesIterator.map { stage =>
      val (point,run,cut,stamp)=(stage.point,stage.run,stage.cut,stage.stamp)
      together(() => { stage.point=point; stage.run=run; stage.cut=cut; stage.stamp=stamp },map(stage.passages),map(stage.spans),map(stage.context),map(stage.pieces))
    }.toList
    together(map(contents),map(references),map(entries),map(tagCounts),map(revisions),map(versions),map(stagings),
      map(textVectors),map(vectorReferences),together(points*))
  }
  private def staged(job: UUID,run: UUID): Option[Staging] = stagings.values.find(staging => staging.job==job && staging.run.contains(run))
  private[memory] final class PieceStage private[MemoryPublications](value: Staging) {
    def stamp: UUID = value.stamp
    def point: StagedGeneration = value.point
    def piece(ordinal: Int): Option[ProblemRows.Piece] = value.pieces.get(ordinal)
    def searched(count: Int): Boolean = value.pieces.size==count && value.pieces.valuesIterator.forall(p => entries.get(p.chunk.id).exists(_.origin==point.generation))
  }
  private[memory] def pieceStage(job: UUID,run: UUID): Option[PieceStage] = staged(job,run).map(new PieceStage(_))
  private[chronicle] def stagingPoints: Iterator[(UUID,Option[UUID],StagedGeneration)] =
    stagings.valuesIterator.map(value => (value.job,value.run,value.point))
  /** The run's staged generation no longer belongs to it, or the claim's job is no longer Running under the claim with a
    * valid lease: the publication stops at the part (PostgresArchive.StaleStaging). */
  private final class Stale extends RuntimeException("stale staged generation",null,false,false)
  /** What every part of a publication is written under (PostgresArchive.staging): the owner's indexing admits the
    * claim, the run owns the staged generation and the claim's job is Running under the claim's fence and run with the
    * lease not ended. Not the claim's whole authority: that is the start's and the switch's. */
  private def owned(claim: Claim,staging: Staging): Unit = if(!(archive.admitted(claim) && staging.run.contains(claim.runId) && archive.leased(claim))) throw new Stale
  /** Removes a staged generation with everything staged under it, the search entries its last phase wrote among it: the
    * deletion of a generation. */
  private def delete(generation: UUID): Unit = if(stagings.remove(generation).nonEmpty) { dropped(generation); archive.generationDeleted() }
  /** The maintenance's sweep (PassageStorage.stale, abandonIfStale, deleteAbandoned): a staged generation whose job is
    * not Queued or Running with the run that staged it (the job ended or was queued again as another run) is abandoned,
    * and every abandoned one is deleted. One of a live run stays. */
  def sweep(): Unit = {
    stagings.values.foreach(staging => if(staging.run.exists(run => !archive.live(staging.job,run))) staging.run=None)
    stagings.filter(_._2.run.isEmpty).keys.toList.foreach(delete)
  }
  /** A purge of `session`, whose jobs are `jobs`: its staged generations go (deletions the archive does not count again)
    * with their search entries, and the lineage records of its generations with the lineages' tag counts, its jobs'
    * references and content hashes, and its revisions. Returns the epochs that held its revisions' content and how
    * many staged generations went. */
  def purged(session: UUID,jobs: Set[UUID]): Purged = {
    val staged=stagings.filter((_,staging) => jobs(staging.job)).keys.toList
    stagings--=staged; staged.foreach(dropped)
    tagCounts--=versions.valuesIterator.filter(_.session==session).map(_.lineage).toSet
    versions.filterInPlace((_,version) => version.session!=session)
    references.filterInPlace((referrer,reference) => !jobs(referrer._1) && !jobs(reference.source._1)); contents.filterInPlace((slot,_) => !jobs(slot._1))
    val stored=revisions.keys.filter(_._1==session).toList
    val epochs=stored.flatMap(key => revisions(key)._1).distinct.size
    revisions--=stored
    Purged(epochs,staged.size)
  }

  /** Legacy staging keeps the archive lock over its part units. Carry only the searched identity to
    * preparation and the switch; each of their joined units must obtain the archive lock anew. */
  def publish(claim: Claim,rows: ProblemRows,attempt: => MemoryAttempt): Boolean = try {
    val ready=archive.staging(claim) {
      val progress=attempt
      val parent=rows.parent
      archive.unit(stage(claim,parent)).map { (staging,resumed) =>
        if(staging.point.phase==StagedPhase.Passages) writePassages(claim,staging,rows,progress)
        val counts=staging.point.counts.getOrElse(throw DomainError("internal","staged generation without its counts"))
        if(staging.point.invalid) archive.unit { owned(claim,staging); staging.pieces.clear(); entries.filterInPlace((_,posting) => posting.origin!=staging.point.generation); staging.point=staging.point.copy(step=0,invalid=false) }
        if(staging.point.step<counts.steps) writePieces(claim,staging,counts,rows,progress)
        writeSearchEntries(claim,staging,counts.pieces,resumed,progress)
        (staging,staging.point,staging.stamp,parent)
      }
    }
    ready.exists { (staging,searched,stamp,parent) =>
      val generation=searched.generation
      val prepared=archive.preparePieces(claim,generation,() => {
        if(!stagings.get(generation).contains(staging)) throw new Stale
        owned(claim,staging)
      })
      archive.switchPieces(claim,() => stagings.get(generation).contains(staging) && staging.run.contains(claim.runId) &&
        (staging.point eq searched) && staging.stamp==stamp && MemoryPublicationPieces.ready(searched)) { (switching,pieces,journal,held) =>
        switch(claim,staging,parent,searched,stamp,prepared,switching,pieces,journal,held)
      }
    }
  } catch { case _: Stale => false }
  /** The start (PostgresArchive.stage) under the claim's whole authority: the job's staged generations of other runs are
    * abandoned; the run's own is continued or abandoned as PublicationRules.continues says; a new one is a root or the
    * next version of the parent's lineage; the job's abandoned ones are deleted. */
  private def stage(claim: Claim,parent: Option[PublicationParent]): Option[(Staging,Boolean)] = Option.when(archive.current(claim)) {
    archive.requirePolicy(claim)
    stagings.values.filter(staging => staging.job==claim.jobId && staging.run.exists(_!=claim.runId)).foreach(_.run=None)
    val horizon=config.indexing.metadataHorizonWindows
    val current=staged(claim.jobId,claim.runId)
    val other=current.filterNot(staging => PublicationRules.continues(staging.point,parent,horizon))
    other.foreach(_.run=None)
    val resumed=current.filter(_ => other.isEmpty)
    val staging=resumed.getOrElse {
      val generation=UUID.randomUUID()
      val created=new Staging(StagedGeneration(generation,StagedPhase.Passages,0,None,lineageTags=parent.isEmpty,parent=parent.map(_.generation),horizon=Some(horizon)),claim.jobId,Some(claim.runId))
      stagings(generation)=created; created
    }
    stagings.filter((_,value) => value.job==claim.jobId && value.run.isEmpty).keys.toList.foreach(delete)
    (staging,resumed.nonEmpty)
  }
  /** The passages, their spans and the Context spans (PostgresArchive.writePassages): parts of consecutive steps, each
    * written whole with the step a resumed publication starts at; the last one with the counts and the cut. */
  private def writePassages(claim: Claim,staging: Staging,rows: ProblemRows,attempt: MemoryAttempt): Unit = {
    val start=staging.point
    def written(next: StagedGeneration,cut: Option[ProblemRows.Cut])(batch: Vector[ProblemRows.Passages]): Unit = {
      owned(claim,staging)
      beforePart { case MemoryWrite.StagePassages(ordinal) => batch.exists(row => (row.opened++row.closed).exists(_.ordinal==ordinal)); case _ => false }
      import MemoryUnit.*
      val (point,previousCut)=(staging.point,staging.cut)
      run(together(
        MemoryUnit.entries(staging.passages,batch.iterator.flatMap(row => (row.opened++row.closed).map(_.id))),
        MemoryUnit.entries(staging.spans,batch.iterator.flatMap(_.spans.map(span => (span.passageId,span.ordinal)))),
        MemoryUnit.entries(staging.context,batch.iterator.flatMap(_.context.map(_._1))),
        () => { staging.point=point; staging.cut=previousCut })) {
        batch.foreach { row =>
          row.opened.foreach(passage => staging.passages.getOrElseUpdate(passage.id,passage))
          row.closed.foreach(passage => staging.passages(passage.id)=staging.passages.get(passage.id).fold(passage)(first => passage.copy(initialSummary=first.initialSummary)))
          row.spans.foreach(span => staging.spans.getOrElseUpdate((span.passageId,span.ordinal),span))
          row.context.foreach((ordinal,span) => staging.context.getOrElseUpdate(ordinal,span))
        }
        if(next.counts.nonEmpty) staging.cut=cut.map(ProblemRows.Cut.json)
        staging.point=next
        attempt.advance()
      }
    }
    val batches=new PublicationRules.Batches[ProblemRows.Passages](PublicationRules.passageBytes,(batch,step) => written(start.copy(step=step),None)(batch))
    val replayed=rows.passages(start.step) { (step,value) =>
      value.opened.foreach(p => batches.add(step,ProblemRows.Passages(Vector(p),Vector.empty,Vector.empty,Vector.empty)))
      value.closed.foreach(p => batches.add(step,ProblemRows.Passages(Vector.empty,Vector(p),Vector.empty,Vector.empty)))
      value.spans.foreach(span => batches.add(step,ProblemRows.Passages(Vector.empty,Vector.empty,Vector(span),Vector.empty)))
      value.context.foreach(span => batches.add(step,ProblemRows.Passages(Vector.empty,Vector.empty,Vector.empty,Vector(span))))
    }
    written(start.copy(phase=StagedPhase.Pieces,step=0,counts=Some(replayed.counts)),replayed.cut)(batches.drain())
  }
  /** The pieces of a switched generation by ordinal, as a publication stages them: each as a piece that an append
    * writes again from that chunk, with the chunk's vector where the space stores a vector with a piece (`stored`: the
    * form `piece`), and with none where a piece takes its text's vector (the form `text`; PassageStorage.members). */
  private def pieces(content: MemoryPublication,stored: StoredVector): Vector[ProblemRows.Piece] =
    content.chunks.toVector.zip(content.links).zipWithIndex.map { case ((indexed,link),ordinal) =>
      val carried=stored match { case StoredVector.Piece => Some(indexed.vector); case _: StoredVector.Text => None }
      ProblemRows.Piece(link.passageOrdinal,ordinal,indexed.chunk,ProblemRows.Embedded.Rewritten(indexed.chunk.id,carried),link.source)
    }
  // The vectors of the spaces of the form `text` (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md,
  // SV.R6, SV.R24; ch_text_vectors_<s>).
  /** By space, owner and the key of a text (StoredVector.key): the vector that the store keeps for that owner's
    * text, the first that a publication of the owner stored for it, as the stored type holds it (StoredVector.half). */
  private[chronicle] val textVectors=mutable.Map.empty[(String,String,String),List[Double]]
  /** The vector that the space `text` keeps for `owner`'s text `value` once a piece of it with the newly accepted
    * vector `accepted` is written: the one it has, or `accepted` as the stored type rounds it, which it then has. */
  def kept(text: StoredVector.Text,owner: String,chunk: UUID,value: String,accepted: Seq[Double]): List[Double] = {
    val key=(text.space,owner,StoredVector.key(value))
    vectorReferences(chunk)=key
    textVectors.getOrElseUpdate(key,text.unit(accepted).toList.map(_.toDouble))
  }
  /** By chunk: the space, the owner and the key that the chunk's reference names (ch_text_pieces_<s>), written with
    * the piece. A chunk has its reference for as long as it is staged or has a search entry: a retirement, a purge
    * and the removal of a staged generation take the reference with what they remove ([[erase]] reads it so). */
  private[chronicle] val vectorReferences=mutable.Map.empty[UUID,(String,String,String)]
  /** The erasure of a maintenance pass (TextVectorErasure; SV.R19, SV.R20, SV.R24): every stored vector that no
    * reference names goes, those of an owner's text that no staged piece and no piece with a search entry of that
    * owner has in the space. PostgreSQL erases what its queue names, and every reference that went left its key
    * there: the same vectors. */
  def erase(): Unit = {
    val live=entries.keySet.toSet++stagings.valuesIterator.flatMap(_.pieces.valuesIterator.map(_.chunk.id))
    vectorReferences.filterInPlace((chunk,_) => live(chunk))
    val referred=vectorReferences.valuesIterator.toSet
    textVectors.filterInPlace((key,_) => referred(key))
  }
  /** A batch's piece as the store keeps it. Of the form `piece`: as it is. Of the form `text`: with its owner's
    * vector of its text, whatever was accepted for the piece itself (SV.R6): for a piece with a newly accepted
    * vector the one that [[kept]] answers; for a piece written again the one that its text has, which its parent's
    * piece refers to (SV.R8), and a text without one fails the batch as PassageStorage.unserved does. */
  private def held(claim: Claim,piece: ProblemRows.Piece,stored: StoredVector): ProblemRows.Piece = stored match {
    case StoredVector.Piece => piece
    case text: StoredVector.Text => piece.embedded match {
      case ProblemRows.Embedded.Accepted(accepted) => piece.copy(embedded=ProblemRows.Embedded.Accepted(kept(text,claim.owner,piece.chunk.id,piece.chunk.text,accepted)))
      case ProblemRows.Embedded.Rewritten(parent,_) =>
        val key=(text.space,claim.owner,StoredVector.key(piece.chunk.text))
        val vector=textVectors.getOrElse(key,throw DomainError("internal","a published piece has no reference"))
        vectorReferences(piece.chunk.id)=key
        piece.copy(embedded=ProblemRows.Embedded.Rewritten(parent,Some(vector)))
    }
  }
  /** The parent's rows, read while it is its lineage's latest version. */
  private def held(parent: PublicationParent): MemoryPublication = {
    latest(parent)
    archive.content(parent.generation).getOrElse(throw DomainError("internal","the parent's rows are gone"))
  }
  /** The pieces (PostgresArchive.writePieces): the publication reads back its staged passages' final metadata and, of its
    * parent, the pieces it writes again; parts as the passages'. */
  private def writePieces(claim: Claim,staging: Staging,counts: ProblemRows.Counts,rows: ProblemRows,attempt: MemoryAttempt): Unit = {
    val stored=new ProblemRows.Stored {
      private def parent: PublicationParent = rows.parent.getOrElse(throw DomainError("internal","a root publication has no parent's pieces"))
      def passage(ordinal: Int): ProblemRows.Final = {
        owned(claim,staging)
        staging.passages.values.find(_.ordinal==ordinal).map(value => ProblemRows.Final(value.summary,value.tags)).getOrElse(throw DomainError("internal","staged passage missing"))
      }
      def carried(ordinals: Vector[Long]): Vector[ProblemRows.Final] = if(ordinals.isEmpty) Vector.empty else {
        owned(claim,staging)
        val members=held(parent).chunks.toVector
        ordinals.map(ordinal => members.lift(Math.toIntExact(ordinal)).map(member => ProblemRows.Final(member.chunk.summary,member.chunk.tags)).getOrElse(throw DomainError("internal","the parent's piece is not its member")))
      }
      def members(from: Long,until: Long): Vector[ProblemRows.Piece] = {
        owned(claim,staging)
        pieces(held(parent),archive.stored(claim.profile)).filter(piece => piece.ordinal>=from && piece.ordinal<until)
      }
    }
    def written(step: Int)(batch: Vector[ProblemRows.Piece]): Unit = {
      owned(claim,staging)
      val vectors=archive.stored(claim.profile)
      Check(batch.forall(PublicationRules.embedded(_,archive.dimensions,vectors)),"invalid","publication embedding")
      beforePart { case MemoryWrite.StagePieces(ordinal) => batch.exists(_.ordinal==ordinal); case _ => false }
      val point=staging.point
      val stamp=staging.stamp
      val restoreVectors=vectors match {
        case StoredVector.Piece => () => ()
        case text: StoredVector.Text => MemoryUnit.together(
          MemoryUnit.entries(textVectors,batch.iterator.collect {
            case piece if piece.embedded.isInstanceOf[ProblemRows.Embedded.Accepted] => (text.space,claim.owner,StoredVector.key(piece.chunk.text))
          }),
          MemoryUnit.entries(vectorReferences,batch.iterator.map(_.chunk.id)))
      }
      MemoryUnit.run(MemoryUnit.together(restoreVectors,MemoryUnit.entries(staging.pieces,batch.iterator.map(_.ordinal)),() => { staging.point=point; staging.stamp=stamp })) {
        batch.foreach(piece => staging.pieces.getOrElseUpdate(piece.ordinal,held(claim,piece,vectors)))
        staging.point=point.copy(step=step)
        staging.stamp=UUID.randomUUID()
        attempt.advance()
      }
    }
    val batches=new PublicationRules.Batches[ProblemRows.Piece](PublicationRules.pieceBytes,(batch,step) => written(step)(batch))
    rows.pieces(staging.point.step,stored) { (step,values) => values.foreach(batches.add(step,_)) }
    written(counts.steps)(batches.drain())
  }
  /** The last phase (PostgresArchive.writeSearchRows): the ranges of the staged pieces' search entries, the one the job's
    * last transient failure stopped in alone and first (PublicationRules.resumedRange). A range is a part that is
    * refused whole or writes the entries of its staged pieces. The range of the first one that fails is where the
    * attempt stopped. */
  private def writeSearchEntries(claim: Claim,staging: Staging,total: Int,resumed: Boolean,attempt: MemoryAttempt): Unit = {
    owned(claim,staging)
    val first=if(staging.pieces.isEmpty) total else staging.pieces.keys.min
    val size=PostgresArchive.searchRowsPerStatement
    def write(from: Int): Unit = {
      owned(claim,staging)
      val until=(from+size).min(total)
      val written=staging.pieces.iterator.collect { case (ordinal,piece) if ordinal>=from && ordinal<until => piece.chunk.id -> ordinal }.toList
      try MemoryUnit.run(MemoryUnit.entries(entries,written.iterator.map(_._1))) {
        beforePart { case MemoryWrite.SearchEntries(ordinal) => ordinal>=from && ordinal<until && staging.pieces.contains(ordinal); case _ => false }
        written.foreach((id,ordinal) => entries.getOrElseUpdate(id,Posting(staging.point.generation,Some(ordinal))))
      } catch { case failed: StorageFailure => attempt.stoppedAt(from); throw failed }
    }
    val stoppedBefore=PublicationRules.resumedRange(attempt.resumeRange,resumed,first,total)
    stoppedBefore.foreach { range => write(range); attempt.advance() }
    Iterator.iterate(first)(_+size).takeWhile(_<total).filterNot(stoppedBefore.contains).foreach(write)
  }
  /** The staged rows as the generation a reader selects. */
  private def root(staging: Staging): MemoryPublication = content(staging.passages.values.toVector,staging.spans.values.toVector.map(span => (span.passageId,span.ordinal,span.span)),staging.context.toVector,staging.pieces.values.toVector,staging)
  private def content(passages: Vector[ProblemPassages.Passage],spans: Vector[(UUID,Long,ProblemPassages.SourceSpan)],context: Vector[(Long,ProblemPassages.SourceSpan)],pieces: Vector[ProblemRows.Piece],staging: Staging): MemoryPublication = {
    val ordered=passages.sortBy(_.ordinal); val ordinals=ordered.map(passage => passage.id->passage.ordinal).toMap
    val members=pieces.sortBy(_.ordinal)
    new MemoryPublication(members.map(piece => IndexedChunk(piece.chunk,piece.vector.getOrElse(throw DomainError("internal","a piece without its vector")))).toList,ordered,
      spans.map((passage,ordinal,span) => ProblemSourceSpan(ordinals.getOrElse(passage,throw DomainError("internal","a staged span without its passage")),ordinal,span)).sortBy(span => (span.passageOrdinal,span.ordinal)),
      members.map(piece => ProblemPieceLink(piece.chunk.id,piece.passageOrdinal,piece.source)),context.sortBy(_._1).map(_._2))
  }
  /** The next version of the parent's lineage (PassageStorage.switchIncremental): per kind its own ranges
    * (PublicationRules.ownRanges, over the windows before the cut that it wrote again) hold its staged rows, and
    * everything outside them the rows the parent holds there. */
  private def version(staging: Staging,parent: PublicationParent): MemoryPublication = {
    val before=held(parent)
    val rewritten=PublicationRules.rewriteWindows(parent.cut).filter((lo,_) => staging.pieces.contains(Math.toIntExact(lo))).toList
    val ranges=PublicationRules.ownRanges(parent.cut,rewritten).toMap
    def own(kind: GenerationRows.Kind,point: PublicationRules.Point): Boolean = ranges(kind).exists((from,until) => from<=point && point<until)
    import GenerationRows.Kind
    val passages=before.passages.filterNot(passage => own(Kind.Passage,(0,passage.ordinal.toLong)))++staging.passages.values.filter(passage => own(Kind.Passage,(0,passage.ordinal.toLong)))
    val ids=passages.map(passage => passage.id->passage.ordinal).toMap
    val spans=before.spans.filterNot(span => own(Kind.Span,(span.passageOrdinal,span.ordinal))).map(span => (before.passages(span.passageOrdinal).id,span.ordinal,span.source))++
      staging.spans.values.filter(span => ids.get(span.passageId).exists(ordinal => own(Kind.Span,(ordinal,span.ordinal)))).map(span => (span.passageId,span.ordinal,span.span))
    val context=before.context.zipWithIndex.map((span,ordinal) => (ordinal.toLong,span)).filterNot((ordinal,_) => own(Kind.Context,(0,ordinal)))++staging.context.filter((ordinal,_) => own(Kind.Context,(0,ordinal)))
    val members=pieces(before,StoredVector.Piece).filterNot(piece => own(Kind.Piece,(0,piece.ordinal.toLong)))++staging.pieces.values.filter(piece => own(Kind.Piece,(0,piece.ordinal.toLong)))
    content(passages,spans,context,members,staging)
  }
  /** The switch (PostgresArchive.switch): what PublicationRules.switch says of the claim's authority, the source's
    * published generation and the publication's parent. A completed one makes the staged generation, which the run must
    * still own, the source's published one with its job's completion (the archive's part), as version 0 of its own
    * lineage or as the next version of its parent's. */
  private def switch(claim: Claim,staging: Staging,parent: Option[PublicationParent],searched: StagedGeneration,stamp: UUID,
    prepared: Option[PiecesPreparationJournal.Attempt],switching: PiecesSwitch.Switch,pieces: ponygirls.retrieval.RetrievalUnit,
    journal: PiecesPreparationJournal.Journal,held: HeldOmissionReconcile.Reader): Boolean = {
    val authorized=archive.current(claim); val published=archive.published(claim.sessionId)
    val newer=authorized && published.exists(_.revision>claim.revision)
    PublicationRules.switch(authorized,newer,published.map(_.generation),parent) match {
      case PublicationRules.Switch.Refused => false
      case PublicationRules.Switch.Superseded => archive.supersede(claim); false
      case PublicationRules.Switch.Abandoned => staging.run=None; false
      case PublicationRules.Switch.Complete =>
        val generation=searched.generation
        if(!stagings.get(generation).contains(staging) || !staging.run.contains(claim.runId) || !(staging.point eq searched) ||
          staging.stamp!=stamp || !MemoryPublicationPieces.ready(searched) || searched.parent!=parent.map(_.generation) ||
          parent.exists(p => !published.exists(value => !value.retired && value.current) ||
            !versions.get(p.generation).exists(v => v.lineage==p.lineage && v.version==p.version)))
          PiecesSwitch.race("publication stage no longer has the searched write identity or parent")
        val key=PiecesPreparationJournal.Key(claim.sessionId,generation)
        archive.installPieces {
          switching.install(claim,key,PublicationPieces.Basis(published.map(_.generation),Some(stamp.toString)),searched.counts.get.pieces,
            prepared,journal,pieces,held)(archive.current(claim))
        }
        val rows=parent.fold(root(staging))(version(staging,_))
        if(!archive.switch(claim,generation,rows)) throw new PiecesSwitch.Refused
        versions(generation)=Version(claim.sessionId,claim.jobId,claim.runId,parent.fold(generation)(_.lineage),parent.fold(0)(_.version+1),parent.fold(0)(_.cut.window),staging.cut,rows.chunks.size,parent.map(_.generation))
        // A lineage's counts at its latest version: the tags of the pieces that version holds.
        tagCounts(parent.fold(generation)(_.lineage))=scala.collection.immutable.TreeMap.from(counts(rows.chunks))(using TextOrder.codePoints)
        if(parent.isEmpty) published.foreach(previous => archive.replaced(previous.generation))
        stagings.remove(generation)
        archive.completePublication(claim)
        true
    }
  }
}
private[chronicle] object MemoryPublications {
  final case class Posting(origin: UUID,ordinal: Option[Int])
  /** The coordinates of accepted work: job, run, stage, window, part. */
  type Slot=(UUID,UUID,IndexingStage,Int,Int)
  /** A job as the queue keeps it: its source, profile, revision and current run, and of its revision what the key of
    * its accepted work holds (IndexCheckpoints.key): the revision's binding id and its snapshot's digest. */
  final case class Queued(session: UUID,profile: String,revision: Int,run: UUID,binding: UUID,digest: String)
  /** A source's published generation: `current`, in a current passage format. */
  final case class Published(generation: UUID,revision: Int,profile: String,retired: Boolean,current: Boolean)
  /** What the publications read and change of the archive that holds them. */
  trait Archive {
    /** The archive's publication entry guard and outer lock for legacy staging only. */
    def staging[A](claim: Claim)(work: => Option[A]): Option[A]
    /** A boundary that also mutates archive state, not just the staged batch’s rows. */
    def unit[A](work: => A): A
    /** The claim is current (SessionArchive): the authority of a publication's start and of its switch. */
    def current(claim: Claim): Boolean
    def preparePieces(claim: Claim,generation: UUID,guard: () => Unit): Option[PiecesPreparationJournal.Attempt]
    def switchPieces(claim: Claim,validStage: () => Boolean)(work: (PiecesSwitch.Switch,ponygirls.retrieval.RetrievalUnit,PiecesPreparationJournal.Journal,HeldOmissionReconcile.Reader) => Boolean): Boolean
    def installPieces(work: => Unit): Unit
    def completePublication(claim: Claim): Unit
    /** The claim's job is Running under the claim's fence and run with the lease not ended. */
    def leased(claim: Claim): Boolean
    /** Fails `invalid` unless the claim's profile publishes passages. */
    def requirePolicy(claim: Claim): Unit
    /** The dimensions of the embedding space of the archive's process: the width of every piece that a publication
      * of that process stages (PostgresArchive.writePieces judges a piece by its own process's configuration). */
    def dimensions: Int
    /** The stored form of the vectors of the embedding space of the registered profile `profile`
      * (StoredVector.ofProfile). */
    def stored(profile: String): StoredVector
    def job(id: UUID): Option[Queued]
    def published(session: UUID): Option[Published]
    /** The rows of a switched generation that still has them. */
    def content(generation: UUID): Option[MemoryPublication]
    /** The own checkpoint at the coordinates. */
    def accepted(slot: Slot): Option[Json]
    /** The input hash with which the own checkpoint at the coordinates was accepted. */
    def acceptedInput(slot: Slot): Option[String]
    /** A profile of `profile`'s policy and descriptor is registered on another embedding space than `profile`'s
      * (PublishedDecisions.secondSpace). */
    def secondSpace(profile: String): Boolean
    /** The registered profiles of `profile`'s policy and descriptor (its annotation identity), `profile` among them,
      * each with its embedding space; none when `profile` is not registered. */
    def identity(profile: String): Map[String,String]
    /** The run that the run `run` of the job `job` continues (ch_run_continuations). */
    def continued(job: UUID,run: UUID): Option[(UUID,UUID)]
    /** The claim's run is a confirmed owner rebuild's (a member of its cohort). */
    def rebuilding(claim: Claim): Boolean
    /** An explicit rebuild would retire the source's earlier generations at the claim's publication. */
    def retiring(claim: Claim): Boolean
    /** Ends the claim's job superseded. */
    def supersede(claim: Claim): Unit
    /** Makes `generation`, holding `rows`, the published generation of the claim's source and the claim's job Complete,
      * if the claim is current; refuses rows that are no valid publication of the claim's revision (`invalid`). */
    def switch(claim: Claim,generation: UUID,rows: MemoryPublication): Boolean
    /** The owner's indexing admits the claim: on, in the claim's indexing epoch. */
    def admitted(claim: Claim): Boolean
    /** The job is Queued or Running with `run`. */
    def live(job: UUID,run: UUID): Boolean
    /** A switch replaced `generation` as its source's published one: its retirement is due. */
    def replaced(generation: UUID): Unit
    /** A generation was deleted (a staged one, by a publication's start or by the sweep): of the security epoch's list. */
    def generationDeleted(): Unit
  }
  /** What a purge removed here: the epochs of the source's revisions and its staged generations. */
  final case class Purged(epochs: Int,generations: Int)
}
