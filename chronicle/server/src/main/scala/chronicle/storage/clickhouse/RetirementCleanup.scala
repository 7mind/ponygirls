package chronicle.storage.clickhouse

import chronicle.api.JobState
import java.util.UUID
import ponygirls.clickhouse.{Parameter, ReadView, SnapshotQuery, SnapshotTable, WriteView}

private[clickhouse] object RetirementCleanup {
  import ChronicleKinds.{Batch, Gen, Job, LSeg, LTag, LVer, PinRetirement, RetirementGuard, RetirementTicket, SGen, Src}
  import OwnerOperationChange.*

  private def put(view: WriteView, row: ponygirls.clickhouse.Row): Boolean = {
    OwnerOperationBudget.requireFits(view.unitLimits, Iterator.single(Put(row)))
    view.put(row)
    true
  }
  private def remove(view: WriteView, kind: Kind, keys: Vector[String]): Boolean = {
    var room = view.unitLimits.bytes - Measure.HeaderBytes
    val fitting = keys.take(view.unitLimits.rows - 1).takeWhile { key =>
      val one = OwnerOperationBudget.measure(Iterator.single(Delete(kind.name, key)))
      room -= one.bytes - Measure.HeaderBytes
      room >= 0 && one.rowJsonBytes <= view.unitLimits.rowJson
    }
    if (fitting.isEmpty) keys.headOption.foreach { key => OwnerOperationBudget.requireFits(view.unitLimits, Iterator.single(Delete(kind.name, key))) }
    fitting.foreach(view.delete(kind.name, _))
    fitting.nonEmpty
  }
  private def remove(view: WriteView, kind: Kind, key: String): Boolean = remove(view, kind, Vector(key))

  private def keys(view: ReadView, kind: Kind, prefix: String, limit: Int): Vector[String] =
    view.select(SnapshotQuery("SELECT key FROM erasing ORDER BY key ASC LIMIT {most:UInt64}", List(SnapshotTable("erasing", kind.name, prefix)),
      List("most" -> Parameter.Whole(limit.toLong))))(_.text("key"))

  private def pin(view: ReadView, source: UUID, witness: TicketWitness): Option[PinRetirementMarker] =
    view.select(SnapshotQuery("SELECT key FROM pins WHERE JSONExtractString(body, 'root') = {root:String} AND JSONExtractString(body, 'ticket') = {ticket:String} ORDER BY key ASC LIMIT 1",
      List(SnapshotTable("pins", PinRetirement.name, PinRetirement.prefix(source))), List("root" -> Parameter.Text(witness.root.toString), "ticket" -> Parameter.Text(witness.ticket.toString))))(_.text("key"))
      .headOption.flatMap(key => view.get(PinRetirement.name, key)).map(PinRetirementRow.value).filter(_.witness == witness)

  // Do not race a live publisher from a scheduled pass. Once this guard no longer allows a switch, the ticket's
  // references can only disappear. Another prepare may reuse the root, never the ticket.
  private def held(view: ReadView, root: StoredGeneration): Boolean = !root.published && {
    val got = Reads.all(view, Vector(Job.name -> Job.key(root.job), SGen.name -> SGenRow.key(root.job, root.run))).rows
    got(0).map(row => JobRows.value(Job, row.body)).exists(job => job.state == JobState.Running && job.run == root.run && job.source == root.source && job.until.exists(_ > ClickHouseJobTimes.fromMillis(view.stamp))) &&
      got(1).map(SGenRow.value).exists(staging => staging.generation == root.id && !staging.abandoned && !staging.invalid)
  }

  /** Select just one canonical key, using the owner-qualified source links on the same snapshot. The member key
    * exchanges the source index's final request component for the middle component of the canonical key. */
  private def markedMember(view: ReadView, owner: String, source: UUID, witness: TicketWitness): Option[CohortMember] = {
    val members = CohortMemberRow.kind
    val links = SourceMemberLinkRow.kind
    val predicates = List("completion", "retirement").map { effect =>
      s"(JSONExtractString(body, '$effect', 'conditional', 'root') = {root:String} AND JSONExtractString(body, '$effect', 'conditional', 'ticket') = {ticket:String})"
    }.mkString(" OR ")
    val memberKeys = "SELECT concat({ownerPrefix:String}, substringIndex(key, {separator:String}, -1), {sourceSuffix:String}) FROM cohort_links"
    val selected = view.select(SnapshotQuery(s"SELECT key FROM cohort_members WHERE key IN ($memberKeys) AND ($predicates) ORDER BY key ASC LIMIT 1",
      List(SnapshotTable("cohort_members", members.name, members.prefix(owner)), SnapshotTable("cohort_links", links.name, links.prefix(owner, source))),
      List("root" -> Parameter.Text(witness.root.toString), "ticket" -> Parameter.Text(witness.ticket.toString),
        "ownerPrefix" -> Parameter.Text(members.prefix(owner)), "separator" -> Parameter.Text(Keys.Separator),
        "sourceSuffix" -> Parameter.Text(Keys.Separator + source.toString))))(_.text("key"))
    selected.headOption.map { key =>
      val member = view.get(members.name, key).map(CohortMemberRow.value).filter(m => m.ref.owner == owner && m.ref.source == source &&
        (m.completion.conditional.contains(witness) || m.retirement.conditional.contains(witness))).getOrElse(Stored.broken(members))
      val link = SourceMemberLink(member.ref, OwnerOperationRows.digest(member.profile), member.targetEpoch)
      val index = SourceMemberLinkRow.row(link)
      if (!view.get(index.kind, index.key).map(SourceMemberLinkRow.value).contains(link)) Stored.broken(links)
      member
    }
  }

  /** One committing step of an observed ticket; repeat until false. A purged source is left to the raw eraser. */
  def step(view: WriteView, listed: RetirementTicket, bound: Int): Boolean = {
    val source = listed.source
    val witness = listed.binding.witness
    val key = RetirementTicket.key(source, witness.ticket)
    val got = Reads.all(view, Vector(Src.name -> Src.key(source), RetirementTicket.name -> key, RetirementGuard.name -> RetirementGuard.key(source),
      Gen.name -> GenRow.key(source, witness.root))).rows
    (for {
      head <- got(0).map(SrcRow.value) if !head.tombstone
      entry <- got(1).map(RetirementTicketRow.value) if entry == listed
    } yield {
      val root = got(3).map(GenRow.value)
      val active = root.exists(_.activates(witness))
      val ownsGuard = got(2).map(RetirementGuardRow.value).exists(_.binding == entry.binding)
      if (ownsGuard) {
        if (!active && root.exists(held(view, _))) false
        else remove(view, RetirementGuard, RetirementGuard.key(source))
      } else {
        def matches(field: MemberWitness): Boolean = field.conditional.contains(witness)
        def clear(field: MemberWitness): MemberWitness = if (!matches(field)) field else
          MemberWitness(field.materialized.orElse(Option.when(active)(witness.root)), None)
        markedMember(view, head.owner, source, witness) match {
          case Some(member) => put(view, CohortMemberRow.row(member.copy(completion = clear(member.completion), retirement = clear(member.retirement))))
          case None => pin(view, source, witness) match {
            case Some(mark) if active => reclaim(view, head, mark, bound)
            case Some(mark) => remove(view, PinRetirement, PinRetirement.key(source, mark.prior))
            case None => remove(view, RetirementTicket, key)
          }
        }
      }
    }).getOrElse(false)
  }

  private def reclaim(view: WriteView, head: StoredSource, mark: PinRetirementMarker, bound: Int): Boolean = {
    val generation = CohortRetirement.generation(view, mark.source, mark.prior).filter(_.published).getOrElse(Stored.broken(Gen))
    if (head.published.exists(_.generation == generation.id) || generation.retiredBy.exists(_ != mark.witness.ticket)) Stored.broken(PinRetirement)
    if (!generation.retired || generation.retiredBy.isEmpty) {
      // publishedBy is deliberately preserved, even when this root is another ticket's last activation witness.
      put(view, GenRow.row(generation.copy(retired = true, retiredBy = Some(mark.witness.ticket), cut = None, pieces = 0, passages = 0)))
    } else if (generation.flat) {
      val page = bound.min(view.unitLimits.rows - 1)
      Points.kinds.exists(lane => remove(view, Batch, keys(view, Batch, BatchRow.of(generation.id, lane, generation.id), page))) ||
        remove(view, PinRetirement, PinRetirement.key(mark.source, mark.prior))
    } else {
      val lineage = generation.lineage
      val version = generation.version.getOrElse(Stored.broken(Gen))
      val versionKey = LVer.key(lineage, version)
      val page = bound.min(view.unitLimits.rows - 1)
      def deadLineage: Boolean = !head.published.exists { case p: PublishedGeneration.Lineage => p.lineage == lineage; case _: PublishedGeneration.Flat => false } && view.range(LVerRow.latest(lineage)).isEmpty
      val versionRow = view.get(LVer.name, versionKey).map(LVerRow.value)
      if (versionRow.exists(_.generation != generation.id)) Stored.broken(LVer)
      if (versionRow.nonEmpty) remove(view, LVer, versionKey)
      else if (deadLineage && (
        remove(view, LSeg, keys(view, LSeg, LSeg.prefix(lineage), page)) ||
        remove(view, LTag, keys(view, LTag, LTag.prefix(lineage), page)) ||
        remove(view, Batch, publishedBatches(view, generation.source, lineage, page)))) true
      else remove(view, PinRetirement, PinRetirement.key(mark.source, mark.prior))
    }
  }

  private def publishedBatches(view: ReadView, source: UUID, lineage: UUID, limit: Int): Vector[String] =
    view.select(SnapshotQuery("SELECT key FROM batches WHERE a2[1] IN (SELECT substring(key, -36) FROM gens WHERE s1 = {published:String}) ORDER BY key ASC LIMIT {most:UInt64}",
      List(SnapshotTable("batches", Batch.name, Batch.prefix(lineage)), SnapshotTable("gens", Gen.name, Gen.prefix(source))),
      List("published" -> Parameter.Text(GenRow.Published), "most" -> Parameter.Whole(limit.toLong))))(_.text("key"))

  /** The raw purge calls this first, after admission is gone and before erasing any job or generation. True means
    * one step progressed; the outer eraser must end this unit before doing any other work of the source. */
  def purgeStep(view: WriteView, owner: String, source: UUID): Boolean = CohortRows.bySource(view, owner, source).nextOption() match {
    case Some(member) =>
      val found = CohortRows.request(view, owner, member.ref.request).getOrElse(Stored.broken(CohortRequestRow.kind))
      val completed = CohortRetirement.effective(view, source, member.completion).nonEmpty
      val request = if (completed) found.copy(purgedComplete = Math.incrementExact(found.purgedComplete))
        else found.copy(purgedSuperseded = Math.incrementExact(found.purgedSuperseded))
      val written = CohortRequestRow.row(request)
      val gone = CohortRows.memberRows(member)
      OwnerOperationBudget.requireFits(view.unitLimits, Iterator.single(Put(written)) ++ gone.iterator.map(row => Delete(row.kind, row.key)))
      view.put(written)
      gone.foreach(row => view.delete(row.kind, row.key))
      true
    case None =>
      val guard = RetirementGuard.key(source)
      (view.get(RetirementGuard.name, guard).nonEmpty && remove(view, RetirementGuard, guard)) ||
        remove(view, PinRetirement, keys(view, PinRetirement, PinRetirement.prefix(source), 1)) ||
        remove(view, RetirementTicket, keys(view, RetirementTicket, RetirementTicket.prefix(source), 1))
  }
}
