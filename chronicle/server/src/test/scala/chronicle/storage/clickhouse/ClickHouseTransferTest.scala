package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{ArchiveDeclaration, ConfiguredToken, DeclaredUser, IndexProfileCatalog, PostgresLifecycle}
import chronicle.api.{MutationReceipt, Result}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as LogicalKind, *}
import chronicle.storage.transfer.Fixtures as SourceFixture
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.clickhouse.{ClickHouseEngine, Columns, Engines, Row, RuntimeInventory as Physical, UnitLimits, Wire, WireAnswer, WireLost, WireRequest}
import scala.concurrent.duration.*

private[clickhouse] trait ClickHouseTransferFixtureData extends munit.Assertions {
  protected val config = ClickHouseFixture.config
  protected val profile = IndexProfileCatalog.current(config)
  protected val deployment = new ArchiveDeclaration {
    def profiles: IndexProfileCatalog = profile
    def users: List[DeclaredUser] = List("owner", "reserved", "zz134").map(id =>
      DeclaredUser(id, id, id == "owner", id == "owner", SourceFixture.testCredential))
    def accountsEnabled: Boolean = true
    def tokens: List[ConfiguredToken] = Nil
  }
  protected val binding = ClickHouseTransferAuthority.deployment(deployment)
  protected val digest = SourceFixture.hash
  protected val batches = Bounds(32, Bounds.Production.bytes)
  protected val archive = UUID.randomUUID()
  protected val quiet = logstage.IzLogger(izumi.logstage.api.Log.Level.Info, Nil)
  protected def run[A](body: IO[A]): A = body.unsafeRunSync()
  protected def refused(code: Refusal, kind: Option[LogicalKind] = None)(body: => Any): TransferFailure = {
    val result = intercept[TransferFailure](body)
    assertEquals(result.code, code)
    kind.foreach(wanted => assertEquals(result.kind, Some(wanted)))
    result
  }
  protected final class Target(fixture: ClickHouseFixture, val engine: ClickHouseEngine, units: UnitLimits,
    bounds: Bounds = batches, placement: Placement = Placement.Store, families: Vector[ClickHouseTransferKindSeam] = Vector.empty, physicalClient: Option[ponygirls.clickhouse.ClickHouseClient] = None) {
    protected val engineConfig = Engines.config(fixture.db, units)
    val physical = new Physical(physicalClient.getOrElse(fixture.db.direct), fixture.db.name, units)
    val importer = new ClickHouseTransfer(engine, physical, engineConfig, deployment, placement, digest, digest, digest,bounds,families)
    val id = TargetId(physical.identity(), fixture.db.name, Backend.ClickHouse)
  }
  protected def target(fixture: ClickHouseFixture, units: UnitLimits = Engines.Units): Target = new Target(fixture, fixture.engine(units), units)
  protected val group = UUID.randomUUID()
  protected val invite = UUID.randomUUID()
  protected val expires = SourceFixture.now.plusSeconds(73L)
  protected val request = UUID.randomUUID()
  protected val response = Result.Mutation(MutationReceipt(request, "CreateGroup", Some(group)))
  protected val token = UUID.randomUUID()
  protected val authority: Vector[Record] = deployment.users.toVector.map(u => Record.User(u.id, u.login, u.enabled, u.credential)) ++ Vector(
    Record.Group(group, "owner", "friends"), Record.Member(group, "owner"), Record.Member(group, "reserved"),
    Record.Invite(invite, group, "zz134", expires, accepted = true),
    Record.Mutation("owner", request, digest.hex, Value.SemanticJson(chronicle.Wire.encode(Result.codecJson, response)), Some(token)), Record.Epochs(53L, 28L))

  /** Memory rows are the source, not a filtered executable leg of the frozen contract. Non-final empty opaque
    * pages and changed target page boundaries are exercised independently of ClickHouse's cursor encoding. */
  protected final class FrozenMemory(target: TargetId, records: Vector[Record], limits: Bounds = batches, placement: Placement = Placement.Store, opaquePrefix: String = "", declarationHash: Digest = binding.identity) extends ExportView {
    val freeze = FreezeId(UUID.randomUUID())
    val frozen = Frozen(FreezeRequest(freeze, target, placement), Header(PostgresLifecycle.searchFillSchema._2,
      archive, freeze.value, SourceFixture.now, placement, declarationHash, digest, digest, digest))
    val witness = ExportWitness.Source(frozen)
    val issuer = UUID.randomUUID()
    def requireUnchanged: IO[Unit] = IO.unit
    def validateClosure: IO[Unit] = IO {
      val keys = records.map(key).toSet
      records.foreach { r => Manifest.links(r).foreach {
        case Link.Exact(required) if keys(required) => ()
        case _ => throw TransferFailure(Refusal.MissingLink, Some(r.kind))
      }}
    }
    def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = IO.raiseError(TransferFailure(Refusal.InvalidBytes))
    def page(kind: LogicalKind, after: Option[Cursor]): IO[Page] = IO {
      val available = records.filter(_.kind == kind)
      def cursor(position: CursorPosition): Cursor = Cursor(kind, witness.snapshot, position)
      if (kind.accountKind.nonEmpty) {
        val from = after.map(_.position match {
          case CursorPosition.Account(id, bytes) if id == issuer => new String(bytes.toArray, UTF_8).stripPrefix(opaquePrefix).toInt
          case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
        })
        def at(index: Int): Cursor = cursor(CursorPosition.Account(issuer, utf8(opaquePrefix + index.toString)))
        from match {
          case None if available.nonEmpty => Page(Vector.empty, Some(at(0)))
          case _ =>
            val start = from.getOrElse(0)
            val page = available.slice(start, start + limits.records)
            Page(page, Option.when(start + page.size < available.size)(at(start + page.size)))
        }
      } else {
        val last = after.map(_.position.asInstanceOf[CursorPosition.Keyset].last)
        val found = available.sortBy(key)(using keyOrder).filter(r => last.forall(k => keyOrder.lt(k, key(r))))
        val selected = found.take(limits.records)
        Page(selected, Option.when(selected.size < found.size)(cursor(CursorPosition.Keyset(key(selected.last)))))
      }
    }
    lazy val manifest: SealedManifest = run(ExportView.scan(this, limits))
    def reservation: Reservation = Reservation(frozen, manifest.root)
    def incoming(at: Progress): ImportUnit = at.phase match {
      case Phase.Copy(kind, after) => ImportUnit.prepare(reservation, at, run(page(kind, after)), limits)
      case _ => fail("not copying")
    }
    def admit(importer: StoreImport): Admission = run(importer.preflight(reservation, manifest, this))
    def cancel: Cancelling = Cancelling(frozen, UUID.randomUUID())
  }
  protected def copyTo(importer: StoreImport, source: FrozenMemory, stop: Progress => Boolean): Progress = {
    var at = run(importer.journal(source.reservation))
    while (!stop(at)) at = run(importer.commit(source.incoming(at))).next
    at
  }
  protected def fill(importer: StoreImport, source: FrozenMemory, start: Progress): Progress = {
    var at = start
    while (at.phase != Phase.Ready) at = run(importer.fill(source.reservation, at, batches)).next
    at
  }
  protected def ready(importer: StoreImport, source: FrozenMemory): ReadbackWitness = {
    fill(importer, source, copyTo(importer, source, !_.phase.isInstanceOf[Phase.Copy]))
    run(importer.exporting(batches)(ReadbackWitness.scan(source.manifest, _, batches)))
  }
  protected def verify(importer: StoreImport, source: FrozenMemory): Verified = run(importer.verifyAt(source.reservation, ready(importer, source)))
  protected def retire(v: Verified): Retirement = Retirement(v.reservation, v, UUID.randomUUID())
  protected def head(fixture: ClickHouseFixture): Long = fixture.db.rows("SELECT max(seq) AS head FROM control").head.whole("head")

}

abstract class ClickHouseTransferFixture extends munit.FunSuite with ClickHouseTransferFixtureData {
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
}

final class ClickHouseTransferTest extends ClickHouseTransferFixture {
  test("a pristine target and all six opaque account kinds survive reopen through Complete; ordinary mutations resume without changing its receipt") { ClickHouseFixture { fixture =>
    val first = target(fixture)
    val source = new FrozenMemory(first.id, authority ++ run(SourceFixture.accounts).map(Record.Account.apply))
    val admission = source.admit(first.importer)
    assertEquals(target(fixture).id, first.id)
    val r = source.reservation
    assertEquals(run(first.importer.reserve(admission)), TargetStanding.Reserved(r, Progress.Initial))
    refused(Refusal.NotReady)(fixture.storage().writing(_.put(Row("outside", "key", "", Columns.empty))))
    val imported = verify(target(fixture).importer, source)
    assertNotEquals(imported.readHead, imported.verifiedHead)
    val reopen = target(fixture).importer
    assertEquals(run(reopen.standing(Some(r.id))), TargetStanding.Verified(imported))
    val current = run(reopen.exporting(batches)(view => view.requireUnchanged.as(view.witness)))
    assertEquals(current, ExportWitness.Target(r, imported.verifiedHead))
    val retired = retire(imported)
    refused(Refusal.WrongRetirement)(run(reopen.complete(imported, retired.copy(reservation = r.copy(root = digest)), None)))
    val complete = run(reopen.complete(imported, retired, None))
    val ordinary = fixture.storage()
    assertEquals(ordinary.security(), 53L)
    assertEquals(ordinary.indexing(), 28L)
    assertEquals(ordinary.reading(view => Users.get(view, "owner").map(_.admin)), Some(true))
    assertEquals(ordinary.reading(view => Sharing.invitation(view, invite).map(inv => inv.expires -> inv.accepted)), Some(expires -> true))
    assertEquals(ordinary.reading(view => MutationRow.get(view, "owner", request)), Some(StoredMutation(digest.hex, response, Some(token))))
    ordinary.writing(_.put(EpochRow.row(ChronicleKinds.SecurityKey, 71L)))
    assertEquals(run(target(fixture).importer.complete(imported, retired, None)), complete)
    assertEquals(ordinary.security(), 71L)
  }}

  test("an undeclared user is admitted, never as an administrator; nonempty deferred kinds refuse before reserve, and deferred copy does not advance") { ClickHouseFixture { fixture =>
    val t = target(fixture)
    val undeclared = Record.User("undeclared", "undeclared", false, SourceFixture.testCredential)
    new FrozenMemory(t.id, authority :+ undeclared).admit(t.importer)
    val stored = ClickHouseTransferAuthority.item(undeclared, binding.directory, Engines.Units, Engines.config(fixture.db, Engines.Units).maxAnswerBytes).rows
    assertEquals(stored.find(_.kind == UserRow.kind.name).map(UserRow.value).map(u => (u.enabled, u.admin)), Some((false, false)))
    val extra = Record.Space("other", 3, Value.SemanticJson(io.circe.Json.obj()))
    val deferred = new FrozenMemory(t.id, authority :+ extra)
    refused(Refusal.InvalidRecord, Some(LogicalKind.Space))(deferred.admit(t.importer))
    val source = new FrozenMemory(t.id, authority)
    run(t.importer.reserve(source.admit(t.importer)))
    val at = copyTo(t.importer, source, _.phase == Phase.Copy(LogicalKind.Space, None))
    val unsupported = ImportUnit.prepare(source.reservation, at, Page(Vector(extra), None), batches)
    refused(Refusal.InvalidRecord, Some(LogicalKind.Space))(run(t.importer.commit(unsupported)))
    assertEquals(run(t.importer.journal(source.reservation)), at)
    assertEquals(run(t.importer.committed(source.reservation, at.sequence)), None)
  }}

  test("an aborted first start leaves only ordinary DDL and an incarnation registration, and can be reserved") { ClickHouseFixture { fixture =>
    val ordinary = fixture.storage()
    val aborted = new ArchiveDeclaration {
      def profiles: IndexProfileCatalog = profile
      def users: List[DeclaredUser] = throw chronicle.DomainError("config", "deliberate refusal before first commit")
      def tokens: List[ConfiguredToken] = Nil
      def accountsEnabled: Boolean = deployment.accountsEnabled
    }
    assertEquals(intercept[chronicle.DomainError](ordinary.start(aborted, _ => ())).code, "config")
    val staged = ChronicleTables.all(List(profile.preferred.embedding.dimensions)).map(_.name).toSet
    val names = fixture.db.rows("SELECT name FROM system.tables WHERE database = currentDatabase()").map(_.text("name")).toSet
    assertEquals(names, staged ++ Set("control", "incarnation"))
    assertEquals(fixture.db.rows("SELECT count() AS records FROM control").head.whole("records"), 0L)
    val registered = fixture.db.rows("SELECT session, ok FROM incarnation")
    assertEquals(registered.size, 1)
    assertEquals(registered.head.whole("ok"), 1L)
    assertEquals(UUID.fromString(registered.head.text("session")).toString, registered.head.text("session"))
    assert(staged.forall(name => fixture.db.rows(s"SELECT 1 AS row FROM $name LIMIT 1").isEmpty))
    val t = target(fixture)
    val source = new FrozenMemory(t.id, authority)
    run(t.importer.reserve(source.admit(t.importer)))
    refused(Refusal.NotReady)(ordinary.writing(_.put(Row("outside", "key", "", Columns.empty))))
  }}

  test("negative reservation on Empty beats a delayed reserve and survives reopen") { ClickHouseFixture { fixture =>
    val t = target(fixture)
    val source = new FrozenMemory(t.id, authority)
    val delayed = source.admit(t.importer)
    val c = source.cancel
    val disabled = run(t.importer.disable(c))
    val reopened = target(fixture).importer
    assertEquals(run(reopened.standing(Some(source.freeze))), TargetStanding.Disabled(disabled))
    assertEquals(run(reopened.disable(c)), disabled)
    refused(Refusal.Disabled)(run(reopened.reserve(delayed)))
  }}

  test("empty foreign table before commitment occupies the whole target, not a Chronicle key scope") { ClickHouseFixture { fixture =>
    val t = target(fixture)
    val source = new FrozenMemory(t.id, authority)
    val delayed = source.admit(t.importer)
    fixture.db.command("CREATE TABLE foreign_empty (value String) ENGINE = MergeTree ORDER BY value")
    refused(Refusal.TargetOccupied)(run(t.importer.reserve(delayed)))
    assertEquals(run(t.importer.standing()), TargetStanding.Occupied)
  }}

  private def injecting(fixture: ClickHouseFixture)(matches: WireRequest => Boolean)(inject: (Wire, WireRequest) => WireAnswer): Target = {
    val armed = new AtomicBoolean(true)
    val engine = fixture.over(inner => new Wire {
      def send(request: WireRequest): WireAnswer =
        if (matches(request) && armed.compareAndSet(true, false)) inject(inner, request) else inner.send(request)
    })
    new Target(fixture, engine, Engines.Units)
  }
  private def inserts(request: WireRequest, table: String): Boolean = ClickHouseFixture.text(request).startsWith(s"INSERT INTO $table ")
  private def writes(request: WireRequest, kind: String): Boolean = inserts(request, "control") &&
    new String(request.body, UTF_8).contains(s"\"kind\":\"$kind\"")

  test("a foreign table appearing after the reservation block is refused, remains cancellable, and cannot be bypassed by reopening in Reserved") { ClickHouseFixture { fixture =>
    val t = injecting(fixture)(request => writes(request, ClickHouseTransferRows.State)) { (wire, request) =>
      val ack = wire.send(request)
      fixture.db.command("CREATE TABLE raced_empty (value String) ENGINE = MergeTree ORDER BY value")
      ack
    }
    val source = new FrozenMemory(t.id, authority)
    refused(Refusal.TargetOccupied)(run(t.importer.reserve(source.admit(t.importer))))
    val reopened = target(fixture).importer
    assertEquals(run(reopened.standing(Some(source.freeze))), TargetStanding.Reserved(source.reservation, Progress.Initial))
    refused(Refusal.TargetOccupied)(run(reopened.commit(source.incoming(Progress.Initial))))
    assertEquals(run(reopened.committed(source.reservation, Progress.Initial.sequence)), None)
    assertEquals(run(reopened.disable(source.cancel)).id, source.freeze)
  }}

  test("an unnamed stage that appears between the pre-reservation inventory and its block is refused by the second inventory") { ClickHouseFixture { fixture =>
    val table = ChronicleTables.Values.name
    val t = injecting(fixture)(request => writes(request, ClickHouseTransferRows.State)) { (wire, request) =>
      fixture.db.command(s"INSERT INTO $table (namespace, source, stage, ordinal, value) VALUES ('foreign', 'source', 'unnamed', 0, 'not admitted')")
      wire.send(request)
    }
    val source = new FrozenMemory(t.id, authority)
    refused(Refusal.TargetOccupied)(run(t.importer.reserve(source.admit(t.importer))))
    assertEquals(run(t.importer.standing(Some(source.freeze))), TargetStanding.Reserved(source.reservation, Progress.Initial))
  }}

  test("a pending physical delete of an admitted stage prevents Verified even before it rewrites a row") { ClickHouseFixture { fixture =>
    val t = target(fixture)
    val source = new FrozenMemory(t.id, authority)
    run(t.importer.reserve(source.admit(t.importer)))
    val proof = ready(t.importer, source)
    val table = ClickHouseTransferRows.AuthorityTable.name
    fixture.db.command(s"SYSTEM STOP MERGES $table")
    try {
      fixture.db.command(s"ALTER TABLE $table DELETE WHERE record = 'no replacement' SETTINGS mutations_sync = 0")
      val pending = fixture.db.rows(s"SELECT mutation_id FROM system.mutations WHERE database = currentDatabase() AND table = '$table' AND NOT is_done")
      assert(pending.nonEmpty)
      refused(Refusal.TargetOccupied)(run(t.importer.verifyAt(source.reservation, proof)))
    } finally fixture.db.command(s"SYSTEM START MERGES $table")
  }}

  test("first start in flight can create only allowed schema after reserve and cannot publish or prove a serving layout") { ClickHouseFixture { fixture =>
    val t = target(fixture)
    val source = new FrozenMemory(t.id, authority)
    val admission = source.admit(t.importer)
    val started = injecting(fixture)(request => ClickHouseFixture.named(request) == s"create ${ChronicleTables.Messages.name}") { (wire, request) =>
      assertEquals(run(t.importer.reserve(admission)), TargetStanding.Reserved(source.reservation, Progress.Initial))
      wire.send(request)
    }
    val ordinary = fixture.storage(started.engine)
    refused(Refusal.NotReady)(ordinary.start(deployment, _ => ()))
    refused(Refusal.NotReady)(ordinary.writing(_.put(Row("outside", "key", "", Columns.empty))))
    refused(Refusal.NotReady)(ordinary.within(Deadline.now + 10.seconds, "deadline-path")(_.put(Row("outside", "deadline", "", Columns.empty))))
    refused(Refusal.NotReady)(ordinary.staging(_.open(ChronicleTables.Values, "ordinary", "source")))
    refused(Refusal.NotReady)(run(ordinary.maintenance.deletePurged))
    assertEquals(run(t.importer.journal(source.reservation)), Progress.Initial)
    assert(run(t.engine.read(_.get(ChronicleKinds.Layout.name, ChronicleKinds.LayoutKey))).isEmpty)
  }}

  test("an ordinary first-layout block winning leaves an occupied target instead of a reservation") { ClickHouseFixture { fixture =>
    val ordinary = fixture.storage()
    val t = injecting(fixture)(request => writes(request, ClickHouseTransferRows.State)) { (wire, request) =>
      ordinary.start(deployment, _ => ())
      wire.send(request)
    }
    val source = new FrozenMemory(t.id, authority)
    refused(Refusal.TargetChanged)(run(t.importer.reserve(source.admit(t.importer))))
    assertEquals(run(t.importer.standing(Some(source.freeze))), TargetStanding.Occupied)
    assertEquals(ordinary.security(), 0L)
  }}

  test("unacknowledged staging leaves no cursor or receipt; reissue has a new id and verifies despite the abandoned attempt") { ClickHouseFixture { fixture =>
    val table = ClickHouseTransferRows.AuthorityTable.name
    val t = injecting(fixture)(request => inserts(request, table)) { (wire, request) =>
      wire.send(request); throw WireLost(WireLost.Reason.Connection)
    }
    val source = new FrozenMemory(t.id, authority)
    val r = source.reservation
    run(t.importer.reserve(source.admit(t.importer)))
    val s = Progress.Initial
    val first = source.incoming(s)
    refused(Refusal.Interrupted)(run(t.importer.commit(first)))
    val abandoned = fixture.db.rows(s"SELECT DISTINCT stage FROM $table").map(_.text("stage")).ensuring(_.size == 1).head
    val beforeInsert = injecting(fixture)(request => inserts(request, table)) { (_, _) => throw WireLost(WireLost.Reason.Connection) }
    refused(Refusal.Interrupted)(run(beforeInsert.importer.commit(first)))
    assertEquals(fixture.db.rows(s"SELECT DISTINCT stage FROM $table").map(_.text("stage")), Vector(abandoned))
    val reopen = target(fixture).importer
    assertEquals(run(reopen.journal(r)), s)
    assertEquals(run(reopen.committed(r, s.sequence)), None)
    val accepted = run(reopen.commit(first))
    val latest = target(fixture).importer
    assertEquals(run(latest.commit(first)), accepted)
    val names = accepted.evidence.asInstanceOf[CommitEvidence.ClickHouse].stages
    assertEquals(names.size, 1)
    val named = new String(names.head.stage.toArray, UTF_8)
    assertNotEquals(abandoned, named)
    val verified = verify(latest, source)
    assertEquals(run(latest.standing(Some(r.id))), TargetStanding.Verified(verified))
  }}

  test("unrecognized stage coordinates in the same table and namespace block Verified at the unchanged native head") { ClickHouseFixture { fixture =>
    val t = target(fixture)
    val source = new FrozenMemory(t.id, authority)
    run(t.importer.reserve(source.admit(t.importer)))
    val readback = ready(t.importer, source)
    val table = ClickHouseTransferRows.AuthorityTable.name
    fixture.db.command(s"INSERT INTO $table (namespace, source, stage, ordinal, record) VALUES ('${source.freeze.value}', 'foreign', 'unknown', 0, '')")
    refused(Refusal.TargetOccupied)(run(t.importer.verifyAt(source.reservation, readback)))
    assertEquals(run(t.importer.standing(Some(source.freeze))), TargetStanding.Reserved(source.reservation, run(t.importer.journal(source.reservation))))
  }}

  test("a failed copy does not advance; a lost control reply reopens with the exact native journal receipt") { ClickHouseFixture { fixture =>
    val t = injecting(fixture)(request => writes(request, ClickHouseTransferRows.Journal)) { (wire, request) =>
      wire.send(request); throw new java.io.IOException("synthetic loss after the commit block")
    }
    val source = new FrozenMemory(t.id, authority)
    val r = source.reservation
    run(t.importer.reserve(source.admit(t.importer)))
    val start = Progress.Initial
    val unit = source.incoming(start)
    val gap = unit.copy(expected = start.copy(sequence = start.sequence.next))
    refused(Refusal.JournalGap)(run(t.importer.commit(ImportUnit.prepare(r, gap.expected, gap.page, batches))))
    assertEquals(run(t.importer.journal(r)), start)
    refused(Refusal.Interrupted)(run(t.importer.commit(unit)))
    val reopen = target(fixture).importer
    val committed = run(reopen.committed(r, start.sequence)).get
    assertEquals(run(reopen.commit(unit)), committed)
    val actual = t.physical.event(ClickHouseTransferRows.Journal, ClickHouseTransferRows.slot(start.sequence), head(fixture))
    val native = committed.evidence.asInstanceOf[CommitEvidence.ClickHouse].head
    assertEquals((native.generation, new String(native.token.toArray, UTF_8)), (actual.sequence, actual.id))
    val changed = unit.page.copy(records = unit.page.records.map(r => { val u = r.asInstanceOf[Record.User]; u.copy(enabled = !u.enabled) }))
    refused(Refusal.JournalDivergence)(run(reopen.commit(ImportUnit.prepare(r, start, changed, batches))))
  }}

  test("a duplicated last staged row refuses bounded validation before any authority product row is promoted") { ClickHouseFixture { fixture =>
    val t = target(fixture)
    val source = new FrozenMemory(t.id, authority)
    val r = source.reservation
    run(t.importer.reserve(source.admit(t.importer)))
    var at = copyTo(t.importer, source, !_.phase.isInstanceOf[Phase.Copy])
    val table = ClickHouseTransferRows.AuthorityTable.name
    fixture.db.command(s"INSERT INTO $table SELECT * FROM $table ORDER BY source DESC, ordinal DESC LIMIT 1 SETTINGS insert_deduplicate = 0")
    var saw = false
    var validated = 0
    val one = Bounds(1, batches.bytes)
    while (!saw && at.phase.isInstanceOf[Phase.Link]) {
      run(t.importer.fill(r, at, one).attempt) match {
        case Right(entry) => at = entry.next; validated += 1
        case Left(e: TransferFailure) => assertEquals(e.code, Refusal.InvalidBytes); saw = true
        case Left(other) => throw other
      }
    }
    assert(saw && validated > 1)
    assertEquals(run(t.importer.journal(r)), at)
    assertEquals(run(t.importer.committed(r, at.sequence)), None)
    assert(run(t.engine.read(Users.all)).isEmpty)
  }}

  test("a colliding opaque native key refuses the whole page, even though its two logical fingerprints differ") { ClickHouseFixture { fixture =>
    val t = target(fixture)
    val accounts = run(SourceFixture.goldenDirectoryAndPreference).filter(_.kind == ponygirls.auth.AccountRecord.Fingerprints)
    val additional = run(SourceFixture.differentOwnerFingerprint)
    val source = new FrozenMemory(t.id, authority ++ (accounts :+ additional).map(Record.Account.apply))
    val r = source.reservation
    run(t.importer.reserve(source.admit(t.importer)))
    val empty = copyTo(t.importer, source, _.phase == Phase.Copy(LogicalKind.Fingerprint, None))
    val at = run(t.importer.commit(source.incoming(empty))).next
    refused(Refusal.Duplicate, Some(LogicalKind.Fingerprint))(run(t.importer.commit(source.incoming(at))))
    assertEquals(run(t.importer.journal(r)), at)
    assertEquals(run(t.importer.committed(r, at.sequence)), None)
    assertEquals(run(t.engine.read(v => ClickHouseTransferAuthority.exported(v, None, 10).records)), Vector.empty)
  }}

  test("a competing native commit invalidates readback and its CAS; a reopened Verified can instead be disabled before retirement") { ClickHouseFixture { fixture =>
    val t = target(fixture)
    val source = new FrozenMemory(t.id, authority)
    val r = source.reservation
    run(t.importer.reserve(source.admit(t.importer)))
    val observed = ready(t.importer, source)
    val verified = run(t.importer.verifyAt(r, observed))
    val reopened = target(fixture).importer
    assertEquals(run(reopened.standing(Some(r.id))), TargetStanding.Verified(verified))
    run(t.engine.write(_.put(Row("other", "event", "", Columns.empty))))
    refused(Refusal.TargetChanged)(run(reopened.complete(verified, retire(verified), None)))
    val cancelling = source.cancel
    val disabled = run(reopened.disable(cancelling))
    assertEquals(run(target(fixture).importer.standing(Some(r.id))), TargetStanding.Disabled(disabled))
    refused(Refusal.Disabled)(run(reopened.verifyAt(r, observed)))
  }}

  test("a changed administrator declaration on reopen refuses before staging or progress") { ClickHouseFixture { fixture =>
    val t = target(fixture)
    val source = new FrozenMemory(t.id, authority)
    run(t.importer.reserve(source.admit(t.importer)))
    val changed = new ArchiveDeclaration {
      def users: List[DeclaredUser] = deployment.users.map(u => if (u.id == "reserved") u.copy(admin = true) else u)
      def profiles: IndexProfileCatalog = deployment.profiles
      def tokens: List[ConfiguredToken] = deployment.tokens
      def accountsEnabled: Boolean = deployment.accountsEnabled
    }
    val reopen = new ClickHouseTransfer(fixture.engine(), t.physical, Engines.config(fixture.db, Engines.Units), changed,
      Placement.Store, digest, digest, digest,batches)
    val before = head(fixture)
    refused(Refusal.Deployment)(run(reopen.commit(source.incoming(Progress.Initial))))
    assertEquals(head(fixture), before)
    assertEquals(run(t.importer.journal(source.reservation)), Progress.Initial)
    assert(fixture.db.rows(s"SELECT ordinal FROM ${ClickHouseTransferRows.AuthorityTable.name} LIMIT 1").isEmpty)
  }}

  test("a layout discarded on interruption proves nothing even when the ordinary unit returns successfully") { ClickHouseFixture { fixture =>
    val t = target(fixture)
    run(t.engine.createTables(Nil))
    val ordinary = fixture.storage(t.engine)
    ordinary.writing { view =>
      try view.attempt {
        view.put(LayoutRow.row(ChronicleKinds.LayoutVersion))
        throw new InterruptedException("discard this scope")
      } catch { case _: InterruptedException => () }
    }
    assertEquals(head(fixture), 0L)
    val other = target(fixture)
    val source = new FrozenMemory(other.id, authority)
    run(other.importer.reserve(source.admit(other.importer)))
    refused(Refusal.NotReady)(ordinary.writing(_.put(Row("outside", "key", "", Columns.empty))))
  }}

  test("a pristine write view cannot stage even when another handle then reserves and the callback has no control writes") { ClickHouseFixture { fixture =>
    val t = target(fixture)
    run(t.engine.createTables(ChronicleTables.all(List(profile.preferred.embedding.dimensions))))
    val source = new FrozenMemory(t.id, authority)
    val admission = source.admit(t.importer)
    val table = ChronicleTables.Values
    refused(Refusal.NotReady) {
      fixture.storage().writing { view =>
        run(t.importer.reserve(admission))
        view.staging.open(table, "ordinary", "unprepared").insert(Vector(ponygirls.clickhouse.StagedRow(0L,
          List(ponygirls.clickhouse.StagedValue.Text("must never land")))))
      }
    }
    assert(fixture.db.rows(s"SELECT ordinal FROM ${table.name} LIMIT 1").isEmpty)
    assertEquals(run(t.importer.journal(source.reservation)), Progress.Initial)
  }}

  private def rejectsChangedCopy(kind: LogicalKind, alter: Page => Page): Unit = ClickHouseFixture { fixture =>
    val t = target(fixture)
    val source = new FrozenMemory(t.id, authority)
    val r = source.reservation
    run(t.importer.reserve(source.admit(t.importer)))
    var at = Progress.Initial
    while (at.phase.isInstanceOf[Phase.Copy]) {
      val next = source.incoming(at)
      val supplied = at.phase match {
        case Phase.Copy(k, _) if k == kind => ImportUnit.prepare(r, at, alter(next.page), batches)
        case _ => next
      }
      at = run(t.importer.commit(supplied)).next
    }
    val reopen = target(fixture).importer
    refused(Refusal.ManifestMismatch)(fill(reopen, source, at))
    assert(run(t.engine.read(Users.all)).isEmpty)
    assert(run(t.engine.read(ClickHouseTransferAuthority.epochs)).isEmpty)
  }

  test("one-record validation reads one slice per journal entry and resumes after its commit reply is lost") { ClickHouseFixture { fixture =>
    final case class PayloadRead(limit: Long, positions: Vector[(String, Long)])
    val counts = new java.util.concurrent.ConcurrentLinkedQueue[Long]
    val payloads = new java.util.concurrent.ConcurrentLinkedQueue[PayloadRead]
    val lose = new AtomicBoolean(false)
    val table = ClickHouseTransferRows.AuthorityTable.name
    def number(row: io.circe.Json, field: String): Long = {
      val value = row.hcursor.downField(field).focus.getOrElse(fail(s"missing $field"))
      value.asNumber.flatMap(_.toLong).orElse(value.asString.flatMap(_.toLongOption)).getOrElse(fail(s"invalid $field"))
    }
    def observing(): Target = new Target(fixture, fixture.over(inner => new Wire {
      def send(request: WireRequest): WireAnswer = {
        val answer = inner.send(request)
        val text = ClickHouseFixture.text(request)
        def rows = new String(answer.body, UTF_8).linesIterator.filter(_.nonEmpty)
          .map(line => io.circe.parser.parse(line).fold(throw _, identity)).toVector
        if (text.startsWith(s"SELECT ordinal, record FROM $table")) {
          val params = request.query.toMap
          payloads.add(PayloadRead(params("param_limit").toLong, rows.map(row => params("param_stage") -> number(row, "ordinal"))))
        } else if (text.contains(s"SELECT count() AS records FROM $table")) counts.add(number(rows.head, "records"))
        if (writes(request, ClickHouseTransferRows.Journal) && lose.compareAndSet(true, false))
          throw new java.io.IOException("synthetic loss after the validation commit")
        answer
      }
    }), Engines.Units)
    val original = observing()
    val source = new FrozenMemory(original.id, authority)
    val r = source.reservation
    run(original.importer.reserve(source.admit(original.importer)))
    val start = copyTo(original.importer, source, !_.phase.isInstanceOf[Phase.Copy])
    val bound = Bounds(1, batches.bytes)
    import scala.jdk.CollectionConverters.*
    def measured[A](work: => A): (A, Vector[PayloadRead], Vector[Long]) = {
      val before = (payloads.size(), counts.size())
      val result = work
      (result, payloads.iterator().asScala.drop(before._1).toVector, counts.iterator().asScala.drop(before._2).toVector)
    }
    def one(reads: Vector[PayloadRead], checked: Vector[Long]): Unit = {
      assertEquals(checked, Vector(1L))
      assertEquals(reads.map(_.limit), Vector(1L))
      assertEquals(reads.flatMap(_.positions).size, 1)
    }
    val (first, firstReads, firstCounts) = measured(run(original.importer.fill(r, start, bound)))
    one(firstReads, firstCounts)
    lose.set(true)
    val (_, lostReads, lostCounts) = measured(refused(Refusal.Interrupted)(run(original.importer.fill(r, first.next, bound))))
    one(lostReads, lostCounts)
    val resumed = observing()
    val reopened = resumed.importer
    val recovered = run(reopened.committed(r, first.next.sequence)).get
    assertEquals(run(reopened.journal(r)), recovered.next)
    val (replayed, replayReads, replayCounts) = measured(run(reopened.fill(r, first.next, bound)))
    assertEquals(replayed, recovered)
    assertEquals(replayReads, Vector.empty)
    assertEquals(replayCounts, Vector.empty)
    def validating(p: Progress): Boolean = p.phase match {
      case Phase.Link(position) => position.forall(ClickHouseTransfer.Continue.unpack(_).validating)
      case _ => false
    }
    var seen = (firstReads ++ lostReads).flatMap(_.positions)
    var at = recovered.next
    while (validating(at)) {
      val (entry, reads, checked) = measured(run(reopened.fill(r, at, bound)))
      at = entry.next
      if (validating(at)) { one(reads, checked); seen ++= reads.flatMap(_.positions) }
      else { assertEquals(reads, Vector.empty); assertEquals(checked, Vector.empty) }
    }
    assertEquals(seen.size, authority.size)
    assertEquals(seen.distinct.size, authority.size, "reopening and the final seal must not reread validated positions")
    assert(run(resumed.engine.read(Users.all)).isEmpty)
    val (linked, reads, checked) = measured(run(reopened.fill(r, at, bound)))
    one(reads, checked)
    assertNotEquals(linked.next, at)
    assertEquals(run(resumed.engine.read(Users.all)).size, 1)
  }}

  test("deleting a validated stage name after the last one-record slice prevents installation without another stage read") { ClickHouseFixture { fixture =>
    val (engine, wire) = fixture.recorded()
    val t = new Target(fixture, engine, Engines.Units)
    val source = new FrozenMemory(t.id, authority)
    val r = source.reservation
    run(t.importer.reserve(source.admit(t.importer)))
    val bound = Bounds(1, batches.bytes)
    val start = copyTo(t.importer, source, !_.phase.isInstanceOf[Phase.Copy])
    val validated = authority.foldLeft(start)((at, _) => run(t.importer.fill(r, at, bound)).next)
    val named = ClickHouseTransferRows.Named
    val other = fixture.engine()
    val last = run(other.read(_.range(ponygirls.clickhouse.KeyRange(named, "", None, 1, reverse = true)).head))
    val beforeDelete = head(fixture)
    run(other.write(_.delete(named, last.key)))
    val changed = head(fixture)
    assert(changed > beforeDelete)
    assertEquals(run(t.importer.journal(r)), validated)

    val before = wire.requests.size
    refused(Refusal.TargetChanged)(run(t.importer.fill(r, validated, bound)))
    val stageTable = ClickHouseTransferRows.AuthorityTable.name
    assert(!wire.requests.drop(before).exists(req => ClickHouseFixture.text(req).contains(s"FROM $stageTable")))
    assertEquals(head(fixture), changed)
    assertEquals(run(t.importer.journal(r)), validated)
    assertEquals(run(t.importer.committed(r, validated.sequence)), None)
    assert(run(engine.read(Users.all)).isEmpty)
    assert(run(engine.read(ClickHouseTransferAuthority.epochs)).isEmpty)
  }}

  test("a correctly digested omission of the singleton fails the staged seal before promotion") {
    rejectsChangedCopy(LogicalKind.Epochs, page => page.copy(records = Vector.empty))
  }

  test("a correctly digested replacement fails the staged seal before promotion") {
    rejectsChangedCopy(LogicalKind.User, page => page.copy(records = page.records.map {
      case u: Record.User if u.id == "reserved" => u.copy(enabled = true)
      case row => row
    }))
  }

  test("a missing registered stage table at the last inventory prevents Verified without a head move") { ClickHouseFixture { fixture =>
    val t = target(fixture)
    val source = new FrozenMemory(t.id, authority)
    run(t.importer.reserve(source.admit(t.importer)))
    val proof = ready(t.importer, source)
    val before = head(fixture)
    fixture.db.command(s"DROP TABLE ${ClickHouseTransferRows.AuthorityTable.name} SYNC")
    refused(Refusal.TargetOccupied)(run(t.importer.verifyAt(source.reservation, proof)))
    assertEquals(head(fixture), before)
    assertEquals(run(t.importer.standing(Some(source.freeze))), TargetStanding.Reserved(source.reservation, run(t.importer.journal(source.reservation))))
  }}

  test("a competing native commit invalidates a live Ready page and its scanned verification CAS") { ClickHouseFixture { fixture =>
    val t = target(fixture)
    val source = new FrozenMemory(t.id, authority)
    val r = source.reservation
    run(t.importer.reserve(source.admit(t.importer)))
    val observed = ready(t.importer, source)
    refused(Refusal.TargetChanged)(run(t.importer.exporting(batches) { view =>
      view.page(LogicalKind.User, None) *> t.engine.write(_.put(Row("other", "event", "", Columns.empty))) *>
        view.page(LogicalKind.User, None)
    }))
    refused(Refusal.TargetChanged)(run(t.importer.verifyAt(r, observed)))
    assertEquals(run(t.importer.standing(Some(r.id))), TargetStanding.Reserved(r, run(t.importer.journal(r))))
  }}

  test("visibility of an initially empty control table cannot be attested by a role that hides the reservation marker") { ClickHouseFixture { fixture =>
    val t = target(fixture)
    run(t.engine.createTables(Nil))
    val source = new FrozenMemory(t.id, authority)
    val policy = "hide_" + UUID.randomUUID().toString.replace("-", "")
    val db = fixture.db
    // The importer and ordinary storage use the same owned-server principal.
    db.command(s"CREATE ROW POLICY $policy ON ${db.name}.control FOR SELECT USING kind != 'ch.transfer.state' TO CURRENT_USER")
    try {
      assertEquals(run(t.importer.standing(Some(source.freeze))), TargetStanding.Occupied)
      refused(Refusal.TargetOccupied) { run(t.importer.reserve(source.admit(t.importer))) }
      assertEquals(head(fixture), 0L)
      fixture.storage().start(deployment, _ => ())
      assertEquals(run(t.importer.standing()), TargetStanding.Occupied)
    } finally db.command(s"DROP ROW POLICY $policy ON ${db.name}.control")
    assert(db.rows("SELECT key FROM control WHERE kind = 'ch.transfer.state'").isEmpty)
  }}

  test("the copy receipt equals the native engine's exact control row and byte boundaries") {
    // The highest-cost legal final cut keeps the last key in progress and the receipt.
    // EOF can be a separate empty page. The engine's exact-fit proof must price this case too.
    def lastKeyPage(source: FrozenMemory,rows: Vector[Record]): ImportUnit = {
      val next = Cursor(LogicalKind.User,source.witness.snapshot,CursorPosition.Keyset(key(rows.last)))
      ImportUnit.prepare(source.reservation,Progress.Initial,Page(rows,Some(next)),batches)
    }
    val (charged, rows, attempt) = ClickHouseFixture { fixture =>
      val t = target(fixture)
      val source = new FrozenMemory(t.id, authority)
      run(t.importer.reserve(source.admit(t.importer)))
      val entry = run(t.importer.commit(lastKeyPage(source,source.incoming(Progress.Initial).page.records)))
      val evidence = entry.evidence.asInstanceOf[CommitEvidence.ClickHouse]
      val rows = fixture.db.rows(s"SELECT kind, key, body, s1, s2, n1, n2, toUnixTimestamp64Micro(t1) AS t1, a1, a2 FROM control WHERE seq = ${evidence.head.generation} AND kind != 'commit'")
        .map(row => Row(row.text("kind"), row.text("key"), row.text("body"), Columns(row.text("s1"), row.text("s2"), row.whole("n1"), row.whole("n2"),
          row.whole("t1"), row.texts("a1"), row.texts("a2"))))
      val intents = fixture.db.rows(s"SELECT seq FROM control WHERE kind = '${ClickHouseTransferRows.Intent}' ORDER BY seq").map(_.whole("seq"))
      val intent = fixture.db.rows(s"SELECT kind, key, body, s1, s2, n1, n2 FROM control WHERE seq = ${intents.head} AND kind != 'commit'")
        .map(row => Row(row.text("kind"), row.text("key"), row.text("body"), Columns.empty.copy(s1 = row.text("s1"), s2 = row.text("s2"), n1 = row.whole("n1"), n2 = row.whole("n2"))))
      (evidence.cost, rows, intent)
    }
    val fit = Engines.Units.copy(rows = charged.rowVersions.toInt, bytes = charged.chargedBytes)
    def engineEdge(limits: UnitLimits, expected: Option[ponygirls.storage.StorageFailureClass]): Unit = ClickHouseFixture { f =>
      val engine = f.engine(limits)
      run(engine.createTables(Nil))
      val result = run(engine.write(view => rows.foreach(view.put)).attempt)
      expected match {
        case None => assertEquals(result, Right(())); assertEquals(head(f), 1L)
        case Some(code) =>
          assertEquals(result.left.toOption.flatMap(ponygirls.storage.StorageFailure.classOf), Some(code))
          assertEquals(head(f), 0L)
      }
    }
    import ponygirls.storage.StorageFailureClass.UnitTooLarge
    engineEdge(fit, None)
    engineEdge(fit.copy(rows = fit.rows - 1), Some(UnitTooLarge))
    engineEdge(fit.copy(bytes = fit.bytes - 1), Some(UnitTooLarge))
    ClickHouseFixture { f =>
      val exact = target(f,fit); val source = new FrozenMemory(exact.id,authority.filter(r => Set(LogicalKind.User,LogicalKind.Epochs)(r.kind)))
      run(exact.importer.reserve(source.admit(exact.importer)))
      val stored = run(exact.importer.commit(lastKeyPage(source,source.incoming(Progress.Initial).page.records)))
      assertEquals(stored.evidence.asInstanceOf[CommitEvidence.ClickHouse].cost,charged)
      assertEquals(run(exact.importer.commit(source.incoming(stored.next))).next.phase,Phase.Copy(LogicalKind.Group,None))
    }
    ClickHouseFixture { f =>
      val limited = target(f,fit.copy(rows = fit.rows-1)); val source = new FrozenMemory(limited.id,authority)
      val e = refused(Refusal.Limit,Some(LogicalKind.User))(source.admit(limited.importer)); assert(e.range.nonEmpty)
      assert(run(limited.importer.standing()).isInstanceOf[TargetStanding.Empty])
    }
    ClickHouseFixture { f =>
      val limited = target(f, fit.copy(bytes = fit.bytes - 1))
      val source = new FrozenMemory(limited.id, authority)
      refused(Refusal.Limit, Some(LogicalKind.User))(source.admit(limited.importer))
      assert(run(limited.importer.standing()).isInstanceOf[TargetStanding.Empty])
      val fitting = new FrozenMemory(limited.id,authority.filter(_.kind == LogicalKind.Epochs))
      run(limited.importer.reserve(fitting.admit(limited.importer)))
      val unit = lastKeyPage(fitting,source.incoming(Progress.Initial).page.records)
      refused(Refusal.Limit, Some(LogicalKind.User))(run(limited.importer.commit(unit)))
      assertEquals(run(limited.importer.journal(fitting.reservation)), Progress.Initial)
      assertEquals(run(limited.importer.committed(fitting.reservation, Progress.Initial.sequence)), None)
    }
    println(s"chronicle-clickhouse transfer cost: ${charged.rowVersions} versions, ${charged.chargedBytes} charged bytes, " +
      s"${charged.stagedRows} staged rows, ${charged.statementCharacters} staged value characters; intent ${attempt.size + 1} versions, " +
      s"${attempt.iterator.map(Measure.of).sum + Measure.HeaderBytes} charged bytes")
  }

}
