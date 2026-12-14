package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import chronicle.ArchiveDeclaration
import chronicle.storage.files.{ByteFailure, RootBinding}
import chronicle.storage.files.DiskImmutableBytes.Location
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Bounds, Digest, Placement, utf8}
import java.util.UUID
import ponygirls.clickhouse.{Answer, ClickHouseClient, ClickHouseEngine, ClickHouseFailure, CollectionNotPermitted, EngineConfig,
  HttpWire, Parameter, Payload, RuntimeInventory, Statement}

private[clickhouse] object ClickHouseSuccessorRoot {
  /** Open before any serving preparation or upkeep. Matching rewrites of both the completion event and the serving
    * reservation's commit metadata that are already stable before observation are not detected.
    * `indexingDefault` is the trusted default of the deployment's authority, as the transfer's command passed it: it
    * is part of the run's identity and is never read from rows. */
  def resource(config: EngineConfig, declaration: ArchiveDeclaration, accountKey: Digest, adoption: Digest, policy: Digest,
      bounds: Bounds, indexingDefault: Boolean, location: Location, selected: RootBinding): Resource[IO, ClickHouseFilePlacement] = for {
    control <- ClickHouseTransfer.resource(config, declaration, Placement.Files(selected), accountKey, adoption, policy, bounds,
      indexingDefault)
    engine <- ClickHouseEngine.resource(config)
    wire <- Resource.fromAutoCloseable(IO.blocking(HttpWire(config.endpoint, config.connectTimeout, config.maxAnswerBytes)))
    client = new ClickHouseClient(wire, config.endpoint.database, config.statements, () => UUID.randomUUID().toString)
    native = new RuntimeInventory(client, config.endpoint.database, config.units)
    disk <- PostgresTransferRoot.successor(location, selected, observe(control, engine, native, client))
  } yield new ClickHouseFilePlacement(selected, disk)

  private def refuse(): Nothing = throw TransferFailure(Refusal.RootAuthority)

  private def observe(control: StoreImport, engine: ClickHouseEngine, native: RuntimeInventory,
      client: ClickHouseClient): IO[PostgresTransferRoot.Successor] = {
    def identity() = TargetId(native.identity(), native.database, Backend.ClickHouse)
    (for {
      actual <- IO.blocking {
        native.requireUnfilteredControl()
        identity()
      }
      standing <- control.standing(None)
      _ <- IO { standing match { case TargetStanding.Complete(_) => (); case _ => refuse() } }
      observed <- engine.read { view =>
        val root = ClickHouseFileRows.archiveRoot(view).filter(_.ready).getOrElse(refuse())
        // Bound by the exact (kind, key) of the immutable event, at this read's snapshot.
        val event = native.event(ClickHouseTransferRows.CompleteEvent, ClickHouseTransferRows.Archive, view.head)
        requireServingCommit(client, view.head, event)
        if (identity() != actual) refuse()
        PostgresTransferRoot.Successor(actual, root.binding, standing, NativeHead(actual, event.sequence, utf8(event.id)))
      }
    } yield observed).adaptError {
      case _: ByteFailure.Binding | _: CollectionNotPermitted => TransferFailure(Refusal.RootAuthority)
      case failure: ClickHouseFailure if failure.kind == ClickHouseFailure.Kind.Layout => TransferFailure(Refusal.RootAuthority)
    }
  }

  // The reply is two rows of about 100 bytes at most. Measured on an owned server: a completed archive's reservation key
  // holds 3 versions; the read reports 42 rows for a 21-row table and, with 20,000 neighbouring keys merged into one part,
  // 16,226 rows (two granules, 183 KB) for the same two-row reply.
  private val ServingCommitAnswer = 4096L

  private def requireServingCommit(client: ClickHouseClient, at: Long, event: RuntimeInventory.Commit): Unit = {
    import ClickHouseTransferRows.{Archive, Serving, State}
    // Complete publishes both rows in one block. Read the newest reservation version at this snapshot under its
    // exact (kind, key) prefix: do not skip a tombstone or accept a tied newest version.
    val query = Statement("""SELECT seq, commit_id, deleted, s1 FROM control
      WHERE kind = {k:String} AND key = {v:String} AND seq <= {h:UInt64}
      ORDER BY seq DESC LIMIT 2 FORMAT JSONEachRow""",
      List("k" -> Parameter.Text(State), "v" -> Parameter.Text(Archive), "h" -> Parameter.Whole(at)), Nil, Payload.Alone)
    client.bounded(query, ServingCommitAnswer) { row =>
      val seq = row.whole("seq")
      seq -> (seq == event.sequence && row.text("commit_id") == event.id && row.whole("deleted") == 0L && row.text("s1") == Serving)
    } match {
      case Answer.Done((seq, true) +: older) if older.forall(_._1 < seq) => ()
      case Answer.Done(_) => refuse()
      case Answer.Beyond => throw TransferFailure(Refusal.Limit)
      case _ => throw TransferFailure(Refusal.Interrupted)
    }
  }
}
