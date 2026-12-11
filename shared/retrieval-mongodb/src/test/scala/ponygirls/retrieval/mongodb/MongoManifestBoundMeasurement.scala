package ponygirls.retrieval.mongodb

import com.mongodb.client.{MongoClient, MongoClients}
import java.lang.management.ManagementFactory
import java.nio.file.Path
import java.time.Instant
import java.util.SplittableRandom
import java.util.concurrent.atomic.AtomicLong
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoFailure, OwnedMongo, TestDatabase, WriteUnit}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.{LexicalRule, WordCandidates}
import ponygirls.storage.StorageFailure
import scala.util.Using

/** Off-lane, on the same owned replica set and bounds as the Mongo suites. */
object MongoManifestBoundMeasurement {
  private val Small = 3
  private val Wide = 768
  private val WideSample = 100000
  private val WideMembership = 600000
  private val BodyBytes = 1300
  private val Page = StagedView.PageRows
  private val Source = "session"
  private val Owner = "owner"
  private val Owners = Set(Owner)
  private val Auth = ManifestAuthority("writer", None)
  private val Word = "cobalt"
  private val Pair = ProjectionAttribute(AttributeKey.parse("topic"), AttributeValue(Word))
  private val Header = ManifestDescription(Vector.empty, Set("reader"), true, false, None)
  private val DiskLimit = 20L * 1024 * 1024 * 1024
  private val Commands = Vector("find", "aggregate", "getMore", "insert", "update", "findAndModify", "delete",
    "commitTransaction", "abortTransaction", "killCursors")
  private def load = ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
  private def seconds(nanos: Long): String = f"${nanos / 1e9}%.3f"

  private final class Meter(admin: MongoClient, ownedRoot: Path) {
    private val peak = new AtomicLong
    private def sample(): Unit = {
      val child = new ProcessBuilder("du", "-sB1", ownedRoot.resolve("data").toString).start()
      val text = Using.resource(child.inputReader())(_.readLine())
      require(child.waitFor() == 0, "measuring allocated MongoDB data blocks failed")
      val bytes = text.takeWhile(_.isDigit).toLong
      peak.accumulateAndGet(bytes, (a, b) => math.max(a, b))
      require(bytes <= DiskLimit, s"owned data exceeded disk guard: $bytes")
    }
    private def requests(): Vector[Long] = {
      val rows = admin.getDatabase("admin").runCommand(Doc("serverStatus" -> Doc.int(1)), classOf[BsonDocument])
        .getDocument("metrics").getDocument("commands")
      Commands.map(c => rows.getDocument(c).getNumber("total").longValue())
    }
    def phase[A](name: String)(run: Phase => A): A = {
      peak.set(0L)
      sample()
      val sampling = new java.util.concurrent.FutureTask[Unit](() => {
        while (!Thread.currentThread().isInterrupted) { Thread.sleep(1000L); sample() }
      })
      val sampler = Thread.ofPlatform().daemon().start(sampling)
      val before = requests()
      val firstLoad = load
      val start = System.nanoTime()
      val p = new Phase(() => if (sampling.isDone) sampling.get())
      try run(p)
      finally {
        val elapsed = System.nanoTime() - start
        val lastLoad = load
        val after = requests()
        try {
          if (sampling.isDone) sampling.get()
        } finally { sampler.interrupt(); sampler.join() }
        sample()
        val counts = Commands.zip(after.zip(before).map(_ - _)).filter(_._2 != 0)
        println(s"$name units=${p.units} requests=${counts.map(_._2).sum} ${counts.mkString(" ")} " +
          s"bsonWritten=${p.bytes} wall=${seconds(elapsed)} unitTotal=${seconds(p.total)} longest=${seconds(p.longest)} " +
          f"load1=$firstLoad%.2f/$lastLoad%.2f diskPeakAllocated=${peak.get()}%d")
      }
    }
  }
  private final class Phase(check: () => Unit) {
    var units = 0
    var bytes = 0L
    var total = 0L
    var longest = 0L
    def unit[A](run: => (A, Long)): A = {
      check()
      val start = System.nanoTime()
      try {
        val (answer, wrote) = run
        bytes += wrote
        answer
      } finally {
        val elapsed = System.nanoTime() - start
        units += 1
        total += elapsed
        longest = math.max(longest, elapsed)
      }
    }
  }

  private final class Run(db: TestDatabase, meter: Meter, dimensions: Int, size: Int) {
    private val store = db.store()
    MongoRetrieval.prepare(store)
    private val profile = RetrievalProfile(EmbeddingSpace("shape", "1", dimensions, false, "", "", "cosine"), "1")
    private val mode: ManifestMode.Vectors = ManifestMode.Vectors(profile, ManifestVectorForm.Float32)
    private val index = new MongoRetrieval("bound", Some(profile), CandidatePolicy.candidatesPerLeg, None,
      RetrievalLimits.production, RetrievalLayout.Manifest)
    private val keys = new StagedKeys(index.ns)
    private val inc = store.write(index.on(_).createIncarnation(Source, Incarnation.Initial)(true))
    private val admission = Principals.one("reader")
    private val search = RetrievalQuery(admission, Word, RetrievalMode.Lexical, Vector.empty, false, 0, 1,
      EpochSeconds.fromInstant(Instant.now()), None, None)
    private val mainVector = Some(components(0))
    private val carried = size - ((size - 1) % Page + 1)
    private val bodyAlphabet = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz-_"

    private def components(slot: Int): List[Double] = {
      val rng = new SplittableRandom(slot.toLong)
      // Independent, exactly widened binary32 values; the first component also excludes a zero vector.
      1.0 :: List.fill(dimensions - 1)(rng.nextFloat().toDouble * 2 - 1)
    }
    private def piece(slot: Int, revised: Boolean, held: Boolean): RestorePiece = {
      val prefix = if (revised && slot >= carried) "new" else "old"
      val body = if (dimensions == Small) Word else {
        val rng = new SplittableRandom(~slot.toLong)
        String(Array.fill(BodyBytes)(bodyAlphabet(rng.nextInt(bodyAlphabet.length))))
      }
      val c = InputChunk(f"$prefix-$slot%07d", body, ChunkProvenance("message", Some("/content"), Some(0), Some(body.length)), Vector(Word))
      RestorePiece(c, if (held) HeldOrdinal.Legacy(Some(slot)) else HeldOrdinal.Dense, Some(components(slot)))
    }
    private def phase[A](name: String)(run: Phase => A): A = meter.phase(s"${dimensions}d $name")(run)
    private def write[A](p: Phase)(f: RetrievalUnit => A): A = p.unit {
      store.write { u => f(index.on(u)) -> UnitCounts.bytes(u) }
    }
    private def read[A](p: Phase)(f: RetrievalReads => A): A = p.unit { store.read(u => f(index.reads(u))) -> 0L }
    private def actual(u: WriteUnit, ids: Vector[String]): Long =
      ids.iterator.map(k => Encoded.bytes(u.in(MongoRetrieval.Staged).get(k).get).toLong).sum
    private def expected(revised: Boolean, held: Boolean): StageProgress = (0 until size).iterator
      .map(piece(_, revised, held)).foldLeft(StageProgress.Empty)(HeldProgress.append)

    private final case class Build(token: StageToken, desc: DescriptionToken, meta: String, pin: ManifestPin, digest: StageProgress)
    private def build(version: String, parent: Option[Build], held: Boolean): Build = {
      val full = phase(s"$version caller-digest")(_ => expected(parent.nonEmpty, held))
      val previous = parent.map(b => ManifestHead(b.pin, b.meta))
      val start = phase(s"$version begin") { p =>
        val desc = write(p)(_.beginDescription(DescriptionSpec(Source, inc, DescriptionTarget.Install(version, previous, Owners), version, Header, 1)))
        write(p)(_.appendDescription(desc, 0, Vector(Pair)))
        // A restore supersedes the current publication too, but the payload is fresh (no restore carry).
        val spec = StageSpec(Source, inc, version, previous, Auth, LexicalRule.id, mode, size, desc, Owners, Some(Owner),
          Option.unless(held)(parent.map(_.pin)).flatten, full.digest, None)
        val proof = Option.when(held) {
          RestoreSpec(spec, HeldPublication("legacy", Source, inc, ManifestPin(version, "sealed-source"), Owners, Some(Owner),
            LexicalRule.id, mode, size, full.digest), "sealed-export")
        }
        val token = proof match {
          case Some(r) => write(p)(_.beginRestore(r)(Some(Auth), _ == HeldAccess.Import(r))).stage
          case None => write(p)(_.beginStage(spec)(Some(Auth)))
        }
        (desc, token, proof)
      }
      val (desc, token, proof) = start
      phase(s"$version append") { p =>
        var progress = StageProgress.Empty
        for (_ <- parent if !held; first <- 0 until carried by StagedWrites.CarryRows) {
          val count = math.min(StagedWrites.CarryRows, carried - first)
          progress = write(p)(_.stagePart(token, StagePart.Carried(first, count, first))(Some(Auth)))
          require(progress.next == first + count)
        }
        (progress.next until size by Page).foreach { first =>
          val page = Vector.tabulate(math.min(Page, size - first))(i => piece(first + i, parent.nonEmpty, held))
          progress = proof match {
            case Some(r) => write(p)(_.restorePart(RestoreToken(token), RestorePart.Chunks(first, page))(Some(Auth), _ == HeldAccess.Import(r)))
            case None => write(p)(_.stagePart(token, StagePart.Chunks(first, page.map(_.chunk), page.map(_.components)))(Some(Auth)))
          }
        }
        require(progress == full)
      }
      phase(s"$version seal") { p =>
        var cursor = SealProgress(0, false)
        val steps = (size + Page - 1) / Page + 1 // one step per packed range, then the metadata page
        while (!cursor.sealedVersion && p.units < steps) {
          val previous = cursor.checked
          cursor = proof match {
            case Some(r) => write(p)(_.sealRestore(RestoreToken(token), full, previous)(Some(Auth), _ == HeldAccess.Import(r)))
            case None => write(p)(_.sealStage(token, full, previous)(Some(Auth)))
          }
          require(cursor.checked > previous)
        }
        require(cursor == SealProgress(steps, true))
      }
      val pin = phase(s"$version switch") { p =>
        val (answer, elapsed) = p.unit {
          // Measure only the switch unit; BSON accounting below is a separate, untimed inspection.
          val before = System.nanoTime()
          val installed = store.write { u =>
            val view = index.on(u)
            proof match {
              case Some(r) => view.restore(RestoreToken(token))(Some(Auth), _ == HeldAccess.Import(r))
              case None => view.installStage(token)(Some(Auth))
            }
          }
          (installed -> (System.nanoTime() - before)) -> 0L
        }
        val ids = Vector(keys.life(Source), keys.head(Source), keys.version(token)) ++ parent.toVector.flatMap { b =>
          Vector(keys.stage(b.token), keys.stageWork(b.token.id), keys.description(b.desc), keys.descriptionWork(b.meta))
        }
        p.bytes = store.read(u => ids.iterator.map(k => Encoded.bytes(u.in(MongoRetrieval.Staged).get(k).get).toLong).sum)
        require(elapsed <= p.longest)
        answer
      }
      val record = store.read(index.reads(_).manifestRecords(None, 1)).head
      require(record.head.pin == pin && record.digest == full.digest && record.chunkCount == size)
      Build(token, desc, record.head.metadataRevision, pin, full)
    }

    private def readBack(b: Build, revised: Boolean, held: Boolean): Unit = {
      phase(s"${b.pin.version} manifestPieces all") { p =>
        var digest = StageProgress.Empty
        (0 until size by Page).foreach { first =>
          val count = math.min(Page, size - first)
          val actual = read(p)(_.manifestPieces(Source, b.pin, first, count))
          require(actual.size == count)
          actual.zipWithIndex.foreach { (v, i) =>
            val expected = piece(first + i, revised, held)
            require(v.ordinal == first + i && v.chunkId == expected.chunk.id && v.hasVector && v.digest == HeldProgress.pieceDigest(expected))
            digest = StageProgress.combine(digest, v.digest)
          }
        }
        require(digest == b.digest)
      }
      if (held) phase(s"${b.pin.version} publishedVectors all") { p =>
        val publication = HeldPublication(index.namespace, Source, inc, b.pin, Owners, Some(Owner), LexicalRule.id, mode, size, b.digest.digest)
        (0 until size by Page).foreach { first =>
          val count = math.min(Page, size - first)
          val actual = read(p)(_.publishedVectors(Source, b.pin, first, count, ReadDeadline.StoreDefault)(_ == HeldAccess.Export(publication)))
          require(actual.held == publication && actual.pieces.size == count)
          actual.pieces.zipWithIndex.foreach { (v, i) =>
            val wanted = piece(first + i, revised, held = true)
            require(v.slot == first + i && v.chunkId == wanted.chunk.id && v.ordinal == wanted.ordinal &&
              v.components.iterator.map(java.lang.Double.doubleToRawLongBits).sameElements(wanted.components.get.iterator.map(java.lang.Double.doubleToRawLongBits)))
          }
        }
      }
    }

    private def rank(m: RetrievalMode): RankRequest = RankRequest(search.scope, m,
      Option.when(m == RetrievalMode.Hybrid)(LexicalRule.compileWeb(Word)), Vector.empty, HybridReach.Embedded,
      WordCandidates.BoundedPieces, SemanticWindow.Chunks, RankRequest.SemanticScan.Completed, SourceOrder.Encoded,
      1, RankPage.Page(0, 1), ReadDeadline.StoreDefault)
    private val members = MembersRequest(search.scope, ValueCorpus.Heads,
      Vector(MemberClause(LexicalRule.compileTerm(Vector(Word)), Vector.empty, Vector.empty)), SourceOrder.Utf8, ReadDeadline.StoreDefault)
    private val broad: Vector[(String, RetrievalReads => String)] = Vector(
      "word search" -> (u => { val r = u.search(search, None); s"total=${r.total} ids=${r.hits.map(_.chunk.id)}" }),
      "exact rank" -> (u => { val r = u.rank(rank(RetrievalMode.Semantic), mainVector); s"total=${r.total} leg=${r.legRows} ids=${r.refs.map(_.chunkId)}" }),
      "hybrid rank" -> (u => { val r = u.rank(rank(RetrievalMode.Hybrid), mainVector); s"total=${r.total} leg=${r.legRows} ids=${r.refs.map(_.chunkId)}" }),
      "members" -> (u => u.members(members, Vector.empty[MemberRef])(_ :+ _).mkString))
    private def probe[A](name: String)(f: RetrievalReads => A): Either[String, A] = phase(name) { p =>
      val outcome = try Right(read(p)(f)) catch {
        case e: RetrievalError => Left((e.code +: e.reason.toList.map(_.id)).mkString("/"))
        case e: StorageFailure => Left(e.failureClass.code)
        case e: MongoFailure => Left(e.code)
      }
      println(s"${dimensions}d $name result=$outcome")
      outcome
    }
    private def readShapes(b: Build): Vector[Either[String, String]] = {
      val results = broad.map((name, f) => probe(s"$name n=$size")(f))
      probe(s"values n=$size")(_.values(ValuesQuery(search.scope, ValueCorpus.Heads, Pair.key, ValueOrder.ByValue,
        None, None, 1, ValuesBudget.Unrestricted)))
      probe(s"facets n=$size")(_.facets(FacetsQuery(search.scope, ValueCorpus.Publications, Vector(FacetField(1, Pair.key, 1)), ValuesBudget.Unrestricted)))
      for (count <- Vector(Page, Page + 1)) {
        probe(s"manifestPieces page=$count at version n=$size")(u => u.manifestPieces(Source, b.pin, size - Page, count).size)
        val publication = HeldPublication(index.namespace, Source, inc, b.pin, Owners, Some(Owner), LexicalRule.id, mode, size, b.digest.digest)
        probe(s"publishedVectors page=$count at version n=$size")(u =>
          u.publishedVectors(Source, b.pin, size - Page, count, ReadDeadline.StoreDefault)(_ == HeldAccess.Export(publication)).pieces.size)
      }
      results
    }

    private def boundaries(reads: Vector[(String, RetrievalReads => String)], full: Vector[Either[String, String]]): Unit = {
      // For scan probes only, expose prefixes of the installed payload in separate snapshots. Reset the sole
      // changed scalar on exit; no restore/seal/readback validation relies on these synthetic headers.
      val key = keys.head(Source)
      val original = store.read(_.in(MongoRetrieval.Staged).get(key).get)
      def at(n: Int): Unit = store.write { u =>
        val row = original.clone()
        row.put("identity", original.getDocument("identity").clone().append("count", Doc.int(n)))
        u.admit(1, 1)
        u.in(MongoRetrieval.Staged).put(row)
      }
      try reads.zip(full).foreach { case ((name, f), result) =>
        if (result.isLeft) {
          var good = 0
          var bad = size
          var unusable = false
          val capacity = "unavailable/capacity-exceeded"
          // Ordinary search also has a known hard candidates bound on this fixed short-body fixture.
          if (name == "word search") {
            val cap = SearchLimits.MaxCandidates
            at(cap)
            if (probe(s"$name prefix=$cap")(f).isRight) good = cap
            at(cap + 1)
            if (probe(s"$name prefix=${cap + 1}")(f) == Left(capacity)) bad = cap + 1
          }
          while (!unusable && bad - good > 1) {
            val next = good + (bad - good) / 2
            at(next)
            probe(s"$name prefix=$next")(f) match {
              case Right(_) => good = next
              case Left(`capacity`) => bad = next
              case Left(_) => unusable = true
            }
          }
          if (!unusable && (bad != size || result == Left(capacity)))
            println(s"${dimensions}d $name boundary lastAnswer=$good firstCapacity=$bad")
          else println(s"${dimensions}d $name boundary not established; answer through $good, refusal at $bad")
        } else println(s"${dimensions}d $name no refusal through $size")
      } finally store.write { u => u.admit(1, 1); u.in(MongoRetrieval.Staged).put(original) }
    }

    private def drain(): Unit = {
      phase("purge") { p => p.unit {
        store.write { u =>
          index.on(u).purgeManifest(Source, inc)
          () -> actual(u, Vector(keys.life(Source), keys.detachWork(Source, inc)))
        }
      } }
      phase("collect") { p =>
        var next = 0L
        var origins = 0L
        var working = true
        val limit = 10L * (size / Page + 1)
        while (working && next < limit) {
          val step = write(p)(_.collectManifest(next))
          next = step.next
          origins += step.reclaimedParts
          working = step.progressed
        }
        require(!working)
        println(s"${dimensions}d collect checkpoint=$next reclaimedOrigins=$origins")
      }
      require(db.rows(MongoRetrieval.Staged).map(_.getString("_id").getValue).toSet == Set(keys.life(Source), keys.checkpoint))
    }
    def membershipOnly(): Unit = {
      build("whole", None, held = false)
      val (name, f) = broad.last
      boundaries(Vector(name -> f), Vector(probe(s"$name n=$size")(f)))
    }
    def run(): Unit = {
      val whole = build("whole", None, held = false)
      if (dimensions == Small) {
        readBack(whole, revised = false, held = false)
        val child = build("carry", Some(whole), held = false)
        readBack(child, revised = true, held = false)
        val restored = build("restore", Some(child), held = true)
        readBack(restored, revised = true, held = true)
        boundaries(broad, readShapes(restored))
        drain()
      } else {
        boundaries(broad, readShapes(whole))
      }
    }
  }

  def main(args: Array[String]): Unit = {
    require(args.isEmpty || args.toList == List("members-768"))
    val server = OwnedMongo.required
    val ownedRoot = Path.of(sys.env("PONYGIRLS_OWNED_MONGODB_ROOT"))
    Using.resource(MongoClients.create(server.uri)) { admin =>
      val meter = new Meter(admin, ownedRoot)
      if (args.isEmpty) {
        Using.resource(new TestDatabase(server))(db => new Run(db, meter, Small, RetrievalUnit.MaxManifestPieces).run())
        Using.resource(new TestDatabase(server))(db => new Run(db, meter, Wide, WideSample).run())
      } else Using.resource(new TestDatabase(server))(db => new Run(db, meter, Wide, WideMembership).membershipOnly())
    }
  }
}
