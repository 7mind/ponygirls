package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import chronicle.{IndexProfileCatalog, SearchPolicy, SearchUnits, SessionProjection}
import chronicle.storage.transfer.{Backend, FreezeId, Reservation, TargetId, TransferFailure}
import chronicle.storage.transfer.Manifest.{Digest, Placement, utf8}
import java.util.UUID
import ponygirls.clickhouse.*
import ponygirls.retrieval.{RetrievalError, RetrievalLayout, Vectors}
import ponygirls.retrieval.clickhouse.{ClickHouseRetrieval, ManifestCollectionTables}

/** A read-only census, not an admission lease. The owner must hold the same database and placement, and exclude
  * competing DDL and changes of grants/policies during the observation and through any use of its result. */
private[chronicle] final class ClickHouseCollectionInventory(engine: ClickHouseEngine, settings: EngineConfig,
    catalog: IndexProfileCatalog, placement: Placement) {
  import ClickHouseCollectionInventory.*

  private val endpoint = settings.endpoint
  private val deployed = catalog.preferred
  private val servingProfile = SearchUnits.profile(deployed)
  private def pieces(profile: ponygirls.retrieval.RetrievalProfile): ClickHouseRetrieval =
    new ClickHouseRetrieval(SessionProjection.piecesNamespace, Some(profile), SearchPolicy.candidatesPerLeg, None, RetrievalLayout.Manifest)
  private val heads = new ClickHouseRetrieval(SessionProjection.headsNamespace, None, SearchPolicy.candidatesPerLeg, None, RetrievalLayout.Manifest)

  def read: IO[Snapshot] = observing(_ => (), (_, _) => ()).map(_._1)

  /** [[read]] with the caller's own reads on the SAME view (one engine unit, never a second opening): `before` runs
    * first, on the opening view, and `after` runs on it once the census is built. What `after` answers is returned
    * only when the collection tables are also verified, so a refused census yields no partial observation. */
  private[clickhouse] def observing[A](before: ReadView => Unit, after: (ReadView, Snapshot) => A): IO[(Snapshot, A)] = withPhysical { physical =>
    for {
      id <- IO.blocking {
        physical.requireUnfilteredControl()
        try physical.identity() catch { case _: IllegalArgumentException => refuse(Reason.Catalogue) }
      }
      runtimeTables <- engine.laidOut
      _ <- IO.raiseUnless(runtimeTables.control && runtimeTables.incarnation)(Refused(Reason.Unprepared))
      found <- engine.read { view =>
        before(view)
        val snapshot = inventory(view, TargetId(id, endpoint.database, Backend.ClickHouse), physical)
        snapshot -> after(view, snapshot)
      }
      // Do not let a same-name replacement inherit the owning engine's definition cache.
      _ <- ClickHouseEngine.resource(settings).use(_.verifyCollectionTables(found._1.staged))
    } yield found
  }

  private def withPhysical[A](work: RuntimeInventory => IO[A]): IO[A] =
    Resource.make(IO.blocking(HttpWire(endpoint, settings.connectTimeout, settings.maxAnswerBytes)))(wire => IO.blocking(wire.close())).use { wire =>
      val client = new ClickHouseClient(wire, endpoint.database, settings.statements, () => UUID.randomUUID().toString)
      IO.blocking(catalogAccess(client, endpoint.database)) *> work(new RuntimeInventory(client, endpoint.database, settings.units))
    }

  private def inventory(view: ReadView, target: TargetId, physical: RuntimeInventory): Snapshot = {
    import ChronicleKinds.{Epoch, FileRoot, IndexingKey, Layout, LayoutKey, LayoutVersion, Profile, SecurityKey, Space}
    import ClickHouseTransferRows.{refuse as _, given, *}
    val state = view.getAll(Vector(State -> Archive, VerifiedEvent -> Archive, CompleteEvent -> Archive, State -> RunKey,
      State -> SourceSeal, Layout.name -> LayoutKey, FileRoot.name -> ClickHouseFileRows.RootKey,
      Epoch.name -> SecurityKey, Epoch.name -> IndexingKey, Profile.name -> Profile.key(deployed.profile),
      Space.name -> Space.key(deployed.embedding.id)), Nil).rows
    val imported = state(0).map { row =>
      if (row.columns.s1 != Serving) refuse(Reason.TransferReserved)
      val saved = reservation(row)
      val verified = readbackHead(state(1).getOrElse(refuse(Reason.TransferStanding)))
      val done = unpack[CompleteAt](state(2).getOrElse(refuse(Reason.TransferStanding)).body)
      if (row != ClickHouseTransferRows.state(saved, serving = true) || saved.target != target || verified.target != target ||
          verified.generation <= 0L || verified.generation >= view.head || verified.token.isEmpty ||
          negative(view, saved.id).nonEmpty || done.handoff.isDefined != (saved.placement != Placement.Store)) refuse(Reason.TransferStanding)
      if (saved.placement != placement) refuse(Reason.PlacementMismatch)
      val run = state(3).getOrElse(refuse(Reason.TransferStanding))
      val seal = state(4).getOrElse(refuse(Reason.TransferStanding))
      saved.id -> retainedWidths(view, physical, saved, run, seal)
    }
    if (imported.isEmpty && state.slice(1, 5).exists(_.nonEmpty)) refuse(Reason.TransferStanding)
    if (!state(5).contains(LayoutRow.row(LayoutVersion))) refuse(Reason.Unprepared)
    val root = state(6).map(ClickHouseFileRows.root)
    val requestedRoot = placement match {
      case Placement.Store => None
      case Placement.Files(binding) => Some(ClickHouseFileRows.Root(binding, ready = true))
    }
    if (root != requestedRoot || (root.isEmpty && view.hasAnyKind(FilesystemStanding))) refuse(Reason.PlacementMismatch)
    if (!state(7).exists(EpochRow.value(_) >= 0L) || !state(8).exists(EpochRow.value(_) >= 0L) ||
        !state(9).exists(ProfileRow.same(_, deployed)) || !state(10).exists(SpaceRow.same(_, deployed))) refuse(Reason.Unprepared)

    // No durable binding distinguishes which registered widths have never held non-held Manifest vectors.
    // Use the immutable registry as a conservative obligation, not the physical catalog as proof of absence.
    val spaces = Users.rest(view, Space, view.range(Space.page()(None, Users.PageRows))).map(SpaceRow.checked)
    val spaceIds = spaces.iterator.map(_.id).toSet
    val profiles = Users.rest(view, Profile, view.range(Registry.page))
    if (!profiles.forall(row => spaceIds(ProfileRow.checked(row).space))) throw ClickHouseFailure(ClickHouseFailure.Kind.Unavailable)
    val widths = spaces.map(_.dimensions).toSet
    if (imported.exists { case (_, retained) => !retained.forall(widths) }) refuse(Reason.TransferStanding)
    val ordinary = ChronicleCollectionTables.in(view, widths.toList)
    val manifest = try ManifestCollectionTables.in(view, List(pieces(servingProfile), heads)) catch {
      case error: RetrievalError if error.code == "config" => refuse(Reason.ManifestBinding)
    }
    val manifestNames = manifest.iterator.map(_.name).toSet
    if (!spaces.distinctBy(_.dimensions).iterator.flatMap(s => pieces(servingProfile.copy(space = s)).tables)
        .forall(table => manifestNames(table.name))) throw ClickHouseFailure(ClickHouseFailure.Kind.Unavailable)
    val transfer = List(AuthorityTable, FamilyTable)
    val staged = ordinary ++ manifest ++ (if (imported.isDefined) transfer else Nil)
    val required = "control" :: "incarnation" :: staged.map(_.name)
    val probed = (required ++ transfer.map(_.name)).distinct
    val observed = probed.grouped(ReadLimits.MaxKeys).flatMap(names => catalogNames(view, target, names)).toSet
    if (!required.forall(observed) || required.distinct != required) refuse(Reason.Catalogue)
    if (imported.isEmpty && transfer.exists(t => observed(t.name))) refuse(Reason.TransferStanding)
    new Snapshot(target, view.head, view.stamp, placement, imported.map(_._1), staged)
  }

  /** Checks the retained widths against the reservation binding also carried by the authority seal and checks that
    * the run row and seal were written in the same block. It does not validate the importer's own run identity,
    * which only the importer can judge when reopening a run. */
  private def retainedWidths(view: ReadView, physical: RuntimeInventory, saved: Reservation, run: Row, seal: Row): Vector[Int] = {
    import ClickHouseTransferRows.{StagedSeal, unpack, given}
    val _ = try unpack[StagedSeal](seal.body) catch { case _: TransferFailure => refuse(Reason.TransferStanding) }
    val stored = run.columns.a1
    if (stored.size > ClickHouseTransferRegistry.CensusRows) refuse(Reason.TransferStanding)
    val widths = stored.map(text => text.toIntOption.filter(n => n > 0 && n <= Vectors.maxDimensions && n.toString == text)
      .getOrElse(refuse(Reason.TransferStanding)))
    val unbound = run.columns == Columns.empty
    val binding = Digest.hash(utf8(saved.binding.hex + ":" + stored.mkString(","))).hex
    if (widths != widths.distinct.sorted || (!unbound && run.columns != Columns.empty.copy(s1 = binding, a1 = stored)) ||
        seal.columns.s1 != saved.binding.hex) refuse(Reason.TransferStanding)
    try {
      val committed = physical.event(run.kind, run.key, view.head)
      if (committed != physical.event(seal.kind, seal.key, view.head) ||
          (unbound && !unboundWidthsAllowed(view, physical, committed))) refuse(Reason.TransferStanding)
    } catch { case error: ClickHouseFailure if error.kind == ClickHouseFailure.Kind.Layout => refuse(Reason.TransferStanding) }
    widths
  }

  private def unboundWidthsAllowed(view: ReadView, physical: RuntimeInventory, committed: RuntimeInventory.Commit): Boolean = {
    import ClickHouseTransferRows.{Capacity, Peak, State, unpack, given}
    import chronicle.storage.transfer.Manifest.Kind.Epochs
    // ClickHouseTransfer.runRow binds widths when the registry extension is installed, even for an empty width list.
    // The reservation's capacity record independently names every kind that actually participated in the import.
    val capacity = view.get(State, Capacity).getOrElse(refuse(Reason.TransferStanding))
    val peaks = try unpack[Map[String, Peak]](capacity.body) catch { case _: TransferFailure => refuse(Reason.TransferStanding) }
    peaks.contains(Epochs.toString) && !ClickHouseTransferRegistry.kinds.exists(kind => peaks.contains(kind.toString)) &&
      physical.event(State, Capacity, view.head) == committed
  }

  private def catalogNames(view: ReadView, target: TargetId, names: List[String]): Vector[String] = {
    val query = anchored(
      "SELECT currentDatabase() AS db_name, currentUser() AS principal, " +
        "(SELECT groupArray(toString(uuid)) FROM system.databases WHERE name = currentDatabase() AND engine = 'Atomic') AS identity, " +
        "(SELECT groupArray(name) FROM system.tables WHERE database = currentDatabase() " +
        "AND has(splitByChar(',', {targets:String}), name)) AS present, " +
        "(SELECT count() FROM system.detached_tables WHERE database = currentDatabase()) AS detached " +
        "FROM collection_layout WHERE key = {layout_key:String}", List("targets" -> Parameter.Text(names.mkString(","))))
    view.select(query) { row =>
      (row.text("db_name"), row.text("principal"), row.texts("identity"), row.texts("present"), row.whole("detached"))
    } match {
      case Vector((database, user, Vector(uuid), present, 0L)) if database == target.database && user == endpoint.user &&
          uuid == target.instance.toString && present.distinct == present && present.forall(names.contains) => present
      case _ => refuse(Reason.Catalogue)
    }
  }
}

private[chronicle] object ClickHouseCollectionInventory {
  enum Reason(val code: String, val text: String) {
    case Unprepared extends Reason("collection-unprepared", "a current prepared Chronicle store is required")
    case PlacementMismatch extends Reason("collection-placement", "the confirmed placement does not match the archive")
    case TransferReserved extends Reason("collection-transfer-reserved", "the archive is reserved for transfer")
    case TransferStanding extends Reason("collection-transfer-standing", "the archive's transfer standing cannot be proved")
    case ManifestBinding extends Reason("collection-manifest-binding", "both current Chronicle Manifest bindings are required")
    case Catalogue extends Reason("collection-inventory", "the required ClickHouse catalogue cannot be proved")
  }
  final case class Refused(reason: Reason) extends RuntimeException(reason.text)
  final class MissingPrivileges private[ClickHouseCollectionInventory] (val missing: List[String]) extends RuntimeException

  final class Snapshot private[ClickHouseCollectionInventory] (val target: TargetId, val head: Long, val stampMillis: Long,
      val placement: Placement, val imported: Option[FreezeId], val staged: List[StagedTable])

  private val FilesystemStanding = {
    import ChronicleKinds.*
    Set(FileRoot, FileObject, FileSpan, FileOwned, FileObserved, FileOrphan, UploadFileProof).map(_.name)
  }

  private def refuse(reason: Reason): Nothing = throw Refused(reason)

  private[clickhouse] def anchored(sql: String, parameters: List[(String, Parameter)]): SnapshotQuery = {
    import ChronicleKinds.{Layout, LayoutKey}
    SnapshotQuery(sql, List(SnapshotTable("collection_layout", Layout.name, LayoutKey)),
      ("layout_key" -> Parameter.Text(LayoutKey)) :: parameters)
  }

  private def catalogAccess(client: ClickHouseClient, database: String): Unit = {
    val grants = List(s"SHOW TABLES ON $database.*", s"SELECT ON $database.control", "SELECT ON system.tables",
      "SELECT ON system.databases", "SELECT ON system.detached_tables",
      "SELECT ON system.row_policies", "SHOW ROW POLICIES ON *.*")
    def holds(grants: List[String]): Boolean = client.rows(Statement("CHECK GRANT " + grants.mkString(", "), Nil,
      List("default_format" -> "JSONEachRow"), Payload.Alone))(_.whole("result")) match {
      case Answer.Done(Vector(result)) => result match {
        case 0L => false
        case 1L => true
        case _ => refuse(Reason.Catalogue)
      }
      case _ => refuse(Reason.Catalogue)
    }
    if (!holds(grants)) {
      val missing = grants.filterNot(grant => holds(List(grant)))
      if (missing.isEmpty) refuse(Reason.Catalogue)
      throw new MissingPrivileges(missing)
    }
    unfiltered(client, "system.tables", "name")
    unfiltered(client, "system.detached_tables", "database")
  }

  // As in RuntimeInventory's physical proof, per-table visibility or a policy-filtered plan cannot prove absence.
  private def unfiltered(client: ClickHouseClient, table: String, column: String): Unit = {
    def source(node: io.circe.Json): Boolean = {
      val c = node.hcursor
      val plans = c.get[Option[Vector[io.circe.Json]]]("Plans").toOption
      c.get[String]("Node Type").toOption match {
        case Some("Expression") => plans.exists(_.exists { case Vector(child) => source(child); case _ => false })
        case Some(name) if name.startsWith("ReadFrom") =>
          plans.exists(_.forall(_.isEmpty)) && !c.keys.exists(_.exists(_.toLowerCase(java.util.Locale.ROOT).contains("prewhere")))
        case _ => false
      }
    }
    val answer = client.rows(Statement(s"EXPLAIN PLAN json = 1, optimize = 0, actions = 1 SELECT $column FROM $table FORMAT JSONEachRow",
      Nil, Nil, Payload.Alone))(_.text("explain"))
    val proven = answer match {
      case Answer.Done(rows) => io.circe.parser.parse(rows.mkString("\n")).toOption.flatMap(_.asArray).exists {
        case Vector(root) => root.hcursor.downField("Plan").focus.exists(source)
        case _ => false
      }
      case _ => refuse(Reason.Catalogue)
    }
    if (!proven) throw new MissingPrivileges(List(s"unfiltered SELECT ON $table"))
  }
}
