package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.*
import chronicle.NativeStoreSettings.Placement
import ponygirls.clickhouse.{ClickHouseEngine, ClickHouseFailure, CollectionNotPermitted, ReadView, RuntimeInventory, StagedTable, WriteView}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingSpace, RetrievalError, RetrievalLayout, RetrievalProfile}
import ponygirls.retrieval.clickhouse.{ClickHouseRetrieval, ManifestCollectionTables}

/** The ordinary change of an archive's embedding declaration (a new width, a new embedding space, a new profile, or a
  * return to an earlier one), as `ClickHouseDeclaredBootstrap` takes it. It does not look at the requested declaration to
  * judge the archive: the OLD deployment is proved whole from what it stored, and only then is the request taken as a
  * change of it.
  *
  * '''What proves the old deployment.''' Its adoption (the ledger's last placed entry, which names the embedding space it
  * was adopted for), the immutable registry as stored (every space and every profile decodes by its codec, every
  * profile's space is registered, the adoption's space is registered as adopted and some profile is of it), the
  * widths the registry holds (for each, the staged tables of the chronicle and of the Manifest index, with their
  * definitions, and no table of any other width: a table that the registry does not call for is foreign), both Manifest
  * rules, the layout number, both counters, the root of the requested placement, every owner's target a registered
  * profile, and no transfer. A lost table, row or rule is REFUSED with its reason and never made again. An archive
  * without an adoption is `Unadopted` and gets none.
  *
  * '''What is changed.''' The requested declaration is checked on its own: its space and names are valid and its
  * accounts fit what an admission installs. What it needs and the archive has not is the staged tables of a width the
  * registry does not hold: only those are made (repeatable DDL, before the block). Its registry rows, the retargeting of
  * owners and the adoption are the deciding writer's one block (`ClickHouseStorage.startDeclared`).
  *
  * '''What an interruption leaves.''' Before the block: at most those tables, empty and unregistered. The next
  * observation of the same declaration proves the archive again, finds them as the requested change's and goes on;
  * of another declaration it finds them foreign and refuses. After the block nothing of the change is pending. */
private[clickhouse] object ClickHouseDeclaredTransition {
  /** The change that the observation proved: the requested profile and space, the names of the staged tables of the
    * widths that the archive does not hold (none for a profile of a known space or a return) and the number of owners
    * that the archive has (each is read and may be retargeted inside the one block). */
  final case class Change(profile: String, space: String, tables: Vector[String], owners: Int)

  /** The most owners that one change takes. The writer's block reads the sources of each owner that it retargets in a
    * statement of its own, inside the engine's one unit of 60 s. Measured on an owned server: a whole change of 3,000
    * owners without a source took 45.9 s at a load of 38 (probe, tables and block), over half of the unit; so the limit
    * is lower, and a change of more owners is refused `unit-too-large` before any table is made. No protocol raises
    * it. It counts owners; the sources and jobs of an owner are bounded by the unit's own limits. */
  val Owners = 1000

  /** The owners whose target is not a profile of `space`, in the committed state: those that keep an earlier profile
    * until they rebuild their index (`EmbeddingLedger.Settled`). Reads the registry and the targets, each by its kind. */
  def stranded(view: ReadView, space: String): Int = {
    import ChronicleKinds.{Profile, Target}
    val held = Users.rest(view, Profile, view.range(Registry.page)).map(ProfileRow.value).map(profile => profile.profile -> profile.space).toMap
    Users.rest(view, Target, view.range(Target.page()(None, Users.PageRows))).map(TargetRow.value).count(entry => !held.get(entry._2.profile).contains(space))
  }

  private enum Proof {
    case Whole(head: Long, adoption: AdoptedManifest, root: Option[ClickHouseFileRows.Root], spaces: Vector[EmbeddingSpace], owners: Int)
    case Transferred(mode: ClickHouseDeclaredBootstrap.Mode)
    case Damaged(reason: ClickHouseDeclaredBootstrap.Reason, adoption: Option[AdoptedManifest])
  }
}

private[clickhouse] final class ClickHouseDeclaredTransition(engine: ClickHouseEngine, inventory: RuntimeInventory, database: String, config: Config,
    catalog: IndexProfileCatalog, placement: Placement) {
  import ClickHouseDeclaredBootstrap.{Mode, Probe, Reason, Refused, Standing, Witness}
  import ClickHouseDeclaredTransition.*
  import ChronicleKinds.*

  private val requested = catalog.preferred
  private def indexOf(namespace: String, space: Option[EmbeddingSpace]): ClickHouseRetrieval = new ClickHouseRetrieval(namespace,
    space.map(RetrievalProfile(_, SessionProjection.retrievalPolicy)), SearchPolicy.candidatesPerLeg, None, RetrievalLayout.Manifest)
  private def pieces(space: EmbeddingSpace): ClickHouseRetrieval = indexOf(SessionProjection.piecesNamespace, Some(space))
  private val heads = indexOf(SessionProjection.headsNamespace, None)

  /** The staged tables that the stored spaces call for, which is all that an archive of them holds. */
  private def expected(spaces: Seq[EmbeddingSpace]): List[StagedTable] =
    (ChronicleTables.all(spaces.map(_.dimensions)) ++ spaces.flatMap(space => pieces(space).tables) ++ heads.tables).distinct

  private def spacesOf(view: ReadView): Option[Vector[EmbeddingSpace]] =
    ClickHouseDeclaredBootstrap.decoded(Users.rest(view, Space, view.range(Space.page()(None, Users.PageRows))).map(SpaceRow.checked))

  /** The old deployment, on `view`: the first of what it lacks, or what it is. `present` tells which tables exist (the
    * writer's block assumes the observation's inventory, which it follows). Reads: the five point keys, the transfer and
    * filesystem kinds by their prefix "" (a row each), the ledger's last row, the whole kinds of spaces, profiles and
    * targets (pages of `Users.PageRows`), and the rules. */
  private def prove(view: ReadView, present: String => Boolean): Proof = {
    import ClickHouseDeclaredBootstrap.{FilesystemKinds, TransferKinds, ledger}
    val own = Vector(ClickHouseTransferRows.State -> ClickHouseTransferRows.Archive, Layout.name -> LayoutKey, Epoch.name -> SecurityKey,
      Epoch.name -> IndexingKey, FileRoot.name -> ClickHouseFileRows.RootKey)
    val rows = view.getAll(own, Nil).rows
    val (state, layout, security, indexing, root) = (rows(0), rows(1), rows(2), rows(3), rows(4))
    val transfer = state.map(row => if (row.columns.s1 == ClickHouseTransferRows.Serving) Mode.Complete else Mode.Reserved)
      .orElse(Option.when(view.hasAnyKind(TransferKinds))(Mode.Reserved))
    if (transfer.nonEmpty) Proof.Transferred(transfer.get)
    else {
      lazy val current: Either[IllegalStateException, Option[AdoptedManifest]] = try Right(ledger.current(view)) catch {
        case error: IllegalStateException if Option(error.getMessage).exists(_.startsWith("retrieval invariant")) => Left(error)
      }
      lazy val adopted = current.toOption.flatten
      lazy val saved = ClickHouseDeclaredBootstrap.decoded(root.map(ClickHouseFileRows.root))
      lazy val spaces = spacesOf(view)
      lazy val profiles = ClickHouseDeclaredBootstrap.decoded(Users.rest(view, Profile, view.range(Registry.page)).map(ProfileRow.checked))
      lazy val registered: Boolean = (for { held <- spaces; known <- profiles; old <- adopted.map(_.manifest.space) } yield
        held.contains(old) && known.exists(_.space == old.id) && known.forall(profile => held.exists(_.id == profile.space)) &&
        // A space is only ever registered with its profile: a space of the history without one lost it.
        held.forall(space => known.exists(_.space == space.id))).contains(true)
      lazy val required = spaces.fold(List.empty[StagedTable])(expected)
      lazy val rules = try { adopted.foreach(held => ManifestCollectionTables.in(view, List(pieces(held.manifest.space), heads))); adopted.nonEmpty } catch {
        case error: RetrievalError if error.code == "config" => false
      }
      lazy val targets = ClickHouseDeclaredBootstrap.decoded(Users.rest(view, Target, view.range(Target.page()(None, Users.PageRows))).map(TargetRow.checked))
      val checks: List[(() => Boolean, Reason)] = List(
        (() => layout.nonEmpty, Reason.Unlaid),
        (() => layout.contains(LayoutRow.row(LayoutVersion)), Reason.LayoutNumber),
        (() => List(security, indexing).forall(row => row.exists(r => ClickHouseDeclaredBootstrap.decoded(EpochRow.value(r)).nonEmpty)), Reason.Counters),
        (() => current.isRight, Reason.Ledger),
        (() => adopted.nonEmpty, Reason.Unadopted),
        (() => saved.nonEmpty, Reason.Placement),
        (() => placement match {
          case Placement.InStore => saved.contains(None) && !view.hasAnyKind(FilesystemKinds)
          // A root whose reservation is not yet ready belongs to the start that made it: no change is taken over it.
          case Placement.OnDisk(_) => saved.exists(_.exists(_.ready))
          // An inherited directory is the imported Files entrance's alone.
          case _: Placement.Inherited => false
        }, Reason.Placement),
        (() => registered, Reason.Registry),
        (() => (required.map(_.name) ++ List("incarnation", "control")).forall(present), Reason.Incomplete),
        (() => rules, Reason.Rules),
        (() => targets.exists(held => held.forall(entry => profiles.exists(known => known.exists(profile => profile.profile == entry._2.profile)))), Reason.Registry))
      checks.collectFirst { case (holds, reason) if !holds() => reason } match {
        case Some(reason) => Proof.Damaged(reason, adopted)
        case None => Proof.Whole(view.head, adopted.get, saved.get, spaces.get, targets.get.size)
      }
    }
  }

  /** The observation of an archive that the ordinary one refused for its tables, its registry or a missing piece: whether
    * the OLD deployment is whole, and then whether the request is the archive as it stands (`Archive`) or a change of
    * it (`Changed`). None where this is not a changed declaration over an archive of ours and the ordinary
    * standing is the answer. */
  def observe(capture: Boolean): IO[Option[Probe]] = engine.laidOut.flatMap { engines =>
    if (!(engines.control && engines.incarnation)) IO.pure(None)
    else engine.read(view => view.get(Layout.name, LayoutKey).nonEmpty -> spacesOf(view)).flatMap {
      case (true, Some(spaces)) => inspect(spaces, capture)
      case _ => IO.pure(None)
    }
  }

  private def inspect(registry: Vector[EmbeddingSpace], capture: Boolean): IO[Option[Probe]] = {
    val wanted = (registry :+ requested.embedding).distinct
    val delta = expected(wanted).filterNot(expected(registry).toSet)
    IO.blocking[Option[(java.util.UUID, Vector[String])]] {
      try {
        inventory.requireUnfilteredControl()
        val found = inventory.catalog(expected(wanted) ++ ClickHouseDeclaredBootstrap.TransferTables)
        Option.when(!found.unexpected)(found.identity -> found.names)
      } catch {
        case _: CollectionNotPermitted => None
        case failure: ClickHouseFailure if failure.kind == ClickHouseFailure.Kind.Layout => None
      }
    }.flatMap {
      case None => IO.pure(None)
      case Some((identity, names)) =>
        val present = names.toSet
        engine.read { view =>
          val proof = prove(view, present)
          (proof, Option.when(capture)(ClickHouseStrictSearchCommands.occurrence(view)), view.get(Space.name, Space.key(requested.embedding.id)),
            view.get(Profile.name, Profile.key(requested.profile)))
        }.flatMap { (proof, occurrence, space, profile) =>
          IO.blocking[Option[Probe]] {
            val base = Witness(database, identity, names, 0L, None, None)
            def unsafe(reason: Reason, witness: Witness = base) = Some(Probe(Standing.Unsafe(reason, Some(witness)), None))
            val unchanged = try inventory.identity() == identity catch { case _: IllegalArgumentException => false }
            proof match {
              case _ if !unchanged => unsafe(Reason.Identity)
              case Proof.Transferred(mode) => Some(Probe(Standing.Transfer(base, mode), None))
              case Proof.Damaged(reason, _) => unsafe(reason)
              case Proof.Whole(_, _, _, held, _) if held != registry => unsafe(Reason.Moved)
              case Proof.Whole(head, adoption, root, _, owners) =>
                val witness = base.copy(head = head, occurrence = Some(adoption), root = root)
                def agrees(row: Option[ponygirls.clickhouse.Row], same: ponygirls.clickhouse.Row => Boolean) = row.forall(r => ClickHouseDeclaredBootstrap.decoded(same(r)).contains(true))
                val stored = space.nonEmpty && profile.nonEmpty
                if (!agrees(space, SpaceRow.same(_, requested)) || !agrees(profile, ProfileRow.same(_, requested))) unsafe(Reason.Registry, witness)
                else if (delta.exists(table => present(table.name) && inventory.occupied(table.name))) unsafe(Reason.Occupied, witness)
                else if (stored && adoption.manifest.space.id == requested.embedding.id) Some(Probe(Standing.Archive(witness), occurrence))
                else Some(Probe(Standing.Changed(witness, Change(requested.profile, requested.embedding.id, delta.map(_.name).toVector, owners)), occurrence))
            }
          }
        }
    }
  }

  /** The request, checked on its own and before any table is made: its space and names are valid, its accounts are no
    * more than one admission installs (the writer refuses the same number with the same type) and the archive's owners
    * are no more than [[Owners]]. */
  def validate(change: Change): Unit = {
    try requested.embedding.validate() catch { case error: RetrievalError => throw DomainError(error.code, error.detail) }
    ChronicleRegistry.keys(catalog.profiles)
    if (config.users.size > ClickHouseSearchAdmission.PrefixRows)
      throw StorageFailure(StorageFailureClass.UnitTooLarge, Some("admission-preflight"), new IllegalStateException("too many declared accounts in an admission install"))
    if (change.owners > Owners)
      throw StorageFailure(StorageFailureClass.UnitTooLarge, Some("transition-owners"), new IllegalStateException("too many owners for one change of the declaration"))
  }

  /** In the deciding writer: the old deployment is still the one that was observed (its adoption, its root, and the
    * occurrence of a probe), and still whole. Nothing is resolved again. */
  def decide(view: WriteView, witness: Witness, seen: Option[ClickHouseStrictSearchCommands.Occurrence]): Unit = prove(view, _ => true) match {
    case Proof.Whole(_, adoption, root, _, _) if witness.occurrence.contains(adoption) && witness.root == root &&
      seen.forall(_ == ClickHouseStrictSearchCommands.occurrence(view)) => ()
    case Proof.Transferred(mode) => throw Refused(Standing.Transfer(witness, mode))
    case Proof.Damaged(reason, _) => throw Refused(Standing.Unsafe(reason, Some(witness)))
    case _ => throw Refused(Standing.Unsafe(Reason.Moved, Some(witness)))
  }
}
