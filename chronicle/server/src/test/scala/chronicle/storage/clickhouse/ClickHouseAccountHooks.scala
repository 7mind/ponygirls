package chronicle.storage.clickhouse

import chronicle.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Clock
import java.util.UUID
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.clickhouse.{ClickHouseEngine, Columns, ReadView, Row}

trait ClickHouseAccountHooks { self: ClickHouseStore =>
  private val accountClock = Clock.systemUTC()
  // Changes made by a read's budget callback commit beside its still-open snapshot.
  private lazy val besideRead = another()

  def accounts: AccountUnits = storage.accounts
  def mutations: OwnerMutations = storage.mutations
  def reindex: OwnerReindex = storage.reindex
  def auth(declared: Config): Auth = auth(declared, new JobBudget(JobLimits.production, accountClock))
  def auth(declared: Config, jobs: JobBudget): Auth = Auth.over(accounts, mutations, declared, jobs, accountClock)

  def share(owner: String, reader: String): Unit = ClickHouseAccountHooks.sharing(storage, owner, reader, enabled = true)
  def revokeSharing(owner: String, reader: String): Unit = ClickHouseAccountHooks.sharing(besideRead, owner, reader, enabled = false)
  private[clickhouse] def revokeAllSharing(): Unit = storage.writing { raw =>
    storage.accountUnits.joining(raw) { (view, _) =>
      import ChronicleKinds.Member
      Users.rest(view, Member, view.range(Member.page()(None, Users.PageRows))).foreach { row =>
        val parts = Stored.parts(Member, row.key)
        Sharing.remove(view, Stored.id(Member, parts.head), Stored.text(Member, parts(1)))
      }
    }
  }
  def endInvitation(invitation: UUID): Unit = storage.writing { view =>
    val current = Sharing.invitation(view, invitation).getOrElse(throw DomainError("test", "no such invitation"))
    Sharing.expire(view, current)
  }
  def receipts(owner: String): Int = storage.reading { view =>
    val kind = ChronicleKinds.Mutation
    under(view, kind, owner).size
  }

  def indexing(owner: String, allowed: Boolean, epoch: Long): Unit = storage.writing { view =>
    val (kind, key) = OwnerAccess.preference(owner)
    view.put(Row(kind, key, "", Columns.empty.copy(s1 = if (allowed) "enabled" else "disabled", s2 = "inherit", n1 = epoch)))
  }
  def chooseIndexing(owner: String, on: Boolean): Unit = besideRead.accounts.write { unit =>
    unit.accounts.indexing(IndexingService.Chronicle, config.indexingPolicy).setChoice(owner, if (on) IndexingChoice.Enable else IndexingChoice.Disable)
    ()
  }

  def retry(job: UUID): Unit = {
    val owner = storage.reading(view => stored(view, job).owner)
    mutations.mutate(owner)(_.retryJob(job))
  }
  def purge(source: UUID): Unit = ClickHouseAccountHooks.purge(storage, source)
  /** Epochs still named by revisions or their segments, not the lasting tombstone or physically uncollected stages. */
  def leftBehind(source: UUID): Int = storage.reading { view =>
    import ChronicleKinds.{Rev, Seg}
    val revisions = under(view, Rev, source).map(RevRow.value(_).epoch)
    val segments = under(view, Seg, source).map(SegRow.value(_).epoch)
    (revisions ++ segments).toSet.size
  }
  private def under(view: ReadView, kind: Kind, prefix: KeyValue): Iterator[Row] = {
    def page(after: Option[String]): Vector[Row] = view.range(kind.page(prefix)(after, Users.PageRows))
    Iterator.iterate(page(None))(last => if (last.size == Users.PageRows) page(Some(last.last.key)) else Vector.empty)
      .takeWhile(_.nonEmpty).flatten
  }

  def arriving[A](unit: => A): Arrival[A] = {
    val waiting = queuedWriters.getOrElse(throw DomainError("test", "this fixture has no writer queue probe"))
    val before = waiting()
    val (_, task) = UploadHooks.started("clickhouse-store-arriving")(unit)
    if (!UploadHooks.await(waiting() > before || task.isDone) || waiting() <= before) {
      if (task.isDone) UploadHooks.outcome(task)
      throw DomainError("test", "the arriving unit does not wait for the unit in flight")
    }
    new Arrival(task)
  }
}

private[clickhouse] object ClickHouseAccountHooks {
  // Test-only observation of the engine's own queue; a caller thread may wait before ever reaching it.
  def waiting(engine: ClickHouseEngine): () => Int = {
    val method = classOf[ClickHouseEngine].getMethod("waiting")
    () => method.invoke(engine).asInstanceOf[Int]
  }

  def sharing(storage: ClickHouseStorage, owner: String, reader: String, enabled: Boolean): Unit = {
    val group = UUID.nameUUIDFromBytes(Json.arr(Json.fromString(owner), Json.fromString(reader)).noSpaces.getBytes(UTF_8))
    if (enabled) storage.writing { raw =>
      storage.accountUnits.joining(raw) { (view, _) =>
        if (Sharing.group(view, group).isEmpty) view.put(Sharing.groupRow(group, owner, "synthetic"))
        Sharing.add(view, group, owner)
        Sharing.add(view, group, reader)
      }
    } else storage.mutations.mutate(owner)(_.removed(group, reader))
  }
  def purge(storage: ClickHouseStorage, source: UUID): Unit = {
    val owner = storage.reading { view =>
      import ChronicleKinds.{Src, Tombstone}
      view.get(Src.name, Src.key(source)).map(SrcRow.value(_).owner)
        .orElse(view.get(Tombstone.name, Tombstone.key(source)).map(_.body))
        .getOrElse(throw DomainError("test", "no such source"))
    }
    Check(storage.mutations.mutate(owner)(_.purge(source)), "test", "no such source")
  }
}
