package chronicle.storage.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.ImportClosure.*
import ponygirls.clickhouse.EngineConfig

/** Charge bounded source windows, not the manifest summaries. Ordered windows cross the exporter’s page cuts.
  * The opaque census instead keeps independent peaks: source iteration order is not a packing guarantee. */
private[clickhouse] final class ClickHouseTransferPreflight(r: Reservation,input: ExportView,bounds: Bounds,config: EngineConfig,
  family: Logical => ClickHouseTransferKindSeam,
  price: (Reservation,Progress,Page,Vector[ClickHouseTransferStage.Prepared]) => (Long,Long)) {
  import ClickHouseTransferStage.*
  import ClickHouseTransferRows.{given, *}
  private var previousBlock = Option.empty[Key]
  private var exceptionBytes = 0L; private var lastException = Option.empty[Key]
  private var expectedWindows = 0L; private var actualWindows = 0L
  private def inspectWindows(o: BlockObligation): IO[Unit] = {
    def loop(position: BlockProgress): IO[Unit] = {
      val after = previousBlock.map(cursor)
      input.page(Logical.ValueBlock,after).flatMap { page =>
        page.check(Logical.ValueBlock,after,input.witness.snapshot,bounds)
        var more = Option(position); val rows = page.records.iterator
        if (!rows.hasNext) throw TransferFailure(Refusal.InvalidBytes,Some(o.parent.kind),Some(rangeOf(o.parent)))
        while (more.nonEmpty && rows.hasNext) {
          val b = rows.next().asInstanceOf[Record.ValueBlock]
          val appended = try append(o,more.get,r.binding,b) catch {
            case TransferFailure(code,kind,None) => throw TransferFailure(code,kind,Some(rangeOf(key(b))))
          }
          more = appended match { case BlockResult.Continue(next) => Some(next); case _: BlockResult.Complete => None }
          expectedWindows = Math.incrementExact(expectedWindows); previousBlock = Some(key(b))
        }
        more.fold(IO.unit)(p => IO.defer(loop(p)))
      }
    }
    loop(begin(o))
  }
  private var lastKind = Option.empty[Logical]
  private var group = Option.empty[Key]
  private var groupRows = 0L; private var groupBytes = 0L; private var groupLargest = 0L; private var groupAddress = 0L
  private var directory = 0L; private var enrollment = 0L
  private var recent = Vector.empty[(Prepared,Long,Option[Cursor],Long,Long)]
  private var lastKey = Option.empty[Cursor]
  private var opaqueCount = 0L
  private var opaqueRows = Vector.empty[(Long,Prepared)]
  private var opaqueBytes = Vector.empty[(Long,Prepared)]
  private var opaqueFrames = Vector.empty[(Long,Prepared)]
  private var largestOpaque = Option.empty[Cursor]
  private var peaks = Map.empty[String,Peak]
  private var largestFrame = Map.empty[Logical,Long]
  private var forwardProbes = Map.empty[(Logical,Int),Map[Logical,Int]]
  private var forwardRead = Map.empty[(Logical,Int),Long]
  def capacity = peaks
  private var authorityCatalogues = Map.empty[String,Long]
  private var authorityPrefixes = 0L
  private val opaqueRanges = Array.fill[Long](256)(0L)
  private var seal = StagedSeal.empty
  def evidence = seal
  private def checkPeak(k: Key,ok: Boolean): Unit = if (!ok) throw TransferFailure(Refusal.Limit,Some(k.kind),Some(rangeOf(k)))
  private def cursor(k: Key) = Cursor(k.kind,input.witness.snapshot,CursorPosition.Keyset(k))
  private val late = Sequence(Long.MaxValue - 1L)
  private def decide(p: Prepared,after: Option[Cursor],next: Option[Cursor],rows: Vector[Prepared]) =
    price(r, Progress(late,Phase.Copy(p.row.kind,after)),Page(Vector.empty,next),rows)
  private def charge(record: Record): IO[Unit] = IO.defer {
    val k = key(record); val kind = k.kind
    val obs = obligationsAt(r.binding,record).sortBy(_.field.ordinal)
    var predecessors = Map.empty[ValueField,Option[Key]]
    val walked = obs.traverse_ { o => IO.defer {
      directory = Math.addExact(directory,ClickHouseTransferBlocks.locatorBytes(o)); checkPeak(k,directory <= bounds.bytes)
      predecessors = predecessors.updated(o.field,previousBlock); inspectWindows(o)
    }}
    val frozen = new ClickHouseTransferKindSeam.FrozenRecord {
      val source = input
      def block(field: ValueField,offset: Long): IO[Record.ValueBlock] = IO.defer {
        check(obs.exists(o => o.field == field && offset >= 0 && offset < o.ref.length && offset % BlockBytes == 0),Refusal.InvalidBytes,Some(kind))
        val prev = (if (offset == 0) predecessors(field) else Some(blockKey(k,field,offset-BlockBytes))).map(cursor)
        source.page(Logical.ValueBlock,prev).map { pg => pg.check(Logical.ValueBlock,prev,source.witness.snapshot,bounds)
          pg.records.headOption.collect { case b: Record.ValueBlock if b.parent == k && b.field == field && b.offset == offset => b }
            .getOrElse(throw TransferFailure(Refusal.InvalidBytes,Some(kind)))
        }
      }
    }
    val product = walked *> IO.defer { if (kind == Logical.ValueBlock) { actualWindows = Math.incrementExact(actualWindows); IO.pure(ClickHouseTransferKindSeam.Cost(0,0,0,0,0,Vector.empty,0,Set.empty,0)) } else family(kind).cost(record,frozen) }
    product.map { cost =>
      val p = prepare(record,r.binding,family); val bytes = p.frameBytes
      largestFrame = largestFrame.updated(kind,largestFrame.getOrElse(kind,0L).max(bytes)); val region = (kind,rangeOf(k))
      // Strictly earlier kinds have restored certificates. A forward (or same-kind) probe may have
      // to restore the full named target in this very slice. Bound all such reads together, without
      // retaining a map of every source key. The complete census supplies target sizes in finish().
      val targets = links(record).distinct.map {
        case Link.Exact(key) => key.kind; case _: Link.Generation => Logical.Generation
        case _: Link.PassageAt | _: Link.PassageId => Logical.Passage; case _: Link.PieceId => Logical.Piece
      }.filter(_.id >= kind.id).groupMapReduce(identity)(_ => 1)(_ + _)
      val counts = targets.foldLeft(forwardProbes.getOrElse(region,Map.empty[Logical,Int])) { case (m,(target,n)) => m.updated(target,n.max(m.getOrElse(target,0))) }
      if (counts.nonEmpty) forwardProbes = forwardProbes.updated(region,counts)
      if (!lastKind.contains(kind)) { java.util.Arrays.fill(opaqueRanges,0L); opaqueCount = 0; recent = Vector.empty; opaqueRows = Vector.empty; opaqueBytes = Vector.empty; opaqueFrames = Vector.empty; lastKey = None; lastKind = Some(kind) }
      if (ImportClosure.family(kind).contains(FamilyOrder.Authority)) {
        // Product order is not always the wire order (escaped user/login, opaque account positions).
        // The small prefix census is the one unavoidable whole-kind projection; bound it before reserve.
        p.ids.iterator.map(_.kind).toSet.foreach { name =>
          val bytes = Math.addExact(authorityCatalogues.getOrElse(name,0L),cost.bytes)
          checkPeak(k,bytes <= config.maxAnswerBytes.min(Bounds.Production.bytes)); authorityCatalogues = authorityCatalogues.updated(name,bytes)
        }
        authorityPrefixes += p.ids.size * 72L; checkPeak(k,authorityPrefixes <= bounds.bytes)
      }
      val slots = locators(p,"0" * 41,0,r.root,bytes)
      if (kind.accountKind.nonEmpty) {
        val i = rangeOf(k); val loc = slots.head
        opaqueRanges(i) += Measure.of(loc) + Measure.deletion(loc.kind,loc.key); checkPeak(k,opaqueRanges(i) <= bounds.bytes)
      }
      if (kind != Logical.ValueBlock) family(kind).groups.get(kind).foreach { rule =>
        checkPeak(k,rule.prefixParts > 0 && rule.prefixParts <= k.parts.size && rule.bytes > 0 && rule.rows > 0)
        val prefix = k.copy(parts = k.parts.take(rule.prefixParts)); if (!group.contains(prefix)) { group = Some(prefix); groupRows = 0; groupBytes = 0; groupLargest = 0; groupAddress = 0 }
        groupRows += 1; groupLargest = groupLargest.max(bytes); groupAddress = groupAddress.max(Measure.of(slots.head)); groupBytes = Math.addExact(groupBytes,bytes); checkPeak(k,groupRows <= rule.rows && groupBytes <= rule.bytes && groupBytes + groupLargest + groupAddress * groupRows.min(bounds.records) <= bounds.bytes)
      }
      val nblocks = obs.map(o => if (cost.streamed(o.field)) 1L else (o.ref.length-1)/BlockBytes+1L)
      val count = nblocks.map(BigInt(_)).sum
      // Two positions in the receipt, the next progress row, running validation seal and native receipt header.
      // A coverage cursor may identify a parent of another (even empty) family. Price the
      // largest actual logical key position as well as a codec's declared partial continuation.
      val maxPosition = cost.continuationBytes.max(encodeKey(k).size + 64)
      val pos = position(maxPosition)
      val prior = Progress(late,Phase.Link(Some(pos))); val next = Progress(late.next,Phase.Link(Some(pos)))
      checkPeak(k,cost.inserts.size <= bounds.bytes / Measure.HeaderBytes && cost.stageRows >= 0 && cost.stageRows <= bounds.bytes / 64)
      val names = Vector.newBuilder[NamedStage]; val proofsOfInserts = Vector.newBuilder[StageProof]
      var declared = Map.empty[String,InsertBound]; var totalRows = BigInt(0); var totalChars = BigInt(0); var references = 0L; var stageBytes = BigInt(0); var proofBytes = BigInt(0)
      cost.inserts.foreach { insert =>
        checkPeak(k,Vector(insert.namespace,insert.source).forall(s => s.length <= config.units.rowJson && s.length <= ponygirls.clickhouse.RequestLimits.server.valueBytes && {
          val encoded = java.net.URLEncoder.encode(s,java.nio.charset.StandardCharsets.UTF_8).length.toLong
          encoded + s.count(c => c == '\\' || c == '\n' || c == '\r' || c == '\t' || c == 0)*3L <= ponygirls.clickhouse.RequestLimits.server.valueBytes
        }))
        val at = At(insert.table.name,insert.namespace,insert.source,SizedStage)
        checkPeak(k,kind != Logical.ValueBlock && family(kind).tables.contains(insert.table) && insert.table.named.nonEmpty &&
          insert.rows > 0 && insert.rows <= Content.BatchRows && insert.characters >= 0 && insert.characters <= Content.BatchCharacters &&
          insert.collectorReferenceBytes > 0 && insert.encodedBytes >= insert.largestFrame && insert.largestFrame > 0)
        val intents = promotionIntent(r,at,late,r.root)
        val intentBytes = intents.iterator.map(Measure.of).sum + Measure.HeaderBytes
        val line = intents.iterator.map(RawFiles.maxControlLine).max
        val room = ClickHouseTransferPromotion.wireRoom(insert.table,insert.namespace,insert.source)
        totalRows += insert.rows; totalChars += insert.characters; references += insert.collectorReferenceBytes; stageBytes += BigInt(insert.encodedBytes) + BigInt(room)*insert.rows
        checkPeak(k,totalRows <= cost.stageRows && totalChars <= cost.characters && totalRows*64 + references <= bounds.bytes &&
          stageBytes <= bounds.bytes && intentBytes <= config.units.bytes.min(bounds.bytes) && intents.size+1 <= config.units.rows && line <= config.units.rowJson &&
          BigInt(insert.largestFrame) + room <= config.units.rowJson &&
          ClickHouseTransferPromotion.verifiable(insert.table,insert.rows,insert.encodedBytes,config.maxAnswerBytes))
        val frame = StageContent(insert.largestFrame,r.root); val content = StageContent(insert.encodedBytes,r.root)
        // Price the variable lists with native encoders BEFORE constructing placeholder arrays.
        proofBytes += utf8(pack(StageProof(at,kind,Vector.empty,content))).size + BigInt(insert.rows)*(pack(frame).length+1) +
          ((BigInt(insert.collectorReferenceBytes)+2)/3)*4
        checkPeak(k,proofBytes <= bounds.bytes.min(config.units.bytes))
        proofsOfInserts += StageProof(at,kind,Vector.fill(insert.rows)(frame),content)
        names += NamedStage(content,utf8(SizedStage),Vector.fill(insert.collectorReferenceBytes)(0.toByte))
        val cap = InsertBound(insert.rows,insert.characters,insert.encodedBytes,insert.largestFrame,insert.collectorReferenceBytes,intentBytes,line)
        declared = declared.updated(at.table,declared.get(at.table).fold(cap)(_.union(cap)))
      }
      val overhead = Vector(data(State,ProgressKey,next),data(Journal,slot(prior.sequence),Receipt(prior,next,r.root,names.result(),cost.stageRows,cost.characters,proofsOfInserts.result())),
        data(State,RunningSeal,SealProgress(next.sequence,seal)))
      val bytesOver = overhead.iterator.map(Measure.of).sum + Measure.HeaderBytes
      val collector = Measure.deletion(Named,"0" * 41) + Measure.deletion(Remaining,"0" * 41)
      val proofs = (Link.Exact(k) +: alternate(record)).map(l => ponygirls.clickhouse.Row(Checked,alias(l),p.keyId,slots.head.columns))
      val enrollmentDeletes = if (kind == Logical.Enrollment) p.unique.map(key => Measure.deletion(Enrollment,key)).sum else 0L
      val deletion = (slots ++ proofs).iterator.map(a => Measure.deletion(a.kind,a.key)).sum + collector + enrollmentDeletes
      val blocks = obs.zip(nblocks).map { (o,n) => val last = id(blockKey(k,o.field,Long.MaxValue))
        BigInt(n) * (Measure.deletion(Index,last) + Measure.deletion(Checked,last) + collector) +
          Measure.deletion(BlockState,ClickHouseTransferBlocks.name(k,o.field)) + Measure.deletion(ValidatingBlock,ClickHouseTransferBlocks.name(k,o.field)) }.sum
      val positionRow = record match {
        case b: Record.ValueBlock =>
          val o = BlockObligation(r.binding,b.parent,b.field,valueForm(b.parent.kind,b.field),ValueRef(Long.MaxValue,r.root))
          Some(ClickHouseTransferBlocks.state(o,b.offset+b.bytes.size,Some(begin(o).sha)).copy(kind = ValidatingBlock))
        case _ => None
      }
      val validationBytes = positionRow.iterator.map(Measure.of).sum + proofs.iterator.map(Measure.of).sum + obs.map(o => Measure.of(ClickHouseTransferBlocks.start(o))).sum +
        (if (obs.nonEmpty || kind == Logical.ValueBlock) Measure.of(empty(State,OpenBlocks)) else 0L)
      val validationVersions = 4L + proofs.size + obs.size + (if (obs.nonEmpty || kind == Logical.ValueBlock) 2L else 0L)
      val versions = (BigInt(cost.versions) + slots.size + proofs.size + 5 + count*4 + obs.size*2 + (if (kind == Logical.Enrollment) p.unique.size else 0)).max(validationVersions)
      val charged = BigInt(bytesOver) + BigInt(validationBytes).max(BigInt(cost.bytes) + deletion + blocks)
      val materialized = obs.map { o => if (cost.streamed(o.field)) o.ref.length.min(BlockBytes) else o.ref.length }.map(BigInt(_)).sum
      val semantic = obs.filter(_.form == ValueForm.SemanticJson)
      val windows = semantic.iterator.map(o => BigInt((o.ref.length-1)/BlockBytes+1)).sum
      val framing = 512L + 2L*encodeKey(k).size
      val validateRead = (semantic.iterator.map(o => BigInt(o.ref.length)).sum*4+2)/3 + windows*framing
      val read = BigInt(bytes) + validateRead.max((materialized*8+2)/3 + count*framing)
      checkPeak(k,cost.continuationBytes >= 0 && cost.streamed.subsetOf(obs.map(_.field).toSet) && cost.versions >= 0 && cost.bytes >= 0 && cost.largestRow >= 0 && cost.largestRow <= config.units.rowJson && totalRows == cost.stageRows && totalChars == cost.characters &&
        cost.additionalConsumed >= 0 && count+1+cost.additionalConsumed <= bounds.records && windows+1 <= bounds.records && versions <= config.units.rows && charged <= bounds.bytes.min(config.units.bytes) && read <= bounds.bytes &&
        positionRow.forall(RawFiles.maxControlLine(_) <= config.units.rowJson) && overhead.forall(RawFiles.maxControlLine(_) <= config.units.rowJson) && proofs.forall(RawFiles.maxControlLine(_) <= config.units.rowJson))
      if (targets.nonEmpty) forwardRead = forwardRead.updated(region,forwardRead.getOrElse(region,0L).max(read.toLong))
      val erasures = Erasures(cost.additionalConsumed,count.toInt)
      val old = peaks.getOrElse(kind.toString,Peak(1,1,1,0,Map.empty,true,0,erasures,Map.empty))
      val exceptions = if (erasures == old.common) old.exceptions else {
        val id = Digest.hash(encodeKey(k)).hex
        exceptionBytes = Math.addExact(exceptionBytes,id.length+4L+pack(erasures).length)
        checkPeak(k,exceptionBytes <= bounds.bytes.min(config.units.bytes).min(config.units.rowJson.toLong)
          .min(ponygirls.clickhouse.ReadLimits.of(config.maxAnswerBytes).answerBytes))
        lastException = Some(k); old.exceptions.updated(id,erasures)
      }
      val caps = declared.foldLeft(old.tables) { case (m,(name,c)) => m.updated(name,m.get(name).fold(c)(_.union(c))) }
      peaks = peaks.updated(kind.toString,Peak(old.versions.max(versions.toLong),old.bytes.max(charged.toLong),old.readBytes.max(read.toLong),
        old.count.max(cost.inserts.size),caps,old.batch && cost.additionalConsumed == 0 && cost.inserts.isEmpty && cost.continuationBytes == 0 && obs.isEmpty && (kind == Logical.ValueBlock || !family(kind).groups.contains(kind)),old.position.max(maxPosition),old.common,exceptions))
      if (kind == Logical.Enrollment) {
        enrollment += bytes + Measure.HeaderBytes
        checkPeak(k,enrollment <= ponygirls.clickhouse.ReadLimits.of(config.maxAnswerBytes).answerBytes)
      }
      if (kind.accountKind.isEmpty) {
        // A nonempty ordered page may end with its last key even when that key is the
        // last in the archive; an empty terminal probe then ends the kind. The census's
        // own choice of EOF is not a property of the frozen records.
        val continued = Some(cursor(k)); val endings = Vector(None,continued)
        val progress = if (kind == Logical.values.head && lastKey.isEmpty) Progress.Initial else Progress(late,Phase.Copy(kind,lastKey))
        val singles = endings.map(n => price(r,progress,Page(Vector.empty,n),Vector(p)))
        price(r,Progress(late,Phase.Copy(kind,continued)),Page(Vector.empty,None),Vector.empty)
        recent :+= ((p,encode(record).size,lastKey,singles.map(_._1).max,singles.map(_._2).max)); while (recent.size > bounds.records || recent.iterator.map(_._2).sum > bounds.bytes) recent = recent.tail
        // The sum of individually framed blocks dominates every concatenation (including new statement cuts).
        // Near a native edge price every legal suffix using the real predecessor and both end cursors.
        if (recent.iterator.map(_._1.frameBytes).sum > bounds.bytes || recent.iterator.map(_._4).sum > config.units.rows || recent.iterator.map(_._5).sum > config.units.bytes.min(bounds.bytes).min(config.units.rowJson/6L)) {
          recent.indices.foreach { i => val suffix = recent.drop(i); val after = suffix.head._3
            val expected = if (kind == Logical.values.head && after.isEmpty) Progress.Initial else Progress(late,Phase.Copy(kind,after))
            endings.foreach(n => price(r,expected,Page(Vector.empty,n),suffix.map(_._1)))
          }
        }
        lastKey = Some(cursor(k))
      } else {
        opaqueCount += 1
        val (v,b) = decide(p,None,None,Vector(p))
        opaqueRows = (opaqueRows :+ (v -> p)).sortBy(-_._1).take(bounds.records)
        opaqueFrames = (opaqueFrames :+ (p.frameBytes -> p)).sortBy(-_._1).take(bounds.records)
        checkPeak(k,opaqueFrames.iterator.map(_._1).sum <= bounds.bytes)
        opaqueBytes = (opaqueBytes :+ (b -> p)).sortBy(-_._1).take(bounds.records)
      }
      seal = seal.add(record)
    }.adaptError { case TransferFailure(code,why,None) =>
      val range = if (why.contains(Logical.ValueBlock) && kind != Logical.ValueBlock) kind.id else rangeOf(k)
      TransferFailure(code,why.orElse(Some(kind)),Some(range)) }
  }
  def finish(): Unit = {
    if (expectedWindows != actualWindows) throw TransferFailure(Refusal.InvalidBytes,Some(Logical.ValueBlock),previousBlock.map(rangeOf))
    forwardProbes.foreach { case (region @ (k,range),counts) =>
      val cap = peaks(k.toString)
      val extra = counts.iterator.map { (target,n) => BigInt(n)*largestFrame.getOrElse(target,throw TransferFailure(Refusal.MissingLink,Some(k),Some(range))) }.sum
      val joined = BigInt(forwardRead(region))+extra
      if (joined > bounds.bytes) throw TransferFailure(Refusal.Limit,Some(k),Some(range))
      peaks = peaks.updated(k.toString,cap.copy(readBytes = cap.readBytes.max(joined.toLong)))
    }
    lastException.foreach { k =>
      val capacity = data(State,Capacity,peaks)
      checkPeak(k,RawFiles.maxControlLine(capacity) <= config.units.rowJson && Measure.of(capacity) <= bounds.bytes.min(ponygirls.clickhouse.ReadLimits.of(config.maxAnswerBytes).answerBytes))
    }
  }
  val view: ExportView = new ExportView {
    def witness = input.witness
    def requireUnchanged = input.requireUnchanged
    def validateClosure = input.validateClosure
    def fileWindow(f: FileId,o: Long,n: Int) = input.fileWindow(f,o,n)
    def page(kind: Logical, after: Option[Cursor]): IO[Page] = input.page(kind,after).flatTap { page => IO.defer {
      try page.check(kind,after,witness.snapshot,bounds) catch {
        case failure @ TransferFailure(_,_,None) =>
          // Page.check may have refused a record during encoding. Preserve that refusal and localize
          // it; a cursor-only refusal with no offending record stays a page-level refusal.
          var left = bounds.bytes
          val bad = if (page.records.size > bounds.records) page.records.lift(bounds.records) else page.records.find { row =>
            row.kind != kind || (try { left -= encode(row).size; left < 0 } catch { case _: TransferFailure => true })
          }
          throw failure.copy(range = bad.map(row => rangeOf(key(row))))
      }
      if (kind.accountKind.nonEmpty) largestOpaque = (largestOpaque.filter(_.kind == kind).toVector ++ after ++ page.next).maxByOption(encodeCursor(_).length)
      page.records.traverse_(charge) *> IO {
        price(r,if (kind == Logical.values.head && after.isEmpty) Progress.Initial else Progress(late,Phase.Copy(kind,after)),page,page.records.map(prepare(_,r.binding,family)))
        if (kind.accountKind.nonEmpty && page.next.isEmpty && lastKind.contains(kind)) {
          // A multi-statement opaque permutation can pack very differently. The sum of individually
          // framed units bounds every grouping without assuming the library repeats source order.
          val frames = opaqueFrames.iterator.map(_._1).sum
          if (opaqueCount > bounds.records || frames > Content.BatchCharacters || 6*frames+2*opaqueCount > config.maxAnswerBytes/2) {
            val k = key(opaqueFrames.head._2.row)
            val bytes = opaqueBytes.iterator.map { (_,p) => decide(p,largestOpaque,largestOpaque,Vector(p))._2 }.sum
            checkPeak(k,opaqueRows.iterator.map(_._1).sum <= config.units.rows && bytes <= config.units.bytes.min(bounds.bytes) && bytes*6 <= config.units.rowJson)
          }
          for (peak <- Vector(opaqueRows,opaqueBytes,opaqueFrames) if peak.nonEmpty) decide(peak.head._2,largestOpaque,largestOpaque,peak.map(_._2))
        }
      }
    }}
  }
  private def position(more: Int): Bytes = {
    if (more < 0 || more > bounds.bytes / 3) throw TransferFailure(Refusal.Limit)
    ClickHouseTransfer.Continue(true,Some(slot(late) + "/" + slot(late)),bounds.records-1,Some(Vector.fill(more)(0.toByte)),FamilyOrder.values.size,true).bytes
  }
}
