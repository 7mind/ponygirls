package ponygirls.retrieval.mongodb

import com.mongodb.client.{MongoClients, MongoDatabase}
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, OwnedMongo, Reads, TestDatabase}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.{LexDoc, LexicalRule, WordCandidates}
import ponygirls.storage.StorageFailure
import scala.collection.mutable
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** Off-lane. Seed only the read-facing rows in an owned database; stage, install and consent are exercised by the suites. */
object MongoRankRestrictionMeasurement {
  import MongoRetrieval.{Chunks, Layouts, Sources, Staged, Vectors}
  import StagedDocuments.{head, header, life, mode, payload, row, rule}

  private val Heads = 24506
  private val Sparse = 17
  private val PiecesPerHead = 24
  private val VectorHeads = 1024
  private val Dimensions = 768
  private val CompactIdBytes = 36
  private val WideIdBytes = RetrievalChecks.MaxSourceIdBytes
  private val InsertBatch = 64
  private val PageSize = RetrievalViews.ScopeKeysPerRead
  private val Version = "version-1"
  private val Audience = Set("reader")
  private val Word = "cobalt"
  private val Profile = RetrievalProfile(EmbeddingSpace("benchmark", "synthetic", Dimensions, false, "", "", "cosine"), "restriction")
  private val VectorMode = ManifestMode.Vectors(Profile, ManifestVectorForm.Float32)
  private val SlotVector = 1f +: Vector.fill(Dimensions - 1)(0f)
  private val Wanted = Some(SlotVector.map(_.toDouble).toList)
  private val Leg = CandidatePolicy.candidatesPerLeg
  private val Scope = RetrievalQuery(Principals.one("reader"), Word, RetrievalMode.Hybrid, Vector.empty,
    false, 0, 1, EpochSeconds(0)).scope
  private val Description = header(ManifestDescription(Vector.empty, Audience, eligible = true, archived = false, None))
  private val Content = List.tabulate(PiecesPerHead)(i => InputChunk(f"piece-$i%03d", Word, ChunkProvenance("body", None, None, None)))
  private val Postings = LexicalPages.analysis(LexicalRule.analyze(Vector(Word)), StagedView.PageBytes)

  private def uuid(n: Int): String = f"$n%08x-0000-0000-0000-000000000000"
  private def source(n: Int, width: Int): String = uuid(n).padTo(width, 'x')
  private def commandBytes(collection: String, pipeline: Seq[BsonDocument]): Long = RankingScan.rankCommandBytes(collection, pipeline)

  private final class Stats {
    var measures = 0
    var commands = 0
    var charged = 0L
    var proposed = 0L
    var maxPacket = 0L
    override def toString: String = s"$measures/$commands/$charged/$proposed/$maxPacket"
  }
  private final class Meter {
    val phases = mutable.LinkedHashMap.empty[String, Stats]
    var admitted = 0
    var postings = 0
    var vectors = 0
    var pieces = 0
    private def stats(collection: String, pipeline: Seq[BsonDocument]): Stats = {
      val phase = collection match {
        case Layouts => "binding"
        case Sources => if (pipeline.exists(s => s.containsKey("$project") && s.getDocument("$project").containsKey("head")) ||
            pipeline.exists(s => s.containsKey("$project") && s.getDocument("$project").containsKey("pub.id"))) "source-meta" else "source-id"
        case Vectors => "vectors"
        case Chunks => "postings"
        case Staged =>
          val filter = pipeline.head.getDocument("$match")
          def family(d: BsonDocument): String = {
            if (d.containsKey("$and")) family(d.getArray("$and").get(0).asDocument())
            else {
              val id = d.get("_id")
              if (id.isString) id.asString().getValue.take(2)
              else {
                val bound = id.asDocument()
                if (bound.containsKey("$in")) bound.getArray("$in").get(0).asString().getValue.take(2)
                else bound.values().iterator().next().asString().getValue.take(2)
              }
            }
          }
          family(filter) match {
            case "h/" => "headers"
            case "r/" | "p/" => "ranges-parts"
            case "b/" => if (pipeline.exists(s => s.containsKey("$project") && s.getDocument("$project").containsKey("vector"))) "vectors" else "postings"
            case other => other
          }
        case other => other
      }
      phases.getOrElseUpdate(phase, new Stats)
    }
    def sent(from: Reads, rows: Seq[BsonDocument], within: Option[FiniteDuration]): Vector[BsonDocument] = {
      val s = stats(from.name, rows)
      s.commands += 1
      s.maxPacket = s.maxPacket.max(commandBytes(from.name, rows))
      val measure = rows.last.containsKey("$group")
      if (measure) s.measures += 1
      val result = from.aggregate(rows, within)
      s.charged += result.iterator.map(doc => Encoded.bytes(doc).toLong).sum
      if (measure) result.headOption.foreach(r => s.proposed += r.getNumber("bytes").longValue())
      result
    }
    def bytes: Long = phases.valuesIterator.map(_.charged).sum
    def describe: String = s"admitted=$admitted pieces=$pieces postings=$postings vectors=$vectors dimensions=$Dimensions bytes=$bytes " +
      phases.iterator.map((phase, stats) => s"$phase=$stats").mkString(" ")
    def input(scan: RankingInput): RankingInput = new RankingInput {
      def checkScope(selection: RetrievalScope): Unit = scan.checkScope(selection)
      def checkRule(): Unit = scan.checkRule()
      def selected(publications: Boolean, only: Option[RetrievalProfile], attributes: Set[AttributeKey], order: SourceOrder,
        scanOrder: SourceOrder, restriction: Option[RankRestriction]) =
        scan.selected(publications, only, attributes, order, scanOrder, restriction).map { selected => admitted += 1; selected }
      def pieces(h: Head, analysis: Boolean)(visit: (Int, Long, String, () => LexDoc) => Unit): Unit =
        scan.pieces(h, analysis) { (n, tie, id, analyzed) =>
          Meter.this.pieces += 1
          if (analysis) postings += 1
          visit(n, tie, id, analyzed)
        }
      def distances(selected: RankingScan.Selected, wanted: Array[Double]): Array[Double] = {
        val found = scan.distances(selected, wanted)
        vectors += found.count(!_.isNaN)
        found
      }
    }
  }

  private final class Fixture(db: MongoDatabase, layout: RetrievalLayout, index: MongoRetrieval, width: Int, dense: Boolean) {
    private val keys = new StagedKeys(index.ns)
    private def publish(name: String, docs: Iterator[BsonDocument]): Unit =
      docs.grouped(InsertBatch).foreach(batch => db.getCollection(name, classOf[BsonDocument]).insertMany(batch.asJava))
    private def count(n: Int): Int = if (dense && n < VectorHeads) PiecesPerHead else 0
    private def root(n: Int): String = uuid(n)
    private def job(n: Int): String = "job-" + root(n)
    private def pack(n: Int): Packed = ChunkPages.pack(root(n), if (count(n) == 0) Nil else Content, RetrievalLimits.production)
    private def numbers = Iterator.range(0, Heads)
    private def denseNumbers = Iterator.range(0, if (dense) VectorHeads else 0)
    def seed(): Unit = layout match {
      case RetrievalLayout.Direct =>
        publish(Layouts, Iterator.single(MongoRetrieval.ruleDocument(index.ns)))
        publish(Sources, numbers.map { n =>
          val id = source(n, width)
          val h = pack(n).head
          val p = PubDoc(root(n), Version, Profile.id, Profile.space.id, Vector.empty, job(n), h)
          SourceDoc(Version, "digest", Profile.id, 1L, Some(h), false, Some(h), true, false, None, Audience.toVector, Vector.empty,
            Vector.empty, None, Some(p), None, Version).document(Keys.source(index.ns, id), index.ns)
        })
        publish(Chunks, denseNumbers.flatMap(n => pack(n).pages.iterator.map(_._1)))
        publish(Vectors, denseNumbers.map { n =>
          val held = Vector.tabulate(PiecesPerHead)(i => Doc("n" -> Doc.int(i), "v" -> Doc.vector(SlotVector.toArray)))
          row(Keys.vectorPage(job(n), 0), "held" -> Doc.array(held))
        })
      case RetrievalLayout.Manifest =>
        publish(Layouts, Iterator.single(StagedView.layoutRule(index.ns)))
        publish(Staged, numbers.map { n =>
          val id = source(n, width)
          val r = root(n)
          val identity = Doc("mode" -> mode(VectorMode), "rule" -> rule(LexicalRule.id), "count" -> Doc.int(count(n)),
            "owners" -> Doc.texts(Vector.empty), "admissionOwner" -> Doc.optional(None: Option[String])(Doc.text), "digest" -> Doc.text("digest"))
          row(keys.head(id), "source" -> Doc.text(id), "encoded" -> Doc.text(Keys.base64(id)), "incarnation" -> life(Incarnation.Initial),
            "head" -> head(ManifestHead(ManifestPin(Version, r), Version)), "root" -> Doc.text(r), "identity" -> identity,
            "meta" -> Doc.text(r), "header" -> Description)
        } ++ denseNumbers.flatMap { n =>
          val r = root(n)
          val origins = Iterator(
            row(keys.range(r, 0), "first" -> Doc.int(0), "count" -> Doc.int(PiecesPerHead), "offset" -> Doc.int(0), "origin" -> Doc.text(r)),
            row(keys.part(r), "count" -> Doc.int(PiecesPerHead), "references" -> Doc.long(1L)))
          origins ++ Content.iterator.zipWithIndex.map { (c, slot) =>
            row(keys.piece(r, slot), (payload(c) ++ Vector("slot" -> Doc.int(slot), "analysis" -> Doc.bytes(Postings),
              "vector" -> Doc.vector(SlotVector.toArray), "offer" -> org.bson.BsonNull.VALUE))*)
          }
        })
    }
  }

  private def run(layout: RetrievalLayout, width: Int, dense: Boolean): Unit = Using.resource(new TestDatabase(OwnedMongo.required)) { db =>
    Using.resource(MongoClients.create(db.server.uri)) { client =>
      val store = db.store()
      MongoRetrieval.prepare(store)
      val index = new MongoRetrieval("restriction", Some(Profile), Leg, None, RetrievalLimits.production, layout)
      val database = client.getDatabase(db.name)
      val build = System.nanoTime()
      new Fixture(database, layout, index, width, dense).seed()
      val ids = Vector.tabulate(Heads)(source(_, width))
      println(f"$layout heads=$Heads idBytes=$width denseHeads=${if (dense) VectorHeads else 0} piecesPerDenseHead=$PiecesPerHead seededSeconds=${(System.nanoTime() - build) / 1e9}%.3f")

      def measure(label: String, supplied: Vector[String], sought: Boolean, ranking: Boolean,
        refusal: Option[UnavailableReason] = None, absent: Boolean = false): Meter = {
        val m = new Meter
        val restriction = Option.unless(absent)(RankRestriction.of(supplied))
        val scope = if (absent) Scope.copy(among = Some(SourceIds.of(supplied.toSet))) else Scope
        val time = ReadDeadline.StoreDefault.start()
        val start = System.nanoTime()
        val answer = try {
          store.read { unit =>
            val view = layout match {
              case RetrievalLayout.Direct => new RetrievalViews(index, unit) {
                override def measureSeekRestriction: Boolean = sought
                override def rankAggregate(from: Reads, rows: Seq[BsonDocument], within: Option[FiniteDuration]) = m.sent(from, rows, within)
              }
              case RetrievalLayout.Manifest => new StagedView(index, unit) {
                override def measureSeekRestriction: Boolean = sought
                override def rankAggregate(from: Reads, rows: Seq[BsonDocument], within: Option[FiniteDuration]) = m.sent(from, rows, within)
              }
            }
            if (ranking) {
              val request = RankRequest(scope, RetrievalMode.Hybrid, Some(LexicalRule.compileWeb(Word)), Vector.empty,
                HybridReach.Embedded, WordCandidates.AllMatches, SemanticWindow.Chunks, RankRequest.SemanticScan.Completed,
                SourceOrder.Utf8, 1, RankPage.Page(0, 1), ReadDeadline.StoreDefault, restriction)
              request.checkWithRestriction(RankRequest.rankingLimit(request.mode, Leg))
              val answer = time.run(new RetrievalRanking(index, view).ranked(request, Wanted, time,
                (s, t) => m.input(view.rankingInput(s, t)), validate = false))
              val matching = if (dense) supplied.distinct.intersect(ids.take(VectorHeads)).sorted else Vector.empty
              require(answer.legRows.contains(math.min(matching.size * PiecesPerHead, Leg).toLong) &&
                answer.total == math.min(matching.size, (Leg + PiecesPerHead - 1) / PiecesPerHead) &&
                answer.refs.map(r => r.source -> r.chunkId) == matching.headOption.map(_ -> Content.head.id).toList,
                s"incorrect rank: $answer")
              s"answered=${answer.total} legRows=${answer.legRows.get}"
            } else {
              val scan = m.input(view.rankingInput(scope, time))
              scan.checkRule()
              val seen = scan.selected(true, Some(Profile), Set.empty, SourceOrder.Encoded, SourceOrder.Encoded, restriction).map(_._2.id).toSet
              require(seen == supplied.toSet, s"incorrect selection: ${seen.size} != ${supplied.distinct.size}")
              "answered"
            }
          }
        } catch {
          case e: RetrievalError if e.reason.nonEmpty => e.reason.get.id
          case e: StorageFailure => e.failureClass.code
        }
        println(f"$layout/$width $label supplied=${supplied.size} distinct=${supplied.distinct.size} $answer " +
          f"seconds=${(System.nanoTime() - start) / 1e9}%.3f ${m.describe}")
        refusal match {
          case None => require(answer.startsWith("answered"), s"$label unexpectedly refused: $answer")
          case Some(reason) => require(answer == reason.id, s"$label expected ${reason.id}, got $answer")
        }
        m
      }

      def boundary(probe: Meter, count: Int): Int = {
        val binding = probe.phases("binding")
        val selection = if (layout == RetrievalLayout.Direct) 2 else 1
        val measure = Encoded.bytes(Doc("_id" -> org.bson.BsonNull.VALUE, "bytes" -> Doc.long(0L)))
        val (perBatch, remainder) = (selection * measure, probe.bytes - binding.charged - selection * measure)
        require(remainder % PageSize == 0, s"nonuniform fixture: $remainder")
        val perHead = remainder / PageSize
        val boundary = (1 to count).takeWhile(n => binding.charged + n * perHead + ((n + PageSize - 1) / PageSize) * perBatch <= SearchLimits.MaxBytes).last
        println(s"$layout/$width derived boundary=$boundary bindBytes=${binding.charged} perHead=$perHead perBatch=$perBatch max=${SearchLimits.MaxBytes}")
        boundary
      }

      val sparse = ids.takeRight(Sparse)
      measure("keyed-sparse-selection", sparse :+ sparse.head, sought = false, ranking = false)
      measure("seek-sparse-selection", sparse, sought = true, ranking = false,
        refusal = Option.when(width == WideIdBytes)(UnavailableReason.CapacityExceeded))
      // A single small call also records complete BSON as received by MongoDB, including session fields.
      if (dense) {
        database.runCommand(Doc("profile" -> Doc.int(2)))
        val packet = try measure("keyed-wire-sample", ids.take(PageSize), sought = false, ranking = false)
        finally database.runCommand(Doc("profile" -> Doc.int(0)))
        val commands = database.getCollection("system.profile", classOf[BsonDocument]).find(Doc("command.aggregate" -> Doc("$exists" -> Doc.flag(true))))
          .iterator()
        val wire = Using.resource(commands)(_.asScala.map(r => Encoded.bytes(r.getDocument("command"))).toVector)
        val guarded = packet.phases.valuesIterator.map(_.maxPacket).max
        require(wire.nonEmpty && wire.max <= guarded)
        println(s"$layout encoded profiler command max=${wire.max}, framed maximum=$guarded")
        measure("keyed-all-selection", ids, sought = false, ranking = false)
        measure("seek-all-selection", ids, sought = true, ranking = false)
        measure("absent-among-hybrid", ids.take(Sparse), sought = false, ranking = true, absent = true)
        measure("keyed-selective-hybrid", ids.take(Sparse), sought = false, ranking = true)
        val probe = measure("keyed-hybrid-probe", ids.take(PageSize), sought = false, ranking = true)
        val n = boundary(probe, VectorHeads)
        measure("keyed-hybrid-last-pass", ids.take(n), sought = false, ranking = true)
        measure("keyed-hybrid-first-refused", ids.take(n + 1), sought = false, ranking = true, Some(UnavailableReason.CapacityExceeded))
        measure("keyed-all-hybrid", ids, sought = false, ranking = true, Some(UnavailableReason.CapacityExceeded))
      } else {
        val probe = measure("keyed-wide-probe", ids.take(PageSize), sought = false, ranking = false)
        val n = boundary(probe, Heads)
        measure("keyed-wide-last-pass", ids.take(n), sought = false, ranking = true)
        measure("keyed-wide-first-refused", ids.take(n + 1), sought = false, ranking = true, Some(UnavailableReason.CapacityExceeded))
        measure("keyed-all-wide", ids, sought = false, ranking = true, Some(UnavailableReason.CapacityExceeded))
      }
    }
  }

  def main(args: Array[String]): Unit = {
    require(args.isEmpty, "no arguments")
    println("phase=measurement commands/all aggregate commands/charged BSON/proposed payload BSON/largest framed command")
    for (layout <- RetrievalLayout.values) {
      run(layout, CompactIdBytes, dense = true)
      run(layout, WideIdBytes, dense = false)
    }
  }
}
