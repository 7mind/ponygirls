package chronicle.storage.clickhouse

import chronicle.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import ponygirls.clickhouse.{Wire, WireAnswer, WireRequest}
import scala.concurrent.duration.Duration

/** What the statements of a case cost on the wire: their number and the time spent inside the wire's `send`. */
private object ClickHouseArchiveCommonLegWire {
  val statements = new AtomicLong
  val nanos = new AtomicLong
  def reset(): Unit = { statements.set(0); nanos.set(0) }
  final class Timed(inner: Wire) extends Wire {
    def send(request: WireRequest): WireAnswer = {
      val begun = System.nanoTime()
      try inner.send(request) finally { statements.incrementAndGet(); nanos.addAndGet(System.nanoTime() - begun) }
    }
  }
}

/** The common Archive contract on the joined door of [[ClickHouseSharedDoorAdapter]], by composition: the same store over a
  * wire that counts its statements, and with the two members the shared door leaves to the legacy hooks: the stored form of
  * the configured space (a vector for each piece), and a plant of a leftover format label that the joined door reads. */
private object ClickHouseArchiveCommonLegFixture extends StoreAdapter {
  override val parts: Set[StorePart] = ClickHouseSharedDoorAdapter.parts
  override def lastPhase: Boolean = ClickHouseSharedDoorAdapter.lastPhase
  override def caseBound(own: Duration): Duration = ClickHouseSharedDoorAdapter.caseBound(own)
  def unstarted(config: Config)(run: (ArchiveLifecycle, AccessEpochs) => Unit): Unit = ClickHouseSharedDoorAdapter.unstarted(config)(run)
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = ClickHouseSharedDoorAdapter.activity(seed)(run)
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = ClickHouseSharedDoorAdapter.hints(seed)(run)
  def store(config: Config)(run: ContractStore => Unit): Unit =
    ClickHouseFixture(f => run(new Equipped(new ClickHouseSharedDoorStore(new ManifestArchiveClickHouseFixture(f, config, new ClickHouseArchiveCommonLegWire.Timed(f.db.wire()))))))

  private final class Equipped(door: ContractStore) extends ContractStore {
    export door.{form as _, under as _, storePublication as _, leftover as _, *}
    private val storage = door.epochs.asInstanceOf[ClickHouseStorage]
    def form: SpaceForm = SpaceForm.Piece
    def under(declared: Config): ContractStore = new Equipped(door.under(declared))

    // The native plant of the unchecked chunks, and the real jobless fill that installs it for the joined door, as the
    // MongoDB door's adapter does.
    def storePublication(claim: Claim, chunks: List[IndexedChunk]): Unit = {
      door.storePublication(claim, chunks)
      if (chunks.nonEmpty) {
        val outcome = PiecesFill.run(claim.sessionId, new ClickHousePiecesFill(storage, storage.searchUnits.get, door.catalog, claim.sessionId),
          ponygirls.retrieval.RetrievalUnit.MaxManifestPieces)
        if (outcome != PiecesFill.Outcome.Installed) throw new AssertionError(s"planted publication did not install: $outcome")
      }
    }

    // The label is planted on the generation's own row, which the joined door reads for the published format, and on the scope
    // row that the same hook keeps in step; each plant is read back from the store before the case's body runs, and the
    // restoration after it, which must give back both rows as they were.
    private def stored(generation: UUID): (StoredGeneration, Option[PublishedScope]) = storage.reading { view =>
      import ChronicleKinds.{Pub, Src}
      val found = Users.rest(view, GenRow.kind, view.range(GenRow.kind.page()(None, Users.PageRows))).map(GenRow.value).find(_.id == generation)
        .getOrElse(throw new AssertionError(s"no generation $generation"))
      val owner = view.get(Src.name, SrcRow.kind.key(found.source)).map(SrcRow.value).getOrElse(throw new AssertionError("no source of the generation")).owner
      found -> view.get(Pub.name, PubRow.key(owner, found.source)).map(PubRow.value)
    }
    def leftover(generation: UUID)(body: => Unit): Unit = {
      val (original, scope) = stored(generation)
      assert(original.formatLabel.contains(chronicle.api.PassageFormat.ContextAwareProblems.toString), s"the generation is not current: ${original.formatLabel}")
      door.leftover(generation) {
        val (planted, plantedScope) = stored(generation)
        assert(planted.formatLabel.contains(chronicle.api.PassageFormat.LegacyAnnotations.toString) && planted == original.copy(format = planted.format), s"not planted: $planted")
        assert(plantedScope.forall(!_.current), s"the scope row still says current: $plantedScope")
        body
      }
      assert(stored(generation) == (original, scope), "the restoration did not give back the rows")
    }
  }
}
