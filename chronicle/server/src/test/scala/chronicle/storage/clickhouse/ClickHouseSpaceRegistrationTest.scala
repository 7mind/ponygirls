package chronicle.storage.clickhouse

import chronicle.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.clickhouse.{Engines, RecordingWire, UnitLimits}
import scala.concurrent.duration.*

final class ClickHouseSpaceRegistrationTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout: Duration = 3.minutes
  private val current = IndexProfileCatalog.current(config).preferred
  private val spaced = config.copy(embedding = config.embedding.copy(dimensions = config.embedding.dimensions + 1, revision = "registered-only"))
  private val newSpace = IndexProfileCatalog.current(spaced).preferred

  test("registration provisions the new width and changes only the registry; equivalent JSON replay writes nothing") { ClickHouseFixture { fixture =>
    val old = started(fixture)
    val (writer, wire) = recorded(fixture)
    val session = old.ingest("a", Fixtures.snapshot())
    val claim = old.claim(old.knownProfiles, ClaimScope.Owner("a"), 300).get
    store(old).storePublication(claim, Nil)
    val executable = writer.knownProfiles
    val before = (state(fixture), old.reading(_.head))
    val first = newSpace.copy(descriptor = Json.obj("b" -> Json.fromInt(2), "a" -> Json.fromInt(1)))
    val other = first.copy(descriptor = Json.obj("a" -> Json.fromInt(1), "b" -> Json.fromInt(2)))
    val calls = sent(wire)(writer.registerProfiles(List(first, other)))
    val added = state(fixture)
    val wanted = Set(SpaceRow.kind.name -> SpaceRow.kind.key(first.embedding.id), ProfileRow.kind.name -> ProfileRow.kind.key(first.profile))
    assertEquals(added.keySet -- before._1.keySet, wanted)
    assertEquals(added -- wanted, before._1)
    assertEquals(old.reading(_.head), before._2 + 1L)
    assertEquals(writer.knownProfiles, executable)
    assert(old.session("a", session.sessionId).view.generationId.nonEmpty)
    assertEquals(calls.count(_ == "block"), 1)
    assert(calls.contains(s"create ch_vectors_${first.embedding.dimensions}"))
    assert(!calls.exists(_.startsWith("staged ")))
    val registered = (added, old.reading(_.head))
    val replay = sent(wire)(writer.registerProfiles(List(other)))
    assert(!replay.contains("block") && !replay.exists(_.startsWith("staged ")))
    assertEquals((state(fixture), old.reading(_.head)), registered)
  }}

  test("persisted or pending immutable conflicts commit no earlier registry row") { ClickHouseFixture { fixture =>
    val (storage, wire) = recorded(fixture)
    val fresh = newSpace.copy(profile = "fresh-profile")
    val pending = fresh.copy(descriptor = Json.fromString("different annotation identity"))
    val persisted = current.copy(embedding = newSpace.embedding)
    val body = SpaceRow.row(newSpace).copy(body = current.embedding.json.noSpaces)
    def refused(candidates: List[IndexProfile]): Unit = {
      val before = (state(fixture), storage.reading(_.head))
      val trace = sent(wire)(assertEquals(code(storage.registerProfiles(candidates))._1, "config"))
      assertEquals((state(fixture), storage.reading(_.head)), before)
      assert(!trace.contains("block") && !trace.exists(_.startsWith("staged ")))
    }
    refused(List(fresh, pending))
    refused(List(fresh, persisted))
    storage.writing(_.put(body))
    refused(List(current.copy(profile = "another-pending-profile"), fresh))
  }}

  test("the row, byte and escaped JSON edges admit one whole block and refuse one short") { ClickHouseFixture { fixture =>
    val (base, wire) = recorded(fixture)
    val descriptor = Json.obj("é" -> Json.fromString("gu\"illemet\\\u0001🦄" * 120))
    val samples = List(newSpace.copy(profile = "probe-a", descriptor = descriptor), newSpace.copy(profile = "probe-b", descriptor = descriptor))
    def lines(wire: RecordingWire): Vector[Json] = new String(wire.commits.last.body, UTF_8).linesIterator.map(Wire.parse).toVector
    def lineBytes(row: Json): Int = row.noSpaces.getBytes(UTF_8).length - row.hcursor.get[Long]("seq").toOption.get.toString.length
    def capacity(profiles: List[IndexProfile], rowJson: Int): UnitLimits = {
      val rows = SpaceRow.row(profiles.head) :: profiles.map(ProfileRow.row)
      Engines.Units.copy(rows = rows.size + 1, bytes = Measure.HeaderBytes + rows.map(Measure.of).sum, rowJson = rowJson)
    }
    base.registerProfiles(samples)
    val measured = lines(wire).map(lineBytes).max
    assert(measured > 1024)
    // Same encoding widths as the measured block, but distinct keys (including the space).
    val next = IndexProfileCatalog.current(spaced.copy(embedding = spaced.embedding.copy(revision = "registered-next"))).preferred
    val proposal = List(next.copy(profile = "final-a", descriptor = descriptor), next.copy(profile = "final-b", descriptor = descriptor))
    val fit = capacity(proposal, measured)
    val shortened = List(fit.copy(rows = fit.rows - 1), fit.copy(bytes = fit.bytes - 1L), fit.copy(rowJson = fit.rowJson - 1))
    def execute(limits: UnitLimits, success: Boolean): Unit = {
      val captured = new java.util.concurrent.atomic.AtomicReference[RecordingWire]()
      val engine = fixture.over(inner => { val wire = new RecordingWire(inner); captured.set(wire); wire }, limits)
      val storage = fixture.storage(engine, config)
      // Acknowledge one guarded write before testing a trace, so the first state check is not part of it.
      val marker = current.copy(profile = s"warm-${limits.rows}-${limits.bytes}-${limits.rowJson}")
      storage.writing(_.put(ProfileRow.row(marker)))
      val previous = (state(fixture), storage.reading(_.head), captured.get.commits.size)
      val trace = sent(captured.get) {
        if (success) storage.registerProfiles(proposal)
        else assertEquals(StorageFailure.classOf(intercept[RuntimeException](storage.registerProfiles(proposal))), Some(StorageFailureClass.UnitTooLarge))
      }
      assert(!trace.exists(_.startsWith("staged ")))
      if (success) {
        assertEquals(storage.reading(_.head), previous._2 + 1)
        assertEquals(captured.get.commits.size, previous._3 + 1)
        assertEquals(state(fixture).keySet -- previous._1.keySet, Set(SpaceRow.kind.name -> SpaceRow.kind.key(next.embedding.id)) ++
          proposal.map(profile => ProfileRow.kind.name -> ProfileRow.kind.key(profile.profile)))
      } else {
        assertEquals((state(fixture), storage.reading(_.head), captured.get.commits.size), previous)
      }
    }
    shortened.foreach(execute(_, false))
    execute(fit, true)
    println(s"chronicle-clickhouse registration: ${fit.rows} row versions, ${fit.bytes} measured bytes, ${fit.rowJson} escaped JSON bytes")
  }}
}
