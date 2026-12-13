package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import java.time.Clock
import java.util.UUID
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.*
import ManifestArchiveInterfaces.*

private[mongodb] object ManifestArchiveMongoFixture {
  val options: SearchDoor.SharedIndex = SearchDoor.SharedIndex(ArchiveSearchPolicy.statementDeadlineMillis.millis, SearchDoor.Scan.Exact)
  def apply(config: Config)(work: ManifestArchiveMongoFixture => Unit): Unit =
    MongoManifestSearchFixture.store(config)(owned => work(new ManifestArchiveMongoFixture(owned)))
}

private[mongodb] final class ManifestArchiveMongoFixture(owned: ContractStore) extends ManifestArchiveStoreContract.Fixture {
  private val archive = owned.archive.asInstanceOf[MongoStorage]
  private val units = archive.searchUnits.get
  // The legacy forwarding fixture's preference hook uses a second, unjoined writer. All preference changes here
  // go through the real joined account mutation so admission and the fresh-epoch veto observe the same authority.
  val store: ContractStore = new ContractStore {
    export owned.{chooseIndexing as _, *}
    override def chooseIndexing(owner: String, on: Boolean): Unit = owned.accounts.write { unit =>
      unit.accounts.indexing(IndexingService.Chronicle, owned.config.indexingPolicy)
        .setChoice(owner, if (on) IndexingChoice.Enable else IndexingChoice.Disable)
      ()
    }
  }
  def restart(config: Config): ManifestArchiveMongoFixture = new ManifestArchiveMongoFixture(owned.under(config))
  private var advance = 0L
  private val recorded = scala.collection.mutable.ArrayBuffer.empty[(RetrievalScope, ReadDeadline, Option[QualifyingIds])]
  private val fetchedIds = scala.collection.mutable.ArrayBuffer.empty[UUID]
  private val rankProbe = new ManifestArchiveStoreContract.RankProbe(() => ())
  private var projectedStatements = 0
  private var projectedBytes = 0L
  private val observer = new ManifestArchiveMongoJoined.Observer {
    override def retrieval(scope: RetrievalScope, deadline: ReadDeadline, ids: Option[QualifyingIds]): Unit =
      recorded += ((scope, deadline, ids))
    override def fetched(id: UUID): Unit = { fetchedIds += id; () }
    override def projected(statements: Int, bytes: Long): Unit = {
      projectedStatements += statements
      projectedBytes += bytes
    }
  }
  val joined: Joined = reader(ManifestArchiveMongoFixture.options)
  def reader(settings: SearchDoor.SharedIndex): Joined = new ManifestArchiveMongoJoined(archive, owned.config,
    owned.catalog.preferred, settings, Clock.systemUTC(), () => System.nanoTime() + advance, rankProbe.rank, observer)
  def observations: Vector[(RetrievalScope, ReadDeadline, Option[QualifyingIds])] = recorded.toVector
  def libraryRanks: Int = rankProbe.count
  def advanceReadClock(by: FiniteDuration): Unit = advance += by.toNanos
  def fetchedPieces: Vector[UUID] = fetchedIds.toVector
  def projection: (Int, Long) = projectedStatements -> projectedBytes

  def installed(corpus: ValueCorpus, id: UUID): (Incarnation, ManifestPin) = units.read { (_, pieces, heads) =>
    val reads = if (corpus == ValueCorpus.Heads) heads else pieces
    val source = id.toString
    reads.incarnation(source) -> reads.manifestHead(source).get.pin
  }

  /** Measurement/refusal background only. No planted rows are used in any registered contract case.
    * These are unindexed live heads: real source/revision codecs, no fabricated publication or receipt. */
  def backgroundHeads(count: Int): Unit = {
    val prototype = Fixtures.snapshot()
    val raw = """{"type":"session","id":"background","version":3}""" + "\n"
    val digest = Wire.hash(raw)
    (0 until count).grouped(128).foreach { batch =>
      val made = batch.map { i =>
        val id = UUID.randomUUID()
        val identity = prototype.source.copy(collectorNamespace = id.toString, producerSessionId = "background")
        val request = prototype.copy(requestId = UUID.randomUUID(), source = identity, digest = digest, messages = Nil,
          files = List(RawFile("session.jsonl", digest, raw)), metadata = prototype.metadata.copy(title = s"background $i", project = Some("envelope")))
        val key = Wire.hash(Wire.canonical(Wire.encode(SourceIdentity.codecJson, identity)))
        val head = StoredSource(id, "a", key, 1, false, identity.producerSessionId, None, None)
        head -> Cut.revision(id, 1, None, request, archive.limits.content)
      }
      archive.writing { unit =>
        Sources.collection.in(unit).insertAll(made.map((source, _) => Sources.document(source)))
        Revisions.collection.in(unit).insertAll(made.map((_, cut) => Revisions.document(cut.revision)))
        made.foreach { (_, cut) => cut.content().foreach(row => row.collection.in(unit).insert(row.document)) }
      }
    }
  }

  /** A real replacement in the same index, with unchanged native publication and receipt. */
  def replaceInstallWithoutReceipt(id: UUID): Unit = units.writeJoined(MongoSearchUnits.Switches(1, 0)) { (_, _, pieces, _) =>
    val record = pieces.manifestRecords(None, 100).find(_.source == id.toString).get
    val version = s"${record.head.pin.version}.without-receipt"
    val expected = Some(record.head)
    val authority = ManifestAuthority("archive-test", None)
    def permit = Some(authority)
    val description = pieces.beginDescription(DescriptionSpec(record.source, record.incarnation,
      DescriptionTarget.Install(version, expected, record.owners), UUID.randomUUID().toString,
      record.description.copy(attributes = Vector.empty), record.description.attributes.size))
    if (record.description.attributes.nonEmpty) pieces.appendDescription(description, 0, record.description.attributes)
    val stage = pieces.beginStage(StageSpec(record.source, record.incarnation, version, expected, authority, LexicalRule.id,
      record.mode, record.chunkCount, description, record.owners, record.admissionOwner, Some(record.head.pin), record.digest, None))(permit)
    val progress = pieces.stagePart(stage, StagePart.Carried(0, record.chunkCount, 0))(permit)
    // A MongoDB seal step verifies a piece range OR an attribute page. Walk the returned cursor,
    // advancing once per nonterminal verification; do not install a partially sealed stage.
    var seal = SealProgress(0, false)
    var remaining = record.chunkCount + record.description.attributes.size + 1
    while (!seal.sealedVersion) {
      require(remaining > 0)
      val next = pieces.sealStage(stage, progress, seal.checked)(permit)
      require(next.sealedVersion || next.checked > seal.checked)
      seal = next
      remaining -= 1
    }
    pieces.installStage(stage)(permit)
    ()
  }
}
