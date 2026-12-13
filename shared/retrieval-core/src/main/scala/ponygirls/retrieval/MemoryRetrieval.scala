package ponygirls.retrieval

import io.circe.Json
import java.math.{MathContext,RoundingMode}
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import ponygirls.retrieval.lexical.{LexDoc, LexicalRule, PieceMatch, RuleId, SourceSortKey, WordCandidates}

/** The indexing preferences of accounts, as an account-controlled [[MemoryRetrieval]] reads them at each call. */
trait IndexingAllowance {
  /** Whether the account allows its content to be indexed and found now. */
  def allows(owner: String): Boolean
  /** Grows at each change of `allows(owner)` and never falls: a claim taken before a change is not current after it,
    * also when the account allows again. */
  def epoch(owner: String): Long
}

/** The hand-written in-memory index: the whole of [[RetrievalUnit]] over immutable rows, one unit of work at a time; a
  * unit that fails leaves the rows untouched. It refuses what the PostgreSQL index refuses. Tests and local
  * experiments only: nothing survives the process.
  *
  * `rows`: what the index stores. Indexes over the same rows and namespace see the same sources, as two PostgreSQL
  * indexes of one database do: an index with another profile (a restart with another embedding space or corpus
  * policy), or an account-controlled index over rows written by one that was not. `candidatesPerLeg`: the candidate
  * window of a leg of a semantic or hybrid query. `indexing`: the accounts' preferences; None for an index that is
  * not account-controlled. Account-controlled Manifest uses a root-bound [[MemoryRetrieval.ManifestPolicy]] instead.
  * `clock`: the store's clock, which measures leases and expiry.
  * A query's id prefixes (`RetrievalQuery.under`) are ignored: every query reads every source of the namespace.
  *
  * Where it differs from PostgreSQL, and what therefore stays in the PostgreSQL-only suites:
  *  - Vectors. The semantic leg is always the exact scan; PostgreSQL's approximate index and the count that selects it
  *    do not exist here. Distances are computed in double precision over the single-precision components, where
  *    PostgreSQL computes in single precision: scores agree to single precision only, sources at nearly equal
  *    distances can change places, and components whose squares leave single precision (beyond about 1e19, below
  *    about 1e-23) give PostgreSQL a distance of 1 or none at all where this one stays exact.
  *  - Time and concurrency. Units of work run one at a time, those that only read among them, and a call takes no
  *    time: lock waits, a claim that skips a source another transaction holds, and a lease that ends during a
  *    publication do not occur. No unit fails by the store itself: none is too long or too large, none meets another
  *    writer, and no outcome is unknown.
  *  - Direct preferences. An account-controlled Direct index asks `indexing` at each use, also within one call: a preference that
  *    changes while a call runs can decide one part of its answer and not another (the hits and the `pending` of one
  *    `search`), which the port does not allow. `values` and `facets` instead fence observed preferences before delivery.
  *    PostgreSQL reads preferences in the statement that answers.
  *  - Refusals. An owner id that is not encodable is `invalid` here and a failure of the account library in
  *    PostgreSQL. NUL in a query text is `invalid` here and, as in the job id, run or profile of a claim or the
  *    generation of a hit, a failure of the database in PostgreSQL. PostgreSQL knows the chunks of a version by a
  *    digest of their UTF-8 bytes, so chunks that differ only in text that is not encodable are the same version to
  *    it and a `conflict` here. The size limits of PostgreSQL's rows, indexes, numbers and times are not modelled. */
final class MemoryRetrieval private (val namespace: String,val profile: Option[RetrievalProfile],candidatesPerLeg: Int,
  indexing: Option[IndexingAllowance],rows: MemoryRetrieval.Rows,clock: () => Instant,val layout: RetrievalLayout,
  manifestPolicy: Option[MemoryRetrieval.Cell[MemoryRetrieval.ManifestPolicy]]) {
  def this(namespace: String,profile: Option[RetrievalProfile],candidatesPerLeg: Int,indexing: Option[IndexingAllowance],rows: MemoryRetrieval.Rows,clock: () => Instant,layout: RetrievalLayout) =
    this(namespace,profile,candidatesPerLeg,indexing,rows,clock,layout,None)
  def this(namespace: String,profile: Option[RetrievalProfile],candidatesPerLeg: Int,indexing: Option[IndexingAllowance],rows: MemoryRetrieval.Rows,clock: () => Instant) =
    this(namespace,profile,candidatesPerLeg,indexing,rows,clock,RetrievalLayout.Direct,None)
  import MemoryRetrieval.*
  RetrievalChecks(candidatesPerLeg>0,"config","candidate window must be positive")
  RetrievalChecks.text(namespace,128)
  profile.foreach(_.validate())
  RetrievalChecks(layout==RetrievalLayout.Direct || indexing.isEmpty,"config","manifest indexing policy must belong to its memory root")
  RetrievalChecks(manifestPolicy.forall(_.rows eq rows),"config","manifest policy belongs to a different memory root")
  val controlsIndexing: Boolean = indexing.nonEmpty || manifestPolicy.nonEmpty
  private def rowsIdentity: Rows = rows
  private def allowance(joint: Joint): Option[IndexingAllowance] = manifestPolicy.map { cell => new IndexingAllowance {
    def allows(owner: String): Boolean = joint.get(cell).forOwner(owner).allowed
    def epoch(owner: String): Long = joint.get(cell).forOwner(owner).epoch
  } }.orElse(indexing)

  /** Runs `work` as one unit of work: alone, on the rows as the units before it left them; they change only when it
    * returns. A unit inside another unit of the same rows is refused. */
  def unit[A](work: RetrievalUnit => A): A = if(layout==RetrievalLayout.Direct) rows.direct(namespace) { (before,binding) =>
    val view=new View(before,indexing,binding)
    val result=work(view)
    (view.rows,result)
  } else rows.unit(joint => work(joint.view(this)))
  /** Runs `work` as one unit of work that only reads: alone as `unit` runs one, so that all its calls answer from the
    * rows as the units before it left them, and it leaves them as they were. Here it waits for the unit that is running
    * and the next one waits for it; inside another unit of the same rows it is refused. */
  def read[A](work: RetrievalReads => A): A = if(layout==RetrievalLayout.Direct)
    rows.direct(namespace)((before,binding) => (before,work(new View(before,indexing,binding))))
  else rows.unit(joint => work(joint.inspect(this)))
  /** The state of the index at `now`, for the models' readings ([[IndexState]]), read as one unit of work that only
    * reads. It is no call of the port: the index's probe is each store's own, and the three stores have it under
    * this name.
    *
    * `sources`: the sources the index is to hold at `now`, whatever profile they were last projected for: eligible,
    * not expired at `now` (compared exactly, as a claim compares) and, in an account-controlled index, allowed by
    * each owner of the head. `sources` less `embedded` is the `pending` that a semantic query at `now` reports to
    * a reader who may see every source ([[RetrievalReads.search]]). A
    * source that is not eligible, that has expired or whose owners do not all allow is in none of the four numbers.
    * `embedded`: those whose head is published under the index's profile, as that query reads a publication: one
    * of the head's version, under the profile, whose own owners each allow. `failed`: of the rest, those whose job
    * of the head under the profile was returned by a failed attempt and waits for its retry (queued, with an
    * attempt made). `pending`: the rest, whatever their job is: queued without an attempt, running, complete
    * beside a publication that is not served, or none under the profile, as for a source that was projected for
    * another profile. So `embedded`, `failed` and `pending` add up to
    * `sources`.
    *
    * One pass over the jobs and one over the sources, under the monitor of the rows: units of work wait for it,
    * and nothing interrupts it. Within the call a set of owners is asked of the preferences once. Two different
    * sets are asked at two instants, so a preference that changes while the call runs can decide one of them as it
    * was and the other as it is; PostgreSQL and ClickHouse read the preferences in the statement that answers.
    *
    * `config` for an index without a profile: it has nothing to embed with, and no state to tell. */
  def indexState(now: Instant): IndexState = {
    RetrievalChecks(layout==RetrievalLayout.Direct,"config","indexState is a Direct job probe")
    val p=profile.getOrElse(throw RetrievalError("config",IndexState.NoProfile))
    val at=EpochSeconds.fromInstant(now).value
    def assess(before: Namespace): IndexState = {
      val asked=scala.collection.mutable.Map.empty[Set[String],Boolean]
      def allows(owners: Set[String]): Boolean = asked.getOrElseUpdate(owners,allowed(owners))
      // The jobs under the profile that a failed attempt returned, by their source and its epoch.
      val returned=before.jobs.valuesIterator.collect { case job if job.profile==p.id && job.state==JobState.Queued && job.attempts>0 => (job.source,job.epoch) }.toSet
      var (sources,embedded,failed)=(0L,0L,0L)
      before.sources.foreach { (id,source) =>
        if(source.eligible && source.expiresAt.forall(_.value>at) && allows(source.owners)) {
          sources+=1
          if(source.published.flatMap(before.generations.get).exists(generation => generation.profile==p.id && generation.version==source.version && allows(generation.owners))) embedded+=1
          else if(returned((id,source.epoch))) failed+=1
        }
      }
      IndexState(sources,embedded,sources-embedded-failed,failed)
    }
    rows.direct(namespace) { (before,binding) => binding(); (before,assess(before)) }
  }

  private def rankingLimit(mode: RetrievalMode): Int = if(mode==RetrievalMode.Hybrid) candidatesPerLeg*2 else candidatesPerLeg
  private def allowed(owners: Set[String]): Boolean = indexing.forall(policy => owners.nonEmpty && owners.forall(policy.allows))
  private def executable(claim: WorkClaim): RetrievalProfile = profile.filter(_.id==claim.profile).getOrElse(throw RetrievalError("unavailable","retrieval profile not executable"))
  private def lease(seconds: Int): Unit = RetrievalChecks(seconds>0 && seconds<=RetrievalUnit.MaxLeaseSeconds,"invalid","invalid retrieval lease")
  private def leafHolds(filter: AttributeFilter.Leaf,attributes: Vector[ProjectionAttribute]): Boolean = {
    import AttributeFilter.*
    filter match {
      case Equal(key,value) => attributes.contains(ProjectionAttribute(key,value))
      case Range(key,from,to) =>
        val order=AttributeValue.byteOrder
        attributes.exists(a => a.key==key && from.forall(order.lteq(_,a.value)) && to.forall(order.lteq(a.value,_)))
    }
  }

  private final class View(var rows: Namespace,indexing: Option[IndexingAllowance],binding: () => Unit) extends RetrievalUnit {
    override def layout: RetrievalLayout = MemoryRetrieval.this.layout
    private def isManifest: Boolean = layout==RetrievalLayout.Manifest
    private def direct(): Unit = {
      RetrievalChecks(!isManifest,"config","operation requires Direct retrieval layout")
      binding()
    }
    private def manifest: MemoryManifest.State = {
      RetrievalChecks(isManifest,"config","operation requires Manifest retrieval layout")
      binding()
      rows.manifest.getOrElse(MemoryManifest.empty)
    }
    private def staged[A](work: MemoryManifest.Write => A): A = {
      val before=manifest
      val write=new MemoryManifest.Write(before,namespace,profile,indexing,clock,() => newId())
      val result=work(write)
      if(write.state ne before) rows=rows.copy(manifest=Some(write.state))
      result
    }
    private def allowed(owners: Set[String]): Boolean = indexing.forall(policy => owners.nonEmpty && owners.forall(policy.allows))
    private def epochOf(owners: Set[String]): Long = indexing.fold(0L)(policy => owners.iterator.map(policy.epoch).sum)
    private def preferenceEpoch(owners: Set[String]): Option[Long] = Option.when(allowed(owners))(epochOf(owners))
    override def incarnation(id: String): Incarnation = { SourceAdmission.checkKey(id); manifest.fence(id) }
    override def manifestHead(id: String): Option[ManifestHead] = { SourceAdmission.checkKey(id); manifest.head(id) }
    override def stageStatus(token: StageToken): StageStatus = manifest.status(namespace,token)
    override def collectionCheckpoint: Long = manifest.collected.next
    override def collectionBacklog: CollectionBacklog = manifest.collectionBacklog
    override def manifestRecords(after: Option[String],limit: Int): List[ManifestRecord] = manifest.records(after,limit)
    override def manifestPieces(id: String,pin: ManifestPin,first: Int,count: Int): Vector[ManifestPiece] = manifest.sample(id,pin,first,count)
    override def publishedVectors(id: String,pin: ManifestPin,first: Int,count: Int,deadline: ReadDeadline)(proof: HeldProof): PublishedVectors = {
      val state=manifest
      val time=deadline.start()
      time.run(state.published(namespace,id,pin,first,count,time,proof))
    }
    override def beginRestore(spec: RestoreSpec)(authority: => Option[ManifestAuthority],proof: HeldProof): RestoreToken =
      staged(_.beginRestore(spec,authority,proof))
    override def restorePart(token: RestoreToken,part: RestorePart)(authority: => Option[ManifestAuthority],proof: HeldProof): StageProgress =
      staged(_.appendRestore(token,part,authority,proof))
    override def sealRestore(token: RestoreToken,expected: StageProgress,checked: Int)(authority: => Option[ManifestAuthority],proof: HeldProof): SealProgress =
      staged(_.sealRestore(token,expected,checked,authority,proof))
    override def restore(token: RestoreToken)(authority: => Option[ManifestAuthority],proof: HeldProof): ManifestPin = {
      val before=rows
      val pin=staged(_.restore(token,authority,proof))
      if(rows ne before) updateHead(token.stage.source)
      pin
    }
    def createIncarnation(id: String,expected: Incarnation)(authorized: => Boolean): Incarnation = staged(_.create(id,expected,authorized))
    def beginStage(spec: StageSpec)(authority: => Option[ManifestAuthority]): StageToken = staged(_.begin(spec,authority))
    def stagePart(token: StageToken,part: StagePart)(authority: => Option[ManifestAuthority]): StageProgress = staged(_.append(token,part,authority))
    def sealStage(token: StageToken,expected: StageProgress,checked: Int)(authority: => Option[ManifestAuthority]): SealProgress =
      staged(_.seal(token,expected,checked,authority))
    private def updateHead(id: String): Unit = {
      val record=manifest.heads(id).record
      val d=record.description
      val target=record.mode match {
        case ManifestMode.Vectors(p,_) => p.id
        case ManifestMode.WordsOnly => ""
      }
      val source=Source(record.head.pin.version,Nil,target,record.incarnation.epoch,record.head.pin.id,
        Option.when(record.mode!=ManifestMode.WordsOnly)(record.head.pin.id),d.eligible,d.archived,d.expiresAt,record.owners,
        false,d.audience,d.attributes,Nil,record.admissionOwner)
      rows=rows.copy(sources=rows.sources.updated(id,source))
    }
    def installStage(token: StageToken)(authority: => Option[ManifestAuthority]): ManifestPin = {
      val before=rows
      val pin=staged(_.install(token,authority))
      if(rows ne before) updateHead(token.source)
      pin
    }
    def describeManifest(id: String,expected: ManifestHead,value: ManifestDescription): Unit = {
      val before=rows
      staged(_.describe(id,expected,value))
      if(rows ne before) updateHead(id)
    }
    def beginDescription(spec: DescriptionSpec): DescriptionToken = staged(_.beginDescription(spec))
    def appendDescription(token: DescriptionToken,first: Int,pairs: Vector[ProjectionAttribute]): Int = staged(_.appendDescription(token,first,pairs))
    def applyDescription(token: DescriptionToken): ManifestHead = {
      val before=rows
      val head=staged(_.applyDescription(token))
      if(rows ne before) updateHead(token.source)
      head
    }
    def abandonDescription(token: DescriptionToken): Unit = staged(_.abandonDescription(token))
    def abandonStage(token: StageToken): Unit = staged(_.abandon(token))
    def collectManifest(cursor: Long): ManifestCollection = staged(_.collect(cursor))
    def purgeManifest(id: String,expected: Incarnation): Unit = {
      val before=rows
      staged(_.purge(id,expected))
      if(rows ne before) rows=rows.copy(sources=rows.sources-id)
    }
    private def manifestParts(id: String): Iterator[MemoryManifest.Located] = manifest.pieces(manifest.heads(id))
    private def analyzed(p: MemoryManifest.Piece): Analyzed = Analyzed(p.chunk,p.doc)
    private def headPieces(id: String,source: Source): Iterator[Analyzed] =
      if(isManifest) manifestParts(id).map(p => analyzed(p.piece)) else source.input.iterator
    private def legacyTie(located: MemoryManifest.Located): Long = located.legacyOrdinal.fold(Long.MaxValue)(_.toLong)
    private def rankedHead(id: String,source: Source): Iterator[(Analyzed,Int,Long)] =
      if(isManifest) manifestParts(id).map(p => (analyzed(p.piece),p.slot,legacyTie(p)))
      else source.input.iterator.zipWithIndex.map((p,n) => (p,n,n.toLong))
    private def compatible(record: ManifestRecord,p: RetrievalProfile): Boolean = record.mode match {
      case ManifestMode.Vectors(published,_) => published==p
      case ManifestMode.WordsOnly => false
    }
    private def requiredVector(piece: MemoryManifest.Piece): List[Double] =
      piece.scoringVector.getOrElse(throw RetrievalError.unavailable(UnavailableReason.Incomplete))

    private def scopedBy(scope: RetrievalScope): (String,Source) => Boolean = {
      val admitted: Source => Boolean = scope.admission match {
        case principals: Principals =>
          Principals.check(principals)
          principals.values.foreach(encodable)
          _.audience.exists(principals.values)
        case SourceAdmission.Reader(reader) =>
          SourceAdmission.checkKey(reader)
          val enabled=rows.enabled
          val memberships=rows.memberships
          val groups=memberships.getOrElse(reader,Set.empty[String])
          source => enabled(reader) && source.admissionOwner.exists(owner =>
            enabled(owner) && (reader==owner || memberships.get(owner).exists(_.exists(groups))))
      }
      EpochSeconds.check(scope.now)
      val filters: Source => Boolean = if(scope.filters.forall(_.isInstanceOf[AttributeFilter.Equal])) {
        RetrievalChecks(scope.filters.size<=RetrievalUnit.MaxFilters,"invalid","too many retrieval filter leaves")
        val attributes=scope.filters.collect { case AttributeFilter.Equal(key,value) =>
          encodable(value.value)
          ProjectionAttribute(key,value)
        }
        source => attributes.forall(source.attributes.contains)
      } else {
        val compiled=AttributeFilter.compile(scope.filters)
        source => compiled.holds(leafHolds(_,source.attributes))
      }
      (id,source) => source.headGeneration.nonEmpty && source.eligible && (scope.includeArchived || !source.archived) &&
        source.expiresAt.forall(_.value>scope.now.value) && scope.among.forall(_.values(id)) && admitted(source) &&
        filters(source)
    }
    private def admissionPage[A: Ordering](facts: Iterator[A],after: Option[A],limit: Int)(size: A => Int): AdmissionPage[A] = {
      val order=summon[Ordering[A]]
      val candidates=facts.filter(row => after.forall(order.lt(_,row))).toVector.sorted.iterator.take(limit+1)
      AdmissionPage.bounded(candidates.map(row => (row,size(row))),limit)
    }
    private def keyBytes(key: String): Int = key.getBytes(UTF_8).length
    override def admissionAccounts(after: Option[String],limit: Int): AdmissionPage[String] = {
      AdmissionPage.checkLimit(limit)
      after.foreach(SourceAdmission.checkKey)
      admissionPage(rows.enabled.iterator,after,limit)(keyBytes)
    }
    override def admissionMemberships(after: Option[AdmissionEdge],limit: Int): AdmissionPage[AdmissionEdge] = {
      AdmissionPage.checkLimit(limit)
      after.foreach { edge => SourceAdmission.checkKey(edge.account); SourceAdmission.checkKey(edge.group) }
      given Ordering[AdmissionEdge] = Ordering.by(edge => (edge.account,edge.group))
      val edges=rows.memberships.iterator.flatMap { (account,groups) => groups.iterator.map(AdmissionEdge(account,_)) }
      admissionPage(edges,after,limit)(edge => keyBytes(edge.account)+keyBytes(edge.group))
    }
    def setAdmissionEnabled(account: String,enabled: Boolean): Unit = {
      SourceAdmission.checkKey(account)
      if(rows.enabled(account)!=enabled) rows=rows.copy(enabled=if(enabled) rows.enabled+account else rows.enabled-account)
    }
    def setAdmissionMembership(account: String,group: String,member: Boolean): Unit = {
      SourceAdmission.checkKey(account); SourceAdmission.checkKey(group)
      val old=rows.memberships.getOrElse(account,Set.empty[String])
      val groups=if(member) old+group else old-group
      if(groups!=old) rows=rows.copy(memberships=if(groups.isEmpty) rows.memberships-account else rows.memberships.updated(account,groups))
    }
    def describe(id: String,expectedVersion: String,attributes: Vector[ProjectionAttribute],audience: Set[String],eligible: Boolean,archived: Boolean,expiresAt: Option[EpochSeconds]): Unit = {
      if(isManifest) {
        sourceId(id)
        RetrievalChecks(id.nonEmpty && expectedVersion.nonEmpty,"invalid","invalid source description")
        encodable(expectedVersion)
        val value=MemoryManifest.description(ManifestDescription(attributes,audience,eligible,archived,expiresAt))
        manifest.head(id).foreach { head =>
          RetrievalChecks(head.pin.version==expectedVersion,"conflict","source head version changed")
          describeManifest(id,head,value)
        }
      } else describeDirect(id,expectedVersion,attributes,audience,eligible,archived,expiresAt)
    }
    private def describeDirect(id: String,expectedVersion: String,attributes: Vector[ProjectionAttribute],audience: Set[String],eligible: Boolean,archived: Boolean,expiresAt: Option[EpochSeconds]): Unit = {
      binding()
      sourceId(id)
      RetrievalChecks(id.nonEmpty && expectedVersion.nonEmpty,"invalid","invalid source description")
      encodable(expectedVersion)
      val pairs=ProjectionAttribute.canonical(attributes)
      audience.foreach(encodable)
      expiresAt.foreach(EpochSeconds.check)
      rows.sources.get(id).filter(_.headGeneration.nonEmpty).foreach { head =>
        RetrievalChecks(head.version==expectedVersion,"conflict","source head version changed")
        rows=rows.copy(sources=rows.sources.updated(id,head.copy(attributes=pairs,audience=audience,eligible=eligible,archived=archived,expiresAt=expiresAt)))
      }
    }
    def put(source: SourceProjection): Unit = {
      direct()
      RetrievalChecks.sourceId(source.id)
      RetrievalChecks(source.id.nonEmpty && source.version.nonEmpty && source.chunks.size<=RetrievalUnit.MaxSourceChunks && source.chunks.map(_.id).distinct.size==source.chunks.size,"invalid","invalid source projection")
      val pairs=ProjectionAttribute.canonical(source.attributes)
      source.admissionOwner.foreach(SourceAdmission.checkKey)
      source.expiresAt.foreach(EpochSeconds.check)
      val owners=if(controlsIndexing) source.owners else Set.empty[String]
      (List(source.id,source.version)++owners).foreach(encodable)
      val target=profile.fold("")(_.id)
      val old=rows.sources.get(source.id)
      val sameInput=old.exists(_.sameInput(source.chunks))
      old.foreach { held =>
        RetrievalChecks(held.version!=source.version || sameInput,"conflict","source version reused with different retrieval content")
        RetrievalChecks(!controlsIndexing || held.version!=source.version || held.owners.isEmpty || held.owners==owners,"conflict","source version reused with different indexing owners")
      }
      val changed=old.forall(held => held.version!=source.version || held.targetProfile!=target || held.headGeneration.isEmpty)
      source.audience.foreach(encodable)

      val projected=old.getOrElse(Source(source.version,Nil,target,0L,"",None,true,false,None,Set.empty,false,Set.empty,Vector.empty,Nil,None))
        .copy(eligible=source.eligible,archived=source.archived,expiresAt=source.expiresAt,owners=owners,audience=source.audience,attributes=pairs,admissionOwner=source.admissionOwner)
      if(changed) {
        // A head whose owners do not all allow indexing is parked: what was indexed before stays beside it.
        val parked= !allowed(owners)
        val analyzed=if(sameInput) projected.input else {
          // A new body, chunk order or provenance need not change the lexical input.
          val docs=scala.collection.mutable.Map.from(projected.input.iterator.map(a => a.chunk.segments -> a.doc))
          source.chunks.map { chunk =>
            (List(chunk.id,chunk.text,chunk.provenance.field)++chunk.provenance.pointer).foreach(encodable)
            val doc=docs.getOrElseUpdate(chunk.segments,{
              chunk.segments.foreach(encodable)
              LexicalRule.analyze(chunk.segments)
            })
            Analyzed(chunk,doc)
          }
        }
        val head=projected.copy(version=source.version,input=analyzed,targetProfile=target,epoch=projected.epoch+1,headGeneration=newId(),headParked=parked,indexed=if(parked) projected.indexed else analyzed)
        val superseded=rows.jobs.map((id,job) => id -> (if(job.source==source.id && job.state!=JobState.Complete) job.copy(state=JobState.Superseded,fence=job.fence+1) else job))
        rows=rows.copy(sources=rows.sources.updated(source.id,head),jobs=profile.fold(superseded)(p => superseded.updated(newId(),Job.queued(source.id,head.epoch,p.id))))
      } else rows=rows.copy(sources=rows.sources.updated(source.id,if(projected.headParked && allowed(owners)) projected.materialized else projected))
    }
    def putAll(sources: Seq[SourceProjection]): Unit = { direct(); sources.foreach(put) }
    /** The port's sentence taken literally: each source is projected over rows of its own that are then dropped, and
      * it is outstanding when that projection is refused or leaves other rows than it found. */
    def outstanding(sources: Seq[SourceProjection]): Outstanding = {
      binding()
      RetrievalChecks(sources.map(_.id).distinct.size==sources.size,"invalid","a source is asked for once")
      if(isManifest) return Outstanding(sources.iterator.filter { source =>
        try {
          sourceId(source.id)
          val d=MemoryManifest.description(ManifestDescription(source.attributes,source.audience,source.eligible,source.archived,source.expiresAt))
          !manifest.heads.get(source.id).exists { current =>
            val r=current.record
            r.head.pin.version==source.version && r.description==d && r.owners==source.owners && r.admissionOwner==source.admissionOwner &&
              (r.mode==ManifestMode.WordsOnly || profile.exists(compatible(r,_))) &&
              manifest.pieces(current).map(_.piece.chunk).sameElements(source.chunks.iterator)
          }
        } catch { case _: RetrievalError => true }
      }.map(_.id).toSet,Set.empty)
      val projection=sources.filter { source =>
        val alone=new View(rows,indexing,() => ())
        try { alone.put(source); alone.rows!=rows } catch { case _: RetrievalError => true }
      }
      val attribution=if(!controlsIndexing) Nil else sources.filter(source => rows.sources.get(source.id).flatMap(_.published).flatMap(rows.generations.get).exists(_.owners.isEmpty))
      Outstanding(projection.map(_.id).toSet,attribution.map(_.id).toSet)
    }
    def backfillPublishedOwners(id: String)(ownersForVersion: String => Set[String]): Unit = {
      direct()
      if(controlsIndexing) backfillDirect(id)(ownersForVersion)
    }
    private def backfillDirect(id: String)(ownersForVersion: String => Set[String]): Unit = {
      sourceId(id)
      for {
        source <- rows.sources.get(id)
        published <- source.published
        generation <- rows.generations.get(published) if generation.owners.isEmpty
      } {
        val owners=ownersForVersion(generation.version)
        owners.foreach(encodable)
        if(owners.nonEmpty) rows=rows.copy(generations=rows.generations.updated(published,generation.copy(owners=owners)))
        else profile.foreach { p =>
          // No replacement is outstanding when the job of the head is complete: the head is what was published.
          if(source.targetProfile==p.id && source.owners.nonEmpty && rows.jobs.values.exists(job => job.source==id && job.epoch==source.epoch && job.state==JobState.Complete))
            rows=rows.copy(sources=rows.sources.updated(id,source.copy(epoch=source.epoch+1)),jobs=rows.jobs.updated(newId(),Job.queued(id,source.epoch+1,p.id)))
        }
      }
    }
    def remove(id: String): Unit = {
      direct()
      sourceId(id)
      rows.sources.get(id).foreach { source =>
        rows=rows.copy(
          sources=rows.sources.updated(id,source.copy(eligible=false,epoch=source.epoch+1,published=None,headGeneration="",headParked=false,audience=Set.empty,indexed=Nil)),
          jobs=rows.jobs.map((jobId,job) => jobId -> (if(job.source==id) job.copy(state=JobState.Superseded,fence=job.fence+1) else job)),
          chunks=rows.chunks-id)
      }
    }
    def purge(id: String): Unit = {
      direct()
      sourceId(id)
      rows=rows.copy(sources=rows.sources-id,jobs=rows.jobs.filterNot((_,job) => job.source==id),generations=rows.generations.filterNot((_,generation) => generation.source==id),chunks=rows.chunks-id)
    }
    def purgeAll(ids: Seq[String]): Unit = { direct(); ids.foreach(purge) }
    def claim(leaseSeconds: Int,now: Instant): Option[WorkClaim] = {
      binding()
      lease(leaseSeconds)
      if(isManifest) return None
      val at=clock()
      // Back-off is kept to the microsecond and `now` read to the nearest one; the source's expiry is compared exactly.
      val retry=(if(now.getNano%NanosPerMicro>=NanosPerMicro/2) now.plusNanos(NanosPerMicro) else now).truncatedTo(ChronoUnit.MICROS)
      profile.flatMap { p =>
        def due(source: Source,job: Job): Boolean = job.epoch==source.epoch && job.profile==source.targetProfile && (job.state match {
          case JobState.Queued => job.notBefore.forall(!_.isAfter(retry))
          case JobState.Running => job.leaseUntil.exists(_.isBefore(at)) || (controlsIndexing && !job.preferenceEpoch.contains(epochOf(source.owners)))
          case JobState.Complete | JobState.Superseded => false
        })
        val claimable=for {
          (jobId,job) <- rows.jobs.toList
          source <- rows.sources.get(job.source)
          if source.targetProfile==p.id && source.eligible && source.expiresAt.forall(_.value>EpochSeconds.fromInstant(now).value) && allowed(source.owners) && due(source,job)
        } yield (jobId,job,source)
        claimable.sortBy((_,job,_) => key(job.source)).headOption.map { (jobId,job,source) =>
          val policy=epochOf(source.owners)
          val running=job.copy(state=JobState.Running,attempts=job.attempts+1,fence=job.fence+1,preferenceEpoch=Some(policy),notBefore=None,leaseUntil=Some(at.plusSeconds(leaseSeconds)))
          rows=rows.copy(jobs=rows.jobs.updated(jobId,running))
          WorkClaim(jobId,job.source,source.version,job.epoch,running.fence,job.run,job.profile,source.raw,running.attempts,policy)
        }
      }
    }
    private def current(claim: WorkClaim,at: Instant): Boolean = {
      binding()
      sourceId(claim.sourceId); encodable(claim.version)
      !isManifest && rows.sources.get(claim.sourceId).exists { source =>
        source.epoch==claim.epoch && source.targetProfile==claim.profile && source.eligible && source.version==claim.version && source.raw==claim.chunks &&
          source.expiresAt.forall(_.value>EpochSeconds.fromInstant(at).value) && preferenceEpoch(source.owners).contains(claim.preferenceEpoch)
      } && rows.jobs.get(claim.jobId).exists { job =>
        job.source==claim.sourceId && job.epoch==claim.epoch && job.profile==claim.profile && job.fence==claim.fence && job.run==claim.run &&
          (!controlsIndexing || job.preferenceEpoch.contains(claim.preferenceEpoch)) && job.state==JobState.Running && job.leaseUntil.exists(_.isAfter(at))
      }
    }
    private def requireCurrent(claim: WorkClaim,at: Instant): Unit = RetrievalChecks(current(claim,at),"stale-claim","retrieval claim no longer current")
    def requireCurrent(claim: WorkClaim): Unit = requireCurrent(claim,clock())
    def renew(claim: WorkClaim,leaseSeconds: Int): Unit = {
      val at=clock()
      requireCurrent(claim,at); lease(leaseSeconds)
      rows=rows.copy(jobs=rows.jobs.updated(claim.jobId,rows.jobs(claim.jobId).copy(leaseUntil=Some(at.plusSeconds(leaseSeconds)))))
    }
    def accepted(claim: WorkClaim,firstOrdinal: Int,count: Int): Option[List[List[Double]]] = {
      requireCurrent(claim,clock())
      RetrievalChecks(firstOrdinal>=0 && count>0 && firstOrdinal.toLong+count<=claim.chunks.size,"invalid","invalid accepted batch range")
      val held=rows.jobs(claim.jobId).accepted
      val found=(firstOrdinal until firstOrdinal+count).toList.flatMap(held.get)
      Option.when(found.size==count)(found.map(_.vector))
    }
    def accept(claim: WorkClaim,firstOrdinal: Int,vectors: List[List[Double]]): Unit = {
      requireCurrent(claim,clock())
      val p=executable(claim)
      RetrievalChecks(firstOrdinal>=0 && vectors.nonEmpty && firstOrdinal.toLong+vectors.size<=claim.chunks.size,"invalid","invalid accepted batch range")
      val job=rows.jobs(claim.jobId)
      val accepted=vectors.zipWithIndex.foldLeft(job.accepted) { case (held,(vector,i)) =>
        val offered=Accepted(stored(vector,p.space.dimensions),RetrievalChecks.hash(Json.arr(vector.map(Json.fromDoubleOrNull)*).noSpaces))
        val kept=held.getOrElse(firstOrdinal+i,offered)
        RetrievalChecks(kept.digest==offered.digest,"conflict","accepted embedding batch changed")
        held.updated(firstOrdinal+i,kept)
      }
      rows=rows.copy(jobs=rows.jobs.updated(claim.jobId,job.copy(accepted=accepted)))
    }
    def publish(claim: WorkClaim): String = {
      binding()
      sourceId(claim.sourceId); encodable(claim.version)
      val completed=for {
        source <- rows.sources.get(claim.sourceId)
        if source.epoch==claim.epoch && source.version==claim.version && source.raw==claim.chunks && source.targetProfile==claim.profile && source.eligible
        job <- rows.jobs.get(claim.jobId)
        if job.source==claim.sourceId && job.fence==claim.fence && job.run==claim.run && job.state==JobState.Complete && (!controlsIndexing || job.preferenceEpoch.contains(claim.preferenceEpoch))
        if preferenceEpoch(source.owners).contains(claim.preferenceEpoch)
        generation <- source.published
      } yield generation
      completed.getOrElse {
        requireCurrent(claim,clock())
        val p=executable(claim)
        val job=rows.jobs(claim.jobId)
        RetrievalChecks(job.accepted.size==claim.chunks.size,"incomplete-generation","cannot publish partial retrieval generation")
        val generation=newId()
        val source=rows.sources(claim.sourceId)
        val head=if(controlsIndexing && source.headParked) source.materialized else source
        val chunks=head.indexed.zipWithIndex.flatMap((chunk,ordinal) => job.accepted.get(ordinal).map(accepted => Embedded(chunk,accepted.vector)))
        rows=rows.copy(sources=rows.sources.updated(claim.sourceId,head.copy(published=Some(generation))),
          jobs=rows.jobs.updated(claim.jobId,job.copy(state=JobState.Complete,leaseUntil=None)),
          generations=rows.generations.updated(generation,Generation(claim.sourceId,head.version,p.id,p.space.id,head.owners,head.indexed.size)),
          chunks=rows.chunks.updated(claim.sourceId,Publication(generation,p.id,chunks)))
        generation
      }
    }
    def fail(claim: WorkClaim,now: Instant): Option[Instant] = Option.when(current(claim,clock())) {
      val retryAt=now.plusNanos(RetrievalUnit.retryDelay(claim.attempt).toNanos).truncatedTo(ChronoUnit.MICROS)
      rows=rows.copy(jobs=rows.jobs.updated(claim.jobId,rows.jobs(claim.jobId).copy(state=JobState.Queued,leaseUntil=None,notBefore=Some(retryAt))))
      retryAt
    }
    def search(query: RetrievalQuery,vector: Option[List[Double]]): RetrievalPage = {
      binding()
      RetrievalChecks(query.text.length<=RetrievalUnit.MaxQueryLength && query.offset>=0 && query.limit>=1,"invalid","invalid retrieval query")
      val semantic=query.mode!=RetrievalMode.Lexical
      RetrievalChecks(!semantic || query.offset<rankingLimit(query.mode),"invalid","offset exceeds candidate ranking window")
      val inScope=scopedBy(query.scope)
      def checkText(): Unit = RetrievalChecks(!query.text.contains('\u0000'),"invalid","invalid retrieval query")
      lazy val plan=LexicalRule.compileWeb(query.text)
      val scoped=rows.sources.toList.filter(inScope.tupled)
      val consent=Option.when(isManifest)(new ConsentFence)
      def readAllows(owners: Set[String]): Boolean = consent.fold(allowed(owners))(_.allows(owners))
      val result=if(!semantic) {
        checkText()
        val found=for {
          (id,source) <- scoped if readAllows(source.owners)
          // An account-controlled index reads a parked head as it was written; what was indexed before is another version.
          chunks=if(isManifest) rankedHead(id,source).map((chunk,_,tie) => (chunk,tie))
            else (if(controlsIndexing && source.headParked) source.input else source.indexed).iterator.zipWithIndex.map((p,n) => (p,n.toLong))
          (chunk,score,_) <- chunks.flatMap { (analyzed,tie) =>
            LexicalRule.evaluate(plan,analyzed.doc).map(credit => (analyzed.chunk,credit,tie))
          }.minByOption((chunk,credit,tie) => (-credit,tie,chunk.id))
        } yield RetrievalHit(id,source.version,source.headGeneration,None,None,chunk,score.toDouble)
        val ordered=found.sortBy(hit => (-hit.score,key(hit.id)))
        RetrievalPage(ordered.drop(query.offset).take(query.limit),ordered.size.toLong,CountScope.ExactMatches,None,0L)
      } else {
        val p=profile.getOrElse(throw RetrievalError.unavailable(UnavailableReason.NotConfigured))
        val wanted=stored(vector.getOrElse(throw RetrievalError.unavailable(UnavailableReason.EmbeddingFailed)),p.space.dimensions)
        checkText()
        def served(source: Source): Option[(String,Generation)] = source.published.flatMap(id => rows.generations.get(id).map(id -> _)).filter((_,generation) => generation.profile==p.id && allowed(generation.owners))
        val pending=if(isManifest) 0 else scoped.count((_,source) => allowed(source.owners) && !served(source).exists((_,generation) => generation.version==source.version))
        val published=if(isManifest) scoped.flatMap { (id,source) =>
          val record=manifest.heads(id).record
          if(!compatible(record,p) || !readAllows(record.owners)) Nil
          else {
            val dense=manifestParts(id).toVector
            val ordered=if(dense.exists(p => !p.legacyOrdinal.contains(p.slot))) dense.sortBy(p => (legacyTie(p),p.piece.chunk.id)) else dense
            ordered.iterator.zipWithIndex.map { (found,n) =>
              val piece=found.piece
              val score=if(query.mode==RetrievalMode.Hybrid) LexicalRule.evaluate(plan,piece.doc).getOrElse(0L) else 0L
              val rank=Fusion.Candidate(key(id),n,score,Vectors.cosineDistance(requiredVector(piece),wanted))
              rank -> RetrievalHit(id,source.version,record.head.pin.id,Some(p.id),Some(p.space.id),piece.chunk,0.0)
            }.toList
          }
        } else for {
          (id,source) <- scoped
          (generationId,generation) <- served(source).toList
          publication <- rows.chunks.get(id).toList if publication.generation==generationId && publication.profile==p.id
          (embedded,n) <- publication.chunks.zipWithIndex
        } yield {
          val analyzed=embedded.analyzed
          val score=if(query.mode==RetrievalMode.Hybrid) LexicalRule.evaluate(plan,analyzed.doc).getOrElse(0L) else 0L
          val rank=Fusion.Candidate(key(id),n,score,Vectors.cosineDistance(embedded.vector,wanted))
          rank -> RetrievalHit(id,generation.version,generationId,Some(publication.profile),Some(generation.space),analyzed.chunk,0.0)
        }
        val ranks=published.map(_._1)
        val nearest=ranks.groupBy(_.sourceKey).valuesIterator.map(_.minBy(c => (c.distance,c.ordinal))).toList
          .sortBy(c => (c.distance,c.key)).take(candidatesPerLeg)
        val hits=published.toMap
        val matching=if(query.mode==RetrievalMode.Hybrid) {
          val admitted=ranks.iterator.filter(_.lexical>0).map(c => PieceMatch(c.sourceKey,c.ordinal,hits(c).chunk.id,c.lexical))
          val window=WordCandidates.AllMatches.hybrid(plan,admitted,candidatesPerLeg,nearest.size==ranks.size).map(p => (p.sourceKey,p.ordinal)).toSet
          ranks.filter(c => window(c.key))
        } else Nil
        val ranked=Fusion.rank((nearest++matching).distinctBy(_.key),query.mode)
        RetrievalPage(ranked.drop(query.offset).take(query.limit).map(r => hits(r.candidate).copy(score=r.score)),ranked.size.toLong,CountScope.CandidateWindow,Some(rankingLimit(query.mode)),pending.toLong)
      }
      consent.foreach(_.verify())
      result
    }
    private final case class RankPiece(source: String,key: String,version: String,publication: Option[String],ordinal: Int,tieOrdinal: Long,
      analyzed: Analyzed,word: Option[Long],distance: Option[Double]) {
      def id: String = analyzed.chunk.id
      def tie: (String,Long,String) = (key,tieOrdinal,id)
      def credit: Long = word.getOrElse(0L)
    }

    private def installed(source: Source,consent: ConsentFence): Option[(Generation,Publication)] = source.published.flatMap { pin =>
      val g=rows.generations.getOrElse(pin,throw RetrievalError.unavailable(UnavailableReason.Incomplete))
      Option.when(consent.allows(g.owners)) {
        val publication=rows.chunks.getOrElse(g.source,throw RetrievalError.unavailable(UnavailableReason.Incomplete))
        if(publication.generation!=pin || publication.profile!=g.profile || publication.chunks.size!=g.chunkCount)
          throw RetrievalError.unavailable(UnavailableReason.Incomplete)
        (g,publication)
      }
    }

    def rank(request: RankRequest,vector: Option[List[Double]]): Ranked = {
      val time=request.deadline.start()
      time.run {
        binding()
        import RetrievalMode.*
        val mode=request.mode
        val limit=RankRequest.rankingLimit(mode,candidatesPerLeg)
        request.checkWithRestriction(limit)
        val inScope=scopedBy(request.scope)
        val embedding=Option.when(mode!=Lexical) {
          val p=profile.getOrElse(throw RetrievalError.unavailable(UnavailableReason.NotConfigured))
          val wanted=stored(vector.getOrElse(throw RetrievalError.unavailable(UnavailableReason.EmbeddingFailed)),p.space.dimensions)
          (p,wanted)
        }
        val consent=new ConsentFence
        var manifestExpected=0L
        val pieces=rows.sources.iterator.flatMap { (id,source) =>
          time.check()
          if(request.restriction.exists(!_.values(id)) || !inScope(id,source)) Iterator.empty
          else {
            val key=request.sourceOrder.key(id)
            if(mode==Lexical) {
              if(!consent.allows(source.owners)) Iterator.empty
              else rankedHead(id,source).flatMap { (chunk,n,tie) =>
                time.check()
                LexicalRule.evaluate(request.plan.get,chunk.doc).map(credit => RankPiece(id,key,source.version,None,n,tie,chunk,Some(credit),None))
              }
            } else if(isManifest) {
              val record=manifest.heads(id).record
              val (p,wanted)=embedding.get
              val vectors=compatible(record,p)
              val words=mode==Hybrid && request.reach==HybridReach.Every && request.plan.exists(_.effective)
              if((!vectors && !words) || !consent.allows(record.owners)) Iterator.empty
              else {
                if(vectors) manifestExpected=Math.addExact(manifestExpected,record.chunkCount.toLong)
                manifestParts(id).map { found =>
                  time.check()
                  val piece=found.piece
                  val distance=Option.when(vectors)(Vectors.cosineDistance(requiredVector(piece),wanted))
                  RankPiece(id,key,source.version,Some(record.head.pin.id),found.slot,legacyTie(found),analyzed(piece),None,distance)
                }
              }
            } else installed(source,consent).iterator.flatMap { (generation,publication) =>
              val (p,wanted)=embedding.get
              val compatible=generation.profile==p.id && generation.space==p.space.id
              val wordPlan=request.plan.filter(_ => mode==Hybrid)
              if(!compatible && !(request.reach==HybridReach.Every && wordPlan.exists(_.effective))) Iterator.empty
              else publication.chunks.iterator.zipWithIndex.map { (chunk,n) =>
                time.check()
                val distance=Option.when(compatible)(Vectors.cosineDistance(chunk.vector,wanted))
                RankPiece(id,key,generation.version,Some(publication.generation),n,n.toLong,chunk.analyzed,None,distance)
              }
            }
          }
        }.toVector
        // The word selector uses Int indexes; preserve the relative order within each source, including unknown-last.
        lazy val wordOrdered=if(pieces.exists(p => p.tieOrdinal!=p.ordinal.toLong)) pieces.sortBy(_.tie) else pieces
        def wordPiece(p: PieceMatch): RankPiece = wordOrdered(p.ordinal)
        def nearestOrder(piece: RankPiece): (Double,(String,Long,String)) = (piece.distance.get,piece.tie)
        val (candidates,legRows)=if(mode==Lexical) {
          (request.policy.lexical(request.plan.get,wordOrdered.zipWithIndex.map((p,n) => PieceMatch(p.key,n,p.id,p.credit))).map(wordPiece),None)
        } else {
          val embedded=pieces.filter(_.distance.nonEmpty)
          val nearest=(request.window match {
            case SemanticWindow.Chunks => embedded
            case SemanticWindow.Sources => embedded.groupBy(_.key).valuesIterator.map(_.minBy(nearestOrder)).toVector
          }).sortBy(nearestOrder).take(candidatesPerLeg)
          request.scan.requireComplete(if(isManifest) manifestExpected else embedded.size.toLong,nearest.size.toLong,candidatesPerLeg)
          val words=if(mode==Hybrid) request.plan.toVector.flatMap { plan =>
            val matching=wordOrdered.iterator.zipWithIndex.flatMap { (piece,n) =>
              time.check()
              LexicalRule.evaluate(plan,piece.analyzed.doc).map(credit => PieceMatch(piece.key,n,piece.id,credit))
            }
            // Every may include installed pieces without vectors, even when the vector leg was short.
            request.policy.hybrid(plan,matching,candidatesPerLeg,vectorCoversWordReach=nearest.size==pieces.size).map(wordPiece)
          } else Vector.empty
          val exclusions=request.excluded.filter(_.plan.effective)
          val union=LexicalRule.applyExcluded((nearest++words).distinctBy(_.tie),exclusions)(_.analyzed.doc)
          val evaluated=if(mode==Hybrid) union.map { piece =>
            time.check()
            piece.copy(word=request.plan.flatMap(LexicalRule.evaluate(_,piece.analyzed.doc)))
          } else union
          (evaluated,Some(nearest.size.toLong))
        }
        def number(ordered: Vector[RankPiece]): Map[(String,Long,String),Int] =
          ordered.iterator.zipWithIndex.map((piece,i) => piece.tie -> (i+1)).toMap
        val lexicalRanks=if(mode==Hybrid) number(candidates.sortBy(p => (-p.credit,p.tie))) else Map.empty
        val vectorRanks=if(mode==Hybrid) number(candidates.filter(_.distance.nonEmpty).sortBy(nearestOrder)) else Map.empty
        val groups=candidates.groupBy(_.key).iterator.map { (key,group) =>
          time.check()
          val best=group.map { piece =>
            val score=mode match {
              case Lexical => piece.credit.toDouble
              case Semantic => 1.0-piece.distance.get
              case Hybrid =>
                val word=if(piece.credit>0L) CandidatePolicy.reciprocal(lexicalRanks(piece.tie)) else 0.0
                word+vectorRanks.get(piece.tie).fold(0.0)(CandidatePolicy.reciprocal)
            }
            piece -> score
          }.sortBy((piece,score) => (if(mode==Semantic) piece.distance.get else -score,piece.tieOrdinal,piece.id)).take(request.perSource)
          (key,best)
        }.toVector.sortBy((key,best) => (-best.head._2,key))
        val page=request.page match {
          case RankPage.WholeWindow => groups
          case RankPage.Page(offset,count) => groups.drop(offset).take(count)
        }
        val refs=page.iterator.flatMap { (_,best) =>
          best.iterator.zipWithIndex.map { case ((piece,score),i) =>
            RankedRef(piece.source,piece.version,piece.publication,piece.ordinal,piece.id,piece.word.nonEmpty,piece.credit,piece.distance,score,i+1)
          }
        }.toList
        consent.verify()
        Ranked(refs,groups.size.toLong,if(mode==Lexical) CountScope.ExactMatches else CountScope.CandidateWindow,
          Option.when(mode!=Lexical)(limit),legRows)
      }
    }

    def members[A](request: MembersRequest,initial: A)(append: (A,MemberRef) => A): A = {
      val time=request.deadline.start()
      time.run {
        binding()
        request.check()
        val inScope=scopedBy(request.scope)
        val consent=new ConsentFence
        val clauses=request.clauses.zipWithIndex.collect { case (clause,i) if clause.plan.plan.effective =>
          val admits=scopedBy(request.scope.copy(filters=clause.filters))
          (clause.plan,clause.excluded.filter(_.plan.effective),i,admits)
        }
        val heads=request.corpus==ValueCorpus.Heads
        val scoped=rows.sources.iterator.filter { (id,source) => time.check(); inScope(id,source) }
        val result=scoped.toVector.sortBy((id,_) => request.sourceOrder.key(id)).foldLeft(initial) { case (result,(id,source)) =>
          time.check()
          val selected=if(heads) Option.when(consent.allows(source.owners))((source.version,None,() => headPieces(id,source)))
            else if(isManifest) Option.when(consent.allows(source.owners))((source.version,Some(source.headGeneration),() => headPieces(id,source)))
            else installed(source,consent).map((g,p) => (g.version,Some(p.generation),() => p.chunks.iterator.map(_.analyzed)))
          selected.fold(result) { case (version,pin,chunks) =>
            val matches=clauses.flatMap { (plan,excluded,i,admits) =>
              def veto(chunk: Analyzed): Boolean = { time.check(); excluded.exists(LexicalRule.matches(_,chunk.doc)) }
              if(!admits(id,source) || (heads && excluded.nonEmpty && chunks().exists(veto))) None
              else if(isManifest) rankedHead(id,source).filter { (chunk,_,_) => !veto(chunk) && LexicalRule.matches(plan,chunk.doc) }
                .minByOption((chunk,_,tie) => (tie,chunk.chunk.id)).map((chunk,n,_) => MemberMatch(i,n,chunk.chunk.id))
              else chunks().zipWithIndex.collectFirst {
                case (chunk,n) if !veto(chunk) && LexicalRule.matches(plan,chunk.doc) => MemberMatch(i,n,chunk.chunk.id)
              }
            }
            if(matches.isEmpty) result else append(result,MemberRef(id,version,pin,matches))
          }
        }
        consent.verify()
        result
      }
    }

    /** Every cached allowance stays current from before it is read through the first verification, giving all
      * allowances a common instant after the last observation and before verification starts. */
    private final class ConsentFence {
      private val observed=scala.collection.mutable.Map.empty[String,(Long,Boolean)]
      def allows(owners: Set[String]): Boolean = indexing.forall { policy =>
        owners.nonEmpty && owners.forall { owner =>
          observed.getOrElseUpdate(owner,(policy.epoch(owner),policy.allows(owner)))._2
        }
      }
      def verify(): Unit = indexing.foreach { policy =>
        if(observed.iterator.exists { case (owner,(epoch,_)) => policy.epoch(owner)!=epoch })
          throw RetrievalError.unavailable(UnavailableReason.IndexingPolicyChanged)
      }
    }
    private final class ValueSelection(budget: ValuesBudget) {
      private val started=System.nanoTime()
      private val limit=budget match {
        case ValuesBudget.Unrestricted => None
        case ValuesBudget.Admitted(within,charge) =>
          RetrievalChecks(within.toNanos>0L,"invalid","invalid retrieval values deadline")
          Some((within.toNanos,charge))
      }
      private val consent=new ConsentFence
      def checkTime(): Unit = limit.foreach { (within,_) =>
        if(System.nanoTime()-started>=within) throw RetrievalError.unavailable(UnavailableReason.DeadlineExceeded)
      }
      def counts(scope: RetrievalScope,corpus: ValueCorpus,keys: Set[AttributeKey]): Map[AttributeKey,Vector[(AttributeValue,Long)]] = {
        binding()
        val inScope=scopedBy(scope)
        val grouped=keys.iterator.map(_ -> scala.collection.mutable.Map.empty[AttributeValue,Long]).toMap
        rows.sources.foreach { (id,source) =>
          checkTime()
          if(inScope(id,source) && (corpus==ValueCorpus.Heads ||
            (if(isManifest) consent.allows(source.owners) else source.published.flatMap(rows.generations.get).exists(g => consent.allows(g.owners))))) {
            source.attributes.foreach { attribute =>
              checkTime()
              grouped.get(attribute.key).foreach { counts =>
                val value=attribute.value
                counts.update(value,Math.addExact(counts.getOrElse(value,0L),1L))
              }
            }
          }
        }
        grouped.map((key,counts) => key -> counts.iterator.toVector)
      }
      def deliver[A](bytes: => Long)(fetch: => A): A = {
        val measured=limit.map(_ => bytes)
        consent.verify()
        checkTime()
        limit.zip(measured).foreach { case ((_,charge),cost) => charge(cost) }
        checkTime()
        val result=fetch
        checkTime()
        result
      }
    }
    private type Bucket = (AttributeValue,Long)
    private def bucketOrder(order: ValueOrder): Ordering[Bucket] = (a,b) => {
      val counts=if(order==ValueOrder.ByCount) java.lang.Long.compare(b._2,a._2) else 0
      if(counts!=0) counts else AttributeValue.byteOrder.compare(a._1,b._1)
    }
    def values(query: ValuesQuery): List[ValueCount] = {
      val selection=new ValueSelection(query.budget)
      RetrievalChecks(query.limit>=1 && query.limit<=ValuesQuery.MaxLimit,"invalid","invalid retrieval values limit")
      val order=bucketOrder(query.order)
      val after=query.after.map { cursor =>
        val pair=cursor match {
          case ValueCursor.ByValue(value) if query.order==ValueOrder.ByValue => (value,0L)
          case ValueCursor.ByCount(count,value) if query.order==ValueOrder.ByCount && count>0L => (value,count)
          case _ => throw RetrievalError("invalid","invalid retrieval values cursor")
        }
        encodable(pair._1.value)
        pair
      }
      val needle=query.contains.map { raw => encodable(raw); LexicalRule.fold(raw) }
      val counts=selection.counts(query.scope,query.corpus,Set(query.key))(query.key)
      val selected=counts.iterator.filter { row =>
        selection.checkTime()
        after.forall(order.gt(row,_)) && needle.forall(text => LexicalRule.fold(row._1.value).contains(text))
      }.toVector.sorted(using order).take(query.limit)
      selection.deliver(selected.iterator.map(ValueCount.bytes).foldLeft(0L)(Math.addExact)) {
        selected.iterator.map((value,count) => ValueCount(value,count)).toList
      }
    }
    def facets(query: FacetsQuery): List[FacetValueCount] = {
      val selection=new ValueSelection(query.budget)
      val fields=query.fields
      RetrievalChecks(fields.nonEmpty && fields.forall(f => f.kind>=0 && f.limit>0) &&
        fields.distinctBy(_.kind).size==fields.size && fields.iterator.map(_.limit.toLong).sum<=ValuesQuery.MaxLimit,
        "invalid","invalid retrieval facet fields")
      val counts=selection.counts(query.scope,query.corpus,fields.iterator.map(_.key).toSet)
      val order=bucketOrder(ValueOrder.ByCount)
      val selected=fields.sortBy(_.kind).flatMap { field =>
        selection.checkTime()
        counts(field.key).sorted(using order).take(field.limit).zipWithIndex.map { case ((value,count),index) =>
          (field.kind,index+1,value,count)
        }
      }
      selection.deliver(selected.iterator.map(FacetValueCount.bytes).foldLeft(0L)(Math.addExact)) {
        selected.iterator.map((kind,ordinal,value,count) => FacetValueCount(kind,ordinal,value,count)).toList
      }
    }
    def visible(query: RetrievalQuery,id: String): Boolean = visibleSource(query,id,None)
    def visible(query: RetrievalQuery,hit: RetrievalHit): Boolean = visibleSource(query,hit.id,Some(hit))
    private def visibleSource(query: RetrievalQuery,id: String,hit: Option[RetrievalHit]): Boolean = {
      val inScope=scopedBy(query.scope)
      def scoped(found: Source => Boolean): Boolean = {
        binding()
        sourceId(id)
        rows.sources.get(id).filter(inScope(id,_)).exists(found)
      }
      def pinned(): Unit = hit.foreach(named => encodable(named.version))
      if(isManifest) {
        pinned()
        val consent=new ConsentFence
        val result=scoped { source =>
          val current=manifest.heads(id)
          val record=current.record
          val canServe=query.mode==RetrievalMode.Lexical || profile.exists(compatible(record,_))
          canServe && consent.allows(record.owners) && hit.forall { named =>
            val binding=if(query.mode==RetrievalMode.Lexical) named.profile.isEmpty && named.embeddingSpace.isEmpty
              else profile.exists(p => named.profile.contains(p.id) && named.embeddingSpace.contains(p.space.id))
            record.head.pin==ManifestPin(named.version,named.generation) && binding &&
              manifest.stages(current.stage).verified.exists(_.ids(named.chunk.id))
          }
        }
        consent.verify()
        result
      } else if(!controlsIndexing) scoped(_ => true)
      else if(query.mode==RetrievalMode.Lexical) {
        pinned()
        scoped(source => allowed(source.owners) && hit.forall(named => source.version==named.version && source.headGeneration==named.generation))
      }
      else profile.exists { p =>
        pinned()
        scoped(source => source.published.exists(published => rows.generations.get(published).exists { generation =>
          generation.profile==p.id && allowed(generation.owners) && hit.forall(named => published==named.generation && generation.version==named.version)
        }))
      }
    }
  }
}
object MemoryRetrieval {
  private enum JobState { case Queued, Running, Complete, Superseded }
  /** `vector`: as stored, in single precision; `digest`: of the vector as it was offered. */
  private final case class Accepted(vector: List[Double],digest: String)
  /** One job per source and epoch; `fence` counts its claims and supersessions, `run` never changes. */
  private final case class Job(source: String,epoch: Long,profile: String,run: String,state: JobState,fence: Long,attempts: Int,leaseUntil: Option[Instant],notBefore: Option[Instant],preferenceEpoch: Option[Long],accepted: Map[Int,Accepted])
  private object Job {
    def queued(source: String,epoch: Long,profile: String): Job = Job(source,epoch,profile,newId(),JobState.Queued,0L,0,None,None,None,Map.empty)
  }
  /** What a publication was built from: `owners` are those of that version, empty when written by an index that was not account-controlled. */
  private final case class Generation(source: String,version: String,profile: String,space: String,owners: Set[String],chunkCount: Int)
  private final case class Analyzed(chunk: InputChunk,doc: LexDoc)
  private final case class Embedded(analyzed: Analyzed,vector: List[Double])
  /** The published chunks of one source: those of one generation, replaced as a whole. */
  private final case class Publication(generation: String,profile: String,chunks: List[Embedded])
  /** `input`: the chunks of `version`, kept after `remove`. `indexed`: the chunks lexical queries read, those of an earlier
    * version while `headParked`. `headGeneration`: names the head for the delivery of a lexical hit; empty after `remove`. */
  private final case class Source(version: String,input: List[Analyzed],targetProfile: String,epoch: Long,headGeneration: String,published: Option[String],
    eligible: Boolean,archived: Boolean,expiresAt: Option[EpochSeconds],owners: Set[String],headParked: Boolean,audience: Set[String],attributes: Vector[ProjectionAttribute],indexed: List[Analyzed],admissionOwner: Option[String]) {
    lazy val raw: List[InputChunk] = input.map(_.chunk)
    def sameInput(chunks: List[InputChunk]): Boolean = raw.corresponds(chunks) { (a,b) =>
      (a eq b) || (a.id==b.id && a.text==b.text && a.provenance==b.provenance && a.segmentsDigest==b.segmentsDigest)
    }
    def materialized: Source = copy(headParked=false,indexed=input)
  }
  private final case class Namespace(sources: Map[String,Source],jobs: Map[String,Job],generations: Map[String,Generation],chunks: Map[String,Publication],
    enabled: Set[String],memberships: Map[String,Set[String]],manifest: Option[MemoryManifest.State]) {
    def hasIndexRows: Boolean = sources.nonEmpty || jobs.nonEmpty || generations.nonEmpty || chunks.nonEmpty || manifest.nonEmpty
    def nonEmpty: Boolean = hasIndexRows || enabled.nonEmpty || memberships.nonEmpty
  }

  private val emptyNamespace=Namespace(Map.empty,Map.empty,Map.empty,Map.empty,Set.empty,Map.empty,None)
  private final case class Root(namespaces: Map[String,Namespace],caller: Map[Cell[?],Any])

  final case class OwnerPolicy(allowed: Boolean,epoch: Long)
  final case class ManifestPolicy(default: OwnerPolicy,owners: Map[String,OwnerPolicy]) {
    private[MemoryRetrieval] def forOwner(owner: String): OwnerPolicy = owners.getOrElse(owner,default)
  }
  /** Account-controlled Manifest handles must bind their policy to a cell of these same rows. */
  def manifest(namespace: String,profile: Option[RetrievalProfile],candidatesPerLeg: Int,rows: Rows,clock: () => Instant,
    policy: Option[Cell[ManifestPolicy]]): MemoryRetrieval =
    new MemoryRetrieval(namespace,profile,candidatesPerLeg,None,rows,clock,RetrievalLayout.Manifest,policy)

  /** A typed participant in the same immutable root as the namespaces. Use immutable values. */
  final class Cell[A] private[MemoryRetrieval] (private[MemoryRetrieval] val rows: Rows,private[MemoryRetrieval] val initial: A)

  /** Read-your-writes across namespaces and typed caller/account cells; do not retain views past the callback. */
  final class Joint private[MemoryRetrieval] (owner: Rows,before: Root) {
    private final case class Opened(index: MemoryRetrieval,view: RetrievalUnit,current: () => Namespace)
    private var opened=Map.empty[String,Opened]
    private var caller=before.caller
    private var refusal: Option[RetrievalError]=None
    private def refused(error: RetrievalError): Unit = if(refusal.isEmpty) refusal=Some(error)
    private def checkIndex(index: MemoryRetrieval): Unit = require(index.rowsIdentity eq owner,"retrieval view uses a different memory root")
    private def binding(index: MemoryRetrieval): () => Unit =
      () => owner.checkBinding(index.namespace,index.layout,before.namespaces.get(index.namespace))
    def get[A](cell: Cell[A]): A = {
      require(cell.rows eq owner,"caller cell uses a different memory root")
      caller.get(cell).fold(cell.initial)(_.asInstanceOf[A])
    }
    def set[A](cell: Cell[A],value: A): Unit = {
      require(cell.rows eq owner,"caller cell uses a different memory root")
      caller=caller.updated(cell,value)
    }
    private def checked[A](work: => A): A = try work catch {
      case error: RetrievalError => refused(error); throw error
    }
    def view(index: MemoryRetrieval): RetrievalUnit = checked {
      checkIndex(index)
      opened.get(index.namespace) match {
        case Some(existing) =>
          RetrievalChecks(existing.index.layout==index.layout,"config","retrieval layout mismatch in unit")
          require(existing.index eq index,"a memory namespace has one handle per unit")
          existing.view
        case None =>
          val state=before.namespaces.getOrElse(index.namespace,emptyNamespace)
          val view=new index.View(state,index.allowance(this),binding(index))
          val guarded=new JointView(view,refused)
          opened=opened.updated(index.namespace,Opened(index,guarded,() => view.rows))
          guarded
      }
    }
    private[MemoryRetrieval] def inspect(index: MemoryRetrieval): RetrievalReads = checked {
      checkIndex(index)
      val state=opened.get(index.namespace).fold(before.namespaces.getOrElse(index.namespace,emptyNamespace))(_.current())
      new JointView(new index.View(state,index.allowance(this),binding(index)),refused)
    }
    private[MemoryRetrieval] def finish(): Root = {
      refusal.foreach(throw _)
      val namespaces=opened.foldLeft(before.namespaces) { case (namespaces,(namespace,entry)) =>
        owner.keep(namespace,namespaces,entry.current())
      }
      Root(namespaces,caller)
    }
  }

  // Ordinary Direct units do not pass through this boundary.
  private final class JointView(view: RetrievalUnit,refused: RetrievalError => Unit) extends RetrievalUnit {
    private def call[A](work: => A): A = try work catch { case error: RetrievalError => refused(error); throw error }
    override def layout: RetrievalLayout = view.layout
    override def incarnation(id: String): Incarnation = call(view.incarnation(id))
    override def manifestHead(id: String): Option[ManifestHead] = call(view.manifestHead(id))
    override def stageStatus(token: StageToken): StageStatus = call(view.stageStatus(token))
    override def collectionCheckpoint: Long = call(view.collectionCheckpoint)
    override def collectionBacklog: CollectionBacklog = call(view.collectionBacklog)
    override def manifestRecords(after: Option[String],limit: Int): List[ManifestRecord] = call(view.manifestRecords(after,limit))
    override def manifestPieces(id: String,pin: ManifestPin,first: Int,count: Int): Vector[ManifestPiece] = call(view.manifestPieces(id,pin,first,count))
    override def publishedVectors(id: String,pin: ManifestPin,first: Int,count: Int,deadline: ReadDeadline)(proof: HeldProof): PublishedVectors =
      call(view.publishedVectors(id,pin,first,count,deadline)(proof))
    override def beginRestore(spec: RestoreSpec)(authority: => Option[ManifestAuthority],proof: HeldProof): RestoreToken =
      call(view.beginRestore(spec)(authority,proof))
    override def restorePart(token: RestoreToken,part: RestorePart)(authority: => Option[ManifestAuthority],proof: HeldProof): StageProgress =
      call(view.restorePart(token,part)(authority,proof))
    override def sealRestore(token: RestoreToken,expected: StageProgress,checked: Int)(authority: => Option[ManifestAuthority],proof: HeldProof): SealProgress =
      call(view.sealRestore(token,expected,checked)(authority,proof))
    override def restore(token: RestoreToken)(authority: => Option[ManifestAuthority],proof: HeldProof): ManifestPin =
      call(view.restore(token)(authority,proof))
    def accepted(claim: WorkClaim,first: Int,count: Int): Option[List[List[Double]]] = call(view.accepted(claim,first,count))
    def requireCurrent(claim: WorkClaim): Unit = call(view.requireCurrent(claim))
    def search(query: RetrievalQuery,vector: Option[List[Double]]): RetrievalPage = call(view.search(query,vector))
    def rank(request: RankRequest,vector: Option[List[Double]]): Ranked = call(view.rank(request,vector))
    def members[A](request: MembersRequest,initial: A)(append: (A,MemberRef) => A): A = call(view.members(request,initial)(append))
    def visible(query: RetrievalQuery,id: String): Boolean = call(view.visible(query,id))
    def visible(query: RetrievalQuery,hit: RetrievalHit): Boolean = call(view.visible(query,hit))
    def outstanding(sources: Seq[SourceProjection]): Outstanding = call(view.outstanding(sources))
    def values(query: ValuesQuery): List[ValueCount] = call(view.values(query))
    def facets(query: FacetsQuery): List[FacetValueCount] = call(view.facets(query))
    def createIncarnation(id: String,expected: Incarnation)(authorized: => Boolean): Incarnation = call(view.createIncarnation(id,expected)(authorized))
    def beginStage(spec: StageSpec)(authority: => Option[ManifestAuthority]): StageToken = call(view.beginStage(spec)(authority))
    def stagePart(token: StageToken,part: StagePart)(authority: => Option[ManifestAuthority]): StageProgress = call(view.stagePart(token,part)(authority))
    def sealStage(token: StageToken,expected: StageProgress,checked: Int)(authority: => Option[ManifestAuthority]): SealProgress =
      call(view.sealStage(token,expected,checked)(authority))
    def installStage(token: StageToken)(authority: => Option[ManifestAuthority]): ManifestPin = call(view.installStage(token)(authority))
    def describeManifest(id: String,expected: ManifestHead,description: ManifestDescription): Unit = call(view.describeManifest(id,expected,description))
    def beginDescription(spec: DescriptionSpec): DescriptionToken = call(view.beginDescription(spec))
    def appendDescription(token: DescriptionToken,first: Int,pairs: Vector[ProjectionAttribute]): Int = call(view.appendDescription(token,first,pairs))
    def applyDescription(token: DescriptionToken): ManifestHead = call(view.applyDescription(token))
    def abandonDescription(token: DescriptionToken): Unit = call(view.abandonDescription(token))
    def abandonStage(token: StageToken): Unit = call(view.abandonStage(token))
    def collectManifest(cursor: Long): ManifestCollection = call(view.collectManifest(cursor))
    def purgeManifest(id: String,expected: Incarnation): Unit = call(view.purgeManifest(id,expected))
    def put(source: SourceProjection): Unit = call(view.put(source))
    def putAll(sources: Seq[SourceProjection]): Unit = call(view.putAll(sources))
    def describe(id: String,version: String,attributes: Vector[ProjectionAttribute],audience: Set[String],eligible: Boolean,archived: Boolean,expiresAt: Option[EpochSeconds]): Unit =
      call(view.describe(id,version,attributes,audience,eligible,archived,expiresAt))
    override def admissionAccounts(after: Option[String],limit: Int): AdmissionPage[String] = call(view.admissionAccounts(after,limit))
    override def admissionMemberships(after: Option[AdmissionEdge],limit: Int): AdmissionPage[AdmissionEdge] = call(view.admissionMemberships(after,limit))
    def setAdmissionEnabled(account: String,enabled: Boolean): Unit = call(view.setAdmissionEnabled(account,enabled))
    def setAdmissionMembership(account: String,group: String,member: Boolean): Unit = call(view.setAdmissionMembership(account,group,member))
    def backfillPublishedOwners(id: String)(ownersForVersion: String => Set[String]): Unit = call(view.backfillPublishedOwners(id)(ownersForVersion))
    def remove(id: String): Unit = call(view.remove(id))
    def purge(id: String): Unit = call(view.purge(id))
    def purgeAll(ids: Seq[String]): Unit = call(view.purgeAll(ids))
    def claim(seconds: Int,now: Instant): Option[WorkClaim] = call(view.claim(seconds,now))
    def renew(claim: WorkClaim,seconds: Int): Unit = call(view.renew(claim,seconds))
    def accept(claim: WorkClaim,first: Int,vectors: List[List[Double]]): Unit = call(view.accept(claim,first,vectors))
    def publish(claim: WorkClaim): String = call(view.publish(claim))
    def fail(claim: WorkClaim,now: Instant): Option[Instant] = call(view.fail(claim,now))
  }

  /** What indexes and callers store: one root, changed by one unit of work at a time. */
  final class Rows {
    private[retrieval] val lexicalRules=scala.collection.mutable.Map.empty[String,RuleId]
    private var root=Root(Map.empty,Map.empty)
    private var open=false
    def cell[A](initial: A): Cell[A] = new Cell(this,initial)
    private def exclusive[A](work: => A): A = synchronized {
      if(open) throw new IllegalStateException("memory retrieval invariant: a unit of work inside another")
      open=true
      try work finally open=false
    }
    private[MemoryRetrieval] def checkBinding(namespace: String,layout: RetrievalLayout,saved: Option[Namespace]): Unit = {
      val bound=lexicalRules.get(namespace)
      RetrievalChecks(bound.fold(!saved.exists(_.hasIndexRows))(_==LexicalRule.id),"config",s"lexical rule mismatch in $namespace: rebuild required")
      if(bound.nonEmpty) saved.foreach(s =>
        RetrievalChecks(s.manifest.nonEmpty==(layout==RetrievalLayout.Manifest),"config","retrieval layout mismatch: rebuild required"))
    }
    private[MemoryRetrieval] def keep(namespace: String,namespaces: Map[String,Namespace],after: Namespace): Map[String,Namespace] = {
      if(!namespaces.get(namespace).fold(after.nonEmpty)(_ ne after)) namespaces
      else {
        if(after.hasIndexRows && !lexicalRules.contains(namespace)) lexicalRules.update(namespace,LexicalRule.id)
        namespaces.updated(namespace,after)
      }
    }
    private[MemoryRetrieval] def direct[A](namespace: String)(work: (Namespace,() => Unit) => (Namespace,A)): A = exclusive {
      val before=root.namespaces.get(namespace)
      val (after,result)=work(before.getOrElse(emptyNamespace),() => checkBinding(namespace,RetrievalLayout.Direct,before))
      root=root.copy(namespaces=keep(namespace,root.namespaces,after))
      result
    }
    def unit[A](work: Joint => A): A = exclusive {
      val joint=new Joint(this,root)
      val result=work(joint)
      root=joint.finish()
      result
    }
    private[retrieval] def inspection(namespace: String): MemoryRetrievalInspection = synchronized {
      import MemoryRetrievalInspection as Snapshot
      val state=root.namespaces.getOrElse(namespace,emptyNamespace)
      val jobs=state.jobs.toVector.sortBy(_._1).map { (id,job) =>
        Snapshot.Job(id,job.source,job.epoch,job.profile,job.run,job.state.toString,job.fence,job.attempts,job.leaseUntil,
          job.notBefore,job.preferenceEpoch,job.accepted.map((ordinal,accepted) => ordinal -> Snapshot.Accepted(accepted.vector,accepted.digest)))
      }
      val generations=state.generations.toVector.sortBy(_._1).map { (id,generation) =>
        Snapshot.Generation(id,generation.source,generation.version,generation.profile,generation.space,generation.owners,generation.chunkCount)
      }
      val publications=state.chunks.toVector.sortBy(_._1).map { (source,publication) =>
        Snapshot.Publication(source,publication.generation,publication.profile,publication.chunks.map(chunk =>
          Snapshot.Embedded(chunk.analyzed.chunk,chunk.analyzed.doc,chunk.vector)))
      }
      Snapshot(jobs,generations,publications)
    }
    /** Structural snapshot for the contract's no-write assertions. */
    private[retrieval] def held(namespace: String): AnyRef = synchronized((lexicalRules.get(namespace),root.namespaces.get(namespace)))
    private[retrieval] def hasManifestDescriptionPage(token: DescriptionToken,first: Int): Boolean = synchronized {
      root.namespaces.get(token.namespace).flatMap(_.manifest).flatMap(_.descriptions.get(token)).exists(_.pages.contains(first))
    }
    private[retrieval] def hasManifestPart(token: StageToken,first: Int): Boolean = synchronized {
      root.namespaces.get(token.namespace).flatMap(_.manifest).exists(_.parts.contains(MemoryManifest.Origin(token,first)))
    }
    private[retrieval] def omitManifestPiece(namespace: String,id: String,ordinal: Int,wholePart: Boolean): Unit = synchronized {
      require(!open,"cannot damage a manifest in a running unit")
      val ns=root.namespaces(namespace)
      val state=ns.manifest.get
      val stage=state.stages(state.heads(id).stage)
      val range=stage.ranges.maxBefore(ordinal+1).get._2
      val part=state.parts(range.origin)
      val offset=range.offset+ordinal-range.first
      val altered=if(wholePart) state.parts-range.origin else state.parts.updated(range.origin,part.copy(pieces=part.pieces.updated(offset,None)))
      root=root.copy(namespaces=root.namespaces.updated(namespace,ns.copy(manifest=Some(state.copy(parts=altered)))))
    }
    /** Fault fixture: lose one physical vector row, without changing the publication's admitted piece count. */
    private[retrieval] def omitPublishedVector(namespace: String,source: String,ordinal: Int): Unit = synchronized {
      require(!open,"cannot damage a publication in a running unit")
      val state=root.namespaces(namespace)
      val publication=state.chunks(source)
      require(publication.chunks.isDefinedAt(ordinal),"fault fixture requires an existing vector")
      root=root.copy(namespaces=root.namespaces.updated(namespace,state.copy(chunks=state.chunks.updated(source,
        publication.copy(chunks=publication.chunks.patch(ordinal,Nil,1))))))
    }
  }

  private def newId(): String = UUID.randomUUID().toString
  /** The form ids are ordered by. */
  private def key(value: String): String = SourceSortKey.ordinary(value)
  private def encodable(value: String): Unit = RetrievalChecks(value.codePoints().noneMatch(cp => cp>=Character.MIN_SURROGATE && cp<=Character.MAX_SURROGATE),"invalid","invalid Unicode retrieval value")
  /** A source id that a caller names: within its bound ([[RetrievalChecks.sourceId]]) and encodable, else `invalid`. */
  private def sourceId(value: String): Unit = { RetrievalChecks.sourceId(value); encodable(value) }
  private val NanosPerMicro = 1000
  /** Decimal digits that tell any two single-precision numbers apart. */
  private val SinglePrecisionDigits = 9
  /** The vector as the index keeps it: each component the single-precision number nearest to its decimal form, read
    * back as PostgreSQL prints that number, by the shortest decimal that names it. */
  private def stored(vector: List[Double],dimensions: Int): List[Double] = {
    Vectors.validate(vector,dimensions)
    vector.map(component => decimalComponent(java.lang.Float.parseFloat(component.toString)))
  }
  /** Components that are already single-precision numbers (a Manifest version's stored components), as this index
    * reads such a number back. */
  private[retrieval] def readBack(components: List[Double]): List[Double] = components.map(component => decimalComponent(component.toFloat))
  private def decimalComponent(single: Float): Double = {
    if(single==0.0f) single.toDouble
    else {
      val exact=new java.math.BigDecimal(single.toDouble)
      (1 to SinglePrecisionDigits).iterator.map(digits => exact.round(new MathContext(digits,RoundingMode.HALF_EVEN))).find(_.floatValue==single).get.doubleValue
    }
  }

}
