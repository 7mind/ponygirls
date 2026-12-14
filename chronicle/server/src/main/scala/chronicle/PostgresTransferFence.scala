package chronicle

import cats.effect.IO
import chronicle.storage.files.RootBinding
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import io.circe.{Codec, Decoder, Encoder}
import java.sql.{Connection, SQLException}
import java.time.{Instant, OffsetDateTime}
import java.util.{Base64, UUID}
import ponygirls.runtime.{DatabaseWait, JdbcFailure, JdbcLimits}
import scala.util.control.NonFatal

/** The PostgreSQL half of the transfer decision, not a serving or command port. The caller must obtain the
  * durable disable, verified (including the post-Verified head), and any reclaim witness from the endpoints
  * that recorded them immediately before calling. It must acquire exclusive filesystem authority first, keep
  * it through the decision, and validate the source seal before retirement. This class matches the witnesses
  * against what the source knows and serializes the source CAS; it does not call another store or the root.
  */
private[chronicle] final class PostgresTransferFence(db: Database, bindings: PostgresTransferFence.Bindings) {
  import PostgresTransferFence.*

  private def transact[A](work: (Connection, Schema, State) => A): A = {
    try db.transaction { c =>
      c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED)
      Sql.exec(c,"SET LOCAL synchronous_commit TO on")
      // Do not widen a provisioned lock timeout. Bound an otherwise unbounded/default-long one.
      Sql.exec(c,"""SELECT pg_catalog.set_config('lock_timeout',
        least(coalesce(nullif((extract(epoch FROM pg_catalog.current_setting('lock_timeout')::interval)*1000)::bigint,0),?),?)::text,true)""",LockWaitMillis,LockWaitMillis)
      Sql.exec(c,StartLock)
      Sql.exec(c,TransferLock)
      val schema = Schema.current(c)
      check(schema.installed(c),Refusal.SourceLayout)
      work(c,schema,schema.state(c))
    } catch {
      case e: StorageFailure if e.state.exists(Set("55P03","57014","40P01")) => throw TransferFailure(Refusal.SourceBusy)
    }
  }

  private def decision[A](work: (Connection, Schema, State) => A): IO[A] = IO.blocking(transact(work))

  def terminalEvidence(id: FreezeId): IO[SourceTerminalEvidence] = decision { (c,schema,state) =>
    // Ordinary evidence only: a freeze declared lost has no negative decision to certify, and is never one.
    val closed = schema.closed(c,id).collect { case Closure.Ordinary(r) => ClosedCancellation(NegativeDecision(r.cancelling,r.disabled),r.root) }
    val handoff = state.receipt.collect { case RootReceipt.Handoff(h) => h }
    SourceTerminalEvidence(state.standing,closed,handoff)
  }
  def standing: IO[SourceStanding] = decision((_,_,state) => state.standing)

  /** The standing and the keyed closed row of `id` from one committed observation under the decision exclusion, so that
    * an ID declared lost and an ID that ended in an ordinary cancellation are told apart without a second read. */
  def closedStanding(id: FreezeId): IO[(SourceStanding, Option[LostTargetCancellation.Closed])] = decision { (c,schema,state) =>
    val row = schema.closed(c,id).map {
      case Closure.Ordinary(r) => LostTargetCancellation.Closed.Ordinary(ClosedCancellation(NegativeDecision(r.cancelling,r.disabled),r.root))
      case Closure.Lost(d) =>
        check(d.frozen.header.archive == state.archive,Refusal.SourceLayout)
        LostTargetCancellation.Closed.Lost(d)
    }
    (state.standing,row)
  }

  /** Observe both members from the same committed control row; separate reads are not a decision witness. */
  def rootStanding: IO[(SourceStanding, Option[RootReceipt])] = decision((_,_,s) => (s.standing,s.receipt))

  /** Record or replay the intent for this entire Retired witness. The caller holds the independently checked
    * root and has observed the matching durable target Verified; the returned intent alone is not a disk stamp. */
  def recordHandoff(root: RootBinding, retirement: Retirement): IO[RootHandoff] = record(RootReceipt.Handoff.apply) { state =>
    check(state.standing == SourceStanding.Retired(retirement),Refusal.WrongRetirement)
    check(bindings.matches(retirement.reservation.frozen.header),Refusal.RootAuthority)
    RootAuthority.handoff(root,retirement)
  }

  /** Record once or replay the exact reclaim. Under the checked unstamped root the caller must first replay
    * disable(cancelling) and observe its exact committed Disabled; Disabled alone does not identify its winner. */
  def recordReclaim(root: RootBinding, cancelling: Cancelling, disabled: Disabled): IO[RootReclaim] = record(RootReceipt.Reclaim.apply) { state =>
    val f = cancelling.frozen
    check(state.standing == SourceStanding.Cancelling(cancelling),Refusal.SourceChanged)
    check(bindings.matches(f.header) && f.request.placement == Placement.Files(root) && root.archive == state.archive,Refusal.RootAuthority)
    check(disabled.id == f.request.id && disabled.target == f.request.successor,Refusal.Disabled)
    state.receipt match {
      case None => RootReclaim(root,cancelling,disabled,UUID.randomUUID())
      case Some(RootReceipt.Reclaim(q)) if q.root == root && q.cancelling == cancelling && q.disabled == disabled => q
      case _ => throw TransferFailure(Refusal.RootAuthority)
    }
  }

  private def record[A](tag: A => RootReceipt)(claim: State => A): IO[A] = IO.blocking {
    PostgresFileWrites.confirmed[A,(SourceStanding,A)](note => transact { (c,schema,state) =>
      val result = claim(state)
      val receipt = tag(result)
      state.receipt match {
        case None => schema.write(c,state,state.copy(receipt=Some(receipt)))
        case Some(prior) => check(prior == receipt,Refusal.RootAuthority)
      }
      note((state.standing,result))
      result
    }) { case (standing,result) => transact { (_,_,now) =>
      Option.when(now.standing == standing && now.receipt.contains(tag(result)))(result)
    }}
  }

  /** One internal bounded read. The blocking lock and the marker read must be different SQL statements. */
  private[chronicle] def readFrozen[A](expected: Frozen)(materialize: ReadSession => A): IO[A] = IO.blocking {
    try db.transaction { c =>
      Sql.exec(c,"SET TRANSACTION ISOLATION LEVEL READ COMMITTED, READ ONLY")
      Sql.exec(c,"""SELECT pg_catalog.set_config('transaction_timeout',
        least(coalesce(nullif((extract(epoch FROM pg_catalog.current_setting('transaction_timeout')::interval)*1000)::bigint,0),?),?)::text,true)""",ReadWaitMillis,ReadWaitMillis)
      Sql.exec(c,"""SELECT pg_catalog.set_config('lock_timeout',
        least(coalesce(nullif((extract(epoch FROM pg_catalog.current_setting('lock_timeout')::interval)*1000)::bigint,0),?),?)::text,true)""",LockWaitMillis,LockWaitMillis)
      Sql.exec(c,TransferReadLock)
      val owner = Schema.isolateCurrentRead(c)
      val schema = new Schema(owner)
      val state = schema.readState(c)
      state.standing match {
        case SourceStanding.Frozen(actual) if actual == expected && bindings.matches(actual.header) => ()
        case _ => throw TransferFailure(Refusal.SourceChanged)
      }
      schema.requireReadLedger(c,expected.header.sourceLayout)
      val tables = schema.guardedReadTables(c,state.tables)
      materialize(new ReadSession(c,owner,tables))
    } catch {
      case e: StorageFailure if e.state.exists(Set("55P03","57014","40P01","25P04")) => throw TransferFailure(Refusal.SourceBusy)
      case e: StorageFailure if e.state.exists(Set("42P01","42703","42804","3F000","42501")) => throw TransferFailure(Refusal.SourceLayout)
    }
  }

  def freeze(request: FreezeRequest): IO[Frozen] = decision { (c,schema,state) =>
    check(request.placement == bindings.placement,Refusal.Placement)
    state.standing match {
      case SourceStanding.Frozen(frozen) if frozen.request == request && bindings.matches(frozen.header) =>
        check(schema.tables(c) == state.tables,Refusal.SourceLayout)
        schema.requireGuards(c,state.tables)
        frozen
      case SourceStanding.Active(archive) =>
        request.placement match {
          case Placement.Files(binding) => check(binding.archive == archive,Refusal.Placement)
          case Placement.Store => ()
        }
        check(schema.closed(c,request.id).isEmpty,Refusal.SourceChanged)
        val tables = schema.lockTables(c)
        val qualified = schema.table
        val versions = Sql.rows(c,s"SELECT version FROM ${qualified(Ledger)}")(_.getInt(1)).toSet
        val (_,layout,required) = PostgresLifecycle.searchFillSchema
        check(required.subsetOf(versions) && versions.maxOption.contains(layout),Refusal.SourceLayout)
        check(tables.exists(_.name == "ch_jobs") && tables.exists(_.name == "ch_uploads"),Refusal.SourceLayout)
        val live = Sql.one(c,s"""SELECT EXISTS(SELECT 1 FROM ${qualified("ch_jobs")} WHERE state='Running')
          OR EXISTS(SELECT 1 FROM ${qualified("ch_uploads")} WHERE phase='Open')""")(_.getBoolean(1)).get
        check(!live,Refusal.LiveWork)
        request.placement match {
          case Placement.Files(binding) => PostgresTransferRootObligations.requireClear(schema.lockedSession(c,tables),binding)
          case Placement.Store => ()
        }
        val frozenAt = Sql.one(c,"SELECT pg_catalog.clock_timestamp()")(_.getObject(1,classOf[OffsetDateTime]).toInstant).get
        val frozen = Frozen(request,bindings.header(layout,archive,request.id,frozenAt))
        tables.foreach { relation =>
          val table = qualified(relation.name)
          Sql.exec(c,s"CREATE TRIGGER $Guard BEFORE INSERT OR UPDATE OR DELETE OR TRUNCATE ON $table FOR EACH STATEMENT EXECUTE FUNCTION ${qualified(GuardFunction)}()")
          Sql.exec(c,s"ALTER TABLE ONLY $table ENABLE ALWAYS TRIGGER $Guard")
        }
        schema.write(c,state,State(SourceStanding.Frozen(frozen),tables,None))
        frozen
      case _ => throw TransferFailure(Refusal.SourceChanged)
    }
  }

  def beginCancel(id: FreezeId): IO[Cancelling] = decision { (c,schema,state) => state.standing match {
    case SourceStanding.Frozen(frozen) if frozen.request.id == id =>
      val cancelling = Cancelling(frozen,UUID.randomUUID())
      schema.write(c,state,state.copy(standing=SourceStanding.Cancelling(cancelling)))
      cancelling
    case SourceStanding.Cancelling(found) if found.frozen.request.id == id => found
    case _ => throw TransferFailure(Refusal.SourceChanged)
  }}

  def thaw(cancelling: Cancelling, disabled: Disabled, root: Option[RootReclaim]): IO[SourceStanding] = decision { (c,schema,state) =>
    val request = cancelling.frozen.request
    check(disabled.id == request.id && disabled.target == request.successor,Refusal.Disabled)
    check(request.placement match {
      case Placement.Store => root.isEmpty
      case Placement.Files(binding) => root.exists(r => r.root == binding && r.cancelling == cancelling && r.disabled == disabled)
    },Refusal.RootAuthority)
    val receipt = Cancellation(cancelling,disabled,root)
    state.standing match {
      case active: SourceStanding.Active if active.archive == cancelling.frozen.header.archive && schema.closed(c,request.id).contains(Closure.Ordinary(receipt)) => active
      case SourceStanding.Cancelling(found) if found == cancelling =>
        check(state.receipt == root.map(RootReceipt.Reclaim.apply) &&
          root.forall(_ => bindings.matches(cancelling.frozen.header)),Refusal.RootAuthority)
        check(schema.lockTables(c) == state.tables,Refusal.SourceLayout)
        schema.requireGuards(c,state.tables)
        state.tables.foreach(t => Sql.exec(c,s"DROP TRIGGER $Guard ON ${schema.table(t.name)}"))
        val written = Sql.exec(c,s"INSERT INTO ${schema.table(Closed)} (freeze_id,receipt) VALUES (?,?::jsonb)",request.id.value,encode[Closure](Closure.Ordinary(receipt)))
        check(written == 1,Refusal.SourceChanged)
        val active = SourceStanding.Active(cancelling.frozen.header.archive)
        schema.write(c,state,State(active,Nil,None))
        active
      case _ => throw TransferFailure(Refusal.SourceChanged)
    }
  }

  /** The explicit declaration that the target of this freeze is lost: ONE transaction that thaws exactly this freeze
    * and records the tagged receipt under its ID. Nothing observed before it elects the winner; it re-decides everything
    * itself, and neither a target nor the root is read. `expected` is the Frozen or Cancelling standing the caller
    * observed, `confirmation` the value the operator gave, and `stored` the caller's check of the archive's stored
    * authority (header, declaration, adoption, policy, placement facts) on this transaction's connection, called
    * only after the complete content inventory is locked `ACCESS EXCLUSIVE`.
    *
    * In order, under the lifecycle then the transfer lock (`transact`): the control row equals `expected` exactly
    * (a Retired source is `WrongRetirement`, anything else `SourceChanged`); the confirmation names its freeze
    * (`WrongReservation`); the ID is unused; the root receipt is none, or exactly the valid Files reclaim of that very
    * cancellation (never a hand-off). Then the inventory is locked and compared again (identities, control row, ledger,
    * guards that are unconditional and enabled for every session), `stored` runs, and only then are the guards dropped,
    * the receipt inserted with a fresh decision ID and the control row compare-and-set to Active with no witness and
    * no root receipt, all in the one commit. A retirement that committed first leaves this refusing, and a declaration
    * that committed first leaves no retirement to replay: both are decided by the same locks and the same compare. */
  def declareLost(expected: SourceStanding, confirmation: LostTargetCancellation.Confirmation)(
      stored: (ReadSession, Frozen) => Unit): IO[LostTargetCancellation.Decision] = decision { (c,schema,state) =>
    val (frozen,prior) = expected match {
      case SourceStanding.Frozen(f) => (f,Option.empty[Cancelling])
      case SourceStanding.Cancelling(p) => (p.frozen,Some(p))
      case _ => throw TransferFailure(Refusal.SourceChanged)
    }
    state.standing match {
      case now if now == expected => ()
      case _: SourceStanding.Retired => throw TransferFailure(Refusal.WrongRetirement)
      case _ => throw TransferFailure(Refusal.SourceChanged)
    }
    check(LostTargetCancellation.Confirmation.of(frozen) == confirmation,Refusal.WrongReservation)
    check(schema.closed(c,frozen.request.id).isEmpty,Refusal.SourceChanged)
    val reclaim = state.receipt match {
      case None => Option.empty[RootReclaim]
      case Some(RootReceipt.Reclaim(q)) if prior.contains(q.cancelling) => Some(q)
      case _ => throw TransferFailure(Refusal.SourceLayout)
    }
    check(schema.lockTables(c) == state.tables,Refusal.SourceLayout)
    check(schema.readState(c) == state,Refusal.SourceChanged)
    schema.requireReadLedger(c,frozen.header.sourceLayout)
    schema.requireGuards(c,state.tables)
    schema.guardedReadTables(c,state.tables)
    stored(schema.lockedSession(c,state.tables),frozen)
    check(state.archive == frozen.header.archive && bindings.matches(frozen.header),Refusal.SourceChanged)
    val declared = LostTargetCancellation.Decision(frozen,prior,reclaim,frozen.header.placement,UUID.randomUUID())
    state.tables.foreach(t => Sql.exec(c,s"DROP TRIGGER $Guard ON ${schema.table(t.name)}"))
    val written = Sql.exec(c,s"INSERT INTO ${schema.table(Closed)} (freeze_id,receipt) VALUES (?,?::jsonb)",frozen.request.id.value,encode[Closure](Closure.Lost(declared)))
    check(written == 1,Refusal.SourceChanged)
    schema.write(c,state,State(SourceStanding.Active(frozen.header.archive),Nil,None))
    declared
  }

  /** Bracket the independent sealed scan, not its individual read transactions. A heap rewrite
    * can preserve both the Frozen witness and every table OID while invalidating physical seeks.
    * Keep the identities from before the scan, then lock and compare through the decision. */
  def retireSealed(reservation: Reservation, verified: Verified, source: PostgresTransferExport): IO[Retirement] =
    standing.flatMap {
      case SourceStanding.Retired(prior) if prior.reservation == reservation && prior.verified == verified => IO.pure(prior)
      case SourceStanding.Frozen(f) if f == reservation.frozen && matchesVerified(reservation,verified) =>
        readFrozen(f)(s => new Schema(s.schema).sealFiles(s.connection)).flatMap { before =>
          source.rederive(this,f).flatMap(manifest => IO(reservation.matches(manifest))) *> decision { (c,schema,state) => state.standing match {
            case SourceStanding.Retired(prior) if prior.reservation == reservation && prior.verified == verified => prior
            case SourceStanding.Frozen(now) if now == f && bindings.matches(f.header) =>
              check(schema.lockTables(c) == state.tables,Refusal.SourceLayout)
              check(schema.sealFiles(c) == before,Refusal.SourceChanged)
              check(schema.readState(c) == state,Refusal.SourceChanged)
              schema.requireReadLedger(c,f.header.sourceLayout)
              schema.guardedReadTables(c,state.tables)
              val retired = Retirement(reservation,verified,UUID.randomUUID())
              schema.write(c,state,state.copy(standing=SourceStanding.Retired(retired)))
              retired
            case _ => throw TransferFailure(Refusal.WrongRetirement)
          }}
        }
      case _ => IO.raiseError(TransferFailure(Refusal.WrongRetirement))
    }

  def retire(reservation: Reservation, verified: Verified): IO[Retirement] = decision { (c,schema,state) => state.standing match {
    case SourceStanding.Retired(prior) if prior.reservation == reservation && prior.verified == verified => prior
    case SourceStanding.Frozen(frozen) if frozen == reservation.frozen && matchesVerified(reservation,verified) =>
      check(schema.tables(c) == state.tables,Refusal.SourceLayout)
      schema.requireGuards(c,state.tables)
      val retired = Retirement(reservation,verified,UUID.randomUUID())
      schema.write(c,state,state.copy(standing=SourceStanding.Retired(retired)))
      retired
    case _ => throw TransferFailure(Refusal.WrongRetirement)
  }}
}

private[chronicle] object PostgresTransferFence {
  private val Ledger = "ch_schema_migrations"
  private val Control = "ch_transfer_control"
  private val Closed = "ch_transfer_cancellations"
  private val Guard = "ch_transfer_frozen"
  private val GuardFunction = "ch_transfer_reject_write"
  private val LockWaitMillis = 250L
  private val ReadWaitMillis = 10000L
  val GuardState = "CHTF1"
  val StartLock = "SELECT pg_advisory_xact_lock(71393721)"
  // Separate from the lifecycle key's bigint lock space. Future export units take this lock shared, then read
  // standing with a fresh READ COMMITTED statement and keep it through consumption of that unit.
  private val TransferLock = "SELECT pg_catalog.pg_advisory_xact_lock(71393721,1)"
  private val TransferReadLock = TransferLock.replace("pg_advisory_xact_lock", "pg_advisory_xact_lock_shared")
  private val TrySessionTransferRead = TransferReadLock.replace("pg_advisory_xact_lock_shared", "pg_try_advisory_lock_shared")
  private val TryUnitTransferRead = TransferReadLock.replace("pg_advisory_xact_lock_shared", "pg_try_advisory_xact_lock_shared")
  private val UnlockSessionTransferRead = TransferReadLock.replace("pg_advisory_xact_lock_shared", "pg_advisory_unlock_shared")

  private[chronicle] def tryUnnamedTransfer(c: Connection,sessionScoped: Boolean): Boolean =
    Sql.one(c,if(sessionScoped) TrySessionTransferRead else TryUnitTransferRead)(_.getBoolean(1)).contains(true)

  private[chronicle] def unlockUnnamedTransfer(c: Connection): Unit =
    PostgresFileRows.requireMeta(Sql.one(c,UnlockSessionTransferRead)(_.getBoolean(1)).contains(true),
      "unnamed raw transfer guard was not held")

  /** Called after root authority and the nonblocking shared transfer lock, on a fresh statement snapshot. */
  private[chronicle] def unnamedReclaimActive(c: Connection,root: RootBinding): Boolean = {
    val schema=Schema.current(c)
    schema.installed(c) && (schema.state(c).standing match {
      case SourceStanding.Active(archive) => archive==root.archive
      case _ => false
    })
  }

  private[chronicle] final class ReadSession private[PostgresTransferFence] (val connection: Connection, val schema: String, relations: Set[String]) {
    def table(name: String): String = {
      check(relations(name),Refusal.SourceLayout)
      s"${ident(schema)}.${ident(name)}"
    }
  }
  val Migration = "067_transfer_fence.sql"
  val Marker = Migration.takeWhile(_ != '_').toInt

  final case class Bindings(placement: Placement, deployment: Digest, accountKeyIdentity: Digest, adoption: Digest, policy: Digest) {
    def header(layout: Int, archive: UUID, id: FreezeId, at: Instant): Header =
      Header(layout,archive,id.value,at,placement,deployment,accountKeyIdentity,adoption,policy)
    def matches(h: Header): Boolean = h == header(h.sourceLayout,h.archive,FreezeId(h.freeze),h.frozenAt)
  }

  private def check(ok: Boolean, code: Refusal): Unit = if (!ok) throw TransferFailure(code)
  private def matchesVerified(r: Reservation, v: Verified): Boolean =
    v.reservation == r && v.readHead.target == r.target && v.verifiedHead.target == r.target && v.readHead != v.verifiedHead
  private def ident(name: String): String = "\"" + name.replace("\"","\"\"") + "\""

  /** The pre-pool check reuses the bounded readiness session, before adoption and provider acquisition. The
    * caller releases the session on any outcome. Keep normal probe and saved-adoption diagnostics distinct. */
  def admit(connection: Connection, limits: JdbcLimits): Unit = PostgresFailures.boundary {
    DatabaseWait.reset(connection,limits)
    try {
      connection.setAutoCommit(false)
      // Do not change the session default used by the saved-adoption transaction that follows.
      Sql.exec(connection,"SET TRANSACTION ISOLATION LEVEL READ COMMITTED")
      requireActive(connection)
      connection.commit()
      connection.setAutoCommit(true)
    } catch { case e: SQLException => throw JdbcFailure("database-unavailable",Option(e.getSQLState).filter(_.matches("[A-Z0-9]{5}"))) }
  }

  /** The other callers already hold the lifecycle lock at READ COMMITTED. No marker means an older Active
    * schema (including an empty archive); any broken marked schema fails closed. Returns whether installed. */
  def requireActive(c: Connection): Boolean = try {
    val schema = Schema.current(c)
    val installed = schema.installed(c)
    if (installed) schema.admissionState(c).standing match {
      case _: SourceStanding.Active => ()
      case _ => throw DomainError("transfer-source-fenced","transfer-source-fenced")
    }
    else check(!schema.marked(c,PostgresLifecycle.rootReceiptVersion),Refusal.SourceLayout)
    installed
  } catch { case TransferFailure(Refusal.SourceLayout,_,_) => throw DomainError("transfer-source-layout","transfer-source-layout") }

  def register(c: Connection): Unit = {
    Sql.exec(c,s"INSERT INTO ${Schema.current(c).table(Ledger)} (version) VALUES (?)",Marker)
    requireActive(c)
    ()
  }

  private final case class Table(oid: Long, name: String)
  /** One member of the owning schema's complete heap/partition/foreign-table inventory. Keep
    * ineligible and unguarded members visible: guard coverage is not the table inventory. This
    * observation belongs to just the transaction that holds the shared transfer lock.
    */
  private final case class ReadMember(table: Table, kind: String, owned: Boolean, guarded: Boolean)
  private final case class Cancellation(cancelling: Cancelling, disabled: Disabled, root: Option[RootReclaim])
  /** The two disjoint receipts a closed ID can hold: the untagged ordinary one (strictly its three members), and the
    * `lost` one of the explicit declaration. */
  private enum Closure {
    case Ordinary(receipt: Cancellation)
    case Lost(decision: LostTargetCancellation.Decision)
  }
  private final case class State(standing: SourceStanding, tables: List[Table], receipt: Option[RootReceipt]) {
    def archive: UUID = standing match {
      case SourceStanding.Active(id) => id
      case SourceStanding.Frozen(f) => f.header.archive
      case SourceStanding.Cancelling(c) => c.frozen.header.archive
      case SourceStanding.Retired(r) => r.reservation.frozen.header.archive
    }
  }
  private final case class Detail[A](witness: A, tables: List[Table])

  private given Codec[Digest] = Codec.from(Decoder.decodeString.emapTry(s => scala.util.Try(Digest.parse(s))),Encoder.encodeString.contramap(_.hex))
  private given Codec[Bytes] = Codec.from(Decoder.decodeString.emapTry(s => scala.util.Try(Base64.getDecoder.decode(s).toVector)),
    Encoder.encodeString.contramap(b => Base64.getEncoder.encodeToString(b.toArray)))
  private given Codec[RootBinding] = Codec.forProduct5("version","archive","nonce","device","inode")(RootBinding.apply)(r => (r.version,r.archive,r.nonce,r.device,r.inode))
  private given Codec[Placement] = Codec.from(Decoder.decodeOption[RootBinding].map(_.fold[Placement](Placement.Store)(Placement.Files.apply)),
    Encoder.encodeOption[RootBinding].contramap {
      case Placement.Store => None
      case Placement.Files(binding) => Some(binding)
    })
  private given Codec[Backend] = Codec.from(Decoder.decodeString.emapTry(s => scala.util.Try(Backend.valueOf(s))),Encoder.encodeString.contramap(_.toString))
  private given Codec[FreezeId] = Codec.from(Decoder.decodeUUID.map(FreezeId.apply),Encoder.encodeUUID.contramap(_.value))
  private given Codec[TargetId] = Codec.forProduct3("instance","database","backend")(TargetId.apply)(t => (t.instance,t.database,t.backend))
  private given Codec[FreezeRequest] = Codec.forProduct3("id","successor","placement")(FreezeRequest.apply)(r => (r.id,r.successor,r.placement))
  private given Codec[Header] = Codec.forProduct9("layout","archive","freeze","frozenAt","placement","deployment","accountKey","adoption","policy")(Header.apply)(h =>
    (h.sourceLayout,h.archive,h.freeze,h.frozenAt,h.placement,h.deployment,h.accountKeyIdentity,h.adoption,h.policy))
  private given Codec[Frozen] = Codec.forProduct2("request","header")(Frozen.apply)(f => (f.request,f.header))
  private given Codec[Cancelling] = Codec.forProduct2("frozen","transition")(Cancelling.apply)(c => (c.frozen,c.transition))
  private given Codec[Disabled] = Codec.forProduct3("id","target","transition")(Disabled.apply)(d => (d.id,d.target,d.transition))
  private given Codec[RootReclaim] = Codec.forProduct4("root","cancelling","disabled","transition")(RootReclaim.apply)(r => (r.root,r.cancelling,r.disabled,r.transition))
  private given Codec[Reservation] = Codec.forProduct2("frozen","root")(Reservation.apply)(r => (r.frozen,r.root))
  private given Codec[NativeHead] = Codec.forProduct3("target","generation","token")(NativeHead.apply)(h => (h.target,h.generation,h.token))
  private given Codec[Verified] = Codec.forProduct3("reservation","readHead","verifiedHead")(Verified.apply)(v => (v.reservation,v.readHead,v.verifiedHead))
  private given Codec[Retirement] = Codec.forProduct3("reservation","verified","transition")(Retirement.apply)(r => (r.reservation,r.verified,r.transition))
  private given Codec[RootHandoff] = Codec.forProduct3("root","retirement","transition")(RootHandoff.apply)(h => (h.root,h.retirement,h.transition))
  private given Codec[RootReceipt] = Codec.from(Decoder.instance { c => c.keys.map(_.toList) match {
    case Some(List("handoff")) => c.get[RootHandoff]("handoff").map(RootReceipt.Handoff.apply)
    case Some(List("reclaim")) => c.get[RootReclaim]("reclaim").map(RootReceipt.Reclaim.apply)
    case _ => Left(io.circe.DecodingFailure("invalid root receipt",c.history))
  }}, Encoder.instance {
    case RootReceipt.Handoff(h) => io.circe.Json.obj("handoff" -> summon[Codec[RootHandoff]].apply(h))
    case RootReceipt.Reclaim(q) => io.circe.Json.obj("reclaim" -> summon[Codec[RootReclaim]].apply(q))
  })
  private given Codec[Cancellation] = Codec.forProduct3("cancelling","disabled","root")(Cancellation.apply)(r => (r.cancelling,r.disabled,r.root))
  private given Codec[LostTargetCancellation.Decision] = Codec.forProduct5("frozen","prior","reclaim","placement","transition")(
    LostTargetCancellation.Decision.apply)(d => (d.frozen,d.prior,d.reclaim,d.placement,d.transition))
  private given Codec[Closure] = Codec.from(Decoder.instance { c => c.keys.map(_.toList) match {
    case Some(List("lost")) => c.get[LostTargetCancellation.Decision]("lost").map(Closure.Lost.apply)
    case _ => summon[Decoder[Cancellation]].apply(c).map(Closure.Ordinary.apply)
  }}, Encoder.instance {
    case Closure.Ordinary(r) => summon[Codec[Cancellation]].apply(r)
    case Closure.Lost(d) => io.circe.Json.obj("lost" -> summon[Codec[LostTargetCancellation.Decision]].apply(d))
  })
  private given Codec[Table] = Codec.forProduct2("oid","name")(Table.apply)(t => (t.oid,t.name))
  private given [A: Codec]: Codec[Detail[A]] = Codec.forProduct2("witness","tables")(Detail.apply[A])(d => (d.witness,d.tables))
  private def encode[A: Codec](v: A): String = summon[Codec[A]].apply(v).noSpaces
  private def decode[A: Codec](text: String): A = try {
    val json = io.circe.parser.parse(text).fold(_ => throw TransferFailure(Refusal.SourceLayout),identity)
    val value = json.as[A].fold(_ => throw TransferFailure(Refusal.SourceLayout),identity)
    check(summon[Codec[A]].apply(value) == json,Refusal.SourceLayout)
    value
  } catch { case NonFatal(_) => throw TransferFailure(Refusal.SourceLayout) }

  private final class Schema(name: String) {
    def table(relation: String): String = s"${ident(name)}.${ident(relation)}"
    private def kind(c: Connection, relation: String): Option[String] = Sql.one(c,"""SELECT r.relkind::text
      FROM pg_catalog.pg_class r JOIN pg_catalog.pg_namespace n ON n.oid=r.relnamespace WHERE n.nspname=? AND r.relname=?""",name,relation)(_.getString(1))
    def installed(c: Connection): Boolean = marked(c,Marker)
    def marked(c: Connection,version: Int): Boolean = kind(c,Ledger).exists { k =>
      check(k == "r",Refusal.SourceLayout)
      Sql.one(c,s"SELECT EXISTS(SELECT 1 FROM ONLY ${table(Ledger)} WHERE version=?)",version)(_.getBoolean(1)).contains(true)
    }
    // Only lifecycle admission may inspect a pre-receipt layout. Even there, a column left by a
    // marker-only loss has to be understood. A marked but missing column is never SQL NULL.
    def admissionState(c: Connection): State = load(c,upgrade=true)
    def state(c: Connection): State = load(c,upgrade=false)
    private def load(c: Connection,upgrade: Boolean): State = {
      check(kind(c,Control).contains("r") && kind(c,Closed).contains("r"),Refusal.SourceLayout)
      controlRow(c,upgrade)
    }
    private def controlRow(c: Connection,upgrade: Boolean): State = {
      // The lock below exists only inside a transaction. Without one the server refuses it with an error nobody can place.
      Check(!c.getAutoCommit,"internal","the transfer standing is read inside a transaction")
      // A catalog read does not lock the described table. Keep its layout stable through the row
      // SELECT: in particular, a nullable text substituted for jsonb must not pass as SQL NULL.
      try Sql.exec(c,s"LOCK TABLE ONLY ${table(Control)} IN ACCESS SHARE MODE") catch {
        case e: SQLException if Set("42P01","42809")(e.getSQLState) => throw TransferFailure(Refusal.SourceLayout)
      }
      val current = marked(c,PostgresLifecycle.rootReceiptVersion)
      check(upgrade || current,Refusal.SourceLayout)
      // ACCESS SHARE can also lock a view installed while we were acquiring the lock. Check the
      // locked relation itself, even when admitting a legacy heap without the receipt column.
      val column = Sql.one(c,"""SELECT t.relkind::text,a.attnum IS NOT NULL,
          a.atttypid='pg_catalog.jsonb'::pg_catalog.regtype AND NOT a.attnotnull AND NOT a.atthasdef AND a.attgenerated=''
        FROM pg_catalog.pg_class t LEFT JOIN pg_catalog.pg_attribute a ON a.attrelid=t.oid AND a.attname='root_receipt'
          AND a.attnum>0 AND NOT a.attisdropped WHERE t.oid=?::pg_catalog.regclass""",table(Control)) { row =>
        check(row.getString(1) == "r",Refusal.SourceLayout)
        Option.when(row.getBoolean(2))(row.getBoolean(3))
      }.getOrElse(throw TransferFailure(Refusal.SourceLayout))
      check(column.forall(identity) && (!current || column.nonEmpty),Refusal.SourceLayout)
      val receiptColumn = if (column.nonEmpty) ",root_receipt" else ""
      Sql.rows(c,s"SELECT singleton,archive,phase,witness$receiptColumn FROM ONLY ${table(Control)} LIMIT 2") { row =>
        val columns = row.getMetaData
        check(List(1,2,3,4).map(columns.getColumnTypeName) == List("bool","uuid","text","jsonb"),Refusal.SourceLayout)
        val archive = row.getObject(2,classOf[UUID])
        val witness = Option(row.getString(4))
        check(row.getBoolean(1) && archive != null,Refusal.SourceLayout)
        val receipt = column.flatMap(_ => Option(row.getString(5))).map(decode[RootReceipt])
        def withWitness[A: Codec](wrap: A => SourceStanding): State = {
          val d = decode[Detail[A]](witness.getOrElse(throw TransferFailure(Refusal.SourceLayout)))
          val oids = d.tables.map(_.oid)
          val names = d.tables.map(_.name)
          check(oids.forall(_ > 0) && oids.distinct == oids && names.distinct == names && names.contains(Ledger) &&
            !names.exists(Set(Control,Closed)),Refusal.SourceLayout)
          State(wrap(d.witness),d.tables,receipt)
        }
        val state = row.getString(3) match {
          case "Active" if witness.isEmpty => State(SourceStanding.Active(archive),Nil,receipt)
          case "Frozen" => withWitness[Frozen](SourceStanding.Frozen.apply)
          case "Cancelling" => withWitness[Cancelling](SourceStanding.Cancelling.apply)
          case "Retired" => withWitness[Retirement] { r =>
            check(matchesVerified(r.reservation,r.verified),Refusal.SourceLayout)
            SourceStanding.Retired(r)
          }
          case _ => throw TransferFailure(Refusal.SourceLayout)
        }
        val selected = state.standing match {
          case SourceStanding.Frozen(f) => Some(f.request.placement)
          case SourceStanding.Cancelling(c) => Some(c.frozen.request.placement)
          case SourceStanding.Retired(r) => Some(r.reservation.placement)
          case _: SourceStanding.Active => None
        }
        check(state.archive == archive && selected.forall {
          case Placement.Files(binding) => binding.archive == archive
          case Placement.Store => true
        },Refusal.SourceLayout)
        receipt.foreach {
          case RootReceipt.Handoff(h) =>
            val r = h.retirement
            check(state.standing == SourceStanding.Retired(r) && h.root.archive == archive &&
              r.reservation.placement == Placement.Files(h.root) && h == RootAuthority.handoff(h.root,r),Refusal.SourceLayout)
          case RootReceipt.Reclaim(q) =>
            val request = q.cancelling.frozen.request
            check(state.standing == SourceStanding.Cancelling(q.cancelling) && q.root.archive == archive &&
              request.placement == Placement.Files(q.root) && q.disabled.id == request.id && q.disabled.target == request.successor,Refusal.SourceLayout)
        }
        state
      } match {
        case found :: Nil => found
        case _ => throw TransferFailure(Refusal.SourceLayout)
      }
    }
    /** The marker read can wait for DDL. Observe both control relation kinds in the next
      * READ COMMITTED statement, not from the pre-wait snapshot used to identify the ledger.
      */
    def readState(c: Connection): State = {
      check(installed(c),Refusal.SourceLayout)
      val kinds = Sql.rows(c,"""SELECT r.relname,r.relkind::text FROM pg_catalog.pg_class r
        JOIN pg_catalog.pg_namespace n ON n.oid=r.relnamespace WHERE n.nspname=? AND r.relname IN (?,?)""",
        name,Control,Closed)(r => r.getString(1) -> r.getString(2))
      def heap(relation: String): Boolean = kinds.collect { case (`relation`,k) => k } == List("r")
      check(heap(Control) && heap(Closed),Refusal.SourceLayout)
      controlRow(c,upgrade=false)
    }
    def requireReadLedger(c: Connection, frozenLayout: Int): Unit = {
      val (_,layout,required) = PostgresLifecycle.searchFillSchema
      val ledger = table(Ledger)
      // Independent arms: max over the whole ledger (even if empty); actual held versions only
      // in the bounded interval. A retained optional marker is valid but cannot replace a required one.
      val versions = Sql.rows(c,s"""SELECT true,max(version) FROM ONLY $ledger
        UNION ALL SELECT false,version FROM ONLY $ledger WHERE version BETWEEN ? AND ?""",required.min,layout) { r =>
        if (r.getBoolean(1)) Left(Option(r.getObject(2,classOf[java.lang.Integer])).map(_.intValue()))
        else Right(r.getInt(2))
      }
      val maxima = versions.collect { case Left(n) => n }
      val held = versions.collect { case Right(n) => n }.toSet
      check(frozenLayout == layout && maxima == List(Some(layout)) && required.subsetOf(held),Refusal.SourceLayout)
    }
    def guardedReadTables(c: Connection, frozenTables: List[Table]): Set[String] = {
      // Start from ALL eligible catalog kinds, never from matching triggers, listed OIDs or
      // owned tables only. EXISTS annotates each actual OID without multiplying or losing it.
      val members = Sql.rows(c,"""SELECT r.oid::bigint,r.relname,r.relkind::text,pg_catalog.pg_get_userbyid(r.relowner)=current_user,
        EXISTS(SELECT 1 FROM pg_catalog.pg_trigger t JOIN pg_catalog.pg_proc p ON p.oid=t.tgfoid
          WHERE t.tgrelid=r.oid AND t.tgname=? AND t.tgtype=62 AND t.tgenabled='A' AND NOT t.tgisinternal
            AND t.tgqual IS NULL AND p.pronamespace=n.oid AND p.proname=?)
        FROM pg_catalog.pg_class r JOIN pg_catalog.pg_namespace n ON n.oid=r.relnamespace
        WHERE n.nspname=? AND r.relkind IN ('r','p','f') ORDER BY r.relname COLLATE pg_catalog."C"""",Guard,GuardFunction,name) { r =>
        ReadMember(Table(r.getLong(1),r.getString(2)),r.getString(3),r.getBoolean(4),r.getBoolean(5))
      }
      val (system,content) = members.partition(m => m.table.name == Control || m.table.name == Closed)
      check(members.forall(m => m.owned && m.kind != "f") && system.forall(_.kind == "r") && system.map(_.table.name).toSet == Set(Control,Closed) &&
        content.map(_.table) == frozenTables && content.forall(_.guarded),Refusal.SourceLayout)
      content.map(_.table.name).toSet
    }
    /** The row keyed by `id`. A tagged receipt must keep its own relationships and be keyed by its own freeze. */
    def closed(c: Connection, id: FreezeId): Option[Closure] =
      Sql.one(c,s"SELECT receipt::text FROM ONLY ${table(Closed)} WHERE freeze_id=?",id.value) { r =>
        val found = decode[Closure](r.getString(1))
        found match {
          case Closure.Lost(d) => check(d.consistent && d.frozen.request.id == id,Refusal.SourceLayout)
          case _: Closure.Ordinary => ()
        }
        found
      }
    private def stored(state: State): (String, String) = state.standing match {
      case _: SourceStanding.Active => "Active" -> "null"
      case SourceStanding.Frozen(f) => "Frozen" -> encode(Detail(f,state.tables))
      case SourceStanding.Cancelling(c) => "Cancelling" -> encode(Detail(c,state.tables))
      case SourceStanding.Retired(r) => "Retired" -> encode(Detail(r,state.tables))
    }
    def write(c: Connection, before: State, after: State): Unit = {
      val (from, prior) = stored(before)
      val (to, next) = stored(after)
      check(before.archive == after.archive && Sql.exec(c,s"""UPDATE ONLY ${table(Control)} SET phase=?,witness=nullif(?::jsonb,'null'),root_receipt=nullif(?::jsonb,'null')
        WHERE singleton AND archive=? AND phase=? AND witness IS NOT DISTINCT FROM nullif(?::jsonb,'null')
        AND root_receipt IS NOT DISTINCT FROM nullif(?::jsonb,'null')""",
        to,next,after.receipt.fold("null")(encode[RootReceipt]),before.archive,from,prior,before.receipt.fold("null")(encode[RootReceipt])) == 1,Refusal.SourceChanged)
    }
    def tables(c: Connection): List[Table] = {
      val all = Sql.rows(c,"""SELECT r.oid::bigint,r.relname,r.relkind::text,pg_catalog.pg_get_userbyid(r.relowner)=current_user
        FROM pg_catalog.pg_class r JOIN pg_catalog.pg_namespace n ON n.oid=r.relnamespace
        WHERE n.nspname=? AND r.relkind IN ('r','p','f') ORDER BY r.relname COLLATE pg_catalog."C"""",name) { row =>
        check(row.getBoolean(4) && row.getString(3) != "f",Refusal.SourceLayout)
        Table(row.getLong(1),row.getString(2))
      }
      val content = all.filterNot(r => r.name == Control || r.name == Closed)
      check(all.size == content.size+2 && content.exists(_.name == Ledger),Refusal.SourceLayout)
      content
    }
    def sealFiles(c: Connection): List[PostgresTransferOrderSeam.HeapFile] = {
      val names = Control :: Closed :: tables(c).map(_.name)
      Sql.exec(c,s"LOCK TABLE ${names.map(n => s"ONLY ${table(n)}").mkString(",")} IN ACCESS SHARE MODE")
      Sql.rows(c,"""SELECT t.oid::bigint, CASE WHEN t.reltablespace=0 THEN d.dattablespace ELSE t.reltablespace END::bigint,
        pg_catalog.pg_relation_filenode(t.oid)::bigint FROM pg_catalog.pg_class t
        JOIN pg_catalog.pg_namespace n ON n.oid=t.relnamespace JOIN pg_catalog.pg_database d ON d.datname=pg_catalog.current_database()
        WHERE n.nspname=? AND t.relkind='r' ORDER BY t.oid""",name)(r => PostgresTransferOrderSeam.HeapFile(r.getLong(1),r.getLong(2),r.getLong(3)))
    }
    def lockedSession(c: Connection,tables: List[Table]): ReadSession = new ReadSession(c,name,tables.map(_.name).toSet)
    def lockTables(c: Connection): List[Table] = {
      val before = tables(c)
      Sql.exec(c,s"LOCK TABLE ${before.map(t => s"ONLY ${table(t.name)}").mkString(",")} IN ACCESS EXCLUSIVE MODE")
      check(tables(c) == before,Refusal.SourceLayout)
      val keys = before.map(_.oid).mkString(",")
      // Do not follow inheritance/partitioning or referential actions across the fenced boundary.
      val crosses = Sql.one(c,s"""SELECT EXISTS(SELECT 1 FROM pg_catalog.pg_inherits
        WHERE (inhparent IN ($keys)) <> (inhrelid IN ($keys))) OR EXISTS(SELECT 1 FROM pg_catalog.pg_constraint
        WHERE contype='f' AND (conrelid IN ($keys)) <> (confrelid IN ($keys)))""")(_.getBoolean(1)).get
      check(!crosses,Refusal.SourceLayout)
      before
    }
    def requireGuards(c: Connection, tables: List[Table]): Unit = {
      val oids = tables.map(_.oid).mkString(",")
      // pg_trigger.tgtype: BEFORE + all four DML bits; no ROW or INSTEAD bit.
      val guards = Sql.rows(c,s"""SELECT t.tgrelid::bigint FROM pg_catalog.pg_trigger t
        JOIN pg_catalog.pg_proc p ON p.oid=t.tgfoid JOIN pg_catalog.pg_namespace n ON n.oid=p.pronamespace
        WHERE t.tgrelid IN ($oids) AND t.tgname=? AND t.tgtype=62 AND t.tgenabled='A'
          AND NOT t.tgisinternal AND t.tgqual IS NULL AND n.nspname=? AND p.proname=?""",Guard,name,GuardFunction)(_.getLong(1)).toSet
      check(guards == tables.map(_.oid).toSet,Refusal.SourceLayout)
    }
  }
  private object Schema {
    /** Resolve the original schema once, before changing the local path used by account SQL.
      * A missing current schema has no row; %I quotes even a schema name containing commas or quotes.
      */
    def isolateCurrentRead(c: Connection): String = Sql.one(c,"""WITH owner AS MATERIALIZED (SELECT pg_catalog.current_schema() AS name)
      SELECT name,pg_catalog.set_config('search_path',pg_catalog.format('pg_catalog,%I,pg_temp',name),true)
      FROM owner WHERE name IS NOT NULL""")(_.getString(1)).getOrElse(throw TransferFailure(Refusal.SourceLayout))
    def current(c: Connection): Schema = new Schema(Sql.one(c,"SELECT pg_catalog.current_schema()") { r =>
      Option(r.getString(1)).getOrElse(throw TransferFailure(Refusal.SourceLayout))
    }.get)
  }
}
